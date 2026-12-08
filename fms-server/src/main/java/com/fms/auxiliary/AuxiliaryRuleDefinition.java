package com.fms.auxiliary;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.tenant.TenantLifecycleFenceException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public record AuxiliaryRuleDefinition(int formatVersion, ScopeKind scopeKind, List<String> scopeRefs,
    List<Dimension> dimensions, String sourceSnapshotRef) {

    private static final ObjectMapper JSON = new ObjectMapper()
        .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY, DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final Set<String> FIELDS = Set.of("formatVersion", "scopeKind", "scopeRefs", "dimensions", "sourceSnapshotRef");
    private static final Set<String> DIMENSION_FIELDS = Set.of("dimTypeId", "required", "multiValue");

    public enum ScopeKind { SUBJECT, CATEGORY, LEVEL, GROUP }

    public record Dimension(String dimTypeId, boolean required, boolean multiValue) { }

    public AuxiliaryRuleDefinition {
        scopeRefs = List.copyOf(scopeRefs);
        dimensions = List.copyOf(dimensions);
    }

    public static AuxiliaryRuleDefinition read(String original) {
        if (original == null) return null;
        try {
            JsonNode root = JSON.readTree(original);
            requireFields(root, FIELDS);
            JsonNode version = root.path("formatVersion");
            if (!version.isIntegralNumber() || !version.canConvertToInt() || version.intValue() != 1) throw invalid();
            var kind = ScopeKind.valueOf(requiredText(root.get("scopeKind")));
            JsonNode refs = root.path("scopeRefs");
            JsonNode dimensions = root.path("dimensions");
            if (!refs.isArray() || refs.isEmpty() || !dimensions.isArray() || dimensions.isEmpty()) throw invalid();

            var references = new ArrayList<String>();
            var seenReferences = new HashSet<String>();
            for (var value : refs) {
                String reference = requiredText(value);
                if (!seenReferences.add(reference)) throw invalid();
                references.add(reference);
            }
            var requirements = new ArrayList<Dimension>();
            var seenTypes = new HashSet<String>();
            for (var value : dimensions) {
                requireFields(value, DIMENSION_FIELDS);
                String typeId = requiredText(value.get("dimTypeId"));
                var required = value.path("required");
                var multiValue = value.path("multiValue");
                if (!seenTypes.add(typeId) || !required.isBoolean() || !multiValue.isBoolean()) throw invalid();
                requirements.add(new Dimension(typeId, required.booleanValue(), multiValue.booleanValue()));
            }
            JsonNode source = root.get("sourceSnapshotRef");
            return new AuxiliaryRuleDefinition(1, kind, references, requirements,
                source == null || source.isNull() ? null : requiredText(source));
        } catch (JsonProcessingException | IllegalArgumentException failure) {
            throw invalid();
        }
    }

    private static void requireFields(JsonNode node, Set<String> allowedFields) {
        if (node == null || !node.isObject()) throw invalid();
        var names = node.fieldNames();
        while (names.hasNext()) {
            if (!allowedFields.contains(names.next())) throw invalid();
        }
    }

    private static String requiredText(JsonNode node) {
        if (node == null || !node.isTextual() || node.textValue().isBlank()) throw invalid();
        String text = node.textValue();
        if (!StandardCharsets.UTF_8.newEncoder().canEncode(text)) throw invalid();
        return text;
    }

    private static TenantLifecycleFenceException invalid() {
        return new TenantLifecycleFenceException("辅助规则完整定义无法核实");
    }
}
