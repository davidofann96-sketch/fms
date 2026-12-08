package com.fms.crossauth;

import com.fms.common.api.ApiResponse;
import com.fms.common.context.RequestContextHolder;
import com.fms.security.JwtTokenPair;
import com.fms.security.JwtTokenService;
import java.util.ArrayList;
import java.util.List;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping({"/api/v1/cross-auth", "/api/v1/cross-authorizations"})
public class CrossTenantAuthorizationController {
    private final CrossTenantAuthorizationService service;
    private final JwtTokenService jwtTokenService;

    public CrossTenantAuthorizationController(CrossTenantAuthorizationService service, JwtTokenService jwtTokenService) {
        this.service = service;
        this.jwtTokenService = jwtTokenService;
    }

    @GetMapping("/permission-packages")
    public ApiResponse<List<CrossTenantAuthorizationService.VersionedPackageMetadata>> packageMetadata(
            @RequestParam(required = false) String authorizationId) {
        return ApiResponse.success(service.versionedPackageMetadata(authorizationId), requestId());
    }
    @PostMapping
    public ApiResponse<CrossTenantAuthorizationService.VersionedCreateResult> create(@RequestBody String request) {
        return ApiResponse.success(service.createVersioned(request), requestId());
    }

    @PutMapping("/{authorizationId}")
    public ApiResponse<CrossTenantAuthorizationService.VersionedUpdateResult> update(
        @PathVariable String authorizationId,
        @RequestBody String request
    ) {
        return ApiResponse.success(service.updateVersioned(authorizationId, request), requestId());
    }

    @GetMapping({"/issued", "/outgoing"})
    public ApiResponse<CrossTenantAuthorizationService.VersionedRelationPage> outgoing(
            @RequestParam int page, @RequestParam int pageSize,
            @RequestParam(required = false) String counterpartyKeyword,
            @RequestParam(required = false) String permission,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String validFrom,
            @RequestParam(required = false) String validUntil) {
        return ApiResponse.success(service.versionedRelations(true, counterpartyKeyword, permission, status,
            validFrom, validUntil, page, pageSize), requestId());
    }

    @GetMapping({"/received", "/incoming"})
    public ApiResponse<CrossTenantAuthorizationService.VersionedRelationPage> incoming(
            @RequestParam int page, @RequestParam int pageSize,
            @RequestParam(required = false) String counterpartyKeyword,
            @RequestParam(required = false) String permission,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String validFrom,
            @RequestParam(required = false) String validUntil) {
        return ApiResponse.success(service.versionedRelations(false, counterpartyKeyword, permission, status,
            validFrom, validUntil, page, pageSize), requestId());
    }

    @GetMapping("/{authorizationId}")
    public ApiResponse<CrossTenantAuthorizationService.VersionedRelationDetail> detail(@PathVariable String authorizationId) {
        return ApiResponse.success(service.detailVersioned(authorizationId), requestId());
    }

    @GetMapping("/{authorizationId}/edit-result")
    public ApiResponse<CrossTenantAuthorizationService.VersionedEditResult> editResult(@PathVariable String authorizationId,
            @RequestParam(required = false) String requestKey) {
        return ApiResponse.success(service.editResult(authorizationId, requestKey), requestId());
    }

    @PostMapping({"/{authorizationId}/assign-users", "/{authorizationId}/assignments"})
    public ApiResponse<List<CrossTenantAuthorizationService.VersionedAssignmentResult>> assignUsers(
        @PathVariable String authorizationId,
        @RequestBody String request
    ) {
        return ApiResponse.success(service.assignUsersVersioned(authorizationId, request), requestId());
    }

    @DeleteMapping("/{authorizationId}/assignments/{userId}")
    public ApiResponse<CrossTenantAuthorizationService.VersionedAssignmentResult> removeUser(
            @PathVariable String authorizationId, @PathVariable String userId,
            @RequestParam String expectedRevision, @RequestParam String expectedAssignmentRevision) {
        return ApiResponse.success(service.removeUserVersioned(authorizationId, userId, expectedRevision,
            expectedAssignmentRevision), requestId());
    }

    @GetMapping("/{authorizationId}/assignments")
    public ApiResponse<CrossTenantAuthorizationService.VersionedAssignmentPage> assignedUsers(
            @PathVariable String authorizationId, @RequestParam(required = false) String keyword,
            @RequestParam int page, @RequestParam int pageSize) {
        return ApiResponse.success(service.versionedAssignments(authorizationId, keyword, page, pageSize), requestId());
    }

