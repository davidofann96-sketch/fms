package com.fms.period;

import com.fms.tenant.TenantTableRouteService;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantTableRouteService.AssetBusinessScope;
import com.fms.tenant.TenantService;
import com.fms.tenant.TenantTableRouteService.AccountingBusinessReadScope;
import com.fms.tenant.TenantTableRouteService.InitialBalanceBookStartScope;
import com.fms.tenant.TenantTableRouteService.BusinessTableAccess;
import com.fms.tenant.TenantTableRouteService.ExternalAccountingBusinessReadScope;
import com.fms.tenant.TenantTableRouteService.ExternalVoucherPeriodReadScope;
import com.fms.tenant.TenantTableRouteService.FundBusinessScope;
import com.fms.tenant.TenantTableRouteService.PeriodBusinessScope;
import com.fms.tenant.TenantTableRouteService.ReportReadScope;
import com.fms.tenant.TenantTableRouteService.ReportWriteScope;
import com.fms.tenant.TenantTableRouteService.TenantArchiveTableReadScope;
import com.fms.tenant.TenantTableRouteService.VoucherBusinessScope;
import com.fms.tenant.TenantTableRouteService.NoticeInternalWriteScope;
import com.fms.tenant.TenantTableRouteService.NoticeSqlOperation;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import lombok.Getter;
import org.apache.ibatis.annotations.DeleteProvider;
import org.apache.ibatis.annotations.InsertProvider;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Result;
import org.apache.ibatis.annotations.ResultMap;
import org.apache.ibatis.annotations.Results;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.SelectProvider;
import org.apache.ibatis.annotations.Update;
import org.apache.ibatis.annotations.UpdateProvider;

/** 企业期间表组固定表映射；物理表名只能由当前可信期间业务作用域取得。 */
@Mapper
public interface AccountingPeriodMapper {
    default List<AccountingPeriodRow> findLedgerPeriodIdentities(
        TenantTableRouteService.LedgerPeriodLookupScope scope, List<String> ids, Integer year, java.time.LocalDate date) {
        if (scope == null || ((ids == null || ids.isEmpty() ? 0 : 1) + (year == null ? 0 : 1) + (date == null ? 0 : 1)) != 1
            || ids != null && (ids.size() > 12 || new java.util.HashSet<>(ids).size() != ids.size())
            || year != null && (year < 1 || year > 9999)) throw new IllegalArgumentException("账簿期间读取条件无效");
        scope.beforeSql();
        boolean claimed = false;
        Throwable failure = null;
        try {
            var sqlScope = TenantTableRouteService.LedgerPeriodLookupScope.requireForSql(scope);
            claimed = true;
            return queryLedgerPeriodIdentities(sqlScope, ids, year, date);
        } catch (RuntimeException | Error thrown) { failure = thrown; throw thrown; }
        finally {
            if (claimed) cleanup(scope::afterSql, failure); else if (failure != null) cleanup(scope::close, failure);
        }
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ResultMap("periodRow")
    @Select("""
        <script>
        SELECT id, year, month, start_date, end_date, status
        FROM `${scope.accountingPeriodTable}`
        WHERE
        <choose>
          <when test="ids != null and !ids.isEmpty()">
            id IN <foreach collection="ids" item="id" open="(" separator="," close=")">#{id,typeHandler=com.fms.period.PeriodIdentifierTypeHandler}</foreach>
          </when>
          <when test="year != null">year=#{year}</when>
          <otherwise>start_date &lt;= #{date} AND end_date &gt;= #{date}</otherwise>
        </choose>
        ORDER BY year,month,id
        </script>
        """)
    List<AccountingPeriodRow> queryLedgerPeriodIdentities(@Param("scope") TenantTableRouteService.LedgerPeriodLookupScope scope,
        @Param("ids") List<String> ids, @Param("year") Integer year, @Param("date") java.time.LocalDate date);

    default boolean findClosingReminderPeriod(NoticeInternalWriteScope scope, int year, int month) {
        return scope.executeSql(NoticeSqlOperation.CLOSING_PERIOD_SELECT,
            () -> findClosingReminderPeriodSql(scope, year, month)) != null;
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checkedScope" value="@com.fms.tenant.TenantTableRouteService$NoticeInternalWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$NoticeSqlOperation@CLOSING_PERIOD_SELECT)"/>
        SELECT 1
        FROM `${checkedScope.accountingPeriodTable}`
        WHERE year=#{year} AND month=#{month} AND BINARY status = BINARY '已结账'
        LIMIT 1
        </script>
        """)
    Integer findClosingReminderPeriodSql(@Param("scope") NoticeInternalWriteScope scope,
        @Param("year") int year, @Param("month") int month);

    default List<String> lockClosingReminderStatuses(NoticeInternalWriteScope scope) {
        return scope.executeSql(NoticeSqlOperation.CLOSING_PERIOD_SELECT, () -> lockClosingReminderStatusesSql(scope));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checkedScope" value="@com.fms.tenant.TenantTableRouteService$NoticeInternalWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$NoticeSqlOperation@CLOSING_PERIOD_SELECT)"/>
        <bind name="period" value="checkedScope.closingReminderPeriod"/>
        SELECT status FROM `${checkedScope.accountingPeriodTable}`
        WHERE year=#{period.year} AND month=#{period.monthValue}
        LIMIT 2 FOR SHARE
        </script>
        """)
    List<String> lockClosingReminderStatusesSql(@Param("scope") NoticeInternalWriteScope scope);

    default boolean hasFinancialFacts(TenantArchiveTableReadScope scope) {
        return withArchiveSelect(scope, "accounting_period", () -> queryHasFinancialFacts(scope) != null);
    }

