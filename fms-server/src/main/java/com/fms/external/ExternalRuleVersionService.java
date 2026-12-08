package com.fms.external;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fms.audit.AuditEvent;
import com.fms.audit.AuditEventRepository;
import java.math.BigDecimal;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class ExternalRuleVersionService {
    private long nextMemoryId = 1;
    private final Map<Long, ExternalRuleVersion> memory = new LinkedHashMap<>();
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final AuditEventRepository auditEventRepository;

    ExternalRuleVersionService() {
        this(null, new ObjectMapper().findAndRegisterModules(), null);
    }

    ExternalRuleVersionService(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
        this(jdbcTemplate, objectMapper, null);
    }

    @Autowired
    ExternalRuleVersionService(
        JdbcTemplate jdbcTemplate,
        ObjectMapper objectMapper,
        AuditEventRepository auditEventRepository
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.auditEventRepository = auditEventRepository;
    }

    synchronized ExternalRuleVersion createDraft(
        String tenantCode,
        long stableRuleId,
        String sourceCode,
        String documentType,
        LocalDate effectiveFrom,
        LocalDate effectiveTo,
        int priority,
        List<ExternalRuleCondition> conditions,
        List<ExternalMappingEntry> entries
    ) {
        return createDraft(
            tenantCode, stableRuleId, sourceCode, documentType, effectiveFrom, effectiveTo, priority,
            conditions, entries, 0L
        );
    }

    /** 创建人由已认证的管理台账主流程传入；0 仅保留旧内存夹具兼容路径。 */
    synchronized ExternalRuleVersion createDraft(
        String tenantCode,
        long stableRuleId,
        String sourceCode,
        String documentType,
        LocalDate effectiveFrom,
        LocalDate effectiveTo,
        int priority,
        List<ExternalRuleCondition> conditions,
        List<ExternalMappingEntry> entries,
        long createdBy
    ) {
        return createDraft(
            tenantCode, stableRuleId, sourceCode, documentType, effectiveFrom, effectiveTo, priority,
            conditions, entries, createdBy, null
        );
    }

    private synchronized ExternalRuleVersion createDraft(
        String tenantCode,
        long stableRuleId,
        String sourceCode,
        String documentType,
        LocalDate effectiveFrom,
        LocalDate effectiveTo,
        int priority,
        List<ExternalRuleCondition> conditions,
        List<ExternalMappingEntry> entries,
        long createdBy,
        Long copyFromVersionId
    ) {
        validateDraft(tenantCode, sourceCode, documentType, effectiveFrom, effectiveTo, priority, conditions, entries);
        if (jdbcTemplate == null) {
            LocalDateTime now = LocalDateTime.now();
            int version = memory.values().stream().filter(item -> item.stableRuleId() == stableRuleId)
                .mapToInt(ExternalRuleVersion::version).max().orElse(0) + 1;
            ExternalRuleVersion created = new ExternalRuleVersion(
                nextMemoryId++, stableRuleId, version, tenantCode, sourceCode, documentType,
                effectiveFrom, effectiveTo, priority, ExternalRuleStatus.DRAFT, conditions, entries,
                createdBy, createdBy, 0L, now, null, now, List.of(), copyFromVersionId,
                false, BigDecimal.ZERO, BigDecimal.ZERO
            );
            memory.put(created.versionId(), created);
            return created;
        }
        String ruleCode = ruleCode(stableRuleId);
        Integer current = jdbcTemplate.queryForObject("""
            SELECT COALESCE(MAX(version_no), 0)
            FROM external_mapping_rule_version
            WHERE tenant_code = ? AND rule_code = ?
            """, Integer.class, tenantCode, ruleCode);
        int version = (current == null ? 0 : current) + 1;
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO external_mapping_rule_version
                  (tenant_code, rule_code, version_no, source_code, doc_type,
                   effective_from, effective_until, priority, status,
                   condition_json, entries_json, copy_from_version_id, created_by, modified_by,
                   simulation_passed, simulation_debit, simulation_credit)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'DRAFT', ?, ?, ?, ?, ?, FALSE, 0, 0)
                """, Statement.RETURN_GENERATED_KEYS);
            statement.setString(1, tenantCode);
            statement.setString(2, ruleCode);
            statement.setInt(3, version);
            statement.setString(4, sourceCode);
            statement.setString(5, documentType);
            statement.setDate(6, Date.valueOf(effectiveFrom));
            if (effectiveTo == null) statement.setNull(7, java.sql.Types.DATE);
            else statement.setDate(7, Date.valueOf(effectiveTo));
            statement.setInt(8, priority);
            statement.setString(9, write(conditions == null ? List.of() : conditions));
            statement.setString(10, write(entries));
            if (copyFromVersionId == null) statement.setNull(11, java.sql.Types.BIGINT);
            else statement.setLong(11, copyFromVersionId);
            statement.setLong(12, createdBy);
            statement.setLong(13, createdBy);
            return statement;
        }, keyHolder);
        Number id = keyHolder.getKey();
        if (id == null) throw new IllegalStateException("规则版本 ID 未生成");
        ExternalRuleVersion created = find(id.longValue()).orElseThrow();
        return copyFromVersionId == null ? created : created.withCopyFromVersionId(copyFromVersionId);
    }

    synchronized ExternalRuleVersion publish(long versionId) {
        return publish(versionId, 0L);
    }

    @Transactional
    synchronized ExternalRuleVersion publish(long versionId, long actorId) {
        boolean controlledPublish = actorId > 0;
        if (controlledPublish) requireActor(actorId, "发布");
        ExternalRuleVersion draft = require(versionId);
        if (draft.status() != ExternalRuleStatus.DRAFT) {
            throw new IllegalArgumentException("只有草稿规则版本可以发布");
        }
        if (controlledPublish && draft.createdBy() > 0 && draft.createdBy() == actorId) {
            throw new IllegalArgumentException("规则创建人与发布人不能相同");
        }
        validateDraft(
            draft.tenantCode(), draft.sourceCode(), draft.documentType(), draft.effectiveFrom(), draft.effectiveTo(),
            draft.priority(), draft.conditions(), draft.entries()
        );
        if (controlledPublish && !draft.simulationPassed()) {
            throw new IllegalArgumentException("规则发布前至少需要一次通过试算，且试算结果必须借贷平衡");
        }
        if (controlledPublish && draft.simulationDebit().compareTo(draft.simulationCredit()) != 0) {
            throw new IllegalArgumentException("规则发布前试算结果必须借贷平衡");
        }
        boolean ambiguous = all(draft.tenantCode()).stream()
            .filter(item -> item.status() == ExternalRuleStatus.PUBLISHED)
            .filter(item -> sourceOverlaps(item.sourceCode(), draft.sourceCode()))
            .filter(item -> item.documentType().equals(draft.documentType()))
            .filter(item -> item.priority() == draft.priority())
            .filter(item -> dateOverlaps(item, draft))
            .anyMatch(item -> conditionsMayOverlap(item.conditions(), draft.conditions()));
        if (ambiguous) throw new IllegalArgumentException("同优先级规则的生效区间和条件重叠");
        ExternalRuleVersion published = withStatus(draft, ExternalRuleStatus.PUBLISHED).withPublishedBy(actorId);
        if (jdbcTemplate == null) {
            memory.put(versionId, published);
        } else {
            int affected = jdbcTemplate.update("""
                UPDATE external_mapping_rule_version
                SET status = 'PUBLISHED', published_by = ?, publish_time = NOW()
                WHERE id = ? AND status = 'DRAFT'
                """, actorId, versionId);
            if (affected != 1) throw new IllegalArgumentException("规则版本发布状态已变化");
            published = find(versionId).orElseThrow();
        }
        return published;
    }

    synchronized ExternalRuleVersion updatePriority(long versionId, int priority) {
        return updatePriority(versionId, priority, 0L);
    }

    synchronized ExternalRuleVersion updatePriority(long versionId, int priority, long actorId) {
        ExternalRuleVersion current = require(versionId);
        if (current.status() != ExternalRuleStatus.DRAFT) throw new IllegalArgumentException("已发布规则版本不可修改");
        if (priority < 0) throw new IllegalArgumentException("优先级不能小于 0");
        ExternalRuleVersion updated = new ExternalRuleVersion(
            current.versionId(), current.stableRuleId(), current.version(), current.tenantCode(),
            current.sourceCode(), current.documentType(), current.effectiveFrom(), current.effectiveTo(),
            priority, current.status(), current.conditions(), current.entries(), current.createdBy(),
            actorId > 0 ? actorId : current.modifiedBy(), current.publishedBy(), current.createTime(),
            current.publishTime(), LocalDateTime.now(), current.history(), current.copyFromVersionId(), false,
            BigDecimal.ZERO, BigDecimal.ZERO
        );
        if (jdbcTemplate == null) memory.put(versionId, updated);
        else if (actorId > 0) jdbcTemplate.update(
            "UPDATE external_mapping_rule_version SET priority = ?, modified_by = ?, simulation_passed = FALSE, simulation_debit = 0, simulation_credit = 0 WHERE id = ? AND status = 'DRAFT'",
            priority, actorId, versionId
        );
        else jdbcTemplate.update(
            "UPDATE external_mapping_rule_version SET priority = ?, simulation_passed = FALSE, simulation_debit = 0, simulation_credit = 0 WHERE id = ? AND status = 'DRAFT'",
            priority, versionId
        );
        return updated;
    }

    synchronized ExternalRuleVersion updateDraft(
        long versionId,
        String sourceCode,
        String documentType,
        LocalDate effectiveFrom,
        LocalDate effectiveTo,
        int priority,
        List<ExternalRuleCondition> conditions,
        List<ExternalMappingEntry> entries
    ) {
        return updateDraft(
            versionId, sourceCode, documentType, effectiveFrom, effectiveTo, priority, conditions, entries, 0L
        );
    }

    synchronized ExternalRuleVersion updateDraft(
        long versionId,
        String sourceCode,
        String documentType,
        LocalDate effectiveFrom,
        LocalDate effectiveTo,
        int priority,
        List<ExternalRuleCondition> conditions,
        List<ExternalMappingEntry> entries,
        long modifiedBy
    ) {
        ExternalRuleVersion current = require(versionId);
        requireDraft(current, "修改");
        validateDraft(current.tenantCode(), sourceCode, documentType, effectiveFrom, effectiveTo, priority, conditions, entries);
        List<ExternalRuleCondition> safeConditions = conditions == null ? List.of() : List.copyOf(conditions);
        ExternalRuleVersion updated = new ExternalRuleVersion(
            current.versionId(), current.stableRuleId(), current.version(), current.tenantCode(),
            sourceCode, documentType, effectiveFrom, effectiveTo, priority, ExternalRuleStatus.DRAFT,
            safeConditions, entries, current.createdBy(), modifiedBy > 0 ? modifiedBy : current.modifiedBy(),
            current.publishedBy(), current.createTime(), current.publishTime(), LocalDateTime.now(),
            current.history(), current.copyFromVersionId(), false, BigDecimal.ZERO, BigDecimal.ZERO
        );
        if (jdbcTemplate == null) {
            memory.put(versionId, updated);
            return updated;
        }
        int affected = jdbcTemplate.update(connection -> {
            PreparedStatement statement = connection.prepareStatement("""
                UPDATE external_mapping_rule_version
                SET source_code = ?, doc_type = ?, effective_from = ?, effective_until = ?,
                    priority = ?, condition_json = ?, entries_json = ?, modified_by = ?,
                    simulation_passed = FALSE, simulation_debit = 0, simulation_credit = 0
                WHERE id = ? AND status = 'DRAFT'
                """);
            statement.setString(1, sourceCode);
            statement.setString(2, documentType);
            statement.setDate(3, Date.valueOf(effectiveFrom));
            if (effectiveTo == null) statement.setNull(4, java.sql.Types.DATE);
            else statement.setDate(4, Date.valueOf(effectiveTo));
            statement.setInt(5, priority);
            statement.setString(6, write(safeConditions));
            statement.setString(7, write(entries));
            statement.setLong(8, modifiedBy > 0 ? modifiedBy : current.modifiedBy());
            statement.setLong(9, versionId);
            return statement;
        });
        if (affected != 1) throw new IllegalArgumentException("规则版本状态已变化");
        return find(versionId).orElseThrow();
    }

    synchronized void deleteDraft(long versionId) {
        ExternalRuleVersion current = require(versionId);
        requireDraft(current, "删除");
        if (jdbcTemplate == null) {
            memory.remove(versionId);
            return;
        }
        int affected = jdbcTemplate.update(
            "DELETE FROM external_mapping_rule_version WHERE id = ? AND status = 'DRAFT'",
            versionId
        );
        if (affected != 1) throw new IllegalArgumentException("规则版本状态已变化");
    }

    @Transactional
    synchronized ExternalRuleVersion retire(long versionId) {
        ExternalRuleVersion current = require(versionId);
        if (current.status() == ExternalRuleStatus.RETIRED) {
            throw new IllegalArgumentException("规则版本已停用");
        }
        if (current.status() != ExternalRuleStatus.PUBLISHED) {
            throw new IllegalArgumentException("只有已发布规则版本可以停用");
        }
        ExternalRuleVersion retired = withStatus(current, ExternalRuleStatus.RETIRED);
        if (jdbcTemplate == null) {
            memory.put(versionId, retired);
            return retired;
        }
        int affected = jdbcTemplate.update(
            "UPDATE external_mapping_rule_version SET status = 'RETIRED' WHERE id = ? AND status = 'PUBLISHED'",
            versionId
        );
        if (affected != 1) throw new IllegalArgumentException("规则版本状态已变化");
        return find(versionId).orElseThrow();
    }

    synchronized ExternalRuleVersion copyAsDraft(long versionId) {
        return copyAsDraft(versionId, 0L);
    }

    synchronized ExternalRuleVersion copyAsDraft(long versionId, long createdBy) {
        ExternalRuleVersion current = require(versionId);
        if (current.status() == ExternalRuleStatus.DRAFT) throw new IllegalArgumentException("草稿版本无需复制");
        return createDraft(
            current.tenantCode(), current.stableRuleId(), current.sourceCode(), current.documentType(),
            current.effectiveFrom(), current.effectiveTo(), current.priority(), current.conditions(), current.entries(),
            createdBy, current.versionId()
        );
    }

    /** 记录最近一次试算结果；草稿内容改变后由 updateDraft 自动清除。 */
    synchronized ExternalRuleVersion recordSimulation(long versionId, ExternalRuleSimulationResult result) {
        ExternalRuleVersion current = require(versionId);
        requireDraft(current, "试算");
        if (result == null || result.debit() == null || result.credit() == null) {
            throw new IllegalArgumentException("试算结果不完整");
        }
        boolean valid = result.balanced()
            && !result.entries().isEmpty()
            && result.debit().signum() >= 0
            && result.credit().signum() >= 0
            && result.debit().compareTo(result.credit()) == 0
            && result.entries().stream().allMatch(entry -> entry.amount() != null
                && entry.amount().signum() >= 0 && moneyPrecision(entry.amount()));
        ExternalRuleVersion updated = current.withSimulation(valid, result.debit(), result.credit());
        if (jdbcTemplate == null) {
            memory.put(versionId, updated);
        } else {
            int affected = jdbcTemplate.update("""
                UPDATE external_mapping_rule_version
                SET simulation_passed = ?, simulation_debit = ?, simulation_credit = ?
                WHERE id = ? AND status = 'DRAFT'
                """, valid, result.debit(), result.credit(), versionId);
            if (affected != 1) throw new IllegalArgumentException("规则版本状态已变化");
            updated = find(versionId).orElseThrow();
        }
        return updated;
    }

    ExternalRuleVersion resolve(
        String tenantCode,
        String sourceCode,
        String documentType,
        LocalDate businessDate,
        Map<String, Object> payload
    ) {
        List<ExternalRuleVersion> matches = all(tenantCode).stream()
            .filter(item -> item.status() == ExternalRuleStatus.PUBLISHED)
            .filter(item -> item.sourceCode().equals(sourceCode) || item.sourceCode().equals("*"))
            .filter(item -> item.documentType().equals(documentType))
            .filter(item -> !businessDate.isBefore(item.effectiveFrom()))
            .filter(item -> item.effectiveTo() == null || !businessDate.isAfter(item.effectiveTo()))
            .filter(item -> matches(item.conditions(), payload))
            .toList();
        if (matches.isEmpty()) {
            throw new IllegalArgumentException("没有匹配的已发布规则版本");
        }
        int bestPriority = matches.stream()
            .mapToInt(ExternalRuleVersion::priority)
            .min()
            .orElseThrow();
        List<ExternalRuleVersion> preferred = matches.stream()
            .filter(item -> item.priority() == bestPriority)
            .toList();
        if (preferred.size() > 1) {
            throw new IllegalArgumentException("匹配的已发布规则版本存在歧义");
        }
        return preferred.getFirst();
    }

    Optional<ExternalRuleVersion> find(long versionId) {
        if (jdbcTemplate == null) return Optional.ofNullable(memory.get(versionId));
        return jdbcTemplate.query(
            SELECT_COLUMNS + " WHERE id = ?",
            (rs, rowNum) -> map(rs), versionId
        ).stream().findFirst();
    }

    /** 返回规则版本及其可读生命周期历史；历史来源为既有审计事件和版本链。 */
    ExternalRuleVersion detail(long versionId) {
        ExternalRuleVersion current = require(versionId);
        return withLifecycleHistory(current);
    }

    List<ExternalRuleVersion> list(String tenantCode) {
        return List.copyOf(all(tenantCode));
    }

    synchronized long nextStableRuleId(String tenantCode) {
        if (jdbcTemplate == null) {
            return memory.values().stream()
                .filter(item -> item.tenantCode().equals(tenantCode))
                .mapToLong(ExternalRuleVersion::stableRuleId)
                .max().orElse(0L) + 1L;
        }
        Long current = jdbcTemplate.queryForObject("""
            SELECT COALESCE(MAX(CAST(SUBSTRING(rule_code, 6) AS UNSIGNED)), 0)
            FROM external_mapping_rule_version
            WHERE tenant_code = ? AND rule_code LIKE 'RULE-%'
            """, Long.class, tenantCode);
        return (current == null ? 0L : current) + 1L;
    }

    private List<ExternalRuleVersion> all(String tenantCode) {
        if (jdbcTemplate == null) {
            return memory.values().stream().filter(item -> item.tenantCode().equals(tenantCode)).toList();
        }
        return jdbcTemplate.query(
            SELECT_COLUMNS + " WHERE tenant_code = ? ORDER BY rule_code, version_no DESC",
            (rs, rowNum) -> map(rs), tenantCode
        );
    }

    private ExternalRuleVersion map(java.sql.ResultSet rs) throws java.sql.SQLException {
        Date effectiveUntil = rs.getDate("effective_until");
        Timestamp createTime = rs.getTimestamp("create_time");
        Timestamp publishTime = rs.getTimestamp("publish_time");
        long copyFromVersion = rs.getLong("copy_from_version_id");
        Long copyFromVersionId = rs.wasNull() ? null : copyFromVersion;
        LocalDateTime createdAt = createTime == null ? null : createTime.toLocalDateTime();
        LocalDateTime publishedAt = publishTime == null ? null : publishTime.toLocalDateTime();
        return new ExternalRuleVersion(
            rs.getLong("id"), parseRuleId(rs.getString("rule_code")), rs.getInt("version_no"),
            rs.getString("tenant_code"), rs.getString("source_code"), rs.getString("doc_type"),
            rs.getDate("effective_from").toLocalDate(),
            effectiveUntil == null ? null : effectiveUntil.toLocalDate(),
            rs.getInt("priority"), ExternalRuleStatus.valueOf(rs.getString("status")),
            read(rs.getString("condition_json"), new TypeReference<>() {}),
            read(rs.getString("entries_json"), new TypeReference<>() {}),
            rs.getLong("created_by"), rs.getLong("modified_by"), rs.getLong("published_by"),
            createdAt, publishedAt, publishedAt == null ? createdAt : publishedAt, List.of(), copyFromVersionId,
            rs.getBoolean("simulation_passed"), decimal(rs, "simulation_debit"), decimal(rs, "simulation_credit")
        );
    }

    private ExternalRuleVersion require(long versionId) {
        return find(versionId).orElseThrow(() -> new IllegalArgumentException("规则版本不存在"));
    }

    private void requireDraft(ExternalRuleVersion current, String action) {
        if (current.status() == ExternalRuleStatus.PUBLISHED) {
            throw new IllegalArgumentException("已发布规则版本不可修改或删除");
        }
        if (current.status() == ExternalRuleStatus.RETIRED) {
            throw new IllegalArgumentException("已停用规则版本不可修改或删除");
        }
        if (current.status() != ExternalRuleStatus.DRAFT) {
            throw new IllegalArgumentException("只有草稿规则版本可以" + action);
        }
    }

    private void validateDraft(
        String tenantCode, String sourceCode, String documentType, LocalDate effectiveFrom,
        LocalDate effectiveTo, int priority, List<ExternalRuleCondition> conditions,
        List<ExternalMappingEntry> entries
    ) {
        if (tenantCode == null || tenantCode.isBlank() || sourceCode == null || sourceCode.isBlank()
            || documentType == null || documentType.isBlank()) {
            throw new IllegalArgumentException("规则适用范围不完整");
        }
        if (effectiveFrom == null || effectiveTo != null && effectiveTo.isBefore(effectiveFrom)) {
            throw new IllegalArgumentException("规则生效区间不合法");
        }
        if (priority < 0 || entries == null || entries.isEmpty()) {
            throw new IllegalArgumentException("规则优先级或分录不合法");
        }
        validateConditions(conditions);
        java.util.Set<Integer> sequences = new java.util.HashSet<>();
        for (ExternalMappingEntry entry : entries) {
            if (entry == null || entry.sequence() < 1 || !sequences.add(entry.sequence())) {
                throw new IllegalArgumentException("规则分录序号必须为正数且唯一");
            }
            String direction = entry.direction() == null ? "" : entry.direction().trim().toUpperCase(java.util.Locale.ROOT);
            if (!direction.equals("DEBIT") && !direction.equals("CREDIT")) {
                throw new IllegalArgumentException("规则分录方向不合法");
            }
            String amountSource = normalizeAmountSource(entry.amountSource());
            ExternalRuleAggregation aggregation = ExternalRuleAggregation.from(entry.aggregation());
            if (entry.fixedAmount() != null && !amountSource.equals("FIXED")) {
                throw new IllegalArgumentException("固定金额只允许用于固定金额来源");
            }
            if (amountSource.equals("FIXED") && (entry.fixedAmount() == null || entry.fixedAmount().signum() < 0)) {
                throw new IllegalArgumentException("固定金额来源必须填写非负固定金额");
            }
            if (entry.fixedAmount() != null && !moneyPrecision(entry.fixedAmount())) {
                throw new IllegalArgumentException("固定金额最多保留 2 位小数");
            }
            if (aggregation == ExternalRuleAggregation.GROUP_BY_ITEM
                && (entry.groupBy() == null || entry.groupBy().isBlank())) {
                throw new IllegalArgumentException("按分组聚合必须填写分组字段");
            }
            if (aggregation != ExternalRuleAggregation.GROUP_BY_ITEM
                && entry.groupBy() != null && !entry.groupBy().isBlank()) {
                throw new IllegalArgumentException("仅按物料分组时允许填写分组字段");
            }
            if ((aggregation == ExternalRuleAggregation.EACH_LINE || aggregation == ExternalRuleAggregation.GROUP_BY_ITEM)
                && !(amountSource.equals("LINE_AMOUNT") || amountSource.equals("QUANTITY_X_PRICE"))) {
                throw new IllegalArgumentException("逐行或分组聚合必须使用逐行金额来源");
            }
            if (aggregation == ExternalRuleAggregation.DOCUMENT
                && (amountSource.equals("LINE_AMOUNT") || amountSource.equals("QUANTITY_X_PRICE"))) {
                throw new IllegalArgumentException("整单聚合不能使用逐行金额来源");
            }
        }
    }

    private void requireActor(long actorId, String action) {
        if (actorId <= 0) throw new IllegalArgumentException(action + "人身份不能为空");
    }

    private boolean moneyPrecision(BigDecimal value) {
        return value != null && Math.max(0, value.stripTrailingZeros().scale()) <= 2;
    }

    private BigDecimal decimal(java.sql.ResultSet resultSet, String column) throws java.sql.SQLException {
        BigDecimal value = resultSet.getBigDecimal(column);
        return value == null ? BigDecimal.ZERO : value;
    }

    private String normalizeAmountSource(String source) {
        if (source == null || source.isBlank()) throw new IllegalArgumentException("金额来源不能为空");
        String normalized = source.trim().toUpperCase(java.util.Locale.ROOT);
        if ("QUANTITY_TIMES_UNIT_PRICE".equals(normalized)) return "QUANTITY_X_PRICE";
        if (!java.util.Set.of("TOTAL", "NET", "TAX", "FIXED", "LINE_AMOUNT", "QUANTITY_X_PRICE")
            .contains(normalized)) {
            throw new IllegalArgumentException("不支持的金额来源: " + source);
        }
        return normalized;
    }

    private void validateConditions(List<ExternalRuleCondition> conditions) {
        if (conditions == null) return;
        for (ExternalRuleCondition condition : conditions) {
            if (condition == null || condition.field() == null || condition.field().isBlank()
                || condition.operator() == null || condition.operator().isBlank()) {
                throw new IllegalArgumentException("规则条件字段和操作符不能为空");
            }
            String operator = condition.operator().trim().toUpperCase(java.util.Locale.ROOT);
            List<String> values = condition.values() == null ? List.of() : condition.values();
            switch (operator) {
                case "EQUALS" -> {
                    if (values.size() != 1) throw new IllegalArgumentException("等于条件必须填写一个值");
                }
                case "IN" -> {
                    if (values.isEmpty()) throw new IllegalArgumentException("包含于条件至少填写一个值");
                }
                case "EXISTS", "NOT_EXISTS" -> {
                    if (!values.isEmpty()) throw new IllegalArgumentException("存在性条件不能填写比较值");
                }
                case "RANGE" -> {
                    if (values.size() != 2) throw new IllegalArgumentException("数值区间必须填写起止值");
                    try {
                        BigDecimal from = new BigDecimal(values.get(0));
                        BigDecimal to = new BigDecimal(values.get(1));
                        if (from.compareTo(to) > 0) throw new IllegalArgumentException("数值区间起始值不能大于结束值");
                    } catch (NumberFormatException exception) {
                        throw new IllegalArgumentException("数值区间必须使用数字", exception);
                    }
                }
                default -> throw new IllegalArgumentException("不支持的规则条件操作符");
            }
        }
    }

    private ExternalRuleVersion withStatus(ExternalRuleVersion value, ExternalRuleStatus status) {
        return new ExternalRuleVersion(
            value.versionId(), value.stableRuleId(), value.version(), value.tenantCode(), value.sourceCode(),
            value.documentType(), value.effectiveFrom(), value.effectiveTo(), value.priority(), status,
            value.conditions(), value.entries(), value.createdBy(), value.modifiedBy(), value.publishedBy(),
            value.createTime(), value.publishTime(), value.updateTime(), value.history(), value.copyFromVersionId(),
            value.simulationPassed(), value.simulationDebit(), value.simulationCredit()
        );
    }

    private ExternalRuleVersion withLifecycleHistory(ExternalRuleVersion current) {
        List<ExternalRuleVersion> chain = all(current.tenantCode()).stream()
            .filter(item -> item.stableRuleId() == current.stableRuleId())
            .sorted(Comparator.comparingInt(ExternalRuleVersion::version))
            .toList();
        Long sourceVersionId = current.copyFromVersionId();
        if (sourceVersionId == null && current.version() > 1) {
            sourceVersionId = chain.stream()
                .filter(item -> item.version() == current.version() - 1)
                .map(ExternalRuleVersion::versionId)
                .findFirst()
                .orElse(null);
        }

        List<ExternalRuleHistory> auditHistory = auditHistory(chain, current.versionId(), sourceVersionId);
        Long auditSourceVersionId = sourceVersionIdFromHistory(auditHistory, current.versionId());
        if (auditSourceVersionId != null) sourceVersionId = auditSourceVersionId;
        List<ExternalRuleHistory> versionChainHistory = versionChainHistory(chain, current.version(), sourceVersionId);
        List<ExternalRuleHistory> history = mergeHistory(auditHistory, versionChainHistory);
        LocalDateTime lastUpdated = history.stream()
            .map(ExternalRuleHistory::occurredAt)
            .filter(Objects::nonNull)
            .max(LocalDateTime::compareTo)
            .orElse(current.updateTime());
        return current.withHistory(history, sourceVersionId, lastUpdated);
    }

    private List<ExternalRuleHistory> mergeHistory(
        List<ExternalRuleHistory> auditHistory,
        List<ExternalRuleHistory> versionChainHistory
    ) {
        if (auditHistory.isEmpty()) return versionChainHistory;
        java.util.Set<String> auditedLifecycleEvents = auditHistory.stream()
            .map(this::historyKey)
            .collect(java.util.stream.Collectors.toSet());
        return java.util.stream.Stream.concat(
                auditHistory.stream(),
                versionChainHistory.stream().filter(item -> !auditedLifecycleEvents.contains(historyKey(item)))
            )
            .sorted(Comparator.comparing(
                ExternalRuleHistory::occurredAt,
                Comparator.nullsLast(Comparator.naturalOrder())
            ))
            .toList();
    }

    private String historyKey(ExternalRuleHistory item) {
        String action = item.action();
        String lifecycle = action.contains("创建外部映射规则") ? "CREATE"
            : action.contains("发布外部映射规则") ? "PUBLISH"
            : action.contains("停用外部映射规则") ? "RETIRE"
            : action;
        return item.versionId() + ":" + lifecycle;
    }

    private List<ExternalRuleHistory> auditHistory(
        List<ExternalRuleVersion> chain,
        long currentVersionId,
        Long currentSourceVersionId
    ) {
        if (auditEventRepository == null) return List.of();
        String tenantCode = chain.getFirst().tenantCode();
        Map<Long, ExternalRuleVersion> versionsById = chain.stream()
            .collect(java.util.stream.Collectors.toMap(ExternalRuleVersion::versionId, item -> item));
        Map<Long, Long> sourceVersionIds = new LinkedHashMap<>();
        ExternalRuleVersion previous = null;
        for (ExternalRuleVersion item : chain) {
            Long sourceVersionId = item.copyFromVersionId();
            if (sourceVersionId == null && previous != null && item.version() == previous.version() + 1) {
                sourceVersionId = previous.versionId();
            }
            if (item.versionId() == currentVersionId
                && currentSourceVersionId != null) {
                sourceVersionId = currentSourceVersionId;
            }
            sourceVersionIds.put(item.versionId(), sourceVersionId);
            previous = item;
        }
        java.util.Set<String> targetCodes = versionsById.keySet().stream()
            .map(value -> Long.toString(value))
            .collect(java.util.stream.Collectors.toSet());
        List<AuditEvent> events = auditEventRepository.findByTenant(tenantCode);
        if (events == null) return List.of();
        return events.stream()
            .filter(event -> "外部系统接入".equals(event.targetType()))
            .filter(event -> targetCodes.contains(event.targetCode()))
            .filter(this::isRuleAudit)
            .map(event -> {
                ExternalRuleVersion version = versionsById.get(Long.valueOf(event.targetCode()));
                Long sourceVersionId = sourceVersionIds.get(version.versionId());
                if (event.action().contains("新版本")) {
                    sourceVersionId = sourceVersionIdFromAudit(event, sourceVersionId);
                }
                return historyFromAudit(event, version, sourceVersionId);
            })
            .sorted(Comparator.comparing(
                ExternalRuleHistory::occurredAt,
                Comparator.nullsLast(Comparator.naturalOrder())
            ))
            .toList();
    }

    private Long sourceVersionIdFromHistory(List<ExternalRuleHistory> history, long currentVersionId) {
        return history.stream()
            .filter(item -> item.versionId() == currentVersionId)
            .map(ExternalRuleHistory::sourceVersionId)
            .filter(Objects::nonNull)
            .findFirst()
            .orElse(null);
    }

    private Long sourceVersionIdFromAudit(AuditEvent event, Long fallback) {
        if (event.beforeSnapshot() == null || event.beforeSnapshot().isBlank()) return fallback;
        try {
            JsonNode versionId = objectMapper.readTree(event.beforeSnapshot()).get("versionId");
            if (versionId == null || !(versionId.isNumber() || versionId.isTextual())) return fallback;
            return Long.parseLong(versionId.asText());
        } catch (JsonProcessingException | RuntimeException ignored) {
            return fallback;
        }
    }

    private boolean isRuleAudit(AuditEvent event) {
        return event.action().contains("外部映射规则");
    }

    private ExternalRuleHistory historyFromAudit(
        AuditEvent event,
        ExternalRuleVersion current,
        Long sourceVersionId
    ) {
        String action = event.action();
        String fromStatus = null;
        String toStatus = null;
        long actorId = current.createdBy();
        if (action.contains("创建外部映射规则")) toStatus = ExternalRuleStatus.DRAFT.name();
        if (action.contains("修改外部映射规则草稿")) {
            fromStatus = ExternalRuleStatus.DRAFT.name();
            toStatus = ExternalRuleStatus.DRAFT.name();
            actorId = current.modifiedBy();
        } else if (action.contains("发布外部映射规则")) {
            fromStatus = ExternalRuleStatus.DRAFT.name();
            toStatus = ExternalRuleStatus.PUBLISHED.name();
            actorId = current.publishedBy();
        } else if (action.contains("停用外部映射规则")) {
            fromStatus = ExternalRuleStatus.PUBLISHED.name();
            toStatus = ExternalRuleStatus.RETIRED.name();
            actorId = current.modifiedBy();
        } else if (action.contains("删除外部映射规则")) {
            fromStatus = ExternalRuleStatus.DRAFT.name();
            actorId = current.modifiedBy();
        }
        return new ExternalRuleHistory(
            current.versionId(), current.version(), action, fromStatus, toStatus, actorId,
            event.operator(), event.createTime(), action.contains("新版本") ? sourceVersionId : null
        );
    }

    private List<ExternalRuleHistory> versionChainHistory(
        List<ExternalRuleVersion> chain,
        int currentVersion,
        Long sourceVersionId
    ) {
        List<ExternalRuleHistory> history = new java.util.ArrayList<>();
        ExternalRuleVersion previous = null;
        for (ExternalRuleVersion item : chain) {
            Long itemSourceVersionId = previous == null ? null : previous.versionId();
            if (item.version() == currentVersion) {
                itemSourceVersionId = sourceVersionId;
            }
            if (item.createTime() != null) {
                history.add(new ExternalRuleHistory(
                    item.versionId(), item.version(), "创建外部映射规则草稿", null,
                    ExternalRuleStatus.DRAFT.name(), item.createdBy(), null, item.createTime(),
                    itemSourceVersionId
                ));
            }
            if (item.publishTime() != null) {
                history.add(new ExternalRuleHistory(
                    item.versionId(), item.version(), "发布外部映射规则", ExternalRuleStatus.DRAFT.name(),
                    ExternalRuleStatus.PUBLISHED.name(), item.publishedBy(), null, item.publishTime(), null
                ));
            }
            if (item.status() == ExternalRuleStatus.RETIRED) {
                history.add(new ExternalRuleHistory(
                    item.versionId(), item.version(), "停用外部映射规则", ExternalRuleStatus.PUBLISHED.name(),
                    ExternalRuleStatus.RETIRED.name(), item.modifiedBy(), null, item.updateTime(), null
                ));
            }
            previous = item;
        }
        return history.stream()
            .sorted(Comparator.comparing(
                ExternalRuleHistory::occurredAt,
                Comparator.nullsLast(Comparator.naturalOrder())
            ))
            .toList();
    }

    private boolean dateOverlaps(ExternalRuleVersion left, ExternalRuleVersion right) {
        LocalDate leftEnd = left.effectiveTo() == null ? LocalDate.MAX : left.effectiveTo();
        LocalDate rightEnd = right.effectiveTo() == null ? LocalDate.MAX : right.effectiveTo();
        return !leftEnd.isBefore(right.effectiveFrom()) && !rightEnd.isBefore(left.effectiveFrom());
    }

    private boolean sourceOverlaps(String left, String right) {
        return left.equals(right) || left.equals("*") || right.equals("*");
    }

    private boolean conditionsMayOverlap(List<ExternalRuleCondition> left, List<ExternalRuleCondition> right) {
        for (ExternalRuleCondition first : left) {
            for (ExternalRuleCondition second : right) {
                if (!first.field().equals(second.field())) continue;
                if (first.operator().equals("EQUALS") && second.operator().equals("EQUALS")
                    && !Objects.equals(first.values().getFirst(), second.values().getFirst())) return false;
                if (first.operator().equals("IN") && second.operator().equals("IN")
                    && first.values().stream().noneMatch(second.values()::contains)) return false;
            }
        }
        return true;
    }

    private boolean matches(List<ExternalRuleCondition> conditions, Map<String, Object> payload) {
        return conditions.stream().allMatch(condition -> matches(condition, payload));
    }

    private boolean matches(ExternalRuleCondition condition, Map<String, Object> payload) {
        Object value = payload.get(condition.field());
        return switch (condition.operator()) {
            case "EQUALS", "IN" -> value != null && condition.values().contains(value.toString());
            case "EXISTS" -> value != null;
            case "NOT_EXISTS" -> value == null;
            case "RANGE" -> {
                if (value == null || condition.values().size() != 2) yield false;
                BigDecimal decimal = new BigDecimal(value.toString());
                yield decimal.compareTo(new BigDecimal(condition.values().get(0))) >= 0
                    && decimal.compareTo(new BigDecimal(condition.values().get(1))) <= 0;
            }
            default -> throw new IllegalArgumentException("不支持的规则条件操作符");
        };
    }

    private String write(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("规则版本无法序列化", exception);
        }
    }

    private <T> T read(String value, TypeReference<T> type) {
        try {
            return objectMapper.readValue(value, type);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("规则版本无法读取", exception);
        }
    }

    private String ruleCode(long stableRuleId) {
        return "RULE-" + stableRuleId;
    }

    private long parseRuleId(String ruleCode) {
        if (ruleCode == null || !ruleCode.startsWith("RULE-")) {
            throw new IllegalStateException("规则稳定标识不合法");
        }
        return Long.parseLong(ruleCode.substring(5));
    }

    private static final String SELECT_COLUMNS = """
        SELECT id, tenant_code, rule_code, version_no, source_code, doc_type,
               effective_from, effective_until, priority, status,
               condition_json, entries_json, copy_from_version_id, created_by, modified_by, published_by,
               simulation_passed, simulation_debit, simulation_credit,
               create_time, publish_time
        FROM external_mapping_rule_version
        """;
}
