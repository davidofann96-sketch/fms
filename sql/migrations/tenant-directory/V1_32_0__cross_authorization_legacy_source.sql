-- 只建立来源证明和映射结果的位置。没有受控来源时保留NULL，安装不得默认解释旧权限。
ALTER TABLE `cross_tenant_authorization`
    ADD COLUMN `adopted_permissions` JSON NULL COMMENT '已采用旧关系的本版权限包，原权限列保持只读',
    ADD COLUMN `legacy_source` JSON NULL COMMENT '受控旧关系采用的来源版本、摘要及显式映射证明';

ALTER TABLE `cross_tenant_assignment`
    ADD COLUMN `legacy_source` JSON NULL COMMENT '受控旧分配采用的来源版本、摘要及显式映射证明';
