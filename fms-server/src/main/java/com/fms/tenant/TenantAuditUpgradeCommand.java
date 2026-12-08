package com.fms.tenant;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.fund.BankAccountUpgradeRows;
import com.fms.notice.NoticeType;
import com.fms.tenant.AuditRetentionConfirmationAudit.FailureReason;
import com.fms.tenant.AuditRetentionRecoveryReceipt.FailureStage;
import com.fms.tenant.AuditRetentionRecoveryReceipt.VerifiedRestoreFailure;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.jar.JarFile;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

/** 固定 finance_test 具名结构维护入口；各用途使用独立计划，不接受任意表或 SQL。 */
public final class TenantAuditUpgradeCommand {
    private static final Path ROOT = Path.of("F:/finance-system-1.0").toAbsolutePath().normalize();
    private static final Path JAR = ROOT.resolve("fms-server/target/fms-server-1.0.0-SNAPSHOT.jar");
    private static final Path JAVA = Path.of("F:/deve_env/java21/bin/java.exe").toAbsolutePath().normalize();
    private static final Path POWERSHELL = Path.of("C:/Windows/System32/WindowsPowerShell/v1.0/powershell.exe").toAbsolutePath().normalize();
    private static final String KIND = "TENANT_AUDIT_SCHEMA_TO_1_1_4";
    private static final String SOURCE = "V1_1_3__audit_event_source_identity.sql";
    private static final String SOURCE_SHA = "9CA4B80B9EE442F49AB19076704C2E53F81668769A855969078156B50D735AD3";
    private static final String TARGET = "V1_1_4__audit_event_schema_version.sql";
    private static final String TARGET_SHA = "249F5C188B5E5DBBD37AD397AA8C8B28A4E31D88B6A6F18FB3EAD2D941BA5DAE";
    private static final String ARCHIVE_KIND = "TENANT_AUDIT_ARCHIVE_TO_1_1_5";
    private static final String ARCHIVE_SOURCE = "V1_1_5__audit_archive.sql";
    private static final String ARCHIVE_SHA = "3243626161A3903FFC762509191E736EC2995C8CAC20BFBE864F5D71FA0E8BE1";
    private static final List<String> ARCHIVE_TABLES = List.of("audit_archive_batch", "audit_archive_object", "audit_archive_index", "audit_archive_pin");
    private static final List<String> ARCHIVE_STEPS = List.of("BATCH_STARTED", "BATCH_DONE", "OBJECT_STARTED", "OBJECT_DONE",
        "INDEX_STARTED", "INDEX_DONE", "PIN_STARTED", "PIN_DONE", "VERSION_STARTED", "VERSION_DONE");
    private static final List<String> COMBINATION_UPGRADE_STEPS = List.of("COMBINATION_STARTED", "COMBINATION_DONE",
        "VALUE_STARTED", "VALUE_DONE", "VERSION_STARTED", "VERSION_DONE");
    private static final TableUpgrade ARCHIVE_UPGRADE = new TableUpgrade(ARCHIVE_KIND,
        TenantTableDefinitionSources.AUDIT_ARCHIVE, ARCHIVE_SOURCE, ARCHIVE_SHA, "audit-archive-upgrade-journal-",
        ARCHIVE_TABLES, ARCHIVE_STEPS, List.of("audit_event", "audit_identity_guard"), List.of());
    private static final TableUpgrade VOUCHER_COMBINATION_UPGRADE = new TableUpgrade("TENANT_VOUCHER_COMBINATION_TO_1_1_15",
        TenantTableDefinitionSources.VOUCHER_ENTRY_COMBINATION, "V1_1_15__voucher_entry_combination.sql",
        "4156CB4F62B1659E2ABBD55576244C05F94BDF5091AA850A84E1686663933135", "voucher-combination-upgrade-journal-",
        List.of("voucher_entry_combination", "voucher_entry_combination_value"), COMBINATION_UPGRADE_STEPS,
        List.of("voucher_entry"), List.of("sql/templates/voucher_core_v1.sql", TenantTableDefinitionSources.VOUCHER_CREATOR));
    private static final TableUpgrade INITIAL_BALANCE_COMBINATION_UPGRADE = new TableUpgrade("TENANT_INITIAL_BALANCE_COMBINATION_TO_1_1_17",
        TenantTableDefinitionSources.INITIAL_BALANCE_COMBINATION, "V1_1_17__initial_balance_combination.sql",
        "2F9125469F9BCDDE6785F1B76B215B3491EABEF642EBBB3B8B65E7011149B8F2", "initial-balance-combination-upgrade-journal-",
        List.of("initial_balance_combo", "initial_balance_combo_value"), COMBINATION_UPGRADE_STEPS,
        List.of("initial_balance"), List.of("sql/templates/initial_balance_v1.sql", TenantTableDefinitionSources.INITIAL_BALANCE_DIRECTION));
    private static final TableUpgrade VOUCHER_CORRECTION_UPGRADE = new TableUpgrade("TENANT_VOUCHER_CORRECTION_TO_1_1_18",
        TenantTableDefinitionSources.VOUCHER_CORRECTION, "V1_1_18__voucher_correction.sql",
        "3B2992ADB187FD6806F5D8AD78D30D12FD0CD175862B76774855D202ACACC223", "voucher-correction-upgrade-journal-",
        List.of("voucher_correction", "voucher_correction_range"),
        List.of("CORRECTION_STARTED", "CORRECTION_DONE", "RANGE_STARTED", "RANGE_DONE", "VERSION_STARTED", "VERSION_DONE"),
        List.of("voucher", "voucher_entry", "voucher_entry_combination", "voucher_entry_combination_value"),
        List.of("sql/templates/voucher_core_v1.sql", TenantTableDefinitionSources.VOUCHER_CREATOR,
            TenantTableDefinitionSources.VOUCHER_ENTRY_COMBINATION));
    private static final TableUpgrade BUSINESS_NUMBER_UPGRADE = new TableUpgrade("TENANT_BUSINESS_NUMBER_TO_1_1_20",
        TenantTableDefinitionSources.BUSINESS_NUMBER_RESERVATION, "V1_1_20__business_number_reservation.sql",
        "948FF12613329043905A102ABB121E90B6D1450785D8AFAD405E6A093B4B4876", "business-number-upgrade-journal-",
        List.of("business_number_reservation"),
        List.of("RESERVATION_STARTED", "RESERVATION_DONE", "VERSION_STARTED", "VERSION_DONE"),
        List.of("voucher"), List.of("sql/templates/voucher_core_v1.sql", TenantTableDefinitionSources.VOUCHER_EVER_POSTED));
    private static final TableUpgrade USER_EXPORT_UPGRADE = new TableUpgrade("TENANT_USER_EXPORT_TO_1_1_22",
        TenantTableDefinitionSources.USER_EXPORT, "V1_1_22__user_export.sql",
        "DEFA4FF00A4CF8CEF83ABCA0185E777ECE5C50F879CD017FAF3D1F4B3E0E20DC", "user-export-upgrade-journal-",
        List.of("user_export"), List.of("EXPORT_STARTED", "EXPORT_DONE", "VERSION_STARTED", "VERSION_DONE"),
        List.of(), List.of());
    private static final TableUpgrade BUSINESS_IMPORT_BATCH_UPGRADE = new TableUpgrade("TENANT_BUSINESS_IMPORT_BATCH_TO_1_1_28",
        TenantTableDefinitionSources.BUSINESS_IMPORT_BATCH, "V1_1_28__business_import_batch.sql",
        "4B40E48B97EDE22E914A42A73915070213BBF30973D03DE9E8EB98531C05A569", "business-import-batch-upgrade-journal-",
        List.of("business_import_batch"), List.of("BATCH_TABLE_STARTED", "BATCH_TABLE_DONE", "VERSION_STARTED", "VERSION_DONE"),
        List.of(), List.of(TenantTableDefinitionSources.BANK_ACCOUNT_PROTECTION));
    // 只在已安装首次迁移主档且到达 1.1.39 的企业追加空表。原年度事实与余额纳入保全范围，
    // 原计划的创建见证与实际结构吻合后才允许中断续跑及登记版本，不从旧金额推断用途事实。
    private static final TableUpgrade MIGRATION_SUPPLEMENT_UPGRADE = new TableUpgrade("TENANT_MIGRATION_SUPPLEMENT_TO_1_1_40",
        TenantTableDefinitionSources.MIGRATION_SUPPLEMENT_SOURCE, TenantTableDefinitionSources.MIGRATION_SUPPLEMENT_VERSION,
        TenantTableDefinitionSources.MIGRATION_SUPPLEMENT_SHA256, "migration-supplement-upgrade-journal-",
        List.of("migration_supplement"), List.of("SUPPLEMENT_STARTED", "SUPPLEMENT_DONE", "VERSION_STARTED", "VERSION_DONE"),
        List.of(TenantTableDefinitionSources.FIRST_MIGRATION_TABLE),
        List.of(TenantTableDefinitionSources.FIRST_MIGRATION_SOURCE, TenantTableDefinitionSources.VOUCHER_FILES_GROUPS_SOURCE));
    private static final TableUpgrade ASSET_LABEL_UPGRADE = new TableUpgrade("TENANT_ASSET_LABEL_TO_1_1_41",
        TenantTableDefinitionSources.ASSET_LABEL_SOURCE, TenantTableDefinitionSources.ASSET_LABEL_VERSION,
        TenantTableDefinitionSources.ASSET_LABEL_SHA256, "asset-label-upgrade-journal-",
        List.of("asset_label_record"), List.of("TABLE_STARTED", "TABLE_DONE", "VERSION_STARTED", "VERSION_DONE"),
        List.of(), List.of(TenantTableDefinitionSources.MIGRATION_SUPPLEMENT_SOURCE));
    // 两张表逐一记录创建见证。登记1.1.42前须核旧08绑定表原生结构，升级本身不改旧绑定。
    private static final TableUpgrade RULE_MAPPING_UPGRADE = new TableUpgrade("TENANT_RULE_MAPPING_TO_1_1_42",
        TenantTableDefinitionSources.RULE_MAPPING_SOURCE, TenantTableDefinitionSources.RULE_MAPPING_VERSION,
        TenantTableDefinitionSources.RULE_MAPPING_SHA256, "rule-mapping-upgrade-journal-",
        List.of("accounting_rule_version", "accounting_mapping_version"),
        List.of("RULE_STARTED", "RULE_DONE", "MAPPING_STARTED", "MAPPING_DONE", "VERSION_STARTED", "VERSION_DONE"),
        List.of("accounting_period_rule"), List.of(TenantPeriodObligationSchema.SOURCE, TenantTableDefinitionSources.ASSET_LABEL_SOURCE));
    private static final TableUpgrade FEEDBACK_UPGRADE = new TableUpgrade("TENANT_FEEDBACK_TO_1_1_43",
        TenantTableDefinitionSources.FEEDBACK_SOURCE, TenantTableDefinitionSources.FEEDBACK_VERSION,
        TenantTableDefinitionSources.FEEDBACK_SHA256, "tenant-feedback-upgrade-journal-",
        List.of("feedback"), List.of("FEEDBACK_STARTED", "FEEDBACK_DONE", "VERSION_STARTED", "VERSION_DONE"),
        List.of("accounting_rule_version", "accounting_mapping_version"), List.of(TenantTableDefinitionSources.RULE_MAPPING_SOURCE));
    // 逐表见证只承接本次升级所建的空表。旧共享来源、凭据及模型缺少同企归属证明，不能作为种子。
    private static final TableUpgrade EXTERNAL_SYSTEM_UPGRADE = new TableUpgrade("TENANT_EXTERNAL_SYSTEM_TO_1_1_44",
        TenantTableDefinitionSources.EXTERNAL_SYSTEM_SOURCE, TenantTableDefinitionSources.EXTERNAL_SYSTEM_VERSION,
        TenantTableDefinitionSources.EXTERNAL_SYSTEM_SHA256, "external-system-upgrade-journal-",
        List.of("external_system", "external_credential", "external_type_version"),
        List.of("SYSTEM_STARTED", "SYSTEM_DONE", "CREDENTIAL_STARTED", "CREDENTIAL_DONE",
            "TYPE_VERSION_STARTED", "TYPE_VERSION_DONE", "VERSION_STARTED", "VERSION_DONE"),
        List.of("feedback"), List.of(TenantTableDefinitionSources.FEEDBACK_SOURCE));
    // 生成链只新增空表。完成前保有的单凭证快照及期间命令保持原物理身份和原历史。
    private static final TableUpgrade ACCOUNTING_GENERATION_UPGRADE = new TableUpgrade("TENANT_ACCOUNTING_GENERATION_TO_1_1_46",
        TenantTableDefinitionSources.ACCOUNTING_GENERATION_SOURCE, TenantTableDefinitionSources.ACCOUNTING_GENERATION_VERSION,
        TenantTableDefinitionSources.ACCOUNTING_GENERATION_SHA256, "accounting-generation-upgrade-journal-",
        List.of("accounting_event_generation", "accounting_generation_item"),
        List.of("EVENT_STARTED", "EVENT_DONE", "ITEM_STARTED", "ITEM_DONE", "VERSION_STARTED", "VERSION_DONE"),
        List.of("fixed_asset", "accounting_rule_version", "accounting_mapping_version",
            "accounting_period_close_command", "voucher_generation_snapshot"),
        List.of(TenantTableDefinitionSources.ASSET_CREATOR_SOURCE, TenantTableDefinitionSources.RULE_MAPPING_SOURCE,
            TenantPeriodObligationSchema.SOURCE));
    // 1.1.1 是原组件表定义。已安装至 1.1.46 的企业本次补建成功后才登记真实完成时间。
    private static final TableUpgrade INITIALIZATION_COMPONENT_UPGRADE = new TableUpgrade(
        "TENANT_INITIALIZATION_COMPONENT_FROM_1_1_46", TenantTableDefinitionSources.INITIALIZATION_COMPONENTS,
        Path.of(TenantTableDefinitionSources.INITIALIZATION_COMPONENTS).getFileName().toString(),
        "DA4FA3B4DB69670BD7CAABD932CEE73FFACEBEB627F2931BFE649CFC253C4288",
        "initialization-component-upgrade-journal-", List.of("initialization_component"),
        List.of("COMPONENT_STARTED", "COMPONENT_DONE", "VERSION_STARTED", "VERSION_DONE"),
        List.of("accounting_event_generation", "accounting_generation_item"),
        List.of(TenantTableDefinitionSources.ACCOUNTING_GENERATION_SOURCE));
    // OPS09-146 合成样本以 008 的 65 份版本声明为前态，摘要不含安装时刻。
    private static final String COMPONENT_SAMPLE_VERSION_SET_SHA256 =
        "26F0E77A574A62C2127ABBB7B9C673167D44D46C72ACE59013B881A2B0EBFDDF";
    private static final String COMPONENT_SAMPLE_CODE = "OPS09L146A";
    private static final String COMPONENT_SAMPLE_CATALOG_SHA256 =
        "BEAC8F78D161A3010CC9502631FE8EEA136F81113FFABD45613553A4CD2A0884";
    private static final String COMPONENT_SAMPLE_TABLE_SET_SHA256 =
        "BBE54032C690A5104099304D3B228170C33491E09FF5CC5D508B0DB9C8FB924A";
    private static final String COMPONENT_PREPARATION_KIND = "TENANT_INITIALIZATION_COMPONENT_SAMPLE_S0";
    private static final String COMPONENT_PREPARATION_RECOVERY_KIND = "TENANT_INITIALIZATION_COMPONENT_SAMPLE_S0_RECOVERY";
    private static final String COMPONENT_RECOVERY_KIND = "TENANT_INITIALIZATION_COMPONENT_SAMPLE_RECOVERY";
    private static final String COMPONENT_RECOVERY_DROP = "DROP TABLE `${tenant_code}_initialization_component`";
    private static final TableUpgrade COMPONENT_RECOVERY = new TableUpgrade(COMPONENT_RECOVERY_KIND,
        INITIALIZATION_COMPONENT_UPGRADE.migrationSource(), INITIALIZATION_COMPONENT_UPGRADE.versionName(),
        INITIALIZATION_COMPONENT_UPGRADE.sha(), "initialization-component-recovery-journal-", List.of("initialization_component"),
        List.of("VERSION_REMOVAL_STARTED", "VERSION_REMOVAL_DONE", "TABLE_REMOVAL_STARTED", "TABLE_REMOVAL_DONE"),
        List.of(), List.of());
    private static final Pattern ENTERPRISE_MIGRATION_VERSION = Pattern.compile("V1_1_([0-9]+)__.+", Pattern.CASE_INSENSITIVE);
    private static final String IDENTITY_KIND = "PUBLIC_IDENTITY_KEYS_AND_QUALIFICATION_V1";
    private static final String NOTICE_KIND = "TENANT_NOTICE_SOURCE_TO_1_1_13";
    private static final String SUBJECT_KIND = "TENANT_SUBJECT_IDENTITY_TO_1_1_14";
    private static final String SUBJECT_VERSION = "V1_1_14__subject_identity.sql";
    private static final String SUBJECT_TEMPLATE = "accounting_subject_v1.sql";
    private static final String SUBJECT_LEGACY_TEMPLATE_SHA = "9F92E27225C6395985D216A9704DD8F48B0B82180E4A2CC9787A6AF9494DF869";
    private static final String SUBJECT_LEGACY_NATIVE_SHA = "EE28C7D0D1A5CA867574918C9F57CE7CA57B9BC196EC7D3856FE37BE158A2992";
    private static final List<String> SUBJECT_COLUMNS = List.of("subject_id", "stable_subject_id", "inherited_from_subject_id",
        "inherited_from_revision", "content_revision");
    private static final List<String> SUBJECT_KEYS = List.of("uk_subject_id", "uk_subject_stable_version", "idx_subject_inherited");
    private static final List<String> COLUMN_UPGRADE_STEPS = List.of("SCHEMA", "VERSION");
    private static final String VOUCHER_BEFORE_EVER_POSTED_TEMPLATE_SHA =
        "4F3667F2C9D0CA4545456BA5F76C46176C698AEDE61B22DF6B44A5667BD6F9F6";
    private static final String VOUCHER_EVER_POSTED_VERSION = "V1_1_19__voucher_ever_posted.sql";
    private static final String VOUCHER_EVER_POSTED_SHA = "0E3965EF43FF00E45DC127D2DAB2EE9473FF87D7C03FD3592D2CE6A3182C982E";
    private static final String VOUCHER_EVER_POSTED_TEMPLATE_SHA = "BC600CB1B5D52DA983F02BB5C46095D58A82D3CC15AC9ABE8F9957796FFF9995";
    private static final String VOUCHER_FORMAL_SEQUENCE_VERSION = "V1_1_21__voucher_formal_sequence.sql";
    private static final String VOUCHER_FORMAL_SEQUENCE_SHA = "E7D9A3A8B75C28547D0212F6665AF9F608EE2E2DE88C3C4968FC2F8A8F1B4CFF";
    private static final ColumnUpgrade SUBJECT_UPGRADE = new ColumnUpgrade(SUBJECT_KIND, "accounting_subject",
        TenantTableDefinitionSources.SUBJECT_IDENTITY, SUBJECT_VERSION, SUBJECT_TEMPLATE, SUBJECT_LEGACY_TEMPLATE_SHA,
        SUBJECT_LEGACY_NATIVE_SHA, "year,version_code,subject_code", "subject-identity-upgrade-journal-",
        SUBJECT_COLUMNS, java.util.Collections.nCopies(5, "BIGINT"),
        java.util.Collections.nCopies(5, "bigint(?:\\(20\\))? DEFAULT NULL"), SUBJECT_KEYS,
        List.of("ADD UNIQUE KEY uk_subject_id (subject_id)",
            "ADD UNIQUE KEY uk_subject_stable_version (year, version_code, stable_subject_id)",
            "ADD KEY idx_subject_inherited (inherited_from_subject_id)"),
        List.of("UNIQUE KEY `uk_subject_id` (`subject_id`)",
            "UNIQUE KEY `uk_subject_stable_version` (`year`,`version_code`,`stable_subject_id`)",
            "KEY `idx_subject_inherited` (`inherited_from_subject_id`)"));
    private static final String SUBJECT_BEFORE_LIFECYCLE_TEMPLATE_SHA = "0836A36F13CB65DBE5421A5A58DA63894D4137DFC204E8F5BFE85F5B534A37D0";
    private static final String SUBJECT_LIFECYCLE_VERSION = "V1_1_29__subject_version_lifecycle.sql";
    private static final String SUBJECT_LIFECYCLE_SHA = "474B6B2E99C2B1B0E28CC7E98AE175E0DEEABE16EA68B3AFA75EEB5DB0AA2DFF";
    private static final ColumnUpgrade SUBJECT_LIFECYCLE_UPGRADE = new ColumnUpgrade(
        "TENANT_SUBJECT_LIFECYCLE_TO_1_1_29", "accounting_subject_version", TenantTableDefinitionSources.SUBJECT_LIFECYCLE,
        SUBJECT_LIFECYCLE_VERSION, SUBJECT_TEMPLATE, SUBJECT_BEFORE_LIFECYCLE_TEMPLATE_SHA,
        "477F7001CC443F679E3481FCA4C0E18D0B322BC3B21A444ED3363A00250F5DA8",
        "version_code", "subject-lifecycle-upgrade-journal-", List.of("lifecycle_status"), List.of("VARCHAR(16)"),
        List.of("varchar\\(16\\)(?: COLLATE utf8mb4_unicode_ci)? DEFAULT NULL"), List.of(), List.of(), List.of());
    private static final String SUBJECT_LIFECYCLE_TEMPLATE_SHA = "6B7C3E438E45AC040464E74BEAFADF549466379C700EE1959942CB8B8056018F";
    private static final String SUBJECT_CODE_RETIRED_SHA = "21CD14F7212EFB44B4ED996964A298493D0EEBBC7590741D6C4F58B35D26B168";
    private static final ColumnUpgrade SUBJECT_CODE_RETIRED_UPGRADE = new ColumnUpgrade(
        "TENANT_SUBJECT_CODE_RETIRED_TO_1_1_32", "accounting_subject_version", TenantTableDefinitionSources.SUBJECT_CODE_RETIRED,
        "V1_1_32__subject_version_code_retired.sql", SUBJECT_TEMPLATE, SUBJECT_LIFECYCLE_TEMPLATE_SHA,
        null, "version_code", "subject-code-retired-journal-", List.of("code_retired"), List.of("TINYINT UNSIGNED"),
        List.of("tinyint(?:\\(3\\))? unsigned NOT NULL DEFAULT (?:'0'|0)"), List.of(), List.of(), List.of());
    private static final String PROJECT_PARENT_SHA = "76663F8A27E07CB71E81C48329E52C9E5344E1724BA5CBFE7B842CEACCDD860E";
    private static final ColumnUpgrade PROJECT_PARENT_UPGRADE = new ColumnUpgrade(
        "TENANT_AUXILIARY_PROJECT_PARENT_TO_1_1_31", "auxiliary_value", TenantTableDefinitionSources.AUXILIARY_PROJECT_PARENT,
        "V1_1_31__auxiliary_project_parent.sql", AuxiliaryNameUpgrade.TEMPLATE, AuxiliaryNameUpgrade.TEMPLATE_SHA,
        null, "value_id", "auxiliary-project-parent-journal-", List.of("project_parent_value_id"), List.of("BIGINT"),
        List.of("bigint(?:\\(20\\))? DEFAULT NULL"), List.of("idx_project_parent_value"),
        List.of("ADD KEY idx_project_parent_value (project_parent_value_id)"),
        List.of("KEY `idx_project_parent_value` (`project_parent_value_id`)"));
    private static final ColumnUpgrade INITIAL_BALANCE_DIRECTION_UPGRADE = new ColumnUpgrade(
        "TENANT_INITIAL_BALANCE_DIRECTION_TO_1_1_16", "initial_balance",
        TenantTableDefinitionSources.INITIAL_BALANCE_DIRECTION, "V1_1_16__initial_balance_direction.sql",
        "initial_balance_v1.sql", "E6DD7E5A4308C98FEB73A4F6F238D26FA03484BF2F9A98B4C3C4A4AEFC218357",
        "3F81B075E7AF258BB28CD264D76B2AA4C16453BDE4E1564ADCC4083B4D47AA1A",
        "year,period_id,subject_code", "initial-balance-direction-upgrade-journal-",
        List.of("balance_direction", "amount_text"), List.of("VARCHAR(8)", "LONGTEXT"),
        List.of("varchar\\(8\\)(?: COLLATE utf8mb4_0900_as_cs)? DEFAULT NULL",
            "longtext(?: COLLATE utf8mb4_0900_as_cs)?(?: DEFAULT NULL)?"), List.of(), List.of(), List.of());
    private static final ColumnUpgrade VOUCHER_EVER_POSTED_UPGRADE = new ColumnUpgrade(
        "TENANT_VOUCHER_EVER_POSTED_TO_1_1_19", "voucher", TenantTableDefinitionSources.VOUCHER_EVER_POSTED,
        VOUCHER_EVER_POSTED_VERSION, "voucher_core_v1.sql", VOUCHER_BEFORE_EVER_POSTED_TEMPLATE_SHA,
        null, "voucher_id", "voucher-ever-posted-upgrade-journal-", List.of("ever_posted"),
        List.of("TINYINT UNSIGNED"), List.of("tinyint(?:\\(3\\))? unsigned DEFAULT NULL"), List.of(), List.of(), List.of());
    private static final String VOUCHER_SEQUENCE_TEMPLATE_SHA = "FD104E3A5F930BF1689B61AA68EC0FD2612D77988247C76FDE69DDA90E9FB617";
    private static final String VOUCHER_DRAFT_SHA = "1EA0343FE1B84590F719F190043DF75A31227B897FD05B3256EA9B7857665C8B";
    private static final ColumnUpgrade VOUCHER_DRAFT_UPGRADE = new ColumnUpgrade(
        "TENANT_VOUCHER_DRAFT_REVISION_TO_1_1_35", "voucher", TenantTableDefinitionSources.VOUCHER_DRAFT_REVISION,
        "V1_1_35__voucher_draft_revision.sql", "voucher_core_v1.sql", VOUCHER_SEQUENCE_TEMPLATE_SHA,
        "07ABB40EB4341338841EC6550BD9BE0A4A075085D20BA5105EF17122E14B775F",
        "voucher_id", "voucher-draft-revision-journal-", List.of("draft_revision", "manual_origin_verified"),
        List.of("BIGINT", "TINYINT UNSIGNED"),
        List.of("bigint(?:\\(20\\))? NOT NULL DEFAULT (?:'1'|1)", "tinyint(?:\\(3\\))? unsigned DEFAULT NULL"),
        List.of(), List.of(), List.of());
    private static final String VOUCHER_DRAFT_TEMPLATE_SHA = "759621A067E71AE532A4DF98E933901CAC09FA44C9279D27D38D0D1803E41D71";
    private static final String VOUCHER_ATTACHMENT_SHA = "E1C36C93DF25B5CDD1D444DB6010ABD3C9DA23087BA7EAA40E82C16E8AF4604C";
    private static final ColumnUpgrade VOUCHER_ATTACHMENT_UPGRADE = new ColumnUpgrade(
        "TENANT_VOUCHER_ATTACHED_DOCUMENT_COUNT_TO_1_1_36", "voucher", TenantTableDefinitionSources.VOUCHER_ATTACHED_DOCUMENT_COUNT,
        "V1_1_36__voucher_attached_document_count.sql", "voucher_core_v1.sql", VOUCHER_DRAFT_TEMPLATE_SHA,
        null, "voucher_id", "voucher-attached-document-count-journal-", List.of("attached_document_count"),
        List.of("SMALLINT UNSIGNED"), List.of("smallint(?:\\(5\\))? unsigned DEFAULT NULL"), List.of(), List.of(), List.of());
    private static final ColumnUpgrade VOUCHER_FORMAL_SEQUENCE_UPGRADE = new ColumnUpgrade(
        "TENANT_VOUCHER_FORMAL_SEQUENCE_TO_1_1_21", "voucher", TenantTableDefinitionSources.VOUCHER_FORMAL_SEQUENCE,
        VOUCHER_FORMAL_SEQUENCE_VERSION, "voucher_core_v1.sql", VOUCHER_EVER_POSTED_TEMPLATE_SHA,
        null, "voucher_id", "voucher-formal-sequence-upgrade-journal-", List.of("voucher_type_id", "sequence_no"),
        List.of("VARCHAR(64)", "INT"), List.of("varchar\\(64\\)(?: COLLATE utf8mb4_0900_as_cs)? DEFAULT NULL", "int(?:\\(11\\))? DEFAULT NULL"),
        List.of("uk_voucher_formal_sequence"), List.of("ADD UNIQUE KEY uk_voucher_formal_sequence (period_id, voucher_type_id, sequence_no)"),
        List.of("UNIQUE KEY `uk_voucher_formal_sequence` (`period_id`,`voucher_type_id`,`sequence_no`)"));
    // 旧模板和规范化后的 user 原生结构摘要取自 SRC-20261124-003 已封存的同版来源及参照。
    private static final ColumnUpgrade MEMBER_REVISION_UPGRADE = new ColumnUpgrade(
        "TENANT_MEMBER_REVISION_TO_1_1_23", "user", TenantTableDefinitionSources.MEMBER_REVISION,
        "V1_1_23__member_revision.sql", "p1_tenant_tables_template.sql",
        "CBE33F749756DECFB0B01E37C4D81D8AE8D81E225D67FD6DB9AB9041FB4455E4",
        "4975951C9F3ADB5863A03414295EA00BB9BC9A9B58EA5D5B197195884B1A6D8E",
        "user_id", "member-revision-upgrade-journal-", List.of("member_revision"), List.of("BIGINT"),
        List.of("bigint(?:\\(20\\))? NOT NULL DEFAULT (?:'1'|1)"), List.of(), List.of(), List.of());
    // 同一模板在 1.1.23 仅增加成员修订；1.1.24 再增加角色备注。
    private static final String MEMBER_REVISION_TEMPLATE_SHA = "31D3CB5A2953EA175E209FA0185A83BFF0A8F59848AFD40C7CA043E2F8026DF7";
    private static final ColumnUpgrade ROLE_REMARK_UPGRADE = new ColumnUpgrade(
        "TENANT_ROLE_REMARK_TO_1_1_24", "role", TenantTableDefinitionSources.ROLE_REMARK,
        "V1_1_24__role_remark.sql", "p1_tenant_tables_template.sql", MEMBER_REVISION_TEMPLATE_SHA,
        "BC1E800E840770ABCA7C590DDE9431E55D9BADA5ECE11D91E7E32309ADC6A3D4",
        "id", "role-remark-upgrade-journal-", List.of("remark"), List.of("LONGTEXT"),
        List.of("longtext(?: DEFAULT NULL)?"), List.of(), List.of(), List.of());
    private static final ColumnUpgrade PRINT_VERSION_UPGRADE = new ColumnUpgrade(
        "TENANT_PRINT_VERSIONS_TO_1_1_25", "print_template", TenantTableDefinitionSources.PRINT_VERSIONS,
        "V1_1_25__print_template_versions.sql", "print_template_v1.sql",
        "267DFB86645EF93303066ACD92819313E81A150DD372F5936EA87436E8998460",
        "C60BE6FD3CC102683539D429078C1F7E96E7EB7C3B454CDAD1A7C59ABF809D7B", "id", "print-version-upgrade-journal-",
        List.of("revision","current_version_id","source_domain","source_template_id","source_version_id"),
        List.of("BIGINT","BIGINT","VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin","BIGINT","BIGINT"),
        List.of("bigint(?:\\(20\\))? NOT NULL DEFAULT (?:'1'|1)", "bigint(?:\\(20\\))? DEFAULT NULL",
            "varchar\\(16\\) CHARACTER SET ascii COLLATE ascii_bin DEFAULT NULL", "bigint(?:\\(20\\))? DEFAULT NULL",
            "bigint(?:\\(20\\))? DEFAULT NULL"), List.of(), List.of(), List.of());
    private static final String PRINT_VERSION_MIGRATION_SHA = "5DA917AF079C7FFFCEF23DE91129B2F003469410D5CFDD4B3EC6B9B4229AB1A5";
    private static final String FUND_MASTER_MIGRATION_SHA = "B90BF9B2B6436633DA42398CBEC8EBA5E47225391919FB546988275B2B5A08EA";
    // 变更前的 P4 模板及两张表的已采集原生结构。升级后结构必须来自当前目录的实际采集。
    private static final ColumnUpgrade FUND_ACCOUNT_UPGRADE = fundMasterColumn("fund_account",
        "536975F268A2EEDEA55CBFEE2104DBC06D2D006A453BEF4EE8173DEDB68A4CCE");
    private static final ColumnUpgrade SETTLEMENT_METHOD_UPGRADE = fundMasterColumn("settlement_method",
        "EF4AAD6CDA84FCC0740DE80961E40E3A028BF063FDA65D73BB7B2C9BBB7F8116");
    private static ColumnUpgrade fundMasterColumn(String table, String oldNativeSha) {
        return new ColumnUpgrade("TENANT_FUND_MASTER_TO_1_1_26", table, TenantTableDefinitionSources.FUND_MASTER_REQUEST,
            "V1_1_26__fund_master_request.sql", "p4_tenant_tables_template.sql",
            "C6A982154DFC073D19759C1015BA8476740DA2469A430EB977F75DB153EADB8F", oldNativeSha,
            "id", "fund-master-upgrade-journal-", List.of("revision"), List.of("BIGINT"),
            List.of("bigint(?:\\(20\\))? NOT NULL DEFAULT (?:'1'|1)"), List.of(), List.of(), List.of());
    }
    private static final String NOTICE_VERSION = "V1_1_6__notice_reliable_delivery.sql";
    private static final String VOUCHER_VERSION = "V1_1_7__voucher_creator_identity.sql";
    private static final String WECOM_VERSION = "V1_1_8__wecom_source_identity_epoch.sql";
    private static final String PERIOD_COMMAND_VERSION = "V1_1_9__period_close_command.sql";
    private static final String ROLE_REVISION_VERSION = "V1_1_10__role_revision.sql";
    private static final String CHANNEL_PREFERENCE_VERSION = "V1_1_11__notice_channel_preference.sql";
    private static final String WECOM_REVIEW_VERSION = "V1_1_12__wecom_binding_review.sql";
    private static final String WECOM_BUDGET_VERSION = "V1_1_13__wecom_first_verification_budget.sql";
    private static final String WECOM_BASE_VERSION = "V1_1_2__wecom_configuration.sql";
    private static final String VOUCHER_TEMPLATE = "voucher_core_v1.sql";
    private static final String WECOM_TEMPLATE = "wecom_config_v1.sql";
    // 直接承接旧70表原生参照和该版原模板的已保存摘要，不为新增表制造参照。
    private static final String VOUCHER_LEGACY_TEMPLATE_SHA = "23C58B3F1B9E84912D8E1D2B7423F1DFC6D7002A2FC28EB948538C88A62FEC84";
    private static final Map<String,String> VOUCHER_LEGACY_NATIVE_SHA = Map.of(
        "voucher", "E48A636A6746FB617534DF95598820A2D705F27CFFC6909E9AEF7B7D4901FABF",
        "voucher_entry_template", "04D033C6588BE3263B5E0F2BEEE70E95F5AF82F3D2F8316E34FAC974DCAA4243");
    private static final List<String> NOTICE_TABLES = List.of("notice_event_intent", "notice_recipient_receipt",
        "notice_channel_task", "notice_delivery_attempt");
    private static final String TEMPLATE = "audit_v1.sql";
    private static final String TARGET_TEMPLATE_SHA = "A5E3B83CC8A0D48CFBE42FF26BD5030EC76DF20155EB0C49FE528CE719B48A21";
    private static final String LEGACY_TEMPLATE_SHA = "C1EDA79CC2CC8B5AAB22AF561CE216F17E3E7E96AAC533619D0AD8EE7A19D151";
    // 旧70表原生参照中 audit_event 的规范化 SHOW CREATE 摘要，不是新造的原生结构。
    private static final String LEGACY_NATIVE_SHA = "49313839682581ED44C38ACECFC9255653A99C868B48ECCB76DC75216940F2B9";
    private static final Set<String> SOURCE_TEMPLATE_SHAS = Set.of(
        "C1EDA79CC2CC8B5AAB22AF561CE216F17E3E7E96AAC533619D0AD8EE7A19D151",
        "C099086180D1F1DD08CB61F4CC71D84217CE51D177A39E45F679341658C6FCA7");
    private static final String LOCK = "fms:tenant-audit-1.1.4:finance_test";
    private static volatile String stage = "INPUT";
    private static final String IDLE_EMPTY_EVENT_SCHEDULER = "AllowIdleEmptyEventScheduler";
    private static final ThreadLocal<Boolean> ALLOW_IDLE_EMPTY_EVENT_SCHEDULER = ThreadLocal.withInitial(() -> false);
    private static final List<String> SOURCE_STEPS = List.of("GUARD_STARTED", "GUARD_DONE", "SOURCES_STARTED", "SOURCES_DONE", "SOURCE_VERSION_STARTED", "SOURCE_VERSION_DONE");
    private static final List<String> FINAL_STEPS = List.of("ADD_STARTED", "ADD_DONE", "FINAL_STARTED", "FINAL_DONE", "VERSION_STARTED", "VERSION_DONE");
    private static final String LEGACY_COLUMNS = "event_id,tenant_code,tenant_name,actor_kind,operator_user_id,operator_username,"
        + "operator_real_name,client_ip,module_code,action_type,target_type,target_code,change_summary,before_snapshot,"
        + "after_snapshot,cross_tenant,source_tenant_code,occurred_at_iso,create_time";
    private static final String ORIGINAL_COLUMNS = LEGACY_COLUMNS + ",source_namespace,source_event_key,"
        + "source_subevent_present,source_subevent_key,source_identity_hash";
    private static final String INSTALLED_COLUMNS = ORIGINAL_COLUMNS + ",event_schema_version";
    private static final Pattern REFERENCE_HEADER = Pattern.compile("(?is)^CREATE\\s+TEMPORARY\\s+TABLE\\s+`(tmp_expected_[0-9]{4})`");
    private static final Pattern VERSION_LINE = Pattern.compile("(?m)^[ \\t]*`event_schema_version`[^\\r\\n]*,\\r?\\n");
    private static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules()
        .disable(com.fasterxml.jackson.databind.MapperFeature.ALLOW_COERCION_OF_SCALARS)
        .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
        .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
        .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
        .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES);
    static {
        JSON.coercionConfigFor(String.class)
            .setCoercion(com.fasterxml.jackson.databind.cfg.CoercionInputShape.Integer, com.fasterxml.jackson.databind.cfg.CoercionAction.Fail)
            .setCoercion(com.fasterxml.jackson.databind.cfg.CoercionInputShape.Float, com.fasterxml.jackson.databind.cfg.CoercionAction.Fail)
            .setCoercion(com.fasterxml.jackson.databind.cfg.CoercionInputShape.Boolean, com.fasterxml.jackson.databind.cfg.CoercionAction.Fail);
    }

    record Payload(long rows, String sha256) { }
    record Target(TenantDirectoryIdentity identity, Map<String, TenantFieldInstallInspector.Version> versions,
                  Payload payload, Origin origin) { }
    record Plan(int formatVersion, String kind, String toolSha256, String catalogSha256, String migrationSha256,
                String receiptPath, String receiptSha256, TenantFieldInstallInspector.Database database,
                Map<String, TenantFieldInstallInspector.Table> inventory,
                Map<String, TenantFieldInstallInspector.KeptTable> keep, List<Target> targets) { }
    record Event(String planSha256, String previousSha256, long tenantId, String step,
                 long connectionId, String sqlSha256) { }
    record JournalBinding(int formatVersion, String kind, String planSha256, String toolSha256, String receiptSha256,
                          String catalogSha256, String serverUuid) { }
    private record TableUpgrade(String kind, String migrationSource, String versionName, String sha, String journalPrefix,
        List<String> tables, List<String> steps, List<String> prerequisites, List<String> prerequisiteSources) { }
    record TableUpgradeTarget(TenantDirectoryIdentity identity, Map<String, TenantFieldInstallInspector.Version> versions,
                         boolean installed) { }
    record TableUpgradePlan(int formatVersion, String kind, String toolSha256, String catalogSha256, String migrationSha256,
                       String receiptPath, String receiptSha256, TenantFieldInstallInspector.Database database,
                       Map<String, TenantFieldInstallInspector.Table> inventory,
                       Map<String, TenantFieldInstallInspector.KeptTable> keep, List<TableUpgradeTarget> targets) { }
    private record ComponentRecoveryPlan(int formatVersion, String kind, String originalPlanFile, String originalPlanSha256,
                                         String receiptSha256, String toolSha256, long tenantId, String tenantCode,
                                         boolean componentPresent, TenantFieldInstallInspector.Version componentVersion) { }
    private record ComponentRecoveryInput(Path original, String originalSha, TableUpgradePlan plan, TableUpgradeTarget target) { }
    private record ComponentPreparationPlan(int formatVersion, String kind, String receiptPath, String receiptSha256, String toolSha256,
        TenantFieldInstallInspector.Database database, String tenantCode, String administratorAlias, ComponentPreparationSources sources,
        List<TenantDirectoryIdentity> protectedTenants, Map<String, TenantFieldInstallInspector.Table> inventory,
        Map<String, TenantFieldInstallInspector.KeptTable> keep, ComponentPreparationProtection protection) { }
    private record ComponentPreparationSources(String catalogSha256, List<TenantTableGroupProvisioner.FixedTableBuildSource> tables,
                                               Map<String, String> declaredVersions) { }
    private record ComponentPreparationProtection(String codeLocksSha256, String reservationsSha256, long auditUpperId,
        String auditSha256, Map<String, ComponentAllocationBaseline> allocators) { }
    private record ComponentAllocationBaseline(String structureSha256, String nextValue) { }
    private record ComponentPreparationDdlBinding(int formatVersion, String planSha256, String databaseUuid,
        String tenantCode, long reservationId, String operationId, long actorUserId, String capabilitySha256) { }
    private record ComponentPreparationDdlEvent(int sequence, String previousSha256, String phase,
        String physicalName, String statementSha256, String nativeStructureSha256) { }
    private record ComponentPreparationRecoveryPlan(int formatVersion, String kind, String preparationPlanFile,
        String preparationPlanSha256, String receiptSha256, String toolSha256, String databaseUuid, long reservationId,
        String operationId, int verifiedDdlEvents, String preparationJournalTailSha256, List<String> eligibleTables,
        long retainedFailureAudits) { }
    private record ComponentPreparationRecoverySource(ComponentSamplePreparation sample, ComponentPreparationDdlBinding binding,
        int verifiedDdlEvents, String preparationJournalTailSha256, List<TenantTableGroupProvisioner.FixedTableBuildSource> tables) { }
    private record ComponentPreparationRecoveryResult(int formatVersion, String recoveryPlanSha256, String preparationPlanSha256,
        String tenantCode, long retainedReservationId, String retainedOperationId, String retainedReservationState,
        String retainedCodeLock, long retainedFailureAudits, int removedTables, String recoveryJournalTailSha256) { }

    static final class ComponentSamplePreparation {
        private final ComponentPreparationPlan plan;
        private final Path path;
        private final Path receipt;
        private final String digest;

        private ComponentSamplePreparation(ComponentPreparationPlan plan, Path path, Path receipt, String digest) {
            this.plan = plan;
            this.path = path;
            this.receipt = receipt;
            this.digest = digest;
        }

        String digest() { return digest; }

        void requireScope(String tenantCode, String catalogSha256) {
            if (!COMPONENT_SAMPLE_CODE.equals(tenantCode) || !COMPONENT_SAMPLE_CATALOG_SHA256.equals(catalogSha256)) {
                throw new TenantLifecycleFenceException("合成企业准备范围不一致");
            }
        }

        void requireTables(List<TenantTableGroupProvisioner.FixedTableBuildSource> sources) {
            if (!plan.sources().tables().equals(sources)) throw new TenantLifecycleFenceException("合成企业表组与原计划不一致");
        }

        TenantSchemaVersionSource.Declaration versionSource(TenantTableGroupProvisioner owner) {
            try {
                var sources = componentPreparationSources(owner);
                if (!sources.equals(plan.sources()) || !digest.equals(fileSha(path))) throw refused();
                var declared = TenantSchemaVersionSource.requireDeclared(owner, COMPONENT_SAMPLE_CODE, sources.catalogSha256());
                return new TenantSchemaVersionSource.Declaration(declared.table(), sources.declaredVersions());
            } catch (Exception failure) {
                throw new TenantLifecycleFenceException("合成企业版本来源与原计划不一致", failure);
            }
        }

        void requireDatabase(Connection connection) {
            try {
                String expected = "jdbc:mysql://127.0.0.1:3306/finance_test";
                String url = connection.getMetaData().getURL();
                if (url == null || !url.equals(expected) && !url.startsWith(expected + "?")
                    || !plan.database().equals(database(connection).database())) throw refused();
            } catch (Exception failure) {
                throw new TenantLifecycleFenceException("合成企业不是原计划绑定的测试库", failure);
            }
        }

        void requireFreshState(Connection connection, TenantTableGroupProvisioner owner) {
            requireDatabase(connection);
            try {
                // 在真实操作者进入预留事务后核对 S0，锁键和首次预留写入仍由原建企链路负责。
                if (!plan.equals(inspectComponentPreparation(connection, owner, receipt, plan.receiptSha256(), plan.toolSha256()))
                    || !digest.equals(fileSha(path)) || !plan.receiptSha256().equals(fileSha(receipt))) throw refused();
            } catch (Exception failure) {
                throw new TenantLifecycleFenceException("合成企业 S0 起点与原计划不一致", failure);
            }
        }

        ComponentPreparationDdlJournal beginDdlJournal(TenantService.TenantCreationGrant grant) {
            if (grant.getComponentSample() != this) throw new TenantLifecycleFenceException("合成企业建表能力不一致");
            var binding = ddlBinding(grant.getTenantCode(), grant.getReservationId(), grant.getOperationId(),
                grant.getCreatedByUserId(), grant.getCapabilitySha256());
            try {
                requireOriginalArtifacts();
                Path directory = ddlJournalPath();
                Files.createDirectory(directory);
                byte[] bound = JSON.writeValueAsBytes(binding);
                writeComponentDdlRecord(directory.resolve("binding.json"), bound);
                return new ComponentPreparationDdlJournal(directory, plan.sources().tables(), sha(bound), 0);
            } catch (Exception failure) {
                throw new TenantLifecycleFenceException("合成企业建表日志无法建立", failure);
            }
        }

        void requireDdlComplete(TenantCreationReservationRow row) {
            var binding = ddlBinding(row.getTenantCode(), row.getId(), row.getOperationId(), row.getCreatedByUserId(), row.getCapabilitySha256());
            try {
                requireOriginalArtifacts();
                var sources = plan.sources().tables();
                if (verifyComponentDdlJournal(ddlJournalPath(), binding, sources) != sources.size() * 2) throw refused();
            } catch (Exception failure) {
                throw new TenantLifecycleFenceException("合成企业建表记录与预留不一致或未完成", failure);
            }
        }

        private void requireOriginalArtifacts() throws Exception {
            requireLocalReceipt(receipt, path);
            if (!digest.equals(fileSha(path)) || !plan.receiptSha256().equals(fileSha(receipt))) throw refused();
        }

        private Path ddlJournalPath() {
            return path.resolveSibling("initialization-component-preparation-journal-" + digest.toLowerCase(Locale.ROOT));
        }

        private ComponentPreparationDdlBinding ddlBinding(String tenantCode, long reservationId, String operationId,
                                                          long actorUserId, String capabilitySha256) {
            return new ComponentPreparationDdlBinding(1, digest, plan.database().serverUuid(), tenantCode,
                reservationId, operationId, actorUserId, capabilitySha256);
        }
    }

    static final class ComponentPreparationDdlJournal {
        private final Path directory;
        private final List<TenantTableGroupProvisioner.FixedTableBuildSource> sources;
        private String previous;
        private int count;

        private ComponentPreparationDdlJournal(Path directory, List<TenantTableGroupProvisioner.FixedTableBuildSource> sources,
                                               String previous, int count) {
            this.directory = directory;
            this.sources = sources;
            this.previous = previous;
            this.count = count;
        }

        void add(String physicalName, String executedSql, String phase) {
            try {
                var next = expectedComponentDdlEvent(sources, count, previous);
                if (!next.physicalName().equals(physicalName) || !next.phase().equals(phase)
                    || !next.statementSha256().equals(sha(executedSql.getBytes(StandardCharsets.UTF_8)))) throw refused();
                byte[] bytes = JSON.writeValueAsBytes(next);
                // 顺序落盘后才允许下一步。只有 DONE 能证明本次创建并核对过该表。
                writeComponentDdlRecord(directory.resolve(componentDdlEventFile(next.sequence())), bytes);
                previous = sha(bytes);
                count++;
            } catch (Exception failure) {
                throw new TenantLifecycleFenceException("合成企业建表日志与计划不一致", failure);
            }
        }
    }

    private static int verifyComponentDdlJournal(Path directory, ComponentPreparationDdlBinding binding,
        List<TenantTableGroupProvisioner.FixedTableBuildSource> sources) throws Exception {
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS) || !directory.toRealPath().equals(directory)) throw refused();
        Path header = directory.resolve("binding.json");
        byte[] head = readComponentDdlRecord(header);
        if (!binding.equals(JSON.readValue(head, ComponentPreparationDdlBinding.class))) throw refused();
        List<Path> records;
        try (var stream = Files.list(directory)) {
            records = stream.filter(file -> !file.equals(header)).limit(sources.size() * 2L + 1).sorted().toList();
        }
        String previous = sha(head);
        for (int index = 0; index < records.size(); index++) {
            var expected = expectedComponentDdlEvent(sources, index, previous);
            Path file = records.get(index);
            if (!file.getFileName().toString().equals(componentDdlEventFile(expected.sequence()))) throw refused();
            byte[] bytes = readComponentDdlRecord(file);
            if (!expected.equals(JSON.readValue(bytes, ComponentPreparationDdlEvent.class))) throw refused();
            previous = sha(bytes);
        }
        return records.size();
    }

    private static ComponentPreparationDdlEvent expectedComponentDdlEvent(
        List<TenantTableGroupProvisioner.FixedTableBuildSource> sources, int index, String previous) throws Exception {
        if (index < 0 || index >= sources.size() * 2) throw refused();
        var source = sources.get(index / 2);
        return new ComponentPreparationDdlEvent(index + 1, previous, index % 2 == 0 ? "TABLE_STARTED" : "TABLE_DONE",
            source.physicalName(), source.strictCreateSha256(), source.nativeSha256());
    }

    private static String componentDdlEventFile(int sequence) {
        return String.format(Locale.ROOT, "event-%06d.json", sequence);
    }

    private static String componentDdlJournalTail(Path directory, int count) throws Exception {
        return sha(readComponentDdlRecord(directory.resolve(count == 0 ? "binding.json" : componentDdlEventFile(count))));
    }

    private static byte[] readComponentDdlRecord(Path file) throws Exception {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || !file.toRealPath().equals(file)
            || Files.size(file) > 4096) throw refused();
        return Files.readAllBytes(file);
    }

    private static void writeComponentDdlRecord(Path path, byte[] bytes) throws java.io.IOException {
        Files.write(path, bytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, StandardOpenOption.SYNC);
    }

    static ComponentSamplePreparation openComponentPreparation(Path target, String expectedDigest) {
        try {
            return verifyComponentPreparation(target, expectedDigest);
        } catch (Exception failure) {
            throw new TenantLifecycleFenceException("合成企业准备计划或备份核验失败", failure);
        }
    }

    /** 业务进程受理真正的创建请求。计划与备份交固定维护进程校验，业务进程不冒用维护启动身份。 */
    static ComponentSamplePreparation openComponentPreparationForCreation(Path target, String expectedDigest,
        String tenantCode, String catalogSha256) {
        try {
            var sample = readComponentPreparation(target, expectedDigest);
            sample.requireScope(tenantCode, catalogSha256);
            requireFixedJavaRuntime();
            if (!sample.plan.toolSha256().equals(toolFilesBinding(false))) throw refused();
            requireSampleClassesFromFixedJar();
            var verifier = new ProcessBuilder(JAVA.toString(), "-Dloader.main=" + TenantAuditUpgradeCommand.class.getName(),
                "-cp", JAR.toString(), "org.springframework.boot.loader.launch.PropertiesLauncher",
                "VerifyInitializationComponentPreparation", sample.path.toString(), expectedDigest)
                .directory(ROOT.toFile()).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD);
            // 计划核验只读原件，不向维护子进程传入数据库口令、应用密钥或类加载选项。
            var windows = Set.of("SYSTEMROOT", "WINDIR", "SYSTEMDRIVE", "USERPROFILE", "LOCALAPPDATA", "TEMP", "TMP");
            verifier.environment().keySet().removeIf(name -> !windows.contains(name.toUpperCase(Locale.ROOT)));
            Process child = verifier.start();
            try {
                if (!child.waitFor(330, TimeUnit.SECONDS) || child.exitValue() != 0) throw refused();
            } finally {
                if (child.isAlive()) child.destroyForcibly();
            }
            sample.requireOriginalArtifacts();
            if (!sample.plan.toolSha256().equals(toolFilesBinding(false))) throw refused();
            return sample;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new TenantLifecycleFenceException("合成企业准备计划核验被中断", interrupted);
        } catch (Exception failure) {
            throw new TenantLifecycleFenceException("合成企业准备计划或备份核验失败", failure);
        }
    }

    private static void requireSampleClassesFromFixedJar() throws Exception {
        // 夹具可以位于外部类路径，承担受理、原事务和建表的应用类仍须来自同版正式制品。
        try (var jar = new JarFile(JAR.toFile())) {
            for (var type : List.of(TenantAuditUpgradeCommand.class, TenantService.class, TenantTableGroupProvisioner.class)) {
                String name = type.getName().replace('.', '/') + ".class";
                var entry = jar.getJarEntry("BOOT-INF/classes/" + name);
                if (entry == null) throw refused();
                try (var actual = type.getResourceAsStream("/" + name); var expected = jar.getInputStream(entry)) {
                    if (actual == null || !Arrays.equals(actual.readAllBytes(), expected.readAllBytes())) throw refused();
                }
            }
        }
    }

    private static ComponentSamplePreparation verifyComponentPreparation(Path target, String expectedDigest) throws Exception {
        var sample = readComponentPreparation(target, expectedDigest);
        if (!toolBinding().equals(sample.plan.toolSha256())) throw refused();
        backup("VerifyAuditBackup", sample.receipt);
        sample.requireOriginalArtifacts();
        return sample;
    }

    private static ComponentSamplePreparation readComponentPreparation(Path target, String expectedDigest) throws Exception {
        Path path = target.toAbsolutePath().normalize();
        Path receipt = path.resolveSibling("receipt.json");
        requireLocalReceipt(receipt, path);
        if (expectedDigest == null || !expectedDigest.matches("[A-F0-9]{64}") || !Files.isRegularFile(path)) throw refused();
        byte[] content = Files.readAllBytes(path);
        if (!expectedDigest.equals(sha(content))) throw refused();
        var plan = JSON.readValue(content, ComponentPreparationPlan.class);
        if (plan.formatVersion() != 1 || !COMPONENT_PREPARATION_KIND.equals(plan.kind())
            || !COMPONENT_SAMPLE_CODE.equals(plan.tenantCode()) || !(COMPONENT_SAMPLE_CODE + "_admin").equals(plan.administratorAlias())
            || !receipt.toString().equals(plan.receiptPath()) || !plan.receiptSha256().equals(fileSha(receipt))) throw refused();
        return new ComponentSamplePreparation(plan, path, receipt, expectedDigest);
    }
    record IdentityPlan(int formatVersion,String kind,String toolSha256,String catalogSha256,
                        String receiptPath,String receiptSha256,TenantFieldInstallInspector.Database database,
                        Map<String,TenantFieldInstallInspector.Table> inventory,Map<String,TenantFieldInstallInspector.KeptTable> keep,
                        String identityStructureSha256,String coverageStructureSha256,String repositoryStructureSha256,long repositoryRows,
                        String beforeDigest,String expectedAfterDigest,int identityCount,int proposedCount,int unresolvedCount,
                        String beforeCoverageSha256,String afterCoverageSha256,
                        String privateKeepRef,String qualificationSha256) { }
    /** 此文件只写入原备份受保护目录；普通计划仅保存随机引用。 */
    record QualificationAnchor(String key,String epoch,long sequence,String coverage,String created,String updated) { }
    record QualificationInitial(List<Long> tenantIds,List<String> existingKeys,String existingDigest,
                                String anchorStructure,Map<String,String> additions) { }
    record IdentityPrivateKeep(int formatVersion,String receiptSha256,String beforeDigest,
                               Map<String,TenantFieldInstallInspector.KeptTable> unchanged,String identityImmutableDigest,
                               QualificationInitial qualification) { }
    record OriginalRows(List<String> columns, Payload payload) { }
    private record ColumnUpgrade(String kind, String table, String migrationSource, String versionName, String template,
        String oldTemplateSha, String oldNativeSha, String rowOrder, String journalPrefix, List<String> columns,
        List<String> sqlTypes, List<String> nativeTypes, List<String> keys, List<String> sqlKeys, List<String> nativeKeys) { }
    record ColumnUpgradeTarget(TenantDirectoryIdentity identity, Map<String, TenantFieldInstallInspector.Version> versions,
                         boolean installed, OriginalRows original,
                         @JsonInclude(JsonInclude.Include.NON_NULL) OriginalRows settlementOriginal,
                         @JsonInclude(JsonInclude.Include.NON_NULL) List<String> unresolvedSubjectVersions) { }
    record ColumnUpgradePlan(int formatVersion, String kind, String toolSha256, String catalogSha256,
                       String migrationSha256, String templateSha256, String receiptPath, String receiptSha256,
                       TenantFieldInstallInspector.Database database, Map<String, TenantFieldInstallInspector.Table> inventory,
                       Map<String, TenantFieldInstallInspector.KeptTable> keep, List<ColumnUpgradeTarget> targets) { }
    record RoleRevision(long roleId,Long previousRevision) { }
    enum WecomOrigin { MISSING, LEGACY, INSTALLED }
    record NoticeTarget(TenantDirectoryIdentity identity, Map<String, TenantFieldInstallInspector.Version> versions,
                        boolean noticeInstalled, boolean voucherInstalled, WecomOrigin wecomOrigin,
                        boolean commandInstalled, boolean roleInstalled, boolean channelPreferenceInstalled,
                        boolean wecomReviewInstalled, boolean wecomBudgetInstalled,
                        List<RoleRevision> roleRevisions, Map<String, OriginalRows> originalRows) { }
    record NoticePlan(int formatVersion, String kind, String toolSha256, String catalogSha256,
                      String noticeSha256, String voucherSha256, String wecomSha256, String commandSha256, String roleSha256, String channelPreferenceSha256,
                      String wecomReviewSha256, String wecomBudgetSha256,
                      String voucherTemplateSha256, String wecomTemplateSha256, String wecomBaseSha256,
                      String receiptPath, String receiptSha256, TenantFieldInstallInspector.Database database,
                      Map<String, TenantFieldInstallInspector.Table> inventory,
                      Map<String, TenantFieldInstallInspector.KeptTable> keep, List<NoticeTarget> targets) { }
    enum Origin { LEGACY, SOURCE, INSTALLED }
    enum Shape { LEGACY, BEFORE, TEMPORARY_DEFAULT, FINAL }

    private TenantAuditUpgradeCommand() { }

    public static void main(String[] args) {
        try {
            run(args);
            System.out.println("TENANT_AUDIT_UPGRADE_OK");
        } catch (Exception | LinkageError failure) {
            // 驱动和工具异常可能含凭据或历史数据，不向输出复制异常文本。
            System.err.println("TENANT_AUDIT_UPGRADE_REJECTED stage=" + stage);
            System.exit(1);
        }
    }

    static void run(String[] args) throws Exception {
        stage = "INPUT";
        boolean allowIdleScheduler = args.length > 0 && IDLE_EMPTY_EVENT_SCHEDULER.equals(args[args.length - 1]);
        if (allowIdleScheduler) {
            if (args.length < 7 || !isInitializationComponentMaintenance(args[0])
                || !"ConfirmedQuietWindow".equals(args[5])) throw refused();
            args = java.util.Arrays.copyOf(args, args.length - 1);
        }
        ALLOW_IDLE_EMPTY_EVENT_SCHEDULER.set(allowIdleScheduler);
        try {
            runBound(args, allowIdleScheduler);
        } finally {
            ALLOW_IDLE_EMPTY_EVENT_SCHEDULER.remove();
        }
    }

    private static boolean isInitializationComponentMaintenance(String mode) {
        return switch (mode) {
            case "InspectInitializationComponent", "ApplyInitializationComponent", "ResumeInitializationComponent",
                "InspectInitializationComponentPreparation", "InspectInitializationComponentPreparationRecovery",
                "InspectInitializationComponentRecovery", "RestoreInitializationComponentRecovery",
                "ResumeInitializationComponentRecovery", "RestoreInitializationComponentPreparationRecovery",
                "ResumeInitializationComponentPreparationRecovery" -> true;
            default -> false;
        };
    }

    private static void runBound(String[] args, boolean allowIdleScheduler) throws Exception {
        if (args.length == 3 && "VerifyInitializationComponentPreparation".equals(args[0])) {
            // 子进程只核私有备份、计划和固定签名，不进入取凭据、接库或结构变更的维护分支。
            verifyComponentPreparation(Path.of(args[1]), args[2]);
            return;
        }
        boolean auxiliaryCutover = args.length > 0 && Set.of("ApplyAuxiliaryValueNameKeys", "ResumeAuxiliaryValueNameKeys").contains(args[0]);
        boolean restoreRetention = args.length > 0 && "RestoreAuditRetention".equals(args[0]);
        boolean retention = restoreRetention || args.length > 0 && Set.of("ApplyAuditRetention", "ResumeAuditRetention").contains(args[0]);
        boolean retentionMaintenance = args.length > 0 && AuditRetentionApproval.isMaintenanceMode(args[0]);
        boolean projectParentCutover = args.length > 0 && Set.of("ApplyAuxiliaryProjectParent", "ResumeAuxiliaryProjectParent").contains(args[0]);
        TableUpgrade ruleUpgrade = args.length == 0 ? null : AuxiliaryRulePreparation.forMode(args[0]);
        AdditiveUpgrade additive = args.length == 0 ? null : AdditiveUpgrade.forMode(args[0]);
        boolean voucherDraftCutover = args.length > 0 && Set.of("ApplyVoucherDraftRevision", "ResumeVoucherDraftRevision").contains(args[0]);
        boolean attachedDocumentCutover = args.length > 0 && Set.of("ApplyVoucherAttachedDocumentCount", "ResumeVoucherAttachedDocumentCount").contains(args[0]);
        boolean observeComponent = args.length == 7 && "ApplyInitializationComponent".equals(args[0])
            && "ObserveInitializationComponent".equals(args[6]);
        boolean inspectComponentRecovery = args.length > 0 && "InspectInitializationComponentRecovery".equals(args[0]);
        boolean inspectComponentPreparation = args.length > 0 && "InspectInitializationComponentPreparation".equals(args[0]);
        boolean inspectPreparationRecovery = args.length > 0 && "InspectInitializationComponentPreparationRecovery".equals(args[0]);
        boolean restoreComponent = args.length > 0 && Set.of("RestoreInitializationComponentRecovery", "ResumeInitializationComponentRecovery").contains(args[0]);
        boolean restorePreparation = args.length > 0 && Set.of("RestoreInitializationComponentPreparationRecovery",
            "ResumeInitializationComponentPreparationRecovery").contains(args[0]);
        boolean requiresQuietWindow = allowIdleScheduler || observeComponent || inspectComponentRecovery || inspectComponentPreparation
            || inspectPreparationRecovery || restoreComponent || restorePreparation
            || auxiliaryCutover || projectParentCutover || voucherDraftCutover || attachedDocumentCutover
            || (ruleUpgrade != null || additive != null) && !args[0].startsWith("Inspect");
        int expectedArgs = inspectComponentRecovery || inspectPreparationRecovery ? 8 : observeComponent ? 7 : requiresQuietWindow ? 6 : 5;
        if (args.length != expectedArgs || (requiresQuietWindow && !"ConfirmedQuietWindow".equals(args[5]))
            || !retention && !retentionMaintenance && additive == null && ruleUpgrade == null && !Set.of("Inspect", "Apply", "Resume", "InspectArchive", "ApplyArchive", "ResumeArchive",
                "InspectNotice", "ApplyNotice", "ResumeNotice", "InspectIdentity", "ApplyIdentity", "ResumeIdentity",
                "InspectSubject", "ApplySubject", "ResumeSubject", "InspectInitialBalanceDirection",
                "ApplyInitialBalanceDirection", "ResumeInitialBalanceDirection", "InspectVoucherEntryCombination",
                "ApplyVoucherEntryCombination", "ResumeVoucherEntryCombination", "InspectInitialBalanceCombination",
                "ApplyInitialBalanceCombination", "ResumeInitialBalanceCombination", "InspectVoucherCorrection",
                "ApplyVoucherCorrection", "ResumeVoucherCorrection", "InspectVoucherEverPosted",
                "ApplyVoucherEverPosted", "ResumeVoucherEverPosted", "InspectBusinessNumber",
                "ApplyBusinessNumber", "ResumeBusinessNumber", "InspectVoucherFormalSequence", "ApplyVoucherFormalSequence",
                "InspectVoucherDraftRevision", "ApplyVoucherDraftRevision", "ResumeVoucherDraftRevision",
                "InspectVoucherAttachedDocumentCount", "ApplyVoucherAttachedDocumentCount", "ResumeVoucherAttachedDocumentCount",
                "ResumeVoucherFormalSequence", "InspectUserExport", "ApplyUserExport", "ResumeUserExport",
                "InspectMemberRevision", "ApplyMemberRevision", "ResumeMemberRevision",
                "InspectRoleRemark", "ApplyRoleRemark", "ResumeRoleRemark",
                "InspectPrintVersions", "ApplyPrintVersions", "ResumePrintVersions",
                "InspectFundMaster", "ApplyFundMaster", "ResumeFundMaster",
                "InspectBankAccountProtection", "ApplyBankAccountProtection", "ResumeBankAccountProtection",
                "InspectBusinessImportBatch", "ApplyBusinessImportBatch", "ResumeBusinessImportBatch",
                "InspectMigrationSupplement", "ApplyMigrationSupplement", "ResumeMigrationSupplement",
                "InspectAssetLabels", "ApplyAssetLabels", "ResumeAssetLabels",
                "InspectRuleMappingVersions", "ApplyRuleMappingVersions", "ResumeRuleMappingVersions",
                "InspectTenantFeedback", "ApplyTenantFeedback", "ResumeTenantFeedback",
                "InspectExternalSystems", "ApplyExternalSystems", "ResumeExternalSystems",
                "InspectAccountingGeneration", "ApplyAccountingGeneration", "ResumeAccountingGeneration",
                "InspectInitializationComponent", "ApplyInitializationComponent", "ResumeInitializationComponent", "InspectInitializationComponentRecovery",
                "InspectInitializationComponentPreparation", "InspectInitializationComponentPreparationRecovery",
                "RestoreInitializationComponentPreparationRecovery", "ResumeInitializationComponentPreparationRecovery",
                "RestoreInitializationComponentRecovery", "ResumeInitializationComponentRecovery",
                "InspectSubjectLifecycle", "ApplySubjectLifecycle", "ResumeSubjectLifecycle",
                "InspectSubjectCodeRetired", "ApplySubjectCodeRetired", "ResumeSubjectCodeRetired",
                "InspectAuxiliaryValueNameKeys", "ApplyAuxiliaryValueNameKeys", "ResumeAuxiliaryValueNameKeys",
                "InspectAuxiliaryProjectParent", "ApplyAuxiliaryProjectParent", "ResumeAuxiliaryProjectParent").contains(args[0])) throw refused();
        boolean bank = args[0].endsWith("BankAccountProtection");
        ColumnUpgrade columns = args[0].endsWith("Subject") ? SUBJECT_UPGRADE
            : args[0].endsWith("AuxiliaryProjectParent") ? PROJECT_PARENT_UPGRADE
            : args[0].endsWith("SubjectLifecycle") ? SUBJECT_LIFECYCLE_UPGRADE
            : args[0].endsWith("SubjectCodeRetired") ? SUBJECT_CODE_RETIRED_UPGRADE
            : args[0].endsWith("InitialBalanceDirection") ? INITIAL_BALANCE_DIRECTION_UPGRADE
            : args[0].endsWith("VoucherEverPosted") ? VOUCHER_EVER_POSTED_UPGRADE
            : args[0].endsWith("VoucherDraftRevision") ? VOUCHER_DRAFT_UPGRADE
            : args[0].endsWith("VoucherAttachedDocumentCount") ? VOUCHER_ATTACHMENT_UPGRADE
            : args[0].endsWith("VoucherFormalSequence") ? VOUCHER_FORMAL_SEQUENCE_UPGRADE
            : args[0].endsWith("MemberRevision") ? MEMBER_REVISION_UPGRADE
            : args[0].endsWith("RoleRemark") ? ROLE_REMARK_UPGRADE
            : args[0].endsWith("PrintVersions") ? PRINT_VERSION_UPGRADE
            : args[0].endsWith("FundMaster") ? FUND_ACCOUNT_UPGRADE : null;
        boolean identity = args[0].endsWith("Identity");
        boolean notice = args[0].endsWith("Notice");
        TableUpgrade tables = args[0].endsWith("Archive") ? ARCHIVE_UPGRADE
            : args[0].endsWith("VoucherEntryCombination") ? VOUCHER_COMBINATION_UPGRADE
            : args[0].endsWith("InitialBalanceCombination") ? INITIAL_BALANCE_COMBINATION_UPGRADE
            : args[0].endsWith("VoucherCorrection") ? VOUCHER_CORRECTION_UPGRADE
            : args[0].endsWith("BusinessNumber") ? BUSINESS_NUMBER_UPGRADE
            : args[0].endsWith("UserExport") ? USER_EXPORT_UPGRADE
            : args[0].endsWith("BusinessImportBatch") ? BUSINESS_IMPORT_BATCH_UPGRADE
            : args[0].endsWith("MigrationSupplement") ? MIGRATION_SUPPLEMENT_UPGRADE
            : args[0].endsWith("AssetLabels") ? ASSET_LABEL_UPGRADE
            : args[0].endsWith("RuleMappingVersions") ? RULE_MAPPING_UPGRADE
            : args[0].endsWith("TenantFeedback") ? FEEDBACK_UPGRADE
            : args[0].endsWith("ExternalSystems") ? EXTERNAL_SYSTEM_UPGRADE
            : args[0].endsWith("AccountingGeneration") ? ACCOUNTING_GENERATION_UPGRADE
            : args[0].endsWith("InitializationComponent") ? INITIALIZATION_COMPONENT_UPGRADE : null;
        boolean inspect = args[0].startsWith("Inspect");
        Path planPath = Path.of(args[1]).toAbsolutePath().normalize();
        Path receiptPath = Path.of(args[2]).toAbsolutePath().normalize();
        if (!args[3].matches("[A-F0-9]{64}") || !args[4].matches("[A-F0-9]{64}") || !args[4].equals(toolBinding(bank))) throw refused();
        requireLocalReceipt(receiptPath, planPath);
        if (inspect && Files.exists(planPath) || !inspect && !Files.isRegularFile(planPath)) throw refused();
        if (!inspect && !args[3].equals(sha(Files.readAllBytes(planPath)))) throw refused();
        // 现有工具读取受保护备份并核验实际目标、停写和完整源摘要；恢复时保全源已变化，只验证原备份本身。
        stage = "BACKUP";
        byte[] receiptBeforeGuard = Files.readAllBytes(receiptPath);
        String receiptSha = sha(receiptBeforeGuard);
        if (inspect && !args[3].equals(receiptSha)) throw refused();
        if (isInitializationComponentMaintenance(args[0])) {
            var receiptPolicy = JSON.readTree(receiptBeforeGuard).path("allow_idle_empty_event_scheduler");
            if (!receiptPolicy.isBoolean() || receiptPolicy.booleanValue() != allowIdleScheduler) throw refused();
        }
        backup((inspect && !inspectComponentRecovery && !inspectPreparationRecovery) || args[0].startsWith("Apply")
            || "ReleaseAuditRetentionHold".equals(args[0])
            ? "Guard" : "VerifyAuditBackup", receiptPath);
        if (!receiptSha.equals(sha(Files.readAllBytes(receiptPath)))) throw refused();
        String password = System.getenv("MYSQL_PWD");
        if (password == null || password.isEmpty()) throw refused();
        Properties properties = new Properties();
        properties.setProperty("user", "root"); properties.setProperty("password", password);
        properties.setProperty("connectTimeout", "5000"); properties.setProperty("socketTimeout", "30000");
        properties.setProperty("autoReconnect", "false");
        stage = "DATABASE";
        try (Connection connection = DriverManager.getConnection(TenantFieldInstallInspector.JDBC_URL, properties);
             Connection monitor = inspect || retentionMaintenance ? null : DriverManager.getConnection(TenantFieldInstallInspector.JDBC_URL, properties)) {
            properties.clear(); password = null;
            if (connection.isReadOnly() || !connection.getAutoCommit()
                    || !TenantFieldInstallInspector.JDBC_URL.equals(connection.getMetaData().getURL())) throw refused();
            String principalSql = "SELECT CASE WHEN BINARY SUBSTRING_INDEX(CURRENT_USER(),'@',1)=BINARY 'root' THEN 1 ELSE 0 END";
            if (number(connection, principalSql) != 1 || monitor != null && number(monitor, principalSql) != 1) throw refused();
            if (retentionMaintenance) {
                stage = "PLAN";
                verifyRetentionMaintenanceRequest(connection, args[0], planPath, receiptSha, args[3], args[4]);
                stage = "RETENTION_STORAGE_PENDING";
                throw refused();
            }
            long connectionId = database(connection).connectionId();
            long monitorId = monitor == null ? 0 : database(monitor).connectionId();
            if (monitor != null && (monitorId == connectionId || !database(connection).database().equals(database(monitor).database()))) throw refused();
            if (number(connection, "SELECT GET_LOCK('" + LOCK + "',0)") != 1) throw refused();
            try {
                quiet(connection, connectionId, monitorId, connectionId);
                SingleConnectionDataSource dataSource = new SingleConnectionDataSource(connection, true);
                TenantTableGroupProvisioner owner = new TenantTableGroupProvisioner(new JdbcTemplate(dataSource), dataSource);
                if (inspect) {
                    stage = "INSPECT";
                    Object plan = inspectComponentRecovery
                        ? inspectComponentRecovery(connection, owner, receiptPath, receiptSha, args[4], args[6], args[7])
                        : inspectPreparationRecovery ? inspectPreparationRecovery(connection, owner, receiptPath, receiptSha, args[4], args[6], args[7])
                        : inspectComponentPreparation ? inspectComponentPreparation(connection, owner, receiptPath, receiptSha, args[4])
                        : columns != null ? inspectColumnUpgrade(connection, owner, receiptPath, receiptSha, args[4], columns)
                        : ruleUpgrade != null
                            ? AuxiliaryRulePreparation.snapshot(connection, owner, receiptPath, receiptSha, args[4], null, ruleUpgrade)
                        : additive != null ? additive.inspect(connection, owner, receiptPath, receiptSha, args[4])
                        : "InspectAuxiliaryValueNameKeys".equals(args[0])
                            ? AuxiliaryNameUpgrade.inspect(connection, owner, receiptPath, receiptSha, args[4])
                        : bank ? BankUpgrade.inspect(connection, owner, receiptPath, receiptSha, args[4])
                        : identity ? inspectIdentity(connection, owner, receiptPath, receiptSha, args[4])
                        : notice ? inspectNotice(connection, owner, receiptPath, receiptSha, args[4])
                        : tables != null ? inspectTableUpgrade(connection, owner, receiptPath, receiptSha, args[4], tables)
                        : inspect(connection, owner, receiptPath, receiptSha, args[4]);
                    quiet(connection, connectionId, 0, connectionId);
                    if (!receiptSha.equals(sha(Files.readAllBytes(receiptPath)))) throw refused();
                    Files.write(planPath, JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(plan),
                        StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, StandardOpenOption.SYNC);
                    System.out.println("planSha256=" + sha(Files.readAllBytes(planPath)));
                } else {
                    stage = "PLAN";
                    if (restoreComponent) {
                        restoreComponent(connection, connectionId, monitor, monitorId, owner, receiptPath, receiptSha, args[4],
                            planPath, args[3], args[0].startsWith("Resume"));
                    } else if (restorePreparation) {
                        restoreComponentPreparation(connection, connectionId, monitor, monitorId, owner, receiptPath, receiptSha, args[4],
                            planPath, args[3], args[0].startsWith("Resume"));
                    } else if (retention) {
                        byte[] input = Files.readAllBytes(planPath);
                        if (!args[3].equals(sha(input))) throw refused();
                        var result = restoreRetention
                            ? executeRetentionRestore(connection, connectionId, monitor, monitorId,
                                JSON.readValue(input, RetentionRestorePlan.class), planPath, receiptSha, args[3], args[4])
                            : executeRetention(connection, connectionId, monitor, monitorId,
                                JSON.readValue(input, RetentionPlan.class), planPath, receiptSha, args[0], args[3], args[4]);
                        System.out.println("retentionStage=" + result.stage() + " unresolvedEvents=" + result.unresolvedEvents());
                    } else if (columns != null) {
                        ColumnUpgradePlan plan = JSON.readValue(Files.readAllBytes(planPath), ColumnUpgradePlan.class);
                        if (!args[4].equals(plan.toolSha256()) || !receiptPath.toString().equals(plan.receiptPath())
                            || !receiptSha.equals(plan.receiptSha256()) || !args[3].equals(sha(Files.readAllBytes(planPath)))) throw refused();
                        executeColumnUpgrade(connection, connectionId, monitor, monitorId, owner, plan, args[3], planPath,
                            args[0].startsWith("Resume"), columns);
                    } else if (ruleUpgrade != null) {
                        byte[] bytes = Files.readAllBytes(planPath);
                        if (!args[3].equals(sha(bytes))) throw refused();
                        var plan = JSON.readValue(bytes, AuxiliaryRulePreparation.Plan.class);
                        if (!args[4].equals(plan.toolSha256()) || !receiptPath.toString().equals(plan.receiptPath())
                            || !receiptSha.equals(plan.receiptSha256())) throw refused();
                        AuxiliaryRulePreparation.execute(connection, connectionId, monitor, monitorId, owner, plan,
                            args[3], planPath, args[0].startsWith("Resume"), ruleUpgrade);
                    } else if (additive != null) {
                        byte[] bytes = Files.readAllBytes(planPath);
                        if (!args[3].equals(sha(bytes))) throw refused();
                        var plan = JSON.readValue(bytes, AdditiveUpgrade.Plan.class);
                        if (!args[4].equals(plan.toolSha256()) || !receiptPath.toString().equals(plan.receiptPath())
                            || !receiptSha.equals(plan.receiptSha256())) throw refused();
                        additive.execute(connection, connectionId, monitor, monitorId, owner, plan,
                            args[3], planPath, args[0].startsWith("Resume"));
                    } else if (auxiliaryCutover) {
                        var plan = JSON.readValue(Files.readAllBytes(planPath), AuxiliaryNameUpgrade.Plan.class);
                        if (!args[4].equals(plan.toolSha256()) || !receiptPath.toString().equals(plan.receiptPath())
                            || !receiptSha.equals(plan.receiptSha256()) || !args[3].equals(fileSha(planPath))) throw refused();
                        AuxiliaryNameUpgrade.execute(connection, connectionId, monitor, monitorId, owner, plan,
                            args[3], planPath, args[0].startsWith("Resume"));
                    } else if (bank) {
                        var plan = JSON.readValue(Files.readAllBytes(planPath), BankUpgrade.Plan.class);
                        if (!args[4].equals(plan.toolSha256()) || !receiptPath.toString().equals(plan.receiptPath())
                            || !receiptSha.equals(plan.receiptSha256()) || !args[3].equals(sha(Files.readAllBytes(planPath)))) throw refused();
                        BankUpgrade.execute(connection, connectionId, monitor, monitorId, owner, plan, args[3], planPath,
                            args[0].startsWith("Resume"));
                    } else if (identity) {
                        IdentityPlan plan=JSON.readValue(Files.readAllBytes(planPath),IdentityPlan.class);
                        if(!args[4].equals(plan.toolSha256()) || !receiptPath.toString().equals(plan.receiptPath())
                                || !receiptSha.equals(plan.receiptSha256()) || !args[3].equals(sha(Files.readAllBytes(planPath))))throw refused();
                        executeIdentity(connection,connectionId,monitor,monitorId,owner,plan,args[3],planPath,"ResumeIdentity".equals(args[0]));
                    } else if (notice) {
                        NoticePlan plan = JSON.readValue(Files.readAllBytes(planPath), NoticePlan.class);
                        if (!args[4].equals(plan.toolSha256()) || !receiptPath.toString().equals(plan.receiptPath())
                            || !receiptSha.equals(plan.receiptSha256()) || !args[3].equals(sha(Files.readAllBytes(planPath)))) throw refused();
                        executeNotice(connection, connectionId, monitor, monitorId, owner, plan, args[3], planPath, "ResumeNotice".equals(args[0]));
                    } else if (tables != null) {
                        TableUpgradePlan plan = JSON.readValue(Files.readAllBytes(planPath), TableUpgradePlan.class);
                        if (!args[4].equals(plan.toolSha256()) || !receiptPath.toString().equals(plan.receiptPath())
                            || !receiptSha.equals(plan.receiptSha256())) throw refused();
                        executeTableUpgrade(connection, connectionId, monitor, monitorId, owner, plan, args[3], planPath,
                            args[0].startsWith("Resume"), tables, observeComponent);
                    } else {
                        Plan plan = JSON.readValue(Files.readAllBytes(planPath), Plan.class);
                        if (!args[4].equals(plan.toolSha256()) || !receiptPath.toString().equals(plan.receiptPath()) || !receiptSha.equals(plan.receiptSha256())
                                || !args[3].equals(sha(Files.readAllBytes(planPath)))) throw refused();
                        execute(connection, connectionId, monitor, monitorId, owner, plan, args[3], planPath, "Resume".equals(args[0]));
                    }
                }
            } finally {
                if (connection.getAutoCommit()) number(connection, "SELECT RELEASE_LOCK('" + LOCK + "')");
            }
        } finally { properties.clear(); password = null; }
    }

    private static IdentityPlan inspectIdentity(Connection connection,TenantTableGroupProvisioner owner,Path receipt,
                                                String receiptSha,String toolSha) throws Exception {
        var inventory=TenantFieldInstallInspector.inventory(connection);
        if(!new TenantFieldInstallInspector.Table("BASE TABLE","InnoDB").equals(inventory.get("platform_identity_user")))throw refused();
        requireIdentityStructure(connection);requireCoverageStructure(connection,inventory);requireQualificationStructure(connection,inventory);
        var source=com.fms.auth.GlobalLoginIdentityMigration.plan(connection);
        var coverage = com.fms.auth.GlobalLoginIdentityMigration.coverageTransition(connection, source);
        var all=TenantFieldInstallInspector.keep(connection,inventory.keySet().stream().sorted().toList());
        requireIdentityBackupData(connection,receipt,receiptSha,all);
        // 全部表内容证明只保存在同一受保护备份目录，不进入普通Plan或journal。
        Map<String,TenantFieldInstallInspector.KeptTable> keep=Map.of();
        boolean repositoryExists=inventory.containsKey("fms_repository_state");
        QualificationInitial qualification=captureQualificationInitial(connection);
        String privateRef="identity-private-keep-"+java.util.UUID.randomUUID().toString().replace("-","")+".json";
        var result=new IdentityPlan(2,IDENTITY_KIND,toolSha,owner.currentCatalogSha256(),receipt.toString(),receiptSha,
            database(connection).database(),inventory,Map.copyOf(keep),identityStructure(connection),coverageStructure(connection),
            repositoryExists?repositoryStructure(connection):null,repositoryExists?repositoryRows(connection):-1,
            source.beforeDigest(),source.expectedAfterDigest(),
            source.identityCount(),source.proposedCount(),source.unresolvedCount(),coverage.beforeSha256(),coverage.afterSha256(),
            privateRef,qualificationPlanSha(qualification));
        validateIdentityPlan(connection,owner,result);
        IdentityPrivateKeep saved=identityPrivateKeep(connection,result,all,qualification);
        Path privateFile=identityPrivatePath(result);
        backup("VerifyAuditBackup",receipt);
        try(var channel=java.nio.channels.FileChannel.open(privateFile,StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE,
                java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            requireProtectedIdentitySidecar(receipt,privateFile);
            var bytes=ByteBuffer.wrap(JSON.writeValueAsBytes(saved));
            while(bytes.hasRemaining())channel.write(bytes);
            channel.force(true);
        }
        requireProtectedIdentitySidecar(receipt,privateFile);
        requireIdentityPrivateKeep(connection,result,false);
        return result;
    }
    private static void validateIdentityPlan(Connection connection,TenantTableGroupProvisioner owner,IdentityPlan plan) throws Exception {
        if(plan==null || plan.formatVersion()!=2 || !IDENTITY_KIND.equals(plan.kind()) || !toolBinding().equals(plan.toolSha256())
                || !owner.currentCatalogSha256().equals(plan.catalogSha256()) || !database(connection).database().equals(plan.database())
                || plan.inventory()==null || plan.keep()==null || plan.identityCount()<0 || plan.proposedCount()<0 || plan.unresolvedCount()<0
                || plan.proposedCount()+plan.unresolvedCount()>plan.identityCount()
                || plan.beforeDigest()==null || !plan.beforeDigest().matches("[A-F0-9]{64}")
                || plan.expectedAfterDigest()==null || !plan.expectedAfterDigest().matches("[A-F0-9]{64}")
                || plan.beforeCoverageSha256()==null || !plan.beforeCoverageSha256().matches("[A-F0-9]{64}")
                || plan.afterCoverageSha256()==null || !plan.afterCoverageSha256().matches("[A-F0-9]{64}")
                || plan.identityStructureSha256()==null || !plan.identityStructureSha256().matches("[A-F0-9]{64}")
                || plan.coverageStructureSha256()==null || !plan.coverageStructureSha256().matches("[A-F0-9]{64}")
                || plan.privateKeepRef()==null || !plan.privateKeepRef().matches("identity-private-keep-[a-f0-9]{32}[.]json")
                || plan.qualificationSha256()==null || !plan.qualificationSha256().matches("[A-F0-9]{64}"))throw refused();
        if(!plan.inventory().containsKey("platform_identity_user") || !plan.keep().isEmpty())throw refused();
        boolean repositoryExists=plan.inventory().containsKey("fms_repository_state");
        if(!new TenantFieldInstallInspector.Table("BASE TABLE","InnoDB").equals(plan.inventory().get("platform_identity_user"))
                || !new TenantFieldInstallInspector.Table("BASE TABLE","InnoDB").equals(plan.inventory().get("global_login_identity_coverage"))
                || (repositoryExists ? plan.repositoryStructureSha256()==null
                        || !plan.repositoryStructureSha256().matches("[A-F0-9]{64}") || plan.repositoryRows()<0
                        : plan.repositoryStructureSha256()!=null || plan.repositoryRows()!=-1))throw refused();
    }
    private static Path identityPrivatePath(IdentityPlan plan) throws Exception {
        if(plan==null || plan.privateKeepRef()==null
                || !plan.privateKeepRef().matches("identity-private-keep-[a-f0-9]{32}[.]json"))throw refused();
        Path parent=Path.of(plan.receiptPath()).toAbsolutePath().normalize().getParent();
        Path result=parent.resolve(plan.privateKeepRef()).normalize();
        if(!parent.equals(result.getParent()) || Files.isSymbolicLink(result)
                || !parent.toRealPath().equals(parent))throw refused();
        return result;
    }
    /** 空文件在受保护备份目录中原子创建后先核ACL，再写入整体保全元数据。 */
    private static void requireProtectedIdentitySidecar(Path receipt,Path file) throws Exception {
        if(receipt==null || file==null || !file.getParent().equals(receipt.getParent())
                || Files.isSymbolicLink(file) || !Files.isRegularFile(file,java.nio.file.LinkOption.NOFOLLOW_LINKS)
                || !file.toRealPath().equals(file))throw refused();
        // 原备份Guard核当前用户/SYSTEM、受保护目录、属主及原备份；不能仅凭文件名推定私密。
        backup("VerifyAuditBackup",receipt);
        var directory=Files.getFileAttributeView(receipt.getParent(),java.nio.file.attribute.AclFileAttributeView.class,
            java.nio.file.LinkOption.NOFOLLOW_LINKS);
        var protectedFile=Files.getFileAttributeView(file,java.nio.file.attribute.AclFileAttributeView.class,
            java.nio.file.LinkOption.NOFOLLOW_LINKS);
        if(directory==null || protectedFile==null || !directory.getOwner().equals(protectedFile.getOwner()))throw refused();
        var permitted=new java.util.HashSet<java.nio.file.attribute.UserPrincipal>();
        var parentEntries=directory.getAcl();
        if(parentEntries.size()!=2)throw refused();
        for(var entry:parentEntries)if(entry.type()!=java.nio.file.attribute.AclEntryType.ALLOW || !permitted.add(entry.principal()))throw refused();
        var actual=new java.util.HashSet<java.nio.file.attribute.UserPrincipal>();var fileEntries=protectedFile.getAcl();
        if(fileEntries.size()!=2)throw refused();
        var required=java.util.EnumSet.allOf(java.nio.file.attribute.AclEntryPermission.class);
        required.remove(java.nio.file.attribute.AclEntryPermission.DELETE_CHILD);
        for(var entry:fileEntries) {
            if(entry.type()!=java.nio.file.attribute.AclEntryType.ALLOW || !permitted.contains(entry.principal())
                    || !actual.add(entry.principal()) || !entry.permissions().containsAll(required))throw refused();
        }
        if(!actual.equals(permitted))throw refused();
    }
    /** 备份回执与当前完整表数据使用原Guard的D段口径；仅在受保护窗口比较，不输出摘要。 */
    private static void requireIdentityBackupData(Connection connection,Path receipt,String receiptSha,
            Map<String,TenantFieldInstallInspector.KeptTable> all) throws Exception {
        if(Files.isSymbolicLink(receipt) || !receiptSha.equals(sha(Files.readAllBytes(receipt))))throw refused();
        var root=JSON.readTree(Files.readAllBytes(receipt));
        String expected=root.path("source_segments").path("D").textValue();
        if(expected==null || !expected.matches("[A-Fa-f0-9]{64}"))throw refused();
        StringBuilder data=new StringBuilder();var seen=new java.util.HashSet<String>();
        try(var statement=connection.createStatement();var rows=statement.executeQuery(
                "SELECT table_name FROM information_schema.tables WHERE table_schema='finance_test' AND table_type='BASE TABLE' ORDER BY table_name")) {
            while(rows.next()) {
                String table=rows.getString(1);var kept=all.get(table);
                if(table==null || kept==null || !seen.add(table))throw refused();
                data.append(table).append(':').append(kept.checksum()).append('\n');
            }
            if(rows.getWarnings()!=null || statement.getWarnings()!=null || !seen.equals(all.keySet()))throw refused();
        }
        if(!expected.equalsIgnoreCase(sha(data.toString().getBytes(StandardCharsets.UTF_8)))
                || !receiptSha.equals(sha(Files.readAllBytes(receipt))))throw refused();
    }
    private static IdentityPrivateKeep identityPrivateKeep(Connection connection,IdentityPlan plan,
            Map<String,TenantFieldInstallInspector.KeptTable> all,QualificationInitial qualification) throws Exception {
        var names=plan.inventory().keySet().stream()
            .filter(name->!"platform_identity_user".equals(name) && !"global_login_identity_coverage".equals(name) && !"identity_qualification_anchor".equals(name))
            .sorted().toList();
        var unchanged=new TreeMap<String,TenantFieldInstallInspector.KeptTable>();
        if(all==null)unchanged.putAll(TenantFieldInstallInspector.keep(connection,names));
        else for(String name:names) {var value=all.get(name);if(value==null)throw refused();unchanged.put(name,value);}
        return new IdentityPrivateKeep(1,plan.receiptSha256(),plan.beforeDigest(),Map.copyOf(unchanged),
            identityImmutableDigest(connection),qualification);
    }
    private static void requireQualificationStructure(Connection connection,Map<String,TenantFieldInstallInspector.Table> inventory) throws Exception {
        Map<String,List<String>> expected=Map.of(
            "identity_qualification_anchor",List.of("domain_kind:varbinary(16)","domain_id:bigint","qualification_epoch:varbinary(16)",
                "committed_seq:bigint","coverage_state:varbinary(16)","create_time:datetime","update_time:datetime"),
            "identity_qualification_target",List.of("domain_kind:varbinary(16)","domain_id:bigint","target_kind:varbinary(16)",
                "target_key:varbinary(512)","qualification_epoch:varbinary(16)","last_qualification_change_seq:bigint",
                "coverage_state:varbinary(16)","create_time:datetime","update_time:datetime"));
        for(var entry:expected.entrySet()) {
            String table=entry.getKey();
            if(!new TenantFieldInstallInspector.Table("BASE TABLE","InnoDB").equals(inventory.get(table)))throw refused();
            var actual=new ArrayList<String>();
            try(var query=connection.prepareStatement("SELECT column_name,column_type,is_nullable FROM information_schema.columns "
                    +"WHERE table_schema=DATABASE() AND BINARY table_name=BINARY ? ORDER BY ordinal_position")) {
                query.setString(1,table);try(var rows=query.executeQuery()) {
                    while(rows.next()) {
                        String type=rows.getString(2).toLowerCase(Locale.ROOT);
                        if("bigint(20)".equals(type))type="bigint";
                        if("datetime(0)".equals(type))type="datetime";
                        if(!"NO".equals(rows.getString(3)))throw refused();actual.add(rows.getString(1)+":"+type);
                    }
                    if(rows.getWarnings()!=null || query.getWarnings()!=null || !entry.getValue().equals(actual))throw refused();
                }
            }
            List<String> expectedKey=table.endsWith("anchor") ? List.of("domain_kind","domain_id")
                : List.of("domain_kind","domain_id","target_kind","target_key");
            var actualKey=new ArrayList<String>();
            try(var query=connection.prepareStatement("SELECT index_name,column_name,non_unique,seq_in_index,sub_part "
                    +"FROM information_schema.statistics WHERE table_schema=DATABASE() AND BINARY table_name=BINARY ? ORDER BY index_name,seq_in_index")) {
                query.setString(1,table);try(var rows=query.executeQuery()) {
                    while(rows.next()) {
                        if(!"PRIMARY".equals(rows.getString(1)) || rows.getInt(3)!=0 || rows.getInt(4)!=actualKey.size()+1
                                || rows.getObject(5)!=null)throw refused();actualKey.add(rows.getString(2));
                    }
                    if(rows.getWarnings()!=null || query.getWarnings()!=null || !expectedKey.equals(actualKey))throw refused();
                }
            }
            if(number(connection,"SELECT COUNT(*) FROM information_schema.triggers WHERE trigger_schema=DATABASE() AND BINARY event_object_table=BINARY '"+table+"'")!=0
                || number(connection,"SELECT COUNT(*) FROM information_schema.key_column_usage WHERE table_schema=DATABASE() AND BINARY table_name=BINARY '"+table+"' AND referenced_table_name IS NOT NULL")!=0)throw refused();
        }
    }
    private static String qualificationStructure(Connection connection) throws Exception {
        String table="identity_qualification_anchor";
        return sha(TenantTableStructure.canonicalShowCreate(TenantFieldInstallInspector.showCreate(connection,table),table)
            .getBytes(StandardCharsets.UTF_8));
    }
    private static List<Long> qualificationTenants(Connection connection) throws Exception {
        return TenantFieldInstallInspector.identities(connection).stream().map(TenantDirectoryIdentity::id).sorted().toList();
    }
    private static Map<String,QualificationAnchor> qualificationRows(Connection connection,boolean lock) throws Exception {
        var result=new TreeMap<String,QualificationAnchor>();
        String sql="SELECT domain_kind,domain_id,qualification_epoch,committed_seq,coverage_state,create_time,update_time "
            +"FROM identity_qualification_anchor ORDER BY domain_kind,domain_id"+(lock?" FOR UPDATE":"");
        try(var statement=connection.createStatement();var rows=statement.executeQuery(sql)) {
            while(rows.next()) {
                byte[] kindBytes=rows.getBytes(1),epoch=rows.getBytes(3),stateBytes=rows.getBytes(5);
                String kind=kindBytes==null?null:new String(kindBytes,StandardCharsets.US_ASCII);
                long id=rows.getLong(2);if(rows.wasNull())throw refused();
                long sequence=rows.getLong(4);if(rows.wasNull())throw refused();
                String state=stateBytes==null?null:new String(stateBytes,StandardCharsets.US_ASCII);
                String created=rows.getString(6),updated=rows.getString(7);
                if(!("PUBLIC".equals(kind) && id==0 || "TENANT".equals(kind) && id>0)
                        || !java.util.Arrays.equals(kindBytes,kind.getBytes(StandardCharsets.US_ASCII))
                        || epoch==null || epoch.length!=16 || java.util.Arrays.equals(epoch,new byte[16]) || sequence<0
                        || !("KNOWN".equals(state) || "UNKNOWN".equals(state))
                        || !java.util.Arrays.equals(stateBytes,state.getBytes(StandardCharsets.US_ASCII))
                        || created==null || updated==null)throw refused();
                String key=kind+":"+id;
                var row=new QualificationAnchor(key,HexFormat.of().withUpperCase().formatHex(epoch),sequence,state,created,updated);
                if(result.put(key,row)!=null)throw refused();
            }
            if(rows.getWarnings()!=null || statement.getWarnings()!=null)throw refused();
        }
        return Map.copyOf(result);
    }
    private static String qualificationDigest(Map<String,QualificationAnchor> rows,List<String> keys) throws Exception {
        var digest=MessageDigest.getInstance("SHA-256");
        for(String key:keys) {
            var row=rows.get(key);if(row==null)throw refused();
            for(String value:List.of(row.key(),row.epoch(),Long.toString(row.sequence()),row.coverage(),row.created(),row.updated())) {
                byte[] bytes=value.getBytes(StandardCharsets.UTF_8);
                digest.update(ByteBuffer.allocate(4).putInt(bytes.length).array());digest.update(bytes);
            }
        }
        return HexFormat.of().withUpperCase().formatHex(digest.digest());
    }
    private static long qualificationTargetCount(Connection connection,String key) throws Exception {
        int separator=key.indexOf(':');
        if(separator<0)throw refused();String kind=key.substring(0,separator);long id=Long.parseLong(key.substring(separator+1));
        try(var query=connection.prepareStatement("SELECT COUNT(*) FROM identity_qualification_target WHERE domain_kind=? AND domain_id=?")) {
            query.setBytes(1,kind.getBytes(StandardCharsets.US_ASCII));query.setLong(2,id);
            try(var rows=query.executeQuery()) {
                if(!rows.next())throw refused();long count=rows.getLong(1);
                if(rows.wasNull() || count<0 || rows.next() || rows.getWarnings()!=null || query.getWarnings()!=null)throw refused();return count;
            }
        }
    }
    /** 绑定非秘密的域集合和预分配代际；普通计划不含口令或其摘要。 */
    private static String qualificationPlanSha(QualificationInitial initial) throws Exception {
        if(initial==null || initial.tenantIds()==null || initial.existingKeys()==null || initial.additions()==null
                || initial.existingDigest()==null || initial.anchorStructure()==null)throw refused();
        var digest=MessageDigest.getInstance("SHA-256");
        var values=new ArrayList<String>();values.add("QUALIFICATION_UNKNOWN_V1");values.add(initial.existingDigest());values.add(initial.anchorStructure());
        for(long tenant:initial.tenantIds())values.add("T:"+tenant);
        for(String key:initial.existingKeys())values.add("E:"+key);
        for(var entry:new TreeMap<>(initial.additions()).entrySet())values.add("A:"+entry.getKey()+":"+entry.getValue());
        for(String value:values){byte[] bytes=value.getBytes(StandardCharsets.UTF_8);digest.update(ByteBuffer.allocate(4).putInt(bytes.length).array());digest.update(bytes);}
        return HexFormat.of().withUpperCase().formatHex(digest.digest());
    }
    private static QualificationInitial captureQualificationInitial(Connection connection) throws Exception {
        var tenants=qualificationTenants(connection);var rows=qualificationRows(connection,false);
        var keys=rows.keySet().stream().sorted().toList();var required=new java.util.TreeSet<String>();required.add("PUBLIC:0");
        for(long id:tenants){if(id<=0)throw refused();required.add("TENANT:"+id);}
        var additions=new TreeMap<String,String>();var random=new java.security.SecureRandom();
        for(String key:required)if(!rows.containsKey(key)) {
            if(qualificationTargetCount(connection,key)!=0)throw refused();
            byte[] epoch=new byte[16];do{random.nextBytes(epoch);}while(java.util.Arrays.equals(epoch,new byte[16]));
            additions.put(key,HexFormat.of().withUpperCase().formatHex(epoch));
        }
        return new QualificationInitial(tenants,keys,qualificationDigest(rows,keys),qualificationStructure(connection),Map.copyOf(additions));
    }
    private static void requireQualificationInitial(Connection connection,QualificationInitial initial,boolean complete) throws Exception {
        if(initial==null || initial.tenantIds()==null || initial.existingKeys()==null || initial.additions()==null
                || initial.existingDigest()==null || !initial.existingDigest().matches("[A-F0-9]{64}")
                || initial.anchorStructure()==null || !initial.anchorStructure().equals(qualificationStructure(connection))
                || !initial.tenantIds().equals(qualificationTenants(connection)))throw refused();
        var keys=initial.existingKeys();if(!keys.equals(keys.stream().distinct().sorted().toList()))throw refused();
        var current=qualificationRows(connection,false);
        if(!initial.existingDigest().equals(qualificationDigest(current,keys)))throw refused();
        var required=new java.util.TreeSet<String>();required.add("PUBLIC:0");
        for(long id:initial.tenantIds()){if(id<=0)throw refused();required.add("TENANT:"+id);}
        required.removeAll(keys);
        if(!required.equals(initial.additions().keySet()))throw refused();
        var allowed=new java.util.HashSet<>(keys);allowed.addAll(initial.additions().keySet());
        if(!allowed.containsAll(current.keySet()))throw refused();
        for(var entry:initial.additions().entrySet()) {
            if(entry.getValue()==null || !entry.getValue().matches("[A-F0-9]{32}") || entry.getValue().equals("0".repeat(32))
                    || qualificationTargetCount(connection,entry.getKey())!=0)throw refused();
            var row=current.get(entry.getKey());
            if(row==null) {if(complete)throw refused();continue;}
            if(!entry.getValue().equals(row.epoch()) || row.sequence()!=0 || !"UNKNOWN".equals(row.coverage())
                    || !row.created().equals(row.updated()))throw refused();
        }
    }
    private static void populateQualificationAnchors(Connection connection, QualificationInitial initial,
            IdentityMigrationProof proof, IdentityPlan plan, String currentIdentityDigest, boolean resuming) throws Exception {
        proof.requireCurrent(connection);
        var current = qualificationRows(connection, true);
        String coverage = com.fms.auth.GlobalLoginIdentityMigration.currentCoverageFingerprint(connection);
        requireQualificationInitial(connection, initial, false);
        long existingAdditions = initial.additions().keySet().stream().filter(current::containsKey).count();
        boolean matchesStart = plan.beforeDigest().equals(currentIdentityDigest)
            && plan.beforeCoverageSha256().equals(coverage) && existingAdditions == 0;
        boolean matchesCompleted = plan.expectedAfterDigest().equals(currentIdentityDigest)
            && plan.afterCoverageSha256().equals(coverage) && existingAdditions == initial.additions().size();
        // 只沿同一原事务的完整前态或完整后态继续。
        if (resuming && matchesCompleted) {
            com.fms.auth.GlobalLoginIdentityMigration.requireCompleted(connection, plan.expectedAfterDigest(), plan.unresolvedCount());
            return;
        }
        if (!matchesStart) throw refused();
        try(var insert=connection.prepareStatement("INSERT INTO identity_qualification_anchor "
                +"(domain_kind,domain_id,qualification_epoch,committed_seq,coverage_state) VALUES (?,?,?,0,?)")) {
            for(var entry:initial.additions().entrySet()) {
                int separator=entry.getKey().indexOf(':');
                insert.setBytes(1,entry.getKey().substring(0,separator).getBytes(StandardCharsets.US_ASCII));
                insert.setLong(2,Long.parseLong(entry.getKey().substring(separator+1)));
                insert.setBytes(3,HexFormat.of().parseHex(entry.getValue()));insert.setBytes(4,"UNKNOWN".getBytes(StandardCharsets.US_ASCII));
                if(insert.executeUpdate()!=1 || insert.getWarnings()!=null)throw refused();
            }
        }
        requireQualificationInitial(connection,initial,true);proof.requireCurrent(connection);
    }
    /** 原库只返回每列摘要；不向Java投影密码散列或旧仓储JSON。四个目标键由认证迁移器核前后态。 */
    private static String identityImmutableDigest(Connection connection) throws Exception {
        List<String> original=List.of("user_id","password_hash","force_change_password","password_changed_at_iso",
            "login_fail_count","locked_until_iso","default_tenant_code","create_time","update_time");
        List<String> expected=new ArrayList<>(original);
        expected.addAll(List.of("login_username","login_phone_key","login_email_key","login_normalization_version"));
        var actual=new ArrayList<String>();
        try(var statement=connection.createStatement();var rows=statement.executeQuery(
                "SELECT column_name FROM information_schema.columns WHERE table_schema='finance_test' "
                +"AND BINARY table_name=BINARY 'platform_identity_user' ORDER BY ordinal_position")) {
            while(rows.next())actual.add(rows.getString(1));
            if(rows.getWarnings()!=null || statement.getWarnings()!=null || !expected.equals(actual))throw refused();
        }
        var columns=original.subList(1,original.size());
        String values=columns.stream().map(name->"CASE WHEN `"+name+"` IS NULL THEN 'N' ELSE CONCAT('V',SHA2(CAST(`"
            +name+"` AS BINARY),256)) END").collect(java.util.stream.Collectors.joining(","));
        String projection="SHA2(CONCAT("+values+"),256)";
        var digest=MessageDigest.getInstance("SHA-256");long previous=0;
        try(var statement=connection.createStatement();var rows=statement.executeQuery(
                "SELECT user_id,"+projection+" FROM platform_identity_user ORDER BY user_id")) {
            while(rows.next()) {
                long userId=rows.getLong(1);if(rows.wasNull() || userId<=previous)throw refused();previous=userId;
                digest.update(Long.toString(userId).getBytes(StandardCharsets.US_ASCII));digest.update((byte)'\n');
                String rowDigest=rows.getString(2);
                if(rowDigest==null || !rowDigest.matches("[A-Fa-f0-9]{64}"))throw refused();
                digest.update(rowDigest.getBytes(StandardCharsets.US_ASCII));digest.update((byte)'\n');
            }
            if(rows.getWarnings()!=null || statement.getWarnings()!=null)throw refused();
        }
        return HexFormat.of().withUpperCase().formatHex(digest.digest());
    }
    private static IdentityPrivateKeep requireIdentityPrivateKeep(Connection connection,IdentityPlan plan,boolean complete) throws Exception {
        Path path=identityPrivatePath(plan);
        requireProtectedIdentitySidecar(Path.of(plan.receiptPath()),path);
        byte[] original=Files.readAllBytes(path);
        IdentityPrivateKeep saved=JSON.readValue(original,IdentityPrivateKeep.class);
        var names=plan.inventory().keySet().stream().filter(name->!"platform_identity_user".equals(name)
            && !"global_login_identity_coverage".equals(name) && !"identity_qualification_anchor".equals(name)).sorted().toList();
        if(saved==null || saved.formatVersion()!=1 || !plan.receiptSha256().equals(saved.receiptSha256())
                || !plan.beforeDigest().equals(saved.beforeDigest()) || saved.unchanged()==null
                || !saved.unchanged().equals(TenantFieldInstallInspector.keep(connection,names))
                || !identityImmutableDigest(connection).equals(saved.identityImmutableDigest())
                || !plan.qualificationSha256().equals(qualificationPlanSha(saved.qualification()))
                || !java.util.Arrays.equals(original,Files.readAllBytes(path)))throw refused();
        requireQualificationInitial(connection,saved.qualification(),complete);
        return saved;
    }
    private static String identityStructure(Connection connection) throws Exception {
        String table="platform_identity_user";String actual=TenantFieldInstallInspector.showCreate(connection,table);
        return sha(TenantTableStructure.canonicalShowCreate(actual,table).getBytes(StandardCharsets.UTF_8));
    }
    private static String coverageStructure(Connection connection) throws Exception {
        String table="global_login_identity_coverage";
        return sha(TenantTableStructure.canonicalShowCreate(TenantFieldInstallInspector.showCreate(connection,table),table)
            .getBytes(StandardCharsets.UTF_8));
    }
    private static void requireCoverageStructure(Connection connection,Map<String,TenantFieldInstallInspector.Table> inventory) throws Exception {
        if(!new TenantFieldInstallInspector.Table("BASE TABLE","InnoDB").equals(inventory.get("global_login_identity_coverage")))throw refused();
        List<List<String>> expected=List.of(
            List.of("id","bigint","NO","",""),List.of("coverage_state","varchar(16)","NO","utf8mb4","utf8mb4_0900_ai_ci"),
            List.of("generation","bigint","NO","",""),List.of("writer_contract","varchar(32)","YES","utf8mb4","utf8mb4_0900_ai_ci"),
            List.of("source_batch_digest","char(64)","YES","ascii","ascii_bin"));
        var actual=new ArrayList<List<String>>();
        try(var query=connection.prepareStatement("SELECT column_name,column_type,is_nullable,character_set_name,collation_name,extra "
                +"FROM information_schema.columns WHERE table_schema=DATABASE() AND BINARY table_name=BINARY 'global_login_identity_coverage' ORDER BY ordinal_position");
                var rows=query.executeQuery()) {
            while(rows.next()) {
                if(rows.getString(6)==null || !rows.getString(6).isEmpty())throw refused();
                String type=rows.getString(2).toLowerCase(Locale.ROOT);
                if("bigint(20)".equals(type))type="bigint";
                actual.add(List.of(rows.getString(1),type,rows.getString(3),
                    rows.getString(4)==null?"":rows.getString(4),rows.getString(5)==null?"":rows.getString(5)));
            }
            if(rows.getWarnings()!=null || query.getWarnings()!=null || !expected.equals(actual))throw refused();
        }
        try(var query=connection.prepareStatement("SELECT index_name,column_name,non_unique,seq_in_index,sub_part "
                +"FROM information_schema.statistics WHERE table_schema=DATABASE() AND BINARY table_name=BINARY 'global_login_identity_coverage'");
                var rows=query.executeQuery()) {
            if(!rows.next() || !"PRIMARY".equals(rows.getString(1)) || !"id".equals(rows.getString(2))
                    || rows.getInt(3)!=0 || rows.getInt(4)!=1 || rows.getObject(5)!=null || rows.next()
                    || rows.getWarnings()!=null || query.getWarnings()!=null)throw refused();
        }
    }
    /** 只比较旧仓储结构及数量；身份来源由认证迁移器的非秘密投影单独绑定。 */
    private static String repositoryStructure(Connection connection) throws Exception {
        String table="fms_repository_state";
        return sha(TenantTableStructure.canonicalShowCreate(TenantFieldInstallInspector.showCreate(connection,table),table)
            .getBytes(StandardCharsets.UTF_8));
    }
    private static long repositoryRows(Connection connection) throws Exception {
        return number(connection,"SELECT COUNT(*) FROM `fms_repository_state`");
    }
    private static void requireIdentityStructure(Connection connection) throws Exception {
        Map<String,String> types=Map.of("login_username","varbinary(256)","login_phone_key","varbinary(80)",
            "login_email_key","varbinary(2048)","login_normalization_version","varchar(16)");
        try(var query=connection.prepareStatement("SELECT column_type,is_nullable,character_set_name,collation_name FROM information_schema.columns "
                +"WHERE table_schema=DATABASE() AND BINARY table_name=BINARY 'platform_identity_user' AND BINARY column_name=BINARY ?")) {
            for(var entry:types.entrySet()) {
                query.setString(1,entry.getKey());try(var rows=query.executeQuery()) {
                    if(!rows.next() || !entry.getValue().equalsIgnoreCase(rows.getString(1)) || !"YES".equals(rows.getString(2)))throw refused();
                    boolean text=entry.getKey().equals("login_normalization_version");
                    if(text ? !"ascii".equalsIgnoreCase(rows.getString(3)) || !"ascii_bin".equalsIgnoreCase(rows.getString(4))
                            : rows.getString(3)!=null || rows.getString(4)!=null)throw refused();
                    if(rows.next() || rows.getWarnings()!=null)throw refused();
                }
            }
            if(query.getWarnings()!=null)throw refused();
        }
        Map<String,String> keys=Map.of("uk_global_login_username","login_username","uk_global_login_phone","login_phone_key",
            "uk_global_login_email","login_email_key","PRIMARY","user_id");
        try(var query=connection.prepareStatement("SELECT column_name,non_unique,seq_in_index,sub_part FROM information_schema.statistics "
                +"WHERE table_schema=DATABASE() AND BINARY table_name=BINARY 'platform_identity_user' AND BINARY index_name=BINARY ? ORDER BY seq_in_index")) {
            for(var entry:keys.entrySet()) {
                query.setString(1,entry.getKey());try(var rows=query.executeQuery()) {
                    if(!rows.next() || !entry.getValue().equals(rows.getString(1)) || rows.getInt(2)!=0 || rows.getInt(3)!=1
                            || rows.getObject(4)!=null || rows.next() || rows.getWarnings()!=null)throw refused();
                }
            }
            if(query.getWarnings()!=null)throw refused();
        }
    }
    private static void checkIdentity(Connection connection,long connectionId,TenantTableGroupProvisioner owner,
            IdentityPlan plan,Path planPath,String planSha,GuardWatch watch) throws Exception {
        watch.requireHealthy();quiet(connection,connectionId,watch.monitorId(),connectionId);
        if(Files.isSymbolicLink(planPath) || !planSha.equals(sha(Files.readAllBytes(planPath))))throw refused();
        Path receipt=Path.of(plan.receiptPath());if(!plan.receiptSha256().equals(sha(Files.readAllBytes(receipt))))throw refused();
        backup("VerifyAuditBackup",receipt);
        if(!plan.receiptSha256().equals(sha(Files.readAllBytes(receipt))))throw refused();
        validateIdentityPlan(connection,owner,plan);requireIdentityStructure(connection);
        requireCoverageStructure(connection,plan.inventory());requireQualificationStructure(connection,plan.inventory());requireIdentityPrivateKeep(connection,plan,false);
        if(!plan.inventory().equals(TenantFieldInstallInspector.inventory(connection))
                || !plan.identityStructureSha256().equals(identityStructure(connection))
                || !plan.coverageStructureSha256().equals(coverageStructure(connection)))throw refused();
        if(plan.inventory().containsKey("fms_repository_state")
                && (!plan.repositoryStructureSha256().equals(repositoryStructure(connection))
                    || plan.repositoryRows()!=repositoryRows(connection)))throw refused();
        watch.requireHealthy();quiet(connection,connectionId,watch.monitorId(),connectionId);
    }

    private static void executeIdentity(Connection connection,long connectionId,Connection monitor,long monitorId,
            TenantTableGroupProvisioner owner,IdentityPlan plan,String planSha,Path planPath,boolean resume) throws Exception {
        stage="EXECUTION";validateIdentityPlan(connection,owner,plan);
        Path journal=planPath.resolveSibling("identity-upgrade-journal-"+planSha.toLowerCase(Locale.ROOT));
        var binding=new JournalBinding(1,IDENTITY_KIND,planSha,plan.toolSha256(),plan.receiptSha256(),
            plan.catalogSha256(),plan.database().serverUuid());
        if(resume) {
            if(!Files.isDirectory(journal) || Files.isSymbolicLink(journal))throw refused();
            Path saved=journal.resolve("binding.json");
            if(Files.isSymbolicLink(saved) || !binding.equals(JSON.readValue(Files.readAllBytes(saved),JournalBinding.class)))throw refused();
        } else {
            Files.createDirectory(journal);Files.write(journal.resolve("binding.json"),JSON.writeValueAsBytes(binding),
                StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE,StandardOpenOption.SYNC);
        }
        try(var watch=new GuardWatch(monitor,monitorId,connectionId,journal)) {
            checkIdentity(connection,connectionId,owner,plan,planPath,planSha,watch);
            var events=identityEvents(journal,binding,plan);boolean priorStarted=!events.isEmpty();
            if(events.size()==2) {
                requireIdentityPrivateKeep(connection,plan,true);
                requireIdentityCompletion(connection, plan);
                return;
            }
            if(events.isEmpty()) {
                var current=com.fms.auth.GlobalLoginIdentityMigration.plan(connection);
                if(!plan.beforeDigest().equals(current.beforeDigest()) || !plan.expectedAfterDigest().equals(current.expectedAfterDigest())
                        || plan.identityCount()!=current.identityCount() || plan.proposedCount()!=current.proposedCount()
                        || plan.unresolvedCount()!=current.unresolvedCount())throw refused();
                appendIdentityEvent(journal,binding,plan,events,"IDENTITY_STARTED",connectionId);
                events=identityEvents(journal,binding,plan);
            } else if(!resume)throw refused();
            checkIdentity(connection,connectionId,owner,plan,planPath,planSha,watch);
            IdentityPrivateKeep privateKeep=requireIdentityPrivateKeep(connection,plan,false);
            int isolation=connection.getTransactionIsolation();boolean committing=false,finished=false;
            if(!connection.getAutoCommit())throw refused();
            connection.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);connection.setAutoCommit(false);
            try(var proof=new IdentityMigrationProof(connection,watch,connectionId,
                    priorStarted?events.getFirst().connectionId():0,planPath,planSha,Path.of(plan.receiptPath()),plan.receiptSha256(),
                    owner,plan.catalogSha256(),plan.toolSha256(),identityPrivatePath(plan),
                    sha(Files.readAllBytes(identityPrivatePath(plan))));
                var permit=com.fms.auth.GlobalLoginIdentityMigration.permit(connection,proof)) {
                if(!privateKeep.equals(JSON.readValue(Files.readAllBytes(identityPrivatePath(plan)),IdentityPrivateKeep.class)))throw refused();
                if (priorStarted && !proof.previousTerminated()) throw refused();
                var current = com.fms.auth.GlobalLoginIdentityMigration.plan(connection);
                populateQualificationAnchors(connection, privateKeep.qualification(), proof, plan, current.currentDigest(), priorStarted);
                if(resume && priorStarted)com.fms.auth.GlobalLoginIdentityMigration.resume(connection,plan.beforeDigest(),plan.expectedAfterDigest(),permit);
                else {
                    if(!plan.beforeDigest().equals(current.beforeDigest()) || !plan.expectedAfterDigest().equals(current.expectedAfterDigest()))throw refused();
                    com.fms.auth.GlobalLoginIdentityMigration.apply(connection,current,permit);
                }
                if(!identityImmutableDigest(connection).equals(
                        JSON.readValue(Files.readAllBytes(identityPrivatePath(plan)),IdentityPrivateKeep.class).identityImmutableDigest()))throw refused();
                requireQualificationInitial(connection,privateKeep.qualification(),true);
                requireIdentityCoverageAfter(connection, plan);
                proof.requireCurrent(connection);
                watch.requireHealthy();committing=true;connection.commit();finished=true;watch.requireHealthy();
            } catch(Exception failure) {
                if(!committing && !connection.isClosed()){connection.rollback();finished=true;}throw failure;
            } finally {
                if(finished && !connection.isClosed()){connection.setAutoCommit(true);connection.setTransactionIsolation(isolation);}
            }
            checkIdentity(connection,connectionId,owner,plan,planPath,planSha,watch);
            requireIdentityPrivateKeep(connection,plan,true);
            requireIdentityCompletion(connection, plan);
            events=identityEvents(journal,binding,plan);
            if(events.size()!=1)throw refused();appendIdentityEvent(journal,binding,plan,events,"IDENTITY_DONE",connectionId);
            checkIdentity(connection,connectionId,owner,plan,planPath,planSha,watch);
        }
    }
    private static void requireIdentityCompletion(Connection connection, IdentityPlan plan) throws Exception {
        com.fms.auth.GlobalLoginIdentityMigration.requireCompleted(connection, plan.expectedAfterDigest(), plan.unresolvedCount());
        requireIdentityCoverageAfter(connection, plan);
    }

    private static void requireIdentityCoverageAfter(Connection connection, IdentityPlan plan) throws Exception {
        if (!plan.afterCoverageSha256().equals(com.fms.auth.GlobalLoginIdentityMigration.currentCoverageFingerprint(connection))) throw refused();
    }

    private static String identityOperationHash(IdentityPlan plan) throws Exception {
        return sha(String.join("\n", "GLOBAL_IDENTITY_U1P1", plan.beforeDigest(), plan.expectedAfterDigest(),
            plan.beforeCoverageSha256(), plan.afterCoverageSha256(), plan.qualificationSha256()).getBytes(StandardCharsets.UTF_8));
    }
    private static List<Event> identityEvents(Path journal,JournalBinding binding,IdentityPlan plan) throws Exception {
        Path saved=journal.resolve("binding.json");
        if(Files.isSymbolicLink(saved) || !binding.equals(JSON.readValue(Files.readAllBytes(saved),JournalBinding.class)))throw refused();
        List<Path> entries;try(var paths=Files.list(journal)){entries=paths.filter(path -> !"binding.json".equals(path.getFileName().toString())).sorted().toList();}
        if(entries.size()>2)throw refused();String previous="0".repeat(64);var result=new ArrayList<Event>();
        for(int i=0;i<entries.size();i++) {
            Path path=entries.get(i);if(!path.getFileName().toString().equals(String.format(Locale.ROOT,"event-%06d.json",i+1))
                    || Files.isSymbolicLink(path) || !Files.isRegularFile(path))throw refused();
            byte[] bytes=Files.readAllBytes(path);Event event=JSON.readValue(bytes,Event.class);
            if(event.tenantId()!=0 || event.connectionId()<=0 || !binding.planSha256().equals(event.planSha256())
                    || !previous.equals(event.previousSha256()) || !identityOperationHash(plan).equals(event.sqlSha256())
                    || !(i==0?"IDENTITY_STARTED":"IDENTITY_DONE").equals(event.step()))throw refused();
            result.add(event);previous=sha(bytes);
        }
        return List.copyOf(result);
    }
    private static void appendIdentityEvent(Path journal,JournalBinding binding,IdentityPlan plan,List<Event> events,
                                             String step,long connectionId) throws Exception {
        if(events.size()>1 || !(events.isEmpty()?"IDENTITY_STARTED":"IDENTITY_DONE").equals(step))throw refused();
        String previous=events.isEmpty()?"0".repeat(64):sha(Files.readAllBytes(journal.resolve("event-000001.json")));
        var event=new Event(binding.planSha256(),previous,0,step,connectionId,identityOperationHash(plan));
        Files.write(journal.resolve(String.format(Locale.ROOT,"event-%06d.json",events.size()+1)),JSON.writeValueAsBytes(event),
            StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE,StandardOpenOption.SYNC);
    }

    private static List<String> columnStatements(String expected, ColumnUpgrade columns) throws Exception {
        if (columns == VOUCHER_DRAFT_UPGRADE && !VOUCHER_DRAFT_SHA.equals(expected)) throw refused();
        if (columns == VOUCHER_ATTACHMENT_UPGRADE && !VOUCHER_ATTACHMENT_SHA.equals(expected)) throw refused();
        if (columns == SUBJECT_LIFECYCLE_UPGRADE && !SUBJECT_LIFECYCLE_SHA.equals(expected)) throw refused();
        if (columns == SUBJECT_CODE_RETIRED_UPGRADE && !SUBJECT_CODE_RETIRED_SHA.equals(expected)) throw refused();
        if (columns == PROJECT_PARENT_UPGRADE && !PROJECT_PARENT_SHA.equals(expected)) throw refused();
        var source = sourceStatements(columns.migrationSource(), expected);
        String header = "ALTER TABLE `${tenant_code}_" + columns.table() + "`";
        if (columns == FUND_ACCOUNT_UPGRADE || columns == SETTLEMENT_METHOD_UPGRADE) {
            if (!FUND_MASTER_MIGRATION_SHA.equals(expected) || source.size() != 3
                    || !source.get(2).startsWith("CREATE TABLE `${tenant_code}_fund_master_request` (")) throw refused();
            source = List.of(source.get(columns == FUND_ACCOUNT_UPGRADE ? 0 : 1));
        } else if (columns == PRINT_VERSION_UPGRADE) {
            if (!PRINT_VERSION_MIGRATION_SHA.equals(expected) || source.size() != 2
                    || !source.get(1).startsWith("CREATE TABLE `${tenant_code}_print_template_version` (")) throw refused();
        } else if (source.size() != 1) throw refused();
        if (!source.getFirst().startsWith(header)) throw refused();
        String[] clauses = source.getFirst().substring(header.length()).strip().split(",\\s*(?=ADD\\s+(?:COLUMN|UNIQUE\\s+KEY|KEY)\\b)");
        int columnCount = columns.columns().size();
        if (clauses.length != columnCount + columns.keys().size()) throw refused();
        var result = new ArrayList<String>();
        for (int index = 0; index < columnCount; index++) {
            String nullability = columns == MEMBER_REVISION_UPGRADE || columns == FUND_ACCOUNT_UPGRADE
                || columns == SETTLEMENT_METHOD_UPGRADE || (columns == PRINT_VERSION_UPGRADE || columns == VOUCHER_DRAFT_UPGRADE) && index == 0
                ? "NOT\\s+NULL\\s+DEFAULT\\s+1" : columns == SUBJECT_CODE_RETIRED_UPGRADE ? "NOT\\s+NULL\\s+DEFAULT\\s+0"
                : columns == PROJECT_PARENT_UPGRADE || columns == VOUCHER_DRAFT_UPGRADE || columns == VOUCHER_ATTACHMENT_UPGRADE
                ? "NULL\\s+DEFAULT\\s+NULL" : "NULL";
            if (!clauses[index].strip().matches("ADD\\s+COLUMN\\s+" + columns.columns().get(index)
                + "\\s+" + Pattern.quote(columns.sqlTypes().get(index)) + "\\s+" + nullability + "\\s+COMMENT\\s+'[^'\\\\\\r\\n]+'")) throw refused();
            result.add(header + " " + clauses[index].strip());
        }
        for (int index = 0; index < columns.sqlKeys().size(); index++) {
            if (!columns.sqlKeys().get(index).equals(clauses[index + columnCount].strip().replaceAll("\\s+", " "))) throw refused();
            result.add(header + " " + clauses[index + columnCount].strip());
        }
        return List.copyOf(result);
    }

    private static String columnNativeBefore(String target, ColumnUpgrade columns) {
        return columnNativeBefore(target, columns.columns(), columns.keys());
    }

    private static String columnNativeBefore(String target, List<String> columns, List<String> keys) {
        String result = target;
        for (String column : columns) {
            result = result.replaceAll("(?m)^[ \\t]*`" + column + "`[^\\r\\n]*\\r?\\n", "");
        }
        for (String key : keys) {
            result = result.replaceAll("(?m)^[ \\t]*(?:UNIQUE )?KEY `" + key + "`[^\\r\\n]*\\r?\\n", "");
        }
        return result.replaceAll(",(\\r?\\n)\\)", "$1)");
    }

    private static void requireProjectParentTemplateContinuity() throws Exception {
        String template = Files.readString(ROOT.resolve(TenantTableDefinitionSources.AUXILIARY_VALUE_NAME_KEYS_TEMPLATE),
            StandardCharsets.UTF_8);
        String previous = template.replaceFirst("(?m)^    project_parent_value_id BIGINT NULL DEFAULT NULL COMMENT '[^'\\r\\n]+',\\r?\\n", "")
            .replaceFirst(",\\r?\\n    KEY idx_project_parent_value \\(project_parent_value_id\\)", "");
        if (!AuxiliaryNameUpgrade.TEMPLATE_SHA.equals(sha(previous.getBytes(StandardCharsets.UTF_8)))) throw refused();
    }

    private static String columnNative(TenantTableGroupProvisioner owner, String catalog, String migrationSha,
        ColumnUpgrade columns) throws Exception {
        String sql = owner.fixedColumnUpgradeNativeShowCreate(columns.table(), catalog);
        var header = REFERENCE_HEADER.matcher(sql);
        if (!header.find()) throw refused();
        String target = TenantTableStructure.canonicalShowCreate(sql, header.group(1));
        if (columns == FUND_ACCOUNT_UPGRADE && target.contains(BankUpgrade.FINAL_NUMBER)) {
            target = BankUpgrade.originalNative(target);
        }
        if ("voucher".equals(columns.table())) {
            requireColumnClauses(target, VOUCHER_ATTACHMENT_SHA, VOUCHER_ATTACHMENT_UPGRADE);
            String draft = columnNativeBefore(target, VOUCHER_ATTACHMENT_UPGRADE);
            requireColumnClauses(draft, VOUCHER_DRAFT_SHA, VOUCHER_DRAFT_UPGRADE);
            if (!VOUCHER_DRAFT_UPGRADE.oldNativeSha().equals(sha(columnNativeBefore(draft, VOUCHER_DRAFT_UPGRADE)
                    .getBytes(StandardCharsets.UTF_8)))) throw refused();
            if (columns == VOUCHER_ATTACHMENT_UPGRADE) {
                String template = Files.readString(ROOT.resolve("sql/templates/" + columns.template()), StandardCharsets.UTF_8);
                if (!VOUCHER_DRAFT_TEMPLATE_SHA.equals(sha(columnNativeBefore(template, columns).getBytes(StandardCharsets.UTF_8)))) throw refused();
                return target;
            }
            target = draft;
        }
        if (columns == VOUCHER_EVER_POSTED_UPGRADE || columns == VOUCHER_FORMAL_SEQUENCE_UPGRADE) {
            target = columnNativeBefore(target, VOUCHER_DRAFT_UPGRADE);
        }
        if (columns == VOUCHER_EVER_POSTED_UPGRADE) target = columnNativeBefore(target, VOUCHER_FORMAL_SEQUENCE_UPGRADE);
        if (columns == SUBJECT_CODE_RETIRED_UPGRADE || columns == SUBJECT_LIFECYCLE_UPGRADE) {
            if (!(columns == SUBJECT_CODE_RETIRED_UPGRADE ? SUBJECT_CODE_RETIRED_SHA : SUBJECT_LIFECYCLE_SHA).equals(migrationSha)) throw refused();
            // 1.1.29 与 1.1.32 依次追加到同一表，两个具名入口共用本版实际采集的完整参照。
            String previous = columnNativeBefore(target, SUBJECT_CODE_RETIRED_UPGRADE);
            requireColumnClauses(previous, SUBJECT_LIFECYCLE_SHA, SUBJECT_LIFECYCLE_UPGRADE);
            if (!SUBJECT_LIFECYCLE_UPGRADE.oldNativeSha().equals(sha(
                columnNativeBefore(previous, SUBJECT_LIFECYCLE_UPGRADE).getBytes(StandardCharsets.UTF_8)))) throw refused();
            requireColumnClauses(target, SUBJECT_CODE_RETIRED_SHA, SUBJECT_CODE_RETIRED_UPGRADE);
            return target;
        }
        requireColumnClauses(target, migrationSha, columns);
        if (columns == VOUCHER_EVER_POSTED_UPGRADE) {
            requireVoucherEverPostedStructure(target, migrationSha);
        } else if (columns == VOUCHER_FORMAL_SEQUENCE_UPGRADE) {
            if (!VOUCHER_FORMAL_SEQUENCE_SHA.equals(migrationSha)) throw refused();
            requireVoucherEverPostedStructure(columnNativeBefore(target, columns), VOUCHER_EVER_POSTED_SHA);
        } else if (columns == PROJECT_PARENT_UPGRADE) {
            requireProjectParentTemplateContinuity();
        } else if (!columns.oldNativeSha().equals(sha(columnNativeBefore(target, columns).getBytes(StandardCharsets.UTF_8)))) throw refused();
        return target;
    }

    private static void requireColumnClauses(String target, String migrationSha, ColumnUpgrade columns) throws Exception {
        var statements = columnStatements(migrationSha, columns);
        for (int index = 0; index < columns.columns().size(); index++) {
            var comment = Pattern.compile("COMMENT '([^']+)'$").matcher(statements.get(index));
            if (!comment.find() || !Pattern.compile("(?m)^[ \\t]*`" + columns.columns().get(index)
                + "` " + columns.nativeTypes().get(index) + " COMMENT " + Pattern.quote("'" + comment.group(1) + "'")
                + ",?\\r?$").matcher(target).find()) throw refused();
        }
        for (String key : columns.nativeKeys()) {
            if (!Pattern.compile("(?m)^[ \\t]*" + Pattern.quote(key) + ",?\\r?$").matcher(target).find()) throw refused();
        }
    }

    private static void requireVoucherEverPostedStructure(String target, String migrationSha) throws Exception {
        String nativeField = "(?m)^[ \\t]*`ever_posted` tinyint(?:\\(3\\))? unsigned DEFAULT NULL COMMENT '[^'\\r\\n]+'"
            + ",\\r?\\n(?=[ \\t]*PRIMARY KEY \\(`voucher_id`\\))";
        if (!VOUCHER_EVER_POSTED_SHA.equals(migrationSha) || !Pattern.compile(nativeField).matcher(target).find()) throw refused();
        String template = Files.readString(ROOT.resolve("sql/templates/voucher_core_v1.sql"), StandardCharsets.UTF_8);
        template = columnNativeBefore(template, VOUCHER_ATTACHMENT_UPGRADE);
        template = columnNativeBefore(template, VOUCHER_DRAFT_UPGRADE);
        template = columnNativeBefore(template, VOUCHER_FORMAL_SEQUENCE_UPGRADE);
        if (!VOUCHER_EVER_POSTED_TEMPLATE_SHA.equals(sha(template.getBytes(StandardCharsets.UTF_8)))) throw refused();
        var column = Pattern.compile("(?m)^[ \\t]*`ever_posted` TINYINT UNSIGNED NULL COMMENT '[^'\\r\\n]+'"
            + ",\\r?\\n(?=[ \\t]*PRIMARY KEY \\(`voucher_id`\\))");
        var match = column.matcher(template);
        if (!match.find()) throw refused();
        String previous = match.replaceFirst("");
        if (column.matcher(previous).find()
            || !VOUCHER_BEFORE_EVER_POSTED_TEMPLATE_SHA.equals(sha(previous.getBytes(StandardCharsets.UTF_8)))) throw refused();
    }

    private static void requireColumnUpgradePrerequisites(TenantTableGroupProvisioner owner, String catalog,
        Map<String, TenantFieldInstallInspector.Version> versions, ColumnUpgrade columns) throws Exception {
        if (columns == VOUCHER_ATTACHMENT_UPGRADE) {
            requireColumnUpgradePrerequisites(owner, catalog, versions, VOUCHER_DRAFT_UPGRADE);
            if (!voucherDraftInstalled(versions)) throw refused();
            return;
        }
        if (columns == VOUCHER_DRAFT_UPGRADE) {
            requireColumnUpgradePrerequisites(owner, catalog, versions, VOUCHER_FORMAL_SEQUENCE_UPGRADE);
            if (!voucherFormalSequenceInstalled(versions)) throw refused();
            return;
        }
        if (columns == PROJECT_PARENT_UPGRADE) {
            rejectCaseAliases(versions, AuxiliaryNameUpgrade.VERSION);
            if (!versionSha(versions, AuxiliaryNameUpgrade.VERSION, AuxiliaryNameUpgrade.MIGRATION_SHA)) throw refused();
            return;
        }
        if (columns == ROLE_REMARK_UPGRADE) {
            requireRoleRemarkPrerequisites(owner, catalog, versions);
            return;
        }
        if (columns == SUBJECT_LIFECYCLE_UPGRADE) {
            rejectCaseAliases(versions, SUBJECT_VERSION);
            if (!versionSha(versions, SUBJECT_VERSION, owner.fixedSourceSha256(TenantTableDefinitionSources.SUBJECT_IDENTITY, catalog))) {
                throw refused();
            }
            return;
        }
        if (columns == SUBJECT_CODE_RETIRED_UPGRADE) {
            requireColumnUpgradePrerequisites(owner, catalog, versions, SUBJECT_LIFECYCLE_UPGRADE);
            rejectCaseAliases(versions, SUBJECT_LIFECYCLE_VERSION);
            if (!versionSha(versions, SUBJECT_LIFECYCLE_VERSION, SUBJECT_LIFECYCLE_SHA)) throw refused();
            return;
        }
        if (columns != VOUCHER_EVER_POSTED_UPGRADE && columns != VOUCHER_FORMAL_SEQUENCE_UPGRADE) return;
        rejectCaseAliases(versions, VOUCHER_VERSION);
        if (!versionSha(versions, VOUCHER_VERSION, owner.fixedSourceSha256(TenantTableDefinitionSources.VOUCHER_CREATOR, catalog))) {
            throw refused();
        }
        if (columns == VOUCHER_FORMAL_SEQUENCE_UPGRADE && (!voucherEverPostedInstalled(versions)
            || !versionSha(versions, BUSINESS_NUMBER_UPGRADE.versionName(), BUSINESS_NUMBER_UPGRADE.sha()))) throw refused();
    }

    private static boolean voucherEverPostedInstalled(Map<String, TenantFieldInstallInspector.Version> versions) throws Exception {
        rejectCaseAliases(versions, VOUCHER_EVER_POSTED_VERSION);
        if (!versions.containsKey(VOUCHER_EVER_POSTED_VERSION)) return false;
        if (!versionSha(versions, VOUCHER_EVER_POSTED_VERSION, VOUCHER_EVER_POSTED_SHA)) throw refused();
        return true;
    }

    private static boolean voucherTemplateVersionMatches(Map<String, TenantFieldInstallInspector.Version> versions,
        String currentTemplateSha) throws Exception {
        boolean everPosted = voucherEverPostedInstalled(versions);
        return versionSha(versions, VOUCHER_TEMPLATE, voucherAttachmentInstalled(versions) ? currentTemplateSha
            : voucherDraftInstalled(versions) ? VOUCHER_DRAFT_TEMPLATE_SHA
            : voucherFormalSequenceInstalled(versions) ? VOUCHER_SEQUENCE_TEMPLATE_SHA
            : everPosted ? VOUCHER_EVER_POSTED_TEMPLATE_SHA : VOUCHER_BEFORE_EVER_POSTED_TEMPLATE_SHA);
    }

    private static boolean voucherFormalSequenceInstalled(Map<String, TenantFieldInstallInspector.Version> versions) throws Exception {
        rejectCaseAliases(versions, VOUCHER_FORMAL_SEQUENCE_VERSION);
        if (!versions.containsKey(VOUCHER_FORMAL_SEQUENCE_VERSION)) return false;
        if (!voucherEverPostedInstalled(versions) || !versionSha(versions, VOUCHER_FORMAL_SEQUENCE_VERSION, VOUCHER_FORMAL_SEQUENCE_SHA)
            || !versionSha(versions, BUSINESS_NUMBER_UPGRADE.versionName(), BUSINESS_NUMBER_UPGRADE.sha())) throw refused();
        return true;
    }

    private static boolean voucherDraftInstalled(Map<String, TenantFieldInstallInspector.Version> versions) throws Exception {
        String name = VOUCHER_DRAFT_UPGRADE.versionName();
        rejectCaseAliases(versions, name);
        if (!versions.containsKey(name)) return false;
        if (!versionSha(versions, name, VOUCHER_DRAFT_SHA) || !voucherFormalSequenceInstalled(versions)) throw refused();
        return true;
    }

    private static boolean voucherAttachmentInstalled(Map<String, TenantFieldInstallInspector.Version> versions) throws Exception {
        String name = VOUCHER_ATTACHMENT_UPGRADE.versionName();
        rejectCaseAliases(versions, name);
        if (!versions.containsKey(name)) return false;
        if (!versionSha(versions, name, VOUCHER_ATTACHMENT_SHA) || !voucherDraftInstalled(versions)) throw refused();
        return true;
    }

    private static String voucherNativeForVersion(String currentNative,
        Map<String, TenantFieldInstallInspector.Version> versions) throws Exception {
        requireColumnClauses(currentNative, VOUCHER_ATTACHMENT_SHA, VOUCHER_ATTACHMENT_UPGRADE);
        boolean attachmentInstalled = voucherAttachmentInstalled(versions);
        if (!attachmentInstalled) currentNative = columnNativeBefore(currentNative, VOUCHER_ATTACHMENT_UPGRADE);
        if (voucherDraftInstalled(versions)) {
            requireColumnClauses(currentNative, VOUCHER_DRAFT_SHA, VOUCHER_DRAFT_UPGRADE);
            return currentNative;
        }
        currentNative = columnNativeBefore(currentNative, VOUCHER_DRAFT_UPGRADE);
        String beforeSequence = columnNativeBefore(currentNative, VOUCHER_FORMAL_SEQUENCE_UPGRADE);
        requireVoucherEverPostedStructure(beforeSequence, VOUCHER_EVER_POSTED_SHA);
        if (voucherFormalSequenceInstalled(versions)) return currentNative;
        return voucherEverPostedInstalled(versions) ? beforeSequence : columnNativeBefore(beforeSequence, VOUCHER_EVER_POSTED_UPGRADE);
    }

    private static String columnUpgradeTemplateSha(TenantTableGroupProvisioner owner, String catalog, ColumnUpgrade columns) {
        String current = owner.fixedSourceSha256("sql/templates/" + columns.template(), catalog);
        if (columns == MEMBER_REVISION_UPGRADE) return MEMBER_REVISION_TEMPLATE_SHA;
        if (columns == VOUCHER_DRAFT_UPGRADE) return VOUCHER_DRAFT_TEMPLATE_SHA;
        if (columns == VOUCHER_FORMAL_SEQUENCE_UPGRADE) return VOUCHER_SEQUENCE_TEMPLATE_SHA;
        if (columns == SUBJECT_UPGRADE) return SUBJECT_BEFORE_LIFECYCLE_TEMPLATE_SHA;
        if (columns == SUBJECT_LIFECYCLE_UPGRADE) return SUBJECT_LIFECYCLE_TEMPLATE_SHA;
        return columns == VOUCHER_EVER_POSTED_UPGRADE ? VOUCHER_EVER_POSTED_TEMPLATE_SHA : current;
    }

    private static void requireRoleRemarkPrerequisites(TenantTableGroupProvisioner owner, String catalog,
        Map<String, TenantFieldInstallInspector.Version> versions) throws Exception {
        rejectCaseAliases(versions, ROLE_REVISION_VERSION, MEMBER_REVISION_UPGRADE.versionName());
        if (!versionSha(versions, ROLE_REVISION_VERSION, owner.fixedSourceSha256(TenantTableDefinitionSources.ROLE_REVISION, catalog))
            || !versionSha(versions, MEMBER_REVISION_UPGRADE.versionName(),
                owner.fixedSourceSha256(TenantTableDefinitionSources.MEMBER_REVISION, catalog))) throw refused();
    }

    private static boolean roleRemarkInstalled(TenantTableGroupProvisioner owner, String catalog,
        Map<String, TenantFieldInstallInspector.Version> versions) throws Exception {
        rejectCaseAliases(versions, ROLE_REMARK_UPGRADE.versionName());
        if (!versions.containsKey(ROLE_REMARK_UPGRADE.versionName())) return false;
        requireRoleRemarkPrerequisites(owner, catalog, versions);
        rejectCaseAliases(versions, ROLE_REMARK_UPGRADE.template());
        if (!versionSha(versions, ROLE_REMARK_UPGRADE.versionName(), owner.fixedSourceSha256(TenantTableDefinitionSources.ROLE_REMARK, catalog))
            || !versionSha(versions, ROLE_REMARK_UPGRADE.template(), columnUpgradeTemplateSha(owner, catalog, ROLE_REMARK_UPGRADE))) throw refused();
        return true;
    }

    private static boolean matchesColumnTemplate(TenantTableGroupProvisioner owner, String catalog,
        Map<String, TenantFieldInstallInspector.Version> versions, ColumnUpgrade columns, String targetSha) throws Exception {
        // 后续备注升级已核对模板和两项具名版本；重复检查成员修订时不能将共享模板降回 1.1.23。
        if (columns == MEMBER_REVISION_UPGRADE && roleRemarkInstalled(owner, catalog, versions)) return true;
        if ((columns == VOUCHER_EVER_POSTED_UPGRADE || columns == VOUCHER_FORMAL_SEQUENCE_UPGRADE || columns == VOUCHER_DRAFT_UPGRADE)
            && voucherDraftInstalled(versions)) {
            return voucherTemplateVersionMatches(versions, owner.fixedSourceSha256("sql/templates/" + VOUCHER_TEMPLATE, catalog));
        }
        if (columns == SUBJECT_UPGRADE || columns == SUBJECT_LIFECYCLE_UPGRADE) {
            rejectCaseAliases(versions, SUBJECT_CODE_RETIRED_UPGRADE.versionName());
            if (versions.containsKey(SUBJECT_CODE_RETIRED_UPGRADE.versionName())) {
                requireColumnUpgradePrerequisites(owner, catalog, versions, SUBJECT_CODE_RETIRED_UPGRADE);
                return versionSha(versions, SUBJECT_CODE_RETIRED_UPGRADE.versionName(), SUBJECT_CODE_RETIRED_SHA)
                    && versionSha(versions, SUBJECT_TEMPLATE, columnUpgradeTemplateSha(owner, catalog, SUBJECT_CODE_RETIRED_UPGRADE));
            }
        }
        if (columns == SUBJECT_UPGRADE) {
            rejectCaseAliases(versions, SUBJECT_LIFECYCLE_VERSION);
            if (versions.containsKey(SUBJECT_LIFECYCLE_VERSION)) {
                requireColumnUpgradePrerequisites(owner, catalog, versions, SUBJECT_LIFECYCLE_UPGRADE);
                return versionSha(versions, SUBJECT_LIFECYCLE_VERSION, SUBJECT_LIFECYCLE_SHA)
                    && versionSha(versions, SUBJECT_TEMPLATE, columnUpgradeTemplateSha(owner, catalog, SUBJECT_LIFECYCLE_UPGRADE));
            }
        }
        String expected = versions.containsKey(columns.versionName()) ? targetSha : columns.oldTemplateSha();
        return versionSha(versions, columns.template(), expected);
    }

    private static int columnShape(Connection connection, String table, String target, ColumnUpgrade columns) throws Exception {
        String actual = TenantTableStructure.canonicalShowCreate(TenantFieldInstallInspector.showCreate(connection, table), table);
        if ("voucher".equals(columns.table()) && columns != VOUCHER_ATTACHMENT_UPGRADE) {
            var versions = TenantFieldInstallInspector.versions(connection, table.substring(0, table.length() - "voucher".length()) + "schema_version");
            if (voucherAttachmentInstalled(versions)) {
                requireColumnClauses(actual, VOUCHER_ATTACHMENT_SHA, VOUCHER_ATTACHMENT_UPGRADE);
                actual = columnNativeBefore(actual, VOUCHER_ATTACHMENT_UPGRADE);
            }
        }
        if (columns == VOUCHER_EVER_POSTED_UPGRADE || columns == VOUCHER_FORMAL_SEQUENCE_UPGRADE) {
            var versions = TenantFieldInstallInspector.versions(connection, table.substring(0, table.length() - "voucher".length()) + "schema_version");
            if (voucherDraftInstalled(versions)) {
                requireColumnClauses(actual, VOUCHER_DRAFT_SHA, VOUCHER_DRAFT_UPGRADE);
                actual = columnNativeBefore(actual, VOUCHER_DRAFT_UPGRADE);
                if (!VOUCHER_DRAFT_UPGRADE.oldNativeSha().equals(sha(actual.getBytes(StandardCharsets.UTF_8)))) throw refused();
                if (columns == VOUCHER_EVER_POSTED_UPGRADE) actual = columnNativeBefore(actual, VOUCHER_FORMAL_SEQUENCE_UPGRADE);
            }
        }
        if (columns == SUBJECT_LIFECYCLE_UPGRADE) {
            String prefix = table.substring(0, table.length() - columns.table().length());
            var versions = TenantFieldInstallInspector.versions(connection, prefix + "schema_version");
            if (versions.containsKey(SUBJECT_CODE_RETIRED_UPGRADE.versionName())) {
                if (!versionSha(versions, SUBJECT_CODE_RETIRED_UPGRADE.versionName(), SUBJECT_CODE_RETIRED_SHA)
                    || !actual.equals(target)) throw refused();
                return 1;
            }
            target = columnNativeBefore(target, SUBJECT_CODE_RETIRED_UPGRADE);
        }
        if (columns == FUND_ACCOUNT_UPGRADE) {
            String versionsTable = table.substring(0, table.length() - "fund_account".length()) + "schema_version";
            var versions = TenantFieldInstallInspector.versions(connection, versionsTable);
            rejectCaseAliases(versions, BankUpgrade.TEMPLATE, BankUpgrade.VERSION);
            if (versions.containsKey(BankUpgrade.TEMPLATE) || versions.containsKey(BankUpgrade.VERSION)) {
                if (!BankUpgrade.installed(versions) || !BankUpgrade.originalNative(actual).equals(target)) throw refused();
                return 1;
            }
        }
        if (actual.equals(columnNativeBefore(target, columns))) return 0;
        if (actual.equals(target)) {
            if (columns == VOUCHER_ATTACHMENT_UPGRADE && number(connection, "SELECT COUNT(*) FROM `" + table
                + "` WHERE attached_document_count > 999") != 0) throw refused();
            if (columns == VOUCHER_DRAFT_UPGRADE && number(connection, "SELECT COUNT(*) FROM `" + table
                + "` WHERE draft_revision < 1 OR (manual_origin_verified IS NOT NULL AND manual_origin_verified <> 1)") != 0) throw refused();
            if (columns == SUBJECT_CODE_RETIRED_UPGRADE
                && number(connection, "SELECT COUNT(*) FROM `" + table + "` WHERE code_retired NOT IN (0,1)") != 0) throw refused();
            return 1;
        }
        throw refused();
    }

    private static ColumnUpgradePlan inspectColumnUpgrade(Connection connection, TenantTableGroupProvisioner owner, Path receipt,
        String receiptSha, String toolSha, ColumnUpgrade columns) throws Exception {
        String catalog = owner.currentCatalogSha256();
        String migrationSha = owner.fixedSourceSha256(columns.migrationSource(), catalog);
        String templateSha = columnUpgradeTemplateSha(owner, catalog, columns);
        String targetNative = columnNative(owner, catalog, migrationSha, columns);
        var inventory = TenantFieldInstallInspector.inventory(connection);
        var targets = new ArrayList<ColumnUpgradeTarget>();
        var excluded = new java.util.HashSet<String>();
        for (var identity : TenantFieldInstallInspector.identities(connection)) {
            String prefix = prefix(identity), table = prefix + columns.table(), version = prefix + "schema_version";
            if (!inventory.containsKey(table) || !inventory.containsKey(version)) throw refused();
            requireNative(connection, version, nativeVersion(owner, catalog));
            var versions = TenantFieldInstallInspector.versions(connection, version);
            rejectCaseAliases(versions, columns.template(), columns.versionName());
            requireColumnUpgradePrerequisites(owner, catalog, versions, columns);
            boolean installed = versions.containsKey(columns.versionName());
            String createdTable = columnCreatedTable(columns);
            if (createdTable != null) {
                String physical = prefix + createdTable;
                if (inventory.containsKey(physical) != installed) throw refused();
                if (installed) requireCreatedTable(connection, owner, catalog, physical, createdTable);
            }
            OriginalRows settlementOriginal = null;
            if (columns == FUND_ACCOUNT_UPGRADE) {
                String settlement = prefix + SETTLEMENT_METHOD_UPGRADE.table();
                if (!inventory.containsKey(settlement) || columnShape(connection, settlement,
                        columnNative(owner, catalog, migrationSha, SETTLEMENT_METHOD_UPGRADE), SETTLEMENT_METHOD_UPGRADE) != (installed ? 1 : 0)) throw refused();
                if (installed) {
                    requirePositiveFundRevisions(connection, settlement);
                    requirePositiveFundRevisions(connection, table);
                }
                settlementOriginal = originalRows(connection, settlement, installed ? null : "revision", "id");
                if (!installed) excluded.add(settlement);
            }
            if (!matchesColumnTemplate(owner, catalog, versions, columns, templateSha)
                || installed && !migrationSha.equals(versions.get(columns.versionName()).sha256())
                || columnShape(connection, table, targetNative, columns) != (installed ? 1 : 0)) throw refused();
            var original = originalRows(connection, table, installed ? null : String.join(",", columns.columns()), columns.rowOrder());
            List<String> unresolved = null;
            if (columns == SUBJECT_LIFECYCLE_UPGRADE) {
                requireSubjectLifecycleSources(connection, owner, catalog, prefix);
                unresolved = unresolvedSubjectVersions(connection, prefix, installed);
            }
            targets.add(new ColumnUpgradeTarget(identity, Map.copyOf(versions), installed, original, settlementOriginal, unresolved));
            if (!installed) { excluded.add(table); excluded.add(version); }
        }
        if (targets.isEmpty()) throw refused();
        var keep = TenantFieldInstallInspector.keep(connection, inventory.keySet().stream().filter(name -> !excluded.contains(name)).sorted().toList());
        var plan = new ColumnUpgradePlan(1, columns.kind(), toolSha, catalog, migrationSha, templateSha, receipt.toString(), receiptSha,
            database(connection).database(), Map.copyOf(inventory), keep, List.copyOf(targets));
        validateColumnUpgradePlan(connection, owner, plan, columns);
        return plan;
    }

    private static void validateColumnUpgradePlan(Connection connection, TenantTableGroupProvisioner owner, ColumnUpgradePlan plan, ColumnUpgrade columns) throws Exception {
        if (plan == null || plan.formatVersion() != 1 || !columns.kind().equals(plan.kind()) || !toolBinding().equals(plan.toolSha256())
            || !owner.currentCatalogSha256().equals(plan.catalogSha256()) || !database(connection).database().equals(plan.database())
            || !owner.fixedSourceSha256(columns.migrationSource(), plan.catalogSha256()).equals(plan.migrationSha256())
            || !columnUpgradeTemplateSha(owner, plan.catalogSha256(), columns).equals(plan.templateSha256())
            || plan.targets() == null || plan.targets().isEmpty() || plan.inventory() == null || plan.keep() == null) throw refused();
        var actualInventory = new TreeMap<>(TenantFieldInstallInspector.inventory(connection));
        String createdTable = columnCreatedTable(columns);
        if (createdTable != null) {
            for (var target : plan.targets()) {
                if (target == null || target.identity() == null) throw refused();
                String createdPhysical = prefix(target.identity()) + createdTable;
                if (plan.inventory().containsKey(createdPhysical) != target.installed()) throw refused();
                if (!target.installed() && actualInventory.containsKey(createdPhysical)) {
                    if (!new TenantFieldInstallInspector.Table("BASE TABLE","InnoDB").equals(actualInventory.remove(createdPhysical))) throw refused();
                }
            }
        }
        if (!plan.inventory().equals(actualInventory)) throw refused();
        var identities = TenantFieldInstallInspector.identities(connection);
        if (!identities.equals(plan.targets().stream().map(ColumnUpgradeTarget::identity).toList())) throw refused();
        var excluded = new java.util.HashSet<String>();
        for (var target : plan.targets()) {
            if (target == null || target.versions() == null || target.original() == null || target.original().payload() == null
                || target.original().columns() == null || target.original().columns().isEmpty()) throw refused();
            rejectCaseAliases(target.versions(), columns.template(), columns.versionName());
            requireColumnUpgradePrerequisites(owner, plan.catalogSha256(), target.versions(), columns);
            if (target.installed() != target.versions().containsKey(columns.versionName())
                || !matchesColumnTemplate(owner, plan.catalogSha256(), target.versions(), columns, plan.templateSha256())
                || target.installed() && !plan.migrationSha256().equals(target.versions().get(columns.versionName()).sha256())) throw refused();
            if (columns == FUND_ACCOUNT_UPGRADE) {
                String settlement = prefix(target.identity()) + SETTLEMENT_METHOD_UPGRADE.table();
                if (!plan.inventory().containsKey(settlement) || target.settlementOriginal() == null
                        || target.settlementOriginal().payload() == null || target.settlementOriginal().columns() == null
                        || target.settlementOriginal().columns().isEmpty()) throw refused();
                if (!target.installed()) excluded.add(settlement);
            } else if (target.settlementOriginal() != null) throw refused();
            if (columns == SUBJECT_LIFECYCLE_UPGRADE) {
                if (target.unresolvedSubjectVersions() == null) throw refused();
                requireSubjectLifecycleSources(connection, owner, plan.catalogSha256(), prefix(target.identity()));
            } else if (target.unresolvedSubjectVersions() != null) throw refused();
            if (columns == SUBJECT_UPGRADE && target.versions().containsKey(SUBJECT_LIFECYCLE_VERSION)) {
                String prefix = prefix(target.identity());
                if (columnShape(connection, prefix + SUBJECT_LIFECYCLE_UPGRADE.table(),
                    columnNative(owner, plan.catalogSha256(), SUBJECT_LIFECYCLE_SHA, SUBJECT_LIFECYCLE_UPGRADE),
                    SUBJECT_LIFECYCLE_UPGRADE) != 1) throw refused();
            }
            // 这两次升级共用模板摘要；具名版本和同一模板中另一张受影响表的结构须一致。
            ColumnUpgrade companion = columns == ROLE_REMARK_UPGRADE ? MEMBER_REVISION_UPGRADE
                : columns == MEMBER_REVISION_UPGRADE && target.versions().containsKey(ROLE_REMARK_UPGRADE.versionName())
                    ? ROLE_REMARK_UPGRADE : null;
            if (companion != null) {
                String sourceSha = owner.fixedSourceSha256(companion.migrationSource(), plan.catalogSha256());
                requireNative(connection, prefix(target.identity()) + companion.table(),
                    columnNative(owner, plan.catalogSha256(), sourceSha, companion));
            }
            if (!target.installed()) { excluded.add(prefix(target.identity()) + columns.table()); excluded.add(prefix(target.identity()) + "schema_version"); }
        }
        var keep = new java.util.HashSet<>(plan.inventory().keySet()); keep.removeAll(excluded);
        if (!keep.equals(plan.keep().keySet())) throw refused();
        columnNative(owner, plan.catalogSha256(), plan.migrationSha256(), columns);
    }

    private static void requireSubjectLifecycleSources(Connection connection, TenantTableGroupProvisioner owner,
            String catalog, String prefix) throws Exception {
        for (String logicalName : List.of("accounting_subject_year_version", "accounting_subject_year_event")) {
            String source = owner.fixedColumnUpgradeNativeShowCreate(logicalName, catalog);
            var header = REFERENCE_HEADER.matcher(source);
            if (!header.find()) throw refused();
            requireNative(connection, prefix + logicalName, TenantTableStructure.canonicalShowCreate(source, header.group(1)));
        }
    }

    // 本版以前没有全局归档事实。年度停用、迁移基线或空记录都不能证明曾启用或从未启用。
    // 历史启用必须是原正式动作且仍可绑定同一年度关系，未识别事件和冲突关系保留待核。
    private static String subjectLifecycleActiveProof(String prefix) {
        String relations = "`" + prefix + "accounting_subject_year_version`";
        String events = "`" + prefix + "accounting_subject_year_event`";
        return """
            v.version_code <> ''
            AND EXISTS (
                SELECT 1 FROM %1$s y
                WHERE y.version_code = v.version_code
                  AND (BINARY y.status = BINARY '启用' AND y.active_year = y.year
                    OR EXISTS (
                        SELECT 1 FROM %2$s e
                        WHERE e.version_code = y.version_code AND e.year = y.year
                          AND BINARY e.action_code = BINARY '启用' AND e.event_id > 0
                          AND e.source_snapshot_json IS NULL
                          AND e.effective_at_iso IS NOT NULL AND e.effective_at_iso <> ''
                          AND e.operator_identifier <> '' AND e.change_reason <> ''
                    )
                  )
            )
            AND NOT EXISTS (
                SELECT 1 FROM %1$s y WHERE y.version_code = v.version_code
                  AND (
                    BINARY y.version_code <> BINARY v.version_code
                    OR BINARY y.status NOT IN (BINARY '启用', BINARY '停用')
                    OR NOT (y.active_year <=> CASE WHEN BINARY y.status = BINARY '启用' THEN y.year ELSE NULL END)
                    OR BINARY y.status <> COALESCE(
                        (SELECT BINARY e.action_code FROM %2$s e
                         WHERE e.version_code = y.version_code AND e.year = y.year
                           AND BINARY e.action_code IN (BINARY '启用', BINARY '停用')
                         ORDER BY e.event_id DESC LIMIT 1),
                        BINARY y.status
                    )
                  )
            )
            AND NOT EXISTS (
                SELECT 1 FROM %2$s e WHERE e.version_code = v.version_code
                  AND (BINARY e.version_code <> BINARY v.version_code
                    OR BINARY e.action_code NOT IN (BINARY '迁移基线', BINARY '启用', BINARY '停用')
                    OR NOT EXISTS (
                        SELECT 1 FROM %1$s y WHERE y.version_code = e.version_code AND y.year = e.year
                    )
                  )
            )
            """.formatted(relations, events).strip();
    }

    private static List<String> unresolvedSubjectVersions(Connection connection, String prefix, boolean installed) throws Exception {
        String unresolved = installed ? "v.lifecycle_status IS NULL" : "NOT (" + subjectLifecycleActiveProof(prefix) + ")";
        String sql = "SELECT v.version_code FROM `" + prefix + "accounting_subject_version` v WHERE " + unresolved
            + " ORDER BY BINARY v.version_code";
        var result = new ArrayList<String>();
        try (var query = connection.createStatement(); var rows = query.executeQuery(sql)) {
            while (rows.next()) result.add(rows.getString(1));
            if (rows.getWarnings() != null || query.getWarnings() != null) throw refused();
        }
        return List.copyOf(result);
    }

    private static String subjectLifecycleBackfillSql(String prefix) {
        return "UPDATE `" + prefix + "accounting_subject_version` v SET lifecycle_status = 'ACTIVE', update_time = v.update_time"
            + " WHERE v.lifecycle_status IS NULL AND " + subjectLifecycleActiveProof(prefix);
    }

    private static String subjectLifecycleMismatchSql(String prefix) {
        return "SELECT COUNT(*) FROM `" + prefix + "accounting_subject_version` v WHERE NOT (BINARY v.lifecycle_status <=> CASE WHEN "
            + subjectLifecycleActiveProof(prefix) + " THEN BINARY 'ACTIVE' ELSE NULL END)";
    }

    private static boolean columnVersionsApplied(Connection connection, ColumnUpgradePlan plan, ColumnUpgradeTarget target, ColumnUpgrade columns) throws Exception {
        var actual = TenantFieldInstallInspector.versions(connection, prefix(target.identity()) + "schema_version");
        if (actual.equals(target.versions())) return target.installed();
        if (target.installed()) throw refused();
        var expected = new TreeMap<>(target.versions());
        var base = expected.get(columns.template()); var migration = actual.get(columns.versionName());
        if (base == null || migration == null || !plan.migrationSha256().equals(migration.sha256())) throw refused();
        expected.put(columns.template(), new TenantFieldInstallInspector.Version(plan.templateSha256(), base.createTime()));
        expected.put(columns.versionName(), migration);
        if (!expected.equals(actual)) throw refused();
        return true;
    }

    private static void requirePositiveFundRevisions(Connection connection, String table) throws SQLException {
        if (number(connection, "SELECT COUNT(*) FROM `" + table + "` WHERE revision < 1") != 0) throw refused();
    }

    private static String columnCreatedTable(ColumnUpgrade columns) {
        if (columns == FUND_ACCOUNT_UPGRADE) return "fund_master_request";
        return columns == PRINT_VERSION_UPGRADE ? "print_template_version" : null;
    }

    private static void requireCreatedTable(Connection connection, TenantTableGroupProvisioner owner,
            String catalog, String physical, String logical) throws Exception {
        String sql = owner.fixedTableUpgradeNativeShowCreate(logical, catalog);
        var header = REFERENCE_HEADER.matcher(sql);
        if (!header.find()) throw refused();
        requireNative(connection, physical, TenantTableStructure.canonicalShowCreate(sql, header.group(1)));
    }

    private static int columnVersionOperation(ColumnUpgrade columns) {
        return columns == FUND_ACCOUNT_UPGRADE ? 3 : columns == PRINT_VERSION_UPGRADE ? 2 : 1;
    }

    private static void checkColumnUpgrade(Connection connection, long connectionId, TenantTableGroupProvisioner owner,
        ColumnUpgradePlan plan, ColumnUpgradeJournal journal, GuardWatch watch, ColumnUpgrade columns) throws Exception {
        stage = "GUARD"; watch.requireHealthy(); quiet(connection, connectionId, watch.monitorId(), connectionId); journal.verify();
        Path receipt = Path.of(plan.receiptPath());
        if (!plan.receiptSha256().equals(sha(Files.readAllBytes(receipt)))) throw refused();
        backup("VerifyAuditBackup", receipt);
        if (!plan.receiptSha256().equals(sha(Files.readAllBytes(receipt)))) throw refused();
        validateColumnUpgradePlan(connection, owner, plan, columns);
        if (!plan.keep().equals(TenantFieldInstallInspector.keep(connection, plan.keep().keySet().stream().sorted().toList()))) throw refused();
        String targetNative = columnNative(owner, plan.catalogSha256(), plan.migrationSha256(), columns);
        for (var target : plan.targets()) {
            int progress = journal.progress(target.identity().id());
            String prefix = prefix(target.identity()), table = prefix + columns.table();
            requireNative(connection, prefix + "schema_version", nativeVersion(owner, plan.catalogSha256()));
            int shape = columnShape(connection, table, targetNative, columns);
            boolean version = columnVersionsApplied(connection, plan, target, columns);
            int versionStep = columnVersionOperation(columns) * 2;
            if (columns == FUND_ACCOUNT_UPGRADE) {
                String settlement = prefix + SETTLEMENT_METHOD_UPGRADE.table();
                int second = columnShape(connection, settlement,
                    columnNative(owner, plan.catalogSha256(), plan.migrationSha256(), SETTLEMENT_METHOD_UPGRADE), SETTLEMENT_METHOD_UPGRADE);
                if (target.installed()) {
                    if (second != 1) throw refused();
                    requirePositiveFundRevisions(connection, settlement);
                    requirePositiveFundRevisions(connection, table);
                } else {
                    if ((progress <= 2 && second != 0) || (progress >= 4 && second != 1)) throw refused();
                    if (second == 1 && number(connection, "SELECT COUNT(*) FROM `" + settlement + "` WHERE revision <> 1") != 0) throw refused();
                }
                if (!target.settlementOriginal().equals(originalRows(connection, settlement, target.installed() ? null : "revision", "id"))) throw refused();
            }
            String createdTable = columnCreatedTable(columns);
            if (createdTable != null) {
                String createdPhysical = prefix + createdTable;
                boolean exists = TenantFieldInstallInspector.inventory(connection).containsKey(createdPhysical);
                if (target.installed() ? !exists : (progress <= versionStep - 2 && exists || progress >= versionStep && !exists)) throw refused();
                if (exists) {
                    requireCreatedTable(connection, owner, plan.catalogSha256(), createdPhysical, createdTable);
                    if (!target.installed() && number(connection, "SELECT COUNT(*) FROM `" + createdPhysical + "`") != 0) throw refused();
                }
            }
            if (target.installed()) {
                if (progress != 0 || shape != 1 || !version) throw refused();
            } else {
                if (progress < 0 || progress > versionStep + 2) throw refused();
                int expected = Math.min(1, progress / 2);
                if (shape != expected && (progress % 2 == 0 || expected == 1 || shape != expected + 1)
                    || progress <= versionStep && version || progress == versionStep + 2 && !version) throw refused();
                if (shape > 0 && !(columns == SUBJECT_LIFECYCLE_UPGRADE && version)) {
                    String predicate = columns == PRINT_VERSION_UPGRADE
                        ? "revision <> 1 OR current_version_id IS NOT NULL OR source_domain IS NOT NULL OR source_template_id IS NOT NULL OR source_version_id IS NOT NULL"
                        : columns == FUND_ACCOUNT_UPGRADE ? "revision <> 1"
                        : columns == SUBJECT_CODE_RETIRED_UPGRADE ? "code_retired <> 0"
                        : columns == VOUCHER_DRAFT_UPGRADE ? "draft_revision <> 1 OR manual_origin_verified IS NOT NULL"
                        : columns == MEMBER_REVISION_UPGRADE ? "member_revision <> 1" : columns.columns().stream()
                        .map(name -> "`" + name + "` IS NOT NULL").collect(java.util.stream.Collectors.joining(" OR "));
                    if (number(connection, "SELECT COUNT(*) FROM `" + table + "` WHERE " + predicate) != 0) throw refused();
                }
            }
            if (columns == SUBJECT_LIFECYCLE_UPGRADE) {
                if (!target.unresolvedSubjectVersions().equals(unresolvedSubjectVersions(connection, prefix, target.installed()))) {
                    throw refused();
                }
                if (!target.installed() && version && number(connection, subjectLifecycleMismatchSql(prefix)) != 0) {
                    throw refused();
                }
            }
            if (!target.original().equals(originalRows(connection, table, target.installed() ? null : String.join(",", columns.columns()),
                columns.rowOrder()))) throw refused();
        }
        watch.requireHealthy();
    }

    private static void executeColumnUpgrade(Connection connection, long connectionId, Connection monitor, long monitorId,
        TenantTableGroupProvisioner owner, ColumnUpgradePlan plan, String planSha, Path planPath, boolean resume, ColumnUpgrade columns) throws Exception {
        validateColumnUpgradePlan(connection, owner, plan, columns);
        Path directory = planPath.resolveSibling(columns.journalPrefix() + planSha.toLowerCase(Locale.ROOT));
        var binding = new JournalBinding(1, columns.kind(), planSha, plan.toolSha256(), plan.receiptSha256(), plan.catalogSha256(), plan.database().serverUuid());
        if (resume) { if (!Files.isDirectory(directory) || Files.isSymbolicLink(directory)) throw refused(); }
        else {
            Files.createDirectory(directory);
            Files.write(directory.resolve("binding.json"), JSON.writeValueAsBytes(binding),
                StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, StandardOpenOption.SYNC);
        }
        var journal = new ColumnUpgradeJournal(directory, planPath, binding, plan, columns);
        try (var watch = new GuardWatch(monitor, monitorId, connectionId, directory)) {
            checkColumnUpgrade(connection, connectionId, owner, plan, journal, watch, columns);
            for (var target : plan.targets()) {
                if (target.installed()) continue;
                while (journal.progress(target.identity().id()) < (columnVersionOperation(columns) + 1) * 2) {
                    checkColumnUpgrade(connection, connectionId, owner, plan, journal, watch, columns);
                    int progress = journal.progress(target.identity().id()), operation = progress / 2;
                    if (progress % 2 == 0) journal.add(target, connectionId);
                    checkColumnUpgrade(connection, connectionId, owner, plan, journal, watch, columns);
                    if (operation == 0) {
                        int shape = columnShape(connection, prefix(target.identity()) + columns.table(),
                            columnNative(owner, plan.catalogSha256(), plan.migrationSha256(), columns), columns);
                        if (shape == 0) guardedNoticeDdl(connection, sourceStatements(columns.migrationSource(), plan.migrationSha256()).getFirst(), target.identity().tenantCode(), watch);
                    } else if (columns == FUND_ACCOUNT_UPGRADE && operation == 1) {
                        String settlement = prefix(target.identity()) + SETTLEMENT_METHOD_UPGRADE.table();
                        String structure = columnNative(owner, plan.catalogSha256(), plan.migrationSha256(), SETTLEMENT_METHOD_UPGRADE);
                        if (columnShape(connection, settlement, structure, SETTLEMENT_METHOD_UPGRADE) == 0)
                            guardedNoticeDdl(connection, sourceStatements(columns.migrationSource(), plan.migrationSha256()).get(operation), target.identity().tenantCode(), watch);
                        if (columnShape(connection, settlement, structure, SETTLEMENT_METHOD_UPGRADE) != 1) throw refused();
                    } else if (operation < columnVersionOperation(columns)) {
                        String createdTable = columnCreatedTable(columns);
                        String createdPhysical = prefix(target.identity()) + createdTable;
                        if (!TenantFieldInstallInspector.inventory(connection).containsKey(createdPhysical))
                            guardedNoticeDdl(connection, sourceStatements(columns.migrationSource(), plan.migrationSha256()).get(operation), target.identity().tenantCode(), watch);
                        requireCreatedTable(connection, owner, plan.catalogSha256(), createdPhysical, createdTable);
                    } else if (!columnVersionsApplied(connection, plan, target, columns)) {
                        noticeTransaction(connection, watch, () -> {
                            String prefix = prefix(target.identity());
                            String version = prefix + "schema_version";
                            if (columns == SUBJECT_LIFECYCLE_UPGRADE) {
                                executeNoticeDml(connection, subjectLifecycleBackfillSql(prefix));
                                if (number(connection, subjectLifecycleMismatchSql(prefix)) != 0) throw refused();
                            }
                            var old = target.versions().get(columns.template());
                            try (var update = connection.prepareStatement(versionUpdateSql(version))) {
                                update.setString(1, plan.templateSha256()); update.setString(2, columns.template()); update.setString(3, old.sha256());
                                update.setTimestamp(4, Timestamp.valueOf(java.time.LocalDateTime.parse(old.createTime())));
                                if (update.executeUpdate() != 1 || update.getWarnings() != null) throw refused();
                            }
                            insertNoticeVersion(connection, version, columns.versionName(), plan.migrationSha256());
                        });
                    }
                    checkColumnUpgrade(connection, connectionId, owner, plan, journal, watch, columns);
                    if (operation == 0 ? columnShape(connection, prefix(target.identity()) + columns.table(),
                        columnNative(owner, plan.catalogSha256(), plan.migrationSha256(), columns), columns) != 1
                        : operation == columnVersionOperation(columns) && !columnVersionsApplied(connection, plan, target, columns)) throw refused();
                    journal.add(target, connectionId);
                    checkColumnUpgrade(connection, connectionId, owner, plan, journal, watch, columns);
                }
            }
        }
    }

    private static final class ColumnUpgradeJournal {
        private final Path directory, planPath;
        private final JournalBinding binding;
        private final ColumnUpgradePlan plan;
        private final ColumnUpgrade columns;
        private final Map<Long, ColumnUpgradeTarget> targets = new HashMap<>();
        private final Map<Long, Integer> progress = new HashMap<>();
        private String previous = "0".repeat(64); private int count;
        ColumnUpgradeJournal(Path directory, Path planPath, JournalBinding binding, ColumnUpgradePlan plan, ColumnUpgrade columns) throws Exception {
            this.directory = directory; this.planPath = planPath; this.binding = binding; this.plan = plan; this.columns = columns;
            Path saved = directory.resolve("binding.json");
            if (Files.isSymbolicLink(directory) || Files.isSymbolicLink(saved)
                || !binding.equals(JSON.readValue(Files.readAllBytes(saved), JournalBinding.class))) throw refused();
            for (var target : plan.targets()) if (targets.put(target.identity().id(), target) != null) throw refused();
            List<Path> files;
            try (var paths = Files.list(directory)) { files = paths.filter(path -> !"binding.json".equals(path.getFileName().toString())).sorted().toList(); }
            for (Path path : files) {
                if (!path.getFileName().toString().equals(String.format(Locale.ROOT, "event-%06d.json", ++count))
                    || Files.isSymbolicLink(path) || !Files.isRegularFile(path)) throw refused();
                byte[] bytes = Files.readAllBytes(path); Event event = JSON.readValue(bytes, Event.class);
                ColumnUpgradeTarget target = targets.get(event.tenantId()); int index = progress(event.tenantId());
                if (target == null || target.installed() || index >= (columnVersionOperation(columns) + 1) * 2 || !step(index).equals(event.step())
                    || !binding.planSha256().equals(event.planSha256()) || !previous.equals(event.previousSha256())
                    || event.connectionId() <= 0 || !expectedSql(target, index).equals(event.sqlSha256())) throw refused();
                progress.put(event.tenantId(), index + 1); previous = sha(bytes);
            }
        }
        int progress(long id) { return progress.getOrDefault(id, 0); }
        private String step(int index) {
            var steps = columns == FUND_ACCOUNT_UPGRADE ? List.of("ACCOUNT_REVISION","SETTLEMENT_REVISION","RECEIPT_TABLE","VERSION")
                : columns == PRINT_VERSION_UPGRADE ? List.of("SCHEMA","HISTORY_TABLE","VERSION") : COLUMN_UPGRADE_STEPS;
            return steps.get(index / 2) + (index % 2 == 0 ? "_STARTED" : "_DONE");
        }
        void verify() throws Exception {
            if (Files.isSymbolicLink(planPath) || !binding.planSha256().equals(sha(Files.readAllBytes(planPath)))) throw refused();
            var actual = new ColumnUpgradeJournal(directory, planPath, binding, plan, columns);
            if (actual.count != count || !actual.previous.equals(previous) || !actual.progress.equals(progress)) throw refused();
        }
        void add(ColumnUpgradeTarget target, long connectionId) throws Exception {
            int index = progress(target.identity().id());
            if (target.installed() || index >= (columnVersionOperation(columns) + 1) * 2) throw refused();
            var event = new Event(binding.planSha256(), previous, target.identity().id(), step(index), connectionId, expectedSql(target, index));
            byte[] bytes = JSON.writeValueAsBytes(event);
            Files.write(directory.resolve(String.format(Locale.ROOT, "event-%06d.json", ++count)), bytes,
                StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, StandardOpenOption.SYNC);
            previous = sha(bytes); progress.put(target.identity().id(), index + 1);
        }
        private String expectedSql(ColumnUpgradeTarget target, int index) throws Exception {
            int operation = index / 2;
            String sql = operation < columnVersionOperation(columns) ? render(sourceStatements(columns.migrationSource(), plan.migrationSha256()).get(operation), target.identity().tenantCode())
                : versionUpdateSql(prefix(target.identity()) + "schema_version") + "\n" + versionInsertSql(prefix(target.identity()) + "schema_version")
                    + "\n" + columns.template() + "\n" + plan.templateSha256() + "\n" + columns.versionName() + "\n" + plan.migrationSha256();
            if (columns == SUBJECT_LIFECYCLE_UPGRADE && operation == columnVersionOperation(columns)) {
                sql = subjectLifecycleBackfillSql(prefix(target.identity())) + "\n" + sql;
            }
            return sha(sql.getBytes(StandardCharsets.UTF_8));
        }
    }

    private static NoticePlan inspectNotice(Connection connection, TenantTableGroupProvisioner owner, Path receipt,
                                            String receiptSha, String toolSha) throws Exception {
        String catalog=owner.currentCatalogSha256();
        String noticeSha=owner.fixedSourceSha256(TenantTableDefinitionSources.NOTICE_RELIABLE,catalog);
        String voucherSha=owner.fixedSourceSha256(TenantTableDefinitionSources.VOUCHER_CREATOR,catalog);
        String wecomSha=owner.fixedSourceSha256(TenantTableDefinitionSources.WECOM_SOURCE_EPOCH,catalog);
        String commandSha=owner.fixedSourceSha256(TenantTableDefinitionSources.PERIOD_CLOSE_COMMAND,catalog);
        String roleSha=owner.fixedSourceSha256(TenantTableDefinitionSources.ROLE_REVISION,catalog);
        String channelPreferenceSha=owner.fixedSourceSha256(TenantTableDefinitionSources.NOTICE_CHANNEL_PREFERENCE,catalog);
        String wecomReviewSha=owner.fixedSourceSha256(TenantTableDefinitionSources.WECOM_BINDING_REVIEW,catalog);
        String wecomBudgetSha=owner.fixedSourceSha256(TenantTableDefinitionSources.WECOM_FIRST_VERIFICATION_BUDGET,catalog);
        String currentVoucherTemplateSha=owner.fixedSourceSha256("sql/templates/voucher_core_v1.sql",catalog);
        String wecomTemplateSha=owner.fixedSourceSha256(TenantTableDefinitionSources.WECOM_CONFIGURATION_CURRENT,catalog);
        String wecomBaseSha=owner.fixedSourceSha256(TenantTableDefinitionSources.WECOM_CONFIGURATION,catalog);
        noticeStatements(noticeSha); voucherStatements(voucherSha); wecomStatements(wecomSha,wecomTemplateSha);commandStatements(commandSha);roleStatements(roleSha);channelPreferenceStatements(channelPreferenceSha);
        wecomReviewStatements(wecomReviewSha);wecomBudgetStatements(wecomBudgetSha);
        var identities=TenantFieldInstallInspector.identities(connection);
        if (identities.isEmpty()) throw refused();
        var inventory=TenantFieldInstallInspector.inventory(connection);
        var excluded=new java.util.HashSet<String>();
        var targets=new ArrayList<NoticeTarget>();
        for (var identity:identities) {
            String prefix=prefix(identity), version=prefix+"schema_version";
            if (!inventory.containsKey(version) || !inventory.containsKey(prefix+"notice")
                    || !inventory.containsKey(prefix+"voucher") || !inventory.containsKey(prefix+"voucher_entry_template") || !inventory.containsKey(prefix+"role") || !inventory.containsKey(prefix+"role_field_permission")) throw refused();
            requireNative(connection,version,nativeVersion(owner,catalog));
            requireNative(connection,prefix+"notice",noticeNative(owner,catalog,"notice"));
            var versions=TenantFieldInstallInspector.versions(connection,version);
            rejectCaseAliases(versions, NOTICE_VERSION,VOUCHER_VERSION,WECOM_VERSION,WECOM_BASE_VERSION,VOUCHER_TEMPLATE,WECOM_TEMPLATE,PERIOD_COMMAND_VERSION,ROLE_REVISION_VERSION,CHANNEL_PREFERENCE_VERSION,WECOM_REVIEW_VERSION,WECOM_BUDGET_VERSION);
            boolean noticeInstalled=versions.containsKey(NOTICE_VERSION);
            if (noticeInstalled && !noticeSha.equals(versions.get(NOTICE_VERSION).sha256())) throw refused();
            if (!noticeInstalled) requireNoticeHistorySource(connection, prefix);
            for (String name:NOTICE_TABLES) {
                boolean exists=inventory.containsKey(prefix+name);
                if (exists!=noticeInstalled) throw refused();
                if (exists) requireNative(connection,prefix+name,noticeNative(owner,catalog,name));
            }
            boolean voucherInstalled=versions.containsKey(VOUCHER_VERSION);
            if (voucherEverPostedInstalled(versions) && !voucherInstalled
                    || !(voucherInstalled ? voucherTemplateVersionMatches(versions, currentVoucherTemplateSha)
                        : versionSha(versions, VOUCHER_TEMPLATE, VOUCHER_LEGACY_TEMPLATE_SHA))
                    || voucherInstalled && !voucherSha.equals(versions.get(VOUCHER_VERSION).sha256())) throw refused();
            var original=new TreeMap<String,OriginalRows>();
            for (String name:List.of("voucher","voucher_entry_template")) {
                String physical=prefix+name;
                if (voucherInstalled) requireNative(connection,physical,noticeNativeForVersion(owner,catalog,name,versions));
                else {
                    String actual=TenantTableStructure.canonicalShowCreate(TenantFieldInstallInspector.showCreate(connection,physical),physical);
                    if (!VOUCHER_LEGACY_NATIVE_SHA.get(name).equals(sha(actual.getBytes(StandardCharsets.UTF_8)))) throw refused();
                    original.put(name,originalRows(connection,physical,null,orderKey(name)));
                    excluded.add(physical);
                }
            }
            boolean wecomExists=inventory.containsKey(prefix+"wecom_config");
            boolean wecomInstalled=versions.containsKey(WECOM_VERSION);
            WecomOrigin wecom;
            if (wecomInstalled) {
                if (!wecomExists || !versionSha(versions,WECOM_VERSION,wecomSha)
                        || !versionSha(versions,WECOM_BASE_VERSION,wecomBaseSha)
                        || !versionSha(versions,WECOM_TEMPLATE,wecomTemplateSha)) throw refused();
                requireNative(connection,prefix+"wecom_config",noticeNative(owner,catalog,"wecom_config"));
                wecom=WecomOrigin.INSTALLED;
            } else if (wecomExists) {
                if (!versionSha(versions,WECOM_BASE_VERSION,wecomBaseSha) || versions.containsKey(WECOM_TEMPLATE)) throw refused();
                requireNative(connection,prefix+"wecom_config",withoutEpoch(noticeNative(owner,catalog,"wecom_config")));
                original.put("wecom_config",originalRows(connection,prefix+"wecom_config",null,"id"));
                excluded.add(prefix+"wecom_config"); wecom=WecomOrigin.LEGACY;
            } else {
                if (versions.containsKey(WECOM_BASE_VERSION) || versions.containsKey(WECOM_TEMPLATE)) throw refused();
                wecom=WecomOrigin.MISSING;
            }
            boolean commandInstalled=versions.containsKey(PERIOD_COMMAND_VERSION);
            boolean commandExists=inventory.containsKey(prefix+"accounting_period_close_command");
            if(commandInstalled!=commandExists || commandInstalled && !versionSha(versions,PERIOD_COMMAND_VERSION,commandSha))throw refused();
            if (commandExists) AdditiveUpgrade.PERIOD.requireCommandStructure(connection, owner, catalog,
                prefix + "accounting_period_close_command", versions);
            boolean roleInstalled=versions.containsKey(ROLE_REVISION_VERSION);
            if(roleInstalled && !versionSha(versions,ROLE_REVISION_VERSION,roleSha))throw refused();
            String role=prefix+"role", roleNative=noticeNativeForVersion(owner,catalog,"role",versions);
            requireNative(connection,role,roleInstalled?roleNative:withoutRoleRevision(roleNative));
            requireNative(connection,prefix+"role_field_permission",noticeNative(owner,catalog,"role_field_permission"));
            var roleRevisions=readRoleBaseline(connection,prefix,roleInstalled,false);
            original.put("role",originalRows(connection,role,roleInstalled?"revision":null,"id"));excluded.add(role);
            boolean channelPreferenceInstalled=versions.containsKey(CHANNEL_PREFERENCE_VERSION);
            boolean channelPreferenceExists=inventory.containsKey(prefix+"notice_channel_preference");
            if(channelPreferenceInstalled!=channelPreferenceExists
                    || channelPreferenceInstalled && !versionSha(versions,CHANNEL_PREFERENCE_VERSION,channelPreferenceSha))throw refused();
            if(channelPreferenceExists)requireNative(connection,prefix+"notice_channel_preference",noticeNative(owner,catalog,"notice_channel_preference"));
            boolean reviewInstalled=versions.containsKey(WECOM_REVIEW_VERSION),budgetInstalled=versions.containsKey(WECOM_BUDGET_VERSION);
            boolean reviewExists=inventory.containsKey(prefix+"wecom_binding_review"),budgetExists=inventory.containsKey(prefix+"wecom_first_verification_budget");
            if(reviewInstalled!=reviewExists || budgetInstalled!=budgetExists
                    || reviewInstalled && !channelPreferenceInstalled || budgetInstalled && !reviewInstalled
                    || reviewInstalled && !versionSha(versions,WECOM_REVIEW_VERSION,wecomReviewSha)
                    || budgetInstalled && !versionSha(versions,WECOM_BUDGET_VERSION,wecomBudgetSha))throw refused();
            if(reviewExists)requireNative(connection,prefix+"wecom_binding_review",noticeNative(owner,catalog,"wecom_binding_review"));
            if(budgetExists)requireNative(connection,prefix+"wecom_first_verification_budget",noticeNative(owner,catalog,"wecom_first_verification_budget"));
            if (!noticeInstalled || !voucherInstalled || wecom!=WecomOrigin.INSTALLED || !commandInstalled || !roleInstalled || !channelPreferenceInstalled || !reviewInstalled || !budgetInstalled) excluded.add(version);
            targets.add(new NoticeTarget(identity,versions,noticeInstalled,voucherInstalled,wecom,commandInstalled,roleInstalled,channelPreferenceInstalled,reviewInstalled,budgetInstalled,roleRevisions,Map.copyOf(original)));
        }
        var keep=TenantFieldInstallInspector.keep(connection,inventory.keySet().stream().filter(name -> !excluded.contains(name)).sorted().toList());
        var plan=new NoticePlan(1,NOTICE_KIND,toolSha,catalog,noticeSha,voucherSha,wecomSha,commandSha,roleSha,channelPreferenceSha,wecomReviewSha,wecomBudgetSha,VOUCHER_BEFORE_EVER_POSTED_TEMPLATE_SHA,wecomTemplateSha,
            wecomBaseSha,receipt.toString(),receiptSha,database(connection).database(),inventory,keep,List.copyOf(targets));
        validateNoticePlan(connection,owner,plan);
        return plan;
    }

    private static void rejectCaseAliases(Map<String,TenantFieldInstallInspector.Version> versions,String... names) throws Exception {
        for (String name:names) if (versions.keySet().stream().anyMatch(code -> code.equalsIgnoreCase(name) && !code.equals(name))) throw refused();
    }
    private static boolean versionSha(Map<String,TenantFieldInstallInspector.Version> versions,String code,String hash) {
        var row=versions.get(code); return row!=null && hash.equals(row.sha256());
    }
    private static String noticeNative(TenantTableGroupProvisioner owner,String catalog,String name) throws Exception {
        String sql=owner.fixedNoticeUpgradeNativeShowCreate(name,catalog);
        var header=REFERENCE_HEADER.matcher(sql);if (!header.find()) throw refused();
        return TenantTableStructure.canonicalShowCreate(sql,header.group(1));
    }

    private static String noticeNativeForVersion(TenantTableGroupProvisioner owner, String catalog, String name,
        Map<String, TenantFieldInstallInspector.Version> versions) throws Exception {
        if ("role".equals(name)) {
            String remarkSha = owner.fixedSourceSha256(TenantTableDefinitionSources.ROLE_REMARK, catalog);
            String currentRole = columnNative(owner, catalog, remarkSha, ROLE_REMARK_UPGRADE);
            return roleRemarkInstalled(owner, catalog, versions) ? currentRole : columnNativeBefore(currentRole, ROLE_REMARK_UPGRADE);
        }
        String current = noticeNative(owner, catalog, name);
        return "voucher".equals(name) ? voucherNativeForVersion(current, versions) : current;
    }
    private static String withoutEpoch(String canonical) throws Exception {
        var pattern=Pattern.compile("(?m)^[ \\t]*`source_identity_epoch`[^\\r\\n]*,\\r?\\n");
        var match=pattern.matcher(canonical);if (!match.find()) throw refused();
        String old=match.replaceFirst("");if (pattern.matcher(old).find()) throw refused();return old;
    }
    private static String withoutRoleRevision(String canonical) throws Exception {
        var pattern=Pattern.compile("(?m)^[ \\t]*`revision`[^\\r\\n]*,\\r?\\n");
        var match=pattern.matcher(canonical);if(!match.find())throw refused();
        String old=match.replaceFirst("");if(pattern.matcher(old).find())throw refused();return old;
    }
    private static String strictRoleText(byte[] bytes,int maxBytes,int maxCodePoints) throws Exception {
        if(bytes==null || bytes.length==0 || bytes.length>maxBytes)throw refused();
        String text=StandardCharsets.UTF_8.newDecoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
            .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
        if(text.isEmpty() || text.codePointCount(0,text.length())>maxCodePoints)throw refused();return text;
    }
    private static List<RoleRevision> readRoleBaseline(Connection connection,String prefix,boolean hasRevision,boolean lock) throws Exception {
        if(prefix==null || !prefix.matches("[a-z0-9]{1,32}_"))throw refused();
        var result=new ArrayList<RoleRevision>();var roles=new java.util.HashSet<Long>();var codes=new java.util.HashSet<String>();
        String sql="SELECT id,role_code,role_name,data_scope,permissions,preset,enabled,"
            +(hasRevision?"revision":"NULL")+" FROM `"+prefix+"role` ORDER BY id"+(lock?" FOR UPDATE":"");
        try(var statement=connection.createStatement();var rows=statement.executeQuery(sql)) {
            while(rows.next()) {
                long id=rows.getLong(1);if(rows.wasNull() || id<=0 || !roles.add(id))throw refused();
                byte[] roleCode=rows.getBytes(2);strictRoleText(roleCode,256,256);
                if(!codes.add(java.util.Base64.getEncoder().encodeToString(roleCode)) || rows.getString(3)==null
                        || !("ALL".equals(rows.getString(4)) || "SELF".equals(rows.getString(4))))throw refused();
                String permissions=rows.getString(5);if(permissions==null)throw refused();
                var parsed=JSON.readTree(permissions);
                if(parsed==null || !parsed.isArray())throw refused();
                for(var permission:parsed)if(!permission.isTextual())throw refused();
                int preset=rows.getInt(6);if(rows.wasNull() || preset<0 || preset>1)throw refused();
                int enabled=rows.getInt(7);if(rows.wasNull() || enabled<0 || enabled>1)throw refused();
                long raw=rows.getLong(8);Long revision=rows.wasNull()?null:raw;
                if(revision!=null && revision<=0)throw refused();result.add(new RoleRevision(id,revision));
            }
            if(rows.getWarnings()!=null || statement.getWarnings()!=null)throw refused();
        }
        String ruleSql="SELECT role_id,resource_code,field_code,access_level,revision FROM `"+prefix+"role_field_permission` "
            +"ORDER BY role_id,resource_code,field_code"+(lock?" FOR UPDATE":"");
        try(var statement=connection.createStatement();var rows=statement.executeQuery(ruleSql)) {
            while(rows.next()) {
                long id=rows.getLong(1);if(rows.wasNull() || id<=0 || !roles.contains(id))throw refused();
                strictRoleText(rows.getBytes(2),1024,256);strictRoleText(rows.getBytes(3),256,64);
                String level=rows.getString(4);long revision=rows.getLong(5);
                if(rows.wasNull() || revision<=0 || !Set.of("HIDDEN","MASKED","READ","EDIT").contains(level))throw refused();
            }
            if(rows.getWarnings()!=null || statement.getWarnings()!=null)throw refused();
        }
        return List.copyOf(result);
    }
    private static List<RoleRevision> adoptedRoleRevisions(List<RoleRevision> original) {
        return original.stream().map(row -> new RoleRevision(row.roleId(),row.previousRevision()==null?1L:row.previousRevision())).toList();
    }
    private static boolean roleBaselineApplied(Connection connection,NoticeTarget target) throws Exception {
        return adoptedRoleRevisions(target.roleRevisions()).equals(readRoleBaseline(connection,prefix(target.identity()),true,false));
    }
    private static void applyRoleBaseline(Connection connection,NoticeTarget target,GuardWatch watch) throws Exception {
        String prefix=prefix(target.identity()),table=prefix+"role";
        noticeTransaction(connection,watch,() -> {
            if(!target.roleRevisions().equals(readRoleBaseline(connection,prefix,true,true))
                    || !target.originalRows().get("role").equals(originalRows(connection,table,"revision","id")))throw refused();
            try(var update=connection.prepareStatement("UPDATE `"+table+"` SET revision=1,update_time=update_time WHERE id=? AND revision IS NULL")) {
                for(var role:target.roleRevisions())if(role.previousRevision()==null) {
                    update.setLong(1,role.roleId());if(update.executeUpdate()!=1 || update.getWarnings()!=null)throw refused();
                }
            }
            if(!adoptedRoleRevisions(target.roleRevisions()).equals(readRoleBaseline(connection,prefix,true,true))
                    || !target.originalRows().get("role").equals(originalRows(connection,table,"revision","id")))throw refused();
        });
    }
    private static String orderKey(String table) throws Exception {
        return switch(table) {case "voucher" -> "voucher_id";case "voucher_entry_template" -> "template_id";
            case "wecom_config" -> "id";default -> throw refused();};
    }
    private static OriginalRows originalRows(Connection connection,String table,String excluded,String order) throws Exception {
        ColumnUpgrade upgrade = table.length() > 64 ? null
            : table.matches("[a-z0-9_]+_auxiliary_value") ? PROJECT_PARENT_UPGRADE
            : table.matches("[a-z0-9_]+_accounting_subject") ? SUBJECT_UPGRADE
            : table.matches("[a-z0-9_]+_accounting_subject_version")
                ? ("code_retired".equals(excluded) ? SUBJECT_CODE_RETIRED_UPGRADE : SUBJECT_LIFECYCLE_UPGRADE)
            : table.matches("[a-z0-9_]+_initial_balance") ? INITIAL_BALANCE_DIRECTION_UPGRADE
            : table.matches("[a-z0-9_]+_user") ? MEMBER_REVISION_UPGRADE
            : table.matches("[a-z0-9_]+_fund_account") ? FUND_ACCOUNT_UPGRADE
            : table.matches("[a-z0-9_]+_settlement_method") ? SETTLEMENT_METHOD_UPGRADE
            : table.matches("[a-z0-9_]+_print_template") ? PRINT_VERSION_UPGRADE : null;
        boolean rule = table.matches("[a-z0-9_]+_auxiliary_rule") && table.length() <= 64;
        if (rule ? !"rule_id".equals(order) || excluded != null && !AuxiliaryRulePreparation.COLUMNS.equals(excluded)
            : upgrade != null ? !upgrade.rowOrder().equals(order)
            || excluded != null && !String.join(",", upgrade.columns()).equals(excluded)
            : !table.matches("[a-z0-9]{1,32}_(?:role|voucher|voucher_entry_template|wecom_config)") || !order.matches("[a-z][a-z0-9_]*")) throw refused();
        return projectOriginalRows(connection, table, excluded, order, upgrade != null,
            rule || upgrade == PRINT_VERSION_UPGRADE || upgrade == FUND_ACCOUNT_UPGRADE || upgrade == SETTLEMENT_METHOD_UPGRADE);
    }

    private static OriginalRows projectOriginalRows(Connection connection, String table, String excluded, String order,
        boolean binaryOrder, boolean includeAutoIncrement) throws Exception {
        Set<String> excludedColumns = excluded == null ? Set.of() : Set.of(excluded.split(","));
        List<String> orderColumns = List.of(order.split(","));
        List<String> columns=new ArrayList<>();
        try (var query=connection.prepareStatement("SELECT column_name FROM information_schema.columns WHERE table_schema=DATABASE() AND BINARY table_name=BINARY ? ORDER BY ordinal_position")) {
            query.setString(1,table);
            try (var rows=query.executeQuery()) {while(rows.next()) {String name=rows.getString(1);
                if (name==null || !name.matches("[a-z][a-z0-9_]*") || columns.contains(name)) throw refused();
                if (!excludedColumns.contains(name)) columns.add(name);
            } if (rows.getWarnings()!=null) throw refused();}
            if (query.getWarnings()!=null) throw refused();
        }
        if (columns.isEmpty() || !columns.containsAll(orderColumns)) throw refused();
        var digest=MessageDigest.getInstance("SHA-256");long count=0;
        String projection=columns.stream().map(name -> "`"+name+"`").collect(java.util.stream.Collectors.joining(","));
        String ordering = orderColumns.stream().map(name -> (binaryOrder && !"year".equals(name) ? "BINARY " : "") + "`" + name + "`")
            .collect(java.util.stream.Collectors.joining(","));
        try (var statement=connection.createStatement(ResultSet.TYPE_FORWARD_ONLY,ResultSet.CONCUR_READ_ONLY)) {
            statement.setFetchSize(Integer.MIN_VALUE);
            try (var rows=statement.executeQuery("SELECT "+projection+" FROM `"+table+"` ORDER BY "+ordering)) {
                while(rows.next()) {count=Math.addExact(count,1);for(int i=1;i<=columns.size();i++) {
                    try(var value=rows.getBinaryStream(i)) {
                        digest.update((byte)(value==null?0:1));
                        if(value!=null) {var column=MessageDigest.getInstance("SHA-256");long length=0;byte[] buffer=new byte[8192];int read;
                            while((read=value.read(buffer))!=-1){length=Math.addExact(length,read);column.update(buffer,0,read);}
                            digest.update(ByteBuffer.allocate(8).putLong(length).array());digest.update(column.digest());}
                    }
                }}
                if(rows.getWarnings()!=null) throw refused();
            }
            if(statement.getWarnings()!=null) throw refused();
        }
        if (includeAutoIncrement) {
            try (var query = connection.prepareStatement(
                    "SELECT auto_increment FROM information_schema.tables WHERE table_schema=DATABASE() AND BINARY table_name=BINARY ? AND table_type='BASE TABLE'")) {
                query.setString(1, table);
                try (var rows = query.executeQuery()) {
                    if (!rows.next()) throw refused();
                    String watermark = rows.getString(1);
                    if (watermark == null || !watermark.matches("[1-9][0-9]{0,19}")
                            || new java.math.BigInteger(watermark).bitLength() > 64 || rows.next() || rows.getWarnings() != null) throw refused();
                    digest.update((byte) 0xff);
                    digest.update(watermark.getBytes(StandardCharsets.US_ASCII));
                }
                if (query.getWarnings() != null) throw refused();
            }
        }
        return new OriginalRows(List.copyOf(columns),new Payload(count,HexFormat.of().withUpperCase().formatHex(digest.digest())));
    }

    private static void validateNoticePlan(Connection connection,TenantTableGroupProvisioner owner,NoticePlan plan) throws Exception {
        if(plan==null || plan.formatVersion()!=1 || !NOTICE_KIND.equals(plan.kind()) || !toolBinding().equals(plan.toolSha256())
                || !owner.currentCatalogSha256().equals(plan.catalogSha256()) || !database(connection).database().equals(plan.database())
                || plan.targets()==null || plan.targets().isEmpty() || plan.inventory()==null || plan.keep()==null) throw refused();
        String catalog=plan.catalogSha256();
        if(!plan.noticeSha256().equals(owner.fixedSourceSha256(TenantTableDefinitionSources.NOTICE_RELIABLE,catalog))
                || !plan.voucherSha256().equals(owner.fixedSourceSha256(TenantTableDefinitionSources.VOUCHER_CREATOR,catalog))
                || !plan.wecomSha256().equals(owner.fixedSourceSha256(TenantTableDefinitionSources.WECOM_SOURCE_EPOCH,catalog))
                || !plan.commandSha256().equals(owner.fixedSourceSha256(TenantTableDefinitionSources.PERIOD_CLOSE_COMMAND,catalog))
                || !plan.roleSha256().equals(owner.fixedSourceSha256(TenantTableDefinitionSources.ROLE_REVISION,catalog))
                || !plan.channelPreferenceSha256().equals(owner.fixedSourceSha256(TenantTableDefinitionSources.NOTICE_CHANNEL_PREFERENCE,catalog))
                || !plan.wecomReviewSha256().equals(owner.fixedSourceSha256(TenantTableDefinitionSources.WECOM_BINDING_REVIEW,catalog))
                || !plan.wecomBudgetSha256().equals(owner.fixedSourceSha256(TenantTableDefinitionSources.WECOM_FIRST_VERIFICATION_BUDGET,catalog))
                || !VOUCHER_BEFORE_EVER_POSTED_TEMPLATE_SHA.equals(plan.voucherTemplateSha256())
                || !plan.wecomTemplateSha256().equals(owner.fixedSourceSha256(TenantTableDefinitionSources.WECOM_CONFIGURATION_CURRENT,catalog))
                || !plan.wecomBaseSha256().equals(owner.fixedSourceSha256(TenantTableDefinitionSources.WECOM_CONFIGURATION,catalog))) throw refused();
        noticeStatements(plan.noticeSha256());voucherStatements(plan.voucherSha256());wecomStatements(plan.wecomSha256(),plan.wecomTemplateSha256());commandStatements(plan.commandSha256());roleStatements(plan.roleSha256());channelPreferenceStatements(plan.channelPreferenceSha256());
        wecomReviewStatements(plan.wecomReviewSha256());wecomBudgetStatements(plan.wecomBudgetSha256());
        if(!plan.targets().stream().map(NoticeTarget::identity).toList().equals(TenantFieldInstallInspector.identities(connection))) throw refused();
        String currentVoucherTemplateSha = owner.fixedSourceSha256("sql/templates/voucher_core_v1.sql", catalog);
        var kept=new java.util.HashSet<>(plan.inventory().keySet());
        for(var target:plan.targets()) {
            if(target==null || target.versions()==null || target.originalRows()==null || target.wecomOrigin()==null) throw refused();
            var versions=target.versions();rejectCaseAliases(versions,NOTICE_VERSION,VOUCHER_VERSION,WECOM_VERSION,WECOM_BASE_VERSION,VOUCHER_TEMPLATE,WECOM_TEMPLATE,PERIOD_COMMAND_VERSION,ROLE_REVISION_VERSION,CHANNEL_PREFERENCE_VERSION,WECOM_REVIEW_VERSION,WECOM_BUDGET_VERSION);
            String prefix=prefix(target.identity()), version=prefix+"schema_version";
            if(!plan.inventory().containsKey(version) || !plan.inventory().containsKey(prefix+"notice")
                    || !plan.inventory().containsKey(prefix+"voucher") || !plan.inventory().containsKey(prefix+"voucher_entry_template") || !plan.inventory().containsKey(prefix+"role") || !plan.inventory().containsKey(prefix+"role_field_permission")) throw refused();
            if(target.noticeInstalled()!=versions.containsKey(NOTICE_VERSION)
                    || target.noticeInstalled() && !versionSha(versions,NOTICE_VERSION,plan.noticeSha256())) throw refused();
            for(String name:NOTICE_TABLES) if(plan.inventory().containsKey(prefix+name)!=target.noticeInstalled()) throw refused();
            if(target.voucherInstalled()!=versions.containsKey(VOUCHER_VERSION)
                    || voucherEverPostedInstalled(versions) && !target.voucherInstalled()
                    || !(target.voucherInstalled() ? voucherTemplateVersionMatches(versions, currentVoucherTemplateSha)
                        : versionSha(versions, VOUCHER_TEMPLATE, VOUCHER_LEGACY_TEMPLATE_SHA))
                    || target.voucherInstalled() && !versionSha(versions,VOUCHER_VERSION,plan.voucherSha256())) throw refused();
            var expectedOriginal=new java.util.HashSet<String>();
            if(!target.voucherInstalled()) {
                for(String name:List.of("voucher","voucher_entry_template")) {expectedOriginal.add(name);kept.remove(prefix+name);}
            }
            switch(target.wecomOrigin()) {
                case MISSING -> {if(plan.inventory().containsKey(prefix+"wecom_config") || versions.containsKey(WECOM_BASE_VERSION)
                    || versions.containsKey(WECOM_VERSION) || versions.containsKey(WECOM_TEMPLATE)) throw refused();}
                case LEGACY -> {if(!plan.inventory().containsKey(prefix+"wecom_config")
                    || !versionSha(versions,WECOM_BASE_VERSION,plan.wecomBaseSha256())
                    || versions.containsKey(WECOM_VERSION) || versions.containsKey(WECOM_TEMPLATE)) throw refused();
                    expectedOriginal.add("wecom_config");kept.remove(prefix+"wecom_config");}
                case INSTALLED -> {if(!plan.inventory().containsKey(prefix+"wecom_config")
                    || !versionSha(versions,WECOM_BASE_VERSION,plan.wecomBaseSha256())
                    || !versionSha(versions,WECOM_VERSION,plan.wecomSha256())
                    || !versionSha(versions,WECOM_TEMPLATE,plan.wecomTemplateSha256())) throw refused();}
            }
            if(target.commandInstalled()!=versions.containsKey(PERIOD_COMMAND_VERSION)
                    || target.commandInstalled()!=plan.inventory().containsKey(prefix+"accounting_period_close_command")
                    || target.commandInstalled() && !versionSha(versions,PERIOD_COMMAND_VERSION,plan.commandSha256()))throw refused();
            if(target.roleInstalled()!=versions.containsKey(ROLE_REVISION_VERSION)
                    || target.roleInstalled() && !versionSha(versions,ROLE_REVISION_VERSION,plan.roleSha256()))throw refused();
            if(target.roleRevisions()==null || target.roleRevisions().stream().anyMatch(row -> row==null || row.roleId()<=0
                    || row.previousRevision()!=null && row.previousRevision()<=0)
                    || target.roleRevisions().stream().map(RoleRevision::roleId).distinct().count()!=target.roleRevisions().size())throw refused();
            expectedOriginal.add("role");kept.remove(prefix+"role");
            if(target.channelPreferenceInstalled()!=versions.containsKey(CHANNEL_PREFERENCE_VERSION)
                    || target.channelPreferenceInstalled()!=plan.inventory().containsKey(prefix+"notice_channel_preference")
                    || target.channelPreferenceInstalled() && !versionSha(versions,CHANNEL_PREFERENCE_VERSION,plan.channelPreferenceSha256()))throw refused();
            if(target.wecomReviewInstalled()!=versions.containsKey(WECOM_REVIEW_VERSION)
                    || target.wecomReviewInstalled()!=plan.inventory().containsKey(prefix+"wecom_binding_review")
                    || target.wecomReviewInstalled() && !versionSha(versions,WECOM_REVIEW_VERSION,plan.wecomReviewSha256()))throw refused();
            if(target.wecomBudgetInstalled()!=versions.containsKey(WECOM_BUDGET_VERSION)
                    || target.wecomBudgetInstalled()!=plan.inventory().containsKey(prefix+"wecom_first_verification_budget")
                    || target.wecomBudgetInstalled() && !versionSha(versions,WECOM_BUDGET_VERSION,plan.wecomBudgetSha256()))throw refused();
            if(target.wecomReviewInstalled() && !target.channelPreferenceInstalled()
                    || target.wecomBudgetInstalled() && !target.wecomReviewInstalled())throw refused();
            if(!expectedOriginal.equals(target.originalRows().keySet())) throw refused();
            for(var original:target.originalRows().values()) if(original==null || original.columns()==null
                    || original.columns().isEmpty() || original.payload()==null || original.payload().rows()<0
                    || original.payload().sha256()==null || !original.payload().sha256().matches("[A-F0-9]{64}")) throw refused();
            if(!target.noticeInstalled() || !target.voucherInstalled() || target.wecomOrigin()!=WecomOrigin.INSTALLED || !target.commandInstalled() || !target.roleInstalled() || !target.channelPreferenceInstalled() || !target.wecomReviewInstalled() || !target.wecomBudgetInstalled()) kept.remove(version);
        }
        if(!kept.equals(plan.keep().keySet())) throw refused();
        for(String name:NOTICE_TABLES) noticeNative(owner,catalog,name);
        for(String name:List.of("notice","voucher","voucher_entry_template","wecom_config","accounting_period_close_command","role","role_field_permission","notice_channel_preference","wecom_binding_review","wecom_first_verification_budget")) noticeNative(owner,catalog,name);
        nativeVersion(owner,catalog);
    }

    private static List<String> sourceStatements(String source,String expected) throws Exception {
        byte[] bytes=Files.readAllBytes(ROOT.resolve(source));if(!sha(bytes).equals(expected)) throw refused();
        String text=new String(bytes,StandardCharsets.UTF_8).lines().filter(line -> !line.stripLeading().startsWith("--"))
            .reduce("",(a,b) -> a+b+"\n");
        return java.util.Arrays.stream(text.split(";")).map(String::strip).filter(value -> !value.isEmpty()).toList();
    }
    private static List<String> noticeStatements(String expected) throws Exception {
        var sql=sourceStatements(TenantTableDefinitionSources.NOTICE_RELIABLE,expected);
        if(sql.size()!=8 || !"START TRANSACTION".equals(sql.get(4)) || !"COMMIT".equals(sql.get(7))
                || !sql.get(5).startsWith("INSERT INTO `${tenant_code}_notice_event_intent`")
                || !sql.get(6).startsWith("INSERT INTO `${tenant_code}_notice_recipient_receipt`")) throw refused();
        for(int i=0;i<NOTICE_TABLES.size();i++) if(!sql.get(i).startsWith("CREATE TABLE `${tenant_code}_"+NOTICE_TABLES.get(i)+"` (")) throw refused();
        return sql;
    }
    private static List<String> commandStatements(String expected) throws Exception {
        var sql=sourceStatements(TenantTableDefinitionSources.PERIOD_CLOSE_COMMAND,expected);
        if(sql.size()!=1 || !sql.getFirst().startsWith("CREATE TABLE `${tenant_code}_accounting_period_close_command` ("))throw refused();
        return sql;
    }
    private static List<String> channelPreferenceStatements(String expected) throws Exception {
        var sql=sourceStatements(TenantTableDefinitionSources.NOTICE_CHANNEL_PREFERENCE,expected);
        if(sql.size()!=1 || !sql.getFirst().startsWith("CREATE TABLE `${tenant_code}_notice_channel_preference` ("))throw refused();
        return sql;
    }
    private static List<String> wecomReviewStatements(String expected) throws Exception {
        var sql=sourceStatements(TenantTableDefinitionSources.WECOM_BINDING_REVIEW,expected);
        if(sql.size()!=1 || !sql.getFirst().startsWith("CREATE TABLE `${tenant_code}_wecom_binding_review` ("))throw refused();
        return sql;
    }
    private static List<String> wecomBudgetStatements(String expected) throws Exception {
        var sql=sourceStatements(TenantTableDefinitionSources.WECOM_FIRST_VERIFICATION_BUDGET,expected);
        if(sql.size()!=1 || !sql.getFirst().startsWith("CREATE TABLE `${tenant_code}_wecom_first_verification_budget` ("))throw refused();
        return sql;
    }
    private static List<String> roleStatements(String expected) throws Exception {
        var sql=sourceStatements(TenantTableDefinitionSources.ROLE_REVISION,expected);
        if(sql.size()!=1 || !sql.getFirst().startsWith("ALTER TABLE `${tenant_code}_role`"))throw refused();
        return sql;
    }
    private static List<String> voucherStatements(String expected) throws Exception {
        var sql=sourceStatements(TenantTableDefinitionSources.VOUCHER_CREATOR,expected);
        if(sql.size()!=2 || !sql.get(0).startsWith("ALTER TABLE `${tenant_code}_voucher`")
                || !sql.get(1).startsWith("ALTER TABLE `${tenant_code}_voucher_entry_template`")) throw refused();return sql;
    }
    private static List<String> wecomStatements(String expected,String templateSha) throws Exception {
        var update=sourceStatements(TenantTableDefinitionSources.WECOM_SOURCE_EPOCH,expected);
        var create=sourceStatements(TenantTableDefinitionSources.WECOM_CONFIGURATION_CURRENT,templateSha);
        if(update.size()!=1 || create.size()!=1 || !update.getFirst().startsWith("ALTER TABLE `${tenant_code}_wecom_config`")
                || !create.getFirst().startsWith("CREATE TABLE `${tenant_code}_wecom_config` (")) throw refused();
        return List.of(update.getFirst(),create.getFirst());
    }

    private static void checkNotice(Connection connection,long connectionId,TenantTableGroupProvisioner owner,
                                    NoticePlan plan,NoticeJournal journal,GuardWatch watch) throws Exception {
        stage="GUARD";watch.requireHealthy();quiet(connection,connectionId,watch.monitorId(),connectionId);journal.verify();
        Path receipt=Path.of(plan.receiptPath());
        if(!plan.receiptSha256().equals(sha(Files.readAllBytes(receipt)))) throw refused();
        backup("VerifyAuditBackup",receipt);
        if(!plan.receiptSha256().equals(sha(Files.readAllBytes(receipt)))) throw refused();
        validateNoticePlan(connection,owner,plan);
        if(!plan.keep().equals(TenantFieldInstallInspector.keep(connection,plan.keep().keySet().stream().sorted().toList()))) throw refused();
        var actual=TenantFieldInstallInspector.inventory(connection);var expected=new TreeMap<>(plan.inventory());
        for(var target:plan.targets()) {
            String prefix=prefix(target.identity());int progress=journal.progress(target.identity().id());
            if(progress<0 || progress>noticeSteps(target).size()) throw refused();
            requireNative(connection,prefix+"schema_version",nativeVersion(owner,plan.catalogSha256()));
            requireNative(connection,prefix+"notice",noticeNative(owner,plan.catalogSha256(),"notice"));
            for(int i=0;i<NOTICE_TABLES.size();i++) {
                String name=NOTICE_TABLES.get(i),physical=prefix+name;boolean exists=actual.containsKey(physical);
                int phase=target.noticeInstalled()?2:noticePhase(target,progress,List.of("INTENT","RECEIPT","CHANNEL","ATTEMPT").get(i));
                if(phase==0 && exists || phase==2 && !exists) throw refused();
                if(exists) {expected.put(physical,new TenantFieldInstallInspector.Table("BASE TABLE","InnoDB"));
                    requireNative(connection,physical,noticeNative(owner,plan.catalogSha256(),name));}
            }
            if(!target.noticeInstalled()) {
                boolean all=NOTICE_TABLES.stream().allMatch(name -> actual.containsKey(prefix+name));
                int history=noticePhase(target,progress,"HISTORY");
                if(!all) {
                    if(history!=0) throw refused();
                    for(String name:NOTICE_TABLES) if(actual.containsKey(prefix+name)
                            && number(connection,"SELECT COUNT(*) FROM `"+prefix+name+"`")!=0) throw refused();
                } else {
                    boolean empty=historyEmpty(connection,prefix),full=historyComplete(connection,prefix);
                    if(history==0 && !empty || history==1 && !empty && !full || history==2 && !full) throw refused();
                }
            }
            for(String name:List.of("voucher","voucher_entry_template")) {
                String physical=prefix+name;int phase=target.voucherInstalled()?2:noticePhase(target,progress,
                    name.equals("voucher")?"VOUCHER":"VOUCHER_TEMPLATE");
                if(!actual.containsKey(physical)) throw refused();
                String structure=TenantTableStructure.canonicalShowCreate(TenantFieldInstallInspector.showCreate(connection,physical),physical);
                boolean before=!target.voucherInstalled() && VOUCHER_LEGACY_NATIVE_SHA.get(name).equals(sha(structure.getBytes(StandardCharsets.UTF_8)));
                boolean after=structure.equals(noticeNativeForVersion(owner,plan.catalogSha256(),name,target.versions()));
                if(phase==0 && !before || phase==1 && !before && !after || phase==2 && !after) throw refused();
                if(!target.voucherInstalled()) {
                    if(!target.originalRows().get(name).equals(originalRows(connection,physical,after?"creator_user_id":null,orderKey(name)))) throw refused();
                    if(after && number(connection,"SELECT COUNT(*) FROM `"+physical+"` WHERE creator_user_id IS NOT NULL")!=0) throw refused();
                }
            }
            String wecom=prefix+"wecom_config";int wecomPhase=target.wecomOrigin()==WecomOrigin.INSTALLED?2:noticePhase(target,progress,"WECOM");
            boolean exists=actual.containsKey(wecom),after=false,before=false;
            if(exists) {
                expected.put(wecom,new TenantFieldInstallInspector.Table("BASE TABLE","InnoDB"));
                String structure=TenantTableStructure.canonicalShowCreate(TenantFieldInstallInspector.showCreate(connection,wecom),wecom);
                String targetStructure=noticeNative(owner,plan.catalogSha256(),"wecom_config");
                after=structure.equals(targetStructure);before=target.wecomOrigin()==WecomOrigin.LEGACY && structure.equals(withoutEpoch(targetStructure));
                if(!before && !after) throw refused();
            }
            if(target.wecomOrigin()==WecomOrigin.MISSING) {
                if(wecomPhase==0 && exists || wecomPhase==2 && (!exists || !after)) throw refused();
            } else if(!exists || wecomPhase==0 && !before || wecomPhase==2 && !after) throw refused();
            if(target.wecomOrigin()==WecomOrigin.LEGACY) {
                if(!target.originalRows().get("wecom_config").equals(originalRows(connection,wecom,after?"source_identity_epoch":null,"id"))) throw refused();
                if(after && number(connection,"SELECT COUNT(*) FROM `"+wecom+"` WHERE source_identity_epoch IS NOT NULL")!=0) throw refused();
            }
            String role=prefix+"role";int rolePhase=target.roleInstalled()?2:noticePhase(target,progress,"ROLE");
            if(!actual.containsKey(role))throw refused();
            String roleStructure=TenantTableStructure.canonicalShowCreate(TenantFieldInstallInspector.showCreate(connection,role),role);
            String roleNative=noticeNativeForVersion(owner,plan.catalogSha256(),"role",target.versions());
            boolean roleAfter=roleStructure.equals(roleNative);
            boolean roleBefore=!target.roleInstalled() && roleStructure.equals(withoutRoleRevision(roleNative));
            if(rolePhase==0 && !roleBefore || rolePhase==1 && !roleBefore && !roleAfter || rolePhase==2 && !roleAfter)throw refused();
            if(!target.originalRows().get("role").equals(originalRows(connection,role,roleAfter?"revision":null,"id")))throw refused();
            var currentRoles=readRoleBaseline(connection,prefix,roleAfter,false);
            boolean roleValuesBefore=target.roleRevisions().equals(currentRoles);
            boolean roleValuesAfter=adoptedRoleRevisions(target.roleRevisions()).equals(currentRoles);
            int baselinePhase=noticePhase(target,progress,"ROLE_BASELINE");
            if(baselinePhase==0 && !roleValuesBefore || baselinePhase==1 && !roleValuesBefore && !roleValuesAfter
                    || baselinePhase==2 && !roleValuesAfter)throw refused();
            String command=prefix+"accounting_period_close_command";
            int commandPhase=target.commandInstalled()?2:noticePhase(target,progress,"PERIOD_COMMAND");
            boolean commandExists=actual.containsKey(command);
            if(commandPhase==0 && commandExists || commandPhase==2 && !commandExists)throw refused();
            if(commandExists) {
                expected.put(command,new TenantFieldInstallInspector.Table("BASE TABLE","InnoDB"));
                AdditiveUpgrade.PERIOD.requireCommandStructure(connection, owner, plan.catalogSha256(), command, target.versions());
                if(!target.commandInstalled() && number(connection,"SELECT COUNT(*) FROM `"+command+"`")!=0)throw refused();
            }
            String channelPreference=prefix+"notice_channel_preference";
            int channelPhase=target.channelPreferenceInstalled()?2:noticePhase(target,progress,"CHANNEL_PREFERENCE");
            boolean channelExists=actual.containsKey(channelPreference);
            if(channelPhase==0 && channelExists || channelPhase==2 && !channelExists)throw refused();
            if(channelExists) {
                expected.put(channelPreference,new TenantFieldInstallInspector.Table("BASE TABLE","InnoDB"));
                requireNative(connection,channelPreference,noticeNative(owner,plan.catalogSha256(),"notice_channel_preference"));
                if(!target.channelPreferenceInstalled() && number(connection,"SELECT COUNT(*) FROM `"+channelPreference+"`")!=0)throw refused();
            }
            String review=prefix+"wecom_binding_review";
            int reviewPhase=target.wecomReviewInstalled()?2:noticePhase(target,progress,"WECOM_REVIEW");
            boolean reviewExists=actual.containsKey(review);
            if(reviewPhase==0 && reviewExists || reviewPhase==2 && !reviewExists)throw refused();
            if(reviewExists) {
                expected.put(review,new TenantFieldInstallInspector.Table("BASE TABLE","InnoDB"));
                requireNative(connection,review,noticeNative(owner,plan.catalogSha256(),"wecom_binding_review"));
                if(!target.wecomReviewInstalled() && number(connection,"SELECT COUNT(*) FROM `"+review+"`")!=0)throw refused();
            }
            String budget=prefix+"wecom_first_verification_budget";
            int budgetPhase=target.wecomBudgetInstalled()?2:noticePhase(target,progress,"WECOM_BUDGET");
            boolean budgetExists=actual.containsKey(budget);
            if(budgetPhase==0 && budgetExists || budgetPhase==2 && !budgetExists)throw refused();
            if(budgetExists) {
                expected.put(budget,new TenantFieldInstallInspector.Table("BASE TABLE","InnoDB"));
                requireNative(connection,budget,noticeNative(owner,plan.catalogSha256(),"wecom_first_verification_budget"));
                if(!target.wecomBudgetInstalled() && number(connection,"SELECT COUNT(*) FROM `"+budget+"`")!=0)throw refused();
            }
            boolean wecomVersion=checkNoticeVersions(connection,target,plan,progress);
            if(target.wecomOrigin()==WecomOrigin.MISSING && exists) {
                long count=number(connection,"SELECT COUNT(*) FROM `"+wecom+"`");
                if(wecomVersion ? count!=1 || !unconfiguredWecom(connection,wecom) : count!=0) throw refused();
            }
        }
        if(!expected.equals(actual)) throw refused();
        journal.verify();quiet(connection,connectionId,watch.monitorId(),connectionId);watch.requireHealthy();
    }
    private static void phaseRequires(int phase,boolean applied) throws Exception {
        if(phase==0 && applied || phase==2 && !applied) throw refused();
    }
    private static boolean checkNoticeVersions(Connection connection,NoticeTarget target,NoticePlan plan,int progress) throws Exception {
        var original=target.versions();var actual=TenantFieldInstallInspector.versions(connection,prefix(target.identity())+"schema_version");
        rejectCaseAliases(actual,NOTICE_VERSION,VOUCHER_VERSION,WECOM_VERSION,WECOM_BASE_VERSION,VOUCHER_TEMPLATE,WECOM_TEMPLATE,PERIOD_COMMAND_VERSION,ROLE_REVISION_VERSION,CHANNEL_PREFERENCE_VERSION,WECOM_REVIEW_VERSION,WECOM_BUDGET_VERSION);
        var extra=new java.util.HashSet<>(actual.keySet());extra.removeAll(original.keySet());
        boolean notice=target.noticeInstalled() || versionSha(actual,NOTICE_VERSION,plan.noticeSha256());
        boolean voucher=target.voucherInstalled() || versionSha(actual,VOUCHER_VERSION,plan.voucherSha256());
        boolean wecom=target.wecomOrigin()==WecomOrigin.INSTALLED || versionSha(actual,WECOM_VERSION,plan.wecomSha256());
        if(!target.noticeInstalled()){phaseRequires(noticePhase(target,progress,"NOTICE_VERSION"),notice);if(notice)extra.remove(NOTICE_VERSION);}
        if(!target.voucherInstalled()){phaseRequires(noticePhase(target,progress,"VOUCHER_VERSION"),voucher);if(voucher)extra.remove(VOUCHER_VERSION);}
        if(target.wecomOrigin()!=WecomOrigin.INSTALLED){
            phaseRequires(noticePhase(target,progress,"WECOM_VERSION"),wecom);
            if(wecom) {
                if(!versionSha(actual,WECOM_TEMPLATE,plan.wecomTemplateSha256())
                        || !versionSha(actual,WECOM_BASE_VERSION,plan.wecomBaseSha256())) throw refused();
                extra.remove(WECOM_TEMPLATE);extra.remove(WECOM_VERSION);
                if(target.wecomOrigin()==WecomOrigin.MISSING)extra.remove(WECOM_BASE_VERSION);
            }
        }
        boolean command=target.commandInstalled() || versionSha(actual,PERIOD_COMMAND_VERSION,plan.commandSha256());
        if(!target.commandInstalled()){phaseRequires(noticePhase(target,progress,"PERIOD_COMMAND_VERSION"),command);if(command)extra.remove(PERIOD_COMMAND_VERSION);}
        boolean role=target.roleInstalled() || versionSha(actual,ROLE_REVISION_VERSION,plan.roleSha256());
        if(!target.roleInstalled()){phaseRequires(noticePhase(target,progress,"ROLE_VERSION"),role);if(role)extra.remove(ROLE_REVISION_VERSION);}
        boolean channelPreference=target.channelPreferenceInstalled() || versionSha(actual,CHANNEL_PREFERENCE_VERSION,plan.channelPreferenceSha256());
        if(!target.channelPreferenceInstalled()){
            phaseRequires(noticePhase(target,progress,"CHANNEL_PREFERENCE_VERSION"),channelPreference);
            if(channelPreference)extra.remove(CHANNEL_PREFERENCE_VERSION);
        }
        boolean review=target.wecomReviewInstalled() || versionSha(actual,WECOM_REVIEW_VERSION,plan.wecomReviewSha256());
        if(!target.wecomReviewInstalled()){
            phaseRequires(noticePhase(target,progress,"WECOM_REVIEW_VERSION"),review);
            if(review)extra.remove(WECOM_REVIEW_VERSION);
        }
        boolean budget=target.wecomBudgetInstalled() || versionSha(actual,WECOM_BUDGET_VERSION,plan.wecomBudgetSha256());
        if(!target.wecomBudgetInstalled()){
            phaseRequires(noticePhase(target,progress,"WECOM_BUDGET_VERSION"),budget);
            if(budget)extra.remove(WECOM_BUDGET_VERSION);
        }
        if(!extra.isEmpty())throw refused();
        for(var entry:original.entrySet()) {
            var current=actual.get(entry.getKey());if(current==null)throw refused();
            if(entry.getKey().equals(VOUCHER_TEMPLATE) && !target.voucherInstalled() && voucher) {
                if(!entry.getValue().createTime().equals(current.createTime())
                        || !plan.voucherTemplateSha256().equals(current.sha256()))throw refused();
            } else if(!entry.getValue().equals(current))throw refused();
        }
        return wecom;
    }
    private static boolean historyEmpty(Connection connection,String prefix) throws Exception {
        for(String name:NOTICE_TABLES) if(number(connection,"SELECT COUNT(*) FROM `"+prefix+name+"`")!=0)return false;return true;
    }

    private static void requireNoticeHistorySource(Connection connection, String prefix) throws SQLException {
        String table = "`" + prefix + "notice`";
        var knownTypes = java.util.Arrays.stream(NoticeType.values()).map(NoticeType::name)
            .collect(java.util.stream.Collectors.toUnmodifiableSet());
        try (var statement = connection.createStatement(ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY)) {
            statement.setFetchSize(Integer.MIN_VALUE);
            try (var rows = statement.executeQuery("SELECT notice_id,user_id,notice_type,event_key FROM " + table)) {
                while (rows.next()) {
                    long noticeId = rows.getLong(1);
                    if (rows.wasNull() || noticeId <= 0) throw refused();
                    long userId = rows.getLong(2);
                    if (rows.wasNull() || userId <= 0) throw refused();
                    String noticeType = rows.getString(3);
                    String eventKey = rows.getString(4);
                    if (noticeType == null || !knownTypes.contains(noticeType) || eventKey == null || eventKey.isBlank()) {
                        throw refused();
                    }
                }
                if (rows.getWarnings() != null) throw refused();
            }
            if (statement.getWarnings() != null) throw refused();
        }
        // LONGTEXT 的分组或排序可能只比较前缀，重复须按完整原字节判定。
        String duplicates = "SELECT EXISTS (SELECT 1 FROM " + table + " n JOIN " + table + " candidate"
            + " ON candidate.user_id=n.user_id AND candidate.notice_id>n.notice_id"
            + " AND BINARY candidate.notice_type=BINARY n.notice_type AND BINARY candidate.event_key=BINARY n.event_key)";
        if (number(connection, duplicates) != 0) throw refused();
    }

    private static boolean historyComplete(Connection connection,String prefix) throws Exception {
        long total=number(connection,"SELECT COUNT(*) FROM `"+prefix+"notice`");
        if(number(connection,"SELECT COUNT(*) FROM `"+prefix+"notice_event_intent`")!=total
                || number(connection,"SELECT COUNT(*) FROM `"+prefix+"notice_recipient_receipt`")!=total
                || number(connection,"SELECT COUNT(*) FROM `"+prefix+"notice_channel_task`")!=0
                || number(connection,"SELECT COUNT(*) FROM `"+prefix+"notice_delivery_attempt`")!=0)return false;
        String joined="SELECT COUNT(*) FROM `"+prefix+"notice` n JOIN `"+prefix+"notice_event_intent` i ON i.historical_notice_id=n.notice_id "
            +"JOIN `"+prefix+"notice_recipient_receipt` r ON r.intent_id=i.intent_id AND r.notice_id=n.notice_id "
            +"WHERE BINARY i.source_code=BINARY 'HISTORICAL_NOTICE' AND BINARY i.state=BINARY 'HISTORICAL' AND i.revision=1 "
            +"AND BINARY i.event_key=BINARY n.event_key AND BINARY i.notice_type=BINARY n.notice_type "
            +"AND r.recipient_user_id=n.user_id AND BINARY r.event_key=BINARY n.event_key "
            +"AND BINARY r.notice_type=BINARY n.notice_type AND BINARY r.outcome=BINARY 'HISTORICAL_UNKNOWN' "
            +"AND i.owner_id IS NULL AND i.source_object_ref IS NULL AND i.result_revision IS NULL "
            +"AND i.source_proof_ref IS NULL AND i.initiator_kind IS NULL AND i.initiator_id IS NULL "
            +"AND i.trace_ref IS NULL AND i.reason_code IS NULL "
            +"AND r.qualification_ref IS NULL AND r.preference_revision IS NULL AND r.reason_code IS NULL";
        return number(connection,joined)==total;
    }
    private static boolean unconfiguredWecom(Connection connection,String table) throws Exception {
        return number(connection,"SELECT COUNT(*) FROM `"+table+"` WHERE id=1 AND corp_id IS NULL AND agent_id IS NULL "
            +"AND redirect_uri IS NULL AND application_reference IS NULL AND source_identity_epoch IS NULL AND callback_reference IS NULL "
            +"AND secret_ref IS NULL AND verification_secret_ref IS NULL AND enabled=0 AND auto_sync=0 "
            +"AND BINARY first_scan_mode=BINARY 'auto_create' AND verify_mode IS NULL AND jwt_expires_hours=24 "
            +"AND refresh_expires_days=90 AND idle_timeout_hours=4 AND config_revision=1 AND BINARY schema_version=BINARY '1'")==1;
    }

    private static void executeNotice(Connection connection,long connectionId,Connection monitor,long monitorId,
            TenantTableGroupProvisioner owner,NoticePlan plan,String planSha,Path planPath,boolean resume) throws Exception {
        stage="EXECUTION";validateNoticePlan(connection,owner,plan);
        for (var target : plan.targets()) {
            if (!target.noticeInstalled()) requireNoticeHistorySource(connection, prefix(target.identity()));
        }
        Path journalPath=planPath.resolveSibling("notice-upgrade-journal-"+planSha.toLowerCase(Locale.ROOT));
        var binding=new JournalBinding(1,NOTICE_KIND,planSha,plan.toolSha256(),plan.receiptSha256(),
            plan.catalogSha256(),plan.database().serverUuid());
        if(resume) {
            if(!Files.isDirectory(journalPath) || Files.isSymbolicLink(journalPath))throw refused();
            Path saved=journalPath.resolve("binding.json");
            if(Files.isSymbolicLink(saved) || !binding.equals(JSON.readValue(Files.readAllBytes(saved),JournalBinding.class)))throw refused();
        } else {
            Files.createDirectory(journalPath);
            Files.write(journalPath.resolve("binding.json"),JSON.writeValueAsBytes(binding),
                StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE,StandardOpenOption.SYNC);
        }
        var journal=new NoticeJournal(journalPath,planPath,binding,plan);
        try(var watch=new GuardWatch(monitor,monitorId,connectionId,journalPath)) {
            for(var target:plan.targets()) {
                var steps=noticeSteps(target);
                for(int i=0;i<steps.size();i+=2) {
                    checkNotice(connection,connectionId,owner,plan,journal,watch);
                    int progress=journal.progress(target.identity().id());
                    if(progress<i || progress>steps.size())throw refused();
                    if(progress>=i+2)continue;
                    if(progress==i)journal.add(target,steps.get(i),connectionId);
                    checkNotice(connection,connectionId,owner,plan,journal,watch);
                    String operation=steps.get(i).substring(0,steps.get(i).lastIndexOf('_'));
                    if(!noticeOperationApplied(connection,owner,plan,target,operation))
                        applyNoticeOperation(connection,owner,plan,target,operation,watch);
                    checkNotice(connection,connectionId,owner,plan,journal,watch);
                    if(!noticeOperationApplied(connection,owner,plan,target,operation))throw refused();
                    journal.add(target,steps.get(i+1),connectionId);
                }
            }
            checkNotice(connection,connectionId,owner,plan,journal,watch);
        }
    }
    private static boolean noticeOperationApplied(Connection connection,TenantTableGroupProvisioner owner,
            NoticePlan plan,NoticeTarget target,String operation) throws Exception {
        String prefix=prefix(target.identity());
        String logical=switch(operation) {
            case "INTENT" -> "notice_event_intent";case "RECEIPT" -> "notice_recipient_receipt";
            case "CHANNEL" -> "notice_channel_task";case "ATTEMPT" -> "notice_delivery_attempt";
            case "VOUCHER" -> "voucher";case "VOUCHER_TEMPLATE" -> "voucher_entry_template";
            case "WECOM" -> "wecom_config";case "PERIOD_COMMAND" -> "accounting_period_close_command";case "ROLE" -> "role";case "CHANNEL_PREFERENCE" -> "notice_channel_preference";
            case "WECOM_REVIEW" -> "wecom_binding_review";case "WECOM_BUDGET" -> "wecom_first_verification_budget";default -> null;
        };
        if(logical!=null) {
            String table=prefix+logical;if(!TenantFieldInstallInspector.inventory(connection).containsKey(table))return false;
            String actual=TenantTableStructure.canonicalShowCreate(TenantFieldInstallInspector.showCreate(connection,table),table);
            return actual.equals(noticeNativeForVersion(owner,plan.catalogSha256(),logical,target.versions()));
        }
        if(operation.equals("HISTORY"))return historyComplete(connection,prefix);
        if(operation.equals("ROLE_BASELINE"))return roleBaselineApplied(connection,target);
        var versions=TenantFieldInstallInspector.versions(connection,prefix+"schema_version");
        return switch(operation) {
            case "NOTICE_VERSION" -> versionSha(versions,NOTICE_VERSION,plan.noticeSha256());
            case "VOUCHER_VERSION" -> versionSha(versions,VOUCHER_VERSION,plan.voucherSha256())
                && versionSha(versions,VOUCHER_TEMPLATE,plan.voucherTemplateSha256());
            case "PERIOD_COMMAND_VERSION" -> versionSha(versions,PERIOD_COMMAND_VERSION,plan.commandSha256());
            case "ROLE_VERSION" -> versionSha(versions,ROLE_REVISION_VERSION,plan.roleSha256());
            case "CHANNEL_PREFERENCE_VERSION" -> versionSha(versions,CHANNEL_PREFERENCE_VERSION,plan.channelPreferenceSha256());
            case "WECOM_REVIEW_VERSION" -> versionSha(versions,WECOM_REVIEW_VERSION,plan.wecomReviewSha256());
            case "WECOM_BUDGET_VERSION" -> versionSha(versions,WECOM_BUDGET_VERSION,plan.wecomBudgetSha256());
            case "WECOM_VERSION" -> versionSha(versions,WECOM_VERSION,plan.wecomSha256())
                && versionSha(versions,WECOM_TEMPLATE,plan.wecomTemplateSha256())
                && versionSha(versions,WECOM_BASE_VERSION,plan.wecomBaseSha256());
            default -> throw refused();
        };
    }
    private static void applyNoticeOperation(Connection connection,TenantTableGroupProvisioner owner,NoticePlan plan,
            NoticeTarget target,String operation,GuardWatch watch) throws Exception {
        String code=target.identity().tenantCode(),prefix=prefix(target.identity()),version=prefix+"schema_version";
        var notice=noticeStatements(plan.noticeSha256());var voucher=voucherStatements(plan.voucherSha256());
        var wecom=wecomStatements(plan.wecomSha256(),plan.wecomTemplateSha256());
        switch(operation) {
            case "INTENT" -> guardedNoticeDdl(connection,notice.get(0),code,watch);
            case "RECEIPT" -> guardedNoticeDdl(connection,notice.get(1),code,watch);
            case "CHANNEL" -> guardedNoticeDdl(connection,notice.get(2),code,watch);
            case "ATTEMPT" -> guardedNoticeDdl(connection,notice.get(3),code,watch);
            case "VOUCHER" -> guardedNoticeDdl(connection,voucher.get(0),code,watch);
            case "VOUCHER_TEMPLATE" -> guardedNoticeDdl(connection,voucher.get(1),code,watch);
            case "WECOM" -> guardedNoticeDdl(connection,wecom.get(target.wecomOrigin()==WecomOrigin.MISSING?1:0),code,watch);
            case "PERIOD_COMMAND" -> guardedNoticeDdl(connection,commandStatements(plan.commandSha256()).getFirst(),code,watch);
            case "ROLE" -> guardedNoticeDdl(connection,roleStatements(plan.roleSha256()).getFirst(),code,watch);
            case "ROLE_BASELINE" -> applyRoleBaseline(connection,target,watch);
            case "CHANNEL_PREFERENCE" -> guardedNoticeDdl(connection,channelPreferenceStatements(plan.channelPreferenceSha256()).getFirst(),code,watch);
            case "CHANNEL_PREFERENCE_VERSION" -> noticeTransaction(connection,watch,() -> insertNoticeVersion(connection,version,CHANNEL_PREFERENCE_VERSION,plan.channelPreferenceSha256()));
            case "WECOM_REVIEW" -> guardedNoticeDdl(connection,wecomReviewStatements(plan.wecomReviewSha256()).getFirst(),code,watch);
            case "WECOM_REVIEW_VERSION" -> noticeTransaction(connection,watch,() -> insertNoticeVersion(connection,version,WECOM_REVIEW_VERSION,plan.wecomReviewSha256()));
            case "WECOM_BUDGET" -> guardedNoticeDdl(connection,wecomBudgetStatements(plan.wecomBudgetSha256()).getFirst(),code,watch);
            case "WECOM_BUDGET_VERSION" -> noticeTransaction(connection,watch,() -> insertNoticeVersion(connection,version,WECOM_BUDGET_VERSION,plan.wecomBudgetSha256()));
            case "ROLE_VERSION" -> noticeTransaction(connection,watch,() -> insertNoticeVersion(connection,version,ROLE_REVISION_VERSION,plan.roleSha256()));
            case "PERIOD_COMMAND_VERSION" -> noticeTransaction(connection,watch,() -> insertNoticeVersion(connection,version,PERIOD_COMMAND_VERSION,plan.commandSha256()));
            case "HISTORY" -> {
                if(!historyEmpty(connection,prefix))throw refused();
                noticeTransaction(connection, watch, () -> {
                    executeNoticeDml(connection, render(notice.get(5), code));
                    executeNoticeDml(connection, render(notice.get(6), code));
                    if (!historyComplete(connection, prefix)) throw refused();
                });
            }
            case "NOTICE_VERSION" -> noticeTransaction(connection,watch,() -> insertNoticeVersion(connection,version,NOTICE_VERSION,plan.noticeSha256()));
            case "VOUCHER_VERSION" -> noticeTransaction(connection,watch,() -> {
                var old=target.versions().get(VOUCHER_TEMPLATE);if(old==null || !VOUCHER_LEGACY_TEMPLATE_SHA.equals(old.sha256()))throw refused();
                try(var update=connection.prepareStatement(versionUpdateSql(version))) {
                    update.setString(1,plan.voucherTemplateSha256());update.setString(2,VOUCHER_TEMPLATE);update.setString(3,old.sha256());
                    update.setTimestamp(4,Timestamp.valueOf(java.time.LocalDateTime.parse(old.createTime())));
                    if(update.executeUpdate()!=1 || update.getWarnings()!=null)throw refused();
                }
                insertNoticeVersion(connection,version,VOUCHER_VERSION,plan.voucherSha256());
            });
            case "WECOM_VERSION" -> noticeTransaction(connection,watch,() -> {
                if(target.wecomOrigin()==WecomOrigin.MISSING) {
                    if(executeNoticeDml(connection,wecomSeedSql(prefix))!=1)throw refused();
                    insertNoticeVersion(connection,version,WECOM_BASE_VERSION,plan.wecomBaseSha256());
                }
                insertNoticeVersion(connection,version,WECOM_TEMPLATE,plan.wecomTemplateSha256());
                insertNoticeVersion(connection,version,WECOM_VERSION,plan.wecomSha256());
            });
            default -> throw refused();
        }
    }
    private static void guardedNoticeDdl(Connection connection,String template,String code,GuardWatch watch) throws Exception {
        stage="DDL";watch.requireHealthy();if(!connection.getAutoCommit())throw refused();
        try(var statement=connection.createStatement()) {
            statement.executeUpdate(render(template,code));
            if(statement.getWarnings()!=null){watch.markUnsafe();throw refused();}
        }
        watch.requireHealthy();
    }

    private static String wecomSeedSql(String prefix) {
        return "INSERT INTO `"+prefix+"wecom_config` (id,corp_id,agent_id,redirect_uri,application_reference,source_identity_epoch,"
            +"callback_reference,secret_ref,verification_secret_ref,enabled,auto_sync,first_scan_mode,verify_mode,"
            +"jwt_expires_hours,refresh_expires_days,idle_timeout_hours,config_revision,schema_version) "
            +"VALUES (1,NULL,NULL,NULL,NULL,NULL,NULL,NULL,NULL,0,0,'auto_create',NULL,24,90,4,1,'1')";
    }
    @FunctionalInterface private interface NoticeDml {void apply() throws Exception;}
    private static void noticeTransaction(Connection connection,GuardWatch watch,NoticeDml work) throws Exception {
        if(!connection.getAutoCommit())throw refused();connection.setAutoCommit(false);
        boolean committing=false,finished=false;
        try {watch.requireHealthy();work.apply();watch.requireHealthy();committing=true;connection.commit();finished=true;watch.requireHealthy();}
        catch(Exception failure){if(!committing){connection.rollback();finished=true;}throw failure;}
        finally{if(finished)connection.setAutoCommit(true);}
    }
    private static int executeNoticeDml(Connection connection,String sql) throws Exception {
        try(var statement=connection.createStatement()){int count=statement.executeUpdate(sql);
            if(count<0 || statement.getWarnings()!=null)throw refused();return count;}
    }
    private static void insertNoticeVersion(Connection connection,String table,String version,String hash) throws Exception {
        try(var insert=connection.prepareStatement(versionInsertSql(table))) {
            insert.setString(1,version);insert.setString(2,hash);
            if(insert.executeUpdate()!=1 || insert.getWarnings()!=null)throw refused();
        }
    }

    private static TableUpgradePlan inspectTableUpgrade(Connection connection, TenantTableGroupProvisioner owner, Path receipt,
                                              String receiptSha, String toolSha, TableUpgrade tables) throws Exception {
        String catalogSha = owner.currentCatalogSha256();
        Map<String, String> nativeTables = tableUpgradeNative(owner, catalogSha, tables);
        var requiredVersions = requiredTableVersions(owner, catalogSha, tables);
        String versionNative = nativeVersion(owner, catalogSha);
        tableUpgradeSql(tables);
        var identities = TenantFieldInstallInspector.identities(connection);
        if (identities.isEmpty()) throw refused();
        var inventory = TenantFieldInstallInspector.inventory(connection);
        var targets = new ArrayList<TableUpgradeTarget>();
        var excluded = new java.util.HashSet<String>();
        for (var identity : identities) {
            String prefix = prefix(identity), versionTable = prefix + "schema_version";
            if (!inventory.containsKey(versionTable)) throw refused();
            requireNative(connection, versionTable, versionNative);
            var versions = TenantFieldInstallInspector.versions(connection, versionTable);
            requireTableUpgradePrerequisites(connection, prefix, nativeTables, tables, versions);
            if (!hasRequiredTableVersions(versions, requiredVersions, tables) || versions.keySet().stream()
                    .anyMatch(code -> code.equalsIgnoreCase(tables.versionName()) && !code.equals(tables.versionName()))) throw refused();
            var upgradeVersion = versions.get(tables.versionName());
            boolean installed = upgradeVersion != null;
            if (installed && !tables.sha().equals(upgradeVersion.sha256())) throw refused();
            for (String name : tables.tables()) {
                String physical = prefix + name;
                if (inventory.containsKey(physical) != installed) throw refused();
                if (installed) requireTableVersionShape(connection, physical, name, nativeTables, tables, versions);
            }
            if (installed && tables == ASSET_LABEL_UPGRADE) {
                TenantAssetLabelBootstrap.verify(connection, prefix + "asset_label_record", false);
            }
            targets.add(new TableUpgradeTarget(identity, versions, installed));
            if (!installed) excluded.add(versionTable);
        }
        var keepNames = inventory.keySet().stream().filter(name -> !excluded.contains(name)).sorted().toList();
        var result = new TableUpgradePlan(1, tables.kind(), toolSha, catalogSha, tables.sha(), receipt.toString(), receiptSha,
            database(connection).database(), inventory, TenantFieldInstallInspector.keep(connection, keepNames), List.copyOf(targets));
        validateTableUpgradePlan(connection, owner, result, tables);
        return result;
    }

    private static void validateTableUpgradePlan(Connection connection, TenantTableGroupProvisioner owner, TableUpgradePlan plan, TableUpgrade tables) throws Exception {
        if (plan == null || plan.formatVersion() != 1 || !tables.kind().equals(plan.kind())
                || !tables.sha().equals(plan.migrationSha256()) || !toolBinding().equals(plan.toolSha256())
                || !owner.currentCatalogSha256().equals(plan.catalogSha256()) || !plan.database().equals(database(connection).database())
                || plan.targets() == null || plan.targets().isEmpty() || plan.inventory() == null || plan.keep() == null) throw refused();
        if (!plan.targets().stream().map(TableUpgradeTarget::identity).toList().equals(TenantFieldInstallInspector.identities(connection))) throw refused();
        var requiredVersions = requiredTableVersions(owner, plan.catalogSha256(), tables);
        var expectedKeep = new java.util.HashSet<>(plan.inventory().keySet());
        for (TableUpgradeTarget target : plan.targets()) {
            if (target.versions() == null || !hasRequiredTableVersions(target.versions(), requiredVersions, tables) || target.versions().keySet().stream()
                    .anyMatch(code -> code.equalsIgnoreCase(tables.versionName()) && !code.equals(tables.versionName()))) throw refused();
            var upgradeVersion = target.versions().get(tables.versionName());
            if (target.installed() != (upgradeVersion != null)
                    || target.installed() && !tables.sha().equals(upgradeVersion.sha256())) throw refused();
            String prefix = prefix(target.identity());
            if (!plan.inventory().containsKey(prefix + "schema_version")
                || tables.prerequisites().stream().anyMatch(name -> !plan.inventory().containsKey(prefix + name))) throw refused();
            for (String name : tables.tables())
                if (plan.inventory().containsKey(prefix + name) != target.installed()) throw refused();
            if (!target.installed()) expectedKeep.remove(prefix + "schema_version");
        }
        if (!expectedKeep.equals(plan.keep().keySet())) throw refused();
        tableUpgradeSql(tables); tableUpgradeNative(owner, plan.catalogSha256(), tables);
        nativeVersion(owner, plan.catalogSha256());
    }

    private static void executeTableUpgrade(Connection connection, long connectionId, Connection monitor, long monitorId,
                                       TenantTableGroupProvisioner owner, TableUpgradePlan plan, String planSha,
                                       Path planPath, boolean resume, TableUpgrade tables, boolean observeComponent) throws Exception {
        stage = "EXECUTION";
        validateTableUpgradePlan(connection, owner, plan, tables);
        Path observation = observeComponent ? componentObservationPath(plan, planPath, planSha, resume, tables) : null;
        Path journalPath = planPath.resolveSibling(tables.journalPrefix() + planSha.toLowerCase(Locale.ROOT));
        JournalBinding binding = new JournalBinding(1, tables.kind(), planSha, plan.toolSha256(), plan.receiptSha256(),
            plan.catalogSha256(), plan.database().serverUuid());
        if (resume) {
            if (!Files.isDirectory(journalPath) || Files.isSymbolicLink(journalPath)) throw refused();
            Path saved = journalPath.resolve("binding.json");
            if (Files.isSymbolicLink(saved) || !binding.equals(JSON.readValue(Files.readAllBytes(saved), JournalBinding.class))) throw refused();
        } else {
            Files.createDirectory(journalPath);
            Files.write(journalPath.resolve("binding.json"), JSON.writeValueAsBytes(binding),
                StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, StandardOpenOption.SYNC);
        }
        TableUpgradeJournal journal = new TableUpgradeJournal(journalPath, planPath, binding, plan.targets(), tables);
        try (GuardWatch watch = new GuardWatch(monitor, monitorId, connectionId, journalPath)) {
            var nativeTables = tableUpgradeNative(owner, plan.catalogSha256(), tables);
            var sql = tableUpgradeSql(tables);
            for (TableUpgradeTarget target : plan.targets()) {
                if (target.installed()) continue;
                for (int i = 0; i < tables.tables().size(); i++) {
                    checkTableUpgrade(connection, connectionId, owner, plan, journal, watch, tables);
                    int progress = journal.progress(target.identity().id()), start = i * 2;
                    if (progress == start || progress == start + 1) {
                        if (progress == start) {
                            journal.add(target, tables.steps().get(start), connectionId);
                            checkTableUpgrade(connection, connectionId, owner, plan, journal, watch, tables);
                        }
                        String table = prefix(target.identity()) + tables.tables().get(i);
                        if (!TenantFieldInstallInspector.inventory(connection).containsKey(table))
                            guardedDdl(connection, sql.get(i), target.identity().tenantCode(), watch);
                        requireTableVersionShape(connection, table, tables.tables().get(i), nativeTables, tables, target.versions());
                        if (number(connection, "SELECT COUNT(*) FROM `" + table + "`") != 0) throw refused();
                        journal.add(target, tables.steps().get(start + 1), connectionId);
                    }
                }
                checkTableUpgrade(connection, connectionId, owner, plan, journal, watch, tables);
                int progress = journal.progress(target.identity().id());
                int versionStart = tables.tables().size() * 2;
                if (progress == versionStart || progress == versionStart + 1) {
                    if (progress == versionStart) {
                        // 原日志、空表和旧版本行已重核。测试在此中断才能验证原 Resume 补写且只补写一次。
                        if (observation != null) awaitComponentInterruption(observation, planSha, target, watch);
                        journal.add(target, "VERSION_STARTED", connectionId);
                        checkTableUpgrade(connection, connectionId, owner, plan, journal, watch, tables);
                    }
                    String versionTable = prefix(target.identity()) + "schema_version";
                    var versions = TenantFieldInstallInspector.versions(connection, versionTable);
                    if (versions.equals(target.versions())) {
                        watch.requireHealthy(); recordTableUpgradeVersion(connection, target, tables); watch.requireHealthy();
                    } else if (!tableUpgradeVersionApplied(target, versions, tables)) throw refused();
                    if (!tableUpgradeVersionApplied(target, TenantFieldInstallInspector.versions(connection, versionTable), tables)) throw refused();
                    journal.add(target, "VERSION_DONE", connectionId);
                }
            }
            checkTableUpgrade(connection, connectionId, owner, plan, journal, watch, tables);
        }
    }

    private static Path componentObservationPath(TableUpgradePlan plan, Path planPath, String planSha, boolean resume,
                                                 TableUpgrade tables) throws Exception {
        if (resume || tables != INITIALIZATION_COMPONENT_UPGRADE) throw refused();
        requireInitializationComponentSample(plan);
        Path path = planPath.resolveSibling("initialization-component-observation-" + planSha.toLowerCase(Locale.ROOT) + ".json");
        if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) throw refused();
        return path;
    }

    private static TableUpgradeTarget requireInitializationComponentSample(TableUpgradePlan plan) throws Exception {
        var pending = plan.targets().stream().filter(target -> !target.installed()).toList();
        if (!"finance_test".equals(plan.database().name())
            || pending.size() != 1 || !COMPONENT_SAMPLE_CODE.equals(pending.getFirst().identity().tenantCode())) throw refused();
        var target = pending.getFirst();
        var versions = new TreeMap<String, String>();
        target.versions().forEach((code, version) -> versions.put(code, version.sha256()));
        requireComponentBaselineVersions(versions);
        return target;
    }

    private static void requireComponentBaselineVersions(TreeMap<String, String> versions) throws Exception {
        var declarations = new StringBuilder();
        versions.forEach((code, digest) -> declarations.append(code).append('=').append(digest).append('\n'));
        if (versions.size() != 65 || !COMPONENT_SAMPLE_VERSION_SET_SHA256.equals(sha(declarations.toString().getBytes(StandardCharsets.UTF_8)))) {
            throw refused();
        }
    }

    private static ComponentPreparationSources componentPreparationSources(TenantTableGroupProvisioner owner) throws Exception {
        var current = owner.fixedTableBuildSources(COMPONENT_SAMPLE_CODE, COMPONENT_SAMPLE_CATALOG_SHA256);
        // 冻结目录比 008 恰多一张组件表。只投影已经核对过的共同定义，不用新版本的目录模拟历史。
        var legacy = current.stream().filter(table -> !"initialization_component".equals(table.logicalName()))
            .sorted(Comparator.comparing(TenantTableGroupProvisioner.FixedTableBuildSource::physicalName)).toList();
        if (current.size() != 106 || legacy.size() != 105) throw refused();
        var fingerprints = new StringBuilder();
        legacy.forEach(table -> fingerprints.append(table.physicalName()).append('=').append(table.logicalName()).append('=')
            .append(table.sqlSha256()).append('=').append(table.nativeSha256()).append('\n'));
        if (!COMPONENT_SAMPLE_TABLE_SET_SHA256.equals(sha(fingerprints.toString().getBytes(StandardCharsets.UTF_8)))) throw refused();
        var versions = new TreeMap<>(TenantSchemaVersionSource.requireDeclared(owner, COMPONENT_SAMPLE_CODE, COMPONENT_SAMPLE_CATALOG_SHA256).versions());
        if (!INITIALIZATION_COMPONENT_UPGRADE.sha().equals(versions.remove(INITIALIZATION_COMPONENT_UPGRADE.versionName()))) throw refused();
        requireComponentBaselineVersions(versions);
        return new ComponentPreparationSources(COMPONENT_SAMPLE_CATALOG_SHA256, legacy, Collections.unmodifiableSortedMap(versions));
    }

    private static ComponentPreparationPlan inspectComponentPreparation(Connection connection, TenantTableGroupProvisioner owner,
        Path receipt, String receiptSha, String toolSha) throws Exception {
        var sources = componentPreparationSources(owner);
        var identities = TenantFieldInstallInspector.identities(connection);
        var inventory = TenantFieldInstallInspector.inventory(connection);
        String prefix = COMPONENT_SAMPLE_CODE.toLowerCase(Locale.ROOT) + "_";
        if (inventory.keySet().stream().anyMatch(name -> name.toLowerCase(Locale.ROOT).startsWith(prefix))) throw refused();
        String administratorAlias = COMPONENT_SAMPLE_CODE + "_admin";
        requireUnallocatedComponentSample(connection, administratorAlias);
        var keep = TenantFieldInstallInspector.keep(connection, inventory.keySet().stream().sorted().toList());
        long auditUpperId = number(connection, "SELECT COALESCE(MAX(event_id),0) FROM platform_identity_audit");
        var protection = componentPreparationProtection(connection, auditUpperId);
        return new ComponentPreparationPlan(1, COMPONENT_PREPARATION_KIND, receipt.toString(), receiptSha, toolSha,
            database(connection).database(), COMPONENT_SAMPLE_CODE, administratorAlias, sources, identities, inventory, keep, protection);
    }

    private static ComponentPreparationRecoveryPlan inspectPreparationRecovery(Connection connection,
        TenantTableGroupProvisioner owner, Path receipt, String receiptSha, String toolSha, String original, String originalSha) throws Exception {
        var source = readPreparationRecoverySource(connection, owner, receipt, receiptSha, toolSha, Path.of(original), originalSha);
        var plan = source.sample().plan;
        var remaining = remainingPreparationTables(plan.inventory(), source.tables(), 0, TenantFieldInstallInspector.inventory(connection));
        for (var table : remaining) requireEmptyPreparedTable(connection, table);
        long retainedAudits = requirePreparationRecoveryProtection(connection, plan, source.binding());
        source.sample().requireOriginalArtifacts();
        return preparationRecoveryPlan(source, retainedAudits);
    }

    private static ComponentPreparationRecoverySource readPreparationRecoverySource(Connection connection,
        TenantTableGroupProvisioner owner, Path receipt, String receiptSha, String toolSha, Path original, String originalSha) throws Exception {
        var sample = openComponentPreparation(original, originalSha);
        sample.requireDatabase(connection);
        var plan = sample.plan;
        if (!receipt.equals(sample.receipt) || !receiptSha.equals(plan.receiptSha256()) || !toolSha.equals(plan.toolSha256())
            || !plan.sources().equals(componentPreparationSources(owner)) || plan.protection() == null
            || !plan.protectedTenants().equals(TenantFieldInstallInspector.identities(connection))) throw refused();
        var binding = readPreparingComponentSample(connection, sample);
        var sources = plan.sources().tables();
        int count = verifyComponentDdlJournal(sample.ddlJournalPath(), binding, sources);
        return new ComponentPreparationRecoverySource(sample, binding, count, componentDdlJournalTail(sample.ddlJournalPath(), count),
            List.copyOf(sources.subList(0, count / 2).reversed()));
    }

    private static ComponentPreparationRecoveryPlan preparationRecoveryPlan(ComponentPreparationRecoverySource source, long retainedAudits) {
        var sample = source.sample();
        var plan = sample.plan;
        return new ComponentPreparationRecoveryPlan(1, COMPONENT_PREPARATION_RECOVERY_KIND, sample.path.getFileName().toString(),
            sample.digest(), plan.receiptSha256(), plan.toolSha256(), plan.database().serverUuid(), source.binding().reservationId(),
            source.binding().operationId(), source.verifiedDdlEvents(), source.preparationJournalTailSha256(),
            source.tables().stream().map(TenantTableGroupProvisioner.FixedTableBuildSource::physicalName).toList(), retainedAudits);
    }

    private static List<TenantTableGroupProvisioner.FixedTableBuildSource> remainingPreparationTables(
        Map<String, TenantFieldInstallInspector.Table> baseline, List<TenantTableGroupProvisioner.FixedTableBuildSource> tables,
        int progress, Map<String, TenantFieldInstallInspector.Table> actual) throws Exception {
        if (progress < 0 || progress > tables.size() * 2) throw refused();
        int first = progress / 2;
        // 恢复日志 STARTED 落盘后才允许接续已成功删除而未记 DONE 的这一张表。
        if (progress % 2 == 1 && !actual.containsKey(tables.get(first).physicalName())) first++;
        var remaining = tables.subList(first, tables.size());
        Map<String, TenantFieldInstallInspector.Table> expected = new TreeMap<>(baseline);
        for (var table : remaining) {
            if (expected.put(table.physicalName(), new TenantFieldInstallInspector.Table("BASE TABLE", "InnoDB")) != null) throw refused();
        }
        if (!expected.equals(actual)) throw refused();
        return remaining;
    }

    private static void restoreComponentPreparation(Connection connection, long id, Connection monitor, long monitorId,
        TenantTableGroupProvisioner owner, Path receipt, String receiptSha, String toolSha, Path planPath, String planSha,
        boolean resume) throws Exception {
        byte[] bytes = Files.readAllBytes(planPath);
        if (!planSha.equals(sha(bytes))) throw refused();
        var expected = JSON.readValue(bytes, ComponentPreparationRecoveryPlan.class);
        if (expected.formatVersion() != 1 || !COMPONENT_PREPARATION_RECOVERY_KIND.equals(expected.kind())
            || !receiptSha.equals(expected.receiptSha256()) || !toolSha.equals(expected.toolSha256())
            || !expected.preparationPlanFile().matches("audit-upgrade-plan-[a-f0-9]{32}[.]json")) throw refused();
        var source = readPreparationRecoverySource(connection, owner, receipt, receiptSha, toolSha,
            planPath.resolveSibling(expected.preparationPlanFile()), expected.preparationPlanSha256());
        var initial = source.sample().plan;
        var binding = source.binding();
        long retainedAudits = requirePreparationRecoveryProtection(connection, initial, binding);
        if (!expected.equals(preparationRecoveryPlan(source, retainedAudits))) throw refused();
        var dropSources = preparationDropSources(source.tables());
        String tag = planSha.toLowerCase(Locale.ROOT);
        Path journalPath = planPath.resolveSibling("initialization-component-preparation-recovery-journal-" + tag);
        var recoveryBinding = new ComponentPreparationDdlBinding(1, planSha, binding.databaseUuid(), binding.tenantCode(),
            binding.reservationId(), binding.operationId(), binding.actorUserId(), binding.capabilitySha256());
        if (!resume) {
            for (var table : remainingPreparationTables(initial.inventory(), source.tables(), 0, TenantFieldInstallInspector.inventory(connection))) {
                requireEmptyPreparedTable(connection, table);
            }
            Files.createDirectory(journalPath);
            writeComponentDdlRecord(journalPath.resolve("binding.json"), JSON.writeValueAsBytes(recoveryBinding));
        }
        int count = verifyComponentDdlJournal(journalPath, recoveryBinding, dropSources);
        var journal = new ComponentPreparationDdlJournal(journalPath, dropSources, componentDdlJournalTail(journalPath, count), count);
        try (GuardWatch watch = new GuardWatch(monitor, monitorId, id, journalPath)) {
            for (int step = count; step < dropSources.size() * 2; step++) {
                checkPreparationCleanupGuard(connection, id, watch, source, planPath, planSha, journal, recoveryBinding);
                var table = source.tables().get(step / 2);
                var remaining = remainingPreparationTables(initial.inventory(), source.tables(), step, TenantFieldInstallInspector.inventory(connection));
                String sql = preparationDropSql(table);
                if (remaining.contains(table)) {
                    requireEmptyPreparedTable(connection, table);
                    if (step % 2 == 1) {
                        guardedDdl(connection, sql, binding.tenantCode(), watch);
                        remainingPreparationTables(initial.inventory(), source.tables(), step + 1, TenantFieldInstallInspector.inventory(connection));
                    }
                }
                journal.add(table.physicalName(), sql, step % 2 == 0 ? "TABLE_STARTED" : "TABLE_DONE");
            }
            checkPreparationCleanupGuard(connection, id, watch, source, planPath, planSha, journal, recoveryBinding);
            backup("VerifyAuditBackup", receipt);
            checkPreparationCleanupGuard(connection, id, watch, source, planPath, planSha, journal, recoveryBinding);
            remainingPreparationTables(initial.inventory(), source.tables(), journal.count, TenantFieldInstallInspector.inventory(connection));
            if (!initial.protectedTenants().equals(TenantFieldInstallInspector.identities(connection))
                || requirePreparationRecoveryProtection(connection, initial, binding) != retainedAudits) throw refused();
            watch.requireHealthy();
            var result = new ComponentPreparationRecoveryResult(1, planSha, source.sample().digest(), binding.tenantCode(),
                binding.reservationId(), binding.operationId(), "PREPARING", COMPONENT_SAMPLE_CODE, retainedAudits,
                dropSources.size(), journal.previous);
            Path resultPath = planPath.resolveSibling("initialization-component-preparation-recovery-result-" + tag + ".json");
            if (Files.exists(resultPath, LinkOption.NOFOLLOW_LINKS)) {
                if (!result.equals(JSON.readValue(readComponentDdlRecord(resultPath), ComponentPreparationRecoveryResult.class))) throw refused();
            } else writeComponentDdlRecord(resultPath, JSON.writeValueAsBytes(result));
        }
    }

    private static List<TenantTableGroupProvisioner.FixedTableBuildSource> preparationDropSources(
        List<TenantTableGroupProvisioner.FixedTableBuildSource> sources) throws Exception {
        var result = new ArrayList<TenantTableGroupProvisioner.FixedTableBuildSource>();
        for (var table : sources) result.add(new TenantTableGroupProvisioner.FixedTableBuildSource(table.logicalName(),
            table.physicalName(), table.sqlSha256(), table.nativeSha256(), sha(preparationDropSql(table).getBytes(StandardCharsets.UTF_8))));
        return List.copyOf(result);
    }

    private static String preparationDropSql(TenantTableGroupProvisioner.FixedTableBuildSource table) throws Exception {
        if (!table.physicalName().matches("ops09l146a_[a-z][a-z0-9_]*")) throw refused();
        return "DROP TABLE `" + table.physicalName() + "`";
    }

    private static void checkPreparationCleanupGuard(Connection connection, long id, GuardWatch watch,
        ComponentPreparationRecoverySource source, Path planPath, String planSha, ComponentPreparationDdlJournal journal,
        ComponentPreparationDdlBinding recoveryBinding) throws Exception {
        stage = "GUARD";
        watch.requireHealthy(); quiet(connection, id, watch.monitorId(), id);
        source.sample().requireOriginalArtifacts();
        if (!planSha.equals(fileSha(planPath)) || !source.binding().equals(readPreparingComponentSample(connection, source.sample()))
            || verifyComponentDdlJournal(source.sample().ddlJournalPath(), source.binding(), source.sample().plan.sources().tables())
                != source.verifiedDdlEvents()
            || !source.preparationJournalTailSha256().equals(componentDdlJournalTail(source.sample().ddlJournalPath(), source.verifiedDdlEvents()))
            || verifyComponentDdlJournal(journal.directory, recoveryBinding, journal.sources) != journal.count
            || !journal.previous.equals(componentDdlJournalTail(journal.directory, journal.count))) throw refused();
        watch.requireHealthy();
    }

    private static ComponentPreparationDdlBinding readPreparingComponentSample(Connection connection, ComponentSamplePreparation sample)
        throws Exception {
        try (var statement = connection.prepareStatement("""
                SELECT id, tenant_code, operation_id, created_by_user_id, capability_sha256, request_sha256, command_snapshot_json,
                       template_catalog_sha256, state FROM tenant_creation_reservation WHERE LOWER(tenant_code)=?
                """)) {
            statement.setString(1, COMPONENT_SAMPLE_CODE.toLowerCase(Locale.ROOT));
            try (var rows = statement.executeQuery()) {
                if (!rows.next()) throw refused();
                String code = rows.getString("tenant_code");
                long reservationId = rows.getLong("id");
                long actorId = rows.getLong("created_by_user_id");
                String operationId = rows.getString("operation_id");
                String capability = rows.getString("capability_sha256");
                String requestDigest = rows.getString("request_sha256");
                if (!COMPONENT_SAMPLE_CODE.equals(code) || reservationId <= 0 || actorId <= 0 || operationId == null
                    || !UUID.fromString(operationId).toString().equals(operationId) || requestDigest == null || !requestDigest.matches("[0-9a-f]{64}")
                    || !TenantCreationDigests.capability(operationId, requestDigest).equals(capability)
                    || !COMPONENT_SAMPLE_CATALOG_SHA256.equals(rows.getString("template_catalog_sha256"))
                    || !"PREPARING".equals(rows.getString("state"))) throw refused();
                TenantCreationRequestSnapshot.requireComponentSample(rows.getString("command_snapshot_json"), sample.digest());
                if (rows.next() || statement.getWarnings() != null || rows.getWarnings() != null) throw refused();
                return sample.ddlBinding(code, reservationId, operationId, actorId, capability);
            }
        }
    }

    private static void requireEmptyPreparedTable(Connection connection, TenantTableGroupProvisioner.FixedTableBuildSource source)
        throws Exception {
        String table = source.physicalName();
        String structure = TenantTableStructure.canonicalShowCreate(TenantFieldInstallInspector.showCreate(connection, table), table);
        if (!source.nativeSha256().equals(sha(structure.getBytes(StandardCharsets.UTF_8)))
            || number(connection, "SELECT COUNT(*) FROM `" + table + "`") != 0) throw refused();
    }

    private static long requirePreparationRecoveryProtection(Connection connection, ComponentPreparationPlan plan,
                                                             ComponentPreparationDdlBinding binding) throws Exception {
        var before = plan.protection();
        var live = componentPreparationProtection(connection, before.auditUpperId());
        if (!before.codeLocksSha256().equals(live.codeLocksSha256()) || !before.reservationsSha256().equals(live.reservationsSha256())
            || !before.auditSha256().equals(live.auditSha256()) || !before.allocators().keySet().equals(live.allocators().keySet())) throw refused();
        var actual = TenantFieldInstallInspector.keep(connection, plan.keep().keySet().stream().sorted().toList());
        for (var entry : plan.keep().entrySet()) {
            String name = entry.getKey();
            if (before.allocators().containsKey(name)) {
                var oldAllocator = before.allocators().get(name);
                var newAllocator = live.allocators().get(name);
                if (!oldAllocator.structureSha256().equals(newAllocator.structureSha256())
                    || new BigInteger(newAllocator.nextValue()).compareTo(new BigInteger(oldAllocator.nextValue())) < 0
                    || !"tenant_creation_reservation".equals(name) && !entry.getValue().checksum().equals(actual.get(name).checksum())) throw refused();
            } else if ("fms_tenant_code_lock".equals(name) || "platform_identity_audit".equals(name)) {
                if (!entry.getValue().structureSha256().equals(actual.get(name).structureSha256())) throw refused();
            } else if (!entry.getValue().equals(actual.get(name))) throw refused();
        }
        if (number(connection, "SELECT COUNT(*) FROM fms_tenant_code_lock WHERE tenant_code_key='OPS09L146A'") != 1) throw refused();
        try (var statement = connection.prepareStatement("""
                SELECT COUNT(*), COALESCE(SUM(CASE WHEN actor_kind='PLATFORM_USER' AND operator_user_id=? AND module_code='tenant'
                    AND action_type='TENANT_CREATE_FAILURE' AND target_type='TENANT_CREATION_RESERVATION' AND target_code=?
                    THEN 1 ELSE 0 END),0) FROM platform_identity_audit WHERE event_id > ?
                """)) {
            statement.setLong(1, binding.actorUserId());
            statement.setBytes(2, Long.toString(binding.reservationId()).getBytes(StandardCharsets.UTF_8));
            statement.setLong(3, before.auditUpperId());
            try (var rows = statement.executeQuery()) {
                if (!rows.next()) throw refused();
                long count = rows.getLong(1);
                if (count < 0 || count != rows.getLong(2) || rows.next()
                    || statement.getWarnings() != null || rows.getWarnings() != null) throw refused();
                return count;
            }
        }
    }

    private static ComponentPreparationProtection componentPreparationProtection(Connection connection, long auditUpperId) throws Exception {
        // 样本可能追加锁键、预留和失败审计。对其余行独立取摘要，后续恢复可核原有事实的完整性。
        try (var locks = connection.prepareStatement("""
                 SELECT SHA2(CAST(JSON_ARRAY(tenant_code_key, created_at) AS CHAR CHARACTER SET utf8mb4),256)
                 FROM fms_tenant_code_lock WHERE tenant_code_key <> ? ORDER BY BINARY tenant_code_key
                 """);
             var reservations = connection.prepareStatement("""
                 SELECT SHA2(CAST(JSON_ARRAY(id, tenant_code, created_by_user_id, operation_id, capability_sha256,
                   template_catalog_sha256, state, expires_at, create_time, update_time, request_sha256, command_snapshot_json)
                   AS CHAR CHARACTER SET utf8mb4),256)
                 FROM tenant_creation_reservation WHERE LOWER(tenant_code) <> ? ORDER BY id
                 """);
             var audit = connection.prepareStatement("""
                 SELECT SHA2(CAST(JSON_ARRAY(event_id, actor_kind, operator_user_id, HEX(operator_username), operator_real_name,
                   subject_user_id, HEX(subject_username), HEX(attempted_username), client_ip, module_code, action_type,
                   target_type, HEX(target_code), change_summary, before_state, after_state, occurred_at_iso, create_time,
                   HEX(source_namespace), HEX(source_event_key), source_subevent_present, HEX(source_subevent_key), HEX(source_identity_hash))
                   AS CHAR CHARACTER SET utf8mb4),256)
                 FROM platform_identity_audit WHERE event_id <= ? ORDER BY event_id
                 """)) {
            locks.setString(1, COMPONENT_SAMPLE_CODE);
            reservations.setString(1, COMPONENT_SAMPLE_CODE.toLowerCase(Locale.ROOT));
            audit.setLong(1, auditUpperId);
            var allocators = new TreeMap<String, ComponentAllocationBaseline>();
            for (String table : List.of("tenant_creation_reservation", "fms_tenant_identity_registry", "platform_identity_user")) {
                allocators.put(table, componentAllocationBaseline(connection, table));
            }
            return new ComponentPreparationProtection(componentProtectedRowDigest(locks), componentProtectedRowDigest(reservations),
                auditUpperId, componentProtectedRowDigest(audit), Collections.unmodifiableSortedMap(allocators));
        }
    }

    private static String componentProtectedRowDigest(java.sql.PreparedStatement statement) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (var rows = statement.executeQuery()) {
            while (rows.next()) {
                String row = rows.getString(1);
                if (row == null || !row.matches("[a-f0-9]{64}")) throw refused();
                digest.update(HexFormat.of().parseHex(row));
            }
            if (statement.getWarnings() != null || rows.getWarnings() != null) throw refused();
        }
        return HexFormat.of().withUpperCase().formatHex(digest.digest());
    }

    private static ComponentAllocationBaseline componentAllocationBaseline(Connection connection, String table) throws Exception {
        try (var statement = connection.prepareStatement("""
                 SELECT AUTO_INCREMENT FROM information_schema.TABLES WHERE TABLE_SCHEMA='finance_test' AND BINARY TABLE_NAME=BINARY ?
                 """)) {
            statement.setString(1, table);
            try (var rows = statement.executeQuery()) {
                if (!rows.next()) throw refused();
                String nextValue = rows.getString(1);
                if (nextValue == null || !nextValue.matches("[1-9][0-9]{0,19}") || rows.next()
                    || statement.getWarnings() != null || rows.getWarnings() != null) throw refused();
                String shape = TenantTableStructure.canonicalShowCreate(TenantFieldInstallInspector.showCreate(connection, table), table);
                return new ComponentAllocationBaseline(sha(shape.getBytes(StandardCharsets.UTF_8)), nextValue);
            }
        }
    }

    private static void requireUnallocatedComponentSample(Connection connection, String administratorAlias) throws Exception {
        // 历史登记、预留或锁键残留均占用原身份，不能把它当作本次全新样本。
        try (var statement = connection.prepareStatement("""
                SELECT (SELECT COUNT(*) FROM tenant WHERE LOWER(tenant_code)=?)
                     + (SELECT COUNT(*) FROM tenant_creation_reservation WHERE LOWER(tenant_code)=?)
                     + (SELECT COUNT(*) FROM fms_tenant_identity_registry WHERE LOWER(tenant_code)=?)
                     + (SELECT COUNT(*) FROM fms_tenant_lifecycle_fence WHERE LOWER(tenant_code)=?)
                     + (SELECT COUNT(*) FROM fms_tenant_code_lock WHERE tenant_code_key=?)
                     + (SELECT COUNT(*) FROM platform_identity_user WHERE login_username=? OR LOWER(default_tenant_code)=?)
                """)) {
            String code = COMPONENT_SAMPLE_CODE.toLowerCase(Locale.ROOT);
            for (int parameter = 1; parameter <= 4; parameter++) statement.setString(parameter, code);
            statement.setString(5, COMPONENT_SAMPLE_CODE);
            statement.setBytes(6, com.fms.auth.LoginIdentityKeys.username(administratorAlias));
            statement.setString(7, code);
            try (var rows = statement.executeQuery()) {
                if (!rows.next() || rows.getLong(1) != 0 || rows.wasNull() || rows.next()
                    || statement.getWarnings() != null || rows.getWarnings() != null) throw refused();
            }
        }
    }

    private static ComponentRecoveryPlan inspectComponentRecovery(Connection connection, TenantTableGroupProvisioner owner,
        Path receipt, String receiptSha, String toolSha, String originalPlan, String originalSha) throws Exception {
        Path original = Path.of(originalPlan).toAbsolutePath().normalize();
        var input = readComponentRecoveryInput(connection, owner, receipt, receiptSha, toolSha, original, originalSha);
        return readComponentRecoveryState(connection, owner, input);
    }

    private static ComponentRecoveryInput readComponentRecoveryInput(Connection connection, TenantTableGroupProvisioner owner,
        Path receipt, String receiptSha, String toolSha, Path original, String originalSha) throws Exception {
        requireLocalReceipt(receipt, original);
        if (!originalSha.matches("[A-F0-9]{64}") || !Files.isRegularFile(original, LinkOption.NOFOLLOW_LINKS)) throw refused();
        byte[] bytes = Files.readAllBytes(original);
        if (!originalSha.equals(sha(bytes))) throw refused();
        var plan = JSON.readValue(bytes, TableUpgradePlan.class);
        if (!toolSha.equals(plan.toolSha256()) || !receipt.toString().equals(plan.receiptPath())
            || !receiptSha.equals(plan.receiptSha256())) throw refused();
        validateTableUpgradePlan(connection, owner, plan, INITIALIZATION_COMPONENT_UPGRADE);
        return new ComponentRecoveryInput(original, originalSha, plan, requireInitializationComponentSample(plan));
    }

    private static ComponentRecoveryPlan readComponentRecoveryState(Connection connection, TenantTableGroupProvisioner owner,
        ComponentRecoveryInput input) throws Exception {
        var plan = input.plan();
        var target = input.target();
        var tables = INITIALIZATION_COMPONENT_UPGRADE;
        String samplePrefix = prefix(target.identity());
        String component = samplePrefix + tables.tables().getFirst();
        var inventory = TenantFieldInstallInspector.inventory(connection);
        boolean present = inventory.containsKey(component);
        var expected = new TreeMap<>(plan.inventory());
        if (present) expected.put(component, new TenantFieldInstallInspector.Table("BASE TABLE", "InnoDB"));
        if (!expected.equals(inventory)) throw refused();
        // 旧凭据、审计和其他企业以 S105 原保护清单逐表核对；只有样本空组件与新增版本行可发生变化。
        if (!plan.keep().equals(TenantFieldInstallInspector.keep(connection, plan.keep().keySet().stream().sorted().toList()))) throw refused();
        String versionTable = samplePrefix + "schema_version";
        requireNative(connection, versionTable, nativeVersion(owner, plan.catalogSha256()));
        var versions = TenantFieldInstallInspector.versions(connection, versionTable);
        var componentVersion = versions.get(tables.versionName());
        if (!versions.equals(target.versions()) && (!present || !tableUpgradeVersionApplied(target, versions, tables))) throw refused();
        if (present) {
            requireTableVersionShape(connection, component, tables.tables().getFirst(),
                tableUpgradeNative(owner, plan.catalogSha256(), tables), tables, versions);
            if (number(connection, "SELECT COUNT(*) FROM `" + component + "`") != 0) throw refused();
        }
        if (!input.originalSha().equals(fileSha(input.original()))) throw refused();
        return new ComponentRecoveryPlan(1, COMPONENT_RECOVERY_KIND, input.original().getFileName().toString(),
            input.originalSha(), plan.receiptSha256(), plan.toolSha256(), target.identity().id(), target.identity().tenantCode(), present, componentVersion);
    }

    private static void restoreComponent(Connection connection, long id, Connection monitor, long monitorId,
        TenantTableGroupProvisioner owner, Path receipt, String receiptSha, String toolSha, Path planPath, String planSha,
        boolean resume) throws Exception {
        byte[] bytes = Files.readAllBytes(planPath);
        if (!planSha.equals(sha(bytes))) throw refused();
        var expected = JSON.readValue(bytes, ComponentRecoveryPlan.class);
        if (expected.formatVersion() != 1 || !COMPONENT_RECOVERY_KIND.equals(expected.kind())
            || !receiptSha.equals(expected.receiptSha256()) || !toolSha.equals(expected.toolSha256())
            || !expected.originalPlanFile().matches("audit-upgrade-plan-[a-f0-9]{32}[.]json")) throw refused();
        var input = readComponentRecoveryInput(connection, owner, receipt, receiptSha, toolSha,
            planPath.resolveSibling(expected.originalPlanFile()), expected.originalPlanSha256());
        var target = input.target();
        if (expected.tenantId() != target.identity().id() || !target.identity().tenantCode().equals(expected.tenantCode())
            || !expected.componentPresent() && expected.componentVersion() != null) throw refused();
        var tables = COMPONENT_RECOVERY;
        var journalPath = planPath.resolveSibling(tables.journalPrefix() + planSha.toLowerCase(Locale.ROOT));
        var binding = new JournalBinding(1, tables.kind(), planSha, toolSha, receiptSha, input.plan().catalogSha256(),
            input.plan().database().serverUuid());
        if (resume) {
            if (!Files.isDirectory(journalPath, LinkOption.NOFOLLOW_LINKS) || !journalPath.toRealPath().equals(journalPath)) throw refused();
        } else {
            if (!expected.equals(readComponentRecoveryState(connection, owner, input))) throw refused();
            Files.createDirectory(journalPath);
            Files.write(journalPath.resolve("binding.json"), JSON.writeValueAsBytes(binding),
                StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, StandardOpenOption.SYNC);
        }
        var journal = new TableUpgradeJournal(journalPath, planPath, binding, List.of(target), tables);
        try (GuardWatch watch = new GuardWatch(monitor, monitorId, id, journalPath)) {
            for (int progress = journal.progress(target.identity().id()); progress < tables.steps().size(); progress++) {
                var actual = checkComponentRecovery(connection, id, owner, input, receipt, watch, journal, expected, progress);
                if (progress == 1 && actual.componentVersion() != null) {
                    removeComponentVersion(connection, target, actual.componentVersion(), watch);
                    checkComponentRecovery(connection, id, owner, input, receipt, watch, journal, expected, 2);
                }
                if (progress == 3 && actual.componentPresent()) {
                    guardedDdl(connection, COMPONENT_RECOVERY_DROP, expected.tenantCode(), watch);
                    checkComponentRecovery(connection, id, owner, input, receipt, watch, journal, expected, 4);
                }
                journal.add(target, tables.steps().get(progress), id);
            }
            checkComponentRecovery(connection, id, owner, input, receipt, watch, journal, expected, 4);
        }
    }

    private static ComponentRecoveryPlan checkComponentRecovery(Connection connection, long id, TenantTableGroupProvisioner owner,
        ComponentRecoveryInput input, Path receipt, GuardWatch watch, TableUpgradeJournal journal, ComponentRecoveryPlan expected,
        int progress) throws Exception {
        stage = "GUARD";
        watch.requireHealthy(); quiet(connection, id, watch.monitorId(), id); journal.verify();
        if (progress == 1 || progress == 3) backup("VerifyAuditBackup", receipt);
        var actual = readComponentRecoveryState(connection, owner, input);
        if (!componentRecoveryPhaseMatches(expected, actual, progress)
            || !expected.receiptSha256().equals(fileSha(receipt))) throw refused();
        quiet(connection, id, watch.monitorId(), id); watch.requireHealthy();
        return actual;
    }

    private static boolean componentRecoveryPhaseMatches(ComponentRecoveryPlan expected, ComponentRecoveryPlan actual, int progress) {
        boolean exactVersion = Objects.equals(expected.componentVersion(), actual.componentVersion());
        boolean exactTable = expected.componentPresent() == actual.componentPresent();
        // 只在本恢复日志已登记对应 STARTED 时接住介于两次见证之间的真实变化。
        boolean versionAbsent = actual.componentVersion() == null;
        return switch (progress) {
            case 0 -> exactVersion && exactTable;
            case 1 -> exactTable && (exactVersion || versionAbsent);
            case 2 -> exactTable && versionAbsent;
            case 3 -> versionAbsent && (exactTable || !actual.componentPresent());
            case 4 -> versionAbsent && !actual.componentPresent();
            default -> false;
        };
    }

    private static void removeComponentVersion(Connection connection, TableUpgradeTarget target,
        TenantFieldInstallInspector.Version expected, GuardWatch watch) throws Exception {
        stage = "VERSION";
        watch.requireHealthy();
        if (!connection.getAutoCommit()) throw refused();
        try (var statement = connection.prepareStatement(componentRecoveryVersionSql(target))) {
            statement.setString(1, INITIALIZATION_COMPONENT_UPGRADE.versionName());
            statement.setString(2, expected.sha256());
            statement.setTimestamp(3, java.sql.Timestamp.valueOf(java.time.LocalDateTime.parse(expected.createTime())));
            if (statement.executeUpdate() != 1 || statement.getWarnings() != null) throw refused();
        }
        watch.requireHealthy();
    }

    private static String componentRecoveryVersionSql(TableUpgradeTarget target) throws Exception {
        return "DELETE FROM `" + prefix(target.identity()) + "schema_version` WHERE BINARY template_code = BINARY ?"
            + " AND BINARY template_sha256 = BINARY ? AND create_time = ?";
    }

    private static void awaitComponentInterruption(Path observation, String planSha, TableUpgradeTarget target,
                                                   GuardWatch watch) throws Exception {
        stage = "COMPONENT_OBSERVATION";
        ProcessHandle process = ProcessHandle.current();
        var marker = Map.of("phase", "COMPONENT_DONE", "planSha256", planSha, "tenantCode", target.identity().tenantCode(),
            "tenantId", Long.toString(target.identity().id()), "pid", process.pid(),
            "processStartedAt", process.info().startInstant().orElseThrow().toString());
        Files.write(observation, JSON.writeValueAsBytes(marker),
            StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, StandardOpenOption.SYNC);
        // 测试未中断进程也必须保留待续阶段，由原 Resume 重新核对实物以后才能登记版本。
        for (int remainingSeconds = 45; remainingSeconds > 0; remainingSeconds--) {
            watch.requireHealthy();
            Thread.sleep(1_000);
        }
        throw refused();
    }

    private static void checkTableUpgrade(Connection connection, long id, TenantTableGroupProvisioner owner, TableUpgradePlan plan,
                                     TableUpgradeJournal journal, GuardWatch watch, TableUpgrade tables) throws Exception {
        stage = "GUARD";
        watch.requireHealthy(); quiet(connection, id, watch.monitorId(), id); journal.verify();
        Path receipt = Path.of(plan.receiptPath());
        if (!plan.receiptSha256().equals(sha(Files.readAllBytes(receipt)))) throw refused();
        backup("VerifyAuditBackup", receipt);
        if (!plan.receiptSha256().equals(sha(Files.readAllBytes(receipt)))) throw refused();
        validateTableUpgradePlan(connection, owner, plan, tables);
        if (!plan.keep().equals(TenantFieldInstallInspector.keep(connection, plan.keep().keySet().stream().sorted().toList()))) throw refused();
        var actualInventory = TenantFieldInstallInspector.inventory(connection);
        var expectedInventory = new TreeMap<>(plan.inventory());
        var nativeTables = tableUpgradeNative(owner, plan.catalogSha256(), tables);
        String versionNative = nativeVersion(owner, plan.catalogSha256());

        for (TableUpgradeTarget target : plan.targets()) {
            String prefix = prefix(target.identity()), versionTable = prefix + "schema_version";
            requireNative(connection, versionTable, versionNative);
            var versions = TenantFieldInstallInspector.versions(connection, versionTable);
            requireTableUpgradePrerequisites(connection, prefix, nativeTables, tables, versions);
            if (target.installed()) {
                if (!target.versions().equals(versions)) throw refused();
                for (String name : tables.tables()) requireTableVersionShape(connection, prefix + name, name, nativeTables, tables, versions);
                if (tables == ASSET_LABEL_UPGRADE) TenantAssetLabelBootstrap.verify(connection, prefix + "asset_label_record", false);
                continue;
            }
            int progress = journal.progress(target.identity().id());
            if (progress < 0 || progress > tables.steps().size()) throw refused();
            boolean before = target.versions().equals(versions), after = tableUpgradeVersionApplied(target, versions, tables);
            for (int i = 0; i < tables.tables().size(); i++) {
                String name = tables.tables().get(i), table = prefix + name;
                boolean exists = actualInventory.containsKey(table);
                if (progress <= i * 2 && exists || progress >= i * 2 + 2 && !exists) throw refused();
                if (exists) {
                    expectedInventory.put(table, new TenantFieldInstallInspector.Table("BASE TABLE", "InnoDB"));
                    requireTableVersionShape(connection, table, name, nativeTables, tables, versions);
                    if (tables == ASSET_LABEL_UPGRADE && after) {
                        TenantAssetLabelBootstrap.verify(connection, table, true);
                    } else if (number(connection, "SELECT COUNT(*) FROM `" + table + "`") != 0) throw refused();
                }
            }
            int versionPending = tables.tables().size() * 2 + 1;
            if (progress < versionPending && !before || progress == versionPending && !before && !after
                || progress == versionPending + 1 && !after) throw refused();
        }
        if (!expectedInventory.equals(actualInventory)) throw refused();
        journal.verify(); quiet(connection, id, watch.monitorId(), id); watch.requireHealthy();
    }

    private static boolean tableUpgradeVersionApplied(TableUpgradeTarget target, Map<String, TenantFieldInstallInspector.Version> actual, TableUpgrade tables) {
        var row = actual.get(tables.versionName());
        if (row == null || !tables.sha().equals(row.sha256()) || actual.size() != target.versions().size() + 1) return false;
        for (var entry : target.versions().entrySet()) if (!entry.getValue().equals(actual.get(entry.getKey()))) return false;
        return true;
    }

    private static void recordTableUpgradeVersion(Connection connection, TableUpgradeTarget target, TableUpgrade tables) throws Exception {
        stage = "VERSION";
        String table = prefix(target.identity()) + "schema_version";
        if (!connection.getAutoCommit() || !target.versions().equals(TenantFieldInstallInspector.versions(connection, table))) throw refused();
        connection.setAutoCommit(false);
        boolean commitStarted = false, transactionFinished = false;
        try {
            // 内置模板、不可变首版和结构版本同一提交；恢复只会见到空表或完整版本。
            if (tables == ASSET_LABEL_UPGRADE) {
                TenantAssetLabelBootstrap.install(connection, prefix(target.identity()) + "asset_label_record");
            }
            try (var insert = connection.prepareStatement(versionInsertSql(table))) {
                insert.setString(1, tables.versionName()); insert.setString(2, tables.sha());
                if (insert.executeUpdate() != 1 || insert.getWarnings() != null) throw refused();
            }
            commitStarted = true; connection.commit(); transactionFinished = true;
        } catch (Exception failure) {
            if (!commitStarted) { connection.rollback(); transactionFinished = true; }
            throw failure;
        } finally {
            if (transactionFinished) connection.setAutoCommit(true);
        }
    }

    private static Map<String, String> tableUpgradeNative(TenantTableGroupProvisioner owner, String catalogSha, TableUpgrade tables) throws Exception {
        if (!tables.sha().equals(owner.fixedSourceSha256(tables.migrationSource(), catalogSha))) throw refused();
        Map<String, String> result = new TreeMap<>();
        List<String> names = new ArrayList<>(tables.tables());
        if (tables != ARCHIVE_UPGRADE) names.addAll(tables.prerequisites());
        for (String name : names) {
            String sql = owner.fixedTableUpgradeNativeShowCreate(name, catalogSha);
            var matcher = REFERENCE_HEADER.matcher(sql);
            if (!matcher.find()) throw refused();
            result.put(name, TenantTableStructure.canonicalShowCreate(sql, matcher.group(1)));
        }
        if (tables == ARCHIVE_UPGRADE) {
            result.put("audit_event", nativeTarget(owner, catalogSha));
            result.put("audit_identity_guard", nativeGuard(owner, catalogSha));
        }
        return result;
    }

    private static void requireTableVersionShape(Connection connection, String physical, String name,
            Map<String, String> nativeTables, TableUpgrade tables, Map<String, TenantFieldInstallInspector.Version> versions) throws Exception {
        if (tables == BUSINESS_NUMBER_UPGRADE || tables == BUSINESS_IMPORT_BATCH_UPGRADE) {
            AdditiveUpgrade upgrade = AdditiveUpgrade.VOUCHER_FILES_GROUPS;
            int position = upgrade.descriptor().tables().indexOf(name);
            if (position < 0 || AdditiveUpgrade.upgraded(connection, physical, nativeTables.get(name), upgrade.legacyShapes().get(position))
                    != upgrade.installed(versions)) throw refused();
            return;
        }
        requireNative(connection, physical, nativeTables.get(name));
    }

    private static List<String> tableUpgradeSql(TableUpgrade tables) throws Exception {
        if (tables == AdditiveUpgrade.PERIOD.descriptor()) return TenantPeriodObligationSchema.statements(ROOT);
        if (tables == AdditiveUpgrade.ASSET.descriptor()) return TenantPeriodObligationSchema.assetBasisStatements(ROOT);
        if (tables == AdditiveUpgrade.ASSET_CREATOR.descriptor()) return TenantPeriodObligationSchema.assetCreatorStatements(ROOT);
        if (tables == AdditiveUpgrade.FIRST_MIGRATION.descriptor()) return TenantPeriodObligationSchema.firstMigrationStatements(ROOT);
        if (tables == AdditiveUpgrade.VOUCHER_FILES_GROUPS.descriptor()) return TenantPeriodObligationSchema.voucherAttachmentAndGroupStatements(ROOT);
        var sources = sourceStatements(tables.migrationSource(), tables.sha());
        if (sources.size() != tables.tables().size()) throw refused();
        var statements = new ArrayList<String>();
        for (int index = 0; index < sources.size(); index++) {
            String statement = sources.get(index);
            if (tables != ARCHIVE_UPGRADE) statement = statement.replaceFirst("^CREATE TABLE IF NOT EXISTS ", "CREATE TABLE ");
            if (!statement.startsWith("CREATE TABLE `${tenant_code}_" + tables.tables().get(index) + "` (")) throw refused();
            statements.add(statement);
        }
        return List.copyOf(statements);
    }

    private static Map<String, String> requiredTableVersions(TenantTableGroupProvisioner owner,
        String catalogSha, TableUpgrade tables) {
        Map<String, String> result = new TreeMap<>();
        for (String source : tables.prerequisiteSources()) {
            result.put(Path.of(source).getFileName().toString(), owner.fixedSourceSha256(source, catalogSha));
        }
        return result;
    }

    private static boolean hasRequiredTableVersions(Map<String, TenantFieldInstallInspector.Version> versions,
        Map<String, String> requiredVersions, TableUpgrade tables) throws Exception {
        if (tables == ARCHIVE_UPGRADE) return targetVersion(versions);
        if (tables == INITIALIZATION_COMPONENT_UPGRADE) {
            for (String code : versions.keySet()) {
                var migration = ENTERPRISE_MIGRATION_VERSION.matcher(code);
                if (!migration.matches()) continue;
                int order = new BigInteger(migration.group(1)).compareTo(BigInteger.valueOf(46));
                if (order > 0 || order == 0 && !TenantTableDefinitionSources.ACCOUNTING_GENERATION_VERSION.equals(code)) return false;
            }
        }
        for (var requirement : requiredVersions.entrySet()) {
            var row = versions.get(requirement.getKey());
            boolean matches = VOUCHER_TEMPLATE.equals(requirement.getKey())
                ? voucherTemplateVersionMatches(versions, requirement.getValue())
                : row != null && requirement.getValue().equals(row.sha256());
            if (!matches || versions.keySet().stream()
                .anyMatch(code -> code.equalsIgnoreCase(requirement.getKey()) && !code.equals(requirement.getKey()))) return false;
        }
        return true;
    }

    private static void requireTableUpgradePrerequisites(Connection connection, String prefix, Map<String, String> nativeTables,
        TableUpgrade tables, Map<String, TenantFieldInstallInspector.Version> versions) throws Exception {
        for (String name : tables.prerequisites()) {
            if (tables == ARCHIVE_UPGRADE && "audit_identity_guard".equals(name)) {
                requireGuard(connection, prefix + name, nativeTables.get(name), true);
            } else {
                String nativeTarget = nativeTables.get(name);
                if ((tables == VOUCHER_CORRECTION_UPGRADE || tables == BUSINESS_NUMBER_UPGRADE) && "voucher".equals(name)) {
                    nativeTarget = voucherNativeForVersion(nativeTarget, versions);
                }
                requireNative(connection, prefix + name, nativeTarget);
            }
        }
    }

    private static Plan inspect(Connection connection, TenantTableGroupProvisioner owner, Path receipt, String receiptSha, String toolSha) throws Exception {
        String catalogSha = owner.currentCatalogSha256();
        String nativeTarget = nativeTarget(owner, catalogSha);
        String nativeGuard = nativeGuard(owner, catalogSha);
        String nativeVersion = nativeVersion(owner, catalogSha);
        migrationSql();
        sourceMigrationSql();
        var identities = TenantFieldInstallInspector.identities(connection);
        if (identities.isEmpty()) throw refused();
        var inventory = TenantFieldInstallInspector.inventory(connection);
        List<Target> targets = new ArrayList<>();
        Set<String> excluded = new java.util.HashSet<>();
        for (var identity : identities) {
            String prefix = prefix(identity);
            String event = prefix + "audit_event", version = prefix + "schema_version", guard = prefix + "audit_identity_guard";
            if (!inventory.containsKey(event) || !inventory.containsKey(version)) throw refused();
            requireNative(connection, version, nativeVersion);
            Map<String, TenantFieldInstallInspector.Version> versions = TenantFieldInstallInspector.versions(connection, version);
            Shape shape = shape(connection, event, nativeTarget);
            Origin origin;
            if (targetVersion(versions) && shape == Shape.FINAL && inventory.containsKey(guard)) {
                requireGuard(connection, guard, nativeGuard, true); origin = Origin.INSTALLED;
            } else if (sourceVersion(versions) && shape == Shape.BEFORE && inventory.containsKey(guard)) {
                requireGuard(connection, guard, nativeGuard, true); origin = Origin.SOURCE;
            } else if (legacyVersion(versions) && shape == Shape.LEGACY && !inventory.containsKey(guard)) {
                origin = Origin.LEGACY;
            } else throw refused();
            targets.add(new Target(identity, versions, payload(connection, event, origin), origin));
            if (origin != Origin.INSTALLED) { excluded.add(event); excluded.add(version); }
        }
        var keepNames = inventory.keySet().stream().filter(name -> !excluded.contains(name)).sorted().toList();
        var keep = TenantFieldInstallInspector.keep(connection, keepNames);
        var result = new Plan(1, KIND, toolSha, catalogSha, TARGET_SHA, receipt.toString(), receiptSha,
            database(connection).database(), inventory, keep, List.copyOf(targets));
        validatePlan(connection, owner, result);
        return result;
    }

    private static void execute(Connection connection, long connectionId, Connection monitor, long monitorId, TenantTableGroupProvisioner owner,
                                Plan plan, String planSha, Path planPath, boolean resume) throws Exception {
        stage = "EXECUTION";
        validatePlan(connection, owner, plan);
        Path journalPath = planPath.resolveSibling("audit-upgrade-journal-" + planSha.toLowerCase(Locale.ROOT));
        JournalBinding binding = new JournalBinding(1, KIND, planSha, plan.toolSha256(), plan.receiptSha256(),
            plan.catalogSha256(), plan.database().serverUuid());
        if (resume) {
            if (!Files.isDirectory(journalPath) || Files.isSymbolicLink(journalPath)) throw refused();
            Path saved = journalPath.resolve("binding.json");
            if (Files.isSymbolicLink(saved) || !binding.equals(JSON.readValue(Files.readAllBytes(saved), JournalBinding.class))) throw refused();
        } else {
            Files.createDirectory(journalPath);
            Files.write(journalPath.resolve("binding.json"), JSON.writeValueAsBytes(binding),
                StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, StandardOpenOption.SYNC);
        }
        Journal journal = new Journal(journalPath, planPath, binding, plan.targets());
        try (GuardWatch watch = new GuardWatch(monitor, monitorId, connectionId, journalPath)) {
            String nativeTarget = nativeTarget(owner, plan.catalogSha256());
            String nativeGuard = nativeGuard(owner, plan.catalogSha256());
            List<String> sql = migrationSql();
            List<String> sourceSql = sourceMigrationSql();
            for (Target target : plan.targets()) {
                if (target.origin() == Origin.INSTALLED) continue;
                String prefix = prefix(target.identity()), table = prefix + "audit_event", guard = prefix + "audit_identity_guard";
                check(connection, connectionId, owner, plan, journal, nativeTarget, watch);
                Shape current = shape(connection, table, nativeTarget);
                int progress = journal.progress(target.identity().id());
                if (target.origin() == Origin.LEGACY && (progress == 0 || progress == 1)) {
                    if (progress == 0) journal.add(target, "GUARD_STARTED", connectionId);
                    if (!TenantFieldInstallInspector.inventory(connection).containsKey(guard)) guardedDdl(connection, sourceSql.get(0), target.identity().tenantCode(), watch);
                    requireGuard(connection, guard, nativeGuard, false);
                    watch.requireHealthy();
                    journal.add(target, "GUARD_DONE", connectionId);
                    progress = 2;
                }
                check(connection, connectionId, owner, plan, journal, nativeTarget, watch);
                current = shape(connection, table, nativeTarget);
                if (target.origin() == Origin.LEGACY && (progress == 2 || progress == 3)) {
                    if (progress == 2) journal.add(target, "SOURCES_STARTED", connectionId);
                    if (current == Shape.LEGACY) guardedDdl(connection, sourceSql.get(1), target.identity().tenantCode(), watch);
                    else if (current != Shape.BEFORE) throw refused();
                    if (shape(connection, table, nativeTarget) != Shape.BEFORE) throw refused();
                    requireNullSources(connection, table);
                    watch.requireHealthy();
                    journal.add(target, "SOURCES_DONE", connectionId);
                    progress = 4;
                }
                check(connection, connectionId, owner, plan, journal, nativeTarget, watch);
                if (target.origin() == Origin.LEGACY && (progress == 4 || progress == 5)) {
                    if (progress == 4) journal.add(target, "SOURCE_VERSION_STARTED", connectionId);
                    var versions = TenantFieldInstallInspector.versions(connection, prefix + "schema_version");
                    if (versions.equals(target.versions())) {
                        recordSource(connection, target, nativeGuard, watch);
                    } else if (!sourceReadyVersions(target, versions)) throw refused();
                    requireGuard(connection, guard, nativeGuard, true);
                    if (!sourceReadyVersions(target, TenantFieldInstallInspector.versions(connection, prefix + "schema_version"))) throw refused();
                    watch.requireHealthy();
                    journal.add(target, "SOURCE_VERSION_DONE", connectionId);
                    progress = 6;
                }
                check(connection, connectionId, owner, plan, journal, nativeTarget, watch);
                current = shape(connection, table, nativeTarget);
                int offset = target.origin() == Origin.LEGACY ? 6 : 0;
                int finalProgress = progress - offset;
                if (finalProgress == 0 || finalProgress == 1) {
                    if (finalProgress == 0) journal.add(target, "ADD_STARTED", connectionId);
                    if (current == Shape.BEFORE) {
                        guardedDdl(connection, sql.get(0), target.identity().tenantCode(), watch);
                        current = shape(connection, table, nativeTarget);
                    }
                    if (current != Shape.TEMPORARY_DEFAULT) throw refused();
                    requireLegacy(connection, table, target);
                    watch.requireHealthy();
                    journal.add(target, "ADD_DONE", connectionId);
                    finalProgress = 2;
                }
                check(connection, connectionId, owner, plan, journal, nativeTarget, watch);
                current = shape(connection, table, nativeTarget);
                if (finalProgress == 2 || finalProgress == 3) {
                    if (finalProgress == 2) journal.add(target, "FINAL_STARTED", connectionId);
                    if (current == Shape.TEMPORARY_DEFAULT) {
                        guardedDdl(connection, sql.get(1), target.identity().tenantCode(), watch);
                        current = shape(connection, table, nativeTarget);
                    }
                    if (current != Shape.FINAL) throw refused();
                    requireLegacy(connection, table, target);
                    watch.requireHealthy();
                    journal.add(target, "FINAL_DONE", connectionId);
                    finalProgress = 4;
                }
                check(connection, connectionId, owner, plan, journal, nativeTarget, watch);
                if (finalProgress == 4 || finalProgress == 5) {
                    if (finalProgress == 4) journal.add(target, "VERSION_STARTED", connectionId);
                    var versions = TenantFieldInstallInspector.versions(connection, prefix + "schema_version");
                    if (readyForAuditVersion(target, versions)) {
                        recordVersion(connection, target, watch);
                    } else if (!upgradedVersions(target, versions)) throw refused();
                    if (!upgradedVersions(target, TenantFieldInstallInspector.versions(connection, prefix + "schema_version"))) throw refused();
                    watch.requireHealthy();
                    journal.add(target, "VERSION_DONE", connectionId);
                }
            }
            check(connection, connectionId, owner, plan, journal, nativeTarget, watch);
        }
    }

    private static void validatePlan(Connection connection, TenantTableGroupProvisioner owner, Plan plan) throws Exception {
        if (plan == null || plan.formatVersion() != 1 || !KIND.equals(plan.kind()) || !TARGET_SHA.equals(plan.migrationSha256())
                || !toolBinding().equals(plan.toolSha256())
                || !owner.currentCatalogSha256().equals(plan.catalogSha256()) || !plan.database().equals(database(connection).database())
                || plan.targets().isEmpty()) throw refused();
        if (!plan.targets().stream().map(Target::identity).toList().equals(TenantFieldInstallInspector.identities(connection))) throw refused();
        var expectedKeep = new java.util.HashSet<>(plan.inventory().keySet());
        var actualInventory = TenantFieldInstallInspector.inventory(connection);
        var expectedInventory = new TreeMap<>(plan.inventory());
        for (Target target : plan.targets()) {
            if (target.payload() == null || target.payload().rows() < 0 || target.payload().sha256() == null
                    || !target.payload().sha256().matches("[A-F0-9]{64}")
                    || target.origin() == null || target.versions() == null
                    || target.origin() == Origin.INSTALLED && !targetVersion(target.versions())
                    || target.origin() == Origin.SOURCE && !sourceVersion(target.versions())
                    || target.origin() == Origin.LEGACY && !legacyVersion(target.versions())) throw refused();
            String prefix = prefix(target.identity());
            String guard = prefix + "audit_identity_guard";
            if (!plan.inventory().containsKey(prefix + "audit_event") || !plan.inventory().containsKey(prefix + "schema_version")
                    || target.origin() == Origin.LEGACY && plan.inventory().containsKey(guard)
                    || target.origin() != Origin.LEGACY && !plan.inventory().containsKey(guard)) throw refused();
            if (target.origin() == Origin.LEGACY && actualInventory.containsKey(guard)) {
                expectedInventory.put(guard, new TenantFieldInstallInspector.Table("BASE TABLE", "InnoDB"));
            }
            if (target.origin() != Origin.INSTALLED) { expectedKeep.remove(prefix + "audit_event"); expectedKeep.remove(prefix + "schema_version"); }
        }
        if (!expectedInventory.equals(actualInventory) || !expectedKeep.equals(plan.keep().keySet())) throw refused();
        nativeTarget(owner, plan.catalogSha256());
        nativeGuard(owner, plan.catalogSha256());
        nativeVersion(owner, plan.catalogSha256());
    }

    private static void check(Connection connection, long id, TenantTableGroupProvisioner owner, Plan plan,
                              Journal journal, String nativeTarget, GuardWatch watch) throws Exception {
        stage = "GUARD";
        watch.requireHealthy();
        quiet(connection, id, watch.monitorId(), id);
        journal.verify();
        Path receipt = Path.of(plan.receiptPath());
        if (!plan.receiptSha256().equals(sha(Files.readAllBytes(receipt)))) throw refused();
        backup("VerifyAuditBackup", receipt);
        if (!plan.receiptSha256().equals(sha(Files.readAllBytes(receipt)))) throw refused();
        validatePlan(connection, owner, plan);
        if (!plan.keep().equals(TenantFieldInstallInspector.keep(connection, plan.keep().keySet().stream().sorted().toList()))) throw refused();
        String nativeGuard = nativeGuard(owner, plan.catalogSha256());
        String nativeVersion = nativeVersion(owner, plan.catalogSha256());
        Map<String, TenantFieldInstallInspector.Table> inventory = TenantFieldInstallInspector.inventory(connection);
        for (Target target : plan.targets()) {
            String prefix = prefix(target.identity()), table = prefix + "audit_event", guard = prefix + "audit_identity_guard";
            requireNative(connection, prefix + "schema_version", nativeVersion);
            if (!target.payload().equals(payload(connection, table, target.origin()))) throw refused();
            var versions = TenantFieldInstallInspector.versions(connection, prefix + "schema_version");
            Shape shape = shape(connection, table, nativeTarget);
            boolean guardPresent = inventory.containsKey(guard);
            if (target.origin() == Origin.INSTALLED) {
                if (!target.versions().equals(versions) || shape != Shape.FINAL || !guardPresent) throw refused();
                requireGuard(connection, guard, nativeGuard, true);
                continue;
            }
            int progress = journal.progress(target.identity().id());
            if (target.origin() == Origin.LEGACY && progress < 6) {
                if (progress == 0 && (guardPresent || shape != Shape.LEGACY)
                        || progress == 1 && shape != Shape.LEGACY
                        || progress == 2 && (!guardPresent || shape != Shape.LEGACY)
                        || progress == 3 && (!guardPresent || shape != Shape.LEGACY && shape != Shape.BEFORE)
                        || progress >= 4 && (!guardPresent || shape != Shape.BEFORE)) throw refused();
                if (shape == Shape.BEFORE) requireNullSources(connection, table);
                boolean old = target.versions().equals(versions), ready = sourceReadyVersions(target, versions);
                if (progress < 5 && !old || progress == 5 && !old && !ready) throw refused();
                if (guardPresent) requireGuard(connection, guard, nativeGuard, ready);
                continue;
            }
            if (!guardPresent) throw refused();
            requireGuard(connection, guard, nativeGuard, true);
            int finalProgress = target.origin() == Origin.LEGACY ? progress - 6 : progress;
            if (finalProgress < 0 || finalProgress > 6
                    || finalProgress == 0 && shape != Shape.BEFORE
                    || finalProgress == 1 && shape != Shape.BEFORE && shape != Shape.TEMPORARY_DEFAULT
                    || finalProgress == 2 && shape != Shape.TEMPORARY_DEFAULT
                    || finalProgress == 3 && shape != Shape.TEMPORARY_DEFAULT && shape != Shape.FINAL
                    || finalProgress >= 4 && shape != Shape.FINAL) throw refused();
            if (target.origin() == Origin.LEGACY && shape != Shape.LEGACY) requireNullSources(connection, table);
            if (shape == Shape.TEMPORARY_DEFAULT || shape == Shape.FINAL) requireInheritedSchemaVersion(connection, table);
            boolean ready = readyForAuditVersion(target, versions);
            if (finalProgress < 5 && !ready || finalProgress == 5 && !ready && !upgradedVersions(target, versions)
                    || finalProgress == 6 && !upgradedVersions(target, versions)) throw refused();
        }
        journal.verify();
        quiet(connection, id, watch.monitorId(), id);
        watch.requireHealthy();
    }

    private static String nativeTarget(TenantTableGroupProvisioner owner, String catalogSha) throws Exception {
        if (!TARGET_SHA.equals(owner.fixedSourceSha256(TenantTableDefinitionSources.AUDIT_EVENT_SCHEMA_VERSION, catalogSha))) throw refused();
        String nativeSql = owner.fixedAuditNativeShowCreate(catalogSha);
        var matcher = REFERENCE_HEADER.matcher(nativeSql);
        if (!matcher.find()) throw refused();
        String canonical = TenantTableStructure.canonicalShowCreate(nativeSql, matcher.group(1));
        var line = VERSION_LINE.matcher(canonical);
        if (!line.find() || line.find()) throw refused();
        return canonical;
    }

    private static String nativeGuard(TenantTableGroupProvisioner owner, String catalogSha) throws Exception {
        String nativeSql = owner.fixedAuditGuardNativeShowCreate(catalogSha);
        var matcher = REFERENCE_HEADER.matcher(nativeSql);
        if (!matcher.find()) throw refused();
        return TenantTableStructure.canonicalShowCreate(nativeSql, matcher.group(1));
    }

    private static String nativeVersion(TenantTableGroupProvisioner owner, String catalogSha) throws Exception {
        String nativeSql = owner.fixedSchemaVersionNativeShowCreate(catalogSha);
        var matcher = REFERENCE_HEADER.matcher(nativeSql);
        if (!matcher.find()) throw refused();
        return TenantTableStructure.canonicalShowCreate(nativeSql, matcher.group(1));
    }

    private static void requireNative(Connection connection, String table, String expected) throws Exception {
        String actual = TenantTableStructure.canonicalShowCreate(TenantFieldInstallInspector.showCreate(connection, table), table);
        if (!expected.equals(actual)) throw refused();
    }

    private static void requireGuard(Connection connection, String table, String nativeGuard, boolean seeded) throws Exception {
        requireNative(connection, table, nativeGuard);
        long expected = seeded ? 1 : 0;
        if (number(connection, "SELECT COUNT(*) FROM `" + table + "`") != expected
                || number(connection, "SELECT COUNT(*) FROM `" + table + "` WHERE guard_id=1") != expected) throw refused();
    }

    private static Shape shape(Connection connection, String table, String target) throws Exception {
        String actual = TenantTableStructure.canonicalShowCreate(TenantFieldInstallInspector.showCreate(connection, table), table);
        String targetWithout = VERSION_LINE.matcher(target).replaceFirst("");
        var actualLine = VERSION_LINE.matcher(actual);
        boolean has = actualLine.find();
        if (has && actualLine.find()) throw refused();
        if (!has) {
            if (LEGACY_NATIVE_SHA.equals(sha(actual.getBytes(StandardCharsets.UTF_8)))) return Shape.LEGACY;
            if (!targetWithout.equals(actual)) throw refused();
            return Shape.BEFORE;
        }
        if (!targetWithout.equals(VERSION_LINE.matcher(actual).replaceFirst(""))) throw refused();
        try (var query = connection.prepareStatement("SELECT COLUMN_TYPE,IS_NULLABLE,COLUMN_DEFAULT,ORDINAL_POSITION,COLUMN_COMMENT,EXTRA FROM information_schema.columns WHERE table_schema=DATABASE() AND BINARY table_name=BINARY ? AND BINARY column_name=BINARY 'event_schema_version'")) {
            query.setString(1, table);
            try (var rows = query.executeQuery()) {
                if (!rows.next() || !"int(11)".equalsIgnoreCase(rows.getString(1)) || !"NO".equals(rows.getString(2))
                        || rows.getInt(4) != 25 || !"事件模式版本：0仅表示加列前的旧事件，当前写入显式使用1".equals(rows.getString(5))
                        || !"".equals(rows.getString(6))) throw refused();
                String defaultValue = rows.getString(3);
                if (rows.next() || rows.getWarnings() != null || query.getWarnings() != null) throw refused();
                if (defaultValue == null && target.equals(actual)) return Shape.FINAL;
                if ("0".equals(defaultValue)) return Shape.TEMPORARY_DEFAULT;
                throw refused();
            }
        }
    }

    private static List<String> migrationSql() throws Exception {
        byte[] bytes = Files.readAllBytes(ROOT.resolve(TenantTableDefinitionSources.AUDIT_EVENT_SCHEMA_VERSION));
        if (!TARGET_SHA.equals(sha(bytes))) throw refused();
        String text = new String(bytes, StandardCharsets.UTF_8).lines()
            .filter(line -> !line.stripLeading().startsWith("--")).reduce("", (a, b) -> a + b + "\n");
        List<String> statements = java.util.Arrays.stream(text.split(";")) .map(String::strip).filter(s -> !s.isEmpty()).toList();
        if (statements.size() != 2 || !statements.get(0).startsWith("ALTER TABLE `${tenant_code}_audit_event`\n    ADD COLUMN event_schema_version INT NOT NULL DEFAULT 0")
                || !statements.get(1).startsWith("ALTER TABLE `${tenant_code}_audit_event`\n    MODIFY COLUMN event_schema_version INT NOT NULL")) throw refused();
        return statements;
    }

    private static List<String> sourceMigrationSql() throws Exception {
        byte[] bytes = Files.readAllBytes(ROOT.resolve(TenantTableDefinitionSources.AUDIT_IDENTITY));
        if (!SOURCE_SHA.equals(sha(bytes))) throw refused();
        String text = new String(bytes, StandardCharsets.UTF_8).lines()
            .filter(line -> !line.stripLeading().startsWith("--")).reduce("", (a, b) -> a + b + "\n");
        List<String> statements = java.util.Arrays.stream(text.split(";")).map(String::strip).filter(s -> !s.isEmpty()).toList();
        if (statements.size() != 3 || !statements.get(0).startsWith("CREATE TABLE `${tenant_code}_audit_identity_guard`")
                || !statements.get(1).startsWith("ALTER TABLE `${tenant_code}_audit_event`")
                || !statements.get(2).equals("INSERT INTO `${tenant_code}_audit_identity_guard` (guard_id) VALUES (1)")) throw refused();
        return statements;
    }

    private static void executeDdl(Connection connection, String template, String code) throws Exception {
        String sql = render(template, code);
        if (!connection.getAutoCommit()) throw refused();
        try (var statement = connection.createStatement()) {
            statement.executeUpdate(sql);
            if (statement.getWarnings() != null) throw refused();
        }
    }

    private static void guardedDdl(Connection connection, String template, String code, GuardWatch watch) throws Exception {
        stage = "DDL";
        watch.requireHealthy();
        executeDdl(connection, template, code);
        watch.requireHealthy();
    }

    private static String render(String template, String code) throws Exception {
        TenantCodeValidator.requireValid(code);
        String sql = template.replace("${tenant_code}", code.toLowerCase(Locale.ROOT));
        if (sql.contains("${")) throw refused();
        return sql;
    }

    private static Payload payload(Connection connection, String table, Origin origin) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        long count = 0;
        String columns = switch (origin) {
            case LEGACY -> LEGACY_COLUMNS;
            case SOURCE -> ORIGINAL_COLUMNS;
            case INSTALLED -> INSTALLED_COLUMNS;
        };
        int columnCount = columns.split(",").length;
        byte[] buffer = new byte[8192];
        MessageDigest columnDigest = MessageDigest.getInstance("SHA-256");
        try (var statement = connection.createStatement(ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY)) {
            statement.setFetchSize(Integer.MIN_VALUE);
            try (var rows = statement.executeQuery("SELECT " + columns + " FROM `" + table + "` ORDER BY event_id")) {
                if (rows.getMetaData().getColumnCount() != columnCount) throw refused();
                while (rows.next()) {
                    count = Math.incrementExact(count);
                    for (int i = 1; i <= columnCount; i++) {
                        try (var value = rows.getBinaryStream(i)) {
                            digest.update((byte) (value == null ? 0 : 1));
                            if (value != null) {
                                long length = 0;
                                int read;
                                while ((read = value.read(buffer)) != -1) {
                                    length = Math.addExact(length, read);
                                    columnDigest.update(buffer, 0, read);
                                }
                                digest.update(ByteBuffer.allocate(8).putLong(length).array());
                                digest.update(columnDigest.digest());
                            }
                        }
                    }
                }
                if (rows.getWarnings() != null) throw refused();
            }
            if (statement.getWarnings() != null) throw refused();
        }
        return new Payload(count, HexFormat.of().withUpperCase().formatHex(digest.digest()));
    }

    private static void requireLegacy(Connection connection, String table, Target target) throws Exception {
        if (!target.payload().equals(payload(connection, table, target.origin()))) throw refused();
        requireInheritedSchemaVersion(connection, table);
        if (target.origin() == Origin.LEGACY) requireNullSources(connection, table);
    }

    private static void requireInheritedSchemaVersion(Connection connection, String table) throws Exception {
        if (number(connection, "SELECT COUNT(*) FROM `" + table
                + "` WHERE event_schema_version IS NULL OR event_schema_version<>0") != 0) throw refused();
    }

    private static void requireNullSources(Connection connection, String table) throws Exception {
        if (number(connection, "SELECT COUNT(*) FROM `" + table + "` WHERE source_namespace IS NOT NULL OR source_event_key IS NOT NULL OR source_subevent_present IS NOT NULL OR source_subevent_key IS NOT NULL OR source_identity_hash IS NOT NULL") != 0) throw refused();
    }

    private static boolean legacyVersion(Map<String, TenantFieldInstallInspector.Version> versions) {
        var template = versions.get(TEMPLATE);
        return template != null && LEGACY_TEMPLATE_SHA.equals(template.sha256())
            && !versions.containsKey(SOURCE) && !versions.containsKey(TARGET);
    }

    private static boolean sourceVersion(Map<String, TenantFieldInstallInspector.Version> versions) {
        var source = versions.get(SOURCE); var template = versions.get(TEMPLATE);
        return source != null && SOURCE_SHA.equals(source.sha256()) && template != null
            && SOURCE_TEMPLATE_SHAS.contains(template.sha256()) && !versions.containsKey(TARGET);
    }

    private static boolean targetVersion(Map<String, TenantFieldInstallInspector.Version> versions) {
        var source = versions.get(SOURCE); var template = versions.get(TEMPLATE); var target = versions.get(TARGET);
        return source != null && SOURCE_SHA.equals(source.sha256()) && template != null
            && TARGET_TEMPLATE_SHA.equals(template.sha256()) && target != null && TARGET_SHA.equals(target.sha256());
    }

    private static boolean sourceReadyVersions(Target target, Map<String, TenantFieldInstallInspector.Version> actual) {
        if (target.origin() != Origin.LEGACY || actual.size() != target.versions().size() + 1
                || !sourceVersion(actual)) return false;
        for (var entry : target.versions().entrySet()) {
            if (!entry.getValue().equals(actual.get(entry.getKey()))) return false;
        }
        return true;
    }

    private static boolean upgradedVersions(Target target, Map<String, TenantFieldInstallInspector.Version> actual) {
        int added = target.origin() == Origin.LEGACY ? 2 : 1;
        if (!targetVersion(actual) || actual.size() != target.versions().size() + added) return false;
        var oldTemplate = target.versions().get(TEMPLATE); var nextTemplate = actual.get(TEMPLATE);
        if (oldTemplate == null || nextTemplate == null || !oldTemplate.createTime().equals(nextTemplate.createTime())) return false;
        for (var entry : target.versions().entrySet()) {
            if (!TEMPLATE.equals(entry.getKey()) && !entry.getValue().equals(actual.get(entry.getKey()))) return false;
        }
        return true;
    }

    private static boolean readyForAuditVersion(Target target, Map<String, TenantFieldInstallInspector.Version> actual) {
        return target.origin() == Origin.LEGACY ? sourceReadyVersions(target, actual) : target.versions().equals(actual);
    }

    private static void recordVersion(Connection connection, Target target, GuardWatch watch) throws Exception {
        stage = "VERSION";
        String table = prefix(target.identity()) + "schema_version";
        var old = target.versions().get(TEMPLATE);
        watch.requireHealthy();
        if (!connection.getAutoCommit()) throw refused();
        connection.setAutoCommit(false);
        boolean commitStarted = false;
        boolean transactionFinished = false;
        try {
            var before = TenantFieldInstallInspector.versions(connection, table);
            if (!readyForAuditVersion(target, before)) throw refused();
            try (var update = connection.prepareStatement(versionUpdateSql(table))) {
                update.setString(1, TARGET_TEMPLATE_SHA); update.setString(2, TEMPLATE); update.setString(3, old.sha256());
                update.setTimestamp(4, Timestamp.valueOf(java.time.LocalDateTime.parse(old.createTime())));
                if (update.executeUpdate() != 1 || update.getWarnings() != null) throw refused();
            }
            try (var insert = connection.prepareStatement(versionInsertSql(table))) {
                insert.setString(1, TARGET); insert.setString(2, TARGET_SHA);
                if (insert.executeUpdate() != 1 || insert.getWarnings() != null) throw refused();
            }
            var after = TenantFieldInstallInspector.versions(connection, table);
            if (!upgradedVersions(target, after) || !before.get(SOURCE).equals(after.get(SOURCE))) throw refused();
            watch.requireHealthy();
            commitStarted = true; connection.commit(); transactionFinished = true;
            watch.requireHealthy();
        } catch (Exception failure) {
            if (!commitStarted) { connection.rollback(); transactionFinished = true; }
            throw failure;
        } finally {
            // COMMIT 结果未知时让连接关闭，不能用 setAutoCommit(true) 意外提交。
            if (transactionFinished) connection.setAutoCommit(true);
        }
    }

    private static void recordSource(Connection connection, Target target, String nativeGuard, GuardWatch watch) throws Exception {
        stage = "VERSION";
        String prefix = prefix(target.identity()), table = prefix + "schema_version", guard = prefix + "audit_identity_guard";
        watch.requireHealthy();
        if (target.origin() != Origin.LEGACY || !connection.getAutoCommit()) throw refused();
        connection.setAutoCommit(false);
        boolean commitStarted = false;
        boolean transactionFinished = false;
        try {
            if (!target.versions().equals(TenantFieldInstallInspector.versions(connection, table))) throw refused();
            requireGuard(connection, guard, nativeGuard, false);
            try (var seed = connection.createStatement()) {
                if (seed.executeUpdate(render(sourceMigrationSql().get(2), target.identity().tenantCode())) != 1
                        || seed.getWarnings() != null) throw refused();
            }
            try (var insert = connection.prepareStatement(versionInsertSql(table))) {
                insert.setString(1, SOURCE); insert.setString(2, SOURCE_SHA);
                if (insert.executeUpdate() != 1 || insert.getWarnings() != null) throw refused();
            }
            requireGuard(connection, guard, nativeGuard, true);
            if (!sourceReadyVersions(target, TenantFieldInstallInspector.versions(connection, table))) throw refused();
            watch.requireHealthy();
            commitStarted = true; connection.commit(); transactionFinished = true;
            watch.requireHealthy();
        } catch (Exception failure) {
            if (!commitStarted) { connection.rollback(); transactionFinished = true; }
            throw failure;
        } finally {
            if (transactionFinished) connection.setAutoCommit(true);
        }
    }

    private static String versionUpdateSql(String table) {
        return "UPDATE `" + table + "` SET template_sha256=? WHERE BINARY template_code=BINARY ? AND BINARY template_sha256=BINARY ? AND create_time=?";
    }

    private static String versionInsertSql(String table) {
        return "INSERT INTO `" + table + "` (template_code,template_sha256,create_time) VALUES (?,?,CURRENT_TIMESTAMP)";
    }

    private record Database(TenantFieldInstallInspector.Database database, long connectionId) { }
    private static Database database(Connection connection) throws Exception {
        var actual = readDatabaseIdentity(connection);
        if (!"finance_test".equals(actual.database().name()) || actual.database().port() != 3306
                || !"8.0.12".equals(actual.database().version())) throw refused();
        return actual;
    }

    private static Database readDatabaseIdentity(Connection connection) throws SQLException {
        try (var statement = connection.createStatement(); var rows = statement.executeQuery(TenantFieldInstallInspector.DATABASE_SQL)) {
            if (!rows.next()) throw refused();
            var database = new TenantFieldInstallInspector.Database(rows.getString("database_name"), rows.getInt("port"),
                rows.getString("version"), rows.getString("server_uuid"), rows.getInt("lower_case_table_names"));
            long id = rows.getLong("connection_id");
            if (database.name() == null || database.port() <= 0 || database.version() == null
                    || database.serverUuid() == null || id <= 0 || rows.next()
                    || rows.getWarnings() != null || statement.getWarnings() != null) throw refused();
            return new Database(database, id);
        }
    }

    private static void quiet(Connection connection, long id, long otherId, long lockOwner) throws Exception {
        quiet(connection, id, otherId, lockOwner, ALLOW_IDLE_EMPTY_EVENT_SCHEDULER.get());
    }

    private static void quiet(Connection connection, long id, long otherId, long lockOwner,
        boolean allowIdleScheduler) throws Exception {
        if (database(connection).connectionId() != id || number(connection, "SELECT IS_USED_LOCK('" + LOCK + "')") != lockOwner
                || number(connection, TenantFieldTestBaseline.PROGRAMMABLE_SQL) != 0
                || number(connection, "SELECT COUNT(*) FROM information_schema.innodb_trx WHERE trx_mysql_thread_id<>CONNECTION_ID() AND trx_mysql_thread_id<>" + otherId) != 0) throw refused();
        try (var statement = connection.createStatement(); var rows = statement.executeQuery(TenantFieldTestBaseline.QUIET_SQL + " AND ID<>" + otherId)) {
            if (!rows.next() || !quietSessionsMatch(rows.getString(1), allowIdleScheduler) || rows.next()) throw refused();
        }
        for (int port : List.of(15173, 18080)) {
            try (var socket = new java.net.Socket()) {
                try { socket.connect(new java.net.InetSocketAddress("127.0.0.1", port), 250); }
                catch (java.net.ConnectException stopped) { continue; }
                throw refused();
            }
        }
    }

    private static boolean quietSessionsMatch(String summary, boolean allowIdleScheduler) {
        return "0:0:0".equals(summary) || allowIdleScheduler && "1:1:0".equals(summary);
    }

    private static long number(Connection connection, String sql) throws SQLException {
        try (var statement = connection.createStatement(); var rows = statement.executeQuery(sql)) {
            if (!rows.next()) throw refused();
            long value = rows.getLong(1);
            if (rows.wasNull() || rows.next() || rows.getWarnings() != null || statement.getWarnings() != null) throw refused();
            return value;
        }
    }

    private static String prefix(TenantDirectoryIdentity identity) {
        identity.requireConsistent(); return identity.tenantCode().toLowerCase(Locale.ROOT) + "_";
    }

    private record FrozenRetentionBatch(PlatformCreationArchiveMapper.Batch batch,
        List<PlatformAuditIdentityComparison.Event> events, List<Long> unresolvedEventIds) { }

    private record RetentionMaintenanceRequest(int formatVersion, String approvalId, String receiptSha256, String sourceTable,
        long ownerId, String tenantCode, Long batchId, List<Long> eventIds, AuditRetentionApproval.Action action,
        OnlineCleanupSource onlineSource, ArchiveCleanupSource archiveSource) { }

    private record OnlineCleanupSource(String requestKey, String snapshotId, Long batchRevision, String eventsSha256) { }

    private record ArchiveCleanupSource(String requestKey, String snapshotId, Long batchRevision,
        List<ArchiveCleanupObject> objects) { }

    private record ArchiveCleanupObject(Long objectId, String objectVersion, Long revision, Long deleteEpoch) { }

    private static void verifyRetentionMaintenanceRequest(Connection connection, String mode, Path planPath, String receiptSha,
        String planSha, String toolSha) throws Exception {
        byte[] bytes = Files.readAllBytes(planPath);
        if (!planSha.equals(sha(bytes))) throw refused();
        var request = JSON.readValue(bytes, RetentionMaintenanceRequest.class);
        if (request == null || request.formatVersion() != 1 || !receiptSha.equals(request.receiptSha256())
            || request.batchId() != null && request.batchId() <= 0) throw refused();
        var source = retentionSource(request.sourceTable());
        var actual = database(connection).database();
        long batchId = request.batchId() == null ? 0 : request.batchId();
        var invocation = new AuditRetentionApproval.Invocation(mode, request.approvalId(), actual.name(), actual, planSha,
            fileSha(JAR), toolSha, source, request.ownerId(), request.tenantCode(), batchId);
        AuditRetentionApproval.verifyMaintenance(invocation, request.action(), request.eventIds());
        boolean cleanOnline = request.action() == AuditRetentionApproval.Action.CLEAN_ONLINE_COPY;
        boolean cleanArchive = request.action() == AuditRetentionApproval.Action.RETIRE_ARCHIVE_COPY
            || request.action() == AuditRetentionApproval.Action.RETIRE_LAST_COPY;
        if (cleanOnline != (request.onlineSource() != null) || cleanArchive != (request.archiveSource() != null)) throw refused();
        if (!cleanOnline && !cleanArchive) {
            retentionReadPrefix(connection, source, request.ownerId(), request.tenantCode());
            return;
        }
        connection.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
        retentionReadSnapshot(connection, () -> {
            if (cleanOnline) verifyOnlineCleanupSource(connection, source, request);
            else verifyArchiveCleanupSource(connection, source, request);
            return null;
        });
    }

    private static PlatformCreationArchiveMapper.Batch readCleanupBatch(JdbcTemplate jdbc, String prefix,
        PlatformCreationArchivePrefetcher.SourceTable source, RetentionMaintenanceRequest request,
        String requestKey, String snapshotId, Long revision) throws SQLException {
        if (request.batchId() == null || requestKey == null || !requestKey.matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,127}")
            || revision == null || revision < 0) throw refused();
        byte[] snapshot = AuditRetentionApproval.decodeSnapshot(snapshotId);
        var batch = retentionBatch(jdbc, "`" + prefix + "audit_archive_batch`", request.batchId(), source, snapshot, false);
        PlatformCreationArchiveVerification.requireBatch(batch, source, request.ownerId());
        if (!request.batchId().equals(batch.batchId()) || !MessageDigest.isEqual(snapshot, batch.snapshotId())
            || !revision.equals(batch.revision())) throw refused();
        return batch;
    }

    private static void verifyOnlineCleanupSource(Connection reader, PlatformCreationArchivePrefetcher.SourceTable source,
        RetentionMaintenanceRequest request) throws Exception {
        var approved = request.onlineSource();
        if (approved.eventsSha256() == null || !approved.eventsSha256().matches("[A-F0-9]{64}")) throw refused();
        String prefix = retentionReadPrefix(reader, source, request.ownerId(), request.tenantCode());
        var jdbc = new JdbcTemplate(new SingleConnectionDataSource(reader, true));
        jdbc.setIgnoreWarnings(false);
        var batch = readCleanupBatch(jdbc, prefix, source, request, approved.requestKey(), approved.snapshotId(), approved.batchRevision());
        var frozenAt = PlatformCreationArchiveVerification.retentionSnapshotAt(batch);
        byte[] frozenFacts = PlatformCreationArchiveVerification.frozenEventsSha256(batch);
        if (frozenAt == null || frozenFacts == null) throw refused();
        var frozenIds = retentionEventIds(JSON.readTree(batch.sourceRange()).path("eventIds"));
        var allIds = new java.util.HashSet<>(frozenIds);
        if (allIds.size() != frozenIds.size() || !allIds.containsAll(request.eventIds())) throw refused();
        var online = new HashMap<Long, PlatformAuditIdentityComparison.Event>();
        for (var event : readRetentionEvents(jdbc, source, request.ownerId(), request.tenantCode(), request.eventIds())) {
            if (online.put(event.eventId(), event) != null) throw refused();
        }

        var confirmed = PlatformCreationArchiveVerification.digest();
        var ordered = PlatformCreationArchiveVerification.digest();
        var selected = PlatformCreationArchiveVerification.digest();
        Instant checkedAt = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        PlatformAuditIdentityComparison.Event previous = null;
        int ordinal = 0;
        requireRetentionIndexCount(reader, prefix, batch.batchId(), batch.recordCount());
        for (var object : readConfirmedRetentionManifest(jdbc, prefix, batch)) {
            var copy = readRetentionObject(reader, prefix, source, request.ownerId(), request.tenantCode(), object, null, true);
            for (var event : copy.events()) {
                if (ordinal >= frozenIds.size() || frozenIds.get(ordinal) != event.eventId()
                    || !PlatformCreationArchiveVerification.retentionEligible(event.occurredAtIso(), frozenAt)
                    || previous != null && !PlatformAuditIdentityComparison.isAfter(event, previous)) throw refused();
                PlatformCreationArchiveVerification.orderedParts(ordered, source, request.ownerId(), event.eventId());
                PlatformCreationArchiveVerification.pendingEventSnapshot(confirmed, event);
                var live = online.remove(event.eventId());
                if (live != null) {
                    if (!event.sameStoredReplica(live) || !PlatformCreationArchiveVerification.retentionEligible(event.occurredAtIso(), checkedAt))
                        throw refused();
                    PlatformCreationArchiveVerification.pendingEventSnapshot(selected, live);
                }
                previous = event;
                ordinal++;
            }
        }
        if (!online.isEmpty() || ordinal != frozenIds.size() || ordinal != batch.recordCount()
            || !MessageDigest.isEqual(confirmed.digest(), frozenFacts) || !MessageDigest.isEqual(ordered.digest(), batch.orderedSha256())
            || !HexFormat.of().withUpperCase().formatHex(selected.digest()).equals(approved.eventsSha256())) throw refused();
        verifyCleanupRestoreReceipt(batch);
    }

    private static void verifyArchiveCleanupSource(Connection reader, PlatformCreationArchivePrefetcher.SourceTable source,
        RetentionMaintenanceRequest request) throws Exception {
        var approved = request.archiveSource();
        if (approved.objects() == null || approved.objects().isEmpty()) throw refused();
        String prefix = retentionReadPrefix(reader, source, request.ownerId(), request.tenantCode());
        var jdbc = new JdbcTemplate(new SingleConnectionDataSource(reader, true));
        jdbc.setIgnoreWarnings(false);
        var batch = readCleanupBatch(jdbc, prefix, source, request, approved.requestKey(), approved.snapshotId(), approved.batchRevision());
        var minimumRetentionUntil = PlatformCreationArchiveVerification.minimumRetentionUntil(Instant.parse(batch.firstConfirmedAt() + "Z"));
        if (Instant.now().isBefore(minimumRetentionUntil)) throw refused();

        var manifest = readConfirmedRetentionManifest(jdbc, prefix, batch);
        var objects = new HashMap<Long, PlatformCreationArchiveMapper.ArchiveObject>();
        for (var object : manifest) {
            if (objects.put(object.objectId(), object) != null) throw refused();
        }
        requireRetentionIndexCount(reader, prefix, batch.batchId(), batch.recordCount());
        var eventIds = new java.util.HashSet<Long>();
        for (var target : approved.objects()) {
            if (target == null || target.objectId() == null) throw refused();
            var object = objects.remove(target.objectId());
            if (object == null || !object.revision().equals(target.revision()) || !object.deleteEpoch().equals(target.deleteEpoch())
                || !new String(object.objectVersion(), StandardCharsets.US_ASCII).equals(target.objectVersion())) throw refused();
            Integer pins = jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM `" + prefix + "audit_archive_pin`"
                + " WHERE object_id=? AND completed_at IS NULL AND expires_at>UTC_TIMESTAMP())", Integer.class, object.objectId());
            if (!Integer.valueOf(0).equals(pins)) throw refused();
            var copy = readRetentionObject(reader, prefix, source, request.ownerId(), request.tenantCode(), object, null, true);
            for (var event : copy.events()) {
                if (!eventIds.add(event.eventId())) throw refused();
            }
        }
        if (!request.eventIds().isEmpty() && (eventIds.size() != request.eventIds().size()
            || !eventIds.containsAll(request.eventIds()))) throw refused();
        verifyCleanupRestoreReceipt(batch);
    }

    private static void verifyCleanupRestoreReceipt(PlatformCreationArchiveMapper.Batch batch) throws Exception {
        var reference = JSON.readTree(batch.verificationReference());
        String receiptHash = reference.path("recoveryReceiptSha256").textValue();
        if (receiptHash == null || !receiptHash.matches("[A-Fa-f0-9]{64}")) throw refused();
        // 核对首次确认所用的收据原件，当前恢复副本可用性由清理写入前另行确认。
        try (var handle = AuditRetentionProtectedRecords.openRecovery(reference.path("recoveryRunId").textValue())) {
            byte[] receipt = handle.bytes();
            if (!receiptHash.equalsIgnoreCase(sha(receipt)) || AuditRetentionRecoveryReceipt.failedStage(receipt) != null) throw refused();
            handle.verifyCurrent();
        }
    }

    private record RetentionCopyLayout(long firstObjectId, int maximumEvents, int maximumBytes) { }

    private record RetentionPlan(int formatVersion, String approvalId, String receiptSha256, String sourceTable,
        long ownerId, String tenantCode, long batchId, String snapshotId, List<Long> eventIds,
        RetentionCopyLayout copyLayout, Map<String, String> structureSha256, String recoveryRunId, String platformAuditSha256) { }

    private record RetentionRestorePlan(int formatVersion, String approvalId, String receiptSha256, String sourceTable,
        long ownerId, String tenantCode, long batchId, String snapshotId, Map<String, String> structureSha256,
        AuditRetentionApproval.RestoreTarget target, String recoveryRunId, String requestKey,
        String writerGrantsSha256, String readerGrantsSha256) { }

    private record RetentionResult(String stage, int unresolvedEvents) { }

    private static RetentionResult executeRetention(Connection writer, long writerId, Connection monitor, long monitorId,
        RetentionPlan plan, Path planPath, String receiptSha, String mode, String planSha, String toolSha) throws Exception {
        boolean apply = "ApplyAuditRetention".equals(mode);
        if (plan == null || plan.formatVersion() != 1 || !receiptSha.equals(plan.receiptSha256()) || plan.copyLayout() == null
            || (apply ? plan.eventIds() == null || plan.eventIds().isEmpty() : plan.eventIds() != null)) throw refused();
        if (apply && plan.recoveryRunId() != null) throw refused();
        var layout = plan.copyLayout();
        long maximumPacket = number(writer, "SELECT @@session.max_allowed_packet");
        if (layout.firstObjectId() <= 0 || layout.maximumEvents() < 1 || layout.maximumEvents() > 1000
            || layout.maximumBytes() <= 0 || 2L * layout.maximumBytes() + 4096 > maximumPacket) throw refused();
        var source = retentionSource(plan.sourceTable());
        boolean separateAuditSink = source == PlatformCreationArchivePrefetcher.SourceTable.IDENTITY;
        if (plan.platformAuditSha256() != null && (!separateAuditSink || !plan.platformAuditSha256().matches("[A-F0-9]{64}"))
            || separateAuditSink && plan.recoveryRunId() != null && plan.platformAuditSha256() == null) throw refused();
        byte[] snapshotId = AuditRetentionApproval.decodeSnapshot(plan.snapshotId());
        var actual = database(writer).database();
        String buildSha = fileSha(JAR);
        var invocation = new AuditRetentionApproval.Invocation(mode, plan.approvalId(), actual.name(), actual, planSha,
            buildSha, toolSha, source, plan.ownerId(), plan.tenantCode(), plan.batchId());
        try (var approval = AuditRetentionApproval.open(invocation)) {
            approval.requireAction(AuditRetentionApproval.Action.VERIFY);
            if (apply) approval.requireAction(AuditRetentionApproval.Action.COPY);
            String prefix = retentionReadPrefix(writer, source, plan.ownerId(), plan.tenantCode());
            requireRetentionStructures(writer, prefix, source, plan.structureSha256());
            Path journal = retentionJournal(planPath, approval);
            writer.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
            stage = "EXECUTION";
            try (var watch = new GuardWatch(monitor, monitorId, writerId, journal)) {
                try {
                    return executeRetentionWork(writer, watch, plan, source, snapshotId, prefix, actual, buildSha, approval, apply);
                } catch (RetentionFailure failure) {
                    var original = failure.original();
                    if (failure.getSuppressed().length == 0) {
                        try (var recovery = original instanceof VerifiedRestoreFailure
                                ? AuditRetentionProtectedRecords.openRecovery(plan.recoveryRunId()) : null) {
                            recordRetentionFailure(writer, watch, plan, source, snapshotId, prefix, approval, failure, recovery);
                        } catch (Exception auditFailure) {
                            original.addSuppressed(auditFailure);
                        }
                    }
                    for (var cleanupFailure : failure.getSuppressed()) original.addSuppressed(cleanupFailure);
                    throw original;
                }
            }
        }
    }

    private static RetentionResult executeRetentionWork(Connection writer, GuardWatch watch, RetentionPlan plan,
        PlatformCreationArchivePrefetcher.SourceTable source, byte[] snapshotId, String prefix,
        TenantFieldInstallInspector.Database actual, String buildSha, AuditRetentionApproval approval, boolean apply) throws Exception {
        if (plan.recoveryRunId() != null) {
            return confirmRetention(writer, watch, plan, source, snapshotId, prefix, actual, buildSha, approval);
        }
        var layout = plan.copyLayout();
        var selected = new java.util.concurrent.atomic.AtomicReference<FrozenRetentionBatch>();
        retentionTransaction(writer, watch, apply ? AuditRetentionApproval.Action.FREEZE : AuditRetentionApproval.Action.VERIFY, null,
            () -> selected.set(apply
                ? freezeRetentionBatch(writer, source, plan.ownerId(), plan.tenantCode(), approval,
                    plan.batchId(), snapshotId, plan.eventIds(), layout)
                : resumeRetentionFreeze(writer, source, plan.ownerId(), plan.tenantCode(), approval, plan.batchId(), snapshotId, layout)));
        var frozen = selected.get();
        int unresolved = frozen.unresolvedEventIds().size();
        var authorized = frozen.batch();
        if (authorized == null) return new RetentionResult("NO_ELIGIBLE_EVENTS", unresolved);
        if (PlatformCreationArchiveVerification.confirmedBatch(authorized)) return new RetentionResult("CONFIRMED", unresolved);
        PlatformCreationArchiveVerification.VerifiedBatchCopy proof;
        if ("VERIFIED".equals(authorized.stage())) {
            proof = retentionReadSnapshot(writer, () -> {
                watch.requireHealthy();
                var stored = verifyRetentionEvidence(AuditRetentionApproval.Action.VERIFY, authorized, authorized,
                    () -> readVerifiedRetentionArchive(writer, source, plan.ownerId(), plan.tenantCode(), authorized, approval));
                watch.requireHealthy();
                return stored.proof();
            });
        } else {
            var copies = copyRetentionBatch(writer, watch, authorized, source, plan, approval, frozen.events());
            var jdbc = new JdbcTemplate(new SingleConnectionDataSource(writer, true));
            jdbc.setIgnoreWarnings(false);
            var current = retentionBatch(jdbc, "`" + prefix + "audit_archive_batch`", plan.batchId(), source, snapshotId, false);
            proof = verifyRetentionEvidence(AuditRetentionApproval.Action.VERIFY, authorized, current,
                () -> PlatformCreationArchiveVerification.verifyBatchCopy(current, source, plan.ownerId(), copies));
        }
        retentionTransaction(writer, watch, AuditRetentionApproval.Action.VERIFY, authorized,
            () -> markRetentionBatchVerified(writer, source, plan.tenantCode(), approval, authorized, proof));
        return new RetentionResult("VERIFIED", unresolved);
    }

    private static final class RetentionFailure extends Exception {
        private final AuditRetentionApproval.Action action;
        private final PlatformCreationArchiveMapper.Batch authorized;
        private final PlatformCreationArchiveMapper.Batch observed;
        private final FailureReason reason;

        private RetentionFailure(AuditRetentionApproval.Action action, PlatformCreationArchiveMapper.Batch authorized,
            PlatformCreationArchiveMapper.Batch observed, FailureReason reason, Exception failure) {
            super(failure);
            this.action = action;
            this.authorized = authorized;
            this.observed = observed;
            this.reason = reason;
        }

        private Exception original() { return (Exception) getCause(); }
    }

    private static void retentionTransaction(Connection writer, GuardWatch watch, AuditRetentionApproval.Action action,
        PlatformCreationArchiveMapper.Batch authorized, NoticeDml work) throws Exception {
        // 事务体异常只有在原写事务成功回滚并退出后，才会以此类型返回。
        noticeTransaction(writer, watch, () -> {
            try { work.apply(); }
            catch (Exception failure) { throw new RetentionFailure(action, authorized, null, FailureReason.TX_ROLLED_BACK, failure); }
        });
    }

    private static <T> T verifyRetentionEvidence(AuditRetentionApproval.Action action, PlatformCreationArchiveMapper.Batch authorized,
        PlatformCreationArchiveMapper.Batch observed, Callable<T> read) throws Exception {
        try {
            return read.call();
        } catch (VerifiedRestoreFailure verified) {
            if (action != AuditRetentionApproval.Action.CONFIRM || verified.getSuppressed().length != 0) throw verified;
            throw new RetentionFailure(action, authorized, observed, null, verified);
        } catch (AuditRetentionRecoveryReceipt.InvalidReceipt rejected) {
            if (rejected.getSuppressed().length != 0) throw rejected;
            throw new RetentionFailure(action, authorized, observed, FailureReason.RECOVERY_RECEIPT_REJECTED, rejected);
        } catch (ArchiveReadbackRejected | PlatformCreationArchiveVerification.InvalidArchiveEvidence
            | PlatformAuditIdentityComparison.InvalidArchiveEvidence rejected) {
            if (rejected.getSuppressed().length != 0) throw rejected;
            throw new RetentionFailure(action, authorized, observed, FailureReason.ARCHIVE_READBACK_REJECTED, rejected);
        }
    }

    private static final class ArchiveReadbackRejected extends SQLException {
        private ArchiveReadbackRejected() { super("TENANT_AUDIT_UPGRADE_REJECTED", "FMS01", 0); }
    }

    private static byte[] retentionBatchFingerprint(PlatformCreationArchiveMapper.Batch batch) {
        var fingerprint = PlatformCreationArchiveVerification.digest();
        PlatformCreationArchiveVerification.batchSnapshot(fingerprint, batch);
        return fingerprint.digest();
    }

    private static void recordRetentionFailure(Connection writer, GuardWatch watch, RetentionPlan plan,
        PlatformCreationArchivePrefetcher.SourceTable source, byte[] snapshotId, String prefix, AuditRetentionApproval approval,
        RetentionFailure failure, AuditRetentionProtectedRecords.RecordHandle recovery) throws Exception {
        var action = failure.action;
        var restoreFailure = failure.original() instanceof VerifiedRestoreFailure verified ? verified : null;
        watch.requireHealthy();
        approval.requireAction(action);
        if (restoreFailure != null) restoreFailure.requireCurrent(recovery);
        if (plan.eventIds() != null) approval.requireFrozenEvents(plan.eventIds());
        var jdbc = new JdbcTemplate(new SingleConnectionDataSource(writer, true));
        jdbc.setIgnoreWarnings(false);
        boolean enterprise = source == PlatformCreationArchivePrefetcher.SourceTable.TENANT_EVENT;
        var auditSource = enterprise ? source : PlatformCreationArchivePrefetcher.SourceTable.BUSINESS;
        var expected = restoreFailure == null
            ? AuditRetentionConfirmationAudit.prepareFailure(source, plan.tenantCode(), approval, plan.ownerId(),
                plan.batchId(), plan.snapshotId(), action, failure.reason, Instant.now().truncatedTo(ChronoUnit.SECONDS))
            : AuditRetentionConfirmationAudit.prepareRestoreFailure(source, plan.tenantCode(), approval, plan.ownerId(),
                plan.batchId(), plan.snapshotId(), restoreFailure);
        var evidence = retentionReadSnapshot(writer, () -> {
            var stored = locateArchivedFailure(jdbc, prefix, auditSource, plan.ownerId(), expected, false);
            if (stored != null) {
                var event = readStoredRetentionEvent(writer, jdbc, prefix, auditSource, plan.tenantCode(), stored);
                expected.requireArchived(event);
                return new RetentionFailureReplay(event, stored.snapshot(), null);
            }
            var name = enterprise && AuditRetentionConfirmationAudit.needsArchivedTenantName(writer, prefix, plan.ownerId(), plan.tenantCode())
                ? readRetiredTenantName(writer, jdbc, prefix, plan.ownerId(), plan.tenantCode()) : null;
            return new RetentionFailureReplay(null, null, name);
        });
        if (source == PlatformCreationArchivePrefetcher.SourceTable.IDENTITY) {
            String auditTable = "platform_business_audit_event";
            if (!new TenantFieldInstallInspector.Table("BASE TABLE", "InnoDB").equals(
                    TenantFieldInstallInspector.inventory(writer).get(auditTable))) throw refused();
            if (plan.platformAuditSha256() != null) requireRetentionTable(writer, auditTable, plan.platformAuditSha256());
        }
        noticeTransaction(writer, watch, () -> {
            requireRetentionWriteConnection(writer, approval);
            if (enterprise) lockRetentionOwner(writer, plan.ownerId(), plan.tenantCode());
            if (!prefix.equals(retentionReadPrefix(writer, source, plan.ownerId(), plan.tenantCode()))
                || number(writer, "SELECT guard_id FROM `" + prefix + "audit_identity_guard` FOR UPDATE NOWAIT") != 1) throw refused();
            var current = lockRetentionBatch(jdbc, "`" + prefix + "audit_archive_batch`", plan.batchId(), source, snapshotId);
            if (current == null) {
                if (action != AuditRetentionApproval.Action.FREEZE) throw refused();
            } else {
                PlatformCreationArchiveVerification.requirePendingBatch(current, source, plan.ownerId());
                if (current.batchId() != plan.batchId() || !MessageDigest.isEqual(current.snapshotId(), snapshotId)) throw refused();
                var authorized = failure.authorized;
                if (authorized != null && (!authorized.attempt().equals(current.attempt()) || !authorized.fence().equals(current.fence())
                    || !authorized.rangeDigest().equals(current.rangeDigest()))) throw refused();
                if (failure.observed != null && !MessageDigest.isEqual(retentionBatchFingerprint(failure.observed),
                    retentionBatchFingerprint(current))) throw refused();
                if (restoreFailure != null) restoreFailure.requireCurrent(current);
                if (plan.eventIds() == null) approval.requireResumeBatch(authorized == null ? current : authorized, plan.tenantCode());
                var range = JSON.readTree(current.sourceRange());
                if (action == AuditRetentionApproval.Action.FREEZE
                    && (!approval.approvalId().equals(range.path("approvalId").textValue())
                        || !approval.approvalSha256().equals(range.path("approvalSha256").textValue()))) throw refused();
                approval.requireFrozenEvents(retentionEventIds(range.path("eventIds")));
            }
            var stored = locateArchivedFailure(jdbc, prefix, auditSource, plan.ownerId(), expected, true);
            if (evidence.event() == null ? stored != null : stored == null
                || !MessageDigest.isEqual(evidence.archiveSnapshot(), stored.snapshot())) throw refused();
            String name = null;
            var archivedName = evidence.archivedName();
            if (archivedName != null) {
                var deletion = locateRetiredDeletion(jdbc, prefix, plan.ownerId(), true);
                if (!MessageDigest.isEqual(archivedName.archiveSnapshot(), deletion.snapshot())) throw refused();
                name = archivedName.name();
            }
            approval.requireAction(action);
            if (restoreFailure != null) restoreFailure.requireCurrent(recovery);
            AuditRetentionConfirmationAudit.appendFailure(writer, prefix, approval, expected, name, evidence.event());
            approval.requireAction(action);
            if (restoreFailure != null) restoreFailure.requireCurrent(recovery);
        });
    }

    private record RetentionFailureReplay(PlatformAuditIdentityComparison.Event event, byte[] archiveSnapshot,
        RetiredTenantName archivedName) { }

    private record RetentionConfirmation(PlatformCreationArchiveMapper.Batch batch,
        PlatformCreationArchiveVerification.VerifiedBatchCopy proof, AuditRetentionRecoveryReceipt.Verified receipt,
        RetiredTenantName retiredName) { }

    private static RetentionResult confirmRetention(Connection writer, GuardWatch watch, RetentionPlan plan,
        PlatformCreationArchivePrefetcher.SourceTable source, byte[] snapshotId, String prefix,
        TenantFieldInstallInspector.Database actual, String buildSha, AuditRetentionApproval approval) throws Exception {
        approval.requireAction(AuditRetentionApproval.Action.CONFIRM);
        if (source == PlatformCreationArchivePrefetcher.SourceTable.IDENTITY)
            requireRetentionTable(writer, "platform_business_audit_event", plan.platformAuditSha256());
        String table = "`" + prefix + "audit_archive_batch`";
        var jdbc = new JdbcTemplate(new SingleConnectionDataSource(writer, true));
        jdbc.setIgnoreWarnings(false);
        try (var handle = AuditRetentionProtectedRecords.openRecovery(plan.recoveryRunId())) {
            var confirmation = retentionReadSnapshot(writer, () -> {
                watch.requireHealthy();
                var batch = retentionBatch(jdbc, table, plan.batchId(), source, snapshotId, false);
                if (batch == null) throw refused();
                if (PlatformCreationArchiveVerification.confirmedBatch(batch)) return new RetentionConfirmation(batch, null, null, null);
                var action = AuditRetentionApproval.Action.CONFIRM;
                var stored = verifyRetentionEvidence(action, batch, batch,
                    () -> readVerifiedRetentionArchive(writer, source, plan.ownerId(), plan.tenantCode(), batch, approval));
                var receipt = verifyRetentionEvidence(action, batch, stored.batch(),
                    () -> AuditRetentionRecoveryReceipt.verifyPublished(plan.recoveryRunId(), handle,
                        retentionEndpoint(actual, buildSha, retentionStructureSha(plan.structureSha256())),
                        stored.batch(), source, plan.ownerId(), stored.objects()));
                var retiredName = source == PlatformCreationArchivePrefetcher.SourceTable.TENANT_EVENT
                    && AuditRetentionConfirmationAudit.needsArchivedTenantName(writer, prefix, plan.ownerId(), plan.tenantCode())
                    ? readRetiredTenantName(writer, jdbc, prefix, plan.ownerId(), plan.tenantCode()) : null;
                watch.requireHealthy();
                return new RetentionConfirmation(stored.batch(), stored.proof(), receipt, retiredName);
            });
            var range = JSON.readTree(confirmation.batch().sourceRange());
            if (!"SYSTEM_TASK".equals(range.path("executorKind").textValue())
                || !plan.copyLayout().equals(JSON.treeToValue(range.path("copyLayout"), RetentionCopyLayout.class))) throw refused();
            int unresolved = retentionEventIds(range.path("unresolvedEventIds")).size();
            if (confirmation.receipt() == null) {
                requireOriginalRetentionConfirmation(confirmation.batch(), plan, source, approval, handle);
                watch.requireHealthy();
                return new RetentionResult("CONFIRMED", unresolved);
            }

            retentionTransaction(writer, watch, AuditRetentionApproval.Action.CONFIRM, confirmation.batch(), () -> {
                requireRetentionWriteConnection(writer, approval);
                if (source == PlatformCreationArchivePrefetcher.SourceTable.TENANT_EVENT)
                    lockRetentionOwner(writer, plan.ownerId(), plan.tenantCode());
                if (!prefix.equals(retentionReadPrefix(writer, source, plan.ownerId(), plan.tenantCode()))
                    || number(writer, "SELECT guard_id FROM `" + prefix + "audit_identity_guard` FOR UPDATE NOWAIT") != 1) throw refused();
                var current = lockRetentionBatch(jdbc, table, plan.batchId(), source, snapshotId);
                if (PlatformCreationArchiveVerification.confirmedBatch(current)) {
                    requireOriginalRetentionConfirmation(current, plan, source, approval, handle);
                    return;
                }
                approval.requireResumeBatch(current, plan.tenantCode());
                confirmation.receipt().requireCurrent(current);
                requireSameRetentionManifest(writer, prefix, source, confirmation.proof());
                String retiredName = null;
                if (confirmation.retiredName() != null) {
                    var deletion = locateRetiredDeletion(jdbc, prefix, plan.ownerId(), true);
                    if (!MessageDigest.isEqual(confirmation.retiredName().archiveSnapshot(), deletion.snapshot())) throw refused();
                    retiredName = confirmation.retiredName().name();
                }
                handle.verifyCurrent();
                approval.requireAction(AuditRetentionApproval.Action.CONFIRM);
                var now = Instant.now();
                if (now.isBefore(confirmation.receipt().completedAt())) throw refused();
                var confirmedAt = now.truncatedTo(ChronoUnit.SECONDS);
                String minimumRetentionUntil = PlatformCreationArchiveVerification.minimumRetentionUntil(confirmedAt).toString();
                long nextRevision = Math.incrementExact(current.revision());
                String reference = retentionConfirmationReference(current, approval, confirmation.receipt(), nextRevision, minimumRetentionUntil);
                int publishedObjects = jdbc.update("UPDATE `" + prefix + "audit_archive_object`"
                    + " SET status='CONFIRMED', revision=revision+1, accepting_pins=1 WHERE batch_id=?"
                    + " AND status='COPYING' AND revision=0 AND delete_epoch=0 AND accepting_pins=0", current.batchId());
                if (publishedObjects != confirmation.proof().objectCount()) throw refused();
                int changed = jdbc.update("UPDATE " + table + " SET stage='CONFIRMED',first_confirmed_at=?,"
                    + "verification_reference=CAST(? AS JSON),revision=? WHERE batch_id=? AND stage='VERIFIED'"
                    + " AND attempt=? AND fence=? AND revision=? AND first_confirmed_at IS NULL AND verification_reference IS NULL",
                    confirmedAt.toString().substring(0, 19).replace('T', ' '), reference, nextRevision, current.batchId(),
                    current.attempt(), current.fence(), current.revision());
                if (changed != 1) throw refused();
                var written = lockRetentionBatch(jdbc, table, plan.batchId(), source, snapshotId);
                PlatformCreationArchiveVerification.requireBatch(written, source, plan.ownerId());
                if (!"CONFIRMED".equals(written.stage()) || !Long.valueOf(nextRevision).equals(written.revision())
                    || !confirmedAt.toString().equals(written.firstConfirmedAt() + "Z")
                    || !JSON.readTree(reference).equals(JSON.readTree(written.verificationReference()))) throw refused();

                String before = JSON.createObjectNode().put("stage", current.stage()).put("revision", current.revision().toString()).toString();
                String after = JSON.createObjectNode().put("stage", written.stage()).put("revision", Long.toString(nextRevision))
                    .put("sourceDomain", current.sourceDomain()).put("sourceTable", current.sourceTable())
                    .put("ownerId", current.ownerId().toString()).put("batchId", current.batchId().toString())
                    .put("firstConfirmedAt", confirmedAt.toString()).put("minimumRetentionUntil", minimumRetentionUntil)
                    .put("operatorId", approval.operatorId()).put("executorKind", "SYSTEM_TASK")
                    .put("recoveryRunId", confirmation.receipt().runId()).toString();
                AuditRetentionConfirmationAudit.appendRestoreSuccess(writer, source, prefix, plan.tenantCode(), approval,
                    current, confirmation.receipt(), retiredName);
                AuditRetentionConfirmationAudit.append(writer, source, prefix, plan.tenantCode(), approval, current, before, after,
                    confirmedAt, retiredName);
                handle.verifyCurrent();
                approval.requireAction(AuditRetentionApproval.Action.CONFIRM);
            });
            return new RetentionResult("CONFIRMED", unresolved);
        }
    }

    private record RetiredTenantName(String name, byte[] archiveSnapshot) { }

    private record RetentionEventPosition(long batchId, byte[] snapshotId, long objectId, long eventId) { }

    private record StoredRetentionEvent(PlatformCreationArchiveMapper.Batch batch, PlatformCreationArchiveMapper.ArchiveObject object,
        PlatformCreationArchiveMapper.IndexRow index) {
        byte[] snapshot() {
            var digest = PlatformCreationArchiveVerification.digest();
            PlatformCreationArchiveVerification.batchSnapshot(digest, batch);
            PlatformCreationArchiveVerification.objectSnapshot(digest, object);
            PlatformCreationArchiveVerification.indexSnapshot(digest, index);
            return digest.digest();
        }
    }

    private static RetiredTenantName readRetiredTenantName(Connection reader, JdbcTemplate jdbc, String prefix, long ownerId,
        String tenantCode) throws Exception {
        var deletion = locateRetiredDeletion(jdbc, prefix, ownerId, false);
        var event = readStoredRetentionEvent(reader, jdbc, prefix, PlatformCreationArchivePrefetcher.SourceTable.TENANT_EVENT,
            tenantCode, deletion);
        return new RetiredTenantName(AuditRetentionConfirmationAudit.archivedTenantName(event, ownerId, tenantCode), deletion.snapshot());
    }

    private static PlatformAuditIdentityComparison.Event readStoredRetentionEvent(Connection reader, JdbcTemplate jdbc, String prefix,
        PlatformCreationArchivePrefetcher.SourceTable source, String tenantCode, StoredRetentionEvent stored) throws Exception {
        requireRetentionReadConnection(reader);
        var batch = stored.batch();
        var manifest = readConfirmedRetentionManifest(jdbc, prefix, batch);
        if (manifest.stream().noneMatch(object -> object.objectId().equals(stored.object().objectId()))) throw refused();

        var eventIds = JSON.readTree(batch.sourceRange()).path("eventIds");
        if (Collections.frequency(retentionEventIds(eventIds), stored.index().eventId()) != 1) throw refused();
        PlatformAuditIdentityComparison.Event event;
        try (var statement = reader.prepareStatement("SELECT object_payload FROM `" + prefix
                + "audit_archive_object` WHERE object_id=? AND batch_id=?", ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY)) {
            statement.setLong(1, stored.object().objectId());
            statement.setLong(2, batch.batchId());
            statement.setFetchSize(Integer.MIN_VALUE);
            try (var rows = statement.executeQuery()) {
                if (!rows.next()) throw refused();
                try (var body = rows.getBinaryStream(1)) {
                    if (body == null) throw refused();
                    event = PlatformCreationArchiveVerification.readCandidate(batch, stored.object(), stored.index(), source, tenantCode, body);
                }
                if (rows.next() || rows.getWarnings() != null || statement.getWarnings() != null) throw refused();
            }
        }
        return event;
    }

    private static List<PlatformCreationArchiveMapper.ArchiveObject> readConfirmedRetentionManifest(JdbcTemplate jdbc,
        String prefix, PlatformCreationArchiveMapper.Batch batch) throws SQLException {
        var manifest = jdbc.query("SELECT " + RETENTION_OBJECT_COLUMNS + " FROM `" + prefix
            + "audit_archive_object` WHERE batch_id=? ORDER BY batch_object_ordinal LIMIT ?",
            (row, ordinal) -> retentionObjectMetadata(row), batch.batchId(), Math.incrementExact(batch.objectCount()));
        var digest = PlatformCreationArchiveVerification.digest();
        long bytes = 0;
        long records = 0;
        for (int ordinal = 0; ordinal < manifest.size(); ordinal++) {
            var object = manifest.get(ordinal);
            PlatformCreationArchiveVerification.requireReadableObject(object);
            if (object.batchObjectOrdinal() != ordinal) throw refused();
            PlatformCreationArchiveVerification.objectParts(digest, object);
            bytes = Math.addExact(bytes, object.objectSize());
            records = Math.addExact(records, object.recordCount());
        }
        if (manifest.size() != batch.objectCount() || bytes != batch.byteCount() || records != batch.recordCount()
            || !MessageDigest.isEqual(digest.digest(), batch.objectsSha256())) throw refused();
        return manifest;
    }

    private static StoredRetentionEvent locateRetiredDeletion(JdbcTemplate jdbc, String prefix, long ownerId, boolean lock) throws Exception {
        var source = PlatformCreationArchivePrefetcher.SourceTable.TENANT_EVENT;
        String batches = "`" + prefix + "audit_archive_batch`";
        String indices = "`" + prefix + "audit_archive_index`";
        String locking = lock ? " FOR UPDATE NOWAIT" : "";
        var positions = jdbc.query("SELECT i.batch_id,b.snapshot_id,i.object_id,i.event_id FROM " + indices + " i JOIN " + batches
            + " b ON b.batch_id=i.batch_id WHERE i.source_domain=? AND i.owner_id=? AND i.source_table=?"
            + " AND (i.action_type='TENANT_DELETE' OR (i.source_namespace=? AND BINARY i.action_type<>'TENANT_DATA_RESET'))"
            + " AND b.first_confirmed_at IS NOT NULL LIMIT 2" + locking,
            (row, ordinal) -> new RetentionEventPosition(row.getLong(1), row.getBytes(2), row.getLong(3), row.getLong(4)),
            source.auditDomain(), ownerId, source.code(), AuditRetentionConfirmationAudit.deletionNamespace());
        if (positions.size() != 1) throw refused();
        return loadStoredRetentionEvent(jdbc, prefix, source, ownerId, positions.getFirst(), lock);
    }

    private static StoredRetentionEvent locateArchivedFailure(JdbcTemplate jdbc, String prefix,
        PlatformCreationArchivePrefetcher.SourceTable source, long ownerId, AuditRetentionConfirmationAudit.FailureAudit expected,
        boolean lock) throws Exception {
        String batches = "`" + prefix + "audit_archive_batch`";
        String indices = "`" + prefix + "audit_archive_index`";
        var positions = jdbc.query("SELECT i.batch_id,b.snapshot_id,i.object_id,i.event_id,i.source_table,"
            + "b.first_confirmed_at IS NOT NULL FROM " + indices + " i LEFT JOIN " + batches + " b ON b.batch_id=i.batch_id"
            + " WHERE i.source_domain=? AND i.owner_id=? AND i.source_identity_hash=? AND i.source_namespace=? AND i.source_event_key=? LIMIT 2",
            (row, ordinal) -> {
                byte[] snapshotId = row.getBytes(2);
                if (snapshotId == null || !source.code().equals(row.getString(5))) throw refused();
                return row.getBoolean(6) ? new RetentionEventPosition(row.getLong(1), snapshotId, row.getLong(3), row.getLong(4)) : null;
            }, source.auditDomain(), ownerId, expected.hash(), expected.namespace(), expected.key());
        if (positions.size() > 1) throw refused();
        // 未确认的索引只阻止再次追加，不作为历史事件的回读依据。
        if (positions.isEmpty() || positions.getFirst() == null) return null;
        return loadStoredRetentionEvent(jdbc, prefix, source, ownerId, positions.getFirst(), lock);
    }

    private static StoredRetentionEvent loadStoredRetentionEvent(JdbcTemplate jdbc, String prefix,
        PlatformCreationArchivePrefetcher.SourceTable source, long ownerId, RetentionEventPosition position, boolean lock) throws Exception {
        String batches = "`" + prefix + "audit_archive_batch`";
        String indices = "`" + prefix + "audit_archive_index`";
        String locking = lock ? " FOR UPDATE NOWAIT" : "";
        var batch = retentionBatch(jdbc, batches, position.batchId(), source, position.snapshotId(), lock);
        PlatformCreationArchiveVerification.requireBatch(batch, source, ownerId);
        if (batch.batchId() != position.batchId() || !MessageDigest.isEqual(batch.snapshotId(), position.snapshotId())) throw refused();
        var objects = jdbc.query("SELECT " + RETENTION_OBJECT_COLUMNS + ",OCTET_LENGTH(object_payload) payload_bytes FROM `" + prefix
            + "audit_archive_object` WHERE object_id=? AND batch_id=?" + locking, (row, ordinal) -> {
                var object = retentionObjectMetadata(row);
                if (row.getLong("payload_bytes") != object.objectSize() || row.wasNull()) throw refused();
                return object;
            }, position.objectId(), batch.batchId());
        if (objects.size() != 1) throw refused();
        var object = objects.getFirst();
        PlatformCreationArchiveVerification.requireReadableObject(object);
        var rows = jdbc.query("SELECT source_domain,owner_id,source_table,event_id,batch_id,object_id,object_version,"
            + "object_ordinal,occurred_at_iso,module_code,action_type,operator_user_id,source_namespace,source_event_key,"
            + "source_subevent_present,source_subevent_key,source_identity_hash,revision,1 in_range,1 matches_online,"
            + "? batch_object_ordinal FROM " + indices + " WHERE source_domain=? AND owner_id=? AND source_table=? AND event_id=?"
            + " AND batch_id=? AND object_id=?" + locking,
            DataClassRowMapper.newInstance(PlatformCreationArchiveMapper.IndexRow.class), object.batchObjectOrdinal(),
            source.auditDomain(), ownerId, source.code(), position.eventId(), batch.batchId(), object.objectId());
        if (rows.size() != 1 || rows.getFirst().revision() < 0) throw refused();
        return new StoredRetentionEvent(batch, object, rows.getFirst());
    }

    private static String retentionConfirmationReference(PlatformCreationArchiveMapper.Batch batch, AuditRetentionApproval approval,
        AuditRetentionRecoveryReceipt.Verified receipt, long confirmedRevision, String minimumRetentionUntil) {
        var base64 = java.util.Base64.getEncoder();
        return JSON.createObjectNode().put("formatVersion", 1)
            .put("sourceDomain", batch.sourceDomain()).put("ownerId", batch.ownerId().toString())
            .put("sourceTable", batch.sourceTable()).put("batchId", batch.batchId().toString())
            .put("snapshotId", base64.encodeToString(batch.snapshotId())).put("orderedSha256", base64.encodeToString(batch.orderedSha256()))
            .put("objectsSha256", base64.encodeToString(batch.objectsSha256())).put("recordCount", batch.recordCount().toString())
            .put("objectCount", batch.objectCount().toString()).put("byteCount", batch.byteCount().toString())
            .put("confirmedRevision", Long.toString(confirmedRevision)).put("evidenceReference", "recovery/" + receipt.runId() + "/receipt.json")
            .put("approvalId", approval.approvalId()).put("approvalSha256", approval.approvalSha256()).put("attempt", batch.attempt())
            .put("fence", batch.fence().toString()).put("verifiedRevision", batch.revision().toString())
            .put("recoveryRunId", receipt.runId()).put("recoveryReceiptSha256", receipt.receiptSha256())
            .put("recoveryEvidenceSha256", receipt.evidenceSha256()).put("minimumRetentionUntil", minimumRetentionUntil).toString();
    }

    private static void requireOriginalRetentionConfirmation(PlatformCreationArchiveMapper.Batch batch, RetentionPlan plan,
        PlatformCreationArchivePrefetcher.SourceTable source, AuditRetentionApproval approval,
        AuditRetentionProtectedRecords.RecordHandle handle) throws Exception {
        PlatformCreationArchiveVerification.requireBatch(batch, source, plan.ownerId());
        var reference = JSON.readTree(batch.verificationReference());
        if (!reference.path("formatVersion").isIntegralNumber() || reference.path("formatVersion").intValue() != 1
            || !approval.approvalId().equals(reference.path("approvalId").textValue())
            || !approval.approvalSha256().equals(reference.path("approvalSha256").textValue())
            || !plan.recoveryRunId().equals(reference.path("recoveryRunId").textValue())
            || !sha(handle.bytes()).equals(reference.path("recoveryReceiptSha256").textValue())
            || !reference.path("attempt").isIntegralNumber() || !reference.path("attempt").canConvertToInt()) throw refused();
        long confirmedFence = Long.parseLong(reference.path("fence").textValue());
        long verifiedRevision = Long.parseLong(reference.path("verifiedRevision").textValue());
        long confirmedRevision = Long.parseLong(reference.path("confirmedRevision").textValue());
        if (confirmedFence > batch.fence() || Math.incrementExact(verifiedRevision) != confirmedRevision) throw refused();
        approval.requireBatch(batch.batchId(), batch.sourceDomain(), batch.ownerId(), batch.sourceTable(), plan.tenantCode(),
            batch.snapshotId(), reference.path("attempt").intValue(), confirmedFence, verifiedRevision, batch.recordCount(), batch.sourceRange());
        handle.verifyCurrent();
        approval.requireAction(AuditRetentionApproval.Action.CONFIRM);
    }

    private static PlatformCreationArchivePrefetcher.SourceTable retentionSource(String code) throws SQLException {
        return switch (code) {
            case "PLATFORM_BUSINESS" -> PlatformCreationArchivePrefetcher.SourceTable.BUSINESS;
            case "PLATFORM_IDENTITY" -> PlatformCreationArchivePrefetcher.SourceTable.IDENTITY;
            case "TENANT_EVENT" -> PlatformCreationArchivePrefetcher.SourceTable.TENANT_EVENT;
            case null, default -> throw refused();
        };
    }

    private static Path retentionJournal(Path planPath, AuditRetentionApproval approval) throws Exception {
        Path journal = planPath.resolveSibling("audit-retention-" + approval.approvalSha256().toLowerCase(Locale.ROOT));
        if (!Files.exists(journal)) Files.createDirectory(journal);
        if (!Files.isDirectory(journal) || !journal.toRealPath().equals(journal)
            || Files.exists(journal.resolve("unsafe-window.json"))) throw refused();
        return journal;
    }

    private static final String RETENTION_WRITER_PASSWORD = "FMS_AUDIT_RETENTION_RESTORE_WRITER_PASSWORD";
    private static final String RETENTION_READER_PASSWORD = "FMS_AUDIT_RETENTION_RESTORE_READER_PASSWORD";

    private record RetentionRestoreResult(byte[] receipt, Exception failure) { }

    private static RetentionResult executeRetentionRestore(Connection primary, long writerId, Connection monitor, long monitorId,
        RetentionRestorePlan plan, Path planPath, String receiptSha, String planSha, String toolSha) throws Exception {
        if (plan == null || plan.formatVersion() != 1 || !receiptSha.equals(plan.receiptSha256())
            || plan.requestKey() == null || !plan.requestKey().matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,127}")
            || plan.writerGrantsSha256() == null || !plan.writerGrantsSha256().matches("[A-F0-9]{64}")
            || plan.readerGrantsSha256() == null || !plan.readerGrantsSha256().matches("[A-F0-9]{64}")) throw refused();
        var source = retentionSource(plan.sourceTable());
        var snapshotId = AuditRetentionApproval.decodeSnapshot(plan.snapshotId());
        var primaryIdentity = database(primary).database();
        String buildSha = fileSha(JAR);
        var invocation = new AuditRetentionApproval.Invocation("RestoreAuditRetention", plan.approvalId(), primaryIdentity.name(),
            primaryIdentity, planSha, buildSha, toolSha, source, plan.ownerId(), plan.tenantCode(), plan.batchId(), plan.target());
        try (var approval = AuditRetentionApproval.open(invocation);
             var publication = AuditRetentionProtectedRecords.openRecoveryPublisher(plan.recoveryRunId())) {
            approval.requireAction(AuditRetentionApproval.Action.RESTORE);
            publication.verifyCurrent();
            String publisherSid = publication.publisherSid();
            byte[] existingReceipt = publication.existingReceipt();
            Path journal = retentionJournal(planPath, approval);
            primary.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
            stage = "EXECUTION";
            RetentionRestoreResult result;
            try (var watch = new GuardWatch(monitor, monitorId, writerId, journal)) {
                result = retentionReadSnapshot(primary, () -> recoverRetentionBatch(primary, watch, plan, source, snapshotId,
                    primaryIdentity, buildSha, approval, publication, existingReceipt));
            }
            approval.requireAction(AuditRetentionApproval.Action.RESTORE);
            if (existingReceipt != null) {
                publication.verifyCurrent();
            } else {
                try {
                    publication.publish(result.receipt());
                } catch (IllegalStateException publishFailure) {
                    try (var reopened = AuditRetentionProtectedRecords.openRecoveryPublisher(plan.recoveryRunId())) {
                        byte[] published = reopened.existingReceipt();
                        if (!publisherSid.equals(reopened.publisherSid()) || published == null
                            || !MessageDigest.isEqual(result.receipt(), published)) throw refused();
                        reopened.verifyCurrent();
                        approval.requireAction(AuditRetentionApproval.Action.RESTORE);
                    } catch (RuntimeException readFailure) {
                        publishFailure.addSuppressed(readFailure);
                        throw publishFailure;
                    }
                }
            }
            if (result.failure() != null) {
                stage = "RESTORE_FAILED";
                throw result.failure();
            }
            return new RetentionResult("RESTORED", 0);
        }
    }

    private static RetentionRestoreResult recoverRetentionBatch(Connection primary, GuardWatch watch, RetentionRestorePlan plan,
        PlatformCreationArchivePrefetcher.SourceTable source, byte[] snapshotId,
        TenantFieldInstallInspector.Database primaryIdentity, String buildSha, AuditRetentionApproval approval,
        AuditRetentionProtectedRecords.RecoveryPublication publication, byte[] existingReceipt) throws Exception {
        var times = existingReceipt == null ? null : AuditRetentionRecoveryReceipt.executionTimes(existingReceipt);
        Instant startedAt = times == null ? Instant.now() : times.startedAt();
        watch.requireHealthy();
        String prefix = retentionReadPrefix(primary, source, plan.ownerId(), plan.tenantCode());
        requireRetentionStructures(primary, prefix, source, plan.structureSha256());
        var jdbc = new JdbcTemplate(new SingleConnectionDataSource(primary, true));
        jdbc.setIgnoreWarnings(false);
        var batch = retentionBatch(jdbc, "`" + prefix + "audit_archive_batch`", plan.batchId(), source, snapshotId, false);
        if (batch == null || !Long.valueOf(plan.batchId()).equals(batch.batchId())
            || !MessageDigest.isEqual(snapshotId, batch.snapshotId())) throw refused();
        approval.requireResumeBatch(batch, plan.tenantCode());
        var original = readVerifiedRetentionArchive(primary, source, plan.ownerId(), plan.tenantCode(), batch, approval);

        var recordedFailure = existingReceipt == null ? null : AuditRetentionRecoveryReceipt.failedStage(existingReceipt);
        if (recordedFailure != null) {
            var run = completedRetentionRun(plan, approval, publication.publisherSid(), primaryIdentity, buildSha, original,
                null, times.startedAt(), times.completedAt(), recordedFailure);
            AuditRetentionRecoveryReceipt.verifyFailed(existingReceipt, sha(existingReceipt), publication.publisherSid(), run,
                recordedFailure, original.batch(), source, plan.ownerId(), original.objects());
            watch.requireHealthy();
            return new RetentionRestoreResult(existingReceipt, refused());
        }

        var permitted = approval.restoreTarget();
        try (var targetWriter = existingReceipt == null
                ? connectRetentionTarget(permitted.jdbcUrl(), permitted.writerAccount(), RETENTION_WRITER_PASSWORD) : null;
             var targetReader = connectRetentionTarget(permitted.jdbcUrl(), permitted.readerAccount(), RETENTION_READER_PASSWORD)) {
            var readIdentity = requireRetentionRestoreIdentity(targetReader, permitted, primaryIdentity);
            if (!targetReader.getAutoCommit() || targetReader.isReadOnly()) throw refused();
            if (targetWriter != null) {
                var writeIdentity = requireRetentionRestoreIdentity(targetWriter, permitted, primaryIdentity);
                if (writeIdentity.connectionId() == readIdentity.connectionId() || !targetWriter.getAutoCommit()
                    || targetWriter.isReadOnly()) throw refused();
                verifyRetentionTargetSession(targetWriter, permitted.writerAccount(), plan.writerGrantsSha256());
                verifyRetentionTargetSession(targetReader, permitted.readerAccount(), plan.readerGrantsSha256());
                if (number(targetWriter, "SELECT GET_LOCK('" + RETENTION_RESTORE_LOCK + "',0)") != 1) throw refused();
                String targetPrefix = retentionReadPrefix(targetWriter, source, plan.ownerId(), plan.tenantCode());
                requireRetentionStructures(targetWriter, targetPrefix, source, plan.structureSha256());
                publication.verifyCurrent();
                watch.requireHealthy();
                try {
                    commitRetentionRestore(primary, targetWriter, watch, source, plan, approval, original);
                } catch (RestoreTargetRolledBack rolledBack) {
                    return failedRetentionRestore(plan, source, watch, approval, publication, primaryIdentity, buildSha, original,
                        startedAt, FailureStage.TARGET_TX_ROLLED_BACK, (Exception) rolledBack.getCause());
                }
            }

            targetReader.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
            VerifiedRetentionArchive restored;
            try {
                restored = retentionReadSnapshot(targetReader, () -> {
                    verifyRetentionTargetSession(targetReader, permitted.readerAccount(), plan.readerGrantsSha256());
                    return readRestoredRetentionArchive(targetReader, source, plan.ownerId(), plan.tenantCode(),
                        approval, plan.structureSha256(), original);
                });
            } catch (ArchiveReadbackRejected | PlatformCreationArchiveVerification.InvalidArchiveEvidence
                | PlatformAuditIdentityComparison.InvalidArchiveEvidence rejected) {
                if (existingReceipt != null || rejected.getSuppressed().length != 0) throw rejected;
                return failedRetentionRestore(plan, source, watch, approval, publication, primaryIdentity, buildSha, original,
                    startedAt, FailureStage.TARGET_READBACK_REJECTED, rejected);
            }
            watch.requireHealthy();
            publication.verifyCurrent();
            var run = completedRetentionRun(plan, approval, publication.publisherSid(), primaryIdentity, buildSha, original,
                restored, startedAt, times == null ? Instant.now() : times.completedAt(), null);
            if (existingReceipt != null) {
                AuditRetentionRecoveryReceipt.verify(existingReceipt, sha(existingReceipt), publication.publisherSid(), run,
                    original.batch(), restored.batch(), source, plan.ownerId(), original.objects(), restored.objects());
                return new RetentionRestoreResult(existingReceipt, null);
            }
            byte[] receipt = AuditRetentionRecoveryReceipt.encodeSuccessful(publication.publisherSid(), run, original.batch(),
                restored.batch(), source, plan.ownerId(), original.objects(), restored.objects());
            return new RetentionRestoreResult(receipt, null);
        }
    }

    private static RetentionRestoreResult failedRetentionRestore(RetentionRestorePlan plan,
        PlatformCreationArchivePrefetcher.SourceTable source, GuardWatch watch, AuditRetentionApproval approval,
        AuditRetentionProtectedRecords.RecoveryPublication publication, TenantFieldInstallInspector.Database primaryIdentity,
        String buildSha, VerifiedRetentionArchive original, Instant startedAt, FailureStage failureStage, Exception failure) throws Exception {
        watch.requireHealthy();
        approval.requireAction(AuditRetentionApproval.Action.RESTORE);
        publication.verifyCurrent();
        var run = completedRetentionRun(plan, approval, publication.publisherSid(), primaryIdentity, buildSha, original,
            null, startedAt, Instant.now(), failureStage);
        byte[] receipt = AuditRetentionRecoveryReceipt.encodeFailed(publication.publisherSid(), run, failureStage,
            original.batch(), source, plan.ownerId(), original.objects());
        return new RetentionRestoreResult(receipt, failure);
    }

    private static Connection connectRetentionTarget(String jdbcUrl, String account, String secretEnvironmentName) throws Exception {
        String password = System.getenv(secretEnvironmentName);
        if (password == null || password.isEmpty()) throw refused();
        var properties = new Properties();
        properties.setProperty("user", account.substring(0, account.indexOf('@')));
        properties.setProperty("password", password);
        properties.setProperty("connectTimeout", "5000");
        properties.setProperty("socketTimeout", "30000");
        properties.setProperty("autoReconnect", "false");
        try { return DriverManager.getConnection(jdbcUrl, properties); }
        finally { properties.clear(); }
    }

    private static final class RestoreTargetRolledBack extends Exception {
        private RestoreTargetRolledBack(Exception failure) { super(failure); }
    }

    private static void commitRetentionRestore(Connection primary, Connection targetWriter, GuardWatch watch,
        PlatformCreationArchivePrefetcher.SourceTable source, RetentionRestorePlan plan,
        AuditRetentionApproval approval, VerifiedRetentionArchive original) throws Exception {
        targetWriter.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
        targetWriter.setAutoCommit(false);
        boolean committing = false;
        try {
            restoreRetentionArchive(primary, targetWriter, source, plan.ownerId(), plan.tenantCode(), approval,
                plan.structureSha256(), original);
            verifyRetentionTargetSession(targetWriter, approval.restoreTarget().writerAccount(), plan.writerGrantsSha256());
            watch.requireHealthy();
            approval.requireAction(AuditRetentionApproval.Action.RESTORE);
            committing = true;
            targetWriter.commit();
        } catch (Exception failure) {
            if (committing) throw failure;
            try {
                targetWriter.rollback();
            } catch (SQLException rollbackFailure) {
                failure.addSuppressed(rollbackFailure);
                throw failure;
            }
            if (failure.getSuppressed().length != 0) throw failure;
            throw new RestoreTargetRolledBack(failure);
        }
    }

    private static void verifyRetentionTargetSession(Connection connection, String account, String expectedGrantSha) throws Exception {
        requireRetentionDatabaseAccount(connection, account);
        if (number(connection, "SELECT CASE WHEN CURRENT_ROLE()='NONE'"
            + " AND @@GLOBAL.event_scheduler IN ('OFF','DISABLED') THEN 1 ELSE 0 END") != 1) throw refused();
        var grants = new ArrayList<String>();
        try (var statement = connection.createStatement(); var rows = statement.executeQuery("SHOW GRANTS FOR CURRENT_USER()")) {
            while (rows.next()) {
                String grant = rows.getString(1);
                if (grant == null || grant.isBlank()) throw refused();
                grants.add(grant);
            }
            if (grants.isEmpty() || rows.getWarnings() != null || statement.getWarnings() != null) throw refused();
        }
        grants.sort(String::compareTo);
        if (!sha(JSON.writeValueAsBytes(grants)).equals(expectedGrantSha)) throw refused();
    }

    private static AuditRetentionRecoveryReceipt.ExpectedRun completedRetentionRun(RetentionRestorePlan plan,
        AuditRetentionApproval approval, String publisherSid, TenantFieldInstallInspector.Database primaryIdentity, String buildSha,
        VerifiedRetentionArchive original, VerifiedRetentionArchive restored, Instant startedAt, Instant completedAt,
        FailureStage failureStage) throws Exception {
        var isolated = approval.restoreTarget();
        var targetIdentity = isolated.database();
        String structureSha = retentionStructureSha(plan.structureSha256());
        var source = retentionEndpoint(primaryIdentity, buildSha, structureSha);
        var target = retentionEndpoint(targetIdentity, buildSha, structureSha);
        String permissionSha = sha(JSON.writeValueAsBytes(List.of(isolated.writerAccount(), plan.writerGrantsSha256(),
            isolated.readerAccount(), plan.readerGrantsSha256())));
        String evidenceSha = sha(JSON.writeValueAsBytes(List.of(source, target, approval.approvalSha256(),
            isolated.isolationEvidenceSha256(), permissionSha, original.proof(), failureStage == null ? restored.proof() : failureStage.name(),
            startedAt.toString(), completedAt.toString())));
        String point = "audit-archive:" + original.batch().batchId() + "/" + plan.snapshotId();
        return new AuditRetentionRecoveryReceipt.ExpectedRun(plan.recoveryRunId(), plan.requestKey(), approval.approvalId(),
            approval.approvalSha256(), point, source, target, publisherSid, approval.operatorId(), isolated.isolationEvidenceSha256(),
            permissionSha, startedAt, completedAt, failureStage == null ? "SUCCESS" : "FAILED", evidenceSha);
    }

    private static String retentionStructureSha(Map<String, String> structures) throws Exception {
        return sha(JSON.writeValueAsBytes(new TreeMap<>(structures)));
    }

    private static AuditRetentionRecoveryReceipt.Endpoint retentionEndpoint(TenantFieldInstallInspector.Database database,
        String buildSha, String structureSha) {
        return new AuditRetentionRecoveryReceipt.Endpoint(database.name(), database.serverUuid(), database.name(),
            database.version(), buildSha, structureSha);
    }

    private static List<PlatformAuditIdentityComparison.ArchiveObjectCopy> copyRetentionBatch(Connection writer, GuardWatch watch,
        PlatformCreationArchiveMapper.Batch authorized, PlatformCreationArchivePrefetcher.SourceTable source, RetentionPlan plan,
        AuditRetentionApproval approval, List<PlatformAuditIdentityComparison.Event> events) throws Exception {
        var layout = plan.copyLayout();
        var copies = new ArrayList<PlatformAuditIdentityComparison.ArchiveObjectCopy>();
        int offset = 0;
        while (offset < events.size()) {
            long ordinal = copies.size();
            long objectId = Math.addExact(layout.firstObjectId(), ordinal);
            int count = Math.min(layout.maximumEvents(), events.size() - offset);
            PreparedRetentionObject prepared;
            while (true) {
                try {
                    prepared = prepareRetentionObject(writer, authorized, source, plan.ownerId(), plan.tenantCode(), objectId, ordinal,
                        events.subList(offset, offset + count), layout.maximumBytes());
                    break;
                } catch (RetentionObjectTooLarge oversized) {
                    if (count == 1) throw oversized;
                    count = (count + 1) / 2;
                }
            }
            copies.add(copyRetentionObject(writer, watch, authorized, source, plan.ownerId(), plan.tenantCode(), approval, prepared));
            offset += count;
        }
        return List.copyOf(copies);
    }

    private static void requireRetentionStructures(Connection writer, String prefix, PlatformCreationArchivePrefetcher.SourceTable source,
        Map<String, String> approved) throws Exception {
        if (approved == null || !approved.keySet().equals(Set.of("batch", "object", "index", "pin", "guard", "source"))) throw refused();
        String original = switch (source) {
            case BUSINESS -> "platform_business_audit_event";
            case IDENTITY -> "platform_identity_audit";
            case TENANT_EVENT -> prefix + "audit_event";
        };
        var tables = Map.of("batch", prefix + "audit_archive_batch", "object", prefix + "audit_archive_object",
            "index", prefix + "audit_archive_index", "pin", prefix + "audit_archive_pin",
            "guard", prefix + "audit_identity_guard", "source", original);
        for (var entry : tables.entrySet()) requireRetentionTable(writer, entry.getValue(), approved.get(entry.getKey()));
    }

    private static void requireRetentionTable(Connection connection, String table, String expectedSha) throws Exception {
        String structure = TenantTableStructure.canonicalShowCreate(TenantFieldInstallInspector.showCreate(connection, table), table);
        if (!sha(structure.getBytes(StandardCharsets.UTF_8)).equals(expectedSha)) throw refused();
    }

    /** 首次冻结只在本次授权的连接内读取原域，提交由外层固定维护事务负责。 */
    private static FrozenRetentionBatch freezeRetentionBatch(Connection writer, PlatformCreationArchivePrefetcher.SourceTable source,
        long ownerId, String tenantCode, AuditRetentionApproval approval, long batchId, byte[] snapshotId,
        List<Long> requestedIds, RetentionCopyLayout layout) throws Exception {
        if (source == null || approval == null || snapshotId == null || snapshotId.length == 0 || snapshotId.length > 128
            || requestedIds == null) throw refused();
        snapshotId = snapshotId.clone();
        var candidates = List.copyOf(requestedIds);
        approval.requireScope(batchId, source.auditDomain(), ownerId, source.code(), tenantCode);
        approval.requireFrozenEvents(candidates);
        approval.requireAction(AuditRetentionApproval.Action.FREEZE);
        requireRetentionWriteConnection(writer, approval);
        if (source == PlatformCreationArchivePrefetcher.SourceTable.TENANT_EVENT) {
            lockRetentionOwner(writer, ownerId, tenantCode);
        }
        String tablePrefix = retentionReadPrefix(writer, source, ownerId, tenantCode);
        if (number(writer, "SELECT guard_id FROM `" + tablePrefix + "audit_identity_guard` FOR UPDATE NOWAIT") != 1) throw refused();
        var jdbc = new JdbcTemplate(new SingleConnectionDataSource(writer, true));
        jdbc.setIgnoreWarnings(false);
        String table = "`" + tablePrefix + "audit_archive_batch`";
        var requestedDigest = PlatformCreationArchiveVerification.digest();
        candidates.stream().sorted().forEach(id -> PlatformCreationArchiveVerification.orderedParts(requestedDigest, source, ownerId, id));
        String requestedSha = HexFormat.of().formatHex(requestedDigest.digest());
        var current = lockRetentionBatch(jdbc, table, batchId, source, snapshotId);
        if (current != null) return readOriginalRetentionFreeze(jdbc, source, ownerId, tenantCode, approval, current,
            batchId, snapshotId, requestedSha, Set.copyOf(candidates), layout);

        Instant snapshotAt = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        var eligible = new ArrayList<Long>();
        var unresolved = new ArrayList<Long>();
        String sourceTable = switch (source) {
            case BUSINESS -> "platform_business_audit_event";
            case IDENTITY -> "platform_identity_audit";
            case TENANT_EVENT -> "`" + tablePrefix + "audit_event`";
        };
        for (var page : retentionPages(candidates)) {
            var times = new HashMap<Long, String>();
            jdbc.query("SELECT event_id,occurred_at_iso FROM " + sourceTable + " WHERE event_id IN (" + retentionPlaceholders(page) + ")",
                rows -> { times.put(rows.getLong("event_id"), rows.getString("occurred_at_iso")); }, page.toArray());
            for (long id : page) {
                String occurredAt = times.get(id);
                if (!isRetentionUtcSecond(occurredAt)) unresolved.add(id);
                else if (PlatformCreationArchiveVerification.retentionEligible(occurredAt, snapshotAt)) eligible.add(id);
            }
        }
        if (eligible.isEmpty()) return new FrozenRetentionBatch(null, List.of(), List.copyOf(unresolved));
        requireUnclaimedRetentionEvents(jdbc, tablePrefix, source, ownerId, eligible);
        var events = readRetentionEvents(jdbc, source, ownerId, tenantCode, eligible);
        var frozen = PlatformCreationArchiveVerification.freezeEventRange(source, ownerId, tenantCode, snapshotAt, events);
        var range = (com.fasterxml.jackson.databind.node.ObjectNode) JSON.readTree(frozen.sourceRange());
        range.put("approvalId", approval.approvalId()).put("approvalSha256", approval.approvalSha256())
            .put("operatorId", approval.operatorId()).put("executorKind", "SYSTEM_TASK").put("requestedIdsSha256", requestedSha);
        range.set("copyLayout", JSON.valueToTree(layout));
        var unresolvedIds = range.putArray("unresolvedEventIds");
        for (long id : unresolved) unresolvedIds.add(Long.toString(id));
        String sourceRange = range.toString();
        approval.requireBatch(batchId, source.auditDomain(), ownerId, source.code(), tenantCode, snapshotId,
            1, 0, 0, frozen.recordCount(), sourceRange);
        approval.requireAction(AuditRetentionApproval.Action.FREEZE);
        if (jdbc.update("INSERT INTO " + table + " (batch_id,source_domain,owner_id,source_table,snapshot_id,source_range,"
                + "schema_version,stage,attempt,fence,record_count,ordered_sha256,revision) VALUES (?,?,?,?,?,?,1,'PREPARING',1,0,?,?,0)",
            batchId, source.auditDomain(), ownerId, source.code(), snapshotId, sourceRange, frozen.recordCount(), frozen.orderedSha256()) != 1)
            throw refused();
        var stored = lockRetentionBatch(jdbc, table, batchId, source, snapshotId);
        if (stored == null || !"PREPARING".equals(stored.stage()) || !JSON.readTree(sourceRange).equals(JSON.readTree(stored.sourceRange()))
            || !Long.valueOf(batchId).equals(stored.batchId()) || !MessageDigest.isEqual(snapshotId, stored.snapshotId())
            || !Integer.valueOf(1).equals(stored.attempt()) || !Long.valueOf(0).equals(stored.fence())
            || !Long.valueOf(0).equals(stored.revision()) || !Long.valueOf(frozen.recordCount()).equals(stored.recordCount())
            || !MessageDigest.isEqual(stored.orderedSha256(), frozen.orderedSha256())) throw refused();
        PlatformCreationArchiveVerification.requirePendingBatch(stored, source, ownerId);
        return new FrozenRetentionBatch(stored, events, List.copyOf(unresolved));
    }

    private static FrozenRetentionBatch readOriginalRetentionFreeze(JdbcTemplate jdbc, PlatformCreationArchivePrefetcher.SourceTable source,
        long ownerId, String tenantCode, AuditRetentionApproval approval, PlatformCreationArchiveMapper.Batch batch,
        long batchId, byte[] snapshotId, String requestedSha, Set<Long> candidates, RetentionCopyLayout layout) throws Exception {
        if (!Long.valueOf(batchId).equals(batch.batchId()) || !MessageDigest.isEqual(snapshotId, batch.snapshotId())) throw refused();
        var range = JSON.readTree(batch.sourceRange());
        if (!approval.approvalId().equals(range.path("approvalId").textValue())
            || !approval.approvalSha256().equals(range.path("approvalSha256").textValue())
            || !approval.operatorId().equals(range.path("operatorId").textValue())
            || !"SYSTEM_TASK".equals(range.path("executorKind").textValue())
            || !requestedSha.equals(range.path("requestedIdsSha256").textValue())
            || !layout.equals(JSON.treeToValue(range.path("copyLayout"), RetentionCopyLayout.class))) throw refused();
        approval.requireBatch(batch.batchId(), batch.sourceDomain(), batch.ownerId(), batch.sourceTable(), tenantCode, batch.snapshotId(),
            batch.attempt(), batch.fence(), batch.revision(), batch.recordCount(), batch.sourceRange());
        var unresolved = retentionEventIds(range.path("unresolvedEventIds"));
        var ids = retentionEventIds(range.path("eventIds"));
        var accounted = new java.util.HashSet<>(ids);
        for (long id : unresolved) if (!accounted.add(id)) throw refused();
        if (!candidates.containsAll(accounted)) throw refused();
        return readFrozenRetentionFacts(jdbc, source, ownerId, tenantCode, batch, range, ids, unresolved);
    }

    private static FrozenRetentionBatch resumeRetentionFreeze(Connection writer, PlatformCreationArchivePrefetcher.SourceTable source,
        long ownerId, String tenantCode, AuditRetentionApproval approval, long batchId, byte[] snapshotId,
        RetentionCopyLayout layout) throws Exception {
        approval.requireScope(batchId, source.auditDomain(), ownerId, source.code(), tenantCode);
        approval.requireAction(AuditRetentionApproval.Action.VERIFY);
        requireRetentionWriteConnection(writer, approval);
        if (source == PlatformCreationArchivePrefetcher.SourceTable.TENANT_EVENT) lockRetentionOwner(writer, ownerId, tenantCode);
        String prefix = retentionReadPrefix(writer, source, ownerId, tenantCode);
        if (number(writer, "SELECT guard_id FROM `" + prefix + "audit_identity_guard` FOR UPDATE NOWAIT") != 1) throw refused();
        var jdbc = new JdbcTemplate(new SingleConnectionDataSource(writer, true));
        jdbc.setIgnoreWarnings(false);
        var batch = lockRetentionBatch(jdbc, "`" + prefix + "audit_archive_batch`", batchId, source, snapshotId);
        if (batch == null || !Long.valueOf(batchId).equals(batch.batchId()) || !MessageDigest.isEqual(snapshotId, batch.snapshotId())) throw refused();
        approval.requireResumeBatch(batch, tenantCode);
        var range = JSON.readTree(batch.sourceRange());
        if (!"SYSTEM_TASK".equals(range.path("executorKind").textValue())
            || !layout.equals(JSON.treeToValue(range.path("copyLayout"), RetentionCopyLayout.class))) throw refused();
        if (Set.of("PREPARING", "COPYING").contains(batch.stage())) approval.requireAction(AuditRetentionApproval.Action.COPY);
        return readFrozenRetentionFacts(jdbc, source, ownerId, tenantCode, batch, range,
            retentionEventIds(range.path("eventIds")), retentionEventIds(range.path("unresolvedEventIds")));
    }

    private static FrozenRetentionBatch readFrozenRetentionFacts(JdbcTemplate jdbc, PlatformCreationArchivePrefetcher.SourceTable source,
        long ownerId, String tenantCode, PlatformCreationArchiveMapper.Batch batch, com.fasterxml.jackson.databind.JsonNode range,
        List<Long> ids, List<Long> unresolved) throws Exception {
        if (PlatformCreationArchiveVerification.confirmedBatch(batch)) {
            PlatformCreationArchiveVerification.requireBatch(batch, source, ownerId);
            return new FrozenRetentionBatch(batch, List.of(), unresolved);
        }
        PlatformCreationArchiveVerification.requirePendingBatch(batch, source, ownerId);
        if (!Set.of("PREPARING", "COPYING", "VERIFIED").contains(batch.stage())) throw refused();
        var events = readRetentionEvents(jdbc, source, ownerId, tenantCode, ids);
        var fixed = PlatformCreationArchiveVerification.freezeEventRange(source, ownerId, tenantCode,
            PlatformCreationArchiveVerification.retentionSnapshotAt(batch), events);
        var freshRange = JSON.readTree(fixed.sourceRange());
        if (!range.path("eventIds").equals(freshRange.path("eventIds")) || !range.path("eventsSha256").equals(freshRange.path("eventsSha256"))
            || !MessageDigest.isEqual(batch.orderedSha256(), fixed.orderedSha256())) throw refused();
        return new FrozenRetentionBatch(batch, events, unresolved);
    }

    private static PlatformCreationArchiveMapper.Batch lockRetentionBatch(JdbcTemplate jdbc, String table,
        long batchId, PlatformCreationArchivePrefetcher.SourceTable source, byte[] snapshotId) throws SQLException {
        return retentionBatch(jdbc, table, batchId, source, snapshotId, true);
    }

    private static PlatformCreationArchiveMapper.Batch retentionBatch(JdbcTemplate jdbc, String table,
        long batchId, PlatformCreationArchivePrefetcher.SourceTable source, byte[] snapshotId, boolean lock) throws SQLException {
        var rows = jdbc.query("SELECT batch_id,source_domain,owner_id,source_table,snapshot_id,CAST(source_range AS CHAR) source_range,"
            + "schema_version,stage,attempt,fence,record_count,object_count,byte_count,ordered_sha256,objects_sha256,"
            + "CAST(verification_reference AS CHAR) verification_reference,DATE_FORMAT(first_confirmed_at,'%Y-%m-%dT%H:%i:%s') first_confirmed_at,"
            + "revision,JSON_LENGTH(source_range,'$.eventIds') range_count,SHA2(CAST(source_range AS CHAR),256) range_digest,"
            + "SHA2(CAST(verification_reference AS CHAR),256) reference_digest FROM " + table
            + " WHERE batch_id=? OR (source_domain=? AND snapshot_id=?)" + (lock ? " FOR UPDATE" : ""),
            DataClassRowMapper.newInstance(PlatformCreationArchiveMapper.Batch.class), batchId, source.auditDomain(), snapshotId);
        if (rows.size() > 1) throw refused();
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private static List<PlatformAuditIdentityComparison.Event> readRetentionEvents(JdbcTemplate jdbc,
        PlatformCreationArchivePrefetcher.SourceTable source, long ownerId, String tenantCode, List<Long> ids) throws SQLException {
        var events = new ArrayList<PlatformAuditIdentityComparison.Event>();
        for (var page : retentionPages(ids)) {
            var selected = AuditHistoryArchiveReader.retentionOriginals(jdbc, ownerId, tenantCode, source, page);
            if (selected.size() != page.size() || !selected.keySet().containsAll(page)) throw refused();
            events.addAll(selected.values());
        }
        events.sort(Comparator.comparing(PlatformAuditIdentityComparison.Event::occurredAtIso)
            .thenComparingLong(PlatformAuditIdentityComparison.Event::eventId));
        return List.copyOf(events);
    }

    private static void requireUnclaimedRetentionEvents(JdbcTemplate jdbc, String prefix,
        PlatformCreationArchivePrefetcher.SourceTable source, long ownerId, List<Long> ids) throws SQLException {
        for (var page : retentionPages(ids)) {
            var indexArgs = new ArrayList<Object>(List.of(source.auditDomain(), ownerId, source.code()));
            indexArgs.addAll(page);
            var frozenArgs = new ArrayList<Object>(List.of(source.auditDomain(), ownerId, source.code()));
            page.forEach(id -> frozenArgs.add(Long.toString(id)));
            String fields = " WHERE source_domain=? AND owner_id=? AND source_table=? AND ";
            String requested = retentionPlaceholders(page);
            if (!jdbc.queryForList("SELECT batch_id FROM `" + prefix + "audit_archive_index`" + fields
                    + "event_id IN (" + requested + ") LIMIT 1", Long.class, indexArgs.toArray()).isEmpty()
                || !jdbc.queryForList("SELECT b.batch_id FROM `" + prefix + "audit_archive_batch` b"
                    + " CROSS JOIN JSON_TABLE(b.source_range,'$.eventIds[*]' COLUMNS(event_id VARCHAR(20) PATH '$')) j" + fields
                    + "j.event_id IN (" + requested + ") LIMIT 1", Long.class, frozenArgs.toArray()).isEmpty()) throw refused();
        }
    }

    private static List<List<Long>> retentionPages(List<Long> ids) {
        var pages = new ArrayList<List<Long>>();
        for (int offset = 0; offset < ids.size(); offset += 128) pages.add(ids.subList(offset, Math.min(ids.size(), offset + 128)));
        return pages;
    }

    private static String retentionPlaceholders(List<Long> ids) { return String.join(",", Collections.nCopies(ids.size(), "?")); }

    private static List<Long> retentionEventIds(com.fasterxml.jackson.databind.JsonNode node) throws SQLException {
        if (!node.isArray()) throw refused();
        var ids = new ArrayList<Long>();
        for (var item : node) {
            String value = item.textValue();
            try {
                long id = Long.parseLong(value);
                if (id <= 0 || !Long.toString(id).equals(value)) throw refused();
                ids.add(id);
            } catch (NumberFormatException failure) { throw refused(); }
        }
        return List.copyOf(ids);
    }

    private static boolean isRetentionUtcSecond(String value) {
        if (value == null || value.length() != 20) return false;
        try { return Instant.parse(value).toString().equals(value); }
        catch (DateTimeParseException failure) { return false; }
    }

    private static void lockRetentionOwner(Connection writer, long ownerId, String tenantCode) throws SQLException {
        TenantCodeValidator.requireValid(tenantCode);
        try (var lock = writer.prepareStatement("SELECT tenant_id FROM fms_tenant_lifecycle_fence WHERE fence_key=? FOR UPDATE NOWAIT")) {
            lock.setString(1, TenantDirectoryIdentity.keyFor(tenantCode));
            try (var rows = lock.executeQuery()) {
                if (rows.next() && (rows.getLong(1) != ownerId || rows.wasNull() || rows.next())) throw refused();
                if (rows.getWarnings() != null || lock.getWarnings() != null) throw refused();
            }
        }
        try (var lock = writer.prepareStatement("SELECT tenant_id FROM fms_tenant_identity_registry"
            + " WHERE tenant_id=? AND BINARY tenant_code=BINARY ? FOR UPDATE NOWAIT")) {
            lock.setLong(1, ownerId);
            lock.setString(2, tenantCode);
            try (var rows = lock.executeQuery()) {
                if (!rows.next() || rows.getLong(1) != ownerId || rows.wasNull() || rows.next()
                    || rows.getWarnings() != null || lock.getWarnings() != null) throw refused();
            }
        }
    }

    private record PreparedRetentionObject(PlatformAuditIdentityComparison.WrittenArchiveObject written, byte[] payload) { }

    private static PreparedRetentionObject prepareRetentionObject(Connection writer, PlatformCreationArchiveMapper.Batch frozen,
        PlatformCreationArchivePrefetcher.SourceTable source, long ownerId, String tenantCode, long objectId, long ordinal,
        List<PlatformAuditIdentityComparison.Event> events, int maximumBytes) throws SQLException {
        if (!writer.getAutoCommit() || maximumBytes <= 0 || events == null || events.isEmpty() || events.size() > 1000) throw refused();
        PlatformCreationArchiveVerification.requirePendingBatch(frozen, source, ownerId);
        var payload = new ByteArrayOutputStream(Math.min(maximumBytes, 8192)) {
            private void requireRemaining(int length) {
                if (length > maximumBytes - size()) throw new RetentionObjectTooLarge();
            }

            @Override public synchronized void write(int value) {
                requireRemaining(1);
                super.write(value);
            }

            @Override public synchronized void write(byte[] bytes, int offset, int length) {
                requireRemaining(length);
                super.write(bytes, offset, length);
            }
        };
        var written = PlatformAuditIdentityComparison.writeObject(payload, frozen.batchId(), objectId, ordinal,
            source, ownerId, tenantCode, events);
        byte[] bytes = payload.toByteArray();
        var object = written.object();
        if (bytes.length != object.objectSize()
            || !MessageDigest.isEqual(PlatformAuditIdentityComparison.sha256().digest(bytes), object.objectSha256())) throw refused();
        return new PreparedRetentionObject(written, bytes);
    }

    private static final class RetentionObjectTooLarge extends IllegalStateException {
        private RetentionObjectTooLarge() { super("归档对象超出本次复制字节预算"); }
    }

    /** 编码、单段提交与已提交副本的反读分别执行。 */
    private static PlatformAuditIdentityComparison.ArchiveObjectCopy copyRetentionObject(Connection connection, GuardWatch watch,
        PlatformCreationArchiveMapper.Batch authorized, PlatformCreationArchivePrefetcher.SourceTable source,
        long ownerId, String tenantCode, AuditRetentionApproval approval, PreparedRetentionObject prepared) throws Exception {
        approval.requireAction(AuditRetentionApproval.Action.COPY);
        retentionTransaction(connection, watch, AuditRetentionApproval.Action.COPY, authorized,
            () -> stageRetentionObject(connection, authorized, source, ownerId, tenantCode, approval, prepared));
        return retentionReadSnapshot(connection, () -> {
            watch.requireHealthy();
            approval.requireAction(AuditRetentionApproval.Action.COPY);
            var copy = verifyRetentionEvidence(AuditRetentionApproval.Action.VERIFY, authorized, null,
                () -> readRetentionObject(connection, source, ownerId, tenantCode, prepared.written()));
            watch.requireHealthy();
            return copy;
        });
    }

    private static <T> T retentionReadSnapshot(Connection connection, Callable<T> read) throws Exception {
        if (!connection.getAutoCommit() || connection.isReadOnly()
            || connection.getTransactionIsolation() != Connection.TRANSACTION_READ_COMMITTED) throw refused();
        connection.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
        connection.setReadOnly(true);
        connection.setAutoCommit(false);
        try {
            return read.call();
        } finally {
            connection.rollback();
            connection.setAutoCommit(true);
            connection.setReadOnly(false);
            connection.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
        }
    }

    /** 一段正文和索引同事务落库，已有行只允许按原版本反读。 */
    private static void stageRetentionObject(Connection writer, PlatformCreationArchiveMapper.Batch authorized,
        PlatformCreationArchivePrefetcher.SourceTable source, long ownerId, String tenantCode, AuditRetentionApproval approval,
        PreparedRetentionObject prepared) throws Exception {
        approval.requireAction(AuditRetentionApproval.Action.COPY);
        requireRetentionWriteConnection(writer, approval);
        PlatformCreationArchiveVerification.requirePendingBatch(authorized, source, ownerId);
        String tablePrefix = retentionReadPrefix(writer, source, ownerId, tenantCode);
        String batchTable = "`" + tablePrefix + "audit_archive_batch`";
        var jdbc = new JdbcTemplate(new SingleConnectionDataSource(writer, true));
        jdbc.setIgnoreWarnings(false);
        var batch = lockRetentionBatch(jdbc, batchTable, authorized.batchId(), source, authorized.snapshotId());
        PlatformCreationArchiveVerification.requirePendingBatch(batch, source, ownerId);
        boolean preparing = "PREPARING".equals(batch.stage());
        long authorizedRevision = authorized.revision();
        long expectedRevision = "PREPARING".equals(authorized.stage()) && !preparing
            ? Math.incrementExact(authorizedRevision) : authorizedRevision;
        if (!(preparing || "COPYING".equals(batch.stage())) || !Set.of("PREPARING", "COPYING").contains(authorized.stage())
            || preparing && !"PREPARING".equals(authorized.stage()) || !batch.batchId().equals(authorized.batchId())
            || !MessageDigest.isEqual(batch.snapshotId(), authorized.snapshotId()) || !batch.fence().equals(authorized.fence())
            || !batch.attempt().equals(authorized.attempt()) || batch.revision() != expectedRevision
            || !batch.rangeDigest().equals(authorized.rangeDigest()) || !batch.recordCount().equals(authorized.recordCount())
            || !MessageDigest.isEqual(batch.orderedSha256(), authorized.orderedSha256())) throw refused();
        approval.requireBatch(batch.batchId(), batch.sourceDomain(), ownerId, batch.sourceTable(), tenantCode, batch.snapshotId(),
            batch.attempt(), batch.fence(), authorizedRevision, batch.recordCount(), batch.sourceRange());

        var written = prepared.written();
        var object = written.object();
        if (!written.matchesSource(source, ownerId) || !object.batchId().equals(batch.batchId())
            || preparing && object.batchObjectOrdinal() != 0) throw refused();
        var indices = written.indices();
        String objectTable = "`" + tablePrefix + "audit_archive_object`";
        long offset = retentionCopyOffset(writer, objectTable, object);
        var frozenIds = retentionEventIds(JSON.readTree(batch.sourceRange()).path("eventIds"));
        if (offset < 0 || Math.addExact(offset, object.recordCount()) > frozenIds.size()) throw refused();
        for (int i = 0; i < indices.size(); i++) {
            if (!frozenIds.get(Math.toIntExact(offset + i)).equals(indices.get(i).eventId())) throw refused();
        }
        if (lockExistingRetentionObject(writer, objectTable, object)) {
            if (preparing) throw refused();
            return;
        }

        approval.requireAction(AuditRetentionApproval.Action.COPY);
        insertRetentionObject(writer, objectTable, object, prepared.payload());
        insertRetentionIndices(writer, tablePrefix, indices);
        if (preparing && jdbc.update("UPDATE " + batchTable + " SET stage='COPYING',revision=revision+1"
                + " WHERE batch_id=? AND stage='PREPARING' AND revision=? AND attempt=? AND fence=? AND first_confirmed_at IS NULL",
            batch.batchId(), authorizedRevision, batch.attempt(), batch.fence()) != 1) throw refused();
        approval.requireAction(AuditRetentionApproval.Action.COPY);
    }

    private static long retentionCopyOffset(Connection writer, String table, PlatformCreationArchiveMapper.ArchiveObject object)
        throws SQLException {
        String sql = "SELECT COUNT(*),COALESCE(SUM(record_count),0) FROM " + table
            + " WHERE batch_id=? AND batch_object_ordinal>=0 AND batch_object_ordinal<?"
            + " AND status='COPYING' AND revision=0 AND delete_epoch=0 AND accepting_pins=0 AND record_count>0";
        try (var statement = writer.prepareStatement(sql)) {
            statement.setLong(1, object.batchId());
            statement.setLong(2, object.batchObjectOrdinal());
            try (var rows = statement.executeQuery()) {
                if (!rows.next() || rows.getLong(1) != object.batchObjectOrdinal() || rows.wasNull()) throw refused();
                long offset = rows.getLong(2);
                if (rows.wasNull() || rows.next() || rows.getWarnings() != null || statement.getWarnings() != null) throw refused();
                return offset;
            }
        }
    }

    private static boolean lockExistingRetentionObject(Connection writer, String table, PlatformCreationArchiveMapper.ArchiveObject expected)
        throws SQLException {
        try (var statement = writer.prepareStatement("SELECT " + RETENTION_OBJECT_COLUMNS + " FROM " + table
            + " WHERE object_id=? OR (batch_id=? AND batch_object_ordinal=?) FOR UPDATE")) {
            statement.setLong(1, expected.objectId());
            statement.setLong(2, expected.batchId());
            statement.setLong(3, expected.batchObjectOrdinal());
            try (var rows = statement.executeQuery()) {
                boolean exists = rows.next();
                if (exists) {
                    var actual = retentionObjectMetadata(rows);
                    var expectedDigest = PlatformCreationArchiveVerification.digest();
                    var actualDigest = PlatformCreationArchiveVerification.digest();
                    PlatformCreationArchiveVerification.objectSnapshot(expectedDigest, expected);
                    PlatformCreationArchiveVerification.objectSnapshot(actualDigest, actual);
                    if (!MessageDigest.isEqual(expectedDigest.digest(), actualDigest.digest()) || rows.next()) throw refused();
                }
                if (rows.getWarnings() != null || statement.getWarnings() != null) throw refused();
                return exists;
            }
        }
    }

    private static void insertRetentionObject(Connection writer, String table, PlatformCreationArchiveMapper.ArchiveObject object,
        byte[] payload) throws SQLException {
        insertRetentionObject(writer, table, object, new ByteArrayInputStream(payload), null);
    }

    private static void insertRetentionObject(Connection writer, String table, PlatformCreationArchiveMapper.ArchiveObject object,
        java.io.InputStream payload, RetentionRowTimes times) throws SQLException {
        if (payload == null) throw refused();
        try (var statement = writer.prepareStatement("INSERT INTO " + table + " (" + RETENTION_OBJECT_COLUMNS
            + ",object_payload" + (times == null ? "" : ",create_time,update_time")
            + ") VALUES (?,?,?,?,?,?,?,?,'COPYING',0,0,0,?" + (times == null ? "" : ",?,?") + ")")) {
            statement.setLong(1, object.objectId());
            statement.setLong(2, object.batchId());
            statement.setLong(3, object.batchObjectOrdinal());
            statement.setBytes(4, object.objectVersion());
            statement.setLong(5, object.objectSize());
            statement.setBytes(6, object.objectSha256());
            statement.setLong(7, object.recordCount());
            statement.setBytes(8, object.indexSha256());
            statement.setBinaryStream(9, payload, object.objectSize());
            if (times != null) {
                statement.setString(10, times.createdAt());
                statement.setString(11, times.updatedAt());
            }
            if (statement.executeUpdate() != 1 || statement.getWarnings() != null) throw refused();
        }
    }

    private static void insertRetentionIndices(Connection writer, String prefix, List<PlatformCreationArchiveMapper.IndexRow> indices)
        throws SQLException {
        insertRetentionIndices(writer, prefix, indices, null);
    }

    private static void insertRetentionIndices(Connection writer, String prefix, List<PlatformCreationArchiveMapper.IndexRow> indices,
        List<String> createdAt) throws SQLException {
        if (createdAt != null && createdAt.size() != indices.size()) throw refused();
        try (var statement = writer.prepareStatement("INSERT INTO `" + prefix + "audit_archive_index`"
            + " (source_domain,owner_id,source_table,event_id,batch_id,object_id,object_version,object_ordinal,occurred_at_iso,"
            + "module_code,action_type,operator_user_id,source_namespace,source_event_key,source_subevent_present,"
            + "source_subevent_key,source_identity_hash,revision" + (createdAt == null ? "" : ",create_time")
            + ") VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,0" + (createdAt == null ? "" : ",?") + ")")) {
            for (int i = 0; i < indices.size(); i++) {
                var index = indices.get(i);
                statement.setString(1, index.sourceDomain());
                statement.setLong(2, index.ownerId());
                statement.setString(3, index.sourceTable());
                statement.setLong(4, index.eventId());
                statement.setLong(5, index.batchId());
                statement.setLong(6, index.objectId());
                statement.setBytes(7, index.objectVersion());
                statement.setLong(8, index.objectOrdinal());
                statement.setString(9, index.occurredAtIso());
                statement.setString(10, index.moduleCode());
                statement.setString(11, index.actionType());
                statement.setObject(12, index.operatorUserId(), Types.BIGINT);
                statement.setBytes(13, index.sourceNamespace());
                statement.setBytes(14, index.sourceEventKey());
                statement.setObject(15, index.sourceSubeventPresent(), Types.TINYINT);
                statement.setBytes(16, index.sourceSubeventKey());
                statement.setBytes(17, index.sourceIdentityHash());
                if (createdAt != null) statement.setString(18, createdAt.get(i));
                statement.addBatch();
            }
            int[] results = statement.executeBatch();
            if (results.length != indices.size() || statement.getWarnings() != null) throw refused();
            for (int result : results) if (result != 1) throw refused();
        }
    }

    /** 固定维护命令从同一只读快照反读取实际归档正文及完整索引。 */
    private static PlatformAuditIdentityComparison.ArchiveObjectCopy readRetentionObject(Connection reader,
        PlatformCreationArchivePrefetcher.SourceTable source, long ownerId, String tenantCode,
        PlatformAuditIdentityComparison.WrittenArchiveObject written) throws Exception {
        requireRetentionReadConnection(reader);
        if (!written.matchesSource(source, ownerId)) throw refused();
        String tablePrefix = retentionReadPrefix(reader, source, ownerId, tenantCode);
        return readRetentionObject(reader, tablePrefix, source, ownerId, tenantCode, written.object(), written);
    }

    private static PlatformAuditIdentityComparison.ArchiveObjectCopy readRetentionObject(Connection reader, String tablePrefix,
        PlatformCreationArchivePrefetcher.SourceTable source, long ownerId, String tenantCode,
        PlatformCreationArchiveMapper.ArchiveObject expected, PlatformAuditIdentityComparison.WrittenArchiveObject written)
        throws Exception {
        return readRetentionObject(reader, tablePrefix, source, ownerId, tenantCode, expected, written, false);
    }

    private static PlatformAuditIdentityComparison.ArchiveObjectCopy readRetentionObject(Connection reader, String tablePrefix,
        PlatformCreationArchivePrefetcher.SourceTable source, long ownerId, String tenantCode,
        PlatformCreationArchiveMapper.ArchiveObject expected, PlatformAuditIdentityComparison.WrittenArchiveObject written,
        boolean confirmed) throws Exception {
        var indices = readRetentionIndices(reader, tablePrefix, expected);
        String objectSql = "SELECT " + RETENTION_OBJECT_COLUMNS + ",object_payload FROM `"
            + tablePrefix + "audit_archive_object` WHERE object_id=?";
        try (var statement = reader.prepareStatement(objectSql, ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY)) {
            statement.setLong(1, expected.objectId());
            statement.setFetchSize(Integer.MIN_VALUE);
            try (var rows = statement.executeQuery()) {
                boolean present = rows.next();
                if (rows.getWarnings() != null || statement.getWarnings() != null) throw refused();
                if (!present) throw new ArchiveReadbackRejected();
                var actual = retentionObjectMetadata(rows);
                PlatformAuditIdentityComparison.ArchiveObjectCopy verified;
                try (var body = rows.getBinaryStream("object_payload")) {
                    if (confirmed) {
                        verified = PlatformAuditIdentityComparison.readConfirmedArchiveObject(body, actual, indices, source, ownerId, tenantCode);
                    } else {
                        verified = written == null
                            ? PlatformAuditIdentityComparison.readStoredArchiveObject(body, actual, indices, source, ownerId, tenantCode)
                            : written.verifyStored(body, actual, indices);
                    }
                }
                boolean extra = rows.next();
                if (rows.getWarnings() != null || statement.getWarnings() != null) throw refused();
                if (extra) throw new ArchiveReadbackRejected();
                return verified;
            }
        }
    }

    private record VerifiedRetentionArchive(Connection reader, PlatformCreationArchiveMapper.Batch batch,
        List<PlatformAuditIdentityComparison.ArchiveObjectCopy> objects, PlatformCreationArchiveVerification.VerifiedBatchCopy proof) { }

    /** 恢复来源基于已提交的归档行，不从在线事件重新生成副本。 */
    private static VerifiedRetentionArchive readVerifiedRetentionArchive(Connection reader,
        PlatformCreationArchivePrefetcher.SourceTable source, long ownerId, String tenantCode,
        PlatformCreationArchiveMapper.Batch authorized, AuditRetentionApproval approval) throws Exception {
        requireRetentionReadConnection(reader);
        approval.requireAction(AuditRetentionApproval.Action.VERIFY);
        if (!TenantFieldInstallInspector.JDBC_URL.equals(reader.getMetaData().getURL())) throw refused();
        approval.requireDatabase(database(reader).database());
        String prefix = retentionReadPrefix(reader, source, ownerId, tenantCode);
        var jdbc = new JdbcTemplate(new SingleConnectionDataSource(reader, true));
        jdbc.setIgnoreWarnings(false);
        var batch = retentionBatch(jdbc, "`" + prefix + "audit_archive_batch`", authorized.batchId(), source, authorized.snapshotId(), false);
        PlatformCreationArchiveVerification.requirePendingBatch(batch, source, ownerId);
        if (!"VERIFIED".equals(batch.stage()) || !batch.batchId().equals(authorized.batchId())
            || !MessageDigest.isEqual(batch.snapshotId(), authorized.snapshotId()) || !batch.revision().equals(authorized.revision())
            || !batch.attempt().equals(authorized.attempt()) || !batch.fence().equals(authorized.fence())
            || !batch.rangeDigest().equals(authorized.rangeDigest()) || !batch.recordCount().equals(authorized.recordCount())
            || !MessageDigest.isEqual(batch.orderedSha256(), authorized.orderedSha256())
            || !java.util.Objects.equals(batch.objectCount(), authorized.objectCount())
            || !java.util.Objects.equals(batch.byteCount(), authorized.byteCount())
            || !MessageDigest.isEqual(batch.objectsSha256(), authorized.objectsSha256())) throw new ArchiveReadbackRejected();
        approval.requireBatch(batch.batchId(), batch.sourceDomain(), batch.ownerId(), batch.sourceTable(), tenantCode, batch.snapshotId(),
            batch.attempt(), batch.fence(), batch.revision(), batch.recordCount(), batch.sourceRange());
        var archive = readRetentionArchiveRows(reader, prefix, source, ownerId, tenantCode, batch);
        approval.requireAction(AuditRetentionApproval.Action.VERIFY);
        return archive;
    }

    private static VerifiedRetentionArchive readRetentionArchiveRows(Connection reader, String prefix,
        PlatformCreationArchivePrefetcher.SourceTable source, long ownerId, String tenantCode,
        PlatformCreationArchiveMapper.Batch batch) throws Exception {
        requireRetentionReadConnection(reader);
        PlatformCreationArchiveVerification.requirePendingBatch(batch, source, ownerId);
        if (!"VERIFIED".equals(batch.stage()) || batch.objectCount() == null || batch.objectCount() <= 0
            || batch.objectCount() > batch.recordCount()) throw new ArchiveReadbackRejected();
        var declarations = new ArrayList<PlatformCreationArchiveMapper.ArchiveObject>();
        String sql = "SELECT " + RETENTION_OBJECT_COLUMNS + " FROM `" + prefix + "audit_archive_object`"
            + " WHERE batch_id=? ORDER BY batch_object_ordinal LIMIT ?";
        try (var statement = reader.prepareStatement(sql)) {
            statement.setLong(1, batch.batchId());
            statement.setLong(2, Math.incrementExact(batch.objectCount()));
            try (var rows = statement.executeQuery()) {
                long remaining = batch.recordCount();
                while (rows.next()) {
                    var object = retentionObjectMetadata(rows);
                    PlatformCreationArchiveVerification.requireObject(object);
                    if (declarations.size() >= batch.objectCount() || object.batchObjectOrdinal() != declarations.size()
                        || object.recordCount() <= 0 || object.recordCount() > remaining) throw new ArchiveReadbackRejected();
                    remaining -= object.recordCount();
                    declarations.add(object);
                }
                if (rows.getWarnings() != null || statement.getWarnings() != null) throw refused();
                if (remaining != 0 || declarations.size() != batch.objectCount()) throw new ArchiveReadbackRejected();
            }
        }
        requireRetentionIndexCount(reader, prefix, batch.batchId(), batch.recordCount());
        var copies = new ArrayList<PlatformAuditIdentityComparison.ArchiveObjectCopy>(declarations.size());
        for (var object : declarations) copies.add(readRetentionObject(reader, prefix, source, ownerId, tenantCode, object, null));
        var proof = PlatformCreationArchiveVerification.verifyBatchCopy(batch, source, ownerId, copies);
        return new VerifiedRetentionArchive(reader, batch, List.copyOf(copies), proof);
    }

    private static void requireRetentionReadConnection(Connection reader) throws SQLException {
        if (reader.getAutoCommit() || !reader.isReadOnly()
            || reader.getTransactionIsolation() != Connection.TRANSACTION_REPEATABLE_READ) throw refused();
    }

    private static final String RETENTION_RESTORE_LOCK = "fms_audit_retention_restore";

    private record RetentionRowTimes(String createdAt, String updatedAt) { }

    /** 在隔离目标的原事务内追加一份完整的已核验归档，调用方负责提交和提交后的只读验证。 */
    private static void restoreRetentionArchive(Connection reader, Connection target,
        PlatformCreationArchivePrefetcher.SourceTable source, long ownerId, String tenantCode,
        AuditRetentionApproval approval, Map<String, String> approvedStructures, VerifiedRetentionArchive archive) throws Exception {
        requireRetentionReadConnection(reader);
        if (archive.reader() != reader || reader == target || !TenantFieldInstallInspector.JDBC_URL.equals(reader.getMetaData().getURL())
            || !"VERIFIED".equals(archive.batch().stage()) || archive.batch().verificationReference() != null) throw refused();
        approval.requireAction(AuditRetentionApproval.Action.RESTORE);
        var sourceIdentity = database(reader).database();
        approval.requireDatabase(sourceIdentity);
        approval.requireResumeBatch(archive.batch(), tenantCode);
        requireRetentionRestoreTarget(target, approval, sourceIdentity);
        String sourcePrefix = retentionReadPrefix(reader, source, ownerId, tenantCode);
        String targetPrefix = retentionReadPrefix(target, source, ownerId, tenantCode);
        requireRetentionStructures(reader, sourcePrefix, source, approvedStructures);
        requireRetentionStructures(target, targetPrefix, source, approvedStructures);
        lockEmptyRetentionRestoreTarget(target, targetPrefix);
        requireNoRetentionRestorePins(reader, sourcePrefix, archive.batch().batchId());

        var batch = archive.batch();
        String sourceBatchTable = "`" + sourcePrefix + "audit_archive_batch`";
        String targetBatchTable = "`" + targetPrefix + "audit_archive_batch`";
        var batchTimes = retentionRowTimes(reader, sourceBatchTable, "batch_id", batch.batchId());
        try (var insert = target.prepareStatement("INSERT INTO " + targetBatchTable
            + " (batch_id,source_domain,owner_id,source_table,snapshot_id,source_range,schema_version,stage,attempt,fence,"
            + "record_count,object_count,byte_count,ordered_sha256,objects_sha256,revision,create_time,update_time)"
            + " VALUES (?,?,?,?,?,?,1,'VERIFIED',?,?,?,?,?,?,?,?,?,?)")) {
            insert.setLong(1, batch.batchId());
            insert.setString(2, batch.sourceDomain());
            insert.setLong(3, batch.ownerId());
            insert.setString(4, batch.sourceTable());
            insert.setBytes(5, batch.snapshotId());
            insert.setString(6, batch.sourceRange());
            insert.setInt(7, batch.attempt());
            insert.setLong(8, batch.fence());
            insert.setLong(9, batch.recordCount());
            insert.setLong(10, batch.objectCount());
            insert.setLong(11, batch.byteCount());
            insert.setBytes(12, batch.orderedSha256());
            insert.setBytes(13, batch.objectsSha256());
            insert.setLong(14, batch.revision());
            insert.setString(15, batchTimes.createdAt());
            insert.setString(16, batchTimes.updatedAt());
            if (insert.executeUpdate() != 1 || insert.getWarnings() != null) throw refused();
        }
        for (var copy : archive.objects()) {
            if (!copy.matchesSource(source, ownerId)) throw refused();
            approval.requireAction(AuditRetentionApproval.Action.RESTORE);
            transferRetentionRestoreObject(reader, target, sourcePrefix, targetPrefix, copy.object());
        }
        requireSameRetentionManifest(target, targetPrefix, source, archive.proof());
        requireRetentionRestoreTarget(target, approval, sourceIdentity);
        approval.requireAction(AuditRetentionApproval.Action.RESTORE);
    }

    private static void requireRetentionRestoreTarget(Connection target, AuditRetentionApproval approval,
        TenantFieldInstallInspector.Database sourceIdentity) throws SQLException {
        if (target.getAutoCommit() || target.isReadOnly() || target.getTransactionIsolation() != Connection.TRANSACTION_REPEATABLE_READ) throw refused();
        var actual = requireRetentionRestoreIdentity(target, approval.restoreTarget(), sourceIdentity);
        if (number(target, "SELECT IS_USED_LOCK('" + RETENTION_RESTORE_LOCK + "')") != actual.connectionId()) throw refused();
        requireRetentionDatabaseAccount(target, approval.restoreTarget().writerAccount());
    }

    private static Database requireRetentionRestoreIdentity(Connection connection, AuditRetentionApproval.RestoreTarget permitted,
        TenantFieldInstallInspector.Database sourceIdentity) throws SQLException {
        String url = connection.getMetaData().getURL();
        if (!permitted.jdbcUrl().equals(url) || TenantFieldInstallInspector.JDBC_URL.equals(url)) throw refused();
        var actual = readDatabaseIdentity(connection);
        if (!permitted.database().equals(actual.database()) || sourceIdentity.serverUuid().equals(actual.database().serverUuid())
            || !sourceIdentity.version().equals(actual.database().version())) throw refused();
        return actual;
    }

    private static void requireRetentionDatabaseAccount(Connection connection, String expected) throws SQLException {
        try (var statement = connection.createStatement(); var rows = statement.executeQuery("SELECT CURRENT_USER()")) {
            if (!rows.next() || !expected.equals(rows.getString(1)) || rows.next()
                || rows.getWarnings() != null || statement.getWarnings() != null) throw refused();
        }
    }

    /** 隔离副本提交后使用另一个只读账号读取实际目标，供正式恢复收据生成。 */
    private static VerifiedRetentionArchive readRestoredRetentionArchive(Connection targetReader,
        PlatformCreationArchivePrefetcher.SourceTable source, long ownerId, String tenantCode,
        AuditRetentionApproval approval, Map<String, String> approvedStructures, VerifiedRetentionArchive original) throws Exception {
        requireRetentionReadConnection(targetReader);
        requireRetentionReadConnection(original.reader());
        if (targetReader == original.reader()) throw refused();
        approval.requireAction(AuditRetentionApproval.Action.VERIFY);
        var sourceIdentity = database(original.reader()).database();
        approval.requireDatabase(sourceIdentity);
        approval.requireResumeBatch(original.batch(), tenantCode);
        var permitted = approval.restoreTarget();
        requireRetentionRestoreIdentity(targetReader, permitted, sourceIdentity);
        requireRetentionDatabaseAccount(targetReader, permitted.readerAccount());
        String targetPrefix = retentionReadPrefix(targetReader, source, ownerId, tenantCode);
        requireRetentionStructures(targetReader, targetPrefix, source, approvedStructures);
        var jdbc = new JdbcTemplate(new SingleConnectionDataSource(targetReader, true));
        jdbc.setIgnoreWarnings(false);
        var sourceBatch = original.batch();
        var targetBatch = retentionBatch(jdbc, "`" + targetPrefix + "audit_archive_batch`", sourceBatch.batchId(), source,
            sourceBatch.snapshotId(), false);
        PlatformCreationArchiveVerification.requirePendingBatch(targetBatch, source, ownerId);
        if (!"VERIFIED".equals(targetBatch.stage()) || !sourceBatch.batchId().equals(targetBatch.batchId())
            || !MessageDigest.isEqual(sourceBatch.snapshotId(), targetBatch.snapshotId())
            || !sourceBatch.attempt().equals(targetBatch.attempt()) || !sourceBatch.fence().equals(targetBatch.fence())
            || !sourceBatch.revision().equals(targetBatch.revision()) || !sourceBatch.rangeDigest().equals(targetBatch.rangeDigest())
            || targetBatch.verificationReference() != null) throw new ArchiveReadbackRejected();
        requireNoRetentionRestorePins(targetReader, targetPrefix, targetBatch.batchId());
        var restored = readRetentionArchiveRows(targetReader, targetPrefix, source, ownerId, tenantCode, targetBatch);
        if (!MessageDigest.isEqual(original.proof().objectsSha256(), restored.proof().objectsSha256())
            || !MessageDigest.isEqual(original.proof().orderedSha256(), restored.proof().orderedSha256())
            || original.proof().recordCount() != restored.proof().recordCount()
            || original.proof().objectCount() != restored.proof().objectCount()
            || original.proof().byteCount() != restored.proof().byteCount()) throw new ArchiveReadbackRejected();
        approval.requireAction(AuditRetentionApproval.Action.VERIFY);
        return restored;
    }

    private static void lockEmptyRetentionRestoreTarget(Connection target, String prefix) throws SQLException {
        for (String table : List.of("batch", "object", "index", "pin")) {
            try (var statement = target.createStatement(); var rows = statement.executeQuery(
                "SELECT 1 FROM `" + prefix + "audit_archive_" + table + "` LIMIT 1 FOR UPDATE NOWAIT")) {
                if (rows.next() || rows.getWarnings() != null || statement.getWarnings() != null) throw refused();
            }
        }
    }

    private static void requireNoRetentionRestorePins(Connection reader, String prefix, long batchId) throws SQLException {
        String sql = "SELECT 1 FROM `" + prefix + "audit_archive_pin` p JOIN `" + prefix
            + "audit_archive_object` o ON o.object_id=p.object_id WHERE o.batch_id=? LIMIT 1";
        try (var statement = reader.prepareStatement(sql)) {
            statement.setLong(1, batchId);
            try (var rows = statement.executeQuery()) {
                if (rows.next() || rows.getWarnings() != null || statement.getWarnings() != null) throw refused();
            }
        }
    }

    private static RetentionRowTimes retentionRowTimes(Connection reader, String table, String idColumn, long id) throws SQLException {
        try (var statement = reader.prepareStatement("SELECT CAST(create_time AS CHAR),CAST(update_time AS CHAR) FROM " + table
            + " WHERE " + idColumn + "=?")) {
            statement.setLong(1, id);
            try (var rows = statement.executeQuery()) {
                if (!rows.next()) throw refused();
                var times = retentionRowTimes(rows, 1, 2);
                if (rows.next() || rows.getWarnings() != null || statement.getWarnings() != null) throw refused();
                return times;
            }
        }
    }

    private static RetentionRowTimes retentionRowTimes(ResultSet rows, int createdColumn, int updatedColumn) throws SQLException {
        String created = rows.getString(createdColumn);
        String updated = rows.getString(updatedColumn);
        if (created == null || updated == null) throw refused();
        return new RetentionRowTimes(created, updated);
    }

    private static void transferRetentionRestoreObject(Connection reader, Connection target, String sourcePrefix,
        String targetPrefix, PlatformCreationArchiveMapper.ArchiveObject object) throws Exception {
        var createdAt = new ArrayList<String>();
        var indices = readRetentionIndices(reader, sourcePrefix, object, createdAt);
        String sourceTable = "`" + sourcePrefix + "audit_archive_object`";
        String sql = "SELECT object_payload,CAST(create_time AS CHAR),CAST(update_time AS CHAR) FROM " + sourceTable + " WHERE object_id=?";
        try (var statement = reader.prepareStatement(sql, ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY)) {
            statement.setLong(1, object.objectId());
            statement.setFetchSize(Integer.MIN_VALUE);
            try (var rows = statement.executeQuery()) {
                if (!rows.next()) throw refused();
                var times = retentionRowTimes(rows, 2, 3);
                var hash = PlatformAuditIdentityComparison.sha256();
                var raw = rows.getBinaryStream(1);
                if (raw == null) throw refused();
                try (var body = new java.security.DigestInputStream(raw, hash)) {
                    insertRetentionObject(target, "`" + targetPrefix + "audit_archive_object`", object, body, times);
                    if (body.read() != -1 || !MessageDigest.isEqual(hash.digest(), object.objectSha256())) throw refused();
                }
                if (rows.next() || rows.getWarnings() != null || statement.getWarnings() != null) throw refused();
            }
        }
        insertRetentionIndices(target, targetPrefix, indices, createdAt);
    }

    private static final String RETENTION_OBJECT_COLUMNS = "object_id,batch_id,batch_object_ordinal,object_version,object_size,"
        + "object_sha256,record_count,index_sha256,status,revision,delete_epoch,accepting_pins";

    private static PlatformCreationArchiveMapper.ArchiveObject retentionObjectMetadata(ResultSet rows) throws SQLException {
        return new PlatformCreationArchiveMapper.ArchiveObject(rows.getLong("object_id"), rows.getLong("batch_id"),
            rows.getLong("batch_object_ordinal"), rows.getBytes("object_version"), rows.getLong("object_size"),
            rows.getBytes("object_sha256"), rows.getLong("record_count"), rows.getBytes("index_sha256"), rows.getString("status"),
            rows.getLong("revision"), rows.getLong("delete_epoch"), rows.getInt("accepting_pins"));
    }

    private static List<PlatformCreationArchiveMapper.IndexRow> readRetentionIndices(Connection reader, String tablePrefix,
        PlatformCreationArchiveMapper.ArchiveObject expected) throws SQLException {
        return readRetentionIndices(reader, tablePrefix, expected, null);
    }

    private static List<PlatformCreationArchiveMapper.IndexRow> readRetentionIndices(Connection reader, String tablePrefix,
        PlatformCreationArchiveMapper.ArchiveObject expected, List<String> createdAt) throws SQLException {
        var indices = new ArrayList<PlatformCreationArchiveMapper.IndexRow>();
        String indexSql = "SELECT source_domain,owner_id,source_table,event_id,batch_id,object_id,object_version,"
            + "object_ordinal,occurred_at_iso,module_code,action_type,operator_user_id,source_namespace,source_event_key,"
            + "source_subevent_present,source_subevent_key,source_identity_hash,revision,CAST(create_time AS CHAR) created_at FROM `"
            + tablePrefix + "audit_archive_index` WHERE object_id=? ORDER BY object_ordinal LIMIT ?";
        try (var statement = reader.prepareStatement(indexSql)) {
            statement.setLong(1, expected.objectId());
            statement.setLong(2, Math.addExact(expected.recordCount(), 1L));
            try (var rows = statement.executeQuery()) {
                while (rows.next()) {
                    if (indices.size() >= expected.recordCount()) throw new ArchiveReadbackRejected();
                    indices.add(new PlatformCreationArchiveMapper.IndexRow(rows.getString("source_domain"), rows.getLong("owner_id"),
                        rows.getString("source_table"), rows.getLong("event_id"), rows.getLong("batch_id"), rows.getLong("object_id"),
                        rows.getBytes("object_version"), rows.getLong("object_ordinal"), rows.getString("occurred_at_iso"),
                        rows.getString("module_code"), rows.getString("action_type"), rows.getObject("operator_user_id", Long.class),
                        rows.getBytes("source_namespace"), rows.getBytes("source_event_key"), rows.getObject("source_subevent_present", Integer.class),
                        rows.getBytes("source_subevent_key"), rows.getBytes("source_identity_hash"), rows.getLong("revision"),
                        null, null, expected.batchObjectOrdinal()));
                    if (createdAt != null) {
                        String time = rows.getString("created_at");
                        if (time == null) throw refused();
                        createdAt.add(time);
                    }
                }
                if (rows.getWarnings() != null || statement.getWarnings() != null) throw refused();
                if (indices.size() != expected.recordCount()) throw new ArchiveReadbackRejected();
            }
        }
        return List.copyOf(indices);
    }

    /** 按原批次前序提交复制核验。正文反读已在事务外完成，本段仅重核固定声明和索引。 */
    private static long markRetentionBatchVerified(Connection writer, PlatformCreationArchivePrefetcher.SourceTable source,
        String tenantCode, AuditRetentionApproval approval, PlatformCreationArchiveMapper.Batch authorized,
        PlatformCreationArchiveVerification.VerifiedBatchCopy proof) throws Exception {
        if (source == null || approval == null || proof == null
            || !source.code().equals(proof.sourceTable()) || !source.auditDomain().equals(proof.sourceDomain())
            || !Set.of("COPYING", "VERIFIED").contains(proof.stage())) throw refused();
        PlatformCreationArchiveVerification.requirePendingBatch(authorized, source, proof.ownerId());
        boolean startsCopy = "PREPARING".equals(authorized.stage());
        var expectedStage = startsCopy ? "COPYING" : authorized.stage();
        long expectedCopyRevision = startsCopy ? Math.incrementExact(authorized.revision()) : authorized.revision();
        if (!expectedStage.equals(proof.stage()) || proof.revision() != expectedCopyRevision || authorized.batchId() != proof.batchId()
            || authorized.recordCount() != proof.recordCount() || authorized.attempt() != proof.attempt() || authorized.fence() != proof.fence()
            || !authorized.rangeDigest().equals(proof.rangeDigest()) || !MessageDigest.isEqual(authorized.snapshotId(), proof.snapshotId())
            || !MessageDigest.isEqual(authorized.orderedSha256(), proof.orderedSha256())) throw refused();
        approval.requireAction(AuditRetentionApproval.Action.VERIFY);
        requireRetentionWriteConnection(writer, approval);
        String tablePrefix = retentionReadPrefix(writer, source, proof.ownerId(), tenantCode);
        String table = "`" + tablePrefix + "audit_archive_batch`";
        String lockSql = "SELECT stage,revision,object_count,byte_count,objects_sha256,CAST(source_range AS CHAR) source_range FROM " + table
            + " WHERE batch_id=? AND source_domain=? AND owner_id=? AND source_table=? AND snapshot_id=?"
            + " AND BINARY SHA2(CAST(source_range AS CHAR),256)=BINARY LOWER(?) AND ordered_sha256=? AND record_count=?"
            + " AND schema_version=1 AND attempt=? AND fence=? AND first_confirmed_at IS NULL AND verification_reference IS NULL FOR UPDATE";
        boolean alreadyVerified;
        long verifiedRevision = "COPYING".equals(proof.stage()) ? Math.incrementExact(proof.revision()) : proof.revision();
        try (var statement = writer.prepareStatement(lockSql)) {
            statement.setLong(1, proof.batchId());
            statement.setString(2, proof.sourceDomain());
            statement.setLong(3, proof.ownerId());
            statement.setString(4, proof.sourceTable());
            statement.setBytes(5, proof.snapshotId());
            statement.setString(6, proof.rangeDigest());
            statement.setBytes(7, proof.orderedSha256());
            statement.setLong(8, proof.recordCount());
            statement.setInt(9, proof.attempt());
            statement.setLong(10, proof.fence());
            try (var rows = statement.executeQuery()) {
                if (!rows.next()) throw refused();
                String stage = rows.getString("stage");
                long revision = rows.getLong("revision");
                Long objects = rows.getObject("object_count", Long.class);
                Long bytes = rows.getObject("byte_count", Long.class);
                byte[] objectHash = rows.getBytes("objects_sha256");
                alreadyVerified = "VERIFIED".equals(stage);
                if (alreadyVerified) {
                    if (revision != verifiedRevision || !Long.valueOf(proof.objectCount()).equals(objects)
                        || !Long.valueOf(proof.byteCount()).equals(bytes) || !MessageDigest.isEqual(proof.objectsSha256(), objectHash))
                        throw refused();
                } else if (!"COPYING".equals(stage) || !"COPYING".equals(proof.stage()) || revision != proof.revision()
                    || objects != null || bytes != null || objectHash != null) throw refused();
                approval.requireBatch(proof.batchId(), proof.sourceDomain(), proof.ownerId(), proof.sourceTable(), tenantCode,
                    proof.snapshotId(), proof.attempt(), proof.fence(), authorized.revision(), proof.recordCount(), rows.getString("source_range"));
                if (rows.next() || rows.getWarnings() != null || statement.getWarnings() != null) throw refused();
            }
        }
        requireSameRetentionManifest(writer, tablePrefix, source, proof);
        approval.requireAction(AuditRetentionApproval.Action.VERIFY);
        if (alreadyVerified) return verifiedRevision;

        String update = "UPDATE " + table + " SET stage='VERIFIED',object_count=?,byte_count=?,objects_sha256=?,revision=?"
            + " WHERE batch_id=? AND stage='COPYING' AND attempt=? AND fence=? AND revision=? AND first_confirmed_at IS NULL";
        try (var statement = writer.prepareStatement(update)) {
            statement.setLong(1, proof.objectCount());
            statement.setLong(2, proof.byteCount());
            statement.setBytes(3, proof.objectsSha256());
            statement.setLong(4, verifiedRevision);
            statement.setLong(5, proof.batchId());
            statement.setInt(6, proof.attempt());
            statement.setLong(7, proof.fence());
            statement.setLong(8, proof.revision());
            if (statement.executeUpdate() != 1 || statement.getWarnings() != null) throw refused();
        }
        return verifiedRevision;
    }

    private static void requireRetentionWriteConnection(Connection writer, AuditRetentionApproval approval) throws Exception {
        if (writer.getAutoCommit() || writer.isReadOnly() || writer.getTransactionIsolation() != Connection.TRANSACTION_READ_COMMITTED
            || !TenantFieldInstallInspector.JDBC_URL.equals(writer.getMetaData().getURL())) throw refused();
        var actual = database(writer);
        approval.requireDatabase(actual.database());
        if (number(writer, "SELECT IS_USED_LOCK('" + LOCK + "')") != actual.connectionId()) throw refused();
    }

    private static void requireSameRetentionManifest(Connection writer, String tablePrefix,
        PlatformCreationArchivePrefetcher.SourceTable source, PlatformCreationArchiveVerification.VerifiedBatchCopy proof)
        throws SQLException {
        var objects = new ArrayList<PlatformCreationArchiveMapper.ArchiveObject>();
        var objectsDigest = PlatformCreationArchiveVerification.digest();
        long bytes = 0;
        long events = 0;
        String sql = "SELECT " + RETENTION_OBJECT_COLUMNS + ",OCTET_LENGTH(object_payload) payload_bytes FROM `"
            + tablePrefix + "audit_archive_object` WHERE batch_id=? ORDER BY batch_object_ordinal FOR UPDATE";
        try (var statement = writer.prepareStatement(sql)) {
            statement.setLong(1, proof.batchId());
            try (var rows = statement.executeQuery()) {
                while (rows.next()) {
                    var object = retentionObjectMetadata(rows);
                    PlatformCreationArchiveVerification.requireObject(object);
                    if (objects.size() >= proof.objectCount() || object.batchObjectOrdinal() != objects.size()
                        || object.recordCount() <= 0 || !"COPYING".equals(object.status()) || object.revision() != 0
                        || object.deleteEpoch() != 0 || object.acceptingPins() != 0
                        || rows.getLong("payload_bytes") != object.objectSize() || rows.wasNull()) throw refused();
                    PlatformCreationArchiveVerification.objectParts(objectsDigest, object);
                    bytes = Math.addExact(bytes, object.objectSize());
                    events = Math.addExact(events, object.recordCount());
                    if (events > proof.recordCount() || bytes > proof.byteCount()) throw refused();
                    objects.add(object);
                }
                if (rows.getWarnings() != null || statement.getWarnings() != null) throw refused();
            }
        }
        if (objects.size() != proof.objectCount() || events != proof.recordCount() || bytes != proof.byteCount()
            || !MessageDigest.isEqual(objectsDigest.digest(), proof.objectsSha256())) throw refused();
        var ordered = PlatformCreationArchiveVerification.digest();
        for (var object : objects) {
            var indexDigest = PlatformCreationArchiveVerification.digest();
            long ordinal = 0;
            for (var index : readRetentionIndices(writer, tablePrefix, object)) {
                if (!proof.sourceDomain().equals(index.sourceDomain()) || proof.ownerId() != index.ownerId()
                    || !proof.sourceTable().equals(index.sourceTable()) || proof.batchId() != index.batchId()
                    || !java.util.Arrays.equals(object.objectVersion(), index.objectVersion()) || index.objectOrdinal() != ordinal++
                    || index.revision() != 0) throw refused();
                PlatformCreationArchiveVerification.indexParts(indexDigest, index);
                PlatformCreationArchiveVerification.orderedParts(ordered, source, proof.ownerId(), index.eventId());
            }
            if (!MessageDigest.isEqual(indexDigest.digest(), object.indexSha256())) throw refused();
        }
        if (!MessageDigest.isEqual(ordered.digest(), proof.orderedSha256())) throw refused();
        requireRetentionIndexCount(writer, tablePrefix, proof.batchId(), proof.recordCount());
    }

    private static void requireRetentionIndexCount(Connection writer, String tablePrefix, long batchId, long eventCount) throws SQLException {
        try (var statement = writer.prepareStatement("SELECT COUNT(*) FROM `" + tablePrefix + "audit_archive_index` WHERE batch_id=?")) {
            statement.setLong(1, batchId);
            try (var rows = statement.executeQuery()) {
                boolean correct = rows.next() && rows.getLong(1) == eventCount && !rows.wasNull() && !rows.next();
                if (rows.getWarnings() != null || statement.getWarnings() != null) throw refused();
                if (!correct) throw new ArchiveReadbackRejected();
            }
        }
    }

    private static String retentionReadPrefix(Connection reader, PlatformCreationArchivePrefetcher.SourceTable source,
        long ownerId, String tenantCode) throws SQLException {
        if (source == null || ownerId <= 0) throw refused();
        if (source != PlatformCreationArchivePrefetcher.SourceTable.TENANT_EVENT) {
            if (ownerId != 1 || tenantCode != null) throw refused();
            return "platform_";
        }
        TenantCodeValidator.requireValid(tenantCode);
        if ("system".equalsIgnoreCase(tenantCode)) throw refused();
        String sql = "SELECT r.tenant_code FROM fms_tenant_identity_registry r"
            + " LEFT JOIN tenant t ON t.id=r.tenant_id"
            + " LEFT JOIN fms_tenant_lifecycle_fence f ON f.tenant_id=r.tenant_id"
            + " WHERE r.tenant_id=? AND BINARY r.tenant_code=BINARY ?"
            + " AND ((r.retired_at IS NULL AND BINARY t.tenant_code=BINARY r.tenant_code"
            + " AND BINARY f.tenant_code=BINARY r.tenant_code AND BINARY f.status=BINARY t.status"
            + " AND BINARY t.status IN ('enabled','disabled') AND BINARY f.fence_key=BINARY CONCAT('tenant:',r.tenant_code)"
            + " AND NOT EXISTS (SELECT 1 FROM fms_tenant_identity_registry a WHERE a.tenant_id<>r.tenant_id"
            + " AND BINARY LOWER(a.tenant_code)=BINARY LOWER(r.tenant_code) AND a.retired_at IS NULL))"
            + " OR (r.retired_at IS NOT NULL AND t.id IS NULL AND f.tenant_id IS NULL"
            + " AND NOT EXISTS (SELECT 1 FROM fms_tenant_identity_registry a WHERE a.tenant_id<>r.tenant_id"
            + " AND BINARY LOWER(a.tenant_code)=BINARY LOWER(r.tenant_code))"
            + " AND NOT EXISTS (SELECT 1 FROM tenant a WHERE BINARY LOWER(a.tenant_code)=BINARY LOWER(r.tenant_code))"
            + " AND NOT EXISTS (SELECT 1 FROM fms_tenant_lifecycle_fence a"
            + " WHERE BINARY LOWER(a.tenant_code)=BINARY LOWER(r.tenant_code))))";
        try (var statement = reader.prepareStatement(sql)) {
            statement.setLong(1, ownerId);
            statement.setString(2, tenantCode);
            try (var rows = statement.executeQuery()) {
                if (!rows.next() || !tenantCode.equals(rows.getString(1)) || rows.next()
                    || rows.getWarnings() != null || statement.getWarnings() != null) throw refused();
            }
        }
        return tenantCode.toLowerCase(Locale.ROOT) + "_";
    }

    private static void backup(String phase, Path receipt) throws Exception {
        var process = new ProcessBuilder(POWERSHELL.toString(), "-NoProfile", "-NonInteractive", "-File",
            ROOT.resolve("scripts/backup-test-database.ps1").toString(), "-Phase", phase, "-ReceiptPath", receipt.toString(),
            "-ConfirmedQuietWindow").redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD);
        if ("Guard".equals(phase) && ALLOW_IDLE_EMPTY_EVENT_SCHEDULER.get()) {
            process.command().add("-" + IDLE_EMPTY_EVENT_SCHEDULER);
        }
        process.environment().remove("MYSQL_PWD");
        process.environment().remove("FMS_FUND_BANK_ACCOUNT_ACTIVE_KEY_VERSION");
        process.environment().remove("FMS_FUND_BANK_ACCOUNT_KEYS");
        process.environment().remove("FMS_FUND_BANK_ACCOUNT_HMAC_KEY");
        Process child = process.start();
        if (!child.waitFor(300, TimeUnit.SECONDS)) {
            child.destroyForcibly(); child.waitFor(5, TimeUnit.SECONDS); throw refused();
        }
        if (child.exitValue() != 0) throw refused();
    }

    private static void requireLocalReceipt(Path receipt, Path plan) throws Exception {
        if (!Files.isRegularFile(receipt) || Files.isSymbolicLink(receipt) || !receipt.getFileName().toString().equals("receipt.json")
                || !receipt.getParent().equals(plan.getParent()) || !plan.getFileName().toString().matches("audit-upgrade-plan-[a-f0-9]{32}[.]json")
                || !receipt.toRealPath().equals(receipt) || !receipt.getParent().toRealPath().equals(receipt.getParent())
                || Files.isSymbolicLink(plan) || Files.exists(plan) && !plan.toRealPath().equals(plan)) throw refused();
    }

    private static String sha(byte[] value) throws Exception {
        return HexFormat.of().withUpperCase().formatHex(MessageDigest.getInstance("SHA-256").digest(value));
    }

    private static String fileSha(Path path) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (var input = Files.newInputStream(path)) {
            byte[] buffer = new byte[65536]; int read;
            while ((read = input.read(buffer)) != -1) digest.update(buffer, 0, read);
        }
        return HexFormat.of().withUpperCase().formatHex(digest.digest());
    }

    private static String toolBinding() throws Exception {
        return toolBinding(false);
    }
    private static String toolBinding(boolean bank) throws Exception {
        for (String name : List.of("JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS", "CLASSPATH",
                "LOADER_PATH", "LOADER_HOME", "LOADER_CONFIG_LOCATION", "LOADER_MAIN", "LOADER_SYSTEM", "LOADER_ARGS")) {
            if (System.getenv(name) != null) throw refused();
        }
        requireFixedJavaRuntime();
        if (!JAR.toRealPath().equals(Path.of(System.getProperty("java.class.path")).toRealPath())
                || !TenantAuditUpgradeCommand.class.getName().equals(System.getProperty("loader.main"))
                || System.getProperty("loader.path") != null || System.getProperty("loader.config.location") != null) throw refused();
        return toolFilesBinding(bank);
    }

    private static void requireFixedJavaRuntime() throws Exception {
        String executable = ProcessHandle.current().info().command().orElseThrow();
        if (Runtime.version().feature() != 21 || !JAVA.toRealPath().equals(Path.of(executable).toRealPath())) throw refused();
    }

    private static String toolFilesBinding(boolean bank) throws Exception {
        return sha(("TENANT_AUDIT_INSTALL_V1|" + fileSha(JAR) + "|" + fileSha(JAVA)
            + "|" + fileSha(POWERSHELL)
            + "|" + fileSha(ROOT.resolve("scripts/backup-test-database.ps1"))
            + "|" + fileSha(ROOT.resolve("scripts/test-db-credential-store.ps1"))
            + "|" + fileSha(ROOT.resolve("scripts/upgrade-tenant-audit.ps1"))
            + (bank ? "|" + fileSha(ROOT.resolve("scripts/external-signing-master-key-store.ps1")) : "")).getBytes(StandardCharsets.UTF_8));
    }

    private static SQLException refused() { return new SQLException("TENANT_AUDIT_UPGRADE_REJECTED", "FMS01", 0); }

    /** 仅原固定身份迁移入口能构造；绑定当前连接、线程、受控停写窗口与原计划。 */
    public static final class IdentityMigrationProof implements AutoCloseable {
        private final Connection connection;private final GuardWatch watch;private final long connectionId,previousConnectionId;
        private final Path planPath,receiptPath,privateKeepPath;private final String planSha,receiptSha,privateKeepSha;
        private final TenantTableGroupProvisioner tableOwner;private final String catalogSha,toolSha;
        private final Thread owner=Thread.currentThread();private boolean active=true;
        private IdentityMigrationProof(Connection connection,GuardWatch watch,long connectionId,long previousConnectionId,
                Path planPath,String planSha,Path receiptPath,String receiptSha,TenantTableGroupProvisioner tableOwner,String catalogSha,String toolSha,
                Path privateKeepPath,String privateKeepSha) {
            this.connection=connection;this.watch=watch;this.connectionId=connectionId;this.previousConnectionId=previousConnectionId;
            this.planPath=planPath;this.planSha=planSha;this.receiptPath=receiptPath;this.receiptSha=receiptSha;
            this.tableOwner=tableOwner;this.catalogSha=catalogSha;this.toolSha=toolSha;
            this.privateKeepPath=privateKeepPath;this.privateKeepSha=privateKeepSha;
        }
        public void requireCurrent(Connection expected) {
            try {
                if(!active || owner!=Thread.currentThread() || expected!=connection)throw refused();
                requireProtectedIdentitySidecar(receiptPath,privateKeepPath);
                if(connection.isClosed() || connection.getAutoCommit() || connection.isReadOnly() || Files.isSymbolicLink(planPath)
                        || Files.isSymbolicLink(receiptPath) || Files.isSymbolicLink(privateKeepPath)
                        || !planSha.equals(sha(Files.readAllBytes(planPath)))
                        || !receiptSha.equals(sha(Files.readAllBytes(receiptPath)))
                        || !privateKeepSha.equals(sha(Files.readAllBytes(privateKeepPath)))
                        || !catalogSha.equals(tableOwner.currentCatalogSha256()) || !toolSha.equals(toolBinding()))throw refused();
                watch.requireHealthy();quiet(connection,connectionId,watch.monitorId(),connectionId);watch.requireHealthy();
            } catch(Exception failure){throw new IllegalStateException("身份迁移原受控窗口不可核");}
        }
        public boolean previousTerminated() {
            requireCurrent(connection);
            try {
                return previousConnectionId>0 && previousConnectionId!=connectionId
                    && number(connection,"SELECT COUNT(*) FROM information_schema.processlist WHERE ID="+previousConnectionId)==0
                    && number(connection,"SELECT COUNT(*) FROM information_schema.innodb_trx WHERE trx_mysql_thread_id="+previousConnectionId)==0;
            } catch(Exception failure){return false;}
        }
        @Override public void close(){active=false;}
        @Override public String toString(){return "身份迁移原受控窗口";}
    }

    /** 持续采样辅助连接、事务、服务端口和具名锁；任何未知窗口保留不可覆盖的拒绝标记。 */
    private static final class GuardWatch implements AutoCloseable {
        private final Connection monitor;
        private final long monitorId;
        private final long ownerId;
        private final Path journal;
        private final Path activeWindow;
        private final boolean allowIdleScheduler;
        private final AtomicBoolean running = new AtomicBoolean(true);
        private final AtomicBoolean unsafe = new AtomicBoolean(false);
        private final AtomicBoolean stoppedNormally = new AtomicBoolean(false);
        private final AtomicLong lastGood = new AtomicLong();
        private final Thread thread;
        GuardWatch(Connection monitor, long monitorId, long ownerId, Path journal) throws Exception {
            if (monitor == null || monitorId <= 0 || ownerId <= 0 || monitorId == ownerId) throw refused();
            this.monitor = monitor; this.monitorId = monitorId; this.ownerId = ownerId; this.journal = journal;
            allowIdleScheduler = ALLOW_IDLE_EMPTY_EVENT_SCHEDULER.get();
            quiet(monitor, monitorId, ownerId, ownerId, allowIdleScheduler);
            activeWindow = journal.resolveSibling(journal.getFileName().toString() + ".active-window");
            Files.writeString(activeWindow, "AUDIT_WINDOW_OPEN", StandardCharsets.US_ASCII,
                StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, StandardOpenOption.SYNC);
            lastGood.set(System.nanoTime());
            thread = new Thread(this::observe, "tenant-audit-quiet-watch");
            thread.setDaemon(true); thread.start();
        }
        long monitorId() { return monitorId; }
        private void observe() {
            while (running.get()) {
                try {
                    synchronized (monitor) {
                        quiet(monitor, monitorId, ownerId, ownerId, allowIdleScheduler);
                    }
                    lastGood.set(System.nanoTime());
                    Thread.sleep(100);
                } catch (InterruptedException stopped) {
                    if (running.get()) markUnsafe();
                    else stoppedNormally.set(true);
                    return;
                } catch (Throwable failure) {
                    markUnsafe(); return;
                }
            }
            stoppedNormally.set(true);
        }
        void requireHealthy() throws Exception {
            if (unsafe.get() || !thread.isAlive() || System.nanoTime() - lastGood.get() > TimeUnit.SECONDS.toNanos(5)) {
                markUnsafe(); throw refused();
            }
        }
        private void markUnsafe() {
            unsafe.set(true);
            try {
                Path marker = journal.resolve("unsafe-window.json");
                if (!Files.exists(marker)) Files.writeString(marker, "{\"kind\":\"AUDIT_QUIET_WINDOW_UNKNOWN\"}", StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, StandardOpenOption.SYNC);
            } catch (Exception ignored) { /* 不把日志写入失败当成窗口安全。 */ }
        }
        @Override public void close() throws Exception {
            running.set(false); thread.interrupt(); thread.join(5000);
            if (thread.isAlive() || unsafe.get() || !stoppedNormally.get()
                    || System.nanoTime() - lastGood.get() > TimeUnit.SECONDS.toNanos(5)) { markUnsafe(); throw refused(); }
            // 仅本进程在监控健康关闭后移除自己创建的在途标记；异常退出留下的标记阻止自动续跑。
            if (Files.isSymbolicLink(activeWindow)
                    || !"AUDIT_WINDOW_OPEN".equals(Files.readString(activeWindow, StandardCharsets.US_ASCII))) throw refused();
            Files.delete(activeWindow);
        }
    }

    private static List<String> noticeSteps(NoticeTarget target) {
        var operations=new ArrayList<String>();
        if(!target.noticeInstalled()) operations.addAll(List.of("INTENT","RECEIPT","CHANNEL","ATTEMPT","HISTORY","NOTICE_VERSION"));
        if(!target.voucherInstalled()) operations.addAll(List.of("VOUCHER","VOUCHER_TEMPLATE","VOUCHER_VERSION"));
        if(target.wecomOrigin()!=WecomOrigin.INSTALLED) operations.addAll(List.of("WECOM","WECOM_VERSION"));
        if(!target.commandInstalled())operations.addAll(List.of("PERIOD_COMMAND","PERIOD_COMMAND_VERSION"));
        if(!target.roleInstalled())operations.add("ROLE");
        if(target.roleRevisions().stream().anyMatch(row -> row.previousRevision()==null))operations.add("ROLE_BASELINE");
        if(!target.roleInstalled())operations.add("ROLE_VERSION");
        if(!target.channelPreferenceInstalled())operations.addAll(List.of("CHANNEL_PREFERENCE","CHANNEL_PREFERENCE_VERSION"));
        if(!target.wecomReviewInstalled())operations.addAll(List.of("WECOM_REVIEW","WECOM_REVIEW_VERSION"));
        if(!target.wecomBudgetInstalled())operations.addAll(List.of("WECOM_BUDGET","WECOM_BUDGET_VERSION"));
        var steps=new ArrayList<String>();for(String operation:operations){steps.add(operation+"_STARTED");steps.add(operation+"_DONE");}
        return List.copyOf(steps);
    }
    private static int noticePhase(NoticeTarget target,int progress,String operation) {
        int start=noticeSteps(target).indexOf(operation+"_STARTED");
        return start<0 || progress>=start+2 ? 2 : progress<=start ? 0 : 1;
    }
    private static final class NoticeJournal {
        private final Path directory,planPath;
        private final JournalBinding binding;private final NoticePlan plan;
        private final Map<Long,NoticeTarget> targets=new HashMap<>();
        private final Map<Long,Integer> progress=new HashMap<>();
        private String previous="0".repeat(64);private int count;
        NoticeJournal(Path directory,Path planPath,JournalBinding binding,NoticePlan plan) throws Exception {
            this.directory=directory;this.planPath=planPath;this.binding=binding;this.plan=plan;
            Path saved=directory.resolve("binding.json");
            if(Files.isSymbolicLink(saved) || !binding.equals(JSON.readValue(Files.readAllBytes(saved),JournalBinding.class))) throw refused();
            for(var target:plan.targets()) if(targets.put(target.identity().id(),target)!=null) throw refused();
            List<Path> entries;try(var paths=Files.list(directory)){entries=paths.filter(path -> !"binding.json".equals(path.getFileName().toString())).sorted().toList();}
            for(Path path:entries) {
                if(!path.getFileName().toString().equals(String.format(Locale.ROOT,"event-%06d.json",++count))
                        || Files.isSymbolicLink(path) || !Files.isRegularFile(path)) throw refused();
                byte[] bytes=Files.readAllBytes(path);Event event=JSON.readValue(bytes,Event.class);
                NoticeTarget target=targets.get(event.tenantId());int index=progress.getOrDefault(event.tenantId(),0);
                if(target==null || index>=noticeSteps(target).size() || !noticeSteps(target).get(index).equals(event.step())
                        || !binding.planSha256().equals(event.planSha256()) || !previous.equals(event.previousSha256())
                        || event.connectionId()<=0 || !expectedSql(target,index).equals(event.sqlSha256())) throw refused();
                progress.put(event.tenantId(),index+1);previous=sha(bytes);
            }
        }
        void verify() throws Exception {
            if(Files.isSymbolicLink(directory) || Files.isSymbolicLink(planPath)
                    || !binding.planSha256().equals(sha(Files.readAllBytes(planPath)))) throw refused();
            var current=new NoticeJournal(directory,planPath,binding,plan);
            if(current.count!=count || !current.previous.equals(previous) || !current.progress.equals(progress)) throw refused();
        }
        int progress(long id){return progress.getOrDefault(id,0);}
        void add(NoticeTarget target,String step,long connectionId) throws Exception {
            int index=progress(target.identity().id());var steps=noticeSteps(target);
            if(index>=steps.size() || !steps.get(index).equals(step)) throw refused();
            var event=new Event(binding.planSha256(),previous,target.identity().id(),step,connectionId,expectedSql(target,index));
            byte[] bytes=JSON.writeValueAsBytes(event);
            Files.write(directory.resolve(String.format(Locale.ROOT,"event-%06d.json",++count)),bytes,
                StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE,StandardOpenOption.SYNC);
            previous=sha(bytes);progress.put(target.identity().id(),index+1);
        }
        private String expectedSql(NoticeTarget target,int index) throws Exception {
            String step=noticeSteps(target).get(index);String operation=step.substring(0,step.lastIndexOf('_'));
            String code=target.identity().tenantCode(),version=prefix(target.identity())+"schema_version";
            var notice=noticeStatements(plan.noticeSha256());var voucher=voucherStatements(plan.voucherSha256());
            var wecom=wecomStatements(plan.wecomSha256(),plan.wecomTemplateSha256());
            String sql=switch(operation) {
                case "INTENT" -> render(notice.get(0),code);case "RECEIPT" -> render(notice.get(1),code);
                case "CHANNEL" -> render(notice.get(2),code);case "ATTEMPT" -> render(notice.get(3),code);
                case "HISTORY" -> render(notice.get(5),code)+"\n"+render(notice.get(6),code);
                case "NOTICE_VERSION" -> versionInsertSql(version)+"\n"+NOTICE_VERSION+"\n"+plan.noticeSha256();
                case "VOUCHER" -> render(voucher.get(0),code);case "VOUCHER_TEMPLATE" -> render(voucher.get(1),code);
                case "VOUCHER_VERSION" -> versionUpdateSql(version)+"\n"+versionInsertSql(version)+"\n"+plan.voucherTemplateSha256()+"\n"+plan.voucherSha256();
                case "WECOM" -> render(wecom.get(target.wecomOrigin()==WecomOrigin.MISSING?1:0),code);
                case "PERIOD_COMMAND" -> render(commandStatements(plan.commandSha256()).getFirst(),code);
                case "PERIOD_COMMAND_VERSION" -> versionInsertSql(version)+"\n"+PERIOD_COMMAND_VERSION+"\n"+plan.commandSha256();
                case "ROLE" -> render(roleStatements(plan.roleSha256()).getFirst(),code);
                case "ROLE_BASELINE" -> "UPDATE `"+prefix(target.identity())+"role` SET revision=1,update_time=update_time WHERE id=? AND revision IS NULL";
                case "CHANNEL_PREFERENCE" -> render(channelPreferenceStatements(plan.channelPreferenceSha256()).getFirst(),code);
                case "CHANNEL_PREFERENCE_VERSION" -> versionInsertSql(version)+"\n"+CHANNEL_PREFERENCE_VERSION+"\n"+plan.channelPreferenceSha256();
                case "WECOM_REVIEW" -> render(wecomReviewStatements(plan.wecomReviewSha256()).getFirst(),code);
                case "WECOM_REVIEW_VERSION" -> versionInsertSql(version)+"\n"+WECOM_REVIEW_VERSION+"\n"+plan.wecomReviewSha256();
                case "WECOM_BUDGET" -> render(wecomBudgetStatements(plan.wecomBudgetSha256()).getFirst(),code);
                case "WECOM_BUDGET_VERSION" -> versionInsertSql(version)+"\n"+WECOM_BUDGET_VERSION+"\n"+plan.wecomBudgetSha256();
                case "ROLE_VERSION" -> versionInsertSql(version)+"\n"+ROLE_REVISION_VERSION+"\n"+plan.roleSha256();
                case "WECOM_VERSION" -> (target.wecomOrigin()==WecomOrigin.MISSING ? wecomSeedSql(prefix(target.identity())) : "")
                    +"\n"+versionInsertSql(version)+"\n"+WECOM_BASE_VERSION+"\n"+plan.wecomBaseSha256()
                    +"\n"+WECOM_TEMPLATE+"\n"+plan.wecomTemplateSha256()+"\n"+WECOM_VERSION+"\n"+plan.wecomSha256();
                default -> throw refused();
            };
            return sha(sql.getBytes(StandardCharsets.UTF_8));
        }
    }

    /** 1.1.33 的准备、投影和切换分别绑定计划及续执行记录。 */
    private static final class AuxiliaryRulePreparation {
        private static final String MIGRATION = TenantTableDefinitionSources.AUXILIARY_RULE_DEFINITION;
        private static final String TEMPLATE = TenantTableDefinitionSources.AUXILIARY_RULE_TEMPLATE;
        private static final String MIGRATION_SHA = "FD011BE96FA35052459CFC9CC945779BFC93EFFAF182E847A01ABEB87B04A014";
        private static final String TEMPLATE_SHA = "1C64EB48FEF185A9CA1A301A9671F7CD7A12564FFD98F713D2D5A1BAC0D729D0";
        private static final String ORIGINAL_NATIVE = "A8C8938EE3D896BD1624A7F077AF959CFA7547DC7B7F53B60364E630AC75D0E1";
        // 旧原生参照按第一条固定 ALTER 推导的中间断言，实际执行必须独立 SHOW CREATE 命中。
        private static final String PREPARED_EXPECTED = "9352CAC218A9FB37A3D1BA64F3CDA931BBFE75FE8E159E70F6B6AAC2EDA4AED6";
        private static final String COLUMNS = "rule_definition_json,rule_name_n1_key,rule_name_n1_version";
        private static final TableUpgrade DESCRIPTOR = new TableUpgrade("TENANT_AUXILIARY_RULE_PREPARATION_1_1_33",
            MIGRATION, Path.of(MIGRATION).getFileName().toString(), MIGRATION_SHA, "auxiliary-rule-preparation-journal-",
            List.of("auxiliary_rule"), List.of("PREPARE_STARTED", "PREPARE_DONE"), List.of(), List.of());
        private static final TableUpgrade NAMES = new TableUpgrade("TENANT_AUXILIARY_RULE_NAMES_1_1_33",
            MIGRATION, DESCRIPTOR.versionName(), MIGRATION_SHA, "auxiliary-rule-names-journal-",
            List.of("auxiliary_rule"), List.of("PROJECT_STARTED", "PROJECT_DONE"), List.of(), List.of());
        private static final TableUpgrade DEFINITIONS = new TableUpgrade("TENANT_AUXILIARY_RULE_DEFINITIONS_1_1_33",
            MIGRATION, DESCRIPTOR.versionName(), MIGRATION_SHA, "auxiliary-rule-definitions-journal-",
            List.of("auxiliary_rule"), List.of("PROJECT_STARTED", "PROJECT_DONE"), List.of(), List.of());
        private static final TableUpgrade CUTOVER = new TableUpgrade("TENANT_AUXILIARY_RULE_CUTOVER_1_1_33",
            MIGRATION, DESCRIPTOR.versionName(), MIGRATION_SHA, "auxiliary-rule-cutover-journal-",
            List.of("auxiliary_rule"), List.of("CUTOVER_STARTED", "CUTOVER_DONE", "VERSION_STARTED", "VERSION_DONE"),
            List.of(), List.of());

        private static TableUpgrade forMode(String mode) {
            return switch (mode) {
                case "InspectAuxiliaryRulePreparation", "ApplyAuxiliaryRulePreparation", "ResumeAuxiliaryRulePreparation" -> DESCRIPTOR;
                case "InspectAuxiliaryRuleNames", "ApplyAuxiliaryRuleNames", "ResumeAuxiliaryRuleNames" -> NAMES;
                case "InspectAuxiliaryRuleDefinitions", "ApplyAuxiliaryRuleDefinitions", "ResumeAuxiliaryRuleDefinitions" -> DEFINITIONS;
                case "InspectAuxiliaryRuleCutover", "ApplyAuxiliaryRuleCutover", "ResumeAuxiliaryRuleCutover" -> CUTOVER;
                default -> null;
            };
        }

        record Target(TableUpgradeTarget base, OriginalRows original, TenantAuxiliaryRuleProjection.Witness projection) {}
        record Plan(int formatVersion, String kind, String toolSha256, String catalogSha256, String finalNativeSha256,
                    String receiptPath, String receiptSha256, String fenceFactsSha256, String ddlSqlMode,
                    TenantFieldInstallInspector.Database database, Map<String,TenantFieldInstallInspector.Table> inventory,
                    Map<String,TenantFieldInstallInspector.KeptTable> keep, List<Target> targets) {}

        private static String preparationSql() throws Exception {
            return statements().getFirst();
        }

        private static List<String> statements() throws Exception {
            var ddl = sourceStatements(MIGRATION, MIGRATION_SHA);
            if (ddl.size() != 2 || ddl.stream().anyMatch(sql -> !sql.startsWith("ALTER TABLE `${tenant_code}_auxiliary_rule`"))) throw refused();
            return ddl;
        }

        private static Plan snapshot(Connection connection, TenantTableGroupProvisioner owner, Path receipt,
                                     String receiptSha, String tool, TableUpgradeJournal journal, TableUpgrade operation) throws Exception {
            String catalog = owner.currentCatalogSha256();
            if (!MIGRATION_SHA.equals(owner.fixedSourceSha256(MIGRATION, catalog))
                || !TEMPLATE_SHA.equals(owner.fixedSourceSha256(TEMPLATE, catalog))
                || !AuxiliaryNameUpgrade.ORIGINAL_TEMPLATE_SHA.equals(owner.fixedSourceSha256(AuxiliaryNameUpgrade.ORIGINAL_SOURCE, catalog))) throw refused();
            preparationSql();
            String reference = owner.fixedColumnUpgradeNativeShowCreate("auxiliary_rule", catalog);
            var header = REFERENCE_HEADER.matcher(reference);
            if (!header.find()) throw refused();
            String canonical = TenantTableStructure.canonicalShowCreate(reference, header.group(1));
            if (!canonical.contains("`rule_name_n1_key` longblob NOT NULL")
                || !canonical.contains("KEY `idx_rule_name_n1` (`rule_name_n1_key`(128))") || canonical.contains("UNIQUE KEY `uk_rule_name`")) throw refused();
            String finalSha = sha(canonical.getBytes(StandardCharsets.UTF_8));
            var inventory = TenantFieldInstallInspector.inventory(connection);
            var kept = new java.util.TreeSet<>(inventory.keySet());
            if (!kept.remove(AuxiliaryNameUpgrade.FENCE)) throw refused();
            var targets = new ArrayList<Target>();
            for (var identity : TenantFieldInstallInspector.identities(connection)) {
                String prefix = prefix(identity);
                String table = prefix + "auxiliary_rule";
                String versionTable = prefix + "schema_version";
                requireNative(connection, versionTable, nativeVersion(owner, catalog));
                var versions = TenantFieldInstallInspector.versions(connection, versionTable);
                String template = Path.of(TEMPLATE).getFileName().toString();
                String version = DESCRIPTOR.versionName();
                rejectCaseAliases(versions, AuxiliaryNameUpgrade.ORIGINAL_TEMPLATE, template, version);
                if (!versionSha(versions, AuxiliaryNameUpgrade.ORIGINAL_TEMPLATE, AuxiliaryNameUpgrade.ORIGINAL_TEMPLATE_SHA)) throw refused();
                String structure = AuxiliaryNameUpgrade.structureDigest(connection, table);
                int progress = journal == null ? 0 : journal.progress(identity.id());
                boolean versioned = ruleVersionsPresent(versions);
                boolean installed = versioned && (operation != CUTOVER || progress == 0);
                OriginalRows rows = null;
                TenantAuxiliaryRuleProjection.Witness projection = null;
                if (installed) {
                    if (progress != 0 || !finalSha.equals(structure)) throw refused();
                } else if (operation == CUTOVER) {
                    requireCutoverProgress(structure, finalSha, versioned, progress);
                    if (!kept.remove(table) || !kept.remove(versionTable)) throw refused();
                    rows = originalRows(connection, table, COLUMNS, "rule_id");
                    var result = TenantAuxiliaryRuleProjection.inspectPrepared(connection, prefix, rows.payload().rows());
                    if (result.pendingNames() != 0 || result.pendingDefinitions() != 0) throw refused();
                    projection = result.witness();
                    if (versioned) versions = originalVersions(versions);
                } else {
                    boolean prepared = PREPARED_EXPECTED.equals(structure);
                    if (!kept.remove(table)) throw refused();
                    if (operation != DESCRIPTOR && !prepared) throw refused();
                    if (operation == DESCRIPTOR && (!prepared && !ORIGINAL_NATIVE.equals(structure)
                        || prepared && progress == 0 || !prepared && progress == 2)) throw refused();
                    rows = originalRows(connection, table, prepared ? COLUMNS : null, "rule_id");
                    long count = rows.payload().rows();
                    if (prepared) {
                        var result = TenantAuxiliaryRuleProjection.inspectPrepared(connection, prefix, count);
                        projection = result.witness();
                        long eligible = projection.eligibleDefinitions();
                        if (operation == DEFINITIONS) {
                            if (result.pendingNames() != 0) throw refused();
                            requireProjectionProgress(result.pendingDefinitions(), eligible, progress);
                        } else {
                            if (result.pendingDefinitions() != eligible) throw refused();
                            requireProjectionProgress(result.pendingNames(), count, operation == NAMES ? progress : 0);
                        }
                    } else {
                        projection = TenantAuxiliaryRuleProjection.inspect(connection, prefix, count);
                    }
                }
                targets.add(new Target(new TableUpgradeTarget(identity, versions, installed), rows, projection));
            }
            if (targets.isEmpty()) throw refused();
            return new Plan(1, operation.kind(), tool, catalog, finalSha, receipt.toString(), receiptSha,
                AuxiliaryNameUpgrade.fenceFacts(connection), operation == CUTOVER ? AuxiliaryNameUpgrade.strictMode(connection) : null,
                database(connection).database(), inventory,
                TenantFieldInstallInspector.keep(connection, List.copyOf(kept)), List.copyOf(targets));
        }

        private static boolean ruleVersionsPresent(Map<String,TenantFieldInstallInspector.Version> versions) throws SQLException {
            String template = Path.of(TEMPLATE).getFileName().toString();
            String version = DESCRIPTOR.versionName();
            if (!versions.containsKey(template) && !versions.containsKey(version)) return false;
            if (!versionSha(versions, template, TEMPLATE_SHA) || !versionSha(versions, version, MIGRATION_SHA)) throw refused();
            return true;
        }

        private static Map<String,TenantFieldInstallInspector.Version> originalVersions(Map<String,TenantFieldInstallInspector.Version> versions) {
            var original = new TreeMap<>(versions);
            original.remove(Path.of(TEMPLATE).getFileName().toString());
            original.remove(DESCRIPTOR.versionName());
            return Map.copyOf(original);
        }

        private static void requireCutoverProgress(String structure, String finalSha, boolean versioned, int progress) throws SQLException {
            boolean prepared = PREPARED_EXPECTED.equals(structure);
            boolean complete = finalSha.equals(structure);
            boolean valid = switch (progress) {
                case 0 -> prepared && !versioned;
                case 1 -> (prepared || complete) && !versioned;
                case 2 -> complete && !versioned;
                case 3 -> complete;
                case 4 -> complete && versioned;
                default -> false;
            };
            if (!valid) throw refused();
        }

        private static void requireProjectionProgress(long pending, long count, int progress) throws SQLException {
            if (progress == 0 && pending != count || progress == 2 && pending != 0
                || progress == 1 && pending != 0 && pending != count) throw refused();
        }

        private static long pendingProjection(Connection connection, String prefix, Target target, TableUpgrade operation) {
            var result = TenantAuxiliaryRuleProjection.inspectPrepared(connection, prefix, target.original().payload().rows());
            return operation == NAMES ? result.pendingNames() : result.pendingDefinitions();
        }

        private static void check(Connection connection, long id, TenantTableGroupProvisioner owner, Plan plan,
                                  TableUpgradeJournal journal, GuardWatch watch, TableUpgrade operation) throws Exception {
            watch.requireHealthy();
            quiet(connection, id, watch.monitorId(), id);
            journal.verify();
            Path receipt = Path.of(plan.receiptPath());
            backup("VerifyAuditBackup", receipt);
            String receiptSha = fileSha(receipt);
            if (!plan.equals(snapshot(connection, owner, receipt, receiptSha, toolBinding(), journal, operation))) throw refused();
            watch.requireHealthy();
        }

        private static void execute(Connection connection, long id, Connection monitor, long monitorId,
                                    TenantTableGroupProvisioner owner, Plan plan, String planSha, Path planPath,
                                    boolean resume, TableUpgrade operation) throws Exception {
            if (!operation.kind().equals(plan.kind()) || !monitor.getAutoCommit() || monitor.isReadOnly()) throw refused();
            if (operation == CUTOVER && !AuxiliaryNameUpgrade.strictMode(monitor).equals(plan.ddlSqlMode())) throw refused();
            monitor.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
            Path directory = planPath.resolveSibling(operation.journalPrefix() + planSha.toLowerCase(Locale.ROOT));
            var binding = new JournalBinding(1, operation.kind(), planSha, plan.toolSha256(), plan.receiptSha256(), plan.catalogSha256(),
                plan.database().serverUuid());
            if (resume) {
                if (Files.isSymbolicLink(directory) || !Files.isDirectory(directory)) throw refused();
            } else {
                Files.createDirectory(directory);
                Files.write(directory.resolve("binding.json"), JSON.writeValueAsBytes(binding),
                    StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, StandardOpenOption.SYNC);
            }
            var journal = new TableUpgradeJournal(directory, planPath, binding, plan.targets().stream().map(Target::base).toList(), operation);
            try (var watch = new GuardWatch(monitor, monitorId, id, directory)) {
                check(connection, id, owner, plan, journal, watch, operation);
                for (var target : plan.targets()) {
                    var base = target.base();
                    var identity = base.identity();
                    if (base.installed() || journal.progress(identity.id()) == operation.steps().size()) continue;
                    try {
                        synchronized (monitor) {
                            monitor.setAutoCommit(false);
                            AuxiliaryNameUpgrade.requireLockedFence(monitor, identity);
                        }
                        check(connection, id, owner, plan, journal, watch, operation);
                        if (operation == CUTOVER) {
                            finishCutover(connection, id, owner, plan, target, journal, watch);
                            continue;
                        }
                        if (journal.progress(identity.id()) == 0) journal.add(base, operation.steps().getFirst(), id);
                        String prefix = prefix(identity);
                        String table = prefix + "auxiliary_rule";
                        if (operation != DESCRIPTOR) {
                            if (pendingProjection(connection, prefix, target, operation) != 0) {
                                noticeTransaction(connection, watch, () -> {
                                    if (operation == NAMES) TenantAuxiliaryRuleProjection.projectNames(connection, prefix, target.projection());
                                    else TenantAuxiliaryRuleProjection.projectDefinitions(connection, prefix, target.projection());
                                    if (!target.original().equals(originalRows(connection, table, COLUMNS, "rule_id"))) throw refused();
                                });
                            }
                        } else if (ORIGINAL_NATIVE.equals(AuxiliaryNameUpgrade.structureDigest(connection, table))) {
                            guardedNoticeDdl(connection, preparationSql(), identity.tenantCode(), watch);
                        }
                        if (!PREPARED_EXPECTED.equals(AuxiliaryNameUpgrade.structureDigest(connection, table))) throw refused();
                        check(connection, id, owner, plan, journal, watch, operation);
                        if (operation != DESCRIPTOR && pendingProjection(connection, prefix, target, operation) != 0) throw refused();
                        journal.add(base, operation.steps().getLast(), id);
                    } finally {
                        synchronized (monitor) {
                            try {
                                monitor.rollback();
                                monitor.setAutoCommit(true);
                            } catch (Exception unknownWindow) {
                                watch.markUnsafe();
                                throw unknownWindow;
                            }
                        }
                    }
                }
                check(connection, id, owner, plan, journal, watch, operation);
            }
        }

        private static void finishCutover(Connection connection, long id, TenantTableGroupProvisioner owner, Plan plan,
                                          Target target, TableUpgradeJournal journal, GuardWatch watch) throws Exception {
            var base = target.base();
            var identity = base.identity();
            String prefix = prefix(identity);
            String table = prefix + "auxiliary_rule";
            String versionTable = prefix + "schema_version";
            if (journal.progress(identity.id()) == 0) journal.add(base, "CUTOVER_STARTED", id);
            if (journal.progress(identity.id()) == 1) {
                check(connection, id, owner, plan, journal, watch, CUTOVER);
                if (PREPARED_EXPECTED.equals(AuxiliaryNameUpgrade.structureDigest(connection, table))) {
                    guardedNoticeDdl(connection, statements().getLast(), identity.tenantCode(), watch);
                }
                if (!plan.finalNativeSha256().equals(AuxiliaryNameUpgrade.structureDigest(connection, table))) throw refused();
                check(connection, id, owner, plan, journal, watch, CUTOVER);
                journal.add(base, "CUTOVER_DONE", id);
            }
            if (journal.progress(identity.id()) == 2) {
                check(connection, id, owner, plan, journal, watch, CUTOVER);
                journal.add(base, "VERSION_STARTED", id);
            }
            check(connection, id, owner, plan, journal, watch, CUTOVER);
            stage = "VERSION";
            if (!ruleVersionsPresent(TenantFieldInstallInspector.versions(connection, versionTable))) {
                noticeTransaction(connection, watch, () -> {
                    if (!base.versions().equals(TenantFieldInstallInspector.versions(connection, versionTable))) throw refused();
                    insertNoticeVersion(connection, versionTable, Path.of(TEMPLATE).getFileName().toString(), TEMPLATE_SHA);
                    insertNoticeVersion(connection, versionTable, CUTOVER.versionName(), MIGRATION_SHA);
                    var actual = TenantFieldInstallInspector.versions(connection, versionTable);
                    if (!ruleVersionsPresent(actual) || !base.versions().equals(originalVersions(actual))) throw refused();
                });
            }
            check(connection, id, owner, plan, journal, watch, CUTOVER);
            if (!ruleVersionsPresent(TenantFieldInstallInspector.versions(connection, versionTable))) throw refused();
            journal.add(base, "VERSION_DONE", id);
        }

        private static String cutoverDigest(TableUpgradeTarget target, int index) throws Exception {
            var identity = target.identity();
            String operation = index < 2 ? render(statements().getLast(), identity.tenantCode())
                : versionInsertSql(prefix(identity) + "schema_version") + "\n" + Path.of(TEMPLATE).getFileName()
                    + "\n" + TEMPLATE_SHA + "\n" + CUTOVER.versionName() + "\n" + MIGRATION_SHA;
            return sha(operation.getBytes(StandardCharsets.UTF_8));
        }
    }

    /** 1.1.30 按原计划分阶段投影。DDL 在执行连接，企业生命周期锁在另一条同窗连接持续持有至登记提交。 */
    private static final class AuxiliaryNameUpgrade {
        private static final String ORIGINAL_SOURCE = "sql/templates/auxiliary_v1.sql";
        private static final String ORIGINAL_TEMPLATE = "auxiliary_v1.sql";
        private static final String ORIGINAL_TEMPLATE_SHA = "CE9532BC2FF99E132B0DC478F98302D3D929DCC6AD6EB661CF6835D3A06401CB";
        // 已采用的 MySQL 8.0.12 旧参照，仅按生产规则规范化物理表名和自增水位。
        private static final String ORIGINAL_NATIVE_SHA = "143184C8E3E0A5A4D100FDCF59647185F23877E3D094D6B5293CCD0078E5C343";
        // 由上述旧原生原文和第一条固定 ALTER 推导，仅作中间结构断言，不充作已采集的最终参照。
        private static final String PREPARED_EXPECTED_SHA = "4733E463F0552AB0948FD03F954D2FB6C167FF116BD2206B0628C8DEB00C4D25";
        private static final String TEMPLATE = "auxiliary_value_name_keys_v1.sql";
        private static final String TEMPLATE_SHA = "7D64AEF5B32E5F7EB890344FFC51AAC3AC1034FC9223FC42679C2A3049924D52";
        private static final String VERSION = "V1_1_30__auxiliary_value_name_keys.sql";
        private static final String MIGRATION_SHA = "1D79B4142F2A665611074C2B98CF977295F2E0DE2EA204FDF6965864C3871CFC";
        private static final String FENCE = "fms_tenant_lifecycle_fence";
        private static final TableUpgrade DESCRIPTOR = new TableUpgrade("TENANT_AUXILIARY_VALUE_NAME_KEYS_TO_1_1_30",
            TenantTableDefinitionSources.AUXILIARY_VALUE_NAME_KEYS, VERSION, MIGRATION_SHA, "auxiliary-name-keys-journal-",
            List.of("auxiliary_value"), List.of("PREPARE_STARTED", "PREPARE_DONE", "PROJECT_STARTED", "PROJECT_DONE",
            "FINAL_DDL_STARTED", "FINAL_DDL_DONE", "VERSION_STARTED", "VERSION_DONE"), List.of(), List.of());

        record Target(TableUpgradeTarget base, TenantAuxiliaryNameUpgradeRows.Witness values) {}
        record Plan(int formatVersion, String kind, String toolSha256, String catalogSha256,
                    String originalTemplateSha256, String originalNativeSha256, String templateSha256,
                    String migrationSha256, String preparedExpectedSha256, String finalNativeSha256,
                    String fenceFactsSha256, String ddlSqlMode, String receiptPath, String receiptSha256,
                    TenantFieldInstallInspector.Database database, Map<String, TenantFieldInstallInspector.Table> inventory,
                    Map<String, TenantFieldInstallInspector.KeptTable> keep, List<Target> targets) {}

        private static String finalNativeSha(TenantTableGroupProvisioner owner, String catalog) throws Exception {
            String template = TenantTableDefinitionSources.AUXILIARY_VALUE_NAME_KEYS_TEMPLATE;
            String migration = TenantTableDefinitionSources.AUXILIARY_VALUE_NAME_KEYS;
            if (!ORIGINAL_TEMPLATE_SHA.equals(owner.fixedSourceSha256(ORIGINAL_SOURCE, catalog))
                || !ORIGINAL_TEMPLATE_SHA.equals(fileSha(ROOT.resolve(ORIGINAL_SOURCE)))
                || !fileSha(ROOT.resolve(template)).equals(owner.fixedSourceSha256(template, catalog))
                || !MIGRATION_SHA.equals(owner.fixedSourceSha256(migration, catalog))) throw refused();
            requireProjectParentTemplateContinuity();
            statements();
            String sql = owner.fixedColumnUpgradeNativeShowCreate("auxiliary_value", catalog);
            var header = REFERENCE_HEADER.matcher(sql);
            if (!header.find()) throw refused();
            String expected = columnNativeBefore(TenantTableStructure.canonicalShowCreate(sql, header.group(1)), PROJECT_PARENT_UPGRADE);
            String digest = sha(expected.getBytes(StandardCharsets.UTF_8));
            if (ORIGINAL_NATIVE_SHA.equals(digest) || !expected.contains("`value_name_n1_key` longblob NOT NULL")
                || !expected.contains("UNIQUE KEY `uk_dim_value_code` (`dim_code`,`value_code`)")
                || !expected.contains("KEY `idx_dim_value_n1` (`dim_code`,`value_name_n1_key`(128))")) throw refused();
            return digest;
        }

        private static List<String> statements() throws Exception {
            var ddl = sourceStatements(DESCRIPTOR.migrationSource(), MIGRATION_SHA);
            if (ddl.size() != 2 || ddl.stream().anyMatch(sql -> !sql.startsWith("ALTER TABLE `${tenant_code}_auxiliary_value`"))) throw refused();
            return ddl;
        }

        private static void confirmPreparedDerivation(String original) throws Exception {
            String prepared = original.replace("\n  PRIMARY KEY (`value_id`),", "\n  `value_name_n1_key` longblob COMMENT '名称 N1 比较键的完整 UTF-8 字节',"
                + "\n  `value_name_n1_version` varchar(16) CHARACTER SET ascii COLLATE ascii_bin DEFAULT NULL COMMENT '名称比较算法版本',\n  PRIMARY KEY (`value_id`),")
                .replace("\n  KEY `idx_parent_group` (`parent_group_id`)\n)", "\n  KEY `idx_parent_group` (`parent_group_id`),"
                    + "\n  KEY `idx_dim_value_n1` (`dim_code`,`value_name_n1_key`(128))\n)");
            if (!PREPARED_EXPECTED_SHA.equals(sha(prepared.getBytes(StandardCharsets.UTF_8)))) throw refused();
        }

        private static boolean installed(Map<String, TenantFieldInstallInspector.Version> versions) throws Exception {
            rejectCaseAliases(versions, ORIGINAL_TEMPLATE, TEMPLATE, VERSION);
            if (!versionSha(versions, ORIGINAL_TEMPLATE, ORIGINAL_TEMPLATE_SHA)) throw refused();
            if (!versions.containsKey(TEMPLATE) && !versions.containsKey(VERSION)) return false;
            if (!versionSha(versions, TEMPLATE, TEMPLATE_SHA) || !versionSha(versions, VERSION, MIGRATION_SHA)) throw refused();
            return true;
        }

        static Plan inspect(Connection connection, TenantTableGroupProvisioner owner, Path receipt,
                            String receiptSha, String tool) throws Exception {
            String catalog = owner.currentCatalogSha256();
            String finalNative = finalNativeSha(owner, catalog);
            var inventory = TenantFieldInstallInspector.inventory(connection);
            var targets = new ArrayList<Target>();
            for (var identity : TenantFieldInstallInspector.identities(connection)) {
                String prefix = prefix(identity);
                String table = prefix + "auxiliary_value";
                String versionTable = prefix + "schema_version";
                requireNative(connection, versionTable, nativeVersion(owner, catalog));
                var versions = TenantFieldInstallInspector.versions(connection, versionTable);
                boolean installed = installed(versions);
                String actual = TenantTableStructure.canonicalShowCreate(TenantFieldInstallInspector.showCreate(connection, table), table);
                if (!(installed ? finalNative : ORIGINAL_NATIVE_SHA).equals(sha(actual.getBytes(StandardCharsets.UTF_8)))) throw refused();
                if (!installed) confirmPreparedDerivation(actual);
                var witness = installed ? TenantAuxiliaryNameUpgradeRows.inspectFinal(connection, table)
                    : TenantAuxiliaryNameUpgradeRows.inspectOriginal(connection, table);
                targets.add(new Target(new TableUpgradeTarget(identity, versions, installed), witness));
            }
            if (targets.isEmpty()) throw refused();
            return new Plan(2, DESCRIPTOR.kind(), tool, catalog, ORIGINAL_TEMPLATE_SHA,
                ORIGINAL_NATIVE_SHA, TEMPLATE_SHA, MIGRATION_SHA, PREPARED_EXPECTED_SHA, finalNative,
                fenceFacts(connection), strictMode(connection), receipt.toString(), receiptSha, database(connection).database(), inventory,
                TenantFieldInstallInspector.keep(connection, keptNames(inventory, targets)),
                List.copyOf(targets));
        }

        private static List<String> keptNames(Map<String,TenantFieldInstallInspector.Table> inventory, List<Target> targets) throws Exception {
            var keep = new java.util.TreeSet<>(inventory.keySet());
            // 持锁期间不能用 CHECKSUM TABLE 对同一围栏表另取表级读锁，改用原生结构及全字段稳定摘要逐次核对。
            if (!keep.remove(FENCE)) throw refused();
            for (var target : targets) {
                String prefix = prefix(target.base().identity());
                if (!target.base().installed() && (!keep.remove(prefix + "auxiliary_value") || !keep.remove(prefix + "schema_version"))) throw refused();
            }
            return List.copyOf(keep);
        }

        private static String operationDigest(TableUpgradeTarget target, int index) throws Exception {
            var identity = target.identity();
            String code = identity.tenantCode();
            String proof = switch (index / 2) {
                case 0 -> render(statements().getFirst(), code);
                case 1 -> "TenantAuxiliaryNameUpgradeRows.project|" + identity.id() + "|" + prefix(identity) + "auxiliary_value";
                case 2 -> render(statements().getLast(), code);
                case 3 -> identity.fenceKey() + "|" + identity.id() + "|" + versionInsertSql(prefix(identity) + "schema_version")
                    + "|" + TEMPLATE + "|" + TEMPLATE_SHA + "|" + VERSION + "|" + MIGRATION_SHA;
                default -> throw refused();
            };
            return sha(proof.getBytes(StandardCharsets.UTF_8));
        }

        private static boolean versionsApplied(Connection connection, TableUpgradeTarget target) throws Exception {
            var actual = TenantFieldInstallInspector.versions(connection, prefix(target.identity()) + "schema_version");
            if (actual.equals(target.versions())) return target.installed();
            if (target.installed() || !installed(actual)) throw refused();
            var original = new TreeMap<>(actual);
            original.remove(TEMPLATE);
            original.remove(VERSION);
            if (!original.equals(target.versions())) throw refused();
            return true;
        }

        private static String structureDigest(Connection connection, String table) throws Exception {
            String actual = TenantTableStructure.canonicalShowCreate(TenantFieldInstallInspector.showCreate(connection, table), table);
            return sha(actual.getBytes(StandardCharsets.UTF_8));
        }

        private static int state(Connection connection, Plan plan, Target target, int progress) throws Exception {
            var base = target.base();
            String table = prefix(base.identity()) + "auxiliary_value";
            String structure = structureDigest(connection, table);
            boolean versioned = versionsApplied(connection, base);
            int actual;
            TenantAuxiliaryNameUpgradeRows.Witness values;
            if (ORIGINAL_NATIVE_SHA.equals(structure) && !versioned) {
                actual = 0;
                values = TenantAuxiliaryNameUpgradeRows.inspectOriginal(connection, table);
            } else if (PREPARED_EXPECTED_SHA.equals(structure) && !versioned) {
                var prepared = TenantAuxiliaryNameUpgradeRows.inspectPrepared(connection, table);
                values = prepared.values();
                if (prepared.pendingRows() == values.rowCount()
                    && (values.rowCount() != 0 || progress < 3)) actual = 1;
                else if (prepared.pendingRows() == 0 && progress >= 3) actual = 2;
                else throw refused();
            } else if (plan.finalNativeSha256().equals(structure)) {
                actual = versioned ? 4 : 3;
                values = TenantAuxiliaryNameUpgradeRows.inspectFinal(connection, table);
            } else throw refused();
            if (!target.values().equals(values)) throw refused();
            if (base.installed()) {
                if (actual != 4 || progress != 0) throw refused();
            } else if (progress < 0 || progress > DESCRIPTOR.steps().size()
                       || actual < progress / 2 || actual > (progress + 1) / 2) throw refused();
            return actual;
        }

        private static void validate(Connection connection, TenantTableGroupProvisioner owner, Plan plan) throws Exception {
            if (plan.formatVersion() != 2 || !DESCRIPTOR.kind().equals(plan.kind()) || !toolBinding().equals(plan.toolSha256())
                || !ORIGINAL_TEMPLATE_SHA.equals(plan.originalTemplateSha256()) || !ORIGINAL_NATIVE_SHA.equals(plan.originalNativeSha256())
                || !PREPARED_EXPECTED_SHA.equals(plan.preparedExpectedSha256()) || !MIGRATION_SHA.equals(plan.migrationSha256())
                || !TEMPLATE_SHA.equals(plan.templateSha256()) || !owner.currentCatalogSha256().equals(plan.catalogSha256())
                || !finalNativeSha(owner, plan.catalogSha256()).equals(plan.finalNativeSha256())
                || !strictMode(connection).equals(plan.ddlSqlMode())
                || !database(connection).database().equals(plan.database()) || plan.targets() == null || plan.targets().isEmpty()
                || !TenantFieldInstallInspector.inventory(connection).equals(plan.inventory())
                || !TenantFieldInstallInspector.identities(connection).equals(plan.targets().stream().map(t -> t.base().identity()).toList())
                || !Set.copyOf(keptNames(plan.inventory(), plan.targets())).equals(plan.keep().keySet())) throw refused();
            for (var target : plan.targets()) {
                if (target.values() == null || target.values().rowCount() < 0 || target.values().factsSha256() == null
                    || !target.values().factsSha256().matches("[A-F0-9]{64}")
                    || installed(target.base().versions()) != target.base().installed()) throw refused();
                requireNative(connection, prefix(target.base().identity()) + "schema_version", nativeVersion(owner, plan.catalogSha256()));
            }
        }

        private static Map<Long,Integer> check(Connection connection, long id, TenantTableGroupProvisioner owner, Plan plan,
                                                TableUpgradeJournal journal, GuardWatch watch) throws Exception {
            stage = "GUARD";
            watch.requireHealthy();
            quiet(connection, id, watch.monitorId(), id);
            journal.verify();
            Path receipt = Path.of(plan.receiptPath());
            if (!fileSha(receipt).equals(plan.receiptSha256())) throw refused();
            backup("VerifyAuditBackup", receipt);
            if (!fileSha(receipt).equals(plan.receiptSha256())) throw refused();
            validate(connection, owner, plan);
            if (!fenceFacts(connection).equals(plan.fenceFactsSha256())
                || !plan.keep().equals(TenantFieldInstallInspector.keep(connection, keptNames(plan.inventory(), plan.targets())))) throw refused();
            var states = new HashMap<Long,Integer>();
            for (var target : plan.targets()) {
                long tenantId = target.base().identity().id();
                states.put(tenantId, state(connection, plan, target, journal.progress(tenantId)));
            }
            watch.requireHealthy();
            return states;
        }

        private static String strictMode(Connection connection) throws Exception {
            try (var query = connection.createStatement(); var rows = query.executeQuery("SELECT @@SESSION.sql_mode")) {
                if (!rows.next()) throw refused();
                String mode = rows.getString(1);
                if (mode == null || rows.next() || rows.getWarnings() != null || query.getWarnings() != null) throw refused();
                var modes = List.of(mode.split(","));
                if (!modes.contains("STRICT_TRANS_TABLES") && !modes.contains("STRICT_ALL_TABLES")) throw refused();
                return mode;
            }
        }

        static void execute(Connection connection, long id, Connection monitor, long monitorId, TenantTableGroupProvisioner owner,
                            Plan plan, String planSha, Path planPath, boolean resume) throws Exception {
            validate(connection, owner, plan);
            if (!monitor.getAutoCommit() || monitor.isReadOnly() || !strictMode(monitor).equals(plan.ddlSqlMode())) throw refused();
            monitor.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
            Path directory = planPath.resolveSibling(DESCRIPTOR.journalPrefix() + planSha.toLowerCase(Locale.ROOT));
            var binding = new JournalBinding(1, DESCRIPTOR.kind(), planSha, plan.toolSha256(), plan.receiptSha256(),
                plan.catalogSha256(), plan.database().serverUuid());
            if (resume) {
                if (!Files.isDirectory(directory) || Files.isSymbolicLink(directory)) throw refused();
            } else {
                Files.createDirectory(directory);
                Files.write(directory.resolve("binding.json"), JSON.writeValueAsBytes(binding),
                    StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, StandardOpenOption.SYNC);
            }
            var journal = new TableUpgradeJournal(directory, planPath, binding, plan.targets().stream().map(Target::base).toList(), DESCRIPTOR);
            try (var watch = new GuardWatch(monitor, monitorId, id, directory)) {
                check(connection, id, owner, plan, journal, watch);
                for (var target : plan.targets()) {
                    long tenantId = target.base().identity().id();
                    if (target.base().installed() || journal.progress(tenantId) == DESCRIPTOR.steps().size()) continue;
                    try {
                        synchronized (monitor) {
                            watch.requireHealthy();
                            if (!monitor.getAutoCommit()) throw refused();
                            monitor.setAutoCommit(false);
                            requireLockedFence(monitor, target.base().identity());
                        }
                        while (journal.progress(tenantId) < DESCRIPTOR.steps().size()) {
                            int index = journal.progress(tenantId);
                            int operation = index / 2;
                            long writerId = operation == 3 ? monitorId : id;
                            if (index % 2 == 0) {
                                check(connection, id, owner, plan, journal, watch);
                                journal.add(target.base(), DESCRIPTOR.steps().get(index), writerId);
                            }
                            int actual = check(connection, id, owner, plan, journal, watch).get(tenantId);
                            if (actual == operation) apply(connection, monitor, plan, target, operation, watch);
                            if (check(connection, id, owner, plan, journal, watch).get(tenantId) != operation + 1) throw refused();
                            journal.add(target.base(), DESCRIPTOR.steps().get(operation * 2 + 1), writerId);
                        }
                    } finally {
                        synchronized (monitor) {
                            try {
                                if (!monitor.getAutoCommit()) {
                                    monitor.rollback();
                                    monitor.setAutoCommit(true);
                                }
                            } catch (Exception unknownWindow) {
                                watch.markUnsafe();
                                throw unknownWindow;
                            }
                        }
                    }
                }
                check(connection, id, owner, plan, journal, watch);
            }
        }

        // 业务写者与切换共同使用同一企业生命周期行。只取此行，不反向再取企业编码锁。
        private static void requireLockedFence(Connection monitor, TenantDirectoryIdentity identity) throws Exception {
            identity.requireConsistent();
            if (monitor.getAutoCommit()) throw refused();
            try (var lock = monitor.prepareStatement("""
                SELECT fence_key,tenant_id,tenant_code,status FROM fms_tenant_lifecycle_fence
                 WHERE fence_key=? FOR UPDATE NOWAIT
                """)) {
                lock.setString(1, identity.fenceKey());
                try (var row = lock.executeQuery()) {
                    if (!row.next() || !identity.fenceKey().equals(row.getString(1)) || row.getLong(2) != identity.fenceId()
                        || row.wasNull() || !identity.fenceCode().equals(row.getString(3)) || !identity.fenceStatus().equals(row.getString(4))
                        || row.next() || row.getWarnings() != null || lock.getWarnings() != null) throw refused();
                }
            }
        }

        private static void apply(Connection connection, Connection monitor, Plan plan, Target target,
                                  int operation, GuardWatch watch) throws Exception {
            var identity = target.base().identity();
            String table = prefix(identity) + "auxiliary_value";
            stage = operation == 3 ? "VERSION" : "EXECUTION";
            switch (operation) {
                case 0 -> guardedNoticeDdl(connection, statements().getFirst(), identity.tenantCode(), watch);
                case 1 -> noticeTransaction(connection, watch,
                    () -> TenantAuxiliaryNameUpgradeRows.project(connection, table, target.values()));
                case 2 -> {
                    if (!target.values().equals(TenantAuxiliaryNameUpgradeRows.inspectPrepared(connection, table, true))) throw refused();
                    guardedNoticeDdl(connection, statements().getLast(), identity.tenantCode(), watch);
                }
                case 3 -> {
                    if (!plan.finalNativeSha256().equals(structureDigest(connection, table))
                        || !target.values().equals(TenantAuxiliaryNameUpgradeRows.inspectFinal(connection, table))) throw refused();
                    synchronized (monitor) {
                        watch.requireHealthy();
                        requireLockedFence(monitor, identity);
                        if (versionsApplied(monitor, target.base())) throw refused();
                        String versionTable = prefix(identity) + "schema_version";
                        insertNoticeVersion(monitor, versionTable, TEMPLATE, TEMPLATE_SHA);
                        insertNoticeVersion(monitor, versionTable, VERSION, MIGRATION_SHA);
                        if (!versionsApplied(monitor, target.base())) throw refused();
                        watch.requireHealthy();
                        monitor.commit();
                        monitor.setAutoCommit(true);
                    }
                }
                default -> throw refused();
            }
        }

        private static String fenceFacts(Connection connection) throws Exception {
            var digest = MessageDigest.getInstance("SHA-256");
            digest.update(TenantTableStructure.canonicalShowCreate(TenantFieldInstallInspector.showCreate(connection, FENCE), FENCE)
                .getBytes(StandardCharsets.UTF_8));
            // 此表从通用 CHECKSUM 集合移出后，拒绝存在未纳入下列逐行摘要的列。
            var fields = List.of("fence_key", "tenant_id", "tenant_code", "status", "updated_at");
            try (var query = connection.createStatement(); var empty = query.executeQuery("SELECT * FROM fms_tenant_lifecycle_fence LIMIT 0")) {
                var metadata = empty.getMetaData();
                if (metadata.getColumnCount() != fields.size()) throw refused();
                for (int i = 0; i < fields.size(); i++) {
                    if (!fields.get(i).equals(metadata.getColumnName(i + 1))) throw refused();
                }
            }
            try (var statement = connection.createStatement(); var rows = statement.executeQuery("""
                SELECT CAST(fence_key AS BINARY),CAST(tenant_id AS BINARY),CAST(tenant_code AS BINARY),
                       CAST(status AS BINARY),CAST(updated_at AS BINARY)
                  FROM fms_tenant_lifecycle_fence ORDER BY BINARY fence_key
                """)) {
                while (rows.next()) for (int i = 1; i <= 5; i++) {
                    byte[] bytes = rows.getBytes(i);
                    if (bytes == null) throw refused();
                    digest.update(ByteBuffer.allocate(4).putInt(bytes.length).array());
                    digest.update(bytes);
                }
                if (rows.getWarnings() != null || statement.getWarnings() != null) throw refused();
            }
            return HexFormat.of().withUpperCase().formatHex(digest.digest());
        }
    }

    /** V1.1.27 只接已采用 V1.1.26 的企业。两次 DDL 分别记证，其间的转换只在原连接事务内完成。 */
    private static final class BankUpgrade {
        private static final String VERSION = "V1_1_27__fund_bank_account_protection.sql";
        private static final String MIGRATION_SHA = "BF42C8444CF4AB064B6B52CDB1FB373D0430690ED49B2E8D10DA03E30B2B044C";
        private static final String TEMPLATE = "fund_account_bank_protection_v1.sql";
        private static final String TEMPLATE_SHA = "DE6877573297C7D94F02ABFF8A2C4609610B087FFFEC09E7A5BE1779E5F9C241";
        private static final String P4_SHA = "94CD4E6C6270F6B3CE196B199014C1628916E978C5C8BDCDB3B8BD1DADBE2AC3";
        private static final TableUpgrade DESCRIPTOR = new TableUpgrade("TENANT_BANK_ACCOUNT_PROTECTION_TO_1_1_27",
            TenantTableDefinitionSources.BANK_ACCOUNT_PROTECTION, VERSION, MIGRATION_SHA, "bank-account-protection-journal-",
            List.of("fund_account"), List.of("EXPAND_STARTED", "EXPAND_DONE", "CONVERT_STARTED", "CONVERT_DONE",
            "NARROW_STARTED", "NARROW_DONE", "ROLE_VERSION_STARTED", "ROLE_VERSION_DONE"), List.of(), List.of());
        private static final String FINAL_NUMBER = "`bank_account_no` varbinary(512) DEFAULT NULL COMMENT '银行账号认证密文，现金账户为空'";
        private static final String FINAL_IDENTITY = "`bank_account_identity` binary(32) DEFAULT NULL COMMENT '银行账号同企查重值，现金账户为空'";
        private static final String EXPANDED_IDENTITY = "`bank_account_identity` varbinary(256) DEFAULT NULL COMMENT '银行账号升级中间身份，现金账户为空'";
        private static final String ORIGINAL_NUMBER = "`bank_account_no` varbinary(256) DEFAULT NULL COMMENT '原银行账号的UTF8字节，读取按权限脱敏'";
        private static final String ORIGINAL_IDENTITY = "`bank_account_identity` varbinary(256) GENERATED ALWAYS AS "
            + "((case when (`account_type` = 0x42414e4b) then `bank_account_no` else NULL end)) STORED COMMENT '仅BANK账户原银行账号的唯一约束投影'";

        record Target(TableUpgradeTarget base, BankAccountUpgradeRows.Witness accounts, BankAccountRoleFieldUpgrade.Plan roles) { }
        record Plan(int formatVersion, String kind, String toolSha256, String catalogSha256, String migrationSha256,
            String templateSha256, String receiptPath, String receiptSha256, TenantFieldInstallInspector.Database database,
            Map<String,TenantFieldInstallInspector.Table> inventory, Map<String,TenantFieldInstallInspector.KeptTable> keep,
            List<Target> targets) { }
        private record Structures(String original, String expanded, String installed) { }

        private static String replaceColumn(String canonical, String from, String to) throws Exception {
            var pattern = Pattern.compile("(?m)^([ \\t]*)" + Pattern.quote(from) + "(,\\r?)$");
            var match = pattern.matcher(canonical);
            if (!match.find() || match.find()) throw refused();
            return pattern.matcher(canonical).replaceFirst("$1" + java.util.regex.Matcher.quoteReplacement(to) + "$2");
        }

        private static String originalNative(String canonical) throws Exception {
            String result = replaceColumn(replaceColumn(canonical, FINAL_NUMBER, ORIGINAL_NUMBER), FINAL_IDENTITY, ORIGINAL_IDENTITY);
            if (!FUND_ACCOUNT_UPGRADE.oldNativeSha().equals(sha(columnNativeBefore(result, FUND_ACCOUNT_UPGRADE)
                .getBytes(StandardCharsets.UTF_8)))) throw refused();
            return result;
        }
        private static Structures structures(TenantTableGroupProvisioner owner, String catalog) throws Exception {
            if (!P4_SHA.equals(owner.fixedSourceSha256("sql/templates/" + FUND_ACCOUNT_UPGRADE.template(), catalog))
                || !FUND_MASTER_MIGRATION_SHA.equals(owner.fixedSourceSha256(FUND_ACCOUNT_UPGRADE.migrationSource(), catalog))
                || !MIGRATION_SHA.equals(owner.fixedSourceSha256(DESCRIPTOR.migrationSource(), catalog))
                || !TEMPLATE_SHA.equals(owner.fixedSourceSha256(TenantTableDefinitionSources.BANK_ACCOUNT_PROTECTED_TEMPLATE, catalog))
                || !TEMPLATE_SHA.equals(fileSha(ROOT.resolve(TenantTableDefinitionSources.BANK_ACCOUNT_PROTECTED_TEMPLATE)))) throw refused();
            statements();
            String sql = owner.fixedColumnUpgradeNativeShowCreate("fund_account", catalog);
            var header = REFERENCE_HEADER.matcher(sql);
            if (!header.find()) throw refused();
            String installed = TenantTableStructure.canonicalShowCreate(sql, header.group(1));
            String old = originalNative(installed);
            // 同时核 V26 增列的实际定义和去掉修订后原生结构的固定摘要。
            if (!old.equals(columnNative(owner, catalog, FUND_MASTER_MIGRATION_SHA, FUND_ACCOUNT_UPGRADE))) throw refused();
            return new Structures(old, replaceColumn(installed, FINAL_IDENTITY, EXPANDED_IDENTITY), installed);
        }
        private static List<String> statements() throws Exception {
            var ddl = sourceStatements(DESCRIPTOR.migrationSource(), MIGRATION_SHA);
            if (ddl.size() != 2 || ddl.stream().anyMatch(sql -> !sql.startsWith("ALTER TABLE `${tenant_code}_fund_account`"))) throw refused();
            return ddl;
        }
        private static String operationDigest(TableUpgradeTarget target, int index) throws Exception {
            String code = target.identity().tenantCode();
            String proof = switch (index / 2) {
                case 0 -> render(statements().getFirst(), code);
                case 1 -> "BankAccountUpgradeRows.convertExpanded|" + target.identity().id() + "|" + prefix(target.identity()) + "fund_account";
                case 2 -> render(statements().getLast(), code);
                case 3 -> "BankAccountRoleFieldUpgrade.apply|" + code + "|" + versionInsertSql(prefix(target.identity()) + "schema_version")
                    + "|" + TEMPLATE + "|" + TEMPLATE_SHA + "|" + VERSION + "|" + MIGRATION_SHA;
                default -> throw refused();
            };
            return sha(proof.getBytes(StandardCharsets.UTF_8));
        }
        private static boolean installed(Map<String,TenantFieldInstallInspector.Version> versions) throws Exception {
            rejectCaseAliases(versions, FUND_ACCOUNT_UPGRADE.template(), FUND_ACCOUNT_UPGRADE.versionName(), TEMPLATE, VERSION);
            if (!versionSha(versions, FUND_ACCOUNT_UPGRADE.template(), P4_SHA)
                || !versionSha(versions, FUND_ACCOUNT_UPGRADE.versionName(), FUND_MASTER_MIGRATION_SHA)) throw refused();
            if (!versions.containsKey(TEMPLATE) && !versions.containsKey(VERSION)) return false;
            if (!versionSha(versions, TEMPLATE, TEMPLATE_SHA) || !versionSha(versions, VERSION, MIGRATION_SHA)) throw refused();
            return true;
        }
        private static void requireSupport(Connection connection, TenantTableGroupProvisioner owner, String catalog, TableUpgradeTarget target)
                throws Exception {
            String pre = prefix(target.identity());
            requireNative(connection, pre + "schema_version", nativeVersion(owner, catalog));
            requireNative(connection, pre + "role", noticeNativeForVersion(owner, catalog, "role", target.versions()));
            requireNative(connection, pre + "role_field_permission", noticeNative(owner, catalog, "role_field_permission"));
            requireNative(connection, pre + "settlement_method", columnNative(owner, catalog, FUND_MASTER_MIGRATION_SHA, SETTLEMENT_METHOD_UPGRADE));
            requirePositiveFundRevisions(connection, pre + "fund_account");
            requirePositiveFundRevisions(connection, pre + "settlement_method");
            requireCreatedTable(connection, owner, catalog, pre + "fund_master_request", "fund_master_request");
        }
        private static List<String> keptNames(Map<String,TenantFieldInstallInspector.Table> inventory, List<Target> targets) throws Exception {
            var names = new java.util.TreeSet<>(inventory.keySet());
            for (var target : targets) {
                if (target.base().installed()) continue;
                String pre = prefix(target.base().identity());
                for (String name : List.of("fund_account", "schema_version", "role_field_permission")) {
                    if (!names.remove(pre + name)) throw refused();
                }
            }
            return List.copyOf(names);
        }
        static Plan inspect(Connection connection, TenantTableGroupProvisioner owner, Path receipt, String receiptSha, String tool) throws Exception {
            String catalog = owner.currentCatalogSha256();
            var structures = structures(owner, catalog);
            var inventory = TenantFieldInstallInspector.inventory(connection);
            var targets = new ArrayList<Target>();
            for (var identity : TenantFieldInstallInspector.identities(connection)) {
                String pre = prefix(identity), table = pre + "fund_account";
                var versions = TenantFieldInstallInspector.versions(connection, pre + "schema_version");
                boolean installed = installed(versions);
                var base = new TableUpgradeTarget(identity, versions, installed);
                requireSupport(connection, owner, catalog, base);
                requireNative(connection, table, installed ? structures.installed() : structures.original());
                var rows = installed ? BankAccountUpgradeRows.inspectProtected(connection, identity.id(), table)
                    : BankAccountUpgradeRows.inspectOriginal(connection, identity.id(), table);
                targets.add(new Target(base, rows, BankAccountRoleFieldUpgrade.inspect(connection, identity.tenantCode())));
            }
            if (targets.isEmpty()) throw refused();
            return new Plan(1, DESCRIPTOR.kind(), tool, catalog, MIGRATION_SHA, TEMPLATE_SHA, receipt.toString(), receiptSha,
                database(connection).database(), inventory, TenantFieldInstallInspector.keep(connection, keptNames(inventory, targets)), List.copyOf(targets));
        }

        /** 旧版标记及其时间逐项保留，新增的两个标记只能同时出现。 */
        private static boolean versionsApplied(Connection connection, TableUpgradeTarget target) throws Exception {
            var actual = TenantFieldInstallInspector.versions(connection, prefix(target.identity()) + "schema_version");
            if (target.installed() != installed(target.versions())) throw refused();
            if (actual.equals(target.versions())) return target.installed();
            if (target.installed() || !installed(actual)) throw refused();
            var old = new TreeMap<>(actual);
            old.remove(TEMPLATE);
            old.remove(VERSION);
            if (!old.equals(target.versions())) throw refused();
            return true;
        }

        private static void sameRows(BankAccountUpgradeRows.Witness expected, BankAccountUpgradeRows.Witness actual) throws Exception {
            if (expected == null || !expected.equals(actual)) throw refused();
        }

        // 只有转换已记 STARTED 而未记 DONE 时，原事务才有已回滚或已提交两种可能。
        // 用原计划的整表见证确认其中一种；禁止逐行猜测或接管已部分转换的表。
        private static int expandedState(Connection connection, long tenantId, String table, Target target, int progress) throws Exception {
            if (progress >= 3) {
                BankAccountUpgradeRows.Witness protectedRows;
                try {
                    protectedRows = BankAccountUpgradeRows.inspectProtected(connection, tenantId, table);
                } catch (IllegalStateException notProtected) {
                    if (progress != 3) throw refused();
                    sameRows(target.accounts(), BankAccountUpgradeRows.inspectExpandedOriginal(connection, tenantId, table));
                    return 1;
                }
                sameRows(target.accounts(), protectedRows);
                return 2;
            }
            sameRows(target.accounts(), BankAccountUpgradeRows.inspectExpandedOriginal(connection, tenantId, table));
            return 1;
        }

        private static int state(Connection connection, Structures shapes, Target target, int progress) throws Exception {
            var base = target.base();
            var identity = base.identity();
            String code = identity.tenantCode(), table = prefix(identity) + "fund_account";
            String structure = TenantTableStructure.canonicalShowCreate(TenantFieldInstallInspector.showCreate(connection, table), table);
            boolean versioned = versionsApplied(connection, base);
            int actual;
            if (structure.equals(shapes.original()) && !versioned) {
                sameRows(target.accounts(), BankAccountUpgradeRows.inspectOriginal(connection, identity.id(), table));
                actual = 0;
            } else if (structure.equals(shapes.expanded()) && !versioned) {
                actual = expandedState(connection, identity.id(), table, target, progress);
            } else if (structure.equals(shapes.installed())) {
                sameRows(target.accounts(), BankAccountUpgradeRows.inspectProtected(connection, identity.id(), table));
                actual = versioned ? 4 : 3;
            } else throw refused();

            if (versioned && !base.installed()) BankAccountRoleFieldUpgrade.verifyApplied(connection, code, target.roles());
            else if (!target.roles().equals(BankAccountRoleFieldUpgrade.inspect(connection, code))) throw refused();
            if (base.installed()) {
                if (actual != 4 || progress != 0) throw refused();
            } else if (progress < 0 || progress > 8 || actual < progress / 2 || actual > (progress + 1) / 2) throw refused();
            return actual;
        }

        private static Structures validate(Connection connection, TenantTableGroupProvisioner owner, Plan plan) throws Exception {
            if (plan.formatVersion() != 1 || !DESCRIPTOR.kind().equals(plan.kind()) || !MIGRATION_SHA.equals(plan.migrationSha256())
                || !TEMPLATE_SHA.equals(plan.templateSha256()) || !toolBinding(true).equals(plan.toolSha256())
                || !owner.currentCatalogSha256().equals(plan.catalogSha256()) || !database(connection).database().equals(plan.database())
                || plan.targets() == null || plan.targets().isEmpty() || !TenantFieldInstallInspector.inventory(connection).equals(plan.inventory())
                || !TenantFieldInstallInspector.identities(connection).equals(plan.targets().stream().map(t -> t.base().identity()).toList())
                || !Set.copyOf(keptNames(plan.inventory(), plan.targets())).equals(plan.keep().keySet())) throw refused();
            for (var target : plan.targets()) {
                if (target.accounts() == null || target.roles() == null || target.base().installed() != installed(target.base().versions())) throw refused();
                requireSupport(connection, owner, plan.catalogSha256(), target.base());
            }
            return structures(owner, plan.catalogSha256());
        }

        private static Map<Long,Integer> check(Connection connection, long id, TenantTableGroupProvisioner owner, Plan plan,
                                               TableUpgradeJournal journal, GuardWatch watch) throws Exception {
            stage = "GUARD";
            watch.requireHealthy();
            quiet(connection, id, watch.monitorId(), id);
            journal.verify();
            Path receipt = Path.of(plan.receiptPath());
            if (!fileSha(receipt).equals(plan.receiptSha256())) throw refused();
            backup("VerifyAuditBackup", receipt);
            if (!fileSha(receipt).equals(plan.receiptSha256())) throw refused();
            var shapes = validate(connection, owner, plan);
            if (!plan.keep().equals(TenantFieldInstallInspector.keep(connection, keptNames(plan.inventory(), plan.targets())))) throw refused();
            var states = new HashMap<Long,Integer>();
            for (var target : plan.targets()) {
                long tenantId = target.base().identity().id();
                states.put(tenantId, state(connection, shapes, target, journal.progress(tenantId)));
            }
            watch.requireHealthy();
            return states;
        }
        static void execute(Connection connection, long id, Connection monitor, long monitorId, TenantTableGroupProvisioner owner,
                            Plan plan, String planSha, Path planPath, boolean resume) throws Exception {
            validate(connection, owner, plan);
            Path directory = planPath.resolveSibling(DESCRIPTOR.journalPrefix() + planSha.toLowerCase(Locale.ROOT));
            var binding = new JournalBinding(1, DESCRIPTOR.kind(), planSha, plan.toolSha256(), plan.receiptSha256(),
                plan.catalogSha256(), plan.database().serverUuid());
            if (resume) {
                if (!Files.isDirectory(directory) || Files.isSymbolicLink(directory)) throw refused();
            } else {
                Files.createDirectory(directory);
                Files.write(directory.resolve("binding.json"), JSON.writeValueAsBytes(binding),
                    StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, StandardOpenOption.SYNC);
            }
            var journal = new TableUpgradeJournal(directory, planPath, binding, plan.targets().stream().map(Target::base).toList(), DESCRIPTOR);
            try (var watch = new GuardWatch(monitor, monitorId, id, directory)) {
                check(connection, id, owner, plan, journal, watch);
                for (var target : plan.targets()) {
                    if (target.base().installed()) continue;
                    long tenantId = target.base().identity().id();
                    while (journal.progress(tenantId) < DESCRIPTOR.steps().size()) {
                        int index = journal.progress(tenantId), operation = index / 2;
                        if (index % 2 == 0) {
                            check(connection, id, owner, plan, journal, watch);
                            journal.add(target.base(), DESCRIPTOR.steps().get(index), id);
                        }
                        int actual = check(connection, id, owner, plan, journal, watch).get(tenantId);
                        if (actual == operation) apply(connection, owner, plan, target, operation, watch);
                        if (check(connection, id, owner, plan, journal, watch).get(tenantId) != operation + 1) throw refused();
                        journal.add(target.base(), DESCRIPTOR.steps().get(operation * 2 + 1), id);
                    }
                }
                check(connection, id, owner, plan, journal, watch);
            }
        }
        private static void apply(Connection connection, TenantTableGroupProvisioner owner, Plan plan, Target target,
                                  int operation, GuardWatch watch) throws Exception {
            var identity = target.base().identity();
            String code = identity.tenantCode(), table = prefix(identity) + "fund_account";
            stage = operation == 3 ? "VERSION" : "EXECUTION";
            switch (operation) {
                case 0 -> guardedNoticeDdl(connection, statements().getFirst(), code, watch);
                case 1 -> noticeTransaction(connection, watch,
                    () -> BankAccountUpgradeRows.convertExpanded(connection, identity.id(), table, target.accounts()));
                case 2 -> {
                    sameRows(target.accounts(), BankAccountUpgradeRows.inspectProtected(connection, identity.id(), table));
                    guardedNoticeDdl(connection, statements().getLast(), code, watch);
                }
                case 3 -> noticeTransaction(connection, watch, () -> {
                    requireNative(connection, table, structures(owner, plan.catalogSha256()).installed());
                    sameRows(target.accounts(), BankAccountUpgradeRows.inspectProtected(connection, identity.id(), table));
                    if (versionsApplied(connection, target.base())) throw refused();
                    BankAccountRoleFieldUpgrade.apply(connection, code, target.roles());
                    String versionTable = prefix(identity) + "schema_version";
                    insertNoticeVersion(connection, versionTable, TEMPLATE, TEMPLATE_SHA);
                    insertNoticeVersion(connection, versionTable, VERSION, MIGRATION_SHA);
                    if (!versionsApplied(connection, target.base())) throw refused();
                    BankAccountRoleFieldUpgrade.verifyApplied(connection, code, target.roles());
                });
                default -> throw refused();
            }
        }
    }

    private record AdditiveUpgrade(TableUpgrade descriptor, List<AdditiveUpgrade.LegacyShape> legacyShapes, String guardStage) {
        private static final AdditiveUpgrade PERIOD = new AdditiveUpgrade(new TableUpgrade("TENANT_PERIOD_OBLIGATION_TO_1_1_34",
            TenantPeriodObligationSchema.SOURCE, TenantPeriodObligationSchema.VERSION, TenantPeriodObligationSchema.SHA256,
            "period-obligation-upgrade-journal-", TenantPeriodObligationSchema.TABLES,
            List.of("PERIOD_STARTED", "PERIOD_DONE", "RULE_STARTED", "RULE_DONE", "COMMAND_STARTED", "COMMAND_DONE",
                "CONFIG_STARTED", "CONFIG_DONE", "VERSION_STARTED", "VERSION_DONE"), List.of(),
            List.of("sql/templates/accounting_period_v1.sql", TenantTableDefinitionSources.PERIOD_CLOSE_COMMAND,
                "sql/templates/tenant_config_v1.sql")),

            // 四个前序摘要取自现有已采集的原生 SHOW CREATE，比较时仅归一物理表名和自增水位。
            List.of(
            new LegacyShape("C8A6922B92F20D5EB453B63A310F8C87AC295AF55F69D08F941AB1AA9C8392CC", "id",
                "version,completion_id,active_close_fact_id,close_epoch,history_basis_json", "version <> 1"),
            new LegacyShape("B91D02443771DA003885734005F82D770D6FEA768BDC18BF926374ED9615A1E7", "rule_code",
                "accounting_rule_id,accounting_rule_version_id", ""),
            new LegacyShape("6162B7C1BE3D5C2EDE776D37E935FA22A1721CD8CBF5468EE68B0BE9DFE42824", "command_id",
                "operation_kind,fact_id,origin_fact_id,rule_code,rule_version_id,stage_key,execution_revision,expected_period_version,"
                    + "admission_state,execution_result_status,request_key,frozen_input_json,result_proof_json",
                "operation_kind <> 'CLOSE' OR fact_id <= 0"),
            new LegacyShape("664E241F07AAF558151AC5F0871BFED083B331CDEB22CEA053064D6AE43FB575", "id",
                "period_obligation_revision", "period_obligation_revision <> 0")), "PERIOD_OBLIGATION_GUARD");

        // 前序摘要来自 1.1.36 目录的两份原生 SHOW CREATE；目标结构另取当前目录的同版参照。
        private static final AdditiveUpgrade ASSET = new AdditiveUpgrade(new TableUpgrade(
            "TENANT_ASSET_CARD_BASIS_TO_1_1_37", TenantTableDefinitionSources.ASSET_BASIS_SOURCE,
            TenantTableDefinitionSources.ASSET_BASIS_VERSION, TenantTableDefinitionSources.ASSET_BASIS_SHA256,
            "asset-card-basis-upgrade-journal-", TenantTableDefinitionSources.ASSET_BASIS_TABLES,
            List.of("CARD_STARTED", "CARD_DONE", "DIMENSION_STARTED", "DIMENSION_DONE", "VERSION_STARTED", "VERSION_DONE"),
            List.of(), List.of("sql/templates/p4_tenant_tables_template.sql", TenantTableDefinitionSources.VOUCHER_ATTACHED_DOCUMENT_COUNT)),
            List.of(new LegacyShape("93B31790DE1D98D46003EDE4ADAAC249DD2128AF5F51C07FF09BB1A92BDF62C0",
                "id", "cost_basis_json", ""),
                new LegacyShape("03CF89E2DA4C845C568FBED3DB498681522E80FFD80C6C091360285C2704E7A1",
                "asset_id,dimension_code", "auxiliary_value_id,reference_basis_json", "")), "ASSET_CARD_BASIS_GUARD");

        // 1.1.37与1.1.45先后修改同一卡片；前序从同版真实参照中仅移除1.1.45新增的列和索引。
        private static final LegacyShape BEFORE_ASSET_CREATOR = new LegacyShape(null, "id", "creator_user_id", "");
        private static final AdditiveUpgrade ASSET_CREATOR = new AdditiveUpgrade(new TableUpgrade(
            "TENANT_ASSET_CARD_CREATOR_TO_1_1_45", TenantTableDefinitionSources.ASSET_CREATOR_SOURCE,
            TenantTableDefinitionSources.ASSET_CREATOR_VERSION, TenantTableDefinitionSources.ASSET_CREATOR_SHA256,
            "asset-card-creator-upgrade-journal-", List.of("fixed_asset"),
            List.of("CREATOR_STARTED", "CREATOR_DONE", "VERSION_STARTED", "VERSION_DONE"), List.of(),
            List.of(TenantTableDefinitionSources.EXTERNAL_SYSTEM_SOURCE, TenantTableDefinitionSources.ASSET_BASIS_SOURCE)),
            List.of(BEFORE_ASSET_CREATOR), "ASSET_CARD_CREATOR_GUARD");

        // 前序为已采集的原年度状态表，五项新增列均从旧行校验投影中排除，并单独核对初值为 NULL。
        private static final AdditiveUpgrade FIRST_MIGRATION = new AdditiveUpgrade(new TableUpgrade(
            "TENANT_FIRST_MIGRATION_HEADER_TO_1_1_38", TenantTableDefinitionSources.FIRST_MIGRATION_SOURCE,
            TenantTableDefinitionSources.FIRST_MIGRATION_VERSION, TenantTableDefinitionSources.FIRST_MIGRATION_SHA256,
            "first-migration-header-upgrade-journal-", List.of(TenantTableDefinitionSources.FIRST_MIGRATION_TABLE),
            List.of("HEADER_STARTED", "HEADER_DONE", "VERSION_STARTED", "VERSION_DONE"), List.of(),
            List.of("sql/templates/initial_balance_v1.sql", TenantTableDefinitionSources.ASSET_BASIS_SOURCE)),
            List.of(new LegacyShape("B7FEC4184FC342EF30899D45BF64567C73349AE48617F5B28E1436D06369BEB2", "year",
                "first_migration_id,first_migration_revision,first_migration_state,first_migration_basis_json,first_migration_slot", "")),
            "FIRST_MIGRATION_HEADER_GUARD");

        // 两张表的前序来自已采用的原生参照，保持原版永久编号和批次行的自增水位。
        private static final AdditiveUpgrade VOUCHER_FILES_GROUPS = new AdditiveUpgrade(new TableUpgrade(
            "TENANT_VOUCHER_ATTACHMENTS_AND_GROUPS_TO_1_1_39", TenantTableDefinitionSources.VOUCHER_FILES_GROUPS_SOURCE,
            TenantTableDefinitionSources.VOUCHER_FILES_GROUPS_VERSION, TenantTableDefinitionSources.VOUCHER_FILES_GROUPS_SHA256,
            "voucher-attachments-groups-upgrade-journal-", TenantTableDefinitionSources.VOUCHER_FILES_GROUPS_TABLES,
            List.of("RESERVATION_STARTED", "RESERVATION_DONE", "GROUP_STARTED", "GROUP_DONE", "VERSION_STARTED", "VERSION_DONE"),
            List.of(), List.of(TenantTableDefinitionSources.BUSINESS_NUMBER_RESERVATION, TenantTableDefinitionSources.BUSINESS_IMPORT_BATCH,
                TenantTableDefinitionSources.FIRST_MIGRATION_SOURCE)),
            List.of(new LegacyShape("F2F7E25456622640DD7C7D017D544B70D2D02A69F8435E935579AF36E825CFE5",
                    "reservation_id", "voucher_attachment_manifest_json", ""),
                new LegacyShape("6A460808E6C6C07FF4C4768BA3AA762E99F44B32BEDA3135C4D84ED91470A2A0",
                    "id", "import_group_no,import_group_key_sha256", "")), "VOUCHER_ATTACHMENTS_AND_GROUPS_GUARD");

        static AdditiveUpgrade forMode(String mode) {
            return switch (mode) {
                case "InspectPeriodObligation", "ApplyPeriodObligation", "ResumePeriodObligation" -> PERIOD;
                case "InspectAssetCardBasis", "ApplyAssetCardBasis", "ResumeAssetCardBasis" -> ASSET;
                case "InspectAssetCardCreator", "ApplyAssetCardCreator", "ResumeAssetCardCreator" -> ASSET_CREATOR;
                case "InspectFirstMigrationHeader", "ApplyFirstMigrationHeader", "ResumeFirstMigrationHeader" -> FIRST_MIGRATION;
                case "InspectVoucherAttachmentsAndGroups", "ApplyVoucherAttachmentsAndGroups", "ResumeVoucherAttachmentsAndGroups" -> VOUCHER_FILES_GROUPS;
                default -> null;
            };
        }

        private record LegacyShape(String sha, String order, String columns, String defaults) { }
        record Target(TableUpgradeTarget base, List<OriginalRows> original) { }
        record Plan(TableUpgradePlan base, List<Target> targets) {
            String receiptPath() { return base.receiptPath(); }
            String receiptSha256() { return base.receiptSha256(); }
            String toolSha256() { return base.toolSha256(); }
        }

        private boolean installed(Map<String, TenantFieldInstallInspector.Version> versions) throws Exception {
            rejectCaseAliases(versions, descriptor.versionName());
            if (!versions.containsKey(descriptor.versionName())) return false;
            if (!versionSha(versions, descriptor.versionName(), descriptor.sha())) throw refused();
            return true;
        }

        private List<String> changedTables(TableUpgradeTarget base) {
            String prefix = prefix(base.identity());
            var physical = new ArrayList<>(descriptor.tables().stream().map(name -> prefix + name).toList());
            physical.add(prefix + "schema_version");
            return physical;
        }

        private OriginalRows rows(Connection connection, String table, LegacyShape legacy, boolean expanded) throws Exception {
            boolean preserveAutoIncrement = this == VOUCHER_FILES_GROUPS || this == ASSET_CREATOR || this == ASSET && "id".equals(legacy.order());
            return projectOriginalRows(connection, table, expanded ? legacy.columns() : null,
                legacy.order(), false, preserveAutoIncrement);
        }

        private static String beforeAssetCreator(String current) throws Exception {
            if (!current.contains("\n  `creator_user_id` ") || !current.contains("\n  KEY `idx_asset_creator_id` (`creator_user_id`,`id`)")) throw refused();
            return columnNativeBefore(current, List.of("creator_user_id"), List.of("idx_asset_creator_id"));
        }

        private String targetShape(String name, String current, Map<String, TenantFieldInstallInspector.Version> versions) throws Exception {
            if (this == ASSET && "fixed_asset".equals(name) && !ASSET_CREATOR.installed(versions)) return beforeAssetCreator(current);
            return current;
        }

        private static boolean upgraded(Connection connection, String table, String current, LegacyShape legacy) throws Exception {
            String shape = TenantTableStructure.canonicalShowCreate(TenantFieldInstallInspector.showCreate(connection, table), table);
            if (shape.equals(current)) return true;
            if (legacy == BEFORE_ASSET_CREATOR) {
                if (!shape.equals(beforeAssetCreator(current))) throw refused();
            } else if (!legacy.sha().equals(sha(shape.getBytes(StandardCharsets.UTF_8)))) throw refused();
            return false;
        }

        private void requireCommandStructure(Connection connection, TenantTableGroupProvisioner owner, String catalog,
            String table, Map<String, TenantFieldInstallInspector.Version> versions) throws Exception {
            String current = noticeNative(owner, catalog, "accounting_period_close_command");
            if (upgraded(connection, table, current, legacyShapes.get(2)) != installed(versions)) throw refused();
        }

        private static void requireDefaults(Connection connection, String table, LegacyShape legacy) throws Exception {
            List<String> predicate = new ArrayList<>();
            if (!legacy.defaults().isEmpty()) predicate.add(legacy.defaults());
            for (String column : legacy.columns().split(",")) {
                if (!Set.of("version", "operation_kind", "fact_id", "period_obligation_revision").contains(column))
                    predicate.add("`" + column + "` IS NOT NULL");
            }
            if (number(connection, "SELECT COUNT(*) FROM `" + table + "` WHERE " + String.join(" OR ", predicate)) != 0) throw refused();
        }

        private Plan inspect(Connection connection, TenantTableGroupProvisioner owner, Path receipt,
            String receiptSha, String tool) throws Exception {
            String catalog = owner.currentCatalogSha256();
            var current = tableUpgradeNative(owner, catalog, descriptor);
            var prerequisites = requiredTableVersions(owner, catalog, descriptor);
            var inventory = TenantFieldInstallInspector.inventory(connection);
            var keep = new TreeMap<>(inventory);
            List<Target> targets = new ArrayList<>();
            for (var identity : TenantFieldInstallInspector.identities(connection)) {
                String prefix = prefix(identity), version = prefix + "schema_version";
                requireNative(connection, version, nativeVersion(owner, catalog));
                var versions = TenantFieldInstallInspector.versions(connection, version);
                if (!hasRequiredTableVersions(versions, prerequisites, descriptor)) throw refused();
                boolean installed = installed(versions);
                List<OriginalRows> original = new ArrayList<>();
                for (int i = 0; i < descriptor.tables().size(); i++) {
                    String name = descriptor.tables().get(i), table = prefix + name;
                    LegacyShape legacy = legacyShapes.get(i);
                    if (upgraded(connection, table, targetShape(name, current.get(name), versions), legacy) != installed) throw refused();
                    if (!installed) original.add(rows(connection, table, legacy, false));
                }
                var target = new TableUpgradeTarget(identity, versions, installed);
                if (!installed) changedTables(target).forEach(keep::remove);
                targets.add(new Target(target, List.copyOf(original)));
            }
            if (targets.isEmpty()) throw refused();
            var base = new TableUpgradePlan(1, descriptor.kind(), tool, catalog, descriptor.sha(), receipt.toString(), receiptSha,
                database(connection).database(), inventory, TenantFieldInstallInspector.keep(connection, List.copyOf(keep.keySet())),
                targets.stream().map(Target::base).toList());
            return new Plan(base, List.copyOf(targets));
        }

        private void check(Connection connection, long id, TenantTableGroupProvisioner owner, Plan plan,
            TableUpgradeJournal journal, GuardWatch watch, Map<String, String> current) throws Exception {
            stage = guardStage;
            watch.requireHealthy(); quiet(connection, id, watch.monitorId(), id); journal.verify();
            var base = plan.base();
            Path receipt = Path.of(base.receiptPath());
            if (!fileSha(receipt).equals(base.receiptSha256())) throw refused();
            backup("VerifyAuditBackup", receipt);
            if (!fileSha(receipt).equals(base.receiptSha256()) || base.formatVersion() != 1 || !descriptor.kind().equals(base.kind())
                || !descriptor.sha().equals(base.migrationSha256()) || !base.catalogSha256().equals(owner.currentCatalogSha256())
                || !base.database().equals(database(connection).database()) || plan.targets().isEmpty()
                || !base.targets().equals(plan.targets().stream().map(Target::base).toList())
                || !base.targets().stream().map(TableUpgradeTarget::identity).toList().equals(TenantFieldInstallInspector.identities(connection))
                || !base.inventory().equals(TenantFieldInstallInspector.inventory(connection))) throw refused();
            var expectedKeep = new java.util.HashSet<>(base.inventory().keySet());
            for (var target : base.targets()) {
                if (!base.inventory().keySet().containsAll(changedTables(target))) throw refused();
                if (!target.installed()) expectedKeep.removeAll(changedTables(target));
            }
            if (!expectedKeep.equals(base.keep().keySet())
                || !base.keep().equals(TenantFieldInstallInspector.keep(connection, expectedKeep.stream().sorted().toList()))) throw refused();
            var prerequisites = requiredTableVersions(owner, base.catalogSha256(), descriptor);
            String versionNative = nativeVersion(owner, base.catalogSha256());
            for (var target : plan.targets()) {
                var baseline = target.base();
                String prefix = prefix(baseline.identity()), version = prefix + "schema_version";
                requireNative(connection, version, versionNative);
                if (baseline.installed() != installed(baseline.versions())
                    || !hasRequiredTableVersions(baseline.versions(), prerequisites, descriptor)) throw refused();
                var versions = TenantFieldInstallInspector.versions(connection, version);
                if (baseline.installed()) {
                    if (!versions.equals(baseline.versions()) || !target.original().isEmpty()) throw refused();
                    for (String name : descriptor.tables()) requireNative(connection, prefix + name, targetShape(name, current.get(name), versions));
                    continue;
                }
                if (target.original().size() != descriptor.tables().size()) throw refused();
                int progress = journal.progress(baseline.identity().id());
                int versionStarted = descriptor.steps().size() - 1;
                boolean before = versions.equals(baseline.versions()), after = tableUpgradeVersionApplied(baseline, versions, descriptor);
                if (progress < versionStarted && !before || progress == versionStarted && !before && !after
                    || progress > versionStarted && !after) throw refused();
                for (int i = 0; i < descriptor.tables().size(); i++) {
                    String name = descriptor.tables().get(i), table = prefix + name;
                    LegacyShape legacy = legacyShapes.get(i);
                    boolean expanded = upgraded(connection, table, targetShape(name, current.get(name), versions), legacy);
                    if (progress <= i * 2 && expanded || progress >= i * 2 + 2 && !expanded
                        || !target.original().get(i).equals(rows(connection, table, legacy, expanded))) throw refused();
                    if (expanded) requireDefaults(connection, table, legacy);
                }
            }
            journal.verify(); quiet(connection, id, watch.monitorId(), id); watch.requireHealthy();
        }

        private void execute(Connection connection, long id, Connection monitor, long monitorId, TenantTableGroupProvisioner owner,
            Plan plan, String planSha, Path planPath, boolean resume) throws Exception {
            var base = plan.base();
            var current = tableUpgradeNative(owner, base.catalogSha256(), descriptor);
            List<String> sql = tableUpgradeSql(descriptor);
            Path directory = planPath.resolveSibling(descriptor.journalPrefix() + planSha.toLowerCase(Locale.ROOT));
            var binding = new JournalBinding(1, descriptor.kind(), planSha, base.toolSha256(), base.receiptSha256(),
                base.catalogSha256(), base.database().serverUuid());
            if (resume) {
                if (!Files.isDirectory(directory) || Files.isSymbolicLink(directory)) throw refused();
            } else {
                Files.createDirectory(directory);
                Files.write(directory.resolve("binding.json"), JSON.writeValueAsBytes(binding),
                    StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, StandardOpenOption.SYNC);
            }
            var journal = new TableUpgradeJournal(directory, planPath, binding, base.targets(), descriptor);
            try (var watch = new GuardWatch(monitor, monitorId, id, directory)) {
                for (var target : base.targets()) {
                    if (target.installed()) continue;
                    String prefix = prefix(target.identity());
                    while (journal.progress(target.identity().id()) < descriptor.steps().size()) {
                        check(connection, id, owner, plan, journal, watch, current);
                        int progress = journal.progress(target.identity().id());
                        int operation = progress / 2;
                        if (progress % 2 == 0) {
                            journal.add(target, descriptor.steps().get(progress), id);
                            check(connection, id, owner, plan, journal, watch, current);
                        }
                        if (operation < descriptor.tables().size()) {
                            String name = descriptor.tables().get(operation);
                            String expected = targetShape(name, current.get(name), target.versions());
                            if (!upgraded(connection, prefix + name, expected, legacyShapes.get(operation)))
                                guardedNoticeDdl(connection, sql.get(operation), target.identity().tenantCode(), watch);
                            requireNative(connection, prefix + name, expected);
                        } else {
                            String versionTable = prefix + "schema_version";
                            if (!tableUpgradeVersionApplied(target, TenantFieldInstallInspector.versions(connection, versionTable), descriptor)) {
                                noticeTransaction(connection, watch,
                                    () -> insertNoticeVersion(connection, versionTable, descriptor.versionName(), descriptor.sha()));
                            }
                            if (!tableUpgradeVersionApplied(target, TenantFieldInstallInspector.versions(connection, versionTable), descriptor)) throw refused();
                        }
                        check(connection, id, owner, plan, journal, watch, current);
                        journal.add(target, descriptor.steps().get(operation * 2 + 1), id);
                    }
                }
                check(connection, id, owner, plan, journal, watch, current);
            }
        }
    }

    private static final class TableUpgradeJournal {
        private final Path directory;
        private final Path planPath;
        private final JournalBinding binding;
        private final TableUpgrade tables;
        private final String planSha;
        private final Map<Long, TableUpgradeTarget> targets = new HashMap<>();
        private final Map<Long, Integer> progress = new HashMap<>();
        private String previous = "0".repeat(64);
        private int count;
        TableUpgradeJournal(Path directory, Path planPath, JournalBinding binding, List<TableUpgradeTarget> declared,
            TableUpgrade tables) throws Exception {
            this.directory = directory; this.planPath = planPath; this.binding = binding; this.planSha = binding.planSha256();
            this.tables = tables;
            Path saved = directory.resolve("binding.json");
            if (Files.isSymbolicLink(saved) || !binding.equals(JSON.readValue(Files.readAllBytes(saved), JournalBinding.class))) throw refused();
            for (TableUpgradeTarget target : declared) if (targets.put(target.identity().id(), target) != null) throw refused();
            List<Path> entries;
            try (var paths = Files.list(directory)) {
                entries = paths.filter(path -> !"binding.json".equals(path.getFileName().toString())).sorted().toList();
            }
            for (Path path : entries) {
                if (!path.getFileName().toString().equals(String.format(Locale.ROOT, "event-%06d.json", ++count))
                        || Files.isSymbolicLink(path) || !Files.isRegularFile(path)) throw refused();
                byte[] bytes = Files.readAllBytes(path); Event event = JSON.readValue(bytes, Event.class);
                TableUpgradeTarget target = targets.get(event.tenantId()); int index = progress.getOrDefault(event.tenantId(), 0);
                if (target == null || target.installed() || index >= tables.steps().size() || !tables.steps().get(index).equals(event.step())
                        || !planSha.equals(event.planSha256()) || !previous.equals(event.previousSha256()) || event.connectionId() <= 0
                        || !expectedSql(target, index).equals(event.sqlSha256())) throw refused();
                progress.put(event.tenantId(), index + 1); previous = sha(bytes);
            }
        }
        void verify() throws Exception {
            if (Files.isSymbolicLink(directory) || Files.isSymbolicLink(planPath)
                    || !planSha.equals(sha(Files.readAllBytes(planPath)))) throw refused();
            TableUpgradeJournal current = new TableUpgradeJournal(directory, planPath, binding, List.copyOf(targets.values()), tables);
            if (current.count != count || !current.previous.equals(previous) || !current.progress.equals(progress)) throw refused();
        }
        int progress(long tenantId) { return progress.getOrDefault(tenantId, 0); }
        void add(TableUpgradeTarget target, String step, long id) throws Exception {
            int index = progress(target.identity().id());
            if (target.installed() || index >= tables.steps().size() || !tables.steps().get(index).equals(step)) throw refused();
            Event event = new Event(planSha, previous, target.identity().id(), step, id, expectedSql(target, index));
            byte[] bytes = JSON.writeValueAsBytes(event);
            Files.write(directory.resolve(String.format(Locale.ROOT, "event-%06d.json", ++count)), bytes,
                StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, StandardOpenOption.SYNC);
            previous = sha(bytes); progress.put(target.identity().id(), index + 1);
        }
        private String expectedSql(TableUpgradeTarget target, int index) throws Exception {
            if (tables == COMPONENT_RECOVERY) {
                String sql = index < 2 ? componentRecoveryVersionSql(target) : render(COMPONENT_RECOVERY_DROP, target.identity().tenantCode());
                return sha(sql.getBytes(StandardCharsets.UTF_8));
            }
            if (tables == AuxiliaryRulePreparation.DESCRIPTOR) {
                return sha(render(AuxiliaryRulePreparation.preparationSql(), target.identity().tenantCode()).getBytes(StandardCharsets.UTF_8));
            }
            if (tables == AuxiliaryRulePreparation.NAMES) {
                return sha(TenantAuxiliaryRuleProjection.nameProjectionSql(prefix(target.identity())).getBytes(StandardCharsets.UTF_8));
            }
            if (tables == AuxiliaryRulePreparation.DEFINITIONS) {
                return sha(TenantAuxiliaryRuleProjection.definitionProjectionSql(prefix(target.identity())).getBytes(StandardCharsets.UTF_8));
            }
            if (tables == AuxiliaryRulePreparation.CUTOVER) return AuxiliaryRulePreparation.cutoverDigest(target, index);
            if (tables == AuxiliaryNameUpgrade.DESCRIPTOR) return AuxiliaryNameUpgrade.operationDigest(target, index);
            if (tables == BankUpgrade.DESCRIPTOR) return BankUpgrade.operationDigest(target, index);
            String sql = index < tables.tables().size() * 2
                ? render(tableUpgradeSql(tables).get(index / 2), target.identity().tenantCode())
                : versionInsertSql(prefix(target.identity()) + "schema_version") + "\n" + tables.versionName() + "\n" + tables.sha();
            return sha(sql.getBytes(StandardCharsets.UTF_8));
        }
    }

    private static final class Journal {
        private final Path directory;
        private final Path planPath;
        private final JournalBinding binding;
        private final String planSha;
        private final Map<Long, Target> targets = new HashMap<>();
        private final Map<Long, Integer> progress = new HashMap<>();
        private String previous = "0".repeat(64);
        private int count;
        Journal(Path directory, Path planPath, JournalBinding binding, List<Target> declared) throws Exception {
            this.directory = directory; this.planPath = planPath; this.binding = binding; this.planSha = binding.planSha256();
            Path saved = directory.resolve("binding.json");
            if (Files.isSymbolicLink(saved) || !binding.equals(JSON.readValue(Files.readAllBytes(saved), JournalBinding.class))) throw refused();
            for (Target target : declared) if (targets.put(target.identity().id(), target) != null) throw refused();
            List<Path> entries;
            try (var paths = Files.list(directory)) {
                entries = paths.filter(path -> !"binding.json".equals(path.getFileName().toString())).sorted().toList();
            }
            for (Path path : entries) {
                if (!path.getFileName().toString().equals(String.format(Locale.ROOT, "event-%06d.json", ++count))
                        || Files.isSymbolicLink(path) || !Files.isRegularFile(path)) throw refused();
                byte[] bytes = Files.readAllBytes(path); Event event = JSON.readValue(bytes, Event.class);
                Target target = targets.get(event.tenantId()); int index = progress.getOrDefault(event.tenantId(), 0);
                if (target == null || target.origin() == Origin.INSTALLED || index >= steps(target).size() || !steps(target).get(index).equals(event.step())
                        || !this.planSha.equals(event.planSha256()) || !previous.equals(event.previousSha256()) || event.connectionId() <= 0
                        || !expectedSql(target, index).equals(event.sqlSha256())) throw refused();
                progress.put(event.tenantId(), index + 1); previous = sha(bytes);
            }
        }
        void verify() throws Exception {
            if (Files.isSymbolicLink(directory) || Files.isSymbolicLink(planPath)
                    || !planSha.equals(sha(Files.readAllBytes(planPath)))) throw refused();
            Journal current = new Journal(directory, planPath, binding, List.copyOf(targets.values()));
            if (current.count != count || !current.previous.equals(previous) || !current.progress.equals(progress)) throw refused();
        }
        int progress(long tenantId) { return progress.getOrDefault(tenantId, 0); }
        void add(Target target, String step, long id) throws Exception {
            int index = progress(target.identity().id());
            if (index >= steps(target).size() || !steps(target).get(index).equals(step)) throw refused();
            Event event = new Event(planSha, previous, target.identity().id(), step, id, expectedSql(target, index));
            byte[] bytes = JSON.writeValueAsBytes(event);
            Files.write(directory.resolve(String.format(Locale.ROOT, "event-%06d.json", ++count)), bytes,
                StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, StandardOpenOption.SYNC);
            previous = sha(bytes); progress.put(target.identity().id(), index + 1);
        }
        private List<String> steps(Target target) {
            if (target.origin() != Origin.LEGACY) return FINAL_STEPS;
            var all = new ArrayList<>(SOURCE_STEPS); all.addAll(FINAL_STEPS); return List.copyOf(all);
        }
        private String expectedSql(Target target, int index) throws Exception {
            String table = prefix(target.identity()) + "schema_version";
            var old = target.versions().get(TEMPLATE);
            if (target.origin() == Origin.LEGACY && index < 6) {
                String sql = index < 2 ? render(sourceMigrationSql().get(0), target.identity().tenantCode())
                    : index < 4 ? render(sourceMigrationSql().get(1), target.identity().tenantCode())
                    : render(sourceMigrationSql().get(2), target.identity().tenantCode()) + "\n"
                        + versionInsertSql(table) + "\n" + SOURCE + "\n" + SOURCE_SHA;
                return sha(sql.getBytes(StandardCharsets.UTF_8));
            }
            int finalIndex = target.origin() == Origin.LEGACY ? index - 6 : index;
            String sql = finalIndex < 2 ? render(migrationSql().get(0), target.identity().tenantCode())
                : finalIndex < 4 ? render(migrationSql().get(1), target.identity().tenantCode())
                : versionUpdateSql(table) + "\n" + versionInsertSql(table) + "\n"
                    + TARGET_TEMPLATE_SHA + "\n" + TEMPLATE + "\n" + old.sha256() + "\n" + old.createTime() + "\n" + TARGET + "\n" + TARGET_SHA;
            return sha(sql.getBytes(StandardCharsets.UTF_8));
        }
    }
}
