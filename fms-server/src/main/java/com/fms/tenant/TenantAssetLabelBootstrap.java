package com.fms.tenant;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HexFormat;
import java.util.List;

/** 新装与合法升级共用不可变的两种内置布局；应用事务和迁移事务均使用调用者已经绑定的连接。 */
final class TenantAssetLabelBootstrap {
    private static final String RESOURCE = "/asset-labels/builtin-v1.json";
    private static final String RESOURCE_SHA256 = "A9AD686399D6BAE6BF42513747BE53CB4E48C511BF5D00EF6FC6E75EC62CE094";
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final List<String> CODES = List.of("BARCODE", "QR");

    private TenantAssetLabelBootstrap() {}

    static void install(Connection connection, String physicalTable) throws SQLException {
        if (connection.getAutoCommit()) throw invalid();
        String table = table(physicalTable);
        JsonNode source = source();
        requireCount(connection, table, 0);
        for (String code : CODES) {
            String content = source.get(code).toString();
            long master;
            try (var insert = connection.prepareStatement("INSERT INTO " + table
                    + " (record_kind, template_code, built_in, enabled, revision, content_json, created_at_utc)"
                    + " VALUES ('TEMPLATE', ?, 1, 1, 1, ?, UTC_TIMESTAMP(6))", Statement.RETURN_GENERATED_KEYS)) {
                insert.setBytes(1, code.getBytes(StandardCharsets.US_ASCII));
                insert.setString(2, content);
                master = insertedId(insert);
            }
            long version;
            try (var insert = connection.prepareStatement("INSERT INTO " + table
                    + " (record_kind, template_id, version_no, content_json, created_at_utc)"
                    + " VALUES ('VERSION', ?, 1, ?, UTC_TIMESTAMP(6))", Statement.RETURN_GENERATED_KEYS)) {
                insert.setLong(1, master);
                insert.setString(2, content);
                version = insertedId(insert);
            }
            try (var activate = connection.prepareStatement("UPDATE " + table + " SET current_version_id=?"
                    + " WHERE id=? AND record_kind='TEMPLATE' AND revision=1 AND current_version_id IS NULL")) {
                activate.setLong(1, version);
                activate.setLong(2, master);
                if (activate.executeUpdate() != 1 || activate.getWarnings() != null) throw invalid();
            }
        }
        verify(connection, physicalTable, true);
    }

    static void verify(Connection connection, String physicalTable, boolean justInstalled) throws SQLException {
        String table = table(physicalTable);
        JsonNode source = source();
        if (justInstalled) requireCount(connection, table, CODES.size() * 2L);
        try (var select = connection.prepareStatement("SELECT m.id, m.enabled, m.revision, m.content_json AS draft,"
                + " v.id AS version_id, v.content_json AS published FROM " + table + " m JOIN " + table + " v"
                + " ON v.id=m.current_version_id AND v.record_kind='VERSION' AND v.template_id=m.id AND v.version_no=1"
                + " WHERE m.record_kind='TEMPLATE' AND m.built_in=1 AND m.template_code=?")) {
            for (String code : CODES) {
                select.setBytes(1, code.getBytes(StandardCharsets.US_ASCII));
                try (var rows = select.executeQuery()) {
                    if (!rows.next() || rows.getLong("id") <= 0 || rows.getLong("version_id") <= 0
                        || rows.getLong("revision") <= 0 || rows.getObject("enabled") == null
                        || rows.getInt("enabled") < 0 || rows.getInt("enabled") > 1
                        || justInstalled && (rows.getLong("revision") != 1 || rows.getInt("enabled") != 1)
                        || !source.get(code).equals(parse(rows.getString("draft")))
                        || !source.get(code).equals(parse(rows.getString("published"))) || rows.next()) throw invalid();
                }
            }
        }
    }

    private static long insertedId(java.sql.PreparedStatement statement) throws SQLException {
        if (statement.executeUpdate() != 1 || statement.getWarnings() != null) throw invalid();
        try (var rows = statement.getGeneratedKeys()) {
            if (!rows.next()) throw invalid();
            long id = rows.getLong(1);
            if (id <= 0 || rows.next()) throw invalid();
            return id;
        }
    }

    private static void requireCount(Connection connection, String table, long expected) throws SQLException {
        try (var statement = connection.createStatement(); var rows = statement.executeQuery("SELECT COUNT(*) FROM " + table)) {
            if (!rows.next() || rows.getLong(1) != expected || rows.next()) throw invalid();
        }
    }

    private static String table(String physicalTable) throws SQLException {
        if (physicalTable == null || physicalTable.length() > 64
            || !physicalTable.matches("[a-z][a-z0-9_]*_asset_label_record")) throw invalid();
        return "`" + physicalTable + "`";
    }

    private static JsonNode source() throws SQLException {
        try (var stream = TenantAssetLabelBootstrap.class.getResourceAsStream(RESOURCE)) {
            if (stream == null) throw invalid();
            byte[] bytes = stream.readAllBytes();
            String sha = HexFormat.of().withUpperCase().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
            if (!RESOURCE_SHA256.equals(sha)) throw invalid();
            return JSON.readTree(bytes);
        } catch (IOException | NoSuchAlgorithmException failure) {
            throw invalid();
        }
    }

    private static JsonNode parse(String value) throws SQLException {
        if (value == null) throw invalid();
        try {
            return JSON.readTree(value);
        } catch (IOException failure) {
            throw invalid();
        }
    }

    private static SQLException invalid() {
        return new SQLException("企业资产标签初始版缺失或与已确认布局不一致", "FMS01");
    }
}
