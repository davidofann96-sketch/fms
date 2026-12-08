package com.fms.auxiliary;

import com.fms.auth.CurrentTenantEffectivePermissionsReader.ActionGrant;
import com.fms.common.exception.BusinessException;
import com.fms.security.PermissionService;
import com.fms.subject.AccountingSubjectMapper;
import com.fms.subject.AccountingSubjectMapper.AuxiliaryTemplateLineage;
import com.fms.subject.AccountingSubjectVersionMapper;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantQueryModels.InitializationComponent;
import com.fms.tenant.TenantService;
import com.fms.tenant.TenantTableRouteService;
import com.fms.tenant.TenantTableRouteService.ExternalAuxiliaryValueReadScope;
import com.fms.tenant.TenantTableRouteService.ExternalVoucherWriteScope;
import com.fms.tenant.TenantTableRouteService.InitializationWriteScope;
import com.fms.tenant.TenantTransactionWriteLock;
import com.fms.external.ExternalDocumentCommandService.AuxiliaryLookupTarget;
import java.sql.Connection;
import javax.sql.DataSource;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/** 固定辅助管理动作的最窄 SQL 能力；不接受调用方提供表名或权限名。 */
@Service
public class AuxiliaryManagementAccessService {
    private static final int SUBJECT_LINEAGE_BATCH_SIZE = 256;
    private final TenantTableRouteService routes;
    private final PermissionService permissions;
    private final TenantTransactionWriteLock transactionWriteLock;
    private final AccountingSubjectVersionMapper subjectVersionMapper;
    private final AccountingSubjectMapper subjectMapper;

    @Autowired
    public AuxiliaryManagementAccessService(TenantTableRouteService routes, PermissionService permissions,
        TenantTransactionWriteLock transactionWriteLock, AccountingSubjectVersionMapper subjectVersionMapper,
        AccountingSubjectMapper subjectMapper) {
        this.routes = routes;
        this.permissions = permissions;
        this.transactionWriteLock = transactionWriteLock;
        this.subjectVersionMapper = subjectVersionMapper;
        this.subjectMapper = subjectMapper;
    }

    AuxiliaryManagementAccessService(TenantTableRouteService routes, PermissionService permissions,
        TenantTransactionWriteLock transactionWriteLock) {
        this(routes, permissions, transactionWriteLock, null, null);
    }

    public Access forTypeList() { return openRead(Action.TYPE_VIEW); }
    public Access forValueList() { return requireCurrentHomePermission(openRead(Action.VALUE_VIEW)); }
    Access forValueUsage() {
        Access access = openRead(Action.VALUE_USAGE);
        try {
            String tenantCode = access.getTenantCode();
            var facts = permissions.currentHomeFacts(tenantCode);
            access.verifyCurrent();
            if (facts == null || !tenantCode.equals(facts.homeTenantCode())
                || !Long.valueOf(permissions.currentPrincipal().userId()).equals(facts.userId())) {
                throw new TenantLifecycleFenceException("辅助值使用情况主体不可核实");
            }
            for (String required : List.of(Action.VALUE_VIEW.permission, Action.VALUE_USAGE.permission)) {
                if (facts.forAction(required).filter(grant -> grant.dataScope() == com.fms.role.DataScope.ALL).isEmpty()) {
                    permissions.denyCurrentHomeAction(tenantCode, required);
                }
            }
            return access;
        } catch (RuntimeException | Error failure) {
            access.close();
            throw failure;
        }
    }
    public Access forValueExport() { return requireCurrentHomePermission(openRead(Action.VALUE_EXPORT)); }
    public Access forRuleList() { return requireCurrentHomePermission(openRead(Action.RULE_VIEW)); }
    public Access forRuleValidation() { return requireCurrentHomePermission(openRead(Action.RULE_VALIDATE)); }
    void requireCurrentSupplementValidation(String tenantCode) {
        permissions.requireCurrentHomeAction(Action.RULE_VALIDATE.permission, tenantCode);
    }
    public Access forExternalMappingLookup() { return openRead(Action.EXTERNAL_MAPPING_LOOKUP); }
    Access forExternalDocumentLookup(ExternalVoucherWriteScope parent) {
        ExternalAuxiliaryValueReadScope scope = routes.currentExternalDocumentAuxiliaryValueRead(parent);
        return new Access(scope.getTenantCode(), Action.EXTERNAL_DOCUMENT_LOOKUP, null, null, null,
            permissions, scope, null);
    }
    public Access forExternalSuggestionRecheck(AuxiliaryLookupTarget target) {
        ExternalAuxiliaryValueReadScope scope = routes.currentExternalDocumentAuxiliaryValueRead(target);
        return new Access(scope.getTenantCode(), Action.EXTERNAL_SUGGESTION_RECHECK, null, null, null,
            permissions, scope, null);
    }
    public Access forTypeStatusResponse() { return openRead(Action.TYPE_STATUS); }
    public Access forTypeCustomNameResponse() { return openRead(Action.TYPE_CUSTOM_NAME); }
    public Access forTypeGroupSettingResponse() { return openRead(Action.TYPE_GROUP_SETTING); }

    public Access forGroupCreate() { return requireCurrentHomePermission(openWrite(Action.GROUP_CREATE)); }
    public Access forGroupRename() { return requireCurrentHomePermission(openWrite(Action.GROUP_RENAME)); }
    public Access forGroupDelete() { return requireCurrentHomePermission(openWrite(Action.GROUP_DELETE)); }
    public Access forValueCreate() { return requireCurrentHomePermission(openWrite(Action.VALUE_CREATE)); }
    public Access forValueEdit() { return requireCurrentHomePermission(openWrite(Action.VALUE_EDIT)); }
    public Access forValueStatus() { return requireCurrentHomePermission(openWrite(Action.VALUE_STATUS)); }
    public Access forValueDelete() { return requireCurrentHomePermission(openWrite(Action.VALUE_DELETE)); }
    public Access forValueImport() { return openWrite(Action.VALUE_IMPORT); }
    Access forRuleTemplateList() { return requireCurrentHomePermission(openRead(Action.RULE_TEMPLATE_VIEW)); }
    Access forRuleTemplatePreview() {
        Access access = requireCurrentHomePermission(openRead(Action.RULE_TEMPLATE_PREVIEW));
        try {
            String tenantCode = access.getTenantCode();
            var grant = permissions.currentHomeFacts(tenantCode).forAction(Action.RULE_TEMPLATE_PREVIEW.permission);
            if (grant.filter(value -> value.dataScope() == com.fms.role.DataScope.ALL).isEmpty()) {
                permissions.denyCurrentHomeAction(tenantCode, Action.RULE_TEMPLATE_PREVIEW.permission);
            }
            return access;
        } catch (RuntimeException | Error failure) {
            access.close();
            throw failure;
        }
    }
    public Access forRuleApply() { return requireCurrentHomePermission(openWrite(Action.RULE_APPLY)); }
    Access forRuleCreate() { return requireCurrentHomePermission(openWrite(Action.RULE_CREATE)); }
    Access forRuleEdit() { return requireCurrentHomePermission(openWrite(Action.RULE_EDIT)); }
    Access forRuleCopy() { return requireCurrentHomePermission(openWrite(Action.RULE_COPY)); }
    public Access forRuleStatus() { return openWrite(Action.RULE_STATUS); }
    public Access forRuleDelete() { return openWrite(Action.RULE_DELETE); }

    /** 删除辅助值时，读取与本次删除目标绑定的当前外部映射持久事实。 */
    public ReferenceAccess forExternalMappingReference(Access access, long valueId, String dimCode) {
        if (access == null) throw new TenantLifecycleFenceException("外部映射引用缺少辅助值能力");
        return access.referenceForValue(valueId, dimCode);
    }

    List<AccountingSubjectMapper.AuxiliarySubjectFact> findRuleListScopeSubjects(Access access, String versionCode) {
        if (access == null || subjectMapper == null || versionCode == null || versionCode.isBlank()) {
            throw new TenantLifecycleFenceException("辅助规则列表科目范围读取未接线");
        }
        access.recheckRuleList();
        return subjectMapper.findAuxiliaryVersionSubjects(access, versionCode);
    }

