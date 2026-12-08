package com.fms.tenant;

import com.fasterxml.jackson.annotation.JsonAutoDetect;
import com.fasterxml.jackson.annotation.JsonIgnoreType;
import com.fms.auth.PrimaryTransactionContexts;
import java.sql.Connection;
import java.util.Objects;

/** 模块可用性证明；只核原配置事实，不授予动作、目标业务或写入权限。 */
@JsonIgnoreType
@JsonAutoDetect(fieldVisibility = JsonAutoDetect.Visibility.NONE, getterVisibility = JsonAutoDetect.Visibility.NONE,
    isGetterVisibility = JsonAutoDetect.Visibility.NONE, creatorVisibility = JsonAutoDetect.Visibility.NONE)
public final class TenantModuleAvailability {
    private final TenantQuerySourceReader reader;
    private final TenantQueryTarget target;
    private final CrossRead crossRead;
    private final ManageRead manageRead;
    private final PrimaryTransactionContexts.CurrentTransaction transaction;
    private final TenantQueryModels.ModuleCode module;
    private final long tenantId;
    private final String tenantCode;
    private final Snapshot snapshot;
    private volatile boolean invalid;

    private TenantModuleAvailability(TenantQuerySourceReader reader, TenantQueryTarget target,
            TenantQueryModels.ModuleCode module, PrimaryTransactionContexts.CurrentTransaction transaction, Snapshot snapshot) {
        this.reader = reader; this.target = target; this.crossRead = null; this.manageRead = null; this.module = module;
        this.tenantId = target.getTenantId(); this.tenantCode = target.getTenantCode();
        this.transaction = transaction; this.snapshot = snapshot;
    }

    static TenantModuleAvailability read(TenantQuerySourceReader reader, TenantQueryTarget target,
            TenantQueryModels.ModuleCode module, PrimaryTransactionContexts.CurrentTransaction transaction) {
        Objects.requireNonNull(reader); TenantQueryTarget.require(target);
        Objects.requireNonNull(module); Objects.requireNonNull(transaction);
        var snapshot = target.readModuleSnapshot(reader, module, transaction);
        return new TenantModuleAvailability(reader, target, module, transaction, snapshot);
    }

    /** 仅消费15原读取中已核关系、双边和成员的前置证明；不是跨企业务授权。 */
    public static TenantModuleAvailability readForCrossAudit(
            com.fms.audit.CrossTenantBusinessReadAuditService.Proof proof,
            com.fms.crossauth.CrossTenantCurrentGrantReader.VersionedGrant grant,
            PrimaryTransactionContexts.CurrentTransaction transaction, org.mybatis.spring.SqlSessionTemplate sessions) {
        return readForCrossAction(proof, grant, com.fms.auth.CrossTenantActionCode.AUDIT_VIEW, transaction, sessions);
    }

    public static TenantModuleAvailability readForCrossVoucherReview(
            com.fms.audit.CrossTenantBusinessReadAuditService.Proof proof,
            com.fms.crossauth.CrossTenantCurrentGrantReader.VersionedGrant grant,
            PrimaryTransactionContexts.CurrentTransaction transaction, org.mybatis.spring.SqlSessionTemplate sessions) {
        return readForCrossAction(proof, grant, com.fms.auth.CrossTenantActionCode.VOUCHER_REVIEW, transaction, sessions);
    }

