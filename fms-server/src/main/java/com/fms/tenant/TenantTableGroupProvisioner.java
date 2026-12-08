package com.fms.tenant;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.common.context.RequestContextHolder;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.ConnectionHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 创建或精确核验固定清单的企业空表；永久建表仅在业务事务外执行。 */
@Service
public final class TenantTableGroupProvisioner {
    private static final String DEPLOYED_CATALOG_SHA256 = "FMS_TENANT_CATALOG_SHA256";
    private static final String DEPLOYED_NATIVE_SHA256 = "FMS_TENANT_NATIVE_STRUCTURE_SHA256";
    private static final Logger LOG = LoggerFactory.getLogger(TenantTableGroupProvisioner.class);
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Pattern CREATE_STATEMENT = Pattern.compile("(?is)CREATE\\s+TABLE\\b.*?;");
    private static final Pattern TABLE_NAME = Pattern.compile(
        "(?is)^\\s*CREATE\\s+TABLE\\s+(?:IF\\s+NOT\\s+EXISTS\\s+)?`\\$\\{tenant_code}_([a-z0-9_]+)`");
    private static final Pattern NATIVE_SHOW_CREATE_HEADER = Pattern.compile(
        "(?is)^\\s*CREATE\\s+TEMPORARY\\s+TABLE\\s+`([^`]+)`(?=\\s*\\()"
    );
    private final JdbcTemplate jdbcTemplate;
    private final DataSource primaryDataSource;

    public TenantTableGroupProvisioner(JdbcTemplate jdbcTemplate, DataSource primaryDataSource) {
        this.jdbcTemplate = jdbcTemplate;
        this.primaryDataSource = primaryDataSource;
    }

    public String currentCatalogSha256() {
        return loadCatalog().sha256();
    }

    void requireCurrentCatalogFile(String expectedSha256) {
        try {
            Path path = findProjectRoot().resolve("sql/tenant-table-catalog.json");
            if (!expectedSha256.equals(sha256(Files.readAllBytes(path)))) throw invalidCatalog();
        } catch (IOException | NoSuchAlgorithmException unavailable) {
            throw invalidCatalog();
        }
    }

    String fixedSourceSha256(String source, String expectedCatalogSha256) {
        Catalog catalog = loadCatalog();
        requireCatalogSha256(catalog, expectedCatalogSha256);
        return fixedSourceSha256(source, catalog);
    }

    private static String fixedSourceSha256(String source, Catalog catalog) {
        if (!Set.of(TenantTableDefinitionSources.AUDIT_EVENT_SCHEMA_VERSION,
                TenantTableDefinitionSources.INITIALIZATION_COMPONENTS,
                TenantTableDefinitionSources.AUDIT_ARCHIVE, TenantTableDefinitionSources.NOTICE_RELIABLE,
                TenantTableDefinitionSources.VOUCHER_CREATOR, TenantTableDefinitionSources.WECOM_SOURCE_EPOCH,
                TenantTableDefinitionSources.PERIOD_CLOSE_COMMAND, TenantPeriodObligationSchema.SOURCE, TenantTableDefinitionSources.ASSET_BASIS_SOURCE,
                TenantTableDefinitionSources.FIRST_MIGRATION_SOURCE, TenantTableDefinitionSources.VOUCHER_FILES_GROUPS_SOURCE,
                TenantTableDefinitionSources.MIGRATION_SUPPLEMENT_SOURCE, TenantTableDefinitionSources.ASSET_LABEL_SOURCE,
                TenantTableDefinitionSources.RULE_MAPPING_SOURCE, TenantTableDefinitionSources.FEEDBACK_SOURCE,
                TenantTableDefinitionSources.EXTERNAL_SYSTEM_SOURCE, TenantTableDefinitionSources.ASSET_CREATOR_SOURCE,
                TenantTableDefinitionSources.ROLE_REVISION, TenantTableDefinitionSources.SUBJECT_IDENTITY, TenantTableDefinitionSources.NOTICE_CHANNEL_PREFERENCE,
                TenantTableDefinitionSources.WECOM_BINDING_REVIEW, TenantTableDefinitionSources.WECOM_FIRST_VERIFICATION_BUDGET,
                TenantTableDefinitionSources.VOUCHER_ENTRY_COMBINATION, TenantTableDefinitionSources.INITIAL_BALANCE_DIRECTION,
                TenantTableDefinitionSources.INITIAL_BALANCE_COMBINATION, TenantTableDefinitionSources.VOUCHER_CORRECTION,
                TenantTableDefinitionSources.VOUCHER_EVER_POSTED, TenantTableDefinitionSources.BUSINESS_NUMBER_RESERVATION,
                TenantTableDefinitionSources.VOUCHER_FORMAL_SEQUENCE, TenantTableDefinitionSources.USER_EXPORT,
                TenantTableDefinitionSources.VOUCHER_DRAFT_REVISION, TenantTableDefinitionSources.VOUCHER_ATTACHED_DOCUMENT_COUNT,
                TenantTableDefinitionSources.MEMBER_REVISION, TenantTableDefinitionSources.ROLE_REMARK,
                TenantTableDefinitionSources.FUND_MASTER_REQUEST, "sql/templates/p4_tenant_tables_template.sql",
                TenantTableDefinitionSources.BUSINESS_IMPORT_BATCH, TenantTableDefinitionSources.SUBJECT_LIFECYCLE,
                TenantTableDefinitionSources.SUBJECT_CODE_RETIRED,
                TenantTableDefinitionSources.AUXILIARY_VALUE_NAME_KEYS, TenantTableDefinitionSources.AUXILIARY_VALUE_NAME_KEYS_TEMPLATE,
                TenantTableDefinitionSources.AUXILIARY_PROJECT_PARENT,
                TenantTableDefinitionSources.AUXILIARY_RULE_DEFINITION, TenantTableDefinitionSources.AUXILIARY_RULE_TEMPLATE,
                "sql/templates/accounting_subject_v1.sql", "sql/templates/auxiliary_v1.sql",
                "sql/templates/accounting_period_v1.sql", "sql/templates/tenant_config_v1.sql",
                TenantTableDefinitionSources.BANK_ACCOUNT_PROTECTION, TenantTableDefinitionSources.BANK_ACCOUNT_PROTECTED_TEMPLATE,
                TenantTableDefinitionSources.PRINT_VERSIONS, "sql/templates/print_template_v1.sql", "sql/templates/p1_tenant_tables_template.sql",
                "sql/templates/voucher_core_v1.sql", "sql/templates/initial_balance_v1.sql", TenantTableDefinitionSources.WECOM_CONFIGURATION_CURRENT,
                TenantTableDefinitionSources.WECOM_CONFIGURATION).contains(source)) throw invalidCatalog();
        String result = null;
        for (JsonNode input : catalog.document().path("definition_inputs")) {
            if (!source.equals(input.path("path").asText())) continue;
            if (result != null) throw invalidCatalog();
            result = input.path("sha256").asText();
        }
        if (result == null || !result.matches("[A-F0-9]{64}")) throw invalidCatalog();
        return result;
    }

