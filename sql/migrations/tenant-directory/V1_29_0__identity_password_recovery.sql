-- 普通成员密码恢复的真实申请和一次性证明；不补造旧记录。
-- 证明校验材料仅供受控认证存储，不写普通审计、计划或日志。
CREATE TABLE identity_password_recovery_request (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '真实密码恢复申请稳定编号',
    target_user_id BIGINT NOT NULL COMMENT '经授权核定的目标公共身份编号',
    initiating_tenant_id BIGINT NOT NULL COMMENT '实际发起申请的企业稳定编号',
    initiated_by_user_id BIGINT NOT NULL COMMENT '实际发起人的公共身份编号',
    request_key VARBINARY(64) NOT NULL COMMENT '发起人提交的完整幂等命令键原字节',
    credential_version_iso VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '发起时已核密码凭据版本完整ISO文本',
    state VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '真实申请状态PENDING或COMPLETED',
    revision BIGINT NOT NULL COMMENT '真实申请正修订',
    requested_at_iso VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '实际申请时刻完整ISO文本',
    completed_at_iso VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '实际完成时刻，未完成为NULL',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '物理记录创建时间',
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '物理记录最近修改时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_password_recovery_request (initiating_tenant_id, initiated_by_user_id, request_key),
    KEY idx_password_recovery_target (target_user_id, state, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin ROW_FORMAT=DYNAMIC COMMENT='普通成员密码恢复真实申请';

CREATE TABLE identity_password_recovery_verification (
    id BINARY(16) NOT NULL COMMENT '一次性验证记录稳定随机编号',
    attempt_id BINARY(16) NOT NULL COMMENT '完成原企微身份验证的真实尝试编号',
    recovery_request_id BIGINT NOT NULL COMMENT '原密码恢复申请编号',
    recovery_request_revision BIGINT NOT NULL COMMENT '签发时已核原申请修订',
    target_user_id BIGINT NOT NULL COMMENT '已核原申请目标公共身份编号',
    credential_version_iso VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '签发时原凭据版本完整ISO文本',
    token_verifier VARBINARY(32) NOT NULL COMMENT '随机一次性票据的受控校验材料，不得输出',
    source_tenant_id BIGINT NOT NULL COMMENT '原企微来源稳定企业编号',
    source_employee_id BIGINT NOT NULL COMMENT '原企微来源实际员工编号',
    issued_at_iso VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '实际签发时刻完整ISO文本',
    expires_at_iso VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '实际到期时刻完整ISO文本',
    state VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '受控一次性证明真实状态',
    revision BIGINT NOT NULL COMMENT '受控一次性证明正修订',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '物理记录创建时间',
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '物理记录最近修改时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_password_recovery_attempt (attempt_id),
    UNIQUE KEY uk_password_recovery_verifier (token_verifier)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin ROW_FORMAT=DYNAMIC COMMENT='普通成员密码恢复一次性证明受控存储';
