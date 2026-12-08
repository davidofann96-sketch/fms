package com.fms.tenant;

import com.fms.common.api.ApiResponse;
import com.fms.common.context.RequestContextHolder;
import com.fms.voucher.VoucherFileResponse;
import jakarta.validation.Valid;
import com.fms.common.exception.BusinessException;
import java.util.List;
import java.util.function.Supplier;
import org.springframework.http.HttpStatus;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/tenants")
public class TenantController {
    private final TenantService tenantService;
    private final TenantArchiveService tenantArchiveService;
    private final TenantAccessPolicy accessPolicy;
    private final TenantQueryService tenantQueryService;
    private TenantManualInitializationService manualInitialization;

    public TenantController(TenantService tenantService, TenantArchiveService tenantArchiveService, TenantAccessPolicy accessPolicy, TenantQueryService tenantQueryService) {
        this.tenantService = tenantService;
        this.tenantArchiveService = tenantArchiveService;
        this.accessPolicy = accessPolicy;
        this.tenantQueryService = tenantQueryService;
    }

    @Autowired
    void bindManualInitialization(TenantManualInitializationService manualInitialization) {
        this.manualInitialization = manualInitialization;
    }

    @GetMapping
    public ResponseEntity<ApiResponse<TenantQueryModels.TenantListPage>> list(
        @RequestParam(name = "keyword", required = false) String keyword,
        @RequestParam(name = "status", required = false) String status,
        @RequestParam(name = "page", required = false) String page,
        @RequestParam(name = "pageSize", required = false) String pageSize
    ) {
        return query(() -> tenantQueryService.list(new TenantQueryModels.PageFilter(
            keyword, status, queryInteger(page), queryInteger(pageSize))));
    }

    @GetMapping("/self/summary")
    public ResponseEntity<ApiResponse<TenantQueryModels.SelfSummary>> selfSummary() {
        return query(tenantQueryService::selfSummary);
    }

    @GetMapping("/initialization-packages")
    public ResponseEntity<ApiResponse<List<TenantInitializationPackages.Option>>> initializationPackages(
        @RequestParam(name = "accountingStandard", required = false) String standard,
        @RequestParam(name = "initializationMode", required = false) String mode,
        @RequestParam(name = "bookStartFiscalYear", required = false) String bookStartFiscalYear
    ) {
        return query(() -> tenantService.initializationPackages(standard, mode, bookStartFiscalYear));
    }

    @GetMapping("/self/summary-access")
    public ResponseEntity<ApiResponse<TenantQueryModels.SelfSummaryAccess>> selfSummaryAccess() {
        return query(tenantQueryService::selfSummaryAccess);
    }

