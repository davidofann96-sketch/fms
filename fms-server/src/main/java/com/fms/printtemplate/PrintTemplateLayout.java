package com.fms.printtemplate;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.common.exception.BusinessException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;

final class PrintTemplateLayout {
    private static final ObjectMapper JSON = new ObjectMapper(JsonFactory.builder().streamReadConstraints(
        StreamReadConstraints.builder().maxNestingDepth(12).build()).build())
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY,
            DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS, DeserializationFeature.USE_BIG_INTEGER_FOR_INTS);
    private static final Set<String> POSITIONS = Set.of("componentId","type","xMm","yMm","widthMm","heightMm","repeatScope","style");
    private static final Set<String> COLUMN_KEYS = Set.of("entrySummary","entrySubject","entrySubjectCode","entrySubjectName",
        "debitAmount","creditAmount");
    private static final Set<String> STYLE_KEYS = Set.of("fontResourceId","fontSizePt","fontWeight","bold","alignment",
        "lineHeight","wrap","strokeWidthMm","textColor","backgroundColor","borderColor","borderWidthMm");
    private static final Pattern COLOR = Pattern.compile("#[0-9a-fA-F]{6}");
    private static final Pattern MARKUP = Pattern.compile(
        "<\\s*+/?\\s*+[a-zA-Z][a-zA-Z0-9:-]*+(?:\\s++[^<>]*+)?/?>|<!\\s*+(?:DOCTYPE|--)",
        Pattern.CASE_INSENSITIVE);
    private static final Map<String,String> EXTRA_FIELDS = Map.of("voucherInternalNo","凭证内部编号",
        "entrySubjectCode","分录原科目编码","entrySubjectName","分录原科目名称");

    private PrintTemplateLayout() { }

    static boolean isLayoutCatalog(byte[] digest) {
        return java.util.Arrays.equals(StandardPrintTemplates.layoutCatalogDigest(EXTRA_FIELDS), digest);
    }
    static boolean contentChanged(PrintTemplatePersistenceRow before, PrintTemplateVersionRow submitted) {
        if (before.currentVersionId() == null || before.layoutJson() == null) return true;
        var original = PrintTemplateContent.version("1", null, before.layoutJson());
        var requested = PrintTemplateContent.version("1", null, submitted.layoutJson());
        return !java.util.Arrays.equals(original.semanticSha256(), requested.semanticSha256());
    }

    static PrintTemplateVersionRow validate(String raw, String voucherType) {
        return validate(raw, voucherType, false);
    }

    static PrintTemplateVersionRow validateEnterprise(String raw, String voucherType) {
        return validate(raw, voucherType, true);
    }

    private static PrintTemplateVersionRow validate(String raw, String voucherType, boolean enterprise) {
        if (raw == null || raw.length() > 1024*1024 || raw.getBytes(StandardCharsets.UTF_8).length > 1024*1024
            || !StandardCharsets.UTF_8.newEncoder().canEncode(raw)) throw invalid();
        try {
            JsonNode root = JSON.readTree(raw);
            keys(root, Set.of("schemaVersion","paper","outputStyle","nodes"));
            if (!root.path("schemaVersion").isIntegralNumber() || !BigDecimal.ONE.equals(root.get("schemaVersion").decimalValue()))
                throw invalid();
            var area = paper(root.get("paper"));
            JsonNode output = root.get("outputStyle");
            keys(output, STYLE_KEYS, Set.of("scalePercent"));
            style(output);
            if (output.has("scalePercent") && decimal(output,"scalePercent").compareTo(BigDecimal.valueOf(100)) != 0)
                throw invalid();
            JsonNode nodes = root.path("nodes");
            if (!nodes.isArray() || nodes.size() > 2000) throw invalid();
            var ids = new HashSet<String>();
            var labels = new ArrayList<String>();
            var images = new java.util.TreeMap<String,String>();
            byte[] fontDigest = StandardPrintTemplates.fontDigest();
            boolean hasTable = false;
            for (int index = 0; index < nodes.size(); index++) {
                JsonNode node = nodes.get(index);
                try {
                    int firstLabel = labels.size();
                    String type = text(node,"type");
                    if (!ids.add(text(node,"componentId"))) throw invalid();
                    choice(node,"repeatScope",Set.of("FIRST","EVERY","LAST"));
                    if (node.has("style")) {
                        keys(node.get("style"),STYLE_KEYS);
                        style(node.get("style"));
                    }
                    bounds(node,type,area);
                    switch (type) {
                        case "text" -> {
                            keys(node,POSITIONS,Set.of("text"));
                            labels.add(literal(node,"text"));
                        }
                        case "field" -> {
                            keys(node,POSITIONS,Set.of("fieldKey","label"));
                            String field=text(node,"fieldKey");
                            if (COLUMN_KEYS.contains(field) || "entries".equals(field)) throw unknownField();
                            if (voucherType != null && (("debitSubject".equals(field) && !"收款凭证".equals(voucherType))
                                || ("creditSubject".equals(field) && !"付款凭证".equals(voucherType)))) throw unknownField();
                            labels.add(label(node, field));
                        }
                        case "rect","horizontalLine","verticalLine" -> {
                            keys(node,POSITIONS);
                            labels.add(switch(type) {case "rect" -> "矩形";case "horizontalLine" -> "横线";default -> "竖线";});
                        }
                        case "entryTable" -> {
                            if (hasTable) throw invalid();
                            hasTable = true;
                            table(node,labels);
                        }
                        case "image","logo" -> {
                            keys(node,POSITIONS,Set.of("resourceId","resourceSha256","fit"));
                            addImage(node, images);
                            if (!enterprise) throw PrintTemplateImage.unavailable();
                            labels.add("logo".equals(type) ? "企业标志" : "图片");
                        }
                        default -> throw invalid();
                    }
                    StandardPrintTemplates.requireCharacters(String.join("", labels.subList(firstLabel, labels.size())));
                } catch (BusinessException cause) {
                    throw componentFailure(index + 1, cause);
                } catch (ArithmeticException | NumberFormatException invalidNumber) {
                    throw componentFailure(index + 1, invalid());
                }
            }
            String components = JSON.writeValueAsString(labels);
            var content = PrintTemplateContent.version("1", components, raw);
            return new PrintTemplateVersionRow(null,null,null,"1",components,raw,content.semanticSha256(),
                StandardPrintTemplates.layoutCatalogDigest(EXTRA_FIELDS),imageDigest(images),fontDigest,
                null,null,null);
        } catch (JsonProcessingException | ArithmeticException | NumberFormatException invalidJson) {
            throw invalid();
        }
    }

    static BusinessException componentFailure(int index, BusinessException cause) {
        return new BusinessException(cause.code(), "第" + index + "个组件：" + cause.getMessage(), cause.status());
    }

    private static void addImage(JsonNode node, Map<String,String> images) {
        String id = text(node,"resourceId");
        String sha = text(node,"resourceSha256");
        if (!PrintTemplateImage.validId(id) || !sha.matches("[a-fA-F0-9]{64}")
            || !"contain".equals(text(node,"fit"))) throw invalid();
        sha = sha.toLowerCase(java.util.Locale.ROOT);
        String existing = images.putIfAbsent(id, sha);
        if (existing != null && !existing.equals(sha)) throw PrintTemplateImage.unavailable();
    }

    private static byte[] imageDigest(java.util.SortedMap<String,String> images) throws JsonProcessingException {
        if (images.isEmpty()) return null;
        var refs = JSON.createArrayNode();
        images.forEach((id, sha) -> refs.addObject().put("resourceId", id).put("resourceSha256", sha));
        return PrintTemplateImage.digest(JSON.writeValueAsBytes(refs));
    }

    static Map<String,String> verifiedImages(PrintTemplateVersionRow row) {
        var images = new java.util.TreeMap<String,String>();
        if (row == null) return images;
        try {
            if (row.layoutJson() != null) {
                var nodes = JSON.readTree(row.layoutJson()).path("nodes");
                for (var node : nodes) {
                    String type = node.path("type").asText();
                    if ("image".equals(type) || "logo".equals(type)) addImage(node, images);
                }
            }
            if (!java.util.Arrays.equals(imageDigest(images), row.imageRefsSha256())
                || (!images.isEmpty() && !PrintTemplateContent.semanticMatches(row))) throw PrintTemplateImage.unavailable();
            return images;
        } catch (JsonProcessingException invalidJson) {
            throw PrintTemplateImage.unavailable();
        }
    }

    static int firstImageComponent(String layoutJson, String resourceId) {
        try {
            JsonNode nodes = JSON.readTree(layoutJson).path("nodes");
            for (int index = 0; index < nodes.size(); index++) {
                if (resourceId.equals(nodes.get(index).path("resourceId").asText())) return index + 1;
            }
        } catch (JsonProcessingException invalidJson) {
            // 保留原资源错误，不能假定组件位置。
        }
        return 0;
    }

    private record Area(BigDecimal left, BigDecimal top, BigDecimal right, BigDecimal bottom) { }
    private static Area paper(JsonNode paper) {
        keys(paper,Set.of("paperKind","orientation","widthMm","heightMm","marginLeftMm","marginRightMm","marginTopMm","marginBottomMm"));
        String kind=text(paper,"paperKind");
        if (!kind.matches("[A-Za-z0-9_-]+")) throw invalid();
        String orientation=choice(paper,"orientation",Set.of("PORTRAIT","LANDSCAPE"));
        BigDecimal width=positive(paper,"widthMm"), height=positive(paper,"heightMm");
        if (("PORTRAIT".equals(orientation) && width.compareTo(height)>0)
            || ("LANDSCAPE".equals(orientation) && width.compareTo(height)<0)) throw invalid();
        if ("A4".equals(kind) && (width.min(height).compareTo(BigDecimal.valueOf(210))!=0
            || width.max(height).compareTo(BigDecimal.valueOf(297))!=0)) throw invalid();
        BigDecimal left=nonNegative(paper,"marginLeftMm"), top=nonNegative(paper,"marginTopMm");
        BigDecimal right=width.subtract(nonNegative(paper,"marginRightMm"));
        BigDecimal bottom=height.subtract(nonNegative(paper,"marginBottomMm"));
        if (right.compareTo(left)<=0 || bottom.compareTo(top)<=0) throw invalid();
        return new Area(left,top,right,bottom);
    }
    private static void bounds(JsonNode node,String type,Area area) {
        BigDecimal x=decimal(node,"xMm"), y=decimal(node,"yMm"), w=nonNegative(node,"widthMm"), h=nonNegative(node,"heightMm");
        boolean horizontal = "horizontalLine".equals(type);
        boolean vertical = "verticalLine".equals(type);
        if ((!vertical && w.signum() == 0) || (!horizontal && h.signum() == 0)
            || (horizontal && w.compareTo(h) < 0) || (vertical && h.compareTo(w) < 0)
            || x.compareTo(area.left()) < 0 || y.compareTo(area.top()) < 0
            || x.add(w).compareTo(area.right()) > 0 || y.add(h).compareTo(area.bottom()) > 0) {
            throw invalid();
        }
    }
    private static void table(JsonNode node,List<String> labels) {
        keys(node,POSITIONS,Set.of("fieldKey","label","columns","minRowHeightMm","headerHeightMm","repeatHeader"));
        if (!"entries".equals(text(node,"fieldKey"))) throw unknownField();
        labels.add(label(node,"entries"));
        if (!node.path("repeatHeader").isBoolean()) throw invalid();
        if (positive(node,"minRowHeightMm").add(positive(node,"headerHeightMm")).compareTo(positive(node,"heightMm"))>0)
            throw invalid();
        JsonNode columns=node.path("columns");
        if (!columns.isArray() || columns.isEmpty()) throw invalid();
        var seen = new HashSet<String>();
        BigDecimal sum=BigDecimal.ZERO;
        for (JsonNode col:columns) {
            keys(col,Set.of("fieldKey","label","widthMm","alignment","wrap"));
            String field=text(col,"fieldKey");
            if (!COLUMN_KEYS.contains(field)) throw unknownField();
            if (!seen.add(field) || !col.path("wrap").isBoolean()) throw invalid();
            choice(col,"alignment",Set.of("LEFT","CENTER","RIGHT"));
            sum=sum.add(positive(col,"widthMm"));
            labels.add(label(col,field));
        }
        if (sum.compareTo(decimal(node,"widthMm"))!=0) throw invalid();
    }
    private static String label(JsonNode node,String key) {
        String name=EXTRA_FIELDS.getOrDefault(key, StandardPrintTemplates.fieldName(key));
        if (name==null) throw unknownField();
        String label=node.has("label") ? literal(node,"label") : "";
        return label.isEmpty() ? name : label;
    }
    private static void style(JsonNode node) {
        if (node.has("fontResourceId")) StandardPrintTemplates.requireFont(text(node,"fontResourceId"));
        if (node.has("fontSizePt")) positive(node,"fontSizePt");
        if (node.has("lineHeight")) positive(node,"lineHeight");
        if (node.has("fontWeight") && (!node.get("fontWeight").isIntegralNumber()
            || !Set.of("400","700").contains(node.get("fontWeight").asText()))) throw invalid();
        if (node.has("bold") && !node.get("bold").isBoolean() || node.has("wrap") && !node.get("wrap").isBoolean()) throw invalid();
        if (node.has("bold") && node.has("fontWeight") && node.get("bold").booleanValue() != (node.get("fontWeight").intValue()==700))
            throw invalid();
        if (node.has("alignment")) choice(node,"alignment",Set.of("LEFT","CENTER","RIGHT"));
        for (String key:List.of("textColor","backgroundColor","borderColor"))
            if (node.has(key) && !COLOR.matcher(text(node,key)).matches()) throw invalid();
        for (String key:List.of("strokeWidthMm","borderWidthMm")) if (node.has(key)) nonNegative(node,key);
    }
    private static String literal(JsonNode node,String key) {
        if (!node.path(key).isTextual()) throw invalid();
        String value=node.get(key).textValue();
        if (!StandardCharsets.UTF_8.newEncoder().canEncode(value) || MARKUP.matcher(value).find()) throw invalid();
        return value;
    }
    private static String text(JsonNode node,String key) {
        if (node==null || !node.path(key).isTextual() || node.get(key).textValue().isBlank()) throw invalid();
        return node.get(key).textValue();
    }
    private static String choice(JsonNode node,String key,Set<String> choices) {
        String value=text(node,key);
        if (!choices.contains(value)) throw invalid();
        return value;
    }
    private static BigDecimal decimal(JsonNode node,String key) {
        if (!node.path(key).isNumber()) throw invalid();
        BigDecimal value=node.get(key).decimalValue();
        if (value.scale() < -1000 || value.scale() > 1000) throw invalid();
        return value;
    }
    private static BigDecimal nonNegative(JsonNode node,String key) {
        BigDecimal value=decimal(node,key);
        if (value.signum()<0) throw invalid();
        return value;
    }
    private static BigDecimal positive(JsonNode node,String key) {
        BigDecimal value=decimal(node,key);
        if (value.signum()<=0) throw invalid();
        return value;
    }
    private static void keys(JsonNode node,Set<String> allowed) { keys(node,allowed,Set.of()); }
    private static void keys(JsonNode node,Set<String> common,Set<String> extra) {
        if (node==null || !node.isObject()) throw invalid();
        node.fieldNames().forEachRemaining(key -> { if (!common.contains(key) && !extra.contains(key)) throw invalid(); });
    }
    private static BusinessException unknownField() {
        return new BusinessException(90160002,"打印字段未登记或不适用于该位置",HttpStatus.BAD_REQUEST);
    }
    private static BusinessException invalid() {
        return new BusinessException(90160001,"打印布局的结构、纸张、位置或样式不符合要求",HttpStatus.BAD_REQUEST);
    }
}
