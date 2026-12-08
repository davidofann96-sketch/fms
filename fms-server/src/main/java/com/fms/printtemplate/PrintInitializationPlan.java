package com.fms.printtemplate;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;

public record PrintInitializationPlan(List<Source> sources, String sha256) {
    public record Source(String businessType, String templateId, String versionId, String semanticSha256) {
        public Source {
            PrintTemplateCreateRequest.id(templateId);
            PrintTemplateCreateRequest.id(versionId);
            if (semanticSha256 == null || !semanticSha256.matches("[0-9a-f]{64}"))
                throw new IllegalArgumentException("打印模板来源摘要无效");
        }
    }
    public PrintInitializationPlan {
        sources = List.copyOf(sources);
        if (!List.of("GL", "REC", "PAY", "TRF").equals(sources.stream().map(Source::businessType).toList())
            || sources.stream().map(Source::templateId).distinct().count() != 4
            || !digest(sources).equals(sha256)) throw new IllegalArgumentException("打印模板来源清单不完整");
    }
    static PrintInitializationPlan freeze(List<Source> sources) {
        return new PrintInitializationPlan(sources, digest(sources));
    }
    private static String digest(List<Source> sources) {
        var rows = sources.stream().map(source -> {
            var row = new LinkedHashMap<String,String>();
            row.put("businessType", source.businessType());
            row.put("templateId", source.templateId());
            row.put("versionId", source.versionId());
            row.put("semanticSha256", source.semanticSha256());
            return row;
        }).toList();
        try { return hexDigest(new ObjectMapper().writeValueAsBytes(rows)); }
        catch (JsonProcessingException failure) { throw new IllegalStateException("打印来源清单无法编码"); }
    }
    static String hexDigest(byte[] bytes) { return HexFormat.of().formatHex(digestBytes(bytes)); }
    static byte[] digestBytes(byte[] bytes) {
        try { return MessageDigest.getInstance("SHA-256").digest(bytes); }
        catch (NoSuchAlgorithmException failure) { throw new IllegalStateException(failure); }
    }
}
