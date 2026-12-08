package com.fms.tenant;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

/** 具名字段表维护核心；调用方仍须完成固定入口、备份、停写及原对象保全门禁。 */
final class TenantFieldInstallExecutor {
    static final String LOCK = "fms:tenant-field-install:finance_test";
    private static final ObjectMapper JSON = new ObjectMapper()
        .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
    private static final Pattern HEADER = Pattern.compile("(?is)^\\s*CREATE\\s+(?:TEMPORARY\\s+)?TABLE\\s+`([^`]+)`");
    private static final Set<String> STEPS = Set.of("CREATE_STARTED", "CREATED", "VERSION_STARTED",
        "VERSION_COMMITTED", "VERSION_ROLLED_BACK", "RESTORE_STARTED", "DELETE_STARTED", "DELETED",
        "DELETE_OBSERVED_ABSENT", "DROP_STARTED", "DROPPED", "DROP_OBSERVED_ABSENT", "RESTORED");

    enum Mode { APPLY, RESUME, CONFIRMED_RECOVERY }
    record Gates(String inspectPlanSha256, String toolSha256, String backupReceiptSha256,
            String backupSourceSha256, String keepSha256, boolean allowIdleEmptyEventScheduler) {
        Gates {
            for (String sha : List.of(inspectPlanSha256, toolSha256, backupReceiptSha256,
                    backupSourceSha256, keepSha256)) {
                if (!sha.matches("[A-F0-9]{64}")) throw new IllegalArgumentException("FIELD_BINDING_REJECTED");
            }
        }
    }
    @FunctionalInterface interface KeepVerifier { void verify() throws Exception; }
    record Binding(int formatVersion, String directory, Gates gates,
            TenantFieldInstallInspector.Inspection inspection) {}
    record Event(String bindingSha256, String previousSha256, long tenantId, long connectionId,
            String step, String sqlSha256, TenantFieldInstallInspector.Version version) {}
    record State(boolean present, TenantFieldInstallInspector.Version version) {}

