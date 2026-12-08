package com.fms.audit;

import com.fms.common.api.ApiResponse;
import com.fms.common.context.RequestContextHolder;
import com.fms.voucher.VoucherFileResponse;
import java.time.LocalDateTime;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/audit-logs")
public class AuditLogController {
    private final AuditService auditService;

    public AuditLogController(AuditService auditService) {
        this.auditService = auditService;
    }

    @GetMapping
    public ApiResponse<AuditLogView.Page> list(@RequestParam org.springframework.util.MultiValueMap<String,String> parameters) {
        return ApiResponse.success(auditService.page(AuditLogView.request(parameters)), requestId());
    }

    @GetMapping("/{eventRef}")
    public ApiResponse<?> detail(@PathVariable String eventRef,@RequestParam org.springframework.util.MultiValueMap<String,String> query) {
        if (!query.isEmpty()) throw AuditLogView.invalid();
        if (eventRef.matches("[0-9]{1,19}")) {
            try { return ApiResponse.success(auditService.detailCurrentTenant(Long.parseLong(eventRef)), requestId()); }
            catch (NumberFormatException invalid) { /* 按正式定位值错误处理。 */ }
        }
        return ApiResponse.success(auditService.detailView(eventRef), requestId());
    }

    @PostMapping("/export")
    public ApiResponse<VoucherFileResponse> export(
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime from,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime to,
        @RequestParam(required = false) String operator,
        @RequestParam(required = false) String module,
        @RequestParam(required = false) String action,
        @RequestParam(required = false) String keyword
    ) {
        return ApiResponse.success(
            auditService.exportCurrentTenant(new AuditLogQuery(from, to, operator, module, action, keyword)), requestId()
        );
    }

    private String requestId() {
        return RequestContextHolder.get() == null ? "" : RequestContextHolder.get().requestId();
    }
}
