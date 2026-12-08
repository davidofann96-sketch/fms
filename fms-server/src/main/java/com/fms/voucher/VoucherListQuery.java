package com.fms.voucher;

import com.fms.common.exception.BusinessException;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;

public record VoucherListQuery(Integer year, Integer month, String type, String typeCode, List<String> statuses,
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate fromDate,
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate toDate,
    String summary, String subject, String source, String keyword, String sort, Integer page, Integer pageSize) {
    private static final Set<String> STATUSES = Set.of("草稿", "待复核", "已审核", "已记账", "已作废");
    private static final Set<String> SORTS = Set.of("voucherDate", "postedAt", "businessNo");

    public VoucherListQuery {
        pageSize = pageSize == null ? 20 : pageSize;
        statuses = statuses == null ? List.of() : List.copyOf(statuses);
    }

    public void requireValid() {
        if (year == null || !VoucherPeriodInput.isYear(year) || month != null && !VoucherPeriodInput.isMonth(month)
            || page == null || page < 1 || pageSize < 1 || pageSize > 100
            || typeCode != null && (typeCode.isBlank() || typeCode.codePointCount(0, typeCode.length()) > 64)
            || statuses.size() > STATUSES.size() || statuses.stream().anyMatch(status -> status == null || !STATUSES.contains(status))
            || sort != null && !SORTS.contains(sort)
            || fromDate != null && toDate != null && fromDate.isAfter(toDate)) {
            throw new BusinessException(2400, "凭证筛选条件或页码无效", HttpStatus.BAD_REQUEST);
        }
    }

    public long offset() {
        return (page - 1L) * pageSize;
    }
}
