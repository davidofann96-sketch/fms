package com.fms.tenant;

/** 锁锚点缺失、损坏或状态不可信时的 fail-closed 异常。 */
public class TenantLifecycleFenceException extends IllegalStateException {
    public TenantLifecycleFenceException(String message) {
        super(message);
    }

    public TenantLifecycleFenceException(String message, Throwable cause) {
        super(message, cause);
    }
}
