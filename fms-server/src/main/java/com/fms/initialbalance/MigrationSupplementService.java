package com.fms.initialbalance;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fms.audit.TenantBusinessAuditWriter;
import com.fms.auth.CurrentTenantEffectivePermissionsReader;
import com.fms.auth.CurrentTenantMemberReader;
import com.fms.common.exception.BusinessException;
import com.fms.period.AccountingPeriodService;
import com.fms.role.DataScope;
import com.fms.security.PermissionService;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantTableRouteService;
import com.fms.tenant.TenantTableRouteService.AccountingBusinessAction;
import com.fms.tenant.TenantTableRouteService.AccountingBusinessReadScope;
import com.fms.tenant.TenantTableRouteService.AccountingBusinessWriteScope;
import com.fms.tenant.TenantTableRouteService.BusinessWriteRoute;
import com.fms.tenant.TenantTransactionWriteLock;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ThreadLocalRandom;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 首次余额迁移的独立用途明细，不从普通期初余额推断未提供的历史事实。 */
@Service
public final class MigrationSupplementService {
    private static final String VIEW = "balance:view";
    private static final String MANAGE = "balance:manage";
    private static final int PAGE_SIZE = 50;
    private static final LocalDate EARLIEST_DATE = LocalDate.of(1000, 1, 1);
    private static final LocalDate LATEST_DATE = LocalDate.of(9999, 12, 31);
    private static final BigDecimal MAX_AMOUNT = new BigDecimal("999999999999.999999");
    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Shanghai");
    private static final ObjectMapper JSON = new ObjectMapper();

    private final TenantTableRouteService routes;
    private final AccountingPeriodService periods;
    private final InitialBalanceMapper balances;
    private final MigrationSupplementMapper supplements;
    private final CurrentTenantMemberReader members;
    private final CurrentTenantEffectivePermissionsReader permissions;
    private final PermissionService principal;
    private final SqlSessionTemplate sessions;
    private final TenantTransactionWriteLock writeLock;
    private final TenantBusinessAuditWriter audit;
    private final MigrationSupplementFactAuthority facts;
    private final MigrationSupplementOpeningEvidence openingEvidence;
    private final TransactionTemplate transaction;

    public MigrationSupplementService(TenantTableRouteService routes, AccountingPeriodService periods,
        InitialBalanceMapper balances, MigrationSupplementMapper supplements, CurrentTenantMemberReader members,
        CurrentTenantEffectivePermissionsReader permissions, PermissionService principal, SqlSessionTemplate sessions,
        TenantTransactionWriteLock writeLock, TenantBusinessAuditWriter audit, MigrationSupplementFactAuthority facts,
        MigrationSupplementOpeningEvidence openingEvidence,
        PlatformTransactionManager manager) {
        this.routes = routes;
        this.periods = periods;
        this.balances = balances;
        this.supplements = supplements;
        this.members = members;
        this.permissions = permissions;
        this.principal = principal;
        this.sessions = sessions;
        this.writeLock = writeLock;
        this.audit = audit;
        this.facts = facts;
        this.openingEvidence = openingEvidence;
        // 固定目录、公共成员和财务范围都在同一主连接上核实。
        transaction = new TransactionTemplate(manager);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public record Item(String supplementId, String revision, String purpose, String metricCode, int businessYear,
        LocalDate rangeStart, LocalDate rangeEnd, String direction, String functionalCurrency, String originalCurrency,
        String functionalAmount, String originalAmount, JsonNode basis, LocalDateTime operatedAt) { }

    public record Page(String migrationId, String revision, List<Item> items, Map<String, String> coverage,
        String nextCursor) { }

    public record OperationResult(String migrationId, String supplementId, String revision, String operationId,
        boolean changed, Item item) { }

    public record SaveRequest(@JsonDeserialize(using = RequestText.class) String operationId,
        @JsonDeserialize(using = RequestText.class) String expectedMigrationId,
        @JsonDeserialize(using = RequestText.class) String expectedRevision,
        @JsonDeserialize(using = RequestText.class) String supplementId,
        String purpose, String metricCode, int businessYear, LocalDate rangeStart, LocalDate rangeEnd, String direction,
        String functionalCurrency, String originalCurrency,
        @JsonDeserialize(using = RequestText.class) String functionalAmount,
        @JsonDeserialize(using = RequestText.class) String originalAmount, JsonNode basis) { }

    /** 十进制金额和长整型标识通过文本传输，防止请求在到达财务校验前发生浮点转换。 */
    public static final class RequestText extends JsonDeserializer<String> {
        @Override public String deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            if (parser.hasToken(JsonToken.VALUE_STRING)) return parser.getText();
            return context.reportInputMismatch(String.class, "迁移累计金额和标识必须使用字符串");
        }
    }

