package com.fms.tenant;

import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.regex.Pattern;

/** 新建与现有企业升级使用同一份固定结构增量。 */
final class TenantPeriodObligationSchema {
    static final String VERSION = "V1_1_34__period_obligation.sql";
    static final String SOURCE = "sql/migrations/tenant-table-groups/" + VERSION;
    static final String SHA256 = "5E37FA2BF714444EF7505F3260A705642E4295E1EFFB80BC792D3D5BF7401D88";
    static final List<String> TABLES = List.of(
        "accounting_period", "accounting_period_rule", "accounting_period_close_command", "tenant_config");
    private static final Pattern CLOSE_CREATE = Pattern.compile("\\n\\)(?=\\s+ENGINE=InnoDB\\b)");

    private TenantPeriodObligationSchema() { }

    static List<String> statements(Path root) throws IOException {
        return statements(root, SOURCE, SHA256, TABLES);
    }

    static List<String> assetBasisStatements(Path root) throws IOException {
        return statements(root, TenantTableDefinitionSources.ASSET_BASIS_SOURCE,
            TenantTableDefinitionSources.ASSET_BASIS_SHA256, TenantTableDefinitionSources.ASSET_BASIS_TABLES);
    }

    static List<String> assetCreatorStatements(Path root) throws IOException {
        return statements(root, TenantTableDefinitionSources.ASSET_CREATOR_SOURCE,
            TenantTableDefinitionSources.ASSET_CREATOR_SHA256, List.of("fixed_asset"));
    }

    static List<String> firstMigrationStatements(Path root) throws IOException {
        return statements(root, TenantTableDefinitionSources.FIRST_MIGRATION_SOURCE,
            TenantTableDefinitionSources.FIRST_MIGRATION_SHA256, List.of(TenantTableDefinitionSources.FIRST_MIGRATION_TABLE));
    }

    static List<String> voucherAttachmentAndGroupStatements(Path root) throws IOException {
        return statements(root, TenantTableDefinitionSources.VOUCHER_FILES_GROUPS_SOURCE,
            TenantTableDefinitionSources.VOUCHER_FILES_GROUPS_SHA256, TenantTableDefinitionSources.VOUCHER_FILES_GROUPS_TABLES);
    }

    private static List<String> statements(Path root, String source, String sha, List<String> tables) throws IOException {
        byte[] bytes = Files.readAllBytes(root.resolve(source));
        try {
            if (!sha.equals(HexFormat.of().withUpperCase().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)))) {
                throw invalid();
            }
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
        String sql = String.join("\n", new String(bytes, StandardCharsets.UTF_8).lines()
            .filter(line -> !line.stripLeading().startsWith("--")).toList());
        List<String> statements = java.util.Arrays.stream(sql.split(";", -1)).map(String::strip)
            .filter(statement -> !statement.isEmpty()).toList();
        if (statements.size() != tables.size()) throw invalid();
        for (int i = 0; i < tables.size(); i++) {
            if (!statements.get(i).startsWith("ALTER TABLE `${tenant_code}_" + tables.get(i) + "`\n")) throw invalid();
        }
        return statements;
    }

    static String extendCreate(String sql, JsonNode table, String alter) {
        List<String> columns = new ArrayList<>();
        List<String> keys = new ArrayList<>();
        for (String line : alter.lines().skip(1).toList()) {
            String operation = line.strip().replaceFirst(",$", "");
            if (operation.startsWith("ADD COLUMN ")) columns.add(operation.substring(11));
            else if (operation.startsWith("ADD KEY ") || operation.startsWith("ADD UNIQUE KEY ")) keys.add(operation.substring(4));
            else throw invalid();
        }
        List<String> declaredColumns = new ArrayList<>(), declaredKeys = new ArrayList<>();
        for (JsonNode column : table.path("columns")) declaredColumns.add(column.path("definition").asText());
        for (JsonNode key : table.path("keys")) declaredKeys.add(key.asText());
        if (!hasSuffix(declaredColumns, columns) || !hasSuffix(declaredKeys, keys)) throw invalid();

        var end = CLOSE_CREATE.matcher(sql);
        if (!end.find()) throw invalid();
        int endIndex = end.start();
        // 原列和原索引顺序保持，先插入新列，再添加新索引。
        var firstKey = Pattern.compile("\\n    (?:PRIMARY KEY|UNIQUE KEY|KEY) ").matcher(sql);
        if (!firstKey.find() || firstKey.start() >= endIndex || end.find()) throw invalid();
        int keyStart = firstKey.start();
        String extraKeys = keys.isEmpty() ? "" : ",\n    " + String.join(",\n    ", keys);
        return sql.substring(0, keyStart) + "\n    " + String.join(",\n    ", columns) + ","
            + sql.substring(keyStart, endIndex) + extraKeys + sql.substring(endIndex);
    }

    private static boolean hasSuffix(List<String> declared, List<String> additions) {
        return declared.size() >= additions.size()
            && declared.subList(declared.size() - additions.size(), declared.size()).equals(additions);
    }

    private static TenantLifecycleFenceException invalid() {
        return new TenantLifecycleFenceException("追加字段或索引的具名迁移与当前企业目录不一致");
    }
}
