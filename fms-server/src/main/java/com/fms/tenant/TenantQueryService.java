package com.fms.tenant;

import com.fasterxml.jackson.annotation.JsonAutoDetect;
import com.fasterxml.jackson.annotation.JsonIgnoreType;
import com.fms.auth.CurrentPlatformTenantQueryAuthorizer;
import com.fms.auth.PrimaryTransactionContexts;
import com.fms.auth.TenantQueryAuthorizer;
import com.fms.auth.TrustedTenantAccess;
import com.fms.common.exception.BusinessException;
import com.fms.security.JwtUserPrincipal;
import com.fms.tenant.TenantQueryModels.InitializationComponent;
import com.fms.tenant.TenantQueryModels.InitializationRetryTarget;
import com.fms.tenant.TenantQueryModels.InitializationState;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import javax.sql.DataSource;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.exceptions.PersistenceException;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.ExecutorType;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactory;
import org.mybatis.spring.SqlSessionHolder;
import org.mybatis.spring.SqlSessionUtils;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.TransactionAwareDataSourceProxy;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 企业查询内部投影窗口；授权、目录锁及投影共用一次原主事务。 */
@Service
public class TenantQueryService {
    private final DataSource source;
    private final SqlSessionFactory factory;
    private final Configuration configuration;
    private final Environment environment;
    private final PrimaryTransactionContexts contexts;
    private final TenantQueryAuthorizer authorizer;
    private final TransactionTemplate transaction;

    public TenantQueryService(DataSource source, PlatformTransactionManager manager, SqlSessionFactory factory,
                              PrimaryTransactionContexts contexts, TenantQueryAuthorizer authorizer) {
        if (!(manager instanceof DataSourceTransactionManager jdbc) || jdbc.getDataSource() == null) {
            throw new IllegalArgumentException("企业查询需要原主JDBC事务管理器");
        }
        this.source = jdbc.getDataSource();
        if (!sameSource(source)) throw new IllegalArgumentException("企业查询主数据源不一致");
        this.factory = Objects.requireNonNull(factory);
        this.configuration = Objects.requireNonNull(factory.getConfiguration());
        this.environment = Objects.requireNonNull(configuration.getEnvironment());
        this.contexts = Objects.requireNonNull(contexts);
        this.authorizer = Objects.requireNonNull(authorizer);
        // 当前只核定直接装配的提供方；未核定代理不能凭报告的目标类取得授权入口。
        if (authorizer.getClass() != CurrentPlatformTenantQueryAuthorizer.class) {
            throw new IllegalArgumentException("企业查询授权提供方未经核定");
        }
        requireFactory();
        transaction = new TransactionTemplate(manager);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }


    public TenantQueryModels.SelfSummaryAccess selfSummaryAccess() {
        return query(QueryPurpose.SELF_ACCESS, binding -> new TenantQueryModels.SelfSummaryAccess(
            ((TenantQueryAuthorizer.HomeScope) binding.permission).available()));
    }

    public TenantQueryModels.SelfSummary selfSummary() {
        return withSelfSummary(target -> new TenantQueryModels.SelfSummary(basicInformation(target),
            new TenantQuerySourceReader().readConfiguration(target)));
    }

    public TenantThemeAppearance theme(String tenantCode) {
        TenantCodeValidator.requireValid(tenantCode);
        return query(QueryPurpose.THEME, binding -> {
            var directory = binding.homeDirectory;
            if (!tenantCode.equals(directory.getTenantCode())) {
                throw new BusinessException(3001, "当前会话不能读取该企业外观配置", HttpStatus.FORBIDDEN);
            }
            var target = TenantQueryTarget.fromLocked(binding, directory);
            var rows = binding.session.getMapper(TenantQueryMapper.class).selectTheme(target);
            binding.requireCurrent();
            return TenantThemeAppearance.project(directory.getId(), tenantCode, rows);
        });
    }

    <T> T withSelfSummary(Function<TenantQueryTarget, T> projection) {
        Objects.requireNonNull(projection);
        return query(QueryPurpose.SELF, binding -> {
            if (!((TenantQueryAuthorizer.HomeScope) binding.permission).available()) {
                throw new BusinessException(3001, "无本企信息查看资格", HttpStatus.FORBIDDEN);
            }
            binding.requireCurrent();
            return projection.apply(TenantQueryTarget.fromLocked(binding, binding.homeDirectory));
        });
    }

    public TenantQueryModels.TenantListPage list(TenantQueryModels.PageFilter filter) {
        var sources = new TenantQuerySourceReader();
        return withPlatformPage(filter, page -> {
            var items = new ArrayList<TenantQueryModels.TenantListItem>();
            for (var target : page.targets()) {
                var configuration = sources.readConfiguration(target);
                var count = memberCount(target);
                var initialization = sources.readInitializationSummary(target);
                var values = configuration.value();
                var standard = values == null ? TenantQueryModels.SourceFact.<AccountingStandard>unknown(configuration.reason()) : values.accountingStandard();
                var carryForward = values == null ? TenantQueryModels.SourceFact.<CarryForwardMethod>unknown(configuration.reason()) : values.carryForwardMethod();
                var capacity = values == null ? TenantQueryModels.SourceFact.<TenantQueryModels.ExactCapacity>unknown(configuration.reason()) : values.maxUserCount();
                TenantQueryModels.SourceFact<Integer> enabledModules = values == null
                    ? TenantQueryModels.SourceFact.unknown(configuration.reason())
                    : values.modules().state() == TenantQueryModels.SourceState.KNOWN
                        ? TenantQueryModels.SourceFact.known(values.modules().value().enabledCount())
                        : TenantQueryModels.SourceFact.unknown(values.modules().reason());
                items.add(new TenantQueryModels.TenantListItem(basicInformation(target), standard, carryForward, capacity, count,
                    enabledModules, initialization.initialized()));
            }
            return new TenantQueryModels.TenantListPage(Long.toString(page.total()), page.page(), page.pageSize(), items);
        });
    }

