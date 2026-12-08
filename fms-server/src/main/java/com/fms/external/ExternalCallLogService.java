package com.fms.external;

import com.fms.audit.AuditService;
import com.fms.common.exception.BusinessException;
import com.fms.security.PermissionService;
import com.fms.tenant.TenantLifecycleWriteGuard;
import com.fms.voucher.VoucherFileResponse;
import com.fms.voucher.VoucherXlsxSupport;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class ExternalCallLogService {
    private final ExternalCallLogRepository repository;
    private final PermissionService permissions;
    private final AuditService auditService;
    private final TenantLifecycleWriteGuard lifecycleWriteGuard;

    ExternalCallLogService(ExternalCallLogRepository repository, PermissionService permissions) {
        this(repository, permissions, null, null);
    }

    @Autowired
    ExternalCallLogService(
        ExternalCallLogRepository repository,
        PermissionService permissions,
        AuditService auditService,
        TenantLifecycleWriteGuard lifecycleWriteGuard
    ) {
        this.repository = repository;
        this.permissions = permissions;
        this.auditService = auditService;
        this.lifecycleWriteGuard = lifecycleWriteGuard;
    }

    /**
     * 保存外部请求结束时的调用日志及其对应审计。两者必须在同一事务中完成，
     * 且生命周期共享锁必须先于任何持久化副作用取得。
     */
    @Transactional
    void recordWithAudit(
        String tenantCode,
        String source,
        String callType,
        String path,
        String requestInfo,
        int httpStatus,
        String failureReason
    ) {
        if (lifecycleWriteGuard != null) {
            lifecycleWriteGuard.lockForEnabledTenant(tenantCode);
        }
        recordInternal(tenantCode, source, callType, path, requestInfo, httpStatus, failureReason);
        if (auditService != null) {
            auditService.record(
                tenantCode,
                "外部接口调用",
                "外部系统接入",
                path,
                redact(requestInfo),
                "HTTP=" + httpStatus
            );
        }
    }

    /**
     * 保留脱离 Spring 的历史单元测试写入辅助；HTTP 请求尾部必须调用 recordWithAudit。
     */
    void record(String tenantCode, String source, String callType, String path, String requestInfo, int httpStatus, String failureReason) {
        recordInternal(tenantCode, source, callType, path, requestInfo, httpStatus, failureReason);
    }

    private void recordInternal(
        String tenantCode,
        String source,
        String callType,
        String path,
        String requestInfo,
        int httpStatus,
        String failureReason
    ) {
        repository.save(new ExternalCallLog(repository.nextId(), tenantCode, source, callType, redact(path),
            redact(requestInfo), httpStatus, redact(failureReason), LocalDateTime.now()));
    }

    List<ExternalCallLog> list(String source, String callType, Boolean success) {
        return filtered(source, callType, success, null, null);
    }

    ExternalCallLogPage listPage(String source, String callType, Boolean success,
                                 LocalDateTime startTime, LocalDateTime endTime,
                                 int page, int pageSize) {
        if (page < 1 || pageSize < 1 || pageSize > 100) {
            throw new BusinessException(4860, "分页参数不合法，页码必须大于 0，页大小必须在 1 到 100 之间", HttpStatus.BAD_REQUEST);
        }
        if (startTime != null && endTime != null && startTime.isAfter(endTime)) {
            throw new BusinessException(4861, "调用时间范围的开始时间不能晚于结束时间", HttpStatus.BAD_REQUEST);
        }
        List<ExternalCallLog> filtered = filtered(source, callType, success, startTime, endTime);
        int from = Math.min((page - 1) * pageSize, filtered.size());
        int to = Math.min(from + pageSize, filtered.size());
        return new ExternalCallLogPage(filtered.subList(from, to), filtered.size(), page, pageSize);
    }

    private List<ExternalCallLog> filtered(String source, String callType, Boolean success,
                                           LocalDateTime startTime, LocalDateTime endTime) {
        if (!permissions.currentPrincipal().permissions().contains("external:log:view")) {
            throw new BusinessException(3001, "无操作权限", HttpStatus.FORBIDDEN);
        }
        return repository.findByTenant(permissions.currentPrincipal().tenantCode()).stream()
            .filter(log -> source == null || source.isBlank() || log.source().equals(source))
            .filter(log -> matchesCallType(log.callType(), callType))
            .filter(log -> success == null || (log.httpStatus() < 400) == success)
            .filter(log -> startTime == null || !log.createTime().isBefore(startTime))
            .filter(log -> endTime == null || !log.createTime().isAfter(endTime))
            .sorted(Comparator.comparing(ExternalCallLog::createTime).reversed())
            .toList();
    }

    VoucherFileResponse export(String source, String callType, Boolean success,
                               LocalDateTime startTime, LocalDateTime endTime) {
        permissions.require("external:log:export");
        List<List<String>> rows = new java.util.ArrayList<>();
        rows.add(List.of("调用时间", "来源系统", "调用类型", "路径", "请求摘要", "HTTP结果", "失败原因"));
        for (ExternalCallLog log : filtered(source, callType, success, startTime, endTime)) rows.add(List.of(log.createTime().toString(), log.source(), log.callType(), log.path(), log.requestInfo(), Integer.toString(log.httpStatus()), log.failureReason()));
        return new VoucherFileResponse("external-call-logs.xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", VoucherXlsxSupport.toBase64Workbook(rows));
    }

    VoucherFileResponse export(String source, String callType, Boolean success) {
        return export(source, callType, success, null, null);
    }

    private String redact(String value) {
        if (value == null) return "";
        String safe = value.replaceAll("(?i)Bearer\\s+[^;,\\s}]+", "Bearer [REDACTED]");
        safe = safe.replaceAll(
            "(?i)(authorization|x-signature|signature|token|secret|signingkey|credential|password)(\\s*[=:]\\s*)([^;,\\r\\n}]*)",
            "$1$2[REDACTED]"
        );
        return safe.length() <= 512 ? safe : safe.substring(0, 512);
    }

    private boolean matchesCallType(String storedType, String requestedType) {
        if (requestedType == null || requestedType.isBlank()) return true;
        String normalized = switch (requestedType.trim()) {
            case "DOCUMENT_PUSH" -> "单据推送";
            case "DATA_QUERY" -> "数据查询";
            default -> requestedType.trim();
        };
        return storedType.equals(requestedType.trim()) || storedType.equals(normalized);
    }
}
