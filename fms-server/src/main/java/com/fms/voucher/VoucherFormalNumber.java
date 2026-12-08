package com.fms.voucher;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

final class VoucherFormalNumber {
    private VoucherFormalNumber() { }

    static boolean knownPeriodId(byte[] id) {
        return id != null && id.length > 0 && id.length <= 256
            && Arrays.equals(id, new String(id, StandardCharsets.UTF_8).getBytes(StandardCharsets.UTF_8));
    }

    static boolean unposted(VoucherCoreRow.Voucher row) {
        return Integer.valueOf(0).equals(row.everPosted) && !postingEvidence(row)
            && !hasText(row.formalNo) && row.sequenceNo == null;
    }

    static boolean verified(VoucherCoreRow.Voucher row, byte[] periodId) {
        return issuedInPeriod(row, periodId) && row.sequenceNo != null && row.sequenceNo > 0;
    }

    static boolean issuedInPeriod(VoucherCoreRow.Voucher row, byte[] periodId) {
        return Integer.valueOf(1).equals(row.everPosted) && hasText(row.formalNo) && hasText(row.voucherTypeId)
            && Arrays.equals(periodId, row.periodId);
    }

    private static boolean postingEvidence(VoucherCoreRow.Voucher row) {
        return "已记账".equals(row.status) || hasText(row.postedAt) || hasText(row.postedBy);
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