    static void execute(Connection connection, TenantFieldInstallPackage installPackage,
            TenantFieldInstallInspector.Inspection original, Gates gates, Path directory,
            Mode mode, KeepVerifier keep) throws Exception {
        validate(original, installPackage);
        if (connection.isReadOnly() || !connection.getAutoCommit()
                || !TenantFieldInstallInspector.JDBC_URL.equals(connection.getMetaData().getURL())) throw refused("CONNECTION");
        long id = database(connection, original.database());
        if (id == original.connectionId()) throw refused("INSPECT_CONNECTION_NOT_CLOSED");
        Path output = TenantFieldInstallPackage.local(directory);
        if (!output.startsWith(Path.of("F:/finance-system-1.0/tests/tmp").toAbsolutePath().normalize())) throw refused("OUTPUT");
        var binding = new Binding(1, output.toString(), gates, original);
        Journal journal = new Journal(output, binding, mode, installPackage);
        // 原客户端必须先退出；命名锁本身不证明停写，另核连接、事务和固定保全结果。
        if (journal.events.stream().anyMatch(event -> event.connectionId() == id)) throw refused("PREVIOUS_CONNECTION");
        if (number(connection, "SELECT GET_LOCK('" + LOCK + "',0)") != 1) throw refused("LOCK");
        try {
            Map<Long, State> states = guard(connection, installPackage, original, gates, id, journal, mode, keep);
            if (mode == Mode.CONFIRMED_RECOVERY) {
                // 全部企业先取得恢复资格，不能删完前一家才发现后一家不可恢复。
                for (var tenant : original.tenants()) {
                    if (tenant.fieldState().equals("ABSENT") && journal.has(tenant, "CREATED")) {
                        restore(connection, installPackage, original, gates, id, journal, tenant, states.get(tenant.identity().id()), keep);
                    }
                }
            } else {
                for (var tenant : original.tenants()) {
                    if (tenant.fieldState().equals("INSTALLED")) continue;
                    State state = states.get(tenant.identity().id());
                    if (!state.present()) {
                        if (journal.has(tenant, "CREATE_STARTED")) throw refused("DDL_OUTCOME_UNKNOWN");
                        guard(connection, installPackage, original, gates, id, journal, mode, keep);
                        String sql = installPackage.createSql(tenant.identity().tenantCode());
                        if (sql.toUpperCase(Locale.ROOT).contains("IF NOT EXISTS")) throw refused("DDL_OWNERSHIP");
                        journal.add(tenant, id, "CREATE_STARTED", sql, null);
                        try (var statement = connection.createStatement()) { statement.executeUpdate(sql); }
                        fieldStructure(connection, installPackage, field(tenant));
                        if (number(connection, "SELECT COUNT(*) FROM `" + field(tenant) + "`") != 0) throw refused("FIELD_NOT_EMPTY");
                        journal.add(tenant, id, "CREATED", sql, null);
                    }
                    states = guard(connection, installPackage, original, gates, id, journal, mode, keep);
                    if (states.get(tenant.identity().id()).version() == null) {
                        if (journal.has(tenant, "VERSION_STARTED")) throw refused("VERSION_OUTCOME_UNKNOWN");
                        Timestamp time;
                        try (var statement = connection.createStatement(); var rows = statement.executeQuery("SELECT CURRENT_TIMESTAMP")) {
                            if (!rows.next() || (time = rows.getTimestamp(1)) == null || rows.next()) throw refused("VERSION_TIME");
                        }
                        var version = new TenantFieldInstallInspector.Version(TenantFieldInstallPackage.SOURCE_SHA256,
                            time.toLocalDateTime().toString());
                        String sql = insertSql(tenant);
                        journal.add(tenant, id, "VERSION_STARTED", sql, version);
                        connection.setAutoCommit(false);
                        boolean committing = false;
                        try {
                            try (var statement = connection.prepareStatement(sql)) {
                                statement.setString(1, TenantFieldInstallPackage.TEMPLATE_CODE);
                                statement.setString(2, version.sha256()); statement.setTimestamp(3, time);
                                if (statement.executeUpdate() != 1) throw refused("VERSION_INSERT_COUNT");
                            }
                            requireVersions(connection, tenant, version);
                            committing = true;
                            connection.commit();
                        } catch (Exception failure) {
                            // COMMIT 报错时不猜测事务结果，不自动重试、删除或覆盖。
                            if (!committing) {
                                connection.rollback();
                                journal.add(tenant, id, "VERSION_ROLLED_BACK", sql, version);
                            }
                            throw failure;
                        }
                        connection.setAutoCommit(true);
                        journal.add(tenant, id, "VERSION_COMMITTED", sql, version);
                        states = guard(connection, installPackage, original, gates, id, journal, mode, keep);
                    }
                }
            }
            guard(connection, installPackage, original, gates, id, journal, mode, keep);
        } finally {
            // 未决事务交由连接关闭处理；不能用 setAutoCommit(true) 意外提交。
            if (connection.getAutoCommit()) number(connection, "SELECT RELEASE_LOCK('" + LOCK + "')");
        }
    }

