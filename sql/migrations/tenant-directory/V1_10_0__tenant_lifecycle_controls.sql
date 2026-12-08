-- 原01—16公共企业生命周期控制表的固定版本定义；当前仅准备文本和会话TEMP验证。
-- 精确保留既有三表名称、列、索引及排序规则；不存企业业务载荷、不重发稳定身份。
-- CREATE IF NOT EXISTS不证明既有结构正确，不承担旧结构修复；须先完成固定只读核验。
-- 永久执行前按主任务满足完整目录、停写、精确备份、身份/编码锁/原时间/自增水位对账和固定恢复演练。
-- 回退：TEMP连接关闭即清理；永久接管后有新写入时先保全新增事实和水位，禁止自动覆盖旧备份或重置计数。
-- 本文件不启用Flyway、不执行历史回填/退休/补锁；正式执行仍受主任务门禁限制。
CREATE TABLE IF NOT EXISTS `fms_tenant_identity_registry` (
    tenant_id BIGINT NOT NULL AUTO_INCREMENT COMMENT '稳定企业身份ID，退休后不复用；历史迁入保留原ID和自增水位',
    tenant_code VARCHAR(32) NOT NULL COMMENT '登记时企业编码原文；活动与退休身份可记录同一编码，不作为请求授权依据',
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) COMMENT '原身份登记时刻，微秒精度；历史迁入不使用当前时间补造',
    retired_at DATETIME(6) NULL DEFAULT NULL COMMENT '原身份退休时刻，NULL表示未退休；缺目录不能据此自行退休',
    PRIMARY KEY (tenant_id),
    KEY idx_fms_tenant_identity_code (tenant_code, tenant_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='公共企业稳定身份登记，保留活动和退休身份';

CREATE TABLE IF NOT EXISTS `fms_tenant_lifecycle_fence` (
    fence_key VARCHAR(64) NOT NULL COMMENT '原生命周期锁锚点；操作须按可信稳定企业身份核对绑定',
    tenant_id BIGINT NOT NULL COMMENT '原稳定企业身份ID，活动绑定须指向未退休且编码一致的登记身份',
    tenant_code VARCHAR(32) NOT NULL COMMENT '原企业编码，用于受控生命周期绑定；不直接信任请求输入',
    status VARCHAR(16) NOT NULL COMMENT '原生命周期状态代码，沿用已确认状态含义，不重新解释或自动补造',
    updated_at DATETIME(6) NOT NULL COMMENT '原生命周期状态变更时刻，微秒精度；由受控事务显式写入',
    PRIMARY KEY (fence_key),
    UNIQUE KEY uk_fms_tenant_lifecycle_fence_tenant (tenant_code),
    UNIQUE KEY uk_fms_tenant_lifecycle_fence_id (tenant_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='公共企业生命周期写入栅栏，稳定身份与当前编码一一绑定';

CREATE TABLE IF NOT EXISTS `fms_tenant_code_lock` (
    tenant_code_key VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '原企业编码ASCII大写规范化锁键；区别于企业表组ASCII小写前缀',
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) COMMENT '原编码锁创建时刻，微秒精度；历史迁入不补造当前时刻',
    PRIMARY KEY (tenant_code_key)
) ENGINE=InnoDB DEFAULT CHARSET=ascii COLLATE=ascii_bin COMMENT='公共企业历史编码锁，保留既有锁事实';
