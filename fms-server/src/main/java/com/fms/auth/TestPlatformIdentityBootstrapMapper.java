package com.fms.auth;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Types;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementCreator;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Component;

@Component
@Profile("test")
@ConditionalOnProperty(prefix = "fms.test.bootstrap", name = "enabled", havingValue = "true")
class TestPlatformIdentityBootstrapMapper {
    private static final String SYSTEM_ADMIN_USERNAME = "system_admin";
    private static final String SYSTEM_TENANT_CODE = "system";
    private static final String PROFILE_IDS_BY_USERNAME =
        "SELECT user_id AS user_id FROM platform_identity_profile WHERE username = ?";
    private static final String LOCK_AUTHENTICATION =
        "SELECT user_id AS user_id, default_tenant_code AS default_tenant_code "
            + "FROM platform_identity_user WHERE user_id = ? FOR UPDATE";
    private static final String LOCK_PROFILE =
        "SELECT user_id AS user_id, username AS username, role_codes AS role_codes, data_scope AS data_scope, "
            + "enabled AS enabled, deleted AS deleted "
            + "FROM platform_identity_profile WHERE user_id = ? FOR UPDATE";
    private static final String FIND_TENANT_MEMBERSHIP =
        "SELECT user_id AS user_id FROM identity_tenant_member WHERE user_id = ? LIMIT 1 FOR UPDATE";
    private static final String INSERT_AUTHENTICATION =
        "INSERT INTO platform_identity_user "
            + "(password_hash, force_change_password, password_changed_at_iso, login_fail_count, "
            + "locked_until_iso, default_tenant_code) VALUES (?, 0, ?, 0, NULL, 'system')";
    private static final String UPDATE_AUTHENTICATION =
        "UPDATE platform_identity_user SET password_hash = ?, force_change_password = 0, "
            + "password_changed_at_iso = ?, login_fail_count = 0, locked_until_iso = NULL WHERE user_id = ?";
    private static final String INSERT_PROFILE =
        "INSERT INTO platform_identity_profile "
            + "(user_id, username, real_name, phone, email, role_codes, permissions, data_scope, "
            + "enabled, deleted, created_by) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
    private static final String UPDATE_PROFILE_STATUS =
        "UPDATE platform_identity_profile SET enabled = 1, deleted = 0 WHERE user_id = ?";

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    @Autowired
    TestPlatformIdentityBootstrapMapper(DataSource dataSource, ObjectMapper objectMapper) {
        this(new JdbcTemplate(Objects.requireNonNull(dataSource)), objectMapper);
    }

    TestPlatformIdentityBootstrapMapper(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
        this.jdbcTemplate = Objects.requireNonNull(jdbcTemplate);
        this.objectMapper = Objects.requireNonNull(objectMapper);
    }

    void provisionSystemAdmin(String passwordHash) {
        if (passwordHash == null || passwordHash.isBlank()) {
            throw new IllegalArgumentException("A non-empty encoded bootstrap credential is required.");
        }

        List<Map<String, Object>> profileIds = jdbcTemplate.queryForList(
            PROFILE_IDS_BY_USERNAME,
            new Object[]{SYSTEM_ADMIN_USERNAME.getBytes(StandardCharsets.US_ASCII)}
        );
        if (profileIds.size() > 1) {
            throw inconsistentIdentity();
        }
        if (profileIds.isEmpty()) {
            insertNewIdentity(passwordHash);
            return;
        }

        long userId = requiredLong(profileIds.get(0), "user_id");
        if (userId <= 0) {
            throw inconsistentIdentity();
        }
        AuthenticationRow authentication = lockAuthentication(userId);
        ProfileRow profile = lockProfile(userId);
        validateExistingIdentity(userId, authentication, profile);
        requireNoTenantMembership(userId);
        updateAuthentication(userId, passwordHash);
        if (!profile.enabled() || profile.deleted()) {
            requireOneRow(jdbcTemplate.update(UPDATE_PROFILE_STATUS, userId));
        }
    }

    private void insertNewIdentity(String passwordHash) {
        Instant passwordChangedAt = Instant.now();
        KeyHolder keyHolder = new GeneratedKeyHolder();
        int inserted = jdbcTemplate.update(insertAuthentication(passwordHash, passwordChangedAt), keyHolder);
        requireOneRow(inserted);

        Number generatedKey = keyHolder.getKey();
        if (generatedKey == null || generatedKey.longValue() <= 0) {
            throw inconsistentIdentity();
        }
        long userId = generatedKey.longValue();
        requireNoTenantMembership(userId);

        requireOneRow(jdbcTemplate.update(insertProfile(userId)));
    }

    private PreparedStatementCreator insertAuthentication(String passwordHash, Instant passwordChangedAt) {
        return connection -> {
            PreparedStatement statement = connection.prepareStatement(
                INSERT_AUTHENTICATION,
                Statement.RETURN_GENERATED_KEYS
            );
            statement.setString(1, passwordHash);
            statement.setString(2, passwordChangedAt.toString());
            return statement;
        };
    }