    /** 仅在同一个RULE原动作下解析真实版本、年度关系、既有事件和科目事实。 */
    TrustedAuxiliaryRuleBinding resolveAuxiliaryRuleBinding(Access access, String versionCode) {
        if (access == null || !access.permitsRuleBinding()) {
            throw new TenantLifecycleFenceException("辅助规则版本绑定缺少原动作能力");
        }
        if (subjectVersionMapper == null || subjectMapper == null) {
            throw new TenantLifecycleFenceException("辅助规则版本固定读取依赖缺失");
        }
        if (versionCode == null || versionCode.isBlank()) {
            throw new TenantLifecycleFenceException("辅助规则版本编码无效");
        }

        AccountingSubjectVersionMapper.AuxiliaryVersionFact version =
            subjectVersionMapper.findAuxiliaryVersion(access, versionCode);
        if (version == null || !versionCode.equals(version.versionCode()) || version.originYear() <= 0) {
            throw new TenantLifecycleFenceException("辅助规则真实逻辑版本身份无法核实");
        }
        List<AccountingSubjectVersionMapper.AuxiliaryYearVersionFact> yearVersions =
            subjectVersionMapper.findAuxiliaryYearVersions(access, versionCode);
        List<AccountingSubjectVersionMapper.AuxiliaryYearEventFact> yearEvents =
            subjectVersionMapper.findAuxiliaryYearEvents(access, versionCode);
        List<AccountingSubjectMapper.AuxiliarySubjectFact> subjects =
            subjectMapper.findAuxiliaryVersionSubjects(access, versionCode);
        if (yearVersions == null || yearEvents == null || subjects == null) {
            throw new TenantLifecycleFenceException("辅助规则版本年度绑定事实缺失");
        }

        Set<Integer> years = new HashSet<>();
        for (AccountingSubjectVersionMapper.AuxiliaryYearVersionFact relation : yearVersions) {
            if (relation == null || relation.year() <= 0 || !versionCode.equals(relation.versionCode())
                || !("启用".equals(relation.status()) || "停用".equals(relation.status()))
                || ("启用".equals(relation.status()) && !Integer.valueOf(relation.year()).equals(relation.activeYear()))
                || ("停用".equals(relation.status()) && relation.activeYear() != null)
                || !years.add(relation.year())) {
                throw new TenantLifecycleFenceException("辅助规则年度关系事实无效或重复");
            }
        }
        List<AccountingSubjectVersionMapper.AuxiliaryYearEventFact> validatedEvents = new ArrayList<>();
        for (AccountingSubjectVersionMapper.AuxiliaryYearEventFact event : yearEvents) {
            if (event == null || event.year() <= 0 || !versionCode.equals(event.versionCode())
                || event.actionCode() == null || event.actionCode().isBlank()) {
                throw new TenantLifecycleFenceException("辅助规则年度历史事件事实无效");
            }
            validatedEvents.add(event);
        }
        List<AccountingSubjectMapper.AuxiliarySubjectFact> validatedSubjects = new ArrayList<>();
        Set<String> subjectKeys = new HashSet<>();
        for (AccountingSubjectMapper.AuxiliarySubjectFact subject : subjects) {
            if (subject == null || subject.year() <= 0 || !versionCode.equals(subject.versionCode())
                || subject.subjectCode() == null || subject.subjectCode().isBlank()
                || subject.subjectName() == null || subject.subjectName().isBlank()
                || subject.category() == null || subject.category().isBlank()
                || !years.contains(subject.year())
                || !subjectKeys.add(subject.year() + "\u0000" + subject.subjectCode())) {
                throw new TenantLifecycleFenceException("辅助规则科目版本事实无效或重复");
            }
            validatedSubjects.add(subject);
        }
        return new TrustedAuxiliaryRuleBinding(access, versionCode, version.originYear(), yearVersions,
            validatedEvents, validatedSubjects);
    }

    /** 原复制动作只接受04持久化的一对一继承链，沿链逐边核实来源行及实际修订。 */
    boolean verifiesGroupCopy(Access access, int sourceYear, String sourceVersion, int targetYear, String targetVersion,
        Set<Long> members) {
        if (access == null || access.action != Action.RULE_COPY || access.writeRoute == null
            || !access.claimedOperations.isEmpty() || subjectMapper == null) {
            throw new TenantLifecycleFenceException("科目组复制缺少原动作承接读取能力");
        }
        access.verifyCurrent();
        if (sourceYear <= 0 || targetYear <= sourceYear || sourceVersion == null || sourceVersion.isBlank()
            || targetVersion == null || targetVersion.isBlank() || sourceVersion.equals(targetVersion)
            || members == null || members.size() < 2 || members.stream().anyMatch(id -> !positiveIdentity(id))) return false;

        var source = readGroupCopyLineage(members, AuxiliaryTemplateLineage::stableSubjectId,
            ids -> subjectMapper.findAuxiliaryGroupCopyLineage(access, sourceYear, sourceVersion, ids));
        var target = readGroupCopyLineage(members, AuxiliaryTemplateLineage::stableSubjectId,
            ids -> subjectMapper.findAuxiliaryGroupCopyLineage(access, targetYear, targetVersion, ids));
        if (source == null || target == null
            || source.values().stream().anyMatch(row -> row.year() != sourceYear || !sourceVersion.equals(row.versionCode()))
            || target.values().stream().anyMatch(row -> row.year() != targetYear || !targetVersion.equals(row.versionCode()))) {
            return false;
        }

        var frontier = new ArrayList<>(target.values());
        var visited = new HashSet<Long>();
        while (!frontier.isEmpty()) {
            var wantedParents = new HashSet<Long>();
            var children = new ArrayList<AuxiliaryTemplateLineage>();
            for (var child : frontier) {
                var selectedSource = source.get(child.stableSubjectId());
                if (child.subjectId().equals(selectedSource.subjectId())) {
                    if (!child.equals(selectedSource)) return false;
                    continue;
                }
                if (!visited.add(child.subjectId()) || !positiveIdentity(child.inheritedFromSubjectId())
                    || !positiveIdentity(child.inheritedFromRevision()) || !wantedParents.add(child.inheritedFromSubjectId())) {
                    return false;
                }
                children.add(child);
            }
            var parents = readGroupCopyLineage(wantedParents, AuxiliaryTemplateLineage::subjectId,
                ids -> subjectMapper.findAuxiliaryTemplateParents(access, ids));
            if (parents == null) return false;
            frontier.clear();
            for (var child : children) {
                var parent = parents.get(child.inheritedFromSubjectId());
                if (!child.stableSubjectId().equals(parent.stableSubjectId()) || parent.year() < sourceYear
                    || parent.year() > child.year() || !child.inheritedFromRevision().equals(parent.contentRevision())) {
                    return false;
                }
                frontier.add(parent);
            }
        }
        access.verifyCurrent();
        return true;
    }

    private static Map<Long, AuxiliaryTemplateLineage> readGroupCopyLineage(Set<Long> expected,
        Function<AuxiliaryTemplateLineage, Long> key, Function<List<Long>, List<AuxiliaryTemplateLineage>> query) {
        var ids = expected.stream().sorted().toList();
        var result = new HashMap<Long, AuxiliaryTemplateLineage>();
        var rowIds = new HashSet<Long>();
        for (int offset = 0; offset < ids.size(); offset += SUBJECT_LINEAGE_BATCH_SIZE) {
            var batch = ids.subList(offset, Math.min(offset + SUBJECT_LINEAGE_BATCH_SIZE, ids.size()));
            var rows = query.apply(batch);
            if (rows == null) return null;
            for (var row : rows) {
                if (row == null || !positiveIdentity(row.subjectId()) || !positiveIdentity(row.stableSubjectId())
                    || !positiveIdentity(row.contentRevision()) || row.year() <= 0 || row.versionCode() == null
                    || row.versionCode().isBlank() || !batch.contains(key.apply(row)) || !rowIds.add(row.subjectId())
                    || result.putIfAbsent(key.apply(row), row) != null) return null;
            }
        }
        return result.keySet().equals(expected) ? result : null;
    }

    private static boolean positiveIdentity(Long value) {
        return value != null && value > 0;
    }

    public Access forManualInitialization(String requestedTenantCode) {
        return openWrite(Action.MANUAL_INITIALIZE, requestedTenantCode);
    }

    /** 仅从01签发的重试能力派生，逐条SQL复核当前本企权限和单组件范围。 */
    Access forRetryInitialization(InitializationWriteScope parent) {
        if (parent == null || !parent.isRetry()) {
            throw new TenantLifecycleFenceException("企业辅助类型重试能力缺失");
        }
        parent.requireInitializationComponentAccess(InitializationComponent.AUXILIARY_TYPES);
        return openWrite(Action.RETRY_INITIALIZE, parent.getTenantCode(), parent);
    }

    /** 只由企业创建流程持有的不可伪造上下文派生；只读写辅助类型预置行。 */
    public Access forProvisioning(TenantService.ProvisioningContext context) {
        if (context == null) throw new TenantLifecycleFenceException("企业创建能力缺失");
        String tenantCode = context.tenantCode();
        context.requireTenantCode(tenantCode);
        context.getTenantId();
        return new Access(tenantCode, Action.PROVISIONING, null, null, context, permissions, null, null);
    }

    private Access openRead(Action action) {
        TenantTableRouteService.Route route = routes.currentView();
        String tenantCode = route.getTenantCode();
        requireHomeTenant(tenantCode);
        permissions.require(action.permission);
        return new Access(tenantCode, action, route, null, null, permissions, null, null);
    }

