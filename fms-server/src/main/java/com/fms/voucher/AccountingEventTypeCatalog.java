package com.fms.voucher;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

/** 随应用发布的会计事件类型和不可变版本目录。 */
@Component
public final class AccountingEventTypeCatalog {
    private static final String RESOURCE = "accounting/event-type-catalog.json";

    private final List<EventType> eventTypes;

    public AccountingEventTypeCatalog(ObjectMapper objectMapper) {
        try (InputStream input = new ClassPathResource(RESOURCE, AccountingEventTypeCatalog.class.getClassLoader())
                .getInputStream()) {
            JsonNode root = objectMapper.readerFor(JsonNode.class)
                .with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
                .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .readValue(input);
            eventTypes = readTypes(root);
        } catch (IOException | IllegalArgumentException failure) {
            throw new IllegalStateException("系统会计事件目录无效：" + RESOURCE, failure);
        }
    }

    /** 08采用的是可接收本模块前向事件的确切版本；操作版本号不能替代目录中的数据库身份。 */
    PeriodForwardVersion requirePeriodForwardVersion() {
        for (EventType type : eventTypes) {
            if (!"PERIOD_CARRY_FORWARD".equals(type.eventTypeCode()) || !"08".equals(type.businessOwner())) continue;
            for (EventVersion version : type.versions()) {
                if (version.acceptsNewEvents() && "1".equals(version.versionNo())
                    && version.allowedEmitters().equals(Set.of("08"))
                    && type.eventTypeCode().equals(version.inputSchema()) && "1".equals(version.inputSchemaVersion())
                    && version.voucherCardinality() == VoucherCardinality.ONE_OR_MORE) {
                    return new PeriodForwardVersion(Long.parseLong(type.eventTypeId()),
                        Long.parseLong(version.typeVersionId()));
                }
            }
        }
        throw new com.fms.tenant.TenantLifecycleFenceException("期间结转前向事件首版不可用于新采用");
    }

    record PeriodForwardVersion(long eventTypeId, long typeVersionId) { }

    boolean isAssetPostingType(String eventTypeId) {
        return isAssetType(eventTypeId, "ASSET_POSTING");
    }

    boolean isAssetDepreciationType(String eventTypeId) {
        return isAssetType(eventTypeId, "ASSET_DEPRECIATION");
    }

    boolean isAssetDisposalType(String eventTypeId) {
        return isAssetType(eventTypeId, "ASSET_DISPOSAL");
    }

    private boolean isAssetType(String eventTypeId, String eventCode) {
        return eventTypes.stream().anyMatch(type -> eventCode.equals(type.eventTypeCode())
            && "11".equals(type.businessOwner()) && type.eventTypeId().equals(eventTypeId));
    }

    /** 平台试算可以读已登记的资产模型，企业事件仍须走各自的接收资格。 */
    AssetTrialVersion requireAssetPostingTrialVersion() {
        return requireAssetTrialVersion("ASSET_POSTING");
    }

    AssetTrialVersion requireAssetDepreciationTrialVersion() {
        return requireAssetTrialVersion("ASSET_DEPRECIATION");
    }

    AssetTrialVersion requireAssetDisposalTrialVersion() {
        return requireAssetTrialVersion("ASSET_DISPOSAL");
    }

    private AssetTrialVersion requireAssetTrialVersion(String eventCode) {
        for (EventType type : eventTypes) {
            if (!eventCode.equals(type.eventTypeCode()) || !"11".equals(type.businessOwner())) continue;
            for (EventVersion version : type.versions()) {
                if (!"1".equals(version.versionNo()) || !version.allowedEmitters().equals(Set.of("11"))
                    || !type.eventTypeCode().equals(version.inputSchema()) || !"1".equals(version.inputSchemaVersion())
                    || version.voucherCardinality() != VoucherCardinality.ONE_OR_MORE
                    || version.fields().stream().anyMatch(field -> field.key().scope() == FieldScope.LINE
                        && !"sourceLineKey".equals(field.stableLineIdentity()))) continue;
                var visible = version.fields().stream().filter(EventField::accountingVisible)
                    .map(field -> new FieldView(field.key().fieldCode(), field.key().scope().name(),
                        field.dataType(), field.displayName())).toList();
                return new AssetTrialVersion(type.eventTypeId(), version.typeVersionId(), version.versionNo(), visible);
            }
        }
        throw new com.fms.tenant.TenantLifecycleFenceException("资产事件的首版试算模型无法核实：" + eventCode);
    }

    record AssetTrialVersion(String eventTypeId, String typeVersionId, String versionNo, List<FieldView> fields) { }

    PlatformFundTrialFacts.Action fundTrialAction(String eventTypeId) {
        for (var action : PlatformFundTrialFacts.Action.values()) {
            String code = "FUND_" + action.name();
            if (eventTypes.stream().anyMatch(type -> code.equals(type.eventTypeCode())
                && "12".equals(type.businessOwner()) && type.eventTypeId().equals(eventTypeId))) return action;
        }
        return null;
    }

