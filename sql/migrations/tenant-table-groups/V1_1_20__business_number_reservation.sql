-- 企业业务编号永久占用。保留原有编号，不回填历史凭证或删除已占用编号。
-- 中断后核对目标表结构和已有占用，恢复时保全已签发编号及对象关联。
CREATE TABLE IF NOT EXISTS `${tenant_code}_business_number_reservation` (
    `reservation_id` BIGINT NOT NULL AUTO_INCREMENT COMMENT '企业内统一递增的占用序号，不因对象删除回收',
    `resource_code` VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '使用统一编号规则的业务资源',
    `object_id` BIGINT NOT NULL COMMENT '本企资源对象的稳定身份',
    `format_version` INT NOT NULL COMMENT '签发时适用的编号格式版本',
    `business_no` VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '永久业务编号，仅在签发事务中暂为空',
    PRIMARY KEY (`reservation_id`),
    UNIQUE KEY uk_business_number_object (`resource_code`, `object_id`),
    UNIQUE KEY uk_business_number_value (`business_no`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs COMMENT='企业永久业务编号占用记录';
