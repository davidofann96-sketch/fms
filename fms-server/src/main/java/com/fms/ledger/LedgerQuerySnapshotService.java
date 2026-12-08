package com.fms.ledger;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fms.audit.TenantBusinessAuditWriter;
import com.fms.auth.CurrentTenantFieldPermissionReader;
import com.fms.auth.FieldAccessLevel;
import com.fms.auth.PrimaryTransactionContexts;
import com.fms.auth.RoleFieldPermissionPolicy;
import com.fms.common.exception.BusinessException;
import com.fms.initialbalance.InitialBalanceService.LedgerOpening;
import com.fms.security.JwtUserPrincipal;
import com.fms.security.PermissionService;
import com.fms.role.DataScope;
import com.fms.subject.AccountingSubjectService.JournalAccountKind;
import com.fms.tenant.TenantTableRouteService;
import com.fms.tenant.TenantTableRouteService.AccountingBusinessAction;
import com.fms.voucher.VoucherCoreRow;
import com.fms.voucher.VoucherService.LedgerSourceFacts;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.YearMonth;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 原09查询的短时内存快照。SQL范围关闭后发布，消费时重新读取当前资格与原来源。 */
@Service
public final class LedgerQuerySnapshotService {
    private static final int SNAPSHOT_BYTES = 16 * 1024 * 1024;
    private static final long CACHE_BYTES = 64L * 1024 * 1024;
    private static final String SUBJECT_PARENTS = "_subjectParents";
    private static final String BALANCE_FACTS = "_balanceFacts";
    private static final List<String> BALANCE_SUM_FIELDS = List.of("openingDebit", "openingCredit", "periodDebit", "periodCredit",
        "yearToDateDebit", "yearToDateCredit");
    private static final Set<String> ENTRY_AMOUNTS = Set.of("debitAmount", "creditAmount");
    private static final Set<String> AMOUNT_DERIVATIONS = Set.of("balanced", "openingDirection", "closingDirection", "balanceDirection");
    private static final Set<String> UNATTRIBUTED_BALANCES = Set.of("openingBalance", "openingDebit", "openingCredit",
        "openingDebitTotal", "openingCreditTotal", "closingBalance", "closingDebit", "closingCredit",
        "closingDebitTotal", "closingCreditTotal", "balance", "yearDebit", "yearCredit", "yearToDateDebit",
        "yearToDateCredit", "yearToDateDebitTotal", "yearToDateCreditTotal", "periodDifference");
    private static final Set<String> AMOUNTS = Set.of("openingDebit", "openingCredit", "periodDebit", "periodCredit",
        "closingDebit", "closingCredit", "openingBalance", "closingBalance", "yearDebit", "yearCredit",
        "debitAmount", "creditAmount", "debitAmountText", "creditAmountText", "debit", "credit",
        "balance", "openingDebitTotal", "openingCreditTotal", "periodDebitTotal",
        "periodCreditTotal", "closingDebitTotal", "closingCreditTotal", "yearToDateDebit", "yearToDateCredit", "periodDifference",
        "yearToDateDebitTotal", "yearToDateCreditTotal", "totalDebit", "totalCredit");
    private final LedgerService ledgers;
    private final PermissionService permissions;
    private final CurrentTenantFieldPermissionReader fields;
    private final SqlSessionTemplate sessions;
    private final PrimaryTransactionContexts contexts;
    private final com.fms.tenant.TenantTransactionWriteLock queryLocks;
    private final TransactionTemplate readTransaction;
    private final ObjectMapper json;
    private TenantTableRouteService auditRoutes;
    private TenantBusinessAuditWriter businessAuditWriter;
    private final SecureRandom random = new SecureRandom();
    private final byte[] cursorKey = new byte[32];
    private final Map<String, CachedSnapshot> snapshots = new LinkedHashMap<>();
    private long retainedBytes;

    public LedgerQuerySnapshotService(LedgerService ledgers, PermissionService permissions,
        CurrentTenantFieldPermissionReader fields, SqlSessionTemplate sessions, PrimaryTransactionContexts contexts,
        PlatformTransactionManager manager, ObjectMapper json, com.fms.tenant.TenantTransactionWriteLock queryLocks) {
        this.ledgers = ledgers; this.permissions = permissions; this.fields = fields; this.sessions = sessions;
        this.contexts = contexts; this.queryLocks = queryLocks;
        this.json = json.copy().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
        // 查询需要在同一主库事务中保留生命周期、角色和字段规则的共享锁。
        this.readTransaction = new TransactionTemplate(manager);
        this.readTransaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        random.nextBytes(cursorKey);
    }

    @Autowired
    void bindReadAudit(TenantTableRouteService routes, TenantBusinessAuditWriter writer) {
        this.auditRoutes = routes;
        this.businessAuditWriter = writer;
    }

    enum Kind {
        BALANCE(AccountingBusinessAction.LEDGER_BALANCE_VIEW, "ledger:balance_view"),
        GENERAL(AccountingBusinessAction.LEDGER_GENERAL_VIEW, "ledger:general_view"),
        DETAIL(AccountingBusinessAction.LEDGER_DETAIL_VIEW, "ledger:detail_view"),
        JOURNAL(AccountingBusinessAction.LEDGER_JOURNAL_VIEW, "ledger:journal_view");
        private final AccountingBusinessAction action;
        private final String permission;
        Kind(AccountingBusinessAction action, String permission) { this.action = action; this.permission = permission; }
        AccountingBusinessAction action() { return action; }
    }

    enum FilterOption { PERIODS, SUBJECTS, DIMENSIONS, VALUES, GROUPS }

    ObjectNode filterOptions(String ledgerType, Map<String, String> parameters) {
        Kind kind = kind(ledgerType);
        Identity actor = identity();
        if (parameters.get("tenantCode") != null && !actor.tenantCode().equals(parameters.get("tenantCode"))) throw forbidden();
        String businessYear = parameters.get("businessYear");
        if (businessYear == null || !businessYear.matches("[0-9]{4}") || Integer.parseInt(businessYear) < 1) {
            throw invalid("账簿筛选须提供四位业务年度");
        }
        FilterOption option;
        try { option = FilterOption.valueOf(parameters.get("option")); }
        catch (IllegalArgumentException | NullPointerException invalid) { throw invalid("账簿筛选选项类型无效"); }
        String dimension = parameters.get("dimensionCode");
        boolean dimensionRequired = option == FilterOption.VALUES || option == FilterOption.GROUPS;
        if (dimensionRequired ? dimension == null || dimension.isBlank() : dimension != null) {
            throw invalid("辅助值和分组选项须提供对应维度，其他选项不得附带维度");
        }
        try {
            return contexts.execute(readTransaction, status -> {
                try (var binding = contexts.requireCurrent()) {
                    var initial = new java.util.concurrent.atomic.AtomicReference<Authorization>();
                    var source = ledgers.readFilterOptions(kind, Integer.parseInt(businessYear), option, dimension, () -> {
                        binding.assertBound(sessions.getConnection());
                        queryLocks.lock(actor.tenantCode());
                        ActionFields view = actionFields(kind.permission);
                        ActionFields auxiliary = option == FilterOption.DIMENSIONS || dimensionRequired
                            ? actionFields("ledger:auxiliary_view") : null;
                        Authorization current = new Authorization(view, null, auxiliary, auxiliary == null
                            ? view.amountAccess() : view.amountAccess().restrict(auxiliary.amountAccess()),
                            view.selfOnly() || auxiliary != null && auxiliary.selfOnly());
                        if (initial.get() == null) initial.set(current);
                        else if (!initial.get().equals(current) || !actor.equals(identity())) throw forbidden();
                    });
                    if (initial.get() == null) throw forbidden();
                    ObjectNode body = json.createObjectNode().put("businessYear", businessYear);
                    switch (option) {
                        case PERIODS -> {
                            var today = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai"));
                            ArrayNode periods = body.putArray("periods");
                            for (var period : source.periods()) {
                                periods.addObject().put("id", period.id()).put("year", period.year()).put("month", period.month())
                                    .put("startDate", period.startDate().toString()).put("endDate", period.endDate().toString())
                                    .put("status", period.status()).put("current", !"停用".equals(period.status())
                                        && !today.isBefore(period.startDate()) && !today.isAfter(period.endDate()));
                            }
                        }
                        case SUBJECTS -> {
                            ArrayNode subjects = body.putArray("subjects");
                            for (var subject : source.subjects()) {
                                var item = subjects.addObject().put("subjectCode", subject.subjectCode()).put("subjectName", subject.subjectName())
                                    .put("parentCode", subject.parentCode()).put("category", subject.category()).put("direction", subject.direction())
                                    .put("level", subject.level()).put("enabled", subject.enabled()).put("leaf", subject.leaf())
                                    .put("versionCode", subject.versionCode()).put("subjectId", subject.subjectId());
                                var accountKind = source.journalKinds().get(subject.subjectCode());
                                if (accountKind != null) item.put("accountKind", accountKind.name());
                            }
                        }
                        case DIMENSIONS -> body.set("dimensions", json.valueToTree(source.dimensions()));
                        case VALUES -> body.set("values", json.valueToTree(source.values()));
                        case GROUPS -> {
                            var groups = body.putArray("groups");
                            for (var group : source.groups()) {
                                groups.addObject().put("groupId", Long.toString(group.groupId())).put("groupName", group.groupName())
                                    .put("parentGroupId", group.parentGroupId() == null ? null : group.parentGroupId().toString());
                            }
                        }
                    }
                    binding.assertBound(sessions.getConnection());
                    return body;
                }
            });
        } catch (BusinessException failure) {
            if (failure.code() == 3001 && failure.status() == HttpStatus.FORBIDDEN) throw forbidden();
            throw failure;
        }
    }

    record StableAuxiliaryFilter(String typeId, Long valueId, Long groupId) {
        boolean needsStableValue() { return valueId != null || groupId != null; }
    }

