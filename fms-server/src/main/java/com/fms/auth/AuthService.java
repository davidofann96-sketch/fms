package com.fms.auth;

import com.fms.audit.AuditService;
import com.fms.audit.TenantBusinessAuditPort.AuditEventIdentity;
import com.fms.common.exception.BusinessException;
import com.fms.security.JwtTokenPair;
import com.fms.security.JwtTokenService;
import com.fms.security.JwtUserPrincipal;
import com.fms.tenant.TenantCodeValidator;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantLifecycleFenceState;
import com.fms.tenant.TenantLifecycleWriteGuard;
import com.fms.tenant.TenantStatus;
import com.fms.tenant.PlatformIdentityLoginAuditWriter;
import com.fms.tenant.PlatformCreationArchivePrefetcher.ArchiveSnapshotChanged;
import com.fms.tenant.TenantDirectoryMapper;
import com.fms.tenant.TenantDirectoryRow;
import com.fms.tenant.TenantService;
import com.fms.tenant.TenantTableRouteService.AuditSourceColumns;
import jakarta.servlet.http.HttpServletRequest;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Types;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.TreeSet;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.datasource.ConnectionHolder;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

@Service
public class AuthService {
    private static final int MAX_FAIL_COUNT = 5;
    private static final String SYSTEM_TENANT_CODE = "system";
    public static final String PASSWORD_IDLE_LOGOUT_MESSAGE = "长时间未操作，已自动退出";

    private final TenantLifecycleWriteGuard lifecycleWriteGuard;
    private final PasswordEncoder passwordEncoder;
    private final JwtTokenService jwtTokenService;
    private final AuditService auditService;
    private final TenantDirectoryMapper directoryMapper;
    private final PlatformIdentityLoginAuditWriter identityLoginAuditWriter;
    private final PublicIdentityAuthenticationMapper identityAuthenticationMapper;
    private final PlatformIdentityProfileMapper platformProfileMapper;
    private final PlatformIdentityCredentialMapper platformCredentialMapper;
    private final CurrentTenantMemberReader currentTenantMemberReader;
    private final CurrentTenantUserFactsReader currentTenantUserFactsReader;
    private final CurrentTenantEffectivePermissionsReader currentTenantPermissionsReader;
    private final DataSource primaryDataSource;
    private PrimaryTransactionContexts publicLoginContexts;
    private org.mybatis.spring.SqlSessionTemplate publicLoginSessions;
    private org.springframework.transaction.support.TransactionTemplate publicLoginTransaction;
    private JdbcPasswordSessionRepository passwordSessions;
    private PasswordChangeAuditWriter passwordChangeAuditWriter;
    private com.fms.wecom.WecomRecoveryProofs wecomRecoveryProofs;
    private com.fms.tenant.TenantLifecycleFenceRepository sessionHomeLifecycle;

    @Autowired
    void setSessionHomeLifecycle(com.fms.tenant.TenantLifecycleFenceRepository lifecycle) {
        this.sessionHomeLifecycle = java.util.Objects.requireNonNull(lifecycle);
    }

    @Autowired(required = false)
    void setWecomRecoveryProofs(com.fms.wecom.WecomRecoveryProofs proofs) {
        this.wecomRecoveryProofs = java.util.Objects.requireNonNull(proofs);
    }

    @Autowired
    void setPasswordChangeAuditWriter(PasswordChangeAuditWriter writer) {
        this.passwordChangeAuditWriter = java.util.Objects.requireNonNull(writer);
    }
    private jakarta.validation.Validator loginValidator;
    private WecomSessionSourceVerifier wecomSessionSourceVerifier;

    @Autowired(required = false)
    void setWecomSessionSourceVerifier(WecomSessionSourceVerifier verifier) {
        this.wecomSessionSourceVerifier = java.util.Objects.requireNonNull(verifier);
    }

    @Autowired
    void setLoginValidator(jakarta.validation.Validator validator) {
        this.loginValidator = java.util.Objects.requireNonNull(validator);
    }

    private record EmailLoginInput(@jakarta.validation.constraints.NotBlank @jakarta.validation.constraints.Email String value) { }

    @Autowired
    void setPasswordSessions(JdbcPasswordSessionRepository sessions) {
        this.passwordSessions = java.util.Objects.requireNonNull(sessions);
    }

    @Autowired
    void setPublicLoginInfrastructure(PrimaryTransactionContexts contexts,
        org.springframework.transaction.PlatformTransactionManager manager,
        org.mybatis.spring.SqlSessionTemplate sessions) {
        this.publicLoginContexts = java.util.Objects.requireNonNull(contexts);
        this.publicLoginSessions = java.util.Objects.requireNonNull(sessions);
        var transaction = new org.springframework.transaction.support.TransactionTemplate(manager);
        transaction.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.publicLoginTransaction = transaction;
    }

    @Autowired
    public AuthService(
        TenantLifecycleWriteGuard lifecycleWriteGuard,
        PasswordEncoder passwordEncoder,
        JwtTokenService jwtTokenService,
        AuditService auditService,
        TenantDirectoryMapper directoryMapper,
        PlatformIdentityLoginAuditWriter identityLoginAuditWriter,
        PublicIdentityAuthenticationMapper identityAuthenticationMapper,
        PlatformIdentityProfileMapper platformProfileMapper,
        PlatformIdentityCredentialMapper platformCredentialMapper,
        CurrentTenantMemberReader currentTenantMemberReader,
        CurrentTenantUserFactsReader currentTenantUserFactsReader,
        CurrentTenantEffectivePermissionsReader currentTenantPermissionsReader,
        DataSource primaryDataSource
    ) {
        this.lifecycleWriteGuard = lifecycleWriteGuard;
        this.passwordEncoder = passwordEncoder;
        this.jwtTokenService = jwtTokenService;
        this.auditService = auditService;
        this.directoryMapper = directoryMapper;
        this.identityLoginAuditWriter = identityLoginAuditWriter;
        this.identityAuthenticationMapper = identityAuthenticationMapper;
        this.platformProfileMapper = platformProfileMapper;
        this.platformCredentialMapper = platformCredentialMapper;
        this.currentTenantMemberReader = currentTenantMemberReader;
        this.currentTenantUserFactsReader = currentTenantUserFactsReader;
        this.currentTenantPermissionsReader = currentTenantPermissionsReader;
        this.primaryDataSource = primaryDataSource;
    }

    public AuthService(
        AuthUserRepository userRepository,
        TenantLifecycleWriteGuard lifecycleWriteGuard,
        TenantService tenantService,
        PasswordEncoder passwordEncoder,
        JwtTokenService jwtTokenService,
        AuditService auditService,
        TenantDirectoryMapper directoryMapper,
        PlatformIdentityLoginAuditWriter identityLoginAuditWriter
    ) {
        this(lifecycleWriteGuard, passwordEncoder, jwtTokenService, auditService,
            directoryMapper, identityLoginAuditWriter, null, null, null, null, null, null, null);
    }

    public AuthService(
        AuthUserRepository userRepository,
        TenantLifecycleWriteGuard lifecycleWriteGuard,
        TenantService tenantService,
        PasswordEncoder passwordEncoder,
        JwtTokenService jwtTokenService,
        AuditService auditService
    ) {
        this(userRepository, lifecycleWriteGuard, tenantService, passwordEncoder, jwtTokenService, auditService,
            null, null);
    }

    public AuthLoginResponse login(AuthLoginRequest request) {
        if (request == null || request.method() == null) throw loginFailure();
        if (TransactionSynchronizationManager.isActualTransactionActive()
            || TransactionSynchronizationManager.isSynchronizationActive()) {
            throw new TenantLifecycleFenceException("公共登录必须从无事务入口开始");
        }
        byte[] accountBytes = loginAccountBytes(request.account());
        requireIdentityAuthenticationInfrastructure();
        if (publicLoginContexts == null || publicLoginTransaction == null || publicLoginSessions == null || passwordSessions == null) {
            throw new TenantLifecycleFenceException("公共登录主事务未配置");
        }
        byte[] key;
        try {
            key = switch (request.method()) {
                case USERNAME -> LoginIdentityKeys.username(request.account());
                case PHONE -> LoginIdentityKeys.phone(request.account());
                case EMAIL -> {
                    if (loginValidator == null) throw new TenantLifecycleFenceException("邮箱认证格式校验未配置");
                    if (!loginValidator.validate(new EmailLoginInput(request.account())).isEmpty()) {
                        throw new IllegalArgumentException("邮箱格式无效");
                    }
                    yield LoginIdentityKeys.email(request.account());
                }
            };
        } catch (IllegalArgumentException invalid) {
            identityLoginAuditWriter.appendUnknownLogin(unknownPublicLoginAuditIntent(accountBytes));
            throw loginFailure();
        }
        PublicLoginResult result = publicLoginContexts.execute(publicLoginTransaction,
            status -> authenticatePublicPassword(request, key));
        if (result == null) throw new TenantLifecycleFenceException("公共认证提交结果不可核");
        if (result.kind() == PublicLoginKind.UNKNOWN) {
            identityLoginAuditWriter.appendUnknownLogin(unknownPublicLoginAuditIntent(accountBytes));
            throw loginFailure();
        }
        if (result.kind() == PublicLoginKind.LOCKED) {
            throw new BusinessException(2004, "账号已锁定", HttpStatus.FORBIDDEN);
        }
        if (result.kind() != PublicLoginKind.SUCCESS) throw loginFailure();
        String ticket = jwtTokenService.issueIdentityTicket(new IdentityTicketScope(result));
        if (SYSTEM_TENANT_CODE.equalsIgnoreCase(request.tenantCode())) {
            AuthLoginResponse platform = tryPlatformSession(ticket);
            if (platform == null) throw new BusinessException(2007, "平台身份不可用", HttpStatus.UNAUTHORIZED);
            return platform;
        }
        var ticketFacts = jwtTokenService.parseIdentityTicket(ticket);
        AuthLoginResponse selection = publicLoginContexts.execute(publicLoginTransaction, status -> {
            GlobalLoginIdentityCoverage.requireKnown(CurrentTenantMemberReader.requireTransaction(primaryDataSource).getConnection());
            return currentIdentitySelection(publicLoginMapper(), ticketFacts, ticket);
        });
        if (selection == null) throw new TenantLifecycleFenceException("公共成员结果不可核");
        if (selection.tenants().size() == 1) {
            return selectTenant(new AuthSelectTenantRequest(ticket, selection.tenants().getFirst().tenantCode()), true);
        }
        return selection;
    }

    private AuthLoginResponse tryPlatformSession(String identityToken) {
        var ticket = jwtTokenService.parseIdentityTicket(identityToken);
        return publicLoginContexts.execute(publicLoginTransaction, status -> {
            var identities = publicLoginMapper();
            GlobalLoginIdentityCoverage.requireKnown(CurrentTenantMemberReader.requireTransaction(primaryDataSource).getConnection());
            var profiles = publicLoginSessions.getMapper(PlatformIdentityProfileMapper.class).lockCurrent(ticket.userId());
            if (profiles == null || profiles.size() > 1) throw new TenantLifecycleFenceException("平台身份资料不可核");
            if (profiles.isEmpty()) return null;
            var profile = profiles.getFirst();
            if (profile == null || !Long.valueOf(ticket.userId()).equals(profile.userId())
                || !Arrays.equals(profile.usernameBytes(), LoginIdentityKeys.username(ticket.username()))
                || !Integer.valueOf(1).equals(profile.enabled()) || !Integer.valueOf(0).equals(profile.deleted())) {
                throw new BusinessException(2003, "账号已停用", HttpStatus.FORBIDDEN);
            }
            PublicIdentitySecurityStateRow state = lockCurrentIdentityForLoginTicket(identities, ticket);
            var challenge = identities.lockPublicLoginChallenge(uuidBytes(ticket.challengeId()));
            Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
            requirePublicChallenge(ticket, challenge, now);
            var durations = jwtTokenService.platformPasswordDurations();
            var policy = PasswordSessionPolicy.platform(durations.accessMillis(), durations.refreshMillis());
            var auditWritten = requirePublicLoginAuditBeforeCommit();
            if (identities.consumePublicLoginChallenge(uuidBytes(ticket.challengeId()), ticket.userId()) != 1) {
                throw new TenantLifecycleFenceException("公共身份票据消费失败");
            }
            var session = new PasswordSessionState(UUID.randomUUID(), ticket.userId(), PasswordSessionState.Kind.PLATFORM,
                null, null, policy, state.getPasswordChangedAtIso(), now, now, policy.accessExpiresAt(now),
                policy.refreshExpiresAt(now), now, 0, 0, PasswordSessionState.State.ACTIVE);
            passwordSessions.insert(session);
            Connection connection = CurrentTenantMemberReader.requireTransaction(primaryDataSource).getConnection();
            JwtTokenPair pair;
            try (var original = publicLoginContexts.requireCurrent();
                 var signing = new PasswordTokenScope(session, profile.username(), original, connection)) {
                pair = jwtTokenService.issuePasswordSession(signing);
            }
            AuthLoginResponse response = loginResponse(ticket.userId(), profile.username(), profile.realName(),
                SYSTEM_TENANT_CODE, List.of(systemTenant(state)), profile.permissions(), requiresPasswordChange(state), pair);
            appendKnownLoginAudit("AUTH_LOGIN_SUCCESS", "PLATFORM_USER", ticket.userId(), profile.usernameBytes(), profile.realName(),
                ticket.userId(), profile.usernameBytes(), "AUTH_USER", profile.usernameBytes(), "{}", "{}");
            auditWritten.set(true);
            return response;
        });
    }

    public AuthLoginResponse selectTenant(AuthSelectTenantRequest request) {
        return selectTenant(request, false);
    }

    private AuthLoginResponse selectTenant(AuthSelectTenantRequest request, boolean automatic) {
        if (request == null || publicLoginContexts == null || publicLoginTransaction == null || passwordSessions == null) {
            throw new TenantLifecycleFenceException("密码选企能力未配置");
        }
        JwtTokenService.IdentityTicketFacts ticket;
        try { ticket = jwtTokenService.parseIdentityTicket(request.identityToken()); }
        catch (RuntimeException invalid) { throw new BusinessException(2007, "登录已失效，请重新登录", HttpStatus.UNAUTHORIZED); }
        TenantCodeValidator.requireValid(request.tenantCode());
        if (automatic && SYSTEM_TENANT_CODE.equalsIgnoreCase(request.tenantCode())) {
            throw new TenantLifecycleFenceException("公共身份不能凭企业选择取得平台能力");
        }
        Long expectedTenantId = automatic ? null : requireExplicitTenantSelection(ticket, request.tenantCode());
        AuthLoginResponse response = publicLoginContexts.execute(publicLoginTransaction,
            status -> selectTenantInTransaction(ticket, request, expectedTenantId));
        if (response == null) throw new TenantLifecycleFenceException("企业会话提交结果不可核");
        return response;
    }

    /** 先核本人的公共票据和成员边，结束公共事务后才按原锁序读取目标企业。 */
    private long requireExplicitTenantSelection(JwtTokenService.IdentityTicketFacts ticket, String tenantCode) {
        Long tenantId = publicLoginContexts.execute(publicLoginTransaction, status -> {
            GlobalLoginIdentityCoverage.requireKnown(CurrentTenantMemberReader.requireTransaction(primaryDataSource).getConnection());
            var identities = publicLoginMapper();
            lockCurrentIdentityForLoginTicket(identities, ticket);
            requireOpenPublicLoginChallenge(identities, ticket);
            if (SYSTEM_TENANT_CODE.equalsIgnoreCase(tenantCode)) {
                throw new BusinessException(2003, "账号已停用", HttpStatus.FORBIDDEN);
            }
            Long candidate = identities.selectActiveLoginMembershipTenantId(ticket.userId(), tenantCode);
            if (candidate == null) throw new BusinessException(2003, "账号已停用", HttpStatus.FORBIDDEN);
            return candidate;
        });
        if (tenantId == null || tenantId <= 0) throw new TenantLifecycleFenceException("选企成员事实不可核");
        return tenantId;
    }

    private AuthLoginResponse selectTenantInTransaction(JwtTokenService.IdentityTicketFacts ticket,
        AuthSelectTenantRequest request, Long expectedTenantId) {
        String tenantCode = request.tenantCode();
        boolean automatic = expectedTenantId == null;
        PublicIdentityAuthenticationMapper identities = publicLoginMapper();
        GlobalLoginIdentityCoverage.requireKnown(CurrentTenantMemberReader.requireTransaction(primaryDataSource).getConnection());
        try (var original = publicLoginContexts.requireCurrent()) {
            Connection connection = CurrentTenantMemberReader.requireTransaction(primaryDataSource).getConnection();
            original.assertBound(connection);
            TenantLifecycleFenceState lifecycle;
            try {
                lifecycle = lifecycleWriteGuard.lockForEnabledPasswordLogin(tenantCode, primaryDataSource, publicLoginSessions);
            } catch (BusinessException denied) {
                if (denied.code() != 2006) throw denied;
                original.assertBound(connection);
                if (automatic) return currentIdentitySelection(identities, ticket, request.identityToken());
                lockCurrentIdentityForLoginTicket(identities, ticket);
                requireOpenPublicLoginChallenge(identities, ticket);
                if (!expectedTenantId.equals(identities.selectActiveLoginMembershipTenantId(ticket.userId(), tenantCode))) {
                    throw new BusinessException(2003, "账号已停用", HttpStatus.FORBIDDEN);
                }
                throw denied;
            }
            original.assertBound(connection);
            TenantDirectoryRow directory = publicLoginSessions.getMapper(TenantDirectoryMapper.class).findDirectory(tenantCode);
            if (directory == null || directory.getId() == null || directory.getId() != lifecycle.tenantId()) {
                throw new TenantLifecycleFenceException("选企目录与生命周期不一致");
            }
            if (expectedTenantId != null && !expectedTenantId.equals(directory.getId())) {
                throw new TenantLifecycleFenceException("选企目标在公共核验后改变");
            }
            TenantLoginCandidateRow member = identities.lockMemberById(directory.getId(), ticket.userId());
            if (member != null && (!directory.getId().equals(member.getTenantId())
                || !Long.valueOf(ticket.userId()).equals(member.getUserId()))) {
                throw new BusinessException(2003, "账号已停用", HttpStatus.FORBIDDEN);
            }
            if (member == null || member.getEnabled() != 1 || member.getDeleted() != 0) {
                if (automatic) return currentIdentitySelection(identities, ticket, request.identityToken());
                throw new BusinessException(2003, "账号已停用", HttpStatus.FORBIDDEN);
            }
            PublicIdentitySecurityStateRow state = lockCurrentIdentityForLoginTicket(identities, ticket);
            byte[] memberBytes = member.getLoginUsername();
            String memberName = new String(memberBytes, StandardCharsets.UTF_8);
            if (!Arrays.equals(memberBytes, loginAccountBytes(memberName))) throw new TenantLifecycleFenceException("企业成员用户名原字节无效");
            List<AuthTenantResponse> tenants = tenantResponses(identities,
                publicLoginSessions.getMapper(TenantDirectoryMapper.class), ticket.userId(), state.getDefaultTenantCode());
            boolean forceChange = requiresPasswordChange(state);
            if (automatic && (tenants.size() != 1 || !tenantCode.equals(tenants.getFirst().tenantCode()))) {
                // 候选变化时保留公共票据，选择页不依赖原候选的会话配置。
                return keepIdentitySelectionOpen(identities, ticket, request.identityToken(), tenants, forceChange);
            }
            VerifiedHomeLogin proof = new VerifiedHomeLogin(primaryDataSource, directory.getId(), tenantCode,
                member.getUserId(), memberName, memberBytes);
            try (var scope = currentTenantMemberReader.openVerifiedLoginScope(proof, publicLoginSessions)) {
                TenantUserFactsRow user = currentTenantUserFactsReader.readCurrentHomeUserFacts(scope,
                    publicLoginSessions.getMapper(TenantUserFactsMapper.class));
                var permissions = currentTenantPermissionsReader.readCurrentHomePermissions(scope,
                    publicLoginSessions.getMapper(TenantRolePermissionFactsMapper.class));
                var policy = readHomePasswordSessionPolicy(scope);
                var challenge = identities.lockPublicLoginChallenge(uuidBytes(ticket.challengeId()));
                Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
                requirePublicChallenge(ticket, challenge, now);
                var auditWritten = requirePublicLoginAuditBeforeCommit();
                if (identities.consumePublicLoginChallenge(uuidBytes(ticket.challengeId()), ticket.userId()) != 1) {
                    throw new TenantLifecycleFenceException("公共身份选企能力消费失败");
                }
                var session = new PasswordSessionState(UUID.randomUUID(), ticket.userId(), PasswordSessionState.Kind.HOME,
                    directory.getId(), tenantCode, policy, state.getPasswordChangedAtIso(), now, now,
                    policy.accessExpiresAt(now), policy.refreshExpiresAt(now), now, 0, 0, PasswordSessionState.State.ACTIVE);
                passwordSessions.insert(session);
                JwtTokenPair pair;
                try (var signing = new PasswordTokenScope(session, user.getUsername(), original, connection)) {
                    pair = jwtTokenService.issuePasswordSession(signing);
                }
                List<String> effective = displayPermissions(permissions);
                AuthLoginResponse response = loginResponse(ticket.userId(), user.getUsername(), user.getRealName(),
                    tenantCode, tenants, effective, forceChange, pair);
                byte[] username = LoginIdentityKeys.username(ticket.username());
                appendKnownLoginAudit("AUTH_LOGIN_SUCCESS", "TENANT_USER", ticket.userId(), username, null,
                    ticket.userId(), username, "TENANT_USER", tenantCode.getBytes(StandardCharsets.US_ASCII), "{}", "{}");
                auditWritten.set(true);
                return response;
            } finally { proof.close(); }
        }
    }

    /** 核当前公共身份和票据后生成待选结果，实际会话由选企入口按企业锁序签发。 */
    private AuthLoginResponse currentIdentitySelection(PublicIdentityAuthenticationMapper identities,
        JwtTokenService.IdentityTicketFacts ticket, String identityToken) {
        var state = lockCurrentIdentityForLoginTicket(identities, ticket);
        var tenants = tenantResponses(identities, publicLoginSessions.getMapper(TenantDirectoryMapper.class),
            ticket.userId(), state.getDefaultTenantCode());
        return keepIdentitySelectionOpen(identities, ticket, identityToken, tenants, requiresPasswordChange(state));
    }

    private AuthLoginResponse keepIdentitySelectionOpen(PublicIdentityAuthenticationMapper identities,
        JwtTokenService.IdentityTicketFacts ticket, String identityToken, List<AuthTenantResponse> tenants,
        boolean forceChange) {
        requireOpenPublicLoginChallenge(identities, ticket);
        return identityOnlyLogin(ticket.userId(), ticket.username(), forceChange, tenants, identityToken);
    }

    private static void requireOpenPublicLoginChallenge(PublicIdentityAuthenticationMapper identities,
        JwtTokenService.IdentityTicketFacts ticket) {
        var challenge = identities.lockPublicLoginChallenge(uuidBytes(ticket.challengeId()));
        requirePublicChallenge(ticket, challenge, Instant.now().truncatedTo(ChronoUnit.MICROS));
    }

    private PublicIdentitySecurityStateRow lockCurrentIdentityForLoginTicket(PublicIdentityAuthenticationMapper identities,
        JwtTokenService.IdentityTicketFacts ticket) {
        var state = validateSecurityState(ticket.userId(), identities.lockSecurityState(ticket.userId()));
        requireCurrentGlobalLogin(identities.lockGlobalLoginKeys(ticket.userId()), ticket.userId(), ticket.username());
        if (!java.util.Objects.equals(ticket.credentialVersion(), state.getPasswordChangedAtIso())
            || (ticket.credentialVersion() != null && !ticket.issuedAt().isAfter(
                parseUtcInstant(ticket.credentialVersion(), "密码修改时间无效")))) {
            throw new BusinessException(2007, "登录已失效，请重新登录", HttpStatus.UNAUTHORIZED);
        }
        return state;
    }

    private static AuthLoginResponse identityOnlyLogin(long userId, String username, boolean forceChange,
        List<AuthTenantResponse> tenants, String ticket) {
        return new AuthLoginResponse(null, null, 0, forceChange, new AuthUserResponse(userId, username, null, null),
            tenants, List.of(), tenants.isEmpty() ? "NO_TENANT" : "SELECT_TENANT", ticket);
    }

    private static void requirePublicChallenge(JwtTokenService.IdentityTicketFacts ticket,
        PublicIdentityAuthenticationMapper.PublicLoginChallenge challenge, Instant now) {
        if (challenge == null || !Arrays.equals(challenge.challengeId(), uuidBytes(ticket.challengeId()))
            || !Long.valueOf(ticket.userId()).equals(challenge.userId())
            || !Arrays.equals(challenge.username(), LoginIdentityKeys.username(ticket.username()))
            || !java.util.Objects.equals(challenge.credentialVersion(), ticket.credentialVersion())
            || !ticket.issuedAt().toString().equals(challenge.issuedAtIso())
            || !ticket.expiresAt().toString().equals(challenge.expiresAtIso())
            || !"OPEN".equals(challenge.state()) || !Long.valueOf(0).equals(challenge.revision())
            || now.isBefore(ticket.issuedAt()) || !now.isBefore(ticket.expiresAt())) {
            throw new BusinessException(2007, "登录已失效，请重新登录", HttpStatus.UNAUTHORIZED);
        }
    }

    /** 本企密码会话的策略沿选企事务已核的目录与成员范围读取。 */
    private static PasswordSessionPolicy readHomePasswordSessionPolicy(CurrentTenantMemberReader.HomeUserReadScope loginScope) {
        String tenantCode = loginScope.getHomeTenantCode();
        TenantCodeValidator.requireValid(tenantCode);
        String table = tenantCode.toLowerCase(java.util.Locale.ROOT) + "_wecom_config";
        String sqlText = "SELECT id,jwt_expires_hours,refresh_expires_days,idle_timeout_hours,config_revision,schema_version FROM `" + table
            + "` ORDER BY id LIMIT 2 FOR SHARE";
        try (var sql = loginScope.connection().prepareStatement(sqlText); var rows = sql.executeQuery()) {
            if (!rows.next() || rows.getLong(1) != 1 || rows.wasNull()) throw new IllegalStateException();
            int access = rows.getInt(2); if (rows.wasNull()) throw new IllegalStateException();
            int refresh = rows.getInt(3); if (rows.wasNull()) throw new IllegalStateException();
            int idle = rows.getInt(4); if (rows.wasNull()) throw new IllegalStateException();
            long revision = rows.getLong(5); if (rows.wasNull() || revision <= 0) throw new IllegalStateException();
            if (!"1".equals(rows.getString(6)) || rows.next() || rows.getWarnings() != null || sql.getWarnings() != null) {
                throw new IllegalStateException();
            }
            return PasswordSessionPolicy.home(new com.fms.wecom.WecomSessionPolicy(access, refresh, idle));
        } catch (SQLException | IllegalArgumentException | IllegalStateException failure) {
            throw new TenantLifecycleFenceException("密码会话策略不可核");
        }
    }

    private record PasswordCurrent(Long tenantId, boolean platform, String tenantCode, String username, String globalUsername, String realName,
        String credentialVersion, boolean forceChangePassword, String defaultTenantCode, List<String> permissions) {
        @Override public String toString() { return "PasswordCurrent[身份事实已隐藏]"; }
    }

    private PasswordCurrent currentPasswordSubject(JwtTokenService.PasswordTicket ticket) {
        return currentPasswordSubject(ticket, false);
    }

    /** 跨企认证仅共享读取本人原企业生命周期，不取得登录写入/JVM锁。 */
    private long lockExistingSessionHome(String tenantCode) {
        if (sessionHomeLifecycle == null || sessionHomeLifecycle.lockDataSource() != primaryDataSource) {
            throw new TenantLifecycleFenceException("原企业会话生命周期来源不可核");
        }
        var home = sessionHomeLifecycle.lockForShare(tenantCode);
        if (home == null || home.tenantId() <= 0 || !tenantCode.equals(home.tenantCode())
            || home.status() != com.fms.tenant.TenantStatus.enabled) {
            throw new BusinessException(2007, "登录已失效，请重新登录", HttpStatus.UNAUTHORIZED);
        }
        return home.tenantId();
    }

