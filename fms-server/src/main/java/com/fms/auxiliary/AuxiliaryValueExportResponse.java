package com.fms.auxiliary;

public record AuxiliaryValueExportResponse(
    String fileName,
    String contentType,
    String content
) {
}
