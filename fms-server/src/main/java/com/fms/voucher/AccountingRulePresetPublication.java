package com.fms.voucher;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.auth.PlatformIdentityAuthorizationReader;
import com.fms.auth.PlatformIdentityAuthorizationReader.PlatformManagementActor;
import com.fms.common.exception.BusinessException;
import com.fms.voucher.AccountingRulePresetPublicationMapper.Main;
import com.fms.voucher.AccountingRulePresetPublicationMapper.Version;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;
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

/** 平台会计预置版本不可变，当前指针、资格修订和适用审计在主事务提交。 */
@Service
public class AccountingRulePresetPublication {
    enum RecordType {
        ACCOUNTING_RULE_PRESET("会计规则"),
        SUBJECT_MAPPING_PRESET("科目映射"),
        AUX_MAPPING_PRESET("辅助映射");

        private final String label;

        RecordType(String label) {
            this.label = label;
        }
    }

    private static final ObjectMapper JSON = new ObjectMapper()
        .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
        .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private final PlatformIdentityAuthorizationReader identities;
    private final DataSource primary;
    private final SqlSessionTemplate sessions;
    private final PlatformAccountingMappingDefinition mappingDefinitions;
    private final AccountingRulePresetSources sources;
    private final PlatformFundTrialProofService fundTrials;

    public AccountingRulePresetPublication(PlatformIdentityAuthorizationReader identities, DataSource primary,
        SqlSessionTemplate sessions, PlatformAccountingMappingDefinition mappingDefinitions,
        AccountingRulePresetSources sources, PlatformFundTrialProofService fundTrials) {
        this.identities = identities;
        this.primary = primary;
        this.sessions = sessions;
        this.mappingDefinitions = mappingDefinitions;
        this.sources = sources;
        this.fundTrials = fundTrials;
    }

    public record Detail(String presetId, String templateCode, String currentVersionNo, String revision,
                         boolean enabled, String sourceVersionNo, String versionRevision,
                         String versionCode, JsonNode definition) {}
    public record Publication(String presetId, String sourceVersionNo, String revision) {}
    public record Availability(String revision, boolean enabled) {}
    record PublishRequest(String requestKey, Long expectedRevision, String versionCode, JsonNode definition) {}
    private record Stored(JsonNode definition, JsonNode receipt, Publication result, boolean hasTrialProof) {}

