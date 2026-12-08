-- 模块02密码设备会话的固定事实表；新增结构不迁入或推定旧会话。
-- 真实会话、凭据版本和来源资格必须由认证入口核实；未知历史不能凭当前值补建。
-- DDL隐式提交；同名未知对象或结构漂移时停止，按精确备份与恢复流程处理。
CREATE TABLE identity_password_session (
    session_id BINARY(16) NOT NULL COMMENT '该设备会话的真实稳定标识，不作为来源业务事件键',
    user_id BIGINT NOT NULL COMMENT '本次认证的稳定公共身份编号',
    owner_kind VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '可信会话归属种类，仅HOME或PLATFORM',
    tenant_id BIGINT NULL COMMENT 'HOME会话的已核企业稳定编号；PLATFORM为NULL',
    tenant_code VARBINARY(32) NULL COMMENT 'HOME会话的企业编码原字节；PLATFORM为NULL',
    access_hours INT NULL COMMENT 'HOME签发时实际核定的access小时策略；PLATFORM为NULL',
    refresh_days INT NULL COMMENT 'HOME签发时实际核定的refresh天数；0仅表示已确认永久，PLATFORM为NULL',
    idle_hours INT NULL COMMENT 'HOME签发时实际核定的闲置小时；0仅表示已确认不限，PLATFORM不适用为NULL',
    platform_access_ms BIGINT NULL COMMENT 'PLATFORM签发时实际核定的access有效毫秒快照；HOME为NULL',
    platform_refresh_ms BIGINT NULL COMMENT 'PLATFORM签发时实际核定的refresh有效毫秒快照；HOME为NULL',
    credential_version VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '签发时真实凭据版本原文；未知为NULL且不可续签',
    issued_at_iso VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '本设备会话签发的真实UTC时刻',
    access_issued_at_iso VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '当前access签发的真实UTC时刻',
    access_expires_at_iso VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '当前access的固定UTC截止',
    refresh_expires_at_iso VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '原refresh固定UTC截止；仅已确认永久为NULL',
    last_activity_at_iso VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '当前设备最后一次已受理的真实活动UTC时刻',
    refresh_generation BIGINT NOT NULL COMMENT '当前一次可消费refresh的序号，不等于密码版本',
    revision BIGINT NOT NULL COMMENT '设备会话条件更新修订',
    state VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT 'ACTIVE或REVOKED；撤销终态不自动复活',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '物理记录创建时刻，不代替会话UTC时刻',
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '物理维护时刻，不代替活动事实',
    PRIMARY KEY (session_id),
    KEY idx_password_session_user (user_id, state)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci ROW_FORMAT=DYNAMIC COMMENT='公共身份密码设备会话固定事实，不授予企业或平台权限';
