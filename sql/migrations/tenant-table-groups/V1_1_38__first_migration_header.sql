-- 仅在可信建账财政年度登记首次迁移，其他年度及历史缺证字段保持为空。
ALTER TABLE `${tenant_code}_initial_balance_year_state`
    ADD COLUMN first_migration_id BIGINT NULL COMMENT '首次迁移的独立身份',
    ADD COLUMN first_migration_revision BIGINT NULL COMMENT '首次迁移修订',
    ADD COLUMN first_migration_state VARCHAR(16) NULL COMMENT '首次迁移状态',
    ADD COLUMN first_migration_basis_json JSON NULL COMMENT '首次迁移模式、起始月、科目版本及封存依据',
    ADD COLUMN first_migration_slot TINYINT GENERATED ALWAYS AS (CASE WHEN first_migration_id IS NOT NULL THEN 1 ELSE NULL END) STORED COMMENT '本企业首次迁移主档唯一占位',
    ADD UNIQUE KEY uk_first_migration_slot (first_migration_slot);
