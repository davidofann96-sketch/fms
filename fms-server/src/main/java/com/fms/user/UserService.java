package com.fms.user;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.audit.AuditService;
import com.fms.audit.TenantAuditEventRow;
import com.fms.audit.TenantBusinessAuditPort.AuditEventIdentity;
import com.fms.audit.TenantBusinessAuditWriter;
import com.fms.audit.TenantBusinessAuditWriter.ManagementActionFacts;
import com.fms.audit.TenantBusinessAuditWriter.ManagedUserState;
import com.fms.audit.TenantBusinessAuditWriter.UserCreateFacts;
import com.fms.audit.TenantBusinessAuditWriter.UserChangedField;
import com.fms.audit.TenantBusinessAuditWriter.UserDeleteFacts;
import com.fms.audit.TenantBusinessAuditWriter.UserPasswordRecoveryRequestFacts;
import com.fms.audit.TenantBusinessAuditWriter.UserStatusChangeFacts;
import com.fms.audit.TenantBusinessAuditWriter.UserUpdateFacts;
import com.fms.audit.TenantBusinessAuditWriter.TenantAdminPasswordResetFacts;
import com.fms.auth.AuthUserRepository;
import com.fms.auth.CurrentTenantEffectivePermissionsReader.CurrentHomePermissions;
import com.fms.auth.IdentityTenantMembershipRow;
import com.fms.auth.OneTimePasswordGenerator;
import com.fms.common.exception.BusinessException;
import com.fms.role.DataScope;
import com.fms.role.RoleActionCatalog;
import com.fms.role.RoleService;
import com.fms.security.JwtUserPrincipal;
import com.fms.security.PermissionService;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantAdminPasswordResetResponse;
import com.fms.tenant.TenantLifecycleWriteGuard;
import com.fms.tenant.TenantService;
import com.fms.tenant.TenantTableRouteService;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class UserService {
    private static final ObjectMapper JSON = new ObjectMapper();

    private final PermissionService permissionService;
    private final PasswordEncoder passwordEncoder;
    private final TenantBusinessAuditWriter tenantBusinessAuditWriter;
    private final OneTimePasswordGenerator passwordGenerator;
    private TenantUserManagementMapper tenantUserManagementMapper;
    private final TenantTableRouteService tenantTableRouteService;
    private org.mybatis.spring.SqlSessionTemplate historySessions;
    private com.fms.auth.PrimaryTransactionContexts qualificationContexts;
    private com.fms.auth.IdentityQualificationState qualifications;
    private org.springframework.transaction.support.TransactionTemplate qualificationTransaction;
    private javax.sql.DataSource qualificationSource;
    private TenantLifecycleWriteGuard qualificationLifecycle;
    private jakarta.validation.Validator loginKeyValidator;

    private record EmailKeyInput(@jakarta.validation.constraints.NotBlank
        @jakarta.validation.constraints.Email String value) { }

    @Autowired
    void bindLoginKeyValidator(jakarta.validation.Validator validator) {
        this.loginKeyValidator = Objects.requireNonNull(validator);
    }

    public UserService(
        AuthUserRepository userRepository,
        RoleService roleService,
        TenantService tenantService,
        PermissionService permissionService,
        PasswordEncoder passwordEncoder,
        AuditService auditService,
        OneTimePasswordGenerator passwordGenerator
    ) {
        this(userRepository, roleService, tenantService, permissionService, passwordEncoder, auditService,
            passwordGenerator, null, null, null);
    }

    public UserService(
        AuthUserRepository userRepository,
        RoleService roleService,
        TenantService tenantService,
        PermissionService permissionService,
        PasswordEncoder passwordEncoder,
        AuditService auditService,
        OneTimePasswordGenerator passwordGenerator,
        TenantLifecycleWriteGuard lifecycleWriteGuard
    ) {
        this(userRepository, roleService, tenantService, permissionService, passwordEncoder, auditService,
            passwordGenerator, lifecycleWriteGuard, null, null);
    }
    public UserService(
        AuthUserRepository userRepository,
        RoleService roleService,
        TenantService tenantService,
        PermissionService permissionService,
        PasswordEncoder passwordEncoder,
        AuditService auditService,
        OneTimePasswordGenerator passwordGenerator,
        TenantLifecycleWriteGuard lifecycleWriteGuard,
        TenantUserManagementMapper tenantUserManagementMapper,
        TenantTableRouteService tenantTableRouteService
    ) {
        this(userRepository, roleService, tenantService, permissionService, passwordEncoder, auditService,
            passwordGenerator, lifecycleWriteGuard, tenantUserManagementMapper, tenantTableRouteService, null);
    }
    public UserService(
        AuthUserRepository userRepository,
        RoleService roleService,
        TenantService tenantService,
        PermissionService permissionService,
        PasswordEncoder passwordEncoder,
        AuditService auditService,
        OneTimePasswordGenerator passwordGenerator,
        TenantLifecycleWriteGuard lifecycleWriteGuard,
        TenantUserManagementMapper tenantUserManagementMapper,
        TenantTableRouteService tenantTableRouteService,
        TenantBusinessAuditWriter tenantBusinessAuditWriter
    ) {
        this(permissionService, passwordEncoder, passwordGenerator, tenantUserManagementMapper,
            tenantTableRouteService, tenantBusinessAuditWriter);
    }

    @Autowired
    public UserService(PermissionService permissionService, PasswordEncoder passwordEncoder,
        OneTimePasswordGenerator passwordGenerator, TenantUserManagementMapper tenantUserManagementMapper,
        TenantTableRouteService tenantTableRouteService, TenantBusinessAuditWriter tenantBusinessAuditWriter) {
        this.permissionService = permissionService;
        this.passwordEncoder = passwordEncoder;
        this.passwordGenerator = passwordGenerator;
        this.tenantUserManagementMapper = tenantUserManagementMapper;
        this.tenantTableRouteService = tenantTableRouteService;
        this.tenantBusinessAuditWriter = tenantBusinessAuditWriter;
    }

    @Autowired
    void configurePasswordHistory(org.mybatis.spring.SqlSessionTemplate sessions,
            com.fms.auth.PrimaryTransactionContexts contexts,
            org.springframework.transaction.PlatformTransactionManager manager,
            javax.sql.DataSource source, TenantLifecycleWriteGuard lifecycle) {
        this.historySessions = Objects.requireNonNull(sessions);
        this.tenantUserManagementMapper = sessions.getMapper(TenantUserManagementMapper.class);
        this.qualificationContexts = Objects.requireNonNull(contexts);
        this.qualifications = new com.fms.auth.IdentityQualificationState(contexts);
        this.qualificationSource = Objects.requireNonNull(source);
        this.qualificationLifecycle = Objects.requireNonNull(lifecycle);
        this.qualificationTransaction = new org.springframework.transaction.support.TransactionTemplate(Objects.requireNonNull(manager));
        this.qualificationTransaction.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    private <T> T withQualification(String tenantCode, boolean includePublic,
            java.util.function.Function<com.fms.auth.IdentityQualificationState.Window, T> action) {
        if (qualificationContexts == null || qualifications == null || qualificationTransaction == null
            || qualificationSource == null || qualificationLifecycle == null || historySessions == null) {
            throw new TenantLifecycleFenceException("用户资格原事务未配置");
        }
        try { return qualificationContexts.execute(qualificationTransaction, status -> {
            var lifecycle = qualificationLifecycle.lockForExclusiveEnabledTenant(tenantCode, qualificationSource, historySessions);
            var connection = historySessions.getConnection();
            try (var original = qualificationContexts.requireCurrent()) {
                var requests = new ArrayList<com.fms.auth.IdentityQualificationState.LockRequest>();
                if (includePublic) requests.add(new com.fms.auth.IdentityQualificationState.LockRequest(
                    com.fms.auth.IdentityQualificationState.Domain.publicIdentity(), com.fms.auth.IdentityQualificationState.Mode.WRITE));
                requests.add(new com.fms.auth.IdentityQualificationState.LockRequest(
                    com.fms.auth.IdentityQualificationState.Domain.tenant(lifecycle.tenantId()), com.fms.auth.IdentityQualificationState.Mode.WRITE));
                try (var window = qualifications.lock(connection, original, requests)) { return action.apply(window); }
            }
        }); } catch (TenantLifecycleFenceException failure) { throw failure; }
        catch (IllegalStateException failure) { throw new TenantLifecycleFenceException("用户资格原事务不可核"); }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, readOnly = true)
    public List<UserResponse> list() {
        if (tenantUserManagementMapper == null || tenantTableRouteService == null) {
            throw new IllegalStateException("企业用户固定读取路径未配置");
        }
        JwtUserPrincipal principal = permissionService.currentPrincipal();
        TenantTableRouteService.UserManageScope scope = tenantTableRouteService.currentUserManage(
            principal.tenantCode(), TenantTableRouteService.UserManageAction.VIEW);
        try {
            List<TenantUserManagementRow> rows = tenantUserManagementMapper.selectVisibleUsers(scope);
            if (rows == null) throw new TenantLifecycleFenceException("企业用户列表查询失败");
            Set<Long> seen = new HashSet<>();
            String tenantCode = scope.getTenantCode();
            return rows.stream().map(row -> {
                if (row == null || !seen.add(row.userId())) {
                    throw new TenantLifecycleFenceException("企业用户列表事实缺失或重复");
                }
                return new UserResponse(row.userId(), row.username(), row.realName(), maskMemberPhone(row.phone()), null,
                    tenantCode, row.roleCodes(), row.dataScopeSnapshot(), row.enabled() == 1);
            }).toList();
        } finally {
            scope.close();
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, readOnly = true)
    public UserMemberView.Page memberPage(int page, int pageSize, String keyword, String roleCode, Boolean enabled) {
        if (page < 1 || pageSize < 1 || pageSize > 100) {
            throw new IllegalArgumentException("页码须为正整数，每页条数须在1至100之间");
        }
        String nameFilter = normalizeMemberFilter(keyword, 100);
        String roleFilter = normalizeMemberFilter(roleCode, 256);
        try (var scope = openMemberReadScope(TenantTableRouteService.UserManageAction.VIEW)) {
            long total = tenantUserManagementMapper.countMemberPage(scope, nameFilter, roleFilter, enabled);
            if (total < 0) throw new TenantLifecycleFenceException("成员筛选计数不可核");
            long offset = (long) (page - 1) * pageSize;
            List<UserMemberView> records = offset >= total ? List.of()
                : tenantUserManagementMapper.selectMemberPage(scope, nameFilter, roleFilter, enabled, offset, pageSize)
                    .stream().map(UserMemberView::from).toList();
            Long occupancy = scope.getDataScope() == DataScope.ALL ? tenantUserManagementMapper.countMemberOccupancy(scope) : null;
            if (records.size() != Math.max(0, Math.min(pageSize, total - offset))
                    || records.stream().map(UserMemberView::userId).distinct().count() != records.size()
                    || (occupancy != null && occupancy < total)) {
                throw new TenantLifecycleFenceException("成员查询结果与当前计数不一致");
            }
            return new UserMemberView.Page(records, total, page, pageSize, occupancy);
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, readOnly = true)
    public UserMemberView memberDetail(long userId) {
        try (var scope = openMemberReadScope(TenantTableRouteService.UserManageAction.VIEW)) {
            TenantMemberViewRow found = tenantUserManagementMapper.selectMemberDetail(scope, userId);
            if (found == null) throw new BusinessException(3204, "用户不存在", HttpStatus.NOT_FOUND);
            if (found.userId() != userId) throw new TenantLifecycleFenceException("成员详情与当前目标不一致");
            return UserMemberView.from(found);
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public UserResponse memberEditContext(long userId) {
        try (var scope = openMemberReadScope(TenantTableRouteService.UserManageAction.EDIT)) {
            TenantUserManagementRow row = fixedUserById(scope, userId);
            readEditAuditPasswordChangeFlag(scope, requireTenantId(scope), userId);
            return memberEditResponse(row, scope.getTenantCode(), assignableRoles(scope, false));
        }
    }

    private TenantTableRouteService.UserManageScope openMemberReadScope(TenantTableRouteService.UserManageAction action) {
        if (tenantUserManagementMapper == null || tenantTableRouteService == null) {
            throw new TenantLifecycleFenceException("企业成员读取组件未配置");
        }
        JwtUserPrincipal principal = permissionService.currentPrincipal();
        return tenantTableRouteService.currentUserManage(principal.tenantCode(), action);
    }

    private static String normalizeMemberFilter(String value, int maxLength) {
        if (value != null && value.length() > maxLength) throw new IllegalArgumentException("成员筛选条件超出长度限制");
        return value == null || value.isBlank() ? null : value.strip();
    }

    private static String maskMemberPhone(String phone) {
        if (phone == null || phone.isBlank()) return phone;
        if (!phone.matches("[0-9]{11}")) return "****";
        return phone.substring(0, 3) + "****" + phone.substring(7);
    }

    public UserCreateResponse create(UserCreateRequest request) {
        JwtUserPrincipal principal = permissionService.currentPrincipal();
        return withQualification(principal.tenantCode(), true, window -> createWithQualification(request, window));
    }

    public record CreationRole(String roleCode, String roleName) { }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<CreationRole> creationRoles() {
        try (var scope = openMemberReadScope(TenantTableRouteService.UserManageAction.CREATE)) {
            return assignableRoles(scope, true);
        }
    }

    private List<CreationRole> assignableRoles(TenantTableRouteService.UserManageScope scope, boolean assignmentRequired) {
        if (!hasRoleAssignmentAuthority(scope)) {
            if (assignmentRequired) throw roleAssignmentDenied();
            return List.of();
        }
        List<TenantUserManagementMapper.RoleScopeFact> facts = tenantUserManagementMapper.listAssignableRoleFacts(scope);
        if (facts == null) throw new TenantLifecycleFenceException("企业角色范围事实无效");
        List<CreationRole> allowed = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (var fact : facts) {
            String code = checkedRoleCode(fact);
            if (!seen.add(code) || fact.enabled() != 1 || fact.revision() == null
                    || fact.roleName() == null || fact.roleName().isBlank()) {
                throw new TenantLifecycleFenceException("企业角色候选事实无效");
            }
            if (!"system_admin".equals(code) && isAssignableRole(checkedRoleScope(fact), fact.permissionsJson())) {
                allowed.add(new CreationRole(code, fact.roleName()));
            }
        }
        scope.checkCurrentAction();
        return List.copyOf(allowed);
    }

    private UserCreateResponse createWithQualification(UserCreateRequest request,
            com.fms.auth.IdentityQualificationState.Window window) {
        requireFixedWriteInfrastructure();
        JwtUserPrincipal principal = permissionService.currentPrincipal();
        TenantTableRouteService.UserManageScope scope = tenantTableRouteService.currentUserManage(
            principal.tenantCode(), TenantTableRouteService.UserManageAction.CREATE);
        try {
            if (request == null) throw new IllegalArgumentException("用户创建请求不能为空");
            validateUsername(request.username());
            byte[] loginPhone;
            byte[] loginEmail;
            try {
                loginPhone = request.loginPhone() == null ? null
                    : com.fms.auth.LoginIdentityKeys.phone(request.loginPhone());
                if (request.loginEmail() != null) {
                    if (loginKeyValidator == null) throw new TenantLifecycleFenceException("邮箱认证格式校验未配置");
                    if (!loginKeyValidator.validate(new EmailKeyInput(request.loginEmail())).isEmpty()) {
                        throw new IllegalArgumentException("认证标识格式无效");
                    }
                }
                loginEmail = request.loginEmail() == null ? null
                    : com.fms.auth.LoginIdentityKeys.email(request.loginEmail());
            } catch (IllegalArgumentException invalid) {
                throw new IllegalArgumentException("认证标识格式无效");
            }
            List<String> roleCodes = request.roleCodes() == null
                ? null : new ArrayList<>(request.roleCodes());
            long tenantId = requireTenantId(scope);
            long createdBy = requireActorId(scope);
            BigInteger maxUserCount = parseMaxUserCount(tenantUserManagementMapper.selectCreateConfiguration(scope));
            long occupied = tenantUserManagementMapper.countCreateOccupancy(scope);
            if (maxUserCount.signum() > 0 && BigInteger.valueOf(occupied).compareTo(maxUserCount) >= 0) {
                throw new BusinessException(3201, "用户数已达上限", HttpStatus.CONFLICT);
            }
            byte[] usernameBytes = request.username().getBytes(StandardCharsets.UTF_8);
            String phone = request.phone() == null ? "" : request.phone();
            String email = request.email() == null ? "" : request.email();
            TenantUserManagementMapper.UserCreateExistingFacts existing =
                tenantUserManagementMapper.selectCreateExistingFacts(scope, usernameBytes, phone,
                    request.phone() != null && !request.phone().isBlank());
            if (existing == null) throw new TenantLifecycleFenceException("用户创建前置事实无效");
            if (existing.usernameExists() == 1) {
                throw new BusinessException(3202, "用户名已存在", HttpStatus.CONFLICT);
            }
            if (tenantUserManagementMapper.selectGlobalUsernameExists(scope, usernameBytes) == 1) {
                throw new BusinessException(3202, "用户名已存在", HttpStatus.CONFLICT);
            }
            if (existing.phoneExists() == 1) {
                throw new BusinessException(3203, "手机号已存在", HttpStatus.CONFLICT);
            }
            int memberAliasCount = tenantUserManagementMapper.selectActiveMemberAliasCount(
                scope, tenantId, usernameBytes);
            if (memberAliasCount < 0 || memberAliasCount > 1) {
                throw new TenantLifecycleFenceException("公共成员登录别名事实无效");
            }
            if (memberAliasCount == 1) {
                throw new BusinessException(3202, "用户名已存在", HttpStatus.CONFLICT);
            }

            RoleAggregate aggregate = aggregateRoles(scope, roleCodes);
            scope.checkCurrentAction();
            var audited = requireManagementAuditBeforeCommit(scope, historySessions.getConnection());
            try (var coverage = com.fms.auth.GlobalLoginIdentityCoverage.beginUserCreate(
                    scope, historySessions, usernameBytes, loginPhone, loginEmail)) {
                String initialPassword = passwordGenerator.generate();
                TenantUserManagementMapper.CredentialCreateRow credential =
                    new TenantUserManagementMapper.CredentialCreateRow(
                        encodeCredential(initialPassword), usernameBytes, loginPhone, loginEmail);
                int insertedIdentity;
                try {
                    insertedIdentity = insertCredentialWithHistory(scope, credential);
                } catch (org.springframework.dao.DuplicateKeyException conflict) {
                    throw new BusinessException(3202, "认证身份标识已存在", HttpStatus.CONFLICT);
                }
                if (insertedIdentity != 1
                    || credential.getUserId() == null || credential.getUserId() <= 0) {
                    throw new TenantLifecycleFenceException("公共认证身份创建未命中唯一目标");
                }
                long userId = credential.getUserId();
                if (tenantUserManagementMapper.insertMemberIdentity(scope, tenantId, userId, usernameBytes) != 1) {
                    throw new TenantLifecycleFenceException("公共企业成员创建未命中唯一目标");
                }
                if (tenantUserManagementMapper.insertTenantUser(scope, userId, usernameBytes,
                    request.realName(), phone, email, encodeRoleCodes(roleCodes), aggregate.dataScope().name(), createdBy) != 1) {
                    throw new TenantLifecycleFenceException("企业用户资料创建未命中唯一目标");
                }
                coverage.complete(userId);
                window.recordCreatedIdentity(coverage);
                ManagedUserState after = new ManagedUserState(userId, request.username(), request.realName(), roleCodes,
                    true, false, true, !phone.isBlank(), !email.isBlank());
                recordUserWriteAudit(scope, tenantId, createdBy, new UserCreateFacts(after),
                    new AuditEventIdentity("user.created.v1", Long.toString(userId), null));
                audited.set(true);
                UserResponse response = new UserResponse(userId, request.username(), request.realName(), phone, email,
                    scope.getTenantCode(), roleCodes, aggregate.dataScope().name(), true);
                return UserCreateResponse.of(response, initialPassword);
            }
        } finally {
            scope.close();
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public UserResponse update(long userId, UserUpdateRequest request) {
        requireFixedWriteInfrastructure();
        JwtUserPrincipal principal = permissionService.currentPrincipal();
        if (qualificationLifecycle == null || qualificationSource == null || historySessions == null) {
            throw new TenantLifecycleFenceException("成员绑定生命周期能力未配置");
        }
        qualificationLifecycle.lockForExclusiveEnabledTenant(principal.tenantCode(), qualificationSource, historySessions);
        TenantTableRouteService.UserManageScope scope = tenantTableRouteService.currentUserManage(
            principal.tenantCode(), TenantTableRouteService.UserManageAction.EDIT);
        try {
            long tenantId = requireTenantId(scope);
            TenantUserManagementRow current = requireFixedUser(tenantUserManagementMapper.selectVisibleUserForUpdate(scope, userId), userId);
            long revision = memberRevision(current);
            long expectedRevision = parseExpectedMemberRevision(request.expectedMemberRevision());
            if (expectedRevision != revision) {
                throw new BusinessException(3210, "成员资料已变更，请重新读取后再编辑", HttpStatus.CONFLICT);
            }
            boolean forceChangePassword = readEditAuditPasswordChangeFlag(scope, tenantId, userId);

            String phone = request.phone();
            String email = request.email();
            validateChangedMemberProfile(current, request.realName(), phone, email);
            List<UserChangedField> changedFields = changedUserFields(current, request, phone, email);
            if (changedFields.isEmpty()) {
                return memberEditResponse(current, scope.getTenantCode(), null);
            }
            if (revision == Long.MAX_VALUE) throw new TenantLifecycleFenceException("成员资料修订溢出");
            ManagedUserState before = managedUserState(current, forceChangePassword);
            String dataScopeSnapshot = Objects.equals(current.roleCodes(), request.roleCodes())
                ? current.dataScopeSnapshot() : validateRoleCodes(scope, request.roleCodes(), current.roleCodes()).dataScope().name();
            var audited = requireManagementAuditBeforeCommit(scope, historySessions.getConnection());
            try {
                if (tenantUserManagementMapper.updateUser(scope, userId, request.realName(), phone, email,
                    encodeRoleCodes(request.roleCodes()), dataScopeSnapshot) != 1) {
                    throw new TenantLifecycleFenceException("用户资料更新未命中唯一目标");
                }
            } catch (org.springframework.dao.DuplicateKeyException conflict) {
                throw new BusinessException(3211, "本企业已有相同的联系电话或邮箱", HttpStatus.CONFLICT);
            }
            var written = fixedUserById(scope, userId);
            if (!Objects.equals(written.username(), current.username())
                || !Objects.equals(written.realName(), request.realName()) || !Objects.equals(written.phone(), phone)
                || !Objects.equals(written.email(), email) || !Objects.equals(written.roleCodes(), request.roleCodes())
                || !Objects.equals(written.dataScopeSnapshot(), dataScopeSnapshot)
                || !Objects.equals(written.enabled(), current.enabled())
                || memberRevision(written) != revision + 1
                || readEditAuditPasswordChangeFlag(scope, tenantId, userId) != forceChangePassword) {
                throw new TenantLifecycleFenceException("用户资料写后读回与操作不一致");
            }
            recordManagementAudit(scope, new UserUpdateFacts(before, managedUserState(written, forceChangePassword), changedFields));
            audited.set(true);
            return memberEditResponse(written, scope.getTenantCode(), null);
        } finally {
            scope.close();
        }
    }

    public UserResponse updateStatus(long userId, boolean enabled) {
        return updateStatus(userId, enabled, null);
    }

    public UserResponse updateStatus(long userId, boolean enabled, String expectedMemberRevision) {
        JwtUserPrincipal principal = permissionService.currentPrincipal();
        Long revision = expectedMemberRevision == null ? null : parseExpectedMemberRevision(expectedMemberRevision);
        return withQualification(principal.tenantCode(), false,
            window -> updateStatusWithQualification(userId, enabled, revision, window));
    }

    public BatchMemberStatus updateBatchStatus(UserBatchStatusRequest request) {
        if (request == null || request.enabled() == null || request.members() == null
            || request.members().isEmpty() || request.members().size() > UserBatchStatusRequest.MAX_MEMBERS) {
            throw new IllegalArgumentException("批量启停请求无效");
        }
        var revisions = new java.util.TreeMap<Long, Long>();
        for (var target : request.members()) {
            if (target == null || target.userId() == null || !target.userId().matches("[1-9][0-9]{0,18}")) {
                throw new IllegalArgumentException("成员编号无效");
            }
            long userId = Long.parseLong(target.userId());
            if (revisions.putIfAbsent(userId, parseExpectedMemberRevision(target.expectedMemberRevision())) != null) {
                throw new IllegalArgumentException("批量启停包含重复的成员编号 " + userId);
            }
        }
        JwtUserPrincipal principal = permissionService.currentPrincipal();
        return withQualification(principal.tenantCode(), false, window -> {
            List<MemberStatus> members = new ArrayList<>(revisions.size());
            int changedCount = 0;
            for (var target : revisions.entrySet()) {
                long userId = target.getKey();
                try {
                    UserResponse result = updateStatusWithQualification(userId, request.enabled(), target.getValue(), window);
                    if (!Long.toString(target.getValue()).equals(result.memberRevision())) changedCount++;
                    members.add(new MemberStatus(Long.toString(userId), result.enabled(), result.memberRevision()));
                } catch (BusinessException rejected) {
                    throw new BusinessException(rejected.code(), "成员 " + userId + "：" + rejected.getMessage(), rejected.status());
                }
            }
            return new BatchMemberStatus(List.copyOf(members), changedCount);
        });
    }

    public record MemberStatus(String userId, boolean enabled, String memberRevision) { }

    public record BatchMemberStatus(List<MemberStatus> members, int changedCount) { }

    private UserResponse updateStatusWithQualification(long userId, boolean enabled, Long expectedRevision,
            com.fms.auth.IdentityQualificationState.Window window) {
        requireFixedWriteInfrastructure();
        JwtUserPrincipal principal = permissionService.currentPrincipal();
        TenantTableRouteService.UserManageScope scope = tenantTableRouteService.currentUserManage(
            principal.tenantCode(), TenantTableRouteService.UserManageAction.STATUS);
        try {
            long tenantId = requireTenantId(scope);
            requireMemberTarget(scope, userId);
            var member = tenantUserManagementMapper.selectMemberIdentityState(scope, tenantId, userId);
            var current = requireFixedUser(tenantUserManagementMapper.selectVisibleUserForUpdate(scope, userId), userId);
            requireMemberProjection(member, tenantId, current.enabled(), current.deleted());
            long revision = memberRevision(current);
            if (expectedRevision != null && revision != expectedRevision) {
                throw new BusinessException(3210, "成员状态已变化，请刷新列表后再操作", HttpStatus.CONFLICT);
            }
            boolean beforeEnabled = current.enabled() == 1;
            if (beforeEnabled == enabled) {
                return memberEditResponse(current, scope.getTenantCode(), null);
            }
            if (revision == Long.MAX_VALUE) throw new TenantLifecycleFenceException("成员修订溢出");
            int nextEnabled = enabled ? 1 : 0;
            var audited = requireManagementAuditBeforeCommit(scope, historySessions.getConnection());
            if (tenantUserManagementMapper.updateUserEnabled(scope, userId, current.enabled(), nextEnabled) != 1) {
                throw new TenantLifecycleFenceException("用户状态更新未命中唯一目标");
            }
            if (tenantUserManagementMapper.updateMemberEnabled(scope, tenantId, userId, current.enabled(), nextEnabled) != 1) {
                throw new TenantLifecycleFenceException("成员状态更新未命中唯一目标");
            }
            var written = fixedUserById(scope, userId);
            if (written.enabled() != nextEnabled || !current.username().equals(written.username())
                || memberRevision(written) != revision + 1) {
                throw new TenantLifecycleFenceException("用户写后状态与操作不一致");
            }
            requireMemberProjection(scope, tenantId, userId, written.enabled(), written.deleted());
            String memberChangeKey = window.recordMemberChange(tenantId, userId);
            recordUserWriteAudit(scope, tenantId, requireActorId(scope),
                new UserStatusChangeFacts(userId, written.username(), beforeEnabled, written.enabled() == 1),
                new AuditEventIdentity("user.membership-change.v1", memberChangeKey, null));
            audited.set(true);
            return memberEditResponse(written, scope.getTenantCode(), null);
        } finally {
            scope.close();
        }
    }

    private static void requireMemberTarget(TenantTableRouteService.UserManageScope scope, long userId) {
        if (scope.getDataScope() == DataScope.SELF && !Long.valueOf(userId).equals(scope.getUserId())) {
            throw new BusinessException(3001, "当前无权操作该成员", HttpStatus.FORBIDDEN);
        }
    }

    public void delete(long userId) {
        delete(userId, null);
    }

    public void delete(long userId, String expectedMemberRevision) {
        JwtUserPrincipal principal = permissionService.currentPrincipal();
        Long revision = expectedMemberRevision == null ? null : parseExpectedMemberRevision(expectedMemberRevision);
        withQualification(principal.tenantCode(), false, window -> {
            deleteWithQualification(userId, revision, window);
            return Boolean.TRUE;
        });
    }

    private void deleteWithQualification(long userId, Long expectedRevision,
            com.fms.auth.IdentityQualificationState.Window window) {
        requireFixedWriteInfrastructure();
        JwtUserPrincipal principal = permissionService.currentPrincipal();
        TenantTableRouteService.UserManageScope scope = tenantTableRouteService.currentUserManage(
            principal.tenantCode(), TenantTableRouteService.UserManageAction.DELETE);
        try {
            long tenantId = requireTenantId(scope);
            requireMemberTarget(scope, userId);
            var member = tenantUserManagementMapper.selectMemberIdentityState(scope, tenantId, userId);
            var current = requireFixedUser(tenantUserManagementMapper.selectVisibleUserForUpdate(scope, userId), userId);
            requireMemberProjection(member, tenantId, current.enabled(), current.deleted());
            long revision = memberRevision(current);
            if (expectedRevision != null && revision != expectedRevision) {
                throw new BusinessException(3210, "成员资料已变化，请刷新后重新确认移除", HttpStatus.CONFLICT);
            }
            if (revision == Long.MAX_VALUE) throw new TenantLifecycleFenceException("成员修订溢出");
            var audited = requireManagementAuditBeforeCommit(scope, historySessions.getConnection());
            if (tenantUserManagementMapper.softDeleteUser(scope, userId) != 1) {
                throw new TenantLifecycleFenceException("用户软删未命中唯一目标");
            }
            if (tenantUserManagementMapper.softDeleteMember(scope, tenantId, userId) != 1) {
                throw new TenantLifecycleFenceException("成员软删未命中唯一目标");
            }
            if (!Long.valueOf(revision + 1).equals(tenantUserManagementMapper.selectDeletedUserRevision(scope, userId, current.enabled()))) {
                throw new TenantLifecycleFenceException("用户软删结果无法核实");
            }
            requireMemberProjection(scope, tenantId, userId, current.enabled(), 1);
            String memberChangeKey = window.recordMemberChange(tenantId, userId);
            recordUserWriteAudit(scope, tenantId, requireActorId(scope), new UserDeleteFacts(userId, current.username()),
                new AuditEventIdentity("user.membership-change.v1", memberChangeKey, null));
            audited.set(true);
        } finally {
            scope.close();
        }
    }

    public PasswordRecoveryRequestResponse initiatePasswordRecovery(long userId, String requestKey) {
        if (userId <= 0 || requestKey == null || !requestKey.matches("[A-Za-z0-9_-]{1,64}")) {
            throw new BusinessException(1101, "恢复请求参数不合法", HttpStatus.BAD_REQUEST);
        }
        requireFixedWriteInfrastructure();
        JwtUserPrincipal principal = permissionService.currentPrincipal();
        var completion = new java.util.concurrent.atomic.AtomicInteger(-1);
        var returned = new java.util.concurrent.atomic.AtomicBoolean();
        try {
            var result = qualificationContexts.execute(qualificationTransaction, status -> {
                org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                    new org.springframework.transaction.support.TransactionSynchronization() {
                        @Override public void afterCompletion(int state) { completion.set(state); }
                    });
                qualificationLifecycle.lockForEnabledPasswordLogin(principal.tenantCode(), qualificationSource, historySessions);
                try (var scope = tenantTableRouteService.currentUserManage(principal.tenantCode(),
                        TenantTableRouteService.UserManageAction.RESET_PASSWORD)) {
                    scope.requireSourceSession(historySessions);
                    long tenantId = requireTenantId(scope), actorId = requireActorId(scope);
                    var connection = historySessions.getConnection();
                    byte[] key = requestKey.getBytes(StandardCharsets.US_ASCII);
                    var existing = lockRecoveryRequest(connection, tenantId, actorId, key, null);
                    if (existing != null && existing.userId() != userId) {
                        throw new BusinessException(1105, "恢复请求状态已变化", HttpStatus.CONFLICT);
                    }
                    var members = tenantUserManagementMapper.selectRecoveryMemberInCurrentTenant(scope, userId);
                    var credentials = tenantUserManagementMapper.selectResetCredentialState(scope, userId);
                    var users = tenantUserManagementMapper.selectResetTenantUserForUpdate(scope, userId);
                    if (members == null || members.size() != 1 || users == null || users.size() != 1
                        || members.getFirst() == null || users.getFirst() == null) {
                        throw new BusinessException(1103, "本次恢复验证未通过", HttpStatus.FORBIDDEN);
                    }
                    var member = members.getFirst(); var user = users.getFirst();
                    if (!Long.valueOf(tenantId).equals(member.tenantId()) || !Long.valueOf(userId).equals(member.userId())
                        || member.deleted() != 0 || !Long.valueOf(userId).equals(user.userId())
                        || !Objects.equals(member.enabled(), user.enabled())
                        || !Arrays.equals(member.usernameBytes(), user.usernameBytes())) {
                        throw new BusinessException(1103, "本次恢复验证未通过", HttpStatus.FORBIDDEN);
                    }
                    String username;
                    try {
                        username = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                            .onUnmappableCharacter(CodingErrorAction.REPORT)
                            .decode(ByteBuffer.wrap(user.usernameBytes())).toString();
                    } catch (CharacterCodingException invalid) { throw new TenantLifecycleFenceException("恢复目标身份不可核"); }
                    if (username.isBlank()) throw new TenantLifecycleFenceException("恢复目标身份不可核");
                    if (existing != null) {
                        returned.set(true);
                        return existing.response();
                    }
                    if (credentials == null || credentials.size() != 1 || credentials.getFirst() == null
                        || !Long.valueOf(userId).equals(credentials.getFirst().userId())
                        || credentials.getFirst().passwordChangedAtIso() == null) {
                        throw new TenantLifecycleFenceException("恢复目标安全版本不可核");
                    }
                    String version = credentials.getFirst().passwordChangedAtIso();
                    try { Instant.parse(version); } catch (RuntimeException invalid) { throw new TenantLifecycleFenceException("恢复目标安全版本不可核"); }
                    var audited = requireManagementAuditBeforeCommit(scope, connection);
                    String requestedAt = new java.time.format.DateTimeFormatterBuilder().appendInstant(6).toFormatter()
                        .format(Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS));
                    long id;
                    try (var statement = connection.prepareStatement("INSERT INTO identity_password_recovery_request "
                            + "(target_user_id,initiating_tenant_id,initiated_by_user_id,request_key,credential_version_iso,state,revision,requested_at_iso) "
                            + "VALUES (?,?,?,?,?,'PENDING',1,?)", java.sql.Statement.RETURN_GENERATED_KEYS)) {
                        statement.setLong(1, userId); statement.setLong(2, tenantId); statement.setLong(3, actorId);
                        statement.setBytes(4, key); statement.setString(5, version);
                        statement.setString(6, requestedAt);
                        if (statement.executeUpdate() != 1 || statement.getWarnings() != null) throw new java.sql.SQLException();
                        try (var generated = statement.getGeneratedKeys()) {
                            if (!generated.next() || (id = generated.getLong(1)) <= 0 || generated.wasNull() || generated.next()) {
                                throw new java.sql.SQLException();
                            }
                        }
                    } catch (java.sql.SQLException failure) {
                        if (failure.getErrorCode() != 1062 || !"23000".equals(failure.getSQLState())) {
                            throw new TenantLifecycleFenceException("恢复请求写入不可核");
                        }
                        var duplicate = lockRecoveryRequest(connection, tenantId, actorId, key, null);
                        if (duplicate == null) throw new TenantLifecycleFenceException("恢复请求冲突不可核");
                        if (duplicate.userId() != userId) throw new BusinessException(1105, "恢复请求状态已变化", HttpStatus.CONFLICT);
                        audited.set(true); returned.set(true);
                        return duplicate.response();
                    }
                    var saved = lockRecoveryRequest(connection, tenantId, actorId, key, version);
                    if (saved == null || saved.id() != id || saved.userId() != userId || !"PENDING".equals(saved.state())
                        || saved.revision() != 1 || !requestedAt.equals(saved.requestedAtIso())) {
                        throw new TenantLifecycleFenceException("恢复请求写入读回不一致");
                    }
                    scope.checkCurrentAction();
                    var auditScope = tenantTableRouteService.currentManagementAuditAppend(scope);
                    var source = new PasswordRecoveryRequestAuditSource(auditScope, saved, username);
                    tenantBusinessAuditWriter.beginRecoveryRequest(auditScope, source).appendSuccess();
                    audited.set(true); returned.set(true);
                    return saved.response();
                }
            });
            if (completion.get() != org.springframework.transaction.support.TransactionSynchronization.STATUS_COMMITTED || result == null) {
                throw new BusinessException(1108, "恢复提交结果暂未确认", HttpStatus.SERVICE_UNAVAILABLE);
            }
            return result;
        } catch (BusinessException failure) {
            if (failure.code() == 3001) throw new BusinessException(1103, "本次恢复验证未通过", HttpStatus.FORBIDDEN);
            throw failure;
        }
        catch (RuntimeException failure) {
            if (returned.get() && completion.get() != org.springframework.transaction.support.TransactionSynchronization.STATUS_ROLLED_BACK) {
                throw new BusinessException(1108, "恢复提交结果暂未确认", HttpStatus.SERVICE_UNAVAILABLE);
            }
            throw new BusinessException(1107, "恢复验证状态暂不可核", HttpStatus.SERVICE_UNAVAILABLE);
        }
    }

    /** 仅由固定用户写入入口在核对实际资料及成员关系后签发。 */
    public static final class UserWriteAuditSource {
        private final TenantTableRouteService.ManagementAuditAppendScope scope;
        private final long tenantId;
        private final long actorId;
        private final ManagementActionFacts facts;
        private final AuditEventIdentity identity;
        private boolean claimed;

        private UserWriteAuditSource(TenantTableRouteService.ManagementAuditAppendScope scope,
            long tenantId, long actorId, ManagementActionFacts facts, AuditEventIdentity identity) {
            this.scope = scope;
            this.tenantId = tenantId;
            this.actorId = actorId;
            this.facts = facts;
            this.identity = identity;
        }

        public ManagementActionFacts facts() { return facts; }

        public AuditEventIdentity claim(TenantTableRouteService.ManagementAuditAppendScope supplied, TenantAuditEventRow row) {
            if (scope != supplied || claimed || row == null
                || !Long.valueOf(tenantId).equals(supplied.getTenantId())
                || !supplied.getTenantCode().equals(row.tenantCode())
                || !Long.valueOf(actorId).equals(supplied.getOperatorUserId())
                || !Long.valueOf(actorId).equals(row.operatorUserId())
                || !facts.moduleCode().equals(row.moduleCode()) || !facts.actionType().equals(row.actionType())
                || !facts.targetType().equals(row.targetType()) || !facts.targetCode().equals(row.targetCode())
                || !facts.changeSummary().equals(row.changeSummary())
                || !facts.beforeSnapshot().equals(row.beforeSnapshot()) || !facts.afterSnapshot().equals(row.afterSnapshot())) {
                throw new TenantLifecycleFenceException("用户写入审计来源与固定事件不一致");
            }
            facts.requireScope(supplied);
            claimed = true;
            return identity;
        }
    }

    private record RecoveryRequestFact(long id, long userId, String state, long revision, String requestedAtIso) {
        PasswordRecoveryRequestResponse response() {
            return new PasswordRecoveryRequestResponse(Long.toString(id), Long.toString(userId), state);
        }
    }

    /** 仅新恢复申请实际写入并核对读回后签发。 */
    public static final class PasswordRecoveryRequestAuditSource {
        private final TenantTableRouteService.ManagementAuditAppendScope scope;
        private final UserPasswordRecoveryRequestFacts facts;
        private final String occurredAtIso;
        private boolean claimed;

        private PasswordRecoveryRequestAuditSource(TenantTableRouteService.ManagementAuditAppendScope scope,
            RecoveryRequestFact saved, String username) {
            this.scope = scope;
            this.facts = new UserPasswordRecoveryRequestFacts(saved.id(), saved.userId(), username);
            this.occurredAtIso = Instant.parse(saved.requestedAtIso())
                .truncatedTo(java.time.temporal.ChronoUnit.SECONDS).toString();
        }

        public UserPasswordRecoveryRequestFacts facts() { return facts; }
        public String occurredAtIso() { return occurredAtIso; }

        public AuditEventIdentity claim(TenantTableRouteService.ManagementAuditAppendScope supplied, TenantAuditEventRow row) {
            if (scope != supplied || claimed || row == null || !occurredAtIso.equals(row.occurredAtIso())
                || !facts.moduleCode().equals(row.moduleCode()) || !facts.actionType().equals(row.actionType())
                || !facts.targetType().equals(row.targetType()) || !facts.targetCode().equals(row.targetCode())
                || !facts.changeSummary().equals(row.changeSummary())
                || !facts.beforeSnapshot().equals(row.beforeSnapshot()) || !facts.afterSnapshot().equals(row.afterSnapshot())) {
                throw new TenantLifecycleFenceException("恢复请求审计来源与固定事件不一致");
            }
            facts.requireScope(supplied);
            claimed = true;
            return new AuditEventIdentity("user.password-recovery.request.v1", Long.toString(facts.requestId()), null);
        }
    }

    private RecoveryRequestFact lockRecoveryRequest(java.sql.Connection connection, long tenantId, long actorId,
        byte[] key, String expectedInitialVersion) {
        String checkInitialState = expectedInitialVersion == null ? ""
            : " AND BINARY credential_version_iso=BINARY ? AND completed_at_iso IS NULL";
        try (var statement = connection.prepareStatement("SELECT id,target_user_id,state,revision,requested_at_iso "
                + "FROM identity_password_recovery_request WHERE initiating_tenant_id=? AND initiated_by_user_id=?"
                + " AND request_key=?" + checkInitialState + " LIMIT 2 FOR UPDATE")) {
            statement.setLong(1, tenantId); statement.setLong(2, actorId); statement.setBytes(3, key);
            if (expectedInitialVersion != null) statement.setString(4, expectedInitialVersion);
            try (var rows = statement.executeQuery()) {
                if (!rows.next()) {
                    if (rows.getWarnings() != null || statement.getWarnings() != null) throw new java.sql.SQLException();
                    return null;
                }
                long id = rows.getLong(1), userId = rows.getLong(2); String state = rows.getString(3);
                long revision = rows.getLong(4);
                boolean missingRevision = rows.wasNull();
                String requestedAt = rows.getString(5);
                if (missingRevision || id <= 0 || userId <= 0 || revision <= 0
                    || !("PENDING".equals(state) || "COMPLETED".equals(state)) || rows.next()
                    || rows.getWarnings() != null || statement.getWarnings() != null) throw new java.sql.SQLException();
                return new RecoveryRequestFact(id, userId, state, revision, requestedAt);
            }
        } catch (java.sql.SQLException failure) { throw new TenantLifecycleFenceException("恢复请求来源不可核"); }
    }

    private java.util.concurrent.atomic.AtomicBoolean requireManagementAuditBeforeCommit(
            TenantTableRouteService.UserManageScope scope, java.sql.Connection connection) {
        scope.requireSourceSession(historySessions);
        Object resource = org.springframework.transaction.support.TransactionSynchronizationManager.getResource(qualificationSource);
        if (!(resource instanceof org.springframework.jdbc.datasource.ConnectionHolder holder)
            || holder.getConnection() != connection) throw new TenantLifecycleFenceException("用户管理原事务不可核");
        var done = new java.util.concurrent.atomic.AtomicBoolean();
        Thread owner = Thread.currentThread();
        var physical = org.springframework.jdbc.datasource.DataSourceUtils.getTargetConnection(connection);
        org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
            new org.springframework.transaction.support.TransactionSynchronization() {
                private boolean suspended;
                @Override public void suspend() { suspended = true; }
                @Override public void beforeCommit(boolean readOnly) {
                    if (readOnly || suspended || !done.get() || Thread.currentThread() != owner
                        || org.springframework.transaction.support.TransactionSynchronizationManager.getResource(qualificationSource) != holder
                        || holder.getConnection() != connection
                        || org.springframework.jdbc.datasource.DataSourceUtils.getTargetConnection(connection) != physical) {
                        throw new TenantLifecycleFenceException("用户管理成功审计尚未完成");
                    }
                }
            });
        return done;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public TenantAdminPasswordResetResponse resetInitialTenantAdminPassword(String tenantCode) {
        requireFixedWriteInfrastructure();
        TenantTableRouteService.UserManageScope scope =
            tenantTableRouteService.currentPlatformTenantAdminReset(tenantCode);
        try {
            Long targetUserId = scope.getFixedTargetUserId();
            if (targetUserId == null || targetUserId <= 0) {
                throw new TenantLifecycleFenceException("可信初始管理员身份缺失");
            }
            long userId = targetUserId;
            long tenantId = requireTenantId(scope);
            byte[] expectedUsername = (scope.getTenantCode() + "_admin").getBytes(StandardCharsets.UTF_8);

            TenantUserManagementMapper.UserResetMemberFact member = initialAdminMember(
                tenantUserManagementMapper.selectResetMemberFacts(scope, userId), tenantId, userId,
                expectedUsername);
            requireNoPlatformProfile(tenantUserManagementMapper.selectResetProfileIds(scope, userId), userId);

            List<TenantUserManagementMapper.UserResetCredentialState> credentialRows =
                tenantUserManagementMapper.selectResetCredentialState(scope, userId);
            if (credentialRows == null || credentialRows.size() != 1 || credentialRows.get(0) == null
                || !Long.valueOf(userId).equals(credentialRows.get(0).userId())) {
                throw new TenantLifecycleFenceException("初始管理员公共认证状态无效");
            }
            TenantUserManagementMapper.UserResetCredentialState before = credentialRows.get(0);
            List<TenantUserManagementMapper.TenantAdminResetHomeFact> homeRows =
                tenantUserManagementMapper.selectTenantAdminResetHome(scope, userId);
            if (homeRows == null || homeRows.size() != 1 || homeRows.get(0) == null
                || !Long.valueOf(userId).equals(homeRows.get(0).userId())
                || !scope.getTenantCode().equals(homeRows.get(0).defaultTenantCode())) {
                throw new TenantLifecycleFenceException("初始管理员公共默认企业与创建企业不一致");
            }

            TenantUserManagementMapper.UserResetMemberFact memberAfterLock = initialAdminMember(
                tenantUserManagementMapper.selectResetMemberFacts(scope, userId), tenantId, userId,
                expectedUsername);
            requireSameInitialAdminMember(member, memberAfterLock);
            requireNoPlatformProfile(tenantUserManagementMapper.selectResetProfileIds(scope, userId), userId);

            List<TenantUserManagementMapper.TenantAdminResetUserFact> tenantUsers =
                tenantUserManagementMapper.selectTenantAdminResetUserForUpdate(scope, userId);
            if (tenantUsers == null || tenantUsers.size() != 1 || tenantUsers.get(0) == null
                || !Long.valueOf(userId).equals(tenantUsers.get(0).userId())) {
                throw new BusinessException(3204, "用户不存在", HttpStatus.NOT_FOUND);
            }
            TenantUserManagementMapper.TenantAdminResetUserFact current = tenantUsers.get(0);
            if (current.enabled() != 1 || current.deleted() != 0
                || !Arrays.equals(expectedUsername, current.usernameBytes())
                || !Arrays.equals(memberAfterLock.usernameBytes(), current.usernameBytes())
                || !containsRoleCode(current.roleCodesJson(), "company_admin")) {
                throw new BusinessException(3204, "用户不存在", HttpStatus.NOT_FOUND);
            }
            List<TenantUserManagementMapper.TenantAdminResetRoleFact> companyAdminRoles =
                tenantUserManagementMapper.selectTenantAdminResetCompanyAdminRoleForUpdate(scope);
            if (companyAdminRoles == null || companyAdminRoles.size() != 1 || companyAdminRoles.get(0) == null
                || companyAdminRoles.get(0).enabled() != 1
                || !Arrays.equals("company_admin".getBytes(StandardCharsets.UTF_8),
                    companyAdminRoles.get(0).roleCodeBytes())) {
                throw new BusinessException(3204, "用户不存在", HttpStatus.NOT_FOUND);
            }

            scope.checkCurrentAction();
            var auditScope = tenantTableRouteService.currentManagementAuditAppend(scope);
            TenantBusinessAuditWriter.ManagementContext auditContext = tenantBusinessAuditWriter.beginManagement(
                auditScope, new TenantAdminPasswordResetFacts(userId, before.forceChangePassword() == 1));
            String passwordChangedAtIso = Instant.now().toString();
            if (Objects.equals(passwordChangedAtIso, before.passwordChangedAtIso())) {
                throw new TenantLifecycleFenceException("凭据版本未变化，重置未完成");
            }
            scope.checkCurrentAction();
            String temporaryPassword = passwordGenerator.generate();
            if (temporaryPassword == null || temporaryPassword.isBlank()) {
                throw new TenantLifecycleFenceException("临时凭据生成失败");
            }
            TenantUserManagementMapper.CredentialResetRow reset =
                new TenantUserManagementMapper.CredentialResetRow(userId,
                    encodeCredential(temporaryPassword), passwordChangedAtIso);
            if (resetCredentialWithHistory(scope, reset, before, temporaryPassword) != 1) {
                throw new TenantLifecycleFenceException("初始管理员公共凭据重置未命中唯一目标");
            }
            List<TenantUserManagementMapper.UserResetCredentialState> afterRows =
                tenantUserManagementMapper.selectResetCredentialState(scope, userId);
            if (afterRows == null || afterRows.size() != 1 || afterRows.get(0) == null
                || !Long.valueOf(userId).equals(afterRows.get(0).userId())
                || afterRows.get(0).forceChangePassword() != 1 || afterRows.get(0).loginFailCount() != 0
                || afterRows.get(0).lockedUntilIso() != null
                || !passwordChangedAtIso.equals(afterRows.get(0).passwordChangedAtIso())) {
                throw new TenantLifecycleFenceException("初始管理员公共凭据重置读回事实无效");
            }
            scope.checkCurrentAction();
            auditContext.appendSuccess();
            return new TenantAdminPasswordResetResponse(scope.getTenantCode(), current.username(), temporaryPassword);
        } finally {
            scope.close();
        }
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

    /** 凭据写入只使用已核原动作的主连接；散列不经过Mapper参数日志。 */
    private java.sql.Connection credentialConnection(TenantTableRouteService.UserManageScope scope) {
        if (historySessions == null || scope == null) throw new TenantLifecycleFenceException("凭据历史能力未配置");
        scope.checkCurrentAction();
        scope.requireSourceSession(historySessions);
        return historySessions.getConnection();
    }

    private java.util.concurrent.atomic.AtomicBoolean requireCredentialHistoryBeforeCommit(java.sql.Connection connection) {
        var environment = historySessions.getSqlSessionFactory().getConfiguration().getEnvironment();
        var source = environment.getDataSource();
        Object resource = org.springframework.transaction.support.TransactionSynchronizationManager.getResource(source);
        if (!(resource instanceof org.springframework.jdbc.datasource.ConnectionHolder holder)
            || holder.getConnection() != connection || !holder.isSynchronizedWithTransaction()) {
            throw new TenantLifecycleFenceException("凭据历史原事务不可核");
        }
        var done = new java.util.concurrent.atomic.AtomicBoolean();
        Thread owner = Thread.currentThread();
        org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
            new org.springframework.transaction.support.TransactionSynchronization() {
                private boolean active = true;
                @Override public void suspend() { active = false; }
                @Override public void beforeCommit(boolean readOnly) {
                    if (readOnly || !active || !done.get() || Thread.currentThread() != owner
                        || org.springframework.transaction.support.TransactionSynchronizationManager.getResource(source) != holder
                        || holder.getConnection() != connection) throw new TenantLifecycleFenceException("凭据历史写入未完成");
                }
            });
        return done;
    }

    private int insertCredentialWithHistory(TenantTableRouteService.UserManageScope scope,
        TenantUserManagementMapper.CredentialCreateRow row) {
        var connection = credentialConnection(scope);
        var done = requireCredentialHistoryBeforeCommit(connection);
        String sql = "INSERT INTO platform_identity_user (password_hash,force_change_password,password_changed_at_iso,"
            + "login_fail_count,locked_until_iso,default_tenant_code,login_username,login_phone_key,login_email_key,login_normalization_version) "
            + "VALUES (?,1,NULL,0,NULL,?,?,?,?,?)";
        boolean identityInserted = false;
        try (var statement = connection.prepareStatement(sql, java.sql.Statement.RETURN_GENERATED_KEYS)) {
            statement.setString(1, row.getEncodedPassword()); statement.setString(2, scope.getTenantCode());
            statement.setBytes(3, row.getLoginUsername()); statement.setBytes(4, row.getLoginPhone());
            statement.setBytes(5, row.getLoginEmail()); statement.setString(6, row.getLoginNormalizationVersion());
            if (statement.executeUpdate() != 1 || statement.getWarnings() != null) throw new IllegalStateException();
            identityInserted = true;
            try (var keys = statement.getGeneratedKeys()) {
                if (!keys.next()) throw new IllegalStateException();
                long id = keys.getLong(1);
                if (keys.wasNull() || id <= 0 || keys.next() || keys.getWarnings() != null) throw new IllegalStateException();
                row.setUserId(id);
            }
            scope.requireSourceSession(historySessions);
            String historySql = "INSERT INTO identity_password_history (user_id,coverage_state,history_count,current_hash,"
                + "history_1,history_2,history_3,history_4,history_5) "
                + "SELECT user_id,'KNOWN',0,password_hash,NULL,NULL,NULL,NULL,NULL FROM platform_identity_user "
                + "WHERE user_id=? AND BINARY password_hash=BINARY ?";
            try (var history = connection.prepareStatement(historySql)) {
                history.setLong(1, row.getUserId()); history.setString(2, row.getEncodedPassword());
                if (history.executeUpdate() != 1 || history.getWarnings() != null) throw new IllegalStateException();
            }
            CredentialHistory created = lockCredentialHistory(connection, row.getUserId());
            if (created.count != 0 || !created.current.equals(row.getEncodedPassword())) throw new IllegalStateException();
            scope.requireSourceSession(historySessions);
            scope.checkCurrentAction();
            done.set(true);
            return 1;
        } catch (java.sql.SQLException failure) {
            if (!identityInserted && failure.getErrorCode() == 1062 && "23000".equals(failure.getSQLState())) {
                throw new org.springframework.dao.DuplicateKeyException("公共身份唯一约束冲突");
            }
            throw new TenantLifecycleFenceException("公共身份与初始密码历史写入不可核");
        } catch (RuntimeException failure) {
            throw new TenantLifecycleFenceException("公共身份与初始密码历史写入不可核");
        }
    }

    @com.fasterxml.jackson.annotation.JsonIgnoreType
    private static final class CredentialHistory {
        private final String current;
        private final String[] previous;
        private final int count;
        private CredentialHistory(String current, String[] previous, int count) {
            this.current = current; this.previous = previous.clone(); this.count = count;
        }
        @Override public String toString() { return "CredentialHistory[凭据事实已隐藏]"; }
    }

    private CredentialHistory lockCredentialHistory(java.sql.Connection connection, long userId) {
        String sql = "SELECT h.coverage_state,h.history_count,h.current_hash,h.history_1,h.history_2,h.history_3,"
            + "h.history_4,h.history_5 FROM identity_password_history h INNER JOIN platform_identity_user u "
            + "ON u.user_id=h.user_id AND BINARY u.password_hash=BINARY h.current_hash WHERE h.user_id=? FOR UPDATE";
        try (var statement = connection.prepareStatement(sql)) {
            statement.setLong(1, userId);
            try (var rows = statement.executeQuery()) {
                if (!rows.next() || !"KNOWN".equals(rows.getString(1))) throw new IllegalStateException();
                int count = rows.getInt(2);
                if (rows.wasNull() || count < 0 || count > 5) throw new IllegalStateException();
                String current = rows.getString(3);
                if (current == null || current.isBlank() || current.length() > 2048) throw new IllegalStateException();
                String[] previous = new String[5];
                for (int i = 0; i < previous.length; i++) {
                    previous[i] = rows.getString(i + 4);
                    if ((i < count && (previous[i] == null || previous[i].isBlank() || previous[i].length() > 2048))
                        || (i >= count && previous[i] != null)) throw new IllegalStateException();
                }
                if (rows.next() || rows.getWarnings() != null || statement.getWarnings() != null) throw new IllegalStateException();
                return new CredentialHistory(current, previous, count);
            }
        } catch (java.sql.SQLException | RuntimeException failure) {
            throw new TenantLifecycleFenceException("目标密码历史事实不可核");
        }
    }

    private int resetCredentialWithHistory(TenantTableRouteService.UserManageScope scope,
        TenantUserManagementMapper.CredentialResetRow row,
        TenantUserManagementMapper.UserResetCredentialState before, String newPassword) {
        var connection = credentialConnection(scope);
        CredentialHistory history = lockCredentialHistory(connection, row.getUserId());
        if (newPassword == null || newPassword.isBlank() || matchesCredential(newPassword, history.current)) {
            throw new TenantLifecycleFenceException("临时凭据不可用");
        }
        for (String previous : history.previous) {
            if (previous != null && matchesCredential(newPassword, previous)) throw new TenantLifecycleFenceException("临时凭据不可用");
        }
        var done = requireCredentialHistoryBeforeCommit(connection);
        String sql = "UPDATE platform_identity_user SET password_hash=?,force_change_password=1,password_changed_at_iso=?,"
            + "login_lock_revision=login_lock_revision + CASE "
            + "WHEN login_fail_count != 0 OR locked_until_iso IS NOT NULL THEN 1 ELSE 0 END,"
            + "login_fail_count=0,locked_until_iso=NULL,update_time=CURRENT_TIMESTAMP WHERE user_id=? "
            + "AND force_change_password=? AND login_fail_count=? AND locked_until_iso <=> ? "
            + "AND login_lock_revision > 0 AND password_changed_at_iso <=> ? AND BINARY password_hash=BINARY ?";
        try (var statement = connection.prepareStatement(sql)) {
            statement.setString(1, row.getEncodedPassword()); statement.setString(2, row.getPasswordChangedAtIso());
            statement.setLong(3, row.getUserId()); statement.setInt(4, before.forceChangePassword());
            statement.setInt(5, before.loginFailCount()); statement.setString(6, before.lockedUntilIso());
            statement.setString(7, before.passwordChangedAtIso()); statement.setString(8, history.current);
            if (statement.executeUpdate() != 1 || statement.getWarnings() != null) throw new IllegalStateException();
            scope.requireSourceSession(historySessions);
            String update = "UPDATE identity_password_history SET history_5=history_4,history_4=history_3,history_3=history_2,"
                + "history_2=history_1,history_1=current_hash,current_hash=?,history_count=LEAST(history_count+1,5) "
                + "WHERE user_id=? AND BINARY coverage_state=BINARY 'KNOWN' AND history_count=? AND BINARY current_hash=BINARY ?";
            try (var change = connection.prepareStatement(update)) {
                change.setString(1, row.getEncodedPassword()); change.setLong(2, row.getUserId());
                change.setInt(3, history.count); change.setString(4, history.current);
                if (change.executeUpdate() != 1 || change.getWarnings() != null) throw new IllegalStateException();
            }
            CredentialHistory after = lockCredentialHistory(connection, row.getUserId());
            if (!after.current.equals(row.getEncodedPassword()) || after.count != Math.min(history.count + 1, 5)
                || !history.current.equals(after.previous[0])) throw new IllegalStateException();
            for (int i = 1; i < after.previous.length; i++) {
                if (!Objects.equals(after.previous[i], history.previous[i - 1])) throw new IllegalStateException();
            }
            scope.requireSourceSession(historySessions);
            scope.checkCurrentAction();
            done.set(true);
            return 1;
        } catch (java.sql.SQLException | RuntimeException failure) {
            throw new TenantLifecycleFenceException("凭据与密码历史更新不可核");
        }
    }

    private void requireFixedWriteInfrastructure() {
        if (tenantUserManagementMapper == null || tenantTableRouteService == null
            || tenantBusinessAuditWriter == null || passwordGenerator == null || passwordEncoder == null) {
            throw new IllegalStateException("固定用户写入组件未配置");
        }
    }

    private TenantUserManagementRow fixedUserById(TenantTableRouteService.UserManageScope scope, long userId) {
        return requireFixedUser(tenantUserManagementMapper.selectVisibleUser(scope, userId), userId);
    }

    private static TenantUserManagementRow requireFixedUser(TenantUserManagementRow found, long userId) {
        if (found == null) throw new BusinessException(3204, "用户不存在", HttpStatus.NOT_FOUND);
        if (found.userId() != userId || found.deleted() != 0) {
            throw new TenantLifecycleFenceException("用户固定投影与当前目标不一致");
        }
        return found;
    }

    private long requireTenantId(TenantTableRouteService.UserManageScope scope) {
        Long tenantId = scope.getTenantId();
        if (tenantId == null || tenantId <= 0) throw new TenantLifecycleFenceException("企业身份无效");
        return tenantId;
    }

    private TenantUserManagementMapper.UserResetMemberFact initialAdminMember(
        List<TenantUserManagementMapper.UserResetMemberFact> members, long tenantId, long userId,
        byte[] expectedUsername) {
        if (members == null || members.size() != 1 || members.get(0) == null) {
            throw new BusinessException(3204, "用户不存在", HttpStatus.NOT_FOUND);
        }
        TenantUserManagementMapper.UserResetMemberFact member = members.get(0);
        if (!Long.valueOf(tenantId).equals(member.tenantId()) || !Long.valueOf(userId).equals(member.userId())
            || member.enabled() != 1 || member.deleted() != 0) {
            throw new BusinessException(3204, "用户不存在", HttpStatus.NOT_FOUND);
        }
        if (!Arrays.equals(expectedUsername, member.usernameBytes())) {
            throw new TenantLifecycleFenceException("初始管理员成员别名与可信创建链不一致");
        }
        return member;
    }

    private void requireNoPlatformProfile(List<Long> profileIds, long userId) {
        if (profileIds == null || profileIds.size() > 1
            || (profileIds.size() == 1 && !Long.valueOf(userId).equals(profileIds.get(0)))) {
            throw new TenantLifecycleFenceException("初始管理员平台资料事实无效");
        }
        if (!profileIds.isEmpty()) throw new BusinessException(3204, "用户不存在", HttpStatus.NOT_FOUND);
    }

    private void requireSameInitialAdminMember(
        TenantUserManagementMapper.UserResetMemberFact before,
        TenantUserManagementMapper.UserResetMemberFact after) {
        if (!before.tenantId().equals(after.tenantId()) || !before.userId().equals(after.userId())
            || !Arrays.equals(before.usernameBytes(), after.usernameBytes())
            || !before.enabled().equals(after.enabled()) || !before.deleted().equals(after.deleted())) {
            throw new TenantLifecycleFenceException("初始管理员成员锁后事实发生变化");
        }
    }

    private boolean containsRoleCode(String roleCodesJson, String expectedRoleCode) {
        if (roleCodesJson == null) throw new TenantLifecycleFenceException("初始管理员角色绑定事实缺失");
        try {
            JsonNode roleCodes = JSON.readTree(roleCodesJson);
            if (roleCodes == null || !roleCodes.isArray()) {
                throw new TenantLifecycleFenceException("初始管理员角色绑定格式无效");
            }
            boolean found = false;
            for (JsonNode roleCode : roleCodes) {
                if (!roleCode.isTextual()) throw new TenantLifecycleFenceException("初始管理员角色绑定格式无效");
                if (expectedRoleCode.equals(roleCode.textValue())) found = true;
            }
            return found;
        } catch (JsonProcessingException malformed) {
            throw new TenantLifecycleFenceException("初始管理员角色绑定格式无效");
        }
    }

    private static UserResponse memberEditResponse(TenantUserManagementRow row, String tenantCode,
            List<CreationRole> assignableRoles) {
        return new UserResponse(row.userId(), row.username(), row.realName(), row.phone(), row.email(), tenantCode,
            row.roleCodes(), row.dataScopeSnapshot(), row.enabled() == 1, Long.toString(memberRevision(row)), assignableRoles);
    }

    private static long memberRevision(TenantUserManagementRow row) {
        Long revision = row.memberRevision();
        if (revision == null || revision <= 0) throw new TenantLifecycleFenceException("成员资料修订不可核");
        return revision;
    }

    private static long parseExpectedMemberRevision(String value) {
        if (value == null || !value.matches("[1-9][0-9]{0,18}")) {
            throw new IllegalArgumentException("成员资料修订无效");
        }
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException invalid) {
            throw new IllegalArgumentException("成员资料修订无效");
        }
    }

    private void validateChangedMemberProfile(TenantUserManagementRow current, String realName, String phone, String email) {
        if (realName == null || realName.isBlank() || !StandardCharsets.UTF_8.newEncoder().canEncode(realName)) {
            throw new IllegalArgumentException("企业成员姓名无效");
        }
        if (!Objects.equals(current.phone(), phone) && phone != null && !phone.isEmpty() && !phone.matches("[0-9]{11}")) {
            throw new IllegalArgumentException("企业联系手机号须为11位数字");
        }
        if (!Objects.equals(current.email(), email) && email != null && !email.isEmpty()) {
            if (loginKeyValidator == null) throw new TenantLifecycleFenceException("邮箱格式校验未配置");
            if (email.length() > 256 || !StandardCharsets.UTF_8.newEncoder().canEncode(email)
                || !loginKeyValidator.validate(new EmailKeyInput(email)).isEmpty()) {
                throw new IllegalArgumentException("企业联系邮箱格式无效");
            }
        }
    }

    private void recordManagementAudit(TenantTableRouteService.UserManageScope scope,
        ManagementActionFacts facts) {
        var auditScope = tenantTableRouteService.currentManagementAuditAppend(scope);
        tenantBusinessAuditWriter.beginManagement(auditScope, facts).appendSuccess();
    }

    private void recordUserWriteAudit(TenantTableRouteService.UserManageScope scope, long tenantId, long actorId,
        ManagementActionFacts facts, AuditEventIdentity identity) {
        var auditScope = tenantTableRouteService.currentManagementAuditAppend(scope);
        var source = new UserWriteAuditSource(auditScope, tenantId, actorId, facts, identity);
        tenantBusinessAuditWriter.beginUserWrite(auditScope, source).appendSuccess();
    }

    private void requireMemberProjection(TenantTableRouteService.UserManageScope scope,
        long tenantId, long userId, int enabled, int deleted) {
        requireMemberProjection(tenantUserManagementMapper.selectMemberIdentityState(scope, tenantId, userId),
            tenantId, enabled, deleted);
    }

    private static void requireMemberProjection(List<IdentityTenantMembershipRow> rows, long tenantId, int enabled, int deleted) {
        if (rows == null || rows.size() != 1 || rows.get(0) == null) {
            throw new TenantLifecycleFenceException("公共成员状态事实无效");
        }
        IdentityTenantMembershipRow member = rows.get(0);
        if (member.tenantId() == null || member.tenantId() != tenantId
            || !Integer.valueOf(enabled).equals(member.enabled()) || !Integer.valueOf(deleted).equals(member.deleted())) {
            throw new TenantLifecycleFenceException("公共成员与企业用户状态不一致");
        }
    }

    private boolean readEditAuditPasswordChangeFlag(TenantTableRouteService.UserManageScope scope, long tenantId,
        long userId) {
        var rows = tenantUserManagementMapper.selectEditAuditIdentityState(scope, tenantId, userId);
        if (rows == null || rows.size() != 1 || rows.getFirst() == null
            || !Long.valueOf(userId).equals(rows.getFirst().userId())) {
            throw new TenantLifecycleFenceException("用户编辑身份审计事实无效");
        }
        Integer flag = rows.getFirst().forceChangePassword();
        if (!Integer.valueOf(0).equals(flag) && !Integer.valueOf(1).equals(flag)) {
            throw new TenantLifecycleFenceException("用户编辑身份审计事实无效");
        }
        return flag == 1;
    }
    private ManagedUserState managedUserState(TenantUserManagementRow row, boolean forceChangePassword) {
        return new ManagedUserState(row.userId(), row.username(), row.realName(), row.roleCodes(),
            row.enabled() == 1, row.deleted() == 1, forceChangePassword,
            row.phone() != null && !row.phone().isBlank(), row.email() != null && !row.email().isBlank());
    }

    private List<UserChangedField> changedUserFields(TenantUserManagementRow current, UserUpdateRequest request,
        String phone, String email) {
        List<UserChangedField> changed = new ArrayList<>();
        if (!Objects.equals(current.realName(), request.realName())) changed.add(UserChangedField.REAL_NAME);
        if (!Objects.equals(current.phone(), phone)) changed.add(UserChangedField.PHONE);
        if (!Objects.equals(current.email(), email)) changed.add(UserChangedField.EMAIL);
        if (!Objects.equals(current.roleCodes(), request.roleCodes())) changed.add(UserChangedField.ROLE_CODES);
        return List.copyOf(changed);
    }

    private RoleAggregate validateRoleCodes(TenantTableRouteService.UserManageScope scope, List<String> roleCodes,
            List<String> previouslyBound) {
        if (roleCodes == null || roleCodes.isEmpty()) {
            throw new BusinessException(3103, "角色不存在", HttpStatus.NOT_FOUND);
        }
        List<String> currentRoleCodes = previouslyBound == null ? List.of() : previouslyBound;
        if (!hasRoleAssignmentAuthority(scope)) throw roleAssignmentDenied();
        List<TenantUserManagementMapper.RoleCodeFact> facts = tenantUserManagementMapper.selectRoleCodeFacts(scope);
        if (facts == null) throw new TenantLifecycleFenceException("企业角色编码事实无效");
        java.util.Map<String, TenantUserManagementMapper.RoleCodeFact> existing = new java.util.HashMap<>();
        for (TenantUserManagementMapper.RoleCodeFact fact : facts) {
            if (fact == null) throw new TenantLifecycleFenceException("企业角色编码事实无效");
            byte[] bytes = fact.roleCodeBytes();
            if (bytes.length == 0 || bytes.length > 256) {
                throw new TenantLifecycleFenceException("企业角色编码事实无效");
            }
            try {
                String roleCode = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes)).toString();
                if (roleCode.isBlank() || existing.putIfAbsent(roleCode, fact) != null) {
                    throw new TenantLifecycleFenceException("企业角色编码事实无效");
                }
            } catch (CharacterCodingException invalid) {
                throw new TenantLifecycleFenceException("企业角色编码事实无效");
            }
        }
        Set<String> requested = new HashSet<>();
        DataScope dataScope = DataScope.SELF;
        for (String roleCode : roleCodes) {
            if (roleCode == null || roleCode.isBlank() || !requested.add(roleCode)) {
                throw new IllegalArgumentException("成员角色重复或无效");
            }
            var fact = existing.get(roleCode);
            if (fact == null) throw new BusinessException(3001, "所选角色不可分配", HttpStatus.FORBIDDEN);
            DataScope roleScope;
            try {
                roleScope = DataScope.valueOf(fact.dataScope());
            } catch (IllegalArgumentException invalid) {
                throw new TenantLifecycleFenceException("企业角色范围事实无效");
            }
            if (!currentRoleCodes.contains(roleCode)) {
                if ("system_admin".equals(roleCode) || fact.enabled() != 1 || !isAssignableRole(roleScope, fact.permissionsJson())) {
                    throw new BusinessException(3001, "所选角色超出当前可授范围或已停用", HttpStatus.FORBIDDEN);
                }
                if (fact.revision() == null) throw new TenantLifecycleFenceException("角色修订来源不可核");
            }
            if (fact.enabled() == 1 && roleScope == DataScope.ALL) dataScope = DataScope.ALL;
        }
        for (String previous : currentRoleCodes) {
            if (requested.contains(previous)) continue;
            var removed = existing.get(previous);
            if ("system_admin".equals(previous) || removed == null || removed.revision() == null) {
                throw roleAssignmentDenied();
            }
        }
        return new RoleAggregate(dataScope);
    }

    private String encodeRoleCodes(List<String> roleCodes) {
        try {
            return JSON.writeValueAsString(roleCodes);
        } catch (JsonProcessingException invalid) {
            throw new IllegalArgumentException("角色编码列表无法编码", invalid);
        }
    }

    private RoleAggregate aggregateRoles(TenantTableRouteService.UserManageScope scope, List<String> roleCodes) {
        if (roleCodes == null || roleCodes.isEmpty()) {
            throw new BusinessException(3103, "角色不存在", HttpStatus.NOT_FOUND);
        }
        Set<String> requested = new HashSet<>();
        List<byte[]> roleCodeBytes = new ArrayList<>(roleCodes.size());
        for (String roleCode : roleCodes) {
            if (roleCode == null || roleCode.isBlank()
                || !StandardCharsets.UTF_8.newEncoder().canEncode(roleCode)) {
                throw new BusinessException(3103, "角色不存在", HttpStatus.NOT_FOUND);
            }
            byte[] bytes = roleCode.getBytes(StandardCharsets.UTF_8);
            if (bytes.length == 0 || bytes.length > 256) {
                throw new BusinessException(3103, "角色不存在", HttpStatus.NOT_FOUND);
            }
            if (!requested.add(roleCode) || "system_admin".equals(roleCode)) {
                throw new BusinessException(3103, "角色不存在", HttpStatus.NOT_FOUND);
            }
            roleCodeBytes.add(bytes);
        }
        if (!hasRoleAssignmentAuthority(scope)) throw roleAssignmentDenied();
        List<TenantUserManagementMapper.RoleScopeFact> facts =
            tenantUserManagementMapper.selectCreateRoleScopeFacts(scope, roleCodeBytes);
        if (facts == null) throw new TenantLifecycleFenceException("企业角色范围事实无效");
        Set<String> found = new HashSet<>();
        DataScope dataScope = DataScope.SELF;
        for (TenantUserManagementMapper.RoleScopeFact fact : facts) {
            String roleCode = checkedRoleCode(fact);
            if (!requested.contains(roleCode) || !found.add(roleCode)) {
                throw new TenantLifecycleFenceException("企业角色范围事实无效");
            }
            if (fact.enabled() != 1) {
                throw new BusinessException(3103, "角色不存在或已停用", HttpStatus.NOT_FOUND);
            }
            if (fact.revision() == null) throw new TenantLifecycleFenceException("角色修订来源不可核");
            DataScope roleScope = checkedRoleScope(fact);
            if (!isAssignableRole(roleScope, fact.permissionsJson())) {
                throw new BusinessException(3001, "所选角色超出当前可授范围", HttpStatus.FORBIDDEN);
            }
            if (roleScope == DataScope.ALL) dataScope = DataScope.ALL;
        }
        if (!found.containsAll(requested)) {
            throw new BusinessException(3103, "角色不存在", HttpStatus.NOT_FOUND);
        }
        return new RoleAggregate(dataScope);
    }

    private boolean hasRoleAssignmentAuthority(TenantTableRouteService.UserManageScope scope) {
        CurrentHomePermissions actor = permissionService.currentHomeFacts(scope.getTenantCode());
        if (actor == null || !scope.getTenantCode().equals(actor.homeTenantCode())
                || !scope.getUserId().equals(actor.userId())) {
            throw new TenantLifecycleFenceException("成员角色分配的当前操作者不可核");
        }
        return actor.forAction("role:config").map(grant -> grant.dataScope() == DataScope.ALL).orElse(false);
    }

    private static BusinessException roleAssignmentDenied() {
        return new BusinessException(3001, "当前成员无权配置本企业角色绑定", HttpStatus.FORBIDDEN);
    }

    private static String checkedRoleCode(TenantUserManagementMapper.RoleScopeFact fact) {
        if (fact == null) throw new TenantLifecycleFenceException("企业角色范围事实无效");
        byte[] bytes = fact.roleCodeBytes();
        if (bytes.length > 256) throw new TenantLifecycleFenceException("企业角色范围事实无效");
        String code;
        try {
            code = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException invalid) {
            throw new TenantLifecycleFenceException("企业角色范围事实无效");
        }
        if (code.isBlank()) throw new TenantLifecycleFenceException("企业角色范围事实无效");
        return code;
    }

    private static DataScope checkedRoleScope(TenantUserManagementMapper.RoleScopeFact fact) {
        try {
            return DataScope.valueOf(fact.dataScope());
        } catch (IllegalArgumentException invalid) {
            throw new TenantLifecycleFenceException("企业角色范围事实无效");
        }
    }

    private static boolean isAssignableRole(DataScope roleScope, String permissionsJson) {
        JsonNode actions;
        try {
            actions = permissionsJson == null ? null : JSON.readTree(permissionsJson);
        } catch (JsonProcessingException invalid) {
            throw new TenantLifecycleFenceException("企业角色动作事实无效");
        }
        if (actions == null || !actions.isArray()) {
            throw new TenantLifecycleFenceException("企业角色动作事实无效");
        }
        Set<String> names = new HashSet<>();
        for (JsonNode action : actions) {
            if (!action.isTextual() || action.textValue().isBlank() || !names.add(action.textValue())) {
                throw new TenantLifecycleFenceException("企业角色动作事实无效");
            }
        }
        return names.stream().allMatch(action -> RoleActionCatalog.assignable(action, roleScope));
    }

    private BigInteger parseMaxUserCount(List<String> configurations) {
        if (configurations == null || configurations.size() != 1 || configurations.get(0) == null) {
            throw new TenantLifecycleFenceException("企业用户配置事实无效");
        }
        try {
            JsonNode root = JSON.readTree(configurations.get(0));
            if (root == null || !root.isObject()) throw new TenantLifecycleFenceException("企业用户配置事实无效");
            JsonNode maximum = root.get("maxUserCount");
            if (maximum == null) return BigInteger.ZERO;
            if (maximum.isTextual() && maximum.textValue().matches("0|[1-9][0-9]*")) {
                return new BigInteger(maximum.textValue());
            }
            if (maximum.isIntegralNumber() && maximum.canConvertToInt() && maximum.intValue() >= 0) {
                return BigInteger.valueOf(maximum.intValue());
            }
            throw new TenantLifecycleFenceException("企业用户上限配置无效");
        } catch (JsonProcessingException invalid) {
            throw new TenantLifecycleFenceException("企业用户配置事实无效");
        }
    }

    private long requireActorId(TenantTableRouteService.UserManageScope scope) {
        Long actorId = scope.getUserId();
        if (actorId == null || actorId <= 0) throw new TenantLifecycleFenceException("用户管理操作者事实无效");
        return actorId;
    }

    private void validateUsername(String username) {
        if (username == null || !username.matches("^[A-Za-z0-9_]{1,64}$")) {
            throw new BusinessException(3205, "用户名只允许字母数字下划线", HttpStatus.BAD_REQUEST);
        }
    }

    private record RoleAggregate(DataScope dataScope) {
    }
}
