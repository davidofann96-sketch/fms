package com.fms.tenant;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;

/** 只返回用于渲染的外观；企业原配置及内部修订不进入响应。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record TenantThemeAppearance(String themeId, String revision, String definitionVersion, String fallbackReason) {
    static final String CONFIG_KEY = "interfaceTheme";
    static final String DEFINITION_VERSION = "THEME_SET_1";
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Set<String> THEMES = Set.of("BLUE", "TEAL", "VIOLET");

    record Stored(String schemaVersion, String rootType, String selection) {}

    static TenantThemeAppearance project(long tenantId, String tenantCode, List<Stored> rows) {
        if (rows == null || rows.size() != 1 || rows.getFirst() == null) throw unavailable();
        Stored row = rows.getFirst();
        if (!"1".equals(row.schemaVersion()) || !"OBJECT".equals(row.rootType())) throw unavailable();
        String stored = row.selection();
        String revision = comparisonRevision(tenantId, tenantCode, stored);
        if (stored == null) return new TenantThemeAppearance("BLUE", revision, DEFINITION_VERSION, null);

        JsonNode node;
        try {
            node = JSON.readTree(stored);
        } catch (com.fasterxml.jackson.core.JsonProcessingException invalid) {
            return fallback(revision, "INVALID_CONFIGURATION");
        }
        if (node == null || !node.isObject() || node.size() != 3) return fallback(revision, "INVALID_CONFIGURATION");
        String theme = node.path("themeId").textValue();
        String definition = node.path("definitionVersion").textValue();
        String storedRevision = node.path("revision").textValue();
        if (definition == null || storedRevision == null || !storedRevision.matches("[0-9a-f]{32}")) {
            return fallback(revision, "INVALID_CONFIGURATION");
        }
        if (!DEFINITION_VERSION.equals(definition)) return fallback(revision, "INCOMPATIBLE_DEFINITION");
        if (!allowed(theme)) return fallback(revision, "UNKNOWN_THEME");
        return new TenantThemeAppearance(theme, revision, DEFINITION_VERSION, null);
    }

    static boolean allowed(String theme) { return theme != null && THEMES.contains(theme); }

    static TenantLifecycleFenceException unavailable() {
        return new TenantLifecycleFenceException("企业外观配置暂不可核");
    }

    private static TenantThemeAppearance fallback(String revision, String reason) {
        return new TenantThemeAppearance("BLUE", revision, DEFINITION_VERSION, reason);
    }

    private static String comparisonRevision(long tenantId, String tenantCode, String stored) {
        String binding = DEFINITION_VERSION + "\n" + tenantId + "\n" + tenantCode + "\n";
        String selection = stored == null ? "ABSENT" : "PRESENT\n" + stored;
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest((binding + selection).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("主题修订摘要算法不可用", impossible);
        }
    }
}
