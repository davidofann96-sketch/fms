-- 企业科目、版本身份、年度启用关系与变更记录的加法目标结构；SYSTEM 系统预置另归公共模板，不在此建表。
-- 仅由可信公共企业身份、完整目录版本与同一停机窗口的备份／结构核验驱动；不得单独 Apply。
-- 旧共享记录保留；DDL 失败留下的空表须精确比对，不能假定回滚或覆盖重建。

CREATE TABLE IF NOT EXISTS `${tenant_code}_accounting_subject` (
    year INT NOT NULL COMMENT '企业会计科目所属会计年度',
    version_code VARCHAR(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_as_cs NOT NULL COMMENT '企业年度科目版本编码',
    subject_code VARCHAR(64) NOT NULL COMMENT '企业版本内的稳定科目编码',
    parent_code VARCHAR(64) NOT NULL COMMENT '父级科目编码；空字符串表示一级科目',
    subject_name VARCHAR(128) NOT NULL COMMENT '科目名称',
    category VARCHAR(24) NOT NULL COMMENT '科目类别的稳定业务代码',
    direction VARCHAR(16) NOT NULL COMMENT '借贷方向的稳定业务代码',
    level TINYINT UNSIGNED NOT NULL COMMENT '科目层级',
    enabled TINYINT(1) NOT NULL COMMENT '是否允许新业务使用',
    source VARCHAR(32) NOT NULL COMMENT '系统预置、企业自建或导入等来源类型',
    leaf TINYINT(1) NOT NULL COMMENT '是否为末级科目',
    remark VARCHAR(512) NOT NULL COMMENT '科目用途说明；空字符串表示未填写',
    used_by_json JSON NOT NULL COMMENT '现有业务引用标识集合；迁移时保留原值',
    source_template_code VARCHAR(64) NULL COMMENT '所引用系统模板编码；旧记录无来源快照时未知',
    source_template_version VARCHAR(64) NULL COMMENT '所引用系统模板版本；旧记录无来源快照时未知',
    generated_at_utc DATETIME(6) NULL COMMENT '由系统模板生成的 UTC 时刻；旧记录缺失时未知',
    generated_by_user_id BIGINT NULL COMMENT '生成人的公共用户 ID；旧记录缺失时未知',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '物理记录创建时间；旧记录回填为迁入时间',
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '物理记录最近更新时间',
    subject_id BIGINT NULL COMMENT '版本内科目行的真实正整数身份，旧行未知为NULL',
    stable_subject_id BIGINT NULL COMMENT '企业内科目业务稳定身份，仅在新建或显式继承已核来源时赋值',
    inherited_from_subject_id BIGINT NULL COMMENT '同企业明确复制或年度续用的直接来源行身份，新建及未知来源为NULL',
    inherited_from_revision BIGINT NULL COMMENT '复制或年度续用时实际读取的来源内容修订，新建及未知为NULL',
    content_revision BIGINT NULL COMMENT '该版本内科目行的真实正递增内容修订，旧来源未知为NULL',
    PRIMARY KEY (year, version_code, subject_code),
    KEY idx_year_version_parent (year, version_code, parent_code),
    KEY idx_year_version_category (year, version_code, category),
    UNIQUE KEY uk_subject_id (subject_id),
    UNIQUE KEY uk_subject_stable_version (year, version_code, stable_subject_id),
    KEY idx_subject_inherited (inherited_from_subject_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='企业年度科目版本中的科目';

CREATE TABLE IF NOT EXISTS `${tenant_code}_accounting_subject_version` (
    version_code VARCHAR(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_as_cs NOT NULL COMMENT '企业内唯一的逻辑科目版本编码，跨年沿用时不重复建身份',
    origin_year INT NOT NULL COMMENT '首次创建该版本的会计年度',
    auto_reuse TINYINT(1) NOT NULL COMMENT '下年度是否自动沿用此版本',
    original_created_at_iso VARCHAR(40) NOT NULL COMMENT '首次创建该逻辑版本的完整 UTC ISO 时刻，保留纳秒精度',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '物理记录创建时间；旧记录回填为迁入时间',
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '物理记录最近更新时间',
    lifecycle_status VARCHAR(16) NULL COMMENT '全局生命周期 DRAFT、ACTIVE、ARCHIVED，旧状态待核为NULL',
    code_retired TINYINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '版本码占用状态：0为业务身份，1为合法删除后保留原码',
    PRIMARY KEY (version_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='企业会计科目逻辑版本身份';

CREATE TABLE IF NOT EXISTS `${tenant_code}_accounting_subject_year_version` (
    year INT NOT NULL COMMENT '该关系所属会计年度',
    version_code VARCHAR(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_as_cs NOT NULL COMMENT '企业逻辑科目版本编码',
    status VARCHAR(16) NOT NULL COMMENT '该年度启用或停用状态',
    effective_years VARCHAR(128) NOT NULL COMMENT '旧年度版本适用年度范围原值',
    original_year_created_at_iso VARCHAR(40) NOT NULL COMMENT '旧年度版本原创建时刻的完整 UTC ISO 文本',
    active_year INT GENERATED ALWAYS AS (CASE WHEN status = '启用' THEN year ELSE NULL END) STORED COMMENT '仅启用关系占用年度唯一键',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '物理记录创建时间；旧记录回填为迁入时间',
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '物理记录最近更新时间',
    PRIMARY KEY (year, version_code),
    UNIQUE KEY uk_active_year (active_year),
    KEY idx_version_year (version_code, year)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='企业科目版本按年度启用关系及历史';

CREATE TABLE IF NOT EXISTS `${tenant_code}_accounting_subject_year_event` (
    event_id BIGINT NOT NULL AUTO_INCREMENT COMMENT '年度版本启停事件 ID，仅追加',
    year INT NOT NULL COMMENT '发生启停的会计年度',
    version_code VARCHAR(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_as_cs NOT NULL COMMENT '受影响的逻辑科目版本编码',
    action_code VARCHAR(16) NOT NULL COMMENT '迁移基线、启用或停用动作代码',
    effective_at_iso VARCHAR(40) NULL COMMENT '新动作实际生效的完整 UTC ISO 时刻；旧基线未知时为空',
    source_snapshot_json JSON NULL COMMENT '旧年度版本记录原值快照；新动作无旧来源时为空',
    operator_identifier VARCHAR(128) NOT NULL COMMENT '操作人稳定标识；系统自动续用使用系统标识',
    change_reason VARCHAR(1024) NOT NULL COMMENT '启停原因',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '物理事件入库时间',
    PRIMARY KEY (event_id),
    KEY idx_year_event (year, event_id),
    KEY idx_version_event (version_code, event_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='企业科目版本年度启停不可变事件';

CREATE TABLE IF NOT EXISTS `${tenant_code}_accounting_subject_change` (
    change_id BIGINT NOT NULL AUTO_INCREMENT COMMENT '原变更 ID，迁移保留；新记录由本企业表生成',
    year INT NOT NULL COMMENT '变更所属会计年度',
    version_code VARCHAR(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_as_cs NOT NULL COMMENT '变更所属企业科目版本',
    subject_code VARCHAR(64) NOT NULL COMMENT '受影响企业科目编码',
    subject_name VARCHAR(128) NOT NULL COMMENT '变更时的科目名称快照',
    category VARCHAR(24) NOT NULL COMMENT '变更时的科目类别快照',
    level TINYINT UNSIGNED NOT NULL COMMENT '变更时的科目层级快照',
    parent_code VARCHAR(64) NOT NULL COMMENT '变更时的父级编码；空字符串表示一级科目',
    leaf TINYINT(1) NOT NULL COMMENT '变更时是否末级科目',
    enabled TINYINT(1) NOT NULL COMMENT '变更时是否启用',
    direction VARCHAR(16) NOT NULL COMMENT '变更时借贷方向',
    auxiliary_rule VARCHAR(512) NULL COMMENT '变更时的辅助规则说明，旧值原样保留',
    change_type VARCHAR(32) NOT NULL COMMENT '新增、编辑等变更类型代码',
    change_summary VARCHAR(1024) NOT NULL COMMENT '变更内容摘要',
    operator_identifier VARCHAR(128) NOT NULL COMMENT '现行操作人标识原值',
    change_reason VARCHAR(1024) NOT NULL COMMENT '变更原因原值',
    effective_at_iso VARCHAR(40) NOT NULL COMMENT '原变更生效时刻的完整 UTC ISO 文本，保留纳秒精度',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '物理记录创建时间；旧记录回填为迁入时间',
    PRIMARY KEY (change_id),
    KEY idx_year_change (year, change_id),
    KEY idx_year_subject (year, subject_code, change_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='企业会计科目变更历史';
