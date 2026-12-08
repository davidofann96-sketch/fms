package com.fms.external;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.math.BigDecimal;

record ExternalRuleVersion(
    long versionId,
    long stableRuleId,
    int version,
    String tenantCode,
    String sourceCode,
    String documentType,
    LocalDate effectiveFrom,
    LocalDate effectiveTo,
    int priority,
    ExternalRuleStatus status,
    List<ExternalRuleCondition> conditions,
    List<ExternalMappingEntry> entries,
    long createdBy,
    long modifiedBy,
    long publishedBy,
    LocalDateTime createTime,
    LocalDateTime publishTime,
    LocalDateTime updateTime,
    List<ExternalRuleHistory> history,
    Long copyFromVersionId,
    boolean simulationPassed,
    BigDecimal simulationDebit,
    BigDecimal simulationCredit
) {
    /** 兼容旧的内存夹具；生产创建必须使用带创建人参数的重载。 */
    ExternalRuleVersion(
        long versionId,
        long stableRuleId,
        int version,
        String tenantCode,
        String sourceCode,
        String documentType,
        LocalDate effectiveFrom,
        LocalDate effectiveTo,
        int priority,
        ExternalRuleStatus status,
        List<ExternalRuleCondition> conditions,
        List<ExternalMappingEntry> entries
    ) {
        this(versionId, stableRuleId, version, tenantCode, sourceCode, documentType, effectiveFrom, effectiveTo,
            priority, status, conditions, entries, 0L, 0L, 0L, null, null, null, List.of(), null,
            false, BigDecimal.ZERO, BigDecimal.ZERO);
    }

    /** 兼容已有测试夹具和调用方；生命周期元数据在无法提供时保持为空。 */
    ExternalRuleVersion(
        long versionId,
        long stableRuleId,
        int version,
        String tenantCode,
        String sourceCode,
        String documentType,
        LocalDate effectiveFrom,
        LocalDate effectiveTo,
        int priority,
        ExternalRuleStatus status,
        List<ExternalRuleCondition> conditions,
        List<ExternalMappingEntry> entries,
        long createdBy,
        long modifiedBy,
        long publishedBy,
        boolean simulationPassed,
        BigDecimal simulationDebit,
        BigDecimal simulationCredit
    ) {
        this(versionId, stableRuleId, version, tenantCode, sourceCode, documentType, effectiveFrom, effectiveTo,
            priority, status, conditions, entries, createdBy, modifiedBy, publishedBy, null, null, null,
            List.of(), null, simulationPassed, simulationDebit, simulationCredit);
    }

    ExternalRuleVersion {
        conditions = conditions == null ? List.of() : List.copyOf(conditions);
        entries = entries == null ? List.of() : List.copyOf(entries);
        history = history == null ? List.of() : List.copyOf(history);
        updateTime = updateTime == null ? (publishTime == null ? createTime : publishTime) : updateTime;
        simulationDebit = simulationDebit == null ? BigDecimal.ZERO : simulationDebit;
        simulationCredit = simulationCredit == null ? BigDecimal.ZERO : simulationCredit;
    }

    ExternalRuleVersion withSimulation(
        boolean passed,
        BigDecimal debit,
        BigDecimal credit
    ) {
        return new ExternalRuleVersion(
            versionId, stableRuleId, version, tenantCode, sourceCode, documentType, effectiveFrom, effectiveTo,
            priority, status, conditions, entries, createdBy, modifiedBy, publishedBy, createTime, publishTime,
            updateTime, history, copyFromVersionId, passed, debit, credit
        );
    }

    ExternalRuleVersion withModifiedBy(long actorId) {
        return new ExternalRuleVersion(
            versionId, stableRuleId, version, tenantCode, sourceCode, documentType, effectiveFrom, effectiveTo,
            priority, status, conditions, entries, createdBy, actorId, publishedBy, createTime, publishTime,
            LocalDateTime.now(), history, copyFromVersionId, false, BigDecimal.ZERO, BigDecimal.ZERO
        );
    }

    ExternalRuleVersion withPublishedBy(long actorId) {
        return new ExternalRuleVersion(
            versionId, stableRuleId, version, tenantCode, sourceCode, documentType, effectiveFrom, effectiveTo,
            priority, status, conditions, entries, createdBy, modifiedBy, actorId,
            createTime, LocalDateTime.now(), LocalDateTime.now(), history, copyFromVersionId,
            simulationPassed, simulationDebit, simulationCredit
        );
    }

    ExternalRuleVersion withHistory(
        List<ExternalRuleHistory> nextHistory,
        Long sourceVersionId,
        LocalDateTime lastUpdatedTime
    ) {
        return new ExternalRuleVersion(
            versionId, stableRuleId, version, tenantCode, sourceCode, documentType, effectiveFrom, effectiveTo,
            priority, status, conditions, entries, createdBy, modifiedBy, publishedBy, createTime, publishTime,
            lastUpdatedTime, nextHistory, sourceVersionId, simulationPassed, simulationDebit, simulationCredit
        );
    }

    ExternalRuleVersion withCopyFromVersionId(Long sourceVersionId) {
        return new ExternalRuleVersion(
            versionId, stableRuleId, version, tenantCode, sourceCode, documentType, effectiveFrom, effectiveTo,
            priority, status, conditions, entries, createdBy, modifiedBy, publishedBy, createTime, publishTime,
            updateTime, history, sourceVersionId, simulationPassed, simulationDebit, simulationCredit
        );
    }
}

record ExternalRuleHistory(
    long versionId,
    int version,
    String action,
    String fromStatus,
    String toStatus,
    long actorId,
    String actor,
    LocalDateTime occurredAt,
    Long sourceVersionId
) {
}
