package com.fms.tenant;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import org.flywaydb.core.Flyway;

/** 固定 test 脚本的离线迁移入口；不启动 Spring，不改变旧应用权威。 */
public final class TenantDirectoryMigrationRunner {
    private static String phase = "arguments";
    private static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules()
        .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
    private static final List<String> DIRECTORY_COLUMNS = List.of(
        "id", "tenant_code", "tenant_name", "short_name", "status", "create_time", "update_time");
    private static final List<String> CONFIG_COLUMNS = List.of(
        "id", "accounting_standard", "carry_forward_method", "config_json", "initialization_json",
        "schema_version", "create_time", "update_time");

    private TenantDirectoryMigrationRunner() { }

    public static void main(String[] args) {
        try {
            run(args);
        } catch (Exception | LinkageError failure) {
            // JDBC/Flyway failures can contain connection details or data. Never echo them.
            System.out.println("failure_phase=" + phase);
            for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
                System.out.println("failure_type=" + cause.getClass().getSimpleName());
                if (cause instanceof java.sql.SQLException sql) System.out.println("mysql_error_code=" + sql.getErrorCode());
            }
            System.err.println("TENANT_DIRECTORY_MIGRATION_FAILED");
            System.exit(1);
        }
    }

    static void run(String[] args) throws Exception {
        require(args.length >= 2 && List.of("plan", "apply", "verify").contains(args[0]));
        require(args.length == ("apply".equals(args[0]) ? 3 : 2));
        Path root = Path.of(args[1]).toRealPath();
        require(root.equals(Path.of("F:/finance-system-1.0").toRealPath()));
        String url = System.getenv("MYSQL_TEST_URL");
        String user = System.getenv("MYSQL_TEST_USER");
        String password = System.getenv("MYSQL_TEST_PASS");
        require(url != null && url.startsWith("jdbc:mysql://127.0.0.1:3306/finance_test?"));
        require("fms_test_app".equals(user) && password != null && !password.isBlank());
        try (Connection connection = DriverManager.getConnection(url, user, password)) {
            require("finance_test".equals(connection.getCatalog()));
            require(number(connection, "SELECT GET_LOCK('fms:test:tenant-directory:1.2.0',0)") == 1);
            try {
                phase = "preflight";
                List<LegacyTenant> tenants = preflight(connection);
                phase = "flyway-build";
                java.util.logging.Logger.getLogger("org.flywaydb").setLevel(java.util.logging.Level.OFF);
                Flyway migrations = Flyway.configure().dataSource(url, user, password)
                    .locations("filesystem:" + root.resolve("sql/migrations/tenant-directory"))
                    .target("1.2.0").baselineOnMigrate(false).outOfOrder(false)
                    .ignoreMigrationPatterns("*:pending").cleanDisabled(true)
                    .loggers("org.flywaydb.core.internal.logging.javautil.JavaUtilLogCreator")
                    .callbacks(new org.flywaydb.core.api.callback.Callback() {
                        public boolean supports(org.flywaydb.core.api.callback.Event event, org.flywaydb.core.api.callback.Context context) {
                            return event == org.flywaydb.core.api.callback.Event.BEFORE_EACH_MIGRATE;
                        }
                        public boolean canHandleInTransaction(org.flywaydb.core.api.callback.Event event, org.flywaydb.core.api.callback.Context context) { return true; }
                        public String getCallbackName() { return "tenantDirectoryGuard"; }
                        public void handle(org.flywaydb.core.api.callback.Event event, org.flywaydb.core.api.callback.Context context) {
                            try {
                                require("1.2.0".equals(context.getMigrationInfo().getVersion().toString()));
                                requireOffline();
                                requireReceipt(context.getConnection(), Path.of(args[2]));
                                requireDirectoryStructure(context.getConnection(), true);
                                require(number(context.getConnection(), "SELECT COUNT(*) FROM tenant") == 0);
                            } catch (Exception failure) { throw new IllegalStateException("迁移变更边界校验失败"); }
                        }
                    }).load();
                phase = "flyway-validate";
                var validation = migrations.validateWithResult();
                if (!validation.validationSuccessful) {
                    validation.invalidMigrations.forEach(item -> System.out.println("flyway_validation_code=" + item.errorDetails.errorCode));
                    require(false);
                }
                System.out.println("legacy_tenants=" + tenants.size());
                if ("plan".equals(args[0])) {
                    System.out.println("source_sha256=" + sourceDigest(connection));
                    System.out.println("TENANT_DIRECTORY_PLAN_OK");
                    return;
                }
                if ("apply".equals(args[0])) {
                    requireOffline();
                    requireReceipt(connection, Path.of(args[2]));
                    migrations.migrate();
                    String template = Files.readString(root.resolve("sql/templates/tenant_config_v1.sql"));
                    for (LegacyTenant tenant : tenants) {
                        if (!configExists(connection, tenant.table())) {
                            try (var statement = connection.createStatement()) {
                                statement.execute(new TenantTableTemplateRenderer().render(template, tenant.record().tenantCode()));
                            }
                        }
                        requireConfigStructure(connection, tenant.table());
                    }
                    requireOffline();
                    copy(connection, tenants);
                }
                require(columns(connection, "tenant").equals(DIRECTORY_COLUMNS));
                requireDirectoryStructure(connection, false);
                require(number(connection, "SELECT COUNT(*) FROM tenant") == tenants.size());
                for (LegacyTenant tenant : tenants) {
                    requireConfigStructure(connection, tenant.table());
                    verifyCopy(connection, tenant);
                }
                System.out.println("public_tenants=" + tenants.size());
                System.out.println("tenant_config_tables=" + tenants.size());
                System.out.println("TENANT_DIRECTORY_MIGRATION_OK");
            } finally {
                require(number(connection, "SELECT RELEASE_LOCK('fms:test:tenant-directory:1.2.0')") == 1);
            }
        }
    }

    private static List<LegacyTenant> preflight(Connection connection) throws Exception {
        require(number(connection, "SELECT COUNT(*) FROM flyway_schema_history WHERE version='1.1.0' AND success=1 AND type='SQL' AND checksum IS NOT NULL") == 1);
        require(number(connection, "SELECT COUNT(*) FROM flyway_schema_history WHERE success=0") == 0);
        long future = number(connection, "SELECT COUNT(*) FROM flyway_schema_history WHERE version NOT IN ('1.0.0','1.1.0','1.2.0')");
        require(future == 0);
        List<String> directoryColumns = columns(connection, "tenant");
        requireDirectoryStructure(connection, !directoryColumns.equals(DIRECTORY_COLUMNS));
        if (!directoryColumns.equals(DIRECTORY_COLUMNS)) {
            require(directoryColumns.equals(List.of("id", "tenant_code", "tenant_name", "short_name",
                "accounting_standard", "carry_forward_method", "status", "config_json", "initialization_json", "create_time", "update_time")));
            require(number(connection, "SELECT COUNT(*) FROM tenant") == 0);
            require(number(connection, "SELECT COUNT(*) FROM flyway_schema_history WHERE version='1.2.0'") == 0);
        }
        List<LegacyTenant> tenants = new ArrayList<>();
        HashSet<String> prefixes = new HashSet<>();
        try (var statement = connection.createStatement(); var rows = statement.executeQuery("""
            SELECT s.state_key, s.payload_json, f.tenant_id, f.fence_key, f.tenant_code, f.status,
                   r.tenant_id AS registry_id, r.tenant_code AS registry_code, r.retired_at,
                   (SELECT COUNT(*) FROM fms_tenant_identity_registry a
                    WHERE a.tenant_code=s.state_key AND a.retired_at IS NULL) AS active_count
            FROM fms_repository_state s
            LEFT JOIN fms_tenant_lifecycle_fence f ON f.tenant_code=s.state_key
            LEFT JOIN fms_tenant_identity_registry r ON r.tenant_id=f.tenant_id
            WHERE s.state_namespace='tenant' ORDER BY s.state_key
            """)) {
            while (rows.next()) {
                JsonNode payload = JSON.readTree(rows.getString("payload_json"));
                TenantRecord record = JSON.treeToValue(payload, TenantRecord.class);
                TenantCodeValidator.requireValid(record.tenantCode());
                require(record.tenantCode().equals(rows.getString("state_key")));
                require(record.tenantCode().equals(rows.getString("tenant_code")));
                require(TenantLifecycleFenceRepository.keyFor(record.tenantCode()).equals(rows.getString("fence_key")));
                require(record.status() != null && record.status().name().equals(rows.getString("status")));
                long id = rows.getLong("tenant_id");
                require(id > 0 && id == rows.getLong("registry_id"));
                require(record.tenantCode().equals(rows.getString("registry_code")));
                require(rows.getTimestamp("retired_at") == null && rows.getInt("active_count") == 1);
                require(record.tenantName() != null && !record.tenantName().isBlank());
                require(record.accountingStandard() != null && record.carryForwardMethod() != null);
                require(payload.path("config").isObject() && payload.path("initialization").isObject());
                require(record.createTime() != null && record.updateTime() != null);
                require(prefixes.add(record.tenantCode().toLowerCase(Locale.ROOT)));
                tenants.add(new LegacyTenant(id, record, payload));
            }
        }
        require(number(connection, "SELECT COUNT(*) FROM fms_tenant_lifecycle_fence") == tenants.size());
        long copies = number(connection, "SELECT COUNT(*) FROM tenant");
        require(copies == 0 || copies == tenants.size());
        if (copies > 0) for (LegacyTenant tenant : tenants) verifyCopy(connection, tenant);
        for (LegacyTenant tenant : tenants) if (configExists(connection, tenant.table())) {
            requireConfigStructure(connection, tenant.table());
            long count = number(connection, "SELECT COUNT(*) FROM `" + tenant.table() + "`");
            require(count == (copies == 0 ? 0 : 1));
        }
        return tenants;
    }

    private static void copy(Connection connection, List<LegacyTenant> tenants) throws Exception {
        if (number(connection, "SELECT COUNT(*) FROM tenant") > 0) return;
        connection.setAutoCommit(false);
        try {
            for (LegacyTenant tenant : tenants) {
                TenantRecord record = tenant.record();
                try (var insert = connection.prepareStatement("""
                    INSERT INTO tenant (id,tenant_code,tenant_name,short_name,status,create_time,update_time)
                    VALUES (?,?,?,?,?,?,?)
                    """)) {
                    insert.setLong(1, tenant.id()); insert.setString(2, record.tenantCode());
                    insert.setString(3, record.tenantName()); insert.setString(4, record.shortName());
                    insert.setString(5, record.status().name());
                    insert.setTimestamp(6, time(record.createTime())); insert.setTimestamp(7, time(record.updateTime()));
                    require(insert.executeUpdate() == 1);
                }
                try (var insert = connection.prepareStatement("INSERT INTO `" + tenant.table() + "` "
                    + "(id,accounting_standard,carry_forward_method,config_json,initialization_json,schema_version,create_time,update_time) "
                    + "VALUES (1,?,?,?,?,'1',?,?)")) {
                    insert.setString(1, record.accountingStandard().name());
                    insert.setString(2, record.carryForwardMethod().name());
                    insert.setString(3, tenant.payload().get("config").toString());
                    insert.setString(4, tenant.payload().get("initialization").toString());
                    insert.setTimestamp(5, time(record.createTime())); insert.setTimestamp(6, time(record.updateTime()));
                    require(insert.executeUpdate() == 1);
                }
                verifyCopy(connection, tenant);
            }
            connection.commit();
        } catch (Exception failure) {
            connection.rollback();
            throw failure;
        } finally { connection.setAutoCommit(true); }
    }

    private static void verifyCopy(Connection connection, LegacyTenant tenant) throws Exception {
        TenantRecord record = tenant.record();
        try (var query = connection.prepareStatement("SELECT id,tenant_code,tenant_name,short_name,status,create_time,update_time FROM tenant WHERE id=?")) {
            query.setLong(1, tenant.id());
            try (var row = query.executeQuery()) {
                require(row.next() && record.tenantCode().equals(row.getString("tenant_code")));
                require(record.tenantName().equals(row.getString("tenant_name")) && Objects.equals(record.shortName(), row.getString("short_name")));
                require(record.status().name().equals(row.getString("status")));
                require(time(record.createTime()).equals(row.getTimestamp("create_time")) && time(record.updateTime()).equals(row.getTimestamp("update_time")));
                require(!row.next());
            }
        }
        require(number(connection, "SELECT COUNT(*) FROM `" + tenant.table() + "`") == 1);
        try (var query = connection.createStatement(); var row = query.executeQuery("SELECT id,accounting_standard,carry_forward_method,config_json,initialization_json,schema_version,create_time,update_time FROM `" + tenant.table() + "`")) {
            require(row.next() && row.getLong("id") == 1 && "1".equals(row.getString("schema_version")));
            require(record.accountingStandard().name().equals(row.getString("accounting_standard")));
            require(record.carryForwardMethod().name().equals(row.getString("carry_forward_method")));
            require(tenant.payload().get("config").equals(JSON.readTree(row.getString("config_json"))));
            require(tenant.payload().get("initialization").equals(JSON.readTree(row.getString("initialization_json"))));
            require(time(record.createTime()).equals(row.getTimestamp("create_time")) && time(record.updateTime()).equals(row.getTimestamp("update_time")));
        }
    }

    private static boolean configExists(Connection connection, String table) throws Exception {
        try (var query = connection.prepareStatement("SELECT table_type,table_name FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name=?")) {
            query.setString(1, table);
            try (var row = query.executeQuery()) { if (!row.next()) return false; require("BASE TABLE".equals(row.getString(1)) && table.equals(row.getString(2)) && !row.next()); return true; }
        }
    }

    private static void requireConfigStructure(Connection connection, String table) throws Exception {
        requireTransactionalTable(connection, table);
        require(columns(connection, table).equals(CONFIG_COLUMNS));
        List<String> types = List.of("bigint", "varchar", "varchar", "json", "json", "varchar", "datetime", "datetime");
        try (var query = connection.prepareStatement("SELECT data_type,is_nullable,character_maximum_length,datetime_precision,extra,generation_expression,column_default,collation_name FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name=? ORDER BY ordinal_position")) {
            query.setString(1, table);
            try (var rows = query.executeQuery()) {
                for (int index = 0; index < types.size(); index++) {
                    require(rows.next() && types.get(index).equals(rows.getString(1)) && "NO".equals(rows.getString(2)));
                    if (index == 1 || index == 5) require(rows.getInt(3) == 16);
                    if (index == 2) require(rows.getInt(3) == 32);
                    if (index >= 6) require(rows.getInt(4) == 6);
                    require(rows.getString(6) == null || rows.getString(6).isEmpty());
                    if (index < 6) require(rows.getString(5).isEmpty() && rows.getString(7) == null);
                    else requireTimeDefinition(rows.getString(5), rows.getString(7), index == 7, 6);
                    if (types.get(index).equals("varchar")) require("utf8mb4_0900_ai_ci".equals(rows.getString(8)));
                }
            }
        }
        try (var query = connection.prepareStatement("SELECT index_name,column_name,seq_in_index,sub_part,index_type,non_unique FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name=?")) {
            query.setString(1, table);
            try (var rows = query.executeQuery()) { require(rows.next() && "PRIMARY".equals(rows.getString(1)) && "id".equals(rows.getString(2)) && rows.getInt(3) == 1 && rows.getObject(4) == null && "BTREE".equals(rows.getString(5)) && rows.getInt(6) == 0 && !rows.next()); }
        }
    }

    private static void requireDirectoryStructure(Connection connection, boolean legacy) throws Exception {
        phase = "directory-table";
        requireTransactionalTable(connection, "tenant");
        List<String> names = legacy ? List.of("id", "tenant_code", "tenant_name", "short_name",
            "accounting_standard", "carry_forward_method", "status", "config_json", "initialization_json", "create_time", "update_time") : DIRECTORY_COLUMNS;
        require(columns(connection, "tenant").equals(names));
        try (var query = connection.createStatement(); var rows = query.executeQuery("SELECT column_name,data_type,is_nullable,character_maximum_length,datetime_precision,extra,generation_expression,column_default,collation_name FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='tenant' ORDER BY ordinal_position")) {
            for (String name : names) {
                phase = "directory-column-" + name;
                require(rows.next() && name.equals(rows.getString(1)));
                require(rows.getString(7) == null || rows.getString(7).isEmpty());
                boolean optional = name.equals("short_name") || name.endsWith("_json");
                require((optional ? "YES" : "NO").equals(rows.getString(3)));
                if (name.equals("id")) {
                    require("bigint".equals(rows.getString(2)) && rows.getString(8) == null);
                    require((legacy ? "auto_increment" : "").equals(rows.getString(6)));
                } else if (name.endsWith("_time")) {
                    int precision = legacy ? 0 : 6;
                    require("datetime".equals(rows.getString(2)) && rows.getInt(5) == precision);
                    requireTimeDefinition(rows.getString(6), rows.getString(8), name.equals("update_time"), precision);
                } else if (name.endsWith("_json")) {
                    require("json".equals(rows.getString(2)) && rows.getString(6).isEmpty() && rows.getString(8) == null);
                } else {
                    require("varchar".equals(rows.getString(2)) && rows.getString(6).isEmpty() && rows.getString(8) == null);
                    int length = switch (name) { case "tenant_code", "carry_forward_method" -> 32;
                        case "status", "accounting_standard" -> 16; default -> 128; };
                    require(rows.getInt(4) == length && "utf8mb4_0900_ai_ci".equals(rows.getString(9)));
                }
            }
        }
        try (var query = connection.createStatement(); var rows = query.executeQuery("SELECT index_name,column_name,seq_in_index,non_unique,sub_part,index_type FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='tenant' ORDER BY index_name,seq_in_index")) {
            require(rows.next() && "PRIMARY".equals(rows.getString(1)) && "id".equals(rows.getString(2)) && rows.getInt(3) == 1 && rows.getInt(4) == 0 && rows.getObject(5) == null && "BTREE".equals(rows.getString(6)));
            require(rows.next() && "uk_tenant_code".equals(rows.getString(1)) && "tenant_code".equals(rows.getString(2)) && rows.getInt(3) == 1 && rows.getInt(4) == 0 && rows.getObject(5) == null && "BTREE".equals(rows.getString(6)));
            require(!rows.next());
        }
    }

    private static void requireTimeDefinition(String extra, String defaultValue, boolean updated, int precision) {
        String timestamp = precision == 0 ? "CURRENT_TIMESTAMP" : "CURRENT_TIMESTAMP(" + precision + ")";
        String expectedExtra = updated ? "on update " + timestamp : "";
        phase += "-default";
        require(timestamp.equalsIgnoreCase(defaultValue));
        phase += "-extra";
        require(expectedExtra.equalsIgnoreCase(extra.replaceFirst("(?i)^DEFAULT_GENERATED\\s*", "")));
    }

    private static void requireTransactionalTable(Connection connection, String table) throws Exception {
        try (var query = connection.prepareStatement("SELECT engine,table_collation,table_type FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name=?")) {
            query.setString(1, table);
            try (var row = query.executeQuery()) {
                require(row.next() && "InnoDB".equals(row.getString(1)) && "utf8mb4_0900_ai_ci".equals(row.getString(2)) && "BASE TABLE".equals(row.getString(3)) && !row.next());
            }
        }
        try (var query = connection.prepareStatement("SELECT COUNT(*) FROM information_schema.triggers WHERE trigger_schema=DATABASE() AND event_object_table=?")) {
            query.setString(1, table);
            try (var row = query.executeQuery()) { require(row.next() && row.getLong(1) == 0); }
        }
        try (var query = connection.prepareStatement("SELECT COUNT(*) FROM information_schema.key_column_usage WHERE table_schema=DATABASE() AND table_name=? AND referenced_table_name IS NOT NULL")) {
            query.setString(1, table);
            try (var row = query.executeQuery()) { require(row.next() && row.getLong(1) == 0); }
        }
        try (var query = connection.prepareStatement("SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name=? AND (column_type LIKE '%unsigned%' OR column_type LIKE '%zerofill%')")) {
            query.setString(1, table);
            try (var row = query.executeQuery()) { require(row.next() && row.getLong(1) == 0); }
        }
    }

    private static void requireOffline() throws Exception {
        for (int port : List.of(15173, 18080)) {
            try (var socket = new java.net.Socket()) {
                try { socket.connect(new java.net.InetSocketAddress("127.0.0.1", port), 250); }
                catch (java.net.ConnectException stopped) { continue; }
                throw new IllegalStateException("test 服务仍在线，拒绝迁移");
            }
        }
    }

    private static void requireReceipt(Connection connection, Path receiptFile) throws Exception {
        Path allowedRoot = Path.of(System.getenv("LOCALAPPDATA"), "FMS", "finance-system-1.0").toRealPath();
        Path actualReceipt = receiptFile.toRealPath();
        require(actualReceipt.startsWith(allowedRoot) && actualReceipt.getParent().getFileName().toString().startsWith("tenant-directory-backup-"));
        JsonNode receipt = JSON.readTree(Files.readString(actualReceipt));
        require("finance_test".equals(receipt.path("database").asText()) && receipt.path("programmable_object_count").asInt(-1) == 0);
        Path backup = Path.of(receipt.path("backup_path").asText()).toRealPath();
        require(backup.getParent().equals(actualReceipt.getParent()) && backup.getFileName().toString().equals("finance_test.sql"));
        require(Files.size(backup) == receipt.path("backup_size").asLong() && Files.size(backup) > 0);
        var age = java.time.Duration.between(java.time.Instant.parse(receipt.path("created_utc").asText()), java.time.Instant.now());
        require(!age.isNegative() && age.compareTo(java.time.Duration.ofMinutes(30)) <= 0);
        var digest = java.security.MessageDigest.getInstance("SHA-256");
        try (var input = Files.newInputStream(backup)) { byte[] buffer = new byte[8192]; int size; while ((size=input.read(buffer)) != -1) digest.update(buffer,0,size); }
        require(java.util.HexFormat.of().formatHex(digest.digest()).equalsIgnoreCase(receipt.path("backup_sha256").asText()));
        require(sourceDigest(connection).equals(receipt.path("source_sha256").asText()));
    }

    private static String sourceDigest(Connection connection) throws Exception {
        var digest = java.security.MessageDigest.getInstance("SHA-256");
        List<String> tables = new ArrayList<>();
        try (var query = connection.createStatement(); var rows = query.executeQuery("SELECT table_name FROM information_schema.tables WHERE table_schema=DATABASE() AND table_type='BASE TABLE' AND table_name<>'flyway_schema_history' ORDER BY table_name")) {
            while (rows.next()) { String name = rows.getString(1); require(name.matches("[a-zA-Z0-9_]{1,64}")); tables.add(name); }
        }
        for (String table : tables) try (var query = connection.createStatement(); var rows = query.executeQuery("CHECKSUM TABLE `" + table + "`")) {
            require(rows.next() && rows.getObject(2) != null);
            digest.update((table + ":" + rows.getString(2) + "\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        return java.util.HexFormat.of().formatHex(digest.digest());
    }

    private static List<String> columns(Connection connection, String table) throws Exception {
        List<String> names = new ArrayList<>();
        try (var query = connection.prepareStatement("SELECT column_name FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name=? ORDER BY ordinal_position")) {
            query.setString(1, table);
            try (var rows = query.executeQuery()) { while (rows.next()) names.add(rows.getString(1)); }
        }
        return names;
    }

    private static long number(Connection connection, String sql) throws Exception {
        try (var query = connection.createStatement(); var row = query.executeQuery(sql)) { require(row.next()); return row.getLong(1); }
    }
    private static Timestamp time(LocalDateTime value) { return Timestamp.valueOf(value.truncatedTo(ChronoUnit.MICROS)); }
    private static void require(boolean condition) { if (!condition) throw new IllegalStateException("迁移前置条件或对账失败"); }
    private record LegacyTenant(long id, TenantRecord record, JsonNode payload) {
        String table() { return record.tenantCode().toLowerCase(Locale.ROOT) + "_tenant_config"; }
    }
}
