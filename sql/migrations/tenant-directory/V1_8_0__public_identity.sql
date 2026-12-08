-- 公共身份结构文本；依据公共身份与企业用户表组技术方案，完整目录门禁满足后才可受控安装。
-- 不迁移账号或授予权限；须精确备份、对账和恢复验证，旧权威保留，不删除或覆盖旧数据。
-- 新身份水位另核全部历史引用，不以当前MAX或本文件默认起点作为接管证明。
CREATE TABLE IF NOT EXISTS `platform_identity_user` (
    user_id BIGINT NOT NULL PRIMARY KEY AUTO_INCREMENT COMMENT '稳定公共认证身份编号，迁入保留原userId，水位另核',
    password_hash LONGTEXT NULL COMMENT '受保护的原认证散列，NULL不能用于密码认证，不进日志或审计',
    force_change_password TINYINT NOT NULL COMMENT '原强制改密事实：0否、1是，无推定默认值',
    password_changed_at_iso VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '原无偏移口令更新时间及纳秒，缺失保留NULL，不补迁入时刻',
    login_fail_count INT NOT NULL COMMENT '同一认证身份的原失败次数，不因企业切换清零',
    locked_until_iso VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '原无偏移锁定期限及纳秒，NULL为无该期限事实',
    default_tenant_code VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '原默认选择及缺失事实，不作企业路由或角色归属依据',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '新物理身份记录创建时刻，不推定旧业务创建时间',
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '新物理身份记录更新时刻，不替换原认证时间'
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci ROW_FORMAT=DYNAMIC COMMENT='公共认证身份及受保护的原安全事实';

CREATE TABLE IF NOT EXISTS `identity_tenant_member` (
    tenant_id BIGINT NOT NULL COMMENT '经可信公共目录核实的稳定企业身份，不接受请求自报ID',
    user_id BIGINT NOT NULL COMMENT '同一稳定公共认证身份编号，不按别名合并',
    login_username VARBINARY(256) NOT NULL COMMENT '所属企业认证别名的原UTF8字节，不承载企业角色或资料',
    enabled TINYINT NOT NULL COMMENT '同企业准入启停投影：0停用、1启用，与所属资料同事务更新',
    deleted TINYINT NOT NULL COMMENT '同企业软删准入投影：0未删除、1已删除，不影响其他成员企业',
    active_username VARBINARY(256) GENERATED ALWAYS AS (CASE WHEN deleted=0 THEN login_username ELSE NULL END) STORED COMMENT '未删除成员完整认证别名，停用不释放，已删除为NULL',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '新物理成员关系创建时刻，不推定旧关系发生时间',
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '新物理成员关系更新时间',
    PRIMARY KEY (tenant_id,user_id),
    UNIQUE KEY uk_login (tenant_id,active_username),
    KEY idx_user (user_id,tenant_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci ROW_FORMAT=DYNAMIC COMMENT='公共身份与企业认证成员关系，不授予业务权限';

CREATE TABLE IF NOT EXISTS `platform_identity_profile` (
    user_id BIGINT NOT NULL PRIMARY KEY COMMENT '已核实平台账号的稳定公共认证身份编号',
    username VARBINARY(256) NOT NULL COMMENT '平台账号原UTF8字节别名，不与企业账号合并',
    real_name LONGTEXT NULL COMMENT '仅属于平台身份的原姓名文本及明确NULL',
    phone LONGTEXT NULL COMMENT '仅属于平台身份的原联系方式，保留NULL和空串',
    email LONGTEXT NULL COMMENT '仅属于平台身份的原邮箱文本，保留NULL和空串',
    role_codes JSON NULL COMMENT '已核实平台角色原列表，不凭名称派生能力',
    permissions JSON NULL COMMENT '已核实直接平台能力原列表，不从企业角色或请求派生',
    data_scope VARCHAR(16) NULL COMMENT '平台原范围代码，不作真实企业业务授予',
    enabled TINYINT NOT NULL COMMENT '平台账号原启停事实：0停用、1启用',
    deleted TINYINT NOT NULL COMMENT '平台账号原软删事实：0未删除、1已删除',
    created_by BIGINT NOT NULL COMMENT '原平台账号创建者编号及上下文，不从零值补造人物',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '新物理平台资料创建时刻，不推定旧业务时间',
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '新物理平台资料更新时间',
    UNIQUE KEY uk_username (username)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci ROW_FORMAT=DYNAMIC COMMENT='平台账号原资料及平台能力，不存企业用户资料';
