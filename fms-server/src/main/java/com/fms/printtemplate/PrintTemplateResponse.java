package com.fms.printtemplate;

import java.util.List;

public record PrintTemplateResponse(
    String tenantCode,
    String templateCode,
    String templateName,
    String voucherType,
    String source,
    boolean defaultTemplate,
    boolean enabled,
    String sourceTemplateCode,
    List<String> components
) {
}
