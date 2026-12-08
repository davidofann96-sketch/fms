-- 公共1.14：为模块03新增预认证最小事实；原工单P11-M03-BE-03／新03-04。
-- 新装按公共链升序执行，升级仅执行已核历史之后的本版本；不迁移、回填或清理旧记录。
-- 不使用IF NOT EXISTS；同名对象已存在须停止核恢复，不能静默采用或补写历史。
-- 恢复沿同版固定备份及精确授权，保全已产生记录和审计引用，不提供破坏性自动回退。
-- 资格时间为UTC微秒；物理记录时间采用数据库会话时区。
-- 留存按03技术方案第3.1节；首次真实持久化前仍须完成结果与审计保全接缝，本迁移不授权清理。
CREATE TABLE wecom_login_attempt (
    id VARBINARY(16) NOT NULL COMMENT '一次性尝试UUID的完整16字节',
    tenant_id BIGINT NOT NULL COMMENT '已登记可信应用解析的企业身份',
    entry_reference LONGBLOB NOT NULL COMMENT '可信入口引用的完整UTF8原字节',
    application_reference LONGBLOB NOT NULL COMMENT '可信应用引用的完整UTF8原字节',
    callback_reference LONGBLOB NOT NULL COMMENT '可信回调引用的完整UTF8原字节',
    config_revision BIGINT NOT NULL COMMENT '签发时可信配置修订',
    purpose VARBINARY(16) NOT NULL COMMENT '稳定用途代码LOGIN表示扫码登录',
    state_verifier VARBINARY(32) NOT NULL COMMENT '服务器随机state的单向校验材料，禁止输出',
    issued_at DATETIME(6) NOT NULL COMMENT '资格签发时刻，UTC微秒',
    expires_at DATETIME(6) NOT NULL COMMENT '资格到期时刻，恰为签发后五分钟，UTC微秒',
    state VARBINARY(16) NOT NULL COMMENT 'ISSUED待领取、EXCHANGING已领取、EXCHANGED已收到响应、REJECTED拒绝、UNKNOWN结果不明；均非登录成功证明',
    revision BIGINT NOT NULL COMMENT '状态CAS修订：初始0、领取1、终态2',
    consumed_at DATETIME(6) NULL COMMENT '已领取时刻，初始为NULL，UTC微秒',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '数据库会话时区的记录创建时刻',
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '数据库会话时区的记录更新时刻',
    PRIMARY KEY (id),
    UNIQUE KEY uk_wecom_login_attempt_verifier (state_verifier)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='企微预认证一次性尝试安全事实';
