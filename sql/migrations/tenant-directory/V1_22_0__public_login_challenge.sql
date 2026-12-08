-- 公共密码认证后的本人选企能力；不保存密码、散列或令牌正文，不授企业或平台权限。
-- 新结构不导入或推定历史会话；同名未知对象、结构漂移或DDL中断时停止并按精确恢复流程处理。
CREATE TABLE public_login_challenge (
    challenge_id BINARY(16) NOT NULL COMMENT '本次真实公共认证生成的单次选企能力标识',
    user_id BIGINT NOT NULL COMMENT '公共认证已核实的稳定身份编号',
    username VARBINARY(256) NOT NULL COMMENT '本次已核实的公共用户名原字节',
    credential_version VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '认证时凭据版本原文；未知保NULL',
    issued_at_iso VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '本次能力签发真实UTC时刻',
    expires_at_iso VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '按原认证配置确定的固定UTC截止',
    state VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT 'OPEN、CONSUMED或REVOKED，已消费或撤销不可复用',
    revision BIGINT NOT NULL COMMENT '条件消费修订',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '物理创建时刻，不代替认证时刻',
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '物理维护时刻，不代替消费事实',
    PRIMARY KEY (challenge_id),
    KEY idx_public_login_challenge_user (user_id, state)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci ROW_FORMAT=DYNAMIC COMMENT='公共身份已认证后的单次选企能力事实';
