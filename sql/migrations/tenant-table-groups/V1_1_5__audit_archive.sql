-- P11-M15-BE-08/52/53、DB-12/13；模块15技术方案§5、§5.1和§6。
-- 本来源同时作为新企业的具名表组模板；仅由可信企业目录和固定安装／升级入口渲染。
-- 顺序承接1.1.4；不迁移、补造或覆盖旧事件，也不在建表时声明历史归档覆盖完整。
-- 重复执行前核实精确版本及全部目标结构；同名未知对象、中断或漂移均停止，不用IF NOT EXISTS掩盖。
-- DDL隐式提交，失败保全现场；恢复或前滚须核同版备份、原生结构、停写和精确授权，不自动删表或覆盖事实。
-- 访问限模块15封闭归档／读取维护；UTC控制时间为秒，物理create_time/update_time使用数据库会话时间。
CREATE TABLE `${tenant_code}_audit_archive_batch` (
    batch_id BIGINT NOT NULL COMMENT '本域归档批次稳定正编号',
    source_domain VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '可信审计域固定代码',
    owner_id BIGINT NOT NULL COMMENT '可信目录中的本企业稳定身份',
    source_table VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '归档源审计表固定种类',
    snapshot_id VARBINARY(128) NOT NULL COMMENT '冻结来源集合的真实快照标识原字节',
    source_range JSON NOT NULL COMMENT '本次冻结的来源范围与身份边界',
    schema_version INT NOT NULL COMMENT '归档批次清单和载荷解释版本',
    stage VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '实际归档技术阶段，未知或未确认不得作为完整归档',
    attempt INT NOT NULL COMMENT '当前批次实际执行尝试',
    fence BIGINT NOT NULL COMMENT '该批次维护栅栏修订',
    record_count BIGINT NOT NULL COMMENT '冻结的完整事件数',
    object_count BIGINT NULL COMMENT '实际完整对象数；未确定为NULL',
    byte_count BIGINT NULL COMMENT '对象载荷总字节数；未确定为NULL',
    ordered_sha256 BINARY(32) NULL COMMENT '完整来源事件全序摘要；未核实为NULL',
    objects_sha256 BINARY(32) NULL COMMENT '版本1全序对象声明摘要；未核实为NULL',
    verification_reference JSON NULL COMMENT '对象反读、索引及恢复依据引用；未完成为NULL',
    first_confirmed_at DATETIME NULL COMMENT '首次完整确认UTC秒；重复归档及恢复不得重置',
    revision BIGINT NOT NULL COMMENT '批次声明变化时递增的修订',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '物理记录创建时间',
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '物理记录更新时间',
    PRIMARY KEY (batch_id),
    UNIQUE KEY uk_audit_archive_snapshot (source_domain, snapshot_id),
    KEY idx_audit_archive_batch_stage (stage, create_time, batch_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='企业审计归档批次与首次完整确认控制';

CREATE TABLE `${tenant_code}_audit_archive_object` (
    object_id BIGINT NOT NULL COMMENT '本域不可变归档对象稳定正编号，也是本库存储定位',
    batch_id BIGINT NOT NULL COMMENT '所属真实归档批次编号',
    batch_object_ordinal BIGINT NOT NULL COMMENT '对象在批次完整清单中的零起始顺序',
    object_version VARBINARY(256) NOT NULL COMMENT '对象不可变版本原字节；当前格式为sha256冒号及64位小写十六进制',
    object_size BIGINT NOT NULL COMMENT '对象完整载荷字节数',
    object_sha256 BINARY(32) NOT NULL COMMENT '对象完整载荷SHA256原字节',
    record_count BIGINT NOT NULL COMMENT '对象中完整事件记录数',
    index_sha256 BINARY(32) NOT NULL COMMENT '对象内全序逻辑身份、筛选事实及来源原组件的版本1索引摘要',
    status VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '对象真实技术状态；未确认及未知状态不得交付',
    revision BIGINT NOT NULL COMMENT '对象控制声明变化时递增的修订',
    delete_epoch BIGINT NOT NULL COMMENT '对象删除资格及读取pin的当前栅栏代际',
    accepting_pins TINYINT UNSIGNED NOT NULL COMMENT '是否允许对当前对象版本获取读取pin，严格0或1',
    object_payload LONGBLOB NOT NULL COMMENT '不可变完整归档载荷；只由封闭维护和授权读取取得，不返回物理存储信息',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '物理记录创建时间',
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '物理控制记录更新时间，不修改原载荷',
    PRIMARY KEY (object_id),
    UNIQUE KEY uk_audit_archive_object_order (batch_id, batch_object_ordinal)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='企业审计归档不可变对象及版本控制';

CREATE TABLE `${tenant_code}_audit_archive_index` (
    source_domain VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '可信审计域固定代码',
    owner_id BIGINT NOT NULL COMMENT '可信目录中的本企业稳定身份',
    source_table VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '原审计表固定种类',
    event_id BIGINT NOT NULL COMMENT '原事件稳定正编号，不跨域或跨表假设唯一',
    batch_id BIGINT NOT NULL COMMENT '所属真实归档批次编号',
    object_id BIGINT NOT NULL COMMENT '完整原事件所在的归档对象编号',
    object_version VARBINARY(256) NOT NULL COMMENT '该索引绑定的不可变对象版本原字节',
    object_ordinal BIGINT NOT NULL COMMENT '事件在对象内的零起始顺序',
    occurred_at_iso CHAR(20) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '原事件实际发生时刻UTC秒，保持原值',
    module_code VARCHAR(64) NOT NULL COMMENT '原事件模块代码原值，不折叠大小写或尾空格',
    action_type VARCHAR(64) NOT NULL COMMENT '原事件动作代码原值，不折叠大小写或尾空格',
    operator_user_id BIGINT NULL COMMENT '原事件真实用户主体编号；原NULL保留',
    source_namespace VARBINARY(128) NULL COMMENT '已登记来源命名空间完整原字节；缺失保留NULL',
    source_event_key LONGBLOB NULL COMMENT '真实来源事件键完整原字节；缺失保留NULL',
    source_subevent_present TINYINT UNSIGNED NULL COMMENT '真实子事件存在标志；未知保留NULL，0与空子键不同',
    source_subevent_key LONGBLOB NULL COMMENT '真实来源子事件键完整原字节；NULL及空值分别保留',
    source_identity_hash BINARY(32) NULL COMMENT '完整来源身份候选摘要；非唯一，缺失保留NULL',
    revision BIGINT NOT NULL COMMENT '索引声明变化时递增的修订',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '物理索引创建时间',
    PRIMARY KEY (source_domain, owner_id, source_table, event_id),
    UNIQUE KEY uk_audit_archive_object_event (object_id, object_ordinal),
    KEY idx_audit_archive_source (source_identity_hash, event_id),
    KEY idx_audit_archive_time (occurred_at_iso, event_id),
    KEY idx_audit_archive_module_action (module_code, action_type, occurred_at_iso, event_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='企业归档事件索引；完整事实在同域不可变对象中';

CREATE TABLE `${tenant_code}_audit_archive_pin` (
    object_id BIGINT NOT NULL COMMENT '已固定版本的同域归档对象编号',
    pin_id VARBINARY(16) NOT NULL COMMENT '一次读取pin的完整随机标识',
    object_version VARBINARY(256) NOT NULL COMMENT '取得pin时固定的不可变对象版本原字节',
    delete_epoch BIGINT NOT NULL COMMENT '取得pin时对象删除资格的栅栏代际',
    query_key VARBINARY(512) NOT NULL COMMENT '已登记读取或导出命令的完整引用字节',
    expires_at DATETIME NOT NULL COMMENT '本pin截止时刻UTC秒；过期禁止交付',
    revision BIGINT NOT NULL COMMENT '续期或完成状态的条件修订',
    completed_at DATETIME NULL COMMENT '读取完成UTC秒；未完成保持NULL',
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '物理记录创建时间',
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '物理记录更新时间',
    PRIMARY KEY (object_id, pin_id),
    KEY idx_audit_archive_pin_active (object_id, object_version, completed_at, expires_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='企业归档固定对象版本读取pin；不代替保全hold';
