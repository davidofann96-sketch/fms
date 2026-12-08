package com.fms.period;

import java.time.LocalDate;

record AccountingPeriodRecord(
    String id,
    String tenantCode,
    int year,
    int month,
    String periodName,
    LocalDate startDate,
    LocalDate endDate,
    String status,
    int carriedRuleCount,
    int enabledRuleCount,
    int draftVoucherCount
) {
    AccountingPeriodRecord withName(String periodName) {
        return new AccountingPeriodRecord(
            id,
            tenantCode,
            year,
            month,
            periodName,
            startDate,
            endDate,
            status,
            carriedRuleCount,
            enabledRuleCount,
            draftVoucherCount
        );
    }

    AccountingPeriodRecord withCarryForward(int carriedRuleCount, int enabledRuleCount, int draftVoucherCount) {
        return new AccountingPeriodRecord(
            id,
            tenantCode,
            year,
            month,
            periodName,
            startDate,
            endDate,
            "已结转",
            carriedRuleCount,
            enabledRuleCount,
            draftVoucherCount
        );
    }

    AccountingPeriodRecord withStatus(String status) {
        return new AccountingPeriodRecord(
            id,
            tenantCode,
            year,
            month,
            periodName,
            startDate,
            endDate,
            status,
            carriedRuleCount,
            enabledRuleCount,
            draftVoucherCount
        );
    }

    AccountingPeriodRecord resetToOpen() {
        return new AccountingPeriodRecord(
            id,
            tenantCode,
            year,
            month,
            periodName,
            startDate,
            endDate,
            "进行中",
            carriedRuleCount,
            enabledRuleCount,
            draftVoucherCount
        );
    }

    AccountingPeriodRecord resetCarryForward() {
        return new AccountingPeriodRecord(
            id,
            tenantCode,
            year,
            month,
            periodName,
            startDate,
            endDate,
            "进行中",
            0,
            enabledRuleCount,
            0
        );
    }

    AccountingPeriodRecord disabledBeforeEnabled() {
        return new AccountingPeriodRecord(
            id,
            tenantCode,
            year,
            month,
            periodName,
            startDate,
            endDate,
            "停用",
            0,
            enabledRuleCount,
            0
        );
    }
}
