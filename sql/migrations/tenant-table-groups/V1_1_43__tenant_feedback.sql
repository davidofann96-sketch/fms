-- 归属由本企物理表确定。只建空表，不从旧共享反馈推断企业、提交成员或附件来源。
CREATE TABLE `${tenant_code}_feedback` (
    feedback_id BIGINT NOT NULL AUTO_INCREMENT COMMENT '本企业反馈的稳定身份',
    submitter_user_id BIGINT NOT NULL COMMENT '提交当时有效企业成员的稳定用户ID',
    feedback_type TINYINT NOT NULL COMMENT '1问题、2建议、3咨询',
    module_code VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '反馈归属模块的稳定编码',
    title VARCHAR(256) NOT NULL COMMENT '反馈标题原文',
    description LONGTEXT NOT NULL COMMENT '反馈描述原文',
    contact_ciphertext BLOB NULL COMMENT '绑定本企与反馈身份的版本化联系方式密文',
    screenshot_ref_json JSON NULL COMMENT '绑定本企和反馈的已核验私有截图引用',
    status TINYINT NOT NULL DEFAULT 0 COMMENT '0未处理、1已回复、2已关闭',
    revision BIGINT NOT NULL DEFAULT 1 COMMENT '实际状态变化时递增的并发修订',
    created_at_utc DATETIME(6) NOT NULL COMMENT '服务端记录的实际提交UTC时刻',
    updated_at_utc DATETIME(6) NOT NULL COMMENT '提交或最近实际状态变化的UTC时刻',
    PRIMARY KEY (feedback_id),
    KEY ix_feedback_time (created_at_utc, feedback_id),
    KEY ix_feedback_status_time (status, created_at_utc, feedback_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs COMMENT='企业成员反馈及当前处理状态';