    private Access requireCurrentHomePermission(Access access) {
        try {
            permissions.requireCurrentHomeAction(access.action.permission, access.getTenantCode());
            return access;
        } catch (RuntimeException | Error failure) {
            access.close();
            throw failure;
        }
    }

    private Access openWrite(Action action) {
        return openWrite(action, null);
    }

    private Access openWrite(Action action, String requestedTenantCode) {
        return openWrite(action, requestedTenantCode, null);
    }

    private Access openWrite(Action action, String requestedTenantCode, InitializationWriteScope initializationParent) {
        TenantTableRouteService.BusinessWriteRoute core = routes.currentExclusiveWrite();
        String tenantCode = core.getTenantCode();
        if (requestedTenantCode != null && !tenantCode.equals(requestedTenantCode)) {
            throw new TenantLifecycleFenceException("辅助管理目标与可信本企业不一致");
        }
        transactionWriteLock.lock(tenantCode);
        requireHomeTenant(tenantCode);
        if (initializationParent == null) permissions.require(action.permission);
        return new Access(tenantCode, action, null, core, null, permissions, null, initializationParent);
    }

    private void requireHomeTenant(String tenantCode) {
        var principal = permissions.currentPrincipal();
        if (tenantCode == null || principal.isCrossTenant()
            || !tenantCode.equals(principal.tenantCode())
            || !tenantCode.equals(principal.homeTenantCode())) {
            throw new BusinessException(3001, "当前企业身份不能维护辅助资料", HttpStatus.FORBIDDEN);
        }
    }

    public enum SqlOperation {
        TYPE_SELECT("auxiliary_type"), TYPE_INSERT("auxiliary_type"),
        GROUP_SELECT("auxiliary_group"), GROUP_INSERT("auxiliary_group"),
        GROUP_UPDATE("auxiliary_group"), GROUP_DELETE("auxiliary_group"), GROUP_VALUE_REFERENCE("auxiliary_value"),
        VALUE_SELECT("auxiliary_value"), VALUE_INSERT("auxiliary_value"),
        EXTERNAL_SUGGESTION_TARGET_SELECT("auxiliary_value"),
        VALUE_UPDATE("auxiliary_value"), VALUE_DELETE("auxiliary_value"),
        VALUE_NAME_SCHEMA("schema_version"), PROJECT_PARENT_SCHEMA("schema_version"), RULE_DEFINITION_SCHEMA("schema_version"),
        VALUE_IMPORT_BATCH_SCHEMA("schema_version"), VALUE_IMPORT_BATCH_SELECT("business_import_batch"),
        VALUE_IMPORT_BATCH_INSERT("business_import_batch"), VALUE_IMPORT_BATCH_UPDATE("business_import_batch"),
        EXTERNAL_MAPPING_REFERENCE("fms_repository_state"),
        RULE_SELECT("auxiliary_rule"), RULE_INSERT("auxiliary_rule"),
        RULE_UPDATE("auxiliary_rule"), RULE_DELETE("auxiliary_rule"),
        RULE_CHANGE_SELECT("auxiliary_rule_change"), RULE_CHANGE_INSERT("auxiliary_rule_change"),
        SUBJECT_VERSION_SELECT("accounting_subject_version"),
        SUBJECT_YEAR_VERSION_SELECT("accounting_subject_year_version"),
        SUBJECT_YEAR_EVENT_SELECT("accounting_subject_year_event"),
        SUBJECT_SELECT("accounting_subject"),
        SUBJECT_TEMPLATE_CONFIG_SELECT("tenant_config"), SUBJECT_TEMPLATE_AUDIT_SELECT("audit_event"),
        REFERENCE_VOUCHER("voucher_entry_auxiliary"), REFERENCE_VOUCHER_ENTRY("voucher_entry"),
        REFERENCE_VOUCHER_HEADER("voucher"), REFERENCE_VOUCHER_TEMPLATE("voucher_entry_template_aux"),
        REFERENCE_INITIAL("initial_balance"), REFERENCE_INITIAL_DETAIL("initial_balance_detail"),
        INITIAL_YEAR_STATE_SELECT("initial_balance_year_state"), PERIOD_SELECT("accounting_period"),
        ENABLED_PERIOD_SELECT("accounting_period_enabled"),
        REFERENCE_INITIAL_COMBINATION("initial_balance_combo"),
        REFERENCE_INITIAL_COMBINATION_VALUE("initial_balance_combo_value"),
        REFERENCE_VOUCHER_COMBINATION("voucher_entry_combination"),
        REFERENCE_VOUCHER_COMBINATION_VALUE("voucher_entry_combination_value"),
        REFERENCE_ASSET("fixed_asset_dimension"), REFERENCE_ASSET_CONFIG("fixed_asset_dimension_config"),
        REFERENCE_FUND("fund_transaction_dimension"), REFERENCE_EMPLOYEE("employee"),
        REFERENCE_EMPLOYEE_ASSOCIATION("employee"),
        REFERENCE_VOUCHER_TEMPLATE_HEADER("voucher_entry_template"),
        REFERENCE_VOUCHER_TEMPLATE_LINE("voucher_entry_template_line");

        private final String logicalTable;
        SqlOperation(String logicalTable) { this.logicalTable = logicalTable; }
    }

