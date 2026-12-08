param(
    [Parameter(Mandatory = $true)]
    [ValidateSet('Inspect','Apply','Resume','InspectArchive','ApplyArchive','ResumeArchive',
        'InspectNotice','ApplyNotice','ResumeNotice','InspectIdentity','ApplyIdentity','ResumeIdentity',
        'InspectSubject','ApplySubject','ResumeSubject','InspectInitialBalanceDirection','ApplyInitialBalanceDirection','ResumeInitialBalanceDirection',
        'InspectVoucherEntryCombination','ApplyVoucherEntryCombination','ResumeVoucherEntryCombination',
        'InspectInitialBalanceCombination','ApplyInitialBalanceCombination','ResumeInitialBalanceCombination',
        'InspectVoucherCorrection','ApplyVoucherCorrection','ResumeVoucherCorrection',
        'InspectBusinessNumber','ApplyBusinessNumber','ResumeBusinessNumber',
        'InspectVoucherEverPosted','ApplyVoucherEverPosted','ResumeVoucherEverPosted',
        'InspectVoucherFormalSequence','ApplyVoucherFormalSequence','ResumeVoucherFormalSequence',
        'InspectVoucherDraftRevision','ApplyVoucherDraftRevision','ResumeVoucherDraftRevision',
        'InspectVoucherAttachedDocumentCount','ApplyVoucherAttachedDocumentCount','ResumeVoucherAttachedDocumentCount',
        'InspectUserExport','ApplyUserExport','ResumeUserExport',
        'InspectMemberRevision','ApplyMemberRevision','ResumeMemberRevision',
        'InspectRoleRemark','ApplyRoleRemark','ResumeRoleRemark',
        'InspectPrintVersions','ApplyPrintVersions','ResumePrintVersions',
        'InspectFundMaster','ApplyFundMaster','ResumeFundMaster',
        'InspectBankAccountProtection','ApplyBankAccountProtection','ResumeBankAccountProtection',
        'InspectBusinessImportBatch','ApplyBusinessImportBatch','ResumeBusinessImportBatch',
        'InspectMigrationSupplement','ApplyMigrationSupplement','ResumeMigrationSupplement',
        'InspectAssetLabels','ApplyAssetLabels','ResumeAssetLabels',
        'InspectRuleMappingVersions','ApplyRuleMappingVersions','ResumeRuleMappingVersions',
        'InspectTenantFeedback','ApplyTenantFeedback','ResumeTenantFeedback',
        'InspectExternalSystems','ApplyExternalSystems','ResumeExternalSystems',
        'InspectAccountingGeneration','ApplyAccountingGeneration','ResumeAccountingGeneration',
        'InspectInitializationComponent','ApplyInitializationComponent','ResumeInitializationComponent','InspectInitializationComponentRecovery',
        'InspectInitializationComponentPreparation','InspectInitializationComponentPreparationRecovery',
        'RestoreInitializationComponentRecovery','ResumeInitializationComponentRecovery',
        'RestoreInitializationComponentPreparationRecovery','ResumeInitializationComponentPreparationRecovery',
        'InspectSubjectLifecycle','ApplySubjectLifecycle','ResumeSubjectLifecycle',
        'InspectAuxiliaryRulePreparation','ApplyAuxiliaryRulePreparation','ResumeAuxiliaryRulePreparation',
        'InspectAuxiliaryRuleNames','ApplyAuxiliaryRuleNames','ResumeAuxiliaryRuleNames',
        'InspectAuxiliaryRuleDefinitions','ApplyAuxiliaryRuleDefinitions','ResumeAuxiliaryRuleDefinitions',
        'InspectAuxiliaryRuleCutover','ApplyAuxiliaryRuleCutover','ResumeAuxiliaryRuleCutover',
        'InspectSubjectCodeRetired','ApplySubjectCodeRetired','ResumeSubjectCodeRetired',
        'InspectPeriodObligation','ApplyPeriodObligation','ResumePeriodObligation',
        'InspectAssetCardBasis','ApplyAssetCardBasis','ResumeAssetCardBasis',
        'InspectAssetCardCreator','ApplyAssetCardCreator','ResumeAssetCardCreator',
        'InspectFirstMigrationHeader','ApplyFirstMigrationHeader','ResumeFirstMigrationHeader',
        'InspectVoucherAttachmentsAndGroups','ApplyVoucherAttachmentsAndGroups','ResumeVoucherAttachmentsAndGroups',
        'InspectAuxiliaryValueNameKeys','ApplyAuxiliaryValueNameKeys','ResumeAuxiliaryValueNameKeys',
        'InspectAuxiliaryProjectParent','ApplyAuxiliaryProjectParent','ResumeAuxiliaryProjectParent',
        'ApplyAuditRetention','ResumeAuditRetention','RestoreAuditRetention',
        'ApplyAuditRetentionHold','ReleaseAuditRetentionHold','ApplyAuditRetentionCleanup','ResumeAuditRetentionCleanup')]
    [string]$Mode,
    [Parameter(Mandatory = $true)][string]$PlanPath,
    [Parameter(Mandatory = $true)][string]$ReceiptPath,
    [Parameter(Mandatory = $true)][string]$InputSha256,
    [Parameter(Mandatory = $true)][string]$JarSha256,
    [Parameter(Mandatory = $true)][string]$JavaSha256,
    # 运行或接续辅助名称切换时，操作者须已核实旧命名受理及全部写入口已封住，在途已排空；
    # 续跑仍在同一连续停写范围内。解除隔离前只允许已就绪、与本次 JarSha256 相符的同版应用接管。
    [switch]$ConfirmedQuietWindow,
    [switch]$ObserveInitializationComponent,
    [switch]$AllowIdleEmptyEventScheduler,
    [string]$SampleUpgradePlanPath,
    [string]$SampleUpgradePlanSha256,
    [string]$SamplePreparationPlanPath,
    [string]$SamplePreparationPlanSha256
)

