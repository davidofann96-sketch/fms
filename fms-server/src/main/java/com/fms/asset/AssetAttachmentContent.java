package com.fms.asset;

import static com.fms.asset.FixedAssetAttachmentService.MAX_FILE_SIZE;

import com.fms.common.exception.BusinessException;
import com.fms.common.file.PrivateFilePaths;
import com.fms.external.ExternalAttachmentService;
import com.fms.tenant.TenantCodeValidator;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;

/** 资产附件字节与持久引用的绑定，资产权限及关联由调用方在业务范围内核定。 */
final class AssetAttachmentContent {
    private static final Logger LOG = LoggerFactory.getLogger(AssetAttachmentContent.class);
    private static final int SHA256_LENGTH = 64;
    private static final int REFERENCE_LENGTH = 36 + 1 + SHA256_LENGTH;
    private static final Pattern REFERENCE = Pattern.compile(
        "[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}-[0-9a-f]{64}"
    );

    private AssetAttachmentContent() {
    }

    static Stored store(Path root, String tenantCode, long assetId, String fileName, byte[] content) {
        if (content == null || content.length == 0) {
            throw new BusinessException(4620, "附件不能为空", HttpStatus.BAD_REQUEST);
        }
        if (content.length > MAX_FILE_SIZE) {
            throw new BusinessException(4621, "单个附件不能超过 10MB", HttpStatus.BAD_REQUEST);
        }

        byte[] snapshot = content.clone();
        Path staging = null;
        try {
            String name = safeFileName(fileName);
            String contentType = ExternalAttachmentService.detectContentType(name, snapshot);
            String sha256 = HexFormat.of().formatHex(sha256Digest().digest(snapshot));
            String storageKey = keyPrefix(tenantCode, assetId) + UUID.randomUUID() + "-" + sha256;
            Path target = PrivateFilePaths.forCreation(root, storageKey);
            staging = Files.createTempFile(target.getParent(), ".pending-asset-", ".tmp");
            writeAndVerify(staging, snapshot, sha256);

            // 同目录发布已刷盘、回读通过的完整原件。目标已存在时独占创建失败，保留原对象。
            Files.createLink(target, staging);
            return new Stored(name, storageKey, contentType, snapshot.length);
        } catch (IllegalArgumentException invalid) {
            throw new BusinessException(4622, "附件名称、类型或资产范围不合法", HttpStatus.BAD_REQUEST);
        } catch (IOException | UnsupportedOperationException | SecurityException unavailable) {
            throw new BusinessException(4623, "附件保存失败", HttpStatus.INTERNAL_SERVER_ERROR);
        } finally {
            Arrays.fill(snapshot, (byte) 0);
            if (staging != null) {
                try {
                    Files.deleteIfExists(staging);
                } catch (IOException | SecurityException unavailable) {
                    LOG.warn("资产附件暂存清理未完成");
                }
            }
        }
    }

    static byte[] readVerified(Path root, String tenantCode, long assetId, AssetAttachment attachment) {
        if (attachment == null || tenantCode == null || !tenantCode.equals(attachment.tenantCode())
            || attachment.assetId() != assetId || attachment.fileSize() <= 0 || attachment.fileSize() > MAX_FILE_SIZE) {
            throw unavailable();
        }
        String reference = recoveryReference(attachment);
        if (reference == null) {
            throw unavailable();
        }

        byte[] body = null;
        boolean verified = false;
        try {
            String fileName = safeFileName(attachment.fileName());
            if (!fileName.equals(attachment.fileName())) {
                throw unavailable();
            }
            body = PrivateFilePaths.readExact(root, attachment.storageKey(), (int) attachment.fileSize());
            String actualSha256 = HexFormat.of().formatHex(sha256Digest().digest(body));
            String expectedSha256 = reference.substring(reference.length() - SHA256_LENGTH);
            if (!expectedSha256.equals(actualSha256)
                || !ExternalAttachmentService.detectContentType(fileName, body).equals(attachment.contentType())) {
                throw unavailable();
            }
            verified = true;
            return body;
        } catch (IOException | IllegalArgumentException | UnsupportedOperationException | SecurityException invalid) {
            throw unavailable();
        } finally {
            if (!verified && body != null) {
                Arrays.fill(body, (byte) 0);
            }
        }
    }

    /** 仅从当前资产的规范引用提取可登记的对象标识。旧键缺少可信摘要，无法据此交付或认定可恢复。 */
    static String recoveryReference(AssetAttachment attachment) {
        if (attachment == null || attachment.storageKey() == null) {
            return null;
        }
        try {
            String prefix = keyPrefix(attachment.tenantCode(), attachment.assetId());
            String key = attachment.storageKey();
            if (key.length() != prefix.length() + REFERENCE_LENGTH || !key.startsWith(prefix)) {
                return null;
            }
            String reference = key.substring(prefix.length());
            return REFERENCE.matcher(reference).matches() ? reference : null;
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    private static void writeAndVerify(Path staging, byte[] content, String expectedSha256) throws IOException {
        try (FileChannel file = FileChannel.open(staging, StandardOpenOption.READ, StandardOpenOption.WRITE,
            LinkOption.NOFOLLOW_LINKS)) {
            ByteBuffer source = ByteBuffer.wrap(content);
            while (source.hasRemaining()) {
                file.write(source);
            }
            file.force(true);
            file.position(0);

            MessageDigest digest = sha256Digest();
            byte[] block = new byte[8192];
            var input = Channels.newInputStream(file);
            try {
                int remaining = content.length;
                while (remaining > 0) {
                    int requested = Math.min(remaining, block.length);
                    int count = input.readNBytes(block, 0, requested);
                    if (count != requested) {
                        throw new IOException("附件暂存长度与上传内容不一致");
                    }
                    digest.update(block, 0, count);
                    remaining -= count;
                }
                if (input.read() != -1 || !expectedSha256.equals(HexFormat.of().formatHex(digest.digest()))) {
                    throw new IOException("附件暂存与上传内容不一致");
                }
            } finally {
                Arrays.fill(block, (byte) 0);
            }
        }
    }

    private static String keyPrefix(String tenantCode, long assetId) {
        TenantCodeValidator.requireValid(tenantCode);
        if (assetId <= 0) {
            throw new IllegalArgumentException("资产卡片标识不合法");
        }
        return tenantCode + "/assets/" + assetId + "/v1/";
    }

    private static String safeFileName(String fileName) {
        if (fileName == null) {
            throw new IllegalArgumentException("附件文件名不合法");
        }
        String path = fileName.replace('\\', '/');
        String name = path.substring(path.lastIndexOf('/') + 1).strip();
        if (name.isEmpty() || name.length() > 255 || name.endsWith(".")
            || name.chars().anyMatch(value -> Character.isISOControl(value) || "<>:\"|?*".indexOf(value) >= 0)
            || !StandardCharsets.UTF_8.newEncoder().canEncode(name)
            || name.getBytes(StandardCharsets.UTF_8).length > 255) {
            throw new IllegalArgumentException("附件文件名不合法");
        }
        return name;
    }

    private static MessageDigest sha256Digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("缺少 SHA-256 摘要算法", unavailable);
        }
    }

    private static BusinessException unavailable() {
        return new BusinessException(4624, "附件不可用", HttpStatus.NOT_FOUND);
    }

    record Stored(String fileName, String storageKey, String contentType, long fileSize) {
    }
}