    private static Map<Long, State> guard(Connection connection, TenantFieldInstallPackage installPackage,
            TenantFieldInstallInspector.Inspection original, Gates gates, long id, Journal journal,
            Mode mode, KeepVerifier keep) throws Exception {
        keep.verify();
        if (database(connection, original.database()) != id
                || number(connection, "SELECT IS_USED_LOCK('" + LOCK + "')") != id) throw refused("LOCK");
        String quiet;
        try (var statement = connection.createStatement(); var rows = statement.executeQuery(TenantFieldTestBaseline.QUIET_SQL)) {
            if (!rows.next()) throw refused("QUIET"); quiet = rows.getString(1);
            if (rows.next()) throw refused("QUIET");
        }
        if (!"0:0:0".equals(quiet) && !(gates.allowIdleEmptyEventScheduler() && "1:1:0".equals(quiet))) throw refused("QUIET");
        if (number(connection, TenantFieldTestBaseline.PROGRAMMABLE_SQL) != 0
                || number(connection, "SELECT COUNT(*) FROM information_schema.innodb_trx WHERE trx_mysql_thread_id<>CONNECTION_ID()") != 0) throw refused("PROGRAMMABLE_OR_TRANSACTION");
        if (!TenantFieldInstallInspector.identities(connection).equals(original.tenants().stream()
                .map(TenantFieldInstallInspector.Tenant::identity).toList())) throw refused("IDENTITY");
        var inventory = TenantFieldInstallInspector.inventory(connection);
        var expected = new TreeMap<>(original.originalInventory());
        var states = new TreeMap<Long, State>();
        for (var tenant : original.tenants()) {
            boolean present = inventory.containsKey(field(tenant));
            var versions = TenantFieldInstallInspector.versions(connection, prefix(tenant) + "schema_version");
            var version = versions.get(TenantFieldInstallPackage.TEMPLATE_CODE);
            if (tenant.fieldState().equals("INSTALLED")) {
                if (!present || !versions.equals(tenant.originalVersions())) throw refused("INSTALLED_CHANGED");
                if (number(connection, "SELECT COUNT(*) FROM `" + field(tenant) + "`") != tenant.fieldRows()) throw refused("INSTALLED_CHANGED");
            } else {
                boolean created = journal.has(tenant, "CREATED");
                boolean restoring = journal.has(tenant, "RESTORE_STARTED");
                if (journal.has(tenant, "CREATE_STARTED") && !created) throw refused("DDL_OUTCOME_UNKNOWN");
                if (restoring && mode != Mode.CONFIRMED_RECOVERY) throw refused("RESTORING");
                if (journal.has(tenant, "RESTORED") && (present || version != null)) throw refused("RESTORED_CHANGED");
                if (present && (journal.has(tenant, "DROPPED") || journal.has(tenant, "DROP_OBSERVED_ABSENT"))) throw refused("OWNED_TABLE_REAPPEARED");
                if (present && journal.has(tenant, "DROP_STARTED") && !journal.has(tenant, "DROPPED")) throw refused("DROP_OUTCOME_UNKNOWN");
                if (present && !created) throw refused("DDL_OWNERSHIP_UNKNOWN");
                if (!present && created && !(restoring && journal.has(tenant, "DROP_STARTED"))) throw refused("OWNED_TABLE_MISSING");
                if (present) {
                    expected.put(field(tenant), new TenantFieldInstallInspector.Table("BASE TABLE", "InnoDB"));
                    if (number(connection, "SELECT COUNT(*) FROM `" + field(tenant) + "`") != 0) throw refused("FIELD_NOT_EMPTY");
                }
                var started = journal.last(tenant, "VERSION_STARTED");
                if (version != null && (started == null || !version.equals(started.version())
                        || journal.has(tenant, "VERSION_ROLLED_BACK"))) throw refused("VERSION_OWNERSHIP_UNKNOWN");
                if (version != null && (journal.has(tenant, "DELETED") || journal.has(tenant, "DELETE_OBSERVED_ABSENT"))) throw refused("VERSION_REAPPEARED");
                if (version != null && journal.has(tenant, "DELETE_STARTED") && !journal.has(tenant, "DELETED")) throw refused("VERSION_DELETE_OUTCOME_UNKNOWN");
                if (version != null && !journal.has(tenant, "VERSION_COMMITTED")) throw refused("VERSION_OUTCOME_UNKNOWN");
                if (mode != Mode.CONFIRMED_RECOVERY && started != null
                        && !journal.has(tenant, "VERSION_COMMITTED")) throw refused("VERSION_OUTCOME_UNKNOWN");
                if (mode != Mode.CONFIRMED_RECOVERY && journal.has(tenant, "VERSION_COMMITTED") && version == null) throw refused("VERSION_MISSING");
                var old = new TreeMap<>(versions); old.remove(TenantFieldInstallPackage.TEMPLATE_CODE);
                if (!old.equals(tenant.originalVersions())) throw refused("OLD_VERSIONS_CHANGED");
                if (version != null && !created) throw refused("VERSION_OWNERSHIP_UNKNOWN");
            }
            if (present) fieldStructure(connection, installPackage, field(tenant));
            for (var entry : tenant.originalStructures().entrySet()) {
                if (!digest(TenantFieldInstallInspector.showCreate(connection, entry.getKey())).equals(entry.getValue())) throw refused("OLD_STRUCTURE_CHANGED");
            }
            states.put(tenant.identity().id(), new State(present, version));
        }
        if (!expected.equals(inventory) || !inventory.equals(TenantFieldInstallInspector.inventory(connection))) throw refused("INVENTORY");
        return states;
    }

