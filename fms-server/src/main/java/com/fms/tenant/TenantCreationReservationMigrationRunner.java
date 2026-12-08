package com.fms.tenant;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.flywaydb.core.Flyway;

/** 固定 test 迁移入口；只执行公共创建预留表 1.3.0，不启动业务服务。 */
public final class TenantCreationReservationMigrationRunner {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String TABLE = "tenant_creation_reservation";
    private static String phase = "arguments";

    private TenantCreationReservationMigrationRunner() { }

    public static void main(String[] args) {
        try {
            run(args);
        } catch (Exception | LinkageError failure) {
            // JDBC 和 Flyway 消息可能含连接信息；只输出类型和固定阶段。
            System.out.println("failure_phase=" + phase);
            for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
                System.out.println("failure_type=" + cause.getClass().getSimpleName());
                if (cause instanceof SQLException sql) System.out.println("mysql_error_code=" + sql.getErrorCode());
            }
            System.err.println("TENANT_RESERVATION_MIGRATION_FAILED");
            System.exit(1);
        }
    }

    static void run(String[] args) throws Exception {
        require(args.length >= 2 && List.of("plan", "apply", "verify").contains(args[0]));
        require(("apply".equals(args[0]) && args.length == 3)
            || ("plan".equals(args[0]) && (args.length == 2 || args.length == 3))
            || ("verify".equals(args[0]) && args.length == 2));
        Path root = Path.of(args[1]).toRealPath();
        require(root.equals(Path.of("F:/finance-system-1.0").toRealPath()));
        String url = System.getenv("MYSQL_TEST_URL");
        String user = System.getenv("MYSQL_TEST_USER");
        String password = System.getenv("MYSQL_TEST_PASS");
        require(url != null && url.startsWith("jdbc:mysql://127.0.0.1:3306/finance_test?"));
        require("fms_test_app".equals(user) && password != null && !password.isBlank());
        try (Connection connection = DriverManager.getConnection(url, user, password)) {
            require("finance_test".equals(connection.getCatalog()));
            require(number(connection, "SELECT GET_LOCK('fms:test:tenant-reservation:1.3.0',0)") == 1);
            try {
                phase = "preflight";
                require(number(connection, "SELECT COUNT(*) FROM flyway_schema_history WHERE version='1.2.0' AND success=1") == 1);
                require(number(connection, "SELECT COUNT(*) FROM flyway_schema_history WHERE success=0") == 0);
                require(number(connection, "SELECT COUNT(*) FROM flyway_schema_history WHERE version NOT IN ('1.0.0','1.1.0','1.2.0','1.3.0')") == 0);
                long installed = number(connection, "SELECT COUNT(*) FROM flyway_schema_history WHERE version='1.3.0' AND success=1");
                require(installed <= 1);
                if (installed == 0) require(!exists(connection));
                else requireStructure(connection);
                phase = "flyway-validation";
                java.util.logging.Logger.getLogger("org.flywaydb").setLevel(java.util.logging.Level.OFF);
                Flyway flyway = Flyway.configure().dataSource(url, user, password)
                    .locations("filesystem:" + root.resolve("sql/migrations/tenant-directory"))
                    .target("1.3.0").baselineOnMigrate(false).outOfOrder(false)
                    .ignoreMigrationPatterns("*:pending").cleanDisabled(true)
                    .loggers("org.flywaydb.core.internal.logging.javautil.JavaUtilLogCreator")
                    .callbacks(new org.flywaydb.core.api.callback.Callback() {
                        public boolean supports(org.flywaydb.core.api.callback.Event event, org.flywaydb.core.api.callback.Context context) {
                            return event == org.flywaydb.core.api.callback.Event.BEFORE_EACH_MIGRATE;
                        }
                        public boolean canHandleInTransaction(org.flywaydb.core.api.callback.Event event, org.flywaydb.core.api.callback.Context context) { return true; }
                        public String getCallbackName() { return "tenantReservationGuard"; }
                        public void handle(org.flywaydb.core.api.callback.Event event, org.flywaydb.core.api.callback.Context context) {
                            try {
                                require("1.3.0".equals(context.getMigrationInfo().getVersion().toString()));
                                requireOffline();
                                requireBackup(context.getConnection(), Path.of(args[2]));
                                require(!exists(context.getConnection()));
                            } catch (Exception failure) { throw new IllegalStateException("预留迁移边界校验失败"); }
                        }
                    }).load();
                require(flyway.validateWithResult().validationSuccessful);
                if ("plan".equals(args[0])) {
                    if (args.length == 3) requireBackup(connection, Path.of(args[2]));
                    System.out.println("reservation_version_installed=" + installed);
                    System.out.println("TENANT_RESERVATION_PLAN_OK");
                    return;
                }
                if ("apply".equals(args[0])) {
                    phase = "apply";
                    requireOffline();
                    requireBackup(connection, Path.of(args[2]));
                    flyway.migrate();
                }
                phase = "verify";
                requireStructure(connection);
                require(number(connection, "SELECT COUNT(*) FROM flyway_schema_history WHERE version='1.3.0' AND success=1 AND type='SQL' AND checksum IS NOT NULL") == 1);
                require(flyway.validateWithResult().validationSuccessful);
                System.out.println("reservation_rows=" + number(connection, "SELECT COUNT(*) FROM tenant_creation_reservation"));
                System.out.println("TENANT_RESERVATION_MIGRATION_OK");
            } finally {
                require(number(connection, "SELECT RELEASE_LOCK('fms:test:tenant-reservation:1.3.0')") == 1);
            }
        }
    }

    private static void requireOffline() throws Exception {
        for (int port : List.of(15173, 18080)) {
            try (Socket socket = new Socket()) {
                try { socket.connect(new InetSocketAddress("127.0.0.1", port), 250); }
                catch (java.net.ConnectException stopped) { continue; }
                throw new IllegalStateException("test 服务仍在线");
            }
        }
    }

    private static void requireBackup(Connection connection, Path receiptFile) throws Exception {
        phase = "backup-path";
        Path allowedRoot = Path.of(System.getenv("LOCALAPPDATA"), "FMS", "finance-system-1.0").toRealPath();
        Path receipt = receiptFile.toRealPath();
        require(receipt.startsWith(allowedRoot) && receipt.getFileName().toString().equals("receipt.json")
            && receipt.getParent().getFileName().toString().matches("tenant-period-backup-[a-f0-9]{32}"));
        JsonNode data = JSON.readTree(Files.readString(receipt));
        phase = "backup-objects";
        require("finance_test".equals(data.path("database").asText())
            && data.path("digest_schema_version").asInt(-1) == 2
            && data.path("programmable_object_count").asInt(-1) == 0);
        require(number(connection, "SELECT (SELECT COUNT(*) FROM information_schema.triggers WHERE trigger_schema=DATABASE())"
            + "+(SELECT COUNT(*) FROM information_schema.routines WHERE routine_schema=DATABASE())"
            + "+(SELECT COUNT(*) FROM information_schema.events WHERE event_schema=DATABASE())"
            + "+(SELECT COUNT(*) FROM information_schema.views WHERE table_schema=DATABASE())") == 0);
        Path backup = Path.of(data.path("backup_path").asText()).toRealPath();
        phase = "backup-file";
        require(backup.getParent().equals(receipt.getParent()) && backup.getFileName().toString().equals("finance_test.sql"));
        require(Files.size(backup) > 0 && Files.size(backup) == data.path("backup_size").asLong(-1));
        Duration age = Duration.between(Instant.parse(data.path("created_utc").asText()), Instant.now());
        phase = "backup-age";
        require(!age.isNegative() && age.compareTo(Duration.ofMinutes(30)) <= 0);
        MessageDigest hash = MessageDigest.getInstance("SHA-256");
        try (var input = Files.newInputStream(backup)) {
            byte[] bytes = new byte[8192]; int size;
            while ((size = input.read(bytes)) != -1) hash.update(bytes, 0, size);
        }
        phase = "backup-hash";
        require(java.util.HexFormat.of().formatHex(hash.digest()).equalsIgnoreCase(data.path("backup_sha256").asText()));
        phase = "backup-source";
        require(sourceDigest(connection, data.path("source_segments")).equals(data.path("source_sha256").asText()));
    }

    private static String sourceDigest(Connection connection, JsonNode expectedSegments) throws Exception {
        List<String> names = new ArrayList<>();
        try (var statement = connection.createStatement(); var rows = statement.executeQuery("SELECT table_name FROM information_schema.tables WHERE table_schema=DATABASE() AND table_type='BASE TABLE' ORDER BY table_name")) {
            while (rows.next()) { String name = rows.getString(1); require(name.matches("[a-zA-Z0-9_]{1,64}")); names.add(name); }
        }
        require(!names.isEmpty());
        MessageDigest hash = MessageDigest.getInstance("SHA-256");
        StringBuilder segment = new StringBuilder();
        String tableNames = names.stream().map(name -> "`finance_test`.`" + name + "`")
            .collect(java.util.stream.Collectors.joining(","));
        try (var statement = connection.createStatement(); var rows = statement.executeQuery("CHECKSUM TABLE " + tableNames)) {
            for (String name : names) {
                require(rows.next() && rows.getObject(2) != null
                    && ("finance_test." + name).equals(rows.getString(1)));
                String checksum = rows.getString(2);
                String line = name + ":" + checksum + "\n";
                segment.append(line);
                hash.update(line.getBytes(StandardCharsets.UTF_8));
            }
            require(!rows.next());
        }
        requireSegment("D", segment, expectedSegments);
        String[][] schemaQueries = {
            {"T", "SELECT HEX(CAST(JSON_ARRAY(table_name,engine,table_collation,row_format,create_options,table_comment,auto_increment) AS CHAR)) FROM information_schema.tables WHERE table_schema='finance_test' AND table_type='BASE TABLE' ORDER BY table_name"},
            {"C", "SELECT HEX(CAST(JSON_ARRAY(table_name,ordinal_position,column_name,column_type,is_nullable,column_default,extra,collation_name,column_comment,generation_expression) AS CHAR)) FROM information_schema.columns WHERE table_schema='finance_test' ORDER BY table_name,ordinal_position"},
            {"I", "SELECT HEX(CAST(JSON_ARRAY(table_name,index_name,seq_in_index,column_name,sub_part,collation,index_type,non_unique,is_visible,index_comment) AS CHAR)) FROM information_schema.statistics WHERE table_schema='finance_test' ORDER BY table_name,index_name,seq_in_index"},
            {"K", "SELECT HEX(CAST(JSON_ARRAY(table_name,constraint_name,ordinal_position,column_name,referenced_table_schema,referenced_table_name,referenced_column_name) AS CHAR)) FROM information_schema.key_column_usage WHERE table_schema='finance_test' ORDER BY table_name,constraint_name,ordinal_position"},
            {"R", "SELECT HEX(CAST(JSON_ARRAY(table_name,constraint_name,unique_constraint_name,match_option,update_rule,delete_rule) AS CHAR)) FROM information_schema.referential_constraints WHERE constraint_schema='finance_test' ORDER BY table_name,constraint_name"},
            {"P", "SELECT HEX(CAST(JSON_ARRAY(table_name,partition_name,subpartition_name,partition_ordinal_position,subpartition_ordinal_position,partition_method,subpartition_method,partition_expression,subpartition_expression,partition_description,tablespace_name) AS CHAR)) FROM information_schema.partitions WHERE table_schema='finance_test' ORDER BY table_name,partition_ordinal_position,subpartition_ordinal_position"}
        };
        for (String[] query : schemaQueries) {
            segment.setLength(0);
            try (var statement = connection.createStatement(); var rows = statement.executeQuery(query[1])) {
                while (rows.next()) {
                    String row = rows.getString(1);
                    require(row != null && row.matches("[A-F0-9]+"));
                    String line = query[0] + ":" + row + "\n";
                    segment.append(line);
                    hash.update(line.getBytes(StandardCharsets.UTF_8));
                }
            }
            requireSegment(query[0], segment, expectedSegments);
        }
        return java.util.HexFormat.of().formatHex(hash.digest());
    }

    private static void requireSegment(String key, StringBuilder segment, JsonNode expected) throws Exception {
        phase = "backup-source-" + key;
        String actual = java.util.HexFormat.of().formatHex(
            MessageDigest.getInstance("SHA-256").digest(segment.toString().getBytes(StandardCharsets.UTF_8)));
        require(actual.equals(expected.path(key).asText()));
    }

    private static boolean exists(Connection connection) throws Exception {
        return number(connection, "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='tenant_creation_reservation'") != 0;
    }

    private static void requireStructure(Connection connection) throws Exception {
        phase = "structure";
        try (var statement = connection.createStatement(); var rows = statement.executeQuery("SELECT engine,table_collation,table_type,table_comment FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='tenant_creation_reservation'")) {
            require(rows.next() && "InnoDB".equals(rows.getString(1)) && "utf8mb4_unicode_ci".equals(rows.getString(2))
                && "BASE TABLE".equals(rows.getString(3)) && "平台企业创建预留身份事实".equals(rows.getString(4)) && !rows.next());
        }
        List<String> names = List.of("id", "tenant_code", "created_by_user_id", "operation_id", "capability_sha256",
            "template_catalog_sha256", "state", "expires_at", "create_time", "update_time");
        List<String> types = List.of("bigint", "varchar", "bigint", "char", "char", "char", "varchar", "datetime", "datetime", "datetime");
        try (var statement = connection.createStatement(); var rows = statement.executeQuery("SELECT column_name,data_type,is_nullable,character_maximum_length,datetime_precision,column_default,extra,collation_name,column_comment,generation_expression FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='tenant_creation_reservation' ORDER BY ordinal_position")) {
            for (int index = 0; index < names.size(); index++) {
                require(rows.next() && names.get(index).equals(rows.getString(1)) && types.get(index).equals(rows.getString(2))
                    && "NO".equals(rows.getString(3)) && rows.getString(9) != null && !rows.getString(9).isBlank()
                    && (rows.getString(10) == null || rows.getString(10).isEmpty()));
                if (index == 1 || index == 6) require(rows.getInt(4) == (index == 1 ? 32 : 16));
                if (index >= 3 && index <= 5) require(rows.getInt(4) == (index == 3 ? 36 : 64));
                if (index >= 7) require(rows.getInt(5) == 6);
                if (index == 0) require("auto_increment".equalsIgnoreCase(rows.getString(7)));
                else if (index < 8) require(rows.getString(6) == null && rows.getString(7).isEmpty());
                else require("CURRENT_TIMESTAMP(6)".equalsIgnoreCase(rows.getString(6))
                    && (index == 8 ? "" : "on update CURRENT_TIMESTAMP(6)").equalsIgnoreCase(
                        rows.getString(7).replaceFirst("(?i)^DEFAULT_GENERATED\\s*", "")));
                if (index == 1 || (index >= 3 && index <= 6)) require("utf8mb4_unicode_ci".equals(rows.getString(8)));
            }
            require(!rows.next());
        }
        List<String> indexes = List.of("PRIMARY:id", "uk_operation_id:operation_id", "uk_tenant_code:tenant_code");
        try (var statement = connection.createStatement(); var rows = statement.executeQuery("SELECT index_name,column_name,seq_in_index,sub_part,index_type,non_unique FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='tenant_creation_reservation' ORDER BY index_name,seq_in_index")) {
            for (String index : indexes) {
                require(rows.next() && index.equals(rows.getString(1) + ":" + rows.getString(2))
                    && rows.getInt(3) == 1 && rows.getObject(4) == null
                    && "BTREE".equals(rows.getString(5)) && rows.getInt(6) == 0);
            }
            require(!rows.next());
        }
        require(number(connection, "SELECT COUNT(*) FROM information_schema.triggers WHERE trigger_schema=DATABASE() AND event_object_table='tenant_creation_reservation'") == 0);
        require(number(connection, "SELECT COUNT(*) FROM information_schema.key_column_usage WHERE table_schema=DATABASE() AND table_name='tenant_creation_reservation' AND referenced_table_name IS NOT NULL") == 0);
        require(number(connection, "SELECT COUNT(*) FROM tenant_creation_reservation WHERE state NOT IN ('PREPARING','COMPLETED') OR capability_sha256 NOT REGEXP '^[a-f0-9]{64}$' OR template_catalog_sha256 NOT REGEXP '^[a-f0-9]{64}$'") == 0);
    }

    private static long number(Connection connection, String sql) throws Exception {
        try (var statement = connection.createStatement(); ResultSet rows = statement.executeQuery(sql)) {
            require(rows.next()); return rows.getLong(1);
        }
    }

    private static void require(boolean valid) { if (!valid) throw new IllegalStateException(); }
}
