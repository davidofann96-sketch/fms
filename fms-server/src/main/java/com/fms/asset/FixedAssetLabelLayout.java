package com.fms.asset;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.common.exception.BusinessException;
import java.io.IOException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.springframework.http.HttpStatus;

/** 资产标签可绑定的字段及毫米坐标。布局正文不能引入可执行内容或别的资产字段。 */
record FixedAssetLabelLayout(BigDecimal widthMm, BigDecimal heightMm, List<Area> fields) {
    private static final ObjectMapper JSON = new ObjectMapper().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
    private static final String BUILTIN_RESOURCE = "/asset-labels/builtin-v1.json";
    private static final Set<String> LAYOUT_KEYS = Set.of("widthMm", "heightMm", "fields");
    private static final Set<String> AREA_KEYS = Set.of("field", "xMm", "yMm", "widthMm", "heightMm");
    private static final Set<String> TEXT_KEYS = Set.of("field", "xMm", "yMm", "widthMm", "heightMm", "fontPt", "wrap");

    enum Field {
        ASSET_NAME, ASSET_CODE, DEPARTMENT, PURCHASE_DATE, BARCODE, QR;

        boolean machineCode() {
            return this == BARCODE || this == QR;
        }

        String label() {
            return switch (this) {
                case ASSET_NAME -> "资产名称";
                case ASSET_CODE -> "资产编码";
                case DEPARTMENT -> "使用部门";
                case PURCHASE_DATE -> "购置日期";
                case BARCODE -> "条码";
                case QR -> "二维码";
            };
        }
    }

    record Area(Field field, BigDecimal xMm, BigDecimal yMm, BigDecimal widthMm, BigDecimal heightMm,
        BigDecimal fontPt, boolean wrap) {

        private BigDecimal right() { return xMm.add(widthMm); }
        private BigDecimal bottom() { return yMm.add(heightMm); }

        private boolean overlaps(Area other) {
            return xMm.compareTo(other.right()) < 0 && right().compareTo(other.xMm) > 0
                && yMm.compareTo(other.bottom()) < 0 && bottom().compareTo(other.yMm) > 0;
        }
    }

    FixedAssetLabelLayout {
        fields = List.copyOf(fields);
    }

    static FixedAssetLabelLayout parse(JsonNode source) {
        FixedAssetLabelLayout layout = parseDraft(source);
        EnumSet<Field> missing = EnumSet.of(Field.ASSET_NAME, Field.ASSET_CODE, Field.DEPARTMENT, Field.PURCHASE_DATE);
        layout.fields().forEach(area -> missing.remove(area.field()));
        if (!missing.isEmpty() || layout.fields().stream().noneMatch(area -> area.field().machineCode())) {
            throw invalid("标签须包含资产名称、资产编码、使用部门、购置日期以及至少一种机器码");
        }
        return layout;
    }

    static FixedAssetLabelLayout parseDraft(JsonNode source) {
        requireKeys(source, LAYOUT_KEYS);
        BigDecimal width = measure(source.get("widthMm"), true);
        BigDecimal height = measure(source.get("heightMm"), true);
        JsonNode nodes = source.get("fields");
        if (!nodes.isArray() || nodes.size() > Field.values().length) {
            throw invalid("标签字段列表无效");
        }
        List<Area> fields = new ArrayList<>(nodes.size());
        EnumSet<Field> used = EnumSet.noneOf(Field.class);
        for (JsonNode node : nodes) {
            Field field = field(node.path("field"));
            boolean machine = field.machineCode();
            requireKeys(node, machine ? AREA_KEYS : TEXT_KEYS);
            if (!used.add(field)) throw invalid(field.label() + "重复");
            if (!machine && !node.get("wrap").isBoolean()) throw invalid(field.label() + "的换行设置无效");
            Area area = new Area(field, measure(node.get("xMm"), false), measure(node.get("yMm"), false),
                measure(node.get("widthMm"), true), measure(node.get("heightMm"), true),
                machine ? null : measure(node.get("fontPt"), true), !machine && node.get("wrap").booleanValue());
            if (area.right().compareTo(width) > 0 || area.bottom().compareTo(height) > 0) {
                throw invalid(field.label() + "超出标签尺寸");
            }
            if (fields.stream().anyMatch(area::overlaps)) throw invalid(field.label() + "与其他字段重叠");
            fields.add(area);
        }
        return new FixedAssetLabelLayout(width, height, fields);
    }

    static FixedAssetLabelLayout builtIn(String style) {
        return switch (style) {
            case "BARCODE" -> Builtins.BARCODE;
            case "QR" -> Builtins.QR;
            default -> throw invalid("标签样式仅支持条码或二维码");
        };
    }

    JsonNode json() {
        var layout = JSON.createObjectNode().put("widthMm", widthMm).put("heightMm", heightMm);
        var nodes = layout.putArray("fields");
        for (Area area : fields) {
            var node = nodes.addObject().put("field", area.field().name())
                .put("xMm", area.xMm()).put("yMm", area.yMm())
                .put("widthMm", area.widthMm()).put("heightMm", area.heightMm());
            if (!area.field().machineCode()) node.put("fontPt", area.fontPt()).put("wrap", area.wrap());
        }
        return layout;
    }

    private static Field field(JsonNode value) {
        if (!value.isTextual()) throw invalid("标签字段无效");
        try {
            return Field.valueOf(value.textValue());
        } catch (IllegalArgumentException unknown) {
            throw invalid("标签包含不支持的字段");
        }
    }

    private static BigDecimal measure(JsonNode value, boolean positive) {
        if (!value.isNumber()) throw invalid("标签尺寸、位置和字号须为有效数字");
        BigDecimal number;
        try {
            number = value.decimalValue().stripTrailingZeros();
        } catch (NumberFormatException nonFinite) {
            throw invalid("标签尺寸、位置和字号须为有效数字");
        }
        if (number.signum() < (positive ? 1 : 0) || number.scale() > 3) {
            throw invalid("标签尺寸和字号须为正数，位置须为非负数，最多精确到三位小数");
        }
        // SVG 以千分之一毫米为整数坐标，拒绝无法精确绘制的数值。
        try {
            number.movePointRight(3).intValueExact();
        } catch (ArithmeticException tooLarge) {
            throw invalid("标签尺寸、位置或字号超出可绘制范围");
        }
        return number;
    }

    private static void requireKeys(JsonNode node, Set<String> keys) {
        if (node == null || !node.isObject() || node.size() != keys.size() || !keys.stream().allMatch(node::has)) {
            throw invalid("标签版式包含未知属性或缺少必需属性");
        }
    }

    private static BusinessException invalid(String message) {
        return new BusinessException(4002, message, HttpStatus.BAD_REQUEST);
    }

    private static final class Builtins {
        private static final JsonNode CONTENT = read();
        private static final FixedAssetLabelLayout BARCODE = parse(CONTENT.path("BARCODE").path("layout"));
        private static final FixedAssetLabelLayout QR = parse(CONTENT.path("QR").path("layout"));

        private static JsonNode read() {
            try (var input = FixedAssetLabelLayout.class.getResourceAsStream(BUILTIN_RESOURCE)) {
                if (input == null) throw new IllegalStateException("缺少内置资产标签版式");
                return JSON.readTree(input);
            } catch (IOException unavailable) {
                throw new IllegalStateException("无法读取内置资产标签版式", unavailable);
            }
        }
    }
}
