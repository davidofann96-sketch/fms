package com.fms.voucher;

import com.fms.tenant.TenantTableRouteService.BusinessTableAccess;
import com.fms.tenant.TenantTableRouteService.PeriodBusinessScope;
import java.util.List;
import java.util.function.Supplier;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface VoucherClosingCheckMapper {
    default List<VoucherClosingCheckRow> findClosingCheckRows(PeriodBusinessScope scope, int year, int month) {
        return withPeriodSelect(scope, () -> queryClosingCheckRows(scope, year, month),
            BusinessTableAccess.select("voucher"), BusinessTableAccess.select("voucher_entry"),
            BusinessTableAccess.select("accounting_subject"), BusinessTableAccess.select("accounting_subject_year_version"),
            BusinessTableAccess.select("accounting_subject_version"), BusinessTableAccess.select("accounting_period"));
    }

    default List<byte[]> findClosingPeriodIds(PeriodBusinessScope scope, int year, int month) {
        return withPeriodSelect(scope, () -> queryClosingPeriodIds(scope, year, month),
            BusinessTableAccess.select("accounting_period"));
    }

    default List<VoucherCoreRow.Voucher> findClosingNumberRows(PeriodBusinessScope scope, int year, int month, byte[] periodId) {
        return withPeriodSelect(scope, () -> queryClosingNumberRows(scope, year, month, periodId),
            BusinessTableAccess.select("voucher"));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="periodAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_period')"/>
        SELECT id FROM `${scope.getTable(periodAccess)}`
        WHERE year=#{year} AND month=#{month}
        LIMIT 2
        </script>
        """)
    List<byte[]> queryClosingPeriodIds(@Param("scope") PeriodBusinessScope scope,
        @Param("year") int year, @Param("month") int month);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="voucherAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher')"/>
        SELECT voucher_id AS voucherId, year, month, period_id AS periodId, status, voucher_type_id AS voucherTypeId,
            sequence_no AS sequenceNo, ever_posted AS everPosted, formal_no AS formalNo,
            posted_at AS postedAt, posted_by AS postedBy
        FROM `${scope.getTable(voucherAccess)}`
        WHERE period_id=#{periodId,jdbcType=VARBINARY} OR (year=#{year} AND month=#{month})
        ORDER BY voucher_id
        </script>
        """)
    List<VoucherCoreRow.Voucher> queryClosingNumberRows(@Param("scope") PeriodBusinessScope scope,
        @Param("year") int year, @Param("month") int month, @Param("periodId") byte[] periodId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="voucherAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher')"/>
        <bind name="entryAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher_entry')"/>
        <bind name="subjectAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_subject')"/>
        <bind name="yearVersionAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_subject_year_version')"/>
        <bind name="versionAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_subject_version')"/>
        <bind name="periodAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_period')"/>
        SELECT v.voucher_id AS voucherId, v.internal_no AS internalNo, v.formal_no AS formalNo,
            v.status AS status, v.voucher_type AS voucherType, v.version_code AS versionCode,
            CASE WHEN p.id=v.period_id AND v.year=p.year AND v.month=p.month THEN 0 ELSE 1 END AS periodMismatch,
            e.subject_code AS subjectCode, e.entry_id AS entryId,
            e.voucher_id AS entryVoucherId, e.entry_ordinal AS entryOrdinal,
            e.debit_amount AS debitAmount, e.credit_amount AS creditAmount,
            s.leaf AS subjectLeaf, s.enabled AS subjectEnabled, y.status AS subjectYearStatus,
            ver.lifecycle_status AS subjectVersionStatus, ver.code_retired AS subjectVersionRetired
        FROM `${scope.getTable(voucherAccess)}` v
        LEFT JOIN `${scope.getTable(periodAccess)}` p ON p.year=#{year} AND p.month=#{month}
        LEFT JOIN `${scope.getTable(entryAccess)}` e ON e.voucher_id=v.voucher_id
        LEFT JOIN `${scope.getTable(subjectAccess)}` s
          ON s.year=v.year AND BINARY s.version_code=BINARY v.version_code AND BINARY s.subject_code=BINARY e.subject_code
        LEFT JOIN `${scope.getTable(yearVersionAccess)}` y
          ON y.year=s.year AND BINARY y.version_code=BINARY s.version_code
        LEFT JOIN `${scope.getTable(versionAccess)}` ver ON BINARY ver.version_code=BINARY y.version_code
        WHERE (v.year=#{year} AND v.month=#{month}) OR v.period_id=p.id
        ORDER BY v.voucher_id, e.entry_ordinal
        </script>
        """)
    List<VoucherClosingCheckRow> queryClosingCheckRows(@Param("scope") PeriodBusinessScope scope,
        @Param("year") int year, @Param("month") int month);

    private static <T> T withPeriodSelect(PeriodBusinessScope scope, Supplier<T> query, BusinessTableAccess... access) {
        if (scope == null) throw new IllegalArgumentException("期间固定表作用域无效");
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

    private static void cleanup(Runnable action, Throwable failure) {
        try {
            action.run();
        } catch (RuntimeException | Error cleanupFailure) {
            if (failure != null) failure.addSuppressed(cleanupFailure);
            else throw cleanupFailure;
        }
    }
}
