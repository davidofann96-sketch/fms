package com.fms.voucher;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.tenant.TenantTableRouteService.BusinessTableAccess;
import com.fms.tenant.TenantTableRouteService.VoucherBusinessAction;
import com.fms.tenant.TenantTableRouteService.VoucherBusinessScope;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
interface VoucherEntryTemplateVersionMapper {
    int TEMPLATE_LIST_BATCH_SIZE = 200;
    BusinessTableAccess TEMPLATE_READ = BusinessTableAccess.select("voucher_entry_template");
    BusinessTableAccess VERSION_READ = BusinessTableAccess.select("voucher_template_change_log");
    BusinessTableAccess VERSION_INSERT = BusinessTableAccess.insert("voucher_template_change_log");

    String CREATE = "ENTRY_VERSION_CREATE";
    String UPDATE = "ENTRY_VERSION_UPDATE";
    ObjectMapper VERSION_JSON = new ObjectMapper(JsonFactory.builder()
        .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build())
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    default long appendInitial(VoucherBusinessScope scope, long templateId, String afterContent,
        long actorId, String username, String occurredAt) {
        int year = readJson(afterContent).path("template").path("year").intValue();
        return appendUpdate(scope, year, templateId, 0, afterContent, actorId, username, occurredAt);
    }

    default long appendUpdate(VoucherBusinessScope scope, int year, long templateId, long expectedVersionNo,
        String afterContent, long actorId, String username, String occurredAt) {
        if (expectedVersionNo < 0 || actorId <= 0) throw new IllegalArgumentException("凭证模板版本关联身份无效");
        var previous = lockLatestVersionForUpdate(scope, year, templateId);
        long actualVersion = previous.map(version -> version.versionNo).orElse(0L);
        if (actualVersion != expectedVersionNo || actualVersion == Long.MAX_VALUE) {
            throw new HistoryConflict("凭证模板版本已变化，无法保存");
        }
        if (bodyVersion(readJson(afterContent), templateId, year) != actualVersion + 1) {
            throw new HistoryConflict("本次凭证模板正文版本无效");
        }
        var row = new VersionRow();
        row.templateId = templateId;
        row.templateYear = year;
        row.operationType = previous.isEmpty() ? CREATE : UPDATE;
        row.beforeContent = previous.map(version -> version.afterContent).orElse(null);
        row.afterContent = afterContent;
        int affected = withSql(scope, VoucherBusinessAction.ENTRY_TEMPLATE_MANAGE,
            () -> insertVersion(scope, row, actorId, username, occurredAt), TEMPLATE_READ, VERSION_INSERT);
        if (affected != 1 || row.id == null || row.id <= 0) {
            throw new IllegalStateException("凭证模板版本写入或主键回填失败");
        }
        return row.id;
    }

    default List<VersionRow> findLatestVersions(VoucherBusinessScope scope, int year, List<Long> templateIds) {
        var latest = new LinkedHashMap<Long, VersionRow>();
        for (int start = 0; start < templateIds.size(); start += TEMPLATE_LIST_BATCH_SIZE) {
            var batch = templateIds.subList(start, Math.min(templateIds.size(), start + TEMPLATE_LIST_BATCH_SIZE));
            for (var row : history(scope, year, batch, false)) latest.put(row.templateId, row);
        }
        return List.copyOf(latest.values());
    }

    default Optional<VersionRow> findLatestVersion(VoucherBusinessScope scope, int year, long templateId) {
        return latest(history(scope, year, List.of(templateId), false));
    }

    default Optional<VersionRow> findExactVersion(VoucherBusinessScope scope, int year, long templateId, long versionNo) {
        if (versionNo <= 0) throw new IllegalArgumentException("凭证模板指定版本无效");
        return history(scope, year, List.of(templateId), false).stream().filter(row -> row.versionNo == versionNo).findFirst();
    }

