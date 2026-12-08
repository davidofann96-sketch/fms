-- 为已采用 V1.1.27 的企业新增共用导入批次表，新建企业使用同一结构。
-- 不回填旧批次、不改其他表。中断按原升级见证核实并续行，已有业务结果沿正式恢复路径保全。
CREATE TABLE `${tenant_code}_business_import_batch` (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '行主键；仅BATCH行主键可作为业务批次编号',
    record_kind VARBINARY(16) NOT NULL COMMENT 'BATCH为批次头，ROW_RESULT为科目行结果',
    import_type VARBINARY(32) NULL COMMENT '批次头的导入类型，行结果为空并从原批次核对',
    request_key VARBINARY(256) NULL COMMENT '原请求键完整UTF8字节，仅批次头保存',
    actor_user_id BIGINT NULL COMMENT '批次头的原可信提交人编号，行结果从原批次核对',
    request_body LONGBLOB NULL COMMENT '批次头保存规范参数的完整字节，不包含上传文件原文',
    file_sha256 BINARY(32) NULL COMMENT '批次头上传文件的内容摘要',
    template_version VARBINARY(128) NULL COMMENT '批次头冻结的适用模板或解析合同版本',
    frozen_target JSON NULL COMMENT '批次头首次合法解析的企业内业务目标，续办不重选默认值',
    batch_id BIGINT NULL COMMENT '行结果所属本企业批次头主键，批次头为空',
    source_row_key VARBINARY(256) NULL COMMENT '行结果的稳定文件定位键，批次头为空',
    status VARBINARY(32) NOT NULL COMMENT '批次头使用四个正式状态，行结果为成功或确定失败',
    result_json JSON NULL COMMENT '已提交行身份或确定行错误及定位，批次终止时保存可回读的结果',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '该条事实实际保存时间',
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '该条事实实际更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_business_import_request (import_type, request_key),
    UNIQUE KEY uk_business_import_source_row (batch_id, source_row_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs COMMENT='企业共用导入批次头及独立科目行结果';
