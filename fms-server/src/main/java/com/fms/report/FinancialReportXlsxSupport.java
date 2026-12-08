package com.fms.report;

import com.fms.common.exception.BusinessException;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.springframework.http.HttpStatus;

final class FinancialReportXlsxSupport {
    record Sheet(String name, List<List<String>> rows) {
    }

    private FinancialReportXlsxSupport() {
    }

    static String toBase64Workbook(List<Sheet> sheets) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (ZipOutputStream zip = new ZipOutputStream(out, StandardCharsets.UTF_8)) {
                put(zip, "[Content_Types].xml", contentTypes(sheets.size()));
                put(zip, "_rels/.rels", """
                    <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                    <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                      <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>
                    </Relationships>
                    """);
                put(zip, "xl/workbook.xml", workbookXml(sheets));
                put(zip, "xl/_rels/workbook.xml.rels", workbookRelationships(sheets.size()));
                for (int i = 0; i < sheets.size(); i++) {
                    put(zip, "xl/worksheets/sheet" + (i + 1) + ".xml", sheetXml(sheets.get(i).rows()));
                }
            }
            return Base64.getEncoder().encodeToString(out.toByteArray());
        } catch (Exception exception) {
            throw new BusinessException(2614, "生成批量报表 Excel 文件失败", HttpStatus.INTERNAL_SERVER_ERROR);
        }
    }

    private static String contentTypes(int count) {
        StringBuilder xml = new StringBuilder("""
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
              <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
              <Default Extension="xml" ContentType="application/xml"/>
              <Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>
            """);
        for (int i = 1; i <= count; i++) {
            xml.append("<Override PartName=\"/xl/worksheets/sheet").append(i)
                .append(".xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml\"/>");
        }
        return xml.append("</Types>").toString();
    }

    private static String workbookXml(List<Sheet> sheets) {
        StringBuilder xml = new StringBuilder("""
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets>
            """);
        Set<String> used = new HashSet<>();
        for (int i = 0; i < sheets.size(); i++) {
            String name = uniqueSheetName(sheets.get(i).name(), used);
            xml.append("<sheet name=\"").append(escape(name)).append("\" sheetId=\"").append(i + 1)
                .append("\" r:id=\"rId").append(i + 1).append("\"/>");
        }
        return xml.append("</sheets></workbook>").toString();
    }

    private static String workbookRelationships(int count) {
        StringBuilder xml = new StringBuilder("""
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
            """);
        for (int i = 1; i <= count; i++) {
            xml.append("<Relationship Id=\"rId").append(i)
                .append("\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet\" Target=\"worksheets/sheet")
                .append(i).append(".xml\"/>");
        }
        return xml.append("</Relationships>").toString();
    }

    private static String sheetXml(List<List<String>> rows) {
        StringBuilder xml = new StringBuilder("""
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData>
            """);
        for (int rowIndex = 0; rowIndex < rows.size(); rowIndex++) {
            xml.append("<row r=\"").append(rowIndex + 1).append("\">");
            List<String> row = rows.get(rowIndex);
            for (int columnIndex = 0; columnIndex < row.size(); columnIndex++) {
                xml.append("<c r=\"").append(columnName(columnIndex)).append(rowIndex + 1)
                    .append("\" t=\"inlineStr\"><is><t>").append(escape(row.get(columnIndex))).append("</t></is></c>");
            }
            xml.append("</row>");
        }
        return xml.append("</sheetData></worksheet>").toString();
    }

    private static String uniqueSheetName(String source, Set<String> used) {
        String base = (source == null ? "报表" : source).replaceAll("[\\\\/:*?\"<>|\\[\\]]", "_");
        if (base.isBlank()) base = "报表";
        if (base.length() > 31) base = base.substring(0, 31);
        String value = base;
        int suffix = 2;
        while (!used.add(value)) {
            String addition = "(" + suffix++ + ")";
            value = base.substring(0, Math.min(base.length(), 31 - addition.length())) + addition;
        }
        return value;
    }

    private static void put(ZipOutputStream zip, String name, String content) throws java.io.IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(content.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }

    private static String columnName(int index) {
        StringBuilder name = new StringBuilder();
        int value = index;
        do {
            name.insert(0, (char) ('A' + value % 26));
            value = value / 26 - 1;
        } while (value >= 0);
        return name.toString();
    }

    private static String escape(String value) {
        return value == null ? "" : value.replace("&", "&amp;").replace("<", "&lt;")
            .replace(">", "&gt;").replace("\"", "&quot;");
    }
}
