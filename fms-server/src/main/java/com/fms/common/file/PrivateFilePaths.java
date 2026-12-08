package com.fms.common.file;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Arrays;

/** 在调用方已核的私有根目录内解析相对文件引用。 */
public final class PrivateFilePaths {
    private PrivateFilePaths() { }

    public static Path forCreation(Path root, String key) throws IOException {
        Path target = target(root, key);
        requireDirectories(target.getParent(), true);
        return target;
    }

    public static Path existingFile(Path root, String key) throws IOException {
        Path target = target(root, key);
        requireDirectories(target.getParent(), false);
        var attributes = Files.readAttributes(target, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!attributes.isRegularFile() || !target.equals(target.toRealPath())) {
            throw new IOException("私有文件引用不可用");
        }
        return target;
    }

    /** 至多读取登记长度及一个探测字节，拒绝截断或超长文件。 */
    public static byte[] readExact(Path root, String key, int expectedLength) throws IOException {
        if (expectedLength < 0) {
            throw new IllegalArgumentException("私有文件长度不合法");
        }
        Path target = existingFile(root, key);
        byte[] content = new byte[expectedLength];
        boolean complete = false;
        try {
            try (var input = Files.newInputStream(target, LinkOption.NOFOLLOW_LINKS)) {
                if (input.readNBytes(content, 0, expectedLength) != expectedLength || input.read() != -1) {
                    throw new IOException("私有文件长度与记录不一致");
                }
            }
            complete = true;
            return content;
        } finally {
            if (!complete) {
                Arrays.fill(content, (byte) 0);
            }
        }
    }

    private static Path target(Path root, String key) {
        if (key == null || key.isBlank() || key.contains(":") || key.contains("\\")) {
            throw new IllegalArgumentException("私有文件引用不合法");
        }
        for (String segment : key.split("/", -1)) {
            if (segment.isBlank() || segment.endsWith(".") || segment.endsWith(" ")) {
                throw new IllegalArgumentException("私有文件引用不合法");
            }
        }
        Path base = root.toAbsolutePath().normalize();
        Path target = base.resolve(key).normalize();
        if (target.equals(base) || !target.startsWith(base)) {
            throw new IllegalArgumentException("私有文件引用超出存储范围");
        }
        return target;
    }

    private static void requireDirectories(Path parent, boolean create) throws IOException {
        Path directory = parent.getRoot();
        for (Path component : parent) {
            directory = directory.resolve(component);
            try {
                requireDirectory(directory);
            } catch (NoSuchFileException missing) {
                if (!create) throw missing;
                try {
                    Files.createDirectory(directory);
                } catch (FileAlreadyExistsException createdConcurrently) {
                    // 统一按已存在目录复核。
                }
                requireDirectory(directory);
            }
        }
    }

    private static void requireDirectory(Path directory) throws IOException {
        var attributes = Files.readAttributes(directory, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!attributes.isDirectory() || !directory.equals(directory.toRealPath())) {
            throw new IOException("私有存储目录不可用");
        }
    }
}
