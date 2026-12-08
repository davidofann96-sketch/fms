package com.fms.user;

import com.fms.common.exception.BusinessException;
import com.fms.common.file.CsvRecords;
import com.fms.voucher.VoucherXlsxSupport;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.springframework.http.HttpStatus;

final class UserExportDocument {
    static final int MAX_ROWS = 5_000;
    static final int MAX_BYTES = 8 * 1024 * 1024;

    private UserExportDocument() { }

    static byte[] render(UserExportRequest.Format format, List<List<String>> rows) {
        long totalCharacters = 0;
        if (rows.isEmpty() || rows.size() > MAX_ROWS + 1) {
            throw limitExceeded();
        }
        for (List<String> row : rows) {
            for (String cell : row) {
                totalCharacters += cell.length();
                if (totalCharacters > MAX_BYTES / 4) {
                    throw limitExceeded();
                }
                if (!cell.codePoints().allMatch(UserExportDocument::validCharacter)) {
                    throw new BusinessException(1101, "用户资料含无法写入导出文件的字符", HttpStatus.BAD_REQUEST);
                }
            }
        }

        byte[] content = switch (format) {
            case XLSX -> VoucherXlsxSupport.toWorkbook("用户列表", rows);
            case CSV -> csv(rows);
        };
        if (content.length > MAX_BYTES) {
            throw limitExceeded();
        }
        return content;
    }

    private static byte[] csv(List<List<String>> rows) {
        StringBuilder csv = new StringBuilder("\ufeff");
        for (List<String> row : rows) {
            for (int column = 0; column < row.size(); column++) {
                if (column > 0) {
                    csv.append(',');
                }
                String value = CsvRecords.spreadsheetText(row.get(column));
                csv.append('"').append(value.replace("\"", "\"\"")).append('"');
            }
            csv.append("\r\n");
        }
        return csv.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static boolean validCharacter(int codePoint) {
        return codePoint == 9 || codePoint == 10 || codePoint == 13
            || (codePoint >= 0x20 && codePoint <= 0xd7ff)
            || (codePoint >= 0xe000 && codePoint <= 0xfffd)
            || (codePoint >= 0x10000 && codePoint <= 0x10ffff);
    }

    private static BusinessException limitExceeded() {
        return new BusinessException(1101, "用户导出内容超出允许范围，请缩小筛选范围", HttpStatus.BAD_REQUEST);
    }
}