    private static <T> T withArchiveSelect(TenantArchiveTableReadScope scope, String logicalName,
        Supplier<T> query) {
        if (scope == null) throw new IllegalArgumentException("企业归档期间读取作用域无效");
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

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        SELECT 1 FROM `${scope.getTable('accounting_period')}`
        WHERE status IN ('已结转', '已关账', '已结账')
            OR carried_rule_count &gt; 0 OR draft_voucher_count &gt; 0
        LIMIT 1
        </script>
        """)
    Integer queryHasFinancialFacts(@Param("scope") TenantArchiveTableReadScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Results(id = "periodRow", value = {
        @Result(column = "id", property = "id", typeHandler = PeriodIdentifierTypeHandler.class)
    })
    @Select("""
        SELECT id, year, month, period_name, start_date, end_date, status,
               carried_rule_count, enabled_rule_count, draft_voucher_count
        FROM `${route.accountingPeriodTable}` WHERE year=#{year} ORDER BY month
        """)
    List<AccountingPeriodRow> findByYear(@Param("route") TenantTableRouteService.Route route, @Param("year") int year);

    default String findInitialBalanceBookStart(AccountingBusinessReadScope scope) {
        scope.beforeSql();
        var sqlScope = AccountingBusinessReadScope.requireForSql(scope);
        try {
            return queryInitialBalanceBookStart(sqlScope);
        } finally {
            scope.afterSql();
        }
    }

    String INITIAL_BALANCE_BOOK_START_SQL = """
        SELECT JSON_OBJECT(
            'accountingStandard', accounting_standard,
            'bookStartFiscalYear', JSON_EXTRACT(config_json, '$.book_start_fiscal_year'),
            'bookStartPeriod', JSON_EXTRACT(config_json, '$.book_start_period'),
            'migrationMode', JSON_EXTRACT(config_json, '$.migration_mode'))
        FROM `${scope.initialBalanceConfigurationTable}` WHERE id = 1
        """;

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select(INITIAL_BALANCE_BOOK_START_SQL)
    String queryInitialBalanceBookStart(@Param("scope") AccountingBusinessReadScope scope);

    default String findInitialBalanceBookStart(InitialBalanceBookStartScope scope) {
        scope.beforeSql();
        try {
            return queryFirstMigrationBookStart(InitialBalanceBookStartScope.requireForSql(scope));
        } finally {
            scope.afterSql();
        }
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select(INITIAL_BALANCE_BOOK_START_SQL)
    String queryFirstMigrationBookStart(@Param("scope") InitialBalanceBookStartScope scope);

    default AccountingPeriodRow findBusinessPeriodByMonth(AccountingBusinessReadScope scope, int month) {
        scope.beforeSql();
        AccountingBusinessReadScope sqlScope = AccountingBusinessReadScope.requireForSql(scope);
        try {
            return queryBusinessPeriodByMonth(sqlScope, sqlScope.getYear(), month);
        } finally {
            scope.afterSql();
        }
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ResultMap("periodRow")
    @Select("""
        SELECT id, year, month, period_name, start_date, end_date, status,
               carried_rule_count, enabled_rule_count, draft_voucher_count
        FROM `${scope.accountingPeriodTable}` WHERE year=#{year} AND month=#{month}
        """)
    AccountingPeriodRow queryBusinessPeriodByMonth(@Param("scope") AccountingBusinessReadScope scope,
        @Param("year") int year, @Param("month") int month);

    default List<AccountingPeriodRow> findLedgerPeriods(AccountingBusinessReadScope scope) {
        scope.beforeSql();
        AccountingBusinessReadScope sqlScope = AccountingBusinessReadScope.requireForSql(scope);
        try {
            return queryLedgerPeriods(sqlScope, sqlScope.getYear());
        } finally {
            scope.afterSql();
        }
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ResultMap("periodRow")
    @Select("""
        SELECT id, year, month, start_date, end_date, status
        FROM `${scope.accountingPeriodTable}` WHERE year=#{year} ORDER BY month,id
        """)
    List<AccountingPeriodRow> queryLedgerPeriods(@Param("scope") AccountingBusinessReadScope scope,
        @Param("year") int year);

    default AccountingPeriodRow findBusinessEnabledPeriod(AccountingBusinessReadScope scope) {
        scope.beforeSql();
        AccountingBusinessReadScope sqlScope = AccountingBusinessReadScope.requireForSql(scope);
        try {
            return queryBusinessEnabledPeriod(sqlScope, sqlScope.getYear());
        } finally {
            scope.afterSql();
        }
    }

    default AccountingPeriodRow findReportPeriodByMonth(ReportReadScope scope, int year, int month) {
        return withReportReadSelect(scope, () -> queryReportPeriodByMonth(scope, year, month),
            BusinessTableAccess.select("accounting_period"));
    }

    default AccountingPeriodRow findReportEnabledPeriod(ReportReadScope scope, int year) {
        return withReportReadSelect(scope, () -> queryReportEnabledPeriod(scope, year),
            BusinessTableAccess.select("accounting_period_enabled"),
            BusinessTableAccess.select("accounting_period"));
    }

    default AccountingPeriodRow findReportEnabledPeriod(ReportWriteScope scope, int year) {
        return withReportWriteSelect(scope, () -> queryReportEnabledPeriodForWrite(scope, year),
            BusinessTableAccess.select("accounting_period_enabled"),
            BusinessTableAccess.select("accounting_period"));
    }

    private static <T> T withReportReadSelect(ReportReadScope scope, Supplier<T> query,
        BusinessTableAccess... access) {
        if (scope == null) throw new IllegalArgumentException("报表会计期间读取作用域无效");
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
        if (scope == null) throw new IllegalArgumentException("报表写入事务内会计期间读取作用域无效");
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

    default AccountingPeriodRow findExternalEnabledPeriod(ExternalAccountingBusinessReadScope scope, int year) {
        if (scope == null || scope.getYear() != year) throw new IllegalArgumentException("外部会计期间年度与授权年度不一致");
        scope.beforeSql();
        boolean claimed = false;
        Throwable failure = null;
        try {
            ExternalAccountingBusinessReadScope sqlScope = ExternalAccountingBusinessReadScope.requireForSql(scope);
            claimed = true;
            return queryExternalEnabledPeriod(sqlScope, year);
        } catch (RuntimeException | Error thrown) {
            failure = thrown;
            throw thrown;
        } finally {
            if (claimed) cleanup(scope::afterSql, failure);
            else if (failure != null) cleanup(scope::close, failure);
        }
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ResultMap("periodRow")
    @Select("""
        SELECT enabled_period.period_id AS id, period.year, period.month, period.period_name,
               period.start_date, period.end_date, period.status, period.carried_rule_count,
               period.enabled_rule_count, period.draft_voucher_count
        FROM `${scope.accountingPeriodEnabledTable}` enabled_period
        JOIN `${scope.accountingPeriodTable}` period
          ON period.id = enabled_period.period_id AND period.year = enabled_period.year
        WHERE enabled_period.year = #{year}
        """)
    AccountingPeriodRow queryBusinessEnabledPeriod(@Param("scope") AccountingBusinessReadScope scope,
        @Param("year") int year);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ResultMap("periodRow")
    @Select("""
        <script>
        <bind name="enabledAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_period_enabled')"/>
        <bind name="periodAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_period')"/>
        SELECT enabled_period.period_id AS id, period.year, period.month, period.period_name,
               period.start_date, period.end_date, period.status, period.carried_rule_count,
               period.enabled_rule_count, period.draft_voucher_count
        FROM `${scope.getTable(enabledAccess)}` enabled_period
        JOIN `${scope.getTable(periodAccess)}` period
          ON period.id=enabled_period.period_id AND period.year=enabled_period.year
        WHERE enabled_period.year=#{year}
        </script>
        """)
    AccountingPeriodRow queryReportEnabledPeriod(@Param("scope") ReportReadScope scope, @Param("year") int year);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ResultMap("periodRow")
    @Select("""
        <script>
        <bind name="periodAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_period')"/>
        SELECT id, year, month, period_name, start_date, end_date, status,
               carried_rule_count, enabled_rule_count, draft_voucher_count
        FROM `${scope.getTable(periodAccess)}`
        WHERE year=#{year} AND month=#{month}
        </script>
        """)
    AccountingPeriodRow queryReportPeriodByMonth(@Param("scope") ReportReadScope scope,
        @Param("year") int year, @Param("month") int month);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ResultMap("periodRow")
    @Select("""
        <script>
        <bind name="enabledAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_period_enabled')"/>
        <bind name="periodAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_period')"/>
        SELECT enabled_period.period_id AS id, period.year, period.month, period.period_name,
               period.start_date, period.end_date, period.status, period.carried_rule_count,
               period.enabled_rule_count, period.draft_voucher_count
        FROM `${scope.getTable(enabledAccess)}` enabled_period
        JOIN `${scope.getTable(periodAccess)}` period
          ON period.id=enabled_period.period_id AND period.year=enabled_period.year
        WHERE enabled_period.year=#{year}
        </script>
        """)
    AccountingPeriodRow queryReportEnabledPeriodForWrite(@Param("scope") ReportWriteScope scope,
        @Param("year") int year);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ResultMap("periodRow")
    @Select("""
        SELECT enabled_period.period_id AS id, period.year, period.month, period.period_name,
               period.start_date, period.end_date, period.status, period.carried_rule_count,
               period.enabled_rule_count, period.draft_voucher_count
        FROM `${scope.accountingPeriodEnabledTable}` enabled_period
        JOIN `${scope.accountingPeriodTable}` period
          ON period.id = enabled_period.period_id AND period.year = enabled_period.year
        WHERE enabled_period.year = #{year}
        """)
    AccountingPeriodRow queryExternalEnabledPeriod(@Param("scope") ExternalAccountingBusinessReadScope scope,
        @Param("year") int year);

    default AccountingPeriodRow findAssetBusinessMutationPeriod(AssetBusinessScope scope, int year, int month) {
        if (scope == null) throw new IllegalArgumentException("资产期间固定读取作用域无效");
        scope.beforeSql();
        boolean claimed = false;
        Throwable failure = null;
        try {
            AssetBusinessScope.requireForSql(scope, BusinessTableAccess.select("accounting_period"),
                BusinessTableAccess.select("accounting_period_enabled"));
            claimed = true;
            return queryAssetBusinessMutationPeriod(scope, year, month);
        } catch (RuntimeException | Error thrown) {
            failure = thrown;
            throw thrown;
        } finally {
            if (claimed) cleanup(scope::afterSql, failure);
            else if (failure != null) cleanup(scope::close, failure);
        }
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ResultMap("periodRow")
    @Select("""
        <script>
        <bind name="periodAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_period')"/>
        <bind name="enabledAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_period_enabled')"/>
        SELECT period.id, period.year, period.month, period.period_name, period.start_date, period.end_date,
               CASE
                 WHEN enabled_period.period_id IS NULL OR enabled_target.id IS NULL
                   OR enabled_target.month IS NULL OR enabled_target.month &lt; 1 OR enabled_target.month &gt; 12 THEN NULL
                 WHEN period.month &lt; enabled_target.month THEN '停用'
                 ELSE period.status
               END AS status,
               period.carried_rule_count, period.enabled_rule_count, period.draft_voucher_count
        FROM `${scope.getTable(periodAccess)}` period
        LEFT JOIN `${scope.getTable(enabledAccess)}` enabled_period ON enabled_period.year = period.year
        LEFT JOIN `${scope.getTable(periodAccess)}` enabled_target
          ON enabled_target.id = enabled_period.period_id AND enabled_target.year = enabled_period.year
        WHERE period.year = #{year} AND period.month = #{month}
        </script>
        """)
    AccountingPeriodRow queryAssetBusinessMutationPeriod(@Param("scope") AssetBusinessScope scope,
        @Param("year") int year, @Param("month") int month);

    default List<AccountingPeriodRow> findAssetBusinessPeriods(AssetBusinessScope scope, int year) {
        if (scope == null) throw new IllegalArgumentException("资产期间固定读取作用域无效");
        scope.beforeSql();
        boolean claimed = false;
        Throwable failure = null;
        try {
            AssetBusinessScope sqlScope = AssetBusinessScope.requireForSql(scope,
                BusinessTableAccess.select("accounting_period"));
            claimed = true;
            return queryAssetBusinessPeriods(sqlScope, year);
        } catch (RuntimeException | Error thrown) {
            failure = thrown;
            throw thrown;
        } finally {
            if (claimed) cleanup(scope::afterSql, failure);
            else if (failure != null) cleanup(scope::close, failure);
        }
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ResultMap("periodRow")
    @Select("""
        <script>
        <bind name="periodAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_period')"/>
        SELECT id, year, month, period_name, start_date, end_date, status,
               carried_rule_count, enabled_rule_count, draft_voucher_count
        FROM `${scope.getTable(periodAccess)}`
        WHERE year = #{year}
        ORDER BY month
        </script>
        """)
    List<AccountingPeriodRow> queryAssetBusinessPeriods(@Param("scope") AssetBusinessScope scope,
        @Param("year") int year);

    default AccountingPeriodRow findFundBusinessMutationPeriod(FundBusinessScope scope, int year, int month) {
        scope.beforeSql();
        try {
            FundBusinessScope sqlScope = FundBusinessScope.requireForSql(scope,
                BusinessTableAccess.select("accounting_period"),
                BusinessTableAccess.select("accounting_period_enabled"));
            return queryFundBusinessMutationPeriod(sqlScope, year, month);
        } finally {
            scope.afterSql();
        }
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ResultMap("periodRow")
    @Select("""
        <script>
        <bind name="periodAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_period')"/>
        <bind name="enabledAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_period_enabled')"/>
        SELECT period.id, period.year, period.month, period.period_name, period.start_date, period.end_date,
               CASE
                 WHEN enabled_period.period_id IS NULL OR enabled_target.id IS NULL
                   OR enabled_target.month IS NULL OR enabled_target.month &lt; 1 OR enabled_target.month &gt; 12 THEN NULL
                 WHEN period.month &lt; enabled_target.month THEN '停用'
                 ELSE period.status
               END AS status,
               period.carried_rule_count, period.enabled_rule_count, period.draft_voucher_count
        FROM `${scope.getTable(periodAccess)}` period
        LEFT JOIN `${scope.getTable(enabledAccess)}` enabled_period ON enabled_period.year = period.year
        LEFT JOIN `${scope.getTable(periodAccess)}` enabled_target
          ON enabled_target.id = enabled_period.period_id AND enabled_target.year = enabled_period.year
        WHERE period.year = #{year} AND period.month = #{month}
        </script>
        """)
    AccountingPeriodRow queryFundBusinessMutationPeriod(@Param("scope") FundBusinessScope scope,
        @Param("year") int year, @Param("month") int month);

    default AccountingPeriodRow findVoucherBusinessMutationPeriod(VoucherBusinessScope scope, int year, int month) {
        if (scope == null) throw new IllegalArgumentException("凭证期间固定读取作用域无效");
        scope.beforeSql();
        boolean claimed = false;
        Throwable failure = null;
        try {
            VoucherBusinessScope.requireForSql(scope, BusinessTableAccess.select("accounting_period"),
                BusinessTableAccess.select("accounting_period_enabled"));
            claimed = true;
            return queryVoucherBusinessMutationPeriod(scope, year, month);
        } catch (RuntimeException | Error thrown) {
            failure = thrown;
            throw thrown;
        } finally {
            if (claimed) cleanup(scope::afterSql, failure);
            else if (failure != null) cleanup(scope::close, failure);
        }
    }

    default AccountingPeriodRow findCrossVoucherReviewPeriod(
            TenantTableRouteService.CrossTenantVoucherWriteScope scope) {
        if(scope==null)throw new TenantLifecycleFenceException("跨企复核期间来源不可核");
        scope.requireCurrent();scope.beforeSql();boolean claimed=false;Throwable failure=null;
        try {
            TenantTableRouteService.CrossTenantVoucherWriteScope.requireForSql(scope,
                BusinessTableAccess.select("accounting_period"),BusinessTableAccess.select("accounting_period_enabled"));
            claimed=true;return queryCrossVoucherReviewPeriod(scope,scope.getYear(),scope.getMonth());
        } catch(RuntimeException | Error thrown){failure=thrown;throw thrown;}
        finally {if(claimed)cleanup(scope::afterSql,failure);else if(failure!=null)cleanup(scope::close,failure);}
    }

    @Options(useCache=false,flushCache=Options.FlushCachePolicy.TRUE)
    @ResultMap("periodRow")
    @Select("""
        <script>
        <bind name="periodAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_period')"/>
        <bind name="enabledAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_period_enabled')"/>
        SELECT period.id,period.year,period.month,period.period_name,period.start_date,period.end_date,
               CASE WHEN enabled_period.period_id IS NULL OR enabled_target.id IS NULL
                    OR enabled_target.month IS NULL OR enabled_target.month &lt; 1 OR enabled_target.month &gt; 12 THEN NULL
                    WHEN period.month &lt; enabled_target.month THEN '停用' ELSE period.status END AS status,
               period.carried_rule_count,period.enabled_rule_count,period.draft_voucher_count
        FROM `${scope.getTable(periodAccess)}` period
        LEFT JOIN `${scope.getTable(enabledAccess)}` enabled_period ON enabled_period.year=period.year
        LEFT JOIN `${scope.getTable(periodAccess)}` enabled_target
          ON enabled_target.id=enabled_period.period_id AND enabled_target.year=enabled_period.year
        WHERE period.year=#{year} AND period.month=#{month}
        </script>
        """)
    AccountingPeriodRow queryCrossVoucherReviewPeriod(@Param("scope") TenantTableRouteService.CrossTenantVoucherWriteScope scope,
        @Param("year") int year,@Param("month") int month);
    default AccountingPeriodRow findExternalVoucherMutationPeriod(
        ExternalVoucherPeriodReadScope scope, int year, int month) {
        if (scope == null) throw new IllegalArgumentException("外部凭证期间固定读取作用域无效");
        if (scope.getYear() != year) throw new TenantLifecycleFenceException(
            "外部凭证期间年度与固定读取作用域不一致");
        scope.beforeSql();
        boolean claimed = false;
        Throwable failure = null;
        try {
            ExternalVoucherPeriodReadScope.requireForSql(scope, BusinessTableAccess.select("accounting_period"),
                BusinessTableAccess.select("accounting_period_enabled"));
            claimed = true;
            return queryExternalVoucherMutationPeriod(scope, year, month);
        } catch (RuntimeException | Error thrown) {
            failure = thrown;
            throw thrown;
        } finally {
            if (claimed) cleanup(scope::afterSql, failure);
            else if (failure != null) cleanup(scope::close, failure);
        }
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ResultMap("periodRow")
    @Select("""
        <script>
        <bind name="periodAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_period')"/>
        <bind name="enabledAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_period_enabled')"/>
        SELECT period.id, period.year, period.month, period.period_name, period.start_date, period.end_date,
               CASE
                 WHEN enabled_period.period_id IS NULL OR enabled_target.id IS NULL
                   OR enabled_target.month IS NULL OR enabled_target.month &lt; 1 OR enabled_target.month &gt; 12 THEN NULL
                 WHEN period.month &lt; enabled_target.month THEN '停用'
                 ELSE period.status
               END AS status,
               period.carried_rule_count, period.enabled_rule_count, period.draft_voucher_count
        FROM `${scope.getTable(periodAccess)}` period
        LEFT JOIN `${scope.getTable(enabledAccess)}` enabled_period ON enabled_period.year = period.year
        LEFT JOIN `${scope.getTable(periodAccess)}` enabled_target
          ON enabled_target.id = enabled_period.period_id AND enabled_target.year = enabled_period.year
        WHERE period.year = #{year} AND period.month = #{month}
        </script>
        """)
    AccountingPeriodRow queryExternalVoucherMutationPeriod(@Param("scope") ExternalVoucherPeriodReadScope scope,
        @Param("year") int year, @Param("month") int month);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ResultMap("periodRow")
    @Select("""
        <script>
        <bind name="periodAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_period')"/>
        <bind name="enabledAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_period_enabled')"/>
        SELECT period.id, period.year, period.month, period.period_name, period.start_date, period.end_date,
               CASE
                 WHEN enabled_period.period_id IS NULL OR enabled_target.id IS NULL
                   OR enabled_target.month IS NULL OR enabled_target.month &lt; 1 OR enabled_target.month &gt; 12 THEN NULL
                 WHEN period.month &lt; enabled_target.month THEN '停用'
                 ELSE period.status
               END AS status,
               period.carried_rule_count, period.enabled_rule_count, period.draft_voucher_count
        FROM `${scope.getTable(periodAccess)}` period
        LEFT JOIN `${scope.getTable(enabledAccess)}` enabled_period ON enabled_period.year = period.year
        LEFT JOIN `${scope.getTable(periodAccess)}` enabled_target
          ON enabled_target.id = enabled_period.period_id AND enabled_target.year = enabled_period.year
        WHERE period.year = #{year} AND period.month = #{month}
        </script>
        """)
    AccountingPeriodRow queryVoucherBusinessMutationPeriod(@Param("scope") VoucherBusinessScope scope,
        @Param("year") int year, @Param("month") int month);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ResultMap("periodRow")
    @Select("""
        SELECT id, year, month, period_name, start_date, end_date, status,
               carried_rule_count, enabled_rule_count, draft_voucher_count
        FROM `${route.accountingPeriodTable}` WHERE id=#{id,jdbcType=VARBINARY,typeHandler=com.fms.period.PeriodIdentifierTypeHandler}
        """)
    AccountingPeriodRow findById(@Param("route") TenantTableRouteService.Route route, @Param("id") String id);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Results(value = {
        @Result(column = "rule_code", property = "ruleCode", typeHandler = PeriodIdentifierTypeHandler.class),
        @Result(column = "target_subject_code", property = "targetSubjectCode", typeHandler = PeriodIdentifierTypeHandler.class)
    })
    @Select("""
        SELECT rule_code, rule_name, source_scope, target_subject_code, direction,
               frequency, carry_forward_voucher_mode, enabled, system_preset
        FROM `${route.accountingPeriodRuleTable}` ORDER BY rule_code
        """)
    List<CarryForwardRuleRow> findRules(@Param("route") TenantTableRouteService.Route route);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Results(value = {
        @Result(column = "period_id", property = "periodId", typeHandler = PeriodIdentifierTypeHandler.class)
    })
    @Select("""
        SELECT year, period_id FROM `${route.accountingPeriodEnabledTable}` WHERE year=#{year}
        """)
    EnabledAccountingPeriodRow findEnabledPeriod(@Param("route") TenantTableRouteService.Route route, @Param("year") int year);

    default int insertProvisioningPeriods(TenantService.ProvisioningContext context, List<AccountingPeriodRow> periods) {
        requireProvisioningContext(context);
        try {
            return insertProvisioningPeriodsSql(context, periods);
        } finally {
            requireProvisioningContext(context);
        }
    }

    @InsertProvider(type = AccountingPeriodProvisioningSqlProvider.class, method = "insertPeriods")
    int insertProvisioningPeriodsSql(@Param("context") TenantService.ProvisioningContext context,
        @Param("periods") List<AccountingPeriodRow> periods);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ResultMap("periodRow")
    @SelectProvider(type = AccountingPeriodProvisioningSqlProvider.class, method = "findPeriodByMonth")
    AccountingPeriodRow findProvisioningPeriodByMonth(@Param("context") TenantService.ProvisioningContext context,
        @Param("year") int year, @Param("month") int month);

    default int insertProvisioningRules(TenantService.ProvisioningContext context, List<CarryForwardRuleRow> rules) {
        requireProvisioningContext(context);
        try {
            return insertProvisioningRulesSql(context, rules);
        } finally {
            requireProvisioningContext(context);
        }
    }

    @InsertProvider(type = AccountingPeriodProvisioningSqlProvider.class, method = "insertRules")
    int insertProvisioningRulesSql(@Param("context") TenantService.ProvisioningContext context,
        @Param("rules") List<CarryForwardRuleRow> rules);

    default List<CarryForwardRuleRow> findProvisioningRules(TenantService.ProvisioningContext context) {
        requireProvisioningContext(context);
        try {
            return queryProvisioningRules(context);
        } finally {
            requireProvisioningContext(context);
        }
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Results(id = "provisioningRuleRow", value = {
        @Result(column = "rule_code", property = "ruleCode", typeHandler = PeriodIdentifierTypeHandler.class),
        @Result(column = "target_subject_code", property = "targetSubjectCode", typeHandler = PeriodIdentifierTypeHandler.class)
    })
    @SelectProvider(type = AccountingPeriodProvisioningSqlProvider.class, method = "findRules")
    List<CarryForwardRuleRow> queryProvisioningRules(@Param("context") TenantService.ProvisioningContext context);

    default List<AccountingPeriodRow> findPeriodRowsByYear(PeriodBusinessScope scope, int year) {
        BusinessTableAccess access = BusinessTableAccess.select("accounting_period");
        return withPeriodSql(scope, access,
            () -> queryPeriodRowsByYear(scope, year));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ResultMap("periodRow")
    @SelectProvider(type = PeriodSqlProvider.class, method = "periodRowsByYear")
    List<AccountingPeriodRow> queryPeriodRowsByYear(@Param("scope") PeriodBusinessScope scope, @Param("year") int year);

    default List<AccountingPeriodRow> findAllPeriodRows(PeriodBusinessScope scope) {
        BusinessTableAccess access = BusinessTableAccess.select("accounting_period");
        return withPeriodSql(scope, access,
            () -> queryAllPeriodRows(scope));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ResultMap("periodRow")
    @SelectProvider(type = PeriodSqlProvider.class, method = "allPeriodRows")
    List<AccountingPeriodRow> queryAllPeriodRows(@Param("scope") PeriodBusinessScope scope);

    default AccountingPeriodRow findPeriodRow(PeriodBusinessScope scope, String id) {
        BusinessTableAccess access = BusinessTableAccess.select("accounting_period");
        return withPeriodSql(scope, access,
            () -> queryPeriodRow(scope, id));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ResultMap("periodRow")
    @SelectProvider(type = PeriodSqlProvider.class, method = "periodRow")
    AccountingPeriodRow queryPeriodRow(@Param("scope") PeriodBusinessScope scope, @Param("id") String id);

    default int insertPeriodRow(PeriodBusinessScope scope, AccountingPeriodRow row) {
        BusinessTableAccess access = BusinessTableAccess.insert("accounting_period");
        return withPeriodSql(scope, access,
            () -> insertPeriodRowSql(scope, row));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @InsertProvider(type = PeriodSqlProvider.class, method = "insertPeriodRow")
    int insertPeriodRowSql(@Param("scope") PeriodBusinessScope scope, @Param("row") AccountingPeriodRow row);

    default Long lockPeriodVersion(PeriodBusinessScope scope, String id) {
        return withPeriodSql(scope, BusinessTableAccess.select("accounting_period"),
            () -> queryPeriodVersionForUpdate(scope, id));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @SelectProvider(type = PeriodSqlProvider.class, method = "periodVersionForUpdate")
    Long queryPeriodVersionForUpdate(@Param("scope") PeriodBusinessScope scope, @Param("id") String id);

    default int updatePeriodRow(PeriodBusinessScope scope, AccountingPeriodRow row, long expectedVersion) {
        BusinessTableAccess access = BusinessTableAccess.update("accounting_period");
        return withPeriodSql(scope, access,
            () -> updatePeriodRowSql(scope, row, expectedVersion));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @UpdateProvider(type = PeriodSqlProvider.class, method = "updatePeriodRow")
    int updatePeriodRowSql(@Param("scope") PeriodBusinessScope scope, @Param("row") AccountingPeriodRow row,
        @Param("expectedVersion") long expectedVersion);

    default int deletePeriodRow(PeriodBusinessScope scope, String id) {
        BusinessTableAccess access = BusinessTableAccess.delete("accounting_period");
        return withPeriodSql(scope, access,
            () -> deletePeriodRowSql(scope, id));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @DeleteProvider(type = PeriodSqlProvider.class, method = "deletePeriodRow")
    int deletePeriodRowSql(@Param("scope") PeriodBusinessScope scope, @Param("id") String id);

    default boolean hasRecordedPeriodReferences(PeriodBusinessScope scope, String id, int year, int month) {
        return withPeriodSql(scope, () -> queryRecordedPeriodReferences(scope, id, year, month),
            PeriodSqlProvider.PERIOD_REFERENCE_TABLES.stream().map(BusinessTableAccess::select)
                .toArray(BusinessTableAccess[]::new));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @SelectProvider(type = PeriodSqlProvider.class, method = "recordedPeriodReferences")
    boolean queryRecordedPeriodReferences(@Param("scope") PeriodBusinessScope scope, @Param("id") String id,
        @Param("year") int year, @Param("month") int month);

    default List<String> findPeriodPresetAccountingStandards(PeriodBusinessScope scope) {
        return withPeriodSql(scope, BusinessTableAccess.select("tenant_config"),
            () -> queryPeriodPresetAccountingStandards(scope));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @SelectProvider(type = PeriodSqlProvider.class, method = "presetAccountingStandards")
    List<String> queryPeriodPresetAccountingStandards(@Param("scope") PeriodBusinessScope scope);

    record PresetAdoptionSettings(String accountingStandard, String carryForwardMethod) {}

    default List<PresetAdoptionSettings> findPresetAdoptionSettings(PeriodBusinessScope scope) {
        scope.requireCarryForwardAdoption();
        return withPeriodSql(scope, BusinessTableAccess.select("tenant_config"),
            () -> queryPresetAdoptionSettings(scope));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @SelectProvider(type = PeriodSqlProvider.class, method = "presetAdoptionSettings")
    List<PresetAdoptionSettings> queryPresetAdoptionSettings(@Param("scope") PeriodBusinessScope scope);

    default int advancePeriodObligationRevision(PeriodBusinessScope scope) {
        return withPeriodSql(scope, BusinessTableAccess.update("tenant_config"),
            () -> updatePeriodObligationRevision(scope));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @UpdateProvider(type = PeriodSqlProvider.class, method = "advancePeriodObligationRevision")
    int updatePeriodObligationRevision(@Param("scope") PeriodBusinessScope scope);

    default EnabledAccountingPeriodRow findPeriodEnabledRow(PeriodBusinessScope scope, int year) {
        BusinessTableAccess access = BusinessTableAccess.select("accounting_period_enabled");
        return withPeriodSql(scope, access,
            () -> queryPeriodEnabledRow(scope, year));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Results(id = "periodBusinessEnabledRow", value = {
        @Result(column = "period_id", property = "periodId", typeHandler = PeriodIdentifierTypeHandler.class)
    })
    @SelectProvider(type = PeriodSqlProvider.class, method = "periodEnabledRow")
    EnabledAccountingPeriodRow queryPeriodEnabledRow(@Param("scope") PeriodBusinessScope scope, @Param("year") int year);

    default boolean hasRegisteredEnabledPeriodOnOrBefore(PeriodBusinessScope scope, int year, int month) {
        return withPeriodSql(scope, () -> queryRegisteredEnabledPeriodOnOrBefore(scope, year, month),
            BusinessTableAccess.select("accounting_period_enabled"), BusinessTableAccess.select("accounting_period"));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @SelectProvider(type = PeriodSqlProvider.class, method = "registeredEnabledPeriodOnOrBefore")
    boolean queryRegisteredEnabledPeriodOnOrBefore(@Param("scope") PeriodBusinessScope scope,
        @Param("year") int year, @Param("month") int month);

    default int insertPeriodEnabledRow(PeriodBusinessScope scope, EnabledAccountingPeriodRow row) {
        BusinessTableAccess access = BusinessTableAccess.insert("accounting_period_enabled");
        return withPeriodSql(scope, access,
            () -> insertPeriodEnabledRowSql(scope, row));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @InsertProvider(type = PeriodSqlProvider.class, method = "insertPeriodEnabledRow")
    int insertPeriodEnabledRowSql(@Param("scope") PeriodBusinessScope scope, @Param("row") EnabledAccountingPeriodRow row);

    default int updatePeriodEnabledRow(PeriodBusinessScope scope, EnabledAccountingPeriodRow row) {
        BusinessTableAccess access = BusinessTableAccess.update("accounting_period_enabled");
        return withPeriodSql(scope, access,
            () -> updatePeriodEnabledRowSql(scope, row));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @UpdateProvider(type = PeriodSqlProvider.class, method = "updatePeriodEnabledRow")
    int updatePeriodEnabledRowSql(@Param("scope") PeriodBusinessScope scope, @Param("row") EnabledAccountingPeriodRow row);

    default List<CarryForwardRuleRow> findPeriodRuleRows(PeriodBusinessScope scope) {
        BusinessTableAccess access = BusinessTableAccess.select("accounting_period_rule");
        return withPeriodSql(scope, access,
            () -> queryPeriodRuleRows(scope));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Results(id = "periodBusinessRuleRow", value = {
        @Result(column = "rule_code", property = "ruleCode", typeHandler = PeriodIdentifierTypeHandler.class),
        @Result(column = "target_subject_code", property = "targetSubjectCode", typeHandler = PeriodIdentifierTypeHandler.class)
    })
    @SelectProvider(type = PeriodSqlProvider.class, method = "periodRuleRows")
    List<CarryForwardRuleRow> queryPeriodRuleRows(@Param("scope") PeriodBusinessScope scope);

    default List<? extends CarryForwardRuleRow> findSubjectYearCarryRules(PeriodBusinessScope scope) {
        var hashes = scope.getSubjectYearCarryDefinitionHashes();
        var schema = BusinessTableAccess.select("schema_version");
        if (withPeriodSql(scope, schema, () -> countSubjectYearCarryDefinitions(scope, hashes)) != hashes.size()) {
            return findPeriodRuleRows(scope);
        }
        var rules = BusinessTableAccess.select("accounting_period_rule");
        var versions = BusinessTableAccess.select("accounting_rule_version");
        return withPeriodSql(scope, () -> querySubjectYearCarryRules(scope), rules, versions);
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="schema" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('schema_version')"/>
        SELECT COUNT(DISTINCT BINARY template_code)
          FROM `${scope.getTable(schema)}`
         WHERE <foreach collection="hashes" index="code" item="sha" separator=" OR ">
           (BINARY template_code=BINARY #{code} AND BINARY template_sha256=BINARY #{sha})
         </foreach>
        </script>
        """)
    int countSubjectYearCarryDefinitions(@Param("scope") PeriodBusinessScope scope,
        @Param("hashes") Map<String, String> hashes);

