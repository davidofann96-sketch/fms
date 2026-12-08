-- 平台身份控制面资格比较元数据；不是员工、成员或公共身份准入权威。
-- 依据：整体1.1模块03技术方案§3.2及模块02对应资格合同。仅源码候选，本文件不授权执行。
-- 基线：公共1.14。新装须沿完整公共迁移链；升级仅新增两表及尝试基线列，不回填旧历史。
-- 重复执行由Flyway版本历史拒绝；不使用IF NOT EXISTS掩盖结构差异。
-- MySQL DDL可能分段提交；失败后先核实际结构及历史，保留原数据，不能删表清零后重试。
-- 原地恢复须按精确授权和已验证恢复方案处理；本候选没有自动回滚、覆盖或初始化语句。
-- domain_id是平台身份比较作用域，企业员工和业务仍在各自独立物理表组。
-- target_key含完整受限身份定位字节，只用于保留变化痕迹；不得列表、记录日志或作为第二绑定映射。
-- epoch/seq/coverage来源仅为可信初始化及原资格写者同事务事实；空表不代表KNOWN。
-- 元数据保留删除/重建目标痕迹，不随员工软移除清除；清理与退役须另具已确认安全依据。
CREATE TABLE identity_qualification_anchor (
    domain_kind VARBINARY(16) NOT NULL COMMENT '身份资格域：PUBLIC公共身份或TENANT企业身份',
    domain_id BIGINT NOT NULL COMMENT '公共域固定0；企业域为可信正稳定企业ID',
    qualification_epoch VARBINARY(16) NOT NULL COMMENT '可信建立的非零16字节代际；不得重建清零',
    committed_seq BIGINT NOT NULL COMMENT '同事务锚串行推进的非负已提交水位；无补历史默认',
    coverage_state VARBINARY(16) NOT NULL COMMENT 'KNOWN已知覆盖或UNKNOWN覆盖不明；不自动提升',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '物理记录创建时间；不用作资格比较',
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '物理更新时间；不用作资格比较',
    PRIMARY KEY (domain_kind,domain_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='平台身份资格比较域锚；不授予业务权限';

CREATE TABLE identity_qualification_target (
    domain_kind VARBINARY(16) NOT NULL COMMENT '身份资格域；与域锚一致',
    domain_id BIGINT NOT NULL COMMENT '公共域0或可信正稳定企业ID；安全作用域定位',
    target_kind VARBINARY(16) NOT NULL COMMENT 'PUBLIC_USER/TENANT_COMMON/EMPLOYEE_ID/EMPLOYEE_WX/MEMBER稳定目标类型',
    target_key VARBINARY(512) NOT NULL COMMENT '正ID八字节大端或完整UTF8企微标识；企业共同目标唯一空键',
    qualification_epoch VARBINARY(16) NOT NULL COMMENT '对应资格域非零16字节代际',
    last_qualification_change_seq BIGINT NOT NULL COMMENT '目标最近实际资格变化序号；非负且不大于本域水位',
    coverage_state VARBINARY(16) NOT NULL COMMENT 'KNOWN已知覆盖或UNKNOWN覆盖不明；缺记录不等于0',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '物理记录创建时间；不用作资格比较',
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '物理更新时间；不用作资格比较',
    PRIMARY KEY (domain_kind,domain_id,target_kind,target_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='平台身份稳定目标资格比较痕迹；非员工成员权威';

-- 四列全NULL保留旧行未知状态；不能据此区分旧ISSUED与新建待领取ISSUED。
-- 接线必须额外核新来源/格式，原领取CAS同事务一次冻结双域基线；完成不得回填或抬高。
ALTER TABLE wecom_login_attempt
    ADD COLUMN qualification_format VARBINARY(16) NULL COMMENT '新发行明确QUAL_V1；旧NULL为历史来源，不可补基线领取',
    ADD COLUMN public_qualification_epoch VARBINARY(16) NULL COMMENT '领取时冻结公共身份域代际；旧行不回填',
    ADD COLUMN public_qualification_seq BIGINT NULL COMMENT '领取时公共身份已提交水位；旧行NULL不可当0',
    ADD COLUMN tenant_qualification_epoch VARBINARY(16) NULL COMMENT '领取时冻结可信企业资格域代际；旧行不回填',
    ADD COLUMN tenant_qualification_seq BIGINT NULL COMMENT '领取时企业资格已提交水位；完成不得补最新值';
