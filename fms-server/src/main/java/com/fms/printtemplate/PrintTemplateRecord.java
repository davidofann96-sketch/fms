package com.fms.printtemplate;

import java.util.List;

record PrintTemplateRecord(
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
    static final String SYSTEM_SOURCE = "系统预置";
    static final String ENTERPRISE_SOURCE = "企业自定义";

    PrintTemplateResponse toResponse() {
        return new PrintTemplateResponse(
            tenantCode,
            templateCode,
            templateName,
            voucherType,
            source,
            defaultTemplate,
            enabled,
            sourceTemplateCode,
            components
        );
    }

    PrintTemplateRecord copiedToTenant(String nextTenantCode) {
        return new PrintTemplateRecord(
            nextTenantCode,
            nextTenantCode + "-" + templateCode,
            templateName + "（企业副本）",
            voucherType,
            ENTERPRISE_SOURCE,
            false,
            true,
            templateCode,
            List.copyOf(components)
        );
    }

    PrintTemplateRecord withDefault(boolean nextDefault) {
        return new PrintTemplateRecord(
            tenantCode, templateCode, templateName, voucherType, source, nextDefault, enabled, sourceTemplateCode, components
        );
    }

    PrintTemplateRecord withEnabled(boolean nextEnabled) {
        return new PrintTemplateRecord(
            tenantCode, templateCode, templateName, voucherType, source, defaultTemplate, nextEnabled, sourceTemplateCode, components
        );
    }

    PrintTemplateRecord withEditableFields(String nextTemplateName, List<String> nextComponents) {
        return new PrintTemplateRecord(
            tenantCode,
            templateCode,
            nextTemplateName,
            voucherType,
            source,
            defaultTemplate,
            enabled,
            sourceTemplateCode,
            List.copyOf(nextComponents)
        );
    }
}