    @Getter
    final class SubjectYearCarryRuleRow extends CarryForwardRuleRow {
        private Long ruleId;
        private Long versionId;
        private Long versionNo;
        private String validFrom;
        private String validTo;
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Results({
        @Result(column = "rule_code", property = "ruleCode", typeHandler = PeriodIdentifierTypeHandler.class),
        @Result(column = "target_subject_code", property = "targetSubjectCode", typeHandler = PeriodIdentifierTypeHandler.class)
    })
    @Select("""
        <script>
        <bind name="rules" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_period_rule')"/>
        <bind name="versions" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_rule_version')"/>
        SELECT r.rule_code, r.source_scope, r.target_subject_code, r.direction, r.frequency,
               r.carry_forward_voucher_mode, r.enabled, r.system_preset,
               m.id AS rule_id, v.id AS version_id, v.version_no,
               CAST(v.valid_from AS CHAR) AS valid_from, CAST(v.valid_to AS CHAR) AS valid_to
          FROM `${scope.getTable(rules)}` r
          LEFT JOIN `${scope.getTable(versions)}` m
            ON m.id=r.accounting_rule_id AND m.id&gt;0 AND m.version_no=0 AND m.rule_id IS NULL
           AND BINARY m.rule_purpose=BINARY 'PERIOD_CARRY_RULE' AND BINARY m.owner_module=BINARY '08'
           AND BINARY m.native_rule_resource=BINARY 'PERIOD_CARRY_RULE' AND m.native_rule_code=r.rule_code
          LEFT JOIN `${scope.getTable(versions)}` v
            ON v.id=r.accounting_rule_version_id AND v.id&gt;0 AND v.rule_id=m.id
           AND v.version_no&gt;0 AND BINARY v.status=BINARY 'ACTIVE'
         ORDER BY r.rule_code
        </script>
        """)
    List<SubjectYearCarryRuleRow> querySubjectYearCarryRules(@Param("scope") PeriodBusinessScope scope);

