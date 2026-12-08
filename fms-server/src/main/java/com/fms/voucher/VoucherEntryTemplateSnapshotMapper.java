package com.fms.voucher;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fms.common.exception.BusinessException;
import com.fms.tenant.TenantTableRouteService.BusinessTableAccess;
import com.fms.tenant.TenantTableRouteService.VoucherBusinessAction;
import com.fms.tenant.TenantTableRouteService.VoucherBusinessScope;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.Objects;
import java.util.function.Supplier;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import org.springframework.http.HttpStatus;

/** 手工凭证实际选用的 ENTRY 来源，保留每次真实应用的不可变正文。 */
@Mapper
interface VoucherEntryTemplateSnapshotMapper {
    BusinessTableAccess VOUCHER_READ = BusinessTableAccess.select("voucher");
    BusinessTableAccess LINK_READ = BusinessTableAccess.select("business_voucher_link");
    BusinessTableAccess SNAPSHOT_READ = BusinessTableAccess.select("voucher_generation_snapshot");
    BusinessTableAccess SNAPSHOT_INSERT = BusinessTableAccess.insert("voucher_generation_snapshot");
    BusinessTableAccess SNAPSHOT_UPDATE = BusinessTableAccess.update("voucher_generation_snapshot");

    ObjectMapper JSON = new ObjectMapper(JsonFactory.builder()
        .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build())
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    record Application(long templateId, long templateVersionNo, long historyId, String templateName,
        LocalDateTime appliedAt, String versionBodyJson, Long templateCreatorUserId) {
        Application(long templateId, long templateVersionNo, long historyId, String templateName,
            LocalDateTime appliedAt, String versionBodyJson) {
            this(templateId, templateVersionNo, historyId, templateName, appliedAt, versionBodyJson, null);
        }
    }

    default boolean recordApplication(VoucherBusinessScope scope, long voucherId, Application application) {
        scope.requireDraftEntryTemplateSnapshot(voucherId);
        ObjectNode entry = encodeApplication(application);
        Long ownerId = scope.targetCreatorUserId();
        Long draft = withSql(scope, () -> lockManualDraft(scope, voucherId, ownerId), VOUCHER_READ, LINK_READ);
        if (!Long.valueOf(voucherId).equals(draft)) throw conflict("凭证不具备手工模板来源保存条件");

        SnapshotRow stored = withSql(scope, () -> selectForUpdate(scope, voucherId), SNAPSHOT_READ);
        ObjectNode snapshot;
        if (stored == null) {
            snapshot = JSON.createObjectNode();
            snapshot.putArray("applications");
        } else {
            snapshot = requireKnownEntrySnapshot(stored);
            JsonNode applications = snapshot.path("applications");
            JsonNode latest = applications.get(applications.size() - 1);
            if (latest.path("templateId").equals(entry.path("templateId"))
                && latest.path("templateVersionNo").equals(entry.path("templateVersionNo"))) {
                if (!latest.path("historyId").equals(entry.path("historyId"))
                    || !latest.path("templateName").equals(entry.path("templateName"))
                    || !latest.path("versionBody").equals(entry.path("versionBody"))) {
                    throw conflict("凭证模板来源与原版本不一致，请重新选择");
                }
                return false;
            }
        }
        ((ArrayNode) snapshot.path("applications")).add(entry);
        String generatedAt = application.appliedAt().toString();
        String body = snapshot.toString();
        int affected = stored == null
            ? withSql(scope, () -> insertEntry(scope, voucherId, application, generatedAt, body), SNAPSHOT_INSERT)
            : withSql(scope, () -> replaceEntry(scope, voucherId, stored.id, application, generatedAt, body), SNAPSHOT_UPDATE);
        if (affected != 1) throw conflict("凭证模板来源已变化，请重新选择");

        SnapshotRow written = withSql(scope, () -> selectForUpdate(scope, voucherId), SNAPSHOT_READ);
        if (written == null || (stored != null && !stored.id.equals(written.id))
            || !snapshot.equals(requireKnownEntrySnapshot(written))) {
            throw new IllegalStateException("凭证模板来源读回不一致");
        }
        scope.requireDraftEntryTemplateSnapshot(voucherId);
        return true;
    }

    private static ObjectNode encodeApplication(Application application) {
        if (application == null || application.templateId() <= 0 || application.templateVersionNo() <= 0
            || application.historyId() <= 0 || application.templateName() == null || application.templateName().isBlank()
            || application.appliedAt() == null || application.versionBodyJson() == null) {
            throw new IllegalArgumentException("实际模板应用缺少确切版本和正文");
        }
        ObjectNode entry = JSON.createObjectNode();
        entry.put("templateId", Long.toString(application.templateId()));
        entry.put("templateVersionNo", Long.toString(application.templateVersionNo()));
        entry.put("historyId", Long.toString(application.historyId()));
        if (application.templateCreatorUserId() != null) {
            entry.put("templateCreatorUserId", application.templateCreatorUserId().toString());
        }
        entry.put("templateName", application.templateName());
        entry.put("appliedAt", application.appliedAt().toString());
        entry.set("versionBody", readJson(application.versionBodyJson()));
        requireApplication(entry);
        return entry;
    }

