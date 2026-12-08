-- 原01—16公共身份认证、平台创建失败及无企业owner的平台权限拒绝审计结构；仅准备固定Flyway文本及假前缀TEMP验证，不启用迁移。
-- 依据：finance-design-1.0/技术设计/平台身份审计表技术方案.md。企业用户／角色业务变更、平台创建成功及有可信企业owner的权限拒绝仍写实际目标企业audit_event。
-- 固定用途：认证事件AUTH_LOGIN_SUCCESS、AUTH_LOGIN_FAILURE、AUTH_PASSWORD_CHANGE；平台创建失败tenant/TENANT_CREATE_FAILURE；以及五处既有权限拒绝调用中已核实PLATFORM_USER且无企业owner的拒绝事件。主体、模块、目标和快照白名单须由应用核实，JSON类型不替代这些校验。
-- 模块13关系关闭、分配移除及生命周期失败是企业业务事件，固定写各自企业audit_event；不写入本公共身份审计表。
-- 永久执行前满足主任务完整目录、精确备份、来源与水位对账、固定恢复及已授权test窗口；不自动导入旧SYSTEM标记或toString快照。
-- 回退：TEMP连接关闭清理；永久接管后先保全新增事件，禁止自动旧备份覆盖、删除、清空或重置事件。
CREATE TABLE IF NOT EXISTS `platform_identity_audit` (
    event_id BIGINT NOT NULL COMMENT '原事件发号来源的正事件ID，主键冲突整体失败，不用1兜底或换号掩盖',
    actor_kind VARCHAR(32) NOT NULL COMMENT '主体种类：PLATFORM_USER为已认证平台用户，TENANT_USER为已识别企业登录主体，AUTHENTICATION_ATTEMPT为未认证登录尝试',
    operator_user_id BIGINT NULL COMMENT '已认证平台操作者稳定ID；失败登录为NULL，不能填写目标账号ID冒充操作者',
    operator_username VARBINARY(256) NULL COMMENT '已认证平台操作者原用户名UTF8字节；失败尝试为NULL',
    operator_real_name LONGTEXT NULL COMMENT '已认证平台操作者姓名原事实；原缺失或失败尝试保留NULL，不事后回填',
    subject_user_id BIGINT NULL COMMENT '已识别目标账号的稳定公共身份ID；未知账号尝试、平台创建失败及权限拒绝均为NULL，不以操作者ID冒充目标',
    subject_username VARBINARY(256) NULL COMMENT '已识别目标账号原用户名完整UTF8字节；未知账号尝试、平台创建失败及权限拒绝为NULL',
    attempted_username VARBINARY(256) NULL COMMENT '仅未知平台／企业账号登录失败时保存不超过256字节的本次请求account原字符串完整UTF8字节；不作为身份或目标，不折叠、不截断、不索引；其他事件为NULL',
    client_ip VARCHAR(128) NOT NULL COMMENT '本次可信连接对端地址，不采用请求自报头或参数',
    module_code VARCHAR(64) NOT NULL COMMENT '实际模块稳定编码：认证为auth，创建失败为tenant；既有权限拒绝按固定调用映射01、02或04',
    action_type VARCHAR(64) NOT NULL COMMENT '既有认证动作码；平台创建失败为TENANT_CREATE_FAILURE；平台权限拒绝为权限拒绝',
    target_type VARCHAR(64) NOT NULL COMMENT '固定目标类型：认证／创建失败类型AUTH_USER、TENANT_USER、UNKNOWN_PLATFORM_ACCOUNT、UNKNOWN_TENANT_ACCOUNT、TENANT_CREATION_RESERVATION、TENANT_CREATE_REQUEST；权限拒绝仅允许权限点、企业管理或科目版本',
    target_code VARBINARY(256) NULL COMMENT '仅存对应固定类型的可信用户名、企业码、真实预留ID文本、请求编码选择器或五处调用传入的固定permission码；未知平台账号及无目标时NULL',
    change_summary VARCHAR(1024) NOT NULL COMMENT '本次动作及结果的中文摘要，不含凭据、联系方式或完整用户对象',
    before_state JSON NOT NULL COMMENT '变化前严格白名单状态对象；登录四项、改密标记或权限拒绝中的可信操作者名，不含凭据或散列',
    after_state JSON NOT NULL COMMENT '变化后严格白名单状态对象；未认证尝试不能记作已认证主体；权限拒绝仅含固定结果／原因',
    occurred_at_iso CHAR(20) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '新事件实际UTC秒时间YYYY-MM-DDTHH:mm:ssZ，不猜测旧本地时间',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '物理追加时间，不代替实际事件时刻；事件没有更新路径',
    PRIMARY KEY (event_id),
    KEY idx_platform_identity_audit_time (occurred_at_iso, event_id),
    KEY idx_platform_identity_audit_subject (subject_user_id, occurred_at_iso),
    KEY idx_platform_identity_audit_operator (operator_user_id, occurred_at_iso)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='公共平台身份认证、创建失败及无企业owner的平台权限拒绝安全事件，不存企业业务变更或创建成功';