    private enum Action {
        TYPE_VIEW("auxiliary:view", EnumSet.of(SqlOperation.TYPE_SELECT, SqlOperation.VALUE_SELECT, SqlOperation.RULE_SELECT,
            SqlOperation.REFERENCE_VOUCHER, SqlOperation.REFERENCE_VOUCHER_ENTRY, SqlOperation.REFERENCE_VOUCHER_HEADER,
            SqlOperation.REFERENCE_VOUCHER_TEMPLATE, SqlOperation.REFERENCE_INITIAL, SqlOperation.REFERENCE_INITIAL_DETAIL,
            SqlOperation.REFERENCE_ASSET, SqlOperation.REFERENCE_ASSET_CONFIG, SqlOperation.REFERENCE_FUND,
            SqlOperation.REFERENCE_EMPLOYEE, SqlOperation.REFERENCE_EMPLOYEE_ASSOCIATION)),
        TYPE_STATUS("auxiliary:status", EnumSet.of(SqlOperation.TYPE_SELECT, SqlOperation.VALUE_SELECT,
            SqlOperation.RULE_SELECT, SqlOperation.REFERENCE_VOUCHER, SqlOperation.REFERENCE_VOUCHER_ENTRY,
            SqlOperation.REFERENCE_VOUCHER_HEADER, SqlOperation.REFERENCE_VOUCHER_TEMPLATE,
            SqlOperation.REFERENCE_INITIAL, SqlOperation.REFERENCE_INITIAL_DETAIL,
            SqlOperation.REFERENCE_ASSET, SqlOperation.REFERENCE_ASSET_CONFIG, SqlOperation.REFERENCE_FUND,
            SqlOperation.REFERENCE_EMPLOYEE, SqlOperation.REFERENCE_EMPLOYEE_ASSOCIATION)),
        TYPE_CUSTOM_NAME("auxiliary:custom_name_edit", EnumSet.of(SqlOperation.TYPE_SELECT, SqlOperation.VALUE_SELECT,
            SqlOperation.RULE_SELECT,
            SqlOperation.REFERENCE_VOUCHER, SqlOperation.REFERENCE_VOUCHER_ENTRY,
            SqlOperation.REFERENCE_VOUCHER_HEADER, SqlOperation.REFERENCE_VOUCHER_TEMPLATE,
            SqlOperation.REFERENCE_INITIAL, SqlOperation.REFERENCE_INITIAL_DETAIL,
            SqlOperation.REFERENCE_ASSET, SqlOperation.REFERENCE_ASSET_CONFIG, SqlOperation.REFERENCE_FUND,
            SqlOperation.REFERENCE_EMPLOYEE, SqlOperation.REFERENCE_EMPLOYEE_ASSOCIATION)),
        TYPE_GROUP_SETTING("auxiliary:group_setting", EnumSet.of(SqlOperation.TYPE_SELECT, SqlOperation.VALUE_SELECT,
            SqlOperation.RULE_SELECT,
            SqlOperation.REFERENCE_VOUCHER, SqlOperation.REFERENCE_VOUCHER_ENTRY,
            SqlOperation.REFERENCE_VOUCHER_HEADER, SqlOperation.REFERENCE_VOUCHER_TEMPLATE,
            SqlOperation.REFERENCE_INITIAL, SqlOperation.REFERENCE_INITIAL_DETAIL,
            SqlOperation.REFERENCE_ASSET, SqlOperation.REFERENCE_ASSET_CONFIG, SqlOperation.REFERENCE_FUND,
            SqlOperation.REFERENCE_EMPLOYEE, SqlOperation.REFERENCE_EMPLOYEE_ASSOCIATION)),
        VALUE_VIEW("auxiliary_value:view", EnumSet.of(SqlOperation.PROJECT_PARENT_SCHEMA, SqlOperation.TYPE_SELECT, SqlOperation.GROUP_SELECT,
            SqlOperation.VALUE_SELECT)),
        VALUE_USAGE("auxiliary:usage_view", EnumSet.of(SqlOperation.PROJECT_PARENT_SCHEMA, SqlOperation.VALUE_SELECT, SqlOperation.REFERENCE_VOUCHER,
            SqlOperation.REFERENCE_VOUCHER_ENTRY, SqlOperation.REFERENCE_VOUCHER_HEADER,
            SqlOperation.REFERENCE_VOUCHER_TEMPLATE, SqlOperation.REFERENCE_INITIAL, SqlOperation.REFERENCE_INITIAL_DETAIL,
            SqlOperation.REFERENCE_ASSET, SqlOperation.REFERENCE_ASSET_CONFIG, SqlOperation.REFERENCE_FUND,
            SqlOperation.REFERENCE_EMPLOYEE, SqlOperation.REFERENCE_EMPLOYEE_ASSOCIATION,
            SqlOperation.REFERENCE_INITIAL_COMBINATION_VALUE, SqlOperation.REFERENCE_VOUCHER_COMBINATION_VALUE,
            SqlOperation.EXTERNAL_MAPPING_REFERENCE)),
        VALUE_EXPORT("auxiliary_value:export", EnumSet.of(SqlOperation.TYPE_SELECT, SqlOperation.GROUP_SELECT,
            SqlOperation.VALUE_SELECT)),
        GROUP_CREATE("auxiliary_group:create", EnumSet.of(SqlOperation.TYPE_SELECT, SqlOperation.GROUP_SELECT,
            SqlOperation.GROUP_INSERT)),
        GROUP_RENAME("auxiliary_group:edit", EnumSet.of(SqlOperation.TYPE_SELECT, SqlOperation.GROUP_SELECT,
            SqlOperation.GROUP_UPDATE)),
        GROUP_DELETE("auxiliary_group:delete", EnumSet.of(SqlOperation.TYPE_SELECT, SqlOperation.GROUP_SELECT,
            SqlOperation.GROUP_VALUE_REFERENCE)),
        VALUE_CREATE("auxiliary_value:create", EnumSet.of(SqlOperation.PROJECT_PARENT_SCHEMA, SqlOperation.TYPE_SELECT, SqlOperation.GROUP_SELECT,
            SqlOperation.VALUE_SELECT, SqlOperation.VALUE_INSERT, SqlOperation.VALUE_NAME_SCHEMA)),
        VALUE_EDIT("auxiliary_value:edit", EnumSet.of(SqlOperation.PROJECT_PARENT_SCHEMA, SqlOperation.TYPE_SELECT, SqlOperation.GROUP_SELECT,
            SqlOperation.VALUE_SELECT, SqlOperation.VALUE_UPDATE, SqlOperation.VALUE_NAME_SCHEMA)),
        VALUE_STATUS("auxiliary_value:status", EnumSet.of(SqlOperation.PROJECT_PARENT_SCHEMA, SqlOperation.TYPE_SELECT, SqlOperation.GROUP_SELECT,
            SqlOperation.VALUE_SELECT, SqlOperation.VALUE_UPDATE)),
        VALUE_DELETE("auxiliary_value:delete", EnumSet.of(SqlOperation.PROJECT_PARENT_SCHEMA, SqlOperation.TYPE_SELECT, SqlOperation.GROUP_SELECT,
            SqlOperation.VALUE_SELECT, SqlOperation.VALUE_DELETE, SqlOperation.REFERENCE_VOUCHER,
            SqlOperation.REFERENCE_VOUCHER_ENTRY, SqlOperation.REFERENCE_VOUCHER_HEADER,
            SqlOperation.REFERENCE_VOUCHER_TEMPLATE, SqlOperation.REFERENCE_INITIAL,
            SqlOperation.REFERENCE_INITIAL_DETAIL, SqlOperation.REFERENCE_ASSET, SqlOperation.REFERENCE_ASSET_CONFIG,
            SqlOperation.REFERENCE_FUND, SqlOperation.REFERENCE_EMPLOYEE, SqlOperation.REFERENCE_EMPLOYEE_ASSOCIATION,
            SqlOperation.REFERENCE_INITIAL_COMBINATION_VALUE, SqlOperation.REFERENCE_VOUCHER_COMBINATION_VALUE,
            SqlOperation.EXTERNAL_MAPPING_REFERENCE)),
        VALUE_IMPORT("auxiliary_value:import", EnumSet.of(SqlOperation.PROJECT_PARENT_SCHEMA, SqlOperation.TYPE_SELECT, SqlOperation.GROUP_SELECT,
            SqlOperation.VALUE_SELECT, SqlOperation.VALUE_INSERT, SqlOperation.VALUE_UPDATE,
            SqlOperation.VALUE_NAME_SCHEMA, SqlOperation.VALUE_IMPORT_BATCH_SCHEMA, SqlOperation.VALUE_IMPORT_BATCH_SELECT,
            SqlOperation.VALUE_IMPORT_BATCH_INSERT, SqlOperation.VALUE_IMPORT_BATCH_UPDATE)),
        RULE_VIEW("auxiliary_rule:view", EnumSet.of(SqlOperation.RULE_SELECT,
            SqlOperation.RULE_CHANGE_SELECT, SqlOperation.SUBJECT_VERSION_SELECT, SqlOperation.SUBJECT_YEAR_VERSION_SELECT,
            SqlOperation.SUBJECT_YEAR_EVENT_SELECT, SqlOperation.SUBJECT_SELECT)),
        RULE_VALIDATE("auxiliary_rule:validate", EnumSet.of(SqlOperation.TYPE_SELECT, SqlOperation.RULE_SELECT,
            SqlOperation.VALUE_SELECT, SqlOperation.SUBJECT_SELECT, SqlOperation.SUBJECT_VERSION_SELECT,
            SqlOperation.SUBJECT_YEAR_VERSION_SELECT, SqlOperation.SUBJECT_YEAR_EVENT_SELECT,
            SqlOperation.REFERENCE_INITIAL, SqlOperation.REFERENCE_INITIAL_DETAIL, SqlOperation.INITIAL_YEAR_STATE_SELECT,
            SqlOperation.REFERENCE_INITIAL_COMBINATION, SqlOperation.REFERENCE_INITIAL_COMBINATION_VALUE,
            SqlOperation.ENABLED_PERIOD_SELECT, SqlOperation.PERIOD_SELECT,
            SqlOperation.REFERENCE_VOUCHER_HEADER, SqlOperation.REFERENCE_VOUCHER_ENTRY, SqlOperation.REFERENCE_VOUCHER,
            SqlOperation.REFERENCE_VOUCHER_COMBINATION, SqlOperation.REFERENCE_VOUCHER_COMBINATION_VALUE,
            SqlOperation.REFERENCE_VOUCHER_TEMPLATE_HEADER, SqlOperation.REFERENCE_VOUCHER_TEMPLATE_LINE,
            SqlOperation.REFERENCE_VOUCHER_TEMPLATE)),
        RULE_TEMPLATE_VIEW("auxiliary_rule_template:view", EnumSet.noneOf(SqlOperation.class)),
        RULE_TEMPLATE_PREVIEW("auxiliary_rule_template:apply", EnumSet.of(SqlOperation.TYPE_SELECT, SqlOperation.RULE_SELECT,
            SqlOperation.RULE_DEFINITION_SCHEMA, SqlOperation.SUBJECT_VERSION_SELECT, SqlOperation.SUBJECT_YEAR_VERSION_SELECT,
            SqlOperation.SUBJECT_YEAR_EVENT_SELECT, SqlOperation.SUBJECT_SELECT,
            SqlOperation.SUBJECT_TEMPLATE_CONFIG_SELECT, SqlOperation.SUBJECT_TEMPLATE_AUDIT_SELECT)),
        RULE_APPLY("auxiliary_rule_template:apply", EnumSet.of(SqlOperation.TYPE_SELECT, SqlOperation.RULE_SELECT,
            SqlOperation.RULE_INSERT, SqlOperation.RULE_CHANGE_SELECT, SqlOperation.RULE_CHANGE_INSERT, SqlOperation.SUBJECT_VERSION_SELECT,
            SqlOperation.SUBJECT_YEAR_VERSION_SELECT, SqlOperation.SUBJECT_YEAR_EVENT_SELECT,
            SqlOperation.SUBJECT_SELECT, SqlOperation.RULE_DEFINITION_SCHEMA,
            SqlOperation.SUBJECT_TEMPLATE_CONFIG_SELECT, SqlOperation.SUBJECT_TEMPLATE_AUDIT_SELECT)),
        RULE_CREATE("auxiliary_rule:create", EnumSet.of(SqlOperation.TYPE_SELECT, SqlOperation.RULE_SELECT,
            SqlOperation.RULE_INSERT, SqlOperation.RULE_CHANGE_SELECT, SqlOperation.RULE_CHANGE_INSERT,
            SqlOperation.RULE_DEFINITION_SCHEMA, SqlOperation.SUBJECT_VERSION_SELECT,
            SqlOperation.SUBJECT_YEAR_VERSION_SELECT, SqlOperation.SUBJECT_YEAR_EVENT_SELECT, SqlOperation.SUBJECT_SELECT)),
        RULE_EDIT("auxiliary_rule:edit", EnumSet.of(SqlOperation.TYPE_SELECT, SqlOperation.RULE_SELECT,
            SqlOperation.RULE_UPDATE, SqlOperation.RULE_CHANGE_SELECT, SqlOperation.RULE_CHANGE_INSERT,
            SqlOperation.RULE_DEFINITION_SCHEMA, SqlOperation.SUBJECT_VERSION_SELECT,
            SqlOperation.SUBJECT_YEAR_VERSION_SELECT, SqlOperation.SUBJECT_YEAR_EVENT_SELECT, SqlOperation.SUBJECT_SELECT,
            SqlOperation.REFERENCE_INITIAL, SqlOperation.REFERENCE_INITIAL_DETAIL, SqlOperation.INITIAL_YEAR_STATE_SELECT,
            SqlOperation.REFERENCE_INITIAL_COMBINATION, SqlOperation.REFERENCE_INITIAL_COMBINATION_VALUE,
            SqlOperation.PERIOD_SELECT, SqlOperation.ENABLED_PERIOD_SELECT, SqlOperation.REFERENCE_VOUCHER_HEADER,
            SqlOperation.REFERENCE_VOUCHER_ENTRY, SqlOperation.REFERENCE_VOUCHER, SqlOperation.REFERENCE_VOUCHER_COMBINATION,
            SqlOperation.REFERENCE_VOUCHER_COMBINATION_VALUE, SqlOperation.REFERENCE_VOUCHER_TEMPLATE_HEADER,
            SqlOperation.REFERENCE_VOUCHER_TEMPLATE_LINE, SqlOperation.REFERENCE_VOUCHER_TEMPLATE)),
        RULE_COPY("auxiliary_rule:copy", EnumSet.of(SqlOperation.TYPE_SELECT, SqlOperation.RULE_SELECT,
            SqlOperation.RULE_INSERT, SqlOperation.RULE_CHANGE_SELECT, SqlOperation.RULE_CHANGE_INSERT,
            SqlOperation.RULE_DEFINITION_SCHEMA, SqlOperation.SUBJECT_VERSION_SELECT,
            SqlOperation.SUBJECT_YEAR_VERSION_SELECT, SqlOperation.SUBJECT_YEAR_EVENT_SELECT, SqlOperation.SUBJECT_SELECT)),
        RULE_STATUS("auxiliary_rule:status", EnumSet.of(SqlOperation.TYPE_SELECT, SqlOperation.RULE_SELECT,
            SqlOperation.RULE_UPDATE, SqlOperation.RULE_CHANGE_SELECT, SqlOperation.RULE_CHANGE_INSERT, SqlOperation.RULE_DEFINITION_SCHEMA,
            SqlOperation.REFERENCE_VOUCHER, SqlOperation.REFERENCE_VOUCHER_ENTRY, SqlOperation.REFERENCE_VOUCHER_HEADER,
            SqlOperation.REFERENCE_VOUCHER_COMBINATION, SqlOperation.REFERENCE_VOUCHER_COMBINATION_VALUE,
            SqlOperation.REFERENCE_VOUCHER_TEMPLATE, SqlOperation.REFERENCE_INITIAL,
            SqlOperation.REFERENCE_INITIAL_DETAIL, SqlOperation.INITIAL_YEAR_STATE_SELECT, SqlOperation.ENABLED_PERIOD_SELECT,
            SqlOperation.PERIOD_SELECT, SqlOperation.REFERENCE_INITIAL_COMBINATION, SqlOperation.REFERENCE_INITIAL_COMBINATION_VALUE,
            SqlOperation.SUBJECT_VERSION_SELECT,
            SqlOperation.SUBJECT_YEAR_VERSION_SELECT, SqlOperation.SUBJECT_YEAR_EVENT_SELECT,
            SqlOperation.SUBJECT_SELECT, SqlOperation.REFERENCE_VOUCHER_TEMPLATE_HEADER,
            SqlOperation.REFERENCE_VOUCHER_TEMPLATE_LINE)),
        RULE_DELETE("auxiliary_rule:delete", EnumSet.of(SqlOperation.TYPE_SELECT, SqlOperation.RULE_SELECT,
            SqlOperation.RULE_DELETE, SqlOperation.RULE_CHANGE_SELECT, SqlOperation.RULE_CHANGE_INSERT,
            SqlOperation.RULE_DEFINITION_SCHEMA,
            SqlOperation.REFERENCE_VOUCHER, SqlOperation.REFERENCE_VOUCHER_ENTRY, SqlOperation.REFERENCE_VOUCHER_HEADER,
            SqlOperation.REFERENCE_VOUCHER_COMBINATION, SqlOperation.REFERENCE_VOUCHER_COMBINATION_VALUE,
            SqlOperation.REFERENCE_VOUCHER_TEMPLATE, SqlOperation.REFERENCE_INITIAL,
            SqlOperation.REFERENCE_INITIAL_DETAIL, SqlOperation.INITIAL_YEAR_STATE_SELECT, SqlOperation.ENABLED_PERIOD_SELECT,
            SqlOperation.PERIOD_SELECT, SqlOperation.REFERENCE_INITIAL_COMBINATION, SqlOperation.REFERENCE_INITIAL_COMBINATION_VALUE,
            SqlOperation.SUBJECT_VERSION_SELECT,
            SqlOperation.SUBJECT_YEAR_VERSION_SELECT, SqlOperation.SUBJECT_YEAR_EVENT_SELECT,
            SqlOperation.SUBJECT_SELECT, SqlOperation.REFERENCE_VOUCHER_TEMPLATE_HEADER,
            SqlOperation.REFERENCE_VOUCHER_TEMPLATE_LINE)),
        MANUAL_INITIALIZE("tenant:initialize_manual", EnumSet.of(SqlOperation.TYPE_SELECT, SqlOperation.TYPE_INSERT,
            SqlOperation.VALUE_SELECT)),
        RETRY_INITIALIZE("tenant:initialize_retry", EnumSet.of(SqlOperation.TYPE_SELECT, SqlOperation.TYPE_INSERT)),
        PROVISIONING(null, EnumSet.of(SqlOperation.TYPE_SELECT, SqlOperation.TYPE_INSERT, SqlOperation.VALUE_SELECT)),
        EXTERNAL_DOCUMENT_LOOKUP(null, EnumSet.of(SqlOperation.VALUE_SELECT)),
        EXTERNAL_SUGGESTION_RECHECK(null, EnumSet.of(SqlOperation.EXTERNAL_SUGGESTION_TARGET_SELECT)),
        EXTERNAL_MAPPING_LOOKUP("external:code_mapping:manage", EnumSet.of(SqlOperation.TYPE_SELECT,
            SqlOperation.VALUE_SELECT));

