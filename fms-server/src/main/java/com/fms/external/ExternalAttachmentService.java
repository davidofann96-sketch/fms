package com.fms.external;

import com.fms.tenant.TenantLifecycleWriteGuard;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
public class ExternalAttachmentService {
    private static final Logger log = LoggerFactory.getLogger(ExternalAttachmentService.class);
    private static final long MAX_FILE_SIZE = 20L * 1024 * 1024;
    private static final long MAX_TOTAL_SIZE = 100L * 1024 * 1024;
    private static final int MAX_ATTACHMENT_COUNT = 20;
    private static final DateTimeFormatter DATE_PATH = DateTimeFormatter.ofPattern("yyyy/MM/dd")
        .withZone(ZoneOffset.UTC);
    private final ExternalAttachmentRepository repository;
    private final AttachmentObjectStore objectStore;
    private final AttachmentScanner scanner;
    private final Clock clock;
    private final TenantLifecycleWriteGuard lifecycleWriteGuard;

    ExternalAttachmentService(
        ExternalAttachmentRepository repository,
        AttachmentObjectStore objectStore,
        AttachmentScanner scanner,
        Clock clock,
        TenantLifecycleWriteGuard lifecycleWriteGuard
    ) {
        this.repository = repository;
        this.objectStore = objectStore;
        this.scanner = scanner;
        this.clock = clock;
        this.lifecycleWriteGuard = lifecycleWriteGuard;
    }

    @Autowired
    ExternalAttachmentService(
        ExternalAttachmentRepository repository,
        AttachmentObjectStore objectStore,
        AttachmentScanner scanner,
        TenantLifecycleWriteGuard lifecycleWriteGuard
    ) {
        this(repository, objectStore, scanner, Clock.systemUTC(), lifecycleWriteGuard);
    }

    ExternalAttachmentService(
        ExternalAttachmentRepository repository,
        AttachmentObjectStore objectStore,
        AttachmentScanner scanner
    ) {
        this(repository, objectStore, scanner, Clock.systemUTC(), null);
    }

    /**
     * 保留非 Spring 单元测试的最小构造兼容；生产 Bean 必须走带生命周期守卫的构造器。
     */
    ExternalAttachmentService(
        ExternalAttachmentRepository repository,
        AttachmentObjectStore objectStore,
        AttachmentScanner scanner,
        Clock clock
    ) {
        this(repository, objectStore, scanner, clock, null);
    }

