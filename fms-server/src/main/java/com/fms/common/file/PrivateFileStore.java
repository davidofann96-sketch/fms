package com.fms.common.file;

import com.fms.auth.CurrentTenantMemberReader;
import com.fms.auth.PrimaryTransactionContexts;
import com.fms.common.exception.BusinessException;
import com.fms.security.JwtUserPrincipal;
import com.fms.security.PermissionService;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.DateTimeException;
import java.time.Instant;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Objects;
import java.util.UUID;
import java.util.function.LongFunction;
import java.util.function.ToLongFunction;
import org.mybatis.spring.SqlSessionTemplate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 私有正文与引用存储。业务方确认原请求、发布结果并执行当前对象和字段授权。 */
@Service
public class PrivateFileStore {
    private static final Logger LOG = LoggerFactory.getLogger(PrivateFileStore.class);
    private static final int FORMAT_VERSION = 1;
    private static final String VOUCHER_ATTACHMENT = "VOUCHER_ATTACHMENT";
    private static final Instant PERMANENT_ATTACHMENT = Instant.MAX;
    private final Path root;
    private final CurrentTenantMemberReader currentMembers;
    private final PermissionService permissions;
    private final PrimaryTransactionContexts transactions;
    private final SqlSessionTemplate sessions;

    public PrivateFileStore(@Value("${fms.files.private-root:${FMS_FILES_PRIVATE_ROOT:}}") String configuredRoot,
            CurrentTenantMemberReader currentMembers, PermissionService permissions,
            PrimaryTransactionContexts transactions, SqlSessionTemplate sessions) {
        this.root = configuredRoot.isBlank() ? null : Path.of(configuredRoot).toAbsolutePath().normalize();
        this.currentMembers = currentMembers;
        this.permissions = permissions;
        this.transactions = transactions;
        this.sessions = sessions;
    }

    /** 业务方在写入前保留同一请求的文件引用，供结果不明时按原身份核对。 */
    public Reference describe(long tenantId, String ownerCode, String ownerId, UUID fileRef,
            Instant expiresAt, byte[] content, int maxBytes) {
        if (VOUCHER_ATTACHMENT.equals(ownerCode)) {
            throw new IllegalArgumentException("凭证附件须使用长期原件引用");
        }
        return describeReference(tenantId, ownerCode, ownerId, fileRef, expiresAt, content, maxBytes);
    }

    /** 原件绑定已核凭证永久编号占用ID，由业务方在发布及读取时核验实际关系。 */
    public Reference describeVoucherAttachment(long tenantId, String reservationId, UUID fileRef,
            byte[] content, int maxBytes) {
        return describeReference(tenantId, VOUCHER_ATTACHMENT, reservationId, fileRef, PERMANENT_ATTACHMENT,
            content, maxBytes);
    }

    private static Reference describeReference(long tenantId, String ownerCode, String ownerId, UUID fileRef,
            Instant expiresAt, byte[] content, int maxBytes) {
        Objects.requireNonNull(content);
        requireSize(content.length, maxBytes);
        Reference reference = new Reference(tenantId, ownerCode, ownerId, fileRef, expiresAt,
            content.length, sha256(content));
        requireLive(reference);
        return reference;
    }

    /** 业务方重核并锁定原请求，在同一主事务发布已核引用及来源审计。 */
    @Transactional(propagation = Propagation.MANDATORY, rollbackFor = IOException.class)
    public Reference publish(String action, Reference reference, byte[] content, int maxBytes,
            LongFunction<Reference> requireCurrentObjectWrite, ToLongFunction<Reference> publishWithAudit)
            throws IOException {
        try (var transaction = transactions.requireCurrent()) {
            requireWritableTransaction();
            transaction.assertBound(sessions.getConnection());
            JwtUserPrincipal principal = requireHomePrincipal(action);
            requireOriginalReference(principal, action, reference, requireCurrentObjectWrite);
            transaction.assertBound(sessions.getConnection());
            writeNew(reference, content, maxBytes);
            requireOriginalReference(principal, action, reference, requireCurrentObjectWrite);
            transaction.assertBound(sessions.getConnection());
            requireAudit(publishWithAudit.applyAsLong(reference));
            transaction.assertBound(sessions.getConnection());
            requireSamePrincipal(principal);
            requireLive(reference);
            return reference;
        }
    }