    String fixedAuditNativeShowCreate(String expectedCatalogSha256) {
        Catalog catalog = loadCatalog();
        requireCatalogSha256(catalog, expectedCatalogSha256);
        NativeStructureReference reference = catalog.nativeStructureReferences().get("audit_event");
        if (reference == null || reference.showCreate() == null) throw invalidCatalog();
        return reference.showCreate();
    }

    String fixedColumnUpgradeNativeShowCreate(String logicalName, String expectedCatalogSha256) {
        if (!Set.of("accounting_subject", "accounting_subject_version", "accounting_subject_year_version",
                "accounting_subject_year_event", "initial_balance", "voucher", "user", "role",
                "print_template", "fund_account", "settlement_method", "auxiliary_value", "auxiliary_rule").contains(logicalName)) throw invalidCatalog();
        Catalog catalog = loadCatalog();
        requireCatalogSha256(catalog, expectedCatalogSha256);
        NativeStructureReference reference = catalog.nativeStructureReferences().get(logicalName);
        if (reference == null || reference.showCreate() == null) throw invalidCatalog();
        return reference.showCreate();
    }

    String fixedAuditGuardNativeShowCreate(String expectedCatalogSha256) {
        Catalog catalog = loadCatalog();
        requireCatalogSha256(catalog, expectedCatalogSha256);
        NativeStructureReference reference = catalog.nativeStructureReferences().get("audit_identity_guard");
        if (reference == null || reference.showCreate() == null) throw invalidCatalog();
        return reference.showCreate();
    }

    String fixedTableUpgradeNativeShowCreate(String logicalName, String expectedCatalogSha256) {
        if (!TenantPeriodObligationSchema.TABLES.contains(logicalName) && !TenantTableDefinitionSources.ASSET_BASIS_TABLES.contains(logicalName)
            && !TenantTableDefinitionSources.FIRST_MIGRATION_TABLE.equals(logicalName)
            && !Set.of("audit_archive_batch", "audit_archive_object", "audit_archive_index", "audit_archive_pin",
                "voucher_entry", "voucher_entry_combination", "voucher_entry_combination_value",
                "initial_balance", "initial_balance_combo", "initial_balance_combo_value",
                "voucher", "voucher_correction", "voucher_correction_range", "business_number_reservation", "user_export", "print_template_version",
                "fund_master_request", "business_import_batch", "migration_supplement", "asset_label_record",
                "accounting_rule_version", "accounting_mapping_version", "feedback", "external_system", "external_credential", "external_type_version",
                "accounting_event_generation", "accounting_generation_item", "initialization_component")
            .contains(logicalName)) throw invalidCatalog();
        Catalog catalog = loadCatalog();
        requireCatalogSha256(catalog, expectedCatalogSha256);
        NativeStructureReference reference = catalog.nativeStructureReferences().get(logicalName);
        if (reference == null || reference.showCreate() == null) throw invalidCatalog();
        return reference.showCreate();
    }

    /** 仅供具名通知/凭证/企微升级比较同版真实原生结构；不生成或放宽来源参照。 */
    String fixedNoticeUpgradeNativeShowCreate(String logicalName, String expectedCatalogSha256) {
        if (!Set.of("notice", "notice_event_intent", "notice_recipient_receipt", "notice_channel_task", "notice_delivery_attempt",
                "voucher", "voucher_entry_template", "wecom_config", "accounting_period_close_command", "role", "role_field_permission", "notice_channel_preference", "wecom_binding_review", "wecom_first_verification_budget").contains(logicalName)) throw invalidCatalog();
        Catalog catalog = loadCatalog();
        requireCatalogSha256(catalog, expectedCatalogSha256);
        NativeStructureReference reference = catalog.nativeStructureReferences().get(logicalName);
        if (reference == null || reference.showCreate() == null) throw invalidCatalog();
        return reference.showCreate();
    }

    String fixedSchemaVersionNativeShowCreate(String expectedCatalogSha256) {
        Catalog catalog = loadCatalog();
        requireCatalogSha256(catalog, expectedCatalogSha256);
        NativeStructureReference reference = catalog.nativeStructureReferences().get("schema_version");
        if (reference == null || reference.showCreate() == null) throw invalidCatalog();
        return reference.showCreate();
    }

    public void verifyEmptyTables(String tenantCode, String templateCatalogSha256) {
        Catalog catalog = loadCatalog();
        if (!catalog.sha256().equals(templateCatalogSha256)) {
            throw new TenantLifecycleFenceException("企业表组目录摘要已变化");
        }
        for (RenderedTable table : render(catalog, tenantCode)) verifyExactAndEmpty(table);
    }

