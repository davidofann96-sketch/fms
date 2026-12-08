package com.fms.tenant;

import com.fms.audit.AuditService;
import com.fms.audit.TenantCreationAuditWriter;
import com.fms.audit.TenantAuditEventRow;
import com.fms.auth.TenantUserProvisioner;
import com.fms.auth.TenantAdminCredential;
import com.fms.auth.PlatformIdentityAuthorizationReader;
import com.fms.common.exception.BusinessException;
import com.fms.printtemplate.PrintInitializationPlan;
import com.fms.report.ReportInitializationPlan;
import com.fms.report.ReportTemplateService;
import com.fms.report.ReportTemplateService.ProvisionedReport;
import com.fms.tenant.TenantQueryModels.InitializationComponent;
import com.fms.tenant.TenantQueryModels.InitializationState;
import com.fms.tenant.TenantQueryModels.ModuleCode;
import com.fms.tenant.TenantQueryModels.SourceState;
import com.fms.asset.AssetCategoryPresetService;
import com.fms.asset.AssetCategoryService.ProvisionedCategories;
import com.fms.period.CarryForwardPresetService;
import com.fms.businessvoucher.FormalVoucherPresetService;
import com.fms.businessvoucher.FormalVoucherTemplateService.ProvisionedTemplate;
import com.fms.voucher.AccountingMappingProvisioner;
import com.fms.voucher.AccountingRuleProvisioner;
import com.fms.voucher.PeriodCarryRuleVersionWriter;
import com.fms.voucher.VoucherSummaryLibraryService;
import com.fms.voucher.VoucherSummaryLibraryAdoptionService.ProvisionedSummaryLibrary;
import com.fms.auxiliary.AuxiliaryPresetVersionService;
import com.fms.auxiliary.AuxiliaryTypeResponse;
import com.fms.period.AccountingPeriodListResponse;
import com.fms.period.AccountingPeriodResponse;
import com.fms.printtemplate.PrintTemplateListResponse;
import com.fms.printtemplate.PrintTemplateService;
import com.fms.subject.AccountingSubjectService;
import com.fms.subject.AccountingSubjectTreeResponse;
import com.fms.subject.AccountingSubjectResponse;
import com.fms.subject.SubjectInitializationPlan;
import com.fms.voucher.AccountingRulePresetSources;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.audit.TenantBusinessAuditPort.AuditEventIdentity;
import java.nio.charset.StandardCharsets;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Objects;
import java.time.LocalDateTime;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.sql.DataSource;
import org.springframework.http.HttpStatus;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.jdbc.datasource.ConnectionHolder;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
public class TenantService {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(TenantService.class);
    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Shanghai");
    /**
     * 仅由 TenantService 在取得同编码创建锁后构造，并绑定到当次创建事务的能力对象。
     * 私有构造器阻止其它 tenant 包类伪造；事务同步对象身份阻止跨事务复用。
     */
    public static final class ProvisioningContext {
        private final String tenantCode;
        private final long tenantId;
        private final Long reservationId;
        private final String operationId;
        private final Long createdByUserId;
        private final YearMonth frozenBusinessYearMonth;
        private final int frozenBusinessYear;
        private final String frozenSubjectPresetVersionCode;
        private final SubjectInitializationPlan frozenSubjectInitializationPlan;
        private SubjectInitializationCopy subjectInitializationCopy;
        private final AuxiliaryPresetVersionService.Version frozenAuxiliaryTypePreset;
        private final ReportInitializationPlan frozenReportInitializationPlan;
        private final TenantCreationPublishedPresets frozenPublishedPresets;
        private List<CarryForwardPresetService.AdoptionSource> lockedCarryForwardSources;
        private List<FormalVoucherPresetService.Preset> lockedBusinessVoucherTemplates;
        private List<ProvisionedTemplate> businessVoucherTemplateCopies;
        private List<AccountingRulePresetSources.InitializationSource> lockedAccountingRules;
        private List<AccountingMappingProvisioner.Copy> accountingMappingCopies;
        private List<AccountingRuleProvisioner.Copy> accountingRuleCopies;
        private List<PeriodCarryRuleVersionWriter.Result> carryForwardRuleCopies;
        private final TenantCreationRequestSnapshot.CommonSources frozenCommonSources;
        private Integer presetRoleCount;
        private Integer settlementMethodCount;
        private List<String> auxiliaryTypeCodes;
        private List<ProvisionedReport> reportInitializationCopies;
        private ProvisionedCategories assetCategoryCopy;
        private ProvisionedSummaryLibrary voucherSummaryCopy;
        private AccountingPeriodResponse preparedAccountingPeriod;
        private final String templateCatalogSha256;
        private final PrintInitializationPlan printInitializationPlan;
        private List<PrintInitializationCopy> printInitializationCopies;
        private final DataSource dataSource;
        private final Connection connection;
        private final TenantTableGroupProvisioner tableGroupProvisioner;
        private final FreshCreationAuditDomain freshAuditDomain;
        private volatile TransactionSynchronization transactionBinding;
        private TenantSchemaVersionSource.Declaration schemaVersionDeclaration;
        private TenantAuditUpgradeCommand.ComponentSamplePreparation componentSample;
        private volatile Thread issuingThread;
        private volatile boolean valid;
        private final java.util.List<com.fms.audit.TenantBusinessAuditWriter.PreparedReportInitializationAudit> reportAudits =
            new java.util.ArrayList<>();
        private boolean reportAuditsSealed;
        private boolean reportAuditIdentitiesLocked;
        private boolean reservationCompletionConfirmed;
        private CreationAuditDirectory auditDirectory;

        private record CreationAuditDirectory(String tenantName, LocalDateTime createdAt) { }
        private record PrintInitializationCopy(String businessType, String templateId, String versionId) { }
        private record SubjectInitializationCopy(String versionCode, List<AccountingSubjectResponse> subjects) {
            long subjectCount() { return subjects.size(); }
        }

        private ProvisioningContext(String tenantCode, long tenantId, Long reservationId, String operationId,
            Long createdByUserId, YearMonth frozenBusinessYearMonth, int frozenBusinessYear, String templateCatalogSha256,
            DataSource dataSource, Connection connection, TenantTableGroupProvisioner tableGroupProvisioner,
            FreshCreationAuditDomain freshAuditDomain, PrintInitializationPlan printInitializationPlan,
            String frozenSubjectPresetVersionCode, SubjectInitializationPlan frozenSubjectInitializationPlan,
            AuxiliaryPresetVersionService.Version frozenAuxiliaryTypePreset,
            ReportInitializationPlan frozenReportInitializationPlan,
            TenantCreationPublishedPresets frozenPublishedPresets,
            TenantCreationRequestSnapshot.CommonSources frozenCommonSources) {
            TenantCodeValidator.requireValid(tenantCode);
            this.tenantCode = Objects.requireNonNull(tenantCode, "tenantCode");
            this.tenantId = tenantId;
            this.reservationId = reservationId;
            this.operationId = operationId;
            this.createdByUserId = createdByUserId;
            this.frozenBusinessYearMonth = frozenBusinessYearMonth;
            this.frozenBusinessYear = frozenBusinessYear;
            this.frozenSubjectPresetVersionCode = frozenSubjectPresetVersionCode;
            this.frozenSubjectInitializationPlan = frozenSubjectInitializationPlan;
            this.frozenAuxiliaryTypePreset = frozenAuxiliaryTypePreset;
            this.frozenReportInitializationPlan = frozenReportInitializationPlan;
            this.frozenPublishedPresets = frozenPublishedPresets;
            this.frozenCommonSources = Objects.requireNonNull(frozenCommonSources);
            if (templateCatalogSha256 == null || !templateCatalogSha256.matches("[A-Fa-f0-9]{64}")) {
                throw new TenantLifecycleFenceException("企业创建能力缺少冻结表组目录摘要");
            }
            this.templateCatalogSha256 = templateCatalogSha256;
            this.dataSource = dataSource;
            this.connection = connection;
            this.tableGroupProvisioner = tableGroupProvisioner;
            this.freshAuditDomain = Objects.requireNonNull(freshAuditDomain);
            this.printInitializationPlan = printInitializationPlan;
        }

        private void bindToCurrentTransaction() {
            if (valid || !TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.isSynchronizationActive()) {
                throw new TenantLifecycleFenceException("无法绑定当前企业创建事务");
            }
            issuingThread = Thread.currentThread();
            valid = true;
            TransactionSynchronization binding = new TransactionSynchronization() {
                @Override
                public void suspend() { valid = false; }

                @Override
                public void resume() { valid = false; }

                @Override
                public void afterCommit() { valid = false; }

                @Override
                public void afterCompletion(int status) {
                    valid = false;
                    transactionBinding = null;
                }
            };
            transactionBinding = binding;
            TransactionSynchronizationManager.registerSynchronization(binding);
            requireActiveBinding();
        }

        public String tenantCode() {
            requireActiveBinding();
            return tenantCode;
        }

        public void requireTenantCode(String candidate) {
            if (!tenantCode.equals(candidate)) {
                throw new TenantLifecycleFenceException("企业创建能力与目标企业不一致");
            }
            requireActiveBinding();
        }

        public long getTenantId() {
            requireSignedProvisioningContext();
            return tenantId;
        }

        public long getReservationId() {
            requireSignedProvisioningContext();
            return reservationId;
        }

        public String getOperationId() {
            requireSignedProvisioningContext();
            return operationId;
        }

        public long getCreatedByUserId() {
            requireSignedProvisioningContext();
            return createdByUserId;
        }

        public int getFrozenBusinessYear() {
            requireSignedProvisioningContext();
            return frozenBusinessYear;
        }

        public YearMonth getFrozenBusinessYearMonth() {
            requireSignedProvisioningContext();
            return frozenBusinessYearMonth;
        }

        public String getFrozenSubjectPresetVersionCode() {
            requireSignedProvisioningContext();
            return frozenSubjectPresetVersionCode;
        }

        public SubjectInitializationPlan getFrozenSubjectInitializationPlan() {
            requireSignedProvisioningContext();
            if (frozenSubjectInitializationPlan == null) throw new TenantLifecycleFenceException("企业创建缺少冻结科目预置来源");
            return frozenSubjectInitializationPlan;
        }

        public ReportInitializationPlan getFrozenReportInitializationPlan() {
            requireSignedProvisioningContext();
            if (frozenReportInitializationPlan == null) {
                throw new TenantLifecycleFenceException("企业创建缺少冻结报表预置来源");
            }
            return frozenReportInitializationPlan;
        }

        void recordReportInitialization(List<ProvisionedReport> copies) {
            var sources = getFrozenReportInitializationPlan().sources();
            if (reportInitializationCopies != null || copies == null || copies.size() != sources.size()) {
                throw new TenantLifecycleFenceException("企业报表模板或生成规则实际结果不完整或重复");
            }
            for (int index = 0; index < sources.size(); index++) {
                String sourceCode = sources.get(index).templateCode();
                String expectedCode = tenantCode + "-" + sourceCode;
                var copy = copies.get(index);
                if (copy == null || !sourceCode.equals(copy.sourceTemplateCode())
                    || !expectedCode.equals(copy.templateCode()) || !expectedCode.equals(copy.ruleTemplateCode())
                    || copy.versionCode() == null || copy.versionCode().isBlank()) {
                    throw new TenantLifecycleFenceException("企业报表初始化回执与本企冻结来源不一致");
                }
            }
            reportInitializationCopies = List.copyOf(copies);
        }

        TenantCreationPublishedPresets requirePublishedPresets() {
            requireSignedProvisioningContext();
            if (frozenPublishedPresets == null) {
                throw new TenantLifecycleFenceException("企业创建缺少冻结摘要库及资产分类来源");
            }
            return frozenPublishedPresets;
        }

        public List<CarryForwardPresetService.AdoptionSource> getLockedCarryForwardSources() {
            requirePublishedPresets();
            if (lockedCarryForwardSources == null) {
                throw new TenantLifecycleFenceException("企业创建事务缺少已锁定的结转来源");
            }
            return lockedCarryForwardSources;
        }

        public List<AccountingRulePresetSources.InitializationSource> getLockedAccountingRuleSources() {
            var published = requirePublishedPresets();
            if (lockedAccountingRules == null || lockedAccountingRules.isEmpty()
                || lockedAccountingRules.size() != published.accountingRules().size()) {
                throw new TenantLifecycleFenceException("创建事务缺少对应冻结结果的07会计规则");
            }
            return lockedAccountingRules;
        }

        void recordAccountingMappingCopies(List<AccountingMappingProvisioner.Copy> copies) {
            var expected = requirePublishedPresets().accountingRules().stream().flatMap(rule -> rule.mappings().stream())
                .distinct().toList();
            if (accountingMappingCopies != null || copies == null || copies.size() != expected.size() || expected.isEmpty()) {
                throw new TenantLifecycleFenceException("07会计映射初始化缺少企业副本");
            }
            var identities = new HashSet<String>();
            for (int index = 0; index < expected.size(); index++) {
                var declared = expected.get(index);
                var source = declared.source();
                var copy = copies.get(index);
                var kind = "SUBJECT_MAPPING_PRESET".equals(source.recordType()) ? "SUBJECT" : "AUXILIARY";
                var origin = new AccountingMappingProvisioner.Origin(source.recordType(), declared.code(), source.presetId(),
                    source.versionNo(), source.sourceRevision(), declared.versionCode(), source.contentSha256());
                if (copy == null || !origin.equals(copy.origin()) || !kind.equals(copy.mappingKind()) || !"1".equals(copy.versionNo())
                    || !identities.add(copy.mappingId()) || !identities.add(copy.mappingVersionId())) {
                    throw new TenantLifecycleFenceException("07企业会计映射回执与原冻结来源不一致");
                }
            }
            accountingMappingCopies = List.copyOf(copies);
        }

        private AccountingMappingInitialization accountingMappingInitialization(InitializationComponent code, String kind) {
            var sources = getProvisionedAccountingMappings().stream().filter(copy -> kind.equals(copy.mappingKind())).toList();
            String hash = TenantCreationPublishedPresets.digest(sources.stream().map(AccountingMappingProvisioner.Copy::origin).toList());
            return new AccountingMappingInitialization(code.name() + ":" + hash, sources);
        }

        private record AccountingMappingInitialization(String sourceVersion, List<AccountingMappingProvisioner.Copy> sources) { }

        public List<AccountingMappingProvisioner.Copy> getProvisionedAccountingMappings() {
            requireSignedProvisioningContext();
            if (accountingMappingCopies == null) throw new TenantLifecycleFenceException("07会计映射缺少实际创建结果");
            return accountingMappingCopies;
        }

        void recordAccountingRuleCopies(List<AccountingRuleProvisioner.Copy> copies) {
            var expected = requirePublishedPresets().accountingRules();
            if (accountingRuleCopies != null || copies == null || copies.size() != expected.size()) {
                throw new TenantLifecycleFenceException("07会计规则初始化缺少企业副本");
            }
            var identities = new HashSet<String>();
            for (int index = 0; index < expected.size(); index++) {
                var declared = expected.get(index);
                var source = declared.rule();
                var origin = new AccountingRuleProvisioner.Origin(source.recordType(), declared.ruleCode(), source.presetId(), source.versionNo(),
                    source.sourceRevision(), declared.versionCode(), source.contentSha256(), declared.trialProofSha256());
                var copy = copies.get(index);
                if (copy == null || !origin.equals(copy.origin()) || !"1".equals(copy.versionNo())
                    || copy.mappingVersions().size() != declared.mappings().size()
                    || !identities.add(copy.ruleId()) || !identities.add(copy.ruleVersionId())) {
                    throw new TenantLifecycleFenceException("07会计规则副本回执与冻结来源不一致");
                }
            }
            accountingRuleCopies = List.copyOf(copies);
        }

        private List<AccountingRuleProvisioner.Copy> requireAccountingRuleCopies() {
            getLockedAccountingRuleSources();
            if (accountingRuleCopies == null) throw new TenantLifecycleFenceException("07会计规则缺少实际企业正版本");
            return accountingRuleCopies;
        }

        /** 取已回读的本企模板和历史身份，供07规则版本绑定。 */
        public ProvisionedTemplate requireProvisionedVoucherTemplate(String presetId) {
            requirePublishedPresets();
            if (businessVoucherTemplateCopies == null) {
                throw new TenantLifecycleFenceException("业务凭证模板尚未完成本企写入");
            }
            return businessVoucherTemplateCopies.stream()
                .filter(copy -> presetId.equals(copy.result().sourcePreset().presetId())).findFirst()
                .orElseThrow(() -> new TenantLifecycleFenceException("方案引用的本企业务凭证模板缺失"));
        }

        /** 结转与整包采用同一正式来源时，只允许保留一个本企副本。 */
        public List<FormalVoucherPresetService.Preset> getLockedProvisioningVoucherTemplates() {
            requirePublishedPresets();
            if (lockedBusinessVoucherTemplates == null) {
                throw new TenantLifecycleFenceException("原企业预留缺少已锁定的正式业务凭证模板");
            }
            return java.util.stream.Stream.concat(getLockedCarryForwardSources().stream()
                .map(source -> source.ruleSource().voucherTemplate()), lockedBusinessVoucherTemplates.stream()).distinct().toList();
        }

        void recordBusinessVoucherTemplateCopies(List<ProvisionedTemplate> copies) {
            var required = getLockedProvisioningVoucherTemplates();
            if (businessVoucherTemplateCopies != null || copies == null || copies.size() != required.size()) {
                throw new TenantLifecycleFenceException("业务凭证模板的实际写入结果不完整");
            }
            for (int index = 0; index < required.size(); index++) {
                var source = required.get(index);
                var copy = copies.get(index);
                var adopted = copy.result().sourcePreset();
                if (!source.templateCode().equals(copy.templateCode()) || !source.presetId().equals(adopted.presetId())
                    || !source.sourceVersionNo().equals(adopted.sourceVersionNo())
                    || !source.sourceRevision().equals(adopted.sourceRevision())) {
                    throw new TenantLifecycleFenceException("业务凭证模板回执与本次锁定的平台来源不一致");
                }
            }
            businessVoucherTemplateCopies = List.copyOf(copies);
        }

        void recordCarryForwardRuleCopies(List<PeriodCarryRuleVersionWriter.Result> copies) {
            var sources = getLockedCarryForwardSources();
            if (carryForwardRuleCopies != null || copies == null || copies.size() != sources.size()) {
                throw new TenantLifecycleFenceException("结转规则的实际写入结果不完整");
            }
            for (int index = 0; index < copies.size(); index++) {
                var copy = copies.get(index);
                var source = sources.get(index);
                var preset = source.preset();
                var platformRule = source.ruleSource();
                var template = requireProvisionedVoucherTemplate(platformRule.voucherTemplate().presetId());
                var evidence = copy.sourceSnapshot();
                var ruleEvidence = evidence.path("accountingRuleSource");
                var templateEvidence = evidence.path("templateVersion");
                if (!preset.definition().ruleType().equals(copy.ruleCode()) || copy.accountingRuleId() <= 0
                    || copy.accountingRuleVersionId() <= 0 || !preset.presetId().equals(evidence.path("presetId").textValue())
                    || !preset.sourceVersionNo().equals(evidence.path("sourceVersionNo").textValue())
                    || !preset.sourceRevision().equals(evidence.path("sourceRevision").textValue())
                    || !platformRule.presetId().equals(ruleEvidence.path("presetId").textValue())
                    || !platformRule.versionNo().equals(ruleEvidence.path("versionNo").textValue())
                    || !platformRule.sourceRevision().equals(ruleEvidence.path("sourceRevision").textValue())
                    || !platformRule.definition().path("eventTypeId").equals(evidence.path("eventTypeId"))
                    || !platformRule.definition().path("typeVersionId").equals(evidence.path("typeVersionId"))
                    || !template.result().templateId().equals(templateEvidence.path("templateId").textValue())
                    || !template.result().templateVersionNo().equals(templateEvidence.path("templateVersionNo").textValue())
                    || !template.historyId().equals(templateEvidence.path("historyId").textValue())) {
                    throw new TenantLifecycleFenceException("结转规则回执与本次锁定的平台来源不一致");
                }
                // 结转的映射回执逐条对应锁定来源，另一条规则复用同源企业版本时仍保存实际身份。
                var adoptedMappings = evidence.path("mappingAdoptions");
                if (!adoptedMappings.isArray() || adoptedMappings.size() != platformRule.mappings().size()) {
                    throw new TenantLifecycleFenceException("结转规则回执缺少科目或辅助映射");
                }
                for (int mappingIndex = 0; mappingIndex < adoptedMappings.size(); mappingIndex++) {
                    var locked = platformRule.mappings().get(mappingIndex);
                    var adopted = adoptedMappings.get(mappingIndex);
                    if (!locked.recordType().equals(adopted.path("recordType").textValue())
                        || !locked.presetId().equals(adopted.path("presetId").textValue())
                        || !locked.versionNo().equals(adopted.path("sourceVersionNo").textValue())
                        || !locked.sourceRevision().equals(adopted.path("sourceRevision").textValue())) {
                        throw new TenantLifecycleFenceException("结转映射回执与本次锁定的平台来源不一致");
                    }
                }
            }
            carryForwardRuleCopies = List.copyOf(copies);
        }

        private Map<String, Object> carryForwardInitialization() {
            requireSignedProvisioningContext();
            if (frozenPublishedPresets == null) return Map.of();
            if (carryForwardRuleCopies == null) throw new TenantLifecycleFenceException("结转规则缺少实际创建结果");
            return Map.of("source_version", frozenPublishedPresets.carryForwardSourceVersion(),
                "sources", frozenPublishedPresets.carryForward(),
                "copies", carryForwardRuleCopies.stream().map(copy -> Map.of("rule_code", copy.ruleCode(),
                    "rule_id", Long.toString(copy.accountingRuleId()),
                    "rule_version_id", Long.toString(copy.accountingRuleVersionId()),
                    "source", copy.sourceSnapshot())).toList());
        }

