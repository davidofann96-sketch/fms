package com.fms.tenant;

import com.fms.common.exception.BusinessException;
import com.fms.common.file.CsvRecords;
import com.fms.voucher.VoucherFileResponse;
import com.fms.voucher.VoucherXlsxSupport;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import org.springframework.http.HttpStatus;

/** 一次企业目录导出。格式、所选企业及文件字段在受理时固定。 */
public final class TenantDirectoryExport {
    static final int MAX_ROWS = 5_000;
    private static final int MAX_BYTES = 8 * 1024 * 1024;

    public enum Field {
        CODE("企业编码"), NAME("企业名称"), SHORT_NAME("简称"), STANDARD("会计准则"), CARRY_FORWARD("结转方式"),
        STATUS("状态"), CREATED("创建时间"), UPDATED("更新时间");
        final String title;
        Field(String title) { this.title = title; }
    }

    /** 导出使用正式目录范围，或权威签出的稳定企业子集。子集为空只导出表头。 */
    public record Visibility(Set<Long> tenantIds, Set<Field> fields, boolean directoryWide) {
        public Visibility {
            tenantIds = Set.copyOf(tenantIds);
            fields = Set.copyOf(fields);
            if (fields.isEmpty() || directoryWide && !tenantIds.isEmpty()
                || tenantIds.stream().anyMatch(id -> id <= 0)) throw unavailable();
        }

        public Visibility(Set<Long> tenantIds, Set<Field> fields) {
            this(tenantIds, fields, false);
        }

        public static Visibility formalDirectory() {
            return new Visibility(Set.of(), Set.of(Field.CODE, Field.NAME, Field.SHORT_NAME, Field.STANDARD,
                Field.CARRY_FORWARD, Field.STATUS, Field.CREATED, Field.UPDATED), true);
        }

        boolean contains(long tenantId) {
            return tenantId > 0 && (directoryWide || tenantIds.contains(tenantId));
        }
    }

    private final boolean excel;
    private final List<Field> fields;
    private final List<List<String>> rows = new ArrayList<>();
    private long inputBytes;

    TenantDirectoryExport(String format, Visibility visibility) {
        excel = "xlsx".equals(format);
        if (!excel && format != null && !"csv".equals(format)) throw invalid("企业导出格式须为 csv 或 xlsx");
        fields = java.util.Arrays.stream(Field.values()).filter(visibility.fields()::contains).toList();
        append(fields.stream().map(field -> field.title).toList());
    }

    static List<String> selection(List<String> supplied) {
        if (supplied == null) return List.of();
        if (supplied.size() > MAX_ROWS) throw limit();
        var result = new TreeSet<String>();
        for (String code : supplied) {
            try { TenantCodeValidator.requireValid(code); }
            catch (IllegalArgumentException malformed) { throw invalid("勾选的企业编码无效"); }
            if (!result.add(code.toUpperCase(Locale.ROOT))) throw invalid("勾选的企业重复");
        }
        return List.copyOf(result);
    }

    void add(TenantQueryTarget target) {
        var row = target.getDirectory();
        var config = fields.contains(Field.STANDARD) || fields.contains(Field.CARRY_FORWARD)
            ? new TenantQuerySourceReader().readConfiguration(target).value() : null;
        var values = new ArrayList<String>(fields.size());
        for (Field field : fields) {
            values.add(switch (field) {
                case CODE -> row.tenantCode();
                case NAME -> row.tenantName();
                case SHORT_NAME -> row.shortName() == null ? "" : row.shortName();
                case STANDARD -> {
                    if (config == null || config.accountingStandard().value() == null) throw unavailable();
                    yield config.accountingStandard().value().name();
                }
                case CARRY_FORWARD -> {
                    if (config == null || config.carryForwardMethod().value() == null) throw unavailable();
                    yield config.carryForwardMethod().value().name();
                }
                case STATUS -> row.status();
                case CREATED -> row.createTime().toString();
                case UPDATED -> row.updateTime().toString();
            });
        }
        append(values);
    }

    private void append(List<String> values) {
        for (String value : values) {
            if (!value.codePoints().allMatch(c -> c == 9 || c == 10 || c == 13 || c >= 32 && c <= 0xd7ff
                || c >= 0xe000 && c <= 0xfffd || c >= 0x10000 && c <= 0x10ffff)) throw invalid("企业字段含无法导出的字符");
            if (!excel && !CsvRecords.spreadsheetText(value).equals(value)) throw invalid("企业字段不能安全导出为 CSV，请选择 Excel");
            inputBytes += value.getBytes(StandardCharsets.UTF_8).length;
            if (inputBytes > MAX_BYTES) throw limit();
        }
        rows.add(values);
    }

    VoucherFileResponse finish() {
        byte[] bytes;
        if (excel) {
            bytes = VoucherXlsxSupport.toWorkbook("企业列表", rows);
        } else {
            var csv = new StringBuilder();
            for (var row : rows) {
                for (int index = 0; index < row.size(); index++) {
                    if (index != 0) csv.append(',');
                    csv.append('"').append(row.get(index).replace("\"", "\"\"")).append('"');
                }
                csv.append("\r\n");
            }
            bytes = csv.toString().getBytes(StandardCharsets.UTF_8);
        }
        if (bytes.length > MAX_BYTES) throw limit();
        return new VoucherFileResponse(excel ? "tenant-list.xlsx" : "tenant-list.csv",
            excel ? "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" : "text/csv;charset=utf-8",
            Base64.getEncoder().encodeToString(bytes));
    }

    static BusinessException unavailable() {
        return new BusinessException(1090, "企业导出范围或字段来源暂不可核", HttpStatus.SERVICE_UNAVAILABLE);
    }
    static BusinessException limit() { return invalid("企业导出超出本次处理范围，请缩小筛选或勾选范围"); }
    private static BusinessException invalid(String message) { return new BusinessException(4001, message, HttpStatus.BAD_REQUEST); }
}
