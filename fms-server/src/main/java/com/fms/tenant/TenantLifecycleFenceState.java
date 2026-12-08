package com.fms.tenant;

/** 加锁查询返回的、未经进程缓存的租户生命周期状态和持久身份。 */
public record TenantLifecycleFenceState(
    long tenantId,
    String fenceKey,
    String tenantCode,
    TenantStatus status
) {
    /** 兼容不依赖数据库的旧内存测试构造器；真实锁查询不得使用占位身份。 */
    public TenantLifecycleFenceState(String tenantCode, TenantStatus status) {
        this(0L, TenantLifecycleFenceRepository.keyFor(tenantCode), tenantCode, status);
    }
}
