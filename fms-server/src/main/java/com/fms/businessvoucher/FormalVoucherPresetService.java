package com.fms.businessvoucher;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fms.auth.PlatformIdentityAuthorizationReader;
import com.fms.auth.PlatformIdentityAuthorizationReader.PlatformManagementActor;
import com.fms.businessvoucher.FormalVoucherPresetMapper.Main;
import com.fms.businessvoucher.FormalVoucherPresetMapper.Version;
import com.fms.common.exception.BusinessException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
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

import static com.fms.businessvoucher.FormalVoucherTemplateDefinition.conflict;

@Service
public class FormalVoucherPresetService {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String RECORD_TYPE = "VOUCHER_MAPPING_PRESET";
    // 模块07产品 §4.1 的平台可供给凭证类型；企业采用还须核本企有效凭证类型。
    private static final Set<String> PLATFORM_TYPES = Set.of("REC", "PAY", "TRF", "GL");
    private final PlatformIdentityAuthorizationReader identities;
    private final SqlSessionTemplate sessions;
    private final DataSource primary;

    public FormalVoucherPresetService(PlatformIdentityAuthorizationReader identities, SqlSessionTemplate sessions, DataSource primary) {
        this.identities = identities;
        this.sessions = sessions;
        this.primary = primary;
    }

    public record Preset(String presetId, String templateCode, String sourceVersionNo, String sourceRevision,
                         String versionCode, FormalVoucherTemplateDefinition definition) {}
    public record Detail(String presetId, String templateCode, String currentVersionNo, String revision,
                         boolean enabled, FormalVoucherTemplateDefinition definition) {}
    public record Publication(String presetId, String sourceVersionNo, String revision) {}
    public record Availability(String revision, boolean enabled) {}

