package com.fms.voucher;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.period.PeriodCarryExecutionFactsMapper.ExecutionFact;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantTableRouteService.AccountingBusinessReadScope;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import org.springframework.stereotype.Service;

/** 以08真实原生操作定位07的确切提交版本，再核生成组、实际凭证及分录。 */
@Service
public class CarryForwardGenerationReader {
    private static final ObjectMapper JSON = new ObjectMapper()
        .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private final CarryForwardGenerationMapper mapper;
    private final AccountingEventTypeCatalog catalog;

    public CarryForwardGenerationReader(CarryForwardGenerationMapper mapper, AccountingEventTypeCatalog catalog) {
        this.mapper = mapper;
        this.catalog = catalog;
    }

    public enum Unresolved { EVENT_MISSING, EVENT_SCOPE, GENERATION_MISSING, GENERATION_SCOPE, GROUP_RANGE }

    public record Entry(String entryKey, long voucherEntryId, boolean actualVoucherMatches, String exitProofJson) { }
    public record Group(String groupKey, long voucherId, String voucherStatus, boolean everPosted,
                        List<Entry> entries, String exitProofJson) { }

    public record Observation(long operationId, Long eventId, Long generationId, Long generationRevision,
                              boolean currentGeneration, String generationStatus, List<Group> groups,
                              Unresolved unresolved) {
        public boolean allCurrentlyPosted() {
            return unresolved == null && !groups.isEmpty()
                && groups.stream().allMatch(group -> group.everPosted() && "已记账".equals(group.voucherStatus()));
        }
    }

    Observation read(AccountingBusinessReadScope scope, ExecutionFact execution, LocalDate periodEnd, Long generationId) {
        scope.requireCarryForwardFacts();
        if (execution == null || !positive(execution.factId()) || periodEnd == null
            || !Integer.valueOf(periodEnd.getYear()).equals(execution.periodYear())
            || !Integer.valueOf(periodEnd.getMonthValue()).equals(execution.periodMonth())
            || generationId != null && generationId <= 0) throw invalidScope();
        String role = execution.operationKind();
        if (!"CARRY_FORWARD".equals(role) && !"CARRY_REVERSAL".equals(role)) throw invalidScope();
        long operation = execution.factId();
        var candidates = mapper.events(scope, bytes(operation), role);
        if (candidates.isEmpty()) return unknown(operation, null, generationId, Unresolved.EVENT_MISSING);
        if (candidates.size() != 1) return unknown(operation, null, generationId, Unresolved.EVENT_SCOPE);
        var event = candidates.getFirst();
        if (!boundEvent(scope, execution, periodEnd, role, event)) {
            return unknown(operation, event.id(), generationId, Unresolved.EVENT_SCOPE);
        }
        // 回查指定历史修订时固定读取该版。改版后的当前指针可能对应另一组凭证与分录。
        Long selected = generationId == null ? event.currentGenerationId() : generationId;
        if (!positive(selected)) return unknown(operation, event.id(), selected, Unresolved.GENERATION_MISSING);
        var generation = mapper.generation(scope, event.id(), selected);
        if (generation == null) return unknown(operation, event.id(), selected, Unresolved.GENERATION_MISSING);
        if (!selected.equals(generation.id()) || !event.id().equals(generation.eventId()) || !positive(generation.revisionNo())
            || !"COMMIT".equals(generation.mode()) || !hasBytes(generation.generationKey())) {
            return unknown(operation, event.id(), selected, Unresolved.GENERATION_SCOPE);
        }
        List<Group> groups = readGroups(scope, selected);
        if (groups == null || !matchesReceipt(generation.resultJson(), groups)) {
            return new Observation(operation, event.id(), selected, generation.revisionNo(),
                selected.equals(event.currentGenerationId()), generation.status(), groups == null ? List.of() : groups,
                Unresolved.GROUP_RANGE);
        }
        scope.requireCarryForwardFacts();
        return new Observation(operation, event.id(), selected, generation.revisionNo(),
            selected.equals(event.currentGenerationId()), generation.status(), groups, null);
    }

    private boolean boundEvent(AccountingBusinessReadScope scope, ExecutionFact fact, LocalDate periodEnd, String role,
                               CarryForwardGenerationMapper.EventRow event) {
        if (!positive(event.id()) || event.accountingDate() == null
            || event.accountingDate().getYear() != periodEnd.getYear() || event.accountingDate().getMonth() != periodEnd.getMonth()
            || !catalog.matchesPeriodResultType(role, event.eventTypeId(), event.typeVersionId())
            || event.inputSha256() == null || event.inputSha256().length != 32 || !hasBytes(event.sourceEventKey())) return false;
        JsonNode header = object(event.inputJson()).path("header");
        if ("CARRY_REVERSAL".equals(role)) {
            if (!positive(fact.originFactId()) || !positive(event.predecessorEventId())) return false;
            var original = mapper.events(scope, bytes(fact.originFactId()), "CARRY_FORWARD");
            return original.size() == 1 && event.predecessorEventId().equals(original.getFirst().id())
                && catalog.matchesPeriodResultType("CARRY_FORWARD", original.getFirst().eventTypeId(),
                    original.getFirst().typeVersionId());
        }
        String periodId = key(fact.periodId());
        return positive(fact.ruleVersionId()) && fact.stageKey() != null && periodId != null
            && fact.factId().toString().equals(header.path("nativeOperationId").textValue())
            && fact.factId().toString().equals(header.path("executionId").textValue())
            && fact.ruleVersionId().toString().equals(header.path("nativeRuleVersionId").textValue())
            && fact.stageKey().equals(header.path("stageKey").textValue())
            && periodId.equals(header.path("periodId").textValue())
            && event.accountingDate().toString().equals(header.path("accountingDate").textValue());
    }

