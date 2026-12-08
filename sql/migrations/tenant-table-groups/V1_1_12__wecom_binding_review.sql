-- 03首次人工审核的真实持久来源；旧企业不补造历史待审记录。
-- 原确认身份与当前员工绑定资格由来源事务核验；此表不保存验证码、凭据或秘密。
CREATE TABLE `${tenant_code}_wecom_binding_review` (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '本企业真实待审记录稳定编号',
    employee_id BIGINT NOT NULL COMMENT '同企业已核在职且尚未绑定的原员工编号',
    source_attempt_id BINARY(16) NOT NULL COMMENT '建立该待审记录的真实扫码尝试编号',
    source_config_revision BIGINT NOT NULL COMMENT '当次已核企微应用配置真实修订',
    source_identity_epoch BINARY(16) NOT NULL COMMENT '当次已核企微应用身份非零代际',
    verification_mode VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '当次完成的首次身份验证方式',
    state VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '真实审核状态，当前写入仅PENDING',
    revision BIGINT NOT NULL COMMENT '该待审记录真实正修订，同一待审重复请求不改变',
    requested_at_iso VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '真实待审创建时刻完整ISO文本',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '物理记录创建时间',
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '物理记录最近修改时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_wecom_review_employee (employee_id),
    UNIQUE KEY uk_wecom_review_attempt (source_attempt_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin ROW_FORMAT=DYNAMIC COMMENT='本企业企微首次人工审核真实待审来源';