        void recordPublishedPresetCopies(ProvisionedSummaryLibrary summaries, ProvisionedCategories categories) {
            var frozen = requirePublishedPresets();
            if (voucherSummaryCopy != null || assetCategoryCopy != null || summaries == null || categories == null
                || !frozen.voucherSummary().matchesCopy(summaries.presetId(), summaries.sourceVersionNo(),
                    summaries.sourceRevision(), summaries.summaryIds())
                || !frozen.assetCategories().matchesCopy(categories.presetId(), categories.sourceVersionNo(),
                    categories.sourceRevision(), List.copyOf(categories.categoryIds().values()))) {
                throw new TenantLifecycleFenceException("实际摘要库或资产分类与冻结版本不一致");
            }
            voucherSummaryCopy = summaries;
            assetCategoryCopy = categories;
        }

        public void recordPresetRoleCount(int count) {
            requireSignedProvisioningContext();
            if (count != 5 || presetRoleCount != null) throw new TenantLifecycleFenceException("预置角色实际结果不完整或重复");
            presetRoleCount = count;
        }

        void recordSettlementMethodCount(int count) {
            requireSignedProvisioningContext();
            if (count != 6 || settlementMethodCount != null) throw new TenantLifecycleFenceException("结算方式实际结果不完整或重复");
            settlementMethodCount = count;
        }

        void recordSubjectInitialization(AccountingSubjectTreeResponse completed) {
            var plan = getFrozenSubjectInitializationPlan();
            if (subjectInitializationCopy != null || completed == null || !tenantCode.equals(completed.tenantCode())
                || plan.year() != completed.year() || completed.versionCode() == null || completed.versionCode().isBlank()
                || completed.subjects() == null || completed.subjects().isEmpty()) {
                throw new TenantLifecycleFenceException("企业科目初始化缺少已读回的目标结果");
            }
            var subjectIds = new HashSet<String>();
            var stableIds = new HashSet<String>();
            for (var subject : completed.subjects()) {
                if (subject == null || !tenantCode.equals(subject.tenantCode()) || subject.year() != plan.year()
                    || !completed.versionCode().equals(subject.versionCode())
                    || !plan.versionCode().equals(subject.sourceTemplateVersion())
                    || subject.subjectCode() == null || !subject.subjectCode().equals(subject.sourceTemplateCode())
                    || subject.subjectId() == null || subject.subjectId().isBlank() || !subjectIds.add(subject.subjectId())
                    || subject.stableSubjectId() == null || subject.stableSubjectId().isBlank()
                    || !stableIds.add(subject.stableSubjectId())) {
                    throw new TenantLifecycleFenceException("企业科目副本身份或来源与原预留不一致");
                }
            }
            subjectInitializationCopy = new SubjectInitializationCopy(completed.versionCode(), List.copyOf(completed.subjects()));
        }

        private SubjectInitializationCopy requireSubjectInitializationCopy() {
            requireSignedProvisioningContext();
            if (subjectInitializationCopy == null) throw new TenantLifecycleFenceException("企业科目初始化没有真实结果");
            return subjectInitializationCopy;
        }

        public String getProvisionedSubjectVersionCode() {
            return requireSubjectInitializationCopy().versionCode();
        }

        public AccountingSubjectResponse requireProvisionedSubject(String subjectCode) {
            var matches = requireSubjectInitializationCopy().subjects().stream()
                .filter(subject -> subject.subjectCode().equals(subjectCode)).toList();
            if (matches.size() != 1) throw new TenantLifecycleFenceException("创建事务中不能唯一定位企业科目副本");
            return matches.getFirst();
        }

        public AuxiliaryPresetVersionService.Version getFrozenAuxiliaryTypePreset() {
            requireSignedProvisioningContext();
            if (frozenAuxiliaryTypePreset == null) throw new TenantLifecycleFenceException("企业创建缺少冻结辅助类型来源");
            return frozenAuxiliaryTypePreset;
        }

        void recordAuxiliaryTypeInitialization(List<AuxiliaryTypeResponse> completed) {
            var source = getFrozenAuxiliaryTypePreset();
            if (auxiliaryTypeCodes != null || completed == null || completed.size() != source.items().size()) {
                throw new TenantLifecycleFenceException("企业辅助类型初始化缺少完整目标结果");
            }
            var actualCodes = new HashSet<String>();
            for (var type : completed) {
                if (type == null || !tenantCode.equals(type.tenantCode()) || type.dimCode() == null
                    || type.dimCode().isBlank() || !actualCodes.add(type.dimCode())) {
                    throw new TenantLifecycleFenceException("企业辅助类型副本身份不一致");
                }
            }
            var expectedCodes = new HashSet<>(source.items().stream().map(AuxiliaryPresetVersionService.Item::dimCode).toList());
            if (!actualCodes.equals(expectedCodes)) {
                throw new TenantLifecycleFenceException("企业辅助类型副本与冻结来源不一致");
            }
            auxiliaryTypeCodes = actualCodes.stream().sorted().toList();
        }

        void recordPreparedAccountingPeriod(AccountingPeriodListResponse completed) {
            var month = getFrozenBusinessYearMonth();
            if (preparedAccountingPeriod != null || completed == null || !tenantCode.equals(completed.tenantCode())
                || completed.year() != month.getYear() || completed.periods() == null || completed.periods().size() != 1) {
                throw new TenantLifecycleFenceException("企业会计期间初始化缺少唯一目标结果");
            }
            var period = completed.periods().getFirst();
            if (period == null || period.id() == null || period.id().isBlank() || !tenantCode.equals(period.tenantCode())
                || period.year() != month.getYear() || period.month() != month.getMonthValue()
                || !month.atDay(1).equals(period.startDate()) || !month.atEndOfMonth().equals(period.endDate())
                || !"进行中".equals(period.status())) {
                throw new TenantLifecycleFenceException("企业会计期间初始化结果与冻结起点不符");
            }
            preparedAccountingPeriod = period;
        }

        public String getUserTable() {
            requireSignedProvisioningContext();
            return tenantCode.toLowerCase(java.util.Locale.ROOT) + "_user";
        }

        public String getRoleTable() {
            requireSignedProvisioningContext();
            return tenantCode.toLowerCase(java.util.Locale.ROOT) + "_role";
        }

        public String getRoleFieldPermissionTable() {
            requireSignedProvisioningContext();
            return tenantCode.toLowerCase(java.util.Locale.ROOT) + "_role_field_permission";
        }

        public String getSettlementMethodTable() {
            requireSignedProvisioningContext();
            return tenantCode.toLowerCase(java.util.Locale.ROOT) + "_settlement_method";
        }

        public int getFixedEnterpriseTableCount() {
            requireSignedProvisioningContext();
            if (tableGroupProvisioner == null) throw new TenantLifecycleFenceException("企业表组目录未配置");
            if (!templateCatalogSha256.equals(tableGroupProvisioner.currentCatalogSha256())) {
                throw new TenantLifecycleFenceException("企业创建期间表组目录已变化");
            }
            return tableGroupProvisioner.fixedEnterpriseTables(tenantCode, templateCatalogSha256).size();
        }

        PrintInitializationPlan requirePrintInitializationPlan() {
            requireSignedProvisioningContext();
            if (printInitializationPlan == null) {
                throw new TenantLifecycleFenceException("企业创建预留没有冻结的打印模板来源");
            }
            return printInitializationPlan;
        }

        String printInitializationTable(boolean versionTable) {
            requirePrintInitializationPlan();
            return fixedTableForInitialization(versionTable ? "print_template_version" : "print_template");
        }

        public String getInitializationComponentResultTable() {
            return fixedTableForInitialization("initialization_component");
        }

        public String getVoucherSummaryInitializationTable() {
            return fixedTableForInitialization("voucher_summary");
        }

        public String getVoucherTypeInitializationTable() {
            return fixedTableForInitialization("voucher_type");
        }

        String getAssetLabelInitializationTable() {
            return fixedTableForInitialization("asset_label_record");
        }

        public String getFormalVoucherTemplateInitializationTable() {
            return fixedTableForInitialization("voucher_template");
        }

        public String getFormalVoucherTemplateChangeInitializationTable() {
            return fixedTableForInitialization("voucher_template_change_log");
        }

        public String getAccountingMappingInitializationTable() {
            getLockedAccountingRuleSources();
            return fixedTableForInitialization("accounting_mapping_version");
        }

        public String getAccountingRuleInitializationTable() {
            getLockedAccountingRuleSources();
            return fixedTableForInitialization("accounting_rule_version");
        }

        public String getAccountingMappingAuxiliaryTypeTable() {
            getLockedAccountingRuleSources();
            return fixedTableForInitialization("auxiliary_type");
        }

        String fixedTableForInitialization(String logicalName) {
            getFixedEnterpriseTableCount();
            String expectedName = tenantCode.toLowerCase(java.util.Locale.ROOT) + "_" + logicalName;
            var matches = tableGroupProvisioner.fixedEnterpriseTables(tenantCode, templateCatalogSha256).stream()
                .filter(table -> logicalName.equals(table.logicalName())).toList();
            if (matches.size() != 1 || !expectedName.equals(matches.getFirst().physicalName())) {
                throw new TenantLifecycleFenceException("企业初始化表未按本次创建目录登记");
            }
            return expectedName;
        }

        void recordPrintInitialization(List<PrintTemplateListResponse> copies) {
            PrintInitializationPlan plan = requirePrintInitializationPlan();
            if (printInitializationCopies != null || copies == null || copies.size() != plan.sources().size()) {
                throw new TenantLifecycleFenceException("企业初始化的四类打印模板结果不完整");
            }
            List<PrintInitializationCopy> recorded = new java.util.ArrayList<>();
            for (int index = 0; index < copies.size(); index++) {
                var copy = copies.get(index);
                var source = plan.sources().get(index);
                if (copy == null || !tenantCode.equals(copy.tenantCode()) || !"PLATFORM".equals(copy.sourceDomain())
                    || !source.templateId().equals(copy.sourceTemplateId())
                    || !source.versionId().equals(copy.sourceVersionId()) || copy.templateId() == null
                    || copy.currentVersionId() == null || !copy.templateId().matches("[1-9][0-9]{0,18}")
                    || !copy.currentVersionId().matches("[1-9][0-9]{0,18}")) {
                    throw new TenantLifecycleFenceException("企业打印模板副本与冻结来源不一致");
                }
                recorded.add(new PrintInitializationCopy(source.businessType(), copy.templateId(), copy.currentVersionId()));
            }
            if (recorded.stream().map(PrintInitializationCopy::templateId).distinct().count() != recorded.size()) {
                throw new TenantLifecycleFenceException("企业打印模板副本编号不唯一");
            }
            printInitializationCopies = List.copyOf(recorded);
        }

        public Map<String, Object> printInitializationAudit() {
            requireSignedProvisioningContext();
            if (printInitializationPlan == null) return Map.of();
            if (printInitializationCopies == null) throw new TenantLifecycleFenceException("企业打印模板没有真实结果");
            return Map.of("source_version", "PRINT_TEMPLATES:" + printInitializationPlan.sha256(),
                "sources", printInitializationPlan.sources(), "copies", printInitializationCopies);
        }

        public String getConfigTable() {
            requireSignedProvisioningContext();
            return tenantCode.toLowerCase(java.util.Locale.ROOT) + "_tenant_config";
        }

        public String getSchemaVersionTable() {
            return currentVersionSource().table();
        }

        public Map<String, String> getTemplateVersions() {
            return currentVersionSource().versions();
        }

        private TenantSchemaVersionSource.Declaration currentVersionSource() {
            requireSignedProvisioningContext();
            // 能力绑定当前线程与原事务，逐条登记复用不可变的同版声明。
            if (schemaVersionDeclaration == null) {
                schemaVersionDeclaration = readVersionSource();
            }
            return schemaVersionDeclaration;
        }

        void requireSchemaVersionSourceCurrent() {
            var bound = currentVersionSource();
            var actual = readVersionSource();
            if (!bound.equals(actual)) {
                throw new TenantLifecycleFenceException("企业模板版本来源在登记期间发生变化");
            }
        }

        private TenantSchemaVersionSource.Declaration readVersionSource() {
            return componentSample == null ? TenantSchemaVersionSource.requireDeclared(tableGroupProvisioner, tenantCode, templateCatalogSha256)
                : componentSample.versionSource(tableGroupProvisioner);
        }

        public String getWecomConfigTable() {
            requireSignedProvisioningContext();
            return TenantWecomConfigurationSource.requireDeclared(tableGroupProvisioner,tenantCode,templateCatalogSha256).physicalName();
        }

        /** Mapper取连接前先核真实数据源，避免先取得异源连接。 */
        public void requireMapperSource(DataSource candidate) {
            requireSignedProvisioningContext();
            if(candidate!=dataSource)throw new TenantLifecycleFenceException("企业创建Mapper数据源不一致");
        }

        public void assertBound(Connection candidate) {
            requireSignedProvisioningContext();
            if(candidate!=connection)throw new TenantLifecycleFenceException("企业创建Mapper连接不一致");
        }

        public String getAuditEventTable() {
            requireSignedProvisioningContext();
            return tenantCode.toLowerCase(java.util.Locale.ROOT) + "_audit_event";
        }

        private Map<String, String> creationArchiveTables() {
            requireSignedProvisioningContext();
            freshAuditDomain.requireCurrent(tenantCode, tenantId, reservationId, templateCatalogSha256, dataSource, connection);
            if (tableGroupProvisioner == null || !templateCatalogSha256.equals(tableGroupProvisioner.currentCatalogSha256())) {
                throw new TenantLifecycleFenceException("企业创建归档目录不可用");
            }
            Map<String, String> result = new LinkedHashMap<>();
            List<String> names = List.of("audit_archive_batch", "audit_archive_object", "audit_archive_index", "audit_archive_pin");
            for (var table : tableGroupProvisioner.fixedEnterpriseTables(tenantCode, templateCatalogSha256)) {
                if (!names.contains(table.logicalName())) continue;
                String expected = tenantCode.toLowerCase(java.util.Locale.ROOT) + "_" + table.logicalName();
                if (!expected.equals(table.physicalName())
                    || !"sql/migrations/tenant-table-groups/V1_1_5__audit_archive.sql".equals(table.definitionFile())
                    || result.put(table.logicalName(), table.physicalName()) != null) {
                    throw new TenantLifecycleFenceException("企业创建归档目录不一致");
                }
            }
            if (result.size() != names.size()) throw new TenantLifecycleFenceException("企业创建归档表未完整登记");
            return Map.copyOf(result);
        }

        private void confirmReservationCompletion(TenantCreationReservationRow row) {
            requireSignedProvisioningContext();
            if (reservationCompletionConfirmed || row == null || !Objects.equals(reservationId, row.getId())
                || !tenantCode.equals(row.getTenantCode()) || !Objects.equals(createdByUserId, row.getCreatedByUserId())
                || !operationId.equals(row.getOperationId()) || !"PREPARING".equals(row.getState())) {
                throw new TenantLifecycleFenceException("企业创建预留完成事实不一致");
            }
            reservationCompletionConfirmed = true;
        }

        public void addPreparedReportAudit(com.fms.audit.TenantBusinessAuditWriter.PreparedReportInitializationAudit audit) {
            requireSignedProvisioningContext();
            if (reportAuditsSealed || audit == null || reportAudits.contains(audit)) {
                throw new TenantLifecycleFenceException("企业报表初始化审计登记无效");
            }
            audit.registerFor(this);
            reportAudits.add(audit);
        }

        private void lockPreparedReportAuditIdentities() {
            requireSignedProvisioningContext();
            if (reportAuditsSealed) throw new TenantLifecycleFenceException("企业报表初始化审计已收尾");
            reportAuditsSealed = true;
            for (var audit : reportAudits) audit.lockIdentityFor(this);
            reportAuditIdentitiesLocked = true;
        }

        private void appendPreparedReportAudits() {
            requireSignedProvisioningContext();
            if (!reportAuditsSealed || !reportAuditIdentitiesLocked) {
                throw new TenantLifecycleFenceException("企业报表初始化审计锁锚未就绪");
            }
            reportAuditIdentitiesLocked = false;
            for (var audit : reportAudits) audit.appendFor(this);
        }

        public String getAuditIdentityGuardTable() {
            requireSignedProvisioningContext();
            if (tableGroupProvisioner == null || !templateCatalogSha256.equals(tableGroupProvisioner.currentCatalogSha256())) {
                throw new TenantLifecycleFenceException("企业审计锁锚目录不可用");
            }
            var matches = tableGroupProvisioner.fixedEnterpriseTables(tenantCode, templateCatalogSha256).stream()
                .filter(table -> "audit_identity_guard".equals(table.logicalName())).toList();
            if (matches.size() != 1) throw new TenantLifecycleFenceException("企业审计锁锚未登记");
            var table = matches.getFirst();
            if (!(tenantCode.toLowerCase(java.util.Locale.ROOT) + "_audit_identity_guard").equals(table.physicalName())
                || !"sql/migrations/tenant-table-groups/V1_1_3__audit_event_source_identity.sql".equals(table.definitionFile())
                || !table.columns().stream().map(TenantTableGroupProvisioner.FixedColumnDescriptor::name).toList().equals(List.of("guard_id"))
                || !"TINYINT".equals(table.columns().getFirst().type())
                || !table.keys().equals(List.of("PRIMARY KEY (guard_id)"))) {
                throw new TenantLifecycleFenceException("企业审计锁锚目录不一致");
            }
            return table.physicalName();
        }

        public PlatformTenantAuditAppendScope currentPlatformTenantAuditAppend(
            TenantDirectoryRow directory,
            PlatformIdentityAuthorizationReader.TenantCreationActor actor, long initialAdminUserId
        ) {
            requireSignedProvisioningContext();
            if (!reservationCompletionConfirmed || auditDirectory == null || directory == null
                || actor == null || initialAdminUserId <= 0) {
                throw new TenantLifecycleFenceException("企业创建审计主体或目录事实缺失");
            }
            directory.requireConsistent();
            if (!Objects.equals(tenantId, directory.getId()) || !tenantCode.equals(directory.getTenantCode())
                || !auditDirectory.tenantName().equals(directory.getTenantName())
                || !auditDirectory.createdAt().equals(directory.getCreateTime())
                || !Objects.equals(createdByUserId, actor.userId())) {
                throw new TenantLifecycleFenceException("企业创建审计主体与可信目录不一致");
            }
            return new PlatformTenantAuditAppendScope(this, directory.getTenantName(), actor, initialAdminUserId);
        }

        private void bindCreationAuditDirectory(TenantDirectoryRow directory) {
            requireSignedProvisioningContext();
            if (auditDirectory != null || directory.getTenantName() == null || directory.getTenantName().isBlank()
                || directory.getCreateTime() == null) {
                throw new TenantLifecycleFenceException("企业创建审计目录事实无法绑定");
            }
            auditDirectory = new CreationAuditDirectory(directory.getTenantName(), directory.getCreateTime());
        }

        /** Fixed provisioning mappers call this from their SQL bind before any statement executes. */
        public static ProvisioningContext requireForMapper(ProvisioningContext context) {
            if (context == null) throw new TenantLifecycleFenceException("企业创建能力缺失");
            context.requireSignedProvisioningContext();
            return context;
        }

        public static ProvisioningContext requireVersionForMapper(ProvisioningContext context, String code, String sha256) {
            requireForMapper(context);
            if (code == null || sha256 == null || !sha256.equals(context.getTemplateVersions().get(code))) {
                throw new TenantLifecycleFenceException("企业模板版本不属于本次创建目录");
            }
            return context;
        }

        private void requireActiveBinding() {
            TransactionSynchronization binding = transactionBinding;
            boolean currentTransactionOwnsBinding = binding != null
                && valid
                && issuingThread == Thread.currentThread()
                && TransactionSynchronizationManager.isActualTransactionActive()
                && TransactionSynchronizationManager.isSynchronizationActive()
                && TransactionSynchronizationManager.getSynchronizations().stream()
                    .anyMatch(candidate -> candidate == binding);
            if (!currentTransactionOwnsBinding) {
                throw new TenantLifecycleFenceException("当前企业创建事务未持有初始化能力");
            }
            if (dataSource != null) {
                Object resource = TransactionSynchronizationManager.getResource(dataSource);
                if (!(resource instanceof ConnectionHolder holder)) {
                    valid = false;
                    throw new TenantLifecycleFenceException("企业创建事务连接已解绑");
                }
                Connection boundConnection;
                try {
                    boundConnection = holder.getConnection();
                } catch (IllegalStateException missing) {
                    valid = false;
                    throw new TenantLifecycleFenceException("企业创建事务连接已解绑", missing);
                }
                try {
                    if (boundConnection != connection
                        || DataSourceUtils.getConnection(dataSource) != connection
                        || connection.isClosed()
                        || connection.getTransactionIsolation() != Connection.TRANSACTION_READ_COMMITTED
                        || !Objects.equals(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel(),
                            Connection.TRANSACTION_READ_COMMITTED)) {
                        valid = false;
                        throw new TenantLifecycleFenceException("企业创建事务连接或隔离级别已变化");
                    }
                } catch (SQLException invalid) {
                    valid = false;
                    throw new TenantLifecycleFenceException("企业创建事务连接核验失败");
                }
            }
        }

        private void requireSignedProvisioningContext() {
            requireActiveBinding();
            if (tenantId <= 0 || reservationId == null || reservationId <= 0
                || operationId == null || operationId.isBlank()
                || createdByUserId == null || createdByUserId <= 0
                || frozenBusinessYearMonth == null || frozenBusinessYear < 1 || frozenBusinessYear > 9999
                || dataSource == null || connection == null) {
                throw new TenantLifecycleFenceException("企业创建能力未绑定正式身份和预留");
            }
        }
    }

