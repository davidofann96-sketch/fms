package com.fms.external;

import java.util.Arrays;

enum ExternalCredentialScope {
    DOCUMENT_WRITE("document:write"),
    DOCUMENT_STATUS_READ("document:status:read"),
    REPORT_BALANCE_SHEET_READ("report:balance-sheet:read"),
    REPORT_PROFIT_READ("report:profit:read"),
    REPORT_CASH_FLOW_READ("report:cash-flow:read"),
    REPORT_LEDGER_READ("report:ledger:read"),
    REPORT_SUBJECT_BALANCE_READ("report:subject-balance:read");

    private final String value;

    ExternalCredentialScope(String value) {
        this.value = value;
    }

    String value() {
        return value;
    }

    static ExternalCredentialScope fromValue(String value) {
        return Arrays.stream(values())
            .filter(scope -> scope.value.equals(value))
            .findFirst()
            .orElseThrow(() -> new IllegalArgumentException("Unsupported external credential scope."));
    }
}
