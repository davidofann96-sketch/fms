package com.fms.crossauth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeType;
import com.fms.tenant.TenantLifecycleFenceException;
import java.nio.charset.StandardCharsets;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.Base64;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.ConnectionHolder;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 13固定关系及分配行；只在原主RC写事务中访问，不把旧NULL解释为新授权。 */
@Repository
class CrossTenantVersionedRepository {
    static final long INITIAL_RELATION_REVISION = 1L;
    private static final ObjectMapper JSON = new ObjectMapper();
    static final String EFFECTIVE_PERMISSIONS = "CASE WHEN r.legacy_source IS NULL AND r.adopted_permissions IS NULL "
        + "AND r.request_key IS NOT NULL AND r.request_command IS NOT NULL AND r.request_command_sha256 IS NOT NULL THEN r.permissions "
        + "WHEN JSON_TYPE(r.legacy_source)='OBJECT' AND r.request_key IS NULL AND r.request_command IS NULL "
        + "AND r.request_command_sha256 IS NULL THEN r.adopted_permissions END";
    private static final String RELATION_COLUMNS = "r.id,r.source_tenant_id,r.source_tenant_code,r.target_tenant_id,r.target_tenant_code,"
        + "r.permission_semantics_version,r.revision,r.valid_from_iso,r.valid_until_iso,r.description,r.status,"
        + "r.created_at_iso,r.updated_at_iso,r.request_command,r.request_command_sha256,r.legacy_source,"
        + EFFECTIVE_PERMISSIONS + " AS effective_permissions";
    private static final String SELECT_RELATION = "SELECT " + RELATION_COLUMNS + " FROM cross_tenant_authorization r";
    private final JdbcTemplate jdbc;
    private final SqlSessionTemplate sessions;

    CrossTenantVersionedRepository(JdbcTemplate jdbc, SqlSessionTemplate sessions) {
        this.jdbc = Objects.requireNonNull(jdbc);
        this.sessions = Objects.requireNonNull(sessions);
    }

    record Interval(long id, String status, LocalDate from, LocalDate until) { }
    record Relation(long id, long sourceId, String sourceCode, long targetId, String targetCode,
        Set<CrossTenantPackageCatalog.PermissionPackage> packages, String version, long revision,
        LocalDate from, LocalDate until, String description, String status, String createdAt, String updatedAt,
        byte[] requestCommand, byte[] requestDigest, java.time.ZoneId legacyTimeZone) { }
    record Assignment(long authorizationId, long userId, String state, long revision,
        Set<CrossTenantPackageCatalog.PermissionPackage> packages, String version) { }
    record RevokedAssignment(Assignment assignment, String auditEventRef) { }
    record SwitchHint(long id, long sourceId, String sourceCode, long targetId, String targetCode,
        String status, LocalDate from, LocalDate until, String assignmentState) { }

    record ArchiveEdge(long sourceId, String sourceCode, long targetId, String targetCode, String status) {
        ArchiveEdge {
            if (sourceId <= 0 || targetId <= 0 || sourceId == targetId || Objects.equals(sourceCode, targetCode)) {
                throw new TenantLifecycleFenceException("跨企业归档关系身份无效");
            }
            com.fms.tenant.TenantCodeValidator.requireValid(sourceCode);
            com.fms.tenant.TenantCodeValidator.requireValid(targetCode);
            CrossTenantAuthorizationStatus.valueOf(status);
        }
    }

    List<ArchiveEdge> archiveEdges(long tenantId) {
        requireSession();
        return List.copyOf(jdbc.query("SELECT DISTINCT source_tenant_id,source_tenant_code,target_tenant_id,target_tenant_code,status "
            + "FROM cross_tenant_authorization WHERE source_tenant_id=? OR target_tenant_id=?",
            (rs, n) -> new ArchiveEdge(rs.getLong(1), rs.getString(2), rs.getLong(3), rs.getString(4), rs.getString(5)),
            tenantId, tenantId));
    }

