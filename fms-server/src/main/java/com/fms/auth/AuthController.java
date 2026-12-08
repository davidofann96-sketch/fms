package com.fms.auth;

import com.fms.common.api.ApiResponse;
import com.fms.common.context.RequestContextHolder;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {
    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    @PostMapping("/login")
    public ResponseEntity<ApiResponse<AuthLoginResponse>> login(@Valid @RequestBody AuthLoginRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.success(authService.login(request), requestId()));
    }

    @PostMapping("/refresh")
    public ResponseEntity<ApiResponse<AuthLoginResponse>> refresh(@Valid @RequestBody AuthRefreshRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.success(authService.refresh(request), requestId()));
    }

    @PostMapping("/select-tenant")
    public ResponseEntity<ApiResponse<AuthLoginResponse>> selectTenant(@Valid @RequestBody AuthSelectTenantRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.success(authService.selectTenant(request), requestId()));
    }

    @PostMapping("/password-activity")
    public ApiResponse<AuthService.PasswordActivityResponse> passwordActivity() {
        return ApiResponse.success(authService.passwordActivity(), requestId());
    }

    @PostMapping("/activity")
    public ApiResponse<AuthService.PasswordActivityResponse> activity(
        @RequestBody(required = false) com.fasterxml.jackson.databind.JsonNode body) {
        if (body != null && (!body.isObject() || !body.isEmpty())) {
            throw new com.fms.common.exception.BusinessException(4002, "请求参数不合法", org.springframework.http.HttpStatus.BAD_REQUEST);
        }
        return ApiResponse.success(authService.wecomActivity(), requestId());
    }

    @PostMapping("/logout")
    public ApiResponse<Void> logout() {
        authService.logoutCurrentSession();
        return ApiResponse.success(null, requestId());
    }

    @GetMapping("/me")
    public ApiResponse<AuthMeResponse> me() {
        return ApiResponse.success(authService.currentUser(), requestId());
    }

    @GetMapping("/recovery/requests")
    public ResponseEntity<ApiResponse<AuthService.RecoveryRequestPage>> recoveryRequests(jakarta.servlet.http.HttpServletRequest request,
            jakarta.servlet.http.HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
        var parameters = request.getParameterMap();
        if (parameters.entrySet().stream().anyMatch(entry ->
            !java.util.Set.of("recoveryRequestId", "page", "pageSize").contains(entry.getKey())
                || entry.getValue() == null || entry.getValue().length != 1)) {
            throw new com.fms.common.exception.BusinessException(1101, "恢复请求参数不合法", org.springframework.http.HttpStatus.BAD_REQUEST);
        }
        int page = recoveryPageNumber(request.getParameter("page"), 1);
        int pageSize = recoveryPageNumber(request.getParameter("pageSize"), 20);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.success(
            authService.recoveryRequests(request.getParameter("recoveryRequestId"), page, pageSize), requestId()));
    }

    private static int recoveryPageNumber(String value, int fallback) {
        if (value == null) return fallback;
        try {
            if (!value.matches("[1-9][0-9]{0,9}")) throw new NumberFormatException();
            return Integer.parseInt(value);
        } catch (NumberFormatException invalid) {
            throw new com.fms.common.exception.BusinessException(1101, "恢复请求参数不合法", org.springframework.http.HttpStatus.BAD_REQUEST);
        }
    }

    @PostMapping("/recovery/complete")
    public ResponseEntity<ApiResponse<AuthService.RecoveryCompletion>> completeRecovery(@RequestBody(required = false) String body,
            jakarta.servlet.http.HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
        try {
            if (body == null) throw new IllegalArgumentException();
            var factory = com.fasterxml.jackson.core.JsonFactory.builder()
                .enable(com.fasterxml.jackson.core.StreamReadFeature.STRICT_DUPLICATE_DETECTION).build();
            var parser = new com.fasterxml.jackson.databind.ObjectMapper(factory);
            com.fasterxml.jackson.databind.JsonNode node;
            try (var input = factory.createParser(body)) {
                node = parser.readTree(input);
                if (input.nextToken() != null) throw new IllegalArgumentException();
            }
            if (node == null || !node.isObject() || !node.has("recoveryRequestId") || !node.has("newPassword")
                || node.size() != 3 || !onlyRecoveryFields(node)
                || node.has("currentPassword") == node.has("verificationToken")) throw new IllegalArgumentException();
            String id = recoveryText(node, "recoveryRequestId");
            String password = recoveryText(node, "newPassword");
            String current = node.has("currentPassword") ? recoveryText(node, "currentPassword") : null;
            String token = node.has("verificationToken") ? recoveryText(node, "verificationToken") : null;
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.success(
                authService.completeRecovery(new AuthRecoveryCompleteRequest(id, password, current, token)), requestId()));
        } catch (com.fasterxml.jackson.core.JsonProcessingException | IllegalArgumentException invalid) {
            throw new com.fms.common.exception.BusinessException(1101, "恢复请求参数不合法", org.springframework.http.HttpStatus.BAD_REQUEST);
        } catch (java.io.IOException invalid) {
            throw new com.fms.common.exception.BusinessException(1101, "恢复请求参数不合法", org.springframework.http.HttpStatus.BAD_REQUEST);
        }
    }

    private static boolean onlyRecoveryFields(com.fasterxml.jackson.databind.JsonNode node) {
        var fields = node.fieldNames();
        while (fields.hasNext()) {
            if (!java.util.Set.of("recoveryRequestId", "newPassword", "currentPassword", "verificationToken")
                .contains(fields.next())) return false;
        }
        return true;
    }

    private static String recoveryText(com.fasterxml.jackson.databind.JsonNode node, String field) {
        var value = node.get(field);
        if (value == null || !value.isTextual()) throw new IllegalArgumentException();
        return value.textValue();
    }

    @PutMapping("/change-password")
    public ApiResponse<Void> changePassword(@Valid @RequestBody AuthChangePasswordRequest request) {
        authService.changePassword(request);
        return ApiResponse.success(null, requestId());
    }

    @GetMapping("/tenants")
    public ApiResponse<List<AuthTenantResponse>> tenants() {
        return ApiResponse.success(authService.currentTenants(), requestId());
    }

    @ExceptionHandler({com.fms.tenant.TenantLifecycleFenceException.class,
        org.springframework.dao.DataAccessException.class, org.springframework.transaction.TransactionException.class})
    public ResponseEntity<ApiResponse<Void>> unavailable() {
        return ResponseEntity.status(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE)
            .cacheControl(CacheControl.noStore()).body(ApiResponse.failure(9001, "认证状态暂不可核", requestId()));
    }

    private String requestId() {
        return RequestContextHolder.get() == null ? "" : RequestContextHolder.get().requestId();
    }
}
