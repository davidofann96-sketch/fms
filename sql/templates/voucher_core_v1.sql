-- 原模块07凭证、分录及手工模板的企业表组结构；只准备文本，不批准永久安装。
-- 前缀只由可信企业事实解析；全部原ID、数组、金额、版本及有效引用须预检、备份、对账并验证恢复。
-- 手工与映射模板按企业、来源种类、原ID共同识别，接入统一引擎；旧来源在单独清理授权前保留。
-- 失败核对精确对象后按已验证备份恢复；不截断原字段、不补造旧版本、时间、状态或快照。

CREATE TABLE IF NOT EXISTS `${tenant_code}_voucher` (
    `voucher_id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '本企业内部凭证身份，原ID及有效引用保持，不能当正式编号',
    `year` INT NOT NULL COMMENT '原凭证会计年度，与本企业年度科目版本及期间核验',
    `month` INT NOT NULL COMMENT '原凭证会计月份，不按当前日期补值',
    `period_id` VARBINARY(256) NOT NULL COMMENT '本企业月度期间ID的严格UTF8字节，须与凭证年度和月份一致',
    `version_code` VARCHAR(64) NULL COMMENT '原科目版本编码，缺失不填当前版本',
    `voucher_type` LONGTEXT NULL COMMENT '原凭证字，例如记；不是凭证类型编码GL，不猜当前类型',
    `internal_no` LONGTEXT NULL COMMENT '原内部业务流水号，与正式凭证编号分开',
    `formal_no` LONGTEXT NULL COMMENT '原正式编号，NULL与空串分别保留，不截断或哈希替换身份',
    `voucher_date` DATE NULL DEFAULT NULL COMMENT '原凭证业务日期，新写按正式期间及日期规则校验',
    `summary` LONGTEXT NULL COMMENT '原主档摘要，缺失与空串分别保留',
    `source` LONGTEXT NULL COMMENT '原来源说明，不据显示文本推导新模板或企业身份',
    `source_no` LONGTEXT NULL COMMENT '原单编号或追溯文本，不按当前业务数据重建',
    `source_version` INT NULL DEFAULT NULL COMMENT '原可空来源版本，NULL不补零',
    `status` LONGTEXT NULL COMMENT '原业务状态文本及代码保持既有含义，不因迁移改义',
    `created_by` LONGTEXT NULL COMMENT '原制单人标识，保留用户名事实，不转换为当前用户ID',
    `creator_user_id` BIGINT NULL COMMENT '真实已核制单人稳定用户ID，历史未知及无用户主体保留NULL',
    `reviewed_by` LONGTEXT NULL COMMENT '原复核人标识，缺失不填迁入操作者',
    `posted_by` LONGTEXT NULL COMMENT '原记账人标识，缺失不填当前操作者',
    `created_at` VARCHAR(40) NULL COMMENT '原制单LocalDateTime完整ISO文本，保留纳秒，不假设UTC',
    `reviewed_at` VARCHAR(40) NULL COMMENT '原复核业务时间，NULL不补当前时间',
    `posted_at` VARCHAR(40) NULL COMMENT '原记账业务时间，NULL不补当前时间',
    `submission_version` INT NULL DEFAULT NULL COMMENT '原实际提交计数，字段缺失保持NULL；新凭证明确从0开始',
    `entries_is_null` TINYINT UNSIGNED NOT NULL COMMENT '原分录数组NULL为1，非NULL含空数组为0，应用严格校验',
    `create_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '真实物理创建时间，不冒充原制单时间',
    `update_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '真实物理更新时间，不覆盖原业务操作时间',
    `ever_posted` TINYINT UNSIGNED NULL COMMENT '曾正式记账为1，新建未记账为0，历史未核实为NULL',
    `voucher_type_id` VARCHAR(64) NULL COMMENT '本企业凭证类型稳定编码，历史未经核实保留NULL',
    `sequence_no` INT NULL COMMENT '本期同类型正式序号，未记账或历史未经核实保留NULL',
    `draft_revision` BIGINT NOT NULL DEFAULT 1 COMMENT '草稿内容与编辑资格修订，从1开始',
    `manual_origin_verified` TINYINT UNSIGNED NULL DEFAULT NULL COMMENT '经服务端验证的手工来源为1，其他来源待核为NULL',
    `attached_document_count` SMALLINT UNSIGNED NULL DEFAULT NULL COMMENT '凭证附单据数，0至999，NULL表示缺少来源',
    PRIMARY KEY (`voucher_id`),
    KEY `idx_period` (`year`, `month`),
    UNIQUE KEY `uk_voucher_formal_sequence` (`period_id`, `voucher_type_id`, `sequence_no`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs COMMENT='企业凭证主档，可信企业范围内读写，与完整分录及审计同事务';

CREATE TABLE IF NOT EXISTS `${tenant_code}_voucher_entry` (
    `entry_id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '原分录身份，本企业内解释，不按全局裸ID查找',
    `voucher_id` BIGINT NOT NULL COMMENT '所属同企业凭证原ID，关联必须核实',
    `entry_ordinal` INT NOT NULL COMMENT '原分录数组位置，从1开始，不能用业务行号去重',
    `line_no` INT NOT NULL COMMENT '原业务分录行号，与数组位置分别保留',
    `subject_code` VARCHAR(64) NULL COMMENT '原科目编码，按主档原年度及版本核验',
    `subject_name` LONGTEXT NULL COMMENT '原科目名称快照，不用当前名称回填',
    `summary` LONGTEXT NULL COMMENT '原分录摘要，NULL与空串分别保留',
    `debit_amount` DECIMAL(18,6) NULL DEFAULT NULL COMMENT '原借方金额，NULL零负数原值保留，超限停止来源',
    `credit_amount` DECIMAL(18,6) NULL DEFAULT NULL COMMENT '原贷方金额，NULL零负数原值保留，不静默舍入',
    `cash_flow_item_key` LONGTEXT NULL COMMENT '原现金流项目身份，缺失不按当前目录猜测',
    `source_line_no` LONGTEXT NULL COMMENT '原单明细行号，空值与聚合来源分别保留',
    `source_aggregation_key` LONGTEXT NULL COMMENT '原金额聚合键，不按新规则重新计算历史',
    `source_rule_entry_sequence` INT NULL DEFAULT NULL COMMENT '原可空来源规则分录序号，不补零',
    `auxiliaries_is_null` TINYINT UNSIGNED NOT NULL COMMENT '原辅助项数组NULL为1，非NULL含空数组为0',
    `source_line_nos_is_null` TINYINT UNSIGNED NOT NULL COMMENT '原来源行集合NULL为1，非NULL含空数组为0，不用构造器补历史',
    `create_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '真实物理创建时间',
    `update_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '真实物理更新时间',
    PRIMARY KEY (`entry_id`),
    UNIQUE KEY `uk_voucher_ordinal` (`voucher_id`, `entry_ordinal`),
    KEY `idx_subject_voucher` (`subject_code`, `voucher_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs COMMENT='企业凭证有序分录，与同企业主档及全部子项同事务';

CREATE TABLE IF NOT EXISTS `${tenant_code}_voucher_entry_auxiliary` (
    `entry_id` BIGINT NOT NULL COMMENT '所属同企业分录原ID',
    `auxiliary_ordinal` INT NOT NULL COMMENT '原辅助数组位置，从1开始，保留重复项',
    `dim_code` VARCHAR(64) NULL COMMENT '原辅助类型稳定编码，须核实本企业关联',
    `dim_name` LONGTEXT NULL COMMENT '原维度名称事实，不替换为当前名称',
    `value_code` VARCHAR(64) NULL COMMENT '原辅助值稳定编码，与显示值分开',
    `value_name` LONGTEXT NULL COMMENT '原辅助显示值，NULL与空串分别保留',
    `create_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '真实物理创建时间',
    `update_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '真实物理更新时间',
    PRIMARY KEY (`entry_id`, `auxiliary_ordinal`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs COMMENT='企业凭证分录辅助事实，按原数组次序保留，不按名称归并';

CREATE TABLE IF NOT EXISTS `${tenant_code}_voucher_entry_source_line` (
    `entry_id` BIGINT NOT NULL COMMENT '所属同企业分录原ID',
    `source_ordinal` INT NOT NULL COMMENT '原来源行集合位置，从1开始，保留重复及顺序',
    `source_line_no` LONGTEXT NULL COMMENT '原来源行值，原NULL元素不填字符串或丢弃',
    `create_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '真实物理创建时间',
    `update_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '真实物理更新时间',
    PRIMARY KEY (`entry_id`, `source_ordinal`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs COMMENT='企业凭证分录原来源行集合，保存原追溯事实，不展开后续产品';

CREATE TABLE IF NOT EXISTS `${tenant_code}_voucher_entry_template` (
    `template_id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '原手工分录模板ID，须连同可信企业及ENTRY来源解释',
    `year` INT NOT NULL COMMENT '原模板所属科目年度，不用当前年回填',
    `version_code` VARCHAR(64) NULL COMMENT '原模板科目版本，缺失须核来源',
    `template_name` LONGTEXT NULL COMMENT '原模板名称，不与另一来源同名模板合并',
    `created_by` LONGTEXT NULL COMMENT '原模板创建人用户名事实',
    `creator_user_id` BIGINT NULL COMMENT '真实已核模板创建人稳定用户ID，历史未知及无用户主体保留NULL',
    `created_at` VARCHAR(40) NULL COMMENT '原模板创建ISO业务时间，保留纳秒',
    `updated_at` VARCHAR(40) NULL COMMENT '原模板更新ISO业务时间，不补造旧修改记录',
    `entries_is_null` TINYINT UNSIGNED NOT NULL COMMENT '原模板分录数组NULL为1，非NULL含空数组为0',
    `enabled` TINYINT UNSIGNED NOT NULL COMMENT '核实后的真实当前可用状态，1启用0停用，不默认补旧字段',
    `archived` TINYINT UNSIGNED NOT NULL COMMENT '真实当前归档状态，归档保留原主明细和历史，1归档0未归档',
    `create_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '真实物理创建时间',
    `update_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '真实物理更新时间',
    PRIMARY KEY (`template_id`),
    KEY `idx_year_state` (`year`, `archived`, `enabled`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs COMMENT='统一模板引擎的企业手工分录存储适配，不能另成一套模板权威';

CREATE TABLE IF NOT EXISTS `${tenant_code}_voucher_entry_template_line` (
    `template_id` BIGINT NOT NULL COMMENT '所属同企业ENTRY手工模板原ID，不按用途猜来源',
    `entry_ordinal` INT NOT NULL COMMENT '原模板分录数组位置，从1开始，保留原顺序',
    `line_no` INT NOT NULL COMMENT '原模板业务分录行号，不替代数组位置',
    `subject_code` VARCHAR(64) NULL COMMENT '原模板科目编码，生成时另核当前适用版本',
    `subject_name` LONGTEXT NULL COMMENT '原模板科目名称事实',
    `summary` LONGTEXT NULL COMMENT '原模板分录摘要，NULL与空串分别保留',
    `direction` LONGTEXT NULL COMMENT '原借贷方向文本，不按枚举顺序重新编码',
    `amount` DECIMAL(18,6) NULL DEFAULT NULL COMMENT '原模板金额，NULL与零分别保留，超精度停止',
    `auxiliaries_is_null` TINYINT UNSIGNED NOT NULL COMMENT '原模板辅助数组NULL为1，非NULL含空数组为0',
    `create_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '真实物理创建时间',
    `update_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '真实物理更新时间',
    PRIMARY KEY (`template_id`, `entry_ordinal`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs COMMENT='企业手工模板有序分录，归档及历史追溯时保留';

CREATE TABLE IF NOT EXISTS `${tenant_code}_voucher_entry_template_aux` (
    `template_id` BIGINT NOT NULL COMMENT '所属同企业ENTRY手工模板原ID',
    `entry_ordinal` INT NOT NULL COMMENT '所属原模板分录数组位置',
    `auxiliary_ordinal` INT NOT NULL COMMENT '原模板辅助数组位置，从1开始，保留重复',
    `dim_code` VARCHAR(64) NULL COMMENT '原辅助类型编码，不能按名称猜历史身份',
    `dim_name` LONGTEXT NULL COMMENT '原维度名称事实',
    `value_code` VARCHAR(64) NULL COMMENT '原辅助值编码，须核同企业关联',
    `value_name` LONGTEXT NULL COMMENT '原辅助显示值，NULL和空串分别保留',
    `create_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '真实物理创建时间',
    `update_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '真实物理更新时间',
    PRIMARY KEY (`template_id`, `entry_ordinal`, `auxiliary_ordinal`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs COMMENT='企业手工模板分录辅助事实，统一引擎读取及复制快照';

CREATE TABLE IF NOT EXISTS `${tenant_code}_voucher_summary` (
    `summary_id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '原企业摘要ID，有效引用及初始计数须核实',
    `category` LONGTEXT NULL COMMENT '原摘要分类，不冒充平台完整预置发布历史',
    `summary_text` LONGTEXT NULL COMMENT '原摘要原文，精确比较，不截断唯一键',
    `usage_count` INT NOT NULL COMMENT '原使用次数，增量与对应凭证同受保护事务',
    `enabled` TINYINT UNSIGNED NOT NULL COMMENT '原实际启用布尔事实，1启用0停用，不由缺失补0',
    `updated_at` VARCHAR(40) NULL COMMENT '原更新ISO业务时间，保留纳秒',
    `create_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '真实物理创建时间',
    `update_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '真实物理更新时间',
    PRIMARY KEY (`summary_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs COMMENT='企业实际常用摘要及使用事实，公共摘要预置来源另核';

CREATE TABLE IF NOT EXISTS `${tenant_code}_voucher_type` (
    `type_code` VARCHAR(64) NOT NULL COMMENT '本企业类型编码，例如GL，保留原身份不与凭证字混用',
    `type_name` LONGTEXT NULL COMMENT '原类型名称，缺失不补当前名称',
    `voucher_word` LONGTEXT NULL COMMENT '原凭证字，例如记，不新增未经确认的唯一性或长度上限',
    `number_prefix` LONGTEXT NULL COMMENT '原正式号前缀，不新增未经确认的长度上限',
    `number_rule` LONGTEXT NULL COMMENT '原编号规则稳定代码，MONTHLY按月YEARLY按年CONTINUOUS连续',
    `default_type` TINYINT UNSIGNED NOT NULL COMMENT '原是否默认布尔事实，清默认与设新默认同排他事务',
    `enabled` TINYINT UNSIGNED NOT NULL COMMENT '原是否启用布尔事实，新动作必须鉴权和校验',
    `system_preset` TINYINT UNSIGNED NOT NULL COMMENT '原是否系统预置标志，不使企业副本变为公共数据',
    `create_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '真实物理创建时间，不补旧初始化日期',
    `update_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '真实物理更新时间',
    PRIMARY KEY (`type_code`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs COMMENT='企业凭证类型副本与自定义事实，普通读取不隐式初始化';
