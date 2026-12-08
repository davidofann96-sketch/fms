package com.fms.tenant;

import java.util.Locale;
import java.util.Objects;

public class TenantTableTemplateRenderer {
    private static final String TENANT_CODE_PLACEHOLDER = "${tenant_code}";

    public String render(String templateSql, String tenantCode) {
        TenantCodeValidator.requireValid(tenantCode);
        Objects.requireNonNull(templateSql, "templateSql must not be null");
        return templateSql.replace(TENANT_CODE_PLACEHOLDER, tenantCode.toLowerCase(Locale.ROOT));
    }
}
