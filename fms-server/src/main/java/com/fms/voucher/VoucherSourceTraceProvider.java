package com.fms.voucher;

import java.util.Optional;

/** 为凭证详情提供不可变的第三方请求血缘，不参与凭证写入。 */
public interface VoucherSourceTraceProvider {
    Optional<VoucherSourceTrace> find(String tenantCode, long voucherId);

    record VoucherSourceTrace(String requestId, String documentType) {
    }
}
