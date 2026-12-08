package com.fms.tenant;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/** 只读核对已安装的公共控制事实；历史修复由受控离线流程执行。 */
@Component("tenantLifecycleFenceSchemaInitializer")
class TenantLifecycleFenceSchemaInitializer {
    private static final String IDENTITY_INDEX = "uk_fms_tenant_lifecycle_fence_id";
    private static final String CODE_LOCK_TABLE = "fms_tenant_code_lock";
    private final TenantLifecycleControlMapper mapper;

    TenantLifecycleFenceSchemaInitializer(TenantLifecycleControlMapper mapper) {
        this.mapper = mapper;
        // 启动不能建立、回填或退休身份，也不能把缺版本当成允许自动迁移。
        try {
            Integer installed = mapper.countInstalledVersion();
            if (installed == null || installed != 1) {
                throw new TenantLifecycleFenceException("公共企业控制版本未安装");
            }
            requireInstalledControlSchema();
            requireValidHistoricalCodes();
            requireValidStableKeys();
            requireValidIdentityBindings();
            requireCodeLockCoverage();
        } catch (RuntimeException failure) {
            // JDBC异常可能带连接信息，不能作为启动异常原因向外传播。
            throw new TenantLifecycleFenceException("公共企业控制结构或版本未就绪");
        }
    }

    private void requireInstalledControlSchema() {
        validateInstalledControlSchema(mapper.controlTables(), mapper.controlColumns(), mapper.controlIndexes());
    }