        private final String permission;
        private final Set<SqlOperation> operations;
        Action(String permission, Set<SqlOperation> operations) {
            this.permission = permission;
            this.operations = Set.copyOf(operations);
        }
    }

    /** 私有签发并绑定原事务身份；Mapper仅可使用这里列出的固定表操作。 */
    public static final class Access implements AutoCloseable {
        private final String tenantCode;
        private final Action action;
        private final TenantTableRouteService.Route route;
        private final TenantTableRouteService.BusinessWriteRoute writeRoute;
        private final TenantService.ProvisioningContext provisioning;
        private final PermissionService permissions;
        private final ExternalAuxiliaryValueReadScope externalAuxiliaryLookup;
        private final InitializationWriteScope initializationParent;
        private boolean active = true;
        private boolean projectParentSchemaVerified;
        private Set<SqlOperation> claimedOperations = Set.of();

        private Access(String tenantCode, Action action, TenantTableRouteService.Route route,
            TenantTableRouteService.BusinessWriteRoute writeRoute, TenantService.ProvisioningContext provisioning,
            PermissionService permissions, ExternalAuxiliaryValueReadScope externalAuxiliaryLookup,
            InitializationWriteScope initializationParent) {
            this.tenantCode = tenantCode;
            this.action = action;
            this.route = route;
            this.writeRoute = writeRoute;
            this.provisioning = provisioning;
            this.permissions = permissions;
            this.externalAuxiliaryLookup = externalAuxiliaryLookup;
            this.initializationParent = initializationParent;
        }

        public <T> T execute(SqlOperation operation, Supplier<T> statement) {
            return execute(Set.of(operation), statement);
        }

