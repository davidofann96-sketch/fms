package com.fms.crossauth;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fms.tenant.TenantCodeValidator;
import com.fms.tenant.TenantLifecycleFenceException;
import java.io.IOException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** 当前跨企业授权和人员分配的公共表原事实读取。 */
@Service
public final class CrossTenantCurrentGrantReader {
    private static final JsonFactory JSON = new JsonFactory().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
    private static final String SQL = """
        SELECT r.id, r.source_tenant_id, r.source_tenant_code, r.target_tenant_id, r.target_tenant_code,
               r.valid_from_iso, r.valid_until_iso, r.status,
        """ + CrossTenantVersionedRepository.EFFECTIVE_PERMISSIONS + """
                AS authorization_permissions, m.assigned_permissions AS assignment_permissions
        FROM cross_tenant_authorization r
        JOIN cross_tenant_assignment m ON m.authorization_id=r.id
        WHERE r.id=? AND m.user_id=? AND r.revision>0 AND m.revision>0 AND BINARY m.state=BINARY 'ACTIVE'
          AND BINARY r.permission_semantics_version=BINARY 'V11-1' AND BINARY m.permission_semantics_version=BINARY 'V11-1'
        FOR SHARE
        """;

    private static final String VERSIONED_SQL = """
        SELECT r.id, r.source_tenant_id, r.source_tenant_code, r.target_tenant_id, r.target_tenant_code,
               r.valid_from_iso, r.valid_until_iso, r.status,
        """ + CrossTenantVersionedRepository.EFFECTIVE_PERMISSIONS + """
                AS authorization_packages,
               r.permission_semantics_version AS authorization_version, r.revision AS authorization_revision,
               m.assigned_permissions AS assignment_packages, m.permission_semantics_version AS assignment_version,
               m.revision AS assignment_revision, m.state AS assignment_state
        FROM cross_tenant_authorization r
        JOIN cross_tenant_assignment m ON m.authorization_id=r.id
        WHERE r.id=? AND m.user_id=?
        FOR SHARE
        """;
    private final JdbcTemplate jdbc;

