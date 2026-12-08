package com.fms.period;

import lombok.Getter;
import lombok.Setter;

/** 历史结转方式可能未知，读取时保留 NULL，业务执行前必须另行校验。 */
@Getter
@Setter
public class CarryForwardRuleRow {
    private String ruleCode;
    private String ruleName;
    private String sourceScope;
    private String targetSubjectCode;
    private String direction;
    private String frequency;
    private String carryForwardVoucherMode;
    private Boolean enabled;
    private Boolean systemPreset;
}