    /** 仅在创建事务核过全新空表组并登记新企业身份后签发。 */
    private static final class FreshCreationAuditDomain {
        private final String tenantCode, catalogSha;
        private final long tenantId, reservationId;
        private final DataSource source;
        private final ConnectionHolder holder;
        private final Connection connection;
        private final Thread owner = Thread.currentThread();
        private boolean active = true;
        private final TransactionSynchronization marker = new TransactionSynchronization() {
            @Override public void suspend() { active = false; }
            @Override public void afterCompletion(int status) { active = false; }
        };

        private FreshCreationAuditDomain(String tenantCode, long tenantId, long reservationId,
            String catalogSha, DataSource source) {
            if (tenantId <= 0 || reservationId <= 0 || catalogSha == null || source == null) {
                throw new TenantLifecycleFenceException("新企业审计来源事实缺失");
            }
            this.tenantCode = tenantCode;
            this.tenantId = tenantId;
            this.reservationId = reservationId;
            this.catalogSha = catalogSha;
            this.source = source;
            Object resource = TransactionSynchronizationManager.getResource(source);
            if (!(resource instanceof ConnectionHolder current) || !current.isSynchronizedWithTransaction()) {
                throw new TenantLifecycleFenceException("新企业审计来源连接缺失");
            }
            this.holder = current;
            this.connection = current.getConnection();
            TransactionSynchronizationManager.registerSynchronization(marker);
            requireCurrent(tenantCode, tenantId, reservationId, catalogSha, source, connection);
        }

        private void requireCurrent(String code, long ownerId, long reservation, String sha,
            DataSource candidateSource, Connection candidateConnection) {
            if (!active || Thread.currentThread() != owner || !tenantCode.equals(code) || tenantId != ownerId
                || reservationId != reservation || !catalogSha.equals(sha) || source != candidateSource
                || connection != candidateConnection || !TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.isSynchronizationActive()
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly()
                || TransactionSynchronizationManager.getResource(source) != holder || holder.getConnection() != connection
                || TransactionSynchronizationManager.getSynchronizations().stream().noneMatch(value -> value == marker)) {
                throw new TenantLifecycleFenceException("新企业审计来源证明已失效");
            }
        }
    }

    /** 非事务DDL使用的一次性内部许可；仅在当前创建调用栈和线程内有效。 */
    public static final class TenantCreationGrant {
        private final long reservationId;
        private final String tenantCode;
        private final long createdByUserId;
        private final String operationId;
        private final String capabilitySha256;
        private final String templateCatalogSha256;
        private final Runnable recheck;
        private final TenantAuditUpgradeCommand.ComponentSamplePreparation componentSample;
        private final java.util.concurrent.atomic.AtomicBoolean consumed = new java.util.concurrent.atomic.AtomicBoolean();
        private volatile Thread owner;
        private volatile boolean active;

        private TenantCreationGrant(TenantCreationReservationRow row, Runnable recheck,
            TenantAuditUpgradeCommand.ComponentSamplePreparation componentSample) {
            if (row.getId() == null || row.getId() <= 0 || row.getCreatedByUserId() == null
                || row.getCreatedByUserId() <= 0 || row.getTenantCode() == null || row.getOperationId() == null
                || row.getCapabilitySha256() == null || row.getTemplateCatalogSha256() == null) {
                throw new TenantLifecycleFenceException("企业创建预留能力事实无效");
            }
            this.reservationId = row.getId();
            this.tenantCode = row.getTenantCode();
            this.createdByUserId = row.getCreatedByUserId();
            this.operationId = row.getOperationId();
            this.capabilitySha256 = row.getCapabilitySha256();
            this.templateCatalogSha256 = row.getTemplateCatalogSha256();
            this.recheck = Objects.requireNonNull(recheck);
            this.componentSample = componentSample;
        }

        public void begin() {
            if (!consumed.compareAndSet(false, true)) {
                throw new TenantLifecycleFenceException("企业建表能力已消费");
            }
            owner = Thread.currentThread();
            active = true;
            recheck.run();
        }

        public void beforeDdl() {
            requireActive();
            recheck.run();
        }

        public void afterDdl() {
            requireActive();
            recheck.run();
        }

        public void finish() {
            requireActive();
            active = false;
        }

        public long getReservationId() { requireActive(); return reservationId; }
        public String getTenantCode() { requireActive(); return tenantCode; }
        public long getCreatedByUserId() { requireActive(); return createdByUserId; }
        public String getOperationId() { requireActive(); return operationId; }
        public String getCapabilitySha256() { requireActive(); return capabilitySha256; }
        public String getTemplateCatalogSha256() { requireActive(); return templateCatalogSha256; }
        TenantAuditUpgradeCommand.ComponentSamplePreparation getComponentSample() { requireActive(); return componentSample; }

        private void requireActive() {
            if (!active || owner != Thread.currentThread()) {
                throw new TenantLifecycleFenceException("企业建表能力在当前调用或线程中已失效");
            }
        }

        @Override
        public String toString() { return "TenantCreationGrant[内部能力不回显]"; }
    }

    /** 仅创建成功事件INSERT的一次性审计能力，由有效ProvisioningContext派生。 */
    public static final class PlatformTenantAuditAppendScope {
        private final ProvisioningContext context;
        private final String tenantName;
        private final PlatformIdentityAuthorizationReader.TenantCreationActor actor;
        private final long initialAdminUserId;
        private final Map<String, String> archiveTables;
        private final TenantTableRouteService.AuditSourceColumns sourceColumns;
        private final org.springframework.security.core.context.SecurityContext security =
            org.springframework.security.core.context.SecurityContextHolder.getContext();
        private final org.springframework.security.core.Authentication authentication = security.getAuthentication();
        private final org.springframework.web.context.request.RequestAttributes request =
            org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();
        private final Thread owner = Thread.currentThread();
        private boolean allocated;
        private boolean identityLockClaimed;
        private boolean identityLockConfirmed;
        private boolean inserted;
        private boolean closed;

        private PlatformTenantAuditAppendScope(ProvisioningContext context, String tenantName,
            PlatformIdentityAuthorizationReader.TenantCreationActor actor, long initialAdminUserId) {
            this.context = context;
            this.tenantName = Objects.requireNonNull(tenantName);
            this.actor = Objects.requireNonNull(actor);
            this.initialAdminUserId = initialAdminUserId;
            if (!Objects.equals(context.getCreatedByUserId(), actor.userId())) {
                throw new TenantLifecycleFenceException("创建审计操作者与预留登记不一致");
            }
            this.archiveTables = context.creationArchiveTables();
            var identity = new com.fms.audit.TenantBusinessAuditPort.AuditEventIdentity(
                "tenant.creation.reservation.v1", Long.toString(context.getReservationId()), null);
            this.sourceColumns = TenantTableRouteService.AuditSourceColumns.forTenant(identity, context.getTenantId());
        }

        public String getTenantCode() { requireOpen(); return context.tenantCode(); }
        public String getTenantName() { requireOpen(); return tenantName; }
        public String getAuditEventTable() { requireOpen(); return context.getAuditEventTable(); }
        public String getAuditIdentityGuardTable() {
            requireOpen();
            return context.tenantCode().toLowerCase(java.util.Locale.ROOT) + "_audit_identity_guard";
        }
        public Long getOperatorUserId() { requireOpen(); return actor.userId(); }
        public String getOperatorUsername() { requireOpen(); return actor.username(); }
        public String getOperatorRealName() { requireOpen(); return actor.realName(); }
        public String getClientIp() { requireOpen(); return actor.clientIp(); }
        public String getOccurredAtIso() {
            requireOpen();
            return context.auditDirectory.createdAt().atZone(BUSINESS_ZONE).toInstant()
                .truncatedTo(java.time.temporal.ChronoUnit.SECONDS).toString();
        }
        public String getCreationAfterSnapshot() {
            requireOpen();
            Map<String, Object> snapshot = new LinkedHashMap<>();
            snapshot.put("created", true);
            snapshot.put("initialAdminUserId", Long.toString(initialAdminUserId));
            Map<String, Object> printInitialization = context.printInitializationAudit();
            if (!printInitialization.isEmpty()) snapshot.put("printInitialization", printInitialization);
            var carryForward = context.carryForwardInitialization();
            if (!carryForward.isEmpty()) snapshot.put("carryForwardInitialization", carryForward);
            return json(snapshot);
        }
        public TenantTableRouteService.AuditSourceColumns getSourceColumns() { requireOpen(); return sourceColumns; }
        public byte[] getSourceNamespace() { return getSourceColumns().namespace(); }
        public byte[] getSourceEventKey() { return getSourceColumns().eventKey(); }
        public Integer getSourceSubeventPresent() { return getSourceColumns().subeventPresent(); }
        public byte[] getSourceIdentityHash() { return getSourceColumns().identityHash(); }
        public String getArchiveBatchTable() { requireOpen(); return archiveTables.get("audit_archive_batch"); }
        public String getArchiveObjectTable() { requireOpen(); return archiveTables.get("audit_archive_object"); }
        public String getArchiveIndexTable() { requireOpen(); return archiveTables.get("audit_archive_index"); }
        public String getArchivePinTable() { requireOpen(); return archiveTables.get("audit_archive_pin"); }

        public static PlatformTenantAuditAppendScope requireForAllocation(PlatformTenantAuditAppendScope scope) {
            if (scope == null) throw new TenantLifecycleFenceException("创建审计追加能力缺失");
            scope.requireOpen();
            if (scope.allocated || scope.inserted) throw new TenantLifecycleFenceException("创建审计事件键已分配");
            scope.allocated = true;
            return scope;
        }

        public static PlatformTenantAuditAppendScope requireForIdentityLock(PlatformTenantAuditAppendScope scope) {
            if (scope == null) throw new TenantLifecycleFenceException("创建审计追加能力缺失");
            scope.requireOpen();
            if (!scope.allocated || scope.identityLockClaimed || scope.inserted) {
                throw new TenantLifecycleFenceException("创建审计身份锁阶段不符");
            }
            scope.identityLockClaimed = true;
            return scope;
        }

        public static PlatformTenantAuditAppendScope requireForInsert(
            PlatformTenantAuditAppendScope scope, TenantAuditEventRow row) {
            if (scope == null || row == null) throw new TenantLifecycleFenceException("创建审计行或追加能力缺失");
            scope.requireOpen();
            if (!scope.allocated || !scope.identityLockConfirmed || scope.inserted
                || !scope.getTenantCode().equals(row.tenantCode())
                || !scope.getTenantName().equals(row.tenantName())
                || !"PLATFORM_USER".equals(row.actorKind())
                || !Objects.equals(scope.getOperatorUserId(), row.operatorUserId())
                || !scope.getOperatorUsername().equals(row.operatorUsername())
                || !Objects.equals(scope.getOperatorRealName(), row.operatorRealName())
                || !scope.getClientIp().equals(row.clientIp())
                || !scope.getOccurredAtIso().equals(row.occurredAtIso())
                || !"tenant".equals(row.moduleCode()) || !"TENANT_CREATE".equals(row.actionType())
                || !"TENANT".equals(row.targetType()) || !scope.getTenantCode().equals(row.targetCode())
                || !Integer.valueOf(0).equals(row.crossTenant()) || row.sourceTenantCode() != null
                || !"{}".equals(row.beforeSnapshot()) || !scope.getCreationAfterSnapshot().equals(row.afterSnapshot())) {
                throw new TenantLifecycleFenceException("创建审计行与固定追加能力不一致");
            }
            scope.inserted = true;
            return scope;
        }

        public static PlatformTenantAuditAppendScope requireForIdentityComparison(PlatformTenantAuditAppendScope scope) {
            if (scope == null) throw new TenantLifecycleFenceException("创建审计追加能力缺失");
            scope.requireOpen();
            if (!scope.allocated || !scope.identityLockConfirmed || scope.inserted) {
                throw new TenantLifecycleFenceException("创建审计身份比较阶段不符");
            }
            return scope;
        }

        public void confirmIdentityLock() {
            requireOpen();
            if (!allocated || !identityLockClaimed || identityLockConfirmed || inserted) {
                throw new TenantLifecycleFenceException("创建审计身份锁结果无效");
            }
            identityLockConfirmed = true;
        }

        public void confirmReusedIdentity() {
            requireForIdentityComparison(this);
            inserted = true;
        }

        public void close() { closed = true; }

        private void requireOpen() {
            if (closed) throw new TenantLifecycleFenceException("创建审计追加能力已关闭");
            context.requireSignedProvisioningContext();
            if (Thread.currentThread() != owner || org.springframework.security.core.context.SecurityContextHolder.getContext() != security
                || authentication == null || security.getAuthentication() != authentication || !authentication.isAuthenticated()
                || !(authentication.getPrincipal() instanceof com.fms.security.JwtUserPrincipal principal)
                || principal.isCrossTenant() || !"system".equalsIgnoreCase(principal.tenantCode())
                || !"system".equalsIgnoreCase(principal.homeTenantCode())
                || !Objects.equals(principal.userId(), actor.userId()) || !Objects.equals(principal.username(), actor.username())
                || org.springframework.web.context.request.RequestContextHolder.getRequestAttributes() != request
                || !(request instanceof org.springframework.web.context.request.ServletRequestAttributes servlet)
                || servlet.getRequest() == null || !Objects.equals(actor.clientIp(), servlet.getRequest().getRemoteAddr())) {
                throw new TenantLifecycleFenceException("创建审计原认证或请求已失效");
            }
        }

        @Override
        public String toString() { return "PlatformTenantAuditAppendScope[创建审计能力不回显]"; }
    }

    /** 已提交创建预留签出的锁外归档预取来源；不授予业务写入权限。 */
    static final class CreationAuditPrefetchSource {
        private final long reservationId;
        private final PlatformIdentityAuthorizationReader.TenantCreationActor actor;
        private final org.springframework.security.core.context.SecurityContext security =
            org.springframework.security.core.context.SecurityContextHolder.getContext();
        private final org.springframework.security.core.Authentication authentication = security.getAuthentication();
        private final org.springframework.web.context.request.RequestAttributes request =
            org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();
        private final Thread owner = Thread.currentThread();

        private CreationAuditPrefetchSource(CreateReservation reservation) {
            Objects.requireNonNull(reservation);
            TenantCreationReservationRow row = Objects.requireNonNull(reservation.row());
            this.actor = Objects.requireNonNull(reservation.actor());
            if (reservation.completedRecord() != null || row.getId() == null || row.getId() <= 0
                || !"PREPARING".equals(row.getState()) || !Objects.equals(row.getCreatedByUserId(), actor.userId())) {
                throw new TenantLifecycleFenceException("企业创建归档预取来源无效");
            }
            this.reservationId = row.getId();
            requireCurrent();
        }

        void requireCurrent() {
            if (Thread.currentThread() != owner || org.springframework.security.core.context.SecurityContextHolder.getContext() != security
                || authentication == null || security.getAuthentication() != authentication || !authentication.isAuthenticated()
                || !(authentication.getPrincipal() instanceof com.fms.security.JwtUserPrincipal principal)
                || principal.isCrossTenant() || !"system".equalsIgnoreCase(principal.tenantCode())
                || !"system".equalsIgnoreCase(principal.homeTenantCode()) || !Objects.equals(principal.userId(), actor.userId())
                || !Objects.equals(principal.username(), actor.username())
                || org.springframework.web.context.request.RequestContextHolder.getRequestAttributes() != request
                || !(request instanceof org.springframework.web.context.request.ServletRequestAttributes servlet)
                || servlet.getRequest() == null || !Objects.equals(actor.clientIp(), servlet.getRequest().getRemoteAddr())) {
                throw new TenantLifecycleFenceException("企业创建归档预取来源绑定已失效");
            }
        }

        long reservationId() { requireCurrent(); return reservationId; }
        @Override public String toString() { return "CreationAuditPrefetchSource[来源不回显]"; }
    }

    /** 仅创建主事务在真实来源写入完成后签发的平台业务审计事实。 */
    static final class PlatformCreationAuditIntent {
        private final ProvisioningContext context;
        private final PlatformIdentityAuthorizationReader.TenantCreationActor actor;
        private final long tenantId, initialAdminUserId;
        private final String tenantCode, tenantName;
        private final boolean initialized, automaticInitialization;
        private final String occurredAtIso;
        private final org.springframework.security.core.context.SecurityContext security =
            org.springframework.security.core.context.SecurityContextHolder.getContext();
        private final org.springframework.security.core.Authentication authentication = security.getAuthentication();
        private final org.springframework.web.context.request.RequestAttributes request =
            org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();
        private final Thread owner = Thread.currentThread();

        private PlatformCreationAuditIntent(ProvisioningContext context, TenantDirectoryRow directory,
            PlatformIdentityAuthorizationReader.TenantCreationActor actor, boolean initialized,
            boolean automaticInitialization, long initialAdminUserId, TenantCreationAuditWriter.PreparedSuccess enterpriseAudit) {
            this.context = Objects.requireNonNull(context);
            this.actor = Objects.requireNonNull(actor);
            Objects.requireNonNull(directory).requireConsistent();
            this.tenantId = directory.getId();
            this.tenantCode = directory.getTenantCode();
            this.tenantName = directory.getTenantName();
            this.initialized = initialized;
            this.automaticInitialization = automaticInitialization;
            this.initialAdminUserId = initialAdminUserId;
            this.occurredAtIso = Objects.requireNonNull(enterpriseAudit).occurredAtFor(context);
            if (tenantId <= 0 || initialAdminUserId <= 0 || tenantName == null || tenantName.isBlank()
                || tenantId != context.getTenantId() || !tenantCode.equals(context.tenantCode())
                || !Objects.equals(actor.userId(), context.getCreatedByUserId())) {
                throw new TenantLifecycleFenceException("平台企业创建审计来源不一致");
            }
            requireCurrent();
        }

        void requireCurrent() {
            context.requireSignedProvisioningContext();
            if (Thread.currentThread() != owner || org.springframework.security.core.context.SecurityContextHolder.getContext() != security
                || authentication == null || security.getAuthentication() != authentication || !authentication.isAuthenticated()
                || !(authentication.getPrincipal() instanceof com.fms.security.JwtUserPrincipal principal)
                || principal.isCrossTenant() || !"system".equalsIgnoreCase(principal.tenantCode())
                || !"system".equalsIgnoreCase(principal.homeTenantCode()) || !Objects.equals(principal.userId(), actor.userId())
                || !Objects.equals(principal.username(), actor.username())
                || org.springframework.web.context.request.RequestContextHolder.getRequestAttributes() != request
                || !(request instanceof org.springframework.web.context.request.ServletRequestAttributes servlet)
                || servlet.getRequest() == null || !Objects.equals(actor.clientIp(), servlet.getRequest().getRemoteAddr())) {
                throw new TenantLifecycleFenceException("平台企业创建审计绑定已失效");
            }
        }
        ProvisioningContext context() { requireCurrent(); return context; }
        PlatformIdentityAuthorizationReader.TenantCreationActor actor() { requireCurrent(); return actor; }
        long tenantId() { requireCurrent(); return tenantId; }
        String tenantCode() { requireCurrent(); return tenantCode; }
        String tenantName() { requireCurrent(); return tenantName; }
        long initialAdminUserId() { requireCurrent(); return initialAdminUserId; }
        boolean initialized() { requireCurrent(); return initialized; }
        boolean automaticInitialization() { requireCurrent(); return automaticInitialization; }
        String occurredAtIso() { requireCurrent(); return occurredAtIso; }
    }

    public enum TenantCreationFailureStage { PRE_RESERVATION, DDL_FAILURE, FINAL_DATA_ROLLED_BACK }

    public enum TenantCreationFailureClassification {
        AUTHORIZATION_REJECTED, RESERVATION_REJECTED, TEMPLATE_MISMATCH,
        TABLE_GROUP_FAILED, FINAL_INITIALIZATION_FAILED, FINAL_AUDIT_FAILED
    }

    /** 原创建阶段终止后的单次失败审计意图；不保存异常、SQL或能力摘要。 */
    public static final class TenantCreationFailureIntent {
        private final PlatformIdentityAuthorizationReader.TenantCreationActor actor;
        private final String requestTenantCode;
        private final Long reservationId;
        private final String reservationTenantCode;
        private final Long createdByUserId;
        private final String operationId;
        private final TenantCreationFailureStage stage;
        private final TenantCreationFailureClassification classification;
        private final String occurredAtIso;
        private final java.util.concurrent.atomic.AtomicBoolean consumed = new java.util.concurrent.atomic.AtomicBoolean();

        private TenantCreationFailureIntent(PlatformIdentityAuthorizationReader.TenantCreationActor actor,
            String requestTenantCode, TenantCreationReservationRow reservation, TenantCreationFailureStage stage,
            TenantCreationFailureClassification classification, int transactionStatus) {
            this.actor = Objects.requireNonNull(actor);
            this.requestTenantCode = requestTenantCode;
            this.stage = Objects.requireNonNull(stage);
            this.classification = Objects.requireNonNull(classification);
            if (stage == TenantCreationFailureStage.PRE_RESERVATION) {
                if (reservation != null) throw new TenantLifecycleFenceException("预留前失败不能含预留行");
            } else {
                if (reservation == null || reservation.getId() == null || reservation.getId() <= 0
                    || reservation.getCreatedByUserId() == null || !actor.userId().equals(reservation.getCreatedByUserId())
                    || !"PREPARING".equals(reservation.getState())) {
                    throw new TenantLifecycleFenceException("企业创建失败审计预留事实无效");
                }
            }
            if (stage == TenantCreationFailureStage.FINAL_DATA_ROLLED_BACK
                && transactionStatus != TransactionSynchronization.STATUS_ROLLED_BACK) {
                throw new TenantLifecycleFenceException("最终事务回滚尚未确认");
            }
            this.reservationId = reservation == null ? null : reservation.getId();
            this.reservationTenantCode = reservation == null ? null : reservation.getTenantCode();
            this.createdByUserId = reservation == null ? null : reservation.getCreatedByUserId();
            this.operationId = reservation == null ? null : reservation.getOperationId();
            this.occurredAtIso = java.time.Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS).toString();
        }