    public List<FixedEnterpriseTableDescriptor> fixedEnterpriseTables(
        String tenantCode, String expectedCatalogSha256
    ) {
        TenantCodeValidator.requireValid(tenantCode);
        Catalog catalog = loadCatalog();
        requireCatalogSha256(catalog, expectedCatalogSha256);
        return fixedEnterpriseTables(tenantCode, catalog);
    }

    FixedVersionSourceCatalog fixedVersionSourceCatalog(String tenantCode, String expectedCatalogSha256) {
        TenantCodeValidator.requireValid(tenantCode);
        Catalog catalog = loadCatalog();
        requireCatalogSha256(catalog, expectedCatalogSha256);
        // 同一次版本声明使用同一份已验目录和定义摘要，逐项取摘要无须重新读整套定义。
        return new FixedVersionSourceCatalog(catalog, fixedEnterpriseTables(tenantCode, catalog));
    }

    record FixedTableBuildSource(String logicalName, String physicalName, String sqlSha256, String nativeSha256,
                                 String strictCreateSha256) { }

    /** 维护计划绑定实际建表正文和原生参照，消费方才能识别同名的不同结构。 */
    List<FixedTableBuildSource> fixedTableBuildSources(String tenantCode, String expectedCatalogSha256) {
        Catalog catalog = loadCatalog();
        requireCatalogSha256(catalog, expectedCatalogSha256);
        try {
            List<FixedTableBuildSource> sources = new ArrayList<>();
            for (var table : render(catalog, tenantCode)) sources.add(buildSource(table));
            return List.copyOf(sources);
        } catch (NoSuchAlgorithmException unavailable) {
            throw invalidCatalog();
        }
    }

    private static FixedTableBuildSource buildSource(RenderedTable table) throws NoSuchAlgorithmException {
        if (table.nativeShowCreate() == null) throw invalidCatalog();
        // 会话临时表编号会因采集顺序而变化，使用建表校验同一口径绑定真实结构。
        String nativeStructure = canonicalShowCreate(table.nativeShowCreate(), table.nativeReferenceName());
        return new FixedTableBuildSource(table.logicalName(), table.physicalName(),
            sha256(table.sql().getBytes(StandardCharsets.UTF_8)), sha256(nativeStructure.getBytes(StandardCharsets.UTF_8)),
            sha256(strictCreate(table).getBytes(StandardCharsets.UTF_8)));
    }

    private static String strictCreate(RenderedTable table) {
        return table.sql().replaceFirst("(?i)^\\s*CREATE\\s+TABLE\\s+IF\\s+NOT\\s+EXISTS\\s+", "CREATE TABLE ");
    }

    static final class FixedVersionSourceCatalog {
        private final Catalog catalog;
        private final List<FixedEnterpriseTableDescriptor> tables;

        private FixedVersionSourceCatalog(Catalog catalog, List<FixedEnterpriseTableDescriptor> tables) {
            this.catalog = catalog;
            this.tables = tables;
        }

        List<FixedEnterpriseTableDescriptor> tables() {
            return tables;
        }

        String sourceSha256(String source) {
            return fixedSourceSha256(source, catalog);
        }
    }

    private List<FixedEnterpriseTableDescriptor> fixedEnterpriseTables(String tenantCode, Catalog catalog) {
        Map<String, RenderedTable> rendered = new HashMap<>();
        for (RenderedTable table : render(catalog, tenantCode)) rendered.put(table.logicalName(), table);
        List<FixedEnterpriseTableDescriptor> tables = new ArrayList<>();
        for (JsonNode table : catalog.document().path("tables")) {
            if (!"enterprise".equals(table.path("ownership").asText())) continue;
            String logicalName = table.path("name").asText();
            RenderedTable physical = rendered.get(logicalName);
            if (physical == null) throw invalidCatalog();
            List<FixedColumnDescriptor> columns = new ArrayList<>();
            for (JsonNode column : table.path("columns")) {
                columns.add(new FixedColumnDescriptor(
                    column.path("name").asText(), column.path("type").asText(), column.path("definition").asText()
                ));
            }
            List<String> keys = new ArrayList<>();
            for (JsonNode key : table.path("keys")) keys.add(key.asText());
            tables.add(new FixedEnterpriseTableDescriptor(
                logicalName, physical.physicalName(), table.path("definition_file").asText(),
                table.path("definition_sha256").asText(), columns, keys, catalog.sha256()
            ));
        }
        if (tables.size() != catalog.enterpriseCount()) throw invalidCatalog();
        return List.copyOf(tables);
    }

    public void verifyExactStructureOnly(String tenantCode, String expectedCatalogSha256) {
        TenantCodeValidator.requireValid(tenantCode);
        Catalog catalog = loadCatalog();
        requireCatalogSha256(catalog, expectedCatalogSha256);
        for (RenderedTable table : render(catalog, tenantCode)) verifyExactStructure(table);
    }