    private static ObjectNode requireKnownEntrySnapshot(SnapshotRow stored) {
        if (!"ENTRY".equals(stored.sourceKind) || !Integer.valueOf(1).equals(stored.withoutBusinessSource)) {
            throw conflict("凭证已有业务模板来源，不能应用手工模板");
        }
        return requireKnownEntrySnapshot(stored, readJson(stored.body));
    }

    static ObjectNode knownHistoryForRead(SnapshotRow stored) {
        if (stored.body == null) return null;
        JsonNode body = readJson(stored.body);
        return body.has("applications") ? requireKnownEntrySnapshot(stored, body) : null;
    }

    private static ObjectNode requireKnownEntrySnapshot(SnapshotRow stored, JsonNode body) {
        JsonNode applications = body.path("applications");
        if (stored.id == null || stored.id <= 0 || !body.isObject() || !applications.isArray() || applications.isEmpty()) {
            throw conflict("原凭证模板来源尚未核实，不能覆盖");
        }
        for (JsonNode application : applications) requireApplication(application);
        JsonNode latest = applications.get(applications.size() - 1);
        if (!positiveId(latest.path("templateId")).equals(stored.templateId)
            || !Objects.equals(latest.path("templateName").textValue(), stored.templateName)
            || !Objects.equals(latest.path("appliedAt").textValue(), stored.generatedAt)) {
            throw conflict("原凭证模板来源尚未核实，不能覆盖");
        }
        return (ObjectNode) body;
    }

    private static void requireApplication(JsonNode entry) {
        JsonNode version = entry.path("versionBody");
        JsonNode template = version.path("template");
        JsonNode sourcePreset = version.path("sourcePreset");
        JsonNode name = entry.path("templateName");
        positiveId(entry.path("templateId"));
        positiveId(entry.path("templateVersionNo"));
        positiveId(entry.path("historyId"));
        if (entry.has("templateCreatorUserId")) positiveId(entry.path("templateCreatorUserId"));
        if (!entry.isObject() || !version.isObject() || !template.isObject()
            || (!sourcePreset.isObject() && !sourcePreset.isNull())
            || !template.path("entries").isArray() || template.path("entries").isEmpty()
            || !entry.path("templateId").equals(template.path("templateId"))
            || !entry.path("templateVersionNo").equals(version.path("templateVersionNo"))
            || !name.isTextual() || name.textValue().isBlank() || !name.equals(template.path("templateName"))) {
            throw conflict("凭证模板来源正文无法核实");
        }
        String appliedAt = entry.path("appliedAt").textValue();
        try {
            if (appliedAt == null || !LocalDateTime.parse(appliedAt).toString().equals(appliedAt)) {
                throw conflict("凭证模板应用时间无法核实");
            }
        } catch (DateTimeParseException invalid) {
            throw conflict("凭证模板应用时间无法核实");
        }
    }

    private static Long positiveId(JsonNode node) {
        String text = node.textValue();
        if (text == null || !text.matches("[1-9][0-9]{0,18}")) throw conflict("凭证模板版本关联身份无法核实");
        try {
            return Long.valueOf(text);
        } catch (NumberFormatException invalid) {
            throw conflict("凭证模板版本关联身份无法核实");
        }
    }

    private static JsonNode readJson(String text) {
        if (text == null) throw conflict("凭证模板来源正文无法核实");
        try {
            JsonNode value = JSON.readTree(text);
            if (value == null) throw conflict("凭证模板来源正文无法核实");
            return value;
        } catch (JsonProcessingException invalid) {
            throw conflict("凭证模板来源正文无法核实");
        }
    }

    private static BusinessException conflict(String message) {
        return new BusinessException(2407, message, HttpStatus.CONFLICT);
    }

    default String sourceKind(VoucherBusinessScope scope, long voucherId) {
        if (!scope.matchesOwnerScope(null, scope, VoucherBusinessAction.BUSINESS_TEMPLATE_VIEW)) {
            throw new IllegalStateException("凭证快照来源读取范围不符");
        }
        return withSql(scope, () -> selectSourceKind(scope, voucherId), SNAPSHOT_READ);
    }

    default SnapshotRow entrySnapshot(VoucherBusinessScope scope, long voucherId) {
        if (!scope.matchesOwnerScope(null, scope, VoucherBusinessAction.VOUCHER_VIEW)) {
            throw new IllegalStateException("手工凭证快照读取范围不符");
        }
        return withSql(scope, () -> selectSnapshot(scope, voucherId, false), SNAPSHOT_READ);
    }

    enum SourceEvidence { NONE, ENTRY_TEMPLATE, BUSINESS_GENERATION, UNKNOWN }