        public Long reservationId() { return reservationId; }
        public String operationId() { return operationId; }
        public String reservationTenantCode() { return reservationTenantCode; }
        public Long createdByUserId() { return createdByUserId; }
        public String requestTenantCode() { return requestTenantCode; }
        public TenantCreationFailureStage stage() { return stage; }

        public String targetType() {
            return reservationId == null ? "TENANT_CREATE_REQUEST" : "TENANT_CREATION_RESERVATION";
        }

        public byte[] targetCode() {
            String value = reservationId == null ? requestTenantCode : reservationId.toString();
            if (value == null) return null;
            byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
            if (bytes.length > 256) throw new TenantLifecycleFenceException("企业创建失败审计目标编码超范围");
            return bytes;
        }

        public String changeSummary() {
            String phase = switch (stage) {
                case PRE_RESERVATION -> "预留前";
                case DDL_FAILURE -> "非事务表组准备";
                case FINAL_DATA_ROLLED_BACK -> "最终数据事务回滚";
            };
            String reason = switch (classification) {
                case AUTHORIZATION_REJECTED -> "授权复核未通过";
                case RESERVATION_REJECTED -> "预留事实未通过核验";
                case TEMPLATE_MISMATCH -> "表组模板核验未通过";
                case TABLE_GROUP_FAILED -> "表组未完成";
                case FINAL_INITIALIZATION_FAILED -> "企业初始化未完成";
                case FINAL_AUDIT_FAILED -> "企业成功审计未完成";
            };
            return "企业创建失败；阶段=" + phase + "；分类=" + reason;
        }

        public String occurredAtIso() { return occurredAtIso; }
        public Long operatorUserId() { return actor.userId(); }
        public String operatorUsername() { return actor.username(); }
        public String operatorRealName() { return actor.realName(); }
        public String clientIp() { return actor.clientIp(); }

        public TenantCreationFailureAuditAppendScope openAppendScope(DataSource primaryDataSource) {
            if (!consumed.compareAndSet(false, true)) throw new TenantLifecycleFenceException("创建失败意图已消费");
            return new TenantCreationFailureAuditAppendScope(this, primaryDataSource);
        }

