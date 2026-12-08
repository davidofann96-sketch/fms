package com.fms.printtemplate;

import static com.fms.printtemplate.PrintPreviewTypography.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fms.voucher.VoucherEntryResponse;
import java.awt.Color;
import java.awt.Graphics2D;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;

/** 只消费本次获准的分录投影，沿原顺序分页，保留每一列自身的换行位置。 */
final class PrintPreviewEntryTable {
    private record Column(String field, String title, double width, boolean wrap, String alignment) { }
    private record Cell(List<Line> lines, Color color) { }
    private record Row(List<Cell> cells, double y, double height, boolean continuation) { }

    private final List<Column> columns = new ArrayList<>();
    private final List<List<Row>> pages = new ArrayList<>();
    private final Box area;
    private final Style style;
    private final Measurement measure;
    private final double headerHeight;
    private final double minRowHeight;
    private final boolean repeatHeader;
    private final boolean everyPage;
    private final List<Cell> header = new ArrayList<>();
    private List<Line> continuationMark;
    private double used;

    PrintPreviewEntryTable(JsonNode table, Style style, Measurement measure, List<VoucherEntryResponse> entries) {
        this.area = Box.read(table);
        this.style = style;
        this.measure = measure;
        this.headerHeight = points(table, "headerHeightMm");
        this.minRowHeight = points(table, "minRowHeightMm");
        this.repeatHeader = table.path("repeatHeader").asBoolean();
        this.everyPage = "EVERY".equals(table.path("repeatScope").asText());
        for (JsonNode column : table.path("columns")) {
            String key = column.path("fieldKey").asText();
            String title = column.path("label").asText();
            if (title.isEmpty()) title = switch (key) {
                case "entrySubjectCode" -> "分录原科目编码";
                case "entrySubjectName" -> "分录原科目名称";
                default -> StandardPrintTemplates.fieldName(key);
            };
            var col = new Column(key, title, points(column, "widthMm"),
                column.path("wrap").asBoolean(), column.path("alignment").asText());
            columns.add(col);
            header.add(new Cell(measure.lines(col.title, style, innerWidth(col), col.wrap), style.color()));
        }
        nextPage();
        for (VoucherEntryResponse entry : entries) addEntry(entry);
    }

    int size() { return pages.size(); }

    private void nextPage() {
        if (!pages.isEmpty() && !everyPage) throw overflow("分录需要跨页，分录表须设置为每页显示");
        if (pages.size() >= 1000) throw overflow("超过本次预览页数上限");
        pages.add(new ArrayList<>());
        used = 0;
        if (pages.size() == 1 || repeatHeader) row(header, headerHeight, false);
    }

    private double innerWidth(Column col) { return col.width - 2 * style.border(); }

    private void row(List<Cell> cells, double h, boolean continuation) {
        if (h + used > area.h() + EPSILON) throw overflow("分录超出预留表格区域");
        pages.getLast().add(new Row(cells, area.y() + used, h, continuation));
        used += h;
    }

    private void addEntry(VoucherEntryResponse entry) {
        var cells = new ArrayList<Cell>();
        int length = 1;
        for (Column col : columns) {
            boolean amountField = col.field.equals("debitAmount") || col.field.equals("creditAmount");
            String value = switch (col.field) {
                case "entrySummary" -> blank(entry.summary());
                case "entrySubjectCode" -> blank(entry.subjectCode());
                case "entrySubjectName" -> blank(entry.subjectName());
                case "entrySubject" -> (blank(entry.subjectCode()) + " " + blank(entry.subjectName())).strip();
                case "debitAmount" -> money(entry.debitAmount());
                case "creditAmount" -> money(entry.creditAmount());
                default -> throw overflow("分录列没有对应的冻结字段");
            };
            var lines = measure.lines(value, style, innerWidth(col), !amountField && col.wrap);
            length = Math.max(length, lines.size());
            cells.add(new Cell(lines, amountField && value.startsWith("-") ? Color.RED : style.color()));
        }
        double h = Math.max(minRowHeight, length * style.lineHeight() + 2 * style.border());
        double nextArea = area.h() - (repeatHeader ? headerHeight : 0);
        if (h <= area.h() - used + EPSILON) {
            row(cells, h, false);
        } else if (h <= nextArea + EPSILON) {
            nextPage();
            row(cells, h, false);
        } else {
            split(cells, length, nextArea);
        }
    }

    private void split(List<Cell> cells, int length, double nextArea) {
        if (continuationMark == null)
            continuationMark = measure.lines("续", style, innerWidth(columns.getFirst()), false);
        // 只有连整页都放不下的长行才拆。金额列只占第一行，后续片段切到空列，合计仍取原分录。
        for (int offset = 0; offset < length; ) {
            boolean continuation = offset > 0;
            double labelHeight = continuation ? style.lineHeight() : 0;
            double free = area.h() - used;
            int count = Math.min(length - offset,
                (int) Math.floor((free - labelHeight - 2 * style.border() + EPSILON) / style.lineHeight()));
            if (count < 1 || free + EPSILON < minRowHeight) {
                if (free + EPSILON >= nextArea) throw overflow("整页无法容纳续页标记及分录");
                nextPage();
                continue;
            }
            var fragment = new ArrayList<Cell>();
            for (Cell cell : cells) {
                int start = Math.min(offset, cell.lines.size());
                int end = Math.min(offset + count, cell.lines.size());
                fragment.add(new Cell(cell.lines.subList(start, end), cell.color));
            }
            row(fragment, Math.max(minRowHeight, labelHeight + count * style.lineHeight() + 2 * style.border()), continuation);
            offset += count;
            if (offset < length) nextPage();
        }
    }

    void paint(Graphics2D g, int page) {
        for (Row row : pages.get(page)) {
            double x = area.x();
            for (int i = 0; i < columns.size(); i++) {
                Column col = columns.get(i);
                Box box = new Box(x, row.y, col.width, row.height);
                PrintBusinessPreviewRenderer.frame(g, box, style, style.border());
                Box inner = box.inset(style.border());
                if (row.continuation) {
                    if (i == 0) draw(g, continuationMark, style,
                        new Box(inner.x(), inner.y(), inner.w(), style.lineHeight()), "LEFT", style.color());
                    inner = new Box(inner.x(), inner.y() + style.lineHeight(), inner.w(), inner.h() - style.lineHeight());
                }
                Cell cell = row.cells.get(i);
                draw(g, cell.lines, style, inner, col.alignment, cell.color);
                x += col.width;
            }
        }
    }

    static String blank(Object value) { return value == null ? "" : value.toString(); }
    static String money(BigDecimal value) {
        return value == null ? "" : value.setScale(2, RoundingMode.HALF_UP).toPlainString();
    }
}
