-- 公共1.16候选：03/02服务端企微会话元数据，前序沿公共1.15；源码文本不授权执行。
-- 平台认证控制面仅保存稳定定位、当前来源和时间/修订，不存企业业务资料或权限，不存token/密码/散列。
-- 新装沿完整公共链；升级只建新表，不用当前成员/时间补造旧会话或未知凭据版本。
-- 不使用IF NOT EXISTS掩盖差异，重复由Flyway历史拒绝。DDL分段提交失败先核结构与历史，保全原数据再按授权恢复。
-- 不提供清零/删除/自动回退，永久refresh与未关闭会话不能按access到期直接清理；留存/退役沿另行核定边界。
CREATE TABLE wecom_login_session (
    session_id VARBINARY(16) NOT NULL COMMENT '非零UUID完整字节；标识本身不是会话令牌',
    origin_attempt_id VARBINARY(16) NOT NULL COMMENT '原已核扫码尝试；一次尝试不重复创建会话',
    user_id BIGINT NOT NULL COMMENT '已核稳定公共身份ID，不从别名猜测',
    tenant_id BIGINT NOT NULL COMMENT '可信企业稳定ID，仅认证作用域定位',
    entry_reference LONGBLOB NOT NULL COMMENT '原可信登记入口完整UTF8字节',
    application_reference LONGBLOB NOT NULL COMMENT '原可信应用代际绑定完整UTF8字节',
    config_revision BIGINT NOT NULL COMMENT '本次可信配置正修订，不由客户端提供',
    jwt_expires_hours INT NOT NULL COMMENT '明确access小时选项1/8/24/48/168',
    refresh_expires_days INT NOT NULL COMMENT '明确refresh天选项0/7/30/90/180；0永久，不代表未知',
    idle_timeout_hours INT NOT NULL COMMENT '明确idle小时选项0/1/2/4/8/12；0不限',
    password_changed_at_raw VARBINARY(256) NULL COMMENT '原凭据时间文本完整UTF8字节，仅保真；NULL/未知不证明可续签',
    issued_at DATETIME(6) NOT NULL COMMENT '本次新会话建立时刻，UTC微秒',
    access_issued_at DATETIME(6) NOT NULL COMMENT '最近access签发时刻，UTC微秒',
    access_expires_at DATETIME(6) NOT NULL COMMENT 'access签发加已核小时，UTC微秒',
    refresh_expires_at DATETIME(6) NULL COMMENT '原建立加有限天数；仅明确0时NULL永久，后续不抬高',
    last_activity_at DATETIME(6) NOT NULL COMMENT '已受理服务端活动时刻，UTC微秒；读取/续签不自动当活动',
    state VARBINARY(16) NOT NULL COMMENT 'ACTIVE活动或REVOKED撤销；不允许复活',
    revision BIGINT NOT NULL COMMENT '非负条件更新修订；同值不伪推进',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '物理建档时间，不作认证或凭据版本',
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '物理更新时间，不作用户活动',
    PRIMARY KEY (session_id),
    UNIQUE KEY uk_wecom_session_attempt (origin_attempt_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='平台企微会话安全元数据；资格/凭据仍由认证工厂重核';