$ErrorActionPreference = 'Stop'
if ($ObserveInitializationComponent -and ($Mode -cne 'ApplyInitializationComponent' -or -not $ConfirmedQuietWindow)) {
    throw 'INITIALIZATION_COMPONENT_OBSERVATION_REJECTED'
}
$inspectComponentRecovery = $Mode -ceq 'InspectInitializationComponentRecovery'
$inspectComponentPreparation = $Mode -ceq 'InspectInitializationComponentPreparation'
$inspectPreparationRecovery = $Mode -ceq 'InspectInitializationComponentPreparationRecovery'
$restoreComponent = $Mode -cin @('RestoreInitializationComponentRecovery','ResumeInitializationComponentRecovery')
$restorePreparation = $Mode -cin @('RestoreInitializationComponentPreparationRecovery','ResumeInitializationComponentPreparationRecovery')
$componentMaintenance = $inspectComponentPreparation -or $inspectComponentRecovery -or $inspectPreparationRecovery -or
    $restoreComponent -or $restorePreparation -or $Mode -cin @('InspectInitializationComponent','ApplyInitializationComponent','ResumeInitializationComponent')
if ($AllowIdleEmptyEventScheduler -and (-not $componentMaintenance -or -not $ConfirmedQuietWindow)) {
    throw 'INITIALIZATION_COMPONENT_IDLE_SCHEDULER_REJECTED'
}
if (($restoreComponent -or $inspectComponentPreparation -or $restorePreparation) -and -not $ConfirmedQuietWindow) {
    throw 'INITIALIZATION_COMPONENT_MAINTENANCE_INPUT_REJECTED'
}
if ($inspectComponentRecovery) {
    if (-not $ConfirmedQuietWindow -or -not $SampleUpgradePlanPath -or $SampleUpgradePlanSha256 -cnotmatch '^[A-F0-9]{64}$') {
        throw 'INITIALIZATION_COMPONENT_RECOVERY_INPUT_REJECTED'
    }
    $sampleUpgradePlan = [IO.Path]::GetFullPath($SampleUpgradePlanPath)
    if ($sampleUpgradePlan -match '["\r\n]' -or $sampleUpgradePlan -cnotmatch '[.]json$') {
        throw 'INITIALIZATION_COMPONENT_RECOVERY_INPUT_REJECTED'
    }
} elseif ($SampleUpgradePlanPath -or $SampleUpgradePlanSha256) { throw 'INITIALIZATION_COMPONENT_RECOVERY_INPUT_REJECTED' }
if ($inspectPreparationRecovery) {
    if (-not $ConfirmedQuietWindow -or -not $SamplePreparationPlanPath -or $SamplePreparationPlanSha256 -cnotmatch '^[A-F0-9]{64}$') {
        throw 'INITIALIZATION_COMPONENT_PREPARATION_RECOVERY_INPUT_REJECTED'
    }
    $samplePreparationPlan = [IO.Path]::GetFullPath($SamplePreparationPlanPath)
    if ($samplePreparationPlan -match '["\r\n]' -or $samplePreparationPlan -cnotmatch '[.]json$') {
        throw 'INITIALIZATION_COMPONENT_PREPARATION_RECOVERY_INPUT_REJECTED'
    }
} elseif ($SamplePreparationPlanPath -or $SamplePreparationPlanSha256) { throw 'INITIALIZATION_COMPONENT_PREPARATION_RECOVERY_INPUT_REJECTED' }
if ($PSVersionTable.PSVersion.Major -ne 5 -or $PSVersionTable.PSVersion.Minor -ne 1) { throw 'AUDIT_UPGRADE_POWERSHELL_REJECTED' }
$root = [IO.Path]::GetFullPath((Split-Path -Parent $PSScriptRoot))
if ($root -cne 'F:\finance-system-1.0') { throw 'AUDIT_UPGRADE_ROOT_REJECTED' }
$java = 'F:\deve_env\java21\bin\java.exe'
$powershellExe = 'C:\Windows\System32\WindowsPowerShell\v1.0\powershell.exe'
$jar = Join-Path $root 'fms-server\target\fms-server-1.0.0-SNAPSHOT.jar'
$backup = Join-Path $root 'scripts\backup-test-database.ps1'
$credentialStore = Join-Path $root 'scripts\test-db-credential-store.ps1'
$launcher = Join-Path $root 'scripts\upgrade-tenant-audit.ps1'
$bankProtection = $Mode.EndsWith('BankAccountProtection', [StringComparison]::Ordinal)
$restoreAuditRetention = $Mode -ceq 'RestoreAuditRetention'
$retentionMaintenance = $Mode -cin @('ApplyAuditRetentionHold', 'ReleaseAuditRetentionHold',
    'ApplyAuditRetentionCleanup', 'ResumeAuditRetentionCleanup')
