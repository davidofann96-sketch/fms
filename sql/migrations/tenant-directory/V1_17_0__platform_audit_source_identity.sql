-- P11-M15-BE-04／DB-13；依据整体1.1模块15技术方案§5.1。
-- 固定公共平台域升级：在1.16之后由具名Flyway执行包按顺序执行，不扫描其他业务迁移。
-- 只扩展原平台身份审计，平台业务审计及归档索引仍须在各自结构实现相同完整身份合同。
-- 旧事件保留原值，新来源列保持NULL；不猜测源键、命名空间或摘要，不改变原事件用途白名单。
-- 重复执行由成功版本历史控制；同名、部分DDL、结构漂移或未知结果停止，不repair／删历史重放。
-- DDL隐式提交；先保全精确目标及版本，失败使用具名恢复／前滚入口，不自动DROP或覆盖事件。
-- 已有新事件后不得用旧备份覆盖；本SQL不授权实际迁移或启动新写入口。
CREATE TABLE platform_audit_identity_guard (
    guard_id TINYINT UNSIGNED NOT NULL COMMENT '平台固定审计域身份串行锁锚，仅允许固定值1，不保存业务事件',
    PRIMARY KEY (guard_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='平台固定审计域来源身份串行锁锚';

ALTER TABLE platform_identity_audit
    ADD COLUMN source_namespace VARBINARY(128) NULL COMMENT '已登记封闭来源命名空间的原始ASCII字节，历史缺失保持NULL',
    ADD COLUMN source_event_key LONGBLOB NULL COMMENT '来源真实稳定事件键的完整原字节，缺失保持NULL，不截断或补造',
    ADD COLUMN source_subevent_present TINYINT UNSIGNED NULL COMMENT '真实子事件存在标志0或1，历史未知为NULL；0与空字节子键不同',
    ADD COLUMN source_subevent_key LONGBLOB NULL COMMENT '真实稳定子事件键的完整原字节，无子事件为NULL，空字节原值保留',
    ADD COLUMN source_identity_hash BINARY(32) NULL COMMENT '完整域及来源身份版本1编码的SHA256候选摘要，无真实事件键保持NULL，不代表唯一',
    ADD KEY idx_platform_audit_source_identity (source_identity_hash, event_id);

-- 与企业域分别串行；平台身份及业务追加共用该固定平台锁锚，缺行拒绝，查询不得补建。
INSERT INTO platform_audit_identity_guard (guard_id) VALUES (1);
