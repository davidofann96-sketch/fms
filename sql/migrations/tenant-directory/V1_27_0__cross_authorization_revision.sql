-- 模块13当前关系、分配及不可变修订；旧未知事实保持NULL，不按旧权限或日期推定版本、状态和修订。
-- DDL隐式提交；须按原连续公共安装计划、备份和受控恢复入口执行，不以存在同名列代表完成。
ALTER TABLE `cross_tenant_authorization`
    ADD COLUMN `permission_semantics_version` VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '原关系已核权限包语义版本，旧来源未知为NULL',
    ADD COLUMN `revision` BIGINT NULL COMMENT '原关系真实正递增修订，旧来源未知为NULL',
    ADD COLUMN `request_key` VARCHAR(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NULL COMMENT '新建命令原幂等键，旧来源未知为NULL',
    ADD COLUMN `request_key_bytes` VARBINARY(256) GENERATED ALWAYS AS (CAST(`request_key` AS BINARY)) STORED COMMENT '幂等键完整UTF8字节，避免数据库排序折叠不同原键',
    ADD COLUMN `request_command` LONGBLOB NULL COMMENT '原规范新建命令完整字节，历史无来源为NULL',
    ADD COLUMN `request_command_sha256` BINARY(32) NULL COMMENT '规范命令校验摘要，不代替完整原文比较',
    DROP INDEX `uk_tenant_pair`,
    DROP INDEX `idx_target_status`,
    ADD UNIQUE KEY `uk_cross_auth_request` (`source_tenant_id`,`request_key_bytes`),
    ADD KEY `idx_source_pair` (`source_tenant_id`,`target_tenant_id`,`status`,`id`),
    ADD KEY `idx_target_state` (`target_tenant_id`,`status`,`id`);

ALTER TABLE `cross_tenant_assignment`
    MODIFY COLUMN `permissions` JSON NULL COMMENT '该接收企业用户的原分配稳定字符串数组，须为有效授权权限的子集',
    ADD COLUMN `state` VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '原分配ACTIVE或REMOVED，旧来源未知为NULL',
    ADD COLUMN `revision` BIGINT NULL COMMENT '原分配真实正递增修订，旧来源未知为NULL',
    ADD COLUMN `assigned_permissions` JSON NULL COMMENT '已核分配的当前权限包子集，旧来源未知为NULL',
    ADD COLUMN `permission_semantics_version` VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '已核分配权限包语义版本，旧来源未知为NULL';

CREATE TABLE `cross_tenant_assignment_revision` (
    authorization_id BIGINT NOT NULL COMMENT '原授权关系稳定编号',
    user_id BIGINT NOT NULL COMMENT '被分配人的稳定公共身份编号',
    revision BIGINT NOT NULL COMMENT '该关系及成员下真实正递增分配修订',
    state VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '该修订的ACTIVE或REMOVED真实状态',
    assigned_permissions JSON NOT NULL COMMENT '该修订已核的原权限包子集',
    permission_semantics_version VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '该修订适用的已核权限包语义版本',
    change_kind VARCHAR(40) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '实际分配或派生变更动作',
    initiator_kind VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '实际发起主体种类',
    executor_kind VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '实际执行主体种类',
    initiator_id BIGINT NULL COMMENT '真实发起人稳定编号，无用户主体为NULL',
    executor_id BIGINT NULL COMMENT '真实执行人稳定编号，无用户主体为NULL',
    occurred_at_iso VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '原业务时刻完整ISO文本',
    audit_event_ref VARBINARY(128) NULL COMMENT '真实企业审计v1完整ASCII事件引用，历史未知为NULL',
    PRIMARY KEY (authorization_id,user_id,revision)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin ROW_FORMAT=DYNAMIC COMMENT='跨企业成员分配不可变历史修订';