    private PreparedStatementCreator insertProfile(long userId) {
        String roleCodes = writeJson(List.of("system_admin"));
        String permissionsJson = writeJson(PlatformAdministratorDefaults.PERMISSIONS);
        return connection -> {
            PreparedStatement statement = connection.prepareStatement(INSERT_PROFILE);
            statement.setLong(1, userId);
            statement.setBytes(2, SYSTEM_ADMIN_USERNAME.getBytes(StandardCharsets.US_ASCII));
            statement.setString(3, "系统管理员");
            statement.setString(4, "");
            statement.setString(5, "");
            statement.setString(6, roleCodes);
            statement.setString(7, permissionsJson);
            statement.setNull(8, Types.VARCHAR);
            statement.setBoolean(9, true);
            statement.setBoolean(10, false);
            statement.setLong(11, 0L);
            return statement;
        };
    }

    private AuthenticationRow lockAuthentication(long userId) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(LOCK_AUTHENTICATION, new Object[]{userId});
        if (rows.size() != 1) {
            throw inconsistentIdentity();
        }
        Map<String, Object> row = rows.get(0);
        return new AuthenticationRow(
            requiredLong(row, "user_id"),
            requiredString(row, "default_tenant_code")
        );
    }

    private ProfileRow lockProfile(long userId) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(LOCK_PROFILE, new Object[]{userId});
        if (rows.size() != 1) {
            throw inconsistentIdentity();
        }
        Map<String, Object> row = rows.get(0);
        return new ProfileRow(
            requiredLong(row, "user_id"),
            requiredBytes(row, "username"),
            optionalString(row.get("role_codes")),
            optionalString(row.get("data_scope")),
            requiredBoolean(row, "enabled"),
            requiredBoolean(row, "deleted")
        );
    }

    private void validateExistingIdentity(long userId, AuthenticationRow authentication, ProfileRow profile) {
        if (authentication.userId() != userId
            || !SYSTEM_TENANT_CODE.equals(authentication.defaultTenantCode())
            || profile.userId() != userId
            || !Arrays.equals(SYSTEM_ADMIN_USERNAME.getBytes(StandardCharsets.US_ASCII), profile.username())
            || !hasSystemAdminRole(profile.roleCodes())
            // 兼容已知旧平台值；不据此签发企业ALL范围，也不更新旧资料。
            || profile.dataScope() != null && !"ALL".equals(profile.dataScope())) {
            throw inconsistentIdentity();
        }
    }

    private boolean hasSystemAdminRole(String roleCodesJson) {
        if (roleCodesJson == null) {
            return false;
        }
        try {
            List<String> roleCodes = objectMapper.readValue(
                roleCodesJson,
                new TypeReference<List<String>>() { }
            );
            return roleCodes != null && roleCodes.contains("system_admin");
        } catch (JsonProcessingException exception) {
            throw inconsistentIdentity();
        }
    }

    private void requireNoTenantMembership(long userId) {
        if (!jdbcTemplate.queryForList(FIND_TENANT_MEMBERSHIP, new Object[]{userId}).isEmpty()) {
            throw inconsistentIdentity();
        }
    }

    private void updateAuthentication(long userId, String passwordHash) {
        int updated = jdbcTemplate.update(
            UPDATE_AUTHENTICATION,
            passwordHash,
            Instant.now().toString(),
            userId
        );
        requireOneRow(updated);
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("System identity profile could not be serialized.", exception);
        }
    }

    private long requiredLong(Map<String, Object> row, String field) {
        Object value = row.get(field);
        if (value instanceof Number number) {
            return number.longValue();
        }
        throw inconsistentIdentity();
    }

    private String requiredString(Map<String, Object> row, String field) {
        String value = optionalString(row.get(field));
        if (value == null) {
            throw inconsistentIdentity();
        }
        return value;
    }

    private String optionalString(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof byte[] bytes) {
            return new String(bytes, StandardCharsets.UTF_8);
        }
        if (value instanceof String string) {
            return string;
        }
        throw inconsistentIdentity();
    }

    private byte[] requiredBytes(Map<String, Object> row, String field) {
        Object value = row.get(field);
        if (value instanceof byte[] bytes) {
            return bytes;
        }
        if (value instanceof String string) {
            return string.getBytes(StandardCharsets.UTF_8);
        }
        throw inconsistentIdentity();
    }

    private boolean requiredBoolean(Map<String, Object> row, String field) {
        Object value = row.get(field);
        if (value instanceof Boolean booleanValue) {
            return booleanValue;
        }
        if (value instanceof Number number) {
            return number.intValue() != 0;
        }
        throw inconsistentIdentity();
    }

    private void requireOneRow(int count) {
        if (count != 1) {
            throw inconsistentIdentity();
        }
    }

    private IllegalStateException inconsistentIdentity() {
        return new IllegalStateException("System identity bootstrap found inconsistent public identity facts.");
    }

    private record AuthenticationRow(long userId, String defaultTenantCode) { }

    private record ProfileRow(
        long userId,
        byte[] username,
        String roleCodes,
        String dataScope,
        boolean enabled,
        boolean deleted
    ) { }
}
