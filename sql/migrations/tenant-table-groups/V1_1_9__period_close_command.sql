-- 原08结账请求的持久命令回执；未知结果不得由期间现状推断。
-- 此表不取代会计期间业务状态；真实来源及通知、审计仍在对应主事务内闭合。
CREATE TABLE `${tenant_code}_accounting_period_close_command` (
    command_id BINARY(16) NOT NULL COMMENT '原结账命令稳定编号',
    period_id VARBINARY(256) NOT NULL COMMENT '原会计期间完整标识字节',
    initiator_user_id BIGINT NOT NULL COMMENT '原已认证发起人的稳定公共身份编号',
    period_year INT NOT NULL COMMENT '原命令确认的会计年度',
    period_month INT NOT NULL COMMENT '原命令确认的会计月份',
    result_state VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT 'PENDING未知结果、SUCCEEDED真实成功或FAILED真实失败',
    failure_code INT NULL COMMENT '已确认的原业务失败代码；未确认时为NULL',
    failure_reason LONGTEXT NULL COMMENT '已确认的原业务失败原因；未确认时为NULL',
    original_status VARCHAR(64) NULL COMMENT '实际失败时原事务读取的期间状态；原状态为空或未确认均为NULL',
    completed_at DATETIME(6) NULL COMMENT '真实结果持久化的数据库时间；未知时为NULL',
    revision BIGINT NOT NULL COMMENT '命令回执条件更新修订',
    create_time DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) COMMENT '命令持久创建时间',
    update_time DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6) COMMENT '命令回执最近更新时间',
    PRIMARY KEY (command_id),
    KEY idx_period_close_command (period_id, create_time, command_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs ROW_FORMAT=DYNAMIC COMMENT='会计期间结账命令原始结果回执';
