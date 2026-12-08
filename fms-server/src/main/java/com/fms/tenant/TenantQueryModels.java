package com.fms.tenant;

import com.fms.common.exception.BusinessException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import org.springframework.http.HttpStatus;

/** 企业查询的明确输入与内部候选；不携带身份、授权或表路由能力。 */
public final class TenantQueryModels {
    private TenantQueryModels() {}

    public record PageFilter(String keyword, String status, Integer page, Integer pageSize) {
        public PageFilter {
            page = page == null ? 1 : page;
            pageSize = pageSize == null ? 20 : pageSize;
            if (page < 1 || pageSize < 1 || pageSize > 100
                || (status != null && !"enabled".equals(status) && !"disabled".equals(status))
                || (keyword != null && !StandardCharsets.UTF_8.newEncoder().canEncode(keyword))) {
                throw new BusinessException(4001, "企业查询参数无效", HttpStatus.BAD_REQUEST);
            }
        }

        public long offset() {
            return (page - 1L) * pageSize;
        }

        public String likePattern() {
            return keyword == null ? null : "%" + keyword.replace("!", "!!")
                .replace("%", "!%").replace("_", "!_") + "%";
        }
    }

    /** 跨企业新建表单候选；普通筛选数据，不构成目标路由或保存资格。 */
    public record CrossTargetFilter(String keyword, Integer page, Integer pageSize) {
        public CrossTargetFilter {
            if (keyword == null || keyword.isBlank() || !StandardCharsets.UTF_8.newEncoder().canEncode(keyword)
                || page == null || page < 1 || pageSize == null || pageSize < 1 || pageSize > 100) {
                throw new BusinessException(90130001, "目标企业搜索参数无效", HttpStatus.BAD_REQUEST);
            }
        }
        public long offset() { return (page - 1L) * pageSize; }
        public String likePattern() { return "%" + keyword.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%"; }
    }
    @com.fasterxml.jackson.annotation.JsonIgnoreType
    record CrossTargetRow(Integer inconsistent, Long total, Long targetTenantId, String tenantCode, String tenantName) {}
    public record CrossTarget(String targetTenantId, String tenantCode, String tenantName) {}
    public record CrossTargetPage(java.util.List<CrossTarget> records, String total, int page, int pageSize) {
        public CrossTargetPage { records = java.util.List.copyOf(records); }
    }

    public enum SourceState { KNOWN, UNKNOWN }
    public enum SourceReason { MISSING, INCOMPLETE, UNRECOGNIZED }
    /** 普通来源数据；未知不携带值，原因仅使用封闭安全枚举。 */
    public record SourceFact<T>(SourceState state, T value, SourceReason reason) {
        public SourceFact {
            if (state == null || state == SourceState.KNOWN && (value == null || reason != null)
                || state == SourceState.UNKNOWN && (value != null || reason == null)) {
                throw new IllegalArgumentException("配置来源状态和值不一致");
            }
        }
        public static <T> SourceFact<T> known(T value) { return new SourceFact<>(SourceState.KNOWN, value, null); }
        public static <T> SourceFact<T> unknown(SourceReason reason) { return new SourceFact<>(SourceState.UNKNOWN, null, reason); }
    }
    /** 精确容量的十进制输出；已知零表示不限，不接受未知占位。 */
    public record ExactCapacity(String value) {
        public ExactCapacity {
            if (value == null || !value.matches("0|[1-9][0-9]*")) {
                throw new IllegalArgumentException("企业容量必须为精确非负整数");
            }
        }
        public boolean unlimited() { return "0".equals(value); }
    }
    public enum ModuleCode {
        generalLedger, financialReport, fixedAsset, funds, auxiliary, printTemplate, notification,
        auditLog, crossTenantAuth, wecom, externalIntegration
    }
    public record ModuleConfiguration(java.util.Map<ModuleCode, Boolean> modules) {
        public ModuleConfiguration {
            modules = java.util.Map.copyOf(modules);
            if (!modules.keySet().equals(java.util.EnumSet.allOf(ModuleCode.class))
                || !Boolean.TRUE.equals(modules.get(ModuleCode.generalLedger))
                || !Boolean.TRUE.equals(modules.get(ModuleCode.auditLog))) {
                throw new IllegalArgumentException("企业模块必须完整且核心模块开启");
            }
        }
        public int enabledCount() { return (int) modules.values().stream().filter(Boolean.TRUE::equals).count(); }
    }
    record ConfigurationFacts(SourceFact<ExactCapacity> capacity, SourceFact<ModuleConfiguration> modules) {
        ConfigurationFacts {
            java.util.Objects.requireNonNull(capacity);
            java.util.Objects.requireNonNull(modules);
        }
    }

