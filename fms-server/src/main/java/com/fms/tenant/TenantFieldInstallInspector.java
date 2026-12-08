package com.fms.tenant;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.ResultSet;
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

/** 字段表维护的只读起点核查；结果不是写入授权，也不持有数据库连接。 */
final class TenantFieldInstallInspector {
    static final String JDBC_URL = "jdbc:mysql://127.0.0.1:3306/finance_test"
        + "?useSSL=false&allowPublicKeyRetrieval=true&allowMultiQueries=false";
    static final String DATABASE_SQL = "SELECT DATABASE() AS database_name, @@port AS port,"
        + " @@version AS version, @@server_uuid AS server_uuid,"
        + " @@lower_case_table_names AS lower_case_table_names, CONNECTION_ID() AS connection_id";
    static final String INVENTORY_SQL = "SELECT TABLE_NAME, TABLE_TYPE, ENGINE FROM information_schema.TABLES"
        + " WHERE TABLE_SCHEMA=DATABASE() ORDER BY BINARY TABLE_NAME";
    static final String DIRECTORY_SQL = """
        SELECT t.id, t.tenant_code, t.status,
               f.tenant_id AS fence_id, f.tenant_code AS fence_code,
               f.fence_key, f.status AS fence_status,
               r.tenant_id AS registry_id, r.tenant_code AS registry_code, r.retired_at,
               (SELECT COUNT(*) FROM fms_tenant_identity_registry a
                WHERE a.tenant_code=t.tenant_code AND a.retired_at IS NULL) AS active_identity_count
        FROM tenant t
        LEFT JOIN fms_tenant_lifecycle_fence f ON f.tenant_code=t.tenant_code
        LEFT JOIN fms_tenant_identity_registry r ON r.tenant_id=t.id
        ORDER BY t.id
        """;
    private static final String DANGLING_IDENTITY_SQL = """
        SELECT (SELECT COUNT(*) FROM fms_tenant_identity_registry r
                LEFT JOIN tenant t ON t.id=r.tenant_id
                WHERE r.retired_at IS NULL
                  AND (t.id IS NULL OR BINARY r.tenant_code<>BINARY t.tenant_code))
             + (SELECT COUNT(*) FROM fms_tenant_lifecycle_fence f
                LEFT JOIN tenant t ON t.id=f.tenant_id
                WHERE t.id IS NULL OR BINARY f.tenant_code<>BINARY t.tenant_code) AS dangling_count
        """;
    private static final Pattern HEADER = Pattern.compile("(?is)^\\s*CREATE\\s+(?:TEMPORARY\\s+)?TABLE\\s+`([^`]+)`");
    private static final Set<String> IDENTITY_TABLES = Set.of(
        "tenant", "fms_tenant_identity_registry", "fms_tenant_lifecycle_fence");
    private static final Set<String> PRESERVED_GLOBAL_TABLES = Set.of(
        "fms_repository_state", "fms_audit_event", "fms_audit_event_archive");

    record Database(String name, int port, String version, String serverUuid, int lowerCaseTableNames) {}
    record Table(String type, String engine) {}
    record Version(String sha256, String createTime) {}
    record KeptTable(String structureSha256, String checksum) {}
    record Tenant(TenantDirectoryIdentity identity, Map<String, String> originalStructures,
            Map<String, Version> originalVersions, String fieldState, long fieldRows) {}
    record Inspection(int formatVersion, String packageManifestSha256, Database database,
            long connectionId, Map<String, Table> originalInventory, List<String> keepTables,
            List<String> unavailablePublicTables, List<Tenant> tenants) {}
    enum Refusal {
        CONNECTION_BOUNDARY, DATABASE_IDENTITY, INVENTORY_SHAPE, OBJECT_SET, DANGLING_IDENTITY,
        DIRECTORY_RELATION, BASELINE_STRUCTURE, FIELD_STRUCTURE, VERSION_RECORDS, FIELD_STATE,
        SOURCE_CHANGED, METADATA_RESULT
    }
    private static final class Refused extends SQLException {
        private final Refusal reason;
        private Refused(Refusal reason) {
            super("TENANT_FIELD_INSPECTION_REJECTED", "FMS01");
            this.reason = reason;
        }
    }

    static String refusalReason(Exception failure) {
        return failure instanceof Refused refused ? refused.reason.name()
            : failure instanceof SQLException ? "JDBC_FAILURE" : "COMMAND_FAILURE";
    }

