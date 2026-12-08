package com.fms.tenant;

import com.fms.common.api.ApiResponse;
import com.fms.common.context.RequestContextHolder;
import com.fms.common.exception.BusinessException;
import java.util.function.Supplier;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/tenants/{tenantCode}/theme")
public class TenantThemeSettingsController {
    private final TenantThemeService themes;

    public TenantThemeSettingsController(TenantThemeService themes) { this.themes = themes; }

    @PutMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<TenantThemeService.Operation>> save(@PathVariable String tenantCode,
        @RequestBody String request) {
        return respond(() -> themes.save(tenantCode, request));
    }

    @GetMapping("/operations/{operationId}")
    public ResponseEntity<ApiResponse<TenantThemeService.Operation>> receipt(@PathVariable String tenantCode,
        @PathVariable String operationId) {
        return respond(() -> themes.receipt(tenantCode, operationId));
    }

    private static ResponseEntity<ApiResponse<TenantThemeService.Operation>> respond(Supplier<TenantThemeService.Operation> call) {
        var context = RequestContextHolder.get();
        String requestId = context == null ? "" : context.requestId();
        try {
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.success(call.get(), requestId));
        } catch (BusinessException failure) {
            if (failure.status() != HttpStatus.SERVICE_UNAVAILABLE) {
                return ResponseEntity.status(failure.status()).cacheControl(CacheControl.noStore())
                    .body(ApiResponse.failure(failure.code(), failure.getMessage(), requestId));
            }
            return unavailable(requestId);
        } catch (com.fms.auth.CurrentTenantMemberReader.MembershipRevokedException revoked) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).cacheControl(CacheControl.noStore())
                .body(ApiResponse.failure(3001, "当前企业成员已撤销", requestId));
        } catch (TenantTableRouteService.InactiveBusinessTenant inactive) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).cacheControl(CacheControl.noStore())
                .body(ApiResponse.failure(3001, "当前企业不可用", requestId));
        } catch (IllegalStateException | org.apache.ibatis.exceptions.PersistenceException
            | org.springframework.dao.DataAccessException | org.springframework.transaction.TransactionException unavailable) {
            return unavailable(requestId);
        }
    }

    private static ResponseEntity<ApiResponse<TenantThemeService.Operation>> unavailable(String requestId) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).cacheControl(CacheControl.noStore())
            .body(ApiResponse.failure(1075, "主题设置状态暂不可核，请按原请求编号核实", requestId));
    }
}