    /** 关闭接收的原始字典仅向受控资金试算暴露；派生分录字段不进入事件收件模型。 */
    EventTypeView requireFundTrialVersion(PlatformFundTrialFacts.Action action) {
        if (action != null) {
            String code = "FUND_" + action.name();
            for (var type : eventTypes) {
                if (!code.equals(type.eventTypeCode()) || !"12".equals(type.businessOwner())) continue;
                for (var version : type.versions()) {
                    if (version.acceptsNewEvents() || !"1".equals(version.versionNo())
                        || !version.allowedEmitters().equals(Set.of("12")) || !code.equals(version.inputSchema())
                        || !"1".equals(version.inputSchemaVersion()) || version.voucherCardinality() != VoucherCardinality.EXACTLY_ONE
                        || version.fields().stream().anyMatch(field -> field.key().scope() == FieldScope.LINE
                            && !"sourceLineKey".equals(field.stableLineIdentity()))) continue;
                    var visible = version.fields().stream().filter(EventField::accountingVisible)
                        .map(field -> new FieldView(field.key().fieldCode(), field.key().scope().name(), field.dataType(),
                            field.displayName())).toList();
                    var registered = new VersionView(version.typeVersionId(), version.versionNo(), visible);
                    return new EventTypeView(code, type.eventTypeId(), type.displayName(), List.of(registered));
                }
            }
        }
        throw new com.fms.tenant.TenantLifecycleFenceException("资金事件的首版试算模型无法核实：" + action);
    }

    static List<FieldView> trialEffectFields(List<FieldView> visibleFields) {
        var fields = new ArrayList<>(visibleFields);
        if (fields.stream().anyMatch(field -> Set.of("effectRole", "effectDirection", "effectAmount").contains(field.fieldCode()))) {
            throw new com.fms.tenant.TenantLifecycleFenceException("原事件字典与平台派生分录字段重名");
        }
        fields.add(new FieldView("effectRole", "LINE", "STRING", "已核分录角色"));
        fields.add(new FieldView("effectDirection", "LINE", "STRING", "已核分录方向"));
        fields.add(new FieldView("effectAmount", "LINE", "DECIMAL", "已核分录本位币金额"));
        return List.copyOf(fields);
    }

    boolean matchesPeriodResultType(String role, Long eventTypeId, Long typeVersionId) {
        if (eventTypeId == null || typeVersionId == null) return false;
        String eventCode = switch (role) {
            case "CARRY_FORWARD" -> "PERIOD_CARRY_FORWARD";
            case "CARRY_REVERSAL" -> "PERIOD_CARRY_REVERSAL";
            default -> null;
        };
        // 已停止受理的确切版本仍可解释历史，事件归属和实际发出方保持原口径。
        return eventTypes.stream().anyMatch(type -> type.eventTypeCode().equals(eventCode)
            && "08".equals(type.businessOwner()) && eventTypeId.toString().equals(type.eventTypeId())
            && type.versions().stream().anyMatch(version -> typeVersionId.toString().equals(version.typeVersionId())
                && version.allowedEmitters().contains("08")));
    }

    /** 供已核当前主体和配置范围的调用方读取开放版本及会计可见字段。 */
    public CatalogView listSelectable() {
        List<EventTypeView> selectableTypes = new ArrayList<>();
        for (EventType type : eventTypes) {
            List<VersionView> versions = type.versions().stream()
                .filter(EventVersion::acceptsNewEvents)
                .map(version -> new VersionView(version.typeVersionId(), version.versionNo(),
                    version.fields().stream()
                        .filter(EventField::accountingVisible)
                        .map(field -> new FieldView(field.key().fieldCode(), field.key().scope().name(),
                            field.dataType(), field.displayName()))
                        .toList()))
                .toList();
            if (!versions.isEmpty()) {
                selectableTypes.add(new EventTypeView(type.eventTypeCode(), type.eventTypeId(),
                    type.displayName(), versions));
            }
        }
        return new CatalogView(selectableTypes);
    }

    private static List<EventType> readTypes(JsonNode root) {
        requireShape(root, 1, "目录根节点");
        Set<String> codes = new HashSet<>();
        Set<String> usedIds = new HashSet<>();
        List<EventType> types = new ArrayList<>();
        for (JsonNode type : requiredArray(root, "types")) {
            requireShape(type, 5, "事件类型");
            String code = requiredText(type, "eventTypeCode");
            requireUnique(codes, code, "eventTypeCode");
            String id = positiveDecimal(type, "eventTypeId");
            requireUnique(usedIds, id, "eventTypeId/typeVersionId");
            types.add(new EventType(code, id, requiredText(type, "displayName"),
                requiredText(type, "businessOwner"), readVersions(type, usedIds)));
        }
        return List.copyOf(types);
    }

