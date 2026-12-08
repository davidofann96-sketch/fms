-- 企业企微配置当前建表来源；只保存秘密引用，不能据此取得秘密读取或真实启用资格。
-- MySQL 8.0.12；须经企业表组来源登记、原生参照及实际结构核验后使用，不自动迁移旧内存设置。
CREATE TABLE `${tenant_code}_wecom_config` (
  `id` BIGINT NOT NULL COMMENT '固定配置行编号1，出现其他行时拒绝当前配置',
  `corp_id` LONGBLOB NULL COMMENT '非秘密企业标识的完整严格UTF-8字节',
  `agent_id` LONGBLOB NULL COMMENT '非秘密应用标识的完整严格UTF-8字节',
  `redirect_uri` LONGBLOB NULL COMMENT '本次配置的非秘密回调地址原文，不据此取得可信回调登记资格',
  `application_reference` LONGBLOB NULL COMMENT '已登记应用引用的完整严格UTF-8字节，不是秘密值',
  `source_identity_epoch` BINARY(16) NULL COMMENT '当前应用身份专用非零代际；旧来源未知为NULL',
  `callback_reference` LONGBLOB NULL COMMENT '已登记可信回调引用的完整严格UTF-8字节',
  `secret_ref` LONGBLOB NULL COMMENT '已批准秘密提供器中的不可变应用秘密版本引用，不存秘密明文',
  `verification_secret_ref` LONGBLOB NULL COMMENT '首次验证所需秘密的受控引用，不存验证码或旧秘密',
  `enabled` TINYINT NOT NULL COMMENT '明确配置启用标志，只有0或1有定义',
  `auto_sync` TINYINT NOT NULL COMMENT '明确自动同步设置，不能据此授予系统任务资格',
  `first_scan_mode` VARCHAR(32) NOT NULL COMMENT '已确认首次扫码处理方式，应用层严格核枚举',
  `verify_mode` VARCHAR(32) NULL COMMENT 'NULL表示尚未配置验证方式，保存时必须明确合法枚举',
  `jwt_expires_hours` INT NOT NULL COMMENT '小时数仅1、8、24、48、168，其中168为七天',
  `refresh_expires_days` INT NOT NULL COMMENT '天数仅7、30、90、180或0，0明确表示永久，不解释旧未知数据',
  `idle_timeout_hours` INT NOT NULL COMMENT '小时数仅1、2、4、8、12或0，0明确表示不限，仍须实际服务端核验',
  `config_revision` BIGINT NOT NULL COMMENT '企微配置自身的正修订，实际配置变更才递增',
  `schema_version` VARCHAR(8) NOT NULL COMMENT '本配置表示版本，当前为1，未知表示拒绝',
  `create_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '配置行物理创建时刻',
  `update_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '配置行物理更新时间',
  PRIMARY KEY (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='企业企微配置与受控秘密引用';
