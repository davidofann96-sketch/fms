package com.fms.printtemplate;

import java.util.List;

public record PrintTemplatePreviewResponse(
    String templateCode,
    String templateName,
    String voucherType,
    List<String> components,
    List<PrintVoucherPreviewResponse> vouchers,
    String templateVersionId,
    String templateVersionNo,
    int pageCount,
    List<Page> pages
) {
    public PrintTemplatePreviewResponse(String templateCode, String templateName, String voucherType,
        List<String> components, List<PrintVoucherPreviewResponse> vouchers) {
        this(templateCode, templateName, voucherType, components, vouchers, null, null, 0, List.of());
    }

    public record Page(int pageNumber, String voucherId, String contentType, String imageBase64) {
    }
}