    record Query(Kind kind, String tenantCode, int year, int month, String subjectCode, boolean includeUnposted,
        String dimensionCode, String dimensionValueCode, Integer startMonth, Integer endMonth, boolean showChildLedgers,
        String keyword, BalanceFilter balanceFilter, PeriodFilter periods, GeneralFilter generalFilter, String subjectId,
        JournalAccountKind accountKind, StableAuxiliaryFilter stableAuxiliary) {
        Query(Kind kind, String tenantCode, int year, int month, String subjectCode, boolean includeUnposted,
            String dimensionCode, String dimensionValueCode, Integer startMonth, Integer endMonth, boolean showChildLedgers,
            String keyword, BalanceFilter balanceFilter, PeriodFilter periods, GeneralFilter generalFilter, String subjectId,
            JournalAccountKind accountKind) {
            this(kind, tenantCode, year, month, subjectCode, includeUnposted, dimensionCode, dimensionValueCode,
                startMonth, endMonth, showChildLedgers, keyword, balanceFilter, periods, generalFilter, subjectId, accountKind, null);
        }
        Query(Kind kind, String tenantCode, int year, int month, String subjectCode, boolean includeUnposted,
            String dimensionCode, String dimensionValueCode, Integer startMonth, Integer endMonth, boolean showChildLedgers,
            String keyword, BalanceFilter balanceFilter, PeriodFilter periods, GeneralFilter generalFilter, String subjectId) {
            this(kind, tenantCode, year, month, subjectCode, includeUnposted, dimensionCode, dimensionValueCode,
                startMonth, endMonth, showChildLedgers, keyword, balanceFilter, periods, generalFilter, subjectId, null);
        }
        Query(Kind kind, String tenantCode, int year, int month, String subjectCode, boolean includeUnposted,
            String dimensionCode, String dimensionValueCode, Integer startMonth, Integer endMonth, boolean showChildLedgers,
            String keyword, BalanceFilter balanceFilter, PeriodFilter periods, GeneralFilter generalFilter) {
            this(kind, tenantCode, year, month, subjectCode, includeUnposted, dimensionCode, dimensionValueCode,
                startMonth, endMonth, showChildLedgers, keyword, balanceFilter, periods, generalFilter, null);
        }
        Query(Kind kind, String tenantCode, int year, int month, String subjectCode, boolean includeUnposted,
            String dimensionCode, String dimensionValueCode, Integer startMonth, Integer endMonth, boolean showChildLedgers,
            String keyword, BalanceFilter balanceFilter, PeriodFilter periods) {
            this(kind, tenantCode, year, month, subjectCode, includeUnposted, dimensionCode, dimensionValueCode,
                startMonth, endMonth, showChildLedgers, keyword, balanceFilter, periods, null, null);
        }
        Query(Kind kind, String tenantCode, int year, int month, String subjectCode, boolean includeUnposted,
            String dimensionCode, String dimensionValueCode, Integer startMonth, Integer endMonth, boolean showChildLedgers,
            String keyword, BalanceFilter balanceFilter) {
            this(kind, tenantCode, year, month, subjectCode, includeUnposted, dimensionCode, dimensionValueCode,
                startMonth, endMonth, showChildLedgers, keyword, balanceFilter, null);
        }
        Query(Kind kind, String tenantCode, int year, int month, String subjectCode, boolean includeUnposted,
            String dimensionCode, String dimensionValueCode, Integer startMonth, Integer endMonth, boolean showChildLedgers, String keyword) {
            this(kind, tenantCode, year, month, subjectCode, includeUnposted, dimensionCode, dimensionValueCode,
                startMonth, endMonth, showChildLedgers, keyword, null);
        }
        Query(Kind kind, String tenantCode, int year, int month, String subjectCode, boolean includeUnposted,
            String dimensionCode, String dimensionValueCode, Integer startMonth, Integer endMonth, boolean showChildLedgers) {
            this(kind, tenantCode, year, month, subjectCode, includeUnposted, dimensionCode, dimensionValueCode,
                startMonth, endMonth, showChildLedgers, null);
        }
        Query {
            subjectCode = subjectCode == null || subjectCode.isBlank() ? null : subjectCode;
            if (kind == null || tenantCode == null || year < 0 || year > 9999 || month < 0 || month > 12) {
                throw invalid("账簿查询条件无效");
            }
            if (kind != Kind.GENERAL && kind != Kind.DETAIL && subjectCode != null
                || kind == Kind.BALANCE && subjectId != null || kind != Kind.JOURNAL && accountKind != null
                || kind != Kind.GENERAL && showChildLedgers) {
                throw invalid("该账簿不支持所传科目或下级显示条件");
            }
            dimensionCode = dimensionCode == null || dimensionCode.isBlank() ? null : dimensionCode.trim();
            dimensionValueCode = dimensionValueCode == null || dimensionValueCode.isBlank() ? null : dimensionValueCode.trim();
            if (dimensionValueCode != null && dimensionCode == null) throw invalid("辅助值筛选缺少辅助维度");
            if (stableAuxiliary != null && (dimensionCode != null || dimensionValueCode != null)) {
                throw invalid("稳定辅助身份与旧编码条件须分别使用");
            }
            keyword = keyword == null || keyword.isBlank() ? null : keyword.trim().toLowerCase(java.util.Locale.ROOT);
            if (keyword != null && kind != Kind.BALANCE && kind != Kind.JOURNAL) throw invalid("该账簿不支持关键词筛选");
            balanceFilter = balanceFilter == null ? new BalanceFilter(null, null, null, null) : balanceFilter;
            if (kind != Kind.BALANCE && !balanceFilter.isDefault()) throw invalid("余额表筛选不能用于其他账簿");
            periods = periods == null ? new PeriodFilter(null, null, null, null, null, null) : periods;
            generalFilter = generalFilter == null ? new GeneralFilter(null, null, null, "ALL", false, false, false) : generalFilter;
            if (subjectId != null && subjectCode != null) throw invalid("科目身份与旧科目编码不得同时筛选");
            if (kind != Kind.GENERAL && !generalFilter.isDefault()
                || (subjectId != null || subjectCode != null) && generalFilter.subjectKeyword() != null) {
                throw invalid("总账科目条件不一致或用于其他账簿");
            }
            if (subjectId != null) {
                try {
                    if (!subjectId.matches("[1-9][0-9]{0,18}") || Long.parseLong(subjectId) <= 0) throw invalid("账簿科目身份无效");
                } catch (NumberFormatException invalid) { throw invalid("账簿科目身份无效"); }
            }
        }

        String auxiliaryDimension() {
            return stableAuxiliary == null ? dimensionCode : stableAuxiliary.typeId();
        }
    }

    record GeneralFilter(String subjectKeyword, Integer levelFrom, Integer levelTo, String subjectLevel,
        boolean showFullName, boolean showDisabled, boolean hideZero) {
        GeneralFilter {
            subjectKeyword = nullable(subjectKeyword, true);
            subjectLevel = subjectLevel == null ? "ALL" : subjectLevel;
            if (levelFrom != null && levelFrom < 1 || levelTo != null && levelTo < 1
                || levelFrom != null && levelTo != null && levelFrom > levelTo
                || !Set.of("ALL", "FIRST", "LEAF").contains(subjectLevel)) throw invalid("总账科目级次范围无效");
        }
        boolean isDefault() {
            return subjectKeyword == null && levelFrom == null && levelTo == null && "ALL".equals(subjectLevel)
                && !showFullName && !showDisabled && !hideZero;
        }
    }

    record PeriodFilter(String businessYear, String periodId, String startPeriodId, String endPeriodId,
        java.time.LocalDate startDate, java.time.LocalDate endDate) {
        PeriodFilter {
            if (businessYear != null && (!businessYear.matches("[0-9]{4}") || Integer.parseInt(businessYear) < 1)
                || (startPeriodId == null) != (endPeriodId == null) || startDate != null && endDate != null && startDate.isAfter(endDate)
                || periodId != null && startPeriodId != null && (!periodId.equals(startPeriodId) || !periodId.equals(endPeriodId))) {
                throw invalid("账簿期间、年度或日期条件不一致");
            }
            for (String id : new String[] {periodId, startPeriodId, endPeriodId}) {
                if (id != null && (id.isBlank() || id.length() > 256 || !StandardCharsets.UTF_8.newEncoder().canEncode(id)
                    || id.getBytes(StandardCharsets.UTF_8).length > 256)) throw invalid("期间标识无效");
            }
        }
    }

    record BalanceFilter(String subjectLevel, String subjectCodeFrom, String subjectCodeTo, String balanceDirection) {
        BalanceFilter {
            subjectLevel = subjectLevel == null ? "ALL" : subjectLevel;
            subjectCodeFrom = subjectCodeFrom == null || subjectCodeFrom.isBlank() ? null : subjectCodeFrom.trim();
            subjectCodeTo = subjectCodeTo == null || subjectCodeTo.isBlank() ? null : subjectCodeTo.trim();
            if (!Set.of("ALL", "FIRST", "LEAF").contains(subjectLevel)
                || subjectCodeFrom != null && subjectCodeTo != null && subjectCodeFrom.compareTo(subjectCodeTo) > 0
                || balanceDirection != null && !Set.of("DEBIT", "CREDIT").contains(balanceDirection)) throw invalid("余额表科目级次、编码范围或余额方向无效");
        }
        boolean isDefault() {
            return "ALL".equals(subjectLevel) && subjectCodeFrom == null && subjectCodeTo == null && balanceDirection == null;
        }
    }

    record PageRequest(String querySnapshotRef, String queryDigest, String cursor, Integer pageNo, Integer pageSize) { }
    private record Identity(long userId, String tenantCode, String authenticationSource, UUID sessionId) {
        @Override public String toString() { return "LedgerSnapshotIdentity[身份不回显]"; }
    }
    private record Captured(long tenantId, Identity identity, String authorityDigest, String sourceDigest,
        AmountAccess amountAccess, byte[] response, LedgerService.QueryRange range, Authorization outputAuthorization,
        String voucherProof, byte[] derivation, boolean selfOnly) { }
    private record Snapshot(Query query, long tenantId, Identity identity, String authorityDigest, String sourceDigest,
        String queryDigest, Instant expiresAt, int pageSize, AmountAccess amountAccess, byte[] response,
        LedgerService.QueryRange range, byte[] derivation, String parentRef, boolean selfOnly) {
        long weight() { return (long) response.length + (derivation == null ? 0 : derivation.length); }
    }
    private static final class CachedSnapshot {
        private final Snapshot snapshot;
        private boolean published;

        private CachedSnapshot(Snapshot snapshot) { this.snapshot = snapshot; }
    }
    private record PreparedPage(String reference, ObjectNode body) { }
    private record ActionFields(Object grant, List<RoleFieldPermissionPolicy.FieldRule> rules, AmountAccess amountAccess,
        boolean selfOnly) { }
    private record Authorization(ActionFields action, Object trialGrant, ActionFields auxiliary, AmountAccess amountAccess,
        boolean selfOnly) { }
    private record Output(Snapshot snapshot, AmountAccess amountAccess, String authorityDigest, String voucherProof) { }

    /** 发生额按借贷各自授权，净额、差额及余额方向依赖两侧明读资格。 */
    private record AmountAccess(FieldAccessLevel debit, FieldAccessLevel credit) {
        private static FieldAccessLevel narrower(FieldAccessLevel left, FieldAccessLevel right) {
            if (left == FieldAccessLevel.HIDDEN || right == FieldAccessLevel.HIDDEN) return FieldAccessLevel.HIDDEN;
            if (left == FieldAccessLevel.MASKED || right == FieldAccessLevel.MASKED) return FieldAccessLevel.MASKED;
            return FieldAccessLevel.READ;
        }
        private FieldAccessLevel combined() { return narrower(debit, credit); }
        private AmountAccess restrict(AmountAccess other) {
            return new AmountAccess(narrower(debit, other.debit), narrower(credit, other.credit));
        }
        private boolean canReadPlain() { return combined().canReadPlain(); }
        private FieldAccessLevel forField(String field) {
            return switch (field) {
                case "debitAmount", "debitAmountText", "debit", "periodDebit", "yearDebit", "yearToDateDebit",
                    "periodDebitTotal", "yearToDateDebitTotal" -> debit;
                case "creditAmount", "creditAmountText", "credit", "periodCredit", "yearCredit", "yearToDateCredit",
                    "periodCreditTotal", "yearToDateCreditTotal" -> credit;
                default -> combined();
            };
        }
    }
    private record FrozenResponse(ObjectNode body, Map<String, String> subjectParents, ArrayNode balanceFacts) { }