    static void validateInstalledControlSchema(List<Map<String, Object>> tables,
                                               List<Map<String, Object>> columns,
                                               List<Map<String, Object>> indexes) {
        java.util.Set<String> expectedTables = java.util.Set.of(
            "fms_tenant_code_lock|innodb|BASE TABLE|ascii_bin",
            "fms_tenant_identity_registry|innodb|BASE TABLE|utf8mb4_0900_ai_ci",
            "fms_tenant_lifecycle_fence|innodb|BASE TABLE|utf8mb4_0900_ai_ci");
        java.util.Set<String> actualTables = tables.stream().map(row -> metadataText(row, "name") + "|"
            + metadataText(row, "engine").toLowerCase(Locale.ROOT) + "|" + metadataText(row, "table_type")
            + "|" + metadataText(row, "collation").toLowerCase(Locale.ROOT)).collect(Collectors.toSet());
        if (tables.size() != 3 || !expectedTables.equals(actualTables)) throw invalidCoreSchema();
        java.util.Set<String> expectedColumns = java.util.Set.of(
            "fms_tenant_code_lock|tenant_code_key|1|varchar(32)|NO|1|||ascii|ascii_bin",
            "fms_tenant_code_lock|created_at|2|datetime(6)|NO|0|CURRENT_TIMESTAMP(6)|||",
            "fms_tenant_identity_registry|tenant_id|1|bigint|NO|1||auto_increment||",
            "fms_tenant_identity_registry|tenant_code|2|varchar(32)|NO|1|||utf8mb4|utf8mb4_0900_ai_ci",
            "fms_tenant_identity_registry|created_at|3|datetime(6)|NO|0|CURRENT_TIMESTAMP(6)|||",
            "fms_tenant_identity_registry|retired_at|4|datetime(6)|YES|1||||",
            "fms_tenant_lifecycle_fence|fence_key|1|varchar(64)|NO|1|||utf8mb4|utf8mb4_0900_ai_ci",
            "fms_tenant_lifecycle_fence|tenant_id|2|bigint|NO|1||||",
            "fms_tenant_lifecycle_fence|tenant_code|3|varchar(32)|NO|1|||utf8mb4|utf8mb4_0900_ai_ci",
            "fms_tenant_lifecycle_fence|status|4|varchar(16)|NO|1|||utf8mb4|utf8mb4_0900_ai_ci",
            "fms_tenant_lifecycle_fence|updated_at|5|datetime(6)|NO|1||||");
        java.util.Set<String> actualColumns = new java.util.HashSet<>();
        for (Map<String, Object> row : columns) {
            if (!metadataText(row, "generation_expression").isBlank()) throw invalidCoreSchema();
            String type = metadataText(row, "column_type").toLowerCase(Locale.ROOT).replaceAll("^bigint\\([0-9]+\\)$", "bigint");
            String defaultValue = metadataText(row, "default_value").toUpperCase(Locale.ROOT);
            String extra = metadataText(row, "extra").toLowerCase(Locale.ROOT);
            if (extra.equals("default_generated") && defaultValue.equals("CURRENT_TIMESTAMP(6)")) extra = "";
            actualColumns.add(String.join("|", metadataText(row, "table"), metadataText(row, "name"),
                metadataText(row, "ordinal"), type, metadataText(row, "nullable"), metadataText(row, "default_is_null"),
                defaultValue, extra, metadataText(row, "character_set").toLowerCase(Locale.ROOT),
                metadataText(row, "collation").toLowerCase(Locale.ROOT)));
        }
        if (columns.size() != 11 || !expectedColumns.equals(actualColumns)) throw invalidCoreSchema();
        Map<String, List<Map<String, Object>>> grouped = indexes.stream().collect(Collectors.groupingBy(
            row -> metadataText(row, "table") + "|" + metadataText(row, "name")));
        java.util.Set<String> shapes = new java.util.HashSet<>();
        for (var entry : grouped.entrySet()) {
            List<Map<String, Object>> rows = entry.getValue().stream().sorted(java.util.Comparator.comparingInt(
                row -> Integer.parseInt(metadataText(row, "ordinal")))).toList();
            String table = metadataText(rows.getFirst(), "table");
            if (!java.util.Set.of("fms_tenant_code_lock", "fms_tenant_identity_registry", "fms_tenant_lifecycle_fence").contains(table)) throw invalidCoreSchema();
            String nonUnique = metadataText(rows.getFirst(), "non_unique");
            if (!java.util.Set.of("0", "1").contains(nonUnique)) throw invalidCoreSchema();
            boolean fullBtree = true;
            boolean redundantUnique = false;
            java.util.Set<String> uniqueFields = table.equals("fms_tenant_code_lock") ? java.util.Set.of("tenant_code_key")
                : table.equals("fms_tenant_identity_registry") ? java.util.Set.of("tenant_id")
                : java.util.Set.of("fence_key", "tenant_id", "tenant_code");
            for (int i = 0; i < rows.size(); i++) {
                Map<String, Object> row = rows.get(i);
                if (!metadataText(row, "ordinal").equals(String.valueOf(i + 1))
                    || !nonUnique.equals(metadataText(row, "non_unique"))) throw invalidCoreSchema();
                String prefix = metadataText(row, "prefix_is_null");
                if (!java.util.Set.of("0", "1").contains(prefix)) throw invalidCoreSchema();
                boolean full = prefix.equals("1") && metadataText(row, "index_type").equalsIgnoreCase("BTREE");
                fullBtree &= full;
                redundantUnique |= full && uniqueFields.contains(metadataText(row, "column"));
            }
            // 不绑合法索引名或总数；额外唯一约束不能收窄已有合法行集合。
            if (nonUnique.equals("0") && !redundantUnique) throw invalidCoreSchema();
            if (fullBtree) shapes.add(table + "|" + nonUnique + "|" + rows.stream()
                .map(row -> metadataText(row, "column")).collect(Collectors.joining(","))
                + (metadataText(rows.getFirst(), "name").equalsIgnoreCase("PRIMARY") ? "|PRIMARY" : ""));
        }
        for (String required : List.of("fms_tenant_code_lock|0|tenant_code_key|PRIMARY",
            "fms_tenant_identity_registry|0|tenant_id|PRIMARY", "fms_tenant_identity_registry|1|tenant_code,tenant_id",
            "fms_tenant_lifecycle_fence|0|fence_key|PRIMARY", "fms_tenant_lifecycle_fence|0|tenant_id",
            "fms_tenant_lifecycle_fence|0|tenant_code")) {
            if (!shapes.contains(required)) throw invalidCoreSchema();
        }
    }

    private void requireValidHistoricalCodes() {
        Integer invalid = mapper.countInvalidHistoricalCodes();
        if (invalid == null || invalid != 0) throw new TenantLifecycleFenceException("公共企业历史编码无效");
    }

    private void requireValidStableKeys() {
        Integer invalid = mapper.countInvalidStableKeys();
        if (invalid == null || invalid != 0) throw new TenantLifecycleFenceException("公共企业稳定锁键无效");
    }