    static Inspection inspect(Connection connection, TenantFieldInstallPackage installPackage) throws SQLException {
        if (!connection.isReadOnly() || !connection.getAutoCommit()
            || !JDBC_URL.equals(connection.getMetaData().getURL())) throw rejected(Refusal.CONNECTION_BOUNDARY);
        Database database;
        long connectionId;
        try (var statement = connection.createStatement(); var rows = statement.executeQuery(DATABASE_SQL)) {
            if (!rows.next()) throw rejected();
            database = new Database(rows.getString("database_name"), rows.getInt("port"), rows.getString("version"),
                rows.getString("server_uuid"), rows.getInt("lower_case_table_names"));
            connectionId = rows.getLong("connection_id");
            if (!"finance_test".equals(database.name()) || database.port() != 3306
                || !"8.0.12".equals(database.version()) || connectionId <= 0
                || database.serverUuid() == null || !database.serverUuid().matches("[0-9a-fA-F-]{36}")
                || (database.lowerCaseTableNames() != 0 && database.lowerCaseTableNames() != 1)
                || rows.next()) throw rejected(Refusal.DATABASE_IDENTITY);
        }
        Map<String, Table> inventory = inventory(connection);
        if (!inventory.keySet().containsAll(IDENTITY_TABLES)) throw rejected(Refusal.OBJECT_SET);
        List<String> unavailablePublicTables = installPackage.publicTables().stream()
            .filter(name -> !inventory.containsKey(name)).sorted().toList();
        List<TenantDirectoryIdentity> identities = identities(connection);
        Set<String> expected = new HashSet<>(installPackage.publicTables());
        Set<String> enterpriseTargets = new HashSet<>();
        List<String> currentPrefixes = new ArrayList<>();
        expected.add("flyway_schema_history");
        for (var identity : identities) {
            String prefix = identity.tenantCode().toLowerCase(Locale.ROOT) + "_";
            currentPrefixes.add(prefix);
            for (String name : installPackage.baselineReferences().keySet()) enterpriseTargets.add(prefix + name);
            enterpriseTargets.add(prefix + "role_field_permission");
        }
        if (PRESERVED_GLOBAL_TABLES.stream().anyMatch(name -> inventory.containsKey(name)
            && enterpriseTargets.contains(name))) throw rejected(Refusal.OBJECT_SET);
        expected.addAll(enterpriseTargets);
        // 原有非目标对象只保全；当前企业前缀内的未知对象不能借Keep绕过。
        boolean unknownCurrentObject = inventory.keySet().stream().anyMatch(name -> !expected.contains(name)
            && currentPrefixes.stream().anyMatch(prefix -> name.toLowerCase(Locale.ROOT).startsWith(prefix)));
        if (unknownCurrentObject) {
            throw rejected(Refusal.OBJECT_SET);
        }
        List<Tenant> tenants = new ArrayList<>();
        Set<String> keep = new java.util.TreeSet<>(inventory.keySet());
        for (var identity : identities) {
            String prefix = identity.tenantCode().toLowerCase(Locale.ROOT) + "_";
            Map<String, String> structures = new TreeMap<>();
            for (var reference : installPackage.baselineReferences().entrySet()) {
                String physical = prefix + reference.getKey();
                if (!inventory.containsKey(physical)) throw rejected(Refusal.BASELINE_STRUCTURE);
                String actual = showCreate(connection, physical);
                requireStructure(actual, physical, reference.getValue(), Refusal.BASELINE_STRUCTURE);
                structures.put(physical, digest(actual));
            }
            Map<String, Version> versions = versions(connection, prefix + "schema_version");
            String field = prefix + "role_field_permission";
            Version version = versions.get(TenantFieldInstallPackage.TEMPLATE_CODE);
            boolean present = inventory.containsKey(field);
            long fieldRows = 0;
            if (present) {
                requireStructure(showCreate(connection, field), field, installPackage.fieldReference(), Refusal.FIELD_STRUCTURE);
                if (version == null || !TenantFieldInstallPackage.SOURCE_SHA256.equals(version.sha256())) throw rejected(Refusal.FIELD_STATE);
                try (var statement = connection.createStatement();
                        var rows = statement.executeQuery("SELECT COUNT(*) FROM `" + field + "`")) {
                    if (!rows.next() || (fieldRows = rows.getLong(1)) < 0 || rows.next()) throw rejected();
                }
            } else if (version != null) {
                throw rejected(Refusal.FIELD_STATE);
            }
            if (!present) {
                keep.remove(prefix + "schema_version");
            }
            tenants.add(new Tenant(identity, Map.copyOf(structures), versions, present ? "INSTALLED" : "ABSENT", fieldRows));
        }
        if (!inventory.equals(inventory(connection)) || !identities.equals(identities(connection))) throw rejected(Refusal.SOURCE_CHANGED);
        return new Inspection(1, TenantFieldInstallPackage.MANIFEST_SHA256, database,
            connectionId, inventory, List.copyOf(keep), unavailablePublicTables, List.copyOf(tenants));
    }

