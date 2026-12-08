-- 原公共表复用为辅助类型默认配置和平台辅助规则模板，两类记录按固定类型与对象隔离。
-- 一条结构变更为全部既存版本补原域标识，保留版本号、JSON和原创建时间；切换前退出旧写者。
-- 中断按实际结构及Flyway记录核查；写入开放前无法确认时使用已验证升级前备份恢复，再走固定入口。
ALTER TABLE system_auxiliary_type_preset_version
    ADD COLUMN record_type VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'AUX_TYPE_DEFAULT' COMMENT '辅助默认配置或规则模板记录类型',
    ADD COLUMN template_id BIGINT NOT NULL DEFAULT 0 COMMENT '默认配置对象为0，规则模板为稳定正整数ID',
    ADD COLUMN template_code VARBINARY(256) NOT NULL DEFAULT 'AUXILIARY_TYPES' COMMENT '记录域内的稳定编码，按完整UTF-8原值比较',
    ADD COLUMN version_code VARCHAR(64) NULL COMMENT '规则模板对外业务版本，默认配置为空',
    ADD COLUMN revision BIGINT NULL COMMENT '规则模板当前修订，默认配置为空',
    ADD COLUMN enabled TINYINT(1) NULL COMMENT '规则模板启停，默认配置为空',
    MODIFY COLUMN version_no BIGINT NOT NULL COMMENT '默认配置原版本号，规则模板固定为1',
    MODIFY COLUMN defaults_json JSON NOT NULL COMMENT '按记录类型校验的十项默认配置快照或辅助规则模板定义',
    MODIFY COLUMN created_at_utc DATETIME(6) NOT NULL COMMENT '记录创建时间（UTC）',
    DROP PRIMARY KEY,
    ADD PRIMARY KEY (record_type, template_id, version_no),
    ADD UNIQUE KEY uk_auxiliary_preset_record_code (record_type, template_code, version_no),
    COMMENT='辅助核算平台默认配置及规则模板';