    private PasswordCurrent currentPasswordSubject(JwtTokenService.PasswordTicket ticket, boolean crossSession) {
        PublicIdentityAuthenticationMapper identities = publicLoginMapper();
        GlobalLoginIdentityCoverage.requireKnown(CurrentTenantMemberReader.requireTransaction(primaryDataSource).getConnection());
        if (SYSTEM_TENANT_CODE.equals(ticket.tenantCode())) {
            var profiles = publicLoginSessions.getMapper(PlatformIdentityProfileMapper.class).lockCurrent(ticket.userId());
            if (profiles == null || profiles.size() != 1 || profiles.getFirst() == null) {
                throw new BusinessException(2007, "登录已失效，请重新登录", HttpStatus.UNAUTHORIZED);
            }
            var profile = profiles.getFirst();
            if (!Long.valueOf(ticket.userId()).equals(profile.userId()) || !ticket.username().equals(profile.username())
                || !Integer.valueOf(1).equals(profile.enabled()) || !Integer.valueOf(0).equals(profile.deleted())) {
                throw new BusinessException(2007, "登录已失效，请重新登录", HttpStatus.UNAUTHORIZED);
            }
            var state = validateSecurityState(ticket.userId(), identities.lockSecurityState(ticket.userId()));
            var keys = identities.lockGlobalLoginKeys(ticket.userId());
            if (keys == null || !Long.valueOf(ticket.userId()).equals(keys.userId())
                || !supportedGlobalVersion(keys.normalizationVersion()) || !Arrays.equals(keys.username(), profile.usernameBytes())) {
                throw new TenantLifecycleFenceException("平台会话公共身份不一致");
            }
            return new PasswordCurrent(null, true, SYSTEM_TENANT_CODE, profile.username(), profile.username(),
                profile.realName(), state.getPasswordChangedAtIso(), requiresPasswordChange(state),
                state.getDefaultTenantCode(), profile.permissions());
        }
        long tenantId = crossSession ? lockExistingSessionHome(ticket.tenantCode())
            : lifecycleWriteGuard.lockForEnabledPasswordLogin(ticket.tenantCode(), primaryDataSource, publicLoginSessions).tenantId();
        TenantDirectoryRow directory = publicLoginSessions.getMapper(TenantDirectoryMapper.class).findDirectory(ticket.tenantCode());
        if (directory == null || directory.getId() == null || directory.getId() != tenantId
            || !ticket.tenantCode().equals(directory.getTenantCode()) || !"enabled".equals(directory.getStatus())) {
            throw new TenantLifecycleFenceException("密码会话企业目录不一致");
        }
        TenantLoginCandidateRow member = identities.lockMemberById(directory.getId(), ticket.userId());
        if (member == null || !Long.valueOf(ticket.userId()).equals(member.getUserId())
            || !directory.getId().equals(member.getTenantId())
            || !Integer.valueOf(1).equals(member.getEnabled()) || !Integer.valueOf(0).equals(member.getDeleted())
            || !Arrays.equals(member.getLoginUsername(), loginAccountBytes(ticket.username()))) {
            throw new BusinessException(2007, "登录已失效，请重新登录", HttpStatus.UNAUTHORIZED);
        }
        var principal = new JwtUserPrincipal(ticket.userId(), ticket.username(), ticket.tenantCode(), List.of());
        VerifiedRefresh proof = new VerifiedRefresh(primaryDataSource, principal);
        try (var scope = currentTenantMemberReader.openVerifiedRefreshScope(proof, publicLoginSessions)) {
            PublicIdentitySecurityStateRow state = validateSecurityState(ticket.userId(), identities.lockSecurityState(ticket.userId()));
            var global = identities.lockGlobalLoginKeys(ticket.userId());
            if (global == null || global.username() == null || !Long.valueOf(ticket.userId()).equals(global.userId())
                || !supportedGlobalVersion(global.normalizationVersion())) {
                throw new TenantLifecycleFenceException("密码会话公共身份不可核");
            }
            String globalUsername = new String(global.username(), StandardCharsets.US_ASCII);
            if (!Arrays.equals(global.username(), LoginIdentityKeys.username(globalUsername))) {
                throw new TenantLifecycleFenceException("密码会话公共用户名原字节无效");
            }
            TenantUserFactsRow user = currentTenantUserFactsReader.readCurrentHomeUserFacts(scope,
                publicLoginSessions.getMapper(TenantUserFactsMapper.class));
            var permissions = currentTenantPermissionsReader.readCurrentHomePermissions(scope,
                publicLoginSessions.getMapper(TenantRolePermissionFactsMapper.class));
            if (!ticket.username().equals(user.getUsername())) throw new TenantLifecycleFenceException("密码会话成员用户名不一致");
            return new PasswordCurrent(directory.getId(), false, directory.getTenantCode(), user.getUsername(), globalUsername, user.getRealName(),
                state.getPasswordChangedAtIso(), requiresPasswordChange(state), state.getDefaultTenantCode(), displayPermissions(permissions));
        } finally { proof.close(); }
    }

    private static void requirePasswordSession(JwtTokenService.PasswordTicket ticket, PasswordCurrent current,
        PasswordSessionState row, Instant now) {
        if (row == null || row.userId() != ticket.userId() || !row.sessionId().equals(ticket.sessionId())
            || (current.platform() && (row.kind() != PasswordSessionState.Kind.PLATFORM
                || row.tenantId() != null || row.tenantCode() != null))
            || (!current.platform() && (row.kind() != PasswordSessionState.Kind.HOME
                || !java.util.Objects.equals(current.tenantId(), row.tenantId())
                || !current.tenantCode().equals(row.tenantCode())))
            || !ticket.tenantCode().equals(current.tenantCode())
            || ((ticket.refresh() || current.platform())
                && !java.util.Objects.equals(row.credentialVersion(), current.credentialVersion()))
            || (row.credentialVersion() != null && !row.issuedAt().isAfter(
                parseUtcInstant(row.credentialVersion(), "密码修改时间无效")))
            || ticket.issuedAt().isBefore(row.issuedAt()) || ticket.issuedAt().isAfter(now)
            || row.state() != PasswordSessionState.State.ACTIVE) {
            throw new BusinessException(2007, "登录已失效，请重新登录", HttpStatus.UNAUTHORIZED);
        }
    }

    private static void requirePasswordAccess(JwtTokenService.PasswordTicket ticket,
        PasswordSessionState row, Instant now, boolean crossTenant) {
        requirePasswordNotIdle(row, now);
        if (ticket.expiresAt() == null || !now.isBefore(ticket.expiresAt())
            || (!crossTenant && !ticket.expiresAt().equals(row.policy().accessExpiresAt(ticket.issuedAt())))
            || !row.usableAccessAt(now)) {
            throw new BusinessException(2007, "登录已失效，请重新登录", HttpStatus.UNAUTHORIZED);
        }
    }

    private static void requirePasswordNotIdle(PasswordSessionState row, Instant now) {
        if (row.policy().idleExpiredAt(row.lastActivityAt(), now)) {
            throw new BusinessException(2007, PASSWORD_IDLE_LOGOUT_MESSAGE, HttpStatus.UNAUTHORIZED);
        }
    }

    public JwtUserPrincipal authenticatePasswordSession(String token) {
        if (publicLoginContexts == null || publicLoginTransaction == null || passwordSessions == null) {
            throw new TenantLifecycleFenceException("密码会话能力未配置");
        }
        var ticket = jwtTokenService.parsePasswordTicket(token, false);
        JwtUserPrincipal result = publicLoginContexts.execute(publicLoginTransaction, status -> {
            PasswordCurrent current = currentPasswordSubject(ticket);
            try (var locked = passwordSessions.lock(ticket.sessionId())) {
                if (locked == null) throw new BusinessException(2007, "登录已失效，请重新登录", HttpStatus.UNAUTHORIZED);
                PasswordSessionState row = locked.state();
                Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
                requirePasswordSession(ticket, current, row, now);
                requirePasswordAccess(ticket, row, now, false);
                Instant idle = row.policy().idleExpiresAt(row.lastActivityAt());
                return new JwtUserPrincipal(ticket.userId(), current.username(), current.tenantCode(), current.permissions(),
                    current.tenantCode(), null, "password-session", current.forceChangePassword(), null,
                    new JwtUserPrincipal.PasswordSessionIdentity(row.sessionId(), now, idle, ticket.expiresAt()));
            }
        });
        if (result == null) throw new TenantLifecycleFenceException("密码会话核验结果不可核");
        return result;
    }

    /** 跨企业短令牌保留本次已认证的本企会话引用，仍须重核本企成员及会话。 */
    public JwtUserPrincipal authenticateCrossPasswordSession(String token) {
        if (publicLoginContexts == null || publicLoginTransaction == null || passwordSessions == null) {
            throw new TenantLifecycleFenceException("密码会话能力未配置");
        }
        var cross = jwtTokenService.parseCrossPasswordTicket(token);
        var supplied = cross.principal();
        var homeTicket = new JwtTokenService.PasswordTicket(supplied.userId(), supplied.username(), supplied.homeTenantCode(),
            cross.sessionId(), 0, cross.issuedAt(), cross.expiresAt(), false);
        JwtUserPrincipal result = publicLoginContexts.execute(publicLoginTransaction, status -> {
            PasswordCurrent current = currentPasswordSubject(homeTicket, true);
            try (var locked = passwordSessions.lock(cross.sessionId())) {
                if (locked == null) throw new BusinessException(2007, "登录已失效，请重新登录", HttpStatus.UNAUTHORIZED);
                PasswordSessionState row = locked.state();
                Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
                requirePasswordSession(homeTicket, current, row, now);
                if (current.platform()) {
                    throw new BusinessException(2007, "登录已失效，请重新登录", HttpStatus.UNAUTHORIZED);
                }
                requirePasswordAccess(homeTicket, row, now, true);
                return new JwtUserPrincipal(supplied.userId(), current.username(), supplied.tenantCode(), supplied.permissions(),
                    current.tenantCode(), supplied.crossAuthorizationId(), "password-session", current.forceChangePassword(), null,
                    new JwtUserPrincipal.PasswordSessionIdentity(row.sessionId(), now,
                        row.policy().idleExpiresAt(row.lastActivityAt()), cross.expiresAt()));
            }
        });
        if (result == null) throw new TenantLifecycleFenceException("跨企业密码会话核验结果不可核");
        return result;
    }

    public record PasswordActivityResponse(String serverTime, String idleExpiresAt) { }

    public PasswordActivityResponse passwordActivity() {
        var ticket = currentPasswordTicket();
        PasswordActivityResponse response = publicLoginContexts.execute(publicLoginTransaction, status -> {
            PasswordCurrent current = currentPasswordSubject(ticket);
            if (current.platform()) throw new TenantLifecycleFenceException("纯平台密码会话不使用企业闲置活动");
            try (var locked = passwordSessions.lock(ticket.sessionId())) {
                if (locked == null) throw new BusinessException(2007, "登录已失效，请重新登录", HttpStatus.UNAUTHORIZED);
                PasswordSessionState before = locked.state();
                Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
                requirePasswordSession(ticket, current, before, now);
                requirePasswordAccess(ticket, before, now, currentPrincipal().isCrossTenant());
                PasswordSessionState after = before.activity(now);
                if (!after.equals(before)) passwordSessions.update(locked, after);
                Instant idle = after.policy().idleExpiresAt(after.lastActivityAt());
                return new PasswordActivityResponse(now.toString(), idle == null ? null : idle.toString());
            }
        });
        if (response == null) throw new TenantLifecycleFenceException("密码会话活动结果不可核");
        return response;
    }

    public void logoutCurrentSession() {
        Authentication authentication=SecurityContextHolder.getContext().getAuthentication();
        if(authentication!=null && authentication.getPrincipal() instanceof com.fms.security.IdentityOnlyLogoutPrincipal identity) {
            logoutIdentityOnly(identity);
        } else logoutPasswordSession();
    }

