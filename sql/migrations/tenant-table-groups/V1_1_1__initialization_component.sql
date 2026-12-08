-- 企业初始化组件终态事实；由固定表组入口校验企业编码、目录版本及精确结构后渲染。
-- MySQL 8.0.12；仅建新表，不自动转换或覆盖旧结构，失败恢复沿具名表组门禁。
CREATE TABLE `${tenant_code}_initialization_component` (
  `operation_id` VARBINARY(256) NOT NULL COMMENT '原初始化操作标识的严格UTF-8字节，逻辑上限64个Unicode标量',
  `component_code` VARBINARY(192) NOT NULL COMMENT '原16项稳定组件代码的严格UTF-8字节，逻辑容量48个Unicode标量',
  `result_seq` BIGINT NOT NULL COMMENT '本组件在原锚锁内递增的正整数结果发布序',
  `source_version` LONGTEXT NULL COMMENT '真实采用的组件来源版本，成功必填，未执行不伪填',
  `result_state` VARCHAR(16) NOT NULL COMMENT 'SUCCEEDED完成、FAILED已证失败、NOT_STARTED明确未执行',
  `object_count` BIGINT NULL COMMENT '成功时已核非负就绪主对象数，失败或未执行为空',
  `result_ref` VARCHAR(64) NULL COMMENT '仅成功ADMIN_USER保存正BIGINT用户编号的规范十进制文本',
  `failure_code` VARCHAR(64) NULL COMMENT '仅失败保存INIT_FAILED、SOURCE_CONFLICT或PRECONDITION_FAILED安全分类',
  `executed_at` DATETIME(6) NULL COMMENT '真实执行结果的业务时区时刻，未执行为空',
  `create_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '物理行创建时刻，不代替执行时刻或结果发布序',
  PRIMARY KEY (`operation_id`, `component_code`),
  UNIQUE KEY `uk_component_result_seq` (`component_code`, `result_seq`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='企业初始化组件不可变终态事实';
