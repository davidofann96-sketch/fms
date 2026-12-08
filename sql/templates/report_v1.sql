-- 企业报表、配置版本、正式快照及现金流补录的加法目标结构。
-- 依据专项报表切片；旧共享表保留，不单独 Apply，不在本文件回填或切换权威。
-- 安装前核原字段/历史来源、金额范围、可信路由及同窗备份；失败空表须精确比对，不能假定 DDL 回滚。
-- 版本和结果快照只追加；状态/签字及事件写入由应用按同一事务和幂等规则控制，禁止覆盖冻结结果。

CREATE TABLE IF NOT EXISTS `${tenant_code}_report_template` (
    template_code VARCHAR(128) NOT NULL COMMENT '企业内模板编码；旧编码原样保留',
    template_name VARCHAR(256) NOT NULL COMMENT '模板名称',
    accounting_standard VARCHAR(64) NOT NULL COMMENT '会计准则标识',
    report_type VARCHAR(64) NOT NULL COMMENT '资产负债表、利润表或现金流量表业务类型',
    source VARCHAR(32) NOT NULL COMMENT '复制、导入或企业自建等来源代码',
    source_template_code VARCHAR(128) NULL COMMENT '复制来源模板编码；不代替企业模板身份',
    enabled TINYINT(1) NOT NULL COMMENT '是否启用该企业模板',
    line_count INT UNSIGNED NOT NULL COMMENT '业务项目行数；须与行表对账',
    publish_status VARCHAR(32) NOT NULL COMMENT '稳定的业务发布状态',
    subject_version_code VARCHAR(64) NULL COMMENT '绑定的企业逻辑科目版本；缺失不得自动补年度',
    current_version VARCHAR(64) NULL COMMENT '当前配置版本码；保存成功后与完整版本同事务变更',
    visible_columns_json JSON NOT NULL COMMENT '完整当前列设置；数组顺序有业务含义',
    original_updated_at_iso VARCHAR(64) NULL COMMENT '旧模板 Instant 原文本含纳秒；未记载时未知',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '物理记录创建时刻',
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '物理记录最近更新时间',
    PRIMARY KEY (template_code),
    KEY idx_report_type_enabled (report_type, enabled)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='企业报表模板当前配置';

CREATE TABLE IF NOT EXISTS `${tenant_code}_report_template_line` (
    template_code VARCHAR(128) NOT NULL COMMENT '所属企业模板编码',
    item_key VARCHAR(128) NOT NULL COMMENT '模板内稳定项目身份；公式引用使用此键',
    line_no INT NOT NULL COMMENT '连续唯一业务行次；重排不改变项目身份',
    item_code VARCHAR(128) NULL COMMENT '原项目编码；空值与空文本分别保留',
    item_name VARCHAR(256) NOT NULL COMMENT '报表项目名称',
    item_type VARCHAR(32) NULL COMMENT '数据、公式、合计或文本等原项目类型',
    display_type VARCHAR(32) NULL COMMENT '原表样展示类型',
    display_format VARCHAR(128) NULL COMMENT '原展示格式',
    indent_level INT NOT NULL COMMENT '原项目缩进层级',
    bold TINYINT(1) NULL COMMENT '原粗体设置；未知不补默认值',
    visible TINYINT(1) NULL COMMENT '原可见设置；未知不补默认值',
    remark TEXT NULL COMMENT '原项目备注',
    source_subjects_json JSON NULL COMMENT '原取数科目数组；须校验所属科目版本',
    source_subject_mappings_json JSON NULL COMMENT '完整科目取数方向、口径和显示配置',
    formula TEXT NULL COMMENT '使用稳定项目身份的原公式',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '物理记录创建时刻',
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '物理记录最近更新时间',
    PRIMARY KEY (template_code, item_key),
    UNIQUE KEY uk_template_line_no (template_code, line_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='企业模板当前项目及表样配置';

CREATE TABLE IF NOT EXISTS `${tenant_code}_report_template_version` (
    template_code VARCHAR(128) NOT NULL COMMENT '所属企业模板编码',
    version_code VARCHAR(64) NOT NULL COMMENT '企业模板内唯一的不可变配置版本码',
    configuration_state VARCHAR(32) NOT NULL COMMENT 'COMPLETE或LEGACY_INCOMPLETE；读写须强校验，未知或缺失不可用',
    version_origin VARCHAR(32) NOT NULL COMMENT 'BUSINESS_SAVE或MIGRATION_BASELINE或LEGACY_IMPORT；不可伪造来源',
    missing_fields_json JSON NOT NULL COMMENT '缺失字段名数组；完整版本必须为空，历史须逐项标明',
    original_payload_json LONGTEXT NULL COMMENT '导入历史的原始UTF-8载荷；不经JSON重序列化',
    original_payload_sha256 CHAR(64) NULL COMMENT '历史原始UTF-8字节SHA256；导入历史必须核对',
    template_metadata_json JSON NULL COMMENT '完整版本必填完整模板元数据；未知历史不得补造',
    lines_json JSON NULL COMMENT '完整版本必填项目行快照含公式和取数映射；未知历史保留空缺',
    visible_columns_json JSON NULL COMMENT '完整版本必填列设置快照及顺序；未知历史保留空缺',
    subject_version_code VARCHAR(64) NULL COMMENT '完整版本必填实际企业科目版本；未知历史保留空缺',
    original_published_at_iso VARCHAR(64) NULL COMMENT '已知原Instant文本含纳秒；完整版本必填，不以追加时刻补历史',
    reason TEXT NULL COMMENT '完整版本必填形成原因；未知历史保留空缺',
    operator_name VARCHAR(1024) NULL COMMENT '完整版本必填原操作人身份；未知历史保留空缺',
    change_summary TEXT NULL COMMENT '完整版本必填配置变更摘要；未知历史保留空缺',
    content_sha256 CHAR(64) NULL COMMENT '完整版本必填不可变配置摘要；缺失历史不得冒充完整摘要',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '物理追加时刻；不冒充原版本形成时刻',
    PRIMARY KEY (template_code, version_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='企业报表模板不可变配置版本';

CREATE TABLE IF NOT EXISTS `${tenant_code}_report_generation_rule` (
    template_code VARCHAR(128) NOT NULL COMMENT '规则所属企业模板；每模板最多一条规则',
    rule_name VARCHAR(256) NOT NULL COMMENT '企业内唯一的生成规则名称',
    template_name VARCHAR(256) NOT NULL COMMENT '原规则保存的模板名称',
    report_type VARCHAR(64) NOT NULL COMMENT '原规则报表业务类型',
    period_types_json JSON NOT NULL COMMENT '月季中年等生成范围的去重数组；不拆逐期间规则',
    period_label VARCHAR(128) NULL COMMENT '原规则展示期间名称',
    trial_basis VARCHAR(64) NOT NULL COMMENT '原规则取数口径代码',
    generation_mode VARCHAR(64) NOT NULL COMMENT '原规则生成方式代码',
    enabled TINYINT(1) NOT NULL COMMENT '启用状态；旧规则语义冲突合并后须停用',
    migration_conflicts_json JSON NULL COMMENT '旧规则合并的非敏感差异和来源标识；无冲突为NULL',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '物理记录创建时刻',
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '物理记录最近更新时间',
    PRIMARY KEY (template_code),
    UNIQUE KEY uk_rule_name (rule_name),
    KEY idx_rule_enabled (enabled)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='企业模板单条多期间报表生成规则';

CREATE TABLE IF NOT EXISTS `${tenant_code}_financial_report_snapshot` (
    snapshot_id VARCHAR(160) NOT NULL COMMENT '旧快照ID原样保留；新生成每次使用独立身份',
    fiscal_year INT NOT NULL COMMENT '快照所属会计年度',
    fiscal_month INT NOT NULL COMMENT '原查询截止月份',
    report_type VARCHAR(64) NOT NULL COMMENT '报表业务类型',
    template_code VARCHAR(128) NOT NULL COMMENT '实际企业模板编码；禁止直接绑定系统模板',
    template_name VARCHAR(256) NOT NULL COMMENT '生成当时模板名称',
    template_version VARCHAR(64) NOT NULL COMMENT '生成当时企业模板配置版本',
    period_type VARCHAR(32) NOT NULL COMMENT '月季中年等稳定期间类型代码',
    period_label VARCHAR(128) NOT NULL COMMENT '生成当时期间展示名称',
    period_start_month INT NOT NULL COMMENT '固化的期间范围起始月',
    period_end_month INT NOT NULL COMMENT '固化的期间范围结束月',
    generation_method VARCHAR(64) NOT NULL COMMENT '实际生成方式代码',
    data_basis VARCHAR(64) NOT NULL COMMENT '固化取数口径代码',
    prepared_by VARCHAR(1024) NULL COMMENT '原制表人身份；新生成须由可信主体写入',
    reviewed_by VARCHAR(1024) NULL COMMENT '实际复核人；未复核为NULL，与状态事件同事务维护',
    responsible_person VARCHAR(1024) NULL COMMENT '原载荷字段保留供来源核对；新表样负责人签字位置固定留空',
    visible_columns_json JSON NOT NULL COMMENT '生成当时完整列模式和顺序；后续不改',
    rows_json JSON NOT NULL COMMENT '完整冻结行及比较金额等结果；金额须经18位6位精确校验',
    validation_json JSON NOT NULL COMMENT '生成当时完整勾稽与校验结果快照',
    status VARCHAR(32) NOT NULL COMMENT '生成复核锁定或已作废等稳定状态；试算不入本表',
    active_slot TINYINT GENERATED ALWAYS AS (CASE WHEN BINARY status = BINARY '已作废' THEN NULL ELSE 1 END) STORED COMMENT '仅精确已作废状态释放有效槽；未知状态不绕过唯一性',
    content_sha256 CHAR(64) NOT NULL COMMENT '冻结身份口径行列及结果摘要；不含可变状态和复核签字',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '物理记录追加时刻；生成时间由业务事件保存',
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '物理记录最近状态更新时间',
    PRIMARY KEY (snapshot_id),
    UNIQUE KEY uk_active_report (report_type, template_code, period_type, fiscal_year, period_start_month, period_end_month, active_slot),
    KEY idx_year_period (fiscal_year, period_start_month, period_end_month, report_type)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='企业正式报表冻结结果及当前生命周期状态';

CREATE TABLE IF NOT EXISTS `${tenant_code}_financial_report_event` (
    event_id CHAR(36) NOT NULL COMMENT '独立业务事件身份；不复用原审计ID',
    event_key CHAR(64) NOT NULL COMMENT '来源关系或实时操作的稳定幂等摘要；同键异内容拒绝',
    snapshot_id VARCHAR(160) NOT NULL COMMENT '准确关联的企业正式快照ID',
    event_type VARCHAR(32) NOT NULL COMMENT '生成复核锁定解锁或作废等稳定事件类型',
    before_status VARCHAR(32) NULL COMMENT '事件发生前状态；首次生成不存在前状态',
    after_status VARCHAR(32) NOT NULL COMMENT '事件发生后状态',
    operator_name VARCHAR(1024) NOT NULL COMMENT '实际操作主体身份；不得从当前登录人补历史',
    occurred_at_iso VARCHAR(64) NOT NULL COMMENT '原业务事件时刻文本；迁移须核时间口径，不补当前时刻',
    reason TEXT NULL COMMENT '原操作原因；未记载保持NULL',
    source_audit_scope CHAR(64) NULL COMMENT '原审计实例库表身份摘要；同物理来源须统一标识',
    source_audit_event_id BIGINT NULL COMMENT '原审计事件ID；实时事件尚未关联时为NULL',
    content_sha256 CHAR(64) NOT NULL COMMENT '不可变事件业务内容摘要',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '物理追加时刻；不代替原事件时间',
    PRIMARY KEY (event_id),
    UNIQUE KEY uk_event_key (event_key),
    KEY idx_snapshot_events (snapshot_id, create_time),
    KEY idx_source_audit (source_audit_scope, source_audit_event_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='企业正式报表追加状态事件，与业务事实按确认期限保留';

CREATE TABLE IF NOT EXISTS `${tenant_code}_cash_flow_manual_item` (
    fiscal_year INT NOT NULL COMMENT '补录所属会计年度',
    fiscal_month INT NOT NULL COMMENT '补录所属会计月份',
    item_key VARCHAR(128) NOT NULL COMMENT '预置现金流稳定项目身份',
    period_amount DECIMAL(18,6) NOT NULL COMMENT '精确期间补录金额；原18位2位转入前先核范围，不补零',
    remark VARCHAR(500) NOT NULL COMMENT '原调整说明；明确空字符串与未知不同',
    original_updated_at_local DATETIME NULL COMMENT '旧SQL原DATETIME；不冒充原操作事件时间',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '物理记录创建时刻',
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '物理记录最近更新时间',
    PRIMARY KEY (fiscal_year, fiscal_month, item_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='企业现金流人工补录当前金额';

CREATE TABLE IF NOT EXISTS `${tenant_code}_cash_flow_manual_item_change` (
    event_id CHAR(36) NOT NULL COMMENT '独立业务变更事件身份',
    event_key CHAR(64) NOT NULL COMMENT '来源关系或实时操作的稳定幂等摘要；重复不追加',
    fiscal_year INT NOT NULL COMMENT '被调整补录所属年度',
    fiscal_month INT NOT NULL COMMENT '被调整补录所属月份',
    item_key VARCHAR(128) NOT NULL COMMENT '被调整现金流项目身份',
    before_amount DECIMAL(18,6) NOT NULL COMMENT '原调整前精确金额；历史缺失不补零',
    after_amount DECIMAL(18,6) NOT NULL COMMENT '原调整后精确金额',
    operator_name VARCHAR(1024) NOT NULL COMMENT '原实际操作主体身份',
    occurred_at_iso VARCHAR(64) NOT NULL COMMENT '原操作时间及口径，不补当前时刻',
    reason TEXT NOT NULL COMMENT '原调整说明',
    source_audit_scope CHAR(64) NULL COMMENT '原审计物理对象身份摘要；不含连接凭据',
    source_audit_event_id BIGINT NULL COMMENT '原审计事件ID，与业务事件身份分开',
    content_sha256 CHAR(64) NOT NULL COMMENT '不可变变更内容摘要',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '物理追加时刻；不代替原操作时刻',
    PRIMARY KEY (event_id),
    UNIQUE KEY uk_event_key (event_key),
    KEY idx_item_changes (fiscal_year, fiscal_month, item_key, create_time),
    KEY idx_source_audit (source_audit_scope, source_audit_event_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='企业现金流追加调整历史，与业务事实按确认期限保留';