    public CrossTenantCurrentGrantReader(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<CurrentGrant> findCurrentGrant(long authorizationId, long userId) {
        if (authorizationId <= 0 || userId <= 0) {
            throw new TenantLifecycleFenceException("跨企业授权主体事实无效");
        }
        List<CurrentGrant> rows = jdbc.query(SQL, (rs, rowNum) -> read(rs), authorizationId, userId);
        if (rows == null || rows.isEmpty()) return Optional.empty();
        if (rows.size() != 1 || rows.get(0) == null) {
            throw new TenantLifecycleFenceException("当前跨企业授权或用户分配缺失、不唯一");
        }
        return Optional.of(rows.get(0));
    }

    /** 当前固定包版本及分配事实；粗授权行本身不表示目标对象或字段范围。 */
    public Optional<VersionedGrant> findCurrentVersionedGrant(long authorizationId, long userId,
        org.mybatis.spring.SqlSessionTemplate expected,
        com.fms.auth.PrimaryTransactionContexts.CurrentTransaction transaction) {
        requireBound(authorizationId, userId, expected, transaction);
        List<VersionedGrant> rows = jdbc.query(VERSIONED_SQL, (rs, rowNum) ->
            readVersioned(rs, authorizationId, userId, expected, transaction), authorizationId, userId);
        requireBound(authorizationId, userId, expected, transaction);
        if (rows == null || rows.isEmpty()) return Optional.empty();
        if (rows.size() != 1 || rows.get(0) == null) {
            throw new TenantLifecycleFenceException("当前版本化跨企业授权不唯一");
        }
        return Optional.of(rows.get(0));
    }

    private VersionedGrant readVersioned(ResultSet rs, long authorizationId, long userId,
        org.mybatis.spring.SqlSessionTemplate expected,
        com.fms.auth.PrimaryTransactionContexts.CurrentTransaction transaction) throws SQLException {
        try {
            Long relationshipRevision = rs.getObject("authorization_revision", Long.class);
            Long assignmentRevision = rs.getObject("assignment_revision", Long.class);
            String relationshipVersion = rs.getString("authorization_version");
            String assignmentVersion = rs.getString("assignment_version");
            String assignmentState = rs.getString("assignment_state");
            if (relationshipRevision == null || relationshipRevision <= 0 || assignmentRevision == null
                || assignmentRevision <= 0 || !Set.of("ACTIVE", "REMOVED").contains(assignmentState)) {
                throw new IllegalStateException("授权关系或分配的版本事实不可核");
            }
            Set<CrossTenantPackageCatalog.PermissionPackage> relationship =
                parsePackages(rs.getString("authorization_packages"));
            Set<CrossTenantPackageCatalog.PermissionPackage> assignment =
                parsePackages(rs.getString("assignment_packages"));
            Set<com.fms.auth.CrossTenantActionCode> actions = CrossTenantPackageCatalog.intersectPackageActions(
                relationshipVersion, relationship, assignmentVersion, assignment);
            return new VersionedGrant(this, authorizationId, userId, expected, transaction,
                rs.getLong("id"), rs.getLong("source_tenant_id"), rs.getString("source_tenant_code"),
                rs.getLong("target_tenant_id"), rs.getString("target_tenant_code"),
                parseDate(rs.getString("valid_from_iso")), parseDate(rs.getString("valid_until_iso")),
                rs.getString("status"), relationshipVersion, relationshipRevision, relationship,
                assignmentVersion, assignmentRevision, assignmentState, assignment, actions);
        } catch (RuntimeException invalid) {
            throw new TenantLifecycleFenceException("当前版本化跨企业授权原事实不可核");
        }
    }

    private void requireBound(long authorizationId, long userId, org.mybatis.spring.SqlSessionTemplate expected,
        com.fms.auth.PrimaryTransactionContexts.CurrentTransaction transaction) {
        if (authorizationId <= 0 || userId <= 0 || expected == null || transaction == null
            || expected.getExecutorType() != org.apache.ibatis.session.ExecutorType.SIMPLE
            || !org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()
            || !org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()) {
            throw new TenantLifecycleFenceException("版本化跨企业授权缺少原事务");
        }
        var environment = expected.getSqlSessionFactory().getConfiguration().getEnvironment();
        var source = jdbc.getDataSource();
        var authentication = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        if (environment == null || source == null || environment.getDataSource() != source
            || !(environment.getTransactionFactory() instanceof org.mybatis.spring.transaction.SpringManagedTransactionFactory)
            || !(authentication != null && authentication.isAuthenticated()
                && authentication.getPrincipal() instanceof com.fms.security.JwtUserPrincipal principal
                && principal.isCrossTenant() && principal.userId() == userId
                && principal.crossAuthorizationId() != null && principal.crossAuthorizationId() == authorizationId)) {
            throw new TenantLifecycleFenceException("版本化跨企业授权主体或主库不一致");
        }
        Object resource = org.springframework.transaction.support.TransactionSynchronizationManager.getResource(source);
        if (!(resource instanceof org.springframework.jdbc.datasource.ConnectionHolder holder)) {
            throw new TenantLifecycleFenceException("版本化跨企业授权缺少原主连接");
        }
        transaction.assertBound(holder.getConnection());
        transaction.assertBound(expected.getConnection());
    }

    private static Set<CrossTenantPackageCatalog.PermissionPackage> parsePackages(String original) {
        if (original == null) throw new IllegalStateException("版本化权限包缺失");
        EnumSet<CrossTenantPackageCatalog.PermissionPackage> values =
            EnumSet.noneOf(CrossTenantPackageCatalog.PermissionPackage.class);
        try (var parser = JSON.createParser(original)) {
            if (parser.nextToken() != JsonToken.START_ARRAY) throw new IllegalArgumentException();
            JsonToken token;
            while ((token = parser.nextToken()) != JsonToken.END_ARRAY) {
                if (token != JsonToken.VALUE_STRING
                    || !values.add(CrossTenantPackageCatalog.PermissionPackage.valueOf(parser.getText()))) {
                    throw new IllegalArgumentException();
                }
            }
            if (parser.nextToken() != null) throw new IllegalArgumentException();
        } catch (IOException | IllegalArgumentException invalid) {
            throw new IllegalStateException("版本化权限包原事实不可核");
        }
        return Set.copyOf(values);
    }
    private CurrentGrant read(ResultSet rs) throws SQLException {
        try {
            return new CurrentGrant(rs.getLong("id"), rs.getLong("source_tenant_id"),
                rs.getString("source_tenant_code"), rs.getLong("target_tenant_id"),
                rs.getString("target_tenant_code"), parseDate(rs.getString("valid_from_iso")),
                parseDate(rs.getString("valid_until_iso")), rs.getString("status"),
                parsePermissions(rs.getString("authorization_permissions")),
                parsePermissions(rs.getString("assignment_permissions")));
        } catch (RuntimeException invalid) {
            throw new TenantLifecycleFenceException("当前跨企业授权原事实无效", invalid);
        }
    }

    private static LocalDate parseDate(String value) {
        if (value == null) throw new IllegalArgumentException();
        try {
            return LocalDate.parse(value);
        } catch (DateTimeParseException invalid) {
            throw new IllegalArgumentException("授权日期无效");
        }
    }

    private static Set<CrossTenantPermission> parsePermissions(String original) {
        EnumSet<CrossTenantPermission> values = EnumSet.noneOf(CrossTenantPermission.class);
        for (var value : parsePackages(original)) {
            values.add(value == CrossTenantPackageCatalog.PermissionPackage.VOUCHER_REVIEW
                ? CrossTenantPermission.REVIEW : CrossTenantPermission.valueOf(value.name()));
        }
        return Set.copyOf(values);
    }

    /**
     * 仅封存当前连接读取的关系/成员包及版本交集；不是01模块、02发布或07/15目标范围证明。
     * 只可在签发线程及原事务再次核验，不能序列化成权限。
     */
    @com.fasterxml.jackson.annotation.JsonIgnoreType
    public static final class VersionedGrant {
        private final CrossTenantCurrentGrantReader reader;
        private final long authorizationId;
        private final long userId;
        private final org.mybatis.spring.SqlSessionTemplate sessions;
        private final com.fms.auth.PrimaryTransactionContexts.CurrentTransaction transaction;
        private final Thread owner = Thread.currentThread();
        private final Object authentication = org.springframework.security.core.context.SecurityContextHolder
            .getContext().getAuthentication();
        private final VersionedFacts facts;

        private VersionedGrant(CrossTenantCurrentGrantReader reader, long authorizationId, long userId,
            org.mybatis.spring.SqlSessionTemplate sessions,
            com.fms.auth.PrimaryTransactionContexts.CurrentTransaction transaction,
            long rowId, long sourceTenantId, String sourceTenantCode, long targetTenantId, String targetTenantCode,
            LocalDate validFrom, LocalDate validUntil, String status, String relationshipVersion,
            long relationshipRevision, Set<CrossTenantPackageCatalog.PermissionPackage> relationshipPackages,
            String assignmentVersion, long assignmentRevision, String assignmentState,
            Set<CrossTenantPackageCatalog.PermissionPackage> assignmentPackages,
            Set<com.fms.auth.CrossTenantActionCode> actions) {
            this.reader = reader;
            this.authorizationId = authorizationId;
            this.userId = userId;
            this.sessions = sessions;
            this.transaction = transaction;
            if (rowId != authorizationId || sourceTenantId <= 0 || targetTenantId <= 0
                || sourceTenantId == targetTenantId || validFrom == null || validUntil == null
                || validUntil.isBefore(validFrom) || !Set.of("ACTIVE", "EXPIRED", "REVOKED").contains(status)) {
                throw new IllegalArgumentException("版本化授权关系事实无效");
            }
            TenantCodeValidator.requireValid(sourceTenantCode);
            TenantCodeValidator.requireValid(targetTenantCode);
            var current = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
            if (!(current.getPrincipal() instanceof com.fms.security.JwtUserPrincipal principal)
                || !sourceTenantCode.equals(principal.tenantCode())
                || !targetTenantCode.equals(principal.homeTenantCode()) || sourceTenantCode.equals(targetTenantCode)) {
                throw new IllegalArgumentException("版本化授权关系方向无效");
            }
            facts = new VersionedFacts(rowId, sourceTenantId, sourceTenantCode, targetTenantId, targetTenantCode,
                validFrom, validUntil, status, relationshipVersion, relationshipRevision, Set.copyOf(relationshipPackages),
                assignmentVersion, assignmentRevision, assignmentState, Set.copyOf(assignmentPackages), Set.copyOf(actions));
        }

        public void revalidate() {
            if (Thread.currentThread() != owner
                || org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication() != authentication) {
                throw new TenantLifecycleFenceException("版本化跨企业授权主体或线程已变化");
            }
            reader.requireBound(authorizationId, userId, sessions, transaction);
            VersionedGrant current = reader.findCurrentVersionedGrant(authorizationId, userId, sessions, transaction)
                .orElseThrow(() -> new TenantLifecycleFenceException("版本化跨企业授权已消失"));
            if (!facts.equals(current.facts)) throw new TenantLifecycleFenceException("版本化跨企业授权事实已变化");
        }

        public boolean allowsPackageAction(com.fms.auth.CrossTenantActionCode action, LocalDate date) {
            revalidate();
            return action != null && date != null && "ACTIVE".equals(facts.status())
                && "ACTIVE".equals(facts.assignmentState()) && !date.isBefore(facts.validFrom())
                && !date.isAfter(facts.validUntil()) && facts.actions().contains(action);
        }

        public String relationshipVersion() { revalidate(); return facts.relationshipVersion(); }
        public String assignmentVersion() { revalidate(); return facts.assignmentVersion(); }
        public long sourceTenantId() { revalidate(); return facts.sourceTenantId(); }
        public long targetTenantId() { revalidate(); return facts.targetTenantId(); }
        public String sourceTenantCode() { revalidate(); return facts.sourceTenantCode(); }
        public String targetTenantCode() { revalidate(); return facts.targetTenantCode(); }
        @Override public String toString() { return "VersionedGrant[原事务版本化关系事实]"; }
    }

    private record VersionedFacts(long id, long sourceTenantId, String sourceTenantCode,
        long targetTenantId, String targetTenantCode, LocalDate validFrom, LocalDate validUntil, String status,
        String relationshipVersion, long relationshipRevision,
        Set<CrossTenantPackageCatalog.PermissionPackage> relationshipPackages,
        String assignmentVersion, long assignmentRevision, String assignmentState,
        Set<CrossTenantPackageCatalog.PermissionPackage> assignmentPackages,
        Set<com.fms.auth.CrossTenantActionCode> actions) { }
    public record CurrentGrant(long authorizationId, long sourceTenantId, String sourceTenantCode,
        long targetTenantId, String targetTenantCode, LocalDate validFrom, LocalDate validUntil,
        String status, Set<CrossTenantPermission> authorizationPermissions,
        Set<CrossTenantPermission> assignmentPermissions) {
        public CurrentGrant {
            if (authorizationId <= 0 || sourceTenantId <= 0 || targetTenantId <= 0
                || sourceTenantId == targetTenantId || validFrom == null || validUntil == null
                || validUntil.isBefore(validFrom)
                || status == null || !Set.of("ACTIVE", "EXPIRED", "REVOKED").contains(status)) {
                throw new IllegalArgumentException("授权关系原事实无效");
            }
            TenantCodeValidator.requireValid(sourceTenantCode);
            TenantCodeValidator.requireValid(targetTenantCode);
            if (sourceTenantCode.equals(targetTenantCode)) {
                throw new IllegalArgumentException("授权关系方向无效");
            }
            authorizationPermissions = Set.copyOf(authorizationPermissions);
            assignmentPermissions = Set.copyOf(assignmentPermissions);
        }

        public boolean allows(CrossTenantPermission permission, LocalDate date) {
            return "ACTIVE".equals(status) && date != null && !date.isBefore(validFrom) && !date.isAfter(validUntil)
                && authorizationPermissions.contains(permission) && assignmentPermissions.contains(permission);
        }
    }
}
