function Test-TenantDefinitionSourcePath {
    param([AllowNull()][string]$Path)
    if ($Path -cmatch '^sql/migrations/tenant-table-groups/(?<file>[^/]+)$') {
        return $Matches.file -cin @(
            'V1_1_0__role_field_permission.sql',
            'V1_1_1__initialization_component.sql',
            'V1_1_2__wecom_configuration.sql',
            'V1_1_3__audit_event_source_identity.sql',
            'V1_1_4__audit_event_schema_version.sql',
            'V1_1_5__audit_archive.sql',
            'V1_1_6__notice_reliable_delivery.sql',
            'V1_1_7__voucher_creator_identity.sql',
            'V1_1_8__wecom_source_identity_epoch.sql',
            'V1_1_9__period_close_command.sql',
            'V1_1_10__role_revision.sql',
            'V1_1_11__notice_channel_preference.sql',
            'V1_1_12__wecom_binding_review.sql',
            'V1_1_13__wecom_first_verification_budget.sql',
            'V1_1_14__subject_identity.sql',
            'V1_1_15__voucher_entry_combination.sql',
            'V1_1_16__initial_balance_direction.sql',
            'V1_1_17__initial_balance_combination.sql',
            'V1_1_18__voucher_correction.sql',
            'V1_1_19__voucher_ever_posted.sql',
            'V1_1_20__business_number_reservation.sql',
            'V1_1_21__voucher_formal_sequence.sql',
            'V1_1_22__user_export.sql',
            'V1_1_23__member_revision.sql',
            'V1_1_24__role_remark.sql',
            'V1_1_25__print_template_versions.sql',
            'V1_1_26__fund_master_request.sql',
            'V1_1_27__fund_bank_account_protection.sql',
            'V1_1_28__business_import_batch.sql',
            'V1_1_29__subject_version_lifecycle.sql',
            'V1_1_30__auxiliary_value_name_keys.sql',
            'V1_1_31__auxiliary_project_parent.sql',
            'V1_1_32__subject_version_code_retired.sql',
            'V1_1_33__auxiliary_rule_definition.sql',
            'V1_1_34__period_obligation.sql',
            'V1_1_35__voucher_draft_revision.sql',
            'V1_1_36__voucher_attached_document_count.sql',
            'V1_1_37__asset_card_basis.sql',
            'V1_1_38__first_migration_header.sql',
            'V1_1_39__voucher_attachments_and_import_groups.sql',
            'V1_1_40__migration_supplement.sql',
            'V1_1_41__asset_label_record.sql',
            'V1_1_42__accounting_rule_and_mapping_versions.sql',
            'V1_1_43__tenant_feedback.sql',
            'V1_1_44__external_system_credential_type_version.sql',
            'V1_1_45__asset_card_creator.sql',
            'V1_1_46__accounting_event_generation.sql',
            'V1_1_47__external_document_acceptance.sql',
            'V1_1_48__external_obligation_revision.sql',
            'V1_1_49__org_department.sql',
            'V1_1_50__org_department_aux_mapping.sql',
            'V1_1_51__auxiliary_value_sibling_order.sql',
            'V1_1_52__wecom_sync_job.sql'
        )
    }
    return $Path -cmatch '^sql/(?:templates/[a-z0-9_]+|migrations/tenant-directory/V[0-9]+(?:_[0-9]+)*__[a-z0-9_]+)[.]sql$'
}

function Test-TenantDefinitionTableSource {
    param([string]$Path, [string]$Name, [string]$Ownership)
    if (-not (Test-TenantDefinitionSourcePath $Path) -or
        $Path -ceq 'sql/migrations/tenant-directory/V1_33_0__platform_login_lock_revision.sql') { return $false }
    if ($Path -ceq 'sql/templates/fund_account_bank_protection_v1.sql') {
        return $Ownership -ceq 'enterprise' -and $Name -ceq 'fund_account'
    }
    if ($Path -ceq 'sql/templates/auxiliary_rule_definition_v1.sql') {
        return $Ownership -ceq 'enterprise' -and $Name -ceq 'auxiliary_rule'
    }
    if ($Path -ceq 'sql/templates/auxiliary_value_name_keys_v1.sql') {
        return $Ownership -ceq 'enterprise' -and $Name -ceq 'auxiliary_value'
    }
    if ($Path -cmatch '^sql/migrations/tenant-table-groups/(?<file>[^/]+)$') {
        if ($Ownership -cne 'enterprise') { return $false }
        switch -CaseSensitive ($Matches.file) {
            'V1_1_0__role_field_permission.sql' { return $Name -cin @('role_field_permission') }
            'V1_1_1__initialization_component.sql' { return $Name -cin @('initialization_component') }
            'V1_1_2__wecom_configuration.sql' { return $Name -cin @('wecom_config') }
            'V1_1_3__audit_event_source_identity.sql' { return $Name -cin @('audit_identity_guard') }
            'V1_1_5__audit_archive.sql' { return $Name -cin @('audit_archive_batch', 'audit_archive_object', 'audit_archive_index', 'audit_archive_pin') }
            'V1_1_6__notice_reliable_delivery.sql' { return $Name -cin @('notice_event_intent', 'notice_recipient_receipt', 'notice_channel_task', 'notice_delivery_attempt') }
            'V1_1_9__period_close_command.sql' { return $Name -cin @('accounting_period_close_command') }
            'V1_1_11__notice_channel_preference.sql' { return $Name -cin @('notice_channel_preference') }
            'V1_1_12__wecom_binding_review.sql' { return $Name -cin @('wecom_binding_review') }
            'V1_1_13__wecom_first_verification_budget.sql' { return $Name -cin @('wecom_first_verification_budget') }
            'V1_1_15__voucher_entry_combination.sql' { return $Name -cin @('voucher_entry_combination', 'voucher_entry_combination_value') }
            'V1_1_17__initial_balance_combination.sql' { return $Name -cin @('initial_balance_combo', 'initial_balance_combo_value') }
            'V1_1_18__voucher_correction.sql' { return $Name -cin @('voucher_correction', 'voucher_correction_range') }
            'V1_1_20__business_number_reservation.sql' { return $Name -ceq 'business_number_reservation' }
            'V1_1_26__fund_master_request.sql' { return $Name -ceq 'fund_master_request' }
            'V1_1_28__business_import_batch.sql' { return $Name -ceq 'business_import_batch' }
            'V1_1_40__migration_supplement.sql' { return $Name -ceq 'migration_supplement' }
            'V1_1_41__asset_label_record.sql' { return $Name -ceq 'asset_label_record' }
            'V1_1_42__accounting_rule_and_mapping_versions.sql' { return $Name -cin @('accounting_rule_version', 'accounting_mapping_version') }
            'V1_1_43__tenant_feedback.sql' { return $Name -ceq 'feedback' }
            'V1_1_44__external_system_credential_type_version.sql' { return $Name -cin @('external_system','external_credential','external_type_version') }
            'V1_1_46__accounting_event_generation.sql' { return $Name -cin @('accounting_event_generation', 'accounting_generation_item') }
            'V1_1_47__external_document_acceptance.sql' { return $Name -cin @('external_document', 'external_request', 'external_version', 'external_processing') }
            'V1_1_49__org_department.sql' { return $Name -ceq 'org_department' }
            'V1_1_50__org_department_aux_mapping.sql' { return $Name -ceq 'org_department_aux_mapping' }
            'V1_1_52__wecom_sync_job.sql' { return $Name -ceq 'wecom_sync_job' }
            'V1_1_25__print_template_versions.sql' { return $Name -ceq 'print_template_version' }
            'V1_1_22__user_export.sql' { return $Name -ceq 'user_export' }
            default { return $false }
        }
    }
    if ($Path -ceq 'sql/migrations/tenant-directory/V1_35_0__platform_print_template_versions.sql') {
        return $Ownership -ceq 'public' -and $Name -ceq 'platform_system_print_template_version'
    }
    if ($Path -ceq 'sql/migrations/tenant-directory/V1_34_0__system_auxiliary_type_preset_version.sql') {
        return $Ownership -ceq 'public' -and $Name -ceq 'system_auxiliary_type_preset_version'
    }
    if ($Path -ceq 'sql/migrations/tenant-directory/V1_36_0__shared_auxiliary_preset_records.sql') { return $false }
    return ($Path -cne 'sql/migrations/tenant-directory/V1_15_0__identity_qualification.sql' -or
            ($Name -cin @('identity_qualification_anchor', 'identity_qualification_target') -and $Ownership -ceq 'public')) -and
        ($Path -cne 'sql/migrations/tenant-directory/V1_16_0__wecom_login_session.sql' -or
            ($Name -ceq 'wecom_login_session' -and $Ownership -ceq 'public')) -and
        ($Path -cne 'sql/migrations/tenant-directory/V1_17_0__platform_audit_source_identity.sql' -or
            ($Name -ceq 'platform_audit_identity_guard' -and $Ownership -ceq 'public')) -and
        ($Path -cne 'sql/migrations/tenant-directory/V1_18_0__platform_business_audit_event.sql' -or
            ($Name -ceq 'platform_business_audit_event' -and $Ownership -ceq 'public')) -and
        ($Path -cne 'sql/migrations/tenant-directory/V1_19_0__platform_audit_archive.sql' -or
            ($Name -cin @('platform_audit_archive_batch', 'platform_audit_archive_object', 'platform_audit_archive_index', 'platform_audit_archive_pin') -and $Ownership -ceq 'public'))
}

