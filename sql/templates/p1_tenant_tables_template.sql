-- P1企业表组参考模板；角色段按企业角色表组技术方案保全原字段。
-- ${tenant_code}只允许替换为可信目录及有效身份解析的企业前缀；本文件不授权执行。
-- 通用规则：docs-dev/governance/standards/数据库设计规范.md；角色任务依据：finance-design-1.0/技术设计/企业角色表组技术方案.md

CREATE TABLE IF NOT EXISTS `${tenant_code}_role` (
    id BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '企业角色数值身份，迁入保留原roleId',
    role_code VARBINARY(256) NOT NULL COMMENT '角色原UTF8字节身份，不折叠大小写或尾空格，物理容量不扩大业务校验',
    role_name LONGTEXT NOT NULL COMMENT '原角色名称完整保存，不截断历史记录',
    data_scope VARCHAR(16) NOT NULL COMMENT '角色数据范围稳定代码，保持原ALL或SELF含义',
    permissions JSON COMMENT '原权限字符串列表，保留顺序、重复、空数组及明确NULL',
    preset TINYINT NOT NULL COMMENT '是否预置角色：0为否，1为是，原布尔值不补猜',
    enabled TINYINT NOT NULL COMMENT '角色启用状态：0为停用，1为启用，独立于预置标记',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '新物理角色记录的创建时刻，不推定旧业务创建时间',
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '新物理角色记录的更新时刻，不推定旧业务更新时间',
    revision BIGINT NULL DEFAULT NULL COMMENT '角色真实正递增修订，历史来源未知为NULL',
    remark LONGTEXT NULL COMMENT '角色备注，历史未设置保留NULL',
    UNIQUE KEY uk_code (role_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='企业角色原字段与权限列表';

-- 用户段依据：finance-design-1.0/技术设计/公共身份与企业用户表组技术方案.md
CREATE TABLE IF NOT EXISTS `${tenant_code}_user` (
    user_id BIGINT NOT NULL PRIMARY KEY COMMENT '所属企业用户的稳定公共身份编号，不在本表重新发号',
    username VARBINARY(256) NOT NULL COMMENT '原用户名完整UTF8字节，不折叠大小写或尾空格',
    real_name LONGTEXT NULL COMMENT '本企业原姓名文本及明确NULL，不跨企业同步',
    phone LONGTEXT NULL COMMENT '本企业原联系方式，保留原文本、NULL和空串',
    email LONGTEXT NULL COMMENT '本企业原邮箱文本，保留NULL和空串',
    role_codes JSON NULL COMMENT '本企业原角色列表，保留顺序、重复、空数组及NULL',
    permissions_snapshot JSON NULL COMMENT '原权限缓存供对账，不作个人直接授权或权限兜底',
    data_scope_snapshot VARCHAR(16) NULL COMMENT '原范围缓存代码，实际范围从当前有效角色核实',
    enabled TINYINT NOT NULL COMMENT '本企业原启停状态：0停用、1启用，不影响其他企业',
    deleted TINYINT NOT NULL COMMENT '本企业原软删状态：0未删除、1已删除，原编号保留',
    created_by BIGINT NOT NULL COMMENT '原创建者稳定编号及创建上下文，不从零值补造含义',
    active_username VARBINARY(256) GENERATED ALWAYS AS (CASE WHEN deleted=0 THEN username ELSE NULL END) STORED COMMENT '未删除账号完整用户名唯一键，停用不释放，已删除为NULL',
    phone_key VARBINARY(80) GENERATED ALWAYS AS (CASE WHEN deleted=0 AND OCTET_LENGTH(phone)>0 THEN CONVERT(phone USING binary) ELSE NULL END) STORED COMMENT '未删除且非空联系方式完整字节唯一键，超容量停止，不截断',
    email_key VARBINARY(2048) GENERATED ALWAYS AS (CASE WHEN deleted=0 AND OCTET_LENGTH(email)>0 THEN CONVERT(email USING binary) ELSE NULL END) STORED COMMENT '未删除且非空邮箱完整字节唯一键，不用前缀或散列唯一',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '新物理企业用户资料创建时刻，不推定旧业务时间',
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '新物理企业用户资料更新时间，不更新口令时间',
    member_revision BIGINT NOT NULL DEFAULT 1 COMMENT '企业成员资料修订号，自1开始，受控成员写入时递增',
    UNIQUE KEY uk_username (active_username),
    UNIQUE KEY uk_phone (phone_key),
    UNIQUE KEY uk_email (email_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci ROW_FORMAT=DYNAMIC COMMENT='企业独立用户原资料及绑定快照，权限以有效角色为准';

CREATE TABLE IF NOT EXISTS `${tenant_code}_user_role` (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    user_id BIGINT NOT NULL,
    role_id BIGINT NOT NULL,
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_user_role (user_id, role_id),
    KEY idx_role (role_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `${tenant_code}_role_menu` (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    role_id BIGINT NOT NULL,
    menu_id BIGINT NOT NULL,
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_role_menu (role_id, menu_id),
    KEY idx_menu (menu_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `${tenant_code}_password_history` (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    user_id BIGINT NOT NULL,
    password_hash VARCHAR(256) NOT NULL,
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    KEY idx_user (user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `${tenant_code}_login_log` (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    user_id BIGINT NOT NULL,
    login_type VARCHAR(16) NOT NULL COMMENT 'password|wecom',
    ip_address VARCHAR(64),
    success TINYINT NOT NULL,
    fail_reason VARCHAR(128),
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    KEY idx_user_time (user_id, create_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `${tenant_code}_theme_config` (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    config_key VARCHAR(64) NOT NULL,
    config_value VARCHAR(32) NOT NULL,
    UNIQUE KEY uk_key (config_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `${tenant_code}_employee` (
    id BIGINT NOT NULL PRIMARY KEY COMMENT '稳定员工ID；保留来源ID，新建经企业排他锁分配后显式写入',
    wx_user_id VARCHAR(64) COLLATE utf8mb4_bin NULL COMMENT '企微匹配标识，保留大小写；尚无标识为NULL，不作为创建授权',
    real_name VARCHAR(64) NOT NULL COMMENT '原员工姓名，不替换历史事实',
    phone VARCHAR(20) NOT NULL COMMENT '原员工手机号，保留空字符串事实',
    email VARCHAR(128) NOT NULL COMMENT '原员工邮箱，保留空字符串事实',
    department_id BIGINT NOT NULL COMMENT '原有符号部门ID，不从零值推定部门含义',
    department_name VARCHAR(128) NOT NULL COMMENT '原部门展示名称',
    position_name VARCHAR(128) NOT NULL COMMENT '原职位展示名称',
    user_id BIGINT NULL COMMENT '已核实同企业系统用户ID；未绑定为NULL',
    status TINYINT NOT NULL COMMENT '员工启停状态：0停用、1启用；由明确事实填写',
    original_last_sync_at_iso VARCHAR(40) NOT NULL COMMENT '原无偏移本地同步时间文本，保留纳秒，不猜旧时区',
    association_status VARCHAR(32) NOT NULL COMMENT '关联结果：VERIFIED核实、PENDING_TYPE_MISSING缺失、PENDING_TYPE_DISABLED停用、LEGACY_UNVERIFIED历史未核实；非权限状态',
    association_value_code VARCHAR(64) NULL COMMENT '已核实稳定EMP编码；待关联保留既有码，历史未核实为空',
    association_checked_at_iso VARCHAR(40) NULL COMMENT '实际查询核验的UTC时间文本，保留纳秒；历史未核实为空',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '物理写入或迁入时间，与原业务同步时间分开',
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '物理更新时间；默认表达式不证明UTC',
    UNIQUE KEY uk_wx_user (wx_user_id),
    KEY idx_user (user_id),
    KEY idx_department (department_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='企业员工主档及辅助关联结果';