    Query requestQuery(Kind kind, Map<String, String> parameters, boolean legacyPrint) {
        Identity actor = identity();
        if (parameters.get("tenantCode") != null && !actor.tenantCode().equals(parameters.get("tenantCode"))) throw forbidden();
        var stableAuxiliary = stableAuxiliaryFilter(parameters);
        Integer year = number(parameters, "year");
        Integer month = number(parameters, "month");
        if (year != null && (year < 1 || year > 9999)) throw invalid("账簿年度无效");
        if (month != null && (month < 0 || month > 12)) throw invalid("账簿月份无效");
        var periods = new PeriodFilter(parameters.get("businessYear"), parameters.get("periodId"), parameters.get("startPeriodId"),
            parameters.get("endPeriodId"), date(parameters.get("startDate")), date(parameters.get("endDate")));
        String subjectId = parameters.get("subjectId");
        JournalAccountKind accountKind = null;
        if (parameters.containsKey("accountKind")) {
            try { accountKind = JournalAccountKind.valueOf(parameters.get("accountKind")); }
            catch (IllegalArgumentException failure) { throw invalid("日记账科目类别无效"); }
        }
        var balance = new BalanceFilter(kind == Kind.GENERAL ? null : parameters.get("subjectLevel"), parameters.get("subjectCodeFrom"),
            parameters.get("subjectCodeTo"), parameters.get("balanceDirection"));
        Boolean fullName = flag(parameters.get("showFullName"));
        Boolean disabled = flag(parameters.get("showDisabled"));
        Boolean legacyDisabled = flag(parameters.get("showDisabledSubjects"));
        if (disabled != null && legacyDisabled != null && !disabled.equals(legacyDisabled)) throw invalid("禁用科目显示设置不一致");
        if (disabled == null) disabled = legacyDisabled;
        Boolean hideZero = flag(parameters.get("hideZero"));
        var general = new GeneralFilter(parameters.get("subjectKeyword"), number(parameters, "levelFrom"), number(parameters, "levelTo"),
            kind == Kind.GENERAL ? parameters.get("subjectLevel") : null,
            Boolean.TRUE.equals(fullName), Boolean.TRUE.equals(disabled), Boolean.TRUE.equals(hideZero));
        Boolean unposted = flag(parameters.get("includeUnposted"));
        String basis = parameters.get("basis");
        if (legacyPrint && "NON_FORMAL".equals(basis)) basis = "TRIAL";
        if (basis != null) {
            if (!Set.of("FORMAL", "TRIAL").contains(basis) || unposted != null && unposted != "TRIAL".equals(basis)) throw invalid("账簿口径参数无效或不一致");
            unposted = "TRIAL".equals(basis);
        }
        Boolean children = flag(parameters.get("showChildren"));
        Boolean legacyChildren = flag(parameters.get("showChildLedgers"));
        if (children != null && legacyChildren != null && !children.equals(legacyChildren)) throw invalid("下级显示设置不一致");
        if (children == null) children = legacyChildren;
        Integer startMonth = number(parameters, "startMonth");
        Integer endMonth = number(parameters, "endMonth");
        if (startMonth != null && (startMonth < 1 || startMonth > 12) || endMonth != null && (endMonth < 1 || endMonth > 12)
            || startMonth != null && endMonth != null && startMonth > endMonth) throw invalid("账簿期间范围无效");
        String reference = parameters.get("querySnapshotRef");
        if (reference != null) {
            Snapshot stored = lookup(reference);
            if (!stored.identity().equals(actor)) throw forbidden();
            if (stored.query().kind() != kind || !stored.queryDigest().equals(parameters.get("queryDigest"))) throw conflict("查询类型或摘要与原快照不符");
            Query original = stored.query();
            same(year, original.year() == 0 ? stored.range().year() : original.year());
            same(month, original.month() == 0 && stored.range().startMonth() == stored.range().endMonth() && month != null && month != 0
                ? stored.range().startMonth() : original.month());
            same(startMonth, original.startMonth() == null ? stored.range().startMonth() : original.startMonth());
            same(endMonth, original.endMonth() == null ? stored.range().endMonth() : original.endMonth());
            if (parameters.containsKey("subjectCode")) sameValue(nullable(parameters.get("subjectCode"), false), original.subjectCode());
            same(subjectId, original.subjectId());
            same(accountKind, original.accountKind());
            if (parameters.containsKey("subjectKeyword")) sameValue(general.subjectKeyword(), original.generalFilter().subjectKeyword());
            same(general.levelFrom(), original.generalFilter().levelFrom()); same(general.levelTo(), original.generalFilter().levelTo());
            same(fullName, original.generalFilter().showFullName()); same(disabled, original.generalFilter().showDisabled());
            same(hideZero, original.generalFilter().hideZero());
            if (parameters.containsKey("keyword")) sameValue(nullable(parameters.get("keyword"), true), original.keyword());
            if (parameters.containsKey("dimensionCode")) sameValue(nullable(parameters.get("dimensionCode"), false), original.dimensionCode());
            if (parameters.containsKey("dimensionValueCode")) sameValue(nullable(parameters.get("dimensionValueCode"), false), original.dimensionValueCode());
            if (stableAuxiliary != null) sameValue(stableAuxiliary, original.stableAuxiliary());
            same(unposted, original.includeUnposted()); same(children, original.showChildLedgers());
            if (parameters.containsKey("subjectLevel")) {
                if (kind == Kind.GENERAL) sameValue(general.subjectLevel(), original.generalFilter().subjectLevel());
                else sameValue(balance.subjectLevel(), original.balanceFilter().subjectLevel());
            }
            if (parameters.containsKey("subjectCodeFrom")) sameValue(balance.subjectCodeFrom(), original.balanceFilter().subjectCodeFrom());
            if (parameters.containsKey("subjectCodeTo")) sameValue(balance.subjectCodeTo(), original.balanceFilter().subjectCodeTo());
            if (parameters.containsKey("balanceDirection")) sameValue(balance.balanceDirection(), original.balanceFilter().balanceDirection());
            same(periods.businessYear(), String.format(java.util.Locale.ROOT, "%04d", stored.range().year()));
            String firstId = stored.range().periods().stream().filter(period -> period.month() == stored.range().startMonth()).findFirst().orElseThrow().id();
            String lastId = stored.range().periods().stream().filter(period -> period.month() == stored.range().endMonth()).findFirst().orElseThrow().id();
            same(periods.periodId(), original.periods().periodId() != null ? original.periods().periodId() : firstId.equals(lastId) ? firstId : null);
            same(periods.startPeriodId(), original.periods().startPeriodId() == null ? firstId : original.periods().startPeriodId());
            same(periods.endPeriodId(), original.periods().endPeriodId() == null ? lastId : original.periods().endPeriodId());
            same(periods.startDate(), stored.range().startDate()); same(periods.endDate(), stored.range().endDate());
            return original;
        }
        return new Query(kind, actor.tenantCode(), year == null ? 0 : year, month == null ? 0 : month,
            parameters.get("subjectCode"), Boolean.TRUE.equals(unposted), parameters.get("dimensionCode"), parameters.get("dimensionValueCode"),
            startMonth, endMonth, Boolean.TRUE.equals(children), parameters.get("keyword"), balance, periods, general, subjectId, accountKind,
            stableAuxiliary);
    }

    private static StableAuxiliaryFilter stableAuxiliaryFilter(Map<String, String> parameters) {
        String type = parameters.get("dimensionTypeId");
        String value = parameters.get("dimensionValueId");
        String group = parameters.get("dimensionGroupId");
        if (type == null && value == null && group == null) return null;
        if (type == null || type.isBlank() || !type.equals(type.strip()) || type.codePointCount(0, type.length()) > 64
            || value != null && group != null) {
            throw invalid("辅助值或分组须指定所属维度，且二者不能同时筛选");
        }
        if (parameters.containsKey("dimensionCode") || parameters.containsKey("dimensionValueCode")) {
            throw invalid("稳定辅助身份与旧编码条件须分别使用");
        }
        return new StableAuxiliaryFilter(type, stableAuxiliaryId(value), stableAuxiliaryId(group));
    }

    private static Long stableAuxiliaryId(String value) {
        if (value == null) return null;
        if (!value.matches("[1-9][0-9]{0,18}")) throw invalid("辅助值或分组ID无效");
        try { return Long.valueOf(value); }
        catch (NumberFormatException invalid) { throw invalid("辅助值或分组ID无效"); }
    }

    PageRequest pageRequest(Map<String, String> parameters) {
        return new PageRequest(parameters.get("querySnapshotRef"), parameters.get("queryDigest"), parameters.get("cursor"),
            number(parameters, "pageNo"), number(parameters, "pageSize"));
    }

    private static void same(Object supplied, Object original) { if (supplied != null) sameValue(supplied, original); }
    private static void sameValue(Object supplied, Object original) {
        if (!java.util.Objects.equals(supplied, original)) throw conflict("查询条件与原快照不符，请重新查询");
    }
    private static String nullable(String value, boolean lowerCase) {
        if (value == null || value.isBlank()) return null;
        return lowerCase ? value.trim().toLowerCase(java.util.Locale.ROOT) : value.trim();
    }
    private static Integer number(Map<String, String> parameters, String name) {
        if (!parameters.containsKey(name)) return null;
        try { return Integer.valueOf(parameters.get(name).trim()); }
        catch (NumberFormatException invalid) { throw invalid("账簿数值参数无效"); }
    }
    private static Boolean flag(String value) {
        if (value == null) return null;
        if ("true".equalsIgnoreCase(value)) return true;
        if ("false".equalsIgnoreCase(value)) return false;
        throw invalid("账簿布尔参数无效");
    }
    private static java.time.LocalDate date(String value) {
        if (value == null) return null;
        try {
            if (!value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) throw invalid("账簿日期格式无效");
            return java.time.LocalDate.parse(value);
        } catch (java.time.DateTimeException invalid) { throw invalid("账簿日期无效"); }
    }