    /** 仅供显示和后续投影的普通配置结果，不充当配置或模块证明。 */
    public record TenantConfiguration(SourceState state, ConfigurationValues value, SourceReason reason) {
        public TenantConfiguration { new SourceFact<>(state, value, reason); }
        static TenantConfiguration known(ConfigurationValues value) { return new TenantConfiguration(SourceState.KNOWN, value, null); }
        static TenantConfiguration unknown(SourceReason reason) { return new TenantConfiguration(SourceState.UNKNOWN, null, reason); }
    }
    public record ConfigurationValues(SourceFact<AccountingStandard> accountingStandard,
            SourceFact<CarryForwardMethod> carryForwardMethod, SourceFact<ExactCapacity> maxUserCount,
            SourceFact<ModuleConfiguration> modules, SystemParameters systemParameters,
            SourceFact<ModuleEnablement> moduleEnabledAt, SourceFact<String> configRevision) {
        public ConfigurationValues {
            java.util.Objects.requireNonNull(accountingStandard);
            java.util.Objects.requireNonNull(carryForwardMethod);
            java.util.Objects.requireNonNull(maxUserCount);
            java.util.Objects.requireNonNull(modules);
            java.util.Objects.requireNonNull(systemParameters);
            java.util.Objects.requireNonNull(moduleEnabledAt);
            java.util.Objects.requireNonNull(configRevision);
        }
    }
    public record SystemParameters(SourceFact<Integer> allowSameAuditor, SourceFact<String> maxVoucherLine,
                                   SourceFact<String> defaultDeprMethod, SourceFact<String> defaultResidualRate) {
        public SystemParameters {
            java.util.Objects.requireNonNull(allowSameAuditor);
            java.util.Objects.requireNonNull(maxVoucherLine);
            java.util.Objects.requireNonNull(defaultDeprMethod);
            java.util.Objects.requireNonNull(defaultResidualRate);
        }
    }
    public record ModuleEnablement(java.util.Map<ModuleCode, SourceFact<String>> current) {
        public ModuleEnablement { current = java.util.Map.copyOf(current); }
    }
    @com.fasterxml.jackson.annotation.JsonIgnoreType
    record ConfigurationRow(@com.fasterxml.jackson.annotation.JsonIgnore Object id,
            @com.fasterxml.jackson.annotation.JsonIgnore String accountingStandard,
            @com.fasterxml.jackson.annotation.JsonIgnore String carryForwardMethod,
            @com.fasterxml.jackson.annotation.JsonIgnore String configJson,
            @com.fasterxml.jackson.annotation.JsonIgnore Object schemaVersion) {
        @Override public String toString() { return "ConfigurationRow[内部配置来源]"; }
    }