        public <T> T execute(Set<SqlOperation> operations, Supplier<T> statement) {
            beforeSql();
            Throwable failure = null;
            boolean claimed = false;
            try {
                claimSql(operations);
                claimed = true;
                return statement.get();
            } catch (RuntimeException | Error thrown) {
                failure = thrown;
                throw thrown;
            } finally {
                if (claimed) {
                    try {
                        afterSql();
                    } catch (RuntimeException | Error cleanupFailure) {
                        if (failure == null) throw cleanupFailure;
                        if (failure != cleanupFailure) failure.addSuppressed(cleanupFailure);
                    }
                }
            }
        }

        public void execute(SqlOperation operation, Runnable statement) {
            execute(operation, () -> { statement.run(); return null; });
        }

        public void execute(Set<SqlOperation> operations, Runnable statement) {
            execute(operations, () -> { statement.run(); return null; });
        }

        public void beforeSql() { verifyCurrent(); }

        public void claimSql(SqlOperation operation) {
            claimSql(Set.of(operation));
        }

        public void claimSql(Set<SqlOperation> operations) {
            verifyCurrent();
            if (!claimedOperations.isEmpty() || operations == null || operations.isEmpty()
                || operations.stream().anyMatch(operation -> operation == null || !action.operations.contains(operation))) {
                throw new TenantLifecycleFenceException("辅助固定表SQL超出原动作能力");
            }
            if (externalAuxiliaryLookup != null) {
                externalAuxiliaryLookup.claimSql(action == Action.EXTERNAL_SUGGESTION_RECHECK);
            }
            claimedOperations = Set.copyOf(operations);
        }

        public void afterSql() {
            try {
                verifyCurrent();
                if (claimedOperations.isEmpty()) {
                    throw new TenantLifecycleFenceException("辅助固定表SQL未处于已签发调用中");
                }
                if (externalAuxiliaryLookup != null) externalAuxiliaryLookup.afterSql();
            } finally {
                claimedOperations = Set.of();
            }
        }

        public String getAuxiliaryTypeTable() { return table(SqlOperation.TYPE_SELECT); }
        public String getAuxiliaryTypeInsertTable() { return table(SqlOperation.TYPE_INSERT); }
        public String getAuxiliaryGroupTable() { return table(SqlOperation.GROUP_SELECT); }
        public String getAuxiliaryGroupInsertTable() { return table(SqlOperation.GROUP_INSERT); }
        public String getAuxiliaryGroupUpdateTable() { return table(SqlOperation.GROUP_UPDATE); }
        public String getAuxiliaryGroupValueReferenceTable() { return table(SqlOperation.GROUP_VALUE_REFERENCE); }

        boolean canSeeGroupReferenceCounts() {
            verifyCurrent();
            if (action != Action.GROUP_DELETE) throw new TenantLifecycleFenceException("分组引用缺少原删除动作");
            var facts = permissions.currentHomeFacts(tenantCode);
            return facts.forAction("auxiliary_value:view")
                .filter(grant -> grant.dataScope() == com.fms.role.DataScope.ALL).isPresent();
        }
        public String getAuxiliaryValueTable() { return table(SqlOperation.VALUE_SELECT); }

        record ValueExportAuthority(long userId, ActionGrant grant) { }

        ValueExportAuthority valueExportAuthority() {
            verifyCurrent();
            if (action != Action.VALUE_EXPORT || route == null) throw new TenantLifecycleFenceException("辅助值导出缺少原动作能力");
            var principal = permissions.currentPrincipal();
            var facts = permissions.currentHomeFacts(tenantCode);
            verifyCurrent();
            if (facts == null) throw new TenantLifecycleFenceException("辅助值导出授权不可核实");
            var grant = facts.forAction(Action.VALUE_EXPORT.permission);
            if (principal.userId() <= 0 || !tenantCode.equals(facts.homeTenantCode())
                || !Long.valueOf(principal.userId()).equals(facts.userId()) || !principal.permissions().contains(action.permission)
                || grant.filter(current -> current.dataScope() == com.fms.role.DataScope.ALL).isEmpty()) {
                permissions.denyCurrentHomeAction(tenantCode, action.permission);
                throw new TenantLifecycleFenceException("辅助值导出范围不可核实");
            }
            return new ValueExportAuthority(principal.userId(), grant.orElseThrow());
        }
        void requireProjectParentSchema(Supplier<String> installedDigest) {
            verifyCurrent();
            if (projectParentSchemaVerified) return;
            String digest = execute(Set.of(SqlOperation.PROJECT_PARENT_SCHEMA, SqlOperation.VALUE_SELECT), installedDigest);
            if (!AuxiliaryProjectTree.SHA256.equals(digest)) {
                throw new TenantLifecycleFenceException("企业项目层级尚未完成同版切换");
            }
            projectParentSchemaVerified = true;
        }

        public String getProjectParentSchemaTable() { return table(SqlOperation.PROJECT_PARENT_SCHEMA); }
        boolean mayReadProjectParents() { return hasAllValueScope(Action.VALUE_VIEW.permission); }

        void requireProjectPlacementPermission(boolean referencesParent) {
            if (!hasAllValueScope(action.permission)) permissions.denyCurrentHomeAction(tenantCode, action.permission);
            if (referencesParent && !mayReadProjectParents()) {
                permissions.denyCurrentHomeAction(tenantCode, Action.VALUE_VIEW.permission);
            }
        }

        private boolean hasAllValueScope(String permission) {
            verifyCurrent();
            var facts = permissions.currentHomeFacts(tenantCode);
            var principal = permissions.currentPrincipal();
            verifyCurrent();
            if (facts == null || !tenantCode.equals(facts.homeTenantCode())
                || !Long.valueOf(principal.userId()).equals(facts.userId())) {
                throw new TenantLifecycleFenceException("项目层级授权主体不可核实");
            }
            return principal.permissions().contains(permission) && facts.forAction(permission)
                .filter(grant -> grant.dataScope() == com.fms.role.DataScope.ALL).isPresent();
        }

        public String getAuxiliaryValueNameSchemaTable() { return table(SqlOperation.VALUE_NAME_SCHEMA); }
        public String getAuxiliaryValueInsertTable() { return table(SqlOperation.VALUE_INSERT); }
        public String getAuxiliaryValueUpdateTable() { return table(SqlOperation.VALUE_UPDATE); }
        public String getAuxiliaryValueDeleteTable() { return table(SqlOperation.VALUE_DELETE); }
        public String getExternalSuggestionTargetTable() {
            return table(SqlOperation.EXTERNAL_SUGGESTION_TARGET_SELECT);
        }
        public String getAuxiliaryRuleTable() { return table(SqlOperation.RULE_SELECT); }
        public String getAuxiliaryRuleInsertTable() { return table(SqlOperation.RULE_INSERT); }
        public String getAuxiliaryRuleUpdateTable() { return table(SqlOperation.RULE_UPDATE); }
        public String getAuxiliaryRuleDeleteTable() { return table(SqlOperation.RULE_DELETE); }
        public String getAuxiliaryRuleChangeTable() { return table(SqlOperation.RULE_CHANGE_SELECT); }
        public String getAuxiliaryRuleChangeInsertTable() { return table(SqlOperation.RULE_CHANGE_INSERT); }
        public String getRuleDefinitionSchemaTable() { return table(SqlOperation.RULE_DEFINITION_SCHEMA); }
        public String getVoucherEntryAuxiliaryTable() { return table(SqlOperation.REFERENCE_VOUCHER); }
        public String getInitialBalanceCombinationTable() { return table(SqlOperation.REFERENCE_INITIAL_COMBINATION); }
        public String getInitialBalanceCombinationValueTable() { return table(SqlOperation.REFERENCE_INITIAL_COMBINATION_VALUE); }
        public String getVoucherEntryCombinationTable() { return table(SqlOperation.REFERENCE_VOUCHER_COMBINATION); }
        public String getVoucherEntryCombinationValueTable() { return table(SqlOperation.REFERENCE_VOUCHER_COMBINATION_VALUE); }
        public String getVoucherEntryTable() { return table(SqlOperation.REFERENCE_VOUCHER_ENTRY); }
        public String getVoucherTable() { return table(SqlOperation.REFERENCE_VOUCHER_HEADER); }
        public String getVoucherEntryTemplateAuxTable() { return table(SqlOperation.REFERENCE_VOUCHER_TEMPLATE); }
        public String getInitialBalanceTable() { return table(SqlOperation.REFERENCE_INITIAL); }
        public String getInitialYearStateTable() { return table(SqlOperation.INITIAL_YEAR_STATE_SELECT); }
        public String getAccountingPeriodTable() { return table(SqlOperation.PERIOD_SELECT); }
        public String getEnabledPeriodTable() { return table(SqlOperation.ENABLED_PERIOD_SELECT); }
        public String getInitialBalanceDetailTable() { return table(SqlOperation.REFERENCE_INITIAL_DETAIL); }
        public String getFixedAssetDimensionTable() { return table(SqlOperation.REFERENCE_ASSET); }
        public String getFixedAssetDimensionConfigTable() { return table(SqlOperation.REFERENCE_ASSET_CONFIG); }
        public String getFundTransactionDimensionTable() { return table(SqlOperation.REFERENCE_FUND); }
        public String getEmployeeTable() { return table(SqlOperation.REFERENCE_EMPLOYEE); }
        public String getAssociationValueCodeTable() { return table(SqlOperation.REFERENCE_EMPLOYEE_ASSOCIATION); }
        public String getAccountingSubjectVersionTable() { return table(SqlOperation.SUBJECT_VERSION_SELECT); }
        public String getAccountingSubjectYearVersionTable() { return table(SqlOperation.SUBJECT_YEAR_VERSION_SELECT); }
        public String getAccountingSubjectYearEventTable() { return table(SqlOperation.SUBJECT_YEAR_EVENT_SELECT); }
        public String getSubjectTemplateConfigTable() { return table(SqlOperation.SUBJECT_TEMPLATE_CONFIG_SELECT); }
        public String getSubjectTemplateAuditTable() { return table(SqlOperation.SUBJECT_TEMPLATE_AUDIT_SELECT); }
        public long subjectTemplateArchiveTenantId() {
            verifyCurrent();
            if (!claimedOperations.isEmpty() || action != Action.RULE_APPLY && action != Action.RULE_TEMPLATE_PREVIEW) {
                throw new TenantLifecycleFenceException("科目复制归档读取缺少原模板应用能力");
            }
            var grant = permissions.currentHomeFacts(tenantCode).forAction(action.permission);
            if (grant.filter(value -> value.dataScope() == com.fms.role.DataScope.ALL).isEmpty()) {
                permissions.denyCurrentHomeAction(tenantCode, action.permission);
            }
            if (action == Action.RULE_APPLY && writeRoute != null) return writeRoute.getTenantId();
            if (action == Action.RULE_TEMPLATE_PREVIEW && route != null) return route.auxiliaryTemplateArchiveTenantId();
            throw new TenantLifecycleFenceException("科目复制归档缺少当前本企业事务");
        }
        public String getAccountingSubjectTable() { return table(SqlOperation.SUBJECT_SELECT); }
        public String getVoucherEntryTemplateTable() { return table(SqlOperation.REFERENCE_VOUCHER_TEMPLATE_HEADER); }
        public String getVoucherEntryTemplateLineTable() { return table(SqlOperation.REFERENCE_VOUCHER_TEMPLATE_LINE); }
        public String getTenantCode() { verifyCurrent(); return tenantCode; }