    default Optional<VersionRow> lockLatestVersionForUpdate(VoucherBusinessScope scope, int year, long templateId) {
        return latest(history(scope, year, List.of(templateId), true));
    }

    private static Optional<VersionRow> latest(List<VersionRow> versions) {
        return versions.isEmpty() ? Optional.empty() : Optional.of(versions.getLast());
    }

    private List<VersionRow> history(VoucherBusinessScope scope, int year, List<Long> templateIds, boolean lock) {
        if (year <= 0 || templateIds.isEmpty() || templateIds.stream().anyMatch(id -> id == null || id <= 0)) {
            throw new IllegalArgumentException("凭证模板身份无效");
        }
        Set<Long> requestedIds = Set.copyOf(templateIds);
        var action = lock ? VoucherBusinessAction.ENTRY_TEMPLATE_MANAGE : VoucherBusinessAction.ENTRY_TEMPLATE_READ;
        var rows = withSql(scope, action, () -> selectVersionRows(scope, year, templateIds, lock), TEMPLATE_READ, VERSION_READ);
        if (lock && rows.isEmpty()) throw new HistoryConflict("凭证模板主档不存在或已归档");
        if (rows.stream().anyMatch(row -> row == null || row.templateId == null || !requestedIds.contains(row.templateId))) {
            throw new HistoryConflict("凭证模板历史超出本次模板范围");
        }
        return verifyHistory(rows, year);
    }

    private static List<VersionRow> verifyHistory(List<VersionRow> rows, int year) {
        var versions = new ArrayList<VersionRow>();
        long currentTemplate = 0;
        VersionRow previous = null;
        JsonNode previousBody = null;
        for (var row : rows) {
            if (row.templateId == null || row.templateId < currentTemplate || row.templateId <= 0) {
                throw new HistoryConflict("凭证模板历史主档身份无效");
            }
            if (currentTemplate != row.templateId) {
                currentTemplate = row.templateId;
                previous = null;
                previousBody = null;
            }
            // LEFT JOIN保留无正文版本的真实主档。
            if (row.id == null) continue;
            JsonNode body = readJson(row.afterContent);
            row.versionNo = bodyVersion(body, currentTemplate, year);
            if (previous == null) {
                if (row.id <= 0 || row.versionNo != 1 || !CREATE.equals(row.operationType) || row.beforeContent != null) {
                    throw new HistoryConflict("凭证模板初版历史不完整");
                }
            } else if (row.id <= previous.id || previous.versionNo == Long.MAX_VALUE
                || row.versionNo != previous.versionNo + 1 || !UPDATE.equals(row.operationType)
                || !previousBody.equals(readJson(row.beforeContent))) {
                throw new HistoryConflict("凭证模板历史版本链不连续");
            }
            versions.add(row);
            previous = row;
            previousBody = body;
        }
        return List.copyOf(versions);
    }

    private static JsonNode readJson(String content) {
        if (content == null) throw new HistoryConflict("凭证模板历史缺少正文");
        try {
            var result = VERSION_JSON.readTree(content);
            if (result == null || !result.isObject()) throw new HistoryConflict("凭证模板历史正文无效");
            return result;
        } catch (JsonProcessingException invalid) {
            throw new HistoryConflict("凭证模板历史正文不可解析", invalid);
        }
    }

    private static long bodyVersion(JsonNode body, long templateId, int year) {
        var template = body.path("template");
        var storedYear = template.path("year");
        var source = body.path("sourcePreset");
        var number = body.path("templateVersionNo").textValue();
        if (!template.isObject() || !Long.toString(templateId).equals(template.path("templateId").textValue())
            || !storedYear.canConvertToInt() || !storedYear.isIntegralNumber() || storedYear.intValue() != year
            || !template.path("versionCode").isTextual() || !template.path("templateName").isTextual()
            || !template.path("entries").isArray() || template.path("entries").isEmpty()
            || !(source.isNull() || source.isObject()) || number == null || !number.matches("[1-9][0-9]{0,18}")) {
            throw new HistoryConflict("凭证模板历史正文身份或版号无效");
        }
        try {
            return Long.parseLong(number);
        } catch (NumberFormatException invalid) {
            throw new HistoryConflict("凭证模板历史版号超出范围", invalid);
        }
    }

