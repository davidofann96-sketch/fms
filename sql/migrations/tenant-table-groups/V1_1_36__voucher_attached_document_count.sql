-- 旧凭证没有附单据数来源，保留 NULL。
ALTER TABLE `${tenant_code}_voucher`
    ADD COLUMN attached_document_count SMALLINT UNSIGNED NULL DEFAULT NULL COMMENT '凭证附单据数，0至999，NULL表示缺少来源';