    private static void restore(Connection connection, TenantFieldInstallPackage installPackage,
            TenantFieldInstallInspector.Inspection original, Gates gates, long id, Journal journal,
            TenantFieldInstallInspector.Tenant tenant, State state, KeepVerifier keep) throws Exception {
        if (journal.has(tenant, "RESTORED")) {
            if (state.present() || state.version() != null) throw refused("RESTORED_CHANGED");
            return;
        }
        journal.add(tenant, id, "RESTORE_STARTED", "", null);
        state = guard(connection, installPackage, original, gates, id, journal, Mode.CONFIRMED_RECOVERY, keep).get(tenant.identity().id());
        if (state.version() != null) {
            String sql = deleteSql(tenant);
            journal.add(tenant, id, "DELETE_STARTED", sql, state.version());
            connection.setAutoCommit(false);
            boolean committing = false;
            try {
                try (var statement = connection.prepareStatement(sql)) {
                    statement.setString(1, TenantFieldInstallPackage.TEMPLATE_CODE);
                    statement.setString(2, state.version().sha256());
                    statement.setTimestamp(3, Timestamp.valueOf(java.time.LocalDateTime.parse(state.version().createTime())));
                    if (statement.executeUpdate() != 1) throw refused("VERSION_DELETE_COUNT");
                }
                requireVersions(connection, tenant, null);
                committing = true; connection.commit();
            } catch (Exception failure) {
                if (!committing) connection.rollback();
                throw failure;
            }
            connection.setAutoCommit(true);
            journal.add(tenant, id, "DELETED", sql, state.version());
        } else {
            journal.add(tenant, id, "DELETE_OBSERVED_ABSENT", "", null);
        }
        state = guard(connection, installPackage, original, gates, id, journal, Mode.CONFIRMED_RECOVERY, keep).get(tenant.identity().id());
        if (state.present()) {
            String sql = "DROP TABLE `" + field(tenant) + "`";
            journal.add(tenant, id, "DROP_STARTED", sql, null);
            try (var statement = connection.createStatement()) { statement.executeUpdate(sql); }
            journal.add(tenant, id, "DROPPED", sql, null);
        } else {
            journal.add(tenant, id, "DROP_OBSERVED_ABSENT", "", null);
        }
        state = guard(connection, installPackage, original, gates, id, journal, Mode.CONFIRMED_RECOVERY, keep).get(tenant.identity().id());
        if (state.present() || state.version() != null) throw refused("RESTORE_INCOMPLETE");
        journal.add(tenant, id, "RESTORED", "", null);
    }

