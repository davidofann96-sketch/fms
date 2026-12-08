-- 为企业资产标签保存模板、不可变发布版、设备实测校准修订及可输出的预览引用。
-- 新装与升级共用此定义。升级中断后按停写计划、DDL见证、结构和两种内置版读回继续；保留已有业务记录。
CREATE TABLE `${tenant_code}_asset_label_record` (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '本企各类标签记录的稳定标识',
    record_kind VARBINARY(16) NOT NULL COMMENT 'TEMPLATE模板、VERSION发布版、CALIBRATION校准、PREVIEW预览',
    template_id BIGINT NULL COMMENT '发布版或预览所属的实际模板',
    template_code VARBINARY(64) NULL COMMENT '模板主档稳定身份，内置BARCODE和QR不可重用',
    built_in TINYINT NULL COMMENT '模板主档内置标识，1内置，0本企自定义',
    enabled TINYINT NULL COMMENT '模板主档当前可否参与新输出，停用仍保留当前版引用',
    revision BIGINT NULL COMMENT '模板主档实际变更修订，用于并发前序保护',
    current_version_id BIGINT NULL COMMENT '模板主档显式选中的本企不可变发布版',
    version_no BIGINT NULL COMMENT '发布版在同一模板内的正整数版号',
    template_version_id BIGINT NULL COMMENT '校准或预览所绑定的确切发布版ID',
    calibration_key_sha256 BINARY(32) NULL COMMENT '校准设备组合定位摘要，仍须核对完整配置',
    calibration_revision BIGINT NULL COMMENT '同一确切发布版和打印组合的校准修订',
    calibration_id BIGINT NULL COMMENT '预览绑定的实测校准记录ID',
    actor_user_id BIGINT NULL COMMENT '可正式输出预览的原用户，即原成员联合主键的用户ID',
    actor_member_tenant_id BIGINT NULL COMMENT '可正式输出预览的原成员联合主键的所属企业ID',
    content_json JSON NOT NULL COMMENT '按种类保存草稿、完整发布正文、实测或可输出的预览快照',
    created_at_utc DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) COMMENT '记录实际创建时刻',
    PRIMARY KEY (id),
    UNIQUE KEY uk_asset_label_template_code (template_code),
    UNIQUE KEY uk_asset_label_version (template_id, version_no),
    UNIQUE KEY uk_asset_label_calibration (template_version_id, calibration_key_sha256, calibration_revision),
    KEY idx_asset_label_kind (record_kind, id),
    KEY idx_asset_label_preview_actor (actor_user_id, actor_member_tenant_id, record_kind, id),
    KEY idx_asset_label_preview_refs (template_version_id, calibration_id, record_kind, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs COMMENT='企业资产标签模板、发布版、实测校准和输出预览';