    private static String metadataText(Map<String, Object> row, String field) {
        if (!row.containsKey(field)) throw invalidCoreSchema();
        Object value = row.get(field);
        return value == null ? "" : value.toString();
    }

    static void validateInitialCoreSchema(SchemaMetadata metadata) {
        if (!"InnoDB".equalsIgnoreCase(metadata.registryEngine())
            || !"InnoDB".equalsIgnoreCase(metadata.fenceEngine())) {
            throw invalidCoreSchema();
        }

        requireColumn(metadata.registryColumns(), "tenant_id", "bigint", "NO", null, null, true);
        requireColumn(metadata.registryColumns(), "tenant_code", "varchar", "NO", 32, null, false);
        requireColumn(metadata.registryColumns(), "created_at", "datetime", "NO", null, 6, false);
        requireColumn(metadata.registryColumns(), "retired_at", "datetime", "YES", null, 6, false);
        requireSinglePrimary(metadata.registryIndexes(), "tenant_id");

        requireColumn(metadata.fenceColumns(), "fence_key", "varchar", "NO", 64, null, false);
        requireColumn(metadata.fenceColumns(), "tenant_code", "varchar", "NO", 32, null, false);
        requireColumn(metadata.fenceColumns(), "status", "varchar", "NO", 16, null, false);
        requireColumn(metadata.fenceColumns(), "updated_at", "datetime", "NO", null, 6, false);
        Column fenceIdentity = metadata.fenceColumns().get("tenant_id");
        if (fenceIdentity != null && !"bigint".equalsIgnoreCase(fenceIdentity.dataType())) {
            throw invalidCoreSchema();
        }
        requireSinglePrimary(metadata.fenceIndexes(), "fence_key");
        Map<String, List<IndexColumn>> uniqueIndexes = metadata.fenceIndexes().stream()
            .filter(index -> index.nonUnique() == 0)
            .collect(Collectors.groupingBy(IndexColumn::indexName));
        boolean hasSingleTenantCodeUnique = uniqueIndexes.values().stream().anyMatch(index ->
            index.size() == 1
                && "tenant_code".equalsIgnoreCase(index.getFirst().columnName())
                && index.getFirst().sequence() == 1
        );
        if (!hasSingleTenantCodeUnique) {
            throw invalidCoreSchema();
        }
    }

    static void validateCodeLockSchema(CodeLockMetadata metadata) {
        if (!"InnoDB".equalsIgnoreCase(metadata.engine()) || metadata.columns().size() != 2) {
            throw invalidCodeLockSchema();
        }
        requireColumn(
            metadata.columns(), "tenant_code_key", "varchar", "NO", 32, null, false,
            "ascii", "ascii_bin"
        );
        requireColumn(
            metadata.columns(), "created_at", "datetime", "NO", null, 6, false,
            null, null
        );
        requireSingleCodeLockPrimary(metadata.indexes());
    }

    private static void requireColumn(
        Map<String, Column> columns,
        String name,
        String dataType,
        String nullable,
        Integer charLength,
        Integer datetimePrecision,
        boolean autoIncrement
    ) {
        Column column = columns.get(name);
        if (column == null
            || !dataType.equalsIgnoreCase(column.dataType())
            || !nullable.equalsIgnoreCase(column.nullable())
            || !java.util.Objects.equals(charLength, column.charLength())
            || !java.util.Objects.equals(datetimePrecision, column.datetimePrecision())
            || (autoIncrement && (column.extra() == null
                || !column.extra().toLowerCase(java.util.Locale.ROOT).contains("auto_increment")))) {
            throw invalidCoreSchema();
        }
    }

    private static void requireColumn(
        Map<String, Column> columns,
        String name,
        String dataType,
        String nullable,
        Integer charLength,
        Integer datetimePrecision,
        boolean autoIncrement,
        String characterSet,
        String collation
    ) {
        Column column = columns.get(name);
        if (column == null
            || !dataType.equalsIgnoreCase(column.dataType())
            || !nullable.equalsIgnoreCase(column.nullable())
            || !java.util.Objects.equals(charLength, column.charLength())
            || !java.util.Objects.equals(datetimePrecision, column.datetimePrecision())
            || (characterSet != null && !characterSet.equalsIgnoreCase(column.characterSet()))
            || (collation != null && !collation.equalsIgnoreCase(column.collation()))
            || column.isGenerated()
            || (autoIncrement && (column.extra() == null
                || !column.extra().toLowerCase(Locale.ROOT).contains("auto_increment")))) {
            throw invalidCodeLockSchema();
        }
    }

