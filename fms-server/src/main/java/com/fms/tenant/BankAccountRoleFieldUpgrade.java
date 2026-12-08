package com.fms.tenant;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.auth.FieldAccessLevel;
import com.fms.fund.FundAccountFieldCatalog;
import com.fms.role.DataScope;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** 在具名升级窗口中保留原有的银行账号脱敏资格。目标企业和停写由调用者锁定。 */
final class BankAccountRoleFieldUpgrade {
    private static final ObjectMapper JSON = new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final byte[] RESOURCE = FundAccountFieldCatalog.RESOURCE.getBytes(StandardCharsets.UTF_8);
    private static final byte[] FIELD = FundAccountFieldCatalog.BANK_ACCOUNT_NO.getBytes(StandardCharsets.UTF_8);
    private static final String MASKED = FieldAccessLevel.MASKED.name();
    private static final HexFormat HEX = HexFormat.of().withUpperCase();

    record Plan(List<Long> roleIds, long roleCount, String roleSha256, long fieldCount, String fieldSha256) {
        Plan {
            roleIds = List.copyOf(roleIds);
        }
    }

    private BankAccountRoleFieldUpgrade() { }

    static Plan inspect(Connection connection, String tenantCode) throws Exception {
        return snapshot(connection, prefix(tenantCode), Set.of(), false);
    }

    static void apply(Connection connection, String tenantCode, Plan expected) throws Exception {
        String prefix = prefix(tenantCode);
        try {
            if (connection.getAutoCommit() || expected == null
                || !expected.equals(snapshot(connection, prefix, Set.of(), true))) throw refused();
            if (expected.roleIds().isEmpty()) return;

            String sql = "INSERT INTO `" + prefix + "role_field_permission` "
                + "(role_id,resource_code,field_code,access_level,revision) VALUES (?,?,?,?,1)";
            try (var insert = connection.prepareStatement(sql)) {
                insert.setBytes(2, RESOURCE);
                insert.setBytes(3, FIELD);
                insert.setString(4, MASKED);
                for (long roleId : expected.roleIds()) {
                    insert.setLong(1, roleId);
                    if (insert.executeUpdate() != 1 || insert.getWarnings() != null) throw refused();
                }
            }
            if (!expected.equals(snapshot(connection, prefix, Set.copyOf(expected.roleIds()), true))) throw refused();
        } catch (SQLException failure) {
            // 驱动诊断可能含物理表名或业务内容，交给上层的异常只保留固定标识。
            throw refused();
        }
    }

    static void verifyApplied(Connection connection, String tenantCode, Plan expected) throws Exception {
        if (expected == null || !expected.equals(snapshot(connection, prefix(tenantCode),
            Set.copyOf(expected.roleIds()), false))) throw refused();
    }

    /** 比对时只剔除预期新增的精确规则，其他旧行连同完整时间与二进制编码纳入原证据。 */
    private static Plan snapshot(Connection connection, String prefix, Set<Long> insertedRoles, boolean lock)
        throws Exception {
        var roleDigest = MessageDigest.getInstance("SHA-256");
        var fieldDigest = MessageDigest.getInstance("SHA-256");
        var eligible = new ArrayList<Long>();
        var alreadyConfigured = new HashSet<Long>();
        var verifiedInsertions = new HashSet<Long>();
        long roleCount = 0;
        long fieldCount = 0;
        String lockClause = lock ? " FOR UPDATE" : "";
        String roleSql = "SELECT id,enabled,data_scope,permissions,role_code,revision FROM `" + prefix + "role` ORDER BY id"
            + lockClause;
        String fieldSql = "SELECT role_id,resource_code,field_code,access_level,revision,create_time,update_time FROM `"
            + prefix + "role_field_permission` ORDER BY role_id,resource_code,field_code" + lockClause;

        try (var query = connection.createStatement(ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY)) {
            query.setFetchSize(Integer.MIN_VALUE);
            try (var rows = query.executeQuery(roleSql)) {
                int columns = rows.getMetaData().getColumnCount();
                while (rows.next()) {
                    long roleId = rows.getLong(1);
                    if (roleId <= 0) throw refused();
                    if (rows.getInt(2) == 1 && DataScope.ALL.name().equals(rows.getString(3)) && rows.getLong(6) > 0
                        && validRoleCode(rows.getBytes(5)) && hasViewAction(rows.getString(4))) {
                        eligible.add(roleId);
                    }
                    updateDigest(roleDigest, rows, columns);
                    roleCount++;
                }
                if (rows.getWarnings() != null || query.getWarnings() != null) throw refused();
            }
            try (var rows = query.executeQuery(fieldSql)) {
                int columns = rows.getMetaData().getColumnCount();
                while (rows.next()) {
                    long roleId = rows.getLong(1);
                    if (Arrays.equals(RESOURCE, rows.getBytes(2)) && Arrays.equals(FIELD, rows.getBytes(3))) {
                        if (insertedRoles.contains(roleId)) {
                            String created = rows.getString(6);
                            if (!MASKED.equals(rows.getString(4)) || rows.getLong(5) != 1
                                || created == null || !created.equals(rows.getString(7))
                                || !verifiedInsertions.add(roleId)) throw refused();
                            continue;
                        }
                        alreadyConfigured.add(roleId);
                    }
                    updateDigest(fieldDigest, rows, columns);
                    fieldCount++;
                }
                if (rows.getWarnings() != null || query.getWarnings() != null) throw refused();
            }
        } catch (SQLException | JsonProcessingException failure) {
            throw refused();
        }

        if (!verifiedInsertions.equals(insertedRoles)) throw refused();
        eligible.removeIf(alreadyConfigured::contains);
        return new Plan(eligible, roleCount, HEX.formatHex(roleDigest.digest()), fieldCount, HEX.formatHex(fieldDigest.digest()));
    }

    private static boolean hasViewAction(String permissions) throws JsonProcessingException {
        if (permissions == null) return false;
        var actions = JSON.readTree(permissions);
        if (actions == null || !actions.isArray()) return false;
        boolean view = false;
        for (var action : actions) {
            if (!action.isTextual()) return false;
            if (FundAccountFieldCatalog.READ_ACTION.equals(action.textValue())) view = true;
        }
        return view;
    }

    private static boolean validRoleCode(byte[] code) {
        if (code == null || code.length == 0 || code.length > 256) return false;
        try {
            StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(code));
            return true;
        } catch (CharacterCodingException invalid) {
            return false;
        }
    }

    private static void updateDigest(MessageDigest digest, ResultSet rows, int columns) throws SQLException {
        for (int column = 1; column <= columns; column++) {
            byte[] value = rows.getBytes(column);
            digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(value == null ? -1 : value.length).array());
            if (value != null) digest.update(value);
        }
    }

    private static String prefix(String tenantCode) {
        TenantCodeValidator.requireValid(tenantCode);
        return tenantCode.toLowerCase(Locale.ROOT) + "_";
    }

    private static SQLException refused() {
        return new SQLException("BANK_ACCOUNT_ROLE_FIELD_UPGRADE_REJECTED", "FMS01", 0);
    }
}
