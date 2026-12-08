package com.fms.asset;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.common.exception.BusinessException;
import com.fms.common.file.CsvRecords;
import com.fms.common.file.CsvRecords.NumberedRow;
import com.fms.importing.BusinessImportBatchStore;
import com.fms.importing.BusinessImportBatchStore.Batch;
import com.fms.importing.BusinessImportBatchStore.RowResult;
import com.fms.importing.BusinessImportBatchStore.Status;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantTableRouteService.AssetBusinessScope;
import com.fms.voucher.VoucherXlsxSupport;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class FixedAssetFileService {
    private static final int MAX_XLSX_EXPANDED_BYTES = 8 * 1024 * 1024;
    private static final int[] CSV_TEXT_COLUMNS = {0, 1, 2, 3, 4, 5, 12, 16, 17, 18, 19, 20};
    private static final String LEGACY_IMPORT_TEMPLATE_VERSION = "asset-card-import-v1";
    private static final String IMPORT_TEMPLATE_VERSION = "asset-card-import-v2";
    private static final ObjectMapper PREVIEW_JSON = new ObjectMapper();
    private static final String XLSX_TYPE = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
    private static final List<String> HEADERS = List.of(
        "\u8d44\u4ea7\u7f16\u7801", "\u8d44\u4ea7\u540d\u79f0", "\u8d44\u4ea7\u5206\u7c7b\u7f16\u7801", "\u89c4\u683c\u578b\u53f7",
        "\u5236\u9020\u5546", "\u51fa\u5382\u7f16\u53f7", "\u8d2d\u7f6e\u65e5\u671f", "\u8d44\u672c\u5316\u65e5\u671f",
        "\u539f\u503c", "\u7a0e\u989d", "\u8fd0\u8d39", "\u5b89\u88c5\u8d39", "\u6298\u65e7\u65b9\u6cd5",
        "\u4f7f\u7528\u5e74\u9650", "\u6b8b\u503c\u7387", "\u603b\u5de5\u4f5c\u91cf", "\u90e8\u95e8\u7f16\u7801",
        "\u5b58\u653e\u5730\u70b9", "\u72b6\u6001", "\u5907\u6ce8", "参与自动折旧",
        "可资本化税费", "可抵扣税额", "其他可资本化成本"
    );
    private static final int LEGACY_COLUMN_COUNT = 21;

    private final FixedAssetService assetService;
    private final BusinessImportBatchStore batches;
    private final ObjectMapper json;
    private final TransactionTemplate importTransaction;

    public FixedAssetFileService(FixedAssetService assetService) {
        this(assetService, null, PREVIEW_JSON, null);
    }

    @Autowired
    public FixedAssetFileService(FixedAssetService assetService, BusinessImportBatchStore batches,
        ObjectMapper json, PlatformTransactionManager transactionManager) {
        this.assetService = assetService;
        this.batches = batches;
        this.json = json;
        importTransaction = transactionManager == null ? null : new TransactionTemplate(transactionManager);
        if (importTransaction != null) {
            importTransaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
            importTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        }
    }

    public FixedAssetFileResponse template(String format) {
        List<List<String>> rows = List.of(HEADERS, List.of(
            "", "\u793a\u4f8b\u8bbe\u5907", "MACHINE", "X-01", "\u793a\u4f8b\u5382\u5546", "SN-001",
            "2026-01-01", "2026-01-01", "1000.00", "0.00", "0.00", "0.00", "", "0", "", "",
            "DEP001", "\u4e00\u53f7\u4ed3\u5e93", "\u5728\u7528", "\u793a\u4f8b\u884c", "是", "0.00", "0.00", "0.00"
        ));
        return file("fixed-asset-template", format, rows);
    }

    public FixedAssetFileResponse export(String tenantCode, String format) {
        List<List<String>> rows = new ArrayList<>();
        rows.add(HEADERS);
        assetService.list(tenantCode).forEach(asset -> rows.add(toRow(asset)));
        return file(tenantCode + "-fixed-assets", format, rows);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public FixedAssetFileResponse export(FixedAssetExportRequest request) {
        if (!"csv".equals(request.format()) && !"xlsx".equals(request.format())) {
            throw exportInputError("文件格式只支持 CSV 或 Excel");
        }
        try (var scope = assetService.exportScope(request.tenantCode())) {
            var assets = resolveExportRows(request, assetService.cardsForExport(scope, request.tenantCode()));
            var rows = new ArrayList<List<String>>(assets.size() + 1);
            rows.add(HEADERS);
            for (FixedAsset asset : assets) {
                var row = toRow(asset);
                if ("csv".equals(request.format())) requireSafeCsvRow(row);
                else requireValidXlsxRow(row);
                rows.add(row);
            }
            var exported = file(request.tenantCode() + "-fixed-assets", request.format(), rows);
            String idList = String.join("\n", assets.stream().map(asset -> Long.toString(asset.assetId())).toList());
            String scopeHash = HexFormat.of().formatHex(sha256(idList.getBytes(StandardCharsets.UTF_8)));
            assetService.auditCardExport(scope, request, assets.size(), scopeHash);
            return new FixedAssetFileResponse(exported.fileName(), exported.contentType(), exported.content(), assets.size());
        }
    }

    private static List<FixedAsset> resolveExportRows(FixedAssetExportRequest request, List<FixedAsset> candidates) {
        return switch (request.scope()) {
            case SELECTED -> {
                if (request.filters() != null || request.assetIds() == null || request.assetIds().isEmpty()) {
                    throw exportInputError("请勾选资产后使用选中导出");
                }
                var ids = new HashSet<Long>();
                for (String id : request.assetIds()) {
                    if (id == null || !id.matches("[1-9][0-9]{0,18}")) throw exportInputError("勾选的资产标识无效");
                    try {
                        if (!ids.add(Long.parseLong(id))) throw exportInputError("勾选的资产标识重复");
                    } catch (NumberFormatException invalid) {
                        throw exportInputError("勾选的资产标识无效");
                    }
                }
                var selected = candidates.stream().filter(asset -> ids.contains(asset.assetId())).toList();
                if (selected.size() != ids.size()) throw exportInputError("部分勾选资产已不可用，请刷新列表后重选");
                yield selected;
            }
            case FILTERED -> {
                var filters = request.filters();
                if (request.assetIds() != null || filters == null) throw exportInputError("请明确导出筛选范围");
                validateExportFilters(filters);
                yield candidates.stream().filter(asset -> matchesExportFilters(asset, filters)).toList();
            }
        };
    }

    private static void validateExportFilters(FixedAssetExportRequest.Filters filters) {
        if (hasText(filters.status()) && !Set.of("IN_USE", "IDLE", "MAINTENANCE", "DISPOSED").contains(filters.status())) {
            throw exportInputError("资产状态筛选值无效");
        }
        if (filters.purchasedFrom() != null && filters.purchasedThrough() != null
            && filters.purchasedFrom().isAfter(filters.purchasedThrough())) {
            throw exportInputError("购置日期开始不能晚于结束");
        }
    }

    private static boolean matchesExportFilters(FixedAsset asset, FixedAssetExportRequest.Filters filters) {
        return (!hasText(filters.keyword()) || Objects.toString(asset.assetCode(), "").contains(filters.keyword())
                || Objects.toString(asset.assetName(), "").contains(filters.keyword()))
            && (!hasText(filters.categoryCode()) || filters.categoryCode().equals(asset.categoryCode()))
            && (!hasText(filters.departmentCode()) || filters.departmentCode().equals(asset.dimensionsOrEmpty().get("DEPARTMENT")))
            && (!hasText(filters.status()) || filters.status().equals(asset.status()))
            && (!filters.fullyDepreciatedOnly() || asset.fullyDepreciated())
            && (filters.purchasedFrom() == null || asset.purchaseDate() != null && !asset.purchaseDate().isBefore(filters.purchasedFrom()))
            && (filters.purchasedThrough() == null || asset.purchaseDate() != null && !asset.purchaseDate().isAfter(filters.purchasedThrough()));
    }

    private static boolean hasText(String value) { return value != null && !value.isBlank(); }

    private static void requireSafeCsvRow(List<String> row) {
        for (int column : CSV_TEXT_COLUMNS) {
            String value = row.get(column);
            if (!Objects.equals(value, CsvRecords.spreadsheetText(value))) {
                throw exportInputError("所选范围含无法安全导出为 CSV 的文本，请选择 Excel");
            }
        }
    }

    private static void requireValidXlsxRow(List<String> row) {
        if (row.stream().anyMatch(value -> value.length() > 32_767 || value.codePoints().anyMatch(
            cp -> cp < 32 && cp != '\t' && cp != '\n' && cp != '\r'
                || (cp >= 0xD800 && cp <= 0xDFFF) || cp == 0xFFFE || cp == 0xFFFF))) {
            throw exportInputError("所选范围含无法保存为 Excel 单元格的内容");
        }
    }

    private static BusinessException exportInputError(String message) {
        return new BusinessException(4633, message, HttpStatus.BAD_REQUEST);
    }

    public FixedAssetImportResult importCsv(String tenantCode, byte[] content) {
        return importRows(tenantCode, readCsv(content));
    }

    private List<NumberedRow> readCsv(byte[] content) {
        try {
            String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(content)).toString();
            return CsvRecords.parseNumbered(text, 4631);
        } catch (CharacterCodingException invalid) {
            throw new BusinessException(4631, "CSV 文件须使用 UTF-8 编码", HttpStatus.BAD_REQUEST);
        }
    }

    private List<NumberedRow> readExcel(byte[] content) {
        return VoucherXlsxSupport.readPlainNumberedRows(content, HEADERS.size(), MAX_XLSX_EXPANDED_BYTES)
            .stream().map(row -> new NumberedRow(row.rowNumber(), row.cells())).toList();
    }

    private byte[] pasteBytes(String content) {
        if (content == null || content.isBlank()) {
            throw new BusinessException(4630, "\u8bf7\u7c98\u8d34\u9700\u8981\u5bfc\u5165\u7684\u5185\u5bb9", HttpStatus.BAD_REQUEST);
        }
        if (!StandardCharsets.UTF_8.newEncoder().canEncode(content)) {
            throw new BusinessException(4630, "粘贴内容包含无效字符", HttpStatus.BAD_REQUEST);
        }
        return content.getBytes(StandardCharsets.UTF_8);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public FixedAssetImportPreview previewFile(String tenantCode, String requestKey, byte[] content, boolean excel) {
        return preview(tenantCode, requestKey, content, excel ? "XLSX" : "CSV");
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public FixedAssetImportPreview previewPaste(String tenantCode, String requestKey, String content) {
        return preview(tenantCode, requestKey, pasteBytes(content), "PASTE");
    }

    private FixedAssetImportPreview preview(String tenantCode, String requestKey, byte[] content, String format) {
        requireRequestKey(requestKey);
        byte[] identity = format.getBytes(StandardCharsets.UTF_8);
        byte[] contentHash = sha256(content);
        try (var scope = assetService.importScope(tenantCode)) {
            if (scope == null || batches == null) throw new TenantLifecycleFenceException("资产导入批次能力未装配");
            var batch = batches.findAssetCardBatch(scope, requestKey);
            if (batch != null) {
                batches.requireOriginal(batch, identity, contentHash);
            } else {
                ImportInput input = importInput("XLSX".equals(format) ? readExcel(content) : readCsv(content));
                var rows = new ArrayList<FixedAssetImportPreview.Row>();
                Set<String> availableNames = new HashSet<>();
                Set<String> availableCodes = new HashSet<>();
                for (NumberedRow source : input.rows()) {
                    String name = value(source.cells(), 1);
                    String error = null;
                    try {
                        var command = command(tenantCode, source, input.columns());
                        assetService.checkImportedCard(scope, command);
                        String code = command.assetCode();
                        if (availableNames.contains(name)) {
                            throw new BusinessException(4632, "同批资产名称重复", HttpStatus.BAD_REQUEST);
                        }
                        if (!code.isBlank() && !availableCodes.add(code)) {
                            throw new BusinessException(4601, "同批资产编码重复", HttpStatus.BAD_REQUEST);
                        }
                        availableNames.add(name);
                    } catch (BusinessException failure) {
                        if (!isRowError(failure)) throw failure;
                        error = failure.getMessage();
                    }
                    rows.add(new FixedAssetImportPreview.Row(source.rowNumber(), name, error));
                }
                batch = batches.insertAssetCardBatch(scope, requestKey, identity, contentHash,
                    templateVersion(input.columns()), encodePreview(rows));
            }
            if (!knownTemplateVersion(batch.templateVersion())) {
                throw new TenantLifecycleFenceException("资产导入原预览版本不可核");
            }
            return previewResponse(batch, requestKey, decodePreview(batch.frozenTarget()));
        }
    }

    private static FixedAssetImportPreview previewResponse(Batch batch, String requestKey, List<FixedAssetImportPreview.Row> rows) {
        int invalid = (int) rows.stream().filter(row -> row.error() != null).count();
        return new FixedAssetImportPreview(Long.toString(batch.id()), requestKey, rows.size() - invalid, invalid, rows);
    }

    private static void requireRequestKey(String requestKey) {
        if (requestKey == null || requestKey.isBlank() || !StandardCharsets.UTF_8.newEncoder().canEncode(requestKey)
            || requestKey.getBytes(StandardCharsets.UTF_8).length > 256) {
            throw new BusinessException(4631, "导入请求标识无效", HttpStatus.BAD_REQUEST);
        }
    }

    private static byte[] sha256(byte[] content) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(content);
        } catch (NoSuchAlgorithmException missing) {
            throw new IllegalStateException("缺少 SHA-256 摘要算法", missing);
        }
    }

    private static String encodePreview(List<FixedAssetImportPreview.Row> rows) {
        try {
            return PREVIEW_JSON.writeValueAsString(rows);
        } catch (JsonProcessingException invalid) {
            throw new TenantLifecycleFenceException("资产导入预览无法保存");
        }
    }

    private static List<FixedAssetImportPreview.Row> decodePreview(String json) {
        try {
            return List.copyOf(PREVIEW_JSON.readValue(json, new TypeReference<List<FixedAssetImportPreview.Row>>() {}));
        } catch (JsonProcessingException | NullPointerException invalid) {
            throw new TenantLifecycleFenceException("资产导入原预览内容不可核");
        }
    }

    public FixedAssetImportReceipt confirmFile(String tenantCode, String requestKey, String batchId,
        byte[] content, boolean excel) {
        return confirm(tenantCode, requestKey, batchId, content, excel ? "XLSX" : "CSV");
    }

    public FixedAssetImportReceipt confirmPaste(String tenantCode, String requestKey, String batchId, String content) {
        return confirm(tenantCode, requestKey, batchId, pasteBytes(content), "PASTE");
    }

    public FixedAssetImportReceipt importReceipt(String tenantCode, String requestKey, String batchId) {
        return withBatch(tenantCode, requestKey, batchId, (scope, batch) -> receipt(scope, batch, requestKey, false));
    }

    private FixedAssetImportReceipt confirm(String tenantCode, String requestKey, String batchId, byte[] content, String format) {
        byte[] identity = format.getBytes(StandardCharsets.UTF_8);
        byte[] hash = sha256(content);
        var preview = withBatch(tenantCode, requestKey, batchId, (scope, batch) -> {
            batches.requireOriginal(batch, identity, hash);
            return batch.state() == Status.PROCESSING
                ? new ConfirmedPreview(batch.templateVersion(), decodePreview(batch.frozenTarget())) : null;
        });
        if (preview == null) return importReceipt(tenantCode, requestKey, batchId);

        ImportInput input = importInput("XLSX".equals(format) ? readExcel(content) : readCsv(content));
        var previewRows = preview.rows();
        if (!preview.templateVersion().equals(templateVersion(input.columns()))) throw invalidReceipt();
        if (input.rows().size() != previewRows.size()) throw invalidReceipt();
        for (int index = 0; index < previewRows.size(); index++) {
            var previewRow = previewRows.get(index);
            var source = input.rows().get(index);
            if (source.rowNumber() != previewRow.rowNumber() || !value(source.cells(), 1).equals(previewRow.assetName())) {
                throw invalidReceipt();
            }
        }
        for (int index = 0; index < previewRows.size(); index++) {
            var previewRow = previewRows.get(index);
            var source = input.rows().get(index);
            try {
                submitRow(tenantCode, requestKey, batchId, source, input.columns(), previewRow.error());
            } catch (RejectedAssetRow rejected) {
                submitRow(tenantCode, requestKey, batchId, source, input.columns(), rejected.getMessage());
            }
        }
        return withBatch(tenantCode, requestKey, batchId, (scope, batch) -> receipt(scope, batch, requestKey, true));
    }

    private void submitRow(String tenantCode, String requestKey, String batchId,
        NumberedRow source, int columns, String error) {
        withBatch(tenantCode, requestKey, batchId, (scope, batch) -> {
            String key = sourceKey(batch, source.rowNumber());
            if (batches.findAssetCardRow(scope, batch, key) != null) return null;
            if (batch.state() != Status.PROCESSING) throw invalidReceipt();
            FixedAsset asset = null;
            if (error == null) {
                try {
                    var costSource = FixedAssetCostBasis.source("导入资产卡片", batch.actorUserId(), FixedAssetService.cardCostRequestId())
                        .put("batchId", Long.toString(batch.id())).put("sourceRowKey", key)
                        .put("templateVersion", batch.templateVersion())
                        .put("contentSha256", java.util.HexFormat.of().formatHex(batch.fileSha256()));
                    asset = assetService.createImportedCard(scope, command(tenantCode, source, columns), costSource);
                } catch (BusinessException failure) {
                    if (!isRowError(failure)) throw failure;
                    throw new RejectedAssetRow(failure);
                }
            }
            String status = asset == null ? "FAILED" : "SUCCEEDED";
            batches.insertAssetCardRow(scope, batch, new RowResult(key, status,
                writeReceiptJson(new StoredRow(source.rowNumber(), asset, error))));
            return null;
        });
    }

    private <T> T withBatch(String tenantCode, String requestKey, String batchId, BiFunction<AssetBusinessScope, Batch, T> work) {
        requireRequestKey(requestKey);
        if (batchId == null || !batchId.matches("[1-9][0-9]{0,18}")) {
            throw new BusinessException(4631, "导入批次标识无效", HttpStatus.BAD_REQUEST);
        }
        if (batches == null || importTransaction == null) throw invalidReceipt();
        return importTransaction.execute(transaction -> {
            try (var scope = assetService.importScope(tenantCode)) {
                if (scope == null) throw invalidReceipt();
                var batch = batches.findAssetCardBatch(scope, requestKey);
                if (batch == null || !Long.toString(batch.id()).equals(batchId)) {
                    throw new BusinessException(4631, "未找到对应的原导入预览", HttpStatus.NOT_FOUND);
                }
                if (!knownTemplateVersion(batch.templateVersion())) throw invalidReceipt();
                return work.apply(scope, batch);
            }
        });
    }

    private FixedAssetImportReceipt receipt(AssetBusinessScope scope, Batch batch, String requestKey, boolean finish) {
        Map<String, RowResult> byKey = new HashMap<>();
        for (RowResult row : batches.listAssetCardRows(scope, batch)) {
            if (byKey.putIfAbsent(row.key(), row) != null) throw invalidReceipt();
        }
        var assets = new ArrayList<FixedAsset>();
        var errors = new ArrayList<FixedAssetImportError>();
        int remaining = 0;
        var previewRows = decodePreview(batch.frozenTarget());
        for (var preview : previewRows) {
            RowResult stored = byKey.remove(sourceKey(batch, preview.rowNumber()));
            if (stored == null) {
                remaining++;
                continue;
            }
            StoredRow row = readReceiptJson(stored.json(), StoredRow.class);
            if (row.rowNumber() != preview.rowNumber()) throw invalidReceipt();
            if ("SUCCEEDED".equals(stored.status()) && row.asset() != null && row.error() == null
                && preview.error() == null && row.asset().assetId() > 0
                && scope.getTenantCode().equals(row.asset().tenantCode()) && preview.assetName().equals(row.asset().assetName())) {
                assets.add(row.asset());
            } else if ("FAILED".equals(stored.status()) && row.asset() == null && row.error() != null
                && (preview.error() == null || preview.error().equals(row.error()))) {
                errors.add(new FixedAssetImportError(row.rowNumber(), row.error()));
            } else {
                throw invalidReceipt();
            }
        }
        if (!byKey.isEmpty()) throw invalidReceipt();

        Status status = batch.state();
        Status completed = errors.isEmpty() ? Status.COMPLETED : Status.COMPLETED_WITH_ERRORS;
        var summary = new ImportSummary(assets.size(), errors.size());
        if (status != Status.PROCESSING) {
            if (remaining != 0 || status != completed || !summary.equals(readReceiptJson(batch.resultJson(), ImportSummary.class))) {
                throw invalidReceipt();
            }
        } else if (finish) {
            if (remaining != 0) throw invalidReceipt();
            batches.finishAssetCardBatch(scope, batch, completed, writeReceiptJson(summary));
            status = completed;
        }
        var result = new FixedAssetImportResult(assets.size(), errors.size(), List.copyOf(errors), List.copyOf(assets));
        return new FixedAssetImportReceipt(Long.toString(batch.id()), requestKey, status.name(), remaining,
            previewResponse(batch, requestKey, previewRows), result);
    }

    private static String sourceKey(Batch batch, int rowNumber) {
        if (rowNumber <= 0) throw invalidReceipt();
        return switch (new String(batch.requestBody(), StandardCharsets.UTF_8)) {
            case "CSV" -> "CSV:" + rowNumber;
            case "PASTE" -> "PASTE:" + rowNumber;
            case "XLSX" -> "XLSX:sheet1:" + rowNumber;
            default -> throw invalidReceipt();
        };
    }

    private String writeReceiptJson(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException invalid) {
            throw invalidReceipt();
        }
    }

    private <T> T readReceiptJson(String value, Class<T> type) {
        try {
            T result = json.readValue(value, type);
            if (result == null) throw invalidReceipt();
            return result;
        } catch (JsonProcessingException invalid) {
            throw invalidReceipt();
        }
    }

    private static TenantLifecycleFenceException invalidReceipt() {
        return new TenantLifecycleFenceException("资产导入原批次或行结果无法核实");
    }

    private record StoredRow(int rowNumber, FixedAsset asset, String error) {}
    private record ConfirmedPreview(String templateVersion, List<FixedAssetImportPreview.Row> rows) {}
    private record ImportSummary(int successCount, int failureCount) {}

    private static final class RejectedAssetRow extends RuntimeException {
        private RejectedAssetRow(BusinessException cause) { super(cause.getMessage(), cause); }
    }

    private record ImportInput(List<NumberedRow> rows, int columns) {}

    private ImportInput importInput(List<NumberedRow> sourceRows) {
        List<NumberedRow> rows = sourceRows.stream()
            .filter(row -> row.cells().stream().anyMatch(cell -> !cell.isBlank())).toList();
        if (rows.isEmpty()) {
            throw new BusinessException(4631, "\u5bfc\u5165\u6587\u4ef6\u4e0d\u80fd\u4e3a\u7a7a", HttpStatus.BAD_REQUEST);
        }
        var header = rows.getFirst().cells();
        if (!header.equals(HEADERS) && !header.equals(HEADERS.subList(0, LEGACY_COLUMN_COUNT))
            && !header.equals(HEADERS.subList(0, LEGACY_COLUMN_COUNT - 1))) {
            throw new BusinessException(4631, "资产导入表头与模板不一致，请使用资产卡片导入模板", HttpStatus.BAD_REQUEST);
        }
        return new ImportInput(rows.subList(1, rows.size()), header.size());
    }

    private static String templateVersion(int columns) {
        return columns == HEADERS.size() ? IMPORT_TEMPLATE_VERSION : LEGACY_IMPORT_TEMPLATE_VERSION;
    }

    private static boolean knownTemplateVersion(String version) {
        return IMPORT_TEMPLATE_VERSION.equals(version) || LEGACY_IMPORT_TEMPLATE_VERSION.equals(version);
    }

    private FixedAssetImportResult importRows(String tenantCode, List<NumberedRow> sourceRows) {
        ImportInput input = importInput(sourceRows);
        List<FixedAssetImportError> errors = new ArrayList<>();
        List<FixedAsset> imported = new ArrayList<>();
        for (NumberedRow source : input.rows()) {
            try {
                imported.add(assetService.createImportedCard(command(tenantCode, source, input.columns())));
            } catch (BusinessException failure) {
                if (!isRowError(failure)) throw failure;
                errors.add(new FixedAssetImportError(source.rowNumber(), failure.getMessage()));
            }
        }
        return new FixedAssetImportResult(imported.size(), errors.size(), List.copyOf(errors), List.copyOf(imported));
    }

    private static boolean isRowError(BusinessException failure) {
        return failure.status().is4xxClientError() && failure.status() != HttpStatus.UNAUTHORIZED
            && failure.status() != HttpStatus.FORBIDDEN;
    }

    private FixedAssetCommand command(String tenantCode, NumberedRow source, int columns) {
        List<String> row = source.cells();
        if (row.size() > columns) {
            throw new BusinessException(4631, "本行超出模板列数", HttpStatus.BAD_REQUEST);
        }
        String departmentCode = value(row, 16);
        try {
            return new FixedAssetCommand(
                tenantCode, value(row, 0), value(row, 1), value(row, 2), value(row, 3), value(row, 4), value(row, 5),
                LocalDate.parse(value(row, 6)), LocalDate.parse(value(row, 7)), amount(row, 8, true), amount(row, 9, false),
                amount(row, 10, false), amount(row, 11, false), value(row, 12), integer(row, 13), nullableAmount(row, 14),
                nullableAmount(row, 15), enabled(value(row, 20)), null, value(row, 17), status(value(row, 18)),
                departmentCode.isBlank() ? Map.of() : Map.of("DEPARTMENT", departmentCode), value(row, 19),
                nullableAmount(row, 21), nullableAmount(row, 22), nullableAmount(row, 23)
            );
        } catch (DateTimeParseException invalidDate) {
            throw new BusinessException(4631, "购置日期和启用日期须使用有效日期（yyyy-MM-dd）", HttpStatus.BAD_REQUEST);
        } catch (NumberFormatException invalidNumber) {
            throw new BusinessException(4631, "金额、年限、残值率或总工作量格式不正确", HttpStatus.BAD_REQUEST);
        }
    }

    private FixedAssetFileResponse file(String baseName, String format, List<List<String>> rows) {
        if ("xlsx".equalsIgnoreCase(format) || "excel".equalsIgnoreCase(format)) {
            return new FixedAssetFileResponse(baseName + ".xlsx", XLSX_TYPE, FixedAssetXlsxSupport.toBase64Workbook(rows));
        }
        if (!"csv".equalsIgnoreCase(format)) {
            throw new BusinessException(4633, "\u6587\u4ef6\u683c\u5f0f\u53ea\u652f\u6301 CSV \u6216 Excel", HttpStatus.BAD_REQUEST);
        }
        StringBuilder content = new StringBuilder();
        rows.forEach(row -> content.append(row.stream().map(this::csv).collect(Collectors.joining(","))).append('\n'));
        return new FixedAssetFileResponse(baseName + ".csv", "text/csv;charset=UTF-8", content.toString());
    }

    private List<String> toRow(FixedAsset asset) {
        return List.of(
            Objects.toString(asset.assetCode(), ""), Objects.toString(asset.assetName(), ""), Objects.toString(asset.categoryCode(), ""),
            Objects.toString(asset.specification(), ""), Objects.toString(asset.manufacturer(), ""), Objects.toString(asset.factoryNumber(), ""),
            Objects.toString(asset.purchaseDate(), ""), Objects.toString(asset.capitalizationDate(), ""), text(asset.originalValue()), text(asset.taxAmount()),
            text(asset.freightAmount()), text(asset.installationAmount()), Objects.toString(asset.depreciationMethod(), ""), String.valueOf(asset.defaultUsefulYears()),
            text(asset.residualRate()), text(asset.totalWorkload()), asset.dimensionsOrEmpty().getOrDefault("DEPARTMENT", ""),
            Objects.toString(asset.location(), ""), asset.status() == null ? "" : displayStatus(asset.status()),
            Objects.toString(asset.remark(), ""), asset.autoDepreciationEnabled() == null ? ""
                : asset.autoDepreciationEnabled() ? "是" : "否",
            text(asset.capitalizableTaxAmount()), text(asset.deductibleTaxAmount()), text(asset.otherCapitalizableAmount())
        );
    }

    private boolean enabled(String value) {
        return switch (value.toUpperCase(Locale.ROOT)) {
            case "", "是", "Y", "YES", "TRUE", "1" -> true;
            case "否", "N", "NO", "FALSE", "0" -> false;
            default -> throw new BusinessException(4631, "参与自动折旧应填写是或否", HttpStatus.BAD_REQUEST);
        };
    }

    private String csv(String value) {
        String normalized = value == null ? "" : value;
        if (normalized.contains(",") || normalized.contains("\"") || normalized.contains("\n") || normalized.contains("\r")) {
            return "\"" + normalized.replace("\"", "\"\"") + "\"";
        }
        return normalized;
    }

    private String value(List<String> row, int index) {
        return index < row.size() && row.get(index) != null ? row.get(index).trim() : "";
    }

    private BigDecimal amount(List<String> row, int index, boolean required) {
        String value = value(row, index);
        if (value.isBlank()) {
            if (required) {
                throw new BusinessException(4631, "原值不能为空", HttpStatus.BAD_REQUEST);
            }
            return BigDecimal.ZERO;
        }
        return new BigDecimal(value);
    }

    private BigDecimal nullableAmount(List<String> row, int index) {
        String value = value(row, index);
        return value.isBlank() ? null : new BigDecimal(value);
    }

    private int integer(List<String> row, int index) {
        String value = value(row, index);
        return value.isBlank() ? 0 : Integer.parseInt(value);
    }

    private String status(String value) {
        return switch (value) {
            case "", "IN_USE", "\u5728\u7528" -> "IN_USE";
            case "IDLE", "\u95f2\u7f6e" -> "IDLE";
            case "MAINTENANCE", "\u7ef4\u4fee" -> "MAINTENANCE";
            default -> value;
        };
    }

    private String displayStatus(String value) {
        return switch (value) {
            case "IN_USE" -> "\u5728\u7528";
            case "IDLE" -> "\u95f2\u7f6e";
            case "MAINTENANCE" -> "\u7ef4\u4fee";
            default -> value;
        };
    }

    private String text(BigDecimal value) {
        return value == null ? "" : value.toPlainString();
    }
}
