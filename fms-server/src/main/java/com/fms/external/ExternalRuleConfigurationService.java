package com.fms.external;

import com.fms.audit.AuditService;
import com.fms.common.exception.BusinessException;
import com.fms.security.JwtUserPrincipal;
import com.fms.security.PermissionService;
import com.fms.tenant.TenantLifecycleWriteGuard;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ExternalRuleConfigurationService {
    private final PermissionService permissions;
    private final AuditService auditService;
    private final ExternalDocumentTypeService documentTypes;
    private final ExternalRuleVersionService rules;
    private final ExternalSubjectGuard subjects;
    private final TenantLifecycleWriteGuard lifecycleWriteGuard;
    private final ExternalRuleSimulator simulator = new ExternalRuleSimulator();

    ExternalRuleConfigurationService(
        PermissionService permissions,
        AuditService auditService,
        ExternalDocumentTypeService documentTypes,
        ExternalRuleVersionService rules,
        ExternalSubjectGuard subjects
    ) {
        this(permissions, auditService, documentTypes, rules, subjects, null);
    }

    @Autowired
    ExternalRuleConfigurationService(
        PermissionService permissions,
        AuditService auditService,
        ExternalDocumentTypeService documentTypes,
        ExternalRuleVersionService rules,
        ExternalSubjectGuard subjects,
        TenantLifecycleWriteGuard lifecycleWriteGuard
    ) {
        this.permissions = permissions;
        this.auditService = auditService;
        this.documentTypes = documentTypes;
        this.rules = rules;
        this.subjects = subjects;
        this.lifecycleWriteGuard = lifecycleWriteGuard;
    }

    List<ExternalDocumentTypeService.DocumentTypeOption> documentTypes() {
        requireReadPermission();
        return documentTypes.list(permissions.currentPrincipal().tenantCode());
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    ExternalDocumentTypeService.DocumentTypeOption createDocumentType(ExternalDocumentTypeCommand command) {
        JwtUserPrincipal principal = requireModelAction("external:rule:edit");
        lockForEnabledTenant(principal.tenantCode());
        ExternalDocumentTypeService.DocumentTypeOption created = documentTypes.createDraft(
            principal.tenantCode(), command
        );
        auditService.record(principal.tenantCode(), "创建外部单据类型", "外部系统接入",
            created.code() + ":" + created.schemaVersion(), null, created);
        return created;
    }

    ExternalDocumentTypeService.DocumentTypeOption documentTypeDetail(String code, int schemaVersion) {
        requireReadPermission();
        return requireDocumentType(code, schemaVersion, permissions.currentPrincipal().tenantCode());
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    ExternalDocumentTypeService.DocumentTypeOption updateDocumentType(
        String code, int schemaVersion, ExternalDocumentTypeCommand command
    ) {
        JwtUserPrincipal principal = requireModelAction("external:rule:edit");
        lockForEnabledTenant(principal.tenantCode());
        ExternalDocumentTypeService.DocumentTypeOption updated = documentTypes.updateDraft(
            principal.tenantCode(), code, schemaVersion, command
        );
        auditService.record(principal.tenantCode(), "修改外部单据类型草稿", "外部系统接入",
            code + ":" + schemaVersion, null, updated);
        return updated;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    ExternalDocumentTypeService.DocumentTypeOption publishDocumentType(String code, int schemaVersion) {
        JwtUserPrincipal principal = requireModelAction("external:rule:publish");
        lockForEnabledTenant(principal.tenantCode());
        ExternalDocumentTypeService.DocumentTypeOption published = documentTypes.publish(
            principal.tenantCode(), code, schemaVersion
        );
        auditService.record(principal.tenantCode(), "发布外部单据类型", "外部系统接入",
            code + ":" + schemaVersion, "DRAFT", "PUBLISHED");
        return published;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ExternalDocumentTypeService.DocumentTypeOption copyDocumentType(String code, int schemaVersion) {
        JwtUserPrincipal principal = requireModelAction("external:rule:edit");
        lockForEnabledTenant(principal.tenantCode());
        ExternalDocumentTypeService.DocumentTypeOption copied = documentTypes.copyAsDraft(
            principal.tenantCode(), code, schemaVersion
        );
        try {
            auditService.record(principal.tenantCode(), "创建外部单据类型新版本", "外部系统接入",
                code + ":" + copied.schemaVersion(), null, copied);
            return copied;
        } catch (RuntimeException auditFailure) {
            if (copied != null) {
                try {
                    documentTypes.deleteDraft(principal.tenantCode(), code, copied.schemaVersion());
                } catch (RuntimeException rollbackFailure) {
                    auditFailure.addSuppressed(rollbackFailure);
                }
            }
            throw auditFailure;
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    ExternalDocumentTypeService.DocumentTypeOption retireDocumentType(String code, int schemaVersion) {
        JwtUserPrincipal principal = requireModelAction("external:rule:publish");
        lockForEnabledTenant(principal.tenantCode());
        ExternalDocumentTypeService.DocumentTypeOption retired = documentTypes.retire(
            principal.tenantCode(), code, schemaVersion
        );
        auditService.record(principal.tenantCode(), "停用外部单据类型", "外部系统接入",
            code + ":" + schemaVersion, "PUBLISHED", "RETIRED");
        return retired;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    void deleteDocumentTypeDraft(String code, int schemaVersion) {
        JwtUserPrincipal principal = requireModelAction("external:rule:edit");
        lockForEnabledTenant(principal.tenantCode());
        documentTypes.deleteDraft(principal.tenantCode(), code, schemaVersion);
        auditService.record(principal.tenantCode(), "删除外部单据类型草稿", "外部系统接入",
            code + ":" + schemaVersion, "DRAFT", null);
    }

    private JwtUserPrincipal requireModelAction(String action) {
        var principal = permissions.currentPrincipal();
        String tenantCode = principal.tenantCode();
        // 模型按本企发布供受理使用，旧跨企会话和平台角色授权不作为本企模型写权。
        if (principal.isCrossTenant() || tenantCode == null || "system".equals(tenantCode)
            || !tenantCode.equals(principal.homeTenantCode())) {
            throw new BusinessException(3001, "仅本企业人员可维护外部单据模型", HttpStatus.FORBIDDEN);
        }
        permissions.requireCurrentHomeAction(action, tenantCode);
        return principal;
    }

    List<ExternalDocumentTypeService.DocumentTypeReference> documentTypeReferences(
        String code, int schemaVersion
    ) {
        requireReadPermission();
        return documentTypes.references(permissions.currentPrincipal().tenantCode(), code, schemaVersion);
    }

    private ExternalDocumentTypeService.DocumentTypeOption requireDocumentType(
        String code, int schemaVersion, String tenantCode
    ) {
        ExternalDocumentTypeService.DocumentTypeOption option = documentTypes.detail(tenantCode, code, schemaVersion);
        if (option == null) throw new IllegalArgumentException("单据类型版本不存在");
        return option;
    }

    List<ExternalRuleVersion> rules() {
        requireReadPermission();
        return rules.list(permissions.currentPrincipal().tenantCode());
    }

    ExternalRuleVersion detail(long versionId) {
        requireReadPermission();
        JwtUserPrincipal principal = permissions.currentPrincipal();
        requireTenant(versionId, principal.tenantCode());
        return rules.detail(versionId);
    }

    private void requireReadPermission() {
        JwtUserPrincipal principal = permissions.currentPrincipal();
        if (principal.permissions().contains("external:rule:edit")
            || principal.permissions().contains("external:rule:publish")) {
            return;
        }
        permissions.require("external:rule:edit");
    }

    @Transactional
    ExternalRuleVersion createDraft(ExternalRuleDraftCommand command) {
        permissions.require("external:rule:edit");
        JwtUserPrincipal principal = permissions.currentPrincipal();
        lockForEnabledTenant(principal.tenantCode());
        ExternalDocumentTypeService.DocumentTypeOption documentType = requireVoucherSourceType(
            principal.tenantCode(), command.documentType()
        );
        validateGroupByFields(documentType, command.entries());
        long stableRuleId = command.stableRuleId() == null || command.stableRuleId() <= 0
            ? rules.nextStableRuleId(principal.tenantCode())
            : command.stableRuleId();
        List<ExternalMappingEntry> entries = pinSubjects(
            principal.tenantCode(), command.effectiveFrom().getYear(), command.entries()
        );
        ExternalRuleVersion created = rules.createDraft(
            principal.tenantCode(), stableRuleId, command.sourceCode(), command.documentType(),
            command.effectiveFrom(), command.effectiveTo(), command.priority(),
            command.conditions(), entries, principal.userId()
        );
        auditService.record(principal.tenantCode(), "创建外部映射规则草稿", "外部系统接入",
            Long.toString(created.versionId()), null, created);
        return created;
    }

    @Transactional
    ExternalRuleVersion publish(long versionId) {
        permissions.require("external:rule:publish");
        JwtUserPrincipal principal = permissions.currentPrincipal();
        lockForEnabledTenant(principal.tenantCode());
        ExternalRuleVersion draft = requireTenant(versionId, principal.tenantCode());
        validateGroupByForRule(draft);
        ExternalRuleVersion published = rules.publish(versionId, principal.userId());
        auditService.record(principal.tenantCode(), "发布外部映射规则", "外部系统接入",
            Long.toString(versionId), "DRAFT", "PUBLISHED");
        return published;
    }

    @Transactional
    ExternalRuleVersion updateDraft(long versionId, ExternalRuleDraftCommand command) {
        permissions.require("external:rule:edit");
        JwtUserPrincipal principal = permissions.currentPrincipal();
        lockForEnabledTenant(principal.tenantCode());
        ExternalRuleVersion current = requireTenant(versionId, principal.tenantCode());
        if (command == null) throw new IllegalArgumentException("规则草稿不能为空");
        if (command.effectiveFrom() == null) throw new IllegalArgumentException("规则生效区间不合法");
        ExternalDocumentTypeService.DocumentTypeOption documentType = requireVoucherSourceType(
            principal.tenantCode(), command.documentType()
        );
        validateGroupByFields(documentType, command.entries());
        List<ExternalMappingEntry> entries = pinSubjects(
            principal.tenantCode(), command.effectiveFrom().getYear(), command.entries()
        );
        ExternalRuleVersion updated = rules.updateDraft(
            versionId, command.sourceCode(), command.documentType(), command.effectiveFrom(), command.effectiveTo(),
            command.priority(), command.conditions(), entries, principal.userId()
        );
        auditService.record(principal.tenantCode(), "修改外部映射规则草稿", "外部系统接入",
            Long.toString(versionId), current, updated);
        return updated;
    }

    @Transactional
    void deleteDraft(long versionId) {
        permissions.require("external:rule:edit");
        JwtUserPrincipal principal = permissions.currentPrincipal();
        lockForEnabledTenant(principal.tenantCode());
        ExternalRuleVersion current = requireTenant(versionId, principal.tenantCode());
        rules.deleteDraft(versionId);
        auditService.record(principal.tenantCode(), "删除外部映射规则草稿", "外部系统接入",
            Long.toString(versionId), current, null);
    }

    @Transactional
    ExternalRuleVersion retire(long versionId) {
        permissions.require("external:rule:publish");
        JwtUserPrincipal principal = permissions.currentPrincipal();
        lockForEnabledTenant(principal.tenantCode());
        requireTenant(versionId, principal.tenantCode());
        ExternalRuleVersion retired = rules.retire(versionId);
        auditService.record(principal.tenantCode(), "停用外部映射规则", "外部系统接入",
            Long.toString(versionId), "PUBLISHED", "RETIRED");
        return retired;
    }

    @Transactional
    ExternalRuleVersion copy(long versionId) {
        permissions.require("external:rule:edit");
        JwtUserPrincipal principal = permissions.currentPrincipal();
        lockForEnabledTenant(principal.tenantCode());
        ExternalRuleVersion source = requireTenant(versionId, principal.tenantCode());
        ExternalRuleVersion copied = rules.copyAsDraft(versionId, principal.userId());
        auditService.record(principal.tenantCode(), "创建外部映射规则新版本", "外部系统接入",
            Long.toString(copied.versionId()), source, copied);
        return copied;
    }

    @Transactional
    ExternalRuleSimulationResult simulate(long versionId, ExternalRuleSimulationCommand command) {
        permissions.require("external:rule:edit");
        JwtUserPrincipal principal = permissions.currentPrincipal();
        lockForEnabledTenant(principal.tenantCode());
        ExternalRuleVersion version = requireTenant(
            versionId, principal.tenantCode()
        );
        ExternalDocumentTypeService.DocumentTypeOption documentType = requireVoucherSourceType(
            version.tenantCode(), version.documentType()
        );
        validateGroupByFields(documentType, version.entries());
        validateLineDetails(documentType, command.details());
        ExternalRuleSimulationResult result = simulator.simulate(version, new ExternalRuleSample(
            command.amount(), command.taxAmount(), command.details()
        ));
        if (version.status() == ExternalRuleStatus.DRAFT) {
            rules.recordSimulation(versionId, result);
        }
        return result;
    }

    private ExternalRuleVersion requireTenant(long versionId, String tenantCode) {
        ExternalRuleVersion version = rules.find(versionId)
            .orElseThrow(() -> new IllegalArgumentException("规则版本不存在"));
        if (!version.tenantCode().equals(tenantCode)) {
            throw new IllegalArgumentException("不能操作其他企业的规则版本");
        }
        return version;
    }

    private ExternalDocumentTypeService.DocumentTypeOption requireVoucherSourceType(
        String tenantCode, String documentType
    ) {
        if (documentType == null || documentType.isBlank()) {
            throw new IllegalArgumentException("单据类型不能为空");
        }
        List<ExternalDocumentTypeService.DocumentTypeOption> matching = documentTypes.list(tenantCode).stream()
            .filter(option -> option.code().equals(documentType))
            .toList();
        if (matching.isEmpty()) {
            throw new IllegalArgumentException("单据类型不存在");
        }
        ExternalDocumentTypeService.DocumentTypeOption published = matching.stream()
            .filter(option -> "PUBLISHED".equals(option.status()))
            .max(java.util.Comparator.comparingInt(ExternalDocumentTypeService.DocumentTypeOption::schemaVersion))
            .orElseThrow(() -> new IllegalArgumentException("单据类型尚未发布，不能配置制证规则"));
        if ("REFERENCE_ONLY".equals(published.accountingImpact())) {
            throw new IllegalArgumentException("仅业务参考单据类型不能配置制证规则");
        }
        return published;
    }

    private void validateGroupByForRule(ExternalRuleVersion rule) {
        if (!containsGroupByItem(rule.entries())) return;
        ExternalDocumentTypeService.DocumentTypeOption documentType = requireVoucherSourceType(
            rule.tenantCode(), rule.documentType()
        );
        validateGroupByFields(documentType, rule.entries());
    }

    private void validateGroupByFields(
        ExternalDocumentTypeService.DocumentTypeOption documentType,
        List<ExternalMappingEntry> entries
    ) {
        if (!containsGroupByItem(entries)) return;
        if (documentType == null) throw new IllegalArgumentException("单据类型不存在");
        for (ExternalMappingEntry entry : entries) {
            if (ExternalRuleAggregation.from(entry.aggregation()) != ExternalRuleAggregation.GROUP_BY_ITEM) {
                continue;
            }
            String groupBy = normalizeGroupBy(entry.groupBy());
            if ("item_code".equals(groupBy) || "item_name".equals(groupBy)) continue;
            boolean registeredLineField = documentType.fields().stream()
                .anyMatch(field -> field.scope() == ExternalDocumentFieldScope.LINE
                    && field.name().equals(groupBy));
            if (!registeredLineField) {
                throw new IllegalArgumentException("分组字段必须是已登记的明细字段: " + groupBy);
            }
        }
    }

    private void validateLineDetails(
        ExternalDocumentTypeService.DocumentTypeOption documentType,
        List<ExternalDocumentDetail> details
    ) {
        ExternalDocumentTypeDefinition definition = new ExternalDocumentTypeDefinition(
            documentType.code(), documentType.schemaVersion(), "SYSTEM".equals(documentType.sourceKind()),
            documentType.fields(), documentType.name(), documentType.accountingImpact()
        );
        new ExternalDocumentSchemaValidator().validateDetails(definition, details);
    }

    private boolean containsGroupByItem(List<ExternalMappingEntry> entries) {
        return entries != null && entries.stream()
            .anyMatch(entry -> ExternalRuleAggregation.from(entry.aggregation()) == ExternalRuleAggregation.GROUP_BY_ITEM);
    }

    private String normalizeGroupBy(String groupBy) {
        if (groupBy == null || groupBy.isBlank()) {
            throw new IllegalArgumentException("按分组聚合必须指定明细字段");
        }
        return switch (groupBy.trim()) {
            case "itemCode" -> "item_code";
            case "itemName" -> "item_name";
            default -> groupBy.trim();
        };
    }

    private List<ExternalMappingEntry> pinSubjects(
        String tenantCode,
        int year,
        List<ExternalMappingEntry> entries
    ) {
        if (entries == null) return List.of();
        return entries.stream().map(entry -> {
            var subject = subjects.validate(tenantCode, year, entry.subjectCode());
            return new ExternalMappingEntry(
                entry.sequence(), entry.subjectCode(), entry.direction(), entry.amountSource(),
                entry.fixedAmount(), entry.summaryTemplate(), subject.versionCode(),
                entry.aggregation(), entry.groupBy()
            );
        }).toList();
    }

    private void lockForEnabledTenant(String tenantCode) {
        if (lifecycleWriteGuard != null) {
            lifecycleWriteGuard.lockForEnabledTenant(tenantCode);
        }
    }
}