    private static void validate(TenantFieldInstallInspector.Inspection original, TenantFieldInstallPackage installPackage) throws Exception {
        if (original.formatVersion() != 1 || !TenantFieldInstallPackage.MANIFEST_SHA256.equals(original.packageManifestSha256())) throw refused("PLAN");
        Set<Long> ids = new HashSet<>(); Set<String> prefixes = new HashSet<>();
        Set<String> expectedKeep = new HashSet<>(original.originalInventory().keySet());
        for (var tenant : original.tenants()) {
            tenant.identity().requireConsistent();
            if (!ids.add(tenant.identity().id()) || !prefixes.add(prefix(tenant))) throw refused("PLAN");
            Set<String> expected = new HashSet<>();
            for (String name : installPackage.baselineReferences().keySet()) expected.add(prefix(tenant) + name);
            if (!expected.equals(tenant.originalStructures().keySet()) || !original.originalInventory().keySet().containsAll(expected)) throw refused("PLAN");
            if (!Set.of("ABSENT", "INSTALLED").contains(tenant.fieldState()) || tenant.fieldRows() < 0) throw refused("PLAN");
            boolean installed = tenant.fieldState().equals("INSTALLED");
            if (original.originalInventory().containsKey(field(tenant)) != installed
                    || tenant.originalVersions().containsKey(TenantFieldInstallPackage.TEMPLATE_CODE) != installed
                    || (!installed && tenant.fieldRows() != 0)) throw refused("PLAN");
            if (installed && !TenantFieldInstallPackage.SOURCE_SHA256.equals(
                    tenant.originalVersions().get(TenantFieldInstallPackage.TEMPLATE_CODE).sha256())) throw refused("PLAN");
            if (!installed) expectedKeep.remove(prefix(tenant) + "schema_version");
        }
        if (original.connectionId() <= 0 || expectedKeep.size() != original.keepTables().size()
                || !expectedKeep.equals(new HashSet<>(original.keepTables()))) throw refused("PLAN");
    }

    private static long database(Connection connection, TenantFieldInstallInspector.Database expected) throws Exception {
        try (var statement = connection.createStatement(); var rows = statement.executeQuery(TenantFieldInstallInspector.DATABASE_SQL)) {
            if (!rows.next() || !expected.equals(new TenantFieldInstallInspector.Database(rows.getString("database_name"),
                    rows.getInt("port"), rows.getString("version"), rows.getString("server_uuid"), rows.getInt("lower_case_table_names")))
                    || !"finance_test".equals(expected.name()) || expected.port() != 3306 || !"8.0.12".equals(expected.version())) throw refused("DATABASE");
            long id = rows.getLong("connection_id");
            if (id <= 0 || rows.next()) throw refused("DATABASE");
            return id;
        }
    }
    private static void requireVersions(Connection connection, TenantFieldInstallInspector.Tenant tenant,
            TenantFieldInstallInspector.Version extra) throws Exception {
        var expected = new TreeMap<>(tenant.originalVersions());
        if (extra != null) expected.put(TenantFieldInstallPackage.TEMPLATE_CODE, extra);
        if (!expected.equals(TenantFieldInstallInspector.versions(connection, prefix(tenant) + "schema_version"))) throw refused("VERSION_RECORDS");
    }
    private static void fieldStructure(Connection connection, TenantFieldInstallPackage installPackage, String table) throws Exception {
        var header = HEADER.matcher(installPackage.fieldReference());
        if (!header.find() || !TenantTableStructure.canonicalShowCreate(installPackage.fieldReference(), header.group(1))
                .equals(TenantTableStructure.canonicalShowCreate(TenantFieldInstallInspector.showCreate(connection, table), table))) throw refused("FIELD_STRUCTURE");
    }
    private static long number(Connection connection, String sql) throws SQLException {
        try (var statement = connection.createStatement(); var rows = statement.executeQuery(sql)) {
            if (!rows.next()) throw refused("METADATA"); long value = rows.getLong(1);
            if (rows.wasNull() || rows.next()) throw refused("METADATA"); return value;
        }
    }
    private static String prefix(TenantFieldInstallInspector.Tenant tenant) {
        TenantCodeValidator.requireValid(tenant.identity().tenantCode());
        return tenant.identity().tenantCode().toLowerCase(Locale.ROOT) + "_";
    }
    private static String field(TenantFieldInstallInspector.Tenant tenant) { return prefix(tenant) + "role_field_permission"; }
    private static String insertSql(TenantFieldInstallInspector.Tenant tenant) {
        return "INSERT INTO `" + prefix(tenant) + "schema_version` (template_code,template_sha256,create_time) VALUES (?,?,?)";
    }
    private static String deleteSql(TenantFieldInstallInspector.Tenant tenant) {
        return "DELETE FROM `" + prefix(tenant) + "schema_version` WHERE BINARY template_code=BINARY ? AND BINARY template_sha256=BINARY ? AND create_time=?";
    }
    private static String digest(String value) { return TenantFieldInstallPackage.sha256(value.getBytes(StandardCharsets.UTF_8)); }

