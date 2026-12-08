package com.fms.asset;

import static com.fms.asset.AssetLabelTemplateService.sql;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.asset.AssetLabelOperationReceipts.Action;
import com.fms.asset.AssetLabelOperationReceipts.Result;
import com.fms.asset.FixedAssetLabelService.CardFields;
import com.fms.asset.FixedAssetLabelService.RenderedCard;
import com.fms.audit.TenantAssetFundBusinessAudit;
import com.fms.auth.CurrentTenantMemberReader;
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
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Set;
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
public class AssetLabelOutputService {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String HTML = "text/html;charset=UTF-8";
    private static final Set<String> PREVIEW_KEYS = Set.of("tenantCode", "assetIds", "style", "layout",
        "templateId", "templateVersionId", "configuration");

    private final TenantTableRouteService routes;
    private final TenantTransactionWriteLock writeLock;
    private final AssetLabelTemplateMapper templates;
    private final AssetLabelCalibrationMapper calibrations;
    private final AssetLabelPreviewMapper previews;
    private final AssetLabelOperationReceipts receipts;
    private final CurrentTenantMemberReader members;
    private final PlatformCreationArchivePrefetcher archives;
    private final TenantAssetFundBusinessAudit audit;
    private final SqlSessionTemplate sessions;
    private final FixedAssetLabelService renderer;
    private final TransactionTemplate transaction;

