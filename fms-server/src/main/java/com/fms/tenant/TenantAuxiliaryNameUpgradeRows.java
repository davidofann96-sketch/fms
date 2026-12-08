package com.fms.tenant;

import com.fms.auxiliary.AuxiliaryValueNameKey;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.regex.Pattern;

/** 固定辅助值升级的行保全与投影。调用方持有停写窗口并负责结构校验及事务提交。 */
final class TenantAuxiliaryNameUpgradeRows {
    record Witness(long rowCount, String factsSha256) {}
    record Prepared(Witness values, long pendingRows) {}

    private enum Shape { ORIGINAL, PREPARED, FINAL }

    private static final String SUFFIX = "_auxiliary_value";
    private static final int BATCH_SIZE = 128;
    private static final Pattern WATERMARK = Pattern.compile("(?:^| )AUTO_INCREMENT=([1-9][0-9]*)(?= |$)");
    private static final byte[] ALGORITHM = AuxiliaryValueNameKey.ALGORITHM_VERSION.getBytes(StandardCharsets.US_ASCII);
    private static final String FACTS = """
        v.value_id,CAST(v.dim_code AS BINARY),CAST(v.value_code AS BINARY),CAST(v.value_name AS BINARY),
        CAST(v.parent_group_id AS BINARY),CAST(v.enabled AS BINARY),CAST(v.remark AS BINARY),
        CAST(v.used_by_json AS BINARY),CAST(v.original_updated_at_iso AS BINARY),
        CAST(v.create_time AS BINARY),CAST(v.update_time AS BINARY),t.dim_code IS NOT NULL
        """;

    private TenantAuxiliaryNameUpgradeRows() {}

    static Witness inspectOriginal(Connection connection, String physicalTable) throws Exception {
        return inspect(connection, physicalTable, Shape.ORIGINAL).values();
    }

    static Witness inspectPrepared(Connection connection, String physicalTable, boolean requireProjected) throws Exception {
        var prepared = inspectPrepared(connection, physicalTable);
        require(!requireProjected || prepared.pendingRows() == 0);
        return prepared.values();
    }

    static Prepared inspectPrepared(Connection connection, String physicalTable) throws Exception {
        return inspect(connection, physicalTable, Shape.PREPARED);
    }

    static Witness inspectFinal(Connection connection, String physicalTable) throws Exception {
        return inspect(connection, physicalTable, Shape.FINAL).values();
    }

    static void project(Connection connection, String physicalTable, Witness expected) throws Exception {
        try {
            require(expected != null && !connection.getAutoCommit() && !connection.isReadOnly());
            require(expected.equals(inspectPrepared(connection, physicalTable, false)));
            projectMissing(connection, physicalTable);
            require(expected.equals(inspectPrepared(connection, physicalTable, true)));
        } catch (Exception failure) {
            // 驱动异常可能带有名称、编码或 SQL，只向升级入口返回固定原因。
            throw refused();
        }
    }

    private static Prepared inspect(Connection connection, String table, Shape shape)
        throws Exception {
        try {
            require(table != null && table.matches("[a-z0-9]{1,32}" + SUFFIX));
            String types = table.substring(0, table.length() - SUFFIX.length()) + "_auxiliary_type";
            var digest = MessageDigest.getInstance("SHA-256");
            field(digest, "auxiliary-value-name-upgrade-v1".getBytes(StandardCharsets.US_ASCII));
            field(digest, table.getBytes(StandardCharsets.US_ASCII));
            field(digest, nextId(connection, table));
            long count = 0;
            long pending = 0;
            long previousId = 0;
            String projection = shape == Shape.ORIGINAL ? "" : ",v.value_name_n1_key,CAST(v.value_name_n1_version AS BINARY)";
            String sql = "SELECT " + FACTS + projection + " FROM `" + table + "` v LEFT JOIN `" + types + "` t"
                + " ON t.dim_code=v.dim_code AND BINARY t.dim_code=BINARY v.dim_code ORDER BY v.value_id";
            try (var statement = connection.prepareStatement(sql)) {
                statement.setFetchSize(Integer.MIN_VALUE);
                try (var rows = statement.executeQuery()) {
                    while (rows.next()) {
                        long id = rows.getLong(1);
                        require(id > previousId && rows.getBoolean(12));
                        previousId = id;
                        field(digest, ByteBuffer.allocate(Long.BYTES).putLong(id).array());
                        byte[] dimension = rows.getBytes(2);
                        byte[] code = rows.getBytes(3);
                        byte[] name = rows.getBytes(4);
                        require(!utf8(dimension).isBlank() && code != null && code.length <= 256 && !utf8(code).isBlank());
                        byte[] key = AuxiliaryValueNameKey.forStoredName(utf8(name));
                        require(key.length > 0);
                        field(digest, dimension);
                        field(digest, code);
                        field(digest, name);
                        for (int column = 5; column <= 11; column++) field(digest, rows.getBytes(column));
                        if (shape != Shape.ORIGINAL) {
                            byte[] stored = rows.getBytes(13);
                            byte[] version = rows.getBytes(14);
                            boolean unprojected = stored == null && version == null;
                            if (shape == Shape.PREPARED && unprojected) {
                                pending = Math.incrementExact(pending);
                            } else {
                                require(Arrays.equals(key, stored) && Arrays.equals(ALGORITHM, version));
                            }
                        }
                        count = Math.incrementExact(count);
                    }
                }
                require(statement.getWarnings() == null);
            }
            return new Prepared(new Witness(count, HexFormat.of().withUpperCase().formatHex(digest.digest())), pending);
        } catch (Exception failure) {
            throw refused();
        }
    }