$auxiliaryCutover = $Mode -cin @('ApplyAuxiliaryValueNameKeys', 'ResumeAuxiliaryValueNameKeys')
$ruleUpgrade = $Mode -cin @('ApplyAuxiliaryRulePreparation', 'ResumeAuxiliaryRulePreparation',
    'ApplyAuxiliaryRuleNames', 'ResumeAuxiliaryRuleNames', 'ApplyAuxiliaryRuleDefinitions', 'ResumeAuxiliaryRuleDefinitions',
    'ApplyAuxiliaryRuleCutover', 'ResumeAuxiliaryRuleCutover')
if ($ruleUpgrade -and -not $ConfirmedQuietWindow) { throw 'AUXILIARY_RULE_QUIET_WINDOW_REQUIRED' }
if ($auxiliaryCutover -and -not $ConfirmedQuietWindow) { throw 'AUXILIARY_NAME_QUIET_WINDOW_REQUIRED' }
$projectParentCutover = $Mode -cin @('ApplyAuxiliaryProjectParent', 'ResumeAuxiliaryProjectParent')
if ($projectParentCutover -and -not $ConfirmedQuietWindow) { throw 'AUXILIARY_PROJECT_PARENT_QUIET_WINDOW_REQUIRED' }
$assetCardBasis = $Mode -cin @('ApplyAssetCardBasis', 'ResumeAssetCardBasis')
if ($assetCardBasis -and -not $ConfirmedQuietWindow) { throw 'ASSET_CARD_BASIS_QUIET_WINDOW_REQUIRED' }
$assetCardCreator = $Mode -cin @('ApplyAssetCardCreator', 'ResumeAssetCardCreator')
if ($assetCardCreator -and -not $ConfirmedQuietWindow) { throw 'ASSET_CARD_CREATOR_QUIET_WINDOW_REQUIRED' }
$firstMigrationHeader = $Mode -cin @('ApplyFirstMigrationHeader', 'ResumeFirstMigrationHeader')
if ($firstMigrationHeader -and -not $ConfirmedQuietWindow) { throw 'FIRST_MIGRATION_HEADER_QUIET_WINDOW_REQUIRED' }
$voucherFilesGroups = $Mode -cin @('ApplyVoucherAttachmentsAndGroups', 'ResumeVoucherAttachmentsAndGroups')
if ($voucherFilesGroups -and -not $ConfirmedQuietWindow) { throw 'VOUCHER_ATTACHMENTS_AND_GROUPS_QUIET_WINDOW_REQUIRED' }
$periodObligation = $Mode -cin @('ApplyPeriodObligation', 'ResumePeriodObligation')
if ($periodObligation -and -not $ConfirmedQuietWindow) { throw 'PERIOD_OBLIGATION_QUIET_WINDOW_REQUIRED' }
$voucherDraftCutover = $Mode -cin @('ApplyVoucherDraftRevision','ResumeVoucherDraftRevision')
if ($voucherDraftCutover -and -not $ConfirmedQuietWindow) { throw 'VOUCHER_DRAFT_QUIET_WINDOW_REQUIRED' }
$attachedDocumentCutover = $Mode -cin @('ApplyVoucherAttachedDocumentCount','ResumeVoucherAttachedDocumentCount')
if ($attachedDocumentCutover -and -not $ConfirmedQuietWindow) { throw 'VOUCHER_ATTACHED_DOCUMENT_QUIET_WINDOW_REQUIRED' }
$fundKeyStore = Join-Path $root 'scripts\external-signing-master-key-store.ps1'
$bankKeyNames = @('FMS_FUND_BANK_ACCOUNT_KEYS','FMS_FUND_BANK_ACCOUNT_ACTIVE_KEY_VERSION','FMS_FUND_BANK_ACCOUNT_HMAC_KEY')
$restorePasswordNames = @('FMS_AUDIT_RETENTION_RESTORE_WRITER_PASSWORD','FMS_AUDIT_RETENTION_RESTORE_READER_PASSWORD')
foreach ($value in @($InputSha256,$JarSha256,$JavaSha256)) {
    if ($value -cnotmatch '^[A-F0-9]{64}$') { throw 'AUDIT_UPGRADE_HASH_REJECTED' }
}
if ([Diagnostics.Process]::GetCurrentProcess().MainModule.FileName -ine $powershellExe) { throw 'AUDIT_UPGRADE_POWERSHELL_REJECTED' }
$boundFiles = @($java,$powershellExe,$jar,$backup,$credentialStore,$launcher)
if ($bankProtection) { $boundFiles += $fundKeyStore }
foreach ($path in $boundFiles) {
    $item = Get-Item -LiteralPath $path -Force -ErrorAction Stop
    if ($item.PSIsContainer -or ($item.Attributes -band [IO.FileAttributes]::ReparsePoint)) { throw 'AUDIT_UPGRADE_FILE_REJECTED' }
}
if ((Get-FileHash -LiteralPath $jar -Algorithm SHA256).Hash -cne $JarSha256 -or
    (Get-FileHash -LiteralPath $java -Algorithm SHA256).Hash -cne $JavaSha256) { throw 'AUDIT_UPGRADE_TOOL_CHANGED' }
