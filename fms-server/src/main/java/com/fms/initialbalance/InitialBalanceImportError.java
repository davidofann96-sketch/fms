package com.fms.initialbalance;

public record InitialBalanceImportError(
    int rowNumber,
    String message
) {
}
