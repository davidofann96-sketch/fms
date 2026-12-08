package com.fms.printtemplate;

import java.util.List;

@com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.ALWAYS)
public record PrintTemplateListResponse(
    String tenantCode,
    String templateCode,
    String templateName,
    String voucherType,
    String source,
    boolean defaultTemplate,
    boolean enabled,
    String sourceTemplateCode,
    List<String> components,
    String componentsJson,
    String layoutJson,
    String templateId, String revision, String currentVersionId, String currentVersionNo,
    String sourceDomain, String sourceTemplateId, String sourceVersionId
) {
    public PrintTemplateListResponse(String tenantCode, String templateCode, String templateName,
        String voucherType, String source, boolean defaultTemplate, boolean enabled, String sourceTemplateCode,
        List<String> components, String componentsJson, String layoutJson) {
        this(tenantCode, templateCode, templateName, voucherType, source, defaultTemplate, enabled,
            sourceTemplateCode, components, componentsJson, layoutJson, null, null, null, null, null, null, null);
    }
}