    public com.fms.voucher.VoucherFileResponse export(String keyword, String status, List<String> codes, String format) {
        return query(QueryPurpose.EXPORT, binding -> {
            var scope = (TenantQueryAuthorizer.PlatformScope) binding.permission;
            var filter = new TenantQueryModels.PageFilter(keyword, status, 1, 100);
            var selected = TenantDirectoryExport.selection(codes);
            var visible = scope.exportVisibility();
            var document = new TenantDirectoryExport(format, visible);
            var mapper = binding.session.getMapper(TenantQueryMapper.class);
            var rows = mapper.selectFilteredDirectoryRows(filter, visible.directoryWide(), visible.tenantIds(), selected,
                TenantDirectoryExport.MAX_ROWS, 0);
            if (rows != null && !rows.isEmpty() && rows.getFirst() != null && rows.getFirst().total() > TenantDirectoryExport.MAX_ROWS) {
                throw TenantDirectoryExport.limit();
            }
            var candidates = requirePage(rows, 0, TenantDirectoryExport.MAX_ROWS);
            var actual = new HashSet<String>();
            var locked = new HashMap<Long, TenantQueryTarget>();
            for (var row : candidates.stream().sorted(Comparator.comparing(r -> r.tenantCode().toUpperCase(Locale.ROOT))).toList()) {
                if (!visible.contains(row.id())) throw TenantDirectoryExport.unavailable();
                actual.add(row.tenantCode().toUpperCase(Locale.ROOT));
                locked.put(row.id(), lockTarget(binding, row));
            }
            if (!selected.isEmpty() && !actual.equals(new HashSet<>(selected))) {
                throw new BusinessException(3001, "勾选的企业不全在本次可导出范围", HttpStatus.FORBIDDEN);
            }
            for (var candidate : candidates) document.add(locked.get(candidate.id()));
            var file = document.finish();
            // 字段和行在原事务内锁定；编码期间范围、筛选结果或稳定排序有变化时整份拒绝。
            scope.revalidate();
            if (!visible.equals(scope.exportVisibility()) || !rows.equals(mapper.selectFilteredDirectoryRows(filter,
                visible.directoryWide(), visible.tenantIds(), selected, TenantDirectoryExport.MAX_ROWS, 0))) {
                throw new QueryConflict("企业导出范围已变化，请重新选择", null);
            }
            return file;
        });
    }

    public java.util.Optional<TenantQueryModels.PlatformDetail> detail(String tenantCode) {
        var sources = new TenantQuerySourceReader();
        return withPlatformDetail(tenantCode, found -> found.map(target -> {
            var configuration = sources.readConfiguration(target);
            var count = memberCount(target);
            var summary = sources.readInitializationSummary(target);
            var administrator = sources.readAdministrator(target, summary);
            var components = new java.util.EnumMap<TenantQueryModels.InitializationComponent, TenantQueryModels.InitializationItemView>(TenantQueryModels.InitializationComponent.class);
            summary.components().forEach((code, value) -> components.put(code,
                new TenantQueryModels.InitializationItemView(value.state(), value.objectCount())));
            return new TenantQueryModels.PlatformDetail(basicInformation(target), configuration,
                new TenantQueryModels.InitializationView(summary.initialized(), components),
                new TenantQueryModels.UserOverview(count, administrator));
        }));
    }

    public java.util.Optional<TenantQueryModels.EditInput> editInput(String tenantCode) {
        return withPlatformTarget(QueryPurpose.EDIT, tenantCode,
            found -> found.map(new TenantQuerySourceReader()::readEditInput));
    }

