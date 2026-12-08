package com.fms.fund;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.regex.Pattern;

/** 具名资金表升级的行转换。调用方绑定企业与物理表、隔离写入，并负责整个转换事务的提交或回滚。 */
public final class BankAccountUpgradeRows {
    public record Witness(long accountCount, long bankCount, String logicalSha256) {}

    private enum Shape { ORIGINAL, EXPANDED, FINAL }
    private static final byte[] BANK = "BANK".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] CASH = "CASH".getBytes(StandardCharsets.US_ASCII);
    private static final int PAGE_SIZE = 128;
    private static final Pattern WATERMARK = Pattern.compile("(?:^| )AUTO_INCREMENT=([1-9][0-9]*)(?= |$)");

    // 固定投影。长文本在服务器按原字节摘要，数字、物理时间用数据库自身的二进制文本表示。
    private static final String ROW_FACTS = """
        account_code,UNHEX(SHA2(CAST(account_name AS BINARY),256)),subject_code,
        UNHEX(SHA2(CAST(subject_name AS BINARY),256)),UNHEX(SHA2(CAST(bank_name AS BINARY),256)),
        UNHEX(SHA2(CAST(branch_info AS BINARY),256)),currency_code,CAST(enabled AS BINARY),
        CAST(current_balance AS BINARY),CAST(created_at AS BINARY),CAST(updated_at AS BINARY),
        CAST(create_time AS BINARY),CAST(update_time AS BINARY),CAST(revision AS BINARY)
        """;

    private BankAccountUpgradeRows() {}

    public static Witness inspectOriginal(Connection connection, long tenantId, String physicalTable) throws Exception {
        try {
            require(shape(connection, tenantId, physicalTable) == Shape.ORIGINAL);
            return witness(connection, tenantId, physicalTable, new BankAccountProtection(), false);
        } catch (Exception failure) {
            throw refused();
        }
    }

    public static Witness inspectProtected(Connection connection, long tenantId, String physicalTable) throws Exception {
        try {
            require(shape(connection, tenantId, physicalTable) != Shape.ORIGINAL);
            return witness(connection, tenantId, physicalTable, new BankAccountProtection(), true);
        } catch (Exception failure) {
            throw refused();
        }
    }

    /** 只用于扩宽 DDL 后、旧投影仍逐字成立的停写阶段。 */
    public static Witness inspectExpandedOriginal(Connection connection, long tenantId, String physicalTable) throws Exception {
        try {
            require(shape(connection, tenantId, physicalTable) == Shape.EXPANDED);
            return witness(connection, tenantId, physicalTable, new BankAccountProtection(), false);
        } catch (Exception failure) {
            throw refused();
        }
    }

    public static void convertExpanded(Connection connection, long tenantId, String physicalTable, Witness expected)
            throws Exception {
        try {
            require(expected != null && !connection.getAutoCommit() && !connection.isReadOnly());
            require(shape(connection, tenantId, physicalTable) == Shape.EXPANDED);
            var protection = new BankAccountProtection();
            require(expected.equals(witness(connection, tenantId, physicalTable, protection, false)));
            // 先在同一事务内移除已核实的旧投影，避免新查重值碰到尚未转换的旧投影。
            try (var clear = connection.createStatement()) {
                String resetProjection = "UPDATE `" + physicalTable + "` SET bank_account_identity=NULL,update_time=update_time"
                    + " WHERE account_type=0x42414E4B AND bank_account_no=bank_account_identity";
                require(clear.executeLargeUpdate(resetProjection) == expected.bankCount() && clear.getWarnings() == null);
            }
            convertPages(connection, tenantId, physicalTable, protection);
            require(expected.equals(witness(connection, tenantId, physicalTable, protection, true)));
        } catch (Exception failure) {
            // 驱动异常可能携带 SQL、列值或冲突键，维护入口只接收固定错误。
            throw refused();
        }
    }

    private static Shape shape(Connection connection, long tenantId, String table) throws SQLException {
        require(tenantId > 0 && table != null && table.matches("[a-z0-9]{1,32}_fund_account"));
        String sql = """
            SELECT column_name,column_type,extra,COALESCE(generation_expression,'')
              FROM information_schema.columns
             WHERE table_schema=DATABASE() AND BINARY table_name=BINARY ? AND is_nullable='YES'
               AND column_name IN ('bank_account_no','bank_account_identity') ORDER BY column_name
            """;
        try (var statement = connection.prepareStatement(sql)) {
            statement.setString(1, table);
            try (var rows = statement.executeQuery()) {
                require(rows.next() && "bank_account_identity".equals(rows.getString(1)));
                String identityType = rows.getString(2);
                boolean generated = "STORED GENERATED".equals(rows.getString(3)) && !rows.getString(4).isEmpty();
                boolean plainColumn = rows.getString(3).isEmpty() && rows.getString(4).isEmpty();
                require(rows.next() && "bank_account_no".equals(rows.getString(1)));
                String numberType = rows.getString(2);
                require(rows.getString(3).isEmpty() && rows.getString(4).isEmpty() && !rows.next());
                if (generated && "varbinary(256)".equals(identityType) && "varbinary(256)".equals(numberType)) {
                    return Shape.ORIGINAL;
                }
                require(plainColumn && "varbinary(512)".equals(numberType));
                if ("varbinary(256)".equals(identityType)) return Shape.EXPANDED;
                require("binary(32)".equals(identityType));
                return Shape.FINAL;
            }
        }
    }

    private static Witness witness(Connection connection, long tenantId, String table,
                                   BankAccountProtection protection, boolean protectedRows) throws Exception {
        var digest = MessageDigest.getInstance("SHA-256");
        field(digest, "fund-account-upgrade-v1".getBytes(StandardCharsets.US_ASCII));
        field(digest, table.getBytes(StandardCharsets.US_ASCII));
        field(digest, longBytes(tenantId));
        field(digest, nextId(connection, table));
        long count = 0;
        long bankCount = 0;
        long last = 0;
        String select = "SELECT id,account_type,bank_account_no,bank_account_identity," + ROW_FACTS
            + " FROM `" + table + "` WHERE (?=0 OR id>?) ORDER BY id LIMIT " + PAGE_SIZE;
        try (var statement = connection.prepareStatement(select)) {
            int fetched;
            do {
                statement.setLong(1, last);
                statement.setLong(2, last);
                fetched = 0;
                try (var rows = statement.executeQuery()) {
                    int columns = rows.getMetaData().getColumnCount();
                    while (rows.next()) {
                        long id = rows.getLong(1);
                        require(id > last);
                        last = id;
                        count++;
                        fetched++;
                        field(digest, longBytes(id));
                        byte[] type = rows.getBytes(2);
                        field(digest, type);
                        if (accountFact(rows, tenantId, id, type, protectedRows, protection, digest)) bankCount++;
                        for (int column = 5; column <= columns; column++) {
                            field(digest, rows.getBytes(column));
                        }
                    }
                    require(rows.getWarnings() == null);
                }
                require(statement.getWarnings() == null);
            } while (fetched == PAGE_SIZE);
        }
        return new Witness(count, bankCount, HexFormat.of().withUpperCase().formatHex(digest.digest()));
    }

    private static boolean accountFact(ResultSet rows, long tenantId, long id, byte[] type, boolean protectedRows,
                                       BankAccountProtection protection, MessageDigest digest) throws SQLException {
        byte[] number = rows.getBytes(3);
        byte[] identity = null;
        byte[] original = null;
        try {
            identity = rows.getBytes(4);
            if (Arrays.equals(type, CASH)) {
                require(number == null && identity == null);
                field(digest, null);
                return false;
            }
            require(Arrays.equals(type, BANK) && number != null && identity != null);
            if (protectedRows) {
                original = protection.decrypt(tenantId, id, number);
            } else {
                require(MessageDigest.isEqual(number, identity));
                original = number;
            }
            byte[] keyedIdentity = protection.identity(tenantId, original);
            require(!protectedRows || MessageDigest.isEqual(keyedIdentity, identity));
            field(digest, keyedIdentity);
            return true;
        } finally {
            wipe(original);
            wipe(number);
            wipe(identity);
        }
    }

    // SHOW CREATE 读取实时表选项，避开 information_schema.tables 可缓存的统计值。
    private static byte[] nextId(Connection connection, String table) throws SQLException {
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
            return new byte[] {'1'};
        }
    }

    private record Original(long id, long revision, byte[] number) {}

    private static void convertPages(Connection connection, long tenantId, String table, BankAccountProtection protection)
            throws SQLException {
        String banks = " FROM `" + table + "` WHERE account_type=0x42414E4B AND id>?";
        String lockPage = "SELECT id,revision,bank_account_no,bank_account_identity" + banks
            + " ORDER BY id LIMIT " + PAGE_SIZE + " FOR UPDATE";
        // 事务内已逐字核过原两列。CAS 要求原修订且投影处于本次事务内的待写状态。
        String update = "UPDATE `" + table + "` SET bank_account_no=?,bank_account_identity=?,update_time=update_time"
            + " WHERE id=? AND revision=? AND account_type=0x42414E4B AND bank_account_identity IS NULL";
        String readBack = "SELECT id,bank_account_no,bank_account_identity" + banks + " AND id<=? ORDER BY id FOR UPDATE";
        try (var select = connection.prepareStatement(lockPage);
             var write = connection.prepareStatement(update);
             var check = connection.prepareStatement(readBack)) {
            long last = 0;
            while (true) {
                List<Original> page = new ArrayList<>(PAGE_SIZE);
                try {
                    select.setLong(1, last);
                    try (var rows = select.executeQuery()) {
                        while (rows.next()) {
                            long id = rows.getLong(1);
                            byte[] number = rows.getBytes(3);
                            page.add(new Original(id, rows.getLong(2), number));
                            require(id > last && number != null && number.length > 0 && rows.getObject(4) == null);
                        }
                        require(rows.getWarnings() == null && select.getWarnings() == null);
                    }
                    if (page.isEmpty()) return;
                    for (var row : page) {
                        write.setBytes(1, protection.encrypt(tenantId, row.id(), row.number()));
                        write.setBytes(2, protection.identity(tenantId, row.number()));
                        write.setLong(3, row.id());
                        write.setLong(4, row.revision());
                        require(write.executeUpdate() == 1 && write.getWarnings() == null);
                    }
                    check.setLong(1, last);
                    last = page.get(page.size() - 1).id();
                    check.setLong(2, last);
                    try (var rows = check.executeQuery()) {
                        for (var row : page) {
                            require(rows.next() && rows.getLong(1) == row.id());
                            byte[] restored = protection.decrypt(tenantId, row.id(), rows.getBytes(2));
                            try {
                                require(MessageDigest.isEqual(row.number(), restored));
                                require(MessageDigest.isEqual(protection.identity(tenantId, restored), rows.getBytes(3)));
                            } finally {
                                wipe(restored);
                            }
                        }
                        require(!rows.next() && rows.getWarnings() == null && check.getWarnings() == null);
                    }
                } finally {
                    for (var row : page) wipe(row.number());
                }
            }
        }
    }

    private static void field(MessageDigest digest, byte[] value) {
        digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(value == null ? -1 : value.length).array());
        if (value != null) digest.update(value);
    }

    private static byte[] longBytes(long value) {
        return ByteBuffer.allocate(Long.BYTES).putLong(value).array();
    }

    private static void wipe(byte[] value) {
        if (value != null) Arrays.fill(value, (byte) 0);
    }

    private static void require(boolean valid) {
        if (!valid) throw refused();
    }

    private static IllegalStateException refused() {
        return new IllegalStateException("FUND_BANK_ACCOUNT_UPGRADE_REFUSED");
    }
}
