package com.fms.tenant;

import java.util.List;

/** 表定义来源的封闭策略；具名扩展只对应登记的逻辑表和归属。 */
final class TenantTableDefinitionSources {
    static final String AUXILIARY_RULE_DEFINITION = "sql/migrations/tenant-table-groups/V1_1_33__auxiliary_rule_definition.sql";
    static final String AUXILIARY_RULE_TEMPLATE = "sql/templates/auxiliary_rule_definition_v1.sql";
    static final String AUXILIARY_VALUE_NAME_KEYS = "sql/migrations/tenant-table-groups/V1_1_30__auxiliary_value_name_keys.sql";
    static final String AUXILIARY_PROJECT_PARENT = "sql/migrations/tenant-table-groups/V1_1_31__auxiliary_project_parent.sql";
    static final String AUXILIARY_VALUE_NAME_KEYS_TEMPLATE = "sql/templates/auxiliary_value_name_keys_v1.sql";
    static final String FUND_MASTER_REQUEST = "sql/migrations/tenant-table-groups/V1_1_26__fund_master_request.sql";
    static final String BANK_ACCOUNT_PROTECTION = "sql/migrations/tenant-table-groups/V1_1_27__fund_bank_account_protection.sql";
    static final String BUSINESS_IMPORT_BATCH = "sql/migrations/tenant-table-groups/V1_1_28__business_import_batch.sql";
    static final String MIGRATION_SUPPLEMENT_VERSION = "V1_1_40__migration_supplement.sql";
    static final String MIGRATION_SUPPLEMENT_SOURCE = "sql/migrations/tenant-table-groups/" + MIGRATION_SUPPLEMENT_VERSION;
    static final String MIGRATION_SUPPLEMENT_SHA256 = "06AC4108738680E06D2CCC9C02C2F433E14A9BEC7C0E8C0B9198589BDC22E25D";
    static final String ASSET_LABEL_VERSION = "V1_1_41__asset_label_record.sql";
    static final String ASSET_LABEL_SOURCE = "sql/migrations/tenant-table-groups/" + ASSET_LABEL_VERSION;
    static final String ASSET_LABEL_SHA256 = "4B10DD9F52962C526CA57F0BE2E00A2CFC93979BC137776A0EC54C760C682A11";
    static final String RULE_MAPPING_VERSION = "V1_1_42__accounting_rule_and_mapping_versions.sql";
    static final String RULE_MAPPING_SOURCE = "sql/migrations/tenant-table-groups/" + RULE_MAPPING_VERSION;
    static final String RULE_MAPPING_SHA256 = "111FBF02B6A248CF2220477FAB7DE969BE5AA582DBD33F899473F46F22447CD2";
    static final String FEEDBACK_VERSION = "V1_1_43__tenant_feedback.sql";
    static final String FEEDBACK_SOURCE = "sql/migrations/tenant-table-groups/" + FEEDBACK_VERSION;
    static final String FEEDBACK_SHA256 = "5A048E805110C8A6DE736020651F0F822233553E1C72AAD0ED17BE5927533843";
    static final String EXTERNAL_SYSTEM_VERSION = "V1_1_44__external_system_credential_type_version.sql";
    static final String EXTERNAL_SYSTEM_SOURCE = "sql/migrations/tenant-table-groups/" + EXTERNAL_SYSTEM_VERSION;
    static final String EXTERNAL_SYSTEM_SHA256 = "39F1A45FEAAA2B09BC3910794922A44C076D001D55F9182795F8A794CF048E44";
    static final String BANK_ACCOUNT_PROTECTED_TEMPLATE = "sql/templates/fund_account_bank_protection_v1.sql";
    static final String PRINT_VERSIONS = "sql/migrations/tenant-table-groups/V1_1_25__print_template_versions.sql";
    static final String PLATFORM_PRINT_VERSIONS = "sql/migrations/tenant-directory/V1_35_0__platform_print_template_versions.sql";
    static final String USER_EXPORT = "sql/migrations/tenant-table-groups/V1_1_22__user_export.sql";
    static final String MEMBER_REVISION = "sql/migrations/tenant-table-groups/V1_1_23__member_revision.sql";
    static final String ROLE_REMARK = "sql/migrations/tenant-table-groups/V1_1_24__role_remark.sql";
    static final String VOUCHER_FORMAL_SEQUENCE = "sql/migrations/tenant-table-groups/V1_1_21__voucher_formal_sequence.sql";
    static final String BUSINESS_NUMBER_RESERVATION = "sql/migrations/tenant-table-groups/V1_1_20__business_number_reservation.sql";
    static final String VOUCHER_EVER_POSTED = "sql/migrations/tenant-table-groups/V1_1_19__voucher_ever_posted.sql";
    static final String VOUCHER_DRAFT_REVISION = "sql/migrations/tenant-table-groups/V1_1_35__voucher_draft_revision.sql";
    static final String ASSET_BASIS_VERSION = "V1_1_37__asset_card_basis.sql";
    static final String ASSET_BASIS_SOURCE = "sql/migrations/tenant-table-groups/" + ASSET_BASIS_VERSION;
    static final String ASSET_BASIS_SHA256 = "D245DED71E198998ABB6678CAF846D316CA9667C845A1949EAC77EA60C5EDF60";
    static final List<String> ASSET_BASIS_TABLES = List.of("fixed_asset", "fixed_asset_dimension");
    static final String ASSET_CREATOR_VERSION = "V1_1_45__asset_card_creator.sql";
    static final String ASSET_CREATOR_SOURCE = "sql/migrations/tenant-table-groups/" + ASSET_CREATOR_VERSION;
    static final String ASSET_CREATOR_SHA256 = "4DDDA423D99FA6DA0B498683ABEC822F1E55155A10C3C73F4701132264367FC8";
    static final String ACCOUNTING_GENERATION_VERSION = "V1_1_46__accounting_event_generation.sql";
    static final String ACCOUNTING_GENERATION_SOURCE = "sql/migrations/tenant-table-groups/" + ACCOUNTING_GENERATION_VERSION;
    static final String ACCOUNTING_GENERATION_SHA256 = "C673F38E5A6FDF00E1FBC7A831BCBBFD827D83B3E8167EF1559B3B564A2AA0AE";
    static final String FIRST_MIGRATION_VERSION = "V1_1_38__first_migration_header.sql";
    static final String FIRST_MIGRATION_SOURCE = "sql/migrations/tenant-table-groups/" + FIRST_MIGRATION_VERSION;
    static final String FIRST_MIGRATION_SHA256 = "344843AB2D6B6A1AC537034D9DAC629C98747123A87F569E4E1EEA4F640BE661";
    static final String FIRST_MIGRATION_TABLE = "initial_balance_year_state";
    static final String VOUCHER_FILES_GROUPS_VERSION = "V1_1_39__voucher_attachments_and_import_groups.sql";
    static final String VOUCHER_FILES_GROUPS_SOURCE = "sql/migrations/tenant-table-groups/" + VOUCHER_FILES_GROUPS_VERSION;
    static final String VOUCHER_FILES_GROUPS_SHA256 = "C3A840B7B073F0DB9F17132B07483035E18A01CD411440B8B0E54DF77CA8626D";
    static final List<String> VOUCHER_FILES_GROUPS_TABLES = List.of("business_number_reservation", "business_import_batch");
    static final String VOUCHER_ATTACHED_DOCUMENT_COUNT = "sql/migrations/tenant-table-groups/V1_1_36__voucher_attached_document_count.sql";
    static final String VOUCHER_CORRECTION = "sql/migrations/tenant-table-groups/V1_1_18__voucher_correction.sql";
    static final String INITIAL_BALANCE_COMBINATION = "sql/migrations/tenant-table-groups/V1_1_17__initial_balance_combination.sql";
    static final String INITIAL_BALANCE_DIRECTION = "sql/migrations/tenant-table-groups/V1_1_16__initial_balance_direction.sql";
    static final String VOUCHER_ENTRY_COMBINATION = "sql/migrations/tenant-table-groups/V1_1_15__voucher_entry_combination.sql";
    static final String SUBJECT_LIFECYCLE = "sql/migrations/tenant-table-groups/V1_1_29__subject_version_lifecycle.sql";
    static final String SUBJECT_CODE_RETIRED = "sql/migrations/tenant-table-groups/V1_1_32__subject_version_code_retired.sql";
    static final String SUBJECT_IDENTITY = "sql/migrations/tenant-table-groups/V1_1_14__subject_identity.sql";
    static final String FIELD_RULES = "sql/migrations/tenant-table-groups/V1_1_0__role_field_permission.sql";
    static final String INITIALIZATION_COMPONENTS = "sql/migrations/tenant-table-groups/V1_1_1__initialization_component.sql";
    static final String WECOM_CONFIGURATION_CURRENT = "sql/templates/wecom_config_v1.sql";
    static final String WECOM_SOURCE_EPOCH = "sql/migrations/tenant-table-groups/V1_1_8__wecom_source_identity_epoch.sql";
    static final String WECOM_CONFIGURATION = "sql/migrations/tenant-table-groups/V1_1_2__wecom_configuration.sql";
    static final String AUDIT_IDENTITY = "sql/migrations/tenant-table-groups/V1_1_3__audit_event_source_identity.sql";
    static final String AUDIT_EVENT_SCHEMA_VERSION = "sql/migrations/tenant-table-groups/V1_1_4__audit_event_schema_version.sql";
    static final String AUDIT_ARCHIVE = "sql/migrations/tenant-table-groups/V1_1_5__audit_archive.sql";
    static final String NOTICE_RELIABLE = "sql/migrations/tenant-table-groups/V1_1_6__notice_reliable_delivery.sql";
    static final String ROLE_REVISION = "sql/migrations/tenant-table-groups/V1_1_10__role_revision.sql";
    static final String NOTICE_CHANNEL_PREFERENCE = "sql/migrations/tenant-table-groups/V1_1_11__notice_channel_preference.sql";
    static final String WECOM_BINDING_REVIEW = "sql/migrations/tenant-table-groups/V1_1_12__wecom_binding_review.sql";
    static final String WECOM_FIRST_VERIFICATION_BUDGET = "sql/migrations/tenant-table-groups/V1_1_13__wecom_first_verification_budget.sql";
    static final String IDENTITY_CHANNEL_PREFERENCE = "sql/migrations/tenant-directory/V1_28_0__identity_notice_channel_preference.sql";
    static final String PASSWORD_RECOVERY = "sql/migrations/tenant-directory/V1_29_0__identity_password_recovery.sql";
    static final String WECOM_RECOVERY_ATTEMPT = "sql/migrations/tenant-directory/V1_30_0__wecom_recovery_attempt.sql";
    static final String PERIOD_CLOSE_COMMAND = "sql/migrations/tenant-table-groups/V1_1_9__period_close_command.sql";
    static final String VOUCHER_CREATOR = "sql/migrations/tenant-table-groups/V1_1_7__voucher_creator_identity.sql";
    static final String PLATFORM_NOTICE_RELIABLE = "sql/migrations/tenant-directory/V1_23_0__identity_notice_reliable_delivery.sql";
    static final String PASSWORD_HISTORY = "sql/migrations/tenant-directory/V1_24_0__identity_password_history.sql";
    static final String IDENTITY_QUALIFICATION = "sql/migrations/tenant-directory/V1_15_0__identity_qualification.sql";
    static final String GLOBAL_IDENTITY_COVERAGE = "sql/migrations/tenant-directory/V1_26_0__global_login_identity_coverage.sql";
    static final String CROSS_AUTHORIZATION_REVISION = "sql/migrations/tenant-directory/V1_27_0__cross_authorization_revision.sql";
    static final String WECOM_SESSION_SNAPSHOT = "sql/migrations/tenant-directory/V1_25_0__wecom_session_source_snapshot.sql";
    static final String WECOM_SESSION = "sql/migrations/tenant-directory/V1_16_0__wecom_login_session.sql";
    static final String PLATFORM_AUDIT_IDENTITY = "sql/migrations/tenant-directory/V1_17_0__platform_audit_source_identity.sql";
    static final String PLATFORM_BUSINESS_AUDIT = "sql/migrations/tenant-directory/V1_18_0__platform_business_audit_event.sql";
    static final String PLATFORM_AUDIT_ARCHIVE = "sql/migrations/tenant-directory/V1_19_0__platform_audit_archive.sql";
    static final String AUXILIARY_TYPE_PRESET_VERSION = "sql/migrations/tenant-directory/V1_34_0__system_auxiliary_type_preset_version.sql";
    static final String SHARED_AUXILIARY_PRESET_RECORDS = "sql/migrations/tenant-directory/V1_36_0__shared_auxiliary_preset_records.sql";
    static final String LOGIN_LOCK_REVISION = "sql/migrations/tenant-directory/V1_33_0__platform_login_lock_revision.sql";
    static final String PASSWORD_LOGIN_SESSION = "sql/migrations/tenant-directory/V1_21_0__password_login_session.sql";
    static final String PUBLIC_LOGIN_CHALLENGE = "sql/migrations/tenant-directory/V1_22_0__public_login_challenge.sql";
    private TenantTableDefinitionSources() {}
    static boolean isAllowed(String source) {
        return source != null && (source.matches("sql/(?:templates/[a-z0-9_]+|migrations/tenant-directory/V[0-9]+(?:_[0-9]+)*__[a-z0-9_]+)[.]sql")
            || FIELD_RULES.equals(source) || INITIALIZATION_COMPONENTS.equals(source) || WECOM_CONFIGURATION.equals(source)
            || AUDIT_IDENTITY.equals(source) || AUDIT_EVENT_SCHEMA_VERSION.equals(source) || AUDIT_ARCHIVE.equals(source)
            || NOTICE_RELIABLE.equals(source) || VOUCHER_CREATOR.equals(source) || WECOM_SOURCE_EPOCH.equals(source)
            || PERIOD_CLOSE_COMMAND.equals(source) || TenantPeriodObligationSchema.SOURCE.equals(source) || ASSET_BASIS_SOURCE.equals(source)
            || ASSET_CREATOR_SOURCE.equals(source)
            || FIRST_MIGRATION_SOURCE.equals(source) || VOUCHER_FILES_GROUPS_SOURCE.equals(source) || MIGRATION_SUPPLEMENT_SOURCE.equals(source)
            || ASSET_LABEL_SOURCE.equals(source)
            || RULE_MAPPING_SOURCE.equals(source)
            || FEEDBACK_SOURCE.equals(source)
            || EXTERNAL_SYSTEM_SOURCE.equals(source)
            || ACCOUNTING_GENERATION_SOURCE.equals(source)
            || ROLE_REVISION.equals(source) || SUBJECT_IDENTITY.equals(source) || SUBJECT_LIFECYCLE.equals(source) || NOTICE_CHANNEL_PREFERENCE.equals(source)
            || SUBJECT_CODE_RETIRED.equals(source) || WECOM_BINDING_REVIEW.equals(source) || WECOM_FIRST_VERIFICATION_BUDGET.equals(source)
            || VOUCHER_ENTRY_COMBINATION.equals(source) || INITIAL_BALANCE_DIRECTION.equals(source)
            || INITIAL_BALANCE_COMBINATION.equals(source) || VOUCHER_CORRECTION.equals(source) || VOUCHER_EVER_POSTED.equals(source)
            || BUSINESS_NUMBER_RESERVATION.equals(source) || VOUCHER_FORMAL_SEQUENCE.equals(source) || USER_EXPORT.equals(source)
            || VOUCHER_DRAFT_REVISION.equals(source) || VOUCHER_ATTACHED_DOCUMENT_COUNT.equals(source)
            || MEMBER_REVISION.equals(source) || ROLE_REMARK.equals(source) || PRINT_VERSIONS.equals(source)
            || FUND_MASTER_REQUEST.equals(source) || BANK_ACCOUNT_PROTECTION.equals(source) || BUSINESS_IMPORT_BATCH.equals(source)
             || AUXILIARY_VALUE_NAME_KEYS.equals(source) || AUXILIARY_PROJECT_PARENT.equals(source) || AUXILIARY_RULE_DEFINITION.equals(source));
    }
    static boolean isBaseTemplate(String source) {
        return source != null && source.matches("sql/templates/[a-z0-9_]+[.]sql");
    }
    static boolean matchesUpdate(String source, String table, String ownership) {
        return isAllowed(source) && !BUSINESS_IMPORT_BATCH.equals(source) && !MIGRATION_SUPPLEMENT_SOURCE.equals(source)
            && !ASSET_LABEL_SOURCE.equals(source)
            && !RULE_MAPPING_SOURCE.equals(source)
            && !FEEDBACK_SOURCE.equals(source)
            && !EXTERNAL_SYSTEM_SOURCE.equals(source)
            && !ACCOUNTING_GENERATION_SOURCE.equals(source)
            && !BANK_ACCOUNT_PROTECTED_TEMPLATE.equals(source) && (!FUND_MASTER_REQUEST.equals(source)
            || ("fund_account".equals(table) || "settlement_method".equals(table)) && "enterprise".equals(ownership))
            && (!BANK_ACCOUNT_PROTECTION.equals(source) || "fund_account".equals(table) && "enterprise".equals(ownership))
            && !AUXILIARY_RULE_TEMPLATE.equals(source)
            && (!AUXILIARY_RULE_DEFINITION.equals(source) || "auxiliary_rule".equals(table) && "enterprise".equals(ownership))
            && (!ASSET_BASIS_SOURCE.equals(source) || "enterprise".equals(ownership) && ASSET_BASIS_TABLES.contains(table))
            && (!ASSET_CREATOR_SOURCE.equals(source) || "enterprise".equals(ownership) && "fixed_asset".equals(table))
            && (!FIRST_MIGRATION_SOURCE.equals(source) || "enterprise".equals(ownership) && FIRST_MIGRATION_TABLE.equals(table))
            && (!VOUCHER_FILES_GROUPS_SOURCE.equals(source) || "enterprise".equals(ownership) && VOUCHER_FILES_GROUPS_TABLES.contains(table))
            && (!TenantPeriodObligationSchema.SOURCE.equals(source)
                || "enterprise".equals(ownership) && TenantPeriodObligationSchema.TABLES.contains(table))
            && !AUXILIARY_VALUE_NAME_KEYS_TEMPLATE.equals(source)
            && (!AUXILIARY_VALUE_NAME_KEYS.equals(source) || "auxiliary_value".equals(table) && "enterprise".equals(ownership))
            && (!AUXILIARY_PROJECT_PARENT.equals(source) || "auxiliary_value".equals(table) && "enterprise".equals(ownership))
            && (!PRINT_VERSIONS.equals(source) || "print_template".equals(table) && "enterprise".equals(ownership))
            && (!PLATFORM_PRINT_VERSIONS.equals(source) || "platform_system_print_template".equals(table) && "public".equals(ownership))
            && !AUXILIARY_TYPE_PRESET_VERSION.equals(source)
            && (!SHARED_AUXILIARY_PRESET_RECORDS.equals(source)
                || "system_auxiliary_type_preset_version".equals(table) && "public".equals(ownership))
            && !WECOM_BINDING_REVIEW.equals(source) && !WECOM_FIRST_VERIFICATION_BUDGET.equals(source) && !PASSWORD_RECOVERY.equals(source)
            && !VOUCHER_ENTRY_COMBINATION.equals(source) && !INITIAL_BALANCE_COMBINATION.equals(source)
            && !VOUCHER_CORRECTION.equals(source) && !BUSINESS_NUMBER_RESERVATION.equals(source) && !USER_EXPORT.equals(source)
            && (!VOUCHER_EVER_POSTED.equals(source) || "voucher".equals(table) && "enterprise".equals(ownership))
            && (!VOUCHER_DRAFT_REVISION.equals(source) || "voucher".equals(table) && "enterprise".equals(ownership))
            && (!VOUCHER_ATTACHED_DOCUMENT_COUNT.equals(source) || "voucher".equals(table) && "enterprise".equals(ownership))
            && (!VOUCHER_FORMAL_SEQUENCE.equals(source) || "voucher".equals(table) && "enterprise".equals(ownership))
            && (!ROLE_REVISION.equals(source) || "role".equals(table) && "enterprise".equals(ownership))
            && (!MEMBER_REVISION.equals(source) || "user".equals(table) && "enterprise".equals(ownership))
            && (!ROLE_REMARK.equals(source) || "role".equals(table) && "enterprise".equals(ownership))
            && (!SUBJECT_IDENTITY.equals(source) || "accounting_subject".equals(table) && "enterprise".equals(ownership))
            && (!SUBJECT_LIFECYCLE.equals(source) || "accounting_subject_version".equals(table) && "enterprise".equals(ownership))
            && (!SUBJECT_CODE_RETIRED.equals(source) || "accounting_subject_version".equals(table) && "enterprise".equals(ownership))
            && (!INITIAL_BALANCE_DIRECTION.equals(source) || "initial_balance".equals(table) && "enterprise".equals(ownership))
            && (!CROSS_AUTHORIZATION_REVISION.equals(source) || ("cross_tenant_authorization".equals(table) || "cross_tenant_assignment".equals(table)) && "public".equals(ownership))
            && (!WECOM_SESSION_SNAPSHOT.equals(source) || ("wecom_login_session".equals(table) || "wecom_login_attempt".equals(table)) && "public".equals(ownership))
            && (!LOGIN_LOCK_REVISION.equals(source) || "platform_identity_user".equals(table) && "public".equals(ownership))
            && (!WECOM_RECOVERY_ATTEMPT.equals(source) || "wecom_login_attempt".equals(table) && "public".equals(ownership))
            && (!WECOM_SOURCE_EPOCH.equals(source) || "wecom_config".equals(table) && "enterprise".equals(ownership))
            && (!VOUCHER_CREATOR.equals(source) || ("voucher".equals(table) || "voucher_entry_template".equals(table))
                && "enterprise".equals(ownership));
    }
    static boolean matchesTable(String source, String table, String ownership) {
        return isAllowed(source) && !SHARED_AUXILIARY_PRESET_RECORDS.equals(source)
            && !AUDIT_EVENT_SCHEMA_VERSION.equals(source) && !VOUCHER_CREATOR.equals(source) && !ROLE_REVISION.equals(source) && !SUBJECT_IDENTITY.equals(source)
            && !SUBJECT_LIFECYCLE.equals(source) && !SUBJECT_CODE_RETIRED.equals(source)
            && !BANK_ACCOUNT_PROTECTION.equals(source) && !AUXILIARY_VALUE_NAME_KEYS.equals(source) && !AUXILIARY_PROJECT_PARENT.equals(source)
            && !AUXILIARY_RULE_DEFINITION.equals(source) && !TenantPeriodObligationSchema.SOURCE.equals(source) && !ASSET_BASIS_SOURCE.equals(source)
            && !ASSET_CREATOR_SOURCE.equals(source)
            && !FIRST_MIGRATION_SOURCE.equals(source) && !VOUCHER_FILES_GROUPS_SOURCE.equals(source)
            && (!AUXILIARY_RULE_TEMPLATE.equals(source) || "auxiliary_rule".equals(table) && "enterprise".equals(ownership))
            && (!AUXILIARY_VALUE_NAME_KEYS_TEMPLATE.equals(source) || "auxiliary_value".equals(table) && "enterprise".equals(ownership))
            && (!BANK_ACCOUNT_PROTECTED_TEMPLATE.equals(source) || "fund_account".equals(table) && "enterprise".equals(ownership))
            && !INITIAL_BALANCE_DIRECTION.equals(source) && !VOUCHER_EVER_POSTED.equals(source) && !VOUCHER_FORMAL_SEQUENCE.equals(source)
            && !VOUCHER_DRAFT_REVISION.equals(source) && !VOUCHER_ATTACHED_DOCUMENT_COUNT.equals(source)
            && !MEMBER_REVISION.equals(source) && !ROLE_REMARK.equals(source)
            && !LOGIN_LOCK_REVISION.equals(source) && !WECOM_SESSION_SNAPSHOT.equals(source) && !WECOM_SOURCE_EPOCH.equals(source) && !WECOM_RECOVERY_ATTEMPT.equals(source)
            && (!FIELD_RULES.equals(source)
            || "role_field_permission".equals(table) && "enterprise".equals(ownership))
            && (!INITIALIZATION_COMPONENTS.equals(source)
            || "initialization_component".equals(table) && "enterprise".equals(ownership))
            && (!(WECOM_CONFIGURATION.equals(source) || WECOM_CONFIGURATION_CURRENT.equals(source))
            || "wecom_config".equals(table) && "enterprise".equals(ownership))
            && (!AUDIT_IDENTITY.equals(source)
            || "audit_identity_guard".equals(table) && "enterprise".equals(ownership))
            && (!AUDIT_ARCHIVE.equals(source)
            || ("audit_archive_batch".equals(table)
                || "audit_archive_object".equals(table) || "audit_archive_index".equals(table)
                || "audit_archive_pin".equals(table)) && "enterprise".equals(ownership))
            && (!PERIOD_CLOSE_COMMAND.equals(source)
            || "accounting_period_close_command".equals(table) && "enterprise".equals(ownership))
            && (!NOTICE_RELIABLE.equals(source)
            || ("notice_event_intent".equals(table) || "notice_recipient_receipt".equals(table)
                || "notice_channel_task".equals(table) || "notice_delivery_attempt".equals(table))
                && "enterprise".equals(ownership))
            && (!PLATFORM_NOTICE_RELIABLE.equals(source)
            || ("platform_identity_notice_event_intent".equals(table)
                || "platform_identity_notice_recipient_receipt".equals(table)
                || "platform_identity_notice_channel_task".equals(table)
                || "platform_identity_notice_delivery_attempt".equals(table)) && "public".equals(ownership))
            && (!PASSWORD_HISTORY.equals(source)
            || "identity_password_history".equals(table) && "public".equals(ownership))
            && (!PASSWORD_RECOVERY.equals(source)
            || ("identity_password_recovery_request".equals(table) || "identity_password_recovery_verification".equals(table)) && "public".equals(ownership))
            && (!CROSS_AUTHORIZATION_REVISION.equals(source) || "cross_tenant_assignment_revision".equals(table) && "public".equals(ownership))
            && (!NOTICE_CHANNEL_PREFERENCE.equals(source) || "notice_channel_preference".equals(table) && "enterprise".equals(ownership))
            && (!WECOM_BINDING_REVIEW.equals(source) || "wecom_binding_review".equals(table) && "enterprise".equals(ownership))
            && (!WECOM_FIRST_VERIFICATION_BUDGET.equals(source) || "wecom_first_verification_budget".equals(table) && "enterprise".equals(ownership))
            && (!IDENTITY_CHANNEL_PREFERENCE.equals(source) || "platform_identity_notice_channel_preference".equals(table) && "public".equals(ownership))
            && (!GLOBAL_IDENTITY_COVERAGE.equals(source)
            || "global_login_identity_coverage".equals(table) && "public".equals(ownership))
            && (!IDENTITY_QUALIFICATION.equals(source)
            || ("identity_qualification_anchor".equals(table) || "identity_qualification_target".equals(table))
                && "public".equals(ownership))
            && (!WECOM_SESSION.equals(source)
            || "wecom_login_session".equals(table) && "public".equals(ownership))
            && (!PLATFORM_AUDIT_IDENTITY.equals(source)
            || "platform_audit_identity_guard".equals(table) && "public".equals(ownership))
            && (!PLATFORM_BUSINESS_AUDIT.equals(source)
            || "platform_business_audit_event".equals(table) && "public".equals(ownership))
            && (!PLATFORM_AUDIT_ARCHIVE.equals(source)
            || ("platform_audit_archive_batch".equals(table)
                || "platform_audit_archive_object".equals(table) || "platform_audit_archive_index".equals(table)
                || "platform_audit_archive_pin".equals(table)) && "public".equals(ownership))
            && (!PASSWORD_LOGIN_SESSION.equals(source)
            || "identity_password_session".equals(table) && "public".equals(ownership))
            && (!FUND_MASTER_REQUEST.equals(source) || "fund_master_request".equals(table) && "enterprise".equals(ownership))
            && (!BUSINESS_IMPORT_BATCH.equals(source) || "business_import_batch".equals(table) && "enterprise".equals(ownership))
            && (!MIGRATION_SUPPLEMENT_SOURCE.equals(source) || "migration_supplement".equals(table) && "enterprise".equals(ownership))
            && (!ASSET_LABEL_SOURCE.equals(source) || "asset_label_record".equals(table) && "enterprise".equals(ownership))
            && (!RULE_MAPPING_SOURCE.equals(source) || "enterprise".equals(ownership)
                && ("accounting_rule_version".equals(table) || "accounting_mapping_version".equals(table)))
            && (!FEEDBACK_SOURCE.equals(source) || "enterprise".equals(ownership) && "feedback".equals(table))
            && (!ACCOUNTING_GENERATION_SOURCE.equals(source) || "enterprise".equals(ownership)
                && ("accounting_event_generation".equals(table) || "accounting_generation_item".equals(table)))
            && (!EXTERNAL_SYSTEM_SOURCE.equals(source) || "enterprise".equals(ownership)
                && ("external_system".equals(table) || "external_credential".equals(table) || "external_type_version".equals(table)))
            && (!PRINT_VERSIONS.equals(source) || "print_template_version".equals(table) && "enterprise".equals(ownership))
            && (!PLATFORM_PRINT_VERSIONS.equals(source) || "platform_system_print_template_version".equals(table) && "public".equals(ownership))
            && (!AUXILIARY_TYPE_PRESET_VERSION.equals(source)
            || "system_auxiliary_type_preset_version".equals(table) && "public".equals(ownership))
            && (!PUBLIC_LOGIN_CHALLENGE.equals(source)
            || "public_login_challenge".equals(table) && "public".equals(ownership))
            && (!INITIAL_BALANCE_COMBINATION.equals(source)
            || ("initial_balance_combo".equals(table) || "initial_balance_combo_value".equals(table))
                && "enterprise".equals(ownership))
            && (!VOUCHER_CORRECTION.equals(source)
            || ("voucher_correction".equals(table) || "voucher_correction_range".equals(table))
                && "enterprise".equals(ownership))
            && (!BUSINESS_NUMBER_RESERVATION.equals(source)
            || "business_number_reservation".equals(table) && "enterprise".equals(ownership))
            && (!USER_EXPORT.equals(source) || "user_export".equals(table) && "enterprise".equals(ownership))
            && (!VOUCHER_ENTRY_COMBINATION.equals(source)
            || ("voucher_entry_combination".equals(table) || "voucher_entry_combination_value".equals(table))
                && "enterprise".equals(ownership));
    }
}
