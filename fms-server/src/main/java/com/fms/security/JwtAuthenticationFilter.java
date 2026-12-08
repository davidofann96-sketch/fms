package com.fms.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.crossauth.CrossTenantAuthorizationService;
import com.fms.auth.AuthService;
import com.fms.auth.AuthUser;
import com.fms.auth.AuthUserRepository;
import com.fms.common.api.ApiResponse;
import com.fms.common.context.RequestContextHolder;
import com.fms.common.exception.BusinessException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.LocalDateTime;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
public class JwtAuthenticationFilter extends OncePerRequestFilter {
    private static final ObjectMapper JSON = new ObjectMapper();

    private final JwtTokenService jwtTokenService;
    private final CrossTenantAuthorizationService crossTenantAuthorizationService;
    private final AuthUserRepository userRepository;
    private final org.springframework.beans.factory.ObjectProvider<com.fms.auth.AuthService> authentication;
    private final com.fms.auth.PrimaryTransactionContexts transactions;
    private final org.springframework.transaction.PlatformTransactionManager manager;
    private org.springframework.beans.factory.ObjectProvider<com.fms.audit.CrossTenantBusinessReadAuditService> crossCurrentFacts;

    @org.springframework.beans.factory.annotation.Autowired
    void bindCrossCurrentFacts(
            org.springframework.beans.factory.ObjectProvider<com.fms.audit.CrossTenantBusinessReadAuditService> provider) {
        this.crossCurrentFacts = java.util.Objects.requireNonNull(provider);
    }

