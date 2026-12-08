package com.fms.report;

import java.util.List;
import java.util.stream.Stream;

/** 固定报表定义中的行身份、合计参与及受控取数选择。 */
public record ReportTemplateLineDefinition(int version, String contractKey, String section, String role,
    boolean participatesInTotal, List<Source> sources) {

    public record Source(Kind kind, Sign sign, String subjectCode, String itemKey, String partition,
        List<String> relatedSubjectCodes, Condition condition) {
        public Stream<String> subjectCodes() {
            return Stream.concat(Stream.ofNullable(subjectCode),
                relatedSubjectCodes == null ? Stream.empty() : relatedSubjectCodes.stream());
        }
    }

    public enum Kind {
        DEBIT_BALANCE, CREDIT_BALANCE, DETAIL_DEBIT_BALANCE, DETAIL_CREDIT_BALANCE,
        NORMAL_DEBIT_MOVEMENT, NORMAL_CREDIT_MOVEMENT,
        CASH_FLOW_ITEM, CASH_FLOW_NET_ITEM, CASH_EQUIVALENTS_EXCHANGE_EFFECT, CASH_EQUIVALENTS_OPENING,
        NORMAL_DEBIT_MOVEMENT_WITH_CONFIGURED_ITEMS, CONFIGURED_NORMAL_CREDIT_MOVEMENT,
        REPORT_ITEM_SUBSET, REPORT_ITEM_SUBSET_NORMAL_DEBIT, REPORT_ITEM_SUBSET_NORMAL_CREDIT,
        AFTER_TAX_OTHER_COMPREHENSIVE_INCOME, NET_PROFIT_BY_OPERATION, BASIC_EPS, DILUTED_EPS,
        SIGNED_DEBIT_BALANCE, SIGNED_CREDIT_BALANCE, MATURITY_DEBIT_PORTION, MATURITY_CREDIT_PORTION,
        CONFIGURED_MATURITY_DEBIT_PORTION, CONFIGURED_DEBIT_BALANCE, CONFIGURED_CREDIT_BALANCE,
        REPORT_ITEM_SUBJECT_SUBSET, STATUTORY_UNDISTRIBUTED_PROFIT
    }

    public enum Condition { INVESTMENT_PROPERTY_COST, INVESTMENT_PROPERTY_FAIR_VALUE }

    public enum Sign { ADD, SUBTRACT, INFLOW, OUTFLOW, SIGNED }
}