    public void prepareEmptyTables(TenantService.TenantCreationGrant grant) {
        if (grant == null) throw new TenantLifecycleFenceException("企业建表能力缺失");
        boolean began = false;
        try {
            grant.begin();
            began = true;
            requireNoPrimaryTransactionOrResource();
            Catalog catalog = loadCatalog();
            if (!catalog.sha256().equals(grant.getTemplateCatalogSha256())) {
                throw new TenantLifecycleFenceException("企业表组目录摘要在创建期间已变化");
            }
            var sample = grant.getComponentSample();
            List<RenderedTable> tables = sample == null ? render(catalog, grant.getTenantCode())
                : renderComponentSample(catalog, grant.getTenantCode(), sample);
            List<RenderedTable> missing = new ArrayList<>();
            for (RenderedTable table : tables) {
                if (tableExists(table.physicalName())) {
                    if (sample != null) throw tableFailure(table, "合成企业表必须从空闲起点准备");
                    verifyExactAndEmpty(table);
                } else {
                    missing.add(table);
                }
            }
            var sampleJournal = sample == null ? null : sample.beginDdlJournal(grant);
            for (RenderedTable table : missing) {
                grant.beforeDdl();
                requireNoPrimaryTransactionOrResource();
                String sql = sample != null
                    ? strictCreate(table) : table.sql().replaceFirst("(?i)^CREATE\\s+TABLE\\s+(?:IF\\s+NOT\\s+EXISTS\\s+)?", "CREATE TABLE IF NOT EXISTS ");
                if (sampleJournal != null) sampleJournal.add(table.physicalName(), sql, "TABLE_STARTED");
                try {
                    jdbcTemplate.execute(sql);
                } catch (RuntimeException failure) {
                    throw tableFailure(table, "企业表组DDL未完成");
                }
                requireNoPrimaryTransactionOrResource();
                grant.afterDdl();
                verifyExactAndEmpty(table);
                if (sampleJournal != null) sampleJournal.add(table.physicalName(), sql, "TABLE_DONE");
            }
            for (RenderedTable table : tables) verifyExactAndEmpty(table);
            if (sample != null) requireComponentAbsent(grant.getTenantCode());
            requireCatalogSha256(loadCatalog(), grant.getTemplateCatalogSha256());
        } finally {
            if (began) grant.finish();
        }
    }

    void verifyEmptyComponentSample(String tenantCode, String catalogSha256, TenantAuditUpgradeCommand.ComponentSamplePreparation sample) {
        Catalog catalog = loadCatalog();
        requireCatalogSha256(catalog, catalogSha256);
        for (var table : renderComponentSample(catalog, tenantCode, sample)) verifyExactAndEmpty(table);
        requireComponentAbsent(tenantCode);
    }

    private List<RenderedTable> renderComponentSample(Catalog catalog, String tenantCode,
        TenantAuditUpgradeCommand.ComponentSamplePreparation sample) {
        sample.requireScope(tenantCode, catalog.sha256());
        requireComponentAbsent(tenantCode);
        var tables = render(catalog, tenantCode).stream().filter(table -> !"initialization_component".equals(table.logicalName()))
            .sorted(java.util.Comparator.comparing(RenderedTable::physicalName)).toList();
        try {
            var sources = new ArrayList<FixedTableBuildSource>();
            for (var table : tables) sources.add(buildSource(table));
            sample.requireTables(sources);
            return tables;
        } catch (NoSuchAlgorithmException unavailable) {
            throw invalidCatalog();
        }
    }

    private void requireComponentAbsent(String tenantCode) {
        if (tableExists(tenantCode.toLowerCase(Locale.ROOT) + "_initialization_component")) {
            throw new TenantLifecycleFenceException("合成企业旧表组已存在初始化组件表");
        }
    }

    private void requireNoPrimaryTransactionOrResource() {
        Object resource = TransactionSynchronizationManager.getResource(primaryDataSource);
        if (TransactionSynchronizationManager.isActualTransactionActive()
            || TransactionSynchronizationManager.isSynchronizationActive()
            || resource instanceof ConnectionHolder) {
            throw new TenantLifecycleFenceException("企业表组DDL不得绑定主库事务或连接");
        }
    }

    private void verifyExactAndEmpty(RenderedTable table) {
        verifyExactStructure(table);
        Integer rows = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM `" + table.physicalName() + "`", Integer.class);
        if (rows == null || rows != 0) throw tableFailure(table, "企业表组残留非空数据");
    }

    private void verifyExactStructure(RenderedTable table) {
        String actual = jdbcTemplate.query(
            "SHOW CREATE TABLE `" + table.physicalName() + "`",
            resultSet -> {
                if (!resultSet.next()) throw tableFailure(table, "企业表组结构读取失败");
                String createSql = resultSet.getString(2);
                if (createSql == null || resultSet.next()) {
                    throw tableFailure(table, "企业表组结构读取失败");
                }
                return createSql;
            }
        );
        if (!canonicalShowCreate(actual, table.physicalName())
            .equals(canonicalShowCreate(table.nativeShowCreate(), table.nativeReferenceName()))) {
            throw tableFailure(table, "企业表组结构与固定模板不一致");
        }
    }

    private static TenantLifecycleFenceException tableFailure(RenderedTable table, String message) {
        var request = RequestContextHolder.get();
        LOG.warn("{}，逻辑表={}，requestId={}", message, table.logicalName(), request == null ? null : request.requestId());
        return new TenantLifecycleFenceException(message + "：" + table.logicalName());
    }

    private static String canonicalShowCreate(String showSql, String expectedName) {
        return TenantTableStructure.canonicalShowCreate(showSql, expectedName);
    }

    private static void requireCatalogSha256(Catalog catalog, String expectedCatalogSha256) {
        if (expectedCatalogSha256 == null || !catalog.sha256().equals(expectedCatalogSha256)) {
            throw new TenantLifecycleFenceException("企业表组目录摘要已变化");
        }
    }

    private boolean tableExists(String tableName) {
        Integer count = jdbcTemplate.queryForObject("""
            SELECT COUNT(*) FROM information_schema.tables
            WHERE table_schema = DATABASE() AND table_name = ?
            """, Integer.class, tableName);
        if (count == null || count < 0 || count > 1) {
            throw new TenantLifecycleFenceException("企业表组目录核验失败");
        }
        return count == 1;
    }

