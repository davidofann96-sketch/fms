package com.fms.crossauth;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.tenant.TenantDirectoryMapper;
import com.fms.tenant.TenantDirectoryRow;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementCreator;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

/** test profile 下基于跨企业关系公共表的授权仓储。 */
@Repository
@Profile("test")
class JdbcCrossTenantAuthorizationRepository implements CrossTenantAuthorizationRepository {
    private static final String AUTHORIZATION_COLUMNS = """
        id, source_tenant_code, target_tenant_code, permissions,
        valid_from_iso, valid_until_iso, description, status, created_at_iso, updated_at_iso
        """;
    private static final TypeReference<List<String>> PERMISSION_NAMES = new TypeReference<>() { };
    private static final String INSERT_AUTHORIZATION_SQL = """
        INSERT INTO cross_tenant_authorization (
            source_tenant_id, target_tenant_id, source_tenant_code, target_tenant_code, permissions,
            valid_from_iso, valid_until_iso, description, status, created_at_iso, updated_at_iso
        ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
        """;
    private static final String UPDATE_AUTHORIZATION_SQL = """
        UPDATE cross_tenant_authorization
        SET permissions = ?, valid_from_iso = ?, valid_until_iso = ?, description = ?,
            status = ?, updated_at_iso = ?
        WHERE id = ? AND source_tenant_code = ? AND target_tenant_code = ?
        """;
    private static final String UPSERT_ASSIGNMENT_SQL = """
        INSERT INTO cross_tenant_assignment (authorization_id, user_id, permissions)
        VALUES (?, ?, ?)
        ON DUPLICATE KEY UPDATE permissions = ?
        """;

    private final JdbcTemplate jdbcTemplate;
    private final TenantDirectoryMapper tenantDirectoryMapper;
    private final ObjectMapper objectMapper;

    JdbcCrossTenantAuthorizationRepository(
        JdbcTemplate jdbcTemplate, TenantDirectoryMapper tenantDirectoryMapper, ObjectMapper objectMapper
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.tenantDirectoryMapper = tenantDirectoryMapper;
        this.objectMapper = objectMapper;
    }

    @Override
    public CrossTenantAuthorization saveNew(CrossTenantAuthorizationDraft authorization) {
        long sourceTenantId = resolveTenantId(authorization.sourceTenantCode());
        long targetTenantId = resolveTenantId(authorization.targetTenantCode());
        if (sourceTenantId == targetTenantId) {
            throw new IllegalArgumentException("跨企业授权的来源与目标必须是不同企业");
        }

        KeyHolder generatedKeys = new GeneratedKeyHolder();
        int updated = jdbcTemplate.update(connection -> {
            PreparedStatement statement = connection.prepareStatement(
                INSERT_AUTHORIZATION_SQL, Statement.RETURN_GENERATED_KEYS
            );
            statement.setLong(1, sourceTenantId);
            statement.setLong(2, targetTenantId);
            bindDraft(statement, 3, authorization);
            return statement;
        }, generatedKeys);
        if (updated != 1) {
            throw new IllegalStateException("跨企业授权新增影响行数异常");
        }
        Number generatedId = generatedKeys.getKey();
        if (generatedId == null || generatedId.longValue() <= 0) {
            throw new IllegalStateException("跨企业授权数据库自增编号无效");
        }
        return authorization.withId(generatedId.longValue());
    }

    @Override
    public CrossTenantAuthorization save(CrossTenantAuthorization authorization) {
        if (authorization.id() <= 0) {
            throw new IllegalArgumentException("跨企业授权编号无效");
        }
        CrossTenantAuthorization current = findById(authorization.id())
            .orElseThrow(() -> new IllegalArgumentException("跨企业授权不存在"));
        if (!current.sourceTenantCode().equals(authorization.sourceTenantCode())
            || !current.targetTenantCode().equals(authorization.targetTenantCode())) {
            throw new IllegalArgumentException("跨企业授权的来源与目标不可变更");
        }

        jdbcTemplate.update(connection -> {
            PreparedStatement statement = connection.prepareStatement(UPDATE_AUTHORIZATION_SQL);
            statement.setString(1, encodePermissions(authorization.permissions()));
            statement.setString(2, authorization.validFrom().toString());
            statement.setString(3, authorization.validUntil().toString());
            setNullableDescription(statement, 4, authorization.description());
            statement.setString(5, authorization.status().name());
            statement.setString(6, authorization.updateTime().toString());
            statement.setLong(7, authorization.id());
            statement.setString(8, authorization.sourceTenantCode());
            statement.setString(9, authorization.targetTenantCode());
            return statement;
        });
        return findById(authorization.id())
            .orElseThrow(() -> new IllegalStateException("跨企业授权更新后已不存在"));
    }

