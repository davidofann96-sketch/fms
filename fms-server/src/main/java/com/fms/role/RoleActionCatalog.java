package com.fms.role;

import com.fms.fund.FundAccountFieldCatalog;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 02消费的已确认企业动作登记；平台专用动作和未知码不在企业可配置目录。 */
public final class RoleActionCatalog {
    public static final String TENANT_THEME_EDIT = "tenant:theme_edit";

    record Action(String code, String owner, String domain, boolean configurable, List<DataScope> supportedScopes) {
        boolean allScopeOnly() { return supportedScopes.size() == 1 && supportedScopes.contains(DataScope.ALL); }
    }

    private static final List<DataScope> ALL_ONLY = List.of(DataScope.ALL);
    private static final List<DataScope> ALL_AND_SELF = List.of(DataScope.ALL, DataScope.SELF);
    private static final Set<String> ALL_SCOPE_ACTIONS = Set.of("cross:manage", "cross:assign", "role:view", "role:create",
        "role:edit", "role:delete", "role:config", TENANT_THEME_EDIT);

    private static final Map<String, Action> ACTIONS = create();
    // 只允许已有角色原样保留，不能新增或从该值复制；不据旧码授予其他动作。
    private static final Set<String> RETAIN_ONLY = Set.of("tenant:config", "subject:version:manage", "ledger:view",
        "tenant:accounting_package.initialize", "tenant:accounting_package.retry", "tenant:accounting_package.view",
        "ledger:balance.view", "ledger:general.view", "ledger:detail.view", "ledger:journal.view");

    private RoleActionCatalog() { }

    static List<Action> actions() { return List.copyOf(ACTIONS.values()); }
    static boolean configurable(String code) { return ACTIONS.containsKey(code); }
    public static boolean assignable(String code, DataScope scope) {
        return configurable(code) && supportsScope(code, scope);
    }

    static boolean retainOnly(String code) { return RETAIN_ONLY.contains(code); }
    static boolean supportsScope(String code, DataScope scope) {
        Action action = ACTIONS.get(code);
        return action != null ? action.supportedScopes().contains(scope)
            : retainOnly(code) && ALL_AND_SELF.contains(scope);
    }

    private static Map<String, Action> create() {
        var actions = new LinkedHashMap<String, Action>();
        add(actions, "01", "tenant:view", TENANT_THEME_EDIT,
            "tenant:initialize_manual", "tenant:initialize_retry", "tenant:initialize_view");
        add(actions, "02", "user:view", "user:create", "user:edit", "user:delete", "user:status", "user:reset_password",
            "user:export", "role:view", "role:create", "role:edit", "role:delete", "role:config");
        add(actions, "03", "wecom:config", "wecom:sync", "employee:view");
        add(actions, "04", "subject:view", "subject:create", "subject:edit", "subject:delete", "subject:status",
            "subject:import", "subject:export", "subject:version_view", "subject:version_manage", "subject:version_archive",
            "subject:auxiliary_manage", "subject:reference");
        add(actions, "05", "auxiliary:view", "auxiliary:status", "auxiliary:custom_name_edit", "auxiliary:group_setting",
            "auxiliary:usage_view", "auxiliary_group:create", "auxiliary_group:edit", "auxiliary_group:delete",
            "auxiliary_value:view", "auxiliary_value:create", "auxiliary_value:edit", "auxiliary_value:delete",
            "auxiliary_value:status", "auxiliary_value:import", "auxiliary_value:export",
            "auxiliary_rule:view", "auxiliary_rule:create", "auxiliary_rule:edit", "auxiliary_rule:delete",
            "auxiliary_rule:status", "auxiliary_rule:copy", "auxiliary_rule:validate",
            "auxiliary_rule_template:view", "auxiliary_rule_template:apply");
        add(actions, "06", "balance:view", "balance:manage", "balance:import", "balance:export", "balance:seal");
        add(actions, "07", "voucher:view", "voucher:create", "voucher:edit", "voucher:delete", "voucher:submit", "voucher:review",
            "voucher:post", "voucher:void", "voucher:restore", "voucher:import", "voucher:export", "voucher:print", "voucher:cashflow_manage",
            "voucher_template:view", "voucher_template:manage", "accounting_rule:view");
        add(actions, "08", "period:view", "period:manage", "period:rule", "period:carry", "period:carry_forward", "period:close");
        add(actions, "09", "ledger:balance_view", "ledger:general_view", "ledger:detail_view",
            "ledger:journal_view", "ledger:auxiliary_view", "ledger:unposted.view", "ledger:voucher.drill", "ledger:export", "ledger:print");
        add(actions, "10", "report:view", "report:manage", "report:export", "report:print", "report:review", "report:adjust",
            "report:template_manage", "report:trial_view", "report:trial_export", "report:trial_print", "report:formal_view",
            "report:formal_generate", "report:formal_review", "report:formal_lock", "report:formal_unlock", "report:formal_void",
            "report:formal_import", "report:formal_export", "report:formal_print", "report:trace_view", "report:cashflow_manual",
            "report:template_view", "report:template_create", "report:template_copy", "report:template_edit", "report:template_import",
            "report:template_export", "report:template_print", "report:template_enable", "report:template_disable", "report:template_delete",
            "report:template_version_view", "report:rule_view", "report:rule_edit", "report:rule_status",
            "report:allocation_view", "report:allocation_edit", "report:allocation_import", "report:allocation_confirm",
            "report:allocation_status", "report:management_settlement_view", "report:management_settlement_edit",
            "report:management_settlement_confirm", "report:management_settlement_invalidate");
        add(actions, "11", "asset:view", "asset:manage", "asset:depreciate", "asset:dispose", "asset:inventory", "asset:report:view",
            "asset:import", "asset:export", "asset:partial_loss", "asset_category:view", "asset_category:manage",
            "asset_depreciation:view", "asset_depreciation:rule:manage", "asset_depreciation:execute", "asset_depreciation:adjust");
        add(actions, "12", "fund:view", "fund:manage", "fund:import", "fund:export", "fund:reconcile",
            FundAccountFieldCatalog.READ_ACTION, "bank_account:manage", "settlement:view", "settlement:manage",
            "fund_flow:view", "fund_flow:manage", "fund_flow:voucher",
            "fund_flow:auto_voucher:execute", "fund_flow:voucher_link", "fund_voucher_rule:view", "fund_voucher_rule:manage",
            "fund_reconciliation:manage");
        add(actions, "13", "cross:manage", "cross:assign");
        add(actions, "14", "notification:view");
        add(actions, "15", "audit:view", "audit:export");
        add(actions, "16", "print_template:view", "print_template:manage", "print_template:use", "print:batch");
        add(actions, "17", "external:manage", "external:mapping:manage", "external:code_mapping:manage", "external:log:view",
            "external:credential:manage", "external:rule:edit", "external:rule:publish", "external:document:view",
            "external:exception:handle", "external:log:export");
        return java.util.Collections.unmodifiableMap(actions);
    }

    private static void add(Map<String, Action> actions, String owner, String... codes) {
        for (String code : codes) {
            if (code == null || code.isBlank() || owner == null || !owner.matches("0[1-9]|1[0-7]")
                || actions.putIfAbsent(code, new Action(code, owner, "ENTERPRISE", true,
                    ALL_SCOPE_ACTIONS.contains(code) ? ALL_ONLY : ALL_AND_SELF)) != null) {
                throw new IllegalStateException("企业角色动作登记无效或重复");
            }
        }
    }
}
