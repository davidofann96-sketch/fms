package com.fms.auxiliary;

import com.fms.common.file.CsvRecords;
import com.fms.voucher.VoucherXlsxSupport;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;

/** 辅助补录文件只承载操作候选，实际对象和前序由原业务读回。 */
final class AuxiliarySupplementFile {
    static final int MAX_BYTES = 8 * 1024 * 1024;
    private static final List<String> HEADER = List.of("企业", "规则", "业务", "补录对象", "原前序", "年度", "期间", "科目编码",
        "凭证号", "摘要或备注", "原借方", "原贷方", "缺失维度", "状态", "组合序号", "分配借方", "分配贷方", "维度编码", "维度值编码");
    private static final String VALUE_PREFIX = "值/";

    private AuxiliarySupplementFile() { }

    record ExportRequest(String tenantCode, String ownerType, String format, List<List<String>> rows) { }
    record Download(String fileName, String contentType, String content) { }
    record Line(int rowNumber, String target, String expectedState, int group, String debit, String credit,
        String dimension, String valueCode) { }
    record Problem(int rowNumber, String subject, String message) { }
    record Preview(List<Line> lines, List<Problem> errors) { }

    static Download export(String tenant, long ruleId, AuxiliarySupplementCommand.OwnerType owner, ExportRequest request) {
        if (request.rows() == null || request.rows().isEmpty()) throw new IllegalArgumentException("请提供待补录记录");
        List<List<String>> rows = new ArrayList<>();
        rows.add(HEADER);
        for (var input : request.rows()) {
            if (input == null || input.size() != HEADER.size() - 3 || input.stream().anyMatch(java.util.Objects::isNull)) {
                throw new IllegalArgumentException("补录导出列与模板不一致");
            }
            var row = new ArrayList<>(List.of(tenant, "R/" + ruleId, owner.name()));
            row.addAll(input);
            String value = row.getLast();
            if (!value.isEmpty()) row.set(row.size() - 1, VALUE_PREFIX + value);
            rows.add(row);
        }
        if ("xlsx".equals(request.format())) {
            var bytes = VoucherXlsxSupport.toWorkbook("辅助维度补录", rows);
            return new Download("辅助维度补录.xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                Base64.getEncoder().encodeToString(bytes));
        }
        if (!"csv".equals(request.format())) throw new IllegalArgumentException("请选择 Excel 或 CSV");
        StringBuilder csv = new StringBuilder("\uFEFF");
        for (var row : rows) {
            for (int i = 0; i < row.size(); i++) {
                if (i > 0) csv.append(',');
                csv.append('"').append(CsvRecords.spreadsheetText(row.get(i)).replace("\"", "\"\"")).append('"');
            }
            csv.append("\r\n");
        }
        return new Download("辅助维度补录.csv", "text/csv;charset=UTF-8", csv.toString());
    }

    static Preview preview(String tenant, long ruleId, AuxiliarySupplementCommand.OwnerType owner, String fileName, byte[] bytes) {
        String name = fileName == null ? "" : fileName.toLowerCase(Locale.ROOT);
        List<List<String>> rows;
        if (name.endsWith(".xlsx")) rows = VoucherXlsxSupport.readPlainRows(bytes, HEADER.size(), MAX_BYTES);
        else if (name.endsWith(".csv")) rows = CsvRecords.parse(utf8(bytes), 2433);
        else throw new IllegalArgumentException("请选择 .xlsx 或 .csv 补录文件");
        if (rows.isEmpty() || !HEADER.equals(rows.getFirst())) {
            throw new IllegalArgumentException("补录文件表头不匹配，请从待补录记录重新下载模板");
        }
        List<Line> lines = new ArrayList<>();
        List<Problem> errors = new ArrayList<>();
        for (int i = 1; i < rows.size(); i++) {
            var row = rows.get(i);
            if (row.stream().allMatch(String::isBlank)) continue;
            int rowNumber = i + 1;
            String subject = cell(row, 7);
            if (row.size() > HEADER.size() || !tenant.equals(cell(row, 0)) || !("R/" + ruleId).equals(cell(row, 1))
                || !owner.name().equals(cell(row, 2))) {
                errors.add(new Problem(rowNumber, subject, "企业、规则、业务或列数与当前补录不匹配"));
                continue;
            }
            String target = cell(row, 3), state = cell(row, 4), group = cell(row, 14), debit = cell(row, 15), credit = cell(row, 16);
            String dimension = cell(row, 17), value = cell(row, 18);
            if (target.isBlank() || !state.matches("[0-9a-f]{64}") || !group.matches("[1-9][0-9]{0,8}")
                || !amount(debit) || !amount(credit) || dimension.isBlank() && !value.isBlank()) {
                errors.add(new Problem(rowNumber, subject, "补录对象、前序、组合金额或维度无效，请核对该行"));
                continue;
            }
            if (value.startsWith(VALUE_PREFIX)) value = value.substring(VALUE_PREFIX.length());
            lines.add(new Line(rowNumber, target, state, Integer.parseInt(group), debit, credit, dimension, value));
        }
        if (lines.isEmpty() && errors.isEmpty()) throw new IllegalArgumentException("补录文件没有可读取的记录");
        return new Preview(List.copyOf(lines), List.copyOf(errors));
    }

    private static String cell(List<String> row, int index) { return index < row.size() ? row.get(index) : ""; }

    private static boolean amount(String value) { return value.matches("[0-9]{1,12}(?:\\.[0-9]{1,6})?"); }

    private static String utf8(byte[] bytes) {
        try {
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException invalid) {
            throw new IllegalArgumentException("CSV 文件须保存为 UTF-8 编码");
        }
    }
}
