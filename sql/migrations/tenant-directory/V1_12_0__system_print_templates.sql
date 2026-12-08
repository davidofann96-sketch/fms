-- 固定平台打印模板事实的加法结构候选；所属独立表组Goal及依据见打印迁移切片卡。
-- V1_12_0仅由总控排他保留；本文件未注册Flyway、不授权执行或切换业务来源。
-- 旧JVM事实及原始来源仍须保全核验；四套工厂常量不作为历史，不在本文件写入预置。
-- IF NOT EXISTS不证明已有结构一致；失败保全原来源及对象，按总控恢复窗口核差异修复。
-- 编码容量是技术候选，超限须停止并扩列补核；物理时间不补造旧业务时间。

CREATE TABLE IF NOT EXISTS `platform_system_print_template` (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '平台表内技术主键，不当作企业模板或打印引用编号',
    template_code VARBINARY(256) NOT NULL COMMENT '原模板编码的严格UTF8字节，保留大小写及空白',
    template_name LONGTEXT NULL COMMENT '原预置名称，保留NULL与空串，不截断',
    voucher_type VARBINARY(64) NOT NULL COMMENT '原凭证类型的严格UTF8字节，不由编码推断',
    source LONGTEXT NULL COMMENT '原来源文字及NULL，不作为平台归属或授权依据',
    is_default TINYINT UNSIGNED NOT NULL COMMENT '原预置标志，仅0或1；不表示企业默认，实际true须核来源',
    enabled TINYINT UNSIGNED NOT NULL COMMENT '原启用标志，仅0或1，不补默认值',
    source_template_code VARBINARY(256) NULL COMMENT '原来源编码的严格UTF8字节，区分NULL与空串',
    components_json LONGTEXT NULL COMMENT '原组件JSON原文，保留NULL、空数组、顺序、重复及空串',
    layout_json LONGTEXT NULL COMMENT '真实布局JSON原文，未知为NULL，不推定版式',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '物理行创建时间，不冒充原业务时间',
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '物理行更新时间，不替代原业务时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_template_code (template_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs COMMENT='平台打印模板原始事实候选，不保存企业默认选择';