        public String employeeNameProjectionTenant() {
            verifyCurrent();
            if (action != Action.VALUE_VIEW) throw new TenantLifecycleFenceException("员工姓名投影缺少辅助值读取能力");
            return tenantCode;
        }

        TenantTableRouteService.BusinessAuditAppendScope mutationAuditScope(TenantTableRouteService routes) {
            verifyCurrent();
            boolean auditedAction = switch (action) {
                case GROUP_CREATE, GROUP_RENAME, VALUE_CREATE, VALUE_EDIT, VALUE_STATUS, VALUE_DELETE, VALUE_IMPORT,
                    RULE_APPLY, RULE_CREATE, RULE_EDIT, RULE_COPY, RULE_STATUS, RULE_DELETE -> true;
                default -> false;
            };
            if (writeRoute == null || !claimedOperations.isEmpty() || !auditedAction) {
                throw new TenantLifecycleFenceException("辅助核算审计缺少当前写入能力");
            }
            return routes.currentHomeBusinessAuditAppend(writeRoute);
        }

        void requireRecordAuditSource(TenantTableRouteService.BusinessWriteRoute expected,
            AuxiliaryService.RecordAuditAction auditAction) {
            verifyCurrent();
            boolean matching = switch (action) {
                case GROUP_CREATE -> auditAction == AuxiliaryService.RecordAuditAction.GROUP_CREATE;
                case GROUP_RENAME -> auditAction == AuxiliaryService.RecordAuditAction.GROUP_RENAME;
                case VALUE_CREATE -> auditAction == AuxiliaryService.RecordAuditAction.VALUE_CREATE;
                case VALUE_DELETE -> auditAction == AuxiliaryService.RecordAuditAction.VALUE_DELETE;
                case VALUE_IMPORT -> auditAction == AuxiliaryService.RecordAuditAction.VALUE_IMPORT;
                default -> false;
            };
            if (expected == null || writeRoute != expected || !claimedOperations.isEmpty() || !matching) {
                throw new TenantLifecycleFenceException("辅助核算审计与当前写入不一致");
            }
        }

        public void requireRuleChangeAuditSource(TenantTableRouteService.BusinessWriteRoute expected, String actionLabel) {
            verifyCurrent();
            boolean matching = switch (action) {
                case RULE_APPLY -> AuxiliaryService.APPLY_RULE_ACTION.equals(actionLabel);
                case RULE_CREATE -> AuxiliaryService.CREATE_RULE_ACTION.equals(actionLabel);
                case RULE_EDIT -> AuxiliaryService.EDIT_RULE_ACTION.equals(actionLabel);
                case RULE_COPY -> AuxiliaryService.COPY_RULE_ACTION.equals(actionLabel);
                case RULE_STATUS -> AuxiliaryService.ENABLE_RULE_ACTION.equals(actionLabel)
                    || AuxiliaryService.DISABLE_RULE_ACTION.equals(actionLabel);
                case RULE_DELETE -> AuxiliaryService.DELETE_RULE_ACTION.equals(actionLabel);
                default -> false;
            };
            if (expected == null || writeRoute != expected || !claimedOperations.isEmpty() || !matching) {
                throw new TenantLifecycleFenceException("辅助规则变更审计与当前写入不一致");
            }
        }

        AuxiliaryRuleOperationReceipts.Locked lockRuleMutationReceipt(AuxiliaryRuleOperationReceipts receipts,
            AuxiliaryRuleOperationReceipts.Source source, org.mybatis.spring.SqlSessionTemplate sessions) {
            verifyCurrent();
            boolean matches = switch (action) {
                case GROUP_CREATE -> source.action() == AuxiliaryRuleOperationReceipts.Action.GROUP_CREATE;
                case GROUP_RENAME -> source.action() == AuxiliaryRuleOperationReceipts.Action.GROUP_RENAME;
                case RULE_CREATE -> source.action() == AuxiliaryRuleOperationReceipts.Action.RULE_CREATE;
                case RULE_EDIT -> source.action() == AuxiliaryRuleOperationReceipts.Action.RULE_EDIT;
                case RULE_COPY -> source.action() == AuxiliaryRuleOperationReceipts.Action.RULE_COPY;
                case RULE_APPLY -> source.action() == AuxiliaryRuleOperationReceipts.Action.RULE_TEMPLATE_APPLY;
                case RULE_STATUS -> source.action() == AuxiliaryRuleOperationReceipts.Action.RULE_STATUS;
                case RULE_DELETE -> source.action() == AuxiliaryRuleOperationReceipts.Action.RULE_DELETE;
                default -> false;
            };
            if (!matches || writeRoute == null || !claimedOperations.isEmpty()) {
                throw new TenantLifecycleFenceException("辅助规则收据缺少原动作能力");
            }
            return receipts.locked(source, writeRoute, sessions);
        }

        public long getExternalSuggestionTargetValueId() {
            verifyCurrent();
            if (action != Action.EXTERNAL_SUGGESTION_RECHECK || externalAuxiliaryLookup == null) {
                throw new TenantLifecycleFenceException("外部建议目标读取用途无效");
            }
            return externalAuxiliaryLookup.getTargetValueId();
        }
        public Long getOperatorUserId() {
            verifyCurrent();
            if (writeRoute == null) throw new TenantLifecycleFenceException("辅助操作主体不可核实");
            long userId = permissions.currentPrincipal().userId();
            if (userId <= 0) throw new TenantLifecycleFenceException("辅助操作主体无效");
            return userId;
        }

        public long requireValueImportOperator(SqlSessionTemplate sessions) {
            verifyCurrent();
            if (action != Action.VALUE_IMPORT || writeRoute == null || !claimedOperations.isEmpty()) {
                throw new TenantLifecycleFenceException("辅助值导入批次缺少原导入动作");
            }
            writeRoute.getTenantId();
            var principal = permissions.currentPrincipal();
            if (principal.isCrossTenant() || !tenantCode.equals(principal.tenantCode())
                || !tenantCode.equals(principal.homeTenantCode())) {
                throw new TenantLifecycleFenceException("辅助值导入主体与原企业不一致");
            }
            writeRoute.requireMapperSession(sessions);
            permissions.requireCurrentHomeAction(action.permission, tenantCode);
            writeRoute.requireMapperSession(sessions);
            return getOperatorUserId();
        }

        public String getValueImportBatchTable(SqlOperation operation) {
            return switch (operation) {
                case VALUE_IMPORT_BATCH_SCHEMA, VALUE_IMPORT_BATCH_SELECT, VALUE_IMPORT_BATCH_INSERT,
                    VALUE_IMPORT_BATCH_UPDATE -> table(operation);
                default -> throw new TenantLifecycleFenceException("辅助值导入批次表不属于原导入动作");
            };
        }

