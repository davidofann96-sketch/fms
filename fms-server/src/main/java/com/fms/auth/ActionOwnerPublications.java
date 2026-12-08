package com.fms.auth;

import com.fms.crossauth.CrossTenantPackageCatalog;
import com.fms.tenant.TenantQueryModels.ModuleCode;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/** 所属模块的同版发布事实；定义目录与已发布入口分开，不接受请求登记。 */
@Component
public final class ActionOwnerPublications {
    private final Supplier<PublicationSet> source;

    public ActionOwnerPublications() { this(() -> null); }

    /**
     * 发布事实来自当前构建元数据与实际注册的07/15控制器入口；缺任一事实保持UNKNOWN。
     * 元数据由受控发行过程生成，业务请求不参与登记。
     */
    @Autowired
    public ActionOwnerPublications(
        org.springframework.beans.factory.ObjectProvider<org.springframework.boot.info.BuildProperties> builds,
        org.springframework.beans.factory.ObjectProvider<org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping> mappings) {
        this(() -> fromCurrentRelease(builds.getIfAvailable(), mappings.orderedStream().toList()));
    }
    ActionOwnerPublications(Supplier<PublicationSet> source) { this.source = Objects.requireNonNull(source); }

    private static PublicationSet fromCurrentRelease(org.springframework.boot.info.BuildProperties build,
        List<org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping> mappings) {
        if (build == null || mappings == null || mappings.isEmpty()) return null;
        String version = build.get("crossTenantPermissionSemanticsVersion");
        String releaseId = build.get("crossTenantReleaseId");
        String directoryRevision = build.get("crossTenantDirectoryRevision");
        if (!CrossTenantPackageCatalog.INITIAL_SEMANTICS_VERSION.equals(version)
            || !validMetadata(releaseId) || !validMetadata(directoryRevision)) return null;
        var get = org.springframework.web.bind.annotation.RequestMethod.GET;
        var put = org.springframework.web.bind.annotation.RequestMethod.PUT;
        boolean auditList = hasMapping(mappings, "com.fms.audit.AuditLogController", "list", "/api/v1/audit-logs", get);
        boolean auditDetail = hasMapping(mappings, "com.fms.audit.AuditLogController", "detail", "/api/v1/audit-logs/{eventRef}", get);
        boolean voucherList = hasMapping(mappings, "com.fms.voucher.VoucherController", "list", "/api/v1/vouchers", get);
        boolean voucherDetail = hasMapping(mappings, "com.fms.voucher.VoucherController", "detail", "/api/v1/vouchers/{voucherId}", get);
        boolean voucherReview = hasMapping(mappings, "com.fms.voucher.VoucherController", "review", "/api/v1/vouchers/{voucherId}/review", put);
        boolean voucherReturn = hasMapping(mappings, "com.fms.voucher.VoucherController", "rejectReview", "/api/v1/vouchers/{voucherId}/return", put);
        boolean voucherBatch = hasMapping(mappings, "com.fms.voucher.VoucherController", "batchReview", "/api/v1/vouchers/batch/review", put);
        return new PublicationSet(releaseId, directoryRevision, List.of(
            new Registration("audit:view", ModuleCode.auditLog, "15", version, auditList && auditDetail),
            new Registration("voucher:review", ModuleCode.generalLedger, "07", version,
                voucherList && voucherDetail && voucherReview && voucherReturn && voucherBatch)
        ));
    }

    private static boolean hasMapping(
        List<org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping> mappings,
        String owner, String method, String path, org.springframework.web.bind.annotation.RequestMethod requestMethod) {
        return mappings.stream().flatMap(mapping -> mapping.getHandlerMethods().entrySet().stream())
            .anyMatch(entry -> entry.getValue().getBeanType().getName().equals(owner)
                && entry.getValue().getMethod().getName().equals(method)
                && entry.getKey().getPatternValues().contains(path)
                && entry.getKey().getMethodsCondition().getMethods()
                    .contains(requestMethod));
    }

    private static boolean validMetadata(String value) {
        return value != null && value.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,255}")
            && StandardCharsets.UTF_8.newEncoder().canEncode(value);
    }

    public Optional<PublishedAction> current(CrossTenantActionCode action, String semanticsVersion) {
        Objects.requireNonNull(action);
        try {
            var publication = source.get();
            if (publication == null) return Optional.empty();
            requireText(publication.releaseId()); requireText(publication.directoryRevision());
            if (publication.actions() == null) throw unavailable();
            var keys = new HashSet<String>();
            PublishedAction selected = null;
            for (var entry : publication.actions()) {
                if (entry == null) throw unavailable();
                var definition = CrossTenantActionCode.find(entry.actionCode()).orElseThrow(ActionOwnerPublications::unavailable);
                if (entry.moduleCode() != definition.moduleCode() || !definition.resourceOwner().equals(entry.resourceOwner())
                    || entry.opened() == null || !keys.add(entry.semanticsVersion() + ":" + entry.actionCode())
                    || CrossTenantPackageCatalog.packageActions(entry.semanticsVersion()).values().stream()
                        .flatMap(List::stream).noneMatch(definition::equals)) throw unavailable();
                if (definition == action && entry.semanticsVersion().equals(semanticsVersion)) {
                    selected = new PublishedAction(definition, entry.semanticsVersion(), publication.releaseId(),
                        publication.directoryRevision(), entry.opened());
                }
            }
            return Optional.ofNullable(selected);
        } catch (RuntimeException failure) { throw unavailable(); }
    }
    private static void requireText(String value) {
        if (value == null || value.isBlank() || !StandardCharsets.UTF_8.newEncoder().canEncode(value)) throw unavailable();
    }
    private static IllegalStateException unavailable() { return new IllegalStateException("动作所属模块发布事实暂不可核"); }

    record PublicationSet(String releaseId, String directoryRevision, List<Registration> actions) {}
    record Registration(String actionCode, ModuleCode moduleCode, String resourceOwner, String semanticsVersion, Boolean opened) {}
    /** 发布数据不授予业务权限；只可由读取服务在原可信范围内消费。 */
    public record PublishedAction(CrossTenantActionCode action, String semanticsVersion, String releaseId,
                                  String directoryRevision, boolean opened) {}
}
