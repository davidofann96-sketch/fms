-- P11-M15-BE-04／DB-13；依据整体1.1模块15技术方案§5及§5.1。
-- 平台业务域独立追加表；与平台身份安全事件分开，共用已建立的platform_audit_identity_guard。
-- 新装按公共迁移顺序执行；重复由Flyway版本历史判断，不使用IF NOT EXISTS掩盖漂移。
-- MySQL DDL可能隐式提交；失败保全现场和版本，按获准恢复或前滚入口处理。
-- 来源身份缺失保持NULL，禁止推算旧事件或把候选摘要作为唯一事实。
CREATE TABLE platform_business_audit_event (
    event_id BIGINT NOT NULL COMMENT '已核实的正审计事件ID；冲突时失败，不换号掩盖',
    event_schema_version INT NOT NULL COMMENT '本次实际事件结构版本；新事件使用已登记版本1',
    actor_kind VARCHAR(32) NOT NULL COMMENT '实际可信主体类别；不得由普通请求参数伪造',
    operator_user_id BIGINT NULL COMMENT '已核实名义操作者稳定用户ID；非用户主体按实际保留NULL',
    operator_username VARBINARY(256) NULL COMMENT '已核实用户名完整UTF8原字节；未知或非用户主体按实际保留NULL',
    operator_real_name LONGTEXT NULL COMMENT '已核实操作者姓名原值；未知时保留NULL，不事后回填',
    client_ip VARCHAR(128) NULL COMMENT '可信连接对端地址；无网络对端时按实际保留NULL',
    module_code VARCHAR(64) NOT NULL COMMENT '实际发生操作的正式模块编码',
    action_type VARCHAR(64) NOT NULL COMMENT '已登记来源实际动作编码',
    target_type VARCHAR(64) NOT NULL COMMENT '实际稳定平台对象类型',
    target_code VARBINARY(512) NOT NULL COMMENT '可信平台目标编码完整UTF8字节，不折叠大小写或尾空格',
    result_code VARCHAR(64) NOT NULL COMMENT '来源确认的实际动作结果；不得将未知结果记为成功',
    change_summary VARCHAR(1024) NOT NULL COMMENT '已核实动作结果的必要摘要，不含秘密或无关资料',
    before_state JSON NOT NULL COMMENT '实际变更前经动作白名单筛选的JSON对象',
    after_state JSON NOT NULL COMMENT '实际变更后经动作白名单筛选的JSON对象',
    trace_id LONGBLOB NULL COMMENT '可信链路标识的完整原字节；缺失保持NULL，不参与事件身份判重',
    occurred_at_iso CHAR(20) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '实际发生时刻UTC秒，格式YYYY-MM-DDTHH:mm:ssZ',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '物理追加时间，不代替实际事件时刻；事件不可更新',
    source_namespace VARBINARY(128) NULL COMMENT '已登记封闭来源命名空间的原始ASCII字节，缺失保持NULL',
    source_event_key LONGBLOB NULL COMMENT '来源真实稳定事件键的完整原字节，缺失保持NULL，不截断或补造',
    source_subevent_present TINYINT UNSIGNED NULL COMMENT '真实子事件存在标志0或1，未知为NULL；0与空字节子键不同',
    source_subevent_key LONGBLOB NULL COMMENT '真实稳定子事件键的完整原字节，无子事件为NULL，空字节原值保留',
    source_identity_hash BINARY(32) NULL COMMENT '完整域及来源身份版本1编码的SHA256候选摘要，无真实事件键保持NULL，不代表唯一',
    PRIMARY KEY (event_id),
    KEY idx_platform_business_audit_time (occurred_at_iso, event_id),
    KEY idx_platform_business_audit_operator_time (operator_user_id, occurred_at_iso, event_id),
    KEY idx_platform_business_audit_module_action (module_code, action_type, occurred_at_iso, event_id),
    KEY idx_platform_business_audit_source (source_identity_hash, event_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='平台独立不可变业务审计事件；主体、动作及内容须由固定来源证明';
