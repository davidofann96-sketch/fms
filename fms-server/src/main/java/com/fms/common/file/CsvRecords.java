package com.fms.common.file;

import com.fms.common.exception.BusinessException;
import java.util.ArrayList;
import java.util.List;
import org.springframework.http.HttpStatus;

/** 保留 CSV 字段原文，只解释记录分隔、引号和文件开头的 BOM。 */
public final class CsvRecords {
    private CsvRecords() {}

    /** 避免电子表格把业务文本解释为公式，CSV 的引号和分隔仍由导出端处理。 */
    public static String spreadsheetText(String value) {
        if (value == null) return null;
        int start = 0;
        while (start < value.length() && Character.isWhitespace(value.charAt(start))) start++;
        return start < value.length() && "=+-@".indexOf(value.charAt(start)) >= 0 ? "'" + value : value;
    }

    public static List<List<String>> parse(String content, int invalidCode) {
        var rows = new ArrayList<List<String>>();
        for (var row : parseNumbered(content, invalidCode)) rows.add(row.cells());
        return rows;
    }

    public record NumberedRow(int rowNumber, List<String> cells) { }

    public static List<NumberedRow> parseNumbered(String content, int invalidCode) {
        List<NumberedRow> rows = new ArrayList<>();
        List<String> values = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean quoted = false;
        boolean closedQuote = false;
        int line = 1;
        int rowLine = 1;
        int first = content.startsWith("\uFEFF") ? 1 : 0;
        for (int index = first; index < content.length(); index++) {
            char ch = content.charAt(index);
            if (quoted) {
                if (ch != '"') {
                    current.append(ch);
                    if (ch == '\r' || ch == '\n' && content.charAt(index - 1) != '\r') line++;
                } else if (index + 1 < content.length() && content.charAt(index + 1) == '"') {
                    current.append('"');
                    index++;
                } else {
                    quoted = false;
                    closedQuote = true;
                }
            } else if (ch == ',' || ch == '\n' || ch == '\r') {
                values.add(current.toString());
                current.setLength(0);
                closedQuote = false;
                if (ch != ',') {
                    rows.add(new NumberedRow(rowLine, values));
                    values = new ArrayList<>();
                    if (ch == '\r' && index + 1 < content.length() && content.charAt(index + 1) == '\n') index++;
                    rowLine = ++line;
                }
            } else if (ch == '"' && current.isEmpty() && !closedQuote) {
                quoted = true;
            } else if (ch == '"' || closedQuote) {
                throw new BusinessException(invalidCode, "CSV 第 " + (rows.size() + 1) + " 条记录引号位置无效", HttpStatus.BAD_REQUEST);
            } else {
                current.append(ch);
            }
        }
        if (quoted) throw new BusinessException(invalidCode, "CSV 第 " + (rows.size() + 1) + " 条记录引号未闭合", HttpStatus.BAD_REQUEST);
        if (closedQuote || !values.isEmpty() || !current.isEmpty()) {
            values.add(current.toString());
            rows.add(new NumberedRow(rowLine, values));
        }
        return rows;
    }
}