    CrossTenantArchiveSnapshot archiveSnapshot(long tenantId) {
        requireSession();
        String direction = "CASE WHEN r.source_tenant_id=? THEN 'SOURCE' ELSE 'TARGET' END";
        String scope = " WHERE (r.source_tenant_id=? OR r.target_tenant_id=?)";
        var authorizations = jdbc.query("SELECT r.id,r.source_tenant_id,r.source_tenant_code,r.target_tenant_id,"
            + "r.target_tenant_code,r.permissions,r.valid_from_iso,r.valid_until_iso,r.status,r.description,"
            + "r.permission_semantics_version,r.revision,r.created_at_iso,r.updated_at_iso,r.adopted_permissions,r.legacy_source,"
            + direction + " AS direction"
            + " FROM cross_tenant_authorization r" + scope + " ORDER BY r.id", (rs, n) ->
                new CrossTenantAuthorizationArchiveRecord(rs.getLong("id"), rs.getString("source_tenant_code"),
                    rs.getString("target_tenant_code"), rs.getString("direction"), archiveJson(rs.getString("permissions")),
                    LocalDate.parse(rs.getString("valid_from_iso")), LocalDate.parse(rs.getString("valid_until_iso")),
                    CrossTenantAuthorizationStatus.valueOf(rs.getString("status")), rs.getString("description"),
                    new CrossTenantAuthorizationArchiveRecord.Persisted(rs.getLong("source_tenant_id"), rs.getLong("target_tenant_id"),
                        rs.getString("permission_semantics_version"), rs.getObject("revision", Long.class),
                        rs.getString("created_at_iso"), rs.getString("updated_at_iso"),
                        archiveJson(rs.getString("adopted_permissions")), archiveJson(rs.getString("legacy_source"), JsonNodeType.OBJECT))),
            tenantId, tenantId, tenantId);
        var assignments = jdbc.query("SELECT a.authorization_id,a.user_id,r.source_tenant_code,r.target_tenant_code,"
            + "a.permissions,a.state,a.revision,a.assigned_permissions,a.permission_semantics_version,a.legacy_source,"
            + direction + " AS direction"
            + " FROM cross_tenant_authorization r JOIN cross_tenant_assignment a ON a.authorization_id=r.id" + scope
            + " ORDER BY a.authorization_id,a.user_id", (rs, n) ->
                new CrossTenantAssignmentArchiveRecord(rs.getLong("authorization_id"), rs.getLong("user_id"),
                    rs.getString("source_tenant_code"), rs.getString("target_tenant_code"), rs.getString("direction"),
                    archiveJson(rs.getString("permissions"), JsonNodeType.ARRAY, JsonNodeType.NULL),
                    new CrossTenantAssignmentArchiveRecord.Persisted(
                        rs.getString("state"), rs.getObject("revision", Long.class), archiveJson(rs.getString("assigned_permissions")),
                        rs.getString("permission_semantics_version"), archiveJson(rs.getString("legacy_source"), JsonNodeType.OBJECT))),
            tenantId, tenantId, tenantId);
        var revisions = jdbc.query("SELECT h.authorization_id,h.user_id,h.revision,h.state,h.assigned_permissions,"
            + "h.permission_semantics_version,h.change_kind,h.initiator_kind,h.executor_kind,h.initiator_id,h.executor_id,"
            + "h.occurred_at_iso,h.audit_event_ref FROM cross_tenant_authorization r "
            + "JOIN cross_tenant_assignment_revision h ON h.authorization_id=r.id" + scope
            + " ORDER BY h.authorization_id,h.user_id,h.revision", (rs, n) -> {
                byte[] eventRef = rs.getBytes("audit_event_ref");
                if (eventRef != null) for (byte value : eventRef) {
                    if (value < 0) throw new TenantLifecycleFenceException("跨企业归档审计引用无效");
                }
                return new CrossTenantArchiveSnapshot.AssignmentRevision(rs.getLong("authorization_id"), rs.getLong("user_id"),
                    rs.getLong("revision"), rs.getString("state"), archiveJson(rs.getString("assigned_permissions")),
                    rs.getString("permission_semantics_version"), rs.getString("change_kind"), rs.getString("initiator_kind"),
                    rs.getString("executor_kind"), rs.getObject("initiator_id", Long.class), rs.getObject("executor_id", Long.class),
                    rs.getString("occurred_at_iso"), eventRef == null ? null : new String(eventRef, StandardCharsets.US_ASCII));
            }, tenantId, tenantId);
        var memberships = jdbc.query("SELECT DISTINCT m.tenant_id,m.user_id,m.login_username,m.enabled,m.deleted,r.target_tenant_code "
            + "FROM cross_tenant_authorization r JOIN cross_tenant_assignment a ON a.authorization_id=r.id "
            + "JOIN identity_tenant_member m ON m.tenant_id=r.target_tenant_id AND m.user_id=a.user_id" + scope
            + " ORDER BY m.tenant_id,m.user_id,r.target_tenant_code", (rs, n) -> {
                try {
                    String username = StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(rs.getBytes("login_username"))).toString();
                    int enabled = rs.getInt("enabled"), deleted = rs.getInt("deleted");
                    if ((enabled != 0 && enabled != 1) || (deleted != 0 && deleted != 1)) {
                        throw new TenantLifecycleFenceException("跨企业归档成员状态无效");
                    }
                    return new CrossTenantMembershipArchiveRecord(rs.getLong("user_id"), username,
                        rs.getString("target_tenant_code"), null, List.of(), enabled == 1, deleted == 1, rs.getLong("tenant_id"));
                } catch (java.nio.charset.CharacterCodingException invalid) {
                    throw new TenantLifecycleFenceException("跨企业归档成员别名编码无效");
                }
            }, tenantId, tenantId);
        requireSession();
        return new CrossTenantArchiveSnapshot(authorizations, assignments, memberships, revisions);
    }

    private static JsonNode archiveJson(String value) {
        return archiveJson(value, JsonNodeType.ARRAY);
    }

    private static JsonNode archiveJson(String value, JsonNodeType... allowedTypes) {
        if (value == null) return null;
        try {
            JsonNode read = JSON.readTree(value);
            if (read != null) {
                for (JsonNodeType type : allowedTypes) {
                    if (read.getNodeType() == type) return read;
                }
            }
        } catch (com.fasterxml.jackson.core.JsonProcessingException invalid) {
            throw new TenantLifecycleFenceException("跨企业归档权限来源无效");
        }
        throw new TenantLifecycleFenceException("跨企业归档权限来源无效");
    }

    void requireSession() {
        var environment = sessions.getSqlSessionFactory().getConfiguration().getEnvironment();
        var source = jdbc.getDataSource();
        if (source == null || environment == null || environment.getDataSource() != source
            || sessions.getExecutorType() != org.apache.ibatis.session.ExecutorType.SIMPLE
            || !(environment.getTransactionFactory() instanceof org.mybatis.spring.transaction.SpringManagedTransactionFactory)
            || !TransactionSynchronizationManager.isActualTransactionActive()
            || !TransactionSynchronizationManager.isSynchronizationActive()
            || TransactionSynchronizationManager.isCurrentTransactionReadOnly()
            || !Integer.valueOf(TransactionDefinition.ISOLATION_READ_COMMITTED)
                .equals(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel())) {
            throw new TenantLifecycleFenceException("跨企业关系写入缺少原主RC事务");
        }
        Object value = TransactionSynchronizationManager.getResource(source);
        if (!(value instanceof ConnectionHolder holder) || holder.getConnection() != sessions.getConnection()) {
            throw new TenantLifecycleFenceException("跨企业关系写入与来源不在同一主连接");
        }
    }

    List<Interval> lockIntervals(long sourceId, long targetId) {
        requireSession();
        var rows = jdbc.query("SELECT id,status,valid_from_iso,valid_until_iso FROM cross_tenant_authorization "
            + "WHERE source_tenant_id=? AND target_tenant_id=? ORDER BY id FOR UPDATE", (rs, n) -> {
                long id = rs.getLong("id");
                String status = rs.getString("status");
                LocalDate from = LocalDate.parse(rs.getString("valid_from_iso"));
                LocalDate until = LocalDate.parse(rs.getString("valid_until_iso"));
                if (id <= 0 || !Set.of("ACTIVE", "REVOKED", "EXPIRED").contains(status) || until.isBefore(from)) {
                    throw new TenantLifecycleFenceException("跨企业历史区间事实无效");
                }
                return new Interval(id, status, from, until);
            }, sourceId, targetId);
        requireSession(); return List.copyOf(rows);
    }

    record RelationPage(long total, List<Relation> rows) { }

    record ExpiryCandidate(long id, String sourceCode, String targetCode, LocalDate until) { }

    List<ExpiryCandidate> findDue(LocalDate date, ExpiryCandidate after, int limit) {
        requireSession();
        // Compare date components numerically, including signed LocalDate years stored in legacy rows.
        String base = "SELECT id,source_tenant_code,target_tenant_code,valid_until_iso FROM (SELECT "
            + "id,source_tenant_code,target_tenant_code,valid_until_iso,"
            + dateKeySql("valid_until_iso") + " AS due_key FROM cross_tenant_authorization "
            + "WHERE BINARY status=BINARY 'ACTIVE' AND valid_until_iso REGEXP '^[+-]?[0-9]{4,9}-[0-9]{2}-[0-9]{2}$') due "
            + "WHERE due_key < ? ";
        Object[] args = after == null ? new Object[]{dateKey(date), limit}
            : new Object[]{dateKey(date), dateKey(after.until()), dateKey(after.until()), after.id(), limit};
        return List.copyOf(jdbc.query(base + (after == null ? "" :
            "AND (due_key > ? OR (due_key = ? AND id > ?)) ") + "ORDER BY due_key,id LIMIT ?", (rs, n) -> {
                LocalDate until = LocalDate.parse(rs.getString("valid_until_iso"));
                if (!until.toString().equals(rs.getString("valid_until_iso"))) {
                    throw new TenantLifecycleFenceException("跨企业到期日期事实不可核");
                }
                return new ExpiryCandidate(rs.getLong("id"), rs.getString("source_tenant_code"),
                    rs.getString("target_tenant_code"), until);
            }, args));
    }

    private static long dateKey(LocalDate date) {
        return date.getYear() * 10000L + date.getMonthValue() * 100L + date.getDayOfMonth();
    }

    private static String dateKeySql(String column) {
        return "(CAST(LEFT(" + column + ",CHAR_LENGTH(" + column + ")-6) AS SIGNED)*10000+"
            + "CAST(SUBSTRING(RIGHT(" + column + ",5),1,2) AS SIGNED)*100+"
            + "CAST(RIGHT(" + column + ",2) AS SIGNED))";
    }

    RelationPage findPage(long homeId, boolean issued, int page, int pageSize, String keyword,
            String permission, String status, LocalDate from, LocalDate until, LocalDate today) {
        requireSession();
        if (homeId <= 0 || page < 1 || pageSize < 1 || pageSize > 100) throw new IllegalArgumentException("跨企业分页参数无效");
        String home = issued ? "r.source_tenant_id" : "r.target_tenant_id";
        String counterparty = issued ? "r.target_tenant_id" : "r.source_tenant_id";
        String counterpartyCode = issued ? "r.target_tenant_code" : "r.source_tenant_code";
        var predicate = new StringBuilder(" FROM cross_tenant_authorization r LEFT JOIN tenant t ON t.id=")
            .append(counterparty).append(" WHERE ").append(home)
            .append("=? AND r.revision IS NOT NULL AND r.permission_semantics_version IS NOT NULL");
        var parameters = new java.util.ArrayList<Object>();
        parameters.add(homeId);
        if (keyword != null) {
            predicate.append(" AND (LOCATE(BINARY ?,BINARY ").append(counterpartyCode)
                .append(")>0 OR LOCATE(BINARY ?,BINARY t.tenant_name)>0)");
            parameters.add(keyword);
            parameters.add(keyword);
        }
        if (permission != null) {
            predicate.append(" AND JSON_CONTAINS(").append(EFFECTIVE_PERMISSIONS).append(",JSON_QUOTE(?))");
            parameters.add(permission);
        }
        if (status != null) {
            predicate.append(" AND BINARY (CASE WHEN BINARY r.status=BINARY 'ACTIVE' AND ")
                .append(dateKeySql("r.valid_until_iso")).append(" < ? THEN 'EXPIRED' ELSE r.status END)=BINARY ?");
            parameters.add(dateKey(today));
            parameters.add(status);
        }
        if (from != null) {
            predicate.append(" AND ").append(dateKeySql("r.valid_until_iso")).append(" >= ?");
            parameters.add(dateKey(from));
        }
        if (until != null) {
            predicate.append(" AND ").append(dateKeySql("r.valid_from_iso")).append(" <= ?");
            parameters.add(dateKey(until));
        }
        long offset = Math.multiplyExact((long) page - 1, (long) pageSize);
        String sql = "SELECT counted.n AS result_total,selected.id,selected.source_tenant_id,selected.source_tenant_code,"
            + "selected.target_tenant_id,selected.target_tenant_code,selected.permission_semantics_version,selected.revision,"
            + "selected.valid_from_iso,selected.valid_until_iso,selected.description,selected.status,selected.created_at_iso,"
            + "selected.updated_at_iso,selected.request_command,selected.request_command_sha256,selected.legacy_source,"
            + "selected.effective_permissions FROM (SELECT COUNT(*) AS n" + predicate
            + ") counted LEFT JOIN (SELECT " + RELATION_COLUMNS + predicate + " ORDER BY r.created_at_iso DESC,r.id DESC LIMIT ? OFFSET ?)"
            + " selected ON 1=1 ORDER BY selected.created_at_iso DESC,selected.id DESC";
        var args = new java.util.ArrayList<>(parameters);
        args.addAll(parameters);
        args.add(pageSize);
        args.add(offset);
        RelationPage result = jdbc.query(sql, rs -> {
            if (!rs.next()) throw new TenantLifecycleFenceException("跨企业列表总数不可核");
            long total = rs.getLong("result_total");
            if (rs.wasNull() || total < 0) throw new TenantLifecycleFenceException("跨企业列表总数无效");
            var values = new java.util.ArrayList<Relation>();
            do {
                if (rs.getObject("id") != null) values.add(relation(rs));
            } while (rs.next());
            return new RelationPage(total, List.copyOf(values));
        }, args.toArray());
        requireSession();
        return Objects.requireNonNull(result);
    }

    /** 仅用于规划本人候选锁集；双方锁定后必须重复读取并逐值比较。 */
    List<SwitchHint> findSwitchHints(long homeId, long userId) {
        requireSession();
        if (homeId <= 0 || userId <= 0) throw new TenantLifecycleFenceException("跨企业切换候选身份无效");
        var rows = jdbc.query("SELECT r.id,r.source_tenant_id,r.source_tenant_code,r.target_tenant_id,"
            + "r.target_tenant_code,r.status,r.valid_from_iso,r.valid_until_iso,a.state AS assignment_state "
            + "FROM cross_tenant_authorization r JOIN cross_tenant_assignment a ON a.authorization_id=r.id "
            + "WHERE r.target_tenant_id=? AND a.user_id=? ORDER BY r.id", (rs, n) -> {
                try {
                    long id = rs.getLong("id"), sourceId = rs.getLong("source_tenant_id"), targetId = rs.getLong("target_tenant_id");
                    String sourceCode = rs.getString("source_tenant_code"), targetCode = rs.getString("target_tenant_code");
                    String state = rs.getString("assignment_state"), status = rs.getString("status");
                    String fromText = rs.getString("valid_from_iso"), untilText = rs.getString("valid_until_iso");
                    LocalDate from = LocalDate.parse(fromText), until = LocalDate.parse(untilText);
                    if (id <= 0 || sourceId <= 0 || targetId != homeId || sourceId == targetId || sourceCode == null
                        || targetCode == null || sourceCode.equals(targetCode) || state == null || status == null
                        || !Set.of("ACTIVE", "REMOVED").contains(state) || !Set.of("ACTIVE", "REVOKED", "EXPIRED").contains(status)
                        || !from.toString().equals(fromText) || !until.toString().equals(untilText) || until.isBefore(from)) {
                        throw new IllegalArgumentException();
                    }
                    return new SwitchHint(id, sourceId, sourceCode, targetId, targetCode, status, from, until, state);
                } catch (RuntimeException unknown) { throw new TenantLifecycleFenceException("本人跨企业切换候选事实不可核"); }
            }, homeId, userId);
        requireSession();
        return List.copyOf(rows);
    }
    Optional<Relation> findByRequestKey(long sourceId, byte[] key) {
        requireSession();
        var rows = jdbc.query(SELECT_RELATION + " WHERE r.source_tenant_id=? AND r.request_key_bytes=? FOR UPDATE",
            (rs, n) -> relation(rs), sourceId, key);
        requireSession();
        if (rows.size() > 1) throw new TenantLifecycleFenceException("跨企业请求键不唯一");
        return rows.stream().findFirst();
    }

    /** 非锁定关系候选；进入写入时仍须按ID锁读并比较。 */
    Optional<Relation> findRelationHint(long id) {
        requireSession();
        var rows = jdbc.query(SELECT_RELATION + " WHERE r.id=?", (rs, n) -> relation(rs), id);
        requireSession();
        if (rows.size() > 1) throw new TenantLifecycleFenceException("跨企业关系不唯一");
        return rows.stream().findFirst();
    }
    Optional<Relation> readRelationForSwitch(long id) {
        requireSession();
        var rows = jdbc.query(SELECT_RELATION + " WHERE r.id=? FOR SHARE", (rs, n) -> relation(rs), id);
        requireSession();
        if (rows.size() > 1) throw new TenantLifecycleFenceException("跨企业关系不唯一");
        return rows.stream().findFirst();
    }
    Optional<Relation> lockRelation(long id) {
        requireSession();
        var rows = jdbc.query(SELECT_RELATION + " WHERE r.id=? FOR UPDATE", (rs, n) -> relation(rs), id);
        requireSession();
        if (rows.size() > 1) throw new TenantLifecycleFenceException("跨企业关系不唯一");
        return rows.stream().findFirst();
    }

    Relation insertRelation(long sourceId, String sourceCode, long targetId, String targetCode,
            Set<CrossTenantPackageCatalog.PermissionPackage> packages, String version,
            LocalDate from, LocalDate until, String description, String requestKey,
            byte[] command, byte[] digest, String now) {
        requireSession();
        String encoded = encodePackages(packages);
        var keys = new GeneratedKeyHolder();
        int changed = jdbc.update(connection -> {
            var statement = connection.prepareStatement("INSERT INTO cross_tenant_authorization "
                + "(source_tenant_id,target_tenant_id,source_tenant_code,target_tenant_code,permissions,"
                + "valid_from_iso,valid_until_iso,description,status,created_at_iso,updated_at_iso,"
                + "permission_semantics_version,revision,request_key,request_command,request_command_sha256) "
                + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)", Statement.RETURN_GENERATED_KEYS);
            statement.setLong(1, sourceId); statement.setLong(2, targetId);
            statement.setString(3, sourceCode); statement.setString(4, targetCode); statement.setString(5, encoded);
            statement.setString(6, from.toString()); statement.setString(7, until.toString());
            statement.setString(8, description); statement.setString(9, "ACTIVE");
            statement.setString(10, now); statement.setString(11, now); statement.setString(12, version);
            statement.setLong(13, INITIAL_RELATION_REVISION); statement.setString(14, requestKey); statement.setBytes(15, command); statement.setBytes(16, digest);
            return statement;
        }, keys);
        Number generated = keys.getKey();
        if (changed != 1 || generated == null || generated.longValue() <= 0) throw new TenantLifecycleFenceException("跨企业关系新增结果无效");
        Relation actual = lockRelation(generated.longValue()).orElseThrow(() -> new TenantLifecycleFenceException("跨企业关系写后缺失"));
        if (actual.sourceId() != sourceId || actual.targetId() != targetId || !sourceCode.equals(actual.sourceCode())
            || !targetCode.equals(actual.targetCode()) || !packages.equals(actual.packages()) || !version.equals(actual.version())
            || actual.revision() != 1 || !from.equals(actual.from()) || !until.equals(actual.until())
            || !Objects.equals(description, actual.description()) || !"ACTIVE".equals(actual.status())
            || !now.equals(actual.createdAt()) || !now.equals(actual.updatedAt())
            || !java.util.Arrays.equals(command, actual.requestCommand()) || !java.util.Arrays.equals(digest, actual.requestDigest())) {
            throw new TenantLifecycleFenceException("跨企业关系写后事实不一致");
        }
        return actual;
    }

    Relation updateRelation(Relation before, Set<CrossTenantPackageCatalog.PermissionPackage> packages, String version,
            LocalDate until, String description, String status, String now) {
        requireSession();
        long revision = Math.incrementExact(before.revision());
        String permissionsColumn = before.legacyTimeZone() == null ? "permissions" : "adopted_permissions";
        int changed = jdbc.update("UPDATE cross_tenant_authorization SET " + permissionsColumn + "=COALESCE(?," + permissionsColumn
            + "),permission_semantics_version=?,"
            + "valid_until_iso=?,description=?,status=?,revision=?,updated_at_iso=? "
            + "WHERE id=? AND revision=? AND BINARY status=BINARY ?",
            packages.equals(before.packages()) ? null : encodePackages(packages), version,
            until.toString(), description, status, revision, now, before.id(), before.revision(), before.status());
        Relation actual = lockRelation(before.id())
            .orElseThrow(() -> new TenantLifecycleFenceException("跨企业关系写后缺失"));
        if (changed != 1 || actual.revision() != revision || !status.equals(actual.status())
            || actual.sourceId() != before.sourceId() || actual.targetId() != before.targetId()
            || !actual.sourceCode().equals(before.sourceCode()) || !actual.targetCode().equals(before.targetCode())
            || !actual.from().equals(before.from()) || !until.equals(actual.until()) || !packages.equals(actual.packages())
            || !version.equals(actual.version()) || !Objects.equals(description, actual.description())
            || !Objects.equals(before.legacyTimeZone(), actual.legacyTimeZone())
            || !Objects.equals(before.createdAt(), actual.createdAt()) || !now.equals(actual.updatedAt())) {
            throw new TenantLifecycleFenceException("跨企业关系写后事实不一致");
        }
        return actual;
    }

    List<Assignment> lockActiveAssignments(long authorizationId) {
        requireSession();
        return List.copyOf(jdbc.query("SELECT authorization_id,user_id,state,revision,assigned_permissions,"
            + "permission_semantics_version FROM cross_tenant_assignment WHERE authorization_id=? "
            + "AND BINARY state=BINARY 'ACTIVE' ORDER BY user_id FOR UPDATE", (rs, n) -> assignment(rs), authorizationId));
    }

    List<RevokedAssignment> lockRevokedAssignments(Relation relation, long actorId, String occurredAt) {
        requireSession();
        if (relation == null || relation.id() <= 0 || !"REVOKED".equals(relation.status())
            || actorId <= 0 || occurredAt == null || occurredAt.isEmpty()) {
            throw new TenantLifecycleFenceException("跨企业撤销分配历史读取条件无效");
        }
        var rows = jdbc.query("SELECT h.authorization_id,h.user_id,h.state,h.revision,h.assigned_permissions,"
            + "h.permission_semantics_version,h.change_kind,h.initiator_kind,h.executor_kind,h.initiator_id,h.executor_id,"
            + "h.occurred_at_iso,h.audit_event_ref,a.authorization_id AS current_authorization_id,"
            + "a.user_id AS current_user_id,a.state AS current_state,a.revision AS current_revision,"
            + "a.assigned_permissions AS current_packages,a.permission_semantics_version AS current_version "
            + "FROM cross_tenant_assignment_revision h LEFT JOIN cross_tenant_assignment a "
            + "ON a.authorization_id=h.authorization_id AND a.user_id=h.user_id "
            + "WHERE h.authorization_id=? AND h.change_kind='AUTHORIZATION_REVOKED' "
            + "ORDER BY h.user_id,h.revision FOR UPDATE", (rs, n) -> {
                Assignment historical = assignment(rs);
                if (historical.authorizationId() != relation.id() || historical.revision() <= 1
                    || !"REMOVED".equals(historical.state()) || historical.packages().isEmpty()
                    || !"AUTHORIZATION_REVOKED".equals(rs.getString("change_kind"))
                    || !"USER".equals(rs.getString("initiator_kind")) || !"USER".equals(rs.getString("executor_kind"))
                    || actorId != rs.getLong("initiator_id") || actorId != rs.getLong("executor_id")
                    || !occurredAt.equals(rs.getString("occurred_at_iso"))) {
                    throw new TenantLifecycleFenceException("跨企业撤销分配历史事实不一致");
                }
                if (historical.authorizationId() != rs.getLong("current_authorization_id")
                    || historical.userId() != rs.getLong("current_user_id")
                    || !historical.state().equals(rs.getString("current_state"))
                    || historical.revision() != rs.getLong("current_revision")
                    || !historical.version().equals(rs.getString("current_version"))
                    || !historical.packages().equals(parsePackages(rs.getString("current_packages")))) {
                    throw new TenantLifecycleFenceException("跨企业撤销分配与当前事实不一致");
                }
                return new RevokedAssignment(historical, revokedAssignmentReference(rs.getBytes("audit_event_ref")));
            }, relation.id());
        long previousUserId = 0;
        for (RevokedAssignment row : rows) {
            long userId = row.assignment().userId();
            if (userId <= previousUserId) throw new TenantLifecycleFenceException("跨企业撤销分配历史成员不唯一");
            previousUserId = userId;
        }
        requireSession();
        return List.copyOf(rows);
    }

    private static String revokedAssignmentReference(byte[] bytes) {
        if (bytes == null || bytes.length == 0 || bytes.length > 128) {
            throw new TenantLifecycleFenceException("跨企业撤销分配历史审计引用无效");
        }
        String reference = new String(bytes, StandardCharsets.US_ASCII);
        try {
            byte[] decoded = Base64.getUrlDecoder().decode(reference);
            if (Base64.getUrlEncoder().withoutPadding().encodeToString(decoded).equals(reference)) return reference;
        } catch (IllegalArgumentException invalid) {
            throw new TenantLifecycleFenceException("跨企业撤销分配历史审计引用无效");
        }
        throw new TenantLifecycleFenceException("跨企业撤销分配历史审计引用无效");
    }

    Optional<Assignment> lockAssignment(long authorizationId, long userId) {
        return readAssignment(authorizationId, userId, true);
    }

    Optional<Assignment> readAssignmentForSwitch(long authorizationId, long userId) {
        return readAssignment(authorizationId, userId, false);
    }

    private Optional<Assignment> readAssignment(long authorizationId, long userId, boolean write) {
        requireSession();
        var rows = jdbc.query("SELECT authorization_id,user_id,state,revision,assigned_permissions,permission_semantics_version "
            + "FROM cross_tenant_assignment WHERE authorization_id=? AND user_id=? " + (write ? "FOR UPDATE" : "FOR SHARE"),
            (rs, n) -> assignment(rs), authorizationId, userId);
        requireSession();
        if (rows.size() > 1) throw new TenantLifecycleFenceException("跨企业分配不唯一");
        return rows.stream().findFirst();
    }

    private static Assignment assignment(java.sql.ResultSet rs) throws java.sql.SQLException {
        Long revision = rs.getObject("revision", Long.class);
        String state = rs.getString("state"), version = rs.getString("permission_semantics_version");
        long authorizationId = rs.getLong("authorization_id"), userId = rs.getLong("user_id");
        if (authorizationId <= 0 || userId <= 0 || revision == null || revision <= 0 || state == null
            || !Set.of("ACTIVE", "REMOVED").contains(state)) throw new TenantLifecycleFenceException("跨企业旧分配版本事实未知");
        try { CrossTenantPackageCatalog.packageActions(version); }
        catch (RuntimeException unknown) { throw new TenantLifecycleFenceException("跨企业分配语义版本不可核"); }
        var assigned = parsePackages(rs.getString("assigned_permissions"), "REMOVED".equals(state));
        if ("ACTIVE".equals(state) && assigned.isEmpty()) throw new TenantLifecycleFenceException("有效分配权限为空");
        return new Assignment(authorizationId, userId, state, revision, assigned, version);
    }

    Assignment removeAssignment(Assignment before) {
        return changeAssignment(before, before.packages(), "REMOVED");
    }

    Assignment narrowAssignment(Assignment before, Set<CrossTenantPackageCatalog.PermissionPackage> packages) {
        return changeAssignment(before, packages, packages.isEmpty() ? "REMOVED" : "ACTIVE");
    }

    private Assignment changeAssignment(Assignment before, Set<CrossTenantPackageCatalog.PermissionPackage> packages,
            String state) {
        requireSession();
        if (before == null || !"ACTIVE".equals(before.state()) || before.revision() == Long.MAX_VALUE) {
            throw new TenantLifecycleFenceException("跨企业待移除分配事实无效");
        }
        long revision = before.revision() + 1;
        int changed = jdbc.update("UPDATE cross_tenant_assignment SET state=?,revision=?,assigned_permissions=? "
            + "WHERE authorization_id=? AND user_id=? AND revision=? AND BINARY state=BINARY 'ACTIVE'",
            state, revision, packages.isEmpty() ? "[]" : encodePackages(packages),
            before.authorizationId(), before.userId(), before.revision());
        if (changed != 1) throw new TenantLifecycleFenceException("跨企业分配移除行数不符");
        Assignment actual = lockAssignment(before.authorizationId(), before.userId())
            .orElseThrow(() -> new TenantLifecycleFenceException("跨企业分配移除后缺失"));
        if (!state.equals(actual.state()) || actual.revision() != revision
            || !actual.packages().equals(packages) || !actual.version().equals(before.version())) {
            throw new TenantLifecycleFenceException("跨企业分配移除后事实不一致");
        }
        return actual;
    }

    Assignment saveAssignment(long authorizationId, long userId, Assignment before,
            Set<CrossTenantPackageCatalog.PermissionPackage> packages, String version) {
        requireSession();
        String encoded = encodePackages(packages);
        long revision;
        int changed;
        if (before == null) {
            revision = 1;
            changed = jdbc.update("INSERT INTO cross_tenant_assignment "
                + "(authorization_id,user_id,permissions,state,revision,assigned_permissions,permission_semantics_version) "
                + "VALUES (?,?,NULL,'ACTIVE',1,?,?)", authorizationId, userId, encoded, version);
        } else {
            if (before.authorizationId() != authorizationId || before.userId() != userId || before.revision() == Long.MAX_VALUE) {
                throw new TenantLifecycleFenceException("跨企业分配版本无效");
            }
            revision = before.revision() + 1;
            changed = jdbc.update("UPDATE cross_tenant_assignment SET state='ACTIVE',revision=?,assigned_permissions=?,"
                + "permission_semantics_version=? WHERE authorization_id=? AND user_id=? AND revision=? AND state=?",
                revision, encoded, version, authorizationId, userId, before.revision(), before.state());
        }
        if (changed != 1) throw new TenantLifecycleFenceException("跨企业分配写入数量不符");
        Assignment actual = lockAssignment(authorizationId, userId)
            .orElseThrow(() -> new TenantLifecycleFenceException("跨企业分配写后缺失"));
        if (actual.revision() != revision || !"ACTIVE".equals(actual.state())
            || !packages.equals(actual.packages()) || !version.equals(actual.version())) {
            throw new TenantLifecycleFenceException("跨企业分配写后事实不一致");
        }
        return actual;
    }

    void appendAssignmentRevision(Assignment actual, String changeKind, Long actorUserId, String occurredAt,
            String eventReference) {
        if (actorUserId == null && !"AUTHORIZATION_EXPIRED".equals(changeKind)) {
            throw new TenantLifecycleFenceException("跨企业分配历史来源不完整");
        }
        appendAssignmentRevision(actual, changeKind, actorUserId == null ? "SYSTEM_TASK" : "USER", actorUserId,
            occurredAt, eventReference);
    }

    void appendLifecycleAssignmentRevision(Assignment actual, long actorUserId, String occurredAt, String eventReference) {
        if (actual == null || !"REMOVED".equals(actual.state())) {
            throw new TenantLifecycleFenceException("跨企业生命周期分配历史状态不符");
        }
        appendAssignmentRevision(actual, "LIFECYCLE_ASSIGNMENT_CLEAR", "PLATFORM_USER", actorUserId, occurredAt, eventReference);
    }

    private void appendAssignmentRevision(Assignment actual, String changeKind, String actorKind, Long actorUserId,
            String occurredAt, String eventReference) {
        requireSession();
        if (actual == null || actorUserId != null && actorUserId <= 0
            || occurredAt == null || eventReference == null
            || !eventReference.matches("[A-Za-z0-9_-]{1,128}")) throw new TenantLifecycleFenceException("跨企业分配历史来源不完整");
        byte[] reference = eventReference.getBytes(StandardCharsets.US_ASCII);
        int changed = jdbc.update("INSERT INTO cross_tenant_assignment_revision "
            + "(authorization_id,user_id,revision,state,assigned_permissions,permission_semantics_version,change_kind,"
            + "initiator_kind,executor_kind,initiator_id,executor_id,occurred_at_iso,audit_event_ref) "
            + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)", actual.authorizationId(), actual.userId(),
            actual.revision(), actual.state(), actual.packages().isEmpty() ? "[]" : encodePackages(actual.packages()), actual.version(), changeKind,
            actorKind, actorKind, actorUserId, actorUserId, occurredAt, reference);
        if (changed != 1) throw new TenantLifecycleFenceException("跨企业分配历史写入数量不符");
        var rows = jdbc.query("SELECT state,assigned_permissions,permission_semantics_version,change_kind,initiator_kind,"
            + "executor_kind,initiator_id,executor_id,occurred_at_iso,audit_event_ref FROM cross_tenant_assignment_revision "
            + "WHERE authorization_id=? AND user_id=? AND revision=?", (rs, n) ->
                Objects.equals(actual.state(), rs.getString("state"))
                && actual.packages().equals(parsePackages(rs.getString("assigned_permissions"), "REMOVED".equals(actual.state())))
                && Objects.equals(actual.version(), rs.getString("permission_semantics_version"))
                && Objects.equals(changeKind, rs.getString("change_kind"))
                && actorKind.equals(rs.getString("initiator_kind")) && actorKind.equals(rs.getString("executor_kind"))
                && Objects.equals(actorUserId, rs.getObject("initiator_id", Long.class))
                && Objects.equals(actorUserId, rs.getObject("executor_id", Long.class))
                && Objects.equals(occurredAt, rs.getString("occurred_at_iso"))
                && java.util.Arrays.equals(reference, rs.getBytes("audit_event_ref")),
            actual.authorizationId(), actual.userId(), actual.revision());
        if (!List.of(Boolean.TRUE).equals(rows)) throw new TenantLifecycleFenceException("跨企业分配历史回读不一致");
        requireSession();
    }
    private Relation relation(java.sql.ResultSet row) throws java.sql.SQLException {
        try {
            long id = row.getLong("id"), sourceId = row.getLong("source_tenant_id"), targetId = row.getLong("target_tenant_id");
            Long revision = row.getObject("revision", Long.class);
            String version = row.getString("permission_semantics_version"), status = row.getString("status");
            if (id <= 0 || sourceId <= 0 || targetId <= 0 || sourceId == targetId || revision == null || revision <= 0
                || !Set.of("ACTIVE", "REVOKED", "EXPIRED").contains(status)) throw new IllegalArgumentException();
            CrossTenantPackageCatalog.packageActions(version);
            var packages = parsePackages(row.getString("effective_permissions"));
            String source = row.getString("legacy_source");
            java.time.ZoneId legacyTimeZone = null;
            if (source != null) {
                var proof = archiveJson(source, JsonNodeType.OBJECT);
                var zone = proof.path("originalTimeZone").textValue();
                if (zone == null) throw new IllegalArgumentException();
                legacyTimeZone = java.time.ZoneId.of(zone);
            }
            LocalDate from = LocalDate.parse(row.getString("valid_from_iso"));
            LocalDate until = LocalDate.parse(row.getString("valid_until_iso"));
            if (until.isBefore(from)) throw new IllegalArgumentException();
            return new Relation(id, sourceId, row.getString("source_tenant_code"), targetId,
                row.getString("target_tenant_code"), packages, version, revision, from, until,
                row.getString("description"), status, row.getString("created_at_iso"), row.getString("updated_at_iso"),
                row.getBytes("request_command"), row.getBytes("request_command_sha256"), legacyTimeZone);
        } catch (RuntimeException invalid) { throw new TenantLifecycleFenceException("跨企业版本化关系事实不可核"); }
    }

    static String encodePackages(Set<CrossTenantPackageCatalog.PermissionPackage> packages) {
        if (packages == null || packages.isEmpty()) throw new IllegalArgumentException("跨企业权限包不能为空");
        var array = JSON.createArrayNode();
        packages.stream().map(Enum::name).sorted().forEach(array::add);
        return array.toString();
    }

    static Set<CrossTenantPackageCatalog.PermissionPackage> parsePackages(String raw) {
        return parsePackages(raw, false);
    }

    static Set<CrossTenantPackageCatalog.PermissionPackage> parsePackages(String raw, boolean allowEmpty) {
        try {
            JsonNode array = JSON.readTree(raw);
            if (array == null || !array.isArray()) throw new IllegalArgumentException();
            var result = EnumSet.noneOf(CrossTenantPackageCatalog.PermissionPackage.class);
            for (JsonNode value : array) {
                if (!value.isTextual() || !result.add(CrossTenantPackageCatalog.PermissionPackage.valueOf(value.textValue()))) {
                    throw new IllegalArgumentException();
                }
            }
            if (!allowEmpty && result.isEmpty()) throw new IllegalArgumentException();
            return Set.copyOf(result);
        } catch (java.io.IOException | IllegalArgumentException invalid) {
            throw new TenantLifecycleFenceException("跨企业权限包事实不可核");
        }
    }
}
