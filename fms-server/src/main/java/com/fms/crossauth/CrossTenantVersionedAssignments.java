package com.fms.crossauth;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fms.common.exception.BusinessException;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;
import org.springframework.http.HttpStatus;

/** 13分配批次的精确无损输入；同用户同内容去重，冲突拒绝。 */
final class CrossTenantVersionedAssignments {
    private static final ObjectMapper JSON = new ObjectMapper(new JsonFactory()
        .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)).enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    record Item(long userId, Set<CrossTenantPackageCatalog.PermissionPackage> packages,
                Long expectedRevision, String semanticsVersion) { }
    final long expectedRelationRevision;
    final List<Item> items;
    private CrossTenantVersionedAssignments(long expectedRelationRevision, List<Item> items) {
        this.expectedRelationRevision = expectedRelationRevision; this.items = List.copyOf(items);
    }

    static CrossTenantVersionedAssignments parse(String body) {
        try {
            JsonNode root = JSON.readTree(body);
            if (!(root instanceof ObjectNode object)) throw invalid();
            rejectUnknown(object, Set.of("expectedRevision", "items"));
            long expected = positiveText(object.get("expectedRevision"));
            JsonNode items = object.get("items");
            if (items == null || !items.isArray() || items.isEmpty()) throw invalid();
            var unique = new TreeMap<Long, Item>();
            for (JsonNode node : items) {
                if (!(node instanceof ObjectNode item)) throw invalid();
                rejectUnknown(item, Set.of("userId", "assignedPermissions", "expectedAssignmentRevision", "assignedPermissionSemanticsVersion"));
                long userId = positiveText(item.get("userId"));
                if (!item.has("expectedAssignmentRevision")) throw invalid();
                JsonNode expectedNode = item.get("expectedAssignmentRevision");
                Long revision = expectedNode.isNull() ? null : positiveText(expectedNode);
                JsonNode assigned = item.get("assignedPermissions");
                if (assigned == null || !assigned.isArray() || assigned.isEmpty()) throw invalid();
                var packages = EnumSet.noneOf(CrossTenantPackageCatalog.PermissionPackage.class);
                for (JsonNode value : assigned) packages.add(CrossTenantPackageCatalog.PermissionPackage.valueOf(text(value)));
                String version = item.has("assignedPermissionSemanticsVersion")
                    ? text(item.get("assignedPermissionSemanticsVersion")) : null;
                if (version != null) CrossTenantPackageCatalog.packageActions(version);
                var candidate = new Item(userId, Set.copyOf(packages), revision, version);
                Item previous = unique.putIfAbsent(userId, candidate);
                if (previous != null && !previous.equals(candidate)) throw invalid();
            }
            return new CrossTenantVersionedAssignments(expected, new ArrayList<>(unique.values()));
        } catch (BusinessException known) { throw known; }
        catch (RuntimeException | java.io.IOException invalid) { throw invalid(); }
    }
    private static void rejectUnknown(ObjectNode node, Set<String> allowed) {
        var names = node.fieldNames(); while (names.hasNext()) if (!allowed.contains(names.next())) throw invalid();
    }
    private static long positiveText(JsonNode value) {
        String number = text(value);
        if (!number.matches("[1-9][0-9]{0,18}")) throw invalid();
        long parsed = Long.parseLong(number);
        if (parsed <= 0 || !Long.toString(parsed).equals(number)) throw invalid();
        return parsed;
    }
    private static String text(JsonNode value) {
        if (value == null || !value.isTextual()) throw invalid();
        return value.textValue();
    }
    private static BusinessException invalid() {
        return new BusinessException(90130001, "跨企业分配输入无效", HttpStatus.BAD_REQUEST);
    }
}