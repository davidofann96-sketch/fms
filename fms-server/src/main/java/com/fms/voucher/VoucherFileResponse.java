package com.fms.voucher;

public record VoucherFileResponse(
    String fileName,
    String contentType,
    String content
) {
}
