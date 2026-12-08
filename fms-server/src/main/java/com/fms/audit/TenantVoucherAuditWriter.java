package com.fms.audit;

import com.fms.auth.CurrentTenantMemberReader;
import com.fms.auth.CurrentTenantUserFactsReader;
import com.fms.tenant.TenantDirectoryMapper;
import com.fms.tenant.TenantStatus;
import com.fms.tenant.PlatformCreationArchivePrefetcher.HomeVoucherArchive;
import com.fms.tenant.TenantTableRouteService.VoucherAuditAppendScope;
import com.fms.tenant.TenantTableRouteService.VoucherBusinessScope;
import com.fms.voucher.VoucherService.VoucherAuditIntent;
import java.math.BigInteger;
import java.util.Objects;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/** 普通凭证及手工模板来源的同连接成功审计。 */
@Service
public final class TenantVoucherAuditWriter {
    private final SqlSessionTemplate sessions;
    private final CurrentTenantMemberReader members;
    private final CurrentTenantUserFactsReader users;

    public TenantVoucherAuditWriter(SqlSessionTemplate sessions, CurrentTenantMemberReader members,
        CurrentTenantUserFactsReader users) {
        this.sessions = Objects.requireNonNull(sessions);
        this.members = Objects.requireNonNull(members);
        this.users = Objects.requireNonNull(users);
    }

    public void requireSourceSession(SqlSessionTemplate sourceSessions) {
        if (sourceSessions != sessions) throw new IllegalStateException("凭证审计与来源必须使用同一主会话");
    }

    public PendingAudit begin(VoucherBusinessScope scope) {
        return begin(scope, null);
    }

    public PendingAudit begin(VoucherBusinessScope scope, HomeVoucherArchive archive) {
        if (scope == null || !TransactionSynchronizationManager.isActualTransactionActive()
            || !TransactionSynchronizationManager.isSynchronizationActive()
            || TransactionSynchronizationManager.isCurrentTransactionReadOnly()) {
            throw new IllegalStateException("凭证成功审计缺少原可写事务");
        }
        PendingAudit pending = new PendingAudit(scope);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void suspend() { pending.valid = false; }
            @Override public void beforeCommit(boolean readOnly) {
                if (readOnly || !pending.valid || pending.frozen == null || pending.row == null) {
                    throw new IllegalStateException("凭证成功审计尚未准备完成");
                }
                try {
                    var mapper = sessions.getMapper(TenantVoucherAuditMapper.class);
                    VoucherAuditAppendScope audit = pending.frozen;
                    audit.confirmIdentityLock(mapper.lockIdentity(audit));
                    var source = audit.sourceForComparison();
                    Long previousEventId = null;
                    if (archive != null) {
                        previousEventId = archive.reusable(audit, pending.row, cursor -> mapper.findSourceCandidates(audit, cursor));
                    } else if (source != null) {
                        previousEventId = TenantAuditSourceComparison.findReusableEvent(pending.row, source,
                            cursor -> mapper.findArchivedSources(audit, cursor),
                            cursor -> mapper.findSourceCandidates(audit, cursor));
                    }
                    if (previousEventId == null) {
                        audit.complete(mapper.append(audit, pending.row));
                    } else {
                        audit.completeReuse(previousEventId);
                    }
                    audit.requireCompleted();
                } catch (RuntimeException | Error failure) {
                    pending.frozen.fail();
                    throw failure;
                }
            }
            @Override public void afterCompletion(int status) { pending.valid = false; }
        });
        scope.beginSuccessfulAudit(sessions);
        pending.initialSubject = capture(scope);
        return pending;
    }

    public final class PendingAudit {
        private final VoucherBusinessScope scope;
        private Identity initialSubject;
        private boolean valid = true;
        private VoucherAuditAppendScope frozen;
        private TenantAuditEventRow row;
        private PendingAudit(VoucherBusinessScope scope) {
            this.scope = scope;
        }

        public Long creatorUserId() {
            if (!valid || !initialSubject.equals(capture(scope))) {
                throw new IllegalStateException("凭证制单主体已变化");
            }
            return initialSubject.userId();
        }

        public void prepare(VoucherAuditIntent intent) {
            if (!valid || frozen != null || row != null) throw new IllegalStateException("凭证审计准备状态无效");
            try {
                scope.beginAuditAllocation(intent, sessions);
                Identity subject = capture(scope);
                if (!initialSubject.equals(subject)) throw new IllegalStateException("凭证审计主体已变化");
                BigInteger allocated = sessions.getMapper(TenantVoucherAuditMapper.class).allocateId(scope);
                if (allocated == null || allocated.signum() <= 0 || allocated.bitLength() > 63) {
                    throw new IllegalStateException("凭证审计事件编号无效");
                }
                Identity current = capture(scope);
                if (!subject.equals(current)) throw new IllegalStateException("凭证审计主体已变化");
                row = new TenantAuditEventRow(allocated.longValueExact(), current.tenantCode(), current.tenantName(),
                    "USER", current.userId(), current.username(), current.realName(), current.clientIp(), "07",
                    intent.actionType(), intent.targetType(), intent.targetId(), intent.summary(),
                    intent.beforeSnapshot(), intent.afterSnapshot(), 0, null, intent.occurredAtIso());
                frozen = scope.freezeAudit(row, sessions);
            } catch (RuntimeException | Error failure) {
                valid = false;
                scope.failAuditWrite();
                throw failure;
            }
        }
    }

    private Identity capture(VoucherBusinessScope scope) {
        scope.checkCurrentAction();
        scope.requireSourceSession(sessions);
        Long tenantId = scope.getTenantId();
        String tenantCode = scope.getTenantCode();
        var member = members.requireCurrentPrintHomeMember(sessions);
        var user = users.requireCurrentPrintHomeUserFacts(sessions);
        var tenant = sessions.getMapper(TenantDirectoryMapper.class).findDirectory(tenantCode);
        if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes request)
            || request.getRequest() == null || request.getRequest().getRemoteAddr() == null
            || request.getRequest().getRemoteAddr().isBlank() || member == null || user == null || tenant == null
            || !Objects.equals(tenantId, member.getTenantId()) || !Objects.equals(tenantId, tenant.getId())
            || !Objects.equals(tenantCode, tenant.getTenantCode()) || !TenantStatus.enabled.name().equals(tenant.getStatus())
            || !Objects.equals(member.getUserId(), user.getUserId())
            || !Objects.equals(member.getUsername(), user.getUsername())
            || !Integer.valueOf(1).equals(member.getEnabled()) || !Integer.valueOf(0).equals(member.getDeleted())
            || !Integer.valueOf(1).equals(user.getEnabled()) || !Integer.valueOf(0).equals(user.getDeleted())
            || user.getRealName() == null || user.getRealName().isBlank()) {
            throw new IllegalStateException("凭证审计主体、成员或企业事实不一致");
        }
        Identity result = new Identity(tenantId, tenantCode, tenant.getTenantName(), member.getUserId(),
            member.getUsername(), user.getRealName(), request.getRequest().getRemoteAddr());
        scope.checkCurrentAction();
        scope.requireSourceSession(sessions);
        if (!Objects.equals(tenantId, scope.getTenantId()) || !Objects.equals(tenantCode, scope.getTenantCode())) {
            throw new IllegalStateException("凭证审计作用域已变化");
        }
        return result;
    }

    private record Identity(Long tenantId, String tenantCode, String tenantName, Long userId,
        String username, String realName, String clientIp) {
        @Override public String toString() { return "凭证审计主体事实（个人与企业资料不回显）"; }
    }
}
