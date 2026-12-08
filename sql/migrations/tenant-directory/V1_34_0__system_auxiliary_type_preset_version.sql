-- 新装及从1.33升级时登记新建企业的十种辅助核算类型默认值，已有企业副本保持原值。
-- 创建或写入中断时按本次公共安装计划和同窗备份恢复，再执行原迁移。
CREATE TABLE system_auxiliary_type_preset_version (
    version_no BIGINT NOT NULL COMMENT '新建企业辅助类型默认配置的版本号',
    defaults_json JSON NOT NULL COMMENT '本版本全部十种辅助类型编码及其默认启停布尔值',
    created_at_utc DATETIME(6) NOT NULL COMMENT '本版本创建时间（UTC）',
    PRIMARY KEY (version_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci ROW_FORMAT=DYNAMIC COMMENT='新建企业辅助核算类型默认配置版本';

INSERT INTO system_auxiliary_type_preset_version (version_no, defaults_json, created_at_utc)
VALUES (1, '{"BRAND":true,"DEPARTMENT":true,"EMPLOYEE":true,"SUPPLIER":true,"CUSTOMER":true,"REGION":true,"PROJECT":true,"CUSTOM1":true,"CUSTOM2":true,"CUSTOM3":true}', UTC_TIMESTAMP(6));
