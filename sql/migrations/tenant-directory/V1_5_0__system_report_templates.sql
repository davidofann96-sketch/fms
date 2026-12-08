-- 公共系统报表模板、当前项目及不可变发布配置的加法结构。
-- 仅保存平台预置事实，企业副本另用企业表组；不回填旧混合表、不切换权威。
-- 执行前须核来源完整配置/历史时间、备份与恢复及Flyway基线；DDL失败空表须精确修复，不能假定回滚。

CREATE TABLE IF NOT EXISTS `platform_system_report_template` (
    template_code VARCHAR(128) NOT NULL COMMENT '公共系统模板编码',
    template_name VARCHAR(256) NOT NULL COMMENT '系统模板名称',
    accounting_standard VARCHAR(64) NOT NULL COMMENT '系统会计准则标识',
    report_type VARCHAR(64) NOT NULL COMMENT '报表业务类型',
    source VARCHAR(32) NOT NULL COMMENT '原系统模板来源代码',
    source_template_code VARCHAR(128) NULL COMMENT '系统草稿复制来源；无来源时NULL',
    enabled TINYINT(1) NOT NULL COMMENT '是否允许复制该系统模板',
    line_count INT UNSIGNED NOT NULL COMMENT '系统模板项目行数；须与行表对账',
    publish_status VARCHAR(32) NOT NULL COMMENT '系统模板稳定发布状态',
    subject_version_code VARCHAR(64) NULL COMMENT '系统科目模板版本原值；不得按当前年度补历史',
    current_version VARCHAR(64) NULL COMMENT '当前已形成系统发布版本',
    visible_columns_json JSON NOT NULL COMMENT '当前完整列设置数组和顺序',
    original_updated_at_iso VARCHAR(64) NULL COMMENT '旧模板Instant原文本含纳秒；未记载则未知',
    create_time DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) COMMENT '物理记录创建时刻',
    update_time DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6) COMMENT '物理记录最近更新时间',
    PRIMARY KEY (template_code),
    KEY idx_report_type_enabled (report_type, enabled)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='公共系统报表模板当前配置';

CREATE TABLE IF NOT EXISTS `platform_system_report_template_line` (
    template_code VARCHAR(128) NOT NULL COMMENT '所属系统模板编码',
    item_key VARCHAR(128) NOT NULL COMMENT '模板内稳定项目身份',
    line_no INT NOT NULL COMMENT '连续唯一业务行次；公式不按行次建立身份',
    item_code VARCHAR(128) NULL COMMENT '原项目编码',
    item_name VARCHAR(256) NOT NULL COMMENT '原项目名称',
    item_type VARCHAR(32) NULL COMMENT '原数据公式合计文本等项目类型',
    display_type VARCHAR(32) NULL COMMENT '原表样展示类型',
    display_format VARCHAR(128) NULL COMMENT '原数值展示格式',
    indent_level INT NOT NULL COMMENT '原缩进层级',
    bold TINYINT(1) NULL COMMENT '原粗体标记；未知保留NULL',
    visible TINYINT(1) NULL COMMENT '原可见标记；未知保留NULL',
    remark TEXT NULL COMMENT '原项目备注',
    source_subjects_json JSON NULL COMMENT '系统科目模板取数科目列表',
    source_subject_mappings_json JSON NULL COMMENT '完整科目取数方向口径及显示映射',
    formula TEXT NULL COMMENT '使用稳定项目身份的原公式',
    create_time DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) COMMENT '物理记录创建时刻',
    update_time DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6) COMMENT '物理记录最近更新时间',
    PRIMARY KEY (template_code, item_key),
    UNIQUE KEY uk_template_line_no (template_code, line_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='公共系统报表模板当前项目配置';

CREATE TABLE IF NOT EXISTS `platform_system_report_template_version` (
    template_code VARCHAR(128) NOT NULL COMMENT '所属公共系统模板编码',
    version_code VARCHAR(64) NOT NULL COMMENT '系统模板内不可变发布版本码',
    configuration_state VARCHAR(32) NOT NULL COMMENT 'COMPLETE或LEGACY_INCOMPLETE；读写须强校验，未知或缺失不可用',
    version_origin VARCHAR(32) NOT NULL COMMENT 'SYSTEM_PUBLISH或MIGRATION_BASELINE或LEGACY_IMPORT；重启不重新发布',
    missing_fields_json JSON NOT NULL COMMENT '缺失字段名数组；完整版本必须为空，历史须逐项标明',
    original_payload_json LONGTEXT NULL COMMENT '导入历史的原始UTF-8载荷；不经JSON重序列化',
    original_payload_sha256 CHAR(64) NULL COMMENT '历史原始UTF-8字节SHA256；导入历史必须核对',
    template_metadata_json JSON NULL COMMENT '完整版本必填完整系统模板元数据；未知历史不得补造',
    lines_json JSON NULL COMMENT '完整版本必填原项目行及公式映射快照；未知历史保留空缺',
    visible_columns_json JSON NULL COMMENT '完整版本必填列设置快照及顺序；未知历史保留空缺',
    subject_version_code VARCHAR(64) NULL COMMENT '完整版本必填实际系统科目模板绑定；未知历史保留空缺',
    original_published_at_iso VARCHAR(64) NULL COMMENT '已知原Instant文本含纳秒；完整版本必填，不从更新时间推算',
    reason TEXT NULL COMMENT '完整版本必填原发布原因；未知历史保留空缺',
    operator_name VARCHAR(1024) NULL COMMENT '完整版本必填原发布主体身份；未知历史保留空缺',
    change_summary TEXT NULL COMMENT '完整版本必填原配置变更摘要；未知历史保留空缺',
    content_sha256 CHAR(64) NULL COMMENT '完整版本必填不可变配置摘要；缺失历史不得冒充完整摘要',
    create_time DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) COMMENT '物理追加时刻；不冒充原发布时间',
    PRIMARY KEY (template_code, version_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='公共系统报表模板不可变发布配置';
