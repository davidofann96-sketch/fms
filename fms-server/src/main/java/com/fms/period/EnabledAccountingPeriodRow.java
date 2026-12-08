package com.fms.period;

import lombok.Getter;
import lombok.Setter;

/** 年度启用锚点的持久化行；标识由显式UTF8处理器读取，归属由可信路由提供。 */
@Getter
@Setter
public class EnabledAccountingPeriodRow {
    private int year;
    private String periodId;
}
