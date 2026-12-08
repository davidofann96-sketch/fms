package com.fms.auth;

import com.fasterxml.jackson.annotation.JsonValue;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 平台身份控制面的资格变化比较记录；不授予业务权限，不替代员工、成员和身份权威。 */
public final class IdentityQualificationState {
    private static final String FAILURE = "身份资格元数据不可核";
    private static final String ANCHOR = "identity_qualification_anchor";
    private static final String TARGET = "identity_qualification_target";
    private static final String WHERE_DOMAIN = " WHERE domain_kind=? AND domain_id=?";
    private static final String WHERE_TARGET = WHERE_DOMAIN + " AND target_kind=? AND target_key=?";
    private static final String COLUMNS = "qualification_epoch,committed_seq,coverage_state";
    private static final Comparator<Domain> ORDER = Comparator.comparingLong(Domain::id);
    private final PrimaryTransactionContexts contexts;

    public IdentityQualificationState(PrimaryTransactionContexts contexts) {
        this.contexts = Objects.requireNonNull(contexts);
    }

    public enum Mode { READ, WRITE }
    private enum Coverage { KNOWN, UNKNOWN }
    private enum Kind { PUBLIC_USER, TENANT_COMMON, EMPLOYEE_ID, EMPLOYEE_WX, MEMBER }

    /** 企业ID须来自调用方原有可信来源；此定位值不是企业授权证明。 */
    public record Domain(long id) {
        public Domain { if (id < 0) throw new IllegalArgumentException(FAILURE); }
        public static Domain publicIdentity() { return new Domain(0); }
        public static Domain tenant(long tenantId) {
            if (tenantId <= 0) throw new IllegalArgumentException(FAILURE);
            return new Domain(tenantId);
        }
        private byte[] kind() { return ascii(id == 0 ? "PUBLIC" : "TENANT"); }
        @JsonValue public String safeValue() { return "身份资格域"; }
        @Override public String toString() { return safeValue(); }
    }

    public record LockRequest(Domain domain, Mode mode) {
        public LockRequest { Objects.requireNonNull(domain); Objects.requireNonNull(mode); }
    }

    /** 只接受真实空源新装能力；已有锚和历史目标绝不重建或提升。 */
    void initializeFreshPublic(Connection connection, PrimaryTransactionContexts.CurrentTransaction original,
            GlobalLoginIdentityCoverage.FreshInstallation fresh) {
        try {
            if (fresh == null) throw unavailable();
            original.assertBound(connection); fresh.requireEmptyBeforeCreation(connection);
            Domain domain = Domain.publicIdentity();
            var existing = read(connection, ANCHOR, COLUMNS, WHERE_DOMAIN, domain, null, " FOR UPDATE");
            requireNoTargets(connection, domain);
            if (existing.isPresent()) {
                if (existing.get().coverage != Coverage.KNOWN || existing.get().sequence != 0) throw unavailable();
                return;
            }
            insertAnchor(connection, domain, newEpoch());
            original.assertBound(connection); fresh.requireEmptyBeforeCreation(connection);
        } catch (SQLException | RuntimeException | Error failure) { reject(original); throw unavailable(); }
    }