    public TenantQueryModels.InitializationResults initializationResults(String tenantCode) {
        try { TenantCodeValidator.requireValid(tenantCode); }
        catch (IllegalArgumentException invalid) { throw new BusinessException(4001, "企业查询参数无效", HttpStatus.BAD_REQUEST); }
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()
            || !(authentication.getPrincipal() instanceof JwtUserPrincipal principal)) {
            throw new BusinessException(2007, "未登录", HttpStatus.UNAUTHORIZED);
        }
        boolean platform = !principal.isCrossTenant() && "system".equals(principal.tenantCode())
            && "system".equals(principal.homeTenantCode());
        // 会话类型只决定进入哪条鉴权链，两个签发范围均在查询事务内重核当前权限。
        if (platform) {
            return query(QueryPurpose.PLATFORM_INITIALIZATION, binding ->
                projectPlatformInitialization(binding, tenantCode.toUpperCase(Locale.ROOT)));
        }
        return query(QueryPurpose.HOME_INITIALIZATION, binding -> {
            var directory = binding.homeDirectory;
            if (!tenantCode.equals(directory.getTenantCode()) || !((TenantQueryAuthorizer.HomeScope) binding.permission).available()) {
                throw new BusinessException(3001, "无本企初始化结果查看权限", HttpStatus.FORBIDDEN);
            }
            return initializationResults(binding, TenantQueryTarget.fromLocked(binding, directory));
        });
    }

    private TenantQueryModels.InitializationResults projectPlatformInitialization(ReadBinding binding, String stableCode) {
        long owner = ((TenantQueryAuthorizer.PlatformScope) binding.permission).initializationReservationOwner();
        var rows = binding.session.getMapper(TenantQueryMapper.class).selectOwnedInitializationReservation(stableCode, owner);
        binding.requireCurrent();
        if (rows.isEmpty()) throw new BusinessException(3001, "无该企业创建结果查看权限", HttpStatus.FORBIDDEN);
        if (rows.size() != 1 || rows.getFirst() == null || rows.getFirst().failureRecorded() == null) throw sourceFailure();
        var reservation = rows.getFirst();
        return projectDetail(binding, stableCode, found -> {
            if ("PREPARING".equals(reservation.state()) && found.isEmpty()) {
                // 未提交创建没有企业组件事实。空表或已准备的物理对象不能作为失败或成功证据。
                var unknown = new TenantQuerySourceReader().decodeInitializationRows(List.of());
                var reason = reservation.failureRecorded() ? TenantQueryModels.SourceReason.INCOMPLETE
                    : TenantQueryModels.SourceReason.MISSING;
                var components = new java.util.EnumMap<TenantQueryModels.InitializationComponent, TenantQueryModels.InitializationResultItem>(
                    TenantQueryModels.InitializationComponent.class);
                unknown.components().forEach((code, item) -> components.put(code, initializationResultItem(item, null)));
                return new TenantQueryModels.InitializationResults(TenantQueryModels.SourceFact.unknown(reason), components);
            }
            if (!"COMPLETED".equals(reservation.state()) || found.isEmpty()) throw sourceFailure();
            return initializationResults(binding, found.get());
        });
    }

    private TenantQueryModels.InitializationResults initializationResults(ReadBinding binding, TenantQueryTarget target) {
        var reader = new TenantQuerySourceReader();
        var summary = reader.readInitializationSummary(target);
        binding.requireInitializationResultProjection();
        var mapper = binding.session.getMapper(TenantQueryMapper.class);
        var sources = reader.decodeFrozenInitializationSources(mapper.selectFrozenInitializationSources(target));
        var manualReportVersions = reader.manualReportSourceVersions(summary, sources, mapper, target);
        var retryTargets = initializationRetryTargets(binding, target, reader, mapper, summary);
        binding.requireCurrent();
        var components = new java.util.EnumMap<TenantQueryModels.InitializationComponent, TenantQueryModels.InitializationResultItem>(
            TenantQueryModels.InitializationComponent.class);
        summary.components().forEach((code, item) -> {
            var versions = switch (code) {
                case REPORT_TEMPLATES -> manualReportVersions;
                case ASSET_CATEGORIES, CARRY_FORWARD_RULES, VOUCHER_RULES, BUSINESS_VOUCHER_TEMPLATES,
                    VOUCHER_SUBJECT_MAPPINGS, VOUCHER_AUXILIARY_MAPPINGS ->
                    reader.manualPresetSourceVersions(summary, sources, mapper, target, code);
                default -> null;
            };
            if (versions == null) versions = reader.initializationSourceVersions(summary, code, sources);
            components.put(code, initializationResultItem(item, versions, retryTargets.get(code)));
        });
        binding.requireCurrent();
        return new TenantQueryModels.InitializationResults(summary.initialized(), components);
    }

    private static TenantQueryModels.InitializationResultItem initializationResultItem(TenantQueryModels.ComponentSummary item,
        List<TenantQueryModels.InitializationSourceVersion> versions) {
        return initializationResultItem(item, versions, null);
    }

    private static TenantQueryModels.InitializationResultItem initializationResultItem(TenantQueryModels.ComponentSummary item,
        List<TenantQueryModels.InitializationSourceVersion> versions, TenantQueryModels.InitializationRetryTarget retryTarget) {
        return new TenantQueryModels.InitializationResultItem(item.state(), item.objectCount(), item.failure(), item.executedAt(),
            versions, retryTarget);
    }

    private static Map<InitializationComponent, InitializationRetryTarget> initializationRetryTargets(ReadBinding binding, TenantQueryTarget target,
        TenantQuerySourceReader reader, TenantQueryMapper mapper, TenantQueryModels.InitializationSummary summary) {
        // 仅当前本企成员同时有查看权和重试权时读取失败证据，响应只投影组件和序号。
        if (binding.purpose != QueryPurpose.HOME_INITIALIZATION
            || !TenantStatus.enabled.name().equals(target.getDirectory().status())
            || !(binding.permission instanceof CurrentPlatformTenantQueryAuthorizer.CurrentHomeScope home)
            || !home.initializationRetryAvailable()) return Map.of();

        var targets = new EnumMap<InitializationComponent, InitializationRetryTarget>(InitializationComponent.class);
        var components = summary.components();
        // 只展示依赖已就绪的单项重试；独立重试不代写科目、年度或报表模板。
        for (var entry : components.entrySet()) {
            var component = entry.getKey();
            var current = entry.getValue();
            String sourceField = TenantInitializationFailure.sourceField(component);
            if (sourceField == null || current.state() != InitializationState.FAILED || current.sourceVersion() == null) continue;
            var reference = summary.componentReference(component);
            if (reference == null || reference.resultSeq() == Long.MAX_VALUE) continue;
            var locator = reader.decodeFrozenInitializationSources(mapper.selectInitializationFailureLocator(target, component)).path("locator");
            var original = TenantInitializationFailure.reference(locator, reference);
            if (original == null) continue;
            var receipt = reader.decodeFrozenInitializationSources(
                mapper.selectInitializationFailureProof(target, original.receiptPath(), sourceField));
            var source = TenantInitializationFailure.componentSource(component, original, receipt, current.sourceVersion());
            if (source != null && TenantInitializationFailure.prerequisites(component, components, source)
                == TenantInitializationFailure.Prerequisites.READY) {
                targets.put(component, new InitializationRetryTarget(component, Long.toString(reference.resultSeq())));
            }
        }
        return !targets.isEmpty() && home.revalidateInitializationRetry() ? targets : Map.of();
    }

    public TenantInitializationOperation.Result initializationOperation(String tenantCode, String requestKey, String actionValue) {
        try { TenantCodeValidator.requireValid(tenantCode); }
        catch (IllegalArgumentException invalid) { throw new BusinessException(4001, "初始化请求参数无效", HttpStatus.BAD_REQUEST); }
        String key = TenantInitializationOperation.requireRequestKey(requestKey);
        var action = TenantInitializationOperation.requireAction(actionValue);
        var purpose = action == TenantInitializationOperation.Action.MANUAL
            ? QueryPurpose.HOME_INITIALIZATION_MANUAL_OPERATION : QueryPurpose.HOME_INITIALIZATION_RETRY_OPERATION;
        try {
            return query(purpose, binding -> {
                var directory = binding.homeDirectory;
                if (!(binding.permission instanceof CurrentPlatformTenantQueryAuthorizer.CurrentHomeScope home)
                    || !tenantCode.equals(directory.getTenantCode()) || !home.available()) {
                    throw new BusinessException(3001, "无本企原初始化操作查看权限", HttpStatus.FORBIDDEN);
                }
                var target = TenantQueryTarget.fromLocked(binding, directory);
                String actor = Long.toString(home.getUserId());
                var mapper = binding.session.getMapper(TenantQueryMapper.class);
                var receipt = TenantInitializationOperation.readReceipt(
                    mapper.selectInitializationOperationReceipt(target, actor, key), actor, key, action);
                binding.requireCurrent();
                // 原结果只按该次操作读取，不使用当前组件的最大序号替代历史结果。
                var rows = receipt == null || receipt.status() == TenantInitializationOperation.Status.UNKNOWN
                    ? List.<TenantQueryModels.InitializationRow>of()
                    : mapper.selectInitializationOperationRows(target, receipt.operationId());
                binding.requireCurrent();
                return TenantInitializationOperation.readResult(key, action, receipt, rows);
            });
        } catch (TenantLifecycleFenceException | PersistenceException | org.springframework.dao.DataAccessException
            | org.springframework.transaction.TransactionException | QueryConflict unavailable) {
            throw TenantInitializationOperation.unavailable();
        } catch (BusinessException failure) {
            if (failure.code() == 1090) throw TenantInitializationOperation.unavailable();
            throw failure;
        }
    }

    public java.util.Optional<TenantQueryModels.ConfigInput> configInput(String tenantCode) {
        return withPlatformTarget(QueryPurpose.CONFIG, tenantCode,
            found -> found.map(new TenantQuerySourceReader()::readConfigInput));
    }

    public TenantQueryModels.CrossTargetPage crossTargetSearch(TenantQueryModels.CrossTargetFilter filter) {
        if (filter == null) throw new BusinessException(90130001, "目标企业搜索参数无效", HttpStatus.BAD_REQUEST);
        try {
            return query(QueryPurpose.CROSS_TARGET, binding -> {
                binding.requireCrossTargetModule();
                binding.requireCrossTargetFields();
                var rows = binding.session.getMapper(TenantQueryMapper.class).selectCrossTargetPage(filter, binding.homeDirectory.getId());
                binding.requireCurrent();
                var result = crossTargetPage(rows, filter, binding.homeDirectory.getId());
                binding.requireCrossTargetModule();
                binding.requireCrossTargetFields();
                return result;
            });
        } catch (QueryConflict changed) {
            throw new BusinessException(90130004, "查询状态已变化，请重试", HttpStatus.CONFLICT);
        } catch (com.fms.auth.CurrentTenantMemberReader.MembershipRevokedException revoked) {
            throw new BusinessException(90130002, "当前企业成员已失效", HttpStatus.FORBIDDEN);
        } catch (BusinessException failure) {
            if (failure.code() >= 90130001 && failure.code() <= 90130007) throw failure;
            if (failure.code() == 3001) throw new BusinessException(90130002, "无操作权限", HttpStatus.FORBIDDEN);
            throw new BusinessException(90130006, "目标企业来源暂不可核，请稍后重试", HttpStatus.SERVICE_UNAVAILABLE);
        } catch (IllegalStateException | PersistenceException | org.springframework.dao.DataAccessException failure) {
            throw new BusinessException(90130006, "目标企业来源暂不可核，请稍后重试", HttpStatus.SERVICE_UNAVAILABLE);
        }
    }

    private static TenantQueryModels.CrossTargetPage crossTargetPage(List<TenantQueryModels.CrossTargetRow> rows,
            TenantQueryModels.CrossTargetFilter filter, Long homeTenantId) {
        if (rows == null || rows.isEmpty() || rows.getFirst() == null || rows.getFirst().total() == null
            || rows.getFirst().total() < 0) throw sourceFailure();
        long total = rows.getFirst().total();
        int expected = (int) Math.min(filter.pageSize(), Math.max(0, total - filter.offset()));
        if (rows.size() != Math.max(1, expected)) throw sourceFailure();
        var result = new java.util.ArrayList<TenantQueryModels.CrossTarget>();
        var ids = new java.util.HashSet<Long>();
        for (var row : rows) {
            if (row == null || !Integer.valueOf(0).equals(row.inconsistent()) || !Long.valueOf(total).equals(row.total())) throw sourceFailure();
            if (expected == 0) {
                if (row.targetTenantId() != null || row.tenantCode() != null || row.tenantName() != null) throw sourceFailure();
            } else {
                if (row.targetTenantId() == null || row.targetTenantId() <= 0 || homeTenantId.equals(row.targetTenantId())
                    || row.tenantName() == null || !ids.add(row.targetTenantId())) throw sourceFailure();
                try { TenantCodeValidator.requireValid(row.tenantCode()); }
                catch (IllegalArgumentException invalid) { throw sourceFailure(); }
                result.add(new TenantQueryModels.CrossTarget(Long.toString(row.targetTenantId()), row.tenantCode(), row.tenantName()));
            }
        }
        return new TenantQueryModels.CrossTargetPage(result, Long.toString(total), filter.page(), filter.pageSize());
    }

    private static TenantQueryModels.BasicInformation basicInformation(TenantQueryTarget target) {
        var directory = target.getDirectory();
        return new TenantQueryModels.BasicInformation(Long.toString(directory.id()), directory.tenantCode(),
            directory.tenantName(), directory.shortName(), directory.status(),
            directory.createTime().atOffset(java.time.ZoneOffset.ofHours(8)).toString(),
            directory.updateTime().atOffset(java.time.ZoneOffset.ofHours(8)).toString());
    }

    TenantQueryModels.MemberCountFact memberCount(TenantQueryTarget target) {
        return Objects.requireNonNull(target).readMemberCount(this);
    }

    <T> T withPlatformDetail(String tenantCode, Function<java.util.Optional<TenantQueryTarget>, T> projection) {
        return withPlatformTarget(QueryPurpose.DETAIL, tenantCode, projection);
    }

    private <T> T withPlatformTarget(QueryPurpose purpose, String tenantCode, Function<java.util.Optional<TenantQueryTarget>, T> projection) {
        try { TenantCodeValidator.requireValid(tenantCode); }
        catch (IllegalArgumentException invalid) { throw new BusinessException(4001, "企业查询参数无效", HttpStatus.BAD_REQUEST); }
        Objects.requireNonNull(projection);
        String stableCode = tenantCode.toUpperCase(Locale.ROOT);
        return query(purpose, binding -> projectDetail(binding, stableCode, projection));
    }

    <T> T withPlatformPage(TenantQueryModels.PageFilter filter, Function<PlatformPage, T> projection) {
        if (filter == null) throw new BusinessException(4001, "企业查询参数无效", HttpStatus.BAD_REQUEST);
        Objects.requireNonNull(projection);
        return query(QueryPurpose.PAGE, binding -> projectPage(binding, filter, projection));
    }

    private <T> T query(QueryPurpose purpose, Function<ReadBinding, T> read) {
        for (int attempt = 0; attempt < 2; attempt++) {
            requireCleanEntry();
            try {
                return contexts.execute(transaction, status -> project(purpose, read));
            } catch (ReplanRequired | CurrentPlatformTenantQueryAuthorizer.RoleReferencesChanged changed) {
                if (changed.getSuppressed().length != 0) throw new IllegalStateException("企业查询清理失败，不能重试", changed);
                requireCleanEntry();
                if (purpose == QueryPurpose.EXPORT || attempt == 1) throw new QueryConflict("企业目录已变化，请重新查询", changed);
            }
        }
        throw new IllegalStateException("企业查询尝试次数无效");
    }

    private <T> T project(QueryPurpose purpose, Function<ReadBinding, T> read) {
        try (var phase = contexts.requireCurrent()) {
            SqlSession session = null;
            try {
                requireFactory();
                Object existing = TransactionSynchronizationManager.getResource(factory);
                if (existing != null && (!(existing instanceof SqlSessionHolder holder)
                    || !holder.isSynchronizedWithTransaction() || holder.getExecutorType() != ExecutorType.SIMPLE
                    || holder.getSqlSession() == null)) throw new IllegalStateException("企业查询主会话不是同步SIMPLE会话");
                session = SqlSessionUtils.getSqlSession(factory, ExecutorType.SIMPLE, null);
                requireSession(session, phase);
                if (purpose.homeAction() != null) {
                    try (var locator = purpose == QueryPurpose.CROSS_TARGET
                            ? authorizer.locateCrossTargetHome(contexts, factory) : authorizer.locateHome(contexts, factory)) {
                        var home = lockHomeDirectory(session, phase, locator);
                        requireSession(session, phase);
                        if ((purpose == QueryPurpose.THEME || purpose == QueryPurpose.HOME_INITIALIZATION)
                            && !TenantStatus.enabled.name().equals(home.getStatus())) {
                            throw new BusinessException(3001, "当前企业不可用", HttpStatus.FORBIDDEN);
                        }
                        try (var permission = switch (purpose.homeAction()) {
                            case CROSS_TARGET_SEARCH -> authorizer.openCrossTargetSearch(locator, home.getId(), home.getTenantCode());
                            case SUMMARY -> authorizer.openHomeSummary(locator, home.getId(), home.getTenantCode());
                            case THEME -> authorizer.openHomeTheme(locator, home.getId(), home.getTenantCode());
                            case INITIALIZATION_RESULTS -> authorizer.openHomeInitializationResults(locator, home.getId(), home.getTenantCode());
                            case MANUAL_INITIALIZATION_OPERATION, RETRY_INITIALIZATION_OPERATION ->
                                ((CurrentPlatformTenantQueryAuthorizer) authorizer).openHomeInitializationOperation(
                                    locator, home.getId(), home.getTenantCode(), purpose.homeAction());
                        }) {
                            return projectBound(session, phase, permission, purpose, home, read);
                        }
                    }
                }
                try (var permission = Objects.requireNonNull(authorizer.openPlatformRead(purpose.platformAction()))) {
                    return projectBound(session, phase, permission, purpose, null, read);
                }
            } finally {
                if (session != null) SqlSessionUtils.closeSqlSession(session, factory);
            }
        }
    }

    private <T> T projectBound(SqlSession session, PrimaryTransactionContexts.CurrentTransaction phase,
            TenantQueryAuthorizer.ReadScope permission, QueryPurpose purpose, TenantDirectoryRow home,
            Function<ReadBinding, T> read) {
        try (var grant = purpose == QueryPurpose.CROSS_TARGET
                ? ((TrustedTenantAccess) authorizer).requireCurrent("cross:manage", TrustedTenantAccess.AccessMode.READ) : null) {
            var binding = new ReadBinding(phase, permission, session, purpose, home, grant);
            try {
                T result = read.apply(binding);
                binding.requireCurrent();
                if (grant == null) permission.revalidate(); else grant.revalidate();
                if (binding.crossTargetModule != null) binding.requireCrossTargetModule();
                binding.requireCurrent();
                return result;
            } finally {
                binding.open = false;
            }
        }
    }

    private void requireSession(SqlSession session, PrimaryTransactionContexts.CurrentTransaction phase) {
        requireFactory();
        Object resource = TransactionSynchronizationManager.getResource(factory);
        if (!(resource instanceof SqlSessionHolder holder) || holder.getSqlSession() != session
            || !holder.isSynchronizedWithTransaction() || holder.getExecutorType() != ExecutorType.SIMPLE
            || session.getConfiguration() != configuration) throw new IllegalStateException("企业查询原会话绑定无效");
        phase.assertBound(session.getConnection());
    }

    private TenantDirectoryRow lockHomeDirectory(SqlSession session, PrimaryTransactionContexts.CurrentTransaction phase,
            CurrentPlatformTenantQueryAuthorizer.HomeLocator locator) {
        requireSession(session, phase);
        String home = locator.tenantCode();
        var mapper = session.getMapper(TenantQueryMapper.class);
        var rows = mapper.selectDirectoryByStableCode(home.toUpperCase(Locale.ROOT));
        requireSession(session, phase);
        locator.tenantCode();
        if (rows == null || rows.size() != 1 || rows.getFirst() == null || rows.getFirst().total() != 1) {
            throw new TenantLifecycleFenceException("本人归属企业目录缺失或重复");
        }
        var candidate = TenantQueryModels.DirectorySnapshot.fromCandidate(rows.getFirst());
        if (!home.equals(candidate.tenantCode())) throw new TenantLifecycleFenceException("本人归属企业编码与目录不一致");
        var row = mapper.lockKnownDirectoryForRead(candidate.id(), candidate.tenantCode());
        requireSession(session, phase);
        locator.tenantCode();
        var locked = TenantQueryModels.DirectorySnapshot.fromLocked(row);
        if (!candidate.id().equals(locked.id()) || !candidate.tenantCode().equals(locked.tenantCode())) {
            throw new TenantLifecycleFenceException("本人归属企业锁后身份变化");
        }
        if (!candidate.equals(locked)) throw new ReplanRequired();
        return row;
    }

    private <T> T projectPage(ReadBinding binding, TenantQueryModels.PageFilter filter, Function<PlatformPage, T> projection) {
        var rows = binding.session.getMapper(TenantQueryMapper.class).findDirectoryPage(filter);
        binding.requireCurrent();
        var candidates = requirePage(rows, filter);
        var orderedLocks = candidates.stream().sorted(Comparator.comparing(
            row -> row.tenantCode().toUpperCase(Locale.ROOT))).toList();
        var locked = new HashMap<Long, TenantQueryTarget>();
        for (var candidate : orderedLocks) locked.put(candidate.id(), lockTarget(binding, candidate));
        var targets = candidates.stream().map(row -> locked.get(row.id())).toList();
        binding.permission.revalidate();
        binding.requireCurrent();
        return projection.apply(new PlatformPage(binding, rows.getFirst().total(), filter, targets));
    }

    private <T> T projectDetail(ReadBinding binding, String stableCode,
            Function<java.util.Optional<TenantQueryTarget>, T> projection) {
        var rows = binding.session.getMapper(TenantQueryMapper.class).selectDirectoryByStableCode(stableCode);
        binding.requireCurrent();
        if (rows == null || rows.size() > 1) throw new TenantLifecycleFenceException("企业详情定位结果缺失或重复");
        TenantQueryTarget target = null;
        if (!rows.isEmpty()) {
            if (rows.getFirst() == null || rows.getFirst().total() != 1) throw new TenantLifecycleFenceException("企业详情定位结果无效");
            var candidate = TenantQueryModels.DirectorySnapshot.fromCandidate(rows.getFirst());
            if (!stableCode.equals(candidate.tenantCode().toUpperCase(Locale.ROOT))) {
                throw new TenantLifecycleFenceException("企业详情定位编码不一致");
            }
            target = lockTarget(binding, candidate);
        }
        binding.permission.revalidate();
        binding.requireCurrent();
        return projection.apply(java.util.Optional.ofNullable(target));
    }

    private TenantQueryTarget lockTarget(ReadBinding binding, TenantQueryModels.DirectorySnapshot candidate) {
        binding.requireCurrent();
        var row = binding.session.getMapper(TenantQueryMapper.class).lockKnownDirectoryForRead(candidate.id(), candidate.tenantCode());
        binding.requireCurrent();
        var snapshot = TenantQueryModels.DirectorySnapshot.fromLocked(row);
        if (!Objects.equals(candidate.id(), snapshot.id()) || !Objects.equals(candidate.tenantCode(), snapshot.tenantCode())) {
            throw new TenantLifecycleFenceException("企业查询锁后身份不一致");
        }
        if (!candidate.equals(snapshot)) throw new ReplanRequired();
        return TenantQueryTarget.fromLocked(binding, row);
    }

    private List<TenantQueryModels.DirectorySnapshot> requirePage(
            List<TenantQueryModels.DirectoryPageRow> rows, TenantQueryModels.PageFilter filter) {
        return requirePage(rows, filter.offset(), filter.pageSize());
    }

    private List<TenantQueryModels.DirectorySnapshot> requirePage(
            List<TenantQueryModels.DirectoryPageRow> rows, long offset, int limit) {
        if (rows == null || rows.isEmpty() || rows.getFirst() == null) {
            throw new TenantLifecycleFenceException("企业目录分页结果缺失");
        }
        long total = rows.getFirst().total();
        long expected = Math.min(limit, Math.max(0, total - offset));
        if (expected == 0) {
            var row = rows.getFirst();
            if (rows.size() != 1 || row.id() != null || row.tenantCode() != null || row.tenantName() != null
                || row.shortName() != null || row.status() != null || row.createTime() != null || row.updateTime() != null) {
                throw new TenantLifecycleFenceException("企业目录空页投影无效");
            }
            return List.of();
        }
        if (rows.size() != expected) throw new TenantLifecycleFenceException("企业目录页记录不完整");
        var ids = new HashSet<Long>();
        var codes = new HashSet<String>();
        var candidates = new ArrayList<TenantQueryModels.DirectorySnapshot>();
        for (var row : rows) {
            if (row == null || row.total() != total) throw new TenantLifecycleFenceException("企业目录分页总数不一致");
            var candidate = TenantQueryModels.DirectorySnapshot.fromCandidate(row);
            if (!ids.add(candidate.id()) || !codes.add(candidate.tenantCode().toUpperCase(Locale.ROOT))) {
                throw new TenantLifecycleFenceException("企业目录分页身份重复");
            }
            candidates.add(candidate);
        }
        return List.copyOf(candidates);
    }

    private boolean sameSource(DataSource candidate) {
        return candidate == source || candidate instanceof TransactionAwareDataSourceProxy proxy
            && proxy.getTargetDataSource() == source;
    }

    private void requireFactory() {
        if (factory.getConfiguration() != configuration || configuration.getEnvironment() != environment
            || !sameSource(environment.getDataSource())
            || !(environment.getTransactionFactory() instanceof SpringManagedTransactionFactory)) {
            throw new IllegalStateException("企业查询原会话工厂配置已变化");
        }
    }

    private void requireCleanEntry() {
        requireFactory();
        if (TransactionSynchronizationManager.isActualTransactionActive()
            || TransactionSynchronizationManager.isSynchronizationActive()
            || TransactionSynchronizationManager.hasResource(source)
            || TransactionSynchronizationManager.hasResource(factory)) {
            throw new IllegalStateException("企业查询必须从无外部事务或会话的入口执行");
        }
    }

    private enum QueryPurpose {
        PAGE, DETAIL, EXPORT, EDIT, CONFIG, SELF, SELF_ACCESS, THEME, CROSS_TARGET,
        HOME_INITIALIZATION, PLATFORM_INITIALIZATION, HOME_INITIALIZATION_MANUAL_OPERATION, HOME_INITIALIZATION_RETRY_OPERATION;

        TenantQueryAuthorizer.HomeRead homeAction() {
            return switch (this) {
                case SELF, SELF_ACCESS -> TenantQueryAuthorizer.HomeRead.SUMMARY;
                case THEME -> TenantQueryAuthorizer.HomeRead.THEME;
                case CROSS_TARGET -> TenantQueryAuthorizer.HomeRead.CROSS_TARGET_SEARCH;
                case HOME_INITIALIZATION -> TenantQueryAuthorizer.HomeRead.INITIALIZATION_RESULTS;
                case HOME_INITIALIZATION_MANUAL_OPERATION -> TenantQueryAuthorizer.HomeRead.MANUAL_INITIALIZATION_OPERATION;
                case HOME_INITIALIZATION_RETRY_OPERATION -> TenantQueryAuthorizer.HomeRead.RETRY_INITIALIZATION_OPERATION;
                default -> null;
            };
        }

        TenantQueryAuthorizer.PlatformRead platformAction() {
            return switch (this) {
                case PAGE, DETAIL -> TenantQueryAuthorizer.PlatformRead.VIEW;
                case EXPORT -> TenantQueryAuthorizer.PlatformRead.EXPORT;
                case EDIT -> TenantQueryAuthorizer.PlatformRead.EDIT;
                case CONFIG -> TenantQueryAuthorizer.PlatformRead.CONFIG;
                case PLATFORM_INITIALIZATION -> TenantQueryAuthorizer.PlatformRead.INITIALIZATION_RESULTS;
                default -> throw new IllegalStateException("本企窗口不签平台动作");
            };
        }
    }

    final class ReadBinding {
        private final QueryPurpose purpose;
        private final PrimaryTransactionContexts.CurrentTransaction phase;
        private final TenantQueryAuthorizer.ReadScope permission;
        private final TrustedTenantAccess.TenantGrant tenantGrant;
        private final TenantDirectoryRow homeDirectory;
        private final SqlSession session;
        private final SqlSessionHolder holder;
        private final Connection connection;
        private volatile boolean open = true;
        private volatile boolean invalid;
        private volatile boolean sourceUnavailable;
        private TenantModuleAvailability crossTargetModule;

        private ReadBinding(PrimaryTransactionContexts.CurrentTransaction phase,
                            TenantQueryAuthorizer.ReadScope permission, SqlSession session, QueryPurpose purpose,
                            TenantDirectoryRow homeDirectory, TrustedTenantAccess.TenantGrant tenantGrant) {
            this.purpose = purpose;
            this.homeDirectory = homeDirectory;
            this.phase = phase;
            this.permission = permission;
            this.tenantGrant = tenantGrant;
            this.session = session;
            Object resource = TransactionSynchronizationManager.getResource(factory);
            if (!(resource instanceof SqlSessionHolder original)) throw new IllegalStateException("企业查询主会话缺失");
            holder = original;
            connection = session.getConnection();
            requireCurrent();
        }

        void requireCurrent() {
            try {
                if (!open || invalid) throw new IllegalStateException("企业查询投影窗口已失效");
                phase.assertBound(connection);
                requireFactory();
                if (TransactionSynchronizationManager.getResource(factory) != holder
                    || holder.getSqlSession() != session || !holder.isSynchronizedWithTransaction()
                    || holder.getExecutorType() != ExecutorType.SIMPLE || session.getConfiguration() != configuration) {
                    throw new IllegalStateException("企业查询原会话绑定已变化");
                }
                phase.assertBound(session.getConnection());
                permission.assertBound(connection);
                if (purpose.homeAction() != null) {
                    if (!(permission instanceof TenantQueryAuthorizer.HomeScope home)) throw new IllegalStateException("本企查询缺少原签发范围");
                    home.requirePurpose(purpose.homeAction());
                    if (purpose == QueryPurpose.CROSS_TARGET && (tenantGrant == null
                        || !(permission instanceof CurrentPlatformTenantQueryAuthorizer.CurrentHomeScope currentHome)
                        || !homeDirectory.getId().toString().equals(tenantGrant.tenantId())
                        || !homeDirectory.getTenantCode().equals(tenantGrant.tenantCode())
                        || !"USER".equals(tenantGrant.subjectType())
                        || !currentHome.getUserId().toString().equals(tenantGrant.subjectId()))) {
                        throw new IllegalStateException("目标搜索缺少原当前成员的共享读取授权");
                    }
                } else {
                    if (!(permission instanceof TenantQueryAuthorizer.PlatformScope platform)) {
                        throw new IllegalStateException("平台查询缺少原签发动作范围");
                    }
                    platform.requireAction(purpose.platformAction());
                }
            } catch (CurrentPlatformTenantQueryAuthorizer.RoleReferencesChanged changed) { throw changed; }
            catch (RuntimeException | Error failure) {
                invalid = true;
                throw failure;
            }
            if (sourceUnavailable) throw sourceFailure();
        }

        TenantQueryModels.MemberCountFact readMemberCount(TenantQueryService owner, TenantQueryTarget target) {
            requirePlatformSource();
            if (owner != TenantQueryService.this) {
                invalid = true;
                throw new IllegalStateException("企业人数目标不属于当前查询服务");
            }
            try {
                var result = session.getMapper(TenantQueryMapper.class).countMembers(target);
                if (result == null) sourceUnavailable = true;
                return result;
            } catch (PersistenceException failure) {
                sourceUnavailable = true;
                throw sourceFailure();
            } finally {
                requireCurrent();
            }
        }

        TenantQueryModels.InitializationSummary readInitializationSummary(TenantQuerySourceReader reader, TenantQueryTarget target) {
            requireInitializationRead();
            try {
                var values = reader.decodeInitializationRows(session.getMapper(TenantQueryMapper.class).selectCurrentInitializationRows(target));
                return TenantQueryModels.InitializationSummary.fromRead(this, target, values);
            } catch (RuntimeException failure) {
                sourceUnavailable = true;
                throw sourceFailure();
            } finally { requireCurrent(); }
        }

        void requireInitializationRead() {
            requireCurrent();
            if (purpose != QueryPurpose.HOME_INITIALIZATION && purpose != QueryPurpose.PLATFORM_INITIALIZATION) {
                requirePlatformSource();
            }
        }

        void requireInitializationResultProjection() {
            requireCurrent();
            if (purpose != QueryPurpose.HOME_INITIALIZATION && purpose != QueryPurpose.PLATFORM_INITIALIZATION) {
                invalid = true;
                throw sourceFailure();
            }
        }

        void requireInitializationRetryProjection() {
            requireCurrent();
            if (purpose != QueryPurpose.HOME_INITIALIZATION
                || !(permission instanceof CurrentPlatformTenantQueryAuthorizer.CurrentHomeScope home)
                || !home.initializationRetryAvailable()) throw sourceFailure();
        }

        void requireInitializationOperationRead() {
            requireCurrent();
            if (purpose != QueryPurpose.HOME_INITIALIZATION_MANUAL_OPERATION
                && purpose != QueryPurpose.HOME_INITIALIZATION_RETRY_OPERATION) {
                invalid = true;
                throw TenantInitializationOperation.unavailable();
            }
        }

        TenantQueryModels.AdministratorSummary readAdministrator(TenantQuerySourceReader reader, TenantQueryTarget target,
                TenantQueryModels.InitializationSummary summary) {
            requireCurrent();
            requireAdministratorRead();
            if (summary == null || !summary.belongsTo(this, target)) {
                invalid = true;
                throw new IllegalStateException("管理员初始化事实不属于当前窗口及目标");
            }
            var reference = summary.administrator();
            if (reference == null) {
                var state = summary.components().get(TenantQueryModels.InitializationComponent.ADMIN_USER).state();
                return new TenantQueryModels.AdministratorSummary(TenantQueryModels.AdministratorState.UNKNOWN, null,
                    state == TenantQueryModels.InitializationState.UNKNOWN ? TenantQueryModels.SourceReason.MISSING : TenantQueryModels.SourceReason.INCOMPLETE);
            }
            try {
                return reader.decodeAdministratorRows(session.getMapper(TenantQueryMapper.class).selectInitialAdministratorRows(target, summary), reference.userId());
            } catch (RuntimeException failure) {
                sourceUnavailable = true;
                throw sourceFailure();
            } finally { requireCurrent(); }
        }

        void requirePlatformSource() {
            requireCurrent();
            if (purpose != QueryPurpose.PAGE && purpose != QueryPurpose.DETAIL) {
                invalid = true;
                throw new IllegalStateException("本企信息窗口不能读取平台用户或初始化资料");
            }
        }

        void requireAdministratorRead() {
            requireCurrent();
            if (purpose != QueryPurpose.DETAIL) {
                invalid = true;
                throw new IllegalStateException("管理员个人资料仅能在平台详情窗口读取");
            }
        }

        TenantQueryModels.TenantConfiguration readConfiguration(TenantQuerySourceReader reader, TenantQueryTarget target) {
            requireCurrent();
            if (purpose != QueryPurpose.PAGE && purpose != QueryPurpose.DETAIL && purpose != QueryPurpose.SELF
                && purpose != QueryPurpose.EXPORT) {
                invalid = true;
                throw new IllegalStateException("预填窗口不能读取通用配置响应");
            }
            try {
                return reader.decodeConfigurationRows(session.getMapper(TenantQueryMapper.class).selectConfigurationRows(target));
            } catch (RuntimeException failure) {
                sourceUnavailable = true;
                throw sourceFailure();
            } finally {
                requireCurrent();
            }
        }

        void assertModuleConsumer(PrimaryTransactionContexts.CurrentTransaction consumer, Connection expected) {
            assertBound(expected);
            try {
                if (consumer == null) throw new IllegalStateException("模块消费缺少原事务上下文");
                consumer.assertBound(expected);
            } catch (RuntimeException | Error failure) { invalid = true; throw failure; }
            requireCurrent();
        }

        TenantModuleAvailability.Snapshot readModuleSnapshot(TenantQuerySourceReader reader, TenantQueryTarget target,
                TenantQueryModels.ModuleCode module, PrimaryTransactionContexts.CurrentTransaction consumer) {
            requireCurrent();
            try {
                if (module == null || consumer == null) throw new IllegalStateException("模块读取缺少封闭模块或原事务");
                consumer.assertBound(connection);
            } catch (RuntimeException | Error failure) { invalid = true; throw failure; }
            try {
                var configuration = reader.decodeConfigurationRows(session.getMapper(TenantQueryMapper.class).selectConfigurationRows(target));
                if (configuration.state() != TenantQueryModels.SourceState.KNOWN
                    || configuration.value().modules().state() != TenantQueryModels.SourceState.KNOWN
                    || configuration.value().configRevision().state() != TenantQueryModels.SourceState.KNOWN) throw sourceFailure();
                return new TenantModuleAvailability.Snapshot(configuration.value().modules().value().modules().get(module),
                    configuration.value().configRevision().value());
            } catch (RuntimeException failure) {
                sourceUnavailable = true;
                throw sourceFailure();
            } finally { requireCurrent(); }
        }

        void rejectModuleSnapshot() {
            requireCurrent();
            sourceUnavailable = true;
            throw sourceFailure();
        }

        void rejectModuleUse() {
            requireCurrent();
            invalid = true;
            throw new IllegalStateException("模块消费不属于原企业及封闭模块");
        }

        void requireThemeSource() {
            requirePurpose(QueryPurpose.THEME);
        }

        void requireCrossTargetModule() {
            requirePurpose(QueryPurpose.CROSS_TARGET);
            if (crossTargetModule == null) {
                crossTargetModule = new TenantQuerySourceReader().readModuleAvailability(TenantQueryModels.ModuleCode.crossTenantAuth,
                    TenantQueryTarget.fromLocked(this, homeDirectory), phase);
            }
            if (!crossTargetModule.enabledFor(homeDirectory.getId(), homeDirectory.getTenantCode(),
                    TenantQueryModels.ModuleCode.crossTenantAuth, phase, connection)) {
                throw new BusinessException(90130005, "跨企业授权模块未启用", HttpStatus.CONFLICT);
            }
        }

        void requireCrossTargetFields() {
            requirePurpose(QueryPurpose.CROSS_TARGET);
            if (!(permission instanceof CurrentPlatformTenantQueryAuthorizer.CurrentHomeScope home)) {
                throw new IllegalStateException("目标搜索缺少本人企业范围");
            }
            // 13目标搜索仅返回固定的企业ID、编码、名称；其普通字段不走敏感字段四级规则。
            home.requireCrossTargetAll();
            requireCurrent();
        }

        TenantQueryModels.EditInput readEditInput(TenantQuerySourceReader reader, TenantQueryTarget target) {
            requirePurpose(QueryPurpose.EDIT);
            try {
                return reader.decodeEditInputRows(session.getMapper(TenantQueryMapper.class).selectConfigurationRows(target), target.getDirectory());
            } catch (RuntimeException failure) {
                sourceUnavailable = true;
                throw sourceFailure();
            } finally { requireCurrent(); }
        }

        TenantQueryModels.ConfigInput readConfigInput(TenantQuerySourceReader reader, TenantQueryTarget target) {
            requirePurpose(QueryPurpose.CONFIG);
            try {
                return reader.decodeConfigInputRows(session.getMapper(TenantQueryMapper.class).selectConfigurationRows(target));
            } catch (RuntimeException failure) {
                sourceUnavailable = true;
                throw sourceFailure();
            } finally { requireCurrent(); }
        }

        private void requirePurpose(QueryPurpose expected) {
            requireCurrent();
            if (purpose != expected) {
                invalid = true;
                throw new IllegalStateException("企业预填与原签发用途不一致");
            }
        }

        void assertBound(Connection expected) {
            requireCurrent();
            try {
                phase.assertBound(expected);
                permission.assertBound(expected);
            } catch (RuntimeException | Error failure) {
                invalid = true;
                throw failure;
            }
            requireCurrent();
        }
    }

    @JsonIgnoreType
    @JsonAutoDetect(fieldVisibility = JsonAutoDetect.Visibility.NONE, getterVisibility = JsonAutoDetect.Visibility.NONE,
        isGetterVisibility = JsonAutoDetect.Visibility.NONE, creatorVisibility = JsonAutoDetect.Visibility.NONE)
    static final class PlatformPage {
        private final ReadBinding binding;
        private final long total;
        private final TenantQueryModels.PageFilter filter;
        private final List<TenantQueryTarget> targets;

        private PlatformPage(ReadBinding binding, long total, TenantQueryModels.PageFilter filter, List<TenantQueryTarget> targets) {
            this.binding = binding;
            this.total = total;
            this.filter = filter;
            this.targets = List.copyOf(targets);
        }
        long total() { binding.requireCurrent(); return total; }
        int page() { binding.requireCurrent(); return filter.page(); }
        int pageSize() { binding.requireCurrent(); return filter.pageSize(); }
        List<TenantQueryTarget> targets() { binding.requireCurrent(); return targets; }
    }

    private static BusinessException sourceFailure() {
        return new BusinessException(1090, "企业查询来源暂不可核，请稍后重试", HttpStatus.SERVICE_UNAVAILABLE);
    }

    private static final class ReplanRequired extends RuntimeException {}
    static final class QueryConflict extends IllegalStateException {
        private QueryConflict(String message, Throwable cause) { super(message, cause); }
    }
}
