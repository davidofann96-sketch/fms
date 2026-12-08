-- P4 tenant table template.
-- Replace ${tenant_code} only after tenant-code validation.
-- MySQL 8.0+, InnoDB, utf8mb4. Physical foreign keys are intentionally omitted.

CREATE TABLE IF NOT EXISTS `${tenant_code}_voucher_template` (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '原业务映射模板ID，可信企业及MAPPING来源共同解释',
    template_name LONGTEXT NULL COMMENT '原模板名称，不强制补造编码或截断名称',
    template_type VARCHAR(16) NULL COMMENT '原MANUAL或BUSINESS用途，与存储来源种类不同',
    business_module VARCHAR(64) NULL COMMENT '原内部业务模块编码，迁移前核实允许值及长度',
    business_type VARCHAR(64) NULL COMMENT '原适用业务类型编码，迁移前核实允许值及长度',
    match_condition JSON NULL COMMENT '原匹配条件，NULL与空对象分别保留，缺项另核不补默认',
    subject_mapping JSON NULL COMMENT '原科目映射，不以当前科目或默认值回填历史',
    subject_direction_mapping JSON NULL COMMENT '原方向映射，不以构造器空对象覆盖原NULL',
    dimension_mapping JSON NULL COMMENT '原维度映射，类型与值的真实归属仍须业务校验',
    status TINYINT NOT NULL COMMENT '原enabled显式映射为1或0，迁入无隐式默认',
    is_default TINYINT NOT NULL COMMENT '原defaultTemplate标志，实际默认唯一按正式引擎核验',
    auto_generate_on_save TINYINT NOT NULL COMMENT '原autoGenerateOnSave标志，不因迁移自动生成凭证',
    archived TINYINT NOT NULL COMMENT '原归档标志，归档保留配置、变更及历史快照',
    created_at VARCHAR(40) NULL COMMENT '原创建LocalDateTime完整ISO业务时间，保留纳秒及缺失',
    updated_at VARCHAR(40) NULL COMMENT '原修改LocalDateTime完整ISO业务时间，不用当前时间回填',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '真实物理创建时间，不冒充原业务时间',
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '真实物理更新时间，不覆盖原updated_at',
    PRIMARY KEY (id),
    KEY idx_business (business_module, business_type, status, archived)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs COMMENT='企业业务映射模板，保留原配置与状态事实，由统一引擎接管';

CREATE TABLE IF NOT EXISTS `${tenant_code}_voucher_template_change_log` (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '原变更身份，有效引用与初始自增计数须核实',
    template_source_kind VARCHAR(16) NOT NULL COMMENT '固定ENTRY手工分录或MAPPING映射来源，不等于模板用途',
    template_id BIGINT NOT NULL COMMENT '原模板ID，连同可信企业及来源种类解释，不能裸ID跨来源查找',
    operation_type VARCHAR(32) NOT NULL COMMENT '原变更动作，后续创建修改启停归档均追加记录',
    before_content JSON NULL COMMENT '原完整前配置或缺失事实，创建前及未知历史保持NULL',
    after_content JSON NULL COMMENT '原完整后配置或缺失事实，不用当前模板回填旧变更',
    operator_user_id BIGINT NULL DEFAULT NULL COMMENT '可核实的原操作人稳定身份，缺失不填0或当前人',
    operator_username LONGTEXT NULL COMMENT '可核实原操作人用户名事实，缺失保持NULL',
    occurred_at VARCHAR(40) NULL COMMENT '原变更LocalDateTime完整ISO业务时间，保留纳秒',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '真实物理创建时间，不冒充原变更时间',
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '真实物理更新时间，历史配置不允许覆盖改写',
    PRIMARY KEY (id),
    KEY idx_template_history (template_source_kind, template_id, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs COMMENT='企业统一模板追加变更，保留来源身份及完整有序配置事实';

CREATE TABLE IF NOT EXISTS `${tenant_code}_voucher_generation_snapshot` (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '原生成快照ID，有效引用与初始计数须核实',
    voucher_id BIGINT NOT NULL COMMENT '真实同企业凭证ID，快照与凭证主明细及审计同事务',
    template_source_kind VARCHAR(16) NOT NULL COMMENT '核实后的ENTRY手工分录或MAPPING映射存储来源，不保证存在模板引用',
    template_id BIGINT NOT NULL COMMENT '原模板ID；已有无模板业务快照的显式0保留，不能补造模板0',
    template_name LONGTEXT NULL COMMENT '原生成时模板名称，含已核实无模板路径的手工选择，不取当前名称',
    business_type VARCHAR(64) NULL COMMENT '原业务类型；直接手工模板无业务来源时保持NULL',
    business_id BIGINT NULL DEFAULT NULL COMMENT '原同企业业务ID；没有业务来源用NULL，旧显式0另保留',
    template_snapshot JSON NOT NULL COMMENT '原生成时配置及缺失事实，手工含完整有序分录辅助和定点金额字符串',
    business_snapshot JSON NULL COMMENT '原实际业务事实，未加载业务来源时保持NULL，不补造业务单据',
    generation_result_json JSON NULL COMMENT '可核实的当次生成结果，旧未保存结果不以当前凭证补造',
    generated_at VARCHAR(40) NULL COMMENT '原生成LocalDateTime完整ISO业务时间，保留纳秒与缺失',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '真实物理创建时间，不冒充原生成时间',
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '真实物理更新时间，后续模板变化不改已保存配置',
    PRIMARY KEY (id),
    UNIQUE KEY uk_voucher (voucher_id),
    KEY idx_template_history (template_source_kind, template_id, id),
    KEY idx_business (business_type, business_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs COMMENT='企业凭证生成配置独立快照，模板归档后仍可按授权追溯';

CREATE TABLE IF NOT EXISTS `${tenant_code}_business_voucher_link` (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '原业务凭证关联ID，可信所属企业内解释',
    business_type VARCHAR(64) NOT NULL COMMENT '原业务类型，迁移前核允许值与长度',
    business_id BIGINT NOT NULL COMMENT '原同企业业务主档ID，必须核实真实主档及归属',
    business_action VARCHAR(64) NOT NULL COMMENT '原业务动作编码，不截断或用当前动作替换',
    voucher_id BIGINT NOT NULL COMMENT '原同企业凭证ID，实际裸ID入口须同步改为可信范围',
    link_status VARCHAR(24) NOT NULL COMMENT '原关联状态，迁移前核正式状态口径，不默认草稿',
    business_revision BIGINT NOT NULL COMMENT '原业务修订序号，保留显式0，不补默认1',
    voucher_revision BIGINT NOT NULL COMMENT '原凭证修订序号，不以当前版本覆盖原值',
    difference_status VARCHAR(24) NOT NULL COMMENT '原差异状态，不用NONE覆盖历史',
    created_at VARCHAR(40) NULL COMMENT '原创建LocalDateTime完整ISO业务时间，保留纳秒及缺失',
    updated_at VARCHAR(40) NULL COMMENT '原修改LocalDateTime完整ISO业务时间，保留纳秒及缺失',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '真实物理创建时间，不冒充原关联时间',
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '真实物理更新时间，不覆盖原updated_at',
    PRIMARY KEY (id),
    UNIQUE KEY uk_business_action (business_type, business_id, business_action),
    KEY idx_voucher (voucher_id) COMMENT '同企业凭证关联查询，不额外规定反向唯一'
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs COMMENT='企业业务与凭证关联，业务类型编号动作唯一';

CREATE TABLE IF NOT EXISTS `${tenant_code}_asset_category` (
    id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '原资产分类编号',
    category_code VARBINARY(256) NOT NULL COMMENT '原分类编码',
    parent_category_code VARBINARY(256) NULL COMMENT '原父分类编码，保留空值与空串',
    category_name LONGTEXT NULL COMMENT '原分类名称',
    level INT NOT NULL COMMENT '原资产分类层级',
    source_type VARCHAR(16) NULL COMMENT '原分类来源种类',
    original_category_code VARBINARY(256) NULL COMMENT '原预置分类引用编码',
    asset_subject_code VARBINARY(256) NULL COMMENT '原资产科目编码',
    accumulated_depreciation_subject_code VARBINARY(256) NULL COMMENT '原累计折旧科目编码',
    impairment_subject_code VARBINARY(256) NULL COMMENT '原减值科目编码',
    default_method LONGTEXT NULL COMMENT '原默认折旧方法',
    default_useful_years INT NOT NULL COMMENT '原默认折旧年限，单位为年',
    residual_rate DECIMAL(18,6) NULL COMMENT '原残值率百分数，5 表示 5%',
    status TINYINT NOT NULL COMMENT '原分类启用状态',
    created_at VARCHAR(40) NULL COMMENT '原业务创建时间，保留纳秒',
    updated_at VARCHAR(40) NULL COMMENT '原业务更新时间，保留纳秒',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '物理行创建时间',
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '物理行更新时间',
    UNIQUE KEY uk_category_code (category_code),
    KEY idx_parent_status (parent_category_code, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs COMMENT='企业资产分类原事实';

CREATE TABLE IF NOT EXISTS `${tenant_code}_fixed_asset` (
    id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '原资产编号',
    asset_code VARBINARY(256) NOT NULL COMMENT '原资产编码',
    asset_name LONGTEXT NULL COMMENT '原资产名称',
    category_code VARBINARY(256) NULL COMMENT '同企业原分类编码引用',
    specification LONGTEXT NULL COMMENT '原规格型号',
    manufacturer LONGTEXT NULL COMMENT '原生产厂家',
    factory_number LONGTEXT NULL COMMENT '原出厂编号',
    purchase_date DATE NULL COMMENT '原购置日期',
    capitalization_date DATE NULL COMMENT '原资本化日期',
    original_value DECIMAL(18,6) NULL COMMENT '原资产原值',
    tax_amount DECIMAL(18,6) NULL COMMENT '原税额',
    freight_amount DECIMAL(18,6) NULL COMMENT '原运费',
    installation_amount DECIMAL(18,6) NULL COMMENT '原安装费用',
    capitalization_value DECIMAL(18,6) NULL COMMENT '原资本化价值',
    residual_rate DECIMAL(18,6) NULL COMMENT '原残值率百分数',
    residual_value DECIMAL(18,6) NULL COMMENT '原残值金额',
    accumulated_depreciation DECIMAL(18,6) NULL COMMENT '原累计折旧',
    depreciation_method LONGTEXT NULL COMMENT '原折旧方法',
    default_useful_years INT NOT NULL COMMENT '原折旧年限，单位为年',
    total_workload DECIMAL(18,6) NULL COMMENT '原预计总工作量',
    auto_depreciation_enabled TINYINT NULL COMMENT '原卡片参与自动折旧标志，保留空值',
    custodian_user_id BIGINT NULL COMMENT '原同企业使用人引用',
    location LONGTEXT NULL COMMENT '原存放地点',
    status VARCHAR(24) NULL COMMENT '原资产使用状态',
    posting_status VARCHAR(24) NULL COMMENT '原资产入账状态',
    fully_depreciated TINYINT NOT NULL COMMENT '原折旧完毕标志',
    dimensions_is_null TINYINT NOT NULL COMMENT '原维度映射为空值为1，非空映射含空映射为0',
    remark LONGTEXT NULL COMMENT '原备注',
    created_at VARCHAR(40) NULL COMMENT '原业务创建时间，保留纳秒',
    updated_at VARCHAR(40) NULL COMMENT '原业务更新时间，保留纳秒',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '物理行创建时间',
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '物理行更新时间',
    UNIQUE KEY uk_asset_code (asset_code),
    KEY idx_category_status (category_code, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs COMMENT='企业资产卡片原事实';

CREATE TABLE IF NOT EXISTS `${tenant_code}_fixed_asset_dimension` (
    asset_id BIGINT NOT NULL COMMENT '原同企业资产编号',
    dimension_code VARBINARY(256) NOT NULL COMMENT '原辅助维度编码',
    value_code VARBINARY(256) NOT NULL COMMENT '原辅助值编码',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '物理行创建时间',
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '物理行更新时间',
    PRIMARY KEY (asset_id, dimension_code),
    KEY idx_dimension_value (dimension_code, value_code, asset_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs COMMENT='企业资产原维度值引用';

CREATE TABLE IF NOT EXISTS `${tenant_code}_fixed_asset_attachment` (
    id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '原附件编号',
    asset_id BIGINT NOT NULL COMMENT '原同企业资产编号',
    file_name LONGTEXT NULL COMMENT '原文件名称',
    storage_key LONGTEXT NULL COMMENT '原对象存储键',
    content_type LONGTEXT NULL COMMENT '原内容类型',
    file_size BIGINT NOT NULL COMMENT '原文件字节数',
    created_at VARCHAR(40) NULL COMMENT '原业务创建时间，保留纳秒',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '物理行创建时间',
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '物理行更新时间',
    KEY idx_asset (asset_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs COMMENT='企业资产附件原元数据';

CREATE TABLE IF NOT EXISTS `${tenant_code}_asset_workload` (
    asset_id BIGINT NOT NULL COMMENT '原同企业资产编号',
    accounting_year INT NOT NULL COMMENT '原会计年度',
    accounting_month INT NOT NULL COMMENT '原会计月份',
    workload DECIMAL(18,6) NULL COMMENT '原当月工作量，保留空值和零',
    updated_at VARCHAR(40) NULL COMMENT '原业务更新时间，保留纳秒',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '物理行创建时间',
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '物理行更新时间',
    PRIMARY KEY (asset_id, accounting_year, accounting_month),
    KEY idx_period (accounting_year, accounting_month, asset_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs COMMENT='企业资产工作量原事实';

CREATE TABLE IF NOT EXISTS `${tenant_code}_depreciation_batch` (
    id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '原折旧批次编号',
    batch_no VARBINARY(256) NULL COMMENT '原批次编号严格UTF8字节',
    accounting_year INT NOT NULL COMMENT '原会计年度',
    accounting_month INT NOT NULL COMMENT '原会计月份',
    total_amount DECIMAL(18,6) NULL COMMENT '原折旧汇总金额',
    status VARCHAR(24) NULL COMMENT '原批次状态，不替代任务或凭证状态',
    voucher_id BIGINT NOT NULL COMMENT '原同企业凭证编号，保留原零值',
    voucher_internal_no LONGTEXT NULL COMMENT '原凭证内部号快照',
    details_is_null TINYINT NOT NULL COMMENT '原明细列表为空值为1，非空列表含空列表为0',
    created_at VARCHAR(40) NULL COMMENT '原业务创建时间，保留纳秒',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '物理行创建时间',
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '物理行更新时间',
    UNIQUE KEY uk_batch_no (batch_no),
    KEY idx_period_status (accounting_year, accounting_month, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs COMMENT='企业原折旧批次及历次执行记录';

CREATE TABLE IF NOT EXISTS `${tenant_code}_depreciation_record` (
    batch_id BIGINT NOT NULL COMMENT '所属同企业原批次编号',
    line_no INT NOT NULL COMMENT '原明细顺序，从1起',
    asset_id BIGINT NOT NULL COMMENT '原同企业资产编号',
    asset_code VARBINARY(256) NULL COMMENT '原资产编码快照严格UTF8字节',
    asset_name LONGTEXT NULL COMMENT '原资产名称快照',
    department_code VARBINARY(256) NULL COMMENT '原部门维度值编码快照严格UTF8字节',
    expense_subject_code VARBINARY(256) NULL COMMENT '原费用科目编码快照严格UTF8字节',
    depreciation_amount DECIMAL(18,6) NULL COMMENT '原当期折旧金额',
    accumulated_before DECIMAL(18,6) NULL COMMENT '原计提前累计折旧',
    net_value_before DECIMAL(18,6) NULL COMMENT '原计提前净值',
    accumulated_after DECIMAL(18,6) NULL COMMENT '原计提后累计折旧',
    net_value_after DECIMAL(18,6) NULL COMMENT '原计提后净值',
    depreciation_method LONGTEXT NULL COMMENT '原折旧方法快照',
    useful_years INT NOT NULL COMMENT '原折旧年限快照，单位为年',
    residual_rate DECIMAL(18,6) NULL COMMENT '原残值率百分数快照',
    calculation_formula LONGTEXT NULL COMMENT '原计算公式文本',
    calculation_snapshot JSON NULL COMMENT '当时完整执行来源，原历史缺失为空值且不得伪造',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '物理行创建时间',
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '物理行更新时间',
    PRIMARY KEY (batch_id, line_no),
    KEY idx_asset_batch (asset_id, batch_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs COMMENT='企业原有序折旧明细及执行来源';

CREATE TABLE IF NOT EXISTS `${tenant_code}_asset_disposal` (
    id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '原资产处置编号',
    asset_id BIGINT NOT NULL COMMENT '原同企业资产编号',
    asset_code VARBINARY(256) NULL COMMENT '原资产编码快照严格UTF8字节',
    asset_name LONGTEXT NULL COMMENT '原资产名称快照',
    disposal_no VARBINARY(256) NULL COMMENT '原处置编号严格UTF8字节',
    disposal_date DATE NULL COMMENT '原处置日期',
    disposal_method LONGTEXT NULL COMMENT '原处置方式',
    disposal_reason LONGTEXT NULL COMMENT '原处置原因',
    original_value DECIMAL(18,6) NULL COMMENT '原处置时资产原值',
    accumulated_depreciation DECIMAL(18,6) NULL COMMENT '原处置时累计折旧',
    net_value DECIMAL(18,6) NULL COMMENT '原处置时净值',
    disposal_income DECIMAL(18,6) NULL COMMENT '原处置收入',
    disposal_expense DECIMAL(18,6) NULL COMMENT '原处置费用',
    gain_or_loss DECIMAL(18,6) NULL COMMENT '原处置损益，保留正负号',
    voucher_id BIGINT NOT NULL COMMENT '原同企业凭证编号，保留原零值',
    voucher_internal_no LONGTEXT NULL COMMENT '原凭证内部号快照',
    status VARCHAR(24) NULL COMMENT '原处置状态',
    created_at VARCHAR(40) NULL COMMENT '原业务创建时间，保留纳秒',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '物理行创建时间',
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '物理行更新时间',
    UNIQUE KEY uk_disposal_no (disposal_no),
    KEY idx_asset (asset_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs COMMENT='企业原资产处置及会计结果';

CREATE TABLE IF NOT EXISTS `${tenant_code}_asset_inventory` (
    id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '原盘点主档编号',
    inventory_no VARBINARY(256) NULL COMMENT '原盘点编号的UTF8字节',
    inventory_name LONGTEXT NULL COMMENT '原盘点名称',
    inventory_date DATE NULL COMMENT '原盘点日期',
    scope_category_code VARBINARY(256) NULL COMMENT '原盘点范围分类编码的UTF8字节',
    scope_department_code VARBINARY(256) NULL COMMENT '原盘点范围部门编码的UTF8字节',
    status VARCHAR(24) NULL COMMENT '原盘点状态',
    created_at VARCHAR(40) NULL COMMENT '原业务创建时间，保留纳秒',
    updated_at VARCHAR(40) NULL COMMENT '原业务更新时间，保留纳秒',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '物理行创建时间',
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '物理行更新时间',
    UNIQUE KEY uk_inventory_no (inventory_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs COMMENT='企业原资产盘点主档';

CREATE TABLE IF NOT EXISTS `${tenant_code}_asset_inventory_item` (
    id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '原盘点明细编号',
    inventory_id BIGINT NOT NULL COMMENT '原同企业盘点主档编号',
    asset_id BIGINT NOT NULL COMMENT '原同企业资产编号，盘盈原零值保留',
    asset_code VARBINARY(256) NULL COMMENT '原账面资产编码的UTF8字节',
    asset_name LONGTEXT NULL COMMENT '原账面资产名称',
    category_code VARBINARY(256) NULL COMMENT '原账面分类编码的UTF8字节',
    book_department_code VARBINARY(256) NULL COMMENT '原账面部门编码的UTF8字节',
    book_location LONGTEXT NULL COMMENT '原账面存放地点',
    actual_status VARCHAR(24) NULL COMMENT '原实盘状态',
    actual_department_code VARBINARY(256) NULL COMMENT '原实盘部门编码的UTF8字节',
    actual_location LONGTEXT NULL COMMENT '原实盘存放地点',
    remark LONGTEXT NULL COMMENT '原盘点备注',
    book_quantity DECIMAL(18,6) NULL COMMENT '原账面数量',
    actual_quantity DECIMAL(18,6) NULL COMMENT '原实盘数量',
    difference_quantity DECIMAL(18,6) NULL COMMENT '原数量差异，保留正负号',
    book_amount DECIMAL(18,6) NULL COMMENT '原账面金额',
    difference_amount DECIMAL(18,6) NULL COMMENT '原金额差异，保留正负号',
    difference_reason LONGTEXT NULL COMMENT '原盘点差异原因',
    voucher_id BIGINT NOT NULL COMMENT '原同企业凭证编号，保留原零值',
    voucher_internal_no LONGTEXT NULL COMMENT '原凭证内部号快照',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '物理行创建时间',
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '物理行更新时间',
    KEY idx_inventory_asset (inventory_id, asset_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs COMMENT='企业原资产盘点明细及会计结果';

CREATE TABLE IF NOT EXISTS `${tenant_code}_fund_account` (
    id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '原资金账户编号',
    account_code VARBINARY(256) NULL COMMENT '原资金账户编码的UTF8字节',
    account_name LONGTEXT NULL COMMENT '原资金账户名称',
    account_type VARBINARY(256) NULL COMMENT '原资金账户类型编码的UTF8字节',
    subject_code VARBINARY(256) NULL COMMENT '原关联科目编码的UTF8字节',
    subject_name LONGTEXT NULL COMMENT '原关联科目名称快照',
    bank_name LONGTEXT NULL COMMENT '原开户银行名称',
    bank_account_no VARBINARY(256) NULL COMMENT '原银行账号的UTF8字节，读取按权限脱敏',
    branch_info LONGTEXT NULL COMMENT '原支行信息',
    currency_code VARBINARY(256) NULL COMMENT '原币种编码的UTF8字节',
    enabled TINYINT NOT NULL COMMENT '原启用开关，显式保留false',
    current_balance DECIMAL(18,6) NULL COMMENT '原缓存余额事实，不作为已记账余额权威',
    created_at VARCHAR(40) NULL COMMENT '原业务创建时间，保留无偏移形式及纳秒',
    updated_at VARCHAR(40) NULL COMMENT '原业务更新时间，保留无偏移形式及纳秒',
    bank_account_identity VARBINARY(256) GENERATED ALWAYS AS (CASE WHEN account_type = 0x42414E4B THEN bank_account_no ELSE NULL END) STORED COMMENT '仅BANK账户原银行账号的唯一约束投影',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '物理行创建时间',
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '物理行更新时间',
    revision BIGINT NOT NULL DEFAULT 1 COMMENT '资金账户主档修订，初值1，变更时递增',
    UNIQUE KEY uk_account_code (account_code),
    UNIQUE KEY uk_subject_code (subject_code),
    UNIQUE KEY uk_bank_account_identity (bank_account_identity)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs COMMENT='企业原资金账户及银行账号唯一边界';

CREATE TABLE IF NOT EXISTS `${tenant_code}_settlement_method` (
    id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '原结算方式编号',
    method_code VARBINARY(256) NULL COMMENT '原结算方式编码的UTF8字节',
    method_name LONGTEXT NULL COMMENT '原结算方式名称',
    system_preset TINYINT NOT NULL COMMENT '原系统预置副本标记，显式保留false',
    enabled TINYINT NOT NULL COMMENT '原启用开关，显式保留false',
    created_at VARCHAR(40) NULL COMMENT '原业务创建时间，保留无偏移形式及纳秒',
    updated_at VARCHAR(40) NULL COMMENT '原业务更新时间，保留无偏移形式及纳秒',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '物理行创建时间',
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '物理行更新时间',
    revision BIGINT NOT NULL DEFAULT 1 COMMENT '结算方式主档修订，初值1，变更时递增',
    UNIQUE KEY uk_method_code (method_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs COMMENT='企业原结算方式与预置副本开关';

CREATE TABLE IF NOT EXISTS `${tenant_code}_fund_transaction` (
    id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '原资金流水编号',
    transaction_no VARBINARY(256) NULL COMMENT '原资金流水编号字符串的UTF8字节',
    accounting_year INT NOT NULL COMMENT '原会计年度',
    accounting_month INT NOT NULL COMMENT '原会计月份',
    transaction_date DATE NULL COMMENT '原资金交易日期',
    business_type VARCHAR(24) NULL COMMENT '原业务类型，保留收款、付款、内部转账中文值',
    account_code VARBINARY(256) NULL COMMENT '原单账户引用编码的UTF8字节',
    account_name LONGTEXT NULL COMMENT '原单账户名称快照',
    from_account_code VARBINARY(256) NULL COMMENT '原内部转账转出账户编码的UTF8字节',
    from_account_name LONGTEXT NULL COMMENT '原转出账户名称快照',
    to_account_code VARBINARY(256) NULL COMMENT '原内部转账转入账户编码的UTF8字节',
    to_account_name LONGTEXT NULL COMMENT '原转入账户名称快照',
    settlement_method_code VARBINARY(256) NULL COMMENT '原结算方式编码的UTF8字节',
    settlement_method_name LONGTEXT NULL COMMENT '原结算方式名称快照',
    amount DECIMAL(18,6) NULL COMMENT '原资金流水金额，保留原空值及精度',
    settlement_no LONGTEXT NULL COMMENT '原结算号',
    summary LONGTEXT NULL COMMENT '原资金流水摘要',
    counterparty LONGTEXT NULL COMMENT '原交易对方名称',
    remark LONGTEXT NULL COMMENT '原资金流水备注',
    voucher_internal_no LONGTEXT NULL COMMENT '原关联凭证内部号',
    status VARCHAR(24) NULL COMMENT '原资金流水状态，保留原中文值',
    created_at VARCHAR(40) NULL COMMENT '原业务创建时间，保留无偏移形式及纳秒',
    updated_at VARCHAR(40) NULL COMMENT '原业务更新时间，保留无偏移形式及纳秒',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '物理行创建时间',
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '物理行更新时间',
    UNIQUE KEY uk_transaction_no (transaction_no),
    KEY idx_period_type (accounting_year, accounting_month, business_type),
    KEY idx_account_code (account_code),
    KEY idx_from_account_code (from_account_code),
    KEY idx_to_account_code (to_account_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs COMMENT='企业原资金流水与单笔内部转账关联';

CREATE TABLE IF NOT EXISTS `${tenant_code}_fund_transaction_dimension` (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    transaction_id BIGINT NOT NULL,
    dim_code VARCHAR(64) NOT NULL COMMENT '同企业辅助维度稳定编码',
    value_code VARCHAR(64) NOT NULL COMMENT '同企业且属于该维度的稳定值编码',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_transaction_dimension (transaction_id, dim_code),
    KEY idx_dimension_value (dim_code, value_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS `${tenant_code}_bank_reconciliation` (
    id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '原对账对象ID，迁移保留，新记录由本企业表发号',
    accounting_year INT NOT NULL COMMENT '原对账年度，不补默认',
    accounting_month INT NOT NULL COMMENT '原对账月份，不补默认',
    account_code VARBINARY(256) NULL COMMENT '原所选银行账户编码，严格UTF8原字节',
    completed TINYINT NOT NULL COMMENT '原完成标志，必须显式保存',
    statement_lines_is_null TINYINT NOT NULL COMMENT '原明细为NULL时为1，空数组为0，不补默认',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '物理行创建时间，不冒充原导入时间',
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '物理行更新时间',
    KEY idx_account_period (account_code, accounting_year, accounting_month)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs COMMENT='企业银行对账原聚合';

CREATE TABLE IF NOT EXISTS `${tenant_code}_bank_statement_row` (
    id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '原银行明细ID，迁移保留，新行由本企业表发号',
    reconciliation_id BIGINT NOT NULL COMMENT '同企业原对账对象ID',
    line_no INT NOT NULL COMMENT '原数组位置，从1开始，不按日期或ID重排',
    transaction_date DATE NULL COMMENT '原银行交易日期',
    summary LONGTEXT NULL COMMENT '原银行摘要，不截断或补空串',
    income_amount DECIMAL(18,6) NULL COMMENT '原企业账户视角收入金额，保留NULL与0',
    expense_amount DECIMAL(18,6) NULL COMMENT '原企业账户视角支出金额，保留NULL与0',
    balance DECIMAL(18,6) NULL COMMENT '原银行方本行余额，不覆盖企业账面余额',
    bank_serial_no LONGTEXT NULL COMMENT '原银行流水号，无来源唯一约束',
    matched_transaction_no VARBINARY(256) NULL COMMENT '原已匹配交易编号，严格UTF8原字节',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '物理行创建时间，不冒充原银行交易时间',
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '物理行更新时间',
    UNIQUE KEY uk_reconciliation_line (reconciliation_id, line_no),
    KEY idx_matched_transaction (matched_transaction_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs COMMENT='企业银行对账原有序明细';

CREATE TABLE IF NOT EXISTS `${tenant_code}_bank_balance_adjustment` (
    reconciliation_id BIGINT PRIMARY KEY COMMENT '同企业原对账对象ID，不另发调节对象ID',
    company_book_balance DECIMAL(18,6) NULL COMMENT '原保存的企业账面余额，不按当前科目余额重算',
    bank_statement_balance DECIMAL(18,6) NULL COMMENT '原保存的银行对账单余额',
    bank_received_company_unreceived DECIMAL(18,6) NULL COMMENT '原银行已收企业未收金额',
    bank_paid_company_unpaid DECIMAL(18,6) NULL COMMENT '原银行已付企业未付金额',
    company_received_bank_unreceived DECIMAL(18,6) NULL COMMENT '原企业已收银行未收金额',
    company_paid_bank_unpaid DECIMAL(18,6) NULL COMMENT '原企业已付银行未付金额',
    adjusted_company_balance DECIMAL(18,6) NULL COMMENT '原保存的调节后企业余额',
    adjusted_bank_balance DECIMAL(18,6) NULL COMMENT '原保存的调节后银行余额',
    difference DECIMAL(18,6) NULL COMMENT '原保存的差额，保留正负及NULL',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '物理行创建时间，不冒充原完成时间',
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '物理行更新时间'
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs COMMENT='企业银行对账原余额调节对象';
