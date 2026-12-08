package com.fms.asset;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.asset.AssetLabelOperationReceipts.Action;
import com.fms.asset.AssetLabelOperationReceipts.Result;
import com.fms.audit.TenantAssetFundBusinessAudit;
import com.fms.common.exception.BusinessException;
import com.fms.tenant.PlatformCreationArchivePrefetcher;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantTableRouteService;
import com.fms.tenant.TenantTableRouteService.AssetBusinessAction;
import com.fms.tenant.TenantTableRouteService.AssetBusinessScope;
import com.fms.tenant.TenantTransactionWriteLock;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class AssetLabelTemplateService {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Pattern POSITIVE_ID = Pattern.compile("[1-9][0-9]{0,18}");
    private static final Pattern OPERATION_ID = Pattern.compile("[A-Za-z0-9_-]{1,96}");
    private static final String DEFAULT_LAYOUT = "{\"widthMm\":60,\"heightMm\":40,\"fields\":[]}";

    private final TenantTableRouteService routes;
    private final TenantTransactionWriteLock writeLock;
    private final SqlSessionTemplate sessions;
    private final AssetLabelTemplateMapper templates;
    private final AssetLabelCalibrationMapper calibrations;
    private final AssetLabelOperationReceipts receipts;
    private final PlatformCreationArchivePrefetcher archives;
    private final TenantAssetFundBusinessAudit audit;
    private final TransactionTemplate transaction;

    public AssetLabelTemplateService(TenantTableRouteService routes, TenantTransactionWriteLock writeLock,
        SqlSessionTemplate sessions, AssetLabelTemplateMapper templates, AssetLabelCalibrationMapper calibrations,
        AssetLabelOperationReceipts receipts,
        PlatformCreationArchivePrefetcher archives, TenantAssetFundBusinessAudit audit,
        PlatformTransactionManager transactionManager) {
        this.routes = routes;
        this.writeLock = writeLock;
        this.sessions = sessions;
        this.templates = templates;
        this.calibrations = calibrations;
        this.receipts = receipts;
        this.archives = archives;
        this.audit = audit;
        transaction = new TransactionTemplate(transactionManager);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<Template> list(String tenantCode, boolean includeDrafts) {
        var action = includeDrafts ? AssetBusinessAction.ASSET_LABEL_MANAGE_VIEW : AssetBusinessAction.ASSET_LABEL_TEMPLATE_VIEW;
        try (var scope = routes.currentAssetBusiness(tenantCode, action)) {
            var masters = sql(scope, () -> includeDrafts ? templates.all(scope) : templates.active(scope));
            return masters.stream().map(master -> {
                var current = master.currentVersionId() == null ? null : version(scope, master.id(), master.currentVersionId());
                var draft = includeDrafts ? storedBody(master.content()) : null;
                var body = current == null ? draft : storedBody(current.content());
                if (body == null) throw unavailable();
                var history = includeDrafts ? sql(scope, () -> templates.versions(scope, master.id())).stream()
                    .map(AssetLabelTemplateService::versionView).toList() : List.<Version>of();
                return new Template(text(master.id()), master.code(), body.name(), master.builtIn(), master.enabled(),
                    text(master.revision()), current == null ? null : text(current.id()),
                    current == null ? null : text(current.versionNo()), draft, history);
            }).toList();
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Version historicalVersion(String tenantCode, String templateId, String versionNo) {
        long id = positive(templateId);
        long no = positive(versionNo);
        try (var scope = routes.currentAssetBusiness(tenantCode, AssetBusinessAction.ASSET_LABEL_TEMPLATE_VIEW)) {
            var version = sql(scope, () -> templates.versionByNumber(scope, id, no));
            if (version == null) throw missing();
            return versionView(version);
        }
    }

    public Outcome submit(Action action, String templateId, JsonNode body) {
        var request = Request.parse(action, templateId, null, body);
        return execute(request.tenantCode(), action, request.operationId(), request);
    }

    public Outcome calibrate(String templateId, String version, JsonNode body) {
        var request = Request.parse(Action.CALIBRATE, templateId, version, body);
        return execute(request.tenantCode(), request.action(), request.operationId(), request);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Calibration currentCalibration(String tenantCode, String templateId, String version,
        String device, String driver, String paper, String configurationId) {
        long id = positive(templateId);
        long number = positive(version);
        var configuration = AssetLabelCalibration.Configuration.parse(JSON.createObjectNode().put("device", device)
            .put("driver", driver).put("paper", paper).put("configurationId", configurationId));
        try (var scope = routes.currentAssetBusiness(tenantCode, AssetBusinessAction.ASSET_LABEL_MANAGE_VIEW)) {
            var stored = sql(scope, () -> templates.versionByNumber(scope, id, number));
            if (stored == null) throw missing();
            var row = calibrations.latest(scope, id, stored.id(), configuration);
            return row == null ? null
                : new Calibration(text(row.id()), text(row.calibrationRevision()), row.calibration().content());
        }
    }

    public Outcome result(String tenantCode, Action action, String operationId) {
        requireOperationId(operationId);
        return execute(tenantCode, action, operationId, null);
    }

    private Outcome execute(String tenantCode, Action action, String operationId, Request request) {
        if (action == Action.OUTPUT) throw invalid();
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new TenantLifecycleFenceException("资产标签命令归档须在主事务外预取");
        }
        try {
            var source = transaction.execute(status -> receipts.source(tenantCode, action, operationId));
            if (source == null) return Outcome.unknown(operationId);
            var archive = archives.prefetchAssetLabelOperation(source);
            return transaction.execute(status -> {
                var route = routes.currentExclusiveWrite();
                writeLock.lock(route.getTenantCode());
                try (var scope = routes.currentAssetBusiness(route, AssetBusinessAction.ASSET_LABEL_MANAGE)) {
                    var locked = receipts.locked(source, route, sessions);
                    var prior = locked.lookup(archive);
                    if (prior != null) {
                        if (request != null && !prior.requestSha256().equals(request.digest())) throw conflict("操作号已用于其他标签请求");
                        if (!stillVisible(scope, action, prior.result())) return Outcome.unknown(operationId);
                        return Outcome.committed(operationId, prior.result());
                    }
                    if (request == null) return Outcome.unknown(operationId);
                    Result result = change(scope, request);
                    var append = locked.prepareAppend(request.digest(), result);
                    audit.beginAsset(scope, AssetLabelOperationReceipts.AUDIT_ACTION,
                        AssetLabelOperationReceipts.TARGET_TYPE, action.name()).appendAssetLabelOperation(append);
                    return Outcome.committed(operationId, result);
                }
            });
        } catch (TenantLifecycleFenceException | DataAccessException | TransactionException unavailable) {
            return Outcome.unknown(operationId);
        }
    }

    private boolean stillVisible(AssetBusinessScope scope, Action action, Result result) {
        scope.checkCurrentAction();
        // 删除结果依赖已提交的原收据，删除前的主档不会重新出现。
        if (action == Action.DELETE_DRAFT) return true;
        long id = positive(result.templateId());
        if (sql(scope, () -> templates.master(scope, id)) == null) return false;
        if (result.templateVersionId() == null) return true;
        long versionId = positive(result.templateVersionId());
        if (sql(scope, () -> templates.version(scope, id, versionId)) == null) return false;
        if (action != Action.CALIBRATE) return true;
        var calibration = calibrations.exact(scope, id, versionId, positive(result.calibrationId()));
        return calibration != null && text(calibration.calibrationRevision()).equals(result.calibrationRevision());
    }

    private Result change(AssetBusinessScope scope, Request request) {
        if (request.action() == Action.CREATE) {
            String code = UUID.randomUUID().toString();
            one(sql(scope, () -> templates.create(scope, code, request.content())));
            var inserted = sql(scope, () -> templates.byCode(scope, code));
            if (inserted == null) throw unavailable();
            return result(inserted.id(), 1, null);
        }
        long id = request.templateId();
        var master = sql(scope, () -> templates.lockMaster(scope, id));
        if (master == null) throw missing();
        if (request.action() == Action.CALIBRATE) {
            var version = sql(scope, () -> templates.versionByNumber(scope, id, request.versionId()));
            if (version == null) throw missing();
            FixedAssetLabelLayout.parse(storedBody(version.content()).layout());
            var row = calibrations.append(scope, id, version.id(), request.calibration());
            return new Result(text(id), text(version.id()), null, text(row.calibrationRevision()), null, text(row.id()));
        }
        long expected = request.expectedRevision();
        if (master.revision() != expected) throw conflict("标签模板已变更，请刷新后重试");
        long next = Math.incrementExact(expected);
        return switch (request.action()) {
            case DRAFT -> {
                requireCustom(master);
                one(sql(scope, () -> templates.saveDraft(scope, id, expected, request.content())));
                yield result(id, next, master.currentVersionId());
            }
            case PUBLISH -> {
                requireCustom(master);
                var body = storedBody(master.content());
                var layout = FixedAssetLabelLayout.parse(body.layout());
                long versionNo = Math.incrementExact(sql(scope, () -> templates.greatestVersion(scope, id)));
                // 发布追加完整快照。原启用版保持，只有显式启用操作才移动指针。
                one(sql(scope, () -> templates.publish(scope, id, versionNo, content(body.name(), layout.json()))));
                var version = sql(scope, () -> templates.versionByNumber(scope, id, versionNo));
                if (version == null) throw unavailable();
                one(sql(scope, () -> templates.advanceDraftRevision(scope, id, expected)));
                yield result(id, next, version.id());
            }
            case ACTIVATE -> {
                var version = version(scope, id, request.versionId());
                FixedAssetLabelLayout.parse(storedBody(version.content()).layout());
                if (master.enabled() && Objects.equals(master.currentVersionId(), request.versionId())) {
                    yield result(id, expected, master.currentVersionId());
                }
                one(sql(scope, () -> templates.activate(scope, id, expected, version.id())));
                yield result(id, next, version.id());
            }
            case DISABLE -> {
                if (!master.enabled()) yield result(id, expected, master.currentVersionId());
                one(sql(scope, () -> templates.disable(scope, id, expected)));
                yield result(id, next, master.currentVersionId());
            }
            case DELETE_DRAFT -> {
                requireCustom(master);
                if (master.enabled() || master.currentVersionId() != null
                    || sql(scope, () -> templates.greatestVersion(scope, id)) != 0) {
                    throw conflict("模板已有发布版本，不能删除草稿主档");
                }
                one(sql(scope, () -> templates.deleteDraft(scope, id, expected)));
                yield result(id, expected, null);
            }
            default -> throw invalid();
        };
    }

    AssetLabelTemplateMapper.Version version(AssetBusinessScope scope, long templateId, long versionId) {
        var value = sql(scope, () -> templates.version(scope, templateId, versionId));
        if (value == null) throw missing();
        return value;
    }

    private static Version versionView(AssetLabelTemplateMapper.Version value) {
        var body = storedBody(value.content());
        return new Version(text(value.templateId()), text(value.id()), text(value.versionNo()), body.name(),
            FixedAssetLabelLayout.parse(body.layout()).json());
    }

    static <T> T sql(AssetBusinessScope scope, Supplier<T> query) {
        scope.beforeSql();
        T result = query.get();
        scope.afterSql();
        return result;
    }

    private static void one(int count) {
        if (count != 1) throw conflict("标签模板已变更，请刷新后重试");
    }

    private static void requireCustom(AssetLabelTemplateMapper.Master master) {
        if (master.builtIn()) throw conflict("内置标签布局固定");
    }

    static Body storedBody(String content) {
        JsonNode value = read(content);
        if (value == null || !value.isObject() || value.size() != 2 || !value.path("name").isTextual()
            || !value.path("layout").isObject()) throw unavailable();
        return new Body(value.get("name").textValue(), value.get("layout"));
    }

    private static JsonNode read(String value) {
        try {
            return JSON.readTree(value);
        } catch (JsonProcessingException badJson) {
            throw unavailable();
        }
    }

    private static String content(String name, JsonNode layout) {
        return JSON.createObjectNode().put("name", name).set("layout", layout).toString();
    }

    private static Result result(long id, long revision, Long versionId) {
        return new Result(text(id), versionId == null ? null : text(versionId), text(revision), null, null);
    }

    private static String text(long value) { return Long.toString(value); }

    static long positive(String value) {
        if (value == null || !POSITIVE_ID.matcher(value).matches()) throw invalid();
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException invalidId) {
            throw invalid();
        }
    }

    static void requireOperationId(String operationId) {
        if (operationId == null || !OPERATION_ID.matcher(operationId).matches()) throw invalid();
    }

    private static BusinessException invalid() {
        return new BusinessException(4002, "资产标签模板请求无效", HttpStatus.BAD_REQUEST);
    }

    private static BusinessException missing() {
        return new BusinessException(409105, "资产标签模板或版本不存在", HttpStatus.NOT_FOUND);
    }

    private static BusinessException unavailable() {
        return conflict("资产标签模板来源暂不能确认");
    }

    private static BusinessException conflict(String message) {
        return new BusinessException(409105, message, HttpStatus.CONFLICT);
    }

    private record Request(String tenantCode, String operationId, Action action, Long templateId, Long expectedRevision,
        Long versionId, String content, AssetLabelCalibration calibration, String digest) {
        private static Request parse(Action action, String templateId, String calibrationVersion, JsonNode raw) {
            if (raw == null || !raw.isObject()) throw invalid();
            boolean create = action == Action.CREATE;
            Set<String> keys = switch (action) {
                case CREATE -> Set.of("tenantCode", "operationId", "name", "layout");
                case DRAFT -> Set.of("tenantCode", "operationId", "expectedRevision", "name", "layout");
                case PUBLISH, DISABLE -> Set.of("tenantCode", "operationId", "expectedRevision");
                case ACTIVATE -> Set.of("tenantCode", "operationId", "expectedRevision", "templateVersionId");
                case DELETE_DRAFT -> Set.of("tenantCode", "operationId", "expectedRevision", "confirm");
                case CALIBRATE -> Set.of("tenantCode", "operationId", "device", "driver", "paper", "configurationId",
                    "scaleX", "scaleY", "offsetXmm", "offsetYmm", "measuredWidthMm", "measuredHeightMm",
                    "measuredOffsetXmm", "measuredOffsetYmm", "expectedCalibrationRevision");
                default -> throw invalid();
            };
            raw.fieldNames().forEachRemaining(key -> {
                if (!keys.contains(key)) throw invalid();
            });
            String tenantCode = required(raw, "tenantCode");
            String operationId = required(raw, "operationId");
            requireOperationId(operationId);
            Long id = create ? null : positive(templateId);
            Long expected = create || action == Action.CALIBRATE ? null : positive(required(raw, "expectedRevision"));
            Long versionId = switch (action) {
                case ACTIVATE -> positive(required(raw, "templateVersionId"));
                case CALIBRATE -> positive(calibrationVersion);
                default -> null;
            };
            if (action == Action.DELETE_DRAFT && (!raw.path("confirm").isBoolean() || !raw.path("confirm").booleanValue())) {
                throw invalid();
            }
            String content = null;
            if (create || action == Action.DRAFT) {
                String name = required(raw, "name").strip();
                if (name.codePointCount(0, name.length()) > 80 || name.codePoints().anyMatch(Character::isISOControl)) {
                    throw invalid();
                }
                var layout = create && !raw.has("layout") ? read(DEFAULT_LAYOUT) : raw.get("layout");
                content = AssetLabelTemplateService.content(name, FixedAssetLabelLayout.parseDraft(layout).json());
            }
            // 原请求绑定路径目标及规范化正文，字段顺序差异不会产生另一份操作。
            var normalized = JSON.createObjectNode().put("action", action.name()).put("templateId", id)
                .put("expectedRevision", expected).put("versionId", versionId).put("content", content);
            AssetLabelCalibration calibration = action == Action.CALIBRATE ? AssetLabelCalibration.parse(raw) : null;
            if (calibration != null) {
                normalized.put("expectedCalibrationRevision", calibration.expectedCalibrationRevision());
                normalized.set("calibration", calibration.content());
            }
            String digest;
            try {
                digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(normalized.toString().getBytes(StandardCharsets.UTF_8)));
            } catch (NoSuchAlgorithmException unavailable) {
                throw new IllegalStateException("无法计算标签请求摘要", unavailable);
            }
            return new Request(tenantCode, operationId, action, id, expected, versionId, content, calibration, digest);
        }

        private static String required(JsonNode raw, String key) {
            var value = raw.path(key);
            if (!value.isTextual() || value.textValue().isBlank()) throw invalid();
            return value.textValue();
        }
    }

    public record Body(String name, JsonNode layout) { }

    public record Template(String templateId, String templateCode, String name, boolean builtIn, boolean enabled,
        String revision, String templateVersionId, String versionNo, Body draft, List<Version> versions) { }

    public record Version(String templateId, String templateVersionId, String versionNo, String name, JsonNode layout) { }

    public record Calibration(String calibrationId, String calibrationRevision, JsonNode calibration) { }

    public record Outcome(String operationId, String status, Result result) {
        static Outcome committed(String operationId, Result result) { return new Outcome(operationId, "COMMITTED", result); }

        static Outcome unknown(String operationId) { return new Outcome(operationId, "UNKNOWN", null); }
    }
}