    @GetMapping("/{authorizationId}/eligible-users")
    public ApiResponse<CrossTenantAuthorizationService.VersionedEligiblePage> eligibleUsers(
            @PathVariable String authorizationId, @RequestParam(required = false) String keyword,
            @RequestParam int page, @RequestParam int pageSize) {
        return ApiResponse.success(service.versionedEligibleUsers(authorizationId, keyword, page, pageSize), requestId());
    }
    @PostMapping("/{authorizationId}/revoke")
    public ApiResponse<CrossTenantAuthorizationService.VersionedCloseResult> revoke(
            @PathVariable String authorizationId, @RequestBody String request) {
        return ApiResponse.success(service.revokeVersioned(authorizationId, request), requestId());
    }

    @DeleteMapping("/{authorizationId}")
    public ApiResponse<CrossTenantAuthorizationService.VersionedCloseResult> revokeLegacy(
            @PathVariable String authorizationId, @RequestBody String request) {
        return revoke(authorizationId, request);
    }

    @GetMapping("/switch-targets")
    public ApiResponse<CrossTenantAuthorizationService.VersionedSwitchTargetPage> switchTargets(
            @RequestParam int page, @RequestParam int pageSize) {
        return ApiResponse.success(service.versionedSwitchTargets(page, pageSize), requestId());
    }
    /** contextRef 为短时会话定位凭据；目标动作始终重新核权。 */
    public record VersionedSwitchResponse(String contextRef, String targetTenantId,
            List<String> menuActions, java.time.Instant expiresAt) {
        public VersionedSwitchResponse { menuActions = List.copyOf(menuActions); }
        @Override public String toString() { return "VersionedSwitchResponse[会话事实已隐藏]"; }
    }

    private static final com.fasterxml.jackson.databind.ObjectMapper SWITCH_JSON =
        new com.fasterxml.jackson.databind.ObjectMapper(new com.fasterxml.jackson.core.JsonFactory()
            .enable(com.fasterxml.jackson.core.JsonParser.Feature.STRICT_DUPLICATE_DETECTION))
            .enable(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    @PostMapping("/switch")
    public ApiResponse<VersionedSwitchResponse> switchContext(@RequestBody String body,
            jakarta.servlet.http.HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
        com.fasterxml.jackson.databind.JsonNode object;
        try {
            object = SWITCH_JSON.readTree(body);
            if (object == null || !object.isObject() || object.size() != 2
                || !object.has("authorizationId") || !object.has("targetTenantId")) throw invalidSwitch();
            var names = object.fieldNames();
            while (names.hasNext()) {
                String name = names.next();
                if (!"authorizationId".equals(name) && !"targetTenantId".equals(name)) throw invalidSwitch();
            }
        } catch (com.fms.common.exception.BusinessException invalid) { throw invalid; }
        catch (RuntimeException | java.io.IOException invalid) { throw invalidSwitch(); }
        var authorization = object.get("authorizationId");
        var target = object.get("targetTenantId");
        if (authorization.isNull() && target.isNull()) {
            var home = service.returnToHomeVersioned();
            return ApiResponse.success(new VersionedSwitchResponse(home.accessToken(), Long.toString(home.tenantId()),
                home.menuActions(), home.expiresAt()), requestId());
        }
        if (!authorization.isTextual() || !target.isTextual()) throw invalidSwitch();
        var context = service.switchVersioned(authorization.textValue(), target.textValue());
        return ApiResponse.success(new VersionedSwitchResponse(context.accessToken(), context.sourceTenantId(),
            context.actions(), context.expiresAt()), requestId());
    }
    private static com.fms.common.exception.BusinessException invalidSwitch() {
        return new com.fms.common.exception.BusinessException(90130001, "跨企业切换输入无效",
            org.springframework.http.HttpStatus.BAD_REQUEST);
    }

    @PostMapping("/{authorizationId}/switch")
    public ApiResponse<CrossTenantSwitchResponse> switchTenant(@PathVariable String authorizationId,
            jakarta.servlet.http.HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
        var context = service.switchVersioned(authorizationId, null);
        return ApiResponse.success(new CrossTenantSwitchResponse(context.accessToken(),
            Math.max(0, java.time.Duration.between(java.time.Instant.now(), context.expiresAt()).toSeconds()),
            context.sourceTenantCode(), context.actions()), requestId());
    }
    private String requestId() {
        return RequestContextHolder.get() == null ? "" : RequestContextHolder.get().requestId();
    }

}