    private List<Group> readGroups(AccountingBusinessReadScope scope, long generationId) {
        var parents = new LinkedHashMap<Long, CarryForwardGenerationMapper.ItemRow>();
        var entriesByGroup = new HashMap<Long, List<CarryForwardGenerationMapper.ItemRow>>();
        Long after = null;
        for (;;) {
            var items = mapper.items(scope, generationId, after);
            if (items.size() > CarryForwardGenerationMapper.PAGE_SIZE) return null;
            for (var item : items) {
                if (!positive(item.id()) || after != null && item.id() <= after
                    || !Long.valueOf(generationId).equals(item.generationId())) return null;
                after = item.id();
                switch (item.itemKind()) {
                    case "GROUP" -> {
                        if (item.groupId() != null || item.entryKey() != null || item.voucherEntryId() != null
                            || key(item.groupKey()) == null || !positive(item.templateId()) || !positive(item.templateVersionId())
                            || !positive(item.voucherId()) || parents.putIfAbsent(item.id(), item) != null) return null;
                    }
                    case "ENTRY" -> {
                        if (!positive(item.groupId()) || item.groupKey() != null || item.voucherId() != null
                            || key(item.entryKey()) == null || !positive(item.voucherEntryId()) || !positive(item.ruleVersionId())
                            || !hasBytes(item.entryRuleKey()) || !hasBytes(item.sourceUnitKey())) return null;
                        entriesByGroup.computeIfAbsent(item.groupId(), ignored -> new ArrayList<>()).add(item);
                    }
                    case null, default -> { return null; }
                }
            }
            if (items.size() < CarryForwardGenerationMapper.PAGE_SIZE) break;
        }
        if (parents.isEmpty()) return null;
        var vouchers = new HashSet<Long>();
        var voucherEntries = new HashSet<Long>();
        var groups = new ArrayList<Group>();
        for (var parent : parents.values()) {
            var assigned = entriesByGroup.remove(parent.id());
            if (assigned == null || assigned.isEmpty() || !vouchers.add(parent.voucherId())) return null;
            List<Entry> entries = new ArrayList<>();
            for (var item : assigned) {
                if (!voucherEntries.add(item.voucherEntryId())) return null;
                entries.add(new Entry(key(item.entryKey()), item.voucherEntryId(),
                    parent.voucherId().equals(item.liveEntryVoucherId()), item.exitProofJson()));
            }
            groups.add(new Group(key(parent.groupKey()), parent.voucherId(),
                parent.voucherId().equals(parent.liveVoucherId()) ? parent.voucherStatus() : null,
                parent.voucherId().equals(parent.liveVoucherId()) && Integer.valueOf(1).equals(parent.voucherEverPosted()),
                List.copyOf(entries), parent.exitProofJson()));
        }
        return entriesByGroup.isEmpty() ? List.copyOf(groups) : null;
    }

    private static boolean matchesReceipt(String json, List<Group> groups) {
        JsonNode expectedGroups = object(json).path("groups");
        if (!expectedGroups.isArray() || expectedGroups.size() != groups.size()) return false;
        var expectedByKey = new HashMap<String, JsonNode>();
        for (JsonNode expected : expectedGroups) {
            String groupKey = expected.path("groupKey").textValue();
            if (groupKey == null || expectedByKey.putIfAbsent(groupKey, expected) != null) return false;
        }
        for (Group group : groups) {
            JsonNode expected = expectedByKey.remove(group.groupKey());
            if (expected == null || group.voucherStatus() == null
                || !Long.toString(group.voucherId()).equals(expected.path("voucherId").textValue())) return false;
            JsonNode expectedEntries = expected.path("entries");
            if (!expectedEntries.isArray() || expectedEntries.size() != group.entries().size()) return false;
            var entries = new HashMap<String, String>();
            for (JsonNode row : expectedEntries) {
                String entryKey = row.path("entryKey").textValue();
                String voucherEntryId = row.path("voucherEntryId").textValue();
                if (entryKey == null || voucherEntryId == null || entries.putIfAbsent(entryKey, voucherEntryId) != null) return false;
            }
            for (Entry entry : group.entries()) {
                if (!entry.actualVoucherMatches() || !Long.toString(entry.voucherEntryId()).equals(entries.remove(entry.entryKey()))) {
                    return false;
                }
            }
        }
        // 查空或仅有计数不能确认全组提交；合法已退出的历史仍返回原关联，单独核退出证明。
        return expectedByKey.isEmpty();
    }

    private static JsonNode object(String source) {
        if (source != null) {
            try {
                JsonNode value = JSON.readTree(source);
                if (value != null && value.isObject()) return value;
            } catch (JsonProcessingException invalid) {
                // 原事实仍保留，未取得可复核依据。
            }
        }
        return JSON.createObjectNode();
    }

    private static byte[] bytes(long number) {
        return Long.toString(number).getBytes(StandardCharsets.UTF_8);
    }

    private static boolean hasBytes(byte[] value) { return value != null && value.length != 0; }
    private static boolean positive(Long id) { return id != null && id > 0; }

    private static String key(byte[] value) {
        if (!hasBytes(value)) return null;
        String text = new String(value, StandardCharsets.UTF_8);
        return !text.isBlank() && Arrays.equals(value, text.getBytes(StandardCharsets.UTF_8)) ? text : null;
    }

    private static Observation unknown(long operation, Long event, Long generation, Unresolved reason) {
        return new Observation(operation, event, generation, null, false, null, List.of(), reason);
    }

    private static TenantLifecycleFenceException invalidScope() {
        return new TenantLifecycleFenceException("结转结果缺少可核对的本企业原生操作或期间");
    }
}
