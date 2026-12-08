-- 旧卡片的税费分项和旧维度的稳定身份缺证时保持未知。
ALTER TABLE `${tenant_code}_fixed_asset`
    ADD COLUMN cost_basis_json JSON NULL COMMENT '资产成本及残值的原始分项、确认金额和来源依据';

ALTER TABLE `${tenant_code}_fixed_asset_dimension`
    ADD COLUMN auxiliary_value_id BIGINT NULL COMMENT '本企业已核实的辅助值稳定ID',
    ADD COLUMN reference_basis_json JSON NULL COMMENT '卡片维度引用的类型、值及来源依据',
    ADD KEY idx_asset_dimension_value_ref (dimension_code, auxiliary_value_id, asset_id);
