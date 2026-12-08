package com.fms.wecom;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.common.api.ApiResponse;
import com.fms.common.context.RequestContextHolder;
import com.fms.common.exception.BusinessException;
import com.fms.auth.AuthService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.nio.charset.StandardCharsets;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 恢复专用扫码入口只交付链接与验证票据，原登录响应不进入该入口。 */
@RestController
@RequestMapping("/api/v1/auth/recovery/wecom")
public final class WecomRecoveryController {
    private final ObjectProvider<WecomLoginFlow> flows;
    private final AuthService authentication;
    private final JdbcWecomCurrentApplications applications;
    private final ObjectMapper json = new ObjectMapper(JsonFactory.builder()
        .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build()).enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    public WecomRecoveryController(ObjectProvider<WecomLoginFlow> flows, AuthService authentication,
            JdbcWecomCurrentApplications applications) {
        this.flows = flows;
        this.authentication = authentication;
        this.applications = applications;
    }

    @PostMapping("/start")
    public ApiResponse<WecomLoginAttempts.RecoveryAuthorization> start(@RequestBody(required = false) String body,
            HttpServletRequest request, HttpServletResponse response) {
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        String[] values = fields(body, "recoveryRequestId", "entryReference");
        if (!values[0].matches("[1-9][0-9]{0,18}")) throw invalid();
        try { Long.parseLong(values[0]); } catch (NumberFormatException malformed) { throw invalid(); }
        try {
            if (request.getHeader(HttpHeaders.AUTHORIZATION) != null) {
                authentication.checkOwnRecoveryScan(values[0], values[1], applications);
            }
            var authorization = flow().startRecovery(values[0], values[1]);
            response.addHeader(HttpHeaders.SET_COOKIE, WecomLoginBrowserBinding.issueRecovery(authorization.authorizationUrl()));
            return ApiResponse.success(authorization, requestId());
        } catch (BusinessException rejected) {
            throw rejected;
        } catch (RuntimeException unavailable) {
            throw WecomRecoveryProofs.unavailable();
        }
    }

    @PostMapping("/verify")
    public ApiResponse<WecomRecoveryProofs.Verified> verify(@RequestBody(required = false) String body,
            HttpServletRequest browser, HttpServletResponse response) {
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        String[] values = fields(body, "state", "code");
        try { WecomLoginBrowserBinding.requireRecovery(values[0], browser.getCookies()); }
        catch (RuntimeException invalid) { throw WecomRecoveryProofs.rejected(); }
        response.addHeader(HttpHeaders.SET_COOKIE, WecomLoginBrowserBinding.clearRecovery());
        try {
            return ApiResponse.success(flow().verifyRecovery(values[0], values[1]), requestId());
        } catch (BusinessException rejected) {
            throw rejected;
        } catch (RuntimeException unavailable) {
            throw WecomRecoveryProofs.unavailable();
        }
    }

    private WecomLoginFlow flow() {
        var flow = flows.getIfAvailable();
        if (flow == null) throw WecomRecoveryProofs.unavailable();
        return flow;
    }

    private String[] fields(String body, String first, String second) {
        if (body == null || body.length() > 4096) throw invalid();
        try {
            var value = json.readTree(body);
            if (value == null || !value.isObject() || value.size() != 2 || !value.path(first).isTextual()
                || !value.path(second).isTextual()) throw invalid();
            String left = value.path(first).textValue(), right = value.path(second).textValue();
            if (!valid(left) || !valid(right)) throw invalid();
            return new String[] {left, right};
        } catch (JsonProcessingException malformed) { throw invalid(); }
    }

    private static boolean valid(String value) {
        return !value.isBlank() && StandardCharsets.UTF_8.newEncoder().canEncode(value)
            && value.getBytes(StandardCharsets.UTF_8).length <= 512;
    }

    private static BusinessException invalid() { return new BusinessException(1101, "恢复请求参数不合法", HttpStatus.BAD_REQUEST); }

    private static String requestId() {
        return RequestContextHolder.get() == null ? "" : RequestContextHolder.get().requestId();
    }
}
