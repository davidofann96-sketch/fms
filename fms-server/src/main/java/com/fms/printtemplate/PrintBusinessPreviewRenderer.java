package com.fms.printtemplate;

import static com.fms.printtemplate.PrintPreviewEntryTable.blank;
import static com.fms.printtemplate.PrintPreviewEntryTable.money;
import static com.fms.printtemplate.PrintPreviewTypography.*;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.common.exception.BusinessException;
import com.fms.voucher.VoucherEntryResponse;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.geom.Line2D;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.imageio.ImageIO;
import javax.imageio.IIOImage;
import javax.imageio.ImageTypeSpecifier;
import javax.imageio.metadata.IIOMetadataNode;
import javax.imageio.stream.MemoryCacheImageInputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;

/** 将已校验的不可变布局及授权投影画成业务预览页。此入口无业务查询、文件发布或打印任务写入。 */
final class PrintBusinessPreviewRenderer {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final double PIXELS_PER_POINT = 2; // 144 dpi；分页始终按纸面物理尺寸计算。
    private static final long MAX_PAGE_PIXELS = 8_000_000;
    private static final long MAX_IMAGE_PIXELS = 24_000_000;
    private static final long MAX_PNG_BYTES = 32L * 1024 * 1024;
    private static final long MAX_RENDERED_PIXELS = 250_000_000;
    private static final Set<String> TOTALS = Set.of("debitTotal", "creditTotal");
    private static final Set<String> RESERVED = Set.of("debitTotal", "creditTotal", "creatorName", "reviewerName", "posterName");

    private record Component(JsonNode node, String type, String field, String scope, Style style, Box box) { }

    private final int width;
    private final int height;
    private final Color paperColor;
    private final List<Component> components = new ArrayList<>();
    private final Map<String, BufferedImage> pictures = new HashMap<>();
    private final Measurement measure = new Measurement();
    private Component table;
    private long imagePixels;
    private long pngBytes;

    private PrintBusinessPreviewRenderer(JsonNode layout, Font font, Map<String, PrintTemplateImage.Content> images) {
        var paper = layout.path("paper");
        width = pixels(points(paper, "widthMm"));
        height = pixels(points(paper, "heightMm"));
        if ((long) width * height > MAX_PAGE_PIXELS) throw overflow("纸张超出本次预览图像容量");
        var base = layout.path("outputStyle");
        paperColor = Color.decode(base.path("backgroundColor").asText("#FFFFFF"));
        var totals = new HashSet<String>();
        for (JsonNode node : layout.path("nodes")) {
            String type = node.path("type").asText();
            String field = node.path("fieldKey").asText();
            var component = new Component(node, type, field, node.path("repeatScope").asText(),
                Style.read(font, base, node.path("style")), Box.read(node));
            if ("entryTable".equals(type)) table = component;
            if (TOTALS.contains(field) && !totals.add(field)) throw overflow("一项合计只能绘制一次");
            if (type.equals("image") || type.equals("logo")) loadImage(node, images);
            components.add(component);
        }
        if (table != null) {
            for (Component c : components)
                if (RESERVED.contains(c.field) && table.box.rectangle().intersects(c.box.rectangle()))
                    throw overflow("合计或签字区域与分录表重叠");
        }
    }

    static List<PrintTemplatePreviewResponse.Page> render(String layoutJson, Font font,
        Map<String, PrintTemplateImage.Content> images, List<PrintVoucherPreviewResponse> vouchers, LocalDate printDate) {
        JsonNode layout;
        try {
            layout = JSON.readTree(layoutJson);
        } catch (JsonProcessingException invalid) {
            throw overflow("无法读取已冻结的打印布局");
        }
        var renderer = new PrintBusinessPreviewRenderer(layout, font, images);
        var result = new ArrayList<PrintTemplatePreviewResponse.Page>();
        try {
            for (var voucher : vouchers) {
                try {
                    renderer.addVoucher(result, voucher, printDate);
                } catch (BusinessException failure) {
                    throw new BusinessException(failure.code(), "凭证 " + voucher.voucherId() + "：" + failure.getMessage(), failure.status());
                }
            }
            return List.copyOf(result);
        } finally {
            renderer.pictures.values().forEach(BufferedImage::flush);
        }
    }

    private static int pixels(double points) {
        double pixels = Math.ceil(points * PIXELS_PER_POINT);
        if (!(pixels >= 1 && pixels <= MAX_PAGE_PIXELS)) throw overflow("纸张尺寸超出可绘制范围");
        return (int) pixels;
    }

