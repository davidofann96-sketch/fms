-- 仅用于具名企业辅助值升级。两条 DDL 分阶段执行，不能连续发送。
-- 准备阶段保留两项旧唯一索引。投影按实际原文和 N1-U15.1 生成完整键，保留全部 ID、旧冲突、原业务和物理时间。
ALTER TABLE `${tenant_code}_auxiliary_value`
    ADD COLUMN value_name_n1_key LONGBLOB NULL COMMENT '名称 N1 比较键的完整 UTF-8 字节',
    ADD COLUMN value_name_n1_version VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '名称比较算法版本',
    ADD KEY idx_dim_value_n1 (dim_code, value_name_n1_key(128));

-- 切换须先在跨 DDL 的写隔离窗口内完成排空、容量、编码与完整键对账。未取得这些事实时保留准备阶段。
-- 中断时按原结构、准备结构或完整目标结构判定接续；放行后保全新业务并前向修复，不还原旧唯一索引。
ALTER TABLE `${tenant_code}_auxiliary_value`
    DROP INDEX uk_value_code,
    DROP INDEX uk_dim_value_name,
    MODIFY COLUMN value_code VARBINARY(256) NOT NULL COMMENT '同维度内唯一的稳定值编码，按完整 UTF-8 字节保存',
    MODIFY COLUMN value_name LONGTEXT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '维度值完整显示名称原文',
    MODIFY COLUMN value_name_n1_key LONGBLOB NOT NULL COMMENT '名称 N1 比较键的完整 UTF-8 字节',
    MODIFY COLUMN value_name_n1_version VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '名称比较算法版本',
    ADD UNIQUE KEY uk_dim_value_code (dim_code, value_code);
