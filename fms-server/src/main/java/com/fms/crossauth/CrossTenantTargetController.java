package com.fms.crossauth;

import com.fms.common.api.ApiResponse;
import com.fms.common.context.RequestContextHolder;
import com.fms.common.exception.BusinessException;
import com.fms.tenant.TenantQueryModels;
import com.fms.tenant.TenantQueryService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 新建授权专用目标搜索；不改变原关系管理或目标业务访问入口。 */
@RestController
@RequestMapping("/api/v1/cross-auth")
public class CrossTenantTargetController {
    private final TenantQueryService queries;

    public CrossTenantTargetController(TenantQueryService queries) { this.queries = queries; }

    @GetMapping("/target-tenants")
    public ResponseEntity<ApiResponse<TenantQueryModels.CrossTargetPage>> targets(
            @RequestParam(name = "keyword", required = false) String keyword,
            @RequestParam(name = "page", required = false) String page,
            @RequestParam(name = "pageSize", required = false) String pageSize) {
        String requestId = RequestContextHolder.get() == null ? "" : RequestContextHolder.get().requestId();
        try {
            var result = queries.crossTargetSearch(new TenantQueryModels.CrossTargetFilter(keyword, integer(page), integer(pageSize)));
            return ResponseEntity.ok().header("Cache-Control", "no-store").body(ApiResponse.success(result, requestId));
        } catch (BusinessException failure) {
            return ResponseEntity.status(failure.status()).header("Cache-Control", "no-store")
                .body(ApiResponse.failure(failure.code(), failure.getMessage(), requestId));
        }
    }

    private static int integer(String value) {
        try {
            if (value == null || !value.matches("[0-9]+")) throw new NumberFormatException();
            return Integer.parseInt(value);
        } catch (NumberFormatException invalid) {
            throw new BusinessException(90130001, "目标企业搜索参数无效", HttpStatus.BAD_REQUEST);
        }
    }
}
