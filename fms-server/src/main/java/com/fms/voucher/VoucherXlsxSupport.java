package com.fms.voucher;

import com.fms.common.exception.BusinessException;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.springframework.http.HttpStatus;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.helpers.DefaultHandler;

public final class VoucherXlsxSupport {
    private static final int MAX_EXCEL_ROW = 1_048_576;
    private static final int MAX_EXCEL_COLUMN = 16_384;
    private static final Pattern ROW_REFERENCE = Pattern.compile("[1-9][0-9]{0,6}");
    private static final Pattern CELL_REFERENCE = Pattern.compile("([A-Z]{1,3})([1-9][0-9]{0,6})");

    private VoucherXlsxSupport() {
    }

    public static String toBase64Workbook(List<List<String>> rows) {
        return Base64.getEncoder().encodeToString(toWorkbook("凭证导入", rows));
    }

    public static byte[] toWorkbook(String sheetName, List<List<String>> rows) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (ZipOutputStream zip = new ZipOutputStream(out, StandardCharsets.UTF_8)) {
                put(zip, "[Content_Types].xml", """
                    <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                    <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
                      <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
                      <Default Extension="xml" ContentType="application/xml"/>
                      <Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>
                      <Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>
                    </Types>
                    """);
                put(zip, "_rels/.rels", """
                    <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                    <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                      <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>
                    </Relationships>
                    """);
                put(zip, "xl/workbook.xml", """
                    <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                    <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                      <sheets><sheet name="%s" sheetId="1" r:id="rId1"/></sheets>
                    </workbook>
                    """.formatted(escape(sheetName)));
                put(zip, "xl/_rels/workbook.xml.rels", """
                    <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                    <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                      <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>
                    </Relationships>
                    """);
                put(zip, "xl/worksheets/sheet1.xml", sheetXml(rows));
            }
            return out.toByteArray();
        } catch (Exception exception) {
            throw new BusinessException(2431, "生成 Excel 文件失败", HttpStatus.INTERNAL_SERVER_ERROR);
        }
    }

    public static List<List<String>> readRows(byte[] bytes) {
        return readRows(bytes, 0, 0);
    }

    public static List<List<String>> readPlainRows(byte[] bytes, int maxColumns, int maxExpandedBytes) {
        if (maxColumns <= 0 || maxExpandedBytes <= 0) throw new IllegalArgumentException("Excel读取边界无效");
        return readRows(bytes, maxColumns, maxExpandedBytes);
    }

    public record PlainRow(int rowNumber, List<String> cells) {}

    /** 为导入逐行结果保留 Excel 中实际声明的行号，包括空行间隔。 */
    public static List<PlainRow> readPlainNumberedRows(byte[] bytes, int maxColumns, int maxExpandedBytes) {
        if (maxColumns <= 0 || maxExpandedBytes <= 0) throw new IllegalArgumentException("Excel读取边界无效");
        return readRows(bytes, maxColumns, maxExpandedBytes, true);
    }

    private static List<List<String>> readRows(byte[] bytes, int maxColumns, int maxExpandedBytes) {
        List<List<String>> rows = new ArrayList<>();
        for (PlainRow row : readRows(bytes, maxColumns, maxExpandedBytes, false)) {
            rows.add(row.cells());
        }
        return rows;
    }

    private static List<PlainRow> readRows(byte[] bytes, int maxColumns, int maxExpandedBytes, boolean numbered) {
        try {
            Map<String, byte[]> entries = unzip(bytes, maxExpandedBytes, numbered);
            List<String> sharedStrings = parseSharedStrings(entries.get("xl/sharedStrings.xml"), numbered);
            byte[] sheetBytes = entries.get("xl/worksheets/sheet1.xml");
            if (sheetBytes == null) {
                throw new BusinessException(2432, "Excel 文件缺少工作表", HttpStatus.BAD_REQUEST);
            }
            Document sheet = xml(sheetBytes, numbered);
            if (maxColumns > 0) rejectFormulas(sheet);
            if (numbered && (!"worksheet".equals(sheet.getDocumentElement().getLocalName())
                || sheet.getElementsByTagNameNS("*", "sheetData").getLength() != 1)) {
                throw invalidPosition();
            }
            NodeList rowNodes = numbered ? sheet.getElementsByTagNameNS("*", "row") : sheet.getElementsByTagName("row");
            List<PlainRow> rows = new ArrayList<>();
            int previousRow = 0;
            int positionedCells = 0;
            for (int index = 0; index < rowNodes.getLength(); index++) {
                Element row = (Element) rowNodes.item(index);
                int rowNumber = 0;
                if (numbered) {
                    Node parent = row.getParentNode();
                    if (!"sheetData".equals(parent.getLocalName()) || parent.getParentNode() != sheet.getDocumentElement()) {
                        throw invalidPosition();
                    }
                    if (row.hasAttribute("r")) rowNumber = excelRow(row.getAttribute("r"));
                }
                Map<Integer, String> values = new HashMap<>();
                NodeList cells = elements(row, "c", numbered);
                int maxColumn = -1;
                for (int cellIndex = 0; cellIndex < cells.getLength(); cellIndex++) {
                    Element cell = (Element) cells.item(cellIndex);
                    String reference = cell.getAttribute("r");
                    int column;
                    if (numbered) {
                        var coordinates = CELL_REFERENCE.matcher(reference);
                        if (cell.getParentNode() != row || !coordinates.matches()) throw invalidPosition();
                        int cellRow = excelRow(coordinates.group(2));
                        if (rowNumber != 0 && rowNumber != cellRow) throw invalidPosition();
                        rowNumber = cellRow;
                        column = columnIndex(coordinates.group(1));
                        if (column <= maxColumn || column >= MAX_EXCEL_COLUMN) throw invalidPosition();
                    } else {
                        if (maxColumns > 0 && !reference.matches("[A-Z]{1,3}[1-9][0-9]*")) {
                            throw new BusinessException(2433, "补录工作表的单元格位置无效", HttpStatus.BAD_REQUEST);
                        }
                        column = columnIndex(reference);
                    }
                    if (maxColumns > 0 && (column < 0 || column >= maxColumns || values.containsKey(column))) {
                        throw new BusinessException(2433, "补录工作表存在超出模板或重复的单元格", HttpStatus.BAD_REQUEST);
                    }
                    maxColumn = Math.max(maxColumn, column);
                    values.put(column, cellValue(cell, sharedStrings, numbered));
                }
                if (numbered && rowNumber <= previousRow) throw invalidPosition();
                previousRow = rowNumber;
                positionedCells += cells.getLength();
                List<String> rowValues = new ArrayList<>();
                for (int column = 0; column <= maxColumn; column++) {
                    rowValues.add(values.getOrDefault(column, ""));
                }
                rows.add(new PlainRow(rowNumber, rowValues));
            }
            if (numbered && positionedCells != sheet.getElementsByTagNameNS("*", "c").getLength()) {
                throw invalidPosition();
            }
            return rows;
        } catch (BusinessException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new BusinessException(2433, "Excel 文件格式错误，请使用下载的模板格式", HttpStatus.BAD_REQUEST);
        }
    }

    private static int excelRow(String reference) {
        if (!ROW_REFERENCE.matcher(reference).matches()) throw invalidPosition();
        int value = Integer.parseInt(reference);
        if (value > MAX_EXCEL_ROW) throw invalidPosition();
        return value;
    }

    private static BusinessException invalidPosition() {
        return new BusinessException(2433, "Excel 工作表的行或单元格位置无效", HttpStatus.BAD_REQUEST);
    }

    private static void rejectFormulas(Document sheet) {
        if (sheet.getElementsByTagName("f").getLength() > 0 || sheet.getElementsByTagNameNS("*", "f").getLength() > 0) {
            throw new BusinessException(2433, "请将补录表中的公式替换为填写结果", HttpStatus.BAD_REQUEST);
        }
    }

    private static String sheetXml(List<List<String>> rows) {
        StringBuilder xml = new StringBuilder("""
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
              <sheetData>
            """);
        for (int rowIndex = 0; rowIndex < rows.size(); rowIndex++) {
            xml.append("<row r=\"").append(rowIndex + 1).append("\">");
            List<String> row = rows.get(rowIndex);
            for (int columnIndex = 0; columnIndex < row.size(); columnIndex++) {
                xml.append("<c r=\"")
                    .append(columnName(columnIndex))
                    .append(rowIndex + 1)
                    .append("\" t=\"inlineStr\"><is><t>")
                    .append(escape(row.get(columnIndex)))
                    .append("</t></is></c>");
            }
            xml.append("</row>");
        }
        xml.append("</sheetData></worksheet>");
        return xml.toString();
    }

    private static void put(ZipOutputStream zip, String name, String content) throws java.io.IOException {
        ZipEntry entry = new ZipEntry(name);
        entry.setTimeLocal(java.time.LocalDateTime.of(2000, 1, 1, 0, 0));
        zip.putNextEntry(entry);
        zip.write(content.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }

    private static Map<String, byte[]> unzip(byte[] bytes, int maxExpandedBytes, boolean numbered) throws Exception {
        Map<String, byte[]> entries = new HashMap<>();
        Set<String> seen = numbered ? new HashSet<>() : Set.of();
        int remaining = maxExpandedBytes;
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(bytes), StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                String name = entry.getName();
                if (numbered && !seen.add(name.toLowerCase(Locale.ROOT))) {
                    throw new BusinessException(2433, "Excel 文件包含重复内容", HttpStatus.BAD_REQUEST);
                }
                byte[] contents = numbered ? zip.readNBytes(remaining)
                    : maxExpandedBytes > 0 ? zip.readNBytes(remaining + 1) : zip.readAllBytes();
                if (maxExpandedBytes > 0 && (contents.length > remaining || entries.containsKey(name)
                    || (numbered && zip.read() != -1))) {
                    throw new BusinessException(2433, "补录文件展开过大或包含重复内容", HttpStatus.BAD_REQUEST);
                }
                if (numbered) verifyPlainPart(name, contents);
                if (maxExpandedBytes == 0 || "xl/sharedStrings.xml".equals(name) || "xl/worksheets/sheet1.xml".equals(name)) {
                    entries.put(name, contents);
                }
                if (maxExpandedBytes > 0) remaining -= contents.length;
            }
        }
        return entries;
    }

    private static void verifyPlainPart(String name, byte[] contents) throws Exception {
        String path = name.toLowerCase(Locale.ROOT);
        if (isActiveWorkbookPart(path) || path.startsWith("xl/embeddings/")) throw nonPlainWorkbook();
        if ("[content_types].xml".equals(path) || path.endsWith(".rels")) {
            NodeList declarations = xml(contents, true).getDocumentElement().getElementsByTagNameNS("*", "*");
            for (int index = 0; index < declarations.getLength(); index++) {
                Element declaration = (Element) declarations.item(index);
                if (isActiveWorkbookPart(declaration.getAttribute("ContentType"))
                    || isActiveWorkbookPart(declaration.getAttribute("Type"))
                    || "External".equalsIgnoreCase(declaration.getAttribute("TargetMode"))) {
                    throw nonPlainWorkbook();
                }
            }
        } else if (path.startsWith("xl/worksheets/") && path.endsWith(".xml") && !"xl/worksheets/sheet1.xml".equals(name)) {
            rejectFormulas(xml(contents, true));
        }
    }

    private static boolean isActiveWorkbookPart(String value) {
        String normalized = value.toLowerCase(Locale.ROOT);
        return normalized.contains("macroenabled") || normalized.contains("macrosheet") || normalized.contains("vbaproject")
            || normalized.contains("activex") || normalized.contains("oleobject") || normalized.contains("externallink")
            || normalized.contains("dialogsheet");
    }

    private static BusinessException nonPlainWorkbook() {
        return new BusinessException(2433, "Excel 文件含非普通工作表内容", HttpStatus.BAD_REQUEST);
    }

    private static List<String> parseSharedStrings(byte[] bytes, boolean numbered) throws Exception {
        if (bytes == null) {
            return List.of();
        }
        Document document = xml(bytes, numbered);
        NodeList items = numbered ? document.getElementsByTagNameNS("*", "si") : document.getElementsByTagName("si");
        List<String> values = new ArrayList<>();
        for (int index = 0; index < items.getLength(); index++) {
            Element item = (Element) items.item(index);
            if (numbered) {
                values.add(spreadsheetText(item));
                continue;
            }
            NodeList texts = item.getElementsByTagName("t");
            StringBuilder value = new StringBuilder();
            for (int textIndex = 0; textIndex < texts.getLength(); textIndex++) {
                value.append(texts.item(textIndex).getTextContent());
            }
            values.add(value.toString());
        }
        return values;
    }

    private static Document xml(byte[] bytes, boolean numbered) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setNamespaceAware(numbered);
        var builder = factory.newDocumentBuilder();
        if (numbered) builder.setErrorHandler(new DefaultHandler());
        return builder.parse(new ByteArrayInputStream(bytes));
    }

    private static String cellValue(Element cell, List<String> sharedStrings, boolean numbered) {
        String type = cell.getAttribute("t");
        if ("inlineStr".equals(type)) {
            if (numbered) {
                NodeList strings = elements(cell, "is", true);
                return strings.getLength() == 0 ? "" : spreadsheetText((Element) strings.item(0));
            }
            NodeList texts = cell.getElementsByTagName("t");
            return texts.getLength() == 0 ? "" : texts.item(0).getTextContent();
        }
        NodeList values = elements(cell, "v", numbered);
        String value = values.getLength() == 0 ? "" : values.item(0).getTextContent();
        if ("s".equals(type) && !value.isBlank()) {
            int index = Integer.parseInt(value);
            if (numbered && (index < 0 || index >= sharedStrings.size())) throw nonPlainWorkbook();
            return index >= 0 && index < sharedStrings.size() ? sharedStrings.get(index) : "";
        }
        return value;
    }

    private static NodeList elements(Element parent, String name, boolean numbered) {
        return numbered ? parent.getElementsByTagNameNS("*", name) : parent.getElementsByTagName(name);
    }

    private static String spreadsheetText(Element string) {
        StringBuilder value = new StringBuilder();
        NodeList texts = elements(string, "t", true);
        for (int index = 0; index < texts.getLength(); index++) {
            Node text = texts.item(index);
            Node parent = text.getParentNode();
            if (parent == string || ("r".equals(parent.getLocalName()) && parent.getParentNode() == string)) {
                value.append(text.getTextContent());
            }
        }
        return value.toString();
    }

    private static int columnIndex(String cellReference) {
        String letters = cellReference == null ? "" : cellReference.replaceAll("[^A-Z]", "");
        if (letters.isBlank()) {
            return 0;
        }
        int value = 0;
        for (int index = 0; index < letters.length(); index++) {
            value = value * 26 + (letters.charAt(index) - 'A' + 1);
        }
        return value - 1;
    }

    private static String columnName(int index) {
        StringBuilder name = new StringBuilder();
        int current = index + 1;
        while (current > 0) {
            int remainder = (current - 1) % 26;
            name.append((char) ('A' + remainder));
            current = (current - 1) / 26;
        }
        return name.reverse().toString();
    }

    private static String escape(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;");
    }
}
