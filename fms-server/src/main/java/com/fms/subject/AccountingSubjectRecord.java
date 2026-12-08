package com.fms.subject;

import java.util.LinkedHashSet;
import java.util.Set;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

record AccountingSubjectRecord(
    String tenantCode,
    int year,
    String versionCode,
    String subjectCode,
    String parentCode,
    String subjectName,
    String category,
    String direction,
    int level,
    boolean enabled,
    String source,
    boolean leaf,
    String remark,
    Set<String> usedBy,
    String sourceTemplateCode,
    String sourceTemplateVersion,
    LocalDateTime generatedAtUtc,
    Long generatedByUserId,
    Long subjectId,
    Long stableSubjectId,
    Long inheritedFromSubjectId,
    Long inheritedFromRevision,
    Long contentRevision
) {
    AccountingSubjectRecord {
        for (Long value : new Long[] {subjectId, stableSubjectId, inheritedFromSubjectId, inheritedFromRevision, contentRevision}) {
            if (value != null && value <= 0) throw new com.fms.tenant.TenantLifecycleFenceException("科目身份或修订原值无效");
        }
    }
    AccountingSubjectRecord(String tenantCode, int year, String versionCode, String subjectCode,
        String parentCode, String subjectName, String category, String direction, int level,
        boolean enabled, String source, boolean leaf, String remark, Set<String> usedBy,
        String sourceTemplateCode, String sourceTemplateVersion, LocalDateTime generatedAtUtc, Long generatedByUserId) {
        this(tenantCode, year, versionCode, subjectCode, parentCode, subjectName, category, direction, level,
            enabled, source, leaf, remark, usedBy, sourceTemplateCode, sourceTemplateVersion, generatedAtUtc,
            generatedByUserId, null, null, null, null, null);
    }

    AccountingSubjectRecord(String tenantCode, int year, String versionCode, String subjectCode,
        String parentCode, String subjectName, String category, String direction, int level,
        boolean enabled, String source, boolean leaf, String remark, Set<String> usedBy) {
        this(tenantCode, year, versionCode, subjectCode, parentCode, subjectName, category, direction, level,
            enabled, source, leaf, remark, usedBy, null, null, null, null);
    }

    AccountingSubjectRecord withTemplateProvenance(String templateCode, String templateVersion,
        Instant generatedAt, Long generatedBy) {
        if (templateCode == null || templateCode.isBlank() || templateVersion == null || templateVersion.isBlank()
            || generatedAt == null || generatedBy == null || generatedBy <= 0) {
            throw new IllegalArgumentException("科目模板来源事实不完整");
        }
        return new AccountingSubjectRecord(tenantCode, year, versionCode, subjectCode, parentCode, subjectName,
            category, direction, level, enabled, source, leaf, remark,
            usedBy == null ? new LinkedHashSet<>() : new LinkedHashSet<>(usedBy), templateCode, templateVersion,
            LocalDateTime.ofInstant(generatedAt, ZoneOffset.UTC), generatedBy).identified(subjectId, stableSubjectId, inheritedFromSubjectId, inheritedFromRevision, contentRevision);
    }

    AccountingSubjectRecord copyToYear(int nextYear) {
        return inheritIdentity(new AccountingSubjectRecord(tenantCode, nextYear, versionCode, subjectCode, parentCode, subjectName,
            category, direction, level, enabled, source, leaf, remark, new LinkedHashSet<>(), sourceTemplateCode,
            sourceTemplateVersion, generatedAtUtc, generatedByUserId));
    }

    AccountingSubjectResponse toResponse() {
        return new AccountingSubjectResponse(
            tenantCode,
            year,
            versionCode,
            subjectCode,
            parentCode,
            subjectName,
            category,
            direction,
            level,
            enabled,
            source,
            leaf,
            remark,
            usedBy == null ? Set.of() : Set.copyOf(usedBy),
            subjectId == null ? null : subjectId.toString(), stableSubjectId == null ? null : stableSubjectId.toString(),
            inheritedFromSubjectId == null ? null : inheritedFromSubjectId.toString(),
            inheritedFromRevision == null ? null : inheritedFromRevision.toString(),
            contentRevision == null ? null : contentRevision.toString()
        );
    }

    AccountingSubjectRecord withLeaf(boolean nextLeaf) {
        return new AccountingSubjectRecord(
            tenantCode,
            year,
            versionCode,
            subjectCode,
            parentCode,
            subjectName,
            category,
            direction,
            level,
            enabled,
            source,
            nextLeaf,
            remark,
            usedBy == null ? new LinkedHashSet<>() : new LinkedHashSet<>(usedBy),
            sourceTemplateCode,
            sourceTemplateVersion,
            generatedAtUtc,
            generatedByUserId
        ).identified(subjectId, stableSubjectId, inheritedFromSubjectId, inheritedFromRevision, leaf == nextLeaf ? contentRevision : nextRevision());
    }

    AccountingSubjectRecord withUsage(String usage) {
        Set<String> nextUsedBy = usedBy == null ? new LinkedHashSet<>() : new LinkedHashSet<>(usedBy);
        nextUsedBy.add(usage);
        return new AccountingSubjectRecord(
            tenantCode,
            year,
            versionCode,
            subjectCode,
            parentCode,
            subjectName,
            category,
            direction,
            level,
            enabled,
            source,
            leaf,
            remark,
            nextUsedBy,
            sourceTemplateCode,
            sourceTemplateVersion,
            generatedAtUtc,
            generatedByUserId
        ).identified(subjectId, stableSubjectId, inheritedFromSubjectId, inheritedFromRevision, contentRevision);
    }

    AccountingSubjectRecord withEnabled(boolean nextEnabled) {
        return new AccountingSubjectRecord(
            tenantCode,
            year,
            versionCode,
            subjectCode,
            parentCode,
            subjectName,
            category,
            direction,
            level,
            nextEnabled,
            source,
            leaf,
            remark,
            usedBy == null ? new LinkedHashSet<>() : new LinkedHashSet<>(usedBy),
            sourceTemplateCode,
            sourceTemplateVersion,
            generatedAtUtc,
            generatedByUserId
        ).identified(subjectId, stableSubjectId, inheritedFromSubjectId, inheritedFromRevision, enabled == nextEnabled ? contentRevision : nextRevision());
    }

    AccountingSubjectRecord withEditableFields(String nextSubjectName, String nextRemark) {
        return new AccountingSubjectRecord(
            tenantCode,
            year,
            versionCode,
            subjectCode,
            parentCode,
            nextSubjectName,
            category,
            direction,
            level,
            enabled,
            source,
            leaf,
            nextRemark,
            usedBy == null ? new LinkedHashSet<>() : new LinkedHashSet<>(usedBy),
            sourceTemplateCode,
            sourceTemplateVersion,
            generatedAtUtc,
            generatedByUserId
        ).identified(subjectId, stableSubjectId, inheritedFromSubjectId, inheritedFromRevision,
            java.util.Objects.equals(subjectName, nextSubjectName) && java.util.Objects.equals(remark, nextRemark)
                ? contentRevision : nextRevision());
    }

    AccountingSubjectRecord copyToVersion(String nextVersionCode) {
        return inheritIdentity(new AccountingSubjectRecord(
            tenantCode,
            year,
            nextVersionCode,
            subjectCode,
            parentCode,
            subjectName,
            category,
            direction,
            level,
            enabled,
            source,
            leaf,
            remark,
            new LinkedHashSet<>(),
            sourceTemplateCode,
            sourceTemplateVersion,
            generatedAtUtc,
            generatedByUserId
        ));
    }

    AccountingSubjectRecord copyToTenantVersion(String nextTenantCode, int nextYear, String nextVersionCode) {
        return new AccountingSubjectRecord(
            nextTenantCode,
            nextYear,
            nextVersionCode,
            subjectCode,
            parentCode,
            subjectName,
            category,
            direction,
            level,
            enabled,
            source,
            leaf,
            remark,
            new LinkedHashSet<>(),
            sourceTemplateCode,
            sourceTemplateVersion,
            generatedAtUtc,
            generatedByUserId
        ).withNewIdentity();
    }
    /** 新身份只在实际新建企业科目时生成，不用于给未知旧行补造来源。 */
    AccountingSubjectRecord withNewIdentity() {
        if (subjectId != null || stableSubjectId != null || inheritedFromSubjectId != null || inheritedFromRevision != null
            || contentRevision != null) throw new IllegalStateException("既有科目身份不可重建");
        return identified(com.baomidou.mybatisplus.core.toolkit.IdWorker.getId(),
            com.baomidou.mybatisplus.core.toolkit.IdWorker.getId(), null, null, 1L);
    }

    void requireIdentityForInheritance() {
        if (subjectId == null || subjectId <= 0 || stableSubjectId == null || stableSubjectId <= 0
            || contentRevision == null || contentRevision <= 0) {
            throw new com.fms.common.exception.BusinessException(409104, "来源科目身份尚未核实，暂不能承接",
                org.springframework.http.HttpStatus.CONFLICT);
        }
    }

    private AccountingSubjectRecord inheritIdentity(AccountingSubjectRecord target) {
        if (subjectId == null && stableSubjectId == null && contentRevision == null) return target;
        requireIdentityForInheritance();
        return target.identified(com.baomidou.mybatisplus.core.toolkit.IdWorker.getId(), stableSubjectId, subjectId, contentRevision, 1L);
    }

    private Long nextRevision() {
        if (contentRevision == null) return null;
        if (contentRevision <= 0 || contentRevision == Long.MAX_VALUE) throw new IllegalStateException("科目内容修订不可递增");
        return contentRevision + 1;
    }

    private AccountingSubjectRecord identified(Long rowId, Long stableId, Long inheritedId, Long inheritedRevision, Long revision) {
        return new AccountingSubjectRecord(tenantCode, year, versionCode, subjectCode, parentCode, subjectName, category,
            direction, level, enabled, source, leaf, remark, usedBy, sourceTemplateCode, sourceTemplateVersion,
            generatedAtUtc, generatedByUserId, rowId, stableId, inheritedId, inheritedRevision, revision);
    }

}
