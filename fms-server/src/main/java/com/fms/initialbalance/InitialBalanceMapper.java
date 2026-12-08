package com.fms.initialbalance;

import com.fms.period.PeriodIdentifierTypeHandler;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantTableRouteService.BusinessTableAccess;
import com.fms.tenant.TenantTableRouteService.AccountingBusinessWriteScope;
import com.fms.tenant.TenantTableRouteService.AccountingBusinessReadScope;
import com.fms.tenant.TenantTableRouteService.InitialBalanceTrialScope;
import com.fms.tenant.TenantTableRouteService.ExternalAccountingBusinessReadScope;
import com.fms.tenant.TenantTableRouteService.ReportReadScope;
import com.fms.tenant.TenantTableRouteService.ReportWriteScope;
import com.fms.tenant.TenantTableRouteService.TenantArchiveTableReadScope;
import java.util.List;
import java.util.function.Supplier;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Result;
import org.apache.ibatis.annotations.ResultMap;
import org.apache.ibatis.annotations.Results;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 企业期初表组固定映射；物理表名只能来自当前可信业务路由。 */
@Mapper
public interface InitialBalanceMapper {
    default boolean hasAnyInitialBalanceRecords(TenantArchiveTableReadScope scope) {
        return withArchiveSelect(scope, "initial_balance", () -> queryHasAnyInitialBalanceRecords(scope) != null);
    }

    private static <T> T withArchiveSelect(TenantArchiveTableReadScope scope, String logicalName,
        Supplier<T> query) {
        if (scope == null) throw new IllegalArgumentException("企业归档期初余额读取作用域无效");
        scope.beforeSql(logicalName);
        boolean claimed = false;
        Throwable failure = null;
        try {
            TenantArchiveTableReadScope.requireForSql(scope, logicalName);
            scope.getTable(logicalName);
            claimed = true;
            return query.get();
        } catch (RuntimeException | Error thrown) {
            failure = thrown;
            throw thrown;
        } finally {
            if (claimed) cleanup(scope::afterSql, failure);
            else if (failure != null) cleanup(scope::close, failure);
        }
    }

    private static void cleanup(Runnable action, Throwable failure) {
        try {
            action.run();
        } catch (RuntimeException | Error cleanupFailure) {
            if (failure == null) throw cleanupFailure;
            if (failure != cleanupFailure) failure.addSuppressed(cleanupFailure);
        }
    }

    private static <T> T withReportReadSelect(ReportReadScope scope, Supplier<T> query,
        BusinessTableAccess... access) {
        if (scope == null) throw new IllegalArgumentException("报表期初读取作用域无效");
        scope.beforeSql();
        boolean claimed = false;
        Throwable failure = null;
        try {
            ReportReadScope.requireForSql(scope, access);
            claimed = true;
            return query.get();
        } catch (RuntimeException | Error thrown) {
            failure = thrown;
            throw thrown;
        } finally {
            if (claimed) cleanup(scope::afterSql, failure);
            else if (failure != null) cleanup(scope::close, failure);
        }
    }

    private static <T> T withReportWriteSelect(ReportWriteScope scope, Supplier<T> query,
        BusinessTableAccess... access) {
        if (scope == null) throw new IllegalArgumentException("报表写入事务内期初读取作用域无效");
        scope.beforeSql();
        boolean claimed = false;
        Throwable failure = null;
        try {
            ReportWriteScope.requireForSql(scope, access);
            claimed = true;
            return query.get();
        } catch (RuntimeException | Error thrown) {
            failure = thrown;
            throw thrown;
        } finally {
            if (claimed) cleanup(scope::afterSql, failure);
            else if (failure != null) cleanup(scope::close, failure);
        }
    }

    default List<InitialBalanceMainRow> findExternalRecords(ExternalAccountingBusinessReadScope scope, int year,
        String periodId) {
        if (scope == null || scope.getYear() != year) throw new IllegalArgumentException("外部期初年度与授权年度不一致");
        return withExternalSelect(scope, () -> queryExternalRecords(scope, year, periodId));
    }

    default List<InitialBalanceDetailRow> findExternalDetails(ExternalAccountingBusinessReadScope scope, int year,
        String periodId) {
        if (scope == null || scope.getYear() != year) throw new IllegalArgumentException("外部期初年度与授权年度不一致");
        return withExternalSelect(scope, () -> queryExternalDetails(scope, year, periodId));
    }

    default InitialBalanceYearStateRow findExternalYearState(ExternalAccountingBusinessReadScope scope, int year) {
        if (scope == null || scope.getYear() != year) throw new IllegalArgumentException("外部期初年度与授权年度不一致");
        return withExternalSelect(scope, () -> queryExternalYearState(scope, year));
    }

    private static <T> T withExternalSelect(ExternalAccountingBusinessReadScope scope, Supplier<T> query) {
        scope.beforeSql();
        boolean claimed = false;
        Throwable failure = null;
        try {
            ExternalAccountingBusinessReadScope.requireForSql(scope);
            claimed = true;
            return query.get();
        } catch (RuntimeException | Error thrown) {
            failure = thrown;
            throw thrown;
        } finally {
            if (claimed) cleanup(scope::afterSql, failure);
            else if (failure != null) cleanup(scope::close, failure);
        }
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        SELECT 1 FROM `${scope.getTable('initial_balance')}` LIMIT 1
        </script>
        """)
    Integer queryHasAnyInitialBalanceRecords(@Param("scope") TenantArchiveTableReadScope scope);

    default boolean hasPostedOrUnverifiedVouchers(AccountingBusinessReadScope scope) {
        scope.beforeSql();
        try {
            return queryHasPostedOrUnverifiedVouchers(AccountingBusinessReadScope.requireForSql(scope));
        } finally {
            scope.afterSql();
        }
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT EXISTS (
            SELECT 1 FROM `${scope.initialBalanceSupplementVoucherTable}`
            WHERE year=#{scope.year}
              AND (ever_posted IS NULL OR ever_posted != 0 OR sequence_no IS NOT NULL
                   OR OCTET_LENGTH(formal_no) > 0 OR posted_at IS NOT NULL OR OCTET_LENGTH(posted_by) > 0
                   OR status IS NULL OR BINARY status NOT IN ('草稿', '待复核', '已审核', '已作废'))
            FOR SHARE
        )
        """)
    boolean queryHasPostedOrUnverifiedVouchers(@Param("scope") AccountingBusinessReadScope scope);