        @Override
        public String toString() { return "TenantCreationFailureIntent[审计意图不回显]"; }
    }

    /** 只允许在原失败阶段完全结束后的独立公共事务中追加一次失败审计。 */
    public static final class TenantCreationFailureAuditAppendScope {
        private final TenantCreationFailureIntent intent;
        private final DataSource primaryDataSource;
        private final ConnectionHolder holder;
        private final Connection connection;
        private final Thread owner = Thread.currentThread();
        private volatile boolean active = true;
        private boolean allocated;
        private boolean identityLockClaimed;
        private boolean inserted;
        private final TransactionSynchronization marker = new TransactionSynchronization() {
            @Override public void suspend() { active = false; }
            @Override public void resume() { active = false; }
            @Override public void afterCommit() { active = false; }
            @Override public void afterCompletion(int status) { active = false; }
        };

        private TenantCreationFailureAuditAppendScope(TenantCreationFailureIntent intent, DataSource primaryDataSource) {
            this.intent = Objects.requireNonNull(intent);
            this.primaryDataSource = Objects.requireNonNull(primaryDataSource);
            Object resource = TransactionSynchronizationManager.getResource(primaryDataSource);
            if (!TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.isSynchronizationActive()
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly()
                || !Objects.equals(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel(),
                    Connection.TRANSACTION_READ_COMMITTED)
                || !(resource instanceof ConnectionHolder currentHolder)) {
                throw new TenantLifecycleFenceException("创建失败审计未绑定独立READ_COMMITTED事务");
            }
            this.holder = currentHolder;
            try {
                this.connection = currentHolder.getConnection();
            } catch (IllegalStateException missing) {
                throw new TenantLifecycleFenceException("创建失败审计事务连接核验失败", missing);
            }
            try {
                if (connection.isClosed() || connection.getTransactionIsolation() != Connection.TRANSACTION_READ_COMMITTED) {
                    throw new TenantLifecycleFenceException("创建失败审计事务连接无效");
                }
            } catch (SQLException invalid) {
                throw new TenantLifecycleFenceException("创建失败审计事务连接核验失败");
            }
            TransactionSynchronizationManager.registerSynchronization(marker);
        }

        public Long getOperatorUserId() { requireOpen(); return intent.operatorUserId(); }
        public byte[] getOperatorUsername() { requireOpen(); return intent.operatorUsername().getBytes(StandardCharsets.UTF_8); }
        public String getOperatorRealName() { requireOpen(); return intent.operatorRealName(); }
        public String getClientIp() { requireOpen(); return intent.clientIp(); }
        public String getTargetType() { requireOpen(); return intent.targetType(); }
        public byte[] getTargetCode() { requireOpen(); return intent.targetCode(); }
        public String getChangeSummary() { requireOpen(); return intent.changeSummary(); }
        public String getOccurredAtIso() { requireOpen(); return intent.occurredAtIso(); }

        public static TenantCreationFailureAuditAppendScope requireForAllocation(
            TenantCreationFailureAuditAppendScope scope) {
            if (scope == null) throw new TenantLifecycleFenceException("创建失败审计追加能力缺失");
            scope.requireOpen();
            if (scope.allocated || scope.inserted) throw new TenantLifecycleFenceException("创建失败审计事件键已分配");
            scope.allocated = true;
            return scope;
        }

        public static TenantCreationFailureAuditAppendScope requireForIdentityLock(
            TenantCreationFailureAuditAppendScope scope) {
            if (scope == null) throw new TenantLifecycleFenceException("创建失败审计追加能力缺失");
            scope.requireOpen();
            if (!scope.allocated || scope.identityLockClaimed || scope.inserted) {
                throw new TenantLifecycleFenceException("创建失败审计身份锁阶段不符");
            }
            scope.identityLockClaimed = true;
            return scope;
        }

        public static TenantCreationFailureAuditAppendScope requireForInsert(
            TenantCreationFailureAuditAppendScope scope, TenantCreationFailureAuditRow row) {
            if (scope == null || row == null) throw new TenantLifecycleFenceException("创建失败审计行或能力缺失");
            scope.requireOpen();
            if (!scope.allocated || !scope.identityLockClaimed || scope.inserted
                || !Objects.equals(scope.getOperatorUserId(), row.getOperatorUserId())
                || !java.util.Arrays.equals(scope.getOperatorUsername(), row.getOperatorUsername())
                || !Objects.equals(scope.getOperatorRealName(), row.getOperatorRealName())
                || !Objects.equals(scope.getClientIp(), row.getClientIp())
                || !Objects.equals(scope.getTargetType(), row.getTargetType())
                || !java.util.Arrays.equals(scope.getTargetCode(), row.getTargetCode())
                || !Objects.equals(scope.getChangeSummary(), row.getChangeSummary())
                || !Objects.equals(scope.getOccurredAtIso(), row.getOccurredAtIso())) {
                throw new TenantLifecycleFenceException("创建失败审计行与固定追加能力不一致");
            }
            scope.inserted = true;
            return scope;
        }

        public void close() { active = false; }

        private void requireOpen() {
            Object resource = TransactionSynchronizationManager.getResource(primaryDataSource);
            if (!active || owner != Thread.currentThread()
                || !TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.isSynchronizationActive()
                || !Objects.equals(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel(),
                    Connection.TRANSACTION_READ_COMMITTED)
                || resource != holder
                || !TransactionSynchronizationManager.getSynchronizations().stream().anyMatch(value -> value == marker)) {
                throw new TenantLifecycleFenceException("创建失败审计追加能力已失效");
            }
            Connection boundConnection;
            try {
                boundConnection = holder.getConnection();
            } catch (IllegalStateException missing) {
                active = false;
                throw new TenantLifecycleFenceException("创建失败审计事务连接核验失败", missing);
            }
            try {
                if (boundConnection != connection || connection.isClosed()
                    || connection.getTransactionIsolation() != Connection.TRANSACTION_READ_COMMITTED) {
                    active = false;
                    throw new TenantLifecycleFenceException("创建失败审计事务连接已变化");
                }
            } catch (SQLException invalid) {
                active = false;
                throw new TenantLifecycleFenceException("创建失败审计事务连接核验失败");
            }
        }

        @Override
        public String toString() { return "TenantCreationFailureAuditAppendScope[失败审计能力不回显]"; }
    }

    private final TenantInitializer initializer;
    private final TenantUserProvisioner userProvisioner;
    private final TenantLifecycleFenceRepository lifecycleFence;
    private final TenantLifecycleWriteGuard lifecycleWriteGuard;
    private final DataSource primaryDataSource;
    private final TenantCreationReservationMapper reservations;
    private final TenantDirectoryMapper tenantDirectories;
    private final TenantConfigMapper tenantConfigs;
    private final TenantTableGroupProvisioner tableGroupProvisioner;
    private final PlatformIdentityAuthorizationReader authorizationReader;
    private final TenantCreationAuditWriter creationAuditWriter;
    private final TenantCreationFailureAuditWriter failureAuditWriter;
    private final TransactionTemplate isolatedReadCommitted;
    private final com.fms.user.UserService userService;
    private TenantSchemaVersionInitializer schemaVersionInitializer;
    private PlatformTenantBusinessAuditWriter platformTenantBusinessAuditWriter;
    private com.fms.auth.PrimaryTransactionContexts qualificationContexts;
    private com.fms.auth.IdentityQualificationState qualifications;
    private org.mybatis.spring.SqlSessionTemplate qualificationSessions;
    private TransactionTemplate qualificationFinalTransaction;
    private TenantTransactionWriteLock qualificationWriteLock;
    private ObjectProvider<PrintTemplateService> printTemplates;
    private ObjectProvider<AccountingSubjectService> subjectTemplates;
    private ObjectProvider<AuxiliaryPresetVersionService> auxiliaryTypePresets;
    private ObjectProvider<ReportTemplateService> reportTemplates;
    private ObjectProvider<VoucherSummaryLibraryService> voucherSummaryPresets;
    private ObjectProvider<AssetCategoryPresetService> assetCategoryPresets;
    private ObjectProvider<CarryForwardPresetService> carryForwardPresets;
    private ObjectProvider<FormalVoucherPresetService> businessVoucherPresets;
    private ObjectProvider<AccountingRulePresetSources> accountingRulePresets;
    @Autowired
    void bindPrintTemplateInitialization(ObjectProvider<PrintTemplateService> printTemplates) {
        this.printTemplates = printTemplates;
    }

    @Autowired
    void bindSubjectTemplateInitialization(ObjectProvider<AccountingSubjectService> subjectTemplates) {
        this.subjectTemplates = subjectTemplates;
    }

    @Autowired
    void bindAuxiliaryTypePresetInitialization(ObjectProvider<AuxiliaryPresetVersionService> auxiliaryTypePresets) {
        this.auxiliaryTypePresets = auxiliaryTypePresets;
    }

    @Autowired
    void bindReportTemplateInitialization(ObjectProvider<ReportTemplateService> reportTemplates) {
        this.reportTemplates = reportTemplates;
    }

    @Autowired
    void bindPublishedPresetInitialization(ObjectProvider<VoucherSummaryLibraryService> voucherSummaryPresets,
        ObjectProvider<AssetCategoryPresetService> assetCategoryPresets, ObjectProvider<CarryForwardPresetService> carryForwardPresets,
        ObjectProvider<FormalVoucherPresetService> businessVoucherPresets,
        ObjectProvider<AccountingRulePresetSources> accountingRulePresets) {
        this.voucherSummaryPresets = voucherSummaryPresets;
        this.assetCategoryPresets = assetCategoryPresets;
        this.carryForwardPresets = carryForwardPresets;
        this.businessVoucherPresets = businessVoucherPresets;
        this.accountingRulePresets = accountingRulePresets;
    }

    @Autowired
    void bindSchemaVersionInitializer(TenantSchemaVersionInitializer initializer) {
        this.schemaVersionInitializer = Objects.requireNonNull(initializer);
    }

    @Autowired
    void bindPlatformTenantBusinessAuditWriter(PlatformTenantBusinessAuditWriter writer) {
        this.platformTenantBusinessAuditWriter = Objects.requireNonNull(writer);
    }

    @Autowired
    void bindQualificationCreation(com.fms.auth.PrimaryTransactionContexts contexts,
            org.mybatis.spring.SqlSessionTemplate sessions, PlatformTransactionManager manager,
            TenantTransactionWriteLock writeLock) {
        this.qualificationContexts = Objects.requireNonNull(contexts);
        this.qualifications = new com.fms.auth.IdentityQualificationState(contexts);
        this.qualificationSessions = Objects.requireNonNull(sessions);
        this.qualificationWriteLock = Objects.requireNonNull(writeLock);
        var environment = sessions.getSqlSessionFactory().getConfiguration().getEnvironment();
        if (environment == null || environment.getDataSource() != primaryDataSource
            || sessions.getExecutorType() != org.apache.ibatis.session.ExecutorType.SIMPLE
            || !(environment.getTransactionFactory() instanceof org.mybatis.spring.transaction.SpringManagedTransactionFactory)) {
            throw new TenantLifecycleFenceException("企业资格初始化必须使用原主会话工厂");
        }
        this.qualificationFinalTransaction = new TransactionTemplate(Objects.requireNonNull(manager));
        this.qualificationFinalTransaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public TenantService(
        TenantRepository repository,
        TenantInitializer initializer,
        TenantUserProvisioner userProvisioner,
        AuditService auditService,
        ApplicationEventPublisher eventPublisher
    ) {
        this(repository, initializer, userProvisioner, auditService, eventPublisher,
            new NoOpTenantLifecycleFenceRepository());
    }

    public TenantService(
        TenantRepository repository,
        TenantInitializer initializer,
        TenantUserProvisioner userProvisioner,
        AuditService auditService,
        ApplicationEventPublisher eventPublisher,
        TenantLifecycleFenceRepository lifecycleFence
    ) {
        this(repository, initializer, userProvisioner, auditService, eventPublisher, lifecycleFence,
            new TenantLifecycleWriteGuard(lifecycleFence, repository));
    }

    public TenantService(
        TenantRepository repository,
        TenantInitializer initializer,
        TenantUserProvisioner userProvisioner,
        AuditService auditService,
        ApplicationEventPublisher eventPublisher,
        TenantLifecycleFenceRepository lifecycleFence,
        TenantLifecycleWriteGuard lifecycleWriteGuard
    ) {
        this.initializer = initializer;
        this.userProvisioner = userProvisioner;
        this.lifecycleFence = lifecycleFence;
        this.lifecycleWriteGuard = lifecycleWriteGuard;
        this.primaryDataSource = null;
        this.reservations = null;
        this.tenantDirectories = null;
        this.tenantConfigs = null;
        this.tableGroupProvisioner = null;
        this.authorizationReader = null;
        this.creationAuditWriter = null;
        this.failureAuditWriter = null;
        this.isolatedReadCommitted = null;
        this.userService = null;
    }

    @Autowired
    public TenantService(
        TenantInitializer initializer,
        TenantUserProvisioner userProvisioner,
        AuditService auditService,
        ApplicationEventPublisher eventPublisher,
        TenantLifecycleFenceRepository lifecycleFence,
        TenantLifecycleWriteGuard lifecycleWriteGuard,
        PlatformTransactionManager transactionManager,
        DataSource primaryDataSource,
        TenantCreationReservationMapper reservations,
        TenantDirectoryMapper tenantDirectories,
        TenantConfigMapper tenantConfigs,
        TenantTableGroupProvisioner tableGroupProvisioner,
        PlatformIdentityAuthorizationReader authorizationReader,
        TenantCreationAuditWriter creationAuditWriter,
        TenantCreationFailureAuditWriter failureAuditWriter,
        com.fms.user.UserService userService,
        TenantTableRouteService noticeRoutes
    ) {
        this.initializer = initializer;
        this.userProvisioner = userProvisioner;
        this.lifecycleFence = lifecycleFence;
        this.lifecycleWriteGuard = lifecycleWriteGuard;
        this.primaryDataSource = primaryDataSource;
        this.reservations = reservations;
        this.tenantDirectories = tenantDirectories;
        this.tenantConfigs = tenantConfigs;
        this.tableGroupProvisioner = tableGroupProvisioner;
        this.authorizationReader = authorizationReader;
        this.creationAuditWriter = creationAuditWriter;
        this.failureAuditWriter = failureAuditWriter;
        this.userService = userService;
        if (transactionManager == null) {
            this.isolatedReadCommitted = null;
        } else {
            this.isolatedReadCommitted = new TransactionTemplate(transactionManager);
            this.isolatedReadCommitted.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            this.isolatedReadCommitted.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
            this.isolatedReadCommitted.setReadOnly(false);
        }
    }

    public List<TenantInitializationPackages.Option> initializationPackages(String standard, String mode, String fiscalYear) {
        if (isolatedReadCommitted == null) throw new TenantLifecycleFenceException("企业初始化方案查询主事务不可用");
        return isolatedReadCommitted.execute(transaction -> {
            boolean automatic = InitializationMode.auto.name().equals(mode);
            var actor = requireInitializationQueryActor(automatic);
            final AccountingStandard selectedStandard;
            final InitializationMode selectedMode;
            final Integer selectedYear;
            try {
                if (fiscalYear != null && !fiscalYear.matches("[0-9]+")) throw new NumberFormatException();
                selectedStandard = AccountingStandard.valueOf(Objects.toString(standard, ""));
                selectedMode = InitializationMode.valueOf(Objects.toString(mode, ""));
                selectedYear = fiscalYear == null ? null : Integer.valueOf(fiscalYear);
            } catch (IllegalArgumentException invalid) {
                throw new BusinessException(4001, "初始化方案查询参数无效", HttpStatus.BAD_REQUEST);
            }
            var options = TenantInitializationPackages.options(selectedStandard, selectedMode, selectedYear);
            if (!automatic || options.isEmpty()) return options;

            // 每个准则只登记一套方案，查询与正式预留按同一组来源锁读。
            var selection = TenantInitializationPackages.publishedPresetSelection(selectedStandard, options.getFirst().packageId());
            try {
                captureInitializationSources(selection, selectedYear, null);
            } catch (BusinessException unavailable) {
                if (unavailable.status() != HttpStatus.NOT_FOUND && unavailable.status() != HttpStatus.CONFLICT) throw unavailable;
                transaction.setRollbackOnly();
                options = List.of();
            }
            if (!Objects.equals(actor.userId(), requireInitializationQueryActor(true).userId())) {
                throw new TenantLifecycleFenceException("企业初始化方案读取期间创建主体已变化");
            }
            return options;
        });
    }

    private PlatformIdentityAuthorizationReader.TenantCreationActor requireInitializationQueryActor(boolean automatic) {
        try {
            return authorizationReader.requireCurrentTenantCreationActor(automatic);
        } catch (IllegalStateException unavailable) {
            throw new TenantLifecycleFenceException("企业初始化方案查询资格暂不可核", unavailable);
        }
    }

    public TenantCreateResponse create(TenantCreateRequest request) {
        return create(request, null);
    }

    /** 专用夹具沿真实平台操作者建企。原公开入口只使用完整的现行目录。 */
    TenantCreateResponse createInitializationComponentSample(TenantCreateRequest request, java.nio.file.Path preparationPlan, String planSha256) {
        requireProvisioningInfrastructure();
        if (request == null || request.initializationMode() != InitializationMode.skip) {
            throw new TenantLifecycleFenceException("合成企业须使用受管跳过建账请求");
        }
        requireNoPrimaryTransactionOrResource();
        // 先以正式请求校验现权，再做事务外的私有原件核验，原预留仍会在主事务内重查权限和现场。
        var actor = isolatedReadCommitted.execute(status -> authorizationReader.requireCurrentTenantCreationActor(false));
        if (actor == null) throw new TenantLifecycleFenceException("合成企业创建资格暂不可核");
        var sample = TenantAuditUpgradeCommand.openComponentPreparationForCreation(preparationPlan, planSha256,
            request.tenantCode(), tableGroupProvisioner.currentCatalogSha256());
        return create(request, sample);
    }

    private TenantCreateResponse create(TenantCreateRequest request, TenantAuditUpgradeCommand.ComponentSamplePreparation sample) {
        Objects.requireNonNull(request, "request");
        request.requireBookkeepingInputs();
        request.requireDirectoryNames();
        request.requireCapacity();
        TenantCodeValidator.requireValid(request.tenantCode());
        if (request.tenantName() == null || request.accountingStandard() == null
            || request.carryForwardMethod() == null || request.initializationMode() == null) {
            throw new IllegalArgumentException("企业创建资料缺失");
        }
        String requestDigest = TenantCreationDigests.request(request);
        requireProvisioningInfrastructure();
        requireNoPrimaryTransactionOrResource();

        AtomicReference<PlatformIdentityAuthorizationReader.TenantCreationActor> actor = new AtomicReference<>();
        AtomicReference<TenantCreationReservationRow> observedReservation = new AtomicReference<>();
        CreateReservation reservation;
        try {
            reservation = isolatedReadCommitted.execute(status -> reserveOrResume(
                request, requestDigest, actor, observedReservation, sample
            ));
        } catch (RuntimeException failure) {
            var observed = observedReservation.get();
            if (observed != null && actor.get() != null) {
                return reconcileCreationFailure(request, requestDigest,
                    new CreateReservation(observed, actor.get(), null), null, failure);
            }
            if (actor.get() != null) {
                appendFailure(new TenantCreationFailureIntent(actor.get(), request.tenantCode(), null,
                    TenantCreationFailureStage.PRE_RESERVATION,
                    TenantCreationFailureClassification.RESERVATION_REJECTED,
                    TransactionSynchronization.STATUS_UNKNOWN));
            }
            throw safeCreateFailure(failure);
        }
        if (reservation.completedRecord() != null) {
            return TenantCreateResponse.of(reservation.completedRecord().toResponse(),
                request.tenantCode() + "_admin", null);
        }
        TenantCreationReservationRow committedReservation = reservation.row();
        TenantCreationGrant grant = new TenantCreationGrant(reservation.row(), () -> recheckReservation(
            request, requestDigest, reservation.row(), reservation.actor()
        ), sample);
        try {
            tableGroupProvisioner.prepareEmptyTables(grant);
        } catch (RuntimeException failure) {
            var intent = new TenantCreationFailureIntent(reservation.actor(), request.tenantCode(), reservation.row(),
                TenantCreationFailureStage.DDL_FAILURE,
                TenantCreationFailureClassification.TABLE_GROUP_FAILED,
                TransactionSynchronization.STATUS_UNKNOWN);
            return reconcileCreationFailure(request, requestDigest, reservation, intent, failure);
        }

        AtomicInteger finalStatus = new AtomicInteger(TransactionSynchronization.STATUS_UNKNOWN);
        AtomicReference<TenantCreationFailureClassification> finalFailure = new AtomicReference<>(
            TenantCreationFailureClassification.RESERVATION_REJECTED);
        try {
            if (platformTenantBusinessAuditWriter == null) {
                throw new TenantLifecycleFenceException("平台企业业务审计写入器未配置");
            }
            requireNoPrimaryTransactionOrResource();
            var archivePrefetch = platformTenantBusinessAuditWriter.prefetchCreation(new CreationAuditPrefetchSource(reservation));
            if (qualificationContexts == null || qualificationFinalTransaction == null || qualifications == null
                || qualificationSessions == null) throw new TenantLifecycleFenceException("企业资格初始化能力未配置");
            TenantCreateResponse created = qualificationContexts.execute(qualificationFinalTransaction, status -> createFinal(
                request, requestDigest, reservation, finalStatus, finalFailure, archivePrefetch, sample
            ));
            if (created == null) throw new TenantLifecycleFenceException("企业创建事务未返回结果");
            return created;
        } catch (RuntimeException failure) {
            TenantCreationFailureIntent intent = null;
            if (finalStatus.get() == TransactionSynchronization.STATUS_ROLLED_BACK) {
                PlatformIdentityAuthorizationReader.TenantCreationActor verifiedActor = actor.get() == null
                    ? reservation.actor() : actor.get();
                intent = new TenantCreationFailureIntent(verifiedActor, request.tenantCode(), committedReservation,
                    TenantCreationFailureStage.FINAL_DATA_ROLLED_BACK, finalFailure.get(), finalStatus.get());
            }
            return reconcileCreationFailure(request, requestDigest, reservation, intent, failure);
        }
    }

    private TenantCreateResponse reconcileCreationFailure(TenantCreateRequest request, String requestDigest,
        CreateReservation reservation, TenantCreationFailureIntent intent, RuntimeException failure) {
        RuntimeException reportedFailure = failure;
        if (intent != null) {
            try {
                appendFailure(intent);
            } catch (RuntimeException auditFailure) {
                reportedFailure = auditFailure;
            }
        }
        try {
            requireNoPrimaryTransactionOrResource();
            TenantRecord completed = isolatedReadCommitted.execute(status -> {
                var actor = authorizationReader.requireCurrentTenantCreationActor(request.initializationMode() == InitializationMode.auto);
                requireSameActor(reservation.actor(), actor);
                lifecycleFence.lockCodeForCreate(request.tenantCode());
                var current = reservations.findForUpdate(reservation.row().getOperationId());
                if (current == null || !"COMPLETED".equals(current.getState())) return null;
                verifyReservationActorAndCapability(current, request, requestDigest, actor);
                if (!sameReservation(reservation.row(), current)) {
                    throw new TenantLifecycleFenceException("已完成企业的预留与原请求不一致");
                }
                return readCompletedCreation(current);
            });
            if (completed != null) {
                return TenantCreateResponse.of(completed.toResponse(), request.tenantCode() + "_admin", null);
            }
        } catch (RuntimeException unverified) {
            // 无法证明已经提交时，按原错误响应，保留原请求作为后续核对依据。
        }
        if (intent != null) logUnconfirmedCreation(intent, failure);
        throw safeCreateFailure(reportedFailure);
    }

    private static void logUnconfirmedCreation(TenantCreationFailureIntent intent, RuntimeException failure) {
        Throwable cause = failure;
        for (int depth = 0; depth < 12 && cause.getCause() != null && cause.getCause() != cause; depth++) {
            cause = cause.getCause();
        }
        var origin = java.util.Arrays.stream(cause.getStackTrace())
            .filter(frame -> frame.getClassName().startsWith("com.fms.")).findFirst();
        // 锁、SQL和业务失败只记录固定分类与代码位置，保留原对外错误和审计。
        LOG.warn("企业创建未确认，阶段={}，分类={}，异常={}，位置={}，预留={}",
            intent.stage, intent.classification, cause.getClass().getSimpleName(), origin.map(Object::toString).orElse("unknown"),
            intent.reservationId);
    }

    private TenantRecord readCompletedCreation(TenantCreationReservationRow reservation) {
        TenantDirectoryRow directory = tenantDirectories.findDirectory(reservation.getTenantCode());
        if (directory == null) throw new TenantLifecycleFenceException("已完成企业缺少公共目录");
        TenantConfigRow configuration = tenantConfigs.findConfiguration(directory);
        boolean allowLegacy = TenantCreationRequestSnapshot.allowsLegacyCreationReceipt(reservation.getCommandSnapshotJson());
        if (!configuration.matchesCreationReceipt(directory.getId(), reservation.getOperationId(), allowLegacy)) {
            throw new TenantLifecycleFenceException("已完成企业与原创建回执归属不一致");
        }
        return configuration.toTenantRecord(directory);
    }

    private CreateReservation reserveOrResume(TenantCreateRequest request, String requestDigest,
        AtomicReference<PlatformIdentityAuthorizationReader.TenantCreationActor> actorRef,
        AtomicReference<TenantCreationReservationRow> observedReservation,
        TenantAuditUpgradeCommand.ComponentSamplePreparation sample) {
        PlatformIdentityAuthorizationReader.TenantCreationActor actor =
            authorizationReader.requireCurrentTenantCreationActor(request.initializationMode() == InitializationMode.auto);
        actorRef.set(actor);
        if (sample != null) {
            requireActiveReadCommittedPrimaryTransaction();
            sample.requireFreshState(DataSourceUtils.getConnection(primaryDataSource), tableGroupProvisioner);
        }
        lifecycleFence.lockCodeForCreate(request.tenantCode());
        TenantCreationReservationRow existing = reservations.findForUpdateByTenantCode(request.tenantCode());
        if (existing != null) {
            if (sample != null) throw new TenantLifecycleFenceException("合成企业原编码已经占用");
            if (request.tenantCode().equalsIgnoreCase(existing.getTenantCode())
                && (!request.tenantCode().equals(existing.getTenantCode())
                    || !Objects.equals(actor.userId(), existing.getCreatedByUserId())
                    || !requestDigest.equals(existing.getRequestSha256()))) {
                throw new BusinessException(1001, "企业编码已存在", HttpStatus.CONFLICT);
            }
            TenantCreationRequestSnapshot.requireComponentSample(existing.getCommandSnapshotJson(), null);
            verifyReservationActorAndCapability(existing, request, requestDigest, actor);
            observedReservation.set(existing);
            if ("COMPLETED".equals(existing.getState())) {
                return new CreateReservation(existing, actor, readCompletedCreation(existing));
            }
        }

        TenantInitializationPackages.requireSelected(request);
        if (tenantDirectories.findDirectory(request.tenantCode()) != null) {
            if (existing != null) {
                throw new TenantLifecycleFenceException("企业创建预留不能安全重试");
            }
            throw new BusinessException(1001, "企业编码已存在", HttpStatus.CONFLICT);
        }
        lifecycleFence.requireNoHistoricalIdentity(request.tenantCode());
        String catalogDigest = tableGroupProvisioner.currentCatalogSha256();
        schemaVersionInitializer.requireSource(tableGroupProvisioner, primaryDataSource, request.tenantCode(), catalogDigest);
        if (existing != null) {
            if (!"PREPARING".equals(existing.getState())
                || !catalogDigest.equals(existing.getTemplateCatalogSha256())
                || reservations.isLivePreparing(existing) != 1) {
                throw new TenantLifecycleFenceException("企业创建预留不能安全重试");
            }
            TenantCreationRequestSnapshot.requireCurrentCommonSources(existing.getCommandSnapshotJson(), request);
            if (request.initializationMode() == InitializationMode.auto
                && TenantCreationRequestSnapshot.printPlan(existing.getCommandSnapshotJson()) == null) {
                throw new TenantLifecycleFenceException("原企业创建预留缺少打印模板来源，不能重新选择");
            }
            if (request.initializationMode() == InitializationMode.auto) {
                requireFrozenSubjectPlan(request, existing.getCommandSnapshotJson());
                requireFrozenAuxiliaryTypePreset(existing.getCommandSnapshotJson());
                requireFrozenReportPlan(existing.getCommandSnapshotJson(), request);
                requireFrozenPublishedPresets(existing.getCommandSnapshotJson(), request);
            }
            TenantWecomConfigurationSource.requireDeclared(tableGroupProvisioner,request.tenantCode(),catalogDigest);
            return new CreateReservation(existing, actor, null);
        }

        TenantWecomConfigurationSource.requireDeclared(tableGroupProvisioner,request.tenantCode(),catalogDigest);
        String commandSnapshot;
        if (request.initializationMode() == InitializationMode.auto) {
            var presetSelection = TenantInitializationPackages.publishedPresetSelection(request);
            var sources = captureInitializationSources(presetSelection, request.bookStartFiscalYear(), request.subjectPresetVersionCode());
            commandSnapshot = TenantCreationRequestSnapshot.freeze(request, sources.print(), request.bookStartMonth(), sources.subjects(),
                sources.auxiliary(), sources.reports(), sources.published());
        } else {
            commandSnapshot = TenantCreationRequestSnapshot.freeze(request);
        }
        commandSnapshot = TenantCreationRequestSnapshot.freezeCommonSources(commandSnapshot, request);
        if (sample != null) commandSnapshot = TenantCreationRequestSnapshot.freezeComponentSample(commandSnapshot, sample.digest());
        String operationId = UUID.randomUUID().toString();
        TenantCreationReservationRow created = new TenantCreationReservationRow();
        created.setTenantCode(request.tenantCode());
        created.setCreatedByUserId(actor.userId());
        created.setOperationId(operationId);
        created.setCapabilitySha256(TenantCreationDigests.capability(operationId, requestDigest));
        created.setRequestSha256(requestDigest);
        created.setCommandSnapshotJson(commandSnapshot);
        created.setTemplateCatalogSha256(catalogDigest);
        created.setExpiresAt(reservations.createExpiryFromDatabaseTime());
        if (reservations.insert(created) != 1 || created.getId() == null || created.getId() <= 0) {
            throw new TenantLifecycleFenceException("企业创建预留登记失败");
        }
        observedReservation.set(created);
        TenantCreationReservationRow stored = reservations.findForUpdate(operationId);
        verifyReservationActorAndCapability(stored, request, requestDigest, actor);
        if (!created.getId().equals(stored.getId()) || !catalogDigest.equals(stored.getTemplateCatalogSha256())
            || !TenantCreationRequestSnapshot.same(commandSnapshot, stored.getCommandSnapshotJson())
            || !"PREPARING".equals(stored.getState()) || reservations.isLivePreparing(stored) != 1) {
            throw new TenantLifecycleFenceException("企业创建预留读回核验失败");
        }
        observedReservation.set(stored);
        return new CreateReservation(stored, actor, null);
    }

    private void recheckReservation(TenantCreateRequest request, String requestDigest,
        TenantCreationReservationRow expected, PlatformIdentityAuthorizationReader.TenantCreationActor originalActor) {
        requireNoPrimaryTransactionOrResource();
        isolatedReadCommitted.execute(status -> {
            PlatformIdentityAuthorizationReader.TenantCreationActor currentActor =
                authorizationReader.requireCurrentTenantCreationActor(request.initializationMode() == InitializationMode.auto);
            requireSameActor(originalActor, currentActor);
            lifecycleFence.lockCodeForCreate(request.tenantCode());
            TenantCreationReservationRow current = reservations.findForUpdate(expected.getOperationId());
            verifyReservationActorAndCapability(current, request, requestDigest, currentActor);
            // DDL只使用准备阶段已校验并渲染的定义；同预留逐步复核目录本身，阶段结束再复核全部来源。
            tableGroupProvisioner.requireCurrentCatalogFile(expected.getTemplateCatalogSha256());
            if (!sameReservation(expected, current)
                || reservations.isLivePreparing(current) != 1
                || tenantDirectories.findDirectory(request.tenantCode()) != null) {
                throw new TenantLifecycleFenceException("企业建表前预留复核未通过");
            }
            TenantInitializationPackages.requireSelected(request);
            lifecycleFence.requireNoHistoricalIdentity(request.tenantCode());
            return null;
        });
        requireNoPrimaryTransactionOrResource();
    }

    private TenantCreateResponse createFinal(TenantCreateRequest request, String requestDigest,
        CreateReservation reservation, AtomicInteger finalStatus,
        AtomicReference<TenantCreationFailureClassification> finalFailure,
        PlatformCreationArchivePrefetcher.Prepared archivePrefetch,
        TenantAuditUpgradeCommand.ComponentSamplePreparation sample) {
        if (platformTenantBusinessAuditWriter == null) {
            throw new TenantLifecycleFenceException("平台企业业务审计写入器未配置");
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCompletion(int status) { finalStatus.set(status); }
        });
        lifecycleFence.lockCodeForCreate(request.tenantCode());
        Object qualificationResource = TransactionSynchronizationManager.getResource(primaryDataSource);
        if (!(qualificationResource instanceof org.springframework.jdbc.datasource.ConnectionHolder qualificationHolder)) {
            throw new TenantLifecycleFenceException("企业资格初始化缺少原主事务连接");
        }
        Connection qualificationConnection = qualificationHolder.getConnection();
        finalFailure.set(TenantCreationFailureClassification.FINAL_INITIALIZATION_FAILED);
        try (var original = qualificationContexts.requireCurrent();
             var publicWindow = qualifications.lock(qualificationConnection, original, List.of(
                 new com.fms.auth.IdentityQualificationState.LockRequest(
                     com.fms.auth.IdentityQualificationState.Domain.publicIdentity(),
                     com.fms.auth.IdentityQualificationState.Mode.WRITE)))) {
            // 公共锚先于平台资料锁；后续新企业域只能由同一创建能力追加。
        }
        PlatformIdentityAuthorizationReader.TenantCreationActor actor;
        try {
            actor = authorizationReader.requireCurrentTenantCreationActor(
                request.initializationMode() == InitializationMode.auto);
            requireSameActor(reservation.actor(), actor);
        } catch (RuntimeException unauthorized) {
            finalFailure.set(TenantCreationFailureClassification.AUTHORIZATION_REJECTED);
            throw unauthorized;
        }
        TenantCreationReservationRow row = reservations.findForUpdate(reservation.row().getOperationId());
        verifyReservationActorAndCapability(row, request, requestDigest, actor);
        if (!sameReservation(reservation.row(), row)
            || !reservation.row().getTemplateCatalogSha256().equals(tableGroupProvisioner.currentCatalogSha256())
            || reservations.isLivePreparing(row) != 1) {
            throw new TenantLifecycleFenceException("企业最终创建预留复核未通过");
        }
        TenantInitializationPackages.requireSelected(request);
        YearMonth frozenBusinessYearMonth = request.bookStartMonth();
        if (request.initializationMode() == InitializationMode.auto) {
            requireFrozenSubjectPlan(request, row.getCommandSnapshotJson());
            requireFrozenReportPlan(row.getCommandSnapshotJson(), request);
            requireFrozenPublishedPresets(row.getCommandSnapshotJson(), request);
        }
        lifecycleFence.requireNoHistoricalIdentity(request.tenantCode());
        if (tenantDirectories.findDirectory(request.tenantCode()) != null) {
            throw new BusinessException(1001, "企业编码已存在", HttpStatus.CONFLICT);
        }
        try {
            if (sample == null) tableGroupProvisioner.verifyEmptyTables(request.tenantCode(), row.getTemplateCatalogSha256());
            else {
                sample.requireDatabase(qualificationConnection);
                sample.requireDdlComplete(row);
                tableGroupProvisioner.verifyEmptyComponentSample(request.tenantCode(), row.getTemplateCatalogSha256(), sample);
            }
        } catch (RuntimeException invalidTables) {
            finalFailure.set(TenantCreationFailureClassification.TABLE_GROUP_FAILED);
            throw invalidTables;
        }

        long tenantId = lifecycleFence.createAndGetTenantId(request.tenantCode(), TenantStatus.enabled);
        if (tenantId <= 0) throw new TenantLifecycleFenceException("企业稳定身份生成失败");
        FreshCreationAuditDomain freshAuditDomain = new FreshCreationAuditDomain(
            request.tenantCode(), tenantId, row.getId(), row.getTemplateCatalogSha256(), primaryDataSource);
        LocalDateTime createdAt = mysqlDateTime(LocalDateTime.now(BUSINESS_ZONE));
        Map<String, Object> config = defaultConfig(request, createdAt);
        TenantDirectoryRow insertedDirectory = new TenantDirectoryRow();
        insertedDirectory.setId(tenantId);
        insertedDirectory.setTenantCode(request.tenantCode());
        insertedDirectory.setTenantName(request.tenantName());
        insertedDirectory.setShortName(request.shortName());
        insertedDirectory.setStatus(TenantStatus.enabled.name());
        insertedDirectory.setCreateTime(createdAt);
        insertedDirectory.setUpdateTime(createdAt);
        if (tenantDirectories.insertProvisioningDirectory(insertedDirectory) != 1) {
            throw new TenantLifecycleFenceException("公共企业目录写入失败");
        }
        TenantDirectoryRow directory = tenantDirectories.findDirectory(request.tenantCode());
        if (directory == null || !Objects.equals(tenantId, directory.getId())
            || !Objects.equals(insertedDirectory.getTenantCode(), directory.getTenantCode())
            || !Objects.equals(insertedDirectory.getTenantName(), directory.getTenantName())
            || !Objects.equals(insertedDirectory.getShortName(), directory.getShortName())
            || !Objects.equals(insertedDirectory.getStatus(), directory.getStatus())
            || !createdAt.equals(directory.getCreateTime()) || !createdAt.equals(directory.getUpdateTime())) {
            throw new TenantLifecycleFenceException("公共企业目录读回核验失败");
        }
        ProvisioningContext context = issueProvisioningContext(row, request, actor, directory, frozenBusinessYearMonth, freshAuditDomain, sample);
        finalFailure.set(TenantCreationFailureClassification.FINAL_INITIALIZATION_FAILED);
        TenantInitializationResult initialization;
        try {
            initialization = initializer.initialize(request, context);
            if (initialization == null) throw new TenantLifecycleFenceException("企业初始化未返回结果");
        } catch (RuntimeException failure) {
            finalFailure.set(TenantCreationFailureClassification.FINAL_INITIALIZATION_FAILED);
            throw failure;
        }
        try (var original = qualificationContexts.requireCurrent()) {
            qualifications.initializeFreshTenant(qualificationConnection, original, context, qualificationSessions);
        }
        TenantAdminCredential adminCredential;
        try {
            adminCredential = userProvisioner.provisionTenantAdmin(request, context);
            if (adminCredential == null || adminCredential.username() == null
                || !(request.tenantCode() + "_admin").equals(adminCredential.username())
                || adminCredential.initialPassword() == null || adminCredential.initialPassword().isBlank()
                || adminCredential.userId() == null || adminCredential.userId() <= 0) {
                throw new TenantLifecycleFenceException("企业管理员凭据生成失败");
            }
        } catch (RuntimeException failure) {
            finalFailure.set(TenantCreationFailureClassification.FINAL_INITIALIZATION_FAILED);
            throw failure;
        }

        Map<String, Object> privateInitialization = new LinkedHashMap<>();
        privateInitialization.put("result", initialization);
        privateInitialization.put("trustedCreation", Map.of(
            "initialAdminUserId", adminCredential.userId(),
            "tenantId", tenantId,
            "operationId", context.getOperationId()));
        Map<String, Object> packageSources = registerCreationComponentResults(
            context, request, row, adminCredential, initialization, privateInitialization);
        if (tenantConfigs.insertProvisioningConfiguration(context, request.accountingStandard().name(),
            request.carryForwardMethod().name(), json(config), json(privateInitialization)) != 1) {
            throw new TenantLifecycleFenceException("企业配置写入行数不符");
        }
        TenantConfigRow storedConfiguration = tenantConfigs.findConfiguration(directory);
        TenantRecord saved = storedConfiguration.toTenantRecord(directory);
        if (saved.accountingStandard() != request.accountingStandard() || saved.carryForwardMethod() != request.carryForwardMethod()
            || !config.equals(saved.config()) || !initialization.equals(saved.initialization())
            || !Objects.equals(adminCredential.userId(), storedConfiguration.trustedInitialAdministratorUserId())
            || !storedConfiguration.matchesCreationReceipt(tenantId, context.getOperationId(), false)
            || !storedConfiguration.matchesInitializationSources(packageSources)) {
            throw new TenantLifecycleFenceException("企业创建配置读回不一致");
        }
        schemaVersionInitializer.initialize(context);
        if (reservations.complete(row) != 1) {
            finalFailure.set(TenantCreationFailureClassification.RESERVATION_REJECTED);
            throw new TenantLifecycleFenceException("企业创建预留完成状态CAS失败");
        }
        context.confirmReservationCompletion(row);
        try {
            finalFailure.set(TenantCreationFailureClassification.FINAL_AUDIT_FAILED);
            var enterpriseAudit = creationAuditWriter.prepareSuccess(context, directory, actor,
                initialization.initialized(), adminCredential.userId());
            var platformAudit = platformTenantBusinessAuditWriter.prepareCreation(new PlatformCreationAuditIntent(
                context, directory, actor, initialization.initialized(),
                request.initializationMode() == InitializationMode.auto, adminCredential.userId(), enterpriseAudit), archivePrefetch);
            // 固定顺序：企业域按稳定ID，最后平台域；所有来源事实与编号先准备完成。
            creationAuditWriter.initializeIdentityGuard(context);
            context.lockPreparedReportAuditIdentities();
            enterpriseAudit.lockIdentity();
            platformAudit.lockIdentity();
            context.appendPreparedReportAudits();
            enterpriseAudit.append();
            platformAudit.append();
        } catch (RuntimeException failure) {
            finalFailure.set(TenantCreationFailureClassification.FINAL_AUDIT_FAILED);
            throw failure;
        }
        return TenantCreateResponse.of(saved.toResponse(), adminCredential.username(), adminCredential.initialPassword());
    }

    private record ExpectedCreationComponent(String sourceVersion, long objectCount) {
        private ExpectedCreationComponent {
            if (sourceVersion == null || sourceVersion.isBlank() || objectCount < 0) {
                throw new TenantLifecycleFenceException("企业初始化实际组件缺少来源或数量");
            }
        }
    }

    private Map<String, Object> registerCreationComponentResults(ProvisioningContext context, TenantCreateRequest request,
        TenantCreationReservationRow row, TenantAdminCredential adminCredential, TenantInitializationResult initialization,
        Map<String, Object> privateInitialization) {
        if (context.componentSample != null) {
            // 旧表组只登记共同项的真实写入和读回；组件表的安装记录由后续升级提交。
            if (initialization.initialized() || context.presetRoleCount == null || context.presetRoleCount <= 0
                || context.settlementMethodCount == null || context.settlementMethodCount <= 0) {
                throw new TenantLifecycleFenceException("合成企业共同项结果不完整");
            }
            return Map.of();
        }
        Map<String, Object> printResult = context.printInitializationAudit();
        Map<String, Object> packageSources = new LinkedHashMap<>();
        var expectedReceipts = new EnumMap<InitializationComponent, ExpectedCreationComponent>(InitializationComponent.class);
        LocalDateTime componentTime = mysqlDateTime(LocalDateTime.now(BUSINESS_ZONE));
        if (context.presetRoleCount == null || context.settlementMethodCount == null
            || tenantConfigs.insertAdministratorResult(context, adminCredential.userId(), adminCredential.username(),
                request.initialAdministratorRealName(), com.fms.auth.LoginIdentityKeys.CURRENT_VERSION,
                context.frozenCommonSources.administrator(), componentTime) != 1
            || tenantConfigs.insertCommonPresetResults(context, context.frozenCommonSources.roles(), context.presetRoleCount,
                context.frozenCommonSources.settlements(), context.settlementMethodCount, componentTime) != 2) {
            throw new TenantLifecycleFenceException("管理员、预置角色或结算方式实际结果未登记");
        }
        expectedReceipts.put(InitializationComponent.ADMIN_USER,
            new ExpectedCreationComponent(context.frozenCommonSources.administrator(), 1));
        expectedReceipts.put(InitializationComponent.PRESET_ROLES,
            new ExpectedCreationComponent(context.frozenCommonSources.roles(), context.presetRoleCount));
        expectedReceipts.put(InitializationComponent.SETTLEMENT_METHODS,
            new ExpectedCreationComponent(context.frozenCommonSources.settlements(), context.settlementMethodCount));
        if (request.initializationMode() == InitializationMode.skip
            && tenantConfigs.insertSkippedPackageResults(context) != 8) {
            throw new TenantLifecycleFenceException("跳过创建的方案组件结果登记不完整");
        }
        String printSourceVersion = (String) printResult.get("source_version");
        Long printCount = printResult.isEmpty() ? null : (long) context.printInitializationCopies.size();
        if (tenantConfigs.insertPrintInitializationResult(context, context.getOperationId(),
            printSourceVersion, printCount, printCount == null ? null : componentTime) != 1) {
            throw new TenantLifecycleFenceException("企业打印模板初始化结果未登记");
        }
        String subjectSourceVersion = null;
        Long subjectCount = null;
        String auxiliarySourceVersion = null;
        String periodSourceVersion = null;
        Long auxiliaryCount = null;
        if (request.initializationMode() == InitializationMode.auto) {
            var plan = context.getFrozenSubjectInitializationPlan();
            var copy = context.requireSubjectInitializationCopy();
            subjectSourceVersion = "ACCOUNTING_SUBJECTS:" + plan.sourceRevision();
            subjectCount = copy.subjectCount();
            var source = Map.of("source_version", subjectSourceVersion, "preset_version_code", plan.versionCode(),
                "year", plan.year(), "tenant_version_code", copy.versionCode());
            packageSources.put("ACCOUNTING_SUBJECTS", source);
            packageSources.put("SUBJECT_YEAR_VERSION", source);
            if (context.auxiliaryTypeCodes == null || context.preparedAccountingPeriod == null) {
                throw new TenantLifecycleFenceException("企业创建缺少辅助类型或会计期间实际结果");
            }
            var auxiliary = context.getFrozenAuxiliaryTypePreset();
            auxiliarySourceVersion = "AUXILIARY_TYPES:" + auxiliary.version();
            auxiliaryCount = (long) context.auxiliaryTypeCodes.size();
            packageSources.put("AUXILIARY_TYPES", Map.of("source_version", auxiliarySourceVersion,
                "preset_version", auxiliary.version(), "dim_codes", context.auxiliaryTypeCodes));
            periodSourceVersion = "ACCOUNTING_PERIODS:" + row.getRequestSha256();
            packageSources.put("ACCOUNTING_PERIODS", Map.of("source_version", periodSourceVersion,
                "book_start_period", context.getFrozenBusinessYearMonth().toString(),
                "period_id", context.preparedAccountingPeriod.id()));
            packageSources.put("PRINT_TEMPLATES", printResult);
            var reportPlan = context.getFrozenReportInitializationPlan();
            var reportCopies = context.reportInitializationCopies;
            String templateSource = "REPORT_TEMPLATES:" + reportPlan.sha256();
            String ruleSource = "REPORT_GENERATION_RULES:" + reportPlan.sha256();
            if (reportCopies == null || tenantConfigs.insertReportInitializationResults(context,
                templateSource, reportCopies.size(), ruleSource, reportCopies.size(), componentTime) != 2) {
                throw new TenantLifecycleFenceException("企业报表模板或生成规则初始化结果未登记");
            }
            var reportReferences = new java.util.ArrayList<Map<String, String>>(reportCopies.size());
            for (int index = 0; index < reportCopies.size(); index++) {
                var reportSource = reportPlan.sources().get(index);
                var reportCopy = reportCopies.get(index);
                reportReferences.add(Map.of("template_code", reportSource.templateCode(), "version_code", reportSource.versionCode(),
                    "content_sha256", reportSource.contentSha256(), "copy_configuration_sha256", reportSource.copyConfigurationSha256(),
                    "tenant_template_code", reportCopy.templateCode(), "tenant_version_code", reportCopy.versionCode()));
            }
            packageSources.put("REPORT_TEMPLATES", Map.of("source_version", templateSource,
                "source_versions", reportReferences));
            packageSources.put("REPORT_GENERATION_RULES", Map.of("source_version", ruleSource,
                "rule_template_codes", reportCopies.stream().map(ProvisionedReport::ruleTemplateCode).toList()));
            var published = context.requirePublishedPresets();
            if (context.voucherSummaryCopy == null || context.assetCategoryCopy == null) {
                throw new TenantLifecycleFenceException("企业创建缺少摘要库或资产分类的实际创建结果");
            }
            String assetSource = published.assetCategories().sourceVersion("ASSET_CATEGORIES");
            if (tenantConfigs.insertAssetInitializationResult(context, assetSource,
                context.assetCategoryCopy.categoryIds().size(), componentTime) != 1) {
                throw new TenantLifecycleFenceException("企业资产分类初始化结果未登记");
            }
            packageSources.put("VOUCHER_SUMMARY_PRESET", published.voucherSummary().result("VOUCHER_SUMMARY_PRESET",
                context.voucherSummaryCopy.summaryIds()));
            packageSources.put("ASSET_CATEGORIES", published.assetCategories().result("ASSET_CATEGORIES",
                context.assetCategoryCopy.categoryIds()));
            var businessTemplates = published.businessVoucherTemplates().stream()
                .map(template -> {
                    var actual = context.requireProvisionedVoucherTemplate(template.presetId());
                    return template.result("VOUCHER_MAPPING_PRESET", Map.of(
                        "template_id", actual.result().templateId(), "template_version_no", actual.result().templateVersionNo(),
                        "history_id", actual.historyId()));
                }).toList();
            String businessTemplateVersion = published.businessVoucherSourceVersion();
            packageSources.put("VOUCHER_MAPPING_PRESET", Map.of("source_version", businessTemplateVersion,
                "sources", businessTemplates));
            var rulesCode = InitializationComponent.VOUCHER_RULES;
            var templatesCode = InitializationComponent.BUSINESS_VOUCHER_TEMPLATES;
            var ruleCopies = context.requireAccountingRuleCopies();
            String ruleVersion = rulesCode.name() + ":"
                + TenantCreationPublishedPresets.digest(ruleCopies.stream().map(AccountingRuleProvisioner.Copy::origin).toList());
            if (tenantConfigs.insertAccountingRuleInitializationResults(context, ruleVersion, ruleCopies.size(),
                businessTemplateVersion, businessTemplates.size(), componentTime) != 2) {
                throw new TenantLifecycleFenceException("企业会计规则或业务凭证模板初始化结果未登记");
            }
            packageSources.put(rulesCode.name(), Map.of("source_version", ruleVersion, "sources", ruleCopies));
            packageSources.put(templatesCode.name(), Map.of("source_version", businessTemplateVersion));
            expectedReceipts.put(rulesCode, new ExpectedCreationComponent(ruleVersion, ruleCopies.size()));
            expectedReceipts.put(templatesCode, new ExpectedCreationComponent(businessTemplateVersion, businessTemplates.size()));
            var subjectCode = InitializationComponent.VOUCHER_SUBJECT_MAPPINGS;
            var auxiliaryCode = InitializationComponent.VOUCHER_AUXILIARY_MAPPINGS;
            var subjectMappings = context.accountingMappingInitialization(subjectCode, "SUBJECT");
            var auxiliaryMappings = context.accountingMappingInitialization(auxiliaryCode, "AUXILIARY");
            if (tenantConfigs.insertAccountingMappingInitializationResults(context,
                subjectMappings.sourceVersion(), subjectMappings.sources().size(),
                auxiliaryMappings.sourceVersion(), auxiliaryMappings.sources().size(), componentTime) != 2) {
                throw new TenantLifecycleFenceException("企业会计映射初始化结果未登记");
            }
            packageSources.put(subjectCode.name(), Map.of("source_version", subjectMappings.sourceVersion(),
                "sources", subjectMappings.sources()));
            packageSources.put(auxiliaryCode.name(), Map.of("source_version", auxiliaryMappings.sourceVersion(),
                "sources", auxiliaryMappings.sources()));
            expectedReceipts.put(subjectCode, new ExpectedCreationComponent(subjectMappings.sourceVersion(), subjectMappings.sources().size()));
            expectedReceipts.put(auxiliaryCode, new ExpectedCreationComponent(auxiliaryMappings.sourceVersion(), auxiliaryMappings.sources().size()));
            var carryForward = context.carryForwardInitialization();
            String carryForwardSource = published.carryForwardSourceVersion();
            int carryForwardCount = context.carryForwardRuleCopies.size();
            if (tenantConfigs.insertCarryForwardInitializationResult(context, carryForwardSource,
                carryForwardCount, componentTime) != 1) {
                throw new TenantLifecycleFenceException("结转规则初始化结果未登记");
            }
            packageSources.put("CARRY_FORWARD_RULES", carryForward);
            expectedReceipts.put(InitializationComponent.CARRY_FORWARD_RULES,
                new ExpectedCreationComponent(carryForwardSource, carryForwardCount));
            expectedReceipts.put(InitializationComponent.ACCOUNTING_SUBJECTS,
                new ExpectedCreationComponent(subjectSourceVersion, subjectCount));
            expectedReceipts.put(InitializationComponent.SUBJECT_YEAR_VERSION,
                new ExpectedCreationComponent(subjectSourceVersion, 1));
            expectedReceipts.put(InitializationComponent.AUXILIARY_TYPES,
                new ExpectedCreationComponent(auxiliarySourceVersion, auxiliaryCount));
            expectedReceipts.put(InitializationComponent.ACCOUNTING_PERIODS,
                new ExpectedCreationComponent(periodSourceVersion, 1));
            expectedReceipts.put(InitializationComponent.REPORT_TEMPLATES,
                new ExpectedCreationComponent(templateSource, reportCopies.size()));
            expectedReceipts.put(InitializationComponent.REPORT_GENERATION_RULES,
                new ExpectedCreationComponent(ruleSource, reportCopies.size()));
            expectedReceipts.put(InitializationComponent.ASSET_CATEGORIES,
                new ExpectedCreationComponent(assetSource, context.assetCategoryCopy.categoryIds().size()));
            if (printCount != null) {
                expectedReceipts.put(InitializationComponent.PRINT_TEMPLATES,
                    new ExpectedCreationComponent(printSourceVersion, printCount));
            }
        }
        if (tenantConfigs.insertSubjectInitializationResults(context, context.getOperationId(), subjectSourceVersion,
            subjectCount, subjectSourceVersion == null ? null : componentTime) != 2) {
            throw new TenantLifecycleFenceException("企业科目和年度版本初始化结果未登记");
        }
        if (tenantConfigs.insertAuxiliaryAndPeriodResults(context, context.getOperationId(), auxiliarySourceVersion,
            auxiliaryCount, periodSourceVersion, periodSourceVersion == null ? null : componentTime) != 2) {
            throw new TenantLifecycleFenceException("企业辅助类型和会计期间初始化结果未登记");
        }
        boolean automatic = request.initializationMode() == InitializationMode.auto;
        if (initialization.initialized() != automatic) {
            throw new TenantLifecycleFenceException("企业初始化结果与本次创建方式不一致");
        }
        requireCreationReceipts(context, adminCredential.userId(), automatic, expectedReceipts);
        if (automatic) {
            var published = context.requirePublishedPresets();
            var componentVersions = new TreeMap<String, String>();
            expectedReceipts.forEach((code, receipt) -> componentVersions.put(code.name(), receipt.sourceVersion()));
            componentVersions.put("VOUCHER_SUMMARY_PRESET", published.voucherSummary().sourceVersion("VOUCHER_SUMMARY_PRESET"));
            componentVersions.put("VOUCHER_MAPPING_PRESET", published.businessVoucherSourceVersion());
            var orderedVersions = componentVersions.entrySet().stream()
                .map(entry -> Map.of("component_code", entry.getKey(), "source_version", entry.getValue())).toList();
            packageSources.put("package_version", Map.of("package_id", request.initializationPackage(),
                "definition_version", published.definitionVersion(), "source_version", TenantCreationDigests.packageSource(
                    request.initializationPackage(), published.definitionVersion(), componentVersions),
                "component_versions", orderedVersions));
            privateInitialization.put("package_source", packageSources);
        }
        return packageSources;
    }

    private void requireCreationReceipts(ProvisioningContext context, long administratorId, boolean automatic,
        Map<InitializationComponent, ExpectedCreationComponent> expected) {
        var components = InitializationComponent.values();
        if (automatic && expected.size() != components.length) {
            throw new TenantLifecycleFenceException("自动初始化未取得全部组件的实际结果");
        }
        var parsed = new TenantQuerySourceReader().decodeInitializationRows(tenantConfigs.selectProvisionedInitializationRows(context));
        if (parsed.references().size() != components.length || parsed.administrator() == null
            || parsed.administrator().userId() != administratorId || !Boolean.valueOf(automatic).equals(parsed.initialized().value())) {
            throw new TenantLifecycleFenceException("企业初始化组件或管理员读回不一致");
        }
        String operationId = context.getOperationId();
        for (var code : components) {
            var reference = parsed.references().get(code);
            var actual = parsed.components().get(code);
            var component = expected.get(code);
            var expectedState = component == null ? InitializationState.NOT_STARTED : InitializationState.SUCCEEDED;
            String expectedSource = component == null ? null : component.sourceVersion();
            String expectedCount = component == null ? null : Long.toString(component.objectCount());
            if (reference == null || !operationId.equals(reference.operationId()) || reference.resultSeq() != 1
                || actual == null || actual.state() != expectedState || !Objects.equals(expectedSource, actual.sourceVersion())
                || !Objects.equals(expectedCount, actual.objectCount())) {
                throw new TenantLifecycleFenceException("企业初始化组件状态、来源或数量读回不一致");
            }
        }
    }

    private ProvisioningContext issueProvisioningContext(TenantCreationReservationRow reservation,
        TenantCreateRequest request, PlatformIdentityAuthorizationReader.TenantCreationActor actor,
        TenantDirectoryRow expectedDirectory, YearMonth frozenBusinessYearMonth, FreshCreationAuditDomain freshAuditDomain,
        TenantAuditUpgradeCommand.ComponentSamplePreparation sample) {
        requireActiveReadCommittedPrimaryTransaction();
        TenantCreationReservationRow currentReservation = reservations.findForUpdate(reservation.getOperationId());
        if (!sameReservation(reservation, currentReservation)
            || reservations.isLivePreparing(currentReservation) != 1
            || !Objects.equals(actor.userId(), currentReservation.getCreatedByUserId())) {
            throw new TenantLifecycleFenceException("企业创建能力预留复核失败");
        }
        TenantCreationRequestSnapshot.requireComponentSample(currentReservation.getCommandSnapshotJson(), sample == null ? null : sample.digest());
        TenantCreationRequestSnapshot.requireMatches(currentReservation.getCommandSnapshotJson(),
            currentReservation.getRequestSha256(), request);
        int fiscalYear = request.bookStartFiscalYear();
        var subjectPlan = request.initializationMode() == InitializationMode.auto
            ? requireFrozenSubjectPlan(request, currentReservation.getCommandSnapshotJson()) : null;
        var auxiliaryPreset = request.initializationMode() == InitializationMode.auto
            ? requireFrozenAuxiliaryTypePreset(currentReservation.getCommandSnapshotJson()) : null;
        var reportPlan = request.initializationMode() == InitializationMode.auto
            ? requireFrozenReportPlan(currentReservation.getCommandSnapshotJson(), request) : null;
        var publishedPresets = request.initializationMode() == InitializationMode.auto
            ? lockFrozenPublishedPresets(currentReservation.getCommandSnapshotJson(), request, subjectPlan, auxiliaryPreset) : null;
        TenantDirectoryRow directory = tenantDirectories.findDirectory(request.tenantCode());
        if (directory == null || !Objects.equals(expectedDirectory.getId(), directory.getId())
            || !Objects.equals(expectedDirectory.getTenantName(), directory.getTenantName())
            || !Objects.equals(expectedDirectory.getCreateTime(), directory.getCreateTime())
            || !TenantStatus.enabled.name().equals(directory.getStatus())) {
            throw new TenantLifecycleFenceException("企业创建能力目录复核失败");
        }
        TenantLifecycleFenceState state = lifecycleFence.lockForUpdate(request.tenantCode());
        if (state == null || !request.tenantCode().equals(state.tenantCode())
            || state.status() != TenantStatus.enabled || state.tenantId() != directory.getId()
            || !TenantLifecycleFenceRepository.keyFor(request.tenantCode()).equals(state.fenceKey())
            || !Objects.equals(directory.getId(), directory.getFenceId())
            || !Objects.equals(directory.getId(), directory.getRegistryId())) {
            throw new TenantLifecycleFenceException("企业创建能力生命周期复核失败");
        }
        ConnectionHolder holder = (ConnectionHolder) TransactionSynchronizationManager.getResource(primaryDataSource);
        try {
            Connection connection = holder.getConnection();
            if (connection.getAutoCommit() || connection.isClosed()
                || connection.getTransactionIsolation() != Connection.TRANSACTION_READ_COMMITTED
                || DataSourceUtils.getConnection(primaryDataSource) != connection) {
                throw new TenantLifecycleFenceException("企业创建能力连接复核失败");
            }
            ProvisioningContext context = new ProvisioningContext(request.tenantCode(), directory.getId(),
                reservation.getId(), reservation.getOperationId(), actor.userId(), frozenBusinessYearMonth, fiscalYear,
                reservation.getTemplateCatalogSha256(), primaryDataSource, connection, tableGroupProvisioner,
                freshAuditDomain, TenantCreationRequestSnapshot.printPlan(currentReservation.getCommandSnapshotJson()),
                subjectPlan == null ? null : subjectPlan.versionCode(), subjectPlan, auxiliaryPreset, reportPlan,
                publishedPresets == null ? null : publishedPresets.snapshot(),
                TenantCreationRequestSnapshot.requireCurrentCommonSources(currentReservation.getCommandSnapshotJson(), request));
            context.componentSample = sample;
            context.bindToCurrentTransaction();
            context.bindCreationAuditDirectory(directory);
            if (publishedPresets != null) {
                // 写端持用同一连接刚锁定的正文，不能按模板编码另取当前默认版。
                context.lockedCarryForwardSources = publishedPresets.carryForward();
                context.lockedBusinessVoucherTemplates = publishedPresets.businessVoucherTemplates();
                context.lockedAccountingRules = publishedPresets.accountingRules();
            }
            return context;
        } catch (SQLException invalid) {
            throw new TenantLifecycleFenceException("企业创建能力连接复核失败");
        }
    }

    private static SubjectInitializationPlan requireFrozenSubjectPlan(TenantCreateRequest request, String snapshot) {
        var source = TenantCreationRequestSnapshot.subjectPlan(snapshot);
        if (source == null || source.year() != request.bookStartFiscalYear()
            || !request.bookStartMonth().equals(TenantCreationRequestSnapshot.subjectBusinessMonth(snapshot))
            || !AccountingSubjectService.initializationPresetCode(request.accountingStandard(), source.year(),
                request.subjectPresetVersionCode()).equals(source.versionCode())) {
            throw new TenantLifecycleFenceException("企业创建能力科目预置来源与原预留不一致");
        }
        return source;
    }

    private AuxiliaryPresetVersionService.Version requireFrozenAuxiliaryTypePreset(String snapshot) {
        var frozen = TenantCreationRequestSnapshot.auxiliaryPreset(snapshot);
        if (frozen == null) throw new TenantLifecycleFenceException("原企业创建预留缺少辅助类型来源，不能重新选择");
        var stored = auxiliaryTypePresets.getObject().readFrozenVersion(frozen.version());
        if (!frozen.equals(stored)) {
            throw new TenantLifecycleFenceException("企业辅助类型来源与原预留不一致");
        }
        return stored;
    }

    private static ReportInitializationPlan requireFrozenReportPlan(String snapshot, TenantCreateRequest request) {
        var frozen = TenantCreationRequestSnapshot.reportPlan(snapshot);
        if (frozen == null || !frozen.sources().stream().map(ReportInitializationPlan.Source::templateCode).toList()
            .equals(TenantInitializationPackages.publishedPresetSelection(request).reportPresets())) {
            throw new TenantLifecycleFenceException("原企业创建预留的报表预置来源缺失或已变化");
        }
        return frozen;
    }

    private record FrozenInitializationSources(SubjectInitializationPlan subjects, PrintInitializationPlan print,
        AuxiliaryPresetVersionService.Version auxiliary, ReportInitializationPlan reports, TenantCreationPublishedPresets published) { }

    private FrozenInitializationSources captureInitializationSources(TenantInitializationPackages.PublishedPresetSelection selection,
        int fiscalYear, String assertedSubjectPreset) {
        var standard = selection.accountingStandard();
        var subjects = subjectTemplates.getObject().captureInitializationPlan(fiscalYear,
            AccountingSubjectService.initializationPresetCode(standard, fiscalYear, assertedSubjectPreset));
        var print = printTemplates.getObject().captureInitializationPlan();
        var auxiliary = auxiliaryTypePresets.getObject().currentForInitialization();
        if (subjects == null || print == null || auxiliary == null) {
            throw new TenantLifecycleFenceException("企业创建未取得完整的科目、辅助类型或打印模板来源");
        }
        var published = capturePublishedPresets(selection, subjects, auxiliary);
        var reports = reportTemplates.getObject().captureInitializationPlan(standard, selection.reportPresets());
        return new FrozenInitializationSources(subjects, print, auxiliary, reports, published);
    }

    private TenantCreationPublishedPresets capturePublishedPresets(TenantInitializationPackages.PublishedPresetSelection selection,
        SubjectInitializationPlan subjects, AuxiliaryPresetVersionService.Version auxiliary) {
        var members = selection.requireAccountingMembers();
        var summaries = voucherSummaryPresets.getObject().currentForAdoption(selection.voucherSummaryPreset());
        var categories = assetCategoryPresets.getObject().currentForAdoption(selection.assetCategoryPreset());
        var source = carryForwardPresets.getObject();
        var rules = selection.carryForwardPresets().stream().map(source::currentForAdoption).toList();
        rules.forEach(rule -> rule.ruleSource().requireCreationCatalogs(selection.accountingStandard(), subjects, auxiliary));
        var templates = businessVoucherPresets.getObject();
        var display = selection.businessVoucherPresets().stream().map(member -> {
            var template = templates.currentForAdoption(member.code());
            member.requireSource(template);
            return template;
        }).toList();
        var accounting = accountingRulePresets.getObject();
        var accountingRules = members.stream()
            .map(member -> accounting.lockCurrentForInitialization(member, selection.accountingStandard(), subjects, auxiliary)).toList();
        return TenantCreationPublishedPresets.from(selection, summaries, categories, rules, display, accountingRules);
    }

    private static TenantCreationPublishedPresets requireFrozenPublishedPresets(String snapshot, TenantCreateRequest request) {
        var frozen = TenantCreationRequestSnapshot.publishedPresets(snapshot);
        if (frozen == null || !frozen.matchesSelection(TenantInitializationPackages.publishedPresetSelection(request))) {
            throw new TenantLifecycleFenceException("原创建预留的正式方案组件来源缺失或已变化");
        }
        if (frozen.carryForward().stream().anyMatch(rule -> rule.carryForwardDependencies() == null
            || rule.carryForwardDependencies().trialProofSha256() == null)) {
            // 旧预留只记录08正文，缺少07当时版本证据，无法用今天的发布结果补作原请求。
            throw new TenantLifecycleFenceException("原创建预留缺少07规则、映射、凭证模板或发布试算的冻结来源");
        }
        return frozen;
    }

    private record LockedCreationPresets(TenantCreationPublishedPresets snapshot,
        List<CarryForwardPresetService.AdoptionSource> carryForward, List<FormalVoucherPresetService.Preset> businessVoucherTemplates,
        List<AccountingRulePresetSources.InitializationSource> accountingRules) {}

    private LockedCreationPresets lockFrozenPublishedPresets(String snapshot, TenantCreateRequest request,
        SubjectInitializationPlan subjects, AuxiliaryPresetVersionService.Version auxiliary) {
        var frozen = requireFrozenPublishedPresets(snapshot, request);
        var selection = TenantInitializationPackages.publishedPresetSelection(request);
        var summary = frozen.voucherSummary();
        var asset = frozen.assetCategories();
        var summaries = voucherSummaryPresets.getObject().lockForAdoption(summary.presetKey(), summary.versionNumber(),
            summary.revisionNumber());
        var categories = assetCategoryPresets.getObject().lockForAdoption(asset.presetKey(), asset.versionNumber(),
            asset.revisionNumber());
        var source = carryForwardPresets.getObject();
        // 最终事务锁定08和对应07来源，规则、映射或模板任何一项漂移都不能用新默认值补齐原预留。
        var rules = frozen.carryForward().stream().map(rule -> source.lockAdoptionSource(rule.presetKey(), rule.versionNumber(),
            rule.revisionNumber())).toList();
        rules.forEach(rule -> rule.ruleSource().requireCreationCatalogs(selection.accountingStandard(), subjects, auxiliary));
        var templates = businessVoucherPresets.getObject();
        var display = new java.util.ArrayList<FormalVoucherPresetService.Preset>();
        for (int i = 0; i < frozen.businessVoucherTemplates().size(); i++) {
            var original = frozen.businessVoucherTemplates().get(i);
            var template = templates.lockSelectable(original.presetKey(), original.versionNumber(), original.revisionNumber());
            selection.businessVoucherPresets().get(i).requireSource(template);
            display.add(template);
        }
        var members = selection.requireAccountingMembers();
        var accounting = accountingRulePresets.getObject();
        var accountingRules = new java.util.ArrayList<AccountingRulePresetSources.InitializationSource>();
        for (int i = 0; i < members.size(); i++) {
            var original = frozen.accountingRules().get(i).rule();
            accountingRules.add(accounting.lockExactForInitialization(members.get(i), selection.accountingStandard(),
                subjects, auxiliary, Long.parseLong(original.presetId()), Long.parseLong(original.versionNo())));
        }
        if (!frozen.equals(TenantCreationPublishedPresets.from(selection, summaries, categories, rules, display, accountingRules))) {
            throw new TenantLifecycleFenceException("已发布预置正文与原创建预留不一致");
        }
        return new LockedCreationPresets(frozen, rules, List.copyOf(display), List.copyOf(accountingRules));
    }

    private void verifyReservationActorAndCapability(TenantCreationReservationRow row,
        TenantCreateRequest request, String requestDigest,
        PlatformIdentityAuthorizationReader.TenantCreationActor actor) {
        if (row == null || row.getId() == null || row.getId() <= 0
            || !request.tenantCode().equals(row.getTenantCode())
            || !Objects.equals(actor.userId(), row.getCreatedByUserId())
            || !requestDigest.equals(row.getRequestSha256())
            || !TenantCreationDigests.capability(row.getOperationId(), requestDigest).equals(row.getCapabilitySha256())) {
            throw new TenantLifecycleFenceException("企业创建预留与当前授权请求不一致");
        }
        TenantCreationRequestSnapshot.requireMatches(row.getCommandSnapshotJson(), row.getRequestSha256(), request);
    }

    private static boolean sameReservation(TenantCreationReservationRow expected, TenantCreationReservationRow actual) {
        return expected != null && actual != null && Objects.equals(expected.getId(), actual.getId())
            && Objects.equals(expected.getTenantCode(), actual.getTenantCode())
            && Objects.equals(expected.getCreatedByUserId(), actual.getCreatedByUserId())
            && Objects.equals(expected.getOperationId(), actual.getOperationId())
            && Objects.equals(expected.getCapabilitySha256(), actual.getCapabilitySha256())
            && Objects.equals(expected.getRequestSha256(), actual.getRequestSha256())
            && TenantCreationRequestSnapshot.same(expected.getCommandSnapshotJson(), actual.getCommandSnapshotJson())
            && Objects.equals(expected.getTemplateCatalogSha256(), actual.getTemplateCatalogSha256());
    }

    private static void requireSameActor(PlatformIdentityAuthorizationReader.TenantCreationActor expected,
        PlatformIdentityAuthorizationReader.TenantCreationActor actual) {
        if (expected == null || actual == null || !Objects.equals(expected.userId(), actual.userId())
            || !Objects.equals(expected.username(), actual.username())) {
            throw new TenantLifecycleFenceException("企业创建操作者在重核时发生变化");
        }
    }

    private TenantRecord loadTenantRecord(String tenantCode) {
        TenantCodeValidator.requireValid(tenantCode);
        TenantDirectoryRow directory = tenantDirectories.findDirectory(tenantCode);
        return directory == null ? null : tenantConfigs.findConfiguration(directory).toTenantRecord(directory);
    }

    private TenantDirectoryRow saveTenantDirectory(TenantRecord record, TenantDirectoryRow current,
            TenantDirectoryMapper directoryMapper) {
        if (current == null) throw new BusinessException(1002, "企业不存在", HttpStatus.NOT_FOUND);
        if (!record.tenantCode().equals(current.getTenantCode())) {
            throw new TenantLifecycleFenceException("企业目录更新目标不一致");
        }
        TenantDirectoryRow updated = new TenantDirectoryRow();
        updated.setId(current.getId());
        updated.setTenantCode(record.tenantCode());
        updated.setTenantName(record.tenantName());
        updated.setShortName(record.shortName());
        updated.setStatus(record.status().name());
        updated.setCreateTime(record.createTime());
        updated.setUpdateTime(record.updateTime());
        if (directoryMapper.updateProvisioningDirectory(updated) != 1) {
            throw new TenantLifecycleFenceException("公共企业目录更新行数不符");
        }
        TenantDirectoryRow readback = directoryMapper.findDirectory(record.tenantCode());
        if (readback == null || !Objects.equals(updated.getId(), readback.getId())
            || !Objects.equals(updated.getTenantCode(), readback.getTenantCode())
            || !Objects.equals(updated.getTenantName(), readback.getTenantName())
            || !Objects.equals(updated.getShortName(), readback.getShortName())
            || !Objects.equals(updated.getStatus(), readback.getStatus())
            || !Objects.equals(mysqlDateTime(updated.getCreateTime()), readback.getCreateTime())
            || !Objects.equals(mysqlDateTime(updated.getUpdateTime()), readback.getUpdateTime())) {
            throw new TenantLifecycleFenceException("公共企业目录更新读回不一致");
        }
        return readback;
    }

    private static LocalDateTime mysqlDateTime(LocalDateTime value) {
        return value.withNano((value.getNano() / 1_000) * 1_000);
    }

    private void requireProvisioningInfrastructure() {
        if (isolatedReadCommitted == null || primaryDataSource == null || reservations == null
            || tenantDirectories == null || tenantConfigs == null || tableGroupProvisioner == null
            || authorizationReader == null || creationAuditWriter == null || failureAuditWriter == null
            || schemaVersionInitializer == null) {
            throw new TenantLifecycleFenceException("企业独立表组创建依赖未装配");
        }
    }

    private void requireNoPrimaryTransactionOrResource() {
        if (TransactionSynchronizationManager.isActualTransactionActive()
            || TransactionSynchronizationManager.isSynchronizationActive()
            || TransactionSynchronizationManager.hasResource(primaryDataSource)) {
            throw new TenantLifecycleFenceException("企业创建不得嵌入调用方事务或主连接");
        }
    }

    private void requireActiveReadCommittedPrimaryTransaction() {
        Object resource = TransactionSynchronizationManager.getResource(primaryDataSource);
        if (!TransactionSynchronizationManager.isActualTransactionActive()
            || !TransactionSynchronizationManager.isSynchronizationActive()
            || TransactionSynchronizationManager.isCurrentTransactionReadOnly()
            || !Objects.equals(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel(),
                Connection.TRANSACTION_READ_COMMITTED)
            || !(resource instanceof ConnectionHolder holder)) {
            throw new TenantLifecycleFenceException("企业创建能力未绑定可写READ_COMMITTED主事务");
        }
        Connection connection;
        try {
            connection = holder.getConnection();
        } catch (IllegalStateException missing) {
            throw new TenantLifecycleFenceException("企业创建能力主连接核验失败", missing);
        }
        try {
            if (connection.getAutoCommit() || connection.isClosed()
                || connection.getTransactionIsolation() != Connection.TRANSACTION_READ_COMMITTED) {
                throw new TenantLifecycleFenceException("企业创建能力主连接无效");
            }
        } catch (SQLException invalid) {
            throw new TenantLifecycleFenceException("企业创建能力主连接核验失败");
        }
    }

    private static String json(Object value) {
        try { return JSON.writeValueAsString(value); }
        catch (JsonProcessingException invalid) { throw new TenantLifecycleFenceException("企业配置JSON生成失败"); }
    }

    private void appendFailure(TenantCreationFailureIntent intent) {
        failureAuditWriter.append(intent);
    }

    private RuntimeException safeCreateFailure(RuntimeException failure) {
        if (failure instanceof BusinessException || failure instanceof TenantLifecycleFenceException) return failure;
        return new TenantLifecycleFenceException("企业创建失败");
    }

    private record CreateReservation(TenantCreationReservationRow row,
        PlatformIdentityAuthorizationReader.TenantCreationActor actor, TenantRecord completedRecord) { }

    public List<TenantResponse> list() {
        return tenantDirectories.findAllDirectories().stream()
            .map(directory -> tenantConfigs.findConfiguration(directory).toTenantRecord(directory).toResponse())
            .toList();
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public TenantAdminPasswordResetResponse resetAdminPassword(String tenantCode) {
        if (userService == null) throw new IllegalStateException("初始管理员固定重置路径未配置");
        return userService.resetInitialTenantAdminPassword(tenantCode);
    }

    public TenantDirectoryInfo directoryInfo(String tenantCode) {
        TenantDirectoryRow directory = tenantDirectories.findDirectory(tenantCode);
        if (directory == null) throw new BusinessException(1002, "企业不存在", HttpStatus.NOT_FOUND);
        return new TenantDirectoryInfo(directory.getTenantCode(), directory.getTenantName(),
            TenantStatus.valueOf(directory.getStatus()));
    }

    public TenantResponse detail(String tenantCode) {
        return findRecord(tenantCode).toResponse();
    }

    public Object systemParameterOrDefault(String tenantCode, String parameterCode, Object defaultValue) {
        Object raw = findRecord(tenantCode).config().get("systemParameters");
        return raw instanceof Map<?, ?> parameters
            ? parameters.containsKey(parameterCode) ? parameters.get(parameterCode) : defaultValue : defaultValue;
    }

    public TenantResponse updateStatus(String tenantCode, TenantStatus status) {
        if (status == null) {
            throw new TenantLifecycleFenceException("租户生命周期状态缺失");
        }
        if (qualificationContexts == null || qualificationFinalTransaction == null || qualifications == null
            || qualificationSessions == null || qualificationWriteLock == null
            || platformTenantBusinessAuditWriter == null || authorizationReader == null || tableGroupProvisioner == null
            || lifecycleFence.lockDataSource() != primaryDataSource) {
            throw new TenantLifecycleFenceException("企业资格状态写入能力未配置");
        }
        return qualificationContexts.execute(qualificationFinalTransaction,
            ignored -> updateStatusInQualificationTransaction(tenantCode, status));
    }

    private TenantResponse updateStatusInQualificationTransaction(String tenantCode, TenantStatus status) {
        qualificationWriteLock.requireExclusiveLifecycleAvailable(tenantCode);
        TenantLifecycleFenceState freshState = lifecycleFence.lockForUpdate(tenantCode);
        if (freshState == null
            || !tenantCode.equals(freshState.tenantCode())
            || freshState.status() == null || freshState.tenantId() <= 0) {
            throw new TenantLifecycleFenceException("租户状态与生命周期锁锚点不一致");
        }
        qualificationWriteLock.lockExclusiveLifecycle(tenantCode);
        try (var original = qualificationContexts.requireCurrent()) {
            Connection connection = qualificationSessions.getConnection();
            original.assertBound(connection);
            if (freshState.status() == status) {
                return persistTenantStatus(tenantCode, status, freshState, null, original, connection);
            }
            var domain = com.fms.auth.IdentityQualificationState.Domain.tenant(freshState.tenantId());
            try (var window = qualifications.lock(connection, original, List.of(
                    new com.fms.auth.IdentityQualificationState.LockRequest(
                        domain, com.fms.auth.IdentityQualificationState.Mode.WRITE)))) {
                return persistTenantStatus(tenantCode, status, freshState, window, original, connection);
            }
        }
    }

    private TenantResponse persistTenantStatus(String tenantCode, TenantStatus status,
            TenantLifecycleFenceState freshState, com.fms.auth.IdentityQualificationState.Window window,
            com.fms.auth.PrimaryTransactionContexts.CurrentTransaction original, Connection connection) {
        original.assertBound(connection);
        var directories = qualificationSessions.getMapper(TenantDirectoryMapper.class);
        TenantDirectoryRow currentDirectory = directories.findDirectory(tenantCode);
        if (currentDirectory == null) throw new BusinessException(1002, "企业不存在", HttpStatus.NOT_FOUND);
        TenantRecord current = qualificationSessions.getMapper(TenantConfigMapper.class)
            .findConfiguration(currentDirectory).toTenantRecord(currentDirectory);
        if (current.status() != freshState.status() || !Long.valueOf(freshState.tenantId()).equals(currentDirectory.getId())) {
            throw new TenantLifecycleFenceException("租户状态与生命周期锁锚点不一致");
        }
        if (current.status() == status) {
            authorizationReader.requireCurrentTenantStatusActor();
            return current.toResponse();
        }
        if (window == null) throw new TenantLifecycleFenceException("企业启停缺少资格写入锁");
        var action = PlatformTenantBusinessAuditWriter.ChangeAction.STATUS;
        var audit = platformTenantBusinessAuditWriter.beginChange(connection, action);
        TenantRecord updated = new TenantRecord(
            current.tenantCode(),
            current.tenantName(),
            current.shortName(),
            current.accountingStandard(),
            current.carryForwardMethod(),
            status,
            current.config(),
            current.initialization(),
            current.createTime(),
            LocalDateTime.now()
        );
        lifecycleFence.updateStatusWhileLocked(updated.tenantCode(), updated.status());
        TenantDirectoryRow persistedDirectory = saveTenantDirectory(updated, currentDirectory, directories);
        TenantLifecycleFenceState written = lifecycleFence.lockForUpdate(tenantCode);
        if (written == null || written.tenantId() != freshState.tenantId() || written.status() != status
            || !Objects.equals(freshState.fenceKey(), written.fenceKey())
            || !tenantCode.equals(written.tenantCode()) || qualificationSessions.getConnection() != connection) {
            throw new TenantLifecycleFenceException("租户状态写入读回不一致");
        }
        original.assertBound(connection);
        String changeKey = window.recordTenantCommonChange(freshState.tenantId());
        var before = tenantChangeTarget(written).put("status", freshState.status().name());
        var after = tenantChangeTarget(written).put("status", written.status().name());
        audit.append(new ChangeAuditIntent(original, connection, written, persistedDirectory, tableGroupProvisioner,
            action, status == TenantStatus.enabled ? "启用企业" : "停用企业", before, after,
            new AuditEventIdentity("tenant.status-qualification-change.v1", changeKey, null)));
        return updated.toResponse();
    }

    private static com.fasterxml.jackson.databind.node.ObjectNode tenantChangeTarget(TenantLifecycleFenceState target) {
        return JSON.createObjectNode().put("tenantId", Long.toString(target.tenantId())).put("tenantCode", target.tenantCode());
    }

    static final class ChangeAuditIntent {
        private final com.fms.auth.PrimaryTransactionContexts.CurrentTransaction original;
        private final Connection connection;
        private final TenantLifecycleFenceState target;
        private final PlatformTenantBusinessAuditWriter.ChangeAction action;
        private final String summary, before, after;
        private final String tenantName, auditEventTable, auditGuardTable, auditArchiveIndexTable;
        private final AuditEventIdentity sourceIdentity;
        private final String occurredAtIso = java.time.Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS).toString();

        private ChangeAuditIntent(com.fms.auth.PrimaryTransactionContexts.CurrentTransaction original, Connection connection,
            TenantLifecycleFenceState target, TenantDirectoryRow directory, TenantTableGroupProvisioner provisioner,
            PlatformTenantBusinessAuditWriter.ChangeAction action, String summary,
            com.fasterxml.jackson.databind.node.ObjectNode before, com.fasterxml.jackson.databind.node.ObjectNode after,
            AuditEventIdentity sourceIdentity) {
            this.original = original;
            this.connection = connection;
            this.target = target;
            this.action = Objects.requireNonNull(action);
            this.summary = summary;
            this.before = before.toString();
            this.after = after.toString();
            this.sourceIdentity = sourceIdentity;
            requireCurrent();
            if (!Long.valueOf(target.tenantId()).equals(directory.getId()) || !target.tenantCode().equals(directory.getTenantCode())
                || !target.status().name().equals(directory.getStatus()) || directory.getTenantName() == null
                || directory.getTenantName().isBlank()) {
                throw new TenantLifecycleFenceException("企业变更审计读回目标不一致");
            }
            tenantName = directory.getTenantName();
            String digest = provisioner.currentCatalogSha256();
            var tables = provisioner.fixedEnterpriseTables(target.tenantCode(), digest);
            auditEventTable = requireAuditTable(tables, "audit_event", digest);
            auditGuardTable = requireAuditTable(tables, "audit_identity_guard", digest);
            auditArchiveIndexTable = sourceIdentity == null ? null : requireAuditTable(tables, "audit_archive_index", digest);
        }

        private String requireAuditTable(List<TenantTableGroupProvisioner.FixedEnterpriseTableDescriptor> tables,
            String logicalName, String digest) {
            var matches = tables.stream().filter(table -> logicalName.equals(table.logicalName())).toList();
            String expected = target.tenantCode().toLowerCase(java.util.Locale.ROOT) + "_" + logicalName;
            if (matches.size() != 1 || !expected.equals(matches.getFirst().physicalName())
                || !digest.equals(matches.getFirst().catalogSha256())) {
                throw new TenantLifecycleFenceException("企业变更审计固定表声明无效");
            }
            return expected;
        }

        void requireCurrent() {
            original.assertBound(connection);
            if (target.tenantId() <= 0 || target.status() == null || target.fenceKey() == null || target.fenceKey().isBlank()
                || before.equals(after) || action == PlatformTenantBusinessAuditWriter.ChangeAction.STATUS && sourceIdentity == null) {
                throw new TenantLifecycleFenceException("企业变更审计来源无效");
            }
        }

        Connection connection() { return connection; }
        long tenantId() { return target.tenantId(); }
        String tenantCode() { return target.tenantCode(); }
        String tenantName() { return tenantName; }
        PlatformTenantBusinessAuditWriter.ChangeAction action() { return action; }
        String summary() { return summary; }
        String before() { return before; }
        String after() { return after; }
        String auditEventTable() { return auditEventTable; }
        String auditGuardTable() { return auditGuardTable; }
        String auditArchiveIndexTable() { return auditArchiveIndexTable; }
        AuditEventIdentity sourceIdentity() { return sourceIdentity; }
        String occurredAtIso() { return occurredAtIso; }
    }

    public TenantResponse update(String tenantCode, TenantUpdateRequest request) {
        return writeTenantSettings(tenantCode, locked -> persistTenantEdit(request, locked));
    }

    public TenantResponse updateConfig(String tenantCode, TenantConfigRequest request) {
        return writeTenantSettings(tenantCode, locked -> persistTenantConfig(request, locked));
    }

    private record LockedTenantSettings(TenantLifecycleFenceState target,
        com.fms.auth.PrimaryTransactionContexts.CurrentTransaction original, Connection connection,
        TenantDirectoryMapper directories, TenantConfigMapper configs, TenantDirectoryRow directory, String lockedConfigJson,
        TenantRecord current) {}

    public static final class CapacityEditTarget {
        private final LockedTenantSettings locked;

        private CapacityEditTarget(LockedTenantSettings locked) {
            this.locked = locked;
        }

        public static CapacityEditTarget require(CapacityEditTarget target) {
            if (target == null) throw new TenantLifecycleFenceException("企业容量核验目标缺失");
            LockedTenantSettings locked = target.locked;
            locked.original().assertBound(locked.connection());
            TenantDirectoryRow directory = requireActiveChangeDirectory(locked.target(), locked.directory());
            TenantCodeValidator.requireValid(directory.getTenantCode());
            return target;
        }

        public long getTenantId() {
            return require(this).locked.target().tenantId();
        }

        public String getUserTable() {
            return require(this).locked.target().tenantCode().toLowerCase(java.util.Locale.ROOT) + "_user";
        }
    }

    private TenantResponse writeTenantSettings(String tenantCode,
            java.util.function.Function<LockedTenantSettings, TenantResponse> write) {
        if (qualificationContexts == null || qualificationFinalTransaction == null || qualificationSessions == null
            || platformTenantBusinessAuditWriter == null || authorizationReader == null || tableGroupProvisioner == null
            || lifecycleFence.lockDataSource() != primaryDataSource) {
            throw new TenantLifecycleFenceException("企业配置变更审计能力未配置");
        }
        return qualificationContexts.execute(qualificationFinalTransaction, ignored -> {
            TenantLifecycleFenceState target = lifecycleWriteGuard.lockForExclusiveEnabledTenant(tenantCode);
            try (var original = qualificationContexts.requireCurrent()) {
                Connection connection = qualificationSessions.getConnection();
                original.assertBound(connection);
                var directories = qualificationSessions.getMapper(TenantDirectoryMapper.class);
                var configs = qualificationSessions.getMapper(TenantConfigMapper.class);
                TenantDirectoryRow directory = requireActiveChangeDirectory(target, directories.findDirectory(tenantCode));
                TenantConfigRow lockedConfig = configs.findConfigurationForUpdate(directory);
                directory = requireActiveChangeDirectory(target, directories.findDirectory(tenantCode));
                return write.apply(new LockedTenantSettings(target, original, connection, directories, configs, directory,
                    lockedConfig.getConfigJson(), lockedConfig.toTenantRecord(directory)));
            }
        });
    }

    private TenantResponse persistTenantEdit(TenantUpdateRequest request, LockedTenantSettings locked) {
        authorizationReader.requireCurrentTenantEditActor();
        TenantConfigurationRevision.requireExpected(locked.lockedConfigJson(), request.expectedConfigRevision());
        TenantRecord current = locked.current();
        String requestedCapacity = request.maxUserCount();
        if (requestedCapacity == null || !requestedCapacity.matches("0|[1-9][0-9]*")) {
            throw new BusinessException(4001, "最大用户数须为非负整数，0表示不限", HttpStatus.BAD_REQUEST);
        }
        var requestedRemark = request.remark();
        if (requestedRemark != null && !requestedRemark.isNull() && !requestedRemark.isTextual()) {
            throw new BusinessException(4001, "企业备注必须使用字符串或显式空值", HttpStatus.BAD_REQUEST);
        }
        String remark = requestedRemark == null ? "" : requestedRemark.textValue();
        boolean remarkChanged = !current.config().containsKey("remark")
            || !Objects.equals(remark, current.config().get("remark"));
        var before = tenantEditSnapshot(locked.target(), current);
        boolean capacityChanged = !requestedCapacity.equals(before.path("maxUserCount").textValue());
        if (capacityChanged) {
            var count = qualificationSessions.getMapper(TenantQueryMapper.class)
                .countMembersForCapacityEdit(new CapacityEditTarget(locked));
            if (count == null || count.state() != TenantQueryModels.CountState.KNOWN) {
                throw new TenantLifecycleFenceException("企业当前用户占用不可核实");
            }
            if (!"0".equals(requestedCapacity) && new java.math.BigInteger(requestedCapacity)
                .compareTo(new java.math.BigInteger(count.value())) < 0) {
                throw new BusinessException(1003, "最大用户数不能小于当前用户数", HttpStatus.BAD_REQUEST);
            }
        }
        if (!remarkChanged && Objects.equals(request.tenantName(), current.tenantName())
            && Objects.equals(request.shortName(), current.shortName()) && !capacityChanged) {
            authorizationReader.requireCurrentTenantEditActor();
            return current.toResponse();
        }
        var action = PlatformTenantBusinessAuditWriter.ChangeAction.EDIT;
        var audit = platformTenantBusinessAuditWriter.beginChange(locked.connection(), action);
        Map<String, Object> config = new LinkedHashMap<>(current.config());
        if (capacityChanged) config.put("maxUserCount", requestedCapacity);
        if (remarkChanged) config.put("remark", remark);
        TenantRecord updated = new TenantRecord(
            current.tenantCode(),
            request.tenantName(),
            request.shortName(),
            current.accountingStandard(),
            current.carryForwardMethod(),
            current.status(),
            config,
            current.initialization(),
            current.createTime(),
            LocalDateTime.now()
        );
        TenantDirectoryRow written = saveTenantDirectory(updated, locked.directory(), locked.directories());
        TenantConfigRow writtenConfig = locked.configs().updateConfigurationJson(written, json(updated.config()));
        TenantRecord persisted = writtenConfig.toTenantRecord(written);
        var after = tenantEditSnapshot(locked.target(), persisted);
        if (!requestedCapacity.equals(after.path("maxUserCount").textValue())
            || !Objects.equals(remark, persisted.config().get("remark"))) {
            throw new TenantLifecycleFenceException("企业编辑配置读回不一致");
        }
        if (remarkChanged) after.put("remarkChanged", true);
        AuditEventIdentity auditIdentity = configurationAuditIdentity(locked, writtenConfig);
        if ((capacityChanged || remarkChanged) && auditIdentity == null) {
            throw new TenantLifecycleFenceException("企业编辑配置修订未推进");
        }
        audit.append(new ChangeAuditIntent(locked.original(), locked.connection(), locked.target(), written, tableGroupProvisioner,
            action, "编辑企业", before, after, auditIdentity));
        return persisted.toResponse();
    }

    private static TenantDirectoryRow requireActiveChangeDirectory(TenantLifecycleFenceState target, TenantDirectoryRow directory) {
        if (directory == null) throw new BusinessException(1002, "企业不存在", HttpStatus.NOT_FOUND);
        if (target == null || target.tenantId() <= 0 || !Long.valueOf(target.tenantId()).equals(directory.getId())
            || !target.tenantCode().equals(directory.getTenantCode()) || target.status() != TenantStatus.enabled
            || !TenantStatus.enabled.name().equals(directory.getStatus())
            || !Objects.equals(target.fenceKey(), directory.getFenceKey())) {
            throw new TenantLifecycleFenceException("企业变更目录与生命周期锁不一致");
        }
        return directory;
    }

    private static com.fasterxml.jackson.databind.node.ObjectNode tenantEditSnapshot(TenantLifecycleFenceState target,
            TenantRecord record) {
        var snapshot = tenantChangeTarget(target).put("tenantName", record.tenantName()).put("shortName", record.shortName());
        if (record.config().containsKey("maxUserCount")) {
            Object limit = record.config().get("maxUserCount");
            if (limit == null) snapshot.putNull("maxUserCount");
            else if (limit instanceof Integer count && count >= 0) snapshot.put("maxUserCount", count.toString());
            else if (limit instanceof String count && count.matches("0|[1-9][0-9]*")) snapshot.put("maxUserCount", count);
            else throw new TenantLifecycleFenceException("企业用户数上限无效");
        }
        return snapshot;
    }

    private TenantResponse persistTenantConfig(TenantConfigRequest request, LockedTenantSettings locked) {
        authorizationReader.requireCurrentTenantConfigActor();
        TenantConfigurationRevision.requireExpected(locked.lockedConfigJson(), request.expectedConfigRevision());
        TenantRecord current = locked.current();
        Map<String, Boolean> modules = new LinkedHashMap<>(request.modules());
        requireEnabled(modules, "auditLog", "审计日志不可关闭");
        requireEnabled(modules, "generalLedger", "总账不可关闭");
        Map<String, Object> parameters = new LinkedHashMap<>(request.systemParameters());
        validateRequestedConfiguration(modules, parameters);
        requireModuleClosureFacts(locked.lockedConfigJson(), modules);

        Map<String, Object> config = new LinkedHashMap<>(current.config());
        config.put("moduleEnabledAt", mergeModuleEnabledAt(current.config(), modules));
        config.put("modules", modules);
        config.put("systemParameters", parameters);
        if (config.equals(current.config())) {
            authorizationReader.requireCurrentTenantConfigActor();
            return moduleConfigurationWriteResponse(current);
        }
        var action = PlatformTenantBusinessAuditWriter.ChangeAction.CONFIG;
        var before = tenantConfigSnapshot(locked.target(), current.config());
        var expected = tenantConfigSnapshot(locked.target(), config);
        var audit = platformTenantBusinessAuditWriter.beginChange(locked.connection(), action);
        TenantRecord updated = new TenantRecord(
            current.tenantCode(),
            current.tenantName(),
            current.shortName(),
            current.accountingStandard(),
            current.carryForwardMethod(),
            current.status(),
            config,
            current.initialization(),
            current.createTime(),
            LocalDateTime.now()
        );
        TenantDirectoryRow written = saveTenantDirectory(updated, locked.directory(), locked.directories());
        TenantConfigRow writtenConfig = locked.configs().updateConfigurationJson(written, json(updated.config()));
        TenantRecord persisted = writtenConfig.toTenantRecord(written);
        var after = tenantConfigSnapshot(locked.target(), persisted.config());
        if (!expected.equals(after)) throw new TenantLifecycleFenceException("企业模块配置审计读回不一致");
        if (before.equals(after)) after.put("configurationChanged", true);
        AuditEventIdentity auditIdentity = configurationAuditIdentity(locked, writtenConfig);
        if (auditIdentity == null) throw new TenantLifecycleFenceException("企业模块配置修订未推进");
        audit.append(new ChangeAuditIntent(locked.original(), locked.connection(), locked.target(), written, tableGroupProvisioner,
            action, "更新企业模块与参数配置", before, after, auditIdentity));
        return moduleConfigurationWriteResponse(persisted);
    }

    private static void validateRequestedConfiguration(Map<String, Boolean> modules, Map<String, Object> parameters) {
        final SourceState moduleState;
        try {
            moduleState = TenantQuerySourceReader.readModules(JSON.valueToTree(modules)).state();
        } catch (BusinessException invalid) {
            throw new BusinessException(4001, "模块配置的状态不合法", HttpStatus.BAD_REQUEST);
        }
        if (moduleState != SourceState.KNOWN) {
            throw new BusinessException(4001, "模块配置必须包含且仅包含已登记的模块", HttpStatus.BAD_REQUEST);
        }
        if (!parameters.keySet().equals(Set.of(
            "ALLOW_SAME_AUDITOR", "MAX_VOUCHER_LINE", "DEFAULT_DEPR_METHOD", "DEFAULT_RESIDUAL_RATE"
        ))) {
            throw new BusinessException(4001, "请提交四项正式企业系统参数", HttpStatus.BAD_REQUEST);
        }
        try {
            TenantQuerySourceReader.readParameters(JSON.valueToTree(parameters));
        } catch (BusinessException invalid) {
            throw new BusinessException(4001, "企业系统参数的类型或取值不合法", HttpStatus.BAD_REQUEST);
        }
    }

    private static void requireModuleClosureFacts(String lockedConfigJson, Map<String, Boolean> requested) {
        var closingModules = List.of(ModuleCode.fixedAsset, ModuleCode.funds, ModuleCode.externalIntegration).stream()
            .filter(module -> Boolean.FALSE.equals(requested.get(module.name()))).toList();
        if (closingModules.isEmpty()) return;
        var current = TenantQuerySourceReader.readModules(TenantQuerySourceReader.readRoot(lockedConfigJson).get("modules"));
        // 领域关闭阻断读取接入前，未核实的关闭不得提交。已知原状态为关闭时不发生关闭操作。
        for (var module : closingModules) {
            if (current.state() == SourceState.KNOWN && Boolean.FALSE.equals(current.value().modules().get(module))) continue;
            throw new BusinessException(1090, "模块关闭所需业务记录暂不可核，请稍后重试", HttpStatus.SERVICE_UNAVAILABLE);
        }
    }

    private static TenantResponse moduleConfigurationWriteResponse(TenantRecord record) {
        TenantResponse response = record.toResponse();
        response.config().remove("remark");
        return response;
    }

    private static AuditEventIdentity configurationAuditIdentity(LockedTenantSettings locked, TenantConfigRow written) {
        String revision = TenantConfigurationRevision.advancedAuditRevision(
            TenantQuerySourceReader.readRoot(locked.lockedConfigJson()), TenantQuerySourceReader.readRoot(written.getConfigJson()));
        return revision == null ? null : new AuditEventIdentity("tenant.config-revision.v1",
            locked.target().tenantId() + ":" + revision, null);
    }

    private static com.fasterxml.jackson.databind.node.ObjectNode tenantConfigSnapshot(TenantLifecycleFenceState target,
            Map<String, Object> config) {
        var snapshot = tenantChangeTarget(target);
        if (config.get("modules") instanceof Map<?, ?> modules) {
            var projected = snapshot.putObject("modules");
            for (var code : TenantQueryModels.ModuleCode.values()) {
                if (modules.get(code.name()) instanceof Boolean enabled) {
                    projected.put(code.name(), enabled.booleanValue());
                }
            }
        }
        Object rawParameters = config.get("systemParameters");
        var parameters = TenantQuerySourceReader.readParameters(rawParameters == null ? null : JSON.valueToTree(rawParameters));
        snapshot.putObject("systemParameters")
            .put("ALLOW_SAME_AUDITOR", parameters.allowSameAuditor().value())
            .put("MAX_VOUCHER_LINE", parameters.maxVoucherLine().value())
            .put("DEFAULT_DEPR_METHOD", parameters.defaultDeprMethod().value())
            .put("DEFAULT_RESIDUAL_RATE", parameters.defaultResidualRate().value());
        return snapshot;
    }

    private TenantRecord findRecord(String tenantCode) {
        TenantRecord record = loadTenantRecord(tenantCode);
        if (record == null) throw new BusinessException(1002, "企业不存在", HttpStatus.NOT_FOUND);
        return record;
    }

    private Map<String, Object> defaultConfig(TenantCreateRequest request, LocalDateTime createdAt) {
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("maxUserCount", request.maxUserCount());
        config.put("currentUserCount", 1);
        config.put("remark", request.remark() == null ? "" : request.remark());
        config.put("book_start_fiscal_year", request.bookStartFiscalYear());
        config.put("book_start_period", request.bookStartPeriod());
        config.put("migration_mode", request.migrationMode());
        config.put("initialization_package", request.initializationPackage());
        config.put("modules", defaultModules());
        config.put(TenantWecomModuleGeneration.KEY, "1");
        config.put("config_revision", "1");
        config.put("moduleEnabledAt", defaultModuleEnabledAt(createdAt));
        config.put("systemParameters", defaultSystemParameters());
        return config;
    }

    private Map<String, Boolean> defaultModules() {
        Map<String, Boolean> modules = new LinkedHashMap<>();
        modules.put("generalLedger", true);
        modules.put("financialReport", true);
        modules.put("fixedAsset", true);
        modules.put("funds", true);
        modules.put("auxiliary", true);
        modules.put("printTemplate", true);
        modules.put("notification", true);
        modules.put("auditLog", true);
        modules.put("crossTenantAuth", true);
        modules.put("wecom", false);
        modules.put("externalIntegration", false);
        return modules;
    }

    private Map<String, String> defaultModuleEnabledAt(LocalDateTime createdAt) {
        return TenantModuleEnableTimes.initial(defaultModules(), createdAt);
    }

    private Map<String, Object> mergeModuleEnabledAt(Map<String, Object> currentConfig, Map<String, Boolean> modules) {
        return TenantModuleEnableTimes.merge(currentConfig, modules,
            java.time.OffsetDateTime.now(java.time.ZoneOffset.ofHours(8)));
    }

    private Map<String, Object> defaultSystemParameters() {
        Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("ALLOW_SAME_AUDITOR", 0);
        parameters.put("MAX_VOUCHER_LINE", "100");
        parameters.put("ALLOW_REV_POST", true);
        parameters.put("DEFAULT_DEPR_METHOD", "平均年限法");
        parameters.put("DEFAULT_RESIDUAL_RATE", "5");
        return parameters;
    }

    private void requireEnabled(Map<String, Boolean> modules, String key, String message) {
        if (!Boolean.TRUE.equals(modules.get(key))) {
            throw new BusinessException(1004, message, HttpStatus.BAD_REQUEST);
        }
    }

    /** 仅供不依赖 Spring 数据库上下文的既有内存单元测试构造器使用。 */
    private static final class NoOpTenantLifecycleFenceRepository implements TenantLifecycleFenceRepository {
        @Override
        public void lockCodeForCreate(String tenantCode) {
        }

        @Override
        public void lockExistingCodeForShare(String tenantCode) {
        }

        @Override
        public void lockExistingCodeForUpdate(String tenantCode) {
        }

        @Override
        public TenantLifecycleFenceState lockForShare(String tenantCode) {
            return new TenantLifecycleFenceState(tenantCode, TenantStatus.enabled);
        }

        @Override
        public TenantLifecycleFenceState lockForUpdate(String tenantCode) {
            return new TenantLifecycleFenceState(tenantCode, TenantStatus.enabled);
        }

        @Override
        public void create(String tenantCode, TenantStatus status) {
        }

        @Override
        public void updateStatusWhileLocked(String tenantCode, TenantStatus status) {
        }

        @Override
        public void delete(String tenantCode) {
        }
    }
}