    @Insert("""
        <script>
        <bind name="templateAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher_entry_template')"/>
        <bind name="versionAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('voucher_template_change_log')"/>
        INSERT INTO `${scope.getTable(versionAccess)}`
            (template_source_kind, template_id, operation_type, before_content, after_content,
             operator_user_id, operator_username, occurred_at)
        SELECT 'ENTRY', t.template_id, #{row.operationType}, CAST(#{row.beforeContent,jdbcType=VARCHAR} AS JSON),
            CAST(#{row.afterContent,jdbcType=VARCHAR} AS JSON),
            #{actorId}, #{username}, #{occurredAt}
        FROM `${scope.getTable(templateAccess)}` t
        WHERE t.template_id = #{row.templateId} AND t.year = #{row.templateYear} AND t.archived = 0
        </script>
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE, useGeneratedKeys = true,
        keyProperty = "row.id", keyColumn = "id")
    int insertVersion(@Param("scope") VoucherBusinessScope scope, @Param("row") VersionRow row,
        @Param("actorId") long actorId, @Param("username") String username, @Param("occurredAt") String occurredAt);

    @Select("""
        <script>
        <bind name="templateAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher_entry_template')"/>
        <bind name="versionAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher_template_change_log')"/>
        SELECT t.template_id AS templateId, v.id, v.operation_type AS operationType,
            v.before_content AS beforeContent, v.after_content AS afterContent, v.occurred_at AS occurredAt
        FROM `${scope.getTable(templateAccess)}` t
        LEFT JOIN `${scope.getTable(versionAccess)}` v ON v.template_source_kind = 'ENTRY'
            AND CAST(v.template_source_kind AS BINARY) = BINARY 'ENTRY' AND v.template_id = t.template_id
            AND LEFT(UPPER(v.operation_type), 14) = 'ENTRY_VERSION_'
        WHERE t.year = #{year}
        AND t.template_id IN
        <foreach collection="templateIds" item="templateId" open="(" separator="," close=")">#{templateId}</foreach>
        <if test="lock">AND t.archived = 0</if>
        ORDER BY t.template_id, v.id
        <if test="lock">FOR UPDATE</if>
        </script>
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    List<VersionRow> selectVersionRows(@Param("scope") VoucherBusinessScope scope, @Param("year") int year,
        @Param("templateIds") List<Long> templateIds, @Param("lock") boolean lock);

    private static <T> T withSql(VoucherBusinessScope scope, VoucherBusinessAction action, Supplier<T> query,
        BusinessTableAccess... accesses) {
        if (scope == null || !scope.matchesOwnerScope(null, scope, action)) {
            throw new IllegalArgumentException("凭证模板版本作用域无效");
        }
        scope.beforeSql();
        boolean claimed = false;
        Throwable failure = null;
        try {
            VoucherBusinessScope.requireForSql(scope, accesses);
            claimed = true;
            return query.get();
        } catch (RuntimeException | Error thrown) {
            failure = thrown;
            throw thrown;
        } finally {
            try {
                if (claimed) scope.afterSql();
                else scope.close();
            } catch (RuntimeException | Error cleanupFailure) {
                if (failure == null) throw cleanupFailure;
                failure.addSuppressed(cleanupFailure);
            }
        }
    }

    final class VersionRow {
        public Long templateId;
        public int templateYear;
        public Long id;
        public long versionNo;
        public String operationType;
        public String beforeContent;
        public String afterContent;
        public java.time.LocalDateTime occurredAt;
    }

    final class HistoryConflict extends IllegalStateException {
        HistoryConflict(String message) { super(message); }
        HistoryConflict(String message, Throwable cause) { super(message, cause); }
    }
}
