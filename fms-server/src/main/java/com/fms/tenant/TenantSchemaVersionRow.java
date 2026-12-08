package com.fms.tenant;

import java.time.LocalDateTime;

/** 当前企业组已完成模板的不可变版本事实，不表示企业配置版本。 */
public record TenantSchemaVersionRow(String templateCode, String templateSha256, LocalDateTime createTime) {
    public void requireValid() {
        if (templateCode == null || !templateCode.matches("[A-Za-z0-9_.-]{1,64}") || !templateCode.endsWith(".sql")
            || templateSha256 == null || !templateSha256.matches("[A-F0-9]{64}") || createTime == null) {
            throw new TenantLifecycleFenceException("企业模板版本记录无效");
        }
    }
}
