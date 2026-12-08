package com.fms.role;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.audit.AuditService;
import com.fms.audit.TenantAuditEventRow;
import com.fms.audit.TenantBusinessAuditPort.AuditEventIdentity;
import com.fms.audit.TenantBusinessAuditWriter;
import com.fms.audit.TenantBusinessAuditWriter.ManagementActionFacts;
import com.fms.audit.TenantBusinessAuditWriter.ManagedRoleCopySource;
import com.fms.audit.TenantBusinessAuditWriter.ManagedRoleState;
import com.fms.audit.TenantBusinessAuditWriter.RoleCreateFacts;
import com.fms.audit.TenantBusinessAuditWriter.RoleDeleteFacts;
import com.fms.audit.TenantBusinessAuditWriter.RoleUpdateFacts;
import com.fms.auth.AuthUser;
import com.fms.auth.AuthUserRepository;
import com.fms.auth.FieldAccessLevel;
import com.fms.common.exception.BusinessException;
import com.fms.fund.FundAccountFieldCatalog;
import com.fms.user.MemberExportFieldCatalog;
import com.fms.security.JwtUserPrincipal;
import com.fms.security.PermissionService;
import com.fms.tenant.TenantService;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantLifecycleWriteGuard;
import com.fms.tenant.TenantTableRouteService;
import com.fms.tenant.TenantTableRouteService.ManagementAuditAppendScope;
import java.nio.charset.StandardCharsets;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.util.List;
import java.util.Objects;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class RoleService {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final java.util.Set<String> DYNAMIC_CROSS_TENANT_PERMISSIONS = java.util.Set.of(
        "cross:query", "cross:audit"
    );
    private final RoleRepository roleRepository;
    private final AuthUserRepository userRepository;
    private final PermissionService permissionService;
    private final AuditService auditService;
    private final TenantLifecycleWriteGuard lifecycleWriteGuard;
    private TenantRoleWriteMapper tenantRoleWriteMapper;
    private TenantRoleManagementMapper tenantRoleManagementMapper;
    private final TenantTableRouteService tenantTableRouteService;
    private final TenantBusinessAuditWriter tenantBusinessAuditWriter;
    private org.mybatis.spring.SqlSessionTemplate roleSessions;

    @Autowired
    void bindRoleSourceSession(org.mybatis.spring.SqlSessionTemplate sessions) {
        this.roleSessions = Objects.requireNonNull(sessions);
        this.tenantRoleManagementMapper = sessions.getMapper(TenantRoleManagementMapper.class);
        this.tenantRoleWriteMapper = sessions.getMapper(TenantRoleWriteMapper.class);
    }

    public RoleService(
        RoleRepository roleRepository,
        AuthUserRepository userRepository,
        PermissionService permissionService
    ) {
        this(roleRepository, userRepository, permissionService, null, null, null, null, null);
    }

    public RoleService(
        RoleRepository roleRepository,
        AuthUserRepository userRepository,
        PermissionService permissionService,
        AuditService auditService,
        TenantLifecycleWriteGuard lifecycleWriteGuard
    ) {
        this(roleRepository, userRepository, permissionService, auditService, lifecycleWriteGuard, null, null, null);
    }

    public RoleService(
        RoleRepository roleRepository,
        AuthUserRepository userRepository,
        PermissionService permissionService,
        AuditService auditService,
        TenantLifecycleWriteGuard lifecycleWriteGuard,
        TenantRoleWriteMapper tenantRoleWriteMapper
    ) {
        this(roleRepository, userRepository, permissionService, auditService, lifecycleWriteGuard,
            tenantRoleWriteMapper, null, null, null);
    }

    public RoleService(
        RoleRepository roleRepository,
        AuthUserRepository userRepository,
        PermissionService permissionService,
        AuditService auditService,
        TenantLifecycleWriteGuard lifecycleWriteGuard,
        TenantRoleWriteMapper tenantRoleWriteMapper,
        TenantRoleManagementMapper tenantRoleManagementMapper,
        TenantTableRouteService tenantTableRouteService
    ) {
        this(roleRepository, userRepository, permissionService, auditService, lifecycleWriteGuard,
            tenantRoleWriteMapper, tenantRoleManagementMapper, tenantTableRouteService, null);
    }

    @Autowired
    public RoleService(
        RoleRepository roleRepository,
        AuthUserRepository userRepository,
        PermissionService permissionService,
        AuditService auditService,
        TenantLifecycleWriteGuard lifecycleWriteGuard,
        TenantRoleWriteMapper tenantRoleWriteMapper,
        TenantRoleManagementMapper tenantRoleManagementMapper,
        TenantTableRouteService tenantTableRouteService,
        TenantBusinessAuditWriter tenantBusinessAuditWriter
    ) {
        this.roleRepository = roleRepository;
        this.userRepository = userRepository;
        this.permissionService = permissionService;
        this.auditService = auditService;
        this.lifecycleWriteGuard = lifecycleWriteGuard;
        this.tenantRoleWriteMapper = tenantRoleWriteMapper;
        this.tenantRoleManagementMapper = tenantRoleManagementMapper;
        this.tenantTableRouteService = tenantTableRouteService;
        this.tenantBusinessAuditWriter = tenantBusinessAuditWriter;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void provisionPresetRoles(String tenantCode) {
        lockTargetTenant(tenantCode);
        for (PresetRole role : presetRoleBases()) {
            createPresetIfMissing(tenantCode, role.code(), role.name(), role.dataScope(), role.permissions());
        }
        for (PresetPermissionAddition addition : presetPermissionAdditions()) {
            addPresetPermissions(tenantCode, addition.roleCode(), addition.permissions());
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void provisionPresetRoles(TenantService.ProvisioningContext context) {
        TenantService.ProvisioningContext.requireForMapper(context);
        if (tenantRoleWriteMapper == null) {
            throw new IllegalStateException("企业预置角色写入器未配置");
        }
        if (roleSessions == null || roleSessions.getExecutorType() != org.apache.ibatis.session.ExecutorType.SIMPLE) {
            throw new IllegalStateException("企业预置角色原会话未配置");
        }
        var environment = roleSessions.getSqlSessionFactory().getConfiguration().getEnvironment();
        if (environment == null || !(environment.getTransactionFactory() instanceof org.mybatis.spring.transaction.SpringManagedTransactionFactory)) {
            throw new IllegalStateException("企业预置角色原会话无效");
        }
        context.requireMapperSource(environment.getDataSource());
        context.assertBound(roleSessions.getConnection());
        var completed = new java.util.concurrent.atomic.AtomicBoolean();
        org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
            new org.springframework.transaction.support.TransactionSynchronization() {
                @Override public void beforeCommit(boolean readOnly) {
                    if (readOnly || !completed.get()) throw new IllegalStateException("预置角色及字段规则尚未完成");
                    context.assertBound(roleSessions.getConnection());
                }
            });
        var savedIds = new java.util.HashSet<Long>();
        for (PresetRole role : presetRoleBases()) {
            byte[] roleCode = role.code().getBytes(StandardCharsets.UTF_8);
            List<String> presetActions = provisioningActions(role);
            validateConfigurablePermissions(presetActions);
            int affected = tenantRoleWriteMapper.insertProvisioningPresetRole(context,
                roleCode, role.name(), role.dataScope().name(),
                encodePermissions(presetActions), true, true);
            if (affected != 1) throw new IllegalStateException("企业预置角色写入数量异常");
            var identities = tenantRoleWriteMapper.lockProvisionedRole(context, roleCode, role.name(),
                role.dataScope().name(), encodePermissions(presetActions));
            if (identities == null || identities.size() != 1 || identities.getFirst() == null
                || identities.getFirst().roleId() == null || identities.getFirst().roleId() <= 0
                || !java.util.Arrays.equals(roleCode, identities.getFirst().roleCode())
                || !Long.valueOf(1).equals(identities.getFirst().revision())) {
                throw new IllegalStateException("预置角色真实身份不可核");
            }
            long roleId = identities.getFirst().roleId();
            if (!savedIds.add(roleId)) throw new IllegalStateException("预置角色身份重复");
            var expected = provisioningFields(role, presetActions);
            for (var field : expected.entrySet()) {
                if (tenantRoleWriteMapper.insertProvisioningFieldRule(context, roleId,
                        field.getKey().resource().getBytes(StandardCharsets.UTF_8),
                        field.getKey().field().getBytes(StandardCharsets.UTF_8), field.getValue().level()) != 1) {
                    throw new IllegalStateException("预置角色字段规则写入失败");
                }
            }
            if (!expected.equals(parseFieldRuleRows(tenantRoleWriteMapper.readProvisionedFieldRules(context, roleId), roleId))) {
                throw new IllegalStateException("预置角色字段规则读回不一致");
            }
            context.assertBound(roleSessions.getConnection());
        }
        context.recordPresetRoleCount(savedIds.size());
        completed.set(true);
    }

    private static List<String> provisioningActions(PresetRole role) {
        var actions = presetPermissions(role);
        if (!"company_admin".equals(role.code())) return actions;
        return java.util.stream.Stream.concat(actions.stream(),
            java.util.stream.Stream.of(RoleActionCatalog.TENANT_THEME_EDIT)).distinct().toList();
    }

    private static java.util.LinkedHashMap<FieldKey, FieldRuleValue> provisioningFields(
            PresetRole role, List<String> actions) {
        var fields = presetAmountFields(role.code());
        if (hasBankAccountView(actions)) fields.putIfAbsent(BANK_ACCOUNT_FIELD, BANK_ACCOUNT_DEFAULT);
        if ("company_admin".equals(role.code())) {
            fields.put(MEMBER_CONTACT_PHONE_FIELD, new FieldRuleValue(FieldAccessLevel.MASKED.name(), 1));
        }
        return fields;
    }

    /** 用同一份实际写入定义冻结角色矩阵，排除企业自增ID。 */
    public static com.fasterxml.jackson.databind.node.ArrayNode provisioningPresetSource() {
        var source = JSON.createArrayNode();
        for (PresetRole role : presetRoleBases()) {
            var actions = provisioningActions(role);
            var entry = source.addObject().put("code", role.code()).put("name", role.name())
                .put("scope", role.dataScope().name()).put("preset", true).put("enabled", true).put("revision", 1);
            var permissions = entry.putArray("permissions");
            actions.forEach(permissions::add);
            var fields = entry.putArray("fields");
            provisioningFields(role, actions).forEach((key, value) -> fields.addObject()
                .put("resource", key.resource()).put("field", key.field())
                .put("level", value.level()).put("revision", value.revision()));
        }
        return source;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, readOnly = true)
    public List<RoleResponse> list() {
        JwtUserPrincipal principal = permissionService.currentPrincipal();
        if (usesFixedTables()) {
            TenantTableRouteService.RoleManageScope scope = tenantTableRouteService.currentRoleManage(
                principal.tenantCode(), TenantTableRouteService.RoleManageAction.VIEW);
            try {
                scope.requireAllActionScope();
                var result = tenantRoleManagementMapper.findAll(scope).stream()
                    .map(row -> row.toResponse(scope.getTenantCode())).toList();
                scope.requireAllActionScope();
                return result;
            } finally {
                scope.close();
            }
        }
        permissionService.require("role:view");
        throw new TenantLifecycleFenceException("角色关联人数缺少本企成员读取来源");
    }

    /** 仅显示已登记的业务字段；缺规则保留为空，不推定原角色权限。 */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<RoleFieldPermissionResponse> fieldPermissions(long roleId) {
        JwtUserPrincipal principal = permissionService.currentPrincipal();
        if (!usesFixedTables() || roleSessions == null) throw new com.fms.tenant.TenantLifecycleFenceException("角色字段来源不可核");
        lockRoleTarget(principal.tenantCode());
        try (var scope = tenantTableRouteService.currentRoleManage(principal.tenantCode(),
                TenantTableRouteService.RoleManageAction.UPDATE)) {
            scope.requireSourceSession(roleSessions);
            scope.requireAllPermissionScope(TenantTableRouteService.RoleManagePermission.CONFIG);
            if (fixedRoleById(scope, roleId) == null) throw new BusinessException(3103, "角色不存在", HttpStatus.NOT_FOUND);
            var current = lockFieldRules(scope, roleId);
            var result = fieldPermissionResponses(current);
            scope.requireAllPermissionScope(TenantTableRouteService.RoleManagePermission.CONFIG);
            return result;
        }
    }

    /** 新角色仅列出所属模块正式登记的字段；缺省不生成权限规则。 */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<RoleFieldPermissionResponse> fieldPermissionCatalog() {
        JwtUserPrincipal principal = permissionService.currentPrincipal();
        if (!usesFixedTables() || roleSessions == null) throw new com.fms.tenant.TenantLifecycleFenceException("角色字段来源不可核");
        lockRoleTarget(principal.tenantCode());
        try (var scope = tenantTableRouteService.currentRoleManage(principal.tenantCode(),
                TenantTableRouteService.RoleManageAction.CREATE)) {
            scope.requireSourceSession(roleSessions);
            scope.requireAllActionScope();
            scope.requireAllPermissionScope(TenantTableRouteService.RoleManagePermission.CONFIG);
            var result = fieldPermissionResponses(java.util.Map.of());
            scope.requireAllActionScope();
            scope.requireAllPermissionScope(TenantTableRouteService.RoleManagePermission.CONFIG);
            return result;
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<RoleActionResponse> actionCatalog() {
        JwtUserPrincipal principal = permissionService.currentPrincipal();
        if (!usesFixedTables() || roleSessions == null) throw new com.fms.tenant.TenantLifecycleFenceException("角色动作来源不可核");
        lockRoleTarget(principal.tenantCode());
        try (var scope = tenantTableRouteService.currentRoleManage(principal.tenantCode(),
                TenantTableRouteService.RoleManageAction.UPDATE)) {
            scope.requireSourceSession(roleSessions);
            scope.requireAllPermissionScope(TenantTableRouteService.RoleManagePermission.CONFIG);
            var actions = RoleActionCatalog.actions().stream().map(action -> new RoleActionResponse(
                action.code(), action.owner(), action.domain(), action.configurable(), action.allScopeOnly(),
                action.supportedScopes())).toList();
            scope.requireAllPermissionScope(TenantTableRouteService.RoleManagePermission.CONFIG);
            return actions;
        }
    }

    private static List<RoleFieldPermissionResponse> fieldPermissionResponses(java.util.Map<FieldKey, FieldRuleValue> rules) {
        var result = new java.util.ArrayList<RoleFieldPermissionResponse>();
        for (var key : voucherSensitiveFields()) {
            result.add(fieldPermissionResponse(key, voucherResourceName(key.resource()),
                com.fms.voucher.VoucherAuditFieldCatalog.label(key.resource(), key.field()), rules.get(key)));
        }
        result.add(fieldPermissionResponse(EMPLOYEE_REAL_NAME_FIELD, "员工", "真实姓名",
            rules.get(EMPLOYEE_REAL_NAME_FIELD)));
        result.add(fieldPermissionResponse(MEMBER_CONTACT_PHONE_FIELD, MemberExportFieldCatalog.RESOURCE_NAME,
            MemberExportFieldCatalog.CONTACT_PHONE_NAME, rules.get(MEMBER_CONTACT_PHONE_FIELD)));
        result.add(fieldPermissionResponse(BANK_ACCOUNT_FIELD, FundAccountFieldCatalog.RESOURCE_NAME,
            FundAccountFieldCatalog.BANK_ACCOUNT_NO_NAME, rules.get(BANK_ACCOUNT_FIELD)));
        return List.copyOf(result);
    }

    private static RoleFieldPermissionResponse fieldPermissionResponse(FieldKey key, String resourceName,
            String fieldName, FieldRuleValue rule) {
        return new RoleFieldPermissionResponse(key.resource(), resourceName, key.field(), fieldName,
            rule == null ? null : rule.level(), rule == null ? null : Long.toString(rule.revision()));
    }

    private static String voucherResourceName(String resource) {
        return switch (resource) {
            case "voucher" -> "凭证";
            case "voucher_entry" -> "凭证分录";
            case "voucher_entry_template" -> "凭证模板";
            case "voucher_entry_template_line" -> "凭证模板分录";
            default -> throw new IllegalArgumentException("字段资源未登记");
        };
    }

    private record FieldKey(String resource, String field) { }
    private record FieldRuleValue(String level, long revision) { }
    private static final FieldKey EMPLOYEE_REAL_NAME_FIELD = new FieldKey("employee", "real_name");
    private static final FieldKey MEMBER_CONTACT_PHONE_FIELD = new FieldKey(
        MemberExportFieldCatalog.RESOURCE, MemberExportFieldCatalog.CONTACT_PHONE);
    private static final FieldKey BANK_ACCOUNT_FIELD = new FieldKey(
        FundAccountFieldCatalog.RESOURCE, FundAccountFieldCatalog.BANK_ACCOUNT_NO);
    private static final FieldRuleValue BANK_ACCOUNT_DEFAULT = new FieldRuleValue(FieldAccessLevel.MASKED.name(), 1);
    private static final List<FieldKey> AMOUNT_FIELDS = List.of(
        new FieldKey("voucher", "totalDebit"), new FieldKey("voucher", "totalCredit"),
        new FieldKey("voucher_entry", "debitAmount"), new FieldKey("voucher_entry", "creditAmount"),
        new FieldKey("voucher_entry_template_line", "amount"));

    private static boolean isConfigurableField(FieldKey key) {
        var catalog = com.fms.voucher.VoucherAuditFieldCatalog.resources();
        return EMPLOYEE_REAL_NAME_FIELD.equals(key) || MEMBER_CONTACT_PHONE_FIELD.equals(key) || BANK_ACCOUNT_FIELD.equals(key) || (catalog.contains(key.resource())
            && com.fms.voucher.VoucherAuditFieldCatalog.configurableSensitiveFields(key.resource()).contains(key.field()));
    }

    private static boolean hasBankAccountView(List<String> permissions) {
        return permissions != null && permissions.contains(FundAccountFieldCatalog.READ_ACTION);
    }

    private static List<FieldKey> voucherSensitiveFields() {
        var result = new java.util.ArrayList<FieldKey>();
        for (String resource : List.of("voucher", "voucher_entry", "voucher_entry_template", "voucher_entry_template_line")) {
            for (String field : com.fms.voucher.VoucherAuditFieldCatalog.configurableSensitiveFields(resource).stream().sorted().toList()) {
                result.add(new FieldKey(resource, field));
            }
        }
        return List.copyOf(result);
    }

    private static java.util.LinkedHashMap<FieldKey, FieldRuleValue> presetAmountFields(String roleCode) {
        String level = switch (roleCode) {
            case "company_admin", "finance_manager", "finance_staff" -> "EDIT";
            case "viewer" -> "MASKED";
            case "employee" -> "HIDDEN";
            default -> throw new IllegalArgumentException("预置角色未登记");
        };
        var result = new java.util.LinkedHashMap<FieldKey, FieldRuleValue>();
        for (var key : AMOUNT_FIELDS) {
            if (!isConfigurableField(key)) throw new IllegalStateException("预置金额字段未由所属模块登记");
            result.put(key, new FieldRuleValue(level, 1));
        }
        return result;
    }

    private java.util.LinkedHashMap<FieldKey, FieldRuleValue> lockFieldRules(
            TenantTableRouteService.RoleManageScope scope, long roleId) {
        scope.requireSourceSession(roleSessions);
        var rows = roleSessions.getMapper(TenantRoleFieldPermissionWriteMapper.class).lockRules(scope, roleId);
        var rules = parseFieldRuleRows(rows, roleId);
        scope.requireSourceSession(roleSessions);
        return rules;
    }

    private static java.util.LinkedHashMap<FieldKey, FieldRuleValue> parseFieldRuleRows(
            List<TenantRoleFieldPermissionWriteMapper.Row> rows, long roleId) {
        if (rows == null) throw new com.fms.tenant.TenantLifecycleFenceException("角色字段规则不可核");
        var rules = new java.util.LinkedHashMap<FieldKey, FieldRuleValue>();
        for (var row : rows) {
            if (row == null || !Long.valueOf(roleId).equals(row.roleId()) || row.revision() == null || row.revision() <= 0) {
                throw new com.fms.tenant.TenantLifecycleFenceException("角色字段规则事实无效");
            }
            String resource = decodeFieldCode(row.resource(), 256);
            String field = decodeFieldCode(row.field(), 64);
            try { com.fms.auth.FieldAccessLevel.parse(row.level()); }
            catch (IllegalArgumentException invalid) { throw new com.fms.tenant.TenantLifecycleFenceException("角色字段级别不可核"); }
            if (rules.put(new FieldKey(resource, field), new FieldRuleValue(row.level(), row.revision())) != null) {
                throw new com.fms.tenant.TenantLifecycleFenceException("角色字段规则重复");
            }
        }
        return rules;
    }

    private static String decodeFieldCode(byte[] value, int limit) {
        if (value == null || value.length == 0 || value.length > limit * 4) {
            throw new com.fms.tenant.TenantLifecycleFenceException("角色字段代码不可核");
        }
        try {
            String decoded = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(value)).toString();
            if (decoded.isBlank() || decoded.codePointCount(0, decoded.length()) > limit) {
                throw new com.fms.tenant.TenantLifecycleFenceException("角色字段代码不可核");
            }
            return decoded;
        } catch (CharacterCodingException invalid) {
            throw new com.fms.tenant.TenantLifecycleFenceException("角色字段代码不可核");
        }
    }

    private static java.util.LinkedHashMap<FieldKey, String> requestedFieldRules(
            List<RoleUpdateRequest.FieldSetting> requested) {
        var result = new java.util.LinkedHashMap<FieldKey, String>();
        if (requested == null) return result;
        for (var rule : requested) {
            if (rule == null || rule.resourceCode() == null || rule.fieldCode() == null || rule.accessLevel() == null
                || !isConfigurableField(new FieldKey(rule.resourceCode(), rule.fieldCode()))
                || result.put(new FieldKey(rule.resourceCode(), rule.fieldCode()), rule.accessLevel().name()) != null) {
                throw new IllegalArgumentException("角色字段配置未登记或重复");
            }
        }
        return result;
    }

    private static List<com.fms.audit.TenantBusinessAuditWriter.ManagedRoleField> auditFieldRules(
            java.util.Map<FieldKey, FieldRuleValue> rules) {
        return rules.entrySet().stream().map(entry -> new com.fms.audit.TenantBusinessAuditWriter.ManagedRoleField(
            entry.getKey().resource(), entry.getKey().field(), entry.getValue().level(), entry.getValue().revision())).toList();
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public RoleResponse create(RoleCreateRequest request) {
        JwtUserPrincipal principal = permissionService.currentPrincipal();
        if (usesFixedTables()) {
            lockRoleTarget(principal.tenantCode());
            return createInFixedTables(principal, request);
        }
        if (request.remark() != null || request.fieldPermissions() != null && !request.fieldPermissions().isEmpty()
            || request.expectedCopyRoleRevision() != null || Boolean.TRUE.equals(request.adjustCopy())) {
            throw new com.fms.tenant.TenantLifecycleFenceException("角色创建来源不可核");
        }
        lockTargetTenant(principal.tenantCode());
        permissionService.require("role:create");
        boolean copiesExistingRole = request.copyFromRoleCode() != null && !request.copyFromRoleCode().isBlank();
        boolean configuresPermissions = request.permissions() != null && !request.permissions().isEmpty();
        if (copiesExistingRole || configuresPermissions) {
            permissionService.require("role:config");
        }
        validateRoleCode(request.roleCode());
        if (roleRepository.findByTenantAndCode(principal.tenantCode(), request.roleCode()).isPresent()) {
            throw new BusinessException(3101, "角色编码已存在", HttpStatus.CONFLICT);
        }

        List<String> permissions = request.permissions() == null ? List.of() : request.permissions();
        DataScope dataScope = request.dataScope();
        if (copiesExistingRole) {
            RoleRecord copied = roleRepository.findByTenantAndCode(principal.tenantCode(), request.copyFromRoleCode())
                .orElseThrow(() -> new BusinessException(3102, "复制来源角色不存在", HttpStatus.NOT_FOUND));
            permissions = copied.permissions();
            dataScope = copied.dataScope();
        }
        validateConfigurablePermissions(permissions);
        validateActionScopes(permissions, dataScope);
        RoleRecord role = new RoleRecord(
            roleRepository.nextId(),
            principal.tenantCode(),
            request.roleCode(),
            request.roleName(),
            dataScope,
            permissions,
            false,
            true
        );
        RoleRecord saved = roleRepository.save(role);
        try {
            recordAudit(
                principal.tenantCode(),
                "ROLE_CREATE",
                saved.roleCode(),
                null,
                roleAuditState(saved)
            );
        } catch (RuntimeException exception) {
            restoreAfterAuditFailure(null, saved, exception);
            throw exception;
        }
        return saved.toResponse();
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public RoleResponse update(long roleId, RoleUpdateRequest request) {
        JwtUserPrincipal principal = permissionService.currentPrincipal();
        if (usesFixedTables()) {
            lockRoleTarget(principal.tenantCode());
            return updateInFixedTables(principal, roleId, request);
        }
        lockTargetTenant(principal.tenantCode());
        if (request.basicEdit()) throw new TenantLifecycleFenceException("角色基本资料写入来源不可核");
        if (!principal.permissions().contains("role:edit") && !principal.permissions().contains("role:config")) {
            permissionService.require("role:edit");
        }
        RoleRecord current = roleRepository.findById(roleId)
            .orElseThrow(() -> new BusinessException(3103, "角色不存在", HttpStatus.NOT_FOUND));
        ensureCurrentTenant(current.tenantCode());
        List<String> requestedPermissions = request.permissions() == null ? current.permissions() : request.permissions();
        boolean configurationChanged = current.dataScope() != request.dataScope()
            || !current.permissions().equals(requestedPermissions);
        if (configurationChanged) {
            validateConfigurablePermissions(requestedPermissions, current.permissions());
            validateActionScopes(requestedPermissions, request.dataScope());
        }
        if (!current.roleName().equals(request.roleName()) || current.dataScope() != request.dataScope()) {
            permissionService.require("role:edit");
        }
        if (!current.permissions().equals(requestedPermissions)) {
            permissionService.require("role:config");
        }
        RoleRecord updated = new RoleRecord(
            current.roleId(),
            current.tenantCode(),
            current.roleCode(),
            request.roleName(),
            request.dataScope(),
            requestedPermissions,
            current.preset(),
            current.enabled(),
            current.revision(),
            current.remark()
        );
        RoleRecord saved = roleRepository.save(updated);
        try {
            recordAudit(
                principal.tenantCode(),
                "ROLE_UPDATE",
                saved.roleCode(),
                roleAuditState(current),
                roleAuditState(saved)
            );
        } catch (RuntimeException exception) {
            restoreAfterAuditFailure(current, saved, exception);
            throw exception;
        }
        return saved.toResponse();
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void delete(long roleId) {
        JwtUserPrincipal principal = permissionService.currentPrincipal();
        if (usesFixedTables()) {
            lockRoleTarget(principal.tenantCode());
            deleteFromFixedTables(principal, roleId);
            return;
        }
        lockTargetTenant(principal.tenantCode());
        permissionService.require("role:delete");
        RoleRecord role = roleRepository.findById(roleId)
            .orElseThrow(() -> new BusinessException(3103, "角色不存在", HttpStatus.NOT_FOUND));
        ensureCurrentTenant(role.tenantCode());
        if (role.preset()) {
            throw new BusinessException(3104, "预置角色不可删除", HttpStatus.CONFLICT);
        }
        boolean used = userRepository.findByTenant(role.tenantCode()).stream()
            .anyMatch(user -> user.roleCodes().contains(role.roleCode()));
        if (used) {
            throw new BusinessException(3105, "该角色下还有用户，不可删除", HttpStatus.CONFLICT);
        }
        roleRepository.delete(roleId);
        try {
            recordAudit(
                principal.tenantCode(),
                "ROLE_DELETE",
                role.roleCode(),
                roleAuditState(role),
                "deleted=true"
            );
        } catch (RuntimeException exception) {
            restoreAfterAuditFailure(role, null, exception);
            throw exception;
        }
    }

    public RoleRecord roleOrThrow(String tenantCode, String roleCode) {
        return roleRepository.findByTenantAndCode(tenantCode, roleCode)
            .orElseThrow(() -> new BusinessException(3103, "角色不存在", HttpStatus.NOT_FOUND));
    }

    private boolean usesFixedTables() {
        return tenantRoleManagementMapper != null && tenantTableRouteService != null;
    }

    private RoleResponse createInFixedTables(JwtUserPrincipal principal, RoleCreateRequest request) {
        TenantTableRouteService.RoleManageScope scope = tenantTableRouteService.currentRoleManage(
            principal.tenantCode(), TenantTableRouteService.RoleManageAction.CREATE);
        try {
            scope.requireSourceSession(roleSessions);
            scope.requireAllActionScope();
            boolean copiesExistingRole = request.copyFromRoleCode() != null && !request.copyFromRoleCode().isBlank();
            var requestedFields = requestedFieldRules(request.fieldPermissions());
            boolean configuresPermissions = request.permissions() != null && !request.permissions().isEmpty()
                || !requestedFields.isEmpty();
            if (!copiesExistingRole && (Boolean.TRUE.equals(request.adjustCopy()) || request.expectedCopyRoleRevision() != null)) {
                throw new IllegalArgumentException("角色复制来源不一致");
            }
            if (copiesExistingRole || configuresPermissions) {
                scope.requireAllPermissionScope(TenantTableRouteService.RoleManagePermission.CONFIG);
            }
            validateRoleCode(request.roleCode());
            if (fixedRoleByCode(scope, request.roleCode()) != null) {
                throw new BusinessException(3101, "角色编码已存在", HttpStatus.CONFLICT);
            }

            List<String> permissions = request.permissions() == null ? List.of() : request.permissions();
            DataScope dataScope = request.dataScope();
            ManagedRoleCopySource copySource = null;
            java.util.LinkedHashMap<FieldKey, FieldRuleValue> copiedFields = new java.util.LinkedHashMap<>();
            if (copiesExistingRole) {
                if ("system_admin".equals(request.copyFromRoleCode())) {
                    throw new BusinessException(3106, "平台角色不能作为企业角色复制来源", HttpStatus.BAD_REQUEST);
                }
                RoleRecord copied = fixedRoleByCode(scope, request.copyFromRoleCode());
                if (copied == null) throw new BusinessException(3102, "复制来源角色不存在", HttpStatus.NOT_FOUND);
                if (copied.revision() == null || copied.revision() <= 0) {
                    throw new com.fms.tenant.TenantLifecycleFenceException("复制来源角色修订不可核");
                }
                if (request.expectedCopyRoleRevision() != null
                    && copied.revision() != parseExpectedRoleRevision(request.expectedCopyRoleRevision())) {
                    throw new BusinessException(4001, "复制来源角色已变化，请重新读取", HttpStatus.CONFLICT);
                }
                copySource = new ManagedRoleCopySource(copied.roleId(), copied.roleCode(), copied.revision());
                permissions = copied.permissions();
                dataScope = copied.dataScope();
                var sourceFields = lockFieldRules(scope, copied.roleId());
                for (var entry : sourceFields.entrySet()) {
                    if (!isConfigurableField(entry.getKey())) {
                        throw new com.fms.tenant.TenantLifecycleFenceException("复制来源字段权限不在已登记范围");
                    }
                    copiedFields.put(entry.getKey(), new FieldRuleValue(entry.getValue().level(), 1));
                }
                if (Boolean.TRUE.equals(request.adjustCopy())) {
                    if (request.expectedCopyRoleRevision() == null) throw new IllegalArgumentException("复制来源角色修订缺失");
                    permissions = request.permissions() == null ? List.of() : request.permissions();
                    dataScope = request.dataScope();
                }
            }
            for (var entry : requestedFields.entrySet()) {
                copiedFields.put(entry.getKey(), new FieldRuleValue(entry.getValue(), 1));
            }
            validateConfigurablePermissions(permissions);
            validateActionScopes(permissions, dataScope);
            if (hasBankAccountView(permissions)) copiedFields.putIfAbsent(BANK_ACCOUNT_FIELD, BANK_ACCOUNT_DEFAULT);
            RoleRecord role = new RoleRecord(0, principal.tenantCode(), request.roleCode(), request.roleName(),
                dataScope, permissions, false, true, null, request.remark());
            scope.requireAllActionScope();
            if (copiesExistingRole || configuresPermissions) {
                scope.requireAllPermissionScope(TenantTableRouteService.RoleManagePermission.CONFIG);
            }
            if (tenantBusinessAuditWriter == null) throw new IllegalStateException("身份管理审计写入器未配置");
            var audited = requireRoleAuditBeforeCommit(scope);
            if (tenantRoleManagementMapper.insert(scope, role.roleCode(), role.roleName(), role.dataScope(),
                encodePermissions(role.permissions()), role.preset(), role.enabled(), role.remark()) != 1) {
                throw new IllegalStateException("企业角色写入数量异常");
            }
            RoleRecord saved = fixedRoleByCode(scope, role.roleCode());
            RoleRecord expected = new RoleRecord(saved == null ? 0 : saved.roleId(), role.tenantCode(), role.roleCode(),
                role.roleName(), role.dataScope(), role.permissions(), role.preset(), role.enabled(), 1L, role.remark());
            if (saved == null || saved.roleId() <= 0 || !expected.equals(saved)) {
                throw new IllegalStateException("企业角色写入后读取不一致");
            }
            if (!copiedFields.isEmpty()) {
                writeFieldChanges(scope, saved.roleId(), java.util.Map.of(), copiedFields);
                if (!copiedFields.equals(lockFieldRules(scope, saved.roleId()))) {
                    throw new com.fms.tenant.TenantLifecycleFenceException("复制角色字段读回不一致");
                }
            }
            recordRoleWriteAudit(scope, new RoleCreateFacts(managementRoleState(saved),
                copiedFields.isEmpty() ? null : auditFieldRules(copiedFields), copySource));
            audited.set(true);
            return saved.toResponse();
        } finally {
            scope.close();
        }
    }

    /** 仅由本企业已核对实际角色写入结果的路径签发。 */
    public static final class RoleWriteAuditSource {
        private final ManagementAuditAppendScope scope;
        private final ManagementActionFacts facts;
        private final AuditEventIdentity identity;
        private final Thread owner = Thread.currentThread();
        private boolean claimed;

        private RoleWriteAuditSource(ManagementAuditAppendScope scope, ManagementActionFacts facts) {
            this.scope = scope;
            this.facts = facts;
            this.identity = switch (facts) {
                case RoleCreateFacts created -> new AuditEventIdentity("role.created.v1", Long.toString(created.after().roleId()), null);
                case RoleUpdateFacts updated -> new AuditEventIdentity("role.revision.v1",
                    updated.after().roleId() + "/" + Objects.requireNonNull(updated.after().revision()), null);
                case RoleDeleteFacts deleted -> new AuditEventIdentity("role.deleted.v1", Long.toString(deleted.before().roleId()), null);
                default -> throw new IllegalArgumentException("角色写入审计来源无效");
            };
        }

        public ManagementActionFacts facts() { return facts; }

        public AuditEventIdentity claim(ManagementAuditAppendScope supplied, TenantAuditEventRow row) {
            if (owner != Thread.currentThread() || scope != supplied || claimed || row == null) {
                throw new TenantLifecycleFenceException("角色写入审计来源已失效");
            }
            scope.checkCurrentAction();
            facts.requireScope(scope);
            if (!scope.getTenantCode().equals(row.tenantCode())
                || !scope.getOperatorUserId().equals(row.operatorUserId())
                || scope.isPlatformActor() || !"USER".equals(row.actorKind())
                || row.crossTenant() != 0 || row.sourceTenantCode() != null
                || !facts.moduleCode().equals(row.moduleCode()) || !facts.actionType().equals(row.actionType())
                || !facts.targetType().equals(row.targetType()) || !facts.targetCode().equals(row.targetCode())
                || !facts.changeSummary().equals(row.changeSummary())
                || !facts.beforeSnapshot().equals(row.beforeSnapshot()) || !facts.afterSnapshot().equals(row.afterSnapshot())) {
                throw new TenantLifecycleFenceException("角色写入审计来源与固定事件不一致");
            }
            claimed = true;
            return identity;
        }
    }

    private RoleResponse updateInFixedTables(JwtUserPrincipal principal, long roleId, RoleUpdateRequest request) {
        TenantTableRouteService.RoleManageScope scope = tenantTableRouteService.currentRoleManage(
            principal.tenantCode(), TenantTableRouteService.RoleManageAction.UPDATE);
        try {
            scope.requireSourceSession(roleSessions);
            boolean basicEdit = request.basicEdit();
            if (basicEdit) scope.requireAllPermissionScope(TenantTableRouteService.RoleManagePermission.EDIT);
            else scope.requireAnyAllUpdateScope();
            RoleRecord current = fixedRoleById(scope, roleId);
            if (current == null) throw new BusinessException(3103, "角色不存在", HttpStatus.NOT_FOUND);
            boolean statusOnly = request.enabled() != null && request.permissions() == null
                && request.fieldPermissions() == null && current.dataScope() == request.dataScope()
                && current.roleName().equals(request.roleName());
            if (statusOnly) scope.requireAllPermissionScope(TenantTableRouteService.RoleManagePermission.EDIT);
            long expected = parseExpectedRoleRevision(request.expectedRoleRevision());
            if (current.revision() == null || current.revision() <= 0) {
                throw new com.fms.tenant.TenantLifecycleFenceException("角色修订来源不可核");
            }
            if (current.revision() != expected) {
                throw new BusinessException(4001, "角色已变化，请重新读取", HttpStatus.CONFLICT);
            }
            if (basicEdit) return updateBasicInFixedTables(scope, current, request, expected);
            List<String> requestedPermissions = request.permissions() == null ? current.permissions() : request.permissions();
            if (request.permissions() != null && current.permissions() != null
                && current.permissions().size() == requestedPermissions.size()
                && new java.util.HashSet<>(current.permissions()).size() == current.permissions().size()
                && new java.util.HashSet<>(current.permissions()).equals(new java.util.HashSet<>(requestedPermissions))) {
                requestedPermissions = current.permissions();
            }
            boolean nextEnabled = request.enabled() == null ? current.enabled() : request.enabled();
            if (!current.roleName().equals(request.roleName()) || current.enabled() != nextEnabled) {
                scope.requireAllPermissionScope(TenantTableRouteService.RoleManagePermission.EDIT);
            }
            if (current.dataScope() != request.dataScope() || !Objects.equals(current.permissions(), requestedPermissions)) {
                scope.requireAllPermissionScope(TenantTableRouteService.RoleManagePermission.CONFIG);
            }
            var requestedFields = requestedFieldRules(request.fieldPermissions());
            boolean grantsBankAccountView = hasBankAccountView(requestedPermissions) && !hasBankAccountView(current.permissions());
            java.util.LinkedHashMap<FieldKey, FieldRuleValue> beforeFields = null;
            java.util.LinkedHashMap<FieldKey, FieldRuleValue> nextFields = null;
            if (!requestedFields.isEmpty() || grantsBankAccountView) {
                scope.requireAllPermissionScope(TenantTableRouteService.RoleManagePermission.CONFIG);
                beforeFields = lockFieldRules(scope, roleId);
                nextFields = new java.util.LinkedHashMap<>(beforeFields);
                for (var entry : requestedFields.entrySet()) {
                    var old = beforeFields.get(entry.getKey());
                    if (old == null) nextFields.put(entry.getKey(), new FieldRuleValue(entry.getValue(), 1));
                    else if (!old.level().equals(entry.getValue())) {
                        if (old.revision() == Long.MAX_VALUE) {
                            throw new com.fms.tenant.TenantLifecycleFenceException("角色字段修订不可核");
                        }
                        nextFields.put(entry.getKey(), new FieldRuleValue(entry.getValue(), old.revision() + 1));
                    }
                }
                if (grantsBankAccountView) nextFields.putIfAbsent(BANK_ACCOUNT_FIELD, BANK_ACCOUNT_DEFAULT);
            }
            boolean fieldsChanged = beforeFields != null && !beforeFields.equals(nextFields);
            boolean configurationChanged = current.dataScope() != request.dataScope()
                || !Objects.equals(current.permissions(), requestedPermissions) || fieldsChanged;
            if (configurationChanged || !current.enabled() && nextEnabled) {
                validateConfigurablePermissions(requestedPermissions, current.permissions());
                validateActionScopes(requestedPermissions, request.dataScope());
            }
            if (Objects.equals(current.roleName(), request.roleName()) && current.dataScope() == request.dataScope()
                && Objects.equals(current.permissions(), requestedPermissions) && current.enabled() == nextEnabled
                && !fieldsChanged) {
                if (statusOnly) scope.requireAllPermissionScope(TenantTableRouteService.RoleManagePermission.EDIT);
                else scope.requireAnyAllUpdateScope();
                return current.toResponse();
            }
            if (expected == Long.MAX_VALUE) throw new com.fms.tenant.TenantLifecycleFenceException("角色修订来源不可核");
            if (!current.roleName().equals(request.roleName()) || current.enabled() != nextEnabled) {
                scope.requireAllPermissionScope(TenantTableRouteService.RoleManagePermission.EDIT);
            }
            if (current.dataScope() != request.dataScope() || !Objects.equals(current.permissions(), requestedPermissions)
                || fieldsChanged) {
                scope.requireAllPermissionScope(TenantTableRouteService.RoleManagePermission.CONFIG);
            }
            RoleRecord updated = new RoleRecord(current.roleId(), current.tenantCode(), current.roleCode(),
                request.roleName(), request.dataScope(), requestedPermissions, current.preset(), nextEnabled,
                expected + 1, current.remark());
            var audited = requireRoleAuditBeforeCommit(scope);
            if (tenantRoleManagementMapper.update(scope, updated, encodePermissions(updated.permissions()), expected) != 1) {
                throw new com.fms.tenant.TenantLifecycleFenceException("角色更新未命中原修订");
            }
            if (fieldsChanged) {
                writeFieldChanges(scope, roleId, beforeFields, nextFields);
                if (!nextFields.equals(lockFieldRules(scope, roleId))) {
                    throw new com.fms.tenant.TenantLifecycleFenceException("角色字段更新后读取不一致");
                }
            }
            RoleRecord saved = fixedRoleById(scope, roleId);
            if (!updated.equals(saved)) throw new com.fms.tenant.TenantLifecycleFenceException("企业角色更新后读取不一致");
            recordRoleWriteAudit(scope, fieldsChanged
                ? new RoleUpdateFacts(managementRoleState(current), managementRoleState(saved),
                    auditFieldRules(beforeFields), auditFieldRules(nextFields))
                : new RoleUpdateFacts(managementRoleState(current), managementRoleState(saved)));
            audited.set(true);
            return saved.toResponse();
        } finally {
            scope.close();
        }
    }

    private RoleResponse updateBasicInFixedTables(TenantTableRouteService.RoleManageScope scope, RoleRecord current,
            RoleUpdateRequest request, long expectedRevision) {
        String remark = request.nextRemark(current.remark());
        scope.requireAllPermissionScope(TenantTableRouteService.RoleManagePermission.EDIT);
        if (current.roleName().equals(request.roleName()) && Objects.equals(current.remark(), remark)) {
            return current.toResponse();
        }
        if (expectedRevision == Long.MAX_VALUE) throw new TenantLifecycleFenceException("角色修订来源不可核");
        RoleRecord updated = new RoleRecord(current.roleId(), current.tenantCode(), current.roleCode(), request.roleName(),
            current.dataScope(), current.permissions(), current.preset(), current.enabled(), expectedRevision + 1, remark);
        var audited = requireRoleAuditBeforeCommit(scope);
        if (tenantRoleManagementMapper.updateBasic(scope, updated, expectedRevision) != 1) {
            throw new TenantLifecycleFenceException("角色更新未命中原修订");
        }
        RoleRecord saved = fixedRoleById(scope, current.roleId());
        if (!updated.equals(saved)) throw new TenantLifecycleFenceException("企业角色更新后读取不一致");
        recordRoleWriteAudit(scope, new RoleUpdateFacts(managementRoleState(current), managementRoleState(saved),
            null, null, !Objects.equals(current.remark(), saved.remark())));
        audited.set(true);
        return saved.toResponse();
    }

    private void writeFieldChanges(TenantTableRouteService.RoleManageScope scope, long roleId,
            java.util.Map<FieldKey, FieldRuleValue> before, java.util.Map<FieldKey, FieldRuleValue> after) {
        var mapper = roleSessions.getMapper(TenantRoleFieldPermissionWriteMapper.class);
        for (var entry : after.entrySet()) {
            var old = before.get(entry.getKey());
            var next = entry.getValue();
            if (Objects.equals(old, next)) continue;
            byte[] resource = entry.getKey().resource().getBytes(StandardCharsets.UTF_8);
            byte[] field = entry.getKey().field().getBytes(StandardCharsets.UTF_8);
            int affected = old == null
                ? mapper.createRule(scope, roleId, resource, field, next.level())
                : mapper.changeRule(scope, roleId, resource, field, old.level(), next.level(), old.revision());
            if (affected != 1) throw new com.fms.tenant.TenantLifecycleFenceException("角色字段更新未命中原修订");
        }
        scope.requireSourceSession(roleSessions);
    }

    private void deleteFromFixedTables(JwtUserPrincipal principal, long roleId) {
        TenantTableRouteService.RoleManageScope scope = tenantTableRouteService.currentRoleManage(
            principal.tenantCode(), TenantTableRouteService.RoleManageAction.DELETE);
        try {
            scope.requireSourceSession(roleSessions);
            scope.requireAllActionScope();
            RoleRecord candidate = singleFixedRole(scope, tenantRoleManagementMapper.findCandidateById(scope, roleId));
            if (candidate == null) throw new BusinessException(3103, "角色不存在", HttpStatus.NOT_FOUND);
            if (candidate.preset()) throw new BusinessException(3104, "预置角色不可删除", HttpStatus.CONFLICT);
            var references = tenantRoleManagementMapper.lockUserReferences(scope, candidate.roleCode());
            if (references == null || references.stream().anyMatch(Objects::isNull)
                || references.stream().map(TenantRoleManagementMapper.UserRoleReference::userId).distinct().count()
                    != references.size()) {
                throw new com.fms.tenant.TenantLifecycleFenceException("角色关联成员事实不可核");
            }
            if (!references.isEmpty()) {
                long removed = references.stream().filter(row -> row.deleted() == 1).count();
                long enabled = references.stream().filter(row -> row.deleted() == 0 && row.enabled() == 1).count();
                long disabled = references.size() - removed - enabled;
                throw new BusinessException(3105, "该角色仍有 " + references.size() + " 个成员引用（启用 " + enabled
                    + "，停用 " + disabled + "，已移除仍保留引用 " + removed + "），不可删除", HttpStatus.CONFLICT);
            }
            RoleRecord role = fixedRoleById(scope, roleId);
            if (!candidate.equals(role) || role.revision() == null || role.revision() <= 0) {
                throw new com.fms.tenant.TenantLifecycleFenceException("角色原修订或目标已变化");
            }
            var fields = lockFieldRules(scope, roleId);
            scope.requireAllActionScope();
            var audited = requireRoleAuditBeforeCommit(scope);
            int removedFields = roleSessions.getMapper(TenantRoleFieldPermissionWriteMapper.class).removeRules(scope, roleId);
            if (removedFields != fields.size() || !lockFieldRules(scope, roleId).isEmpty()) {
                throw new com.fms.tenant.TenantLifecycleFenceException("角色字段清理与原来源不一致");
            }
            if (tenantRoleManagementMapper.delete(scope, roleId, role.revision()) != 1
                || fixedRoleById(scope, roleId) != null) {
                throw new com.fms.tenant.TenantLifecycleFenceException("角色删除未命中原修订");
            }
            recordRoleWriteAudit(scope, new RoleDeleteFacts(managementRoleState(role), auditFieldRules(fields)));
            audited.set(true);
        } finally {
            scope.close();
        }
    }

    private RoleRecord fixedRoleById(TenantTableRouteService.RoleManageScope scope, long roleId) {
        List<TenantRoleManagementRow> matches = tenantRoleManagementMapper.findById(scope, roleId);
        return singleFixedRole(scope, matches);
    }

    private static long parseExpectedRoleRevision(String value) {
        if (value == null || !value.matches("[1-9][0-9]{0,18}")) {
            throw new IllegalArgumentException("角色修订参数无效");
        }
        try { return Long.parseLong(value); }
        catch (NumberFormatException invalid) { throw new IllegalArgumentException("角色修订参数无效"); }
    }

    private RoleRecord fixedRoleByCode(TenantTableRouteService.RoleManageScope scope, String roleCode) {
        byte[] encodedRoleCode = encodeRoleCode(roleCode);
        if (encodedRoleCode == null) return null;
        List<TenantRoleManagementRow> matches = tenantRoleManagementMapper.findByCode(scope, encodedRoleCode);
        return singleFixedRole(scope, matches);
    }

    private static byte[] encodeRoleCode(String roleCode) {
        if (roleCode == null) return null;
        try {
            ByteBuffer encoded = StandardCharsets.UTF_8.newEncoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .encode(CharBuffer.wrap(roleCode));
            byte[] bytes = new byte[encoded.remaining()];
            encoded.get(bytes);
            return bytes;
        } catch (CharacterCodingException invalid) {
            return null;
        }
    }

    private RoleRecord singleFixedRole(TenantTableRouteService.RoleManageScope scope,
        List<TenantRoleManagementRow> matches) {
        if (matches == null || matches.isEmpty()) return null;
        if (matches.size() != 1) throw new IllegalStateException("企业角色原始记录重复");
        return matches.get(0).toRecord(scope.getTenantCode());
    }

    private void createPresetIfMissing(String tenantCode, String roleCode, String roleName, DataScope dataScope, List<String> permissions) {
        if (roleRepository.findByTenantAndCode(tenantCode, roleCode).isPresent()) {
            return;
        }
        RoleRecord role = new RoleRecord(
            roleRepository.nextId(),
            tenantCode,
            roleCode,
            roleName,
            dataScope,
            permissions,
            true,
            true
        );
        RoleRecord saved = roleRepository.save(role);
        try {
            recordAudit(tenantCode, "ROLE_CREATE", saved.roleCode(), null, roleAuditState(saved));
        } catch (RuntimeException exception) {
            restoreAfterAuditFailure(null, saved, exception);
            throw exception;
        }
    }

    private void addPresetPermissions(String tenantCode, String roleCode, List<String> addedPermissions) {
        roleRepository.findByTenantAndCode(tenantCode, roleCode).ifPresent(role -> {
            List<String> merged = java.util.stream.Stream.concat(role.permissions().stream(), addedPermissions.stream())
                .distinct().toList();
            if (!merged.equals(role.permissions())) {
                RoleRecord updated = new RoleRecord(role.roleId(), role.tenantCode(), role.roleCode(), role.roleName(),
                    role.dataScope(), merged, role.preset(), role.enabled(), role.revision(), role.remark());
                RoleRecord saved = roleRepository.save(updated);
                try {
                    recordAudit(role.tenantCode(), "ROLE_UPDATE", saved.roleCode(), roleAuditState(role), roleAuditState(saved));
                } catch (RuntimeException exception) {
                    restoreAfterAuditFailure(role, saved, exception);
                    throw exception;
                }
            }
        });
    }

    private static List<PresetRole> presetRoleBases() {
        return List.of(
            new PresetRole("company_admin", "公司管理员", DataScope.ALL, List.of(
                "tenant:view", "user:view", "user:create", "user:edit", "user:delete", "user:status",
                "user:reset_password", "user:export", "role:view", "role:create", "role:edit", "role:delete", "role:config",
                "wecom:config", "wecom:sync", "balance:view", "balance:manage", "balance:import", "balance:export",
                "balance:seal", "period:view", "period:manage", "period:rule", "period:carry", "period:close",
                "subject:version_view", "subject:version_manage", "voucher:view", "voucher:create", "voucher:edit",
                "voucher:delete", "voucher:submit", "voucher:review", "voucher:post", "voucher:void", "voucher:import", "voucher:export",
                "report:view", "report:manage", "report:export", "report:print", "report:template_manage",
                "ledger:balance_view", "ledger:general_view", "ledger:detail_view", "ledger:journal_view", "ledger:auxiliary_view",
                "ledger:unposted.view", "ledger:voucher.drill", "ledger:export", "ledger:print", "report:trial_view",
                "report:trial_export", "report:trial_print", "report:formal_view", "report:formal_generate",
                "report:formal_review", "report:formal_lock", "report:formal_unlock", "report:formal_void",
                "report:formal_import", "report:trace_view", "report:cashflow_manual", "report:template_view",
                "report:template_copy", "report:template_edit", "report:template_import", "report:template_export",
                "report:template_print", "report:template_enable", "report:template_disable", "report:template_delete",
                "report:template_version_view", "report:rule_view", "report:rule_edit", "report:rule_status",
                "print_template:view", "print_template:manage", "print_template:use", "asset:view", "asset:manage",
                "asset:import", "asset:export", "fund:view", "fund:manage", "fund_reconciliation:manage", "audit:view",
                "audit:export", "external:manage", "external:mapping:manage", "external:code_mapping:manage",
                "external:log:view"
            )),
            new PresetRole("finance_manager", "财务主管", DataScope.ALL, List.of(
                "external:manage", "external:mapping:manage", "external:code_mapping:manage", "external:log:view",
                "external:rule:edit", "external:rule:publish", "external:document:view", "external:exception:handle",
                "external:log:export"
            )),
            new PresetRole("finance_staff", "财务人员", DataScope.ALL, List.of(
                "external:rule:edit", "external:code_mapping:manage", "external:document:view", "external:log:view"
            )),
            new PresetRole("viewer", "查看者", DataScope.ALL, List.of()),
            new PresetRole("employee", "企业员工", DataScope.SELF, List.of("notification:view"))
        );
    }

    private static List<PresetPermissionAddition> presetPermissionAdditions() {
        return List.of(
            new PresetPermissionAddition("company_admin", List.of(
                "tenant:initialize_manual", "tenant:initialize_retry", "tenant:initialize_view",
                "subject:view", "subject:create", "subject:edit", "subject:delete", "subject:status", "subject:import",
                "subject:export", "subject:auxiliary_manage", "auxiliary:view", "auxiliary:status", "auxiliary:custom_name_edit",
                "auxiliary:group_setting", "auxiliary:usage_view", "auxiliary_group:create", "auxiliary_group:edit",
                "auxiliary_group:delete", "auxiliary_value:view", "auxiliary_value:create", "auxiliary_value:edit",
                "auxiliary_value:delete", "auxiliary_value:status", "auxiliary_value:import", "auxiliary_value:export",
                "auxiliary_rule:view", "auxiliary_rule:create", "auxiliary_rule:edit", "auxiliary_rule:delete",
                "auxiliary_rule:status", "auxiliary_rule:copy", "auxiliary_rule:validate", "auxiliary_rule_template:view",
                "auxiliary_rule_template:apply", "voucher:print", "period:carry_forward", "notification:view", "print:batch",
                "ledger:unposted.view",
                "ledger:voucher.drill", "ledger:export", "ledger:print", "report:trial_view", "report:trial_export",
                "report:trial_print", "report:formal_view", "report:formal_generate", "report:formal_review",
                "report:formal_lock", "report:formal_unlock", "report:formal_void", "report:formal_import",
                "report:formal_export", "report:formal_print", "report:trace_view", "report:cashflow_manual",
                "report:template_view", "report:template_create", "report:template_copy", "report:template_edit",
                "report:template_import", "report:template_export", "report:template_print", "report:template_enable",
                "report:template_disable", "report:template_delete", "report:template_version_view", "report:rule_view",
                "report:rule_edit", "report:rule_status", "asset:view", "asset:manage",
                "asset:depreciate", "asset:dispose", "asset:inventory", "asset:report:view", "asset:import", "asset:export",
                "asset_category:view", "asset_category:manage", "asset_depreciation:view", "asset_depreciation:rule:manage",
                "asset_depreciation:execute", "asset_depreciation:adjust", FundAccountFieldCatalog.READ_ACTION,
                "bank_account:manage",
                "settlement:view", "settlement:manage", "fund_flow:view", "fund_flow:manage", "fund_flow:voucher",
                "fund_flow:auto_voucher:execute", "fund_flow:voucher_link", "fund_voucher_rule:view",
                "fund_voucher_rule:manage", "fund_reconciliation:manage", "fund:import", "fund:export", "cross:manage",
                "cross:assign", "audit:view", "audit:export", "external:manage", "external:mapping:manage",
                "external:code_mapping:manage", "external:log:view", "external:credential:manage",
                "external:rule:edit", "external:rule:publish", "external:document:view", "external:exception:handle",
                "external:log:export"
            )),
            new PresetPermissionAddition("finance_manager", List.of(
                "tenant:initialize_manual", "tenant:initialize_retry", "tenant:initialize_view", "subject:view", "subject:create",
                "subject:edit", "subject:delete", "subject:status", "subject:import", "subject:export", "subject:version_view",
                "subject:version_manage", "subject:auxiliary_manage", "auxiliary:view", "auxiliary:status",
                "auxiliary:custom_name_edit", "auxiliary:group_setting", "auxiliary:usage_view", "auxiliary_group:create",
                "auxiliary_group:edit", "auxiliary_group:delete", "auxiliary_value:view", "auxiliary_value:create",
                "auxiliary_value:edit", "auxiliary_value:delete", "auxiliary_value:status", "auxiliary_value:import",
                "auxiliary_value:export", "auxiliary_rule:view", "auxiliary_rule:create", "auxiliary_rule:edit",
                "auxiliary_rule:delete", "auxiliary_rule:status", "auxiliary_rule:copy", "auxiliary_rule:validate",
                "auxiliary_rule_template:view", "auxiliary_rule_template:apply", "balance:view", "balance:manage",
                "balance:import", "balance:export", "balance:seal", "voucher:view", "voucher:create", "voucher:edit",
                "voucher:delete", "voucher:submit", "voucher:review", "voucher:post", "voucher:import", "voucher:export", "voucher:print",
                "period:view", "period:close", "period:carry_forward", "period:manage", "report:view", "report:export",
                "report:print", "report:review", "report:adjust", "report:template_manage", "asset:view", "asset:manage",
                "asset:depreciate", "asset:import", "asset:export", "fund:view", "fund:manage", "fund:import", "fund:export",
                "fund:reconcile", "notification:view", "print_template:view", "print_template:manage", "print_template:use", "print:batch",
                "external:manage", "external:mapping:manage", "external:code_mapping:manage", "external:log:view",
                "external:rule:edit", "external:rule:publish", "external:document:view", "external:exception:handle",
                "external:log:export"
            )),
            new PresetPermissionAddition("finance_staff", List.of(
                "subject:view", "subject:export", "subject:version_view", "auxiliary:view", "auxiliary:usage_view",
                "auxiliary_value:view", "auxiliary_value:export", "auxiliary_rule:view", "auxiliary_rule_template:view",
                "balance:view", "balance:export", "voucher:view", "voucher:create", "voucher:edit", "voucher:delete",
                "voucher:submit", "voucher:review", "voucher:import", "voucher:export", "voucher:print", "period:view", "report:view",
                "report:export", "report:print", "asset:view", "asset:manage", "asset:import", "asset:export",
                "fund:view", "fund:import", "fund:export", "notification:view", "print_template:view", "print_template:use", "print:batch"
            )),
            new PresetPermissionAddition("viewer", List.of(
                "subject:view", "auxiliary:view", "auxiliary_value:view", "auxiliary_rule:view",
                "auxiliary_rule_template:view", "voucher:view", "report:view", "notification:view"
            ))
        );
    }

    private static List<String> presetPermissions(PresetRole role) {
        List<String> additional = presetPermissionAdditions().stream()
            .filter(addition -> addition.roleCode().equals(role.code()))
            .findFirst()
            .map(PresetPermissionAddition::permissions)
            .orElseGet(List::of);
        return java.util.stream.Stream.concat(role.permissions().stream(), additional.stream()).distinct().toList();
    }

    private static String encodePermissions(List<String> permissions) {
        if (permissions == null) return null;
        try {
            return JSON.writeValueAsString(permissions);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("企业预置角色权限序列化失败", exception);
        }
    }

    private record PresetRole(String code, String name, DataScope dataScope, List<String> permissions) {}
    private record PresetPermissionAddition(String roleCode, List<String> permissions) {}

    private void lockTargetTenant(String tenantCode) {
        if (lifecycleWriteGuard != null) {
            lifecycleWriteGuard.lockForEnabledTenant(tenantCode);
        }
    }

    private void lockRoleTarget(String tenantCode) {
        if (lifecycleWriteGuard == null || roleSessions == null
            || roleSessions.getSqlSessionFactory().getConfiguration().getEnvironment() == null) {
            throw new com.fms.tenant.TenantLifecycleFenceException("角色管理主事务不可核");
        }
        var source = roleSessions.getSqlSessionFactory().getConfiguration().getEnvironment().getDataSource();
        lifecycleWriteGuard.lockForExclusiveEnabledTenant(tenantCode, source, roleSessions);
    }

    private void recordAudit(String tenantCode, String action, String targetCode, Object before, Object after) {
        if (auditService != null) {
            auditService.record(tenantCode, action, "ROLE", targetCode, before, after);
        }
    }

    private void recordRoleWriteAudit(TenantTableRouteService.RoleManageScope scope,
        ManagementActionFacts facts) {
        if (tenantBusinessAuditWriter == null) throw new IllegalStateException("身份管理审计写入器未配置");
        var auditScope = tenantTableRouteService.currentManagementAuditAppend(scope);
        tenantBusinessAuditWriter.beginRoleWrite(auditScope, new RoleWriteAuditSource(auditScope, facts)).appendSuccess();
    }

    private java.util.concurrent.atomic.AtomicBoolean requireRoleAuditBeforeCommit(
            TenantTableRouteService.RoleManageScope scope) {
        scope.requireSourceSession(roleSessions);
        var source = roleSessions.getSqlSessionFactory().getConfiguration().getEnvironment().getDataSource();
        Object resource = org.springframework.transaction.support.TransactionSynchronizationManager.getResource(source);
        if (!(resource instanceof org.springframework.jdbc.datasource.ConnectionHolder holder)
            || holder.getConnection() != roleSessions.getConnection()) {
            throw new com.fms.tenant.TenantLifecycleFenceException("角色原事务不可核");
        }
        var connection = holder.getConnection();
        var physical = org.springframework.jdbc.datasource.DataSourceUtils.getTargetConnection(connection);
        Thread owner = Thread.currentThread();
        var completed = new java.util.concurrent.atomic.AtomicBoolean();
        org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
            new org.springframework.transaction.support.TransactionSynchronization() {
                private boolean suspended;
                @Override public void suspend() { suspended = true; }
                @Override public void beforeCommit(boolean readOnly) {
                    if (readOnly || suspended || !completed.get() || owner != Thread.currentThread()
                        || org.springframework.transaction.support.TransactionSynchronizationManager.getResource(source) != holder
                        || holder.getConnection() != connection
                        || org.springframework.jdbc.datasource.DataSourceUtils.getTargetConnection(connection) != physical) {
                        throw new com.fms.tenant.TenantLifecycleFenceException("角色成功审计尚未完成");
                    }
                }
            });
        return completed;
    }

    private static ManagedRoleState managementRoleState(RoleRecord role) {
        return new ManagedRoleState(role.roleId(), role.roleCode(), role.roleName(), role.dataScope().name(),
            role.permissions(), role.preset(), role.enabled(), role.revision(), role.remark() != null);
    }

    private String roleAuditState(RoleRecord role) {
        return "roleId=" + role.roleId()
            + ";roleCode=" + role.roleCode()
            + ";roleName=" + role.roleName()
            + ";dataScope=" + role.dataScope()
            + ";permissions=" + role.permissions()
            + ";preset=" + role.preset()
            + ";enabled=" + role.enabled()
            + ";remarkPresent=" + (role.remark() != null);
    }

    private void restoreAfterAuditFailure(RoleRecord original, RoleRecord saved, RuntimeException auditFailure) {
        try {
            if (original == null) {
                roleRepository.delete(saved.roleId());
            } else if (saved == null) {
                roleRepository.save(original);
            } else {
                roleRepository.save(original);
            }
        } catch (RuntimeException restoreFailure) {
            auditFailure.addSuppressed(restoreFailure);
        }
    }

    private void ensureCurrentTenant(String tenantCode) {
        if (!permissionService.currentPrincipal().tenantCode().equals(tenantCode)) {
            throw new BusinessException(3001, "无操作权限", HttpStatus.FORBIDDEN);
        }
    }

    private void validateRoleCode(String roleCode) {
        if (roleCode == null || "system_admin".equals(roleCode) || !roleCode.matches("^[a-z_]{1,64}$")) {
            throw new BusinessException(3106, "角色编码只允许小写字母和下划线", HttpStatus.BAD_REQUEST);
        }
    }

    private void validateConfigurablePermissions(List<String> permissions) {
        validateConfigurablePermissions(permissions, List.of());
    }

    private void validateActionScopes(List<String> permissions, DataScope dataScope) {
        if (dataScope == null || permissions.stream().anyMatch(action -> !RoleActionCatalog.supportsScope(action, dataScope))) {
            throw new BusinessException(3107, "所选操作不支持当前数据范围", HttpStatus.BAD_REQUEST);
        }
    }

    private void validateConfigurablePermissions(List<String> permissions, List<String> before) {
        if (permissions == null || before == null) throw new IllegalArgumentException("角色动作列表无效");
        var seen = new java.util.HashSet<String>();
        for (String permission : permissions) {
            if (permission == null || !seen.add(permission) || DYNAMIC_CROSS_TENANT_PERMISSIONS.contains(permission)
                || !(RoleActionCatalog.configurable(permission)
                    || RoleActionCatalog.retainOnly(permission) && before.contains(permission))) {
                throw new BusinessException(3107, "存在未登记或不可配置的企业动作", HttpStatus.BAD_REQUEST);
            }
        }
    }
}
