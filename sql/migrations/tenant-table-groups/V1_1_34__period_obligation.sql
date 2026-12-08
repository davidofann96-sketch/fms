-- 本迁移在连续停写及已核备份下扩展四张会计期间相关企业表，保留原列、原键和历史行。
-- 每表一条原子 DDL。中断后由 ResumePeriodObligation 按原计划核结构及旧行后接续。
ALTER TABLE `${tenant_code}_accounting_period`
    ADD COLUMN version BIGINT NOT NULL DEFAULT 1 COMMENT '期间比较并交换修订',
    ADD COLUMN completion_id BIGINT NULL COMMENT '当前真实完成事实ID',
    ADD COLUMN active_close_fact_id BIGINT NULL COMMENT '当前有效的结账成功事实ID',
    ADD COLUMN close_epoch BIGINT NULL COMMENT '实际关闭围栏代际，旧事实无证据时为空',
    ADD COLUMN history_basis_json JSON NULL COMMENT '可核历史覆盖种类、起点、来源及写方版本';

ALTER TABLE `${tenant_code}_accounting_period_rule`
    ADD COLUMN accounting_rule_id BIGINT NULL COMMENT '统一制证权威规则ID，旧来源缺证时为空',
    ADD COLUMN accounting_rule_version_id BIGINT NULL COMMENT '统一制证不可变规则版本ID，旧来源缺证时为空';

ALTER TABLE `${tenant_code}_accounting_period_close_command`
    ADD COLUMN operation_kind VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'CLOSE' COMMENT '原生操作类别，旧命令保持CLOSE',
    ADD COLUMN fact_id BIGINT NOT NULL AUTO_INCREMENT COMMENT '本企业命令账内稳定正编号',
    ADD COLUMN origin_fact_id BIGINT NULL COMMENT '原生反向操作所关联的前向事实ID',
    ADD COLUMN rule_code VARBINARY(256) NULL COMMENT '结转规则编码的原始字节',
    ADD COLUMN rule_version_id BIGINT NULL COMMENT '冻结的权威结转规则版本ID',
    ADD COLUMN stage_key VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '冻结的执行阶段键',
    ADD COLUMN execution_revision BIGINT NULL COMMENT '同期间规则及阶段的执行修订',
    ADD COLUMN expected_period_version BIGINT NULL COMMENT '受理时预期的期间修订',
    ADD COLUMN admission_state VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '权威准入状态',
    ADD COLUMN execution_result_status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '权威业务执行结果，未取得时为空',
    ADD COLUMN request_key VARBINARY(128) NULL COMMENT '实际调用方的原请求键字节',
    ADD COLUMN frozen_input_json JSON NULL COMMENT '受理冻结的输入及来源证明',
    ADD COLUMN result_proof_json JSON NULL COMMENT '已核结果与相关证明引用',
    ADD UNIQUE KEY uk_period_fact_id (fact_id),
    ADD KEY idx_period_operation_request (period_id, operation_kind, initiator_user_id, request_key),
    ADD KEY idx_period_origin_fact (origin_fact_id, operation_kind, fact_id),
    ADD UNIQUE KEY uk_period_rule_execution (operation_kind, period_id, rule_code, stage_key, execution_revision);

ALTER TABLE `${tenant_code}_tenant_config`
    ADD COLUMN period_obligation_revision BIGINT NOT NULL DEFAULT 0 COMMENT '期间义务持久水位，零表示计数起点';
