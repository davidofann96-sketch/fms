package com.fms.tenant;

import java.util.regex.Pattern;

public final class TenantCodeValidator {
    private static final Pattern TENANT_CODE_PATTERN = Pattern.compile("^[A-Za-z0-9]{1,32}$");

    private TenantCodeValidator() {
    }

    public static void requireValid(String tenantCode) {
        if (tenantCode == null || !TENANT_CODE_PATTERN.matcher(tenantCode).matches()) {
            throw new IllegalArgumentException("企业编码只允许 1-32 位字母和数字");
        }
    }
}
