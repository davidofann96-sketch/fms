-- 企业编码必须先经 TenantCodeValidator 校验，再由固定表组入口渲染。
-- 不覆盖已有表；重复执行须由表组入口核对同版实际结构后跳过。
-- MySQL DDL 会隐式提交；失败恢复由具名表组入口处理，不依赖事务回滚 DDL。
CREATE TABLE `${tenant_code}_role_field_permission` (
  `role_id` BIGINT NOT NULL COMMENT '所属企业角色稳定编号',
  `resource_code` VARBINARY(1024) NOT NULL COMMENT '所属业务资源稳定代码的UTF-8字节，逻辑上限256个字符',
  `field_code` VARBINARY(256) NOT NULL COMMENT '所属资源字段稳定代码的UTF-8字节，逻辑上限64个字符',
  `access_level` VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '字段级别：HIDDEN隐藏、MASKED脱敏、READ只读、EDIT可编辑',
  `revision` BIGINT NOT NULL COMMENT '当前字段规则正数修订号，规则变更时递增',
  `create_time` DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) COMMENT '规则创建的物理时间',
  `update_time` DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6) COMMENT '规则最近变更的物理时间',
  PRIMARY KEY (`role_id`, `resource_code`, `field_code`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='企业角色当前字段权限规则';