    enum Purpose { CASH_FLOW, COMPARATIVE, LEDGER_YTD, NORMAL_PROFIT, REPORT_OPENING }

    public Page list(String purposeText, String cursorText) {
        Purpose purpose = purposeText == null ? null : requirePurpose(purposeText);
        String tenant = currentHome(VIEW);
        return transaction.execute(status -> listCurrent(tenant, purpose, cursorText));
    }

    private Page listCurrent(String tenant, Purpose purpose, String cursorText) {
        var route = routes.currentView();
        final AccountingPeriodService.InitialBalanceBookkeeping bookkeeping;
        try (var scope = routes.currentInitialBalanceBookStart(tenant)) {
            bookkeeping = periods.initialBalanceBookkeeping(scope);
        }
        requireBalanceMode(bookkeeping);
        int year = YearMonth.parse(bookkeeping.bookStartPeriod()).getYear();
        var action = AccountingBusinessAction.BALANCE_VIEW;
        var trustedYear = routes.resolveAccountingBusinessYear(route, action, year);
        try (var scope = routes.currentAccountingBusinessRead(route, action, trustedYear)) {
            var visibility = visibility(scope, tenant, VIEW);
            var anchor = periods.initialBalancePeriod(scope, true);
            var headers = balances.readFirstMigration(scope);
            if (headers == null || headers.size() > 1) throw unverified();
            if (headers.isEmpty()) {
                if (cursorText != null) throw stale();
                return new Page(null, null, List.of(), unprovidedCoverage(), null);
            }
            var header = headers.getFirst();
            requireHeader(header, bookkeeping, anchor);
            Cursor cursor = readCursor(cursorText, visibility, header, purpose);
            var rows = supplements.pageLatest(scope, header.migrationId(), header.revision(), purposeName(purpose),
                cursor == null ? null : cursor.purpose().name(), cursor == null ? null : cursor.lastId(),
                visibility.filteredUserId(), visibility.filteredTenantId(), PAGE_SIZE + 1);
            if (rows.size() > PAGE_SIZE + 1) throw unverified();
            var page = rows.subList(0, Math.min(rows.size(), PAGE_SIZE));
            List<Item> items = page.stream().map(MigrationSupplementService::item).toList();
            String next = rows.size() == PAGE_SIZE + 1 ? cursorText(visibility, header, purpose, page.getLast()) : null;
            Map<String, String> coverage = new LinkedHashMap<>();
            for (Purpose candidate : Purpose.values()) {
                // 填过草稿仍没有正式覆盖证明。按当前可见行判断是否提供，避免从摘要推知无权读取的明细。
                boolean provided = !supplements.pageLatest(scope, header.migrationId(), header.revision(), candidate.name(),
                    null, null, visibility.filteredUserId(), visibility.filteredTenantId(), 1).isEmpty();
                coverage.put(candidate.name(), provided ? "UNKNOWN" : "NOT_PROVIDED");
            }
            if (!visibility.equals(visibility(scope, tenant, VIEW))) throw forbidden();
            scope.checkCurrentAction();
            return new Page(header.migrationId().toString(), header.revision().toString(), items, coverage, next);
        }
    }

    public OperationResult operation(String operationId) {
        byte[] key = operationBytes(operationId);
        String tenant = currentHome(MANAGE);
        return transaction.execute(status -> readOperation(tenant, operationId, key));
    }