    private Catalog loadCatalog() {
        try {
            Path root = findProjectRoot();
            Path catalogPath = root.resolve("sql/tenant-table-catalog.json");
            byte[] catalogBytes = Files.readAllBytes(catalogPath);
            JsonNode catalog = JSON.readTree(catalogBytes);
            if (catalog == null || catalog.path("format_version").asInt(-1) != 1
                || !catalog.path("tables").isArray() || !catalog.path("definition_inputs").isArray()) {
                throw invalidCatalog();
            }
            Map<String, String> sourceHashes = new HashMap<>();
            for (JsonNode source : catalog.path("definition_inputs")) {
                String relative = source.path("path").asText();
                String expected = source.path("sha256").asText();
                if (!TenantTableDefinitionSources.isAllowed(relative)
                    || !expected.matches("[A-F0-9]{64}") || sourceHashes.containsKey(relative)) {
                    throw invalidCatalog();
                }
                Path sourcePath = root.resolve(relative).normalize();
                if (!sourcePath.startsWith(root) || !Files.isRegularFile(sourcePath)
                    || !expected.equals(sha256(Files.readAllBytes(sourcePath)))) {
                    throw invalidCatalog();
                }
                sourceHashes.put(relative, expected);
            }
            Set<String> enterpriseFiles = new HashSet<>();
            Set<String> enterpriseDependencies = new HashSet<>();
            Set<String> enterpriseNames = new HashSet<>();
            Set<String> publicNames = new HashSet<>();
            for (JsonNode table : catalog.path("tables")) {
                String name = table.path("name").asText();
                String ownership = table.path("ownership").asText();
                String file = table.path("definition_file").asText();
                String expected = table.path("definition_sha256").asText();
                if (!TenantTableDefinitionSources.matchesTable(file, name, ownership)) throw invalidCatalog();
                if (!name.matches("[a-z][a-z0-9_]*") || !sourceHashes.containsKey(file)
                    || !expected.matches("[A-F0-9]{64}") || !expected.equals(sourceHashes.get(file))) {
                    throw invalidCatalog();
                }
                int ruleUpdates = 0;
                int nameKeyUpdates = 0;
                int projectParentUpdates = 0;
                int codeRetiredUpdates = 0;
                int periodUpdates = 0;
                int assetBasisUpdates = 0;
                int assetCreatorUpdates = 0;
                int firstMigrationUpdates = 0;
                int voucherFilesGroupsUpdates = 0;
                int voucherDraftUpdates = 0;
                int attachedDocumentUpdates = 0;
                for (JsonNode update : table.path("definition_updates")) {
                    if (!TenantTableDefinitionSources.matchesUpdate(update.path("path").asText(), name, ownership)
                        || !sourceHashes.containsKey(update.path("path").asText())
                        || !sourceHashes.get(update.path("path").asText()).equals(update.path("sha256").asText())) {
                        throw invalidCatalog();
                    }
                    if ("enterprise".equals(ownership)) enterpriseDependencies.add(update.path("path").asText());
                    if (TenantTableDefinitionSources.AUXILIARY_RULE_DEFINITION.equals(update.path("path").asText())) ruleUpdates++;
                    if (TenantTableDefinitionSources.AUXILIARY_VALUE_NAME_KEYS.equals(update.path("path").asText())) nameKeyUpdates++;
                    if (TenantTableDefinitionSources.AUXILIARY_PROJECT_PARENT.equals(update.path("path").asText())) projectParentUpdates++;
                    if (TenantTableDefinitionSources.SUBJECT_CODE_RETIRED.equals(update.path("path").asText())) codeRetiredUpdates++;
                    if (TenantTableDefinitionSources.ASSET_BASIS_SOURCE.equals(update.path("path").asText())) assetBasisUpdates++;
                    if (TenantTableDefinitionSources.ASSET_CREATOR_SOURCE.equals(update.path("path").asText())) assetCreatorUpdates++;
                    if (TenantTableDefinitionSources.FIRST_MIGRATION_SOURCE.equals(update.path("path").asText())) firstMigrationUpdates++;
                    if (TenantTableDefinitionSources.VOUCHER_FILES_GROUPS_SOURCE.equals(update.path("path").asText())) voucherFilesGroupsUpdates++;
                    if (TenantPeriodObligationSchema.SOURCE.equals(update.path("path").asText())) periodUpdates++;
                    if (TenantTableDefinitionSources.VOUCHER_DRAFT_REVISION.equals(update.path("path").asText())) voucherDraftUpdates++;
                    if (TenantTableDefinitionSources.VOUCHER_ATTACHED_DOCUMENT_COUNT.equals(update.path("path").asText())) attachedDocumentUpdates++;
                }
                boolean auxiliaryRule = "enterprise".equals(ownership) && "auxiliary_rule".equals(name);
                if (TenantTableDefinitionSources.AUXILIARY_RULE_TEMPLATE.equals(file) != auxiliaryRule
                    || ruleUpdates != (auxiliaryRule ? 1 : 0)) throw invalidCatalog();
                int expectedAuxiliaryUpdates = TenantTableDefinitionSources.AUXILIARY_VALUE_NAME_KEYS_TEMPLATE.equals(file) ? 1 : 0;
                if (nameKeyUpdates != expectedAuxiliaryUpdates || projectParentUpdates != expectedAuxiliaryUpdates) throw invalidCatalog();
                if (codeRetiredUpdates != ("enterprise".equals(ownership) && "accounting_subject_version".equals(name) ? 1 : 0)) throw invalidCatalog();
                if (assetBasisUpdates != ("enterprise".equals(ownership) && TenantTableDefinitionSources.ASSET_BASIS_TABLES.contains(name) ? 1 : 0)) throw invalidCatalog();
                if (assetCreatorUpdates != ("enterprise".equals(ownership) && "fixed_asset".equals(name) ? 1 : 0)) throw invalidCatalog();
                if (firstMigrationUpdates != ("enterprise".equals(ownership) && TenantTableDefinitionSources.FIRST_MIGRATION_TABLE.equals(name) ? 1 : 0)) throw invalidCatalog();
                if (voucherFilesGroupsUpdates != ("enterprise".equals(ownership) && TenantTableDefinitionSources.VOUCHER_FILES_GROUPS_TABLES.contains(name) ? 1 : 0)) throw invalidCatalog();
                if (periodUpdates != ("enterprise".equals(ownership) && TenantPeriodObligationSchema.TABLES.contains(name) ? 1 : 0)) throw invalidCatalog();
                int expectedVoucherUpdates = "enterprise".equals(ownership) && "voucher".equals(name) ? 1 : 0;
                if (voucherDraftUpdates != expectedVoucherUpdates || attachedDocumentUpdates != expectedVoucherUpdates) throw invalidCatalog();
                if ("enterprise".equals(ownership)) {
                    if (!enterpriseNames.add(name)) throw invalidCatalog();
                    enterpriseFiles.add(file);
                    enterpriseDependencies.add(file);
                } else if ("public".equals(ownership)) {
                    if (!publicNames.add(name)) throw invalidCatalog();
                } else {
                    throw invalidCatalog();
                }
            }
            String catalogSha256 = sha256(catalogBytes);
            Map<String, NativeStructureReference> nativeStructureReferences;
            String deployedCatalog = System.getenv(DEPLOYED_CATALOG_SHA256);
            if (deployedCatalog != null || System.getenv(DEPLOYED_NATIVE_SHA256) != null
                || Files.exists(root.resolve("tenant-native-structure.json"))) {
                if (!catalogSha256.equals(deployedCatalog)) {
                    throw new TenantLifecycleFenceException("运行表目录与部署版本不一致");
                }
                byte[] nativeBytes = Files.readAllBytes(root.resolve("tenant-native-structure.json"));
                if (!sha256(nativeBytes).equals(System.getenv(DEPLOYED_NATIVE_SHA256))) {
                    throw new TenantLifecycleFenceException("企业表原生结构与部署版本不一致");
                }
                nativeStructureReferences = validateNativeStructureReferences(
                    JSON.readTree(nativeBytes), enterpriseNames, definitionInputsSha256(sourceHashes)
                );
            } else {
                nativeStructureReferences = validateNativeStructureBinding(
                    catalog.path("native_structure_reference"), enterpriseNames, enterpriseDependencies, sourceHashes
                );
            }
            List<String> actualTemplateFiles;
            try (var files = Files.list(root.resolve("sql/templates"))) {
                actualTemplateFiles = files.filter(Files::isRegularFile).map(root::relativize)
                    .map(Path::toString).map(value -> value.replace('\\', '/'))
                    .map(value -> "sql/" + value.substring("sql/".length()))
                    .sorted().toList();
            }
            if (enterpriseNames.isEmpty() || publicNames.isEmpty()
                || !actualTemplateFiles.equals(enterpriseFiles.stream().filter(TenantTableDefinitionSources::isBaseTemplate).sorted().toList())) {
                throw invalidCatalog();
            }
            return new Catalog(root, catalog, catalogSha256, publicNames, nativeStructureReferences, enterpriseNames.size());
        } catch (IOException | NoSuchAlgorithmException invalid) {
            throw new TenantLifecycleFenceException("企业表组目录或模板读取失败");
        }
    }

