package com.fms.tenant;

/**
 * 租户生命周期持久锁锚点。
 *
 * <p>锁方法必须在调用方事务内执行；返回值来自加锁查询，而不是进程内缓存。</p>
 */
public interface TenantLifecycleFenceRepository {
    /** 仅用于核对生命周期锁仓储的数据源，不授予锁能力。 */
    default javax.sql.DataSource lockDataSource() { return null; }

    /**
     * 取得租户编码的稳定排他锁。
     *
     * <p>首次出现且没有任何身份历史时允许幂等插入稳定行；已经存在身份历史
     * 却缺少稳定行必须拒绝继续，不能依靠 InnoDB 间隙锁猜测安全性。</p>
     */
    void lockCodeForCreate(String tenantCode);

    /** 在已持有同码排他锁后拒绝任何历史身份重用。 */
    default void requireNoHistoricalIdentity(String tenantCode) { }

    /** 取得已有租户编码稳定行的共享锁；稳定行缺失或结构异常时必须失败。 */
    void lockExistingCodeForShare(String tenantCode);

    /** 取得已有租户编码稳定行的排他锁；稳定行缺失或结构异常时必须失败。 */
    void lockExistingCodeForUpdate(String tenantCode);

    TenantLifecycleFenceState lockForShare(String tenantCode);

    TenantLifecycleFenceState lockForUpdate(String tenantCode);

    void create(String tenantCode, TenantStatus status);

    /** 创建新身份并返回注册表生成的稳定企业ID。 */
    default long createAndGetTenantId(String tenantCode, TenantStatus status) {
        create(tenantCode, status);
        return 0L;
    }

    void updateStatusWhileLocked(String tenantCode, TenantStatus status);

    void delete(String tenantCode);

    static String keyFor(String tenantCode) {
        return TenantDirectoryIdentity.keyFor(tenantCode);
    }
}
