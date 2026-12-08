package com.fms.asset;

import com.fms.common.exception.BusinessException;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.MultiFormatWriter;
import com.google.zxing.WriterException;
import com.google.zxing.common.BitMatrix;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Map;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;

final class FixedAssetLabelPreview {
    private static final Pattern GRAPHEME = Pattern.compile("\\X");
    private static final BigDecimal MM_PER_INCH = BigDecimal.valueOf(25.4);
    private static final BigDecimal POINTS_PER_INCH = BigDecimal.valueOf(72);
    private static final int MIN_TEXT_UNITS = 100;
    private static final BigDecimal SHEET_GAP = BigDecimal.valueOf(4);
    private static final BigDecimal A4_MARGIN = BigDecimal.TEN;

    private FixedAssetLabelPreview() { }

    static String document(StringBuilder sheets) {
        return """
            <!doctype html><html lang="zh-CN"><head><meta charset="utf-8">
            <meta name="viewport" content="width=device-width,initial-scale=1">
            <title>固定资产标签预览</title><style>
            *{box-sizing:border-box}body{margin:0;padding:4mm;background:#eff1f3;color:#161616;font-family:sans-serif}
            .sheet{display:grid;align-content:start;justify-content:start;margin:0 auto 4mm;background:white}
            .a4{width:210mm;height:297mm;padding:10mm;grid-template-columns:repeat(3,60mm);grid-auto-rows:40mm;gap:4mm}
            .single,.asset-label{width:60mm;height:40mm}.asset-label{outline:1px solid #999;outline-offset:-1px}
            h1{margin:0 auto 3mm;text-align:center;font-size:1rem}
            @media print{html,body{display:none!important}}
            </style></head><body><h1>固定资产标签预览（未校准）</h1><main>
            """ + sheets + "</main></body></html>";
    }

    static String document(FixedAssetLabelLayout layout, String paper, List<String> renderedCards, boolean printable,
        BigDecimal scaleX, BigDecimal scaleY, BigDecimal offsetXmm, BigDecimal offsetYmm) {
        boolean single = "SINGLE".equals(paper);
        if ((!single && !"A4".equals(paper)) || renderedCards.isEmpty() || (single && renderedCards.size() != 1)) {
            throw unavailable("标签数量与纸张排列不匹配");
        }
        BigDecimal paperWidth = single ? layout.widthMm() : BigDecimal.valueOf(210);
        BigDecimal paperHeight = single ? layout.heightMm() : BigDecimal.valueOf(297);
        BigDecimal margin = single ? BigDecimal.ZERO : A4_MARGIN;
        int columns = single ? 1 : capacity(paperWidth, layout.widthMm());
        int rows = single ? 1 : capacity(paperHeight, layout.heightMm());
        int perSheet = columns * rows;
        if (perSheet <= 0) throw unavailable("标签尺寸超出 A4 可打印区域");

        BigDecimal zoomX = calibrationValue(scaleX, BigDecimal.ONE);
        BigDecimal zoomY = calibrationValue(scaleY, BigDecimal.ONE);
        if (zoomX.signum() <= 0 || zoomY.signum() <= 0) throw unavailable("标签校准比例须大于 0");
        BigDecimal left = margin.add(calibrationValue(offsetXmm, BigDecimal.ZERO));
        BigDecimal top = margin.add(calibrationValue(offsetYmm, BigDecimal.ZERO));
        checkSheet(layout, renderedCards.size(), columns, perSheet, paperWidth, paperHeight, zoomX, zoomY, left, top);

        StringBuilder sheets = new StringBuilder();
        for (int start = 0; start < renderedCards.size(); start += perSheet) {
            sheets.append("<section class=\"sheet\"><div class=\"labels\">");
            int end = Math.min(start + perSheet, renderedCards.size());
            renderedCards.subList(start, end).forEach(sheets::append);
            sheets.append("</div></section>");
        }
        String printCss = printable
            ? "@media print{html,body{padding:0;background:#fff}h1{display:none}.sheet{margin:0;break-after:page}.sheet:last-child{break-after:auto}.asset-label{outline:none}}"
            : "@media print{html,body{display:none!important}}";
        String title = printable ? "固定资产标签" : "固定资产标签预览";
        return """
            <!doctype html><html lang="zh-CN"><head><meta charset="utf-8">
            <meta name="viewport" content="width=device-width,initial-scale=1">
            <title>%s</title><style>
            @page{size:%s %s;margin:0}
            *{box-sizing:border-box}
            body{margin:0;padding:4mm;background:#eff1f3;color:#161616;font-family:sans-serif}
            h1{margin:0 auto 3mm;text-align:center;font-size:1rem}
            .sheet{position:relative;width:%s;height:%s;margin:0 auto 4mm;background:white}
            .labels{position:absolute;display:grid;grid-template-columns:repeat(%d,%s);grid-auto-rows:%s;gap:%s;
              top:%s;left:%s;transform-origin:0 0;transform:scale(%s,%s)}
            .asset-label{outline:1px solid #999;outline-offset:-1px}
            %s
            </style></head><body><h1>%s</h1><main>%s</main></body></html>
            """.formatted(title, mm(paperWidth), mm(paperHeight), mm(paperWidth), mm(paperHeight), columns,
                mm(layout.widthMm()), mm(layout.heightMm()), mm(SHEET_GAP), mm(top), mm(left),
                zoomX.toPlainString(), zoomY.toPlainString(), printCss, title, sheets);
    }

