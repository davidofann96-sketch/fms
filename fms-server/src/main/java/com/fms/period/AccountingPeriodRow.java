package com.fms.period;

import java.time.LocalDate;
import lombok.Getter;
import lombok.Setter;

/** 企业期间表的持久化行；企业身份由可信路由提供，表内不存所属企业列。 */
@Getter
@Setter
public class AccountingPeriodRow {
    private String id;
    private int year;
    private int month;
    private String periodName;
    private LocalDate startDate;
    private LocalDate endDate;
    private String status;
    private int carriedRuleCount;
    private int enabledRuleCount;
    private int draftVoucherCount;
    private Long closeEpoch;
}
