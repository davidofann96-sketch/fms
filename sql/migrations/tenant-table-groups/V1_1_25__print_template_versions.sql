-- 安装打印模板版本结构，既有主档的物理编号和原文沿用，首次实际版本由合法写入产生。
-- 中断时核对本次迁移记录和备份恢复，已产生的新版本须保全并前向修复。
ALTER TABLE `${tenant_code}_print_template`
    ADD COLUMN revision BIGINT NOT NULL DEFAULT 1 COMMENT '模板主档修订号，旧主档从1开始',
    ADD COLUMN current_version_id BIGINT NULL COMMENT '当前真实模板版本的物理编号，旧布局未经版本化时为空',
    ADD COLUMN source_domain VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '已核来源归属为PLATFORM或ENTERPRISE，未知为空',
    ADD COLUMN source_template_id BIGINT NULL COMMENT '已核来源主档的物理编号，未知为空',
    ADD COLUMN source_version_id BIGINT NULL COMMENT '已核来源版本的物理编号，未知为空';

CREATE TABLE `${tenant_code}_print_template_version` (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '本域内模板版本的物理主键',
    template_id BIGINT NOT NULL COMMENT '同域模板主档的物理编号',
    version_no BIGINT NOT NULL COMMENT '同一主档内的版本序号',
    schema_version VARCHAR(32) NOT NULL COMMENT '保存此版本时采用的布局模式版本',
    components_json LONGTEXT NULL COMMENT '组件原文，保留空值及原顺序',
    layout_json LONGTEXT NULL COMMENT '布局原文，未知布局保持空值',
    semantic_sha256 BINARY(32) NOT NULL COMMENT '此版本规范化语义的SHA-256摘要',
    field_catalog_sha256 BINARY(32) NULL COMMENT '已核字段目录的SHA-256摘要，未知为空',
    image_refs_sha256 BINARY(32) NULL COMMENT '已核图片引用的SHA-256摘要，未知为空',
    font_refs_sha256 BINARY(32) NULL COMMENT '已核字体引用的SHA-256摘要，未知为空',
    created_by_user_id BIGINT NOT NULL COMMENT '实际创建此版本的用户编号',
    created_at_utc DATETIME(6) NOT NULL COMMENT '版本创建的实际UTC时刻',
    archived_at_utc DATETIME(6) NULL COMMENT '版本归档的实际UTC时刻，未归档为空',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '版本记录的物理创建时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_print_template_version (template_id, version_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs COMMENT='企业打印模板版本原文及引用摘要';
