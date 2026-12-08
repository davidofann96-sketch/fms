-- 07企业凭证的稳定类型及正式序号。保留历史原凭证字和原正式号，不自动推断或回填。
-- 原结构、目标结构均须核对。中断后仅续执行缺少的升级步骤，恢复须保全已签发序号。
ALTER TABLE `${tenant_code}_voucher`
    ADD COLUMN voucher_type_id VARCHAR(64) NULL COMMENT '本企业凭证类型稳定编码，历史未经核实保留NULL',
    ADD COLUMN sequence_no INT NULL COMMENT '本期同类型正式序号，未记账或历史未经核实保留NULL',
    ADD UNIQUE KEY uk_voucher_formal_sequence (period_id, voucher_type_id, sequence_no);