    ObjectNode read(Query query, PageRequest request) {
        int size = request.pageSize() == null ? 50 : request.pageSize();
        if (size < 1 || size > 200 || request.pageNo() != null && request.pageNo() < 1) throw invalid("分页参数无效");
        if (request.querySnapshotRef() == null) {
            if (request.queryDigest() != null || request.cursor() != null || request.pageNo() != null && request.pageNo() != 1) {
                throw invalid("后续页须提供原查询快照和摘要");
            }
            var prepared = new AtomicReference<PreparedPage>();
            try {
                capture(query, true, null, null, null, List.of(), null, captured -> {
                    String digest = digest(encode(List.of(query, size, captured.tenantId(), captured.authorityDigest(), captured.sourceDigest())));
                    Snapshot snapshot = new Snapshot(query, captured.tenantId(), captured.identity(), captured.authorityDigest(),
                        captured.sourceDigest(), digest, Instant.now().plusSeconds(900), size, captured.amountAccess(),
                        captured.response(), captured.range(), captured.derivation(), null, captured.selfOnly());
                    var result = prepareFirstPage(snapshot);
                    prepared.set(result);
                    appendReadAudit(snapshot, ReadAction.QUERY, subjectTarget(query), pageAuditFacts(result.body(), 1));
                });
                return publishPage(prepared.get());
            } catch (RuntimeException | Error failure) {
                var pending = prepared.get();
                if (pending != null) discardReservedSnapshot(pending.reference());
                throw failure;
            }
        }
        Snapshot snapshot = lookup(request.querySnapshotRef());
        if (!snapshot.query().equals(query) || !snapshot.queryDigest().equals(request.queryDigest())
            || request.pageSize() != null && snapshot.pageSize() != size) {
            throw conflict("查询条件或摘要与原快照不符");
        }
        if (!snapshot.identity().equals(identity())) throw forbidden();
        int number = request.pageNo() == null ? 1 : request.pageNo();
        if (request.cursor() != null) {
            if (request.pageNo() != null) throw invalid("游标和页码只能提供一项");
            number = cursorPage(request.cursor(), request.querySnapshotRef(), snapshot);
        }
        int pageNo = number;
        var result = new AtomicReference<ObjectNode>();
        revalidate(snapshot, null, null, null, current -> {
            ObjectNode body = page(request.querySnapshotRef(), snapshot, pageNo);
            appendReadAudit(snapshot, ReadAction.QUERY, subjectTarget(query), pageAuditFacts(body, pageNo));
            result.set(body);
        });
        return result.get();
    }

    private PreparedPage prepareFirstPage(Snapshot snapshot) {
        String reference = reserveSnapshot(snapshot);
        try {
            return new PreparedPage(reference, page(reference, snapshot, 1));
        } catch (RuntimeException | Error failure) {
            discardReservedSnapshot(reference);
            throw failure;
        }
    }

    private ObjectNode pageAuditFacts(ObjectNode body, int pageNo) {
        return json.createObjectNode().put("pageNo", pageNo).put("rowCount", body.path("rows").size())
            .put("totalCount", body.path("totalCount").asText());
    }

    private List<Snapshot> ancestry(Snapshot snapshot) {
        var chain = new java.util.ArrayList<Snapshot>();
        for (Snapshot current = snapshot; current != null; current = current.parentRef() == null ? null : lookup(current.parentRef())) {
            if (chain.size() == 3 || !current.identity().equals(identity()) || current.tenantId() != snapshot.tenantId()
                || !current.sourceDigest().equals(snapshot.sourceDigest())) throw forbidden();
            chain.addFirst(current);
        }
        return List.copyOf(chain);
    }

    private Captured revalidate(Snapshot snapshot, String permission, Long voucherId, Query newChild) {
        return revalidate(snapshot, permission, voucherId, newChild, null);
    }

    private Captured revalidate(Snapshot snapshot, String permission, Long voucherId, Query newChild,
        Consumer<Captured> beforeCommit) {
        var chain = ancestry(snapshot);
        Snapshot root = chain.getFirst();
        return capture(root.query(), false, permission, root.range(), voucherId, chain.subList(1, chain.size()), newChild,
            current -> {
                if (root.tenantId() != current.tenantId() || !root.identity().equals(current.identity())
                    || !root.authorityDigest().equals(current.authorityDigest())) throw forbidden();
                if (!root.sourceDigest().equals(current.sourceDigest())) {
                    throw new BusinessException(409102, "账簿来源已变化，请重新查询", HttpStatus.CONFLICT);
                }
                if (!Instant.now().isBefore(snapshot.expiresAt())) throw expired();
                if (beforeCommit != null) beforeCommit.accept(current);
            });
    }

    ObjectNode derive(Kind kind, String parentRef, String digest, String sourceRowKey) {
        if (parentRef == null || digest == null || sourceRowKey == null || !sourceRowKey.matches("[a-f0-9]{64}")) {
            throw invalid("账簿穿透须提供原快照、摘要及原行标识");
        }
        Snapshot parent = lookup(parentRef);
        if (!parent.identity().equals(identity())) throw forbidden();
        if (!parent.queryDigest().equals(digest)) throw conflict("账簿穿透与原快照摘要不符");
        if (!(parent.query().kind() == Kind.BALANCE && kind == Kind.GENERAL
            || parent.query().kind() == Kind.GENERAL && kind == Kind.DETAIL)) throw invalid("该账簿穿透路径无效");
        JsonNode matched = null;
        for (JsonNode row : readResponse(parent.response()).body().path("rows")) {
            if (!sourceRowKey.equals(row.path("sourceRowKey").asText())) continue;
            if (matched != null) throw conflict("原账簿行标识重复");
            matched = row;
        }
        if (matched == null) throw conflict("所选行不属于原查询范围");
        var range = kind == Kind.DETAIL ? derivedMonth(parent.range(), matched.path("periodId").asText()) : parent.range();
        Query query = new Query(kind, parent.query().tenantCode(), range.year(), kind == Kind.DETAIL ? range.startMonth() : 0,
            matched.path("subjectCode").asText(), parent.query().includeUnposted(), parent.query().dimensionCode(),
            parent.query().dimensionValueCode(), range.startMonth(), range.endMonth(), false, null, null, null,
            kind == Kind.GENERAL ? new GeneralFilter(null, null, null, null, false, true, false) : null,
            null, null, parent.query().stableAuxiliary());
        var root = ancestry(parent).getFirst();
        LedgerService.DerivationFacts facts;
        try {
            if (root.derivation() == null) throw expired();
            facts = json.readValue(root.derivation(), LedgerService.DerivationFacts.class);
        } catch (IOException failure) { throw expired(); }
        var prepared = new AtomicReference<PreparedPage>();
        try {
            revalidate(parent, null, null, query, current -> {
                var childAuth = current.outputAuthorization();
                if (childAuth == null || !parent.selfOnly() && childAuth.selfOnly()) throw forbidden();
                AmountAccess access = parent.amountAccess().restrict(childAuth.amountAccess());
                ObjectNode body = json.valueToTree(ledgers.renderDerivedLedger(query, range, facts));
                decorate(body, query, range, facts.subjects(), facts.opening(), access, parent.selfOnly());
                body.put("parentQuerySnapshotRef", parentRef);
                if (!Instant.now().isBefore(parent.expiresAt())) throw expired();
                String authority = digest(encode(childAuth));
                int pageSize = parent.pageSize();
                String childDigest = digest(encode(List.of(query, range, pageSize, parentRef, digest, sourceRowKey,
                    authority, parent.sourceDigest())));
                Snapshot child = new Snapshot(query, parent.tenantId(), parent.identity(), authority, parent.sourceDigest(),
                    childDigest, parent.expiresAt(), pageSize, access, encode(body), range, null, parentRef, parent.selfOnly());
                PreparedPage result = prepareFirstPage(child);
                prepared.set(result);
                var outcome = pageAuditFacts(result.body(), 1).put("parentQueryDigest", parent.queryDigest())
                    .put("sourceRowKey", sourceRowKey);
                appendReadAudit(child, ReadAction.DERIVE, subjectTarget(query), outcome);
            });
            return publishPage(prepared.get());
        } catch (RuntimeException | Error failure) {
            var pending = prepared.get();
            if (pending != null) discardReservedSnapshot(pending.reference());
            throw failure;
        }
    }

    private LedgerService.QueryRange derivedMonth(LedgerService.QueryRange parent, String id) {
        var period = parent.periods().stream().filter(row -> row.id().equals(id)
            && row.month() >= parent.startMonth() && row.month() <= parent.endMonth()).findFirst()
            .orElseThrow(() -> conflict("原总账行缺少可穿透的实际期间"));
        var start = parent.startDate().isAfter(period.startDate()) ? parent.startDate() : period.startDate();
        var end = parent.endDate().isBefore(period.endDate()) ? parent.endDate() : period.endDate();
        return new LedgerService.QueryRange(parent.year(), period.month(), period.month(), start, end, List.of(period), false);
    }

    private Captured capture(Query query, boolean render, String outputPermission, LedgerService.QueryRange boundRange,
        Long voucherId, List<Snapshot> children, Query newChild, Consumer<Captured> beforeCommit) {
        try {
            return contexts.execute(readTransaction, status -> {
                try (var binding = contexts.requireCurrent()) {
                    Identity initialIdentity = identity();
                    var initial = new AtomicReference<Authorization>();
                    var output = new AtomicReference<Authorization>();
                    var source = ledgers.captureQuery(query, () -> {
                        binding.assertBound(sessions.getConnection());
                        queryLocks.lock(query.tenantCode());
                        Authorization current = authorize(query);
                        for (var child : children) {
                            if (!child.authorityDigest().equals(digest(encode(authorize(child.query()))))) throw forbidden();
                        }
                        if (outputPermission != null || newChild != null) {
                            Query target = children.isEmpty() ? query : children.getLast().query();
                            Authorization currentOutput = newChild != null ? authorize(newChild) : authorize(target, outputPermission);
                            if (output.get() == null) output.set(currentOutput);
                            else if (!output.get().equals(currentOutput)) throw forbidden();
                        }
                        if (initial.get() == null) initial.set(current);
                        else if (!initial.get().equals(current) || !initialIdentity.equals(identity())) throw forbidden();
                    }, render, boundRange, () -> initial.get().selfOnly() ? initialIdentity.userId() : null);
                    Authorization authorization = initial.get();
                    if (authorization == null) throw forbidden();
                    String sourceDigest = digest(encode(source.sources()));
                    byte[] response = null;
                    if (render) {
                        ObjectNode body = json.valueToTree(source.response());
                        if (query.kind() == Kind.BALANCE) {
                            if (query.balanceFilter().balanceDirection() != null && !authorization.amountAccess().canReadPlain()) {
                                throw new BusinessException(403101, "当前字段权限不允许按余额方向筛选", HttpStatus.FORBIDDEN);
                            }
                            projectBalance(body, query, source.sources(), authorization.selfOnly());
                        } else filterRows(body, query);
                        decorate(body, query, source.range(), source.sources().subjects(), source.sources().opening(),
                            authorization.amountAccess(), authorization.selfOnly());
                        response = encode(body);
                    }
                    binding.assertBound(sessions.getConnection());
                    var captured = new Captured(source.tenantId(), initialIdentity, digest(encode(authorization)), sourceDigest,
                        authorization.amountAccess(), response, source.range(), output.get(),
                        voucherId == null ? null : voucherProof(source.sources().voucherFacts(), voucherId),
                        source.derivationFacts() == null ? null : encode(source.derivationFacts()), authorization.selfOnly());
                    if (beforeCommit != null) beforeCommit.accept(captured);
                    return captured;
                }
            });
        } catch (BusinessException failure) {
            if (failure.code() == 3001 && failure.status() == HttpStatus.FORBIDDEN) throw forbidden();
            throw failure;
        }
    }