    private List<RenderedTable> render(Catalog catalog, String tenantCode) {
        TenantCodeValidator.requireValid(tenantCode);
        Map<String, JsonNode> definitions = new HashMap<>();
        for (JsonNode table : catalog.document().path("tables")) {
            if ("enterprise".equals(table.path("ownership").asText())) {
                String name = table.path("name").asText();
                if (definitions.put(name, table) != null) throw invalidCatalog();
            }
        }
        List<RenderedTable> rendered = new ArrayList<>();
        List<String> periodUpdates;
        List<String> assetBasisUpdates;
        String assetCreatorUpdate;
        String firstMigrationUpdate;
        List<String> voucherFilesGroupsUpdates;
        try {
            periodUpdates = TenantPeriodObligationSchema.statements(catalog.root());
            assetBasisUpdates = TenantPeriodObligationSchema.assetBasisStatements(catalog.root());
            assetCreatorUpdate = TenantPeriodObligationSchema.assetCreatorStatements(catalog.root()).getFirst();
            firstMigrationUpdate = TenantPeriodObligationSchema.firstMigrationStatements(catalog.root()).getFirst();
            voucherFilesGroupsUpdates = TenantPeriodObligationSchema.voucherAttachmentAndGroupStatements(catalog.root());
        } catch (IOException invalid) {
            throw new TenantLifecycleFenceException("企业表结构增量定义读取失败");
        }
        for (String file : definitions.values().stream().map(row -> row.path("definition_file").asText()).distinct().toList()) {
            try {
                String raw = Files.readString(catalog.root().resolve(file), StandardCharsets.UTF_8);
                String withoutLeadingComments = raw.lines().filter(line -> !line.matches("^\\s*--.*$"))
                    .reduce((left, right) -> left + "\n" + right).orElse("");
                Matcher matcher = CREATE_STATEMENT.matcher(withoutLeadingComments);
                while (matcher.find()) {
                    String statement = matcher.group().trim();
                    Matcher tableName = TABLE_NAME.matcher(statement);
                    if (!tableName.find()) throw invalidCatalog();
                    String logicalName = tableName.group(1);
                    JsonNode definition = definitions.get(logicalName);
                    if (definition == null || !file.equals(definition.path("definition_file").asText())) continue;
                    String physicalName = tenantCode.toLowerCase(Locale.ROOT) + "_" + logicalName;
                    if (physicalName.length() > 64 || !physicalName.matches("[a-z][a-z0-9_]*")
                        || catalog.publicNames().contains(physicalName)) throw invalidCatalog();
                    int periodIndex = TenantPeriodObligationSchema.TABLES.indexOf(logicalName);
                    if (periodIndex >= 0) statement = TenantPeriodObligationSchema.extendCreate(statement, definition, periodUpdates.get(periodIndex));
                    int assetIndex = TenantTableDefinitionSources.ASSET_BASIS_TABLES.indexOf(logicalName);
                    if (assetIndex >= 0) {
                        String additions = assetBasisUpdates.get(assetIndex);
                        // 两次增量按原版本顺序合并，最终卡片只核一次完整的目录字段和索引后缀。
                        if ("fixed_asset".equals(logicalName)) additions += ",\n" + assetCreatorUpdate.substring(assetCreatorUpdate.indexOf('\n') + 1);
                        statement = TenantPeriodObligationSchema.extendCreate(statement, definition, additions);
                    }
                    if (TenantTableDefinitionSources.FIRST_MIGRATION_TABLE.equals(logicalName))
                        statement = TenantPeriodObligationSchema.extendCreate(statement, definition, firstMigrationUpdate);
                    int voucherFilesGroupsIndex = TenantTableDefinitionSources.VOUCHER_FILES_GROUPS_TABLES.indexOf(logicalName);
                    if (voucherFilesGroupsIndex >= 0)
                        statement = TenantPeriodObligationSchema.extendCreate(statement, definition, voucherFilesGroupsUpdates.get(voucherFilesGroupsIndex));
                    String sql = new TenantTableTemplateRenderer().render(statement, tenantCode);
                    NativeStructureReference nativeReference = catalog.nativeStructureReferences().get(logicalName);
                    if (nativeReference == null) throw new TenantLifecycleFenceException("缺少企业表结构：" + logicalName);
                    rendered.add(new RenderedTable(
                        logicalName, physicalName, sql, nativeReference.referenceName(), nativeReference.showCreate()
                    ));
                }
            } catch (IOException invalid) {
                throw new TenantLifecycleFenceException("企业表组模板读取失败");
            }
        }
        rendered.sort(Comparator.comparing(RenderedTable::logicalName));
        if (rendered.size() != catalog.enterpriseCount()
            || rendered.stream().map(RenderedTable::logicalName).distinct().count() != rendered.size()) {
            throw invalidCatalog();
        }
        return List.copyOf(rendered);
    }

