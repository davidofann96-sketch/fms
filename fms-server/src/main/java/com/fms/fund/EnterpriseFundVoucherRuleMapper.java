package com.fms.fund;

import com.fms.tenant.TenantTableRouteService.FundBusinessScope;
import com.fms.tenant.TenantTableRouteService.BusinessTableAccess;
import java.util.List;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.ResultMap;
import org.apache.ibatis.annotations.Results;
import org.apache.ibatis.annotations.Select;

/** 企业资金制证规则固定表Mapper；每个版本只插入，不覆盖已引用规则。 */
@Mapper
interface EnterpriseFundVoucherRuleMapper {
    String RULE_FIELDS = """
        rule_id AS id, version, rule_name AS ruleName, account_code AS accountCode,
          direction, settlement_method_code AS settlementMethodCode,
          counterparty_keyword AS counterpartyKeyword, summary_keyword AS summaryKeyword,
          min_amount AS minAmount, max_amount AS maxAmount, effective_start AS effectiveStart,
          effective_end AS effectiveEnd, priority, counterpart_subject_code AS counterpartSubjectCode,
          enabled, automatic, created_at_text AS createdAtText
        """;

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("SELECT " + RULE_FIELDS + " FROM `${scope.getTable(access)}` ORDER BY rule_id")
    @Results(id = "fundVoucherRuleFacts")
    @ConstructorArgs({
        @Arg(name = "id", column = "id", javaType = Long.class),
        @Arg(name = "version", column = "version", javaType = Integer.class),
        @Arg(name = "ruleName", column = "ruleName", javaType = String.class),
        @Arg(name = "accountCode", column = "accountCode", javaType = String.class),
        @Arg(name = "direction", column = "direction", javaType = String.class),
        @Arg(name = "settlementMethodCode", column = "settlementMethodCode", javaType = String.class),
        @Arg(name = "counterpartyKeyword", column = "counterpartyKeyword", javaType = String.class),
        @Arg(name = "summaryKeyword", column = "summaryKeyword", javaType = String.class),
        @Arg(name = "minAmount", column = "minAmount", javaType = java.math.BigDecimal.class),
        @Arg(name = "maxAmount", column = "maxAmount", javaType = java.math.BigDecimal.class),
        @Arg(name = "effectiveStart", column = "effectiveStart", javaType = String.class),
        @Arg(name = "effectiveEnd", column = "effectiveEnd", javaType = String.class),
        @Arg(name = "priority", column = "priority", javaType = Integer.class),
        @Arg(name = "counterpartSubjectCode", column = "counterpartSubjectCode", javaType = String.class),
        @Arg(name = "enabled", column = "enabled", javaType = Integer.class),
        @Arg(name = "automatic", column = "automatic", javaType = Integer.class),
        @Arg(name = "createdAtText", column = "createdAtText", javaType = String.class)
    })
    List<FundVoucherRulePersistenceRow> selectRawRules(@Param("scope") FundBusinessScope scope,
        @Param("access") BusinessTableAccess access);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ResultMap("fundVoucherRuleFacts")
    @Select("SELECT " + RULE_FIELDS + " FROM `${scope.getTable(access)}` WHERE rule_id=#{id}")
    FundVoucherRulePersistenceRow selectWrittenRule(@Param("scope") FundBusinessScope scope,
        @Param("access") BusinessTableAccess access, @Param("id") long id);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        INSERT INTO `${scope.getTable(access)}`
          (version, rule_name, account_code, direction, settlement_method_code,
           counterparty_keyword, summary_keyword, min_amount, max_amount, effective_start,
           effective_end, priority, counterpart_subject_code, enabled, automatic, created_at_text)
        VALUES
          (#{row.version}, #{row.ruleName}, #{row.accountCode}, #{row.direction},
           #{row.settlementMethodCode}, #{row.counterpartyKeyword}, #{row.summaryKeyword},
           #{row.minAmount}, #{row.maxAmount}, #{row.effectiveStart}, #{row.effectiveEnd},
           #{row.priority}, #{row.counterpartSubjectCode}, #{row.enabled}, #{row.automatic},
           #{row.createdAtText})
        """)
    int insertRule(@Param("scope") FundBusinessScope scope, @Param("access") BusinessTableAccess access,
        @Param("row") FundVoucherRulePersistenceRow row);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("SELECT LAST_INSERT_ID()")
    Long selectLastInsertId(@Param("scope") FundBusinessScope scope, @Param("access") BusinessTableAccess access);

    default List<FundVoucherRule> findRules(FundBusinessScope scope) {
        requireScope(scope);
        BusinessTableAccess access = BusinessTableAccess.select("fund_voucher_rule");
        scope.beforeSql();
        FundBusinessScope.requireForSql(scope, access);
        List<FundVoucherRulePersistenceRow> rows = selectRawRules(scope, access);
        scope.afterSql();
        if (rows == null) throw invalid();
        return rows.stream().map(row -> row.checked().toRule(scope.getTenantCode())).toList();
    }

    default FundVoucherRule insert(FundBusinessScope scope, FundVoucherRule rule) {
        requireScope(scope);
        FundVoucherRulePersistenceRow row = FundVoucherRulePersistenceRow.fromRule(rule);
        if (row.id() != null) throw invalid();
        BusinessTableAccess insert = BusinessTableAccess.insert("fund_voucher_rule");
        scope.beforeSql();
        FundBusinessScope.requireForSql(scope, insert);
        int affected = insertRule(scope, insert, row);
        scope.afterSql();
        if (affected != 1) throw invalid();
        BusinessTableAccess select = BusinessTableAccess.select("fund_voucher_rule");
        scope.beforeSql();
        FundBusinessScope.requireForSql(scope, select);
        Long id = selectLastInsertId(scope, select);
        scope.afterSql();
        if (id == null || id <= 0) throw invalid();
        scope.beforeSql();
        FundBusinessScope.requireForSql(scope, select);
        FundVoucherRulePersistenceRow written = selectWrittenRule(scope, select, id);
        scope.afterSql();
        if (!row.withId(id).equals(written)) throw invalid();
        return written.toRule(scope.getTenantCode());
    }

    private static void requireScope(FundBusinessScope scope) {
        if (scope == null) throw invalid();
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("企业资金制证规则SQL访问不符合身份或完整性约束");
    }
}
