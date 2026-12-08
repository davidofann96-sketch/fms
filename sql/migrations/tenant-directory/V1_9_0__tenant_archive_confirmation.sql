-- 原01—16企业生命周期归档确认状态；仅结构文本，未安装或迁移。
-- 记录存在不构成重置或删除授权；仍须核现行权限、身份、摘要及原到期。
-- 七项原事实分别保全，物理时间不替代原到期；原摘要不重新计算。
-- 回退：本步只验证TEMP，关闭连接即清理；未执行永久迁移。
-- 正式执行前须用scripts/backup-test-database.ps1保全finance_test，核精确对象，并按主工单补齐和验证固定恢复脚本；恢复未就绪不得永久执行。
-- 永久执行失败时停写，按对应备份恢复或增量修复；已有确认状态不得直接删表、清空或重置。
CREATE TABLE IF NOT EXISTS `tenant_archive_confirmation` (
    tenant_id BIGINT NOT NULL COMMENT '原稳定企业身份ID；当前归档确认状态的主键，不自增或重造身份',
    tenant_code_snapshot LONGTEXT NULL COMMENT '原企业编码快照，保留大小写、NULL和空串；不能用于选表或授权',
    fence_key LONGTEXT NULL COMMENT '原生命周期锁身份原文；另与当前可信身份精确核对',
    archive_sha256 LONGTEXT NULL COMMENT '原归档文件摘要原文；缺失或无效时业务失败关闭',
    attachment_manifest_sha256 LONGTEXT NULL COMMENT '原附件清单摘要原文；不存附件内容或清单明细',
    archive_state_digest LONGTEXT NULL COMMENT '原一致性状态摘要原文；不存企业业务载荷',
    original_expires_at_iso VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '原LocalDateTime完整ISO到期时刻，保留纳秒、NULL和空串，不重新计时',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '物理记录创建时间；历史迁入时间不构成业务确认',
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '物理记录更新时间；不改变原到期或确认事实',
    PRIMARY KEY (tenant_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci ROW_FORMAT=DYNAMIC COMMENT='公共企业生命周期归档确认元数据，不含业务明细或凭据';