    /** 对恢复或永久删除只返回来源类别，绝不返回来源正文。 */
    default SourceEvidence dispositionSource(VoucherBusinessScope scope, long voucherId) {
        scope.requireDispositionSnapshotTarget(voucherId);
        SnapshotRow stored = withSql(scope, () -> selectForUpdate(scope, voucherId), SNAPSHOT_READ);
        if (stored == null) return SourceEvidence.NONE;
        if (stored.id == null || stored.id <= 0) return SourceEvidence.UNKNOWN;
        if ("MAPPING".equals(stored.sourceKind)) return SourceEvidence.BUSINESS_GENERATION;
        if (!"ENTRY".equals(stored.sourceKind) || !Integer.valueOf(1).equals(stored.withoutBusinessSource)) {
            return SourceEvidence.UNKNOWN;
        }
        try {
            return knownHistoryForRead(stored) == null ? SourceEvidence.UNKNOWN : SourceEvidence.ENTRY_TEMPLATE;
        } catch (BusinessException malformedHistory) {
            return SourceEvidence.UNKNOWN;
        }
    }

    private static <T> T withSql(VoucherBusinessScope scope, Supplier<T> query, BusinessTableAccess... accesses) {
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

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="voucherAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher')"/>
        <bind name="linkAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('business_voucher_link')"/>
        SELECT v.voucher_id
        FROM `${scope.getTable(voucherAccess)}` v
        WHERE v.voucher_id=#{voucherId} AND v.creator_user_id &lt;=> #{ownerId,jdbcType=BIGINT}
          AND BINARY v.status=BINARY '草稿' AND v.ever_posted=0 AND v.sequence_no IS NULL
          AND COALESCE(v.formal_no,'')='' AND COALESCE(v.posted_at,'')='' AND COALESCE(v.posted_by,'')=''
          AND NOT EXISTS (SELECT 1 FROM `${scope.getTable(linkAccess)}` link WHERE link.voucher_id=v.voucher_id)
        FOR UPDATE
        </script>
        """)
    Long lockManualDraft(@Param("scope") VoucherBusinessScope scope, @Param("voucherId") long voucherId,
        @Param("ownerId") Long ownerId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="snapshotAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher_generation_snapshot')"/>
        SELECT template_source_kind FROM `${scope.getTable(snapshotAccess)}` WHERE voucher_id=#{voucherId}
        </script>
        """)
    String selectSourceKind(@Param("scope") VoucherBusinessScope scope, @Param("voucherId") long voucherId);

    default SnapshotRow selectForUpdate(VoucherBusinessScope scope, long voucherId) {
        return selectSnapshot(scope, voucherId, true);
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="snapshotAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher_generation_snapshot')"/>
        SELECT id, template_source_kind AS sourceKind, template_id AS templateId, template_name AS templateName,
          template_snapshot AS body, generated_at AS generatedAt,
          (business_type IS NULL AND business_id IS NULL AND business_snapshot IS NULL
           AND generation_result_json IS NULL) AS withoutBusinessSource
        FROM `${scope.getTable(snapshotAccess)}` WHERE voucher_id=#{voucherId}
        <choose>
          <when test="lockRow">FOR UPDATE</when>
          <otherwise>AND BINARY template_source_kind=BINARY 'ENTRY'</otherwise>
        </choose>
        </script>
        """)
    SnapshotRow selectSnapshot(@Param("scope") VoucherBusinessScope scope, @Param("voucherId") long voucherId,
        @Param("lockRow") boolean lockRow);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="snapshotAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('voucher_generation_snapshot')"/>
        INSERT INTO `${scope.getTable(snapshotAccess)}`
          (voucher_id, template_source_kind, template_id, template_name, template_snapshot, generated_at)
        VALUES (#{voucherId}, 'ENTRY', #{application.templateId}, #{application.templateName}, CAST(#{body} AS JSON), #{at})
        </script>
        """)
    int insertEntry(@Param("scope") VoucherBusinessScope scope, @Param("voucherId") long voucherId,
        @Param("application") Application application, @Param("at") String at, @Param("body") String body);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Update("""
        <script>
        <bind name="snapshotAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@update('voucher_generation_snapshot')"/>
        UPDATE `${scope.getTable(snapshotAccess)}`
        SET template_id=#{application.templateId}, template_name=#{application.templateName},
          template_snapshot=CAST(#{body} AS JSON), generated_at=#{at}
        WHERE id=#{snapshotId} AND voucher_id=#{voucherId} AND BINARY template_source_kind=BINARY 'ENTRY'
          AND business_type IS NULL AND business_id IS NULL AND business_snapshot IS NULL
          AND generation_result_json IS NULL
        </script>
        """)
    int replaceEntry(@Param("scope") VoucherBusinessScope scope, @Param("voucherId") long voucherId,
        @Param("snapshotId") long snapshotId, @Param("application") Application application,
        @Param("at") String at, @Param("body") String body);

    final class SnapshotRow {
        public Long id;
        public String sourceKind;
        public Long templateId;
        public String templateName;
        public String body;
        public String generatedAt;
        public Integer withoutBusinessSource;
    }
}
