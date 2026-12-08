package com.fms.subject;

import com.fms.common.exception.BusinessException;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.springframework.http.HttpStatus;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

final class AccountingSubjectXlsxSupport {
    private static final Pattern CELL_REFERENCE = Pattern.compile("([A-Z]{1,3})([1-9][0-9]{0,6})");

    private AccountingSubjectXlsxSupport() {
    }

    static String toBase64Workbook(List<List<String>> rows) {
        return toBase64Workbook(rows, List.of());
    }

    static String toBase64ImportTemplate(List<List<String>> rows, List<List<String>> instructions) {
        return toBase64Workbook(rows, instructions);
    }

    private static String toBase64Workbook(List<List<String>> rows, List<List<String>> instructions) {
        boolean template = !instructions.isEmpty();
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
                      %s
                    </Types>
                    """.formatted(template ? """
                    <Override PartName="/xl/worksheets/sheet2.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>
                    """ : ""));
                put(zip, "_rels/.rels", """
                    <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                    <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                      <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>
                    </Relationships>
                    """);
                put(zip, "xl/workbook.xml", """
                    <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                    <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                      <sheets><sheet name="会计科目" sheetId="1" r:id="rId1"/>%s</sheets>
                    </workbook>
                    """.formatted(template ? "<sheet name=\"字段说明\" sheetId=\"2\" r:id=\"rId2\"/>" : ""));
                put(zip, "xl/_rels/workbook.xml.rels", """
                    <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                    <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                      <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>
                      %s
                    </Relationships>
                    """.formatted(template ? """
                    <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet2.xml"/>
                    """ : ""));
                put(zip, "xl/worksheets/sheet1.xml", sheetXml(rows, template));
                if (template) put(zip, "xl/worksheets/sheet2.xml", sheetXml(instructions, false));
            }
            return Base64.getEncoder().encodeToString(out.toByteArray());
        } catch (Exception exception) {
            throw new BusinessException(2021, "生成 Excel 文件失败", HttpStatus.INTERNAL_SERVER_ERROR);
        }
    }

    static List<List<String>> readRows(byte[] bytes) {
        return readImportRows(bytes).stream().map(AccountingSubjectImportRow::cells).toList();
    }

    static List<AccountingSubjectImportRow> readImportRows(byte[] bytes) {
        try {
            Map<String, byte[]> entries = unzip(bytes);
            List<String> sharedStrings = parseSharedStrings(entries.get("xl/sharedStrings.xml"));
            byte[] sheetBytes = entries.get("xl/worksheets/sheet1.xml");
            if (sheetBytes == null) {
                throw new BusinessException(2022, "Excel 文件缺少工作表", HttpStatus.BAD_REQUEST);
            }
            Document sheet = xml(sheetBytes);
            NodeList rowNodes = sheet.getElementsByTagName("row");
            List<AccountingSubjectImportRow> rows = new ArrayList<>();
            int previousRow = 0;
            for (int index = 0; index < rowNodes.getLength(); index++) {
                Element row = (Element) rowNodes.item(index);
                Map<Integer, String> values = new HashMap<>();
                NodeList cells = row.getElementsByTagName("c");
                String rowReference = row.getAttribute("r");
                int rowNumber = rowReference.isEmpty() ? previousRow + 1 : Integer.parseInt(rowReference);
                if (rowReference.isEmpty() && cells.getLength() > 0) {
                    var firstCell = CELL_REFERENCE.matcher(((Element) cells.item(0)).getAttribute("r"));
                    if (firstCell.matches()) rowNumber = Integer.parseInt(firstCell.group(2));
                }
                if (rowNumber <= previousRow || rowNumber > 1_048_576) {
                    throw new IllegalArgumentException("Invalid worksheet row number");
                }
                int maxColumn = -1;
                for (int cellIndex = 0; cellIndex < cells.getLength(); cellIndex++) {
                    Element cell = (Element) cells.item(cellIndex);
                    String reference = cell.getAttribute("r");
                    int column = maxColumn + 1;
                    if (!reference.isEmpty()) {
                        var address = CELL_REFERENCE.matcher(reference);
                        if (!address.matches() || Integer.parseInt(address.group(2)) != rowNumber) {
                            throw new IllegalArgumentException("Invalid worksheet cell reference");
                        }
                        column = columnIndex(address.group(1));
                    }
                    if (column >= 16_384 || values.containsKey(column)) {
                        throw new IllegalArgumentException("Invalid worksheet column number");
                    }
                    maxColumn = Math.max(maxColumn, column);
                    values.put(column, cellValue(cell, sharedStrings));
                }
                List<String> rowValues = new ArrayList<>();
                for (int column = 0; column <= maxColumn; column++) {
                    rowValues.add(values.getOrDefault(column, ""));
                }
                rows.add(new AccountingSubjectImportRow(rowNumber, rowValues));
                previousRow = rowNumber;
            }
            return rows;
        } catch (BusinessException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new BusinessException(2023, "Excel 文件格式错误，请使用下载的模板格式", HttpStatus.BAD_REQUEST);
        }
    }

    private static String sheetXml(List<List<String>> rows, boolean importTemplate) {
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
        xml.append("</sheetData>");
        if (importTemplate) {
            xml.append("""
                <dataValidations count="3">
                  <dataValidation type="list" allowBlank="1" showErrorMessage="1" sqref="C2:C1048576"><formula1>"资产,负债,共同,权益,成本,损益"</formula1></dataValidation>
                  <dataValidation type="list" allowBlank="1" showErrorMessage="1" sqref="D2:D1048576"><formula1>"借,贷"</formula1></dataValidation>
                  <dataValidation type="list" allowBlank="1" showErrorMessage="1" sqref="E2:E1048576"><formula1>"启用,停用"</formula1></dataValidation>
                </dataValidations>
                """);
        }
        xml.append("</worksheet>");
        return xml.toString();
    }

    private static void put(ZipOutputStream zip, String name, String content) throws java.io.IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(content.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }

    private static Map<String, byte[]> unzip(byte[] bytes) throws java.io.IOException {
        Map<String, byte[]> entries = new HashMap<>();
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(bytes), StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                entries.put(entry.getName(), zip.readAllBytes());
            }
        }
        return entries;
    }

    private static List<String> parseSharedStrings(byte[] bytes) throws Exception {
        if (bytes == null) {
            return List.of();
        }
        Document document = xml(bytes);
        NodeList items = document.getElementsByTagName("si");
        List<String> values = new ArrayList<>();
        for (int index = 0; index < items.getLength(); index++) {
            Element item = (Element) items.item(index);
            NodeList texts = item.getElementsByTagName("t");
            StringBuilder value = new StringBuilder();
            for (int textIndex = 0; textIndex < texts.getLength(); textIndex++) {
                value.append(texts.item(textIndex).getTextContent());
            }
            values.add(value.toString());
        }
        return values;
    }

    private static Document xml(byte[] bytes) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        return factory.newDocumentBuilder().parse(new ByteArrayInputStream(bytes));
    }

    private static String cellValue(Element cell, List<String> sharedStrings) {
        String type = cell.getAttribute("t");
        if ("inlineStr".equals(type)) {
            NodeList texts = cell.getElementsByTagName("t");
            return texts.getLength() == 0 ? "" : texts.item(0).getTextContent();
        }
        NodeList values = cell.getElementsByTagName("v");
        String value = values.getLength() == 0 ? "" : values.item(0).getTextContent();
        if ("s".equals(type) && !value.isBlank()) {
            int index = Integer.parseInt(value);
            return index >= 0 && index < sharedStrings.size() ? sharedStrings.get(index) : "";
        }
        return value;
    }

    private static int columnIndex(String letters) {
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