    private static TenantModuleAvailability readForCrossAction(
            com.fms.audit.CrossTenantBusinessReadAuditService.Proof proof,
            com.fms.crossauth.CrossTenantCurrentGrantReader.VersionedGrant grant,
            com.fms.auth.CrossTenantActionCode action,
            PrimaryTransactionContexts.CurrentTransaction transaction, org.mybatis.spring.SqlSessionTemplate sessions) {
        Objects.requireNonNull(proof); Objects.requireNonNull(grant);
        Objects.requireNonNull(transaction); Objects.requireNonNull(sessions);
        proof.requireModuleSource(grant, transaction, sessions);
        if (!proof.permitsModuleAction(action)
            || !grant.allowsPackageAction(action, java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai")))) {
            throw new IllegalStateException("跨企业目标包当前不可用");
        }
        CrossRead source = new CrossRead(proof, grant, action, transaction, sessions);
        Snapshot snapshot = source.read();
        return new TenantModuleAvailability(source, transaction, snapshot);
    }

    private TenantModuleAvailability(CrossRead source, PrimaryTransactionContexts.CurrentTransaction transaction,
            Snapshot snapshot) {
        this.reader = null;
        this.target = null;
        this.crossRead = source;
        this.manageRead = null;
        this.module = source.action.moduleCode();
        this.tenantId = source.tenantId;
        this.tenantCode = source.tenantCode;
        this.transaction = transaction;
        this.snapshot = snapshot;
    }
    /** 13管理写锁后的A本企范围，仅查询所选固定包实际动作的当前模块。 */
    public static TenantModuleAvailability readForCrossManagement(
            com.fms.crossauth.CrossTenantAuthorizationService.ManagementSource proof,
            com.fms.auth.CrossTenantActionCode action,
            PrimaryTransactionContexts.CurrentTransaction transaction, org.mybatis.spring.SqlSessionTemplate sessions) {
        if (proof == null || action == null || transaction == null || sessions == null
            || !proof.permits(action, transaction, sessions)) {
            throw new IllegalStateException("跨企业管理模块来源不可核");
        }
        ManageRead source = new ManageRead(action, transaction, sessions, proof.tenantId(transaction, sessions),
            proof.tenantCode(transaction, sessions), () -> proof.permits(action, transaction, sessions));
        return new TenantModuleAvailability(source, transaction, source.read());
    }

    /** 13切换只消费真实关系与B成员分配，不借B普通业务角色。 */
    public static TenantModuleAvailability readForCrossSwitch(
            com.fms.crossauth.CrossTenantAuthorizationService.SwitchSource proof,
            com.fms.auth.CrossTenantActionCode action,
            PrimaryTransactionContexts.CurrentTransaction transaction, org.mybatis.spring.SqlSessionTemplate sessions) {
        if (proof == null || action == null || transaction == null || sessions == null
            || !proof.permits(action, transaction, sessions)) {
            throw new IllegalStateException("跨企业切换模块来源不可核");
        }
        ManageRead source = new ManageRead(action, transaction, sessions, proof.tenantId(transaction, sessions),
            proof.tenantCode(transaction, sessions), () -> proof.permits(action, transaction, sessions));
        return new TenantModuleAvailability(source, transaction, source.read());
    }

    /** 已进入跨企会话的B成员只可定位经原事务核对的A模块。 */
    public static TenantModuleAvailability readForAuthenticatedAction(
            com.fms.audit.CrossTenantBusinessReadAuditService.AuthenticatedModuleSource proof,
            PrimaryTransactionContexts.CurrentTransaction transaction, org.mybatis.spring.SqlSessionTemplate sessions) {
        var action = proof.action();
        var source = new ManageRead(action, transaction, sessions, proof.tenantId(), proof.tenantCode(),
            () -> proof.permits(action, transaction, sessions));
        return new TenantModuleAvailability(source, transaction, source.read());
    }
    private TenantModuleAvailability(ManageRead source, PrimaryTransactionContexts.CurrentTransaction transaction,
            Snapshot snapshot) {
        this.reader = null; this.target = null; this.crossRead = null; this.manageRead = source;
        this.tenantId = source.tenantId; this.tenantCode = source.tenantCode;
        this.module = source.action.moduleCode(); this.transaction = transaction; this.snapshot = snapshot;
    }
    private void requireCurrent() {
        if (invalid) throw new IllegalStateException("模块可用性证明已失效");
        try {
            var current = manageRead != null ? manageRead.read() : crossRead == null ? target.readModuleSnapshot(reader, module, transaction) : crossRead.read();
            requireSameSnapshot(current);
        } catch (RuntimeException | Error failure) { invalid = true; throw failure; }
    }

    private void requireSameSnapshot(Snapshot current) {
        if (snapshot.equals(current)) return;
        if (crossRead == null && manageRead == null) target.rejectModuleSnapshot();
        throw new IllegalStateException("目标模块事实已变化");
    }

    public boolean enabledFor(String expectedTenantCode, TenantQueryModels.ModuleCode expectedModule,
            PrimaryTransactionContexts.CurrentTransaction consumer, Connection connection) {
        return enabledFor(tenantId, expectedTenantCode, expectedModule, consumer, connection);
    }

    /** 业务入口按已核稳定企业身份、模块及同一原事务连接消费配置证明。 */
    public boolean enabledFor(long expectedTenantId, String expectedTenantCode, TenantQueryModels.ModuleCode expectedModule,
            PrimaryTransactionContexts.CurrentTransaction consumer, Connection connection) {
        try {
            if (expectedTenantId <= 0 || tenantId != expectedTenantId || !Objects.equals(tenantCode, expectedTenantCode)
                || module != expectedModule) {
                if (crossRead == null && manageRead == null) target.rejectModuleUse();
                throw new IllegalStateException("目标企业或模块与原证明不一致");
            }
            if (manageRead != null) manageRead.assertConsumer(consumer, connection);
            else if (crossRead == null) target.assertModuleConsumer(consumer, connection);
            else crossRead.assertConsumer(consumer, connection);
            requireCurrent();
            return snapshot.enabled();
        } catch (RuntimeException | Error failure) { invalid = true; throw failure; }
    }

    /** 仅已获跨企复核写能力可读取A当前职责分离参数；缺失/非法不补默认。 */
    public boolean allowSameAuditorForCrossVoucher(
            com.fms.audit.CrossTenantBusinessReadAuditService.Proof proof) {
        if (invalid) throw new IllegalStateException("模块可用性证明已失效");
        try {
            if (crossRead == null || crossRead.proof != proof
                || crossRead.action != com.fms.auth.CrossTenantActionCode.VOUCHER_REVIEW) {
                throw new IllegalStateException("跨企业凭证职责来源不一致");
            }
            proof.requireVoucherReviewWriteSource();
            var configuration = crossRead.readConfiguration();
            requireSameSnapshot(crossRead.moduleSnapshot(configuration));
            if (!snapshot.enabled()) throw new IllegalStateException("跨企业凭证复核模块未启用");
            var parameter = configuration.systemParameters().allowSameAuditor();
            if (parameter.state() != TenantQueryModels.SourceState.KNOWN) {
                throw new IllegalStateException("跨企业凭证职责分离参数不可核");
            }
            Integer value = parameter.value();
            if (!Integer.valueOf(0).equals(value) && !Integer.valueOf(1).equals(value)) {
                throw new IllegalStateException("跨企业凭证职责分离参数无效");
            }
            return value == 1;
        } catch (RuntimeException | Error failure) {
            invalid = true;
            throw failure;
        }
    }
    public String tenantCode() { requireCurrent(); return tenantCode; }
    public TenantQueryModels.ModuleCode moduleCode() { requireCurrent(); return module; }
    public boolean enabled() { requireCurrent(); return snapshot.enabled(); }
    public String configRevision() { requireCurrent(); return snapshot.configRevision(); }
    @Override public String toString() { return "TenantModuleAvailability[原事务只读证明]"; }

    /** 固定目标配置读能力；表名只从原13已核授权方导出。 */
    @JsonIgnoreType
    public static final class CrossRead {
        private final com.fms.audit.CrossTenantBusinessReadAuditService.Proof proof;
        private final com.fms.crossauth.CrossTenantCurrentGrantReader.VersionedGrant grant;
        private final com.fms.auth.CrossTenantActionCode action;
        private final PrimaryTransactionContexts.CurrentTransaction transaction;
        private final org.mybatis.spring.SqlSessionTemplate sessions;
        private final Thread owner = Thread.currentThread();
        private final long tenantId;
        private final String tenantCode;

        private CrossRead(com.fms.audit.CrossTenantBusinessReadAuditService.Proof proof,
                com.fms.crossauth.CrossTenantCurrentGrantReader.VersionedGrant grant,
                com.fms.auth.CrossTenantActionCode action, PrimaryTransactionContexts.CurrentTransaction transaction,
                org.mybatis.spring.SqlSessionTemplate sessions) {
            this.proof = proof; this.grant = grant; this.action = action; this.transaction = transaction; this.sessions = sessions;
            this.tenantId = grant.sourceTenantId();
            this.tenantCode = grant.sourceTenantCode();
            if (!tenantCode.equals(proof.getAuditTenantCode())) {
                throw new IllegalStateException("跨企业模块目标与原授权不一致");
            }
        }

        private void requireBound() {
            if (Thread.currentThread() != owner) throw new IllegalStateException("跨企业模块来源线程已变化");
            proof.requireModuleSource(grant, transaction, sessions);
            transaction.assertBound(sessions.getConnection());
        }

        private void assertConsumer(PrimaryTransactionContexts.CurrentTransaction consumer, Connection connection) {
            requireBound();
            if (consumer != transaction) throw new IllegalStateException("跨企业模块来源事务已变化");
            consumer.assertBound(connection);
        }

        private Snapshot read() {
            return moduleSnapshot(readConfiguration());
        }

        private TenantQueryModels.ConfigurationValues readConfiguration() {
            requireBound();
            if (!proof.permitsModuleAction(action)
                || !grant.allowsPackageAction(action, java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai")))) {
                throw new IllegalStateException("跨企业目标包当前不可用");
            }
            var rows = sessions.getMapper(TenantCrossModuleAvailabilityMapper.class).read(this);
            var facts = new TenantQuerySourceReader().decodeConfigurationRows(rows);
            requireBound();
            grant.revalidate();
            if (facts.state() != TenantQueryModels.SourceState.KNOWN) {
                throw new IllegalStateException("跨企业目标配置不可核");
            }
            return facts.value();
        }

        private Snapshot moduleSnapshot(TenantQueryModels.ConfigurationValues configuration) {
            if (configuration.modules().state() != TenantQueryModels.SourceState.KNOWN
                || configuration.configRevision().state() != TenantQueryModels.SourceState.KNOWN) {
                throw new IllegalStateException("跨企业目标模块状态或修订不可核");
            }
            Boolean enabled = configuration.modules().value().modules().get(action.moduleCode());
            if (enabled == null) throw new IllegalStateException("跨企业目标模块不可核");
            return new Snapshot(enabled, configuration.configRevision().value());
        }
        public String getConfigTable() {
            requireBound();
            return tenantCode.toLowerCase(java.util.Locale.ROOT) + "_tenant_config";
        }

        public static CrossRead require(CrossRead source) {
            if (source == null) throw new IllegalStateException("跨企业模块来源缺失");
            source.requireBound();
            return source;
        }
    }
    /** 只读已核授权方的固定配置；来源由各入口在原主事务内提供。 */
    @JsonIgnoreType
    public static final class ManageRead {
        private final java.util.function.BooleanSupplier sourcePermits;
        private final com.fms.auth.CrossTenantActionCode action;
        private final PrimaryTransactionContexts.CurrentTransaction transaction;
        private final org.mybatis.spring.SqlSessionTemplate sessions;
        private final long tenantId;
        private final String tenantCode;
        private final Thread owner = Thread.currentThread();
        private ManageRead(com.fms.auth.CrossTenantActionCode action, PrimaryTransactionContexts.CurrentTransaction transaction,
                org.mybatis.spring.SqlSessionTemplate sessions, long tenantId, String tenantCode,
                java.util.function.BooleanSupplier sourcePermits) {
            this.action = action;
            this.transaction = transaction;
            this.sessions = sessions;
            this.tenantId = tenantId;
            this.tenantCode = tenantCode;
            this.sourcePermits = sourcePermits;
            TenantCodeValidator.requireValid(tenantCode);
        }
        private void requireBound() {
            if (owner != Thread.currentThread() || !sourcePermits.getAsBoolean()) {
                throw new IllegalStateException("跨企业管理模块来源已失效");
            }
            transaction.assertBound(sessions.getConnection());
        }
        private void assertConsumer(PrimaryTransactionContexts.CurrentTransaction consumer, Connection connection) {
            requireBound();
            if (consumer != transaction) throw new IllegalStateException("跨企业管理模块事务不一致");
            consumer.assertBound(connection);
        }
        private Snapshot read() {
            requireBound();
            var rows = sessions.getMapper(TenantCrossModuleAvailabilityMapper.class).readManagement(this);
            var facts = new TenantQuerySourceReader().decodeConfigurationRows(rows);
            requireBound();
            if (facts.state() != TenantQueryModels.SourceState.KNOWN
                || facts.value().modules().state() != TenantQueryModels.SourceState.KNOWN
                || facts.value().configRevision().state() != TenantQueryModels.SourceState.KNOWN) {
                throw new IllegalStateException("跨企业管理模块状态不可核");
            }
            Boolean enabled = facts.value().modules().value().modules().get(action.moduleCode());
            if (enabled == null) throw new IllegalStateException("跨企业管理模块状态不可核");
            return new Snapshot(enabled, facts.value().configRevision().value());
        }
        public String getConfigTable() { requireBound(); return tenantCode.toLowerCase(java.util.Locale.ROOT) + "_tenant_config"; }
        public static ManageRead require(ManageRead source) {
            if (source == null) throw new IllegalStateException("跨企业管理模块来源缺失");
            source.requireBound(); return source;
        }
    }    /** 内部普通数据；只由原绑定Mapper读取后组成，工厂不接受外部快照。 */
    record Snapshot(boolean enabled, String configRevision) {}
}
