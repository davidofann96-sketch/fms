package com.fms.voucher;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.auth.PlatformIdentityAuthorizationReader;
import com.fms.auth.PlatformIdentityAuthorizationReader.PlatformManagementActor;
import com.fms.common.exception.BusinessException;
import com.fms.voucher.VoucherSummaryLibraryMapper.Main;
import com.fms.voucher.VoucherSummaryLibraryMapper.Version;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import javax.sql.DataSource;
import org.apache.ibatis.session.ExecutorType;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.datasource.ConnectionHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
public class VoucherSummaryLibraryService {
    private static final ObjectMapper JSON = new ObjectMapper()
        .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY, DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final String RECORD_TYPE = VoucherSummaryLibraryMapper.TYPE;
    private static final String PUBLISH_ACTION = "发布平台摘要库";
    private static final String AVAILABILITY_ACTION = "修改平台摘要库启停";
    private final PlatformIdentityAuthorizationReader identities;
    private final SqlSessionTemplate sessions;
    private final DataSource primary;

    public VoucherSummaryLibraryService(PlatformIdentityAuthorizationReader identities, SqlSessionTemplate sessions,
                                        DataSource primary) {
        this.identities = identities;
        this.sessions = sessions;
        this.primary = primary;
    }

    public record Item(String category, String summaryText) {}
    public record Definition(List<Item> items) {}
    public record Preset(String presetId, String templateCode, String sourceVersionNo, String sourceRevision,
                         String versionCode, Definition definition) {}
    public record Detail(String presetId, String templateCode, String currentVersionNo, String revision,
                         boolean enabled, String sourceVersionNo, String versionRevision,
                         String versionCode, Definition definition) {}
    public record Publication(String presetId, String sourceVersionNo, String revision) {}
    public record Availability(String revision, boolean enabled) {}

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Detail get(String code, String sourceVersionNo) {
        var mapper = mapper();
        identities.requireCurrentVoucherPresetActor();
        byte[] encodedCode = codeBytes(code);
        Long requested = sourceVersionNo == null ? null : positiveId(sourceVersionNo, "sourceVersionNo");
        Main main = requireExisting(mapper.readByCode(encodedCode));
        Long current = currentVersion(main.pointer());
        Long selected = requested == null ? current : requested;
        String currentText = current == null ? null : current.toString();
        if (selected == null) {
            return new Detail(main.id().toString(), code, currentText, main.revision().toString(),
                main.enabled() == 1, null, null, null, null);
        }
        Version version = mapper.version(main.id(), main.code(), selected);
        if (version == null && !Objects.equals(selected, current)) throw missing();
        Definition definition = storedDefinition(main.id(), code, main.revision(), selected, version);
        return new Detail(main.id().toString(), code, currentText, main.revision().toString(),
            main.enabled() == 1, selected.toString(), version.revision().toString(), version.versionCode(), definition);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Publication publish(String code, byte[] body) {
        var mapper = mapper();
        var actor = identities.requireCurrentVoucherPresetActor();
        byte[] encodedCode = codeBytes(code);
        JsonNode request = readRequest(body, Set.of("requestKey", "expectedRevision", "versionCode", "definition"));
        String key = request.get("requestKey").textValue();
        if (!validRequestKey(key)) throw new IllegalArgumentException("平台摘要库发布请求键无效");
        JsonNode observed = request.get("expectedRevision");
        Long expected = observed.isNull() ? null : positiveId(observed.textValue(), "expectedRevision");
        String versionCode = request.get("versionCode").textValue();
        if (!validVersionCode(versionCode)) throw new IllegalArgumentException("平台摘要库版本标记无效");
        Definition definition = readDefinition(request.get("definition"));
        String digest = publishDigest(code, expected, versionCode, definition);

        Main main = mapper.lockByCode(encodedCode);
        boolean created = false;
        if (main == null) {
            if (expected != null) throw stale();
            long id = allocateId(mapper);
            mapper.createOrLockMain(id, encodedCode);
            main = mapper.lockByCode(encodedCode);
            if (main == null) throw unavailable();
            created = Objects.equals(main.id(), id);
        }
        validateMain(main);
        Publication replay = replay(mapper, main, actor.userId().toString(), key, digest);
        if (replay != null) return replay;
        if (!created && !Objects.equals(main.revision(), expected)) throw stale();

        Long previousVersion = created ? null : currentVersion(main.pointer());
        if (previousVersion != null) {
            Version previous = mapper.version(main.id(), main.code(), previousVersion);
            Definition previousDefinition = storedDefinition(main.id(), code, main.revision(), previousVersion, previous);
            if (versionCode.equals(previous.versionCode()) && definition.equals(previousDefinition)) {
                throw conflict("正文及版本标记无变化，未发布新版本");
            }
        }
        long nextVersion = previousVersion == null ? 1 : increment(previousVersion);
        long revision = created ? 1 : increment(main.revision());
        var result = new Publication(main.id().toString(), Long.toString(nextVersion), Long.toString(revision));
        var content = JSON.createObjectNode();
        content.set("definition", JSON.valueToTree(definition));
        content.putObject("publication").put("actorId", actor.userId().toString())
            .put("requestKey", key).put("requestSha256", digest).set("result", JSON.valueToTree(result));
        if (mapper.append(main.id(), main.code(), nextVersion, versionCode, revision, content.toString()) != 1
            || !created && mapper.pointToVersion(main.id(), main.revision(), revision, result.sourceVersionNo()) != 1) {
            throw unavailable();
        }
        boolean enabled = main.enabled() == 1;
        audit(mapper, actor, main, PUBLISH_ACTION,
            created ? "{}" : auditState(main, previousVersion, main.revision(), enabled),
            auditState(main, nextVersion, revision, enabled));
        return result;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Availability setAvailability(String code, byte[] body) {
        var mapper = mapper();
        var actor = identities.requireCurrentVoucherPresetActor();
        JsonNode request = readRequest(body, Set.of("expectedRevision", "enabled"));
        long expected = positiveId(request.get("expectedRevision").textValue(), "expectedRevision");
        if (!request.get("enabled").isBoolean()) throw new IllegalArgumentException("须提交平台摘要库启用状态");
        boolean enabled = request.get("enabled").booleanValue();
        Main main = requireExisting(mapper.lockByCode(codeBytes(code)));
        if (main.revision() != expected) throw stale();
        Long current = currentVersion(main.pointer());
        if (enabled) {
            if (current == null) throw conflict("平台摘要库尚无正式发布版本");
            storedDefinition(main.id(), code, main.revision(), current, mapper.version(main.id(), main.code(), current));
        }
        if (enabled == (main.enabled() == 1)) return new Availability(main.revision().toString(), enabled);
        long revision = increment(expected);
        if (mapper.setEnabled(main.id(), expected, revision, enabled) != 1) throw unavailable();
        audit(mapper, actor, main, AVAILABILITY_ACTION, auditState(main, current, expected, !enabled),
            auditState(main, current, revision, enabled));
        return new Availability(Long.toString(revision), enabled);
    }

    /** 调用方已核可信初始化上下文，本方法只读已发布且可采用的现行版。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public List<Preset> getAdoptable() {
        List<Preset> presets = new ArrayList<>();
        for (var row : mapper().selectable()) {
            var main = new Main(row.id(), row.code(), row.revision(), 1, row.pointer());
            validateMain(main);
            Long number = currentVersion(main.pointer());
            if (number == null) continue;
            Version version = new Version(row.versionNo(), row.versionRevision(), row.versionCode(), row.content());
            presets.add(preset(main, number, version));
        }
        return List.copyOf(presets);
    }

    /** 企业创建受理在原主事务内按方案编码冻结当前可采用的真实摘要版本。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public Preset currentForAdoption(String templateCode) {
        var mapper = mapper();
        Main main = mapper.readByCode(codeBytes(templateCode));
        if (main == null) throw invalidSelection();
        validateMain(main);
        Long number = currentVersion(main.pointer());
        if (main.enabled() != 1 || number == null) throw invalidSelection();
        return preset(main, number, mapper.version(main.id(), main.code(), number));
    }

    /** 在调用方已有的企业主事务内锁定来源，锁随原事务提交或回滚。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public Preset lockForAdoption(long presetId, long sourceVersionNo, long sourceRevision) {
        if (TransactionSynchronizationManager.isCurrentTransactionReadOnly()) throw unavailable();
        if (presetId <= 0 || sourceVersionNo <= 0 || sourceRevision <= 0) {
            throw new IllegalArgumentException("采用须指定正整数模板、版本和来源修订");
        }
        var mapper = mapper();
        Main main = mapper.lockForAdoption(presetId);
        if (main == null) throw invalidSelection();
        validateMain(main);
        if (main.enabled() != 1 || main.revision() != sourceRevision
            || !Objects.equals(currentVersion(main.pointer()), sourceVersionNo)) throw invalidSelection();
        return preset(main, sourceVersionNo, mapper.version(main.id(), main.code(), sourceVersionNo));
    }

    private static Preset preset(Main main, long number, Version version) {
        String code = decodeCode(main.code());
        Definition definition = storedDefinition(main.id(), code, main.revision(), number, version);
        return new Preset(main.id().toString(), code, Long.toString(number), main.revision().toString(),
            version.versionCode(), definition);
    }

    private static Publication replay(VoucherSummaryLibraryMapper mapper, Main main, String actorId, String key, String digest) {
        List<Version> matches = mapper.published(main.id(), main.code(), actorId, key);
        if (matches.isEmpty()) return null;
        if (matches.size() != 1) throw unavailable();
        Version original = matches.getFirst();
        if (original.versionNo() == null) throw unavailable();
        storedDefinition(main.id(), decodeCode(main.code()), main.revision(), original.versionNo(), original);
        JsonNode receipt = storedObject(original.content()).path("publication");
        if (!actorId.equals(receipt.path("actorId").textValue()) || !key.equals(receipt.path("requestKey").textValue())) {
            throw unavailable();
        }
        if (!digest.equals(receipt.path("requestSha256").textValue())) throw conflict("该发布请求标识已用于不同输入");
        return publication(main.id(), original);
    }

    private static Publication publication(long id, Version version) {
        return new Publication(Long.toString(id), version.versionNo().toString(), version.revision().toString());
    }

    private static String publishDigest(String code, Long expected, String versionCode, Definition definition) {
        var canonical = JSON.createObjectNode().put("recordType", RECORD_TYPE).put("action", "PUBLISH").put("templateCode", code);
        if (expected == null) canonical.putNull("expectedRevision");
        else canonical.put("expectedRevision", expected.toString());
        canonical.put("versionCode", versionCode).set("definition", JSON.valueToTree(definition));
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(JSON.writeValueAsBytes(canonical)));
        } catch (NoSuchAlgorithmException | JsonProcessingException failure) {
            throw new IllegalStateException("无法核对平台摘要库发布输入", failure);
        }
    }

    private static Definition storedDefinition(long id, String code, long mainRevision, long number, Version version) {
        if (number <= 0 || version == null || version.versionNo() == null || version.versionNo() != number
            || version.revision() == null || version.revision() < number || version.revision() > mainRevision
            || !validVersionCode(version.versionCode())) throw unavailable();
        JsonNode content = storedObject(version.content());
        JsonNode receipt = content.path("publication");
        try {
            positiveId(receipt.path("actorId").textValue(), "actorId");
            Definition definition = readDefinition(content.get("definition"));
            Long previousRevision = version.revision() == 1 ? null : version.revision() - 1;
            if (!validRequestKey(receipt.path("requestKey").textValue())
                || !publishDigest(code, previousRevision, version.versionCode(), definition)
                    .equals(receipt.path("requestSha256").textValue())
                || !JSON.valueToTree(publication(id, version)).equals(receipt.get("result"))) throw unavailable();
            return definition;
        } catch (IllegalArgumentException invalid) {
            throw unavailable();
        }
    }

    private static Definition readDefinition(JsonNode value) {
        requireFields(value, Set.of("items"));
        JsonNode items = value.get("items");
        if (!items.isArray() || items.isEmpty()) throw new IllegalArgumentException("平台摘要库须包含摘要条目");
        List<Item> definition = new ArrayList<>();
        for (JsonNode item : items) {
            requireFields(item, item.has("category") ? Set.of("category", "summaryText") : Set.of("summaryText"));
            JsonNode categoryNode = item.path("category");
            String category = categoryNode.textValue();
            if (!categoryNode.isMissingNode() && !categoryNode.isNull()
                && (category == null || !StandardCharsets.UTF_8.newEncoder().canEncode(category))) {
                throw new IllegalArgumentException("摘要分类须为有效文本");
            }
            String text = item.path("summaryText").textValue();
            if (text == null || text.isBlank() || text.codePointCount(0, text.length()) > 200
                || !StandardCharsets.UTF_8.newEncoder().canEncode(text)) {
                throw new IllegalArgumentException("摘要须为非空文本且不得超过200字");
            }
            definition.add(new Item(category, text));
        }
        return new Definition(List.copyOf(definition));
    }

    private static Main requireExisting(Main main) {
        if (main == null) throw missing();
        validateMain(main);
        return main;
    }

    private static void validateMain(Main main) {
        if (main.id() == null || main.id() <= 0 || main.revision() == null || main.revision() <= 0
            || main.enabled() == null || main.enabled() != 0 && main.enabled() != 1) throw unavailable();
        decodeCode(main.code());
    }

    private static Long currentVersion(String content) {
        JsonNode pointer = storedObject(content).path("currentVersionNo");
        if (pointer.isNull()) return null;
        try {
            return positiveId(pointer.textValue(), "currentVersionNo");
        } catch (IllegalArgumentException invalid) {
            throw unavailable();
        }
    }

    private static JsonNode storedObject(String content) {
        if (content == null) throw unavailable();
        try {
            JsonNode value = JSON.readTree(content);
            if (value == null || !value.isObject()) throw unavailable();
            return value;
        } catch (JsonProcessingException invalid) {
            throw unavailable();
        }
    }

    private static JsonNode readRequest(byte[] bytes, Set<String> fields) {
        try {
            JsonNode value = JSON.readTree(bytes);
            requireFields(value, fields);
            return value;
        } catch (IOException invalid) {
            throw new IllegalArgumentException("平台摘要库请求须为有效 JSON");
        }
    }

    private static void requireFields(JsonNode value, Set<String> fields) {
        if (value == null || !value.isObject() || value.size() != fields.size() || !fields.stream().allMatch(value::has)) {
            throw new IllegalArgumentException("平台摘要库字段不完整或包含额外字段");
        }
    }

    private static long positiveId(String value, String field) {
        if (value != null && value.matches("[1-9][0-9]{0,18}")) {
            try {
                return Long.parseLong(value);
            } catch (NumberFormatException ignored) {
                // 存储使用有符号正整数。
            }
        }
        throw new IllegalArgumentException(field + "须为有效的正整数十进制字符串");
    }

    private static byte[] codeBytes(String code) {
        if (code == null || code.isBlank() || !StandardCharsets.UTF_8.newEncoder().canEncode(code)) {
            throw new IllegalArgumentException("平台摘要库编码无效");
        }
        byte[] bytes = code.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > 256) throw new IllegalArgumentException("平台摘要库编码过长");
        return bytes;
    }

    private static String decodeCode(byte[] bytes) {
        if (bytes == null) throw unavailable();
        String code = new String(bytes, StandardCharsets.UTF_8);
        if (code.isBlank() || bytes.length > 256 || !Arrays.equals(bytes, code.getBytes(StandardCharsets.UTF_8))) throw unavailable();
        return code;
    }

    private static boolean validVersionCode(String value) {
        return value != null && !value.isBlank() && value.codePointCount(0, value.length()) <= 64
            && StandardCharsets.UTF_8.newEncoder().canEncode(value);
    }

    private static boolean validRequestKey(String value) {
        return value != null && value.matches("[A-Za-z0-9._:-]{1,128}");
    }

    private static long increment(long value) {
        if (value == Long.MAX_VALUE) throw unavailable();
        return value + 1;
    }

    private static long allocateId(VoucherSummaryLibraryMapper mapper) {
        var id = mapper.allocateId();
        if (id == null || id.signum() <= 0 || id.bitLength() > 63) throw unavailable();
        return id.longValueExact();
    }

    private static String auditState(Main main, Long version, long revision, boolean enabled) {
        var state = JSON.createObjectNode().put("owner", "PLATFORM").put("recordType", RECORD_TYPE)
            .put("presetId", main.id().toString()).put("templateCode", decodeCode(main.code()))
            .put("revision", Long.toString(revision)).put("enabled", enabled);
        if (version == null) state.putNull("sourceVersionNo");
        else state.put("sourceVersionNo", version.toString());
        return state.toString();
    }

    private static void audit(VoucherSummaryLibraryMapper mapper, PlatformManagementActor actor, Main main,
                              String action, String before, String after) {
        if (!List.of(1).equals(mapper.lockAuditGuard())) throw unavailable();
        var event = new VoucherSummaryLibraryMapper.Audit(allocateId(mapper), actor.userId(),
            actor.username().getBytes(StandardCharsets.UTF_8), actor.realName(), actor.clientIp(), action,
            main.code(), before, after);
        if (mapper.audit(event) != 1) throw unavailable();
    }

    private VoucherSummaryLibraryMapper mapper() {
        var environment = sessions.getSqlSessionFactory().getConfiguration().getEnvironment();
        if (!TransactionSynchronizationManager.isActualTransactionActive()
            || !(TransactionSynchronizationManager.getResource(primary) instanceof ConnectionHolder holder)
            || environment == null || environment.getDataSource() != primary
            || !(environment.getTransactionFactory() instanceof SpringManagedTransactionFactory)
            || sessions.getExecutorType() != ExecutorType.SIMPLE || sessions.getConnection() != holder.getConnection()) {
            throw unavailable();
        }
        return sessions.getMapper(VoucherSummaryLibraryMapper.class);
    }

    private static BusinessException missing() {
        return new BusinessException(HttpStatus.NOT_FOUND.value(), "未找到平台摘要库或所选版本", HttpStatus.NOT_FOUND);
    }

    private static BusinessException stale() {
        return conflict("平台摘要库修订已变化，请重新读取");
    }

    private static BusinessException invalidSelection() {
        return conflict("所选平台摘要库版本或采用资格已变化，请重新选择");
    }

    private static BusinessException conflict(String message) {
        return new BusinessException(HttpStatus.CONFLICT.value(), message, HttpStatus.CONFLICT);
    }

    private static BusinessException unavailable() {
        return new BusinessException(9001, "平台摘要库版本或审计不可用", HttpStatus.INTERNAL_SERVER_ERROR);
    }
}
