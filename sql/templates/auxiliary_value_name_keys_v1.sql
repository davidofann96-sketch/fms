-- 新建企业直接使用完整原文和 N1 比较键，原模板继续为其他辅助表及升级前结构提供依据。
CREATE TABLE IF NOT EXISTS `${tenant_code}_auxiliary_value` (
    value_id BIGINT NOT NULL AUTO_INCREMENT COMMENT '本企业维度值 ID；迁移保留旧 ID',
    dim_code VARCHAR(64) NOT NULL COMMENT '所属企业维度编码',
    value_code VARBINARY(256) NOT NULL COMMENT '同维度内唯一的稳定值编码，按完整 UTF-8 字节保存',
    value_name LONGTEXT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '维度值完整显示名称原文',
    parent_group_id BIGINT NULL COMMENT '所属同企业同维度分组 ID；未分组为空',
    enabled TINYINT(1) NOT NULL COMMENT '新业务是否可使用该值',
    remark VARCHAR(1024) NOT NULL COMMENT '业务说明；空字符串表示未填写',
    used_by_json JSON NOT NULL COMMENT '旧业务引用标识集合，迁移保留原数组',
    original_updated_at_iso VARCHAR(40) NOT NULL COMMENT '原业务更新时间的完整 UTC ISO 文本，保留纳秒精度',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '物理记录创建或迁入时刻；按会话时区记录',
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '物理记录最近更新时刻；按会话时区记录',
    value_name_n1_key LONGBLOB NOT NULL COMMENT '名称 N1 比较键的完整 UTF-8 字节',
    value_name_n1_version VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '名称比较算法版本',
    project_parent_value_id BIGINT NULL DEFAULT NULL COMMENT '同企业上级项目值ID，根项目或非项目值为空',
    PRIMARY KEY (value_id),
    UNIQUE KEY uk_dim_value_code (dim_code, value_code),
    KEY idx_parent_group (parent_group_id),
    KEY idx_dim_value_n1 (dim_code, value_name_n1_key(128)),
    KEY idx_project_parent_value (project_parent_value_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='企业辅助核算维度值';