    private static int capacity(BigDecimal paperSize, BigDecimal labelSize) {
        return paperSize.subtract(A4_MARGIN).subtract(A4_MARGIN).add(SHEET_GAP)
            .divide(labelSize.add(SHEET_GAP), 0, RoundingMode.DOWN).intValueExact();
    }

    private static BigDecimal calibrationValue(BigDecimal value, BigDecimal defaultValue) {
        if (value == null) return defaultValue;
        BigDecimal normalized = value.stripTrailingZeros();
        if (normalized.scale() > 12 || normalized.abs().compareTo(BigDecimal.valueOf(Integer.MAX_VALUE)) > 0) {
            throw unavailable("标签校准值超出可绘制范围");
        }
        return normalized;
    }

    private static void checkSheet(FixedAssetLabelLayout layout, int cards, int columns, int perSheet,
        BigDecimal paperWidth, BigDecimal paperHeight, BigDecimal scaleX, BigDecimal scaleY,
        BigDecimal left, BigDecimal top) {
        int used = Math.min(cards, perSheet);
        int horizontal = Math.min(used, columns) - 1;
        int vertical = (used - 1) / columns;
        BigDecimal shiftX = layout.widthMm().add(SHEET_GAP).multiply(BigDecimal.valueOf(horizontal));
        BigDecimal shiftY = layout.heightMm().add(SHEET_GAP).multiply(BigDecimal.valueOf(vertical));

        // 按实际字段和机器码静区检查校准后的纸面，保留边缘留白供偏移使用，不重排或缩放超界内容。
        for (var area : layout.fields()) {
            BigDecimal minX = left.add(area.xMm().multiply(scaleX));
            BigDecimal minY = top.add(area.yMm().multiply(scaleY));
            BigDecimal maxX = minX.add(area.widthMm().add(shiftX).multiply(scaleX));
            BigDecimal maxY = minY.add(area.heightMm().add(shiftY).multiply(scaleY));
            if (minX.signum() < 0 || minY.signum() < 0 || maxX.compareTo(paperWidth) > 0 || maxY.compareTo(paperHeight) > 0) {
                throw unavailable("校准后的标签内容超出纸张范围");
            }
        }
    }

    static String card(FixedAsset asset, String department, boolean qr, String payload) {
        return card(asset, department, FixedAssetLabelLayout.builtIn(qr ? "QR" : "BARCODE"), qr ? payload : null);
    }

    static String card(FixedAsset asset, String department, FixedAssetLabelLayout layout, String detailUrl) {
        String name = asset.assetName();
        String number = asset.assetCode();
        String usage = "使用部门：" + department;
        String purchased = "购置日期：" + asset.purchaseDate();
        boolean barcode = false;
        boolean qr = false;
        StringBuilder elements = new StringBuilder();
        for (var area : layout.fields()) {
            switch (area.field()) {
                case BARCODE -> {
                    barcode = true;
                    elements.append(machineCode(number, area));
                }
                case QR -> {
                    qr = true;
                    if (detailUrl == null || detailUrl.isBlank()) throw unavailable("无法确认资产扫码入口");
                    elements.append(machineCode(detailUrl, area));
                }
                case ASSET_NAME -> elements.append(textBlock(name, area, true));
                case ASSET_CODE -> elements.append(textBlock(number, area, true));
                case DEPARTMENT -> elements.append(textBlock(usage, area, false));
                case PURCHASE_DATE -> elements.append(textBlock(purchased, area, false));
            }
        }
        StringBuilder image = new StringBuilder("<svg xmlns=\"http://www.w3.org/2000/svg\" class=\"asset-label\"")
            .append(" viewBox=\"0 0 ").append(units(layout.widthMm())).append(' ').append(units(layout.heightMm()))
            .append("\" style=\"width:").append(mm(layout.widthMm())).append(";height:").append(mm(layout.heightMm()))
            .append(";overflow:visible")
            .append("\" role=\"img\" data-label-style=\"").append(qr ? (barcode ? "BARCODE_QR" : "QR") : "BARCODE")
            .append("\" data-asset-id=\"").append(asset.assetId()).append("\"><title>")
            .append(escape(name + "，" + number + "，" + usage + "，" + purchased)).append("</title>");
        return image.append(elements).append("</svg>").toString();
    }

