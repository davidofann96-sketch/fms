-- 扩展企业永久编号及导入批次，仅新凭证附件和导入组写入对应字段。
ALTER TABLE `${tenant_code}_business_number_reservation`
    ADD COLUMN voucher_attachment_manifest_json JSON NULL COMMENT '凭证当前及已解除的附件清单，历史无证保持空';

ALTER TABLE `${tenant_code}_business_import_batch`
    ADD COLUMN import_group_no LONGBLOB NULL COMMENT '凭证导入组结果的完整原组号UTF8字节',
    ADD COLUMN import_group_key_sha256 BINARY(32) NULL COMMENT '原组号字节摘要，用于定位后比对完整字节',
    ADD KEY idx_business_import_group (batch_id, record_kind, import_group_key_sha256, id);
