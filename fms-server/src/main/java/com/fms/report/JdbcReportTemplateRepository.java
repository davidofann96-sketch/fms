package com.fms.report;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Optional;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 测试及验收环境使用的持久化报表模板仓储；系统初始模板仍由正式标准代码生成。 */
@Repository
@Profile("test")
class JdbcReportTemplateRepository extends InMemoryReportTemplateRepository {
    private static final String SYSTEM_SCOPE = "system";
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    JdbcReportTemplateRepository(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
        super();
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    /** 企业模板查询必须以当前数据库事务事实为准，不能读取父类初始化缓存。 */
    @Override
    public synchronized List<ReportTemplateResponse> enterpriseTemplates(String tenantCode) {
        return jdbcTemplate.query("""
            SELECT template_json
              FROM fms_report_template_state
             WHERE tenant_scope = ?
             ORDER BY template_code
            """, (rs, rowNum) -> read(rs.getString("template_json"), ReportTemplateResponse.class), tenantCode);
    }

    @Override
    public synchronized Optional<ReportTemplateResponse> findEnterpriseTemplate(
        String tenantCode,
        String templateCode
    ) {
        return persistedStateColumn(tenantCode, templateCode, "template_json")
            .map(json -> read(json, ReportTemplateResponse.class));
    }

    @Override
    public synchronized List<ReportTemplateLineResponse> templateLines(String tenantCode, String templateCode) {
        return persistedStateColumn(tenantCode, templateCode, "lines_json")
            .or(() -> SYSTEM_SCOPE.equals(tenantCode)
                ? Optional.empty()
                : persistedStateColumn(SYSTEM_SCOPE, templateCode, "lines_json"))
            .map(json -> read(json, new TypeReference<List<ReportTemplateLineResponse>>() {}))
            .orElseGet(() -> super.templateLines(SYSTEM_SCOPE, templateCode));
    }

    @Override
    public synchronized List<String> templateVisibleColumns(String tenantCode, String templateCode) {
        return persistedStateColumn(tenantCode, templateCode, "columns_json")
            .or(() -> SYSTEM_SCOPE.equals(tenantCode)
                ? Optional.empty()
                : persistedStateColumn(SYSTEM_SCOPE, templateCode, "columns_json"))
            .map(json -> read(json, new TypeReference<List<String>>() {}))
            .orElseGet(() -> super.templateVisibleColumns(SYSTEM_SCOPE, templateCode));
    }

    @Override
    public synchronized List<ReportTemplateVersionSnapshot> templateVersions(String tenantCode, String templateCode) {
        List<ReportTemplateVersionSnapshot> versions = persistedVersions(tenantCode, templateCode);
        if (!versions.isEmpty() || hasPersistedTemplate(tenantCode, templateCode)) {
            return versions;
        }
        if (!SYSTEM_SCOPE.equals(tenantCode)) {
            List<ReportTemplateVersionSnapshot> systemVersions = persistedVersions(SYSTEM_SCOPE, templateCode);
            if (!systemVersions.isEmpty() || hasPersistedTemplate(SYSTEM_SCOPE, templateCode)) {
                return systemVersions;
            }
        }
        return super.templateVersions(SYSTEM_SCOPE, templateCode);
    }

    @Override
    public synchronized List<ReportGenerationRuleResponse> generationRules(String tenantCode) {
        return jdbcTemplate.query("""
            SELECT rule_json
              FROM fms_report_generation_rule
             WHERE tenant_code = ?
             ORDER BY template_code, period_type
            """, (rs, rowNum) -> read(
                rs.getString("rule_json"), ReportGenerationRuleResponse.class
            ), tenantCode);
    }

    @Override
    public synchronized Optional<ReportGenerationRuleResponse> findGenerationRule(
        String tenantCode,
        String templateCode,
        String periodType
    ) {
        return jdbcTemplate.query("""
            SELECT rule_json
              FROM fms_report_generation_rule
             WHERE tenant_code = ? AND template_code = ? AND period_type = ?
            """, (rs, rowNum) -> read(
                rs.getString("rule_json"), ReportGenerationRuleResponse.class
            ), tenantCode, templateCode, periodType).stream().findFirst();
    }

    @Override
    public synchronized ReportTemplateResponse saveSystemPreset(ReportTemplateResponse template) {
        ReportTemplateResponse saved = super.saveSystemPreset(template);
        if (jdbcTemplate != null) persistTemplate(SYSTEM_SCOPE, template.templateCode());
        return saved;
    }

    @Override
    public synchronized ReportTemplateResponse saveEnterpriseTemplate(String tenantCode, ReportTemplateResponse template) {
        ReportTemplateResponse saved = super.saveEnterpriseTemplate(tenantCode, template);
        if (jdbcTemplate != null) persistTemplate(tenantCode, template.templateCode());
        return saved;
    }

    @Override
    public synchronized void deleteEnterpriseTemplate(String tenantCode, String templateCode) {
        super.deleteEnterpriseTemplate(tenantCode, templateCode);
        if (jdbcTemplate == null) return;
        jdbcTemplate.update("DELETE FROM fms_report_template_state WHERE tenant_scope=? AND template_code=?", tenantCode, templateCode);
        jdbcTemplate.update("DELETE FROM fms_report_template_version WHERE tenant_scope=? AND template_code=?", tenantCode, templateCode);
        jdbcTemplate.update("DELETE FROM fms_report_generation_rule WHERE tenant_code=? AND template_code=?", tenantCode, templateCode);
    }

    @Override
    public synchronized void saveSystemTemplateLines(String templateCode, List<ReportTemplateLineResponse> lines) {
        super.saveSystemTemplateLines(templateCode, lines);
        if (jdbcTemplate != null) persistTemplate(SYSTEM_SCOPE, templateCode);
    }

    @Override
    public synchronized void saveTemplateLines(String tenantCode, String templateCode, List<ReportTemplateLineResponse> lines) {
        super.saveTemplateLines(tenantCode, templateCode, lines);
        if (jdbcTemplate != null) persistTemplate(tenantCode, templateCode);
    }

    @Override
    public synchronized void saveTemplateVisibleColumns(String tenantCode, String templateCode, List<String> visibleColumns) {
        super.saveTemplateVisibleColumns(tenantCode, templateCode, visibleColumns);
        if (jdbcTemplate != null) persistTemplate(tenantCode, templateCode);
    }

    @Override
    public synchronized void saveTemplateVersion(String tenantCode, String templateCode, ReportTemplateVersionSnapshot version) {
        super.saveTemplateVersion(tenantCode, templateCode, version);
        if (jdbcTemplate == null) return;
        jdbcTemplate.update("""
            INSERT INTO fms_report_template_version
            (tenant_scope, template_code, version_code, version_json, updated_at)
            VALUES (?, ?, ?, ?, NOW())
            ON DUPLICATE KEY UPDATE version_json=VALUES(version_json), updated_at=NOW()
            """, tenantCode, templateCode, version.versionCode(), write(version));
    }

    @Override
    public synchronized ReportGenerationRuleResponse saveGenerationRule(String tenantCode, ReportGenerationRuleResponse rule) {
        ReportGenerationRuleResponse saved = super.saveGenerationRule(tenantCode, rule);
        if (jdbcTemplate != null) {
            jdbcTemplate.update("""
                INSERT INTO fms_report_generation_rule
                (tenant_code, template_code, period_type, rule_json, updated_at)
                VALUES (?, ?, ?, ?, NOW())
                ON DUPLICATE KEY UPDATE rule_json=VALUES(rule_json), updated_at=NOW()
                """, tenantCode, rule.templateCode(), rule.periodType(), write(rule));
        }
        return saved;
    }

    @Override
    public synchronized void deleteLegacyGenerationRules(String tenantCode, String templateCode) {
        super.deleteLegacyGenerationRules(tenantCode, templateCode);
        if (jdbcTemplate != null) {
            jdbcTemplate.update("DELETE FROM fms_report_generation_rule WHERE tenant_code=? AND template_code=? AND period_type<>'MULTI'",
                tenantCode, templateCode);
        }
    }

    @Override
    public synchronized void deleteGenerationRules(String tenantCode, String templateCode) {
        super.deleteGenerationRules(tenantCode, templateCode);
        if (jdbcTemplate != null) {
            jdbcTemplate.update("DELETE FROM fms_report_generation_rule WHERE tenant_code=? AND template_code=?", tenantCode, templateCode);
        }
    }

    private void createTables() {
        jdbcTemplate.execute("""
            CREATE TABLE IF NOT EXISTS fms_report_template_state (
              tenant_scope VARCHAR(64) NOT NULL,
              template_code VARCHAR(128) NOT NULL,
              template_json LONGTEXT NOT NULL,
              lines_json LONGTEXT NOT NULL,
              columns_json LONGTEXT NOT NULL,
              updated_at DATETIME NOT NULL,
              PRIMARY KEY (tenant_scope, template_code)
            ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
            """);
        jdbcTemplate.execute("""
            CREATE TABLE IF NOT EXISTS fms_report_template_version (
              tenant_scope VARCHAR(64) NOT NULL,
              template_code VARCHAR(128) NOT NULL,
              version_code VARCHAR(64) NOT NULL,
              version_json LONGTEXT NOT NULL,
              updated_at DATETIME NOT NULL,
              PRIMARY KEY (tenant_scope, template_code, version_code)
            ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
            """);
        jdbcTemplate.execute("""
            CREATE TABLE IF NOT EXISTS fms_report_generation_rule (
              tenant_code VARCHAR(64) NOT NULL,
              template_code VARCHAR(128) NOT NULL,
              period_type VARCHAR(32) NOT NULL,
              rule_json LONGTEXT NOT NULL,
              updated_at DATETIME NOT NULL,
              PRIMARY KEY (tenant_code, template_code, period_type)
            ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
            """);
    }

    private void loadPersistedState() {
        jdbcTemplate.query("""
            SELECT tenant_scope, template_code, template_json, lines_json, columns_json
            FROM fms_report_template_state ORDER BY tenant_scope, template_code
            """, rs -> {
                String scope = rs.getString("tenant_scope");
                String templateCode = rs.getString("template_code");
                ReportTemplateResponse template = read(rs.getString("template_json"), ReportTemplateResponse.class);
                List<ReportTemplateLineResponse> lines = read(rs.getString("lines_json"), new TypeReference<>() {});
                List<String> columns = read(rs.getString("columns_json"), new TypeReference<>() {});
                if (SYSTEM_SCOPE.equals(scope)) {
                    super.saveSystemPreset(template);
                    super.saveSystemTemplateLines(templateCode, lines);
                } else {
                    super.saveEnterpriseTemplate(scope, template);
                    super.saveTemplateLines(scope, templateCode, lines);
                }
                super.saveTemplateVisibleColumns(scope, templateCode, columns);
            });
        jdbcTemplate.query("""
            SELECT tenant_scope, template_code, version_json
            FROM fms_report_template_version ORDER BY tenant_scope, template_code, updated_at
            """, rs -> {
                String scope = rs.getString("tenant_scope");
                String templateCode = rs.getString("template_code");
                ReportTemplateVersionSnapshot version = read(rs.getString("version_json"), ReportTemplateVersionSnapshot.class);
                boolean exists = super.templateVersions(scope, templateCode).stream()
                    .anyMatch(item -> item.versionCode().equals(version.versionCode()));
                if (!exists) super.saveTemplateVersion(scope, templateCode, version);
            });
        jdbcTemplate.query("SELECT tenant_code, rule_json FROM fms_report_generation_rule ORDER BY tenant_code, template_code, period_type", rs -> {
            super.saveGenerationRule(
                rs.getString("tenant_code"), read(rs.getString("rule_json"), ReportGenerationRuleResponse.class)
            );
        });
    }

    private void persistTemplate(String scope, String templateCode) {
        ReportTemplateResponse template = SYSTEM_SCOPE.equals(scope)
            ? super.findSystemPreset(templateCode).orElse(null)
            : super.findEnterpriseTemplate(scope, templateCode).orElse(null);
        if (template == null) return;
        jdbcTemplate.update("""
            INSERT INTO fms_report_template_state
            (tenant_scope, template_code, template_json, lines_json, columns_json, updated_at)
            VALUES (?, ?, ?, ?, ?, NOW())
            ON DUPLICATE KEY UPDATE template_json=VALUES(template_json), lines_json=VALUES(lines_json),
              columns_json=VALUES(columns_json), updated_at=NOW()
            """, scope, templateCode, write(template), write(super.templateLines(scope, templateCode)),
            write(super.templateVisibleColumns(scope, templateCode)));
    }

    private Optional<String> persistedStateColumn(String tenantScope, String templateCode, String column) {
        String selectedColumn = switch (column) {
            case "template_json", "lines_json", "columns_json" -> column;
            default -> throw new IllegalArgumentException("不支持的报表模板状态列");
        };
        return jdbcTemplate.query("""
            SELECT %s
              FROM fms_report_template_state
             WHERE tenant_scope = ? AND template_code = ?
            """.formatted(selectedColumn), (rs, rowNum) -> rs.getString(1), tenantScope, templateCode)
            .stream()
            .findFirst();
    }

    private boolean hasPersistedTemplate(String tenantScope, String templateCode) {
        return jdbcTemplate.query("""
            SELECT 1
              FROM fms_report_template_state
             WHERE tenant_scope = ? AND template_code = ?
            """, (rs, rowNum) -> rs.getInt(1), tenantScope, templateCode).stream().findFirst().isPresent();
    }

    private List<ReportTemplateVersionSnapshot> persistedVersions(String tenantScope, String templateCode) {
        return jdbcTemplate.query("""
            SELECT version_json
              FROM fms_report_template_version
             WHERE tenant_scope = ? AND template_code = ?
             ORDER BY updated_at
            """, (rs, rowNum) -> read(
                rs.getString("version_json"), ReportTemplateVersionSnapshot.class
            ), tenantScope, templateCode);
    }

    private String write(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("报表模板持久化失败", exception);
        }
    }

    private <T> T read(String json, Class<T> type) {
        try {
            return objectMapper.readValue(json, type);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("报表模板持久化数据无法读取", exception);
        }
    }

    private <T> T read(String json, TypeReference<T> type) {
        try {
            return objectMapper.readValue(json, type);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("报表模板持久化数据无法读取", exception);
        }
    }
}