    private void decorate(ObjectNode body, Query query, LedgerService.QueryRange range,
        Map<String, com.fms.subject.AccountingSubjectResponse> subjects, LedgerOpening opening, AmountAccess access,
        boolean selfOnly) {
        for (JsonNode row : body.path("rows")) {
            String key = switch (query.kind()) {
                case BALANCE -> digest(encode(List.of(row.path("subjectCode").asText())));
                case GENERAL -> digest(encode(List.of(row.path("subjectCode").asText(), row.path("periodId").asText())));
                case DETAIL, JOURNAL -> row.path("entryId").asText();
            };
            ((ObjectNode) row).put("sourceRowKey", key);
            if (!query.includeUnposted()) ((ObjectNode) row).remove("voucherStatus");
        }
        if (query.kind() == Kind.GENERAL) {
            ArrayNode parents = body.putArray(SUBJECT_PARENTS);
            for (var subject : subjects.values()) {
                parents.addObject().put("subjectCode", subject.subjectCode()).put("parentCode", subject.parentCode());
            }
        }
        ArrayNode periods = body.putArray("actualPeriodIds");
        range.periods().stream().filter(period -> period.month() >= range.startMonth() && period.month() <= range.endMonth())
            .forEach(period -> periods.add(period.id()));
        body.put("basis", query.includeUnposted() ? "TRIAL" : "FORMAL");
        body.put("businessYear", String.format(java.util.Locale.ROOT, "%04d", range.year()));
        body.put("startDate", range.startDate().toString());
        body.put("endDate", range.endDate().toString());
        body.put("isTrial", query.includeUnposted());
        body.put("scopeCompleteness", "PARTIAL");
        ArrayNode missing = body.putArray("missingRanges");
        describeOpeningCoverage(body, missing, opening, range.year());
        if (selfOnly) {
            missing.addObject().put("reason", "SELF_OPENING_UNAVAILABLE")
                .put("message", "仅显示本人制单范围。期初归属未核实，余额及本年累计不可确定。");
            omitUnattributedBalances(body);
        }
        if (query.kind() == Kind.BALANCE && !access.canReadPlain()) {
            missing.addObject().put("reason", "FIELD_SCOPE_RESTRICTED")
                .put("message", "金额字段按当前权限裁剪；余额和差额未获明读权限时不提供数值校验。");
        }
        projectAmounts(body, access);
    }

    private void describeOpeningCoverage(ObjectNode body, ArrayNode missing, LedgerOpening opening, int year) {
        var bookkeeping = opening.bookkeeping();
        var gap = missing.addObject().put("reason", "MIGRATION_COVERAGE_UNVERIFIED");
        if (bookkeeping == null) {
            gap.put("message", "建账模式、迁移覆盖与年度承接依据尚未核实");
            return;
        }
        var start = YearMonth.parse(bookkeeping.bookStartPeriod());
        if ("BALANCE_MIGRATION".equals(bookkeeping.migrationMode())) {
            body.put("detailStartPeriod", bookkeeping.bookStartPeriod());
            if (year == start.getYear() && start.getMonthValue() > 1) {
                String firstMonth = YearMonth.of(year, 1).toString();
                String lastMonth = start.minusMonths(1).toString();
                gap.put("startPeriod", firstMonth).put("endPeriod", lastMonth).put("purpose", "LEDGER_YTD");
                gap.put("message", firstMonth + " 至 " + lastMonth + " 的迁移累计尚未取得封存依据");
                return;
            }
        }
        if (year > start.getYear()) {
            gap.put("message", "上一年度正式期末与本年度起点的承接依据尚未核实");
        } else if ("FULL_HISTORY".equals(bookkeeping.migrationMode())) {
            gap.put("message", "完整历史的批次封存及原凭证对应关系尚未核实");
        } else {
            gap.put("message", "本年度的迁移覆盖及用途累计依据尚未核实");
        }
    }

    private Authorization authorize(Query query) {
        return authorize(query, query.kind().permission);
    }

    private Authorization authorize(Query query, String action) {
        ActionFields current = actionFields(action);
        ActionFields auxiliary = query.auxiliaryDimension() == null ? null : actionFields("ledger:auxiliary_view");
        Object trialGrant = null;
        boolean selfOnly = current.selfOnly() || auxiliary != null && auxiliary.selfOnly();
        if (query.includeUnposted()) {
            var trial = permissions.currentHomeFacts(query.tenantCode()).forAction("ledger:unposted.view").orElseThrow(LedgerQuerySnapshotService::forbidden);
            if (trial.grantingRoles().stream().noneMatch(role -> role.enabled() && role.dataScope() == DataScope.ALL)) {
                if (trial.grantingRoles().stream().noneMatch(role -> role.enabled() && role.dataScope() == DataScope.SELF)) throw forbidden();
                selfOnly = true;
            }
            trialGrant = trial;
        }
        AmountAccess access = auxiliary == null ? current.amountAccess() : current.amountAccess().restrict(auxiliary.amountAccess());
        if (selfOnly && (query.generalFilter().hideZero() || query.balanceFilter().balanceDirection() != null)) {
            throw new BusinessException(409104, "本人制单范围的余额来源不完整，无法按余额条件筛选", HttpStatus.CONFLICT);
        }
        if (query.generalFilter().hideZero() && !access.canReadPlain()) {
            throw new BusinessException(403101, "当前字段权限不允许按零余额筛选", HttpStatus.FORBIDDEN);
        }
        return new Authorization(current, trialGrant, auxiliary, access, selfOnly);
    }

    private ActionFields actionFields(String action) {
        var facts = fields.readCurrentHomeFieldFacts(action, "voucher_entry", ENTRY_AMOUNTS, sessions);
        boolean selfOnly = facts.grant().grantingRoles().stream().noneMatch(role -> role.enabled() && role.dataScope() == DataScope.ALL);
        DataScope scope = selfOnly ? DataScope.SELF : DataScope.ALL;
        Set<Long> roleIds = facts.grant().grantingRoles().stream()
            .filter(role -> role.enabled() && role.dataScope() == scope).map(role -> role.roleId())
            .collect(java.util.stream.Collectors.toSet());
        if (roleIds.isEmpty()) throw forbidden();
        var rules = facts.rules().stream().filter(rule -> roleIds.contains(rule.roleId()))
            .sorted(java.util.Comparator.comparingLong(RoleFieldPermissionPolicy.FieldRule::roleId)
                .thenComparing(RoleFieldPermissionPolicy.FieldRule::fieldCode)).toList();
        var policy = RoleFieldPermissionPolicy.resolve("voucher_entry", roleIds, ENTRY_AMOUNTS, rules);
        var debit = policy.access("debitAmount"); var credit = policy.access("creditAmount");
        return new ActionFields(facts.grant(), rules, new AmountAccess(debit, credit), selfOnly);
    }

    private void filterRows(ObjectNode body, Query query) {
        if (query.keyword() == null) return;
        ArrayNode selected = json.createArrayNode();
        for (var row : body.path("rows")) {
            boolean matches = java.util.stream.Stream.of("subjectCode", "subjectName", "summary")
                .anyMatch(field -> row.path(field).asText("").toLowerCase(java.util.Locale.ROOT).contains(query.keyword()));
            if (matches) selected.add(row);
        }
        body.set("rows", selected);
    }

    private void projectBalance(ObjectNode body, Query query, LedgerService.QuerySources source, boolean selfOnly) {
        ArrayNode facts = (ArrayNode) body.get("rows");
        boolean yearKnown = Integer.valueOf(1).equals(source.opening().month());
        Map<String, ObjectNode> nodes = new java.util.TreeMap<>();
        // 所有字段权限共用科目元数据选行，不能由金额是否非零暴露隐藏金额。
        if (!selfOnly) for (var subject : source.subjects().values()) {
            nodes.put(subject.subjectCode(), balanceHeader(json.createObjectNode().put("subjectCode", subject.subjectCode())
                .put("subjectName", subject.subjectName()).put("category", subject.category()).put("direction", subject.direction())));
        }
        for (var opening : source.opening().rows()) {
            if (opening.subjectCode() == null || opening.subjectCode().isBlank()) throw incomplete("余额表期初科目来源无法核实");
            nodes.computeIfAbsent(opening.subjectCode(), code -> balanceHeader(json.createObjectNode().put("subjectCode", code)
                .put("subjectName", opening.subjectName()).put("category", opening.category()).put("direction", opening.direction())));
        }
        if (!selfOnly) for (var entry : source.voucherFacts().entries()) {
            if (entry.subjectCode == null || entry.subjectCode.isBlank()) throw incomplete("余额表科目来源无法核实");
            nodes.computeIfAbsent(entry.subjectCode, code -> balanceHeader(json.createObjectNode().put("subjectCode", code)
                .put("subjectName", entry.subjectName).putNull("category").putNull("direction")));
        }
        for (var fact : facts) {
            if (!fact.path("subjectCode").isTextual() || fact.path("subjectCode").asText().isBlank()) {
                throw incomplete("余额表科目来源无法核实");
            }
            var row = (ObjectNode) fact;
            nodes.put(row.path("subjectCode").asText(), balanceHeader(row));
        }
        Map<String, String> parents = new LinkedHashMap<>();
        for (var fact : facts) {
            String original = fact.path("subjectCode").asText();
            String code = original;
            var visited = new java.util.HashSet<String>();
            while (code != null && !code.isBlank()) {
                if (!visited.add(code)) throw incomplete("余额表科目层级存在循环");
                var subject = source.subjects().get(code);
                if (subject == null && !code.equals(original)) throw incomplete("余额表父级科目来源无法核实");
                ObjectNode target = nodes.get(code);
                if (target == null) {
                    var header = json.createObjectNode().put("subjectCode", code).put("subjectName", subject.subjectName())
                        .put("category", subject.category()).put("direction", subject.direction());
                    target = balanceHeader(header);
                    nodes.put(code, target);
                }
                for (String field : BALANCE_SUM_FIELDS) {
                    if (target.path(field).isNull() || fact.path(field).isNull()) target.putNull(field);
                    else target.put(field, decimal(target, field).add(decimal(fact, field)).toPlainString());
                }
                String parent = subject == null ? null : subject.parentCode();
                parents.put(code, parent == null ? "" : parent);
                code = parent;
            }
        }
        ArrayNode selected = json.createArrayNode();
        for (var entry : nodes.entrySet()) {
            String code = entry.getKey();
            ObjectNode row = entry.getValue();
            if (!yearKnown) { row.putNull("yearToDateDebit"); row.putNull("yearToDateCredit"); }
            BigDecimal opening = decimal(row, "openingDebit").subtract(decimal(row, "openingCredit"));
            BigDecimal closing = opening.add(decimal(row, "periodDebit")).subtract(decimal(row, "periodCredit"));
            row.put("openingDebit", opening.max(BigDecimal.ZERO).toPlainString());
            row.put("openingCredit", opening.min(BigDecimal.ZERO).negate().toPlainString());
            row.put("closingDebit", closing.max(BigDecimal.ZERO).toPlainString());
            row.put("closingCredit", closing.min(BigDecimal.ZERO).negate().toPlainString());
            String direction = closing.signum() > 0 ? "DEBIT" : closing.signum() < 0 ? "CREDIT" : null;
            row.put("balanceDirection", direction);
            if (matchesBalanceRow(row, query, source.subjects().get(code))) selected.add(row);
        }
        ArrayNode selectedFacts = balanceContributors(selected, facts, parents);
        ObjectNode totals = balanceTotals(selectedFacts, yearKnown);
        ObjectNode summary = body.putObject("summary");
        for (String field : List.of("openingDebit", "openingCredit", "periodDebit", "periodCredit", "closingDebit", "closingCredit",
            "yearToDateDebit", "yearToDateCredit")) summary.set(field + "Total", totals.path(field).deepCopy());
        summary.put("balanced", decimal(totals, "periodDifference").signum() == 0);
        body.set("rows", selected);
        body.set(BALANCE_FACTS, selectedFacts);
        ArrayNode hierarchy = body.putArray(SUBJECT_PARENTS);
        parents.forEach((code, parent) -> hierarchy.addObject().put("subjectCode", code).put("parentCode", parent));
    }

