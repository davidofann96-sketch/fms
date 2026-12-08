package com.fms.initialbalance;

import com.fms.common.api.ApiResponse;
import com.fms.common.context.RequestContextHolder;
import com.fms.security.PermissionService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1/initial-balances")
public class InitialBalanceController {
    private final InitialBalanceService service;
    private final PermissionService permissionService;

    public InitialBalanceController(InitialBalanceService service, PermissionService permissionService) {
        this.service = service;
        this.permissionService = permissionService;
    }

    @GetMapping
    public ApiResponse<InitialBalanceListResponse> list(
        @RequestParam String tenantCode,
        @RequestParam int year,
        @RequestParam(required = false) String category,
        @RequestParam(required = false) String keyword,
        @RequestParam(required = false) String auxiliaryStatus
    ) {
        permissionService.require("balance:view");
        return ApiResponse.success(service.list(tenantCode, year, category, keyword, auxiliaryStatus), requestId());
    }

    @PutMapping("/{subjectCode}")
    public ApiResponse<InitialBalanceRowResponse> save(
        @PathVariable String subjectCode,
        @Valid @RequestBody InitialBalanceSaveRequest request
    ) {
        permissionService.require("balance:manage");
        return ApiResponse.success(service.save(subjectCode, request), requestId());
    }

    @DeleteMapping("/{subjectCode}")
    public ApiResponse<Void> delete(
        @PathVariable String subjectCode,
        @RequestParam String tenantCode,
        @RequestParam int year
    ) {
        permissionService.require("balance:manage");
        service.delete(tenantCode, year, subjectCode);
        return ApiResponse.success(null, requestId());
    }

    @GetMapping("/template")
    public ApiResponse<InitialBalanceExportResponse> template(@RequestParam String format) {
        permissionService.require("balance:import");
        return ApiResponse.success(service.template(format), requestId());
    }

    @PostMapping(value = "/import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<InitialBalanceImportResult> importFile(
        @RequestParam String tenantCode,
        @RequestParam int year,
        @RequestParam MultipartFile file
    ) throws java.io.IOException {
        permissionService.require("balance:import");
        String fileName = file.getOriginalFilename() == null ? "" : file.getOriginalFilename().toLowerCase();
        InitialBalanceImportResult result = fileName.endsWith(".xlsx")
            ? service.importExcel(tenantCode, year, file.getBytes())
            : service.importCsv(tenantCode, year, file.getBytes());
        return ApiResponse.success(result, requestId());
    }

    @PostMapping("/paste-csv")
    public ApiResponse<InitialBalanceImportResult> pasteCsv(@Valid @RequestBody InitialBalancePasteRequest request) {
        permissionService.require("balance:import");
        return ApiResponse.success(service.pasteCsv(request), requestId());
    }

    @PostMapping("/export")
    public ApiResponse<InitialBalanceExportResponse> export(@Valid @RequestBody InitialBalanceExportRequest request) {
        permissionService.require("balance:export");
        return ApiResponse.success(
            service.export(request.tenantCode(), request.year(), request.format(), request.category(), request.keyword(), request.auxiliaryStatus()),
            requestId()
        );
    }

    @GetMapping("/trial")
    public ApiResponse<InitialBalanceTrialResponse> trial(
        @RequestParam String tenantCode,
        @RequestParam int year
    ) {
        permissionService.require("balance:view");
        return ApiResponse.success(service.trial(tenantCode, year), requestId());
    }

    @PostMapping("/seal")
    public ApiResponse<InitialBalanceSealStatusResponse> seal(@Valid @RequestBody InitialBalanceYearRequest request) {
        permissionService.require("balance:seal");
        return ApiResponse.success(service.seal(request.tenantCode(), request.year()), requestId());
    }

    @PostMapping("/unseal")
    public ApiResponse<InitialBalanceSealStatusResponse> unseal(@Valid @RequestBody InitialBalanceYearRequest request) {
        permissionService.require("balance:seal");
        return ApiResponse.success(service.unseal(request.tenantCode(), request.year()), requestId());
    }

    @PostMapping("/clear")
    public ApiResponse<Void> clear(@Valid @RequestBody InitialBalanceYearRequest request) {
        permissionService.require("balance:manage");
        service.clearTenantYear(request.tenantCode(), request.year());
        return ApiResponse.success(null, requestId());
    }

    private String requestId() {
        return RequestContextHolder.get() == null ? "" : RequestContextHolder.get().requestId();
    }
}
