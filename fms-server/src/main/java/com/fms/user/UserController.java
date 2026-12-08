package com.fms.user;

import com.fms.common.api.ApiResponse;
import com.fms.common.context.RequestContextHolder;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestController
@RequestMapping("/api/v1/users")
public class UserController {
    private final UserService userService;

    public UserController(UserService userService) {
        this.userService = userService;
    }

    @GetMapping(params = {"!page", "!pageSize", "!keyword", "!roleCode", "!enabled"})
    public ApiResponse<List<UserResponse>> list() {
        return ApiResponse.success(userService.list(), requestId());
    }

    @GetMapping
    public ResponseEntity<ApiResponse<UserMemberView.Page>> memberPage(
            @RequestParam(name = "page", required = false) String page,
            @RequestParam(name = "pageSize", required = false) String pageSize,
            @RequestParam(name = "keyword", required = false) String keyword,
            @RequestParam(name = "roleCode", required = false) String roleCode,
            @RequestParam(name = "enabled", required = false) String enabled) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.success(
            userService.memberPage(pageValue(page, 1), pageValue(pageSize, 20), keyword, roleCode,
                enabledFilter(enabled)), requestId()));
    }

    @GetMapping("/{id}")
    public ResponseEntity<ApiResponse<UserMemberView>> memberDetail(@PathVariable("id") String id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(ApiResponse.success(userService.memberDetail(memberId(id)), requestId()));
    }

    @GetMapping("/{id}/edit-context")
    public ResponseEntity<ApiResponse<UserResponse>> memberEditContext(@PathVariable("id") String id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(ApiResponse.success(userService.memberEditContext(memberId(id)), requestId()));
    }

    @GetMapping("/creation-roles")
    public ResponseEntity<ApiResponse<List<UserService.CreationRole>>> creationRoles() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(ApiResponse.success(userService.creationRoles(), requestId()));
    }

    @PostMapping
    public ResponseEntity<ApiResponse<UserCreateResponse>> create(@Valid @RequestBody UserCreateRequest request) {
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(ApiResponse.success(userService.create(request), requestId()));
    }

    @PutMapping("/{id}")
    public ResponseEntity<ApiResponse<UserResponse>> update(@PathVariable("id") String id,
            @Valid @RequestBody UserUpdateRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(ApiResponse.success(userService.update(memberId(id), request), requestId()));
    }

    @PutMapping("/{id}/status")
    public ResponseEntity<ApiResponse<UserResponse>> updateStatus(@PathVariable("id") String id,
            @Valid @RequestBody UserStatusRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.success(
            userService.updateStatus(memberId(id), request.enabled(), request.expectedMemberRevision()), requestId()));
    }

    @PutMapping("/batch-status")
    public ResponseEntity<ApiResponse<UserService.BatchMemberStatus>> updateBatchStatus(@Valid @RequestBody UserBatchStatusRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(ApiResponse.success(userService.updateBatchStatus(request), requestId()));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<ApiResponse<Void>> delete(@PathVariable("id") String id,
            @RequestParam(required = false) String expectedMemberRevision) {
        userService.delete(memberId(id), expectedMemberRevision);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.success(null, requestId()));
    }

    @PostMapping({"/{id}/reset-password", "/{id}/recovery-requests"})
    public ResponseEntity<ApiResponse<PasswordRecoveryRequestResponse>> resetPassword(@PathVariable long id,
            @RequestBody(required = false) String body) {
        String requestKey;
        try {
            if (body == null) throw new IllegalArgumentException();
            var factory = com.fasterxml.jackson.core.JsonFactory.builder()
                .enable(com.fasterxml.jackson.core.StreamReadFeature.STRICT_DUPLICATE_DETECTION).build();
            var mapper = new com.fasterxml.jackson.databind.ObjectMapper(factory);
            com.fasterxml.jackson.databind.JsonNode node;
            try (var input = factory.createParser(body)) {
                node = mapper.readTree(input);
                if (input.nextToken() != null) throw new IllegalArgumentException();
            }
            if (node == null || !node.isObject() || node.size() != 1 || !node.has("requestKey")
                || !node.get("requestKey").isTextual()) throw new IllegalArgumentException();
            requestKey = node.get("requestKey").textValue();
        } catch (java.io.IOException | IllegalArgumentException invalid) {
            throw new com.fms.common.exception.BusinessException(1101, "恢复请求参数不合法", org.springframework.http.HttpStatus.BAD_REQUEST);
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(ApiResponse.success(userService.initiatePasswordRecovery(id, requestKey), requestId()));
    }

    @ExceptionHandler({com.fms.tenant.TenantLifecycleFenceException.class,
        org.apache.ibatis.exceptions.PersistenceException.class, org.springframework.dao.DataAccessException.class,
        org.springframework.transaction.TransactionException.class})
    public ResponseEntity<ApiResponse<Void>> unavailable() {
        return ResponseEntity.status(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE)
            .cacheControl(CacheControl.noStore()).body(ApiResponse.failure(9001, "用户状态暂不可核", requestId()));
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ApiResponse<Void>> invalidQuery() {
        return ResponseEntity.badRequest().cacheControl(CacheControl.noStore())
            .body(ApiResponse.failure(4002, "用户请求参数不合法", requestId()));
    }

    private String requestId() {
        return RequestContextHolder.get() == null ? "" : RequestContextHolder.get().requestId();
    }

    private static long memberId(String value) {
        if (!value.matches("[1-9][0-9]{0,18}")) throw new IllegalArgumentException("用户ID不合法");
        return Long.parseLong(value);
    }

    private static int pageValue(String value, int fallback) {
        if (value == null) return fallback;
        if (!value.matches("[1-9][0-9]{0,9}")) throw new IllegalArgumentException("分页参数不合法");
        return Integer.parseInt(value);
    }

    private static Boolean enabledFilter(String value) {
        if (value == null) return null;
        return switch (value) {
            case "true" -> true;
            case "false" -> false;
            default -> throw new IllegalArgumentException("成员状态筛选不合法");
        };
    }
}
