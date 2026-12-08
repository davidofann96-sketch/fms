-- 企业辅助值从已登记的 1.1.30 加入项目父值关系，保留既有 ID、分组、内容及时间。
-- 由固定企业表组入口核准备份和连续停写后执行。失败按原结构和登记状态续办，保留已提交的父值关系。
ALTER TABLE `${tenant_code}_auxiliary_value`
  ADD COLUMN project_parent_value_id BIGINT NULL DEFAULT NULL COMMENT '同企业上级项目值ID，根项目或非项目值为空',
  ADD KEY idx_project_parent_value (project_parent_value_id);
