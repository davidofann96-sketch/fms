package com.fms.initialbalance;

import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

public record InitialBalanceRowResponse(
    String tenantCode,
    int year,
    String subjectCode,
    String subjectName,
    String parentCode,
    String category,
    String direction,
    int level,
    boolean enabled,
    boolean leaf,
    boolean editable,
    @JsonSerialize(using = ToStringSerializer.class) BigDecimal debitAmount,
    @JsonSerialize(using = ToStringSerializer.class) BigDecimal creditAmount,
    String auxiliaryStatus,
    LocalDate initialDate,
    String remark,
    List<InitialBalanceDetailResponse> details,
    String balanceDirection,
    List<InitialBalanceCombination> combinations
) {
    public InitialBalanceRowResponse(String tenantCode, int year, String subjectCode, String subjectName,
        String parentCode, String category, String direction, int level, boolean enabled, boolean leaf,
        boolean editable, BigDecimal debitAmount, BigDecimal creditAmount, String auxiliaryStatus,
        LocalDate initialDate, String remark, List<InitialBalanceDetailResponse> details, String balanceDirection) {
        this(tenantCode, year, subjectCode, subjectName, parentCode, category, direction, level, enabled, leaf,
            editable, debitAmount, creditAmount, auxiliaryStatus, initialDate, remark, details, balanceDirection, List.of());
    }
    public InitialBalanceRowResponse(String tenantCode, int year, String subjectCode, String subjectName,
        String parentCode, String category, String direction, int level, boolean enabled, boolean leaf,
        boolean editable, BigDecimal debitAmount, BigDecimal creditAmount, String auxiliaryStatus,
        LocalDate initialDate, String remark, List<InitialBalanceDetailResponse> details) {
        this(tenantCode, year, subjectCode, subjectName, parentCode, category, direction, level, enabled, leaf,
            editable, debitAmount, creditAmount, auxiliaryStatus, initialDate, remark, details, null);
    }
}