    private static String textBlock(String text, FixedAssetLabelLayout.Area area, boolean bold) {
        List<String> glyphs = GRAPHEME.matcher(text).results().map(MatchResult::group).toList();
        if (glyphs.isEmpty()) return "";
        int width = units(area.widthMm());
        int height = units(area.heightMm());
        int x = units(area.xMm());
        int y = units(area.yMm());
        BigDecimal fontUnits = area.fontPt().multiply(MM_PER_INCH).movePointRight(3)
            .divide(POINTS_PER_INCH, 0, RoundingMode.HALF_UP);
        int maximum = fontUnits.min(BigDecimal.valueOf(Math.min(width, height))).intValueExact();
        if (!area.wrap()) maximum = Math.min(maximum, width / glyphs.size());
        // 只在各自文字框内按字素换行或缩字，不移动、覆盖机器码，也不裁切超长值。
        int size = largestFittingSize(glyphs.size(), width, height, maximum, area.wrap());
        int perLine = area.wrap() ? width / size : glyphs.size();
        long lineHeight = lineHeight(size);
        StringBuilder output = new StringBuilder();
        for (int start = 0; start < glyphs.size(); start += perLine) {
            List<String> line = glyphs.subList(start, Math.min(start + perLine, glyphs.size()));
            // 数字和拉丁字比全角字窄。显式约束每行的实际绘制宽度，避免目标浏览器字体差异造成越界。
            double units = 0;
            for (String glyph : line) units += glyph.codePoints().allMatch(c -> c < 128) ? 0.65 : 1;
            int length = Math.min(width, (int) Math.ceil(units * size));
            output.append("<text x=\"").append(x).append("\" y=\"").append(y + size + (start / perLine) * lineHeight)
                .append("\" font-size=\"").append(size).append("\" font-weight=\"").append(bold ? 700 : 400)
                .append("\" lengthAdjust=\"spacingAndGlyphs\" textLength=\"").append(length)
                .append("\" xml:space=\"preserve\">").append(escape(String.join("", line))).append("</text>");
        }
        return output.toString();
    }

    private static int largestFittingSize(int glyphs, int width, int height, int maximum, boolean wrap) {
        int low = MIN_TEXT_UNITS;
        int high = maximum;
        while (low <= high) {
            int size = low + (high - low) / 2;
            long columns = width / size;
            long lines = wrap ? (glyphs + columns - 1) / columns : 1;
            if (lines * lineHeight(size) <= height) low = size + 1;
            else high = size - 1;
        }
        if (high < MIN_TEXT_UNITS) throw unavailable("标签文字无法完整排入所选版面");
        return high;
    }

    private static long lineHeight(int size) {
        return size + (size + 3L) / 4;
    }

    private static String machineCode(String content, FixedAssetLabelLayout.Area box) {
        boolean qr = box.field() == FixedAssetLabelLayout.Field.QR;
        try {
            Map<EncodeHintType, ?> hints = qr
                ? Map.of(EncodeHintType.CHARACTER_SET, "UTF-8", EncodeHintType.MARGIN, 4)
                : Map.of(EncodeHintType.MARGIN, 20);
            BitMatrix matrix = new MultiFormatWriter().encode(content, qr ? BarcodeFormat.QR_CODE : BarcodeFormat.CODE_128,
                0, 0, hints);
            StringBuilder path = new StringBuilder();
            // 逐行合并连续的黑模块，保留 QR 四周静区和正方形模块；Code128 的条高由固定码区决定。
            for (int y = 0; y < matrix.getHeight(); y++) {
                int x = 0;
                while (x < matrix.getWidth()) {
                    if (!matrix.get(x, y)) {
                        x++;
                        continue;
                    }
                    int start = x++;
                    while (x < matrix.getWidth() && matrix.get(x, y)) x++;
                    path.append('M').append(start).append(' ').append(y).append('h').append(x - start)
                        .append("v1h-").append(x - start).append('z');
                }
            }
            return "<svg x=\"" + units(box.xMm()) + "\" y=\"" + units(box.yMm())
                + "\" width=\"" + units(box.widthMm()) + "\" height=\"" + units(box.heightMm())
                + "\" preserveAspectRatio=\"" + (qr ? "xMidYMid meet" : "none")
                + "\" viewBox=\"0 0 " + matrix.getWidth() + " " + matrix.getHeight()
                + "\" data-content=\"" + escape(content) + "\" shape-rendering=\"crispEdges\"><rect width=\"100%\" height=\"100%\" fill=\"white\"/>"
                + "<path d=\"" + path + "\"/></svg>";
        } catch (IllegalArgumentException | WriterException invalid) {
            throw unavailable("所选资产无法生成该样式的机器码");
        }
    }

    private static int units(BigDecimal millimeters) {
        return millimeters.movePointRight(3).intValueExact();
    }

    private static String mm(BigDecimal value) {
        return value.toPlainString() + "mm";
    }

    private static BusinessException unavailable(String message) {
        return new BusinessException(409105, message, HttpStatus.CONFLICT);
    }

    private static String escape(String value) {
        if (value.codePoints().anyMatch(codePoint -> (codePoint < 0x20 && codePoint != '\t' && codePoint != '\n' && codePoint != '\r')
            || (codePoint >= 0xd800 && codePoint <= 0xdfff) || codePoint == 0xfffe || codePoint == 0xffff)) {
            throw unavailable("所选资产包含无法完整显示的标签文字");
        }
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
            .replace("\"", "&quot;").replace("'", "&#39;");
    }
}
