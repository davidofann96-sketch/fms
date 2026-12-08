-- P11-M15-BE-04／DB-13：企业审计事件解释版本；顺序承接已核实的V1_1_3。
-- 仅允许具名维护入口使用经过校验的企业编码，核对原结构、版本、备份和全程停写后执行。
-- MySQL DDL隐式提交；中断必须保留现场并由具名恢复入口核实各阶段，禁止自动repair或删除历史。
-- 0只标记加列前无事件模式版本的旧行，不推断旧行主体、对象、来源键及其他业务事实。
-- 持续停写期间仅为解释既有行临时指定0，紧接着移除默认值；不执行事件本体UPDATE。
-- 当前新写必须显式指定1；最终列不设默认值。迁移期间必须持续停写，避免将新事件标成旧事件。
ALTER TABLE `${tenant_code}_audit_event`
    ADD COLUMN event_schema_version INT NOT NULL DEFAULT 0 COMMENT '事件模式版本：0仅表示加列前的旧事件，当前写入显式使用1';

ALTER TABLE `${tenant_code}_audit_event`
    MODIFY COLUMN event_schema_version INT NOT NULL COMMENT '事件模式版本：0仅表示加列前的旧事件，当前写入显式使用1';