    public enum InitializationComponent {
        ADMIN_USER, PRESET_ROLES, SETTLEMENT_METHODS, ACCOUNTING_SUBJECTS, SUBJECT_YEAR_VERSION, AUXILIARY_TYPES, ACCOUNTING_PERIODS, VOUCHER_RULES, VOUCHER_SUBJECT_MAPPINGS, VOUCHER_AUXILIARY_MAPPINGS, BUSINESS_VOUCHER_TEMPLATES, CARRY_FORWARD_RULES, ASSET_CATEGORIES, REPORT_TEMPLATES, REPORT_GENERATION_RULES, PRINT_TEMPLATES
    }
    public enum InitializationState { SUCCEEDED, FAILED, NOT_STARTED, UNKNOWN }
    public enum InitializationFailure { INIT_FAILED, SOURCE_CONFLICT, PRECONDITION_FAILED }
    public record ComponentSummary(InitializationState state, @com.fasterxml.jackson.annotation.JsonIgnore String sourceVersion, String objectCount,
            InitializationFailure failure, String executedAt) {
        public ComponentSummary {
            if (state == null || state == InitializationState.SUCCEEDED && (sourceVersion == null || sourceVersion.isBlank()
                || objectCount == null || !objectCount.matches("0|[1-9][0-9]*") || failure != null || executedAt == null)
                || state == InitializationState.FAILED && (objectCount != null || failure == null || executedAt == null)
                || (state == InitializationState.NOT_STARTED || state == InitializationState.UNKNOWN)
                    && (sourceVersion != null || objectCount != null || failure != null || executedAt != null)) {
                throw new IllegalArgumentException("初始化组件状态和值不一致");
            }
        }
    }
    record ComponentReference(String operationId, long resultSeq) {}
    record AdministratorReference(String operationId, long resultSeq, long userId) {}
    record ParsedInitialization(SourceFact<Boolean> initialized,
            java.util.Map<InitializationComponent, ComponentSummary> components, java.util.Map<InitializationComponent, ComponentReference> references, AdministratorReference administrator) {}

    /** 原查询窗口签发的初始化事实；内部引用不能序列化为响应或跨窗口复用。 */
    @com.fasterxml.jackson.annotation.JsonIgnoreType
    @com.fasterxml.jackson.annotation.JsonAutoDetect(fieldVisibility = com.fasterxml.jackson.annotation.JsonAutoDetect.Visibility.NONE,
        getterVisibility = com.fasterxml.jackson.annotation.JsonAutoDetect.Visibility.NONE,
        isGetterVisibility = com.fasterxml.jackson.annotation.JsonAutoDetect.Visibility.NONE)
    public static final class InitializationSummary {
        private final TenantQueryService.ReadBinding binding;
        private final TenantQueryTarget target;
        private final ParsedInitialization values;
        private InitializationSummary(TenantQueryService.ReadBinding binding, TenantQueryTarget target, ParsedInitialization values) {
            this.binding = binding;
            this.target = target;
            this.values = new ParsedInitialization(values.initialized(), java.util.Map.copyOf(values.components()), java.util.Map.copyOf(values.references()), values.administrator());
        }
        static InitializationSummary fromRead(TenantQueryService.ReadBinding binding, TenantQueryTarget target, ParsedInitialization values) {
            binding.requireCurrent();
            return new InitializationSummary(binding, target, values);
        }
        boolean belongsTo(TenantQueryService.ReadBinding expected, TenantQueryTarget expectedTarget) {
            return binding == expected && target == expectedTarget;
        }
        AdministratorReference administrator() { binding.requireCurrent(); return values.administrator(); }
        ComponentReference componentReference(InitializationComponent component) {
            binding.requireCurrent();
            return values.references().get(component);
        }
        public SourceFact<Boolean> initialized() { binding.requireCurrent(); return values.initialized(); }
        public java.util.Map<InitializationComponent, ComponentSummary> components() { binding.requireCurrent(); return values.components(); }
        public static InitializationSummary requireAdministrator(InitializationSummary summary, TenantQueryTarget target) {
            TenantQueryTarget.require(target);
            if (summary == null || summary.target != target) throw new IllegalStateException("初始化事实不属于当前企业目标");
            summary.binding.requireAdministratorRead();
            if (summary.values.administrator() == null) throw new IllegalStateException("初始化事实没有成功管理员引用");
            return summary;
        }
        @com.fasterxml.jackson.annotation.JsonIgnore
        public Long getAdministratorUserId() { binding.requireAdministratorRead(); return java.util.Objects.requireNonNull(values.administrator()).userId(); }
        @Override public String toString() { return "InitializationSummary[内部初始化事实]"; }
    }

    public enum AdministratorState { KNOWN, REMOVED, UNKNOWN }
    public record AdministratorProfile(String username, String realName) {}
    public record AdministratorSummary(AdministratorState state, AdministratorProfile value, SourceReason reason) {
        public AdministratorSummary {
            if (state == null || state == AdministratorState.KNOWN && (value == null || reason != null)
                || state == AdministratorState.REMOVED && (value != null || reason != null)
                || state == AdministratorState.UNKNOWN && (value != null || reason == null)) {
                throw new IllegalArgumentException("管理员来源状态和值不一致");
            }
        }
    }