    private boolean matchesBalanceRow(JsonNode row, Query query, com.fms.subject.AccountingSubjectResponse subject) {
        String code = row.path("subjectCode").asText();
        BalanceFilter filter = query.balanceFilter();
        if (filter.subjectCodeFrom() != null && code.compareTo(filter.subjectCodeFrom()) < 0
            || filter.subjectCodeTo() != null && code.compareTo(filter.subjectCodeTo()) > 0) return false;
        if (query.keyword() != null && !code.toLowerCase(java.util.Locale.ROOT).contains(query.keyword())
            && !row.path("subjectName").asText("").toLowerCase(java.util.Locale.ROOT).contains(query.keyword())) return false;
        if (!"ALL".equals(filter.subjectLevel()) && (subject == null || subject.level() < 1)) throw incomplete("余额表科目级次来源无法核实");
        if ("FIRST".equals(filter.subjectLevel()) && subject.level() != 1 || "LEAF".equals(filter.subjectLevel()) && !subject.leaf()) return false;
        return filter.balanceDirection() == null || filter.balanceDirection().equals(row.path("balanceDirection").asText(null));
    }

    private ObjectNode balanceHeader(JsonNode source) {
        ObjectNode header = json.createObjectNode();
        for (String field : List.of("subjectCode", "subjectName", "category", "direction")) header.set(field, source.path(field).deepCopy());
        for (String field : BALANCE_SUM_FIELDS) header.put(field, "0");
        return header;
    }

    private ArrayNode balanceContributors(ArrayNode displayed, ArrayNode facts, Map<String, String> parents) {
        var selected = new java.util.HashSet<String>();
        displayed.forEach(row -> selected.add(row.path("subjectCode").asText()));
        ArrayNode contributors = json.createArrayNode();
        for (var fact : facts) {
            String code = fact.path("subjectCode").asText();
            var visited = new java.util.HashSet<String>();
            while (code != null && !code.isBlank()) {
                if (!visited.add(code)) throw conflict("余额表冻结科目层级无效");
                if (selected.contains(code)) { contributors.add(fact); break; }
                code = parents.get(code);
            }
        }
        return contributors;
    }

    private ObjectNode balanceTotals(ArrayNode facts, boolean yearKnown) {
        return balanceTotals(facts, yearKnown, new AmountAccess(FieldAccessLevel.READ, FieldAccessLevel.READ));
    }

    private ObjectNode balanceTotals(ArrayNode facts, boolean yearKnown, AmountAccess access) {
        ObjectNode totals = json.createObjectNode();
        for (String field : List.of("openingDebit", "openingCredit", "periodDebit", "periodCredit", "closingDebit", "closingCredit",
            "yearToDateDebit", "yearToDateCredit")) {
            if (access.forField(field) == FieldAccessLevel.HIDDEN) continue;
            if (!yearKnown && field.startsWith("yearToDate")) { totals.putNull(field); continue; }
            sumAmount(totals, field, facts, access.forField(field));
        }
        if (access.canReadPlain()) {
            totals.put("periodDifference", decimal(totals, "periodDebit").subtract(decimal(totals, "periodCredit")).toPlainString());
        } else if (access.combined() == FieldAccessLevel.MASKED) totals.put("periodDifference", "***");
        return totals;
    }

    private static BigDecimal decimal(JsonNode row, String field) { return new BigDecimal(row.path(field).asText()); }

    private Identity identity() {
        JwtUserPrincipal principal = permissions.currentPrincipal();
        if (principal.isCrossTenant() || !principal.tenantCode().equals(principal.homeTenantCode())) throw forbidden();
        UUID session = principal.passwordSession() != null ? principal.passwordSession().sessionId()
            : principal.wecomSession() == null ? null : principal.wecomSession().sessionId();
        return new Identity(principal.userId(), principal.tenantCode(), principal.authenticationSource(), session);
    }

    private void projectAmounts(JsonNode node, AmountAccess access) {
        if (access.canReadPlain()) return;
        if (node.isObject()) {
            ObjectNode object = (ObjectNode) node;
            var names = new java.util.ArrayList<String>();
            object.fieldNames().forEachRemaining(names::add);
            for (String name : names) {
                if (AMOUNTS.contains(name)) {
                    var fieldAccess = access.forField(name);
                    if (fieldAccess == FieldAccessLevel.HIDDEN) object.remove(name);
                    else if (fieldAccess == FieldAccessLevel.MASKED && !object.get(name).isNull()) object.put(name, "***");
                } else if (AMOUNT_DERIVATIONS.contains(name) && !access.canReadPlain()) object.remove(name);
                else projectAmounts(object.get(name), access);
            }
        } else if (node.isArray()) node.forEach(child -> projectAmounts(child, access));
    }

    private void omitUnattributedBalances(JsonNode node) {
        if (node instanceof ObjectNode object) {
            object.remove(AMOUNT_DERIVATIONS);
            for (String field : UNATTRIBUTED_BALANCES) {
                if (object.has(field)) object.putNull(field);
            }
        }
        if (node.isContainerNode()) node.forEach(this::omitUnattributedBalances);
    }

    private ObjectNode page(String reference, Snapshot snapshot, int number) {
        var frozen = readResponse(snapshot.response());
        ObjectNode body = frozen.body();
        ArrayNode all = (ArrayNode) body.get("rows");
        int count = all.size();
        int pages = (int) (((long) count + snapshot.pageSize() - 1) / snapshot.pageSize());
        if (number > Math.max(1, pages)) throw invalid("页码超出查询结果范围");
        int start = (number - 1) * snapshot.pageSize();
        int end = Math.min(count, start + snapshot.pageSize());
        ArrayNode items = json.createArrayNode();
        for (int index = start; index < end; index++) items.add(all.get(index));
        body.set("rows", items); body.set("items", items);
        body.put("querySnapshotRef", reference); body.put("queryDigest", snapshot.queryDigest());
        body.put("expiresAt", snapshot.expiresAt().toString()); body.put("totalCount", Integer.toString(count));
        body.put("pageNo", number); body.put("pageSize", snapshot.pageSize()); body.put("totalPages", pages);
        body.put("isLastPage", number >= pages);
        if (number < pages) body.put("nextCursor", cursor(number + 1, reference, snapshot)); else body.putNull("nextCursor");
        body.set("rangeTotals", totals(all, snapshot.amountAccess(), snapshot.query().kind(), frozen, true, snapshot.selfOnly()));
        body.set("pageTotals", totals(items, snapshot.amountAccess(), snapshot.query().kind(), frozen, false, snapshot.selfOnly()));
        body.putNull("openingCarry");
        if (!snapshot.selfOnly() && snapshot.query().kind() == Kind.DETAIL && !items.isEmpty()
            && snapshot.amountAccess().canReadPlain()) {
            var first = items.get(0);
            String firstSubject = first.path("subjectCode").asText();
            boolean singleLedger = body.path("subjectCode").isTextual()
                || java.util.stream.IntStream.range(1, items.size())
                    .allMatch(index -> firstSubject.equals(items.get(index).path("subjectCode").asText()));
            if (singleLedger) {
                BigDecimal carry = decimal(first, "balance").subtract(decimal(first, "debitAmount"))
                    .add(decimal(first, "creditAmount"));
                body.put("openingCarry", carry.toPlainString());
            }
        }
        return body;
    }

    ObjectNode print(Query query, String reference, String digest) {
        Output output = verifiedOutput(query, reference, digest, "ledger:print");
        Snapshot snapshot = output.snapshot();
        var frozen = readResponse(snapshot.response());
        ObjectNode response = frozen.body();
        projectAmounts(response, output.amountAccess());
        projectAmounts(frozen.balanceFacts(), output.amountAccess());
        response.set("rangeTotals", totals((ArrayNode) response.get("rows"), output.amountAccess(), query.kind(), frozen, true,
            snapshot.selfOnly()));
        response.put("querySnapshotRef", reference); response.put("queryDigest", digest);
        response.put("expiresAt", snapshot.expiresAt().toString());
        response.put("totalCount", Integer.toString(response.path("rows").size()));
        auditOutput(output, ReadAction.PRINT, "PRINT", response.path("rows").size());
        return response;
    }

    Query outputQuery(String ledgerType, String reference, String digest) {
        if (reference == null || digest == null) throw invalid("请先查询账簿并提供原快照");
        Snapshot snapshot = lookup(reference);
        if (snapshot.query().kind() != kind(ledgerType) || !snapshot.queryDigest().equals(digest)
            || !snapshot.identity().equals(identity())) throw forbidden();
        return snapshot.query();
    }

    static Kind kind(String ledgerType) {
        if (ledgerType == null) throw invalid("账簿类型无效");
        return switch (ledgerType) {
            case "trial-balance" -> Kind.BALANCE;
            case "general" -> Kind.GENERAL;
            case "detail" -> Kind.DETAIL;
            case "journal", "cash-bank-journal" -> Kind.JOURNAL;
            default -> throw invalid("账簿类型无效");
        };
    }

    LedgerFileResponse export(Query query, String reference, String digest, String format) {
        if (format == null || !Set.of("csv", "xlsx", "CSV", "XLSX").contains(format)) throw invalid("账簿导出格式无效");
        Output output = verifiedOutput(query, reference, digest, "ledger:export");
        Snapshot snapshot = output.snapshot();
        var frozen = readResponse(snapshot.response());
        var body = frozen.body();
        projectAmounts(body, output.amountAccess());
        projectAmounts(frozen.balanceFacts(), output.amountAccess());
        Map<String, String> columns = outputColumns(query.kind(), query.includeUnposted());
        var rows = new java.util.ArrayList<List<String>>();
        rows.add(List.of(query.includeUnposted() ? "非正式/试算" : "正式口径", query.tenantCode(), Integer.toString(snapshot.range().year()),
            snapshot.range().startDate().toString(), snapshot.range().endDate().toString()));
        if (body.hasNonNull("detailStartPeriod")) {
            rows.add(List.of("系统明细账起始期间", body.get("detailStartPeriod").asText()));
        }
        if (!"COMPLETE".equals(body.path("scopeCompleteness").asText())) {
            for (var missing : body.path("missingRanges")) rows.add(List.of("范围说明", missing.path("message").asText()));
        }
        columns.entrySet().removeIf(entry -> AMOUNTS.contains(entry.getKey()) && output.amountAccess().forField(entry.getKey()) == FieldAccessLevel.HIDDEN
            || (snapshot.selfOnly() || !output.amountAccess().canReadPlain()) && AMOUNT_DERIVATIONS.contains(entry.getKey())
            || !body.path("rows").isEmpty() && !body.path("rows").get(0).has(entry.getKey()));
        rows.add(List.copyOf(columns.values()));
        for (JsonNode source : body.path("rows")) {
            var row = new java.util.ArrayList<String>();
            for (String field : columns.keySet()) {
                row.add(outputValue(field, source.get(field)));
            }
            rows.add(List.copyOf(row));
        }
        if (query.kind() == Kind.GENERAL || query.kind() == Kind.BALANCE) {
            JsonNode range = totals((ArrayNode) body.get("rows"), output.amountAccess(), query.kind(), frozen, true,
                snapshot.selfOnly());
            var summary = new java.util.ArrayList<String>();
            for (String field : columns.keySet()) {
                summary.add("subjectCode".equals(field) ? "查询范围合计" : outputValue(field, range.get(field)));
            }
            rows.add(List.copyOf(summary));
            if (query.includeUnposted() && query.kind() == Kind.BALANCE && output.amountAccess().canReadPlain()
                && range.hasNonNull("periodDifference")) {
                rows.add(List.of("查询范围借贷差额", range.get("periodDifference").asText()));
            }
        }
        boolean excel = "xlsx".equalsIgnoreCase(format);
        String content = excel ? LedgerXlsxSupport.toBase64Workbook(rows) : csv(rows);
        auditOutput(output, ReadAction.EXPORT, excel ? "XLSX" : "CSV", body.path("rows").size());
        return new LedgerFileResponse("ledger-" + query.kind().name().toLowerCase(java.util.Locale.ROOT) + (excel ? ".xlsx" : ".csv"),
            excel ? "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" : "text/csv;charset=utf-8", content);
    }

