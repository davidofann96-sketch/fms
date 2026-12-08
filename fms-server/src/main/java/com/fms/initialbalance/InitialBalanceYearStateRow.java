package com.fms.initialbalance;

import lombok.Getter;
import lombok.Setter;

/** 企业期初年度状态映射行；原始0、1和NULL由应用严格校验。 */
@Getter
@Setter
public class InitialBalanceYearStateRow {
    private int year;
    private Integer sealed;
    private Integer balanced;
}