    @com.fasterxml.jackson.annotation.JsonIgnoreType
    record InitializationRow(@com.fasterxml.jackson.annotation.JsonIgnore Object operationId, @com.fasterxml.jackson.annotation.JsonIgnore Object componentCode, @com.fasterxml.jackson.annotation.JsonIgnore Object resultSeq, @com.fasterxml.jackson.annotation.JsonIgnore Object sourceVersion,
            @com.fasterxml.jackson.annotation.JsonIgnore Object resultState, @com.fasterxml.jackson.annotation.JsonIgnore Object objectCount, @com.fasterxml.jackson.annotation.JsonIgnore Object resultRef, @com.fasterxml.jackson.annotation.JsonIgnore Object failureCode, @com.fasterxml.jackson.annotation.JsonIgnore Object executedAt) {
        @Override public String toString() { return "InitializationRow[内部组件来源]"; }
    }
    @com.fasterxml.jackson.annotation.JsonIgnoreType
    record AdministratorRow(@com.fasterxml.jackson.annotation.JsonIgnore Object memberCount, @com.fasterxml.jackson.annotation.JsonIgnore Object userCount, @com.fasterxml.jackson.annotation.JsonIgnore Object identityCount,
            @com.fasterxml.jackson.annotation.JsonIgnore Object memberId, @com.fasterxml.jackson.annotation.JsonIgnore Object userId, @com.fasterxml.jackson.annotation.JsonIgnore Object identityId, @com.fasterxml.jackson.annotation.JsonIgnore Object memberUsername, @com.fasterxml.jackson.annotation.JsonIgnore Object username,
            @com.fasterxml.jackson.annotation.JsonIgnore Object memberEnabled, @com.fasterxml.jackson.annotation.JsonIgnore Object memberDeleted, @com.fasterxml.jackson.annotation.JsonIgnore Object enabled, @com.fasterxml.jackson.annotation.JsonIgnore Object deleted, @com.fasterxml.jackson.annotation.JsonIgnore Object realName) {
        @Override public String toString() { return "AdministratorRow[内部管理员来源]"; }
    }