    /** 当前授权查询须同时匹配两端现行目录身份和已存编码快照。 */
    @Override
    public List<CrossTenantAuthorization> findBySourceAndTarget(String sourceTenantCode, String targetTenantCode) {
        Long sourceTenantId = resolveTenantIdForRead(sourceTenantCode);
        Long targetTenantId = resolveTenantIdForRead(targetTenantCode);
        if (sourceTenantId == null || targetTenantId == null) {
            return List.of();
        }
        return findAuthorizations(
            "source_tenant_id = ? AND target_tenant_id = ? AND source_tenant_code = ? AND target_tenant_code = ?",
            sourceTenantId, targetTenantId, sourceTenantCode, targetTenantCode
        ).stream()
            .filter(authorization -> sourceTenantCode.equals(authorization.sourceTenantCode()))
            .filter(authorization -> targetTenantCode.equals(authorization.targetTenantCode()))
            .toList();
    }

    @Override
    public List<CrossTenantAuthorization> findBySource(String sourceTenantCode) {
        Long sourceTenantId = resolveTenantIdForRead(sourceTenantCode);
        if (sourceTenantId != null) {
            return findAuthorizations("source_tenant_id = ?", sourceTenantId);
        }
        return findAuthorizations("source_tenant_code = ?", sourceTenantCode);
    }

    @Override
    public List<CrossTenantAuthorization> findByTarget(String targetTenantCode) {
        Long targetTenantId = resolveTenantIdForRead(targetTenantCode);
        if (targetTenantId != null) {
            return findAuthorizations("target_tenant_id = ?", targetTenantId);
        }
        return findAuthorizations("target_tenant_code = ?", targetTenantCode);
    }

    @Override
    public List<CrossTenantAuthorization> findAll() {
        return findAuthorizations("1 = 1");
    }

    @Override
    public Optional<CrossTenantAuthorization> findById(long authorizationId) {
        return findAuthorizations("id = ?", authorizationId).stream().findFirst();
    }

    /** 保留历史编号读取的快照语义；此查询额外要求两端目录身份仍有效。 */
    @Override
    public Optional<CrossTenantAuthorization> findCurrentById(long authorizationId) {
        Optional<CrossTenantAuthorization> stored = findById(authorizationId);
        if (stored.isEmpty()) {
            return Optional.empty();
        }
        CrossTenantAuthorization authorization = stored.get();
        Long sourceTenantId = resolveTenantIdForRead(authorization.sourceTenantCode());
        Long targetTenantId = resolveTenantIdForRead(authorization.targetTenantCode());
        if (sourceTenantId == null || targetTenantId == null) {
            return Optional.empty();
        }
        return findAuthorizations(
            "id = ? AND source_tenant_id = ? AND target_tenant_id = ? AND source_tenant_code = ? AND target_tenant_code = ?",
            authorization.id(), sourceTenantId, targetTenantId,
            authorization.sourceTenantCode(), authorization.targetTenantCode()
        ).stream().findFirst();
    }

    @Override
    public void replaceUserPermissions(long authorizationId, long userId, Set<CrossTenantPermission> permissions) {
        String encoded = encodePermissions(permissions);
        jdbcTemplate.update(UPSERT_ASSIGNMENT_SQL, authorizationId, userId, encoded, encoded);
    }

    @Override
    public void removeUserPermissions(long authorizationId, long userId) {
        jdbcTemplate.update(
            "DELETE FROM cross_tenant_assignment WHERE authorization_id = ? AND user_id = ?",
            authorizationId, userId
        );
    }

    @Override
    public Set<CrossTenantPermission> findUserPermissions(long authorizationId, long userId) {
        return jdbcTemplate.query(
            "SELECT permissions FROM cross_tenant_assignment WHERE authorization_id = ? AND user_id = ?",
            (resultSet, rowNumber) -> decodePermissions(resultSet.getString("permissions")),
            authorizationId, userId
        ).stream().findFirst().orElse(Set.of());
    }