    public OperationResult save(SaveRequest request) {
        String tenant = currentHome(MANAGE);
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new TenantLifecycleFenceException("余额迁移累计必须由独立服务事务保存");
        }
        SaveInput input = normalize(request);
        return transaction.execute(status -> saveCurrent(tenant, request, input));
    }

    private OperationResult saveCurrent(String tenant, SaveRequest request, SaveInput input) {
        var route = routes.currentExclusiveWrite();
        if (!tenant.equals(route.getTenantCode())) throw forbidden();
        writeLock.lock(tenant);
        var bookkeeping = bookkeeping(route);
        var action = AccountingBusinessAction.BALANCE_MANAGE;
        int year = YearMonth.parse(bookkeeping.bookStartPeriod()).getYear();
        var target = routes.resolveAccountingBusinessYear(route, action, year);
        try (var read = routes.currentAccountingBusinessRead(route, action, target);
             var write = routes.currentAccountingBusinessWrite(route, action, target)) {
            var actor = visibility(read, tenant, MANAGE);
            var header = InitialBalanceService.lockFirstMigration(balances, write, bookkeeping.bookStartFiscalYear());
            if (header != null && header.migrationId() != null) {
                requireHeader(header, bookkeeping, periods.initialBalancePeriod(read, true));
                var original = supplements.findOperation(write, header.migrationId(), actor.userId(), actor.tenantId(), input.key());
                if (original.size() > 1) throw unverified();
                if (!original.isEmpty()) {
                    var old = original.getFirst();
                    var result = receipt(header, actor, request.operationId(), input.key(), old);
                    if (!MessageDigest.isEqual(input.requestHash(), old.requestSha256())
                        || !input.requestJson().equals(canonical(readObject(old.requestJson())))) throw keyConflict();
                    requireActor(read, write, tenant, actor);
                    return result;
                }
            }
            requireBalanceMode(bookkeeping);
            var anchor = periods.initialBalancePeriod(read, false);
            if (!bookkeeping.equals(anchor.bookkeeping()) || !anchor.period().adjustable()) throw stale();
            var annualState = balances.findBusinessYearState(read);
            if (annualState != null && Integer.valueOf(1).equals(annualState.getSealed())) throw stale();
            JsonNode basis = InitialBalanceService.firstMigrationBasis(JSON, bookkeeping, anchor.period(), target);
            requireDraft(header, basis, input);
            var before = editableFact(write, header, actor, input.supplementId());
            var evidence = facts.validate(read, anchor, request, input.functional(), input.original());
            if (request.basis().has("openingEvidence")) {
                ObjectNode checked = evidence.basis().deepCopy();
                checked.set("openingEvidence", openingEvidence.verify(read, anchor, request, evidence.basis(), input.functional(), input.original()));
                evidence = new MigrationSupplementFactAuthority.Evidence(checked, evidence.stableIdentity());
            }
            return saveFact(route, read, write, actor, header, basis, request, input, evidence, before);
        }
    }

    private MigrationSupplementRow editableFact(AccountingBusinessWriteScope write, InitialBalanceFirstMigrationRow header,
        Visibility actor, Long supplementId) {
        if (supplementId == null) return null;
        var before = supplements.findLatest(write, header.migrationId(), supplementId, header.revision());
        if (before == null || !actor.all() && !owns(supplements.findOriginal(write, header.migrationId(), supplementId), actor)) {
            throw forbidden();
        }
        return before;
    }

    private OperationResult saveFact(BusinessWriteRoute route, AccountingBusinessReadScope read, AccountingBusinessWriteScope write,
        Visibility actor, InitialBalanceFirstMigrationRow header, JsonNode headerBasis, SaveRequest request, SaveInput input,
        MigrationSupplementFactAuthority.Evidence evidence, MigrationSupplementRow before) {
        if (evidence == null || evidence.basis() == null || !evidence.basis().isObject()
            || evidence.stableIdentity() == null || !evidence.stableIdentity().isObject()) throw unverified();
        boolean first = header == null || header.migrationId() == null;
        long headerId = first ? freshId() : header.migrationId();
        long revision = first ? 1 : header.revision() + 1;
        long supplementId = before == null ? freshId() : before.supplementId();
        if (!first && before == null && supplements.findLatest(write, headerId, supplementId, header.revision()) != null) {
            throw unverified();
        }
        var persistedBasis = JSON.createObjectNode().put("formatVersion", 1);
        persistedBasis.set("evidence", evidence.basis());
        persistedBasis.set("stableIdentity", evidence.stableIdentity());
        JsonNode rowBasis = canonical(persistedBasis);
        JsonNode factKey = factKey(request.purpose(), request.metricCode(), request.businessYear(), request.rangeStart(),
            request.rangeEnd(), request.direction(), request.functionalCurrency(), request.originalCurrency(), evidence.stableIdentity());
        byte[] factHash = digest(factKey);
        if (!first) verifyUniqueness(write, header, request, factKey, factHash, before, rowBasis);
        if (before != null && MessageDigest.isEqual(factHash, before.factKeySha256())
            && factKey.equals(factKey(before)) && canonical(readObject(before.basisJson())).equals(rowBasis)
            && Objects.equals(input.functional(), before.functionalAmount()) && Objects.equals(input.original(), before.originalAmount())) {
            requireActor(read, write, read.getTenantCode(), actor);
            return result(headerId, header.revision(), request.operationId(), false, before);
        }

        var auditContext = audit.begin(routes.currentHomeBusinessAuditAppend(route), new TenantBusinessAuditWriter.ActionFacts(
            "INITIAL_BALANCE", "MIGRATION_SUPPLEMENT_SAVE", "MIGRATION_SUPPLEMENT", Long.toString(supplementId), "保存余额迁移用途累计"));
        int fiscalYear = headerBasis.path("bookStartFiscalYear").intValue();
        var saved = new MigrationSupplementRow(headerId, supplementId, revision, request.purpose(), request.metricCode(),
            request.businessYear(), request.rangeStart(), request.rangeEnd(), request.direction(), request.functionalCurrency(),
            request.originalCurrency(), input.functional(), input.original(), rowBasis.toString(), factHash, actor.userId(),
            actor.tenantId(), input.key(), input.requestHash(), input.requestJson().toString(),
            LocalDateTime.now(BUSINESS_ZONE).truncatedTo(ChronoUnit.MICROS));
        // 主档前序、不可变明细、原提交结果和成功审计使用同一主连接。任何一步失败均不推进修订。
        int affected = first ? balances.createFirstMigration(write, fiscalYear, headerId, headerBasis.toString(), header != null)
            : balances.advanceFirstMigration(write, header);
        if (affected != 1 || supplements.append(write, saved) != 1) throw stale();
        var written = InitialBalanceService.lockFirstMigration(balances, write, fiscalYear);
        var receiptRows = supplements.findOperation(write, headerId, actor.userId(), actor.tenantId(), input.key());
        if (written == null || !Long.valueOf(headerId).equals(written.migrationId()) || !Long.valueOf(revision).equals(written.revision())
            || !"DRAFT".equals(written.state()) || !headerBasis.equals(readObject(written.basisJson())) || receiptRows.size() != 1) {
            throw unverified();
        }
        var committed = receiptRows.getFirst();
        if (committed.supplementId() != supplementId || committed.revision() != revision
            || !MessageDigest.isEqual(factHash, committed.factKeySha256()) || !factKey.equals(factKey(committed))
            || !MessageDigest.isEqual(input.requestHash(), committed.requestSha256())
            || !input.requestJson().equals(canonical(readObject(committed.requestJson())))
            || !rowBasis.equals(canonical(readObject(committed.basisJson())))
            || !Objects.equals(input.functional(), committed.functionalAmount()) || !Objects.equals(input.original(), committed.originalAmount())) {
            throw unverified();
        }
        var result = receipt(written, actor, request.operationId(), input.key(), committed);
        requireActor(read, write, read.getTenantCode(), actor);
        auditContext.appendSuccess(auditSnapshot(before), auditSnapshot(committed));
        return result;
    }

    private void verifyUniqueness(AccountingBusinessWriteScope scope, InitialBalanceFirstMigrationRow header,
        SaveRequest request, JsonNode key, byte[] hash, MigrationSupplementRow before, JsonNode rowBasis) {
        for (var row : supplements.findFactCandidates(scope, header.migrationId(), header.revision(), hash)) {
            JsonNode storedKey = factKey(row);
            if (!key.equals(storedKey) || !MessageDigest.isEqual(hash, row.factKeySha256())) throw unverified();
            if (before == null || row.supplementId() != before.supplementId()) throw duplicate();
        }
        // 同用途、对象、方向、币种及稳定来源的真实区间不能重叠。只比较当前版本，保留旧修订和原收据。
        JsonNode subject = withoutRange(key);
        Set<SourceComponentIdentity> selected = countedComponents(rowBasis);
        JsonNode componentScope = componentScope(subject);
        for (var row : supplements.findOverlaps(scope, header.migrationId(), header.revision(), request.purpose(),
            request.businessYear(), request.rangeStart(), request.rangeEnd())) {
            if (before != null && row.supplementId() == before.supplementId()) continue;
            var stored = withoutRange(factKey(row));
            if (subject.equals(stored)) throw duplicate();
            // 两份不同汇总原行仍可能使用同一更正行。实际计入的原组件不能在同口径被重复采用。
            if (!selected.isEmpty() && componentScope.equals(componentScope(stored))
                && !java.util.Collections.disjoint(selected, countedComponents(readObject(row.basisJson())))) throw duplicate();
        }
    }

    private static JsonNode withoutRange(JsonNode fact) {
        ObjectNode scope = ((ObjectNode) fact).deepCopy();
        scope.remove(List.of("rangeStart", "rangeEnd"));
        return scope;
    }

    private static JsonNode componentScope(JsonNode fact) {
        ObjectNode scope = ((ObjectNode) fact).deepCopy();
        if (!(scope.path("stableIdentity") instanceof ObjectNode identity)) throw unverified();
        identity.remove(List.of("sourceNamespace", "sourceLedgerKey", "sourceObjectKey", "sourceLineKey"));
        return scope;
    }

    private record SourceComponentIdentity(String namespace, String ledger, String object, String line) { }

    private static Set<SourceComponentIdentity> countedComponents(JsonNode basis) {
        var rows = basis.path("evidence").path("negativeEvidence").path("rows");
        if (rows.isMissingNode()) return Set.of();
        if (!rows.isArray()) throw unverified();
        Set<SourceComponentIdentity> result = new HashSet<>();
        for (var row : rows) {
            if (!row.path("counted").isBoolean()) throw unverified();
            if (!row.path("counted").booleanValue()) continue;
            String namespace = row.path("sourceNamespace").textValue();
            String ledger = row.path("sourceLedgerKey").textValue();
            String object = row.path("sourceObjectKey").textValue();
            String line = row.path("sourceLineKey").textValue();
            if (namespace == null || ledger == null || object == null || line == null
                || !result.add(new SourceComponentIdentity(namespace, ledger, object, line))) throw unverified();
        }
        return result;
    }

    private static JsonNode factKey(MigrationSupplementRow row) {
        var key = factKey(row.purpose(), row.metricCode(), row.businessYear(), row.rangeStart(), row.rangeEnd(),
            row.direction(), row.functionalCurrency(), row.originalCurrency(), readObject(row.basisJson()).path("stableIdentity"));
        if (!MessageDigest.isEqual(row.factKeySha256(), digest(key))) throw unverified();
        return key;
    }

    private static JsonNode factKey(String purpose, String metricCode, int year, LocalDate start, LocalDate end, String direction,
        String functionalCurrency, String originalCurrency, JsonNode stableIdentity) {
        if (!stableIdentity.isObject()) throw unverified();
        var key = JSON.createObjectNode().put("purpose", purpose).put("metricCode", metricCode).put("businessYear", year)
            .put("rangeStart", start.toString()).put("rangeEnd", end.toString()).put("direction", direction)
            .put("functionalCurrency", functionalCurrency).put("originalCurrency", originalCurrency);
        key.set("stableIdentity", stableIdentity);
        return canonical(key);
    }

    private static void requireDraft(InitialBalanceFirstMigrationRow header, JsonNode basis, SaveInput input) {
        if (header == null || header.migrationId() == null) {
            if (header != null && (header.revision() != null || header.state() != null || header.basisJson() != null)) throw unverified();
            if (input.migrationId() != null || input.revision() != null || input.supplementId() != null) throw stale();
            return;
        }
        if (!"DRAFT".equals(header.state()) || !header.migrationId().equals(input.migrationId())
            || !header.revision().equals(input.revision()) || header.revision() == Long.MAX_VALUE
            || !basis.equals(readObject(header.basisJson()))) throw stale();
    }

    private void requireActor(AccountingBusinessReadScope read, AccountingBusinessWriteScope write, String tenant, Visibility actor) {
        if (!actor.equals(visibility(read, tenant, MANAGE))) throw forbidden();
        write.checkCurrentAction();
    }

    private static boolean owns(MigrationSupplementRow row, Visibility actor) {
        return row != null && row.actorUserId() == actor.userId() && row.actorMemberTenantId() == actor.tenantId();
    }

    private static long freshId() { return ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE); }

    private static OperationResult result(long headerId, long revision, String operationId, boolean changed, MigrationSupplementRow row) {
        return new OperationResult(Long.toString(headerId), Long.toString(row.supplementId()),
            Long.toString(revision), operationId, changed, item(row));
    }

    private static String auditSnapshot(MigrationSupplementRow row) {
        if (row == null) return "{}";
        return JSON.createObjectNode().put("migrationId", Long.toString(row.headerId()))
            .put("supplementId", Long.toString(row.supplementId())).put("revision", Long.toString(row.revision()))
            .put("purpose", row.purpose()).put("metricCode", row.metricCode()).put("businessYear", row.businessYear())
            .put("rangeStart", row.rangeStart().toString()).put("rangeEnd", row.rangeEnd().toString())
            .put("direction", row.direction()).put("functionalCurrency", row.functionalCurrency())
            .put("functionalAmount", amount(row.functionalAmount())).put("originalCurrency", row.originalCurrency())
            .put("originalAmount", amount(row.originalAmount())).toString();
    }

    private record SaveInput(Long migrationId, Long revision, Long supplementId, BigDecimal functional, BigDecimal original,
        byte[] key, JsonNode requestJson, byte[] requestHash) { }

    private static SaveInput normalize(SaveRequest request) {
        if (request == null || request.purpose() == null) throw invalidInput();
        byte[] key = operationBytes(request.operationId());
        requirePurpose(request.purpose());
        Long migrationId = inputId(request.expectedMigrationId());
        Long revision = inputId(request.expectedRevision());
        Long supplementId = inputId(request.supplementId());
        if ((migrationId == null) != (revision == null) || (supplementId != null && migrationId == null)
            || !validText(request.metricCode(), 64) || !validText(request.direction(), 16)
            || !validText(request.functionalCurrency(), 16)
            || request.originalCurrency() != null && !validText(request.originalCurrency(), 16)
            || request.originalAmount() != null && request.originalCurrency() == null
            || request.businessYear() < 1 || request.businessYear() > 9999
            || request.rangeStart() == null || request.rangeEnd() == null || request.rangeStart().isBefore(EARLIEST_DATE)
            || request.rangeEnd().isAfter(LATEST_DATE) || request.rangeEnd().isBefore(request.rangeStart())
            || request.basis() == null || !request.basis().isObject()) throw invalidInput();
        BigDecimal functional = parseAmount(request.functionalAmount());
        BigDecimal original = request.originalAmount() == null ? null : parseAmount(request.originalAmount());
        var body = JSON.createObjectNode().put("operationId", request.operationId())
            .put("expectedMigrationId", request.expectedMigrationId()).put("expectedRevision", request.expectedRevision())
            .put("supplementId", request.supplementId()).put("purpose", request.purpose()).put("metricCode", request.metricCode())
            .put("businessYear", request.businessYear()).put("rangeStart", request.rangeStart().toString())
            .put("rangeEnd", request.rangeEnd().toString()).put("direction", request.direction())
            .put("functionalCurrency", request.functionalCurrency()).put("originalCurrency", request.originalCurrency())
            .put("functionalAmount", amount(functional)).put("originalAmount", amount(original));
        body.set("basis", request.basis());
        JsonNode normalized = canonical(body);
        return new SaveInput(migrationId, revision, supplementId, functional, original, key, normalized, digest(normalized));
    }

    private static boolean validText(String text, int max) {
        return text != null && !text.isBlank() && text.strip().equals(text) && text.codePointCount(0, text.length()) <= max
            && StandardCharsets.UTF_8.newEncoder().canEncode(text) && text.codePoints().noneMatch(Character::isISOControl);
    }

    private static Long inputId(String text) {
        if (text == null) return null;
        if (!text.matches("[1-9][0-9]{0,18}")) throw invalidInput();
        try {
            return Long.parseLong(text);
        } catch (NumberFormatException malformed) {
            throw invalidInput();
        }
    }

    // 迁移累计保留原符号和六位内的实际金额。负净额的业务依据须由来源校验单独确认。
    private static BigDecimal parseAmount(String text) {
        if (text == null || text.length() > 64 || !text.matches("-?(0|[1-9][0-9]*)(\\.[0-9]+)?")) throw invalidAmount();
        var value = new BigDecimal(text);
        if (value.abs().compareTo(MAX_AMOUNT) > 0 || value.stripTrailingZeros().scale() > 6) throw invalidAmount();
        return value.setScale(6, RoundingMode.UNNECESSARY);
    }

    private String currentHome(String permission) {
        var actor = principal.currentPrincipal();
        String tenant = actor.homeTenantCode();
        if (actor.isCrossTenant() || tenant == null || "system".equalsIgnoreCase(tenant)
            || !tenant.equals(actor.tenantCode())) throw forbidden();
        principal.requireCurrentHomeAction(permission, tenant);
        return tenant;
    }

    private OperationResult readOperation(String tenant, String operationId, byte[] key) {
        var route = routes.currentExclusiveWrite();
        var bookkeeping = bookkeeping(route);
        var action = AccountingBusinessAction.BALANCE_MANAGE;
        int year = YearMonth.parse(bookkeeping.bookStartPeriod()).getYear();
        var target = routes.resolveAccountingBusinessYear(route, action, year);
        try (var read = routes.currentAccountingBusinessRead(route, action, target);
             var write = routes.currentAccountingBusinessWrite(route, action, target)) {
            var actor = visibility(read, tenant, MANAGE);
            var headers = balances.readFirstMigration(read);
            if (headers == null || headers.size() > 1) throw unverified();
            if (headers.isEmpty()) throw noReceipt();
            var header = headers.getFirst();
            requireHeader(header, bookkeeping, periods.initialBalancePeriod(read, true));
            // 原提交结果归当前本企原成员。后续修订、封存均不能把回执替换为当前行。
            var candidates = supplements.findOperation(write, header.migrationId(), actor.userId(), actor.tenantId(), key);
            if (candidates.isEmpty()) throw noReceipt();
            if (candidates.size() != 1 || !actor.equals(visibility(read, tenant, MANAGE))) throw unverified();
            write.checkCurrentAction();
            return receipt(header, actor, operationId, key, candidates.getFirst());
        }
    }

    private static OperationResult receipt(InitialBalanceFirstMigrationRow header, Visibility actor, String operationId,
        byte[] key, MigrationSupplementRow row) {
        if (row.headerId() != header.migrationId() || row.supplementId() <= 0 || row.revision() <= 0
            || row.revision() > header.revision() || row.actorUserId() != actor.userId()
            || row.actorMemberTenantId() != actor.tenantId() || !Arrays.equals(key, row.operationId())
            || !MessageDigest.isEqual(row.requestSha256(), digest(canonical(readObject(row.requestJson()))))) {
            throw unverified();
        }
        factKey(row);
        return result(row.headerId(), row.revision(), operationId, true, row);
    }

    private AccountingPeriodService.InitialBalanceBookkeeping bookkeeping(BusinessWriteRoute route) {
        try (var source = routes.currentInitialBalanceBookStart(route)) {
            return periods.initialBalanceBookkeeping(source);
        }
    }

    private static void requireBalanceMode(AccountingPeriodService.InitialBalanceBookkeeping bookkeeping) {
        if (!"BALANCE_MIGRATION".equals(bookkeeping.migrationMode())) {
            throw new BusinessException(2202, "仅首次余额迁移适用用途累计维护", HttpStatus.CONFLICT);
        }
    }

    private Visibility visibility(AccountingBusinessReadScope scope, String tenant, String permission) {
        var member = members.requireCurrentHomeMember();
        var current = permissions.readCurrentPrintHomePermissions(sessions);
        var action = current.forAction(permission).orElseThrow(MigrationSupplementService::forbidden);
        if (!tenant.equals(scope.getTenantCode()) || !tenant.equals(current.homeTenantCode())
            || !Objects.equals(current.userId(), member.getUserId()) || member.getTenantId() != scope.getTenantId()) {
            throw forbidden();
        }
        return new Visibility(member.getTenantId(), member.getUserId(), action.dataScope() == DataScope.ALL);
    }

    private record Visibility(long tenantId, long userId, boolean all) {
        Long filteredTenantId() { return all ? null : tenantId; }
        Long filteredUserId() { return all ? null : userId; }
    }

    private static void requireHeader(InitialBalanceFirstMigrationRow header,
        AccountingPeriodService.InitialBalanceBookkeeping bookkeeping, AccountingPeriodService.InitialBalanceAnchor anchor) {
        if (header == null || header.migrationId() == null || header.migrationId() <= 0
            || header.revision() == null || header.revision() <= 0 || header.state() == null
            || !Set.of("DRAFT", "SEALED").contains(header.state()) || header.year() != bookkeeping.bookStartFiscalYear()
            || !"BALANCE_MIGRATION".equals(bookkeeping.migrationMode()) || !bookkeeping.equals(anchor.bookkeeping())) {
            throw unverified();
        }
        JsonNode basis = readObject(header.basisJson());
        JsonNode fiscalYear = basis.path("bookStartFiscalYear");
        if (!"BALANCE_MIGRATION".equals(basis.path("migrationMode").textValue())
            || !bookkeeping.accountingStandard().name().equals(basis.path("accountingStandard").textValue())
            || !fiscalYear.isIntegralNumber() || !fiscalYear.canConvertToInt() || fiscalYear.intValue() != header.year()
            || !bookkeeping.bookStartPeriod().equals(basis.path("bookStartPeriod").textValue())
            || !anchor.period().periodId().equals(basis.path("bookStartPeriodId").textValue())) throw unverified();
    }

    private static Item item(MigrationSupplementRow row) {
        return new Item(Long.toString(row.supplementId()), Long.toString(row.revision()), row.purpose(), row.metricCode(),
            row.businessYear(), row.rangeStart(), row.rangeEnd(), row.direction(), row.functionalCurrency(),
            row.originalCurrency(), amount(row.functionalAmount()), amount(row.originalAmount()), projectBasis(row.basisJson()),
            row.operatedAt());
    }

    private static JsonNode projectBasis(String stored) {
        JsonNode evidence = readObject(stored).path("evidence");
        if (!evidence.isObject()) throw unverified();
        // 原始记录可能带其他财务列。普通列表和回执只回显核对后的来源定位及实际对象。
        var visible = JSON.createObjectNode();
        for (String field : List.of("kind", "sourceNamespace", "sourceLedgerKey", "sourceObjectKey", "sourceLineKey",
            "originalCurrencyStatus", "stableSubjectId", "subjectVersionCode", "cashFlowItemKey")) {
            if (evidence.path(field).isTextual()) visible.put(field, evidence.path(field).textValue());
        }
        if (evidence.path("combination").isArray()) {
            var values = visible.putArray("combination");
            for (JsonNode member : evidence.path("combination")) {
                String dimension = member.path("dimCode").textValue();
                String value = member.path("valueId").textValue();
                if (dimension == null || value == null) throw unverified();
                values.addObject().put("dimCode", dimension).put("valueId", value);
            }
        }
        return JSON.createObjectNode().put("formatVersion", 1).set("evidence", visible);
    }

    private static String amount(BigDecimal value) { return value == null ? null : value.toPlainString(); }

    private static JsonNode readObject(String source) {
        if (source == null) throw unverified();
        try {
            JsonNode parsed = JSON.readTree(source);
            if (parsed == null || !parsed.isObject()) throw unverified();
            return parsed;
        } catch (JsonProcessingException invalid) {
            throw unverified();
        }
    }

    private static byte[] operationBytes(String value) {
        if (value == null || value.isBlank() || !value.strip().equals(value) || value.codePointCount(0, value.length()) > 64
            || !StandardCharsets.UTF_8.newEncoder().canEncode(value) || value.codePoints().anyMatch(Character::isISOControl)) {
            throw new BusinessException(4001, "迁移累计操作标识无效", HttpStatus.BAD_REQUEST);
        }
        return value.getBytes(StandardCharsets.UTF_8);
    }

    // MySQL JSON 读回可能调整属性顺序，原请求摘要按稳定属性顺序重算。
    private static JsonNode canonical(JsonNode value) {
        if (value.isObject()) {
            var fields = new TreeMap<String, JsonNode>();
            value.fields().forEachRemaining(field -> fields.put(field.getKey(), field.getValue()));
            var object = JSON.createObjectNode();
            fields.forEach((key, child) -> object.set(key, canonical(child)));
            return object;
        }
        if (value.isArray()) {
            var array = JSON.createArrayNode();
            value.forEach(child -> array.add(canonical(child)));
            return array;
        }
        return value;
    }

    private static byte[] digest(JsonNode request) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(request.toString().getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-256不可用", unavailable);
        }
    }

    private static Map<String, String> unprovidedCoverage() {
        Map<String, String> result = new LinkedHashMap<>();
        Arrays.stream(Purpose.values()).forEach(purpose -> result.put(purpose.name(), "NOT_PROVIDED"));
        return result;
    }

    private record Cursor(Purpose purpose, long lastId) { }

    private static String cursorPrefix(Visibility visibility, InitialBalanceFirstMigrationRow header, Purpose filter) {
        return visibility.tenantId() + ":" + visibility.userId() + ":" + visibility.all() + ":" + header.migrationId()
            + ":" + header.revision() + ":" + (filter == null ? "ALL" : filter.name()) + ":";
    }

    private static String cursorText(Visibility visibility, InitialBalanceFirstMigrationRow header, Purpose filter,
        MigrationSupplementRow last) {
        return cursorPrefix(visibility, header, filter) + last.purpose() + ":" + last.supplementId();
    }

    // 引用绑定原可见范围和主档修订。内容改变后要求重新查询，防止跨不同列表快照拼接结果。
    private static Cursor readCursor(String text, Visibility visibility, InitialBalanceFirstMigrationRow header, Purpose filter) {
        if (text == null) return null;
        if (text.length() > 200 || text.isBlank()) throw invalid();
        String prefix = cursorPrefix(visibility, header, filter);
        if (!text.startsWith(prefix)) throw stale();
        String[] position = text.substring(prefix.length()).split(":", -1);
        if (position.length != 2 || !position[1].matches("[1-9][0-9]{0,18}")) throw invalid();
        try {
            Purpose purpose = requirePurpose(position[0]);
            if (filter != null && purpose != filter) throw invalid();
            return new Cursor(purpose, Long.parseLong(position[1]));
        } catch (NumberFormatException invalid) {
            throw invalid();
        }
    }

    private static String purposeName(Purpose purpose) { return purpose == null ? null : purpose.name(); }

    private static Purpose requirePurpose(String text) {
        try {
            return Purpose.valueOf(text);
        } catch (IllegalArgumentException invalid) {
            throw invalid();
        }
    }

    private static BusinessException invalid() {
        return new BusinessException(4001, "迁移累计读取参数无效", HttpStatus.BAD_REQUEST);
    }

    private static BusinessException invalidInput() {
        return new BusinessException(4001, "迁移累计的用途、范围、金额或前序无效", HttpStatus.BAD_REQUEST);
    }

    private static BusinessException invalidAmount() {
        return new BusinessException(4001, "迁移累计金额须为普通十进制文本且绝对值不超过999999999999.999999，最多六位有效小数",
            HttpStatus.BAD_REQUEST);
    }

    private static BusinessException stale() {
        return new BusinessException(2202, "迁移累计修订或读取范围已变化，请重新查询", HttpStatus.CONFLICT);
    }

    private static BusinessException keyConflict() {
        return new BusinessException(2202, "同一迁移累计操作标识已用于不同请求", HttpStatus.CONFLICT);
    }

    private static BusinessException duplicate() {
        return new BusinessException(2202, "迁移累计已包含该来源的同口径事实或重叠区间", HttpStatus.CONFLICT);
    }

    private static BusinessException forbidden() {
        return new BusinessException(3001, "无权访问本企该项迁移累计", HttpStatus.FORBIDDEN);
    }

    private static BusinessException noReceipt() {
        return new BusinessException(2202, "未取得该操作的迁移累计提交证明", HttpStatus.NOT_FOUND);
    }

    private static TenantLifecycleFenceException unverified() {
        return new TenantLifecycleFenceException("首次迁移主档或用途累计无法核实");
    }
}
