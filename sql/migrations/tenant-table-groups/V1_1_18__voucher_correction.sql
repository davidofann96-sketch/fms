-- 07受控更正链及原分录范围，只为目标企业新增两表。旧凭证、正式号和历史效果不回填。
-- 中断后核对具名表的精确结构，只续建已证实缺失的目标；已形成的预占和记账结果须与凭证一起保全。

CREATE TABLE IF NOT EXISTS `${tenant_code}_voucher_correction` (
    `correction_id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '同企业更正链稳定身份',
    `original_voucher_id` BIGINT NOT NULL COMMENT '保持原号和会计事实的原凭证ID',
    `original_voucher_version` BIGINT NOT NULL COMMENT '已核原凭证的不可变记账版本',
    `command_key` CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '可信来源首次分配并在重试时复用的命令UUID',
    `command_content` LONGTEXT NOT NULL COMMENT '用于同键同内容比较的完整规范化命令，不依赖摘要判断相同',
    `source_proof` LONGTEXT NOT NULL COMMENT '权威来源对象、版本、动作及原处理依据',
    `correction_method` VARCHAR(32) NOT NULL COMMENT '按原更正合同采用的处理方式',
    `reason` LONGTEXT NOT NULL COMMENT '实际发起的更正原因',
    `accounting_date` DATE NOT NULL COMMENT '本次更正经核准的会计日期',
    `verified_by` BIGINT NOT NULL COMMENT '可信核实主体的稳定身份',
    `verified_at` DATETIME NOT NULL COMMENT '来源及原范围核实时刻',
    `successor_voucher_id` BIGINT NULL COMMENT '单链关联的实际后继凭证，尚无后继时为空',
    PRIMARY KEY (`correction_id`),
    UNIQUE KEY uk_voucher_correction_command (`command_key`, `original_voucher_id`),
    KEY idx_voucher_correction_original (`original_voucher_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs COMMENT='企业凭证受控更正链';

CREATE TABLE IF NOT EXISTS `${tenant_code}_voucher_correction_range` (
    `range_id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '同企业更正范围记录身份',
    `correction_id` BIGINT NOT NULL COMMENT '所属同企业更正链身份',
    `original_entry_id` BIGINT NOT NULL COMMENT '原已记账分录身份，锁定并累计该行的全部更正链',
    `original_entry_version` BIGINT NOT NULL COMMENT '已核原分录的不可变版本',
    `partition_sha256` CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '完整范围分区元组摘要，命中后仍比较原元组',
    `partition_content` LONGTEXT NOT NULL COMMENT '规范化权威方向、币种计量和完整稳定组合元组',
    `original_debit` DECIMAL(18,6) NOT NULL COMMENT '原实际借方金额，保留合法符号',
    `original_credit` DECIMAL(18,6) NOT NULL COMMENT '原实际贷方金额，保留合法符号',
    `original_amount` DECIMAL(18,6) NOT NULL COMMENT '原币影响额，保留合法符号',
    `functional_amount` DECIMAL(18,6) NOT NULL COMMENT '本位币影响额，保留合法符号',
    `original_proof` LONGTEXT NOT NULL COMMENT '原金额精度、完整组合和分类依据的不可变原事实',
    `original_capacity` DECIMAL(18,6) NOT NULL COMMENT '先核权威实际方向和计量后得到的非负原合法容量',
    `reserved_amount` DECIMAL(18,6) NOT NULL COMMENT '本次更正尚未记账的当前预占',
    `completed_amount` DECIMAL(18,6) NOT NULL COMMENT '本次已实际反向记账的累计，永久计入本用途',
    `released_amount` DECIMAL(18,6) NOT NULL COMMENT '本次已合法释放的预占累计，仅保留退出历史',
    `reversal_voucher_id` BIGINT NULL COMMENT '实际反向凭证，尚无时为空',
    `reversal_entry_id` BIGINT NULL COMMENT '实际反向分录，尚无时为空',
    `subject_proof` LONGTEXT NULL COMMENT '适用时保存04受控承接证据，空值不构成豁免',
    `release_proof` LONGTEXT NULL COMMENT '草稿合法退出及释放依据，缺证据不得释放',
    PRIMARY KEY (`range_id`),
    UNIQUE KEY uk_voucher_correction_partition (`correction_id`, `original_entry_id`, `original_entry_version`, `partition_sha256`),
    KEY idx_voucher_correction_range_entry (`original_entry_id`),
    KEY idx_voucher_correction_range_reversal (`reversal_voucher_id`, `reversal_entry_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs COMMENT='企业原分录会计反向用途的预占和实际结果';
