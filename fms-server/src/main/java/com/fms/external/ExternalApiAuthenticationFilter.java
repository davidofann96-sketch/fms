package com.fms.external;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.audit.AuditService;
import com.fms.common.exception.BusinessException;
import com.fms.external.ExternalSigningKeyStore.ExternalSigningClient;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
public class ExternalApiAuthenticationFilter extends OncePerRequestFilter {
    private static final Logger log = LoggerFactory.getLogger(ExternalApiAuthenticationFilter.class);
    private static final int MAX_EXTERNAL_BODY_BYTES = 10 * 1024 * 1024;
    private static final int MAX_ATTACHMENT_FILE_BYTES = 20 * 1024 * 1024;
    private static final int MAX_ATTACHMENT_MULTIPART_OVERHEAD_BYTES = 64 * 1024;
    private static final int MAX_ATTACHMENT_BODY_BYTES =
        MAX_ATTACHMENT_FILE_BYTES + MAX_ATTACHMENT_MULTIPART_OVERHEAD_BYTES;
    private final ExternalSignatureVerifier signatureVerifier;
    private final ExternalRateLimiter rateLimiter;
    private final ExternalCallLogService callLogService;
    private final ObjectMapper objectMapper;

    /** Spring path: the combined tail writer owns both the log and its audit. */
    @org.springframework.beans.factory.annotation.Autowired
    public ExternalApiAuthenticationFilter(
        ExternalSignatureVerifier signatureVerifier,
        ExternalRateLimiter rateLimiter,
        ExternalCallLogService callLogService,
        ObjectMapper objectMapper
    ) {
        this.signatureVerifier = signatureVerifier;
        this.rateLimiter = rateLimiter;
        this.callLogService = callLogService;
        this.objectMapper = objectMapper;
    }

    /** Compatibility constructor for existing isolated filter tests. */
    public ExternalApiAuthenticationFilter(
        ExternalSignatureVerifier signatureVerifier,
        ExternalRateLimiter rateLimiter,
        AuditService ignoredAuditService,
        ExternalCallLogService callLogService,
        ObjectMapper objectMapper
    ) {
        this(signatureVerifier, rateLimiter, callLogService, objectMapper);
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().startsWith("/api/external/");
    }

