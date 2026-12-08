-- P11-M14-BE-07/08/10/11、DB-12：平台身份通知意图、收据和渠道投递事实。
-- 升级必须先冻结并核对平台通知来源、结构、备份及停写条件；企业业务事件不得写入。
-- MySQL DDL会隐式提交；中断或同名结构不符时停止并保全现场，不以重建掩盖已有事实。
CREATE TABLE `platform_identity_notice_event_intent` (
    intent_id BIGINT NOT NULL AUTO_INCREMENT COMMENT '本平台身份通知意图的稳定编号',
    source_code VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '真实发布来源的封闭代码，历史消息只标识原通知来源',
    event_key LONGTEXT COLLATE utf8mb4_bin NOT NULL COMMENT '完整来源事件键原文，判等须在共同锚下逐原文比较',
    notice_type VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '原通知用途稳定代码',
    owner_id BIGINT NULL COMMENT '已核企业稳定身份，历史无法证明时保留NULL',
    source_object_ref LONGTEXT COLLATE utf8mb4_bin NULL COMMENT '真实来源对象引用，未提供时保留NULL',
    result_revision LONGTEXT COLLATE utf8mb4_bin NULL COMMENT '真实来源结果修订，未提供时保留NULL',
    source_proof_ref LONGTEXT COLLATE utf8mb4_bin NULL COMMENT '来源事实证明引用，未提供时保留NULL',
    initiator_kind VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '真实来源主体种类，未知时保留NULL',
    initiator_id BIGINT NULL COMMENT '真实来源主体编号，未知时保留NULL',
    trace_ref VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '来源链路引用，未知时保留NULL',
    state VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '意图技术状态，不代表来源业务成功状态',
    reason_code VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '无合格接收人或不可核原因代码，未知时保留NULL',
    historical_notice_id BIGINT NULL COMMENT '迁移时原通知编号；新事件为NULL',
    revision BIGINT NOT NULL COMMENT '意图变更修订，条件更新时核对',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '意图物理创建时刻，不补造旧事件发生时刻',
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '意图物理维护时刻',
    PRIMARY KEY (intent_id),
    UNIQUE KEY uk_notice_intent_history (historical_notice_id),
    KEY idx_notice_intent_type (notice_type, intent_id)
) ENGINE=InnoDB ROW_FORMAT=DYNAMIC DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='平台身份通知来源意图及可核实的最小来源引用';

CREATE TABLE `platform_identity_notice_recipient_receipt` (
    receipt_id BIGINT NOT NULL AUTO_INCREMENT COMMENT '本平台身份逐人去重收据编号',
    intent_id BIGINT NOT NULL COMMENT '平台身份域来源意图编号',
    recipient_user_id BIGINT NOT NULL COMMENT '已核实的公共接收人稳定编号',
    notice_type VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '本收据通知用途稳定代码',
    event_key LONGTEXT COLLATE utf8mb4_bin NOT NULL COMMENT '完整事件键原文；软删除及内容清理后保留',
    qualification_ref LONGTEXT COLLATE utf8mb4_bin NULL COMMENT '真实接收资格和字段投影证明引用，未知时保留NULL',
    preference_revision CHAR(29) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '所读取的真实偏好修订时间；缺行或历史未知为NULL',
    notice_id BIGINT NULL COMMENT '适用的同域站内通知编号；未创建或清理后可为NULL',
    outcome VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '逐人处理结果，历史外发未证明时标为未知',
    reason_code VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '安全原因代码，未知时保留NULL',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '收据物理创建时刻',
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '收据物理维护时刻',
    PRIMARY KEY (receipt_id),
    UNIQUE KEY uk_notice_receipt_intent_user_type (intent_id, recipient_user_id, notice_type),
    KEY idx_notice_receipt_user_type (recipient_user_id, notice_type, receipt_id),
    KEY idx_notice_receipt_notice (notice_id)
) ENGINE=InnoDB ROW_FORMAT=DYNAMIC DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='平台身份通知逐人最小幂等收据，不随展示内容删除';

