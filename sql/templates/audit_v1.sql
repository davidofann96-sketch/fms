-- 企业新审计事件，只能由固定用途追加；旧共享审计不在本模板中迁入或删除。
-- 逻辑企业快照不参与选表，物理表归属由已认证企业能力确定。
-- 模块13关系关闭及实际分配移除使用专用PLATFORM_USER证明；生命周期失败和归档摘要仍遵正式设计，由后置登记项承接。
-- 既有权限拒绝按固定home／cross企业owner接入本表；无可信企业owner的PLATFORM_USER拒绝写platform_identity_audit，不扩大业务权限。
CREATE TABLE IF NOT EXISTS `${tenant_code}_audit_event` (
    event_id BIGINT NOT NULL COMMENT '已核实的正事件ID，非法来源或碰撞整体失败',
    tenant_code VARCHAR(32) NOT NULL COMMENT '本次可信目录企业编码原文快照，不用于选表',
    tenant_name VARCHAR(128) NOT NULL COMMENT '本次可信目录企业名称快照',
    actor_kind VARCHAR(32) NOT NULL COMMENT '已核实主体类别：USER为已认证企业用户，PLATFORM_USER用于模块01既有企业创建成功、模块02用户／角色管理成功、模块13关系关闭及实际分配移除成功，以及五处固定拒绝中有可信企业owner的事件，各用途均受专用证明限制，EXTERNAL_API仅用于模块07五条现有外部凭证写入调用，SYSTEM_TASK仅用于模块11既有自动折旧、模块12既有自动制证及模块13既有到期成功的封闭执行来源',
    operator_user_id BIGINT NULL COMMENT '已核实用户ID：USER与PLATFORM_USER必须为正数；EXTERNAL_API与SYSTEM_TASK为NULL',
    operator_username VARCHAR(1024) NOT NULL COMMENT 'USER与PLATFORM_USER使用本次核实身份原文；EXTERNAL_API固定external:<credentialId>且编号来自真实稳定凭证身份；SYSTEM_TASK固定system',
    operator_real_name LONGTEXT NULL COMMENT 'USER姓名由应用强制非空且不超过1024字符；PLATFORM_USER取可信平台姓名原值或NULL；EXTERNAL_API与SYSTEM_TASK为NULL，不截断',
    client_ip VARCHAR(128) NULL COMMENT 'USER、PLATFORM_USER、EXTERNAL_API须记录真实非空HTTP连接对端地址；仅封闭用途SYSTEM_TASK可为NULL，不采信自报转发头',
    module_code VARCHAR(64) NOT NULL COMMENT '实际发生操作的模块编码',
    action_type VARCHAR(32) NOT NULL COMMENT '稳定动作编码；员工同步、模块07凭证、模块13关系事件及既有权限拒绝按各自固定用途映射',
    target_type VARCHAR(64) NOT NULL COMMENT '固定用途的操作对象类型',
    target_code VARCHAR(160) NOT NULL COMMENT '稳定对象编码，不用姓名或企微标识替代',
    change_summary VARCHAR(1024) NOT NULL COMMENT '实际操作及核实结果摘要，不含凭据或联系方式',
    before_snapshot JSON NOT NULL COMMENT '实际操作前白名单事实的严格JSON对象',
    after_snapshot JSON NOT NULL COMMENT '实际操作后白名单事实的严格JSON对象',
    cross_tenant TINYINT NOT NULL COMMENT '是否跨企业，严格0或1且不代替授权核验；EXTERNAL_API固定为0',
    source_tenant_code VARCHAR(32) NULL COMMENT '真实跨企业来源企业；本企业与EXTERNAL_API固定为NULL，认证source或clientId不是企业编码',
    occurred_at_iso CHAR(20) NOT NULL COMMENT '实际事件UTC时刻，YYYY-MM-DDTHH:mm:ssZ，精确秒',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '物理追加时间，不代替事件时刻',
    source_namespace VARBINARY(128) NULL COMMENT '已登记封闭来源命名空间的原始ASCII字节，历史缺失保持NULL',
    source_event_key LONGBLOB NULL COMMENT '来源真实稳定事件键的完整原字节，缺失保持NULL，不截断或补造',
    source_subevent_present TINYINT UNSIGNED NULL COMMENT '真实子事件存在标志0或1，历史未知为NULL；0与空字节子键不同',
    source_subevent_key LONGBLOB NULL COMMENT '真实稳定子事件键的完整原字节，无子事件为NULL，空字节原值保留',
    source_identity_hash BINARY(32) NULL COMMENT '完整域及来源身份版本1编码的SHA256候选摘要，无真实事件键保持NULL，不代表唯一',
    event_schema_version INT NOT NULL COMMENT '事件模式版本：0仅表示加列前的旧事件，当前写入显式使用1',
    PRIMARY KEY (event_id),
    KEY idx_audit_time (occurred_at_iso, event_id),
    KEY idx_audit_operator_time (operator_user_id, occurred_at_iso, event_id),
    KEY idx_audit_module_action_time (module_code, action_type, occurred_at_iso, event_id),
    KEY idx_audit_source_identity (source_identity_hash, event_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='企业不可变业务审计事件；平台及外部API主体仅限专用封闭写入用途，模块13关系事件须进入相关归档摘要';
