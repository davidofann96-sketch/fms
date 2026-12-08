package com.fms.asset;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.audit.TenantAssetFundBusinessAudit;
import com.fms.audit.TenantBusinessAuditPort.AuditEventIdentity;
import com.fms.audit.TenantBusinessAuditWriter;
import com.fms.common.exception.BusinessException;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantTableRouteService;
import com.fms.tenant.TenantTableRouteService.AssetBusinessAction;
import com.fms.tenant.TenantTableRouteService.AssetBusinessScope;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
public class FixedAssetAttachmentService {
    private static final Logger LOG = LoggerFactory.getLogger(FixedAssetAttachmentService.class);
    static final long MAX_FILE_SIZE = 10L * 1024 * 1024;
    private static final ObjectMapper AUDIT_JSON = new ObjectMapper();
    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Shanghai");
    private static final String UPLOAD_ACTION = "上传资产附件";
    private static final String UNLINK_ACTION = "解除资产附件";
    private static final String ATTACHMENT_TARGET = "资产附件";
    private final FixedAssetAttachmentRepository repository;
    private final FixedAssetRepository assetRepository;
    private final Path uploadRoot;
    private final TenantTableRouteService routes;
    private final TenantAssetFundBusinessAudit moduleAudit;

    public FixedAssetAttachmentService(
        FixedAssetAttachmentRepository repository,
        FixedAssetRepository assetRepository,
        @Value("${fms.storage.upload-dir:target/test-uploads}") String uploadDir
    ) {
        this(repository, assetRepository, uploadDir, null);
    }

    public FixedAssetAttachmentService(
        FixedAssetAttachmentRepository repository,
        FixedAssetRepository assetRepository,
        @Value("${fms.storage.upload-dir:target/test-uploads}") String uploadDir,
        TenantTableRouteService routes
    ) {
        this(repository, assetRepository, uploadDir, routes, null);
    }

