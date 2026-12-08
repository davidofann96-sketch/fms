package com.fms.auxiliary;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

final class AuxiliaryValueXlsxSupport {
    private AuxiliaryValueXlsxSupport() {
    }

    static String toBase64Workbook(List<List<String>> rows) {
        return writeWorkbook(rows, null);
    }

    static String toBase64Template(List<List<String>> rows, List<List<String>> instructions) {
        return writeWorkbook(rows, instructions);
    }

    private static String writeWorkbook(List<List<String>> rows, List<List<String>> instructions) {
        boolean template = instructions != null;
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (ZipOutputStream zip = new ZipOutputStream(bytes, StandardCharsets.UTF_8)) {
                put(zip, "[Content_Types].xml", """
                    <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                    <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
                      <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
                      <Default Extension="xml" ContentType="application/xml"/>
                      <Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>
                      <Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>
                    %s</Types>
                    """.formatted(template ? """
                      <Override PartName="/xl/worksheets/sheet2.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>
                      <Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/>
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
                      <sheets><sheet name="维度值" sheetId="1" r:id="rId1"/>%s</sheets>
                    </workbook>
                    """.formatted(template ? "<sheet name=\"填写说明\" sheetId=\"2\" r:id=\"rId2\"/>" : ""));
                put(zip, "xl/_rels/workbook.xml.rels", """
                    <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                    <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                      <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>
                    %s</Relationships>
                    """.formatted(template ? """
                      <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet2.xml"/>
                      <Relationship Id="rId3" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>
                    """ : ""));
                put(zip, "xl/worksheets/sheet1.xml", sheetXml(rows, template));
                if (template) {
                    put(zip, "xl/worksheets/sheet2.xml", sheetXml(instructions, false));
                    put(zip, "xl/styles.xml", """
                        <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                        <styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                          <fonts count="1"><font><sz val="11"/><name val="Calibri"/></font></fonts>
                          <fills count="2"><fill><patternFill patternType="none"/></fill><fill><patternFill patternType="gray125"/></fill></fills>
                          <borders count="1"><border><left/><right/><top/><bottom/><diagonal/></border></borders>
                          <cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs>
                          <cellXfs count="2">
                            <xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/>
                            <xf numFmtId="49" fontId="0" fillId="0" borderId="0" xfId="0" applyNumberFormat="1"/>
                          </cellXfs>
                          <cellStyles count="1"><cellStyle name="Normal" xfId="0" builtinId="0"/></cellStyles>
                        </styleSheet>
                        """);
                }
            }
            return Base64.getEncoder().encodeToString(bytes.toByteArray());
        } catch (java.io.IOException exception) {
            throw new IllegalStateException("生成 Excel 文件失败", exception);
        }
    }

    private static String sheetXml(List<List<String>> rows, boolean template) {
        StringBuilder xml = new StringBuilder("""
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
            """);
        if (template) {
            xml.append("<cols><col min=\"2\" max=\"2\" style=\"1\"/></cols>");
        }
        xml.append("<sheetData>");
        for (int rowIndex = 0; rowIndex < rows.size(); rowIndex++) {
            xml.append("<row r=\"").append(rowIndex + 1).append("\">");
            List<String> row = rows.get(rowIndex);
            for (int columnIndex = 0; columnIndex < row.size(); columnIndex++) {
                xml.append("<c r=\"").append(columnName(columnIndex)).append(rowIndex + 1).append('"');
                if (template && columnIndex == 1) {
                    xml.append(" s=\"1\"");
                }
                xml.append(" t=\"inlineStr\"><is><t xml:space=\"preserve\">")
                    .append(escape(row.get(columnIndex)))
                    .append("</t></is></c>");
            }
            xml.append("</row>");
        }
        xml.append("</sheetData>");
        if (template) {
            xml.append("""
                <dataValidations count="1">
                  <dataValidation type="list" allowBlank="1" showErrorMessage="1" sqref="D2:D1048576">
                    <formula1>"启用,停用"</formula1>
                  </dataValidation>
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

    private static String columnName(int index) {
        StringBuilder name = new StringBuilder();
        int value = index + 1;
        while (value > 0) {
            int remainder = (value - 1) % 26;
            name.insert(0, (char) ('A' + remainder));
            value = (value - remainder - 1) / 26;
        }
        return name.toString();
    }

    private static String escape(String value) {
        return (value == null ? "" : value)
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\r", "&#13;");
    }

}
