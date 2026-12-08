package com.fms.asset;

import com.fms.common.exception.BusinessException;
import com.fms.tenant.TenantTableRouteService;
import com.fms.tenant.TenantTableRouteService.AssetBusinessAction;
import com.fms.tenant.TenantTableRouteService.AssetBusinessScope;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.Locale;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class FixedAssetLabelService {
    private static final int LABELS_PER_A4 = 18;
    private final FixedAssetService assetService;
    private final FixedAssetReferenceCatalog referenceCatalog;
    private final TenantTableRouteService routes;
    private final String publicBaseUrl;

    public FixedAssetLabelService(
        FixedAssetService assetService,
        FixedAssetReferenceCatalog referenceCatalog,
        TenantTableRouteService routes,
        @Value("${fms.web.public-base-url:http://127.0.0.1:15173}") String publicBaseUrl
    ) {
        this.assetService = assetService;
        this.referenceCatalog = referenceCatalog;
        this.routes = routes;
        this.publicBaseUrl = publicBaseUrl.replaceAll("/+$", "");
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public FixedAssetFileResponse preview(FixedAssetLabelRequest request) {
        try (var scope = routes.currentAssetBusiness(request.tenantCode(), AssetBusinessAction.ASSET_LABEL_VIEW)) {
            var ids = new LinkedHashSet<>(request.assetIds());
            String layout = request.layout() == null ? "A4" : request.layout();
            if (ids.isEmpty() || ids.size() != request.assetIds().size() || !("A4".equals(layout) || "SINGLE".equals(layout))
                || ("SINGLE".equals(layout) && ids.size() != 1)
                || !("BARCODE".equals(request.style()) || "QR".equals(request.style()))) {
                throw new BusinessException(4002, "请选择有效的标签样式、资产和纸张排列", HttpStatus.BAD_REQUEST);
            }

            // 整批在同一企业授权事务内取值；任一卡片不可见或缺少必需字段时，前面已排好的标签也不交付。
            StringBuilder sheets = new StringBuilder();
            int index = 0;
            for (Long id : ids) {
                if (id == null || id <= 0) {
                    throw new BusinessException(4002, "请选择有效的资产", HttpStatus.BAD_REQUEST);
                }
                if (index % LABELS_PER_A4 == 0) {
                    sheets.append("<section class=\"sheet ").append(layout.equals("SINGLE") ? "single" : "a4").append("\">");
                }
                sheets.append(renderCard(scope, request, id));
                index++;
                if (index % LABELS_PER_A4 == 0 || index == ids.size()) sheets.append("</section>");
            }
            scope.checkCurrentAction();
            return new FixedAssetFileResponse(request.tenantCode() + "-fixed-asset-labels-preview-"
                + request.style().toLowerCase(Locale.ROOT) + ".html", "text/html;charset=UTF-8",
                FixedAssetLabelPreview.document(sheets));
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public FixedAsset scanTarget(String tenantCode, long assetId) {
        try (var scope = routes.currentAssetBusiness(tenantCode, AssetBusinessAction.ASSET_LABEL_VIEW)) {
            var target = assetService.detail(scope, tenantCode, assetId);
            if (target.assetId() != assetId || !tenantCode.equals(target.tenantCode())) throw missingFields();
            scope.checkCurrentAction();
            return target;
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public FixedAssetFileResponse printFile(FixedAssetLabelRequest request) {
        try (var scope = routes.currentAssetBusiness(request.tenantCode(), AssetBusinessAction.ASSET_LABEL_VIEW)) {
            scope.checkCurrentAction();
            // 固定样式同样需要已保存的企业、模板版、设备和纸张量测。默认比例不能证明校准通过。
            throw new BusinessException(409105, "尚无可核验的标签校准配置，仅支持预览", HttpStatus.CONFLICT);
        }
    }

    private String renderCard(AssetBusinessScope scope, FixedAssetLabelRequest request, long id) {
        var source = labelAsset(scope, id);
        FixedAsset asset = source.asset();
        boolean qr = "QR".equals(request.style());
        return FixedAssetLabelPreview.card(asset, source.department(), qr, qr ? detailUrl(asset) : asset.assetCode());
    }

    RenderedCard render(AssetBusinessScope scope, long id, FixedAssetLabelLayout layout) {
        var source = labelAsset(scope, id);
        FixedAsset asset = source.asset();
        boolean includesQr = layout.fields().stream().anyMatch(area -> area.field() == FixedAssetLabelLayout.Field.QR);
        return new RenderedCard(FixedAssetLabelPreview.card(asset, source.department(), layout, includesQr ? detailUrl(asset) : null),
            new CardFields(Long.toString(asset.assetId()), asset.assetCode(), asset.assetName(), source.department(),
                asset.purchaseDate().toString()));
    }

    private LabelAsset labelAsset(AssetBusinessScope scope, long id) {
        String tenantCode = scope.getTenantCode();
        FixedAsset asset = assetService.detail(scope, tenantCode, id);
        if (asset.assetId() != id || !tenantCode.equals(asset.tenantCode()) || asset.purchaseDate() == null
            || asset.assetCode() == null || asset.assetCode().isBlank() || asset.assetName() == null || asset.assetName().isBlank()) {
            throw missingFields();
        }
        String department = referenceCatalog.labelDepartmentName(scope, asset)
            .filter(value -> !value.isBlank()).orElseThrow(FixedAssetLabelService::missingFields);
        return new LabelAsset(asset, department);
    }

    private String detailUrl(FixedAsset asset) {
        URI base;
        try {
            base = URI.create(publicBaseUrl);
        } catch (IllegalArgumentException invalid) {
            throw new BusinessException(409105, "资产详情入口无法确认", HttpStatus.CONFLICT);
        }
        if (!("https".equalsIgnoreCase(base.getScheme()) || "http".equalsIgnoreCase(base.getScheme()))
            || base.getHost() == null || base.getUserInfo() != null || base.getQuery() != null || base.getFragment() != null) {
            throw new BusinessException(409105, "资产详情入口无法确认", HttpStatus.CONFLICT);
        }
        // 企业间可以有相同的资产 ID；扫码后由原登录页及详情范围核对这两个稳定定位值。
        return publicBaseUrl + "/fixed-assets?tenantCode=" + URLEncoder.encode(asset.tenantCode(), StandardCharsets.UTF_8)
            + "&assetId=" + asset.assetId();
    }

    private static BusinessException missingFields() {
        return new BusinessException(409105, "所选资产缺少可核验的标签字段", HttpStatus.CONFLICT);
    }

    private record LabelAsset(FixedAsset asset, String department) { }

    record CardFields(String assetId, String code, String name, String department, String purchaseDate) { }

    record RenderedCard(String html, CardFields fields) { }
}
