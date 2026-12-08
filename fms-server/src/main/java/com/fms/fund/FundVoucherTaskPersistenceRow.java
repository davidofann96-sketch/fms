package com.fms.fund;

import java.time.LocalDateTime;

record FundVoucherTaskPersistenceRow(
    Long id,
    Integer year,
    Integer month,
    String triggerSource,
    String operator,
    String status,
    Integer successCount,
    Integer failureCount,
    Integer itemsIsNull,
    String startedAtText,
    String finishedAtText
) {
    FundVoucherTaskPersistenceRow checked() {
        if ((id != null && id <= 0) || year == null || month == null || month < 1 || month > 12
            || successCount == null || successCount < 0 || failureCount == null || failureCount < 0
            || !FundCodeBytes.flag(itemsIsNull)) throw invalid();
        parseTime(startedAtText);
        parseTime(finishedAtText);
        return this;
    }

    FundVoucherAutomationTask toTask(String tenantCode, java.util.List<FundVoucherAutomationItem> items) {
        checked();
        if (id == null || id <= 0 || items == null || itemsIsNull == 1 && !items.isEmpty()) throw invalid();
        return new FundVoucherAutomationTask(id, tenantCode, year, month, triggerSource, operator, status,
            successCount, failureCount, itemsIsNull == 1 ? null : items,
            parseTime(startedAtText), parseTime(finishedAtText));
    }

    static FundVoucherTaskPersistenceRow fromTask(FundVoucherAutomationTask task) {
        if (task == null || task.taskId() < 0) throw invalid();
        return new FundVoucherTaskPersistenceRow(task.taskId() == 0 ? null : task.taskId(), task.year(), task.month(),
            task.triggerSource(), task.operator(), task.status(), task.successCount(), task.failureCount(),
            task.items() == null ? 1 : 0, timeText(task.startedAt()), timeText(task.finishedAt())).checked();
    }

    FundVoucherTaskPersistenceRow withId(long newId) {
        return new FundVoucherTaskPersistenceRow(newId, year, month, triggerSource, operator, status,
            successCount, failureCount, itemsIsNull, startedAtText, finishedAtText).checked();
    }

    private static String timeText(LocalDateTime value) {
        return value == null ? null : value.toString();
    }

    private static LocalDateTime parseTime(String value) {
        if (value == null) return null;
        try {
            return LocalDateTime.parse(value);
        } catch (RuntimeException invalidTimestamp) {
            throw invalid();
        }
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("企业资金制证任务存储事实不符合范围或完整性约束");
    }
}

record FundVoucherTaskItemPersistenceRow(
    Long taskId,
    Integer ordinal,
    String transactionNo,
    String status,
    String message,
    Long ruleId,
    Integer ruleVersion,
    Long voucherId,
    String voucherNo
) {
    FundVoucherTaskItemPersistenceRow checked() {
        if (taskId == null || taskId <= 0 || ordinal == null || ordinal <= 0
            || ruleId != null && ruleId <= 0 || ruleVersion != null && ruleVersion <= 0
            || voucherId != null && voucherId <= 0) throw invalid();
        return this;
    }

    FundVoucherAutomationItem toItem() {
        checked();
        return new FundVoucherAutomationItem(transactionNo, status, message, ruleId, ruleVersion, voucherId, voucherNo);
    }

    static FundVoucherTaskItemPersistenceRow fromItem(long taskId, int ordinal, FundVoucherAutomationItem item) {
        if (item == null) throw invalid();
        return new FundVoucherTaskItemPersistenceRow(taskId, ordinal, item.transactionNo(), item.status(),
            item.message(), item.ruleId(), item.ruleVersion(), item.voucherId(), item.voucherNo()).checked();
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("企业资金制证明细存储事实不符合范围或完整性约束");
    }
}
