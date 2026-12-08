package com.fms.audit;

import com.fms.printtemplate.PrintTemplateService.PrintAuditIntent;
import com.fms.tenant.TenantTableRouteService.PrintManageScope;
import java.math.BigInteger;
import java.util.Objects;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.stereotype.Service;

/** 仅追加打印模板已确认成功变更，沿来源事务及当前企业主体。 */
@Service
public final class TenantPrintTemplateAuditWriter {
    private final TenantBusinessAuditSubjectService subjects;
    private final SqlSessionTemplate sessions;

    public TenantPrintTemplateAuditWriter(TenantBusinessAuditSubjectService subjects, SqlSessionTemplate sessions) {
        this.subjects = Objects.requireNonNull(subjects);
        this.sessions = Objects.requireNonNull(sessions);
    }

    public void appendSuccess(PrintManageScope scope, PrintAuditIntent intent) {
        if (scope == null) throw new IllegalArgumentException("打印模板审计作用域无效");
        try {
            scope.beginAudit(intent, sessions);
            var subject = subjects.capture(scope, sessions);
            var mapper = sessions.getMapper(TenantPrintTemplateAuditMapper.class);
            BigInteger allocated = mapper.allocateId(scope);
            if (allocated == null || allocated.signum() <= 0 || allocated.bitLength() > 63) {
                throw new IllegalStateException("打印模板审计事件编号无效");
            }
            var current = subjects.capture(scope, sessions);
            if (!subject.equals(current)) throw new IllegalStateException("打印模板审计主体已变化");
            var row = new TenantAuditEventRow(allocated.longValueExact(), current.tenantCode(), current.tenantName(),
                "USER", current.operatorUserId(), current.operatorUsername(), current.operatorRealName(),
                current.clientIp(), "16", intent.actionType(), "打印模板", intent.targetId(), intent.actionType(),
                intent.beforeState(), intent.afterState(), 0, null, intent.occurredAtIso());
            scope.freezeAudit(row, sessions);
            scope.confirmAuditIdentityLock(mapper.lockIdentity(scope));
            if (intent.sourceIdentity() != null && TenantAuditSourceComparison.findReusableEvent(row,
                scope.getSourceColumns(), cursor -> mapper.findArchivedSources(scope, cursor),
                cursor -> mapper.findSourceCandidates(scope, cursor)) != null) {
                throw new IllegalStateException("新复制的打印模板已存在同源审计");
            }
            scope.completeAudit(mapper.append(scope, row), sessions);
        } catch (RuntimeException | Error failure) {
            scope.failAudit();
            throw failure;
        }
    }
}