    /** 仅新企业的原创建能力可建立其首次资格域；任何旧锚或旧目标均拒绝覆盖。 */
    public void initializeFreshTenant(Connection connection, PrimaryTransactionContexts.CurrentTransaction original,
            com.fms.tenant.TenantService.ProvisioningContext context, org.mybatis.spring.SqlSessionTemplate sessions) {
        try {
            if (context == null || sessions == null) throw unavailable();
            original.assertBound(connection); context.requireMapperSource(contexts.dataSource());
            context.assertBound(connection);
            var environment = sessions.getSqlSessionFactory().getConfiguration().getEnvironment();
            if (environment == null || environment.getDataSource() != contexts.dataSource()
                || sessions.getExecutorType() != org.apache.ibatis.session.ExecutorType.SIMPLE
                || !(environment.getTransactionFactory() instanceof org.mybatis.spring.transaction.SpringManagedTransactionFactory)
                || sessions.getConnection() != connection) throw unavailable();
            Guard publicGuard = null;
            for (var sync : TransactionSynchronizationManager.getSynchronizations()) {
                if (sync instanceof Guard found && found.source == contexts.dataSource()) { publicGuard = found; break; }
            }
            if (publicGuard == null) throw unavailable();
            publicGuard.check(connection);
            Anchor publicAnchor = publicGuard.anchors.get(Domain.publicIdentity());
            if (publicGuard.anchors.size() != 1 || publicAnchor == null
                || publicAnchor.mode != Mode.WRITE || publicAnchor.dirty) throw unavailable();
            Domain domain = Domain.tenant(context.getTenantId());
            if (read(connection, ANCHOR, COLUMNS, WHERE_DOMAIN, domain, null, " FOR UPDATE").isPresent()) throw unavailable();
            requireNoTargets(connection, domain);
            try (var statement = connection.prepareStatement("SELECT user_id FROM identity_tenant_member WHERE tenant_id=? LIMIT 1 FOR UPDATE")) {
                statement.setLong(1, domain.id());
                try (var rows = statement.executeQuery()) {
                    if (rows.next() || rows.getWarnings() != null || statement.getWarnings() != null) throw unavailable();
                }
            }
            byte[] epoch = newEpoch();
            insertAnchor(connection, domain, epoch);
            try (var statement = connection.prepareStatement("INSERT INTO " + TARGET
                    + " (domain_kind,domain_id,target_kind,target_key,qualification_epoch,last_qualification_change_seq,coverage_state) "
                    + "VALUES (?,?,?,?,?,0,?)")) {
                bindTarget(statement, 1, Target.tenantCommon(domain)); statement.setBytes(5, epoch);
                statement.setBytes(6, ascii(Coverage.KNOWN.name())); updateOne(statement);
            }
            context.assertBound(connection); original.assertBound(connection);
            TransactionSynchronizationManager.registerSynchronization(
                new FreshTenantMarker(contexts.dataSource(), connection, context, domain, epoch));
        } catch (SQLException | RuntimeException | Error failure) { reject(original); throw unavailable(); }
    }

    private static void requireNoTargets(Connection connection, Domain domain) throws SQLException {
        try (var statement = connection.prepareStatement("SELECT target_kind FROM " + TARGET + WHERE_DOMAIN + " LIMIT 1 FOR UPDATE")) {
            bindDomain(statement, 1, domain);
            try (var rows = statement.executeQuery()) {
                if (rows.next() || rows.getWarnings() != null || statement.getWarnings() != null) throw unavailable();
            }
        }
    }
    private static byte[] newEpoch() {
        java.util.UUID value = java.util.UUID.randomUUID();
        byte[] epoch = ByteBuffer.allocate(16).putLong(value.getMostSignificantBits()).putLong(value.getLeastSignificantBits()).array();
        if (Arrays.equals(epoch, new byte[16])) throw unavailable();
        return epoch;
    }
    private static void insertAnchor(Connection connection, Domain domain, byte[] epoch) throws SQLException {
        try (var statement = connection.prepareStatement("INSERT INTO " + ANCHOR
                + " (domain_kind,domain_id,qualification_epoch,committed_seq,coverage_state) VALUES (?,?,?,0,?)")) {
            bindDomain(statement, 1, domain); statement.setBytes(3, epoch);
            statement.setBytes(4, ascii(Coverage.KNOWN.name())); updateOne(statement);
        }
    }