    @Override
    protected void doFilterInternal(
        HttpServletRequest request,
        HttpServletResponse response,
        FilterChain filterChain
    ) throws ServletException, IOException {
        applyNoStore(response);
        ExternalSigningClient client;
        ExternalCachedBodyHttpServletRequest cachedRequest;
        RequestIdentity identity = new RequestIdentity("", "", null, "");
        int bodyLimit = maxBodyBytes(request);
        try {
            cachedRequest = new ExternalCachedBodyHttpServletRequest(request, bodyLimit);
            identity = identity(cachedRequest.body());
            ExternalApiErrorResponse.bind(
                cachedRequest, identity.requestId(), identity.sourceNo(), identity.sourceVersion()
            );
            client = signatureVerifier.verify(
                cachedRequest.getHeader("X-Client-Id"),
                cachedRequest.getHeader("X-Timestamp"),
                cachedRequest.getHeader("X-Nonce"),
                cachedRequest.getHeader("X-Signature"),
                cachedRequest.getMethod(),
                signaturePath(cachedRequest),
                cachedRequest.body(),
                Instant.now()
            );
            requireScope(client, cachedRequest);
            requireBodyLimit(cachedRequest.body(), bodyLimit);
            rateLimiter.check(client.clientId(), rateUnits(cachedRequest));
        } catch (ExternalCachedBodyHttpServletRequest.BodyLimitExceededException exception) {
            SecurityContextHolder.clearContext();
            writeError(response, new BusinessException(
                5002,
                bodyLimitMessage(exception.maxBodyBytes()),
                org.springframework.http.HttpStatus.BAD_REQUEST
            ), identity);
            return;
        } catch (BusinessException exception) {
            SecurityContextHolder.clearContext();
            if (exception.status() == org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE) {
                writeError(response, exception, identity);
            } else if (exception.status() == org.springframework.http.HttpStatus.TOO_MANY_REQUESTS) {
                response.setHeader("Retry-After", "60");
                writeError(response, exception, identity);
            } else if (exception.status() == org.springframework.http.HttpStatus.FORBIDDEN) {
                writeError(response, exception, identity);
            } else {
                writeError(response, exception, identity);
            }
            return;
        }

        boolean allowQuery = client.scopes().stream()
            .anyMatch(scope -> scope.value().startsWith("report:"));
        ExternalApiPrincipal principal = new ExternalApiPrincipal(
            client.credentialId(), client.tenantCode(), client.sourceCode(), client.systemName(),
            client.preparerName(), allowQuery, client.clientId(), client.scopes()
        );
        SecurityContextHolder.getContext().setAuthentication(
            new UsernamePasswordAuthenticationToken(principal, null, List.of())
        );
        Throwable downstreamFailure = null;
        try {
            filterChain.doFilter(cachedRequest, response);
        } catch (IOException | ServletException | RuntimeException | Error failure) {
            downstreamFailure = failure;
            throw failure;
        } finally {
            try {
                int responseStatus = response.getStatus();
                int logStatus = responseStatus < 400 && downstreamFailure != null
                    ? org.springframework.http.HttpStatus.INTERNAL_SERVER_ERROR.value()
                    : responseStatus;
                String failureReason = responseStatus < 400
                    ? downstreamFailure == null ? "" : "服务处理异常"
                    : "HTTP=" + responseStatus;
                callLogService.recordWithAudit(
                    client.tenantCode(), client.sourceCode(), callType(cachedRequest.getRequestURI()),
                    cachedRequest.getRequestURI(), requestInfo(cachedRequest, identity),
                    logStatus, failureReason
                );
            } catch (RuntimeException tailFailure) {
                // 尾部日志失败不得覆盖已形成的业务响应或下游异常；消息固定且不记录敏感上下文。
                log.warn("External call log tail write failed, outcome=TAIL_LOG_WRITE_FAILED");
            }
        }
    }

    private String signaturePath(HttpServletRequest request) {
        String query = request.getQueryString();
        return query == null ? request.getRequestURI() : request.getRequestURI() + "?" + query;
    }

    private int maxBodyBytes(HttpServletRequest request) {
        return request.getMethod().equalsIgnoreCase("POST") &&
            request.getRequestURI().equals("/api/external/v1/attachments")
            ? MAX_ATTACHMENT_BODY_BYTES
            : MAX_EXTERNAL_BODY_BYTES;
    }

    private void requireScope(ExternalSigningClient client, HttpServletRequest request) {
        ExternalCredentialScope required = requiredScope(request.getMethod(), request.getRequestURI());
        if (required != null && !client.scopes().contains(required)) {
            throw new BusinessException(4810, "外部接口权限范围不足", org.springframework.http.HttpStatus.FORBIDDEN);
        }
    }

    private ExternalCredentialScope requiredScope(String method, String path) {
        if (path.equals("/api/external/v1/health")) {
            return ExternalCredentialScope.DOCUMENT_STATUS_READ;
        }
        if (path.startsWith("/api/external/v1/report/balance-sheet")) {
            return ExternalCredentialScope.REPORT_BALANCE_SHEET_READ;
        }
        if (path.startsWith("/api/external/v1/report/income-statement")) {
            return ExternalCredentialScope.REPORT_PROFIT_READ;
        }
        if (path.startsWith("/api/external/v1/report/cash-flow")) {
            return ExternalCredentialScope.REPORT_CASH_FLOW_READ;
        }
        if (path.startsWith("/api/external/v1/report/general-ledger")) {
            return ExternalCredentialScope.REPORT_LEDGER_READ;
        }
        if (path.startsWith("/api/external/v1/report/trial-balance")) {
            return ExternalCredentialScope.REPORT_SUBJECT_BALANCE_READ;
        }
        return method.equals("GET")
            ? ExternalCredentialScope.DOCUMENT_STATUS_READ
            : ExternalCredentialScope.DOCUMENT_WRITE;
    }

