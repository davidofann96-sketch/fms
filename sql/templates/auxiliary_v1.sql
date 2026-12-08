-- 企业辅助核算维度、分组、值和逻辑科目版本规则的加法目标结构。
-- 仅由可信公共企业身份及完整表组版本驱动；旧共享状态保持权威直至同窗回填和 Mapper 切换。
-- IF NOT EXISTS 不检查结构漂移；重试须先精确比对，失败保留空表供核验，不自动删除。

CREATE TABLE IF NOT EXISTS `${tenant_code}_auxiliary_type` (
    dim_code VARCHAR(64) NOT NULL COMMENT '企业内稳定的辅助维度编码',
    dim_name VARCHAR(128) NOT NULL COMMENT '维度原始名称',
    display_name VARCHAR(128) NULL COMMENT '企业显示名称；空值沿用原始名称',
    category VARCHAR(64) NOT NULL COMMENT '维度所属业务类别',
    preset TINYINT(1) NOT NULL COMMENT '是否由系统预置',
    enabled TINYINT(1) NOT NULL COMMENT '新业务是否可使用该维度',
    group_enabled TINYINT(1) NOT NULL COMMENT '企业是否启用该维度分组',
    group_supported TINYINT(1) NOT NULL COMMENT '该维度是否支持分组',
    sort_order INT NOT NULL COMMENT '维度展示顺序',
    original_updated_at_iso VARCHAR(40) NOT NULL COMMENT '原业务更新时间的完整 UTC ISO 文本，保留纳秒精度',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '物理记录创建或迁入时刻；按会话时区记录',
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '物理记录最近更新时刻；按会话时区记录',
    PRIMARY KEY (dim_code),
    KEY idx_sort_order (sort_order)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='企业辅助核算维度类型';

CREATE TABLE IF NOT EXISTS `${tenant_code}_auxiliary_group` (
    group_id BIGINT NOT NULL AUTO_INCREMENT COMMENT '本企业维度分组 ID；迁移保留旧 ID',
    dim_code VARCHAR(64) NOT NULL COMMENT '所属企业维度编码',
    group_name VARCHAR(128) NOT NULL COMMENT '同一维度内唯一的分组名称',
    parent_group_id BIGINT NULL COMMENT '同企业同维度上级分组 ID；顶级为空',
    sort_order INT NOT NULL COMMENT '同维度内的展示顺序',
    original_updated_at_iso VARCHAR(40) NOT NULL COMMENT '原业务更新时间的完整 UTC ISO 文本，保留纳秒精度',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '物理记录创建或迁入时刻；按会话时区记录',
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '物理记录最近更新时刻；按会话时区记录',
    PRIMARY KEY (group_id),
    UNIQUE KEY uk_dim_group_name (dim_code, group_name),
    KEY idx_dim_sort (dim_code, sort_order),
    KEY idx_parent_group (parent_group_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='企业辅助核算维度分组';

CREATE TABLE IF NOT EXISTS `${tenant_code}_auxiliary_value` (
    value_id BIGINT NOT NULL AUTO_INCREMENT COMMENT '本企业维度值 ID；迁移保留旧 ID',
    dim_code VARCHAR(64) NOT NULL COMMENT '所属企业维度编码',
    value_code VARCHAR(64) NOT NULL COMMENT '本企业内唯一的稳定值编码',
    value_name VARCHAR(128) NOT NULL COMMENT '维度值显示名称',
    parent_group_id BIGINT NULL COMMENT '所属同企业同维度分组 ID；未分组为空',
    enabled TINYINT(1) NOT NULL COMMENT '新业务是否可使用该值',
    remark VARCHAR(1024) NOT NULL COMMENT '业务说明；空字符串表示未填写',
    used_by_json JSON NOT NULL COMMENT '旧业务引用标识集合，迁移保留原数组',
    original_updated_at_iso VARCHAR(40) NOT NULL COMMENT '原业务更新时间的完整 UTC ISO 文本，保留纳秒精度',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '物理记录创建或迁入时刻；按会话时区记录',
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '物理记录最近更新时刻；按会话时区记录',
    PRIMARY KEY (value_id),
    UNIQUE KEY uk_value_code (value_code),
    UNIQUE KEY uk_dim_value_name (dim_code, value_name),
    KEY idx_parent_group (parent_group_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='企业辅助核算维度值';

CREATE TABLE IF NOT EXISTS `${tenant_code}_auxiliary_rule` (
    rule_id BIGINT NOT NULL AUTO_INCREMENT COMMENT '本企业辅助规则 ID；迁移保留旧 ID',
    version_code VARCHAR(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_as_cs NOT NULL COMMENT '规则所属企业逻辑科目版本编码',
    rule_name VARCHAR(128) NOT NULL COMMENT '企业内唯一的规则名称',
    subject_scope VARCHAR(512) NOT NULL COMMENT '规则适用的科目范围原值',
    dim_types_json JSON NOT NULL COMMENT '规则要求的维度类型编码数组',
    required_code VARCHAR(32) NOT NULL COMMENT '必填或选填等稳定要求代码',
    allow_multi TINYINT(1) NOT NULL COMMENT '同一科目是否允许多值',
    applicable_businesses_json JSON NOT NULL COMMENT '规则适用业务代码数组',
    status VARCHAR(16) NOT NULL COMMENT '企业规则启用或停用状态代码',
    source_type VARCHAR(64) NOT NULL COMMENT '系统模板生成或企业自建等来源代码',
    source_template_code VARCHAR(64) NULL COMMENT '来源系统模板编码；无来源时为空',
    source_template_version VARCHAR(64) NULL COMMENT '生成时系统模板版本；旧数据缺失时未知',
    generated_at_utc DATETIME(6) NULL COMMENT '模板生成的 UTC 时刻；旧数据缺失时未知',
    generated_by_user_id BIGINT NULL COMMENT '生成人的公共用户 ID；旧数据缺失时未知',
    original_updated_at_iso VARCHAR(40) NOT NULL COMMENT '原业务更新时间的完整 UTC ISO 文本，保留纳秒精度',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '物理记录创建或迁入时刻；按会话时区记录',
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '物理记录最近更新时刻；按会话时区记录',
    PRIMARY KEY (rule_id),
    UNIQUE KEY uk_rule_name (rule_name),
    KEY idx_version_status (version_code, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='企业逻辑科目版本辅助核算规则';

CREATE TABLE IF NOT EXISTS `${tenant_code}_auxiliary_rule_change` (
    change_id BIGINT NOT NULL AUTO_INCREMENT COMMENT '规则变更 ID，仅追加',
    year INT NOT NULL COMMENT '发生规则变更的会计年度',
    version_code VARCHAR(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_as_cs NOT NULL COMMENT '规则归属的逻辑科目版本编码',
    rule_id BIGINT NOT NULL COMMENT '受影响的企业规则 ID',
    before_rule_json JSON NULL COMMENT '变更前完整规则快照；新增时为空',
    after_rule_json JSON NULL COMMENT '变更后完整规则快照；删除时为空',
    effective_at_iso VARCHAR(40) NOT NULL COMMENT '规则变更生效的完整 UTC ISO 时刻',
    operator_identifier VARCHAR(128) NOT NULL COMMENT '操作人稳定标识',
    change_reason VARCHAR(1024) NOT NULL COMMENT '变更原因',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '物理事件入库时间',
    PRIMARY KEY (change_id),
    KEY idx_version_rule_change (version_code, rule_id, change_id),
    KEY idx_year_change (year, change_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='企业辅助规则仅追加变更历史';
