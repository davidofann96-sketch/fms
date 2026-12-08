package com.fms.voucher;

import java.util.Map;
import java.util.Set;

/** 模块07审计使用的固定资源、动作及字段；与原凭证和手工模板字段同义。 */
public final class VoucherAuditFieldCatalog {
    public static final String VOUCHER = "voucher";
    public static final String ENTRY = "voucher_entry";
    public static final String TEMPLATE = "voucher_entry_template";
    public static final String TEMPLATE_LINE = "voucher_entry_template_line";
    private static final Map<String, Map<String, String>> FIELDS = Map.of(
        VOUCHER, Map.ofEntries(
            Map.entry("year", "会计年度"), Map.entry("month", "会计月份"), Map.entry("versionCode", "科目版本"),
            Map.entry("voucherType", "凭证类型"), Map.entry("businessNo", "业务编号"),
            Map.entry("voucherTypeId", "凭证类型编码"), Map.entry("sequenceNo", "正式序号"),
            Map.entry("internalNo", "内部流水号"), Map.entry("formalNo", "正式凭证号"),
            Map.entry("voucherDate", "凭证日期"), Map.entry("summary", "凭证摘要"), Map.entry("source", "凭证来源"),
            Map.entry("attachmentCount", "附单据数"),
            Map.entry("sourceNo", "来源单号"), Map.entry("sourceVersion", "来源版本"), Map.entry("sourceRequestId", "来源请求号"), Map.entry("sourceDocumentType", "来源单据类型"), Map.entry("totalDebit", "借方合计"), Map.entry("totalCredit", "贷方合计"), Map.entry("status", "凭证状态"),
            Map.entry("submissionVersion", "提交版本"), Map.entry("createdBy", "制单人"), Map.entry("createdAt", "制单时间"),
            Map.entry("reviewedBy", "复核人"), Map.entry("reviewedAt", "复核时间"), Map.entry("returnReason", "复核退回原因"),
            Map.entry("postedBy", "记账人"), Map.entry("postedAt", "记账时间"), Map.entry("everPosted", "曾正式记账"),
            Map.entry("businessLinkId", "业务关联编号"), Map.entry("businessLinkStatus", "业务关联状态"),
            Map.entry("businessLinks", "业务关联状态明细")),
        ENTRY, Map.ofEntries(
            Map.entry("entryId", "分录编号"), Map.entry("lineNo", "分录行号"), Map.entry("subjectCode", "科目编码"), Map.entry("subjectName", "科目名称"),
            Map.entry("summary", "分录摘要"), Map.entry("debitAmount", "借方金额"), Map.entry("creditAmount", "贷方金额"),
            Map.entry("cashFlowItemKey", "现金流量项目"), Map.entry("auxiliaries", "辅助核算"),
            Map.entry("sourceLineNo", "来源行号"), Map.entry("sourceAggregationKey", "来源汇总键"),
            Map.entry("sourceRuleEntrySequence", "来源规则分录序号"), Map.entry("sourceLineNos", "来源行号集合")),
        TEMPLATE, Map.of("year", "会计年度", "versionCode", "科目版本", "templateName", "模板名称",
            "enabled", "启用状态", "archived", "归档状态"),
        TEMPLATE_LINE, Map.of("lineNo", "分录行号", "subjectCode", "科目编码", "subjectName", "科目名称", "summary", "分录摘要",
            "direction", "借贷方向", "amount", "金额", "auxiliaries", "辅助核算")
    );

    private VoucherAuditFieldCatalog() { }

    /** 给字段配置和读取双方使用相同的封闭资源集合。 */
    public static Set<String> resources() { return FIELDS.keySet(); }

    public static Set<String> fields(String resource) {
        Map<String, String> result = FIELDS.get(resource);
        if (result == null) throw new IllegalArgumentException("凭证审计字段资源未登记");
        return result.keySet();
    }

    /** 02四级规则仅覆盖07已确认的五个金额字段；审计字段集合不是敏感目录。 */
    public static Set<String> configurableSensitiveFields(String resource) {
        if (!FIELDS.containsKey(resource)) throw new IllegalArgumentException("凭证字段资源未登记");
        return switch (resource) {
            case VOUCHER -> Set.of("totalDebit", "totalCredit");
            case ENTRY -> Set.of("debitAmount", "creditAmount");
            case TEMPLATE_LINE -> Set.of("amount");
            case TEMPLATE -> Set.of();
            default -> throw new IllegalArgumentException("凭证字段资源未登记");
        };
    }
    public static String label(String resource, String field) {
        Map<String, String> definitions = FIELDS.get(resource);
        String label = definitions == null ? null : definitions.get(field);
        if (label == null) throw new IllegalArgumentException("凭证审计字段未登记");
        return label;
    }

    public static String readAction(String resource) {
        return switch (resource) {
            case VOUCHER, ENTRY -> "voucher:view";
            case TEMPLATE, TEMPLATE_LINE -> "voucher_template:view";
            default -> throw new IllegalArgumentException("凭证审计字段资源未登记");
        };
    }
}
