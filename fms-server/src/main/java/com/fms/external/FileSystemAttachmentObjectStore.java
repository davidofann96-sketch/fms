package com.fms.external;

import com.fms.common.file.PrivateFilePaths;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Objects;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class FileSystemAttachmentObjectStore implements AttachmentObjectStore {
    private final Path root;

    FileSystemAttachmentObjectStore(
        @Value("${fms.external.attachment-root:../docs-dev/runtime/test/uploads/external}") String root
    ) {
        this.root = Path.of(root).toAbsolutePath().normalize();
    }

    @Override
    public synchronized void put(String objectKey, byte[] content) {
        Objects.requireNonNull(content);
        boolean created = false;
        try {
            Path target = PrivateFilePaths.forCreation(root, objectKey);
            try (var output = Files.newOutputStream(target, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE,
                    LinkOption.NOFOLLOW_LINKS)) {
                created = true;
                output.write(content);
            }
        } catch (IOException exception) {
            if (created) {
                try {
                    deleteIfExists(objectKey);
                } catch (RuntimeException cleanup) {
                    exception.addSuppressed(cleanup);
                }
            }
            throw new IllegalStateException("附件对象写入失败", exception);
        }
    }

    @Override
    public synchronized byte[] read(String objectKey) {
        try {
            return readFile(PrivateFilePaths.existingFile(root, objectKey));
        } catch (NoSuchFileException exception) {
            throw new AttachmentObjectNotFoundException();
        } catch (IOException exception) {
            throw new IllegalStateException("附件对象读取失败", exception);
        }
    }

    @Override
    public synchronized byte[] read(String objectKey, int expectedLength) {
        try {
            return PrivateFilePaths.readExact(root, objectKey, expectedLength);
        } catch (NoSuchFileException exception) {
            throw new AttachmentObjectNotFoundException();
        } catch (IOException exception) {
            throw new IllegalStateException("附件对象读取失败", exception);
        }
    }

    @Override
    public synchronized void delete(String objectKey) {
        deleteIfExists(objectKey);
    }

    @Override
    public synchronized Optional<byte[]> readIfExists(String objectKey) {
        try {
            return Optional.of(readFile(PrivateFilePaths.existingFile(root, objectKey)));
        } catch (NoSuchFileException exception) {
            return Optional.empty();
        } catch (IOException exception) {
            throw new IllegalStateException("附件对象读取失败", exception);
        }
    }

    @Override
    public synchronized boolean deleteIfExists(String objectKey) {
        try {
            return Files.deleteIfExists(PrivateFilePaths.existingFile(root, objectKey));
        } catch (NoSuchFileException exception) {
            return false;
        } catch (IOException exception) {
            throw new IllegalStateException("附件对象清理失败", exception);
        }
    }

    @Override
    public synchronized Optional<AttachmentObjectMetadata> inspectIfExists(String objectKey) {
        BasicFileAttributes attributes;
        byte[] content;
        try {
            Path target = PrivateFilePaths.existingFile(root, objectKey);
            attributes = Files.readAttributes(target, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            content = readFile(target);
        } catch (NoSuchFileException exception) {
            return Optional.empty();
        } catch (IOException exception) {
            throw new IllegalStateException("附件对象读取失败", exception);
        }
        try {
            String sha256 = sha256(content);
            String versionMaterial = String.valueOf(attributes.fileKey()) + "|"
                + attributes.creationTime() + "|" + attributes.lastModifiedTime() + "|" + attributes.size();
            String version = sha256(versionMaterial.getBytes(StandardCharsets.UTF_8));
            String metadataDigest = sha256((version + "|" + content.length + "|" + sha256)
                .getBytes(StandardCharsets.UTF_8));
            return Optional.of(new AttachmentObjectMetadata(content.length, sha256, version, metadataDigest));
        } finally {
            Arrays.fill(content, (byte) 0);
        }
    }

    /**
     * The store serializes put/inspect/delete and CREATE_NEW prevents an
     * existing object from being replaced.  The condition is therefore
     * checked while holding the same store lock, closing the local TOCTOU
     * window for all application writers.
     */
    @Override
    public synchronized boolean deleteIfMatches(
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

    private static byte[] readFile(Path path) throws IOException {
        try (var input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            return input.readAllBytes();
        }
    }

    private String sha256(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 不可用", exception);
        }
    }
}