    private static void requireSinglePrimary(List<IndexColumn> indexes, String columnName) {
        List<IndexColumn> primary = indexes.stream()
            .filter(index -> "PRIMARY".equalsIgnoreCase(index.indexName()))
            .toList();
        if (primary.size() != 1
            || primary.getFirst().sequence() != 1
            || primary.getFirst().nonUnique() != 0
            || !columnName.equalsIgnoreCase(primary.getFirst().columnName())) {
            throw invalidCoreSchema();
        }
    }

    private static void requireSingleCodeLockPrimary(List<IndexColumn> indexes) {
        List<IndexColumn> primary = indexes.stream()
            .filter(index -> "PRIMARY".equalsIgnoreCase(index.indexName()))
            .toList();
        boolean hasAdditionalUniqueIndex = indexes.stream()
            .anyMatch(index -> index.nonUnique() == 0
                && !"PRIMARY".equalsIgnoreCase(index.indexName()));
        if (hasAdditionalUniqueIndex
            || primary.size() != 1
            || primary.getFirst().sequence() != 1
            || primary.getFirst().nonUnique() != 0
            || !"tenant_code_key".equalsIgnoreCase(primary.getFirst().columnName())) {
            throw invalidCodeLockSchema();
        }
    }

    private static TenantLifecycleFenceException invalidCoreSchema() {
        return new TenantLifecycleFenceException("租户生命周期锁锚点核心结构校验失败");
    }

    private static TenantLifecycleFenceException invalidCodeLockSchema() {
        return new TenantLifecycleFenceException("租户编码稳定锁结构校验失败");
    }

    private void requireValidIdentityBindings() {
        Integer invalid = mapper.countInvalidBindings();
        Integer duplicates = mapper.countDuplicateBindings();
        Integer orphanActive = mapper.countOrphanActiveIdentities();
        Integer duplicateActiveCodes = mapper.countDuplicateActiveCodes();
        if (invalid == null || invalid != 0 || duplicates == null || duplicates != 0
            || orphanActive == null || orphanActive != 0
            || duplicateActiveCodes == null || duplicateActiveCodes != 0) {
            throw new TenantLifecycleFenceException("租户生命周期身份结构不完整");
        }
    }

    private void requireCodeLockCoverage() {
        Integer missing = mapper.countMissingCodeLocks();
        if (missing == null || missing != 0) {
            throw new TenantLifecycleFenceException("租户编码稳定锁历史覆盖不完整");
        }
    }

    record Column(
        String dataType,
        String nullable,
        Integer charLength,
        Integer datetimePrecision,
        String extra,
        String characterSet,
        String collation,
        String generationExpression
    ) {
        Column(
            String dataType,
            String nullable,
            Integer charLength,
            Integer datetimePrecision,
            String extra
        ) {
            this(dataType, nullable, charLength, datetimePrecision, extra, null, null, null);
        }

        boolean isGenerated() {
            if (generationExpression != null && !generationExpression.isBlank()) return true;
            String normalizedExtra = extra == null ? "" : extra.toLowerCase(Locale.ROOT);
            return normalizedExtra.contains("virtual generated")
                || normalizedExtra.contains("stored generated");
        }
    }

    record IndexColumn(String indexName, String columnName, int sequence, int nonUnique) {}

    record SchemaMetadata(
        String registryEngine,
        Map<String, Column> registryColumns,
        List<IndexColumn> registryIndexes,
        String fenceEngine,
        Map<String, Column> fenceColumns,
        List<IndexColumn> fenceIndexes
    ) {
        SchemaMetadata withRegistryEngine(String engine) {
            return new SchemaMetadata(engine, registryColumns, registryIndexes, fenceEngine, fenceColumns, fenceIndexes);
        }
    }

    record CodeLockMetadata(
        String engine,
        Map<String, Column> columns,
        List<IndexColumn> indexes
    ) {}
}