    private void addVoucher(List<PrintTemplatePreviewResponse.Page> pages, PrintVoucherPreviewResponse voucher, LocalDate date) {
        var rows = table == null ? null : new PrintPreviewEntryTable(table.node, table.style, measure, voucher.entries());
        int count = rows == null ? 1 : rows.size();
        if (pages.size() + count > 1000) throw overflow("超过本次预览页数上限");
        if ((long) width * height * (pages.size() + count) > MAX_RENDERED_PIXELS)
            throw overflow("本次预览页的像素总量超出容量");
        for (int page = 0; page < count; page++) {
            BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = image.createGraphics();
            try {
                g.setColor(paperColor);
                g.fillRect(0, 0, width, height);
                g.scale(PIXELS_PER_POINT, PIXELS_PER_POINT);
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
                for (int index = 0; index < components.size(); index++) {
                    Component component = components.get(index);
                    try {
                        if (component == table) {
                            rows.paint(g, page);
                            continue;
                        }
                        String scope = TOTALS.contains(component.field) ? "LAST" : component.scope;
                        if ("FIRST".equals(scope) && page != 0 || "LAST".equals(scope) && page != count - 1) continue;
                        paint(g, component, voucher, date);
                    } catch (BusinessException failure) {
                        throw PrintTemplateLayout.componentFailure(index + 1, failure);
                    }
                }
                byte[] png = png(image);
                pngBytes += png.length;
                if (pngBytes > MAX_PNG_BYTES) throw overflow("本次预览图片总量超出容量");
                pages.add(new PrintTemplatePreviewResponse.Page(pages.size() + 1, Long.toString(voucher.voucherId()),
                    "image/png", Base64.getEncoder().encodeToString(png)));
            } finally {
                g.dispose();
                image.flush();
            }
        }
    }

    private void paint(Graphics2D g, Component c, PrintVoucherPreviewResponse voucher, LocalDate date) {
        Box b = c.box;
        Style style = c.style;
        if (c.type.equals("horizontalLine") || c.type.equals("verticalLine")) {
            if (style.stroke() == 0) return;
            g.setColor(style.edge());
            double available = c.type.equals("horizontalLine") ? b.h() : b.w();
            if (available > 0 && style.stroke() > available + EPSILON) throw overflow("线宽超出组件区域");
            g.setStroke(new BasicStroke(positiveStroke(style.stroke()), BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER));
            g.draw(c.type.equals("horizontalLine")
                ? new Line2D.Double(b.x(), b.y() + b.h() / 2, b.x() + b.w(), b.y() + b.h() / 2)
                : new Line2D.Double(b.x() + b.w() / 2, b.y(), b.x() + b.w() / 2, b.y() + b.h()));
            return;
        }
        double border = c.node.path("style").has("borderWidthMm") ? style.border() : 0;
        frame(g, b, style, c.type.equals("rect") ? style.stroke() : border);
        switch (c.type) {
            case "rect" -> { }
            case "image", "logo" -> {
                BufferedImage image = pictures.get(c.node.path("resourceId").asText());
                double scale = Math.min(b.w() / image.getWidth(), b.h() / image.getHeight());
                var transform = AffineTransform.getTranslateInstance(
                    b.x() + (b.w() - scale * image.getWidth()) / 2, b.y() + (b.h() - scale * image.getHeight()) / 2);
                transform.scale(scale, scale);
                g.drawImage(image, transform, null);
            }
            case "field", "text" -> {
                String value = c.type.equals("field") ? field(voucher, c.field, date) : c.node.path("text").asText();
                Box inner = b.inset(border);
                boolean amount = TOTALS.contains(c.field);
                var lines = measure.lines(value, style, inner.w(), !amount && style.wrap());
                draw(g, lines, style, inner, style.alignment(), amount && value.startsWith("-") ? Color.RED : style.color());
            }
            default -> throw overflow("冻结布局含无法绘制的组件");
        }
    }

    static void frame(Graphics2D g, Box b, Style style, double border) {
        if (style.fill() != null) {
            g.setColor(style.fill());
            g.fill(b.rectangle());
        }
        if (border == 0) return;
        if (border >= Math.min(b.w(), b.h())) throw overflow("边框占满组件区域");
        g.setColor(style.edge());
        g.setStroke(new BasicStroke(positiveStroke(border)));
        g.draw(new Rectangle2D.Double(b.x() + border / 2, b.y() + border / 2, b.w() - border, b.h() - border));
    }