CREATE TABLE `platform_identity_notice_channel_task` (
    task_id BIGINT NOT NULL AUTO_INCREMENT COMMENT '本平台身份单接收人单渠道任务编号',
    receipt_id BIGINT NOT NULL COMMENT '同域逐人收据编号',
    channel VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '已登记渠道稳定代码',
    application_ref LONGBLOB NOT NULL COMMENT '已核实的原应用完整内部引用字节，不包含秘密',
    application_revision BIGINT NOT NULL COMMENT '原应用真实配置修订，不以当前配置替换',
    source_identity_epoch BINARY(16) NOT NULL COMMENT '任务原应用身份专用非零代际，不随普通配置变更替换',
    target_binding_ref VARBINARY(256) NOT NULL COMMENT '已核实的原绑定内部引用，不保存外部接收标识',
    binding_revision VARBINARY(256) NOT NULL COMMENT '原绑定的真实修订引用',
    payload_ref LONGTEXT COLLATE utf8mb4_bin NOT NULL COMMENT '原最小内容引用和受控目标，不由请求指定任意地址',
    payload_summary LONGTEXT COLLATE utf8mb4_bin NOT NULL COMMENT '已按接收人字段范围裁定的最小渠道摘要',
    payload_target LONGTEXT COLLATE utf8mb4_bin NOT NULL COMMENT '绑定本人及原范围的受控目标，不接受任意外部地址',
    payload_revision BIGINT NOT NULL COMMENT '原内容修订，重核前不得更换',
    payload_digest BINARY(32) NOT NULL COMMENT '原最小内容完整摘要，只校验不代替原文',
    state VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT 'PENDING、CLAIMED、IN_FLIGHT、ACCEPTED、BLOCKED、FAILED或UNKNOWN等技术状态',
    attempt_no INT NOT NULL COMMENT '已分配的实际尝试序号，初始为0',
    current_attempt_id BIGINT NULL COMMENT '当前权威尝试编号，未领取时为NULL',
    fence BIGINT NOT NULL COMMENT '领取栅栏，条件更新时核对',
    lease_owner VARBINARY(128) NULL COMMENT '真实worker内部引用，未领取时为NULL',
    lease_until DATETIME(6) NULL COMMENT '数据库时钟租约截止，未领取时为NULL',
    due_at DATETIME(6) NOT NULL COMMENT '数据库时钟下次可领取时刻',
    revision BIGINT NOT NULL COMMENT '任务条件更新修订',
    reason_code VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '安全原因代码，未知时保留NULL',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '任务物理创建时刻',
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '任务物理维护时刻',
    PRIMARY KEY (task_id),
    UNIQUE KEY uk_notice_task_receipt_channel (receipt_id, channel),
    KEY idx_notice_task_due (state, due_at, task_id),
    KEY idx_notice_task_lease (state, lease_until, task_id)
) ENGINE=InnoDB ROW_FORMAT=DYNAMIC DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='平台身份通知渠道任务，目标和内容绑定原事实';

CREATE TABLE `platform_identity_notice_delivery_attempt` (
    attempt_id BIGINT NOT NULL AUTO_INCREMENT COMMENT '本平台身份渠道投递尝试编号',
    task_id BIGINT NOT NULL COMMENT '同域渠道任务编号',
    attempt_no INT NOT NULL COMMENT '该任务内实际尝试顺序',
    fence BIGINT NOT NULL COMMENT '领取该尝试时的任务栅栏',
    worker_ref VARBINARY(128) NOT NULL COMMENT '真实worker内部引用',
    claim_qualification_revision VARBINARY(49) NULL COMMENT '领取时已核资格域代际及水位，旧未知为NULL',
    send_permit BINARY(16) NULL COMMENT '本次唯一外发许可；未签发为NULL',
    permitted_at DATETIME(6) NULL COMMENT '数据库时钟签发许可时刻；未签发为NULL',
    application_ref LONGBLOB NULL COMMENT '许可固定的原应用完整内部引用字节；未签发为NULL',
    application_revision BIGINT NULL COMMENT '许可固定的原应用配置修订；未签发为NULL',
    source_identity_epoch BINARY(16) NULL COMMENT '许可固定的原应用身份专用代际；未签发为NULL',
    target_binding_ref VARBINARY(256) NULL COMMENT '许可固定的原绑定引用；未签发为NULL',
    binding_revision VARBINARY(256) NULL COMMENT '许可固定的原绑定修订；未签发为NULL',
    payload_revision BIGINT NULL COMMENT '许可固定的原内容修订；未签发为NULL',
    payload_digest BINARY(32) NULL COMMENT '许可固定的原内容摘要；未签发为NULL',
    result_code VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '真实受理、已知失败或未知结果代码',
    vendor_ref VARBINARY(256) NULL COMMENT '已证实且允许保存的最小厂商结果引用',
    observations JSON NULL COMMENT '脱敏最小结果观察历史；不保存凭据、接收标识或原始响应',
    revision BIGINT NOT NULL COMMENT '尝试条件更新修订',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '尝试物理创建时刻',
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '尝试物理维护时刻',
    PRIMARY KEY (attempt_id),
    UNIQUE KEY uk_notice_attempt_number (task_id, attempt_no),
    UNIQUE KEY uk_notice_send_permit (send_permit),
    KEY idx_notice_attempt_task (task_id, attempt_id)
) ENGINE=InnoDB ROW_FORMAT=DYNAMIC DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='平台身份通知单次尝试、唯一发送许可及脱敏观察';

-- 仅采用本平台身份现有通知作为历史来源；保留所有原行和ID，不推定过去的外发结果或创建渠道任务。
-- 停写期间两项历史事实在同一DML事务提交；DDL中断不视为可回滚，版本须在核对后登记。
START TRANSACTION;
INSERT INTO `platform_identity_notice_event_intent`
    (source_code, event_key, notice_type, state, historical_notice_id, revision)
SELECT 'HISTORICAL_NOTICE', event_key, notice_type, 'HISTORICAL', notice_id, 1
FROM `platform_identity_notice`;

INSERT INTO `platform_identity_notice_recipient_receipt`
    (intent_id, recipient_user_id, notice_type, event_key, notice_id, outcome)
SELECT intent.intent_id, notice.user_id, notice.notice_type, notice.event_key, notice.notice_id, 'HISTORICAL_UNKNOWN'
FROM `platform_identity_notice` notice
JOIN `platform_identity_notice_event_intent` intent ON intent.historical_notice_id=notice.notice_id;
COMMIT;
