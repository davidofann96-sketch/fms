package com.fms.persistence;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 测试及验收环境的通用 JDBC 状态存储。
 *
 * <p>用于逐步替换早期阶段的内存仓储，确保服务重启后业务数据仍可恢复。
 * 业务仓储仍负责查询语义和约束，本类只负责可靠保存与读取。</p>
 */
@Component
@Profile({"test", "!external-in-memory"})
public class JdbcJsonStateStore {
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    public JdbcJsonStateStore(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
        this(jdbcTemplate, objectMapper, true);
    }

    @Autowired
    public JdbcJsonStateStore(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper,
            @Value("${fms.schema.auto-initialize:true}") boolean autoInitialize) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        if (!autoInitialize) return;
        jdbcTemplate.execute("""
            CREATE TABLE IF NOT EXISTS fms_repository_state (
              state_namespace VARCHAR(96) NOT NULL,
              state_key VARCHAR(255) NOT NULL,
              payload_json LONGTEXT NOT NULL,
              updated_at DATETIME NOT NULL,
              PRIMARY KEY (state_namespace, state_key)
            ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
            """);
    }

    public synchronized void save(String namespace, String key, Object value) {
        jdbcTemplate.update("""
            INSERT INTO fms_repository_state (state_namespace, state_key, payload_json, updated_at)
            VALUES (?, ?, ?, NOW())
            ON DUPLICATE KEY UPDATE payload_json=VALUES(payload_json), updated_at=NOW()
            """, namespace, key, write(value));
    }

    public synchronized void delete(String namespace, String key) {
        jdbcTemplate.update("DELETE FROM fms_repository_state WHERE state_namespace=? AND state_key=?", namespace, key);
    }

    public synchronized void clear(String namespace) {
        jdbcTemplate.update("DELETE FROM fms_repository_state WHERE state_namespace=?", namespace);
    }

    public <T> List<T> loadAll(String namespace, Class<T> type) {
        return jdbcTemplate.query("""
            SELECT payload_json FROM fms_repository_state
            WHERE state_namespace=? ORDER BY state_key
            """, (rs, rowNum) -> read(rs.getString("payload_json"), type), namespace);
    }

    /**
     * 按持久化主键读取单条状态。仓储的业务查询必须使用本方法或下面的
     * JSON 字段查询，不能依赖 JDBC 仓储父类在进程内保留的初始化缓存。
     */
    public <T> Optional<T> loadByKey(String namespace, String key, Class<T> type) {
        requireText(namespace, "namespace");
        requireText(key, "key");
        return jdbcTemplate.query("""
            SELECT payload_json FROM fms_repository_state
            WHERE state_namespace=? AND state_key=?
            """, (rs, rowNum) -> read(rs.getString("payload_json"), type), namespace, key)
            .stream().findFirst();
    }

    /** 按租户字段读取一个命名空间，SQL 只筛选目标租户，不加载全命名空间。 */
    public <T> List<T> loadByTenant(String namespace, String tenantCode, Class<T> type) {
        return loadByJsonField(namespace, "tenantCode", tenantCode, type);
    }

    /**
     * 按受控 JSON 字段读取一个命名空间。
     *
     * <p>字段名不能作为参数绑定，因而只能从白名单映射到固定 JSON path；值仍始终
     * 使用 JDBC 参数绑定。未知字段立即拒绝，避免动态 SQL/JSON path 注入。</p>
     */
    public <T> List<T> loadByJsonField(
        String namespace, String field, Object value, Class<T> type
    ) {
        return loadByJsonFields(namespace, Map.of(field, value), type);
    }

    /** 按多个受控 JSON 字段读取，供复合业务键查询使用。 */
    public <T> List<T> loadByJsonFields(
        String namespace, Map<String, ?> fields, Class<T> type
    ) {
        requireText(namespace, "namespace");
        List<Object> parameters = new ArrayList<>();
        parameters.add(namespace);
        String predicates = jsonPredicates(fields, parameters, "查询");
        String sql = """
            SELECT payload_json FROM fms_repository_state
            WHERE state_namespace=? AND %s
            ORDER BY state_key
            """.formatted(predicates);
        return jdbcTemplate.query(sql, (rs, rowNum) -> read(rs.getString("payload_json"), type), parameters.toArray());
    }

    /**
     * 按受控 JSON 字段单条删除状态。
     *
     * <p>字段名必须命中固定白名单，字段值始终使用 JDBC 参数绑定；整个范围由一条
     * DELETE 语句完成，调用方可在当前事务中获得原子删除语义。</p>
     */
    public synchronized int deleteByJsonFields(String namespace, Map<String, ?> fields) {
        requireText(namespace, "namespace");
        List<Object> parameters = new ArrayList<>();
        parameters.add(namespace);
        String predicates = jsonPredicates(fields, parameters, "删除");
        return jdbcTemplate.update(
            "DELETE FROM fms_repository_state WHERE state_namespace=? AND " + predicates,
            parameters.toArray()
        );
    }

    /** 归档用途：返回一个租户在各业务命名空间中的原始状态，不承担业务查询语义。 */
    public List<StateEntry> loadByTenant(String tenantCode) {
        return jdbcTemplate.query("""
            SELECT state_namespace, state_key, payload_json FROM fms_repository_state
            WHERE JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.tenantCode'))=?
            ORDER BY state_namespace, state_key
            """, (rs, rowNum) -> new StateEntry(
                rs.getString("state_namespace"), rs.getString("state_key"), rs.getString("payload_json")
            ), tenantCode);
    }

    /** 删除指定租户的持久化状态；保留的命名空间由调用方明确给出。 */
    public synchronized int deleteByTenant(String tenantCode, List<String> preservedNamespaces) {
        if (preservedNamespaces.isEmpty()) {
            return jdbcTemplate.update("""
                DELETE FROM fms_repository_state
                WHERE JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.tenantCode'))=?
                """, tenantCode);
        }
        String placeholders = String.join(",", java.util.Collections.nCopies(preservedNamespaces.size(), "?"));
        List<Object> parameters = new java.util.ArrayList<>();
        parameters.add(tenantCode);
        parameters.addAll(preservedNamespaces);
        return jdbcTemplate.update("""
            DELETE FROM fms_repository_state
            WHERE JSON_UNQUOTE(JSON_EXTRACT(payload_json, '$.tenantCode'))=?
              AND state_namespace NOT IN (%s)
            """.formatted(placeholders), parameters.toArray());
    }

    public record StateEntry(String namespace, String key, String payloadJson) {}

    private static void requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + "不能为空");
        }
    }

    private static String jsonPredicates(
        Map<String, ?> fields, List<Object> parameters, String operation
    ) {
        if (fields == null || fields.isEmpty()) {
            throw new IllegalArgumentException("JSON " + operation + "字段不能为空");
        }
        Map<String, ?> orderedFields = new LinkedHashMap<>(fields);
        orderedFields.keySet().forEach(field -> jsonPath(field, operation));
        if ("删除".equals(operation) && !orderedFields.containsKey("tenantCode")) {
            throw new IllegalArgumentException("JSON 删除必须包含 tenantCode 字段");
        }
        return orderedFields.entrySet().stream().map(entry -> {
            String path = jsonPath(entry.getKey(), operation);
            Object value = entry.getValue();
            if (value == null || (value instanceof String text && text.isBlank())) {
                throw new IllegalArgumentException("JSON " + operation + "值不能为空: " + entry.getKey());
            }
            parameters.add(value);
            return "JSON_UNQUOTE(JSON_EXTRACT(payload_json, '" + path + "'))=?";
        }).collect(Collectors.joining(" AND "));
    }

    private static String jsonPath(String field, String operation) {
        if (field == null || field.isBlank()) {
            throw new IllegalArgumentException("JSON " + operation + "字段不能为空");
        }
        return switch (field) {
            case "tenantCode" -> "$.tenantCode";
            case "year" -> "$.year";
            case "enabledPeriodCode" -> "$.enabledPeriodCode";
            case "source" -> "$.source";
            case "sourceNo" -> "$.sourceNo";
            case "tokenHash" -> "$.tokenHash";
            case "dimensionType" -> "$.dimensionType";
            case "externalCode" -> "$.externalCode";
            case "voucherId" -> "$.voucherId";
            default -> throw new IllegalArgumentException("不允许的 JSON " + operation + "字段: " + field);
        };
    }

    private String write(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("业务状态持久化失败", exception);
        }
    }

    private <T> T read(String json, Class<T> type) {
        try {
            return objectMapper.readValue(json, type);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("业务状态持久化数据无法读取", exception);
        }
    }
}