    public AssetLabelOutputService(TenantTableRouteService routes, TenantTransactionWriteLock writeLock,
        AssetLabelTemplateMapper templates, AssetLabelCalibrationMapper calibrations, AssetLabelPreviewMapper previews,
        AssetLabelOperationReceipts receipts, CurrentTenantMemberReader members, PlatformCreationArchivePrefetcher archives,
        TenantAssetFundBusinessAudit audit, SqlSessionTemplate sessions, FixedAssetLabelService renderer,
        PlatformTransactionManager transactionManager) {
        this.routes = routes;
        this.writeLock = writeLock;
        this.templates = templates;
        this.calibrations = calibrations;
        this.previews = previews;
        this.receipts = receipts;
        this.members = members;
        this.archives = archives;
        this.audit = audit;
        this.sessions = sessions;
        this.renderer = renderer;
        transaction = new TransactionTemplate(transactionManager);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Preview preview(JsonNode body) {
        PreviewRequest request = PreviewRequest.parse(body);
        if (request.configuration() == null) {
            try (var scope = routes.currentAssetBusiness(request.tenantCode(), AssetBusinessAction.ASSET_LABEL_VIEW)) {
                return preview(scope, request, false);
            }
        }
        var route = routes.currentExclusiveWrite();
        if (!route.getTenantCode().equals(request.tenantCode())) throw forbidden();
        writeLock.lock(route.getTenantCode());
        try (var scope = routes.currentAssetBusiness(route, AssetBusinessAction.ASSET_LABEL_PREVIEW)) {
            return preview(scope, request, true);
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public FixedAssetFileResponse sample(FixedAssetCalibrationSampleRequest request) {
        try (var scope = routes.currentAssetBusiness(request.tenantCode(), AssetBusinessAction.ASSET_LABEL_TEMPLATE_VIEW)) {
            if (request.templateId() == null && request.templateVersionId() == null) {
                if (!"BARCODE".equals(request.style()) && !"QR".equals(request.style())) throw invalid();
                return FixedAssetLabelSample.render(request);
            }
            if (request.style() != null) throw invalid();
            long templateId = AssetLabelTemplateService.positive(request.templateId());
            long versionId = AssetLabelTemplateService.positive(request.templateVersionId());
            var layout = layout(scope, templateId, versionId);
            return FixedAssetLabelSample.render(request, layout);
        }
    }

    private Preview preview(AssetBusinessScope scope, PreviewRequest request, boolean writable) {
        // 档案锁下先确定启用版和最新设备配置，再读全部资产，防止拿旧版加新卡片拼合新的正式输出。
        var master = request.templateId() == null
            ? sql(scope, () -> templates.byCode(scope, request.style()))
            : sql(scope, () -> templates.master(scope, request.templateId()));
        if (master == null || !master.enabled() || master.currentVersionId() == null
            || (request.templateVersionId() != null && !request.templateVersionId().equals(master.currentVersionId()))) {
            throw stale();
        }
        if (writable) {
            long id = master.id();
            master = sql(scope, () -> templates.lockMaster(scope, id));
            if (master == null || !master.enabled() || master.currentVersionId() == null
                || (request.templateVersionId() != null && !request.templateVersionId().equals(master.currentVersionId()))) {
                throw stale();
            }
        }
        long templateId = master.id();
        long versionId = master.currentVersionId();
        var layout = layout(scope, templateId, versionId);
        var cards = render(scope, request.assetIds(), layout);
        var calibration = writable ? calibrations.latest(scope, templateId, versionId, request.configuration()) : null;
        String html = document(layout, request.paper(), cards, calibration, false);
        scope.checkCurrentAction();
        if (calibration == null) return new Preview(fileName(scope), HTML, html, null, Long.toString(versionId), null);

        String outputSha = sha(document(layout, request.paper(), cards, calibration, true));
        var member = members.requireCurrentHomeMember();
        if (!Objects.equals(member.getTenantId(), scope.getTenantId())) throw forbidden();
        var frozen = new Snapshot(request.paper(), request.configuration(), cards.stream().map(RenderedCard::fields).toList(),
            layout.json(), outputSha);
        var generated = new AssetLabelPreviewMapper.Generated();
        int count = sql(scope, () -> previews.insert(scope, generated, templateId, versionId, calibration.id(),
            member.getUserId(), member.getTenantId(), JSON.valueToTree(frozen).toString()));
        if (count != 1 || generated.getId() <= 0) throw stale();
        return new Preview(fileName(scope), HTML, html, Long.toString(generated.getId()), Long.toString(versionId),
            Long.toString(calibration.calibrationRevision()));
    }

    public Output submit(JsonNode body) {
        keys(body, Set.of("tenantCode", "previewId", "operationId"));
        String tenant = required(body, "tenantCode");
        String operationId = required(body, "operationId");
        long previewId = AssetLabelTemplateService.positive(required(body, "previewId"));
        var result = execute(tenant, operationId, previewId);
        return new Output(operationId, result.receipt() == null ? "UNKNOWN" : "COMMITTED", result.file());
    }

    public AssetLabelTemplateService.Outcome result(String tenantCode, String operationId) {
        var result = execute(tenantCode, operationId, null);
        return result.receipt() == null ? AssetLabelTemplateService.Outcome.unknown(operationId)
            : AssetLabelTemplateService.Outcome.committed(operationId, result.receipt());
    }

    private Delivery execute(String tenantCode, String operationId, Long previewId) {
        AssetLabelTemplateService.requireOperationId(operationId);
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new TenantLifecycleFenceException("资产标签输出归档须在主事务外预取");
        }
        try {
            var source = transaction.execute(status -> receipts.source(tenantCode, Action.OUTPUT, operationId));
            if (source == null) return Delivery.unknown();
            var archive = archives.prefetchAssetLabelOperation(source);
            return transaction.execute(status -> {
                var route = routes.currentExclusiveWrite();
                if (!route.getTenantCode().equals(tenantCode)) throw forbidden();
                writeLock.lock(route.getTenantCode());
                try (var scope = routes.currentAssetBusiness(route, AssetBusinessAction.ASSET_LABEL_OUTPUT)) {
                    var locked = receipts.locked(source, route, sessions);
                    var prior = locked.lookup(archive);
                    if (prior != null) {
                        if (previewId != null && !prior.requestSha256().equals(outputDigest(previewId))) {
                            throw conflict("操作号已用于其他标签预览");
                        }
                        var row = find(scope, source, AssetLabelTemplateService.positive(prior.result().previewId()));
                        if (row == null || !matches(row, prior.result())) return Delivery.unknown();
                        var saved = snapshot(row);
                        if (saved == null) return Delivery.unknown();
                        var originalCalibration = calibrations.exact(scope, row.templateId(), row.templateVersionId(),
                            row.calibrationId());
                        if (originalCalibration == null || !Long.toString(originalCalibration.calibrationRevision())
                            .equals(prior.result().calibrationRevision())) return Delivery.unknown();
                        // 回查仍检查原选集中每张卡片及字段，永远不重新交付一份可打印文件。
                        render(scope, ids(saved), FixedAssetLabelLayout.parse(saved.layout()));
                        return new Delivery(prior.result(), null);
                    }
                    if (previewId == null) return Delivery.unknown();
                    var row = find(scope, source, previewId);
                    if (row == null) throw stale();
                    var saved = snapshot(row);
                    if (saved == null) throw stale();
                    var master = sql(scope, () -> templates.lockMaster(scope, row.templateId()));
                    if (master == null || !master.enabled() || !Objects.equals(master.currentVersionId(), row.templateVersionId())) {
                        throw stale();
                    }
                    var actualLayout = layout(scope, row.templateId(), row.templateVersionId());
                    if (!actualLayout.json().equals(FixedAssetLabelLayout.parse(saved.layout()).json())) throw stale();
                    var calibration = calibrations.latest(scope, row.templateId(), row.templateVersionId(), saved.configuration());
                    if (calibration == null || calibration.id() != row.calibrationId()) throw stale();
                    var cards = render(scope, ids(saved), actualLayout);
                    if (!cards.stream().map(RenderedCard::fields).toList().equals(saved.fields())) throw stale();
                    String output = document(actualLayout, saved.paper(), cards, calibration, true);
                    if (!sha(output).equals(saved.outputSha256())) throw stale();
                    scope.checkCurrentAction();
                    var result = new Result(Long.toString(row.templateId()), Long.toString(row.templateVersionId()), null,
                        Long.toString(calibration.calibrationRevision()), Long.toString(row.id()), Long.toString(calibration.id()));
                    var append = locked.prepareAppend(outputDigest(previewId), result);
                    audit.beginAsset(scope, AssetLabelOperationReceipts.AUDIT_ACTION,
                        AssetLabelOperationReceipts.TARGET_TYPE, Action.OUTPUT.name()).appendAssetLabelOperation(append);
                    return new Delivery(result, new FixedAssetFileResponse(fileName(scope), HTML, output));
                }
            });
        } catch (TenantLifecycleFenceException | DataAccessException | TransactionException unavailable) {
            return Delivery.unknown();
        }
    }

    private AssetLabelPreviewMapper.Row find(AssetBusinessScope scope, AssetLabelOperationReceipts.Source source, long id) {
        return sql(scope, () -> previews.find(scope, id, source.actorUserId(), source.tenantId()));
    }

    private boolean matches(AssetLabelPreviewMapper.Row row, Result result) {
        return Long.toString(row.templateId()).equals(result.templateId())
            && Long.toString(row.templateVersionId()).equals(result.templateVersionId())
            && Long.toString(row.calibrationId()).equals(result.calibrationId());
    }

    private FixedAssetLabelLayout layout(AssetBusinessScope scope, long templateId, long versionId) {
        var version = sql(scope, () -> templates.version(scope, templateId, versionId));
        if (version == null) throw stale();
        return FixedAssetLabelLayout.parse(AssetLabelTemplateService.storedBody(version.content()).layout());
    }

    private List<RenderedCard> render(AssetBusinessScope scope, List<Long> ids, FixedAssetLabelLayout layout) {
        return ids.stream().map(id -> renderer.render(scope, id, layout)).toList();
    }

    private static String document(FixedAssetLabelLayout layout, String paper, List<RenderedCard> cards,
        AssetLabelCalibrationMapper.Row row, boolean printable) {
        var payload = row == null ? null : row.calibration();
        return FixedAssetLabelPreview.document(layout, paper, cards.stream().map(RenderedCard::html).toList(), printable,
            payload == null ? null : payload.scaleXFactor(), payload == null ? null : payload.scaleYFactor(),
            payload == null ? null : payload.offsetXmm(), payload == null ? null : payload.offsetYmm());
    }

    private static Snapshot snapshot(AssetLabelPreviewMapper.Row row) {
        try {
            var saved = JSON.readValue(row.content(), Snapshot.class);
            if (saved == null || saved.configuration() == null || !Objects.equals(saved.configuration().paper(), saved.paper())
                || saved.fields() == null || saved.fields().isEmpty() || saved.fields().stream().anyMatch(Objects::isNull)
                || saved.layout() == null || saved.outputSha256() == null || !saved.outputSha256().matches("[a-f0-9]{64}")) {
                return null;
            }
            ids(saved);
            return saved;
        } catch (JsonProcessingException | BusinessException unreadable) {
            return null;
        }
    }

    private static List<Long> ids(Snapshot frozen) {
        return checkedIds(frozen.fields().stream().map(fields -> AssetLabelTemplateService.positive(fields.assetId()))
            .toList(), frozen.paper());
    }

    private static List<Long> checkedIds(List<Long> ids, String paper) {
        if (ids == null || ids.isEmpty() || new HashSet<>(ids).size() != ids.size()
            || ("SINGLE".equals(paper) && ids.size() != 1)) throw invalid();
        return List.copyOf(ids);
    }

    private static String outputDigest(long previewId) { return sha("OUTPUT/" + previewId); }

    private static String sha(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("无法计算标签输出摘要", unavailable);
        }
    }

    private static void keys(JsonNode body, Set<String> allowed) {
        if (body == null || !body.isObject()) throw invalid();
        body.fieldNames().forEachRemaining(key -> { if (!allowed.contains(key)) throw invalid(); });
    }

    private static String required(JsonNode body, String key) {
        JsonNode value = body.path(key);
        if (!value.isTextual() || value.textValue().isBlank()) throw invalid();
        return value.textValue();
    }

    private static String fileName(AssetBusinessScope scope) { return scope.getTenantCode() + "-fixed-asset-labels.html"; }

    private static BusinessException invalid() {
        return new BusinessException(4002, "请选择有效的资产、标签版本和排版", HttpStatus.BAD_REQUEST);
    }

    private static BusinessException forbidden() {
        return new BusinessException(403101, "当前身份不能访问该企业的资产标签", HttpStatus.FORBIDDEN);
    }

    private static BusinessException stale() { return conflict("标签预览已失效，请重新预览或校准"); }

    private static BusinessException conflict(String message) {
        return new BusinessException(409105, message, HttpStatus.CONFLICT);
    }

    private record PreviewRequest(String tenantCode, List<Long> assetIds, String style, Long templateId, Long templateVersionId,
        String paper, AssetLabelCalibration.Configuration configuration) {
        static PreviewRequest parse(JsonNode body) {
            keys(body, PREVIEW_KEYS);
            String tenant = required(body, "tenantCode");
            String paper = body.hasNonNull("layout") ? required(body, "layout") : "A4";
            if (!("A4".equals(paper) || "SINGLE".equals(paper)) || !body.path("assetIds").isArray()) throw invalid();
            List<Long> ids = new ArrayList<>();
            for (JsonNode id : body.path("assetIds")) {
                if (!id.isTextual() && !id.isIntegralNumber()) throw invalid();
                ids.add(AssetLabelTemplateService.positive(id.asText()));
            }
            String style = body.hasNonNull("style") ? required(body, "style") : null;
            Long template = body.hasNonNull("templateId") ? AssetLabelTemplateService.positive(required(body, "templateId")) : null;
            Long version = body.hasNonNull("templateVersionId")
                ? AssetLabelTemplateService.positive(required(body, "templateVersionId")) : null;
            if ((template == null) != (version == null)
                || (template == null ? !("BARCODE".equals(style) || "QR".equals(style)) : style != null)) throw invalid();
            AssetLabelCalibration.Configuration configuration = null;
            if (body.hasNonNull("configuration")) {
                var input = body.get("configuration");
                keys(input, Set.of("device", "driver", "paper", "configurationId"));
                configuration = AssetLabelCalibration.Configuration.parse(input);
            }
            if (configuration != null && !paper.equals(configuration.paper())) throw invalid();
            return new PreviewRequest(tenant, checkedIds(ids, paper), style, template, version, paper, configuration);
        }
    }

    private record Snapshot(String paper, AssetLabelCalibration.Configuration configuration, List<CardFields> fields,
        JsonNode layout, String outputSha256) { }

    private record Delivery(Result receipt, FixedAssetFileResponse file) {
        static Delivery unknown() { return new Delivery(null, null); }
    }

    public record Preview(String fileName, String contentType, String content, String previewId,
        String templateVersionId, String calibrationRevision) { }

    public record Output(String operationId, String status, FixedAssetFileResponse file) { }
}