    private static float positiveStroke(double value) {
        if (!(value > 0 && value <= Float.MAX_VALUE)) throw overflow("线宽超出可绘制范围");
        return (float) value;
    }

    private static String field(PrintVoucherPreviewResponse v, String key, LocalDate date) {
        return switch (key) {
            case "companyName" -> blank(v.companyName());
            case "voucherDate" -> blank(v.voucherDate());
            case "voucherWord" -> blank(v.voucherType());
            case "voucherDisplayNo" -> blank(v.voucherNo());
            case "voucherInternalNo" -> blank(v.voucherInternalNo());
            case "attachmentCount" -> blank(v.attachmentCount());
            case "creatorName" -> blank(v.createdBy());
            case "reviewerName" -> blank(v.reviewedBy());
            case "posterName" -> blank(v.postedBy());
            case "printDate" -> blank(date);
            case "debitSubject" -> blank(v.debitSubject());
            case "creditSubject" -> blank(v.creditSubject());
            case "debitTotal" -> total(v.entries(), true);
            case "creditTotal" -> total(v.entries(), false);
            default -> throw overflow("组件没有对应的冻结字段");
        };
    }

    private static String total(List<VoucherEntryResponse> entries, boolean debit) {
        // 汇总只取冻结的原始金额；任一未投影值均不作零，也不将逐行展示值回用于汇总。
        BigDecimal sum = BigDecimal.ZERO;
        for (var entry : entries) {
            BigDecimal amount = debit ? entry.debitAmount() : entry.creditAmount();
            if (amount == null) return "";
            sum = sum.add(amount);
        }
        return money(sum);
    }

    private void loadImage(JsonNode node, Map<String, PrintTemplateImage.Content> images) {
        String id = node.path("resourceId").asText();
        PrintTemplateImage.Content content = images.get(id);
        if (content == null) throw PrintTemplateImage.unavailable();
        if (pictures.containsKey(id)) return;
        if (!PrintTemplateImage.hexDigest(content.data()).equalsIgnoreCase(node.path("resourceSha256").asText()))
            throw PrintTemplateImage.unavailable();
        String format = switch (content.mediaType()) {
            case "image/png" -> "PNG";
            case "image/jpeg" -> "JPEG";
            default -> throw PrintTemplateImage.unavailable();
        };
        try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(content.data()))) {
            var readers = ImageIO.getImageReadersByFormatName(format);
            if (!readers.hasNext()) throw PrintTemplateImage.unavailable();
            var reader = readers.next();
            try {
                reader.setInput(input, true, true);
                int w = reader.getWidth(0), h = reader.getHeight(0);
                if (w < 1 || w > 4096 || h < 1 || h > 4096) throw PrintTemplateImage.unavailable();
                imagePixels += (long) w * h;
                if (imagePixels > MAX_IMAGE_PIXELS) throw overflow("本次预览图片像素总量超出容量");
                pictures.put(id, reader.read(0));
            } finally {
                reader.dispose();
            }
        } catch (IOException invalidImage) {
            throw PrintTemplateImage.unavailable();
        }
    }

    private static byte[] png(BufferedImage image) {
        var bytes = new ByteArrayOutputStream();
        var writers = ImageIO.getImageWritersByFormatName("png");
        if (!writers.hasNext()) throw overflow("无法生成预览图片");
        var writer = writers.next();
        try (var output = new MemoryCacheImageOutputStream(bytes)) {
            var params = writer.getDefaultWriteParam();
            var metadata = writer.getDefaultImageMetadata(ImageTypeSpecifier.createFromRenderedImage(image), params);
            var root = new IIOMetadataNode("javax_imageio_png_1.0");
            var physical = new IIOMetadataNode("pHYs");
            String pixelsPerMeter = Long.toString(Math.round(PIXELS_PER_POINT * POINTS_PER_MM * 1000));
            physical.setAttribute("pixelsPerUnitXAxis", pixelsPerMeter);
            physical.setAttribute("pixelsPerUnitYAxis", pixelsPerMeter);
            physical.setAttribute("unitSpecifier", "meter");
            root.appendChild(physical);
            metadata.mergeTree(root.getNodeName(), root);
            writer.setOutput(output);
            writer.write(null, new IIOImage(image, null, metadata), params);
            output.flush();
            return bytes.toByteArray();
        } catch (IOException failure) {
            throw overflow("无法生成预览图片");
        } finally {
            writer.dispose();
        }
    }
}
