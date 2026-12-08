package com.fms.subject;

import com.fms.common.exception.BusinessException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.springframework.http.HttpStatus;

record AccountingSubjectImportRow(int number, List<String> cells) {

    static List<AccountingSubjectImportRow> readCsv(byte[] bytes) {
        String content;
        try {
            content = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException exception) {
            throw new BusinessException(400101, "CSV 文件须使用 UTF-8 编码", HttpStatus.BAD_REQUEST);
        }

        List<AccountingSubjectImportRow> rows = new ArrayList<>();
        List<String> cells = new ArrayList<>();
        StringBuilder value = new StringBuilder();
        int line = 1;
        int rowNumber = 1;
        boolean quoted = false;
        boolean closedQuote = false;
        int start = content.startsWith("\uFEFF") ? 1 : 0;

        for (int index = start; index < content.length(); index++) {
            char ch = content.charAt(index);
            if (ch == '\r' || ch == '\n') {
                boolean crlf = ch == '\r' && index + 1 < content.length() && content.charAt(index + 1) == '\n';
                if (quoted) {
                    value.append(ch);
                    if (crlf) value.append('\n');
                } else {
                    cells.add(value.toString());
                    rows.add(new AccountingSubjectImportRow(rowNumber, cells));
                    cells = new ArrayList<>();
                    value.setLength(0);
                    closedQuote = false;
                    rowNumber = line + 1;
                }
                if (crlf) index++;
                line++;
            } else if (quoted) {
                if (ch != '"') {
                    value.append(ch);
                } else if (index + 1 < content.length() && content.charAt(index + 1) == '"') {
                    value.append('"');
                    index++;
                } else {
                    quoted = false;
                    closedQuote = true;
                }
            } else if (ch == ',') {
                cells.add(value.toString());
                value.setLength(0);
                closedQuote = false;
            } else if (closedQuote) {
                throw invalidCsv(rowNumber);
            } else if (ch == '"') {
                if (!value.isEmpty()) throw invalidCsv(rowNumber);
                quoted = true;
            } else {
                value.append(ch);
            }
        }

        if (quoted) throw invalidCsv(rowNumber);
        if (!cells.isEmpty() || !value.isEmpty() || closedQuote) {
            cells.add(value.toString());
            rows.add(new AccountingSubjectImportRow(rowNumber, cells));
        }
        return rows;
    }

    boolean isBlank() {
        return cells.stream().allMatch(String::isBlank);
    }

    private static BusinessException invalidCsv(int rowNumber) {
        return new BusinessException(400101, "CSV 第" + rowNumber + "行的引号格式错误", HttpStatus.BAD_REQUEST);
    }
}
