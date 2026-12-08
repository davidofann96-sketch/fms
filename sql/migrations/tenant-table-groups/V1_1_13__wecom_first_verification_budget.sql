-- 03首次验证的固定预算；只记录已核企微主体及来源代际，不保存验证码或其摘要。
-- 既有企业和身份不回填；实际失败及成功复位由原受控认证事务维护。
CREATE TABLE `${tenant_code}_wecom_first_verification_budget` (
    wx_user_id VARBINARY(512) NOT NULL COMMENT '协议已核企微主体的完整UTF8字节',
    source_identity_epoch BINARY(16) NOT NULL COMMENT '该次已核应用身份非零代际',
    window_started_at_iso VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '本窗口首次实际预留时刻完整ISO文本',
    first_failure_at_iso VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '本窗口首个真实失败时刻，尚无失败为NULL',
    window_revision BIGINT NOT NULL COMMENT '每次实际更替窗口时单调递增的正修订',
    failures INT NOT NULL COMMENT '该固定窗口内真实失败次数',
    inflight INT NOT NULL COMMENT '该固定窗口内已预留且尚未真实结算的验证次数',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '物理记录创建时间',
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '物理记录最近修改时间',
    PRIMARY KEY (wx_user_id, source_identity_epoch)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin ROW_FORMAT=DYNAMIC COMMENT='本企业企微首次验证固定失败预算';