    /** 引用和正文一起写完并刷盘后，业务方才可在自己的事务发布结果。已有文件不覆盖。 */
    private void writeNew(Reference reference, byte[] content, int maxBytes) throws IOException {
        Objects.requireNonNull(content);
        requireSize(content.length, maxBytes);
        requireLive(reference);
        byte[] snapshot = content.clone();
        Path staging = null;
        try {
            requireMatchingContent(reference, snapshot);
            Path target = PrivateFilePaths.forCreation(requireRoot(), storageKey(reference));
            staging = Files.createTempFile(target.getParent(), ".pending-", ".bin");
            try (FileChannel output = FileChannel.open(staging, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
                var data = new DataOutputStream(Channels.newOutputStream(output));
                writeReference(data, reference);
                data.write(snapshot);
                data.flush();
                output.force(true);
            }
            requireLive(reference);
            // 同目录内发布已关闭的完整正文。目标已存在时由文件系统拒绝，既有版本不覆盖。
            try {
                Files.createLink(target, staging);
            } catch (FileAlreadyExistsException collision) {
                if (!hasMatchingContent(reference, maxBytes)) {
                    throw collision;
                }
            }
        } finally {
            Arrays.fill(snapshot, (byte) 0);
            if (staging != null) {
                try {
                    Files.deleteIfExists(staging);
                } catch (IOException | SecurityException cleanupFailure) {
                    LOG.warn("私有文件暂存清理失败");
                }
            }
        }
    }

    /** 原请求的授权回查。结果只说明正文状态，原业务是否提交由业务记录确认。 */
    @Transactional(propagation = Propagation.MANDATORY, rollbackFor = IOException.class)
    public boolean confirmsStoredContent(String action, Reference original, int maxBytes,
            LongFunction<Reference> requireOriginalRequest) throws IOException {
        try (var transaction = transactions.requireCurrent()) {
            transaction.assertBound(sessions.getConnection());
            JwtUserPrincipal principal = requireHomePrincipal(action);
            requireOriginalReference(principal, action, original, requireOriginalRequest);
            transaction.assertBound(sessions.getConnection());
            boolean present = hasMatchingContent(original, maxBytes);
            requireOriginalReference(principal, action, original, requireOriginalRequest);
            transaction.assertBound(sessions.getConnection());
            return present;
        }
    }

    /** 仅核正文是否与原引用相符。缺少正文不证明原业务请求未受理或可重新执行。 */
    private boolean hasMatchingContent(Reference reference, int maxBytes) throws IOException {
        try {
            byte[] content = readMatchingContent(reference, maxBytes);
            Arrays.fill(content, (byte) 0);
            return true;
        } catch (NoSuchFileException missing) {
            return false;
        }
    }

    /** 业务方重核已发布引用及对象字段资格，追加同一主事务的下载审计后才交付正文。 */
    @Transactional(propagation = Propagation.MANDATORY, rollbackFor = IOException.class)
    public byte[] download(String action, String ownerCode, String ownerId, UUID requestedRef,
            int maxBytes, LongFunction<Reference> requireCurrentObject, ToLongFunction<Reference> appendDownloadAudit)
            throws IOException {
        byte[] content = null;
        boolean deliver = false;
        try (var transaction = transactions.requireCurrent()) {
            requireWritableTransaction();
            transaction.assertBound(sessions.getConnection());
            JwtUserPrincipal principal = requireHomePrincipal(action);
            requireVoucherAttachmentAction(ownerCode, action, "voucher:view");
            long tenantId = requireCurrentHomeAction(principal, action);
            Reference beforeRead = requireCurrentObject.apply(tenantId);
            requireSamePrincipal(principal);
            requireScope(beforeRead, tenantId, ownerCode, ownerId, requestedRef);
            requireLive(beforeRead);
            transaction.assertBound(sessions.getConnection());
            content = readMatchingContent(beforeRead, maxBytes);
            long currentTenantId = requireCurrentHomeAction(principal, action);
            if (currentTenantId != tenantId) {
                throw new BusinessException(3001, "无操作权限", HttpStatus.FORBIDDEN);
            }
            Reference current = requireCurrentObject.apply(currentTenantId);
            requireSamePrincipal(principal);
            if (!beforeRead.equals(current)) {
                throw new BusinessException(3001, "文件引用或当前下载资格已变化", HttpStatus.FORBIDDEN);
            }
            requireLive(current);
            transaction.assertBound(sessions.getConnection());
            requireAudit(appendDownloadAudit.applyAsLong(current));
            transaction.assertBound(sessions.getConnection());
            requireSamePrincipal(principal);
            requireLive(current);
            deliver = true;
            return content;
        } finally {
            if (!deliver && content != null) {
                Arrays.fill(content, (byte) 0);
            }
        }
    }

    private static void requireWritableTransaction() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly()) {
            throw new IllegalStateException("文件交付要求能够提交来源审计的主事务");
        }
    }

    private static void requireAudit(long eventId) {
        if (eventId <= 0) {
            throw new IllegalStateException("文件交付缺少来源审计记录");
        }
    }

    private JwtUserPrincipal requireHomePrincipal(String action) {
        if (action == null || action.isBlank()) {
            throw new IllegalArgumentException("私有文件操作缺少业务动作");
        }
        JwtUserPrincipal principal = permissions.currentPrincipal();
        if (principal.isCrossTenant() || "system".equalsIgnoreCase(principal.homeTenantCode())
                || !Objects.equals(principal.homeTenantCode(), principal.tenantCode())) {
            throw new BusinessException(3001, "无操作权限", HttpStatus.FORBIDDEN);
        }
        return principal;
    }

    private long requireCurrentHomeAction(JwtUserPrincipal principal, String action) {
        requireSamePrincipal(principal);
        permissions.requireCurrentHomeAction(action, principal.homeTenantCode());
        try {
            return currentMembers.requireCurrentHomeMember().getTenantId();
        } catch (CurrentTenantMemberReader.MembershipRevokedException revoked) {
            throw new BusinessException(401, "登录已失效，请重新登录", HttpStatus.UNAUTHORIZED);
        }
    }

    private void requireOriginalReference(JwtUserPrincipal principal, String action, Reference reference,
            LongFunction<Reference> requireCurrentReference) {
        if (reference != null) {
            requireVoucherAttachmentAction(reference.ownerCode(), action, "voucher:edit");
        }
        long tenantId = requireCurrentHomeAction(principal, action);
        if (reference == null || reference.tenantId() != tenantId
                || !reference.equals(requireCurrentReference.apply(tenantId))) {
            throw new BusinessException(3001, "无权访问该文件", HttpStatus.FORBIDDEN);
        }
        requireSamePrincipal(principal);
    }

    private static void requireVoucherAttachmentAction(String ownerCode, String action, String requiredAction) {
        if (VOUCHER_ATTACHMENT.equals(ownerCode) && !requiredAction.equals(action)) {
            throw new BusinessException(3001, "无操作权限", HttpStatus.FORBIDDEN);
        }
    }

    private void requireSamePrincipal(JwtUserPrincipal principal) {
        if (permissions.currentPrincipal() != principal) {
            throw new BusinessException(3001, "无操作权限", HttpStatus.FORBIDDEN);
        }
    }

    private byte[] readMatchingContent(Reference reference, int maxBytes) throws IOException {
        requireSize(reference.size(), maxBytes);
        byte[] content = null;
        boolean verified = false;
        try {
            try (DataInputStream input = openStoredFile(reference)) {
                if (!reference.equals(readReference(input))) {
                    throw new IOException("私有文件与原引用不一致");
                }
                content = new byte[reference.size()];
                input.readFully(content);
                if (input.read() != -1) {
                    throw new IOException("私有文件超过原引用登记长度");
                }
                requireMatchingContent(reference, content);
            }
            verified = true;
            return content;
        } finally {
            if (!verified && content != null) {
                Arrays.fill(content, (byte) 0);
            }
        }
    }

    private DataInputStream openStoredFile(Reference reference) throws IOException {
        Path file = PrivateFilePaths.existingFile(requireRoot(), storageKey(reference));
        return new DataInputStream(Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS));
    }

    private static void writeReference(DataOutputStream data, Reference reference) throws IOException {
        data.writeInt(FORMAT_VERSION);
        data.writeLong(reference.tenantId());
        data.writeUTF(reference.ownerCode());
        data.writeUTF(reference.ownerId());
        data.writeLong(reference.fileRef().getMostSignificantBits());
        data.writeLong(reference.fileRef().getLeastSignificantBits());
        data.writeLong(reference.expiresAt().getEpochSecond());
        data.writeInt(reference.expiresAt().getNano());
        data.writeInt(reference.size());
        data.writeUTF(reference.sha256());
    }

    private static Reference readReference(DataInputStream data) throws IOException {
        if (data.readInt() != FORMAT_VERSION) {
            throw new IOException("私有文件引用格式不可识别");
        }
        try {
            long tenantId = data.readLong();
            String ownerCode = data.readUTF();
            String ownerId = data.readUTF();
            UUID fileRef = new UUID(data.readLong(), data.readLong());
            long seconds = data.readLong();
            int nanos = data.readInt();
            if (nanos < 0 || nanos > 999_999_999) {
                throw new IOException("私有文件引用期限格式损坏");
            }
            return new Reference(tenantId, ownerCode, ownerId, fileRef, Instant.ofEpochSecond(seconds, nanos),
                data.readInt(), data.readUTF());
        } catch (IllegalArgumentException | DateTimeException malformed) {
            throw new IOException("私有文件引用格式损坏", malformed);
        }
    }

    private Path requireRoot() {
        if (root == null) {
            throw new IllegalStateException("私有文件存储未配置");
        }
        return root;
    }

    private static String storageKey(Reference reference) {
        if (VOUCHER_ATTACHMENT.equals(reference.ownerCode())) {
            return reference.tenantId() + "/voucher-attachments/" + reference.fileRef();
        }
        return reference.tenantId() + "/" + reference.fileRef();
    }

    private static void requireScope(Reference reference, long tenantId, String ownerCode, String ownerId, UUID fileRef) {
        if (reference == null || reference.tenantId() != tenantId || !reference.ownerCode().equals(ownerCode)
                || !reference.ownerId().equals(ownerId) || !reference.fileRef().equals(fileRef)) {
            throw new BusinessException(3001, "无权访问该文件", HttpStatus.FORBIDDEN);
        }
    }

    private static void requireLive(Reference reference) {
        if (!PERMANENT_ATTACHMENT.equals(reference.expiresAt()) && !Instant.now().isBefore(reference.expiresAt())) {
            throw new BusinessException(1101, "文件引用已过期", HttpStatus.GONE);
        }
    }

    private static void requireSize(int size, int maxBytes) {
        if (size <= 0 || size > maxBytes) {
            throw new IllegalArgumentException("文件超出当前允许的大小范围");
        }
    }

    private static void requireMatchingContent(Reference reference, byte[] content) throws IOException {
        if (content.length != reference.size() || !sha256(content).equals(reference.sha256())) {
            throw new IOException("私有文件正文与原引用不一致");
        }
    }

    private static String sha256(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 不可用", impossible);
        }
    }

    /** 服务端保留的完整引用。客户端仅使用业务入口及不透明的 fileRef。 */
    public record Reference(long tenantId, String ownerCode, String ownerId, UUID fileRef,
                            Instant expiresAt, int size, String sha256) {
        public Reference {
            if (tenantId <= 0 || ownerCode == null || ownerCode.isBlank() || ownerId == null || ownerId.isBlank()
                    || fileRef == null || expiresAt == null || size <= 0
                    || sha256 == null || !sha256.matches("[0-9a-f]{64}")) {
                throw new IllegalArgumentException("私有文件引用不合法");
            }
            boolean voucherAttachment = VOUCHER_ATTACHMENT.equals(ownerCode);
            if (voucherAttachment != PERMANENT_ATTACHMENT.equals(expiresAt)) {
                throw new IllegalArgumentException("私有文件保管方式不合法");
            }
            if (voucherAttachment) {
                long reservationId;
                try {
                    reservationId = Long.parseLong(ownerId);
                } catch (NumberFormatException invalid) {
                    throw new IllegalArgumentException("凭证编号占用ID不合法");
                }
                if (reservationId <= 0 || !Long.toString(reservationId).equals(ownerId)) {
                    throw new IllegalArgumentException("凭证编号占用ID不合法");
                }
            }
        }

        @Override
        public String toString() {
            return "PrivateFileStore.Reference";
        }
    }
}