    default CarryForwardRuleRow findPeriodRuleRow(PeriodBusinessScope scope, String ruleCode) {
        BusinessTableAccess access = BusinessTableAccess.select("accounting_period_rule");
        return withPeriodSql(scope, access,
            () -> queryPeriodRuleRow(scope, ruleCode));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ResultMap("periodBusinessRuleRow")
    @SelectProvider(type = PeriodSqlProvider.class, method = "periodRuleRow")
    CarryForwardRuleRow queryPeriodRuleRow(@Param("scope") PeriodBusinessScope scope, @Param("ruleCode") String ruleCode);

    default int insertPeriodRuleRow(PeriodBusinessScope scope, CarryForwardRuleRow row) {
        BusinessTableAccess access = BusinessTableAccess.insert("accounting_period_rule");
        return withPeriodSql(scope, access,
            () -> insertPeriodRuleRowSql(scope, row));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @InsertProvider(type = PeriodSqlProvider.class, method = "insertPeriodRuleRow")
    int insertPeriodRuleRowSql(@Param("scope") PeriodBusinessScope scope, @Param("row") CarryForwardRuleRow row);

    default int updatePeriodRuleRow(PeriodBusinessScope scope, CarryForwardRuleRow row) {
        BusinessTableAccess access = BusinessTableAccess.update("accounting_period_rule");
        return withPeriodSql(scope, access,
            () -> updatePeriodRuleRowSql(scope, row));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @UpdateProvider(type = PeriodSqlProvider.class, method = "updatePeriodRuleRow")
    int updatePeriodRuleRowSql(@Param("scope") PeriodBusinessScope scope, @Param("row") CarryForwardRuleRow row);

    default int deletePeriodRuleRow(PeriodBusinessScope scope, String ruleCode) {
        BusinessTableAccess access = BusinessTableAccess.delete("accounting_period_rule");
        return withPeriodSql(scope, access,
            () -> deletePeriodRuleRowSql(scope, ruleCode));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @DeleteProvider(type = PeriodSqlProvider.class, method = "deletePeriodRuleRow")
    int deletePeriodRuleRowSql(@Param("scope") PeriodBusinessScope scope, @Param("ruleCode") String ruleCode);

    /**
     * Raw statements accept only the live scope. Looking up the physical table here makes direct
     * mapper calls fail unless the wrapper has already claimed the exact fixed-table operation.
     */
    final class PeriodSqlProvider {
        private static final List<String> PERIOD_REFERENCE_TABLES = List.of(
            "accounting_period_enabled", "voucher", "initial_balance", "initial_balance_detail",
            "initial_balance_combo", "initial_balance_combo_value", "accounting_period_close_command",
            "financial_report_snapshot", "asset_workload", "asset_depreciation_task", "depreciation_batch",
            "fund_transaction", "fund_voucher_task", "bank_reconciliation"
        );
        private PeriodSqlProvider() {}

        private static String table(Map<String, Object> parameters, BusinessTableAccess access) {
            Object candidate = parameters == null ? null : parameters.get("scope");
            if (!(candidate instanceof PeriodBusinessScope scope)) {
                throw new IllegalArgumentException("会计期间固定表作用域无效");
            }
            return "`" + scope.getTable(access) + "`";
        }

        public static String periodRowsByYear(Map<String, Object> parameters) {
            return """
                SELECT id, year, month, period_name, start_date, end_date, status,
                       carried_rule_count, enabled_rule_count, draft_voucher_count
                FROM %s WHERE year=#{year} ORDER BY month
                """.formatted(table(parameters, BusinessTableAccess.select("accounting_period")));
        }

        public static String allPeriodRows(Map<String, Object> parameters) {
            return """
                SELECT id, year, month, period_name, start_date, end_date, status,
                       carried_rule_count, enabled_rule_count, draft_voucher_count
                FROM %s ORDER BY year, month
                """.formatted(table(parameters, BusinessTableAccess.select("accounting_period")));
        }

        public static String recordedPeriodReferences(Map<String, Object> parameters) {
            String periodId = "#{id,jdbcType=VARBINARY,typeHandler=com.fms.period.PeriodIdentifierTypeHandler}";
            String period = "year=#{year} AND month=#{month}";
            String accountingPeriod = "accounting_year=#{year} AND accounting_month=#{month}";
            return "SELECT " + PERIOD_REFERENCE_TABLES.stream().map(logicalTable -> {
                String predicate = switch (logicalTable) {
                    case "accounting_period_enabled", "initial_balance", "initial_balance_detail",
                        "initial_balance_combo", "initial_balance_combo_value" -> "period_id=" + periodId;
                    case "voucher" -> "period_id=" + periodId + " OR (" + period + ")";
                    case "accounting_period_close_command" -> "period_id=" + periodId
                        + " OR (period_year=#{year} AND period_month=#{month})";
                    case "financial_report_snapshot" -> "fiscal_year=#{year} AND "
                        + ("(#{month} BETWEEN period_start_month AND period_end_month OR fiscal_month=#{month} "
                            + "OR period_start_month NOT BETWEEN 1 AND 12 OR period_end_month NOT BETWEEN 1 AND 12 "
                            + "OR period_start_month>period_end_month)");
                    case "asset_workload", "asset_depreciation_task", "depreciation_batch", "fund_transaction",
                        "bank_reconciliation" -> accountingPeriod;
                    case "fund_voucher_task" -> period;
                    default -> throw new IllegalStateException("会计期间引用来源未绑定");
                };
                return "EXISTS (SELECT 1 FROM " + table(parameters, BusinessTableAccess.select(logicalTable)) +
                    " WHERE " + predicate + ")";
            }).collect(java.util.stream.Collectors.joining(" OR "));
        }

        public static String presetAccountingStandards(Map<String, Object> parameters) {
            return "SELECT CASE WHEN id=1 AND BINARY schema_version=BINARY '1' THEN accounting_standard END FROM " +
                table(parameters, BusinessTableAccess.select("tenant_config")) + " ORDER BY id LIMIT 2";
        }

        public static String presetAdoptionSettings(Map<String, Object> parameters) {
            return "SELECT CASE WHEN id=1 AND BINARY schema_version=BINARY '1' THEN accounting_standard END AS accountingStandard, "
                + "CASE WHEN id=1 AND BINARY schema_version=BINARY '1' THEN carry_forward_method END AS carryForwardMethod FROM "
                + table(parameters, BusinessTableAccess.select("tenant_config"))
                + " ORDER BY id LIMIT 2";
        }

        public static String advancePeriodObligationRevision(Map<String, Object> parameters) {
            return """
                UPDATE %s SET period_obligation_revision=period_obligation_revision+1, update_time=update_time
                WHERE id=1 AND period_obligation_revision>=0 AND period_obligation_revision<9223372036854775807
                """.formatted(table(parameters, BusinessTableAccess.update("tenant_config")));
        }

        public static String periodRow(Map<String, Object> parameters) {
            return """
                SELECT id, year, month, period_name, start_date, end_date, status,
                       carried_rule_count, enabled_rule_count, draft_voucher_count
                FROM %s WHERE id=#{id,jdbcType=VARBINARY,
                    typeHandler=com.fms.period.PeriodIdentifierTypeHandler}
                """.formatted(table(parameters, BusinessTableAccess.select("accounting_period")));
        }

        public static String insertPeriodRow(Map<String, Object> parameters) {
            if (!(parameters.get("scope") instanceof PeriodBusinessScope scope)
                || !(parameters.get("row") instanceof AccountingPeriodRow period)) {
                throw new IllegalArgumentException("新增会计期间参数无效");
            }
            scope.requirePeriodInsert(period);
            return """
                INSERT INTO %s
                    (id, year, month, period_name, start_date, end_date, status,
                     carried_rule_count, enabled_rule_count, draft_voucher_count, close_epoch)
                VALUES
                    (#{row.id,jdbcType=VARBINARY,typeHandler=com.fms.period.PeriodIdentifierTypeHandler},
                     #{row.year,jdbcType=INTEGER}, #{row.month,jdbcType=INTEGER}, #{row.periodName,jdbcType=LONGVARCHAR},
                     #{row.startDate,jdbcType=DATE}, #{row.endDate,jdbcType=DATE}, #{row.status,jdbcType=VARCHAR},
                     #{row.carriedRuleCount,jdbcType=INTEGER}, #{row.enabledRuleCount,jdbcType=INTEGER},
                     #{row.draftVoucherCount,jdbcType=INTEGER}, 0)
                """.formatted(table(parameters, BusinessTableAccess.insert("accounting_period")));
        }

        public static String periodVersionForUpdate(Map<String, Object> parameters) {
            return """
                SELECT version FROM %s
                WHERE id=#{id,jdbcType=VARBINARY,typeHandler=com.fms.period.PeriodIdentifierTypeHandler} FOR UPDATE
                """.formatted(table(parameters, BusinessTableAccess.select("accounting_period")));
        }

        public static String updatePeriodRow(Map<String, Object> parameters) {
            return """
                UPDATE %s SET year=#{row.year,jdbcType=INTEGER}, month=#{row.month,jdbcType=INTEGER},
                    period_name=#{row.periodName,jdbcType=LONGVARCHAR}, start_date=#{row.startDate,jdbcType=DATE},
                    end_date=#{row.endDate,jdbcType=DATE}, status=#{row.status,jdbcType=VARCHAR},
                    carried_rule_count=#{row.carriedRuleCount,jdbcType=INTEGER},
                    enabled_rule_count=#{row.enabledRuleCount,jdbcType=INTEGER},
                    draft_voucher_count=#{row.draftVoucherCount,jdbcType=INTEGER}, version=version+1
                WHERE id=#{row.id,jdbcType=VARBINARY,typeHandler=com.fms.period.PeriodIdentifierTypeHandler}
                  AND version=#{expectedVersion} AND version<9223372036854775807
                """.formatted(table(parameters, BusinessTableAccess.update("accounting_period")));
        }

        public static String deletePeriodRow(Map<String, Object> parameters) {
            return """
                DELETE FROM %s
                WHERE id=#{id,jdbcType=VARBINARY,typeHandler=com.fms.period.PeriodIdentifierTypeHandler}
                """.formatted(table(parameters, BusinessTableAccess.delete("accounting_period")));
        }

        public static String periodEnabledRow(Map<String, Object> parameters) {
            return "SELECT year, period_id FROM %s WHERE year=#{year}"
                .formatted(table(parameters, BusinessTableAccess.select("accounting_period_enabled")));
        }

        public static String registeredEnabledPeriodOnOrBefore(Map<String, Object> parameters) {
            return """
                SELECT EXISTS(
                    SELECT 1 FROM %s e JOIN %s p ON p.id=e.period_id AND p.year=e.year
                    WHERE p.year BETWEEN 1 AND 9999 AND p.month BETWEEN 1 AND 12
                      AND YEAR(p.start_date)=p.year AND MONTH(p.start_date)=p.month
                      AND DAYOFMONTH(p.start_date)=1 AND p.end_date=LAST_DAY(p.start_date)
                      AND BINARY p.status IN ('进行中','已结转','已关账','已结账')
                      AND (p.year<#{year} OR (p.year=#{year} AND p.month<=#{month}))
                )
                """.formatted(table(parameters, BusinessTableAccess.select("accounting_period_enabled")),
                    table(parameters, BusinessTableAccess.select("accounting_period")));
        }

        public static String insertPeriodEnabledRow(Map<String, Object> parameters) {
            return """
                INSERT INTO %s (year, period_id)
                VALUES (#{row.year,jdbcType=INTEGER},
                        #{row.periodId,jdbcType=VARBINARY,typeHandler=com.fms.period.PeriodIdentifierTypeHandler})
                """.formatted(table(parameters, BusinessTableAccess.insert("accounting_period_enabled")));
        }

        public static String updatePeriodEnabledRow(Map<String, Object> parameters) {
            return """
                UPDATE %s SET period_id=#{row.periodId,jdbcType=VARBINARY,
                    typeHandler=com.fms.period.PeriodIdentifierTypeHandler} WHERE year=#{row.year,jdbcType=INTEGER}
                """.formatted(table(parameters, BusinessTableAccess.update("accounting_period_enabled")));
        }

        public static String periodRuleRows(Map<String, Object> parameters) {
            return """
                SELECT rule_code, rule_name, source_scope, target_subject_code, direction, frequency,
                       carry_forward_voucher_mode, enabled, system_preset
                FROM %s ORDER BY rule_code
                """.formatted(table(parameters, BusinessTableAccess.select("accounting_period_rule")));
        }

        public static String periodRuleRow(Map<String, Object> parameters) {
            return """
                SELECT rule_code, rule_name, source_scope, target_subject_code, direction, frequency,
                       carry_forward_voucher_mode, enabled, system_preset
                FROM %s WHERE rule_code=#{ruleCode,jdbcType=VARBINARY,
                    typeHandler=com.fms.period.PeriodIdentifierTypeHandler}
                """.formatted(table(parameters, BusinessTableAccess.select("accounting_period_rule")));
        }

        public static String insertPeriodRuleRow(Map<String, Object> parameters) {
            return """
                INSERT INTO %s
                    (rule_code, rule_name, source_scope, target_subject_code, direction, frequency,
                     carry_forward_voucher_mode, enabled, system_preset)
                VALUES
                    (#{row.ruleCode,jdbcType=VARBINARY,typeHandler=com.fms.period.PeriodIdentifierTypeHandler},
                     #{row.ruleName,jdbcType=LONGVARCHAR}, #{row.sourceScope,jdbcType=LONGVARCHAR},
                     #{row.targetSubjectCode,jdbcType=VARBINARY,typeHandler=com.fms.period.PeriodIdentifierTypeHandler},
                     #{row.direction,jdbcType=VARCHAR}, #{row.frequency,jdbcType=VARCHAR},
                     #{row.carryForwardVoucherMode,jdbcType=VARCHAR}, #{row.enabled,jdbcType=BOOLEAN},
                     #{row.systemPreset,jdbcType=BOOLEAN})
                """.formatted(table(parameters, BusinessTableAccess.insert("accounting_period_rule")));
        }

        public static String updatePeriodRuleRow(Map<String, Object> parameters) {
            return """
                UPDATE %s SET rule_name=#{row.ruleName,jdbcType=LONGVARCHAR},
                    source_scope=#{row.sourceScope,jdbcType=LONGVARCHAR},
                    target_subject_code=#{row.targetSubjectCode,jdbcType=VARBINARY,
                        typeHandler=com.fms.period.PeriodIdentifierTypeHandler},
                    direction=#{row.direction,jdbcType=VARCHAR}, frequency=#{row.frequency,jdbcType=VARCHAR},
                    enabled=#{row.enabled,jdbcType=BOOLEAN}, system_preset=#{row.systemPreset,jdbcType=BOOLEAN}
                WHERE rule_code=#{row.ruleCode,jdbcType=VARBINARY,
                    typeHandler=com.fms.period.PeriodIdentifierTypeHandler}
                """.formatted(table(parameters, BusinessTableAccess.update("accounting_period_rule")));
        }

        public static String deletePeriodRuleRow(Map<String, Object> parameters) {
            return """
                DELETE FROM %s
                WHERE rule_code=#{ruleCode,jdbcType=VARBINARY,
                    typeHandler=com.fms.period.PeriodIdentifierTypeHandler}
                """.formatted(table(parameters, BusinessTableAccess.delete("accounting_period_rule")));
        }
    }

    private static <T> T withPeriodSql(PeriodBusinessScope scope, BusinessTableAccess access,
        Supplier<T> query) {
        return withPeriodSql(scope, query, access);
    }

    private static <T> T withPeriodSql(PeriodBusinessScope scope, Supplier<T> query, BusinessTableAccess... access) {
        if (scope == null) throw new IllegalArgumentException("会计期间固定表作用域无效");
        scope.beforeSql();
        boolean claimed = false;
        Throwable failure = null;
        try {
            PeriodBusinessScope.requireForSql(scope, access);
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

    private static void requireProvisioningContext(TenantService.ProvisioningContext context) {
        if (context == null) {
            throw new IllegalArgumentException("企业创建初始化能力不能为空");
        }
        context.requireTenantCode(context.tenantCode());
    }
}
