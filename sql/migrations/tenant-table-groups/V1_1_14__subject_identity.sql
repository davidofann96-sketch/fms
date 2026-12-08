-- 04企业科目的版本内行身份、稳定业务身份与明确继承来源。
-- 仅新增可空列和相应索引；保留原复合主键、原编码及全部业务/历史行，不回填任何旧身份或修订。
-- 新建科目由受控写者提供两个新正整数身份及修订1；同企业复制/续用须有已核来源行身份、稳定身份和修订。
-- DDL隐式提交；失败保全原现场，依原安装/恢复窗口逐列和索引核对后续行，不重复盲目Apply。
-- 回退须由原同版备份及精确恢复范围处理，不自动删列、覆盖旧行或把旧NULL改成新身份；本文不授权执行。
ALTER TABLE `${tenant_code}_accounting_subject`
    ADD COLUMN subject_id BIGINT NULL COMMENT '版本内科目行的真实正整数身份，旧行未知为NULL',
    ADD COLUMN stable_subject_id BIGINT NULL COMMENT '企业内科目业务稳定身份，仅在新建或显式继承已核来源时赋值',
    ADD COLUMN inherited_from_subject_id BIGINT NULL COMMENT '同企业明确复制或年度续用的直接来源行身份，新建及未知来源为NULL',
    ADD COLUMN inherited_from_revision BIGINT NULL COMMENT '复制或年度续用时实际读取的来源内容修订，新建及未知为NULL',
    ADD COLUMN content_revision BIGINT NULL COMMENT '该版本内科目行的真实正递增内容修订，旧来源未知为NULL',
    ADD UNIQUE KEY uk_subject_id (subject_id),
    ADD UNIQUE KEY uk_subject_stable_version (year, version_code, stable_subject_id),
    ADD KEY idx_subject_inherited (inherited_from_subject_id);
