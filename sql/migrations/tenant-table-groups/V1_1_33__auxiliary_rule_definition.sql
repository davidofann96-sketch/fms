-- 准备阶段只加可空派生列及普通索引，保留原唯一索引、规则和历史。
ALTER TABLE `${tenant_code}_auxiliary_rule`
    ADD COLUMN rule_definition_json JSON NULL COMMENT '已核规则范围和逐维度要求，旧定义未知时为空',
    ADD COLUMN rule_name_n1_key LONGBLOB NULL COMMENT '规则名称 N1 比较键的完整 UTF-8 字节',
    ADD COLUMN rule_name_n1_version VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '名称比较算法版本',
    ADD KEY idx_rule_name_n1 (rule_name_n1_key(128));

-- 最终阶段须先封旧写、排空，并在同一受控窗口核对全量名称投影及原规则转换。两条 DDL 不得连续发送。
ALTER TABLE `${tenant_code}_auxiliary_rule`
    DROP INDEX uk_rule_name,
    MODIFY COLUMN rule_name LONGTEXT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '规则完整显示名称原文',
    MODIFY COLUMN subject_scope VARCHAR(512) NULL COMMENT '规则适用的科目范围原值',
    MODIFY COLUMN dim_types_json JSON NULL COMMENT '规则要求的维度类型编码数组',
    MODIFY COLUMN required_code VARCHAR(32) NULL COMMENT '必填或选填等稳定要求代码',
    MODIFY COLUMN allow_multi TINYINT(1) NULL COMMENT '同一科目是否允许多值',
    MODIFY COLUMN rule_name_n1_key LONGBLOB NOT NULL COMMENT '规则名称 N1 比较键的完整 UTF-8 字节',
    MODIFY COLUMN rule_name_n1_version VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '名称比较算法版本';