    @GetMapping("/{tenantCode}/theme")
    public ResponseEntity<ApiResponse<TenantThemeAppearance>> theme(@PathVariable String tenantCode) {
        try {
            return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.success(tenantQueryService.theme(tenantCode), requestId()));
        } catch (TenantQueryService.QueryConflict conflict) {
            return ResponseEntity.status(HttpStatus.CONFLICT).cacheControl(CacheControl.noStore())
                .body(ApiResponse.failure(1074, "企业外观读取状态已变化，请重新读取", requestId()));
        } catch (com.fms.auth.CurrentTenantMemberReader.MembershipRevokedException revoked) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).cacheControl(CacheControl.noStore())
                .body(ApiResponse.failure(3001, "当前企业成员已撤销", requestId()));
        } catch (TenantLifecycleFenceException | org.apache.ibatis.exceptions.PersistenceException
                | org.springframework.dao.DataAccessException unavailable) {
            return themeUnavailable();
        } catch (BusinessException failure) {
            if (failure.status() == HttpStatus.SERVICE_UNAVAILABLE) return themeUnavailable();
            return ResponseEntity.status(failure.status()).cacheControl(CacheControl.noStore())
                .body(ApiResponse.failure(failure.code(), failure.getMessage(), requestId()));
        }
    }

    private ResponseEntity<ApiResponse<TenantThemeAppearance>> themeUnavailable() {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).cacheControl(CacheControl.noStore())
            .body(ApiResponse.failure(1075, "企业外观配置暂不可核，请稍后重试", requestId()));
    }

    @GetMapping("/export")
    public ResponseEntity<ApiResponse<VoucherFileResponse>> export(
        @RequestParam(required = false) String keyword, @RequestParam(required = false) String status,
        @RequestParam(name = "tenantCode", required = false) List<String> tenantCodes,
        @RequestParam(required = false) String format
    ) {
        return query(() -> tenantQueryService.export(keyword, status, tenantCodes, format));
    }

    @PostMapping("/{tenantCode}/archive")
    public ApiResponse<TenantArchiveResponse> archive(
        @PathVariable String tenantCode,
        @Valid @RequestBody TenantArchiveRequest request
    ) {
        accessPolicy.requireSystem("tenant:delete");
        return ApiResponse.success(tenantArchiveService.create(tenantCode, request.password()), requestId());
    }

    @PostMapping("/{tenantCode}/reset")
    public ApiResponse<TenantDestructiveActionResponse> reset(
        @PathVariable String tenantCode,
        @Valid @RequestBody TenantDestructiveActionRequest request
    ) {
        accessPolicy.requireSystem("tenant:delete");
        return ApiResponse.success(tenantArchiveService.reset(tenantCode, request.archiveSha256()), requestId());
    }

    @PostMapping("/{tenantCode}/delete")
    public ApiResponse<TenantDestructiveActionResponse> delete(
        @PathVariable String tenantCode,
        @Valid @RequestBody TenantDestructiveActionRequest request
    ) {
        accessPolicy.requireSystem("tenant:delete");
        return ApiResponse.success(tenantArchiveService.delete(tenantCode, request.archiveSha256()), requestId());
    }

    @GetMapping("/{tenantCode}/edit-input")
    public ResponseEntity<ApiResponse<TenantQueryModels.EditInput>> editInput(@PathVariable("tenantCode") String tenantCode) {
        return query(() -> tenantQueryService.editInput(tenantCode).orElseThrow(() ->
            new BusinessException(1091, "企业不存在", HttpStatus.NOT_FOUND)));
    }

    @GetMapping("/{tenantCode}/config-input")
    public ResponseEntity<ApiResponse<TenantQueryModels.ConfigInput>> configInput(@PathVariable("tenantCode") String tenantCode) {
        return query(() -> tenantQueryService.configInput(tenantCode).orElseThrow(() ->
            new BusinessException(1091, "企业不存在", HttpStatus.NOT_FOUND)));
    }

    @GetMapping("/{tenantCode}/initialization-results")
    public ResponseEntity<ApiResponse<TenantQueryModels.InitializationResults>> initializationResults(
        @PathVariable("tenantCode") String tenantCode) {
        return query(() -> tenantQueryService.initializationResults(tenantCode));
    }

    @GetMapping("/{tenantCode}/initialization-operations/{requestKey}")
    public ResponseEntity<ApiResponse<TenantInitializationOperation.Result>> initializationOperation(
        @PathVariable("tenantCode") String tenantCode, @PathVariable("requestKey") String requestKey,
        @RequestParam("action") String action) {
        return query(() -> tenantQueryService.initializationOperation(tenantCode, requestKey, action));
    }

    @PostMapping(path = "/{tenantCode}/initialization", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<TenantInitializationOperation.Result>> initializeManually(
        @PathVariable("tenantCode") String tenantCode, @RequestBody byte[] request) {
        return query(() -> manualInitialization.submitManual(tenantCode, request));
    }

    /** 本企成员按最新已证失败的序号重试一个组件。 */
    @PostMapping(path = "/{tenantCode}/initialization-retry", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<TenantInitializationOperation.Result>> retryInitialization(
        @PathVariable("tenantCode") String tenantCode, @RequestBody byte[] request) {
        return query(() -> manualInitialization.submitRetry(tenantCode, request));
    }

    @GetMapping("/{tenantCode}")
    public ResponseEntity<ApiResponse<TenantQueryModels.PlatformDetail>> detail(@PathVariable("tenantCode") String tenantCode) {
        return query(() -> tenantQueryService.detail(tenantCode).orElseThrow(() ->
            new BusinessException(1091, "企业不存在", HttpStatus.NOT_FOUND)));
    }

    @PostMapping
    public ResponseEntity<ApiResponse<TenantCreateResponse>> create(@Valid @RequestBody TenantCreateRequest request) {
        accessPolicy.requireSystem("tenant:create");
        try {
            return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(ApiResponse.success(tenantService.create(request), requestId()));
        } catch (TenantLifecycleFenceException | org.springframework.dao.DataAccessException
                | org.springframework.transaction.TransactionException unavailable) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).cacheControl(CacheControl.noStore())
                .body(ApiResponse.failure(9001, "企业创建状态暂不可核", requestId()));
        }
    }

    @PostMapping("/{tenantCode}/admin/reset-password")
    public ResponseEntity<ApiResponse<TenantAdminPasswordResetResponse>> resetAdminPassword(
        @PathVariable String tenantCode,
        @RequestBody(required = false) com.fasterxml.jackson.databind.JsonNode body
    ) {
        if (body != null && (body.has("loginPhone") || body.has("loginEmail"))) {
            throw new IllegalArgumentException("管理员恢复不能修改认证标识");
        }
        accessPolicy.requireSystem("user:reset_password");
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(ApiResponse.success(tenantService.resetAdminPassword(tenantCode), requestId()));
    }

    public ResponseEntity<ApiResponse<TenantAdminPasswordResetResponse>> resetAdminPassword(String tenantCode) {
        return resetAdminPassword(tenantCode, null);
    }

    @PutMapping("/{tenantCode}")
    public ApiResponse<TenantResponse> update(
        @PathVariable String tenantCode,
        @Valid @RequestBody TenantUpdateRequest request
    ) {
        accessPolicy.requireSystem("tenant:edit");
        return ApiResponse.success(tenantService.update(tenantCode, request), requestId());
    }

    @PutMapping("/{tenantCode}/config")
    public ApiResponse<TenantResponse> updateConfig(
        @PathVariable String tenantCode,
        @Valid @RequestBody TenantConfigRequest request
    ) {
        accessPolicy.requireSystem("tenant:config");
        return ApiResponse.success(tenantService.updateConfig(tenantCode, request), requestId());
    }

    @PutMapping("/{tenantCode}/status")
    public ApiResponse<TenantResponse> updateStatus(
        @PathVariable String tenantCode,
        @Valid @RequestBody TenantUpdateStatusRequest request
    ) {
        accessPolicy.requireSystem("tenant:status");
        return ApiResponse.success(tenantService.updateStatus(tenantCode, request.status()), requestId());
    }

    private Integer queryInteger(String value) {
        if (value == null) return null;
        if (!value.matches("[0-9]+")) throw new BusinessException(4001, "企业查询参数无效", HttpStatus.BAD_REQUEST);
        try { return Integer.valueOf(value); }
        catch (NumberFormatException invalid) {
            throw new BusinessException(4001, "企业查询参数无效", HttpStatus.BAD_REQUEST);
        }
    }

    private <T> ResponseEntity<ApiResponse<T>> query(Supplier<T> read) {
        try {
            return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.success(read.get(), requestId()));
        } catch (TenantQueryService.QueryConflict conflict) {
            return ResponseEntity.status(HttpStatus.CONFLICT).cacheControl(CacheControl.noStore())
                .body(ApiResponse.failure(1092, "查询状态已变化，请重试", requestId()));
        } catch (TenantLifecycleFenceException | org.apache.ibatis.exceptions.PersistenceException
                | org.springframework.dao.DataAccessException | org.springframework.transaction.TransactionException unavailable) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).cacheControl(CacheControl.noStore())
                .body(ApiResponse.failure(1090, "企业查询来源暂不可核，请稍后重试", requestId()));
        } catch (BusinessException failure) {
            return ResponseEntity.status(failure.status()).cacheControl(CacheControl.noStore())
                .body(ApiResponse.failure(failure.code(), failure.getMessage(), requestId()));
        }
    }

    private String requestId() {
        return RequestContextHolder.get() == null ? "" : RequestContextHolder.get().requestId();
    }
}