    private void auditOutput(Output output, ReadAction action, String format, int rowCount) {
        Snapshot snapshot = output.snapshot();
        ObjectNode facts = json.createObjectNode().put("format", format).put("rowCount", rowCount);
        revalidate(snapshot, action.permission, null, null, current -> {
            if (current.outputAuthorization() == null
                || !output.authorityDigest().equals(digest(encode(current.outputAuthorization())))) throw forbidden();
            appendReadAudit(snapshot, action, subjectTarget(snapshot.query()), facts);
        });
    }

    private static String subjectTarget(Query query) {
        return query.subjectId() == null ? Objects.toString(query.subjectCode(), query.kind().name()) : query.subjectId();
    }

    private void appendReadAudit(Snapshot snapshot, ReadAction action, String target, ObjectNode after) {
        if (auditRoutes == null || businessAuditWriter == null) throw new IllegalStateException("账簿读取成功审计未装配");
        Query query = snapshot.query();
        var range = snapshot.range();
        var scopeFacts = json.createObjectNode().put("kind", query.kind().name()).put("year", range.year())
            .put("startDate", range.startDate().toString()).put("endDate", range.endDate().toString())
            .put("basis", query.includeUnposted() ? "TRIAL" : "FORMAL").put("queryDigest", snapshot.queryDigest())
            .put("subjectCode", query.subjectCode()).put("subjectId", query.subjectId());
        var auxiliary = query.stableAuxiliary();
        if (auxiliary != null) {
            scopeFacts.put("auxiliaryTypeId", auxiliary.typeId())
                .put("auxiliaryValueId", Objects.toString(auxiliary.valueId(), null))
                .put("auxiliaryGroupId", Objects.toString(auxiliary.groupId(), null));
        } else if (query.dimensionCode() != null) {
            scopeFacts.put("auxiliaryTypeCode", query.dimensionCode()).put("auxiliaryValueCode", query.dimensionValueCode());
        }
        try (var transaction = contexts.requireCurrent()) {
            var proof = new ReadAuditProof(snapshot.tenantId(), query.tenantCode(), transaction);
            var scope = auditRoutes.currentLedgerReadAuditAppend(proof);
            var facts = new TenantBusinessAuditWriter.ActionFacts("09", action.auditName, "账簿", target, action.auditName);
            businessAuditWriter.begin(scope, facts).appendSuccess(scopeFacts.toString(), after.toString());
        }
    }

    private enum ReadAction {
        QUERY(null, "账簿查询"), DERIVE(null, "账簿穿透"), DRILL("ledger:voucher.drill", "账簿穿透凭证"),
        EXPORT("ledger:export", "账簿导出"), PRINT("ledger:print", "账簿打印");

        private final String permission;
        private final String auditName;

        ReadAction(String permission, String auditName) {
            this.permission = permission;
            this.auditName = auditName;
        }
    }

    /** 只在账簿结果与当前权限复核一致时，由本企读取事务签发。 */
    public static final class ReadAuditProof {
        private final long tenantId;
        private final String tenantCode;
        private final PrimaryTransactionContexts.CurrentTransaction transaction;
        private boolean claimed;

        private ReadAuditProof(long tenantId, String tenantCode, PrimaryTransactionContexts.CurrentTransaction transaction) {
            this.tenantId = tenantId;
            this.tenantCode = tenantCode;
            this.transaction = transaction;
        }

        public void claimSource(long currentTenantId, String currentTenantCode, Connection connection) {
            transaction.assertBound(connection);
            if (claimed || currentTenantId != tenantId || !tenantCode.equals(currentTenantCode)) throw forbidden();
            claimed = true;
        }
    }

    private Output verifiedOutput(Query query, String reference, String digest, String permission) {
        return verifiedOutput(query, reference, digest, permission, null);
    }

    private Output verifiedOutput(Query query, String reference, String digest, String permission, Long voucherId) {
        if (reference == null || digest == null) throw invalid("请先查询账簿并提供原快照");
        Snapshot snapshot = lookup(reference);
        if (!snapshot.query().equals(query) || !snapshot.queryDigest().equals(digest)) throw conflict("输出条件与原账簿快照不符");
        if (!snapshot.identity().equals(identity())) throw forbidden();
        Captured current = revalidate(snapshot, permission, voucherId, null);
        if (current.outputAuthorization() == null) throw forbidden();
        if (!snapshot.selfOnly() && current.outputAuthorization().selfOnly()) throw forbidden();
        AmountAccess access = snapshot.amountAccess().restrict(current.outputAuthorization().amountAccess());
        if (!access.canReadPlain() && ancestry(snapshot).stream().map(Snapshot::query)
            .anyMatch(candidate -> candidate.balanceFilter().balanceDirection() != null || candidate.generalFilter().hideZero())) {
            throw new BusinessException(403101, "当前输出字段权限不允许使用所选金额筛选", HttpStatus.FORBIDDEN);
        }
        return new Output(snapshot, access, digest(encode(current.outputAuthorization())), current.voucherProof());
    }

    ObjectNode drillVoucher(Query query, String reference, String digest, String sourceRowKey) {
        if (query.kind() != Kind.DETAIL && query.kind() != Kind.JOURNAL) throw invalid("该账簿不能直接打开凭证");
        if (sourceRowKey == null || !sourceRowKey.matches("[1-9][0-9]{0,18}")) throw invalid("原账簿分录标识无效");
        Snapshot snapshot = lookup(reference);
        if (!snapshot.identity().equals(identity())) throw forbidden();
        if (!snapshot.query().equals(query) || !snapshot.queryDigest().equals(digest)) throw conflict("原查询快照与下钻条件不符");
        JsonNode matched = null;
        for (JsonNode row : readResponse(snapshot.response()).body().path("rows")) {
            if (!sourceRowKey.equals(row.path("sourceRowKey").asText())) continue;
            if (matched != null) throw conflict("原账簿分录标识重复");
            matched = row;
        }
        if (matched == null) throw conflict("所选分录不属于原查询范围");
        long voucherId = Long.parseLong(matched.path("voucherId").asText());
        String permission = ReadAction.DRILL.permission;
        var output = verifiedOutput(query, reference, digest, permission, voucherId);
        ObjectNode detail;
        try {
            detail = ledgers.voucherDetail(voucherId, source -> {
                if (!output.voucherProof().equals(voucherProof(source, voucherId))) throw voucherChanged();
            });
        } catch (BusinessException failure) {
            if (failure.status() == HttpStatus.NOT_FOUND) verifiedOutput(query, reference, digest, permission);
            throw failure;
        }
        projectAmounts(detail, output.amountAccess());
        revalidate(snapshot, permission, voucherId, null, current -> {
            if (current.outputAuthorization() == null
                || !output.authorityDigest().equals(digest(encode(current.outputAuthorization())))) throw forbidden();
            if (!Objects.equals(output.voucherProof(), current.voucherProof())) throw voucherChanged();
            var facts = json.createObjectNode().put("voucherId", Long.toString(voucherId)).put("entryId", sourceRowKey);
            appendReadAudit(snapshot, ReadAction.DRILL, Long.toString(voucherId), facts);
        });
        return detail;
    }

    private String voucherProof(LedgerSourceFacts source, long voucherId) {
        var headers = source.vouchers().stream().filter(row -> Long.valueOf(voucherId).equals(row.voucherId)).toList();
        if (headers.size() != 1) throw voucherChanged();
        var entries = source.entries().stream().filter(row -> Long.valueOf(voucherId).equals(row.voucherId))
            .sorted(java.util.Comparator.comparing(row -> row.entryOrdinal)).toList();
        Set<Long> ids = entries.stream().map(row -> row.entryId).collect(java.util.stream.Collectors.toSet());
        var auxiliary = source.auxiliaries().stream().filter(row -> ids.contains(row.entryId))
            .sorted(java.util.Comparator.comparing((VoucherCoreRow.EntryAuxiliary row) -> row.entryId)
                .thenComparing(row -> row.auxiliaryOrdinal)).toList();
        var combinations = source.combinations().stream().filter(row -> ids.contains(row.entryId)).toList();
        ObjectNode header = json.valueToTree(headers.getFirst());
        header.remove("ledgerPeriodMatches");
        return digest(encode(List.of(header, entries, auxiliary, combinations)));
    }

    private static BusinessException voucherChanged() {
        return new BusinessException(409102, "凭证或原账簿来源已变化，请重新查询", HttpStatus.CONFLICT);
    }

    private static Map<String, String> outputColumns(Kind kind, boolean trial) {
        Map<String, String> columns = new LinkedHashMap<>();
        columns.put("subjectCode", "科目编码"); columns.put("subjectName", "科目名称");
        if (kind == Kind.BALANCE) {
            columns.put("balanceDirection", "余额方向");
            columns.put("openingDebit", "期初借方"); columns.put("openingCredit", "期初贷方");
            columns.put("periodDebit", "本期借方"); columns.put("periodCredit", "本期贷方");
            columns.put("closingDebit", "期末借方"); columns.put("closingCredit", "期末贷方");
            columns.put("yearToDateDebit", "本年累计借方"); columns.put("yearToDateCredit", "本年累计贷方");
        } else if (kind == Kind.GENERAL) {
            columns.put("year", "年度"); columns.put("month", "月份"); columns.put("openingDirection", "期初方向");
            columns.put("openingBalance", "期初余额"); columns.put("periodDebit", "本期借方"); columns.put("periodCredit", "本期贷方");
            columns.put("yearDebit", "本年累计借方"); columns.put("yearCredit", "本年累计贷方");
            columns.put("closingDirection", "期末方向"); columns.put("closingBalance", "期末余额");
        } else {
            columns.put("voucherDate", "凭证日期"); columns.put("internalNo", "内部编号"); columns.put("formalNo", "正式编号");
            if (trial) columns.put("voucherStatus", "凭证状态");
            columns.put("summary", "摘要"); columns.put("debitAmount", "借方金额"); columns.put("creditAmount", "贷方金额");
            columns.put("balance", "余额");
        }
        return columns;
    }

