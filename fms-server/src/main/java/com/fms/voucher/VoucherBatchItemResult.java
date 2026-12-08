package com.fms.voucher;

public record VoucherBatchItemResult(String voucherId, Outcome outcome, Integer errorCode, String message,
    String status, String formalNo) {
    public enum Outcome { SUCCESS, FAILED, UNKNOWN, NOT_ATTEMPTED }

    public VoucherBatchItemResult(String voucherId, Outcome outcome, Integer errorCode, String message) {
        this(voucherId, outcome, errorCode, message, null, null);
    }
}
