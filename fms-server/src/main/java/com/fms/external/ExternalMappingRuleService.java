package com.fms.external;

import com.fms.audit.AuditService;
import com.fms.common.exception.BusinessException;
import com.fms.security.PermissionService;
import com.fms.tenant.TenantLifecycleWriteGuard;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class ExternalMappingRuleService {
    private final ExternalMappingRuleRepository repository;
    private final PermissionService permissions;
    private final AuditService auditService;
    private final ExternalSubjectGuard subjectGuard;
    private final TenantLifecycleWriteGuard lifecycleWriteGuard;
    private final ExternalMappingRuleResolver ruleResolver = new ExternalMappingRuleResolver();

    ExternalMappingRuleService(
        ExternalMappingRuleRepository repository, PermissionService permissions, AuditService auditService, ExternalSubjectGuard subjectGuard
    ) {
        this(repository, permissions, auditService, subjectGuard, null);
    }

    @Autowired
    ExternalMappingRuleService(
        ExternalMappingRuleRepository repository, PermissionService permissions, AuditService auditService,
        ExternalSubjectGuard subjectGuard, TenantLifecycleWriteGuard lifecycleWriteGuard
    ) {
        this.repository = repository;
        this.permissions = permissions;
        this.auditService = auditService;
        this.subjectGuard = subjectGuard;
        this.lifecycleWriteGuard = lifecycleWriteGuard;
    }

    @Transactional
    ExternalMappingRule create(ExternalMappingRuleCommand command) {
        permissions.require("external:mapping:manage");
        String tenantCode = permissions.currentPrincipal().tenantCode();
        lockForEnabledTenant(tenantCode);
        if (repository.findByTenant(tenantCode).stream().anyMatch(rule -> rule.ruleName().equals(command.ruleName()))) {
            throw new BusinessException(4812, "映射规则名称已存在", HttpStatus.CONFLICT);
        }
        List<ExternalMappingEntry> entries = validateAndPinEntries(tenantCode, command);
        ExternalMappingRule rule = new ExternalMappingRule(repository.nextId(), tenantCode, command.documentType(), command.ruleName(),
            command.voucherType(), command.accountingYear(), command.priority(), command.enabled(), entries);
        rule.validate();
        ExternalMappingRule saved = repository.save(rule);
        auditService.record(tenantCode, "创建外部凭证映射规则", "外部系统接入", Long.toString(saved.ruleId()), null, saved.ruleName());
        return saved;
    }

    List<ExternalMappingRule> list() {
        permissions.require("external:mapping:manage");
        return repository.findByTenant(permissions.currentPrincipal().tenantCode());
    }

    @Transactional
    ExternalMappingRule update(long ruleId, ExternalMappingRuleCommand command) {
        permissions.require("external:mapping:manage");
        String tenantCode = permissions.currentPrincipal().tenantCode();
        lockForEnabledTenant(tenantCode);
        ExternalMappingRule current = requireCurrentTenant(ruleId, tenantCode);
        if (repository.findByTenant(current.tenantCode()).stream()
            .anyMatch(rule -> rule.ruleId() != ruleId && rule.ruleName().equals(command.ruleName()))) {
            throw new BusinessException(4812, "映射规则名称已存在", HttpStatus.CONFLICT);
        }
        List<ExternalMappingEntry> entries = validateAndPinEntries(current.tenantCode(), command);
        ExternalMappingRule updated = new ExternalMappingRule(ruleId, current.tenantCode(), command.documentType(), command.ruleName(),
            command.voucherType(), command.accountingYear(), command.priority(), command.enabled(), entries);
        updated.validate();
        ExternalMappingRule saved = repository.save(updated);
        auditService.record(saved.tenantCode(), "修改外部凭证映射规则", "外部系统接入", Long.toString(saved.ruleId()), current.ruleName(), saved.ruleName());
        return saved;
    }

    @Transactional
    ExternalMappingRule setEnabled(long ruleId, boolean enabled) {
        permissions.require("external:mapping:manage");
        String tenantCode = permissions.currentPrincipal().tenantCode();
        lockForEnabledTenant(tenantCode);
        ExternalMappingRule current = requireCurrentTenant(ruleId, tenantCode);
        ExternalMappingRule saved = repository.save(new ExternalMappingRule(current.ruleId(), current.tenantCode(), current.documentType(), current.ruleName(),
            current.voucherType(), current.accountingYear(), current.priority(), enabled, current.entries()));
        auditService.record(saved.tenantCode(), enabled ? "启用外部凭证映射规则" : "停用外部凭证映射规则", "外部系统接入",
            Long.toString(saved.ruleId()), "状态=" + current.enabled(), "状态=" + saved.enabled());
        return saved;
    }

    @Transactional
    void delete(long ruleId) {
        permissions.require("external:mapping:manage");
        String tenantCode = permissions.currentPrincipal().tenantCode();
        lockForEnabledTenant(tenantCode);
        ExternalMappingRule current = requireCurrentTenant(ruleId, tenantCode);
        // P6 尚未产生引用映射规则的外部凭证草稿；P6-11 接入后须在此处增加引用校验。
        repository.delete(ruleId);
        auditService.record(current.tenantCode(), "删除外部凭证映射规则", "外部系统接入",
            Long.toString(current.ruleId()), current.ruleName(), null);
    }

    ExternalMappingRule resolveEnabledForExternal(String tenantCode, String documentType, int accountingYear) {
        return ruleResolver.resolve(repository.findByTenant(tenantCode), documentType, accountingYear);
    }

    private List<ExternalMappingEntry> validateAndPinEntries(String tenantCode, ExternalMappingRuleCommand command) {
        if (command.accountingYear() < 2000 || command.accountingYear() > 2100) {
            throw new BusinessException(4814, "映射规则会计年度不合法", HttpStatus.BAD_REQUEST);
        }
        if (command.priority() < 0) {
            throw new BusinessException(4815, "映射规则优先级不能小于 0", HttpStatus.BAD_REQUEST);
        }
        // 系统企业维护的是可被企业引用的规则模板，尚未绑定到某一企业的科目版本；
        // 企业副本保存时必须按其会计年度验证末级启用科目。
        if (!"system".equals(tenantCode) && command.entries() != null) {
            return command.entries().stream().map(entry -> {
                var subject = subjectGuard.validate(tenantCode, command.accountingYear(), entry.subjectCode());
                return new ExternalMappingEntry(entry.sequence(), entry.subjectCode(), entry.direction(), entry.amountSource(),
                    entry.fixedAmount(), entry.summaryTemplate(), subject.versionCode(), entry.aggregation(), entry.groupBy());
            }).toList();
        }
        return command.entries();
    }

    private ExternalMappingRule requireCurrentTenant(long ruleId, String tenantCode) {
        ExternalMappingRule rule = repository.findById(ruleId)
            .orElseThrow(() -> new BusinessException(4811, "映射规则不存在", HttpStatus.NOT_FOUND));
        if (!rule.tenantCode().equals(tenantCode)) {
            throw new BusinessException(4813, "不能操作其他企业的映射规则", HttpStatus.FORBIDDEN);
        }
        return rule;
    }

    private void lockForEnabledTenant(String tenantCode) {
        if (lifecycleWriteGuard != null) {
            lifecycleWriteGuard.lockForEnabledTenant(tenantCode);
        }
    }
}