    @Transactional
    ExternalAttachmentRecord upload(
        String tenantCode,
        String sourceCode,
        String originalName,
        String declaredContentType,
        byte[] content
    ) {
        requireScope(tenantCode, sourceCode);
        if (originalName == null || originalName.isBlank() || content == null || content.length == 0) {
            throw new IllegalArgumentException("附件名称和内容不能为空");
        }
        if (content.length > MAX_FILE_SIZE) {
            throw new IllegalArgumentException("单个附件不能超过 20MB");
        }
        String detected = detectContentType(originalName, content);
        if (declaredContentType == null || !compatible(declaredContentType, detected)) {
            throw new IllegalArgumentException("附件声明类型与真实类型不一致");
        }
        String extension = extension(originalName);
        String attachmentId = UUID.randomUUID().toString();
        String safeName = attachmentId + "." + extension;
        Instant uploadedAt = clock.instant();
        String objectKey = tenantCode + "/" + sourceCode + "/" + DATE_PATH.format(uploadedAt) + "/" + safeName;
        String sha256 = sha256(content);
        ExternalAttachmentRecord uploading = new ExternalAttachmentRecord(
            attachmentId, tenantCode, sourceCode, originalName.trim(), safeName, detected,
            content.length, sha256, objectKey, ExternalAttachmentStatus.SCANNING,
            uploadedAt, null
        );
        lockForWrite(tenantCode);
        UploadRollback rollback = new UploadRollback(uploading);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(rollback);
        } else if (lifecycleWriteGuard != null) {
            throw new IllegalStateException("附件上传事务状态不可核");
        }
        ExternalAttachmentRecord persisted = repository.save(uploading.withStatus(ExternalAttachmentStatus.UPLOADING));
        try {
            objectStore.put(objectKey, content);
            rollback.objectWritten = true;
        } catch (RuntimeException failure) {
            try {
                repository.save(persisted.withStatus(ExternalAttachmentStatus.UPLOAD_FAILED));
            } catch (RuntimeException ignored) {
                log.warn("External attachment upload failure state could not be saved, attachmentId={}, outcome=UPLOAD_FAILURE_STATE_FAILED",
                    attachmentId);
            }
            log.warn("External attachment upload failed, attachmentId={}, outcome=OBJECT_PUT_FAILED", attachmentId);
            throw failure;
        }
        try {
            return repository.save(persisted.withStatus(ExternalAttachmentStatus.SCANNING));
        } catch (RuntimeException failure) {
            log.warn("External attachment upload metadata finalize failed, attachmentId={}, outcome=METADATA_FINALIZE_FAILED",
                attachmentId);
            throw failure;
        }
    }

    private final class UploadRollback implements TransactionSynchronization {
        private final ExternalAttachmentRecord attachment;
        private boolean objectWritten;

        private UploadRollback(ExternalAttachmentRecord attachment) {
            this.attachment = attachment;
        }

        @Override
        public void afterCompletion(int status) {
            if (!objectWritten || status != STATUS_ROLLED_BACK) {
                return;
            }
            try {
                var stored = objectStore.inspectIfExists(attachment.objectKey());
                if (stored.isEmpty()) {
                    return;
                }
                var object = stored.get();
                if (object.size() == attachment.size() && attachment.sha256().equals(object.sha256())
                    && objectStore.deleteIfMatches(attachment.objectKey(), object.version(), object.size(),
                        object.sha256(), object.metadataDigest())) {
                    return;
                }
                log.warn("External attachment rollback object could not be matched, attachmentId={}",
                    attachment.attachmentId());
            } catch (RuntimeException failure) {
                log.warn("External attachment rollback object cleanup failed, attachmentId={}",
                    attachment.attachmentId());
            }
        }
    }

    @Transactional
    ExternalAttachmentRecord scan(String attachmentId) {
        ExternalAttachmentRecord record = require(attachmentId);
        lockForWrite(record.tenantCode());
        if (record.status() == ExternalAttachmentStatus.AVAILABLE || record.status() == ExternalAttachmentStatus.LINKED) {
            return record;
        }
        if (record.status() == ExternalAttachmentStatus.QUARANTINED) {
            throw new IllegalStateException("附件已隔离");
        }
        if (record.status() == ExternalAttachmentStatus.UPLOAD_FAILED) {
            throw new IllegalStateException("附件对象写入失败，禁止扫描");
        }
        byte[] content = readVerifiedContent(record);
        AttachmentScanner.ScanResult result;
        try {
            result = scanner.scan(record.objectKey(), content);
        } finally {
            Arrays.fill(content, (byte) 0);
        }
        if (result == AttachmentScanner.ScanResult.UNAVAILABLE) {
            throw new IllegalStateException("附件扫描服务不可用，已失败关闭");
        }
        ExternalAttachmentRecord saved = repository.save(record.withStatus(
            result == AttachmentScanner.ScanResult.CLEAN
                ? ExternalAttachmentStatus.AVAILABLE
                : ExternalAttachmentStatus.QUARANTINED
        ));
        if (saved.status() == ExternalAttachmentStatus.QUARANTINED) {
            throw new IllegalStateException("附件检测为恶意内容并已隔离");
        }
        return saved;
    }

    List<ExternalAttachmentRecord> requireAvailable(List<String> ids, String tenantCode, String sourceCode) {
        requireScope(tenantCode, sourceCode);
        List<String> safeIds = ids == null ? List.of() : List.copyOf(ids);
        if (safeIds.size() > MAX_ATTACHMENT_COUNT || new HashSet<>(safeIds).size() != safeIds.size()) {
            throw new IllegalArgumentException("单据附件最多 20 个且不能重复");
        }
        List<ExternalAttachmentRecord> records = new ArrayList<>();
        long totalSize = 0;
        for (String id : safeIds) {
            ExternalAttachmentRecord record = require(id);
            authorize(record, tenantCode, sourceCode);
            if (record.status() != ExternalAttachmentStatus.AVAILABLE &&
                record.status() != ExternalAttachmentStatus.LINKED) {
                throw new IllegalStateException("附件扫描尚未完成或不可用");
            }
            totalSize = Math.addExact(totalSize, record.size());
            records.add(record);
        }
        if (totalSize > MAX_TOTAL_SIZE) {
            throw new IllegalArgumentException("单据附件合计不能超过 100MB");
        }
        return List.copyOf(records);
    }

    @Transactional
    List<ExternalAttachmentRecord> link(List<String> ids, String tenantCode, String sourceCode, long documentVersionId) {
        if (documentVersionId <= 0) {
            throw new IllegalArgumentException("单据版本不能为空");
        }
        requireScope(tenantCode, sourceCode);
        List<String> safeIds = ids == null ? List.of() : List.copyOf(ids);
        if (safeIds.isEmpty()) {
            return List.of();
        }
        lockForWrite(tenantCode);
        return requireAvailable(safeIds, tenantCode, sourceCode).stream().map(record -> {
            if (record.documentVersionId() != null && record.documentVersionId() != documentVersionId) {
                throw new IllegalStateException("已关联附件不能改绑到其他单据版本");
            }
            if (record.documentVersionId() != null) return record;
            if (repository.linkIfAvailable(record.attachmentId(), documentVersionId)) {
                return repository.find(record.attachmentId()).orElseThrow(
                    () -> new IllegalStateException("附件关联后记录不存在")
                );
            }
            ExternalAttachmentRecord observed = repository.find(record.attachmentId()).orElse(null);
            if (observed != null && observed.documentVersionId() != null
                && observed.documentVersionId() == documentVersionId) {
                return observed;
            }
            throw new IllegalStateException("附件已被清理或正在清理");
        }).toList();
    }

    byte[] download(String attachmentId, String tenantCode, String sourceCode) {
        return downloadFile(attachmentId, tenantCode, sourceCode).content();
    }

    DownloadFile downloadFile(String attachmentId, String tenantCode, String sourceCode) {
        ExternalAttachmentRecord beforeRead = requireDownloadable(attachmentId, tenantCode, sourceCode);
        byte[] content = readVerifiedContent(beforeRead);
        try {
            ExternalAttachmentRecord current = requireDownloadable(attachmentId, tenantCode, sourceCode);
            if (!beforeRead.objectKey().equals(current.objectKey()) || beforeRead.size() != current.size()
                || !beforeRead.sha256().equalsIgnoreCase(current.sha256())) {
                throw new IllegalStateException("附件文件引用已变更，请重新下载");
            }
            return new DownloadFile(current.originalName(), current.contentType(), content);
        } catch (RuntimeException failure) {
            Arrays.fill(content, (byte) 0);
            throw failure;
        }
    }

    ExternalAttachmentRecord detail(String attachmentId, String tenantCode, String sourceCode) {
        ExternalAttachmentRecord record = require(attachmentId);
        authorize(record, tenantCode, sourceCode);
        return record;
    }

    private ExternalAttachmentRecord requireDownloadable(String attachmentId, String tenantCode, String sourceCode) {
        ExternalAttachmentRecord record = detail(attachmentId, tenantCode, sourceCode);
        if (record.status() != ExternalAttachmentStatus.AVAILABLE &&
            record.status() != ExternalAttachmentStatus.LINKED) {
            throw new IllegalStateException("附件扫描尚未完成或不可下载");
        }
        return record;
    }

    private byte[] readVerifiedContent(ExternalAttachmentRecord record) {
        if (record.size() <= 0 || record.size() > MAX_FILE_SIZE) {
            throw new IllegalStateException("附件对象长度记录不合法");
        }
        byte[] content = objectStore.read(record.objectKey(), Math.toIntExact(record.size()));
        if (!sha256(content).equalsIgnoreCase(record.sha256())) {
            Arrays.fill(content, (byte) 0);
            throw new IllegalStateException("附件对象与原文件记录不一致");
        }
        return content;
    }

    record DownloadFile(String originalName, String contentType, byte[] content) {
        @Override
        public String toString() {
            return "DownloadFile";
        }
    }

    private void lockForWrite(String tenantCode) {
        if (lifecycleWriteGuard != null) {
            lifecycleWriteGuard.lockForEnabledTenant(tenantCode);
        }
    }

    private ExternalAttachmentRecord require(String attachmentId) {
        return repository.find(attachmentId)
            .orElseThrow(() -> new IllegalArgumentException("附件不存在"));
    }

    private void authorize(ExternalAttachmentRecord record, String tenantCode, String sourceCode) {
        if (!record.tenantCode().equals(tenantCode) || !record.sourceCode().equals(sourceCode)) {
            throw new SecurityException("无权访问其他企业或来源的附件");
        }
    }

    private void requireScope(String tenantCode, String sourceCode) {
        if (tenantCode == null || !tenantCode.matches("^[A-Za-z0-9_-]{1,32}$") ||
            sourceCode == null || !sourceCode.matches("^[A-Za-z0-9_-]{1,32}$")) {
            throw new IllegalArgumentException("附件企业或来源范围不合法");
        }
    }

    public static String detectContentType(String originalName, byte[] content) {
        String extension = extension(originalName);
        if (startsWith(content, "%PDF-".getBytes(StandardCharsets.US_ASCII)) && extension.equals("pdf")) {
            return "application/pdf";
        }
        if (content.length >= 3 && (content[0] & 0xff) == 0xff && (content[1] & 0xff) == 0xd8 &&
            (content[2] & 0xff) == 0xff && (extension.equals("jpg") || extension.equals("jpeg"))) {
            return "image/jpeg";
        }
        byte[] png = new byte[]{(byte) 0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a};
        if (startsWith(content, png) && extension.equals("png")) {
            return "image/png";
        }
        String prefix = new String(content, 0, Math.min(content.length, 512), StandardCharsets.UTF_8)
            .replace("\uFEFF", "").stripLeading();
        if (prefix.startsWith("<") && extension.equals("xml")) {
            return "application/xml";
        }
        if ((extension.equals("xlsx") || extension.equals("ofd")) && isAllowedOfficeZip(content, extension)) {
            return extension.equals("xlsx")
                ? "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
                : "application/ofd";
        }
        throw new IllegalArgumentException("附件扩展名、魔数或真实类型不允许");
    }

    private static boolean isAllowedOfficeZip(byte[] content, String extension) {
        boolean contentTypes = false;
        boolean workbook = false;
        boolean ofd = false;
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(content))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                String name = entry.getName().replace('\\', '/');
                if (name.equalsIgnoreCase("xl/vbaProject.bin") || name.endsWith(".exe") || name.endsWith(".js")) {
                    return false;
                }
                contentTypes |= name.equals("[Content_Types].xml");
                workbook |= name.equals("xl/workbook.xml");
                ofd |= name.equals("OFD.xml");
            }
        } catch (IOException exception) {
            return false;
        }
        return extension.equals("xlsx") ? contentTypes && workbook : ofd;
    }

    private boolean compatible(String declared, String detected) {
        String normalized = declared.trim().toLowerCase(Locale.ROOT);
        return normalized.equals(detected) ||
            detected.equals("application/xml") && (normalized.equals("text/xml") || normalized.equals("application/xml"));
    }

    private static String extension(String originalName) {
        int dot = originalName.lastIndexOf('.');
        if (dot < 1 || dot == originalName.length() - 1) {
            throw new IllegalArgumentException("附件类型扩展名不允许");
        }
        String extension = originalName.substring(dot + 1).toLowerCase(Locale.ROOT);
        if (!Set.of("pdf", "ofd", "jpg", "jpeg", "png", "xml", "xlsx").contains(extension)) {
            throw new IllegalArgumentException("附件类型扩展名不允许");
        }
        return extension;
    }

    private static boolean startsWith(byte[] value, byte[] prefix) {
        if (value.length < prefix.length) {
            return false;
        }
        for (int index = 0; index < prefix.length; index++) {
            if (value[index] != prefix[index]) {
                return false;
            }
        }
        return true;
    }

    private String sha256(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 不可用", exception);
        }
    }
}