        void requireCompleteRuleStatus() {
            verifyCurrent();
            if (action != Action.RULE_STATUS || writeRoute == null || !claimedOperations.isEmpty()) {
                throw new TenantLifecycleFenceException("辅助规则启停缺少原状态动作能力");
            }
            permissions.requireCurrentHomeAction(action.permission, tenantCode);
        }

        void requireCompleteRuleDeletion() {
            verifyCurrent();
            if (action != Action.RULE_DELETE || writeRoute == null || !claimedOperations.isEmpty()) {
                throw new TenantLifecycleFenceException("辅助规则删除缺少原删除动作能力");
            }
            permissions.requireCurrentHomeAction(action.permission, tenantCode);
        }

        private String table(SqlOperation required) {
            verifyCurrent();
            if (!claimedOperations.contains(required) || !action.operations.contains(required)) {
                throw new TenantLifecycleFenceException("辅助固定表不属于当前原动作");
            }
            if (externalAuxiliaryLookup != null) return externalAuxiliaryLookup.getAuxiliaryValueTable();
            return tenantCode.toLowerCase(Locale.ROOT) + "_" + required.logicalTable;
        }

        private boolean permitsRuleBinding() {
            verifyCurrent();
            return switch (action) {
                case RULE_APPLY, RULE_TEMPLATE_PREVIEW, RULE_CREATE, RULE_EDIT, RULE_COPY, RULE_STATUS, RULE_DELETE, RULE_VALIDATE, RULE_VIEW -> true;
                default -> false;
            };
        }

        void recheckRuleValidation() {
            recheckRuleRead(Action.RULE_VALIDATE, "辅助规则影响读取缺少原校验动作");
        }

        void recheckRuleList() {
            recheckRuleRead(Action.RULE_VIEW, "辅助规则列表缺少原查看动作");
        }

        private void recheckRuleRead(Action expected, String missingActionMessage) {
            verifyCurrent();
            if (action != expected || route == null || !claimedOperations.isEmpty()) {
                throw new TenantLifecycleFenceException(missingActionMessage);
            }
            permissions.requireCurrentHomeAction(action.permission, tenantCode);
        }

        private boolean isActive() { return active; }

        private ReferenceAccess referenceForValue(long valueId, String dimCode) {
            verifyCurrent();
            if (!hasValueReferenceRoute() || valueId <= 0 || dimCode == null || dimCode.isBlank()
                || !claimedOperations.isEmpty()) {
                throw new TenantLifecycleFenceException("外部映射引用读取不属于当前辅助值动作");
            }
            return new ReferenceAccess(this, valueId, dimCode, Thread.currentThread());
        }

        private void requireCurrentJdbcConnection(DataSource dataSource, Connection connection) {
            verifyCurrent();
            if (!hasValueReferenceRoute() || !claimedOperations.contains(SqlOperation.EXTERNAL_MAPPING_REFERENCE)) {
                throw new TenantLifecycleFenceException("外部映射引用读取不属于当前辅助值SQL");
            }
            if (action == Action.VALUE_USAGE) route.requireCurrentTransactionConnection(dataSource, connection);
            else writeRoute.requireCurrentTransactionConnection(dataSource, connection);
        }

        private boolean hasValueReferenceRoute() {
            return (action == Action.VALUE_DELETE && writeRoute != null) || (action == Action.VALUE_USAGE && route != null);
        }

        private void verifyCurrent() {
            if (!active) throw new TenantLifecycleFenceException("辅助持久化能力已关闭");
            String currentTenant;
            if (externalAuxiliaryLookup != null) {
                currentTenant = externalAuxiliaryLookup.getTenantCode();
            } else if (route != null) {
                currentTenant = route.getTenantCode();
            } else if (writeRoute != null) {
                currentTenant = writeRoute.getTenantCode();
            } else if (provisioning != null) {
                provisioning.requireTenantCode(tenantCode);
                provisioning.getTenantId();
                currentTenant = provisioning.tenantCode();
            } else {
                throw new TenantLifecycleFenceException("辅助持久化能力来源缺失");
            }
            if (!tenantCode.equals(currentTenant)) throw new TenantLifecycleFenceException("辅助持久化企业身份已改变");
            if (initializationParent != null) {
                initializationParent.requireInitializationComponentAccess(InitializationComponent.AUXILIARY_TYPES);
            } else if (action.permission != null) permissions.require(action.permission);
        }

        @Override public void close() {
            active = false;
            claimedOperations = Set.of();
            if (externalAuxiliaryLookup != null) externalAuxiliaryLookup.close();
        }
    }

    /** 仅在值删除原SQL事务中有效、绑定单一辅助值的外部映射引用读取能力。 */
    public static final class ReferenceAccess implements AutoCloseable {
        private final Access parent;
        private final long valueId;
        private final String dimCode;
        private final Thread owner;
        private boolean active = true;

        private ReferenceAccess(Access parent, long valueId, String dimCode, Thread owner) {
            this.parent = parent;
            this.valueId = valueId;
            this.dimCode = dimCode;
            this.owner = owner;
        }

        public <T> T execute(Supplier<T> statement) {
            requireCurrent();
            return parent.execute(SqlOperation.EXTERNAL_MAPPING_REFERENCE, statement);
        }

        public void requireCurrentJdbcConnection(DataSource dataSource, Connection connection) {
            requireCurrent();
            parent.requireCurrentJdbcConnection(dataSource, connection);
        }

        public String tenantCode() { requireCurrent(); return parent.getTenantCode(); }
        public long valueId() { requireCurrent(); return valueId; }
        public String dimCode() { requireCurrent(); return dimCode; }

        private void requireCurrent() {
            if (!active || owner != Thread.currentThread() || !parent.isActive()) {
                throw new TenantLifecycleFenceException("外部映射引用能力已失效");
            }
            parent.verifyCurrent();
        }

        @Override public void close() { active = false; }
    }

    /** 与原写入Access同生命周期、不可由调用方构造的年度版本事实快照。 */
    static final class TrustedAuxiliaryRuleBinding {
        private final Access access;
        private final String versionCode;
        private final int originYear;
        private final List<AccountingSubjectVersionMapper.AuxiliaryYearVersionFact> yearVersions;
        private final List<AccountingSubjectVersionMapper.AuxiliaryYearEventFact> yearEvents;
        private final List<AccountingSubjectMapper.AuxiliarySubjectFact> subjects;

        private TrustedAuxiliaryRuleBinding(Access access, String versionCode, int originYear,
            List<AccountingSubjectVersionMapper.AuxiliaryYearVersionFact> yearVersions,
            List<AccountingSubjectVersionMapper.AuxiliaryYearEventFact> yearEvents,
            List<AccountingSubjectMapper.AuxiliarySubjectFact> subjects) {
            this.access = access;
            this.versionCode = versionCode;
            this.originYear = originYear;
            this.yearVersions = List.copyOf(yearVersions);
            this.yearEvents = List.copyOf(yearEvents);
            this.subjects = List.copyOf(subjects);
        }

        private void requireCurrent(Access requestedAccess) {
            if (requestedAccess == null || requestedAccess != access || !access.isActive()) {
                throw new TenantLifecycleFenceException("辅助规则年度绑定不属于当前原动作生命周期");
            }
        }

        String versionCode(Access requestedAccess) { requireCurrent(requestedAccess); return versionCode; }
        int originYear(Access requestedAccess) { requireCurrent(requestedAccess); return originYear; }
        List<AccountingSubjectVersionMapper.AuxiliaryYearVersionFact> yearVersions(Access requestedAccess) {
            requireCurrent(requestedAccess); return yearVersions;
        }
        List<AccountingSubjectVersionMapper.AuxiliaryYearEventFact> yearEvents(Access requestedAccess) {
            requireCurrent(requestedAccess); return yearEvents;
        }
        List<AccountingSubjectMapper.AuxiliarySubjectFact> subjects(Access requestedAccess) {
            requireCurrent(requestedAccess); return subjects;
        }
        boolean hasDifferentYearEvent(Access requestedAccess) {
            requireCurrent(requestedAccess);
            return yearEvents.stream().anyMatch(event -> event.year() != originYear);
        }
        Integer uniqueBoundYear(Access requestedAccess) {
            requireCurrent(requestedAccess);
            if (yearVersions.size() != 1 || hasDifferentYearEvent(requestedAccess)) return null;
            return yearVersions.getFirst().year();
        }
        List<AccountingSubjectMapper.AuxiliarySubjectFact> subjectsForBoundYear(Access requestedAccess) {
            Integer year = uniqueBoundYear(requestedAccess);
            if (year == null) return List.of();
            return subjects(requestedAccess).stream().filter(subject -> subject.year() == year).toList();
        }
    }
}
