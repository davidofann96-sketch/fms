package com.fms.external;

import com.fms.audit.AuditService;
import com.fms.common.exception.BusinessException;
import com.fms.security.PermissionService;
import com.fms.tenant.TenantLifecycleWriteGuard;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class ExternalUnknownCodePolicyService {
    static final String BLOCK = "BLOCK";
    @Deprecated(forRemoval = true)
    static final String AUTO_CREATE = "AUTO_CREATE";
    private static final List<String> DIMENSIONS = List.of("supplier", "customer", "department", "employee", "CUSTOM1", "CUSTOM2", "CUSTOM3");
    private final ExternalUnknownCodePolicyRepository repository;
    private final PermissionService permissions;
    private final AuditService auditService;
    private final TenantLifecycleWriteGuard lifecycleWriteGuard;

    ExternalUnknownCodePolicyService(ExternalUnknownCodePolicyRepository repository, PermissionService permissions, AuditService auditService) {
        this(repository, permissions, auditService, null);
    }

    @Autowired
    ExternalUnknownCodePolicyService(
        ExternalUnknownCodePolicyRepository repository,
        PermissionService permissions,
        AuditService auditService,
        TenantLifecycleWriteGuard lifecycleWriteGuard
    ) {
        this.repository = repository;
        this.permissions = permissions;
        this.auditService = auditService;
        this.lifecycleWriteGuard = lifecycleWriteGuard;
    }

    @Transactional
    List<ExternalUnknownCodePolicy> list() {
        permissions.require("external:mapping:manage");
        String tenantCode = permissions.currentPrincipal().tenantCode();
        lockForEnabledTenant(tenantCode);
        ensureDefaults(tenantCode);
        return repository.findByTenant(tenantCode).stream().sorted(Comparator.comparingInt(item -> DIMENSIONS.indexOf(item.dimensionType()))).toList();
    }

    @Transactional
    List<ExternalUnknownCodePolicy> save(List<ExternalUnknownCodePolicyCommand> commands) {
        permissions.require("external:mapping:manage");
        String tenantCode = permissions.currentPrincipal().tenantCode();
        lockForEnabledTenant(tenantCode);
        if (commands == null || commands.size() != DIMENSIONS.size() || commands.stream().anyMatch(command -> command == null)) {
            throw new BusinessException(4840, "未知编码配置必须完整提交七类维度", HttpStatus.BAD_REQUEST);
        }
        Set<String> dimensions = new LinkedHashSet<>();
        for (ExternalUnknownCodePolicyCommand command : commands) {
            String dimension = normalize(command.dimensionType());
            String mode = normalizeMode(command.mode());
            if (!DIMENSIONS.contains(dimension) || !dimensions.add(dimension)) throw new BusinessException(4841, "未知编码维度配置重复或不支持", HttpStatus.BAD_REQUEST);
            ExternalUnknownCodePolicy current = repository.findByTenantAndDimension(tenantCode, dimension).orElse(null);
            repository.save(new ExternalUnknownCodePolicy(current == null ? repository.nextId() : current.policyId(), tenantCode, dimension, mode, LocalDateTime.now()));
        }
        auditService.record(tenantCode, "保存未知编码处理配置", "外部系统接入", tenantCode, null, "维度配置=" + dimensions.size());
        return list();
    }

    boolean shouldAutoCreate(String tenantCode, String dimensionType) {
        return false;
    }

    private void ensureDefaults(String tenantCode) {
        List<ExternalUnknownCodePolicy> current = repository.findByTenant(tenantCode);
        for (String dimension : DIMENSIONS) if (current.stream().noneMatch(item -> item.dimensionType().equals(dimension))) {
            repository.save(new ExternalUnknownCodePolicy(repository.nextId(), tenantCode, dimension, BLOCK, LocalDateTime.now()));
        }
    }

    private void lockForEnabledTenant(String tenantCode) {
        if (lifecycleWriteGuard != null) {
            lifecycleWriteGuard.lockForEnabledTenant(tenantCode);
        }
    }
    private String normalize(String value) {
        if (value == null) return "";
        String normalized = value.trim();
        return normalized.matches("CUSTOM[123]") ? normalized : normalized.toLowerCase();
    }
    private String normalizeMode(String value) {
        String mode = value == null ? "" : value.trim().toUpperCase();
        if (AUTO_CREATE.equals(mode)) {
            throw new BusinessException(4842, "外部推送不得自动创建主数据，只能阻止并生成映射建议", HttpStatus.BAD_REQUEST);
        }
        if (!BLOCK.equals(mode)) {
            throw new BusinessException(4842, "未知编码处理方式不支持", HttpStatus.BAD_REQUEST);
        }
        return mode;
    }
}