    private record VerifiedVersion(Version row, FormalVoucherTemplateDefinition definition, JsonNode publication) {}

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Detail get(String code) {
        var mapper = mapper();
        identities.requireCurrentVoucherPresetActor();
        Main main = requireExisting(mapper.readByCode(codeBytes(code)));
        long versionNo = pointer(main.pointer());
        var version = requireVersion(mapper, main, versionNo);
        return new Detail(main.id().toString(), code, Long.toString(versionNo), main.revision().toString(),
            main.enabled() == 1, version.definition());
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Publication publish(String code, byte[] body) {
        var mapper = mapper();
        var actor = identities.requireCurrentVoucherPresetActor();
        byte[] codeBytes = codeBytes(code);
        var request = FormalVoucherTemplateDefinition.readRequest(JSON, body);
        FormalVoucherTemplateDefinition.requireFields(request, Set.of("requestKey", "expectedRevision", "versionCode", "definition"));
        String key = FormalVoucherTemplateDefinition.requestKey(request.get("requestKey"));
        JsonNode expectedNode = request.get("expectedRevision");
        if (expectedNode == null) throw new IllegalArgumentException("发布须提交原修订，首版须显式为空");
        Long expected = expectedNode.isNull() ? null : FormalVoucherTemplateDefinition.id(expectedNode, "expectedRevision");
        String versionCode = request.path("versionCode").textValue();
        if (!validVersionCode(versionCode)) throw new IllegalArgumentException("正式模板版本标记无效");
        var definition = FormalVoucherTemplateDefinition.fromRequest(request.get("definition"));
        String digest = publishDigest(code, expected, versionCode, definition);

        Main main = mapper.lockByCode(codeBytes);
        boolean first = false;
        if (main == null) {
            if (expected != null) throw conflict("平台模板当前修订已变化，请重新读取");
            long allocated = allocateId(mapper);
            // 唯一编码裁决同时首发。竞争者取得既有主档行锁，随后按实际发布者和原键查原结果。
            mapper.createOrLockMain(allocated, codeBytes);
            main = mapper.lockByCode(codeBytes);
            if (main == null) throw unavailable();
            first = main.id() == allocated;
        }
        validateMain(main);
        Publication replay = replay(mapper, main, actor, key, digest);
        if (replay != null) return replay;
        if (!first && !Objects.equals(main.revision(), expected)) throw conflict("平台模板当前修订已变化，请重新读取");
        if (!PLATFORM_TYPES.contains(definition.voucherTypeCode())) throw new IllegalArgumentException("平台不供给该凭证类型");
        requireDisposalTemplate(code, definition);

        long previousVersion = pointer(main.pointer());
        if (!first) {
            var previous = requireVersion(mapper, main, previousVersion);
            if (versionCode.equals(previous.row().versionCode()) && definition.equals(previous.definition())) {
                throw conflict("正文及版本标记无变化，未发布新版本");
            }
        }
        long nextVersion = first ? 1 : increment(previousVersion);
        long nextRevision = first ? 1 : increment(main.revision());
        var result = new Publication(main.id().toString(), Long.toString(nextVersion), Long.toString(nextRevision));
        ObjectNode content = JSON.createObjectNode();
        content.set("definition", definition.toJson(JSON));
        ObjectNode receipt = content.putObject("publication");
        receipt.put("actorId", actor.userId().toString()).put("requestKey", key).put("requestSha256", digest);
        receipt.set("result", JSON.valueToTree(result));
        if (mapper.append(main.id(), codeBytes, nextVersion, versionCode, nextRevision, content.toString()) != 1) throw unavailable();
        boolean enabled = main.enabled() == 1;
        if (!first && mapper.pointToVersion(main.id(), main.revision(), nextRevision,
            JSON.createObjectNode().put("currentVersionNo", result.sourceVersionNo()).toString()) != 1) throw unavailable();
        audit(mapper, actor, main, "发布正式业务凭证模板",
            first ? "{}" : auditState(main, previousVersion, main.revision(), enabled),
            auditState(main, nextVersion, nextRevision, enabled));
        return result;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Availability setAvailability(String code, byte[] body) {
        var mapper = mapper();
        var actor = identities.requireCurrentVoucherPresetActor();
        var request = FormalVoucherTemplateDefinition.readRequest(JSON, body);
        FormalVoucherTemplateDefinition.requireFields(request, Set.of("expectedRevision", "enabled"));
        long expected = FormalVoucherTemplateDefinition.id(request.get("expectedRevision"), "expectedRevision");
        if (!request.path("enabled").isBoolean()) throw new IllegalArgumentException("须提交模板启用状态");
        boolean enabled = request.get("enabled").booleanValue();
        Main main = requireExisting(mapper.lockByCode(codeBytes(code)));
        if (main.revision() != expected) throw conflict("平台模板当前修订已变化，请重新读取");
        long currentVersion = pointer(main.pointer());
        if (enabled == (main.enabled() == 1)) return new Availability(main.revision().toString(), enabled);
        if (enabled) {
            requireVersion(mapper, main, currentVersion);
        }
        long nextRevision = increment(expected);
        if (mapper.setEnabled(main.id(), expected, nextRevision, enabled) != 1) throw unavailable();
        audit(mapper, actor, main, "修改正式业务凭证模板启停",
            auditState(main, currentVersion, expected, !enabled), auditState(main, currentVersion, nextRevision, enabled));
        return new Availability(Long.toString(nextRevision), enabled);
    }

    /** 由已核本企查看权的入口在原主事务内读取可选来源。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public List<Preset> listSelectable() {
        return mapper().selectable().stream().map(row -> {
            var main = new Main(row.id(), row.code(), row.revision(), 1, row.pointer());
            validateMain(main);
            var version = new Version(row.versionNo(), row.versionRevision(), row.versionCode(), row.content());
            return selectedPreset(main, verifyVersion(main, pointer(main.pointer()), version));
        }).toList();
    }

    /** 初始化调用方已核当前平台主体和本次方案，按方案指定的稳定编码读取真实发布版。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public Preset currentForAdoption(String templateCode) {
        var mapper = mapper();
        Main main = mapper.readByCode(codeBytes(templateCode));
        if (main == null) throw conflict("所选平台模板已失效，请重新选择");
        validateMain(main);
        if (main.enabled() != 1 || !templateCode.equals(decodeCode(main.code()))) {
            throw conflict("所选平台模板已失效，请重新选择");
        }
        return selectedPreset(main, requireVersion(mapper, main, pointer(main.pointer())));
    }

    /** 企业受理先锁本企锚点，本方法在同一事务锁确切平台主档并读取所选不可变正文。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public Preset lockSelectable(long presetId, long sourceVersionNo, long expectedSourceRevision) {
        return lockCurrentVersion(presetId, sourceVersionNo, expectedSourceRevision);
    }

    /**
     * 规则正文只绑定模板身份和确切版号。由已核实的规则配置或采用事务调用，
     * 在同一主连接记录锁内所见修订，避免源换版后取到另一份展示定义。
     */
    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = BusinessException.class)
    public Preset lockRuleTemplateSource(long presetId, long sourceVersionNo) {
        return lockCurrentVersion(presetId, sourceVersionNo, null);
    }

    private Preset lockCurrentVersion(long presetId, long sourceVersionNo, Long expectedSourceRevision) {
        if (presetId <= 0 || sourceVersionNo <= 0 || expectedSourceRevision != null && expectedSourceRevision <= 0) {
            throw new IllegalArgumentException("须指定正整数模板、版本和来源修订");
        }
        var mapper = mapper();
        Main main = mapper.lockForAdoption(presetId);
        if (main == null) throw conflict("所选平台模板已失效，请重新选择");
        validateMain(main);
        if (main.id() != presetId || main.enabled() != 1 || pointer(main.pointer()) != sourceVersionNo
            || expectedSourceRevision != null && !expectedSourceRevision.equals(main.revision())) {
            throw conflict("所选平台模板的版本或采用资格已变化，请重新选择");
        }
        return selectedPreset(main, requireVersion(mapper, main, sourceVersionNo));
    }

    private static Preset selectedPreset(Main main, VerifiedVersion selected) {
        String code = decodeCode(main.code());
        requireDisposalTemplate(code, selected.definition());
        return new Preset(main.id().toString(), code, selected.row().versionNo().toString(),
            main.revision().toString(), selected.row().versionCode(), selected.definition());
    }

    private static void requireDisposalTemplate(String code, FormalVoucherTemplateDefinition definition) {
        // 出售和报废可更名。固定编码需要始终绑定实际处置类别与记账凭证类型。
        if (("ASSET_SALE".equals(code) || "ASSET_SCRAP".equals(code))
            && !("固定资产".equals(definition.businessModule()) && "资产处置".equals(definition.businessType())
                && "GL".equals(definition.voucherTypeCode()))) {
            throw conflict("资产出售及报废展示模板须使用固定资产处置和记账凭证类型");
        }
    }

    private static Publication replay(FormalVoucherPresetMapper mapper, Main main, PlatformManagementActor actor,
                                      String key, String digest) {
        var matches = mapper.published(main.id(), main.code(), actor.userId().toString(), key);
        if (matches.isEmpty()) return null;
        if (matches.size() != 1) throw unavailable();
        Version original = matches.getFirst();
        if (original.versionNo() == null) throw unavailable();
        JsonNode receipt = verifyVersion(main, original.versionNo(), original).publication();
        if (!actor.userId().toString().equals(receipt.path("actorId").textValue()) || !key.equals(receipt.path("requestKey").textValue())) {
            throw unavailable();
        }
        if (!digest.equals(receipt.get("requestSha256").textValue())) throw conflict("该发布请求标识已用于不同输入");
        return new Publication(main.id().toString(), original.versionNo().toString(), original.revision().toString());
    }

    private static String publishDigest(String code, Long expected, String versionCode, FormalVoucherTemplateDefinition definition) {
        ObjectNode canonical = JSON.createObjectNode().put("recordType", RECORD_TYPE).put("action", "PUBLISH").put("templateCode", code);
        if (expected == null) canonical.putNull("expectedRevision");
        else canonical.put("expectedRevision", expected.toString());
        canonical.put("versionCode", versionCode).set("definition", definition.toJson(JSON));
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(JSON.writeValueAsBytes(canonical)));
        } catch (NoSuchAlgorithmException | JsonProcessingException failure) {
            throw new IllegalStateException("无法核对平台模板发布输入", failure);
        }
    }

    private static Main requireExisting(Main main) {
        if (main == null) throw new BusinessException(4402, "未找到平台凭证模板", HttpStatus.NOT_FOUND);
        validateMain(main);
        return main;
    }

    private static void validateMain(Main main) {
        if (main.id() == null || main.id() <= 0 || main.revision() == null || main.revision() <= 0
            || main.enabled() == null || main.enabled() != 0 && main.enabled() != 1) throw unavailable();
        decodeCode(main.code());
    }

    private static VerifiedVersion requireVersion(FormalVoucherPresetMapper mapper, Main main, long number) {
        return verifyVersion(main, number, mapper.version(main.id(), main.code(), number));
    }

    private static VerifiedVersion verifyVersion(Main main, long number, Version version) {
        if (number <= 0 || version == null || version.versionNo() == null || version.versionNo() != number
            || version.revision() == null || version.revision() < number || version.revision() > main.revision()
            || number == 1 && version.revision() != 1 || !validVersionCode(version.versionCode())) throw unavailable();
        JsonNode content = storedObject(version.content());
        var definition = definition(content.get("definition"));
        JsonNode receipt = content.path("publication");
        if (content.size() != 2 || !receipt.isObject() || receipt.size() != 4) throw unavailable();
        try {
            FormalVoucherTemplateDefinition.id(receipt.get("actorId"), "actorId");
            FormalVoucherTemplateDefinition.requestKey(receipt.get("requestKey"));
        } catch (IllegalArgumentException invalid) { throw unavailable(); }
        Long previousRevision = number == 1 ? null : version.revision() - 1;
        var result = new Publication(main.id().toString(), version.versionNo().toString(), version.revision().toString());
        if (!publishDigest(decodeCode(main.code()), previousRevision, version.versionCode(), definition)
            .equals(receipt.path("requestSha256").textValue()) || !JSON.valueToTree(result).equals(receipt.get("result"))) {
            throw unavailable();
        }
        return new VerifiedVersion(version, definition, receipt);
    }

    private static JsonNode storedObject(String text) {
        if (text == null) throw unavailable();
        try {
            JsonNode value = JSON.readTree(text);
            if (value == null || !value.isObject()) throw unavailable();
            return value;
        } catch (JsonProcessingException malformed) {
            throw unavailable();
        }
    }

    private static FormalVoucherTemplateDefinition definition(JsonNode value) {
        try {
            return FormalVoucherTemplateDefinition.fromStored(value);
        } catch (IllegalArgumentException invalid) {
            throw unavailable();
        }
    }

    private static long pointer(String text) {
        try {
            return FormalVoucherTemplateDefinition.id(storedObject(text).get("currentVersionNo"), "currentVersionNo");
        } catch (IllegalArgumentException invalid) {
            throw unavailable();
        }
    }

    private static byte[] codeBytes(String code) {
        if (code == null || code.isBlank() || !StandardCharsets.UTF_8.newEncoder().canEncode(code)) {
            throw new IllegalArgumentException("平台凭证模板编码无效");
        }
        byte[] bytes = code.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > 256) throw new IllegalArgumentException("平台凭证模板编码过长");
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

    private static long increment(long number) {
        if (number == Long.MAX_VALUE) throw unavailable();
        return number + 1;
    }

    private static long allocateId(FormalVoucherPresetMapper mapper) {
        var allocated = mapper.allocateId();
        if (allocated == null || allocated.signum() <= 0 || allocated.bitLength() > 63) throw unavailable();
        return allocated.longValueExact();
    }

    private static String auditState(Main main, long version, long revision, boolean enabled) {
        return JSON.createObjectNode().put("owner", "PLATFORM").put("recordType", RECORD_TYPE)
            .put("presetId", main.id().toString()).put("templateCode", decodeCode(main.code()))
            .put("sourceVersionNo", Long.toString(version)).put("revision", Long.toString(revision)).put("enabled", enabled).toString();
    }

    private static void audit(FormalVoucherPresetMapper mapper, PlatformManagementActor actor, Main main,
                              String action, String before, String after) {
        if (!List.of(1).equals(mapper.lockAuditGuard())) throw unavailable();
        var event = new FormalVoucherPresetMapper.Audit(allocateId(mapper), actor.userId(), actor.username().getBytes(StandardCharsets.UTF_8),
            actor.realName(), actor.clientIp(), action, main.code(), before, after);
        if (mapper.audit(event) != 1) throw unavailable();
    }

    private FormalVoucherPresetMapper mapper() {
        var environment = sessions.getSqlSessionFactory().getConfiguration().getEnvironment();
        if (!TransactionSynchronizationManager.isActualTransactionActive()
            || !(TransactionSynchronizationManager.getResource(primary) instanceof ConnectionHolder holder)
            || environment == null || environment.getDataSource() != primary
            || !(environment.getTransactionFactory() instanceof SpringManagedTransactionFactory)
            || sessions.getExecutorType() != ExecutorType.SIMPLE || sessions.getConnection() != holder.getConnection()) throw unavailable();
        return sessions.getMapper(FormalVoucherPresetMapper.class);
    }

    private static BusinessException unavailable() {
        return new BusinessException(1090, "平台凭证模板版本或审计不可用", HttpStatus.SERVICE_UNAVAILABLE);
    }
}