    /** 平台管理员查看所选版时，版本正文沿历史原件，资格和修订沿当前主档。 */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Detail get(String templateCode, String sourceVersionNo) {
        return get(RecordType.ACCOUNTING_RULE_PRESET, templateCode, sourceVersionNo);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Detail get(RecordType type, String templateCode, String sourceVersionNo) {
        var mapper = mapper();
        identities.requireCurrentVoucherPresetActor();
        byte[] code = codeBytes(type, templateCode);
        String recordType = type.name();
        Long requested = sourceVersionNo == null ? null : positiveId(sourceVersionNo, "sourceVersionNo");
        Main main = requireExisting(type, mapper.read(recordType, code));
        Long current = currentVersion(main);
        Long selected = requested == null ? current : requested;
        String currentText = current == null ? null : current.toString();
        if (selected == null) {
            return new Detail(main.id().toString(), templateCode, currentText, main.revision().toString(),
                main.enabled() == 1, null, null, null, null);
        }
        // 详情按本次读到的主档定位，随后提交的新版本应在下一次读取中可见。
        if (current != null && selected > current) throw missing(type);
        Version version = mapper.version(recordType, main.id(), code, selected);
        if (version == null && !Objects.equals(selected, current)) throw missing(type);
        Stored stored = verified(type, main, templateCode, current, version);
        return new Detail(main.id().toString(), templateCode, currentText, main.revision().toString(),
            main.enabled() == 1, selected.toString(), version.revision().toString(), version.versionCode(), stored.definition());
    }

    /** 资格与发布锁同一主档。旧页面的资格切换不能覆盖新版本或其他操作者的更新。 */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Availability setAvailability(String templateCode, byte[] body) {
        return setAvailability(RecordType.ACCOUNTING_RULE_PRESET, templateCode, body);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Availability setAvailability(RecordType type, String templateCode, byte[] body) {
        var mapper = mapper();
        var actor = identities.requireCurrentVoucherPresetActor();
        var request = readAvailability(type, body);
        long expected = positiveId(request.get("expectedRevision").textValue(), "expectedRevision");
        boolean enabled = request.get("enabled").booleanValue();
        byte[] code = codeBytes(type, templateCode);
        String recordType = type.name();
        Main main = requireExisting(type, mapper.lock(recordType, code));
        if (main.revision() != expected) throw stale(type);
        Long current = currentVersion(main);
        if (enabled) {
            if (current == null) throw conflict("平台" + type.label + "尚无正式发布版本");
            Stored stored = verified(type, main, templateCode, current, mapper.version(recordType, main.id(), code, current));
            if (type == RecordType.ACCOUNTING_RULE_PRESET) {
                if (!stored.hasTrialProof()) throw conflict("平台会计规则尚无与该版正文一致的发布试算证明");
            } else {
                // 采用资格取决于当前公共来源，历史发布收据只能证明该版曾经提交。
                mappingDefinitions.validateForPublication(recordType, stored.definition());
            }
        }
        if (enabled == (main.enabled() == 1)) return new Availability(main.revision().toString(), enabled);
        if (expected == Long.MAX_VALUE) throw unavailable();
        long revision = expected + 1;
        if (mapper.setEnabled(recordType, main.id(), code, expected, revision, enabled) != 1) throw unavailable();
        appendAudit(mapper, actor, type, "修改平台" + type.label + "启停", code,
            auditState(type, main, templateCode, current, expected, !enabled),
            auditState(type, main, templateCode, current, revision, enabled));
        return new Availability(Long.toString(revision), enabled);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    Publication publish(String templateCode, String requestKey, Long expectedRevision, String versionCode,
                        JsonNode definition, Function<JsonNode, JsonNode> verifyTrialAndSources) {
        var actor = identities.requireCurrentVoucherPresetActor();
        return publish(RecordType.ACCOUNTING_RULE_PRESET, actor, templateCode,
            new PublishRequest(requestKey, expectedRevision, versionCode, definition), verifyTrialAndSources);
    }

    boolean handlesFundTrial(JsonNode definition) {
        return fundTrials.handles(definition);
    }

    /** 三类资金与原平台发布共用权限、原键和事务，避免试算所用依赖与写入版本脱节。 */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Publication publishFundTrial(String templateCode, PublishRequest request) {
        var actor = identities.requireCurrentVoucherPresetActor();
        return publish(RecordType.ACCOUNTING_RULE_PRESET, actor, templateCode, request, fundTrials::trialProof);
    }

    /** 两条固定映射路由共用版本和收据事务，首次受理在持有本类型主档锁时重核依赖。 */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Publication publishMapping(RecordType type, String templateCode, byte[] body) {
        if (type == RecordType.ACCOUNTING_RULE_PRESET) throw new IllegalArgumentException("映射发布类型无效");
        var actor = identities.requireCurrentVoucherPresetActor();
        return publish(type, actor, templateCode, readPublishRequest(body), definition -> {
            mappingDefinitions.validateForPublication(type.name(), definition);
            return null;
        });
    }

    private Publication publish(RecordType type, PlatformManagementActor actor, String templateCode,
                                PublishRequest request, Function<JsonNode, JsonNode> verifyDefinition) {
        var mapper = mapper();
        byte[] code = codeBytes(type, templateCode);
        String recordType = type.name();
        String requestKey = request.requestKey();
        Long expectedRevision = request.expectedRevision();
        String versionCode = request.versionCode();
        JsonNode definition = request.definition();
        if (!validKey(requestKey) || expectedRevision != null && expectedRevision < 1
            || !validVersionCode(versionCode) || definition == null || !definition.isObject() || definition.isEmpty()) {
            throw new IllegalArgumentException(type.label + "发布缺少有效请求键、前序、版本标记或完整定义");
        }
        Objects.requireNonNull(verifyDefinition);
        JsonNode snapshot = definition.deepCopy();
        String digest = AccountingRulePresetSources.publicationDigest(
            recordType, templateCode, expectedRevision, versionCode, snapshot);
        Main main = mapper.lock(recordType, code);
        boolean first = false;
        if (main == null) {
            if (expectedRevision != null) throw stale(type);
            long id = allocateId(mapper);
            // 同一编码同时首发时以数据库唯一键裁决，再按实际取得的主档核原请求。
            mapper.createOrLock(recordType, id, code);
            main = mapper.lock(recordType, code);
            first = main != null && Objects.equals(main.id(), id);
        }
        validateMain(main);
        Long currentVersion = currentVersion(main);
        if (currentVersion == null) throw unavailable();
        long previous = currentVersion;

        // 已提交请求回读确切历史版。发布后的换版、停用或试算来源变化只约束首次受理。
        var matches = mapper.published(recordType, main.id(), code, actor.userId().toString(), requestKey);
        if (!matches.isEmpty()) {
            if (matches.size() != 1) throw unavailable();
            Stored stored = verified(type, main, templateCode, previous, matches.getFirst());
            if (!actor.userId().toString().equals(stored.receipt().path("actorId").textValue())
                || !requestKey.equals(stored.receipt().path("requestKey").textValue())) throw unavailable();
            if (!digest.equals(stored.receipt().path("requestSha256").textValue())) {
                throw conflict("该发布请求标识已用于不同输入");
            }
            return stored.result();
        }
        if (!first) {
            if (!Objects.equals(main.revision(), expectedRevision)) throw stale(type);
            Version current = mapper.version(recordType, main.id(), code, previous);
            Stored stored = verified(type, main, templateCode, previous, current);
            if (versionCode.equals(current.versionCode()) && snapshot.equals(stored.definition())) {
                throw conflict("正文及版本标记无变化，未发布新版本");
            }
        }

        // 首次发布在同一主事务核正文依赖；会计规则另须绑定该正文的实际试算。
        if (type == RecordType.ACCOUNTING_RULE_PRESET) {
            try { sources.requirePublishedRuleName(snapshot); }
            catch (com.fms.tenant.TenantLifecycleFenceException invalidName) {
                throw new BusinessException(4001, invalidName.getMessage(), HttpStatus.BAD_REQUEST);
            }
        }
        JsonNode trialProof = verifyDefinition.apply(snapshot.deepCopy());
        if (type == RecordType.ACCOUNTING_RULE_PRESET
            && !matchesTrialProof(snapshot, trialProof)) throw unavailable();
        long nextVersion = first ? 1 : Math.incrementExact(previous);
        long revision = first ? 1 : Math.incrementExact(main.revision());
        var result = new Publication(main.id().toString(), Long.toString(nextVersion), Long.toString(revision));
        var content = JSON.createObjectNode();
        content.set("definition", snapshot);
        if (type == RecordType.ACCOUNTING_RULE_PRESET) content.set("trialProof", trialProof);
        content.putObject("publication").put("actorId", actor.userId().toString()).put("requestKey", requestKey)
            .put("requestSha256", digest).set("result", JSON.valueToTree(result));
        if (mapper.append(recordType, main.id(), code, nextVersion, versionCode, revision, content.toString()) != 1) {
            throw unavailable();
        }
        if (!first && mapper.pointTo(recordType, main.id(), code, main.revision(), revision, result.sourceVersionNo()) != 1) {
            throw unavailable();
        }
        // 同一事务回读持久正文及摘要，避免数据库JSON表示造成版本原文与收据脱节。
        Main savedMain = mapper.lock(recordType, code);
        if (savedMain == null || !Objects.equals(main.id(), savedMain.id()) || !Long.valueOf(revision).equals(savedMain.revision())
            || !Long.valueOf(nextVersion).equals(currentVersion(savedMain))) throw unavailable();
        Stored saved = verified(type, savedMain, templateCode, nextVersion,
            mapper.version(recordType, main.id(), code, nextVersion));
        if (!result.equals(saved.result()) || !digest.equals(saved.receipt().path("requestSha256").textValue())) throw unavailable();
        boolean enabled = main.enabled() == 1;
        appendAudit(mapper, actor, type, "发布平台" + type.label, code,
            first ? "{}" : auditState(type, main, templateCode, previous, main.revision(), enabled),
            auditState(type, main, templateCode, nextVersion, revision, enabled));
        return result;
    }

    private Stored verified(RecordType type, Main main, String code, Long current, Version version) {
        if (version == null || version.versionNo() == null || version.versionNo() < 1
            || current != null && version.versionNo() > current || version.revision() == null
            || version.revision() < version.versionNo() || version.revision() > main.revision()
            || version.versionNo() == 1 && version.revision() != 1
            || !validVersionCode(version.versionCode()) || version.content() == null) throw unavailable();
        JsonNode content;
        try {
            content = JSON.readTree(version.content());
        } catch (JsonProcessingException invalid) {
            throw unavailable();
        }
        if (content == null || !content.isObject()) throw unavailable();
        JsonNode definition = content.path("definition");
        JsonNode receipt = content.path("publication");
        JsonNode trialProof = content.get("trialProof");
        // 旧规则可凭原收据回查，映射类型只保存原收据与不可变正文。规则试算证明须对应同版正文。
        if (trialProof == null ? content.size() != 2
            : type != RecordType.ACCOUNTING_RULE_PRESET || content.size() != 3
                || !matchesTrialProof(definition, trialProof)) throw unavailable();
        var result = new Publication(main.id().toString(), version.versionNo().toString(), version.revision().toString());
        if (!definition.isObject() || definition.isEmpty() || !receipt.isObject() || receipt.size() != 4
            || !validKey(receipt.path("requestKey").textValue()) || !JSON.valueToTree(result).equals(receipt.path("result"))) {
            throw unavailable();
        }
        positive(receipt.path("actorId").textValue());
        Long expected = version.versionNo() == 1 ? null : version.revision() - 1;
        if (!AccountingRulePresetSources.publicationDigest(type.name(), code, expected, version.versionCode(), definition)
            .equals(receipt.path("requestSha256").textValue())) throw unavailable();
        return new Stored(definition, receipt, result, trialProof != null);
    }

    private boolean matchesTrialProof(JsonNode definition, JsonNode proof) {
        return sources.matchesPublishedTrialProof(definition, proof);
    }

    private static String auditState(RecordType type, Main main, String code, Long version, long revision, boolean enabled) {
        var state = JSON.createObjectNode().put("owner", "PLATFORM").put("recordType", type.name()).put("templateCode", code)
            .put("presetId", main.id().toString()).put("revision", Long.toString(revision)).put("enabled", enabled);
        if (version == null) state.putNull("sourceVersionNo");
        else state.put("sourceVersionNo", version.toString());
        return state.toString();
    }

    private static void appendAudit(AccountingRulePresetPublicationMapper mapper, PlatformManagementActor actor,
                                    RecordType type, String action, byte[] code, String before, String after) {
        if (!List.of(1).equals(mapper.lockAuditGuard())) throw unavailable();
        var audit = new AccountingRulePresetPublicationMapper.Audit(allocateId(mapper), actor.userId(),
            actor.username().getBytes(StandardCharsets.UTF_8), actor.realName(), actor.clientIp(), action,
            "平台预置" + type.label, code, before, after);
        if (mapper.audit(audit) != 1) throw unavailable();
    }

    private AccountingRulePresetPublicationMapper mapper() {
        var environment = sessions.getSqlSessionFactory().getConfiguration().getEnvironment();
        if (!TransactionSynchronizationManager.isActualTransactionActive() || TransactionSynchronizationManager.isCurrentTransactionReadOnly()
            || !Objects.equals(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel(), Connection.TRANSACTION_READ_COMMITTED)
            || !(TransactionSynchronizationManager.getResource(primary) instanceof ConnectionHolder holder)
            || environment == null || environment.getDataSource() != primary
            || !(environment.getTransactionFactory() instanceof SpringManagedTransactionFactory)
            || sessions.getExecutorType() != ExecutorType.SIMPLE || sessions.getConnection() != holder.getConnection()) throw unavailable();
        return sessions.getMapper(AccountingRulePresetPublicationMapper.class);
    }

    private static long allocateId(AccountingRulePresetPublicationMapper mapper) {
        var id = mapper.allocateId();
        if (id == null || id.signum() <= 0 || id.bitLength() > 63) throw unavailable();
        return id.longValueExact();
    }

    private static Main requireExisting(RecordType type, Main main) {
        if (main == null) throw missing(type);
        validateMain(main);
        return main;
    }

    private static void validateMain(Main main) {
        if (main == null || main.id() == null || main.id() <= 0 || main.revision() == null || main.revision() <= 0
            || main.enabled() == null || main.enabled() != 0 && main.enabled() != 1) throw unavailable();
    }

    private static Long currentVersion(Main main) {
        if (main.pointer() == null) throw unavailable();
        try {
            JsonNode content = JSON.readTree(main.pointer());
            if (content == null || !content.isObject()) throw unavailable();
            JsonNode pointer = content.path("currentVersionNo");
            if (pointer.isNull()) return null;
            long version = positive(pointer.textValue());
            if (version > main.revision()) throw unavailable();
            return version;
        } catch (JsonProcessingException invalid) {
            throw unavailable();
        }
    }

    /** 请求只接受约定四项，防止调用方提交试算结论或代替服务端指定平台准则来源。 */
    static PublishRequest readPublishRequest(byte[] body) {
        try {
            JsonNode request = JSON.readTree(body);
            if (request == null || !request.isObject() || request.size() != 4 || !request.has("expectedRevision")
                || !request.path("requestKey").isTextual() || !request.path("versionCode").isTextual()
                || !request.path("definition").isObject()) {
                throw new IllegalArgumentException("平台会计预置发布请求须包含原键、前序、版本码和正文");
            }
            JsonNode expected = request.path("expectedRevision");
            Long revision = expected.isNull() ? null : positiveId(expected.textValue(), "expectedRevision");
            return new PublishRequest(request.path("requestKey").textValue(), revision,
                request.path("versionCode").textValue(), request.path("definition"));
        } catch (IOException invalid) {
            throw new IllegalArgumentException("平台会计预置发布请求须为有效 JSON");
        }
    }

    private static JsonNode readAvailability(RecordType type, byte[] body) {
        try {
            JsonNode request = JSON.readTree(body);
            if (request == null || !request.isObject() || request.size() != 2
                || !request.has("expectedRevision") || !request.path("enabled").isBoolean()) {
                throw new IllegalArgumentException("须提交平台" + type.label + "前序和启用状态");
            }
            return request;
        } catch (IOException invalid) {
            throw new IllegalArgumentException("平台" + type.label + "资格请求须为有效 JSON");
        }
    }

    private static byte[] codeBytes(RecordType type, String code) {
        if (!validText(code)) throw new IllegalArgumentException("平台" + type.label + "编码无效");
        byte[] bytes = code.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > 256) throw new IllegalArgumentException("平台" + type.label + "编码过长");
        return bytes;
    }

    private static long positiveId(String text, String field) {
        try {
            long number = Long.parseLong(text);
            if (number > 0 && Long.toString(number).equals(text)) return number;
        } catch (NumberFormatException invalid) {
            // 按同一入口的十进制字符串契约处理。
        }
        throw new IllegalArgumentException(field + "须为有效的正整数十进制字符串");
    }

    private static long positive(String text) {
        try {
            long number = Long.parseLong(text);
            if (number < 1 || !Long.toString(number).equals(text)) throw unavailable();
            return number;
        } catch (NumberFormatException malformed) {
            throw unavailable();
        }
    }

    private static boolean validText(String text) {
        return text != null && !text.isBlank() && StandardCharsets.UTF_8.newEncoder().canEncode(text);
    }

    private static boolean validVersionCode(String text) {
        return validText(text) && text.codePointCount(0, text.length()) <= 64;
    }

    private static boolean validKey(String text) {
        return text != null && text.matches("[A-Za-z0-9._:-]{1,128}");
    }

    private static BusinessException conflict(String message) {
        return new BusinessException(52033, message, HttpStatus.CONFLICT);
    }

    private static BusinessException stale(RecordType type) {
        return conflict("平台" + type.label + "当前修订已变化，请重新读取");
    }

    private static BusinessException missing(RecordType type) {
        return new BusinessException(HttpStatus.NOT_FOUND.value(), "未找到平台" + type.label + "或所选版本",
            HttpStatus.NOT_FOUND);
    }

    private static BusinessException unavailable() {
        return new BusinessException(1090, "平台会计预置版本或审计不可核", HttpStatus.SERVICE_UNAVAILABLE);
    }
}
