package com.fms.auxiliary;

public record AuxiliaryValueImportError(
    int rowNumber,
    String message
) {
}
