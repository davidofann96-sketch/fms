-- 全局身份映射覆盖只表示已核来源/写者闭包，不授认证或业务权限。
-- 旧来源及写者未获证明时固定UNKNOWN，不能由普通身份写者补为KNOWN。
CREATE TABLE global_login_identity_coverage (
    id BIGINT NOT NULL COMMENT '固定覆盖事实行编号，必须为1',
    coverage_state VARCHAR(16) NOT NULL COMMENT 'UNKNOWN或KNOWN，未知时禁止推定全局覆盖',
    generation BIGINT NOT NULL COMMENT '已知覆盖内真实身份创建递增，未知初始为0',
    writer_contract VARCHAR(32) NULL COMMENT '已验证的实际写者合同，未知为NULL',
    source_batch_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '非秘密完整身份来源批摘要，未知为NULL',
    PRIMARY KEY (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci ROW_FORMAT=DYNAMIC COMMENT='全局身份映射覆盖事实';

INSERT INTO global_login_identity_coverage (id,coverage_state,generation,writer_contract,source_batch_digest)
VALUES (1,'UNKNOWN',0,NULL,NULL);
