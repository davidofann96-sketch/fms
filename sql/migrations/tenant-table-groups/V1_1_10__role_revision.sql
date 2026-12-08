-- 角色真实修订只由当前受控写者维护；原行无完整修订来源时保持NULL。
-- DDL隐式提交；升级按原备份、停写、原生结构和续行门禁执行，不回填历史。
ALTER TABLE `${tenant_code}_role`
    ADD COLUMN `revision` BIGINT NULL DEFAULT NULL COMMENT '角色真实正递增修订，历史来源未知为NULL' AFTER `update_time`;
