package com.fms.asset;

import com.fms.common.exception.BusinessException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class FixedAssetReportService {
    private static final String XLSX_TYPE = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
    private static final List<String> ASSET_LIST_COLUMNS = List.of(
        "资产编码", "资产名称", "资产分类", "使用部门", "原值", "累计折旧", "净值", "状态", "存放地点", "是否已提足折旧"
    );
    private final FixedAssetRepository assetRepository;
    private final AssetDepreciationBatchRepository depreciationRepository;
    private final AssetDisposalRepository disposalRepository;

    public FixedAssetReportService(
        FixedAssetRepository assetRepository,
        AssetDepreciationBatchRepository depreciationRepository,
        AssetDisposalRepository disposalRepository
    ) {
        this.assetRepository = assetRepository;
        this.depreciationRepository = depreciationRepository;
        this.disposalRepository = disposalRepository;
    }

    public FixedAssetReportResponse report(FixedAssetReportQuery query) {
        return switch (query.reportType()) {
            case "asset-list" -> assetList(query);
            case "depreciation-detail" -> depreciationDetail(query);
            case "asset-change" -> assetChange(query);
            case "over-age" -> overAge(query);
            case "category-summary" -> categorySummary(query);
            case "department-statistics" -> departmentStatistics(query);
            default -> throw new BusinessException(4690, "不支持的资产报表类型", HttpStatus.BAD_REQUEST);
        };
    }

    public FixedAssetReportResponse reportRange(FixedAssetReportQuery query, List<Integer> months) {
        if (query.year() == null || months == null || months.isEmpty()) {
            throw new BusinessException(4691, "请选择至少一个会计期间", HttpStatus.BAD_REQUEST);
        }
        List<Integer> normalized = months.stream().distinct().sorted().toList();
        if (normalized.stream().anyMatch(month -> month == null || month < 1 || month > 12)) {
            throw new BusinessException(4691, "会计期间必须为 1 至 12 月", HttpStatus.BAD_REQUEST);
        }
        if (!List.of("depreciation-detail", "asset-change").contains(query.reportType())) {
            return report(query);
        }
        List<FixedAssetReportResponse> reports = normalized.stream()
            .map(month -> report(withMonth(query, month)))
            .toList();
        FixedAssetReportResponse first = reports.get(0);
        List<FixedAssetReportRow> rows = reports.stream().flatMap(item -> item.rows().stream()).toList();
        return response(first.reportType(), first.title(), first.columns(), rows);
    }

    public FixedAssetFileResponse export(FixedAssetReportQuery query, String format) {
        FixedAssetReportResponse report = report(query);
        return exportResponse(query, format, report);
    }

    public FixedAssetFileResponse exportRange(FixedAssetReportQuery query, List<Integer> months, String format) {
        return exportResponse(query, format, reportRange(query, months));
    }

    private FixedAssetFileResponse exportResponse(FixedAssetReportQuery query, String format, FixedAssetReportResponse report) {
        List<List<String>> rows = new ArrayList<>();
        rows.add(report.columns());
        for (FixedAssetReportRow row : report.rows()) {
            rows.add(report.columns().stream().map(row::value).toList());
        }
        String baseName = query.tenantCode() + "-" + query.reportType();
        if ("xlsx".equalsIgnoreCase(format) || "excel".equalsIgnoreCase(format)) {
            return new FixedAssetFileResponse(baseName + ".xlsx", XLSX_TYPE, FixedAssetXlsxSupport.toBase64Workbook(rows));
        }
        if (!"csv".equalsIgnoreCase(format)) {
            throw new BusinessException(4692, "报表导出格式只支持 CSV 或 Excel", HttpStatus.BAD_REQUEST);
        }
        StringBuilder content = new StringBuilder();
        rows.forEach(row -> content.append(row.stream().map(this::csv).collect(Collectors.joining(","))).append('\n'));
        return new FixedAssetFileResponse(baseName + ".csv", "text/csv;charset=UTF-8", content.toString());
    }

    private FixedAssetReportQuery withMonth(FixedAssetReportQuery query, int month) {
        return new FixedAssetReportQuery(query.reportType(), query.tenantCode(), query.year(), month,
            query.keyword(), query.categoryCode(), query.departmentCode(), query.status());
    }

    private FixedAssetReportResponse assetList(FixedAssetReportQuery query) {
        List<FixedAssetReportRow> rows = filteredAssets(query).stream()
            .map(this::assetListRow)
            .toList();
        return response("asset-list", "固定资产清单", ASSET_LIST_COLUMNS, rows);
    }

    private FixedAssetReportResponse depreciationDetail(FixedAssetReportQuery query) {
        requirePeriod(query);
        String period = period(query.year(), query.month());
        List<String> columns = List.of("期间", "资产编码", "资产名称", "使用部门", "费用科目", "本月折旧", "累计折旧", "净值");
        Map<String, FixedAsset> assetByCode = assets(query.tenantCode()).stream()
            .collect(Collectors.toMap(FixedAsset::assetCode, asset -> asset, (left, right) -> left));
        List<FixedAssetReportRow> rows = depreciationRepository.findByTenant(query.tenantCode()).stream()
            .filter(batch -> batch.year() == query.year() && batch.month() == query.month())
            .filter(batch -> !"CANCELLED".equals(batch.status()))
            .flatMap(batch -> batch.details().stream())
            .filter(detail -> matchesDetail(query, detail, assetByCode.get(detail.assetCode())))
            .map(detail -> row(Map.of(
                "期间", period,
                "资产编码", detail.assetCode(),
                "资产名称", detail.assetName(),
                "使用部门", detail.departmentCode(),
                "费用科目", detail.expenseSubjectCode(),
                "本月折旧", amount(detail.currentDepreciation()),
                "累计折旧", amount(detail.accumulatedAfter()),
                "净值", amount(detail.netValueAfter())
            )))
            .toList();
        return response("depreciation-detail", "折旧明细表", columns, rows);
    }

    private FixedAssetReportResponse assetChange(FixedAssetReportQuery query) {
        requirePeriod(query);
        LocalDate start = LocalDate.of(query.year(), query.month(), 1);
        LocalDate end = start.withDayOfMonth(start.lengthOfMonth());
        List<String> columns = List.of("期间", "变动类型", "资产编码", "资产名称", "资产分类", "使用部门", "原值", "净值");
        Map<Long, FixedAsset> assetById = assets(query.tenantCode()).stream()
            .collect(Collectors.toMap(FixedAsset::assetId, asset -> asset, (left, right) -> left));
        List<FixedAssetReportRow> rows = new ArrayList<>();
        rows.addAll(filteredAssets(query).stream()
            .filter(asset -> !asset.capitalizationDate().isBefore(start) && !asset.capitalizationDate().isAfter(end))
            .map(asset -> row(Map.of(
                "期间", period(query.year(), query.month()),
                "变动类型", "新增",
                "资产编码", asset.assetCode(),
                "资产名称", asset.assetName(),
                "资产分类", asset.categoryCode(),
                "使用部门", department(asset),
                "原值", amount(asset.capitalizationValue()),
                "净值", amount(asset.netValue())
            )))
            .toList());
        rows.addAll(disposalRepository.findByTenant(query.tenantCode()).stream()
            .filter(disposal -> !disposal.disposalDate().isBefore(start) && !disposal.disposalDate().isAfter(end))
            .filter(disposal -> matchesAsset(query, assetById.get(disposal.assetId())))
            .map(disposal -> row(Map.of(
                "期间", period(query.year(), query.month()),
                "变动类型", "减少",
                "资产编码", disposal.assetCode(),
                "资产名称", disposal.assetName(),
                "资产分类", assetById.containsKey(disposal.assetId()) ? assetById.get(disposal.assetId()).categoryCode() : "",
                "使用部门", assetById.containsKey(disposal.assetId()) ? department(assetById.get(disposal.assetId())) : "",
                "原值", amount(disposal.originalValue()),
                "净值", amount(disposal.netValue())
            )))
            .toList());
        return response("asset-change", "资产变动表", columns, rows);
    }

    private FixedAssetReportResponse overAge(FixedAssetReportQuery query) {
        List<String> columns = List.of("资产编码", "资产名称", "资产分类", "使用部门", "资本化日期", "使用年限", "使用状态", "净值");
        LocalDate today = LocalDate.now();
        List<FixedAssetReportRow> rows = filteredAssets(query).stream()
            .filter(asset -> "IN_USE".equals(asset.status()))
            .filter(asset -> asset.fullyDepreciated() || !asset.capitalizationDate().plusYears(asset.defaultUsefulYears()).isAfter(today))
            .map(asset -> row(Map.of(
                "资产编码", asset.assetCode(),
                "资产名称", asset.assetName(),
                "资产分类", asset.categoryCode(),
                "使用部门", department(asset),
                "资本化日期", asset.capitalizationDate().toString(),
                "使用年限", String.valueOf(asset.defaultUsefulYears()),
                "使用状态", status(asset.status()),
                "净值", amount(asset.netValue())
            )))
            .toList();
        return response("over-age", "逾龄资产表", columns, rows);
    }

    private FixedAssetReportResponse categorySummary(FixedAssetReportQuery query) {
        List<String> columns = List.of("资产分类", "资产数量", "原值", "累计折旧", "净值");
        List<FixedAssetReportRow> rows = groupedSummary(filteredAssets(query), FixedAsset::categoryCode, "资产分类", columns);
        return response("category-summary", "资产分类汇总", columns, rows);
    }

    private FixedAssetReportResponse departmentStatistics(FixedAssetReportQuery query) {
        List<String> columns = List.of("使用部门", "资产数量", "原值", "累计折旧", "净值");
        List<FixedAssetReportRow> rows = groupedSummary(filteredAssets(query), this::department, "使用部门", columns);
        return response("department-statistics", "部门资产统计", columns, rows);
    }

    private List<FixedAssetReportRow> groupedSummary(
        List<FixedAsset> assets,
        java.util.function.Function<FixedAsset, String> classifier,
        String groupColumn,
        List<String> columns
    ) {
        return assets.stream()
            .collect(Collectors.groupingBy(classifier, LinkedHashMap::new, Collectors.toList()))
            .entrySet().stream()
            .map(entry -> {
                List<FixedAsset> group = entry.getValue();
                return row(Map.of(
                    groupColumn, entry.getKey().isBlank() ? "未设置" : entry.getKey(),
                    "资产数量", String.valueOf(group.size()),
                    "原值", amount(sum(group, FixedAsset::capitalizationValue)),
                    "累计折旧", amount(sum(group, FixedAsset::accumulatedDepreciation)),
                    "净值", amount(sum(group, FixedAsset::netValue))
                ));
            })
            .sorted(Comparator.comparing(item -> item.value(columns.get(0))))
            .toList();
    }

    private List<FixedAsset> filteredAssets(FixedAssetReportQuery query) {
        return assets(query.tenantCode()).stream()
            .filter(asset -> matchesAsset(query, asset))
            .toList();
    }

    private boolean matchesAsset(FixedAssetReportQuery query, FixedAsset asset) {
        return asset != null
            && (query.keyword().isBlank()
                || asset.assetCode().contains(query.keyword())
                || asset.assetName().contains(query.keyword()))
            && (query.categoryCode().isBlank() || asset.categoryCode().equals(query.categoryCode()))
            && (query.departmentCode().isBlank() || department(asset).equals(query.departmentCode()))
            && (query.status().isBlank() || asset.status().equals(query.status()));
    }

    private boolean matchesDetail(
        FixedAssetReportQuery query,
        AssetDepreciationBatchDetail detail,
        FixedAsset asset
    ) {
        boolean keywordMatched = query.keyword().isBlank()
            || detail.assetCode().contains(query.keyword())
            || detail.assetName().contains(query.keyword());
        if (!keywordMatched) {
            return false;
        }
        if (asset != null) {
            return matchesAsset(query, asset);
        }
        return query.categoryCode().isBlank()
            && (query.departmentCode().isBlank() || detail.departmentCode().equals(query.departmentCode()))
            && query.status().isBlank();
    }

    private List<FixedAsset> assets(String tenantCode) {
        return assetRepository.findByTenant(tenantCode);
    }

    private FixedAssetReportRow assetListRow(FixedAsset asset) {
        return row(Map.of(
            "资产编码", asset.assetCode(),
            "资产名称", asset.assetName(),
            "资产分类", asset.categoryCode(),
            "使用部门", department(asset),
            "原值", amount(asset.capitalizationValue()),
            "累计折旧", amount(asset.accumulatedDepreciation()),
            "净值", amount(asset.netValue()),
            "状态", status(asset.status()),
            "存放地点", asset.location(),
            "是否已提足折旧", asset.fullyDepreciated() ? "是" : "否"
        ));
    }

    private FixedAssetReportResponse response(
        String reportType,
        String title,
        List<String> columns,
        List<FixedAssetReportRow> rows
    ) {
        Map<String, String> totals = new LinkedHashMap<>();
        totals.put("行数", String.valueOf(rows.size()));
        return new FixedAssetReportResponse(reportType, title, columns, rows, totals);
    }

    private FixedAssetReportRow row(Map<String, String> values) {
        return FixedAssetReportRow.of(values);
    }

    private void requirePeriod(FixedAssetReportQuery query) {
        if (query.year() == null || query.month() == null) {
            throw new BusinessException(4691, "请选择会计期间", HttpStatus.BAD_REQUEST);
        }
    }

    private String period(int year, int month) {
        return "%d-%02d".formatted(year, month);
    }

    private String department(FixedAsset asset) {
        return asset.dimensionsOrEmpty().getOrDefault("DEPARTMENT", "");
    }

    private String status(String value) {
        return switch (value) {
            case "IN_USE" -> "在用";
            case "IDLE" -> "闲置";
            case "MAINTENANCE" -> "维修";
            case "DISPOSED" -> "已处置";
            default -> value;
        };
    }

    private BigDecimal sum(List<FixedAsset> assets, java.util.function.Function<FixedAsset, BigDecimal> field) {
        return assets.stream()
            .map(field)
            .filter(Objects::nonNull)
            .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private String amount(BigDecimal value) {
        return (value == null ? BigDecimal.ZERO : value).setScale(2, RoundingMode.HALF_UP).toPlainString();
    }

    private String csv(String value) {
        String normalized = value == null ? "" : value;
        if (normalized.contains(",") || normalized.contains("\"") || normalized.contains("\n")) {
            return "\"" + normalized.replace("\"", "\"\"") + "\"";
        }
        return normalized;
    }
}