    private static final class Journal {
        final Path directory;
        final TenantFieldInstallPackage installPackage;
        final String bindingSha256;
        final List<Event> events = new ArrayList<>();
        String previousSha256;
        Journal(Path directory, Binding binding, Mode mode, TenantFieldInstallPackage installPackage) throws Exception {
            this.directory = directory;
            this.installPackage = installPackage;
            byte[] bytes = JSON.writeValueAsBytes(binding); bindingSha256 = TenantFieldInstallPackage.sha256(bytes);
            previousSha256 = bindingSha256;
            if (mode == Mode.APPLY) {
                Files.createDirectory(directory); write(directory.resolve("binding.json"), bytes);
            } else {
                if (!Files.isDirectory(directory) || !java.util.Arrays.equals(bytes,
                        Files.readAllBytes(TenantFieldInstallPackage.local(directory.resolve("binding.json"))))) throw refused("JOURNAL_BINDING");
            }
            List<Path> files;
            try (var children = Files.list(directory)) { files = children.sorted().toList(); }
            for (Path path : files) {
                String name = path.getFileName().toString();
                if (name.equals("binding.json")) continue;
                if (!name.equals(String.format(Locale.ROOT, "event-%06d.json", events.size()))) throw refused("JOURNAL_SEQUENCE");
                byte[] raw = Files.readAllBytes(TenantFieldInstallPackage.local(path));
                Event event = JSON.readValue(raw, Event.class);
                if (!bindingSha256.equals(event.bindingSha256()) || !previousSha256.equals(event.previousSha256())
                        || event.connectionId() <= 0 || !STEPS.contains(event.step()) || !event.sqlSha256().matches("[A-F0-9]{64}")
                        || binding.inspection().tenants().stream().noneMatch(tenant -> tenant.identity().id() == event.tenantId())) throw refused("JOURNAL_EVENT");
                var tenant = binding.inspection().tenants().stream()
                    .filter(value -> value.identity().id() == event.tenantId()).findFirst().orElseThrow();
                validateEvent(tenant, event);
                events.add(event); previousSha256 = TenantFieldInstallPackage.sha256(raw);
            }
        }
        boolean has(TenantFieldInstallInspector.Tenant tenant, String step) { return last(tenant, step) != null; }
        Event last(TenantFieldInstallInspector.Tenant tenant, String step) {
            for (int i = events.size() - 1; i >= 0; i--) {
                Event event = events.get(i);
                if (event.tenantId() == tenant.identity().id() && event.step().equals(step)) return event;
            }
            return null;
        }
        void add(TenantFieldInstallInspector.Tenant tenant, long id, String step, String sql,
                TenantFieldInstallInspector.Version version) throws Exception {
            var event = new Event(bindingSha256, previousSha256, tenant.identity().id(), id, step, digest(sql), version);
            validateEvent(tenant, event);
            byte[] bytes = JSON.writeValueAsBytes(event);
            write(TenantFieldInstallPackage.local(directory.resolve(String.format(Locale.ROOT, "event-%06d.json", events.size()))), bytes);
            events.add(event); previousSha256 = TenantFieldInstallPackage.sha256(bytes);
        }
        private void validateEvent(TenantFieldInstallInspector.Tenant tenant, Event event) throws Exception {
            if (!tenant.fieldState().equals("ABSENT")) throw refused("JOURNAL_OWNERSHIP");
            String step = event.step();
            Event start = null;
            String expectedSql = "";
            switch (step) {
                case "CREATE_STARTED" -> {
                    if (has(tenant, "CREATE_STARTED") || has(tenant, "RESTORE_STARTED")) throw refused("JOURNAL_ORDER");
                    // SQL 摘要绑定包内唯一原始模板，不能用同名、同结构表代替执行成功记录。
                    expectedSql = installPackage.createSql(tenant.identity().tenantCode());
                }
                case "CREATED" -> {
                    start = last(tenant, "CREATE_STARTED");
                    if (has(tenant, "CREATED")) throw refused("JOURNAL_ORDER");
                }
                case "VERSION_STARTED" -> {
                    if (!has(tenant, "CREATED") || has(tenant, "VERSION_STARTED") || has(tenant, "RESTORE_STARTED")) throw refused("JOURNAL_ORDER");
                    if (event.version() == null || !TenantFieldInstallPackage.SOURCE_SHA256.equals(event.version().sha256())) throw refused("JOURNAL_VERSION");
                    java.time.LocalDateTime.parse(event.version().createTime());
                    expectedSql = insertSql(tenant);
                }
                case "VERSION_COMMITTED", "VERSION_ROLLED_BACK" -> {
                    start = last(tenant, "VERSION_STARTED");
                    if (has(tenant, "VERSION_COMMITTED") || has(tenant, "VERSION_ROLLED_BACK") || has(tenant, "RESTORE_STARTED")) throw refused("JOURNAL_ORDER");
                }
                case "RESTORE_STARTED" -> {
                    if (!has(tenant, "CREATED") || has(tenant, "RESTORED")) throw refused("JOURNAL_ORDER");
                }
                case "DELETE_STARTED" -> {
                    Event version = last(tenant, "VERSION_STARTED");
                    if (!has(tenant, "RESTORE_STARTED") || version == null || !version.version().equals(event.version())
                            || has(tenant, "VERSION_ROLLED_BACK")) throw refused("JOURNAL_ORDER");
                    expectedSql = deleteSql(tenant);
                }
                case "DELETED" -> start = last(tenant, "DELETE_STARTED");
                case "DELETE_OBSERVED_ABSENT" -> {
                    if (!has(tenant, "RESTORE_STARTED")) throw refused("JOURNAL_ORDER");
                }
                case "DROP_STARTED" -> {
                    if (!has(tenant, "RESTORE_STARTED") || (!has(tenant, "DELETED") && !has(tenant, "DELETE_OBSERVED_ABSENT"))) throw refused("JOURNAL_ORDER");
                    expectedSql = "DROP TABLE `" + field(tenant) + "`";
                }
                case "DROPPED" -> start = last(tenant, "DROP_STARTED");
                case "DROP_OBSERVED_ABSENT" -> {
                    if (!has(tenant, "DROP_STARTED")) throw refused("JOURNAL_ORDER");
                }
                case "RESTORED" -> {
                    if (!has(tenant, "DROPPED") && !has(tenant, "DROP_OBSERVED_ABSENT")) throw refused("JOURNAL_ORDER");
                }
                default -> throw refused("JOURNAL_STEP");
            }
            if (Set.of("CREATED", "VERSION_COMMITTED", "VERSION_ROLLED_BACK", "DELETED", "DROPPED").contains(step)) {
                if (start == null || start.connectionId() != event.connectionId() || !start.sqlSha256().equals(event.sqlSha256())
                        || !java.util.Objects.equals(start.version(), event.version())) throw refused("JOURNAL_ACKNOWLEDGEMENT");
            } else if (!digest(expectedSql).equals(event.sqlSha256())) throw refused("JOURNAL_SQL");
            if (!Set.of("VERSION_STARTED", "VERSION_COMMITTED", "VERSION_ROLLED_BACK", "DELETE_STARTED", "DELETED").contains(step)
                    && event.version() != null) throw refused("JOURNAL_VERSION");
        }
        private static void write(Path path, byte[] bytes) throws Exception {
            Files.write(path, bytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, StandardOpenOption.SYNC);
        }
    }
    private static final class Refused extends SQLException {
        Refused(String reason) { super(reason, "FMS01", 0); }
    }
    static String refusalReason(Exception failure) { return failure instanceof Refused ? failure.getMessage() : "COMMAND_FAILURE"; }
    private static SQLException refused(String reason) { return new Refused(reason); }
}