    public JwtAuthenticationFilter(
        JwtTokenService jwtTokenService,
        CrossTenantAuthorizationService crossTenantAuthorizationService,
        AuthUserRepository userRepository
    ) {
        this(jwtTokenService,crossTenantAuthorizationService,userRepository,null,null,null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public JwtAuthenticationFilter(JwtTokenService jwtTokenService,CrossTenantAuthorizationService crossTenantAuthorizationService,
            AuthUserRepository userRepository,org.springframework.beans.factory.ObjectProvider<com.fms.auth.AuthService> authentication,
            com.fms.auth.PrimaryTransactionContexts transactions,org.springframework.transaction.PlatformTransactionManager manager) {
        this.jwtTokenService = jwtTokenService;
        this.crossTenantAuthorizationService = crossTenantAuthorizationService;
        this.userRepository = userRepository;
        this.authentication=authentication;this.transactions=transactions;this.manager=manager;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        return path.startsWith("/api/external/") || "/api/v1/auth/login".equals(path)
            || "/api/v1/auth/refresh".equals(path) || "/api/v1/auth/select-tenant".equals(path)
            || "POST".equals(request.getMethod()) && ("/api/v1/auth/recovery/wecom/verify".equals(path)
                || "/api/v1/auth/recovery/complete".equals(path));
    }

    @Override
    protected void doFilterInternal(
        HttpServletRequest request,
        HttpServletResponse response,
        FilterChain filterChain
    ) throws ServletException, IOException {
        String authorization = request.getHeader("Authorization");
        if (authorization != null && authorization.startsWith("Bearer ")) {
            String token = authorization.substring(7);
            String type;
            String crossKind = null;
            JwtUserPrincipal legacy = null;
            IdentityOnlyLogoutPrincipal identityLogout = null;
            IdentityOnlyRecoveryPrincipal identityRecovery = null;
            try {
                type = jwtTokenService.verifiedAccessType(token);
                if ("identity_only".equals(type) && "POST".equalsIgnoreCase(request.getMethod())
                    && "/api/v1/auth/logout".equals(request.getRequestURI())) {
                    var facts=jwtTokenService.parseIdentityTicket(token);
                    identityLogout=new IdentityOnlyLogoutPrincipal(facts.userId(),facts.challengeId());
                } else if ("identity_only".equals(type) && isIdentityRecoveryRequest(request)) {
                    var facts = jwtTokenService.parseIdentityTicket(token);
                    identityRecovery = new IdentityOnlyRecoveryPrincipal(facts.userId(), facts.challengeId());
                } else if ("password_access".equals(type)) jwtTokenService.parsePasswordTicket(token, false);
                else if ("cross_access".equals(type)) {
                    try { jwtTokenService.parseCrossPasswordTicket(token); crossKind="password"; }
                    catch(RuntimeException notPassword) {
                        try { jwtTokenService.parseCrossWecomTicket(token); crossKind="wecom-session"; }
                        catch(RuntimeException notWecomSession) {
                            legacy=jwtTokenService.parseAccessToken(token);
                            if(!legacy.isCrossTenant() || !"wecom".equals(legacy.authenticationSource()))throw new IllegalArgumentException();
                            crossKind="wecom";
                        }
                    }
                }
                else if ("wecom_access".equals(type)) jwtTokenService.inspectWecomAccessToken(token);
                else if ("access".equals(type)) {
                    legacy = jwtTokenService.parseAccessToken(token);
                    if (!"wecom".equals(legacy.authenticationSource())) throw new IllegalArgumentException();
                } else throw new IllegalArgumentException();
            } catch (RuntimeException invalid) {
                if (isIdentityRecoveryRequest(request)) writeRecoveryFailure(response, false);
                else writeFailure(response, HttpServletResponse.SC_UNAUTHORIZED);
                return;
            }
            if(identityLogout!=null) {
                SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                    identityLogout,null,java.util.List.of()));
                filterChain.doFilter(request,response);
                return;
            }
            if (identityRecovery != null) {
                SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                    identityRecovery, null, java.util.List.of()));
                filterChain.doFilter(request, response);
                return;
            }
            try {
                JwtUserPrincipal principal;
                if ("access".equals(type)) principal = legacy;
                else {
                    if (authentication == null) throw new IllegalStateException("认证能力未配置");
                    if ("password_access".equals(type)) principal = authentication.getObject().authenticatePasswordSession(token);
                    else if ("cross_access".equals(type)) {
                        if("password".equals(crossKind)) principal=authentication.getObject().authenticateCrossPasswordSession(token);
                        else if("wecom-session".equals(crossKind)) {
                            if(transactions==null || manager==null)throw new IllegalStateException("认证能力未配置");
                            principal=authentication.getObject().authenticateCrossWecomSession(token,transactions,manager);
                        } else principal=authentication.getObject().authenticateLegacyCrossWecom(token);
                    }
                    else {
                        if (transactions == null || manager == null) throw new IllegalStateException("认证能力未配置");
                        principal = authentication.getObject().authenticateWecomSession(token, transactions, manager);
                    }
                }
                UsernamePasswordAuthenticationToken currentAuthentication = new UsernamePasswordAuthenticationToken(
                    principal, null, principal.permissions().stream().map(SimpleGrantedAuthority::new).toList());
                SecurityContextHolder.getContext().setAuthentication(currentAuthentication);
                if (principal.isCrossTenant()) {
                    boolean returnPath = "POST".equalsIgnoreCase(request.getMethod())
                        && "/api/v1/cross-auth/switch".equals(request.getRequestURI());
                    var actions = returnPath ? java.util.List.<String>of() : currentCrossTenantActions(request, response);
                    if (actions.isEmpty() && !returnPath) {
                        throw new BusinessException(2007, "登录已失效，请重新登录", org.springframework.http.HttpStatus.UNAUTHORIZED);
                    }
                    if (SecurityContextHolder.getContext().getAuthentication() != currentAuthentication) {
                        throw new IllegalStateException("跨企业认证主体已变化");
                    }
                    principal = new JwtUserPrincipal(principal.userId(), principal.username(), principal.tenantCode(),
                        actions, principal.homeTenantCode(), principal.crossAuthorizationId(),
                        principal.authenticationSource(), principal.forceChangePassword(), principal.wecomSession(),
                        principal.passwordSession());
                    currentAuthentication = new UsernamePasswordAuthenticationToken(principal, null,
                        actions.stream().map(SimpleGrantedAuthority::new).toList());
                    SecurityContextHolder.getContext().setAuthentication(currentAuthentication);
                }
                if (requiresPasswordChange(principal) && !isPasswordChangeRequest(request)
                    && !isIdentityRecoveryRequest(request)) {
                    SecurityContextHolder.clearContext();
                    response.sendError(HttpServletResponse.SC_FORBIDDEN, "请先修改密码");
                    return;
                }
            } catch (BusinessException exception) {
                if (isIdentityRecoveryRequest(request)) writeRecoveryFailure(response, exception.status().is5xxServerError());
                else if (exception.code()==1098 || exception.code()==1099 || exception.code()==1100) writeWecomFailure(response,exception);
                else if (exception.code()==2003 || exception.code()==2006) writeKnownDisabled(response,exception.code());
                else if (exception.code() == 2007 && AuthService.PASSWORD_IDLE_LOGOUT_MESSAGE.equals(exception.getMessage())) {
                    writeFailure(response, HttpServletResponse.SC_UNAUTHORIZED, 401, AuthService.PASSWORD_IDLE_LOGOUT_MESSAGE);
                }
                else writeFailure(response, exception.status().is4xxClientError()
                    ? HttpServletResponse.SC_UNAUTHORIZED : HttpServletResponse.SC_SERVICE_UNAVAILABLE);
                return;
            } catch (RuntimeException exception) {
                if (isIdentityRecoveryRequest(request)) writeRecoveryFailure(response, true);
                else writeFailure(response, HttpServletResponse.SC_SERVICE_UNAVAILABLE);
                return;
            }
        }
        filterChain.doFilter(request, response);
    }

    private void writeKnownDisabled(HttpServletResponse response, int code) throws IOException {
        writeFailure(response, HttpServletResponse.SC_FORBIDDEN, code, code == 2003 ? "账号已停用" : "企业已禁用");
    }

    private void writeWecomFailure(HttpServletResponse response, BusinessException failure) throws IOException {
        int code = failure.code();
        int status = code == 1100 ? HttpServletResponse.SC_SERVICE_UNAVAILABLE : HttpServletResponse.SC_UNAUTHORIZED;
        String message=code==1098?"访问凭据已过期，请续签":code==1100?"会话状态暂不可核"
            :"长时间未操作，已自动退出".equals(failure.getMessage())?"长时间未操作，已自动退出":"会话已失效，请重新登录";
        writeFailure(response, status, code, message);
    }

    private void writeFailure(HttpServletResponse response, int status) throws IOException {
        boolean unauthorized = status == HttpServletResponse.SC_UNAUTHORIZED;
        writeFailure(response, status, unauthorized ? 401 : 9001,
            unauthorized ? "登录已失效，请重新登录" : "认证状态暂不可核");
    }

    private void writeRecoveryFailure(HttpServletResponse response, boolean sourceUnavailable) throws IOException {
        response.setHeader("Cache-Control", "no-store");
        int status = sourceUnavailable ? HttpServletResponse.SC_SERVICE_UNAVAILABLE : HttpServletResponse.SC_UNAUTHORIZED;
        writeFailure(response, status, sourceUnavailable ? 1107 : 1102,
            sourceUnavailable ? "恢复验证状态暂不可核" : "请先重新登录");
    }

    private void writeFailure(HttpServletResponse response, int status, int code, String message) throws IOException {
        SecurityContextHolder.clearContext();
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        var context = RequestContextHolder.get();
        String requestId = context == null ? "" : context.requestId();
        response.getWriter().write(JSON.writeValueAsString(ApiResponse.failure(code, message, requestId)));
    }

    private boolean requiresPasswordChange(JwtUserPrincipal principal) {
        if (!principal.isPasswordAuthenticated() || !principal.forceChangePassword()) {
            return false;
        }
        if (principal.passwordSession() != null) return true;
        return userRepository.findById(principal.userId())
            .map(user -> user.forceChangePassword() || passwordExpired(user))
            .orElse(true);
    }

    private boolean passwordExpired(AuthUser user) {
        return !user.passwordChangedAt().plusDays(180).isAfter(LocalDateTime.now());
    }

    private boolean isPasswordChangeRequest(HttpServletRequest request) {
        return ("PUT".equalsIgnoreCase(request.getMethod())
            && "/api/v1/auth/change-password".equals(request.getRequestURI()))
            || ("POST".equalsIgnoreCase(request.getMethod()) && "/api/v1/auth/logout".equals(request.getRequestURI()));
    }

    private boolean isIdentityRecoveryRequest(HttpServletRequest request) {
        return "GET".equalsIgnoreCase(request.getMethod()) && "/api/v1/auth/recovery/requests".equals(request.getRequestURI())
            || "POST".equalsIgnoreCase(request.getMethod()) && "/api/v1/auth/recovery/wecom/start".equals(request.getRequestURI());
    }

    /** 只保留当前分配、授权方模块和动作发布共同允许的入口；业务事务继续重核目标和范围。 */
    private java.util.List<String> currentCrossTenantActions(HttpServletRequest request, HttpServletResponse response) {
        if (crossCurrentFacts == null) throw new IllegalStateException("跨企业当前事实读取未装配");
        var service = crossCurrentFacts.getIfAvailable();
        if (service == null) throw new IllegalStateException("跨企业当前事实读取未装配");
        var previous = org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();
        var current = new org.springframework.web.context.request.ServletRequestAttributes(request, response);
        org.springframework.web.context.request.RequestContextHolder.setRequestAttributes(current);
        try {
            var actions = service.currentAuthenticatedCrossActions();
            if (actions == null || actions.stream().anyMatch(action -> action == null
                || com.fms.auth.CrossTenantActionCode.find(action).isEmpty())) {
                throw new IllegalStateException("跨企业当前动作事实无效");
            }
            return actions.stream().sorted().toList();
        } finally {
            if (previous == null) org.springframework.web.context.request.RequestContextHolder.resetRequestAttributes();
            else org.springframework.web.context.request.RequestContextHolder.setRequestAttributes(previous);
        }
    }
}
