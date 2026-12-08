-- 公共系统预置科目模板、年度版本和变更历史；旧 SYSTEM JSON 不属于企业表组。
-- 本迁移只加表，不回填或切换权威；应用切换须与旧值回填在同一 test 停机窗口完成。
-- DDL 不能事务回滚：失败时停机核对已建结构，保留旧共享记录，不自动删表或覆盖恢复。
-- 仅系统管理员维护，企业初始化和授权引用读取；不自动清理历史，删除另核备份与授权。

CREATE TABLE system_accounting_subject_template (
    year INT NOT NULL COMMENT '系统预置模板所属会计年度',
    version_code VARCHAR(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_as_cs NOT NULL COMMENT '系统预置科目版本编码',
    subject_code VARCHAR(64) NOT NULL COMMENT '预置版本内稳定科目编码',
    parent_code VARCHAR(64) NOT NULL COMMENT '父级预置科目编码；空字符串表示一级科目',
    subject_name VARCHAR(128) NOT NULL COMMENT '预置科目名称',
    category VARCHAR(24) NOT NULL COMMENT '科目类别的稳定业务代码',
    direction VARCHAR(16) NOT NULL COMMENT '借贷方向的稳定业务代码',
    level TINYINT UNSIGNED NOT NULL COMMENT '预置科目层级',
    enabled TINYINT(1) NOT NULL COMMENT '后续引用时是否可选用',
    source VARCHAR(32) NOT NULL COMMENT '原系统模板来源类型，迁移保留原值',
    leaf TINYINT(1) NOT NULL COMMENT '是否为末级预置科目',
    remark VARCHAR(512) NOT NULL COMMENT '预置科目用途说明；空字符串表示未填写',
    used_by_json JSON NOT NULL COMMENT '原引用标识集合，迁移时保留原值',
    create_time DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) COMMENT '物理记录创建时间；历史回填为迁入时间',
    update_time DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6) COMMENT '物理记录最近更新时间',
    PRIMARY KEY (year, version_code, subject_code),
    KEY idx_year_version_parent (year, version_code, parent_code),
    KEY idx_year_version_category (year, version_code, category)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='平台系统预置会计科目模板';

CREATE TABLE platform_system_subject_version (
    year INT NOT NULL COMMENT '系统预置版本所属会计年度',
    version_code VARCHAR(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_as_cs NOT NULL COMMENT '系统预置科目版本编码',
    status VARCHAR(16) NOT NULL COMMENT '草稿、已发布或已取消发布等版本状态',
    effective_years VARCHAR(128) NOT NULL COMMENT '现行适用年度范围原值',
    auto_reuse TINYINT(1) NOT NULL COMMENT '是否允许下年度沿用此版本',
    original_created_at_iso VARCHAR(40) NOT NULL COMMENT '原版本创建时刻的完整 UTC ISO 文本，保留纳秒精度',
    create_time DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) COMMENT '物理记录创建时间；历史回填为迁入时间',
    update_time DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6) COMMENT '物理记录最近更新时间',
    PRIMARY KEY (year, version_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='平台系统预置科目年度版本';

CREATE TABLE platform_system_subject_change (
    change_id BIGINT NOT NULL AUTO_INCREMENT COMMENT '原系统模板变更 ID 保留，新值由公共表生成',
    year INT NOT NULL COMMENT '变更所属会计年度',
    version_code VARCHAR(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_as_cs NOT NULL COMMENT '受影响系统预置版本',
    subject_code VARCHAR(64) NOT NULL COMMENT '受影响预置科目编码',
    subject_name VARCHAR(128) NOT NULL COMMENT '变更时预置科目名称快照',
    category VARCHAR(24) NOT NULL COMMENT '变更时科目类别快照',
    level TINYINT UNSIGNED NOT NULL COMMENT '变更时科目层级快照',
    parent_code VARCHAR(64) NOT NULL COMMENT '变更时父级编码；空字符串表示一级科目',
    leaf TINYINT(1) NOT NULL COMMENT '变更时是否末级科目',
    enabled TINYINT(1) NOT NULL COMMENT '变更时是否启用',
    direction VARCHAR(16) NOT NULL COMMENT '变更时借贷方向',
    auxiliary_rule VARCHAR(512) NULL COMMENT '变更时辅助规则说明原值',
    change_type VARCHAR(32) NOT NULL COMMENT '新增、编辑等变更类型代码',
    change_summary VARCHAR(1024) NOT NULL COMMENT '系统模板变更内容摘要',
    operator_identifier VARCHAR(128) NOT NULL COMMENT '现行操作人标识原值',
    change_reason VARCHAR(1024) NOT NULL COMMENT '系统模板变更原因原值',
    effective_at_iso VARCHAR(40) NOT NULL COMMENT '原变更生效时刻的完整 UTC ISO 文本，保留纳秒精度',
    create_time DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) COMMENT '物理记录创建时间；旧记录回填为迁入时间',
    PRIMARY KEY (change_id),
    KEY idx_year_change (year, change_id),
    KEY idx_year_subject (year, subject_code, change_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='平台系统预置科目变更历史';