    private static Path findProjectRoot() throws IOException {
        Path current = Path.of(System.getProperty("user.dir")).toRealPath();
        if (System.getenv(DEPLOYED_CATALOG_SHA256) != null || System.getenv(DEPLOYED_NATIVE_SHA256) != null) return current;
        while (current != null) {
            if (Files.isDirectory(current.resolve("sql/templates"))
                && Files.isRegularFile(current.resolve("sql/tenant-table-catalog.json"))) return current;
            current = current.getParent();
        }
        throw new IOException("Project SQL catalog not found");
    }

    private static String sha256(byte[] bytes) throws NoSuchAlgorithmException {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
        StringBuilder text = new StringBuilder(64);
        for (byte value : digest) text.append(String.format(Locale.ROOT, "%02X", value));
        return text.toString();
    }

    private static String definitionInputsSha256(Map<String, String> sourceHashes) throws NoSuchAlgorithmException {
        List<String> canonicalInputs = sourceHashes.entrySet().stream()
            .sorted(Map.Entry.comparingByKey())
            .map(source -> source.getKey() + "|" + source.getValue())
            .toList();
        return sha256(String.join("\n", canonicalInputs).getBytes(StandardCharsets.UTF_8));
    }

    private static final String WECOM_CREATE_SPEC = """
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
        """;

    private static boolean validWecomAttemptCreate(String sql) {
        List<String> actual = wecomCreateTokens(sql);
        return actual != null && actual.equals(wecomCreateTokens(WECOM_CREATE_SPEC));
    }

    private static List<String> wecomCreateTokens(String sql) {
        var tokens = new java.util.ArrayList<String>();
        var matcher = java.util.regex.Pattern.compile(
            "(?<space>[ \t\r\n\f]+)|(?<comment>--(?=[ \t\r\n\f]|$)[^\r\n]*)|(?<literal>'[^'\\\\]*')|"
            + "(?<word>[A-Za-z_][A-Za-z0-9_$]*)|(?<symbol>.)", java.util.regex.Pattern.DOTALL).matcher(sql);
        while (matcher.find()) {
            if (matcher.group("space") != null || matcher.group("comment") != null) continue;
            String value = matcher.group();
            if (matcher.group("literal") != null) {
                int size = tokens.size();
                if (!(size > 0 && tokens.get(size - 1).equals("COMMENT")
                    || size > 1 && tokens.get(size - 2).equals("COMMENT") && tokens.get(size - 1).equals("="))) return null;
                tokens.add("'_'");
            } else {
                if (matcher.group("word") == null && !value.matches("[(),;=0-9]")) return null;
                tokens.add(value);
            }
        }
        return tokens;
    }

