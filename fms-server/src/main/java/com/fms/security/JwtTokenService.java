package com.fms.security;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.auth.AuthService;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import javax.crypto.SecretKey;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class JwtTokenService {
    private static final String WECOM_FORMAT="wecom-session-v1";
    private static final ObjectMapper WECOM_JSON=new ObjectMapper()
        .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION).enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final Set<String> WECOM_FIELDS=Set.of("format","typ","uid","sub","tenant","sid","sessionIssuedAt","tokenIssuedAt","expiresAt","permanent","iat","exp");
    private final SecretKey secretKey;
    private final long accessExpirationMillis;
    private final long refreshExpirationMillis;
    private final long crossAccessExpirationMillis;
    private final Clock wecomClock;

    @Autowired
    public JwtTokenService(
        @Value("${fms.jwt.secret}") String secret,
        @Value("${fms.jwt.access-expiration:7200000}") long accessExpirationMillis,
        @Value("${fms.jwt.refresh-expiration:604800000}") long refreshExpirationMillis,
        @Value("${fms.jwt.cross-access-expiration:900000}") long crossAccessExpirationMillis
    ) {
        this(secret,accessExpirationMillis,refreshExpirationMillis,crossAccessExpirationMillis,Clock.systemUTC());
    }

    /** 原Spring入口保持系统UTC；显式Clock仅供可信代码与有界时间验证。 */
    public JwtTokenService(String secret,long accessExpirationMillis,long refreshExpirationMillis,long crossAccessExpirationMillis,Clock clock) {
        if (secret == null || secret.isBlank()) {
            throw new IllegalArgumentException("JWT签名配置无效");
        }
        try {
            this.secretKey = Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
        } catch (io.jsonwebtoken.security.WeakKeyException ignored) {
            throw new IllegalArgumentException("JWT签名配置无效");
        }
        this.accessExpirationMillis = accessExpirationMillis;
        this.refreshExpirationMillis = refreshExpirationMillis;
        this.crossAccessExpirationMillis = crossAccessExpirationMillis;
        this.wecomClock=java.util.Objects.requireNonNull(clock);
    }

    /** 仅原认证工厂的封闭一次来源能签；新令牌仍须服务端会话与当前资格校验。 */
    public JwtTokenPair issueWecomSession(AuthService.WecomTokenIssueScope supplied) {
        try {
            var scope=AuthService.WecomTokenIssueScope.claimForSigning(supplied);
            var access=new WecomSessionTokenClaims(scope.userId(),scope.globalUsername(),scope.tenantCode(),scope.sessionId(),
                scope.sessionIssuedAt(),scope.accessIssuedAt(),scope.accessExpiresAt(),WecomSessionTokenClaims.Kind.ACCESS);
            var refresh=new WecomSessionTokenClaims(scope.userId(),scope.globalUsername(),scope.tenantCode(),scope.sessionId(),
                scope.sessionIssuedAt(),scope.accessIssuedAt(),scope.refreshExpiresAt(),WecomSessionTokenClaims.Kind.REFRESH);
            String accessToken=buildWecomToken(access),refreshToken=buildWecomToken(refresh);
            scope.requireClaimed();
            return new JwtTokenPair(accessToken,refreshToken,Duration.between(access.tokenIssuedAt(),access.expiresAt()).toSeconds());
        } catch(RuntimeException | Error invalid){throw new IllegalStateException("企微会话令牌签发不可用");}
    }

    /** 原会话CAS成功后仅由本次可信续签范围签出新的access和一次性refresh。 */
    public JwtTokenPair issueWecomRefresh(AuthService.WecomRefreshIssueScope supplied) {
        try {
            var scope = AuthService.WecomRefreshIssueScope.claimForSigning(supplied);
            var access = new WecomSessionTokenClaims(scope.userId(), scope.globalUsername(), scope.tenantCode(), scope.sessionId(),
                scope.sessionIssuedAt(), scope.accessIssuedAt(), scope.accessExpiresAt(), WecomSessionTokenClaims.Kind.ACCESS);
            var refresh = new WecomSessionTokenClaims(scope.userId(), scope.globalUsername(), scope.tenantCode(), scope.sessionId(),
                scope.sessionIssuedAt(), scope.accessIssuedAt(), scope.refreshExpiresAt(), WecomSessionTokenClaims.Kind.REFRESH);
            String accessToken = buildWecomToken(access), refreshToken = buildWecomToken(refresh);
            scope.requireClaimed();
            return new JwtTokenPair(accessToken, refreshToken, Duration.between(access.tokenIssuedAt(), access.expiresAt()).toSeconds());
        } catch (RuntimeException | Error invalid) { throw new IllegalStateException("企微会话续签不可核"); }
    }

    private String buildWecomToken(WecomSessionTokenClaims facts) {
        var builder=Jwts.builder().header().type("JWT").and().subject(facts.globalUsername())
            .claim("format",WECOM_FORMAT).claim("typ",facts.kind().tokenType()).claim("uid",facts.userId())
            .claim("tenant",facts.tenantCode()).claim("sid",facts.sessionId().toString())
            .claim("sessionIssuedAt",facts.sessionIssuedAt().toString()).claim("tokenIssuedAt",facts.tokenIssuedAt().toString())
            .claim("permanent",facts.permanent()).issuedAt(Date.from(facts.tokenIssuedAt().truncatedTo(ChronoUnit.SECONDS)));
        if(facts.expiresAt()!=null)builder.claim("expiresAt",facts.expiresAt().toString()).expiration(Date.from(ceilSecond(facts.expiresAt())));
        return builder.signWith(secretKey).compact();
    }

    public Instant currentWecomSessionTime(){return wecomClock.instant();}
    public WecomSessionTokenClaims parseWecomAccessToken(String token){return parseWecomToken(token,WecomSessionTokenClaims.Kind.ACCESS);}
    public WecomSessionTokenClaims parseWecomRefreshToken(String token){return parseWecomToken(token,WecomSessionTokenClaims.Kind.REFRESH);}
    /** 仅验签解析；到期后是否可续须由原会话及当前来源核定。 */
    public WecomSessionTokenClaims inspectWecomAccessToken(String token){return parseWecomToken(token,WecomSessionTokenClaims.Kind.ACCESS,true);}
    public WecomSessionTokenClaims inspectWecomRefreshToken(String token){return parseWecomToken(token,WecomSessionTokenClaims.Kind.REFRESH,true);}

    private WecomSessionTokenClaims parseWecomToken(String token,WecomSessionTokenClaims.Kind kind) {
        return parseWecomToken(token,kind,false);
    }
    private WecomSessionTokenClaims parseWecomToken(String token,WecomSessionTokenClaims.Kind kind,boolean inspectExpired) {
        try {
            if(token==null || token.length()>8192)throw invalidWecomToken();
            String[] parts=token.split("\\.",-1);if(parts.length!=3)throw invalidWecomToken();
            JsonNode header=readWecomJson(parts[0]);
            if(header.size()!=2 || !"JWT".equals(text(header,"typ"))
                || !Set.of("HS256","HS384","HS512").contains(text(header,"alg")))throw invalidWecomToken();
            Instant now=wecomClock.instant();
            Jwts.parser().verifyWith(secretKey).clock(()->Date.from(inspectExpired ? Instant.EPOCH : now))
                .build().parseSignedClaims(token);
            // 从已验签的原始JSON检查类型/重复键，不使用库归一化后的日期推断原报文。
            JsonNode payload=readWecomJson(parts[1]);
            var names=payload.fieldNames();while(names.hasNext())if(!WECOM_FIELDS.contains(names.next()))throw invalidWecomToken();
            if(!WECOM_FORMAT.equals(text(payload,"format")) || !kind.tokenType().equals(text(payload,"typ")))throw invalidWecomToken();
            long userId=integer(payload,"uid");String rawId=text(payload,"sid");UUID id=UUID.fromString(rawId);
            if(!id.toString().equals(rawId))throw invalidWecomToken();
            Instant session=parseWecomInstant(text(payload,"sessionIssuedAt")),issued=parseWecomInstant(text(payload,"tokenIssuedAt"));
            JsonNode marker=payload.get("permanent");if(marker==null || !marker.isBoolean())throw invalidWecomToken();
            Instant expires=null;
            if(marker.booleanValue()) {
                if(kind!=WecomSessionTokenClaims.Kind.REFRESH || payload.has("expiresAt") || payload.has("exp"))throw invalidWecomToken();
            } else {
                expires=parseWecomInstant(text(payload,"expiresAt"));
                if(integer(payload,"exp")!=ceilSecond(expires).getEpochSecond())throw invalidWecomToken();
            }
            if(integer(payload,"iat")!=issued.getEpochSecond() || now.isBefore(issued) || now.isBefore(session)
                || !inspectExpired && expires!=null && !now.isBefore(expires))throw invalidWecomToken();
            return new WecomSessionTokenClaims(userId,text(payload,"sub"),text(payload,"tenant"),id,session,issued,expires,kind);
        } catch(Exception | Error invalid){throw invalidWecomToken();}
    }
    private static JsonNode readWecomJson(String encoded)throws java.io.IOException {
        byte[] bytes=Base64.getUrlDecoder().decode(encoded);
        if(!Base64.getUrlEncoder().withoutPadding().encodeToString(bytes).equals(encoded))throw invalidWecomToken();
        JsonNode result=WECOM_JSON.readTree(bytes);if(result==null || !result.isObject())throw invalidWecomToken();return result;
    }
    private static String text(JsonNode object,String name) {
        JsonNode value=object.get(name);if(value==null || !value.isTextual())throw invalidWecomToken();return value.textValue();
    }
    private static long integer(JsonNode object,String name) {
        JsonNode value=object.get(name);if(value==null || !value.isIntegralNumber() || !value.canConvertToLong())throw invalidWecomToken();return value.longValue();
    }
    private static Instant parseWecomInstant(String value) {
        Instant instant=Instant.parse(value);if(!instant.toString().equals(value))throw invalidWecomToken();return instant;
    }
    private static Instant ceilSecond(Instant value){return value.getNano()==0?value:Instant.ofEpochSecond(Math.addExact(value.getEpochSecond(),1));}
    private static IllegalArgumentException invalidWecomToken(){return new IllegalArgumentException("企微会话令牌无效");}

    public JwtTokenPair issue(long userId, String username, String tenantCode, List<String> permissions) {
        return issue(userId, username, tenantCode, permissions, "password");
    }

    /** 仅认证工厂已提交的公共身份可签发；该凭据不是企业或平台access。 */
    public String issueIdentityTicket(AuthService.IdentityTicketScope scope) {
        if (scope == null) throw new IllegalArgumentException("公共身份票据来源缺失");
        scope.consume();
        var builder = Jwts.builder().subject(scope.username()).claim("uid", scope.userId())
            .claim("typ", "identity_only").claim("credentialVersionPresent", scope.credentialVersion() != null)
            .claim("challengeId", scope.challengeId().toString())
            .claim("issuedAtIso", scope.issuedAt().toString()).claim("expiresAtIso", scope.expiresAt().toString())
            .issuedAt(Date.from(scope.issuedAt())).expiration(Date.from(ceilSecond(scope.expiresAt())));
        if (scope.credentialVersion() != null) builder.claim("credentialVersion", scope.credentialVersion());
        return builder.signWith(secretKey).compact();
    }

    public Instant identityTicketExpiry(Instant issuedAt) {
        if (issuedAt == null || accessExpirationMillis <= 0) throw new IllegalArgumentException("公共身份票据期限无效");
        return issuedAt.plusMillis(accessExpirationMillis);
    }

    public record PlatformPasswordDurations(long accessMillis, long refreshMillis) { }

    public PlatformPasswordDurations platformPasswordDurations() {
        if (accessExpirationMillis <= 0 || refreshExpirationMillis <= 0) {
            throw new IllegalStateException("平台会话时长不可核");
        }
        return new PlatformPasswordDurations(accessExpirationMillis, refreshExpirationMillis);
    }

    public record IdentityTicketFacts(long userId, String username, String credentialVersion, UUID challengeId,
        Instant issuedAt, Instant expiresAt) {
        @Override public String toString() { return "IdentityTicketFacts[身份事实已隐藏]"; }
    }

    public record PasswordTicket(long userId, String username, String tenantCode, UUID sessionId,
        long refreshGeneration, Instant issuedAt, Instant expiresAt, boolean refresh) {
        @Override public String toString() { return "PasswordTicket[会话事实已隐藏]"; }
    }

    public JwtTokenPair issuePasswordSession(AuthService.PasswordTokenScope scope) {
        if (scope == null) throw new IllegalArgumentException("密码会话签发来源缺失");
        scope.consume();
        String access = passwordToken(scope, false);
        String refresh = passwordToken(scope, true);
        return new JwtTokenPair(access, refresh, Duration.between(scope.accessIssuedAt(), scope.accessExpiresAt()).toSeconds());
    }

    /** 只签原设备会话既有期限的本企access；不重发refresh。 */
    public String issuePasswordHomeAccess(AuthService.PasswordTokenScope scope) {
        if (scope == null) throw new IllegalArgumentException("密码会话签发来源缺失");
        scope.consume();
        return passwordToken(scope, false);
    }

    /** 原企微access声明仅由已核设备会话的封闭回本企范围提供。 */
    public String issueWecomHomeAccess(AuthService.WecomHomeReturnScope scope) {
        if (scope == null) throw new IllegalArgumentException("企微会话签发来源缺失");
        return buildWecomToken(scope.claimForSigning());
    }

    private String passwordToken(AuthService.PasswordTokenScope scope, boolean refresh) {
        Instant issued = scope.accessIssuedAt();
        Instant expires = refresh ? scope.refreshExpiresAt() : scope.accessExpiresAt();
        var builder = Jwts.builder().subject(scope.username()).claim("uid", scope.userId())
            .claim("typ", refresh ? "password_refresh" : "password_access")
            .claim("tenant", scope.tenantCode()).claim("sid", scope.sessionId().toString())
            .claim("generation", scope.refreshGeneration()).claim("issuedAtIso", issued.toString())
            .claim("permanent", expires == null).issuedAt(Date.from(issued));
        if (expires != null) builder.claim("expiresAtIso", expires.toString()).expiration(Date.from(ceilSecond(expires)));
        return builder.signWith(secretKey).compact();
    }

    public PasswordTicket parsePasswordTicket(String token, boolean refresh) {
        Claims claims = parse(token);
        Number user = claims.get("uid", Number.class), generation = claims.get("generation", Number.class);
        String username = claims.getSubject(), tenant = claims.get("tenant", String.class);
        Boolean permanent = claims.get("permanent", Boolean.class);
        Date issuedDate = claims.getIssuedAt();
        UUID sessionId;
        Instant issued;
        Instant expires = null;
        try {
            sessionId = UUID.fromString(claims.get("sid", String.class));
            issued = Instant.parse(claims.get("issuedAtIso", String.class));
            if (Boolean.FALSE.equals(permanent)) expires = Instant.parse(claims.get("expiresAtIso", String.class));
        } catch (RuntimeException invalid) { throw new IllegalArgumentException("密码会话凭据无效"); }
        if (!(refresh ? "password_refresh" : "password_access").equals(claims.get("typ", String.class))
            || user == null || user.longValue() <= 0 || generation == null || generation.longValue() < 0
            || username == null || username.isBlank() || tenant == null || tenant.isBlank()
            || sessionId.equals(new UUID(0, 0)) || permanent == null || (!refresh && permanent)
            || issuedDate == null || issuedDate.toInstant().getEpochSecond() != issued.getEpochSecond()
            || issued.isAfter(Instant.now()) || (permanent && (claims.getExpiration() != null || claims.get("expiresAtIso") != null))
            || (!permanent && (expires == null || claims.getExpiration() == null || !expires.isAfter(issued)
                || !claims.getExpiration().toInstant().equals(ceilSecond(expires))))) {
            throw new IllegalArgumentException("密码会话凭据无效");
        }
        return new PasswordTicket(user.longValue(), username, tenant, sessionId, generation.longValue(), issued, expires, refresh);
    }

    public IdentityTicketFacts parseIdentityTicket(String token) {
        Claims claims = parse(token);
        Number user = claims.get("uid", Number.class);
        Boolean present = claims.get("credentialVersionPresent", Boolean.class);
        String version = claims.get("credentialVersion", String.class);
        Date issuedAt = claims.getIssuedAt();
        String username = claims.getSubject();
        UUID challenge;
        Instant issued;
        Instant expires;
        try {
            challenge = UUID.fromString(claims.get("challengeId", String.class));
            issued = Instant.parse(claims.get("issuedAtIso", String.class));
            expires = Instant.parse(claims.get("expiresAtIso", String.class));
        } catch (RuntimeException invalid) { throw new IllegalArgumentException("公共身份票据无效"); }
        if (!"identity_only".equals(claims.get("typ", String.class)) || user == null || user.longValue() <= 0
            || username == null || !username.matches("[A-Za-z0-9_]{1,64}") || present == null
            || present != (version != null) || (version != null && (version.isBlank() || version.length() > 64))
            || issuedAt == null || claims.getExpiration() == null || issuedAt.after(new Date())
            || challenge.equals(new UUID(0, 0)) || !expires.isAfter(issued)
            || issuedAt.toInstant().getEpochSecond() != issued.getEpochSecond()
            || !claims.getExpiration().toInstant().equals(ceilSecond(expires)) || !Instant.now().isBefore(expires)) {
            throw new IllegalArgumentException("公共身份票据无效");
        }
        return new IdentityTicketFacts(user.longValue(), username, version, challenge, issued, expires);
    }

    public JwtTokenPair issueWecom(long userId, String username, String tenantCode, List<String> permissions) {
        return issue(userId, username, tenantCode, permissions, "wecom", false);
    }

    public JwtTokenPair issue(
        long userId, String username, String tenantCode, List<String> permissions, String authenticationSource
    ) {
        return issue(userId, username, tenantCode, permissions, authenticationSource, false);
    }

    public JwtTokenPair issue(
        long userId, String username, String tenantCode, List<String> permissions, String authenticationSource, boolean forceChangePassword
    ) {
        String accessToken = buildToken(userId, username, tenantCode, permissions, accessExpirationMillis, "access", authenticationSource, forceChangePassword);
        String refreshToken = buildToken(userId, username, tenantCode, permissions, refreshExpirationMillis, "refresh", authenticationSource, forceChangePassword);
        return new JwtTokenPair(accessToken, refreshToken, accessExpirationMillis / 1000);
    }

    public JwtUserPrincipal parseAccessToken(String token) {
        Claims claims = parse(token);
        String type = claims.get("typ", String.class);
        if (!"access".equals(type) && !"cross_access".equals(type)) {
            throw new IllegalArgumentException("Token 类型不正确");
        }
        return principalFromClaims(claims);
    }

    public JwtUserPrincipal parseRefreshToken(String token) {
        return parseRefreshTokenFacts(token).principal();
    }

    /** 已验签的旧刷新凭据及其原签发时刻；不包含令牌正文。 */
    public record RefreshTokenFacts(JwtUserPrincipal principal, Instant issuedAt) { }

    public RefreshTokenFacts parseRefreshTokenFacts(String token) {
        Claims claims = parse(token);
        Date issuedAt = claims.getIssuedAt();
        if (!"refresh".equals(claims.get("typ", String.class)) || issuedAt == null
            || claims.getExpiration() == null || issuedAt.after(new Date())) {
            throw new IllegalArgumentException("Token 类型不正确");
        }
        return new RefreshTokenFacts(principalFromClaims(claims), issuedAt.toInstant());
    }

    public JwtTokenPair issueCrossTenantAccess(
        long userId,
        String username,
        String sourceTenantCode,
        String targetTenantCode,
        long crossAuthorizationId,
        List<String> permissions
    ) {
        var authentication = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.isAuthenticated()
            && authentication.getPrincipal() instanceof JwtUserPrincipal principal
            && "password-session".equals(principal.authenticationSource())) {
            var session = principal.passwordSession();
            Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
            if (principal.isCrossTenant() || session == null || session.accessExpiresAt() == null
                || principal.userId() != userId || !principal.username().equals(username)
                || !targetTenantCode.equals(principal.tenantCode()) || !targetTenantCode.equals(principal.homeTenantCode())
                || sourceTenantCode.equals(targetTenantCode) || crossAuthorizationId <= 0
                || crossAccessExpirationMillis <= 0 || !now.isBefore(session.accessExpiresAt())) {
                throw new IllegalArgumentException("跨企业会话来源无效");
            }
            Instant expires = now.plusMillis(crossAccessExpirationMillis);
            if (expires.isAfter(session.accessExpiresAt())) expires = session.accessExpiresAt();
            String access = Jwts.builder().subject(username).claim("uid", userId)
                .claim("tenant", sourceTenantCode).claim("homeTenant", targetTenantCode)
                .claim("crossAuthorizationId", crossAuthorizationId).claim("permissions", permissions)
                .claim("typ", "cross_access").claim("authenticationSource", "password-session")
                .claim("forceChangePassword", principal.forceChangePassword())
                .claim("passwordSessionId", session.sessionId().toString())
                .claim("issuedAtIso", now.toString()).claim("expiresAtIso", expires.toString())
                .issuedAt(Date.from(now)).expiration(Date.from(ceilSecond(expires))).signWith(secretKey).compact();
            return new JwtTokenPair(access, null, Duration.between(now, expires).toSeconds());
        }
        if (authentication != null && authentication.isAuthenticated()
            && authentication.getPrincipal() instanceof JwtUserPrincipal principal
            && "wecom-session".equals(principal.authenticationSource())) {
            if (principal.isCrossTenant() || principal.wecomSession()==null || principal.userId()!=userId
                || !principal.username().equals(username) || !targetTenantCode.equals(principal.tenantCode())
                || !targetTenantCode.equals(principal.homeTenantCode()) || sourceTenantCode.equals(targetTenantCode)
                || crossAuthorizationId<=0 || crossAccessExpirationMillis<=0
                || !(org.springframework.web.context.request.RequestContextHolder.getRequestAttributes()
                    instanceof org.springframework.web.context.request.ServletRequestAttributes attributes)) {
                throw new IllegalArgumentException("跨企业会话来源无效");
            }
            String header=attributes.getRequest().getHeader("Authorization");
            if(header==null || !header.startsWith("Bearer "))throw new IllegalArgumentException("跨企业会话来源无效");
            var home=parseWecomAccessToken(header.substring(7));
            Instant now=Instant.now().truncatedTo(ChronoUnit.MICROS);
            if(home.userId()!=userId || !home.globalUsername().equals(username) || !home.tenantCode().equals(targetTenantCode)
                || !home.sessionId().equals(principal.wecomSession().sessionId()))throw new IllegalArgumentException("跨企业会话来源无效");
            Instant expires=now.plusMillis(crossAccessExpirationMillis);
            if(expires.isAfter(home.expiresAt()))expires=home.expiresAt();
            if(!expires.isAfter(now))throw new IllegalArgumentException("跨企业会话来源无效");
            String access=Jwts.builder().subject(username).claim("uid",userId).claim("tenant",sourceTenantCode)
                .claim("homeTenant",targetTenantCode).claim("crossAuthorizationId",crossAuthorizationId)
                .claim("permissions",permissions).claim("typ","cross_access").claim("authenticationSource","wecom-session")
                .claim("forceChangePassword",false).claim("wecomSessionId",home.sessionId().toString())
                .claim("wecomSessionIssuedAt",home.sessionIssuedAt().toString())
                .claim("wecomTokenIssuedAt",home.tokenIssuedAt().toString()).claim("wecomTokenExpiresAt",home.expiresAt().toString())
                .claim("issuedAtIso",now.toString()).claim("expiresAtIso",expires.toString())
                .issuedAt(Date.from(now)).expiration(Date.from(ceilSecond(expires))).signWith(secretKey).compact();
            return new JwtTokenPair(access,null,Duration.between(now,expires).toSeconds());
        }
        if (authentication != null && authentication.isAuthenticated()
            && authentication.getPrincipal() instanceof JwtUserPrincipal principal
            && "wecom".equals(principal.authenticationSource()) && !principal.isCrossTenant()
            && principal.userId()==userId && principal.username().equals(username)
            && targetTenantCode.equals(principal.tenantCode()) && targetTenantCode.equals(principal.homeTenantCode())
            && !sourceTenantCode.equals(targetTenantCode) && crossAuthorizationId>0 && crossAccessExpirationMillis>0) {
            String accessToken=buildToken(userId,username,sourceTenantCode,permissions,crossAccessExpirationMillis,
                "cross_access",targetTenantCode,crossAuthorizationId,"wecom",false);
            return new JwtTokenPair(accessToken,null,crossAccessExpirationMillis/1000);
        }
        throw new IllegalArgumentException("跨企业会话来源无效");
    }

    /** 验签后判断入口；返回类型本身不构成身份或权限证明。 */
    String verifiedAccessType(String token) {
        return Jwts.parser().verifyWith(secretKey).clock(() -> Date.from(Instant.EPOCH)).build()
            .parseSignedClaims(token).getPayload().get("typ", String.class);
    }

    public record CrossPasswordTicket(JwtUserPrincipal principal, UUID sessionId, Instant issuedAt, Instant expiresAt) {
        @Override public String toString() { return "CrossPasswordTicket[会话事实已隐藏]"; }
    }

    public record CrossWecomTicket(JwtUserPrincipal principal, WecomSessionTokenClaims home, Instant expiresAt) {
        @Override public String toString() { return "CrossWecomTicket[会话事实已隐藏]"; }
    }

    public CrossWecomTicket parseCrossWecomTicket(String token) {
        Claims claims=parse(token);
        if(!"cross_access".equals(claims.get("typ",String.class))
            || !"wecom-session".equals(claims.get("authenticationSource",String.class)))throw new IllegalArgumentException("跨企业会话凭据无效");
        try {
            var principal=principalFromClaims(claims);
            Instant issued=Instant.parse(claims.get("issuedAtIso",String.class));
            Instant expires=Instant.parse(claims.get("expiresAtIso",String.class));
            Date issuedDate=claims.getIssuedAt(),expiration=claims.getExpiration();
            UUID session=UUID.fromString(claims.get("wecomSessionId",String.class));
            var home=new WecomSessionTokenClaims(principal.userId(),principal.username(),principal.homeTenantCode(),session,
                Instant.parse(claims.get("wecomSessionIssuedAt",String.class)),
                Instant.parse(claims.get("wecomTokenIssuedAt",String.class)),
                Instant.parse(claims.get("wecomTokenExpiresAt",String.class)),WecomSessionTokenClaims.Kind.ACCESS);
            if(principal.tenantCode()==null || principal.tenantCode().equals(principal.homeTenantCode())
                || principal.crossAuthorizationId()==null || principal.crossAuthorizationId()<=0 || principal.permissions()==null
                || issuedDate==null || expiration==null || issued.isAfter(Instant.now()) || !Instant.now().isBefore(expires)
                || !expires.isAfter(issued) || expires.isAfter(home.expiresAt())
                || issuedDate.toInstant().getEpochSecond()!=issued.getEpochSecond()
                || !expiration.toInstant().equals(ceilSecond(expires)))throw new IllegalArgumentException();
            return new CrossWecomTicket(principal,home,expires);
        }catch(RuntimeException invalid){throw new IllegalArgumentException("跨企业会话凭据无效");}
    }

    public CrossPasswordTicket parseCrossPasswordTicket(String token) {
        Claims claims = parse(token);
        if (!"cross_access".equals(claims.get("typ", String.class))
            || !"password-session".equals(claims.get("authenticationSource", String.class))) {
            throw new IllegalArgumentException("跨企业会话凭据无效");
        }
        try {
            var principal = principalFromClaims(claims);
            UUID sessionId = UUID.fromString(claims.get("passwordSessionId", String.class));
            Date issued = claims.getIssuedAt(), expires = claims.getExpiration();
            Instant preciseIssued = Instant.parse(claims.get("issuedAtIso", String.class));
            Instant preciseExpires = Instant.parse(claims.get("expiresAtIso", String.class));
            if (principal.userId() <= 0 || principal.username() == null || principal.username().isBlank()
                || principal.tenantCode() == null || principal.homeTenantCode() == null
                || principal.tenantCode().equals(principal.homeTenantCode()) || principal.crossAuthorizationId() == null
                || principal.crossAuthorizationId() <= 0 || principal.permissions() == null
                || sessionId.equals(new UUID(0, 0)) || issued == null || expires == null
                || issued.after(new Date()) || !preciseExpires.isAfter(preciseIssued)
                || issued.toInstant().getEpochSecond() != preciseIssued.getEpochSecond()
                || !expires.toInstant().equals(ceilSecond(preciseExpires)) || !Instant.now().isBefore(preciseExpires)) {
                throw new IllegalArgumentException("跨企业会话凭据无效");
            }
            return new CrossPasswordTicket(principal, sessionId, preciseIssued, preciseExpires);
        } catch (RuntimeException invalid) { throw new IllegalArgumentException("跨企业会话凭据无效"); }
    }

    private String buildToken(
        long userId,
        String username,
        String tenantCode,
        List<String> permissions,
        long expirationMillis,
        String type
    ) {
        return buildToken(userId, username, tenantCode, permissions, expirationMillis, type, tenantCode, null, "password", false);
    }

    private String buildToken(
        long userId,
        String username,
        String tenantCode,
        List<String> permissions,
        long expirationMillis,
        String type,
        String authenticationSource
    ) {
        return buildToken(userId, username, tenantCode, permissions, expirationMillis, type, authenticationSource, false);
    }

    private String buildToken(
        long userId, String username, String tenantCode, List<String> permissions, long expirationMillis, String type,
        String authenticationSource, boolean forceChangePassword
    ) {
        return buildToken(userId, username, tenantCode, permissions, expirationMillis, type, tenantCode, null, authenticationSource, forceChangePassword);
    }

    private String buildToken(
        long userId,
        String username,
        String tenantCode,
        List<String> permissions,
        long expirationMillis,
        String type,
        String homeTenantCode,
        Long crossAuthorizationId,
        String authenticationSource,
        boolean forceChangePassword
    ) {
        Instant now = Instant.now();
        return Jwts.builder()
            .subject(username)
            .claim("uid", userId)
            .claim("tenant", tenantCode)
            .claim("permissions", permissions)
            .claim("typ", type)
            .claim("homeTenant", homeTenantCode)
            .claim("crossAuthorizationId", crossAuthorizationId)
            .claim("authenticationSource", authenticationSource)
            .claim("forceChangePassword", forceChangePassword)
            .issuedAt(Date.from(now))
            .expiration(Date.from(now.plusMillis(expirationMillis)))
            .signWith(secretKey)
            .compact();
    }

    private Claims parse(String token) {
        return Jwts.parser()
            .verifyWith(secretKey)
            .build()
            .parseSignedClaims(token)
            .getPayload();
    }

    @SuppressWarnings("unchecked")
    private JwtUserPrincipal principalFromClaims(Claims claims) {
        Number crossAuthorizationId = claims.get("crossAuthorizationId", Number.class);
        String authenticationSource = claims.get("authenticationSource", String.class);
        Boolean forceChangePassword = claims.get("forceChangePassword", Boolean.class);
        return new JwtUserPrincipal(
            ((Number) claims.get("uid")).longValue(),
            claims.getSubject(),
            claims.get("tenant", String.class),
            (List<String>) claims.get("permissions", List.class),
            claims.get("homeTenant", String.class),
            crossAuthorizationId == null ? null : crossAuthorizationId.longValue(),
            authenticationSource == null ? "password" : authenticationSource,
            forceChangePassword == null || forceChangePassword
        );
    }
}
