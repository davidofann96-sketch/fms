package com.fms.wecom;

import com.fms.auth.IdentityQualificationState.Baseline;
import com.fms.auth.IdentityQualificationState.Domain;
import com.fms.auth.IdentityQualificationState.Mode;
import com.fms.auth.IdentityQualificationState.Target;
import com.fms.auth.PrimaryTransactionContexts;
import com.fms.notice.NoticeInternalPersistenceService.PasswordEmployeeProof;
import com.fms.notice.PasswordExpirationReminderScheduler.TaskInvocation;
import com.fms.tenant.TenantTableRouteService.NoticeInternalWriteScope;
import com.fms.tenant.TenantTableRouteService.NoticePublishSource;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import javax.sql.DataSource;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.jdbc.datasource.ConnectionHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 仅为固定密码提醒消费03已登记应用及身份资格窗口，不返回外部身份或秘密。 */
@Service
public class WecomNoticeBindingService {
    private final JdbcWecomCurrentApplications applications;
    private final PrimaryTransactionContexts transactions;
    private final DataSource source;
    private final SqlSessionTemplate sessions;
    private final org.springframework.transaction.support.TransactionTemplate preferenceTransaction;

    public WecomNoticeBindingService(JdbcWecomCurrentApplications applications,
            PrimaryTransactionContexts transactions, DataSource source, SqlSessionTemplate sessions) {
        this(applications,transactions,source,sessions,null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public WecomNoticeBindingService(JdbcWecomCurrentApplications applications,
            PrimaryTransactionContexts transactions, DataSource source, SqlSessionTemplate sessions,
            org.springframework.transaction.PlatformTransactionManager manager) {
        this.applications = applications;
        this.transactions = transactions;
        this.source = source;
        this.sessions = sessions;
        this.preferenceTransaction=manager==null?null:new org.springframework.transaction.support.TransactionTemplate(manager);
        if(this.preferenceTransaction!=null)
            this.preferenceTransaction.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public enum OwnChannelAvailability { AVAILABLE, UNBOUND, MODULE_DISABLED, APP_DISABLED, UNAVAILABLE, UNKNOWN }

    /** 13双方生命周期锁定后，先于成员/身份行预锁通知比较锚。 */
    public void prepareCrossAuthorizationQualification(PrimaryTransactionContexts.CurrentTransaction original,
            SqlSessionTemplate expected, long sourceTenantId, long targetTenantId) {
        if (original == null || expected != sessions || sourceTenantId <= 0 || targetTenantId <= 0
            || sourceTenantId == targetTenantId) throw unavailable();
        Connection connection = requireConnection(source, sessions);
        original.assertBound(connection);
        if (!Long.valueOf(2).equals(sessions.getMapper(WecomNoticeBindingMapper.class).countNoticeKnownAnchors(targetTenantId))) return;
        try (var locked = new com.fms.auth.IdentityQualificationState(transactions).lock(connection, original,
                java.util.List.of(new com.fms.auth.IdentityQualificationState.LockRequest(Domain.publicIdentity(), Mode.READ),
                    new com.fms.auth.IdentityQualificationState.LockRequest(Domain.tenant(sourceTenantId), Mode.READ),
                    new com.fms.auth.IdentityQualificationState.LockRequest(Domain.tenant(targetTenantId), Mode.READ)))) {
            original.assertBound(connection);
        }
    }

    /** 已持有03或13原生命周期锁，不从通知路径重新取得编码或围栏锁。 */
    public FixedEventSnapshot openFixedEvent(NoticeInternalWriteScope scope) {
        var transaction = transactions.requireCurrent();
        WecomLoginAttempts.QualifiedApplication qualified = null;
        boolean transferred = false;
        try {
            Connection connection = requireConnection(source, sessions);
            scope.requireFixedEventConnection(connection);
            if (!Long.valueOf(2).equals(sessions.getMapper(WecomNoticeBindingMapper.class).countNoticeKnownAnchors(scope.getTenantId()))) return null;
            qualified = applications.resolveNoticeInLockedTenant(connection, transaction, scope);
            if (qualified == null) return null;
            var snapshot = new FixedEventSnapshot(scope, connection, transaction, qualified);
            transferred = true;
            return snapshot;
        } catch (WecomConfigurationFailure unavailable) {
            return null;
        } finally {
            if (!transferred) {
                if (qualified != null) qualified.close();
                transaction.close();
            }
        }
    }

    @com.fasterxml.jackson.annotation.JsonIgnoreType
    public static final class FixedEventSnapshot implements AutoCloseable {
        private final NoticeInternalWriteScope scope;
        private final Connection connection;
        private final PrimaryTransactionContexts.CurrentTransaction transaction;
        private final WecomLoginAttempts.QualifiedApplication qualified;
        private final Baseline publicBaseline, tenantBaseline;
        private boolean active = true;

        private FixedEventSnapshot(NoticeInternalWriteScope scope, Connection connection,
                PrimaryTransactionContexts.CurrentTransaction transaction, WecomLoginAttempts.QualifiedApplication qualified) {
            this.scope = scope; this.connection = connection; this.transaction = transaction; this.qualified = qualified;
            this.publicBaseline = qualified.qualifications().capture(Domain.publicIdentity());
            this.tenantBaseline = qualified.qualifications().capture(Domain.tenant(scope.getTenantId()));
        }
        public static FixedEventSnapshot requireForSql(FixedEventSnapshot snapshot, NoticeInternalWriteScope scope) {
            if (snapshot == null || snapshot.scope != scope) throw unavailable();
            snapshot.requireCurrent();
            return snapshot;
        }
        private void requireCurrent() {
            if (!active) throw unavailable();
            transaction.assertBound(connection);
            scope.requireFixedEventConnection(connection);
        }
        public long getTenantId() { requireCurrent(); return scope.getTenantId(); }
        public byte[] getTenantEpoch() { requireCurrent(); return tenantBaseline.epoch(); }
        public long getTenantSequence() { requireCurrent(); return tenantBaseline.sequence(); }
        public Binding qualify(NoticeInternalWriteScope expected, long userId, String eventKey,
                com.fms.notice.NoticeRecipientMapper.EmployeeBinding employee) {
            requireForSql(this, expected);
            if (employee == null || !Long.valueOf(userId).equals(employee.userId()) || employee.employeeId() == null
                || employee.employeeId() <= 0 || !Integer.valueOf(1).equals(employee.status())
                || !Integer.valueOf(1).equals(employee.wxQualificationUnchanged())) return null;
            Domain domain = Domain.tenant(getTenantId());
            var window = qualified.qualifications();
            if (!window.unchanged(Target.tenantCommon(domain), tenantBaseline)
                || !window.unchanged(Target.member(domain, userId), tenantBaseline)
                || !window.unchanged(Target.employee(domain, employee.employeeId()), tenantBaseline)
                || !window.unchanged(Target.publicUser(userId), publicBaseline)) return null;
            var application = qualified.binding();
            var epoch = application.sourceIdentityEpoch();
            if (epoch == null) return null;
            byte[] revision = ByteBuffer.allocate(49).put((byte)1).put(publicBaseline.epoch()).putLong(publicBaseline.sequence())
                .put(tenantBaseline.epoch()).putLong(tenantBaseline.sequence()).array();
            return new Binding(this::requireCurrent, scope, userId, eventKey,
                application.applicationReference().getBytes(StandardCharsets.UTF_8), application.configRevision(),
                ByteBuffer.allocate(16).putLong(epoch.getMostSignificantBits()).putLong(epoch.getLeastSignificantBits()).array(),
                ByteBuffer.allocate(Long.BYTES).putLong(employee.employeeId()).array(), revision);
        }
        @Override public void close() { active = false; try { qualified.close(); } finally { transaction.close(); } }
        @Override public String toString() { return "通知当前企微绑定窗口"; }
    }

    /** 只返回当前登录人的渠道前置状态；不返回配置、企微标识或任何投递能力。 */
    public OwnChannelAvailability currentOwnChannelAvailability() {
        var context=org.springframework.security.core.context.SecurityContextHolder.getContext();
        var authentication=context.getAuthentication();
        if(authentication==null || !authentication.isAuthenticated()
                || !(authentication.getPrincipal() instanceof com.fms.security.JwtUserPrincipal principal))throw unavailable();
        if(principal.isCrossTenant())return OwnChannelAvailability.UNKNOWN;
        if("system".equals(principal.tenantCode()))return OwnChannelAvailability.UNAVAILABLE;
        if(preferenceTransaction==null)return OwnChannelAvailability.UNKNOWN;
        if(principal.userId()<=0 || !java.util.Objects.equals(principal.tenantCode(),principal.homeTenantCode()))throw unavailable();
        if(TransactionSynchronizationManager.isActualTransactionActive()
                || TransactionSynchronizationManager.isSynchronizationActive()
                || TransactionSynchronizationManager.hasResource(source))throw unavailable();
        try {
            return transactions.execute(preferenceTransaction,status -> {
                var entry=applications.ownPreferenceEntry(principal);
                if(entry==null)return OwnChannelAvailability.UNKNOWN;
                try(var original=transactions.requireCurrent()) {
                    Connection connection=requireConnection(source,sessions);original.assertBound(connection);
                    try(var resolution=applications.resolveNoticeChannel(connection,original,entry)) {
                        var qualified=resolution.qualified();
                        if(qualified==null) {
                            if(resolution.availability()==OwnChannelAvailability.UNKNOWN)return OwnChannelAvailability.UNKNOWN;
                            try(var window=new com.fms.auth.IdentityQualificationState(transactions).lock(connection,original,
                                    java.util.List.of(new com.fms.auth.IdentityQualificationState.LockRequest(Domain.publicIdentity(),Mode.READ),
                                        new com.fms.auth.IdentityQualificationState.LockRequest(Domain.tenant(entry.tenantId()),Mode.READ)))) {
                                return inspectOwnAvailability(context,authentication,principal,entry,original,connection,window,resolution.availability());
                            }
                        }
                        if(qualified.binding().tenantId()!=entry.tenantId() || qualified.binding().sourceIdentityEpoch()==null)
                            return OwnChannelAvailability.UNKNOWN;
                        return inspectOwnAvailability(context,authentication,principal,entry,original,connection,qualified.qualifications(),null);
                    }
                }
            });
        } catch(RuntimeException unproven) {return OwnChannelAvailability.UNKNOWN;}
    }

    private OwnChannelAvailability inspectOwnAvailability(org.springframework.security.core.context.SecurityContext context,
            org.springframework.security.core.Authentication authentication,com.fms.security.JwtUserPrincipal principal,
            JdbcWecomCurrentApplications.RegisteredEntry entry,PrimaryTransactionContexts.CurrentTransaction original,
            Connection connection,com.fms.auth.IdentityQualificationState.Window window,OwnChannelAvailability disabled) {
        Domain tenant=Domain.tenant(entry.tenantId());
        Baseline pub=window.capture(Domain.publicIdentity()), company=window.capture(tenant);
        var query=new OwnPreferenceQuery(this,context,authentication,principal,entry,original,connection,
            applications.ownPreferenceTables(entry),company);
        var rows=query.execute();
        if(rows==null || rows.size()!=1)return OwnChannelAvailability.UNKNOWN;
        var row=rows.getFirst();
        if(row==null || !Long.valueOf(principal.userId()).equals(row.userId())
                || !Integer.valueOf(1).equals(row.enabled()) || !Integer.valueOf(0).equals(row.deleted())
                || !Integer.valueOf(1).equals(row.memberEnabled()) || !Integer.valueOf(0).equals(row.memberDeleted())
                || !window.unchanged(Target.publicUser(principal.userId()),pub)
                || !window.unchanged(Target.tenantCommon(tenant),company)
                || !window.unchanged(Target.member(tenant,principal.userId()),company))return OwnChannelAvailability.UNKNOWN;
        if(disabled!=null){query.requireCurrent();return disabled;}
        if(row.employeeId()==null)return OwnChannelAvailability.UNBOUND;
        if(row.employeeId()<=0 || !(Integer.valueOf(0).equals(row.employeeEnabled())
                || Integer.valueOf(1).equals(row.employeeEnabled()))
                || !(Integer.valueOf(0).equals(row.wxPresent()) || Integer.valueOf(1).equals(row.wxPresent()))
                || !(Integer.valueOf(0).equals(row.wxKnown()) || Integer.valueOf(1).equals(row.wxKnown())))
            return OwnChannelAvailability.UNKNOWN;
        if(row.employeeEnabled()==0 || row.wxPresent()==0)return OwnChannelAvailability.UNBOUND;
        if(row.wxKnown()!=1 || !window.unchanged(Target.employee(tenant,row.employeeId()),company))
            return OwnChannelAvailability.UNKNOWN;
        query.requireCurrent();return OwnChannelAvailability.AVAILABLE;
    }

    /** SQL参数来自本次认证身份与已登记企业；不能用来查询其他人的绑定。 */
    @com.fasterxml.jackson.annotation.JsonIgnoreType
    public static final class OwnPreferenceQuery {
        private final WecomNoticeBindingService owner;private final org.springframework.security.core.context.SecurityContext context;
        private final org.springframework.security.core.Authentication authentication;
        private final com.fms.security.JwtUserPrincipal principal;private final JdbcWecomCurrentApplications.RegisteredEntry entry;
        private final PrimaryTransactionContexts.CurrentTransaction original;private final Connection connection;
        private final JdbcWecomCurrentApplications.OwnPreferenceTables tables;private final Baseline tenantBaseline;
        private final Thread thread=Thread.currentThread();private boolean beforeSql,claimed,active=true;
        private OwnPreferenceQuery(WecomNoticeBindingService owner,org.springframework.security.core.context.SecurityContext context,
                org.springframework.security.core.Authentication authentication,com.fms.security.JwtUserPrincipal principal,
                JdbcWecomCurrentApplications.RegisteredEntry entry,PrimaryTransactionContexts.CurrentTransaction original,
                Connection connection,JdbcWecomCurrentApplications.OwnPreferenceTables tables,Baseline tenantBaseline) {
            this.owner=owner;this.context=context;this.authentication=authentication;this.principal=principal;this.entry=entry;
            this.original=original;this.connection=connection;this.tables=tables;this.tenantBaseline=tenantBaseline;requireCurrent();
        }
        private java.util.List<WecomNoticeBindingMapper.OwnPreferenceFacts> execute() {
            requireCurrent();beforeSql=true;Throwable failure=null;
            try{return owner.sessions.getMapper(WecomNoticeBindingMapper.class).ownPreferenceFacts(this);}
            catch(RuntimeException | Error thrown){failure=thrown;throw thrown;}
            finally {
                try {if(!claimed)throw unavailable();requireCurrent();}
                catch(RuntimeException | Error cleanup){if(failure==null)throw cleanup;if(failure!=cleanup)failure.addSuppressed(cleanup);}
                finally {beforeSql=false;claimed=false;}
            }
        }
        public static OwnPreferenceQuery requireForSql(OwnPreferenceQuery query) {
            if(query==null)throw unavailable();query.requireCurrent();
            if(!query.beforeSql || query.claimed)throw unavailable();query.claimed=true;return query;
        }
        private void requireCurrent() {
            if(!active || thread!=Thread.currentThread() || org.springframework.security.core.context.SecurityContextHolder.getContext()!=context
                    || context.getAuthentication()!=authentication || !authentication.isAuthenticated() || authentication.getPrincipal()!=principal
                    || principal.isCrossTenant() || !entry.tenantCode().equals(principal.tenantCode())
                    || !entry.tenantCode().equals(principal.homeTenantCode()) || principal.userId()<=0
                    || owner.applications.ownPreferenceEntry(principal)!=entry
                    || requireConnection(owner.source,owner.sessions)!=connection)throw unavailable();
            original.assertBound(connection);owner.applications.requireOwnPreferenceCatalog(tables);
        }
        public String getUserTable(){requireCurrent();return tables.user();}
        public String getEmployeeTable(){requireCurrent();return tables.employee();}
        public long getUserId(){requireCurrent();return principal.userId();}
        public long getTenantId(){requireCurrent();return entry.tenantId();}
        public byte[] getTenantEpoch(){requireCurrent();return tenantBaseline.epoch();}
        public long getTenantSequence(){requireCurrent();return tenantBaseline.sequence();}
        @Override public String toString(){return "本人企微渠道前置查询";}
    }

    /** 在企业生命周期锁之前只锁可信登记的code锚；无唯一登记时不推定渠道资格。 */
    public Prepared prepare(TaskInvocation invocation) {
        if (invocation == null) throw unavailable();
        invocation.requireCurrentInvocation();
        var entry = applications.noticeEntry(invocation);
        if (entry == null) return null;
        PrimaryTransactionContexts.CurrentTransaction transaction = transactions.requireCurrent();
        try {
            Connection connection = requireConnection(source, sessions);
            transaction.assertBound(connection);
            applications.prelockNotice(connection, transaction, invocation, entry);
            return new Prepared(this, invocation, entry, transaction, connection);
        } catch (RuntimeException | Error failure) {
            transaction.close();
            throw failure;
        }
    }

    /** 先锁原可信登记编码，再进入同企业生命周期锁；仅固定投递worker可提供来源。 */
    public DeliveryPrepared prepareDelivery(com.fms.notice.NoticeDeliveryScheduler.TenantInvocation invocation) {
        if(invocation==null)throw unavailable();invocation.requireCurrentInvocation();
        var entry=applications.deliveryEntry(invocation);if(entry==null)return null;
        var transaction=transactions.requireCurrent();
        try {
            Connection connection=requireConnection(source,sessions);transaction.assertBound(connection);
            applications.prelockDelivery(connection,transaction,invocation,entry);
            return new DeliveryPrepared(this,invocation,entry,transaction,connection);
        } catch(RuntimeException | Error failure){transaction.close();throw failure;}
    }

    /** 跨企仅预锁已认证 A 候选的登记编码；真实退回凭证结果稍后再绑定。 */
    public CrossVoucherPrepared prepareCrossVoucher(com.fms.audit.CrossTenantBusinessReadAuditService.CrossVoucherNoticePreparation candidate) {
        if(candidate==null)throw unavailable();
        var transaction=transactions.requireCurrent();
        try {
            Connection connection=requireConnection(source,sessions);candidate.requireBound(connection,transaction);
            var entry=applications.crossVoucherNoticeEntry(candidate);
            if(entry==null){transaction.close();return null;}
            applications.prelockCrossVoucherNotice(connection,transaction,candidate,entry);
            return new CrossVoucherPrepared(this,candidate,entry,transaction,connection);
        } catch(RuntimeException | Error failure){transaction.close();throw failure;}
    }

    @com.fasterxml.jackson.annotation.JsonIgnoreType
    public static final class CrossVoucherPrepared implements AutoCloseable {
        private final WecomNoticeBindingService owner;
        private final com.fms.audit.CrossTenantBusinessReadAuditService.CrossVoucherNoticePreparation candidate;
        private final JdbcWecomCurrentApplications.RegisteredEntry entry;
        private final PrimaryTransactionContexts.CurrentTransaction transaction;private final Connection connection;
        private final Thread thread=Thread.currentThread();private boolean active=true,beforeSql,claimed,opened;
        private CrossVoucherPrepared(WecomNoticeBindingService owner,
                com.fms.audit.CrossTenantBusinessReadAuditService.CrossVoucherNoticePreparation candidate,
                JdbcWecomCurrentApplications.RegisteredEntry entry,PrimaryTransactionContexts.CurrentTransaction transaction,Connection connection) {
            this.owner=owner;this.candidate=candidate;this.entry=entry;this.transaction=transaction;this.connection=connection;
        }
        public CrossVoucherSnapshot open(NoticeInternalWriteScope scope,com.fms.voucher.VoucherService.VoucherReviewReturnProof proof) {
            requireCurrent();if(opened || scope==null || proof==null)throw unavailable();proof.requireCurrent();
            var origin=proof.scope();origin.requireSession(owner.sessions);
            if(origin.getTenantId()!=entry.tenantId() || !entry.tenantCode().equals(origin.getTenantCode())
                    || proof.tenantId()!=entry.tenantId() || !entry.tenantCode().equals(proof.tenantCode())
                    || scope.isPlatformIdentity() || !Long.valueOf(entry.tenantId()).equals(scope.getTenantId())
                    || !entry.tenantCode().equals(scope.getTenantCode()) || scope.getPublishSource()!=NoticePublishSource.VOUCHER)throw unavailable();
            opened=true;beforeSql=true;Long known;Throwable failure=null;
            try {known=owner.sessions.getMapper(WecomNoticeBindingMapper.class).countCrossVoucherKnownAnchors(this);}
            catch(RuntimeException | Error thrown){failure=thrown;throw thrown;}
            finally {
                try {if(!claimed)throw unavailable();requireCurrent();}
                catch(RuntimeException | Error cleanup){if(failure==null)throw cleanup;if(failure!=cleanup)failure.addSuppressed(cleanup);}
                finally {beforeSql=false;claimed=false;}
            }
            if(!Long.valueOf(2).equals(known))return null;
            var qualified=owner.applications.resolveQualifiedNotice(connection,transaction,entry.entryReference());
            if(qualified==null)return null;
            try {
                if(qualified.binding().tenantId()!=entry.tenantId() || qualified.binding().sourceIdentityEpoch()==null) {
                    qualified.close();return null;
                }
                Baseline pub=qualified.qualifications().capture(Domain.publicIdentity());
                Baseline tenant=qualified.qualifications().capture(Domain.tenant(entry.tenantId()));
                return new CrossVoucherSnapshot(this,qualified,pub,tenant,scope,proof);
            } catch(RuntimeException | Error failureDuringCapture){qualified.close();throw failureDuringCapture;}
        }
        public static CrossVoucherPrepared requireForSql(CrossVoucherPrepared prepared) {
            if(prepared==null)throw unavailable();prepared.requireCurrent();
            if(!prepared.beforeSql || prepared.claimed)throw unavailable();prepared.claimed=true;return prepared;
        }
        public long getTenantId(){requireCurrent();if(!beforeSql || !claimed)throw unavailable();return entry.tenantId();}
        private void requireCurrent() {
            if(!active || thread!=Thread.currentThread() || requireConnection(owner.source,owner.sessions)!=connection)throw unavailable();
            transaction.assertBound(connection);candidate.requireBound(connection,transaction);
            if(candidate.sourceTenantId()!=entry.tenantId() || !entry.tenantCode().equals(candidate.sourceTenantCode()))throw unavailable();
        }
        @Override public void close(){active=false;transaction.close();}
        @Override public String toString(){return "跨企凭证通知应用准备范围";}
    }

    @com.fasterxml.jackson.annotation.JsonIgnoreType
    public static final class CrossVoucherSnapshot implements AutoCloseable {
        private final CrossVoucherPrepared prepared;private final WecomLoginAttempts.QualifiedApplication qualified;
        private final Baseline pub,tenant;private final NoticeInternalWriteScope scope;
        private final com.fms.voucher.VoucherService.VoucherReviewReturnProof proof;private boolean active=true;
        private CrossVoucherSnapshot(CrossVoucherPrepared prepared,WecomLoginAttempts.QualifiedApplication qualified,
                Baseline pub,Baseline tenant,NoticeInternalWriteScope scope,
                com.fms.voucher.VoucherService.VoucherReviewReturnProof proof) {
            this.prepared=prepared;this.qualified=qualified;this.pub=pub;this.tenant=tenant;this.scope=scope;this.proof=proof;
        }
        public static CrossVoucherSnapshot requireForEmployeeSql(CrossVoucherSnapshot snapshot,NoticeInternalWriteScope scope,
                com.fms.notice.NoticeInternalPersistenceService.VoucherCandidate candidate) {
            if(snapshot==null || candidate==null)throw unavailable();snapshot.requireBound(scope);candidate.requireCurrent(scope);return snapshot;
        }
        public Binding qualify(com.fms.notice.NoticeInternalPersistenceService.VoucherEmployeeProof employee) {
            requireBound(scope);if(employee==null)return null;employee.requireSource(scope,this);
            long user=employee.userId(),employeeId=employee.employeeId();Domain domain=Domain.tenant(prepared.entry.tenantId());
            var window=qualified.qualifications();
            if(!window.unchanged(Target.tenantCommon(domain),tenant) || !window.unchanged(Target.member(domain,user),tenant)
                    || !window.unchanged(Target.employee(domain,employeeId),tenant) || !employee.wxQualificationUnchanged()
                    || !window.unchanged(Target.publicUser(user),pub))return null;
            byte[] revision=ByteBuffer.allocate(49).put((byte)1).put(pub.epoch()).putLong(pub.sequence())
                .put(tenant.epoch()).putLong(tenant.sequence()).array();
            var epoch=qualified.binding().sourceIdentityEpoch();if(epoch==null)return null;
            String key="voucher:"+proof.voucherId()+":review-returned:"+proof.submissionVersion();
            return new Binding(this,user,key,qualified.binding().applicationReference().getBytes(StandardCharsets.UTF_8),
                qualified.binding().configRevision(),ByteBuffer.allocate(16).putLong(epoch.getMostSignificantBits())
                    .putLong(epoch.getLeastSignificantBits()).array(),ByteBuffer.allocate(Long.BYTES).putLong(employeeId).array(),revision);
        }
        private void requireBound(NoticeInternalWriteScope expected) {
            if(!active || expected!=scope)throw unavailable();prepared.requireCurrent();proof.requireCurrent();
            if(proof.scope().getTenantId()!=prepared.entry.tenantId() || !proof.tenantCode().equals(prepared.entry.tenantCode()))throw unavailable();
        }
        public long getTenantId(){requireBound(scope);return prepared.entry.tenantId();}
        public byte[] getTenantEpoch(){requireBound(scope);return tenant.epoch();}
        public long getTenantSequence(){requireBound(scope);return tenant.sequence();}
        @Override public void close(){active=false;qualified.close();}
        @Override public String toString(){return "跨企凭证通知资格窗口";}
    }
    /** 原期间命令已在前一主事务登记；在本次生命周期锁前先锁其真实登记编码。 */
    public PeriodPrepared preparePeriod(com.fms.period.AccountingPeriodCloseCoordinator.Command command) {
        if(command==null)throw unavailable();command.requireSourcePreparation();
        var entry=applications.periodNoticeEntry(command);if(entry==null)return null;
        var transaction=transactions.requireCurrent();
        try {
            Connection connection=requireConnection(source,sessions);transaction.assertBound(connection);
            applications.prelockPeriodNotice(connection,transaction,command,entry);
            return new PeriodPrepared(this,command,entry,transaction,connection);
        } catch(RuntimeException | Error failure){transaction.close();throw failure;}
    }

    @com.fasterxml.jackson.annotation.JsonIgnoreType
    public static final class PeriodPrepared implements AutoCloseable {
        private final WecomNoticeBindingService owner;
        private final com.fms.period.AccountingPeriodCloseCoordinator.Command command;
        private final JdbcWecomCurrentApplications.RegisteredEntry entry;
        private final PrimaryTransactionContexts.CurrentTransaction transaction;private final Connection connection;
        private final Thread thread=Thread.currentThread();
        private com.fms.tenant.TenantTableRouteService.PeriodBusinessScope periodScope;
        private boolean active=true,beforeSql,claimed;
        private PeriodPrepared(WecomNoticeBindingService owner,com.fms.period.AccountingPeriodCloseCoordinator.Command command,
                JdbcWecomCurrentApplications.RegisteredEntry entry,PrimaryTransactionContexts.CurrentTransaction transaction,
                Connection connection) {
            this.owner=owner;this.command=command;this.entry=entry;this.transaction=transaction;this.connection=connection;
        }
        public PeriodSnapshot open(com.fms.tenant.TenantTableRouteService.PeriodBusinessScope scope) {
            requireCurrent();command.requireForSource(scope);scope.requireClosePrimaryTransaction(transaction);
            if(periodScope!=null || !entry.tenantCode().equals(scope.getTenantCode())
                    || entry.tenantId()!=scope.getCloseCommandTenantId())throw unavailable();
            periodScope=scope;beforeSql=true;Long known;Throwable failure=null;
            try {known=owner.sessions.getMapper(WecomNoticeBindingMapper.class).countPeriodKnownAnchors(this);}
            catch(RuntimeException | Error thrown){failure=thrown;throw thrown;}
            finally {
                try {if(!claimed)throw unavailable();requireCurrent();}
                catch(RuntimeException | Error cleanup){if(failure==null)throw cleanup;if(failure!=cleanup)failure.addSuppressed(cleanup);}
                finally {beforeSql=false;claimed=false;}
            }
            if(!Long.valueOf(2).equals(known))return null;
            var qualified=owner.applications.resolveQualifiedNotice(connection,transaction,entry.entryReference());
            if(qualified==null)return null;
            try {
                if(qualified.binding().tenantId()!=entry.tenantId() || qualified.binding().sourceIdentityEpoch()==null) {
                    qualified.close();return null;
                }
                Baseline pub=qualified.qualifications().capture(Domain.publicIdentity());
                Baseline tenant=qualified.qualifications().capture(Domain.tenant(entry.tenantId()));
                return new PeriodSnapshot(this,qualified,pub,tenant);
            } catch(RuntimeException | Error failureDuringCapture){qualified.close();throw failureDuringCapture;}
        }
        public static PeriodPrepared requireForSql(PeriodPrepared prepared) {
            if(prepared==null)throw unavailable();prepared.requireCurrent();
            if(!prepared.beforeSql || prepared.claimed || prepared.periodScope==null)throw unavailable();
            prepared.claimed=true;return prepared;
        }
        public long getTenantId(){requireCurrent();if(!beforeSql || !claimed)throw unavailable();return entry.tenantId();}
        private void requireCurrent() {
            command.requireSourcePreparation();if(!active || thread!=Thread.currentThread())throw unavailable();
            transaction.assertBound(connection);if(requireConnection(owner.source,owner.sessions)!=connection)throw unavailable();
            if(periodScope!=null){command.requireForSource(periodScope);periodScope.requireClosePrimaryTransaction(transaction);}
        }
        @Override public void close(){active=false;transaction.close();}
        @Override public String toString(){return "企微结账通知应用准备范围";}
    }

    @com.fasterxml.jackson.annotation.JsonIgnoreType
    public static final class PeriodSnapshot implements AutoCloseable {
        private final PeriodPrepared prepared;private final WecomLoginAttempts.QualifiedApplication qualified;
        private final Baseline pub,tenant;private NoticeInternalWriteScope scope;
        private com.fms.period.AccountingPeriodCloseCoordinator.ResultProof proof;private boolean active=true;
        private PeriodSnapshot(PeriodPrepared prepared,WecomLoginAttempts.QualifiedApplication qualified,Baseline pub,Baseline tenant) {
            this.prepared=prepared;this.qualified=qualified;this.pub=pub;this.tenant=tenant;
        }
        public void bind(NoticeInternalWriteScope scope,com.fms.period.AccountingPeriodCloseCoordinator.ResultProof proof) {
            requireCurrent();if(this.scope!=null || scope==null || proof==null)throw unavailable();
            proof.requireForCommand(prepared.command);
            if(proof.sourceScope()!=prepared.periodScope || scope.isPlatformIdentity()
                    || !Long.valueOf(prepared.entry.tenantId()).equals(scope.getTenantId())
                    || !prepared.entry.tenantCode().equals(scope.getTenantCode())
                    || scope.getPublishSource()!=(proof.succeeded()?NoticePublishSource.PERIOD_CLOSED:NoticePublishSource.PERIOD_CLOSE_FAILED))throw unavailable();
            this.scope=scope;this.proof=proof;
        }
        public static PeriodSnapshot requireForEmployeeSql(PeriodSnapshot snapshot,NoticeInternalWriteScope scope,
                com.fms.notice.NoticeInternalPersistenceService.PeriodCandidate candidate) {
            if(snapshot==null || candidate==null)throw unavailable();snapshot.requireBound(scope);
            candidate.requireCurrent(scope);return snapshot;
        }
        public Binding qualify(com.fms.notice.NoticeInternalPersistenceService.PeriodEmployeeProof employee) {
            requireBound(scope);if(employee==null)return null;employee.requireSource(scope,this);
            long user=employee.userId(),employeeId=employee.employeeId();Domain domain=Domain.tenant(prepared.entry.tenantId());
            var window=qualified.qualifications();
            if(!window.unchanged(Target.tenantCommon(domain),tenant) || !window.unchanged(Target.member(domain,user),tenant)
                    || !window.unchanged(Target.employee(domain,employeeId),tenant) || !employee.wxQualificationUnchanged()
                    || !window.unchanged(Target.publicUser(user),pub))return null;
            byte[] revision=ByteBuffer.allocate(49).put((byte)1).put(pub.epoch()).putLong(pub.sequence())
                .put(tenant.epoch()).putLong(tenant.sequence()).array();
            var epoch=qualified.binding().sourceIdentityEpoch();if(epoch==null)return null;
            return new Binding(this,user,proof.eventKey(),qualified.binding().applicationReference().getBytes(StandardCharsets.UTF_8),
                qualified.binding().configRevision(),ByteBuffer.allocate(16).putLong(epoch.getMostSignificantBits())
                    .putLong(epoch.getLeastSignificantBits()).array(),ByteBuffer.allocate(Long.BYTES).putLong(employeeId).array(),revision);
        }
        private void requireBound(NoticeInternalWriteScope expected) {
            requireCurrent();if(scope==null || scope!=expected || proof==null)throw unavailable();
            proof.requireForCommand(prepared.command);
        }
        private void requireCurrent(){if(!active)throw unavailable();prepared.requireCurrent();}
        public long getTenantId(){requireCurrent();return prepared.entry.tenantId();}
        public byte[] getTenantEpoch(){requireCurrent();return tenant.epoch();}
        public long getTenantSequence(){requireCurrent();return tenant.sequence();}
        @Override public void close(){active=false;qualified.close();}
        @Override public String toString(){return "企微结账通知资格窗口";}
    }

    @com.fasterxml.jackson.annotation.JsonIgnoreType
    public static final class DeliveryPrepared implements AutoCloseable {
        private final WecomNoticeBindingService owner;
        private final com.fms.notice.NoticeDeliveryScheduler.TenantInvocation invocation;
        private final JdbcWecomCurrentApplications.RegisteredEntry entry;
        private final PrimaryTransactionContexts.CurrentTransaction transaction;private final Connection connection;
        private final Thread thread=Thread.currentThread();private boolean active=true;
        private String blockReason;
        private DeliveryPrepared(WecomNoticeBindingService owner,com.fms.notice.NoticeDeliveryScheduler.TenantInvocation invocation,
                JdbcWecomCurrentApplications.RegisteredEntry entry,PrimaryTransactionContexts.CurrentTransaction transaction,Connection connection) {
            this.owner=owner;this.invocation=invocation;this.entry=entry;this.transaction=transaction;this.connection=connection;
        }
        public ClaimWindow openForClaim(NoticeInternalWriteScope scope) {
            requireCurrent();
            if(scope==null || scope.isPlatformIdentity() || scope.getPublishSource()!=NoticePublishSource.DELIVERY_RECOVERY
                    || !entry.tenantCode().equals(scope.getTenantCode()) || !Long.valueOf(entry.tenantId()).equals(scope.getTenantId()))throw unavailable();
            var qualified = resolveChannel();
            if(qualified==null)return null;
            try {
                if(qualified.binding().tenantId()!=entry.tenantId() || qualified.binding().sourceIdentityEpoch()==null)throw unavailable();
                Baseline pub=qualified.qualifications().capture(Domain.publicIdentity());
                Baseline tenant=qualified.qualifications().capture(Domain.tenant(entry.tenantId()));
                return new ClaimWindow(this,scope,qualified,pub,tenant);
            } catch(RuntimeException | Error failure){qualified.close();throw failure;}
        }
        public DeliverySnapshot open(NoticeInternalWriteScope scope,com.fms.notice.NoticeDeliveryService.Claim claim) {
            requireCurrent();claim.requireForScope(invocation,scope);
            if(scope.isPlatformIdentity() || scope.getPublishSource()!=NoticePublishSource.DELIVERY_RECOVERY
                    || !entry.tenantCode().equals(scope.getTenantCode()) || !Long.valueOf(entry.tenantId()).equals(scope.getTenantId()))throw unavailable();
            var qualified = resolveChannel();
            if(qualified==null)return null;
            try {
                var binding=qualified.binding();var epoch=binding.sourceIdentityEpoch();
                if (epoch == null || binding.tenantId() != entry.tenantId()) throw unavailable();
                if (!sameRegisteredApplication(binding.applicationReference(),claim.applicationRef())
                        || binding.configRevision() != claim.applicationRevision()
                        || !java.util.Arrays.equals(ByteBuffer.allocate(16).putLong(epoch.getMostSignificantBits())
                            .putLong(epoch.getLeastSignificantBits()).array(),claim.sourceIdentityEpoch())) {
                    blockReason = "TARGET_BINDING_CHANGED";
                    qualified.close();
                    return null;
                }
                byte[] raw=claim.bindingRevision();if(raw==null || raw.length!=49 || raw[0]!=1)throw unavailable();
                var bytes=ByteBuffer.wrap(raw);bytes.get();byte[] publicEpoch=new byte[16];bytes.get(publicEpoch);long publicSeq=bytes.getLong();
                byte[] tenantEpoch=new byte[16];bytes.get(tenantEpoch);long tenantSeq=bytes.getLong();
                Baseline pub=Baseline.restore(Domain.publicIdentity(),publicEpoch,publicSeq);
                Baseline tenant=Baseline.restore(Domain.tenant(entry.tenantId()),tenantEpoch,tenantSeq);
                byte[] claimRaw=claim.claimQualificationRevision();
                if(claimRaw==null || claimRaw.length!=49 || claimRaw[0]!=1)throw unavailable();
                var claimed=ByteBuffer.wrap(claimRaw);claimed.get();byte[] claimPublicEpoch=new byte[16];claimed.get(claimPublicEpoch);long claimPublicSeq=claimed.getLong();
                byte[] claimTenantEpoch=new byte[16];claimed.get(claimTenantEpoch);long claimTenantSeq=claimed.getLong();
                Baseline claimPub=Baseline.restore(Domain.publicIdentity(),claimPublicEpoch,claimPublicSeq);
                Baseline claimTenant=Baseline.restore(Domain.tenant(entry.tenantId()),claimTenantEpoch,claimTenantSeq);
                if(!java.util.Arrays.equals(pub.epoch(),claimPub.epoch()) || pub.sequence()>claimPub.sequence()
                        || !java.util.Arrays.equals(tenant.epoch(),claimTenant.epoch()) || tenant.sequence()>claimTenant.sequence()
                        || !qualified.qualifications().hasComparableEpoch(pub) || !qualified.qualifications().hasComparableEpoch(tenant)
                        || !qualified.qualifications().hasComparableEpoch(claimPub) || !qualified.qualifications().hasComparableEpoch(claimTenant)) {
                    blockReason = "SOURCE_UNPROVEN";
                    qualified.close();
                    return null;
                }
                return new DeliverySnapshot(this,scope,claim,qualified,pub,tenant,claimPub,claimTenant);
            } catch(RuntimeException | Error failure){qualified.close();throw failure;}
        }
        private WecomLoginAttempts.QualifiedApplication resolveChannel() {
            var resolved = owner.applications.resolveNoticeChannel(connection, transaction, entry);
            blockReason = switch (resolved.availability()) {
                case MODULE_DISABLED, APP_DISABLED -> resolved.availability().name();
                default -> null;
            };
            return resolved.qualified();
        }
        public String blockReason() {
            requireCurrent();
            return blockReason;
        }
        private void requireCurrent() {
            invocation.requireCurrentInvocation();if(!active || thread!=Thread.currentThread())throw unavailable();
            transaction.assertBound(connection);if(requireConnection(owner.source,owner.sessions)!=connection)throw unavailable();
        }
        @Override public void close(){active=false;transaction.close();}
        @Override public String toString(){return "企微通知投递准备范围";}
    }

    @com.fasterxml.jackson.annotation.JsonIgnoreType
    public static final class ClaimWindow implements AutoCloseable {
        private final DeliveryPrepared prepared;private final NoticeInternalWriteScope scope;
        private final WecomLoginAttempts.QualifiedApplication qualified;private final Baseline pub,tenant;private boolean active=true;
        private ClaimWindow(DeliveryPrepared prepared,NoticeInternalWriteScope scope,WecomLoginAttempts.QualifiedApplication qualified,
                Baseline pub,Baseline tenant){this.prepared=prepared;this.scope=scope;this.qualified=qualified;this.pub=pub;this.tenant=tenant;}
        public byte[] revision() {
            if(!active)throw unavailable();prepared.requireCurrent();
            if(scope.isPlatformIdentity() || !prepared.entry.tenantCode().equals(scope.getTenantCode())
                    || !Long.valueOf(prepared.entry.tenantId()).equals(scope.getTenantId()))throw unavailable();
            return ByteBuffer.allocate(49).put((byte)1).put(pub.epoch()).putLong(pub.sequence())
                .put(tenant.epoch()).putLong(tenant.sequence()).array();
        }
        @Override public void close(){active=false;qualified.close();}
        @Override public String toString(){return "通知领取资格基线";}
    }

    @com.fasterxml.jackson.annotation.JsonIgnoreType
    public static final class DeliverySnapshot implements AutoCloseable {
        private final DeliveryPrepared prepared;private final NoticeInternalWriteScope scope;
        private final com.fms.notice.NoticeDeliveryService.Claim claim;private final WecomLoginAttempts.QualifiedApplication qualified;
        private final Baseline pub,tenant,claimPub,claimTenant;private boolean active=true;
        private DeliverySnapshot(DeliveryPrepared prepared,NoticeInternalWriteScope scope,com.fms.notice.NoticeDeliveryService.Claim claim,
                WecomLoginAttempts.QualifiedApplication qualified,Baseline pub,Baseline tenant,Baseline claimPub,Baseline claimTenant) {
            this.prepared=prepared;this.scope=scope;this.claim=claim;this.qualified=qualified;this.pub=pub;this.tenant=tenant;
            this.claimPub=claimPub;this.claimTenant=claimTenant;
        }
        public static DeliverySnapshot requireForEmployeeSql(DeliverySnapshot value,NoticeInternalWriteScope scope,
                com.fms.notice.NoticeDeliveryService.Claim claim) {
            if(value==null)throw unavailable();value.requireCurrent();
            if(value.scope!=scope || value.claim!=claim)throw unavailable();return value;
        }
        public boolean qualify(com.fms.notice.NoticeRecipientMapper.DeliveryEmployee employee) {
            requireCurrent();if(employee==null || employee.employeeId()==null || employee.userId()==null
                || employee.employeeId()!=claim.employeeId() || employee.userId()!=claim.recipientUserId()
                || !Integer.valueOf(1).equals(employee.status()) || !Integer.valueOf(1).equals(employee.wxQualificationUnchanged())
                || employee.wxUserId()==null || employee.wxUserId().isBlank()
                || !StandardCharsets.UTF_8.newEncoder().canEncode(employee.wxUserId()))return false;
            var window=qualified.qualifications();Domain domain=Domain.tenant(prepared.entry.tenantId());
            return window.unchanged(Target.tenantCommon(domain),tenant) && window.unchanged(Target.tenantCommon(domain),claimTenant)
                && window.unchanged(Target.member(domain,claim.recipientUserId()),tenant)
                && window.unchanged(Target.member(domain,claim.recipientUserId()),claimTenant)
                && window.unchanged(Target.employee(domain,claim.employeeId()),tenant)
                && window.unchanged(Target.employee(domain,claim.employeeId()),claimTenant)
                && window.unchanged(Target.publicUser(claim.recipientUserId()),pub)
                && window.unchanged(Target.publicUser(claim.recipientUserId()),claimPub);
        }
        public long getTenantId(){requireCurrent();return prepared.entry.tenantId();}
        public byte[] getTenantEpoch(){requireCurrent();return tenant.epoch();}
        public long getTenantSequence(){requireCurrent();return tenant.sequence();}
        private void requireCurrent(){if(!active)throw unavailable();prepared.requireCurrent();claim.requireForScope(prepared.invocation,scope);}
        @Override public void close(){active=false;qualified.close();}
        @Override public String toString(){return "企微通知投递资格窗口";}
    }

    @com.fasterxml.jackson.annotation.JsonIgnoreType
    public static final class Prepared implements AutoCloseable {
        private final WecomNoticeBindingService owner;
        private final TaskInvocation invocation;
        private final JdbcWecomCurrentApplications.RegisteredEntry entry;
        private final PrimaryTransactionContexts.CurrentTransaction transaction;
        private final Connection connection;
        private final Thread thread = Thread.currentThread();
        private NoticeInternalWriteScope scope;
        private boolean active = true;
        private boolean beforeSql;
        private boolean claimed;

        private Prepared(WecomNoticeBindingService owner, TaskInvocation invocation,
                JdbcWecomCurrentApplications.RegisteredEntry entry,
                PrimaryTransactionContexts.CurrentTransaction transaction, Connection connection) {
            this.owner = owner;
            this.invocation = invocation;
            this.entry = entry;
            this.transaction = transaction;
            this.connection = connection;
        }

        /** 先核可信scope及覆盖提示，再由03原提供方重取应用和资格窗口。 */
        public Snapshot open(NoticeInternalWriteScope scope) {
            requireCurrent();
            if (this.scope != null || scope == null || scope.isPlatformIdentity()
                || scope.getPublishSource() != NoticePublishSource.PASSWORD_EXPIRATION
                || !entry.tenantCode().equals(scope.getTenantCode())
                || !Long.valueOf(entry.tenantId()).equals(scope.getTenantId())) throw unavailable();
            this.scope = scope;
            beforeSql = true;
            Long known;
            Throwable failure = null;
            try {
                known = owner.sessions.getMapper(WecomNoticeBindingMapper.class).countKnownAnchors(this);
            } catch (RuntimeException | Error thrown) {
                failure = thrown;
                throw thrown;
            } finally {
                try {
                    if (!claimed) throw unavailable();
                    requireCurrent();
                } catch (RuntimeException | Error cleanup) {
                    if (failure == null) throw cleanup;
                    if (failure != cleanup) failure.addSuppressed(cleanup);
                } finally {
                    beforeSql = false;
                    claimed = false;
                }
            }
            if (!Long.valueOf(2).equals(known)) return null;
            var qualified = owner.applications.resolveQualifiedNotice(connection, transaction, entry.entryReference());
            if (qualified == null) return null;
            try {
                if (qualified.binding().tenantId() != entry.tenantId()) throw unavailable();
                Baseline publicBaseline = qualified.qualifications().capture(Domain.publicIdentity());
                Baseline tenantBaseline = qualified.qualifications().capture(Domain.tenant(entry.tenantId()));
                return new Snapshot(this, qualified, publicBaseline, tenantBaseline);
            } catch (RuntimeException | Error failureDuringCapture) {
                qualified.close();
                throw failureDuringCapture;
            }
        }

        public static Prepared requireForSql(Prepared prepared) {
            if (prepared == null) throw unavailable();
            prepared.requireCurrent();
            if (!prepared.beforeSql || prepared.claimed || prepared.scope == null) throw unavailable();
            prepared.claimed = true;
            return prepared;
        }

        public long getTenantId() {
            requireCurrent();
            if (!beforeSql || !claimed) throw unavailable();
            return entry.tenantId();
        }

        private void requireCurrent() {
            invocation.requireCurrentInvocation();
            if (!active || thread != Thread.currentThread()) throw unavailable();
            transaction.assertBound(connection);
            if (requireConnection(owner.source, owner.sessions) != connection) throw unavailable();
            if (scope != null && (!entry.tenantCode().equals(scope.getTenantCode())
                || !Long.valueOf(entry.tenantId()).equals(scope.getTenantId()))) throw unavailable();
        }

        @Override public void close() { active = false; transaction.close(); }
        @Override public String toString() { return "企微通知应用准备范围"; }
    }

    @com.fasterxml.jackson.annotation.JsonIgnoreType
    public static final class Snapshot implements AutoCloseable {
        private final Prepared prepared;
        private final WecomLoginAttempts.QualifiedApplication qualified;
        private final Baseline publicBaseline;
        private final Baseline tenantBaseline;
        private boolean active = true;

        private Snapshot(Prepared prepared, WecomLoginAttempts.QualifiedApplication qualified,
                Baseline publicBaseline, Baseline tenantBaseline) {
            this.prepared = prepared;
            this.qualified = qualified;
            this.publicBaseline = publicBaseline;
            this.tenantBaseline = tenantBaseline;
        }

        /** 覆盖未知或任一目标发生变化均不发放绑定事实。 */
        public Binding qualify(PasswordEmployeeProof employee) {
            requireCurrent();
            if (employee == null) return null;
            employee.requireSource(prepared.scope, prepared.invocation);
            long tenantId = prepared.entry.tenantId();
            long userId = employee.userId();
            long employeeId = employee.employeeId();
            Domain tenant = Domain.tenant(tenantId);
            var window = qualified.qualifications();
            if (!window.unchanged(Target.tenantCommon(tenant), tenantBaseline)
                || !window.unchanged(Target.member(tenant, userId), tenantBaseline)
                || !window.unchanged(Target.employee(tenant, employeeId), tenantBaseline)
                || !employee.wxQualificationUnchanged()
                || !window.unchanged(Target.publicUser(userId), publicBaseline)) return null;
            byte[] revision = ByteBuffer.allocate(49).put((byte) 1).put(publicBaseline.epoch()).putLong(publicBaseline.sequence())
                .put(tenantBaseline.epoch()).putLong(tenantBaseline.sequence()).array();
            byte[] target = ByteBuffer.allocate(Long.BYTES).putLong(employeeId).array();
            byte[] application = qualified.binding().applicationReference().getBytes(StandardCharsets.UTF_8);
            var epoch = qualified.binding().sourceIdentityEpoch();
            if (epoch == null) return null;
            byte[] sourceEpoch = ByteBuffer.allocate(16).putLong(epoch.getMostSignificantBits())
                .putLong(epoch.getLeastSignificantBits()).array();
            return new Binding(this, userId, employee.eventKey(), application,
                qualified.binding().configRevision(), sourceEpoch, target, revision);
        }

        private void requireCurrent() {
            if (!active) throw unavailable();
            prepared.requireCurrent();
        }

        public static Snapshot requireForEmployeeSql(Snapshot snapshot, NoticeInternalWriteScope scope, long userId) {
            if (snapshot == null) throw unavailable();
            snapshot.requireCurrent();
            if (snapshot.prepared.scope != scope || snapshot.prepared.invocation.identityId() != userId) throw unavailable();
            return snapshot;
        }

        public long getTenantId() { requireCurrent(); return prepared.entry.tenantId(); }
        public byte[] getTenantEpoch() { requireCurrent(); return tenantBaseline.epoch(); }
        public long getTenantSequence() { requireCurrent(); return tenantBaseline.sequence(); }

        @Override public void close() { active = false; qualified.close(); }
        @Override public String toString() { return "企微通知当前资格窗口"; }
    }

    /** 仅保存已验证的内部引用与可重核修订，不含外部接收标识。 */
    @com.fasterxml.jackson.annotation.JsonIgnoreType
    public static final class Binding {
        private final Runnable requireCurrent;
        private final NoticeInternalWriteScope source;
        private final long userId;
        private final String eventKey;
        private final byte[] applicationRef;
        private final long applicationRevision;
        private final byte[] sourceIdentityEpoch;
        private final byte[] targetRef;
        private final byte[] bindingRevision;

        private Binding(Snapshot issuer, long userId, String eventKey, byte[] applicationRef, long applicationRevision,
                byte[] sourceIdentityEpoch, byte[] targetRef, byte[] bindingRevision) {
            this(issuer::requireCurrent,issuer.prepared.scope,userId,eventKey,applicationRef,applicationRevision,sourceIdentityEpoch,targetRef,bindingRevision);
        }
        private Binding(PeriodSnapshot issuer,long userId,String eventKey,byte[] applicationRef,long applicationRevision,
                byte[] sourceIdentityEpoch,byte[] targetRef,byte[] bindingRevision) {
            this(() -> issuer.requireBound(issuer.scope),issuer.scope,userId,eventKey,applicationRef,applicationRevision,sourceIdentityEpoch,targetRef,bindingRevision);
        }
        private Binding(CrossVoucherSnapshot issuer,long userId,String eventKey,byte[] applicationRef,long applicationRevision,
                byte[] sourceIdentityEpoch,byte[] targetRef,byte[] bindingRevision) {
            this(() -> issuer.requireBound(issuer.scope),issuer.scope,userId,eventKey,applicationRef,applicationRevision,sourceIdentityEpoch,targetRef,bindingRevision);
        }
        private Binding(Runnable requireCurrent,NoticeInternalWriteScope source,long userId,String eventKey,byte[] applicationRef,long applicationRevision,
                byte[] sourceIdentityEpoch,byte[] targetRef,byte[] bindingRevision) {
            if (requireCurrent == null || source == null || userId <= 0 || eventKey == null || eventKey.isBlank()
                || applicationRef == null || applicationRef.length == 0 || applicationRevision <= 0
                || sourceIdentityEpoch == null || sourceIdentityEpoch.length != 16
                || java.util.Arrays.equals(sourceIdentityEpoch, new byte[16])
                || targetRef == null || targetRef.length != Long.BYTES
                || bindingRevision == null || bindingRevision.length != 49 || bindingRevision[0] != 1) throw unavailable();
            this.requireCurrent = requireCurrent;
            this.source = source;
            this.userId = userId;
            this.eventKey = eventKey;
            this.applicationRef = applicationRef.clone();
            this.applicationRevision = applicationRevision;
            this.sourceIdentityEpoch = sourceIdentityEpoch.clone();
            this.targetRef = targetRef.clone();
            this.bindingRevision = bindingRevision.clone();
        }
        private void requireCurrent() {
            requireCurrent.run();
        }
        public void requireSource(NoticeInternalWriteScope scope) {
            requireCurrent();
            if(source != scope)throw unavailable();
        }
        public static Binding requireForSql(Binding binding, NoticeInternalWriteScope scope) {
            if (binding == null) throw unavailable();
            binding.requireSource(scope);
            return binding;
        }
        public long getUserId() { requireCurrent(); return userId; }
        public String getEventKey() { requireCurrent(); return eventKey; }
        public byte[] getApplicationRef() { requireCurrent(); return applicationRef.clone(); }
        public long getApplicationRevision() { requireCurrent(); return applicationRevision; }
        public byte[] getSourceIdentityEpoch() { requireCurrent(); return sourceIdentityEpoch.clone(); }
        public byte[] getTargetRef() { requireCurrent(); return targetRef.clone(); }
        public byte[] getBindingRevision() { requireCurrent(); return bindingRevision.clone(); }
        @Override public String toString() { return "企微通知内部绑定事实"; }
    }

    private static boolean sameRegisteredApplication(String current,byte[] originalBytes) {
        if(current==null || originalBytes==null || originalBytes.length==0 || originalBytes.length>8192)return false;
        try {
            String original=StandardCharsets.UTF_8.newDecoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT).decode(ByteBuffer.wrap(originalBytes)).toString();
            int oldSeparator=original.lastIndexOf(':'),newSeparator=current.lastIndexOf(':');
            return oldSeparator>"wecom-app-v1:".length() && newSeparator>"wecom-app-v1:".length()
                && original.startsWith("wecom-app-v1:") && current.startsWith("wecom-app-v1:")
                && original.substring(0,oldSeparator).equals(current.substring(0,newSeparator))
                && original.substring(oldSeparator+1).matches("[1-9][0-9]*")
                && current.substring(newSeparator+1).matches("[1-9][0-9]*");
        } catch(java.nio.charset.CharacterCodingException invalid){return false;}
    }

    private static Connection requireConnection(DataSource source, SqlSessionTemplate sessions) {
        if (source == null || sessions == null || !TransactionSynchronizationManager.isActualTransactionActive()
            || !TransactionSynchronizationManager.isSynchronizationActive()
            || TransactionSynchronizationManager.isCurrentTransactionReadOnly()
            || !(TransactionSynchronizationManager.getResource(source) instanceof ConnectionHolder holder)) throw unavailable();
        var environment = sessions.getSqlSessionFactory().getConfiguration().getEnvironment();
        if (sessions.getExecutorType() != org.apache.ibatis.session.ExecutorType.SIMPLE
            || environment == null || environment.getDataSource() != source
            || !(environment.getTransactionFactory() instanceof SpringManagedTransactionFactory)
            || sessions.getConnection() != holder.getConnection()) throw unavailable();
        try {
            if (holder.getConnection().getAutoCommit() || holder.getConnection().isReadOnly()
                || holder.getConnection().getTransactionIsolation() != Connection.TRANSACTION_READ_COMMITTED) throw unavailable();
        } catch (java.sql.SQLException invalid) {
            throw unavailable();
        }
        return holder.getConnection();
    }

    private static IllegalStateException unavailable() { return new IllegalStateException("企微通知来源资格不可核"); }
}