    static List<TenantDirectoryIdentity> identities(Connection connection) throws SQLException {
        try (var statement = connection.createStatement(); var rows = statement.executeQuery(DANGLING_IDENTITY_SQL)) {
            if (!rows.next() || rows.getLong(1) != 0 || rows.wasNull() || rows.next()) throw rejected(Refusal.DANGLING_IDENTITY);
        }
        List<TenantDirectoryIdentity> result = new ArrayList<>();
        Set<Long> ids = new HashSet<>();
        Set<String> prefixes = new HashSet<>();
        try (var statement = connection.createStatement(); var rows = statement.executeQuery(DIRECTORY_SQL)) {
            while (rows.next()) {
                Timestamp retired = rows.getTimestamp("retired_at");
                int count = rows.getInt("active_identity_count");
                Integer active = rows.wasNull() ? null : count;
                var identity = new TenantDirectoryIdentity(nullableLong(rows, "id"), rows.getString("tenant_code"),
                    rows.getString("status"), nullableLong(rows, "fence_id"), rows.getString("fence_code"),
                    rows.getString("fence_key"), rows.getString("fence_status"), nullableLong(rows, "registry_id"),
                    rows.getString("registry_code"), retired == null ? null : retired.toLocalDateTime(), active);
                try { identity.requireConsistent(); }
                catch (TenantLifecycleFenceException invalid) { throw rejected(Refusal.DIRECTORY_RELATION); }
                if (!ids.add(identity.id()) || !prefixes.add(identity.tenantCode().toLowerCase(Locale.ROOT))) throw rejected(Refusal.DIRECTORY_RELATION);
                result.add(identity);
            }
        }
        return List.copyOf(result);
    }

    private static Long nullableLong(ResultSet rows, String name) throws SQLException {
        long value = rows.getLong(name);
        return rows.wasNull() ? null : value;
    }

    static Map<String, Table> inventory(Connection connection) throws SQLException {
        Map<String, Table> result = new TreeMap<>();
        try (var statement = connection.createStatement(); var rows = statement.executeQuery(INVENTORY_SQL)) {
            while (rows.next()) {
                String name = rows.getString("TABLE_NAME");
                String type = rows.getString("TABLE_TYPE");
                String engine = rows.getString("ENGINE");
                if (name == null || !name.matches("[a-zA-Z0-9_]{1,64}") || !"BASE TABLE".equals(type)
                    || !"InnoDB".equals(engine) || result.put(name, new Table(type, engine)) != null) throw rejected(Refusal.INVENTORY_SHAPE);
            }
        }
        return Map.copyOf(result);
    }

    static Map<String, Version> versions(Connection connection, String table) throws SQLException {
        Map<String, Version> result = new TreeMap<>();
        Set<String> codes = new HashSet<>();
        try (var statement = connection.createStatement(); var rows = statement.executeQuery(
                "SELECT template_code, template_sha256, create_time FROM `" + table + "` ORDER BY BINARY template_code")) {
            while (rows.next()) {
                String code = rows.getString("template_code");
                String sha = rows.getString("template_sha256");
                Timestamp time = rows.getTimestamp("create_time");
                if (code == null || !code.matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,63}") || !code.endsWith(".sql")
                    || sha == null || !sha.matches("[A-Fa-f0-9]{64}") || time == null
                    || !codes.add(code.toLowerCase(Locale.ROOT))) throw rejected(Refusal.VERSION_RECORDS);
                if (code.equalsIgnoreCase(TenantFieldInstallPackage.TEMPLATE_CODE)
                    && !code.equals(TenantFieldInstallPackage.TEMPLATE_CODE)) throw rejected(Refusal.VERSION_RECORDS);
                result.put(code, new Version(sha, time.toLocalDateTime().toString()));
            }
        }
        return Map.copyOf(result);
    }

    /** 与原备份 CHECKSUM 筛查同口径；持续停写及外层完整元数据摘要仍须独立成立。 */
    static Map<String, KeptTable> keep(Connection connection, List<String> tables) throws SQLException {
        var result = new TreeMap<String, KeptTable>();
        for (String table : tables) {
            if (table == null || !table.matches("[A-Za-z0-9_]{1,64}") || result.containsKey(table)) throw rejected(Refusal.OBJECT_SET);
            String checksum;
            try (var statement = connection.createStatement(); var rows = statement.executeQuery("CHECKSUM TABLE `finance_test`.`" + table + "`")) {
                if (!rows.next() || !("finance_test." + table).equals(rows.getString(1))
                        || (checksum = rows.getString(2)) == null || !checksum.matches("[0-9]{1,20}") || rows.next()) throw rejected(Refusal.METADATA_RESULT);
            }
            result.put(table, new KeptTable(digest(showCreate(connection, table)), checksum));
        }
        return Map.copyOf(result);
    }

    static String showCreate(Connection connection, String physical) throws SQLException {
        try (var statement = connection.createStatement();
                var rows = statement.executeQuery("SHOW CREATE TABLE `" + physical + "`")) {
            if (!rows.next()) throw rejected();
            String result = rows.getString(2);
            if (result == null || rows.next()) throw rejected();
            return result;
        }
    }

    private static void requireStructure(String actual, String physical, String reference, Refusal reason) throws SQLException {
        try {
            var header = HEADER.matcher(reference);
            if (!header.find() || !TenantTableStructure.canonicalShowCreate(actual, physical)
                    .equals(TenantTableStructure.canonicalShowCreate(reference, header.group(1)))) throw rejected(reason);
        } catch (TenantLifecycleFenceException invalid) {
            throw rejected(reason);
        }
    }

    private static String digest(String value) {
        return TenantFieldInstallPackage.sha256(value.getBytes(StandardCharsets.UTF_8));
    }

    private static SQLException rejected() { return rejected(Refusal.METADATA_RESULT); }
    private static SQLException rejected(Refusal reason) { return new Refused(reason); }
}
