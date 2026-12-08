package com.fms.report;

import com.fms.common.exception.BusinessException;
import com.fms.tenant.TenantTableRouteService.PeriodBusinessScope;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
class FinancialReportReverseCloseGuard implements FinancialReportPeriodGuard {
    private final FinancialReportSnapshotMapper snapshotMapper;
    private final FinancialReportSnapshotRepository snapshotRepository;

    @Autowired
    FinancialReportReverseCloseGuard(FinancialReportSnapshotMapper snapshotMapper) {
        this.snapshotMapper = snapshotMapper;
        this.snapshotRepository = null;
    }

    /** 仅为显式旧仓储测试构造保留。 */
    FinancialReportReverseCloseGuard(FinancialReportSnapshotRepository snapshotRepository) {
        this.snapshotMapper = null;
        this.snapshotRepository = snapshotRepository;
    }

    @Override
    public void ensureReverseCloseAllowed(String tenantCode, int year, int month) {
        if (snapshotRepository == null) throw fixedScopeRequired();
        ensureNotLocked(snapshotRepository.hasLockedSnapshot(tenantCode, year, month));
    }

    @Override
    public void ensureReverseCloseAllowed(PeriodBusinessScope scope, int year, int month) {
        if (snapshotMapper == null) throw fixedScopeRequired();
        ensureNotLocked(snapshotMapper.hasLockedSnapshot(scope, year, month));
    }

    private static void ensureNotLocked(boolean locked) {
        if (locked) {
            throw new BusinessException(2605,
                "\u5df2\u9501\u5b9a\u62a5\u8868\u963b\u6b62\u53cd\u7ed3\u8d26\uff0c\u8bf7\u5148\u89e3\u9501\u62a5\u8868",
                HttpStatus.BAD_REQUEST);
        }
    }

    private static IllegalStateException fixedScopeRequired() {
        return new IllegalStateException("反结账锁定报表检查必须使用固定表作用域");
    }
}
