-- 通知渠道总开关与类型偏好共同生效；只对本人写入，不回填或重置旧偏好。
CREATE TABLE platform_identity_notice_channel_preference (
    user_id BIGINT NOT NULL COMMENT '本人稳定公共身份编号',
    in_app_enabled TINYINT NOT NULL COMMENT '本人站内渠道总开关，仅允许0或1',
    wecom_enabled TINYINT NOT NULL COMMENT '本人企微渠道总开关，仅允许0或1，发送仍须当前渠道资格',
    revision BIGINT NOT NULL COMMENT '本人总偏好实际正修订，条件写入递增',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '物理记录创建时间',
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '物理记录最近修改时间',
    PRIMARY KEY (user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin ROW_FORMAT=DYNAMIC COMMENT='本人通知渠道总偏好；缺行按正式默认计算';
