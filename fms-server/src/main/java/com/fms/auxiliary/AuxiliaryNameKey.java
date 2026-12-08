package com.fms.auxiliary;

import com.fms.common.exception.BusinessException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.util.BitSet;
import java.util.HexFormat;
import org.springframework.http.HttpStatus;

final class AuxiliaryNameKey {
    private static final String AGE_RESOURCE = "/unicode/15.1.0/DerivedAge.txt";
    private static final String AGE_SHA256 = "04e16379344bdb9973cdb6f6bf0a5dd66f7cd41b014cd9f79d848768ae757256";
    private static final BitSet ASSIGNED_IN_15_1 = readAssignedCharacters();
    private static final int NEW_NAME_LIMIT = 128;

    private AuxiliaryNameKey() { }

    static String forNewName(String original) {
        if (original != null && original.isBlank()) {
            throw new BusinessException(2118, "维度值名称不能为空", HttpStatus.BAD_REQUEST);
        }
        return forNewName(original, "维度值名称");
    }

    static String forNewRuleName(String original) {
        return forNewName(original, "辅助核算规则名称");
    }

    static String forNewGroupName(String original) {
        return forNewName(original, "分组名称");
    }

    private static String forNewName(String original, String fieldName) {
        if (original == null) {
            throw new BusinessException(2118, fieldName + "不能为空", HttpStatus.BAD_REQUEST);
        }
        if (!StandardCharsets.UTF_8.newEncoder().canEncode(original)) {
            throw new BusinessException(400101, fieldName + "含无效的 Unicode 字符", HttpStatus.BAD_REQUEST);
        }
        int length = original.codePointCount(0, original.length());
        if (length > NEW_NAME_LIMIT) {
            throw new BusinessException(400101,
                fieldName + "共 " + length + " 个字符，最多允许 " + NEW_NAME_LIMIT + " 个 Unicode 码点",
                HttpStatus.BAD_REQUEST);
        }
        String key = forLookup(original);
        if (original.isBlank() || key.isEmpty()) {
            throw new BusinessException(2118, fieldName + "不能为空", HttpStatus.BAD_REQUEST);
        }
        return key;
    }

    // 查询键不受新命名容量约束，空键表示未输入查询条件。
    static String forLookup(String original) {
        String normalized = normalizeNfc(original);
        int start = 0;
        int end = normalized.length();
        while (start < end && isBoundaryWhitespace(normalized.charAt(start))) start++;
        while (end > start && isBoundaryWhitespace(normalized.charAt(end - 1))) end--;

        StringBuilder key = new StringBuilder(end - start);
        for (int index = start; index < end; index++) {
            char ch = normalized.charAt(index);
            key.append(ch >= 'A' && ch <= 'Z' ? (char) (ch + ('a' - 'A')) : ch);
        }
        return key.toString();
    }

    private static String normalizeNfc(String original) {
        StringBuilder normalized = new StringBuilder(original.length());
        int segmentStart = 0;
        for (int index = 0; index < original.length();) {
            int codePoint = original.codePointAt(index);
            if (codePoint >= Character.MIN_SURROGATE && codePoint <= Character.MAX_SURROGATE) {
                throw new BusinessException(400101, "名称含无效的 Unicode 字符", HttpStatus.BAD_REQUEST);
            }
            int next = index + Character.charCount(codePoint);
            // UAX #15 保证已分配字符的 NFC 稳定。15.1 未分配的码点保持原样并分隔组合，
            // 防止较新 JDK 将后来分配的字符归一化到 N1-U15.1 的比较结果中。
            if (!ASSIGNED_IN_15_1.get(codePoint)) {
                normalized.append(Normalizer.normalize(original.substring(segmentStart, index), Normalizer.Form.NFC));
                normalized.appendCodePoint(codePoint);
                segmentStart = next;
            }
            index = next;
        }
        return normalized.append(Normalizer.normalize(original.substring(segmentStart), Normalizer.Form.NFC)).toString();
    }

    private static boolean isBoundaryWhitespace(char value) {
        return (value >= 0x0009 && value <= 0x000D) || value == 0x0020 || value == 0x0085
            || value == 0x00A0 || value == 0x1680 || (value >= 0x2000 && value <= 0x200A)
            || value == 0x2028 || value == 0x2029 || value == 0x202F || value == 0x205F || value == 0x3000;
    }

    private static BitSet readAssignedCharacters() {
        try (var input = AuxiliaryNameKey.class.getResourceAsStream(AGE_RESOURCE)) {
            if (input == null) throw new IllegalStateException("缺少 N1-U15.1 字符数据");
            byte[] bytes = input.readAllBytes();
            String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
            if (!AGE_SHA256.equals(digest)) throw new IllegalStateException("N1-U15.1 字符数据与固定版本不符");

            BitSet assigned = new BitSet(Character.MAX_CODE_POINT + 1);
            for (String line : new String(bytes, StandardCharsets.UTF_8).split("\n")) {
                int delimiter = line.indexOf(';');
                if (delimiter < 0 || line.startsWith("#")) continue;
                String[] range = line.substring(0, delimiter).strip().split("\\.\\.");
                int first = Integer.parseInt(range[0], 16);
                int last = Integer.parseInt(range[range.length - 1], 16);
                assigned.set(first, last + 1);
            }
            return assigned;
        } catch (IOException | NoSuchAlgorithmException failure) {
            throw new IllegalStateException("无法读取 N1-U15.1 字符数据", failure);
        }
    }
}
