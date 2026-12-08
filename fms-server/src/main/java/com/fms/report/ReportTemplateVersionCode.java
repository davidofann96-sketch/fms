package com.fms.report;

import java.math.BigInteger;
import java.util.Collection;
import java.util.HashSet;
import java.util.Set;

/** 报表模板内的版本发号；调用方须在同一模板锁及保存事务中提供全部保留编码。 */
final class ReportTemplateVersionCode {
    private ReportTemplateVersionCode() {
    }

    static String next(Collection<String> reservedCodes) {
        if (reservedCodes == null) {
            throw new IllegalArgumentException("报表版本编码集合不能为空");
        }
        BigInteger maximum = BigInteger.ZERO;
        Set<String> seen = new HashSet<>();
        for (String code : reservedCodes) {
            if (code == null || code.length() > 64 || !code.matches("v[1-9][0-9]*")) {
                throw new IllegalArgumentException("报表版本编码不符合规范");
            }
            if (!seen.add(code)) {
                throw new IllegalArgumentException("报表版本编码重复");
            }
            maximum = maximum.max(new BigInteger(code.substring(1)));
        }
        String nextCode = "v" + maximum.add(BigInteger.ONE);
        if (nextCode.length() > 64) {
            throw new IllegalArgumentException("报表版本编码容量已用尽");
        }
        return nextCode;
    }
}
