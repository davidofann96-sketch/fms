-- 既有卡片缺少同企同卡成功创建的凭据时，创建人保持未知；保管人不能代替创建人。
ALTER TABLE `${tenant_code}_fixed_asset`
    ADD COLUMN creator_user_id BIGINT NULL COMMENT '创建卡片的本企成员对应的平台用户ID，未证实为NULL',
    ADD KEY idx_asset_creator_id (creator_user_id, id);
