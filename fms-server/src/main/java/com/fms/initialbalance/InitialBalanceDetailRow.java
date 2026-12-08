package com.fms.initialbalance;

import java.math.BigDecimal;
import lombok.Getter;
import lombok.Setter;

/** 企业期初辅助明细映射行；名称是快照，编码是稳定身份。 */
@Getter
@Setter
public class InitialBalanceDetailRow {
    private int year;
    private String periodId;
    private String subjectCode;
    private int detailOrdinal;
    private String dimCode;
    private String valueCode;
    private String dimensionName;
    private String dimensionValue;
    private BigDecimal debitAmount;
    private BigDecimal creditAmount;
    private String remark;
}
