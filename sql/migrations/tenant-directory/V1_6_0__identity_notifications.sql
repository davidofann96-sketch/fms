-- 未安装：本Goal已确认的平台身份存储；不得自动迁移或存放企业业务通知。
-- 当前发布仅PASSWORD_EXPIRING，可信身份、固定表能力、事务与来源门禁由通知方案约束。
-- 平台身份通知及本人偏好目标结构；只准备模板，不迁入或删除旧JSON来源。
-- 路由、接收人归属、事件原文判同与保留任务须在应用切换前共同核验。
-- 重复CREATE不验证既有结构漂移；永久安装与失败恢复按专项迁移门禁执行。
CREATE TABLE `platform_identity_notice` (
    notice_id BIGINT NOT NULL AUTO_INCREMENT COMMENT '范围内通知ID，原值保留，各表自增计数与全部引用须同批核验',
    user_id BIGINT NOT NULL COMMENT '公共用户身份ID，可信平台身份及本人归属由服务核验',
    event_key LONGTEXT COLLATE utf8mb4_bin NOT NULL COMMENT '原始业务事件键，不截断；同用户原文判重由完整写事务保证',
    notice_type VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '已确认通知类型稳定代码，未知代码拒绝，不保存枚举序号',
    title LONGTEXT COLLATE utf8mb4_bin NULL COMMENT '原通知标题，保留空值及完整内容',
    content LONGTEXT COLLATE utf8mb4_bin NULL COMMENT '原通知正文，可能含内部业务或个人信息，不进入普通日志',
    target_path LONGTEXT COLLATE utf8mb4_bin NULL COMMENT '原通知目标路径，跳转仍核验当前用户权限，不用于选表',
    is_read TINYINT NOT NULL COMMENT '原已读状态，应用严格验证0或1，无合成默认值',
    read_at_iso CHAR(29) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '原已读本地日期时间，固定9位纳秒，无时区推断',
    is_deleted TINYINT NOT NULL COMMENT '原逻辑删除状态，应用严格验证0或1，删除按钮不物理清除',
    deleted_at_iso CHAR(29) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '原删除本地日期时间，固定9位纳秒，缺失不补造',
    occurred_at_iso CHAR(29) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '原通知生成本地日期时间，固定9位纳秒，用于排序和日期筛选',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '物理插入时间，连接须明确UTC会话，不替代原生成时间',
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '物理更新时间，连接须明确UTC会话，不替代原业务时间',
    PRIMARY KEY (notice_id),
    KEY idx_notice_user_time (user_id, is_deleted, occurred_at_iso, notice_id),
    KEY idx_notice_user_unread_time (user_id, is_deleted, is_read, occurred_at_iso, notice_id),
    KEY idx_notice_retention (is_read, read_at_iso, notice_id)
) ENGINE=InnoDB ROW_FORMAT=DYNAMIC DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='平台身份密码到期通知，企业业务事件禁止进入';

CREATE TABLE `platform_identity_notice_preference` (
    user_id BIGINT NOT NULL COMMENT '公共用户身份ID，修改须核验真实平台身份及本人权限',
    notice_type VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '与通知表相同的稳定类型代码，不保存枚举序号',
    in_app_enabled TINYINT NOT NULL COMMENT '原站内渠道设置，应用严格验证0或1，缺行由现行业务计算默认值',
    wecom_enabled TINYINT NOT NULL COMMENT '原企微渠道设置，应用严格验证0或1，可用性另核验可信绑定，不回退企业配置',
    changed_at_iso CHAR(29) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '原偏好更新本地日期时间，固定9位纳秒，无时区推断',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '物理插入时间，连接须明确UTC会话，不替代原偏好更新时间',
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '物理更新时间，连接须明确UTC会话，不替代原偏好更新时间',
    PRIMARY KEY (user_id, notice_type)
) ENGINE=InnoDB ROW_FORMAT=DYNAMIC DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='平台身份本人渠道偏好，不授予企业访问权限';
