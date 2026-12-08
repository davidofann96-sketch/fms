package com.fms.asset;

public record FixedAssetReportQuery(
    String reportType,
    String tenantCode,
    Integer year,
    Integer month,
    String keyword,
    String categoryCode,
    String departmentCode,
    String status
) {
    public FixedAssetReportQuery {
        keyword = keyword == null ? "" : keyword.trim();
        categoryCode = categoryCode == null ? "" : categoryCode.trim();
        departmentCode = departmentCode == null ? "" : departmentCode.trim();
        status = status == null ? "" : status.trim();
    }

    public static FixedAssetReportQuery assetList(
        String tenantCode,
        String keyword,
        String categoryCode,
        String departmentCode,
        String status
    ) {
        return new FixedAssetReportQuery("asset-list", tenantCode, null, null, keyword, categoryCode, departmentCode, status);
    }

    public static FixedAssetReportQuery depreciationDetail(String tenantCode, int year, int month) {
        return new FixedAssetReportQuery("depreciation-detail", tenantCode, year, month, "", "", "", "");
    }

    public static FixedAssetReportQuery assetChange(String tenantCode, int year, int month) {
        return new FixedAssetReportQuery("asset-change", tenantCode, year, month, "", "", "", "");
    }

    public static FixedAssetReportQuery overAge(String tenantCode) {
        return new FixedAssetReportQuery("over-age", tenantCode, null, null, "", "", "", "");
    }

    public static FixedAssetReportQuery categorySummary(String tenantCode) {
        return new FixedAssetReportQuery("category-summary", tenantCode, null, null, "", "", "", "");
    }

    public static FixedAssetReportQuery departmentStatistics(String tenantCode) {
        return new FixedAssetReportQuery("department-statistics", tenantCode, null, null, "", "", "", "");
    }
}
