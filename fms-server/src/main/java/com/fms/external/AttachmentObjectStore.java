package com.fms.external;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Optional;

interface AttachmentObjectStore {
    void put(String objectKey, byte[] content);
    byte[] read(String objectKey);

    /** 真实存储应在读取过程中约束长度。兼容实现仅返回等长正文。 */
    default byte[] read(String objectKey, int expectedLength) {
        byte[] content = read(objectKey);
        if (content.length != expectedLength) {
            Arrays.fill(content, (byte) 0);
            throw new IllegalStateException("附件对象长度与记录不一致");
        }
        return content;
    }

    void delete(String objectKey);

    /** 区分对象不存在与存储故障，供删除重试幂等收口。 */
    default Optional<byte[]> readIfExists(String objectKey) {
        try {
            return Optional.ofNullable(read(objectKey));
        } catch (AttachmentObjectNotFoundException missing) {
            return Optional.empty();
        }
    }

    /** 对象已经不存在时视为删除完成。 */
    default boolean deleteIfExists(String objectKey) {
        try {
            delete(objectKey);
            return true;
        } catch (AttachmentObjectNotFoundException missing) {
            return false;
        }
    }

    /**
     * Read a stable, non-secret object identity used by conditional lifecycle
     * deletion.  Implementations with native generations should override this
     * method; the compatibility default derives a content identity.
     */
    default Optional<AttachmentObjectMetadata> inspectIfExists(String objectKey) {
        Optional<byte[]> content = readIfExists(objectKey);
        if (content.isEmpty()) return Optional.empty();
        byte[] bytes = content.get();
        try {
            String sha256 = sha256(bytes);
            String version = sha256;
            return Optional.of(new AttachmentObjectMetadata(
                bytes.length, sha256, version, metadataDigest(version, bytes.length, sha256)
            ));
        } finally {
            Arrays.fill(bytes, (byte) 0);
        }
    }

    /**
     * Delete only when all recorded object conditions still match.  The
     * lifecycle worker must call this method instead of deleting by key.
     */
    default boolean deleteIfMatches(
        String objectKey,
        String expectedVersion,
        long expectedSize,
        String expectedSha256,
        String expectedMetadataDigest
    ) {
        Optional<AttachmentObjectMetadata> actual = inspectIfExists(objectKey);
        if (actual.isEmpty() || !actual.get().matches(
            expectedVersion, expectedSize, expectedSha256, expectedMetadataDigest
        )) {
            return false;
        }
        return deleteIfExists(objectKey);
    }

    private static String metadataDigest(String version, long size, String sha256) {
        return sha256((version + "|" + size + "|" + sha256).getBytes(StandardCharsets.UTF_8));
    }

    private static String sha256(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 不可用", exception);
        }
    }
}

record AttachmentObjectMetadata(long size, String sha256, String version, String metadataDigest) {
    boolean matches(String expectedVersion, long expectedSize, String expectedSha256, String expectedDigest) {
        return expectedVersion != null && expectedDigest != null && expectedSha256 != null
            && expectedVersion.equals(version) && expectedSize == size
            && MessageDigest.isEqual(expectedSha256.getBytes(StandardCharsets.US_ASCII),
                sha256.getBytes(StandardCharsets.US_ASCII))
            && MessageDigest.isEqual(expectedDigest.getBytes(StandardCharsets.US_ASCII),
                metadataDigest.getBytes(StandardCharsets.US_ASCII));
    }
}

final class AttachmentObjectNotFoundException extends IllegalStateException {
    AttachmentObjectNotFoundException() {
        super("附件对象不存在");
    }
}