    private String safe(String value) {
        return value == null ? "" : value.length() <= 128 ? value : value.substring(0, 128);
    }

    private void requireBodyLimit(byte[] body, int maxBodyBytes) {
        if (body != null && body.length > maxBodyBytes) {
            throw new BusinessException(
                5002,
                bodyLimitMessage(maxBodyBytes),
                org.springframework.http.HttpStatus.BAD_REQUEST
            );
        }
    }

    private String bodyLimitMessage(int maxBodyBytes) {
        if (maxBodyBytes == MAX_ATTACHMENT_BODY_BYTES) {
            return "外部附件请求正文不能超过 20MB 文件及 64KB multipart 开销";
        }
        return maxBodyBytes % (1024 * 1024) == 0
            ? "外部接口请求正文不能超过 " + (maxBodyBytes / (1024 * 1024)) + "MB"
            : "外部接口请求正文不能超过 " + maxBodyBytes + " 字节";
    }

    private int rateUnits(ExternalCachedBodyHttpServletRequest request) {
        if (!request.getRequestURI().equals("/api/external/v1/document/batch")) return 1;
        try {
            JsonNode node = objectMapper.readTree(request.body());
            return node != null && node.isArray() && !node.isEmpty() ? node.size() : 1;
        } catch (IOException ignored) {
            return 1;
        }
    }

    private String requestInfo(ExternalCachedBodyHttpServletRequest request, RequestIdentity identity) {
        String sourceNo = identity.sourceNo().isBlank()
            ? safe(request.getParameter("source_no"))
            : identity.sourceNo();
        StringBuilder value = new StringBuilder();
        if (!identity.requestId().isBlank()) value.append("request_id=").append(identity.requestId()).append(';');
        value.append("source_no=").append(sourceNo);
        if (identity.sourceVersion() != null) value.append(";source_version=").append(identity.sourceVersion());
        if (!identity.action().isBlank()) value.append(";action=").append(identity.action());
        return value.toString();
    }

    private String callType(String path) {
        return path.startsWith("/api/external/v1/report/") ? "数据查询" : "单据推送";
    }

    private void writeError(
        HttpServletResponse response,
        BusinessException exception,
        RequestIdentity identity
    ) throws IOException {
        applyNoStore(response);
        response.setStatus(exception.status().value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        objectMapper.writeValue(
            response.getWriter(),
            ExternalApiErrorResponse.from(
                exception, identity.requestId(), identity.sourceNo(), identity.sourceVersion()
            )
        );
    }

    private void applyNoStore(HttpServletResponse response) {
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        response.setHeader(HttpHeaders.PRAGMA, "no-cache");
        response.setHeader(HttpHeaders.EXPIRES, "0");
    }

    private RequestIdentity identity(byte[] body) {
        if (body == null || body.length == 0) return new RequestIdentity("", "", null, "");
        try {
            JsonNode node = objectMapper.readTree(body);
            if (node == null || !node.isObject()) return new RequestIdentity("", "", null, "");
            Integer sourceVersion = node.has("source_version") && node.path("source_version").canConvertToInt()
                ? node.path("source_version").intValue()
                : null;
            return new RequestIdentity(
                node.path("request_id").asText(""),
                node.path("source_no").asText(""),
                sourceVersion,
                node.path("action").asText("")
            );
        } catch (IOException ignored) {
            return new RequestIdentity("", "", null, "");
        }
    }

    private record RequestIdentity(String requestId, String sourceNo, Integer sourceVersion, String action) {
    }
}
