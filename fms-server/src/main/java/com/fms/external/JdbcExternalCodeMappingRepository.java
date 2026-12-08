package com.fms.external;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.auxiliary.AuxiliaryManagementAccessService.ReferenceAccess;
import com.fms.persistence.JdbcJsonStateStore;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@Profile("!external-in-memory")
class JdbcExternalCodeMappingRepository extends InMemoryExternalCodeMappingRepository {
    private static final String NAMESPACE = "external-code-mapping";
    private final JdbcJsonStateStore store;
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    JdbcExternalCodeMappingRepository(JdbcJsonStateStore store) {
        this(store, null, null);
    }

    @Autowired
    JdbcExternalCodeMappingRepository(JdbcJsonStateStore store, JdbcTemplate jdbcTemplate,
        ObjectMapper objectMapper) {
        this.store = store;
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        store.loadAll(NAMESPACE, ExternalCodeMapping.class).forEach(super::save);
    }
    @Override public synchronized ExternalCodeMapping save(ExternalCodeMapping mapping) { ExternalCodeMapping saved = super.save(mapping); store.save(NAMESPACE, Long.toString(saved.mappingId()), saved); return saved; }
    @Override public synchronized void delete(long mappingId) { super.delete(mappingId); store.delete(NAMESPACE, Long.toString(mappingId)); }
    @Override public synchronized Optional<ExternalCodeMapping> findById(long mappingId) { return store.loadByKey(NAMESPACE, Long.toString(mappingId), ExternalCodeMapping.class); }
    @Override public synchronized List<ExternalCodeMapping> findByTenant(String tenantCode) { return store.loadByTenant(NAMESPACE, tenantCode, ExternalCodeMapping.class); }
    @Override public synchronized Optional<ExternalCodeMapping> findByKey(String tenantCode, String source, String dimensionType, String externalCode) {
        LinkedHashMap<String, Object> fields = new LinkedHashMap<>();
        fields.put("tenantCode", tenantCode);
        fields.put("source", source);
        fields.put("dimensionType", dimensionType);
        fields.put("externalCode", externalCode);
        return store.loadByJsonFields(NAMESPACE, fields, ExternalCodeMapping.class).stream()
            .filter(item -> item.status() == null || item.status().isBlank() || "ACTIVE".equalsIgnoreCase(item.status()))
            .findFirst();
    }

    @Override public List<ExternalCodeMapping> findByTenant(ReferenceAccess access) {
        if (access == null || jdbcTemplate == null || objectMapper == null) {
            throw new IllegalStateException("外部映射持久引用读取依赖缺失");
        }
        return access.execute(() -> jdbcTemplate.execute((ConnectionCallback<List<ExternalCodeMapping>>) connection -> {
            access.requireCurrentJdbcConnection(jdbcTemplate.getDataSource(),
                org.springframework.jdbc.datasource.DataSourceUtils.getTargetConnection(connection));
            List<ExternalCodeMapping> rows = new ArrayList<>();
            HashSet<Long> mappingIds = new HashSet<>();
            try (PreparedStatement statement = connection.prepareStatement("""
                SELECT state_key, payload_json
                FROM fms_repository_state
                WHERE state_namespace=?
                  AND JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.tenantCode'))=?
                ORDER BY state_key
                """)) {
                statement.setString(1, NAMESPACE);
                statement.setString(2, access.tenantCode());
                try (ResultSet resultSet = statement.executeQuery()) {
                    while (resultSet.next()) {
                        String stateKey = resultSet.getString("state_key");
                        String payload = resultSet.getString("payload_json");
                        ExternalCodeMapping mapping = parsePersistedMapping(access, stateKey, payload);
                        if (!mappingIds.add(mapping.mappingId())) {
                            throw new IllegalStateException("外部映射持久主键重复");
                        }
                        rows.add(mapping);
                    }
                }
            }
            access.requireCurrentJdbcConnection(jdbcTemplate.getDataSource(),
                org.springframework.jdbc.datasource.DataSourceUtils.getTargetConnection(connection));
            return List.copyOf(rows);
        }));
    }

    private ExternalCodeMapping parsePersistedMapping(ReferenceAccess access, String stateKey, String payload) {
        if (stateKey == null || stateKey.isBlank() || payload == null || payload.isBlank()) {
            throw new IllegalStateException("外部映射持久行身份缺失");
        }
        try {
            JsonNode root = objectMapper.readTree(payload);
            if (root == null || !root.isObject()) throw new IllegalStateException("外部映射持久JSON结构无效");
            JsonNode mappingId = integral(root, "mappingId");
            JsonNode targetValueId = integral(root, "targetValueId");
            text(root, "tenantCode");
            text(root, "source");
            text(root, "dimensionType");
            text(root, "externalCode");
            text(root, "status");
            ExternalCodeMapping parsed = objectMapper.treeToValue(root, ExternalCodeMapping.class);
            if (parsed.mappingId() <= 0 || parsed.targetValueId() <= 0
                || !Long.toString(parsed.mappingId()).equals(stateKey)
                || !access.tenantCode().equals(parsed.tenantCode())
                || mappingId.longValue() != parsed.mappingId()
                || targetValueId.longValue() != parsed.targetValueId()) {
                throw new IllegalStateException("外部映射持久归属或稳定键不一致");
            }
            return parsed;
        } catch (java.io.IOException failure) {
            throw new IllegalStateException("外部映射持久事实无法解析", failure);
        }
    }

    private JsonNode integral(JsonNode root, String field) {
        JsonNode value = root.get(field);
        if (value == null || !value.isIntegralNumber() || !value.canConvertToLong() || value.longValue() <= 0) {
            throw new IllegalStateException("外部映射持久稳定字段无效");
        }
        return value;
    }

    private String text(JsonNode root, String field) {
        JsonNode value = root.get(field);
        if (value == null || !value.isTextual() || value.textValue().isBlank()) {
            throw new IllegalStateException("外部映射持久文本字段无效");
        }
        return value.textValue();
    }
}
