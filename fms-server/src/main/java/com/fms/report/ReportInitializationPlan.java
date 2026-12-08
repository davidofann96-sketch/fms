package com.fms.report;

import com.fms.tenant.AccountingStandard;
import java.util.List;
import java.util.stream.Collectors;

/** 企业创建受理时选定的三份已发布报表及其复制配置。 */
public record ReportInitializationPlan(List<Source> sources, String sha256) {
    public record Source(String templateCode, String versionCode, String contentSha256, String copyConfigurationSha256) {
        public Source {
            if (templateCode == null || !templateCode.matches("(SMALL|GENERAL)-(BS|PS|CF)")
                || versionCode == null || versionCode.length() > 64 || !versionCode.matches("v[1-9][0-9]*")
                || !validDigest(contentSha256) || !validDigest(copyConfigurationSha256)) {
                throw new IllegalArgumentException("企业初始化报表来源格式无效");
            }
        }
    }

    public ReportInitializationPlan {
        sources = List.copyOf(sources);
        var codes = sources.stream().map(Source::templateCode).toList();
        if ((!codes.equals(templateCodes(AccountingStandard.small))
            && !codes.equals(templateCodes(AccountingStandard.enterprise))) || !digest(sources).equals(sha256)) {
            throw new IllegalArgumentException("企业初始化报表来源清单不完整");
        }
    }

    public static List<String> templateCodes(AccountingStandard standard) {
        String prefix = switch (standard) { case small -> "SMALL"; case enterprise -> "GENERAL"; };
        return List.of(prefix + "-BS", prefix + "-PS", prefix + "-CF");
    }

    static ReportInitializationPlan freeze(List<Source> sources) {
        return new ReportInitializationPlan(sources, digest(sources));
    }

    private static String digest(List<Source> sources) {
        String rows = sources.stream().map(source -> String.join("|", source.templateCode(), source.versionCode(),
            source.contentSha256(), source.copyConfigurationSha256())).collect(Collectors.joining("\n"));
        return ReportTemplateVersionIntegrity.sha256Utf8(rows);
    }

    private static boolean validDigest(String digest) {
        return digest != null && digest.matches("[0-9a-f]{64}");
    }
}