    @Override
    public Map<Long, Set<CrossTenantPermission>> findUserPermissions(long authorizationId) {
        return jdbcTemplate.query(
            "SELECT user_id, permissions FROM cross_tenant_assignment WHERE authorization_id = ? ORDER BY user_id",
            (resultSet, rowNumber) -> Map.entry(
                resultSet.getLong("user_id"), decodePermissions(resultSet.getString("permissions"))
            ),
            authorizationId
        ).stream().collect(Collectors.toUnmodifiableMap(Map.Entry::getKey, Map.Entry::getValue));
    }

    @Override
    public void clearUserPermissions(long authorizationId) {
        jdbcTemplate.update("DELETE FROM cross_tenant_assignment WHERE authorization_id = ?", authorizationId);
    }

    private List<CrossTenantAuthorization> findAuthorizations(String condition, Object... parameters) {
        return jdbcTemplate.query(
            "SELECT " + AUTHORIZATION_COLUMNS + " FROM cross_tenant_authorization WHERE " + condition,
            this::mapAuthorization,
            parameters
        );
    }

    private CrossTenantAuthorization mapAuthorization(ResultSet resultSet, int rowNumber) throws SQLException {
        return new CrossTenantAuthorization(
            resultSet.getLong("id"),
            resultSet.getString("source_tenant_code"),
            resultSet.getString("target_tenant_code"),
            decodePermissions(resultSet.getString("permissions")),
            LocalDate.parse(resultSet.getString("valid_from_iso")),
            LocalDate.parse(resultSet.getString("valid_until_iso")),
            resultSet.getString("description"),
            CrossTenantAuthorizationStatus.valueOf(resultSet.getString("status")),
            LocalDateTime.parse(resultSet.getString("created_at_iso")),
            LocalDateTime.parse(resultSet.getString("updated_at_iso"))
        );
    }

    private long resolveTenantId(String tenantCode) {
        TenantDirectoryRow directory = tenantDirectoryMapper.findDirectory(tenantCode);
        if (directory == null || directory.getId() == null || directory.getId() <= 0
            || !tenantCode.equals(directory.getTenantCode())) {
            throw new IllegalStateException("跨企业授权企业身份无法从可信目录核实");
        }
        return directory.getId();
    }

    private Long resolveTenantIdForRead(String tenantCode) {
        TenantDirectoryRow directory = tenantDirectoryMapper.selectDirectoryCandidate(tenantCode);
        // 当前身份使用稳定ID走既有索引；退役身份仅按原编码快照读取历史。
        if (directory == null || directory.getRetiredAt() != null) {
            return null;
        }
        directory.requireConsistent();
        if (directory.getId() == null || directory.getId() <= 0 || !tenantCode.equals(directory.getTenantCode())) {
            throw new IllegalStateException("跨企业授权企业身份无法从可信目录核实");
        }
        return directory.getId();
    }

    private void bindDraft(PreparedStatement statement, int firstIndex, CrossTenantAuthorizationDraft authorization)
        throws SQLException {
        statement.setString(firstIndex, authorization.sourceTenantCode());
        statement.setString(firstIndex + 1, authorization.targetTenantCode());
        statement.setString(firstIndex + 2, encodePermissions(authorization.permissions()));
        statement.setString(firstIndex + 3, authorization.validFrom().toString());
        statement.setString(firstIndex + 4, authorization.validUntil().toString());
        setNullableDescription(statement, firstIndex + 5, authorization.description());
        statement.setString(firstIndex + 6, authorization.status().name());
        statement.setString(firstIndex + 7, authorization.createTime().toString());
        statement.setString(firstIndex + 8, authorization.updateTime().toString());
    }

    private static void setNullableDescription(PreparedStatement statement, int index, String description)
        throws SQLException {
        if (description == null) {
            statement.setNull(index, Types.LONGVARCHAR);
        } else {
            statement.setString(index, description);
        }
    }

    private String encodePermissions(Set<CrossTenantPermission> permissions) {
        List<String> names = permissions.stream().map(Enum::name).sorted().toList();
        try {
            return objectMapper.writeValueAsString(names);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("跨企业授权权限无法序列化", exception);
        }
    }

    private Set<CrossTenantPermission> decodePermissions(String json) {
        try {
            return objectMapper.readValue(json, PERMISSION_NAMES).stream()
                .map(CrossTenantPermission::valueOf)
                .collect(Collectors.toUnmodifiableSet());
        } catch (JsonProcessingException | IllegalArgumentException exception) {
            throw new IllegalStateException("跨企业授权权限数据无效", exception);
        }
    }
}
