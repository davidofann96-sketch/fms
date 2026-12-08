-- 原模块12资金制证规则、执行汇总及逐笔结果的企业表组初始结构。
-- 仅准备模板文本；完整目录、版本接管、备份、迁移对账及恢复门禁就绪前不得永久安装。
-- 迁入保留旧ID、规则版本、明细顺序、NULL、金额与原LocalDateTime文本；不补造历史模板或凭证关联。
-- 新任务主档、明细及审计必须同事务使用实际生成ID；MySQL DDL不可当作业务事务回滚。
-- 失败时核对精确对象并重试或使用已验证备份恢复，不删除共享来源，不清理其他企业。

CREATE TABLE IF NOT EXISTS `${tenant_code}_fund_voucher_rule` (
    `rule_id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '本企业规则版本身份，迁移保留旧ID，新记录由本表发号',
    `version` INT NOT NULL COMMENT '原规则版本号，同名版本发号由可信企业排他事务核验',
    `rule_name` LONGTEXT NULL COMMENT '原规则名称，保留大小写、空白及NULL，不截断',
    `account_code` TEXT NULL COMMENT '原资金账户代码，关联本企业账户，空串与NULL分别保留',
    `direction` TEXT NULL COMMENT '原收支方向代码，由应用按正式业务含义校验',
    `settlement_method_code` TEXT NULL COMMENT '原结算方式代码，关联本企业结算方式',
    `counterparty_keyword` LONGTEXT NULL COMMENT '原对方匹配关键词，空串与NULL分别保留',
    `summary_keyword` LONGTEXT NULL COMMENT '原摘要匹配关键词，空串与NULL分别保留',
    `min_amount` DECIMAL(18,6) NULL DEFAULT NULL COMMENT '原最小金额，NULL仍保留，现有匹配按零下限解释',
    `max_amount` DECIMAL(18,6) NULL DEFAULT NULL COMMENT '原最大金额，NULL表示匹配时没有金额上限',
    `effective_start` TEXT NULL COMMENT '原生效开始期间文本，由应用校验年月契约',
    `effective_end` TEXT NULL COMMENT '原生效结束期间文本，由应用校验年月契约',
    `priority` INT NOT NULL COMMENT '原匹配优先级，不用默认值掩盖缺失',
    `counterpart_subject_code` TEXT NULL COMMENT '原对方科目代码，关联适用年度的本企业科目',
    `enabled` TINYINT UNSIGNED NOT NULL COMMENT '原启用标志，应用严格接受0或1',
    `automatic` TINYINT UNSIGNED NOT NULL COMMENT '原自动制证标志，应用严格接受0或1',
    `created_at_text` VARCHAR(40) NULL DEFAULT NULL COMMENT '原LocalDateTime的ISO文本及纳秒，不补时区或历史时间',
    `create_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '物理记录创建时间，迁入时记录真实迁入时间',
    `update_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '物理记录更新时间，不替代原规则创建事实',
    PRIMARY KEY (`rule_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='企业资金制证规则版本，历史版本及原匹配条件保留';

CREATE TABLE IF NOT EXISTS `${tenant_code}_fund_voucher_task` (
    `task_id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '本企业执行记录身份，迁移保留旧ID，汇总事务取得新实际ID',
    `year` INT NOT NULL COMMENT '执行目标会计年度',
    `month` INT NOT NULL COMMENT '执行目标月份，应用校验1至12',
    `trigger_source` TEXT NULL COMMENT '原手工或定时等触发来源代码，不重新解释旧值',
    `operator` TEXT NULL COMMENT '原执行操作人事实，受本企业权限和个人信息保护',
    `status` TEXT NULL COMMENT '原任务状态代码，保留部分失败等既有语义',
    `success_count` INT NOT NULL COMMENT '原成功笔数，由应用核对明细和原任务语义',
    `failure_count` INT NOT NULL COMMENT '原失败笔数，不以默认零掩盖缺失',
    `items_is_null` TINYINT UNSIGNED NOT NULL COMMENT '原明细数组为NULL时是1，非NULL包括空数组时是0',
    `started_at_text` VARCHAR(40) NULL DEFAULT NULL COMMENT '原开始LocalDateTime文本及纳秒，不补时区',
    `finished_at_text` VARCHAR(40) NULL DEFAULT NULL COMMENT '原结束LocalDateTime文本及纳秒，缺失保持NULL',
    `create_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '物理记录创建时间，迁入时记录真实迁入时间',
    `update_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '物理记录更新时间，不替代原执行时间',
    PRIMARY KEY (`task_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='企业资金制证执行汇总，与明细及审计同事务保存';

CREATE TABLE IF NOT EXISTS `${tenant_code}_fund_voucher_task_item` (
    `task_id` BIGINT NOT NULL COMMENT '所属本企业执行记录实际ID，应用核验关联，不设物理外键',
    `item_ordinal` INT NOT NULL COMMENT '原明细数组位置，从1开始，保留重复项和顺序',
    `transaction_no` TEXT NULL COMMENT '原资金流水编号，失败时可保留未找到流水的原编号',
    `status` TEXT NULL COMMENT '原逐笔处理状态，保留成功与各类失败事实',
    `message` LONGTEXT NULL COMMENT '原结果或失败说明，空串与NULL分别保留',
    `rule_id` BIGINT NULL DEFAULT NULL COMMENT '命中规则的原版本身份，未命中保持NULL',
    `rule_version` INT NULL DEFAULT NULL COMMENT '命中规则的原版本号，缺失不从当前规则补填',
    `voucher_id` BIGINT NULL DEFAULT NULL COMMENT '原生成或关联凭证ID，失败未生成时保持NULL',
    `voucher_no` TEXT NULL COMMENT '原凭证编号，空串与NULL分别保留',
    `create_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '物理记录创建时间，迁入时记录真实迁入时间',
    `update_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '物理记录更新时间，不补造业务发生时间',
    PRIMARY KEY (`task_id`, `item_ordinal`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='企业资金制证逐笔执行事实，数组NULL状态由汇总表记录';