    private void logoutIdentityOnly(com.fms.security.IdentityOnlyLogoutPrincipal principal) {
        if(!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes)
            || attributes.getRequest()==null)throw loginFailure();
        String header=attributes.getRequest().getHeader("Authorization");
        if(header==null || !header.startsWith("Bearer "))throw loginFailure();
        JwtTokenService.IdentityTicketFacts ticket;
        try {ticket=jwtTokenService.parseIdentityTicket(header.substring(7));}
        catch(RuntimeException invalid){throw new BusinessException(2007,"登录已失效，请重新登录",HttpStatus.UNAUTHORIZED);}
        if(principal.userId()!=ticket.userId() || !principal.challengeId().equals(ticket.challengeId())) {
            throw new BusinessException(2007,"登录已失效，请重新登录",HttpStatus.UNAUTHORIZED);
        }
        Boolean committed=publicLoginContexts.execute(publicLoginTransaction,status->{
            var identities=publicLoginMapper();
            lockCurrentIdentityForLoginTicket(identities, ticket);
            var challenge=identities.lockPublicLoginChallenge(uuidBytes(ticket.challengeId()));
            requirePublicChallenge(ticket,challenge,Instant.now().truncatedTo(ChronoUnit.MICROS));
            var auditWritten=requirePublicLoginAuditBeforeCommit();
            if(identities.revokePublicLoginChallenge(uuidBytes(ticket.challengeId()),ticket.userId())!=1) {
                throw new TenantLifecycleFenceException("公共身份会话撤销不可核");
            }
            byte[] target=Long.toString(ticket.userId()).getBytes(StandardCharsets.US_ASCII);
            byte[] username=challenge.username();
            appendKnownLoginAudit("AUTH_LOGOUT","PUBLIC_IDENTITY",ticket.userId(),username,null,
                ticket.userId(),username,"PUBLIC_IDENTITY",target,
                "{\"session_revoked\":false}","{\"session_revoked\":true}");
            auditWritten.set(true);
            return Boolean.TRUE;
        });
        if(!Boolean.TRUE.equals(committed))throw new TenantLifecycleFenceException("公共身份登出提交结果不可核");
    }

    public void logoutPasswordSession() {
        var ticket = currentPasswordTicket();
        Boolean committed = publicLoginContexts.execute(publicLoginTransaction, status -> {
            PasswordCurrent current = currentPasswordSubject(ticket);
            try (var locked = passwordSessions.lock(ticket.sessionId())) {
                if (locked == null) throw new BusinessException(2007, "登录已失效，请重新登录", HttpStatus.UNAUTHORIZED);
                PasswordSessionState before = locked.state();
                Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
                requirePasswordSession(ticket, current, before, now);
                requirePasswordAccess(ticket, before, now, currentPrincipal().isCrossTenant());
                var auditWritten=requirePublicLoginAuditBeforeCommit();
                passwordSessions.update(locked, before.revoke());
                byte[] username=LoginIdentityKeys.username(current.globalUsername());
                appendKnownLoginAudit("AUTH_LOGOUT",current.platform()?"PLATFORM_USER":"TENANT_USER",
                    ticket.userId(),username,current.platform()?current.realName():null,ticket.userId(),username,
                    current.platform()?"AUTH_USER":"TENANT_USER",
                    current.platform()?username:current.tenantCode().getBytes(StandardCharsets.US_ASCII),
                    "{\"session_revoked\":false}","{\"session_revoked\":true}");
                auditWritten.set(true);
                return Boolean.TRUE;
            }
        });
        if (!Boolean.TRUE.equals(committed)) throw new TenantLifecycleFenceException("密码会话退出结果不可核");
    }

    private JwtTokenService.PasswordTicket currentPasswordTicket() {
        JwtUserPrincipal principal = currentPrincipal();
        if (principal.passwordSession() == null || !(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs)
            || attrs.getRequest() == null) throw new BusinessException(2007, "登录已失效，请重新登录", HttpStatus.UNAUTHORIZED);
        String header = attrs.getRequest().getHeader("Authorization");
        if (header == null || !header.startsWith("Bearer ")) throw new BusinessException(2007, "登录已失效，请重新登录", HttpStatus.UNAUTHORIZED);
        JwtTokenService.PasswordTicket ticket;
        try {
            if (principal.isCrossTenant()) {
                var cross = jwtTokenService.parseCrossPasswordTicket(header.substring(7));
                var supplied = cross.principal();
                if (supplied.userId() != principal.userId() || !supplied.username().equals(principal.username())
                    || !supplied.tenantCode().equals(principal.tenantCode())
                    || !supplied.homeTenantCode().equals(principal.homeTenantCode())
                    || !java.util.Objects.equals(supplied.crossAuthorizationId(), principal.crossAuthorizationId())) {
                    throw new BusinessException(2007, "登录已失效，请重新登录", HttpStatus.UNAUTHORIZED);
                }
                ticket = new JwtTokenService.PasswordTicket(supplied.userId(), supplied.username(), supplied.homeTenantCode(),
                    cross.sessionId(), 0, cross.issuedAt(), cross.expiresAt(), false);
            } else ticket = jwtTokenService.parsePasswordTicket(header.substring(7), false);
        } catch (io.jsonwebtoken.JwtException | IllegalArgumentException invalid) {
            throw new BusinessException(2007, "登录已失效，请重新登录", HttpStatus.UNAUTHORIZED);
        }
        if (ticket.userId() != principal.userId() || !ticket.username().equals(principal.username())
            || !ticket.sessionId().equals(principal.passwordSession().sessionId())
            || !ticket.tenantCode().equals(principal.homeTenantCode())) {
            throw new BusinessException(2007, "登录已失效，请重新登录", HttpStatus.UNAUTHORIZED);
        }
        return ticket;
    }

    /** 13跨企交付在双方生命周期SQL锁后、成员与授权行之前重核当前本人会话；不签业务权限。 */
    public void requireCurrentCrossPublicIdentity(PrimaryTransactionContexts.CurrentTransaction original,
            org.mybatis.spring.SqlSessionTemplate expected,
            com.fms.audit.CrossTenantBusinessReadAuditService.CrossTenantIdentityLifecycle lifecycle) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()
            || !(authentication.getPrincipal() instanceof JwtUserPrincipal principal) || !principal.isCrossTenant()
            || lifecycle == null) {
            throw new TenantLifecycleFenceException("跨企业公共身份会话不可核");
        }
        requireCurrentLockedHomeIdentity(original, expected, authentication, principal,
            () -> lifecycle.requireHome(original, expected, principal));
    }

    /** 13切换前只消费双边生命周期已锁定的本企主体证明，不取得跨企业业务权限。 */
    public void requireCurrentSwitchPublicIdentity(PrimaryTransactionContexts.CurrentTransaction original,
            org.mybatis.spring.SqlSessionTemplate expected,
            com.fms.crossauth.CrossTenantAuthorizationService.SwitchHomeLifecycleProof lifecycle) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()
            || !(authentication.getPrincipal() instanceof JwtUserPrincipal principal) || principal.isCrossTenant()
            || principal.homeTenantCode() == null || !principal.homeTenantCode().equals(principal.tenantCode())
            || lifecycle == null) {
            throw new TenantLifecycleFenceException("跨企业切换本企身份会话不可核");
        }
        requireCurrentLockedHomeIdentity(original, expected, authentication, principal,
            () -> lifecycle.requireHome(original, expected, principal));
    }

    /** 13管理只消费本企生命周期锁后签出的用途证明，不再取得生命周期或JVM锁。 */
    public void requireCurrentManagementPublicIdentity(PrimaryTransactionContexts.CurrentTransaction original,
            org.mybatis.spring.SqlSessionTemplate expected,
            com.fms.crossauth.CrossTenantAuthorizationService.ManagementHomeLifecycleProof lifecycle) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()
            || !(authentication.getPrincipal() instanceof JwtUserPrincipal principal) || principal.isCrossTenant()
            || principal.homeTenantCode() == null || !principal.homeTenantCode().equals(principal.tenantCode())
            || lifecycle == null) throw new TenantLifecycleFenceException("跨企业管理本企身份会话不可核");
        requireCurrentLockedHomeIdentity(original, expected, authentication, principal,
            () -> lifecycle.requireHome(original, expected, principal));
    }

    /** 切换目标列表只重核本人原会话，授权关系由13逐项证明。 */
    public void requireCurrentSwitchTargetsPublicIdentity(PrimaryTransactionContexts.CurrentTransaction original,
            org.mybatis.spring.SqlSessionTemplate expected,
            com.fms.crossauth.CrossTenantAuthorizationService.SwitchTargetsHomeLifecycleProof lifecycle) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()
            || !(authentication.getPrincipal() instanceof JwtUserPrincipal principal) || principal.isCrossTenant()
            || principal.homeTenantCode() == null || !principal.homeTenantCode().equals(principal.tenantCode())
            || lifecycle == null) throw new TenantLifecycleFenceException("跨企业切换目标本人身份不可核");
        requireCurrentLockedHomeIdentity(original, expected, authentication, principal,
            () -> lifecycle.requireHome(original, expected, principal));
    }

    /** 返回已核原设备本企access，沿原截止，不签新refresh或延长会话。 */
    public HomeReturn returnToHome(PrimaryTransactionContexts.CurrentTransaction original,
            org.mybatis.spring.SqlSessionTemplate expected,
            com.fms.crossauth.CrossTenantAuthorizationService.ReturnHomeLifecycleProof lifecycle) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()
            || !(authentication.getPrincipal() instanceof JwtUserPrincipal principal) || !principal.isCrossTenant()
            || lifecycle == null) throw new TenantLifecycleFenceException("返回本企会话不可核");
        requireCurrentLockedHomeIdentity(original, expected, authentication, principal,
            () -> lifecycle.requireHome(original, expected, principal));
        Connection connection = expected.getConnection();
        long homeTenantId = lifecycle.requireHome(original, expected, principal);
        List<String> actions;
        try (var home = currentTenantMemberReader.openSessionHomeUserReadScope(expected)) {
            var currentUser = currentTenantUserFactsReader.readCurrentHomeUserFacts(home,
                expected.getMapper(TenantUserFactsMapper.class));
            if (currentUser == null || !Long.valueOf(principal.userId()).equals(currentUser.getUserId())) {
                throw new TenantLifecycleFenceException("返回本企当前用户不可核");
            }
            var currentPermissions = currentTenantPermissionsReader.readCurrentHomePermissions(home,
                expected.getMapper(TenantRolePermissionFactsMapper.class));
            if (!Long.valueOf(principal.userId()).equals(currentPermissions.userId())
                || !principal.homeTenantCode().equals(currentPermissions.homeTenantCode())) {
                throw new TenantLifecycleFenceException("返回本企当前角色不可核");
            }
            actions = displayPermissions(currentPermissions);
        }
        String access;
        Instant expiresAt;
        if (principal.passwordSession() != null && "password-session".equals(principal.authenticationSource())) {
            var ticket = currentPasswordTicket();
            try (var locked = passwordSessions.lock(ticket.sessionId())) {
                if (locked == null) throw new BusinessException(2007, "登录已失效，请重新登录", HttpStatus.UNAUTHORIZED);
                var state = locked.state();
                if (state.userId() != principal.userId() || state.state() != PasswordSessionState.State.ACTIVE
                    || state.kind() != PasswordSessionState.Kind.HOME || !ticket.sessionId().equals(state.sessionId())
                    || !Long.valueOf(homeTenantId).equals(state.tenantId())
                    || !principal.homeTenantCode().equals(state.tenantCode())) {
                    throw new BusinessException(2007, "登录已失效，请重新登录", HttpStatus.UNAUTHORIZED);
                }
                requirePasswordAccess(ticket, state, Instant.now().truncatedTo(ChronoUnit.MICROS), true);
                try (var signing = new PasswordTokenScope(state, principal.username(), original, connection)) {
                    access = jwtTokenService.issuePasswordHomeAccess(signing);
                }
                expiresAt = state.accessExpiresAt();
            }
        } else if (principal.wecomSession() != null && "wecom-session".equals(principal.authenticationSource())) {
            if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs)
                || attrs.getRequest() == null) throw wecomFactsUnavailable();
            String header = attrs.getRequest().getHeader("Authorization");
            if (header == null || !header.startsWith("Bearer ")) throw wecomReauthentication(false);
            var home = jwtTokenService.parseCrossWecomTicket(header.substring(7)).home();
            try (var signing = new WecomHomeReturnScope(home, principal, original, connection)) {
                access = jwtTokenService.issueWecomHomeAccess(signing);
            }
            expiresAt = home.expiresAt();
        } else throw new TenantLifecycleFenceException("返回本企认证来源不可核");
        if (access == null || access.isBlank() || expiresAt == null || !Instant.now().isBefore(expiresAt)
            || SecurityContextHolder.getContext().getAuthentication() != authentication
            || lifecycle.requireHome(original, expected, principal) != homeTenantId
            || expected.getConnection() != connection) throw new TenantLifecycleFenceException("返回本企结果不可核");
        original.assertBound(connection);
        return new HomeReturn(access, homeTenantId, principal.homeTenantCode(), actions, expiresAt);
    }

    public record HomeReturn(String accessToken, long tenantId, String tenantCode, List<String> menuActions,
            Instant expiresAt) {
        public HomeReturn { menuActions = List.copyOf(menuActions); }
        @Override public String toString() { return "HomeReturn[本企会话不回显]"; }
    }

    /** 仅回本企路径持原锁内已核企微access声明，签发后即失效。 */
    public static final class WecomHomeReturnScope implements AutoCloseable {
        private final com.fms.security.WecomSessionTokenClaims home;
        private final JwtUserPrincipal principal;
        private final PrimaryTransactionContexts.CurrentTransaction original;
        private final Connection connection;
        private final Thread owner = Thread.currentThread();
        private boolean active = true, claimed;

        private WecomHomeReturnScope(com.fms.security.WecomSessionTokenClaims home, JwtUserPrincipal principal,
                PrimaryTransactionContexts.CurrentTransaction original, Connection connection) {
            this.home = java.util.Objects.requireNonNull(home);
            this.principal = java.util.Objects.requireNonNull(principal);
            this.original = java.util.Objects.requireNonNull(original);
            this.connection = java.util.Objects.requireNonNull(connection);
            requireCurrent();
        }
        private void requireCurrent() {
            var authentication = SecurityContextHolder.getContext().getAuthentication();
            if (!active || Thread.currentThread() != owner || authentication == null
                || !authentication.isAuthenticated() || authentication.getPrincipal() != principal
                || home.userId() != principal.userId() || !home.globalUsername().equals(principal.username())
                || !home.tenantCode().equals(principal.homeTenantCode()) || principal.wecomSession() == null
                || !home.sessionId().equals(principal.wecomSession().sessionId())
                || home.kind() != com.fms.security.WecomSessionTokenClaims.Kind.ACCESS) {
                throw new TenantLifecycleFenceException("返回本企企微签发证明不可核");
            }
            original.assertBound(connection);
        }
        public synchronized com.fms.security.WecomSessionTokenClaims claimForSigning() {
            requireCurrent();
            if (claimed) throw new TenantLifecycleFenceException("返回本企企微签发证明已使用");
            claimed = true;
            return home;
        }
        @Override public void close() { active = false; }
        @Override public String toString() { return "WecomHomeReturnScope[会话事实不回显]"; }
    }

    private void requireCurrentLockedHomeIdentity(PrimaryTransactionContexts.CurrentTransaction original,
            org.mybatis.spring.SqlSessionTemplate expected, Authentication authentication, JwtUserPrincipal principal,
            java.util.function.LongSupplier requireHome) {
        if (principal.userId() <= 0 || original == null || expected == null || requireHome == null
            || SecurityContextHolder.getContext().getAuthentication() != authentication
            || !authentication.isAuthenticated() || authentication.getPrincipal() != principal
            || publicLoginSessions == null || publicLoginContexts == null
            || expected.getSqlSessionFactory() != publicLoginSessions.getSqlSessionFactory()
            || expected.getExecutorType() != org.apache.ibatis.session.ExecutorType.SIMPLE) {
            throw new TenantLifecycleFenceException("跨企业公共身份会话不可核");
        }
        var environment = expected.getSqlSessionFactory().getConfiguration().getEnvironment();
        if (environment == null || environment.getDataSource() != primaryDataSource
            || !(environment.getTransactionFactory() instanceof org.mybatis.spring.transaction.SpringManagedTransactionFactory)) {
            throw new TenantLifecycleFenceException("跨企业公共身份不属于原主会话");
        }
        Connection connection = expected.getConnection();
        try (var current = publicLoginContexts.requireCurrent()) {
            original.assertBound(connection);
            current.assertBound(connection);
            if (publicLoginSessions.getConnection() != connection) throw new TenantLifecycleFenceException("跨企业公共身份连接已变化");
            long homeTenantId = requireHome.getAsLong();
            if (homeTenantId <= 0) throw new TenantLifecycleFenceException("本企生命周期身份不可核");
            if ("password-session".equals(principal.authenticationSource()) && principal.passwordSession() != null) {
                if (passwordSessions == null) throw new TenantLifecycleFenceException("跨企业密码会话不可核");
                var ticket = currentPasswordTicket();
                GlobalLoginIdentityCoverage.requireKnown(connection);
                var identities = publicLoginMapper();
                var member = identities.lockMemberById(homeTenantId, principal.userId());
                if (member == null || !Long.valueOf(homeTenantId).equals(member.getTenantId())
                    || !Long.valueOf(principal.userId()).equals(member.getUserId())
                    || !Integer.valueOf(1).equals(member.getEnabled()) || !Integer.valueOf(0).equals(member.getDeleted())
                    || !Arrays.equals(member.getLoginUsername(), loginAccountBytes(ticket.username()))) {
                    throw new BusinessException(2007, "登录已失效，请重新登录", HttpStatus.UNAUTHORIZED);
                }
                var state = validateSecurityState(principal.userId(), identities.lockSecurityState(principal.userId()));
                var keys = identities.lockGlobalLoginKeys(principal.userId());
                if (keys == null || !Long.valueOf(principal.userId()).equals(keys.userId()) || keys.username() == null
                    || !supportedGlobalVersion(keys.normalizationVersion())) {
                    throw new TenantLifecycleFenceException("跨企业公共身份不可核");
                }
                String username = new String(keys.username(), StandardCharsets.US_ASCII);
                if (!Arrays.equals(keys.username(), LoginIdentityKeys.username(username))) {
                    throw new TenantLifecycleFenceException("跨企业公共身份原字节无效");
                }
                try (var locked = passwordSessions.lock(ticket.sessionId())) {
                    if (locked == null) throw new BusinessException(2007, "登录已失效，请重新登录", HttpStatus.UNAUTHORIZED);
                    var row = locked.state();
                    Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
                    if (row.userId() != principal.userId() || row.kind() != PasswordSessionState.Kind.HOME
                        || !Long.valueOf(homeTenantId).equals(row.tenantId()) || !ticket.tenantCode().equals(row.tenantCode())
                        || !ticket.sessionId().equals(row.sessionId()) || row.state() != PasswordSessionState.State.ACTIVE
                        || ticket.issuedAt().isBefore(row.issuedAt()) || ticket.issuedAt().isAfter(now)
                        || !java.util.Objects.equals(row.credentialVersion(), state.getPasswordChangedAtIso())
                        || row.credentialVersion() == null
                        || !CredentialVersionProof.provesIssuedAfter(row.credentialVersion(), row.issuedAt())) {
                        throw new BusinessException(2007, "登录已失效，请重新登录", HttpStatus.UNAUTHORIZED);
                    }
                    requirePasswordAccess(ticket, row, now, principal.isCrossTenant());
                }
            } else if ("wecom-session".equals(principal.authenticationSource()) && principal.wecomSession() != null) {
                requireCurrentLockedWecomIdentity(principal, original, homeTenantId, connection);
            } else {
                throw new TenantLifecycleFenceException("跨企业认证来源不可核");
            }
            if (SecurityContextHolder.getContext().getAuthentication() != authentication
                || authentication.getPrincipal() != principal || expected.getConnection() != connection) {
                throw new TenantLifecycleFenceException("跨企业公共身份绑定已变化");
            }
            original.assertBound(connection);
            current.assertBound(connection);
            if (requireHome.getAsLong() != homeTenantId) {
                throw new TenantLifecycleFenceException("跨企业原生命周期身份已变化");
            }
        }
    }

    private void requireCurrentLockedWecomIdentity(JwtUserPrincipal principal,
            PrimaryTransactionContexts.CurrentTransaction original, long homeTenantId, Connection connection) {
        if (wecomSessionSourceVerifier == null
            || !(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs)
            || attrs.getRequest() == null) throw wecomFactsUnavailable();
        String header = attrs.getRequest().getHeader("Authorization");
        if (header == null || !header.startsWith("Bearer ")) throw wecomReauthentication(false);
        com.fms.security.WecomSessionTokenClaims signed;
        try {
            if (principal.isCrossTenant()) {
                var cross = jwtTokenService.parseCrossWecomTicket(header.substring(7));
                var supplied = cross.principal();
                if (supplied.userId() != principal.userId() || !supplied.username().equals(principal.username())
                    || !supplied.homeTenantCode().equals(principal.homeTenantCode())
                    || !supplied.tenantCode().equals(principal.tenantCode())
                    || !java.util.Objects.equals(supplied.crossAuthorizationId(), principal.crossAuthorizationId())) {
                    throw new IllegalArgumentException();
                }
                signed = cross.home();
            } else {
                signed = jwtTokenService.inspectWecomAccessToken(header.substring(7));
            }
        } catch (RuntimeException invalid) { throw wecomReauthentication(false); }
        if (signed.userId() != principal.userId() || !signed.globalUsername().equals(principal.username())
            || !signed.tenantCode().equals(principal.homeTenantCode())
            || !signed.sessionId().equals(principal.wecomSession().sessionId())) throw wecomReauthentication(false);
        var repository = new JdbcWecomSessionRepository(publicLoginContexts);
        var preview = repository.find(connection, original, signed.sessionId());
        if (preview == null || preview.sourceCorpId() == null || preview.sourceAgentId() == null
            || preview.sourceIdentityEpoch() == null) throw wecomFactsUnavailable();
        var intent = new WecomSessionSourceIntent(connection, original, preview, signed, homeTenantId);
        WecomSessionSourceVerifier.Result source;
        try { source = wecomSessionSourceVerifier.verify(intent, connection, original); }
        finally { intent.close(); }
        if (source != WecomSessionSourceVerifier.Result.VALID) throw wecomFactsUnavailable();
        try {
            var member = WecomBoundMemberReader.read(connection, homeTenantId, principal.userId());
            if (member == null || !Long.valueOf(homeTenantId).equals(member.getTenantId())
                || !Long.valueOf(principal.userId()).equals(member.getUserId())
                || !Integer.valueOf(1).equals(member.getEnabled()) || !Integer.valueOf(0).equals(member.getDeleted())
                || !principal.wecomSession().memberUsername().equals(member.getUsername())) throw wecomReauthentication(false);
            var identity = readWecomPublicIdentity(connection, principal.userId());
            if (!identity.username().equals(principal.username())) throw wecomFactsUnavailable();
            var row = repository.lock(connection, original, signed.sessionId());
            Instant now = jwtTokenService.currentWecomSessionTime().truncatedTo(ChronoUnit.MICROS);
            if (!sameWecomSource(preview, row) || row.state() != WecomSessionRow.State.ACTIVE
                || !row.accessIssuedAt().equals(signed.tokenIssuedAt()) || !row.accessExpiresAt().equals(signed.expiresAt())
                || !row.accessTimeWindowContains(now) || row.policy().idleExpiredAt(row.lastActivityAt(), now)) {
                throw wecomReauthentication(false);
            }
            requireWecomCredentialVersion(row, identity);
        } catch (SQLException failure) { throw wecomFactsUnavailable(); }
    }

    /** 仅由已验签的现有会话预览产生；来源提供方仍须查询并锁定原应用。 */
    @com.fasterxml.jackson.annotation.JsonIgnoreType
    public static final class WecomSessionSourceIntent {
        private final Connection connection;
        private final PrimaryTransactionContexts.CurrentTransaction original;
        private final WecomSessionRow row;
        private final String tenantCode;
        private final Thread owner = Thread.currentThread();
        private boolean active = true;

        private WecomSessionSourceIntent(Connection connection, PrimaryTransactionContexts.CurrentTransaction original,
            WecomSessionRow row, com.fms.security.WecomSessionTokenClaims signed, long tenantId) {
            if (connection == null || original == null || row == null || signed == null || tenantId <= 0
                || row.tenantId() != tenantId || row.userId() != signed.userId() || !row.id().equals(signed.sessionId())
                || !row.issuedAt().equals(signed.sessionIssuedAt()) || row.sourceCorpId() == null
                || row.sourceAgentId() == null || row.sourceIdentityEpoch() == null) throw wecomSessionUnavailable();
            this.connection = connection; this.original = original; this.row = row; this.tenantCode = signed.tenantCode();
            requireBound(connection, original);
        }
        public void requireBound(Connection connection, PrimaryTransactionContexts.CurrentTransaction original) {
            if (!active || Thread.currentThread() != owner || this.connection != connection || this.original != original) {
                throw wecomSessionUnavailable();
            }
            original.assertBound(connection);
        }
        public long tenantId() { requireBound(connection, original); return row.tenantId(); }
        public String tenantCode() { requireBound(connection, original); return tenantCode; }
        public String entryReference() { requireBound(connection, original); return row.entryReference(); }
        public String applicationReference() { requireBound(connection, original); return row.applicationReference(); }
        public byte[] sourceCorpId() { requireBound(connection, original); return row.sourceCorpId().getBytes(StandardCharsets.UTF_8); }
        public byte[] sourceAgentId() { requireBound(connection, original); return row.sourceAgentId().getBytes(StandardCharsets.UTF_8); }
        public byte[] sourceIdentityEpoch() { requireBound(connection, original); return uuidBytes(row.sourceIdentityEpoch()); }
        private void close() { requireBound(connection, original); active = false; }
        @Override public String toString() { return "WecomSessionSourceIntent[原会话来源事实]"; }
    }

    /** 原身份消费者内同事务创建会话、成功审计并签令牌；只能由原COMMITTED出口交付。 */
    public AuthLoginResponse issueWecomSession(com.fms.wecom.WecomLoginAttempts.VerifiedWecomIdentity identity,
            com.fms.wecom.WecomLoginEmployeeReader.CurrentEmployeeBinding employee,PrimaryTransactionContexts contexts,
            Connection connection,PrimaryTransactionContexts.CurrentTransaction original) {
        PrimaryTransactionContexts.CurrentTransaction confirmed=null;
        try {
            if(contexts==null || primaryDataSource==null || !contexts.usesDataSource(primaryDataSource))throw wecomSessionUnavailable();
            confirmed=contexts.requireCurrent();
            try(var current=confirmed) {
                if(identity==null || employee==null || currentTenantMemberReader==null || currentTenantUserFactsReader==null
                    || currentTenantPermissionsReader==null || identityLoginAuditWriter==null || jwtTokenService==null)throw wecomSessionUnavailable();
                current.assertBound(connection);
                if(!identity.matchesTransactionReferences(contexts.dataSource(),connection,original))throw wecomSessionUnavailable();
                identity.requireConsumedIn(contexts.dataSource(),connection,original);
                original.assertBound(connection);employee.requireFor(identity);
                try(var scope=new WecomBoundMemberReader(contexts,currentTenantMemberReader).lockCurrent(identity,employee,connection,original)) {
                    scope.requireWecomIdentity(identity);
                    WecomPublicIdentity facts=readWecomPublicIdentity(connection,scope.getUserId());
                    var user=currentTenantUserFactsReader.readCurrentHomeUserFacts(scope);
                    var permissions=displayPermissions(currentTenantPermissionsReader.readCurrentHomePermissions(scope));
                    var tenants=tenantResponses(facts.userId(),facts.defaultTenantCode());
                    scope.requireWecomIdentity(identity);
                    Instant issuedAt=identity.observedCurrentTime();
                    WecomSessionRow row=WecomSessionRow.fresh(UUID.randomUUID(),identity.attemptId(),facts.userId(),identity.tenantId(),
                        identity.entryReference(),identity.applicationReference(),identity.configRevision(),identity.sessionPolicy(),
                        facts.passwordChangedAtRaw(),issuedAt,strictSourceText(identity.sourceCorpId()),strictSourceText(identity.sourceAgentId()),
                        sourceIdentityEpoch(identity.sourceIdentityEpoch()));
                    if(new JdbcWecomSessionRepository(contexts).insert(connection,original,row)!=1)throw wecomSessionUnavailable();
                    byte[] username=facts.username().getBytes(StandardCharsets.UTF_8);
                    appendKnownLoginAudit("AUTH_LOGIN_SUCCESS","TENANT_USER",facts.userId(),username,null,facts.userId(),username,
                        "TENANT_USER",identity.tenantCode().getBytes(StandardCharsets.UTF_8),"{}","{}");
                    try(var signing=new WecomTokenIssueScope(row,facts.username(),identity,contexts.dataSource(),connection,original)) {
                        JwtTokenPair pair=jwtTokenService.issueWecomSession(signing);
                        if(pair==null || pair.accessToken()==null || pair.refreshToken()==null)throw wecomSessionUnavailable();
                        scope.requireWecomIdentity(identity);identity.requireConsumedIn(contexts.dataSource(),connection,original);
                        if(identity.observedCurrentTime().isBefore(issuedAt))throw wecomSessionUnavailable();
                        original.assertBound(connection);current.assertBound(connection);
                        return loginResponse(facts.userId(),facts.username(),user.getRealName(),identity.tenantCode(),tenants,permissions,false,pair);
                    }
                }
            }
        } catch(SQLException | RuntimeException | Error failure) {
            var rejected=confirmed;
            if(rejected==null && identity!=null && identity.matchesTransactionReferences(primaryDataSource,connection,original))rejected=original;
            if(rejected!=null){try{rejected.rejectBinding();}catch(RuntimeException ignored){ /* 不拒绝其他事务或已关闭阶段。 */ }}
            throw wecomSessionUnavailable();
        }
    }

    private record WecomAccessResult(JwtUserPrincipal principal,int failureCode,boolean idle) {
        @Override public String toString(){return "WecomAccessResult[会话事实已隐藏]";}
    }

    /** 只核已有扫码会话；不重新领取扫码资格，关闭企微模块不会据此撤销原合法会话。 */
    public JwtUserPrincipal authenticateWecomSession(String token,
            PrimaryTransactionContexts contexts,org.springframework.transaction.PlatformTransactionManager manager) {
        if(jwtTokenService==null)throw wecomFactsUnavailable();
        return authenticateWecomSessionClaims(jwtTokenService.inspectWecomAccessToken(token),contexts,manager,false);
    }

    public JwtUserPrincipal authenticateCrossWecomSession(String token,
            PrimaryTransactionContexts contexts,org.springframework.transaction.PlatformTransactionManager manager) {
        var cross=jwtTokenService.parseCrossWecomTicket(token);
        var supplied=cross.principal();
        var home=authenticateWecomSessionClaims(cross.home(),contexts,manager,true);
        if(home.userId()!=supplied.userId() || !home.username().equals(supplied.username())
            || !home.homeTenantCode().equals(supplied.homeTenantCode()) || home.wecomSession()==null)throw wecomFactsUnavailable();
        return new JwtUserPrincipal(home.userId(),home.username(),supplied.tenantCode(),supplied.permissions(),
            home.homeTenantCode(),supplied.crossAuthorizationId(),"wecom-session",false,home.wecomSession());
    }

    /** 保留已签发的旧企微模拟来源，但不把短令牌快照当成本企成员证明。 */
    public JwtUserPrincipal authenticateLegacyCrossWecom(String token) {
        JwtUserPrincipal supplied=jwtTokenService.parseAccessToken(token);
        if(!supplied.isCrossTenant() || !"wecom".equals(supplied.authenticationSource())
            || publicLoginContexts==null || publicLoginTransaction==null || publicLoginSessions==null) {
            throw new BusinessException(2007,"登录已失效，请重新登录",HttpStatus.UNAUTHORIZED);
        }
        JwtUserPrincipal result=publicLoginContexts.execute(publicLoginTransaction,status->{
            long homeTenantId=lockExistingSessionHome(supplied.homeTenantCode());
            var identities=publicLoginMapper();
            var member=identities.lockMemberById(homeTenantId,supplied.userId());
            if(member==null || member.getEnabled()!=1 || member.getDeleted()!=0) {
                throw new BusinessException(2007,"登录已失效，请重新登录",HttpStatus.UNAUTHORIZED);
            }
            var global=identities.lockGlobalLoginKeys(supplied.userId());
            if(global==null || !Arrays.equals(global.username(),LoginIdentityKeys.username(supplied.username()))) {
                throw new TenantLifecycleFenceException("模拟来源公共身份不可核");
            }
            String memberName=strictSourceText(member.getLoginUsername());
            var proof=new VerifiedRefresh(primaryDataSource,
                new JwtUserPrincipal(supplied.userId(),memberName,supplied.homeTenantCode(),List.of()));
            try(var scope=currentTenantMemberReader.openVerifiedRefreshScope(proof,publicLoginSessions)) {
                currentTenantUserFactsReader.readCurrentHomeUserFacts(scope,publicLoginSessions.getMapper(TenantUserFactsMapper.class));
                currentTenantPermissionsReader.readCurrentHomePermissions(scope,publicLoginSessions.getMapper(TenantRolePermissionFactsMapper.class));
                return supplied;
            } finally {proof.close();}
        });
        if(result==null)throw new TenantLifecycleFenceException("模拟来源成员不可核");
        return result;
    }

    private JwtUserPrincipal authenticateWecomSessionClaims(com.fms.security.WecomSessionTokenClaims signed,
            PrimaryTransactionContexts contexts,org.springframework.transaction.PlatformTransactionManager manager,boolean crossSession) {
        if(signed==null || signed.kind()!=com.fms.security.WecomSessionTokenClaims.Kind.ACCESS || contexts==null
            || !contexts.usesDataSource(primaryDataSource) || lifecycleWriteGuard==null || currentTenantMemberReader==null
            || currentTenantUserFactsReader==null || currentTenantPermissionsReader==null || directoryMapper==null
            || jwtTokenService==null)throw wecomFactsUnavailable();
        var template=new org.springframework.transaction.support.TransactionTemplate(manager);
        template.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
        try {WecomAccessResult result=contexts.execute(template,status->{
            Connection connection=org.springframework.jdbc.datasource.DataSourceUtils.getConnection(primaryDataSource);
            try(var original=contexts.requireCurrent()) {
                original.assertBound(connection);
                long homeId = crossSession ? lockExistingSessionHome(signed.tenantCode())
                    : lifecycleWriteGuard.lockForEnabledPasswordLogin(signed.tenantCode(),primaryDataSource,publicLoginSessions).tenantId();
                var home=publicLoginSessions.getMapper(TenantDirectoryMapper.class).findDirectory(signed.tenantCode());
                if(home==null)throw wecomSessionUnavailable();home.requireConsistent();
                if(home.getId()!=homeId || !signed.tenantCode().equals(home.getTenantCode()) || !"enabled".equals(home.getStatus()))throw wecomSessionUnavailable();
                var repository=new JdbcWecomSessionRepository(contexts);
                var preview=repository.find(connection,original,signed.sessionId());
                if(preview==null)return new WecomAccessResult(null,1099,false);
                if(wecomSessionSourceVerifier==null || preview.sourceCorpId()==null || preview.sourceAgentId()==null
                    || preview.sourceIdentityEpoch()==null) {
                    throw wecomFactsUnavailable();
                }
                var intent=new WecomSessionSourceIntent(connection,original,preview,signed,home.getId());
                WecomSessionSourceVerifier.Result sourceResult;
                try { sourceResult=wecomSessionSourceVerifier.verify(intent,connection,original); }
                finally { intent.close(); }
                if(sourceResult==null || sourceResult==WecomSessionSourceVerifier.Result.UNKNOWN)throw wecomFactsUnavailable();
                var member=WecomBoundMemberReader.read(connection,home.getId(),signed.userId());
                if(member.getTenantId().longValue()!=home.getId() || member.getUserId().longValue()!=signed.userId()
                    || member.getEnabled()!=1 || member.getDeleted()!=0)throw new BusinessException(2003,"账号已停用",HttpStatus.FORBIDDEN);
                var publicIdentity=readWecomPublicIdentity(connection,signed.userId());
                if(!publicIdentity.username().equals(signed.globalUsername()))throw wecomSessionUnavailable();
                var located=new JwtUserPrincipal(signed.userId(),member.getUsername(),home.getTenantCode(),List.of());
                var proof=new VerifiedRefresh(primaryDataSource,located);
                try(var scope=currentTenantMemberReader.openVerifiedRefreshScope(proof,publicLoginSessions)) {
                    currentTenantUserFactsReader.readCurrentHomeUserFacts(scope,publicLoginSessions.getMapper(TenantUserFactsMapper.class));
                    var permissions=displayPermissions(currentTenantPermissionsReader.readCurrentHomePermissions(scope,
                        publicLoginSessions.getMapper(TenantRolePermissionFactsMapper.class)));
                    var row=repository.lock(connection,original,signed.sessionId());
                    if(row==null)return new WecomAccessResult(null,1099,false);
                    if(row.userId()!=signed.userId() || row.tenantId()!=home.getId()
                        || !row.issuedAt().equals(signed.sessionIssuedAt()) || !sameWecomSource(preview,row))throw wecomFactsUnavailable();
                    if(!row.accessIssuedAt().equals(signed.tokenIssuedAt()) || !row.accessExpiresAt().equals(signed.expiresAt())) {
                        throw new BusinessException(2007,"登录已失效，请重新登录",HttpStatus.UNAUTHORIZED);
                    }
                    Instant now=jwtTokenService.currentWecomSessionTime().truncatedTo(ChronoUnit.MICROS);
                    if(row.state()!=WecomSessionRow.State.ACTIVE)return new WecomAccessResult(null,1099,false);
                    boolean idle=row.policy().idleExpiredAt(row.lastActivityAt(),now);
                    boolean refreshEnded=row.refreshExpiresAt()!=null && !now.isBefore(row.refreshExpiresAt());
                    if(sourceResult==WecomSessionSourceVerifier.Result.INVALID || idle
                        || !now.isBefore(row.accessExpiresAt()) && refreshEnded) {
                        if (crossSession) return new WecomAccessResult(null,1099,idle);
                        var done=requireWecomSessionUpdateBeforeCommit(connection);
                        if(repository.compareAndSet(connection,original,row,row.revoke())!=1)throw wecomFactsUnavailable();
                        done.set(true);return new WecomAccessResult(null,1099,idle);
                    }
                    if(!now.isBefore(row.accessExpiresAt())) {
                        try {requireWecomCredentialVersion(row,publicIdentity);}
                        catch(BusinessException classified) {
                            if(classified.code()!=1099)throw classified;
                            if (crossSession) return new WecomAccessResult(null,1099,false);
                            var done=requireWecomSessionUpdateBeforeCommit(connection);
                            if(repository.compareAndSet(connection,original,row,row.revoke())!=1)throw wecomFactsUnavailable();
                            done.set(true);return new WecomAccessResult(null,1099,false);
                        }
                        return new WecomAccessResult(null,1098,false);
                    }
                    if(!row.accessTimeWindowContains(now))throw wecomFactsUnavailable();
                    requireWecomCredentialVersion(row,publicIdentity);
                    CurrentTenantMemberReader.HomeUserReadScope.require(scope);original.assertBound(connection);
                    var principal=new JwtUserPrincipal(signed.userId(),publicIdentity.username(),home.getTenantCode(),permissions,
                        home.getTenantCode(),null,"wecom-session",false,
                        new JwtUserPrincipal.WecomSessionIdentity(row.id(),member.getUsername(),now,
                            row.policy().idleHours()==0?null:row.lastActivityAt().plus(row.policy().idleHours(),ChronoUnit.HOURS)));
                    if(!row.accessTimeWindowContains(jwtTokenService.currentWecomSessionTime()))throw wecomSessionUnavailable();
                    return new WecomAccessResult(principal,0,false);
                } finally {proof.close();}
            } catch(BusinessException classified) {
                status.setRollbackOnly();throw classified;
            } catch(SQLException | RuntimeException | Error failure) {
                status.setRollbackOnly();throw wecomFactsUnavailable();
            } finally {org.springframework.jdbc.datasource.DataSourceUtils.releaseConnection(connection,primaryDataSource);}
        });
        if(result==null)throw wecomFactsUnavailable();
        if(result.failureCode()==1099)throw wecomReauthentication(result.idle());
        if(result.failureCode()==1098)throw new BusinessException(1098,"访问凭据已过期，请续签",HttpStatus.UNAUTHORIZED);
        if(result.principal()==null)throw wecomFactsUnavailable();
        return result.principal();
        }catch(BusinessException classified){throw classified;}
        catch(RuntimeException unavailable){throw wecomFactsUnavailable();}
    }

    private static boolean sameWecomSource(WecomSessionRow before, WecomSessionRow after) {
        return before!=null && after!=null && before.id().equals(after.id())
            && before.originAttemptId().equals(after.originAttemptId()) && before.userId()==after.userId()
            && before.tenantId()==after.tenantId() && before.entryReference().equals(after.entryReference())
            && before.applicationReference().equals(after.applicationReference()) && before.configRevision()==after.configRevision()
            && before.policy().equals(after.policy()) && java.util.Objects.equals(before.passwordChangedAtRaw(),after.passwordChangedAtRaw())
            && before.issuedAt().equals(after.issuedAt()) && java.util.Objects.equals(before.refreshExpiresAt(),after.refreshExpiresAt())
            && java.util.Objects.equals(before.sourceCorpId(),after.sourceCorpId())
            && java.util.Objects.equals(before.sourceAgentId(),after.sourceAgentId())
            && java.util.Objects.equals(before.sourceIdentityEpoch(),after.sourceIdentityEpoch());
    }
    private static void requireWecomCredentialVersion(WecomSessionRow row, WecomPublicIdentity identity) {
        if(row.passwordChangedAtRaw()==null || identity.passwordChangedAtRaw()==null)throw wecomFactsUnavailable();
        if(!row.passwordChangedAtRaw().equals(identity.passwordChangedAtRaw()))throw wecomReauthentication(false);
        try {
            if(!CredentialVersionProof.provesIssuedAfter(row.passwordChangedAtRaw(),row.issuedAt()))throw wecomFactsUnavailable();
        } catch(BusinessException classified){throw classified;}
        catch(RuntimeException invalid){throw wecomFactsUnavailable();}
    }
    private static BusinessException wecomReauthentication(boolean idle) {
        return new BusinessException(1099,idle?"长时间未操作，已自动退出":"会话已失效，请重新登录",HttpStatus.UNAUTHORIZED);
    }
    private static BusinessException wecomFactsUnavailable() {
        return new BusinessException(1100,"会话状态暂不可核",HttpStatus.SERVICE_UNAVAILABLE);
    }

    private record WecomActivityResult(PasswordActivityResponse response, boolean invalid, boolean idle) { }

    public PasswordActivityResponse wecomActivity() {
        JwtUserPrincipal principal=currentPrincipal();
        if(principal.wecomSession()==null
            || !(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs)
            || attrs.getRequest()==null)throw wecomReauthentication(false);
        String header=attrs.getRequest().getHeader("Authorization");
        if(header==null || !header.startsWith("Bearer "))throw wecomReauthentication(false);
        com.fms.security.WecomSessionTokenClaims signed;
        try {
            if(principal.isCrossTenant()) {
                var cross=jwtTokenService.parseCrossWecomTicket(header.substring(7));
                if(!cross.principal().tenantCode().equals(principal.tenantCode())
                    || !java.util.Objects.equals(cross.principal().crossAuthorizationId(),principal.crossAuthorizationId())) {
                    throw new IllegalArgumentException();
                }
                signed=cross.home();
            } else signed=jwtTokenService.inspectWecomAccessToken(header.substring(7));
        }
        catch(RuntimeException invalid){throw new BusinessException(2007,"登录已失效，请重新登录",HttpStatus.UNAUTHORIZED);}
        if(signed.userId()!=principal.userId() || !signed.sessionId().equals(principal.wecomSession().sessionId())
            || !signed.globalUsername().equals(principal.username()) || !signed.tenantCode().equals(principal.homeTenantCode())) {
            throw new BusinessException(2007,"登录已失效，请重新登录",HttpStatus.UNAUTHORIZED);
        }
        if(wecomSessionSourceVerifier==null || publicLoginContexts==null || publicLoginSessions==null)throw wecomFactsUnavailable();
        WecomActivityResult result;
        try {result=publicLoginContexts.execute(publicLoginTransaction,status->{
            Connection connection=org.springframework.jdbc.datasource.DataSourceUtils.getConnection(primaryDataSource);
            try(var original=publicLoginContexts.requireCurrent()) {
                var lifecycle=lifecycleWriteGuard.lockForEnabledPasswordLogin(signed.tenantCode(),primaryDataSource,publicLoginSessions);
                var home=publicLoginSessions.getMapper(TenantDirectoryMapper.class).findDirectory(signed.tenantCode());
                if(home==null || home.getId()==null || home.getId()!=lifecycle.tenantId()
                    || !signed.tenantCode().equals(home.getTenantCode()) || !"enabled".equals(home.getStatus()))throw wecomFactsUnavailable();
                var repository=new JdbcWecomSessionRepository(publicLoginContexts);
                var preview=repository.find(connection,original,signed.sessionId());
                if(preview==null)return new WecomActivityResult(null,true,false);
                if(preview.sourceCorpId()==null || preview.sourceAgentId()==null || preview.sourceIdentityEpoch()==null)throw wecomFactsUnavailable();
                var intent=new WecomSessionSourceIntent(connection,original,preview,signed,home.getId());
                WecomSessionSourceVerifier.Result sourceResult;
                try{sourceResult=wecomSessionSourceVerifier.verify(intent,connection,original);}
                finally{intent.close();}
                if(sourceResult==null || sourceResult==WecomSessionSourceVerifier.Result.UNKNOWN)throw wecomFactsUnavailable();
                var member=WecomBoundMemberReader.read(connection,home.getId(),signed.userId());
                if(member.getTenantId().longValue()!=home.getId() || member.getUserId().longValue()!=signed.userId()
                    || member.getEnabled()!=1 || member.getDeleted()!=0)throw new BusinessException(2003,"账号已停用",HttpStatus.FORBIDDEN);
                var identity=readWecomPublicIdentity(connection,signed.userId());
                if(!identity.username().equals(signed.globalUsername()))throw wecomFactsUnavailable();
                var proof=new VerifiedRefresh(primaryDataSource,
                    new JwtUserPrincipal(signed.userId(),member.getUsername(),home.getTenantCode(),List.of()));
                try(var scope=currentTenantMemberReader.openVerifiedRefreshScope(proof,publicLoginSessions)) {
                    currentTenantUserFactsReader.readCurrentHomeUserFacts(scope,publicLoginSessions.getMapper(TenantUserFactsMapper.class));
                    currentTenantPermissionsReader.readCurrentHomePermissions(scope,publicLoginSessions.getMapper(TenantRolePermissionFactsMapper.class));
                    var row=repository.lock(connection,original,signed.sessionId());
                    if(row==null)return new WecomActivityResult(null,true,false);
                    if(!sameWecomSource(preview,row) || row.userId()!=signed.userId() || row.tenantId()!=home.getId()
                        || !row.issuedAt().equals(signed.sessionIssuedAt()))throw wecomFactsUnavailable();
                    if(!row.accessIssuedAt().equals(signed.tokenIssuedAt()) || !row.accessExpiresAt().equals(signed.expiresAt())) {
                        throw new BusinessException(2007,"登录已失效，请重新登录",HttpStatus.UNAUTHORIZED);
                    }
                    if(row.state()==WecomSessionRow.State.REVOKED)return new WecomActivityResult(null,true,false);
                    Instant now=jwtTokenService.currentWecomSessionTime().truncatedTo(ChronoUnit.MICROS);
                    boolean idle=row.policy().idleExpiredAt(row.lastActivityAt(),now);
                    if(sourceResult==WecomSessionSourceVerifier.Result.INVALID || idle) {
                        var done=requireWecomSessionUpdateBeforeCommit(connection);
                        if(repository.compareAndSet(connection,original,row,row.revoke())!=1)throw wecomFactsUnavailable();
                        done.set(true);return new WecomActivityResult(null,true,idle);
                    }
                    if(!now.isBefore(row.accessExpiresAt())) {
                        if(row.refreshExpiresAt()!=null && !now.isBefore(row.refreshExpiresAt())) {
                            var done=requireWecomSessionUpdateBeforeCommit(connection);
                            if(repository.compareAndSet(connection,original,row,row.revoke())!=1)throw wecomFactsUnavailable();
                            done.set(true);return new WecomActivityResult(null,true,false);
                        }
                        requireWecomCredentialVersion(row,identity);
                        throw new BusinessException(1098,"访问凭据已过期，请续签",HttpStatus.UNAUTHORIZED);
                    }
                    if(!row.accessTimeWindowContains(now))throw wecomFactsUnavailable();
                    var after=row.recordActivity(now);
                    if(!after.equals(row)) {
                        var done=requireWecomSessionUpdateBeforeCommit(connection);
                        if(repository.compareAndSet(connection,original,row,after)!=1)throw wecomFactsUnavailable();
                        done.set(true);
                    }
                    Instant deadline=after.policy().idleHours()==0?null:after.lastActivityAt().plus(after.policy().idleHours(),ChronoUnit.HOURS);
                    return new WecomActivityResult(new PasswordActivityResponse(now.toString(),deadline==null?null:deadline.toString()),false,false);
                } finally {proof.close();}
            } catch(BusinessException classified){status.setRollbackOnly();throw classified;}
            catch(SQLException | RuntimeException | Error failure){status.setRollbackOnly();throw wecomFactsUnavailable();}
            finally{org.springframework.jdbc.datasource.DataSourceUtils.releaseConnection(connection,primaryDataSource);}
        });}catch(BusinessException classified){throw classified;}
        catch(RuntimeException unavailable){throw wecomFactsUnavailable();}
        if(result==null)throw wecomFactsUnavailable();
        if(result.invalid())throw wecomReauthentication(result.idle());
        if(result.response()==null)throw wecomFactsUnavailable();
        return result.response();
    }

    private static WecomPublicIdentity readWecomPublicIdentity(Connection connection,long userId)throws SQLException {
        GlobalLoginIdentityCoverage.requireKnown(connection);
        try(var statement=connection.prepareStatement("SELECT user_id,login_username,password_changed_at_iso,default_tenant_code,"
                + "login_normalization_version FROM platform_identity_user WHERE user_id=? LIMIT 2 FOR UPDATE")) {
            statement.setLong(1,userId);if(statement.getWarnings()!=null)throw wecomSessionUnavailable();
            try(var rows=statement.executeQuery()) {
                requireWecomQueryClean(statement,rows);var metadata=rows.getMetaData();requireWecomQueryClean(statement,rows);
                if(metadata==null || metadata.getColumnCount()!=5)throw wecomSessionUnavailable();requireWecomQueryClean(statement,rows);
                int[] types={Types.BIGINT,Types.VARBINARY,Types.VARCHAR,Types.VARCHAR,Types.VARCHAR};
                for(int i=1;i<=5;i++){int actual=metadata.getColumnType(i);requireWecomQueryClean(statement,rows);if(actual!=types[i-1])throw wecomSessionUnavailable();}
                boolean found=rows.next();requireWecomQueryClean(statement,rows);if(!found)throw wecomSessionUnavailable();
                Object rawId=rows.getObject(1);requireWecomQueryClean(statement,rows);
                Object rawName=rows.getObject(2);requireWecomQueryClean(statement,rows);
                Object rawChanged=rows.getObject(3);requireWecomQueryClean(statement,rows);
                Object rawDefault=rows.getObject(4);requireWecomQueryClean(statement,rows);
                Object rawVersion=rows.getObject(5);requireWecomQueryClean(statement,rows);
                long actualId=rawId instanceof Long number?number:rawId instanceof BigInteger number?number.longValueExact():-1;
                if(actualId!=userId || !(rawName instanceof byte[] bytes) || bytes.length==0 || bytes.length>256
                    || rawChanged!=null && !(rawChanged instanceof String)
                    || !(rawVersion instanceof String version) || !supportedGlobalVersion(version))throw wecomSessionUnavailable();
                String username;
                try {username=StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();}
                catch(CharacterCodingException invalid){throw wecomSessionUnavailable();}
                if(!username.matches("^[A-Za-z0-9_]{1,64}$"))throw wecomSessionUnavailable();
                if(rawDefault!=null) {
                    if(!(rawDefault instanceof String code))throw wecomSessionUnavailable();
                    TenantCodeValidator.requireValid(code);
                }
                boolean extra=rows.next();requireWecomQueryClean(statement,rows);if(extra)throw wecomSessionUnavailable();
                return new WecomPublicIdentity(userId,username,(String)rawChanged,(String)rawDefault);
            }
        }
    }
    private static void requireWecomQueryClean(java.sql.PreparedStatement statement,java.sql.ResultSet rows)throws SQLException {
        if(statement.getWarnings()!=null || rows.getWarnings()!=null)throw wecomSessionUnavailable();
    }
    private record WecomPublicIdentity(long userId,String username,String passwordChangedAtRaw,String defaultTenantCode) {
        @com.fasterxml.jackson.annotation.JsonValue @Override public String toString(){return "企微公共身份事实[内部]";}
    }
    private static String strictSourceText(byte[] value) {
        if (value == null || value.length == 0) throw wecomSessionUnavailable();
        try {
            String decoded = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(value)).toString();
            if (decoded.isBlank() || !Arrays.equals(value, decoded.getBytes(StandardCharsets.UTF_8))) throw wecomSessionUnavailable();
            return decoded;
        } catch (CharacterCodingException invalid) { throw wecomSessionUnavailable(); }
    }
    private static UUID sourceIdentityEpoch(byte[] value) {
        if(value==null || value.length!=16)throw wecomSessionUnavailable();
        ByteBuffer bytes=ByteBuffer.wrap(value);
        UUID epoch=new UUID(bytes.getLong(),bytes.getLong());
        if(epoch.equals(new UUID(0,0)))throw wecomSessionUnavailable();
        return epoch;
    }
    private static IllegalStateException wecomSessionUnavailable(){return new IllegalStateException("企微认证会话准备不可用");}

    /** 02工厂的单次签发来源；只在原身份消费窗口有效，不是可跨事务使用的认证主体。 */
    @com.fasterxml.jackson.annotation.JsonIgnoreType
    public static final class WecomTokenIssueScope implements AutoCloseable {
        private final WecomSessionRow row;
        private final String globalUsername,tenantCode;
        private final com.fms.wecom.WecomLoginAttempts.VerifiedWecomIdentity identity;
        private final DataSource source;
        private final Connection connection;
        private final PrimaryTransactionContexts.CurrentTransaction original;
        private final Thread owner=Thread.currentThread();
        private final java.util.concurrent.atomic.AtomicBoolean claimed=new java.util.concurrent.atomic.AtomicBoolean();
        private volatile boolean active=true;
        private WecomTokenIssueScope(WecomSessionRow row,String globalUsername,
                com.fms.wecom.WecomLoginAttempts.VerifiedWecomIdentity identity,DataSource source,Connection connection,
                PrimaryTransactionContexts.CurrentTransaction original) {
            this.row=row;this.globalUsername=globalUsername;this.identity=identity;this.source=source;
            this.connection=connection;this.original=original;this.tenantCode=identity.tenantCode();check(false);
        }
        public static WecomTokenIssueScope claimForSigning(WecomTokenIssueScope scope) {
            if(scope==null)throw wecomSessionUnavailable();scope.check(false);
            if(!scope.claimed.compareAndSet(false,true))throw wecomSessionUnavailable();
            scope.check(true);return scope;
        }
        public void requireClaimed(){check(true);}
        private void check(boolean requireClaimed) {
            if(!active || Thread.currentThread()!=owner || requireClaimed && !claimed.get()
                || !identity.matchesTransactionReferences(source,connection,original))throw wecomSessionUnavailable();
            identity.requireConsumedIn(source,connection,original);original.assertBound(connection);
            if(identity.observedCurrentTime().isBefore(row.issuedAt()))throw wecomSessionUnavailable();
        }
        public long userId(){check(true);return row.userId();}
        public String globalUsername(){check(true);return globalUsername;}
        public String tenantCode(){check(true);return tenantCode;}
        public UUID sessionId(){check(true);return row.id();}
        public Instant sessionIssuedAt(){check(true);return row.issuedAt();}
        public Instant accessIssuedAt(){check(true);return row.accessIssuedAt();}
        public Instant accessExpiresAt(){check(true);return row.accessExpiresAt();}
        public Instant refreshExpiresAt(){check(true);return row.refreshExpiresAt();}
        @Override public void close(){if(Thread.currentThread()!=owner)throw wecomSessionUnavailable();active=false;}
        @com.fasterxml.jackson.annotation.JsonValue @Override public String toString(){return "企微令牌签发范围[原事务内部]";}
    }

    /** 仅已核来源、身份及会话并完成CAS的原续签事务能创建。 */
    @com.fasterxml.jackson.annotation.JsonIgnoreType
    public static final class WecomRefreshIssueScope implements AutoCloseable {
        private final WecomSessionRow row;
        private final String globalUsername, tenantCode;
        private final Connection connection;
        private final PrimaryTransactionContexts.CurrentTransaction original;
        private final Thread owner = Thread.currentThread();
        private boolean active = true, claimed;
        private WecomRefreshIssueScope(WecomSessionRow row, String globalUsername, String tenantCode,
            Connection connection, PrimaryTransactionContexts.CurrentTransaction original) {
            this.row = java.util.Objects.requireNonNull(row); this.globalUsername = java.util.Objects.requireNonNull(globalUsername);
            this.tenantCode = java.util.Objects.requireNonNull(tenantCode); this.connection = connection; this.original = original;
            check(false);
        }
        public static WecomRefreshIssueScope claimForSigning(WecomRefreshIssueScope scope) {
            if (scope == null) throw wecomSessionUnavailable();
            scope.check(false);
            if (scope.claimed) throw wecomSessionUnavailable();
            scope.claimed = true;
            scope.check(true);
            return scope;
        }
        public void requireClaimed() { check(true); }
        private void check(boolean requireClaimed) {
            if (!active || Thread.currentThread() != owner || requireClaimed && !claimed
                || original == null || connection == null || row.state() != WecomSessionRow.State.ACTIVE) {
                throw wecomSessionUnavailable();
            }
            original.assertBound(connection);
        }
        public long userId() { check(true); return row.userId(); }
        public String globalUsername() { check(true); return globalUsername; }
        public String tenantCode() { check(true); return tenantCode; }
        public UUID sessionId() { check(true); return row.id(); }
        public Instant sessionIssuedAt() { check(true); return row.issuedAt(); }
        public Instant accessIssuedAt() { check(true); return row.accessIssuedAt(); }
        public Instant accessExpiresAt() { check(true); return row.accessExpiresAt(); }
        public Instant refreshExpiresAt() { check(true); return row.refreshExpiresAt(); }
        @Override public void close() { check(false); active = false; }
        @Override public String toString() { return "WecomRefreshIssueScope[原续签事务]"; }
    }

    private enum PublicLoginKind { SUCCESS, FAILURE, LOCKED, UNKNOWN }

    private record PublicLoginResult(PublicLoginKind kind, Long userId, String username,
        String credentialVersion, UUID challengeId, Instant issuedAt, Instant expiresAt) {
        @Override public String toString() { return "PublicLoginResult[身份事实已隐藏]"; }
    }

    /** 仅公共认证事务确认提交后，由本服务私有构造，签发一次identity-only票据。 */
    public static final class IdentityTicketScope {
        private final PublicLoginResult result;
        private final Thread owner = Thread.currentThread();
        private boolean consumed;
        private IdentityTicketScope(PublicLoginResult result) {
            if (result == null || result.kind() != PublicLoginKind.SUCCESS || result.userId() == null
                || result.userId() <= 0 || result.username() == null || result.challengeId() == null
                || result.issuedAt() == null || result.expiresAt() == null) {
                throw new TenantLifecycleFenceException("公共身份票据来源无效");
            }
            this.result = result;
        }
        public synchronized void consume() {
            if (consumed || Thread.currentThread() != owner) throw new TenantLifecycleFenceException("公共身份票据来源已失效");
            consumed = true;
        }
        private void requireConsumed() {
            if (!consumed || Thread.currentThread() != owner) throw new TenantLifecycleFenceException("公共身份票据来源未认领");
        }
        public long userId() { requireConsumed(); return result.userId(); }
        public String username() { requireConsumed(); return result.username(); }
        public String credentialVersion() { requireConsumed(); return result.credentialVersion(); }
        public UUID challengeId() { requireConsumed(); return result.challengeId(); }
        public Instant issuedAt() { requireConsumed(); return result.issuedAt(); }
        public Instant expiresAt() { requireConsumed(); return result.expiresAt(); }
    }

    /** 仅在本次已写入的设备会话及原主事务内签发。 */
    public static final class PasswordTokenScope implements AutoCloseable {
        private final PasswordSessionState row;
        private final String username;
        private final PrimaryTransactionContexts.CurrentTransaction original;
        private final Connection connection;
        private final Thread owner = Thread.currentThread();
        private boolean active = true, consumed;
        private PasswordTokenScope(PasswordSessionState row, String username,
            PrimaryTransactionContexts.CurrentTransaction original, Connection connection) {
            if (row == null || username == null || username.isBlank() || original == null || connection == null) {
                throw new TenantLifecycleFenceException("密码会话签发事实缺失");
            }
            this.row = row; this.username = username; this.original = original; this.connection = connection;
            requireBound();
        }
        public synchronized void consume() {
            requireBound();
            if (consumed) throw new TenantLifecycleFenceException("密码会话签发事实已使用");
            consumed = true;
        }
        private void requireBound() {
            if (!active || Thread.currentThread() != owner) throw new TenantLifecycleFenceException("密码会话签发范围已失效");
            original.assertBound(connection);
        }
        private void requireConsumed() { requireBound(); if (!consumed) throw new TenantLifecycleFenceException("密码会话尚未认领"); }
        public long userId() { requireConsumed(); return row.userId(); }
        public String username() { requireConsumed(); return username; }
        public String tenantCode() { requireConsumed(); return row.kind() == PasswordSessionState.Kind.PLATFORM ? SYSTEM_TENANT_CODE : row.tenantCode(); }
        public UUID sessionId() { requireConsumed(); return row.sessionId(); }
        public long refreshGeneration() { requireConsumed(); return row.refreshGeneration(); }
        public Instant accessIssuedAt() { requireConsumed(); return row.accessIssuedAt(); }
        public Instant accessExpiresAt() { requireConsumed(); return row.accessExpiresAt(); }
        public Instant refreshExpiresAt() { requireConsumed(); return row.refreshExpiresAt(); }
        @Override public void close() { active = false; }
    }

    private PublicIdentityAuthenticationMapper publicLoginMapper() {
        try (var current = publicLoginContexts.requireCurrent()) {
            Connection connection = CurrentTenantMemberReader.requireTransaction(primaryDataSource).getConnection();
            current.assertBound(connection);
            var environment = publicLoginSessions.getSqlSessionFactory().getConfiguration().getEnvironment();
            if (publicLoginSessions.getExecutorType() != org.apache.ibatis.session.ExecutorType.SIMPLE
                || environment == null || environment.getDataSource() != primaryDataSource
                || !(environment.getTransactionFactory() instanceof org.mybatis.spring.transaction.SpringManagedTransactionFactory)
                || publicLoginSessions.getConnection() != connection) {
                throw new TenantLifecycleFenceException("公共认证不属于原主事务");
            }
            return publicLoginSessions.getMapper(PublicIdentityAuthenticationMapper.class);
        }
    }

    private PublicLoginResult authenticatePublicPassword(AuthLoginRequest request, byte[] key) {
        PublicIdentityAuthenticationMapper identities = publicLoginMapper();
        GlobalLoginIdentityCoverage.requireKnown(CurrentTenantMemberReader.requireTransaction(primaryDataSource).getConnection());
        Integer unresolved = identities.hasUnresolvedGlobalIdentity();
        if (!Integer.valueOf(0).equals(unresolved)) {
            throw new TenantLifecycleFenceException("公共身份历史映射尚不可核");
        }
        if (request.method() == AuthLoginRequest.Method.EMAIL
            && !Integer.valueOf(0).equals(identities.hasUnresolvedGlobalEmail())) {
            throw new TenantLifecycleFenceException("公共邮箱历史映射尚不可核");
        }
        List<PublicIdentityAuthenticationMapper.GlobalLoginCandidate> rows = switch (request.method()) {
            case USERNAME -> identities.selectGlobalUsername(key);
            case PHONE -> identities.selectGlobalPhone(key);
            case EMAIL -> identities.selectGlobalEmail(key);
        };
        if (rows == null || rows.size() > 1) throw new TenantLifecycleFenceException("公共登录索引事实无效");
        if (rows.isEmpty()) return new PublicLoginResult(PublicLoginKind.UNKNOWN, null, null, null, null, null, null);
        var candidate = rows.getFirst();
        if (candidate == null || !Arrays.equals(key, candidate.matchedKey())) {
            throw new TenantLifecycleFenceException("公共登录索引候选不一致");
        }
        Long userId = candidate.userId();
        PublicIdentitySecurityStateRow state = validateSecurityState(userId, identities.lockSecurityState(userId));
        var lockedKeys = identities.lockGlobalLoginKeys(userId);
        if (lockedKeys == null) throw new TenantLifecycleFenceException("公共登录身份缺失");
        byte[] matched = switch (request.method()) {
            case USERNAME -> lockedKeys.username();
            case PHONE -> lockedKeys.phone();
            case EMAIL -> lockedKeys.email();
        };
        boolean supportedVersion = LoginIdentityKeys.CURRENT_VERSION.equals(lockedKeys.normalizationVersion())
            || request.method() != AuthLoginRequest.Method.EMAIL
                && LoginIdentityKeys.USERNAME_PHONE_VERSION.equals(lockedKeys.normalizationVersion());
        if (!userId.equals(lockedKeys.userId()) || !Arrays.equals(key, matched)
            || !Arrays.equals(candidate.username(), lockedKeys.username())
            || !supportedVersion
            || !lockedKeys.normalizationVersion().equals(candidate.normalizationVersion())) {
            throw new TenantLifecycleFenceException("公共登录身份在锁定前后不一致");
        }
        String username = new String(lockedKeys.username(), StandardCharsets.US_ASCII);
        if (!Arrays.equals(lockedKeys.username(), LoginIdentityKeys.username(username))) {
            throw new TenantLifecycleFenceException("公共用户名原字节无效");
        }
        publicLoginMapper();
        var auditWritten = requirePublicLoginAuditBeforeCommit();
        byte[] target = Long.toString(userId).getBytes(StandardCharsets.US_ASCII);
        String before = publicLoginStateJson(state.getLoginFailCount(), state.getLockedUntilIso());
        Instant now = Instant.now();
        String resultingUntil = extendedPasswordLockUntil(state, now);
        if (resultingUntil != null) {
            extendPasswordLock(identities, state, resultingUntil);
            appendKnownLoginAudit("AUTH_LOGIN_FAILURE", "AUTHENTICATION_ATTEMPT", null, null, null,
                userId, lockedKeys.username(), "PUBLIC_IDENTITY", target, before,
                publicLoginStateJson(state.getLoginFailCount(), resultingUntil));
            auditWritten.set(true);
            return new PublicLoginResult(PublicLoginKind.LOCKED, null, null, null, null, null, null);
        }
        PlatformIdentityCredentialRow credential = publicLoginSessions.getMapper(PlatformIdentityCredentialMapper.class)
            .findForComparison(userId);
        if (credential == null || !userId.equals(credential.getUserId())) {
            throw new TenantLifecycleFenceException("公共凭据身份不可核");
        }
        if (credential.getPasswordHash() == null || credential.getPasswordHash().isBlank()
            || !matchesCredential(request.password(), credential.getPasswordHash())) {
            var failed = recordWrongPassword(identities, state, now);
            appendKnownLoginAudit("AUTH_LOGIN_FAILURE", "AUTHENTICATION_ATTEMPT", null, null, null,
                userId, lockedKeys.username(), "PUBLIC_IDENTITY", target, before,
                publicLoginStateJson(failed.getLoginFailCount(), failed.getLockedUntilIso()));
            auditWritten.set(true);
            return new PublicLoginResult(PublicLoginKind.FAILURE, null, null, null, null, null, null);
        }
        if (state.getLoginFailCount() != 0 || state.getLockedUntilIso() != null) {
            if (identities.recordLoginSuccess(userId) != 1) {
                throw new TenantLifecycleFenceException("认证成功状态更新行数不符");
            }
            var cleared = validateSecurityState(userId, identities.selectSecurityState(userId));
            requireLockState(state, cleared, 0, null);
        }
        UUID challengeId = UUID.randomUUID();
        Instant issuedAt = Instant.now().truncatedTo(ChronoUnit.MICROS);
        Instant expiresAt = jwtTokenService.identityTicketExpiry(issuedAt);
        var challenge = new PublicIdentityAuthenticationMapper.PublicLoginChallenge(uuidBytes(challengeId), userId,
            lockedKeys.username(), state.getPasswordChangedAtIso(), issuedAt.toString(), expiresAt.toString(), "OPEN", 0L);
        if (identities.insertPublicLoginChallenge(challenge) != 1) {
            throw new TenantLifecycleFenceException("公共身份选企能力创建失败");
        }
        appendKnownLoginAudit("AUTH_LOGIN_SUCCESS", "PUBLIC_IDENTITY", userId, lockedKeys.username(), null,
            userId, lockedKeys.username(), "PUBLIC_IDENTITY", target, before, publicLoginStateJson(0, null));
        auditWritten.set(true);
        return new PublicLoginResult(PublicLoginKind.SUCCESS, userId, username, state.getPasswordChangedAtIso(),
            challengeId, issuedAt, expiresAt);
    }

    private static boolean supportedGlobalVersion(String version) {
        return LoginIdentityKeys.CURRENT_VERSION.equals(version) || LoginIdentityKeys.USERNAME_PHONE_VERSION.equals(version);
    }

    private static void requireCurrentGlobalLogin(PublicIdentityAuthenticationMapper.GlobalLoginKeys keys,
            long userId, String username) {
        if (keys == null || !Long.valueOf(userId).equals(keys.userId())
            || !supportedGlobalVersion(keys.normalizationVersion())
            || !Arrays.equals(keys.username(), LoginIdentityKeys.username(username))) {
            throw new TenantLifecycleFenceException("公共登录身份当前事实不可核");
        }
    }

    private java.util.concurrent.atomic.AtomicBoolean requirePublicLoginAuditBeforeCommit() {
        var written = new java.util.concurrent.atomic.AtomicBoolean();
        var holder = CurrentTenantMemberReader.requireTransaction(primaryDataSource);
        Connection connection = holder.getConnection();
        Thread owner = Thread.currentThread();
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            private boolean active = true;
            @Override public void suspend() { active = false; }
            @Override public void beforeCommit(boolean readOnly) {
                if (readOnly || !active || !written.get() || Thread.currentThread() != owner
                    || !TransactionSynchronizationManager.isActualTransactionActive()
                    || !TransactionSynchronizationManager.isSynchronizationActive()
                    || TransactionSynchronizationManager.getResource(primaryDataSource) != holder
                    || holder.getConnection() != connection
                    || TransactionSynchronizationManager.getSynchronizations().stream().noneMatch(item -> item == this)) {
                    throw new TenantLifecycleFenceException("公共认证审计未完成，禁止提交");
                }
            }
        });
        return written;
    }

    private static String publicLoginStateJson(int failCount, String lockedUntil) {
        if (failCount < 0) throw new TenantLifecycleFenceException("公共认证失败计数无效");
        return "{\"loginFailCount\":" + failCount + ",\"locked\":" + (lockedUntil != null) + "}";
    }

    private static byte[] uuidBytes(UUID id) {
        return ByteBuffer.allocate(16).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array();
    }

    private void appendKnownLoginAudit(String actionType, String actorKind, Long operatorUserId,
        byte[] operatorUsername, String operatorRealName, Long subjectUserId, byte[] subjectUsername,
        String targetType, byte[] targetCode, String beforeState, String afterState) {
        if (identityLoginAuditWriter == null) throw new TenantLifecycleFenceException("已知账号登录审计未配置");
        identityLoginAuditWriter.appendKnownLogin(knownLoginAuditIntent(actionType, actorKind, operatorUserId,
            operatorUsername, operatorRealName, subjectUserId, subjectUsername, targetType, targetCode,
            beforeState, afterState));
    }

    private void requireIdentityAuthenticationInfrastructure() {
        if (identityAuthenticationMapper == null || platformProfileMapper == null || platformCredentialMapper == null
            || currentTenantMemberReader == null || currentTenantUserFactsReader == null
            || currentTenantPermissionsReader == null || primaryDataSource == null || directoryMapper == null
            || lifecycleWriteGuard == null || identityLoginAuditWriter == null) {
            throw new TenantLifecycleFenceException("固定身份认证读取依赖未完整配置");
        }
    }

    private PublicIdentitySecurityStateRow requireSecurityState(Long userId) {
        return validateSecurityState(userId, identityAuthenticationMapper.lockSecurityState(userId));
    }

    private PublicIdentitySecurityStateRow requireSecurityStateForRead(Long userId) {
        return validateSecurityState(userId, identityAuthenticationMapper.selectSecurityState(userId));
    }

    private static PublicIdentitySecurityStateRow validateSecurityState(Long userId, PublicIdentitySecurityStateRow state) {
        if (state == null || !userId.equals(state.getUserId()) || state.getLoginFailCount() == null
            || state.getLoginFailCount() < 0 || state.getLoginLockRevision() == null || state.getLoginLockRevision() < 1
            || state.getForceChangePassword() == null
            || (state.getForceChangePassword() != 0 && state.getForceChangePassword() != 1)) {
            throw new TenantLifecycleFenceException("公共认证安全状态缺失或无效");
        }
        if (state.getLockedUntilIso() != null) parseUtcInstant(state.getLockedUntilIso(), "账号锁定时间无效");
        if (state.getPasswordChangedAtIso() != null) parseUtcInstant(state.getPasswordChangedAtIso(), "密码修改时间无效");
        return state;
    }

    private PlatformIdentityProfileRow requireCurrentPlatformProfile(JwtUserPrincipal principal) {
        return requireCurrentPlatformProfile(principal, platformProfileMapper);
    }

    private PlatformIdentityProfileRow requireCurrentPlatformProfile(JwtUserPrincipal principal,
            PlatformIdentityProfileMapper mapper) {
        List<PlatformIdentityProfileRow> profiles = mapper.lockCurrent(principal.userId());
        if (profiles == null || profiles.size() != 1 || profiles.get(0) == null) {
            throw new BusinessException(2002, "用户不存在", HttpStatus.UNAUTHORIZED);
        }
        PlatformIdentityProfileRow profile = profiles.get(0);
        if (!principal.username().equals(profile.username())
            || !Integer.valueOf(1).equals(profile.enabled()) || !Integer.valueOf(0).equals(profile.deleted())) {
            throw new BusinessException(2003, "账号已停用", HttpStatus.FORBIDDEN);
        }
        return profile;
    }

    private static boolean isPlatformPrincipal(JwtUserPrincipal principal) {
        if (principal.isCrossTenant()) throw new TenantLifecycleFenceException("认证API不接受跨企业会话主体");
        boolean homeSystem = SYSTEM_TENANT_CODE.equals(principal.homeTenantCode());
        boolean currentSystem = SYSTEM_TENANT_CODE.equals(principal.tenantCode());
        if (homeSystem != currentSystem) throw new TenantLifecycleFenceException("认证主体归属与当前租户范围不一致");
        return homeSystem;
    }

    private static void requireHomePrincipal(JwtUserPrincipal principal) {
        if (isPlatformPrincipal(principal)) throw new TenantLifecycleFenceException("平台身份不能使用企业认证分支");
        try {
            TenantCodeValidator.requireValid(principal.homeTenantCode());
            TenantCodeValidator.requireValid(principal.tenantCode());
        } catch (RuntimeException invalid) {
            throw new TenantLifecycleFenceException("企业认证主体编码无效", invalid);
        }
        if (!principal.homeTenantCode().equals(principal.tenantCode())) {
            throw new TenantLifecycleFenceException("企业认证主体必须处于所属企业范围");
        }
    }

    private static AuthTenantResponse systemTenant(PublicIdentitySecurityStateRow state) {
        return new AuthTenantResponse(SYSTEM_TENANT_CODE, "系统管理", TenantStatus.enabled,
            SYSTEM_TENANT_CODE.equals(state.getDefaultTenantCode()));
    }

    private static void requireCredential(Long userId, PlatformIdentityCredentialRow credential) {
        if (credential == null || !userId.equals(credential.getUserId())
            || credential.getPasswordHash() == null || credential.getPasswordHash().isBlank()) {
            throw loginFailure();
        }
    }

    private static int nextFailCount(Integer current) {
        if (current == null || current < 0 || current == Integer.MAX_VALUE) {
            throw new TenantLifecycleFenceException("公共认证失败次数无效");
        }
        return current + 1;
    }

    private static PublicIdentitySecurityStateRow recordWrongPassword(PublicIdentityAuthenticationMapper identities,
            PublicIdentitySecurityStateRow before, Instant now) {
        int failures = nextFailCount(before.getLoginFailCount());
        String until = failures >= MAX_FAIL_COUNT ? now.plus(30, ChronoUnit.MINUTES).toString() : null;
        if (identities.recordPasswordFailure(before.getUserId(), failures, until) != 1) {
            throw new TenantLifecycleFenceException("认证失败状态更新行数不符");
        }
        var after = validateSecurityState(before.getUserId(), identities.selectSecurityState(before.getUserId()));
        requireLockState(before, after, failures, until);
        return after;
    }

    private static String extendedPasswordLockUntil(PublicIdentitySecurityStateRow state, Instant now) {
        if (state.getLockedUntilIso() == null) return null;
        Instant prior = parseUtcInstant(state.getLockedUntilIso(), "账号锁定时间无效");
        if (!now.isBefore(prior)) return null;
        Instant until = now.plus(30, ChronoUnit.MINUTES);
        // 同一时钟刻度内并发重试也要真实延长，ISO 列可无损保存到纳秒。
        if (!until.isAfter(prior)) until = prior.plusNanos(1);
        return until.toString();
    }

    private static void extendPasswordLock(PublicIdentityAuthenticationMapper identities,
            PublicIdentitySecurityStateRow state, String until) {
        if (identities.extendLockUntil(state.getUserId(), until) != 1) {
            throw new TenantLifecycleFenceException("认证锁定状态更新行数不符");
        }
        var after = validateSecurityState(state.getUserId(), identities.selectSecurityState(state.getUserId()));
        requireLockState(state, after, state.getLoginFailCount(), until);
    }

    private static void requireLockState(PublicIdentitySecurityStateRow before, PublicIdentitySecurityStateRow after,
            int failures, String until) {
        boolean changed = before.getLoginFailCount() != failures || !Objects.equals(before.getLockedUntilIso(), until);
        long expectedRevision = changed ? Math.incrementExact(before.getLoginLockRevision()) : before.getLoginLockRevision();
        if (after.getLoginFailCount() != failures || !Objects.equals(until, after.getLockedUntilIso())
            || after.getLoginLockRevision() != expectedRevision) {
            throw new TenantLifecycleFenceException("认证锁定状态读回不一致");
        }
    }

    private static void ensureCanAttemptLogin(Integer enabled, Integer deleted, PublicIdentitySecurityStateRow state) {
        if (!Integer.valueOf(1).equals(enabled) || !Integer.valueOf(0).equals(deleted)) {
            throw new BusinessException(2003, "账号已停用", HttpStatus.FORBIDDEN);
        }
        if (state.getLockedUntilIso() != null && parseUtcInstant(state.getLockedUntilIso(), "账号锁定时间无效").isAfter(Instant.now())) {
            throw new BusinessException(2004, "账号已锁定", HttpStatus.FORBIDDEN);
        }
    }

    private static String loginState(Integer enabled, Integer deleted, PublicIdentitySecurityStateRow state) {
        return loginState(enabled, deleted, state.getLoginFailCount(), state.getLockedUntilIso());
    }

    private static String loginState(Integer enabled, Integer deleted, Integer failCount, String lockedUntil) {
        return "enabled=" + Integer.valueOf(1).equals(enabled)
            + ";deleted=" + Integer.valueOf(1).equals(deleted)
            + ";loginFailCount=" + failCount
            + ";locked=" + (lockedUntil != null);
    }

    private static String loginStateJson(Integer enabled, Integer deleted, Integer failCount, String lockedUntil) {
        if (enabled == null || deleted == null || failCount == null || failCount < 0) {
            throw new TenantLifecycleFenceException("认证状态审计事实无效");
        }
        return "{\"enabled\":" + Integer.valueOf(1).equals(enabled)
            + ",\"deleted\":" + Integer.valueOf(1).equals(deleted)
            + ",\"loginFailCount\":" + failCount
            + ",\"locked\":" + (lockedUntil != null) + "}";
    }

    private static boolean requiresPasswordChange(PublicIdentitySecurityStateRow state) {
        return Integer.valueOf(1).equals(state.getForceChangePassword()) || passwordExpired(state.getPasswordChangedAtIso());
    }

    private static boolean passwordExpired(String changedAtIso) {
        if (changedAtIso == null) return true;
        return !parseUtcInstant(changedAtIso, "密码修改时间无效").plus(180, ChronoUnit.DAYS).isAfter(Instant.now());
    }

    private static Instant parseUtcInstant(String value, String error) {
        try {
            return OffsetDateTime.parse(value).toInstant();
        } catch (RuntimeException invalid) {
            throw new TenantLifecycleFenceException(error, invalid);
        }
    }

    private List<AuthTenantResponse> tenantResponses(Long userId, String defaultTenantCode) {
        return tenantResponses(identityAuthenticationMapper, directoryMapper, userId, defaultTenantCode);
    }

    private List<AuthTenantResponse> tenantResponses(PublicIdentityAuthenticationMapper identities,
        TenantDirectoryMapper directories, Long userId, String defaultTenantCode) {
        List<IdentityTenantMembershipRow> memberships = identities.selectTenantMemberships(userId);
        if (memberships == null) throw new TenantLifecycleFenceException("公共成员企业关系查询失败");
        var seen = new java.util.HashSet<Long>();
        var result = new java.util.ArrayList<AuthTenantResponse>();
        for (IdentityTenantMembershipRow row : memberships) {
            if (row == null || !seen.add(row.tenantId())) {
                throw new TenantLifecycleFenceException("公共成员企业关系无效或重复");
            }
            if (row.enabled() != 1 || row.deleted() != 0) continue;
            TenantDirectoryRow directory = directories.findDirectoryById(row.tenantId());
            if (directory == null || !row.tenantId().equals(directory.getId())) {
                throw new TenantLifecycleFenceException("公共成员关系的企业目录缺失或不一致");
            }
            if (!TenantStatus.enabled.name().equals(directory.getStatus())) continue;
            result.add(new AuthTenantResponse(directory.getTenantCode(), directory.getTenantName(),
                TenantStatus.enabled, directory.getTenantCode().equals(defaultTenantCode)));
        }
        return List.copyOf(result);
    }

    private static List<String> displayPermissions(
        CurrentTenantEffectivePermissionsReader.CurrentHomePermissions permissions
    ) {
        TreeSet<String> values = new TreeSet<>();
        permissions.roles().stream().filter(CurrentTenantEffectivePermissionsReader.RoleGrant::enabled)
            .forEach(role -> values.addAll(role.permissions()));
        return List.copyOf(values);
    }

    private AuthLoginResponse loginResponse(long userId, String username, String realName, String tenantCode,
        List<AuthTenantResponse> tenants, List<String> permissions, boolean forceChangePassword, JwtTokenPair tokenPair) {
        return new AuthLoginResponse(tokenPair.accessToken(), tokenPair.refreshToken(), tokenPair.expiresInSeconds(),
            forceChangePassword, new AuthUserResponse(userId, username, realName, tenantCode), tenants, permissions);
    }

    public AuthLoginResponse refresh(AuthRefreshRequest request) {
        if (request == null || publicLoginContexts == null || publicLoginTransaction == null || passwordSessions == null) {
            throw new TenantLifecycleFenceException("密码续签能力未配置");
        }
        JwtTokenService.PasswordTicket ticket;
        try { ticket = jwtTokenService.parsePasswordTicket(request.refreshToken(), true); }
        catch (RuntimeException invalid) {
            com.fms.security.WecomSessionTokenClaims wecom;
            try { wecom=jwtTokenService.inspectWecomRefreshToken(request.refreshToken()); }
            catch (RuntimeException rejected) { throw new BusinessException(2007, "登录已失效，请重新登录", HttpStatus.UNAUTHORIZED); }
            return refreshWecomSession(wecom);
        }
        AuthLoginResponse response = publicLoginContexts.execute(publicLoginTransaction, status -> {
            PasswordCurrent current = currentPasswordSubject(ticket);
            try (var original = publicLoginContexts.requireCurrent(); var locked = passwordSessions.lock(ticket.sessionId())) {
                if (locked == null) throw new BusinessException(2007, "登录已失效，请重新登录", HttpStatus.UNAUTHORIZED);
                Connection connection = CurrentTenantMemberReader.requireTransaction(primaryDataSource).getConnection();
                original.assertBound(connection);
                PasswordSessionState before = locked.state();
                Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
                requirePasswordSession(ticket, current, before, now);
                if (!java.util.Objects.equals(ticket.expiresAt(), before.refreshExpiresAt())
                    || ticket.refreshGeneration() != before.refreshGeneration()
                    || !ticket.issuedAt().equals(before.accessIssuedAt())) {
                    throw new BusinessException(2007, "登录已失效，请重新登录", HttpStatus.UNAUTHORIZED);
                }
                requirePasswordNotIdle(before, now);
                if (!before.usableRefreshAt(now, ticket.refreshGeneration(), current.credentialVersion())) {
                    throw new BusinessException(2007, "登录已失效，请重新登录", HttpStatus.UNAUTHORIZED);
                }
                PasswordSessionState after = before.refresh(now, ticket.refreshGeneration(), current.credentialVersion());
                passwordSessions.update(locked, after);
                JwtTokenPair pair;
                try (var signing = new PasswordTokenScope(after, current.username(), original, connection)) {
                    pair = jwtTokenService.issuePasswordSession(signing);
                }
                List<AuthTenantResponse> tenants = current.platform()
                    ? List.of(new AuthTenantResponse(SYSTEM_TENANT_CODE, "系统管理", TenantStatus.enabled,
                        SYSTEM_TENANT_CODE.equals(current.defaultTenantCode())))
                    : tenantResponses(publicLoginMapper(), publicLoginSessions.getMapper(TenantDirectoryMapper.class),
                        ticket.userId(), current.defaultTenantCode());
                return loginResponse(ticket.userId(), current.username(), current.realName(), current.tenantCode(),
                    tenants, current.permissions(), current.forceChangePassword(), pair);
            }
        });
        if (response == null) throw new TenantLifecycleFenceException("密码续签提交结果不可核");
        return response;
    }

    private record WecomRefreshResult(AuthLoginResponse response, int failureCode, boolean idle) {
        @Override public String toString() { return "WecomRefreshResult[会话结果已隐藏]"; }
    }

    private AuthLoginResponse refreshWecomSession(com.fms.security.WecomSessionTokenClaims signed) {
        if (wecomSessionSourceVerifier==null || publicLoginContexts==null || publicLoginSessions==null
            || signed==null || signed.kind()!=com.fms.security.WecomSessionTokenClaims.Kind.REFRESH) throw wecomFactsUnavailable();
        WecomRefreshResult result;
        try { result=publicLoginContexts.execute(publicLoginTransaction,status->{
            Connection connection=org.springframework.jdbc.datasource.DataSourceUtils.getConnection(primaryDataSource);
            try(var original=publicLoginContexts.requireCurrent()) {
                original.assertBound(connection);
                var lifecycle=lifecycleWriteGuard.lockForEnabledPasswordLogin(signed.tenantCode(),primaryDataSource,publicLoginSessions);
                var home=publicLoginSessions.getMapper(TenantDirectoryMapper.class).findDirectory(signed.tenantCode());
                if(home==null || home.getId()==null || home.getId()!=lifecycle.tenantId()
                    || !signed.tenantCode().equals(home.getTenantCode()) || !"enabled".equals(home.getStatus()))throw wecomFactsUnavailable();
                var repository=new JdbcWecomSessionRepository(publicLoginContexts);
                var preview=repository.find(connection,original,signed.sessionId());
                if(preview==null) return new WecomRefreshResult(null,1099,false);
                if(preview.sourceCorpId()==null || preview.sourceAgentId()==null || preview.sourceIdentityEpoch()==null)throw wecomFactsUnavailable();
                var intent=new WecomSessionSourceIntent(connection,original,preview,signed,home.getId());
                WecomSessionSourceVerifier.Result sourceResult;
                try { sourceResult=wecomSessionSourceVerifier.verify(intent,connection,original); }
                finally { intent.close(); }
                if(sourceResult==null || sourceResult==WecomSessionSourceVerifier.Result.UNKNOWN)throw wecomFactsUnavailable();
                var member=WecomBoundMemberReader.read(connection,home.getId(),signed.userId());
                if(member.getTenantId().longValue()!=home.getId() || member.getUserId().longValue()!=signed.userId()
                    || member.getEnabled()!=1 || member.getDeleted()!=0)throw new BusinessException(2003,"账号已停用",HttpStatus.FORBIDDEN);
                var publicIdentity=readWecomPublicIdentity(connection,signed.userId());
                if(!publicIdentity.username().equals(signed.globalUsername()))throw wecomFactsUnavailable();
                var located=new JwtUserPrincipal(signed.userId(),member.getUsername(),home.getTenantCode(),List.of());
                var proof=new VerifiedRefresh(primaryDataSource,located);
                try(var scope=currentTenantMemberReader.openVerifiedRefreshScope(proof,publicLoginSessions)) {
                    var user=currentTenantUserFactsReader.readCurrentHomeUserFacts(scope,publicLoginSessions.getMapper(TenantUserFactsMapper.class));
                    var permissions=displayPermissions(currentTenantPermissionsReader.readCurrentHomePermissions(scope,
                        publicLoginSessions.getMapper(TenantRolePermissionFactsMapper.class)));
                    var tenants=tenantResponses(publicLoginMapper(),publicLoginSessions.getMapper(TenantDirectoryMapper.class),
                        signed.userId(),publicIdentity.defaultTenantCode());
                    var row=repository.lock(connection,original,signed.sessionId());
                    if(row==null) return new WecomRefreshResult(null,1099,false);
                    if(!sameWecomSource(preview,row) || row.userId()!=signed.userId() || row.tenantId()!=home.getId()
                        || !row.issuedAt().equals(signed.sessionIssuedAt())
                        || !java.util.Objects.equals(row.refreshExpiresAt(),signed.expiresAt()))throw wecomFactsUnavailable();
                    if(!row.accessIssuedAt().equals(signed.tokenIssuedAt()))return new WecomRefreshResult(null,2007,false);
                    if(row.state()==WecomSessionRow.State.REVOKED)return new WecomRefreshResult(null,1099,false);
                    Instant now=jwtTokenService.currentWecomSessionTime().truncatedTo(ChronoUnit.MICROS);
                    boolean idle=row.policy().idleExpiredAt(row.lastActivityAt(),now);
                    boolean ended=row.refreshExpiresAt()!=null && !now.isBefore(row.refreshExpiresAt());
                    boolean changed=false;
                    try { requireWecomCredentialVersion(row,publicIdentity); }
                    catch(BusinessException failure) { if(failure.code()==1099)changed=true; else throw failure; }
                    if(sourceResult==WecomSessionSourceVerifier.Result.INVALID || idle || ended || changed) {
                        var done=requireWecomSessionUpdateBeforeCommit(connection);
                        if(repository.compareAndSet(connection,original,row,row.revoke())!=1)throw wecomFactsUnavailable();
                        done.set(true);
                        return new WecomRefreshResult(null,1099,idle);
                    }
                    if(!row.refreshTimeWindowContains(now) || !now.isAfter(row.accessIssuedAt()))throw wecomFactsUnavailable();
                    var done=requireWecomSessionUpdateBeforeCommit(connection);
                    WecomSessionRow after=row.renewAccess(now);
                    if(repository.compareAndSet(connection,original,row,after)!=1)throw wecomFactsUnavailable();
                    JwtTokenPair pair;
                    try(var signing=new WecomRefreshIssueScope(after,publicIdentity.username(),home.getTenantCode(),connection,original)) {
                        pair=jwtTokenService.issueWecomRefresh(signing);
                    }
                    AuthLoginResponse response=loginResponse(signed.userId(),publicIdentity.username(),user.getRealName(),
                        home.getTenantCode(),tenants,permissions,false,pair);
                    done.set(true);
                    return new WecomRefreshResult(response,0,false);
                } finally {proof.close();}
            } catch(BusinessException classified) { status.setRollbackOnly();throw classified; }
            catch(SQLException | RuntimeException | Error failure) { status.setRollbackOnly();throw wecomFactsUnavailable(); }
            finally {org.springframework.jdbc.datasource.DataSourceUtils.releaseConnection(connection,primaryDataSource);}
        }); } catch(BusinessException classified) {throw classified;}
        catch(RuntimeException unavailable) {throw wecomFactsUnavailable();}
        if(result==null)throw wecomFactsUnavailable();
        if(result.failureCode()==1099)throw wecomReauthentication(result.idle());
        if(result.failureCode()==2007)throw new BusinessException(2007,"登录已失效，请重新登录",HttpStatus.UNAUTHORIZED);
        if(result.response()==null)throw wecomFactsUnavailable();
        return result.response();
    }

    private java.util.concurrent.atomic.AtomicBoolean requireWecomSessionUpdateBeforeCommit(Connection connection) {
        var holder=CurrentTenantMemberReader.requireTransaction(primaryDataSource);
        if(holder.getConnection()!=connection)throw wecomFactsUnavailable();
        var done=new java.util.concurrent.atomic.AtomicBoolean();
        Thread owner=Thread.currentThread();
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            private boolean active=true;
            @Override public void suspend(){active=false;}
            @Override public void beforeCommit(boolean readOnly) {
                if(readOnly || !active || !done.get() || Thread.currentThread()!=owner
                    || TransactionSynchronizationManager.getResource(primaryDataSource)!=holder
                    || holder.getConnection()!=connection)throw wecomFactsUnavailable();
            }
        });
        return done;
    }
    public AuthMeResponse currentUser() {
        try {
            JwtUserPrincipal principal = currentPrincipal();
            if (principal.isCrossTenant() && (principal.wecomSession() != null || principal.passwordSession() != null)) {
                return currentCrossTenantUser(principal);
            }
            if (publicLoginContexts == null || publicLoginTransaction == null) {
                throw new TenantLifecycleFenceException("本人资料主事务未配置");
            }
            AuthMeResponse result = publicLoginContexts.execute(publicLoginTransaction, status -> currentHomeUser(principal));
            if (result == null) throw new TenantLifecycleFenceException("本人资料结果不可核");
            return result;
        } catch (TenantLifecycleFenceException failure) { throw failure; }
        catch (IllegalStateException failure) { throw new TenantLifecycleFenceException("本人资料状态暂不可核"); }
    }

    private AuthMeResponse currentHomeUser(JwtUserPrincipal principal) {
        if(principal.wecomSession()!=null)return currentWecomUser(principal);
        requireIdentityAuthenticationInfrastructure();
        var identities = publicLoginMapper();
        if (isPlatformPrincipal(principal)) {
            PublicIdentitySecurityStateRow state = validateSecurityState(principal.userId(), identities.selectSecurityState(principal.userId()));
            PlatformIdentityProfileRow profile = requireCurrentPlatformProfile(principal,
                publicLoginSessions.getMapper(PlatformIdentityProfileMapper.class));
            return new AuthMeResponse(new AuthUserResponse(principal.userId(), profile.username(),
                profile.realName(), SYSTEM_TENANT_CODE), List.of(systemTenant(state)), profile.permissions());
        }
        requireHomePrincipal(principal);
        lifecycleWriteGuard.lockForEnabledPasswordLogin(principal.homeTenantCode(), primaryDataSource, publicLoginSessions);
        CurrentTenantMemberReader.HomeUserReadScope scope = currentTenantMemberReader.openSessionHomeUserReadScope(publicLoginSessions);
        TenantUserFactsRow user;
        CurrentTenantEffectivePermissionsReader.CurrentHomePermissions permissions;
        PublicIdentitySecurityStateRow state;
        try {
            state = validateSecurityState(principal.userId(), identities.selectSecurityState(principal.userId()));
            if (principal.passwordSession() == null) ensureCanAttemptLogin(scope.member().getEnabled(), scope.member().getDeleted(), state);
            user = currentTenantUserFactsReader.readCurrentHomeUserFacts(scope, publicLoginSessions.getMapper(TenantUserFactsMapper.class));
            permissions = currentTenantPermissionsReader.readCurrentHomePermissions(scope,
                publicLoginSessions.getMapper(TenantRolePermissionFactsMapper.class));
        } finally {
            scope.close();
        }
        var session = principal.passwordSession();
        PasswordActivityResponse projection = session == null || session.serverTime() == null ? null
            : new PasswordActivityResponse(session.serverTime().toString(),
                session.idleExpiresAt() == null ? null : session.idleExpiresAt().toString());
        return new AuthMeResponse(new AuthUserResponse(user.getUserId(), user.getUsername(), user.getRealName(),
            principal.homeTenantCode()), tenantResponses(identities, publicLoginSessions.getMapper(TenantDirectoryMapper.class),
                user.getUserId(), state.getDefaultTenantCode()),
            displayPermissions(permissions), projection);
    }

    /** 本企会话及跨企权限已由过滤器核验；此处只读取本人资料并返回当前跨企权限。 */
    private AuthMeResponse currentCrossTenantUser(JwtUserPrincipal principal) {
        if (publicLoginContexts == null || publicLoginTransaction == null || publicLoginSessions == null
            || principal.permissions() == null || principal.permissions().isEmpty()) {
            throw new TenantLifecycleFenceException("跨企业本人资料能力不可核");
        }
        AuthMeResponse response = publicLoginContexts.execute(publicLoginTransaction, status -> {
            var lifecycle = lifecycleWriteGuard.lockForEnabledPasswordLogin(
                principal.homeTenantCode(), primaryDataSource, publicLoginSessions);
            var identities = publicLoginMapper();
            var member = identities.lockMemberById(lifecycle.tenantId(), principal.userId());
            if (member == null || !Long.valueOf(principal.userId()).equals(member.getUserId())
                || !Long.valueOf(lifecycle.tenantId()).equals(member.getTenantId())
                || !Integer.valueOf(1).equals(member.getEnabled()) || !Integer.valueOf(0).equals(member.getDeleted())) {
                throw new BusinessException(2007, "登录已失效，请重新登录", HttpStatus.UNAUTHORIZED);
            }
            String memberName = strictSourceText(member.getLoginUsername());
            if (principal.passwordSession() != null && !memberName.equals(principal.username())
                || principal.wecomSession() != null && !memberName.equals(principal.wecomSession().memberUsername())) {
                throw new TenantLifecycleFenceException("跨企业会话与本企成员不一致");
            }
            var proof = new VerifiedRefresh(primaryDataSource,
                new JwtUserPrincipal(principal.userId(), memberName, principal.homeTenantCode(), List.of()));
            try (var scope = currentTenantMemberReader.openVerifiedRefreshScope(proof, publicLoginSessions)) {
                var state = validateSecurityState(principal.userId(), identities.lockSecurityState(principal.userId()));
                var keys = identities.lockGlobalLoginKeys(principal.userId());
                if (keys == null || !Long.valueOf(principal.userId()).equals(keys.userId()) || keys.username() == null
                    || !supportedGlobalVersion(keys.normalizationVersion())) {
                    throw new TenantLifecycleFenceException("跨企业公共身份不可核");
                }
                String globalName = new String(keys.username(), StandardCharsets.US_ASCII);
                if (!Arrays.equals(keys.username(), LoginIdentityKeys.username(globalName))
                    || principal.wecomSession() != null && !globalName.equals(principal.username())) {
                    throw new TenantLifecycleFenceException("跨企业公共身份不一致");
                }
                var user = currentTenantUserFactsReader.readCurrentHomeUserFacts(scope,
                    publicLoginSessions.getMapper(TenantUserFactsMapper.class));
                var password = principal.passwordSession();
                var wecom = principal.wecomSession();
                PasswordActivityResponse passwordProjection = password == null || password.serverTime() == null ? null
                    : new PasswordActivityResponse(password.serverTime().toString(),
                        password.idleExpiresAt() == null ? null : password.idleExpiresAt().toString());
                PasswordActivityResponse wecomProjection = wecom == null || wecom.serverTime() == null ? null
                    : new PasswordActivityResponse(wecom.serverTime().toString(),
                        wecom.idleExpiresAt() == null ? null : wecom.idleExpiresAt().toString());
                return new AuthMeResponse(new AuthUserResponse(principal.userId(), principal.username(),
                    user.getRealName(), principal.tenantCode()),
                    tenantResponses(identities, publicLoginSessions.getMapper(TenantDirectoryMapper.class),
                        principal.userId(), state.getDefaultTenantCode()), List.copyOf(principal.permissions()),
                    passwordProjection, wecomProjection);
            } finally { proof.close(); }
        });
        if (response == null) throw new TenantLifecycleFenceException("跨企业本人资料结果不可核");
        return response;
    }

    private AuthMeResponse currentWecomUser(JwtUserPrincipal principal) {
        if(!"wecom-session".equals(principal.authenticationSource()))throw wecomSessionUnavailable();
        requireHomePrincipal(principal);
        lifecycleWriteGuard.lockForEnabledPasswordLogin(principal.homeTenantCode(),primaryDataSource,publicLoginSessions);
        try(var scope=currentTenantMemberReader.openSessionHomeUserReadScope(publicLoginSessions)) {
            Connection connection=CurrentTenantMemberReader.requireTransaction(primaryDataSource).getConnection();
            var identity=readWecomPublicIdentity(connection,principal.userId());
            if(!identity.username().equals(principal.username()))throw wecomSessionUnavailable();
            var user=currentTenantUserFactsReader.readCurrentHomeUserFacts(scope,publicLoginSessions.getMapper(TenantUserFactsMapper.class));
            var permissions=displayPermissions(currentTenantPermissionsReader.readCurrentHomePermissions(scope,
                publicLoginSessions.getMapper(TenantRolePermissionFactsMapper.class)));
            var session=principal.wecomSession();
            if(session==null || session.serverTime()==null)throw wecomSessionUnavailable();
            return new AuthMeResponse(new AuthUserResponse(principal.userId(),identity.username(),user.getRealName(),principal.homeTenantCode()),
                tenantResponses(publicLoginMapper(),publicLoginSessions.getMapper(TenantDirectoryMapper.class),
                    principal.userId(),identity.defaultTenantCode()),permissions,null,
                new PasswordActivityResponse(session.serverTime().toString(),
                    session.idleExpiresAt()==null?null:session.idleExpiresAt().toString()));
        } catch(SQLException failure) {throw wecomSessionUnavailable();}
    }

    public record RecoveryRequestItem(String recoveryRequestId, String state, String requestedAt, String completedAt) { }
    public record RecoveryRequestPage(List<RecoveryRequestItem> records, long total, int page, int pageSize) {
        public RecoveryRequestPage { records = List.copyOf(records); }
    }

    private record RecoveryAccess(Authentication authentication, long userId, JwtUserPrincipal principal,
            JwtTokenService.IdentityTicketFacts identityTicket) { }

    /** 仅定位原请求主体及已登记应用；不表示本人认证或企业授权已通过。 */
    @com.fasterxml.jackson.annotation.JsonIgnoreType
    public static final class WecomRecoverySourceIntent {
        private final PrimaryTransactionContexts.CurrentTransaction original;
        private final Connection connection;
        private final RecoveryAccess access;
        private final String entryReference;
        private final java.util.Map<Long, String> memberCompanies;
        private final Thread owner = Thread.currentThread();
        private WecomRecoverySourceIntent(PrimaryTransactionContexts.CurrentTransaction original, Connection connection,
                RecoveryAccess access, String entryReference, java.util.Map<Long, String> memberCompanies) {
            if (original == null || connection == null || access == null || entryReference == null || entryReference.isBlank()
                || !StandardCharsets.UTF_8.newEncoder().canEncode(entryReference)) throw new TenantLifecycleFenceException("恢复来源定位不可核");
            this.original = original; this.connection = connection; this.access = access; this.entryReference = entryReference;
            this.memberCompanies = java.util.Map.copyOf(memberCompanies);
            requireBound(connection, original);
        }
        public void requireBound(Connection expected, PrimaryTransactionContexts.CurrentTransaction current) {
            if (Thread.currentThread() != owner || expected != connection || current == null
                || SecurityContextHolder.getContext().getAuthentication() != access.authentication()
                || !access.authentication().isAuthenticated()) throw new TenantLifecycleFenceException("恢复来源定位已失效");
            original.assertBound(connection); current.assertBound(connection);
        }
        public String entryReference() { requireBound(connection, original); return entryReference; }
        public long userId() { requireBound(connection, original); return access.userId(); }
        public java.util.Map<Long, String> memberCompanies() { requireBound(connection, original); return memberCompanies; }
        public String homeTenantCode() {
            requireBound(connection, original);
            JwtUserPrincipal principal = access.principal();
            return principal == null || !principal.isCrossTenant() && SYSTEM_TENANT_CODE.equals(principal.homeTenantCode())
                ? null : principal.homeTenantCode();
        }
        @Override public String toString() { return "WecomRecoverySourceIntent[本人来源定位]"; }
    }

    private RecoveryAccess recoveryAccess() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()
            || !(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs)
            || attrs.getRequest() == null) throw new BusinessException(1102, "请先重新登录", HttpStatus.UNAUTHORIZED);
        String header = attrs.getRequest().getHeader("Authorization");
        if (header == null || !header.startsWith("Bearer ")) throw new BusinessException(1102, "请先重新登录", HttpStatus.UNAUTHORIZED);
        if (authentication.getPrincipal() instanceof com.fms.security.IdentityOnlyRecoveryPrincipal identity) {
            try {
                var ticket = jwtTokenService.parseIdentityTicket(header.substring(7));
                if (ticket.userId() != identity.userId() || !ticket.challengeId().equals(identity.challengeId())) {
                    throw new IllegalArgumentException();
                }
                return new RecoveryAccess(authentication, identity.userId(), null, ticket);
            } catch (RuntimeException invalid) { throw new BusinessException(1102, "请先重新登录", HttpStatus.UNAUTHORIZED); }
        }
        if (authentication.getPrincipal() instanceof JwtUserPrincipal principal && principal.userId() > 0
            && (principal.passwordSession() != null || principal.wecomSession() != null)) {
            return new RecoveryAccess(authentication, principal.userId(), principal, null);
        }
        throw new BusinessException(1102, "请先重新登录", HttpStatus.UNAUTHORIZED);
    }

    private Long lockRecoveryHome(RecoveryAccess access) {
        JwtUserPrincipal principal = access.principal();
        if (principal == null || !principal.isCrossTenant() && SYSTEM_TENANT_CODE.equals(principal.homeTenantCode())) {
            return null;
        }
        return lifecycleWriteGuard.lockForEnabledPasswordLogin(principal.homeTenantCode(), primaryDataSource,
            publicLoginSessions).tenantId();
    }

    private void requireRecoveryAccess(RecoveryAccess access, PrimaryTransactionContexts.CurrentTransaction original,
            Connection connection, Long homeTenantId) {
        if (access == null || SecurityContextHolder.getContext().getAuthentication() != access.authentication()
            || !access.authentication().isAuthenticated()) throw new BusinessException(1102, "请先重新登录", HttpStatus.UNAUTHORIZED);
        original.assertBound(connection);
        if (access.identityTicket() != null) {
            var ticket = access.identityTicket();
            GlobalLoginIdentityCoverage.requireKnown(connection);
            var identities = publicLoginMapper();
            var state = validateSecurityState(access.userId(), identities.lockSecurityState(access.userId()));
            var keys = identities.lockGlobalLoginKeys(access.userId());
            if (keys == null || !Long.valueOf(access.userId()).equals(keys.userId()) || keys.username() == null
                || !supportedGlobalVersion(keys.normalizationVersion())
                || !Arrays.equals(keys.username(), LoginIdentityKeys.username(ticket.username()))
                || !Objects.equals(ticket.credentialVersion(), state.getPasswordChangedAtIso())) {
                throw new BusinessException(1102, "请先重新登录", HttpStatus.UNAUTHORIZED);
            }
            requirePublicChallenge(ticket, identities.lockPublicLoginChallenge(uuidBytes(ticket.challengeId())),
                Instant.now().truncatedTo(ChronoUnit.MICROS));
        } else {
            JwtUserPrincipal principal = access.principal();
            if (principal == null || access.authentication().getPrincipal() != principal) {
                throw new BusinessException(1102, "请先重新登录", HttpStatus.UNAUTHORIZED);
            }
            if (!principal.isCrossTenant() && SYSTEM_TENANT_CODE.equals(principal.homeTenantCode())) {
                var ticket = currentPasswordTicket();
                var subject = currentPasswordSubject(ticket);
                try (var locked = passwordSessions.lock(ticket.sessionId())) {
                    if (locked == null) throw new BusinessException(1102, "请先重新登录", HttpStatus.UNAUTHORIZED);
                    var state = locked.state();
                    Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
                    requirePasswordSession(ticket, subject, state, now);
                    if (ticket.expiresAt() == null || !now.isBefore(ticket.expiresAt()) || !state.usableAccessAt(now)) {
                        throw new BusinessException(1102, "请先重新登录", HttpStatus.UNAUTHORIZED);
                    }
                }
            } else {
                if (homeTenantId == null || homeTenantId <= 0) throw new TenantLifecycleFenceException("恢复本人企业来源不可核");
                requireCurrentLockedHomeIdentity(original, publicLoginSessions, access.authentication(), principal,
                    () -> homeTenantId);
                try (var home = currentTenantMemberReader.openSessionHomeUserReadScope(publicLoginSessions)) {
                    var user = currentTenantUserFactsReader.readCurrentHomeUserFacts(home,
                        publicLoginSessions.getMapper(TenantUserFactsMapper.class));
                    if (user == null || !Long.valueOf(access.userId()).equals(user.getUserId())) {
                        throw new TenantLifecycleFenceException("恢复本人企业用户来源不可核");
                    }
                }
            }
        }
        if (SecurityContextHolder.getContext().getAuthentication() != access.authentication()) {
            throw new TenantLifecycleFenceException("恢复本人身份绑定已变化");
        }
        original.assertBound(connection);
    }

    public RecoveryRequestPage recoveryRequests(String recoveryRequestId, int page, int pageSize) {
        if (page < 1 || pageSize < 1 || pageSize > 100) throw new BusinessException(1101, "恢复请求参数不合法", HttpStatus.BAD_REQUEST);
        Long selected = recoveryRequestId == null ? null : recoveryIdentifier(recoveryRequestId);
        RecoveryAccess access = recoveryAccess();
        try {
            return publicLoginContexts.execute(publicLoginTransaction, status -> {
                try (var original = publicLoginContexts.requireCurrent()) {
                    Connection connection = publicLoginSessions.getConnection();
                    Long homeTenantId = lockRecoveryHome(access);
                    requireRecoveryAccess(access, original, connection, homeTenantId);
                    String condition = selected == null ? "target_user_id=? AND state='PENDING'" : "target_user_id=? AND id=?";
                    try {
                        long total = 1;
                        if (selected == null) {
                            try (var count = connection.prepareStatement("SELECT COUNT(*) FROM identity_password_recovery_request WHERE " + condition)) {
                                count.setLong(1, access.userId());
                                try (var rows = count.executeQuery()) {
                                    if (!rows.next() || (total = rows.getLong(1)) < 0 || rows.wasNull() || rows.next()
                                        || rows.getWarnings() != null || count.getWarnings() != null) throw new SQLException();
                                }
                            }
                        }
                        var result = new ArrayList<RecoveryRequestItem>();
                        try (var query = connection.prepareStatement("SELECT id,state,requested_at_iso,completed_at_iso "
                                + "FROM identity_password_recovery_request WHERE " + condition
                                + (selected == null ? " ORDER BY requested_at_iso DESC,id DESC LIMIT ? OFFSET ?" : ""))) {
                            query.setLong(1, access.userId());
                            if (selected == null) {
                                query.setInt(2, pageSize);
                                query.setLong(3, Math.multiplyExact((long) page - 1, pageSize));
                            } else {
                                query.setLong(2, selected);
                            }
                            try (var rows = query.executeQuery()) {
                                while (rows.next()) {
                                    long id = rows.getLong(1); String state = rows.getString(2);
                                    String requested = rows.getString(3), completed = rows.getString(4);
                                    if (id <= 0 || !("PENDING".equals(state) || "COMPLETED".equals(state))
                                        || requested == null || ("PENDING".equals(state) != (completed == null))) throw new SQLException();
                                    Instant.parse(requested); if (completed != null) Instant.parse(completed);
                                    result.add(new RecoveryRequestItem(Long.toString(id), state, requested, completed));
                                }
                                if (rows.getWarnings() != null || query.getWarnings() != null) throw new SQLException();
                            }
                        }
                        if (selected != null && result.isEmpty()) throw new BusinessException(1104, "恢复请求不存在", HttpStatus.NOT_FOUND);
                        original.assertBound(connection);
                        return new RecoveryRequestPage(result, total, selected == null ? page : 1, pageSize);
                    } catch (SQLException | ArithmeticException failure) {
                        throw new TenantLifecycleFenceException("恢复请求读取不可核");
                    }
                }
            });
        } catch (BusinessException failure) { throw failure; }
        catch (RuntimeException failure) { throw new BusinessException(1107, "恢复验证状态暂不可核", HttpStatus.SERVICE_UNAVAILABLE); }
    }

    /** 已登录本人选择扫码恢复时才判断可选渠道。此检查不产生证明，也不代替原扫码核验。 */
    public void checkOwnRecoveryScan(String recoveryRequestId, String entryReference,
            com.fms.wecom.JdbcWecomCurrentApplications applications) {
        long requestId = recoveryIdentifier(recoveryRequestId);
        RecoveryAccess access = recoveryAccess();
        try {
            boolean possible = publicLoginContexts.execute(publicLoginTransaction, status -> {
                try (var original = publicLoginContexts.requireCurrent()) {
                    Connection connection = publicLoginSessions.getConnection();
                    Long home = lockRecoveryHome(access);
                    RecoveryLockedRequest request = lockRecoveryById(connection, requestId);
                    requireRecoveryAccess(access, original, connection, home);
                    if (request == null || request.userId() != access.userId()) throw recoveryRejected();
                    var identities = publicLoginMapper();
                    var state = validateSecurityState(access.userId(), identities.lockSecurityState(access.userId()));
                    if (!"PENDING".equals(request.state()) || !Objects.equals(request.credentialVersion(), state.getPasswordChangedAtIso())) {
                        throw new BusinessException(1105, "恢复请求状态已变化", HttpStatus.CONFLICT);
                    }
                    var candidates = new java.util.TreeMap<Long, String>();
                    var directories = publicLoginSessions.getMapper(TenantDirectoryMapper.class);
                    for (var member : identities.selectTenantMemberships(access.userId())) {
                        if (member.enabled() != 1 || member.deleted() != 0) continue;
                        var company = directories.findDirectoryById(member.tenantId());
                        if (company == null || !member.tenantId().equals(company.getId())) {
                            throw new TenantLifecycleFenceException("恢复本人企业来源不可核");
                        }
                        if (TenantStatus.enabled.name().equals(company.getStatus())
                            && candidates.put(member.tenantId(), company.getTenantCode()) != null) {
                            throw new TenantLifecycleFenceException("恢复本人成员关系重复");
                        }
                    }
                    var intent = new WecomRecoverySourceIntent(original, connection, access, entryReference, candidates);
                    return applications.hasPossibleRecoveryBinding(intent, connection, original);
                }
            });
            if (!possible) throw new BusinessException(1106, "当前没有可用的本人恢复验证方式", HttpStatus.CONFLICT);
        } catch (BusinessException failure) {
            if (failure.code() >= 1101 && failure.code() <= 1108) throw failure;
            if (failure.code() == 2007 || failure.code() == 2003) {
                throw new BusinessException(1102, "请先重新登录", HttpStatus.UNAUTHORIZED);
            }
            throw new BusinessException(1107, "恢复验证状态暂不可核", HttpStatus.SERVICE_UNAVAILABLE);
        } catch (RuntimeException unavailable) {
            throw new BusinessException(1107, "恢复验证状态暂不可核", HttpStatus.SERVICE_UNAVAILABLE);
        }
    }

    private static long recoveryIdentifier(String text) {
        if (text == null || !text.matches("[1-9][0-9]{0,18}")) {
            throw new BusinessException(1101, "恢复请求参数不合法", HttpStatus.BAD_REQUEST);
        }
        try { return Long.parseLong(text); }
        catch (NumberFormatException invalid) { throw new BusinessException(1101, "恢复请求参数不合法", HttpStatus.BAD_REQUEST); }
    }

    public record RecoveryCompletion(String recoveryRequestId, String state) { }

    private record RecoveryLockedRequest(long id, long userId, String credentialVersion, String state,
            long revision, String completedAt) { }

    private enum RecoveryOutcome { COMPLETED, REJECTED }

    public com.fms.wecom.WecomLoginAttempts.RecoveryBinding lockWecomRecoveryRequest(Connection connection,
            PrimaryTransactionContexts.CurrentTransaction original, String requestId,
            com.fms.wecom.WecomLoginAttempts.RecoveryBinding expected) {
        original.assertBound(connection);
        long id = expected == null ? recoveryIdentifier(requestId) : expected.requestId();
        RecoveryLockedRequest request = lockRecoveryById(connection, id);
        if (request == null || !"PENDING".equals(request.state()) || request.revision() == Long.MAX_VALUE) {
            throw recoveryRejected();
        }
        var binding = new com.fms.wecom.WecomLoginAttempts.RecoveryBinding(id, request.revision(), request.userId());
        if (expected != null && !expected.equals(binding)) throw recoveryRejected();
        return binding;
    }

    /** 原扫码完成窗已锁定尝试与申请，仅核真实员工/成员及当前公共凭据。 */
    public String checkWecomRecoveryIdentity(com.fms.wecom.WecomLoginAttempts.VerifiedWecomIdentity identity,
            com.fms.wecom.WecomLoginEmployeeReader.CurrentEmployeeBinding employee,
            com.fms.wecom.WecomLoginAttempts.RecoveryBinding binding, Connection connection,
            PrimaryTransactionContexts.CurrentTransaction original) {
        if (identity.purpose() != com.fms.wecom.WecomLoginAttempts.Purpose.PASSWORD_RECOVERY
            || !employee.enabled() || !Long.valueOf(binding.userId()).equals(employee.userId())) throw recoveryRejected();
        identity.requireUnchangedExistingBinding(employee.employeeId(), binding.userId());
        try (var scope = new WecomBoundMemberReader(publicLoginContexts, currentTenantMemberReader)
            .lockCurrent(identity, employee, connection, original)) {
            scope.requireWecomIdentity(identity);
            currentTenantUserFactsReader.readCurrentHomeUserFacts(scope);
            RecoveryLockedRequest pending = lockRecoveryById(connection, binding.requestId());
            if (pending == null || pending.userId() != binding.userId() || pending.revision() != binding.requestRevision()
                || !"PENDING".equals(pending.state())) throw recoveryRejected();
            var state = validateSecurityState(binding.userId(), publicLoginMapper().lockSecurityState(binding.userId()));
            if (!pending.credentialVersion().equals(state.getPasswordChangedAtIso())) {
                throw new BusinessException(1105, "恢复请求状态已变化", HttpStatus.CONFLICT);
            }
            return pending.credentialVersion();
        }
    }

    private static BusinessException recoveryRejected() {
        return new BusinessException(1103, "本次恢复验证未通过", HttpStatus.FORBIDDEN);
    }

    private com.fms.wecom.WecomRecoveryProofs.HeldProof openRecoveryProof(String token, long requestId, Connection connection,
            PrimaryTransactionContexts.CurrentTransaction original) {
        if (token == null) return null;
        if (wecomRecoveryProofs == null) throw new BusinessException(1107, "恢复验证状态暂不可核", HttpStatus.SERVICE_UNAVAILABLE);
        return wecomRecoveryProofs.open(token, requestId, connection, original);
    }

    RecoveryCompletion completeRecovery(AuthRecoveryCompleteRequest request) {
        if (request == null || request.newPassword() == null || request.newPassword().isBlank()
            || (request.currentPassword() == null) == (request.verificationToken() == null)
            || request.currentPassword() != null && request.currentPassword().isBlank()
            || request.verificationToken() != null && request.verificationToken().isBlank()) {
            throw new BusinessException(1101, "恢复请求参数不合法", HttpStatus.BAD_REQUEST);
        }
        long requestId = recoveryIdentifier(request.recoveryRequestId());
        SecurityContext recoveryContext = SecurityContextHolder.getContext();
        RecoveryAuditArchiveSource source;
        try {
            return completeRecoveryAttempt(request, requestId, recoveryContext, null, null);
        } catch (RecoveryArchiveRequired verified) {
            source = verified.source;
        }
        for (int attempt = 0; attempt < 3; attempt++) {
            PlatformIdentityLoginAuditWriter.RecoveryArchive archive;
            try {
                archive = identityLoginAuditWriter.prefetchRecovery(source);
            } catch (RuntimeException unavailable) {
                throw new BusinessException(1107, "恢复验证状态暂不可核", HttpStatus.SERVICE_UNAVAILABLE);
            }
            try {
                return completeRecoveryAttempt(request, requestId, recoveryContext, source, archive);
            } catch (ArchiveSnapshotChanged changed) {
                // 原事务已确认回滚，保持原请求身份重新核归档。
                continue;
            }
        }
        throw new BusinessException(1107, "恢复验证状态暂不可核", HttpStatus.SERVICE_UNAVAILABLE);
    }

    private RecoveryCompletion completeRecoveryAttempt(AuthRecoveryCompleteRequest request, long requestId,
        SecurityContext recoveryContext, RecoveryAuditArchiveSource archiveSource,
        PlatformIdentityLoginAuditWriter.RecoveryArchive archive) {
        var completion = new java.util.concurrent.atomic.AtomicInteger(-1);
        var mutated = new java.util.concurrent.atomic.AtomicBoolean();
        try {
            RecoveryOutcome result = publicLoginContexts.execute(publicLoginTransaction, status -> {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override public void afterCompletion(int value) { completion.set(value); }
                });
                Connection connection = publicLoginSessions.getConnection();
                try (var original = publicLoginContexts.requireCurrent();
                     var proof = openRecoveryProof(request.verificationToken(), requestId, connection, original)) {
                    RecoveryLockedRequest before = lockRecoveryById(connection, requestId);
                    if (before == null) throw recoveryRejected();
                    long userId = before.userId();
                    boolean pending = "PENDING".equals(before.state()) && before.completedAt() == null && before.revision() < Long.MAX_VALUE;
                    if (proof != null && !pending) {
                        throw new BusinessException(1105, "恢复请求状态已变化", HttpStatus.CONFLICT);
                    }
                    if (proof != null) {
                        proof.lock(new com.fms.wecom.WecomLoginAttempts.RecoveryBinding(requestId, before.revision(), userId),
                            before.credentialVersion());
                        try {
                            var member = WecomBoundMemberReader.read(connection, proof.sourceTenantId(), userId);
                            if (member.getEnabled() != 1 || member.getDeleted() != 0) throw recoveryRejected();
                        } catch (SQLException unavailable) {
                            throw new TenantLifecycleFenceException("恢复成员来源不可核");
                        }
                    }
                    var identities = publicLoginMapper();
                    var state = validateSecurityState(userId, identities.lockSecurityState(userId));
                    var keys = identities.lockGlobalLoginKeys(userId);
                    if (keys == null || !Long.valueOf(userId).equals(keys.userId())) throw new TenantLifecycleFenceException("恢复公共身份不可核");
                    byte[] username = keys.username();
                    if (username != null) {
                        try {
                            if (username.length == 0 || username.length > 256) throw new CharacterCodingException();
                            StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(username));
                        } catch (CharacterCodingException invalid) {
                            throw new TenantLifecycleFenceException("恢复公共身份原文不可核");
                        }
                    }
                    Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
                    String extendedUntil = proof == null ? extendedPasswordLockUntil(state, now) : null;
                    if (extendedUntil != null) {
                        mutated.set(true);
                        extendPasswordLock(identities, state, extendedUntil);
                        original.assertBound(connection);
                        return RecoveryOutcome.REJECTED;
                    }
                    var credential = publicLoginSessions.getMapper(PlatformIdentityCredentialMapper.class)
                        .findForComparison(userId);
                    if (credential == null || !Long.valueOf(userId).equals(credential.getUserId())
                        || credential.getPasswordHash() == null || credential.getPasswordHash().isBlank()) {
                        throw new TenantLifecycleFenceException("恢复凭据来源不可核");
                    }
                    if (proof == null && !matchesCredential(request.currentPassword(), credential.getPasswordHash())) {
                        mutated.set(true);
                        recordWrongPassword(identities, state, now);
                        original.assertBound(connection);
                        return RecoveryOutcome.REJECTED;
                    }
                    if (!pending || !Objects.equals(before.credentialVersion(), state.getPasswordChangedAtIso())) {
                        throw new BusinessException(1105, "恢复请求状态已变化", HttpStatus.CONFLICT);
                    }
                    var verification = proof == null ? new RecoveryPasswordVerification(original, connection, recoveryContext, before) : null;
                    PasswordHistory history = lockPasswordHistory(connection, userId, credential.getPasswordHash());
                    try {
                        validateNewPassword(new AuthChangePasswordRequest(request.currentPassword(), request.newPassword()),
                            credential.getPasswordHash(), history);
                    } catch (BusinessException invalid) {
                        if (invalid.code() == 2009 || invalid.code() == 2010) {
                            throw new BusinessException(1101, "恢复请求参数不合法", HttpStatus.BAD_REQUEST);
                        }
                        throw invalid;
                    }
                    original.assertBound(connection);
                    // 首次只验证本人资格，退出事务之后才读归档；外部证明只在实际提交的尝试中消费。
                    if (archiveSource == null) throw new RecoveryArchiveRequired(new RecoveryAuditArchiveSource(before, recoveryContext));
                    archiveSource.requireSameRequest(before);
                    String changedAt = nextPasswordVersion(state);
                    String encoded = encodeCredential(request.newPassword());
                    String completedAt = new java.time.format.DateTimeFormatterBuilder().appendInstant(6).toFormatter()
                        .format(Instant.now().truncatedTo(ChronoUnit.MICROS));
                    var audited = requirePublicLoginAuditBeforeCommit();
                    mutated.set(true);
                    if (verification != null) verification.consume(original, connection, recoveryContext, before);
                    else proof.consume();
                    if (writePassword(connection, userId, encoded, changedAt) != 1) {
                        throw new TenantLifecycleFenceException("恢复凭据更新行数不符");
                    }
                    advancePasswordHistory(connection, userId, history, encoded);
                    requirePasswordUpdate(state, validateSecurityState(userId, identities.selectSecurityState(userId)), changedAt);
                    try (var update = connection.prepareStatement("UPDATE identity_password_recovery_request "
                            + "SET state='COMPLETED',revision=revision+1,completed_at_iso=? "
                            + "WHERE id=? AND target_user_id=? AND state='PENDING' AND revision=? AND credential_version_iso=?")) {
                        update.setString(1, completedAt); update.setLong(2, before.id()); update.setLong(3, userId);
                        update.setLong(4, before.revision()); update.setString(5, before.credentialVersion());
                        if (update.executeUpdate() != 1 || update.getWarnings() != null) throw new SQLException();
                    } catch (SQLException failure) { throw new TenantLifecycleFenceException("恢复请求状态更新不可核"); }
                    RecoveryLockedRequest after = lockRecoveryById(connection, requestId);
                    if (after == null || after.id() != before.id() || after.userId() != before.userId()
                        || !before.credentialVersion().equals(after.credentialVersion())
                        || !"COMPLETED".equals(after.state()) || after.revision() != before.revision() + 1
                        || !completedAt.equals(after.completedAt())) {
                        throw new TenantLifecycleFenceException("恢复请求状态读回不一致");
                    }
                    var fact = new RecoveryCompletedFact(original, connection, recoveryContext, before, after, username);
                    appendRecoverySuccess(fact, archive);
                    audited.set(true);
                    return RecoveryOutcome.COMPLETED;
                }
            });
            if (completion.get() != TransactionSynchronization.STATUS_COMMITTED || result == null) {
                throw new BusinessException(1108, "恢复提交结果暂未确认", HttpStatus.SERVICE_UNAVAILABLE);
            }
            if (result == RecoveryOutcome.REJECTED) {
                throw new BusinessException(1103, "本次恢复验证未通过", HttpStatus.FORBIDDEN);
            }
            return new RecoveryCompletion(Long.toString(requestId), "COMPLETED");
        } catch (RecoveryArchiveRequired | ArchiveSnapshotChanged retry) {
            if (completion.get() != TransactionSynchronization.STATUS_ROLLED_BACK) {
                throw new BusinessException(1108, "恢复提交结果暂未确认", HttpStatus.SERVICE_UNAVAILABLE);
            }
            throw retry;
        } catch (BusinessException failure) {
            if (mutated.get() && completion.get() != TransactionSynchronization.STATUS_COMMITTED
                && completion.get() != TransactionSynchronization.STATUS_ROLLED_BACK) {
                throw new BusinessException(1108, "恢复提交结果暂未确认", HttpStatus.SERVICE_UNAVAILABLE);
            }
            throw failure;
        } catch (RuntimeException failure) {
            if (mutated.get() && completion.get() != TransactionSynchronization.STATUS_ROLLED_BACK) {
                throw new BusinessException(1108, "恢复提交结果暂未确认", HttpStatus.SERVICE_UNAVAILABLE);
            }
            throw new BusinessException(1107, "恢复验证状态暂不可核", HttpStatus.SERVICE_UNAVAILABLE);
        }
    }

    private static final class RecoveryArchiveRequired extends RuntimeException {
        private final RecoveryAuditArchiveSource source;
        private RecoveryArchiveRequired(RecoveryAuditArchiveSource source) { this.source = source; }
    }

    /** 仅由已经完成本人验证的原恢复事务签出，供同请求在锁外预取，不携带口令或企微证明。 */
    public static final class RecoveryAuditArchiveSource {
        private final RecoveryLockedRequest verified;
        private final SecurityContext security;
        private final Authentication authentication;
        private final Thread owner = Thread.currentThread();
        private final ServletRequestAttributes attributes;
        private final HttpServletRequest request;
        private final String address;

        private RecoveryAuditArchiveSource(RecoveryLockedRequest verified, SecurityContext security) {
            if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes current)
                || current.getRequest() == null) throw new TenantLifecycleFenceException("恢复审计请求来源不可核");
            this.verified = verified;
            this.security = security;
            this.authentication = security.getAuthentication();
            this.attributes = current;
            this.request = current.getRequest();
            this.address = request.getRemoteAddr();
            requireCurrent();
        }

        public AuditEventIdentity identity() {
            requireCurrent();
            return recoveryAuditIdentity(verified.id());
        }

        public void requireCurrent() {
            if (Thread.currentThread() != owner || SecurityContextHolder.getContext() != security
                || security.getAuthentication() != authentication
                || RequestContextHolder.getRequestAttributes() != attributes || attributes.getRequest() != request
                || address == null || address.isBlank() || address.length() > 128 || !address.equals(request.getRemoteAddr())) {
                throw new TenantLifecycleFenceException("恢复归档来源绑定已失效");
            }
        }

        private void requireSameRequest(RecoveryLockedRequest before) {
            requireCurrent();
            if (!verified.equals(before)) throw new BusinessException(1105, "恢复请求状态已变化", HttpStatus.CONFLICT);
        }

        @Override public String toString() { return "RecoveryAuditArchiveSource[恢复来源不回显]"; }
    }

    private static AuditEventIdentity recoveryAuditIdentity(long requestId) {
        return new AuditEventIdentity("user.password-recovery.completed.v1", Long.toString(requestId), null);
    }

    private static RecoveryLockedRequest lockRecoveryById(Connection connection, long requestId) {
        try (var query = connection.prepareStatement("SELECT id,target_user_id,credential_version_iso,state,revision,completed_at_iso "
                + "FROM identity_password_recovery_request WHERE id=? LIMIT 2 FOR UPDATE")) {
            query.setLong(1, requestId);
            try (var rows = query.executeQuery()) {
                if (!rows.next()) {
                    if (rows.getWarnings() != null || query.getWarnings() != null) throw new SQLException();
                    return null;
                }
                long id = rows.getLong(1), userId = rows.getLong(2);
                String version = rows.getString(3), state = rows.getString(4);
                long revision = rows.getLong(5); String completedAt = rows.getString(6);
                if (id != requestId || userId <= 0 || version == null || revision <= 0
                    || !("PENDING".equals(state) || "COMPLETED".equals(state))
                    || ("PENDING".equals(state) != (completedAt == null)) || rows.next()
                    || rows.getWarnings() != null || query.getWarnings() != null) throw new SQLException();
                Instant.parse(version); if (completedAt != null) Instant.parse(completedAt);
                return new RecoveryLockedRequest(id, userId, version, state, revision, completedAt);
            }
        } catch (SQLException | java.time.DateTimeException failure) {
            throw new TenantLifecycleFenceException("恢复请求来源不可核");
        }
    }

    /** 仅锁内口令比较成功后构造，一次消费绑定请求、原事务及本人。 */
    private static final class RecoveryPasswordVerification {
        private final PrimaryTransactionContexts.CurrentTransaction original;
        private final Connection connection;
        private final SecurityContext securityContext;
        private final RecoveryLockedRequest request;
        private final Thread owner = Thread.currentThread();
        private boolean consumed;
        private RecoveryPasswordVerification(PrimaryTransactionContexts.CurrentTransaction original, Connection connection,
                SecurityContext securityContext, RecoveryLockedRequest request) {
            this.original = original; this.connection = connection; this.securityContext = securityContext; this.request = request;
            original.assertBound(connection);
        }
        private void consume(PrimaryTransactionContexts.CurrentTransaction expected, Connection actual,
                SecurityContext caller, RecoveryLockedRequest current) {
            if (consumed || Thread.currentThread() != owner || expected != original || actual != connection
                || caller != securityContext || current != request || SecurityContextHolder.getContext() != securityContext) {
                throw new TenantLifecycleFenceException("恢复本人验证范围无效");
            }
            original.assertBound(connection); consumed = true;
        }
        @Override public String toString() { return "RecoveryPasswordVerification[验证事实已隐藏]"; }
    }

    private static final class RecoveryCompletedFact {
        private final PrimaryTransactionContexts.CurrentTransaction original;
        private final Connection connection;
        private final SecurityContext securityContext;
        private final long userId;
        private final long requestId;
        private final byte[] username;
        private final String occurredAtIso;
        private final Thread owner = Thread.currentThread();
        private boolean consumed;
        private RecoveryCompletedFact(PrimaryTransactionContexts.CurrentTransaction original, Connection connection,
                SecurityContext securityContext, RecoveryLockedRequest before, RecoveryLockedRequest after, byte[] username) {
            if (before == null || after == null || before.id() <= 0
                || before.id() != after.id() || before.userId() != after.userId()
                || !"PENDING".equals(before.state()) || before.completedAt() != null
                || !"COMPLETED".equals(after.state()) || after.revision() != before.revision() + 1
                || after.completedAt() == null) {
                throw new TenantLifecycleFenceException("恢复审计真实状态不可核");
            }
            this.original = original; this.connection = connection; this.securityContext = securityContext;
            this.requestId = before.id(); this.userId = before.userId();
            this.username = username == null ? null : username.clone();
            this.occurredAtIso = Instant.parse(after.completedAt()).truncatedTo(ChronoUnit.SECONDS).toString();
            original.assertBound(connection);
        }

        private AuditSourceColumns sourceColumns() {
            var identity = recoveryAuditIdentity(requestId);
            return new AuditSourceColumns(identity.sourceNamespace().getBytes(StandardCharsets.US_ASCII),
                identity.eventKey().getBytes(StandardCharsets.US_ASCII), 0, null,
                identity.candidateHash("PLATFORM", "1"));
        }
        private void consume() {
            if (consumed || Thread.currentThread() != owner
                || SecurityContextHolder.getContext() != securityContext) {
                throw new TenantLifecycleFenceException("恢复审计事实已失效");
            }
            original.assertBound(connection); consumed = true;
        }
        @Override public String toString() { return "RecoveryCompletedFact[身份事实已隐藏]"; }
    }

    private void appendRecoverySuccess(RecoveryCompletedFact fact, PlatformIdentityLoginAuditWriter.RecoveryArchive archive) {
        fact.consume();
        if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes)
            || attributes.getRequest() == null || identityLoginAuditWriter == null) {
            throw new TenantLifecycleFenceException("恢复审计请求来源不可核");
        }
        HttpServletRequest request = attributes.getRequest();
        String address = request.getRemoteAddr();
        if (address == null || address.isBlank() || address.length() > 128) {
            throw new TenantLifecycleFenceException("恢复审计连接地址不可核");
        }
        String before = "{\"recovery_request_id\":\"" + fact.requestId + "\",\"recovery_request_state\":\"PENDING\"}";
        String after = "{\"recovery_request_id\":\"" + fact.requestId + "\",\"recovery_request_state\":\"COMPLETED\"}";
        byte[] target = Long.toString(fact.userId).getBytes(StandardCharsets.US_ASCII);
        var intent = new IdentityLoginAuditIntent(null, "PUBLIC_IDENTITY", "AUTH_PASSWORD_CHANGE", fact.userId,
            fact.username, null, fact.userId, fact.username, "PUBLIC_IDENTITY", target,
            "本人安全恢复设密成功", before, after, attributes, request, SecurityContextHolder.getContext(), address,
            fact.occurredAtIso, fact);
        identityLoginAuditWriter.appendRecovery(intent, archive);
    }

    public void changePassword(AuthChangePasswordRequest request) {
        JwtUserPrincipal principal = currentPrincipal();
        if (request == null || publicLoginContexts == null || publicLoginTransaction == null
            || publicLoginSessions == null || passwordChangeAuditWriter == null) {
            throw new TenantLifecycleFenceException("本人改密能力未配置");
        }
        PasswordChangeOutcome outcome = publicLoginContexts.execute(publicLoginTransaction, status -> {
            var identities = publicLoginMapper();
            Connection connection = CurrentTenantMemberReader.requireTransaction(primaryDataSource).getConnection();
            if (isPlatformPrincipal(principal)) {
                var profiles = publicLoginSessions.getMapper(PlatformIdentityProfileMapper.class).lockCurrent(principal.userId());
                if (profiles == null || profiles.size() != 1 || profiles.getFirst() == null) {
                    throw new BusinessException(2007, "登录已失效，请重新登录", HttpStatus.UNAUTHORIZED);
                }
                var profile = profiles.getFirst();
                if (!principal.username().equals(profile.username()) || !Integer.valueOf(1).equals(profile.enabled())
                    || !Integer.valueOf(0).equals(profile.deleted())) throw new BusinessException(2003, "账号已停用", HttpStatus.FORBIDDEN);
                PublicIdentitySecurityStateRow before = validateSecurityState(principal.userId(), identities.lockSecurityState(principal.userId()));
                PlatformIdentityCredentialRow credential = publicLoginSessions.getMapper(PlatformIdentityCredentialMapper.class)
                    .findForComparison(principal.userId());
                requireCredential(principal.userId(), credential);
                var refusal = passwordChangeRefusal(request, credential, identities, before);
                if (refusal != null) return refusal;
                PasswordHistory history = lockPasswordHistory(connection, principal.userId(), credential.getPasswordHash());
                validateNewPassword(request, credential.getPasswordHash(), history);
                String changedAt = nextPasswordVersion(before);
                String encodedPassword = encodeCredential(request.newPassword());
                var auditWritten = requirePublicLoginAuditBeforeCommit();
                if (writePassword(connection, principal.userId(), encodedPassword, changedAt) != 1) {
                    throw new TenantLifecycleFenceException("本人公共凭据更新行数不符");
                }
                advancePasswordHistory(connection, principal.userId(), history, encodedPassword);
                PublicIdentitySecurityStateRow after = validateSecurityState(principal.userId(), identities.selectSecurityState(principal.userId()));
                requirePasswordUpdate(before, after, changedAt);
                appendKnownLoginAudit("AUTH_PASSWORD_CHANGE", "PLATFORM_USER", principal.userId(), profile.usernameBytes(),
                    profile.realName(), principal.userId(), profile.usernameBytes(), "AUTH_USER", profile.usernameBytes(),
                    publicPasswordState(before.getForceChangePassword()), publicPasswordState(0));
                auditWritten.set(true);
                return PasswordChangeOutcome.CHANGED;
            }
            requireHomePrincipal(principal);
            var lifecycle = lifecycleWriteGuard.lockForEnabledPasswordLogin(principal.homeTenantCode(), primaryDataSource, publicLoginSessions);
            TenantDirectoryRow tenant = publicLoginSessions.getMapper(TenantDirectoryMapper.class).findDirectory(principal.homeTenantCode());
            if (tenant == null || tenant.getId() == null || tenant.getId() != lifecycle.tenantId()) {
                throw new TenantLifecycleFenceException("本人改密企业身份不一致");
            }
            try (var scope = currentTenantMemberReader.openSessionHomeUserReadScope(publicLoginSessions)) {
                PublicIdentitySecurityStateRow before = validateSecurityState(principal.userId(), identities.lockSecurityState(principal.userId()));
                TenantUserFactsRow user = currentTenantUserFactsReader.readCurrentHomeUserFacts(scope,
                    publicLoginSessions.getMapper(TenantUserFactsMapper.class));
                PlatformIdentityCredentialRow credential = publicLoginSessions.getMapper(PlatformIdentityCredentialMapper.class)
                    .findForComparison(principal.userId());
                requireCredential(principal.userId(), credential);
                var refusal = passwordChangeRefusal(request, credential, identities, before);
                if (refusal != null) return refusal;
                PasswordHistory history = lockPasswordHistory(connection, principal.userId(), credential.getPasswordHash());
                validateNewPassword(request, credential.getPasswordHash(), history);
                String changedAt = nextPasswordVersion(before);
                String encodedPassword = encodeCredential(request.newPassword());
                var auditWritten = requirePublicLoginAuditBeforeCommit();
                if (writePassword(connection, principal.userId(), encodedPassword, changedAt) != 1) {
                    throw new TenantLifecycleFenceException("本人公共凭据更新行数不符");
                }
                advancePasswordHistory(connection, principal.userId(), history, encodedPassword);
                PublicIdentitySecurityStateRow after = validateSecurityState(principal.userId(), identities.selectSecurityState(principal.userId()));
                requirePasswordUpdate(before, after, changedAt);
                try (var intent = new PasswordChangeIntent(publicLoginContexts.requireCurrent(), connection,
                    principal, tenant, user, before.getForceChangePassword())) {
                    passwordChangeAuditWriter.append(intent);
                }
                auditWritten.set(true);
                return PasswordChangeOutcome.CHANGED;
            }
        });
        if (outcome == null) throw new TenantLifecycleFenceException("本人改密提交结果不可核");
        if (outcome == PasswordChangeOutcome.LOCKED) throw new BusinessException(2004, "账号已锁定", HttpStatus.FORBIDDEN);
        if (outcome == PasswordChangeOutcome.WRONG_PASSWORD) throw new BusinessException(2008, "原密码错误", HttpStatus.BAD_REQUEST);
    }

    private enum PasswordChangeOutcome { CHANGED, WRONG_PASSWORD, LOCKED }

    private PasswordChangeOutcome passwordChangeRefusal(AuthChangePasswordRequest request,
            PlatformIdentityCredentialRow credential, PublicIdentityAuthenticationMapper identities,
            PublicIdentitySecurityStateRow state) {
        Instant now = Instant.now();
        String until = extendedPasswordLockUntil(state, now);
        if (until != null) {
            extendPasswordLock(identities, state, until);
            return PasswordChangeOutcome.LOCKED;
        }
        if (!matchesCredential(request.oldPassword(), credential.getPasswordHash())) {
            recordWrongPassword(identities, state, now);
            return PasswordChangeOutcome.WRONG_PASSWORD;
        }
        return null;
    }

    private static void requirePasswordUpdate(PublicIdentitySecurityStateRow before, PublicIdentitySecurityStateRow row, String changedAt) {
        requireLockState(before, row, 0, null);
        if (!Integer.valueOf(0).equals(row.getForceChangePassword()) || !changedAt.equals(row.getPasswordChangedAtIso())) {
            throw new TenantLifecycleFenceException("本人公共凭据更新结果不一致");
        }
    }

    private static String publicPasswordState(int forceChange) {
        return "{\"forceChangePassword\":" + (forceChange == 1) + "}";
    }

    private boolean matchesCredential(String candidate, String encoded) {
        try { return passwordEncoder.matches(candidate, encoded); }
        catch (RuntimeException failure) { throw new TenantLifecycleFenceException("凭据比较不可核"); }
    }

    private String encodeCredential(String candidate) {
        try {
            String encoded = passwordEncoder.encode(candidate);
            if (encoded == null || encoded.isBlank()) throw new IllegalStateException();
            return encoded;
        } catch (RuntimeException failure) { throw new TenantLifecycleFenceException("凭据编码不可核"); }
    }

    private void validateNewPassword(AuthChangePasswordRequest request, String currentHash, PasswordHistory history) {
        if (matchesCredential(request.newPassword(), currentHash)) {
            throw new BusinessException(2009, "新密码不能与原密码相同", HttpStatus.BAD_REQUEST);
        }
        String value = request.newPassword();
        if (value.codePointCount(0, value.length()) < 8 || value.chars().noneMatch(ch -> ch >= 'A' && ch <= 'Z')
            || value.chars().noneMatch(ch -> ch >= 'a' && ch <= 'z')
            || value.chars().noneMatch(ch -> ch >= '0' && ch <= '9')) {
            throw new BusinessException(2010, "新密码须至少 8 位并包含大小写字母和数字", HttpStatus.BAD_REQUEST);
        }
        for (String previous : history.previous) {
            if (previous != null && matchesCredential(value, previous)) {
                throw new BusinessException(2009, "新密码不能与近期密码相同", HttpStatus.BAD_REQUEST);
            }
        }
    }

    /** 仅在已锁定公共身份行的原事务内使用，散列不离开认证写入范围。 */
    @com.fasterxml.jackson.annotation.JsonIgnoreType
    private static final class PasswordHistory {
        private final String current;
        private final String[] previous;
        private final int count;
        private PasswordHistory(String current, String[] previous, int count) {
            this.current = current; this.previous = previous.clone(); this.count = count;
        }
        @Override public String toString() { return "PasswordHistory[凭据事实已隐藏]"; }
    }

    private static PasswordHistory lockPasswordHistory(Connection connection, long userId, String currentHash) {
        String query = "SELECT coverage_state,history_count,current_hash,history_1,history_2,history_3,history_4,history_5 "
            + "FROM identity_password_history WHERE user_id=? FOR UPDATE";
        try (var statement = connection.prepareStatement(query)) {
            statement.setLong(1, userId);
            try (var rows = statement.executeQuery()) {
                if (!rows.next() || !"KNOWN".equals(rows.getString(1))) throw new IllegalStateException();
                int count = rows.getInt(2);
                if (rows.wasNull() || count < 0 || count > 5) throw new IllegalStateException();
                String current = rows.getString(3);
                if (current == null || current.isBlank() || current.length() > 2048 || !current.equals(currentHash)) {
                    throw new IllegalStateException();
                }
                String[] previous = new String[5];
                for (int i = 0; i < previous.length; i++) {
                    previous[i] = rows.getString(i + 4);
                    if ((i < count && (previous[i] == null || previous[i].isBlank() || previous[i].length() > 2048))
                        || (i >= count && previous[i] != null)) throw new IllegalStateException();
                }
                if (rows.next() || rows.getWarnings() != null || statement.getWarnings() != null) throw new IllegalStateException();
                return new PasswordHistory(current, previous, count);
            }
        } catch (SQLException | RuntimeException failure) {
            throw new TenantLifecycleFenceException("密码历史事实不可核");
        }
    }

    private static int writePassword(Connection connection, long userId, String encodedPassword, String changedAt) {
        if (encodedPassword == null || encodedPassword.isBlank()) throw new TenantLifecycleFenceException("凭据编码不可核");
        String sql = "UPDATE platform_identity_user SET password_hash=?,force_change_password=0,password_changed_at_iso=?,"
            + "login_lock_revision=CASE WHEN login_fail_count<>0 OR locked_until_iso IS NOT NULL "
            + "THEN login_lock_revision+1 ELSE login_lock_revision END,"
            + "login_fail_count=0,locked_until_iso=NULL,update_time=CURRENT_TIMESTAMP WHERE user_id=?";
        try (var statement = connection.prepareStatement(sql)) {
            statement.setString(1, encodedPassword); statement.setString(2, changedAt); statement.setLong(3, userId);
            int changed = statement.executeUpdate();
            if (statement.getWarnings() != null) throw new IllegalStateException();
            return changed;
        } catch (SQLException | RuntimeException failure) {
            throw new TenantLifecycleFenceException("本人公共凭据更新不可核");
        }
    }

    private static void advancePasswordHistory(Connection connection, long userId, PasswordHistory before, String encodedPassword) {
        String sql = "UPDATE identity_password_history SET history_5=history_4,history_4=history_3,history_3=history_2,"
            + "history_2=history_1,history_1=current_hash,current_hash=?,history_count=LEAST(history_count+1,5) "
            + "WHERE user_id=? AND BINARY coverage_state=BINARY 'KNOWN' AND history_count=? AND BINARY current_hash=BINARY ?";
        try (var statement = connection.prepareStatement(sql)) {
            statement.setString(1, encodedPassword); statement.setLong(2, userId);
            statement.setInt(3, before.count); statement.setString(4, before.current);
            if (statement.executeUpdate() != 1 || statement.getWarnings() != null) throw new IllegalStateException();
            PasswordHistory after = lockPasswordHistory(connection, userId, encodedPassword);
            if (after.count != Math.min(before.count + 1, 5) || !before.current.equals(after.previous[0])) {
                throw new IllegalStateException();
            }
            for (int i = 1; i < after.previous.length; i++) {
                if (!java.util.Objects.equals(after.previous[i], before.previous[i - 1])) throw new IllegalStateException();
            }
            try (var check = connection.prepareStatement("SELECT COUNT(*) FROM platform_identity_user "
                    + "WHERE user_id=? AND BINARY password_hash=BINARY ?")) {
                check.setLong(1, userId); check.setString(2, encodedPassword);
                try (var rows = check.executeQuery()) {
                    if (!rows.next() || rows.getLong(1) != 1 || rows.wasNull() || rows.next()
                        || rows.getWarnings() != null || check.getWarnings() != null) throw new IllegalStateException();
                }
            }
        } catch (SQLException | RuntimeException failure) {
            throw new TenantLifecycleFenceException("密码历史更新不可核");
        }
    }

    private static String nextPasswordVersion(PublicIdentitySecurityStateRow state) {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        if (state.getPasswordChangedAtIso() != null
            && !now.isAfter(parseUtcInstant(state.getPasswordChangedAtIso(), "密码修改时间无效"))) {
            throw new TenantLifecycleFenceException("密码版本时间不可推进");
        }
        return now.toString();
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<AuthTenantResponse> currentTenants() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !(authentication.getPrincipal() instanceof JwtUserPrincipal principal)) {
            return List.of();
        }
        requireIdentityAuthenticationInfrastructure();
        if (isPlatformPrincipal(principal)) {
            PublicIdentitySecurityStateRow state = requireSecurityStateForRead(principal.userId());
            requireCurrentPlatformProfile(principal);
            return List.of(systemTenant(state));
        }
        requireHomePrincipal(principal);
        lifecycleWriteGuard.lockForEnabledTenant(principal.homeTenantCode());
        currentTenantMemberReader.requireCurrentHomeMember();
        PublicIdentitySecurityStateRow state = requireSecurityStateForRead(principal.userId());
        return tenantResponses(principal.userId(), state.getDefaultTenantCode());
    }

    static void requireValidLoginAccount(String account) {
        loginAccountBytes(account);
    }

    private static byte[] loginAccountBytes(String account) {
        if (account == null || account.length() > 256) throw loginFailure();
        try {
            ByteBuffer encoded = StandardCharsets.UTF_8.newEncoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .encode(CharBuffer.wrap(account));
            if (encoded.remaining() <= 256) {
                byte[] bytes = new byte[encoded.remaining()];
                encoded.get(bytes);
                return bytes;
            }
        } catch (CharacterCodingException invalidEncoding) {
            throw loginFailure();
        }
        throw loginFailure();
    }

    private IdentityLoginAuditIntent unknownPublicLoginAuditIntent(byte[] attemptedUsername) {
        return unknownLoginAuditIntent(attemptedUsername, "UNKNOWN_PUBLIC_ACCOUNT", null);
    }

    private IdentityLoginAuditIntent unknownLoginAuditIntent(byte[] attemptedUsername, String targetType,
        byte[] targetCode) {
        var attributes = RequestContextHolder.getRequestAttributes();
        if (!(attributes instanceof ServletRequestAttributes requestAttributes)
            || requestAttributes.getRequest() == null) {
            throw new TenantLifecycleFenceException("未知账号登录审计缺少可信请求");
        }
        HttpServletRequest request = requestAttributes.getRequest();
        String clientIp = request.getRemoteAddr();
        if (clientIp == null || clientIp.isBlank() || clientIp.length() > 128) {
            throw new TenantLifecycleFenceException("未知账号登录审计缺少可信连接地址");
        }
        return new IdentityLoginAuditIntent(attemptedUsername, targetType, targetCode, requestAttributes, request,
            SecurityContextHolder.getContext(), clientIp, Instant.now().truncatedTo(ChronoUnit.SECONDS).toString());
    }

    private IdentityLoginAuditIntent knownLoginAuditIntent(String actionType, String actorKind, Long operatorUserId,
        byte[] operatorUsername, String operatorRealName, Long subjectUserId, byte[] subjectUsername,
        String targetType, byte[] targetCode, String beforeState, String afterState) {
        var attributes = RequestContextHolder.getRequestAttributes();
        if (!(attributes instanceof ServletRequestAttributes requestAttributes)
            || requestAttributes.getRequest() == null) {
            throw new TenantLifecycleFenceException("已知账号登录审计缺少可信请求");
        }
        HttpServletRequest request = requestAttributes.getRequest();
        String clientIp = request.getRemoteAddr();
        if (clientIp == null || clientIp.isBlank() || clientIp.length() > 128) {
            throw new TenantLifecycleFenceException("已知账号登录审计缺少可信连接地址");
        }
        String summary = "AUTH_PASSWORD_CHANGE".equals(actionType) ? "本人修改密码"
            : "AUTH_LOGOUT".equals(actionType) ? "退出当前设备会话成功" : "AUTH_LOGIN_SUCCESS".equals(actionType)
            ? ("PUBLIC_IDENTITY".equals(targetType) ? "公共身份密码认证成功" : "登录成功") : "登录失败";
        return new IdentityLoginAuditIntent(actionType, actorKind, operatorUserId, operatorUsername,
            operatorRealName, subjectUserId, subjectUsername, targetType, targetCode, summary,
            beforeState, afterState, requestAttributes, request, SecurityContextHolder.getContext(), clientIp,
            Instant.now().truncatedTo(ChronoUnit.SECONDS).toString());
    }

    private static BusinessException loginFailure() {
        return new BusinessException(2001, "账号或密码错误", HttpStatus.UNAUTHORIZED);
    }

    private JwtUserPrincipal currentPrincipal() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !(authentication.getPrincipal() instanceof JwtUserPrincipal principal)) {
            throw new BusinessException(2007, "未登录", HttpStatus.UNAUTHORIZED);
        }
        return principal;
    }

    /** 本人凭据真实更新并回读后签出的单次企业审计事实，不包含凭据或版本值。 */
    public static final class PasswordChangeIntent implements AutoCloseable {
        private final PrimaryTransactionContexts.CurrentTransaction original;
        private final Connection connection;
        private final JwtUserPrincipal principal;
        private final String tenantName, username, realName, clientIp, beforeState, occurredAt;
        private final ServletRequestAttributes requestAttributes;
        private final HttpServletRequest request;
        private final SecurityContext securityContext;
        private final Authentication authentication;
        private final Thread owner = Thread.currentThread();
        private boolean active = true;

        private PasswordChangeIntent(PrimaryTransactionContexts.CurrentTransaction original, Connection connection,
            JwtUserPrincipal principal, TenantDirectoryRow tenant, TenantUserFactsRow user, int beforeForceChange) {
            if (original == null || connection == null || principal == null || tenant == null || user == null
                || principal.userId() <= 0 || !Long.valueOf(principal.userId()).equals(user.getUserId())
                || !(principal.wecomSession() == null ? principal.username() : principal.wecomSession().memberUsername())
                    .equals(user.getUsername()) || !principal.homeTenantCode().equals(tenant.getTenantCode())
                || tenant.getTenantName() == null || tenant.getTenantName().isBlank()
                || user.getRealName() == null || user.getRealName().isBlank()
                || (beforeForceChange != 0 && beforeForceChange != 1)
                || !(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes request)
                || request.getRequest() == null || request.getRequest().getRemoteAddr() == null
                || request.getRequest().getRemoteAddr().isBlank()) {
                throw new TenantLifecycleFenceException("本人改密审计事实不可核");
            }
            this.original = original; this.connection = connection; this.principal = principal;
            this.tenantName = tenant.getTenantName(); this.username = user.getUsername(); this.realName = user.getRealName();
            this.clientIp = request.getRequest().getRemoteAddr();
            this.requestAttributes = request;
            this.request = request.getRequest();
            this.securityContext = SecurityContextHolder.getContext();
            this.authentication = securityContext.getAuthentication();
            this.beforeState = "{\"forceChangePassword\":" + (beforeForceChange == 1) + "}";
            this.occurredAt = Instant.now().truncatedTo(ChronoUnit.SECONDS).toString();
            requireCurrent();
        }
        public void requireCurrent() {
            if (!active || Thread.currentThread() != owner || authentication == null
                || SecurityContextHolder.getContext() != securityContext || securityContext.getAuthentication() != authentication
                || authentication.getPrincipal() != principal || RequestContextHolder.getRequestAttributes() != requestAttributes
                || requestAttributes.getRequest() != request || !clientIp.equals(request.getRemoteAddr())) {
                throw new TenantLifecycleFenceException("本人改密审计绑定已失效");
            }
            original.assertBound(connection);
        }
        public Connection connection() { requireCurrent(); return connection; }
        public long userId() { requireCurrent(); return principal.userId(); }
        public String tenantCode() { requireCurrent(); return principal.homeTenantCode(); }
        public com.fms.audit.TenantAuditEventRow row(long eventId) {
            requireCurrent();
            return new com.fms.audit.TenantAuditEventRow(eventId, tenantCode(), tenantName, "USER", userId(),
                username, realName, clientIp, "02", "AUTH_PASSWORD_CHANGE", "本人身份", Long.toString(userId()),
                "本人修改密码", beforeState, "{\"forceChangePassword\":false}", 0, null, occurredAt);
        }
        public boolean matches(com.fms.audit.TenantAuditEventRow row) {
            requireCurrent();
            return row != null && row.equals(row(row.eventId()));
        }
        @Override public void close() { active = false; original.close(); }
    }

    /** 密码已验证后的单次企业登录证明；仅能沿原READ_COMMITTED事务读取本人事实。 */
    static final class VerifiedHomeLogin {
        private final DataSource source;
        private final ConnectionHolder holder;
        private final Connection connection;
        private final Thread owner = Thread.currentThread();
        private final Long tenantId;
        private final String tenantCode;
        private final Long userId;
        private final String username;
        private final byte[] usernameBytes;
        private volatile boolean active = true;
        private boolean consumed;
        private final TransactionSynchronization marker = new TransactionSynchronization() {
            @Override public void suspend() { active = false; }
            @Override public void afterCompletion(int status) { active = false; }
        };

        private VerifiedHomeLogin(DataSource source, Long tenantId, String tenantCode, Long userId,
            String username, byte[] usernameBytes) {
            if (source == null || tenantId == null || tenantId <= 0 || userId == null || userId <= 0
                || tenantCode == null || username == null || username.length() > 256 || username.isBlank() || usernameBytes == null
                || usernameBytes.length == 0 || usernameBytes.length > 256
                || !Arrays.equals(username.getBytes(StandardCharsets.UTF_8), usernameBytes)
                || "system".equalsIgnoreCase(tenantCode)) {
                throw new TenantLifecycleFenceException("已验证企业登录事实无效");
            }
            try {
                TenantCodeValidator.requireValid(tenantCode);
            } catch (IllegalArgumentException invalid) {
                throw new TenantLifecycleFenceException("已验证企业登录事实无效", invalid);
            }
            this.source = source;
            this.holder = CurrentTenantMemberReader.requireTransaction(source);
            this.connection = holder.getConnection();
            this.tenantId = tenantId;
            this.tenantCode = tenantCode;
            this.userId = userId;
            this.username = username;
            this.usernameBytes = usernameBytes.clone();
            TransactionSynchronizationManager.registerSynchronization(marker);
            requireContext(source);
        }

        static void requireForConsumption(VerifiedHomeLogin proof, DataSource source) {
            if (proof == null) throw new TenantLifecycleFenceException("企业登录事实证明缺失");
            proof.consume(source);
        }

        private synchronized void consume(DataSource expectedSource) {
            requireContext(expectedSource);
            if (consumed) {
                active = false;
                throw new TenantLifecycleFenceException("企业登录事实证明已使用");
            }
            consumed = true;
        }

        boolean isBoundTo(DataSource expectedSource, ConnectionHolder expectedHolder,
            Connection expectedConnection, Thread expectedOwner) {
            requireContext(expectedSource);
            return holder == expectedHolder && connection == expectedConnection && owner == expectedOwner && consumed;
        }

        Long getTenantId() { requireContext(source); return tenantId; }
        String getTenantCode() { requireContext(source); return tenantCode; }
        Long getUserId() { requireContext(source); return userId; }
        String getUsername() { requireContext(source); return username; }

        private void requireContext(DataSource expectedSource) {
            if (Thread.currentThread() != owner || source != expectedSource || !active
                || !TransactionSynchronizationManager.isSynchronizationActive()
                || TransactionSynchronizationManager.getSynchronizations().stream().noneMatch(item -> item == marker)) {
                active = false;
                throw new TenantLifecycleFenceException("企业登录事实证明已失效");
            }
            try {
                ConnectionHolder current = CurrentTenantMemberReader.requireTransaction(source);
                if (current != holder || current.getConnection() != connection) {
                    active = false;
                    throw new TenantLifecycleFenceException("企业登录事实证明不属于当前事务连接");
                }
            } catch (RuntimeException failure) {
                active = false;
                throw failure;
            }
        }

        void close() { active = false; }

        @Override public String toString() { return "VerifiedHomeLogin[身份事实已隐藏]"; }
    }

    /** 工厂已核会话主体的单次资料读取证明；沿原刷新入口复用，不承载认证结果或权限快照。 */
    static final class VerifiedRefresh {
        private final DataSource source;
        private final ConnectionHolder holder;
        private final Connection connection;
        private final Thread owner = Thread.currentThread();
        private final Long userId;
        private final String tenantCode;
        private final String username;
        private volatile boolean active = true;
        private boolean consumed;
        private final TransactionSynchronization marker = new TransactionSynchronization() {
            @Override public void suspend() { active = false; }
            @Override public void afterCompletion(int status) { active = false; }
        };

        private VerifiedRefresh(DataSource source, JwtUserPrincipal principal) {
            if (source == null || principal == null || principal.userId() <= 0 || principal.username() == null
                || principal.username().isBlank() || principal.username().length() > 256
                || principal.isCrossTenant() || SYSTEM_TENANT_CODE.equals(principal.homeTenantCode())
                || !principal.homeTenantCode().equals(principal.tenantCode())
                || !StandardCharsets.UTF_8.newEncoder().canEncode(principal.username())) {
                throw new TenantLifecycleFenceException("已验证企业刷新主体无效");
            }
            try {
                TenantCodeValidator.requireValid(principal.homeTenantCode());
            } catch (RuntimeException invalid) {
                throw new TenantLifecycleFenceException("已验证企业刷新主体编码无效", invalid);
            }
            this.source = source;
            this.holder = CurrentTenantMemberReader.requireTransaction(source);
            this.connection = holder.getConnection();
            this.userId = principal.userId();
            this.tenantCode = principal.homeTenantCode();
            this.username = principal.username();
            TransactionSynchronizationManager.registerSynchronization(marker);
            requireContext(source);
        }

        static void requireForConsumption(VerifiedRefresh proof, DataSource source) {
            if (proof == null) throw new TenantLifecycleFenceException("企业刷新身份证明缺失");
            proof.consume(source);
        }

        private synchronized void consume(DataSource expectedSource) {
            requireContext(expectedSource);
            if (consumed) {
                active = false;
                throw new TenantLifecycleFenceException("企业刷新身份证明已使用");
            }
            consumed = true;
        }

        boolean isBoundTo(DataSource expectedSource, ConnectionHolder expectedHolder,
            Connection expectedConnection, Thread expectedOwner) {
            requireContext(expectedSource);
            return holder == expectedHolder && connection == expectedConnection && owner == expectedOwner && consumed;
        }

        Long getUserId() { requireContext(source); return userId; }
        String getTenantCode() { requireContext(source); return tenantCode; }
        String getUsername() { requireContext(source); return username; }

        private void requireContext(DataSource expectedSource) {
            if (Thread.currentThread() != owner || source != expectedSource || !active
                || !TransactionSynchronizationManager.isSynchronizationActive()
                || TransactionSynchronizationManager.getSynchronizations().stream().noneMatch(item -> item == marker)) {
                active = false;
                throw new TenantLifecycleFenceException("企业刷新身份证明已失效");
            }
            try {
                ConnectionHolder current = CurrentTenantMemberReader.requireTransaction(source);
                if (current != holder || current.getConnection() != connection) {
                    active = false;
                    throw new TenantLifecycleFenceException("企业刷新身份证明不属于当前事务连接");
                }
            } catch (RuntimeException failure) {
                active = false;
                throw failure;
            }
        }

        void close() { active = false; }

        @Override public String toString() { return "VerifiedRefresh[身份事实已隐藏]"; }
    }

    /** 单次认证事件数据；未知账号原文只供公共审计专列使用。 */
    public static final class IdentityLoginAuditIntent {
        private final byte[] attemptedUsername;
        private final String actorKind;
        private final String actionType;
        private final Long operatorUserId;
        private final byte[] operatorUsername;
        private final String operatorRealName;
        private final Long subjectUserId;
        private final byte[] subjectUsername;
        private final String targetType;
        private final byte[] targetCode;
        private final String changeSummary;
        private final String beforeState;
        private final String afterState;
        private final ServletRequestAttributes requestAttributes;
        private final HttpServletRequest request;
        private final SecurityContext securityContext;
        private final String clientIp;
        private final String occurredAtIso;
        private final AuditSourceColumns sourceColumns;
        private final Thread owner = Thread.currentThread();
        private boolean consumed;

        private IdentityLoginAuditIntent(byte[] attemptedUsername, String targetType, byte[] targetCode,
            ServletRequestAttributes requestAttributes, HttpServletRequest request, SecurityContext securityContext,
            String clientIp, String occurredAtIso) {
            this(attemptedUsername, "AUTHENTICATION_ATTEMPT", "AUTH_LOGIN_FAILURE", null, null, null, null, null,
                targetType, targetCode, "未知账号登录失败", "{}", "{}", requestAttributes, request,
                securityContext, clientIp, occurredAtIso, null);
        }

        private IdentityLoginAuditIntent(String actionType, String actorKind, Long operatorUserId,
            byte[] operatorUsername, String operatorRealName, Long subjectUserId, byte[] subjectUsername,
            String targetType, byte[] targetCode, String changeSummary, String beforeState, String afterState,
            ServletRequestAttributes requestAttributes, HttpServletRequest request, SecurityContext securityContext,
            String clientIp, String occurredAtIso) {
            this(null, actorKind, actionType, operatorUserId, operatorUsername, operatorRealName, subjectUserId,
                subjectUsername, targetType, targetCode, changeSummary, beforeState, afterState,
                requestAttributes, request, securityContext, clientIp, occurredAtIso, null);
        }

        private IdentityLoginAuditIntent(byte[] attemptedUsername, String actorKind, String actionType,
            Long operatorUserId, byte[] operatorUsername, String operatorRealName, Long subjectUserId,
            byte[] subjectUsername, String targetType, byte[] targetCode, String changeSummary, String beforeState,
            String afterState, ServletRequestAttributes requestAttributes, HttpServletRequest request,
            SecurityContext securityContext, String clientIp, String occurredAtIso, RecoveryCompletedFact recovery) {
            boolean unknown = attemptedUsername != null;
            if (requestAttributes == null || request == null || securityContext == null
                || clientIp == null || clientIp.isBlank() || clientIp.length() > 128
                || occurredAtIso == null || occurredAtIso.length() != 20
                || (targetCode != null && (targetCode.length == 0 || targetCode.length > 256))) {
                throw new TenantLifecycleFenceException("登录审计可信请求事实无效");
            }
            if (unknown) {
                if (attemptedUsername.length > 256
                    || !"AUTHENTICATION_ATTEMPT".equals(actorKind) || !"AUTH_LOGIN_FAILURE".equals(actionType)
                    || operatorUserId != null || operatorUsername != null || operatorRealName != null
                    || subjectUserId != null || subjectUsername != null
                    || (("UNKNOWN_PLATFORM_ACCOUNT".equals(targetType) || "UNKNOWN_PUBLIC_ACCOUNT".equals(targetType))
                        && targetCode != null)
                    || (!"UNKNOWN_PLATFORM_ACCOUNT".equals(targetType) && !"UNKNOWN_PUBLIC_ACCOUNT".equals(targetType)
                        && !"UNKNOWN_TENANT_ACCOUNT".equals(targetType))
                    || !"{}".equals(beforeState) || !"{}".equals(afterState)) {
                    throw new TenantLifecycleFenceException("未知账号登录审计事实无效");
                }
            } else if (!validKnownLogin(actionType, actorKind, operatorUserId, operatorUsername, operatorRealName,
                subjectUserId, subjectUsername, targetType, targetCode, changeSummary, beforeState, afterState)) {
                throw new TenantLifecycleFenceException("已知账号登录审计事实无效");
            }
            this.attemptedUsername = attemptedUsername == null ? null : attemptedUsername.clone();
            this.actorKind = actorKind;
            this.actionType = actionType;
            this.operatorUserId = operatorUserId;
            this.operatorUsername = operatorUsername == null ? null : operatorUsername.clone();
            this.operatorRealName = operatorRealName;
            this.subjectUserId = subjectUserId;
            this.subjectUsername = subjectUsername == null ? null : subjectUsername.clone();
            this.targetType = targetType;
            this.targetCode = targetCode == null ? null : targetCode.clone();
            this.changeSummary = changeSummary;
            this.beforeState = beforeState;
            this.afterState = afterState;
            this.requestAttributes = requestAttributes;
            this.request = request;
            this.securityContext = securityContext;
            this.clientIp = clientIp;
            this.occurredAtIso = occurredAtIso;
            this.sourceColumns = recovery == null
                ? new AuditSourceColumns(null, null, null, null, null) : recovery.sourceColumns();
            requireRequestContext();
        }

        private static boolean validKnownLogin(String actionType, String actorKind, Long operatorUserId,
            byte[] operatorUsername, String operatorRealName, Long subjectUserId, byte[] subjectUsername,
            String targetType, byte[] targetCode, String changeSummary, String beforeState, String afterState) {
            if ("AUTH_PASSWORD_CHANGE".equals(actionType)) {
                if ("PUBLIC_IDENTITY".equals(actorKind) && "PUBLIC_IDENTITY".equals(targetType)) {
                    return subjectUserId != null && subjectUserId > 0 && subjectUserId.equals(operatorUserId)
                        && operatorRealName == null && (subjectUsername == null || validUsername(subjectUsername))
                        && Arrays.equals(operatorUsername, subjectUsername)
                        && Arrays.equals(targetCode, Long.toString(subjectUserId).getBytes(StandardCharsets.US_ASCII))
                        && "本人安全恢复设密成功".equals(changeSummary)
                        && validRecoverySnapshots(beforeState, afterState);
                }
                return "PLATFORM_USER".equals(actorKind) && "AUTH_USER".equals(targetType)
                    && subjectUserId != null && subjectUserId > 0 && subjectUserId.equals(operatorUserId)
                    && validUsername(subjectUsername) && Arrays.equals(operatorUsername, subjectUsername)
                    && Arrays.equals(subjectUsername, targetCode) && "本人修改密码".equals(changeSummary)
                    && ("{\"forceChangePassword\":true}".equals(beforeState)
                        || "{\"forceChangePassword\":false}".equals(beforeState))
                    && "{\"forceChangePassword\":false}".equals(afterState);
            }
            if ("AUTH_LOGOUT".equals(actionType)) {
                return (("TENANT_USER".equals(actorKind) && "TENANT_USER".equals(targetType) && operatorRealName==null)
                    || ("PLATFORM_USER".equals(actorKind) && "AUTH_USER".equals(targetType)
                        && Arrays.equals(subjectUsername,targetCode))
                    || ("PUBLIC_IDENTITY".equals(actorKind) && "PUBLIC_IDENTITY".equals(targetType)
                        && operatorRealName==null && subjectUserId!=null
                        && Arrays.equals(targetCode,Long.toString(subjectUserId).getBytes(StandardCharsets.US_ASCII))))
                    && subjectUserId!=null && subjectUserId>0 && subjectUserId.equals(operatorUserId)
                    && (subjectUsername==null || validUsername(subjectUsername)) && Arrays.equals(operatorUsername,subjectUsername) && targetCode!=null
                    && "退出当前设备会话成功".equals(changeSummary)
                    && "{\"session_revoked\":false}".equals(beforeState)
                    && "{\"session_revoked\":true}".equals(afterState);
            }
            if ("PUBLIC_IDENTITY".equals(targetType)) {
                if (subjectUserId == null || subjectUserId <= 0 || operatorRealName != null
                    || (subjectUsername != null && !validUsername(subjectUsername)) || targetCode == null
                    || !Arrays.equals(targetCode, Long.toString(subjectUserId).getBytes(StandardCharsets.US_ASCII))
                    || beforeState == null || afterState == null) return false;
                if ("AUTH_LOGIN_SUCCESS".equals(actionType)) {
                    return "PUBLIC_IDENTITY".equals(actorKind) && subjectUserId.equals(operatorUserId)
                        && Arrays.equals(operatorUsername, subjectUsername)
                        && "公共身份密码认证成功".equals(changeSummary);
                }
                return "AUTH_LOGIN_FAILURE".equals(actionType) && "AUTHENTICATION_ATTEMPT".equals(actorKind)
                    && operatorUserId == null && operatorUsername == null && "登录失败".equals(changeSummary);
            }
            if (!("AUTH_LOGIN_SUCCESS".equals(actionType) || "AUTH_LOGIN_FAILURE".equals(actionType))
                || !("TENANT_USER".equals(targetType) || "AUTH_USER".equals(targetType))
                || subjectUserId == null || subjectUserId <= 0 || !validUsername(subjectUsername)
                || targetCode == null || changeSummary == null || beforeState == null || afterState == null) {
                return false;
            }
            if ("AUTH_LOGIN_SUCCESS".equals(actionType)) {
                String expectedActor = "TENANT_USER".equals(targetType) ? "TENANT_USER" : "PLATFORM_USER";
                return expectedActor.equals(actorKind) && operatorUserId != null && operatorUserId > 0
                    && operatorUserId.equals(subjectUserId) && validUsername(operatorUsername)
                    && Arrays.equals(operatorUsername, subjectUsername)
                    && ("TENANT_USER".equals(targetType) ? operatorRealName == null
                        : Arrays.equals(operatorUsername, targetCode));
            }
            return "AUTHENTICATION_ATTEMPT".equals(actorKind) && operatorUserId == null
                && operatorUsername == null && operatorRealName == null
                && ("TENANT_USER".equals(targetType) || Arrays.equals(subjectUsername, targetCode));
        }

        private static boolean validUsername(byte[] value) {
            return value != null && value.length > 0 && value.length <= 256;
        }

        private static boolean validRecoverySnapshots(String before, String after) {
            String prefix = "{\"recovery_request_id\":\"";
            String pending = "\",\"recovery_request_state\":\"PENDING\"}";
            if (before == null || !before.startsWith(prefix) || !before.endsWith(pending)) return false;
            String id = before.substring(prefix.length(), before.length() - pending.length());
            if (!id.matches("[1-9][0-9]{0,18}")) return false;
            try {
                if (Long.parseLong(id) <= 0) return false;
            } catch (NumberFormatException invalid) { return false; }
            return (prefix + id + "\",\"recovery_request_state\":\"COMPLETED\"}").equals(after);
        }

        public synchronized IdentityLoginAuditAppendScope openAppendScope(DataSource source) {
            requireRequestContext();
            if (consumed) throw new TenantLifecycleFenceException("登录审计意图已使用");
            consumed = true;
            return new IdentityLoginAuditAppendScope(this, source);
        }

        boolean isUnknown() { return attemptedUsername != null; }
        byte[] attemptedUsername() { return attemptedUsername == null ? null : attemptedUsername.clone(); }
        String actorKind() { return actorKind; }
        String actionType() { return actionType; }
        Long operatorUserId() { return operatorUserId; }
        byte[] operatorUsername() { return operatorUsername == null ? null : operatorUsername.clone(); }
        String operatorRealName() { return operatorRealName; }
        Long subjectUserId() { return subjectUserId; }
        byte[] subjectUsername() { return subjectUsername == null ? null : subjectUsername.clone(); }
        String targetType() { return targetType; }
        byte[] targetCode() { return targetCode == null ? null : targetCode.clone(); }
        String changeSummary() { return changeSummary; }
        String beforeState() { return beforeState; }
        String afterState() { return afterState; }

        private void requireRequestContext() {
            if (Thread.currentThread() != owner || RequestContextHolder.getRequestAttributes() != requestAttributes
                || requestAttributes.getRequest() != request || SecurityContextHolder.getContext() != securityContext
                || !clientIp.equals(request.getRemoteAddr())) {
                throw new TenantLifecycleFenceException("登录审计请求上下文已变化");
            }
        }

        @Override public String toString() { return "IdentityLoginAuditIntent[尝试账号已隐藏]"; }
    }

    /** 固定公共登录审计Mapper的一次性签名写入范围。 */
    public static final class IdentityLoginAuditAppendScope implements AutoCloseable {
        private final IdentityLoginAuditIntent intent;
        private final DataSource source;
        private final ConnectionHolder holder;
        private final Connection connection;
        private final Thread owner = Thread.currentThread();
        private boolean active = true;
        private boolean allocationStarted;
        private boolean identityLockClaimed;
        private boolean identityLocked;
        private boolean resolved;
        private Long allocatedEventId;

        private IdentityLoginAuditAppendScope(IdentityLoginAuditIntent intent, DataSource source) {
            if (source == null) throw new TenantLifecycleFenceException("未知账号登录审计主库缺失");
            this.intent = intent;
            this.source = source;
            this.holder = CurrentTenantMemberReader.requireTransaction(source);
            this.connection = holder.getConnection();
            requireBound();
        }

        public static IdentityLoginAuditAppendScope requireForUnknownAllocation(IdentityLoginAuditAppendScope scope) {
            if (scope == null || !scope.intent.isUnknown()) {
                throw new TenantLifecycleFenceException("未知账号登录审计写入范围缺失");
            }
            scope.claimForAllocation();
            return scope;
        }

        public static IdentityLoginAuditAppendScope requireForKnownAllocation(IdentityLoginAuditAppendScope scope) {
            if (scope == null || scope.intent.isUnknown()) {
                throw new TenantLifecycleFenceException("已知账号登录审计写入范围缺失");
            }
            scope.claimForAllocation();
            return scope;
        }

        public static IdentityLoginAuditAppendScope requireForIdentityLock(IdentityLoginAuditAppendScope scope) {
            if (scope == null) throw new TenantLifecycleFenceException("登录审计写入范围缺失");
            scope.requireBound();
            if (scope.allocatedEventId == null || scope.identityLockClaimed || scope.resolved) {
                throw new TenantLifecycleFenceException("登录审计身份锁锚阶段无效");
            }
            scope.identityLockClaimed = true;
            return scope;
        }

        public void confirmIdentityLock(List<Integer> rows) {
            requireBound();
            if (!identityLockClaimed || identityLocked || resolved || !List.of(1).equals(rows)) {
                throw new TenantLifecycleFenceException("登录审计身份锁锚不可用");
            }
            identityLocked = true;
        }

        public boolean hasRecoverySource() {
            requireBound();
            return intent.sourceColumns.eventKey() != null;
        }

        public static IdentityLoginAuditAppendScope requireForRecoveryComparison(IdentityLoginAuditAppendScope scope) {
            if (scope == null || !scope.identityLocked || scope.resolved || !scope.hasRecoverySource()) {
                throw new TenantLifecycleFenceException("恢复审计来源不可核");
            }
            return scope;
        }

        public void completeRecoveryReuse(long eventId) {
            requireForRecoveryComparison(this);
            if (eventId <= 0) throw new TenantLifecycleFenceException("恢复审计原事件编号无效");
            resolved = true;
        }

        public long acceptAllocatedEventId(BigInteger eventId) {
            requireBound();
            if (!allocationStarted || allocatedEventId != null || resolved) {
                throw new TenantLifecycleFenceException("登录审计事件键无效");
            }
            allocatedEventId = requirePositiveLong(eventId);
            return allocatedEventId;
        }

        static long requirePositiveLong(BigInteger eventId) {
            if (eventId == null || eventId.signum() <= 0 || eventId.bitLength() > 63) {
                throw new TenantLifecycleFenceException("未知账号登录审计事件键无效");
            }
            return eventId.longValue();
        }

        public static IdentityLoginAuditAppendScope requireForUnknownInsert(
            IdentityLoginAuditAppendScope scope, Long eventId) {
            if (scope == null || eventId == null || !scope.intent.isUnknown()) {
                throw new TenantLifecycleFenceException("未知账号登录审计写入范围或事件键缺失");
            }
            scope.claimForInsert(eventId);
            return scope;
        }

        public static IdentityLoginAuditAppendScope requireForKnownInsert(
            IdentityLoginAuditAppendScope scope, Long eventId) {
            if (scope == null || eventId == null || scope.intent.isUnknown()) {
                throw new TenantLifecycleFenceException("已知账号登录审计写入范围或事件键缺失");
            }
            scope.claimForInsert(eventId);
            return scope;
        }

        public byte[] getAttemptedUsername() { requireClaimed(); return intent.attemptedUsername(); }
        public String getActorKind() { requireClaimed(); return intent.actorKind(); }
        public String getActionType() { requireClaimed(); return intent.actionType(); }
        public Long getOperatorUserId() { requireClaimed(); return intent.operatorUserId(); }
        public byte[] getOperatorUsername() { requireClaimed(); return intent.operatorUsername(); }
        public String getOperatorRealName() { requireClaimed(); return intent.operatorRealName(); }
        public Long getSubjectUserId() { requireClaimed(); return intent.subjectUserId(); }
        public byte[] getSubjectUsername() { requireClaimed(); return intent.subjectUsername(); }
        public String getTargetType() { requireClaimed(); return intent.targetType(); }
        public byte[] getTargetCode() { requireClaimed(); return intent.targetCode(); }
        public String getChangeSummary() { requireClaimed(); return intent.changeSummary(); }
        public String getBeforeState() { requireClaimed(); return intent.beforeState(); }
        public String getAfterState() { requireClaimed(); return intent.afterState(); }
        public String getClientIp() { requireClaimed(); return intent.clientIp; }
        public String getOccurredAtIso() { requireClaimed(); return intent.occurredAtIso; }
        public AuditSourceColumns getSourceColumns() { requireClaimed(); return intent.sourceColumns; }

        private synchronized void claimForAllocation() {
            requireBound();
            if (allocationStarted || allocatedEventId != null || resolved) {
                throw new TenantLifecycleFenceException("登录审计事件键已分配");
            }
            allocationStarted = true;
        }

        private synchronized void claimForInsert(long eventId) {
            requireBound();
            if (resolved || !identityLocked || allocatedEventId == null || eventId != allocatedEventId) {
                throw new TenantLifecycleFenceException("登录审计事件键与分配结果不一致");
            }
            resolved = true;
        }

        private void requireClaimed() {
            requireBound();
            if (!resolved) requireForRecoveryComparison(this);
        }

        private void requireBound() {
            if (!active || Thread.currentThread() != owner) {
                throw new TenantLifecycleFenceException("登录审计写入范围已失效");
            }
            intent.requireRequestContext();
            ConnectionHolder current = CurrentTenantMemberReader.requireTransaction(source);
            if (current != holder || current.getConnection() != connection) {
                throw new TenantLifecycleFenceException("登录审计不属于当前READ_COMMITTED连接");
            }
        }

        @Override public void close() { active = false; }

        @Override public String toString() { return "IdentityLoginAuditAppendScope[尝试账号已隐藏]"; }
    }

    private static final class InvalidPasswordException extends BusinessException {
        private InvalidPasswordException() {
            super(2001, "账号或密码错误", HttpStatus.UNAUTHORIZED);
        }
    }
}