    private static List<EventVersion> readVersions(JsonNode type, Set<String> usedIds) {
        JsonNode versions = requiredArray(type, "versions");
        if (versions.isEmpty()) {
            throw new IllegalArgumentException("事件类型缺少正式版本");
        }
        Set<String> versionNumbers = new HashSet<>();
        List<EventVersion> result = new ArrayList<>();
        for (JsonNode version : versions) {
            requireShape(version, 9, "事件类型版本");
            String id = positiveDecimal(version, "typeVersionId");
            requireUnique(usedIds, id, "eventTypeId/typeVersionId");
            String number = positiveDecimal(version, "versionNo");
            requireUnique(versionNumbers, number, "versionNo");
            Set<String> emitters = new HashSet<>();
            JsonNode allowedEmitters = requiredArray(version, "allowedEmitters");
            if (allowedEmitters.isEmpty()) {
                throw new IllegalArgumentException("事件类型版本缺少允许发出方");
            }
            for (JsonNode emitter : allowedEmitters) {
                requireUnique(emitters, requiredTextValue(emitter, "allowedEmitters"), "allowedEmitters");
            }
            result.add(new EventVersion(id, number, Set.copyOf(emitters), requiredText(version, "inputSchema"),
                positiveDecimal(version, "inputSchemaVersion"),
                VoucherCardinality.valueOf(requiredText(version, "voucherCardinality")),
                requiredBoolean(version, "acceptsNewEvents"), requiredText(version, "historicalInterpretation"),
                readFields(version)));
        }
        return List.copyOf(result);
    }

    private static List<EventField> readFields(JsonNode version) {
        Set<FieldKey> keys = new HashSet<>();
        List<EventField> fields = new ArrayList<>();
        for (JsonNode field : requiredArray(version, "fields")) {
            FieldScope scope = FieldScope.valueOf(requiredText(field, "scope"));
            requireShape(field, scope == FieldScope.LINE ? 7 : 6, "事件字段");
            FieldKey key = new FieldKey(requiredText(field, "fieldCode"), scope);
            requireUnique(keys, key, "fieldCode/scope");
            fields.add(new EventField(key, requiredText(field, "dataType"), requiredText(field, "displayName"),
                requiredText(field, "businessMeaning"), requiredBoolean(field, "accountingVisible"),
                scope == FieldScope.LINE ? requiredText(field, "stableLineIdentity") : null));
        }
        return List.copyOf(fields);
    }

    private static void requireShape(JsonNode node, int propertyCount, String name) {
        if (node == null || !node.isObject() || node.size() != propertyCount) {
            throw new IllegalArgumentException(name + "的字段集合无效");
        }
    }

    private static JsonNode requiredArray(JsonNode node, String key) {
        JsonNode value = node.path(key);
        if (!value.isArray()) {
            throw new IllegalArgumentException(key + "必须是数组");
        }
        return value;
    }

    private static String requiredText(JsonNode node, String key) {
        return requiredTextValue(node.path(key), key);
    }

    private static String requiredTextValue(JsonNode node, String key) {
        String value = node.textValue();
        if (value == null || value.isBlank() || !value.equals(value.strip())) {
            throw new IllegalArgumentException(key + "必须是非空且无首尾空白的字符串");
        }
        return value;
    }

    private static boolean requiredBoolean(JsonNode node, String key) {
        JsonNode value = node.path(key);
        if (!value.isBoolean()) {
            throw new IllegalArgumentException(key + "必须是布尔值");
        }
        return value.booleanValue();
    }

    private static String positiveDecimal(JsonNode node, String key) {
        String value = requiredText(node, key);
        if (!value.matches("[1-9][0-9]*")) {
            throw new IllegalArgumentException(key + "必须是正整数的标准十进制字符串");
        }
        return value;
    }

    private static <T> void requireUnique(Set<T> values, T value, String key) {
        if (!values.add(value)) {
            throw new IllegalArgumentException("目录中存在重复的" + key + "：" + value);
        }
    }

    private enum FieldScope { HEADER, LINE }
    private enum VoucherCardinality { EXACTLY_ONE, ONE_OR_MORE }

    private record EventType(String eventTypeCode, String eventTypeId, String displayName, String businessOwner,
                             List<EventVersion> versions) { }
    private record EventVersion(String typeVersionId, String versionNo, Set<String> allowedEmitters,
                                String inputSchema, String inputSchemaVersion, VoucherCardinality voucherCardinality,
                                boolean acceptsNewEvents, String historicalInterpretation, List<EventField> fields) { }
    private record FieldKey(String fieldCode, FieldScope scope) { }
    private record EventField(FieldKey key, String dataType, String displayName, String businessMeaning,
                              boolean accountingVisible, String stableLineIdentity) { }

    public record CatalogView(List<EventTypeView> types) {
        public CatalogView {
            types = List.copyOf(types);
        }
    }

    public record EventTypeView(String eventTypeCode, String eventTypeId, String displayName, List<VersionView> versions) {
        public EventTypeView {
            versions = List.copyOf(versions);
        }
    }

    public record VersionView(String typeVersionId, String versionNo, List<FieldView> fields) {
        public VersionView {
            fields = List.copyOf(fields);
        }
    }

    public record FieldView(String fieldCode, String scope, String dataType, String displayName) { }
}