    private static void projectMissing(Connection connection, String table) throws Exception {
        String readSql = "SELECT value_id,CAST(value_name AS BINARY) FROM `" + table + "`"
            + " WHERE value_id>? AND value_name_n1_key IS NULL AND value_name_n1_version IS NULL ORDER BY value_id LIMIT ?";
        String updateSql = "UPDATE `" + table + "` SET value_name_n1_key=?,value_name_n1_version=?,update_time=update_time"
            + " WHERE value_id=? AND BINARY value_name=? AND value_name_n1_key IS NULL AND value_name_n1_version IS NULL";
        try (var read = connection.prepareStatement(readSql); var update = connection.prepareStatement(updateSql)) {
            long after = 0;
            while (true) {
                var batch = new ArrayList<Projection>(BATCH_SIZE);
                read.setLong(1, after);
                read.setInt(2, BATCH_SIZE);
                try (var rows = read.executeQuery()) {
                    while (rows.next()) {
                        long id = rows.getLong(1);
                        require(id > after);
                        byte[] name = rows.getBytes(2);
                        byte[] key = AuxiliaryValueNameKey.forStoredName(utf8(name));
                        require(key.length > 0);
                        batch.add(new Projection(id, name, key));
                        after = id;
                    }
                }
                require(read.getWarnings() == null);
                if (batch.isEmpty()) return;
                for (var row : batch) {
                    update.setBytes(1, row.key());
                    update.setString(2, AuxiliaryValueNameKey.ALGORITHM_VERSION);
                    update.setLong(3, row.id());
                    update.setBytes(4, row.name());
                    require(update.executeUpdate() == 1 && update.getWarnings() == null);
                }
            }
        }
    }

    static byte[] nextId(Connection connection, String table) throws SQLException {
        require(table != null && table.matches("[a-z0-9]{1,32}_(?:auxiliary_value|auxiliary_rule)"));
        try (var statement = connection.createStatement();
             var rows = statement.executeQuery("SHOW CREATE TABLE `" + table + "`")) {
            require(rows.next() && table.equals(rows.getString(1)));
            String ddl = rows.getString(2);
            int options = ddl.lastIndexOf("\n) ENGINE=InnoDB");
            require(options >= 0 && !rows.next());
            String tail = ddl.substring(options + 2);
            int comment = tail.indexOf(" COMMENT=");
            if (comment >= 0) tail = tail.substring(0, comment);
            var match = WATERMARK.matcher(tail);
            if (match.find()) return match.group(1).getBytes(StandardCharsets.US_ASCII);
            require(!tail.contains("AUTO_INCREMENT"));
            return new byte[]{'1'};
        }
    }

    private static String utf8(byte[] bytes) throws CharacterCodingException {
        require(bytes != null);
        return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
    }

    private static void field(MessageDigest digest, byte[] value) {
        digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(value == null ? -1 : value.length).array());
        if (value != null) digest.update(value);
    }

    private static void require(boolean valid) {
        if (!valid) throw refused();
    }

    private static IllegalStateException refused() {
        return new IllegalStateException("辅助值原数据或名称键无法无损核对");
    }

    private record Projection(long id, byte[] name, byte[] key) {}
}
