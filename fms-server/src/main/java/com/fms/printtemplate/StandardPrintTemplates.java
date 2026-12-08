package com.fms.printtemplate;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fms.common.exception.BusinessException;
import java.awt.Font;
import java.awt.FontFormatException;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.http.HttpStatus;

/** 模块16按标准布局及已有打印字段定义生成四个生产版本。 */
final class StandardPrintTemplates {
    static final List<String> TYPES = List.of("GL","REC","PAY","TRF");
    private static final List<String> CODES = List.of("SYS-JZ-STD","SYS-SK-STD","SYS-FK-STD","SYS-ZZ-STD");
    private static final List<String> VOUCHERS = List.of("记账凭证","收款凭证","付款凭证","转账凭证");
    private static final ObjectMapper JSON = new ObjectMapper()
        .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY, DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final List<String> FIELDS = List.of("companyName","voucherDate","voucherWord","voucherDisplayNo",
        "attachmentCount","debitSubject","creditSubject","entries","entrySummary","entrySubject","debitAmount",
        "creditAmount","debitTotal","creditTotal","creatorName","reviewerName","posterName","printDate");
    private static final Map<String,String> DEFINITIONS = catalog();
    private static final byte[] CATALOG_DIGEST = PrintInitializationPlan.digestBytes(bytes(DEFINITIONS));
    static final String FONT_ID = "noto-sans-cjk-sc-vf-2.004";
    private static final int FONT_BYTE_LENGTH = 36_144_788;
    private static final String FONT_SHA256 = "990c807e79c25662a5a9ecf7f971baeb2bf2eab9a559e5ecf15cdfdb8561d21f";
    private static final String LICENSE_SHA256 = "6a73f9541c2de74158c0e7cf6b0a58ef774f5a780bf191f2d7ec9cc53efe2bf2";
    private static volatile FontAsset verifiedFont;

    record Preset(String businessType, String code, String name, String voucherType, PrintTemplateVersionRow content) { }
    private record FontAsset(String id, byte[] digest, Font font, byte[] bytes) { }
    private StandardPrintTemplates() { }

    private static Map<String,String> catalog() {
        List<String> names=List.of("企业名称","凭证日期","凭证字","凭证展示编号","附件张数",
            "借方唯一可见科目编码及名称","贷方唯一可见科目编码及名称","获准分录原顺序","分录摘要",
            "分录原科目编码及名称","借方金额","贷方金额","借方合计","贷方合计","制单人","复核人","记账人","冻结打印日期");
        Map<String,String> fields = new LinkedHashMap<>();
        for (int index=0; index<FIELDS.size(); index++) fields.put(FIELDS.get(index),names.get(index));
        return java.util.Collections.unmodifiableMap(fields);
    }

    static String voucherType(String input) {
        int index = TYPES.indexOf(input);
        return index < 0 ? input : VOUCHERS.get(index);
    }
    static String code(String type) { return CODES.get(TYPES.indexOf(type)); }
    static String fieldName(String key) { return DEFINITIONS.get(key); }
    static byte[] layoutCatalogDigest(Map<String,String> additions) {
        var updated = new java.util.TreeMap<>(DEFINITIONS);
        updated.putAll(additions);
        return PrintInitializationPlan.digestBytes(bytes(updated));
    }
    static byte[] fontDigest() { return font().digest().clone(); }
    static Font previewFont(byte[] expectedDigest) {
        FontAsset asset = font();
        if (!Arrays.equals(asset.digest(), expectedDigest)) throw unavailable();
        return asset.font();
    }

    static ByteArrayInputStream openDesignFont() { return new ByteArrayInputStream(font().bytes()); }
    static void requireFont(String id) {
        if (!FONT_ID.equals(id)) throw unavailable();
        font();
    }
    static void requireCharacters(String text) {
        if (font().font().canDisplayUpTo(text) != -1) throw unavailable();
    }