$plan = [IO.Path]::GetFullPath($PlanPath)
$receipt = [IO.Path]::GetFullPath($ReceiptPath)
if ($plan -match '["\r\n]' -or $receipt -match '["\r\n]' -or $plan -notmatch '[.]json$' -or $receipt -notmatch '[.]json$') {
    throw 'AUDIT_UPGRADE_PATH_REJECTED'
}
$parts = @('TENANT_AUDIT_INSTALL_V1', $JarSha256, $JavaSha256,
    (Get-FileHash -LiteralPath $powershellExe -Algorithm SHA256).Hash,
    (Get-FileHash -LiteralPath $backup -Algorithm SHA256).Hash,
    (Get-FileHash -LiteralPath $credentialStore -Algorithm SHA256).Hash,
    (Get-FileHash -LiteralPath $launcher -Algorithm SHA256).Hash)
if ($bankProtection) { $parts += (Get-FileHash -LiteralPath $fundKeyStore -Algorithm SHA256).Hash }
$digest = [Security.Cryptography.SHA256]::Create()
try { $toolSha = [BitConverter]::ToString($digest.ComputeHash([Text.Encoding]::UTF8.GetBytes(($parts -join '|')))).Replace('-', '') }
finally { $digest.Dispose() }
. $credentialStore
$secret = $null
$fundKeys = @{}
$externalSigningKey = $null
$process = [Diagnostics.Process]::new()
$started = $false
try {
    $secret = Get-LocalMySqlAdminSecret
    if ([string]::IsNullOrEmpty($secret)) { throw 'AUDIT_UPGRADE_CREDENTIAL_REJECTED' }
    $start = [Diagnostics.ProcessStartInfo]::new()
    $start.FileName = $java
    $start.WorkingDirectory = $root
    $start.Arguments = '-Dloader.main=com.fms.tenant.TenantAuditUpgradeCommand -cp "' + $jar + '" ' +
        'org.springframework.boot.loader.launch.PropertiesLauncher ' + $Mode + ' "' + $plan + '" "' + $receipt + '" ' + $InputSha256 + ' ' + $toolSha
    if ($auxiliaryCutover -or $projectParentCutover -or $ruleUpgrade -or $periodObligation -or $assetCardBasis -or $assetCardCreator -or $firstMigrationHeader -or $voucherFilesGroups -or $voucherDraftCutover -or $attachedDocumentCutover) { $start.Arguments += ' ConfirmedQuietWindow' }
    # 仅显式测试观察取同一停写授权，普通 Apply 和 Resume 保持原参数。
    if ($ObserveInitializationComponent) { $start.Arguments += ' ConfirmedQuietWindow ObserveInitializationComponent' }
    if ($inspectComponentRecovery) { $start.Arguments += ' ConfirmedQuietWindow "' + $sampleUpgradePlan + '" ' + $SampleUpgradePlanSha256 }
    if ($inspectPreparationRecovery) { $start.Arguments += ' ConfirmedQuietWindow "' + $samplePreparationPlan + '" ' + $SamplePreparationPlanSha256 }
    if ($restoreComponent -or $inspectComponentPreparation -or $restorePreparation) { $start.Arguments += ' ConfirmedQuietWindow' }
    if ($AllowIdleEmptyEventScheduler) {
        if (-not ($restoreComponent -or $inspectComponentPreparation -or $restorePreparation -or $inspectComponentRecovery -or $inspectPreparationRecovery -or $ObserveInitializationComponent)) {
            $start.Arguments += ' ConfirmedQuietWindow'
        }
        $start.Arguments += ' AllowIdleEmptyEventScheduler'
    }
    $start.UseShellExecute = $false
    $start.CreateNoWindow = $true
    $start.RedirectStandardOutput = $true
    $start.RedirectStandardError = $true
    foreach ($name in @('JAVA_TOOL_OPTIONS','JDK_JAVA_OPTIONS','_JAVA_OPTIONS','CLASSPATH',
            'LOADER_PATH','LOADER_HOME','LOADER_CONFIG_LOCATION','LOADER_MAIN','LOADER_SYSTEM','LOADER_ARGS')) {
        [void]$start.EnvironmentVariables.Remove($name)
    }
    foreach ($name in ($bankKeyNames + @('FMS_FUND_MASTER_RECEIPT_KEY','FMS_EXTERNAL_SIGNING_MASTER_KEY'))) {
        [void]$start.EnvironmentVariables.Remove($name)
    }
    foreach ($name in $restorePasswordNames) {
        if (-not $restoreAuditRetention) {
            [void]$start.EnvironmentVariables.Remove($name)
        } elseif ([string]::IsNullOrEmpty($start.EnvironmentVariables[$name])) {
            throw 'AUDIT_UPGRADE_CREDENTIAL_REJECTED'
        }
    }
    if ($bankProtection) {
        . $fundKeyStore
        if (Test-Path -LiteralPath (Get-ExternalSigningMasterKeyStorePath)) {
            $externalSigningKey = Get-ExternalSigningMasterKey
        }
        Add-TestFundKeyEnvironment -ChildEnvironment $fundKeys -ExternalSigningKey $externalSigningKey
        foreach ($name in $bankKeyNames) {
            if (-not $fundKeys.ContainsKey($name)) { throw 'BANK_ACCOUNT_UPGRADE_KEYS_UNAVAILABLE' }
            $start.EnvironmentVariables[$name] = $fundKeys[$name]
        }
        $fundKeys.Clear()
        $externalSigningKey = $null
    }
    $start.EnvironmentVariables['MYSQL_PWD'] = $secret
    $process.StartInfo = $start
    if (-not $process.Start()) { throw 'AUDIT_UPGRADE_START_REJECTED' }
    $started = $true
    [void]$process.StartInfo.EnvironmentVariables.Remove('MYSQL_PWD')
    foreach ($name in ($bankKeyNames + $restorePasswordNames)) { [void]$process.StartInfo.EnvironmentVariables.Remove($name) }
    $stdoutTask = $process.StandardOutput.ReadToEndAsync()
    $stderrTask = $process.StandardError.ReadToEndAsync()
    $process.WaitForExit()
    $stdout = $stdoutTask.GetAwaiter().GetResult()
    $stderr = $stderrTask.GetAwaiter().GetResult()
    if ($process.ExitCode -ne 0) {
        if ($retentionMaintenance -and $stderr -cmatch '\A(TENANT_AUDIT_UPGRADE_REJECTED stage=RETENTION_STORAGE_PENDING)(?:\r?\n)?\z') {
            throw $Matches[1]
        }
        $safe = @($stderr -split '\r?\n' | Where-Object {
            $_ -cmatch '^TENANT_AUDIT_UPGRADE_REJECTED stage=(INPUT|BACKUP|DATABASE|INSPECT|PLAN|EXECUTION|GUARD|DDL|VERSION)$' -or
                ($restoreAuditRetention -and $_ -ceq 'TENANT_AUDIT_UPGRADE_REJECTED stage=RESTORE_FAILED') -or
                ($ObserveInitializationComponent -and $_ -ceq 'TENANT_AUDIT_UPGRADE_REJECTED stage=COMPONENT_OBSERVATION')
        })
        if ($safe.Count -eq 1) { throw $safe[0] }
        throw 'AUDIT_UPGRADE_FAILED'
    }
    if ((Get-FileHash -LiteralPath $jar -Algorithm SHA256).Hash -cne $JarSha256 -or
        (Get-FileHash -LiteralPath $java -Algorithm SHA256).Hash -cne $JavaSha256) { throw 'AUDIT_UPGRADE_FAILED' }
    if ($retentionMaintenance) { throw 'AUDIT_UPGRADE_OUTPUT_REJECTED' }
    $lines = @($stdout -split '\r?\n' | Where-Object { $_ })
    if ($restoreAuditRetention) {
        if ($stdout -cnotmatch '\AretentionStage=RESTORED unresolvedEvents=0\r?\nTENANT_AUDIT_UPGRADE_OK(?:\r?\n)?\z') {
            throw 'AUDIT_UPGRADE_OUTPUT_REJECTED'
        }
    } elseif ($Mode -cin @('ApplyAuditRetention', 'ResumeAuditRetention')) {
        if ($stdout -cnotmatch '\AretentionStage=(?:NO_ELIGIBLE_EVENTS|VERIFIED|CONFIRMED) unresolvedEvents=(?:0|[1-9][0-9]*)\r?\nTENANT_AUDIT_UPGRADE_OK(?:\r?\n)?\z') {
            throw 'AUDIT_UPGRADE_OUTPUT_REJECTED'
        }
    } else {
        $isInspect = $Mode.StartsWith('Inspect', [StringComparison]::Ordinal)
        if ($lines.Count -ne $(if ($isInspect) { 2 } else { 1 }) -or
            $lines[-1] -cne 'TENANT_AUDIT_UPGRADE_OK' -or
            ($isInspect -and $lines[0] -cnotmatch '^planSha256=[A-F0-9]{64}$')) { throw 'AUDIT_UPGRADE_OUTPUT_REJECTED' }
    }
    $lines
} finally {
    if ($started -and -not $process.HasExited) { $process.Kill(); [void]$process.WaitForExit(5000) }
    $process.Dispose()
    $fundKeys.Clear()
    $externalSigningKey = $null
    $secret = $null
}