    private static String outputValue(String field, JsonNode value) {
        if ("balanceDirection".equals(field) && value != null && value.isNull()) return "平";
        if (value == null || value.isNull()) return "—";
        if ("balanceDirection".equals(field)) return "DEBIT".equals(value.asText()) ? "借" : "贷";
        return AMOUNTS.contains(field) && !"***".equals(value.asText())
            ? new BigDecimal(value.asText()).setScale(2, java.math.RoundingMode.HALF_UP).toPlainString() : value.asText();
    }

    private static String csv(List<List<String>> rows) {
        StringBuilder content = new StringBuilder("\uFEFF");
        for (var row : rows) {
            for (int index = 0; index < row.size(); index++) {
                if (index > 0) content.append(',');
                String value = row.get(index);
                String check = value.stripLeading();
                if (!check.isEmpty() && "=+@-".indexOf(check.charAt(0)) >= 0 && !check.matches("-?[0-9]+(?:[.][0-9]+)?")) value = "'" + value;
                content.append('"').append(value.replace("\"", "\"\"")).append('"');
            }
            content.append("\r\n");
        }
        return content.toString();
    }

    private JsonNode totals(ArrayNode rows, AmountAccess access, Kind kind, FrozenResponse frozen, boolean range, boolean selfOnly) {
        Map<String, String> parents = frozen.subjectParents();
        if (kind == Kind.BALANCE) {
            var totals = balanceTotals(balanceContributors(rows, frozen.balanceFacts(), parents),
                frozen.body().path("summary").path("yearToDateDebitTotal").isTextual()
                    || frozen.body().path("summary").path("yearToDateCreditTotal").isTextual(), access);
            if (selfOnly) omitUnattributedBalances(totals);
            return totals;
        }
        ArrayNode contributors = rows;
        if (kind == Kind.GENERAL) {
            contributors = json.createArrayNode();
            var selected = new java.util.HashMap<String, Set<String>>();
            for (var row : rows) {
                String period = row.path("year").asText() + ":" + row.path("month").asText();
                selected.computeIfAbsent(period, ignored -> new java.util.HashSet<>()).add(row.path("subjectCode").asText());
            }
            for (var row : rows) {
                String period = row.path("year").asText() + ":" + row.path("month").asText();
                String parent = parents.get(row.path("subjectCode").asText());
                var visited = new java.util.HashSet<String>();
                boolean covered = false;
                while (parent != null && !parent.isBlank()) {
                    if (!visited.add(parent)) throw conflict("账簿冻结科目层级无效，请重新查询");
                    if (selected.get(period).contains(parent)) { covered = true; break; }
                    parent = parents.get(parent);
                }
                if (!covered) contributors.add(row);
            }
        }
        ObjectNode totals = json.createObjectNode();
        for (String field : List.of("periodDebit", "periodCredit", "debitAmount", "creditAmount")) {
            if (contributors.isEmpty() || !contributors.get(0).has(field)) continue;
            sumAmount(totals, field, contributors, access.forField(field));
        }
        if (kind == Kind.GENERAL && range && !contributors.isEmpty()) {
            int firstMonth = 12, lastMonth = 1;
            for (var row : contributors) { firstMonth = Math.min(firstMonth, row.path("month").asInt()); lastMonth = Math.max(lastMonth, row.path("month").asInt()); }
            ArrayNode first = json.createArrayNode(), last = json.createArrayNode();
            for (var row : contributors) {
                if (row.path("month").asInt() == firstMonth) first.add(row);
                if (row.path("month").asInt() == lastMonth) last.add(row);
            }
            sumGeneralBalance(totals, first, "opening", access.combined());
            sumGeneralBalance(totals, last, "closing", access.combined());
            for (String field : List.of("yearDebit", "yearCredit")) sumAmount(totals, field, last, access.forField(field));
        }
        if (selfOnly) omitUnattributedBalances(totals);
        return totals;
    }

    private void sumGeneralBalance(ObjectNode totals, ArrayNode rows, String prefix, FieldAccessLevel access) {
        if (access == FieldAccessLevel.HIDDEN) return;
        String amountField = prefix + "Balance", directionField = prefix + "Direction";
        if (access == FieldAccessLevel.MASKED) { totals.put(amountField, "***"); return; }
        BigDecimal amount = BigDecimal.ZERO;
        for (var row : rows) {
            if (row.path(amountField).isNull()) { totals.putNull(amountField); return; }
            BigDecimal value = decimal(row, amountField);
            String direction = row.path(directionField).asText();
            if (!Set.of("借", "贷", "平").contains(direction)) throw incomplete("总账余额方向来源无法核实");
            amount = amount.add("贷".equals(direction) ? value.negate() : value);
        }
        totals.put(amountField, amount.abs().toPlainString());
        totals.put(directionField, amount.signum() > 0 ? "借" : amount.signum() < 0 ? "贷" : "平");
    }

    private void sumAmount(ObjectNode totals, String field, ArrayNode facts, FieldAccessLevel access) {
        if (access == FieldAccessLevel.HIDDEN) return;
        if (access == FieldAccessLevel.MASKED) {
            boolean unknown = false;
            for (var fact : facts) { if (fact.path(field).isNull()) { unknown = true; break; } }
            if (unknown) totals.putNull(field); else totals.put(field, "***");
            return;
        }
        BigDecimal amount = BigDecimal.ZERO;
        for (var fact : facts) {
            if (fact.path(field).isNull()) { totals.putNull(field); return; }
            amount = amount.add(decimal(fact, field));
        }
        totals.put(field, amount.toPlainString());
    }

    private synchronized String reserveSnapshot(Snapshot snapshot) {
        Instant now = Instant.now();
        var expired = snapshots.entrySet().iterator();
        while (expired.hasNext()) {
            CachedSnapshot cached = expired.next().getValue();
            Snapshot value = cached.snapshot;
            if (cached.published && !now.isBefore(value.expiresAt())) { retainedBytes -= value.weight(); expired.remove(); }
        }
        if (snapshots.size() >= 128 || snapshot.weight() > SNAPSHOT_BYTES
            || retainedBytes + snapshot.weight() > CACHE_BYTES) {
            throw new BusinessException(409104, "账簿快照空间不足，请稍后重新查询", HttpStatus.CONFLICT);
        }
        String reference;
        do { byte[] bytes = new byte[32]; random.nextBytes(bytes); reference = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes); }
        while (snapshots.containsKey(reference));
        snapshots.put(reference, new CachedSnapshot(snapshot)); retainedBytes += snapshot.weight();
        return reference;
    }

    private synchronized ObjectNode publishPage(PreparedPage page) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("账簿快照发布前事务尚未释放");
        }
        CachedSnapshot cached = snapshots.get(page.reference());
        if (cached == null || cached.published) throw expired();
        cached.published = true;
        return page.body();
    }

    private synchronized void discardReservedSnapshot(String reference) {
        CachedSnapshot cached = snapshots.get(reference);
        if (cached != null && !cached.published) {
            retainedBytes -= cached.snapshot.weight();
            snapshots.remove(reference);
        }
    }

    private synchronized Snapshot lookup(String reference) {
        if (!reference.matches("[A-Za-z0-9_-]{43}")) throw expired();
        CachedSnapshot cached = snapshots.get(reference);
        if (cached == null || !cached.published) throw expired();
        Snapshot snapshot = cached.snapshot;
        if (!Instant.now().isBefore(snapshot.expiresAt())) {
            snapshots.remove(reference); retainedBytes -= snapshot.weight(); throw expired();
        }
        return snapshot;
    }

    private String cursor(int page, String reference, Snapshot snapshot) {
        byte[] signature = sign(page, reference, snapshot);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(ByteBuffer.allocate(36).putInt(page).put(signature).array());
    }

    private int cursorPage(String token, String reference, Snapshot snapshot) {
        try {
            byte[] bytes = Base64.getUrlDecoder().decode(token);
            if (bytes.length != 36) throw invalid("账簿游标无效");
            int page = ByteBuffer.wrap(bytes).getInt();
            if (page < 1 || !MessageDigest.isEqual(java.util.Arrays.copyOfRange(bytes, 4, 36), sign(page, reference, snapshot))) {
                throw invalid("账簿游标无效");
            }
            return page;
        } catch (IllegalArgumentException invalid) { throw invalid("账簿游标无效"); }
    }

    private byte[] sign(int page, String reference, Snapshot snapshot) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256"); mac.init(new SecretKeySpec(cursorKey, "HmacSHA256"));
            return mac.doFinal((reference + "/" + snapshot.queryDigest() + "/" + page).getBytes(StandardCharsets.UTF_8));
        } catch (java.security.GeneralSecurityException failure) { throw new IllegalStateException("账簿游标签发失败"); }
    }

    private byte[] encode(Object value) {
        try {
            var output = new java.io.ByteArrayOutputStream();
            try (var bounded = new java.io.FilterOutputStream(output) {
                private int written;
                @Override public void write(int value) throws IOException {
                    if (++written > SNAPSHOT_BYTES) throw new IOException("查询来源超出快照容量");
                    out.write(value);
                }
                @Override public void write(byte[] bytes, int offset, int length) throws IOException {
                    if (length > SNAPSHOT_BYTES - written) throw new IOException("查询来源超出快照容量");
                    written += length; out.write(bytes, offset, length);
                }
            }) { json.writeValue(bounded, value); }
            return output.toByteArray();
        } catch (IOException failure) { throw new BusinessException(409104, "账簿查询无法完整冻结，请缩小范围后重查", HttpStatus.CONFLICT); }
    }

    private FrozenResponse readResponse(byte[] bytes) {
        try {
            ObjectNode body = (ObjectNode) json.readTree(bytes);
            JsonNode hierarchy = body.remove(SUBJECT_PARENTS);
            JsonNode balanceFacts = body.remove(BALANCE_FACTS);
            Map<String, String> parents = new LinkedHashMap<>();
            if (hierarchy != null) hierarchy.forEach(row -> parents.put(row.path("subjectCode").asText(), row.path("parentCode").asText("")));
            return new FrozenResponse(body, Map.copyOf(parents), balanceFacts == null ? json.createArrayNode() : (ArrayNode) balanceFacts);
        }
        catch (IOException failure) { throw expired(); }
    }
    private static String digest(byte[] bytes) {
        try { return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (java.security.NoSuchAlgorithmException failure) { throw new IllegalStateException("账簿摘要算法不可用"); }
    }
    private static BusinessException invalid(String message) { return new BusinessException(400101, message, HttpStatus.BAD_REQUEST); }
    private static BusinessException conflict(String message) { return new BusinessException(409101, message, HttpStatus.CONFLICT); }
    private static BusinessException incomplete(String message) { return new BusinessException(409104, message, HttpStatus.CONFLICT); }
    private static BusinessException forbidden() { return new BusinessException(403101, "账簿当前授权范围无法完整执行，请重新查询", HttpStatus.FORBIDDEN); }
    private static BusinessException expired() { return new BusinessException(409104, "账簿查询快照已失效，请重新查询", HttpStatus.CONFLICT); }
}
