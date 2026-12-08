package com.fms.auth;

import com.fms.tenant.TenantQueryModels.ModuleCode;
import java.util.Arrays;
import java.util.Optional;

/** 02维护的跨企业目标细动作目录；登记定义不表示入口已发布或当前主体有权。 */
public enum CrossTenantActionCode {
    LEDGER_BALANCE_VIEW("ledger:balance_view", "科目余额表查看", ModuleCode.generalLedger, "09"),
    LEDGER_GENERAL_VIEW("ledger:general_view", "总账查看", ModuleCode.generalLedger, "09"),
    LEDGER_DETAIL_VIEW("ledger:detail_view", "明细账查看", ModuleCode.generalLedger, "09"),
    REPORT_FORMAL_VIEW("report:formal_view", "正式报表查看", ModuleCode.financialReport, "10"),
    REPORT_TRIAL_VIEW("report:trial_view", "试算报表查看", ModuleCode.financialReport, "10"),
    VOUCHER_VIEW("voucher:view", "凭证完整详情查看", ModuleCode.generalLedger, "07"),
    VOUCHER_REVIEW("voucher:review", "凭证复核", ModuleCode.generalLedger, "07"),
    AUDIT_VIEW("audit:view", "审计查看", ModuleCode.auditLog, "15");

    private final String code;
    private final String displayName;
    private final ModuleCode moduleCode;
    private final String resourceOwner;

    CrossTenantActionCode(String code, String displayName, ModuleCode moduleCode, String resourceOwner) {
        this.code = code; this.displayName = displayName; this.moduleCode = moduleCode; this.resourceOwner = resourceOwner;
    }
    public String code() { return code; }
    public String displayName() { return displayName; }
    public ModuleCode moduleCode() { return moduleCode; }
    /** 正式模块编号；不是URL、表名或请求可覆盖的归属。 */
    public String resourceOwner() { return resourceOwner; }
    public static Optional<CrossTenantActionCode> find(String exactCode) {
        return Arrays.stream(values()).filter(action -> action.code.equals(exactCode)).findFirst();
    }
}