    default List<InitialBalanceMainRow> findBusinessRecords(AccountingBusinessReadScope scope, String periodId) {
        scope.beforeSql();
        try {
            AccountingBusinessReadScope sqlScope = AccountingBusinessReadScope.requireForSql(scope);
            return queryBusinessRecords(sqlScope, sqlScope.getYear(), periodId);
        } finally {
            scope.afterSql();
        }
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Results(value = {
        @Result(column = "year", property = "year"),
        @Result(column = "period_id", property = "periodId", typeHandler = PeriodIdentifierTypeHandler.class),
        @Result(column = "subject_code", property = "subjectCode"),
        @Result(column = "version_code", property = "versionCode"),
        @Result(column = "debit_amount", property = "debitAmount"),
        @Result(column = "credit_amount", property = "creditAmount"),
        @Result(column = "initial_date", property = "initialDate"),
        @Result(column = "remark", property = "remark"),
        @Result(column = "details_is_null", property = "detailsIsNull"),
        @Result(column = "balance_direction", property = "balanceDirection"),
        @Result(column = "amount_text", property = "amountText")
    })
    @Select("""
        SELECT year, period_id, subject_code, version_code, debit_amount, credit_amount,
               initial_date, remark, details_is_null, balance_direction, amount_text
        FROM `${scope.initialBalanceTable}`
        WHERE year=#{year} AND period_id=#{periodId,jdbcType=VARBINARY,typeHandler=com.fms.period.PeriodIdentifierTypeHandler}
        ORDER BY subject_code
        """)
    List<InitialBalanceMainRow> queryBusinessRecords(@Param("scope") AccountingBusinessReadScope scope,
        @Param("year") int year, @Param("periodId") String periodId);

    default List<InitialBalanceMainRow> findReportRecords(ReportReadScope scope, int year, String periodId) {
        return withReportReadSelect(scope, () -> queryReportRecords(scope, year, periodId),
            BusinessTableAccess.select("initial_balance"));
    }

    default List<InitialBalanceMainRow> findReportRecords(ReportWriteScope scope, int year, String periodId) {
        return withReportWriteSelect(scope, () -> queryReportRecordsForWrite(scope, year, periodId),
            BusinessTableAccess.select("initial_balance"));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Results(value = {
        @Result(column = "year", property = "year"),
        @Result(column = "period_id", property = "periodId", typeHandler = PeriodIdentifierTypeHandler.class),
        @Result(column = "subject_code", property = "subjectCode"),
        @Result(column = "version_code", property = "versionCode"),
        @Result(column = "debit_amount", property = "debitAmount"),
        @Result(column = "credit_amount", property = "creditAmount"),
        @Result(column = "initial_date", property = "initialDate"),
        @Result(column = "remark", property = "remark"),
        @Result(column = "details_is_null", property = "detailsIsNull"),
        @Result(column = "balance_direction", property = "balanceDirection")
    })
    @Select("""
        <script>
        <bind name="balanceAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('initial_balance')"/>
        SELECT year, period_id, subject_code, version_code, debit_amount, credit_amount,
               initial_date, remark, details_is_null, balance_direction
        FROM `${scope.getTable(balanceAccess)}`
        WHERE year=#{year} AND period_id=#{periodId,jdbcType=VARBINARY,typeHandler=com.fms.period.PeriodIdentifierTypeHandler}
        ORDER BY subject_code
        </script>
        """)
    List<InitialBalanceMainRow> queryReportRecords(@Param("scope") ReportReadScope scope,
        @Param("year") int year, @Param("periodId") String periodId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Results(value = {
        @Result(column = "year", property = "year"),
        @Result(column = "period_id", property = "periodId", typeHandler = PeriodIdentifierTypeHandler.class),
        @Result(column = "subject_code", property = "subjectCode"),
        @Result(column = "version_code", property = "versionCode"),
        @Result(column = "debit_amount", property = "debitAmount"),
        @Result(column = "credit_amount", property = "creditAmount"),
        @Result(column = "initial_date", property = "initialDate"),
        @Result(column = "remark", property = "remark"),
        @Result(column = "details_is_null", property = "detailsIsNull"),
        @Result(column = "balance_direction", property = "balanceDirection")
    })
    @Select("""
        <script>
        <bind name="balanceAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('initial_balance')"/>
        SELECT year, period_id, subject_code, version_code, debit_amount, credit_amount,
               initial_date, remark, details_is_null, balance_direction
        FROM `${scope.getTable(balanceAccess)}`
        WHERE year=#{year} AND period_id=#{periodId,jdbcType=VARBINARY,typeHandler=com.fms.period.PeriodIdentifierTypeHandler}
        ORDER BY subject_code
        </script>
        """)
    List<InitialBalanceMainRow> queryReportRecordsForWrite(@Param("scope") ReportWriteScope scope,
        @Param("year") int year, @Param("periodId") String periodId);

    default InitialBalanceMainRow findBusinessRecord(AccountingBusinessReadScope scope, String periodId,
        String subjectCode) {
        scope.beforeSql();
        try {
            AccountingBusinessReadScope sqlScope = AccountingBusinessReadScope.requireForSql(scope);
            return queryBusinessRecord(sqlScope, sqlScope.getYear(), periodId, subjectCode);
        } finally {
            scope.afterSql();
        }
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Results(value = {
        @Result(column = "year", property = "year"),
        @Result(column = "period_id", property = "periodId", typeHandler = PeriodIdentifierTypeHandler.class),
        @Result(column = "subject_code", property = "subjectCode"),
        @Result(column = "version_code", property = "versionCode"),
        @Result(column = "debit_amount", property = "debitAmount"),
        @Result(column = "credit_amount", property = "creditAmount"),
        @Result(column = "initial_date", property = "initialDate"),
        @Result(column = "remark", property = "remark"),
        @Result(column = "details_is_null", property = "detailsIsNull"),
        @Result(column = "balance_direction", property = "balanceDirection")
    })
    @Select("""
        SELECT year, period_id, subject_code, version_code, debit_amount, credit_amount,
               initial_date, remark, details_is_null, balance_direction
        FROM `${scope.initialBalanceTable}`
        WHERE year=#{year} AND period_id=#{periodId,jdbcType=VARBINARY,typeHandler=com.fms.period.PeriodIdentifierTypeHandler}
          AND subject_code=#{subjectCode}
        """)
    InitialBalanceMainRow queryBusinessRecord(@Param("scope") AccountingBusinessReadScope scope,
        @Param("year") int year, @Param("periodId") String periodId, @Param("subjectCode") String subjectCode);

    default List<InitialBalanceDetailRow> findBusinessDetails(AccountingBusinessReadScope scope, String periodId) {
        scope.beforeSql();
        try {
            AccountingBusinessReadScope sqlScope = AccountingBusinessReadScope.requireForSql(scope);
            return queryBusinessDetails(sqlScope, sqlScope.getYear(), periodId);
        } finally {
            scope.afterSql();
        }
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Results(value = {
        @Result(column = "year", property = "year"),
        @Result(column = "period_id", property = "periodId", typeHandler = PeriodIdentifierTypeHandler.class),
        @Result(column = "subject_code", property = "subjectCode"),
        @Result(column = "detail_ordinal", property = "detailOrdinal"),
        @Result(column = "dim_code", property = "dimCode"),
        @Result(column = "value_code", property = "valueCode"),
        @Result(column = "dimension_name", property = "dimensionName"),
        @Result(column = "dimension_value", property = "dimensionValue"),
        @Result(column = "debit_amount", property = "debitAmount"),
        @Result(column = "credit_amount", property = "creditAmount"),
        @Result(column = "remark", property = "remark")
    })
    @Select("""
        SELECT year, period_id, subject_code, detail_ordinal, dim_code, value_code,
               dimension_name, dimension_value, debit_amount, credit_amount, remark
        FROM `${scope.initialBalanceDetailTable}`
        WHERE year=#{year} AND period_id=#{periodId,jdbcType=VARBINARY,typeHandler=com.fms.period.PeriodIdentifierTypeHandler}
        ORDER BY subject_code, detail_ordinal
        """)
    List<InitialBalanceDetailRow> queryBusinessDetails(@Param("scope") AccountingBusinessReadScope scope,
        @Param("year") int year, @Param("periodId") String periodId);

    String COMBINATION_ROWS_SQL = """
        WITH groups_in_period AS (
            SELECT subject_code, combination_key, combination_ordinal, opening_balance, amount_text
            FROM `${scope.initialBalanceComboTable}`
            WHERE year=#{year} AND period_id=#{periodId,jdbcType=VARBINARY,typeHandler=com.fms.period.PeriodIdentifierTypeHandler}
        ), values_in_period AS (
            SELECT subject_code, combination_key, dimension_ordinal, dim_type_id, value_id, dim_name, value_code, value_name
            FROM `${scope.initialBalanceComboValueTable}`
            WHERE year=#{year} AND period_id=#{periodId,jdbcType=VARBINARY,typeHandler=com.fms.period.PeriodIdentifierTypeHandler}
        )
        SELECT g.subject_code, g.combination_key, g.combination_ordinal, g.opening_balance, g.amount_text,
               v.dimension_ordinal, v.dim_type_id, v.value_id, v.dim_name, v.value_code, v.value_name
        FROM groups_in_period g LEFT JOIN values_in_period v
          ON g.subject_code=v.subject_code AND g.combination_key=v.combination_key
        UNION ALL
        SELECT v.subject_code, v.combination_key, NULL, NULL, NULL,
               v.dimension_ordinal, v.dim_type_id, v.value_id, v.dim_name, v.value_code, v.value_name
        FROM values_in_period v LEFT JOIN groups_in_period g
          ON g.subject_code=v.subject_code AND g.combination_key=v.combination_key
        WHERE g.combination_key IS NULL
        ORDER BY subject_code, combination_ordinal, dimension_ordinal
        """;

    default List<InitialBalanceCombination.Row> findCombinations(AccountingBusinessReadScope scope, String periodId) {
        scope.beforeSql();
        try {
            var sqlScope = AccountingBusinessReadScope.requireForSql(scope);
            return queryCombinations(sqlScope, sqlScope.getYear(), periodId);
        } finally {
            scope.afterSql();
        }
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Results(id = "initialBalanceCombinations", value = {
        @Result(column = "subject_code", property = "subjectCode"),
        @Result(column = "combination_key", property = "combinationKey"),
        @Result(column = "combination_ordinal", property = "combinationOrdinal"),
        @Result(column = "opening_balance", property = "amount"),
        @Result(column = "amount_text", property = "amountText"),
        @Result(column = "dimension_ordinal", property = "dimensionOrdinal"),
        @Result(column = "dim_type_id", property = "dimTypeId"),
        @Result(column = "value_id", property = "valueId"),
        @Result(column = "dim_name", property = "dimName"),
        @Result(column = "value_code", property = "valueCode"),
        @Result(column = "value_name", property = "valueName")
    })
    @Select(COMBINATION_ROWS_SQL)
    List<InitialBalanceCombination.Row> queryCombinations(@Param("scope") AccountingBusinessReadScope scope,
        @Param("year") int year, @Param("periodId") String periodId);

    default List<InitialBalanceCombination.Row> findCombinations(ReportReadScope scope, int year, String periodId) {
        return withReportReadSelect(scope, () -> queryReportCombinations(scope, year, periodId),
            BusinessTableAccess.select("initial_balance_combo"), BusinessTableAccess.select("initial_balance_combo_value"));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ResultMap("initialBalanceCombinations")
    @Select(COMBINATION_ROWS_SQL)
    List<InitialBalanceCombination.Row> queryReportCombinations(@Param("scope") ReportReadScope scope,
        @Param("year") int year, @Param("periodId") String periodId);

    default List<InitialBalanceCombination.Row> findCombinations(ReportWriteScope scope, int year, String periodId) {
        return withReportWriteSelect(scope, () -> queryReportWriteCombinations(scope, year, periodId),
            BusinessTableAccess.select("initial_balance_combo"), BusinessTableAccess.select("initial_balance_combo_value"));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ResultMap("initialBalanceCombinations")
    @Select(COMBINATION_ROWS_SQL)
    List<InitialBalanceCombination.Row> queryReportWriteCombinations(@Param("scope") ReportWriteScope scope,
        @Param("year") int year, @Param("periodId") String periodId);

    default List<InitialBalanceCombination.Row> findCombinations(ExternalAccountingBusinessReadScope scope, int year,
        String periodId) {
        if (scope.getYear() != year) throw new IllegalArgumentException("外部期初年度与授权年度不一致");
        return withExternalSelect(scope, () -> queryExternalCombinations(scope, year, periodId));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ResultMap("initialBalanceCombinations")
    @Select(COMBINATION_ROWS_SQL)
    List<InitialBalanceCombination.Row> queryExternalCombinations(@Param("scope") ExternalAccountingBusinessReadScope scope,
        @Param("year") int year, @Param("periodId") String periodId);

    default List<InitialBalanceDetailRow> findReportDetails(ReportReadScope scope, int year, String periodId) {
        return withReportReadSelect(scope, () -> queryReportDetails(scope, year, periodId),
            BusinessTableAccess.select("initial_balance_detail"));
    }

    default List<InitialBalanceDetailRow> findReportDetails(ReportWriteScope scope, int year, String periodId) {
        return withReportWriteSelect(scope, () -> queryReportDetailsForWrite(scope, year, periodId),
            BusinessTableAccess.select("initial_balance_detail"));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Results(value = {
        @Result(column = "year", property = "year"),
        @Result(column = "period_id", property = "periodId", typeHandler = PeriodIdentifierTypeHandler.class),
        @Result(column = "subject_code", property = "subjectCode"),
        @Result(column = "detail_ordinal", property = "detailOrdinal"),
        @Result(column = "dim_code", property = "dimCode"),
        @Result(column = "value_code", property = "valueCode"),
        @Result(column = "dimension_name", property = "dimensionName"),
        @Result(column = "dimension_value", property = "dimensionValue"),
        @Result(column = "debit_amount", property = "debitAmount"),
        @Result(column = "credit_amount", property = "creditAmount"),
        @Result(column = "remark", property = "remark")
    })
    @Select("""
        <script>
        <bind name="detailAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('initial_balance_detail')"/>
        SELECT year, period_id, subject_code, detail_ordinal, dim_code, value_code,
               dimension_name, dimension_value, debit_amount, credit_amount, remark
        FROM `${scope.getTable(detailAccess)}`
        WHERE year=#{year} AND period_id=#{periodId,jdbcType=VARBINARY,typeHandler=com.fms.period.PeriodIdentifierTypeHandler}
        ORDER BY subject_code, detail_ordinal
        </script>
        """)
    List<InitialBalanceDetailRow> queryReportDetails(@Param("scope") ReportReadScope scope,
        @Param("year") int year, @Param("periodId") String periodId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Results(value = {
        @Result(column = "year", property = "year"),
        @Result(column = "period_id", property = "periodId", typeHandler = PeriodIdentifierTypeHandler.class),
        @Result(column = "subject_code", property = "subjectCode"),
        @Result(column = "detail_ordinal", property = "detailOrdinal"),
        @Result(column = "dim_code", property = "dimCode"),
        @Result(column = "value_code", property = "valueCode"),
        @Result(column = "dimension_name", property = "dimensionName"),
        @Result(column = "dimension_value", property = "dimensionValue"),
        @Result(column = "debit_amount", property = "debitAmount"),
        @Result(column = "credit_amount", property = "creditAmount"),
        @Result(column = "remark", property = "remark")
    })
    @Select("""
        <script>
        <bind name="detailAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('initial_balance_detail')"/>
        SELECT year, period_id, subject_code, detail_ordinal, dim_code, value_code,
               dimension_name, dimension_value, debit_amount, credit_amount, remark
        FROM `${scope.getTable(detailAccess)}`
        WHERE year=#{year} AND period_id=#{periodId,jdbcType=VARBINARY,typeHandler=com.fms.period.PeriodIdentifierTypeHandler}
        ORDER BY subject_code, detail_ordinal
        </script>
        """)
    List<InitialBalanceDetailRow> queryReportDetailsForWrite(@Param("scope") ReportWriteScope scope,
        @Param("year") int year, @Param("periodId") String periodId);

    default int saveBusinessRecord(AccountingBusinessWriteScope scope, InitialBalanceRecord record) {
        scope.beforeSql();
        try {
            AccountingBusinessWriteScope sqlScope = AccountingBusinessWriteScope.requireForSql(scope);
            return upsertBusinessRecord(sqlScope, sqlScope.getYear(), record);
        } finally {
            scope.afterSql();
        }
    }

    @Insert("""
        <script>
        INSERT INTO `${scope.initialBalanceTable}`
            (year, period_id, subject_code, version_code, debit_amount, credit_amount,
             initial_date, remark, details_is_null, balance_direction, amount_text)
        VALUES
            (#{year}, #{record.periodId,jdbcType=VARBINARY,typeHandler=com.fms.period.PeriodIdentifierTypeHandler},
             #{record.subjectCode}, #{record.versionCode}, #{record.debitAmount}, #{record.creditAmount},
             #{record.initialDate}, #{record.remark},
             <choose>
                 <when test="record.details == null">1</when>
                 <otherwise>0</otherwise>
             </choose>, #{record.balanceDirection,jdbcType=VARCHAR}, #{record.amountText,jdbcType=LONGVARCHAR})
        ON DUPLICATE KEY UPDATE
            version_code=VALUES(version_code), debit_amount=VALUES(debit_amount),
            credit_amount=VALUES(credit_amount), initial_date=VALUES(initial_date),
            remark=VALUES(remark), details_is_null=VALUES(details_is_null),
            balance_direction=VALUES(balance_direction), amount_text=VALUES(amount_text)
        </script>
        """)
    int upsertBusinessRecord(@Param("scope") AccountingBusinessWriteScope scope, @Param("year") int year,
        @Param("record") InitialBalanceRecord record);

    String COMBINATION_WRITE_KEY = """
        year=#{year} AND period_id=#{periodId,jdbcType=VARBINARY,typeHandler=com.fms.period.PeriodIdentifierTypeHandler}
        <if test="subjectCode != null">AND subject_code=#{subjectCode}</if>
        """;

    default void clearCombinations(AccountingBusinessWriteScope scope, String periodId, String subjectCode,
        List<InitialBalanceCombination> originalCombinations) {
        int expectedValues = originalCombinations.stream().mapToInt(combination -> combination.items().size()).sum();
        int deletedValues = withCombinationWrite(scope,
            () -> deleteCombinationValues(scope, scope.getYear(), periodId, subjectCode));
        if (deletedValues != expectedValues) {
            throw new TenantLifecycleFenceException("期初辅助组合的维度值删除数量不一致");
        }
        int deletedCombinations = withCombinationWrite(scope,
            () -> deleteCombinations(scope, scope.getYear(), periodId, subjectCode));
        if (deletedCombinations != originalCombinations.size()) {
            throw new TenantLifecycleFenceException("期初辅助组合删除数量不一致");
        }
    }

    @Delete("<script>DELETE FROM `${scope.initialBalanceComboValueTable}` WHERE " + COMBINATION_WRITE_KEY + "</script>")
    int deleteCombinationValues(@Param("scope") AccountingBusinessWriteScope scope, @Param("year") int year,
        @Param("periodId") String periodId, @Param("subjectCode") String subjectCode);

    @Delete("<script>DELETE FROM `${scope.initialBalanceComboTable}` WHERE " + COMBINATION_WRITE_KEY + "</script>")
    int deleteCombinations(@Param("scope") AccountingBusinessWriteScope scope, @Param("year") int year,
        @Param("periodId") String periodId, @Param("subjectCode") String subjectCode);

    default void writeCombinations(AccountingBusinessWriteScope scope, String periodId, String subjectCode,
        List<InitialBalanceCombination> combinations) {
        for (int index = 0; index < combinations.size(); index++) {
            var combination = combinations.get(index);
            int ordinal = index + 1;
            if (withCombinationWrite(scope, () -> insertCombination(scope, scope.getYear(),
                periodId, subjectCode, ordinal, combination)) != 1) {
                throw new TenantLifecycleFenceException("期初辅助组合写入未确认");
            }
            for (int dimension = 0; dimension < combination.items().size(); dimension++) {
                var item = combination.items().get(dimension);
                int dimensionOrdinal = dimension + 1;
                if (withCombinationWrite(scope, () -> insertCombinationValue(scope, scope.getYear(), periodId,
                    subjectCode, combination.key(), dimensionOrdinal, Long.parseLong(item.valueId()), item)) != 1) {
                    throw new TenantLifecycleFenceException("期初辅助组合的维度值写入未确认");
                }
            }
        }
    }

    private static int withCombinationWrite(AccountingBusinessWriteScope scope, Supplier<Integer> write) {
        scope.beforeSql();
        try {
            AccountingBusinessWriteScope.requireForSql(scope);
            return write.get();
        } finally {
            scope.afterSql();
        }
    }

    @Insert("""
        INSERT INTO `${scope.initialBalanceComboTable}`
            (year, period_id, subject_code, combination_key, combination_ordinal, opening_balance, amount_text)
        VALUES
            (#{year}, #{periodId,jdbcType=VARBINARY,typeHandler=com.fms.period.PeriodIdentifierTypeHandler},
             #{subjectCode}, #{combination.key}, #{ordinal}, #{combination.amount}, #{combination.amountText})
        """)
    int insertCombination(@Param("scope") AccountingBusinessWriteScope scope, @Param("year") int year,
        @Param("periodId") String periodId, @Param("subjectCode") String subjectCode, @Param("ordinal") int ordinal,
        @Param("combination") InitialBalanceCombination combination);

    @Insert("""
        INSERT INTO `${scope.initialBalanceComboValueTable}`
            (year, period_id, subject_code, combination_key, dimension_ordinal, dim_type_id, value_id, dim_name, value_code, value_name)
        VALUES
            (#{year}, #{periodId,jdbcType=VARBINARY,typeHandler=com.fms.period.PeriodIdentifierTypeHandler},
             #{subjectCode}, #{key}, #{ordinal}, #{item.dimTypeId}, #{valueId}, #{item.dimName}, #{item.valueCode}, #{item.valueName})
        """)
    int insertCombinationValue(@Param("scope") AccountingBusinessWriteScope scope, @Param("year") int year,
        @Param("periodId") String periodId, @Param("subjectCode") String subjectCode, @Param("key") String key,
        @Param("ordinal") int ordinal, @Param("valueId") long valueId, @Param("item") InitialBalanceCombination.Item item);

    default int clearBusinessDetails(AccountingBusinessWriteScope scope, String periodId, String subjectCode) {
        scope.beforeSql();
        try {
            AccountingBusinessWriteScope sqlScope = AccountingBusinessWriteScope.requireForSql(scope);
            return deleteBusinessDetails(sqlScope, sqlScope.getYear(), periodId, subjectCode);
        } finally {
            scope.afterSql();
        }
    }

    @Delete("""
        DELETE FROM `${scope.initialBalanceDetailTable}`
        WHERE year=#{year}
          AND period_id=#{periodId,jdbcType=VARBINARY,typeHandler=com.fms.period.PeriodIdentifierTypeHandler}
          AND subject_code=#{subjectCode}
        """)
    int deleteBusinessDetails(@Param("scope") AccountingBusinessWriteScope scope, @Param("year") int year,
        @Param("periodId") String periodId, @Param("subjectCode") String subjectCode);

    default int deleteBusinessMaster(AccountingBusinessWriteScope scope, String periodId, String subjectCode) {
        scope.beforeSql();
        try {
            AccountingBusinessWriteScope sqlScope = AccountingBusinessWriteScope.requireForSql(scope);
            return deleteBusinessRecord(sqlScope, sqlScope.getYear(), periodId, subjectCode);
        } finally {
            scope.afterSql();
        }
    }

    @Delete("""
        DELETE FROM `${scope.initialBalanceTable}`
        WHERE year=#{year}
          AND period_id=#{periodId,jdbcType=VARBINARY,typeHandler=com.fms.period.PeriodIdentifierTypeHandler}
          AND subject_code=#{subjectCode}
        """)
    int deleteBusinessRecord(@Param("scope") AccountingBusinessWriteScope scope, @Param("year") int year,
        @Param("periodId") String periodId, @Param("subjectCode") String subjectCode);

    default int deleteAllBusinessDetailsByPeriod(AccountingBusinessWriteScope scope, String periodId) {
        scope.beforeSql();
        try {
            AccountingBusinessWriteScope sqlScope = AccountingBusinessWriteScope.requireForSql(scope);
            return deleteBusinessDetailsByPeriod(sqlScope, sqlScope.getYear(), periodId);
        } finally {
            scope.afterSql();
        }
    }

    @Delete("""
        DELETE FROM `${scope.initialBalanceDetailTable}`
        WHERE year=#{year}
          AND period_id=#{periodId,jdbcType=VARBINARY,typeHandler=com.fms.period.PeriodIdentifierTypeHandler}
        """)
    int deleteBusinessDetailsByPeriod(@Param("scope") AccountingBusinessWriteScope scope, @Param("year") int year,
        @Param("periodId") String periodId);

    default int deleteAllBusinessRecordsByPeriod(AccountingBusinessWriteScope scope, String periodId) {
        scope.beforeSql();
        try {
            AccountingBusinessWriteScope sqlScope = AccountingBusinessWriteScope.requireForSql(scope);
            return deleteBusinessRecordsByPeriod(sqlScope, sqlScope.getYear(), periodId);
        } finally {
            scope.afterSql();
        }
    }

    @Delete("""
        DELETE FROM `${scope.initialBalanceTable}`
        WHERE year=#{year}
          AND period_id=#{periodId,jdbcType=VARBINARY,typeHandler=com.fms.period.PeriodIdentifierTypeHandler}
        """)
    int deleteBusinessRecordsByPeriod(@Param("scope") AccountingBusinessWriteScope scope, @Param("year") int year,
        @Param("periodId") String periodId);

    default int addBusinessDetail(AccountingBusinessWriteScope scope, String periodId, String subjectCode,
        int detailOrdinal, InitialBalanceDetailRecord detail) {
        scope.beforeSql();
        try {
            AccountingBusinessWriteScope sqlScope = AccountingBusinessWriteScope.requireForSql(scope);
            return insertBusinessDetail(sqlScope, sqlScope.getYear(), periodId, subjectCode, detailOrdinal, detail);
        } finally {
            scope.afterSql();
        }
    }

    @Insert("""
        INSERT INTO `${scope.initialBalanceDetailTable}`
            (year, period_id, subject_code, detail_ordinal, dim_code, value_code,
             dimension_name, dimension_value, debit_amount, credit_amount, remark)
        VALUES
            (#{year}, #{periodId,jdbcType=VARBINARY,typeHandler=com.fms.period.PeriodIdentifierTypeHandler},
             #{subjectCode}, #{detailOrdinal}, #{detail.dimCode}, #{detail.valueCode},
             #{detail.dimensionName}, #{detail.dimensionValue}, #{detail.debitAmount},
             #{detail.creditAmount}, #{detail.remark})
        """)
    int insertBusinessDetail(@Param("scope") AccountingBusinessWriteScope scope, @Param("year") int year,
        @Param("periodId") String periodId, @Param("subjectCode") String subjectCode,
        @Param("detailOrdinal") int detailOrdinal, @Param("detail") InitialBalanceDetailRecord detail);

    default InitialBalanceYearStateRow findBusinessYearState(AccountingBusinessReadScope scope) {
        scope.beforeSql();
        try {
            AccountingBusinessReadScope sqlScope = AccountingBusinessReadScope.requireForSql(scope);
            return queryBusinessYearState(sqlScope, sqlScope.getYear());
        } finally {
            scope.afterSql();
        }
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Results(value = {
        @Result(column = "year", property = "year"),
        @Result(column = "sealed", property = "sealed"),
        @Result(column = "balanced", property = "balanced")
    })
    @Select("""
        SELECT year, sealed, balanced
        FROM `${scope.initialBalanceYearStateTable}`
        WHERE year=#{year}
        """)
    InitialBalanceYearStateRow queryBusinessYearState(@Param("scope") AccountingBusinessReadScope scope,
        @Param("year") int year);

    default InitialBalanceYearStateRow findReportYearState(ReportReadScope scope, int year) {
        return withReportReadSelect(scope, () -> queryReportYearState(scope, year),
            BusinessTableAccess.select("initial_balance_year_state"));
    }

    default InitialBalanceYearStateRow findReportYearState(ReportWriteScope scope, int year) {
        return withReportWriteSelect(scope, () -> queryReportYearStateForWrite(scope, year),
            BusinessTableAccess.select("initial_balance_year_state"));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Results(value = {
        @Result(column = "year", property = "year"),
        @Result(column = "sealed", property = "sealed"),
        @Result(column = "balanced", property = "balanced")
    })
    @Select("""
        <script>
        <bind name="stateAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('initial_balance_year_state')"/>
        SELECT year, sealed, balanced FROM `${scope.getTable(stateAccess)}` WHERE year=#{year}
        </script>
        """)
    InitialBalanceYearStateRow queryReportYearState(@Param("scope") ReportReadScope scope, @Param("year") int year);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Results(value = {
        @Result(column = "year", property = "year"),
        @Result(column = "sealed", property = "sealed"),
        @Result(column = "balanced", property = "balanced")
    })
    @Select("""
        <script>
        <bind name="stateAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('initial_balance_year_state')"/>
        SELECT year, sealed, balanced FROM `${scope.getTable(stateAccess)}` WHERE year=#{year}
        </script>
        """)
    InitialBalanceYearStateRow queryReportYearStateForWrite(@Param("scope") ReportWriteScope scope,
        @Param("year") int year);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Results(value = {
        @Result(column = "year", property = "year"),
        @Result(column = "period_id", property = "periodId", typeHandler = PeriodIdentifierTypeHandler.class),
        @Result(column = "subject_code", property = "subjectCode"),
        @Result(column = "version_code", property = "versionCode"),
        @Result(column = "debit_amount", property = "debitAmount"),
        @Result(column = "credit_amount", property = "creditAmount"),
        @Result(column = "initial_date", property = "initialDate"),
        @Result(column = "remark", property = "remark"),
        @Result(column = "details_is_null", property = "detailsIsNull"),
        @Result(column = "balance_direction", property = "balanceDirection")
    })
    @Select("""
        SELECT year, period_id, subject_code, version_code, debit_amount, credit_amount,
               initial_date, remark, details_is_null, balance_direction
        FROM `${scope.initialBalanceTable}`
        WHERE year=#{year} AND period_id=#{periodId,jdbcType=VARBINARY,typeHandler=com.fms.period.PeriodIdentifierTypeHandler}
        ORDER BY subject_code
        """)
    List<InitialBalanceMainRow> queryExternalRecords(@Param("scope") ExternalAccountingBusinessReadScope scope,
        @Param("year") int year, @Param("periodId") String periodId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Results(value = {
        @Result(column = "year", property = "year"),
        @Result(column = "period_id", property = "periodId", typeHandler = PeriodIdentifierTypeHandler.class),
        @Result(column = "subject_code", property = "subjectCode"),
        @Result(column = "detail_ordinal", property = "detailOrdinal"),
        @Result(column = "dim_code", property = "dimCode"),
        @Result(column = "value_code", property = "valueCode"),
        @Result(column = "dimension_name", property = "dimensionName"),
        @Result(column = "dimension_value", property = "dimensionValue"),
        @Result(column = "debit_amount", property = "debitAmount"),
        @Result(column = "credit_amount", property = "creditAmount"),
        @Result(column = "remark", property = "remark")
    })
    @Select("""
        SELECT year, period_id, subject_code, detail_ordinal, dim_code, value_code,
               dimension_name, dimension_value, debit_amount, credit_amount, remark
        FROM `${scope.initialBalanceDetailTable}`
        WHERE year=#{year} AND period_id=#{periodId,jdbcType=VARBINARY,typeHandler=com.fms.period.PeriodIdentifierTypeHandler}
        ORDER BY subject_code, detail_ordinal
        """)
    List<InitialBalanceDetailRow> queryExternalDetails(@Param("scope") ExternalAccountingBusinessReadScope scope,
        @Param("year") int year, @Param("periodId") String periodId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Results(value = {
        @Result(column = "year", property = "year"),
        @Result(column = "sealed", property = "sealed"),
        @Result(column = "balanced", property = "balanced")
    })
    @Select("""
        SELECT year, sealed, balanced
        FROM `${scope.initialBalanceYearStateTable}`
        WHERE year=#{year}
        """)
    InitialBalanceYearStateRow queryExternalYearState(@Param("scope") ExternalAccountingBusinessReadScope scope,
        @Param("year") int year);

    default int clearTrial(InitialBalanceTrialScope scope) {
        scope.beforeSql();
        try {
            InitialBalanceTrialScope sqlScope = InitialBalanceTrialScope.requireForSql(scope);
            return clearBusinessTrial(sqlScope, sqlScope.getYear());
        } finally {
            scope.afterSql();
        }
    }

    @Update("""
        UPDATE `${scope.initialBalanceTrialStateTable}`
        SET balanced=NULL
        WHERE year=#{year}
        """)
    int clearBusinessTrial(@Param("scope") InitialBalanceTrialScope scope, @Param("year") int year);

    default int clearTrialForManage(AccountingBusinessWriteScope scope) {
        scope.beforeSql();
        try {
            AccountingBusinessWriteScope sqlScope = AccountingBusinessWriteScope.requireForSql(scope);
            return clearBusinessTrialForManage(sqlScope, sqlScope.getYear());
        } finally {
            scope.afterSql();
        }
    }

    @Update("""
        UPDATE `${scope.initialBalanceYearStateTable}`
        SET balanced=NULL
        WHERE year=#{year}
        """)
    int clearBusinessTrialForManage(@Param("scope") AccountingBusinessWriteScope scope, @Param("year") int year);

    default List<InitialBalanceFirstMigrationRow> lockFirstMigration(
        AccountingBusinessWriteScope scope, int fiscalYear) {
        return withFirstMigrationSql(scope, () -> queryFirstMigrationForUpdate(scope, fiscalYear));
    }

    default List<InitialBalanceFirstMigrationRow> readFirstMigration(AccountingBusinessReadScope scope) {
        scope.beforeSql();
        try {
            return queryFirstMigration(AccountingBusinessReadScope.requireForSql(scope));
        } finally {
            scope.afterSql();
        }
    }

    default int createFirstMigration(AccountingBusinessWriteScope scope,
        int fiscalYear, long id, String basisJson, boolean existingYearRow) {
        return withFirstMigrationSql(scope, () -> existingYearRow
            ? initializeFirstMigrationOnYear(scope, fiscalYear, id, basisJson)
            : insertFirstMigrationYear(scope, fiscalYear, id, basisJson));
    }

    default int advanceFirstMigration(AccountingBusinessWriteScope scope, InitialBalanceFirstMigrationRow current) {
        return withFirstMigrationSql(scope, () -> updateFirstMigrationRevision(scope, current.year(),
            current.migrationId(), current.revision()));
    }

    private static <T> T withFirstMigrationSql(AccountingBusinessWriteScope scope, Supplier<T> operation) {
        scope.requireInitialBalanceDraftWrite();
        scope.beforeSql();
        try {
            AccountingBusinessWriteScope.requireForSql(scope);
            return operation.get();
        } finally {
            scope.afterSql();
        }
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Results(id = "firstMigrationHeader")
    @ConstructorArgs({
        @Arg(column = "year", javaType = int.class),
        @Arg(column = "migrationId", javaType = Long.class),
        @Arg(column = "revision", javaType = Long.class),
        @Arg(column = "state", javaType = String.class),
        @Arg(column = "basisJson", javaType = String.class)
    })
    @Select("""
        SELECT year, first_migration_id AS migrationId, first_migration_revision AS revision,
            first_migration_state AS state, first_migration_basis_json AS basisJson
        FROM `${scope.initialBalanceYearStateTable}`
        WHERE year=#{year} OR first_migration_slot=1
        ORDER BY year FOR UPDATE
        """)
    List<InitialBalanceFirstMigrationRow> queryFirstMigrationForUpdate(
        @Param("scope") AccountingBusinessWriteScope scope, @Param("year") int year);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ResultMap("firstMigrationHeader")
    @Select("""
        SELECT year, first_migration_id AS migrationId, first_migration_revision AS revision,
            first_migration_state AS state, first_migration_basis_json AS basisJson
        FROM `${scope.initialBalanceYearStateTable}`
        WHERE first_migration_slot=1
        LIMIT 2
        """)
    List<InitialBalanceFirstMigrationRow> queryFirstMigration(@Param("scope") AccountingBusinessReadScope scope);

    @Insert("""
        INSERT INTO `${scope.initialBalanceYearStateTable}`
            (year, first_migration_id, first_migration_revision, first_migration_state, first_migration_basis_json)
        VALUES (#{year}, #{id}, 1, 'DRAFT', #{basisJson,jdbcType=LONGVARCHAR})
        """)
    int insertFirstMigrationYear(@Param("scope") AccountingBusinessWriteScope scope,
        @Param("year") int year, @Param("id") long id, @Param("basisJson") String basisJson);

    @Update("""
        UPDATE `${scope.initialBalanceYearStateTable}`
        SET first_migration_id=#{id}, first_migration_revision=1,
            first_migration_state='DRAFT', first_migration_basis_json=#{basisJson,jdbcType=LONGVARCHAR}
        WHERE year=#{year} AND first_migration_id IS NULL AND first_migration_revision IS NULL
            AND first_migration_state IS NULL AND first_migration_basis_json IS NULL
        """)
    int initializeFirstMigrationOnYear(@Param("scope") AccountingBusinessWriteScope scope,
        @Param("year") int year, @Param("id") long id, @Param("basisJson") String basisJson);

    @Update("""
        UPDATE `${scope.initialBalanceYearStateTable}`
        SET first_migration_revision=first_migration_revision+1
        WHERE year=#{year} AND first_migration_id=#{id}
            AND first_migration_revision=#{revision} AND first_migration_state='DRAFT'
        """)
    int updateFirstMigrationRevision(@Param("scope") AccountingBusinessWriteScope scope,
        @Param("year") int year, @Param("id") long id, @Param("revision") long revision);

    default int markTrial(InitialBalanceTrialScope scope, boolean balanced) {
        scope.beforeSql();
        try {
            InitialBalanceTrialScope sqlScope = InitialBalanceTrialScope.requireForSql(scope);
            return markBusinessTrial(sqlScope, sqlScope.getYear(), balanced ? 1 : 0);
        } finally {
            scope.afterSql();
        }
    }

    @Insert("""
        INSERT INTO `${scope.initialBalanceTrialStateTable}` (year, balanced)
        VALUES (#{year}, #{balanced})
        ON DUPLICATE KEY UPDATE balanced=VALUES(balanced)
        """)
    int markBusinessTrial(@Param("scope") InitialBalanceTrialScope scope, @Param("year") int year,
        @Param("balanced") int balanced);

    default int sealYear(AccountingBusinessWriteScope scope) {
        scope.beforeSql();
        try {
            AccountingBusinessWriteScope sqlScope = AccountingBusinessWriteScope.requireForSql(scope);
            return sealBusinessYear(sqlScope, sqlScope.getYear());
        } finally {
            scope.afterSql();
        }
    }

    @Insert("""
        INSERT INTO `${scope.initialBalanceYearStateTable}` (year, sealed)
        VALUES (#{year}, 1)
        ON DUPLICATE KEY UPDATE sealed=VALUES(sealed)
        """)
    int sealBusinessYear(@Param("scope") AccountingBusinessWriteScope scope, @Param("year") int year);

    default int unsealYear(AccountingBusinessWriteScope scope) {
        scope.beforeSql();
        try {
            AccountingBusinessWriteScope sqlScope = AccountingBusinessWriteScope.requireForSql(scope);
            return unsealBusinessYear(sqlScope, sqlScope.getYear());
        } finally {
            scope.afterSql();
        }
    }

    @Insert("""
        INSERT INTO `${scope.initialBalanceYearStateTable}` (year, sealed, balanced)
        VALUES (#{year}, 0, NULL)
        ON DUPLICATE KEY UPDATE sealed=VALUES(sealed), balanced=NULL
        """)
    int unsealBusinessYear(@Param("scope") AccountingBusinessWriteScope scope, @Param("year") int year);
}