    /** 稳定目标完整字节键；不保存员工资料或当前绑定关系，不向日志和JSON输出标识。 */
    public static final class Target {
        private final Domain domain;
        private final Kind kind;
        private final byte[] key;
        private Target(Domain domain, Kind kind, byte[] key) {
            this.domain = Objects.requireNonNull(domain); this.kind = kind; this.key = key.clone();
            if ((kind == Kind.PUBLIC_USER) != (domain.id == 0)) throw new IllegalArgumentException(FAILURE);
        }
        public static Target publicUser(long userId) { return new Target(Domain.publicIdentity(), Kind.PUBLIC_USER, idBytes(userId)); }
        public static Target tenantCommon(Domain domain) { return new Target(domain, Kind.TENANT_COMMON, new byte[0]); }
        public static Target employee(Domain domain, long employeeId) { return new Target(domain, Kind.EMPLOYEE_ID, idBytes(employeeId)); }
        public static Target member(Domain domain, long userId) { return new Target(domain, Kind.MEMBER, idBytes(userId)); }
        public static Target employeeWx(Domain domain, String wxUserId) {
            try {
                var encoded = StandardCharsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).encode(CharBuffer.wrap(wxUserId));
                if (!encoded.hasRemaining() || encoded.remaining() > 512) throw new IllegalArgumentException(FAILURE);
                byte[] key = new byte[encoded.remaining()]; encoded.get(key);
                return new Target(domain, Kind.EMPLOYEE_WX, key);
            } catch (Exception failure) { throw new IllegalArgumentException(FAILURE); }
        }
        @Override public boolean equals(Object value) {
            return value instanceof Target target && domain.equals(target.domain) && kind == target.kind && Arrays.equals(key, target.key);
        }
        @Override public int hashCode() { return Objects.hash(domain, kind, Arrays.hashCode(key)); }
        @JsonValue public String safeValue() { return "身份资格目标"; }
        @Override public String toString() { return safeValue(); }
    }

    /** 只由持久锚产生的领取基线；须与原尝试的领取CAS在同一事务持久保存。 */
    public static final class Baseline {
        private final Domain domain;
        private final byte[] epoch;
        private final long sequence;
        private Baseline(Domain domain, Version version) {
            this.domain = domain; this.epoch = version.epoch.clone(); this.sequence = version.sequence;
        }
        /** 仅恢复原受控持久尝试的比较值；使用前仍须由当前 Window 重核，不能据此授予资格。 */
        public static Baseline restore(Domain domain, byte[] epoch, long sequence) {
            return new Baseline(Objects.requireNonNull(domain), new Version(epoch, sequence, null));
        }
        public byte[] epoch() { return epoch.clone(); }
        public long sequence() { return sequence; }
        @JsonValue public String safeValue() { return "身份资格基线"; }
        @Override public String toString() { return safeValue(); }
    }

    /** 原资格写者先取得全部所需锚，后锁业务行；不得由HTTP请求直接选择授权范围。 */
    public Window lock(Connection connection, PrimaryTransactionContexts.CurrentTransaction original,
                       Collection<LockRequest> requests) {
        try {
            original.assertBound(connection);
            var current = contexts.requireCurrent();
            current.assertBound(connection);
            var sorted = new ArrayList<>(requests);
            if (sorted.isEmpty()) throw new IllegalStateException(FAILURE);
            sorted.sort(Comparator.comparing(LockRequest::domain, ORDER));
            var wanted = new LinkedHashMap<Domain, Mode>();
            for (var request : sorted) {
                if (wanted.putIfAbsent(request.domain, request.mode) != null) throw new IllegalStateException(FAILURE);
            }
            Guard guard = null;
            for (var sync : TransactionSynchronizationManager.getSynchronizations()) {
                if (sync instanceof Guard found && found.source == contexts.dataSource()) { guard = found; break; }
            }
            if (guard == null) {
                guard = new Guard(contexts.dataSource(), connection);
                TransactionSynchronizationManager.registerSynchronization(guard);
                for (var request : wanted.entrySet()) {
                    var version = read(connection, ANCHOR, COLUMNS, WHERE_DOMAIN,
                        request.getKey(), null, request.getValue() == Mode.WRITE ? " FOR UPDATE" : " LOCK IN SHARE MODE")
                        .orElseThrow(() -> new IllegalStateException(FAILURE));
                    guard.anchors.put(request.getKey(), new Anchor(request.getValue(), version));
                }
            } else {
                guard.check(connection);
                for (var request : wanted.entrySet()) {
                    Anchor anchor = guard.anchors.get(request.getKey());
                    if (anchor == null || anchor.mode == Mode.READ && request.getValue() == Mode.WRITE) throw new IllegalStateException(FAILURE);
                }
            }
            return new Window(connection, original, current, guard, Map.copyOf(wanted));
        } catch (SQLException | RuntimeException | Error failure) { reject(original); throw unavailable(); }
    }

    /** 新企业ID产生后，仅原创建能力可在已锁公共域后追加该企业域。 */
    public Window lockFreshProvisioning(Connection connection, PrimaryTransactionContexts.CurrentTransaction original,
            com.fms.tenant.TenantService.ProvisioningContext context, org.mybatis.spring.SqlSessionTemplate sessions) {
        PrimaryTransactionContexts.CurrentTransaction current = null;
        try {
            if (context == null || sessions == null) throw unavailable();
            original.assertBound(connection); context.requireMapperSource(contexts.dataSource()); context.assertBound(connection);
            var environment = sessions.getSqlSessionFactory().getConfiguration().getEnvironment();
            if (environment == null || environment.getDataSource() != contexts.dataSource()
                || sessions.getExecutorType() != org.apache.ibatis.session.ExecutorType.SIMPLE
                || !(environment.getTransactionFactory() instanceof org.mybatis.spring.transaction.SpringManagedTransactionFactory)
                || sessions.getConnection() != connection) throw unavailable();
            current = contexts.requireCurrent(); current.assertBound(connection);
            Guard guard = null;
            for (var sync : TransactionSynchronizationManager.getSynchronizations()) {
                if (sync instanceof Guard found && found.source == contexts.dataSource()) { guard = found; break; }
            }
            if (guard == null) throw unavailable();
            guard.check(connection);
            Domain publicDomain = Domain.publicIdentity(), tenant = Domain.tenant(context.getTenantId());
            FreshTenantMarker fresh = null;
            for (var sync : TransactionSynchronizationManager.getSynchronizations()) {
                if (sync instanceof FreshTenantMarker found && found.source == contexts.dataSource()
                    && found.context == context && found.domain.equals(tenant)) { fresh = found; break; }
            }
            if (fresh == null || fresh.owner != Thread.currentThread() || fresh.connection != connection
                || fresh.claimed || fresh.suspended) {
                throw unavailable();
            }
            Anchor publicAnchor = guard.anchors.get(publicDomain);
            if (guard.anchors.size() != 1 || publicAnchor == null || publicAnchor.mode != Mode.WRITE || publicAnchor.dirty) {
                throw unavailable();
            }
            Version tenantVersion = read(connection, ANCHOR, COLUMNS, WHERE_DOMAIN, tenant, null, " FOR UPDATE")
                .orElseThrow(IdentityQualificationState::unavailable);
            if (tenantVersion.sequence != 0 || tenantVersion.coverage != Coverage.KNOWN
                || !Arrays.equals(tenantVersion.epoch, fresh.epoch)) throw unavailable();
            Version common = read(connection, TARGET, "qualification_epoch,last_qualification_change_seq,coverage_state",
                WHERE_TARGET, tenant, Target.tenantCommon(tenant), " FOR UPDATE").orElseThrow(IdentityQualificationState::unavailable);
            if (common.sequence != 0 || common.coverage != Coverage.KNOWN
                || !Arrays.equals(common.epoch, tenantVersion.epoch)) throw unavailable();
            guard.anchors.put(tenant, new Anchor(Mode.WRITE, tenantVersion));
            fresh.claimed = true;
            context.assertBound(connection); original.assertBound(connection);
            return new Window(connection, original, current, guard, Map.of(publicDomain, Mode.WRITE, tenant, Mode.WRITE), fresh);
        } catch (SQLException | RuntimeException | Error failure) {
            if (current != null) current.close();
            reject(original); throw unavailable();
        }
    }

    /** 逻辑窗口关闭不释放数据库锁；锁和跨实例防升锁标记都随原事务结束。 */
    public final class Window implements AutoCloseable {
        private final Connection connection;
        private final PrimaryTransactionContexts.CurrentTransaction original, current;
        private final Guard guard;
        private final Map<Domain, Mode> allowed;
        private final FreshTenantMarker freshTenant;
        private boolean active = true;
        private Window(Connection connection, PrimaryTransactionContexts.CurrentTransaction original,
                       PrimaryTransactionContexts.CurrentTransaction current, Guard guard, Map<Domain, Mode> allowed) {
            this(connection, original, current, guard, allowed, null);
        }
        private Window(Connection connection, PrimaryTransactionContexts.CurrentTransaction original,
                       PrimaryTransactionContexts.CurrentTransaction current, Guard guard, Map<Domain, Mode> allowed,
                       FreshTenantMarker freshTenant) {
            this.connection = connection; this.original = original; this.current = current; this.guard = guard; this.allowed = allowed;
            this.freshTenant = freshTenant;
        }
        public Baseline capture(Domain domain) {
            try {
                Anchor anchor = checked(domain, false);
                if (anchor.dirty || anchor.version.coverage != Coverage.KNOWN) throw unavailable();
                return new Baseline(domain, anchor.version);
            } catch (RuntimeException | Error failure) { throw fail(); }
        }
        /** 仅核旧基线的代际、覆盖及水位未倒退；不比较或授权任何业务目标。 */
        public boolean hasComparableEpoch(Baseline baseline) {
            try { return comparable(checked(baseline.domain,false),baseline); }
            catch (RuntimeException | Error failure) { throw fail(); }
        }
        private boolean comparable(Anchor anchor,Baseline baseline) {
            return anchor.version.coverage==Coverage.KNOWN && baseline.sequence<=anchor.version.sequence
                && Arrays.equals(baseline.epoch,anchor.version.epoch);
        }
        public boolean unchanged(Target target, Baseline baseline) {
            try {
                Anchor anchor = checked(target.domain, false);
                if (baseline == null || !target.domain.equals(baseline.domain)) throw unavailable();
                if (!comparable(anchor,baseline)) return false;
                Optional<Version> found = target(target, anchor);
                return found.isPresent() && found.get().coverage == Coverage.KNOWN
                    && Arrays.equals(found.get().epoch, baseline.epoch) && found.get().sequence <= baseline.sequence;
            } catch (SQLException | RuntimeException | Error failure) { throw fail(); }
        }
        /** 仅记录原写者已经核定的真实变化；普通资料和幂等无变化不调用本方法。 */
        public void recordChanges(Collection<Target> changes) {
            recordChanges(changes, java.util.Set.of());
        }

        /** 返回本次已落库的成员资格变更身份，供同一事务的成员管理审计使用。 */
        public String recordMemberChange(long tenantId, long userId) {
            return userId + ":" + recordChangeVersion(tenantId, userId);
        }

        /** 返回本次已落库的企业共同准入资格变更身份，供原企业启停审计使用。 */
        public String recordTenantCommonChange(long tenantId) {
            return tenantId + ":" + recordChangeVersion(tenantId, null);
        }

        private String recordChangeVersion(long tenantId, Long userId) {
            try {
                Domain tenant = Domain.tenant(tenantId);
                Target changedTarget = userId == null ? Target.tenantCommon(tenant) : Target.member(tenant, userId);
                recordChanges(List.of(changedTarget));
                Anchor anchor = checked(tenant, true);
                Version written = target(changedTarget, anchor).orElseThrow(IdentityQualificationState::unavailable);
                if (written.sequence != anchor.version.sequence) throw unavailable();
                return HexFormat.of().formatHex(written.epoch) + ":" + written.sequence;
            } catch (SQLException | RuntimeException | Error failure) { throw fail(); }
        }

        /** 新身份必须来自原创建事务的实际写入证明，不能由请求ID声明为新目标。 */
        public void recordCreatedIdentity(GlobalLoginIdentityCoverage.NewIdentity source) {
            if (source == null) throw fail();
            try {
                check(); long userId = source.createdUserId(connection);
                Domain tenant = Domain.tenant(source.createdTenantId(connection));
                Target publicUser = Target.publicUser(userId), member = Target.member(tenant, userId);
                var targets = List.of(publicUser, member);
                recordChanges(targets, java.util.Set.copyOf(targets));
                source.confirmQualification(connection);
                if (freshTenant != null) {
                    if (!freshTenant.domain.equals(tenant) || freshTenant.completed) throw unavailable();
                    freshTenant.completed = true;
                }
            } catch (RuntimeException | Error failure) { throw fail(); }
        }
        void recordCreatedPublicIdentity(GlobalLoginIdentityCoverage.FreshInstallation source) {
            if (source == null) throw fail();
            try {
                check(); Target target = Target.publicUser(source.requireCreatedPublicIdentity(connection));
                recordChanges(List.of(target), java.util.Set.of(target));
                source.confirmPublicQualification(connection);
            } catch (RuntimeException | Error failure) { throw fail(); }
        }
        private void recordChanges(Collection<Target> changes, java.util.Set<Target> verifiedNew) {
            try {
                check();
                var unique = new HashSet<Target>();
                var grouped = new java.util.TreeMap<Domain, List<Target>>(ORDER);
                for (Target target : changes) {
                    if (!unique.add(target)) throw unavailable();
                    Anchor anchor = checked(target.domain, true);
                    if (anchor.version.sequence == Long.MAX_VALUE) throw unavailable();
                    grouped.computeIfAbsent(target.domain, ignored -> new ArrayList<>()).add(target);
                }
                var previous = new LinkedHashMap<Target, Optional<Version>>();
                for (var entry : grouped.entrySet()) {
                    Anchor anchor = guard.anchors.get(entry.getKey());
                    for (Target target : entry.getValue()) previous.put(target, target(target, anchor));
                }
                for (var entry : grouped.entrySet()) {
                    Anchor anchor = guard.anchors.get(entry.getKey());
                    Version next = new Version(anchor.version.epoch, anchor.version.sequence + 1, anchor.version.coverage);
                    for (Target target : entry.getValue()) writeTarget(target, previous.get(target), next,
                        verifiedNew.contains(target) && anchor.version.coverage == Coverage.KNOWN);
                    try (var statement = connection.prepareStatement("UPDATE " + ANCHOR + " SET committed_seq=?" + WHERE_DOMAIN
                        + " AND qualification_epoch=? AND committed_seq=? AND coverage_state=?")) {
                        statement.setLong(1, next.sequence); bindDomain(statement, 2, entry.getKey());
                        statement.setBytes(4, anchor.version.epoch); statement.setLong(5, anchor.version.sequence);
                        statement.setBytes(6, ascii(anchor.version.coverage.name())); updateOne(statement);
                    }
                    anchor.version = next; anchor.dirty = true;
                }
            } catch (SQLException | RuntimeException | Error failure) { throw fail(); }
        }
        private Optional<Version> target(Target target, Anchor anchor) throws SQLException {
            var found = read(connection, TARGET, "qualification_epoch,last_qualification_change_seq,coverage_state",
                WHERE_TARGET, target.domain, target, "");
            if (found.isPresent() && (found.get().sequence > anchor.version.sequence
                || !Arrays.equals(found.get().epoch, anchor.version.epoch))) throw unavailable();
            return found;
        }
        private void writeTarget(Target target, Optional<Version> previous, Version next, boolean knownNew) throws SQLException {
            if (previous.isEmpty()) {
                try (var statement = connection.prepareStatement("INSERT INTO " + TARGET
                    + " (domain_kind,domain_id,target_kind,target_key,qualification_epoch,last_qualification_change_seq,coverage_state) VALUES (?,?,?,?,?,?,?)")) {
                    bindTarget(statement, 1, target); statement.setBytes(5, next.epoch); statement.setLong(6, next.sequence);
                    statement.setBytes(7, ascii(knownNew ? Coverage.KNOWN.name() : Coverage.UNKNOWN.name())); updateOne(statement);
                }
            } else {
                Version old = previous.get();
                try (var statement = connection.prepareStatement("UPDATE " + TARGET + " SET last_qualification_change_seq=?" + WHERE_TARGET
                    + " AND qualification_epoch=? AND last_qualification_change_seq=? AND coverage_state=?")) {
                    statement.setLong(1, next.sequence); bindTarget(statement, 2, target);
                    statement.setBytes(6, old.epoch); statement.setLong(7, old.sequence);
                    statement.setBytes(8, ascii(old.coverage.name())); updateOne(statement);
                }
            }
        }
        private Anchor checked(Domain domain, boolean write) {
            check(); Anchor anchor = guard.anchors.get(domain);
            if (!allowed.containsKey(domain) || anchor == null || write && allowed.get(domain) != Mode.WRITE) throw unavailable();
            return anchor;
        }
        private void check() {
            if (!active) throw unavailable();
            original.assertBound(connection); current.assertBound(connection); guard.check(connection);
        }
        private IllegalStateException fail() { active = false; guard.active = false; reject(original); return unavailable(); }
        @Override public void close() { active = false; current.close(); }
        @JsonValue public String safeValue() { return "身份资格事务窗口"; }
        @Override public String toString() { return safeValue(); }
    }

    private static final class Anchor {
        private final Mode mode;
        private Version version;
        private boolean dirty;
        private Anchor(Mode mode, Version version) { this.mode = mode; this.version = version; }
    }
    private static final class FreshTenantMarker implements TransactionSynchronization {
        private final Object source;
        private final Connection connection;
        private final com.fms.tenant.TenantService.ProvisioningContext context;
        private final Domain domain;
        private final byte[] epoch;
        private final Thread owner = Thread.currentThread();
        private boolean claimed, completed, suspended;
        private FreshTenantMarker(Object source, Connection connection,
                com.fms.tenant.TenantService.ProvisioningContext context, Domain domain, byte[] epoch) {
            this.source=source; this.connection=connection; this.context=context; this.domain=domain; this.epoch=epoch.clone();
        }
        @Override public void suspend() { suspended=true; }
        @Override public void beforeCommit(boolean readOnly) {
            if (readOnly || suspended || !claimed || !completed || owner!=Thread.currentThread()) throw unavailable();
            context.assertBound(connection);
        }
    }
    private record Version(byte[] epoch, long sequence, Coverage coverage) {
        private Version {
            if (epoch == null || epoch.length != 16 || Arrays.equals(epoch, new byte[16]) || sequence < 0) {
                throw new IllegalArgumentException(FAILURE);
            }
            epoch = epoch.clone();
        }
    }
    private static final class Guard implements TransactionSynchronization {
        private final Object source;
        private final Connection connection;
        private final Thread thread = Thread.currentThread();
        private final Map<Domain, Anchor> anchors = new LinkedHashMap<>();
        private volatile boolean active = true;
        private Guard(Object source, Connection connection) { this.source = source; this.connection = connection; }
        private void check(Connection expected) {
            if (!active || thread != Thread.currentThread() || connection != expected) throw unavailable();
        }
        @Override public void suspend() { active = false; }
        @Override public void beforeCompletion() { active = false; }
        @Override public void afterCompletion(int status) { active = false; }
    }
    private static Optional<Version> read(Connection connection, String table, String columns, String where,
                                          Domain domain, Target target, String lock) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("SELECT " + columns + " FROM " + table + where + " LIMIT 2" + lock)) {
            if (target == null) bindDomain(statement, 1, domain); else bindTarget(statement, 1, target);
            if (statement.getWarnings() != null) throw unavailable();
            try (ResultSet rows = statement.executeQuery()) {
                if (statement.getWarnings() != null || rows.getWarnings() != null) throw unavailable();
                var meta = rows.getMetaData();
                warnings(statement, rows);
                if (meta.getColumnCount() != 3) throw unavailable();
                warnings(statement, rows);
                int[] types = {Types.VARBINARY, Types.BIGINT, Types.VARBINARY};
                for (int index = 1; index <= types.length; index++) {
                    if (meta.getColumnType(index) != types[index - 1]) throw unavailable();
                    warnings(statement, rows);
                }
                boolean exists = rows.next(); warnings(statement, rows);
                if (!exists) return Optional.empty();
                byte[] epoch = bytes(rows.getObject(1)); warnings(statement, rows);
                if (epoch.length != 16 || Arrays.equals(epoch, new byte[16])) throw unavailable();
                Object raw = rows.getObject(2); warnings(statement, rows);
                long sequence = raw instanceof Long value ? value
                    : raw instanceof BigInteger value ? value.longValueExact() : -1;
                if (sequence < 0) throw unavailable();
                byte[] state = bytes(rows.getObject(3)); warnings(statement, rows); Coverage coverage;
                if (Arrays.equals(state, ascii("KNOWN"))) coverage = Coverage.KNOWN;
                else if (Arrays.equals(state, ascii("UNKNOWN"))) coverage = Coverage.UNKNOWN;
                else throw unavailable();
                warnings(statement, rows);
                if (rows.next()) throw unavailable();
                warnings(statement, rows);
                return Optional.of(new Version(epoch.clone(), sequence, coverage));
            }
        }
    }
    private static void warnings(PreparedStatement statement, ResultSet rows) throws SQLException {
        if (statement.getWarnings() != null || rows.getWarnings() != null) throw unavailable();
    }
    private static void updateOne(PreparedStatement statement) throws SQLException {
        if (statement.getWarnings() != null || statement.executeUpdate() != 1 || statement.getWarnings() != null) throw unavailable();
    }
    private static void bindDomain(PreparedStatement statement, int start, Domain domain) throws SQLException {
        statement.setBytes(start, domain.kind()); statement.setLong(start + 1, domain.id);
    }
    private static void bindTarget(PreparedStatement statement, int start, Target target) throws SQLException {
        bindDomain(statement, start, target.domain); statement.setBytes(start + 2, ascii(target.kind.name())); statement.setBytes(start + 3, target.key.clone());
    }
    private static byte[] bytes(Object value) { if (value instanceof byte[] bytes) return bytes; throw unavailable(); }
    private static byte[] ascii(String value) { return value.getBytes(StandardCharsets.US_ASCII); }
    private static byte[] idBytes(long value) {
        if (value <= 0) throw new IllegalArgumentException(FAILURE);
        return ByteBuffer.allocate(Long.BYTES).putLong(value).array();
    }
    private static void reject(PrimaryTransactionContexts.CurrentTransaction original) {
        if (original != null) { try { original.rejectBinding(); } catch (RuntimeException ignored) { /* 失效证明不能拒绝其他事务。 */ } }
    }
    private static IllegalStateException unavailable() { return new com.fms.tenant.TenantLifecycleFenceException(FAILURE); }
}