    private static Map<String, NativeStructureReference> validateNativeStructureBinding(
        JsonNode binding, Set<String> enterpriseNames, Set<String> enterpriseDependencies,
        Map<String, String> sourceHashes
    ) throws NoSuchAlgorithmException {
        if (binding.path("format_version").isIntegralNumber() && binding.path("format_version").intValue() == 1) {
            return validateNativeStructureReferences(binding, enterpriseNames, definitionInputsSha256(sourceHashes));
        }
        if (!binding.isObject() || binding.size() != 4 || !binding.path("format_version").isIntegralNumber()
            || !binding.path("format_version").canConvertToInt() || binding.path("format_version").intValue() != 2 || !"8.0.12".equals(binding.path("mysql_version").asText())
            || !binding.path("baseline").isObject() || binding.path("baseline").size() != 2
            || !binding.path("baseline").path("definition_inputs").isArray()
            || !binding.path("public_definition_inputs").isArray()) {
            throw invalidCatalog();
        }
        Map<String, String> baseline = new HashMap<>();
        for (JsonNode input : binding.path("baseline").path("definition_inputs")) {
            String path = input.path("path").asText();
            String hash = input.path("sha256").asText();
            if (!input.isObject() || input.size() != 2 || !input.path("path").isTextual()
                || !input.path("sha256").isTextual() || !hash.matches("[A-F0-9]{64}")
                || !hash.equals(sourceHashes.get(path)) || baseline.putIfAbsent(path, hash) != null) throw invalidCatalog();
        }
        String creationPath = "sql/migrations/tenant-directory/V1_13_0__tenant_creation_command_snapshot.sql";
        String wecomPath = "sql/migrations/tenant-directory/V1_14_0__wecom_login_attempt.sql";
        List<String> paths = sourceHashes.containsKey(wecomPath) ? List.of(creationPath, wecomPath) : List.of(creationPath);
        if (binding.path("public_definition_inputs").size() != paths.size()
            || baseline.size() + paths.size() != sourceHashes.size() || !baseline.keySet().containsAll(enterpriseDependencies)) {
            throw invalidCatalog();
        }
        for (int i = 0; i < paths.size(); i++) {
            String path = paths.get(i);
            JsonNode addition = binding.path("public_definition_inputs").get(i);
            if (!addition.isObject() || addition.size() != 3 || !addition.path("path").isTextual()
                || !path.equals(addition.path("path").asText()) || !addition.path("sha256").isTextual()
                || !addition.path("sql").isTextual() || !addition.path("sha256").asText().equals(sourceHashes.get(path))
                || baseline.containsKey(path)) throw invalidCatalog();
            String sql = addition.path("sql").asText();
            if (!StandardCharsets.UTF_8.newEncoder().canEncode(sql)
                || !addition.path("sha256").asText().equals(sha256(sql.getBytes(StandardCharsets.UTF_8)))) throw invalidCatalog();
            if (path.equals(creationPath)) {
                if (!sql.matches("\\A(?:\\s|--[ \\t][^\\r\\n]*(?:\\r?\\n|\\z))*ALTER\\s+TABLE\\s+tenant_creation_reservation\\s+"
                    + "ADD\\s+COLUMN\\s+request_sha256\\s+CHAR\\(64\\)\\s+NULL\\s+COMMENT\\s+'[^'\\\\]*'\\s*,\\s*"
                    + "ADD\\s+COLUMN\\s+command_snapshot_json\\s+JSON\\s+NULL\\s+COMMENT\\s+'[^'\\\\]*'\\s*;\\s*\\z")) throw invalidCatalog();
            } else if (!validWecomAttemptCreate(sql)) throw invalidCatalog();
        }
        // 旧来源清单及原生参照原样核验；公共增量不取得企业结构证明能力。
        JsonNode reference = binding.path("baseline").path("native_structure_reference");
        JsonNode format = reference.path("format_version");
        if (!reference.isObject() || reference.size() != 4 || !format.isIntegralNumber()
            || !format.canConvertToInt() || format.intValue() != 1 || !reference.path("tables").isArray()) throw invalidCatalog();
        for (JsonNode table : reference.path("tables")) {
            if (!table.isObject() || table.size() != 3) throw invalidCatalog();
        }
        return validateNativeStructureReferences(reference, enterpriseNames, definitionInputsSha256(baseline));
    }

    private static Map<String, NativeStructureReference> validateNativeStructureReferences(
        JsonNode nativeReference, Set<String> enterpriseNames, String expectedInputsSha256
    ) {
        if (!nativeReference.isObject()
            || !nativeReference.path("format_version").isIntegralNumber()
            || nativeReference.path("format_version").intValue() != 1
            || !nativeReference.path("definition_inputs_sha256").isTextual()
            || !nativeReference.path("definition_inputs_sha256").asText().matches("[A-F0-9]{64}")
            || !expectedInputsSha256.equals(nativeReference.path("definition_inputs_sha256").asText())
            || !nativeReference.path("mysql_version").isTextual()
            || !"8.0.12".equals(nativeReference.path("mysql_version").asText())
            || !nativeReference.path("tables").isArray()
            || nativeReference.path("tables").size() != enterpriseNames.size()) {
            throw invalidCatalog();
        }

        Map<String, NativeStructureReference> references = new HashMap<>();
        Set<String> referenceNames = new HashSet<>();
        for (JsonNode table : nativeReference.path("tables")) {
            if (!table.isObject() || !table.path("name").isTextual()
                || !table.path("reference_name").isTextual() || !table.path("show_create").isTextual()) {
                throw invalidCatalog();
            }
            String name = table.path("name").asText();
            String referenceName = table.path("reference_name").asText();
            String showCreate = table.path("show_create").asText();
            Matcher header = NATIVE_SHOW_CREATE_HEADER.matcher(showCreate);
            if (!enterpriseNames.contains(name) || !name.matches("[a-z][a-z0-9_]*")
                || !referenceName.matches("tmp_expected_[0-9]{4}")
                || !header.find() || !referenceName.equals(header.group(1))
                || references.containsKey(name) || !referenceNames.add(referenceName)) {
                throw invalidCatalog();
            }
            canonicalShowCreate(showCreate, referenceName);
            references.put(name, new NativeStructureReference(referenceName, showCreate));
        }
        if (!references.keySet().equals(enterpriseNames)) throw invalidCatalog();
        return Map.copyOf(references);
    }

    private static TenantLifecycleFenceException invalidCatalog() {
        return new TenantLifecycleFenceException("企业表组目录或模板来源不一致");
    }

    private record Catalog(Path root, JsonNode document, String sha256, Set<String> publicNames,
        Map<String, NativeStructureReference> nativeStructureReferences, int enterpriseCount) { }

    private record NativeStructureReference(String referenceName, String showCreate) { }

    private record RenderedTable(
        String logicalName, String physicalName, String sql, String nativeReferenceName, String nativeShowCreate
    ) { }

    public record FixedColumnDescriptor(String name, String type, String definition) { }

    public record FixedEnterpriseTableDescriptor(
        String logicalName,
        String physicalName,
        String definitionFile,
        String definitionSha256,
        List<FixedColumnDescriptor> columns,
        List<String> keys,
        String catalogSha256
    ) {
        public FixedEnterpriseTableDescriptor {
            columns = List.copyOf(columns);
            keys = List.copyOf(keys);
        }
    }
}
