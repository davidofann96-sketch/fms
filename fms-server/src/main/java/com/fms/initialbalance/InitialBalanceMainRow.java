package com.fms.initialbalance;

import java.math.BigDecimal;
import java.time.LocalDate;
import lombok.Getter;
import lombok.Setter;

/** 企业期初主档映射行；企业归属由可信路由提供，数组NULL标记保留原始数值供严格校验。 */
@Getter
@Setter
public class InitialBalanceMainRow {
    private int year;
    private String periodId;
    private String subjectCode;
    private String versionCode;
    private BigDecimal debitAmount;
    private BigDecimal creditAmount;
    private LocalDate initialDate;
    private String remark;
    private Integer detailsIsNull;
    private String balanceDirection;
    private String amountText;
}
