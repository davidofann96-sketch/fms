-- P11-M15-BE-04／DB-13；依据整体1.1模块15技术方案§5.1。
-- 企业表组升级：先在可信企业目录及原版本下核对audit_event原结构，再由固定入口渲染。
-- 新建企业还须由同版模板提供这些结构；本文件未登记即不得自动扫描或执行。
-- 只增加可空的来源事实，既有事件保持NULL；不猜测命名空间、源键、子键或摘要。
-- 同版已完成版本核对后跳过；半完成、同名表或字段不符时停止，不用IF NOT EXISTS吞掉差异。
-- MySQL DDL隐式提交；失败保全现场及原始版本，不repair或自动DROP／清表。
-- 恢复使用具名同版恢复／前滚入口；已有新事件后禁止旧备份覆盖或删除来源字段。
-- guard_id仅固定值1；MySQL8.0.12不依赖CHECK约束，由初始化与固定追加入口严格核验。
CREATE TABLE `${tenant_code}_audit_identity_guard` (
    guard_id TINYINT UNSIGNED NOT NULL COMMENT '本企业审计身份串行锁锚，仅允许固定值1，不保存业务事件',
    PRIMARY KEY (guard_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='企业审计来源身份串行锁锚';

ALTER TABLE `${tenant_code}_audit_event`
    ADD COLUMN source_namespace VARBINARY(128) NULL COMMENT '已登记封闭来源命名空间的原始ASCII字节，历史缺失保持NULL',
    ADD COLUMN source_event_key LONGBLOB NULL COMMENT '来源真实稳定事件键的完整原字节，缺失保持NULL，不截断或补造',
    ADD COLUMN source_subevent_present TINYINT UNSIGNED NULL COMMENT '真实子事件存在标志0或1，历史未知为NULL；0与空字节子键不同',
    ADD COLUMN source_subevent_key LONGBLOB NULL COMMENT '真实稳定子事件键的完整原字节，无子事件为NULL，空字节原值保留',
    ADD COLUMN source_identity_hash BINARY(32) NULL COMMENT '完整域及来源身份版本1编码的SHA256候选摘要，无真实事件键保持NULL，不代表唯一',
    ADD KEY idx_audit_source_identity (source_identity_hash, event_id);

-- 仅初始化本次新建的具名锁锚；不在运行读取中补行，不使用INSERT IGNORE或覆盖已有事实。
INSERT INTO `${tenant_code}_audit_identity_guard` (guard_id) VALUES (1);
