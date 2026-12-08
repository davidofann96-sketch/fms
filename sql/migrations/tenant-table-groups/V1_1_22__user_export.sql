-- 批06 P11-M02-BE-05：为每个企业新增用户导出请求、冻结对象和文件发布记录。
-- 只增表，无历史数据回填。中断后核对本企结构，保全已受理请求、审计和原私有文件。
CREATE TABLE IF NOT EXISTS `${tenant_code}_user_export` (
    `file_ref` CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '由企业、发起人和原请求键签定的稳定文件引用',
    `actor_user_id` BIGINT NOT NULL COMMENT '发起人稳定用户ID，只有本人可消费该次导出',
    `request_sha256` CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '规范化格式和筛选或已选用户范围的摘要',
    `file_format` VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '导出正文格式CSV或XLSX',
    `user_ids_json` LONGTEXT NOT NULL COMMENT '按导出顺序冻结的稳定用户ID数组，无用户资料字段',
    `projection_sha256` CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '冻结投影的SHA-256，用于下载前的当前范围及字段核验',
    `file_sha256` CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '原文件正文SHA-256',
    `file_size` INT NOT NULL COMMENT '原文件正文的字节长度',
    `expires_at_iso` VARCHAR(40) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT 'UTC有效期，采用ISO-8601 Instant文本',
    `published` TINYINT NOT NULL DEFAULT 0 COMMENT '已受理为0；文件就绪且同事务提交发布审计后为1',
    `create_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '原请求首次受理时间',
    `update_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '发布记录的最后更新时间',
    PRIMARY KEY (`file_ref`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs COMMENT='企业用户导出请求和文件发布记录';
