package com.fms.printtemplate;

import com.fms.common.exception.BusinessException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;
import org.springframework.http.HttpStatus;

record PrintTemplateImage(String resourceId, String resourceSha256,
                          String mediaType, int widthPx, int heightPx, long bytes) {
    record Content(String mediaType, byte[] data) { }
    static final int MAX_BYTES = 8 * 1024 * 1024;

    static boolean validId(String id) {
        try {
            return id != null && UUID.fromString(id).toString().equals(id);
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    static byte[] digest(byte[] input) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(input);
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException(failure);
        }
    }

    static String hexDigest(byte[] input) {
        return HexFormat.of().formatHex(digest(input));
    }

    static BusinessException invalid() {
        return new BusinessException(90160001, "请选择不超过8 MiB、长宽不超过4096像素的有效PNG或JPEG图片", HttpStatus.BAD_REQUEST);
    }

    static BusinessException unavailable() {
        return new BusinessException(90160003, "模板图片引用不可用", HttpStatus.CONFLICT);
    }
}