    static List<Preset> load() {
        return TYPES.stream().map(StandardPrintTemplates::load).toList();
    }
    private static Preset load(String type) {
        JsonNode resource = parse(read("/print-templates/standard-v1/" + type + ".json", 1024 * 1024));
        String name=voucherType(type)+"（标准）";
        if (!type.equals(resource.path("businessType").asText()) || !code(type).equals(resource.path("templateCode").asText())
            || !name.equals(resource.path("templateName").asText()) || !(resource.get("layout") instanceof ObjectNode layout))
            throw invalid();
        FontAsset font = font();
        if (!(layout.get("outputStyle") instanceof ObjectNode style) || !"STANDARD_CHINESE".equals(style.path("fontResourceId").asText()))
            throw invalid();
        style.put("fontResourceId", font.id());
        var fields = validate(layout, type, font);
        var content = PrintTemplateContent.version("1", new String(bytes(fields), StandardCharsets.UTF_8),
            new String(bytes(layout), StandardCharsets.UTF_8));
        return new Preset(type,code(type),name,voucherType(type),new PrintTemplateVersionRow(null,null,null,
            content.schemaVersion(),content.componentsJson(),content.layoutJson(),content.semanticSha256(),
            CATALOG_DIGEST.clone(),null,font.digest().clone(),null,null,null));
    }

    static void requireUsable(PrintTemplateVersionRow version) {
        if (PrintTemplateLayout.isLayoutCatalog(version.fieldCatalogSha256())) {
            var checked = PrintTemplateLayout.validate(version.layoutJson(), null);
            if (!checked.schemaVersion().equals(version.schemaVersion())
                || !Arrays.equals(checked.fontRefsSha256(), version.fontRefsSha256())
                || !Arrays.equals(checked.semanticSha256(), version.semanticSha256())
                || version.imageRefsSha256() != null) throw invalid();
            return;
        }
        FontAsset font = font();
        if (!"1".equals(version.schemaVersion()) || !PrintTemplateContent.semanticMatches(version)
            || !Arrays.equals(version.fieldCatalogSha256(), CATALOG_DIGEST) || version.imageRefsSha256() != null
            || !Arrays.equals(version.fontRefsSha256(),font.digest()) || version.layoutJson()==null) throw invalid();
        validate(parse(version.layoutJson().getBytes(StandardCharsets.UTF_8)), null, font);
    }

    private static List<String> validate(JsonNode layout,String standardType,FontAsset font) {
        JsonNode paper=layout.path("paper"), style=layout.path("outputStyle"), nodes=layout.path("nodes");
        if (!layout.path("schemaVersion").isIntegralNumber() || layout.get("schemaVersion").intValue()!=1
            || !font.id().equals(style.path("fontResourceId").asText()) || !nodes.isArray() || nodes.isEmpty()) throw invalid();
        BigDecimal pageWidth=number(paper,"widthMm"),pageHeight=number(paper,"heightMm");
        if (standardType != null && (!"A4".equals(paper.path("paperKind").asText())
            || !"PORTRAIT".equals(paper.path("orientation").asText())
            || pageWidth.compareTo(BigDecimal.valueOf(210)) != 0 || pageHeight.compareTo(BigDecimal.valueOf(297)) != 0
            || !style.path("fontWeight").isIntegralNumber() || style.get("fontWeight").intValue() != 400
            || number(style, "fontSizePt").compareTo(BigDecimal.valueOf(12)) != 0
            || number(style, "scalePercent").compareTo(BigDecimal.valueOf(100)) != 0)) throw invalid();
        for (String margin : List.of("marginTopMm", "marginRightMm", "marginBottomMm", "marginLeftMm")) {
            BigDecimal mm = number(paper, margin);
            if (mm.signum() < 0 || standardType != null && mm.compareTo(BigDecimal.TEN) != 0) throw invalid();
        }
        Set<String> ids = new HashSet<>(); Set<String> fieldKeys = new java.util.LinkedHashSet<>();
        List<String> labels = new ArrayList<>();
        for (JsonNode node : nodes) {
            String id=node.path("componentId").asText(),type=node.path("type").asText();
            if (id.isBlank() || !ids.add(id) || !Set.of("field","text","entryTable").contains(type)
                || !Set.of("FIRST","EVERY","LAST").contains(node.path("repeatScope").asText())) throw invalid();
            if (standardType != null && "title".equals(id) && (!node.path("style").path("fontWeight").isIntegralNumber()
                || node.get("style").get("fontWeight").intValue() != 700)) throw invalid();
            BigDecimal x=number(node,"xMm"),y=number(node,"yMm"),w=number(node,"widthMm"),h=number(node,"heightMm");
            if (x.signum()<0 || y.signum()<0 || w.signum()<=0 || h.signum()<=0
                || x.add(w).compareTo(pageWidth)>0 || y.add(h).compareTo(pageHeight)>0) throw invalid();
            if ("text".equals(type)) labels.add(node.path("text").asText());
            else {
                String key=node.path("fieldKey").asText(); register(fieldKeys,key);
                String label = node.path("label").asText();
                labels.add(label.isEmpty() ? DEFINITIONS.get(key) : label);
                if ("entryTable".equals(type)) {
                    if (!"entries".equals(key) || !node.path("columns").isArray()) throw invalid();
                    BigDecimal total=BigDecimal.ZERO;
                    for (JsonNode column:node.get("columns")) {
                        register(fieldKeys,column.path("fieldKey").asText());
                        BigDecimal width=number(column,"widthMm"); if(width.signum()<=0)throw invalid();
                        total=total.add(width);labels.add(column.path("label").asText());
                    }
                    if(total.compareTo(w)!=0)throw invalid();
                }
            }
        }
        if (standardType!=null && (fieldKeys.contains("debitSubject")!=standardType.equals("REC")
            || fieldKeys.contains("creditSubject")!=standardType.equals("PAY")
            || !fieldKeys.containsAll(List.of("companyName","voucherDate","voucherWord","voucherDisplayNo","attachmentCount",
                "entries","entrySummary","entrySubject","debitAmount",
                "creditAmount","debitTotal","creditTotal","creatorName","reviewerName","posterName","printDate")))) throw invalid();
        if(font.font().canDisplayUpTo(String.join("",labels)+String.join("",DEFINITIONS.values()))!=-1) throw unavailable();
        return List.copyOf(labels);
    }
    private static void register(Set<String> fields,String field) {
        if (!DEFINITIONS.containsKey(field)) throw invalid();
        fields.add(field);
    }
    private static BigDecimal number(JsonNode node,String field) {
        if (!node.path(field).isNumber()) throw invalid();
        return node.get(field).decimalValue();
    }