    /** 专用表单普通数据；不是来源、权限或保存资格证明。KNOWN允许备注原值为NULL。 */
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.ALWAYS)
    public record InputFact<T>(SourceState state, T value) {
        public InputFact {
            if (state == null || state == SourceState.UNKNOWN && value != null) throw new IllegalArgumentException("预填来源状态和值不一致");
        }
        static <T> InputFact<T> known(T value) { return new InputFact<>(SourceState.KNOWN, value); }
        static <T> InputFact<T> unknown() { return new InputFact<>(SourceState.UNKNOWN, null); }
        static <T> InputFact<T> from(SourceFact<T> source) { return source.state() == SourceState.KNOWN ? known(source.value()) : unknown(); }
        @Override public String toString() { return "InputFact[state=" + state + "]"; }
    }
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.ALWAYS)
    public record EditInput(String tenantCode, String tenantName, String shortName, InputFact<String> maxUserCount,
                            InputFact<String> configRevision, InputFact<String> managementRemark) {
        @Override public String toString() { return "EditInput[企业编辑预填]"; }
    }
    public record ConfigInput(InputFact<String> configRevision, InputFact<java.util.Map<ModuleCode, Boolean>> modules,
                              ConfigInputParameters systemParameters) {}
    public record ConfigInputParameters(
            @com.fasterxml.jackson.annotation.JsonProperty("ALLOW_SAME_AUDITOR") InputFact<Integer> allowSameAuditor,
            @com.fasterxml.jackson.annotation.JsonProperty("MAX_VOUCHER_LINE") InputFact<String> maxVoucherLine,
            @com.fasterxml.jackson.annotation.JsonProperty("DEFAULT_DEPR_METHOD") InputFact<String> defaultDeprMethod,
            @com.fasterxml.jackson.annotation.JsonProperty("DEFAULT_RESIDUAL_RATE") InputFact<String> defaultResidualRate) {}

    public record BasicInformation(String tenantId, String tenantCode, String tenantName, String shortName,
            String status, String createTime, String updateTime) {}
    public record TenantListItem(BasicInformation basic, SourceFact<AccountingStandard> accountingStandard,
            SourceFact<CarryForwardMethod> carryForwardMethod, SourceFact<ExactCapacity> maxUserCount, MemberCountFact currentUserCount,
            SourceFact<Integer> enabledModuleCount, SourceFact<Boolean> initialized) {}
    public record TenantListPage(String total, int page, int pageSize, java.util.List<TenantListItem> records) {
        public TenantListPage { records = java.util.List.copyOf(records); }
    }
    public record InitializationItemView(InitializationState state, String objectCount) {}
    public record InitializationView(SourceFact<Boolean> initialized,
            java.util.Map<InitializationComponent, InitializationItemView> components) {
        public InitializationView { components = java.util.Map.copyOf(components); }
    }
    public record InitializationResults(SourceFact<Boolean> initialized,
            java.util.Map<InitializationComponent, InitializationResultItem> components) {
        public InitializationResults { components = java.util.Map.copyOf(components); }
    }
    public record InitializationSourceVersion(String sourceType, String sourceCode, String versionCode) {}
    public record InitializationRetryTarget(InitializationComponent componentCode, String expectedResultSeq) {}
    public record InitializationResultItem(InitializationState state, String objectCount, InitializationFailure failure,
        String executedAt,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.ALWAYS)
        java.util.List<InitializationSourceVersion> sourceVersions,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.ALWAYS)
        InitializationRetryTarget retryTarget) {}
    public record UserOverview(MemberCountFact currentUserCount, AdministratorSummary initialAdministrator) {}
    public record PlatformDetail(BasicInformation basic, TenantConfiguration configuration,
            InitializationView initialization, UserOverview users) {}
    public record SelfSummary(BasicInformation basic, TenantConfiguration configuration) {}
    public record SelfSummaryAccess(boolean available) {}

    public enum CountState { KNOWN, UNKNOWN }

    /** 人数为精确十进制文本，未知人数不携带数值。 */
    public record MemberCountFact(CountState state, String value) {
        public MemberCountFact {
            if (state == null || state == CountState.KNOWN && (value == null || !value.matches("[0-9]+"))
                || state == CountState.UNKNOWN && value != null) {
                throw new IllegalArgumentException("企业人数状态与十进制值无效");
            }
        }
    }

    /** 同一语句的总数及未授权目录候选；id为空表示空页，物理时间不充当单调修订。 */
    public record DirectoryPageRow(Long total, Long id, String tenantCode, String tenantName,
                                   String shortName, String status, LocalDateTime createTime,
                                   LocalDateTime updateTime) {
        public DirectoryPageRow {
            if (total == null || total < 0) throw new IllegalStateException("企业目录分页总数无效");
        }
    }

    /** 七字段原值比较数据；不是授权、表路由或单调修订证明。 */
    public record DirectorySnapshot(Long id, String tenantCode, String tenantName, String shortName,
                                    String status, LocalDateTime createTime, LocalDateTime updateTime) {
        public DirectorySnapshot {
            if (id == null || id <= 0 || tenantName == null || createTime == null || updateTime == null) {
                throw new TenantLifecycleFenceException("企业目录快照必需投影缺失");
            }
            try {
                TenantCodeValidator.requireValid(tenantCode);
                TenantStatus.valueOf(status);
            } catch (RuntimeException invalid) {
                throw new TenantLifecycleFenceException("企业目录快照身份或状态无效", invalid);
            }
        }

        public static DirectorySnapshot fromCandidate(DirectoryPageRow row) {
            if (row == null) throw new TenantLifecycleFenceException("企业目录候选缺失");
            return new DirectorySnapshot(row.id(), row.tenantCode(), row.tenantName(), row.shortName(),
                row.status(), row.createTime(), row.updateTime());
        }

        public static DirectorySnapshot fromLocked(TenantDirectoryRow row) {
            if (row == null) throw new TenantLifecycleFenceException("企业目录锁后事实缺失");
            row.requireConsistent();
            return new DirectorySnapshot(row.getId(), row.getTenantCode(), row.getTenantName(), row.getShortName(),
                row.getStatus(), row.getCreateTime(), row.getUpdateTime());
        }
    }
}
