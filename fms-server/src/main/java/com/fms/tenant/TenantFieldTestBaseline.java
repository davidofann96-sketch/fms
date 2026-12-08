package com.fms.tenant;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.zip.ZipFile;

/** 具名测试夹具的建表核心；调用方仍须提供真实备份门禁及原对象摘要验证，不自动清理。 */
final class TenantFieldTestBaseline {
    static final String PLAN_SHA256 = "3B78AA94AB9102FC898717156A12DA4402C37F2AE8B869C6864751D87F5F8821";
    static final String LOCK = "fms:tenant-field-baseline:finance_test";
    static final String QUIET_SQL = "SELECT CONCAT(COUNT(*),':',COALESCE(SUM(BINARY USER=BINARY 'event_scheduler'"
        + " AND BINARY COMMAND=BINARY 'Daemon' AND BINARY STATE=BINARY 'Waiting on empty queue' AND DB IS NULL),0),"
        + "':',(SELECT COUNT(*) FROM information_schema.events)) FROM information_schema.processlist WHERE ID<>CONNECTION_ID()";
    static final String PROGRAMMABLE_SQL = "SELECT (SELECT COUNT(*) FROM information_schema.triggers WHERE TRIGGER_SCHEMA=DATABASE())"
        + "+(SELECT COUNT(*) FROM information_schema.routines WHERE ROUTINE_SCHEMA=DATABASE()) AS object_count";
    private static final ObjectMapper JSON = new ObjectMapper()
        .enable(com.fasterxml.jackson.core.JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
        .enable(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final Path SOURCE_ARCHIVE = Path.of(
        "F:/finance-system-1.0/.local-versions/01-17/versions/SRC-20261111-003/source.zip");
    private static final String SOURCE_ARCHIVE_SHA256 = "BA5D340C8F73A0C1656DFA8C1B37735ED5C9756F6BDCEC69A5FEF69698BB1284";
    private static final int MAX_DEFINITION_BYTES = 1024 * 1024;
    private static final Pattern NATIVE_HEADER = Pattern.compile("^CREATE TEMPORARY TABLE `(tmp_expected_[0-9]{4})`");
    private static final Pattern SOURCE_CREATE = Pattern.compile(
        "(?im)^[ \\t]*CREATE\\s+TABLE\\s+(?:IF\\s+NOT\\s+EXISTS\\s+)?`\\$\\{tenant_code}_([a-z0-9_]+)`(\\s*\\([^;]+;)");

    record DeclaredGates(String toolSha256, String backupReceiptSha256, String backupSourceSha256,
            boolean allowIdleEmptyEventScheduler) {
        DeclaredGates {
            for (String value : List.of(toolSha256, backupReceiptSha256, backupSourceSha256)) {
                if (!value.matches("[0-9A-F]{64}")) throw new IllegalArgumentException("BASELINE_BINDING_REJECTED");
            }
        }
    }

    static final class Plan {
        private final JsonNode document;
        private final Map<String, String> creates;
        private final Map<String, String> references;
        private Plan(JsonNode document, Map<String, String> creates, Map<String, String> references) {
            this.document = document.deepCopy();
            this.creates = Map.copyOf(creates);
            this.references = Map.copyOf(references);
        }
    }

    static Plan read(Path path, TenantFieldInstallPackage installPackage) throws Exception {
        byte[] bytes = Files.readAllBytes(TenantFieldInstallPackage.local(path));
        if (!PLAN_SHA256.equals(TenantFieldInstallPackage.sha256(bytes))) throw rejected("PLAN");
        JsonNode plan = JSON.readTree(bytes);
        if (!TenantFieldInstallPackage.MANIFEST_SHA256.equals(plan.path("packageManifestSha256").asText())) throw rejected("PACKAGE");
        String tenantCode = plan.path("identity").path("code").asText();
        TenantCodeValidator.requireValid(tenantCode);
        String prefix = tenantCode.toLowerCase(java.util.Locale.ROOT) + "_";
        Map<String, String> references = new TreeMap<>();
        for (var source : installPackage.baselineReferences().entrySet()) {
            if (!NATIVE_HEADER.matcher(source.getValue()).find()) throw rejected("SOURCE");
            references.put(prefix + source.getKey(), source.getValue());
        }
        Set<String> targets = new HashSet<>();
        for (JsonNode item : plan.path("createStatements")) {
            if (!targets.add(item.path("table").asText())) throw rejected("SOURCE");
        }
        Map<String, String> creates = loadSourceCreates(installPackage.baselineCatalog(), prefix);
        if (targets.size() != 69 || !targets.equals(creates.keySet()) || !targets.equals(references.keySet())) {
            throw rejected("SOURCE");
        }
        return new Plan(plan, creates, references);
    }

    private static Map<String, String> loadSourceCreates(JsonNode catalog, String prefix) throws Exception {
        Map<String, String> sourceHashes = new HashMap<>();
        for (JsonNode input : catalog.path("definition_inputs")) {
            String file = input.path("path").asText();
            String digest = input.path("sha256").asText();
            if (!digest.matches("[0-9A-F]{64}") || sourceHashes.putIfAbsent(file, digest) != null) throw rejected("SOURCE");
        }
        if (sourceHashes.size() != 29) throw rejected("SOURCE");

        Map<String, String> definitions = new HashMap<>();
        for (JsonNode table : catalog.path("tables")) {
            if (!"enterprise".equals(table.path("ownership").asText())) continue;
            String name = table.path("name").asText();
            String file = table.path("definition_file").asText();
            if (!name.matches("[a-z][a-z0-9_]*") || prefix.length() + name.length() > 64
                || !table.path("definition_sha256").asText().equals(sourceHashes.get(file))
                || definitions.putIfAbsent(name, file) != null) throw rejected("SOURCE");
        }
        if (definitions.size() != 69) throw rejected("SOURCE");

        Path path = TenantFieldInstallPackage.local(SOURCE_ARCHIVE);
        if (!SOURCE_ARCHIVE_SHA256.equals(TenantFieldInstallPackage.sha256(Files.readAllBytes(path)))) throw rejected("SOURCE_ARCHIVE");
        Set<String> definitionFiles = new HashSet<>(definitions.values());
        Map<String, String> creates = new HashMap<>();
        try (var archive = new ZipFile(path.toFile())) {
            for (var input : sourceHashes.entrySet()) {
                var entry = archive.getEntry(input.getKey());
                if (entry == null || entry.isDirectory() || entry.getSize() <= 0 || entry.getSize() > MAX_DEFINITION_BYTES) {
                    throw rejected("SOURCE_ARCHIVE");
                }
                byte[] bytes;
                try (var stream = archive.getInputStream(entry)) { bytes = stream.readNBytes(MAX_DEFINITION_BYTES + 1); }
                if (bytes.length != entry.getSize() || !input.getValue().equals(TenantFieldInstallPackage.sha256(bytes))) {
                    throw rejected("SOURCE_ARCHIVE");
                }
                if (!definitionFiles.contains(input.getKey())) continue;
                String sql = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
                String statements = sql.lines().filter(line -> !line.stripLeading().startsWith("--"))
                    .collect(java.util.stream.Collectors.joining("\n"));
                var matcher = SOURCE_CREATE.matcher(statements);
                while (matcher.find()) {
                    String logicalName = matcher.group(1);
                    if (!input.getKey().equals(definitions.get(logicalName))) continue;
                    String name = prefix + logicalName;
                    // 不使用 IF NOT EXISTS，以免把同名表误当成本次创建成功。
                    String create = "CREATE TABLE `" + name + "`" + matcher.group(2);
                    if (creates.putIfAbsent(name, create) != null) throw rejected("SOURCE");
                }
            }
        }
        return creates;
    }

    static void prepare(Connection connection, Plan plan,
            DeclaredGates gates, Path output) throws Exception {
        output = TenantFieldInstallPackage.local(output);
        if (!output.startsWith(Path.of("F:/finance-system-1.0/tests/tmp")) || Files.exists(output)
            || !Files.isDirectory(output.getParent())) throw rejected("OUTPUT");
        if (connection.isReadOnly() || !connection.getAutoCommit()
            || !TenantFieldInstallInspector.JDBC_URL.equals(connection.getMetaData().getURL())) throw rejected("CONNECTION");
        long id = database(connection, plan);
        boolean locked = false;
        Exception primaryFailure = null;
        try {
            if (number(connection, "SELECT GET_LOCK('" + LOCK + "',0)") != 1) throw rejected("LOCK");
            locked = true;
            Map<String, TenantFieldInstallInspector.Table> expected = originalInventory(plan);
            guard(connection, plan, gates, id, expected);
            var originalKeep = TenantFieldInstallInspector.keep(connection, List.copyOf(expected.keySet()));
            guard(connection, plan, gates, id, expected);
            Files.createDirectory(output);
            write(output, "binding.json", Map.of("planSha256", PLAN_SHA256, "declaredGates", gates,
                "connectionId", id, "serverUuid", plan.document.path("database").path("serverUuid").asText(),
                "packageManifestSha256", TenantFieldInstallPackage.MANIFEST_SHA256,
                "sourceArchiveSha256", SOURCE_ARCHIVE_SHA256,
                "readOnly", false, "originalInventory", expected, "originalKeep", originalKeep));
            try (var statement = connection.createStatement()) { statement.executeUpdate("SET NAMES utf8mb4"); }
            int step = 0;
            for (var item : new TreeMap<>(plan.creates).entrySet()) {
                guard(connection, plan, gates, id, expected);
                String sequence = String.format(java.util.Locale.ROOT, "%03d", ++step);
                write(output, sequence + "-started.json", Map.of("table", item.getKey(), "sql", item.getValue(),
                    "sqlSha256", TenantFieldInstallPackage.sha256(item.getValue().getBytes(StandardCharsets.UTF_8)), "connectionId", id));
                int affected;
                try (var statement = connection.createStatement()) {
                    affected = statement.executeUpdate(item.getValue());
                    if (statement.getWarnings() != null) throw rejected("CREATE_RESULT");
                }
                if (affected != 0) throw rejected("CREATE_RESULT");
                expected.put(item.getKey(), new TenantFieldInstallInspector.Table("BASE TABLE", "InnoDB"));
                guard(connection, plan, gates, id, expected);
                structure(connection, item.getKey(), plan.references.get(item.getKey()));
                write(output, sequence + "-created.json", Map.of("table", item.getKey(), "connectionId", id, "affected", affected));
            }
            for (var item : plan.creates.entrySet()) {
                structure(connection, item.getKey(), plan.references.get(item.getKey()));
                if (number(connection, "SELECT COUNT(*) FROM `" + item.getKey() + "`") != 0) throw rejected("NOT_EMPTY");
            }
            guard(connection, plan, gates, id, expected);
            List<String> seeds = new ArrayList<>();
            for (JsonNode sql : plan.document.path("seedStatements")) seeds.add(sql.asText());
            write(output, "seed-started.json", Map.of("statements", seeds, "connectionId", id));
            connection.setAutoCommit(false);
            try {
                for (String sql : seeds) {
                    try (var statement = connection.createStatement()) {
                        if (statement.executeUpdate(sql) != 1) throw rejected("SEED_RESULT");
                    }
                }
                connection.commit();
            } catch (Exception failure) {
                try { connection.rollback(); } catch (SQLException ignored) { /* 未知提交保持未知，不清理或续写。 */ }
                throw failure;
            }
            connection.setAutoCommit(true);
            String prefix = plan.document.path("identity").path("code").asText().toLowerCase(java.util.Locale.ROOT) + "_";
            write(output, "seed-committed.json", Map.of("connectionId", id, "commitAcknowledged", true,
                "versionRecords", TenantFieldInstallInspector.versions(connection, prefix + "schema_version")));
            guard(connection, plan, gates, id, expected);
            verifySeed(connection, plan);
            write(output, "core-completed.json", Map.of("connectionId", id, "createdTables", plan.creates.keySet(),
                "syntheticBusinessRows", 1, "syntheticVersionRows", 1,
                "originalKeepDigestVerified", false, "wrapperCompletionRequired", true));
        } catch (Exception failure) {
            primaryFailure = failure;
            throw failure;
        } finally {
            if (locked) {
                try {
                    if (number(connection, "SELECT RELEASE_LOCK('" + LOCK + "')") != 1) throw rejected("RELEASE_LOCK");
                } catch (Exception failure) {
                    if (primaryFailure == null) throw failure;
                    primaryFailure.addSuppressed(failure);
                }
            }
        }
    }

    static void recover(Connection connection, Plan plan, DeclaredGates gates, Path output) throws Exception {
        output = TenantFieldInstallPackage.local(output);
        if (!output.startsWith(Path.of("F:/finance-system-1.0/tests/tmp")) || !Files.isDirectory(output)
                || connection.isReadOnly() || !connection.getAutoCommit()
                || !TenantFieldInstallInspector.JDBC_URL.equals(connection.getMetaData().getURL())) throw rejected("CONNECTION");
        byte[] bindingBytes = Files.readAllBytes(TenantFieldInstallPackage.local(output.resolve("binding.json")));
        JsonNode binding = JSON.readTree(bindingBytes);
        String bindingSha = TenantFieldInstallPackage.sha256(bindingBytes);
        long id = database(connection, plan);
        long originalId = binding.path("connectionId").asLong();
        var original = originalInventory(plan);
        if (!binding.path("connectionId").isIntegralNumber() || !binding.path("connectionId").canConvertToLong() || originalId <= 0 || originalId == id
                || !PLAN_SHA256.equals(binding.path("planSha256").asText())
                || !JSON.valueToTree(gates).equals(binding.path("declaredGates"))
                || !TenantFieldInstallPackage.MANIFEST_SHA256.equals(binding.path("packageManifestSha256").asText())
                || !SOURCE_ARCHIVE_SHA256.equals(binding.path("sourceArchiveSha256").asText())
                || !plan.document.path("database").path("serverUuid").equals(binding.path("serverUuid"))
                || !JSON.valueToTree(original).equals(binding.path("originalInventory"))) throw rejected("RECOVERY_BINDING");
        if (number(connection, "SELECT GET_LOCK('" + LOCK + "',0)") != 1) throw rejected("LOCK");
        Exception primaryFailure = null;
        try {
            var inventory = TenantFieldInstallInspector.inventory(connection);
            var expected = new TreeMap<>(original);
            Set<String> created = new HashSet<>(), dropStarted = new HashSet<>(), dropped = new HashSet<>();
            int step = 0;
            for (var item : new TreeMap<>(plan.creates).entrySet()) {
                String sequence = String.format(java.util.Locale.ROOT, "%03d", ++step);
                JsonNode started = witness(output, sequence + "-started.json"), acknowledged = witness(output, sequence + "-created.json");
                if (started != null && (!item.getKey().equals(started.path("table").asText())
                        || !item.getValue().equals(started.path("sql").asText())
                        || !TenantFieldInstallPackage.sha256(item.getValue().getBytes(StandardCharsets.UTF_8)).equals(started.path("sqlSha256").asText())
                        || !sameConnection(started, originalId))) throw rejected("RECOVERY_WITNESS");
                if (acknowledged != null) {
                    if (started == null || !item.getKey().equals(acknowledged.path("table").asText())
                            || !sameConnection(acknowledged, originalId) || !acknowledged.path("affected").isInt()
                            || acknowledged.path("affected").intValue() != 0) throw rejected("RECOVERY_WITNESS");
                    created.add(item.getKey());
                }
                if (inventory.containsKey(item.getKey())) {
                    if (!created.contains(item.getKey())) throw rejected("RECOVERY_OWNERSHIP_UNKNOWN");
                    expected.put(item.getKey(), new TenantFieldInstallInspector.Table("BASE TABLE", "InnoDB"));
                }
            }
            // 每次恢复另存见证；已删或未知删除后的同名表不能沿用旧CREATE归属。
            try (var children = Files.list(output)) {
                for (Path child : children.toList()) {
                    String objectName = child.getFileName().toString();
                    if (!objectName.toLowerCase(java.util.Locale.ROOT).startsWith("recovery-")) {
                        if (Files.isDirectory(child)) throw rejected("RECOVERY_JOURNAL");
                        continue;
                    }
                    if (!objectName.matches("recovery-[a-f0-9]{32}") || !Files.isDirectory(child)) throw rejected("RECOVERY_JOURNAL");
                    child = TenantFieldInstallPackage.local(child);
                    JsonNode previous = witness(child, "binding.json");
                    if (previous == null || !bindingSha.equals(previous.path("originalBindingSha256").asText())
                            || !PLAN_SHA256.equals(previous.path("planSha256").asText())
                            || !previous.path("connectionId").isIntegralNumber() || !previous.path("connectionId").canConvertToLong() || previous.path("connectionId").asLong() <= 0
                            || previous.path("connectionId").asLong() == id || !previous.path("targets").isArray()) throw rejected("RECOVERY_JOURNAL");
                    long previousId = previous.path("connectionId").asLong();
                    Set<String> names = new HashSet<>(); int index = 0;
                    for (JsonNode name : previous.path("targets")) {
                        if (!name.isTextual() || !created.contains(name.textValue()) || !names.add(name.textValue())) throw rejected("RECOVERY_JOURNAL");
                        String sequence = String.format(java.util.Locale.ROOT, "%03d", ++index);
                        JsonNode started = witness(child, sequence + "-started.json"), acknowledged = witness(child, sequence + "-dropped.json");
                        String sql = "DROP TABLE `" + name.textValue() + "`";
                        if (started != null) {
                            if (!name.textValue().equals(started.path("table").asText()) || !sql.equals(started.path("sql").asText())
                                    || !sameConnection(started, previousId)) throw rejected("RECOVERY_JOURNAL");
                            dropStarted.add(name.textValue());
                        }
                        if (acknowledged != null) {
                            if (started == null || !name.textValue().equals(acknowledged.path("table").asText())
                                    || !sameConnection(acknowledged, previousId) || !acknowledged.path("affected").isInt()
                                    || acknowledged.path("affected").intValue() != 0) throw rejected("RECOVERY_JOURNAL");
                            dropped.add(name.textValue());
                        }
                    }
                }
            }
            guard(connection, plan, gates, id, expected);
            requireOriginalKeep(connection, binding, original);
            JsonNode seedStarted = witness(output, "seed-started.json"), seedCommitted = witness(output, "seed-committed.json");
            boolean seeded = seedCommitted != null;
            if (seeded && (seedStarted == null || !sameConnection(seedStarted, originalId) || !sameConnection(seedCommitted, originalId)
                    || !plan.document.path("seedStatements").equals(seedStarted.path("statements"))
                    || !seedCommitted.path("commitAcknowledged").isBoolean() || !seedCommitted.path("commitAcknowledged").booleanValue())) throw rejected("RECOVERY_SEED_WITNESS");
            if (seeded) {
                JsonNode versions = seedCommitted.path("versionRecords"), version = versions.path("baseline-fixture-schema.sql");
                if (!versions.isObject() || versions.size() != 1 || !plan.document.path("schemaSha256").equals(version.path("sha256"))
                        || !version.path("createTime").isTextual()) throw rejected("RECOVERY_SEED_WITNESS");
                java.time.LocalDateTime.parse(version.path("createTime").textValue());
            }
            List<String> targets = new ArrayList<>();
            String prefix = plan.document.path("identity").path("code").asText().toLowerCase(java.util.Locale.ROOT) + "_";
            for (String table : new java.util.TreeSet<>(created)) {
                if (!inventory.containsKey(table)) {
                    if (!dropStarted.contains(table)) throw rejected("RECOVERY_TABLE_MISSING");
                    continue;
                }
                if (dropped.contains(table)) throw rejected("RECOVERY_TABLE_REAPPEARED");
                if (dropStarted.contains(table)) throw rejected("RECOVERY_DROP_UNKNOWN");
                structure(connection, table, plan.references.get(table));
                long count = number(connection, "SELECT COUNT(*) FROM `" + table + "`");
                if (count != 0) {
                    if (!seeded || count != 1 || (!table.equals(prefix + "settlement_method") && !table.equals(prefix + "schema_version"))) throw rejected("RECOVERY_NOT_EMPTY");
                    if (table.equals(prefix + "schema_version")) {
                        if (!JSON.valueToTree(TenantFieldInstallInspector.versions(connection, table)).equals(seedCommitted.path("versionRecords"))) throw rejected("RECOVERY_SEED_CHANGED");
                    } else if (number(connection, settlementSeedMatch(prefix)) != 1) throw rejected("RECOVERY_SEED_CHANGED");
                }
                targets.add(table);
            }
            guard(connection, plan, gates, id, expected);
            Path recovery = output.resolve("recovery-" + java.util.UUID.randomUUID().toString().replace("-", ""));
            Files.createDirectory(recovery);
            write(recovery, "binding.json", Map.of("originalBindingSha256", bindingSha, "planSha256", PLAN_SHA256,
                "connectionId", id, "targets", targets));
            int index = 0;
            for (String table : targets) {
                guard(connection, plan, gates, id, expected);
                String sql = "DROP TABLE `" + table + "`", sequence = String.format(java.util.Locale.ROOT, "%03d", ++index);
                write(recovery, sequence + "-started.json", Map.of("table", table, "sql", sql, "connectionId", id));
                int affected;
                try (var statement = connection.createStatement()) { affected = statement.executeUpdate(sql); }
                if (affected != 0) throw rejected("RECOVERY_DROP_RESULT");
                write(recovery, sequence + "-dropped.json", Map.of("table", table, "connectionId", id, "affected", affected));
                expected.remove(table);
                guard(connection, plan, gates, id, expected);
            }
            if (!expected.equals(original)) throw rejected("RECOVERY_INCOMPLETE");
            requireOriginalKeep(connection, binding, original);
            write(recovery, "completed.json", Map.of("connectionId", id, "currentFixtureTablesAbsent", true,
                "originalKeepSnapshotVerified", true, "wrapperCompletionRequired", true));
        } catch (Exception failure) {
            primaryFailure = failure; throw failure;
        } finally {
            try { if (number(connection, "SELECT RELEASE_LOCK('" + LOCK + "')") != 1) throw rejected("RELEASE_LOCK"); }
            catch (Exception failure) { if (primaryFailure == null) throw failure; primaryFailure.addSuppressed(failure); }
        }
    }

    private static Map<String, TenantFieldInstallInspector.Table> originalInventory(Plan plan) throws SQLException {
        var original = new TreeMap<String, TenantFieldInstallInspector.Table>();
        for (JsonNode name : plan.document.path("originalInventory")) original.put(name.asText(), new TenantFieldInstallInspector.Table("BASE TABLE", "InnoDB"));
        if (original.size() != 177 || original.keySet().stream().anyMatch(plan.creates::containsKey)) throw rejected("INVENTORY");
        return original;
    }
    private static JsonNode witness(Path directory, String name) throws Exception {
        Path path = TenantFieldInstallPackage.local(directory.resolve(name));
        return Files.exists(path) ? JSON.readTree(Files.readAllBytes(path)) : null;
    }
    private static boolean sameConnection(JsonNode value, long id) {
        return value.path("connectionId").isIntegralNumber() && value.path("connectionId").canConvertToLong() && value.path("connectionId").longValue() == id;
    }
    private static void requireOriginalKeep(Connection connection, JsonNode binding,
            Map<String, TenantFieldInstallInspector.Table> original) throws Exception {
        if (!JSON.valueToTree(TenantFieldInstallInspector.keep(connection, List.copyOf(original.keySet()))).equals(binding.path("originalKeep"))) throw rejected("RECOVERY_ORIGINAL_KEEP_CHANGED");
    }

    private static void verifySeed(Connection connection, Plan plan) throws Exception {
        String prefix = plan.document.path("identity").path("code").asText().toLowerCase(java.util.Locale.ROOT) + "_";
        for (String table : plan.creates.keySet()) {
            long expected = table.equals(prefix + "settlement_method") || table.equals(prefix + "schema_version") ? 1 : 0;
            if (number(connection, "SELECT COUNT(*) FROM `" + table + "`") != expected) throw rejected("SEED_CONTENT");
        }
        if (number(connection, settlementSeedMatch(prefix)) != 1 || number(connection, "SELECT COUNT(*) FROM `" + prefix
            + "schema_version` WHERE BINARY template_code=BINARY 'baseline-fixture-schema.sql' AND BINARY template_sha256=BINARY '"
            + plan.document.path("schemaSha256").asText() + "' AND create_time IS NOT NULL") != 1) throw rejected("SEED_CONTENT");
    }

    private static String settlementSeedMatch(String prefix) {
        return "SELECT COUNT(*) FROM `" + prefix + "settlement_method` WHERE id=1"
            + " AND method_code=X'4649454C445F494E5354414C4C5F46495854555245' AND BINARY method_name=BINARY '字段升级保全测试'"
            + " AND system_preset=0 AND enabled=1 AND BINARY created_at=BINARY '2026-11-13T00:00:00' AND BINARY updated_at=BINARY '2026-11-13T00:00:00'"
            + " AND create_time='2026-11-13 00:00:00' AND update_time='2026-11-13 00:00:00'";
    }

    private static long database(Connection connection, Plan plan) throws Exception {
        try (var statement = connection.createStatement(); var rows = statement.executeQuery(TenantFieldInstallInspector.DATABASE_SQL)) {
            if (!rows.next() || !"finance_test".equals(rows.getString("database_name")) || rows.getInt("port") != 3306
                || !"8.0.12".equals(rows.getString("version"))
                || !plan.document.path("database").path("serverUuid").asText().equals(rows.getString("server_uuid"))
                || (rows.getInt("lower_case_table_names") != 0 && rows.getInt("lower_case_table_names") != 1)) throw rejected("DATABASE");
            long id = rows.getLong("connection_id");
            if (id <= 0 || rows.next()) throw rejected("DATABASE");
            return id;
        }
    }

    private static void guard(Connection connection, Plan plan, DeclaredGates gates, long id,
            Map<String, TenantFieldInstallInspector.Table> expected) throws Exception {
        if (number(connection, "SELECT CONNECTION_ID()") != id
            || number(connection, "SELECT IS_USED_LOCK('" + LOCK + "')") != id) throw rejected("LOCK");
        String quiet;
        try (var statement = connection.createStatement(); var rows = statement.executeQuery(QUIET_SQL)) {
            if (!rows.next()) throw rejected("QUIET"); quiet = rows.getString(1);
            if (rows.next()) throw rejected("QUIET");
        }
        if (!"0:0:0".equals(quiet) && !(gates.allowIdleEmptyEventScheduler() && "1:1:0".equals(quiet))) throw rejected("QUIET");
        if (number(connection, PROGRAMMABLE_SQL) != 0) throw rejected("PROGRAMMABLE");
        if (number(connection, "SELECT COUNT(*) FROM information_schema.innodb_trx WHERE trx_mysql_thread_id<>CONNECTION_ID()") != 0) throw rejected("TRANSACTION");
        var identities = TenantFieldInstallInspector.identities(connection);
        var target = plan.document.path("identity");
        if (identities.size() != 1 || identities.getFirst().id() != target.path("id").asLong()
            || !identities.getFirst().tenantCode().equals(target.path("code").asText())
            || !identities.getFirst().status().equals(target.path("status").asText())) throw rejected("IDENTITY");
        if (!expected.equals(TenantFieldInstallInspector.inventory(connection))) throw rejected("INVENTORY");
    }

    private static void structure(Connection connection, String table, String expected) throws Exception {
        try {
            if (expected == null) throw rejected("STRUCTURE");
            var header = NATIVE_HEADER.matcher(expected);
            if (!header.find() || !TenantTableStructure.canonicalShowCreate(expected, header.group(1)).equals(TenantTableStructure.canonicalShowCreate(
                TenantFieldInstallInspector.showCreate(connection, table), table))) throw rejected("STRUCTURE");
        } catch (TenantLifecycleFenceException invalid) {
            throw rejected("STRUCTURE");
        }
    }

    private static long number(Connection connection, String sql) throws SQLException {
        try (var statement = connection.createStatement(); var rows = statement.executeQuery(sql)) {
            if (!rows.next()) throw rejected("METADATA");
            long value = rows.getLong(1);
            if (rows.wasNull() || rows.next()) throw rejected("METADATA");
            return value;
        }
    }

    private static void write(Path output, String name, Object value) throws Exception {
        Files.write(TenantFieldInstallPackage.local(output.resolve(name)), JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(value),
            StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, StandardOpenOption.SYNC);
    }

    private static final class Refused extends SQLException {
        private Refused(String reason) { super("BASELINE_" + reason, "FMS02"); }
    }
    static String refusalReason(Exception failure) {
        return failure instanceof Refused ? failure.getMessage() : failure instanceof SQLException ? "JDBC_FAILURE" : "REJECTED";
    }
    private static SQLException rejected(String reason) { return new Refused(reason); }
}