    private static synchronized FontAsset font() {
        if (verifiedFont != null) return verifiedFont;
        String base="/print-templates/fonts/standard-chinese/";
        JsonNode manifest;
        try {
            manifest = JSON.readTree(readFontResource(base+"manifest.json",32768));
        } catch (IOException failure) {
            throw unavailable();
        }
        if (manifest == null || !manifest.isObject()) throw unavailable();
        byte[] fontBytes = readFontResource(base+"font.ttf", FONT_BYTE_LENGTH);
        byte[] license = readFontResource(base+"LICENSE.txt", 1024*1024);
        byte[] digest=PrintInitializationPlan.digestBytes(fontBytes);
        if (fontBytes.length != FONT_BYTE_LENGTH || !FONT_ID.equals(manifest.path("id").asText())
            || !FONT_SHA256.equals(manifest.path("sha256").asText()) || !FONT_SHA256.equals(HexFormat.of().formatHex(digest))
            || !LICENSE_SHA256.equals(manifest.path("licenseSha256").asText())
            || !LICENSE_SHA256.equals(PrintInitializationPlan.hexDigest(license))
            || !manifest.path("printAndEmbedLicensed").isBoolean() || !manifest.get("printAndEmbedLicensed").booleanValue())
            throw unavailable();
        try {
            Font actual=Font.createFont(Font.TRUETYPE_FONT,new ByteArrayInputStream(fontBytes));
            if(actual.canDisplayUpTo(String.join("",VOUCHERS))!=-1)throw unavailable();
            verifiedFont=new FontAsset(FONT_ID,digest,actual,fontBytes);
            return verifiedFont;
        } catch(IOException|FontFormatException failure){throw unavailable();}
    }
    private static byte[] readFontResource(String path, int limit) {
        try { return read(path, limit); }
        catch (BusinessException failure) { throw unavailable(); }
    }
    private static byte[] read(String path,int limit) {
        try(InputStream input=StandardPrintTemplates.class.getResourceAsStream(path)){
            if(input==null)throw unavailable();
            byte[] data=input.readNBytes(limit+1); if(data.length==0 || data.length>limit)throw invalid();
            return data;
        }catch(IOException failure){throw unavailable();}
    }
    private static JsonNode parse(byte[] data) {
        try{return JSON.readTree(data);}catch(IOException failure){throw invalid();}
    }
    private static byte[] bytes(Object value) {
        try{return JSON.writeValueAsBytes(value);}catch(IOException failure){throw invalid();}
    }
    private static BusinessException invalid(){return new BusinessException(90160001,"打印模板版式、字段或版本摘要不符",HttpStatus.BAD_REQUEST);}
    private static BusinessException unavailable(){return new BusinessException(90160003,"标准打印资源或已核中文字体不可用",HttpStatus.CONFLICT);}
}
