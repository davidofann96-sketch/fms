package com.fms.wecom;

/** 实际全量同步提供者；自行重核当前资格及完整覆盖，不接受启用预检作为锁外授权。 */
public interface WecomSynchronization {
    WecomSyncResult synchronize();
}
