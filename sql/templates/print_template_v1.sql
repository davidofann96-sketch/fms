-- 企业打印模板未安装结构候选；依据打印迁移切片卡及数据库设计规范。
-- ${tenant_code}仅由可信企业目录解析为小写前缀；本文件未注册迁移，不授权执行。
-- 适用于新建及现存企业的同构表组；IF NOT EXISTS不证明已有结构一致，升级须先比对。
-- 失败时保全原来源及已有对象，按父任务核定的结构差异和恢复窗口修复，不直接删表回退。
-- 编码容量是技术候选，真实源超限须停止并扩列补核；物理时间不冒充原业务时间。
-- 同类型完整名称唯一及默认替换由后续排他事务实现，不用前缀或哈希唯一索引代替。
-- print_record仅保留适用来源／结构候选，不新增打印成功记录入口。

CREATE TABLE IF NOT EXISTS `${tenant_code}_print_template` (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '表内技术主键，不推定为原模板或打印引用编号',
    template_code VARBINARY(256) NOT NULL COMMENT '原模板编码的严格UTF8字节，保留大小写及空白',
    template_name LONGTEXT NULL COMMENT '原模板名称，区分NULL与空串，不截断',
    voucher_type VARBINARY(64) NOT NULL COMMENT '原凭证类型的严格UTF8字节，不由模板码推断',
    source LONGTEXT NULL COMMENT '原来源文字及NULL，不作为平台归属或授权依据',
    is_default TINYINT UNSIGNED NOT NULL COMMENT '原企业默认标志，仅接受0或1，不补默认值',
    enabled TINYINT UNSIGNED NOT NULL COMMENT '原启用标志，仅接受0或1，不补默认值',
    source_template_code VARBINARY(256) NULL COMMENT '原来源模板编码的严格UTF8字节，区分NULL与空串',
    components_json LONGTEXT NULL COMMENT '原组件JSON原文，保留NULL、空数组、顺序、重复及空串',
    layout_json LONGTEXT NULL COMMENT '真实完整布局JSON原文，未知布局为NULL，不推定坐标或纸张',
    default_slot TINYINT GENERATED ALWAYS AS (CASE WHEN is_default=0 THEN NULL ELSE 1 END) STORED COMMENT '非零标志占用默认槽，应用仍拒绝非0或1',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '物理行创建时间，不补造旧业务创建时间',
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '物理行更新时间，不替代原业务时间',
    revision BIGINT NOT NULL DEFAULT 1 COMMENT '模板主档修订号，旧主档从1开始',
    current_version_id BIGINT NULL COMMENT '当前真实模板版本的物理编号，旧布局未经版本化时为空',
    source_domain VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '已核来源归属为PLATFORM或ENTERPRISE，未知为空',
    source_template_id BIGINT NULL COMMENT '已核来源主档的物理编号，未知为空',
    source_version_id BIGINT NULL COMMENT '已核来源版本的物理编号，未知为空',
    PRIMARY KEY (id),
    UNIQUE KEY uk_template_code (template_code),
    UNIQUE KEY uk_voucher_default (voucher_type, default_slot)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs COMMENT='企业打印模板原事实与默认选择候选';
