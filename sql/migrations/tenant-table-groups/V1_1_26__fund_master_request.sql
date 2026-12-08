-- 升级本企业资金账户和结算方式的并发修订，保留原主档、时间和历史。
-- 收据只由主档业务事务写入。中断按原计划和见证续行，异常保全备份及原现场。
ALTER TABLE `${tenant_code}_fund_account`
    ADD COLUMN revision BIGINT NOT NULL DEFAULT 1 COMMENT '资金账户主档修订，初值1，变更时递增';

ALTER TABLE `${tenant_code}_settlement_method`
    ADD COLUMN revision BIGINT NOT NULL DEFAULT 1 COMMENT '结算方式主档修订，初值1，变更时递增';

CREATE TABLE `${tenant_code}_fund_master_request` (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '本企业资金主档请求收据编号',
    actor_user_id BIGINT NOT NULL COMMENT '可信上下文确认的原操作者编号',
    action_code VARBINARY(64) NOT NULL COMMENT '原主档动作标识的精确字节',
    request_key VARBINARY(256) NOT NULL COMMENT '原请求键的UTF8字节，逐字节比较',
    request_ciphertext LONGBLOB NOT NULL COMMENT '含完整规范输入的认证加密封装，核同键内容时解密比较',
    expected_revision BIGINT NULL COMMENT '请求声明的原主档修订，新建无前序时为空',
    resource_type VARBINARY(32) NOT NULL COMMENT '本次操作的资金账户或结算方式资源类型',
    resource_id BIGINT NOT NULL COMMENT '实际受理的本企业主档编号，删除后仍保留',
    result_revision BIGINT NOT NULL COMMENT '本次成功操作的实际结果修订',
    result_ciphertext LONGBLOB NOT NULL COMMENT '实际提交结果的认证加密封装，回读按当前权限投影',
    audit_event_id BIGINT NOT NULL COMMENT '同一事务追加的本企业成功审计事件编号',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '本企业请求收据创建时刻',
    PRIMARY KEY (id),
    UNIQUE KEY uk_fund_master_request (actor_user_id, action_code, request_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs COMMENT='企业资金账户及结算方式维护的原请求收据';
