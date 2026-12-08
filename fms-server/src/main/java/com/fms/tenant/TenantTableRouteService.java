package com.fms.tenant;

import org.springframework.transaction.TransactionDefinition;

import com.fms.auth.AuthUserRepository;
import com.fms.auth.CurrentTenantMemberReader;
import com.fms.auth.CurrentTenantUserFactsReader;
import com.fms.auth.PlatformIdentityAuthorizationReader;
import com.fms.audit.TenantBusinessAuditWriter;
import com.fms.asset.AssetCategoryStatusReceipts;
import com.fms.voucher.VoucherSelectedExportReceipts;
import com.fms.asset.AssetDepreciationScheduler;
import com.fms.common.exception.BusinessException;
import com.fms.crossauth.CrossTenantAuthorizationService;
import com.fms.crossauth.CrossTenantLifecycleLockCoordinator;
import com.fms.external.ExternalApiPrincipal;
import com.fms.external.ExternalDocumentCommandService.VoucherReadTarget;
import com.fms.external.ExternalDocumentCommandService.VoucherWritePurpose;
import com.fms.external.ExternalDocumentCommandService.VoucherWriteTarget;
import com.fms.external.ExternalDocumentCommandService.AuxiliaryLookupTarget;
import com.fms.fund.FundVoucherAutomationScheduler;
import com.fms.period.AccountingPeriodScheduler;
import com.fms.printtemplate.PrintInitializationPlan;
import com.fms.security.JwtUserPrincipal;
import com.fms.subject.AccountingSubjectMapper;
import com.fms.subject.AccountingSubjectRow;
import com.fms.subject.AccountingSubjectVersionMapper;
import com.fms.subject.AccountingSubjectYearVersionRow;
import com.fms.subject.SubjectYearVersionMissingException;
import com.fms.voucher.VoucherCoreMapper.IssuedVoucherBusinessNumber;
import java.time.YearMonth;
import java.time.Instant;
import java.util.Arrays;
import java.util.Locale;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import com.fms.tenant.PlatformPrintTemplateLockMapper.LockedTemplateRow;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.datasource.ConnectionHolder;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/** 身份路由与 Mapper 技术无关；物理前缀只从公共目录取得。 */
@Service
public class TenantTableRouteService {
    private static final Set<String> SUBJECT_REFERENCE_READ_TABLES = Set.of(
        "accounting_subject", "accounting_period", "voucher", "voucher_entry", "initial_balance",
        "initial_balance_detail", "initial_balance_year_state", "initial_balance_combo", "initial_balance_combo_value",
        "voucher_entry_template", "voucher_entry_template_line", "voucher_template",
        "voucher_generation_snapshot", "fund_voucher_rule", "accounting_period_rule", "asset_category",
        "depreciation_batch", "depreciation_record", "fund_account", "auxiliary_rule", "report_template",
        "report_template_line", "report_template_version", "financial_report_snapshot"
    );

    public enum BusinessSqlOperation { SELECT, INSERT, UPDATE, DELETE }

    /** 真实调度入口签发的两种任务路由用途。 */
    public enum ScheduledTaskKind { ASSET_DEPRECIATION, FUND_AUTO_VOUCHER, ACCOUNTING_PERIOD_BACKFILL }

    /** 站内通知内部发布来源；每项只可发布其既有通知类型。 */
    public enum NoticePublishSource {
        VOUCHER, CROSS_AUTHORIZATION, PERIOD_CLOSED, PERIOD_CLOSE_FAILED, FORMAL_REPORTS,
        TENANT_INITIALIZATION, CLOSING_REMINDER, DEPRECIATION_PENDING, PASSWORD_EXPIRATION,
        EXTERNAL_DOCUMENT, EXTERNAL_OUTBOX, WECOM_BINDING_REVIEW, RETENTION, DELIVERY_RECOVERY
    }

    /** 固定通知表组SQL操作；每条Mapper语句只声明一个封闭用途。 */
    public enum NoticeSqlOperation {
        EVENT_LOOKUP, NOTICE_INSERT, PREFERENCE_LOOKUP, RETENTION_SELECT, RETENTION_DELETE,
        INTENT_LOOKUP, INTENT_INSERT, RECEIPT_LOOKUP, RECEIPT_INSERT,
        DELIVERY_TASK_INSERT, DELIVERY_RECOVERY_SELECT, DELIVERY_METRICS, DELIVERY_RECOVER_CLAIMED, DELIVERY_MARK_UNKNOWN, DELIVERY_RECORD_RECOVERY,
        DELIVERY_CLAIM_SELECT, DELIVERY_ATTEMPT_INSERT, DELIVERY_ATTEMPT_SELECT, DELIVERY_CLAIM_UPDATE,
        DELIVERY_PERMIT_ATTEMPT, DELIVERY_PERMIT_TASK, DELIVERY_RESULT_ATTEMPT, DELIVERY_RESULT_TASK, DELIVERY_BLOCK_TASK,
        RECIPIENT_SINGLE_LOOKUP, RECIPIENT_LIST, RECIPIENT_USERNAME_LOOKUP, RECIPIENT_WECOM_BINDING, RECIPIENT_ROLE_LOOKUP,
        CLOSING_PERIOD_SELECT, DELIVERY_PERIOD_SOURCE_SELECT, DELIVERY_VOUCHER_SOURCE_SELECT,
        DELIVERY_FIXED_EVENT_SOURCE_SELECT
    }

    /** 固定Mapper在本条SQL的唯一原始入口声明每张表的动词；Route不解析SQL或限制列。 */
    public record BusinessTableAccess(String logicalTable, BusinessSqlOperation operation) {
        public BusinessTableAccess {
            if (logicalTable == null || logicalTable.isBlank() || operation == null) throw actionFailure();
        }
        public static BusinessTableAccess select(String logicalTable) {
            return new BusinessTableAccess(logicalTable, BusinessSqlOperation.SELECT);
        }
        public static BusinessTableAccess insert(String logicalTable) {
            return new BusinessTableAccess(logicalTable, BusinessSqlOperation.INSERT);
        }
        public static BusinessTableAccess update(String logicalTable) {
            return new BusinessTableAccess(logicalTable, BusinessSqlOperation.UPDATE);
        }
        public static BusinessTableAccess delete(String logicalTable) {
            return new BusinessTableAccess(logicalTable, BusinessSqlOperation.DELETE);
        }
    }

    private static Map<String, Set<BusinessSqlOperation>> sqlAccess(String selects, String inserts,
        String updates, String deletes) {
        var access = new java.util.LinkedHashMap<String, java.util.EnumSet<BusinessSqlOperation>>();
        addSqlAccess(access, selects, BusinessSqlOperation.SELECT);
        addSqlAccess(access, inserts, BusinessSqlOperation.INSERT);
        addSqlAccess(access, updates, BusinessSqlOperation.UPDATE);
        addSqlAccess(access, deletes, BusinessSqlOperation.DELETE);
        var result = new java.util.LinkedHashMap<String, Set<BusinessSqlOperation>>();
        access.forEach((table, operations) -> result.put(table, Set.copyOf(operations)));
        return java.util.Collections.unmodifiableMap(result);
    }

    private static void addSqlAccess(Map<String, java.util.EnumSet<BusinessSqlOperation>> access, String tables,
        BusinessSqlOperation operation) {
        if (tables == null || tables.isBlank()) return;
        for (String table : tables.trim().split("\\s+")) {
            if (table.isBlank()) continue;
            access.computeIfAbsent(table, ignored -> java.util.EnumSet.noneOf(BusinessSqlOperation.class)).add(operation);
        }
    }

    private static Set<String> sqlTables(Map<String, Set<BusinessSqlOperation>> access) {
        return Set.copyOf(access.keySet());
    }

    private static final String VOUCHER_COMBINATION_TABLES = " voucher_entry_combination voucher_entry_combination_value";
    private static final String VOUCHER_NUMBER_TABLE = " business_number_reservation";
    private static final String ENTRY_TEMPLATE_TABLES =
        "voucher_entry_template voucher_entry_template_line voucher_entry_template_aux";
    private static final String VOUCHER_TABLES = "voucher voucher_entry voucher_entry_auxiliary " +
        "voucher_entry_source_line voucher_summary voucher_type voucher_template " +
        "voucher_generation_snapshot business_voucher_link" + VOUCHER_COMBINATION_TABLES + VOUCHER_NUMBER_TABLE;

    private static final String CASH_FLOW_CATALOG_TABLES = "report_generation_rule report_template report_template_line " +
        "platform_system_report_template platform_system_report_template_line";
    private static final Set<String> CASH_FLOW_PUBLIC_TABLES = Set.of(
        "platform_system_report_template", "platform_system_report_template_line");
    private static final Set<String> CASH_FLOW_TABLES = Set.of(CASH_FLOW_CATALOG_TABLES.split(" "));

    private static final Set<String> EXTERNAL_DOCUMENT_VOUCHER_READ_TABLES = Set.of(
        "voucher", "voucher_entry", "voucher_entry_auxiliary", "voucher_entry_source_line", "business_number_reservation"
    );

    private static final Map<String, Set<BusinessSqlOperation>> EXTERNAL_VOUCHER_WRITE_SQL_ACCESS = sqlAccess(
        "voucher voucher_entry voucher_entry_auxiliary voucher_entry_source_line business_voucher_link voucher_summary voucher_type audit_identity_guard"
            + VOUCHER_COMBINATION_TABLES + VOUCHER_NUMBER_TABLE,
        "voucher voucher_entry voucher_entry_auxiliary voucher_entry_source_line audit_event voucher_summary"
            + VOUCHER_COMBINATION_TABLES + VOUCHER_NUMBER_TABLE,
        "voucher business_voucher_link voucher_summary" + VOUCHER_NUMBER_TABLE,
        "voucher_entry voucher_entry_auxiliary voucher_entry_source_line" + VOUCHER_COMBINATION_TABLES
    );

    private static Map<String, Set<BusinessSqlOperation>> voucherCreateSqlAccess() {
        return sqlAccess(VOUCHER_TABLES + " accounting_period accounting_period_enabled voucher_correction voucher_correction_range",
            "voucher voucher_entry voucher_entry_auxiliary voucher_entry_source_line " +
                "voucher_summary " +
                "voucher_type voucher_template voucher_generation_snapshot " +
                "business_voucher_link voucher_correction voucher_correction_range" + VOUCHER_COMBINATION_TABLES + VOUCHER_NUMBER_TABLE,
            "voucher_summary voucher_correction_range" + VOUCHER_NUMBER_TABLE, "");
    }

    private static Map<String, Set<BusinessSqlOperation>> voucherEditSqlAccess() {
        return sqlAccess(VOUCHER_TABLES + " accounting_period accounting_period_enabled",
            "voucher_entry voucher_entry_auxiliary voucher_entry_source_line voucher_generation_snapshot" + VOUCHER_COMBINATION_TABLES,
            "voucher voucher_entry voucher_summary voucher_type voucher_template business_voucher_link voucher_generation_snapshot",
            "voucher_entry voucher_entry_auxiliary voucher_entry_source_line" + VOUCHER_COMBINATION_TABLES);
    }

    private static Map<String, Set<BusinessSqlOperation>> voucherStateSqlAccess(boolean posting, boolean correction) {
        String selects = "voucher voucher_entry voucher_entry_auxiliary voucher_entry_source_line business_voucher_link " +
            "accounting_period accounting_period_enabled" + (posting ? " voucher_type" : "")
            + VOUCHER_COMBINATION_TABLES + VOUCHER_NUMBER_TABLE;
        return sqlAccess(selects + (correction ? " voucher_correction voucher_correction_range" : ""), "",
            "voucher business_voucher_link" + (correction ? " voucher_correction_range" : ""), "");
    }

    private static Map<String, Set<BusinessSqlOperation>> voucherRestoreSqlAccess() {
        var access = new java.util.HashMap<>(voucherStateSqlAccess(false, true));
        access.put("voucher_correction_range", Set.of(BusinessSqlOperation.SELECT));
        access.put("voucher_generation_snapshot", Set.of(BusinessSqlOperation.SELECT));
        return Map.copyOf(access);
    }

    private static Set<String> enterpriseSqlTables(Map<String, Set<BusinessSqlOperation>> access,
        Set<String> platformTables) {
        var tables = new java.util.HashSet<>(access.keySet());
        tables.removeAll(platformTables);
        return Set.copyOf(tables);
    }

    private static final Map<String, Set<BusinessSqlOperation>> REPORT_INITIALIZATION_SINGLE_SQL = sqlAccess(
        "platform_system_report_template platform_system_report_template_line " +
            "platform_system_report_template_version report_template report_template_line " +
            "report_template_version report_generation_rule audit_event audit_identity_guard",
        "report_template report_template_line report_template_version report_generation_rule audit_event",
        "report_template", "");
    private static final Map<String, Set<BusinessSqlOperation>> REPORT_INITIALIZATION_PACKAGE_READ_SQL = sqlAccess(
        "report_template report_template_line report_template_version report_generation_rule", "", "", "");

    private final DataSource source;
    private final TenantDirectoryMapper directory;
    private final AuthUserRepository users;
    private final TenantLifecycleFenceRepository fences;
    private final CrossTenantLifecycleLockCoordinator crossLocks;
    private final CrossTenantAuthorizationService crossAccess;
    private final TenantAccessPolicy managementAccess;
    private final CurrentTenantMemberReader currentMembers;
    private final CurrentTenantUserFactsReader currentTenantUsers;
    private final PlatformIdentityAuthorizationReader platformIdentities;
    private final PlatformPrintTemplateLockMapper platformPrintLocks;
    private final AccountingSubjectVersionMapper subjectVersions;
    private final TenantConfigMapper tenantConfigs;
    private final PlatformIdentityAuditMapper platformIdentityAudit;
    private org.mybatis.spring.SqlSessionTemplate platformBusinessAuditSessions;
    private PlatformCreationArchivePrefetcher platformArchivePrefetcher;
    private com.fms.auth.CurrentTenantEffectivePermissionsReader printPermissionReader;

    @Autowired
    void setPrintPermissionReader(com.fms.auth.CurrentTenantEffectivePermissionsReader reader) {
        this.printPermissionReader = Objects.requireNonNull(reader);
    }

    @Autowired
    void setPlatformBusinessAuditSessions(org.mybatis.spring.SqlSessionTemplate sessions) {
        this.platformBusinessAuditSessions = Objects.requireNonNull(sessions);
    }

    @Autowired
    void setPlatformArchivePrefetcher(PlatformCreationArchivePrefetcher prefetcher) {
        this.platformArchivePrefetcher = Objects.requireNonNull(prefetcher);
    }

    public TenantTableRouteService(DataSource source, TenantDirectoryMapper directory, AuthUserRepository users,
        TenantLifecycleFenceRepository fences, CrossTenantLifecycleLockCoordinator crossLocks,
        CrossTenantAuthorizationService crossAccess, TenantAccessPolicy managementAccess,
        CurrentTenantMemberReader currentMembers, PlatformPrintTemplateLockMapper platformPrintLocks,
        AccountingSubjectVersionMapper subjectVersions, TenantConfigMapper tenantConfigs,
        CurrentTenantUserFactsReader currentTenantUsers,
        PlatformIdentityAuthorizationReader platformIdentities) {
        this(source, directory, users, fences, crossLocks, crossAccess, managementAccess, currentMembers,
            platformPrintLocks, subjectVersions, tenantConfigs, currentTenantUsers, platformIdentities, null);
    }

    @Autowired
    public TenantTableRouteService(DataSource source, TenantDirectoryMapper directory, AuthUserRepository users,
        TenantLifecycleFenceRepository fences, CrossTenantLifecycleLockCoordinator crossLocks,
        CrossTenantAuthorizationService crossAccess, TenantAccessPolicy managementAccess,
        CurrentTenantMemberReader currentMembers, PlatformPrintTemplateLockMapper platformPrintLocks,
        AccountingSubjectVersionMapper subjectVersions, TenantConfigMapper tenantConfigs,
        CurrentTenantUserFactsReader currentTenantUsers,
        PlatformIdentityAuthorizationReader platformIdentities,
        PlatformIdentityAuditMapper platformIdentityAudit) {
        this.source = source;
        this.directory = directory;
        this.users = users;
        this.fences = fences;
        this.crossLocks = crossLocks;
        this.crossAccess = crossAccess;
        this.managementAccess = managementAccess;
        this.currentMembers = currentMembers;
        this.currentTenantUsers = currentTenantUsers;
        this.platformIdentities = platformIdentities;
        this.platformPrintLocks = java.util.Objects.requireNonNull(platformPrintLocks);
        this.subjectVersions = subjectVersions;
        this.tenantConfigs = tenantConfigs;
        this.platformIdentityAudit = platformIdentityAudit;
    }

    public TenantTableRouteService(DataSource source, TenantDirectoryMapper directory, AuthUserRepository users,
        TenantLifecycleFenceRepository fences, CrossTenantLifecycleLockCoordinator crossLocks,
        CrossTenantAuthorizationService crossAccess, TenantAccessPolicy managementAccess,
        CurrentTenantMemberReader currentMembers, PlatformPrintTemplateLockMapper platformPrintLocks,
        AccountingSubjectVersionMapper subjectVersions, TenantConfigMapper tenantConfigs) {
        this(source, directory, users, fences, crossLocks, crossAccess, managementAccess, currentMembers,
            platformPrintLocks, subjectVersions, tenantConfigs, null, null);
    }

    public TenantTableRouteService(DataSource source, TenantDirectoryMapper directory, AuthUserRepository users,
        TenantLifecycleFenceRepository fences, CrossTenantLifecycleLockCoordinator crossLocks,
        CrossTenantAuthorizationService crossAccess, TenantAccessPolicy managementAccess,
        CurrentTenantMemberReader currentMembers, PlatformPrintTemplateLockMapper platformPrintLocks,
        AccountingSubjectVersionMapper subjectVersions) {
        this(source, directory, users, fences, crossLocks, crossAccess, managementAccess, currentMembers,
            platformPrintLocks, subjectVersions, null, null, null);
    }

    public TenantTableRouteService(DataSource source, TenantDirectoryMapper directory, AuthUserRepository users,
        TenantLifecycleFenceRepository fences, CrossTenantLifecycleLockCoordinator crossLocks,
        CrossTenantAuthorizationService crossAccess, TenantAccessPolicy managementAccess,
        CurrentTenantMemberReader currentMembers, PlatformPrintTemplateLockMapper platformPrintLocks) {
        this(source, directory, users, fences, crossLocks, crossAccess, managementAccess, currentMembers,
            platformPrintLocks, null, null, null, null);
    }

    public PrintViewScope currentPrintView(String tenant) {
        return new PrintViewScope(openAction(tenant, ActionPurpose.PRINT_VIEW, null, 0));
    }

    public PrintUseScope currentPrintUse(String tenant, String templateCode) {
        return new PrintUseScope(openAction(tenant, ActionPurpose.PRINT_USE, templateCode, 0, true));
    }

    public PrintManageScope currentPrintManage(String tenant) {
        return new PrintManageScope(openAction(tenant, ActionPurpose.PRINT_MANAGE, null, 0),
            platformBusinessAuditSessions, fences);
    }

    public PrintManageScope currentPrintManageWrite(String tenant) {
        return new PrintManageScope(openAction(tenant, ActionPurpose.PRINT_MANAGE, null, 0, true),
            platformBusinessAuditSessions, fences);
    }

    public PrintManageScope currentPrintCopy(String tenant, String sourceTemplateCode) {
        return new PrintManageScope(openAction(tenant, ActionPurpose.PRINT_COPY, sourceTemplateCode, 0),
            platformBusinessAuditSessions, fences);
    }

    public PrintManageScope currentPrintMasterCreate(String tenant, Long systemSourceId) {
        if (systemSourceId != null && systemSourceId <= 0) throw actionFailure();
        return new PrintManageScope(openAction(tenant, ActionPurpose.PRINT_CREATE, null, 0, true, systemSourceId),
            platformBusinessAuditSessions, fences);
    }

    public SubjectVersionSummaryScope currentSubjectVersionSummary(String tenant, int year) {
        return new SubjectVersionSummaryScope(openAction(tenant, ActionPurpose.SUBJECT_SUMMARY, null, year));
    }

    public enum SubjectViewAction {
        TREE("subject:view"), REFERENCE("subject:reference"), EXPORT("subject:export"),
        ENABLE_PRECHECK("subject:version_manage"), DELETE_PRECHECK("subject:delete");
        private final String permission;
        SubjectViewAction(String permission) { this.permission = permission; }
        private boolean allowsTable(String logicalName) {
            return logicalName != null && (logicalName.equals("accounting_subject_year_version")
                || logicalName.equals("accounting_subject_version") || logicalName.equals("accounting_subject")
                || (this == TREE || this == EXPORT) && logicalName.equals("auxiliary_rule"));
        }
    }

    public enum SubjectContentWriteAction {
        CREATE("subject:create"), EDIT("subject:edit"), STATUS("subject:status"),
        IMPORT("subject:import"), DELETE("subject:delete");

        private final String permission;
        SubjectContentWriteAction(String permission) { this.permission = permission; }

        private boolean allowsSql(String table, BusinessSqlOperation operation) {
            if (table == null || operation == null) return false;
            if ("business_import_batch".equals(table)) return this == IMPORT && operation != BusinessSqlOperation.DELETE;
            if ("schema_version".equals(table)) return this == IMPORT && operation == BusinessSqlOperation.SELECT;
            if ("accounting_subject_version".equals(table)
                || "accounting_subject_year_version".equals(table)) {
                return operation == BusinessSqlOperation.SELECT;
            }
            if ("accounting_subject_change".equals(table)) {
                return operation == BusinessSqlOperation.INSERT || operation == BusinessSqlOperation.SELECT;
            }
            if (!"accounting_subject".equals(table)) return false;
            return switch (this) {
                case CREATE -> operation == BusinessSqlOperation.SELECT || operation == BusinessSqlOperation.INSERT
                    || operation == BusinessSqlOperation.UPDATE;
                case EDIT, STATUS -> operation == BusinessSqlOperation.SELECT || operation == BusinessSqlOperation.UPDATE;
                case IMPORT -> operation == BusinessSqlOperation.SELECT || operation == BusinessSqlOperation.INSERT
                    || operation == BusinessSqlOperation.UPDATE;
                case DELETE -> operation == BusinessSqlOperation.SELECT || operation == BusinessSqlOperation.DELETE
                    || operation == BusinessSqlOperation.UPDATE;
            };
        }
    }

    public enum SubjectVersionManageAction { CREATE, COPY, UPDATE, DELETE, ENABLE, DISABLE, ARCHIVE }

    public enum SystemSubjectPresetAction {
        VIEW("subject:version_view"), COPY_DRAFT("subject:system_template_manage"),
        PUBLISH("subject:system_template_manage"), CANCEL_PUBLISH("subject:system_template_manage"),
        DRAFT_CONTENT("subject:system_template_manage"), FIXED_PUBLISH("subject:system_template_manage");

        private final String permission;
        SystemSubjectPresetAction(String permission) { this.permission = permission; }

        private boolean allowsSql(String table, BusinessSqlOperation operation) {
            if (table == null || operation == null) return false;
            return switch (this) {
                case VIEW -> ("system_accounting_subject_template".equals(table)
                    || "platform_system_subject_version".equals(table)
                    || "platform_system_subject_change".equals(table))
                    && operation == BusinessSqlOperation.SELECT;
                case COPY_DRAFT, FIXED_PUBLISH -> switch (table) {
                    case "system_accounting_subject_template", "platform_system_subject_version" ->
                        operation == BusinessSqlOperation.SELECT || operation == BusinessSqlOperation.INSERT;
                    case "platform_system_subject_change" -> operation == BusinessSqlOperation.SELECT
                        || operation == BusinessSqlOperation.INSERT;
                    default -> false;
                };
                case DRAFT_CONTENT -> switch (table) {
                    case "system_accounting_subject_template" -> operation == BusinessSqlOperation.SELECT
                        || operation == BusinessSqlOperation.INSERT || operation == BusinessSqlOperation.UPDATE;
                    case "platform_system_subject_change" -> operation == BusinessSqlOperation.SELECT
                        || operation == BusinessSqlOperation.INSERT;
                    case "platform_system_subject_version" -> operation == BusinessSqlOperation.SELECT;
                    default -> false;
                };
                case PUBLISH, CANCEL_PUBLISH -> "system_accounting_subject_template".equals(table)
                    || "platform_system_subject_change".equals(table)
                    ? operation == BusinessSqlOperation.SELECT
                    : "platform_system_subject_version".equals(table)
                        && (operation == BusinessSqlOperation.SELECT || operation == BusinessSqlOperation.UPDATE);
            };
        }
    }

    public SubjectContentWriteScope currentSubjectContentWrite(BusinessWriteRoute route,
        SubjectContentWriteAction action) {
        if (action == null) throw actionFailure();
        return new SubjectContentWriteScope(openSubjectWriteCore(route, ActionPurpose.subjectContent(action)), action);
    }

    public SubjectVersionManageScope currentSubjectVersionManage(BusinessWriteRoute route,
        SubjectVersionManageAction action) {
        if (action == null) throw actionFailure();
        return new SubjectVersionManageScope(openSubjectWriteCore(route, ActionPurpose.subjectVersion(action)), action);
    }

    /** 仅供已认证本企业用户的手工初始化；企业创建仍使用 ProvisioningContext。 */
    public SubjectInitializationScope currentSubjectInitialization(BusinessWriteRoute route) {
        return new SubjectInitializationScope(openSubjectWriteCore(route, ActionPurpose.SUBJECT_INITIALIZE));
    }

    /** 首期期间创建沿已核的MANAGE或十二月CLOSE父作用域续用科目。 */
    public SubjectInitializationScope currentSubjectInitializationForPeriod(com.fms.period.AccountingPeriodService.YearCreation creation) {
        if (creation == null) throw actionFailure();
        PeriodBusinessScope parent = creation.scope();
        if (parent.action != creation.action() || parent.core.writeRoute == null
            || (parent.action != PeriodBusinessAction.MANAGE && parent.action != PeriodBusinessAction.CLOSE)) {
            throw actionFailure();
        }
        parent.checkCurrentAction();
        BusinessWriteRoute route = parent.core.writeRoute;
        route.requireAccountingHomeWrite();
        String tenantCode = parent.getTenantCode();
        if (!tenantCode.equals(route.getTenantCode()) || parent.core.binding != route.route.binding) {
            throw actionFailure();
        }
        ActionCore core = new ActionCore(parent.core.binding, ActionPurpose.SUBJECT_INITIALIZE, tenantCode, creation.year(),
            false, route, false, parent);
        core.tablePrefix = tenantCode.toLowerCase(Locale.ROOT);
        try {
            core.checkCurrentAction();
            return new SubjectInitializationScope(core);
        } catch (RuntimeException | Error failure) {
            core.close();
            throw failure;
        }
    }

    /** 平台预置只绑定当前 system 身份、权限及事务，能力按预置读取或单一维护动作封闭。 */
    public SystemSubjectPresetScope currentSystemSubjectPreset(SystemSubjectPresetAction action) {
        if (action == null) throw actionFailure();
        RouteBinding binding = openBinding();
        ActionCore core = null;
        try {
            JwtUserPrincipal principal = binding.principal;
            ActionPurpose purpose = ActionPurpose.subjectPreset(action);
            boolean platformIdentity = !principal.isCrossTenant()
                && "system".equalsIgnoreCase(principal.tenantCode())
                && "system".equalsIgnoreCase(principal.homeTenantCode());
            if (action == SystemSubjectPresetAction.VIEW && !platformIdentity) {
                if (principal.isCrossTenant() || "system".equalsIgnoreCase(principal.tenantCode())
                    || !principal.tenantCode().equalsIgnoreCase(principal.homeTenantCode())) throw actionFailure();
                core = new ActionCore(binding, purpose, principal.homeTenantCode(), 0, true, null, false);
            } else {
                if (!platformIdentity) throw actionFailure();
                managementAccess.requireSystem(purpose.permission);
                core = new ActionCore(binding, purpose, "SYSTEM", 0, true, null, true);
            }
            binding.requireBinding();
            core.checkCurrentAction();
            return new SystemSubjectPresetScope(core, action, platformBusinessAuditSessions, platformIdentities);
        } catch (RuntimeException | Error failure) {
            if (core == null) binding.close(); else core.close();
            throw failure;
        }
    }

    public void appendSystemSubjectPresetAudit(SystemSubjectPresetScope scope,
        com.fms.subject.AccountingSubjectService.SystemSubjectPresetAuditIntent intent) {
        if (scope == null) throw actionFailure();
        scope.appendAudit(intent, null);
    }

    public SystemSubjectCopyArchive prefetchSystemSubjectCopyArchive(
        com.fms.subject.AccountingSubjectService.SystemSubjectCopyArchiveSource source) {
        if (source == null || platformArchivePrefetcher == null) throw actionFailure();
        return new SystemSubjectCopyArchive(source, platformArchivePrefetcher.prefetch(source));
    }

    public void appendSystemSubjectPresetCopyAudit(SystemSubjectPresetScope scope,
        com.fms.subject.AccountingSubjectService.SystemSubjectPresetAuditIntent intent, SystemSubjectCopyArchive archive) {
        if (scope == null || archive == null || scope.action != SystemSubjectPresetAction.COPY_DRAFT) throw actionFailure();
        scope.appendAudit(intent, archive);
    }

    public static final class SystemSubjectCopyArchive {
        private final com.fms.subject.AccountingSubjectService.SystemSubjectCopyArchiveSource source;
        private final PlatformCreationArchivePrefetcher.Prepared prepared;

        private SystemSubjectCopyArchive(com.fms.subject.AccountingSubjectService.SystemSubjectCopyArchiveSource source,
            PlatformCreationArchivePrefetcher.Prepared prepared) {
            this.source = source;
            this.prepared = prepared;
        }
    }

    private ActionCore openSubjectWriteCore(BusinessWriteRoute route, ActionPurpose purpose) {
        if (route == null || purpose == null) throw actionFailure();
        route.requireAccountingHomeWrite();
        String tenant = route.getTenantCode();
        var core = new ActionCore(route.route.binding, purpose, tenant, 0, false, route);
        core.tablePrefix = tenant.toLowerCase(Locale.ROOT);
        try {
            core.checkCurrentAction();
            return core;
        } catch (RuntimeException | Error failure) {
            core.close();
            throw failure;
        }
    }

    public static String provisioningAccountingSubjectTable(TenantService.ProvisioningContext context) {
        return provisioningSubjectTable(context, "accounting_subject");
    }

    public static String provisioningAccountingSubjectVersionTable(TenantService.ProvisioningContext context) {
        return provisioningSubjectTable(context, "accounting_subject_version");
    }

    public static String provisioningAccountingSubjectYearVersionTable(TenantService.ProvisioningContext context) {
        return provisioningSubjectTable(context, "accounting_subject_year_version");
    }

    public static String provisioningAccountingSubjectYearEventTable(TenantService.ProvisioningContext context) {
        return provisioningSubjectTable(context, "accounting_subject_year_event");
    }

    public static String provisioningAccountingSubjectChangeTable(TenantService.ProvisioningContext context) {
        return provisioningSubjectTable(context, "accounting_subject_change");
    }

    public static String provisioningSystemAccountingSubjectTable(TenantService.ProvisioningContext context) {
        return provisioningSystemSubjectTable(context, "accounting_subject");
    }

    public static String provisioningSystemAccountingSubjectVersionTable(TenantService.ProvisioningContext context) {
        return provisioningSystemSubjectTable(context, "accounting_subject_version");
    }

    public static String provisioningSystemAccountingSubjectYearVersionTable(TenantService.ProvisioningContext context) {
        return provisioningSystemSubjectTable(context, "accounting_subject_year_version");
    }

    private static String provisioningSubjectTable(TenantService.ProvisioningContext context, String suffix) {
        TenantService.ProvisioningContext.requireForMapper(context);
        return context.tenantCode().toLowerCase(Locale.ROOT) + "_" + suffix;
    }

    private static String provisioningSystemSubjectTable(TenantService.ProvisioningContext context, String suffix) {
        TenantService.ProvisioningContext.requireForMapper(context);
        return switch (suffix) {
            case "accounting_subject" -> "system_accounting_subject_template";
            case "accounting_subject_version", "accounting_subject_year_version" -> "platform_system_subject_version";
            default -> throw new IllegalArgumentException("系统科目表名无效");
        };
    }

    public SubjectReferenceReadScope currentSubjectReferenceRead(SubjectContentWriteScope parent) {
        if (parent == null) throw actionFailure();
        return new SubjectReferenceReadScope(requireSubjectReferenceParent(parent.core));
    }

    public SubjectReferenceReadScope currentSubjectReferenceRead(SubjectVersionManageScope parent) {
        if (parent == null) throw actionFailure();
        return new SubjectReferenceReadScope(requireSubjectReferenceParent(parent.core));
    }

    public SubjectReferenceReadScope currentSubjectReferenceRead(SubjectViewScope parent) {
        if (parent == null) throw actionFailure();
        return new SubjectReferenceReadScope(requireSubjectReferenceParent(parent.core));
    }

    private ActionCore requireSubjectReferenceParent(ActionCore core) {
        if (core == null || core.binding.source != source
            || !core.purpose.allowsSubjectReferenceRead()) throw actionFailure();
        core.checkCurrentAction();
        return core;
    }

    public SubjectViewScope currentSubjectView(String tenant, SubjectViewAction action) {
        if (action == null) throw actionFailure();
        return new SubjectViewScope(openHomeAction(tenant, subjectPurpose(action)));
    }

    private static final String REPORT_TEMPLATE_ENTERPRISE_TABLES = "report_template report_template_line " +
        "report_template_version report_generation_rule";
    private static final Set<String> REPORT_INITIALIZATION_READBACK_TABLES = Set.of(
        "report_template", "report_template_line", "report_template_version", "report_generation_rule");
    private static final String REPORT_PLATFORM_TEMPLATE_TABLES = "platform_system_report_template " +
        "platform_system_report_template_line platform_system_report_template_version";
    private static final Set<String> REPORT_PLATFORM_TEMPLATE_TABLE_SET = Set.of(
        "platform_system_report_template",
        "platform_system_report_template_line",
        "platform_system_report_template_version");
    private static final String REPORT_CALCULATION_TABLES = "accounting_period accounting_period_enabled " +
        "accounting_subject accounting_subject_version accounting_subject_year_version initial_balance " +
        "initial_balance_detail initial_balance_combo initial_balance_combo_value initial_balance_year_state voucher voucher_entry auxiliary_rule";
    private static final String REPORT_CALCULATION_READ_TABLES = REPORT_TEMPLATE_ENTERPRISE_TABLES + " " +
        REPORT_PLATFORM_TEMPLATE_TABLES + " " + REPORT_CALCULATION_TABLES + " cash_flow_manual_item";

    public enum ReportReadAction {
        TEMPLATE_VIEW("report:template_view", false, sqlAccess(
            "report_template report_template_line report_template_version platform_system_report_template " +
                "platform_system_report_template_line platform_system_report_template_version tenant_config accounting_period " +
                "accounting_period_enabled accounting_subject accounting_subject_version " +
                "accounting_subject_year_version", "", "", "")),
        RULE_VIEW("report:rule_view", false, sqlAccess("report_template report_generation_rule", "", "", "")),
        TEMPLATE_VERSION_VIEW("report:template_version_view", false,
            sqlAccess("report_template report_template_version", "", "", "")),
        TEMPLATE_EXPORT("report:template_export", false,
            sqlAccess("report_template platform_system_report_template", "", "", "")),
        TEMPLATE_PRINT("report:template_print", false,
            sqlAccess("report_template platform_system_report_template", "", "", "")),
        TRIAL_VIEW("report:trial_view", false, sqlAccess(
            REPORT_CALCULATION_READ_TABLES,
            "", "", "")),
        TRIAL_EXPORT("report:trial_export", false, sqlAccess(
            REPORT_CALCULATION_READ_TABLES,
            "", "", "")),
        TRIAL_PRINT("report:trial_print", false, sqlAccess("", "", "", "")),
        FORMAL_VIEW("report:formal_view", false, sqlAccess("financial_report_snapshot", "", "", "")),
        FORMAL_EXPORT("report:formal_export", false, sqlAccess("financial_report_snapshot", "", "", "")),
        FORMAL_PRINT("report:formal_print", false, sqlAccess("financial_report_snapshot", "", "", "")),
        FORMAL_GENERATE("report:formal_generate", true, sqlAccess(
            REPORT_CALCULATION_READ_TABLES + " financial_report_snapshot financial_report_event",
            "financial_report_snapshot financial_report_event", "", "")),
        FORMAL_IMPORT("report:formal_import", true, sqlAccess(
            REPORT_CALCULATION_READ_TABLES + " financial_report_snapshot financial_report_event",
            "financial_report_snapshot financial_report_event", "", "")),
        CASHFLOW_MANUAL("report:cashflow_manual", false, sqlAccess(
            REPORT_CALCULATION_READ_TABLES + " financial_report_snapshot", "", "", ""));
        private final String permission;
        private final boolean write;
        private final Map<String, Set<BusinessSqlOperation>> sqlAccess;
        ReportReadAction(String permission, boolean write, Map<String, Set<BusinessSqlOperation>> sqlAccess) {
            this.permission = permission;
            this.write = write;
            this.sqlAccess = sqlAccess;
        }
        private boolean allowsTable(String logicalName) {
            return logicalName != null && sqlAccess.containsKey(logicalName);
        }
        private boolean allowsSql(String table, BusinessSqlOperation operation) {
            return sqlAccess.getOrDefault(table, Set.of()).contains(operation);
        }
    }

    public enum ReportWriteAction {
        TEMPLATE_CREATE("report:template_create", Set.of("platform_system_report_template",
                "platform_system_report_template_line", "platform_system_report_template_version"),
            sqlAccess("report_template report_template_line report_template_version report_generation_rule tenant_config accounting_subject " +
                    "accounting_subject_version accounting_subject_year_version " +
                    "platform_system_report_template platform_system_report_template_line " +
                    "platform_system_report_template_version",
                "report_template report_template_line report_template_version report_generation_rule", "", "")),
        TEMPLATE_COPY("report:template_copy", Set.of(), sqlAccess(
            "accounting_subject accounting_subject_version accounting_subject_year_version " +
                "report_template report_template_line report_template_version",
            "report_template report_template_line report_template_version", "", "")),
        TEMPLATE_IMPORT("report:template_import", Set.of(), sqlAccess(
            "accounting_subject accounting_subject_version accounting_subject_year_version " +
                "report_template report_template_line report_template_version",
            "report_template report_template_line report_template_version", "", "")),
        TEMPLATE_DELETE("report:template_delete", Set.of(), sqlAccess("report_template report_generation_rule financial_report_snapshot",
            "", "", "report_template report_template_line report_template_version report_generation_rule")),
        TEMPLATE_EDIT("report:template_edit", Set.of(), sqlAccess(
            "accounting_subject accounting_subject_version accounting_subject_year_version " +
                "report_template report_template_line report_template_version",
            "report_template_line report_template_version", "report_template report_template_line", "report_template_line")),
        TEMPLATE_ENABLE("report:template_enable", Set.of(), sqlAccess("report_template report_generation_rule",
            "report_generation_rule", "report_template", "")),
        TEMPLATE_DISABLE("report:template_disable", Set.of(), sqlAccess("report_template", "", "report_template", "")),
        RULE_EDIT("report:rule_edit", Set.of(), sqlAccess("report_template report_template_line report_template_version report_generation_rule",
            "report_generation_rule", "report_generation_rule", "")),
        RULE_STATUS("report:rule_status", Set.of(), sqlAccess("report_template report_template_line report_generation_rule",
            "", "report_generation_rule", "")),
        FORMAL_REVIEW("report:formal_review", REPORT_PLATFORM_TEMPLATE_TABLE_SET, sqlAccess(
            REPORT_CALCULATION_READ_TABLES + " financial_report_snapshot financial_report_event",
            "financial_report_event", "financial_report_snapshot", "")),
        FORMAL_LOCK("report:formal_lock", REPORT_PLATFORM_TEMPLATE_TABLE_SET, sqlAccess(
            REPORT_CALCULATION_READ_TABLES + " financial_report_snapshot financial_report_event",
            "financial_report_event", "financial_report_snapshot", "")),
        FORMAL_UNLOCK("report:formal_unlock", Set.of(), sqlAccess(
            "financial_report_snapshot financial_report_event", "financial_report_event",
            "financial_report_snapshot", "")),
        FORMAL_VOID("report:formal_void", Set.of(), sqlAccess(
            "financial_report_snapshot financial_report_event", "financial_report_event",
            "financial_report_snapshot", "")),
        CASHFLOW_MANUAL("report:cashflow_manual", REPORT_PLATFORM_TEMPLATE_TABLE_SET, sqlAccess(
            REPORT_CALCULATION_READ_TABLES + " financial_report_snapshot cash_flow_manual_item_change",
            "cash_flow_manual_item cash_flow_manual_item_change", "cash_flow_manual_item", ""));

        private final List<String> permissions;
        private final Set<String> tables;
        private final Set<String> platformTables;
        private final Map<String, Set<BusinessSqlOperation>> sqlAccess;
        ReportWriteAction(String permission, Set<String> platformTables,
            Map<String, Set<BusinessSqlOperation>> sqlAccess) {
            this.permissions = List.of(permission);
            this.sqlAccess = sqlAccess;
            this.platformTables = Set.copyOf(platformTables);
            this.tables = enterpriseSqlTables(sqlAccess, this.platformTables);
        }
    }

    /** 公共系统报表模板的封闭写动作；每个动作只开放原有固定表及动词。 */
    public enum SystemReportTemplateWriteAction {
        COPY_DRAFT("report:template_copy", sqlAccess(
            "platform_system_report_template platform_system_report_template_line " +
                "platform_system_report_template_version system_accounting_subject_template platform_system_subject_version platform_business_audit_event platform_audit_identity_guard",
            "platform_system_report_template platform_system_report_template_line platform_business_audit_event",
            "", "")),
        EDIT_DRAFT("report:template_edit", sqlAccess(
            "platform_system_report_template platform_system_report_template_line " +
                "system_accounting_subject_template platform_system_subject_version platform_business_audit_event platform_audit_identity_guard",
            "platform_system_report_template_line platform_business_audit_event",
            "platform_system_report_template", "platform_system_report_template_line")),
        PUBLISH("report:template_publish", sqlAccess(
            "platform_system_report_template platform_system_report_template_line " +
                "platform_system_report_template_version platform_business_audit_event platform_audit_identity_guard " +
                "system_accounting_subject_template platform_system_subject_version",
            // 首次发布的主档、版本、明细和成功审计必须在同一发布事务内。
            "platform_system_report_template platform_system_report_template_version platform_system_report_template_line platform_business_audit_event",
            "platform_system_report_template", "platform_system_report_template_line")),
        REGISTER_EXPORT("report:template_export", sqlAccess(
            "platform_system_report_template platform_business_audit_event platform_audit_identity_guard",
            "platform_business_audit_event", "", "")),
        REGISTER_PRINT("report:template_print", sqlAccess(
            "platform_system_report_template platform_business_audit_event platform_audit_identity_guard",
            "platform_business_audit_event", "", ""));

        private final String permission;
        private final Map<String, Set<BusinessSqlOperation>> sqlAccess;

        SystemReportTemplateWriteAction(String permission, Map<String, Set<BusinessSqlOperation>> sqlAccess) {
            this.permission = permission;
            this.sqlAccess = sqlAccess;
        }
    }

    public enum AssetBusinessAction {
        CATEGORY_VIEW(false, "asset_category:view", sqlAccess("asset_category", "", "", "")),
        CATEGORY_IMPACT(false, "asset_category:manage", sqlAccess("asset_category fixed_asset asset_inventory asset_inventory_item", "", "", "")),
        CATEGORY_MANAGE(true, "asset_category:manage", sqlAccess("asset_category fixed_asset asset_inventory asset_inventory_item accounting_subject " +
            "accounting_subject_version accounting_subject_year_version", "asset_category", "asset_category accounting_subject",
            "asset_category")),
        ASSET_VIEW(false, "asset:view", sqlAccess("fixed_asset fixed_asset_dimension", "", "", "")),
        ASSET_LABEL_VIEW(false, "asset:view", sqlAccess("fixed_asset fixed_asset_dimension auxiliary_value asset_label_record", "", "", "")),
        ASSET_LABEL_PREVIEW(true, "asset:view", sqlAccess("fixed_asset fixed_asset_dimension auxiliary_value asset_label_record",
            "asset_label_record", "", "")),
        ASSET_LABEL_OUTPUT(true, "asset:view", sqlAccess("fixed_asset fixed_asset_dimension auxiliary_value asset_label_record",
            "", "", "")),
        ASSET_LABEL_TEMPLATE_VIEW(false, "asset:view", sqlAccess("asset_label_record", "", "", "")),
        ASSET_LABEL_MANAGE_VIEW(false, List.of("asset:view", "asset:manage"), sqlAccess("asset_label_record", "", "", "")),
        ASSET_LABEL_MANAGE(true, List.of("asset:view", "asset:manage"), sqlAccess("asset_label_record",
            "asset_label_record", "asset_label_record", "asset_label_record")),
        ASSET_DELETE_PREFLIGHT(false, "asset:manage", sqlAccess("fixed_asset fixed_asset_dimension " +
            "fixed_asset_attachment asset_workload depreciation_record asset_disposal asset_inventory " +
            "asset_inventory_item business_voucher_link", "", "", "")),
        ASSET_EXPORT(true, "asset:export", sqlAccess("fixed_asset fixed_asset_dimension", "", "", "")),
        ASSET_MANAGE(true, "asset:manage", sqlAccess("asset_category fixed_asset fixed_asset_dimension " +
            "fixed_asset_dimension_config auxiliary_type auxiliary_value fixed_asset_attachment asset_workload depreciation_batch depreciation_record " +
            "asset_disposal asset_inventory asset_inventory_item accounting_period accounting_period_enabled business_voucher_link", "fixed_asset fixed_asset_dimension",
            "fixed_asset fixed_asset_dimension business_voucher_link",
            "fixed_asset fixed_asset_dimension")),
        ASSET_IMPORT(true, "asset:import", sqlAccess("asset_category fixed_asset fixed_asset_dimension " +
            "fixed_asset_dimension_config auxiliary_type auxiliary_value accounting_period accounting_period_enabled " +
            "schema_version business_import_batch",
            "fixed_asset fixed_asset_dimension business_import_batch", "business_import_batch", "")),
        REPORT_VIEW(false, "asset:report:view", sqlAccess("fixed_asset fixed_asset_dimension depreciation_batch " +
            "depreciation_record asset_disposal", "", "", "")),
        REPORT_EXPORT(false, List.of("asset:report:view", "asset:export"), sqlAccess(
            "fixed_asset fixed_asset_dimension depreciation_batch depreciation_record asset_disposal", "", "", "")),
        DIMENSION_CONFIG_VIEW(false, "asset:view", sqlAccess("fixed_asset_dimension_config", "", "", "")),
        DIMENSION_CONFIG_MANAGE(true, "asset:manage", sqlAccess("fixed_asset_dimension_config auxiliary_type",
            "fixed_asset_dimension_config", "fixed_asset_dimension_config", "")),
        ATTACHMENT_VIEW(false, "asset:view", sqlAccess("fixed_asset fixed_asset_attachment", "", "", "")),
        ATTACHMENT_MANAGE(true, "asset:manage", sqlAccess("fixed_asset fixed_asset_attachment",
            "fixed_asset_attachment", "", "fixed_asset_attachment")),
        WORKLOAD_VIEW(false, "asset_depreciation:view", sqlAccess("fixed_asset asset_workload", "", "", "")),
        WORKLOAD_MANAGE(true, "asset_depreciation:rule:manage", sqlAccess("fixed_asset fixed_asset_dimension asset_workload accounting_period",
            "asset_workload", "asset_workload", "")),
        DEPRECIATION_VIEW(false, "asset_depreciation:view", sqlAccess("fixed_asset fixed_asset_dimension " +
            "asset_workload depreciation_batch depreciation_record asset_depreciation_setting asset_depreciation_task " +
                "voucher_template auxiliary_value auxiliary_group accounting_period accounting_period_enabled",
            "", "", "")),
        DEPRECIATION_RULE_MANAGE(true, "asset_depreciation:rule:manage", sqlAccess(
            "asset_depreciation_setting fixed_asset fixed_asset_dimension asset_workload " +
                "accounting_period accounting_period_enabled voucher_template auxiliary_value auxiliary_group",
            "asset_depreciation_setting", "asset_depreciation_setting", "")),
        DEPRECIATION_EXECUTE(true, List.of("asset_depreciation:execute", "voucher:create"), sqlAccess(
            "fixed_asset fixed_asset_dimension asset_workload asset_depreciation_setting asset_depreciation_task " +
                "accounting_period accounting_period_enabled auxiliary_value auxiliary_group depreciation_batch " +
                "asset_category voucher_template voucher_template_change_log voucher_generation_snapshot business_voucher_link",
            "depreciation_batch depreciation_record asset_depreciation_task voucher_generation_snapshot business_voucher_link",
            "fixed_asset asset_depreciation_task", "")),
        DEPRECIATION_ADJUST(true, List.of("asset_depreciation:adjust", "voucher:void"), sqlAccess(
            "fixed_asset depreciation_batch depreciation_record accounting_period accounting_period_enabled asset_depreciation_task", "",
            "fixed_asset depreciation_batch asset_depreciation_task", "")),
        DISPOSAL(true, List.of("asset:dispose", "voucher:create"), sqlAccess(
            "fixed_asset asset_disposal accounting_period accounting_period_enabled " +
                "voucher_template voucher_template_change_log business_voucher_link",
            "asset_disposal voucher_generation_snapshot business_voucher_link", "fixed_asset", "")),
        INVENTORY_VIEW(false, "asset:inventory", sqlAccess("asset_inventory asset_inventory_item fixed_asset", "", "", "")),
        INVENTORY_MANAGE(true, "asset:inventory", sqlAccess("asset_inventory asset_inventory_item fixed_asset " +
            "accounting_period accounting_period_enabled",
            "asset_inventory asset_inventory_item", "asset_inventory asset_inventory_item", "")),
        INVENTORY_VOUCHER(true, List.of("asset:inventory", "voucher:create"), sqlAccess(
            "asset_inventory asset_inventory_item fixed_asset accounting_period accounting_period_enabled " +
                "voucher_template voucher_template_change_log business_voucher_link", "voucher_generation_snapshot business_voucher_link",
            "asset_inventory_item", "")),
        POSTING_PREVIEW(false, "asset:manage", sqlAccess(
            "asset_category fixed_asset fixed_asset_dimension voucher_template accounting_subject " +
                "accounting_subject_version accounting_subject_year_version", "", "", "")),
        POSTING_CONFIRM(true, List.of("asset:manage", "voucher:create"), sqlAccess(
            "fixed_asset fixed_asset_dimension asset_category accounting_period accounting_period_enabled " +
                "voucher_template accounting_subject accounting_subject_version accounting_subject_year_version " +
                "voucher voucher_template_change_log voucher_generation_snapshot business_voucher_link",
            "voucher_generation_snapshot business_voucher_link",
            "fixed_asset", "")),
        POSTING_STATUS(false, "asset:view", sqlAccess(
            "fixed_asset fixed_asset_dimension voucher voucher_template voucher_generation_snapshot " +
                "business_voucher_link", "", "", "")),
        POSTING_SYNC(true, List.of("asset:manage", "voucher:edit"), sqlAccess(
            "fixed_asset fixed_asset_dimension asset_category accounting_period accounting_period_enabled " +
                "accounting_subject accounting_subject_version accounting_subject_year_version voucher voucher_template " +
                "voucher_generation_snapshot business_voucher_link", "",
            "fixed_asset business_voucher_link", ""));

        private final List<String> permissions;
        private final boolean write;
        private final Map<String, Set<BusinessSqlOperation>> sqlAccess;
        private final Set<String> tables;
        AssetBusinessAction(boolean write, String permission, Map<String, Set<BusinessSqlOperation>> sqlAccess) {
            this(write, List.of(permission), sqlAccess);
        }
        AssetBusinessAction(boolean write, List<String> permissions, Map<String, Set<BusinessSqlOperation>> sqlAccess) {
            this.permissions = List.copyOf(permissions);
            this.write = write;
            this.sqlAccess = sqlAccess;
            this.tables = sqlTables(sqlAccess);
        }
    }

    public enum PeriodBusinessAction {
        VIEW(false, "period:view", sqlAccess("accounting_period accounting_period_enabled accounting_period_rule voucher voucher_entry", "", "", "")),
        CLOSING_CHECK(false, "period:view", sqlAccess("accounting_period accounting_period_enabled accounting_period_rule " +
            "voucher voucher_entry voucher_entry_combination voucher_entry_combination_value " +
            "accounting_subject accounting_subject_year_version accounting_subject_version", "", "", "")),
        PRESET_VIEW(false, "period:view", sqlAccess("tenant_config", "", "", "")),
        // 08采用才可同事务登记所依赖的模板与映射版本。普通规则查改仍走各自作用域。
        PRESET_ADOPT(true, "period:manage", sqlAccess("tenant_config schema_version accounting_period_rule accounting_rule_version "
            + "accounting_subject accounting_subject_year_version accounting_subject_version accounting_mapping_version auxiliary_type "
            + "voucher_type voucher_template voucher_template_change_log",
            "accounting_period_rule accounting_rule_version accounting_mapping_version voucher_template voucher_template_change_log",
            "tenant_config", "")),
        MANAGE(true, "period:manage", sqlAccess("accounting_period accounting_period_enabled accounting_period_rule",
            "accounting_period accounting_period_enabled", "accounting_period accounting_period_enabled tenant_config", "")),
        MANUAL_INITIALIZATION(true, "tenant:initialize_manual",
            sqlAccess("accounting_period accounting_period_enabled accounting_period_rule",
                "accounting_period", "tenant_config", "")),
        DELETE_PERIOD(true, "period:manage", sqlAccess("accounting_period accounting_period_enabled voucher " +
            "initial_balance initial_balance_detail initial_balance_combo initial_balance_combo_value " +
            "accounting_period_close_command financial_report_snapshot asset_workload asset_depreciation_task " +
            "depreciation_batch fund_transaction fund_voucher_task bank_reconciliation", "", "", "")),
        RULE_VIEW(false, "period:rule", sqlAccess("accounting_period accounting_period_rule", "", "", "")),
        RULE(true, "period:rule", sqlAccess("accounting_period accounting_period_rule schema_version accounting_rule_version",
            "accounting_period_rule", "accounting_period_rule tenant_config", "accounting_period_rule")),
        CARRY_PREVIEW(false, "period:carry", sqlAccess("accounting_period accounting_period_enabled accounting_period_rule", "", "", "")),
        CARRY_FORWARD_INPUT(false, List.of("period:view", "period:carry_forward"),
            sqlAccess("accounting_period accounting_period_enabled accounting_period_rule accounting_rule_version "
                + "accounting_period_close_command tenant_config", "", "", "")),
        CARRY_FORWARD_EXECUTION_READ(false, "period:view",
            sqlAccess("accounting_period accounting_period_close_command", "", "", "")),
        CARRY(true, "period:carry", sqlAccess("accounting_period accounting_period_enabled accounting_period_rule voucher",
            "", "accounting_period tenant_config", "")),
        CLOSE(true, "period:close", sqlAccess("accounting_period accounting_period_enabled accounting_period_rule voucher voucher_entry " +
            "voucher_entry_combination voucher_entry_combination_value " +
            "accounting_subject accounting_subject_year_version accounting_subject_version financial_report_snapshot accounting_period_close_command",
            "accounting_period accounting_period_close_command", "accounting_period accounting_period_close_command tenant_config", "")),
        SCHEDULED_BACKFILL(true, List.of(), sqlAccess("accounting_period accounting_period_enabled accounting_period_rule",
            "accounting_period", "tenant_config", ""));

        private final boolean write;
        private final List<String> permissions;
        private final Map<String, Set<BusinessSqlOperation>> sqlAccess;

        PeriodBusinessAction(boolean write, String permission, Map<String, Set<BusinessSqlOperation>> sqlAccess) {
            this(write, List.of(permission), sqlAccess);
        }

        PeriodBusinessAction(boolean write, List<String> permissions, Map<String, Set<BusinessSqlOperation>> sqlAccess) {
            this.write = write;
            this.permissions = permissions;
            this.sqlAccess = sqlAccess;
        }
    }

    public enum FundBusinessAction {
        ACCOUNT_VIEW(false, "bank_account:view", sqlAccess("fund_account schema_version voucher voucher_entry", "", "", "")),
        ACCOUNT_MANAGE(true, "bank_account:manage", sqlAccess("fund_account schema_version fund_master_request fund_transaction accounting_subject " +
            "accounting_subject_version accounting_subject_year_version voucher voucher_entry",
            "fund_account fund_master_request", "fund_account accounting_subject", "fund_account")),
        SETTLEMENT_VIEW(false, "settlement:view", sqlAccess("settlement_method", "", "", "")),
        SETTLEMENT_MANAGE(true, "settlement:manage", sqlAccess("settlement_method fund_master_request fund_transaction", "settlement_method fund_master_request",
            "settlement_method", "")),
        FLOW_VIEW(false, "fund_flow:view", sqlAccess("fund_transaction fund_transaction_dimension", "", "", "")),
        FLOW_EXPORT(false, "fund:export", sqlAccess("fund_transaction fund_transaction_dimension", "", "", "")),
        FLOW_MANAGE(true, "fund_flow:manage", sqlAccess("fund_transaction fund_transaction_dimension fund_account " +
            "settlement_method accounting_period accounting_period_enabled voucher business_voucher_link",
            "fund_transaction fund_transaction_dimension business_voucher_link",
            "fund_transaction fund_transaction_dimension business_voucher_link",
            "fund_transaction fund_transaction_dimension")),
        FLOW_IMPORT(true, "fund:import", sqlAccess("fund_transaction fund_account settlement_method accounting_period " +
            "accounting_period_enabled",
            "fund_transaction fund_transaction_dimension", "fund_transaction", "")),
        VOUCHER_PREVIEW(false, List.of("fund_flow:voucher", "voucher:create"), sqlAccess(
            "fund_transaction fund_transaction_dimension fund_account accounting_subject accounting_subject_version " +
                "accounting_subject_year_version voucher_template", "", "", "")),
        VOUCHER_CONFIRM(true, List.of("fund_flow:voucher", "voucher:create"), sqlAccess(
            "fund_transaction fund_transaction_dimension fund_account accounting_subject accounting_subject_version " +
                "accounting_subject_year_version accounting_period accounting_period_enabled voucher voucher_entry " +
                "voucher_template voucher_template_change_log voucher_generation_snapshot business_voucher_link",
            "voucher_generation_snapshot business_voucher_link", "fund_transaction", "")),
        VOUCHER_STATUS(false, "fund_flow:view", sqlAccess("fund_transaction voucher business_voucher_link", "", "", "")),
        VOUCHER_CANDIDATE(false, List.of("fund_flow:view", "voucher:view"), sqlAccess("fund_transaction voucher " +
            "voucher_entry business_voucher_link", "", "", "")),
        VOUCHER_SYNC(true, List.of("fund_flow:voucher", "voucher:edit"), sqlAccess(
            "fund_transaction fund_transaction_dimension fund_account accounting_subject accounting_subject_version " +
                "accounting_subject_year_version accounting_period accounting_period_enabled voucher voucher_template " +
                "voucher_generation_snapshot business_voucher_link", "", "business_voucher_link", "")),
        VOUCHER_LINK(true, List.of("fund_flow:voucher_link", "voucher:view"), sqlAccess("fund_transaction voucher " +
            "voucher_entry business_voucher_link", "business_voucher_link",
            "fund_transaction", "")),
        VOUCHER_UNLINK(true, List.of("fund_flow:voucher_link", "voucher:view"), sqlAccess("fund_transaction voucher " +
            "business_voucher_link", "",
            "fund_transaction", "business_voucher_link")),
        VOUCHER_LINK_EDIT(true, List.of("fund_flow:manage", "fund_flow:voucher_link", "voucher:edit"),
            sqlAccess("fund_transaction accounting_period accounting_period_enabled voucher voucher_entry " +
                "voucher_entry_auxiliary voucher_entry_source_line voucher_generation_snapshot business_voucher_link",
                "", "fund_transaction business_voucher_link", "")),
        RULE_VIEW(false, "fund_voucher_rule:view", sqlAccess("fund_voucher_rule", "", "", "")),
        RULE_MANAGE(true, "fund_voucher_rule:manage", sqlAccess("fund_voucher_rule fund_account settlement_method " +
            "accounting_subject accounting_subject_version accounting_subject_year_version",
            "fund_voucher_rule", "", "")),
        TASK_VIEW(false, "fund_voucher_rule:view", sqlAccess("fund_voucher_task fund_voucher_task_item", "", "", "")),
        RECOMMEND(false, "fund_flow:view", sqlAccess("fund_transaction fund_transaction_dimension fund_voucher_rule " +
            "bank_reconciliation bank_statement_row", "", "", "")),
        IGNORE(true, "fund_flow:manage", sqlAccess("fund_transaction fund_transaction_dimension fund_voucher_rule " +
            "bank_reconciliation bank_statement_row", "", "fund_transaction", "")),
        AUTO_VOUCHER_EXECUTE(true, List.of("fund_flow:auto_voucher:execute", "voucher:create"), sqlAccess(
            "fund_transaction fund_transaction_dimension fund_voucher_rule fund_account accounting_subject " +
                "accounting_subject_version accounting_subject_year_version accounting_period accounting_period_enabled " +
                "fund_voucher_task fund_voucher_task_item voucher voucher_entry voucher_template " +
                "voucher_generation_snapshot business_voucher_link",
            "fund_voucher_task fund_voucher_task_item voucher_generation_snapshot business_voucher_link",
            "fund_transaction fund_voucher_task fund_voucher_task_item", "")),
        RECONCILIATION_VIEW(false, "fund_reconciliation:manage", sqlAccess("bank_reconciliation bank_statement_row " +
            "bank_balance_adjustment fund_account fund_transaction voucher voucher_entry", "", "", "")),
        RECONCILIATION_IMPORT(true, "fund_reconciliation:manage", sqlAccess(
            "bank_reconciliation bank_statement_row fund_account fund_transaction accounting_period accounting_period_enabled " +
                "voucher voucher_entry",
            "bank_reconciliation bank_statement_row", "", "")),
        RECONCILIATION_MATCH(true, "fund_reconciliation:manage", sqlAccess(
            "bank_reconciliation bank_statement_row fund_account fund_transaction accounting_period accounting_period_enabled " +
                "voucher voucher_entry",
            "", "bank_reconciliation bank_statement_row", "")),
        RECONCILIATION_COMPLETE(true, "fund_reconciliation:manage", sqlAccess(
            "bank_reconciliation bank_statement_row bank_balance_adjustment fund_account fund_transaction accounting_period accounting_period_enabled " +
                "voucher voucher_entry", "bank_balance_adjustment",
            "bank_reconciliation bank_balance_adjustment", "")),
        ROUTE_TRANSACTION(true, List.of("fund_reconciliation:manage", "fund_flow:manage"), sqlAccess(
            "bank_reconciliation bank_statement_row fund_account settlement_method fund_transaction fund_transaction_dimension " +
                "accounting_period accounting_period_enabled voucher voucher_entry",
            "fund_transaction fund_transaction_dimension", "bank_reconciliation bank_statement_row fund_transaction", ""));

        private final List<String> permissions;
        private final boolean write;
        private final Map<String, Set<BusinessSqlOperation>> sqlAccess;
        private final Set<String> tables;
        FundBusinessAction(boolean write, String permission, Map<String, Set<BusinessSqlOperation>> sqlAccess) {
            this(write, List.of(permission), sqlAccess);
        }
        FundBusinessAction(boolean write, List<String> permissions, Map<String, Set<BusinessSqlOperation>> sqlAccess) {
            this.permissions = List.copyOf(permissions);
            this.write = write;
            this.sqlAccess = sqlAccess;
            this.tables = sqlTables(sqlAccess);
        }
    }

    /** 凭证表组动作沿用既有权限；各动作只取得B13矩阵列出的固定表动词。 */
    public enum VoucherBusinessAction {
        ACCOUNTING_EVENT_TYPE_VIEW(false, "accounting_rule:view", Map.of()),
        BUSINESS_TEMPLATE_VIEW(false, "voucher_template:view", sqlAccess(
            "voucher_template voucher_template_change_log voucher_generation_snapshot", "", "", "")),
        BUSINESS_TEMPLATE_CREATE(true, "voucher_template:manage", sqlAccess("voucher_template voucher_template_change_log",
            "voucher_template voucher_template_change_log", "", "")),
        BUSINESS_TEMPLATE_EDIT(true, "voucher_template:manage", sqlAccess("voucher_template voucher_template_change_log",
            "voucher_template_change_log", "voucher_template", "")),
        FORMAL_TEMPLATE_VIEW(false, "voucher_template:view", sqlAccess(
            "voucher_template voucher_template_change_log voucher_type", "", "", "")),
        FORMAL_TEMPLATE_ADOPT(true, "voucher_template:manage", sqlAccess(
            "voucher_template voucher_template_change_log voucher_type", "voucher_template voucher_template_change_log", "", "")),
        FORMAL_TEMPLATE_EDIT(true, "voucher_template:manage", sqlAccess(
            "voucher_template voucher_template_change_log voucher_type", "voucher_template_change_log", "voucher_template", "")),
        BUSINESS_LINK_VIEW(false, "voucher:view", sqlAccess("business_voucher_link", "", "", "")),
        VOUCHER_VIEW(false, "voucher:view", sqlAccess(VOUCHER_TABLES + " accounting_period " + CASH_FLOW_CATALOG_TABLES, "", "", "")),
        ENTRY_TEMPLATE_READ(false, "voucher_template:view", sqlAccess(
            ENTRY_TEMPLATE_TABLES + " voucher_template_change_log", "", "", "")),
        ENTRY_TEMPLATE_MANAGE(true, "voucher_template:manage", sqlAccess(
            ENTRY_TEMPLATE_TABLES + " voucher_template_change_log",
            ENTRY_TEMPLATE_TABLES + " voucher_template_change_log", "voucher_entry_template",
            "voucher_entry_template_line voucher_entry_template_aux")),
        ENTRY_TEMPLATE_ARCHIVE(true, "voucher_template:manage", sqlAccess(
            ENTRY_TEMPLATE_TABLES, "", "voucher_entry_template", "")),
        SUMMARY_READ(false, "voucher:create", sqlAccess("voucher_summary", "", "", "")),
        SUMMARY_EDIT_CANDIDATE_READ(false, "voucher:edit", sqlAccess("voucher_summary", "", "", "")),
        VOUCHER_EXPORT(false, "voucher:export", sqlAccess(
            "voucher voucher_entry voucher_entry_auxiliary voucher_entry_source_line" + VOUCHER_NUMBER_TABLE, "", "", "")),
        VOUCHER_PRINT(false, "voucher:print", Map.of()),
        PERIOD_CLOSING_CHECK(false, "period:close", sqlAccess("voucher voucher_entry", "", "", "")),
        VOUCHER_CREATE(true, "voucher:create", voucherCreateSqlAccess()),
        VOUCHER_SUBMIT(true, "voucher:submit", voucherStateSqlAccess(false, false)),
        VOUCHER_EDIT(true, "voucher:edit", voucherEditSqlAccess()),
        VOUCHER_ATTACHMENT_EDIT(true, "voucher:edit", sqlAccess(
            "voucher business_number_reservation accounting_period accounting_period_enabled",
            "", "voucher business_number_reservation", "")),
        VOUCHER_REVIEW(true, "voucher:review", voucherStateSqlAccess(false, false)),
        VOUCHER_POST(true, "voucher:post", voucherStateSqlAccess(true, true)),
        VOUCHER_VOID(true, "voucher:void", voucherStateSqlAccess(false, true)),
        VOUCHER_RESTORE(true, "voucher:restore", voucherRestoreSqlAccess()),
        VOUCHER_DELETE(true, "voucher:delete", sqlAccess(
            "voucher voucher_entry voucher_entry_auxiliary voucher_entry_source_line voucher_summary " +
                "business_voucher_link" + VOUCHER_NUMBER_TABLE,
            "", "voucher voucher_summary", "")),
        VOUCHER_DELETE_TARGET(true, "voucher:delete", sqlAccess(
            "voucher voucher_entry voucher_entry_auxiliary voucher_entry_source_line business_voucher_link voucher_generation_snapshot " +
                "accounting_period accounting_period_enabled voucher_correction voucher_correction_range"
                + VOUCHER_COMBINATION_TABLES + VOUCHER_NUMBER_TABLE,
            "", "", "")),
        VOUCHER_IMPORT(true, "voucher:import", sqlAccess(
            "voucher voucher_entry voucher_entry_auxiliary voucher_entry_source_line voucher_summary voucher_type " +
                "accounting_period accounting_period_enabled schema_version business_import_batch"
                + VOUCHER_COMBINATION_TABLES + VOUCHER_NUMBER_TABLE,
            "voucher voucher_entry voucher_entry_auxiliary voucher_entry_source_line business_import_batch"
                + VOUCHER_COMBINATION_TABLES + VOUCHER_NUMBER_TABLE,
            "voucher_summary business_import_batch" + VOUCHER_NUMBER_TABLE, "")),
        FUND_VOUCHER_LINK_UNLINK(true, List.of("fund_flow:voucher_link", "voucher:view"), sqlAccess(
            "voucher business_voucher_link", "business_voucher_link", "", "business_voucher_link"));

        private final List<String> permissions;
        private final boolean write;
        private final Map<String, Set<BusinessSqlOperation>> sqlAccess;
        VoucherBusinessAction(boolean write, String permission,
            Map<String, Set<BusinessSqlOperation>> sqlAccess) {
            this(write, List.of(permission), sqlAccess);
        }
        VoucherBusinessAction(boolean write, List<String> permissions,
            Map<String, Set<BusinessSqlOperation>> sqlAccess) {
            this.permissions = List.copyOf(permissions);
            this.write = write;
            this.sqlAccess = sqlAccess;
        }
    }

    public ReportReadScope currentReportRead(String tenant, ReportReadAction action) {
        if (action == null || action.write) throw actionFailure();
        return new ReportReadScope(openHomeAction(tenant, reportPurpose(action)));
    }

    /** 正式生成／导入及人工补录读取复用已取得的排他业务路由。 */
    public ReportReadScope currentReportRead(BusinessWriteRoute route, ReportReadAction action) {
        if (route == null || action == null
            || (!action.write && action != ReportReadAction.CASHFLOW_MANUAL)) throw actionFailure();
        route.requireAccountingHomeWrite();
        var core = new ActionCore(route.route.binding, reportPurpose(action), route.getTenantCode(), 0, false, route);
        core.tablePrefix = route.getTenantCode().toLowerCase(Locale.ROOT);
        try {
            core.checkCurrentAction();
            return new ReportReadScope(core);
        } catch (RuntimeException | Error failure) {
            core.close();
            throw failure;
        }
    }

    public ReportWriteScope currentReportWrite(BusinessWriteRoute route, ReportWriteAction action) {
        if (action == null) throw actionFailure();
        return new ReportWriteScope(openTenantBusinessWriteAction(route, action.permissions,
            action.sqlAccess, action.platformTables));
    }

    /** 当前平台身份的公共模板固定写作用域；平台身份、基础权限和动作权限均在每条SQL前后重核。 */
    public SystemReportTemplateWriteScope currentSystemReportTemplateWrite(SystemReportTemplateWriteAction action) {
        if (action == null || platformIdentities == null || platformBusinessAuditSessions == null) throw actionFailure();
        RouteBinding binding = openBinding();
        try {
            if (binding.principal.isCrossTenant()
                || !"system".equals(binding.principal.tenantCode())
                || !"system".equals(binding.principal.homeTenantCode())) throw actionFailure();
            var actor = platformIdentities.requireCurrentReportTemplateActor();
            var scope = new SystemReportTemplateWriteScope(binding, action, actor,
                SecurityContextHolder.getContext());
            scope.checkCurrentAction();
            return scope;
        } catch (RuntimeException | Error failure) {
            binding.close();
            throw failure;
        }
    }

    /** 企业创建中的报表预置复制；绑定一个公共来源和其唯一企业目标。 */
    public PrintInitializationScope currentPrintInitialization(TenantService.ProvisioningContext context) {
        TenantService.ProvisioningContext checked = TenantService.ProvisioningContext.requireForMapper(context);
        if (platformIdentities == null || platformBusinessAuditSessions == null) throw actionFailure();
        var actor = platformIdentities.requireCurrentTenantCreationActor(true);
        if (!Objects.equals(actor.userId(), checked.getCreatedByUserId())) throw actionFailure();
        return new PrintInitializationScope(checked, platformBusinessAuditSessions);
    }

    /** 本企主动补初始化复用四类标准副本写者，始终绑定父操作和冻结来源。 */
    PrintInitializationScope currentManualPrintInitialization(InitializationWriteScope parent, PrintInitializationPlan plan) {
        return new PrintInitializationScope(parent, plan);
    }

    public static final class PrintInitializationScope {
        private final TenantService.ProvisioningContext context;
        private final org.mybatis.spring.SqlSessionTemplate sessions;
        private final InitializationWriteScope initializationParent;
        private final PrintInitializationPlan frozenPlan;
        private final org.springframework.security.core.Authentication authentication;

        private PrintInitializationScope(TenantService.ProvisioningContext context,
            org.mybatis.spring.SqlSessionTemplate sessions) {
            this.context = context;
            this.sessions = sessions;
            this.initializationParent = null;
            this.frozenPlan = null;
            this.authentication = SecurityContextHolder.getContext().getAuthentication();
            beforeSql();
        }

        private PrintInitializationScope(InitializationWriteScope parent, PrintInitializationPlan plan) {
            this.context = null;
            this.sessions = null;
            this.initializationParent = Objects.requireNonNull(parent);
            this.frozenPlan = Objects.requireNonNull(plan);
            this.authentication = SecurityContextHolder.getContext().getAuthentication();
            beforeSql();
        }

        public PrintInitializationPlan plan() {
            beforeSql();
            return initializationParent == null ? context.requirePrintInitializationPlan() : frozenPlan;
        }

        public boolean isManualInitialization() {
            beforeSql();
            return initializationParent != null;
        }

        public void rejectChangedRetrySource() {
            beforeSql();
            if (initializationParent != null) initializationParent.rejectChangedRetrySource();
        }

        public void rejectUnverifiedRetrySource() {
            beforeSql();
            if (initializationParent != null && initializationParent.isRetry()) {
                throw TenantInitializationOperation.unavailable();
            }
        }

        public String tenantCode() {
            beforeSql();
            return initializationParent == null ? context.tenantCode() : initializationParent.getTenantCode();
        }

        public long actorUserId() {
            beforeSql();
            return initializationParent == null ? context.getCreatedByUserId() : initializationParent.actorId();
        }

        public String getEnterprisePrintTemplateTable() {
            beforeSql();
            return initializationParent == null ? context.printInitializationTable(false)
                : initializationParent.getTenantCode().toLowerCase(Locale.ROOT) + "_print_template";
        }

        public String getEnterprisePrintTemplateVersionTable() {
            beforeSql();
            return initializationParent == null ? context.printInitializationTable(true)
                : initializationParent.getTenantCode().toLowerCase(Locale.ROOT) + "_print_template_version";
        }

        public void beforeSql() {
            if (initializationParent == null) TenantService.ProvisioningContext.requireForMapper(context);
            else initializationParent.requireInitializationComponentAccess(TenantQueryModels.InitializationComponent.PRINT_TEMPLATES);
            if (authentication == null || authentication != SecurityContextHolder.getContext().getAuthentication()
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly()) throw actionFailure();
        }

        public void afterSql() {
            beforeSql();
        }

        public void requireSourceSession(org.mybatis.spring.SqlSessionTemplate expected) {
            beforeSql();
            if (initializationParent != null) {
                initializationParent.requireManualPrintSourceSession(expected);
                return;
            }
            if (sessions != expected || sessions.getExecutorType() != org.apache.ibatis.session.ExecutorType.SIMPLE) {
                throw actionFailure();
            }
            var environment = sessions.getSqlSessionFactory().getConfiguration().getEnvironment();
            if (environment == null || !(environment.getTransactionFactory()
                instanceof org.mybatis.spring.transaction.SpringManagedTransactionFactory)) throw actionFailure();
            context.requireMapperSource(environment.getDataSource());
            context.assertBound(sessions.getConnection());
        }
    }

    public ReportInitializationScope currentReportInitialization(
        TenantService.ProvisioningContext context, String sourceTemplateCode
    ) {
        if (context == null || platformIdentities == null || sourceTemplateCode == null
            || sourceTemplateCode.isBlank() || sourceTemplateCode.codePointCount(0, sourceTemplateCode.length()) > 128) {
            throw actionFailure();
        }
        TenantService.ProvisioningContext checked = TenantService.ProvisioningContext.requireForMapper(context);
        String tenantCode = checked.tenantCode();
        TenantCodeValidator.requireValid(tenantCode);
        if ("system".equalsIgnoreCase(tenantCode)) throw actionFailure();
        String targetTemplateCode = tenantCode + "-" + sourceTemplateCode;
        if (targetTemplateCode.codePointCount(0, targetTemplateCode.length()) > 128) throw actionFailure();
        PlatformIdentityAuthorizationReader.TenantCreationActor actor =
            platformIdentities.requireCurrentTenantCreationActor(true);
        TenantDirectoryRow row = directory.findDirectory(tenantCode);
        if (row == null) throw actionFailure();
        row.requireConsistent();
        if (!Objects.equals(checked.getTenantId(), row.getId())
            || !tenantCode.equals(row.getTenantCode())
            || !Objects.equals(checked.getCreatedByUserId(), actor.userId())) throw actionFailure();
        ReportInitializationScope scope = new ReportInitializationScope(
            checked, row.getTenantName(), sourceTemplateCode, targetTemplateCode, actor,
            SecurityContextHolder.getContext(), false);
        scope.checkCurrentAction();
        return scope;
    }

    /** 仅用于初始化结束时核验企业报表完整包；只读取企业四张报表表，不读取公共表或追加审计。 */
    public ReportInitializationScope currentReportInitializationRead(TenantService.ProvisioningContext context) {
        if (context == null || platformIdentities == null) throw actionFailure();
        TenantService.ProvisioningContext checked = TenantService.ProvisioningContext.requireForMapper(context);
        String tenantCode = checked.tenantCode();
        TenantCodeValidator.requireValid(tenantCode);
        if ("system".equalsIgnoreCase(tenantCode)) throw actionFailure();
        PlatformIdentityAuthorizationReader.TenantCreationActor actor =
            platformIdentities.requireCurrentTenantCreationActor(true);
        TenantDirectoryRow row = directory.findDirectory(tenantCode);
        if (row == null) throw actionFailure();
        row.requireConsistent();
        if (!Objects.equals(checked.getTenantId(), row.getId())
            || !tenantCode.equals(row.getTenantCode())
            || !Objects.equals(checked.getCreatedByUserId(), actor.userId())) throw actionFailure();
        ReportInitializationScope scope = new ReportInitializationScope(
            checked, row.getTenantName(), null, null, actor, SecurityContextHolder.getContext(), true);
        scope.checkCurrentAction();
        return scope;
    }

    /** 只用于创建期审计 Writer 的窄字段；对象类型、模块和平台主体由路由固定。 */
    public record ReportInitializationAuditFacts(
        String actionType, String targetTemplateCode, String changeSummary, String beforeState, String afterState
    ) {
        public ReportInitializationAuditFacts {
            if (!("报表模板复制".equals(actionType) || "报表模板科目版本迁移".equals(actionType))
                || targetTemplateCode == null || targetTemplateCode.isBlank()
                || targetTemplateCode.codePointCount(0, targetTemplateCode.length()) > 128
                || changeSummary == null || changeSummary.isBlank()
                || changeSummary.codePointCount(0, changeSummary.length()) > 1024
                || beforeState == null || afterState == null) throw actionFailure();
        }
    }

    /** 仅供公共报表模板服务追加原模块10成功事件；ID分配和插入均受当前模板动作scope保护。 */
    public void appendSystemReportTemplateAudit(
        SystemReportTemplateWriteScope scope, SystemReportTemplateAuditFacts facts
    ) {
        appendSystemReportTemplateAudit(scope, facts, null);
    }

    public SystemReportTemplateArchive prefetchSystemReportTemplateArchive(
        com.fms.report.ReportTemplateService.SystemTemplateAuditArchivePlan plan) {
        if (plan == null || platformArchivePrefetcher == null) throw actionFailure();
        return new SystemReportTemplateArchive(plan, platformArchivePrefetcher.prefetch(plan));
    }

    public void appendSystemReportTemplateSourceAudit(SystemReportTemplateWriteScope scope,
        SystemReportTemplateAuditFacts facts, SystemReportTemplateArchive archive) {
        if (scope == null || archive == null || scope.action != archive.plan.action()) throw actionFailure();
        appendSystemReportTemplateAudit(scope, facts, archive);
    }

    public static final class SystemReportTemplateArchive {
        private final com.fms.report.ReportTemplateService.SystemTemplateAuditArchivePlan plan;
        private final PlatformCreationArchivePrefetcher.Prepared prepared;

        private SystemReportTemplateArchive(com.fms.report.ReportTemplateService.SystemTemplateAuditArchivePlan plan,
            PlatformCreationArchivePrefetcher.Prepared prepared) {
            this.plan = plan;
            this.prepared = prepared;
        }
    }

    private void appendSystemReportTemplateAudit(SystemReportTemplateWriteScope scope, SystemReportTemplateAuditFacts facts,
        SystemReportTemplateArchive archive) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
            || !TransactionSynchronizationManager.isSynchronizationActive()
            || TransactionSynchronizationManager.isCurrentTransactionReadOnly()) throw actionFailure();
        if (scope == null || facts == null) throw actionFailure();
        scope.checkCurrentAction();
        if (scope.action == SystemReportTemplateWriteAction.REGISTER_EXPORT
            || scope.action == SystemReportTemplateWriteAction.REGISTER_PRINT) scope.requireAuditBeforeCommit();
        scope.beginAudit(facts);
        scope.requireAuditSession();
        var mapper = platformBusinessAuditSessions.getMapper(PlatformBusinessAuditMapper.class);
        var allocated = scope.withAuditSql(() -> mapper.allocateId(scope));
        if (allocated == null || allocated.signum() <= 0 || allocated.bitLength() > 63) throw actionFailure();
        var actor = scope.actor;
        var encoder = java.nio.charset.StandardCharsets.UTF_8.newEncoder();
        if (actor.userId() == null || actor.userId() <= 0 || actor.username() == null || actor.username().isBlank()
            || actor.clientIp() == null || actor.clientIp().isBlank()
            || actor.clientIp().codePointCount(0, actor.clientIp().length()) > 128
            || !encoder.canEncode(actor.username()) || !encoder.canEncode(facts.targetCode())
            || !encoder.canEncode(actor.clientIp()) || !encoder.canEncode(facts.changeSummary())
            || actor.realName() != null && !encoder.canEncode(actor.realName())) throw actionFailure();
        byte[] username = actor.username().getBytes(java.nio.charset.StandardCharsets.UTF_8);
        byte[] targetCode = facts.targetCode().getBytes(java.nio.charset.StandardCharsets.UTF_8);
        if (username.length > 256 || targetCode.length > 512) throw actionFailure();
        var row = new PlatformBusinessAuditMapper.ReportTemplateAuditRow(allocated.longValueExact(),
            actor.userId(), username, actor.realName(), actor.clientIp(), facts.actionType(), targetCode,
            facts.changeSummary(), facts.beforeState(), facts.afterState(), scope.auditOccurredAtIso,
            scope.auditSourceNamespace, scope.auditSourceEventKey, scope.auditSourceEventKey == null ? null : 0,
            scope.auditSourceIdentityHash);
        scope.freezeAudit();
        scope.requireAuditSession();
        var guardRows = scope.withAuditSql(() -> mapper.lockIdentity(scope));
        if (!List.of(1).equals(guardRows)) throw actionFailure();
        scope.confirmAuditIdentityLock();
        Long originalEventId = null;
        if (row.sourceEventKey() != null) {
            if (archive == null) throw actionFailure();
            originalEventId = archive.prepared.reusableReportTemplate(scope, row, archive.plan,
                cursor -> scope.withAuditSql(() -> mapper.candidates(scope, row, cursor)));
        }
        if (originalEventId == null && scope.withAuditSql(() -> mapper.append(scope, row)) != 1) {
            throw actionFailure();
        }
        scope.requireAuditSession();
        scope.auditAppended = true;
    }

    /** 报表模板审计的窄事实；模块与目标类型固定，不接受任意平台审计写入。 */
    public record SystemReportTemplateAuditFacts(
        String actionType, String targetCode, String changeSummary, String beforeState, String afterState,
        com.fms.report.ReportTemplateService.SystemTemplateAuditSource source
    ) {
        public SystemReportTemplateAuditFacts(String actionType, String targetCode, String changeSummary,
            String beforeState, String afterState) {
            this(actionType, targetCode, changeSummary, beforeState, afterState, null);
        }

        public SystemReportTemplateAuditFacts {
            if (!Set.of("系统报表模板草稿复制", "系统报表模板编辑", "系统报表模板发布", "报表模板列设置",
                    "报表模板导出", "报表模板打印")
                    .contains(actionType)
                || targetCode == null || targetCode.isBlank() || targetCode.codePointCount(0, targetCode.length()) > 128
                || changeSummary == null || changeSummary.isBlank() || changeSummary.codePointCount(0, changeSummary.length()) > 1024
                || beforeState == null || afterState == null) throw actionFailure();
            com.fms.audit.TenantAuditEventRow.requireJsonObject(beforeState);
            com.fms.audit.TenantAuditEventRow.requireJsonObject(afterState);
        }
    }

    public EmployeeListReadScope currentEmployeeListRead(String tenantCode) {
        return new EmployeeListReadScope(openTenantBusinessReadAction(tenantCode, List.of("employee:view"),
            sqlAccess("employee", "", "", "")));
    }

    public WecomStatusReadScope currentWecomStatusRead(String tenantCode,
            com.fms.auth.PrimaryTransactionContexts.CurrentTransaction transaction) {
        var core = openTenantBusinessReadAction(tenantCode, List.of("wecom:sync"),
            sqlAccess("tenant_config wecom_config", "", "", ""));
        try { return new WecomStatusReadScope(core, transaction); }
        catch (RuntimeException | Error failure) { core.close(); throw failure; }
    }

    public PeriodBusinessScope currentPeriodBusiness(String tenant, PeriodBusinessAction action) {
        if (action == null || action.write || action == PeriodBusinessAction.CARRY_FORWARD_INPUT) throw actionFailure();
        return new PeriodBusinessScope(openTenantBusinessReadAction(tenant, action.permissions, action.sqlAccess), action);
    }

    /** 科目年度启用在原事务内借读期间、规则版本和结构见证，保持年度前序一致。 */
    public PeriodBusinessScope currentSubjectYearPeriodFacts(SubjectReferenceReadScope parent) {
        if (parent == null || (parent.core.purpose != ActionPurpose.SUBJECT_ENABLE_PRECHECK
            && parent.core.purpose != ActionPurpose.SUBJECT_VERSION_ENABLE)) throw actionFailure();
        var sourceCore = requireSubjectReferenceParent(parent.core);
        var tables = sqlAccess(
            "accounting_period accounting_period_enabled accounting_period_rule accounting_rule_version schema_version",
            "", "", "");
        var permissions = List.of("subject:version_manage");
        if (sourceCore.writeRoute != null) {
            return new PeriodBusinessScope(openTenantBusinessWriteAction(
                sourceCore.writeRoute, permissions, tables, Set.of()), PeriodBusinessAction.VIEW);
        }
        var binding = openBinding();
        try {
            if (binding.holder != sourceCore.binding.holder || binding.connection != sourceCore.binding.connection
                || binding.principal != sourceCore.binding.principal) throw actionFailure();
            var core = new TenantBusinessActionCore(binding, null, sourceCore.tenant(), sourceCore.tenantId(),
                permissions, tables, Set.of());
            core.checkCurrentAction();
            return new PeriodBusinessScope(core, PeriodBusinessAction.VIEW);
        } catch (RuntimeException | Error failure) {
            binding.close();
            throw failure;
        }
    }

    public PeriodBusinessScope currentPeriodBusiness(BusinessWriteRoute route, PeriodBusinessAction action) {
        if (action == null || action == PeriodBusinessAction.SCHEDULED_BACKFILL || action == PeriodBusinessAction.MANUAL_INITIALIZATION) {
            throw actionFailure();
        }
        var core = openTenantBusinessWriteAction(route, action.permissions, action.sqlAccess, Set.of());
        if (action == PeriodBusinessAction.CARRY_FORWARD_INPUT) {
            core.fullDataScopeDenial = "期末结转需要核实全企业账簿来源";
            try {
                core.checkCurrentAction();
            } catch (RuntimeException | Error failure) {
                core.close();
                throw failure;
            }
        }
        return new PeriodBusinessScope(core, action);
    }

    /** 01创建事务只能解析本企结转依赖和新增版本，不能登记日常操作水位或取得普通期间管理权。 */
    public PeriodBusinessScope currentCarryForwardProvisioning(TenantService.ProvisioningContext context) {
        TenantService.ProvisioningContext.requireForMapper(context).getLockedCarryForwardSources();
        var core = new TenantBusinessActionCore(context, sqlAccess(
            "accounting_period_rule accounting_rule_version accounting_mapping_version accounting_subject "
                + "accounting_subject_year_version accounting_subject_version auxiliary_type",
            "accounting_period_rule accounting_rule_version accounting_mapping_version", "", ""));
        core.checkCurrentAction();
        return new PeriodBusinessScope(core, PeriodBusinessAction.PRESET_ADOPT);
    }

    /** 01主动补初始化沿自己的授权使用结转采用写者，同事务落实08和07必需的副本。 */
    public PeriodBusinessScope currentManualCarryForwardAdoption(InitializationWriteScope parent) {
        parent.requireInitializationComponentAccess(TenantQueryModels.InitializationComponent.CARRY_FORWARD_RULES);
        var action = PeriodBusinessAction.PRESET_ADOPT;
        return new PeriodBusinessScope(openTenantBusinessWriteAction(parent.core.writeRoute, List.of(parent.permission),
            action.sqlAccess, Set.of()), action, null, parent);
    }

    public AssetBusinessScope currentAssetBusiness(String tenant, AssetBusinessAction action) {
        if (action == null || action.write) throw actionFailure();
        var core = openTenantBusinessReadAction(tenant, action.permissions, action.sqlAccess);
        if (action == AssetBusinessAction.CATEGORY_IMPACT) {
            requireFullAssetDataScope(core, "当前授权范围无法查看企业资产分类引用");
        } else if (action == AssetBusinessAction.ATTACHMENT_VIEW) {
            requireFullAssetDataScope(core, "当前授权范围无法读取该企业资产附件");
        } else if (action == AssetBusinessAction.ASSET_VIEW || action == AssetBusinessAction.ASSET_LABEL_VIEW) {
            bindAssetOwnerScope(core, "asset:view");
        } else if (action == AssetBusinessAction.ASSET_LABEL_MANAGE_VIEW) {
            requireFullAssetDataScope(core, "当前授权范围无法查看企业共享资产标签草稿");
        }
        return new AssetBusinessScope(core);
    }

    private static void requireFullAssetDataScope(TenantBusinessActionCore core, String denial) {
        core.fullDataScopeDenial = denial;
        try {
            core.checkCurrentAction();
        } catch (RuntimeException | Error failure) {
            core.close();
            throw failure;
        }
    }

    private static void bindAssetOwnerScope(TenantBusinessActionCore core, String permission) {
        core.assetOwnerPermission = permission;
        try {
            core.checkCurrentAction();
        } catch (RuntimeException | Error failure) {
            core.close();
            throw failure;
        }
    }

    /** 折旧提醒的专用只读路由；仅接收定时提醒私有Invocation，不要求或伪造JWT。 */
    public AssetBusinessScope currentDepreciationReminderRead(
        com.fms.notice.DepreciationPendingReminderScheduler.TaskInvocation invocation) {
        if (invocation == null) throw actionFailure();
        invocation.requireCurrentInvocation();
        NoticeTenantTarget target = invocation.target();
        String tenantCode = target == null ? null : target.getTenantCode();
        if (target == null || target.retentionTarget || tenantCode == null || tenantCode.isBlank()
            || target.getTenantId() != invocation.tenantId()
            || !tenantCode.equals(invocation.tenantCode()) || invocation.period() == null) throw actionFailure();
        TenantCodeValidator.requireValid(tenantCode);
        ConnectionHolder holder = requireTransaction(source);
        if (!TransactionSynchronizationManager.isCurrentTransactionReadOnly()) {
            throw new TenantLifecycleFenceException("折旧提醒只读路由要求只读READ_COMMITTED事务");
        }
        Connection connection = holder.getConnection();
        var binding = new NoticeDepreciationReminderReadBinding(
            source, holder, connection, Thread.currentThread(), invocation, target,
            SecurityContextHolder.getContext());
        try {
            TenantLifecycleFenceState locked = fences.lockForShare(tenantCode);
            TenantDirectoryRow row = directory.findDirectory(tenantCode);
            requireNoticeDirectory(tenantCode, locked, row, false);
            binding.installDirectory(row, locked);
            TenantBusinessActionCore core = new TenantBusinessActionCore(
                binding, AssetBusinessAction.DEPRECIATION_VIEW.sqlAccess);
            core.checkCurrentAction();
            return new AssetBusinessScope(core);
        } catch (RuntimeException | Error failure) {
            binding.close();
            throw failure;
        }
    }

    /** 在提醒发布或发送许可原事务中只读取折旧事实，沿用该事务已取得的企业锁。 */
    public AssetBusinessScope currentDepreciationReminderRead(NoticeInternalWriteScope notice,
            com.fms.notice.NoticeDeliveryService.Claim deliveryClaim) {
        if (notice == null || notice.source != source || (deliveryClaim != null
            && (notice.deliveryInvocation == null || notice.deliveryInvocation.isResultObservation()))) throw actionFailure();
        var binding = new NoticeDepreciationReminderReadBinding(notice, deliveryClaim);
        try {
            var core = new TenantBusinessActionCore(binding, AssetBusinessAction.DEPRECIATION_VIEW.sqlAccess);
            core.checkCurrentAction();
            return new AssetBusinessScope(core);
        } catch (RuntimeException | Error failure) {
            binding.close();
            throw failure;
        }
    }

    /** 逾龄资产提醒只能沿真实结账通知意图读取 fixed_asset，且沿用本次结账权限与连接。 */
    public AssetBusinessScope currentPeriodCloseAgedAssetRead(NoticePublishIntent intent) {
        if (intent == null || intent.publishSource != NoticePublishSource.PERIOD_CLOSED
            || intent.parentRoute == null || intent.tenantId == null || intent.tenantId <= 0) throw actionFailure();
        BusinessWriteRoute parent = intent.parentRoute;
        parent.requireAccountingHomeWrite();
        if (!Objects.equals(parent.route.tenantCode, intent.tenantCode)
            || !Objects.equals(parent.route.tenantId, intent.tenantId)
            || !parent.route.businessRoute || parent.route.principal.isCrossTenant()
            || "system".equalsIgnoreCase(parent.route.tenantCode)) throw actionFailure();
        TenantBusinessActionCore core = new TenantBusinessActionCore(parent.route.binding, parent,
            intent.tenantCode, intent.tenantId, PeriodBusinessAction.CLOSE.permissions,
            sqlAccess("fixed_asset", "", "", ""), Set.of());
        try {
            core.checkCurrentAction();
            return new AssetBusinessScope(core);
        } catch (RuntimeException | Error failure) {
            core.close();
            throw failure;
        }
    }

    public AssetBusinessScope currentAssetBusiness(BusinessWriteRoute route, AssetBusinessAction action) {
        if (action == null || !action.write) throw actionFailure();
        var core = openTenantBusinessWriteAction(route, action.permissions, action.sqlAccess, Set.of());
        if (action == AssetBusinessAction.ATTACHMENT_MANAGE) {
            // 资产当前没有本人范围的权威归属解析。保管人不是可用来扩大附件权限的凭据。
            requireFullAssetDataScope(core, "当前授权范围无法维护该企业资产附件");
        } else if (action == AssetBusinessAction.ASSET_LABEL_MANAGE) {
            requireFullAssetDataScope(core, "当前授权范围无法维护企业共享资产标签配置");
        } else if (action == AssetBusinessAction.ASSET_LABEL_PREVIEW || action == AssetBusinessAction.ASSET_LABEL_OUTPUT) {
            bindAssetOwnerScope(core, "asset:view");
        } else if (action == AssetBusinessAction.ASSET_EXPORT) {
            bindAssetOwnerScope(core, "asset:export");
        }
        return new AssetBusinessScope(core, action);
    }

    public FundBusinessScope currentFundBusiness(String tenant, FundBusinessAction action) {
        if (action == null || action.write) throw actionFailure();
        return new FundBusinessScope(openTenantBusinessReadAction(tenant, action.permissions, action.sqlAccess), action);
    }

    public FundBusinessScope currentFundBusiness(BusinessWriteRoute route, FundBusinessAction action) {
        if (action == null || !action.write) throw actionFailure();
        return new FundBusinessScope(openTenantBusinessWriteAction(route, action.permissions, action.sqlAccess, Set.of()), action);
    }

    public ExternalSystemScope currentExternalSystemRead(String tenantCode) {
        var core = openTenantBusinessReadAction(tenantCode, List.of("external:manage"),
            sqlAccess("external_system", "", "", ""));
        return externalSystemScope(core);
    }

    public ExternalSystemScope currentExternalSystemWrite(BusinessWriteRoute route) {
        var core = openTenantBusinessWriteAction(route, List.of("external:manage"),
            sqlAccess("external_system", "external_system", "external_system", ""), Set.of());
        return externalSystemScope(core);
    }

    private static ExternalSystemScope externalSystemScope(TenantBusinessActionCore core) {
        // 来源主档由企业管理，当前路由不把无归属解析的本人授权扩大为企业全量。
        core.fullDataScopeDenial = "当前范围无法管理本企业外部来源";
        try {
            core.checkCurrentAction();
            return new ExternalSystemScope(core);
        } catch (RuntimeException | Error failure) {
            core.close();
            throw failure;
        }
    }

    ThemeSettingsScope currentThemeSave(BusinessWriteRoute route) {
        return new ThemeSettingsScope(openTenantBusinessWriteAction(route, List.of(TenantThemeService.EDIT_ACTION),
            sqlAccess("tenant_config", "", "tenant_config", ""), Set.of()));
    }

    /** 主动补初始化和失败重试是独立动作，各自锁内核验当前本企成员权限。 */
    InitializationWriteScope currentInitializationWrite(BusinessWriteRoute route, TenantInitializationOperation.Action action) {
        String permission = switch (action) {
            case MANUAL -> "tenant:initialize_manual";
            case RETRY -> "tenant:initialize_retry";
        };
        return new InitializationWriteScope(openTenantBusinessWriteAction(route, List.of(permission),
            sqlAccess("tenant_config initialization_component", "initialization_component", "tenant_config", ""), Set.of()),
            permission);
    }

    MappingInitializationScope currentMappingInitialization(InitializationWriteScope parent,
        TenantQueryModels.InitializationComponent component) {
        parent.requireInitializationComponentAccess(component);
        String kind = switch (component) {
            case VOUCHER_SUBJECT_MAPPINGS -> "SUBJECT";
            case VOUCHER_AUXILIARY_MAPPINGS -> "AUXILIARY";
            default -> throw actionFailure();
        };
        return initializationMappingScope(parent, kind, true);
    }

    MappingInitializationScope currentRuleInitializationMappings(InitializationWriteScope parent, boolean auxiliary) {
        parent.requireInitializationComponentAccess(TenantQueryModels.InitializationComponent.VOUCHER_RULES);
        return initializationMappingScope(parent, auxiliary ? "AUXILIARY" : "SUBJECT", false);
    }

    private MappingInitializationScope initializationMappingScope(InitializationWriteScope parent, String kind, boolean write) {
        var core = openTenantBusinessWriteAction(parent.core.writeRoute, List.of(parent.permission),
            sqlAccess("AUXILIARY".equals(kind) ? "accounting_mapping_version auxiliary_type" : "accounting_mapping_version",
                write ? "accounting_mapping_version" : "", "", ""), Set.of());
        return new MappingInitializationScope(core, kind);
    }

    SubjectInitializationScope currentInitializationMappingSubjectRead(InitializationWriteScope parent, int fiscalYear,
        TenantQueryModels.InitializationComponent component) {
        parent.requireInitializationComponentAccess(component);
        if (component != TenantQueryModels.InitializationComponent.VOUCHER_SUBJECT_MAPPINGS
            && component != TenantQueryModels.InitializationComponent.VOUCHER_AUXILIARY_MAPPINGS
            && component != TenantQueryModels.InitializationComponent.VOUCHER_RULES) throw actionFailure();
        return initializationSubjectScope(parent, fiscalYear, true);
    }

    RuleInitializationScope currentRuleInitialization(InitializationWriteScope parent) {
        parent.requireInitializationComponentAccess(TenantQueryModels.InitializationComponent.VOUCHER_RULES);
        return new RuleInitializationScope(openTenantBusinessWriteAction(parent.core.writeRoute, List.of(parent.permission),
            sqlAccess("accounting_rule_version", "accounting_rule_version", "", ""), Set.of()));
    }

    public static final class RuleInitializationScope implements AutoCloseable {
        private final TenantBusinessActionCore core;

        private RuleInitializationScope(TenantBusinessActionCore core) { this.core = core; }

        public void requireMapperSession(org.mybatis.spring.SqlSessionTemplate sessions) {
            core.checkCurrentAction();
            core.writeRoute.requireMapperSession(sessions);
        }

        public void beforeSql() { core.beforeSql(); }
        public void afterSql() { core.afterSql(); }
        @Override public void close() { core.close(); }

        public String getReadRuleTable() {
            core.claim(BusinessTableAccess.select("accounting_rule_version"));
            return core.table("accounting_rule_version", BusinessSqlOperation.SELECT);
        }

        public String getInsertRuleTable() {
            core.claim(BusinessTableAccess.insert("accounting_rule_version"));
            return core.table("accounting_rule_version", BusinessSqlOperation.INSERT);
        }
    }

    public static final class MappingInitializationScope implements AutoCloseable {
        private final TenantBusinessActionCore core;
        private final String kind;

        private MappingInitializationScope(TenantBusinessActionCore core, String kind) {
            this.core = core;
            this.kind = kind;
        }

        public String getKind() { return kind; }

        public void requireMapperSession(org.mybatis.spring.SqlSessionTemplate sessions) {
            core.checkCurrentAction();
            core.writeRoute.requireMapperSession(sessions);
        }

        public void beforeSql() { core.beforeSql(); }
        public void afterSql() { core.afterSql(); }
        @Override public void close() { core.close(); }

        public String getReadMappingTable() {
            core.claim(BusinessTableAccess.select("accounting_mapping_version"));
            return core.table("accounting_mapping_version", BusinessSqlOperation.SELECT);
        }

        public String getReadAuxiliaryTypeTable() {
            core.claim(BusinessTableAccess.select("auxiliary_type"));
            return core.table("auxiliary_type", BusinessSqlOperation.SELECT);
        }

        public String getInsertMappingTable() {
            core.claim(BusinessTableAccess.insert("accounting_mapping_version"));
            return core.table("accounting_mapping_version", BusinessSqlOperation.INSERT);
        }
    }

    public VoucherBusinessScope currentInitializationVoucherTemplates(InitializationWriteScope parent) {
        parent.requireInitializationComponentAccess(TenantQueryModels.InitializationComponent.BUSINESS_VOUCHER_TEMPLATES);
        var action = VoucherBusinessAction.FORMAL_TEMPLATE_ADOPT;
        var core = openTenantBusinessWriteAction(parent.core.writeRoute, List.of(parent.permission), action.sqlAccess, Set.of());
        return new VoucherBusinessScope(core, action, parent);
    }

    VoucherBusinessScope currentRuleInitializationTemplates(InitializationWriteScope parent) {
        parent.requireInitializationComponentAccess(TenantQueryModels.InitializationComponent.VOUCHER_RULES);
        var action = VoucherBusinessAction.FORMAL_TEMPLATE_VIEW;
        var core = openTenantBusinessWriteAction(parent.core.writeRoute, List.of(parent.permission), action.sqlAccess, Set.of());
        return new VoucherBusinessScope(core, action, parent);
    }

    public VoucherBusinessScope currentInitializationVoucherTypes(VoucherBusinessScope templates,
        org.mybatis.spring.SqlSessionTemplate sessions) {
        templates.requireInitializationVoucherMapper(sessions);
        var parent = templates.initializationParent;
        var tenantId = templates.getTenantId().toString();
        parent.beforeSql();
        boolean oldSkip = sessions.getMapper(TenantInitializationWriteMapper.class).hasOriginalSkipWithoutVoucherTypes(parent, tenantId);
        parent.afterSql();
        if (!oldSkip) throw new BusinessException(1092, "缺少跳过建账时未生成凭证类型的原始记录", HttpStatus.CONFLICT);
        var permissions = parent.isRetry() ? List.of(parent.permission, "tenant:initialize_manual") : List.of(parent.permission);
        var core = openTenantBusinessWriteAction(parent.core.writeRoute, permissions, sqlAccess(
            "voucher_type voucher voucher_template voucher_template_change_log business_number_reservation "
                + "accounting_rule_version accounting_period_rule fund_voucher_rule print_template audit_event audit_archive_index",
            "voucher_type", "", ""), Set.of());
        return new VoucherBusinessScope(core, VoucherBusinessAction.FORMAL_TEMPLATE_ADOPT, parent);
    }

    /** 补初始化沿父动作的本企成员与主事务，不借用独立科目维护权限或平台创建身份。 */
    SubjectInitializationScope currentManualSubjectInitialization(InitializationWriteScope parent, int fiscalYear) {
        parent.revalidate();
        if (parent.isRetry()) throw actionFailure();
        return initializationSubjectScope(parent, fiscalYear, false);
    }

    /** 报表初始化和重试只读真实年度科目，不借用科目写权。 */
    SubjectInitializationScope currentInitializationReportSubjectRead(InitializationWriteScope parent, int fiscalYear,
        TenantQueryModels.InitializationComponent component) {
        requireInitializationReportComponent(parent, component);
        return initializationSubjectScope(parent, fiscalYear, true);
    }

    private SubjectInitializationScope initializationSubjectScope(InitializationWriteScope parent, int fiscalYear, boolean readOnly) {
        if (fiscalYear < 1 || fiscalYear > 9999) throw actionFailure();
        String tenantCode = parent.core.tenant();
        ActionCore core = new ActionCore(parent.core.binding, ActionPurpose.SUBJECT_INITIALIZE,
            tenantCode, fiscalYear, false, parent.core.writeRoute, false, null, parent);
        core.tablePrefix = tenantCode.toLowerCase(Locale.ROOT);
        try {
            core.checkCurrentAction();
            return new SubjectInitializationScope(core, readOnly);
        } catch (RuntimeException | Error failure) {
            core.close();
            throw failure;
        }
    }

    /** 01只读正式发布模板，并在本企追加副本、版本及配套规则。此路径没有报表通用改写权限。 */
    ReportWriteScope currentManualReportInitialization(InitializationWriteScope parent, TenantQueryModels.InitializationComponent component) {
        requireInitializationReportComponent(parent, component);
        String insertTables = component == TenantQueryModels.InitializationComponent.REPORT_TEMPLATES
            ? "report_template report_template_line report_template_version" : "report_generation_rule";
        var core = openTenantBusinessWriteAction(parent.core.writeRoute, List.of(parent.permission),
            sqlAccess("tenant_config report_template report_template_line report_template_version report_generation_rule "
                    + "platform_system_report_template platform_system_report_template_line platform_system_report_template_version",
                insertTables, "", ""),
            REPORT_PLATFORM_TEMPLATE_TABLE_SET);
        return new ReportWriteScope(core, parent, component);
    }

    private static void requireInitializationReportComponent(InitializationWriteScope parent, TenantQueryModels.InitializationComponent component) {
        if (component != TenantQueryModels.InitializationComponent.REPORT_TEMPLATES
            && component != TenantQueryModels.InitializationComponent.REPORT_GENERATION_RULES) throw actionFailure();
        parent.requireInitializationComponentAccess(component);
    }

    /** 只把原补初始化连接和成员交给10追加企业审计。 */
    public BusinessAuditAppendScope currentManualReportAudit(ReportWriteScope scope) {
        scope.requireManualInitialization();
        return currentHomeBusinessAuditAppend(scope.core.writeRoute);
    }

    /** 资产补初始化只允许复制分类并维护其科目用途，不开放资产卡片或分类维护。 */
    public AssetBusinessScope currentManualAssetCategoryInitialization(InitializationWriteScope parent) {
        parent.requireInitializationComponentAccess(TenantQueryModels.InitializationComponent.ASSET_CATEGORIES);
        return new AssetBusinessScope(openTenantBusinessWriteAction(parent.core.writeRoute, List.of(parent.permission),
            sqlAccess("asset_category accounting_subject accounting_subject_year_version accounting_subject_version",
                "asset_category", "accounting_subject", ""), Set.of()));
    }

    PeriodBusinessScope currentManualOpeningPeriod(InitializationWriteScope parent, YearMonth bookStart) {
        parent.revalidate();
        if (bookStart == null || bookStart.getYear() < 1000 || bookStart.getYear() > 9999) throw actionFailure();
        var action = PeriodBusinessAction.MANUAL_INITIALIZATION;
        return new PeriodBusinessScope(openTenantBusinessWriteAction(parent.core.writeRoute,
            List.of(parent.permission), action.sqlAccess, Set.of()), action, bookStart);
    }

    BusinessAuditAppendScope currentManualInitializationAudit(InitializationWriteScope scope) {
        scope.revalidate();
        return currentHomeBusinessAuditAppend(scope.core.writeRoute);
    }

    NoticeInternalWriteScope currentManualInitializationNotice(InitializationWriteScope parent, String operationId,
        String requestKey) {
        parent.revalidate();
        TenantInitializationOperation.requireRequestKey(operationId);
        TenantInitializationOperation.requireRequestKey(requestKey);
        var route = parent.core.writeRoute;
        route.requireAccountingHomeWrite();
        var scope = new NoticeInternalWriteScope(source, route.holder, route.connection, route.owner,
            route.route.tenantCode, route.route.tenantId, NoticePublishSource.TENANT_INITIALIZATION, false, null);
        scope.initializationParent = parent;
        scope.initializationOperationId = operationId;
        scope.initializationRequestKey = requestKey;
        return scope;
    }

    ThemeSettingsScope currentThemeReceiptRead(String tenantCode) {
        return new ThemeSettingsScope(openTenantBusinessReadAction(tenantCode, List.of(TenantThemeService.EDIT_ACTION),
            sqlAccess("tenant_config", "", "", "")));
    }

    BusinessAuditAppendScope currentThemeChangeAudit(ThemeSettingsScope scope) {
        scope.core.checkCurrentAction();
        return currentHomeBusinessAuditAppend(scope.core.writeRoute);
    }

    public VoucherBusinessScope currentVoucherBusiness(String tenant, VoucherBusinessAction action) {
        if (action == null || action.write) throw actionFailure();
        return new VoucherBusinessScope(openTenantBusinessReadAction(tenant, action.permissions, action.sqlAccess,
            action == VoucherBusinessAction.VOUCHER_VIEW ? CASH_FLOW_PUBLIC_TABLES : Set.of()), action);
    }

    public VoucherBusinessScope currentVoucherBusiness(BusinessWriteRoute route, VoucherBusinessAction action) {
        if (action == null || !action.write) throw actionFailure();
        return new VoucherBusinessScope(openTenantBusinessWriteAction(route, action.permissions, action.sqlAccess, Set.of()), action);
    }

    /** 从本企固定建账配置取得首次迁移起始年，期间未解析前只开放该单行投影。 */
    public InitialBalanceBookStartScope currentInitialBalanceBookStart(String tenantCode) {
        return new InitialBalanceBookStartScope(openTenantBusinessReadAction(tenantCode, List.of("balance:view"),
            sqlAccess("tenant_config", "", "", "")));
    }

    public InitialBalanceBookStartScope currentInitialBalanceBookStart(BusinessWriteRoute route) {
        return new InitialBalanceBookStartScope(openTenantBusinessWriteAction(route, List.of("balance:manage"),
            sqlAccess("tenant_config", "", "", ""), Set.of()));
    }

    public static final class InitialBalanceBookStartScope implements AutoCloseable {
        private static final BusinessTableAccess CONFIG = BusinessTableAccess.select("tenant_config");
        private final TenantBusinessActionCore core;

        private InitialBalanceBookStartScope(TenantBusinessActionCore core) { this.core = core; }

        public void beforeSql() { core.beforeSql(); }
        public void afterSql() { core.afterSql(); }
        public String getInitialBalanceConfigurationTable() { return core.table(CONFIG.logicalTable(), CONFIG.operation()); }

        public static InitialBalanceBookStartScope requireForSql(InitialBalanceBookStartScope scope) {
            if (scope == null) throw actionFailure();
            scope.core.claim(CONFIG);
            return scope;
        }

        @Override public void close() { core.close(); }
    }

    /** 归档只读凭证目标表；调用者必须持TenantArchiveService签发的单次锁定上下文。 */
    public VoucherArchiveReadScope currentTenantArchiveVoucherRead(
        TenantArchiveService.VoucherArchiveReadIntent intent) {
        if (intent == null) throw actionFailure();
        TenantLifecycleFenceState expected = intent.claim();
        if (expected == null || expected.tenantId() <= 0 || expected.status() == null
            || expected.tenantCode() == null || "system".equalsIgnoreCase(expected.tenantCode())
            || !TenantLifecycleFenceRepository.keyFor(expected.tenantCode()).equals(expected.fenceKey())) {
            throw actionFailure();
        }
        RouteBinding binding = openBinding();
        try {
            JwtUserPrincipal principal = binding.principal;
            if (principal.isCrossTenant() || !"system".equalsIgnoreCase(principal.tenantCode())
                || !"system".equalsIgnoreCase(principal.homeTenantCode())) throw actionFailure();
            managementAccess.requireSystem("tenant:delete");
            TenantLifecycleFenceState locked = fences.lockForShare(expected.tenantCode());
            binding.requireBinding();
            TenantDirectoryRow target = checkedLockedDirectory(expected.tenantCode(), locked, binding);
            if (target.getId() != expected.tenantId()
                || !target.getTenantCode().equals(expected.tenantCode())
                || !target.getFenceKey().equals(expected.fenceKey())
                || !target.getStatus().equals(expected.status().name())) throw actionFailure();
            return new VoucherArchiveReadScope(binding, target.getTenantCode(), managementAccess);
        } catch (RuntimeException | Error failure) {
            binding.close();
            throw failure;
        }
    }

    /** 归档只读固定企业表；只接受当前目录提供的显式列和目标企业物理表。 */
    public TenantArchiveTableReadScope currentTenantArchiveTableRead(
        TenantArchiveService.FixedTableArchiveIntent intent) {
        if (intent == null) throw actionFailure();
        TenantLifecycleFenceState expected = intent.claim();
        if (!validArchiveState(expected)) throw actionFailure();
        Map<String, TenantTableGroupProvisioner.FixedEnterpriseTableDescriptor> tables =
            checkedFixedEnterpriseTables(expected.tenantCode(), intent.catalogSha256(), intent.tables());
        RouteBinding binding = openBinding();
        try {
            requireSystemTenantDelete(binding);
            managementAccess.requireSystem("tenant:delete");
            if (!intent.uses(binding.connection)) throw actionFailure();
            TenantLifecycleFenceState locked = fences.lockForShare(expected.tenantCode());
            binding.requireBinding();
            intent.requireCurrent();
            managementAccess.requireSystem("tenant:delete");
            TenantDirectoryRow target = checkedLockedDirectory(expected.tenantCode(), locked, binding);
            if (!sameLifecycleTarget(expected, target)) throw actionFailure();
            return new TenantArchiveTableReadScope(binding, intent, target.getTenantCode(), target.getId(), tables,
                managementAccess);
        } catch (RuntimeException | Error failure) {
            binding.close();
            throw failure;
        }
    }

    /** 归档公共投影只允许读取目标成员边与审计白名单登录事件。 */
    public TenantArchivePublicProjectionReadScope currentTenantArchivePublicProjectionRead(
        TenantArchiveService.PublicProjectionArchiveIntent intent) {
        if (intent == null) throw actionFailure();
        TenantLifecycleFenceState expected = intent.claim();
        if (!validArchiveState(expected)) throw actionFailure();
        RouteBinding binding = openBinding();
        try {
            requireSystemTenantDelete(binding);
            managementAccess.requireSystem("tenant:delete");
            if (!intent.uses(binding.connection)) throw actionFailure();
            TenantLifecycleFenceState locked = fences.lockForShare(expected.tenantCode());
            binding.requireBinding();
            intent.requireCurrent();
            managementAccess.requireSystem("tenant:delete");
            TenantDirectoryRow target = checkedLockedDirectory(expected.tenantCode(), locked, binding);
            if (!sameLifecycleTarget(expected, target)) throw actionFailure();
            return new TenantArchivePublicProjectionReadScope(binding, intent,
                target.getTenantCode(), target.getId(), managementAccess);
        } catch (RuntimeException | Error failure) {
            binding.close();
            throw failure;
        }
    }

    /** 删除或重置固定企业表；只接受同一READ_COMMITTED主事务和已确认的禁用企业。 */
    public TenantLifecycleTableDeleteScope currentTenantLifecycleTableDelete(
        TenantArchiveService.FixedTableDeleteIntent intent) {
        if (intent == null) throw actionFailure();
        TenantLifecycleFenceState expected = intent.claim();
        if (!validArchiveState(expected) || expected.status() != TenantStatus.disabled) throw actionFailure();
        String operation = intent.operation();
        Map<String, TenantTableGroupProvisioner.FixedEnterpriseTableDescriptor> tables =
            checkedFixedEnterpriseTables(expected.tenantCode(), intent.catalogSha256(), intent.tables());
        RouteBinding binding = openBinding();
        try {
            requireSystemTenantDelete(binding);
            if (requireWritableTransaction(source) != binding.holder || !intent.uses(binding.connection)) {
                throw actionFailure();
            }
            managementAccess.requireSystem("tenant:delete");
            TenantLifecycleFenceState locked = fences.lockForUpdate(expected.tenantCode());
            binding.requireBinding();
            intent.requireCurrent();
            managementAccess.requireSystem("tenant:delete");
            TenantDirectoryRow target = checkedLockedDirectory(expected.tenantCode(), locked, binding);
            if (!sameLifecycleTarget(expected, target) || !"disabled".equals(target.getStatus())) throw actionFailure();
            return new TenantLifecycleTableDeleteScope(binding, intent, target.getTenantCode(), target.getId(),
                operation, tables, managementAccess);
        } catch (RuntimeException | Error failure) {
            binding.close();
            throw failure;
        }
    }

    private static void requireSystemTenantDelete(RouteBinding binding) {
        JwtUserPrincipal principal = binding.principal;
        if (principal.isCrossTenant() || !"system".equalsIgnoreCase(principal.tenantCode())
            || !"system".equalsIgnoreCase(principal.homeTenantCode())) throw actionFailure();
    }

    private static boolean validArchiveState(TenantLifecycleFenceState state) {
        return state != null && state.tenantId() > 0 && state.status() != null && state.tenantCode() != null
            && !"system".equalsIgnoreCase(state.tenantCode())
            && TenantLifecycleFenceRepository.keyFor(state.tenantCode()).equals(state.fenceKey());
    }

    private static boolean sameLifecycleTarget(TenantLifecycleFenceState state, TenantDirectoryRow target) {
        return state.tenantId() == target.getId() && state.tenantCode().equals(target.getTenantCode())
            && state.fenceKey().equals(target.getFenceKey()) && state.status().name().equals(target.getStatus());
    }

    private static Map<String, TenantTableGroupProvisioner.FixedEnterpriseTableDescriptor> checkedFixedEnterpriseTables(
        String tenantCode, String catalogSha256,
        List<TenantTableGroupProvisioner.FixedEnterpriseTableDescriptor> tables) {
        if (tenantCode == null || catalogSha256 == null || !catalogSha256.matches("[A-Fa-f0-9]{64}")
            || tables == null || tables.isEmpty()) throw actionFailure();
        String prefix = tenantCode.toLowerCase(Locale.ROOT) + "_";
        var checked = new java.util.LinkedHashMap<String, TenantTableGroupProvisioner.FixedEnterpriseTableDescriptor>();
        for (var table : tables) {
            if (table == null || table.logicalName() == null || !table.logicalName().matches("[a-z][a-z0-9_]*")
                || !prefix.concat(table.logicalName()).equals(table.physicalName())
                || !catalogSha256.equals(table.catalogSha256()) || table.columns() == null || table.columns().isEmpty()
                || checked.containsKey(table.logicalName())) throw actionFailure();
            var columns = new java.util.HashSet<String>();
            for (var column : table.columns()) {
                if (column == null || column.name() == null || !column.name().matches("[a-z][a-z0-9_]*")
                    || !columns.add(column.name())) throw actionFailure();
            }
            checked.put(table.logicalName(), table);
        }
        return Map.copyOf(checked);
    }

    /** 仅消费归档服务签发的管理员身份核验意图。 */
    public TenantResetAdministratorProofScope currentTenantResetAdministratorProof(
        TenantArchiveService.ResetAdministratorProofIntent intent) {
        if (intent == null) throw actionFailure();
        TenantLifecycleFenceState expected = intent.claim();
        if (expected == null) throw actionFailure();
        String tenantCode = intent.tenantCode();
        Long tenantId = intent.tenantId();
        Long initialAdministratorUserId = intent.initialAdministratorUserId();
        RouteBinding binding = openIdentityLifecycleBinding(expected, tenantCode, tenantId,
            intent::uses, intent::requireCurrent);
        try {
            if (initialAdministratorUserId == null || initialAdministratorUserId <= 0) throw actionFailure();
            Map<String, TenantTableGroupProvisioner.FixedEnterpriseTableDescriptor> tables =
                checkedFixedEnterpriseTables(expected.tenantCode(), intent.catalogSha256(), intent.tables());
            requireIdentityEnterpriseTables(tables, true);
            return new TenantResetAdministratorProofScope(binding, intent, expected.tenantCode(),
                expected.tenantId(), initialAdministratorUserId, tables, managementAccess);
        } catch (RuntimeException | Error failure) {
            binding.close();
            throw failure;
        }
    }

    /** 清理权限只随同一受信重置意图及其复核授权存在。 */
    public TenantResetIdentityCleanupScope currentTenantResetIdentityCleanup(
        TenantArchiveService.ResetIdentityCleanupIntent intent) {
        if (intent == null) throw actionFailure();
        TenantLifecycleFenceState expected = intent.claim();
        if (expected == null) throw actionFailure();
        String tenantCode = intent.tenantCode();
        Long tenantId = intent.tenantId();
        Long initialAdministratorUserId = intent.initialAdministratorUserId();
        Runnable intentCheck = intent::requireCurrent;
        RouteBinding binding = openIdentityLifecycleBinding(expected, tenantCode, tenantId,
            intent::uses, intentCheck);
        try {
            if (initialAdministratorUserId == null || initialAdministratorUserId <= 0) throw actionFailure();
            Map<String, TenantTableGroupProvisioner.FixedEnterpriseTableDescriptor> tables =
                checkedFixedEnterpriseTables(expected.tenantCode(), intent.catalogSha256(), intent.tables());
            requireIdentityEnterpriseTables(tables, false);
            return new TenantResetIdentityCleanupScope(binding, intentCheck, expected.tenantCode(),
                expected.tenantId(), initialAdministratorUserId, tables, managementAccess);
        } catch (RuntimeException | Error failure) {
            binding.close();
            throw failure;
        }
    }

    /** 成员身份删除只能消费已完成原固定表删除认领的 DELETE 意图。 */
    public TenantIdentityMemberDeleteScope currentTenantIdentityMemberDelete(
        TenantArchiveService.FixedTableDeleteIntent intent) {
        if (intent == null) throw actionFailure();
        TenantLifecycleFenceState expected = intent.claimMemberDelete();
        if (expected == null || !"DELETE".equals(intent.operation())) throw actionFailure();
        RouteBinding binding = openIdentityLifecycleBinding(expected, expected.tenantCode(),
            expected.tenantId(), intent::uses, intent::requireCurrent);
        try {
            return new TenantIdentityMemberDeleteScope(binding, intent, expected.tenantCode(),
                expected.tenantId(), managementAccess);
        } catch (RuntimeException | Error failure) {
            binding.close();
            throw failure;
        }
    }

    private RouteBinding openIdentityLifecycleBinding(TenantLifecycleFenceState expected, String tenantCode,
        Long tenantId, java.util.function.Predicate<Connection> usesConnection, Runnable intentCheck) {
        if (usesConnection == null || intentCheck == null) throw actionFailure();
        RouteBinding binding = openBinding();
        try {
            requireSystemTenantDelete(binding);
            managementAccess.requireSystem("tenant:delete");
            if (!validIdentityLifecycleState(expected) || tenantCode == null || tenantId == null || tenantId <= 0
                || !expected.tenantCode().equals(tenantCode) || expected.tenantId() != tenantId.longValue()) {
                throw actionFailure();
            }
            try {
                TenantCodeValidator.requireValid(tenantCode);
            } catch (IllegalArgumentException invalid) {
                throw actionFailure();
            }
            if (requireWritableTransaction(source) != binding.holder || !usesConnection.test(binding.connection)) {
                throw actionFailure();
            }
            intentCheck.run();
            TenantLifecycleFenceState locked = fences.lockForUpdate(expected.tenantCode());
            binding.requireBinding();
            intentCheck.run();
            managementAccess.requireSystem("tenant:delete");
            TenantDirectoryRow target = checkedLockedDirectory(expected.tenantCode(), locked, binding);
            if (!sameLifecycleTarget(expected, target) || !"disabled".equals(target.getStatus())) {
                throw actionFailure();
            }
            return binding;
        } catch (RuntimeException | Error failure) {
            binding.close();
            throw failure;
        }
    }

    private static boolean validIdentityLifecycleState(TenantLifecycleFenceState state) {
        return validArchiveState(state) && state.status() == TenantStatus.disabled;
    }

    private static void requireIdentityEnterpriseTables(
        Map<String, TenantTableGroupProvisioner.FixedEnterpriseTableDescriptor> tables, boolean requireRole) {
        if (tables == null || !tables.containsKey("user") || (requireRole && !tables.containsKey("role"))) {
            throw actionFailure();
        }
    }


    public enum UserManageAction {
        VIEW("user:view", false), CREATE("user:create", true), EDIT("user:edit", true),
        STATUS("user:status", true), DELETE("user:delete", true), RESET_PASSWORD("user:reset_password", true),
        TENANT_ADMIN_RESET_PASSWORD("user:reset_password", true), EXPORT("user:export", true);
        private final String permission;
        private final boolean write;
        UserManageAction(String permission, boolean write) { this.permission = permission; this.write = write; }
    }

    public enum RoleManageAction {
        VIEW("role:view", null, false), CREATE("role:create", null, true),
        UPDATE("role:edit", "role:config", true), DELETE("role:delete", null, true);
        private final String permission;
        private final String alternativePermission;
        private final boolean write;
        RoleManageAction(String permission, String alternativePermission, boolean write) {
            this.permission = permission;
            this.alternativePermission = alternativePermission;
            this.write = write;
        }
    }

    public enum RoleManagePermission {
        EDIT("role:edit"), CONFIG("role:config");
        private final String permission;
        RoleManagePermission(String permission) { this.permission = permission; }
    }

    /** 只消费本人凭据真实更新后签出的固定审计意图，不取得企业业务权限或新生命周期锁。 */
    public IdentityAuditAppendScope currentIdentityAuditAppend(com.fms.auth.AuthService.PasswordChangeIntent intent) {
        if (intent == null) throw actionFailure();
        intent.requireCurrent();
        RouteBinding binding = openBinding();
        try {
            if (binding.connection != intent.connection() || binding.principal.userId() != intent.userId()
                || binding.principal.isCrossTenant() || !binding.principal.homeTenantCode().equals(intent.tenantCode())
                || !binding.principal.tenantCode().equals(intent.tenantCode())) throw actionFailure();
            requireBoundAuditSession(platformBusinessAuditSessions, source, binding.connection);
            return new IdentityAuditAppendScope(binding, source, platformBusinessAuditSessions, intent);
        } catch (RuntimeException | Error failure) {
            binding.close();
            throw failure;
        }
    }

    public static final class IdentityAuditAppendScope implements AutoCloseable {
        private enum Stage { OPEN, ALLOCATING, ALLOCATED, FROZEN, LOCKED, APPENDING, DONE }
        private final RouteBinding binding;
        private final DataSource source;
        private final org.mybatis.spring.SqlSessionTemplate sessions;
        private final com.fms.auth.AuthService.PasswordChangeIntent intent;
        private final String prefix;
        private Stage stage = Stage.OPEN;
        private Long eventId;
        private com.fms.audit.TenantAuditEventRow frozen;
        private boolean guardClaimed;

        private IdentityAuditAppendScope(RouteBinding binding, DataSource source,
            org.mybatis.spring.SqlSessionTemplate sessions, com.fms.auth.AuthService.PasswordChangeIntent intent) {
            this.binding = binding; this.source = source; this.sessions = sessions; this.intent = intent;
            String tenant = intent.tenantCode();
            TenantCodeValidator.requireValid(tenant);
            if ("system".equalsIgnoreCase(tenant)) throw actionFailure();
            this.prefix = tenant.toLowerCase(Locale.ROOT);
            requireBound();
        }
        private void requireBound() {
            binding.requireBinding();
            intent.requireCurrent();
            if (intent.connection() != binding.connection) throw actionFailure();
            requireBoundAuditSession(sessions, source, binding.connection);
        }
        public void requireSession(org.mybatis.spring.SqlSessionTemplate expected) {
            if (expected != sessions) throw actionFailure();
            requireBound();
        }
        public static IdentityAuditAppendScope requireForAllocation(IdentityAuditAppendScope scope) {
            if (scope == null) throw actionFailure();
            scope.requireBound();
            if (scope.stage != Stage.OPEN) throw actionFailure();
            scope.stage = Stage.ALLOCATING;
            return scope;
        }
        public long acceptAllocated(java.math.BigInteger id) {
            requireBound();
            if (stage != Stage.ALLOCATING || id == null || id.signum() <= 0 || id.bitLength() > 63) throw actionFailure();
            eventId = id.longValueExact(); stage = Stage.ALLOCATED; return eventId;
        }
        public void freeze(com.fms.audit.TenantAuditEventRow row) {
            requireBound();
            if (stage != Stage.ALLOCATED || row == null || !eventId.equals(row.eventId()) || !intent.matches(row)) throw actionFailure();
            frozen = row; stage = Stage.FROZEN;
        }
        public static IdentityAuditAppendScope requireForGuard(IdentityAuditAppendScope scope) {
            if (scope == null) throw actionFailure();
            scope.requireBound();
            if (scope.stage != Stage.FROZEN || scope.guardClaimed) throw actionFailure();
            scope.guardClaimed = true;
            return scope;
        }
        public String getGuardTable() {
            requireBound();
            if (stage != Stage.FROZEN || !guardClaimed) throw actionFailure();
            return prefix + "_audit_identity_guard";
        }
        public void confirmGuard(List<Integer> rows) {
            requireBound();
            if (stage != Stage.FROZEN || !guardClaimed || !List.of(1).equals(rows)) throw actionFailure();
            stage = Stage.LOCKED;
        }
        public static IdentityAuditAppendScope requireForInsert(IdentityAuditAppendScope scope,
            com.fms.audit.TenantAuditEventRow row) {
            if (scope == null) throw actionFailure();
            scope.requireBound();
            if (scope.stage != Stage.LOCKED || scope.frozen != row) throw actionFailure();
            scope.stage = Stage.APPENDING;
            return scope;
        }
        public String getEventTable() {
            requireBound();
            if (stage != Stage.APPENDING) throw actionFailure();
            return prefix + "_audit_event";
        }
        public void complete(int affected) {
            requireBound();
            if (stage != Stage.APPENDING || affected != 1) throw actionFailure();
            stage = Stage.DONE;
        }
        @Override public void close() { binding.close(); }
    }
    public UserManageScope currentUserManage(String tenant, UserManageAction action) {
        if (action == null || action == UserManageAction.TENANT_ADMIN_RESET_PASSWORD) throw actionFailure();
        return new UserManageScope(openHomeAction(tenant, ActionPurpose.user(action)));
    }

    /** 平台system/system非跨企入口沿原动作权限复核；目标核可信目录及生命周期，CREATE配置单独只读认领。 */
    public UserManageScope currentPlatformUserManage(String targetTenant, UserManageAction action) {
        if (targetTenant == null || action == null || action == UserManageAction.TENANT_ADMIN_RESET_PASSWORD
            || action == UserManageAction.EXPORT
            || "system".equalsIgnoreCase(targetTenant)) throw actionFailure();
        TenantCodeValidator.requireValid(targetTenant);
        RouteBinding binding = openBinding();
        ActionCore core = null;
        try {
            JwtUserPrincipal principal = binding.principal;
            if (principal.isCrossTenant() || !"system".equalsIgnoreCase(principal.tenantCode())
                || !"system".equalsIgnoreCase(principal.homeTenantCode())) throw actionFailure();

            ActionPurpose purpose = ActionPurpose.user(action);
            managementAccess.requireSystem(purpose.permission);
            binding.requireBinding();
            TenantLifecycleFenceState locked = purpose.exclusive()
                ? fences.lockForUpdate(targetTenant) : fences.lockForShare(targetTenant);
            binding.requireBinding();
            TenantDirectoryRow target = checkedLockedDirectory(targetTenant, locked, binding);
            requireEnabled(target);
            binding.requireBinding();

            core = new ActionCore(binding, purpose, target.getTenantCode(), 0, true, null, true);
            core.tablePrefix = target.getTenantCode().toLowerCase(Locale.ROOT);
            core.tenantId = target.getId();
            core.checkCurrentAction();
            return new UserManageScope(core);
        } catch (RuntimeException | Error failure) {
            if (core == null) binding.close(); else core.close();
            throw failure;
        }
    }

    /** 仅从可信创建链签发初始企业管理员重置能力，并冻结其稳定用户ID。 */
    public UserManageScope currentPlatformTenantAdminReset(String targetTenant) {
        if (targetTenant == null || "system".equalsIgnoreCase(targetTenant) || tenantConfigs == null) {
            throw actionFailure();
        }
        TenantCodeValidator.requireValid(targetTenant);
        RouteBinding binding = openBinding();
        ActionCore core = null;
        try {
            JwtUserPrincipal principal = binding.principal;
            if (principal.isCrossTenant() || !"system".equalsIgnoreCase(principal.tenantCode())
                || !"system".equalsIgnoreCase(principal.homeTenantCode())) throw actionFailure();
            managementAccess.requireSystem(UserManageAction.TENANT_ADMIN_RESET_PASSWORD.permission);
            binding.requireBinding();
            TenantLifecycleFenceState locked = fences.lockForUpdate(targetTenant);
            binding.requireBinding();
            TenantDirectoryRow target = checkedLockedDirectory(targetTenant, locked, binding);
            requireEnabled(target);
            TenantConfigRow configuration = tenantConfigs.findConfiguration(target);
            Long initialAdminUserId = configuration.trustedInitialAdministratorUserId();
            if (initialAdminUserId == null || initialAdminUserId <= 0) throw actionFailure();
            binding.requireBinding();

            ActionPurpose purpose = ActionPurpose.user(UserManageAction.TENANT_ADMIN_RESET_PASSWORD);
            core = new ActionCore(binding, purpose, target.getTenantCode(), 0, true, null, true);
            core.tablePrefix = target.getTenantCode().toLowerCase(Locale.ROOT);
            core.tenantId = target.getId();
            core.fixedTargetUserId = initialAdminUserId;
            core.checkCurrentAction();
            return new UserManageScope(core);
        } catch (RuntimeException | Error failure) {
            if (core == null) binding.close(); else core.close();
            throw failure;
        }
    }

    public RoleManageScope currentRoleManage(String tenant, RoleManageAction action) {
        if (action == null) throw actionFailure();
        return new RoleManageScope(openHomeAction(tenant, ActionPurpose.role(action)));
    }

    public ManagementAuditAppendScope currentManagementAuditAppend(UserManageScope parent) {
        if (parent == null) throw actionFailure();
        return new ManagementAuditAppendScope(requireManagementAuditParent(parent.core));
    }

    public ManagementAuditAppendScope currentManagementAuditAppend(RoleManageScope parent) {
        if (parent == null) throw actionFailure();
        return new ManagementAuditAppendScope(requireManagementAuditParent(parent.core));
    }

    private ActionCore requireManagementAuditParent(ActionCore core) {
        if (core == null || core.binding.source != source
            || !((core.purpose.userManageAction != null && core.purpose.userManageAction.write)
                || (core.purpose.roleManageAction != null && core.purpose.roleManageAction.write))) {
            throw actionFailure();
        }
        core.checkCurrentAction();
        return core;
    }

    private ActionCore openHomeAction(String tenant, ActionPurpose purpose) {
        if (tenant == null || purpose == null) throw actionFailure();
        TenantCodeValidator.requireValid(tenant);
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()
            || !(authentication.getPrincipal() instanceof JwtUserPrincipal)) throw actionFailure();
        JwtUserPrincipal principal = (JwtUserPrincipal) authentication.getPrincipal();
        if (!isOrdinaryHomeRoute(principal, tenant)) throw actionFailure();

        ActionCore core = openAction(tenant, purpose, null, 0);
        try {
            if (core.binding.principal != principal || !isOrdinaryHomeRoute(core.binding.principal, tenant)
                || !tenant.equals(core.tenant)) throw actionFailure();
            return core;
        } catch (RuntimeException | Error failure) {
            core.close();
            throw failure;
        }
    }

    private static boolean isOrdinaryHomeRoute(JwtUserPrincipal principal, String tenant) {
        return !principal.isCrossTenant() && tenant.equals(principal.tenantCode())
            && tenant.equals(principal.homeTenantCode()) && !"system".equalsIgnoreCase(tenant);
    }

    private static ActionPurpose subjectPurpose(SubjectViewAction action) {
        return switch (action) {
            case TREE -> ActionPurpose.SUBJECT_VIEW_TREE;
            case REFERENCE -> ActionPurpose.SUBJECT_VIEW_REFERENCE;
            case EXPORT -> ActionPurpose.SUBJECT_VIEW_EXPORT;
            case ENABLE_PRECHECK -> ActionPurpose.SUBJECT_ENABLE_PRECHECK;
            case DELETE_PRECHECK -> ActionPurpose.SUBJECT_DELETE_PRECHECK;
        };
    }

    private static ActionPurpose reportPurpose(ReportReadAction action) {
        return switch (action) {
            case TEMPLATE_VIEW -> ActionPurpose.REPORT_TEMPLATE_VIEW;
            case RULE_VIEW -> ActionPurpose.REPORT_RULE_VIEW;
            case TEMPLATE_VERSION_VIEW -> ActionPurpose.REPORT_TEMPLATE_VERSION_VIEW;
            case TEMPLATE_EXPORT -> ActionPurpose.REPORT_TEMPLATE_EXPORT;
            case TEMPLATE_PRINT -> ActionPurpose.REPORT_TEMPLATE_PRINT;
            case TRIAL_VIEW -> ActionPurpose.REPORT_TRIAL_VIEW;
            case TRIAL_EXPORT -> ActionPurpose.REPORT_TRIAL_EXPORT;
            case TRIAL_PRINT -> ActionPurpose.REPORT_TRIAL_PRINT;
            case FORMAL_VIEW -> ActionPurpose.REPORT_FORMAL_VIEW;
            case FORMAL_EXPORT -> ActionPurpose.REPORT_FORMAL_EXPORT;
            case FORMAL_PRINT -> ActionPurpose.REPORT_FORMAL_PRINT;
            case FORMAL_GENERATE -> ActionPurpose.REPORT_FORMAL_GENERATE;
            case FORMAL_IMPORT -> ActionPurpose.REPORT_FORMAL_IMPORT;
            case CASHFLOW_MANUAL -> ActionPurpose.REPORT_CASHFLOW_MANUAL;
        };
    }

    /** 普通业务动作可用的年度事实；只有现存动作可以进入，权限码不由调用方传入。 */
    public enum AccountingBusinessAction {
        VOUCHER_CREATE("voucher:create", true),
        VOUCHER_EDIT("voucher:edit", true), VOUCHER_IMPORT("voucher:import", true),
        VOUCHER_SUBMIT("voucher:submit", true), VOUCHER_REVIEW("voucher:review", true), VOUCHER_POST("voucher:post", true),
        CLOSING_VOUCHER_CHECK("period:view", false), CLOSING_VOUCHER_VERIFY("period:close", true),
        CARRY_FORWARD_FACTS("period:carry_forward", false),
        ENTRY_TEMPLATE_VALIDATE("voucher_template:manage", true),
        BALANCE_VIEW("balance:view", false), BALANCE_MANAGE("balance:manage", true),
        BALANCE_IMPORT("balance:import", true), BALANCE_EXPORT("balance:export", false),
        BALANCE_SEAL("balance:seal", true), BALANCE_TRIAL("balance:view", true),
        LEDGER_BALANCE_VIEW("ledger:balance_view", false), LEDGER_GENERAL_VIEW("ledger:general_view", false),
        LEDGER_DETAIL_VIEW("ledger:detail_view", false), LEDGER_JOURNAL_VIEW("ledger:journal_view", false),
        LEDGER_EXPORT("ledger:export", false), LEDGER_PRINT("ledger:print", false),
        REPORT_TRIAL_VIEW("report:trial_view", false), REPORT_TRIAL_EXPORT("report:trial_export", false),
        REPORT_CASHFLOW_MANUAL("report:cashflow_manual", true),
        REPORT_FORMAL_GENERATE("report:formal_generate", true), REPORT_FORMAL_IMPORT("report:formal_import", true);
        private final String permission;
        private final boolean write;
        AccountingBusinessAction(String permission, boolean write) {
            this.permission = permission;
            this.write = write;
        }
        private boolean allowsYearTable(String table) {
            return "accounting_subject_year_version".equals(table) || "accounting_subject_version".equals(table);
        }
        private boolean allowsReadTable(String table) {
            if (this == CARRY_FORWARD_FACTS) {
                return Set.of("tenant_config", "accounting_period", "accounting_period_enabled", "accounting_subject",
                    "accounting_subject_version", "accounting_subject_year_version", "initial_balance", "initial_balance_detail",
                    "initial_balance_combo", "initial_balance_combo_value", "initial_balance_year_state", "business_number_reservation", "voucher",
                    "voucher_entry", "voucher_entry_auxiliary", "voucher_entry_combination",
                    "voucher_entry_combination_value", "accounting_event_generation", "accounting_generation_item").contains(table);
            }
            if (this == CLOSING_VOUCHER_CHECK || this == CLOSING_VOUCHER_VERIFY) {
                return Set.of("accounting_subject", "auxiliary_rule", "auxiliary_type", "auxiliary_value",
                    "voucher_entry_auxiliary").contains(table);
            }
            if ("tenant_config".equals(table)) {
                return isInitialBalanceAction() || isLedgerQuery();
            }
            if ("migration_supplement".equals(table)) {
                return this == BALANCE_VIEW || this == BALANCE_MANAGE;
            }
            if ("business_number_reservation".equals(table)) {
                return isLedgerQuery() || this == LEDGER_EXPORT;
            }
            if ("auxiliary_group".equals(table) && switch (this) {
                case LEDGER_BALANCE_VIEW, LEDGER_GENERAL_VIEW, LEDGER_DETAIL_VIEW, LEDGER_JOURNAL_VIEW -> true;
                default -> false;
            }) return true;
            if (java.util.Set.of("voucher", "voucher_entry", "voucher_entry_auxiliary",
                "voucher_entry_combination", "voucher_entry_combination_value").contains(table)) {
                return switch (this) {
                    case LEDGER_BALANCE_VIEW, LEDGER_GENERAL_VIEW, LEDGER_DETAIL_VIEW,
                        LEDGER_JOURNAL_VIEW, LEDGER_EXPORT -> true;
                    default -> false;
                };
            }
            if ("auxiliary_rule".equals(table) && allowsAuxiliaryRuleCompatibilityRead()) return true;
            if (this == ENTRY_TEMPLATE_VALIDATE) {
                return java.util.Set.of("accounting_subject", "accounting_subject_version",
                    "accounting_subject_year_version", "auxiliary_rule", "auxiliary_type", "auxiliary_group",
                    "auxiliary_value").contains(table);
            }
            if (isVoucherEntryAction() || this == VOUCHER_SUBMIT || this == VOUCHER_REVIEW || this == VOUCHER_POST) {
                return java.util.Set.of("accounting_subject", "accounting_period", "accounting_period_enabled",
                    "accounting_subject_version", "accounting_subject_year_version", "auxiliary_rule",
                    "auxiliary_type", "auxiliary_group", "auxiliary_value").contains(table);
            }
            java.util.Set<String> balance = java.util.Set.of("accounting_subject", "accounting_period",
                "accounting_period_enabled", "accounting_subject_version", "accounting_subject_year_version",
                "initial_balance", "initial_balance_detail", "initial_balance_combo", "initial_balance_combo_value",
                "initial_balance_year_state");
            if (this == BALANCE_SEAL) return balance.contains(table);
            if (allowsBalanceReadSupport()) {
                return balance.contains(table) || java.util.Set.of("auxiliary_type", "auxiliary_value").contains(table);
            }
            return allowsBalanceWriteSupport()
                && (balance.contains(table) || java.util.Set.of("auxiliary_rule", "auxiliary_type",
                    "auxiliary_group", "auxiliary_value").contains(table));
        }
        private boolean allowsAuxiliaryRuleCompatibilityRead() {
            return switch (this) {
                case BALANCE_VIEW, BALANCE_EXPORT, BALANCE_SEAL, BALANCE_TRIAL,
                    LEDGER_BALANCE_VIEW, LEDGER_GENERAL_VIEW -> true;
                default -> false;
            };
        }
        private boolean isInitialBalanceAction() {
            return switch (this) {
                case BALANCE_VIEW, BALANCE_MANAGE, BALANCE_IMPORT, BALANCE_EXPORT, BALANCE_SEAL, BALANCE_TRIAL -> true;
                default -> false;
            };
        }
        private boolean isLedgerQuery() {
            return switch (this) {
                case LEDGER_BALANCE_VIEW, LEDGER_GENERAL_VIEW, LEDGER_DETAIL_VIEW, LEDGER_JOURNAL_VIEW -> true;
                default -> false;
            };
        }
        // 新增、编辑和导入可维护引用，提交和复核只读校验资料。
        private boolean isVoucherEntryAction() {
            return switch (this) {
                case VOUCHER_CREATE, VOUCHER_EDIT, VOUCHER_IMPORT -> true;
                default -> false;
            };
        }
        private boolean allowsWriteTable(String table) {
            if (isVoucherEntryAction()) {
                return java.util.Set.of("auxiliary_value", "accounting_subject").contains(table);
            }
            if (this == BALANCE_TRIAL) return "initial_balance_year_state".equals(table);
            if (this == BALANCE_SEAL) return "initial_balance_year_state".equals(table);
            if (this == BALANCE_MANAGE && java.util.Set.of("initial_balance_combo", "initial_balance_combo_value",
                "auxiliary_value", "migration_supplement").contains(table)) return true;
            if (allowsBalanceWriteSupport()) {
                return java.util.Set.of("initial_balance", "initial_balance_detail", "initial_balance_year_state").contains(table)
                    || ((this == BALANCE_MANAGE || this == BALANCE_IMPORT) && "accounting_subject".equals(table));
            }
            return false;
        }
        private boolean allowsBalanceReadSupport() {
            return switch (this) {
                case BALANCE_VIEW, BALANCE_EXPORT, BALANCE_TRIAL, LEDGER_BALANCE_VIEW, LEDGER_GENERAL_VIEW,
                    LEDGER_DETAIL_VIEW, LEDGER_JOURNAL_VIEW, LEDGER_EXPORT, LEDGER_PRINT,
                    REPORT_TRIAL_VIEW, REPORT_TRIAL_EXPORT, REPORT_CASHFLOW_MANUAL -> true;
                default -> false;
            };
        }
        private boolean allowsBalanceWriteSupport() {
            return switch (this) {
                case BALANCE_MANAGE, BALANCE_IMPORT, REPORT_FORMAL_GENERATE, REPORT_FORMAL_IMPORT -> true;
                default -> false;
            };
        }
    }

    /** 跨企业期间表只作为这些已获准操作的内部依赖，不形成独立期间查看权限。 */
    public enum CrossTenantPeriodPurpose {
        LEDGER_QUERY("ledger:view"), REPORT_QUERY("report:view"),
        VOUCHER_VIEW("voucher:view"), VOUCHER_REVIEW("voucher:review");
        private final String applicationPermission;
        CrossTenantPeriodPurpose(String applicationPermission) { this.applicationPermission = applicationPermission; }
    }

    /** 年度关系由受控Mapper验证；任何缺行、歧义或不活动状态均拒绝签发。 */
    public TrustedBusinessYearContext resolveAccountingBusinessYear(BusinessWriteRoute route,
        AccountingBusinessAction action, int requestedYear) {
        if (route == null || action == null || !action.write && action != AccountingBusinessAction.CARRY_FORWARD_FACTS
            || requestedYear < 1 || subjectVersions == null) {
            throw actionFailure();
        }
        var core = new AccountingActionCore(route, action, requestedYear, AccountingSql.YEAR_LOOKUP);
        var scope = new AccountingYearLookupScope(core);
        try {
            core.checkCurrentAction();
            AccountingSubjectYearVersionRow row = requireBusinessWriteYear(scope, requestedYear);
            core.requireBound();
            return new TrustedBusinessYearContext(route.route, route, action, row, SecurityContextHolder.getContext());
        } finally {
            scope.close();
        }
    }

    /** 定时制证复用同一年度版本查询和活动年度校验，只绑定真实任务阶段。 */
    public TrustedBusinessYearContext resolveAccountingBusinessYear(ScheduledTaskScope scope,
        AccountingBusinessAction action, int requestedYear) {
        if (scope == null || action != AccountingBusinessAction.VOUCHER_CREATE || !action.write
            || scope.getTaskKind() == ScheduledTaskKind.ACCOUNTING_PERIOD_BACKFILL
            || requestedYear < 1 || subjectVersions == null
            || requestedYear != scope.getPeriod().getYear()) throw actionFailure();
        var core = new AccountingActionCore(scope, action, requestedYear, AccountingSql.YEAR_LOOKUP);
        var lookupScope = new AccountingYearLookupScope(core);
        try {
            core.checkCurrentAction();
            AccountingSubjectYearVersionRow row = requireBusinessWriteYear(lookupScope, requestedYear);
            core.requireBound();
            return new TrustedBusinessYearContext(scope, action, row, SecurityContextHolder.getContext());
        } finally {
            lookupScope.close();
        }
    }

    private static final Set<AccountingBusinessAction> LEDGER_QUERY_ACTIONS = Set.of(
        AccountingBusinessAction.LEDGER_BALANCE_VIEW, AccountingBusinessAction.LEDGER_GENERAL_VIEW,
        AccountingBusinessAction.LEDGER_DETAIL_VIEW, AccountingBusinessAction.LEDGER_JOURNAL_VIEW);

    /** 09先按实际期间标识解析年度；只开放原本企账簿查看动作的一张期间表。 */
    public LedgerPeriodLookupScope currentLedgerPeriodLookup(Route route, AccountingBusinessAction action) {
        if (route == null || action == null || !LEDGER_QUERY_ACTIONS.contains(action)) throw actionFailure();
        var core = new AccountingActionCore(route, action, 0, AccountingSql.LEDGER_PERIOD_LOOKUP);
        try {
            core.checkCurrentAction();
            return new LedgerPeriodLookupScope(core);
        } catch (RuntimeException | Error failure) { core.close(); throw failure; }
    }

    /** 只读账簿与报表支持也使用同一年度目标关系。 */
    public TrustedBusinessYearContext resolveAccountingBusinessYear(Route route,
        AccountingBusinessAction action, int requestedYear) {
        if (route == null || action == null || action.write || requestedYear < 1 || subjectVersions == null) {
            throw actionFailure();
        }
        var core = new AccountingActionCore(route, action, requestedYear, AccountingSql.YEAR_LOOKUP);
        var scope = new AccountingYearLookupScope(core);
        try {
            core.checkCurrentAction();
            List<AccountingSubjectYearVersionRow> rows = subjectVersions.findBusinessYearTarget(scope, requestedYear);
            // 账簿可在确证没有启用关系时显示空态，损坏的年度关系及其他读用途仍按原路径拒绝。
            if (rows != null && rows.isEmpty() && LEDGER_QUERY_ACTIONS.contains(action)) {
                throw new SubjectYearVersionMissingException(requestedYear);
            }
            if (rows == null || rows.size() != 1) throw actionFailure();
            AccountingSubjectYearVersionRow row = rows.get(0);
            requireActiveBusinessYear(row, requestedYear);
            core.requireBound();
            return new TrustedBusinessYearContext(route, null, action, row, SecurityContextHolder.getContext());
        } finally {
            scope.close();
        }
    }

    /** 普通业务规则的内部读取能力；年度上下文必须来自本路由的受控解析器。 */
    public AccountingBusinessReadScope currentAccountingBusinessRead(BusinessWriteRoute route,
        AccountingBusinessAction action, TrustedBusinessYearContext year) {
        if (route == null || action == null || !action.write && action != AccountingBusinessAction.CARRY_FORWARD_FACTS
            || year == null || !year.isBoundTo(route, action)) {
            throw actionFailure();
        }
        var core = new AccountingActionCore(route, action, year.getYear(), AccountingSql.BUSINESS_READ);
        try {
            core.checkCurrentAction();
            return new AccountingBusinessReadScope(core, year);
        } catch (RuntimeException | Error failure) {
            core.close();
            throw failure;
        }
    }

    /** 外部凭证校验复用当前写目标，只取得同次请求年度的六张规则表。 */
    public AccountingBusinessReadScope currentVoucherValidationRead(ExternalVoucherWriteScope parent,
        int requestedYear) {
        if (parent == null || requestedYear < 1 || subjectVersions == null) throw actionFailure();
        parent.requireAuxiliaryValueReadParent();
        var lookup = new AccountingActionCore(parent, requestedYear, AccountingSql.YEAR_LOOKUP);
        try (var scope = new AccountingYearLookupScope(lookup)) {
            lookup.checkCurrentAction();
            AccountingSubjectYearVersionRow row = requireBusinessWriteYear(scope, requestedYear);
            lookup.requireBound();
            var year = new TrustedBusinessYearContext(parent, row, SecurityContextHolder.getContext());
            var core = new AccountingActionCore(parent, requestedYear, AccountingSql.VOUCHER_VALIDATION_READ);
            try {
                core.checkCurrentAction();
                return new AccountingBusinessReadScope(core, year);
            } catch (RuntimeException | Error failure) {
                core.close();
                throw failure;
            }
        }
    }

    /** 定时制证读取沿用同一固定业务读表集，并绑定本次任务签发的年度事实。 */
    public AccountingBusinessReadScope currentAccountingBusinessRead(ScheduledTaskScope scope,
        AccountingBusinessAction action, TrustedBusinessYearContext year) {
        if (scope == null || action != AccountingBusinessAction.VOUCHER_CREATE || year == null
            || scope.getTaskKind() == ScheduledTaskKind.ACCOUNTING_PERIOD_BACKFILL
            || !year.isBoundTo(scope, action) || year.getYear() != scope.getPeriod().getYear()) throw actionFailure();
        var core = new AccountingActionCore(scope, action, year.getYear(), AccountingSql.BUSINESS_READ);
        try {
            core.checkCurrentAction();
            return new AccountingBusinessReadScope(core, year);
        } catch (RuntimeException | Error failure) {
            core.close();
            throw failure;
        }
    }

    /** 普通企业读取入口只接受共享路由，不接收跨企业或平台业务路由。 */
    public AccountingBusinessReadScope currentAccountingBusinessRead(Route route,
        AccountingBusinessAction action, TrustedBusinessYearContext year) {
        if (route == null || action == null || year == null || action.write || action == AccountingBusinessAction.CARRY_FORWARD_FACTS
            || !year.isBoundTo(route, action)) throw actionFailure();
        var core = new AccountingActionCore(route, action, year.getYear(), AccountingSql.BUSINESS_READ);
        try {
            core.checkCurrentAction();
            return new AccountingBusinessReadScope(core, year);
        } catch (RuntimeException | Error failure) {
            core.close();
            throw failure;
        }
    }

    public AccountingBusinessReadScope currentPeriodClosingVoucherRead(PeriodBusinessScope period, int year) {
        if (period == null) throw actionFailure();
        period.checkCurrentAction();
        var core = period.core;
        if (period.action == PeriodBusinessAction.CLOSE && core.writeRoute != null) {
            var action = AccountingBusinessAction.CLOSING_VOUCHER_VERIFY;
            return currentAccountingBusinessRead(core.writeRoute, action,
                resolveAccountingBusinessYear(core.writeRoute, action, year));
        }
        if (period.action == PeriodBusinessAction.CLOSING_CHECK && core.writeRoute == null
            && core.binding.source == source) {
            var route = new Route(core.tenantCode, core.tenantId, core.binding, true);
            var action = AccountingBusinessAction.CLOSING_VOUCHER_CHECK;
            return currentAccountingBusinessRead(route, action, resolveAccountingBusinessYear(route, action, year));
        }
        throw actionFailure();
    }

    /** 08全企结转的事实读取使用独立授权，未向通用账簿动作授予额外表访问。 */
    public AccountingBusinessReadScope currentPeriodCarryForwardFactRead(PeriodBusinessScope period, int year) {
        if (period == null || period.action != PeriodBusinessAction.CARRY_FORWARD_INPUT
            || period.core.writeRoute == null || period.core.binding.source != source) throw actionFailure();
        period.checkCurrentAction();
        var route = period.core.writeRoute;
        var action = AccountingBusinessAction.CARRY_FORWARD_FACTS;
        return currentAccountingBusinessRead(route, action, resolveAccountingBusinessYear(route, action, year));
    }

    /** 外部报表只取得固定期初依赖；身份必须是签名过滤器绑定的当前凭证主体。 */
    public ExternalAccountingBusinessReadScope currentExternalAccountingBusinessRead(
        ExternalApiPrincipal principal, int requestedYear) {
        if (requestedYear < 1 || subjectVersions == null) throw actionFailure();
        ExternalAccountingBinding binding = openExternalAccountingBinding(principal);
        var lookupCore = new AccountingActionCore(binding, requestedYear, AccountingSql.YEAR_LOOKUP);
        var lookupScope = new AccountingYearLookupScope(lookupCore);
        try {
            lookupCore.checkCurrentAction();
            List<AccountingSubjectYearVersionRow> rows = subjectVersions.findBusinessYearTarget(lookupScope, requestedYear);
            if (rows == null || rows.size() != 1) throw actionFailure();
            AccountingSubjectYearVersionRow row = rows.get(0);
            requireActiveBusinessYear(row, requestedYear);
            lookupCore.requireBound();
            var core = new AccountingActionCore(binding, requestedYear, AccountingSql.BUSINESS_READ);
            try {
                core.checkCurrentAction();
                return new ExternalAccountingBusinessReadScope(core, binding, row);
            } catch (RuntimeException | Error failure) {
                core.close();
                throw failure;
            }
        } catch (RuntimeException | Error failure) {
            binding.close();
            throw failure;
        } finally {
            lookupScope.close();
        }
    }

    private AccountingSubjectYearVersionRow requireBusinessWriteYear(AccountingYearLookupScope scope, int year) {
        List<AccountingSubjectYearVersionRow> rows = subjectVersions.findBusinessYearTarget(scope, year);
        if (rows != null && rows.isEmpty()) throw new SubjectYearVersionMissingException(year);
        if (rows == null || rows.size() != 1) throw actionFailure();
        AccountingSubjectYearVersionRow row = rows.getFirst();
        requireActiveBusinessYear(row, year);
        return row;
    }

    private static void requireActiveBusinessYear(AccountingSubjectYearVersionRow row, int requestedYear) {
        if (row == null || row.year() != requestedYear || row.activeYear() == null
            || row.activeYear() != requestedYear || !"启用".equals(row.status())
            || row.versionCode() == null || row.versionCode().isBlank()
            || row.effectiveYears() == null || row.originalYearCreatedAtIso() == null
            || row.createTime() == null || row.updateTime() == null) throw actionFailure();
    }

    /** 只由路由服务依据已核实的年度关系签发；调用方不能自行构造。 */
    public static final class TrustedBusinessYearContext {
        private final BusinessWriteRoute route;
        private final Route readRoute;
        private final ScheduledTaskScope scheduledScope;
        private final ExternalVoucherWriteScope voucherParent;
        private final AccountingBusinessAction action;
        private final AccountingSubjectYearVersionRow evidence;
        private final org.springframework.security.core.context.SecurityContext securityContext;
        private TrustedBusinessYearContext(Route readRoute, BusinessWriteRoute route, AccountingBusinessAction action,
            AccountingSubjectYearVersionRow evidence,
            org.springframework.security.core.context.SecurityContext securityContext) {
            this.route = route;
            this.readRoute = readRoute;
            this.scheduledScope = null;
            this.voucherParent = null;
            this.action = action;
            this.evidence = evidence;
            this.securityContext = securityContext;
        }
        private TrustedBusinessYearContext(ScheduledTaskScope scheduledScope, AccountingBusinessAction action,
            AccountingSubjectYearVersionRow evidence,
            org.springframework.security.core.context.SecurityContext securityContext) {
            this.route = null;
            this.readRoute = null;
            this.scheduledScope = java.util.Objects.requireNonNull(scheduledScope);
            this.voucherParent = null;
            this.action = java.util.Objects.requireNonNull(action);
            this.evidence = java.util.Objects.requireNonNull(evidence);
            this.securityContext = java.util.Objects.requireNonNull(securityContext);
        }
        private TrustedBusinessYearContext(ExternalVoucherWriteScope parent,
            AccountingSubjectYearVersionRow evidence,
            org.springframework.security.core.context.SecurityContext securityContext) {
            this.route = null;
            this.readRoute = null;
            this.scheduledScope = null;
            this.voucherParent = java.util.Objects.requireNonNull(parent);
            this.action = null;
            this.evidence = java.util.Objects.requireNonNull(evidence);
            this.securityContext = java.util.Objects.requireNonNull(securityContext);
        }
        public int getYear() { requireBound(); return evidence.year(); }
        public String getVersionCode() { requireBound(); return evidence.versionCode(); }
        private void requireBound() {
            if (voucherParent != null) voucherParent.requireAuxiliaryValueReadParent();
            else if (scheduledScope != null) scheduledScope.checkCurrentAction();
            else if (route != null) route.requireAccountingHomeWrite();
            else readRoute.requireAccountingHomeRead();
            if (SecurityContextHolder.getContext() != securityContext) throw actionFailure();
        }
        private boolean isBoundTo(BusinessWriteRoute route, AccountingBusinessAction action) {
            if (this.scheduledScope != null || this.route != route || this.readRoute != route.route || this.action != action
                || securityContext != SecurityContextHolder.getContext()) {
                return false;
            }
            requireBound();
            return true;
        }
        private boolean isBoundTo(Route route, AccountingBusinessAction action) {
            if (this.scheduledScope != null || this.readRoute != route || this.route != null || this.action != action
                || securityContext != SecurityContextHolder.getContext()) return false;
            requireBound();
            return true;
        }
        private boolean isBoundTo(ScheduledTaskScope scope, AccountingBusinessAction action) {
            if (this.scheduledScope != scope || this.route != null || this.readRoute != null || this.action != action
                || action != AccountingBusinessAction.VOUCHER_CREATE
                || securityContext != SecurityContextHolder.getContext()) return false;
            requireBound();
            return true;
        }
    }

    public static final class LedgerPeriodLookupScope implements AutoCloseable {
        private final AccountingActionCore core;
        private LedgerPeriodLookupScope(AccountingActionCore core) { this.core = core; }
        public long getTenantId() { core.requireBound(); return core.route.tenantId; }
        public void checkCurrentAction() { core.checkCurrentAction(); }
        public void beforeSql() { core.beforeSql(); }
        public void afterSql() { core.afterSql(); }
        public String getAccountingPeriodTable() { return core.table(AccountingSql.LEDGER_PERIOD_LOOKUP, "accounting_period"); }
        public static LedgerPeriodLookupScope requireForSql(LedgerPeriodLookupScope scope) {
            if (scope == null) throw actionFailure();
            scope.core.claim(AccountingSql.LEDGER_PERIOD_LOOKUP);
            return scope;
        }
        @Override public void close() { core.close(); }
    }

    /** 仅供年度版本Mapper读取两张固定表。 */
    public static final class AccountingYearLookupScope implements AutoCloseable {
        private final AccountingActionCore core;
        private AccountingYearLookupScope(AccountingActionCore core) { this.core = core; }
        public void checkCurrentAction() { core.checkCurrentAction(); }
        public void beforeSql() { core.beforeSql(); }
        public void afterSql() { core.afterSql(); }
        public String getAccountingSubjectYearVersionTable() {
            return core.table(AccountingSql.YEAR_LOOKUP, "accounting_subject_year_version");
        }
        public String getAccountingSubjectVersionTable() {
            return core.table(AccountingSql.YEAR_LOOKUP, "accounting_subject_version");
        }
        @Override public void close() { core.close(); }
        public static AccountingYearLookupScope requireForSql(AccountingYearLookupScope scope) {
            if (scope == null) throw actionFailure();
            scope.core.claim(AccountingSql.YEAR_LOOKUP);
            return scope;
        }
    }

    /** 只开放当前业务动作所需的固定内部规则表。 */
    public static final class AccountingBusinessReadScope implements AutoCloseable {
        private final AccountingActionCore core;
        private final TrustedBusinessYearContext year;
        private AccountingBusinessReadScope(AccountingActionCore core, TrustedBusinessYearContext year) {
            this.core = core;
            this.year = year;
        }
        public void checkCurrentAction() { core.checkCurrentAction(); }
        public void beforeSql() { core.beforeSql(); }
        public void afterSql() { core.afterSql(); }
        public String getTenantCode() { return core.tenant(); }
        public long getTenantId() { core.requireBound(); return core.route.tenantId; }
        public int getYear() { core.requireBound(); return year.getYear(); }
        public String getVersionCode() { core.requireBound(); return year.getVersionCode(); }
        public String getAccountingSubjectTable() { return core.table(core.purpose, "accounting_subject"); }
        public String getAccountingPeriodTable() { return core.table(core.purpose, "accounting_period"); }
        public String getAccountingPeriodEnabledTable() { return core.table(core.purpose, "accounting_period_enabled"); }
        public String getInitialBalanceConfigurationTable() { return core.table(core.purpose, "tenant_config"); }
        public boolean usesInitialBalanceAnchor() {
            core.requireBound();
            return core.purpose == AccountingSql.BUSINESS_READ && core.action != null && core.action.isInitialBalanceAction();
        }
        public boolean readsLedgerBookkeeping() {
            core.requireBound();
            return core.purpose == AccountingSql.BUSINESS_READ && core.action != null
                && (core.action.isLedgerQuery() || core.action == AccountingBusinessAction.CARRY_FORWARD_FACTS);
        }
        public void requireCarryForwardFacts() {
            if (core.purpose != AccountingSql.BUSINESS_READ || core.action != AccountingBusinessAction.CARRY_FORWARD_FACTS) {
                throw actionFailure();
            }
            core.checkCurrentAction();
        }
        public void requireLedgerVoucherSelection(boolean includeUnposted, Long creatorUserId) {
            if (core.action == AccountingBusinessAction.CARRY_FORWARD_FACTS && (includeUnposted || creatorUserId != null)) {
                throw actionFailure();
            }
        }
        public String getLedgerBusinessNumberTable() {
            return core.table(core.purpose, "business_number_reservation");
        }
        public String getAccountingSubjectVersionTable() { return core.table(core.purpose, "accounting_subject_version"); }
        public String getAccountingSubjectYearVersionTable() { return core.table(core.purpose, "accounting_subject_year_version"); }
        public String getInitialBalanceTable() { return core.table(core.purpose, "initial_balance"); }
        public String getInitialBalanceDetailTable() { return core.table(core.purpose, "initial_balance_detail"); }
        public String getInitialBalanceComboTable() { return core.table(core.purpose, "initial_balance_combo"); }
        public String getInitialBalanceComboValueTable() { return core.table(core.purpose, "initial_balance_combo_value"); }
        public String getInitialBalanceYearStateTable() { return core.table(core.purpose, "initial_balance_year_state"); }
        public String getMigrationSupplementTable() { return core.table(core.purpose, "migration_supplement"); }
        public String getAuxiliaryRuleTable() { return core.table(core.purpose, "auxiliary_rule"); }
        public String getAuxiliaryTypeTable() { return core.table(core.purpose, "auxiliary_type"); }
        public String getAuxiliaryGroupTable() { return core.table(core.purpose, "auxiliary_group"); }
        public String getAuxiliaryValueTable() { return core.table(core.purpose, "auxiliary_value"); }
        public String getAuxiliaryNameSchemaVersionTable() {
            core.requireClaim(AccountingSql.BUSINESS_READ);
            if (core.writeRoute == null || (core.action != AccountingBusinessAction.BALANCE_MANAGE
                && core.action != AccountingBusinessAction.BALANCE_IMPORT)) throw actionFailure();
            return core.tenant().toLowerCase(Locale.ROOT) + "_schema_version";
        }
        public String getInitialBalanceSupplementVoucherTable() {
            core.requireClaim(AccountingSql.BUSINESS_READ);
            if (core.writeRoute == null || core.action != AccountingBusinessAction.BALANCE_MANAGE) throw actionFailure();
            return core.tenant().toLowerCase(Locale.ROOT) + "_voucher";
        }
        public String getVoucherTable() { return core.table(core.purpose, "voucher"); }
        public String getVoucherEntryTable() { return core.table(core.purpose, "voucher_entry"); }
        public String getVoucherEntryAuxiliaryTable() { return core.table(core.purpose, "voucher_entry_auxiliary"); }
        public String getVoucherEntryCombinationTable() { return core.table(core.purpose, "voucher_entry_combination"); }
        public String getVoucherEntryCombinationValueTable() { return core.table(core.purpose, "voucher_entry_combination_value"); }
        public String getAccountingEventGenerationTable() { return core.table(core.purpose, "accounting_event_generation"); }
        public String getAccountingGenerationItemTable() { return core.table(core.purpose, "accounting_generation_item"); }
        public String cashFlowCatalogTable(String logicalTable) {
            core.requireCashFlowCatalog(logicalTable);
            core.requireClaim(core.purpose);
            return CASH_FLOW_PUBLIC_TABLES.contains(logicalTable)
                ? logicalTable : core.tenant().toLowerCase(Locale.ROOT) + "_" + logicalTable;
        }
        public static AccountingBusinessReadScope requireCashFlowCatalogForSql(
            AccountingBusinessReadScope scope, String logicalTable) {
            if (scope == null) throw actionFailure();
            scope.core.requireCashFlowCatalog(logicalTable);
            scope.core.claim(scope.core.purpose);
            return scope;
        }
        @Override public void close() { core.close(); }
        public static AccountingBusinessReadScope requireForSql(AccountingBusinessReadScope scope) {
            if (scope == null) throw actionFailure();
            if (scope.core.purpose != AccountingSql.BUSINESS_READ
                && scope.core.purpose != AccountingSql.VOUCHER_VALIDATION_READ) throw actionFailure();
            scope.core.claim(scope.core.purpose);
            return scope;
        }
    }

    /** 外部凭证报表使用独立身份域，只开放期初计算所需的固定只读表。 */
    public static final class ExternalAccountingBusinessReadScope implements AutoCloseable {
        private final AccountingActionCore core;
        private final ExternalAccountingBinding binding;
        private final AccountingSubjectYearVersionRow year;
        private ExternalAccountingBusinessReadScope(AccountingActionCore core, ExternalAccountingBinding binding,
            AccountingSubjectYearVersionRow year) {
            this.core = core;
            this.binding = binding;
            this.year = year;
        }
        public void checkCurrentAction() { core.checkCurrentAction(); }
        public void beforeSql() { core.beforeSql(); }
        public void afterSql() { core.afterSql(); }
        public String getTenantCode() { return core.tenant(); }
        public int getYear() { core.requireBound(); return year.year(); }
        public String getVersionCode() { core.requireBound(); return year.versionCode(); }
        public String getAccountingSubjectTable() { return core.table(AccountingSql.BUSINESS_READ, "accounting_subject"); }
        public String getAccountingPeriodTable() { return core.table(AccountingSql.BUSINESS_READ, "accounting_period"); }
        public String getAccountingPeriodEnabledTable() { return core.table(AccountingSql.BUSINESS_READ, "accounting_period_enabled"); }
        public String getAccountingSubjectVersionTable() { return core.table(AccountingSql.BUSINESS_READ, "accounting_subject_version"); }
        public String getAccountingSubjectYearVersionTable() { return core.table(AccountingSql.BUSINESS_READ, "accounting_subject_year_version"); }
        public String getInitialBalanceTable() { return core.table(AccountingSql.BUSINESS_READ, "initial_balance"); }
        public String getInitialBalanceDetailTable() { return core.table(AccountingSql.BUSINESS_READ, "initial_balance_detail"); }
        public String getInitialBalanceComboTable() { return core.table(AccountingSql.BUSINESS_READ, "initial_balance_combo"); }
        public String getInitialBalanceComboValueTable() { return core.table(AccountingSql.BUSINESS_READ, "initial_balance_combo_value"); }
        public String getInitialBalanceYearStateTable() { return core.table(AccountingSql.BUSINESS_READ, "initial_balance_year_state"); }
        public String getAuxiliaryTypeTable() { return core.table(AccountingSql.BUSINESS_READ, "auxiliary_type"); }
        public String getAuxiliaryValueTable() { return core.table(AccountingSql.BUSINESS_READ, "auxiliary_value"); }
        public String getVoucherTable() { return core.table(AccountingSql.BUSINESS_READ, "voucher"); }
        public String getVoucherEntryTable() { return core.table(AccountingSql.BUSINESS_READ, "voucher_entry"); }
        public String getVoucherEntryAuxiliaryTable() {
            return core.table(AccountingSql.BUSINESS_READ, "voucher_entry_auxiliary");
        }
        public String getVoucherEntrySourceLineTable() {
            return core.table(AccountingSql.BUSINESS_READ, "voucher_entry_source_line");
        }
        @Override public void close() { core.close(); binding.close(); }
        public static ExternalAccountingBusinessReadScope requireForSql(ExternalAccountingBusinessReadScope scope) {
            if (scope == null) throw actionFailure();
            scope.core.claim(AccountingSql.BUSINESS_READ);
            return scope;
        }
    }

    /** 外部单据凭证只读能力仅面向一张服务端确认关联的凭证及四张事实表。 */
    public ExternalDocumentVoucherReadScope currentExternalDocumentVoucherRead(VoucherReadTarget target) {
        if (target == null || target.purpose() == null || target.tenantCode() == null
            || target.voucherId() <= 0) throw actionFailure();
        String purpose = target.purpose().name();
        if ("EXTERNAL_WRITE".equals(purpose) || "EXTERNAL_STATUS".equals(purpose)) {
            String requiredScope = "EXTERNAL_WRITE".equals(purpose) ? "DOCUMENT_WRITE" : "DOCUMENT_STATUS_READ";
            ExternalApiPrincipal principal = currentExternalDocumentPrincipal(target, requiredScope);
            ExternalAccountingBinding binding = openExternalDocumentVoucherReadBinding(principal, requiredScope);
            var core = new AccountingActionCore(binding, 0, AccountingSql.BUSINESS_READ, requiredScope);
            var scope = new ExternalDocumentVoucherReadScope(target, core, null, binding, null);
            try {
                core.checkCurrentAction();
                target.requireCurrent();
                return scope;
            } catch (RuntimeException | Error failure) {
                scope.close();
                throw failure;
            }
        }
        if ("INTERNAL_VIEW".equals(purpose) || "INTERNAL_RESTORE".equals(purpose)) {
            Route route = currentBusinessView(false);
            if (!route.tenantCode.equalsIgnoreCase(target.tenantCode())) {
                route.binding.close();
                throw actionFailure();
            }
            ActionPurpose action = "INTERNAL_VIEW".equals(purpose)
                ? ActionPurpose.EXTERNAL_DOCUMENT_VIEW : ActionPurpose.EXTERNAL_EXCEPTION_HANDLE;
            var core = new ActionCore(route.binding, action, route.tenantCode, 0, false, null);
            core.tablePrefix = route.tenantCode.toLowerCase(Locale.ROOT);
            var scope = new ExternalDocumentVoucherReadScope(target, null, core, null, route);
            try {
                core.checkCurrentAction();
                target.requireCurrent();
                return scope;
            } catch (RuntimeException | Error failure) {
                scope.close();
                throw failure;
            }
        }
        throw actionFailure();
    }

    /** 凭证写入使用独立目标和动作scope；不扩大凭证只读scope。 */
    public ExternalVoucherWriteScope currentExternalDocumentVoucherWrite(VoucherWriteTarget target) {
        if (target == null || target.tenantCode() == null || target.documentId() <= 0) throw actionFailure();
        if (target.purpose() == VoucherWritePurpose.EXTERNAL_WRITE) {
            var context = SecurityContextHolder.getContext();
            var authentication = context == null ? null : context.getAuthentication();
            if (authentication == null || !authentication.isAuthenticated()
                || !(authentication.getPrincipal() instanceof ExternalApiPrincipal principal)
                || principal.credentialId() <= 0 || principal.scopes() == null
                || !principal.tenantCode().equalsIgnoreCase(target.tenantCode())
                || !hasExternalCredentialScope(principal, "DOCUMENT_WRITE")) throw actionFailure();
            ExternalAccountingBinding binding = openExternalDocumentVoucherReadBinding(principal, "DOCUMENT_WRITE");
            var core = new AccountingActionCore(binding, 0, AccountingSql.BUSINESS_WRITE, "DOCUMENT_WRITE");
            var scope = new ExternalVoucherWriteScope(target, core, null, binding, null);
            try {
                scope.checkCurrentAction();
                return scope;
            } catch (RuntimeException | Error failure) {
                scope.close();
                throw failure;
            }
        }
        if (target.purpose() == VoucherWritePurpose.INTERNAL_RESTORE) {
            Route route = currentBusinessView(true);
            if (!route.tenantCode.equalsIgnoreCase(target.tenantCode())) {
                route.binding.close();
                throw actionFailure();
            }
            var core = new ActionCore(route.binding, ActionPurpose.EXTERNAL_EXCEPTION_HANDLE,
                route.tenantCode, 0, false, null);
            core.tablePrefix = route.tenantCode.toLowerCase(Locale.ROOT);
            var scope = new ExternalVoucherWriteScope(target, null, core, null, route);
            try {
                scope.checkCurrentAction();
                return scope;
            } catch (RuntimeException | Error failure) {
                scope.close();
                throw failure;
            }
        }
        throw actionFailure();
    }

    /** 期间状态只从同次外部凭证写目标派生两表SELECT子能力。 */
    public ExternalVoucherPeriodReadScope currentExternalVoucherPeriodRead(
        ExternalVoucherWriteScope parent, int requestedYear) {
        if (parent == null || requestedYear < 1) throw actionFailure();
        parent.requireAuxiliaryValueReadParent();
        var core = new AccountingActionCore(parent, requestedYear, AccountingSql.EXTERNAL_PERIOD_READ);
        var scope = new ExternalVoucherPeriodReadScope(core);
        try {
            core.checkCurrentAction();
            return scope;
        } catch (RuntimeException | Error failure) {
            scope.close();
            throw failure;
        }
    }

    /** 外部凭证回调只能从已签发凭证目标派生辅助值只读子能力。 */
    public ExternalAuxiliaryValueReadScope currentExternalDocumentAuxiliaryValueRead(
        ExternalVoucherWriteScope parent) {
        if (parent == null) throw actionFailure();
        parent.requireAuxiliaryValueReadParent();
        return new ExternalAuxiliaryValueReadScope(parent, null, false);
    }

    /** 拒绝建议的独立事务只能从本次真实命令目标派生单辅助值锁定读取。 */
    public ExternalAuxiliaryValueReadScope currentExternalDocumentAuxiliaryValueRead(
        AuxiliaryLookupTarget target) {
        if (target == null) throw actionFailure();
        target.requireCurrent();
        ExternalVoucherWriteScope parent = currentExternalDocumentVoucherWrite(target.voucherWriteTarget());
        try {
            parent.requireAuxiliaryValueReadParent();
            return new ExternalAuxiliaryValueReadScope(parent, target, true);
        } catch (RuntimeException | Error failure) {
            parent.close();
            throw failure;
        }
    }

    /** 只开放外部凭证映射解析所需的辅助值SELECT，不扩大凭证写表矩阵。 */
    public final class ExternalAuxiliaryValueReadScope implements AutoCloseable {
        private final ExternalVoucherWriteScope parent;
        private final AuxiliaryLookupTarget target;
        private final boolean ownsParent;
        private boolean claimed;
        private boolean closed;

        private ExternalAuxiliaryValueReadScope(ExternalVoucherWriteScope parent,
            AuxiliaryLookupTarget target, boolean ownsParent) {
            this.parent = parent;
            this.target = target;
            this.ownsParent = ownsParent;
        }

        public String getTenantCode() {
            requireCurrent();
            return parent.getTenantCode();
        }

        public void beforeSql() { requireCurrent(); }

        public void claimSql(boolean targetOnlySql) {
            requireCurrent();
            if (claimed || targetOnlySql != (target != null)) throw actionFailure();
            claimed = true;
        }

        public String getAuxiliaryValueTable() {
            requireCurrent();
            if (!claimed) throw actionFailure();
            return parent.getTenantCode().toLowerCase(Locale.ROOT) + "_auxiliary_value";
        }

        public long getTargetValueId() {
            requireTargetOnly();
            return target.targetValueId();
        }

        public String getTargetDimensionType() {
            requireTargetOnly();
            return target.dimensionType();
        }

        public String getTargetValueCode() {
            requireTargetOnly();
            return target.targetValueCode();
        }

        public void afterSql() {
            try {
                requireCurrent();
                if (!claimed) throw actionFailure();
            } finally {
                claimed = false;
            }
        }

        private void requireCurrent() {
            if (closed) throw actionFailure();
            parent.requireAuxiliaryValueReadParent();
            if (target != null) target.requireCurrent();
        }

        private void requireTargetOnly() {
            requireCurrent();
            if (!claimed || target == null) throw actionFailure();
        }

        @Override public void close() {
            closed = true;
            claimed = false;
            if (ownsParent) parent.close();
        }
    }

    /** 仅开放同次外部凭证写能力所需的会计期间与启用期间SELECT。 */
    public final class ExternalVoucherPeriodReadScope implements AutoCloseable {
        private static final Set<String> TABLES = Set.of("accounting_period", "accounting_period_enabled");
        private final AccountingActionCore core;
        private Set<BusinessTableAccess> claimedAccess;
        private boolean closed;

        private ExternalVoucherPeriodReadScope(AccountingActionCore core) {
            this.core = core;
        }

        public String getTenantCode() { requireOpen(); return core.tenant(); }
        public int getYear() { requireOpen(); return core.year(); }
        public void checkCurrentAction() { requireOpen(); core.checkCurrentAction(); }
        public void beforeSql() { requireOpen(); core.beforeSql(); }

        public String getTable(BusinessTableAccess access) {
            requireClaimed();
            if (access == null || access.operation() != BusinessSqlOperation.SELECT
                || !claimedAccess.contains(access) || !TABLES.contains(access.logicalTable())) throw fail();
            return core.table(AccountingSql.EXTERNAL_PERIOD_READ, access.logicalTable());
        }

        public String getAccountingPeriodTable() {
            return getTable(BusinessTableAccess.select("accounting_period"));
        }

        public String getAccountingPeriodEnabledTable() {
            return getTable(BusinessTableAccess.select("accounting_period_enabled"));
        }

        private void claim(BusinessTableAccess... access) {
            requireOpen();
            if (claimedAccess != null || access == null || access.length == 0) throw fail();
            var exact = new java.util.HashSet<BusinessTableAccess>();
            for (BusinessTableAccess item : access) {
                if (item == null || item.operation() != BusinessSqlOperation.SELECT
                    || !TABLES.contains(item.logicalTable()) || !exact.add(item)) throw fail();
            }
            if (!exact.equals(Set.of(BusinessTableAccess.select("accounting_period"),
                BusinessTableAccess.select("accounting_period_enabled")))) throw fail();
            core.claim(AccountingSql.EXTERNAL_PERIOD_READ);
            claimedAccess = Set.copyOf(exact);
        }

        public void afterSql() {
            requireClaimed();
            core.afterSql();
            claimedAccess = null;
        }

        private void requireClaimed() {
            requireOpen();
            if (claimedAccess == null) throw fail();
        }

        private void requireOpen() {
            if (closed) throw actionFailure();
        }

        private TenantLifecycleFenceException fail() {
            close();
            return actionFailure();
        }

        @Override public void close() {
            if (closed) return;
            closed = true;
            claimedAccess = null;
            core.close();
        }

        public static ExternalVoucherPeriodReadScope requireForSql(
            ExternalVoucherPeriodReadScope scope, BusinessTableAccess... access) {
            if (scope == null) throw actionFailure();
            scope.claim(access);
            return scope;
        }
    }

    /** 只开放目标凭证主档、分录、辅助维度和来源行的固定SELECT声明。 */
    public static final class ExternalDocumentVoucherReadScope implements AutoCloseable {
        private final VoucherReadTarget target;
        private final AccountingActionCore externalCore;
        private final ActionCore internalCore;
        private final ExternalAccountingBinding externalBinding;
        private final Route internalRoute;
        private Set<BusinessTableAccess> claimedAccess;
        private boolean closed;

        private ExternalDocumentVoucherReadScope(VoucherReadTarget target, AccountingActionCore externalCore,
            ActionCore internalCore, ExternalAccountingBinding externalBinding, Route internalRoute) {
            this.target = target;
            this.externalCore = externalCore;
            this.internalCore = internalCore;
            this.externalBinding = externalBinding;
            this.internalRoute = internalRoute;
        }

        public void checkCurrentAction() {
            requireOpen();
            try {
                checkCoreCurrentAction();
                target.requireCurrent();
            } catch (RuntimeException | Error failure) {
                close();
                throw failure;
            }
        }

        public void beforeSql() {
            requireOpen();
            try {
                if (externalCore != null) externalCore.beforeSql();
                else internalCore.beforeSql();
                target.requireCurrent();
            } catch (RuntimeException | Error failure) {
                close();
                throw failure;
            }
        }

        public void afterSql() {
            requireOpen();
            if (claimedAccess == null) throw fail();
            try {
                if (externalCore != null) externalCore.afterSql();
                else internalCore.afterSql();
                target.requireCurrent();
                claimedAccess = null;
            } catch (RuntimeException | Error failure) {
                close();
                throw failure;
            }
        }

        public String getTenantCode() {
            requireOpen();
            return externalCore != null ? externalCore.tenant() : internalCore.tenant();
        }

        public long getVoucherId() {
            requireClaimed();
            target.requireCurrent();
            return target.voucherId();
        }

        public String getTable(BusinessTableAccess access) {
            requireClaimed();
            if (access == null || !claimedAccess.contains(access)
                || access.operation() != BusinessSqlOperation.SELECT
                || !EXTERNAL_DOCUMENT_VOUCHER_READ_TABLES.contains(access.logicalTable())) throw fail();
            return externalCore != null
                ? externalCore.table(AccountingSql.BUSINESS_READ, access.logicalTable())
                : internalCore.table(ActionSql.ENTERPRISE, access.logicalTable());
        }

        private void claim(BusinessTableAccess... access) {
            requireOpen();
            if (claimedAccess != null || access == null || access.length == 0) throw fail();
            var exact = new java.util.HashSet<BusinessTableAccess>();
            for (BusinessTableAccess item : access) {
                if (item == null || item.operation() != BusinessSqlOperation.SELECT
                    || !EXTERNAL_DOCUMENT_VOUCHER_READ_TABLES.contains(item.logicalTable()) || !exact.add(item)) {
                    throw fail();
                }
            }
            if (externalCore != null) externalCore.claim(AccountingSql.BUSINESS_READ);
            else internalCore.claim(ActionSql.ENTERPRISE, access);
            claimedAccess = Set.copyOf(exact);
        }

        private void requireClaimed() {
            requireOpen();
            if (claimedAccess == null) throw fail();
        }

        private void requireOpen() {
            if (closed) throw actionFailure();
        }

        private TenantLifecycleFenceException fail() {
            close();
            return actionFailure();
        }

        private void checkCoreCurrentAction() {
            if (externalCore != null) externalCore.checkCurrentAction();
            else internalCore.checkCurrentAction();
        }

        @Override public void close() {
            if (closed) return;
            closed = true;
            claimedAccess = null;
            if (externalCore != null) externalCore.close();
            if (internalCore != null) internalCore.close();
            if (externalBinding != null) externalBinding.close();
            if (internalRoute != null) internalRoute.binding.close();
        }

        public static ExternalDocumentVoucherReadScope requireForSql(
            ExternalDocumentVoucherReadScope scope, BusinessTableAccess... access) {
            if (scope == null) throw actionFailure();
            scope.claim(access);
            return scope;
        }
    }

    /** 仅开放当前外部单据恢复或DOCUMENT_WRITE调用所需的凭证与审计表动词。 */
    public final class ExternalVoucherWriteScope implements AutoCloseable {
        private final VoucherWriteTarget target;
        private final AccountingActionCore externalCore;
        private final ActionCore internalCore;
        private final ExternalAccountingBinding externalBinding;
        private final Route internalRoute;
        private Set<BusinessTableAccess> claimedAccess;
        private AuditIdentity auditIdentity;
        private Long auditTenantId;
        private Long insertedVoucherId;
        private IssuedVoucherBusinessNumber issuedVoucherNumber;
        private AuditSourceColumns auditSourceColumns;
        private Connection auditPhysicalConnection;
        private org.springframework.web.context.request.RequestAttributes auditRequest;
        private boolean auditFrozen, auditLockClaimed, auditLocked, auditInsertClaimed;
        private int auditPhase;
        private boolean closed;

        private ExternalVoucherWriteScope(VoucherWriteTarget target, AccountingActionCore externalCore,
            ActionCore internalCore, ExternalAccountingBinding externalBinding, Route internalRoute) {
            this.target = target;
            this.externalCore = externalCore;
            this.internalCore = internalCore;
            this.externalBinding = externalBinding;
            this.internalRoute = internalRoute;
        }

        public void checkCurrentAction() {
            requireOpen();
            if (auditFrozen) { requireFrozenAuditBinding(); return; }
            try {
                if (externalCore != null) externalCore.checkCurrentAction();
                else internalCore.checkCurrentAction();
                target.requireCurrent();
                requireWritableConnection();
                auditIdentity = captureAuditIdentity();
            } catch (RuntimeException | Error failure) {
                close();
                throw failure;
            }
        }

        public void beforeSql() {
            requireOpen();
            if (auditFrozen) {
                requireFrozenAuditBinding();
                if (auditPhase != 0) throw fail();
                auditPhase = 1;
                return;
            }
            try {
                if (externalCore != null) externalCore.beforeSql();
                else internalCore.beforeSql();
                target.requireCurrent();
                requireWritableConnection();
            } catch (RuntimeException | Error failure) {
                close();
                throw failure;
            }
        }

        public void afterSql() {
            requireClaimed();
            if (auditFrozen) {
                requireFrozenAuditBinding();
                if (auditPhase != 2) throw fail();
                claimedAccess = null;
                auditPhase = 0;
                return;
            }
            try {
                if (externalCore != null) externalCore.afterSql();
                else internalCore.afterSql();
                target.requireCurrent();
                requireWritableConnection();
                claimedAccess = null;
            } catch (RuntimeException | Error failure) {
                close();
                throw failure;
            }
        }

        public String getTenantCode() {
            requireOpen();
            return externalCore != null ? externalCore.tenant() : internalCore.tenant();
        }

        public String getTable(BusinessTableAccess access) {
            requireClaimed();
            if (access == null || !claimedAccess.contains(access)) throw fail();
            if (auditFrozen) {
                requireFrozenAuditBinding();
                return auditIdentity.tenantCode().toLowerCase(Locale.ROOT) + "_" + access.logicalTable();
            }
            if (!EXTERNAL_VOUCHER_WRITE_SQL_ACCESS.getOrDefault(access.logicalTable(), Set.of())
                .contains(access.operation())) throw fail();
            return externalCore != null
                ? externalCore.table(AccountingSql.BUSINESS_WRITE, access.logicalTable())
                : internalCore.table(ActionSql.ENTERPRISE, access.logicalTable(), access.operation());
        }

        public String getAuditEventTable() { return getTable(BusinessTableAccess.insert("audit_event")); }
        public String getComparisonEventTable() { return getTable(BusinessTableAccess.select("audit_event")); }
        public String getAuditArchiveIndexTable() { return getTable(BusinessTableAccess.select("audit_archive_index")); }

        public AuditIdentity auditIdentity() {
            requireOpen();
            if (auditIdentity == null) throw actionFailure();
            return auditIdentity;
        }

        public void recordVoucherInsert(int affected, Long voucherId) {
            requireOpen();
            requireWritableConnection();
            if (auditFrozen || insertedVoucherId != null || affected != 1 || voucherId == null || voucherId <= 0) {
                throw fail();
            }
            insertedVoucherId = voucherId;
        }

        public void confirmIssuedVoucherNumber(IssuedVoucherBusinessNumber issued) {
            requireOpen();
            requireWritableConnection();
            if (auditFrozen || issuedVoucherNumber != null || insertedVoucherId == null
                || issued == null || !issued.isFor(this, insertedVoucherId)) throw fail();
            issuedVoucherNumber = issued;
        }

        public void freezeForAudit(VoucherWriteTarget supplied, AuditIdentity expected,
            com.fms.voucher.VoucherService.ExternalVoucherAuditIntent intent) {
            requireOpen();
            if (auditFrozen || supplied != target || expected == null || intent == null
                || !intent.isFor(this, supplied)) throw fail();
            checkCurrentAction();
            if (!expected.equals(auditIdentity)) throw fail();
            target.requireCurrent();
            auditRequest = RequestContextHolder.getRequestAttributes();
            if (!(auditRequest instanceof ServletRequestAttributes servlet) || servlet.getRequest() == null
                || !auditIdentity.clientIp().equals(servlet.getRequest().getRemoteAddr())) throw fail();
            var identity = intent.sourceIdentity();
            if ((identity == null) != (insertedVoucherId == null)) throw fail();
            if (identity != null && (issuedVoucherNumber == null
                || !issuedVoucherNumber.isFor(this, intent.after().voucherId()) || identity.subEventKey() != null
                || !issuedVoucherNumber.matches(identity.eventKey()))) throw fail();
            auditSourceColumns = AuditSourceColumns.forTenant(identity, auditTenantId);
            auditFrozen = true;
            requireFrozenAuditBinding();
        }

        public AuditSourceColumns getSourceColumns() {
            requireClaimed();
            requireFrozenAuditBinding();
            if (!auditFrozen || auditPhase != 2 || !auditLocked
                || !(claimedAccess.contains(BusinessTableAccess.insert("audit_event"))
                    || claimedAccess.contains(BusinessTableAccess.select("audit_event"))
                    || claimedAccess.contains(BusinessTableAccess.select("audit_archive_index")))) {
                throw fail();
            }
            return auditSourceColumns;
        }

        public AuditSourceColumns sourceForAuditComparison() {
            requireFrozenAuditBinding();
            if (!auditFrozen || !auditLocked || auditPhase != 0 || auditInsertClaimed) throw fail();
            return auditSourceColumns.eventKey == null ? null : auditSourceColumns;
        }

        public void requireFrozenAudit(VoucherWriteTarget supplied) {
            if (!auditFrozen || supplied != target) throw fail();
            requireFrozenAuditBinding();
        }

        public void requireAuditSession(org.mybatis.spring.SqlSessionTemplate sessions) {
            requireOpen();
            if (auditFrozen) requireFrozenAuditBinding();
            else requireWritableConnection();
            if (sessions == null || sessions.getExecutorType() != org.apache.ibatis.session.ExecutorType.SIMPLE) throw fail();
            var environment = sessions.getSqlSessionFactory().getConfiguration().getEnvironment();
            if (environment == null || environment.getDataSource() != source
                || !(environment.getTransactionFactory() instanceof org.mybatis.spring.transaction.SpringManagedTransactionFactory)) throw fail();
            Connection expected = externalBinding != null ? externalBinding.connection : internalRoute.binding.connection;
            if (sessions.getConnection() != expected) throw fail();
            Connection physical = auditTargetConnection(expected);
            if (auditPhysicalConnection == null) auditPhysicalConnection = physical;
            else if (auditPhysicalConnection != physical) throw fail();
        }

        public void confirmAuditIdentityLock() {
            requireFrozenAuditBinding();
            if (!auditFrozen || !auditLockClaimed || auditLocked || auditPhase != 0) throw fail();
            auditLocked = true;
        }

        private void requireFrozenAuditBinding() {
            requireOpen();
            if (auditPhysicalConnection == null) throw fail();
            target.requireBinding();
            if (externalBinding != null) externalBinding.requireBinding();
            else if (internalRoute != null) internalRoute.binding.requireBinding();
            else throw fail();
            requireWritableConnection();
            if (RequestContextHolder.getRequestAttributes() != auditRequest
                || !(auditRequest instanceof ServletRequestAttributes servlet) || servlet.getRequest() == null
                || !auditIdentity.clientIp().equals(servlet.getRequest().getRemoteAddr())) throw fail();
        }

        private AuditIdentity captureAuditIdentity() {
            try {
                target.requireCurrent();
                TenantDirectoryRow tenant = auditTenant(getTenantCode(),
                    internalRoute == null ? null : internalRoute.tenantId);
                if (auditTenantId != null && !auditTenantId.equals(tenant.getId())) throw fail();
                auditTenantId = tenant.getId();
                String ip = currentRemoteAddress();
                AuditIdentity result;
                if (externalBinding != null) {
                    ExternalApiPrincipal principal = externalBinding.principal;
                    if (principal.credentialId() <= 0 || principal.source() == null || principal.source().isBlank()
                        || principal.clientId() == null || principal.clientId().isBlank()) throw actionFailure();
                    result = new AuditIdentity(tenant.getTenantCode(), tenant.getTenantName(), "EXTERNAL_API",
                        null, "external:" + principal.credentialId(), null, ip, 0, null,
                        principal.source(), principal.clientId(), principal.credentialId(), target.documentId(),
                        target.sourceNo(), target.requestId(), target.documentType());
                } else {
                    JwtUserPrincipal principal = internalRoute.principal;
                    boolean crossTenant = principal.isCrossTenant();
                    if (!crossTenant && "system".equalsIgnoreCase(principal.tenantCode())
                        && "system".equalsIgnoreCase(principal.homeTenantCode())) {
                        if (platformIdentities == null) throw actionFailure();
                        var actor = platformIdentities.requireCurrentVoucherAuditActor();
                        result = new AuditIdentity(tenant.getTenantCode(), tenant.getTenantName(), "PLATFORM_USER",
                            actor.userId(), actor.username(), actor.realName(), actor.clientIp(), 0, null,
                            target.sourceCode(), null, null, target.documentId(), target.sourceNo(),
                            target.requestId(), target.documentType());
                    } else {
                        if (currentTenantUsers == null) throw actionFailure();
                        var user = currentTenantUsers.requireCurrentHomeUserFacts();
                        result = new AuditIdentity(tenant.getTenantCode(), tenant.getTenantName(), "USER",
                            principal.userId(), user.getUsername(), user.getRealName(), ip, crossTenant ? 1 : 0,
                            crossTenant ? principal.homeTenantCode() : null,
                            target.sourceCode(), null, null, target.documentId(), target.sourceNo(),
                            target.requestId(), target.documentType());
                    }
                }
                target.requireCurrent();
                requireWritableConnection();
                return result;
            } catch (RuntimeException | Error failure) {
                close();
                throw failure;
            }
        }

        private void claim(BusinessTableAccess... access) {
            requireOpen();
            if (auditFrozen) {
                requireFrozenAuditBinding();
                if (claimedAccess != null || auditPhase != 1 || access == null || access.length != 1) throw fail();
                BusinessTableAccess item = access[0];
                if (BusinessTableAccess.select("audit_identity_guard").equals(item)) {
                    if (auditLockClaimed) throw fail();
                    auditLockClaimed = true;
                } else if (BusinessTableAccess.insert("audit_event").equals(item)) {
                    if (!auditLocked || auditInsertClaimed) throw fail();
                    auditInsertClaimed = true;
                } else if (BusinessTableAccess.select("audit_event").equals(item)
                    || BusinessTableAccess.select("audit_archive_index").equals(item)) {
                    if (!auditLocked || auditInsertClaimed || auditSourceColumns.eventKey == null) throw fail();
                } else throw fail();
                claimedAccess = Set.of(item);
                auditPhase = 2;
                return;
            }
            if (claimedAccess != null || access == null || access.length == 0) throw fail();
            var exact = new java.util.HashSet<BusinessTableAccess>();
            for (BusinessTableAccess item : access) {
                if (item == null || !EXTERNAL_VOUCHER_WRITE_SQL_ACCESS
                    .getOrDefault(item.logicalTable(), Set.of()).contains(item.operation()) || !exact.add(item)) {
                    throw fail();
                }
            }
            if (externalCore != null) externalCore.claim(AccountingSql.BUSINESS_WRITE);
            else internalCore.claim(ActionSql.ENTERPRISE, access);
            claimedAccess = Set.copyOf(exact);
        }

        private void requireWritableConnection() {
            ConnectionHolder holder = requireWritableTransaction(source);
            Connection expected = externalBinding != null ? externalBinding.connection : internalRoute.binding.connection;
            ConnectionHolder expectedHolder = externalBinding != null ? externalBinding.holder : internalRoute.binding.holder;
            if (holder != expectedHolder || holder.getConnection() != expected
                || auditPhysicalConnection != null && auditPhysicalConnection != auditTargetConnection(expected)) throw fail();
        }

        private void requireClaimed() {
            requireOpen();
            if (claimedAccess == null) throw fail();
        }

        private void requireOpen() {
            if (closed) throw actionFailure();
        }

        private void requireAuxiliaryValueReadParent() {
            requireOpen();
            if (claimedAccess != null) throw fail();
            try {
                if (externalCore != null) externalCore.checkCurrentAction();
                else internalCore.checkCurrentAction();
                target.requireCurrent();
                requireWritableConnection();
            } catch (RuntimeException | Error failure) {
                close();
                throw failure;
            }
        }

        private TenantLifecycleFenceException fail() {
            close();
            return actionFailure();
        }

        @Override public void close() {
            if (closed) return;
            closed = true;
            claimedAccess = null;
            if (externalCore != null) externalCore.close();
            if (internalCore != null) internalCore.close();
            if (externalBinding != null) externalBinding.close();
            if (internalRoute != null) internalRoute.binding.close();
        }

        public static ExternalVoucherWriteScope requireForSql(
            ExternalVoucherWriteScope scope, BusinessTableAccess... access) {
            if (scope == null) throw actionFailure();
            if (scope.auditFrozen) throw scope.fail();
            scope.claim(access);
            return scope;
        }

        public static ExternalVoucherWriteScope requireForAuditIdentityLock(ExternalVoucherWriteScope scope) {
            if (scope == null || !scope.auditFrozen) throw actionFailure();
            scope.claim(BusinessTableAccess.select("audit_identity_guard"));
            return scope;
        }

        public static ExternalVoucherWriteScope requireForAuditInsert(ExternalVoucherWriteScope scope) {
            if (scope == null || !scope.auditFrozen) throw actionFailure();
            scope.claim(BusinessTableAccess.insert("audit_event"));
            return scope;
        }

        public static ExternalVoucherWriteScope requireForAuditEventComparison(ExternalVoucherWriteScope scope) {
            if (scope == null || !scope.auditFrozen) throw actionFailure();
            scope.claim(BusinessTableAccess.select("audit_event"));
            return scope;
        }

        public static ExternalVoucherWriteScope requireForAuditArchiveComparison(ExternalVoucherWriteScope scope) {
            if (scope == null || !scope.auditFrozen) throw actionFailure();
            scope.claim(BusinessTableAccess.select("audit_archive_index"));
            return scope;
        }

        private String currentRemoteAddress() {
            var attributes = RequestContextHolder.getRequestAttributes();
            if (!(attributes instanceof ServletRequestAttributes servlet) || servlet.getRequest() == null) {
                throw actionFailure();
            }
            String address = servlet.getRequest().getRemoteAddr();
            if (address == null || address.isBlank()) throw actionFailure();
            return address;
        }

        private TenantDirectoryRow auditTenant(String tenantCode, Long expectedTenantId) {
            TenantDirectoryRow row = directory.findDirectory(tenantCode);
            if (row == null) throw actionFailure();
            row.requireConsistent();
            if (!row.getTenantCode().equalsIgnoreCase(tenantCode)
                || (expectedTenantId != null && !expectedTenantId.equals(row.getId()))) throw actionFailure();
            requireEnabled(row);
            if (externalBinding != null) externalBinding.requireBinding();
            else internalRoute.binding.requireBinding();
            return row;
        }

        public record AuditIdentity(String tenantCode, String tenantName, String actorKind,
            Long operatorUserId, String operatorUsername, String operatorRealName, String clientIp,
            int crossTenant, String sourceTenantCode, String sourceCode, String clientId, Long credentialId,
            long documentId, String sourceNo, String requestId, String documentType) {
            @Override public String toString() { return "凭证写入审计主体（个人与凭证资料不回显）"; }
        }
    }

    /** 期初写能力按manage/import/seal动作及固定表集合切分。 */
    public AccountingBusinessWriteScope currentAccountingBusinessWrite(BusinessWriteRoute route,
        AccountingBusinessAction action, TrustedBusinessYearContext year) {
        if (route == null || action == null || !java.util.Set.of(AccountingBusinessAction.BALANCE_MANAGE,
            AccountingBusinessAction.BALANCE_IMPORT, AccountingBusinessAction.BALANCE_SEAL).contains(action)
            || year == null || !year.isBoundTo(route, action)) throw actionFailure();
        var core = new AccountingActionCore(route, action, year.getYear(), AccountingSql.BUSINESS_WRITE);
        try {
            core.checkCurrentAction();
            return new AccountingBusinessWriteScope(core, year, action);
        } catch (RuntimeException | Error failure) {
            core.close();
            throw failure;
        }
    }

    /** 试算只写当前年度状态表，不能复用balance:view的普通只读能力。 */
    public InitialBalanceTrialScope currentInitialBalanceTrial(BusinessWriteRoute route,
        TrustedBusinessYearContext year) {
        if (route == null || year == null || !year.isBoundTo(route, AccountingBusinessAction.BALANCE_TRIAL)) {
            throw actionFailure();
        }
        var core = new AccountingActionCore(route, AccountingBusinessAction.BALANCE_TRIAL,
            year.getYear(), AccountingSql.BUSINESS_WRITE);
        try {
            core.checkCurrentAction();
            return new InitialBalanceTrialScope(core, year);
        } catch (RuntimeException | Error failure) {
            core.close();
            throw failure;
        }
    }

    public static final class AccountingBusinessWriteScope implements AutoCloseable {
        private final AccountingActionCore core;
        private final TrustedBusinessYearContext year;
        private final AccountingBusinessAction action;
        private AccountingBusinessWriteScope(AccountingActionCore core, TrustedBusinessYearContext year,
            AccountingBusinessAction action) {
            this.core = core;
            this.year = year;
            this.action = action;
        }
        public void checkCurrentAction() { requireYear(); core.checkCurrentAction(); }
        public void beforeSql() { requireYear(); core.beforeSql(); }
        public void afterSql() { requireYear(); core.afterSql(); }
        public int getYear() { core.requireBound(); return year.getYear(); }
        public String getVersionCode() { core.requireBound(); return year.getVersionCode(); }
        public String getAuxiliaryValueTable() {
            if (!action.isVoucherEntryAction() && action != AccountingBusinessAction.BALANCE_MANAGE) throw actionFailure();
            return table("auxiliary_value");
        }
        public String getInitialBalanceTable() { return table("initial_balance"); }
        public String getInitialBalanceDetailTable() { return table("initial_balance_detail"); }
        public String getInitialBalanceComboTable() { return table("initial_balance_combo"); }
        public String getInitialBalanceComboValueTable() { return table("initial_balance_combo_value"); }
        public String getInitialBalanceYearStateTable() { return table("initial_balance_year_state"); }
        public String getMigrationSupplementTable() { return table("migration_supplement"); }
        public void requireInitialBalanceDraftWrite() {
            if (action != AccountingBusinessAction.BALANCE_MANAGE && action != AccountingBusinessAction.BALANCE_IMPORT) {
                throw actionFailure();
            }
            requireYear();
            core.checkCurrentAction();
        }
        /** 为凭证引用及期初管理／导入提供固定科目使用引用表。 */
        public String getAccountingSubjectUsageTable() {
            if (!action.isVoucherEntryAction()
                && action != AccountingBusinessAction.BALANCE_MANAGE && action != AccountingBusinessAction.BALANCE_IMPORT) {
                throw actionFailure();
            }
            return table("accounting_subject");
        }
        private String table(String logicalName) {
            requireYear();
            if (action == AccountingBusinessAction.BALANCE_SEAL && !"initial_balance_year_state".equals(logicalName)) {
                throw actionFailure();
            }
            return core.table(AccountingSql.BUSINESS_WRITE, logicalName);
        }
        private void requireYear() { year.getYear(); }
        @Override public void close() { core.close(); }
        public static AccountingBusinessWriteScope requireForSql(AccountingBusinessWriteScope scope) {
            if (scope == null) throw actionFailure();
            scope.requireYear();
            scope.core.claim(AccountingSql.BUSINESS_WRITE);
            return scope;
        }
    }

    /** 期初试算独立写能力，只暴露当前年度的试算状态表。 */
    public static final class InitialBalanceTrialScope implements AutoCloseable {
        private final AccountingActionCore core;
        private final TrustedBusinessYearContext year;
        private InitialBalanceTrialScope(AccountingActionCore core, TrustedBusinessYearContext year) {
            this.core = core;
            this.year = year;
        }
        public void checkCurrentAction() { requireYear(); core.checkCurrentAction(); }
        public void beforeSql() { requireYear(); core.beforeSql(); }
        public void afterSql() { requireYear(); core.afterSql(); }
        public String getTenantCode() { return core.tenant(); }
        public int getYear() { requireYear(); return year.getYear(); }
        public String getInitialBalanceTrialStateTable() {
            requireYear();
            return core.table(AccountingSql.BUSINESS_WRITE, "initial_balance_year_state");
        }
        private void requireYear() { year.getYear(); }
        @Override public void close() { core.close(); }
        public static InitialBalanceTrialScope requireForSql(InitialBalanceTrialScope scope) {
            if (scope == null) throw actionFailure();
            scope.requireYear();
            scope.core.claim(AccountingSql.BUSINESS_WRITE);
            return scope;
        }
    }

    /** 仅凭证创建、编辑、导入在各自既有权限和年度内维护辅助值与科目使用引用。 */
    public AccountingBusinessWriteScope currentVoucherReferenceWrite(BusinessWriteRoute route,
        AccountingBusinessAction action, TrustedBusinessYearContext year) {
        if (route == null || action == null || !action.isVoucherEntryAction()
            || year == null || !year.isBoundTo(route, action)) throw actionFailure();
        var core = new AccountingActionCore(route, action, year.getYear(), AccountingSql.BUSINESS_WRITE);
        try {
            core.checkCurrentAction();
            return new AccountingBusinessWriteScope(core, year, action);
        } catch (RuntimeException | Error failure) {
            core.close();
            throw failure;
        }
    }

    /** 定时任务只复用凭证创建原有的科目／辅助值引用标记写入集合。 */
    public AccountingBusinessWriteScope currentVoucherReferenceWrite(ScheduledTaskScope scope,
        AccountingBusinessAction action, TrustedBusinessYearContext year) {
        if (scope == null || action != AccountingBusinessAction.VOUCHER_CREATE || year == null
            || scope.getTaskKind() == ScheduledTaskKind.ACCOUNTING_PERIOD_BACKFILL
            || !year.isBoundTo(scope, action) || year.getYear() != scope.getPeriod().getYear()) throw actionFailure();
        var core = new AccountingActionCore(scope, action, year.getYear(), AccountingSql.BUSINESS_WRITE);
        try {
            core.checkCurrentAction();
            return new AccountingBusinessWriteScope(core, year, action);
        } catch (RuntimeException | Error failure) {
            core.close();
            throw failure;
        }
    }

    /** 兼容创建路径，固定委托原凭证创建权限。 */
    public AccountingBusinessWriteScope currentVoucherAuxiliaryReferenceWrite(
        BusinessWriteRoute route, TrustedBusinessYearContext year) {
        return currentVoucherReferenceWrite(route, AccountingBusinessAction.VOUCHER_CREATE, year);
    }

    private ActionCore openAction(String tenant, ActionPurpose purpose, String templateCode, int year) {
        return openAction(tenant, purpose, templateCode, year, purpose == ActionPurpose.PRINT_COPY);
    }

    private ActionCore openAction(String tenant, ActionPurpose purpose, String templateCode, int year,
        boolean printViewRequired) {
        return openAction(tenant, purpose, templateCode, year, printViewRequired, null);
    }

    private ActionCore openAction(String tenant, ActionPurpose purpose, String templateCode, int year,
        boolean printViewRequired, Long systemSourceId) {
        RouteBinding binding = openBinding();
        var core = new ActionCore(binding, purpose, tenant, year);
        try {
            core.printViewRequired = printViewRequired;
            core.checkCurrentAction();
            if (printViewRequired && (purpose == ActionPurpose.PRINT_MANAGE || purpose == ActionPurpose.PRINT_COPY
                || purpose == ActionPurpose.PRINT_CREATE)) {
                if (fences.lockDataSource() != source) throw actionFailure();
                requireBoundAuditSession(platformBusinessAuditSessions, source, binding.connection);
            }
            if (purpose == ActionPurpose.PRINT_USE || purpose == ActionPurpose.PRINT_COPY) {
                core.templateCode = encodeTemplateCode(templateCode);
            }
            core.requireBound();
            TenantLifecycleFenceState locked = purpose.exclusive()
                ? fences.lockForUpdate(tenant) : fences.lockForShare(tenant);
            core.requireBound();
            TenantDirectoryRow current = checkedLockedDirectory(tenant, locked, binding);
            core.requireBound();
            requireEnabled(current);
            core.tablePrefix = current.getTenantCode().toLowerCase(Locale.ROOT);
            core.tenantId = current.getId();
            if (purpose == ActionPurpose.PRINT_VIEW) {
                core.requireBound();
                List<LockedTemplateRow> rows = platformPrintLocks.lockAllForShare();
                core.requireBound();
                core.platformRows = checkedPlatformRows(rows);
            } else if (purpose == ActionPurpose.PRINT_CREATE && systemSourceId != null) {
                core.requireBound();
                var printLocks = platformBusinessAuditSessions.getMapper(PlatformPrintTemplateLockMapper.class);
                LockedTemplateRow row = printLocks.lockByIdForShare(systemSourceId);
                core.requireBound();
                if (row == null) throw new BusinessException(7601, "打印模板不存在", HttpStatus.NOT_FOUND);
                if (!systemSourceId.equals(row.id())) throw actionFailure();
                core.platformSource = new LockedTemplateRow(row.id(), checkedPlatformCode(row));
            } else if (purpose == ActionPurpose.PRINT_USE || purpose == ActionPurpose.PRINT_COPY) {
                core.requireBound();
                PlatformPrintTemplateLockMapper printLocks = purpose == ActionPurpose.PRINT_COPY
                    ? platformBusinessAuditSessions.getMapper(PlatformPrintTemplateLockMapper.class) : platformPrintLocks;
                LockedTemplateRow row = printLocks.lockByCodeForShare(core.templateCode.clone());
                core.requireBound();
                if (row != null) {
                    byte[] code = checkedPlatformCode(row);
                    if (!java.util.Arrays.equals(code, core.templateCode)) throw actionFailure();
                    core.platformSource = new LockedTemplateRow(row.id(), code);
                }
            }
            core.checkCurrentAction();
            return core;
        } catch (RuntimeException | Error failure) {
            core.close();
            throw failure;
        }
    }

    private enum ActionPurpose {
        PRINT_VIEW("print_template:view"), PRINT_USE("print_template:use"),
        PRINT_MANAGE("print_template:manage"), PRINT_COPY("print_template:manage"), PRINT_CREATE("print_template:manage"),
        SUBJECT_SUMMARY("subject:version_view"),
        SUBJECT_VIEW_TREE(SubjectViewAction.TREE), SUBJECT_VIEW_REFERENCE(SubjectViewAction.REFERENCE),
        SUBJECT_VIEW_EXPORT(SubjectViewAction.EXPORT), SUBJECT_ENABLE_PRECHECK(SubjectViewAction.ENABLE_PRECHECK),
        SUBJECT_DELETE_PRECHECK(SubjectViewAction.DELETE_PRECHECK),
        SUBJECT_INITIALIZE("subject:create"),
        SUBJECT_CONTENT_CREATE(SubjectContentWriteAction.CREATE),
        SUBJECT_CONTENT_EDIT(SubjectContentWriteAction.EDIT),
        SUBJECT_CONTENT_STATUS(SubjectContentWriteAction.STATUS),
        SUBJECT_CONTENT_IMPORT(SubjectContentWriteAction.IMPORT),
        SUBJECT_CONTENT_DELETE(SubjectContentWriteAction.DELETE),
        SUBJECT_VERSION_CREATE(SubjectVersionManageAction.CREATE),
        SUBJECT_VERSION_COPY(SubjectVersionManageAction.COPY),
        SUBJECT_VERSION_UPDATE(SubjectVersionManageAction.UPDATE),
        SUBJECT_VERSION_DELETE(SubjectVersionManageAction.DELETE),
        SUBJECT_VERSION_ENABLE(SubjectVersionManageAction.ENABLE),
        SUBJECT_VERSION_DISABLE(SubjectVersionManageAction.DISABLE),
        SUBJECT_VERSION_ARCHIVE(SubjectVersionManageAction.ARCHIVE),
        SUBJECT_PRESET_VIEW(SystemSubjectPresetAction.VIEW),
        SUBJECT_PRESET_COPY_DRAFT(SystemSubjectPresetAction.COPY_DRAFT),
        SUBJECT_PRESET_PUBLISH(SystemSubjectPresetAction.PUBLISH),
        SUBJECT_PRESET_FIXED_PUBLISH(SystemSubjectPresetAction.FIXED_PUBLISH),
        SUBJECT_PRESET_CANCEL_PUBLISH(SystemSubjectPresetAction.CANCEL_PUBLISH),
        SUBJECT_PRESET_DRAFT_CONTENT(SystemSubjectPresetAction.DRAFT_CONTENT),
        REPORT_TEMPLATE_VIEW(ReportReadAction.TEMPLATE_VIEW), REPORT_RULE_VIEW(ReportReadAction.RULE_VIEW),
        REPORT_TEMPLATE_VERSION_VIEW(ReportReadAction.TEMPLATE_VERSION_VIEW),
        REPORT_TEMPLATE_EXPORT(ReportReadAction.TEMPLATE_EXPORT), REPORT_TEMPLATE_PRINT(ReportReadAction.TEMPLATE_PRINT),
        REPORT_TRIAL_VIEW(ReportReadAction.TRIAL_VIEW), REPORT_TRIAL_EXPORT(ReportReadAction.TRIAL_EXPORT),
        REPORT_TRIAL_PRINT(ReportReadAction.TRIAL_PRINT),
        REPORT_FORMAL_VIEW(ReportReadAction.FORMAL_VIEW), REPORT_FORMAL_EXPORT(ReportReadAction.FORMAL_EXPORT),
        REPORT_FORMAL_PRINT(ReportReadAction.FORMAL_PRINT),
        REPORT_FORMAL_GENERATE(ReportReadAction.FORMAL_GENERATE), REPORT_FORMAL_IMPORT(ReportReadAction.FORMAL_IMPORT),
        REPORT_CASHFLOW_MANUAL(ReportReadAction.CASHFLOW_MANUAL),
        EXTERNAL_DOCUMENT_VIEW("external:document:view"),
        EXTERNAL_EXCEPTION_HANDLE("external:exception:handle"),
        USER_VIEW(UserManageAction.VIEW), USER_CREATE(UserManageAction.CREATE), USER_EDIT(UserManageAction.EDIT),
        USER_STATUS(UserManageAction.STATUS), USER_DELETE(UserManageAction.DELETE),
        USER_RESET_PASSWORD(UserManageAction.RESET_PASSWORD),
        USER_TENANT_ADMIN_RESET_PASSWORD(UserManageAction.TENANT_ADMIN_RESET_PASSWORD),
        USER_EXPORT(UserManageAction.EXPORT),
        ROLE_VIEW(RoleManageAction.VIEW), ROLE_CREATE(RoleManageAction.CREATE), ROLE_UPDATE(RoleManageAction.UPDATE),
        ROLE_DELETE(RoleManageAction.DELETE);
        final String permission;
        private final String alternativePermission;
        private final SubjectViewAction subjectViewAction;
        private final SubjectContentWriteAction subjectContentWriteAction;
        private final SubjectVersionManageAction subjectVersionManageAction;
        private final SystemSubjectPresetAction systemSubjectPresetAction;
        private final ReportReadAction reportReadAction;
        private final UserManageAction userManageAction;
        private final RoleManageAction roleManageAction;
        ActionPurpose(String permission) {
            this.permission = permission;
            this.alternativePermission = null;
            this.subjectViewAction = null;
            this.subjectContentWriteAction = null;
            this.subjectVersionManageAction = null;
            this.systemSubjectPresetAction = null;
            this.reportReadAction = null;
            this.userManageAction = null;
            this.roleManageAction = null;
        }
        ActionPurpose(SubjectViewAction action) {
            this.permission = action.permission;
            this.alternativePermission = null;
            this.subjectViewAction = action;
            this.subjectContentWriteAction = null;
            this.subjectVersionManageAction = null;
            this.systemSubjectPresetAction = null;
            this.reportReadAction = null;
            this.userManageAction = null;
            this.roleManageAction = null;
        }
        ActionPurpose(ReportReadAction action) {
            this.permission = action.permission;
            this.alternativePermission = null;
            this.subjectViewAction = null;
            this.subjectContentWriteAction = null;
            this.subjectVersionManageAction = null;
            this.systemSubjectPresetAction = null;
            this.reportReadAction = action;
            this.userManageAction = null;
            this.roleManageAction = null;
        }
        ActionPurpose(UserManageAction action) {
            this.permission = action.permission;
            this.alternativePermission = null;
            this.subjectViewAction = null;
            this.subjectContentWriteAction = null;
            this.subjectVersionManageAction = null;
            this.systemSubjectPresetAction = null;
            this.reportReadAction = null;
            this.userManageAction = action;
            this.roleManageAction = null;
        }
        ActionPurpose(RoleManageAction action) {
            this.permission = action.permission;
            this.alternativePermission = action.alternativePermission;
            this.subjectViewAction = null;
            this.subjectContentWriteAction = null;
            this.subjectVersionManageAction = null;
            this.systemSubjectPresetAction = null;
            this.reportReadAction = null;
            this.userManageAction = null;
            this.roleManageAction = action;
        }
        ActionPurpose(SubjectContentWriteAction action) {
            this.permission = action.permission;
            this.alternativePermission = null;
            this.subjectViewAction = null;
            this.subjectContentWriteAction = action;
            this.subjectVersionManageAction = null;
            this.systemSubjectPresetAction = null;
            this.reportReadAction = null;
            this.userManageAction = null;
            this.roleManageAction = null;
        }
        ActionPurpose(SubjectVersionManageAction action) {
            this.permission = action == SubjectVersionManageAction.ARCHIVE ? "subject:version_archive" : "subject:version_manage";
            this.alternativePermission = null;
            this.subjectViewAction = null;
            this.subjectContentWriteAction = null;
            this.subjectVersionManageAction = action;
            this.systemSubjectPresetAction = null;
            this.reportReadAction = null;
            this.userManageAction = null;
            this.roleManageAction = null;
        }
        ActionPurpose(SystemSubjectPresetAction action) {
            this.permission = action.permission;
            this.alternativePermission = null;
            this.subjectViewAction = null;
            this.subjectContentWriteAction = null;
            this.subjectVersionManageAction = null;
            this.systemSubjectPresetAction = action;
            this.reportReadAction = null;
            this.userManageAction = null;
            this.roleManageAction = null;
        }
        static ActionPurpose subjectContent(SubjectContentWriteAction action) {
            return switch (action) {
                case CREATE -> SUBJECT_CONTENT_CREATE;
                case EDIT -> SUBJECT_CONTENT_EDIT;
                case STATUS -> SUBJECT_CONTENT_STATUS;
                case IMPORT -> SUBJECT_CONTENT_IMPORT;
                case DELETE -> SUBJECT_CONTENT_DELETE;
            };
        }
        static ActionPurpose subjectVersion(SubjectVersionManageAction action) {
            return switch (action) {
                case CREATE -> SUBJECT_VERSION_CREATE;
                case COPY -> SUBJECT_VERSION_COPY;
                case UPDATE -> SUBJECT_VERSION_UPDATE;
                case DELETE -> SUBJECT_VERSION_DELETE;
                case ENABLE -> SUBJECT_VERSION_ENABLE;
                case DISABLE -> SUBJECT_VERSION_DISABLE;
                case ARCHIVE -> SUBJECT_VERSION_ARCHIVE;
            };
        }
        static ActionPurpose subjectPreset(SystemSubjectPresetAction action) {
            return switch (action) {
                case VIEW -> SUBJECT_PRESET_VIEW;
                case COPY_DRAFT -> SUBJECT_PRESET_COPY_DRAFT;
                case PUBLISH -> SUBJECT_PRESET_PUBLISH;
                case FIXED_PUBLISH -> SUBJECT_PRESET_FIXED_PUBLISH;
                case CANCEL_PUBLISH -> SUBJECT_PRESET_CANCEL_PUBLISH;
                case DRAFT_CONTENT -> SUBJECT_PRESET_DRAFT_CONTENT;
            };
        }
        static ActionPurpose user(UserManageAction action) {
            return switch (action) {
                case VIEW -> USER_VIEW;
                case CREATE -> USER_CREATE;
                case EDIT -> USER_EDIT;
                case STATUS -> USER_STATUS;
                case DELETE -> USER_DELETE;
                case RESET_PASSWORD -> USER_RESET_PASSWORD;
                case TENANT_ADMIN_RESET_PASSWORD -> USER_TENANT_ADMIN_RESET_PASSWORD;
                case EXPORT -> USER_EXPORT;
            };
        }
        static ActionPurpose role(RoleManageAction action) {
            return switch (action) {
                case VIEW -> ROLE_VIEW;
                case CREATE -> ROLE_CREATE;
                case UPDATE -> ROLE_UPDATE;
                case DELETE -> ROLE_DELETE;
            };
        }
        boolean exclusive() {
            return this == PRINT_MANAGE || this == PRINT_COPY || this == PRINT_CREATE
                || this == EXTERNAL_EXCEPTION_HANDLE
                || subjectContentWriteAction != null || subjectVersionManageAction != null
                || systemSubjectPresetAction != null && systemSubjectPresetAction != SystemSubjectPresetAction.VIEW
                || this == SUBJECT_INITIALIZE
                || (reportReadAction != null && reportReadAction.write)
                || (userManageAction != null && userManageAction.write)
                || (roleManageAction != null && roleManageAction.write);
        }
        boolean writable() { return exclusive() || this == PRINT_USE; }
        boolean allowsEnterpriseTable(String logicalName) {
            if (systemSubjectPresetAction != null) return false;
            if (this == PRINT_VIEW || this == PRINT_MANAGE || this == PRINT_COPY || this == PRINT_CREATE) {
                return "print_template".equals(logicalName) || "print_template_version".equals(logicalName);
            }
            if (subjectContentWriteAction != null) {
                return Set.of("accounting_subject", "accounting_subject_version",
                    "accounting_subject_year_version", "accounting_subject_change").contains(logicalName)
                    || subjectContentWriteAction == SubjectContentWriteAction.IMPORT
                        && Set.of("business_import_batch", "schema_version").contains(logicalName);
            }
            if (subjectVersionManageAction != null || this == SUBJECT_INITIALIZE) {
                return Set.of("accounting_subject", "accounting_subject_version", "accounting_subject_year_version",
                    "accounting_subject_year_event", "accounting_subject_change").contains(logicalName);
            }
            if (userManageAction != null) return "user".equals(logicalName);
            if (roleManageAction != null) return "role".equals(logicalName)
                || (roleManageAction == RoleManageAction.DELETE && "user".equals(logicalName))
                || ((roleManageAction == RoleManageAction.CREATE || roleManageAction == RoleManageAction.UPDATE || roleManageAction == RoleManageAction.DELETE)
                    && "role_field_permission".equals(logicalName));
            if (subjectViewAction != null) return subjectViewAction.allowsTable(logicalName);
            if (this == EXTERNAL_DOCUMENT_VIEW || this == EXTERNAL_EXCEPTION_HANDLE) {
                return EXTERNAL_DOCUMENT_VOUCHER_READ_TABLES.contains(logicalName)
                    || (this == EXTERNAL_EXCEPTION_HANDLE
                        && EXTERNAL_VOUCHER_WRITE_SQL_ACCESS.containsKey(logicalName));
            }
            return reportReadAction == null || reportReadAction.allowsTable(logicalName);
        }
        boolean allowsSubjectReferenceRead() {
            return subjectContentWriteAction != null || subjectVersionManageAction != null
                || this == SUBJECT_VIEW_REFERENCE || this == SUBJECT_ENABLE_PRECHECK || this == SUBJECT_DELETE_PRECHECK;
        }

        boolean allowsSubjectSql(String table, BusinessSqlOperation operation) {
            if (subjectContentWriteAction != null) return subjectContentWriteAction.allowsSql(table, operation);
            if (subjectVersionManageAction != null) {
                if (table == null || operation == null) return false;
                return switch (subjectVersionManageAction) {
                    case CREATE -> switch (table) {
                        case "accounting_subject_version", "accounting_subject_year_version" ->
                            operation == BusinessSqlOperation.SELECT || operation == BusinessSqlOperation.INSERT;
                        case "accounting_subject_year_event" -> operation == BusinessSqlOperation.INSERT;
                        case "accounting_subject", "accounting_subject_change" -> operation == BusinessSqlOperation.SELECT;
                        default -> false;
                    };
                    case COPY -> switch (table) {
                        case "accounting_subject", "accounting_subject_change", "accounting_subject_version",
                            "accounting_subject_year_version", "accounting_subject_year_event" ->
                            operation == BusinessSqlOperation.SELECT || operation == BusinessSqlOperation.INSERT;
                        default -> false;
                    };
                    case UPDATE -> switch (table) {
                        case "accounting_subject_version", "accounting_subject_year_version" ->
                            operation == BusinessSqlOperation.SELECT || operation == BusinessSqlOperation.UPDATE;
                        case "accounting_subject_year_event" -> operation == BusinessSqlOperation.INSERT;
                        case "accounting_subject", "accounting_subject_change" -> operation == BusinessSqlOperation.SELECT;
                        default -> false;
                    };
                    case DELETE -> switch (table) {
                        case "accounting_subject", "accounting_subject_year_version" ->
                            operation == BusinessSqlOperation.SELECT || operation == BusinessSqlOperation.DELETE;
                        case "accounting_subject_version" ->
                            operation == BusinessSqlOperation.SELECT || operation == BusinessSqlOperation.UPDATE;
                        case "accounting_subject_change", "accounting_subject_year_event" ->
                            operation == BusinessSqlOperation.SELECT;
                        default -> false;
                    };
                    case ARCHIVE -> switch (table) {
                        case "accounting_subject_version" -> operation == BusinessSqlOperation.SELECT
                            || operation == BusinessSqlOperation.UPDATE;
                        case "accounting_subject_year_version", "accounting_subject" -> operation == BusinessSqlOperation.SELECT;
                        default -> false;
                    };
                    case ENABLE, DISABLE -> switch (table) {
                        case "accounting_subject_version", "accounting_subject_year_version" ->
                            operation == BusinessSqlOperation.SELECT || operation == BusinessSqlOperation.UPDATE
                                || (subjectVersionManageAction == SubjectVersionManageAction.ENABLE
                                    && operation == BusinessSqlOperation.INSERT
                                    && "accounting_subject_year_version".equals(table));
                        case "accounting_subject_year_event" ->
                            operation == BusinessSqlOperation.SELECT || operation == BusinessSqlOperation.INSERT;
                        case "accounting_subject", "accounting_subject_change" ->
                            operation == BusinessSqlOperation.SELECT
                                || (subjectVersionManageAction == SubjectVersionManageAction.ENABLE
                                    && operation == BusinessSqlOperation.INSERT);
                        default -> false;
                    };
                };
            }
            if (this == SUBJECT_INITIALIZE) {
                return Set.of("accounting_subject", "accounting_subject_change", "accounting_subject_version",
                    "accounting_subject_year_version", "accounting_subject_year_event").contains(table)
                    && (operation == BusinessSqlOperation.SELECT || operation == BusinessSqlOperation.INSERT);
            }
            return this == SUBJECT_VIEW_REFERENCE && "accounting_subject".equals(table)
                && operation == BusinessSqlOperation.SELECT;
        }
        boolean allowsSystemSubjectPresetSql(String table, BusinessSqlOperation operation) {
            return systemSubjectPresetAction != null && systemSubjectPresetAction.allowsSql(table, operation);
        }
        boolean allowsIdentityTable(String table) {
            if (!"identity_tenant_member".equals(table)) return false;
            return userManageAction == UserManageAction.CREATE || userManageAction == UserManageAction.EDIT
                || userManageAction == UserManageAction.STATUS || userManageAction == UserManageAction.DELETE;
        }
    }

    private enum ActionPhase { IDLE, CHECKING, READY, CLAIMED, CLOSED }
    private enum ActionSql {
        ENTERPRISE, IDENTITY, PLATFORM_LIST, PLATFORM_SOURCE, PLATFORM_COPY, PLATFORM_CREATE_SOURCE, SUMMARY, USER_CONFIGURATION,
        USER_ROLE_BINDING, USER_CREDENTIAL_CREATE, USER_CREDENTIAL_RESET, MANAGEMENT_AUDIT_APPEND, MANAGEMENT_AUDIT_IDENTITY_LOCK,
        USER_RESET_IDENTITY_PROOF_READ, USER_EDIT_AUDIT_STATE_READ, USER_TENANT_ADMIN_RESET_READ, USER_EXPORT, USER_MEMBER_VIEW,
        USER_CREATE_OCCUPANCY, ROLE_LIST_MEMBER_COUNT,
        SUBJECT_CONTENT_WRITE, SUBJECT_VERSION_MANAGE, SUBJECT_INITIALIZATION, SUBJECT_REFERENCE_READ,
        SUBJECT_PRESET_SOURCE, SUBJECT_SYSTEM_PRESET
    }
    private enum AccountingSql { YEAR_LOOKUP, BUSINESS_READ, BUSINESS_WRITE, VOUCHER_VALIDATION_READ, EXTERNAL_PERIOD_READ, LEDGER_PERIOD_LOOKUP }

    private static TenantLifecycleFenceException actionFailure() {
        return new TenantLifecycleFenceException("当前业务动作能力已失效或不符合固定用途");
    }

    private static byte[] encodeTemplateCode(String value) {
        if (value == null || value.isBlank()) throw actionFailure();
        try {
            var bytes = java.nio.charset.StandardCharsets.UTF_8.newEncoder()
                .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                .encode(java.nio.CharBuffer.wrap(value));
            if (bytes.remaining() > 256) throw actionFailure();
            byte[] result = new byte[bytes.remaining()];
            bytes.get(result);
            return result;
        } catch (java.nio.charset.CharacterCodingException invalid) {
            throw actionFailure();
        }
    }

    private static byte[] checkedPlatformCode(LockedTemplateRow row) {
        if (row == null || row.id() == null || row.id() <= 0) throw actionFailure();
        byte[] code = row.templateCodeBytes();
        if (code == null || code.length > 256) throw actionFailure();
        try {
            String value = java.nio.charset.StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                .decode(java.nio.ByteBuffer.wrap(code)).toString();
            if (value.isBlank()) throw actionFailure();
        } catch (java.nio.charset.CharacterCodingException invalid) {
            throw actionFailure();
        }
        return code;
    }

    private static java.util.Map<Long, byte[]> checkedPlatformRows(List<LockedTemplateRow> rows) {
        if (rows == null) throw actionFailure();
        var identities = new java.util.LinkedHashMap<Long, byte[]>();
        var codes = new java.util.HashSet<java.nio.ByteBuffer>();
        for (LockedTemplateRow row : rows) {
            byte[] code = checkedPlatformCode(row);
            if (identities.putIfAbsent(row.id(), code) != null
                || !codes.add(java.nio.ByteBuffer.wrap(code).asReadOnlyBuffer())) throw actionFailure();
        }
        return java.util.Collections.unmodifiableMap(identities);
    }

    /** 私有单核只服务本次固定动作；状态不可转授，也不充当SQL实际往返证据。 */
    private final class TenantBusinessActionCore {
        private final RouteBinding binding;
        private final BusinessWriteRoute writeRoute;
        private final ScheduledTaskScope scheduledScope;
        private final NoticeDepreciationReminderReadBinding reminderReadBinding;
        private final TenantService.ProvisioningContext creationContext;
        private final String tenantCode;
        private final Long tenantId;
        private final String permissionTenantCode;
        private final List<String> permissions;
        private final Map<String, Set<BusinessSqlOperation>> sqlAccess;
        private final Set<String> tables;
        private final Set<String> platformTables;
        private final boolean ownsBinding;
        private final Thread owner = Thread.currentThread();
        private final org.springframework.security.core.context.SecurityContext securityContext;
        private volatile ActionPhase phase = ActionPhase.IDLE;
        private boolean claimed;
        private String fullDataScopeDenial;
        private Long employeeOwnerId;
        private String assetOwnerPermission;
        private boolean assetOwnerBound;
        private Long assetOwnerId;
        private Map<String, Set<BusinessSqlOperation>> claimedAccess = Map.of();
        private final String tablePrefix;

        private TenantBusinessActionCore(RouteBinding binding, BusinessWriteRoute writeRoute, String tenantCode,
            Long tenantId, List<String> permissions, Map<String, Set<BusinessSqlOperation>> sqlAccess,
            Set<String> platformTables) {
            if (binding == null || tenantCode == null || tenantId == null || tenantId <= 0
                || permissions == null || permissions.isEmpty() || sqlAccess == null || sqlAccess.isEmpty()
                || platformTables == null || !sqlAccess.keySet().containsAll(platformTables)) throw actionFailure();
            this.binding = binding;
            this.writeRoute = writeRoute;
            this.scheduledScope = null;
            this.reminderReadBinding = null;
            this.creationContext = null;
            this.tenantCode = tenantCode;
            this.tenantId = tenantId;
            this.permissionTenantCode = binding.principal.homeTenantCode();
            this.permissions = List.copyOf(permissions);
            this.sqlAccess = Map.copyOf(sqlAccess);
            this.platformTables = Set.copyOf(platformTables);
            this.tables = enterpriseSqlTables(this.sqlAccess, this.platformTables);
            if (this.tables.isEmpty()) throw actionFailure();
            this.ownsBinding = writeRoute == null;
            this.securityContext = SecurityContextHolder.getContext();
            this.tablePrefix = tenantCode.toLowerCase(Locale.ROOT);
        }

        private TenantBusinessActionCore(ScheduledTaskScope scheduledScope,
            Map<String, Set<BusinessSqlOperation>> sqlAccess) {
            if (scheduledScope == null || sqlAccess == null || sqlAccess.isEmpty()) throw actionFailure();
            scheduledScope.checkCurrentAction();
            this.binding = null;
            this.writeRoute = null;
            this.scheduledScope = scheduledScope;
            this.reminderReadBinding = null;
            this.creationContext = null;
            this.tenantCode = scheduledScope.getTenantCode();
            this.tenantId = null;
            this.permissionTenantCode = null;
            this.permissions = List.of();
            this.sqlAccess = Map.copyOf(sqlAccess);
            this.platformTables = Set.of();
            this.tables = sqlTables(this.sqlAccess);
            if (this.tables.isEmpty()) throw actionFailure();
            this.ownsBinding = false;
            this.securityContext = SecurityContextHolder.getContext();
            this.tablePrefix = tenantCode.toLowerCase(Locale.ROOT);
        }

        private TenantBusinessActionCore(NoticeDepreciationReminderReadBinding reminderReadBinding,
            Map<String, Set<BusinessSqlOperation>> sqlAccess) {
            if (reminderReadBinding == null || sqlAccess == null || sqlAccess.isEmpty()) throw actionFailure();
            reminderReadBinding.requireBinding();
            this.binding = null;
            this.writeRoute = null;
            this.scheduledScope = null;
            this.reminderReadBinding = reminderReadBinding;
            this.creationContext = null;
            this.tenantCode = reminderReadBinding.tenantCode();
            this.tenantId = null;
            this.permissionTenantCode = null;
            this.permissions = List.of();
            this.sqlAccess = Map.copyOf(sqlAccess);
            this.platformTables = Set.of();
            this.tables = sqlTables(this.sqlAccess);
            if (this.tables.isEmpty()) throw actionFailure();
            this.ownsBinding = false;
            this.securityContext = SecurityContextHolder.getContext();
            this.tablePrefix = tenantCode.toLowerCase(Locale.ROOT);
        }

        private TenantBusinessActionCore(TenantService.ProvisioningContext context,
            Map<String, Set<BusinessSqlOperation>> sqlAccess) {
            this.binding = null;
            this.writeRoute = null;
            this.scheduledScope = null;
            this.reminderReadBinding = null;
            this.creationContext = context;
            this.tenantCode = context.tenantCode();
            this.tenantId = context.getTenantId();
            this.permissionTenantCode = null;
            this.permissions = List.of();
            this.sqlAccess = Map.copyOf(sqlAccess);
            this.platformTables = Set.of();
            this.tables = sqlTables(this.sqlAccess);
            this.ownsBinding = false;
            this.securityContext = SecurityContextHolder.getContext();
            this.tablePrefix = tenantCode.toLowerCase(Locale.ROOT);
        }

        private void close() {
            phase = ActionPhase.CLOSED;
            claimed = false;
            claimedAccess = Map.of();
            if (ownsBinding) binding.close();
            if (reminderReadBinding != null) reminderReadBinding.close();
        }

        private TenantLifecycleFenceException fail() {
            close();
            return actionFailure();
        }

        private void requireBound() {
            if (Thread.currentThread() != owner || phase == ActionPhase.CLOSED) throw fail();
            try {
                if (creationContext != null) creationContext.requireMapperSource(source);
                else if (scheduledScope != null) scheduledScope.checkCurrentAction();
                else if (reminderReadBinding != null) reminderReadBinding.requireBinding();
                else if (writeRoute == null) binding.requireBinding();
                else writeRoute.requireAccountingHomeWrite();
                if (SecurityContextHolder.getContext() != securityContext) throw fail();
                if (writeRoute != null || scheduledScope != null || reminderReadBinding != null) {
                    ConnectionHolder current = reminderReadBinding == null
                        ? requireWritableTransaction(source) : requireTransaction(source);
                    ConnectionHolder expectedHolder = scheduledScope != null
                        ? scheduledScope.binding.holder
                        : reminderReadBinding != null ? reminderReadBinding.holder : binding.holder;
                    Connection expectedConnection = scheduledScope != null
                        ? scheduledScope.binding.connection
                        : reminderReadBinding != null ? reminderReadBinding.connection : binding.connection;
                    if (current != expectedHolder || current.getConnection() != expectedConnection) throw fail();
                }
            } catch (RuntimeException | Error failure) {
                close();
                if (failure instanceof TenantLifecycleFenceException fence) throw fence;
                if (failure instanceof Error error) throw error;
                throw actionFailure();
            }
        }

        private void readAndAuthorize() {
            requireBound();
            if (creationContext != null) {
                // 父事务已锁创建预留与生命周期开关，每条SQL继续核当前平台创建人及自动初始化资格。
                var actor = platformIdentities.requireCurrentTenantCreationActor(true);
                requireBound();
                if (phase != ActionPhase.CHECKING || !Objects.equals(actor.userId(), creationContext.getCreatedByUserId())) {
                    throw fail();
                }
                return;
            }
            if (scheduledScope != null || reminderReadBinding != null) {
                if (phase != ActionPhase.CHECKING) throw fail();
                if (reminderReadBinding != null) reminderReadBinding.requireBinding();
                return;
            }
            com.fms.auth.CurrentTenantEffectivePermissionsReader.CurrentHomePermissions facts;
            try {
                facts = managementAccess.currentHomeFacts(permissionTenantCode);
            } catch (CurrentTenantMemberReader.MembershipRevokedException revoked) {
                requireBound();
                if (phase != ActionPhase.CHECKING) throw fail();
                throw new BusinessException(401, "登录已失效，请重新登录", HttpStatus.UNAUTHORIZED);
            } catch (RuntimeException | Error failure) {
                requireBound();
                if (phase != ActionPhase.CHECKING) throw fail();
                throw failure;
            }
            requireBound();
            if (phase != ActionPhase.CHECKING || facts == null
                || !binding.principal.homeTenantCode().equals(facts.homeTenantCode())
                || !Long.valueOf(binding.principal.userId()).equals(facts.userId())) throw fail();
            for (String permission : permissions) {
                var grant = facts.forAction(permission);
                if (grant.isEmpty()) {
                    try {
                        managementAccess.denyCurrentHomeAction(permissionTenantCode, permission);
                    } finally {
                        close();
                    }
                    throw actionFailure();
                }
                if (fullDataScopeDenial != null && grant.orElseThrow().dataScope() != com.fms.role.DataScope.ALL) {
                    throw new BusinessException(403101, fullDataScopeDenial, HttpStatus.FORBIDDEN);
                }
                if ("employee:view".equals(permission)) {
                    employeeOwnerId = grant.orElseThrow().dataScope() == com.fms.role.DataScope.ALL
                        ? null : binding.principal.userId();
                }
                if (permission.equals(assetOwnerPermission)) {
                    Long owner = switch (grant.orElseThrow().dataScope()) {
                        case ALL -> null;
                        case SELF -> binding.principal.userId();
                        default -> throw new BusinessException(403101, "当前资产动作的数据范围无法核实", HttpStatus.FORBIDDEN);
                    };
                    // 读到数据后若全企／本人授权发生变化，丢弃同次查询，避免混用两个范围。
                    if (assetOwnerBound && !java.util.Objects.equals(assetOwnerId, owner)) {
                        throw new BusinessException(403101, "资产授权已变化，请重新操作", HttpStatus.FORBIDDEN);
                    }
                    assetOwnerId = owner;
                    assetOwnerBound = true;
                }
            }
        }

        private com.fms.role.DataScope voucherDataScope(VoucherBusinessAction action) {
            if (action == null || !action.write || scheduledScope != null || writeRoute == null
                || !permissions.equals(action.permissions) || action.permissions.size() != 1) throw fail();
            try {
                beginCheck(ActionPhase.IDLE);
                readAndAuthorize();
                var facts = managementAccess.currentHomeFacts(permissionTenantCode);
                requireBound();
                if (phase != ActionPhase.CHECKING || facts == null
                    || !binding.principal.homeTenantCode().equals(facts.homeTenantCode())
                    || !Long.valueOf(binding.principal.userId()).equals(facts.userId())) throw fail();
                var grant = facts.forAction(action.permissions.get(0)).orElseThrow(this::fail);
                com.fms.role.DataScope result = grant.dataScope();
                if (result != com.fms.role.DataScope.ALL && result != com.fms.role.DataScope.SELF) throw fail();
                publish(ActionPhase.IDLE);
                return result;
            } catch (RuntimeException | Error failure) {
                close();
                throw failure;
            }
        }

        private void requireCorrectionView(Long creatorUserId) {
            try {
                beginCheck(ActionPhase.IDLE);
                readAndAuthorize();
                var facts = managementAccess.currentHomeFacts(permissionTenantCode);
                requireBound();
                if (phase != ActionPhase.CHECKING || facts == null
                    || !binding.principal.homeTenantCode().equals(facts.homeTenantCode())
                    || !Long.valueOf(binding.principal.userId()).equals(facts.userId())) throw fail();
                var scope = facts.forAction("voucher:view").orElseThrow(this::fail).dataScope();
                if (scope != com.fms.role.DataScope.ALL && (scope != com.fms.role.DataScope.SELF
                    || !Long.valueOf(binding.principal.userId()).equals(creatorUserId))) throw fail();
                publish(ActionPhase.IDLE);
            } catch (RuntimeException | Error failure) {
                close();
                throw failure;
            }
        }

        private void beginCheck(ActionPhase expected) {
            requireBound();
            if (phase != expected) throw fail();
            phase = ActionPhase.CHECKING;
        }

        private void publish(ActionPhase next) {
            requireBound();
            if (phase != ActionPhase.CHECKING) throw fail();
            phase = next;
        }

        private void checkCurrentAction() {
            try {
                beginCheck(ActionPhase.IDLE);
                readAndAuthorize();
                publish(ActionPhase.IDLE);
            } catch (RuntimeException | Error failure) {
                close();
                throw failure;
            }
        }

        private void beforeSql() {
            try {
                beginCheck(ActionPhase.IDLE);
                readAndAuthorize();
                publish(ActionPhase.READY);
            } catch (RuntimeException | Error failure) {
                close();
                throw failure;
            }
        }

        private void claim(BusinessTableAccess... requested) {
            requireBound();
            if (phase != ActionPhase.READY || claimed || requested == null || requested.length == 0) throw fail();
            var exactAccesses = new java.util.HashSet<BusinessTableAccess>();
            var operationsByTable = new java.util.LinkedHashMap<String, java.util.EnumSet<BusinessSqlOperation>>();
            for (BusinessTableAccess access : requested) {
                if (access == null || !sqlAccess.getOrDefault(access.logicalTable(), Set.of())
                    .contains(access.operation()) || !exactAccesses.add(access)) throw fail();
                operationsByTable.computeIfAbsent(access.logicalTable(),
                    ignored -> java.util.EnumSet.noneOf(BusinessSqlOperation.class)).add(access.operation());
            }
            var exact = new java.util.LinkedHashMap<String, Set<BusinessSqlOperation>>();
            operationsByTable.forEach((table, operations) -> exact.put(table, Set.copyOf(operations)));
            claimedAccess = Map.copyOf(exact);
            claimed = true;
            phase = ActionPhase.CLAIMED;
        }

        private TenantLifecycleFenceException claimUnspecified() {
            return fail();
        }

        private void requireClaim() {
            requireBound();
            if (phase != ActionPhase.CLAIMED || !claimed) throw fail();
        }

        private void afterSql() {
            try {
                requireClaim();
                phase = ActionPhase.CHECKING;
                readAndAuthorize();
                claimed = false;
                claimedAccess = Map.of();
                publish(ActionPhase.IDLE);
            } catch (RuntimeException | Error failure) {
                close();
                throw failure;
            }
        }

        private void requireObservation() {
            requireBound();
            if (phase != ActionPhase.IDLE && phase != ActionPhase.CLAIMED) throw fail();
        }

        private String tenant() {
            requireObservation();
            return tenantCode;
        }

        private Long tenantId() {
            requireObservation();
            if (tenantId == null || tenantId <= 0) throw fail();
            return tenantId;
        }

        private long actorUserId() {
            requireObservation();
            // 业务写入的操作者来自本次主事务的身份绑定；计划任务没有可用的个人身份。
            if (binding == null || binding.principal == null || binding.principal.userId() <= 0) throw fail();
            return binding.principal.userId();
        }

        private String table(String logicalName) {
            throw fail();
        }

        private String table(String logicalName, BusinessSqlOperation operation) {
            requireClaim();
            if (!tables.contains(logicalName)
                || !claimedAccess.getOrDefault(logicalName, Set.of()).contains(operation)) throw fail();
            if (creationContext != null) return creationContext.fixedTableForInitialization(logicalName);
            return tablePrefix + "_" + logicalName;
        }

        private String platformTable(String logicalName) {
            throw fail();
        }

        private String platformTable(String logicalName, BusinessSqlOperation operation) {
            requireClaim();
            if (!platformTables.contains(logicalName)
                || !claimedAccess.getOrDefault(logicalName, Set.of()).contains(operation)) throw fail();
            return logicalName;
        }
    }

    private final class ActionCore {
        private final RouteBinding binding;
        private final BusinessWriteRoute writeRoute;
        private final boolean closesBinding;
        private final boolean platformUserManage;
        private final PeriodBusinessScope periodParentScope;
        private final InitializationWriteScope initializationParentScope;
        private final ActionPurpose purpose;
        private final String tenant;
        private final int year;
        private final org.springframework.security.core.context.SecurityContext securityContext;
        private final java.util.concurrent.atomic.AtomicReference<ActionPhase> phase =
            new java.util.concurrent.atomic.AtomicReference<>(ActionPhase.IDLE);
        private volatile ActionSql claimedSql;
        private Map<String, Set<BusinessSqlOperation>> claimedAccess;
        private byte[] templateCode;
        private String tablePrefix;
        private Long tenantId;
        private Long fixedTargetUserId;
        private com.fms.auth.CurrentTenantEffectivePermissionsReader.ActionGrant actionGrant;
        private java.util.Map<Long, byte[]> platformRows = java.util.Map.of();
        private LockedTemplateRow platformSource;
        private boolean managementAuditSealed;
        private boolean printViewRequired;
        private boolean printBatchRequired;

        private ActionCore(RouteBinding binding, ActionPurpose purpose, String tenant, int year) {
            this(binding, purpose, tenant, year, true, null, false);
        }

        private ActionCore(RouteBinding binding, ActionPurpose purpose, String tenant, int year,
            boolean closesBinding, BusinessWriteRoute writeRoute) {
            this(binding, purpose, tenant, year, closesBinding, writeRoute, false);
        }

        private ActionCore(RouteBinding binding, ActionPurpose purpose, String tenant, int year,
            boolean closesBinding, BusinessWriteRoute writeRoute, boolean platformUserManage) {
            this(binding, purpose, tenant, year, closesBinding, writeRoute, platformUserManage, null);
        }

        private ActionCore(RouteBinding binding, ActionPurpose purpose, String tenant, int year,
            boolean closesBinding, BusinessWriteRoute writeRoute, boolean platformUserManage,
            PeriodBusinessScope periodParentScope) {
            this(binding, purpose, tenant, year, closesBinding, writeRoute, platformUserManage, periodParentScope, null);
        }

        private ActionCore(RouteBinding binding, ActionPurpose purpose, String tenant, int year,
            boolean closesBinding, BusinessWriteRoute writeRoute, boolean platformUserManage,
            PeriodBusinessScope periodParentScope, InitializationWriteScope initializationParentScope) {
            this.binding = binding;
            this.writeRoute = writeRoute;
            this.closesBinding = closesBinding;
            this.platformUserManage = platformUserManage;
            this.periodParentScope = periodParentScope;
            this.initializationParentScope = initializationParentScope;
            this.purpose = purpose;
            this.tenant = tenant;
            this.year = year;
            this.securityContext = SecurityContextHolder.getContext();
        }

        private void close() {
            phase.set(ActionPhase.CLOSED);
            if (closesBinding) binding.close();
            claimedSql = null;
            claimedAccess = null;
        }

        private TenantLifecycleFenceException fail() {
            close();
            return actionFailure();
        }

        private long actorUserId() {
            requireBound();
            return binding.principal.userId();
        }

        private void requireBound() {
            if (phase.get() == ActionPhase.CLOSED) throw fail();
            try {
                if (writeRoute == null) binding.requireBinding();
                else writeRoute.requireAccountingHomeWrite();
                if (SecurityContextHolder.getContext() != securityContext
                    || !binding.holder.isSynchronizedWithTransaction()) throw fail();
                if (purpose.writable()) {
                    ConnectionHolder writable = requireWritableTransaction(source);
                    if (writable != binding.holder || writable.getConnection() != binding.connection) throw fail();
                }
                if (periodParentScope != null) {
                    if (periodParentScope.core.binding != binding
                        || periodParentScope.core.writeRoute != writeRoute
                        || !tenant.equals(periodParentScope.getTenantCode())) throw fail();
                    periodParentScope.checkCurrentAction();
                }
                if (initializationParentScope != null) {
                    if (initializationParentScope.core.binding != binding
                        || initializationParentScope.core.writeRoute != writeRoute
                        || !tenant.equals(initializationParentScope.core.tenant())) throw fail();
                    initializationParentScope.revalidate();
                }
            } catch (RuntimeException | Error failure) {
                close();
                if (failure instanceof TenantLifecycleFenceException fence) throw fence;
                if (failure instanceof Error error) throw error;
                throw actionFailure();
            }
        }

        private void beginCheck(ActionPhase expected) {
            requireBound();
            if (managementAuditSealed) throw fail();
            if (!phase.compareAndSet(expected, ActionPhase.CHECKING)) throw fail();
        }

        private void publish(ActionPhase next) {
            requireBound();
            if (!phase.compareAndSet(ActionPhase.CHECKING, next)) throw fail();
        }

        private void readAndAuthorize() {
            requireBound();
            if (periodParentScope != null || initializationParentScope != null) {
                if (phase.get() != ActionPhase.CHECKING) throw fail();
                return;
            }
            if (platformUserManage) {
                JwtUserPrincipal principal = binding.principal;
                if ((purpose.userManageAction == null && purpose.systemSubjectPresetAction == null)
                    || principal.isCrossTenant()
                    || !"system".equalsIgnoreCase(principal.tenantCode())
                    || !"system".equalsIgnoreCase(principal.homeTenantCode())) throw fail();
                try {
                    managementAccess.requireSystem(purpose.permission);
                } catch (RuntimeException | Error failure) {
                    close();
                    throw failure;
                }
                requireBound();
                if (phase.get() != ActionPhase.CHECKING) throw fail();
                return;
            }
            com.fms.auth.CurrentTenantEffectivePermissionsReader.CurrentHomePermissions facts;
            try {
                if (printViewRequired) {
                    JwtUserPrincipal principal = binding.principal;
                    if ((purpose != ActionPurpose.PRINT_MANAGE && purpose != ActionPurpose.PRINT_COPY
                        && purpose != ActionPurpose.PRINT_USE && purpose != ActionPurpose.PRINT_CREATE)
                        || principal.isCrossTenant() || "system".equalsIgnoreCase(principal.homeTenantCode())
                        || !principal.homeTenantCode().equals(principal.tenantCode())
                        || !principal.homeTenantCode().equals(tenant) || printPermissionReader == null) throw fail();
                    requireBoundAuditSession(platformBusinessAuditSessions, source, binding.connection);
                    facts = printPermissionReader.readCurrentPrintHomePermissions(platformBusinessAuditSessions);
                } else {
                    facts = managementAccess.currentHomeFacts(tenant);
                }
            } catch (CurrentTenantMemberReader.MembershipRevokedException revoked) {
                requireBound();
                if (phase.get() != ActionPhase.CHECKING) throw fail();
                throw new BusinessException(401, "登录已失效，请重新登录", HttpStatus.UNAUTHORIZED);
            } catch (RuntimeException | Error failure) {
                requireBound();
                throw failure;
            }
            requireBound();
            if (phase.get() != ActionPhase.CHECKING || facts == null
                || !binding.principal.homeTenantCode().equals(facts.homeTenantCode())
                || !Long.valueOf(binding.principal.userId()).equals(facts.userId())) throw fail();
            var grant = facts.forAction(purpose.permission);
            if (grant.isEmpty() && purpose.alternativePermission != null) {
                grant = facts.forAction(purpose.alternativePermission);
            }
            if (grant.isEmpty()) {
                try {
                    managementAccess.denyCurrentHomeAction(tenant, purpose.permission);
                } finally {
                    close();
                }
                // deny是抛出契约；即使错误替身返回，也不允许继续发布状态或SQL。
                throw actionFailure();
            }
            if (printViewRequired && facts.forAction("print_template:view").isEmpty()) {
                try {
                    managementAccess.denyCurrentHomeAction(tenant, "print_template:view");
                } finally {
                    close();
                }
                throw actionFailure();
            }
            if (printBatchRequired && facts.forAction("print:batch").isEmpty()) {
                throw new BusinessException(3001, "无批量打印权限", HttpStatus.FORBIDDEN);
            }
            var allowedGrant = grant.orElseThrow();
            if ((purpose.subjectViewAction != null || purpose.subjectContentWriteAction != null)
                && allowedGrant.dataScope() != com.fms.role.DataScope.ALL) {
                close();
                throw new BusinessException(3001, "当前数据范围不允许访问该科目", HttpStatus.FORBIDDEN);
            }
            actionGrant = allowedGrant;
        }

        private void checkCurrentAction() {
            try {
                beginCheck(ActionPhase.IDLE);
                readAndAuthorize();
                publish(ActionPhase.IDLE);
            } catch (RuntimeException | Error failure) {
                close();
                throw failure;
            }
        }

        private void beforeSql() {
            try {
                beginCheck(ActionPhase.IDLE);
                readAndAuthorize();
                publish(ActionPhase.READY);
            } catch (RuntimeException | Error failure) {
                close();
                throw failure;
            }
        }

        private void claim(ActionSql sql) {
            requireBound();
            boolean allowed = switch (sql) {
                case ENTERPRISE -> purpose != ActionPurpose.SUBJECT_SUMMARY
                    && purpose.userManageAction != UserManageAction.TENANT_ADMIN_RESET_PASSWORD
                    && purpose.userManageAction != UserManageAction.EXPORT;
                case IDENTITY -> purpose.allowsIdentityTable("identity_tenant_member");
                case PLATFORM_LIST -> purpose == ActionPurpose.PRINT_VIEW;
                case PLATFORM_SOURCE -> purpose == ActionPurpose.PRINT_USE && platformSource != null;
                case PLATFORM_COPY -> purpose == ActionPurpose.PRINT_COPY && platformSource != null;
                case PLATFORM_CREATE_SOURCE -> purpose == ActionPurpose.PRINT_CREATE && platformSource != null;
                case SUMMARY -> purpose == ActionPurpose.SUBJECT_SUMMARY;
                case USER_CONFIGURATION -> purpose.userManageAction == UserManageAction.CREATE;
                case USER_ROLE_BINDING -> purpose.userManageAction == UserManageAction.CREATE
                    || purpose.userManageAction == UserManageAction.EDIT;
                case USER_CREDENTIAL_CREATE -> purpose.userManageAction == UserManageAction.CREATE;
                case USER_CREDENTIAL_RESET, USER_RESET_IDENTITY_PROOF_READ ->
                    purpose.userManageAction == UserManageAction.RESET_PASSWORD
                        || purpose.userManageAction == UserManageAction.TENANT_ADMIN_RESET_PASSWORD;
                case USER_TENANT_ADMIN_RESET_READ ->
                    purpose.userManageAction == UserManageAction.TENANT_ADMIN_RESET_PASSWORD;
                case USER_EXPORT -> purpose.userManageAction == UserManageAction.EXPORT;
                case USER_MEMBER_VIEW -> purpose.userManageAction == UserManageAction.VIEW;
                case USER_CREATE_OCCUPANCY -> purpose.userManageAction == UserManageAction.CREATE && !platformUserManage;
                case ROLE_LIST_MEMBER_COUNT -> purpose.roleManageAction == RoleManageAction.VIEW
                    && actionGrant != null && actionGrant.dataScope() == com.fms.role.DataScope.ALL;
                case USER_EDIT_AUDIT_STATE_READ -> purpose.userManageAction == UserManageAction.EDIT;
                case MANAGEMENT_AUDIT_APPEND, MANAGEMENT_AUDIT_IDENTITY_LOCK ->
                    (purpose.userManageAction != null && purpose.userManageAction.write)
                        || (purpose.roleManageAction != null && purpose.roleManageAction.write);
                case SUBJECT_CONTENT_WRITE -> purpose.subjectContentWriteAction != null;
                case SUBJECT_VERSION_MANAGE -> purpose.subjectVersionManageAction != null;
                case SUBJECT_INITIALIZATION -> purpose == ActionPurpose.SUBJECT_INITIALIZE;
                case SUBJECT_REFERENCE_READ -> purpose.allowsSubjectReferenceRead();
                case SUBJECT_PRESET_SOURCE -> purpose == ActionPurpose.SUBJECT_INITIALIZE
                    || purpose.subjectVersionManageAction == SubjectVersionManageAction.COPY;
                case SUBJECT_SYSTEM_PRESET -> purpose.systemSubjectPresetAction != null;
            };
            if (!allowed || phase.get() != ActionPhase.READY) throw fail();
            claimedSql = sql;
            if (!phase.compareAndSet(ActionPhase.READY, ActionPhase.CLAIMED)) throw fail();
        }

        private void claim(ActionSql sql, BusinessTableAccess... requested) {
            requireBound();
            boolean externalDocumentVoucherRead = purpose == ActionPurpose.EXTERNAL_DOCUMENT_VIEW
                || purpose == ActionPurpose.EXTERNAL_EXCEPTION_HANDLE;
            boolean subjectSql = sql == ActionSql.SUBJECT_CONTENT_WRITE && purpose.subjectContentWriteAction != null
                || sql == ActionSql.SUBJECT_VERSION_MANAGE && purpose.subjectVersionManageAction != null
                || sql == ActionSql.SUBJECT_INITIALIZATION && purpose == ActionPurpose.SUBJECT_INITIALIZE
                || sql == ActionSql.SUBJECT_REFERENCE_READ && purpose.allowsSubjectReferenceRead();
            boolean subjectPresetSource = sql == ActionSql.SUBJECT_PRESET_SOURCE
                && (purpose == ActionPurpose.SUBJECT_INITIALIZE
                    || purpose.subjectVersionManageAction == SubjectVersionManageAction.COPY);
            boolean systemSubjectPreset = sql == ActionSql.SUBJECT_SYSTEM_PRESET
                && purpose.systemSubjectPresetAction != null;
            if ((sql != ActionSql.ENTERPRISE && !subjectSql && !subjectPresetSource && !systemSubjectPreset)
                || (!externalDocumentVoucherRead && purpose.reportReadAction == null && !subjectSql
                    && !subjectPresetSource && !systemSubjectPreset)
                || phase.get() != ActionPhase.READY || requested == null || requested.length == 0) throw fail();
            var exactAccesses = new java.util.HashSet<BusinessTableAccess>();
            var operationsByTable = new java.util.LinkedHashMap<String, java.util.EnumSet<BusinessSqlOperation>>();
            for (BusinessTableAccess access : requested) {
                boolean allowed = access != null && (subjectPresetSource
                    ? Set.of("accounting_subject_version", "accounting_subject_year_version", "accounting_subject")
                        .contains(access.logicalTable()) && access.operation() == BusinessSqlOperation.SELECT
                    : systemSubjectPreset
                    ? purpose.allowsSystemSubjectPresetSql(access.logicalTable(), access.operation())
                    : subjectSql
                    ? (sql == ActionSql.SUBJECT_REFERENCE_READ
                        ? SUBJECT_REFERENCE_READ_TABLES.contains(access.logicalTable())
                            && access.operation() == BusinessSqlOperation.SELECT
                        : purpose.allowsSubjectSql(access.logicalTable(), access.operation()))
                    : externalDocumentVoucherRead
                    ? (purpose == ActionPurpose.EXTERNAL_EXCEPTION_HANDLE
                        ? EXTERNAL_VOUCHER_WRITE_SQL_ACCESS.getOrDefault(access.logicalTable(), Set.of())
                            .contains(access.operation())
                        : access.operation() == BusinessSqlOperation.SELECT
                            && EXTERNAL_DOCUMENT_VOUCHER_READ_TABLES.contains(access.logicalTable()))
                    : purpose.reportReadAction.allowsSql(access.logicalTable(), access.operation()));
                if (!allowed
                    || !exactAccesses.add(access)) throw fail();
                operationsByTable.computeIfAbsent(access.logicalTable(),
                    ignored -> java.util.EnumSet.noneOf(BusinessSqlOperation.class)).add(access.operation());
            }
            var exact = new java.util.LinkedHashMap<String, Set<BusinessSqlOperation>>();
            operationsByTable.forEach((table, operations) -> exact.put(table, Set.copyOf(operations)));
            claimedAccess = Map.copyOf(exact);
            claimedSql = sql;
            if (!phase.compareAndSet(ActionPhase.READY, ActionPhase.CLAIMED)) throw fail();
        }

        private void claimPrintVoucherRead(BusinessTableAccess... requested) {
            requireBound();
            if (purpose != ActionPurpose.PRINT_USE || phase.get() != ActionPhase.READY
                || requested == null || requested.length == 0) throw fail();
            var exact = new java.util.LinkedHashMap<String, Set<BusinessSqlOperation>>();
            for (BusinessTableAccess access : requested) {
                if (access == null || access.operation() != BusinessSqlOperation.SELECT
                    || !PrintUseScope.VOUCHER_TABLES.contains(access.logicalTable())
                    || exact.putIfAbsent(access.logicalTable(), Set.of(BusinessSqlOperation.SELECT)) != null) throw fail();
            }
            claim(ActionSql.ENTERPRISE);
            claimedAccess = Map.copyOf(exact);
        }

        private String printVoucherTable(BusinessTableAccess access) {
            if (purpose != ActionPurpose.PRINT_USE || access == null
                || access.operation() != BusinessSqlOperation.SELECT
                || !PrintUseScope.VOUCHER_TABLES.contains(access.logicalTable())
                || claimedAccess == null) throw fail();
            return table(ActionSql.ENTERPRISE, access.logicalTable(), access.operation());
        }

        private void claimUnspecified() {
            if (purpose.reportReadAction == null || purpose.reportReadAction.write
                || phase.get() != ActionPhase.READY) throw fail();
            var readAccess = purpose.reportReadAction.sqlAccess.entrySet().stream()
                .filter(entry -> entry.getValue().contains(BusinessSqlOperation.SELECT))
                .map(entry -> BusinessTableAccess.select(entry.getKey()))
                .toArray(BusinessTableAccess[]::new);
            claim(ActionSql.ENTERPRISE, readAccess);
        }

        private void requireClaim(ActionSql sql) {
            requireBound();
            if (phase.get() != ActionPhase.CLAIMED || claimedSql != sql) throw fail();
        }

        private void beginAfter(ActionSql sql) {
            requireClaim(sql);
            beginCheck(ActionPhase.CLAIMED);
            readAndAuthorize();
        }

        private void finishAfter() {
            claimedSql = null;
            claimedAccess = null;
            publish(ActionPhase.IDLE);
        }

        private void afterSql() {
            try {
                ActionSql sql = claimedSql;
                if (sql != ActionSql.ENTERPRISE && sql != ActionSql.IDENTITY && sql != ActionSql.SUMMARY
                    && sql != ActionSql.USER_CONFIGURATION && sql != ActionSql.USER_ROLE_BINDING
                    && sql != ActionSql.USER_CREDENTIAL_CREATE && sql != ActionSql.USER_CREDENTIAL_RESET
                    && sql != ActionSql.MANAGEMENT_AUDIT_APPEND
                    && sql != ActionSql.MANAGEMENT_AUDIT_IDENTITY_LOCK
                    && sql != ActionSql.USER_RESET_IDENTITY_PROOF_READ
                    && sql != ActionSql.USER_EDIT_AUDIT_STATE_READ
                    && sql != ActionSql.USER_TENANT_ADMIN_RESET_READ
                    && sql != ActionSql.USER_EXPORT
                    && sql != ActionSql.USER_MEMBER_VIEW
                    && sql != ActionSql.USER_CREATE_OCCUPANCY
                    && sql != ActionSql.ROLE_LIST_MEMBER_COUNT
                    && sql != ActionSql.SUBJECT_CONTENT_WRITE && sql != ActionSql.SUBJECT_VERSION_MANAGE
                    && sql != ActionSql.SUBJECT_INITIALIZATION && sql != ActionSql.SUBJECT_REFERENCE_READ
                    && sql != ActionSql.SUBJECT_PRESET_SOURCE && sql != ActionSql.SUBJECT_SYSTEM_PRESET) throw fail();
                var memberViewScope = sql == ActionSql.USER_MEMBER_VIEW ? dataScope() : null;
                beginAfter(sql);
                if (sql == ActionSql.ROLE_LIST_MEMBER_COUNT && (actionGrant == null
                    || actionGrant.dataScope() != com.fms.role.DataScope.ALL)) throw fail();
                if (memberViewScope != null && !platformUserManage && actionGrant.dataScope() != memberViewScope) {
                    throw fail();
                }
                finishAfter();
            } catch (RuntimeException | Error failure) {
                close();
                throw failure;
            }
        }

        private void afterPlatformList(List<LockedTemplateRow> actualRows) {
            try {
                beginAfter(ActionSql.PLATFORM_LIST);
                var actual = checkedPlatformRows(actualRows);
                if (actual.size() != platformRows.size()) throw fail();
                for (var entry : platformRows.entrySet()) {
                    if (!java.util.Arrays.equals(entry.getValue(), actual.get(entry.getKey()))) throw fail();
                }
                finishAfter();
            } catch (RuntimeException | Error failure) {
                close();
                throw failure;
            }
        }

        private void afterPlatformSource(ActionSql sql, LockedTemplateRow actualRow) {
            try {
                beginAfter(sql);
                byte[] code = checkedPlatformCode(actualRow);
                if (platformSource == null || !platformSource.id().equals(actualRow.id())
                    || !java.util.Arrays.equals(platformSource.templateCodeBytes(), code)) throw fail();
                finishAfter();
            } catch (RuntimeException | Error failure) {
                close();
                throw failure;
            }
        }

        private void requireObservation() {
            requireBound();
            ActionPhase current = phase.get();
            if (current != ActionPhase.IDLE && current != ActionPhase.CLAIMED) throw fail();
        }

        private String tenant() {
            requireObservation();
            return tenant;
        }

        private Long tenantId() {
            requireObservation();
            if (tenantId == null || tenantId <= 0) throw fail();
            return tenantId;
        }

        private Long userId() {
            requireObservation();
            if (binding.principal.userId() <= 0) throw fail();
            return binding.principal.userId();
        }

        private Long fixedTargetUserId() {
            requireObservation();
            if (purpose.userManageAction != UserManageAction.TENANT_ADMIN_RESET_PASSWORD
                || fixedTargetUserId == null || fixedTargetUserId <= 0) throw fail();
            return fixedTargetUserId;
        }

        private void requireFixedTargetUserId(long userId) {
            requireBound();
            if (purpose.userManageAction == UserManageAction.TENANT_ADMIN_RESET_PASSWORD) {
                if (!Set.of(ActionSql.USER_RESET_IDENTITY_PROOF_READ, ActionSql.USER_CREDENTIAL_RESET,
                        ActionSql.USER_TENANT_ADMIN_RESET_READ).contains(claimedSql)
                    || fixedTargetUserId == null || fixedTargetUserId != userId) throw fail();
            } else if (fixedTargetUserId != null) {
                throw fail();
            }
        }

        private com.fms.role.DataScope dataScope() {
            requireObservation();
            if (platformUserManage) {
                if (purpose.userManageAction != UserManageAction.VIEW) throw fail();
                return com.fms.role.DataScope.ALL;
            }
            if (actionGrant == null || (purpose.userManageAction != null
                && purpose.userManageAction != UserManageAction.VIEW
                && purpose.userManageAction != UserManageAction.EXPORT
                && purpose.userManageAction != UserManageAction.EDIT
                && purpose.userManageAction != UserManageAction.STATUS
                && purpose.userManageAction != UserManageAction.DELETE)) throw fail();
            return actionGrant.dataScope();
        }

        private void requireAnyAllRoleUpdate() {
            requireObservation();
            if (purpose.roleManageAction != RoleManageAction.UPDATE) throw fail();
            var facts = managementAccess.currentHomeFacts(tenant);
            requireBound();
            if (facts == null || !binding.principal.homeTenantCode().equals(facts.homeTenantCode())
                || !Long.valueOf(binding.principal.userId()).equals(facts.userId())) throw fail();
            boolean allowed = facts.forAction("role:edit").map(grant -> grant.dataScope() == com.fms.role.DataScope.ALL).orElse(false)
                || facts.forAction("role:config").map(grant -> grant.dataScope() == com.fms.role.DataScope.ALL).orElse(false);
            if (!allowed) throw fail();
        }
        private void requireCurrentPermission(String permission) {
            requireObservation();
            if (purpose.roleManageAction == null
                || (!"role:edit".equals(permission) && !"role:config".equals(permission))) throw fail();
            var facts = managementAccess.currentHomeFacts(tenant);
            requireBound();
            if (facts == null || !binding.principal.homeTenantCode().equals(facts.homeTenantCode())
                || !Long.valueOf(binding.principal.userId()).equals(facts.userId())) throw fail();
            var grant = facts.forAction(permission);
            if (grant.isEmpty()) {
                try { managementAccess.denyCurrentHomeAction(tenant, permission); }
                finally { close(); }
                throw actionFailure();
            }
            actionGrant = grant.orElseThrow();
        }

        private String table(ActionSql sql, String suffix) {
            return table(sql, suffix, BusinessSqlOperation.SELECT);
        }

        private String subjectPresetSourceTable(String logicalName) {
            requireClaim(ActionSql.SUBJECT_PRESET_SOURCE);
            if (!(purpose == ActionPurpose.SUBJECT_INITIALIZE
                    || purpose.subjectVersionManageAction == SubjectVersionManageAction.COPY)
                || !Set.of("accounting_subject_version", "accounting_subject_year_version",
                    "accounting_subject").contains(logicalName)
                || claimedAccess == null
                || !claimedAccess.getOrDefault(logicalName, Set.of()).contains(BusinessSqlOperation.SELECT)) {
                throw fail();
            }
            return switch (logicalName) {
                case "accounting_subject" -> "system_accounting_subject_template";
                case "accounting_subject_version", "accounting_subject_year_version" ->
                    "platform_system_subject_version";
                default -> throw fail();
            };
        }

        private String table(ActionSql sql, String suffix, BusinessSqlOperation operation) {
            requireClaim(sql);
            if (sql == ActionSql.SUBJECT_SYSTEM_PRESET) {
                if (!purpose.allowsSystemSubjectPresetSql(suffix, operation) || claimedAccess == null
                    || !claimedAccess.getOrDefault(suffix, Set.of()).contains(operation)) throw fail();
                return switch (suffix) {
                    case "system_accounting_subject_template", "platform_system_subject_version",
                        "platform_system_subject_change" -> suffix;
                    default -> throw fail();
                };
            }
            boolean allowed = switch (sql) {
                case USER_CONFIGURATION ->
                    purpose.userManageAction == UserManageAction.CREATE && "tenant_config".equals(suffix);
                case USER_ROLE_BINDING ->
                    (purpose.userManageAction == UserManageAction.CREATE
                        || purpose.userManageAction == UserManageAction.EDIT) && "role".equals(suffix);
                case USER_TENANT_ADMIN_RESET_READ ->
                    purpose.userManageAction == UserManageAction.TENANT_ADMIN_RESET_PASSWORD
                        && operation == BusinessSqlOperation.SELECT
                        && ("user".equals(suffix) || "role".equals(suffix));
                case USER_EXPORT -> purpose.userManageAction == UserManageAction.EXPORT
                    && ("user_export".equals(suffix) || (operation == BusinessSqlOperation.SELECT && "user".equals(suffix)));
                case USER_MEMBER_VIEW -> purpose.userManageAction == UserManageAction.VIEW
                    && operation == BusinessSqlOperation.SELECT && "user".equals(suffix);
                case ROLE_LIST_MEMBER_COUNT -> purpose.roleManageAction == RoleManageAction.VIEW
                    && operation == BusinessSqlOperation.SELECT && ("role".equals(suffix) || "user".equals(suffix));
                case USER_CREATE_OCCUPANCY -> purpose.userManageAction == UserManageAction.CREATE
                    && operation == BusinessSqlOperation.SELECT && "user".equals(suffix);
                case MANAGEMENT_AUDIT_APPEND ->
                    ((purpose.userManageAction != null && purpose.userManageAction.write)
                        || (purpose.roleManageAction != null && purpose.roleManageAction.write))
                        && "audit_event".equals(suffix);
                case MANAGEMENT_AUDIT_IDENTITY_LOCK ->
                    ((purpose.userManageAction != null && purpose.userManageAction.write)
                        || (purpose.roleManageAction != null && purpose.roleManageAction.write))
                        && operation == BusinessSqlOperation.SELECT && "audit_identity_guard".equals(suffix);
                case SUBJECT_REFERENCE_READ -> SUBJECT_REFERENCE_READ_TABLES.contains(suffix)
                    && operation == BusinessSqlOperation.SELECT;
                default -> purpose.allowsEnterpriseTable(suffix);
            };
            if (tablePrefix == null || !allowed
                || (claimedAccess != null && !claimedAccess.getOrDefault(suffix, Set.of()).contains(operation))) {
                throw fail();
            }
            return tablePrefix + "_" + suffix;
        }

        private String platformTable(ActionSql sql, String table) {
            return platformTable(sql, table, BusinessSqlOperation.SELECT);
        }

        private String platformTable(ActionSql sql, String table, BusinessSqlOperation operation) {
            requireClaim(sql);
            if (purpose.reportReadAction == null || !purpose.reportReadAction.allowsSql(table, operation)
                || !java.util.Set.of("platform_system_report_template", "platform_system_report_template_line",
                    "platform_system_report_template_version").contains(table)
                || (claimedAccess != null && !claimedAccess.getOrDefault(table, Set.of()).contains(operation))) {
                throw fail();
            }
            return table;
        }

        private String identityTable(ActionSql sql, String table) {
            requireClaim(sql);
            boolean allowed = switch (sql) {
                case USER_RESET_IDENTITY_PROOF_READ -> purpose.userManageAction == UserManageAction.RESET_PASSWORD
                    && Set.of("identity_tenant_member", "platform_identity_profile").contains(table)
                    || purpose.userManageAction == UserManageAction.TENANT_ADMIN_RESET_PASSWORD
                    && Set.of("identity_tenant_member", "platform_identity_profile").contains(table);
                case USER_EDIT_AUDIT_STATE_READ -> purpose.userManageAction == UserManageAction.EDIT
                    && Set.of("platform_identity_user", "identity_tenant_member").contains(table);
                case USER_EXPORT -> purpose.userManageAction == UserManageAction.EXPORT
                    && "identity_tenant_member".equals(table);
                case USER_MEMBER_VIEW -> purpose.userManageAction == UserManageAction.VIEW
                    && Set.of("identity_tenant_member", "platform_identity_user").contains(table);
                case ROLE_LIST_MEMBER_COUNT -> purpose.roleManageAction == RoleManageAction.VIEW
                    && Set.of("identity_tenant_member", "platform_identity_user").contains(table);
                case USER_CREATE_OCCUPANCY -> purpose.userManageAction == UserManageAction.CREATE
                    && Set.of("identity_tenant_member", "platform_identity_user").contains(table);
                default -> purpose.allowsIdentityTable(table);
            };
            if (!allowed) throw fail();
            return table;
        }

        private int year() {
            requireBound();
            return year;
        }

        private byte[] templateCode() {
            requireBound();
            if (purpose != ActionPurpose.PRINT_USE || phase.get() != ActionPhase.CLAIMED
                || (claimedSql != ActionSql.ENTERPRISE && claimedSql != ActionSql.PLATFORM_SOURCE)) throw fail();
            return templateCode.clone();
        }

        private LockedTemplateRow platformSource(boolean copy) {
            requireObservation();
            if (copy ? purpose != ActionPurpose.PRINT_COPY : purpose != ActionPurpose.PRINT_USE) throw fail();
            if (phase.get() == ActionPhase.CLAIMED
                && claimedSql != (copy ? ActionSql.PLATFORM_COPY : ActionSql.PLATFORM_SOURCE)) throw fail();
            return platformSource;
        }

        private LockedTemplateRow platformCreateSource() {
            requireObservation();
            if (purpose != ActionPurpose.PRINT_CREATE || platformSource == null
                || (phase.get() == ActionPhase.CLAIMED && claimedSql != ActionSql.PLATFORM_CREATE_SOURCE)) throw fail();
            return platformSource;
        }
    }

    private final class AccountingActionCore {
        private final Route route;
        private final BusinessWriteRoute writeRoute;
        private final ExternalAccountingBinding externalBinding;
        private final ScheduledTaskScope scheduledScope;
        private final ExternalVoucherWriteScope voucherParent;
        private final AccountingBusinessAction action;
        private final int year;
        private final AccountingSql purpose;
        private final String requiredExternalScope;
        private final org.springframework.security.core.context.SecurityContext securityContext;
        private final java.util.concurrent.atomic.AtomicReference<ActionPhase> phase =
            new java.util.concurrent.atomic.AtomicReference<>(ActionPhase.IDLE);
        private AccountingSql claimedSql;

        private void requireCashFlowCatalog(String logicalTable) {
            requireBound();
            boolean entryRead = purpose == AccountingSql.BUSINESS_READ && externalBinding == null
                && (action == AccountingBusinessAction.VOUCHER_CREATE || action == AccountingBusinessAction.VOUCHER_EDIT);
            boolean externalEntryRead = purpose == AccountingSql.VOUCHER_VALIDATION_READ && voucherParent != null;
            // 首次迁移编辑仅复用现金流项目字典读取，仍须有本企排他写路由和期初维护资格。
            boolean migrationRead = purpose == AccountingSql.BUSINESS_READ && writeRoute != null
                && externalBinding == null && action == AccountingBusinessAction.BALANCE_MANAGE;
            if (logicalTable == null || !CASH_FLOW_TABLES.contains(logicalTable)
                || (!entryRead && !externalEntryRead && !migrationRead)) throw fail();
        }

        private AccountingActionCore(BusinessWriteRoute route, AccountingBusinessAction action,
            int year, AccountingSql purpose) {
            this(java.util.Objects.requireNonNull(route).route, route, action, year, purpose);
        }

        private AccountingActionCore(Route route, AccountingBusinessAction action,
            int year, AccountingSql purpose) {
            this(route, null, action, year, purpose);
        }

        private AccountingActionCore(Route route, BusinessWriteRoute writeRoute,
            AccountingBusinessAction action, int year, AccountingSql purpose) {
            this.route = java.util.Objects.requireNonNull(route);
            this.writeRoute = writeRoute;
            this.externalBinding = null;
            this.scheduledScope = null;
            this.voucherParent = null;
            this.action = java.util.Objects.requireNonNull(action);
            this.year = year;
            this.purpose = purpose;
            this.requiredExternalScope = null;
            this.securityContext = SecurityContextHolder.getContext();
        }

        private AccountingActionCore(ExternalAccountingBinding binding, int year, AccountingSql purpose) {
            this(binding, year, purpose, null);
        }

        private AccountingActionCore(ExternalAccountingBinding binding, int year, AccountingSql purpose,
            String requiredExternalScope) {
            this.route = null;
            this.writeRoute = null;
            this.externalBinding = java.util.Objects.requireNonNull(binding);
            this.scheduledScope = null;
            this.voucherParent = null;
            this.action = null;
            this.year = year;
            this.purpose = purpose;
            this.requiredExternalScope = requiredExternalScope;
            this.securityContext = SecurityContextHolder.getContext();
        }

        private AccountingActionCore(ScheduledTaskScope scheduledScope, AccountingBusinessAction action,
            int year, AccountingSql purpose) {
            if (scheduledScope == null || action != AccountingBusinessAction.VOUCHER_CREATE
                || year < 1 || year != scheduledScope.getPeriod().getYear()
                || (purpose != AccountingSql.YEAR_LOOKUP && purpose != AccountingSql.BUSINESS_READ
                    && purpose != AccountingSql.BUSINESS_WRITE)) {
                throw actionFailure();
            }
            this.route = null;
            this.writeRoute = null;
            this.externalBinding = null;
            this.scheduledScope = scheduledScope;
            this.voucherParent = null;
            this.action = action;
            this.year = year;
            this.purpose = purpose;
            this.requiredExternalScope = null;
            this.securityContext = SecurityContextHolder.getContext();
            scheduledScope.checkCurrentAction();
        }

        private AccountingActionCore(ExternalVoucherWriteScope parent, int year, AccountingSql purpose) {
            if (parent == null || year < 1 || (purpose != AccountingSql.YEAR_LOOKUP
                && purpose != AccountingSql.VOUCHER_VALIDATION_READ
                && purpose != AccountingSql.EXTERNAL_PERIOD_READ)) throw actionFailure();
            this.route = null;
            this.writeRoute = null;
            this.externalBinding = null;
            this.scheduledScope = null;
            this.voucherParent = parent;
            this.action = null;
            this.year = year;
            this.purpose = purpose;
            this.requiredExternalScope = null;
            this.securityContext = SecurityContextHolder.getContext();
            parent.requireAuxiliaryValueReadParent();
        }

        private void close() {
            phase.set(ActionPhase.CLOSED);
            claimedSql = null;
        }

        private TenantLifecycleFenceException fail() {
            close();
            return actionFailure();
        }

        private void requireBound() {
            if (phase.get() == ActionPhase.CLOSED) throw fail();
            try {
                if (voucherParent != null) voucherParent.requireAuxiliaryValueReadParent();
                else if (scheduledScope != null) scheduledScope.checkCurrentAction();
                else if (externalBinding != null) externalBinding.requireBinding();
                else if (writeRoute == null) route.requireAccountingHomeRead();
                else writeRoute.requireAccountingHomeWrite();
                if (SecurityContextHolder.getContext() != securityContext) throw fail();
            } catch (RuntimeException | Error failure) {
                close();
                if (failure instanceof TenantLifecycleFenceException fence) throw fence;
                if (failure instanceof Error error) throw error;
                throw actionFailure();
            }
        }

        private void beginCheck(ActionPhase expected) {
            requireBound();
            if (!phase.compareAndSet(expected, ActionPhase.CHECKING)) throw fail();
        }

        private void publish(ActionPhase next) {
            requireBound();
            if (!phase.compareAndSet(ActionPhase.CHECKING, next)) throw fail();
        }

        private void readAndAuthorize() {
            requireBound();
            if (voucherParent != null) {
                if (phase.get() != ActionPhase.CHECKING) throw fail();
                return;
            }
            if (scheduledScope != null) {
                if (phase.get() != ActionPhase.CHECKING || action != AccountingBusinessAction.VOUCHER_CREATE
                    || year != scheduledScope.getPeriod().getYear()) throw fail();
                return;
            }
            if (externalBinding != null) {
                boolean authorized = requiredExternalScope == null
                    ? externalBinding.principal.allowQuery()
                    : hasExternalCredentialScope(externalBinding.principal, requiredExternalScope);
                if (phase.get() != ActionPhase.CHECKING || !authorized) throw fail();
                return;
            }
            com.fms.auth.CurrentTenantEffectivePermissionsReader.CurrentHomePermissions facts;
            String tenant = route.getTenantCode();
            try {
                facts = managementAccess.currentHomeFacts(tenant);
            } catch (CurrentTenantMemberReader.MembershipRevokedException revoked) {
                requireBound();
                if (phase.get() != ActionPhase.CHECKING) throw fail();
                throw new BusinessException(401, "登录已失效，请重新登录", HttpStatus.UNAUTHORIZED);
            } catch (RuntimeException | Error failure) {
                requireBound();
                throw failure;
            }
            requireBound();
            JwtUserPrincipal principal = route.principal;
            if (phase.get() != ActionPhase.CHECKING || facts == null
                || !principal.homeTenantCode().equals(facts.homeTenantCode())
                || !Long.valueOf(principal.userId()).equals(facts.userId())) throw fail();
            if (facts.forAction(action.permission).isEmpty()) {
                try {
                    managementAccess.denyCurrentHomeAction(tenant, action.permission);
                } finally {
                    close();
                }
                throw actionFailure();
            }
            if (action == AccountingBusinessAction.CARRY_FORWARD_FACTS
                && (facts.forAction("period:view").filter(grant -> grant.dataScope() == com.fms.role.DataScope.ALL).isEmpty()
                    || facts.forAction(action.permission).filter(grant -> grant.dataScope() == com.fms.role.DataScope.ALL).isEmpty())) {
                throw new BusinessException(403101, "期末结转需要核实全企业账簿来源", HttpStatus.FORBIDDEN);
            }
        }

        private void checkCurrentAction() {
            try {
                beginCheck(ActionPhase.IDLE);
                readAndAuthorize();
                publish(ActionPhase.IDLE);
            } catch (RuntimeException | Error failure) {
                close();
                throw failure;
            }
        }

        private void beforeSql() {
            try {
                beginCheck(ActionPhase.IDLE);
                readAndAuthorize();
                publish(ActionPhase.READY);
            } catch (RuntimeException | Error failure) {
                close();
                throw failure;
            }
        }

        private void claim(AccountingSql sql) {
            requireBound();
            if (sql != purpose || phase.get() != ActionPhase.READY) throw fail();
            claimedSql = sql;
            if (!phase.compareAndSet(ActionPhase.READY, ActionPhase.CLAIMED)) throw fail();
        }

        private void requireClaim(AccountingSql sql) {
            requireBound();
            if (phase.get() != ActionPhase.CLAIMED || claimedSql != sql) throw fail();
        }

        private void afterSql() {
            try {
                requireClaim(purpose);
                beginCheck(ActionPhase.CLAIMED);
                readAndAuthorize();
                claimedSql = null;
                publish(ActionPhase.IDLE);
            } catch (RuntimeException | Error failure) {
                close();
                throw failure;
            }
        }

        private String table(AccountingSql sql, String logicalName) {
            requireClaim(sql);
            boolean allowed = switch (sql) {
                case LEDGER_PERIOD_LOOKUP -> route != null && writeRoute == null && externalBinding == null
                    && scheduledScope == null && voucherParent == null && "accounting_period".equals(logicalName);
                case YEAR_LOOKUP -> externalBinding != null || voucherParent != null
                    ? java.util.Set.of("accounting_subject_year_version", "accounting_subject_version").contains(logicalName)
                    : action.allowsYearTable(logicalName);
                case BUSINESS_READ -> externalBinding != null
                    ? java.util.Set.of("accounting_subject", "accounting_period", "accounting_period_enabled",
                        "accounting_subject_version", "accounting_subject_year_version", "initial_balance",
                        "initial_balance_detail", "initial_balance_combo", "initial_balance_combo_value",
                        "initial_balance_year_state", "auxiliary_type", "auxiliary_value",
                        "voucher", "voucher_entry", "voucher_entry_auxiliary", "voucher_entry_source_line")
                        .contains(logicalName)
                    : action.allowsReadTable(logicalName);
                case BUSINESS_WRITE -> externalBinding == null
                    ? action.allowsWriteTable(logicalName)
                    : "DOCUMENT_WRITE".equals(requiredExternalScope)
                        && EXTERNAL_VOUCHER_WRITE_SQL_ACCESS.containsKey(logicalName);
                case VOUCHER_VALIDATION_READ -> voucherParent != null
                    && java.util.Set.of("accounting_subject", "accounting_subject_version",
                        "accounting_subject_year_version", "auxiliary_type", "auxiliary_value", "auxiliary_rule")
                        .contains(logicalName);
                case EXTERNAL_PERIOD_READ -> voucherParent != null
                    && java.util.Set.of("accounting_period", "accounting_period_enabled").contains(logicalName);
            };
            if (!allowed) throw fail();
            return tenant().toLowerCase(Locale.ROOT) + "_" + logicalName;
        }

        private String tenant() {
            requireBound();
            if (voucherParent != null) return voucherParent.getTenantCode();
            if (scheduledScope != null) return scheduledScope.getTenantCode();
            return externalBinding == null ? route.getTenantCode() : externalBinding.principal.tenantCode();
        }

        private int year() {
            requireBound();
            return year;
        }
    }

    public static final class PrintViewScope implements AutoCloseable {
        private final ActionCore core;
        private PrintViewScope(ActionCore core) { this.core = core; }
        public void checkCurrentAction() { core.checkCurrentAction(); }
        public void beforeSql() { core.beforeSql(); }
        public void afterSql() { core.afterSql(); }
        public String getTenantCode() { return core.tenant(); }
        @Override public void close() { core.close(); }
        public String getEnterprisePrintTemplateTable() { return core.table(ActionSql.ENTERPRISE, "print_template"); }
        public String getEnterprisePrintTemplateVersionTable() { return core.table(ActionSql.ENTERPRISE, "print_template_version"); }
        public Long getTenantId() { return core.tenantId(); }
        public static PrintViewScope requireForSql(PrintViewScope scope) {
            if (scope == null) throw actionFailure();
            scope.core.claim(ActionSql.ENTERPRISE);
            return scope;
        }
        public static PrintViewScope requireForPlatformListSql(PrintViewScope scope) {
            if (scope == null) throw actionFailure();
            scope.core.claim(ActionSql.PLATFORM_LIST);
            return scope;
        }
        public void afterPlatformListSql(List<LockedTemplateRow> actualRows) { core.afterPlatformList(actualRows); }
    }

    public static final class PrintUseScope implements AutoCloseable {
        private static final Set<String> VOUCHER_TABLES = Set.of(
            "voucher", "voucher_entry", "voucher_entry_auxiliary", "voucher_entry_source_line",
            "business_number_reservation");
        private final ActionCore core;
        private PrintUseScope(ActionCore core) { this.core = core; }
        public void checkCurrentAction() { core.checkCurrentAction(); }
        public void beforeSql() { core.beforeSql(); }
        public void afterSql() { core.afterSql(); }
        public String getTenantCode() { return core.tenant(); }
        public Long getTenantId() { return core.tenantId(); }
        public void requireBatch() {
            core.requireBound();
            core.printBatchRequired = true;
            core.checkCurrentAction();
        }
        @Override public void close() { core.close(); }
        public String getEnterprisePrintTemplateTable() { return core.table(ActionSql.ENTERPRISE, "print_template"); }
        public String getEnterprisePrintTemplateVersionTable() { return core.table(ActionSql.ENTERPRISE, "print_template_version"); }
        public String getTable(BusinessTableAccess access) { return core.printVoucherTable(access); }
        public static PrintUseScope requireForVoucherSql(PrintUseScope scope, BusinessTableAccess... access) {
            if (scope == null) throw actionFailure();
            scope.core.claimPrintVoucherRead(access);
            return scope;
        }
        public static PrintUseScope requireForSql(PrintUseScope scope) {
            if (scope == null) throw actionFailure();
            scope.core.claim(ActionSql.ENTERPRISE);
            return scope;
        }
        public byte[] getTemplateCodeBytes() { return core.templateCode(); }
        public LockedTemplateRow getLockedPlatformSource() { return core.platformSource(false); }
        public static PrintUseScope requireForPlatformSourceSql(PrintUseScope scope) {
            if (scope == null) throw actionFailure();
            scope.core.claim(ActionSql.PLATFORM_SOURCE);
            return scope;
        }
        public void afterPlatformSourceSql(LockedTemplateRow actualRow) {
            core.afterPlatformSource(ActionSql.PLATFORM_SOURCE, actualRow);
        }
    }

    public static final class PrintManageScope implements AutoCloseable {
        public enum WriteKind { INSERT, CREATE, VERSION, POINT_VERSION, EDIT, ENABLE, DISABLE, SET_DEFAULT, CLEAR_DEFAULT }
        public record WriteReceipt(WriteKind kind, String templateCode) { }
        private enum AuditPhase { NONE, REQUIRED, ALLOCATING, FROZEN, LOCKED, APPENDING, SUCCEEDED }

        private final ActionCore core;
        private final org.mybatis.spring.SqlSessionTemplate sessions;
        private final TenantLifecycleFenceRepository fences;
        private final List<WriteReceipt> writes = new java.util.ArrayList<>();
        private AuditPhase auditPhase = AuditPhase.NONE;
        private WriteReceipt pending;
        private boolean writeClaimed, auditValid = true, allocationClaimed, identityClaimed;
        private org.springframework.security.core.Authentication authentication;
        private org.springframework.web.context.request.RequestAttributes requestAttributes;
        private String clientIp;
        private com.fms.audit.TenantAuditEventRow auditRow;
        private com.fms.printtemplate.PrintTemplateService.PrintAuditIntent auditIntent;
        private AuditSourceColumns auditSourceColumns;

        private PrintManageScope(ActionCore core, org.mybatis.spring.SqlSessionTemplate sessions,
            TenantLifecycleFenceRepository fences) {
            this.core = core;
            this.sessions = sessions;
            this.fences = fences;
        }
        public void checkCurrentAction() {
            if (auditPhase == AuditPhase.FROZEN || auditPhase == AuditPhase.LOCKED
                || auditPhase == AuditPhase.APPENDING || auditPhase == AuditPhase.SUCCEEDED) throw fail();
            core.checkCurrentAction();
        }
        public void beforeSql() {
            if (auditPhase != AuditPhase.NONE && auditPhase != AuditPhase.REQUIRED || pending != null) throw fail();
            core.beforeSql();
        }
        public void afterSql() { core.afterSql(); }
        public String getTenantCode() { return core.tenant(); }
        public Long getTenantId() { return core.tenantId(); }
        public long getActorUserId() {
            core.requireObservation();
            return core.binding.principal.userId();
        }
        @Override public void close() { core.close(); }
        public String getEnterprisePrintTemplateTable() {
            if (pending != null) throw fail();
            return core.table(ActionSql.ENTERPRISE, "print_template");
        }
        public String getEnterprisePrintTemplateVersionTable() {
            if (pending != null) throw fail();
            return core.table(ActionSql.ENTERPRISE, "print_template_version");
        }
        public String getEnterprisePrintTemplateWriteTable() {
            if (pending == null || pending.kind() == WriteKind.VERSION || !writeClaimed
                || auditPhase != AuditPhase.REQUIRED) throw fail();
            return core.table(ActionSql.ENTERPRISE, "print_template");
        }
        public String getEnterprisePrintTemplateVersionWriteTable() {
            if (pending == null || pending.kind() != WriteKind.VERSION || !writeClaimed
                || auditPhase != AuditPhase.REQUIRED) throw fail();
            return core.table(ActionSql.ENTERPRISE, "print_template_version");
        }
        public static PrintManageScope requireForSql(PrintManageScope scope) {
            if (scope == null) throw actionFailure();
            if (scope.pending != null) throw scope.fail();
            scope.core.claim(ActionSql.ENTERPRISE);
            return scope;
        }
        public LockedTemplateRow getLockedPlatformCopySource() { return core.platformSource(true); }
        public static PrintManageScope requireForPlatformCopySql(PrintManageScope scope) {
            if (scope == null) throw actionFailure();
            scope.core.claim(ActionSql.PLATFORM_COPY);
            return scope;
        }
        public void afterPlatformCopySql(LockedTemplateRow actualRow) {
            core.afterPlatformSource(ActionSql.PLATFORM_COPY, actualRow);
        }
        public LockedTemplateRow getLockedCreateSystemSource() { return core.platformCreateSource(); }
        public static PrintManageScope requireForPlatformCreateSourceSql(PrintManageScope scope) {
            if (scope == null) throw actionFailure();
            scope.core.claim(ActionSql.PLATFORM_CREATE_SOURCE);
            return scope;
        }
        public void afterPlatformCreateSourceSql(LockedTemplateRow actualRow) {
            core.afterPlatformSource(ActionSql.PLATFORM_CREATE_SOURCE, actualRow);
        }
        public void requireWritePermissions() {
            if (auditPhase != AuditPhase.NONE || pending != null
                || (core.purpose != ActionPurpose.PRINT_MANAGE && core.purpose != ActionPurpose.PRINT_COPY
                    && core.purpose != ActionPurpose.PRINT_CREATE)) throw fail();
            core.printViewRequired = true;
            core.checkCurrentAction();
        }
        public void requireSourceSession(org.mybatis.spring.SqlSessionTemplate expected) {
            core.requireBound();
            if (sessions == null || sessions != expected || fences == null
                || fences.lockDataSource() != core.binding.source
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly()
                || !Integer.valueOf(TransactionDefinition.ISOLATION_READ_COMMITTED)
                    .equals(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel())
                || sessions.getExecutorType() != org.apache.ibatis.session.ExecutorType.SIMPLE) throw fail();
            var environment = sessions.getSqlSessionFactory().getConfiguration().getEnvironment();
            if (environment == null || environment.getDataSource() != core.binding.source
                || !(environment.getTransactionFactory() instanceof org.mybatis.spring.transaction.SpringManagedTransactionFactory)
                || sessions.getConnection() != core.binding.connection) throw fail();
        }
        public void requireSuccessfulAudit() {
            if (auditPhase != AuditPhase.NONE || pending != null || !core.printViewRequired) throw fail();
            core.checkCurrentAction();
            requireSourceSession(sessions);
            if (!Integer.valueOf(TransactionDefinition.ISOLATION_READ_COMMITTED)
                    .equals(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel())
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly()
                || !(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes request)
                || request.getRequest() == null || request.getRequest().getRemoteAddr() == null
                || request.getRequest().getRemoteAddr().isBlank()) throw fail();
            authentication = core.securityContext.getAuthentication();
            requestAttributes = request;
            clientIp = request.getRequest().getRemoteAddr();
            auditPhase = AuditPhase.REQUIRED;
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                private boolean active = true;
                @Override public void suspend() { active = false; }
                @Override public void beforeCommit(boolean readOnly) {
                    var binding = core.binding;
                    if (readOnly || !active || !auditValid || auditPhase != AuditPhase.SUCCEEDED
                        || Thread.currentThread() != binding.owner
                        || !TransactionSynchronizationManager.isActualTransactionActive()
                        || !TransactionSynchronizationManager.isSynchronizationActive()
                        || TransactionSynchronizationManager.isCurrentTransactionReadOnly()
                        || !Integer.valueOf(TransactionDefinition.ISOLATION_READ_COMMITTED)
                            .equals(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel())
                        || TransactionSynchronizationManager.getResource(binding.source) != binding.holder
                        || !binding.holder.isSynchronizedWithTransaction()
                        || binding.holder.getConnection() != binding.connection
                        || SecurityContextHolder.getContext() != core.securityContext
                        || core.securityContext.getAuthentication() != authentication
                        || RequestContextHolder.getRequestAttributes() != requestAttributes
                        || !(requestAttributes instanceof ServletRequestAttributes servlet)
                        || servlet.getRequest() == null || !clientIp.equals(servlet.getRequest().getRemoteAddr())
                        || TransactionSynchronizationManager.getSynchronizations().stream().noneMatch(item -> item == this)
                        || TransactionSynchronizationManager.getSynchronizations().stream().noneMatch(item -> item == binding)) {
                        throw actionFailure();
                    }
                }
            });
        }
        public void beforeWrite(WriteKind kind, String code) {
            if (auditPhase != AuditPhase.REQUIRED || pending != null || kind == null || code == null || code.isBlank()) throw fail();
            boolean allowed = switch (core.purpose) {
                case PRINT_COPY -> kind == WriteKind.INSERT;
                case PRINT_CREATE -> kind == WriteKind.CREATE || kind == WriteKind.VERSION || kind == WriteKind.POINT_VERSION;
                case PRINT_MANAGE -> kind != WriteKind.INSERT && kind != WriteKind.CREATE;
                default -> false;
            };
            if (!allowed) throw fail();
            requireAuditBinding();
            pending = new WriteReceipt(kind, code);
            writeClaimed = false;
            try { core.beforeSql(); }
            catch (RuntimeException | Error failure) { auditValid = false; throw failure; }
        }
        public static PrintManageScope requireForWrite(PrintManageScope scope) {
            if (scope == null) throw actionFailure();
            if (scope.auditPhase != AuditPhase.REQUIRED || scope.pending == null || scope.writeClaimed) throw scope.fail();
            scope.core.claim(ActionSql.ENTERPRISE);
            scope.writeClaimed = true;
            return scope;
        }
        public void afterWrite(int affected) {
            if (pending == null || !writeClaimed || affected != 1) throw fail();
            try {
                core.afterSql();
                writes.add(pending);
                pending = null;
                writeClaimed = false;
            } catch (RuntimeException | Error failure) {
                auditValid = false;
                throw failure;
            }
        }
        public void failWrite() { auditValid = false; core.close(); }

        public void beginAudit(com.fms.printtemplate.PrintTemplateService.PrintAuditIntent intent,
            org.mybatis.spring.SqlSessionTemplate expected) {
            if (auditPhase != AuditPhase.REQUIRED || pending != null || writes.isEmpty()
                || intent == null || !intent.isFor(this, List.copyOf(writes))
                || (core.purpose == ActionPurpose.PRINT_COPY) != (intent.sourceIdentity() != null)) throw fail();
            core.checkCurrentAction();
            requireAuditBinding();
            requireSourceSession(expected);
            auditIntent = intent;
            auditPhase = AuditPhase.ALLOCATING;
        }
        public static PrintManageScope requireForAuditAllocation(PrintManageScope scope) {
            if (scope == null) throw actionFailure();
            scope.requireAuditBinding();
            if (scope.auditPhase != AuditPhase.ALLOCATING || scope.allocationClaimed) throw scope.fail();
            scope.allocationClaimed = true;
            return scope;
        }
        public void freezeAudit(com.fms.audit.TenantAuditEventRow row,
            org.mybatis.spring.SqlSessionTemplate expected) {
            if (auditPhase != AuditPhase.ALLOCATING || !allocationClaimed || auditIntent == null || row == null
                || !auditIntent.matchesRow(row) || !core.tenant.equals(row.tenantCode())
                || !Long.valueOf(core.binding.principal.userId()).equals(row.operatorUserId())
                || !"USER".equals(row.actorKind()) || !Integer.valueOf(0).equals(row.crossTenant())
                || row.sourceTenantCode() != null) throw fail();
            core.checkCurrentAction();
            requireAuditBinding();
            requireSourceSession(expected);
            auditRow = row;
            auditSourceColumns = AuditSourceColumns.forTenant(auditIntent.sourceIdentity(), core.tenantId());
            core.managementAuditSealed = true;
            auditPhase = AuditPhase.FROZEN;
        }
        public static PrintManageScope requireForAuditIdentityLock(PrintManageScope scope) {
            if (scope == null) throw actionFailure();
            scope.requireAuditBinding();
            if (scope.auditPhase != AuditPhase.FROZEN || scope.identityClaimed) throw scope.fail();
            scope.identityClaimed = true;
            return scope;
        }
        public String getAuditIdentityGuardTable() {
            requireAuditBinding();
            if (auditPhase != AuditPhase.FROZEN || !identityClaimed) throw fail();
            return core.tablePrefix + "_audit_identity_guard";
        }
        public void confirmAuditIdentityLock(List<Integer> rows) {
            requireAuditBinding();
            if (auditPhase != AuditPhase.FROZEN || !identityClaimed || !List.of(1).equals(rows)) throw fail();
            auditPhase = AuditPhase.LOCKED;
        }
        public static PrintManageScope requireForAuditSourceComparison(PrintManageScope scope) {
            if (scope == null) throw actionFailure();
            scope.requireAuditBinding();
            if (scope.auditPhase != AuditPhase.LOCKED || scope.auditSourceColumns.eventKey == null) throw scope.fail();
            return scope;
        }
        public String getComparisonEventTable() {
            requireForAuditSourceComparison(this);
            return core.tablePrefix + "_audit_event";
        }
        public String getAuditArchiveIndexTable() {
            requireForAuditSourceComparison(this);
            return core.tablePrefix + "_audit_archive_index";
        }
        public AuditSourceColumns getSourceColumns() {
            requireAuditBinding();
            if (auditPhase != AuditPhase.LOCKED && auditPhase != AuditPhase.APPENDING) throw fail();
            return auditSourceColumns;
        }
        public static PrintManageScope requireForAuditInsert(PrintManageScope scope,
            com.fms.audit.TenantAuditEventRow row) {
            if (scope == null) throw actionFailure();
            scope.requireAuditBinding();
            if (scope.auditPhase != AuditPhase.LOCKED || scope.auditRow != row) throw scope.fail();
            scope.auditPhase = AuditPhase.APPENDING;
            return scope;
        }
        public String getAuditEventTable() {
            requireAuditBinding();
            if (auditPhase != AuditPhase.APPENDING) throw fail();
            return core.tablePrefix + "_audit_event";
        }
        public void completeAudit(int affected, org.mybatis.spring.SqlSessionTemplate expected) {
            requireAuditBinding();
            requireSourceSession(expected);
            if (auditPhase != AuditPhase.APPENDING || affected != 1) throw fail();
            auditPhase = AuditPhase.SUCCEEDED;
        }
        public void failAudit() { auditValid = false; core.close(); }
        private void requireAuditBinding() {
            core.requireBound();
            if (SecurityContextHolder.getContext() != core.securityContext
                || core.securityContext.getAuthentication() != authentication
                || RequestContextHolder.getRequestAttributes() != requestAttributes
                || !(requestAttributes instanceof ServletRequestAttributes request)
                || request.getRequest() == null || !clientIp.equals(request.getRequest().getRemoteAddr())
                || !Integer.valueOf(TransactionDefinition.ISOLATION_READ_COMMITTED)
                    .equals(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel())) throw fail();
        }
        private TenantLifecycleFenceException fail() {
            auditValid = false;
            core.close();
            return actionFailure();
        }
    }

    public static final class SubjectVersionSummaryScope implements AutoCloseable {
        private final ActionCore core;
        private SubjectVersionSummaryScope(ActionCore core) { this.core = core; }
        public void checkCurrentAction() { core.checkCurrentAction(); }
        public void beforeSql() { core.beforeSql(); }
        public void afterSql() { core.afterSql(); }
        public String getTenantCode() { return core.tenant(); }
        @Override public void close() { core.close(); }
        public int getYear() { return core.year(); }
        public String getAccountingSubjectTable() { return core.table(ActionSql.SUMMARY, "accounting_subject"); }
        public String getAccountingSubjectVersionTable() { return core.table(ActionSql.SUMMARY, "accounting_subject_version"); }
        public String getAccountingSubjectYearVersionTable() { return core.table(ActionSql.SUMMARY, "accounting_subject_year_version"); }
        public String getAccountingSubjectYearEventTable() { return core.table(ActionSql.SUMMARY, "accounting_subject_year_event"); }
        public String getAccountingSubjectChangeTable() { return core.table(ActionSql.SUMMARY, "accounting_subject_change"); }
        public static SubjectVersionSummaryScope requireForSql(SubjectVersionSummaryScope scope) {
            if (scope == null) throw actionFailure();
            scope.core.claim(ActionSql.SUMMARY);
            return scope;
        }
    }

    // Read scopes stay separate from legacy Route getters so each action keeps a fixed table set.
    public static final class SubjectViewScope implements AutoCloseable {
        private final ActionCore core;
        private SubjectViewScope(ActionCore core) { this.core = core; }
        public String getTenantCode() { return core.tenant(); }
        public String getAccountingSubjectYearVersionTable() {
            return core.table(ActionSql.ENTERPRISE, "accounting_subject_year_version");
        }
        public String getAccountingSubjectVersionTable() {
            return core.table(ActionSql.ENTERPRISE, "accounting_subject_version");
        }
        public String getAccountingSubjectTable() { return core.table(ActionSql.ENTERPRISE, "accounting_subject"); }
        public String getAuxiliaryRuleTable() { return core.table(ActionSql.ENTERPRISE, "auxiliary_rule"); }
        public void checkCurrentAction() { core.checkCurrentAction(); }
        public void beforeSql() { core.beforeSql(); }
        public void afterSql() { core.afterSql(); }
        @Override public void close() { core.close(); }
        public static SubjectViewScope requireForSql(SubjectViewScope scope) {
            if (scope == null) throw actionFailure();
            scope.core.claim(ActionSql.ENTERPRISE);
            return scope;
        }
    }

    /**
     * 公共报表模板写能力。只能由当前主事务中的可信system/system身份签发，
     * 且每次固定Mapper调用都必须先begin、再以唯一SQL表/动词claim、最后after。
     */
    public final class SystemReportTemplateWriteScope implements AutoCloseable {
        private enum Phase { IDLE, READY, CLAIMED, CLOSED }

        private final RouteBinding binding;
        private final SystemReportTemplateWriteAction action;
        private final com.fms.auth.PlatformIdentityAuthorizationReader.PlatformManagementActor actor;
        private final org.springframework.security.core.context.SecurityContext securityContext;
        private final org.springframework.security.core.Authentication authentication;
        private final org.springframework.web.context.request.RequestAttributes requestAttributes;
        private Phase phase = Phase.IDLE;
        private Set<BusinessTableAccess> claimed = Set.of();
        private SystemReportTemplateAuditFacts auditFacts;
        private String auditOccurredAtIso;
        private byte[] auditSourceNamespace;
        private byte[] auditSourceEventKey;
        private byte[] auditSourceIdentityHash;
        private boolean auditRequired;
        private boolean auditAppended;
        private boolean auditAllocationClaimed, auditFrozen, auditIdentityLockClaimed, auditIdentityLocked, auditAppendClaimed;

        private SystemReportTemplateWriteScope(RouteBinding binding, SystemReportTemplateWriteAction action,
            com.fms.auth.PlatformIdentityAuthorizationReader.PlatformManagementActor actor,
            org.springframework.security.core.context.SecurityContext securityContext) {
            this.binding = Objects.requireNonNull(binding);
            this.action = Objects.requireNonNull(action);
            this.actor = Objects.requireNonNull(actor);
            this.securityContext = Objects.requireNonNull(securityContext);
            this.authentication = securityContext.getAuthentication();
            this.requestAttributes = RequestContextHolder.getRequestAttributes();
        }

        public void checkCurrentAction() {
            if (phase != Phase.IDLE) throw fail();
            requireAuthorized();
        }

        public void beforeSql() {
            if (phase != Phase.IDLE) throw fail();
            requireAuthorized();
            phase = Phase.READY;
        }

        public void afterSql() {
            if (phase != Phase.CLAIMED) throw fail();
            requireAuthorized();
            claimed = Set.of();
            phase = Phase.IDLE;
        }

        public String getTable(BusinessTableAccess access) {
            requireBound();
            if (phase != Phase.CLAIMED || access == null || !claimed.contains(access)
                || !action.sqlAccess.getOrDefault(access.logicalTable(), Set.of()).contains(access.operation())) {
                throw fail();
            }
            return access.logicalTable();
        }

        private void beginAudit(SystemReportTemplateAuditFacts facts) {
            checkCurrentAction();
            if (!auditRequired || auditFacts != null) throw fail();
            auditFacts = Objects.requireNonNull(facts);
            boolean matchesAction = switch (action) {
                case COPY_DRAFT -> "系统报表模板草稿复制".equals(facts.actionType());
                case EDIT_DRAFT -> "系统报表模板编辑".equals(facts.actionType()) || "报表模板列设置".equals(facts.actionType());
                case PUBLISH -> "系统报表模板发布".equals(facts.actionType());
                case REGISTER_EXPORT -> "报表模板导出".equals(facts.actionType());
                case REGISTER_PRINT -> "报表模板打印".equals(facts.actionType());
            };
            var source = facts.source();
            if (!matchesAction || hasStableAuditSource() != (source != null)
                || source != null && source.action() != action) throw fail();
            Instant occurredAt = Instant.now();
            if (source != null) {
                var identity = source.claim(this, facts.targetCode());
                auditSourceNamespace = identity.sourceNamespace().getBytes(java.nio.charset.StandardCharsets.US_ASCII);
                auditSourceEventKey = identity.eventKey().getBytes(java.nio.charset.StandardCharsets.UTF_8);
                auditSourceIdentityHash = identity.candidateHash("PLATFORM", "1");
                occurredAt = source.occurredAt();
            }
            auditOccurredAtIso = occurredAt.truncatedTo(java.time.temporal.ChronoUnit.SECONDS).toString();
        }

        private void requireAuditBeforeCommit() {
            if (auditRequired) return;
            auditRequired = true;
            var completion = new TransactionSynchronization() {
                private Connection physicalConnection;
                private boolean suspended;

                void bind() {
                    physicalConnection = org.springframework.jdbc.datasource.DataSourceUtils
                        .getTargetConnection(binding.connection);
                }

                @Override public void suspend() { suspended = true; }

                @Override public void beforeCommit(boolean readOnly) {
                    ConnectionHolder current = requireWritableTransaction(binding.source);
                    if (readOnly || suspended || !auditAppended || Thread.currentThread() != binding.owner
                        || current != binding.holder || current.getConnection() != binding.connection
                        || physicalConnection == null || org.springframework.jdbc.datasource.DataSourceUtils
                            .getTargetConnection(binding.connection) != physicalConnection
                        || SecurityContextHolder.getContext() != securityContext
                        || securityContext.getAuthentication() != authentication || !authentication.isAuthenticated()
                        || authentication.getPrincipal() != binding.principal
                        || RequestContextHolder.getRequestAttributes() != requestAttributes) throw actionFailure();
                }
            };
            TransactionSynchronizationManager.registerSynchronization(completion);
            completion.bind();
        }

        private void freezeAudit() {
            checkCurrentAction();
            if (auditFacts == null || !auditAllocationClaimed || auditFrozen) throw fail();
            auditFrozen = true;
        }

        private void confirmAuditIdentityLock() {
            requireBound();
            if (!auditFrozen || !auditIdentityLockClaimed || auditIdentityLocked || phase != Phase.IDLE) throw fail();
            auditIdentityLocked = true;
        }

        private <T> T withAuditSql(java.util.function.Supplier<T> operation) {
            beforeSql();
            Throwable primaryFailure = null;
            try { return operation.get(); }
            catch (RuntimeException | Error failure) { primaryFailure = failure; throw failure; }
            finally {
                try { afterSql(); }
                catch (RuntimeException | Error afterFailure) {
                    if (primaryFailure == null) throw afterFailure;
                    if (primaryFailure != afterFailure) primaryFailure.addSuppressed(afterFailure);
                }
            }
        }

        private void requireAuditSession() {
            requireBound();
            var sessions = platformBusinessAuditSessions;
            if (sessions == null || sessions.getExecutorType() != org.apache.ibatis.session.ExecutorType.SIMPLE) throw fail();
            var environment = sessions.getSqlSessionFactory().getConfiguration().getEnvironment();
            if (environment == null || environment.getDataSource() != source
                || !(environment.getTransactionFactory() instanceof org.mybatis.spring.transaction.SpringManagedTransactionFactory)
                || sessions.getConnection() != binding.connection) throw fail();
        }

        public String getAuditIdentityGuardTable() {
            return getTable(BusinessTableAccess.select("platform_audit_identity_guard"));
        }

        private void requireAuditRow(PlatformBusinessAuditMapper.ReportTemplateAuditRow row) {
            requireBound();
            if (auditFacts == null || row == null || !Objects.equals(row.operatorUserId(), actor.userId())
                || !java.util.Arrays.equals(actor.username().getBytes(java.nio.charset.StandardCharsets.UTF_8), row.operatorUsername())
                || !Objects.equals(actor.realName(), row.operatorRealName())
                || !actor.clientIp().equals(row.clientIp()) || !auditFacts.actionType().equals(row.actionType())
                || !java.util.Arrays.equals(auditFacts.targetCode().getBytes(java.nio.charset.StandardCharsets.UTF_8), row.targetCode())
                || !auditFacts.changeSummary().equals(row.changeSummary())
                || !auditFacts.beforeState().equals(row.beforeState())
                || !auditFacts.afterState().equals(row.afterState()) || row.eventId() <= 0
                || row.occurredAtIso() == null || row.occurredAtIso().length() != 20 || !row.occurredAtIso().equals(auditOccurredAtIso)
                || !java.util.Arrays.equals(row.sourceNamespace(), auditSourceNamespace)
                || !java.util.Arrays.equals(row.sourceEventKey(), auditSourceEventKey)
                || !Objects.equals(row.sourceSubeventPresent(), auditSourceEventKey == null ? null : Integer.valueOf(0))
                || !java.util.Arrays.equals(row.sourceIdentityHash(), auditSourceIdentityHash)
                || !Instant.parse(row.occurredAtIso()).toString().equals(row.occurredAtIso())) throw fail();
        }

        private void claim(BusinessTableAccess... access) {
            requireAuthorized();
            if (phase != Phase.READY || access == null || access.length == 0) throw fail();
            var exact = new java.util.HashSet<BusinessTableAccess>();
            for (BusinessTableAccess item : access) {
                if (item == null || !action.sqlAccess.getOrDefault(item.logicalTable(), Set.of())
                    .contains(item.operation()) || !exact.add(item)) throw fail();
                if (auditFrozen && !item.equals(BusinessTableAccess.select("platform_audit_identity_guard"))
                    && !item.equals(BusinessTableAccess.insert("platform_business_audit_event"))) throw fail();
            }
            claimed = Set.copyOf(exact);
            phase = Phase.CLAIMED;
        }

        private void requireAuthorized() {
            requireBound();
            if (auditFrozen) return;
            try {
                var current = platformIdentities.requireCurrentReportTemplateActor();
                if (!actor.userId().equals(current.userId()) || !actor.username().equals(current.username())
                    || !Objects.equals(actor.realName(), current.realName()) || !actor.clientIp().equals(current.clientIp())
                    || !platformIdentities.currentPlatformAllows(action.permission)) throw fail();
                requireBound();
            } catch (RuntimeException | Error failure) {
                close();
                if (failure instanceof Error error) throw error;
                throw actionFailure();
            }
        }

        private void requireBound() {
            if (phase == Phase.CLOSED || Thread.currentThread() != binding.owner) throw fail();
            try {
                binding.requireBinding();
                ConnectionHolder writable = requireWritableTransaction(source);
                if (writable != binding.holder || writable.getConnection() != binding.connection
                    || SecurityContextHolder.getContext() != securityContext
                    || securityContext.getAuthentication() != authentication
                    || RequestContextHolder.getRequestAttributes() != requestAttributes
                    || !(requestAttributes instanceof ServletRequestAttributes servlet)
                    || servlet.getRequest() == null || !actor.clientIp().equals(servlet.getRequest().getRemoteAddr())
                    || !Integer.valueOf(TransactionDefinition.ISOLATION_READ_COMMITTED)
                        .equals(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel())) throw fail();
            } catch (RuntimeException | Error failure) {
                close();
                if (failure instanceof Error error) throw error;
                throw actionFailure();
            }
        }

        private TenantLifecycleFenceException fail() {
            close();
            return actionFailure();
        }

        @Override public void close() {
            phase = Phase.CLOSED;
            claimed = Set.of();
            auditFacts = null;
            binding.close();
        }

        public static SystemReportTemplateWriteScope requireForSql(
            SystemReportTemplateWriteScope scope, BusinessTableAccess... access
        ) {
            if (scope == null) throw actionFailure();
            if (scope.auditFrozen) throw scope.fail();
            scope.claim(access);
            if (scope.claimed.stream().anyMatch(item -> item.operation() != BusinessSqlOperation.SELECT)) {
                scope.requireAuditBeforeCommit();
            }
            return scope;
        }

        public static SystemReportTemplateWriteScope requireForAuditAllocation(SystemReportTemplateWriteScope scope) {
            if (scope == null || scope.auditFacts == null || scope.auditAllocationClaimed || scope.auditFrozen) throw actionFailure();
            scope.claim(BusinessTableAccess.select("platform_business_audit_event"));
            scope.auditAllocationClaimed = true;
            return scope;
        }

        public static SystemReportTemplateWriteScope requireForAuditIdentityLock(SystemReportTemplateWriteScope scope) {
            if (scope == null || !scope.auditFrozen || !scope.auditAllocationClaimed || scope.auditIdentityLockClaimed) throw actionFailure();
            scope.claim(BusinessTableAccess.select("platform_audit_identity_guard"));
            scope.auditIdentityLockClaimed = true;
            return scope;
        }

        public static SystemReportTemplateWriteScope requireForAuditInsert(
            SystemReportTemplateWriteScope scope, PlatformBusinessAuditMapper.ReportTemplateAuditRow row
        ) {
            if (scope == null || !scope.auditIdentityLocked || scope.auditAppendClaimed) throw actionFailure();
            scope.requireAuditRow(row);
            scope.claim(BusinessTableAccess.insert("platform_business_audit_event"));
            scope.auditAppendClaimed = true;
            return scope;
        }

        public static SystemReportTemplateWriteScope requireForAuditComparison(
            SystemReportTemplateWriteScope scope, PlatformBusinessAuditMapper.ReportTemplateAuditRow row
        ) {
            if (scope == null || scope.phase != Phase.READY || !scope.auditIdentityLocked || scope.auditAppendClaimed
                || scope.auditSourceEventKey == null) throw actionFailure();
            scope.requireAuditRow(row);
            // 固定比较SQL不签发任何业务表的访问能力。
            scope.phase = Phase.CLAIMED;
            return scope;
        }

        void requireForArchiveComparison(PlatformBusinessAuditMapper.ReportTemplateAuditRow row) {
            if (!hasStableAuditSource() || phase != Phase.IDLE || !auditIdentityLocked
                || auditAppendClaimed || auditSourceEventKey == null) throw fail();
            requireAuditRow(row);
            requireAuditSession();
        }

        private boolean hasStableAuditSource() {
            return action == SystemReportTemplateWriteAction.PUBLISH || action == SystemReportTemplateWriteAction.COPY_DRAFT;
        }
    }

    /** 企业创建期报表固定表能力；分单来源复制与只读完整包核验两种用途。 */
    public final class ReportInitializationScope implements AutoCloseable {
        private enum Mode { SINGLE_SOURCE, PACKAGE_READ }
        private enum Phase { IDLE, READY, CLAIMED, CLOSED }

        private final TenantService.ProvisioningContext context;
        private final String tenantCode;
        private final long tenantId;
        private final String tenantName;
        private final String sourceTemplateCode;
        private final String targetTemplateCode;
        private final PlatformIdentityAuthorizationReader.TenantCreationActor actor;
        private final org.springframework.security.core.context.SecurityContext securityContext;
        private final org.springframework.security.core.Authentication authentication;
        private final org.springframework.web.context.request.RequestAttributes requestAttributes;
        private final Thread owner;
        private final Mode mode;
        private Phase phase = Phase.IDLE;
        private Set<BusinessTableAccess> claimed = Set.of();
        private ReportInitializationAuditFacts auditFacts;
        private boolean mutationOccurred;
        private boolean auditInsertPending;
        private boolean auditAppended;
        private boolean auditAllocationClaimed;
        private boolean auditFrozen;
        private boolean identityLockClaimed;
        private boolean identityLocked;
        private boolean completeTemplateReadback;
        private final Set<String> successfulTemplateReadbackTables = new java.util.LinkedHashSet<>();
        private String pendingSuccessfulTemplateReadbackTable;

        private ReportInitializationScope(TenantService.ProvisioningContext context, String tenantName,
            String sourceTemplateCode, String targetTemplateCode,
            PlatformIdentityAuthorizationReader.TenantCreationActor actor,
            org.springframework.security.core.context.SecurityContext securityContext, boolean packageRead) {
            this.context = Objects.requireNonNull(context);
            this.tenantCode = context.tenantCode();
            this.tenantId = context.getTenantId();
            this.tenantName = Objects.requireNonNull(tenantName);
            this.sourceTemplateCode = sourceTemplateCode;
            this.targetTemplateCode = targetTemplateCode;
            this.actor = Objects.requireNonNull(actor);
            this.securityContext = Objects.requireNonNull(securityContext);
            this.authentication = securityContext.getAuthentication();
            this.requestAttributes = RequestContextHolder.getRequestAttributes();
            this.owner = Thread.currentThread();
            this.mode = packageRead ? Mode.PACKAGE_READ : Mode.SINGLE_SOURCE;
            if (packageRead) {
                if (sourceTemplateCode != null || targetTemplateCode != null) throw actionFailure();
            } else if (sourceTemplateCode == null || targetTemplateCode == null
                || !targetTemplateCode.equals(tenantCode + "-" + sourceTemplateCode)) {
                throw actionFailure();
            }
        }

        public String getTenantCode() { requireBound(); return tenantCode; }
        public long getTenantId() { requireBound(); return tenantId; }
        public String getTenantName() { requireBound(); return tenantName; }
        public String getSourceTemplateCode() { requireSingleSource(); requireBound(); return sourceTemplateCode; }
        public String getTargetTemplateCode() { requireSingleSource(); requireBound(); return targetTemplateCode; }
        public PlatformIdentityAuthorizationReader.TenantCreationActor getActor() {
            requireBound();
            return actor;
        }

        public String getAuditEventTable() {
            requireSingleSource();
            return checkedTable(BusinessTableAccess.select("audit_event"));
        }

        public String getAuditEventTableForInsert() {
            requireSingleSource();
            return checkedTable(BusinessTableAccess.insert("audit_event"));
        }

        public String getAuditIdentityGuardTable() {
            requireSingleSource();
            return checkedTable(BusinessTableAccess.select("audit_identity_guard"));
        }

        public void checkCurrentAction() {
            if (phase != Phase.IDLE) throw fail();
            requireAuthorized();
        }

        public void beforeSql() {
            if (phase != Phase.IDLE) throw fail();
            requireAuthorized();
            pendingSuccessfulTemplateReadbackTable = null;
            phase = Phase.READY;
        }

        public void afterSql() {
            if (phase != Phase.CLAIMED) throw fail();
            requireAuthorized();
            if (mode == Mode.SINGLE_SOURCE) {
                for (BusinessTableAccess access : claimed) {
                    if (access.operation() != BusinessSqlOperation.SELECT
                        && !"audit_event".equals(access.logicalTable())) {
                        mutationOccurred = true;
                        successfulTemplateReadbackTables.clear();
                        completeTemplateReadback = false;
                        pendingSuccessfulTemplateReadbackTable = null;
                    } else if (access.operation() == BusinessSqlOperation.SELECT
                        && REPORT_INITIALIZATION_READBACK_TABLES.contains(access.logicalTable())) {
                        pendingSuccessfulTemplateReadbackTable = access.logicalTable();
                    }
                }
                if (auditInsertPending) {
                    auditAppended = true;
                    auditInsertPending = false;
                    successfulTemplateReadbackTables.clear();
                    pendingSuccessfulTemplateReadbackTable = null;
                    completeTemplateReadback = false;
                }
            }
            claimed = Set.of();
            phase = Phase.IDLE;
        }

        public String getTable(BusinessTableAccess access) {
            requireBound();
            if (phase != Phase.CLAIMED || access == null || !claimed.contains(access)) throw fail();
            Map<String, Set<BusinessSqlOperation>> allowed = mode == Mode.PACKAGE_READ
                ? REPORT_INITIALIZATION_PACKAGE_READ_SQL : REPORT_INITIALIZATION_SINGLE_SQL;
            if (!allowed.getOrDefault(access.logicalTable(), Set.of()).contains(access.operation())) throw fail();
            if (access.logicalTable().startsWith("platform_")) return access.logicalTable();
            return tenantCode.toLowerCase(Locale.ROOT) + "_" + access.logicalTable();
        }

        public void beginAudit(ReportInitializationAuditFacts facts) {
            requireSingleSource();
            checkCurrentAction();
            if (!mutationOccurred || !completeTemplateReadback || auditFacts != null || auditAppended || facts == null
                || !targetTemplateCode.equals(facts.targetTemplateCode())) throw fail();
            auditFacts = facts;
        }

        public void recordCompleteTemplateReadback(String templateCode) {
            requireSingleSource();
            checkCurrentAction();
            if (!mutationOccurred || completeTemplateReadback || auditFacts != null || auditAppended
                || phase != Phase.IDLE || pendingSuccessfulTemplateReadbackTable != null
                || !successfulTemplateReadbackTables.equals(REPORT_INITIALIZATION_READBACK_TABLES)
                || !targetTemplateCode.equals(templateCode)) throw fail();
            completeTemplateReadback = true;
        }

        public void recordSuccessfulTemplateReadback(String templateCode, String logicalTable) {
            requireSingleSource();
            checkCurrentAction();
            if (!mutationOccurred || completeTemplateReadback || auditFacts != null || auditAppended
                || phase != Phase.IDLE || !targetTemplateCode.equals(templateCode)
                || !REPORT_INITIALIZATION_READBACK_TABLES.contains(logicalTable)
                || !Objects.equals(pendingSuccessfulTemplateReadbackTable, logicalTable)) throw fail();
            successfulTemplateReadbackTables.add(logicalTable);
            pendingSuccessfulTemplateReadbackTable = null;
        }

        public void requireAuditRecorded() {
            requireSingleSource();
            requireAuthorized();
            if (mutationOccurred && (!auditAppended || completeTemplateReadback
                || !successfulTemplateReadbackTables.isEmpty()
                || pendingSuccessfulTemplateReadbackTable != null)) throw fail();
        }

        public void requireProvisioningContext(TenantService.ProvisioningContext supplied) {
            requireSingleSource();
            requireBound();
            if (context != supplied) throw fail();
        }

        public TenantService.ProvisioningContext provisioningContext() {
            requireSingleSource();
            requireBound();
            return context;
        }

        public void freezePreparedAudit(TenantService.ProvisioningContext supplied) {
            requireProvisioningContext(supplied);
            checkCurrentAction();
            if (auditFacts == null || !auditAllocationClaimed || auditFrozen || auditAppended
                || !mutationOccurred || !completeTemplateReadback) throw fail();
            auditFrozen = true;
        }

        public void requireAuditPrepared() {
            requireSingleSource();
            requireBound();
            if (!auditFrozen || auditFacts == null || auditAppended) throw fail();
        }

        public void confirmAuditIdentityLock() {
            requireSingleSource();
            requireBound();
            if (!auditFrozen || !identityLockClaimed || identityLocked) throw fail();
            identityLocked = true;
        }

        private void requireAuditRow(com.fms.audit.TenantAuditEventRow row) {
            requireSingleSource();
            requireBound();
            if (!identityLocked || auditFacts == null || !completeTemplateReadback || auditAppended || auditInsertPending
                || !mutationOccurred || row == null
                || !tenantCode.equals(row.tenantCode()) || !tenantName.equals(row.tenantName())
                || !"PLATFORM_USER".equals(row.actorKind()) || !actor.userId().equals(row.operatorUserId())
                || !actor.username().equals(row.operatorUsername())
                || !Objects.equals(actor.realName(), row.operatorRealName())
                || !actor.clientIp().equals(row.clientIp()) || !"10".equals(row.moduleCode())
                || !auditFacts.actionType().equals(row.actionType()) || !"报表模板".equals(row.targetType())
                || !targetTemplateCode.equals(row.targetCode())
                || !auditFacts.changeSummary().equals(row.changeSummary())
                || !auditFacts.beforeState().equals(row.beforeSnapshot())
                || !auditFacts.afterState().equals(row.afterSnapshot())
                || !Integer.valueOf(0).equals(row.crossTenant()) || row.sourceTenantCode() != null) throw fail();
            auditInsertPending = true;
        }

        private void claim(BusinessTableAccess... access) {
            requireAuthorized();
            if (phase != Phase.READY || access == null || access.length != 1) throw fail();
            BusinessTableAccess item = access[0];
            Map<String, Set<BusinessSqlOperation>> allowed = mode == Mode.PACKAGE_READ
                ? REPORT_INITIALIZATION_PACKAGE_READ_SQL : REPORT_INITIALIZATION_SINGLE_SQL;
            if (item == null || !allowed.getOrDefault(item.logicalTable(), Set.of()).contains(item.operation())) {
                throw fail();
            }
            if (auditFrozen && !item.equals(BusinessTableAccess.select("audit_identity_guard"))
                && !item.equals(BusinessTableAccess.insert("audit_event"))) throw fail();
            claimed = Set.of(item);
            phase = Phase.CLAIMED;
        }

        private void requireAuthorized() {
            requireBound();
            if (auditFrozen) return;
            try {
                var current = platformIdentities.requireCurrentTenantCreationActor(true);
                if (!actor.userId().equals(current.userId()) || !actor.username().equals(current.username())
                    || !Objects.equals(actor.realName(), current.realName())
                    || !actor.clientIp().equals(current.clientIp())
                    || !Objects.equals(context.getCreatedByUserId(), current.userId())) throw fail();
                TenantDirectoryRow row = directory.findDirectory(tenantCode);
                if (row == null) throw fail();
                row.requireConsistent();
                if (!Objects.equals(row.getId(), tenantId) || !tenantCode.equals(row.getTenantCode())
                    || !tenantName.equals(row.getTenantName())) throw fail();
                requireBound();
            } catch (RuntimeException | Error failure) {
                close();
                if (failure instanceof Error error) throw error;
                throw actionFailure();
            }
        }

        private void requireBound() {
            if (phase == Phase.CLOSED || Thread.currentThread() != owner
                || SecurityContextHolder.getContext() != securityContext
                || securityContext.getAuthentication() != authentication
                || RequestContextHolder.getRequestAttributes() != requestAttributes
                || !(requestAttributes instanceof ServletRequestAttributes servlet)
                || servlet.getRequest() == null || !actor.clientIp().equals(servlet.getRequest().getRemoteAddr())) throw fail();
            try {
                TenantService.ProvisioningContext.requireForMapper(context);
                if (!tenantCode.equals(context.tenantCode()) || tenantId != context.getTenantId()) throw fail();
            } catch (RuntimeException | Error failure) {
                close();
                if (failure instanceof Error error) throw error;
                throw actionFailure();
            }
        }

        private void requireSingleSource() {
            if (mode != Mode.SINGLE_SOURCE) throw fail();
        }

        private String checkedTable(BusinessTableAccess access) {
            if (phase != Phase.CLAIMED || !claimed.contains(access)) throw fail();
            return getTable(access);
        }

        private TenantLifecycleFenceException fail() {
            close();
            return actionFailure();
        }

        @Override public void close() {
            phase = Phase.CLOSED;
            claimed = Set.of();
            auditFacts = null;
            auditInsertPending = false;
            completeTemplateReadback = false;
            successfulTemplateReadbackTables.clear();
            pendingSuccessfulTemplateReadbackTable = null;
        }

        public static ReportInitializationScope requireForSql(
            ReportInitializationScope scope, BusinessTableAccess... access
        ) {
            if (scope == null) throw actionFailure();
            if (scope.auditFrozen) throw scope.fail();
            scope.claim(access);
            return scope;
        }

        public static ReportInitializationScope requireForSourceSql(
            ReportInitializationScope scope, String sourceTemplateCode, BusinessTableAccess... access
        ) {
            if (scope == null || scope.mode != Mode.SINGLE_SOURCE
                || !Objects.equals(scope.sourceTemplateCode, sourceTemplateCode)) throw actionFailure();
            scope.claim(access);
            return scope;
        }

        public static ReportInitializationScope requireForTemplateReadSql(
            ReportInitializationScope scope, String templateCode, BusinessTableAccess... access
        ) {
            if (scope == null || templateCode == null || templateCode.isBlank()
                || templateCode.codePointCount(0, templateCode.length()) > 128) throw actionFailure();
            if (scope.mode == Mode.SINGLE_SOURCE && !scope.targetTemplateCode.equals(templateCode)) throw actionFailure();
            scope.claim(access);
            return scope;
        }

        public static ReportInitializationScope requireForPackageReadSql(
            ReportInitializationScope scope, BusinessTableAccess... access
        ) {
            if (scope == null || scope.mode != Mode.PACKAGE_READ) throw actionFailure();
            scope.claim(access);
            return scope;
        }

        public static ReportInitializationScope requireForTargetWriteSql(
            ReportInitializationScope scope, String templateCode, BusinessTableAccess... access
        ) {
            if (scope == null || scope.mode != Mode.SINGLE_SOURCE
                || scope.auditFacts != null || scope.auditAppended
                || !Objects.equals(scope.targetTemplateCode, templateCode)) throw actionFailure();
            scope.claim(access);
            return scope;
        }

        public static ReportInitializationScope requireForAuditAllocation(ReportInitializationScope scope) {
            if (scope == null || scope.mode != Mode.SINGLE_SOURCE) throw actionFailure();
            if (scope.auditFacts == null || scope.auditAllocationClaimed || scope.auditFrozen) throw scope.fail();
            scope.claim(BusinessTableAccess.select("audit_event"));
            scope.auditAllocationClaimed = true;
            return scope;
        }

        public static ReportInitializationScope requireForAuditIdentityLock(ReportInitializationScope scope) {
            if (scope == null || scope.mode != Mode.SINGLE_SOURCE) throw actionFailure();
            if (!scope.auditFrozen || !scope.auditAllocationClaimed || scope.identityLockClaimed) throw scope.fail();
            scope.claim(BusinessTableAccess.select("audit_identity_guard"));
            scope.identityLockClaimed = true;
            return scope;
        }

        public static ReportInitializationScope requireForAuditInsert(
            ReportInitializationScope scope, com.fms.audit.TenantAuditEventRow row
        ) {
            if (scope == null || scope.mode != Mode.SINGLE_SOURCE) throw actionFailure();
            scope.requireAuditRow(row);
            scope.claim(BusinessTableAccess.insert("audit_event"));
            return scope;
        }
    }

    public static final class SubjectContentWriteScope implements AutoCloseable {
        private final ActionCore core;
        private final SubjectContentWriteAction action;
        private SubjectContentWriteScope(ActionCore core, SubjectContentWriteAction action) {
            this.core = core;
            this.action = action;
        }
        public SubjectContentWriteAction getAction() { core.requireObservation(); return action; }
        public String getTenantCode() { return core.tenant(); }
        public long getActorUserId() { return core.actorUserId(); }
        public String getTable(BusinessTableAccess access) {
            if (access == null || !action.allowsSql(access.logicalTable(), access.operation())) throw actionFailure();
            return core.table(ActionSql.SUBJECT_CONTENT_WRITE, access.logicalTable(), access.operation());
        }
        public void checkCurrentAction() { core.checkCurrentAction(); }
        public void beforeSql() { core.beforeSql(); }
        public void afterSql() { core.afterSql(); }
        @Override public void close() { core.close(); }
        public static SubjectContentWriteScope requireForSql(SubjectContentWriteScope scope,
            BusinessTableAccess... access) {
            if (scope == null || access == null || access.length == 0) throw actionFailure();
            scope.core.claim(ActionSql.SUBJECT_CONTENT_WRITE, access);
            return scope;
        }
    }

    public static final class SubjectVersionManageScope implements AutoCloseable {
        private final ActionCore core;
        private final SubjectVersionManageAction action;
        private SubjectVersionManageScope(ActionCore core, SubjectVersionManageAction action) {
            this.core = core;
            this.action = action;
        }
        public SubjectVersionManageAction getAction() { core.requireObservation(); return action; }
        public String getTenantCode() { return core.tenant(); }
        public long getActorUserId() { return core.actorUserId(); }
        public String getTable(BusinessTableAccess access) {
            if (access == null || !core.purpose.allowsSubjectSql(access.logicalTable(), access.operation())) {
                throw actionFailure();
            }
            return core.table(ActionSql.SUBJECT_VERSION_MANAGE, access.logicalTable(), access.operation());
        }
        public String getSystemTable(BusinessTableAccess access) {
            if (access == null || access.operation() != BusinessSqlOperation.SELECT) throw actionFailure();
            return core.subjectPresetSourceTable(access.logicalTable());
        }
        public void checkCurrentAction() { core.checkCurrentAction(); }
        public void beforeSql() { core.beforeSql(); }
        public void afterSql() { core.afterSql(); }
        @Override public void close() { core.close(); }
        public static SubjectVersionManageScope requireForSql(SubjectVersionManageScope scope,
            BusinessTableAccess... access) {
            if (scope == null || access == null || access.length == 0) throw actionFailure();
            scope.core.claim(ActionSql.SUBJECT_VERSION_MANAGE, access);
            return scope;
        }
        public static SubjectVersionManageScope requireForPresetSourceSql(SubjectVersionManageScope scope,
            BusinessTableAccess... access) {
            if (scope == null || access == null || access.length == 0) throw actionFailure();
            scope.core.claim(ActionSql.SUBJECT_PRESET_SOURCE, access);
            return scope;
        }
    }

    public static final class SystemSubjectPresetScope implements AutoCloseable {
        private static final String COPY_AUDIT_NAMESPACE = "subject.system-preset.draft-copy.v1";
        private enum AuditPhase { NONE, REQUIRED, ALLOCATING, FROZEN, LOCKED, APPENDING, SUCCEEDED }
        private enum CopyWrite { NONE, VERSION, SUBJECTS, CHANGE }

        private final ActionCore core;
        private final SystemSubjectPresetAction action;
        private final org.mybatis.spring.SqlSessionTemplate auditSessions;
        private final PlatformIdentityAuthorizationReader auditIdentities;
        private AuditPhase auditPhase = AuditPhase.NONE;
        private boolean auditValid = true, auditUpdateClaimed, auditAllocationClaimed, auditLockClaimed;
        private boolean statusLockAttempted, statusUpdatePending;
        private int lockedYear;
        private String lockedVersion, lockedStatus;
        private AccountingSubjectVersionMapper.SystemSubjectPresetVersionRow lockedStatusVersion, writtenStatusVersion;
        private BusinessTableAccess pendingDraftWrite;
        private boolean draftWriteClaimed;
        private String draftChangedCode;
        private boolean copyLockAttempted, copyVersionWritten, copySubjectsWritten, copyContentsVerified, copyHistoryRead;
        private boolean copyWriteClaimed;
        private CopyWrite copyWrite = CopyWrite.NONE;
        private String copyTarget, copySourceCreatedAtIso;
        private Set<String> copyExistingVersions;
        private List<CopySubjectFact> copySourceSubjects;
        private int copyChanges;
        private AccountingSubjectVersionMapper.SystemPresetCopyVersion copyWrittenVersion;
        private org.springframework.security.core.Authentication auditAuthentication;
        private org.springframework.web.context.request.RequestAttributes auditRequestAttributes;
        private String auditClientIp;
        private PlatformSubjectPresetAuditMapper.Row auditRow;
        private com.fms.subject.AccountingSubjectService.FixedSystemPresetWrite fixedPublication;
        private boolean fixedPublicationVerified;

        private SystemSubjectPresetScope(ActionCore core, SystemSubjectPresetAction action,
            org.mybatis.spring.SqlSessionTemplate auditSessions, PlatformIdentityAuthorizationReader auditIdentities) {
            this.core = core;
            this.action = action;
            this.auditSessions = auditSessions;
            this.auditIdentities = auditIdentities;
        }
        public SystemSubjectPresetAction getAction() { core.requireObservation(); return action; }

        public boolean canMaintainDraft() {
            core.requireObservation();
            var principal = core.binding.principal;
            return action == SystemSubjectPresetAction.VIEW && !principal.isCrossTenant()
                && "system".equalsIgnoreCase(principal.tenantCode()) && "system".equalsIgnoreCase(principal.homeTenantCode())
                && auditIdentities != null
                && auditIdentities.currentPlatformAllows(SystemSubjectPresetAction.DRAFT_CONTENT.permission);
        }
        public String getSystemTable(BusinessTableAccess access) {
            if (access == null || !action.allowsSql(access.logicalTable(), access.operation())) throw actionFailure();
            return core.table(ActionSql.SUBJECT_SYSTEM_PRESET, access.logicalTable(), access.operation());
        }
        public void checkCurrentAction() {
            requireSourceOpen();
            core.checkCurrentAction();
        }
        public void beforeSql() {
            requireSourceOpen();
            core.beforeSql();
        }
        public void afterSql() { core.afterSql(); }
        @Override public void close() { core.close(); }

        public void checkCurrentAuditActor() {
            boolean confirmed = switch (action) {
                case COPY_DRAFT -> copyComplete();
                case DRAFT_CONTENT -> draftChangedCode != null;
                case FIXED_PUBLISH -> fixedPublicationVerified;
                default -> writtenStatusVersion != null;
            };
            if (!confirmed || (auditPhase != AuditPhase.REQUIRED && auditPhase != AuditPhase.ALLOCATING)) throw auditFailure();
            core.checkCurrentAction();
        }

        private record CopySubjectFact(String code, String parent, String name, String category, String direction,
            int level, Integer enabled, String source, Integer leaf, String remark, String usedByJson) {
            private boolean matches(AccountingSubjectRow row, int year, String version) {
                return row != null && row.getYear() == year && version.equals(row.getVersionCode())
                    && Objects.equals(code, row.getSubjectCode()) && Objects.equals(parent, row.getParentCode())
                    && Objects.equals(name, row.getSubjectName()) && Objects.equals(category, row.getCategory())
                    && Objects.equals(direction, row.getDirection()) && level == row.getLevel()
                    && Objects.equals(enabled, row.getEnabled()) && Objects.equals(source, row.getSource())
                    && Objects.equals(leaf, row.getLeaf()) && Objects.equals(remark, row.getRemark())
                    && "[]".equals(row.getUsedByJson());
            }
        }

        public List<AccountingSubjectVersionMapper.SystemSubjectPresetVersionRow> findCopyVersions(int year) {
            if (action != SystemSubjectPresetAction.COPY_DRAFT || auditPhase != AuditPhase.NONE || year < 1
                || copyLockAttempted && year != lockedYear) throw auditFailure();
            core.checkCurrentAction();
            requireAuditSession();
            var rows = auditSessions.getMapper(AccountingSubjectVersionMapper.class).findSystemPresetVersions(this, year);
            requireAuditSession();
            if (rows == null) throw auditFailure();
            if (copyLockAttempted && lockedVersion != null) {
                var codes = new java.util.HashSet<String>();
                for (var row : rows) {
                    if (row == null || row.year() != year || row.versionCode() == null
                        || !codes.add(row.versionCode())) throw auditFailure();
                }
                if (!codes.contains(lockedVersion)) throw auditFailure();
                copyExistingVersions = Set.copyOf(codes);
            }
            return rows;
        }

        public List<AccountingSubjectVersionMapper.SystemSubjectPresetVersionRow> lockCopyVersion(
            int year, String versionCode) {
            if (action != SystemSubjectPresetAction.COPY_DRAFT || auditPhase != AuditPhase.NONE
                || copyLockAttempted || year < 1 || versionCode == null || versionCode.isBlank()) throw auditFailure();
            core.checkCurrentAction();
            requireAuditSession();
            copyLockAttempted = true;
            var rows = auditSessions.getMapper(AccountingSubjectVersionMapper.class)
                .lockSystemPresetVersionForCopy(this, year, versionCode);
            requireAuditSession();
            if (rows == null || rows.size() > 1) throw auditFailure();
            if (!rows.isEmpty()) {
                var row = rows.getFirst();
                if (row == null || row.year() != year || !versionCode.equals(row.versionCode())
                    || row.status() == null || row.status().isBlank()) throw auditFailure();
                lockedYear = year;
                lockedVersion = row.versionCode();
                lockedStatus = row.status();
                copySourceCreatedAtIso = row.originalCreatedAtIso();
            }
            return rows;
        }

        public List<AccountingSubjectRow> findCopySubjects(int year, String versionCode) {
            if (action != SystemSubjectPresetAction.COPY_DRAFT || auditPhase != AuditPhase.NONE
                || lockedVersion == null || copyExistingVersions == null || copySourceSubjects != null
                || year != lockedYear || !lockedVersion.equals(versionCode)) throw auditFailure();
            core.checkCurrentAction();
            requireAuditSession();
            var rows = auditSessions.getMapper(AccountingSubjectMapper.class).findSystemPresetSubjects(this, year, versionCode);
            requireAuditSession();
            if (rows == null) throw auditFailure();
            var facts = new java.util.ArrayList<CopySubjectFact>(rows.size());
            var codes = new java.util.HashSet<String>();
            for (var row : rows) {
                if (row == null || row.getYear() != year || !versionCode.equals(row.getVersionCode())
                    || row.getSubjectCode() == null || row.getSubjectCode().isBlank() || !codes.add(row.getSubjectCode())
                    || !(Integer.valueOf(0).equals(row.getEnabled()) || Integer.valueOf(1).equals(row.getEnabled()))
                    || !(Integer.valueOf(0).equals(row.getLeaf()) || Integer.valueOf(1).equals(row.getLeaf()))) {
                    throw auditFailure();
                }
                facts.add(new CopySubjectFact(row.getSubjectCode(), row.getParentCode(), row.getSubjectName(),
                    row.getCategory(), row.getDirection(), row.getLevel(), row.getEnabled(), row.getSource(),
                    row.getLeaf(), row.getRemark(), row.getUsedByJson()));
            }
            copySourceSubjects = List.copyOf(facts);
            return rows;
        }

        public record CopySourceUsage(String subjectCode, String usedByJson) { }
        public record CopySourceAuditFacts(String createdAtIso, List<CopySourceUsage> subjects) { }

        public CopySourceAuditFacts copySourceAuditFacts() {
            if (action != SystemSubjectPresetAction.COPY_DRAFT || auditPhase != AuditPhase.REQUIRED
                || !copyComplete()) throw auditFailure();
            requireAuditBinding();
            var subjects = copySourceSubjects.stream()
                .map(subject -> new CopySourceUsage(subject.code(), subject.usedByJson())).toList();
            return new CopySourceAuditFacts(copySourceCreatedAtIso, subjects);
        }

        public List<?> findCopyChanges(int year) {
            if (action != SystemSubjectPresetAction.COPY_DRAFT || auditPhase != AuditPhase.REQUIRED
                || !copyContentsVerified || copyHistoryRead || year != lockedYear) throw auditFailure();
            core.checkCurrentAction();
            requireAuditBinding();
            requireAuditSession();
            List<?> rows = auditSessions.getMapper(AccountingSubjectMapper.class).findSystemPresetCopyChanges(this, year);
            requireAuditSession();
            if (rows == null) throw auditFailure();
            copyHistoryRead = true;
            return rows;
        }

        public List<AccountingSubjectVersionMapper.SystemSubjectPresetVersionRow> lockStatusVersion(
            int year, String versionCode) {
            if (auditPhase != AuditPhase.NONE || statusLockAttempted || year < 1
                || versionCode == null || versionCode.isBlank()
                || (action != SystemSubjectPresetAction.PUBLISH && action != SystemSubjectPresetAction.CANCEL_PUBLISH
                    && action != SystemSubjectPresetAction.DRAFT_CONTENT && !canMaintainDraft())) {
                throw auditFailure();
            }
            core.checkCurrentAction();
            requireAuditSession();
            statusLockAttempted = true;
            var rows = auditSessions.getMapper(AccountingSubjectVersionMapper.class)
                .lockSystemPresetVersionForStatusChange(this, year, versionCode);
            requireAuditSession();
            if (rows == null || rows.size() > 1) throw auditFailure();
            if (!rows.isEmpty()) {
                var row = rows.getFirst();
                if (row == null || row.year() != year || !versionCode.equals(row.versionCode())
                    || row.status() == null || row.status().isBlank()) throw auditFailure();
                lockedYear = year;
                lockedVersion = row.versionCode();
                lockedStatus = row.status();
                lockedStatusVersion = row;
            }
            return rows;
        }

        public int updateStatusVersion(int year, String versionCode, String status) {
            if (auditPhase != AuditPhase.REQUIRED || lockedStatusVersion == null
                || year != lockedYear || !lockedVersion.equals(versionCode) || statusUpdatePending
                || auditUpdateClaimed
                || !(action == SystemSubjectPresetAction.PUBLISH
                        && !"已发布".equals(lockedStatus) && "已发布".equals(status)
                    || action == SystemSubjectPresetAction.CANCEL_PUBLISH
                        && "已发布".equals(lockedStatus) && "已取消发布".equals(status))) {
                throw auditFailure();
            }
            try {
                core.checkCurrentAction();
                requireAuditBinding();
                requireAuditSession();
                statusUpdatePending = true;
                var mapper = auditSessions.getMapper(AccountingSubjectVersionMapper.class);
                int affected = mapper.updateSystemPresetVersionStatus(this, year, versionCode, status);
                if (!auditUpdateClaimed || affected != 1) throw auditFailure();
                requireAuditBinding();
                requireAuditSession();
                var written = mapper.lockSystemPresetVersionForStatusChange(this, year, versionCode);
                var expected = new AccountingSubjectVersionMapper.SystemSubjectPresetVersionRow(year, versionCode, status,
                    lockedStatusVersion.effectiveYears(), lockedStatusVersion.autoReuse(), lockedStatusVersion.originalCreatedAtIso());
                if (written == null || written.size() != 1 || !expected.equals(written.getFirst())) throw auditFailure();
                requireAuditBinding();
                requireAuditSession();
                writtenStatusVersion = written.getFirst();
                return affected;
            } catch (RuntimeException | Error failure) {
                auditValid = false;
                throw failure;
            } finally {
                statusUpdatePending = false;
            }
        }

        public void writeDraftSubject(AccountingSubjectRow subject, AccountingSubjectRow changedParent, boolean insert,
            AccountingSubjectMapper.SystemPresetCopyChange change) {
            if (action != SystemSubjectPresetAction.DRAFT_CONTENT || auditPhase != AuditPhase.NONE
                || !"草稿".equals(lockedStatus) || !isLockedDraftRow(subject)
                || changedParent != null && (!insert || !isLockedDraftRow(changedParent)
                    || !changedParent.getSubjectCode().equals(subject.getParentCode()))
                || change == null || change.year() != lockedYear || !lockedVersion.equals(change.versionCode())
                || !subject.getSubjectCode().equals(change.subjectCode())
                || !Long.toString(core.binding.principal.userId()).equals(change.operator())) throw auditFailure();
            // 版本锁与发布共用，科目、变更历史或平台审计任一未提交都回滚。
            registerRequiredAudit();
            var mapper = auditSessions.getMapper(AccountingSubjectMapper.class);
            if (changedParent != null) {
                performDraftWrite(BusinessTableAccess.update("system_accounting_subject_template"),
                    () -> mapper.updateSystemPresetDraftSubject(this, changedParent));
            }
            performDraftWrite(insert ? BusinessTableAccess.insert("system_accounting_subject_template")
                : BusinessTableAccess.update("system_accounting_subject_template"),
                () -> insert ? mapper.insertSystemPresetSubjects(this, List.of(subject))
                    : mapper.updateSystemPresetDraftSubject(this, subject));
            performDraftWrite(BusinessTableAccess.insert("platform_system_subject_change"),
                () -> mapper.insertSystemPresetCopyChange(this, change));
            draftChangedCode = subject.getSubjectCode();
        }

        private boolean isLockedDraftRow(AccountingSubjectRow row) {
            return row != null && row.getYear() == lockedYear && lockedVersion.equals(row.getVersionCode())
                && row.getSubjectCode() != null && !row.getSubjectCode().isBlank();
        }

        private void performDraftWrite(BusinessTableAccess access, java.util.function.IntSupplier operation) {
            requireAuditBinding();
            requireAuditSession();
            core.checkCurrentAction();
            pendingDraftWrite = access;
            draftWriteClaimed = false;
            try {
                if (operation.getAsInt() != 1 || !draftWriteClaimed) throw auditFailure();
                requireAuditSession();
            } finally {
                pendingDraftWrite = null;
            }
        }

        public AccountingSubjectVersionMapper.SystemSubjectPresetVersionRow getWrittenStatusVersion() {
            if (auditPhase != AuditPhase.REQUIRED || writtenStatusVersion == null) throw auditFailure();
            requireAuditBinding();
            requireAuditSession();
            return writtenStatusVersion;
        }

        public AccountingSubjectVersionMapper.SystemSubjectPresetVersionRow getLockedStatusVersion() {
            if (auditPhase != AuditPhase.REQUIRED || lockedStatusVersion == null || writtenStatusVersion == null) {
                throw auditFailure();
            }
            requireAuditBinding();
            requireAuditSession();
            return lockedStatusVersion;
        }

        public record FixedPublicationResult(AccountingSubjectVersionMapper.SystemSubjectPresetVersionRow version,
            boolean created) {}

        public static final class FixedTargetOccupied extends RuntimeException {
            private FixedTargetOccupied(org.springframework.dao.DuplicateKeyException cause) { super(cause); }
        }

        public FixedPublicationResult publishFixed(com.fms.subject.AccountingSubjectService.FixedSystemPresetWrite plan,
            boolean mayCreate) {
            if (action != SystemSubjectPresetAction.FIXED_PUBLISH || auditPhase != AuditPhase.NONE
                || fixedPublication != null || plan == null) throw auditFailure();
            try {
                core.checkCurrentAction();
                requireAuditSession();
                fixedPublication = plan;
                var versions = auditSessions.getMapper(AccountingSubjectVersionMapper.class);
                var subjects = auditSessions.getMapper(AccountingSubjectMapper.class);
                int year = plan.year();
                String code = plan.versionCode();
                var existing = versions.lockSystemPresetVersionForStatusChange(this, year, code);
                if (existing == null || existing.size() > 1) throw auditFailure();
                if (!existing.isEmpty()) {
                    var version = existing.getFirst();
                    plan.verifyReadback(version, subjects.findSystemPresetSubjects(this, year, code), false);
                    core.checkCurrentAction();
                    requireAuditSession();
                    return new FixedPublicationResult(version, false);
                }
                if (!mayCreate) throw plan.conflict();

                registerRequiredAudit();
                // 先取得年版主键，再沿该确切目标锁查无归属正文及历史。
                try {
                    insertFixed(CopyWrite.VERSION, 1, () -> versions.insertSystemPresetCopyVersion(this, plan.version()));
                } catch (org.springframework.dao.DuplicateKeyException occupied) {
                    throw new FixedTargetOccupied(occupied);
                }
                if (subjects.hasFixedPresetOrphans(this, year, code)) throw plan.conflict();
                insertFixed(CopyWrite.SUBJECTS, plan.subjectCount(), () -> subjects.insertSystemPresetSubjects(this, plan.rows()));
                String actor = Long.toString(core.binding.principal.userId());
                for (var change : plan.changes(actor)) {
                    insertFixed(CopyWrite.CHANGE, 1, () -> subjects.insertSystemPresetCopyChange(this, change));
                }
                var written = versions.lockSystemPresetVersionForStatusChange(this, year, code);
                if (written == null || written.size() != 1) throw auditFailure();
                var version = written.getFirst();
                plan.verifyReadback(version, subjects.findSystemPresetSubjects(this, year, code), true);
                requireAuditBinding();
                requireAuditSession();
                fixedPublicationVerified = true;
                return new FixedPublicationResult(version, true);
            } catch (RuntimeException | Error failure) {
                auditValid = false;
                throw failure;
            }
        }

        private void insertFixed(CopyWrite table, int count, java.util.function.IntSupplier insert) {
            core.checkCurrentAction();
            requireAuditBinding();
            requireAuditSession();
            copyWrite = table;
            copyWriteClaimed = false;
            try {
                if (insert.getAsInt() != count || !copyWriteClaimed) throw auditFailure();
                requireAuditBinding();
                requireAuditSession();
            } finally {
                copyWrite = CopyWrite.NONE;
            }
        }

        public void requireSuccessfulCopyAudit(String target) {
            if (action != SystemSubjectPresetAction.COPY_DRAFT || auditPhase != AuditPhase.NONE
                || !copyLockAttempted || lockedVersion == null || copyExistingVersions == null
                || copySourceSubjects == null || copySourceSubjects.isEmpty() || target == null
                || !target.startsWith("SYS-") || !target.matches("[A-Za-z0-9_-]+")
                || copyExistingVersions.contains(target) || lockedVersion.equals(target)) throw auditFailure();
            copyTarget = target;
            registerRequiredAudit();
        }

        public int insertCopyVersion(AccountingSubjectVersionMapper.SystemPresetCopyVersion version) {
            if (action != SystemSubjectPresetAction.COPY_DRAFT || auditPhase != AuditPhase.REQUIRED
                || copyTarget == null || copyVersionWritten || copyWrite != CopyWrite.NONE || version == null
                || version.year() != lockedYear || !copyTarget.equals(version.versionCode())
                || !"草稿".equals(version.status()) || !String.valueOf(lockedYear).equals(version.effectiveYears())
                || !version.autoReuse() || version.originalCreatedAtIso() == null) throw auditFailure();
            try {
                if (!Instant.parse(version.originalCreatedAtIso()).toString().equals(version.originalCreatedAtIso())) {
                    throw auditFailure();
                }
                core.checkCurrentAction();
                requireAuditBinding();
                requireAuditSession();
                copyWrite = CopyWrite.VERSION;
                copyWriteClaimed = false;
                int affected = auditSessions.getMapper(AccountingSubjectVersionMapper.class)
                    .insertSystemPresetCopyVersion(this, version);
                if (!copyWriteClaimed || affected != 1) throw auditFailure();
                requireAuditBinding();
                requireAuditSession();
                copyWrittenVersion = version;
                copyVersionWritten = true;
                return affected;
            } catch (RuntimeException | Error failure) {
                auditValid = false;
                throw failure;
            } finally {
                copyWrite = CopyWrite.NONE;
            }
        }

        public int insertCopySubjects(List<AccountingSubjectRow> rows) {
            if (action != SystemSubjectPresetAction.COPY_DRAFT || auditPhase != AuditPhase.REQUIRED
                || !copyVersionWritten || copySubjectsWritten || copyWrite != CopyWrite.NONE
                || rows == null || rows.size() != copySourceSubjects.size()) throw auditFailure();
            try {
                for (int index = 0; index < rows.size(); index++) {
                    if (!copySourceSubjects.get(index).matches(rows.get(index), lockedYear, copyTarget)) throw auditFailure();
                }
                core.checkCurrentAction();
                requireAuditBinding();
                requireAuditSession();
                copyWrite = CopyWrite.SUBJECTS;
                copyWriteClaimed = false;
                int affected = auditSessions.getMapper(AccountingSubjectMapper.class)
                    .insertSystemPresetSubjects(this, rows);
                if (!copyWriteClaimed || affected != copySourceSubjects.size()) throw auditFailure();
                requireAuditBinding();
                requireAuditSession();
                copySubjectsWritten = true;
                return affected;
            } catch (RuntimeException | Error failure) {
                auditValid = false;
                throw failure;
            } finally {
                copyWrite = CopyWrite.NONE;
            }
        }

        public int insertCopyChange(AccountingSubjectMapper.SystemPresetCopyChange change) {
            if (action != SystemSubjectPresetAction.COPY_DRAFT || auditPhase != AuditPhase.REQUIRED
                || !copySubjectsWritten || copyContentsVerified || copyWrite != CopyWrite.NONE || change == null
                || copyChanges >= copySourceSubjects.size()) throw auditFailure();
            try {
                var subject = copySourceSubjects.get(copyChanges);
                if (change.year() != lockedYear || !copyTarget.equals(change.versionCode())
                    || !Objects.equals(subject.code(), change.subjectCode())
                    || !Objects.equals(subject.name(), change.subjectName())
                    || !Objects.equals(subject.category(), change.category()) || subject.level() != change.level()
                    || !Objects.equals(subject.parent(), change.parentCode())
                    || Integer.valueOf(1).equals(subject.leaf()) != change.leaf()
                    || Integer.valueOf(1).equals(subject.enabled()) != change.enabled()
                    || !Objects.equals(subject.direction(), change.direction())
                    || !"未配置".equals(change.auxiliaryRule())
                    || !"复制预置版本".equals(change.changeType())
                    || !("从 " + lockedVersion + " 复制形成新的系统预置科目版本").equals(change.changeSummary())
                    || !Long.toString(core.binding.principal.userId()).equals(change.operator())
                    || !"复制新建".equals(change.changeReason()) || change.effectiveAtIso() == null) {
                    throw auditFailure();
                }
                Instant.parse(change.effectiveAtIso());
                core.checkCurrentAction();
                requireAuditBinding();
                requireAuditSession();
                copyWrite = CopyWrite.CHANGE;
                copyWriteClaimed = false;
                int affected = auditSessions.getMapper(AccountingSubjectMapper.class)
                    .insertSystemPresetCopyChange(this, change);
                if (!copyWriteClaimed || affected != 1) throw auditFailure();
                requireAuditBinding();
                requireAuditSession();
                copyChanges++;
                return affected;
            } catch (RuntimeException | Error failure) {
                auditValid = false;
                throw failure;
            } finally {
                copyWrite = CopyWrite.NONE;
            }
        }

        public void verifyCopyResult() {
            if (action != SystemSubjectPresetAction.COPY_DRAFT || auditPhase != AuditPhase.REQUIRED
                || !copyVersionWritten || !copySubjectsWritten || copyContentsVerified
                || copyChanges != copySourceSubjects.size() || copyWrite != CopyWrite.NONE) throw auditFailure();
            try {
                core.checkCurrentAction();
                requireAuditBinding();
                requireAuditSession();
                var versions = auditSessions.getMapper(AccountingSubjectVersionMapper.class)
                    .findSystemPresetVersions(this, lockedYear);
                var matches = versions.stream().filter(row -> copyTarget.equals(row.versionCode())).toList();
                if (matches.size() != 1) throw auditFailure();
                var version = matches.getFirst();
                if (version.year() != lockedYear || !copyWrittenVersion.status().equals(version.status())
                    || !copyWrittenVersion.effectiveYears().equals(version.effectiveYears())
                    || !Integer.valueOf(1).equals(version.autoReuse())
                    || !copyWrittenVersion.originalCreatedAtIso().equals(version.originalCreatedAtIso())) {
                    throw auditFailure();
                }
                var rows = auditSessions.getMapper(AccountingSubjectMapper.class)
                    .findSystemPresetSubjects(this, lockedYear, copyTarget);
                if (rows == null || rows.size() != copySourceSubjects.size()) throw auditFailure();
                for (int index = 0; index < rows.size(); index++) {
                    if (!copySourceSubjects.get(index).matches(rows.get(index), lockedYear, copyTarget)) throw auditFailure();
                }
                requireAuditBinding();
                requireAuditSession();
                copyContentsVerified = true;
            } catch (RuntimeException | Error failure) {
                auditValid = false;
                throw failure;
            }
        }

        private boolean copyComplete() {
            return copyVersionWritten && copySubjectsWritten && copyContentsVerified && copyHistoryRead
                && copySourceSubjects != null && !copySourceSubjects.isEmpty()
                && copyChanges == copySourceSubjects.size();
        }

        public void requireSuccessfulAudit() {
            if (auditPhase != AuditPhase.NONE || !statusLockAttempted || lockedVersion == null
                || (action != SystemSubjectPresetAction.PUBLISH && action != SystemSubjectPresetAction.CANCEL_PUBLISH)) {
                throw auditFailure();
            }
            registerRequiredAudit();
        }

        private void registerRequiredAudit() {
            core.checkCurrentAction();
            requireAuditSession();
            if (!Integer.valueOf(TransactionDefinition.ISOLATION_READ_COMMITTED)
                    .equals(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel())
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly()
                || !(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes request)
                || request.getRequest() == null || request.getRequest().getRemoteAddr() == null
                || request.getRequest().getRemoteAddr().isBlank()) throw auditFailure();
            auditAuthentication = core.securityContext.getAuthentication();
            auditRequestAttributes = request;
            auditClientIp = request.getRequest().getRemoteAddr();
            auditPhase = AuditPhase.REQUIRED;
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                private boolean active = true;
                @Override public void suspend() { active = false; }
                @Override public void beforeCommit(boolean readOnly) {
                    var binding = core.binding;
                    if (readOnly || !active || !auditValid || auditPhase != AuditPhase.SUCCEEDED
                        || Thread.currentThread() != binding.owner
                        || !TransactionSynchronizationManager.isActualTransactionActive()
                        || !TransactionSynchronizationManager.isSynchronizationActive()
                        || TransactionSynchronizationManager.isCurrentTransactionReadOnly()
                        || !Integer.valueOf(TransactionDefinition.ISOLATION_READ_COMMITTED)
                            .equals(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel())
                        || TransactionSynchronizationManager.getResource(binding.source) != binding.holder
                        || !binding.holder.isSynchronizedWithTransaction()
                        || binding.holder.getConnection() != binding.connection
                        || SecurityContextHolder.getContext() != core.securityContext
                        || core.securityContext.getAuthentication() != auditAuthentication
                        || RequestContextHolder.getRequestAttributes() != auditRequestAttributes
                        || !(auditRequestAttributes instanceof ServletRequestAttributes servlet)
                        || servlet.getRequest() == null
                        || !auditClientIp.equals(servlet.getRequest().getRemoteAddr())
                        || TransactionSynchronizationManager.getSynchronizations().stream().noneMatch(item -> item == this)
                        || TransactionSynchronizationManager.getSynchronizations().stream().noneMatch(item -> item == binding)) {
                        throw actionFailure();
                    }
                }
            });
        }

        private void appendAudit(com.fms.subject.AccountingSubjectService.SystemSubjectPresetAuditIntent intent,
            SystemSubjectCopyArchive archive) {
            try {
                boolean sourceConfirmed = intent != null && switch (action) {
                    case COPY_DRAFT -> copyComplete() && intent.isForCopy(this, lockedYear, lockedVersion, lockedStatus,
                        copyTarget, copySourceSubjects.size());
                    case DRAFT_CONTENT -> draftChangedCode != null
                        && intent.isForDraft(this, lockedYear, lockedVersion, draftChangedCode);
                    case FIXED_PUBLISH -> fixedPublicationVerified && intent.isForFixed(this, fixedPublication);
                    default -> writtenStatusVersion != null
                        && intent.isFor(this, lockedYear, lockedVersion, lockedStatus, writtenStatusVersion.status());
                };
                if (auditPhase != AuditPhase.REQUIRED || !sourceConfirmed) throw auditFailure();
                core.checkCurrentAction();
                requireAuditBinding();
                requireAuditSession();
                if (auditIdentities == null) throw auditFailure();
                var actor = auditIdentities.requireCurrentSubjectPresetAuditActor(this);
                var principal = core.binding.principal;
                String target = intent.targetCode();
                var encoder = java.nio.charset.StandardCharsets.UTF_8.newEncoder();
                if (principal.userId() <= 0 || principal.username() == null || principal.username().isBlank()
                    || actor == null || !Long.valueOf(principal.userId()).equals(actor.userId())
                    || !principal.username().equals(actor.username()) || !auditClientIp.equals(actor.clientIp())
                    || !encoder.canEncode(actor.username()) || !encoder.canEncode(auditClientIp)
                    || actor.realName() != null && !encoder.canEncode(actor.realName())
                    || auditClientIp.codePointCount(0, auditClientIp.length()) > 128
                    || target == null || target.isBlank() || !encoder.canEncode(target)
                    || !((action == SystemSubjectPresetAction.PUBLISH || action == SystemSubjectPresetAction.FIXED_PUBLISH)
                            && "系统科目预置版本发布".equals(intent.actionType())
                        || action == SystemSubjectPresetAction.CANCEL_PUBLISH
                            && "系统科目预置版本取消发布".equals(intent.actionType())
                        || action == SystemSubjectPresetAction.COPY_DRAFT
                            && "系统科目预置草稿复制".equals(intent.actionType())
                        || action == SystemSubjectPresetAction.DRAFT_CONTENT
                            && "系统科目预置草稿维护".equals(intent.actionType()))
                    || intent.occurredAtIso() == null || intent.occurredAtIso().length() != 20
                    || !Instant.parse(intent.occurredAtIso()).toString().equals(intent.occurredAtIso())) {
                    throw auditFailure();
                }
                com.fms.audit.TenantAuditEventRow.requireJsonObject(intent.beforeState());
                com.fms.audit.TenantAuditEventRow.requireJsonObject(intent.afterState());
                byte[] username = actor.username().getBytes(java.nio.charset.StandardCharsets.UTF_8);
                byte[] targetCode = target.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                if (username.length > 256 || targetCode.length > 512) throw auditFailure();
                var mapper = auditSessions.getMapper(PlatformSubjectPresetAuditMapper.class);
                auditPhase = AuditPhase.ALLOCATING;
                java.math.BigInteger id = mapper.allocateId(this);
                if (!auditAllocationClaimed || id == null || id.signum() <= 0 || id.bitLength() > 63) {
                    throw auditFailure();
                }
                var currentActor = auditIdentities.requireCurrentSubjectPresetAuditActor(this);
                if (!Objects.equals(actor.userId(), currentActor.userId())
                    || !actor.username().equals(currentActor.username())
                    || !Objects.equals(actor.realName(), currentActor.realName())
                    || !actor.clientIp().equals(currentActor.clientIp())) throw auditFailure();
                requireAuditBinding();
                requireAuditSession();
                byte[] sourceNamespace = null;
                byte[] sourceEventKey = null;
                byte[] sourceIdentityHash = null;
                Integer sourceSubeventPresent = null;
                String occurredAt = intent.occurredAtIso();
                if (action == SystemSubjectPresetAction.COPY_DRAFT) {
                    // 新插入且已逐项读回的年度版本保留其主键。发布与取消发布只改状态，不释放版本身份。
                    var identity = new com.fms.audit.TenantBusinessAuditPort.AuditEventIdentity(COPY_AUDIT_NAMESPACE,
                        copyWrittenVersion.year() + "/" + copyWrittenVersion.versionCode(), null);
                    sourceNamespace = identity.sourceNamespace().getBytes(java.nio.charset.StandardCharsets.US_ASCII);
                    sourceEventKey = identity.eventKey().getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    sourceIdentityHash = identity.candidateHash("PLATFORM", "1");
                    sourceSubeventPresent = 0;
                    String createdAt = Instant.parse(copyWrittenVersion.originalCreatedAtIso())
                        .truncatedTo(java.time.temporal.ChronoUnit.SECONDS).toString();
                    if (!createdAt.equals(occurredAt)) throw auditFailure();
                }
                auditRow = new PlatformSubjectPresetAuditMapper.Row(id.longValueExact(), currentActor.userId(),
                    username, currentActor.realName(), auditClientIp, intent.actionType(), targetCode,
                    intent.beforeState(), intent.afterState(), occurredAt, sourceNamespace, sourceEventKey,
                    sourceSubeventPresent, sourceIdentityHash);
                core.managementAuditSealed = true;
                auditPhase = AuditPhase.FROZEN;
                List<Integer> guards = mapper.lockIdentity(this);
                if (!auditLockClaimed || !List.of(1).equals(guards)) throw auditFailure();
                requireAuditBinding();
                requireAuditSession();
                auditPhase = AuditPhase.LOCKED;
                var row = auditRow;
                Long originalEventId = null;
                if (row.sourceEventKey() != null) {
                    if (archive == null) throw auditFailure();
                    originalEventId = archive.prepared.reusableSubjectCopy(this, row, archive.source,
                        cursor -> mapper.candidates(this, row, cursor));
                }
                if (originalEventId == null
                    && (mapper.append(this, row) != 1 || auditPhase != AuditPhase.APPENDING)) throw auditFailure();
                requireAuditBinding();
                requireAuditSession();
                auditPhase = AuditPhase.SUCCEEDED;
            } catch (RuntimeException | Error failure) {
                auditValid = false;
                throw failure;
            }
        }

        private void requireSourceOpen() {
            if (auditPhase != AuditPhase.NONE && auditPhase != AuditPhase.REQUIRED) throw auditFailure();
        }

        private void requireAuditBinding() {
            core.requireBound();
            if (SecurityContextHolder.getContext() != core.securityContext
                || core.securityContext.getAuthentication() != auditAuthentication
                || RequestContextHolder.getRequestAttributes() != auditRequestAttributes
                || !(auditRequestAttributes instanceof ServletRequestAttributes request)
                || request.getRequest() == null || !auditClientIp.equals(request.getRequest().getRemoteAddr())
                || !Integer.valueOf(TransactionDefinition.ISOLATION_READ_COMMITTED)
                    .equals(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel())) throw auditFailure();
        }

        private void requireAuditSession() {
            core.requireBound();
            if (auditSessions == null || auditSessions.getExecutorType() != org.apache.ibatis.session.ExecutorType.SIMPLE) {
                throw auditFailure();
            }
            var environment = auditSessions.getSqlSessionFactory().getConfiguration().getEnvironment();
            if (environment == null || environment.getDataSource() != core.binding.source
                || !(environment.getTransactionFactory() instanceof org.mybatis.spring.transaction.SpringManagedTransactionFactory)
                || auditSessions.getConnection() != core.binding.connection) throw auditFailure();
        }

        private TenantLifecycleFenceException auditFailure() {
            auditValid = false;
            core.close();
            return actionFailure();
        }

        public static SystemSubjectPresetScope requireForSql(SystemSubjectPresetScope scope,
            BusinessTableAccess... access) {
            if (scope == null || access == null || access.length == 0) throw actionFailure();
            scope.requireSourceOpen();
            boolean statusUpdate = false;
            CopyWrite requestedCopyWrite = CopyWrite.NONE;
            for (BusinessTableAccess item : access) {
                if (scope.action == SystemSubjectPresetAction.DRAFT_CONTENT && item != null
                    && item.operation() != BusinessSqlOperation.SELECT) {
                    if (access.length != 1 || scope.auditPhase != AuditPhase.REQUIRED
                        || !item.equals(scope.pendingDraftWrite) || scope.draftWriteClaimed) throw scope.auditFailure();
                    scope.draftWriteClaimed = true;
                }
                if (item != null && item.equals(BusinessTableAccess.update("platform_system_subject_version"))) {
                    if (scope.auditPhase != AuditPhase.REQUIRED || !scope.statusUpdatePending
                        || scope.auditUpdateClaimed) throw scope.auditFailure();
                    statusUpdate = true;
                }
                if ((scope.action == SystemSubjectPresetAction.COPY_DRAFT || scope.action == SystemSubjectPresetAction.FIXED_PUBLISH)
                    && item != null && item.operation() == BusinessSqlOperation.INSERT) {
                    CopyWrite requested = switch (item.logicalTable()) {
                        case "platform_system_subject_version" -> CopyWrite.VERSION;
                        case "system_accounting_subject_template" -> CopyWrite.SUBJECTS;
                        case "platform_system_subject_change" -> CopyWrite.CHANGE;
                        default -> throw scope.auditFailure();
                    };
                    if (scope.auditPhase != AuditPhase.REQUIRED || scope.copyWrite != requested
                        || scope.copyWriteClaimed || requestedCopyWrite != CopyWrite.NONE) throw scope.auditFailure();
                    requestedCopyWrite = requested;
                }
            }
            scope.core.claim(ActionSql.SUBJECT_SYSTEM_PRESET, access);
            if (statusUpdate) scope.auditUpdateClaimed = true;
            if (requestedCopyWrite != CopyWrite.NONE) scope.copyWriteClaimed = true;
            return scope;
        }

        public static SystemSubjectPresetScope requireForAuditAllocation(SystemSubjectPresetScope scope) {
            if (scope == null) throw actionFailure();
            scope.requireAuditBinding();
            if (scope.auditPhase != AuditPhase.ALLOCATING || scope.auditAllocationClaimed) throw scope.auditFailure();
            scope.auditAllocationClaimed = true;
            return scope;
        }

        public static SystemSubjectPresetScope requireForAuditIdentityLock(SystemSubjectPresetScope scope) {
            if (scope == null) throw actionFailure();
            scope.requireAuditBinding();
            if (scope.auditPhase != AuditPhase.FROZEN || scope.auditLockClaimed) throw scope.auditFailure();
            scope.auditLockClaimed = true;
            return scope;
        }

        public static SystemSubjectPresetScope requireForAuditInsert(SystemSubjectPresetScope scope,
            PlatformSubjectPresetAuditMapper.Row row) {
            if (scope == null) throw actionFailure();
            scope.requireAuditBinding();
            if (scope.auditPhase != AuditPhase.LOCKED || scope.auditRow != row) throw scope.auditFailure();
            scope.auditPhase = AuditPhase.APPENDING;
            return scope;
        }

        public static SystemSubjectPresetScope requireForAuditComparison(SystemSubjectPresetScope scope,
            PlatformSubjectPresetAuditMapper.Row row) {
            if (scope == null) throw actionFailure();
            scope.requireAuditBinding();
            if (scope.auditPhase != AuditPhase.LOCKED || scope.auditRow != row || row == null
                || row.sourceEventKey() == null) throw scope.auditFailure();
            return scope;
        }
    }

    public static final class SubjectInitializationScope implements AutoCloseable {
        private final ActionCore core;
        private final boolean readOnly;
        private SubjectInitializationScope(ActionCore core) { this(core, false); }
        private SubjectInitializationScope(ActionCore core, boolean readOnly) {
            this.core = core;
            this.readOnly = readOnly;
        }
        public String getTenantCode() { return core.tenant(); }
        public long getActorUserId() { return core.actorUserId(); }
        public String getTable(BusinessTableAccess access) {
            if (access == null || readOnly && access.operation() != BusinessSqlOperation.SELECT
                || !core.purpose.allowsSubjectSql(access.logicalTable(), access.operation())) {
                throw actionFailure();
            }
            return core.table(ActionSql.SUBJECT_INITIALIZATION, access.logicalTable(), access.operation());
        }
        public String getSystemTable(BusinessTableAccess access) {
            if (readOnly || core.periodParentScope != null || access == null || access.operation() != BusinessSqlOperation.SELECT) {
                throw actionFailure();
            }
            return core.subjectPresetSourceTable(access.logicalTable());
        }
        public void requireWriteYear(int year) {
            core.checkCurrentAction();
            if (year < 1 || ((core.periodParentScope != null || core.initializationParentScope != null)
                && core.year != year)) throw actionFailure();
        }
        public void requireManualInitializationYear(int year) {
            if (core.initializationParentScope == null) throw actionFailure();
            requireWriteYear(year);
        }
        public void checkCurrentAction() { core.checkCurrentAction(); }
        public void beforeSql() { core.beforeSql(); }
        public void afterSql() { core.afterSql(); }
        @Override public void close() { core.close(); }
        public static SubjectInitializationScope requireForSql(SubjectInitializationScope scope,
            BusinessTableAccess... access) {
            if (scope == null || access == null || access.length == 0) throw actionFailure();
            if (scope.readOnly && Arrays.stream(access).anyMatch(item -> item == null || item.operation() != BusinessSqlOperation.SELECT)) {
                throw actionFailure();
            }
            scope.core.claim(ActionSql.SUBJECT_INITIALIZATION, access);
            return scope;
        }
        public static SubjectInitializationScope requireForPresetSourceSql(SubjectInitializationScope scope,
            BusinessTableAccess... access) {
            if (scope == null || scope.readOnly || access == null || access.length == 0) throw actionFailure();
            scope.core.claim(ActionSql.SUBJECT_PRESET_SOURCE, access);
            return scope;
        }
    }

    public static final class SubjectReferenceReadScope implements AutoCloseable {
        private final ActionCore core;
        private SubjectReferenceReadScope(ActionCore core) { this.core = core; }
        public String getTenantCode() { return core.tenant(); }
        public String getAccountingSubjectTable() {
            return getTable("accounting_subject");
        }
        public String getTable(String logicalTable) {
            if (!SUBJECT_REFERENCE_READ_TABLES.contains(logicalTable)) throw actionFailure();
            return core.table(ActionSql.SUBJECT_REFERENCE_READ, logicalTable, BusinessSqlOperation.SELECT);
        }
        public void checkCurrentAction() { core.checkCurrentAction(); }
        public void beforeSql() { core.beforeSql(); }
        public void afterSql() { core.afterSql(); }
        @Override public void close() { core.close(); }
        public static SubjectReferenceReadScope requireForSql(SubjectReferenceReadScope scope) {
            return requireForSql(scope, BusinessTableAccess.select("accounting_subject"));
        }
        public static SubjectReferenceReadScope requireForSql(SubjectReferenceReadScope scope,
            BusinessTableAccess... accesses) {
            if (scope == null) throw actionFailure();
            if (accesses == null || accesses.length == 0) throw actionFailure();
            scope.core.claim(ActionSql.SUBJECT_REFERENCE_READ, accesses);
            return scope;
        }
    }

    public static final class ReportReadScope implements AutoCloseable {
        private final ActionCore core;
        private ReportReadScope(ActionCore core) { this.core = core; }
        public String getTenantCode() { return core.tenant(); }
        public String getInitialBalanceComboTable() { return getTable(BusinessTableAccess.select("initial_balance_combo")); }
        public String getInitialBalanceComboValueTable() { return getTable(BusinessTableAccess.select("initial_balance_combo_value")); }
        public String getTable(BusinessTableAccess access) {
            if (access == null) throw actionFailure();
            String table = access.logicalTable();
            return table.startsWith("platform_")
                ? core.platformTable(ActionSql.ENTERPRISE, table, access.operation())
                : core.table(ActionSql.ENTERPRISE, table, access.operation());
        }
        public String getReportTemplateTable() { return core.table(ActionSql.ENTERPRISE, "report_template"); }
        public String getReportTemplateLineTable() { return core.table(ActionSql.ENTERPRISE, "report_template_line"); }
        public String getReportTemplateVersionTable() { return core.table(ActionSql.ENTERPRISE, "report_template_version"); }
        public String getReportGenerationRuleTable() { return core.table(ActionSql.ENTERPRISE, "report_generation_rule"); }
        public String getCashFlowManualItemTable() { return core.table(ActionSql.ENTERPRISE, "cash_flow_manual_item"); }
        public String getPlatformSystemReportTemplateTable() {
            return core.platformTable(ActionSql.ENTERPRISE, "platform_system_report_template");
        }
        public String getPlatformSystemReportTemplateLineTable() {
            return core.platformTable(ActionSql.ENTERPRISE, "platform_system_report_template_line");
        }
        public String getPlatformSystemReportTemplateVersionTable() {
            return core.platformTable(ActionSql.ENTERPRISE, "platform_system_report_template_version");
        }
        public String getFinancialReportSnapshotTable() {
            return core.table(ActionSql.ENTERPRISE, "financial_report_snapshot");
        }
        public String getFinancialReportEventTable() {
            return core.table(ActionSql.ENTERPRISE, "financial_report_event");
        }
        public void checkCurrentAction() { core.checkCurrentAction(); }
        public void beforeSql() { core.beforeSql(); }
        public void afterSql() { core.afterSql(); }
        @Override public void close() { core.close(); }
        public static ReportReadScope requireForSql(ReportReadScope scope) {
            if (scope == null) throw actionFailure();
            scope.core.claimUnspecified();
            return scope;
        }
        public static ReportReadScope requireForSql(ReportReadScope scope, BusinessTableAccess... access) {
            if (scope == null) throw actionFailure();
            scope.core.claim(ActionSql.ENTERPRISE, access);
            return scope;
        }
    }

    public static final class ReportWriteScope implements AutoCloseable {
        private final TenantBusinessActionCore core;
        private final InitializationWriteScope initializationParent;
        private final TenantQueryModels.InitializationComponent initializationComponent;
        private ReportWriteScope(TenantBusinessActionCore core) { this(core, null, null); }
        private ReportWriteScope(TenantBusinessActionCore core, InitializationWriteScope initializationParent,
            TenantQueryModels.InitializationComponent initializationComponent) {
            this.core = core;
            this.initializationParent = initializationParent;
            this.initializationComponent = initializationComponent;
        }
        public void requireManualInitialization() {
            if (initializationParent == null || initializationParent.core.binding != core.binding
                || initializationParent.core.writeRoute != core.writeRoute) throw actionFailure();
            requireInitializationReportComponent(initializationParent, initializationComponent);
        }
        public void rejectChangedRetrySource() {
            requireManualInitialization();
            initializationParent.rejectChangedRetrySource();
        }
        public void rejectUnverifiedRetrySource() {
            requireManualInitialization();
            if (initializationParent.isRetry()) throw TenantInitializationOperation.unavailable();
        }
        public String getTenantCode() { return core.tenant(); }
        public String getInitialBalanceComboTable() { return getTable(BusinessTableAccess.select("initial_balance_combo")); }
        public String getInitialBalanceComboValueTable() { return getTable(BusinessTableAccess.select("initial_balance_combo_value")); }
        public String getTable(BusinessTableAccess access) {
            if (access == null) throw actionFailure();
            String table = access.logicalTable();
            return table.startsWith("platform_")
                ? core.platformTable(table, access.operation())
                : core.table(table, access.operation());
        }
        public String getReportTemplateTable() { return core.table("report_template"); }
        public String getReportTemplateLineTable() { return core.table("report_template_line"); }
        public String getReportTemplateVersionTable() { return core.table("report_template_version"); }
        public String getReportGenerationRuleTable() { return core.table("report_generation_rule"); }
        public String getFinancialReportSnapshotTable() { return core.table("financial_report_snapshot"); }
        public String getFinancialReportEventTable() { return core.table("financial_report_event"); }
        public String getCashFlowManualItemTable() { return core.table("cash_flow_manual_item"); }
        public String getCashFlowManualItemChangeTable() { return core.table("cash_flow_manual_item_change"); }
        public String getPlatformSystemReportTemplateTable() {
            return core.platformTable("platform_system_report_template");
        }
        public String getPlatformSystemReportTemplateLineTable() {
            return core.platformTable("platform_system_report_template_line");
        }
        public String getPlatformSystemReportTemplateVersionTable() {
            return core.platformTable("platform_system_report_template_version");
        }
        public void checkCurrentAction() { core.checkCurrentAction(); }
        public void beforeSql() { core.beforeSql(); }
        public void afterSql() { core.afterSql(); }
        @Override public void close() { core.close(); }
        public static ReportWriteScope requireForSql(ReportWriteScope scope) {
            if (scope == null) throw actionFailure();
            throw scope.core.claimUnspecified();
        }
        public static ReportWriteScope requireForSql(ReportWriteScope scope, BusinessTableAccess... access) {
            if (scope == null) throw actionFailure();
            if (scope.initializationParent != null) scope.requireManualInitialization();
            scope.core.claim(access);
            return scope;
        }
    }

    public static final class PeriodBusinessScope implements AutoCloseable {
        private final TenantBusinessActionCore core;
        private final PeriodBusinessAction action;
        private final YearMonth manualOpeningPeriod;
        private final InitializationWriteScope carryInitializationParent;
        private PeriodBusinessScope(TenantBusinessActionCore core, PeriodBusinessAction action) {
            this(core, action, null);
        }
        private PeriodBusinessScope(TenantBusinessActionCore core, PeriodBusinessAction action, YearMonth manualOpeningPeriod) {
            this(core, action, manualOpeningPeriod, null);
        }
        private PeriodBusinessScope(TenantBusinessActionCore core, PeriodBusinessAction action, YearMonth manualOpeningPeriod,
            InitializationWriteScope carryInitializationParent) {
            this.core = core;
            this.action = action;
            this.manualOpeningPeriod = manualOpeningPeriod;
            this.carryInitializationParent = carryInitializationParent;
        }
        public void requireManualOpeningPeriod(YearMonth bookStart) {
            if (action != PeriodBusinessAction.MANUAL_INITIALIZATION || manualOpeningPeriod == null
                || !manualOpeningPeriod.equals(bookStart)) throw actionFailure();
            core.checkCurrentAction();
        }
        public String getTenantCode() { return core.tenant(); }
        public String getTable(BusinessTableAccess access) {
            if (access == null) throw actionFailure();
            return core.table(access.logicalTable(), access.operation());
        }
        public void checkCurrentAction() { core.checkCurrentAction(); }
        public void requireCarryForwardAdoption() {
            if (action != PeriodBusinessAction.PRESET_ADOPT || core.writeRoute == null && core.creationContext == null) {
                throw actionFailure();
            }
            if (carryInitializationParent != null) {
                carryInitializationParent.requireInitializationComponentAccess(TenantQueryModels.InitializationComponent.CARRY_FORWARD_RULES);
            }
            core.checkCurrentAction();
        }
        public void requireManualCarryForwardInitialization() {
            if (carryInitializationParent == null) throw actionFailure();
            requireCarryForwardAdoption();
        }
        public void requireNewCarryForwardAuxiliaryMapping() {
            requireCarryForwardAdoption();
            // 未选辅助维度时仍可复用已存在的合格映射，但不能通过结转依赖隐式新建。
            if (carryInitializationParent != null
                && !carryInitializationParent.requested.contains(TenantQueryModels.InitializationComponent.AUXILIARY_TYPES)) {
                throw new BusinessException(52033, "所选结转规则需要新增辅助核算映射，请先选择辅助核算维度", HttpStatus.CONFLICT);
            }
        }
        public String getCarryForwardCreationOperationId() {
            core.requireObservation();
            return core.creationContext == null ? null : core.creationContext.getOperationId();
        }
        public String getCarryForwardCreationTemplateDigest(String templateCode) {
            core.requireObservation();
            if (core.creationContext == null) throw actionFailure();
            return core.creationContext.getTemplateVersions().get(templateCode);
        }
        public Map<String, String> getSubjectYearCarryDefinitionHashes() {
            core.requireObservation();
            if (action != PeriodBusinessAction.VIEW || !core.permissions.equals(List.of("subject:version_manage"))) {
                throw actionFailure();
            }
            return Map.of(TenantPeriodObligationSchema.VERSION, TenantPeriodObligationSchema.SHA256,
                TenantTableDefinitionSources.RULE_MAPPING_VERSION, TenantTableDefinitionSources.RULE_MAPPING_SHA256);
        }
        public void requireCarryForwardInput() {
            if (action != PeriodBusinessAction.CARRY_FORWARD_INPUT || core.writeRoute == null) throw actionFailure();
            core.checkCurrentAction();
        }
        public void requireCarryForwardExecutionRead() {
            if (action != PeriodBusinessAction.CARRY_FORWARD_EXECUTION_READ) throw actionFailure();
            core.checkCurrentAction();
        }
        public void requireCarryForwardNameWrite() {
            if ((action != PeriodBusinessAction.PRESET_ADOPT && action != PeriodBusinessAction.RULE)
                || core.writeRoute == null && core.creationContext == null) throw actionFailure();
            if (core.writeRoute != null) core.writeRoute.requireAccountingHomeWrite();
            core.checkCurrentAction();
        }
        public long getCarryForwardAdoptionActor() {
            core.requireObservation();
            if (action != PeriodBusinessAction.PRESET_ADOPT) throw actionFailure();
            if (core.creationContext != null) return core.creationContext.getCreatedByUserId();
            if (core.writeRoute == null) throw actionFailure();
            return core.actorUserId();
        }
        public void requirePeriodInsert(com.fms.period.AccountingPeriodRow period) {
            if (action != PeriodBusinessAction.SCHEDULED_BACKFILL && action != PeriodBusinessAction.MANUAL_INITIALIZATION) return;
            YearMonth month = action == PeriodBusinessAction.MANUAL_INITIALIZATION ? manualOpeningPeriod : core.scheduledScope.getPeriod();
            if (period == null || period.getYear() != month.getYear() || period.getMonth() != month.getMonthValue()
                || !(getTenantCode() + "-" + month.getYear() + "-" + month.getMonthValue()).equals(period.getId())
                || !month.atDay(1).equals(period.getStartDate()) || !month.atEndOfMonth().equals(period.getEndDate())
                || !"进行中".equals(period.getStatus()) || period.getCarriedRuleCount() != 0
                || period.getEnabledRuleCount() < 0 || period.getDraftVoucherCount() != 0) throw actionFailure();
        }
        public long getCloseCommandActor() {
            if(action!=PeriodBusinessAction.CLOSE || core.writeRoute==null)throw actionFailure();
            core.checkCurrentAction();return core.writeRoute.getNoticeUserId();
        }
        public Long getCloseCommandTenantId() {
            if(action!=PeriodBusinessAction.CLOSE || core.writeRoute==null)throw actionFailure();
            core.checkCurrentAction();Long id=core.writeRoute.route.tenantId;if(id==null || id<=0)throw actionFailure();return id;
        }
        public void requireClosePrimaryTransaction(com.fms.auth.PrimaryTransactionContexts.CurrentTransaction original) {
            if(action!=PeriodBusinessAction.CLOSE || core.writeRoute==null || original==null)throw actionFailure();
            core.requireBound();original.assertBound(core.binding.connection);
        }
        public void beforeSql() { core.beforeSql(); }
        public void afterSql() { core.afterSql(); }
        @Override public void close() { core.close(); }
        public static PeriodBusinessScope requireForSql(PeriodBusinessScope scope, BusinessTableAccess... access) {
            if (scope == null) throw actionFailure();
            scope.core.claim(access);
            return scope;
        }
    }

    /** 当前本企业员工列表的固定只读能力，不继承普通同步写权限。 */
    /** 同步启用检查的固定读取用途，不提供配置写入或同步执行资格。 */
    public static final class WecomStatusReadScope implements AutoCloseable {
        private final TenantBusinessActionCore core;
        private final com.fms.auth.PrimaryTransactionContexts.CurrentTransaction transaction;
        private WecomStatusReadScope(TenantBusinessActionCore core,
                com.fms.auth.PrimaryTransactionContexts.CurrentTransaction transaction) {
            this.core = core; this.transaction = java.util.Objects.requireNonNull(transaction); bound();
        }
        private void bound() { core.requireBound(); transaction.assertBound(core.binding.connection); }
        public String getTenantCode() { bound(); return core.tenant(); }
        public String getConfigTable() { bound(); return core.table("tenant_config", BusinessSqlOperation.SELECT); }
        public String getWecomTable() { bound(); return core.table("wecom_config", BusinessSqlOperation.SELECT); }
        public void beforeSql() { bound(); core.beforeSql(); bound(); }
        public void afterSql() { bound(); core.afterSql(); bound(); }
        @Override public void close() { core.close(); }
        public static WecomStatusReadScope requireModulesForSql(WecomStatusReadScope scope) {
            if (scope == null) throw actionFailure();
            scope.bound(); scope.core.claim(BusinessTableAccess.select("tenant_config")); return scope;
        }
        public static WecomStatusReadScope requireApplicationForSql(WecomStatusReadScope scope) {
            if (scope == null) throw actionFailure();
            scope.bound(); scope.core.claim(BusinessTableAccess.select("wecom_config")); return scope;
        }
    }

    public static final class EmployeeListReadScope implements AutoCloseable {
        private final TenantBusinessActionCore core;

        private EmployeeListReadScope(TenantBusinessActionCore core) { this.core = core; }

        public String getTenantCode() { return core.tenant(); }
        public String getEmployeeTable() { return core.table("employee", BusinessSqlOperation.SELECT); }
        public long getActorUserId() {
            core.requireBound();
            return core.binding.principal.userId();
        }
        public Long getEmployeeOwnerId() {
            core.requireBound();
            if (core.phase != ActionPhase.CLAIMED || !core.permissions.equals(List.of("employee:view"))) throw actionFailure();
            return core.employeeOwnerId;
        }
        public void checkCurrentAction() { core.checkCurrentAction(); }
        public void beforeSql() { core.beforeSql(); }
        public void afterSql() { core.afterSql(); }
        @Override public void close() { core.close(); }

        public static EmployeeListReadScope requireForSql(EmployeeListReadScope scope) {
            if (scope == null) throw actionFailure();
            scope.core.claim(BusinessTableAccess.select("employee"));
            return scope;
        }
    }

    public static final class AssetBusinessScope implements AutoCloseable {
        private final TenantBusinessActionCore core;
        private final AssetBusinessAction writeAction;
        private AssetBusinessScope(TenantBusinessActionCore core) { this(core, null); }
        private AssetBusinessScope(TenantBusinessActionCore core, AssetBusinessAction writeAction) {
            this.core = core;
            this.writeAction = writeAction;
        }
        public String getTenantCode() { return core.tenant(); }
        public void requireFullCategoryImpactScope() {
            if (writeAction != AssetBusinessAction.CATEGORY_MANAGE || core.writeRoute == null
                || core.scheduledScope != null) throw actionFailure();
            core.requireBound();
            core.fullDataScopeDenial = "当前授权范围无法查看企业资产分类引用";
            core.checkCurrentAction();
        }
        public long categoryImpactTenantId() {
            if (!core.permissions.equals(List.of("asset_category:manage"))) throw actionFailure();
            core.checkCurrentAction();
            return core.tenantId();
        }
        public void requireExportDataScope() {
            if (writeAction != AssetBusinessAction.ASSET_EXPORT || core.writeRoute == null
                || core.scheduledScope != null) throw actionFailure();
            core.requireBound();
            if (!core.assetOwnerBound) throw actionFailure();
            core.checkCurrentAction();
        }
        public Long getAssetOwnerId() {
            core.requireObservation();
            return core.assetOwnerId;
        }
        public long getAssetCreationUserId() {
            if ((writeAction != AssetBusinessAction.ASSET_MANAGE && writeAction != AssetBusinessAction.ASSET_IMPORT)
                || core.writeRoute == null || core.scheduledScope != null) throw actionFailure();
            core.requireObservation();
            return core.actorUserId();
        }
        public long requireImportActorUserId() {
            if (writeAction != AssetBusinessAction.ASSET_IMPORT || core.writeRoute == null
                || core.scheduledScope != null) throw actionFailure();
            core.checkCurrentAction();
            return core.actorUserId();
        }
        public long requireCardEditorUserId() {
            if (writeAction != AssetBusinessAction.ASSET_MANAGE || core.writeRoute == null
                || core.scheduledScope != null) throw actionFailure();
            core.checkCurrentAction();
            return core.actorUserId();
        }
        public void requireDimensionBindingWrite() {
            if ((writeAction != AssetBusinessAction.ASSET_MANAGE && writeAction != AssetBusinessAction.ASSET_IMPORT)
                || core.writeRoute == null || core.scheduledScope != null) throw actionFailure();
            core.requireBound();
            core.checkCurrentAction();
        }
        public long getTenantId() {
            core.requireObservation();
            if (core.writeRoute == null) throw actionFailure();
            return core.writeRoute.getTenantId();
        }
        public String getTable(BusinessTableAccess access) {
            if (access == null) throw actionFailure();
            return core.table(access.logicalTable(), access.operation());
        }
        public String getAssetCategoryTable() { return core.table("asset_category"); }
        public String getFixedAssetTable() { return core.table("fixed_asset"); }
        public String getFixedAssetDimensionTable() { return core.table("fixed_asset_dimension"); }
        public String getFixedAssetAttachmentTable() { return core.table("fixed_asset_attachment"); }
        public String getAssetWorkloadTable() { return core.table("asset_workload"); }
        public String getAssetDepreciationSettingTable() { return core.table("asset_depreciation_setting"); }
        public String getAssetDepreciationTaskTable() { return core.table("asset_depreciation_task"); }
        public String getFixedAssetDimensionConfigTable() { return core.table("fixed_asset_dimension_config"); }
        public String getDepreciationBatchTable() { return core.table("depreciation_batch"); }
        public String getDepreciationRecordTable() { return core.table("depreciation_record"); }
        public String getAssetDisposalTable() { return core.table("asset_disposal"); }
        public String getAssetInventoryTable() { return core.table("asset_inventory"); }
        public String getAssetInventoryItemTable() { return core.table("asset_inventory_item"); }
        public void checkCurrentAction() { core.checkCurrentAction(); }
        public void beforeSql() { core.beforeSql(); }
        public void afterSql() { core.afterSql(); }
        @Override public void close() { core.close(); }
        public static AssetBusinessScope requireForSql(AssetBusinessScope scope) {
            if (scope == null) throw actionFailure();
            throw scope.core.claimUnspecified();
        }
        public static AssetBusinessScope requireForSql(AssetBusinessScope scope, BusinessTableAccess... access) {
            if (scope == null) throw actionFailure();
            scope.core.claim(access);
            return scope;
        }
    }

    public static final class ThemeSettingsScope implements AutoCloseable {
        private final TenantBusinessActionCore core;

        private ThemeSettingsScope(TenantBusinessActionCore core) { this.core = core; }

        String tenantCode() { return core.tenant(); }
        long tenantId() { return core.tenantId(); }
        long actorUserId() {
            core.requireBound();
            return core.binding.principal.userId();
        }
        void revalidate() { core.checkCurrentAction(); }
        void beforeSql() { core.beforeSql(); }
        void afterSql() { core.afterSql(); }
        @Override public void close() { core.close(); }

        public String readConfigTable() {
            core.claim(BusinessTableAccess.select("tenant_config"));
            return core.table("tenant_config", BusinessSqlOperation.SELECT);
        }

        public String writeConfigTable() {
            core.claim(BusinessTableAccess.update("tenant_config"));
            return core.table("tenant_config", BusinessSqlOperation.UPDATE);
        }
    }

    /** 01补初始化的原键及前序只在本企排他主事务中读写，不授予各组件的日常管理权。 */
    public static final class InitializationWriteScope implements AutoCloseable {
        private final TenantBusinessActionCore core;
        private final String permission;
        private Set<TenantQueryModels.InitializationComponent> selected;
        private Set<TenantQueryModels.InitializationComponent> requested;

        private InitializationWriteScope(TenantBusinessActionCore core, String permission) {
            this.core = core;
            this.permission = permission;
        }

        long actorId() { return core.actorUserId(); }
        long tenantId() { revalidate(); return core.tenantId; }
        public String getTenantCode() { revalidate(); return core.tenant(); }

        void bindSelectedComponents(Set<TenantQueryModels.InitializationComponent> components,
            Set<TenantQueryModels.InitializationComponent> requestedComponents) {
            revalidate();
            if (selected != null) throw actionFailure();
            selected = Set.copyOf(components);
            requested = Set.copyOf(requestedComponents);
        }

        /** 领域写者只承接本次原请求中尚待执行的项目，不能凭补初始化权限写其他模块。 */
        public void requireManualComponentAccess(TenantQueryModels.InitializationComponent component) {
            requireInitializationComponentAccess(component);
            if (isRetry()) throw actionFailure();
        }

        public boolean isRetry() {
            revalidate();
            return "tenant:initialize_retry".equals(permission);
        }

        public void rejectChangedRetrySource() {
            if (isRetry()) throw TenantInitializationOperation.conflict();
        }

        /** 重试仅能签发当前已证失败的单组件，且沿独立重试权限调用领域写端。 */
        public void requireInitializationComponentAccess(TenantQueryModels.InitializationComponent component) {
            boolean retry = isRetry();
            if (selected == null || !selected.contains(component)
                || retry && (selected.size() != 1 || TenantInitializationFailure.sourceField(component) == null)) {
                throw actionFailure();
            }
        }

        public void requireManualPrintSourceSession(org.mybatis.spring.SqlSessionTemplate sessions) {
            requireInitializationComponentAccess(TenantQueryModels.InitializationComponent.PRINT_TEMPLATES);
            if (sessions == null || sessions.getExecutorType() != org.apache.ibatis.session.ExecutorType.SIMPLE) {
                throw actionFailure();
            }
            core.writeRoute.requireMapperSession(sessions);
        }
        void revalidate() { core.checkCurrentAction(); }
        void beforeSql() { core.beforeSql(); }
        void afterSql() { core.afterSql(); }
        @Override public void close() { core.close(); }

        public String getInitializationOperationConfigTable() {
            core.claim(BusinessTableAccess.select("tenant_config"));
            return core.table("tenant_config", BusinessSqlOperation.SELECT);
        }

        public String getInitializationTable() {
            core.claim(BusinessTableAccess.select("initialization_component"));
            return core.table("initialization_component", BusinessSqlOperation.SELECT);
        }

        public String getInitializationWriteConfigTable() {
            core.claim(BusinessTableAccess.update("tenant_config"));
            return core.table("tenant_config", BusinessSqlOperation.UPDATE);
        }

        public String getInitializationComponentInsertTable() {
            core.claim(BusinessTableAccess.insert("initialization_component"));
            return core.table("initialization_component", BusinessSqlOperation.INSERT);
        }
    }

    public static final class ExternalSystemScope implements AutoCloseable {
        private final TenantBusinessActionCore core;

        private ExternalSystemScope(TenantBusinessActionCore core) { this.core = core; }

        public String getTenantCode() { return core.tenant(); }
        public long getTenantId() { return core.tenantId(); }
        public void checkCurrentAction() { core.checkCurrentAction(); }
        public void beforeSql() { core.beforeSql(); }
        public void afterSql() { core.afterSql(); }
        public String getTable(BusinessTableAccess access) {
            if (access == null) throw actionFailure();
            return core.table(access.logicalTable(), access.operation());
        }
        @Override public void close() { core.close(); }

        public static ExternalSystemScope requireForSql(ExternalSystemScope scope, BusinessTableAccess... access) {
            if (scope == null) throw actionFailure();
            scope.core.claim(access);
            return scope;
        }
    }

    public static final class FundBusinessScope implements AutoCloseable {
        private final TenantBusinessActionCore core;
        private final FundBusinessAction action;
        private FundBusinessScope(TenantBusinessActionCore core, FundBusinessAction action) {
            this.core = core;
            this.action = action;
        }
        public String getTenantCode() { return core.tenant(); }
        public Long getTenantId() { return core.tenantId(); }
        public long getActorUserId() {
            core.requireBound();
            return core.binding.principal.userId();
        }
        public void requireFullMasterDataScope() {
            if (action != FundBusinessAction.ACCOUNT_VIEW && action != FundBusinessAction.ACCOUNT_MANAGE
                && action != FundBusinessAction.SETTLEMENT_VIEW && action != FundBusinessAction.SETTLEMENT_MANAGE) {
                throw actionFailure();
            }
            core.requireBound();
            core.fullDataScopeDenial = "当前授权范围无法维护或读取企业资金主档";
            core.checkCurrentAction();
        }
        public String getTable(BusinessTableAccess access) {
            if (access == null) throw actionFailure();
            return core.table(access.logicalTable(), access.operation());
        }
        public String getFundAccountTable() { return core.table("fund_account"); }
        public String getSettlementMethodTable() { return core.table("settlement_method"); }
        public String getFundTransactionTable() { return core.table("fund_transaction"); }
        public String getFundTransactionDimensionTable() { return core.table("fund_transaction_dimension"); }
        public String getFundVoucherRuleTable() { return core.table("fund_voucher_rule"); }
        public String getFundVoucherTaskTable() { return core.table("fund_voucher_task"); }
        public String getFundVoucherTaskItemTable() { return core.table("fund_voucher_task_item"); }
        public String getBankReconciliationTable() { return core.table("bank_reconciliation"); }
        public String getBankStatementRowTable() { return core.table("bank_statement_row"); }
        public String getBankBalanceAdjustmentTable() { return core.table("bank_balance_adjustment"); }
        public void checkCurrentAction() { core.checkCurrentAction(); }
        public void beforeSql() { core.beforeSql(); }
        public void afterSql() { core.afterSql(); }
        @Override public void close() { core.close(); }
        public static FundBusinessScope requireForSql(FundBusinessScope scope) {
            if (scope == null) throw actionFailure();
            throw scope.core.claimUnspecified();
        }
        public static FundBusinessScope requireForSql(FundBusinessScope scope, BusinessTableAccess... access) {
            if (scope == null) throw actionFailure();
            scope.core.claim(access);
            return scope;
        }

        /** 全字段流水更新不能借用仅用于插入后落号的UPDATE能力。 */
        public static FundBusinessScope requireForTransactionUpdateSql(FundBusinessScope scope) {
            if (scope == null) throw actionFailure();
            if (scope.action == FundBusinessAction.FLOW_IMPORT || scope.action == FundBusinessAction.ROUTE_TRANSACTION) {
                throw scope.core.claimUnspecified();
            }
            return requireForSql(scope, BusinessTableAccess.update("fund_transaction"));
        }
    }

    public static final class VoucherBusinessScope implements AutoCloseable {
        public enum AuditWriteKind { INSERT_VOUCHER, UPDATE_VOUCHER, INSERT_TEMPLATE, UPDATE_TEMPLATE }
        public record AuditWrite(AuditWriteKind kind, long targetId) { }
        private final TenantBusinessActionCore core;
        private final VoucherBusinessAction action;
        private AuditState audit;
        private Long scheduledVoucherId;
        private IssuedVoucherBusinessNumber scheduledVoucherNumber;
        private com.fms.voucher.VoucherService.VoucherOwnerProof ownerProof;
        private final InitializationWriteScope initializationParent;
        private VoucherBusinessScope(TenantBusinessActionCore core, VoucherBusinessAction action) {
            this(core, action, null);
        }
        private VoucherBusinessScope(TenantBusinessActionCore core, VoucherBusinessAction action,
            InitializationWriteScope initializationParent) {
            this.core = core;
            this.action = action;
            this.initializationParent = initializationParent;
        }

        public void requireInitializationVoucherTemplates() {
            if (initializationParent == null) throw actionFailure();
            initializationParent.requireInitializationComponentAccess(action == VoucherBusinessAction.FORMAL_TEMPLATE_VIEW
                ? TenantQueryModels.InitializationComponent.VOUCHER_RULES : TenantQueryModels.InitializationComponent.BUSINESS_VOUCHER_TEMPLATES);
            core.checkCurrentAction();
        }

        public void requireInitializationVoucherMapper(org.mybatis.spring.SqlSessionTemplate sessions) {
            requireInitializationVoucherTemplates();
            core.writeRoute.requireMapperSession(sessions);
        }
        public String getTenantCode() { return core.tenant(); }
        public Long getTenantId() {
            core.requireBound();
            if (core.tenantId == null || core.writeRoute == null
                && action != VoucherBusinessAction.VOUCHER_VIEW && action != VoucherBusinessAction.ENTRY_TEMPLATE_READ) {
                throw core.fail();
            }
            return core.tenantId;
        }
        public long requireImportActorUserId() {
            if (action != VoucherBusinessAction.VOUCHER_IMPORT || core.writeRoute == null
                || core.scheduledScope != null) throw actionFailure();
            core.checkCurrentAction();
            return core.actorUserId();
        }
        public String getTable(BusinessTableAccess access) {
            if (access == null) throw actionFailure();
            return core.table(access.logicalTable(), access.operation());
        }
        public String summaryQueryTable(boolean includeDisabled) {
            if (includeDisabled && action == VoucherBusinessAction.SUMMARY_EDIT_CANDIDATE_READ) {
                throw core.fail();
            }
            return core.table("voucher_summary", BusinessSqlOperation.SELECT);
        }
        public String cashFlowCatalogTable(String logicalTable) {
            requireCashFlowCatalog(logicalTable);
            return CASH_FLOW_PUBLIC_TABLES.contains(logicalTable)
                ? core.platformTable(logicalTable, BusinessSqlOperation.SELECT)
                : core.table(logicalTable, BusinessSqlOperation.SELECT);
        }
        /** 只供已通过本企逐张可见性检查的凭证读取其自身操作记录。 */
        public static String voucherOperationHistoryTable(VoucherBusinessScope scope,
            com.fms.voucher.VoucherService.HistoryTarget target) {
            if (scope == null || target == null || scope.action != VoucherBusinessAction.VOUCHER_VIEW
                || !target.isFor(scope)) throw actionFailure();
            scope.core.checkCurrentAction();
            return scope.core.tablePrefix + "_audit_event";
        }
        private void requireCashFlowCatalog(String logicalTable) {
            core.requireBound();
            if (logicalTable == null || action != VoucherBusinessAction.VOUCHER_VIEW
                || !CASH_FLOW_TABLES.contains(logicalTable)) throw core.fail();
        }
        public static VoucherBusinessScope requireCashFlowCatalogForSql(
            VoucherBusinessScope scope, String logicalTable) {
            if (scope == null) throw actionFailure();
            scope.requireCashFlowCatalog(logicalTable);
            scope.core.claim(BusinessTableAccess.select(logicalTable));
            return scope;
        }
        public void checkCurrentAction() {
            if (audit != null && audit.frozen != null) throw core.fail();
            core.checkCurrentAction();
        }
        public void beforeSql() {
            if (audit != null && audit.frozen != null) throw core.fail();
            core.beforeSql();
        }
        public void afterSql() { core.afterSql(); }
        @Override public void close() { core.close(); }
        public static VoucherBusinessScope requireForSql(VoucherBusinessScope scope,
            BusinessTableAccess... access) {
            if (scope == null) throw actionFailure();
            scope.core.claim(access);
            return scope;
        }

        public boolean matchesOwnerScope(BusinessWriteRoute route, VoucherBusinessScope original,
            VoucherBusinessAction expectedAction) {
            core.requireBound();
            return action == expectedAction && (route != null && original == null && core.writeRoute == route
                || route == null && original == this);
        }

        public void requireTargetOwner(com.fms.voucher.VoucherService.VoucherOwnerProof proof) {
            core.requireBound();
            if (proof == null || !proof.isFor(this) || ownerProof != null && ownerProof != proof
                || proof.template() && action != VoucherBusinessAction.ENTRY_TEMPLATE_ARCHIVE
                    && action != VoucherBusinessAction.ENTRY_TEMPLATE_MANAGE
                || !proof.template() && !List.of(VoucherBusinessAction.VOUCHER_CREATE,
                    VoucherBusinessAction.VOUCHER_EDIT, VoucherBusinessAction.VOUCHER_SUBMIT,
                    VoucherBusinessAction.VOUCHER_REVIEW, VoucherBusinessAction.VOUCHER_POST,
                    VoucherBusinessAction.VOUCHER_VOID, VoucherBusinessAction.VOUCHER_RESTORE,
                    VoucherBusinessAction.VOUCHER_DELETE_TARGET).contains(action)) throw failAudit();
            ownerProof = proof;
            requireCurrentTargetScope();
        }

        public Long targetCreatorUserId() {
            core.requireBound();
            if (ownerProof == null || !ownerProof.isFor(this)) throw failAudit();
            return ownerProof.creatorUserId();
        }

        public void requireDraftEditTarget(long voucherId) {
            core.requireBound();
            if (action != VoucherBusinessAction.VOUCHER_EDIT || core.writeRoute == null || core.scheduledScope != null
                || ownerProof == null || ownerProof.template() || ownerProof.targetId() != voucherId) throw core.fail();
            checkCurrentAction();
            requireCurrentTargetScope();
        }

        public void requireDraftEntryTemplateSnapshot(long voucherId) {
            core.requireBound();
            if ((action != VoucherBusinessAction.VOUCHER_CREATE && action != VoucherBusinessAction.VOUCHER_EDIT)
                || core.writeRoute == null || core.scheduledScope != null
                || ownerProof == null || ownerProof.template() || ownerProof.targetId() != voucherId) throw core.fail();
            checkCurrentAction();
            requireCurrentTargetScope();
        }

        public void requireEntryTemplateEdit(long templateId) {
            core.requireBound();
            if (action != VoucherBusinessAction.ENTRY_TEMPLATE_MANAGE || core.writeRoute == null
                || ownerProof == null || !ownerProof.template() || ownerProof.targetId() != templateId) throw core.fail();
            checkCurrentAction();
            requireCurrentTargetScope();
        }

        public long requireCorrectionOriginal(long voucherId) {
            if (action != VoucherBusinessAction.VOUCHER_CREATE || ownerProof == null || ownerProof.template()
                || ownerProof.targetId() != voucherId) throw core.fail();
            requireCurrentTargetScope();
            core.requireCorrectionView(ownerProof.creatorUserId());
            return core.binding.principal.userId();
        }

        public void requireVoucherStateTarget(long voucherId, VoucherBusinessAction expected) {
            if ((expected != VoucherBusinessAction.VOUCHER_POST && expected != VoucherBusinessAction.VOUCHER_VOID
                && expected != VoucherBusinessAction.VOUCHER_RESTORE)
                || action != expected || ownerProof == null || ownerProof.template() || ownerProof.targetId() != voucherId) {
                throw core.fail();
            }
            requireCurrentTargetScope();
        }

        public void requirePermanentDeleteTarget(long voucherId) {
            if (action != VoucherBusinessAction.VOUCHER_DELETE_TARGET || ownerProof == null || ownerProof.template()
                || ownerProof.targetId() != voucherId) throw core.fail();
            requireCurrentTargetScope();
        }

        public void requireDispositionSnapshotTarget(long voucherId) {
            if ((action != VoucherBusinessAction.VOUCHER_DELETE_TARGET && action != VoucherBusinessAction.VOUCHER_RESTORE)
                || ownerProof == null || ownerProof.template() || ownerProof.targetId() != voucherId) throw core.fail();
            requireCurrentTargetScope();
        }

        private void requireCurrentTargetScope() {
            if (ownerProof == null || !ownerProof.isFor(this)) throw failAudit();
            com.fms.role.DataScope dataScope = core.voucherDataScope(action);
            if (dataScope == com.fms.role.DataScope.SELF
                && !Long.valueOf(core.binding.principal.userId()).equals(ownerProof.creatorUserId())) throw failAudit();
        }

        public void requireSourceSession(org.mybatis.spring.SqlSessionTemplate sessions) {
            core.requireBound();
            if (core.writeRoute == null || core.scheduledScope != null || sessions == null
                || core.binding == null || core.writeRoute.source != core.binding.source
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly()
                || !Integer.valueOf(TransactionDefinition.ISOLATION_READ_COMMITTED)
                    .equals(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel())
                || sessions.getExecutorType() != org.apache.ibatis.session.ExecutorType.SIMPLE) throw core.fail();
            var environment = sessions.getSqlSessionFactory().getConfiguration().getEnvironment();
            if (environment == null || environment.getDataSource() != core.binding.source
                || !(environment.getTransactionFactory() instanceof org.mybatis.spring.transaction.SpringManagedTransactionFactory)
                || sessions.getConnection() != core.binding.connection) throw core.fail();
        }

        /** 凭证本企业VIEW字段事实只复用当前读scope，不开放任意业务读写。 */
        public void requireViewFieldSession(org.mybatis.spring.SqlSessionTemplate sessions) {
            requireFieldReadSession(sessions, VoucherBusinessAction.VOUCHER_VIEW);
        }

        public void requireFieldReadSession(org.mybatis.spring.SqlSessionTemplate sessions, VoucherBusinessAction expected) {
            core.requireBound();
            if (action != expected
                || (action != VoucherBusinessAction.VOUCHER_VIEW && action != VoucherBusinessAction.ENTRY_TEMPLATE_READ
                    && action != VoucherBusinessAction.VOUCHER_EXPORT && action != VoucherBusinessAction.VOUCHER_PRINT)
                || core.writeRoute != null
                || core.scheduledScope != null || core.binding == null
                || core.binding.principal.isCrossTenant()
                || !core.tenantCode.equals(core.binding.principal.homeTenantCode())
                || !Integer.valueOf(TransactionDefinition.ISOLATION_READ_COMMITTED)
                    .equals(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel())) throw core.fail();
            core.checkCurrentAction();
            requireBoundAuditSession(sessions, core.binding.source, core.binding.connection);
            core.requireBound();
        }
        public void beginSuccessfulAudit(org.mybatis.spring.SqlSessionTemplate sessions) {
            if (audit != null || core.writeRoute == null || core.scheduledScope != null
                || !List.of(VoucherBusinessAction.VOUCHER_CREATE, VoucherBusinessAction.VOUCHER_IMPORT,
                    VoucherBusinessAction.VOUCHER_EDIT, VoucherBusinessAction.VOUCHER_SUBMIT,
                    VoucherBusinessAction.VOUCHER_REVIEW, VoucherBusinessAction.VOUCHER_POST,
                    VoucherBusinessAction.VOUCHER_VOID, VoucherBusinessAction.VOUCHER_RESTORE, VoucherBusinessAction.VOUCHER_DELETE,
                    VoucherBusinessAction.ENTRY_TEMPLATE_MANAGE, VoucherBusinessAction.ENTRY_TEMPLATE_ARCHIVE).contains(action)) {
                throw core.fail();
            }
            core.checkCurrentAction();
            requireSourceSession(sessions);
            if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes request)
                || request.getRequest() == null || request.getRequest().getRemoteAddr() == null
                || request.getRequest().getRemoteAddr().isBlank()) throw core.fail();
            audit = new AuditState(sessions, core.securityContext, core.securityContext.getAuthentication(),
                request, request.getRequest().getRemoteAddr(), auditTargetConnection(core.binding.connection));
        }

        public void beforeAuditWrite(AuditWriteKind kind, Long targetId, Long creatorUserId) {
            if (core.scheduledScope != null && audit == null) {
                if (kind != AuditWriteKind.INSERT_VOUCHER || targetId != null || creatorUserId != null
                    || scheduledVoucherId != null) throw core.fail();
                return;
            }
            boolean insert = kind == AuditWriteKind.INSERT_VOUCHER || kind == AuditWriteKind.INSERT_TEMPLATE;
            if (audit == null || !audit.valid || audit.intent != null || audit.pending != null || kind == null
                || !audit.writes.isEmpty() || !allowedWrite(kind)
                || (insert ? targetId != null : targetId == null || targetId <= 0)
                || insert && !Long.valueOf(core.binding.principal.userId()).equals(creatorUserId)
                || !insert && (ownerProof == null || ownerProof.targetId() != targetId.longValue()
                    || ownerProof.template() != (kind == AuditWriteKind.UPDATE_TEMPLATE))) throw failAudit();
            requireAuditBinding();
            if (ownerProof != null) requireCurrentTargetScope();
            audit.pending = kind;
            audit.expectedId = targetId;
        }

        public void afterAuditWrite(int affected, Long actualId) {
            if (core.scheduledScope != null && audit == null) {
                core.requireBound();
                if (scheduledVoucherId != null || affected != 1 || actualId == null || actualId <= 0) throw core.fail();
                scheduledVoucherId = actualId;
                return;
            }
            requireAuditBinding();
            if (audit.pending == null || affected != 1 || actualId == null || actualId <= 0
                || audit.expectedId != null && !audit.expectedId.equals(actualId)) throw failAudit();
            audit.writes.add(new AuditWrite(audit.pending, actualId));
            audit.pending = null;
            audit.expectedId = null;
        }

        public void confirmIssuedVoucherNumber(IssuedVoucherBusinessNumber issued) {
            if (core.scheduledScope != null && audit == null) {
                core.requireBound();
                if (scheduledVoucherNumber != null || scheduledVoucherId == null || issued == null
                    || !issued.isFor(this, scheduledVoucherId)) throw core.fail();
                scheduledVoucherNumber = issued;
                return;
            }
            requireAuditBinding();
            if (issued == null || audit.issuedVoucherNumber != null || audit.pending != null || audit.intent != null
                || audit.writes.size() != 1) throw failAudit();
            AuditWrite write = audit.writes.get(0);
            if (write.kind() != AuditWriteKind.INSERT_VOUCHER || !issued.isFor(this, write.targetId())) throw failAudit();
            audit.issuedVoucherNumber = issued;
        }

        public void claimScheduledVoucherNumber(ScheduledTaskScope task, long voucherId, String businessNo) {
            core.requireBound();
            if (task == null || task != core.scheduledScope || scheduledVoucherNumber == null
                || !scheduledVoucherNumber.isFor(this, voucherId) || !scheduledVoucherNumber.matches(businessNo)) {
                throw core.fail();
            }
            scheduledVoucherNumber = null;
        }

        public void failAuditWrite() {
            if (audit != null) audit.valid = false;
            core.close();
        }

        private boolean allowedWrite(AuditWriteKind kind) {
            return switch (kind) {
                case INSERT_VOUCHER -> action == VoucherBusinessAction.VOUCHER_CREATE
                    || action == VoucherBusinessAction.VOUCHER_IMPORT;
                case UPDATE_VOUCHER -> action == VoucherBusinessAction.VOUCHER_EDIT
                    || action == VoucherBusinessAction.VOUCHER_SUBMIT
                    || action == VoucherBusinessAction.VOUCHER_REVIEW
                    || action == VoucherBusinessAction.VOUCHER_POST
                    || action == VoucherBusinessAction.VOUCHER_VOID
                    || action == VoucherBusinessAction.VOUCHER_RESTORE;
                case INSERT_TEMPLATE -> action == VoucherBusinessAction.ENTRY_TEMPLATE_MANAGE;
                case UPDATE_TEMPLATE -> action == VoucherBusinessAction.ENTRY_TEMPLATE_ARCHIVE
                    || action == VoucherBusinessAction.ENTRY_TEMPLATE_MANAGE;
            };
        }

        public VoucherBusinessAction getAuditAction() {
            requireAuditBinding();
            return action;
        }

        public VoucherBusinessAction getFieldWriteAction() {
            if (action == VoucherBusinessAction.ENTRY_TEMPLATE_MANAGE && ownerProof != null && ownerProof.template()) {
                requireEntryTemplateEdit(ownerProof.targetId());
                return action;
            }
            if (action == VoucherBusinessAction.VOUCHER_EDIT && audit == null) {
                core.requireBound();
                requireCurrentTargetScope();
                return action;
            }
            return getAuditAction();
        }

        public void beginAuditAllocation(com.fms.voucher.VoucherService.VoucherAuditIntent intent,
            org.mybatis.spring.SqlSessionTemplate sessions) {
            requireAuditBinding();
            if (audit.intent != null || audit.pending != null || audit.writes.size() != 1 || intent == null
                || !intent.isFor(this, List.copyOf(audit.writes))) throw failAudit();
            if (audit.writes.get(0).kind() == AuditWriteKind.INSERT_VOUCHER) {
                var identity = intent.sourceIdentity();
                if (audit.issuedVoucherNumber == null || identity == null || identity.subEventKey() != null
                    || !audit.issuedVoucherNumber.matches(identity.eventKey())) throw failAudit();
            }
            core.checkCurrentAction();
            if (ownerProof != null) requireCurrentTargetScope();
            requireSourceSession(sessions);
            if (sessions != audit.sessions) throw failAudit();
            audit.intent = intent;
        }

        public static VoucherBusinessScope requireForAuditAllocation(VoucherBusinessScope scope) {
            if (scope == null) throw actionFailure();
            scope.requireAuditBinding();
            if (scope.audit.intent == null || scope.audit.allocationClaimed) throw scope.failAudit();
            scope.audit.allocationClaimed = true;
            return scope;
        }

        public VoucherAuditAppendScope freezeAudit(com.fms.audit.TenantAuditEventRow row,
            org.mybatis.spring.SqlSessionTemplate sessions) {
            requireAuditBinding();
            if (audit.intent == null || !audit.allocationClaimed || audit.frozen != null || row == null
                || !audit.intent.matchesRow(row) || !core.tenantCode.equals(row.tenantCode())
                || !Long.valueOf(core.binding.principal.userId()).equals(row.operatorUserId())
                || !"USER".equals(row.actorKind()) || !Integer.valueOf(0).equals(row.crossTenant())
                || row.sourceTenantCode() != null) throw failAudit();
            core.checkCurrentAction();
            if (ownerProof != null) requireCurrentTargetScope();
            requireSourceSession(sessions);
            if (sessions != audit.sessions) throw failAudit();
            audit.frozen = new VoucherAuditAppendScope(core.writeRoute, core.binding, audit, row);
            return audit.frozen;
        }

        private void requireAuditBinding() {
            if (audit == null || !audit.valid || audit.frozen != null
                || SecurityContextHolder.getContext() != audit.securityContext
                || audit.securityContext.getAuthentication() != audit.authentication
                || RequestContextHolder.getRequestAttributes() != audit.request
                || audit.request.getRequest() == null
                || audit.physicalConnection != auditTargetConnection(core.binding.connection)
                || !audit.clientIp.equals(audit.request.getRequest().getRemoteAddr())) throw failAudit();
            requireSourceSession(audit.sessions);
        }

        private TenantLifecycleFenceException failAudit() {
            if (audit != null) audit.valid = false;
            core.close();
            return actionFailure();
        }

        private static final class AuditState {
            private final org.mybatis.spring.SqlSessionTemplate sessions;
            private final org.springframework.security.core.context.SecurityContext securityContext;
            private final org.springframework.security.core.Authentication authentication;
            private final ServletRequestAttributes request;
            private final String clientIp;
            private final Connection physicalConnection;
            private final List<AuditWrite> writes = new java.util.ArrayList<>();
            private boolean valid = true, allocationClaimed;
            private AuditWriteKind pending;
            private Long expectedId;
            private IssuedVoucherBusinessNumber issuedVoucherNumber;
            private com.fms.voucher.VoucherService.VoucherAuditIntent intent;
            private VoucherAuditAppendScope frozen;
            private AuditState(org.mybatis.spring.SqlSessionTemplate sessions,
                org.springframework.security.core.context.SecurityContext securityContext,
                org.springframework.security.core.Authentication authentication, ServletRequestAttributes request,
                String clientIp, Connection physicalConnection) {
                this.sessions = sessions;
                this.securityContext = securityContext;
                this.authentication = authentication;
                this.request = request;
                this.clientIp = clientIp;
                this.physicalConnection = physicalConnection;
            }
        }
    }

    /** 已由凭证来源完成实际写入、读回及权限核验，只允许原事务内锁锚并追加该事件。 */
    public static final class VoucherAuditAppendScope {
        private final BusinessWriteRoute route;
        private final RouteBinding binding;
        private final VoucherBusinessScope.AuditState audit;
        private final com.fms.audit.TenantAuditEventRow row;
        private final AuditSourceColumns sourceColumns;
        private int phase;
        private VoucherAuditAppendScope(BusinessWriteRoute route, RouteBinding binding,
            VoucherBusinessScope.AuditState audit, com.fms.audit.TenantAuditEventRow row) {
            this.route = route;
            this.binding = binding;
            this.audit = audit;
            this.row = row;
            this.sourceColumns = AuditSourceColumns.forTenant(audit.intent.sourceIdentity(), route.route.tenantId);
        }
        private void requireBound() {
            route.requireAccountingHomeWrite();
            if (!audit.valid || Thread.currentThread() != binding.owner
                || SecurityContextHolder.getContext() != audit.securityContext
                || audit.securityContext.getAuthentication() != audit.authentication
                || RequestContextHolder.getRequestAttributes() != audit.request
                || audit.request.getRequest() == null
                || !audit.clientIp.equals(audit.request.getRequest().getRemoteAddr())
                || audit.physicalConnection != auditTargetConnection(binding.connection)
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly()
                || !Integer.valueOf(TransactionDefinition.ISOLATION_READ_COMMITTED)
                    .equals(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel())
                || audit.sessions.getExecutorType() != org.apache.ibatis.session.ExecutorType.SIMPLE) throw actionFailure();
            var environment = audit.sessions.getSqlSessionFactory().getConfiguration().getEnvironment();
            if (environment == null || environment.getDataSource() != binding.source
                || !(environment.getTransactionFactory() instanceof org.mybatis.spring.transaction.SpringManagedTransactionFactory)
                || audit.sessions.getConnection() != binding.connection) throw actionFailure();
        }
        public static VoucherAuditAppendScope requireForIdentityLock(VoucherAuditAppendScope scope) {
            if (scope == null) throw actionFailure();
            scope.requireBound();
            if (scope.phase != 0) throw actionFailure();
            scope.phase = 1;
            return scope;
        }
        public String getAuditIdentityGuardTable() {
            requireBound();
            if (phase != 1) throw actionFailure();
            return route.route.tenantCode.toLowerCase(Locale.ROOT) + "_audit_identity_guard";
        }
        public void confirmIdentityLock(List<Integer> rows) {
            requireBound();
            if (phase != 1 || !List.of(1).equals(rows)) throw actionFailure();
            phase = 2;
        }
        public AuditSourceColumns sourceForComparison() {
            requireBound();
            if (phase != 2) throw actionFailure();
            return sourceColumns.eventKey == null ? null : sourceColumns;
        }
        public static VoucherAuditAppendScope requireForIdentityComparisonSql(VoucherAuditAppendScope scope) {
            if (scope == null || scope.sourceForComparison() == null) throw actionFailure();
            return scope;
        }
        public String getComparisonEventTable() {
            requireForIdentityComparisonSql(this);
            return route.route.table("audit_event");
        }
        public String getAuditArchiveIndexTable() {
            requireForIdentityComparisonSql(this);
            return route.route.table("audit_archive_index");
        }
        public static VoucherAuditAppendScope requireForInsert(VoucherAuditAppendScope scope,
            com.fms.audit.TenantAuditEventRow row) {
            if (scope == null) throw actionFailure();
            scope.requireBound();
            if (scope.phase != 2 || scope.row != row) throw actionFailure();
            scope.phase = 3;
            return scope;
        }
        public String getAuditEventTable() {
            requireBound();
            if (phase != 3) throw actionFailure();
            return route.route.tenantCode.toLowerCase(Locale.ROOT) + "_audit_event";
        }
        public AuditSourceColumns getSourceColumns() {
            requireBound();
            if (phase != 3 && (phase != 2 || sourceColumns.eventKey == null)) throw actionFailure();
            return sourceColumns;
        }
        public void completeReuse(long originalEventId) {
            requireForIdentityComparisonSql(this);
            if (originalEventId <= 0) throw actionFailure();
            if (audit.issuedVoucherNumber != null) {
                throw new IllegalStateException("新签发的凭证业务编号已存在同源审计");
            }
            if (audit.intent.requiresUnusedTemplateSource()) {
                throw new IllegalStateException("手工凭证模板本次变更已存在同源审计");
            }
            phase = 4;
        }
        public void complete(int affected) {
            requireBound();
            if (phase != 3 || affected != 1) throw actionFailure();
            phase = 4;
        }
        public void requireCompleted() {
            requireBound();
            if (phase != 4) throw actionFailure();
        }
        public void fail() { audit.valid = false; }
    }

    public record AuditSourceColumns(byte[] namespace, byte[] eventKey, Integer subeventPresent, byte[] subeventKey,
        byte[] identityHash, Long tenantOwnerId) {
        public AuditSourceColumns(byte[] namespace, byte[] eventKey, Integer subeventPresent, byte[] subeventKey,
            byte[] identityHash) {
            this(namespace, eventKey, subeventPresent, subeventKey, identityHash, null);
        }

        public static AuditSourceColumns forTenant(com.fms.audit.TenantBusinessAuditPort.AuditEventIdentity identity,
            Long tenantId) {
            if (identity == null) return new AuditSourceColumns(null, null, null, null, null);
            if (tenantId == null || tenantId <= 0 || identity.eventKey() == null) {
                throw actionFailure();
            }
            byte[] subevent = identity.subEventKey() == null ? null
                : identity.subEventKey().getBytes(java.nio.charset.StandardCharsets.UTF_8);
            return new AuditSourceColumns(
                identity.sourceNamespace().getBytes(java.nio.charset.StandardCharsets.US_ASCII),
                identity.eventKey().getBytes(java.nio.charset.StandardCharsets.UTF_8),
                subevent == null ? 0 : 1, subevent, identity.candidateHash("TENANT", Long.toString(tenantId)), tenantId);
        }

        @Override public byte[] namespace() { return namespace == null ? null : namespace.clone(); }
        @Override public byte[] eventKey() { return eventKey == null ? null : eventKey.clone(); }
        @Override public byte[] subeventKey() { return subeventKey == null ? null : subeventKey.clone(); }
        @Override public byte[] identityHash() { return identityHash == null ? null : identityHash.clone(); }
    }

    /** 归档完整性核对仅能读取锁定目标企业的凭证主表。 */
    public static final class VoucherArchiveReadScope implements AutoCloseable {
        private final RouteBinding binding;
        private final String tenantCode;
        private final TenantAccessPolicy managementAccess;
        private final Thread owner = Thread.currentThread();
        private volatile boolean active = true;
        private boolean beforeSql;
        private boolean claimed;
        private boolean completed;

        private VoucherArchiveReadScope(RouteBinding binding, String tenantCode, TenantAccessPolicy managementAccess) {
            this.binding = binding;
            this.tenantCode = tenantCode;
            this.managementAccess = managementAccess;
        }

        public String getTenantCode() { requireBound(); return tenantCode; }
        public String getVoucherTable() {
            requireClaimedSql();
            return tenantCode.toLowerCase(Locale.ROOT) + "_voucher";
        }

        public void beforeSql() {
            requireBound();
            if (beforeSql || claimed || completed) throw fail();
            requireSystemArchiveAction();
            beforeSql = true;
        }

        public void afterSql() {
            requireClaimedSql();
            requireSystemArchiveAction();
            claimed = false;
            beforeSql = false;
            completed = true;
        }

        private TenantLifecycleFenceException fail() {
            close();
            return actionFailure();
        }

        private void requireBound() {
            if (!active || Thread.currentThread() != owner) throw fail();
            try {
                binding.requireBinding();
                if (binding.principal.isCrossTenant()
                    || !"system".equalsIgnoreCase(binding.principal.tenantCode())
                    || !"system".equalsIgnoreCase(binding.principal.homeTenantCode())) throw fail();
            } catch (RuntimeException | Error failure) {
                close();
                throw failure;
            }
        }

        private void requireSystemArchiveAction() {
            try {
                managementAccess.requireSystem("tenant:delete");
            } catch (RuntimeException | Error failure) {
                close();
                throw failure;
            }
        }

        private void requireClaimedSql() {
            requireBound();
            if (!beforeSql || !claimed) throw fail();
        }

        @Override public void close() {
            active = false;
            binding.close();
        }

        public static VoucherArchiveReadScope requireForSql(VoucherArchiveReadScope scope) {
            if (scope == null) throw actionFailure();
            scope.requireBound();
            if (!scope.beforeSql || scope.claimed || scope.completed) throw scope.fail();
            scope.claimed = true;
            return scope;
        }
    }

    private static final class FixedEnterpriseTableScopeCore implements AutoCloseable {
        private final RouteBinding binding;
        private final Runnable intentCheck;
        private final String tenantCode;
        private final long tenantId;
        private final String catalogSha256;
        private final String operation;
        private final Map<String, TenantTableGroupProvisioner.FixedEnterpriseTableDescriptor> tables;
        private final TenantAccessPolicy managementAccess;
        private final boolean writable;
        private final Thread owner = Thread.currentThread();
        private volatile boolean active = true;
        private String pendingLogicalName;
        private boolean beforeSql;
        private boolean claimed;

        private FixedEnterpriseTableScopeCore(RouteBinding binding, Runnable intentCheck, String tenantCode,
            long tenantId, String catalogSha256, String operation,
            Map<String, TenantTableGroupProvisioner.FixedEnterpriseTableDescriptor> tables,
            TenantAccessPolicy managementAccess, boolean writable) {
            this.binding = binding;
            this.intentCheck = intentCheck;
            this.tenantCode = tenantCode;
            this.tenantId = tenantId;
            this.catalogSha256 = catalogSha256;
            this.operation = operation;
            this.tables = tables;
            this.managementAccess = managementAccess;
            this.writable = writable;
        }

        private String tenantCode() { requireBound(); return tenantCode; }
        private Long tenantId() { requireBound(); return tenantId; }
        private String catalogSha256() { requireBound(); return catalogSha256; }
        private String operation() { requireBound(); return operation; }

        private String table(String logicalName) {
            return descriptor(logicalName).physicalName();
        }

        private List<TenantTableGroupProvisioner.FixedColumnDescriptor> columns(String logicalName) {
            return descriptor(logicalName).columns();
        }

        private TenantTableGroupProvisioner.FixedEnterpriseTableDescriptor descriptor(String logicalName) {
            requireClaimedSql();
            if (logicalName == null || !logicalName.equals(pendingLogicalName)) throw fail();
            TenantTableGroupProvisioner.FixedEnterpriseTableDescriptor table = tables.get(logicalName);
            if (table == null) throw fail();
            return table;
        }

        private void checkCurrentAction() { requireSystemAction(); }

        private void beforeSql(String logicalName) {
            requireSystemAction();
            if (beforeSql || claimed || logicalName == null || !logicalName.matches("[a-z][a-z0-9_]*")
                || !tables.containsKey(logicalName)) throw fail();
            if (writable && ((!"DELETE".equals(operation) && !"RESET".equals(operation))
                || TenantArchiveService.isPreservedEnterpriseTable(operation, logicalName))) throw fail();
            pendingLogicalName = logicalName;
            beforeSql = true;
        }

        private void claimSql(String logicalName) {
            requireSystemAction();
            if (!beforeSql || claimed || logicalName == null || !logicalName.equals(pendingLogicalName)) throw fail();
            claimed = true;
        }

        private void afterSql() {
            requireClaimedSql();
            requireSystemAction();
            claimed = false;
            beforeSql = false;
            pendingLogicalName = null;
        }

        private void requireClaimedSql() {
            requireBound();
            if (!beforeSql || !claimed) throw fail();
        }

        private void requireSystemAction() {
            requireBound();
            try {
                managementAccess.requireSystem("tenant:delete");
            } catch (RuntimeException | Error failure) {
                close();
                throw failure;
            }
        }

        private void requireBound() {
            if (!active || Thread.currentThread() != owner) throw fail();
            try {
                intentCheck.run();
                binding.requireBinding();
                requireSystemTenantDelete(binding);
                if (writable && requireWritableTransaction(binding.source) != binding.holder) throw fail();
            } catch (RuntimeException | Error failure) {
                close();
                throw failure;
            }
        }

        private TenantLifecycleFenceException fail() {
            close();
            return actionFailure();
        }

        @Override public void close() {
            active = false;
            binding.close();
        }
    }

    /** 归档读取能力：只允许按可信目录描述符逐表读取目标企业固定列。 */
    public static final class TenantArchiveTableReadScope implements AutoCloseable {
        private final FixedEnterpriseTableScopeCore core;

        private TenantArchiveTableReadScope(RouteBinding binding, TenantArchiveService.FixedTableArchiveIntent intent,
            String tenantCode, long tenantId,
            Map<String, TenantTableGroupProvisioner.FixedEnterpriseTableDescriptor> tables,
            TenantAccessPolicy managementAccess) {
            this.core = new FixedEnterpriseTableScopeCore(binding, intent::requireCurrent, tenantCode, tenantId,
                intent.catalogSha256(), null, tables, managementAccess, false);
        }

        public String getTenantCode() { return core.tenantCode(); }
        public Long getTenantId() { return core.tenantId(); }
        public String getCatalogSha256() { return core.catalogSha256(); }
        public String getTable(String logicalName) { return core.table(logicalName); }
        public List<TenantTableGroupProvisioner.FixedColumnDescriptor> getColumns(String logicalName) {
            return core.columns(logicalName);
        }
        public void checkCurrentAction() { core.checkCurrentAction(); }
        public void beforeSql(String logicalName) { core.beforeSql(logicalName); }
        public void afterSql() { core.afterSql(); }
        @Override public void close() { core.close(); }

        public static TenantArchiveTableReadScope requireForSql(TenantArchiveTableReadScope scope,
            String logicalName) {
            if (scope == null) throw actionFailure();
            scope.core.claimSql(logicalName);
            return scope;
        }
    }

    private static final class PublicProjectionArchiveReadCore implements AutoCloseable {
        private static final Set<String> PROJECTIONS = Set.of("tenant_membership", "tenant_login_audit");
        private final RouteBinding binding;
        private final TenantArchiveService.PublicProjectionArchiveIntent intent;
        private final String tenantCode;
        private final long tenantId;
        private final TenantAccessPolicy managementAccess;
        private final Thread owner = Thread.currentThread();
        private final Set<String> claimed = new java.util.HashSet<>();
        private volatile boolean active = true;

        private PublicProjectionArchiveReadCore(RouteBinding binding,
            TenantArchiveService.PublicProjectionArchiveIntent intent, String tenantCode, long tenantId,
            TenantAccessPolicy managementAccess) {
            this.binding = binding;
            this.intent = intent;
            this.tenantCode = tenantCode;
            this.tenantId = tenantId;
            this.managementAccess = managementAccess;
        }

        private synchronized void claimSql(String projection) {
            requireSystemAction();
            if (!PROJECTIONS.contains(projection) || !claimed.add(projection)) throw fail();
        }

        private Long tenantId() { requireBound(); return tenantId; }
        private byte[] tenantCodeBytes() {
            requireBound();
            return tenantCode.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        }

        private void checkCurrentAction() { requireSystemAction(); }

        private void requireSystemAction() {
            requireBound();
            try {
                managementAccess.requireSystem("tenant:delete");
            } catch (RuntimeException | Error failure) {
                close();
                throw failure;
            }
        }

        private void requireBound() {
            if (!active || Thread.currentThread() != owner) throw fail();
            try {
                intent.requireCurrent();
                binding.requireBinding();
                requireSystemTenantDelete(binding);
            } catch (RuntimeException | Error failure) {
                close();
                throw failure;
            }
        }

        private TenantLifecycleFenceException fail() {
            close();
            return actionFailure();
        }

        @Override public void close() {
            active = false;
            binding.close();
        }
    }

    /** 公共身份归档能力：固定成员投影和企业可见登录审计，不含原始尝试账号或平台资料。 */
    public static final class TenantArchivePublicProjectionReadScope implements AutoCloseable {
        private final PublicProjectionArchiveReadCore core;

        private TenantArchivePublicProjectionReadScope(RouteBinding binding,
            TenantArchiveService.PublicProjectionArchiveIntent intent, String tenantCode, long tenantId,
            TenantAccessPolicy managementAccess) {
            this.core = new PublicProjectionArchiveReadCore(binding, intent, tenantCode, tenantId, managementAccess);
        }

        public Long getTenantId() { return core.tenantId(); }
        public byte[] getTenantCodeBytes() { return core.tenantCodeBytes(); }
        public void checkCurrentAction() { core.checkCurrentAction(); }
        @Override public void close() { core.close(); }

        public static TenantArchivePublicProjectionReadScope requireForSql(
            TenantArchivePublicProjectionReadScope scope, String projection) {
            if (scope == null) throw actionFailure();
            scope.core.claimSql(projection);
            return scope;
        }
    }

    /** 生命周期清理能力：每条DELETE只能指向锁定目标企业的一张固定表。 */
    public static final class TenantLifecycleTableDeleteScope implements AutoCloseable {
        private final FixedEnterpriseTableScopeCore core;

        private TenantLifecycleTableDeleteScope(RouteBinding binding, TenantArchiveService.FixedTableDeleteIntent intent,
            String tenantCode, long tenantId, String operation,
            Map<String, TenantTableGroupProvisioner.FixedEnterpriseTableDescriptor> tables,
            TenantAccessPolicy managementAccess) {
            this.core = new FixedEnterpriseTableScopeCore(binding, intent::requireCurrent, tenantCode, tenantId,
                intent.catalogSha256(), operation, tables, managementAccess, true);
        }

        public String getTenantCode() { return core.tenantCode(); }
        public Long getTenantId() { return core.tenantId(); }
        public String getCatalogSha256() { return core.catalogSha256(); }
        public String getOperation() { return core.operation(); }
        public String getTable(String logicalName) { return core.table(logicalName); }
        public void checkCurrentAction() { core.checkCurrentAction(); }
        public void beforeSql(String logicalName) { core.beforeSql(logicalName); }
        public void afterSql() { core.afterSql(); }
        @Override public void close() { core.close(); }

        public static TenantLifecycleTableDeleteScope requireForSql(TenantLifecycleTableDeleteScope scope,
            String logicalName) {
            if (scope == null) throw actionFailure();
            scope.core.claimSql(logicalName);
            return scope;
        }
    }

    private enum IdentityLifecycleSqlMode { RESET_ADMIN_PROOF, RESET_IDENTITY_CLEANUP, IDENTITY_MEMBER_DELETE }

    private static final class IdentityLifecycleSqlCore implements AutoCloseable {
        private static final Map<String, List<String>> RESET_PROOF_COLUMNS = Map.of(
            "platform_identity_user", List.of("user_id"),
            "identity_tenant_member", List.of("tenant_id", "user_id", "login_username", "enabled", "deleted"),
            "user", List.of("user_id", "username", "role_codes", "enabled", "deleted"),
            "role", List.of("role_code", "enabled")
        );

        private final RouteBinding binding;
        private final Runnable intentCheck;
        private final String tenantCode;
        private final long tenantId;
        private final Long initialAdministratorUserId;
        private final Map<String, TenantTableGroupProvisioner.FixedEnterpriseTableDescriptor> enterpriseTables;
        private final TenantAccessPolicy managementAccess;
        private final IdentityLifecycleSqlMode mode;
        private final Thread owner = Thread.currentThread();
        private final java.util.Set<String> claimedTables = new java.util.HashSet<>();
        private volatile boolean active = true;
        private String pendingTable;
        private boolean beforeSql;
        private boolean claimed;

        private IdentityLifecycleSqlCore(RouteBinding binding, Runnable intentCheck, String tenantCode,
            long tenantId, Long initialAdministratorUserId,
            Map<String, TenantTableGroupProvisioner.FixedEnterpriseTableDescriptor> enterpriseTables,
            TenantAccessPolicy managementAccess, IdentityLifecycleSqlMode mode) {
            if (binding == null || intentCheck == null || tenantCode == null || tenantId <= 0
                || enterpriseTables == null || managementAccess == null || mode == null
                || ((mode == IdentityLifecycleSqlMode.RESET_ADMIN_PROOF
                    || mode == IdentityLifecycleSqlMode.RESET_IDENTITY_CLEANUP)
                    && (initialAdministratorUserId == null || initialAdministratorUserId <= 0))) {
                throw actionFailure();
            }
            this.binding = binding;
            this.intentCheck = intentCheck;
            this.tenantCode = tenantCode;
            this.tenantId = tenantId;
            this.initialAdministratorUserId = initialAdministratorUserId;
            this.enterpriseTables = Map.copyOf(enterpriseTables);
            this.managementAccess = managementAccess;
            this.mode = mode;
        }

        private Long tenantId() { requireSystemAction(); return tenantId; }
        private String tenantCode() { requireSystemAction(); return tenantCode; }
        private Long initialAdministratorUserId() {
            requireSystemAction();
            if (initialAdministratorUserId == null || initialAdministratorUserId <= 0) throw fail();
            return initialAdministratorUserId;
        }

        private String table(String logicalTable) {
            requireClaimedSql(logicalTable);
            if ("platform_identity_user".equals(logicalTable)) return "platform_identity_user";
            if ("identity_tenant_member".equals(logicalTable)) return "identity_tenant_member";
            if ("user".equals(logicalTable) || "role".equals(logicalTable)) {
                TenantTableGroupProvisioner.FixedEnterpriseTableDescriptor descriptor = enterpriseTables.get(logicalTable);
                if (descriptor == null) throw fail();
                return descriptor.physicalName();
            }
            throw fail();
        }

        private List<String> columns(String logicalTable) {
            requireClaimedSql(logicalTable);
            if (mode != IdentityLifecycleSqlMode.RESET_ADMIN_PROOF) throw fail();
            List<String> columns = RESET_PROOF_COLUMNS.get(logicalTable);
            if (columns == null) throw fail();
            if ("user".equals(logicalTable) || "role".equals(logicalTable)) {
                TenantTableGroupProvisioner.FixedEnterpriseTableDescriptor descriptor = enterpriseTables.get(logicalTable);
                if (descriptor == null) throw fail();
                var actual = new java.util.HashSet<String>();
                for (TenantTableGroupProvisioner.FixedColumnDescriptor column : descriptor.columns()) {
                    actual.add(column.name());
                }
                if (!actual.containsAll(columns)) throw fail();
            }
            return columns;
        }

        private void checkCurrentAction() { requireSystemAction(); }

        private void beforeSql(String logicalTable) {
            requireSystemAction();
            if (beforeSql || claimed || !allowsTable(logicalTable) || claimedTables.contains(logicalTable)) throw fail();
            pendingTable = logicalTable;
            beforeSql = true;
        }

        private void claimSql(String logicalTable) {
            requireSystemAction();
            if (!beforeSql || claimed || logicalTable == null || !logicalTable.equals(pendingTable)
                || !allowsTable(logicalTable) || claimedTables.contains(logicalTable)) throw fail();
            claimedTables.add(logicalTable);
            claimed = true;
        }

        private void afterSql() {
            requireClaimedSql(pendingTable);
            requireSystemAction();
            pendingTable = null;
            beforeSql = false;
            claimed = false;
        }

        private boolean allowsTable(String logicalTable) {
            if (logicalTable == null) return false;
            switch (mode) {
                case RESET_ADMIN_PROOF:
                    return RESET_PROOF_COLUMNS.containsKey(logicalTable);
                case RESET_IDENTITY_CLEANUP:
                    return "user".equals(logicalTable) || "identity_tenant_member".equals(logicalTable);
                case IDENTITY_MEMBER_DELETE:
                    return "identity_tenant_member".equals(logicalTable);
                default:
                    return false;
            }
        }

        private void requireClaimedSql(String logicalTable) {
            requireSystemAction();
            if (!beforeSql || !claimed || logicalTable == null || !logicalTable.equals(pendingTable)) throw fail();
        }

        private void requireSystemAction() {
            requireBound();
            try {
                managementAccess.requireSystem("tenant:delete");
            } catch (RuntimeException | Error failure) {
                close();
                throw failure;
            }
        }

        private void requireBound() {
            if (!active || Thread.currentThread() != owner) throw fail();
            try {
                intentCheck.run();
                binding.requireBinding();
                requireSystemTenantDelete(binding);
                if (requireWritableTransaction(binding.source) != binding.holder) throw fail();
            } catch (RuntimeException | Error failure) {
                close();
                throw failure;
            }
        }

        private TenantLifecycleFenceException fail() {
            close();
            return actionFailure();
        }

        @Override public void close() {
            active = false;
            binding.close();
        }
    }

    public static final class TenantResetAdministratorProofScope implements AutoCloseable {
        private final IdentityLifecycleSqlCore core;

        private TenantResetAdministratorProofScope(RouteBinding binding,
            TenantArchiveService.ResetAdministratorProofIntent intent, String tenantCode, long tenantId,
            Long initialAdministratorUserId,
            Map<String, TenantTableGroupProvisioner.FixedEnterpriseTableDescriptor> tables,
            TenantAccessPolicy managementAccess) {
            this.core = new IdentityLifecycleSqlCore(binding, intent::requireCurrent, tenantCode, tenantId,
                initialAdministratorUserId, tables, managementAccess, IdentityLifecycleSqlMode.RESET_ADMIN_PROOF);
        }

        public Long getTenantId() { return core.tenantId(); }
        public String getTenantCode() { return core.tenantCode(); }
        public Long getInitialAdministratorUserId() { return core.initialAdministratorUserId(); }
        public void beforeSql(String logicalTable) { core.beforeSql(logicalTable); }
        public void afterSql() { core.afterSql(); }
        public void checkCurrentAction() { core.checkCurrentAction(); }
        public String getTable(String logicalTable) { return core.table(logicalTable); }
        public List<String> getColumns(String logicalTable) { return core.columns(logicalTable); }
        @Override public void close() { core.close(); }

        public static TenantResetAdministratorProofScope requireForSql(
            TenantResetAdministratorProofScope scope, String logicalTable) {
            if (scope == null) throw actionFailure();
            scope.core.claimSql(logicalTable);
            return scope;
        }
    }

    public static final class TenantResetIdentityCleanupScope implements AutoCloseable {
        private final IdentityLifecycleSqlCore core;

        private TenantResetIdentityCleanupScope(RouteBinding binding, Runnable intentCheck, String tenantCode,
            long tenantId, Long initialAdministratorUserId,
            Map<String, TenantTableGroupProvisioner.FixedEnterpriseTableDescriptor> tables,
            TenantAccessPolicy managementAccess) {
            this.core = new IdentityLifecycleSqlCore(binding, intentCheck, tenantCode, tenantId,
                initialAdministratorUserId, tables, managementAccess, IdentityLifecycleSqlMode.RESET_IDENTITY_CLEANUP);
        }

        public Long getTenantId() { return core.tenantId(); }
        public String getTenantCode() { return core.tenantCode(); }
        public Long getInitialAdministratorUserId() { return core.initialAdministratorUserId(); }
        public void beforeSql(String logicalTable) { core.beforeSql(logicalTable); }
        public void afterSql() { core.afterSql(); }
        public void checkCurrentAction() { core.checkCurrentAction(); }
        public String getTable(String logicalTable) { return core.table(logicalTable); }
        @Override public void close() { core.close(); }

        public static TenantResetIdentityCleanupScope requireForSql(
            TenantResetIdentityCleanupScope scope, String logicalTable) {
            if (scope == null) throw actionFailure();
            scope.core.claimSql(logicalTable);
            return scope;
        }
    }

    public static final class TenantIdentityMemberDeleteScope implements AutoCloseable {
        private final IdentityLifecycleSqlCore core;

        private TenantIdentityMemberDeleteScope(RouteBinding binding,
            TenantArchiveService.FixedTableDeleteIntent intent, String tenantCode, long tenantId,
            TenantAccessPolicy managementAccess) {
            this.core = new IdentityLifecycleSqlCore(binding, intent::requireCurrent, tenantCode, tenantId,
                null, Map.of(), managementAccess, IdentityLifecycleSqlMode.IDENTITY_MEMBER_DELETE);
        }

        public Long getTenantId() { return core.tenantId(); }
        public String getTenantCode() { return core.tenantCode(); }
        public void beforeSql(String logicalTable) { core.beforeSql(logicalTable); }
        public void afterSql() { core.afterSql(); }
        public void checkCurrentAction() { core.checkCurrentAction(); }
        public String getTable(String logicalTable) { return core.table(logicalTable); }
        @Override public void close() { core.close(); }

        public static TenantIdentityMemberDeleteScope requireForSql(
            TenantIdentityMemberDeleteScope scope, String logicalTable) {
            if (scope == null) throw actionFailure();
            scope.core.claimSql(logicalTable);
            return scope;
        }
    }


    public static final class UserManageScope implements AutoCloseable {
        private final ActionCore core;
        private UserManageScope(ActionCore core) { this.core = core; }
        public String getTenantCode() { return core.tenant(); }
        public Long getTenantId() { return core.tenantId(); }
        public Long getUserId() { return core.userId(); }
        public Long getFixedTargetUserId() { return core.fixedTargetUserId(); }
        public com.fms.role.DataScope getDataScope() { return core.dataScope(); }
        public String getUserTable() { return core.table(ActionSql.ENTERPRISE, "user"); }
        public String getMemberViewUserTable() { return core.table(ActionSql.USER_MEMBER_VIEW, "user"); }
        public String getMemberViewMembershipTable() {
            return core.identityTable(ActionSql.USER_MEMBER_VIEW, "identity_tenant_member");
        }
        public String getMemberViewIdentityTable() {
            return core.identityTable(ActionSql.USER_MEMBER_VIEW, "platform_identity_user");
        }
        public String getCreateOccupancyUserTable() { return core.table(ActionSql.USER_CREATE_OCCUPANCY, "user"); }
        public String getCreateOccupancyMemberTable() {
            return core.identityTable(ActionSql.USER_CREATE_OCCUPANCY, "identity_tenant_member");
        }
        public String getCreateOccupancyIdentityTable() {
            return core.identityTable(ActionSql.USER_CREATE_OCCUPANCY, "platform_identity_user");
        }
        public String getExportUserTable() { return core.table(ActionSql.USER_EXPORT, "user"); }
        public String getExportMemberTable() {
            return core.identityTable(ActionSql.USER_EXPORT, "identity_tenant_member");
        }
        public String getUserExportTable() { return core.table(ActionSql.USER_EXPORT, "user_export"); }
        public String getTenantAdminResetUserTable() {
            return core.table(ActionSql.USER_TENANT_ADMIN_RESET_READ, "user");
        }
        public String getTenantAdminResetRoleTable() {
            return core.table(ActionSql.USER_TENANT_ADMIN_RESET_READ, "role");
        }
        public String getRoleBindingTable() { return core.table(ActionSql.USER_ROLE_BINDING, "role"); }
        public String getTenantConfigTable() { return core.table(ActionSql.USER_CONFIGURATION, "tenant_config"); }
        public String getMemberTable() { return core.identityTable(ActionSql.IDENTITY, "identity_tenant_member"); }
        public String getResetMemberTable() {
            return core.identityTable(ActionSql.USER_RESET_IDENTITY_PROOF_READ, "identity_tenant_member");
        }
        public String getResetProfileTable() {
            return core.identityTable(ActionSql.USER_RESET_IDENTITY_PROOF_READ, "platform_identity_profile");
        }
        public String getEditAuditPlatformIdentityUserTable() {
            return core.identityTable(ActionSql.USER_EDIT_AUDIT_STATE_READ, "platform_identity_user");
        }
        public String getEditAuditMemberTable() {
            return core.identityTable(ActionSql.USER_EDIT_AUDIT_STATE_READ, "identity_tenant_member");
        }
        public void checkCurrentAction() { core.checkCurrentAction(); }
        public void requireExportFieldSession(org.mybatis.spring.SqlSessionTemplate sessions) {
            if (core.purpose != ActionPurpose.USER_EXPORT) throw actionFailure();
            requireSourceSession(sessions);
            checkCurrentAction();
        }
        public void requireSourceSession(org.mybatis.spring.SqlSessionTemplate sessions) {
            core.requireBound();
            ConnectionHolder holder = requireWritableTransaction(core.binding.source);
            if (holder != core.binding.holder || holder.getConnection() != core.binding.connection) throw actionFailure();
            requireBoundAuditSession(sessions, core.binding.source, core.binding.connection);
            core.requireBound();
        }
        public void beforeSql() { core.beforeSql(); }
        public void afterSql() { core.afterSql(); }
        @Override public void close() { core.close(); }
        public static UserManageScope requireForSql(UserManageScope scope) {
            if (scope == null) throw actionFailure();
            scope.core.claim(ActionSql.ENTERPRISE);
            return scope;
        }
        public static UserManageScope requireForExportSql(UserManageScope scope) {
            if (scope == null) throw actionFailure();
            scope.core.claim(ActionSql.USER_EXPORT);
            return scope;
        }
        public static UserManageScope requireForMemberViewSql(UserManageScope scope) {
            if (scope == null) throw actionFailure();
            scope.core.claim(ActionSql.USER_MEMBER_VIEW);
            var dataScope = scope.getDataScope();
            if (dataScope != com.fms.role.DataScope.ALL && dataScope != com.fms.role.DataScope.SELF) {
                throw actionFailure();
            }
            return scope;
        }
        public static UserManageScope requireForCreateOccupancySql(UserManageScope scope) {
            if (scope == null) throw actionFailure();
            scope.core.claim(ActionSql.USER_CREATE_OCCUPANCY);
            return scope;
        }
        public static UserManageScope requireForDeletedRead(UserManageScope scope) {
            if (scope == null || scope.core.purpose.userManageAction != UserManageAction.DELETE) throw actionFailure();
            return requireForSql(scope);
        }
        public static UserManageScope requireForCreatedRead(UserManageScope scope) {
            if (scope == null || scope.core.purpose.userManageAction != UserManageAction.CREATE) throw actionFailure();
            return requireForSql(scope);
        }
        public static UserManageScope requireForIdentitySql(UserManageScope scope) {
            if (scope == null) throw actionFailure();
            scope.core.claim(ActionSql.IDENTITY);
            return scope;
        }
        public static UserManageScope requireForResetIdentityProofSql(UserManageScope scope) {
            if (scope == null) throw actionFailure();
            scope.core.claim(ActionSql.USER_RESET_IDENTITY_PROOF_READ);
            return scope;
        }
        public static UserManageScope requireForTenantAdminResetSql(UserManageScope scope) {
            if (scope == null) throw actionFailure();
            scope.core.claim(ActionSql.USER_TENANT_ADMIN_RESET_READ);
            return scope;
        }
        public static UserManageScope requireFixedTargetUserId(UserManageScope scope, long userId) {
            if (scope == null) throw actionFailure();
            scope.core.requireFixedTargetUserId(userId);
            return scope;
        }
        public static UserManageScope requireForEditAuditStateSql(UserManageScope scope) {
            if (scope == null) throw actionFailure();
            scope.core.claim(ActionSql.USER_EDIT_AUDIT_STATE_READ);
            return scope;
        }
        public static UserManageScope requireForConfigurationSql(UserManageScope scope) {
            if (scope == null) throw actionFailure();
            scope.core.claim(ActionSql.USER_CONFIGURATION);
            return scope;
        }
        public static UserManageScope requireForRoleBindingSql(UserManageScope scope) {
            if (scope == null) throw actionFailure();
            scope.core.claim(ActionSql.USER_ROLE_BINDING);
            return scope;
        }
        public static UserManageScope requireForCredentialCreateSql(UserManageScope scope) {
            if (scope == null) throw actionFailure();
            scope.core.claim(ActionSql.USER_CREDENTIAL_CREATE);
            return scope;
        }
        public static UserManageScope requireForCredentialResetSql(UserManageScope scope) {
            if (scope == null) throw actionFailure();
            scope.core.claim(ActionSql.USER_CREDENTIAL_RESET);
            return scope;
        }
    }

    /** 只借用原用户/角色写动作与连接，向同一企业追加一条管理成功审计。 */
    public static final class ManagementAuditAppendScope implements AutoCloseable {
        private final ActionCore core;
        private volatile boolean active = true;
        private com.fms.audit.TenantAuditEventRow frozenRow;
        private AuditSourceColumns sourceColumns;
        private org.springframework.security.core.Authentication frozenAuthentication;
        private org.springframework.web.context.request.RequestAttributes frozenRequest;
        private boolean auditSqlStarted;
        private boolean auditSqlClaimed;
        private int auditStage;

        private ManagementAuditAppendScope(ActionCore core) { this.core = core; }

        public Long getTenantId() { requireActive(); return core.tenantId(); }
        public String getTenantCode() { requireActive(); return core.tenant(); }
        public Long getOperatorUserId() { requireActive(); return core.userId(); }
        public Long getFixedTargetUserId() { requireActive(); return core.fixedTargetUserId(); }
        public boolean isPlatformActor() {
            requireActive();
            core.requireObservation();
            return core.platformUserManage;
        }
        public UserManageAction getUserAction() {
            requireActive();
            core.requireObservation();
            return core.purpose.userManageAction;
        }
        public RoleManageAction getRoleAction() {
            requireActive();
            core.requireObservation();
            return core.purpose.roleManageAction;
        }
        public void checkCurrentAction() {
            requireActive();
            if (frozenRow == null) core.checkCurrentAction();
        }
        public void beforeSql() {
            requireActive();
            if (frozenRow == null) {
                core.beforeSql();
            } else {
                if (auditSqlStarted || auditSqlClaimed || (auditStage != 0 && auditStage != 2)) throw actionFailure();
                auditSqlStarted = true;
            }
        }
        public void afterSql() {
            requireActive();
            if (frozenRow == null) {
                core.afterSql();
            } else {
                if (!auditSqlStarted || !auditSqlClaimed) throw actionFailure();
                auditSqlStarted = false;
                auditSqlClaimed = false;
            }
        }
        public String getAuditEventTable() {
            requireActive();
            if (frozenRow != null) {
                if (!auditSqlStarted || !auditSqlClaimed || auditStage != 3) throw actionFailure();
                return core.tablePrefix + "_audit_event";
            }
            return core.table(ActionSql.MANAGEMENT_AUDIT_APPEND, "audit_event");
        }
        public String getAuditIdentityGuardTable() {
            requireActive();
            if (frozenRow == null || !auditSqlStarted || !auditSqlClaimed || auditStage != 1) throw actionFailure();
            return core.tablePrefix + "_audit_identity_guard";
        }
        public void requireAuditSession(org.mybatis.spring.SqlSessionTemplate sessions) {
            requireActive();
            requireBoundAuditSession(sessions, core.binding.source, core.binding.connection);
        }
        public void freezeForAudit(com.fms.audit.TenantAuditEventRow row,
            com.fms.audit.TenantBusinessAuditWriter.ManagementAuditSource source) {
            requireActive();
            if (frozenRow != null || row == null || !Objects.equals(core.tenant, row.tenantCode())
                || core.periodParentScope != null || core.managementAuditSealed) throw actionFailure();
            if (core.purpose.userManageAction == UserManageAction.EXPORT
                && (!"USER_EXPORT".equals(row.targetType()) || (!"USER_EXPORT_PUBLISH".equals(row.actionType())
                    && !"USER_EXPORT_DOWNLOAD".equals(row.actionType())))) throw actionFailure();
            core.checkCurrentAction();
            if (core.phase.get() != ActionPhase.IDLE || core.tablePrefix == null
                || !core.tablePrefix.equals(core.tenant.toLowerCase(Locale.ROOT))) throw actionFailure();
            var sourceIdentity = source == null ? null : source.claim(this, row);
            sourceColumns = AuditSourceColumns.forTenant(sourceIdentity, core.tenantId());
            frozenAuthentication = core.securityContext.getAuthentication();
            if (frozenAuthentication == null || !frozenAuthentication.isAuthenticated()) throw actionFailure();
            frozenRequest = org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();
            frozenRow = row;
            core.managementAuditSealed = true;
        }
        public void confirmAuditIdentityLock() {
            requireActive();
            if (frozenRow == null || auditStage != 1 || auditSqlStarted || auditSqlClaimed) throw actionFailure();
            auditStage = 2;
        }
        public void requireFrozenAuditRow(com.fms.audit.TenantAuditEventRow row) {
            requireActive();
            if (frozenRow == null || frozenRow != row || auditStage != 3 || !auditSqlStarted || !auditSqlClaimed) {
                throw actionFailure();
            }
        }
        public AuditSourceColumns getSourceColumns() {
            if (auditStage == 2) requireClaimedComparison();
            else requireFrozenAuditRow(frozenRow);
            return sourceColumns;
        }
        public AuditSourceColumns sourceForComparison() {
            requireActive();
            if (frozenRow == null || auditStage != 2 || auditSqlStarted || auditSqlClaimed) throw actionFailure();
            return sourceColumns.eventKey == null ? null : sourceColumns;
        }
        public String getComparisonEventTable() {
            requireClaimedComparison();
            return core.tablePrefix + "_audit_event";
        }
        public String getAuditArchiveIndexTable() {
            requireClaimedComparison();
            return core.tablePrefix + "_audit_archive_index";
        }
        private void requireClaimedComparison() {
            requireActive();
            if (frozenRow == null || auditStage != 2 || sourceColumns.eventKey == null
                || !auditSqlStarted || !auditSqlClaimed) throw actionFailure();
        }
        private void requireActive() {
            if (!active) throw actionFailure();
            core.requireBound();
            if (frozenRow != null && (core.securityContext.getAuthentication() != frozenAuthentication
                || org.springframework.web.context.request.RequestContextHolder.getRequestAttributes() != frozenRequest)) {
                throw actionFailure();
            }
        }
        @Override public void close() { active = false; }

        public static ManagementAuditAppendScope requireForSql(ManagementAuditAppendScope scope) {
            if (scope == null) throw actionFailure();
            scope.requireActive();
            if (scope.frozenRow == null) {
                scope.core.claim(ActionSql.MANAGEMENT_AUDIT_APPEND);
            } else {
                if (!scope.auditSqlStarted || scope.auditSqlClaimed || scope.auditStage != 2) throw actionFailure();
                scope.auditSqlClaimed = true;
                scope.auditStage = 3;
            }
            return scope;
        }
        public static ManagementAuditAppendScope requireForIdentityLock(ManagementAuditAppendScope scope) {
            if (scope == null) throw actionFailure();
            scope.requireActive();
            if (scope.frozenRow == null || !scope.auditSqlStarted || scope.auditSqlClaimed || scope.auditStage != 0) {
                throw actionFailure();
            }
            scope.auditSqlClaimed = true;
            scope.auditStage = 1;
            return scope;
        }
        public static ManagementAuditAppendScope requireForIdentityComparison(ManagementAuditAppendScope scope) {
            if (scope == null) throw actionFailure();
            scope.requireActive();
            if (scope.frozenRow == null || scope.auditStage != 2 || scope.sourceColumns.eventKey == null
                || !scope.auditSqlStarted || scope.auditSqlClaimed) throw actionFailure();
            scope.auditSqlClaimed = true;
            return scope;
        }
    }

    /** 模块13既有成功事件的固定owner表追加能力；scope不授予关系或业务表访问。 */
    public static final class CrossAuthorizationAuditAppendScope implements AutoCloseable {
        private final RouteBinding binding;
        private final Long tenantId;
        private final String tenantCode;
        private final String tenantName;
        private final int crossTenant;
        private final String sourceTenantCode;
        private final String actorHomeTenantCode;
        private final String moduleCode;
        private final String targetType;
        private final String actionType;
        private final String targetCode;
        private final String changeSummary;
        private final String beforeSnapshot;
        private final String afterSnapshot;
        private final PlatformIdentityAuthorizationReader.PlatformManagementActor platformActor;
        private final String actionKind;
        private final AuditSourceColumns sourceColumns;
        private final String occurredAtIso;
        private final boolean newRelationSource;
        private final Thread owner = Thread.currentThread();
        private final org.springframework.security.core.context.SecurityContext security =
            SecurityContextHolder.getContext();
        private final org.springframework.security.core.Authentication authentication = security.getAuthentication();
        private final org.springframework.web.context.request.RequestAttributes request =
            org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();
        private final String clientIp = request instanceof org.springframework.web.context.request.ServletRequestAttributes servlet
            && servlet.getRequest() != null ? servlet.getRequest().getRemoteAddr() : null;
        private volatile boolean active = true;
        private boolean beforeSql;
        private boolean claimed;
        private int auditStage;

        private CrossAuthorizationAuditAppendScope(RouteBinding binding, TenantDirectoryRow ownerDirectory,
            int crossTenant, String sourceTenantCode, String actorHomeTenantCode, String moduleCode,
            String targetType, String actionType, String targetCode, String changeSummary,
            String beforeSnapshot, String afterSnapshot,
            PlatformIdentityAuthorizationReader.PlatformManagementActor platformActor, String actionKind) {
            this(binding, ownerDirectory, crossTenant, sourceTenantCode, actorHomeTenantCode, moduleCode,
                targetType, actionType, targetCode, changeSummary, beforeSnapshot, afterSnapshot, platformActor,
                actionKind, null, null, false);
        }

        private CrossAuthorizationAuditAppendScope(RouteBinding binding, TenantDirectoryRow ownerDirectory,
            int crossTenant, String sourceTenantCode, String actorHomeTenantCode, String moduleCode,
            String targetType, String actionType, String targetCode, String changeSummary,
            String beforeSnapshot, String afterSnapshot,
            PlatformIdentityAuthorizationReader.PlatformManagementActor platformActor, String actionKind,
            com.fms.audit.TenantBusinessAuditPort.AuditEventIdentity identity, String occurredAtIso,
            boolean newRelationSource) {
            this.binding = binding;
            this.tenantId = ownerDirectory.getId();
            this.tenantCode = ownerDirectory.getTenantCode();
            this.tenantName = ownerDirectory.getTenantName();
            this.crossTenant = crossTenant;
            this.sourceTenantCode = sourceTenantCode;
            this.actorHomeTenantCode = actorHomeTenantCode;
            this.moduleCode = moduleCode;
            this.targetType = targetType;
            this.actionType = actionType;
            this.targetCode = targetCode;
            this.changeSummary = changeSummary;
            this.beforeSnapshot = beforeSnapshot;
            this.afterSnapshot = afterSnapshot;
            this.platformActor = platformActor;
            this.actionKind = actionKind;
            this.sourceColumns = AuditSourceColumns.forTenant(identity, tenantId);
            this.occurredAtIso = occurredAtIso;
            this.newRelationSource = newRelationSource;
        }

        public Long getTenantId() { requireBound(); return tenantId; }
        public String getTenantCode() { requireBound(); return tenantCode; }
        public String getTenantName() { requireBound(); return tenantName; }
        public int getCrossTenant() { requireBound(); return crossTenant; }
        public String getSourceTenantCode() { requireBound(); return sourceTenantCode; }
        public String getActorHomeTenantCode() { requireBound(); return actorHomeTenantCode; }
        public String getModuleCode() { requireBound(); return moduleCode; }
        public String getTargetType() { requireBound(); return targetType; }
        public String getActionType() { requireBound(); return actionType; }
        public String getTargetCode() { requireBound(); return targetCode; }
        public String getChangeSummary() { requireBound(); return changeSummary; }
        public String getBeforeSnapshot() { requireBound(); return beforeSnapshot; }
        public String getAfterSnapshot() { requireBound(); return afterSnapshot; }
        public String getActionKind() { requireBound(); return actionKind; }
        public String getOccurredAtIso() { requireBound(); return occurredAtIso; }
        public boolean usesNewRelationId() { requireBound(); return newRelationSource; }
        public AuditSourceColumns getSourceColumns() {
            requireClaimedSql();
            if (auditStage != 4 && (!canCompare() || sourceColumns.eventKey == null)) throw actionFailure();
            return sourceColumns;
        }
        public AuditSourceColumns sourceForComparison() {
            requireBound();
            if (!canCompare() || beforeSql || claimed) throw actionFailure();
            return sourceColumns.eventKey == null ? null : sourceColumns;
        }
        public void requireArchiveComparison(AuditSourceColumns columns) {
            requireBound();
            if (auditStage != 3 || beforeSql || claimed || columns != sourceColumns || sourceColumns.eventKey == null) {
                throw actionFailure();
            }
        }
        public boolean isPlatformActor() { requireBound(); return platformActor != null; }
        public PlatformIdentityAuthorizationReader.PlatformManagementActor getPlatformActor() {
            requireBound();
            if (platformActor == null) throw actionFailure();
            return platformActor;
        }
        public String getAuditEventTable() {
            requireClaimedSql();
            return tenantCode.toLowerCase(Locale.ROOT) + "_audit_event";
        }
        public String getAuditIdentityGuardTable() {
            requireClaimedSql();
            if (auditStage != 2) throw actionFailure();
            return tenantCode.toLowerCase(Locale.ROOT) + "_audit_identity_guard";
        }
        public String getAuditArchiveIndexTable() {
            requireClaimedSql();
            if (!canCompare() || sourceColumns.eventKey == null) throw actionFailure();
            return tenantCode.toLowerCase(Locale.ROOT) + "_audit_archive_index";
        }
        public void confirmIdentityLock(List<Integer> rows) {
            requireBound();
            if (auditStage != 2 || beforeSql || claimed || !List.of(1).equals(rows)) throw actionFailure();
            auditStage = 3;
        }
        private boolean canCompare() { return auditStage == 1 || auditStage == 3; }
        public void requireAuditSession(org.mybatis.spring.SqlSessionTemplate sessions) {
            requireBound();
            requireBoundAuditSession(sessions, binding.source, binding.connection);
        }
        public void beforeSql() {
            requireBound();
            if (beforeSql || claimed) throw actionFailure();
            beforeSql = true;
        }
        public void afterSql() {
            requireClaimedSql();
            claimed = false;
            beforeSql = false;
        }
        private void requireBound() {
            if (!active || Thread.currentThread() != owner) throw actionFailure();
            binding.requireBinding();
            if (requireWritableTransaction(binding.source) != binding.holder) throw actionFailure();
            if (SecurityContextHolder.getContext() != security || security.getAuthentication() != authentication
                || org.springframework.web.context.request.RequestContextHolder.getRequestAttributes() != request
                || !(request instanceof org.springframework.web.context.request.ServletRequestAttributes servlet)
                || servlet.getRequest() == null || clientIp == null || clientIp.isBlank()
                || !clientIp.equals(servlet.getRequest().getRemoteAddr())
                || (platformActor != null && !clientIp.equals(platformActor.clientIp()))) throw actionFailure();
        }
        private void requireClaimedSql() {
            requireBound();
            if (!beforeSql || !claimed) throw actionFailure();
        }
        @Override public void close() { active = false; binding.close(); }

        public static CrossAuthorizationAuditAppendScope requireForSql(CrossAuthorizationAuditAppendScope scope) {
            if (scope == null) throw actionFailure();
            scope.requireBound();
            if (!scope.beforeSql || scope.claimed) throw actionFailure();
            scope.claimed = true;
            return scope;
        }
        public static CrossAuthorizationAuditAppendScope requireForAllocation(
            CrossAuthorizationAuditAppendScope scope) {
            CrossAuthorizationAuditAppendScope checked = requireForSql(scope);
            if (checked.auditStage != 0) throw actionFailure();
            checked.auditStage = 1;
            return checked;
        }
        public static CrossAuthorizationAuditAppendScope requireForIdentityLock(
            CrossAuthorizationAuditAppendScope scope) {
            CrossAuthorizationAuditAppendScope checked = requireForSql(scope);
            if (checked.auditStage != 1) throw actionFailure();
            checked.auditStage = 2;
            return checked;
        }
        public static CrossAuthorizationAuditAppendScope requireForInsert(
            CrossAuthorizationAuditAppendScope scope) {
            CrossAuthorizationAuditAppendScope checked = requireForSql(scope);
            if (checked.auditStage != 3) throw actionFailure();
            checked.auditStage = 4;
            return checked;
        }
        public static CrossAuthorizationAuditAppendScope requireForIdentityComparison(CrossAuthorizationAuditAppendScope scope) {
            CrossAuthorizationAuditAppendScope checked = requireForSql(scope);
            if (!checked.canCompare() || checked.sourceColumns.eventKey == null) throw actionFailure();
            return checked;
        }
    }

    /** 仅原13到期批次的固定SYSTEM_TASK owner表追加能力。 */
    public static final class CrossAuthorizationExpirationAuditAppendScope implements AutoCloseable {
        private final DataSource source;
        private final ConnectionHolder holder;
        private final Connection connection;
        private final Long tenantId;
        private final String tenantCode;
        private final String tenantName;
        private final com.fms.crossauth.CrossTenantAuthorizationService.ExpirationInvocation invocation;
        private final String actionType;
        private final String targetCode;
        private final String changeSummary;
        private final String beforeSnapshot;
        private final String afterSnapshot;
        private final AuditSourceColumns sourceColumns;
        private final String occurredAtIso;
        private final Thread owner = Thread.currentThread();
        private volatile boolean active = true;
        private boolean beforeSql;
        private boolean claimed;
        private int auditStage;

        private CrossAuthorizationExpirationAuditAppendScope(DataSource source, ConnectionHolder holder,
            Connection connection, TenantDirectoryRow directory,
            com.fms.crossauth.CrossTenantAuthorizationService.ExpirationInvocation invocation,
            String actionType, String targetCode, String changeSummary, String beforeSnapshot, String afterSnapshot,
            com.fms.audit.TenantBusinessAuditPort.AuditEventIdentity identity, String occurredAtIso) {
            this.source = source;
            this.holder = holder;
            this.connection = connection;
            this.tenantId = directory.getId();
            this.tenantCode = directory.getTenantCode();
            this.tenantName = directory.getTenantName();
            this.invocation = invocation;
            this.actionType = actionType;
            this.targetCode = targetCode;
            this.changeSummary = changeSummary;
            this.beforeSnapshot = beforeSnapshot;
            this.afterSnapshot = afterSnapshot;
            this.sourceColumns = AuditSourceColumns.forTenant(identity, tenantId);
            this.occurredAtIso = occurredAtIso;
        }

        public Long getTenantId() { requireBound(); return tenantId; }
        public String getTenantCode() { requireBound(); return tenantCode; }
        public String getTenantName() { requireBound(); return tenantName; }
        public String getActionType() { requireBound(); return actionType; }
        public String getTargetCode() { requireBound(); return targetCode; }
        public String getChangeSummary() { requireBound(); return changeSummary; }
        public String getBeforeSnapshot() { requireBound(); return beforeSnapshot; }
        public String getAfterSnapshot() { requireBound(); return afterSnapshot; }
        public boolean isTestInvocation() { requireBound(); return invocation.isTestInvocation(); }
        void requireArchiveSource(com.fms.crossauth.CrossTenantAuthorizationService.ExpirationArchiveSource proof) {
            requireBound();
            proof.requireInvocation(invocation);
        }
        public String getOccurredAtIso() { requireBound(); return occurredAtIso; }
        public AuditSourceColumns getSourceColumns() {
            requireClaimedSql();
            if (auditStage != 4 && (!canCompare() || sourceColumns.eventKey == null)) throw actionFailure();
            return sourceColumns;
        }
        public AuditSourceColumns sourceForComparison() {
            requireBound();
            if (!canCompare() || beforeSql || claimed) throw actionFailure();
            return sourceColumns.eventKey == null ? null : sourceColumns;
        }
        public void requireArchiveComparison(AuditSourceColumns columns) {
            requireBound();
            if (auditStage != 3 || beforeSql || claimed || columns != sourceColumns || sourceColumns.eventKey == null) {
                throw actionFailure();
            }
        }
        public String getAuditEventTable() {
            requireClaimedSql();
            return tenantCode.toLowerCase(Locale.ROOT) + "_audit_event";
        }
        public String getAuditArchiveIndexTable() {
            requireClaimedSql();
            if (!canCompare() || sourceColumns.eventKey == null) throw actionFailure();
            return tenantCode.toLowerCase(Locale.ROOT) + "_audit_archive_index";
        }
        public String getAuditIdentityGuardTable() {
            requireClaimedSql();
            if (auditStage != 2) throw actionFailure();
            return tenantCode.toLowerCase(Locale.ROOT) + "_audit_identity_guard";
        }
        public void confirmIdentityLock(List<Integer> rows) {
            requireBound();
            if (auditStage != 2 || beforeSql || claimed || !List.of(1).equals(rows)) throw actionFailure();
            auditStage = 3;
        }
        private boolean canCompare() { return auditStage == 1 || auditStage == 3; }
        public void requireAuditSession(org.mybatis.spring.SqlSessionTemplate sessions) {
            requireBound();
            requireBoundAuditSession(sessions, source, connection);
        }
        public void beforeSql() {
            requireBound();
            if (beforeSql || claimed) throw actionFailure();
            beforeSql = true;
        }
        public void afterSql() {
            requireClaimedSql();
            claimed = false;
            beforeSql = false;
        }
        private void requireBound() {
            if (!active || Thread.currentThread() != owner) throw actionFailure();
            invocation.requireCurrent();
            ConnectionHolder current = requireWritableTransaction(source);
            if (current != holder || current.getConnection() != connection) throw actionFailure();
        }
        private void requireClaimedSql() {
            requireBound();
            if (!beforeSql || !claimed) throw actionFailure();
        }
        @Override public void close() { active = false; }
        public static CrossAuthorizationExpirationAuditAppendScope requireForSql(
            CrossAuthorizationExpirationAuditAppendScope scope) {
            if (scope == null) throw actionFailure();
            scope.requireBound();
            if (!scope.beforeSql || scope.claimed) throw actionFailure();
            scope.claimed = true;
            return scope;
        }
        public static CrossAuthorizationExpirationAuditAppendScope requireForAllocation(
            CrossAuthorizationExpirationAuditAppendScope scope) {
            CrossAuthorizationExpirationAuditAppendScope checked = requireForSql(scope);
            if (checked.auditStage != 0) throw actionFailure();
            checked.auditStage = 1;
            return checked;
        }
        public static CrossAuthorizationExpirationAuditAppendScope requireForIdentityLock(
            CrossAuthorizationExpirationAuditAppendScope scope) {
            CrossAuthorizationExpirationAuditAppendScope checked = requireForSql(scope);
            if (checked.auditStage != 1) throw actionFailure();
            checked.auditStage = 2;
            return checked;
        }
        public static CrossAuthorizationExpirationAuditAppendScope requireForInsert(
            CrossAuthorizationExpirationAuditAppendScope scope) {
            CrossAuthorizationExpirationAuditAppendScope checked = requireForSql(scope);
            if (checked.auditStage != 3) throw actionFailure();
            checked.auditStage = 4;
            return checked;
        }
        public static CrossAuthorizationExpirationAuditAppendScope requireForIdentityComparison(
            CrossAuthorizationExpirationAuditAppendScope scope) {
            CrossAuthorizationExpirationAuditAppendScope checked = requireForSql(scope);
            if (!checked.canCompare() || checked.sourceColumns.eventKey == null) throw actionFailure();
            return checked;
        }
    }

    /** 仅平台权限拒绝写入既有公共表，不映射成system企业的audit_event。 */
    public static final class PlatformPermissionDeniedAuditAppendScope implements AutoCloseable {
        private final RouteBinding binding;
        private final PlatformIdentityAuthorizationReader.PlatformManagementActor actor;
        private final String moduleCode;
        private final String targetType;
        private final String targetCode;
        private final String changeSummary;
        private final String beforeState;
        private final String afterState;
        private final Thread owner = Thread.currentThread();
        private volatile boolean active = true;
        private boolean beforeSql;
        private boolean claimed;
        private int auditStage;

        private PlatformPermissionDeniedAuditAppendScope(RouteBinding binding,
            PlatformIdentityAuthorizationReader.PlatformManagementActor actor, String moduleCode,
            String targetType, String targetCode, String changeSummary, String beforeState, String afterState) {
            this.binding = binding;
            this.actor = actor;
            this.moduleCode = moduleCode;
            this.targetType = targetType;
            this.targetCode = targetCode;
            this.changeSummary = changeSummary;
            this.beforeState = beforeState;
            this.afterState = afterState;
        }
        public long getOperatorUserId() { requireBound(); return actor.userId(); }
        public String getOperatorUsername() { requireBound(); return actor.username(); }
        public String getOperatorRealName() { requireBound(); return actor.realName(); }
        public String getClientIp() { requireBound(); return actor.clientIp(); }
        public String getModuleCode() { requireBound(); return moduleCode; }
        public String getActionType() { requireBound(); return "权限拒绝"; }
        public String getTargetType() { requireBound(); return targetType; }
        public String getTargetCode() { requireBound(); return targetCode; }
        public String getChangeSummary() { requireBound(); return changeSummary; }
        public String getBeforeState() { requireBound(); return beforeState; }
        public String getAfterState() { requireBound(); return afterState; }
        public void beforeSql() {
            requireBound();
            if (beforeSql || claimed) throw actionFailure();
            beforeSql = true;
        }
        public void afterSql() {
            requireBound();
            if (!beforeSql || !claimed) throw actionFailure();
            claimed = false;
            beforeSql = false;
        }
        private void requireBound() {
            if (!active || Thread.currentThread() != owner) throw actionFailure();
            binding.requireBinding();
            requireWritableTransaction(binding.source);
            if (binding.principal.userId() != actor.userId()
                || !Objects.equals(binding.principal.username(), actor.username())
                || !"system".equalsIgnoreCase(binding.principal.tenantCode())
                || binding.principal.isCrossTenant()) throw actionFailure();
        }
        @Override public void close() { active = false; binding.close(); }
        public static PlatformPermissionDeniedAuditAppendScope requireForSql(
            PlatformPermissionDeniedAuditAppendScope scope) {
            if (scope == null) throw actionFailure();
            scope.requireBound();
            if (!scope.beforeSql || scope.claimed) throw actionFailure();
            scope.claimed = true;
            return scope;
        }
        public static PlatformPermissionDeniedAuditAppendScope requireForAllocation(
            PlatformPermissionDeniedAuditAppendScope scope) {
            PlatformPermissionDeniedAuditAppendScope checked = requireForSql(scope);
            if (checked.auditStage != 0) throw actionFailure();
            checked.auditStage = 1;
            return checked;
        }
        public static PlatformPermissionDeniedAuditAppendScope requireForIdentityLock(
            PlatformPermissionDeniedAuditAppendScope scope) {
            PlatformPermissionDeniedAuditAppendScope checked = requireForSql(scope);
            if (checked.auditStage != 1) throw actionFailure();
            checked.auditStage = 2;
            return checked;
        }
        public static PlatformPermissionDeniedAuditAppendScope requireForInsert(
            PlatformPermissionDeniedAuditAppendScope scope) {
            PlatformPermissionDeniedAuditAppendScope checked = requireForSql(scope);
            if (checked.auditStage != 2) throw actionFailure();
            checked.auditStage = 3;
            return checked;
        }
    }

    public static final class RoleManageScope implements AutoCloseable {
        private final ActionCore core;
        private RoleManageScope(ActionCore core) { this.core = core; }
        public String getTenantCode() { return core.tenant(); }
        public Long getTenantId() { return core.tenantId(); }
        public String getRoleTable() { return core.table(ActionSql.ENTERPRISE, "role"); }
        public String getUserTable() { return core.table(ActionSql.ENTERPRISE, "user"); }
        public String getListRoleTable() { return core.table(ActionSql.ROLE_LIST_MEMBER_COUNT, "role"); }
        public String getListUserTable() { return core.table(ActionSql.ROLE_LIST_MEMBER_COUNT, "user"); }
        public String getListMemberTable() {
            return core.identityTable(ActionSql.ROLE_LIST_MEMBER_COUNT, "identity_tenant_member");
        }
        public String getListIdentityTable() {
            return core.identityTable(ActionSql.ROLE_LIST_MEMBER_COUNT, "platform_identity_user");
        }
        public static RoleManageScope requireForListSql(RoleManageScope scope) {
            if (scope == null) throw actionFailure();
            scope.core.claim(ActionSql.ROLE_LIST_MEMBER_COUNT);
            return scope;
        }
        public String getFieldPermissionTable() {
            if (core.purpose.roleManageAction == RoleManageAction.CREATE
                || core.purpose.roleManageAction == RoleManageAction.UPDATE) core.requireCurrentPermission("role:config");
            else if (core.purpose.roleManageAction != RoleManageAction.DELETE) throw core.fail();
            return core.table(ActionSql.ENTERPRISE, "role_field_permission");
        }
        public void requireSourceSession(org.mybatis.spring.SqlSessionTemplate sessions) {
            if (core.purpose.roleManageAction != RoleManageAction.CREATE
                && core.purpose.roleManageAction != RoleManageAction.UPDATE
                && core.purpose.roleManageAction != RoleManageAction.DELETE) throw core.fail();
            core.checkCurrentAction();
            if (!Integer.valueOf(TransactionDefinition.ISOLATION_READ_COMMITTED)
                    .equals(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel())) throw core.fail();
            requireBoundAuditSession(sessions, core.binding.source, core.binding.connection);
            core.requireBound();
        }
        /** UPDATE读目标时允许edit或config任一真实ALL，不把SELF扩大为ALL。 */
        public void requireAnyAllUpdateScope() {
            core.checkCurrentAction();
            core.requireAnyAllRoleUpdate();
        }        /** 角色对象未登记SELF归属，实际动作须有ALL范围。 */
        public void requireAllActionScope() {
            core.checkCurrentAction();
            if (core.actionGrant == null || core.actionGrant.dataScope() != com.fms.role.DataScope.ALL) throw core.fail();
        }
        /** 编辑与配置分别核自身动作及范围，不由另一动作补权。 */
        public void requireAllPermissionScope(RoleManagePermission permission) {
            if (permission == null) throw actionFailure();
            core.requireCurrentPermission(permission.permission);
            if (core.actionGrant == null || core.actionGrant.dataScope() != com.fms.role.DataScope.ALL) throw core.fail();
        }        public void requireCurrentPermission(RoleManagePermission permission) {
            if (permission == null) throw actionFailure();
            core.requireCurrentPermission(permission.permission);
        }
        public void checkCurrentAction() { core.checkCurrentAction(); }
        public void beforeSql() { core.beforeSql(); }
        public void afterSql() { core.afterSql(); }
        @Override public void close() { core.close(); }
        public static RoleManageScope requireForSql(RoleManageScope scope) {
            if (scope == null) throw actionFailure();
            scope.core.claim(ActionSql.ENTERPRISE);
            return scope;
        }
    }

    /** 枚举真实公共目录中的折旧任务候选；只返回路由签发的不透明目标。 */
    public List<ScheduledTenantTarget> scheduledTargets(AssetDepreciationScheduler.Invocation invocation) {
        if (invocation == null) throw actionFailure();
        invocation.requireActive();
        return scheduledTargets(invocation, ScheduledTaskKind.ASSET_DEPRECIATION, invocation.period());
    }

    /** 枚举真实公共目录中的资金自动制证候选；只返回路由签发的不透明目标。 */
    public List<ScheduledTenantTarget> scheduledTargets(FundVoucherAutomationScheduler.Invocation invocation) {
        if (invocation == null) throw actionFailure();
        invocation.requireActive();
        return scheduledTargets(invocation, ScheduledTaskKind.FUND_AUTO_VOUCHER, invocation.period());
    }

    public List<ScheduledTenantTarget> scheduledTargets(AccountingPeriodScheduler.Invocation invocation) {
        if (invocation == null) throw actionFailure();
        return scheduledTargets(invocation, ScheduledTaskKind.ACCOUNTING_PERIOD_BACKFILL, invocation.period());
    }

    /** 调度目标是目录快照提示，不是后续阶段执行授权；执行阶段仍须重新锁定和核验。 */
    private List<ScheduledTenantTarget> scheduledTargets(Object invocation, ScheduledTaskKind kind, YearMonth period) {
        requireScheduledInvocation(invocation, kind, period);
        ConnectionHolder holder = requireTransaction(source);
        if (!TransactionSynchronizationManager.isCurrentTransactionReadOnly()) {
            throw new TenantLifecycleFenceException("定时任务目标枚举要求只读READ_COMMITTED事务");
        }
        Connection connection = holder.getConnection();
        try {
            List<TenantDirectoryRow> rows = directory.findAllDirectories();
            var targets = new java.util.ArrayList<ScheduledTenantTarget>();
            for (TenantDirectoryRow row : rows) {
                if (row == null) throw actionFailure();
                row.requireConsistent();
                if (!"enabled".equals(row.getStatus()) || "system".equalsIgnoreCase(row.getTenantCode())) continue;
                if (scheduledSwitchEnabled(connection, row, kind, false)) {
                    targets.add(new ScheduledTenantTarget(invocation, kind, period, row.getId(),
                        row.getTenantCode(), Thread.currentThread()));
                }
            }
            requireScheduledInvocation(invocation, kind, period);
            ConnectionHolder current = requireTransaction(source);
            if (current != holder || current.getConnection() != connection
                || !TransactionSynchronizationManager.isCurrentTransactionReadOnly()) throw actionFailure();
            return List.copyOf(targets);
        } catch (SQLException failure) {
            throw new TenantLifecycleFenceException("定时任务企业开关无法核验");
        }
    }

    /** 折旧阶段使用可信目标重取企业目录，并持有生命周期排他锁到原事务结束。 */
    public ScheduledTaskScope currentScheduledTask(AssetDepreciationScheduler.Invocation invocation,
        ScheduledTenantTarget target) {
        if (invocation == null) throw actionFailure();
        invocation.requireActive();
        return openScheduledTask(invocation, target, ScheduledTaskKind.ASSET_DEPRECIATION, invocation.period());
    }

    /** 资金阶段使用可信目标重取企业目录，并持有生命周期排他锁到原事务结束。 */
    public ScheduledTaskScope currentScheduledTask(FundVoucherAutomationScheduler.Invocation invocation,
        ScheduledTenantTarget target) {
        if (invocation == null) throw actionFailure();
        invocation.requireActive();
        return openScheduledTask(invocation, target, ScheduledTaskKind.FUND_AUTO_VOUCHER, invocation.period());
    }

    public ScheduledTaskScope currentScheduledTask(AccountingPeriodScheduler.Invocation invocation,
        ScheduledTenantTarget target) {
        if (invocation == null) throw actionFailure();
        return openScheduledTask(invocation, target, ScheduledTaskKind.ACCOUNTING_PERIOD_BACKFILL, invocation.period());
    }

    public PeriodBusinessScope currentScheduledPeriodBackfill(ScheduledTaskScope scope) {
        if (scope == null || scope.getTaskKind() != ScheduledTaskKind.ACCOUNTING_PERIOD_BACKFILL) throw actionFailure();
        var action = PeriodBusinessAction.SCHEDULED_BACKFILL;
        return new PeriodBusinessScope(scheduledBusinessCore(scope, action.sqlAccess), action);
    }

    private ScheduledTaskScope openScheduledTask(Object invocation, ScheduledTenantTarget target,
        ScheduledTaskKind kind, YearMonth period) {
        requireScheduledTarget(invocation, target, kind, period);
        ConnectionHolder holder = requireWritableTransaction(source);
        Connection connection = holder.getConnection();
        var binding = new ScheduledBinding(source, holder, connection, Thread.currentThread(), invocation,
            target, kind, period, SecurityContextHolder.getContext());
        try {
            TransactionSynchronizationManager.registerSynchronization(binding);
            binding.requireBinding();
            TenantLifecycleFenceState locked = fences.lockForUpdate(target.tenantCode);
            binding.requireTransactionBinding();
            TenantDirectoryRow row = directory.findDirectory(target.tenantCode);
            binding.requireTransactionBinding();
            validateScheduledDirectory(row, locked, target);
            requireEnabled(row);
            binding.installDirectory(row, locked);
            binding.requireBinding();
            if (!scheduledSwitchEnabled(connection, row, kind, true)) throw actionFailure();
            binding.requireBinding();
            return new ScheduledTaskScope(binding, row.getTenantName(), kind, period);
        } catch (SQLException failure) {
            binding.close();
            throw new TenantLifecycleFenceException("定时任务企业开关无法核验");
        } catch (RuntimeException | Error failure) {
            binding.close();
            throw failure;
        }
    }

    /** 任务写入沿用目录中既有自动折旧动作与固定表动词集合。 */
    public AssetBusinessScope currentScheduledAssetBusiness(ScheduledTaskScope scope,
        AssetBusinessAction action) {
        if (scope == null || action != AssetBusinessAction.DEPRECIATION_EXECUTE
            || scope.getTaskKind() != ScheduledTaskKind.ASSET_DEPRECIATION) throw actionFailure();
        return scheduledAssetBusiness(scope, action);
    }

    /** 资金自动制证只取得既有自动任务动作的固定表动词集合。 */
    public FundBusinessScope currentScheduledFundBusiness(ScheduledTaskScope scope) {
        if (scope == null || scope.getTaskKind() != ScheduledTaskKind.FUND_AUTO_VOUCHER) throw actionFailure();
        FundBusinessAction action = FundBusinessAction.AUTO_VOUCHER_EXECUTE;
        TenantBusinessActionCore core = scheduledBusinessCore(scope, action.sqlAccess);
        try {
            core.checkCurrentAction();
            return new FundBusinessScope(core, action);
        } catch (RuntimeException | Error failure) {
            core.close();
            throw failure;
        }
    }

    /** 定时折旧与资金制证只允许通过原凭证创建动作产生新草稿。 */
    public VoucherBusinessScope currentScheduledVoucherBusiness(ScheduledTaskScope scope) {
        if (scope == null) throw actionFailure();
        ScheduledTaskKind kind = scope.getTaskKind();
        if (kind != ScheduledTaskKind.ASSET_DEPRECIATION && kind != ScheduledTaskKind.FUND_AUTO_VOUCHER) {
            throw actionFailure();
        }
        TenantBusinessActionCore core = scheduledBusinessCore(scope, sqlAccess(
            "voucher voucher_entry voucher_entry_auxiliary voucher_summary voucher_type accounting_period accounting_period_enabled" + VOUCHER_NUMBER_TABLE,
            "voucher voucher_entry voucher_entry_auxiliary voucher_summary" + VOUCHER_NUMBER_TABLE,
            "voucher_summary" + VOUCHER_NUMBER_TABLE, ""));
        try {
            core.checkCurrentAction();
            return new VoucherBusinessScope(core, null);
        } catch (RuntimeException | Error failure) {
            core.close();
            throw failure;
        }
    }

    /** 资金自动制证的已有凭证候选只读，不借用用户身份或凭证创建写能力。 */
    public VoucherBusinessScope currentScheduledVoucherCandidateRead(ScheduledTaskScope scope) {
        if (scope == null || scope.getTaskKind() != ScheduledTaskKind.FUND_AUTO_VOUCHER) throw actionFailure();
        TenantBusinessActionCore core = scheduledBusinessCore(scope, sqlAccess(
            "voucher voucher_entry voucher_entry_auxiliary voucher_entry_source_line" + VOUCHER_NUMBER_TABLE, "", "", ""));
        try {
            core.checkCurrentAction();
            return new VoucherBusinessScope(core, null);
        } catch (RuntimeException | Error failure) {
            core.close();
            throw failure;
        }
    }

    private AssetBusinessScope scheduledAssetBusiness(ScheduledTaskScope scope, AssetBusinessAction action) {
        TenantBusinessActionCore core = scheduledBusinessCore(scope, action.sqlAccess);
        try {
            core.checkCurrentAction();
            return new AssetBusinessScope(core);
        } catch (RuntimeException | Error failure) {
            core.close();
            throw failure;
        }
    }

    private TenantBusinessActionCore scheduledBusinessCore(ScheduledTaskScope scope,
        Map<String, Set<BusinessSqlOperation>> sqlAccess) {
        if (scope == null || sqlAccess == null || sqlAccess.isEmpty()) throw actionFailure();
        scope.checkCurrentAction();
        return new TenantBusinessActionCore(scope, sqlAccess);
    }

    private static YearMonth requireScheduledInvocation(Object invocation, ScheduledTaskKind kind, YearMonth period) {
        if (kind == null || period == null) throw actionFailure();
        if (kind == ScheduledTaskKind.ASSET_DEPRECIATION
            && invocation instanceof AssetDepreciationScheduler.Invocation asset) {
            asset.requireActive();
            if (!period.equals(asset.period())) throw actionFailure();
            return period;
        }
        if (kind == ScheduledTaskKind.FUND_AUTO_VOUCHER
            && invocation instanceof FundVoucherAutomationScheduler.Invocation fund) {
            fund.requireActive();
            if (!period.equals(fund.period())) throw actionFailure();
            return period;
        }
        if (kind == ScheduledTaskKind.ACCOUNTING_PERIOD_BACKFILL
            && invocation instanceof AccountingPeriodScheduler.Invocation backfill && period.equals(backfill.period())) {
            return period;
        }
        throw actionFailure();
    }

    private static void requireScheduledTarget(Object invocation, ScheduledTenantTarget target,
        ScheduledTaskKind kind, YearMonth period) {
        requireScheduledInvocation(invocation, kind, period);
        if (target == null || target.invocation != invocation || target.kind != kind || !target.period.equals(period)
            || target.issuer != Thread.currentThread() || target.tenantId == null || target.tenantId <= 0
            || target.tenantCode == null || "system".equalsIgnoreCase(target.tenantCode)) throw actionFailure();
        TenantCodeValidator.requireValid(target.tenantCode);
    }

    private void validateScheduledDirectory(TenantDirectoryRow row, TenantLifecycleFenceState locked,
        ScheduledTenantTarget target) {
        if (row == null) throw actionFailure();
        row.requireConsistent();
        if (!target.tenantId.equals(row.getId()) || !target.tenantCode.equals(row.getTenantCode())
            || locked == null || locked.status() == null || locked.tenantId() != row.getId()
            || !row.getTenantCode().equals(locked.tenantCode())
            || !row.getFenceKey().equals(locked.fenceKey()) || !row.getStatus().equals(locked.status().name())) {
            throw new TenantLifecycleFenceException("定时任务目标与锁定企业目录不一致");
        }
    }

    /** 补期沿企业在用资格；折旧和资金制证另外要求各自的自动开关。 */
    private static boolean scheduledSwitchEnabled(Connection connection, TenantDirectoryRow row,
        ScheduledTaskKind kind, boolean forUpdate) throws SQLException {
        if (connection == null || row == null || kind == null) throw actionFailure();
        row.requireConsistent();
        if (kind == ScheduledTaskKind.ACCOUNTING_PERIOD_BACKFILL) return "enabled".equals(row.getStatus());
        String prefix = row.getTenantCode().toLowerCase(Locale.ROOT);
        String suffix = switch (kind) {
            case ASSET_DEPRECIATION -> "asset_depreciation_setting";
            case FUND_AUTO_VOUCHER -> "fund_voucher_rule";
            case ACCOUNTING_PERIOD_BACKFILL -> throw actionFailure();
        };
        String table = prefix + "_" + suffix;
        String lockClause = forUpdate ? " FOR UPDATE" : "";
        if (kind == ScheduledTaskKind.ASSET_DEPRECIATION) {
            String sql = "SELECT setting_id, is_enabled FROM " + table + " ORDER BY setting_id" + lockClause;
            try (PreparedStatement statement = connection.prepareStatement(sql);
                ResultSet rows = statement.executeQuery()) {
                int count = 0;
                boolean enabled = false;
                while (rows.next()) {
                    count++;
                    long settingId = strictDatabaseBit(rows.getObject(1));
                    long flag = strictDatabaseBit(rows.getObject(2));
                    if (settingId != 1L || count != 1) throw actionFailure();
                    enabled = flag == 1L;
                }
                return count == 1 && enabled;
            }
        }
        String sql = "SELECT enabled, automatic FROM " + table + " ORDER BY rule_id" + lockClause;
        try (PreparedStatement statement = connection.prepareStatement(sql);
            ResultSet rows = statement.executeQuery()) {
            boolean enabledAutomaticRule = false;
            while (rows.next()) {
                long enabled = strictDatabaseBit(rows.getObject(1));
                long automatic = strictDatabaseBit(rows.getObject(2));
                if (enabled == 1L && automatic == 1L) enabledAutomaticRule = true;
            }
            return enabledAutomaticRule;
        }
    }

    private static long strictDatabaseBit(Object raw) {
        if (!(raw instanceof Number number)) throw actionFailure();
        long value = number.longValue();
        if ((value != 0L && value != 1L) || number.doubleValue() != (double) value) throw actionFailure();
        return value;
    }

    /** 企业身份与可写事务是业务写入前提，不能代替具体动作授权。 */
    public BusinessWriteRoute currentWrite() {
        ConnectionHolder holder = requireWritableTransaction(source);
        Connection connection = holder.getConnection();
        Thread owner = Thread.currentThread();
        Route route = currentView();
        BusinessWriteRoute writable = new BusinessWriteRoute(route, source, holder, connection, owner, false);
        // 等待锁可能改变连接或只读状态；锁后不能沿用发放前的检查结果。
        writable.requireBinding();
        return writable;
    }

    /** 本人写入先取得排他核心；外层须在首次业务路由处调用，不能升级旧共享路径。 */
    public BusinessWriteRoute currentNoticeExclusiveWrite() {
        ConnectionHolder holder = requireWritableTransaction(source);
        Connection connection = holder.getConnection();
        Thread owner = Thread.currentThread();
        Route route = currentBusinessView(true);
        BusinessWriteRoute writable = new BusinessWriteRoute(route, source, holder, connection, owner, false);
        writable.requireBinding();
        return writable;
    }

    /** 凭证真实业务写路由只签发凭证用途的通知来源。 */
    public NoticePublishIntent issueVoucherNoticeIntent(BusinessWriteRoute route) {
        return issueNoticeIntent(route, NoticePublishSource.VOUCHER);
    }

    /** 凭证子Scope只可签发凭证通知，且必须沿原业务写路由。 */
    public NoticePublishIntent issueVoucherNoticeIntent(VoucherBusinessScope scope) {
        if (scope == null || scope.action == null || !scope.action.write || scope.core.writeRoute == null) {
            throw actionFailure();
        }
        scope.checkCurrentAction();
        return issueNoticeIntent(scope.core.writeRoute, NoticePublishSource.VOUCHER);
    }

    /** 外部凭证写入Scope由外部凭证凭据及目标绑定核验，只签发凭证通知用途。 */
    public NoticePublishIntent issueVoucherNoticeIntent(ExternalVoucherWriteScope scope) {
        if (scope == null) throw actionFailure();
        scope.checkCurrentAction();
        String tenantCode = scope.getTenantCode();
        TenantLifecycleFenceState locked = fences.lockForUpdate(tenantCode);
        TenantDirectoryRow row = directory.findDirectory(tenantCode);
        requireNoticeDirectory(tenantCode, locked, row, false);
        return new NoticePublishIntent(NoticePublishSource.VOUCHER, row.getTenantCode(), row.getId(), null,
            null, null, null, null, scope);
    }

    /** 结账成功通知只能来自当前结账动作Scope。 */
    public NoticePublishIntent issuePeriodClosedNoticeIntent(PeriodBusinessScope scope) {
        return issuePeriodNoticeIntent(scope, NoticePublishSource.PERIOD_CLOSED);
    }

    /** 结账失败通知只能来自当前结账动作Scope。 */
    public NoticePublishIntent issuePeriodCloseFailedNoticeIntent(PeriodBusinessScope scope) {
        NoticePublishIntent validated = issuePeriodNoticeIntent(scope, NoticePublishSource.PERIOD_CLOSE_FAILED);
        // 失败通知在事务回滚后消费；只冻结稳定归属，不把即将失效的业务路由带入事件。
        return new NoticePublishIntent(validated.getPublishSource(), validated.getTenantCode(),
            validated.getTenantId(), null, null,
            createNoticeCompletionHandoff(scope, NoticePublishSource.PERIOD_CLOSE_FAILED,
                validated.getTenantCode(), validated.getTenantId(), TransactionSynchronization.STATUS_ROLLED_BACK),
            null, null, null);
    }

    /** 正式报表通知只能由本企业真实业务写路由签发。 */
    public NoticePublishIntent issueFormalReportsNoticeIntent(BusinessWriteRoute route) {
        return issueNoticeIntent(route, NoticePublishSource.FORMAL_REPORTS);
    }

    /** 月末提醒仅能以可信目录目标签发到该月的固定任务通知。 */
    public NoticePublishIntent issueClosingReminderNoticeIntent(
        com.fms.notice.ClosingReminderScheduler.TaskInvocation invocation) {
        if (invocation == null) throw actionFailure();
        invocation.requireCurrentInvocation();
        return issueScheduledNoticeIntent(invocation.tenantCode(), invocation.tenantId(), invocation.eventKey(),
            NoticePublishSource.CLOSING_REMINDER, invocation, null);
    }

    /** 折旧提醒仅能以可信目录目标签发到该月的固定任务通知。 */
    public NoticePublishIntent issueDepreciationPendingNoticeIntent(
        com.fms.notice.DepreciationPendingReminderScheduler.TaskInvocation invocation) {
        if (invocation == null) throw actionFailure();
        invocation.requireCurrentInvocation();
        return issueScheduledNoticeIntent(invocation.tenantCode(), invocation.tenantId(), invocation.eventKey(),
            NoticePublishSource.DEPRECIATION_PENDING, null, invocation);
    }

    private NoticePublishIntent issueScheduledNoticeIntent(String tenantCode, long tenantId, String eventKey,
        NoticePublishSource sourceType,
        com.fms.notice.ClosingReminderScheduler.TaskInvocation closingReminderInvocation,
        com.fms.notice.DepreciationPendingReminderScheduler.TaskInvocation depreciationReminderInvocation) {
        if (tenantCode == null || tenantCode.isBlank() || tenantId <= 0 || eventKey == null || eventKey.isBlank()
            || (sourceType != NoticePublishSource.CLOSING_REMINDER
                && sourceType != NoticePublishSource.DEPRECIATION_PENDING)
            || (sourceType == NoticePublishSource.CLOSING_REMINDER) != (closingReminderInvocation != null)
            || (sourceType == NoticePublishSource.DEPRECIATION_PENDING) != (depreciationReminderInvocation != null)) {
            throw actionFailure();
        }
        return new NoticePublishIntent(sourceType, tenantCode, tenantId, null, eventKey, null,
            closingReminderInvocation, depreciationReminderInvocation, null);
    }

    /** 外部单据失败通知沿当前已核企业业务写路由冻结稳定归属。 */
    public NoticePublishIntent issueExternalDocumentNoticeIntent(BusinessWriteRoute route) {
        return issueNoticeIntent(route, NoticePublishSource.EXTERNAL_DOCUMENT);
    }

    /** 外部凭证回调目标签发失败通知用途，且不保留已关闭的短期写Scope。 */
    public NoticePublishIntent issueExternalDocumentNoticeIntent(ExternalVoucherWriteScope scope) {
        if (scope == null) throw actionFailure();
        scope.checkCurrentAction();
        String tenantCode = scope.getTenantCode();
        TenantLifecycleFenceState locked = fences.lockForUpdate(tenantCode);
        TenantDirectoryRow row = directory.findDirectory(tenantCode);
        requireNoticeDirectory(tenantCode, locked, row, false);
        NoticeCompletionHandoff handoff = createNoticeCompletionHandoff(scope,
            NoticePublishSource.EXTERNAL_DOCUMENT, row.getTenantCode(), row.getId(),
            TransactionSynchronization.STATUS_ROLLED_BACK);
        return new NoticePublishIntent(NoticePublishSource.EXTERNAL_DOCUMENT,
            row.getTenantCode(), row.getId(), null, null, handoff, null, null, null);
    }

    private NoticePublishIntent issuePeriodNoticeIntent(PeriodBusinessScope scope, NoticePublishSource sourceType) {
        if (scope == null || scope.action != PeriodBusinessAction.CLOSE || scope.core.writeRoute == null) {
            throw actionFailure();
        }
        scope.checkCurrentAction();
        return issueNoticeIntent(scope.core.writeRoute, sourceType);
    }

    private NoticePublishIntent issueNoticeIntent(BusinessWriteRoute route, NoticePublishSource sourceType) {
        if (route == null || sourceType == null || sourceType == NoticePublishSource.RETENTION
            || sourceType == NoticePublishSource.PASSWORD_EXPIRATION) throw actionFailure();
        route.requireBinding();
        if (!route.route.businessRoute || route.route.principal.isCrossTenant()
            || "system".equalsIgnoreCase(route.route.tenantCode)
            || !route.route.tenantCode.equals(route.route.principal.homeTenantCode())) throw actionFailure();
        return new NoticePublishIntent(sourceType, route.route.tenantCode, route.route.tenantId, route);
    }

    /** 仅消费原凭证事务读回的业务结果。 */
    public NoticeInternalWriteScope currentVoucherNoticeWrite(
            com.fms.voucher.VoucherService.VoucherNoticeProof proof) {
        if (proof == null) throw actionFailure();
        var scope = currentNoticeInternalWrite(proof.noticeIntent(), proof.eventKey());
        scope.voucherNoticeProof = proof;
        scope.requireBound();
        return scope;
    }

    /** 仅跨企07已回读退回结果可构造，沿原A/B写事务，不伪装A本人。 */
    public NoticeInternalWriteScope currentCrossVoucherReturnNoticeWrite(com.fms.voucher.VoucherService.VoucherReviewReturnProof proof) {
        if(proof==null)throw actionFailure();proof.requireCurrent();
        CrossTenantVoucherWriteScope origin=proof.scope();origin.requireCurrent();
        if(origin.source!=source || origin.route.binding.source!=source || !origin.isReturnAction()
                || origin.getTenantId()!=proof.tenantId() || !origin.getTenantCode().equals(proof.tenantCode()))throw actionFailure();
        ConnectionHolder holder=requireWritableTransaction(source);
        if(holder!=origin.route.binding.holder || holder.getConnection()!=origin.route.binding.connection)throw actionFailure();
        var result=new NoticeInternalWriteScope(source,holder,holder.getConnection(),Thread.currentThread(),proof.tenantCode(),
            proof.tenantId(),NoticePublishSource.VOUCHER,false,null);
        result.crossVoucherProof=proof;result.requireBound();return result;
    }
    /** 只消费08原命令已在当前主事务读回的真实结账结果。 */
    public NoticeInternalWriteScope currentPeriodCloseNoticeWrite(com.fms.period.AccountingPeriodCloseCoordinator.ResultProof proof) {
        if(proof==null)throw actionFailure();proof.requireCurrent();
        PeriodBusinessScope origin=proof.sourceScope();
        if(origin==null || origin.action!=PeriodBusinessAction.CLOSE || origin.core.writeRoute==null)throw actionFailure();
        origin.checkCurrentAction();BusinessWriteRoute route=origin.core.writeRoute;route.requireBinding();
        if(!Objects.equals(route.route.tenantId,proof.tenantId()))throw actionFailure();
        return new NoticeInternalWriteScope(source,route.holder,route.connection,route.owner,route.route.tenantCode,
            route.route.tenantId,proof.succeeded()?NoticePublishSource.PERIOD_CLOSED:NoticePublishSource.PERIOD_CLOSE_FAILED,false,null);
    }

    /** 当前同步通知沿活父事务；异步失败／初始化仅消费原事务完成证明，定时来源保留调用时点。 */
    public NoticeInternalWriteScope currentNoticeInternalWrite(NoticePublishIntent intent) {
        return currentNoticeInternalWrite(intent, null);
    }

    public NoticeInternalWriteScope currentNoticeInternalWrite(NoticePublishIntent intent, String eventKey) {
        if (intent == null || intent.publishSource == NoticePublishSource.RETENTION
            || intent.publishSource == NoticePublishSource.PASSWORD_EXPIRATION
            || "system".equalsIgnoreCase(intent.tenantCode)) throw actionFailure();
        BusinessWriteRoute parent = intent.parentRoute;
        if (parent != null && parent.activeForCurrentTransaction()) {
            parent.requireBinding();
            if (!Objects.equals(parent.route.tenantCode, intent.tenantCode)
                || !Objects.equals(parent.route.tenantId, intent.tenantId)) throw actionFailure();
            return new NoticeInternalWriteScope(source, parent.holder, parent.connection, parent.owner,
                intent.tenantCode, intent.tenantId, intent.publishSource, false, null);
        }
        if (parent != null) throw actionFailure();
        if (intent.parentExternalScope != null) {
            if (intent.publishSource != NoticePublishSource.VOUCHER) throw actionFailure();
            return currentNoticeInternalWriteFromExternalScope(intent);
        }
        if (intent.closingReminderInvocation != null) {
            intent.closingReminderInvocation.requireCurrentInvocation();
            if (intent.publishSource != NoticePublishSource.CLOSING_REMINDER
                || !Objects.equals(intent.tenantCode, intent.closingReminderInvocation.tenantCode())
                || !Objects.equals(intent.tenantId, intent.closingReminderInvocation.tenantId())) throw actionFailure();
            return currentNoticeInternalWriteForTenant(intent.tenantCode, intent.tenantId, intent.publishSource,
                intent.closingReminderInvocation, null);
        }
        if (intent.depreciationReminderInvocation != null) {
            intent.depreciationReminderInvocation.requireCurrentInvocation();
            if (intent.publishSource != NoticePublishSource.DEPRECIATION_PENDING
                || !Objects.equals(intent.tenantCode, intent.depreciationReminderInvocation.tenantCode())
                || !Objects.equals(intent.tenantId, intent.depreciationReminderInvocation.tenantId())) throw actionFailure();
            return currentNoticeInternalWriteForTenant(intent.tenantCode, intent.tenantId, intent.publishSource,
                null, intent.depreciationReminderInvocation);
        }
        if (intent.completionHandoff == null) throw actionFailure();
        intent.completionHandoff.claim(intent.publishSource, intent.tenantCode, intent.tenantId, eventKey);
        TenantCodeValidator.requireValid(intent.tenantCode);
        ConnectionHolder holder = requireWritableTransaction(source);
        Connection connection = holder.getConnection();
        Thread owner = Thread.currentThread();
        TenantLifecycleFenceState locked = fences.lockForUpdate(intent.tenantCode);
        TenantDirectoryRow row = directory.findDirectory(intent.tenantCode);
        requireNoticeDirectory(intent.tenantCode, locked, row, false);
        if (!Objects.equals(row.getId(), intent.tenantId)) {
            throw new TenantLifecycleFenceException("通知來源企業稳定身份已变化");
        }
        return new NoticeInternalWriteScope(source, holder, connection, owner,
            row.getTenantCode(), row.getId(), intent.publishSource, false, null);
    }

    /** 已过期或撤销授权的目标管理员通知，仅能由跨授权服务在双方锁后签发。 */
    public NoticeInternalWriteScope currentCrossAuthorizationNoticeWrite(
        com.fms.crossauth.CrossTenantAuthorizationService.NoticeInvocation invocation) {
        if (invocation == null) throw actionFailure();
        invocation.requireCurrentTransaction();
        String targetTenantCode = invocation.targetTenantCode();
        if (targetTenantCode.equals(invocation.sourceTenantCode()) || invocation.authorizationId() <= 0) {
            throw actionFailure();
        }
        ConnectionHolder holder = requireWritableTransaction(source);
        Connection connection = holder.getConnection();
        Thread owner = Thread.currentThread();
        TenantLifecycleFenceState locked = fences.lockForUpdate(targetTenantCode);
        TenantDirectoryRow row = directory.findDirectory(targetTenantCode);
        requireNoticeDirectory(targetTenantCode, locked, row, invocation.revision() > 0);
        var scope = new NoticeInternalWriteScope(source, holder, connection, owner,
            row.getTenantCode(), row.getId(), NoticePublishSource.CROSS_AUTHORIZATION, false, null);
        if (invocation.revision() > 0) {
            scope.crossAuthorizationNotice = invocation;
            scope.recipientTenantEnabled = TenantStatus.enabled.name().equals(row.getStatus());
        }
        return scope;
    }

    /** 03原待审记录已锁定并读回，此处只绑定现有主连接。 */
    public NoticeInternalWriteScope currentWecomBindingReviewNoticeWrite(com.fms.wecom.WecomManualReview.PendingResult proof) {
        if (proof == null) throw actionFailure();
        ConnectionHolder holder = requireWritableTransaction(source);
        Connection connection = holder.getConnection();
        proof.requirePrelockedApplication(connection);
        var scope = new NoticeInternalWriteScope(source, holder, connection, Thread.currentThread(),
            proof.tenantCode(), proof.tenantId(), NoticePublishSource.WECOM_BINDING_REVIEW, false, null);
        scope.wecomBindingReview = proof;
        return scope;
    }

    /** Outbox通知仅能由外部Dispatcher在领取后的真实投递事务内消费。 */
    public NoticeInternalWriteScope currentExternalOutboxNoticeWrite(
        com.fms.external.ExternalOutboxDispatcher.NoticeInvocation invocation) {
        if (invocation == null) throw actionFailure();
        invocation.requireCurrentTransaction();
        String tenantCode = invocation.tenantCode();
        if (invocation.eventId() <= 0
            || !("EXTERNAL_DOCUMENT_ACCEPTED".equals(invocation.eventType())
                || "EXTERNAL_MAPPING_SUGGESTION_REJECTED".equals(invocation.eventType()))) throw actionFailure();
        TenantCodeValidator.requireValid(tenantCode);
        ConnectionHolder holder = requireWritableTransaction(source);
        Connection connection = holder.getConnection();
        Thread owner = Thread.currentThread();
        TenantLifecycleFenceState locked = fences.lockForUpdate(tenantCode);
        TenantDirectoryRow row = directory.findDirectory(tenantCode);
        requireNoticeDirectory(tenantCode, locked, row, false);
        return new NoticeInternalWriteScope(source, holder, connection, owner,
            row.getTenantCode(), row.getId(), NoticePublishSource.EXTERNAL_OUTBOX, false, null);
    }

    /**
     * 后台定时、完成事件及投递内部通知使用的最窄企业表组来源。
     * 企业编码仅用于查找；发布前必须重新锁定并核验公共目录及生命周期锚点。
     */
    private NoticeInternalWriteScope currentNoticeInternalWriteForTenant(String tenantCode,
        NoticePublishSource publishSource) {
        if (publishSource == null || publishSource == NoticePublishSource.RETENTION
            || "system".equalsIgnoreCase(tenantCode)) throw actionFailure();
        TenantCodeValidator.requireValid(tenantCode);
        ConnectionHolder holder = requireWritableTransaction(source);
        Connection connection = holder.getConnection();
        Thread owner = Thread.currentThread();
        TenantLifecycleFenceState locked = fences.lockForUpdate(tenantCode);
        TenantDirectoryRow row = directory.findDirectory(tenantCode);
        requireNoticeDirectory(tenantCode, locked, row, false);
        return new NoticeInternalWriteScope(source, holder, connection, owner,
            row.getTenantCode(), row.getId(), publishSource, false, null);
    }

    private NoticeInternalWriteScope currentNoticeInternalWriteForTenant(String tenantCode, Long expectedTenantId,
        NoticePublishSource publishSource,
        com.fms.notice.ClosingReminderScheduler.TaskInvocation closingReminderInvocation,
        com.fms.notice.DepreciationPendingReminderScheduler.TaskInvocation depreciationReminderInvocation) {
        if (publishSource == null || publishSource == NoticePublishSource.RETENTION
            || "system".equalsIgnoreCase(tenantCode)) throw actionFailure();
        TenantCodeValidator.requireValid(tenantCode);
        ConnectionHolder holder = requireWritableTransaction(source);
        Connection connection = holder.getConnection();
        TenantLifecycleFenceState locked = fences.lockForUpdate(tenantCode);
        TenantDirectoryRow row = directory.findDirectory(tenantCode);
        requireNoticeDirectory(tenantCode, locked, row, false);
        if (expectedTenantId == null || !expectedTenantId.equals(row.getId())) {
            throw new TenantLifecycleFenceException("通知来源企业稳定身份已变化");
        }
        return new NoticeInternalWriteScope(source, holder, connection, Thread.currentThread(),
            row.getTenantCode(), row.getId(), publishSource, false, null, null,
            closingReminderInvocation, depreciationReminderInvocation);
    }

    /** 月末提醒先按私有任务期间核对固定期间表，再沿同一任务时点重核企业目录。 */
    public NoticeInternalWriteScope currentClosingReminderPeriodRead(
        com.fms.notice.ClosingReminderScheduler.TaskInvocation invocation) {
        if (invocation == null) throw actionFailure();
        invocation.requireCurrentInvocation();
        String tenantCode = invocation.tenantCode();
        long tenantId = invocation.tenantId();
        TenantCodeValidator.requireValid(tenantCode);
        ConnectionHolder holder = requireWritableTransaction(source);
        Connection connection = holder.getConnection();
        TenantLifecycleFenceState locked = fences.lockForUpdate(tenantCode);
        TenantDirectoryRow row = directory.findDirectory(tenantCode);
        requireNoticeDirectory(tenantCode, locked, row, false);
        if (!Objects.equals(row.getId(), tenantId)) {
            throw new TenantLifecycleFenceException("通知来源企业稳定身份已变化");
        }
        return new NoticeInternalWriteScope(source, holder, connection, Thread.currentThread(),
            row.getTenantCode(), row.getId(), NoticePublishSource.CLOSING_REMINDER, false, null,
            null, invocation, null, null, NoticeSqlOperation.CLOSING_PERIOD_SELECT);
    }

    private NoticeInternalWriteScope currentNoticeInternalWriteFromExternalScope(NoticePublishIntent intent) {
        ExternalVoucherWriteScope externalScope = intent.parentExternalScope;
        externalScope.checkCurrentAction();
        if (!Objects.equals(externalScope.getTenantCode(), intent.tenantCode)) throw actionFailure();
        ConnectionHolder holder = requireWritableTransaction(source);
        Connection connection = holder.getConnection();
        TenantLifecycleFenceState locked = fences.lockForUpdate(intent.tenantCode);
        TenantDirectoryRow row = directory.findDirectory(intent.tenantCode);
        requireNoticeDirectory(intent.tenantCode, locked, row, false);
        if (!Objects.equals(row.getId(), intent.tenantId)) throw actionFailure();
        return new NoticeInternalWriteScope(source, holder, connection, Thread.currentThread(),
            row.getTenantCode(), row.getId(), intent.publishSource, false, null, null, null, null, externalScope);
    }

    private NoticeCompletionHandoff createNoticeCompletionHandoff(Object origin, NoticePublishSource publishSource,
        String tenantCode, long tenantId, int requiredCompletionStatus) {
        if (origin == null || publishSource == null || tenantCode == null || tenantCode.isBlank() || tenantId <= 0
            || !TransactionSynchronizationManager.isActualTransactionActive()
            || !TransactionSynchronizationManager.isSynchronizationActive()) throw actionFailure();
        boolean matchedOrigin = switch (publishSource) {
            case PERIOD_CLOSE_FAILED -> origin instanceof PeriodBusinessScope periodScope
                && periodScope.action == PeriodBusinessAction.CLOSE
                && requiredCompletionStatus == TransactionSynchronization.STATUS_ROLLED_BACK
                && tenantCode.equals(periodScope.getTenantCode());
            case EXTERNAL_DOCUMENT -> origin instanceof ExternalVoucherWriteScope externalScope
                && requiredCompletionStatus == TransactionSynchronization.STATUS_ROLLED_BACK
                && tenantCode.equals(externalScope.getTenantCode());
            default -> false;
        };
        if (!matchedOrigin) throw actionFailure();
        ConnectionHolder holder = requireWritableTransaction(source);
        NoticeCompletionHandoff handoff = new NoticeCompletionHandoff(source, holder, holder.getConnection(),
            Thread.currentThread(), origin, publishSource, tenantCode, tenantId, requiredCompletionStatus);
        TransactionSynchronizationManager.registerSynchronization(handoff);
        return handoff;
    }

    /** 固定改密任务快照在锁后重核后，才可进入平台本人密码提醒表。 */
    public NoticeInternalWriteScope currentPlatformPasswordNoticeWrite(
        com.fms.notice.PasswordExpirationReminderScheduler.TaskInvocation invocation) {
        if (invocation == null || !invocation.platformNoticeCandidate()) throw actionFailure();
        long identityId = invocation.identityId();
        ConnectionHolder holder = requireWritableTransaction(source);
        return new NoticeInternalWriteScope(source, holder, holder.getConnection(), Thread.currentThread(),
            "system", null, NoticePublishSource.PASSWORD_EXPIRATION, true, identityId);
    }

    /** 普通企业密码提醒必须来自私有改密任务快照，并再次按当前目录和成员事实核验。 */
    public NoticeInternalWriteScope currentPasswordExpirationTenantNoticeWrite(
        com.fms.notice.PasswordExpirationReminderScheduler.TaskInvocation invocation,
        String verifiedTenantCode) {
        if (invocation == null || verifiedTenantCode == null || verifiedTenantCode.isBlank()
            || !verifiedTenantCode.equals(invocation.defaultTenantCode())
            || "system".equalsIgnoreCase(verifiedTenantCode)) throw actionFailure();
        return currentNoticeInternalWriteForTenant(verifiedTenantCode, NoticePublishSource.PASSWORD_EXPIRATION);
    }

    /** 按固定轮询或原许可结果重新核实企业。许可结果仅允许原尝试和任务的结果写入。 */
    public NoticeInternalWriteScope currentNoticeDeliveryRecoveryWrite(
        com.fms.notice.NoticeDeliveryScheduler.TenantInvocation invocation) {
        if (invocation == null) throw actionFailure();
        invocation.requireCurrentInvocation();
        String tenantCode = invocation.tenantCode();
        TenantCodeValidator.requireValid(tenantCode);
        if ("system".equalsIgnoreCase(tenantCode)) throw actionFailure();
        ConnectionHolder holder = requireWritableTransaction(source);
        Connection connection = holder.getConnection();
        TenantLifecycleFenceState locked = fences.lockForUpdate(tenantCode);
        TenantDirectoryRow row = directory.findDirectory(tenantCode);
        requireNoticeDirectory(tenantCode, locked, row, invocation.isResultObservation());
        if (!Objects.equals(row.getId(), invocation.tenantId())) throw actionFailure();
        return new NoticeInternalWriteScope(source, holder, connection, Thread.currentThread(), tenantCode,
            row.getId(), NoticePublishSource.DELIVERY_RECOVERY, false, null, null, null, null, null, null, invocation);
    }

    /** 平台恢复只消费固定轮询已锁定原公共身份的私有证明。 */
    public NoticeInternalWriteScope currentPlatformNoticeDeliveryRecoveryWrite(
            com.fms.notice.NoticeDeliveryRecoveryService.PlatformRecoveryProof proof) {
        if(proof==null)throw actionFailure();
        ConnectionHolder holder=requireWritableTransaction(source);Connection connection=holder.getConnection();
        proof.requireCurrentTransaction(source,holder,connection);
        return new NoticeInternalWriteScope(source,holder,connection,Thread.currentThread(),"system",null,
            NoticePublishSource.DELIVERY_RECOVERY,true,proof.identityId(),null,null,null,null,null,null,proof);
    }

    /** 平台保留必须绑定固定任务证明及其同一RC主事务。 */
    public NoticeInternalWriteScope currentPlatformNoticeRetentionWrite(
        com.fms.notice.NoticeRetentionScheduler.TaskInvocation invocation, long identityId) {
        if (invocation == null || identityId <= 0) throw actionFailure();
        ConnectionHolder holder = requireWritableTransaction(source);
        Connection connection = holder.getConnection();
        invocation.requireCurrentTransaction(source, holder, connection);
        return new NoticeInternalWriteScope(source, holder, connection, Thread.currentThread(),
            "system", null, NoticePublishSource.RETENTION, true, identityId, invocation);
    }

    /** 清理任务仅能使用由当前固定任务证明和可信目录枚举签发的稳定企业目标。 */
    public NoticeInternalWriteScope currentNoticeRetentionWrite(NoticeTenantTarget target,
        com.fms.notice.NoticeRetentionScheduler.TaskInvocation invocation) {
        if (target == null || !target.retentionTarget || invocation == null
            || target.retentionInvocation != invocation) throw actionFailure();
        invocation.requireCurrentInvocation();
        String tenantCode = target.tenantCode;
        TenantCodeValidator.requireValid(tenantCode);
        ConnectionHolder holder = requireWritableTransaction(source);
        Connection connection = holder.getConnection();
        invocation.requireCurrentTransaction(source, holder, connection);
        Thread owner = Thread.currentThread();
        TenantLifecycleFenceState locked = fences.lockForUpdate(tenantCode);
        TenantDirectoryRow row = directory.findDirectory(tenantCode);
        requireNoticeDirectory(tenantCode, locked, row, true);
        if (!Objects.equals(row.getId(), target.tenantId)) {
            throw new TenantLifecycleFenceException("通知保留企业稳定身份已变化");
        }
        return new NoticeInternalWriteScope(source, holder, connection, owner,
            row.getTenantCode(), row.getId(), NoticePublishSource.RETENTION, false, null, invocation);
    }

    /** 仅在当前固定任务的RC主事务内枚举可信目录目标；禁用企业仍可维护其可识别历史。 */
    public List<NoticeTenantTarget> noticeRetentionTenantTargets(
        com.fms.notice.NoticeRetentionScheduler.TaskInvocation invocation) {
        if (invocation == null) throw actionFailure();
        ConnectionHolder holder = requireWritableTransaction(source);
        invocation.bindTransaction(source, holder, holder.getConnection());
        return directory.findAllDirectories().stream()
            .filter(row -> TenantStatus.enabled.name().equals(row.getStatus())
                || TenantStatus.disabled.name().equals(row.getStatus()))
            .filter(row -> row.getTenantCode() != null && !"system".equalsIgnoreCase(row.getTenantCode()))
            .filter(row -> row.getId() != null && row.getId() > 0)
            .map(row -> new NoticeTenantTarget(row.getTenantCode(), row.getId(), true, invocation))
            .sorted(java.util.Comparator.comparing(NoticeTenantTarget::getTenantCode))
            .toList();
    }

    /** 发布候选只来自当前启用的可信企业目录；身份及成员仍在实际事务内重核。 */
    public List<NoticeTenantTarget> noticePublicationTenantTargets() {
        return directory.findAllDirectories().stream()
            .filter(row -> TenantStatus.enabled.name().equals(row.getStatus()))
            .filter(row -> row.getTenantCode() != null && !"system".equalsIgnoreCase(row.getTenantCode()))
            .filter(row -> row.getId() != null && row.getId() > 0)
            .map(row -> new NoticeTenantTarget(row.getTenantCode(), row.getId(), false))
            .sorted(java.util.Comparator.comparing(NoticeTenantTarget::getTenantCode))
            .toList();
    }

    /** 不透明目录目标仅能从可信目录枚举得到，不能从裸租户字符串构造。 */
    public static final class NoticeTenantTarget {
        private final String tenantCode;
        private final long tenantId;
        private final boolean retentionTarget;
        private final com.fms.notice.NoticeRetentionScheduler.TaskInvocation retentionInvocation;

        private NoticeTenantTarget(String tenantCode, long tenantId, boolean retentionTarget) {
            this(tenantCode, tenantId, retentionTarget, null);
        }

        private NoticeTenantTarget(String tenantCode, long tenantId, boolean retentionTarget,
            com.fms.notice.NoticeRetentionScheduler.TaskInvocation retentionInvocation) {
            if (tenantCode == null || tenantCode.isBlank() || tenantId <= 0) throw actionFailure();
            if (retentionTarget != (retentionInvocation != null)) throw actionFailure();
            this.tenantCode = tenantCode;
            this.tenantId = tenantId;
            this.retentionTarget = retentionTarget;
            this.retentionInvocation = retentionInvocation;
        }

        public String getTenantCode() {
            if (retentionTarget) retentionInvocation.requireCurrentInvocation();
            return tenantCode;
        }
        public long getTenantId() {
            if (retentionTarget) retentionInvocation.requireCurrentInvocation();
            return tenantId;
        }
    }

    private void requireNoticeDirectory(String tenantCode, TenantLifecycleFenceState locked,
        TenantDirectoryRow row, boolean allowDisabled) {
        if (row == null) throw new TenantLifecycleFenceException("通知企业目录缺失");
        row.requireConsistent();
        if (!tenantCode.equals(row.getTenantCode()) || locked == null
            || !row.getId().equals(locked.tenantId()) || !row.getTenantCode().equals(locked.tenantCode())
            || !row.getFenceKey().equals(locked.fenceKey()) || !row.getStatus().equals(locked.status().name())) {
            throw new TenantLifecycleFenceException("通知企业目录与生命周期锁不一致");
        }
        if (!allowDisabled && !TenantStatus.enabled.name().equals(row.getStatus())) {
            throw new TenantLifecycleFenceException("通知企业当前不可写");
        }
    }

    /** 普通本企业的排他核心路由；员工动作授权及最外层调用顺序另行落实。 */
    public BusinessWriteRoute currentExclusiveWrite() {
        ConnectionHolder holder = requireWritableTransaction(source);
        Connection connection = holder.getConnection();
        Thread owner = Thread.currentThread();
        RouteBinding binding = openBinding();
        JwtUserPrincipal principal = binding.principal;
        if (principal.isCrossTenant() || !principal.tenantCode().equals(principal.homeTenantCode())) {
            throw new TenantLifecycleFenceException("排他核心写入只允许可信本企业普通身份");
        }
        requireBusinessMember(binding);
        // 调用方必须在最外层先取得此能力；不能从旧共享锁路径升级后声称顺序正确。
        TenantDirectoryRow current = checkedLockedDirectory(principal.tenantCode(), fences.lockForUpdate(principal.tenantCode()), binding);
        requireBusinessMember(binding);
        requireEnabled(current);
        Route route = new Route(current.getTenantCode(), current.getId(), binding, true);
        BusinessWriteRoute writable = new BusinessWriteRoute(route, source, holder, connection, owner, true);
        writable.requireBinding();
        return writable;
    }

    /** 仅复用已经取得的本企业排他业务Route，不创建事务或增加生命周期锁。 */
    public BusinessAuditAppendScope currentHomeBusinessAuditAppend(BusinessWriteRoute route) {
        if (route == null || route.source != source) throw actionFailure();
        route.requireAccountingHomeWrite();
        if (route.route.tenantId == null || route.route.tenantId <= 0
            || "system".equalsIgnoreCase(route.route.tenantCode)) throw actionFailure();
        return new BusinessAuditAppendScope(route);
    }

    public BusinessAuditAppendScope currentHomeBusinessAuditAppend(PeriodBusinessScope scope) {
        if (scope == null || scope.core.writeRoute == null
            || (scope.action != PeriodBusinessAction.CLOSE && scope.action != PeriodBusinessAction.RULE
                && scope.action != PeriodBusinessAction.MANAGE && scope.action != PeriodBusinessAction.PRESET_ADOPT)) {
            throw actionFailure();
        }
        scope.checkCurrentAction();
        return currentHomeBusinessAuditAppend(scope.core.writeRoute);
    }

    public BusinessAuditAppendScope currentHomeBusinessAuditAppend(SubjectContentWriteScope scope) {
        if (scope == null || scope.core.writeRoute == null) {
            throw actionFailure();
        }
        scope.checkCurrentAction();
        return currentHomeBusinessAuditAppend(scope.core.writeRoute);
    }

    public BusinessAuditAppendScope currentHomeBusinessAuditAppend(SubjectVersionManageScope scope) {
        if (scope == null || scope.core.writeRoute == null) throw actionFailure();
        scope.checkCurrentAction();
        return currentHomeBusinessAuditAppend(scope.core.writeRoute);
    }

    public BusinessAuditAppendScope currentHomeBusinessAuditAppend(SubjectInitializationScope scope) {
        if (scope == null || scope.core.writeRoute == null) throw actionFailure();
        scope.checkCurrentAction();
        return currentHomeBusinessAuditAppend(scope.core.writeRoute);
    }

    public BusinessAuditAppendScope currentLedgerReadAuditAppend(
        com.fms.ledger.LedgerQuerySnapshotService.ReadAuditProof proof) {
        if (proof == null || TransactionSynchronizationManager.isCurrentTransactionReadOnly()) throw actionFailure();
        Route route = currentView();
        if (route.principal.isCrossTenant() || !route.tenantCode.equals(route.principal.homeTenantCode())
            || "system".equalsIgnoreCase(route.tenantCode)) throw actionFailure();
        proof.claimSource(route.tenantId, route.tenantCode, route.binding.connection);
        return new BusinessAuditAppendScope(route);
    }

    public BusinessAuditAppendScope currentReportOutputAuditAppend(ReportReadScope scope) {
        if (scope == null) throw actionFailure();
        var core = scope.core;
        if (core.purpose != ActionPurpose.REPORT_TRIAL_EXPORT && core.purpose != ActionPurpose.REPORT_TRIAL_PRINT
            && core.purpose != ActionPurpose.REPORT_FORMAL_EXPORT && core.purpose != ActionPurpose.REPORT_FORMAL_PRINT
            && core.purpose != ActionPurpose.REPORT_TEMPLATE_EXPORT && core.purpose != ActionPurpose.REPORT_TEMPLATE_PRINT) {
            throw actionFailure();
        }
        core.checkCurrentAction();
        return openHomeReadAuditAppend(core.tenant, core.tenantId, core.binding);
    }

    public BusinessAuditAppendScope currentSubjectExportAuditAppend(SubjectViewScope scope) {
        if (scope == null || scope.core.purpose != ActionPurpose.SUBJECT_VIEW_EXPORT) throw actionFailure();
        var core = scope.core;
        core.checkCurrentAction();
        return openHomeReadAuditAppend(core.tenant, core.tenantId, core.binding);
    }

    public BusinessAuditAppendScope currentInitialBalanceExportAuditAppend(AccountingBusinessReadScope scope) {
        if (scope == null || scope.core.action != AccountingBusinessAction.BALANCE_EXPORT || scope.core.route == null) {
            throw actionFailure();
        }
        scope.checkCurrentAction();
        var route = scope.core.route;
        return openHomeReadAuditAppend(route.tenantCode, route.tenantId, route.binding);
    }

    private BusinessAuditAppendScope openHomeReadAuditAppend(String tenant, Long tenantId, RouteBinding sourceBinding) {
        requireWritableTransaction(source);
        var binding = openBinding();
        try {
            if (binding.connection != sourceBinding.connection || binding.principal != sourceBinding.principal
                || !isOrdinaryHomeRoute(binding.principal, tenant)) throw actionFailure();
            return new BusinessAuditAppendScope(new Route(tenant, tenantId, binding, true));
        } catch (RuntimeException | Error failure) {
            binding.close();
            throw failure;
        }
    }

    public BusinessAuditAppendScope currentHomeBusinessAuditAppend(AssetBusinessScope scope) {
        if (scope == null || scope.core.writeRoute == null || scope.core.scheduledScope != null) throw actionFailure();
        scope.core.checkCurrentAction();
        return currentHomeBusinessAuditAppend(scope.core.writeRoute);
    }

    public BusinessAuditAppendScope currentHomeBusinessAuditAppend(FundBusinessScope scope) {
        if (scope == null || scope.core.writeRoute == null || scope.core.scheduledScope != null) throw actionFailure();
        scope.core.checkCurrentAction();
        return currentHomeBusinessAuditAppend(scope.core.writeRoute);
    }

    public BusinessAuditAppendScope currentHomeBusinessAuditAppend(ExternalSystemScope scope) {
        if (scope == null || scope.core.writeRoute == null) throw actionFailure();
        scope.core.checkCurrentAction();
        return currentHomeBusinessAuditAppend(scope.core.writeRoute);
    }

    public BusinessAuditAppendScope currentVoucherConfigurationAuditAppend(VoucherBusinessScope scope) {
        if (scope == null || scope.core.writeRoute == null || scope.core.scheduledScope != null
            || (scope.action != VoucherBusinessAction.VOUCHER_CREATE && scope.action != VoucherBusinessAction.VOUCHER_EDIT
                && scope.action != VoucherBusinessAction.VOUCHER_DELETE)) throw actionFailure();
        scope.checkCurrentAction();
        return currentHomeBusinessAuditAppend(scope.core.writeRoute);
    }

    /** 仅复用既有13号跨企业动作已签发的封闭成功事实；不重新取得企业或关系锁。 */
    public CrossAuthorizationAuditAppendScope currentCrossAuthorizationAuditAppend(
        com.fms.crossauth.CrossTenantAuthorizationService.AuditIntent intent) {
        if (intent == null) throw actionFailure();
        intent.requireCurrent();
        if (intent.actorRole() == com.fms.crossauth.CrossTenantAuthorizationService.AuditActorRole.SYSTEM_TASK
            || intent.action() == com.fms.crossauth.CrossTenantAuthorizationService.AuditAction.EXPIRE
            || intent.action() == com.fms.crossauth.CrossTenantAuthorizationService.AuditAction.EXPIRE_ASSIGNMENTS) {
            throw actionFailure();
        }
        boolean editReceipt = intent.action() == com.fms.crossauth.CrossTenantAuthorizationService.AuditAction.EDIT_RESULT;
        var sourceIdentity = intent.sourceIdentity();
        boolean editReceiptSource = sourceIdentity != null
            && "cross.authorization.edit-receipt.v1".equals(sourceIdentity.sourceNamespace());
        if (editReceipt != editReceiptSource || (editReceipt
            && (intent.actorRole() != com.fms.crossauth.CrossTenantAuthorizationService.AuditActorRole.SOURCE_HOME
                || sourceIdentity.eventKey() == null || sourceIdentity.eventKey().isEmpty()))) {
            throw actionFailure();
        }
        RouteBinding binding = openBinding();
        try {
            JwtUserPrincipal principal = binding.principal;
            String expectedHome;
            String expectedOwner;
            boolean narrow = intent.action() == com.fms.crossauth.CrossTenantAuthorizationService.AuditAction.NARROW
                || intent.action() == com.fms.crossauth.CrossTenantAuthorizationService.AuditAction.REVOKE_ASSIGNMENTS
                || intent.action() == com.fms.crossauth.CrossTenantAuthorizationService.AuditAction.REVOKE
                    && intent.targetTenantCode().equals(intent.ownerTenantCode());
            boolean cross = intent.action() == com.fms.crossauth.CrossTenantAuthorizationService.AuditAction.SWITCH || narrow;
            if (narrow && intent.actorRole() != com.fms.crossauth.CrossTenantAuthorizationService.AuditActorRole.SOURCE_HOME) {
                throw actionFailure();
            }
            if (intent.actorRole() == com.fms.crossauth.CrossTenantAuthorizationService.AuditActorRole.SOURCE_HOME) {
                expectedHome = intent.sourceTenantCode();
                expectedOwner = narrow ? intent.targetTenantCode() : intent.sourceTenantCode();
                if (principal.isCrossTenant() || !expectedHome.equals(principal.homeTenantCode())
                    || !expectedHome.equals(principal.tenantCode())) throw actionFailure();
            } else {
                expectedHome = intent.targetTenantCode();
                expectedOwner = cross ? intent.sourceTenantCode() : intent.targetTenantCode();
                if (principal.isCrossTenant() || !expectedHome.equals(principal.homeTenantCode())
                    || !expectedHome.equals(principal.tenantCode())) throw actionFailure();
            }
            if (!expectedOwner.equals(intent.ownerTenantCode())) throw actionFailure();
            TenantDirectoryRow owner = directory.findDirectory(expectedOwner);
            binding.requireBinding();
            requireCrossAuthorizationOwner(owner, expectedOwner, true);
            if (cross && owner.getTenantCode().equalsIgnoreCase(expectedHome)) throw actionFailure();
            CrossAuthorizationAuditAppendScope scope = new CrossAuthorizationAuditAppendScope(binding, owner, cross ? 1 : 0,
                cross ? expectedHome : null, expectedHome, "13", "跨企业授权", intent.action().label(),
                Long.toString(intent.authorizationId()), intent.action().label(), intent.beforeSnapshot(),
                intent.afterSnapshot(), null, intent.action().name(), sourceIdentity, intent.occurredAtIso(),
                intent.usesNewRelationId());
            intent.consume();
            return scope;
        } catch (RuntimeException | Error failure) {
            binding.close();
            throw failure;
        }
    }

    /** 原到期cron或test显式触发批次中的单条来源企业审计，不接受裸日期或11/12任务能力。 */
    public CrossAuthorizationExpirationAuditAppendScope currentCrossAuthorizationExpirationAuditAppend(
        com.fms.crossauth.CrossTenantAuthorizationService.AuditIntent intent) {
        if (intent == null) throw actionFailure();
        intent.requireCurrent();
        boolean target = intent.targetTenantCode().equals(intent.ownerTenantCode());
        boolean allowedOwner = switch (intent.action()) {
            case EXPIRE -> target || intent.sourceTenantCode().equals(intent.ownerTenantCode());
            case EXPIRE_ASSIGNMENTS -> target;
            default -> false;
        };
        if (!allowedOwner || intent.actorRole() != com.fms.crossauth.CrossTenantAuthorizationService.AuditActorRole.SYSTEM_TASK) {
            throw actionFailure();
        }
        var invocation = intent.expirationInvocation();
        if (invocation == null) throw actionFailure();
        invocation.requireCurrent();
        ConnectionHolder holder = requireWritableTransaction(source);
        Connection connection = holder.getConnection();
        TenantDirectoryRow owner = directory.findDirectory(intent.ownerTenantCode());
        invocation.requireCurrent();
        requireCrossAuthorizationOwner(owner, intent.ownerTenantCode(), false);
        CrossAuthorizationExpirationAuditAppendScope scope = new CrossAuthorizationExpirationAuditAppendScope(source, holder,
            connection, owner,
            invocation, intent.action().label(), Long.toString(intent.authorizationId()),
            intent.action().label(), intent.beforeSnapshot(), intent.afterSnapshot(), intent.sourceIdentity(), intent.occurredAtIso());
        intent.consume();
        return scope;
    }

    /** 在原父动作内冻结真实平台操作者，供确认回滚后的独立审计使用。 */
    PlatformIdentityAuthorizationReader.PlatformManagementActor captureCrossAuthorizationLifecycleActor(
            TenantArchiveService.CrossAuthorizationCloseIntent intent) {
        intent.requireCurrent();
        return captureCrossAuthorizationLifecycleActor();
    }

    /** 供同包生命周期预检在核实归档和锁后读取当前主事务的操作者。 */
    PlatformIdentityAuthorizationReader.PlatformManagementActor captureCrossAuthorizationLifecycleActor() {
        RouteBinding binding = openBinding();
        try {
            requireCrossAuthorizationLifecyclePrincipal(binding);
            managementAccess.requireSystem("tenant:delete");
            var actor = platformIdentities.requireCurrentVoucherAuditActor();
            if (actor.userId() != binding.principal.userId()) throw actionFailure();
            binding.requireBinding();
            return actor;
        } finally {
            binding.close();
        }
    }

    public CrossAuthorizationAuditAppendScope currentCrossAuthorizationLifecycleFailureAppend(
            TenantArchiveService.CrossAuthorizationFailureEvent event) {
        if (event == null) throw actionFailure();
        event.claim();
        RouteBinding binding = openBinding();
        try {
            requireCrossAuthorizationLifecyclePrincipal(binding);
            var actor = event.actor();
            if (actor == null || actor.userId() != binding.principal.userId()) throw actionFailure();
            TenantLifecycleFenceState fence = fences.lockForShare(event.ownerCode());
            TenantDirectoryRow owner = directory.findDirectoryById(event.ownerId());
            binding.requireBinding();
            requireCrossAuthorizationOwner(owner, event.ownerCode(), false);
            if (fence == null || fence.tenantId() != event.ownerId() || !event.ownerCode().equals(fence.tenantCode())
                || !Long.valueOf(event.ownerId()).equals(owner.getId()) || fence.status() == null
                || !fence.status().name().equals(owner.getStatus())) throw actionFailure();
            return new CrossAuthorizationAuditAppendScope(binding, owner, 0, null, null,
                "13", "跨企业授权", "企业生命周期关闭跨企业授权失败", Long.toString(event.authorizationId()),
                "企业生命周期操作已回滚", event.beforeSnapshot(), event.resultSnapshot(), actor, "LIFECYCLE_FAILURE");
        } catch (RuntimeException | Error failure) {
            binding.close();
            throw failure;
        }
    }

    private static void requireCrossAuthorizationLifecyclePrincipal(RouteBinding binding) {
        JwtUserPrincipal principal = binding.principal;
        if (principal.isCrossTenant() || !"system".equalsIgnoreCase(principal.tenantCode())
            || !"system".equalsIgnoreCase(principal.homeTenantCode())) throw actionFailure();
    }

    /** 生命周期关闭子事件继承TenantArchiveService已确认的原tenant:delete父动作。 */
    public CrossAuthorizationAuditAppendScope currentCrossAuthorizationLifecycleAuditAppend(
        com.fms.crossauth.CrossTenantAuthorizationArchiveService.LifecycleAuditIntent intent) {
        if (intent == null) throw actionFailure();
        intent.requireCurrent();
        RouteBinding binding = openBinding();
        try {
            requireCrossAuthorizationLifecyclePrincipal(binding);
            managementAccess.requireSystem("tenant:delete");
            PlatformIdentityAuthorizationReader.PlatformManagementActor actor =
                platformIdentities.requireCurrentVoucherAuditActor();
            if (!intent.ownerTenantCode().equals(intent.sourceTenantCode())
                && !intent.ownerTenantCode().equals(intent.targetTenantCode())) throw actionFailure();
            TenantDirectoryRow owner = directory.findDirectory(intent.ownerTenantCode());
            binding.requireBinding();
            requireCrossAuthorizationOwner(owner, intent.ownerTenantCode(), false);
            Long recordedOwnerId = intent.ownerTenantId();
            if (recordedOwnerId != null && !recordedOwnerId.equals(owner.getId())) throw actionFailure();
            if (intent.ownerTenantCode().equals(intent.closedTenantCode())
                && (!Long.valueOf(intent.closedTenantId()).equals(owner.getId()) || !"disabled".equals(owner.getStatus()))) {
                throw actionFailure();
            }
            CrossAuthorizationAuditAppendScope scope = new CrossAuthorizationAuditAppendScope(binding, owner, 0, null, null,
                "13", "跨企业授权", intent.actionType(), Long.toString(intent.authorizationId()), intent.changeSummary(),
                intent.beforeSnapshot(), intent.afterSnapshot(), actor, intent.actionKind(), intent.sourceIdentity(),
                intent.occurredAtIso(), false);
            intent.consume();
            return scope;
        } catch (RuntimeException | Error failure) {
            binding.close();
            throw failure;
        }
    }

    private static void requireCrossAuthorizationOwner(TenantDirectoryRow row, String expectedCode,
        boolean requireEnabled) {
        if (row == null) throw actionFailure();
        row.requireConsistent();
        if (!expectedCode.equals(row.getTenantCode()) || row.getId() <= 0
            || row.getTenantName() == null || row.getTenantName().isBlank()
            || (requireEnabled && !"enabled".equals(row.getStatus()))
            || (!requireEnabled && !Set.of("enabled", "disabled").contains(row.getStatus()))) {
            throw actionFailure();
        }
    }

    /** 既有五处共享权限拒绝的独立审计proof；不重跑拒绝权限或取得外层业务锁。 */
    public CrossAuthorizationAuditAppendScope currentPermissionDeniedAuditAppend(String ownerTenantCode,
        String targetType, String targetCode, String before, String after, String beforeSnapshot,
        String afterSnapshot, String moduleCode) {
        if (!Set.of("权限点", "企业管理", "科目版本").contains(targetType)
            || !Set.of("02", "01", "04").contains(moduleCode)) throw actionFailure();
        if (!("权限点".equals(targetType) && "02".equals(moduleCode)
            || "企业管理".equals(targetType) && "01".equals(moduleCode)
            || "科目版本".equals(targetType) && "04".equals(moduleCode))) throw actionFailure();
        RouteBinding binding = openBinding();
        try {
            JwtUserPrincipal principal = binding.principal;
            if ("system".equalsIgnoreCase(principal.tenantCode())
                || "system".equalsIgnoreCase(principal.homeTenantCode())) throw actionFailure();
            if (!Objects.equals("用户=" + principal.username(), before)
                || after == null || !Set.of("拒绝", "非可信本企业管理上下文", "非系统管理上下文",
                    "无目标企业查看权限").contains(after)) throw actionFailure();
            return permissionDeniedAuditAppend(binding, ownerTenantCode, targetType, targetCode, after,
                beforeSnapshot, afterSnapshot, "权限拒绝", moduleCode);
        } catch (RuntimeException | Error failure) {
            binding.close();
            throw failure;
        }
    }

    /** C13详情拒绝只核本次跨企会话本身，不读取请求authorizationId或其关系内容。 */
    public CrossAuthorizationAuditAppendScope currentCrossAuthorizationDetailDeniedAuditAppend(
        String before, String after, String beforeSnapshot, String afterSnapshot) {
        RouteBinding binding = openBinding();
        try {
            JwtUserPrincipal principal = binding.principal;
            if ("system".equalsIgnoreCase(principal.tenantCode())) throw actionFailure();
            if (!"详情查看".equals(before) || !"无操作权限".equals(after)) throw actionFailure();
            return permissionDeniedAuditAppend(binding, principal.tenantCode(), "跨企业授权",
                "cross:manage/cross:assign", after, beforeSnapshot, afterSnapshot, "权限拒绝", "13");
        } catch (RuntimeException | Error failure) {
            binding.close();
            throw failure;
        }
    }

    private CrossAuthorizationAuditAppendScope permissionDeniedAuditAppend(RouteBinding binding,
        String ownerTenantCode, String targetType, String targetCode, String summary, String beforeSnapshot,
        String afterSnapshot, String actionType, String moduleCode) {
        JwtUserPrincipal principal = binding.principal;
        String homeCode = principal.homeTenantCode();
        if (principal.isCrossTenant()) {
            if (!Objects.equals(ownerTenantCode, principal.tenantCode())
                || !crossAccess.hasEffectiveAssignment(principal.crossAuthorizationId(), principal.userId(),
                    homeCode, principal.tenantCode())) throw actionFailure();
        } else if (!Objects.equals(ownerTenantCode, principal.tenantCode())
            || !Objects.equals(ownerTenantCode, homeCode)) {
            throw actionFailure();
        }
        TenantDirectoryRow owner = directory.findDirectory(ownerTenantCode);
        binding.requireBinding();
        requireCrossAuthorizationOwner(owner, ownerTenantCode, true);
        return new CrossAuthorizationAuditAppendScope(binding, owner, principal.isCrossTenant() ? 1 : 0,
            principal.isCrossTenant() ? homeCode : null, homeCode, moduleCode, targetType, actionType,
            targetCode, summary, beforeSnapshot, afterSnapshot, null,
            "跨企业授权".equals(targetType) ? "DENIED_C13" : "DENIED_SHARED");
    }

    /** 独立拒审事务内的公共身份审计能力；只依赖挂起前捕获的当前profile标量。 */
    public PlatformPermissionDeniedAuditAppendScope currentPlatformPermissionDeniedAuditAppend(
        PlatformIdentityAuthorizationReader.PlatformManagementActor actor, String moduleCode,
        String targetType, String targetCode, String changeSummary, String beforeState, String afterState) {
        if (actor == null || !Set.of("01", "02", "04", "13").contains(moduleCode)
            || !validPermissionDeniedTarget(moduleCode, targetType, targetCode, changeSummary)) throw actionFailure();
        requireWritableTransaction(source);
        RouteBinding binding = openBinding();
        try {
            JwtUserPrincipal principal = binding.principal;
            if (principal.isCrossTenant() || !"system".equalsIgnoreCase(principal.tenantCode())
                || !"system".equalsIgnoreCase(principal.homeTenantCode())
                || principal.userId() != actor.userId() || !Objects.equals(principal.username(), actor.username())
                || !Objects.equals(currentRequestRemoteAddress(), actor.clientIp())) {
                throw actionFailure();
            }
            return new PlatformPermissionDeniedAuditAppendScope(binding, actor, moduleCode, targetType,
                targetCode, changeSummary, beforeState, afterState);
        } catch (RuntimeException | Error failure) {
            binding.close();
            throw failure;
        }
    }

    private static boolean validPermissionDeniedTarget(String moduleCode, String targetType,
        String targetCode, String changeSummary) {
        if (targetCode == null || targetCode.isBlank() || targetCode.length() > 160 || changeSummary == null
            || !Set.of("拒绝", "非可信本企业管理上下文", "非系统管理上下文", "无目标企业查看权限",
                "无操作权限").contains(changeSummary)) return false;
        return ("01".equals(moduleCode) && "企业管理".equals(targetType))
            || ("02".equals(moduleCode) && "权限点".equals(targetType))
            || ("04".equals(moduleCode) && "科目版本".equals(targetType))
            || ("13".equals(moduleCode) && "跨企业授权".equals(targetType)
                && "cross:manage/cross:assign".equals(targetCode) && "无操作权限".equals(changeSummary));
    }

    private static String currentRequestRemoteAddress() {
        ServletRequestAttributes attributes = (ServletRequestAttributes) RequestContextHolder.getRequestAttributes();
        return attributes == null || attributes.getRequest() == null
            ? null : attributes.getRequest().getRemoteAddr();
    }

    /** 失败追加在独立回滚后事务内重新消费身份证明并获取共享生命周期锁。 */
    public FailureAuditAppendScope currentHomeAuditFailureAppend(TenantBusinessAuditWriter.FailureIntent intent) {
        if (intent == null) throw actionFailure();
        requireWritableTransaction(source);
        intent.claimAfterRollback();

        Long tenantId = intent.getTenantId();
        String tenantCode = intent.getTenantCode();
        Long userId = intent.getUserId();
        String username = intent.getUsername();
        if (tenantId == null || tenantId <= 0 || userId == null || userId <= 0
            || tenantCode == null || username == null || username.isBlank()
            || "system".equalsIgnoreCase(tenantCode)) throw actionFailure();
        TenantCodeValidator.requireValid(tenantCode);

        RouteBinding binding = openBinding();
        try {
            JwtUserPrincipal principal = binding.principal;
            if (principal.isCrossTenant() || "system".equalsIgnoreCase(principal.homeTenantCode())
                || !principal.tenantCode().equals(principal.homeTenantCode())
                || !principal.tenantCode().equals(tenantCode)
                || principal.userId() != userId || !java.util.Objects.equals(principal.username(), username)) {
                throw actionFailure();
            }
            requireBusinessMember(binding);
            TenantLifecycleFenceState locked = fences.lockForShare(tenantCode);
            TenantDirectoryRow current = checkedLockedDirectory(tenantCode, locked, binding);
            requireBusinessMember(binding);
            requireEnabled(current);
            if (!tenantId.equals(current.getId()) || !current.getTenantCode().equals(tenantCode)) throw actionFailure();
            return new FailureAuditAppendScope(new Route(current.getTenantCode(), current.getId(), binding, true));
        } catch (RuntimeException | Error failure) {
            binding.close();
            throw failure;
        }
    }

    private TenantBusinessActionCore openTenantBusinessReadAction(String tenant, List<String> permissions,
        Map<String, Set<BusinessSqlOperation>> sqlAccess) {
        return openTenantBusinessReadAction(tenant, permissions, sqlAccess, Set.of());
    }

    private TenantBusinessActionCore openTenantBusinessReadAction(String tenant, List<String> permissions,
        Map<String, Set<BusinessSqlOperation>> sqlAccess, Set<String> platformTables) {
        if (tenant == null) throw actionFailure();
        TenantCodeValidator.requireValid(tenant);
        requireWritableTransaction(source);
        RouteBinding binding = openBinding();
        try {
            if (!isOrdinaryHomeRoute(binding.principal, tenant)) throw actionFailure();
            requireBusinessMember(binding);
            TenantDirectoryRow current = lockAndCheck(tenant, binding);
            requireBusinessMember(binding);
            requireEnabled(current);
            TenantBusinessActionCore core = new TenantBusinessActionCore(binding, null, current.getTenantCode(),
                current.getId(), permissions, sqlAccess, platformTables);
            core.checkCurrentAction();
            return core;
        } catch (RuntimeException | Error failure) {
            binding.close();
            throw failure;
        }
    }

    private TenantBusinessActionCore openTenantBusinessWriteAction(BusinessWriteRoute route,
        List<String> permissions, Map<String, Set<BusinessSqlOperation>> sqlAccess, Set<String> platformTables) {
        if (route == null || route.source != source) throw actionFailure();
        route.requireAccountingHomeWrite();
        if (route.route.tenantId == null || route.route.tenantId <= 0
            || "system".equalsIgnoreCase(route.route.tenantCode)
            || !isOrdinaryHomeRoute(route.route.principal, route.route.tenantCode)) throw actionFailure();
        TenantBusinessActionCore core = new TenantBusinessActionCore(route.route.binding, route,
            route.route.tenantCode, route.route.tenantId, permissions, sqlAccess, platformTables);
        try {
            core.checkCurrentAction();
            return core;
        } catch (RuntimeException | Error failure) {
            core.close();
            throw failure;
        }
    }

    /** 路由签发的目录目标；无公开构造器，不接受调用方自报企业身份。 */
    public static final class ScheduledTenantTarget {
        private final Object invocation;
        private final ScheduledTaskKind kind;
        private final YearMonth period;
        private final Long tenantId;
        private final String tenantCode;
        private final Thread issuer;

        private ScheduledTenantTarget(Object invocation, ScheduledTaskKind kind, YearMonth period,
            Long tenantId, String tenantCode, Thread issuer) {
            if (invocation == null || kind == null || period == null || tenantId == null || tenantId <= 0
                || tenantCode == null || issuer == null) throw actionFailure();
            this.invocation = invocation;
            this.kind = kind;
            this.period = period;
            this.tenantId = tenantId;
            this.tenantCode = tenantCode;
            this.issuer = issuer;
        }

        public String tenantCode(AccountingPeriodScheduler.Invocation backfill) {
            requireScheduledTarget(backfill, this, ScheduledTaskKind.ACCOUNTING_PERIOD_BACKFILL, backfill.period());
            return tenantCode;
        }
    }

    /** 系统任务的企业路由与审计SQL子能力；不包含普通主体、权限或业务表能力。 */
    public static final class ScheduledTaskScope implements AutoCloseable {
        private enum AuditPhase { IDLE, READY, CLAIMED, CLOSED }

        private final ScheduledBinding binding;
        private final String tenantName;
        private final ScheduledTaskKind taskKind;
        private final YearMonth period;
        private final Thread owner = Thread.currentThread();
        private volatile AuditPhase auditPhase = AuditPhase.IDLE;
        private final java.util.List<com.fms.audit.TenantSystemTaskAuditWriter.PreparedAudit> pendingAudits =
            new java.util.ArrayList<>();
        private com.fms.audit.TenantSystemTaskAuditWriter.PreparedAudit currentAudit;
        private boolean auditRegistered;
        private boolean auditSealed;
        private boolean auditFlushed;
        private boolean identityLockClaimed;
        private boolean identityLocked;

        private ScheduledTaskScope(ScheduledBinding binding, String tenantName,
            ScheduledTaskKind taskKind, YearMonth period) {
            if (binding == null || tenantName == null || tenantName.isBlank() || taskKind == null || period == null) {
                throw actionFailure();
            }
            this.binding = binding;
            this.tenantName = tenantName;
            this.taskKind = taskKind;
            this.period = period;
        }

        public Long getTenantId() { requireBound(); return auditSealed ? binding.target.tenantId : binding.tenantId(); }
        public String getTenantCode() { requireBound(); return auditSealed ? binding.target.tenantCode : binding.tenantCode(); }
        public String getTenantName() { requireBound(); return tenantName; }
        public ScheduledTaskKind getTaskKind() { requireBound(); return taskKind; }
        public YearMonth getPeriod() { requireBound(); return period; }
        public void requireAuditSession(org.mybatis.spring.SqlSessionTemplate sessions) {
            requireBound();
            requireBoundAuditSession(sessions, binding.source, binding.connection);
        }

        public void deferAudit(com.fms.audit.TenantSystemTaskAuditWriter.PreparedAudit audit) {
            requireBound();
            if (audit == null || auditSealed || auditPhase != AuditPhase.IDLE || auditFlushed) throw fail();
            audit.registerFor(this);
            pendingAudits.add(audit);
            if (!auditRegistered) {
                auditRegistered = true;
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override public int getOrder() { return org.springframework.core.Ordered.LOWEST_PRECEDENCE - 1; }
                    @Override public void beforeCommit(boolean readOnly) {
                        requireBound();
                        if (readOnly || !auditSealed || auditFlushed || auditPhase != AuditPhase.IDLE) throw fail();
                        for (var prepared : pendingAudits) prepared.appendFor(ScheduledTaskScope.this);
                        if (!identityLocked || currentAudit != null) throw fail();
                        auditFlushed = true;
                    }
                    @Override public void afterCompletion(int status) { closeBinding(); }
                });
            }
        }

        public boolean auditIdentityLocked() {
            requireBound();
            if (!auditSealed) throw fail();
            return identityLocked;
        }
        public void confirmAuditIdentityLock() {
            requireBound();
            if (!auditSealed || !identityLockClaimed || identityLocked || auditPhase != AuditPhase.IDLE) throw fail();
            identityLocked = true;
        }
        public void beginPreparedAudit(com.fms.audit.TenantSystemTaskAuditWriter.PreparedAudit audit) {
            requireBound();
            if (!auditSealed || !identityLocked || currentAudit != null || auditPhase != AuditPhase.IDLE
                || !pendingAudits.contains(audit)) throw fail();
            currentAudit = audit;
        }
        public void finishPreparedAudit(com.fms.audit.TenantSystemTaskAuditWriter.PreparedAudit audit) {
            requireBound();
            if (!auditSealed || currentAudit != audit || auditPhase != AuditPhase.IDLE) throw fail();
            currentAudit = null;
        }

        public void checkCurrentAction() {
            try {
                requireBound();
                if (auditSealed || auditPhase != AuditPhase.IDLE) throw fail();
                requireSwitchEnabled();
                requireBound();
            } catch (RuntimeException | Error failure) {
                closeBinding();
                throw failure;
            }
        }

        public void beforeSql() {
            try {
                requireBound();
                if (auditPhase != AuditPhase.IDLE) throw fail();
                if (!auditSealed) requireSwitchEnabled();
                requireBound();
                auditPhase = AuditPhase.READY;
            } catch (RuntimeException | Error failure) {
                closeBinding();
                throw failure;
            }
        }

        public void afterSql() {
            try {
                requireClaimedAuditSql();
                if (!auditSealed) requireSwitchEnabled();
                requireBound();
                auditPhase = AuditPhase.IDLE;
            } catch (RuntimeException | Error failure) {
                closeBinding();
                throw failure;
            }
        }

        public String getAuditEventTable() {
            requireClaimedAuditSql();
            if (auditSealed && (!identityLocked || currentAudit == null)) throw fail();
            return getTenantCode().toLowerCase(Locale.ROOT) + "_audit_event";
        }

        public AuditSourceColumns getSourceColumns() {
            requireClaimedAuditSql();
            if (!auditSealed || !identityLocked || currentAudit == null) throw fail();
            return AuditSourceColumns.forTenant(currentAudit.sourceIdentity(this), getTenantId());
        }

        public AuditSourceColumns sourceForComparison() {
            requireBound();
            if (!auditSealed || !identityLocked || currentAudit == null || auditPhase != AuditPhase.IDLE) throw fail();
            var source = currentAudit.sourceIdentity(this);
            return source == null ? null : AuditSourceColumns.forTenant(source, getTenantId());
        }

        void requireArchiveComparison(com.fms.audit.TenantAuditEventRow row) {
            if (sourceForComparison() == null) throw fail();
            currentAudit.requireRow(this, row);
        }

        public String getAuditArchiveIndexTable() {
            if (getSourceColumns().eventKey == null) throw fail();
            return getTenantCode().toLowerCase(Locale.ROOT) + "_audit_archive_index";
        }

        public String getAuditIdentityGuardTable() {
            requireClaimedAuditSql();
            if (!auditSealed || !identityLockClaimed || identityLocked || currentAudit != null) throw fail();
            return getTenantCode().toLowerCase(Locale.ROOT) + "_audit_identity_guard";
        }

        private void requireSwitchEnabled() {
            requireBound();
            try {
                if (!TenantTableRouteService.scheduledSwitchEnabled(binding.connection,
                    binding.currentDirectory(), taskKind, true)) throw fail();
            } catch (SQLException failure) {
                closeBinding();
                throw new TenantLifecycleFenceException("定时任务企业开关无法核验");
            }
        }

        private void requireBound() {
            if (Thread.currentThread() != owner || auditPhase == AuditPhase.CLOSED) throw fail();
            if (auditSealed) binding.requireTransactionBinding();
            else binding.requireBinding();
            if (binding.taskKind != taskKind || !binding.period.equals(period)) throw fail();
        }

        private void claimAuditSql() {
            requireBound();
            if (auditPhase != AuditPhase.READY) throw fail();
            auditPhase = AuditPhase.CLAIMED;
            requireBound();
        }

        private void requireClaimedAuditSql() {
            requireBound();
            if (auditPhase != AuditPhase.CLAIMED) throw fail();
        }

        private TenantLifecycleFenceException fail() {
            closeBinding();
            return actionFailure();
        }

        @Override public void close() {
            if (auditPhase == AuditPhase.CLOSED) return;
            if (auditRegistered && !auditFlushed) {
                if (!auditSealed) {
                    try {
                        checkCurrentAction();
                        auditSealed = true;
                    } catch (RuntimeException | Error failure) {
                        closeBinding();
                        throw failure;
                    }
                }
                return;
            }
            closeBinding();
        }

        private void closeBinding() {
            auditPhase = AuditPhase.CLOSED;
            binding.close();
        }

        public static ScheduledTaskScope requireForAuditSql(ScheduledTaskScope scope) {
            if (scope == null) throw actionFailure();
            if (scope.auditSealed) throw scope.fail();
            scope.claimAuditSql();
            return scope;
        }
        public static ScheduledTaskScope requireForAuditIdentityLock(ScheduledTaskScope scope) {
            if (scope == null) throw actionFailure();
            scope.requireBound();
            if (!scope.auditSealed || scope.identityLockClaimed || scope.identityLocked || scope.currentAudit != null) {
                throw scope.fail();
            }
            scope.claimAuditSql();
            scope.identityLockClaimed = true;
            return scope;
        }
        public static ScheduledTaskScope requireForAuditInsert(ScheduledTaskScope scope,
            com.fms.audit.TenantAuditEventRow row) {
            if (scope == null) throw actionFailure();
            scope.requireBound();
            if (!scope.auditSealed || !scope.identityLocked || scope.currentAudit == null) throw scope.fail();
            scope.currentAudit.requireRow(scope, row);
            scope.claimAuditSql();
            return scope;
        }
        public static ScheduledTaskScope requireForAuditComparison(ScheduledTaskScope scope) {
            if (scope == null) throw actionFailure();
            scope.requireBound();
            if (!scope.auditSealed || !scope.identityLocked || scope.currentAudit == null
                || scope.currentAudit.sourceIdentity(scope) == null) throw scope.fail();
            scope.claimAuditSql();
            return scope;
        }
    }

    /** 折旧待处理提醒使用的事务内只读来源；锁定目录身份，不读取自动执行开关。 */
    private final class NoticeDepreciationReminderReadBinding implements TransactionSynchronization {
        private final DataSource dataSource;
        private final ConnectionHolder holder;
        private final Connection connection;
        private final Thread owner;
        private final com.fms.notice.DepreciationPendingReminderScheduler.TaskInvocation invocation;
        private final NoticeTenantTarget target;
        private final NoticeInternalWriteScope notice;
        private final com.fms.notice.NoticeDeliveryService.Claim deliveryClaim;
        private final org.springframework.security.core.context.SecurityContext securityContext;
        private volatile boolean active = true;
        private volatile String fenceKey;
        private volatile String directoryStatus;

        private NoticeDepreciationReminderReadBinding(DataSource dataSource, ConnectionHolder holder,
            Connection connection, Thread owner,
            com.fms.notice.DepreciationPendingReminderScheduler.TaskInvocation invocation,
            NoticeTenantTarget target,
            org.springframework.security.core.context.SecurityContext securityContext) {
            if (dataSource == null || holder == null || connection == null || owner == null
                || invocation == null || target == null
                || !TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.isSynchronizationActive()
                || !TransactionSynchronizationManager.isCurrentTransactionReadOnly()) throw actionFailure();
            this.dataSource = dataSource;
            this.holder = holder;
            this.connection = connection;
            this.owner = owner;
            this.invocation = invocation;
            this.target = target;
            this.notice = null;
            this.deliveryClaim = null;
            this.securityContext = securityContext;
            TransactionSynchronizationManager.registerSynchronization(this);
            requireTransactionBinding();
        }

        private NoticeDepreciationReminderReadBinding(NoticeInternalWriteScope notice,
                com.fms.notice.NoticeDeliveryService.Claim deliveryClaim) {
            this.dataSource = notice.source;
            this.holder = notice.holder;
            this.connection = notice.connection;
            this.owner = Thread.currentThread();
            this.invocation = null;
            this.target = null;
            this.notice = notice;
            this.deliveryClaim = deliveryClaim;
            this.securityContext = SecurityContextHolder.getContext();
            notice.requireBound();
            TransactionSynchronizationManager.registerSynchronization(this);
            requireTransactionBinding();
        }

        private String tenantCode() { requireBinding(); return notice == null ? target.getTenantCode() : notice.tenantCode; }
        private void close() { active = false; }
        @Override public void suspend() { active = false; }
        @Override public void resume() { active = false; }
        @Override public void afterCompletion(int status) { active = false; }

        private void installDirectory(TenantDirectoryRow row, TenantLifecycleFenceState locked) {
            requireTransactionBinding();
            if (row == null || locked == null) throw fail();
            row.requireConsistent();
            if (locked.status() == null || !target.getTenantCode().equals(row.getTenantCode())
                || !Objects.equals(target.getTenantId(), row.getId())
                || !row.getTenantCode().equals(locked.tenantCode())
                || !Objects.equals(row.getId(), locked.tenantId())
                || !row.getFenceKey().equals(locked.fenceKey())
                || !row.getStatus().equals(locked.status().name())
                || !"enabled".equals(row.getStatus())) throw fail();
            fenceKey = row.getFenceKey();
            directoryStatus = row.getStatus();
            requireBinding();
        }

        private void requireTransactionBinding() {
            if (Thread.currentThread() != owner || !active) throw fail();
            ConnectionHolder current = requireTransaction(dataSource);
            if (current != holder || current.getConnection() != connection
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly() != (notice == null)
                || SecurityContextHolder.getContext() != securityContext
                || TransactionSynchronizationManager.getSynchronizations().stream().noneMatch(item -> item == this)) {
                throw fail();
            }
            if (notice != null) {
                if (deliveryClaim == null) notice.getDepreciationReminderPeriod();
                else com.fms.notice.NoticeDeliveryService.Claim.requireDepreciationReminderSource(deliveryClaim, notice);
                return;
            }
            invocation.requireCurrentInvocation();
            if (invocation.target() != target || invocation.tenantId() != target.getTenantId()
                || !invocation.tenantCode().equals(target.getTenantCode()) || invocation.period() == null
                || target.retentionTarget) throw fail();
        }

        private void requireBinding() {
            requireTransactionBinding();
            if (fenceKey == null || directoryStatus == null) return;
            TenantDirectoryRow row = directory.findDirectory(target.getTenantCode());
            requireTransactionBinding();
            if (row == null) throw fail();
            row.requireConsistent();
            if (!target.getTenantCode().equals(row.getTenantCode())
                || !Objects.equals(target.getTenantId(), row.getId())
                || !fenceKey.equals(row.getFenceKey()) || !directoryStatus.equals(row.getStatus())
                || !"enabled".equals(row.getStatus())) throw fail();
        }

        private TenantLifecycleFenceException fail() {
            close();
            return new TenantLifecycleFenceException("折旧提醒只读路由已失效或目录事实已变化");
        }
    }

    /** 只在真实调度调用与企业RC写事务上生效，且全程锁定目录身份与原自动开关。 */
    private final class ScheduledBinding implements TransactionSynchronization {
        private final DataSource source;
        private final ConnectionHolder holder;
        private final Connection connection;
        private final Connection physicalConnection;
        private final Thread owner;
        private final Object invocation;
        private final ScheduledTenantTarget target;
        private final ScheduledTaskKind taskKind;
        private final YearMonth period;
        private final org.springframework.security.core.context.SecurityContext securityContext;
        private volatile boolean active = true;
        private volatile String tenantName;
        private volatile String fenceKey;
        private volatile String directoryStatus;

        private ScheduledBinding(DataSource source, ConnectionHolder holder, Connection connection, Thread owner,
            Object invocation, ScheduledTenantTarget target, ScheduledTaskKind taskKind, YearMonth period,
            org.springframework.security.core.context.SecurityContext securityContext) {
            this.source = source;
            this.holder = holder;
            this.connection = connection;
            this.physicalConnection = auditTargetConnection(connection);
            this.owner = owner;
            this.invocation = invocation;
            this.target = target;
            this.taskKind = taskKind;
            this.period = period;
            this.securityContext = securityContext;
        }

        private Long tenantId() { requireBinding(); return target.tenantId; }
        private String tenantCode() { requireBinding(); return target.tenantCode; }
        private void close() { active = false; }
        @Override public void suspend() { active = false; }
        @Override public void afterCompletion(int status) { active = false; }

        private void installDirectory(TenantDirectoryRow row, TenantLifecycleFenceState locked) {
            validateScheduledDirectory(row, locked, target);
            if (!"enabled".equals(row.getStatus()) || row.getTenantName() == null || row.getTenantName().isBlank()) {
                throw actionFailure();
            }
            tenantName = row.getTenantName();
            fenceKey = row.getFenceKey();
            directoryStatus = row.getStatus();
        }

        private void requireTransactionBinding() {
            if (Thread.currentThread() != owner) throw fail();
            ConnectionHolder current = requireWritableTransaction(source);
            if (!active || current != holder || current.getConnection() != connection
                || physicalConnection != auditTargetConnection(connection)
                || SecurityContextHolder.getContext() != securityContext
                || TransactionSynchronizationManager.getSynchronizations().stream().noneMatch(item -> item == this)) {
                throw fail();
            }
            requireScheduledTarget(invocation, target, taskKind, period);
        }

        private void requireBinding() {
            requireTransactionBinding();
            if (tenantName == null) return;
            TenantDirectoryRow row = currentDirectory();
            if (!target.tenantId.equals(row.getId()) || !target.tenantCode.equals(row.getTenantCode())
                || !tenantName.equals(row.getTenantName()) || !directoryStatus.equals(row.getStatus())
                || !fenceKey.equals(row.getFenceKey()) || !"enabled".equals(row.getStatus())) throw fail();
        }

        private TenantDirectoryRow currentDirectory() {
            requireTransactionBinding();
            TenantDirectoryRow row = directory.findDirectory(target.tenantCode);
            requireTransactionBinding();
            if (row == null) throw fail();
            row.requireConsistent();
            if (!target.tenantId.equals(row.getId()) || !target.tenantCode.equals(row.getTenantCode())) throw fail();
            return row;
        }

        private TenantLifecycleFenceException fail() {
            close();
            return new TenantLifecycleFenceException("系统任务路由已失效或不属于当前企业事务");
        }
    }

    /** 此步只暴露可信逻辑身份，不授予表名或业务写 SQL 能力。 */
    public static final class BusinessWriteRoute {
        private final Route route;
        private final DataSource source;
        private final ConnectionHolder holder;
        private final Connection connection;
        private final Thread owner;
        private final boolean lifecycleExclusive;

        private BusinessWriteRoute(Route route, DataSource source, ConnectionHolder holder,
            Connection connection, Thread owner, boolean lifecycleExclusive) {
            this.route = route;
            this.source = source;
            this.holder = holder;
            this.connection = connection;
            this.owner = owner;
            this.lifecycleExclusive = lifecycleExclusive;
        }

        private void requireAccountingHomeWrite() {
            requireBinding();
            JwtUserPrincipal principal = route.principal;
            if (!lifecycleExclusive || principal.isCrossTenant()
                || !principal.tenantCode().equals(principal.homeTenantCode())
                || !route.tenantCode.equals(principal.homeTenantCode())) throw actionFailure();
        }

        public long getTenantId() {
            requireAccountingHomeWrite();
            if (route.tenantId == null || route.tenantId <= 0) throw actionFailure();
            return route.tenantId;
        }

        public String getTenantCode() {
            requireBinding();
            return route.tenantCode;
        }

        /** 只返回当前认证接收人，不接受调用方指定用户。 */
        public long getNoticeUserId() {
            requireBinding();
            long userId = route.getNoticeUserId();
            if (userId <= 0) {
                throw new TenantLifecycleFenceException("通知接收人身份无效");
            }
            return userId;
        }

        /** 校验当前JDBC调用使用本企业可信主事务绑定的数据源和同一物理连接。 */
        public void requireCurrentTransactionConnection(DataSource candidateSource, Connection candidateConnection) {
            requireBinding();
            if (candidateSource != source || candidateConnection == null || candidateConnection != connection) {
                throw new TenantLifecycleFenceException("业务读取不属于当前企业主事务连接");
            }
        }

        public void requireMapperSession(org.mybatis.spring.SqlSessionTemplate sessions) {
            requireBinding();
            requireBoundAuditSession(sessions, source, connection);
        }

        private boolean activeForCurrentTransaction() {
            if (Thread.currentThread() != owner || !route.binding.active
                || !TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.isSynchronizationActive()
                || TransactionSynchronizationManager.getResource(source) != holder) return false;
            try {
                return holder.getConnection() == connection;
            } catch (IllegalStateException failure) {
                return false;
            }
        }

        private void requireBinding() {
            if (Thread.currentThread() != owner) {
                throw new TenantLifecycleFenceException("业务写入路由不属于当前线程");
            }
            route.requireBinding();
            ConnectionHolder current = requireWritableTransaction(source);
            if (current != holder || current.getConnection() != connection) {
                throw new TenantLifecycleFenceException("业务写入路由不属于当前主事务连接");
            }
        }
    }

    /** 私有构造的通知来源意图；只由确切父业务Scope签发，不接受裸租户或枚举工厂。 */
    public static final class NoticePublishIntent {
        private final NoticePublishSource publishSource;
        private final String tenantCode;
        private final Long tenantId;
        private final BusinessWriteRoute parentRoute;
        private final String requiredEventKey;
        private final NoticeCompletionHandoff completionHandoff;
        private final com.fms.notice.ClosingReminderScheduler.TaskInvocation closingReminderInvocation;
        private final com.fms.notice.DepreciationPendingReminderScheduler.TaskInvocation depreciationReminderInvocation;
        private final ExternalVoucherWriteScope parentExternalScope;

        private NoticePublishIntent(NoticePublishSource publishSource, String tenantCode, Long tenantId,
            BusinessWriteRoute parentRoute) {
            this(publishSource, tenantCode, tenantId, parentRoute, null, null, null, null, null);
        }

        private NoticePublishIntent(NoticePublishSource publishSource, String tenantCode, Long tenantId,
            BusinessWriteRoute parentRoute, String requiredEventKey) {
            this(publishSource, tenantCode, tenantId, parentRoute, requiredEventKey, null, null, null, null);
        }

        private NoticePublishIntent(NoticePublishSource publishSource, String tenantCode, Long tenantId,
            BusinessWriteRoute parentRoute, String requiredEventKey, NoticeCompletionHandoff completionHandoff,
            com.fms.notice.ClosingReminderScheduler.TaskInvocation closingReminderInvocation,
            com.fms.notice.DepreciationPendingReminderScheduler.TaskInvocation depreciationReminderInvocation,
            ExternalVoucherWriteScope parentExternalScope) {
            if (publishSource == null || tenantCode == null || tenantCode.isBlank()
                || tenantId == null || tenantId <= 0) throw actionFailure();
            if ((publishSource == NoticePublishSource.CLOSING_REMINDER) != (closingReminderInvocation != null)
                || (publishSource == NoticePublishSource.DEPRECIATION_PENDING)
                    != (depreciationReminderInvocation != null)
                || (parentExternalScope != null && publishSource != NoticePublishSource.VOUCHER)
                || (completionHandoff != null && completionHandoff.publishSource != publishSource)) throw actionFailure();
            this.publishSource = publishSource;
            this.tenantCode = tenantCode;
            this.tenantId = tenantId;
            this.parentRoute = parentRoute;
            this.requiredEventKey = requiredEventKey;
            this.completionHandoff = completionHandoff;
            this.closingReminderInvocation = closingReminderInvocation;
            this.depreciationReminderInvocation = depreciationReminderInvocation;
            this.parentExternalScope = parentExternalScope;
        }

        public NoticePublishSource getPublishSource() { return publishSource; }
        public String getTenantCode() { return tenantCode; }
        public Long getTenantId() { return tenantId; }
        public void requireEventKey(String eventKey) {
            if (requiredEventKey != null && !requiredEventKey.equals(eventKey)) throw actionFailure();
            if (closingReminderInvocation != null) {
                closingReminderInvocation.requireCurrentInvocation();
                if (!closingReminderInvocation.eventKey().equals(eventKey)) throw actionFailure();
            }
            if (depreciationReminderInvocation != null) {
                depreciationReminderInvocation.requireCurrentInvocation();
                if (!depreciationReminderInvocation.eventKey().equals(eventKey)) throw actionFailure();
            }
            if (completionHandoff != null) completionHandoff.validateEventKey(publishSource, eventKey);
        }
    }

    /** 仅保存原事务完成事件的一次、同线程、同企业和固定用途交接。 */
    private static final class NoticeCompletionHandoff implements TransactionSynchronization {
        private final DataSource source;
        private final ConnectionHolder originalHolder;
        private final Connection originalConnection;
        private final Thread owner;
        private final Object origin;
        private final NoticePublishSource publishSource;
        private final String tenantCode;
        private final long tenantId;
        private final int requiredCompletionStatus;
        private volatile int completionStatus = STATUS_UNKNOWN;
        private boolean consumed;

        private NoticeCompletionHandoff(DataSource source, ConnectionHolder originalHolder,
            Connection originalConnection, Thread owner, Object origin, NoticePublishSource publishSource,
            String tenantCode, long tenantId, int requiredCompletionStatus) {
            this.source = source;
            this.originalHolder = originalHolder;
            this.originalConnection = originalConnection;
            this.owner = owner;
            this.origin = origin;
            this.publishSource = publishSource;
            this.tenantCode = tenantCode;
            this.tenantId = tenantId;
            this.requiredCompletionStatus = requiredCompletionStatus;
        }

        private void validateEventKey(NoticePublishSource source, String eventKey) {
            if (Thread.currentThread() != owner || completionStatus != requiredCompletionStatus
                || this.publishSource != source || !validEventKey(eventKey)) throw actionFailure();
        }

        private synchronized void claim(NoticePublishSource source, String tenantCode, Long tenantId,
            String eventKey) {
            validateEventKey(source, eventKey);
            ConnectionHolder current = requireWritableTransaction(this.source);
            if (consumed || origin == null || this.source == null || originalHolder == null
                || originalConnection == null || !this.tenantCode.equals(tenantCode)
                || !Long.valueOf(this.tenantId).equals(tenantId)
                || current == originalHolder || current.getConnection() == originalConnection) throw actionFailure();
            consumed = true;
        }

        private boolean validEventKey(String eventKey) {
            if (eventKey == null) return false;
            return switch (publishSource) {
                case PERIOD_CLOSE_FAILED -> validClosingFailureEventKey(eventKey);
                case TENANT_INITIALIZATION -> "tenant-initialization-completed".equals(eventKey);
                case EXTERNAL_DOCUMENT -> validExternalDimensionEventKey(eventKey);
                default -> false;
            };
        }

        private boolean validClosingFailureEventKey(String eventKey) {
            String prefix = "closing-failed:";
            if (!eventKey.startsWith(prefix)) return false;
            int separator = eventKey.indexOf(':', prefix.length());
            if (separator < 0 || separator == prefix.length() || separator == eventKey.length() - 1) return false;
            try {
                int year = Integer.parseInt(eventKey.substring(prefix.length(), separator));
                int month = Integer.parseInt(eventKey.substring(separator + 1));
                return year > 0 && month >= 1 && month <= 12
                    && eventKey.equals("closing-failed:" + year + ":" + month);
            } catch (NumberFormatException invalid) {
                return false;
            }
        }

        private boolean validExternalDimensionEventKey(String eventKey) {
            String prefix = "external:dimension:";
            if (!eventKey.startsWith(prefix)) return false;
            int separator = eventKey.indexOf(':', prefix.length());
            return separator > prefix.length() && separator < eventKey.length() - 1;
        }

        @Override public void afterCompletion(int status) {
            if (Thread.currentThread() != owner || !TransactionSynchronizationManager.isActualTransactionActive()
                || TransactionSynchronizationManager.getResource(source) != originalHolder
                || originalHolder.getConnection() != originalConnection) {
                completionStatus = STATUS_UNKNOWN;
                return;
            }
            completionStatus = status;
        }
    }

    /** 通知内部 SQL 的窄来源；物理表名只由已核验目录或固定平台表生成。 */
    public static final class NoticeInternalWriteScope implements AutoCloseable {
        private com.fms.crossauth.CrossTenantAuthorizationService.NoticeInvocation crossAuthorizationNotice;
        private com.fms.wecom.WecomManualReview.PendingResult wecomBindingReview;
        private boolean recipientTenantEnabled = true;
        private final DataSource source;
        private final ConnectionHolder holder;
        private final Connection connection;
        private final Thread owner;
        private final String tenantCode;
        private final Long tenantId;
        private final NoticePublishSource publishSource;
        private final boolean platformIdentity;
        private final Long identityId;
        private final com.fms.notice.NoticeRetentionScheduler.TaskInvocation retentionInvocation;
        private final com.fms.notice.ClosingReminderScheduler.TaskInvocation closingReminderInvocation;
        private final com.fms.notice.DepreciationPendingReminderScheduler.TaskInvocation depreciationReminderInvocation;
        private final ExternalVoucherWriteScope externalVoucherParent;
        private com.fms.voucher.VoucherService.VoucherReviewReturnProof crossVoucherProof;
        private com.fms.voucher.VoucherService.VoucherNoticeProof voucherNoticeProof;
        private InitializationWriteScope initializationParent;
        private String initializationOperationId;
        private String initializationRequestKey;
        private final NoticeSqlOperation fixedOperation;
        private final com.fms.notice.NoticeDeliveryScheduler.TenantInvocation deliveryInvocation;
        private final com.fms.notice.NoticeDeliveryRecoveryService.PlatformRecoveryProof platformDeliveryProof;
        private boolean active = true;
        private boolean beforeSql;
        private boolean claimed;
        private NoticeSqlOperation pendingOperation;

        private NoticeInternalWriteScope(DataSource source, ConnectionHolder holder, Connection connection,
            Thread owner, String tenantCode, Long tenantId, NoticePublishSource publishSource,
            boolean platformIdentity, Long identityId) {
            this(source, holder, connection, owner, tenantCode, tenantId, publishSource,
                platformIdentity, identityId, null, null, null, null, null);
        }

        private NoticeInternalWriteScope(DataSource source, ConnectionHolder holder, Connection connection,
            Thread owner, String tenantCode, Long tenantId, NoticePublishSource publishSource,
            boolean platformIdentity, Long identityId,
            com.fms.notice.NoticeRetentionScheduler.TaskInvocation retentionInvocation) {
            this(source, holder, connection, owner, tenantCode, tenantId, publishSource, platformIdentity,
                identityId, retentionInvocation, null, null, null, null);
        }

        private NoticeInternalWriteScope(DataSource source, ConnectionHolder holder, Connection connection,
            Thread owner, String tenantCode, Long tenantId, NoticePublishSource publishSource,
            boolean platformIdentity, Long identityId,
            com.fms.notice.NoticeRetentionScheduler.TaskInvocation retentionInvocation,
            com.fms.notice.ClosingReminderScheduler.TaskInvocation closingReminderInvocation,
            com.fms.notice.DepreciationPendingReminderScheduler.TaskInvocation depreciationReminderInvocation) {
            this(source, holder, connection, owner, tenantCode, tenantId, publishSource, platformIdentity, identityId,
                retentionInvocation, closingReminderInvocation, depreciationReminderInvocation, null, null);
        }

        private NoticeInternalWriteScope(DataSource source, ConnectionHolder holder, Connection connection,
            Thread owner, String tenantCode, Long tenantId, NoticePublishSource publishSource,
            boolean platformIdentity, Long identityId,
            com.fms.notice.NoticeRetentionScheduler.TaskInvocation retentionInvocation,
            com.fms.notice.ClosingReminderScheduler.TaskInvocation closingReminderInvocation,
            com.fms.notice.DepreciationPendingReminderScheduler.TaskInvocation depreciationReminderInvocation,
            ExternalVoucherWriteScope externalVoucherParent) {
            this(source, holder, connection, owner, tenantCode, tenantId, publishSource, platformIdentity, identityId,
                retentionInvocation, closingReminderInvocation, depreciationReminderInvocation,
                externalVoucherParent, null);
        }

        private NoticeInternalWriteScope(DataSource source, ConnectionHolder holder, Connection connection,
            Thread owner, String tenantCode, Long tenantId, NoticePublishSource publishSource,
            boolean platformIdentity, Long identityId,
            com.fms.notice.NoticeRetentionScheduler.TaskInvocation retentionInvocation,
            com.fms.notice.ClosingReminderScheduler.TaskInvocation closingReminderInvocation,
            com.fms.notice.DepreciationPendingReminderScheduler.TaskInvocation depreciationReminderInvocation,
            ExternalVoucherWriteScope externalVoucherParent, NoticeSqlOperation fixedOperation) {
            this(source, holder, connection, owner, tenantCode, tenantId, publishSource, platformIdentity, identityId,
                retentionInvocation, closingReminderInvocation, depreciationReminderInvocation, externalVoucherParent,
                fixedOperation, null);
        }

        private NoticeInternalWriteScope(DataSource source, ConnectionHolder holder, Connection connection,
            Thread owner, String tenantCode, Long tenantId, NoticePublishSource publishSource,
            boolean platformIdentity, Long identityId,
            com.fms.notice.NoticeRetentionScheduler.TaskInvocation retentionInvocation,
            com.fms.notice.ClosingReminderScheduler.TaskInvocation closingReminderInvocation,
            com.fms.notice.DepreciationPendingReminderScheduler.TaskInvocation depreciationReminderInvocation,
            ExternalVoucherWriteScope externalVoucherParent, NoticeSqlOperation fixedOperation,
            com.fms.notice.NoticeDeliveryScheduler.TenantInvocation deliveryInvocation) {
            this(source,holder,connection,owner,tenantCode,tenantId,publishSource,platformIdentity,identityId,
                retentionInvocation,closingReminderInvocation,depreciationReminderInvocation,externalVoucherParent,
                fixedOperation,deliveryInvocation,null);
        }

        private NoticeInternalWriteScope(DataSource source, ConnectionHolder holder, Connection connection,
            Thread owner, String tenantCode, Long tenantId, NoticePublishSource publishSource,
            boolean platformIdentity, Long identityId,
            com.fms.notice.NoticeRetentionScheduler.TaskInvocation retentionInvocation,
            com.fms.notice.ClosingReminderScheduler.TaskInvocation closingReminderInvocation,
            com.fms.notice.DepreciationPendingReminderScheduler.TaskInvocation depreciationReminderInvocation,
            ExternalVoucherWriteScope externalVoucherParent, NoticeSqlOperation fixedOperation,
            com.fms.notice.NoticeDeliveryScheduler.TenantInvocation deliveryInvocation,
            com.fms.notice.NoticeDeliveryRecoveryService.PlatformRecoveryProof platformDeliveryProof) {
            this.source = source;
            this.holder = holder;
            this.connection = connection;
            this.owner = owner;
            this.tenantCode = tenantCode;
            this.tenantId = tenantId;
            this.publishSource = publishSource;
            this.platformIdentity = platformIdentity;
            this.identityId = identityId;
            this.retentionInvocation = retentionInvocation;
            if ((publishSource == NoticePublishSource.RETENTION) != (retentionInvocation != null)) {
                throw actionFailure();
            }
            if ((publishSource == NoticePublishSource.CLOSING_REMINDER) != (closingReminderInvocation != null)
                || (publishSource == NoticePublishSource.DEPRECIATION_PENDING)
                    != (depreciationReminderInvocation != null)
                || (externalVoucherParent != null && publishSource != NoticePublishSource.VOUCHER)
                || (fixedOperation != null && (fixedOperation != NoticeSqlOperation.CLOSING_PERIOD_SELECT
                    || publishSource != NoticePublishSource.CLOSING_REMINDER
                    || closingReminderInvocation == null || platformIdentity))) throw actionFailure();
            this.closingReminderInvocation = closingReminderInvocation;
            this.depreciationReminderInvocation = depreciationReminderInvocation;
            this.externalVoucherParent = externalVoucherParent;
            this.fixedOperation = fixedOperation;
            if ((publishSource == NoticePublishSource.DELIVERY_RECOVERY) != (deliveryInvocation != null || platformDeliveryProof != null)
                || deliveryInvocation != null && (platformIdentity || platformDeliveryProof != null)
                || platformDeliveryProof != null && !platformIdentity) throw actionFailure();
            this.deliveryInvocation = deliveryInvocation;
            this.platformDeliveryProof = platformDeliveryProof;
            requireBound();
        }

        public String getTenantCode() { requireBound(); return tenantCode; }
        public Long getTenantId() { requireBound(); return tenantId; }
        public NoticePublishSource getPublishSource() { requireBound(); return publishSource; }
        public boolean isPlatformIdentity() { requireBound(); return platformIdentity; }
        public boolean isRecipientTenantEnabled() { requireBound(); return recipientTenantEnabled; }
        public void requireFixedEventConnection(Connection expected) {
            requireBound();
            if (!isFixedEvent() || connection != expected || !recipientTenantEnabled) throw actionFailure();
        }
        private boolean isFixedEvent() {
            return crossAuthorizationNotice != null || wecomBindingReview != null || voucherNoticeProof != null
                || (closingReminderInvocation != null && fixedOperation == null) || depreciationReminderInvocation != null
                || initializationParent != null;
        }
        public void requireTenantInitializationCompleted(String operationId, long actorId) {
            requireBound();
            if (publishSource != NoticePublishSource.TENANT_INITIALIZATION || initializationParent == null
                || operationId == null || !operationId.equals(initializationOperationId)
                || actorId != initializationParent.actorId()) throw actionFailure();
            initializationParent.revalidate();
        }
        public String getTenantInitializationRequestKey() {
            requireBound();
            if (initializationParent == null || initializationRequestKey == null) throw actionFailure();
            initializationParent.revalidate();
            return initializationRequestKey;
        }
        public com.fms.voucher.VoucherService.VoucherNoticeProof getVoucherNoticeProof() {
            requireBound();
            if (voucherNoticeProof == null) throw actionFailure();
            return voucherNoticeProof;
        }
        public java.time.YearMonth getClosingReminderPeriod() {
            requireBound();
            if (closingReminderInvocation == null || fixedOperation != null) throw actionFailure();
            return java.time.YearMonth.of(closingReminderInvocation.year(), closingReminderInvocation.month());
        }
        public YearMonth getDepreciationReminderPeriod() {
            requireBound();
            if (depreciationReminderInvocation == null) throw actionFailure();
            return depreciationReminderInvocation.period();
        }
        public long getIdentityId() {
            requireBound();
            if (!platformIdentity || identityId == null || identityId <= 0) throw actionFailure();
            return identityId;
        }
        public String getNoticeTable() {
            requireClaimedSql();
            if (pendingOperation != NoticeSqlOperation.EVENT_LOOKUP
                && pendingOperation != NoticeSqlOperation.NOTICE_INSERT
                && pendingOperation != NoticeSqlOperation.RETENTION_SELECT
                && pendingOperation != NoticeSqlOperation.RETENTION_DELETE) throw actionFailure();
            if (platformIdentity) {
                if (publishSource != NoticePublishSource.PASSWORD_EXPIRATION
                    && publishSource != NoticePublishSource.RETENTION) throw actionFailure();
                return "platform_identity_notice";
            }
            return tenantCode.toLowerCase(Locale.ROOT) + "_notice";
        }
        public String getNoticePreferenceTable() {
            requireClaimedSql();
            if (pendingOperation != NoticeSqlOperation.PREFERENCE_LOOKUP) throw actionFailure();
            if (platformIdentity) {
                if (publishSource != NoticePublishSource.PASSWORD_EXPIRATION
                    && publishSource != NoticePublishSource.RETENTION) throw actionFailure();
                return "platform_identity_notice_preference";
            }
            return tenantCode.toLowerCase(Locale.ROOT) + "_notice_preference";
        }
        public String getNoticeChannelPreferenceTable() {
            requireClaimedSql();
            if(pendingOperation!=NoticeSqlOperation.PREFERENCE_LOOKUP)throw actionFailure();
            if(platformIdentity) {
                if(publishSource!=NoticePublishSource.PASSWORD_EXPIRATION && publishSource!=NoticePublishSource.DELIVERY_RECOVERY)throw actionFailure();
                return "platform_identity_notice_channel_preference";
            }
            return tenantCode.toLowerCase(Locale.ROOT)+"_notice_channel_preference";
        }
        public String getNoticeEventIntentTable() {
            requireClaimedSql();
            if (pendingOperation != NoticeSqlOperation.INTENT_LOOKUP
                && pendingOperation != NoticeSqlOperation.INTENT_INSERT
                && pendingOperation != NoticeSqlOperation.DELIVERY_METRICS
                && pendingOperation != NoticeSqlOperation.DELIVERY_CLAIM_SELECT
                && pendingOperation != NoticeSqlOperation.DELIVERY_PERIOD_SOURCE_SELECT
                && pendingOperation != NoticeSqlOperation.DELIVERY_PERMIT_ATTEMPT) throw actionFailure();
            if (platformIdentity) {
                if (publishSource != NoticePublishSource.PASSWORD_EXPIRATION) throw actionFailure();
                return "platform_identity_notice_event_intent";
            }
            return tenantCode.toLowerCase(Locale.ROOT) + "_notice_event_intent";
        }
        public String getNoticeRecipientReceiptTable() {
            requireClaimedSql();
            if (pendingOperation != NoticeSqlOperation.RECEIPT_LOOKUP
                && pendingOperation != NoticeSqlOperation.RECEIPT_INSERT
                && pendingOperation != NoticeSqlOperation.DELIVERY_TASK_INSERT
                && pendingOperation != NoticeSqlOperation.DELIVERY_CLAIM_SELECT
                && pendingOperation != NoticeSqlOperation.DELIVERY_PERIOD_SOURCE_SELECT
                && pendingOperation != NoticeSqlOperation.DELIVERY_PERMIT_ATTEMPT
                && pendingOperation != NoticeSqlOperation.DELIVERY_RECOVERY_SELECT
                && pendingOperation != NoticeSqlOperation.DELIVERY_RECOVER_CLAIMED
                && pendingOperation != NoticeSqlOperation.DELIVERY_MARK_UNKNOWN
                && pendingOperation != NoticeSqlOperation.DELIVERY_RECORD_RECOVERY) throw actionFailure();
            if (platformIdentity) {
                if (publishSource != NoticePublishSource.PASSWORD_EXPIRATION
                    && publishSource != NoticePublishSource.RETENTION
                    && publishSource != NoticePublishSource.DELIVERY_RECOVERY) throw actionFailure();
                return "platform_identity_notice_recipient_receipt";
            }
            return tenantCode.toLowerCase(Locale.ROOT) + "_notice_recipient_receipt";
        }
        public String getNoticeChannelTaskTable() {
            requireClaimedSql();
            if (pendingOperation != NoticeSqlOperation.DELIVERY_TASK_INSERT
                && pendingOperation != NoticeSqlOperation.DELIVERY_METRICS
                && pendingOperation != NoticeSqlOperation.DELIVERY_RECOVERY_SELECT
                && pendingOperation != NoticeSqlOperation.DELIVERY_RECOVER_CLAIMED
                && pendingOperation != NoticeSqlOperation.DELIVERY_MARK_UNKNOWN
                && pendingOperation != NoticeSqlOperation.DELIVERY_RECORD_RECOVERY
                && pendingOperation != NoticeSqlOperation.DELIVERY_CLAIM_SELECT
                && pendingOperation != NoticeSqlOperation.DELIVERY_ATTEMPT_INSERT
                && pendingOperation != NoticeSqlOperation.DELIVERY_CLAIM_UPDATE
                && pendingOperation != NoticeSqlOperation.DELIVERY_PERMIT_ATTEMPT
                && pendingOperation != NoticeSqlOperation.DELIVERY_PERMIT_TASK
                && pendingOperation != NoticeSqlOperation.DELIVERY_RESULT_TASK
                && pendingOperation != NoticeSqlOperation.DELIVERY_RESULT_ATTEMPT
                && pendingOperation != NoticeSqlOperation.DELIVERY_BLOCK_TASK) throw actionFailure();
            if(platformIdentity) {if(publishSource!=NoticePublishSource.DELIVERY_RECOVERY)throw actionFailure();return "platform_identity_notice_channel_task";}
            return tenantCode.toLowerCase(Locale.ROOT) + "_notice_channel_task";
        }
        public String getNoticeDeliveryAttemptTable() {
            requireClaimedSql();
            if (pendingOperation != NoticeSqlOperation.DELIVERY_RECOVER_CLAIMED
                && pendingOperation != NoticeSqlOperation.DELIVERY_RECORD_RECOVERY
                && pendingOperation != NoticeSqlOperation.DELIVERY_ATTEMPT_INSERT
                && pendingOperation != NoticeSqlOperation.DELIVERY_ATTEMPT_SELECT
                && pendingOperation != NoticeSqlOperation.DELIVERY_PERMIT_ATTEMPT
                && pendingOperation != NoticeSqlOperation.DELIVERY_PERMIT_TASK
                && pendingOperation != NoticeSqlOperation.DELIVERY_RESULT_ATTEMPT
                && pendingOperation != NoticeSqlOperation.DELIVERY_RESULT_TASK
                && pendingOperation != NoticeSqlOperation.DELIVERY_BLOCK_TASK) throw actionFailure();
            if(platformIdentity) {if(publishSource!=NoticePublishSource.DELIVERY_RECOVERY)throw actionFailure();return "platform_identity_notice_delivery_attempt";}
            return tenantCode.toLowerCase(Locale.ROOT) + "_notice_delivery_attempt";
        }
        public String getRecipientEmployeeTable() {
            requireClaimedSql();
            if (platformIdentity || (publishSource != NoticePublishSource.PASSWORD_EXPIRATION
                    && publishSource != NoticePublishSource.DELIVERY_RECOVERY && publishSource != NoticePublishSource.PERIOD_CLOSED
                    && publishSource != NoticePublishSource.PERIOD_CLOSE_FAILED && crossVoucherProof==null && !isFixedEvent())
                || pendingOperation != NoticeSqlOperation.RECIPIENT_WECOM_BINDING) throw actionFailure();
            return tenantCode.toLowerCase(Locale.ROOT) + "_employee";
        }
        public String getRecipientRoleTable() {
            requireClaimedSql();
            if(platformIdentity || pendingOperation!=NoticeSqlOperation.RECIPIENT_ROLE_LOOKUP
                    || !(publishSource==NoticePublishSource.PERIOD_CLOSED || publishSource==NoticePublishSource.PERIOD_CLOSE_FAILED
                        || publishSource==NoticePublishSource.DELIVERY_RECOVERY || crossVoucherProof!=null || isFixedEvent()))throw actionFailure();
            return tenantCode.toLowerCase(Locale.ROOT)+"_role";
        }
        public String getRecipientTable() {
            requireClaimedSql();
            if (platformIdentity || (pendingOperation != NoticeSqlOperation.RECIPIENT_SINGLE_LOOKUP
                && pendingOperation != NoticeSqlOperation.RECIPIENT_LIST
                && pendingOperation != NoticeSqlOperation.RECIPIENT_ROLE_LOOKUP
                && pendingOperation != NoticeSqlOperation.RECIPIENT_USERNAME_LOOKUP)) throw actionFailure();
            return tenantCode.toLowerCase(Locale.ROOT) + "_user";
        }
        public String getAccountingPeriodTable() {
            requireClaimedSql();
            if (platformIdentity || !(pendingOperation == NoticeSqlOperation.CLOSING_PERIOD_SELECT
                    && publishSource == NoticePublishSource.CLOSING_REMINDER
                || (pendingOperation == NoticeSqlOperation.DELIVERY_PERIOD_SOURCE_SELECT
                    || pendingOperation == NoticeSqlOperation.DELIVERY_VOUCHER_SOURCE_SELECT)
                    && publishSource == NoticePublishSource.DELIVERY_RECOVERY)) throw actionFailure();
            return tenantCode.toLowerCase(Locale.ROOT) + "_accounting_period";
        }
        public String getPeriodCloseCommandTable() {
            requireClaimedSql();
            if(platformIdentity || pendingOperation!=NoticeSqlOperation.DELIVERY_PERIOD_SOURCE_SELECT
                    || publishSource!=NoticePublishSource.DELIVERY_RECOVERY)throw actionFailure();
            return tenantCode.toLowerCase(Locale.ROOT)+"_accounting_period_close_command";
        }
        public String getDeliveryAgedAssetTable() {
            requireClaimedSql();
            if (platformIdentity || pendingOperation != NoticeSqlOperation.DELIVERY_PERIOD_SOURCE_SELECT
                || publishSource != NoticePublishSource.DELIVERY_RECOVERY) throw actionFailure();
            return tenantCode.toLowerCase(Locale.ROOT) + "_fixed_asset";
        }
        public String getDeliveryVoucherSourceTable() {
            requireClaimedSql();
            if(platformIdentity || pendingOperation!=NoticeSqlOperation.DELIVERY_VOUCHER_SOURCE_SELECT
                    || publishSource!=NoticePublishSource.DELIVERY_RECOVERY)throw actionFailure();
            return tenantCode.toLowerCase(Locale.ROOT)+"_voucher";
        }
        public String getDeliveryVoucherEnabledPeriodTable() {
            requireClaimedSql();
            if (platformIdentity || pendingOperation != NoticeSqlOperation.DELIVERY_VOUCHER_SOURCE_SELECT
                || publishSource != NoticePublishSource.DELIVERY_RECOVERY) throw actionFailure();
            return tenantCode.toLowerCase(Locale.ROOT) + "_accounting_period_enabled";
        }
        public String getDeliveryWecomBindingReviewTable() {
            requireClaimedSql();
            if (platformIdentity || pendingOperation != NoticeSqlOperation.DELIVERY_FIXED_EVENT_SOURCE_SELECT
                || publishSource != NoticePublishSource.DELIVERY_RECOVERY) throw actionFailure();
            return tenantCode.toLowerCase(Locale.ROOT) + "_wecom_binding_review";
        }
        public String getTenantInitializationConfigTable() {
            requireClaimedSql();
            if (platformIdentity || pendingOperation != NoticeSqlOperation.DELIVERY_FIXED_EVENT_SOURCE_SELECT
                || publishSource != NoticePublishSource.DELIVERY_RECOVERY) throw actionFailure();
            return tenantCode.toLowerCase(Locale.ROOT) + "_tenant_config";
        }
        public void beforeSql(NoticeSqlOperation operation) {
            try {
                requireBound();
                if (beforeSql || claimed || !allows(operation)) throw actionFailure();
                pendingOperation = operation;
                beforeSql = true;
            } catch (RuntimeException | Error failure) {
                close();
                throw failure;
            }
        }
        public void afterSql() {
            if (!beforeSql || !claimed || pendingOperation == null) {
                close();
                throw actionFailure();
            }
            try {
                requireBound();
                if (!allows(pendingOperation)) throw actionFailure();
            } catch (RuntimeException | Error failure) {
                close();
                throw failure;
            } finally {
                beforeSql = false;
                claimed = false;
                pendingOperation = null;
            }
        }
        public <T> T executeSql(NoticeSqlOperation operation, java.util.function.Supplier<T> sql) {
            if (sql == null) throw actionFailure();
            beforeSql(operation);
            Throwable failure = null;
            try {
                return sql.get();
            } catch (RuntimeException | Error thrown) {
                failure = thrown;
                throw thrown;
            } finally {
                if (beforeSql) cleanup(this::afterSql, failure);
            }
        }
        public static NoticeInternalWriteScope requireForSql(NoticeInternalWriteScope scope) {
            if (scope == null) throw actionFailure();
            scope.requireBound();
            return scope;
        }
        public static NoticeInternalWriteScope requireForSql(NoticeInternalWriteScope scope,
            NoticeSqlOperation operation) {
            if (scope == null) throw actionFailure();
            scope.claim(operation);
            return scope;
        }
        private void claim(NoticeSqlOperation operation) {
            requireBound();
            if (!beforeSql || claimed || operation == null || operation != pendingOperation || !allows(operation)) {
                close();
                throw actionFailure();
            }
            claimed = true;
        }
        private void requireClaimedSql() {
            requireBound();
            if (!beforeSql || !claimed || pendingOperation == null) throw actionFailure();
        }
        private boolean allows(NoticeSqlOperation operation) {
            if (operation == null) return false;
            if (fixedOperation != null && operation != fixedOperation) return false;
            if (publishSource == NoticePublishSource.DELIVERY_RECOVERY) {
                if(platformIdentity) return operation == NoticeSqlOperation.DELIVERY_RECOVERY_SELECT
                    || operation == NoticeSqlOperation.DELIVERY_RECOVER_CLAIMED
                    || operation == NoticeSqlOperation.DELIVERY_MARK_UNKNOWN
                    || operation == NoticeSqlOperation.DELIVERY_RECORD_RECOVERY;
                if (deliveryInvocation.isResultObservation()) {
                    return operation == NoticeSqlOperation.DELIVERY_RESULT_ATTEMPT
                        || operation == NoticeSqlOperation.DELIVERY_RESULT_TASK;
                }
                return operation == NoticeSqlOperation.DELIVERY_RECOVERY_SELECT
                    || operation == NoticeSqlOperation.DELIVERY_METRICS
                    || operation == NoticeSqlOperation.DELIVERY_RECOVER_CLAIMED
                    || operation == NoticeSqlOperation.DELIVERY_MARK_UNKNOWN
                    || operation == NoticeSqlOperation.DELIVERY_RECORD_RECOVERY
                    || operation == NoticeSqlOperation.DELIVERY_CLAIM_SELECT
                    || operation == NoticeSqlOperation.DELIVERY_ATTEMPT_INSERT
                    || operation == NoticeSqlOperation.DELIVERY_ATTEMPT_SELECT
                    || operation == NoticeSqlOperation.DELIVERY_CLAIM_UPDATE
                    || operation == NoticeSqlOperation.DELIVERY_PERMIT_ATTEMPT
                    || operation == NoticeSqlOperation.DELIVERY_PERMIT_TASK
                    || operation == NoticeSqlOperation.DELIVERY_BLOCK_TASK
                    || operation == NoticeSqlOperation.PREFERENCE_LOOKUP
                    || operation == NoticeSqlOperation.RECIPIENT_SINGLE_LOOKUP
                    || operation == NoticeSqlOperation.RECIPIENT_WECOM_BINDING
                    || operation == NoticeSqlOperation.RECIPIENT_ROLE_LOOKUP
                    || operation == NoticeSqlOperation.DELIVERY_PERIOD_SOURCE_SELECT || operation == NoticeSqlOperation.DELIVERY_VOUCHER_SOURCE_SELECT
                    || operation == NoticeSqlOperation.DELIVERY_FIXED_EVENT_SOURCE_SELECT;
            }
            if (publishSource == NoticePublishSource.RETENTION) {
                return operation == NoticeSqlOperation.RETENTION_SELECT
                    || operation == NoticeSqlOperation.RETENTION_DELETE
                    || operation == NoticeSqlOperation.EVENT_LOOKUP
                    || operation == NoticeSqlOperation.RECEIPT_LOOKUP;
            }
            if (operation == NoticeSqlOperation.RETENTION_SELECT || operation == NoticeSqlOperation.RETENTION_DELETE) {
                return false;
            }
            if (operation == NoticeSqlOperation.CLOSING_PERIOD_SELECT) {
                return publishSource == NoticePublishSource.CLOSING_REMINDER && !platformIdentity;
            }
            if (operation == NoticeSqlOperation.RECIPIENT_WECOM_BINDING
                || operation == NoticeSqlOperation.DELIVERY_TASK_INSERT) {
                return !platformIdentity && (publishSource == NoticePublishSource.PASSWORD_EXPIRATION
                    || publishSource==NoticePublishSource.PERIOD_CLOSED || publishSource==NoticePublishSource.PERIOD_CLOSE_FAILED || crossVoucherProof!=null || isFixedEvent());
            }
            if (operation == NoticeSqlOperation.RECIPIENT_SINGLE_LOOKUP
                || operation == NoticeSqlOperation.RECIPIENT_LIST
                || operation == NoticeSqlOperation.RECIPIENT_USERNAME_LOOKUP) return !platformIdentity;
            if(operation==NoticeSqlOperation.RECIPIENT_ROLE_LOOKUP)
                return !platformIdentity && (publishSource==NoticePublishSource.PERIOD_CLOSED || publishSource==NoticePublishSource.PERIOD_CLOSE_FAILED || crossVoucherProof!=null || isFixedEvent());
            if (operation == NoticeSqlOperation.RECEIPT_LOOKUP) {
                return !platformIdentity || publishSource == NoticePublishSource.PASSWORD_EXPIRATION;
            }
            if (operation == NoticeSqlOperation.INTENT_LOOKUP || operation == NoticeSqlOperation.INTENT_INSERT
                || operation == NoticeSqlOperation.RECEIPT_INSERT) {
                return publishSource == NoticePublishSource.PASSWORD_EXPIRATION
                    || !platformIdentity && (publishSource==NoticePublishSource.PERIOD_CLOSED || publishSource==NoticePublishSource.PERIOD_CLOSE_FAILED || crossVoucherProof!=null || isFixedEvent());
            }
            if (platformIdentity && publishSource != NoticePublishSource.PASSWORD_EXPIRATION) return false;
            return operation == NoticeSqlOperation.EVENT_LOOKUP || operation == NoticeSqlOperation.NOTICE_INSERT
                || operation == NoticeSqlOperation.PREFERENCE_LOOKUP;
        }
        private void requireBound() {
            if (!active || Thread.currentThread() != owner) throw new TenantLifecycleFenceException("通知来源范围已失效");
            ConnectionHolder current = requireWritableTransaction(source);
            if (current != holder || current.getConnection() != connection) {
                throw new TenantLifecycleFenceException("通知来源范围不属于当前主事务连接");
            }
            if (crossAuthorizationNotice != null) crossAuthorizationNotice.requireCurrentTransaction();
            if (wecomBindingReview != null) wecomBindingReview.requireCurrent(connection);
            if (publishSource == NoticePublishSource.RETENTION) {
                retentionInvocation.requireCurrentTransaction(source, holder, connection);
            }
            if (deliveryInvocation != null) {
                deliveryInvocation.requireCurrentInvocation();
                if (!tenantCode.equals(deliveryInvocation.tenantCode())
                    || tenantId.longValue() != deliveryInvocation.tenantId()) throw actionFailure();
            }
            if (platformDeliveryProof != null) {
                platformDeliveryProof.requireCurrentTransaction(source,holder,connection);
                if(!platformIdentity || identityId==null || identityId.longValue()!=platformDeliveryProof.identityId())throw actionFailure();
            }
            if (closingReminderInvocation != null) {
                closingReminderInvocation.requireCurrentInvocation();
                if (!tenantCode.equals(closingReminderInvocation.tenantCode())
                    || tenantId.longValue() != closingReminderInvocation.tenantId()) throw actionFailure();
            }
            if (depreciationReminderInvocation != null) {
                depreciationReminderInvocation.requireCurrentInvocation();
                if (!tenantCode.equals(depreciationReminderInvocation.tenantCode())
                    || tenantId.longValue() != depreciationReminderInvocation.tenantId()) throw actionFailure();
            }
            if (voucherNoticeProof != null) {
                var intent = voucherNoticeProof.noticeIntent();
                boolean boundOrigin = intent.parentRoute != null
                    ? intent.parentRoute.holder == holder && intent.parentRoute.connection == connection
                    : intent.parentExternalScope != null && intent.parentExternalScope == externalVoucherParent;
                if (platformIdentity || publishSource != NoticePublishSource.VOUCHER || !boundOrigin
                    || !tenantId.equals(intent.getTenantId()) || !tenantCode.equals(intent.getTenantCode())) throw actionFailure();
            }
            if(crossVoucherProof!=null) {
                crossVoucherProof.requireCurrent();var origin=crossVoucherProof.scope();
                if(platformIdentity || publishSource!=NoticePublishSource.VOUCHER || origin.route.binding.holder!=holder
                        || origin.route.binding.connection!=connection || origin.getTenantId()!=tenantId
                        || !tenantCode.equals(origin.getTenantCode()))throw actionFailure();
            }
            if (externalVoucherParent != null) {
                externalVoucherParent.checkCurrentAction();
                if (!tenantCode.equals(externalVoucherParent.getTenantCode())) throw actionFailure();
            }
        }
        private static void cleanup(Runnable action, Throwable failure) {
            try {
                action.run();
            } catch (RuntimeException | Error cleanupFailure) {
                if (failure == null) throw cleanupFailure;
                if (failure != cleanupFailure) failure.addSuppressed(cleanupFailure);
            }
        }
        @Override public void close() {
            active = false;
            beforeSql = false;
            claimed = false;
            pendingOperation = null;
        }
    }

    /** 固定企业审计表的追加能力；不增加业务动作权限。 */
    public static final class BusinessAuditAppendScope implements AutoCloseable {
        private final BusinessWriteRoute writeRoute;
        private final Route route;
        private final Thread owner = Thread.currentThread();
        private volatile boolean active = true;
        private boolean beforeSql;
        private boolean claimed;
        private AuditSourceColumns sourceColumns;
        private boolean identityLocked;

        private BusinessAuditAppendScope(BusinessWriteRoute route) {
            this.writeRoute = route;
            this.route = route.route;
        }

        private BusinessAuditAppendScope(Route sharedRoute) {
            this.writeRoute = null;
            this.route = sharedRoute;
        }

        public Long getTenantId() { requireBound(); return route.tenantId; }
        public String getTenantCode() { requireBound(); return route.tenantCode; }
        public String getAuditEventTable() {
            requireClaimedSql();
            return route.table("audit_event");
        }
        public String getAuditIdentityGuardTable() {
            requireClaimedSql();
            return route.table("audit_identity_guard");
        }
        public void bindPeriodCloseResult(com.fms.period.AccountingPeriodCloseCoordinator.ResultProof proof) {
            requireSourceBindingReady();
            if (proof == null || proof.sourceScope().core.writeRoute != writeRoute) throw actionFailure();
            sourceColumns = AuditSourceColumns.forTenant(proof.claimAuditSource(), route.tenantId);
        }
        public void bindReportEvent(com.fms.report.FinancialReportService.ReportEventAuditProof proof) {
            requireSourceBindingReady();
            if (proof == null) throw actionFailure();
            sourceColumns = AuditSourceColumns.forTenant(proof.claimAuditSource(writeRoute), route.tenantId);
        }
        public void bindThemeChange(TenantThemeService.ChangeProof proof) {
            requireSourceBindingReady();
            if (proof == null || writeRoute == null) throw actionFailure();
            sourceColumns = AuditSourceColumns.forTenant(proof.claim(writeRoute), route.tenantId);
        }
        public void bindMappingTemplateChange(
            com.fms.businessvoucher.BusinessVoucherTemplateService.TemplateChangeAuditProof proof) {
            requireSourceBindingReady();
            if (proof == null || proof.sourceScope().action != proof.requiredAction()
                || proof.sourceScope().core.scheduledScope != null || proof.sourceScope().core.writeRoute != writeRoute) {
                throw actionFailure();
            }
            sourceColumns = AuditSourceColumns.forTenant(proof.claimAuditSource(), route.tenantId);
        }
        public void bindVoucherSummaryCreated(com.fms.voucher.VoucherService.SummaryCreatedAuditProof proof) {
            requireSourceBindingReady();
            if (proof == null || proof.sourceScope().action != VoucherBusinessAction.VOUCHER_CREATE
                || proof.sourceScope().core.scheduledScope != null || proof.sourceScope().core.writeRoute != writeRoute) {
                throw actionFailure();
            }
            sourceColumns = AuditSourceColumns.forTenant(proof.claimAuditSource(), route.tenantId);
        }
        public void bindFundTransactionChange(com.fms.fund.FundService.TransactionAuditProof proof) {
            requireSourceBindingReady();
            if (proof == null || proof.sourceScope().core.scheduledScope != null
                || proof.sourceScope().core.writeRoute != writeRoute
                || (!proof.isCreated() && proof.sourceScope().action != FundBusinessAction.FLOW_MANAGE)) throw actionFailure();
            switch (proof.sourceScope().action) {
                case FLOW_MANAGE, FLOW_IMPORT, ROUTE_TRANSACTION ->
                    sourceColumns = AuditSourceColumns.forTenant(proof.claimAuditSource(), route.tenantId);
                default -> throw actionFailure();
            }
        }
        public void bindFundAccountChange(com.fms.fund.FundService.AccountAuditProof proof) {
            requireSourceBindingReady();
            if (proof == null || proof.sourceScope().action != FundBusinessAction.ACCOUNT_MANAGE
                || proof.sourceScope().core.scheduledScope != null || proof.sourceScope().core.writeRoute != writeRoute) {
                throw actionFailure();
            }
            sourceColumns = AuditSourceColumns.forTenant(proof.claimAuditSource(), route.tenantId);
        }
        public void bindFundSettlementCreated(com.fms.fund.FundService.SettlementCreatedAuditProof proof) {
            requireSourceBindingReady();
            if (proof == null || proof.sourceScope().action != FundBusinessAction.SETTLEMENT_MANAGE
                || proof.sourceScope().core.scheduledScope != null || proof.sourceScope().core.writeRoute != writeRoute) {
                throw actionFailure();
            }
            sourceColumns = AuditSourceColumns.forTenant(proof.claimAuditSource(), route.tenantId);
        }
        public void bindFundRuleVersion(com.fms.fund.FundVoucherAutomationService.RuleVersionAuditProof proof) {
            requireSourceBindingReady();
            if (proof == null || proof.sourceScope().action != FundBusinessAction.RULE_MANAGE
                || proof.sourceScope().core.scheduledScope != null || proof.sourceScope().core.writeRoute != writeRoute) {
                throw actionFailure();
            }
            sourceColumns = AuditSourceColumns.forTenant(proof.claimAuditSource(), route.tenantId);
        }
        public void bindFundManualTask(com.fms.fund.FundVoucherAutomationService.ManualTaskAuditProof proof) {
            requireSourceBindingReady();
            if (proof == null || proof.sourceScope().action != FundBusinessAction.AUTO_VOUCHER_EXECUTE
                || proof.sourceScope().core.scheduledScope != null || proof.sourceScope().core.writeRoute != writeRoute) {
                throw actionFailure();
            }
            sourceColumns = AuditSourceColumns.forTenant(proof.claimAuditSource(), route.tenantId);
        }
        public void bindSubjectYearEvent(com.fms.subject.AccountingSubjectService.SubjectYearEventAuditProof proof) {
            requireSourceBindingReady();
            if (proof == null || proof.sourceScope().core.writeRoute != writeRoute
                || (proof.sourceScope().action != SubjectVersionManageAction.ENABLE
                    && proof.sourceScope().action != SubjectVersionManageAction.DISABLE)) throw actionFailure();
            sourceColumns = AuditSourceColumns.forTenant(proof.claimAuditSource(), route.tenantId);
        }
        public void bindSubjectContentChange(com.fms.subject.AccountingSubjectService.SubjectContentAuditProof proof) {
            requireSourceBindingReady();
            if (proof == null || proof.sourceScope().core.writeRoute != writeRoute) throw actionFailure();
            sourceColumns = AuditSourceColumns.forTenant(proof.claimAuditSource(), route.tenantId);
        }
        public void bindAuxiliaryRecord(com.fms.auxiliary.AuxiliaryService.RecordAuditProof proof) {
            requireSourceBindingReady();
            if (proof == null) throw actionFailure();
            sourceColumns = AuditSourceColumns.forTenant(proof.claimAuditSource(writeRoute), route.tenantId);
        }
        public void bindAuxiliaryRuleChange(com.fms.auxiliary.AuxiliaryService.RuleChangeAuditProof proof) {
            requireSourceBindingReady();
            if (proof == null) throw actionFailure();
            sourceColumns = AuditSourceColumns.forTenant(proof.claimAuditSource(writeRoute), route.tenantId);
        }
        public void bindAuxiliaryRuleOperation(com.fms.auxiliary.AuxiliaryRuleOperationReceipts.Append proof) {
            requireSourceBindingReady();
            if (proof == null) throw actionFailure();
            sourceColumns = AuditSourceColumns.forTenant(proof.claimAuditSource(writeRoute), route.tenantId);
        }
        public void bindAssetCategoryStatus(AssetCategoryStatusReceipts.Append proof) {
            requireSourceBindingReady();
            if (proof == null) throw actionFailure();
            sourceColumns = AuditSourceColumns.forTenant(proof.claimAuditSource(writeRoute), route.tenantId);
        }

        public void bindAssetLabelOperation(com.fms.asset.AssetLabelOperationReceipts.Append proof) {
            requireSourceBindingReady();
            if (proof == null) throw actionFailure();
            sourceColumns = AuditSourceColumns.forTenant(proof.claimAuditSource(writeRoute), route.tenantId);
        }

        public void bindExternalSystemOperation(com.fms.external.ExternalSystemOperationReceipts.Append proof) {
            requireSourceBindingReady();
            if (proof == null) throw actionFailure();
            sourceColumns = AuditSourceColumns.forTenant(proof.claimAuditSource(writeRoute), route.tenantId);
        }

        public void bindVoucherSelectedExport(VoucherSelectedExportReceipts.Append proof) {
            requireSourceBindingReady();
            if (proof == null) throw actionFailure();
            sourceColumns = AuditSourceColumns.forTenant(proof.claimAuditSource(writeRoute), route.tenantId);
        }
        public void bindAssetCardChange(com.fms.asset.FixedAssetService.CardAuditProof proof) {
            requireSourceBindingReady();
            if (proof == null) throw actionFailure();
            AssetBusinessScope scope = proof.sourceScope();
            boolean allowed = scope.writeAction == AssetBusinessAction.ASSET_MANAGE
                || (scope.writeAction == AssetBusinessAction.ASSET_IMPORT && proof.isCreation());
            if (!allowed || scope.core.scheduledScope != null || scope.core.writeRoute != writeRoute) {
                throw actionFailure();
            }
            sourceColumns = AuditSourceColumns.forTenant(proof.claimAuditSource(), route.tenantId);
        }
        public void bindAssetCategoryChange(com.fms.asset.AssetCategoryService.CategoryAuditProof proof) {
            requireSourceBindingReady();
            if (proof == null || proof.sourceScope().writeAction != AssetBusinessAction.CATEGORY_MANAGE
                || proof.sourceScope().core.scheduledScope != null || proof.sourceScope().core.writeRoute != writeRoute) {
                throw actionFailure();
            }
            sourceColumns = AuditSourceColumns.forTenant(proof.claimAuditSource(), route.tenantId);
        }
        public void bindAssetAttachmentChange(com.fms.asset.FixedAssetAttachmentService.AttachmentAuditProof proof) {
            requireSourceBindingReady();
            if (proof == null || proof.sourceScope().writeAction != AssetBusinessAction.ATTACHMENT_MANAGE
                || proof.sourceScope().core.scheduledScope != null || proof.sourceScope().core.writeRoute != writeRoute) {
                throw actionFailure();
            }
            sourceColumns = AuditSourceColumns.forTenant(proof.claimAuditSource(), route.tenantId);
        }
        public void bindAssetDisposalCreated(com.fms.asset.AssetDisposalService.DisposalCreatedAuditProof proof) {
            requireSourceBindingReady();
            if (proof == null || proof.sourceScope().writeAction != AssetBusinessAction.DISPOSAL
                || proof.sourceScope().core.scheduledScope != null || proof.sourceScope().core.writeRoute != writeRoute) {
                throw actionFailure();
            }
            sourceColumns = AuditSourceColumns.forTenant(proof.claimAuditSource(), route.tenantId);
        }
        public void bindAssetInventoryCreated(com.fms.asset.AssetInventoryService.InventoryCreatedAuditProof proof) {
            requireSourceBindingReady();
            if (proof == null || proof.sourceScope().writeAction != AssetBusinessAction.INVENTORY_MANAGE
                || proof.sourceScope().core.scheduledScope != null || proof.sourceScope().core.writeRoute != writeRoute) {
                throw actionFailure();
            }
            sourceColumns = AuditSourceColumns.forTenant(proof.claimAuditSource(), route.tenantId);
        }
        public void bindAssetInventoryVoucher(com.fms.asset.AssetInventoryService.DifferenceVoucherAuditProof proof) {
            requireSourceBindingReady();
            if (proof == null || proof.sourceScope().writeAction != AssetBusinessAction.INVENTORY_VOUCHER
                || proof.sourceScope().core.scheduledScope != null || proof.sourceScope().core.writeRoute != writeRoute) {
                throw actionFailure();
            }
            sourceColumns = AuditSourceColumns.forTenant(proof.claimAuditSource(), route.tenantId);
        }
        public void bindAssetPostingVoucher(com.fms.asset.FixedAssetPostingService.PostingVoucherAuditProof proof) {
            requireSourceBindingReady();
            if (proof == null || proof.sourceScope().writeAction != AssetBusinessAction.POSTING_CONFIRM
                || proof.sourceScope().core.scheduledScope != null || proof.sourceScope().core.writeRoute != writeRoute) {
                throw actionFailure();
            }
            sourceColumns = AuditSourceColumns.forTenant(proof.claimAuditSource(), route.tenantId);
        }
        public void bindFundVoucherCreated(com.fms.fund.FundVoucherPostingService.VoucherCreatedAuditProof proof) {
            requireSourceBindingReady();
            if (proof == null || proof.sourceScope().action != FundBusinessAction.VOUCHER_CONFIRM
                || proof.sourceScope().core.scheduledScope != null || proof.sourceScope().core.writeRoute != writeRoute) {
                throw actionFailure();
            }
            sourceColumns = AuditSourceColumns.forTenant(proof.claimAuditSource(), route.tenantId);
        }

        public void bindAssetPostingSync(com.fms.asset.FixedAssetPostingService.PostingSyncAuditProof proof) {
            requireSourceBindingReady();
            if (proof == null || proof.sourceScope().writeAction != AssetBusinessAction.POSTING_SYNC
                || proof.sourceScope().core.scheduledScope != null || proof.sourceScope().core.writeRoute != writeRoute) {
                throw actionFailure();
            }
            sourceColumns = AuditSourceColumns.forTenant(proof.claimAuditSource(), route.tenantId);
        }

        public void bindFundVoucherLinkChange(com.fms.fund.FundVoucherPostingService.VoucherLinkAuditProof proof) {
            requireSourceBindingReady();
            if (proof == null || proof.sourceScope().action != proof.requiredAction()
                || proof.sourceScope().core.scheduledScope != null || proof.sourceScope().core.writeRoute != writeRoute) {
                throw actionFailure();
            }
            sourceColumns = AuditSourceColumns.forTenant(proof.claimAuditSource(), route.tenantId);
        }
        public void bindDepreciationSuccess(com.fms.asset.AssetDepreciationPostingService.DepreciationAuditProof proof) {
            requireSourceBindingReady();
            if (proof == null || proof.sourceScope().core.scheduledScope != null
                || proof.sourceScope().core.writeRoute != writeRoute) throw actionFailure();
            sourceColumns = AuditSourceColumns.forTenant(proof.claimAuditSource(), route.tenantId);
        }
        public void bindBankReconciliation(com.fms.fund.BankReconciliationService.BankAuditProof proof) {
            requireSourceBindingReady();
            if (proof == null || !proof.allowsSourceAction(proof.sourceScope().action)
                || proof.sourceScope().core.scheduledScope != null || proof.sourceScope().core.writeRoute != writeRoute) {
                throw actionFailure();
            }
            sourceColumns = AuditSourceColumns.forTenant(proof.claimAuditSource(), route.tenantId);
        }
        private void requireSourceBindingReady() {
            requireBound();
            if (writeRoute == null || beforeSql || claimed || sourceColumns != null) throw actionFailure();
        }
        public AuditSourceColumns getSourceColumns() {
            requireClaimedSql();
            return sourceColumns == null ? AuditSourceColumns.forTenant(null, route.tenantId) : sourceColumns;
        }
        public AuditSourceColumns beginIdentityComparison() {
            requireBound();
            if (beforeSql || claimed || sourceColumns == null || identityLocked) throw actionFailure();
            identityLocked = true;
            return sourceColumns;
        }
        void requireArchiveComparison(AuditSourceColumns expected) {
            requireBound();
            if (beforeSql || claimed || !identityLocked || sourceColumns == null || sourceColumns != expected) throw actionFailure();
        }
        public String getAuditArchiveIndexTable() {
            requireClaimedSql();
            if (!identityLocked) throw actionFailure();
            return route.table("audit_archive_index");
        }
        public void requireAuditSession(org.mybatis.spring.SqlSessionTemplate sessions) {
            requireBound();
            requireBoundAuditSession(sessions, route.binding.source, route.binding.connection);
        }
        public void beforeSql() {
            requireBound();
            if (beforeSql || claimed) throw actionFailure();
            beforeSql = true;
        }
        public void afterSql() {
            requireClaimedSql();
            claimed = false;
            beforeSql = false;
        }
        private void requireBound() {
            if (!active || Thread.currentThread() != owner) throw actionFailure();
            if (writeRoute != null) writeRoute.requireAccountingHomeWrite();
            else route.requireBinding();
        }
        private void requireClaimedSql() {
            requireBound();
            if (!beforeSql || !claimed) throw actionFailure();
        }
        @Override public void close() { active = false; }
        public static BusinessAuditAppendScope requireForSql(BusinessAuditAppendScope scope) {
            if (scope == null) throw actionFailure();
            scope.requireBound();
            if (!scope.beforeSql || scope.claimed) throw actionFailure();
            scope.claimed = true;
            return scope;
        }
        public static BusinessAuditAppendScope requireForIdentityComparisonSql(BusinessAuditAppendScope scope) {
            BusinessAuditAppendScope checked = requireForSql(scope);
            if (!checked.identityLocked || checked.sourceColumns == null) throw actionFailure();
            return checked;
        }
    }

    /** 只允许回滚后新事务向原企业固定审计表追加一条失败事实。 */
    public static final class FailureAuditAppendScope implements AutoCloseable {
        private final Route route;
        private final Thread owner = Thread.currentThread();
        private volatile boolean active = true;
        private boolean beforeSql;
        private boolean claimed;

        private FailureAuditAppendScope(Route route) { this.route = route; }

        public Long getTenantId() { requireBound(); return route.tenantId; }
        public String getTenantCode() { requireBound(); return route.tenantCode; }
        public String getAuditEventTable() {
            requireClaimedSql();
            return route.table("audit_event");
        }
        public String getAuditIdentityGuardTable() {
            requireClaimedSql();
            return route.table("audit_identity_guard");
        }
        public void requireAuditSession(org.mybatis.spring.SqlSessionTemplate sessions) {
            requireBound();
            requireBoundAuditSession(sessions, route.binding.source, route.binding.connection);
        }
        public void beforeSql() {
            requireBound();
            if (beforeSql || claimed) throw actionFailure();
            beforeSql = true;
        }
        public void afterSql() {
            requireClaimedSql();
            claimed = false;
            beforeSql = false;
        }
        private void requireBound() {
            if (!active || Thread.currentThread() != owner) throw actionFailure();
            route.requireBinding();
            requireWritableTransaction(route.binding.source);
        }
        private void requireClaimedSql() {
            requireBound();
            if (!beforeSql || !claimed) throw actionFailure();
        }
        @Override public void close() {
            active = false;
            route.binding.close();
        }
        public static FailureAuditAppendScope requireForSql(FailureAuditAppendScope scope) {
            if (scope == null) throw actionFailure();
            scope.requireBound();
            if (!scope.beforeSql || scope.claimed) throw actionFailure();
            scope.claimed = true;
            return scope;
        }
    }

    /** 跨企业期间表专用于已核实的原账簿/报表/凭证操作。 */
    public static final class CrossTenantPeriodReadScope implements AutoCloseable {
        private final Route route;
        private final CrossTenantPeriodPurpose purpose;
        private final Thread owner = Thread.currentThread();
        private volatile boolean active = true;
        private CrossTenantPeriodReadScope(Route route, CrossTenantPeriodPurpose purpose) {
            this.route = route;
            this.purpose = purpose;
        }
        public String getTenantCode() { require(); return route.getTenantCode(); }
        public String getAccountingPeriodTable() { require(); return route.crossPeriodTable(purpose, "accounting_period"); }
        public String getAccountingPeriodRuleTable() { require(); return route.crossPeriodTable(purpose, "accounting_period_rule"); }
        public String getAccountingPeriodEnabledTable() { require(); return route.crossPeriodTable(purpose, "accounting_period_enabled"); }
        private void require() {
            if (!active || Thread.currentThread() != owner) throw actionFailure();
            route.crossPeriodTable(purpose, "accounting_period");
        }
        @Override public void close() { active = false; }
        public static CrossTenantPeriodReadScope requireForSql(CrossTenantPeriodReadScope scope) {
            if (scope == null) throw actionFailure();
            scope.require();
            return scope;
        }
    }

    /** 仅供13已核的07待复核目标；期间与关联只开放本次状态变更所需固定表。 */
    public static final class CrossTenantVoucherWriteScope implements AutoCloseable {
        private final Route route;
        private final DataSource source;
        private final com.fms.audit.CrossTenantBusinessReadAuditService.Proof proof;
        private final Thread owner = Thread.currentThread();
        private final org.springframework.security.core.context.SecurityContext securityContext = SecurityContextHolder.getContext();
        private final java.util.concurrent.atomic.AtomicReference<ActionPhase> phase =
            new java.util.concurrent.atomic.AtomicReference<>(ActionPhase.IDLE);
        private Set<BusinessTableAccess> claimedAccess = Set.of();
        private com.fms.voucher.VoucherService.CrossVoucherTargetProof target;
        private boolean active = true;
        private final CrossVoucherWriteCompletion completion = new CrossVoucherWriteCompletion();

        private CrossTenantVoucherWriteScope(Route route, DataSource source,
                com.fms.audit.CrossTenantBusinessReadAuditService.Proof proof) {
            this.route = route; this.source = source; this.proof = proof;
            requireCurrent();
            TransactionSynchronizationManager.registerSynchronization(completion);
        }

        public void requireCurrent() {
            if (!active || owner != Thread.currentThread() || phase.get() == ActionPhase.CLOSED
                || SecurityContextHolder.getContext() != securityContext || route.binding.source != source
                || !route.principal.isCrossTenant()) throw actionFailure();
            route.requireBinding();
            proof.requireVoucherReviewWriteSource();
        }
        public void requireSession(org.mybatis.spring.SqlSessionTemplate sessions) {
            requireCurrent();
            requireBoundAuditSession(sessions, source, route.binding.connection);
        }
        public boolean isFor(com.fms.audit.CrossTenantBusinessReadAuditService.Proof candidate) {
            requireCurrent(); return proof == candidate;
        }
        public CrossTenantVoucherWriteScope requireVoucherQuery(long voucherId, boolean lockPending) {
            requireCurrent();
            if (voucherId <= 0 || target == null && !lockPending
                || target != null && target.voucherId() != voucherId) throw actionFailure();
            return this;
        }
        public void bindLockedTarget(com.fms.voucher.VoucherService.CrossVoucherTargetProof candidate) {
            requireCurrent();
            if (phase.get() != ActionPhase.IDLE || target != null || candidate == null || !candidate.isFor(this)) {
                throw actionFailure();
            }
            target = candidate;
        }
        private com.fms.voucher.VoucherService.CrossVoucherTargetProof target() {
            requireCurrent();
            if (target == null || !target.isFor(this)) throw actionFailure();
            return target;
        }
        public long getTenantId() { requireCurrent(); return route.tenantId; }
        public String getTenantCode() { requireCurrent(); return route.tenantCode; }
        public long getVoucherId() { return target().voucherId(); }
        public int getYear() { return target().year(); }
        public int getMonth() { return target().month(); }
        public int getSubmissionVersion() { return target().submissionVersion(); }
        public boolean isReturnAction() { requireCurrent(); return proof.isVoucherReviewReturn(); }
        public long getActorUserId() { requireCurrent(); return proof.voucherWriteActorUserId(); }
        public String getActorUsername() { requireCurrent(); return proof.voucherWriteActorUsername(); }
        public String getActorHomeTenantCode() { requireCurrent(); return proof.voucherWriteHomeTenantCode(); }
        public String getTable(BusinessTableAccess access) {
            requireCurrent();
            if (phase.get() != ActionPhase.CLAIMED || access == null || !claimedAccess.contains(access)) throw actionFailure();
            return route.table(access.logicalTable());
        }
        public void beforeSql() {
            if (!phase.compareAndSet(ActionPhase.IDLE, ActionPhase.CHECKING)) throw actionFailure();
            try { requireCurrent(); if (!phase.compareAndSet(ActionPhase.CHECKING, ActionPhase.READY)) throw actionFailure(); }
            catch (RuntimeException | Error failure) { close(); throw failure; }
        }
        public void afterSql() {
            if (!phase.compareAndSet(ActionPhase.CLAIMED, ActionPhase.CHECKING)) throw actionFailure();
            try { requireCurrent(); claimedAccess = Set.of();
                if (!phase.compareAndSet(ActionPhase.CHECKING, ActionPhase.IDLE)) throw actionFailure(); }
            catch (RuntimeException | Error failure) { close(); throw failure; }
        }
        private void claim(BusinessTableAccess... access) {
            requireCurrent();
            if (phase.get() != ActionPhase.READY || access == null || access.length == 0) throw actionFailure();
            var exact = new java.util.HashSet<BusinessTableAccess>();
            var voucherRead = BusinessTableAccess.select("voucher");
            var numberRead = BusinessTableAccess.select("business_number_reservation");
            for (var item : access) {
                if (item == null || !exact.add(item)) throw actionFailure();
                boolean select = item.operation() == BusinessSqlOperation.SELECT
                    && Set.of("voucher", "accounting_period", "accounting_period_enabled", "business_voucher_link",
                        "business_number_reservation")
                        .contains(item.logicalTable());
                boolean update = item.operation() == BusinessSqlOperation.UPDATE
                    && Set.of("voucher", "business_voucher_link").contains(item.logicalTable());
                if (!select && !update || target == null && !voucherRead.equals(item) && !numberRead.equals(item)) {
                    throw actionFailure();
                }
            }
            if (exact.contains(numberRead) && !exact.equals(Set.of(voucherRead, numberRead))) throw actionFailure();
            claimedAccess = Set.copyOf(exact);
            if (!phase.compareAndSet(ActionPhase.READY, ActionPhase.CLAIMED)) throw actionFailure();
        }
        public void complete(com.fms.voucher.VoucherService.CrossVoucherReviewWriteIntent intent) {
            requireCurrent();
            if (phase.get() != ActionPhase.IDLE || target == null || intent == null
                || !intent.matches(proof, proof.isVoucherReviewReturn())
                || intent.targetVoucherId() != target.voucherId() || completion.complete) throw actionFailure();
            completion.complete = true;
        }
        @Override public void close() {
            active = false; phase.set(ActionPhase.CLOSED); claimedAccess = Set.of(); route.binding.close();
        }
        public static CrossTenantVoucherWriteScope requireForSql(CrossTenantVoucherWriteScope scope,
                BusinessTableAccess... access) {
            if (scope == null) throw actionFailure();
            scope.claim(access); return scope;
        }
        private static final class CrossVoucherWriteCompletion implements TransactionSynchronization {
            private boolean complete;
            @Override public void beforeCommit(boolean readOnly) {
                if (readOnly || !complete) throw new IllegalStateException("跨企凭证写入及成功审计事实未闭合");
            }
        }
    }

    /** 仅对原13复核写事务签发，不允许转换为本企或外部凭证能力。 */
    public CrossTenantVoucherWriteScope currentCrossTenantVoucherReviewWrite(
            com.fms.audit.CrossTenantBusinessReadAuditService.Proof proof) {
        if (proof == null) throw actionFailure();
        proof.requireVoucherReviewWriteSource();
        String tenantCode = proof.voucherWriteTargetTenantCode();
        long tenantId = proof.voucherWriteTargetTenantId();
        RouteBinding binding = openBinding();
        try {
            if (!binding.principal.isCrossTenant() || !tenantCode.equals(binding.principal.tenantCode())) throw actionFailure();
            return new CrossTenantVoucherWriteScope(new Route(tenantCode, tenantId, binding, true), source, proof);
        } catch (RuntimeException | Error failure) { binding.close(); throw failure; }
    }
    /** 跨企业凭证只读专用能力；固定四表且仅SELECT，不授予凭证写入或模板读取。 */
    public static final class CrossTenantVoucherReadScope implements AutoCloseable {
        private static final Set<String> TABLES = Set.of(
            "voucher", "voucher_entry", "voucher_entry_auxiliary", "voucher_entry_source_line");
        private final Route route;
        private final DataSource source;
        private final CrossTenantAuthorizationService crossAccess;
        private final String applicationPermission;
        private final boolean reviewOnly;
        private final com.fms.audit.CrossTenantBusinessReadAuditService.Proof voucherProof;
        private final Thread owner = Thread.currentThread();
        private final org.springframework.security.core.context.SecurityContext securityContext =
            SecurityContextHolder.getContext();
        private volatile boolean active = true;
        private final java.util.concurrent.atomic.AtomicReference<ActionPhase> phase =
            new java.util.concurrent.atomic.AtomicReference<>(ActionPhase.IDLE);
        private Set<BusinessTableAccess> claimedAccess = Set.of();

        private CrossTenantVoucherReadScope(Route route, DataSource source,
            CrossTenantAuthorizationService crossAccess, String applicationPermission, boolean reviewOnly) {
            this.route = route;
            this.source = source;
            this.crossAccess = crossAccess;
            this.applicationPermission = applicationPermission;
            this.reviewOnly = reviewOnly;
            this.voucherProof = null;
        }

        private CrossTenantVoucherReadScope(Route route, DataSource source,
            com.fms.audit.CrossTenantBusinessReadAuditService.Proof voucherProof) {
            this.route = route;
            this.source = source;
            this.crossAccess = null;
            this.applicationPermission = null;
            this.reviewOnly = true;
            this.voucherProof = java.util.Objects.requireNonNull(voucherProof);
        }

        public boolean isForVoucherReview(com.fms.audit.CrossTenantBusinessReadAuditService.Proof proof) {
            requireAuthorized();
            return voucherProof != null && voucherProof == proof;
        }

        public String getTenantCode() { requireAuthorized(); return route.tenantCode; }
        public boolean isReviewOnly() { requireAuthorized(); return reviewOnly; }
        public String getTable(BusinessTableAccess access) {
            requireAuthorized();
            if (phase.get() != ActionPhase.CLAIMED || access == null || !claimedAccess.contains(access)
                || access.operation() != BusinessSqlOperation.SELECT || !TABLES.contains(access.logicalTable())) {
                throw fail();
            }
            return route.table(access.logicalTable());
        }

        public void checkCurrentAction() {
            if (!phase.compareAndSet(ActionPhase.IDLE, ActionPhase.CHECKING)) throw fail();
            try {
                requireAuthorized();
                if (!phase.compareAndSet(ActionPhase.CHECKING, ActionPhase.IDLE)) throw fail();
            } catch (RuntimeException | Error failure) {
                close();
                throw failure;
            }
        }

        public void beforeSql() {
            if (!phase.compareAndSet(ActionPhase.IDLE, ActionPhase.CHECKING)) throw fail();
            try {
                requireAuthorized();
                if (!phase.compareAndSet(ActionPhase.CHECKING, ActionPhase.READY)) throw fail();
            } catch (RuntimeException | Error failure) {
                close();
                throw failure;
            }
        }

        public void afterSql() {
            if (!phase.compareAndSet(ActionPhase.CLAIMED, ActionPhase.CHECKING)) throw fail();
            try {
                requireAuthorized();
                claimedAccess = Set.of();
                if (!phase.compareAndSet(ActionPhase.CHECKING, ActionPhase.IDLE)) throw fail();
            } catch (RuntimeException | Error failure) {
                close();
                throw failure;
            }
        }

        private void claim(BusinessTableAccess... access) {
            requireAuthorized();
            if (phase.get() != ActionPhase.READY || access == null || access.length == 0) throw fail();
            var exact = new java.util.HashSet<BusinessTableAccess>();
            for (BusinessTableAccess item : access) {
                if (item == null || item.operation() != BusinessSqlOperation.SELECT
                    || !TABLES.contains(item.logicalTable()) || !exact.add(item)) throw fail();
            }
            claimedAccess = Set.copyOf(exact);
            if (!phase.compareAndSet(ActionPhase.READY, ActionPhase.CLAIMED)) throw fail();
        }

        private void requireAuthorized() {
            requireBinding();
            if (voucherProof != null) {
                voucherProof.requireVoucherReviewSource();
                return;
            }
            JwtUserPrincipal principal = route.principal;
            if (!principal.permissions().contains(applicationPermission)
                || !route.crossApplicationPermissions.contains(applicationPermission)) throw fail();
            try {
                if (!crossAccess.hasEffectiveAssignment(principal.crossAuthorizationId(), principal.userId(),
                        route.tenantCode, principal.homeTenantCode())
                    || !crossAccess.hasEffectiveApplicationPermission(route.tenantCode, principal.homeTenantCode(),
                        principal.userId(), applicationPermission)) throw fail();
                requireBinding();
            } catch (RuntimeException | Error failure) {
                close();
                if (failure instanceof TenantLifecycleFenceException fence) throw fence;
                if (failure instanceof Error error) throw error;
                throw actionFailure();
            }
        }

        private void requireBinding() {
            if (!active || phase.get() == ActionPhase.CLOSED || Thread.currentThread() != owner) throw fail();
            try {
                if (route == null || source == null || crossAccess == null && voucherProof == null || route.binding.source != source
                    || SecurityContextHolder.getContext() != securityContext
                    || !route.businessRoute || route.principal != route.binding.principal
                    || !route.principal.isCrossTenant() || !route.binding.holder.isSynchronizedWithTransaction()) {
                    throw fail();
                }
                route.requireBinding();
            } catch (RuntimeException | Error failure) {
                close();
                if (failure instanceof TenantLifecycleFenceException fence) throw fence;
                if (failure instanceof Error error) throw error;
                throw actionFailure();
            }
        }

        private TenantLifecycleFenceException fail() {
            close();
            return actionFailure();
        }

        @Override public void close() {
            active = false;
            phase.set(ActionPhase.CLOSED);
            claimedAccess = Set.of();
            if (voucherProof != null) route.binding.close();
        }

        public static CrossTenantVoucherReadScope requireForSql(
            CrossTenantVoucherReadScope scope, BusinessTableAccess... access) {
            if (scope == null) throw actionFailure();
            scope.claim(access);
            return scope;
        }
    }

    public Route currentView() {
        return currentBusinessView(false);
    }

    /** 13实际包/双边/模块及07复核范围均已核后，只签本次待复核固定表读取。 */
    public CrossTenantVoucherReadScope currentCrossTenantVoucherReviewRead(
        com.fms.audit.CrossTenantBusinessReadAuditService.Proof proof) {
        if (proof == null) throw actionFailure();
        proof.requireVoucherReviewSource();
        String tenantCode = proof.getVoucherTargetTenantCode();
        long tenantId = proof.getVoucherTargetTenantId();
        RouteBinding binding = openBinding();
        try {
            if (!binding.principal.isCrossTenant() || !tenantCode.equals(binding.principal.tenantCode())) throw actionFailure();
            var route = new Route(tenantCode, tenantId, binding, true);
            var scope = new CrossTenantVoucherReadScope(route, source, proof);
            scope.checkCurrentAction();
            return scope;
        } catch (RuntimeException | Error failure) {
            binding.close();
            throw failure;
        }
    }
    /** 待复核凭证只读能力由可信会话权限推导，不接受调用方选择读取模式。 */
    public CrossTenantVoucherReadScope currentCrossTenantVoucherRead(Route route) {
        if (route == null) throw actionFailure();
        route.requireBinding();
        JwtUserPrincipal principal = route.principal;
        if (!route.businessRoute || !principal.isCrossTenant() || route.binding.source != source
            || route.principal != route.binding.principal) throw actionFailure();
        boolean reviewOnly = principal.permissions().contains("voucher:review");
        String applicationPermission = reviewOnly ? "voucher:review" : "voucher:view";
        if (!principal.permissions().contains(applicationPermission)
            || !route.crossApplicationPermissions.contains(applicationPermission)
            || !crossAccess.hasEffectiveAssignment(principal.crossAuthorizationId(), principal.userId(),
                route.tenantCode, principal.homeTenantCode())
            || !crossAccess.hasEffectiveApplicationPermission(route.tenantCode, principal.homeTenantCode(),
                principal.userId(), applicationPermission)) throw actionFailure();
        route.requireBinding();
        var scope = new CrossTenantVoucherReadScope(route, source, crossAccess, applicationPermission, reviewOnly);
        try {
            scope.checkCurrentAction();
            return scope;
        } catch (RuntimeException | Error failure) {
            scope.close();
            throw failure;
        }
    }

    /** 期间读取只嵌入已核实的跨企业账簿、报表或凭证用途。 */
    public CrossTenantPeriodReadScope currentCrossTenantPeriodRead(Route route, CrossTenantPeriodPurpose purpose) {
        if (route == null || purpose == null) throw actionFailure();
        route.requireBinding();
        JwtUserPrincipal principal = route.principal;
        if (!route.businessRoute || !principal.isCrossTenant()
            || !route.crossApplicationPermissions.contains(purpose.applicationPermission)
            || !crossAccess.hasEffectiveAssignment(principal.crossAuthorizationId(), principal.userId(),
                route.tenantCode, principal.homeTenantCode())
            || !crossAccess.hasEffectiveApplicationPermission(route.tenantCode, principal.homeTenantCode(),
                principal.userId(), purpose.applicationPermission)) throw actionFailure();
        route.requireBinding();
        return new CrossTenantPeriodReadScope(route, purpose);
    }

    private Route currentBusinessView(boolean exclusive) {
        RouteBinding binding = openBinding();
        JwtUserPrincipal principal = binding.principal;
        if (!principal.isCrossTenant() && !principal.tenantCode().equals(principal.homeTenantCode())) {
            throw new TenantLifecycleFenceException("普通视图与归属企业不一致");
        }
        requireBusinessMember(binding);
        if (principal.isCrossTenant()) {
            if (exclusive) {
                crossLocks.lockPairForWrite(principal.homeTenantCode(), principal.tenantCode());
            } else {
                crossLocks.lockPairForRead(principal.homeTenantCode(), principal.tenantCode());
            }
            TenantDirectoryRow home = checkedDirectory(principal.homeTenantCode(), binding);
            TenantDirectoryRow current = checkedDirectory(principal.tenantCode(), binding);
            requireBusinessMember(binding);
            requireEnabled(home); requireEnabled(current);
            if (home.getId().equals(current.getId()) || principal.permissions().isEmpty()
                || !crossAccess.hasEffectiveAssignment(principal.crossAuthorizationId(), principal.userId(),
                    current.getTenantCode(), home.getTenantCode())
                || !principal.permissions().stream().allMatch(permission ->
                    crossAccess.hasEffectiveApplicationPermission(current.getTenantCode(), home.getTenantCode(),
                        principal.userId(), permission))) {
                throw new TenantLifecycleFenceException("跨企业授权已失效或权限已收回");
            }
            return new Route(current.getTenantCode(), current.getId(), binding, true, java.util.Set.copyOf(principal.permissions()));
        }
        TenantDirectoryRow current = exclusive
            ? checkedLockedDirectory(principal.tenantCode(), fences.lockForUpdate(principal.tenantCode()), binding)
            : lockAndCheck(principal.tenantCode(), binding);
        requireBusinessMember(binding);
        requireEnabled(current);
        return new Route(current.getTenantCode(), current.getId(), binding, true);
    }

    public Route forManagementRead(String tenantCode) {
        RouteBinding binding = openBinding();
        managementAccess.requireDetail(tenantCode);
        TenantDirectoryRow row = lockAndCheck(tenantCode, binding);
        managementAccess.requireDetail(tenantCode);
        return new Route(row.getTenantCode(), row.getId(), binding, false);
    }

    private RouteBinding openBinding() {
        ConnectionHolder holder = requireTransaction(source);
        Connection connection = holder.getConnection();
        Thread owner = Thread.currentThread();
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()
            || !(authentication.getPrincipal() instanceof JwtUserPrincipal principal)) {
            throw new TenantLifecycleFenceException("未取得可信企业身份");
        }
        TenantCodeValidator.requireValid(principal.tenantCode());
        TenantCodeValidator.requireValid(principal.homeTenantCode());
        // 锁前登记原标记，不能在锁后用新同步集合补发另一份事务证明。
        RouteBinding binding = new RouteBinding(source, holder, connection, owner, principal);
        TransactionSynchronizationManager.registerSynchronization(binding);
        binding.requireBinding();
        return binding;
    }

    private ExternalAccountingBinding openExternalAccountingBinding(ExternalApiPrincipal principal) {
        if (principal == null || principal.credentialId() <= 0 || !principal.allowQuery()
            || principal.tenantCode() == null || "system".equalsIgnoreCase(principal.tenantCode())) throw actionFailure();
        try {
            TenantCodeValidator.requireValid(principal.tenantCode());
        } catch (IllegalArgumentException invalid) {
            throw actionFailure();
        }
        var context = SecurityContextHolder.getContext();
        var authentication = context.getAuthentication();
        if (authentication == null || !authentication.isAuthenticated() || authentication.getPrincipal() != principal) {
            throw actionFailure();
        }
        ConnectionHolder holder = requireTransaction(source);
        Connection connection = holder.getConnection();
        ExternalAccountingBinding binding = new ExternalAccountingBinding(
            source, holder, connection, Thread.currentThread(), principal, context);
        try {
            TransactionSynchronizationManager.registerSynchronization(binding);
            binding.requireBinding();
            TenantLifecycleFenceState locked = fences.lockForShare(principal.tenantCode());
            binding.requireBinding();
            TenantDirectoryRow row = directory.findDirectory(principal.tenantCode());
            binding.requireBinding();
            if (row == null) throw actionFailure();
            row.requireConsistent();
            if (!row.getTenantCode().equalsIgnoreCase(principal.tenantCode())
                || locked == null || locked.status() == null || locked.tenantId() != row.getId()
                || !row.getTenantCode().equals(locked.tenantCode())
                || !row.getFenceKey().equals(locked.fenceKey()) || !row.getStatus().equals(locked.status().name())) {
                throw actionFailure();
            }
            requireEnabled(row);
            binding.requireBinding();
            return binding;
        } catch (RuntimeException | Error failure) {
            binding.close();
            throw failure;
        }
    }

    private ExternalApiPrincipal currentExternalDocumentPrincipal(VoucherReadTarget target, String requiredScope) {
        var context = SecurityContextHolder.getContext();
        var authentication = context.getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()
            || !(authentication.getPrincipal() instanceof ExternalApiPrincipal principal)
            || principal.credentialId() <= 0
            || principal.tenantCode() == null || !principal.tenantCode().equalsIgnoreCase(target.tenantCode())
            || !hasExternalCredentialScope(principal, requiredScope)) throw actionFailure();
        return principal;
    }

    /** 外部单据凭证读取沿用原身份、事务和企业生命周期绑定，但只检查对应单据用途scope。 */
    private ExternalAccountingBinding openExternalDocumentVoucherReadBinding(
        ExternalApiPrincipal principal, String requiredScope) {
        if (principal == null || principal.credentialId() <= 0 || principal.tenantCode() == null
            || "system".equalsIgnoreCase(principal.tenantCode())
            || !hasExternalCredentialScope(principal, requiredScope)) throw actionFailure();
        try {
            TenantCodeValidator.requireValid(principal.tenantCode());
        } catch (IllegalArgumentException invalid) {
            throw actionFailure();
        }
        var context = SecurityContextHolder.getContext();
        var authentication = context.getAuthentication();
        if (authentication == null || !authentication.isAuthenticated() || authentication.getPrincipal() != principal) {
            throw actionFailure();
        }
        ConnectionHolder holder = requireTransaction(source);
        Connection connection = holder.getConnection();
        ExternalAccountingBinding binding = new ExternalAccountingBinding(
            source, holder, connection, Thread.currentThread(), principal, context);
        try {
            TransactionSynchronizationManager.registerSynchronization(binding);
            binding.requireBinding();
            TenantLifecycleFenceState locked = fences.lockForShare(principal.tenantCode());
            binding.requireBinding();
            TenantDirectoryRow row = directory.findDirectory(principal.tenantCode());
            binding.requireBinding();
            if (row == null) throw actionFailure();
            row.requireConsistent();
            if (!row.getTenantCode().equalsIgnoreCase(principal.tenantCode())
                || locked == null || locked.status() == null || locked.tenantId() != row.getId()
                || !row.getTenantCode().equals(locked.tenantCode())
                || !row.getFenceKey().equals(locked.fenceKey()) || !row.getStatus().equals(locked.status().name())) {
                throw actionFailure();
            }
            requireEnabled(row);
            binding.requireBinding();
            return binding;
        } catch (RuntimeException | Error failure) {
            binding.close();
            throw failure;
        }
    }

    private static boolean hasExternalCredentialScope(ExternalApiPrincipal principal, String scopeName) {
        if (principal == null || scopeName == null || principal.scopes() == null) return false;
        for (Object value : principal.scopes().toArray()) {
            if (value instanceof Enum<?> scope && scopeName.equals(scope.name())) return true;
        }
        return false;
    }

    // 本路由的企业身份只取归属企业公共成员；范围一致的平台身份沿原路径，企业读取失败不回退。
    private void requireBusinessMember(RouteBinding binding) {
        binding.requireBinding();
        JwtUserPrincipal principal = binding.principal;
        if (!principal.isCrossTenant() && "system".equalsIgnoreCase(principal.homeTenantCode())
            && principal.homeTenantCode().equals(principal.tenantCode())) {
            managementAccess.requireCurrentPlatformIdentity();
        } else {
            try {
                currentMembers.requireCurrentHomeMember();
            } catch (CurrentTenantMemberReader.MembershipRevokedException revoked) {
                // 原路由证明损坏时，不能用成员撤销掩盖事务或身份故障。
                binding.requireBinding();
                throw new BusinessException(401, "登录已失效，请重新登录", HttpStatus.UNAUTHORIZED);
            }
        }
        binding.requireBinding();
    }

    /** 等待生命周期锁期间用户可能被移除；取得锁后再按 RC 当前读核验。 */
    private TenantDirectoryRow lockAndCheck(String tenantCode, RouteBinding binding) {
        TenantCodeValidator.requireValid(tenantCode);
        binding.requireBinding();
        TenantLifecycleFenceState locked = fences.lockForShare(tenantCode);
        return checkedLockedDirectory(tenantCode, locked, binding);
    }

    private TenantDirectoryRow checkedLockedDirectory(String tenantCode, TenantLifecycleFenceState locked, RouteBinding binding) {
        TenantDirectoryRow row = checkedDirectory(tenantCode, binding);
        if (locked == null || locked.status() == null || locked.tenantId() != row.getId()
            || !row.getTenantCode().equals(locked.tenantCode())
            || !row.getFenceKey().equals(locked.fenceKey()) || !row.getStatus().equals(locked.status().name())) {
            throw new TenantLifecycleFenceException("锁定企业身份与公共目录不一致");
        }
        return row;
    }

    private TenantDirectoryRow checkedDirectory(String tenantCode, RouteBinding binding) {
        binding.requireBinding();
        TenantDirectoryRow row = directory.findDirectory(tenantCode);
        binding.requireBinding();
        if (row == null) throw new TenantLifecycleFenceException("公共企业目录缺失");
        row.requireConsistent();
        if (!row.getTenantCode().equalsIgnoreCase(tenantCode)) throw new TenantLifecycleFenceException("公共目录返回了其他企业");
        return row;
    }

    private void requireEnabled(TenantDirectoryRow row) {
        if (!"enabled".equals(row.getStatus())) throw new InactiveBusinessTenant();
    }

    static final class InactiveBusinessTenant extends TenantLifecycleFenceException {
        private InactiveBusinessTenant() { super("企业已禁用"); }
    }

    private static ConnectionHolder requireTransaction(DataSource source) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
            || !TransactionSynchronizationManager.isSynchronizationActive()
            || !(TransactionSynchronizationManager.getResource(source) instanceof ConnectionHolder holder)) {
            throw new TenantLifecycleFenceException("企业表路由必须绑定当前主事务");
        }
        // 业务调用可能早已读取用户或目录；RR 旧快照不能用于锁后的权限重读。
        try {
            Connection connection = holder.getConnection();
            if (connection.getAutoCommit() || connection.getTransactionIsolation() != Connection.TRANSACTION_READ_COMMITTED) {
                throw new TenantLifecycleFenceException("企业表路由要求主连接 READ_COMMITTED 事务");
            }
        } catch (SQLException failure) { throw new TenantLifecycleFenceException("主事务连接状态无法核实"); }
        return holder;
    }

    private static void requireBoundAuditSession(org.mybatis.spring.SqlSessionTemplate sessions,
        DataSource expectedSource, Connection expectedConnection) {
        if (sessions == null || sessions.getExecutorType() != org.apache.ibatis.session.ExecutorType.SIMPLE) {
            throw actionFailure();
        }
        var environment = sessions.getSqlSessionFactory().getConfiguration().getEnvironment();
        if (environment == null || environment.getDataSource() != expectedSource
            || !(environment.getTransactionFactory() instanceof org.mybatis.spring.transaction.SpringManagedTransactionFactory)
            || sessions.getConnection() != expectedConnection) throw actionFailure();
    }

    private static Connection auditTargetConnection(Connection connection) {
        Connection target = org.springframework.jdbc.datasource.DataSourceUtils.getTargetConnection(connection);
        if (target == null) throw actionFailure();
        return target;
    }

    private static ConnectionHolder requireWritableTransaction(DataSource source) {
        ConnectionHolder holder = requireTransaction(source);
        if (TransactionSynchronizationManager.isCurrentTransactionReadOnly()) {
            throw new TenantLifecycleFenceException("企业业务路由要求可写主事务");
        }
        try {
            if (holder.getConnection().isReadOnly()) {
                throw new TenantLifecycleFenceException("企业业务路由要求可写主连接");
            }
        } catch (SQLException failure) {
            throw new TenantLifecycleFenceException("主事务连接的可写状态无法核实");
        }
        return holder;
    }

    private static final class RouteBinding implements TransactionSynchronization {
        private final DataSource source;
        private final ConnectionHolder holder;
        private final Connection connection;
        private final Thread owner;
        private final JwtUserPrincipal principal;
        private volatile boolean active = true;

        private RouteBinding(DataSource source, ConnectionHolder holder, Connection connection,
            Thread owner, JwtUserPrincipal principal) {
            this.source = source;
            this.holder = holder;
            this.connection = connection;
            this.owner = owner;
            this.principal = principal;
        }

        private void close() { active = false; }

        @Override public void suspend() { active = false; }
        @Override public void afterCompletion(int status) { active = false; }

        private void requireBinding() {
            if (Thread.currentThread() != owner) {
                throw new TenantLifecycleFenceException("企业路由能力不属于当前线程");
            }
            ConnectionHolder current = requireTransaction(source);
            var authentication = SecurityContextHolder.getContext().getAuthentication();
            if (!active || current != holder || current.getConnection() != connection
                || authentication == null || !authentication.isAuthenticated()
                || authentication.getPrincipal() != principal
                || TransactionSynchronizationManager.getSynchronizations().stream().noneMatch(item -> item == this)) {
                throw new TenantLifecycleFenceException("企业路由能力已失效或不属于当前事务和身份");
            }
        }
    }

    private static final class ExternalAccountingBinding implements TransactionSynchronization {
        private final DataSource source;
        private final ConnectionHolder holder;
        private final Connection connection;
        private final Thread owner;
        private final ExternalApiPrincipal principal;
        private final org.springframework.security.core.context.SecurityContext securityContext;
        private volatile boolean active = true;

        private ExternalAccountingBinding(DataSource source, ConnectionHolder holder, Connection connection,
            Thread owner, ExternalApiPrincipal principal,
            org.springframework.security.core.context.SecurityContext securityContext) {
            this.source = source;
            this.holder = holder;
            this.connection = connection;
            this.owner = owner;
            this.principal = principal;
            this.securityContext = securityContext;
        }

        private void close() { active = false; }
        @Override public void suspend() { active = false; }
        @Override public void afterCompletion(int status) { active = false; }

        private void requireBinding() {
            if (Thread.currentThread() != owner) throw actionFailure();
            ConnectionHolder current = requireTransaction(source);
            var context = SecurityContextHolder.getContext();
            var authentication = context.getAuthentication();
            if (!active || current != holder || current.getConnection() != connection
                || context != securityContext || authentication == null || !authentication.isAuthenticated()
                || authentication.getPrincipal() != principal
                || TransactionSynchronizationManager.getSynchronizations().stream().noneMatch(item -> item == this)) {
                throw actionFailure();
            }
        }
    }

    /** 不开放原始表名参数；仅固定表名可由此能力取得。 */
    public static final class Route {
        private final String tenantCode;
        private final Long tenantId;
        private final JwtUserPrincipal principal;
        private final boolean businessRoute;
        private final RouteBinding binding;
        private final java.util.Set<String> crossApplicationPermissions;
        private Route(String tenantCode, Long tenantId, RouteBinding binding, boolean businessRoute) {
            this(tenantCode, tenantId, binding, businessRoute, java.util.Set.of());
        }
        private Route(String tenantCode, Long tenantId, RouteBinding binding, boolean businessRoute,
            java.util.Set<String> crossApplicationPermissions) {
            if (tenantId == null || tenantId <= 0) throw actionFailure();
            this.tenantCode = tenantCode;
            this.tenantId = tenantId;
            this.principal = binding.principal;
            this.businessRoute = businessRoute;
            this.binding = binding;
            this.crossApplicationPermissions = java.util.Set.copyOf(crossApplicationPermissions);
            requireBinding();
        }
        public String getTenantCode() { requireBinding(); return tenantCode; }
        public long auxiliaryTemplateArchiveTenantId() {
            requireBinding();
            if (!businessRoute || principal.isCrossTenant() || !tenantCode.equals(principal.homeTenantCode())
                || !tenantCode.equals(principal.tenantCode()) || !principal.permissions().contains("auxiliary_rule_template:apply")) {
                throw actionFailure();
            }
            return tenantId;
        }
        public void requireCurrentTransactionConnection(DataSource candidateSource, Connection candidateConnection) {
            requireBinding();
            if (!businessRoute || principal.isCrossTenant() || binding.source != candidateSource
                || auditTargetConnection(binding.connection) != candidateConnection) {
                throw new TenantLifecycleFenceException("业务读取不属于当前企业主事务连接");
            }
        }
        public String getConfigTable() { return table("tenant_config"); }
        public String getAccountingPeriodTable() { return periodTable("accounting_period"); }
        public String getAccountingPeriodRuleTable() { return periodTable("accounting_period_rule"); }
        public String getAccountingPeriodEnabledTable() { return periodTable("accounting_period_enabled"); }
        public String getAccountingSubjectTable() { return subjectReadTable("accounting_subject"); }
        public String getAccountingSubjectVersionTable() { return subjectVersionReadTable("accounting_subject_version"); }
        public String getAccountingSubjectYearVersionTable() { return subjectVersionReadTable("accounting_subject_year_version"); }
        public String getAccountingSubjectYearEventTable() { return subjectVersionReadTable("accounting_subject_year_event"); }
        public String getAuxiliaryTypeTable() { return auxiliaryTypeReadTable(); }
        /** 仅向持明确版本细权的本企业普通身份提供历史版本读表能力。 */
        public String getEnterpriseReportTemplateVersionTable() {
            requireBinding();
            if (!businessRoute || principal.isCrossTenant() || "system".equalsIgnoreCase(tenantCode)
                || !principal.permissions().contains("report:template_version_view")) {
                throw new TenantLifecycleFenceException("当前身份无企业报表模板版本读取权限");
            }
            return table("report_template_version");
        }
        /** 仅向持打印查看细权的本企业普通身份提供打印模板读表能力。 */
        public String getEnterprisePrintTemplateTable() {
            requireBinding();
            if (!businessRoute || principal.isCrossTenant() || "system".equalsIgnoreCase(tenantCode)
                || !principal.permissions().contains("print_template:view")) {
                throw new TenantLifecycleFenceException("当前身份无企业打印模板读取权限");
            }
            return table("print_template");
        }
        public String getNoticeTable() { requirePersonalNoticeRoute(); return table("notice"); }
        public String getNoticePreferenceTable() { requirePersonalNoticeRoute(); return table("notice_preference"); }
        public String getNoticeChannelPreferenceTable() { requirePersonalNoticeRoute(); return table("notice_channel_preference"); }
        public long getNoticeUserId() { requirePersonalNoticeRoute(); return principal.userId(); }
        private void requirePersonalNoticeRoute() {
            requireBinding();
            if (!businessRoute) {
                throw new TenantLifecycleFenceException("管理详情路由不授予本人通知读取能力");
            }
        }
        private String periodTable(String logicalName) {
            requireBinding();
            if (!businessRoute || principal.isCrossTenant() || !principal.permissions().contains("period:view")) {
                throw new TenantLifecycleFenceException("当前身份无会计期间读取权限");
            }
            return table(logicalName);
        }
        private String crossPeriodTable(CrossTenantPeriodPurpose purpose, String logicalName) {
            requireBinding();
            if (!businessRoute || !principal.isCrossTenant() || purpose == null
                || !crossApplicationPermissions.contains(purpose.applicationPermission)
                || !java.util.Set.of("accounting_period", "accounting_period_rule", "accounting_period_enabled")
                    .contains(logicalName)) throw actionFailure();
            return table(logicalName);
        }
        private String subjectReadTable(String logicalName) {
            requireBinding();
            if (!businessRoute || !principal.permissions().contains("subject:view")) {
                throw new TenantLifecycleFenceException("当前身份无会计科目读取权限");
            }
            return table(logicalName);
        }
        private String auxiliaryTypeReadTable() {
            requireBinding();
            if (!businessRoute || !principal.permissions().contains("auxiliary:view")) {
                throw new TenantLifecycleFenceException("当前身份无辅助维度读取权限");
            }
            return table("auxiliary_type");
        }
        private String subjectVersionReadTable(String logicalName) {
            requireBinding();
            if (!businessRoute || !principal.permissions().contains("subject:version_view")) {
                throw new TenantLifecycleFenceException("当前身份无科目版本读取权限");
            }
            return table(logicalName);
        }
        private String table(String logicalName) { requireBinding(); return tenantCode.toLowerCase(Locale.ROOT) + "_" + logicalName; }
        private void requireAccountingHomeRead() {
            requireBinding();
            if (!businessRoute || principal.isCrossTenant() || "system".equalsIgnoreCase(tenantCode)
                || !tenantCode.equals(principal.homeTenantCode())) throw actionFailure();
        }
        private void requireBinding() {
            binding.requireBinding();
        }
    }
}