function Read-TenantAdditiveMigration {
    param([string]$ProjectRoot, [hashtable]$Sources, [string]$Source, [string]$Sha, [string[]]$Tables)
    $path = Join-Path $ProjectRoot $Source
    if ($Sources[$Source] -cne $Sha -or (Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash -cne $Sha) {
        throw '企业表结构增量来源摘要不一致。'
    }
    $sql = (Get-Content -LiteralPath $path -Encoding UTF8 | Where-Object { $_ -notmatch '^\s*--' }) -join "`n"
    $alter = @($sql -split ';' | ForEach-Object { $_.Trim() } | Where-Object { $_ })
    if ($alter.Count -ne $Tables.Count) { throw '企业表结构增量语句数量不一致。' }
    return $alter
}

function Join-TenantAdditiveCreate {
    param([string]$CreateSql, [string]$AlterSql, [object]$Table)

    $lines = $AlterSql -split '\r?\n'
    if ($lines[0] -cne ('ALTER TABLE `${tenant_code}_' + $Table.name + '`')) { throw '企业表结构增量目标与目录不一致。' }
    $columns = [Collections.Generic.List[string]]::new()
    $keys = [Collections.Generic.List[string]]::new()
    foreach ($line in ($lines | Select-Object -Skip 1)) {
        $operation = $line.Trim().TrimEnd(',')
        if ($operation.StartsWith('ADD COLUMN ', [StringComparison]::Ordinal)) { $columns.Add($operation.Substring(11)) }
        elseif ($operation.StartsWith('ADD KEY ', [StringComparison]::Ordinal) -or
            $operation.StartsWith('ADD UNIQUE KEY ', [StringComparison]::Ordinal)) { $keys.Add($operation.Substring(4)) }
        else { throw '企业表结构增量包含未登记的语句。' }
    }
    $declaredColumns = @($Table.columns | ForEach-Object definition | Select-Object -Last $columns.Count)
    $declaredKeys = @(if ($keys.Count -gt 0) { $Table.keys | Select-Object -Last $keys.Count })
    if (($columns -join "`n") -cne ($declaredColumns -join "`n") -or ($keys -join "`n") -cne ($declaredKeys -join "`n")) {
        throw '企业表结构增量的字段或索引与目录不一致。'
    }
    $end = [regex]::Match($CreateSql, '\n\)(?=\s+ENGINE=InnoDB\b)')
    $firstKey = [regex]::Match($CreateSql, '\n    (?:PRIMARY KEY|UNIQUE KEY|KEY) ')
    $primary = $firstKey.Index
    if (-not $end.Success -or -not $firstKey.Success -or $primary -le 0 -or $primary -ge $end.Index) { throw '企业表结构增量的基础新建模板不完整。' }
    $extraKeys = if ($keys.Count -gt 0) { ",`n    " + ($keys -join ",`n    ") } else { '' }
    return $CreateSql.Substring(0, $primary) + "`n    " + ($columns -join ",`n    ") + ',' +
        $CreateSql.Substring($primary, $end.Index - $primary) + $extraKeys + $CreateSql.Substring($end.Index)
}

function Get-TenantTableCatalog {
    param([Parameter(Mandatory = $true)][string]$ProjectRoot)
    $path = Join-Path $ProjectRoot 'sql\tenant-table-catalog.json'
    try { $catalog = Get-Content -LiteralPath $path -Raw -Encoding UTF8 -ErrorAction Stop | ConvertFrom-Json -ErrorAction Stop }
    catch { throw '目标表目录缺失或格式无效，不能核对公共表名。' }
    if ($catalog.format_version -ne 1 -or $null -eq $catalog.tables) { throw '目标表目录版本或表定义无效。' }
    if (@($catalog.definition_inputs).Count -eq 0) { throw '目标表目录缺少定义来源。' }
    $sources = @{}
    foreach ($input in $catalog.definition_inputs) {
        if (-not (Test-TenantDefinitionSourcePath $input.path) -or
            $input.sha256 -cnotmatch '^[A-F0-9]{64}$' -or $sources.ContainsKey($input.path)) { throw '目标表定义来源路径或摘要无效。' }
        try { $hash = (Get-FileHash -LiteralPath (Join-Path $ProjectRoot $input.path) -Algorithm SHA256 -ErrorAction Stop).Hash }
        catch { throw '目标表定义来源缺失。' }
        if ($hash -cne $input.sha256) { throw '目标表定义来源摘要不一致。' }
        $sources[$input.path] = $hash
    }
    $periodSource = 'sql/migrations/tenant-table-groups/V1_1_34__period_obligation.sql'
    $periodTables = @('accounting_period', 'accounting_period_rule', 'accounting_period_close_command', 'tenant_config')
    $periodSha = '5E37FA2BF714444EF7505F3260A705642E4295E1EFFB80BC792D3D5BF7401D88'
    $periodAlter = @(Read-TenantAdditiveMigration $ProjectRoot $sources $periodSource $periodSha $periodTables)
    $assetSource = 'sql/migrations/tenant-table-groups/V1_1_37__asset_card_basis.sql'
    $assetTables = @('fixed_asset', 'fixed_asset_dimension')
    $assetAlter = @(Read-TenantAdditiveMigration $ProjectRoot $sources $assetSource 'D245DED71E198998ABB6678CAF846D316CA9667C845A1949EAC77EA60C5EDF60' $assetTables)
    $assetCreatorSource = 'sql/migrations/tenant-table-groups/V1_1_45__asset_card_creator.sql'
    $assetCreatorAlter = @(Read-TenantAdditiveMigration $ProjectRoot $sources $assetCreatorSource '4DDDA423D99FA6DA0B498683ABEC822F1E55155A10C3C73F4701132264367FC8' @('fixed_asset'))
    $firstMigrationSource = 'sql/migrations/tenant-table-groups/V1_1_38__first_migration_header.sql'
    $firstMigrationTable = 'initial_balance_year_state'
    $firstMigrationAlter = @(Read-TenantAdditiveMigration $ProjectRoot $sources $firstMigrationSource '344843AB2D6B6A1AC537034D9DAC629C98747123A87F569E4E1EEA4F640BE661' @($firstMigrationTable))
    $voucherFilesGroupsSource = 'sql/migrations/tenant-table-groups/V1_1_39__voucher_attachments_and_import_groups.sql'
    $voucherFilesGroupsTables = @('business_number_reservation', 'business_import_batch')
    $voucherFilesGroupsAlter = @(Read-TenantAdditiveMigration $ProjectRoot $sources $voucherFilesGroupsSource 'C3A840B7B073F0DB9F17132B07483035E18A01CD411440B8B0E54DF77CA8626D' $voucherFilesGroupsTables)
    $externalAcceptanceSource = 'sql/migrations/tenant-table-groups/V1_1_47__external_document_acceptance.sql'
    $externalObligationSource = 'sql/migrations/tenant-table-groups/V1_1_48__external_obligation_revision.sql'
    $organizationSource = 'sql/migrations/tenant-table-groups/V1_1_49__org_department.sql'
    $organizationMappingSource = 'sql/migrations/tenant-table-groups/V1_1_50__org_department_aux_mapping.sql'
    $hasExternalAcceptance = $sources.ContainsKey($externalAcceptanceSource)
    if ($hasExternalAcceptance -and $sources[$externalAcceptanceSource] -cne '259CAE273A13D9A1CE39AA2684E867D5CDDFD208A19D9F22C305F6AB5875F7F3') {
        throw '外部受理结构迁移摘要不一致。'
    }
    $externalObligationAlter = @(if ($sources.ContainsKey($externalObligationSource)) {
        if (-not $hasExternalAcceptance) { throw '外部义务修订迁移缺少外部受理前版。' }
        Read-TenantAdditiveMigration $ProjectRoot $sources $externalObligationSource '1F7B76EDF0F9C5FCF0F55ABB5BE95A92954307A6D2FC64A7968684E3D6A11773' @('tenant_config')
    })
    $organizationAlter = @(if ($sources.ContainsKey($organizationSource)) {
        # 1.1.49是一张组织表和一条员工增量，新装只把第二条合入员工建表。
        $steps = @(Read-TenantAdditiveMigration $ProjectRoot $sources $organizationSource 'A64C147A1F602F7BB6F6300CB84AF16741C90E1989ED87EEC54B287019ED557B' @('org_department', 'employee'))
        if ($externalObligationAlter.Count -ne 1 -or -not $steps[0].StartsWith('CREATE TABLE `${tenant_code}_org_department` (', [StringComparison]::Ordinal)) {
            throw '组织结构迁移缺少前版或实际组织表。'
        }
        $steps[1]
    })
    $hasOrganizationMapping = $sources.ContainsKey($organizationMappingSource)
    if ($hasOrganizationMapping -and ($organizationAlter.Count -ne 1 -or
        $sources[$organizationMappingSource] -cne '7AC860E62C700692DE2ED8429831379FDB0F68951F54A9E1741EC04F31977FE4')) {
        throw '组织辅助映射缺少同版组织表、员工归属或迁移来源。'
    }
    $auxiliarySiblingOrderSource = 'sql/migrations/tenant-table-groups/V1_1_51__auxiliary_value_sibling_order.sql'
    $auxiliarySiblingOrderAlter = @(if ($sources.ContainsKey($auxiliarySiblingOrderSource)) {
        if (-not $hasOrganizationMapping) { throw '辅助值同级顺序迁移缺少前版。' }
        Read-TenantAdditiveMigration $ProjectRoot $sources $auxiliarySiblingOrderSource '9560918C954C7AB91DCA330115E3B745BE6FEA54D52787FAF134789C9C8A795C' @('auxiliary_value')
    })
    $wecomSyncJobSource = 'sql/migrations/tenant-table-groups/V1_1_52__wecom_sync_job.sql'
    $hasWecomSyncJob = $sources.ContainsKey($wecomSyncJobSource)
    if ($hasWecomSyncJob -and ($auxiliarySiblingOrderAlter.Count -ne 1 -or
        $sources[$wecomSyncJobSource] -cne '9B5DF6D68ABAAEB91EF2F2D198FE48ECA8C3185CD91C6EC472E7449B0DD25AE1')) {
        throw '企微同步任务表缺少同版前序或固定定义来源。'
    }
    foreach ($table in $catalog.tables) {
        if (-not (Test-TenantDefinitionTableSource $table.definition_file $table.name $table.ownership)) { throw '具名企业扩展表的归属或逻辑名无效。' }
        if (-not $sources.ContainsKey($table.definition_file) -or $table.definition_sha256 -cne $sources[$table.definition_file]) {
            throw '目标表与其定义来源不一致。'
        }
        $ruleUpdates = @($table.definition_updates | Where-Object path -CEQ 'sql/migrations/tenant-table-groups/V1_1_33__auxiliary_rule_definition.sql')
        $isRule = $table.ownership -ceq 'enterprise' -and $table.name -ceq 'auxiliary_rule'
        if (($table.definition_file -ceq 'sql/templates/auxiliary_rule_definition_v1.sql') -ne $isRule -or $ruleUpdates.Count -ne [int]$isRule) {
            throw '辅助规则的新建模板与升级声明不匹配。'
        }
        $nameKeyUpdates = @($table.definition_updates | Where-Object path -CEQ 'sql/migrations/tenant-table-groups/V1_1_30__auxiliary_value_name_keys.sql')
        $projectParentUpdates = @($table.definition_updates | Where-Object path -CEQ 'sql/migrations/tenant-table-groups/V1_1_31__auxiliary_project_parent.sql')
        $codeRetiredUpdates = @($table.definition_updates | Where-Object path -CEQ 'sql/migrations/tenant-table-groups/V1_1_32__subject_version_code_retired.sql')
        $periodUpdates = @($table.definition_updates | Where-Object path -CEQ $periodSource)
        $assetUpdates = @($table.definition_updates | Where-Object path -CEQ $assetSource)
        $assetCreatorUpdates = @($table.definition_updates | Where-Object path -CEQ $assetCreatorSource)
        if ($assetCreatorUpdates.Count -ne [int]($table.ownership -ceq 'enterprise' -and $table.name -ceq 'fixed_asset')) {
            throw '资产卡片创建人的新装定义与升级声明不匹配。'
        }
        $firstMigrationUpdates = @($table.definition_updates | Where-Object path -CEQ $firstMigrationSource)
        $voucherFilesGroupsUpdates = @($table.definition_updates | Where-Object path -CEQ $voucherFilesGroupsSource)
        if ($voucherFilesGroupsUpdates.Count -ne [int]($table.ownership -ceq 'enterprise' -and $table.name -cin $voucherFilesGroupsTables)) {
            throw '凭证附件与导入组的新建模板和升级声明不匹配。'
        }
        if ($firstMigrationUpdates.Count -ne [int]($table.ownership -ceq 'enterprise' -and $table.name -ceq $firstMigrationTable)) {
            throw '首次迁移主档的新建模板与升级声明不匹配。'
        }
        if ($assetUpdates.Count -ne [int]($table.ownership -ceq 'enterprise' -and $table.name -cin $assetTables)) {
            throw '资产卡片的新建模板与升级声明不匹配。'
        }
        $draftUpdates = @($table.definition_updates | Where-Object path -CEQ 'sql/migrations/tenant-table-groups/V1_1_35__voucher_draft_revision.sql')
        $attachedDocumentUpdates = @($table.definition_updates | Where-Object path -CEQ 'sql/migrations/tenant-table-groups/V1_1_36__voucher_attached_document_count.sql')
        $expectedVoucherUpdates = [int]($table.ownership -ceq 'enterprise' -and $table.name -ceq 'voucher')
        if ($draftUpdates.Count -ne $expectedVoucherUpdates -or $attachedDocumentUpdates.Count -ne $expectedVoucherUpdates) {
            throw '凭证主档的新建模板与升级声明不匹配。'
        }
        if ($periodUpdates.Count -ne [int]($table.ownership -ceq 'enterprise' -and $table.name -cin $periodTables)) {
            throw '期间义务的新建模板与升级声明不匹配。'
        }
        if ($codeRetiredUpdates.Count -ne [int]($table.name -ceq 'accounting_subject_version' -and $table.ownership -ceq 'enterprise')) {
            throw '科目版本占码的新建模板与升级声明不匹配。'
        }
        if ($nameKeyUpdates.Count -ne [int]($table.definition_file -ceq 'sql/templates/auxiliary_value_name_keys_v1.sql')) {
            throw '辅助值名称键的新建模板与升级声明不匹配。'
        }
        if ($projectParentUpdates.Count -ne [int]($table.definition_file -ceq 'sql/templates/auxiliary_value_name_keys_v1.sql')) {
            throw '项目父值的新建模板与升级声明不匹配。'
        }
        foreach ($update in $table.definition_updates) {
            if (-not $sources.ContainsKey($update.path) -or $update.sha256 -cne $sources[$update.path]) { throw '目标表升级来源不一致。' }
            if ($update.path -ceq 'sql/migrations/tenant-table-groups/V1_1_28__business_import_batch.sql') { throw '导入批次迁移只新增企业批次表。' }
            if ($update.path -ceq 'sql/migrations/tenant-table-groups/V1_1_40__migration_supplement.sql') { throw '迁移用途累计仅新增企业明细表。' }
            if ($update.path -ceq 'sql/migrations/tenant-table-groups/V1_1_41__asset_label_record.sql') { throw '资产标签版本仅新增企业标签记录表。' }
            if ($update.path -ceq 'sql/migrations/tenant-table-groups/V1_1_42__accounting_rule_and_mapping_versions.sql') { throw '统一制证规则与映射版本仅新增两张企业表。' }
            if ($update.path -ceq 'sql/migrations/tenant-table-groups/V1_1_43__tenant_feedback.sql') { throw '反馈版本仅新增企业反馈表。' }
            if ($update.path -ceq 'sql/migrations/tenant-table-groups/V1_1_44__external_system_credential_type_version.sql') { throw '外部系统版本仅新增三张企业表。' }
            if ($update.path -ceq 'sql/migrations/tenant-table-groups/V1_1_46__accounting_event_generation.sql') { throw '生成链版本仅新增两张企业表。' }
            if ($update.path -ceq $organizationMappingSource -or $update.path -ceq $externalAcceptanceSource -or
                ($update.path -ceq $organizationSource -and ($table.ownership -cne 'enterprise' -or $table.name -cne 'employee')) -or
                ($update.path -ceq $externalObligationSource -and ($table.ownership -cne 'enterprise' -or $table.name -cne 'tenant_config')) -or
                ($update.path -ceq $auxiliarySiblingOrderSource -and ($table.ownership -cne 'enterprise' -or $table.name -cne 'auxiliary_value'))) {
                throw '组织或外部义务迁移的增量表归属无效。'
            }
            if ($update.path -ceq 'sql/templates/auxiliary_rule_definition_v1.sql') { throw '辅助规则新建模板不能用作升级来源。' }
            if ($update.path -ceq 'sql/templates/auxiliary_value_name_keys_v1.sql' -or
                ($update.path -ceq 'sql/migrations/tenant-table-groups/V1_1_30__auxiliary_value_name_keys.sql' -and
                 ($table.ownership -cne 'enterprise' -or $table.name -cne 'auxiliary_value'))) { throw '辅助值名称键的升级来源归属无效。' }
            if ($update.path -ceq 'sql/migrations/tenant-table-groups/V1_1_31__auxiliary_project_parent.sql' -and
                ($table.ownership -cne 'enterprise' -or $table.name -cne 'auxiliary_value')) { throw '项目父值的升级来源归属无效。' }
            if ($update.path -ceq 'sql/migrations/tenant-table-groups/V1_1_29__subject_version_lifecycle.sql' -and
                ($table.ownership -cne 'enterprise' -or $table.name -cne 'accounting_subject_version')) { throw '科目版本生命周期的升级来源归属无效。' }
            if ($update.path -ceq 'sql/templates/fund_account_bank_protection_v1.sql' -or
                ($update.path -ceq 'sql/migrations/tenant-table-groups/V1_1_27__fund_bank_account_protection.sql' -and
                 ($table.ownership -cne 'enterprise' -or $table.name -cne 'fund_account'))) { throw '银行账号保护的升级来源归属无效。' }
        }
    }
    $names = @($catalog.tables | Where-Object ownership -eq 'public' | ForEach-Object name)
    if ($names.Count -eq 0) { throw '公共表目录为空。' }
    $unique = [Collections.Generic.HashSet[string]]::new([StringComparer]::OrdinalIgnoreCase)
    foreach ($name in $names) {
        if ($name -cnotmatch '^[a-z][a-z0-9_]{0,63}$' -or -not $unique.Add($name)) { throw '公共表目录名称无效或重复。' }
    }
    $business = @($catalog.tables | Where-Object ownership -eq 'enterprise')
    if (@($business | Where-Object definition_file -CEQ $externalAcceptanceSource).Count -ne (4 * [int]$hasExternalAcceptance) -or
        @($business | Where-Object name -CEQ 'org_department').Count -ne $organizationAlter.Count -or
        @($business | Where-Object name -CEQ 'org_department_aux_mapping').Count -ne [int]$hasOrganizationMapping -or
        @($business | Where-Object definition_file -CEQ $wecomSyncJobSource).Count -ne [int]$hasWecomSyncJob -or
        @($business | Where-Object name -CEQ 'wecom_sync_job').Count -ne [int]$hasWecomSyncJob -or
        ($hasWecomSyncJob -and @($business | Where-Object name -CEQ 'wecom_config').Count -ne 1) -or
        @($business | Where-Object { $_.name -ceq 'employee' -and $organizationSource -cin @($_.definition_updates | ForEach-Object path) }).Count -ne $organizationAlter.Count -or
        @($business | Where-Object { $_.name -ceq 'tenant_config' -and $externalObligationSource -cin @($_.definition_updates | ForEach-Object path) }).Count -ne $externalObligationAlter.Count -or
        @($business | Where-Object { $_.name -ceq 'auxiliary_value' -and $auxiliarySiblingOrderSource -cin @($_.definition_updates | ForEach-Object path) }).Count -ne $auxiliarySiblingOrderAlter.Count) {
        throw '组织、外部义务或辅助值的目录增量与来源不一致。'
    }
    if ($business.Count -eq 0 -or @($catalog.tables).Count -ne ($names.Count + $business.Count)) { throw '表目录为空或归属无效。' }
    $groups = @($business | Group-Object definition_file)
    $actualFiles = @(Get-ChildItem -LiteralPath (Join-Path $ProjectRoot 'sql\templates') -Filter '*.sql' -File | ForEach-Object { 'sql/templates/' + $_.Name })
    if (@(Compare-Object -ReferenceObject @($groups.Name | Where-Object { $_ -cmatch '^sql/templates/[a-z0-9_]+[.]sql$' }) -DifferenceObject $actualFiles -CaseSensitive).Count -ne 0) {
        throw '企业模板文件与目录不一致，须先核对并更新目录。'
    }
    $statements = [Collections.Generic.List[object]]::new()
    $seen = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
    foreach ($group in $groups) {
        if ($group.Name -cnotmatch '^sql/(?:templates/|migrations/tenant-table-groups/)') { throw '企业模板目录路径无效。' }
        $file = Join-Path $ProjectRoot $group.Name
        $hash = (Get-FileHash -LiteralPath $file -Algorithm SHA256).Hash
        if (@($group.Group | Where-Object { $_.definition_sha256 -cne $hash }).Count -gt 0) { throw '企业模板与目录摘要不一致。' }
        $selected = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
        foreach ($table in $group.Group) {
            if ($table.name -cnotmatch '^[a-z][a-z0-9_]*$' -or -not $selected.Add($table.name)) { throw '企业逻辑表名无效或重复。' }
        }
        $raw = Get-Content -LiteralPath $file -Raw -Encoding UTF8
        $sql = ($raw -split "`r?`n" | Where-Object { $_ -notmatch '^\s*--' }) -join "`n"
        foreach ($match in [regex]::Matches($sql, '(?is)CREATE\s+TABLE\b.*?;')) {
            $statement = $match.Value.Trim()
            $nameMatch = [regex]::Match($statement, '(?i)\ACREATE\s+TABLE\s+(?:IF\s+NOT\s+EXISTS\s+)?`\$\{tenant_code\}_([a-z0-9_]+)`')
            if (-not $nameMatch.Success) { throw '企业模板建表名称格式无效。' }
            $logicalName = $nameMatch.Groups[1].Value
            if (-not $selected.Contains($logicalName)) { continue }
            if (-not $seen.Add($logicalName)) { throw ('企业模板逻辑表重复：' + $logicalName) }
            $periodIndex = [Array]::IndexOf($periodTables, $logicalName)
            if ($periodIndex -ge 0) {
                $table = $group.Group | Where-Object name -CEQ $logicalName
                $periodChanges = $periodAlter[$periodIndex]
                if ($logicalName -ceq 'tenant_config' -and $externalObligationAlter.Count -eq 1) {
                    $periodChanges += ",`n" + ($externalObligationAlter[0] -split '\r?\n', 2)[1]
                }
                $statement = Join-TenantAdditiveCreate -CreateSql $statement -AlterSql $periodChanges -Table $table
            }
            if ($logicalName -ceq 'employee' -and $organizationAlter.Count -eq 1) {
                $table = $group.Group | Where-Object name -CEQ $logicalName
                $statement = Join-TenantAdditiveCreate -CreateSql $statement -AlterSql $organizationAlter[0] -Table $table
            }
            if ($logicalName -ceq 'auxiliary_value' -and $auxiliarySiblingOrderAlter.Count -eq 1) {
                $table = $group.Group | Where-Object name -CEQ $logicalName
                $statement = Join-TenantAdditiveCreate -CreateSql $statement -AlterSql $auxiliarySiblingOrderAlter[0] -Table $table
            }
            $assetIndex = [Array]::IndexOf($assetTables, $logicalName)
            if ($assetIndex -ge 0) {
                $table = $group.Group | Where-Object name -CEQ $logicalName
                $assetChanges = $assetAlter[$assetIndex]
                if ($logicalName -ceq 'fixed_asset') {
                    $creatorClauses = ($assetCreatorAlter[0] -split '\r?\n', 2)[1]
                    $assetChanges += ",`n" + $creatorClauses
                }
                $statement = Join-TenantAdditiveCreate -CreateSql $statement -AlterSql $assetChanges -Table $table
            }
            if ($logicalName -ceq $firstMigrationTable) {
                $table = $group.Group | Where-Object name -CEQ $logicalName
                $statement = Join-TenantAdditiveCreate -CreateSql $statement -AlterSql $firstMigrationAlter[0] -Table $table
            }
            $voucherFilesGroupsIndex = [Array]::IndexOf($voucherFilesGroupsTables, $logicalName)
            if ($voucherFilesGroupsIndex -ge 0) {
                $table = $group.Group | Where-Object name -CEQ $logicalName
                $statement = Join-TenantAdditiveCreate -CreateSql $statement -AlterSql $voucherFilesGroupsAlter[$voucherFilesGroupsIndex] -Table $table
            }
            $statements.Add([pscustomobject]@{ SourceFile = [IO.Path]::GetFileName($file); Template = $statement; TableName = '${tenant_code}_' + $logicalName })
        }
    }
    $missing = @($business | Where-Object { -not $seen.Contains($_.name) } | ForEach-Object name)
    if ($missing.Count -ne 0) { throw ('企业目标表在模板中缺失：' + ($missing -join '、')) }
    return [pscustomobject]@{ PublicNames = $names; BusinessStatements = @($statements | Sort-Object SourceFile, TableName) }
}

function Assert-NoPublicTableNameCollision {
    param([Parameter(Mandatory = $true)][string[]]$TableNames,
        [Parameter(Mandatory = $true)][string[]]$PublicNames)
    foreach ($table in $TableNames) {
        if ($PublicNames -contains $table) { throw ('公共表名冲突：' + $table) }
    }
}

function Assert-TenantCreationCommandUpdate {
    param([string]$Sql, [object]$Table = $null)
    $pattern = '\A(?:\s|--[ \t][^\r\n]*(?:\r?\n|\z))*(?<body>ALTER\s+TABLE\s+tenant_creation_reservation\s+ADD\s+COLUMN\s+(?<request>request_sha256\s+CHAR\(64\)\s+NULL\s+COMMENT\s+''[^''\\]*'')\s*,\s*ADD\s+COLUMN\s+(?<snapshot>command_snapshot_json\s+JSON\s+NULL\s+COMMENT\s+''[^''\\]*'')\s*;)\s*\z'
    $match = [regex]::Match($Sql, $pattern, [Text.RegularExpressions.RegexOptions]::ECMAScript)
    if (-not $match.Success) { throw '创建命令升级必须仅增加已登记的两列。' }
    if ($null -ne $Table) {
        if ($Table.ownership -cne 'public' -or $Table.name -cne 'tenant_creation_reservation') { throw '创建命令升级归属不符。' }
        foreach ($pair in @(@('request_sha256', 'request'), @('command_snapshot_json', 'snapshot'))) {
            $columns = @($Table.columns | Where-Object name -CEQ $pair[0])
            if ($columns.Count -ne 1 -or $columns[0].definition -cne $match.Groups[$pair[1]].Value) { throw '创建命令升级列与目录不一致。' }
        }
    }
    return $match.Groups['body'].Value
}

function Assert-TenantTableCatalogUpdate {
    param([object]$Table, [string]$Sql)
    if ($Table.name -ceq 'tenant_creation_reservation') { return Assert-TenantCreationCommandUpdate -Table $Table -Sql $Sql }
    if ($Table.ownership -ceq 'public' -and $Table.name -cin @('wecom_login_attempt', 'platform_identity_audit')) {
        $clean = ($Sql -split '\r?\n' | Where-Object { $_ -notmatch '^\s*--' }) -join "`n"
        $parts = @($clean -split ';' | ForEach-Object { $_.Trim() } | Where-Object { $_ })
        if ($parts.Count -ne 3) { throw '公共来源升级语句数量无效。' }
        if ($Table.name -ceq 'wecom_login_attempt') {
            if ($parts[0] -cnotmatch '\ACREATE\s+TABLE\s+identity_qualification_anchor\s*\(' -or
                $parts[1] -cnotmatch '\ACREATE\s+TABLE\s+identity_qualification_target\s*\(') { throw '资格来源建表不符。' }
            $names = @('qualification_format', 'public_qualification_epoch', 'public_qualification_seq', 'tenant_qualification_epoch', 'tenant_qualification_seq')
            $key = $null
        } else {
            if ($parts[0] -cnotmatch '\ACREATE\s+TABLE\s+platform_audit_identity_guard\s*\(' -or
                $parts[2] -cnotmatch '\AINSERT\s+INTO\s+platform_audit_identity_guard\s*\(guard_id\)\s+VALUES\s*\(1\)\z') { throw '平台审计锁锚定义或初始行不符。' }
            $names = @('source_namespace', 'source_event_key', 'source_subevent_present', 'source_subevent_key', 'source_identity_hash')
            $key = 'KEY idx_platform_audit_source_identity (source_identity_hash, event_id)'
        }
        $alterIndex = if ($null -eq $key) { 2 } else { 1 }
        $match = [regex]::Match($parts[$alterIndex], '(?s)\AALTER\s+TABLE\s+' + [regex]::Escape($Table.name) + '\s+(?<body>.*)\z')
        if (-not $match.Success) { throw '公共来源升级目标不符。' }
        $seen = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
        $keySeen = $false
        foreach ($line in ($match.Groups['body'].Value -split '\r?\n')) {
            $operation = $line.Trim().TrimEnd(',').Trim()
            if (-not $operation) { continue }
            if ($operation -cmatch '^ADD COLUMN ([a-z][a-z0-9_]*)\s+.+$') {
                $name = $Matches[1]
                $column = @($Table.columns | Where-Object name -CEQ $name)
                if ($names -cnotcontains $name -or $column.Count -ne 1 -or
                    $operation.Substring(11) -cne $column[0].definition -or -not $seen.Add($name)) { throw '公共来源升级列不符。' }
            } elseif ($null -ne $key -and $operation -ceq ('ADD ' + $key) -and -not $keySeen -and @($Table.keys | Where-Object { $_ -ceq $key }).Count -eq 1) {
                $keySeen = $true
            } else { throw '公共来源升级含未登记操作。' }
        }
        if ($seen.Count -ne $names.Count -or ($null -ne $key -and -not $keySeen)) { throw '公共来源升级内容缺失。' }
        return $parts[$alterIndex] + ';'
    }
    if ($Table.ownership -cne 'public' -or $Table.name -cne 'tenant') {
        throw '仅允许当前已登记的企业目录结构升级。'
    }
    $clean = ($Sql -split '\r?\n' | Where-Object { $_ -notmatch '^\s*--' }) -join [Environment]::NewLine
    $match = [regex]::Match($clean.Trim(), '(?is)\AALTER\s+TABLE\s+[\x60]?tenant[\x60]?\s+(?<body>.*);\z')
    if (-not $match.Success -or $match.Groups['body'].Value.Contains(';')) {
        throw '企业目录升级必须是单条已登记ALTER。'
    }
    $columnMap = @{}
    foreach ($column in $Table.columns) { $columnMap[$column.name] = $column.definition }
    $modified = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
    $dropped = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
    $allowedDrops = @('accounting_standard', 'carry_forward_method', 'config_json', 'initialization_json')
    foreach ($line in ($match.Groups['body'].Value -split '\r?\n')) {
        $operation = $line.Trim().TrimEnd(',').Trim()
        if (-not $operation) { continue }
        if ($operation -cmatch '^MODIFY ([a-z][a-z0-9_]*)\s+.+$') {
            $name = $Matches[1]
            if (-not $columnMap.ContainsKey($name) -or $operation.Substring(7) -cne $columnMap[$name] -or -not $modified.Add($name)) {
                throw '企业目录升级列与最终目录不一致或重复。'
            }
        } elseif ($operation -cmatch '^DROP COLUMN ([a-z][a-z0-9_]*)$') {
            if ($allowedDrops -cnotcontains $Matches[1] -or -not $dropped.Add($Matches[1])) {
                throw '企业目录升级包含未登记的删除列。'
            }
        } else {
            throw '企业目录升级包含未允许的操作。'
        }
    }
    if ($modified.Count -ne $Table.columns.Count -or $dropped.Count -ne $allowedDrops.Count) {
        throw '企业目录升级缺少已登记列定义。'
    }
    return $clean.Trim()
}

function Get-TenantDefinitionInputsSha256 {
    param([Parameter(Mandatory = $true)][object[]]$DefinitionInputs)

    $paths = [Collections.Generic.List[string]]::new()
    $hashByPath = [Collections.Generic.Dictionary[string, string]]::new([StringComparer]::Ordinal)
    foreach ($sourceInput in @($DefinitionInputs)) {
        if ($null -eq $sourceInput) { throw '原生结构参照定义来源为空。' }
        $path = [string]$sourceInput.Path
        $sha256 = [string]$sourceInput.Sha256
        if ([string]::IsNullOrWhiteSpace($path) -or $sha256 -cnotmatch '^[A-F0-9]{64}$' -or
            $hashByPath.ContainsKey($path)) {
            throw '原生结构参照定义来源路径或摘要无效。'
        }
        $hashByPath.Add($path, $sha256)
        $paths.Add($path)
    }
    if ($paths.Count -eq 0) { throw '原生结构参照缺少定义来源。' }

    $orderedPaths = [string[]]$paths.ToArray()
    [Array]::Sort($orderedPaths, [StringComparer]::Ordinal)
    $entries = [Collections.Generic.List[string]]::new()
    foreach ($path in $orderedPaths) { $entries.Add($path + '|' + $hashByPath[$path]) }
    $payload = [string]::Join([string][char]10, $entries.ToArray())
    $sha = [Security.Cryptography.SHA256]::Create()
    try {
        return [BitConverter]::ToString($sha.ComputeHash([Text.UTF8Encoding]::new($false).GetBytes($payload))).Replace('-', '')
    } finally {
        $sha.Dispose()
    }
}

function Get-TenantWecomCreateTokens {
    param([string]$Sql)
    $pattern = @'
(?<space>[ \t\r\n\f]+)|(?<comment>--(?=[ \t\r\n\f]|$)[^\r\n]*)|(?<literal>'[^'\\]*')|(?<word>[A-Za-z_][A-Za-z0-9_$]*)|(?<symbol>.)
'@
    $tokens = [Collections.Generic.List[string]]::new()
    foreach ($match in [regex]::Matches($Sql, $pattern.Trim(), [Text.RegularExpressions.RegexOptions]::Singleline)) {
        if ($match.Groups['space'].Success -or $match.Groups['comment'].Success) { continue }
        $value = $match.Value
        if ($match.Groups['literal'].Success) {
            $size = $tokens.Count
            if (-not (($size -gt 0 -and $tokens[$size - 1] -ceq 'COMMENT') -or
                ($size -gt 1 -and $tokens[$size - 2] -ceq 'COMMENT' -and $tokens[$size - 1] -ceq '='))) {
                throw '企微公共建表定义无效。'
            }
            $tokens.Add("'_'")
        } else {
            if (-not $match.Groups['word'].Success -and $value -cnotmatch '^[(),;=0-9]$') { throw '企微公共建表定义无效。' }
            $tokens.Add($value)
        }
    }
    return $tokens.ToArray()
}

function Assert-TenantWecomAttemptCreate {
    param([string]$Sql)
    $expectedSql = @'
CREATE TABLE wecom_login_attempt (
id VARBINARY(16) NOT NULL COMMENT '_', tenant_id BIGINT NOT NULL COMMENT '_',
entry_reference LONGBLOB NOT NULL COMMENT '_', application_reference LONGBLOB NOT NULL COMMENT '_',
callback_reference LONGBLOB NOT NULL COMMENT '_', config_revision BIGINT NOT NULL COMMENT '_',
purpose VARBINARY(16) NOT NULL COMMENT '_', state_verifier VARBINARY(32) NOT NULL COMMENT '_',
issued_at DATETIME(6) NOT NULL COMMENT '_', expires_at DATETIME(6) NOT NULL COMMENT '_',
state VARBINARY(16) NOT NULL COMMENT '_', revision BIGINT NOT NULL COMMENT '_',
consumed_at DATETIME(6) NULL COMMENT '_', create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '_',
update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '_',
PRIMARY KEY (id), UNIQUE KEY uk_wecom_login_attempt_verifier (state_verifier)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='_';
'@
    $actual = @(Get-TenantWecomCreateTokens -Sql $Sql)
    $expected = @(Get-TenantWecomCreateTokens -Sql $expectedSql)
    if ($actual.Count -ne $expected.Count) { throw '企微公共建表定义无效。' }
    for ($i = 0; $i -lt $expected.Count; $i++) {
        if ($actual[$i] -cne $expected[$i]) { throw '企微公共建表定义无效。' }
    }
}

function Assert-TenantNativeStructureBinding {
    param([object]$Reference, [object[]]$Definitions, [object[]]$DefinitionInputs)
    $names = @($Reference.PSObject.Properties.Name)
    $expected = @('format_version', 'mysql_version', 'baseline', 'public_definition_inputs')
    $integerTypes = @('System.Byte', 'System.SByte', 'System.Int16', 'System.UInt16', 'System.Int32', 'System.UInt32', 'System.Int64', 'System.UInt64')
    if ($names.Count -ne 4 -or @($expected | Where-Object { $names -cnotcontains $_ }).Count -ne 0 -or
        $null -eq $Reference.format_version -or $integerTypes -cnotcontains $Reference.format_version.GetType().FullName -or
        $Reference.format_version -ne 2 -or $Reference.mysql_version -cne '8.0.12') { throw '原生结构组合绑定格式无效。' }
    $baselineNames = @($Reference.baseline.PSObject.Properties.Name)
    if ($baselineNames.Count -ne 2 -or $baselineNames -cnotcontains 'definition_inputs' -or
        $baselineNames -cnotcontains 'native_structure_reference') { throw '原生结构组合缺少完整旧基线。' }
    $current = [Collections.Generic.Dictionary[string, string]]::new([StringComparer]::Ordinal)
    foreach ($input in $DefinitionInputs) {
        if ($input.path -isnot [string] -or $input.sha256 -isnot [string] -or $input.sha256 -cnotmatch '^[A-F0-9]{64}$' -or
            $current.ContainsKey($input.path)) { throw '当前定义来源无效或重复。' }
        $current.Add($input.path, $input.sha256)
    }
    $baseline = [Collections.Generic.Dictionary[string, string]]::new([StringComparer]::Ordinal)
    foreach ($input in @($Reference.baseline.definition_inputs)) {
        $fields = @($input.PSObject.Properties.Name)
        if ($fields.Count -ne 2 -or $fields -cnotcontains 'path' -or $fields -cnotcontains 'sha256' -or
            $input.path -isnot [string] -or $input.sha256 -isnot [string] -or -not $current.ContainsKey($input.path) -or
            $input.sha256 -cne $current[$input.path] -or $baseline.ContainsKey($input.path)) { throw '旧原生参照来源缺失、变化或重复。' }
        $baseline.Add($input.path, $input.sha256)
    }
    $additions = @($Reference.public_definition_inputs)
    $paths = @('sql/migrations/tenant-directory/V1_13_0__tenant_creation_command_snapshot.sql')
    if ($current.ContainsKey('sql/migrations/tenant-directory/V1_14_0__wecom_login_attempt.sql')) {
        $paths += 'sql/migrations/tenant-directory/V1_14_0__wecom_login_attempt.sql'
    }
    if ($additions.Count -ne $paths.Count) { throw '公共增量来源集合不符。' }
    if ($baseline.Count + $paths.Count -ne $current.Count) { throw '公共增量与当前来源不能精确对应。' }
    for ($i = 0; $i -lt $paths.Count; $i++) {
        $path = $paths[$i]
        $addition = $additions[$i]
        $fields = @($addition.PSObject.Properties.Name)
        if ($fields.Count -ne 3 -or $fields -cnotcontains 'path' -or $fields -cnotcontains 'sha256' -or $fields -cnotcontains 'sql' -or
            $addition.path -isnot [string] -or $addition.sha256 -isnot [string] -or
            $addition.path -cne $path -or $addition.sql -isnot [string] -or -not $current.ContainsKey($path) -or
            $addition.sha256 -cne $current[$path] -or $baseline.ContainsKey($path)) { throw '公共增量与当前来源不能精确对应。' }
        try { $bytes = [Text.UTF8Encoding]::new($false, $true).GetBytes($addition.sql) }
        catch { throw '公共增量编码无效。' }
        $sha = [Security.Cryptography.SHA256]::Create()
        try { $hash = [BitConverter]::ToString($sha.ComputeHash($bytes)).Replace('-', '') }
        finally { $sha.Dispose() }
        if ($hash -cne $addition.sha256) { throw '公共增量内容与来源摘要不一致。' }
        if ($i -eq 0) { $null = Assert-TenantCreationCommandUpdate -Sql $addition.sql }
        else { $null = Assert-TenantWecomAttemptCreate -Sql $addition.sql }
    }
    foreach ($definition in @($Definitions | Where-Object Ownership -CEQ 'enterprise')) {
        if (@($definition.DefinitionFiles).Count -eq 0) { throw '企业表缺少来源依赖。' }
        foreach ($file in $definition.DefinitionFiles) {
            if (-not $baseline.ContainsKey($file)) { throw '企业表使用了未被旧原生参照覆盖的来源。' }
        }
    }
    # 原27项来源和原参照保持原样；新增公共来源不能取得企业结构证明能力。
    return Assert-TenantNativeStructureReference -Reference $Reference.baseline.native_structure_reference -Definitions $Definitions -DefinitionInputs $Reference.baseline.definition_inputs
}

function Assert-TenantNativeStructureReference {
    param(
        [Parameter(Mandatory = $true)]$Reference,
        [Parameter(Mandatory = $true)][object[]]$Definitions,
        [Parameter(Mandatory = $true)][object[]]$DefinitionInputs
    )

    if ($null -eq $Reference) { throw '目标表目录缺少原生结构参照。' }
    if ($Reference.format_version -eq 2) {
        return Assert-TenantNativeStructureBinding -Reference $Reference -Definitions $Definitions -DefinitionInputs $DefinitionInputs
    }
    $referenceProperties = @($Reference.PSObject.Properties | ForEach-Object { $_.Name })
    $requiredReferenceProperties = @('format_version', 'definition_inputs_sha256', 'mysql_version', 'tables')
    if ($referenceProperties.Count -ne $requiredReferenceProperties.Count -or
        @($requiredReferenceProperties | Where-Object { $referenceProperties -cnotcontains $_ }).Count -ne 0) {
        throw '原生结构参照字段不符合固定格式。'
    }
    $formatVersion = $Reference.format_version
    $integerTypes = @('System.Byte', 'System.SByte', 'System.Int16', 'System.UInt16', 'System.Int32', 'System.UInt32', 'System.Int64', 'System.UInt64')
    if ($null -eq $formatVersion -or $integerTypes -cnotcontains $formatVersion.GetType().FullName -or $formatVersion -ne 1 -or
        $Reference.mysql_version -cne '8.0.12' -or
        [string]$Reference.definition_inputs_sha256 -cnotmatch '^[A-F0-9]{64}$') {
        throw '原生结构参照版本、MySQL版本或摘要格式无效。'
    }
    if ((Get-TenantDefinitionInputsSha256 -DefinitionInputs $DefinitionInputs) -cne $Reference.definition_inputs_sha256) {
        throw '原生结构参照定义来源摘要已过期。'
    }

    $expectedNames = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
    foreach ($definition in @($Definitions | Where-Object { $_.Ownership -ceq 'enterprise' })) {
        $name = [string]$definition.Name
        if ($name -cnotmatch '^[a-z][a-z0-9_]{0,63}$' -or -not $expectedNames.Add($name)) {
            throw '企业表编译结果含有无效或重复逻辑名。'
        }
    }
    if ($expectedNames.Count -eq 0) { throw '企业表编译结果为空。' }

    $tables = @($Reference.tables)
    if ($tables.Count -ne $expectedNames.Count) { throw '原生结构参照表数量与企业表定义不一致。' }
    $seenNames = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
    $seenReferences = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
    foreach ($table in $tables) {
        if ($null -eq $table) { throw '原生结构参照包含空表定义。' }
        $tableProperties = @($table.PSObject.Properties | ForEach-Object { $_.Name })
        $requiredTableProperties = @('name', 'reference_name', 'show_create')
        if ($tableProperties.Count -ne $requiredTableProperties.Count -or
            @($requiredTableProperties | Where-Object { $tableProperties -cnotcontains $_ }).Count -ne 0) {
            throw '原生结构参照表字段不符合固定格式。'
        }
        $name = [string]$table.name
        $referenceName = [string]$table.reference_name
        $showCreate = [string]$table.show_create
        if ($name -cnotmatch '^[a-z][a-z0-9_]{0,63}$' -or -not $expectedNames.Contains($name) -or
            -not $seenNames.Add($name)) {
            throw '原生结构参照逻辑表名缺失、额外或重复。'
        }
        if ($referenceName -cnotmatch '^tmp_expected_[0-9]{4}$' -or -not $seenReferences.Add($referenceName)) {
            throw '原生结构参照名无效或重复。'
        }
        $expectedHeader = 'CREATE TEMPORARY TABLE ' + [char]96 + $referenceName + [char]96 + ' ('
        if ([string]::IsNullOrEmpty($showCreate) -or -not $showCreate.StartsWith($expectedHeader, [StringComparison]::Ordinal)) {
            throw '原生结构参照SHOW CREATE表头与参照名不一致。'
        }
        $showLines = $showCreate.Split([char[]]@([char]10))
        $fieldLinePattern = '^[\t ]+' + [char]96 + '[^\x60\r\n]+' + [char]96 + '[\t ]+[A-Za-z]'
        $finalLine = $showLines[$showLines.Count - 1]
        if ($showLines.Count -lt 3 -or $showLines[1] -cnotmatch $fieldLinePattern -or
            $finalLine -cnotmatch '^\) ENGINE=InnoDB(?:\s+.+)?$') {
            throw '原生结构参照SHOW CREATE正文或结束行不完整。'
        }
    }
    if ($seenNames.Count -ne $expectedNames.Count) { throw '原生结构参照缺少企业表定义。' }
    return $true
}

function Test-TenantNativeReferenceUpdate {
    param([object]$Table, [string]$Path)
    $enterprise = $Table.ownership -ceq 'enterprise'
    $publicTable = $Table.ownership -ceq 'public'
    switch -CaseSensitive ($Path) {
        'sql/migrations/tenant-table-groups/V1_1_7__voucher_creator_identity.sql' { return $enterprise -and $Table.name -cin @('voucher', 'voucher_entry_template') }
        'sql/migrations/tenant-table-groups/V1_1_8__wecom_source_identity_epoch.sql' { return $enterprise -and $Table.name -ceq 'wecom_config' }
        'sql/migrations/tenant-table-groups/V1_1_10__role_revision.sql' { return $enterprise -and $Table.name -ceq 'role' }
        'sql/migrations/tenant-table-groups/V1_1_14__subject_identity.sql' { return $enterprise -and $Table.name -ceq 'accounting_subject' }
        'sql/migrations/tenant-table-groups/V1_1_29__subject_version_lifecycle.sql' { return $enterprise -and $Table.name -ceq 'accounting_subject_version' }
        'sql/migrations/tenant-table-groups/V1_1_33__auxiliary_rule_definition.sql' { return $enterprise -and $Table.name -ceq 'auxiliary_rule' }
        'sql/migrations/tenant-table-groups/V1_1_37__asset_card_basis.sql' { return $enterprise -and $Table.name -cin @('fixed_asset', 'fixed_asset_dimension') }
        'sql/migrations/tenant-table-groups/V1_1_45__asset_card_creator.sql' { return $enterprise -and $Table.name -ceq 'fixed_asset' }
        'sql/migrations/tenant-table-groups/V1_1_48__external_obligation_revision.sql' { return $enterprise -and $Table.name -ceq 'tenant_config' }
        'sql/migrations/tenant-table-groups/V1_1_49__org_department.sql' { return $enterprise -and $Table.name -ceq 'employee' }
        'sql/migrations/tenant-table-groups/V1_1_51__auxiliary_value_sibling_order.sql' { return $enterprise -and $Table.name -ceq 'auxiliary_value' }
        'sql/migrations/tenant-table-groups/V1_1_38__first_migration_header.sql' { return $enterprise -and $Table.name -ceq 'initial_balance_year_state' }
        'sql/migrations/tenant-table-groups/V1_1_39__voucher_attachments_and_import_groups.sql' { return $enterprise -and $Table.name -cin @('business_number_reservation', 'business_import_batch') }
        'sql/migrations/tenant-table-groups/V1_1_34__period_obligation.sql' {
            return $enterprise -and $Table.name -cin @('accounting_period', 'accounting_period_rule', 'accounting_period_close_command', 'tenant_config')
        }
        'sql/migrations/tenant-table-groups/V1_1_32__subject_version_code_retired.sql' { return $enterprise -and $Table.name -ceq 'accounting_subject_version' }
        'sql/migrations/tenant-table-groups/V1_1_30__auxiliary_value_name_keys.sql' { return $enterprise -and $Table.name -ceq 'auxiliary_value' }
        'sql/migrations/tenant-table-groups/V1_1_31__auxiliary_project_parent.sql' { return $enterprise -and $Table.name -ceq 'auxiliary_value' }
        'sql/migrations/tenant-table-groups/V1_1_16__initial_balance_direction.sql' { return $enterprise -and $Table.name -ceq 'initial_balance' }
        'sql/migrations/tenant-table-groups/V1_1_19__voucher_ever_posted.sql' { return $enterprise -and $Table.name -ceq 'voucher' }
        'sql/migrations/tenant-table-groups/V1_1_35__voucher_draft_revision.sql' { return $enterprise -and $Table.name -ceq 'voucher' }
        'sql/migrations/tenant-table-groups/V1_1_36__voucher_attached_document_count.sql' { return $enterprise -and $Table.name -ceq 'voucher' }
        'sql/migrations/tenant-table-groups/V1_1_21__voucher_formal_sequence.sql' { return $enterprise -and $Table.name -ceq 'voucher' }
        'sql/migrations/tenant-table-groups/V1_1_23__member_revision.sql' { return $enterprise -and $Table.name -ceq 'user' }
        'sql/migrations/tenant-table-groups/V1_1_26__fund_master_request.sql' { return $enterprise -and $Table.name -cin @('fund_account','settlement_method') }
        'sql/migrations/tenant-table-groups/V1_1_27__fund_bank_account_protection.sql' { return $enterprise -and $Table.name -ceq 'fund_account' }
        'sql/migrations/tenant-table-groups/V1_1_25__print_template_versions.sql' { return $enterprise -and $Table.name -ceq 'print_template' }
        'sql/migrations/tenant-directory/V1_35_0__platform_print_template_versions.sql' { return $publicTable -and $Table.name -ceq 'platform_system_print_template' }
        'sql/migrations/tenant-directory/V1_36_0__shared_auxiliary_preset_records.sql' { return $publicTable -and $Table.name -ceq 'system_auxiliary_type_preset_version' }
        'sql/migrations/tenant-table-groups/V1_1_24__role_remark.sql' { return $enterprise -and $Table.name -ceq 'role' }
        'sql/migrations/tenant-directory/V1_2_0__tenant_directory_boundary.sql' { return $publicTable -and $Table.name -ceq 'tenant' }
        'sql/migrations/tenant-directory/V1_13_0__tenant_creation_command_snapshot.sql' { return $publicTable -and $Table.name -ceq 'tenant_creation_reservation' }
        'sql/migrations/tenant-directory/V1_15_0__identity_qualification.sql' { return $publicTable -and $Table.name -ceq 'wecom_login_attempt' }
        'sql/migrations/tenant-directory/V1_17_0__platform_audit_source_identity.sql' { return $publicTable -and $Table.name -ceq 'platform_identity_audit' }
        'sql/migrations/tenant-directory/V1_20_0__global_login_identity.sql' { return $publicTable -and $Table.name -ceq 'platform_identity_user' }
        'sql/migrations/tenant-directory/V1_25_0__wecom_session_source_snapshot.sql' { return $publicTable -and $Table.name -cin @('wecom_login_session', 'wecom_login_attempt') }
        'sql/migrations/tenant-directory/V1_27_0__cross_authorization_revision.sql' { return $publicTable -and $Table.name -cin @('cross_tenant_authorization', 'cross_tenant_assignment') }
        'sql/migrations/tenant-directory/V1_30_0__wecom_recovery_attempt.sql' { return $publicTable -and $Table.name -ceq 'wecom_login_attempt' }
        'sql/migrations/tenant-directory/V1_31_0__wecom_recovery_source_user.sql' { return $publicTable -and $Table.name -ceq 'identity_password_recovery_verification' }
        'sql/migrations/tenant-directory/V1_33_0__platform_login_lock_revision.sql' { return $publicTable -and $Table.name -ceq 'platform_identity_user' }
        'sql/migrations/tenant-directory/V1_32_0__cross_authorization_legacy_source.sql' { return $publicTable -and $Table.name -cin @('cross_tenant_authorization', 'cross_tenant_assignment') }
        default { return $false }
    }
}

function Get-TenantTableCatalogDefinitions {
    param([Parameter(Mandatory = $true)][string]$ProjectRoot, [switch]$ForNativeReference)

    $catalogPath = Join-Path $ProjectRoot 'sql\tenant-table-catalog.json'
    try {
        $catalogHash = (Get-FileHash -LiteralPath $catalogPath -Algorithm SHA256 -ErrorAction Stop).Hash
        $catalog = Get-Content -LiteralPath $catalogPath -Raw -Encoding UTF8 -ErrorAction Stop | ConvertFrom-Json -ErrorAction Stop
    } catch {
        throw '目标表目录无法读取或摘要计算失败。'
    }
    $validated = Get-TenantTableCatalog -ProjectRoot $ProjectRoot
    $definitions = [Collections.Generic.List[object]]::new()
    $businessByName = @{}
    $placeholder = ([char]36) + '{tenant_code}'
    foreach ($statement in $validated.BusinessStatements) {
        $nameMatch = [regex]::Match($statement.TableName, '^\$\{tenant_code\}_([a-z][a-z0-9_]*)$')
        if (-not $nameMatch.Success -or $businessByName.ContainsKey($nameMatch.Groups[1].Value)) {
            throw '企业表编译结果缺少唯一可信逻辑名。'
        }
        $businessByName[$nameMatch.Groups[1].Value] = $statement
    }
    $publicGroups = @($catalog.tables | Where-Object ownership -CEQ 'public' | Group-Object definition_file)
    $publicCreates = @{}
    foreach ($group in $publicGroups) {
        $path = Join-Path $ProjectRoot $group.Name
        $raw = Get-Content -LiteralPath $path -Raw -Encoding UTF8 -ErrorAction Stop
        $clean = ($raw -split '\r?\n' | Where-Object { $_ -notmatch '^\s*--' }) -join [Environment]::NewLine
        $matches = @([regex]::Matches($clean, '(?is)CREATE\s+TABLE\b.*?;'))
        if ($matches.Count -ne $group.Count) { throw '公共CREATE数量与目标目录不一致。' }
        foreach ($statementMatch in $matches) {
            $sql = $statementMatch.Value.Trim()
            $head = [regex]::Match($sql, '(?i)\ACREATE\s+TABLE\s+(?:IF\s+NOT\s+EXISTS\s+)?(?<quote>[\x60]?)(?<name>[a-z][a-z0-9_]*)\k<quote>(?=\s*\()')
            if (-not $head.Success) { throw '公共CREATE名称不符合固定格式。' }
            $tableMatches = @($group.Group | Where-Object name -CEQ $head.Groups['name'].Value)
            if ($tableMatches.Count -ne 1 -or $publicCreates.ContainsKey($head.Groups['name'].Value)) {
                throw '公共CREATE名称不在目录内或重复。'
            }
            $publicCreates[$head.Groups['name'].Value] = $sql
        }
    }
    foreach ($table in $catalog.tables) {
        $updateSql = [Collections.Generic.List[string]]::new()
        foreach ($update in $table.definition_updates) {
            if ($ForNativeReference) {
                if (-not (Test-TenantNativeReferenceUpdate -Table $table -Path $update.path)) { throw '原生结构参照含未登记的升级目标。' }
                continue
            }
            $directoryUpdate = $update.path -ceq 'sql/migrations/tenant-directory/V1_2_0__tenant_directory_boundary.sql' -and $table.name -ceq 'tenant'
            $commandUpdate = $update.path -ceq 'sql/migrations/tenant-directory/V1_13_0__tenant_creation_command_snapshot.sql' -and $table.name -ceq 'tenant_creation_reservation'
            $qualificationUpdate = $update.path -ceq 'sql/migrations/tenant-directory/V1_15_0__identity_qualification.sql' -and $table.name -ceq 'wecom_login_attempt'
            $auditUpdate = $update.path -ceq 'sql/migrations/tenant-directory/V1_17_0__platform_audit_source_identity.sql' -and $table.name -ceq 'platform_identity_audit'
            if ((-not $directoryUpdate -and -not $commandUpdate -and -not $qualificationUpdate -and -not $auditUpdate) -or $table.ownership -cne 'public') {
                throw '目标表目录含有尚未登记的升级形式。'
            }
            $updatePath = Join-Path $ProjectRoot $update.path
            $source = Get-Content -LiteralPath $updatePath -Raw -Encoding UTF8 -ErrorAction Stop
            if ((Get-FileHash -LiteralPath $updatePath -Algorithm SHA256).Hash -cne $update.sha256) {
                throw '企业目录升级源摘要不一致。'
            }
            $updateSql.Add((Assert-TenantTableCatalogUpdate -Table $table -Sql $source))
        }
        $files = [Collections.Generic.List[string]]::new()
        $files.Add($table.definition_file)
        foreach ($update in $table.definition_updates) { $files.Add($update.path) }
        $hashes = @{}
        foreach ($file in $files) {
            $input = @($catalog.definition_inputs | Where-Object path -CEQ $file)
            if ($input.Count -ne 1) { throw '目标定义缺少唯一来源摘要。' }
            $hashes[$file] = $input[0].sha256
        }
        if ($table.ownership -ceq 'public') {
            if (-not $publicCreates.ContainsKey($table.name)) { throw '公共表目录定义缺少CREATE语句。' }
            $createSql = $publicCreates[$table.name]
        } elseif ($table.ownership -ceq 'enterprise') {
            if (-not $businessByName.ContainsKey($table.name)) { throw '企业表目录定义缺少模板语句。' }
            $business = $businessByName[$table.name]
            if ($business.SourceFile -cne [IO.Path]::GetFileName($table.definition_file)) { throw '企业表模板来源与目录不一致。' }
            $createSql = $business.Template
        } else {
            throw '目标表目录含有未知归属。'
        }
        $definitions.Add([pscustomobject]@{
            Ownership = $table.ownership
            Name = $table.name
            NamePattern = if ($table.ownership -ceq 'public') { $table.name } else { $placeholder + '_' + $table.name }
            CreateSql = $createSql
            UpdateSql = @($updateSql.ToArray())
            DefinitionFiles = @($files.ToArray())
            DefinitionHashes = $hashes
            Columns = @($table.columns)
            Keys = @($table.keys)
        })
    }
    if ($publicCreates.Count -ne $validated.PublicNames.Count -or $businessByName.Count -ne $validated.BusinessStatements.Count -or
        $definitions.Count -ne @($catalog.tables).Count) {
        throw '目标表目录、公共SQL与企业模板不能一一对应。'
    }
    if ((Get-FileHash -LiteralPath $catalogPath -Algorithm SHA256).Hash -cne $catalogHash) {
        throw '表目录编译期间发生变化。'
    }
    foreach ($input in $catalog.definition_inputs) {
        if ((Get-FileHash -LiteralPath (Join-Path $ProjectRoot $input.path) -Algorithm SHA256).Hash -cne $input.sha256) {
            throw '表定义编译期间发生变化。'
        }
    }
    return [pscustomobject]@{
        CatalogSha256 = $catalogHash
        PublicNames = @($validated.PublicNames)
        EnterpriseSuffixes = @($businessByName.Keys | Sort-Object -CaseSensitive)
        Definitions = @($definitions.ToArray())
        DefinitionInputs = @($catalog.definition_inputs | ForEach-Object { [pscustomobject]@{ Path=$_.path; Sha256=$_.sha256 } })
        NativeStructureReference = $catalog.native_structure_reference
        PublicTableCount = $validated.PublicNames.Count
        EnterpriseTableCount = $businessByName.Count
        ColumnCount = @($definitions | ForEach-Object Columns).Count
    }
}