    @Autowired
    public FixedAssetAttachmentService(
        FixedAssetAttachmentRepository repository,
        FixedAssetRepository assetRepository,
        @Value("${fms.storage.upload-dir:target/test-uploads}") String uploadDir,
        TenantTableRouteService routes,
        TenantAssetFundBusinessAudit moduleAudit
    ) {
        this.repository = repository;
        this.assetRepository = assetRepository;
        this.uploadRoot = Path.of(uploadDir).toAbsolutePath().normalize();
        this.routes = routes;
        this.moduleAudit = moduleAudit;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AssetAttachment add(
        String tenantCode,
        long assetId,
        String fileName,
        String ignoredContentType,
        byte[] content
    ) {
        try (AssetBusinessScope scope = assetScope(tenantCode, AssetBusinessAction.ATTACHMENT_MANAGE)) {
            requireAsset(scope, tenantCode, assetId);
            requireUploadSize(content == null ? 0 : content.length);
            boolean transactional = repository.supportsTransactionalWrites();
            if (transactional && (moduleAudit == null || !TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.isSynchronizationActive())) {
                throw new TenantLifecycleFenceException("资产附件上传缺少固定事务或成功审计能力");
            }
            long attachmentId = repository.nextId(scope);
            if (transactional && attachmentId != 0) throw new TenantLifecycleFenceException("资产附件上传缺少固定表发号");
            // 请求声明的 MIME 仅供传输。先验证原件并让文件完整就绪，之后才允许登记资产关系。
            var stored = AssetAttachmentContent.store(uploadRoot, tenantCode, assetId, fileName, content);
            var pending = new AttachmentPublication(tenantCode, assetId, stored.storageKey());
            boolean registered = false;
            boolean completed = false;
            try {
                if (transactional) {
                    TransactionSynchronizationManager.registerSynchronization(pending);
                    registered = true;
                }
                requireAsset(scope, tenantCode, assetId);
                AssetAttachment saved = repository.save(scope, new AssetAttachment(
                    attachmentId, assetId, tenantCode, stored.fileName(), stored.storageKey(), stored.contentType(),
                    stored.fileSize(), LocalDateTime.now(BUSINESS_ZONE)
                ));
                if (transactional) {
                    AssetAttachment written = repository.findById(scope, tenantCode, assetId, saved.attachmentId())
                        .orElseThrow(() -> new TenantLifecycleFenceException("资产附件上传后缺少持久化记录"));
                    if (!saved.equals(written) || written.attachmentId() <= 0) {
                        throw new TenantLifecycleFenceException("资产附件上传结果与持久化记录不一致");
                    }
                    moduleAudit.beginAsset(scope, UPLOAD_ACTION, ATTACHMENT_TARGET, Long.toString(written.attachmentId()))
                        .appendAssetAttachmentChange(new AttachmentAuditProof(scope, written, true));
                    saved = written;
                }
                completed = true;
                return saved;
            } finally {
                if (!registered && !completed) pending.registerDetached("UNCONFIRMED");
            }
        }
    }

    private record AttachmentPublication(String tenant, long assetId, String storageKey) implements TransactionSynchronization {
        @Override
        public void afterCompletion(int status) {
            if (status == STATUS_ROLLED_BACK) registerDetached("ROLLED_BACK");
            if (status == STATUS_UNKNOWN) registerDetached("UNKNOWN");
        }

        private void registerDetached(String outcome) {
            // 已就绪字节留待受控恢复。事务结果未知时不能把可能已提交的原件当临时文件删除。
            LOG.warn("资产附件待核关系 tenant={} assetId={} objectRef={} outcome={}", tenant, assetId,
                storageKey.substring(storageKey.lastIndexOf('/') + 1), outcome);
        }
    }

    static void requireUploadSize(long length) {
        if (length <= 0) throw new BusinessException(4620, "附件不能为空", HttpStatus.BAD_REQUEST);
        if (length > MAX_FILE_SIZE) throw new BusinessException(4621, "单个附件不能超过 10MB", HttpStatus.BAD_REQUEST);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<AssetAttachment> list(String tenantCode, long assetId) {
        try (AssetBusinessScope scope = assetScope(tenantCode, AssetBusinessAction.ATTACHMENT_VIEW)) {
            requireAsset(scope, tenantCode, assetId);
            return repository.findByAsset(scope, tenantCode, assetId);
        }
    }

    record Download(String fileName, String contentType, byte[] content) { }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Download download(String tenantCode, long assetId, long attachmentId) {
        try (AssetBusinessScope scope = assetScope(tenantCode, AssetBusinessAction.ATTACHMENT_VIEW)) {
            requireAsset(scope, tenantCode, assetId);
            var attachment = requireAttachment(scope, tenantCode, assetId, attachmentId);
            byte[] bytes = AssetAttachmentContent.readVerified(uploadRoot, tenantCode, assetId, attachment);
            boolean deliver = false;
            try {
                // 读取期间持有企业共享边界，交付前再核当前权和同一关系，防止旧链接在解除或撤权后取出原件。
                requireAsset(scope, tenantCode, assetId);
                if (!attachment.equals(requireAttachment(scope, tenantCode, assetId, attachmentId))) {
                    throw new BusinessException(4624, "附件关联已变化", HttpStatus.NOT_FOUND);
                }
                if (scope != null) scope.checkCurrentAction();
                deliver = true;
                return new Download(attachment.fileName(), attachment.contentType(), bytes);
            } finally {
                if (!deliver) Arrays.fill(bytes, (byte) 0);
            }
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void delete(String tenantCode, long assetId, long attachmentId) {
        try (AssetBusinessScope scope = assetScope(tenantCode, AssetBusinessAction.ATTACHMENT_MANAGE)) {
            requireAsset(scope, tenantCode, assetId);
            AssetAttachment attachment = requireAttachment(scope, tenantCode, assetId, attachmentId);
            TenantBusinessAuditWriter.Context audit = null;
            if (repository.supportsTransactionalWrites()) {
                if (moduleAudit == null) throw new TenantLifecycleFenceException("资产附件解除审计不可用");
                audit = moduleAudit.beginAsset(scope, UNLINK_ACTION, ATTACHMENT_TARGET,
                    Long.toString(attachment.attachmentId()));
            }
            // 仅移除当前关联。原件保留，成功审计记录原关系及可恢复的逻辑对象版本。
            repository.delete(scope, tenantCode, assetId, attachmentId);
            if (repository.findById(scope, tenantCode, attachmentId).isPresent()) {
                throw new TenantLifecycleFenceException("资产附件解除结果与存储不一致");
            }
            if (audit != null) {
                audit.appendAssetAttachmentChange(new AttachmentAuditProof(scope, attachment, false));
            }
        }
    }

    private AssetAttachment requireAttachment(AssetBusinessScope scope, String tenantCode, long assetId, long attachmentId) {
        return repository.findById(scope, tenantCode, assetId, attachmentId)
            .orElseThrow(() -> new BusinessException(4624, "该资产附件不存在", HttpStatus.NOT_FOUND));
    }

    /** 只在固定表附件写入已核实后签发，不携带文件名、路径或内容。 */
    public static final class AttachmentAuditProof {
        private final AssetBusinessScope sourceScope;
        private final String targetCode, beforeSnapshot, afterSnapshot;
        private final boolean uploaded;
        private boolean claimed;

        private AttachmentAuditProof(AssetBusinessScope scope, AssetAttachment attachment, boolean uploaded) {
            scope.checkCurrentAction();
            if (attachment.attachmentId() <= 0 || attachment.assetId() <= 0
                || !scope.getTenantCode().equals(attachment.tenantCode())) {
                throw new TenantLifecycleFenceException("资产附件审计来源与实际记录不一致");
            }
            sourceScope = scope;
            targetCode = Long.toString(attachment.attachmentId());
            beforeSnapshot = uploaded ? "{}" : attachmentAuditSnapshot(attachment, true);
            afterSnapshot = attachmentAuditSnapshot(attachment, uploaded);
            this.uploaded = uploaded;
        }

        public AssetBusinessScope sourceScope() { return sourceScope; }
        public String beforeSnapshot() { return beforeSnapshot; }
        public String afterSnapshot() { return afterSnapshot; }

        public boolean matches(String actionType, String targetType, String targetCode) {
            return (uploaded ? UPLOAD_ACTION : UNLINK_ACTION).equals(actionType)
                && ATTACHMENT_TARGET.equals(targetType) && this.targetCode.equals(targetCode);
        }

        public AuditEventIdentity claimAuditSource() {
            sourceScope.checkCurrentAction();
            if (claimed) throw new TenantLifecycleFenceException("资产附件审计来源已使用");
            claimed = true;
            return new AuditEventIdentity(uploaded ? "asset.attachment-uploaded.v1" : "asset.attachment-unlinked.v1",
                targetCode, null);
        }
    }

    private static String attachmentAuditSnapshot(AssetAttachment attachment, boolean linked) {
        var snapshot = AUDIT_JSON.createObjectNode()
            .put("assetId", Long.toString(attachment.assetId()))
            .put("attachmentId", Long.toString(attachment.attachmentId()))
            .put("linked", linked);
        String objectReference = AssetAttachmentContent.recoveryReference(attachment);
        if (objectReference != null) {
            snapshot.put("objectRef", objectReference).put("fileSize", attachment.fileSize())
                .put("contentType", attachment.contentType());
        }
        return snapshot.toString();
    }

    private FixedAsset requireAsset(AssetBusinessScope scope, String tenantCode, long assetId) {
        FixedAsset asset = assetRepository.findById(scope, tenantCode, assetId)
            .orElseThrow(() -> new BusinessException(4615, "资产卡片不存在", HttpStatus.NOT_FOUND));
        if (!asset.tenantCode().equals(tenantCode)) {
            throw new BusinessException(4616, "不能访问其他企业的资产卡片", HttpStatus.FORBIDDEN);
        }
        return asset;
    }

    private AssetBusinessScope assetScope(String tenantCode, AssetBusinessAction action) {
        if (routes == null) return null;
        if (action == AssetBusinessAction.ATTACHMENT_VIEW) return routes.currentAssetBusiness(tenantCode, action);
        var route = routes.currentExclusiveWrite();
        if (!tenantCode.equals(route.getTenantCode())) {
            throw new TenantLifecycleFenceException("附件写入企业与当前身份不一致");
        }
        return routes.currentAssetBusiness(route, action);
    }

}
