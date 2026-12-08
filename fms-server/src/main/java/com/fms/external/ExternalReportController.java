package com.fms.external;

import com.fms.common.api.ApiResponse;
import com.fms.common.context.RequestContextHolder;
import java.util.Optional;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/external/v1/report")
public class ExternalReportController {
    private final ExternalReportService service;

    public ExternalReportController(ExternalReportService service) {
        this.service = service;
    }

    @GetMapping("/trial-balance")
    public ApiResponse<?> trialBalance(
        @RequestParam("period_start") String periodStart,
        @RequestParam("period_end") String periodEnd,
        @RequestParam(required = false, name = "subject_codes") String subjectCodes,
        @RequestParam(required = false, name = "dimension_filter") String dimensionFilter,
        @RequestParam(defaultValue = "json") String format
    ) {
        return success(service.trialBalance(principal(), periodStart, periodEnd, subjectCodes, dimensionFilter, format));
    }

    @GetMapping("/general-ledger")
    public ApiResponse<?> generalLedger(
        @RequestParam("period_start") String periodStart,
        @RequestParam("period_end") String periodEnd,
        @RequestParam(required = false, name = "subject_codes") String subjectCodes,
        @RequestParam(required = false, name = "dimension_filter") String dimensionFilter,
        @RequestParam(defaultValue = "json") String format
    ) {
        return success(service.generalLedger(principal(), periodStart, periodEnd, subjectCodes, dimensionFilter, format));
    }

    @GetMapping("/balance-sheet")
    public ApiResponse<?> balanceSheet(@RequestParam("period_start") String periodStart, @RequestParam("period_end") String periodEnd,
                                       @RequestParam(defaultValue = "json") String format) {
        return success(service.financialReport(principal(), "balance-sheet", periodStart, periodEnd, format));
    }

    @GetMapping("/income-statement")
    public ApiResponse<?> incomeStatement(@RequestParam("period_start") String periodStart, @RequestParam("period_end") String periodEnd,
                                          @RequestParam(defaultValue = "json") String format) {
        return success(service.financialReport(principal(), "income-statement", periodStart, periodEnd, format));
    }

    @GetMapping("/cash-flow")
    public ApiResponse<?> cashFlow(@RequestParam("period_start") String periodStart, @RequestParam("period_end") String periodEnd,
                                   @RequestParam(defaultValue = "json") String format) {
        return success(service.financialReport(principal(), "cash-flow", periodStart, periodEnd, format));
    }

    private ExternalApiPrincipal principal() {
        Object value = Optional.ofNullable(SecurityContextHolder.getContext().getAuthentication()).map(authentication -> authentication.getPrincipal()).orElse(null);
        if (value instanceof ExternalApiPrincipal principal) return principal;
        throw new com.fms.common.exception.BusinessException(4801, "外部接口鉴权失败", org.springframework.http.HttpStatus.UNAUTHORIZED);
    }

    private ApiResponse<?> success(Object data) {
        return ApiResponse.success(data, RequestContextHolder.get() == null ? "" : RequestContextHolder.get().requestId());
    }
}
