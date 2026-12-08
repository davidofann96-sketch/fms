package com.fms.voucher;

import com.fms.common.exception.BusinessException;
import com.fms.common.file.CsvRecords;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipInputStream;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import org.springframework.http.HttpStatus;

final class VoucherImportFile {
    enum Format { CSV, XLSX, PASTE }
    static final String VERSION = "VOUCHER_IMPORT_V1";

    private final Map<String, List<VoucherImportBatchResult.Row>> groups = new LinkedHashMap<>();
    private final Set<Integer> validatedRows = new HashSet<>();
    private final Set<String> validatedGroups = new HashSet<>();
    private String worksheet;
    private boolean batchRejected;

    List<CsvRecords.NumberedRow> read(byte[] content, Format format, int columns) {
        if (format == Format.XLSX) {
            var rows = VoucherXlsxSupport.readPlainNumberedRows(content, columns, 8 * 1024 * 1024);
            worksheet = readTemplateSheet(content);
            return rows.stream()
                .map(row -> new CsvRecords.NumberedRow(row.rowNumber(), row.cells())).toList();
        }
        try {
            return CsvRecords.parseNumbered(StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(content)).toString(), 2433);
        } catch (CharacterCodingException invalid) {
            throw new BusinessException(2433, "CSV 文件必须使用 UTF-8 编码", HttpStatus.BAD_REQUEST);
        }
    }

    // 原模板只有一张工作表。共用读取器解析 sheet1，整文件导入还须核实际工作簿的引用，防止遗漏其他表。
    private static String readTemplateSheet(byte[] checkedWorkbook) {
        String sheetId = null, sheetName = null;
        Map<String, String> targets = new LinkedHashMap<>();
        var xml = XMLInputFactory.newFactory();
        xml.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        xml.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        try (var zip = new ZipInputStream(new ByteArrayInputStream(checkedWorkbook), StandardCharsets.UTF_8)) {
            for (var part = zip.getNextEntry(); part != null; part = zip.getNextEntry()) {
                String path = part.getName();
                if (path.startsWith("xl/worksheets/") && path.endsWith(".xml") && !path.equals("xl/worksheets/sheet1.xml")) {
                    throw invalidWorkbook();
                }
                boolean book = path.equals("xl/workbook.xml");
                if (!book && !path.equals("xl/_rels/workbook.xml.rels")) continue;
                var reader = xml.createXMLStreamReader(new ByteArrayInputStream(zip.readAllBytes()));
                try {
                    while (reader.hasNext()) {
                        if (reader.next() != XMLStreamConstants.START_ELEMENT) continue;
                        if (book && reader.getLocalName().equals("sheet")) {
                            if (sheetName != null) throw invalidWorkbook();
                            sheetName = reader.getAttributeValue(null, "name");
                            sheetId = reader.getAttributeValue("http://schemas.openxmlformats.org/officeDocument/2006/relationships", "id");
                            if (sheetName == null || sheetName.isBlank() || sheetId == null || sheetId.isBlank()) throw invalidWorkbook();
                        } else if (!book && reader.getLocalName().equals("Relationship")) {
                            String type = reader.getAttributeValue(null, "Type");
                            if (type == null || !type.endsWith("/worksheet")) continue;
                            if (targets.putIfAbsent(reader.getAttributeValue(null, "Id"),
                                reader.getAttributeValue(null, "Target")) != null) throw invalidWorkbook();
                        }
                    }
                } finally { reader.close(); }
            }
        } catch (IOException | XMLStreamException invalid) { throw invalidWorkbook(); }
        String target = targets.get(sheetId);
        if (targets.size() != 1 || sheetId == null || !("worksheets/sheet1.xml".equals(target)
            || "/xl/worksheets/sheet1.xml".equals(target))) throw invalidWorkbook();
        return sheetName;
    }

    private static BusinessException invalidWorkbook() {
        return new BusinessException(2433, "请使用仅含一张凭证导入工作表的当前模板", HttpStatus.BAD_REQUEST);
    }

    static String rawCell(List<String> cells, int index) {
        return index < cells.size() && cells.get(index) != null ? cells.get(index) : "";
    }

    static byte[] pasteBytes(String text) {
        if (text == null || !StandardCharsets.UTF_8.newEncoder().canEncode(text)) {
            throw new BusinessException(2433, "粘贴内容须能完整表示为 UTF-8", HttpStatus.BAD_REQUEST);
        }
        return text.getBytes(StandardCharsets.UTF_8);
    }

    void observe(String group, int row, String source) {
        if (!group.isBlank()) groups.computeIfAbsent(group, unused -> new ArrayList<>())
            .add(new VoucherImportBatchResult.Row(row, worksheet, source, false));
    }

    void rowValidated(int row) { validatedRows.add(row); }
    void groupValidated(String group) { validatedGroups.add(group); }

    VoucherImportResult rejection(String message) {
        batchRejected = true;
        return new VoucherImportResult(0, 1, List.of(new VoucherImportError(0, message)), List.of(),
            validatedGroups.size(), validatedRows.size(), 0);
    }

    List<VoucherImportBatchResult.Group> results(VoucherImportResult outcome) {
        var results = new ArrayList<VoucherImportBatchResult.Group>(groups.size());
        Map<String, List<VoucherImportError>> errors = new LinkedHashMap<>();
        for (var error : outcome.errors()) errors.computeIfAbsent(error.importGroupNo(), unused -> new ArrayList<>()).add(error);
        for (var entry : groups.entrySet()) {
            String group = entry.getKey();
            var rows = entry.getValue().stream().map(row ->
                new VoucherImportBatchResult.Row(row.rowNumber(), row.worksheet(), row.sourceLineNo(), validatedRows.contains(row.rowNumber()))).toList();
            boolean valid = validatedGroups.contains(group);
            int ordinal = results.size() + 1;
            String voucher = outcome.successCount() == 0 ? null
                : Long.toString(outcome.importedVouchers().get(ordinal - 1).voucherId());
            String status = voucher != null ? "IMPORTED" : valid ? "VALIDATED" :
                batchRejected && !errors.containsKey(group) ? "NOT_VALIDATED" : "INVALID";
            results.add(new VoucherImportBatchResult.Group(group, ordinal, status,
                (int) rows.stream().filter(VoucherImportBatchResult.Row::validated).count(),
                voucher == null ? 0 : rows.size(), voucher, rows, List.copyOf(errors.getOrDefault(group, List.of()))));
        }
        return List.copyOf(results);
    }
}
