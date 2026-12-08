-- 同一次 ALTER 保留凭证原身份和明细。既有凭证从修订1开始，来源保持未知。
ALTER TABLE `${tenant_code}_voucher`
    ADD COLUMN draft_revision BIGINT NOT NULL DEFAULT 1 COMMENT '草稿内容与编辑资格修订，从1开始',
    ADD COLUMN manual_origin_verified TINYINT UNSIGNED NULL DEFAULT NULL COMMENT '经服务端验证的手工来源为1，其他来源待核为NULL';
