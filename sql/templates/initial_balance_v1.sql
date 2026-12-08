-- 原模块06期初主档、有序辅助明细及年度封存/试算状态的企业表组初始结构。
-- 仅准备SQL文本，完整目录、版本接管、备份、逐项对账及恢复门禁就绪前不得永久安装。
-- 旧主档没有科目版本，原口径未核实不得填当前版本迁入；辅助稳定编码与名称和值快照分开保存。
-- 保留原键、金额、日期、NULL数组及缺行/false/true状态，不补造历史操作时间。
-- 失败时核对精确对象后重试或按已验证备份恢复，不删除旧共享来源，不影响其他企业。

CREATE TABLE IF NOT EXISTS `${tenant_code}_initial_balance` (
    `year` INT NOT NULL COMMENT '原期初所属会计年度，与可信企业及期间关联核验',
    `period_id` VARBINARY(256) NOT NULL COMMENT '本企业月度期间ID的严格UTF8字节，所属期间年度须等于year',
    `subject_code` VARCHAR(64) COLLATE utf8mb4_0900_as_cs NOT NULL COMMENT '原末级科目编码，保留精确字符串，不截断或按默认排序规则合并',
    `version_code` VARCHAR(64) COLLATE utf8mb4_0900_as_cs NOT NULL COMMENT '可核实的原科目版本编码，禁止用当前版本猜测旧记录',
    `debit_amount` DECIMAL(18,6) NULL DEFAULT NULL COMMENT '原期初借方金额，NULL与零分别保留，超限或超精度停止来源',
    `credit_amount` DECIMAL(18,6) NULL DEFAULT NULL COMMENT '原期初贷方金额，NULL与零分别保留，不默认补零',
    `initial_date` DATE NULL DEFAULT NULL COMMENT '原期初日期，缺失保持NULL，新写行为按已确认启用期间首日规则',
    `remark` LONGTEXT NULL COMMENT '原期初备注，空串与NULL分别保留，受本企业读取和导出权限保护',
    `details_is_null` TINYINT UNSIGNED NOT NULL COMMENT '原辅助明细数组为NULL时是1，非NULL包括空数组时是0',
    `create_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '物理记录创建时间，历史迁入记录真实迁入时间',
    `update_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '物理记录更新时间，不补造旧期初业务操作时间',
    balance_direction VARCHAR(8) NULL COMMENT '期初余额实际方向借或贷，旧记录未保存为NULL',
    amount_text LONGTEXT NULL COMMENT '期初金额的输入原文，未留存为NULL',
    PRIMARY KEY (`year`, `period_id`, `subject_code`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs COMMENT='企业期初余额主档，按同企业期间ID和科目身份保存来源版本';

CREATE TABLE IF NOT EXISTS `${tenant_code}_initial_balance_detail` (
    `year` INT NOT NULL COMMENT '所属同企业主档的原会计年度',
    `period_id` VARBINARY(256) NOT NULL COMMENT '所属本企业主档的月度期间ID，字节值及所属年度须一致',
    `subject_code` VARCHAR(64) COLLATE utf8mb4_0900_as_cs NOT NULL COMMENT '所属主档的原科目编码，比较语义与主档相同',
    `detail_ordinal` INT NOT NULL COMMENT '原明细数组位置，从1开始，保留重复项和完整顺序',
    `dim_code` VARCHAR(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '本企业稳定辅助维度编码，比较语义与辅助类型一致',
    `value_code` VARCHAR(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '本企业稳定辅助值编码，比较语义与辅助值一致',
    `dimension_name` LONGTEXT NULL COMMENT '期初录入时的维度显示名称快照，不作为身份',
    `dimension_value` LONGTEXT NULL COMMENT '期初录入时的维度值显示快照，不作为身份',
    `debit_amount` DECIMAL(18,6) NULL DEFAULT NULL COMMENT '原明细借方金额，NULL和零分别保留',
    `credit_amount` DECIMAL(18,6) NULL DEFAULT NULL COMMENT '原明细贷方金额，NULL和零分别保留',
    `remark` LONGTEXT NULL COMMENT '原明细备注，空串和NULL分别保留',
    `create_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '物理记录创建时间，迁入时记录真实迁入时间',
    `update_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '物理记录更新时间，不代表历史明细发生时间',
    PRIMARY KEY (`year`, `period_id`, `subject_code`, `detail_ordinal`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs COMMENT='企业期初辅助明细，按同企业期间和科目关联并保留稳定编码与名称快照';

CREATE TABLE IF NOT EXISTS `${tenant_code}_initial_balance_year_state` (
    `year` INT NOT NULL COMMENT '原封存和试算状态所属年度，两个旧命名空间分别核对',
    `sealed` TINYINT UNSIGNED NULL DEFAULT NULL COMMENT 'NULL为原封存来源缺行，0为显式未封存，1为已封存，应用严格校验',
    `balanced` TINYINT UNSIGNED NULL DEFAULT NULL COMMENT 'NULL为原试算来源缺行，0为显式未平衡，1为平衡，清试算不清封存事实',
    `create_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '物理记录创建时间，不冒充原封存或试算操作时间',
    `update_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '物理记录更新时间，不补造旧操作人或时间',
    PRIMARY KEY (`year`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs COMMENT='企业期初年度状态，保留封存和试算各自的来源存在性';
