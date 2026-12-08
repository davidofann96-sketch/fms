package com.fms.tenant;

import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/** 目录声明事实，不代表已安装结构或数据库写入能力。 */
final class TenantSchemaVersionSource {
    record Declaration(String table, Map<String, String> versions) {}
    private TenantSchemaVersionSource() {}

    static Declaration requireDeclared(TenantTableGroupProvisioner owner, String tenantCode, String catalogSha256) {
        TenantCodeValidator.requireValid(tenantCode);
        if (owner == null || catalogSha256 == null) throw invalid();
        var sourceCatalog = owner.fixedVersionSourceCatalog(tenantCode, catalogSha256);
        var tables = sourceCatalog.tables();
        var versionTables = tables.stream().filter(table -> "schema_version".equals(table.logicalName())).toList();
        if (versionTables.size() != 1) throw invalid();
        var versionTable = versionTables.getFirst();
        if (!"sql/templates/schema_version_v1.sql".equals(versionTable.definitionFile())
            || !(tenantCode.toLowerCase(Locale.ROOT) + "_schema_version").equals(versionTable.physicalName())
            || !versionTable.columns().stream().map(TenantTableGroupProvisioner.FixedColumnDescriptor::name).toList()
                .equals(List.of("template_code", "template_sha256", "create_time"))) throw invalid();
        Map<String, String> versions = new TreeMap<>();
        for (var table : tables) {
            String code = Path.of(table.definitionFile()).getFileName().toString();
            String hash = table.definitionSha256();
            if (!code.matches("[A-Za-z0-9_.-]{1,64}") || !code.endsWith(".sql") || !hash.matches("[A-F0-9]{64}")) throw invalid();
            String previous = versions.putIfAbsent(code, hash);
            if (previous != null && !previous.equals(hash)) throw invalid();
        }
        // 自动与跳过创建都会登记组件结果。预留时即核原表定义，避免完成整组DDL后才发现缺表。
        String componentSource = TenantTableDefinitionSources.INITIALIZATION_COMPONENTS;
        var componentTables = tables.stream().filter(table -> "initialization_component".equals(table.logicalName())).toList();
        if (componentTables.size() != 1 || !componentSource.equals(componentTables.getFirst().definitionFile())
            || !sourceCatalog.sourceSha256(componentSource).equals(componentTables.getFirst().definitionSha256())) {
            throw new TenantLifecycleFenceException("企业创建目录缺少同版初始化组件表");
        }
        String combinationSource = TenantTableDefinitionSources.VOUCHER_ENTRY_COMBINATION;
        var combinationTables = tables.stream().filter(table -> combinationSource.equals(table.definitionFile()))
            .map(TenantTableGroupProvisioner.FixedEnterpriseTableDescriptor::logicalName).sorted().toList();
        if (!combinationTables.equals(List.of("voucher_entry_combination", "voucher_entry_combination_value"))
            || !sourceCatalog.sourceSha256(combinationSource)
                .equals(versions.get(Path.of(combinationSource).getFileName().toString()))) throw invalid();
        String correctionSource = TenantTableDefinitionSources.VOUCHER_CORRECTION;
        var correctionTables = tables.stream().filter(table -> correctionSource.equals(table.definitionFile()))
            .map(TenantTableGroupProvisioner.FixedEnterpriseTableDescriptor::logicalName).sorted().toList();
        if (!correctionTables.equals(List.of("voucher_correction", "voucher_correction_range"))
            || !sourceCatalog.sourceSha256(correctionSource)
                .equals(versions.get(Path.of(correctionSource).getFileName().toString()))) throw invalid();
        String numberSource = TenantTableDefinitionSources.BUSINESS_NUMBER_RESERVATION;
        var numberTables = tables.stream().filter(table -> numberSource.equals(table.definitionFile()))
            .map(TenantTableGroupProvisioner.FixedEnterpriseTableDescriptor::logicalName).toList();
        if (!numberTables.equals(List.of("business_number_reservation"))
            || !sourceCatalog.sourceSha256(numberSource)
                .equals(versions.get(Path.of(numberSource).getFileName().toString()))) throw invalid();
        // 新建模板已直接包含升级结果；只有精确目标列和已核摘要均存在时才登记同版标记。
        var auditTables = tables.stream().filter(table -> "audit_event".equals(table.logicalName())).toList();
        if (auditTables.size() != 1 || !"sql/templates/audit_v1.sql".equals(auditTables.getFirst().definitionFile())) throw invalid();
        var eventVersions = auditTables.getFirst().columns().stream()
            .filter(column -> "event_schema_version".equals(column.name())).toList();
        if (eventVersions.size() != 1 || !"INT".equals(eventVersions.getFirst().type())
            || !"event_schema_version INT NOT NULL COMMENT '事件模式版本：0仅表示加列前的旧事件，当前写入显式使用1'"
                .equals(eventVersions.getFirst().definition())) throw invalid();
        String upgradeSource = TenantTableDefinitionSources.AUDIT_EVENT_SCHEMA_VERSION;
        String upgradeCode = Path.of(upgradeSource).getFileName().toString();
        String upgradeHash = sourceCatalog.sourceSha256(upgradeSource);
        if (versions.putIfAbsent(upgradeCode, upgradeHash) != null) throw invalid();
        String archiveSource = TenantTableDefinitionSources.AUDIT_ARCHIVE;
        String archiveHash = sourceCatalog.sourceSha256(archiveSource);
        for (String name : List.of("audit_archive_batch", "audit_archive_object", "audit_archive_index", "audit_archive_pin")) {
            var matches = tables.stream().filter(table -> name.equals(table.logicalName())).toList();
            if (matches.size() != 1 || !archiveSource.equals(matches.getFirst().definitionFile())
                || !archiveHash.equals(matches.getFirst().definitionSha256())) throw invalid();
        }
        if (!archiveHash.equals(versions.get(Path.of(archiveSource).getFileName().toString()))) throw invalid();
        String noticeSource = TenantTableDefinitionSources.NOTICE_RELIABLE;
        String noticeHash = sourceCatalog.sourceSha256(noticeSource);
        for (String name : List.of("notice_event_intent", "notice_recipient_receipt", "notice_channel_task", "notice_delivery_attempt")) {
            var matches = tables.stream().filter(table -> name.equals(table.logicalName())).toList();
            if (matches.size() != 1 || !noticeSource.equals(matches.getFirst().definitionFile())
                || !noticeHash.equals(matches.getFirst().definitionSha256())) throw invalid();
        }
        if (!noticeHash.equals(versions.get(Path.of(noticeSource).getFileName().toString()))) throw invalid();
        String commandSource=TenantTableDefinitionSources.PERIOD_CLOSE_COMMAND;
        String commandHash=sourceCatalog.sourceSha256(commandSource);
        var command=tables.stream().filter(table->"accounting_period_close_command".equals(table.logicalName())).toList();
        if(command.size()!=1 || !commandSource.equals(command.getFirst().definitionFile())
                || !commandHash.equals(command.getFirst().definitionSha256())
                || !commandHash.equals(versions.get(Path.of(commandSource).getFileName().toString())))throw invalid();
        String channelSource=TenantTableDefinitionSources.NOTICE_CHANNEL_PREFERENCE;
        String channelHash=sourceCatalog.sourceSha256(channelSource);
        var channel=tables.stream().filter(table->"notice_channel_preference".equals(table.logicalName())).toList();
        if(channel.size()!=1 || !channelSource.equals(channel.getFirst().definitionFile())
                || !channelHash.equals(channel.getFirst().definitionSha256())
                || !channelHash.equals(versions.get(Path.of(channelSource).getFileName().toString())))throw invalid();
        for(String source : List.of(TenantTableDefinitionSources.WECOM_BINDING_REVIEW,
                TenantTableDefinitionSources.WECOM_FIRST_VERIFICATION_BUDGET)) {
            String logical=source.equals(TenantTableDefinitionSources.WECOM_BINDING_REVIEW)
                ?"wecom_binding_review":"wecom_first_verification_budget";
            String hash=sourceCatalog.sourceSha256(source);
            var found=tables.stream().filter(table->logical.equals(table.logicalName())).toList();
            if(found.size()!=1 || !source.equals(found.getFirst().definitionFile())
                    || !hash.equals(found.getFirst().definitionSha256())
                    || !hash.equals(versions.get(Path.of(source).getFileName().toString())))throw invalid();
        }
        for (String name : List.of("voucher", "voucher_entry_template")) {
            var matches = tables.stream().filter(table -> name.equals(table.logicalName())).toList();
            if (matches.size() != 1 || !"sql/templates/voucher_core_v1.sql".equals(matches.getFirst().definitionFile())) throw invalid();
            var creators = matches.getFirst().columns().stream().filter(column -> "creator_user_id".equals(column.name())).toList();
            String expected = "voucher".equals(name)
                ? "`creator_user_id` BIGINT NULL COMMENT '真实已核制单人稳定用户ID，历史未知及无用户主体保留NULL'"
                : "`creator_user_id` BIGINT NULL COMMENT '真实已核模板创建人稳定用户ID，历史未知及无用户主体保留NULL'";
            if (creators.size() != 1 || !"BIGINT".equals(creators.getFirst().type())
                    || !expected.equals(creators.getFirst().definition())) throw invalid();
        }
        var wecom = tables.stream().filter(table -> "wecom_config".equals(table.logicalName())).toList();
        if (wecom.size()!=1 || !TenantTableDefinitionSources.WECOM_CONFIGURATION_CURRENT.equals(wecom.getFirst().definitionFile())) throw invalid();
        var epochs = wecom.getFirst().columns().stream().filter(column -> "source_identity_epoch".equals(column.name())).toList();
        if (epochs.size()!=1 || !"BINARY".equals(epochs.getFirst().type())
            || !"`source_identity_epoch` BINARY(16) NULL COMMENT '当前应用身份专用非零代际；旧来源未知为NULL'"
                .equals(epochs.getFirst().definition())) throw invalid();
        for (String source : List.of(TenantTableDefinitionSources.WECOM_CONFIGURATION, TenantTableDefinitionSources.WECOM_SOURCE_EPOCH)) {
            if (versions.putIfAbsent(Path.of(source).getFileName().toString(), sourceCatalog.sourceSha256(source)) != null) throw invalid();
        }
        var roles=tables.stream().filter(table -> "role".equals(table.logicalName())).toList();
        if(roles.size()!=1 || !"sql/templates/p1_tenant_tables_template.sql".equals(roles.getFirst().definitionFile()))throw invalid();
        var roleRevisions=roles.getFirst().columns().stream().filter(column -> "revision".equals(column.name())).toList();
        if(roleRevisions.size()!=1 || !"BIGINT".equals(roleRevisions.getFirst().type())
            || !"revision BIGINT NULL DEFAULT NULL COMMENT '角色真实正递增修订，历史来源未知为NULL'".equals(roleRevisions.getFirst().definition()))throw invalid();
        String roleSource=TenantTableDefinitionSources.ROLE_REVISION;
        if(versions.putIfAbsent(Path.of(roleSource).getFileName().toString(),sourceCatalog.sourceSha256(roleSource))!=null)throw invalid();
        String remarkSource = TenantTableDefinitionSources.ROLE_REMARK;
        if (roles.getFirst().columns().stream().noneMatch(column -> "remark".equals(column.name())
                && "LONGTEXT".equals(column.type()) && "remark LONGTEXT NULL COMMENT '角色备注，历史未设置保留NULL'".equals(column.definition()))
            || versions.putIfAbsent(Path.of(remarkSource).getFileName().toString(),
                sourceCatalog.sourceSha256(remarkSource)) != null) throw invalid();
        var subjects=tables.stream().filter(table -> "accounting_subject".equals(table.logicalName())).toList();
        if(subjects.size()!=1)throw invalid();
        for(String field : List.of("subject_id","stable_subject_id","inherited_from_subject_id","inherited_from_revision","content_revision")) {
            var columns=subjects.getFirst().columns().stream().filter(column -> field.equals(column.name())).toList();
            if(columns.size()!=1 || !"BIGINT".equals(columns.getFirst().type())
                || !columns.getFirst().definition().startsWith(field+" BIGINT NULL COMMENT '"))throw invalid();
        }
        String subjectSource=TenantTableDefinitionSources.SUBJECT_IDENTITY;
        if(versions.putIfAbsent(Path.of(subjectSource).getFileName().toString(),sourceCatalog.sourceSha256(subjectSource))!=null)throw invalid();
        var subjectVersions = tables.stream().filter(table -> "accounting_subject_version".equals(table.logicalName())).toList();
        String subjectLifecycle = TenantTableDefinitionSources.SUBJECT_LIFECYCLE;
        if (subjectVersions.size() != 1 || !"sql/templates/accounting_subject_v1.sql".equals(subjectVersions.getFirst().definitionFile())
            || subjectVersions.getFirst().columns().stream().noneMatch(column -> "lifecycle_status".equals(column.name())
                && "VARCHAR".equals(column.type())
                && "lifecycle_status VARCHAR(16) NULL COMMENT '全局生命周期 DRAFT、ACTIVE、ARCHIVED，旧状态待核为NULL'".equals(column.definition()))
            || versions.putIfAbsent(Path.of(subjectLifecycle).getFileName().toString(),
                sourceCatalog.sourceSha256(subjectLifecycle)) != null) throw invalid();
        requireColumn(subjectVersions.getFirst(), "code_retired", "TINYINT",
            "code_retired TINYINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '版本码占用状态：0为业务身份，1为合法删除后保留原码'");
        String codeRetiredSource = TenantTableDefinitionSources.SUBJECT_CODE_RETIRED;
        if (versions.putIfAbsent(Path.of(codeRetiredSource).getFileName().toString(),
            sourceCatalog.sourceSha256(codeRetiredSource)) != null) throw invalid();
        var balance = tables.stream().filter(table -> "initial_balance".equals(table.logicalName())).findFirst().orElseThrow(TenantSchemaVersionSource::invalid);
        var columns = balance.columns();
        if (columns.stream().noneMatch(column -> "balance_direction".equals(column.name())
                && "VARCHAR".equals(column.type())
                && "balance_direction VARCHAR(8) NULL COMMENT '期初余额实际方向借或贷，旧记录未保存为NULL'".equals(column.definition()))
            || columns.stream().noneMatch(column -> "amount_text".equals(column.name())
                && "LONGTEXT".equals(column.type())
                && "amount_text LONGTEXT NULL COMMENT '期初金额的输入原文，未留存为NULL'".equals(column.definition()))) throw invalid();
        String balanceSource = TenantTableDefinitionSources.INITIAL_BALANCE_DIRECTION;
        if (versions.putIfAbsent(Path.of(balanceSource).getFileName().toString(),
            sourceCatalog.sourceSha256(balanceSource)) != null) throw invalid();
        String openingCombinationSource = TenantTableDefinitionSources.INITIAL_BALANCE_COMBINATION;
        var openingCombinationTables = tables.stream().filter(table -> openingCombinationSource.equals(table.definitionFile()))
            .map(TenantTableGroupProvisioner.FixedEnterpriseTableDescriptor::logicalName).sorted().toList();
        if (!openingCombinationTables.equals(List.of("initial_balance_combo", "initial_balance_combo_value"))
            || !sourceCatalog.sourceSha256(openingCombinationSource)
                .equals(versions.get(Path.of(openingCombinationSource).getFileName().toString()))) throw invalid();
        String creatorSource = TenantTableDefinitionSources.VOUCHER_CREATOR;
        String creatorHash = sourceCatalog.sourceSha256(creatorSource);
        if (versions.putIfAbsent(Path.of(creatorSource).getFileName().toString(), creatorHash) != null) throw invalid();
        var vouchers = tables.stream().filter(table -> "voucher".equals(table.logicalName())).toList();
        if (vouchers.size() != 1 || vouchers.getFirst().columns().stream().noneMatch(column ->
            "ever_posted".equals(column.name()) && "TINYINT".equals(column.type())
                && "`ever_posted` TINYINT UNSIGNED NULL COMMENT '曾正式记账为1，新建未记账为0，历史未核实为NULL'"
                    .equals(column.definition()))) throw invalid();
        String everPostedSource = TenantTableDefinitionSources.VOUCHER_EVER_POSTED;
        if (versions.putIfAbsent(Path.of(everPostedSource).getFileName().toString(),
            sourceCatalog.sourceSha256(everPostedSource)) != null) throw invalid();
        var formalColumns = vouchers.getFirst().columns().stream().map(TenantTableGroupProvisioner.FixedColumnDescriptor::name).toList();
        String formalSource = TenantTableDefinitionSources.VOUCHER_FORMAL_SEQUENCE;
        if (!formalColumns.containsAll(List.of("voucher_type_id", "sequence_no"))
            || versions.putIfAbsent(Path.of(formalSource).getFileName().toString(),
                sourceCatalog.sourceSha256(formalSource)) != null) throw invalid();
        String draftSource = TenantTableDefinitionSources.VOUCHER_DRAFT_REVISION;
        var voucherDefinitions = vouchers.getFirst().columns().stream()
            .map(TenantTableGroupProvisioner.FixedColumnDescriptor::definition).toList();
        if (!voucherDefinitions.contains("`draft_revision` BIGINT NOT NULL DEFAULT 1 COMMENT '草稿内容与编辑资格修订，从1开始'")
            || !voucherDefinitions.contains("`manual_origin_verified` TINYINT UNSIGNED NULL DEFAULT NULL COMMENT '经服务端验证的手工来源为1，其他来源待核为NULL'")
            || versions.putIfAbsent(Path.of(draftSource).getFileName().toString(),
                sourceCatalog.sourceSha256(draftSource)) != null) throw invalid();
        String attachmentSource = TenantTableDefinitionSources.VOUCHER_ATTACHED_DOCUMENT_COUNT;
        if (!voucherDefinitions.contains("`attached_document_count` SMALLINT UNSIGNED NULL DEFAULT NULL COMMENT '凭证附单据数，0至999，NULL表示缺少来源'")
            || versions.putIfAbsent(Path.of(attachmentSource).getFileName().toString(),
                sourceCatalog.sourceSha256(attachmentSource)) != null) throw invalid();
        var members = tables.stream().filter(table -> "user".equals(table.logicalName())).toList();
        String memberSource = TenantTableDefinitionSources.MEMBER_REVISION;
        if (members.size() != 1 || !"sql/templates/p1_tenant_tables_template.sql".equals(members.getFirst().definitionFile())
            || members.getFirst().columns().stream().noneMatch(column -> "member_revision".equals(column.name())
                && "BIGINT".equals(column.type())
                && "member_revision BIGINT NOT NULL DEFAULT 1 COMMENT '企业成员资料修订号，自1开始，受控成员写入时递增'".equals(column.definition()))
            || versions.putIfAbsent(Path.of(memberSource).getFileName().toString(),
                sourceCatalog.sourceSha256(memberSource)) != null) throw invalid();
        String userExportSource = TenantTableDefinitionSources.USER_EXPORT;
        var userExportTables = tables.stream().filter(table -> userExportSource.equals(table.definitionFile())).toList();
        if (userExportTables.size() != 1 || !"user_export".equals(userExportTables.getFirst().logicalName())
            || !sourceCatalog.sourceSha256(userExportSource)
                .equals(versions.get(Path.of(userExportSource).getFileName().toString()))) throw invalid();
        String fundSource = TenantTableDefinitionSources.FUND_MASTER_REQUEST;
        var receipts = tables.stream().filter(table -> fundSource.equals(table.definitionFile())).toList();
        if (receipts.size() != 1 || !"fund_master_request".equals(receipts.getFirst().logicalName())
                || !sourceCatalog.sourceSha256(fundSource).equals(versions.get(Path.of(fundSource).getFileName().toString()))) throw invalid();
        String importSource = TenantTableDefinitionSources.BUSINESS_IMPORT_BATCH;
        var supplements = tables.stream().filter(table -> TenantTableDefinitionSources.MIGRATION_SUPPLEMENT_SOURCE.equals(table.definitionFile()))
            .map(TenantTableGroupProvisioner.FixedEnterpriseTableDescriptor::logicalName).toList();
        if (!supplements.equals(List.of("migration_supplement")) || !TenantTableDefinitionSources.MIGRATION_SUPPLEMENT_SHA256
                .equals(versions.get(TenantTableDefinitionSources.MIGRATION_SUPPLEMENT_VERSION))) throw invalid();
        var assetLabels = tables.stream().filter(table -> TenantTableDefinitionSources.ASSET_LABEL_SOURCE.equals(table.definitionFile()))
            .map(TenantTableGroupProvisioner.FixedEnterpriseTableDescriptor::logicalName).toList();
        if (!assetLabels.equals(List.of("asset_label_record")) || !TenantTableDefinitionSources.ASSET_LABEL_SHA256
                .equals(versions.get(TenantTableDefinitionSources.ASSET_LABEL_VERSION))) throw invalid();
        var ruleMappings = tables.stream().filter(table -> TenantTableDefinitionSources.RULE_MAPPING_SOURCE.equals(table.definitionFile()))
            .map(TenantTableGroupProvisioner.FixedEnterpriseTableDescriptor::logicalName).sorted().toList();
        if (!ruleMappings.equals(List.of("accounting_mapping_version", "accounting_rule_version"))
                || !TenantTableDefinitionSources.RULE_MAPPING_SHA256.equals(versions.get(TenantTableDefinitionSources.RULE_MAPPING_VERSION))) throw invalid();
        var feedback = tables.stream().filter(table -> TenantTableDefinitionSources.FEEDBACK_SOURCE.equals(table.definitionFile()))
            .map(TenantTableGroupProvisioner.FixedEnterpriseTableDescriptor::logicalName).toList();
        if (!feedback.equals(List.of("feedback"))
                || !TenantTableDefinitionSources.FEEDBACK_SHA256.equals(versions.get(TenantTableDefinitionSources.FEEDBACK_VERSION))) throw invalid();
        var externalSystemTables = tables.stream().filter(table -> TenantTableDefinitionSources.EXTERNAL_SYSTEM_SOURCE.equals(table.definitionFile()))
            .map(TenantTableGroupProvisioner.FixedEnterpriseTableDescriptor::logicalName).sorted().toList();
        if (!externalSystemTables.equals(List.of("external_credential", "external_system", "external_type_version"))
                || !TenantTableDefinitionSources.EXTERNAL_SYSTEM_SHA256.equals(versions.get(TenantTableDefinitionSources.EXTERNAL_SYSTEM_VERSION))) throw invalid();
        var generationTables = tables.stream().filter(table -> TenantTableDefinitionSources.ACCOUNTING_GENERATION_SOURCE.equals(table.definitionFile()))
            .map(TenantTableGroupProvisioner.FixedEnterpriseTableDescriptor::logicalName).sorted().toList();
        if (!generationTables.equals(List.of("accounting_event_generation", "accounting_generation_item"))
                || !TenantTableDefinitionSources.ACCOUNTING_GENERATION_SHA256.equals(
                    versions.get(TenantTableDefinitionSources.ACCOUNTING_GENERATION_VERSION))) throw invalid();
        var importTables = tables.stream().filter(table -> importSource.equals(table.definitionFile())).toList();
        if (importTables.size() != 1 || !"business_import_batch".equals(importTables.getFirst().logicalName())
                || !sourceCatalog.sourceSha256(importSource).equals(versions.get(Path.of(importSource).getFileName().toString()))) throw invalid();
        for (String master : List.of("fund_account", "settlement_method")) {
            var matches = tables.stream().filter(table -> master.equals(table.logicalName())).toList();
            String template = "fund_account".equals(master) ? TenantTableDefinitionSources.BANK_ACCOUNT_PROTECTED_TEMPLATE
                : "sql/templates/p4_tenant_tables_template.sql";
            if (matches.size() != 1 || !template.equals(matches.getFirst().definitionFile())
                    || matches.getFirst().columns().stream().noneMatch(column -> "revision".equals(column.name())
                        && "BIGINT".equals(column.type()) && column.definition().startsWith("revision BIGINT NOT NULL DEFAULT 1 COMMENT '"))) throw invalid();
        }
        var account = tables.stream().filter(table -> "fund_account".equals(table.logicalName())).findFirst().orElseThrow(TenantSchemaVersionSource::invalid);
        requireColumn(account, "bank_account_no", "VARBINARY",
            "bank_account_no VARBINARY(512) NULL COMMENT '银行账号认证密文，现金账户为空'");
        requireColumn(account, "bank_account_identity", "BINARY",
            "bank_account_identity BINARY(32) NULL COMMENT '银行账号同企查重值，现金账户为空'");
        String bankUpdate = TenantTableDefinitionSources.BANK_ACCOUNT_PROTECTION;
        if (versions.putIfAbsent(Path.of(bankUpdate).getFileName().toString(),
            sourceCatalog.sourceSha256(bankUpdate)) != null) throw invalid();
        var auxiliaryValues = tables.stream().filter(table -> "auxiliary_value".equals(table.logicalName())).toList();
        if (auxiliaryValues.size() != 1) throw invalid();
        var value = auxiliaryValues.getFirst();
        if (!TenantTableDefinitionSources.AUXILIARY_VALUE_NAME_KEYS_TEMPLATE.equals(value.definitionFile())
            || !value.keys().equals(List.of("PRIMARY KEY (value_id)", "UNIQUE KEY uk_dim_value_code (dim_code, value_code)",
                 "KEY idx_parent_group (parent_group_id)", "KEY idx_dim_value_n1 (dim_code, value_name_n1_key(128))",
                 "KEY idx_project_parent_value (project_parent_value_id)"))) throw invalid();
        requireColumn(value, "value_code", "VARBINARY", "value_code VARBINARY(256) NOT NULL COMMENT '同维度内唯一的稳定值编码，按完整 UTF-8 字节保存'");
        requireColumn(value, "value_name", "LONGTEXT", "value_name LONGTEXT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '维度值完整显示名称原文'");
        requireColumn(value, "value_name_n1_key", "LONGBLOB", "value_name_n1_key LONGBLOB NOT NULL COMMENT '名称 N1 比较键的完整 UTF-8 字节'");
        requireColumn(value, "value_name_n1_version", "VARCHAR", "value_name_n1_version VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '名称比较算法版本'");
        requireColumn(value, "project_parent_value_id", "BIGINT",
            "project_parent_value_id BIGINT NULL DEFAULT NULL COMMENT '同企业上级项目值ID，根项目或非项目值为空'");
        String auxiliaryValueUpdate = TenantTableDefinitionSources.AUXILIARY_VALUE_NAME_KEYS;
        if (versions.putIfAbsent(Path.of(auxiliaryValueUpdate).getFileName().toString(),
            sourceCatalog.sourceSha256(auxiliaryValueUpdate)) != null) throw invalid();
        String projectParentUpdate = TenantTableDefinitionSources.AUXILIARY_PROJECT_PARENT;
        if (versions.putIfAbsent(Path.of(projectParentUpdate).getFileName().toString(),
            sourceCatalog.sourceSha256(projectParentUpdate)) != null) throw invalid();
        var rule = tables.stream().filter(table -> "auxiliary_rule".equals(table.logicalName())).findFirst()
            .orElseThrow(TenantSchemaVersionSource::invalid);
        if (!TenantTableDefinitionSources.AUXILIARY_RULE_TEMPLATE.equals(rule.definitionFile())
            || !rule.keys().equals(List.of("PRIMARY KEY (rule_id)", "KEY idx_version_status (version_code, status)",
                "KEY idx_rule_name_n1 (rule_name_n1_key(128))"))) throw invalid();
        requireColumn(rule, "rule_name", "LONGTEXT", "rule_name LONGTEXT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '规则完整显示名称原文'");
        requireColumn(rule, "rule_definition_json", "JSON", "rule_definition_json JSON NULL COMMENT '已核规则范围和逐维度要求，旧定义未知时为空'");
        requireColumn(rule, "rule_name_n1_key", "LONGBLOB", "rule_name_n1_key LONGBLOB NOT NULL COMMENT '规则名称 N1 比较键的完整 UTF-8 字节'");
        requireColumn(rule, "rule_name_n1_version", "VARCHAR", "rule_name_n1_version VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '名称比较算法版本'");
        requireColumn(rule, "subject_scope", "VARCHAR", "subject_scope VARCHAR(512) NULL COMMENT '规则适用的科目范围原值'");
        requireColumn(rule, "dim_types_json", "JSON", "dim_types_json JSON NULL COMMENT '规则要求的维度类型编码数组'");
        requireColumn(rule, "required_code", "VARCHAR", "required_code VARCHAR(32) NULL COMMENT '必填或选填等稳定要求代码'");
        requireColumn(rule, "allow_multi", "TINYINT", "allow_multi TINYINT(1) NULL COMMENT '同一科目是否允许多值'");
        String ruleUpdate = TenantTableDefinitionSources.AUXILIARY_RULE_DEFINITION;
        if (versions.putIfAbsent(Path.of(ruleUpdate).getFileName().toString(),
            sourceCatalog.sourceSha256(ruleUpdate)) != null) throw invalid();
        String printSource = TenantTableDefinitionSources.PRINT_VERSIONS;
        var printHistory = tables.stream().filter(table -> printSource.equals(table.definitionFile())).toList();
        var printTemplates = tables.stream().filter(table -> "print_template".equals(table.logicalName())).toList();
        var printColumns = List.of("revision","current_version_id","source_domain","source_template_id","source_version_id");
        if (printHistory.size() != 1 || !"print_template_version".equals(printHistory.getFirst().logicalName())
                || !sourceCatalog.sourceSha256(printSource).equals(versions.get(Path.of(printSource).getFileName().toString()))
                || printTemplates.size() != 1 || !"sql/templates/print_template_v1.sql".equals(printTemplates.getFirst().definitionFile())
                || !printTemplates.getFirst().columns().stream().map(TenantTableGroupProvisioner.FixedColumnDescriptor::name)
                    .filter(printColumns::contains).toList().equals(printColumns)) throw invalid();
        if (!TenantTableDefinitionSources.ASSET_BASIS_SHA256.equals(sourceCatalog.sourceSha256(TenantTableDefinitionSources.ASSET_BASIS_SOURCE))
            || versions.putIfAbsent(TenantTableDefinitionSources.ASSET_BASIS_VERSION, TenantTableDefinitionSources.ASSET_BASIS_SHA256) != null) throw invalid();
        if (!TenantTableDefinitionSources.ASSET_CREATOR_SHA256.equals(sourceCatalog.sourceSha256(TenantTableDefinitionSources.ASSET_CREATOR_SOURCE))
            || versions.putIfAbsent(TenantTableDefinitionSources.ASSET_CREATOR_VERSION, TenantTableDefinitionSources.ASSET_CREATOR_SHA256) != null) throw invalid();
        if (!TenantTableDefinitionSources.FIRST_MIGRATION_SHA256.equals(sourceCatalog.sourceSha256(TenantTableDefinitionSources.FIRST_MIGRATION_SOURCE))
            || versions.putIfAbsent(TenantTableDefinitionSources.FIRST_MIGRATION_VERSION, TenantTableDefinitionSources.FIRST_MIGRATION_SHA256) != null) throw invalid();
        if (!TenantTableDefinitionSources.VOUCHER_FILES_GROUPS_SHA256.equals(sourceCatalog.sourceSha256(TenantTableDefinitionSources.VOUCHER_FILES_GROUPS_SOURCE))
            || versions.putIfAbsent(TenantTableDefinitionSources.VOUCHER_FILES_GROUPS_VERSION, TenantTableDefinitionSources.VOUCHER_FILES_GROUPS_SHA256) != null) throw invalid();
        if (!TenantPeriodObligationSchema.SHA256.equals(sourceCatalog.sourceSha256(TenantPeriodObligationSchema.SOURCE))
            || versions.putIfAbsent(TenantPeriodObligationSchema.VERSION, TenantPeriodObligationSchema.SHA256) != null) throw invalid();
        if (versions.isEmpty() || !catalogSha256.equals(owner.currentCatalogSha256())) throw invalid();
        return new Declaration(versionTable.physicalName(), Collections.unmodifiableMap(versions));
    }

    private static void requireColumn(TenantTableGroupProvisioner.FixedEnterpriseTableDescriptor table,
        String name, String type, String definition) {
        var columns = table.columns().stream().filter(column -> name.equals(column.name())).toList();
        if (columns.size() != 1 || !type.equals(columns.getFirst().type()) || !definition.equals(columns.getFirst().definition())) throw invalid();
    }

    private static TenantLifecycleFenceException invalid() {
        return new TenantLifecycleFenceException("企业版本表或模板来源未在当前目录中准确声明");
    }
}
