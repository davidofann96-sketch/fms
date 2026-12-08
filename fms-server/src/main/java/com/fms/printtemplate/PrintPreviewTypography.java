package com.fms.printtemplate;

import com.fasterxml.jackson.databind.JsonNode;
import com.fms.common.exception.BusinessException;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.font.FontRenderContext;
import java.awt.font.LineBreakMeasurer;
import java.awt.font.TextAttribute;
import java.awt.font.TextLayout;
import java.awt.geom.AffineTransform;
import java.awt.geom.Rectangle2D;
import java.text.AttributedString;
import java.text.BreakIterator;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.springframework.http.HttpStatus;

/** 字体测量和绘制共用点（1/72英寸）；只在最终生成预览图时换算成像素。 */
final class PrintPreviewTypography {
    static final double POINTS_PER_MM = 72.0 / 25.4;
    static final double EPSILON = 0.00001;
    private static final FontRenderContext METRICS = new FontRenderContext(new AffineTransform(), true, true);

    private PrintPreviewTypography() { }

    static BusinessException overflow(String reason) {
        return new BusinessException(90160011, reason, HttpStatus.UNPROCESSABLE_ENTITY);
    }

    static double points(JsonNode node, String key) {
        double value = node.path(key).doubleValue() * POINTS_PER_MM;
        if (!Double.isFinite(value)) throw overflow("纸张或组件尺寸超出渲染范围");
        return value;
    }

    record Box(double x, double y, double w, double h) {
        static Box read(JsonNode node) {
            return new Box(points(node, "xMm"), points(node, "yMm"), points(node, "widthMm"), points(node, "heightMm"));
        }

        Box inset(double distance) {
            if (2 * distance >= w || 2 * distance >= h) throw overflow("边框占满组件区域");
            return new Box(x + distance, y + distance, w - 2 * distance, h - 2 * distance);
        }

        Rectangle2D rectangle() { return new Rectangle2D.Double(x, y, w, h); }
    }

    record Style(Font font, double lineHeight, Color color, Color fill, Color edge,
                 double border, double stroke, boolean wrap, String alignment) {
        static Style read(Font font, JsonNode base, JsonNode local) {
            var style = ((com.fasterxml.jackson.databind.node.ObjectNode) base).deepCopy();
            style.remove("backgroundColor");
            if (local.isObject()) style.setAll((com.fasterxml.jackson.databind.node.ObjectNode) local);
            float size = (float) style.path("fontSizePt").asDouble(12);
            boolean bold = local.has("bold") ? local.get("bold").asBoolean()
                : local.has("fontWeight") ? local.get("fontWeight").asInt() == 700
                : base.path("bold").asBoolean(base.path("fontWeight").asInt() == 700);
            double lh = size * style.path("lineHeight").asDouble(1.2);
            if (size <= 0 || !Float.isFinite(size) || !Double.isFinite(lh) || lh < size)
                throw overflow("字号或行高无法容纳正式字体");
            return new Style(font.deriveFont(bold ? Font.BOLD : Font.PLAIN, size), lh,
                Color.decode(style.path("textColor").asText("#000000")),
                style.has("backgroundColor") ? Color.decode(style.get("backgroundColor").asText()) : null,
                Color.decode(style.path("borderColor").asText("#000000")),
                style.path("borderWidthMm").asDouble(0.2) * POINTS_PER_MM,
                style.path("strokeWidthMm").asDouble(0.2) * POINTS_PER_MM,
                style.path("wrap").asBoolean(false), style.path("alignment").asText("LEFT"));
        }
    }

    record Line(TextLayout layout, double left, double width) {
        static Line of(TextLayout text) {
            Rectangle2D ink = text.getBounds();
            double left = Math.min(0, ink.getMinX());
            return new Line(text, left, Math.max(text.getAdvance(), ink.getMaxX()) - left);
        }
    }

    static final class Measurement {
        private int units;
        private int lineCount;

        List<Line> lines(String value, Style style, double width, boolean wrap) {
            if (width <= 0 || !Double.isFinite(width)) throw overflow("组件没有可用文本宽度");
            if (value.length() > 2_000_000 - units) throw overflow("文本超过本次预览测量上限");
            units += value.length();
            List<Line> result = new ArrayList<>();
            for (String part : value.split("\\r\\n|[\\r\\n]", -1)) {
                if (result.size() + lineCount >= 100_000) throw overflow("文本行数超过本次预览上限");
                if (part.isEmpty()) {
                    result.add(new Line(null, 0, 0));
                    continue;
                }
                if (style.font.canDisplayUpTo(part) != -1)
                    throw new BusinessException(90160003, "冻结字体缺少实际打印内容所需的字形", HttpStatus.CONFLICT);
                if (!wrap) {
                    Line line = Line.of(new TextLayout(part, style.font, METRICS));
                    if (line.width > width + EPSILON) throw overflow("未换行文本超出组件宽度");
                    result.add(line);
                    continue;
                }
                AttributedString text = new AttributedString(part);
                text.addAttribute(TextAttribute.FONT, style.font);
                var breaker = new LineBreakMeasurer(text.getIterator(), BreakIterator.getLineInstance(Locale.CHINA), METRICS);
                var graphemes = BreakIterator.getCharacterInstance(Locale.ROOT);
                graphemes.setText(part);
                while (breaker.getPosition() < part.length()) {
                    int start = breaker.getPosition();
                    int end = breaker.nextOffset((float) width);
                    if (!graphemes.isBoundary(end)) end = graphemes.preceding(end);
                    if (end <= start) throw overflow("单个字形超过组件宽度");
                    Line line = Line.of(breaker.nextLayout((float) width, end, false));
                    if (!graphemes.isBoundary(breaker.getPosition()) || line.width > width + EPSILON)
                        throw overflow("文字超出可安全换行的区域");
                    result.add(line);
                    if (result.size() + lineCount > 100_000) throw overflow("文本行数超过本次预览上限");
                }
            }
            lineCount += result.size();
            return result;
        }
    }

    static void draw(Graphics2D g, List<Line> lines, Style style, Box box, String align, Color color) {
        double used = lines.size() * style.lineHeight;
        if (used > box.h + EPSILON) throw overflow("文本超出组件可用高度");
        double top = box.y + (box.h - used) / 2;
        g.setColor(color);
        for (Line line : lines) {
            if (line.layout != null) {
                Rectangle2D ink = line.layout.getBounds();
                if (ink.getHeight() > style.lineHeight + EPSILON) throw overflow("行高无法完整显示实际字形");
                double spare = box.w - line.width;
                if (spare < -EPSILON) throw overflow("字形超出本列宽度");
                double x = box.x - line.left + switch (align) {
                    case "RIGHT" -> spare;
                    case "CENTER" -> spare / 2;
                    default -> 0;
                };
                double baseline = Math.max(-ink.getMinY(),
                    Math.min(style.lineHeight - ink.getMaxY(), (style.lineHeight + line.layout.getAscent() - line.layout.getDescent()) / 2));
                line.layout.draw(g, (float) x, (float) (top + baseline));
            }
            top += style.lineHeight;
        }
    }
}
