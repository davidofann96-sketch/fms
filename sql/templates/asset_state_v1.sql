-- 企业资产维度配置、折旧调度身份与自动开关三类目标结构。
-- 分类引用直接查同企业fixed_asset.category_code；当前计提状态查有效批次及明细，不另存标记表。
-- 卡片删除另检查留存折旧记录及从属引用；批次取消不清除历史删除保护。
-- 按统一方案新建表组，不迁入旧业务；重复CREATE不能替代结构核验。
CREATE TABLE IF NOT EXISTS `${tenant_code}_fixed_asset_dimension_config` (
    config_id TINYINT NOT NULL COMMENT '固定企业内单行身份1，Mapper使用固定值，应用拒绝其他值',
    dimension_codes_json JSON NOT NULL COMMENT '原有序维度码字符串数组，保留空数组及原顺序，不复制类型或值资料',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '物理插入时间，明确UTC会话，来源无业务更新时间',
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '物理更新时间，明确UTC会话，不补造历史配置时间',
    PRIMARY KEY (config_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='企业卡片维度配置，缺行不由读取隐式初始化';

CREATE TABLE IF NOT EXISTS `${tenant_code}_asset_depreciation_task` (
    task_id BIGINT NOT NULL COMMENT '原稳定调度身份ID，无自增，发号器与所有引用须同批切换',
    accounting_year INT NOT NULL COMMENT '原任务年度，必须核实对应真实会计期间，不补当前年',
    accounting_month TINYINT NOT NULL COMMENT '原任务月份，应用严格校验1至12及真实期间',
    idempotency_key LONGTEXT COLLATE utf8mb4_bin NOT NULL COMMENT '原幂等键完整原文，可能含逻辑企业身份，不用于选表或隔离键',
    trigger_source LONGTEXT COLLATE utf8mb4_bin NULL COMMENT '原触发来源，保留缺失，不以本次触发来源补造',
    operator_name LONGTEXT COLLATE utf8mb4_bin NULL COMMENT '原操作者原文，不反推可信身份，不进入普通证据日志',
    status_code VARCHAR(64) COLLATE utf8mb4_bin NOT NULL COMMENT '正式八种任务状态稳定中文代码，未知值停止迁移，不保存枚举序号',
    blockers_json JSON NOT NULL COMMENT '原有序阻断字符串列表，空列表保留，缺失或null不得转为空列表',
    batch_id BIGINT NULL COMMENT '原折旧批次ID，有值须核实同企业批次，缺失不补零',
    voucher_id BIGINT NULL COMMENT '原凭证ID，有值须核实同企业凭证，不凭裸ID跨表组查询',
    voucher_internal_no LONGTEXT COLLATE utf8mb4_bin NULL COMMENT '原凭证内部编号，保留空串与null区别，不重新编号',
    started_at_iso CHAR(29) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '原执行开始本地日期时间，固定九位纳秒，缺失不补造',
    finished_at_iso CHAR(29) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '原执行结束本地日期时间，固定九位纳秒，无历史时区推断',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '物理插入时间，明确UTC会话，不代替原执行时间',
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '物理更新时间，明确UTC会话，不代替原业务时间',
    PRIMARY KEY (task_id),
    UNIQUE KEY uk_depreciation_task_period (accounting_year, accounting_month)
) ENGINE=InnoDB ROW_FORMAT=DYNAMIC DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='企业每期间稳定折旧调度身份，不代替不可变执行历史与完整规则快照';

CREATE TABLE IF NOT EXISTS `${tenant_code}_asset_depreciation_setting` (
    setting_id TINYINT NOT NULL COMMENT '固定企业内单行身份1，Mapper使用固定值，应用拒绝其他值',
    is_enabled TINYINT NOT NULL COMMENT '原自动折旧开关，应用严格验证0或1，缺行由原业务返回关闭',
    changed_at_iso CHAR(29) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '原设置更新本地日期时间，固定九位纳秒，缺失保持缺失',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '物理插入时间，明确UTC会话，不补造原设置时间',
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '物理更新时间，明确UTC会话，不代替原业务时间',
    PRIMARY KEY (setting_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='企业自动折旧开关，启用检查及权限仍由正式应用流程核验';
