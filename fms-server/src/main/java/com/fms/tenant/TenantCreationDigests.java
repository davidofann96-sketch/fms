package com.fms.tenant;

import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeMap;

/** 创建命令及实际采用来源的长度分帧摘要，分别绑定各自的数据。 */
final class TenantCreationDigests {
    private TenantCreationDigests() {}

    static String request(TenantCreateRequest request) {
        MessageDigest digest = newSha256();
        addField(digest, request.tenantCode());
        addField(digest, request.tenantName());
        addField(digest, request.shortName());
        addField(digest, request.accountingStandard() == null ? null : request.accountingStandard().name());
        addField(digest, request.carryForwardMethod() == null ? null : request.carryForwardMethod().name());
        addField(digest, request.initializationMode() == null ? null : request.initializationMode().name());
        addField(digest, request.subjectPresetVersionCode());
        addField(digest, request.maxUserCount());
        addField(digest, request.remark());
        addField(digest, request.bookStartFiscalYear() == null ? null : request.bookStartFiscalYear().toString());
        addField(digest, request.bookStartPeriod());
        addField(digest, request.migrationMode());
        addField(digest, request.initializationPackage());
        return HexFormat.of().formatHex(digest.digest());
    }

    static String capability(String operationId, String requestDigest) {
        MessageDigest digest = newSha256();
        addField(digest, "tenant-create-v1");
        addField(digest, operationId);
        addField(digest, requestDigest);
        return HexFormat.of().formatHex(digest.digest());
    }

    static String packageSource(String packageId, int definitionVersion, Map<String, String> componentVersions) {
        MessageDigest digest = newSha256();
        addField(digest, "tenant-initialization-source-v1");
        addField(digest, packageId);
        addField(digest, Integer.toString(definitionVersion));
        var ordered = new TreeMap<>(componentVersions);
        addField(digest, Integer.toString(ordered.size()));
        ordered.forEach((code, version) -> {
            addField(digest, code);
            addField(digest, version);
        });
        return HexFormat.of().formatHex(digest.digest());
    }

    private static MessageDigest newSha256() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException("SHA-256 unavailable"); }
    }

    private static void addField(MessageDigest digest, String value) {
        if (value == null) {
            digest.update("-1:".getBytes(StandardCharsets.US_ASCII));
            return;
        }
        final java.nio.ByteBuffer bytes;
        try { bytes = StandardCharsets.UTF_8.newEncoder()
            .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
            .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT).encode(CharBuffer.wrap(value)); }
        catch (CharacterCodingException invalid) { throw new IllegalArgumentException("企业创建资料包含非法字符"); }
        digest.update(Integer.toString(bytes.remaining()).getBytes(StandardCharsets.US_ASCII));
        digest.update((byte) ':');
        digest.update(bytes);
    }
}
