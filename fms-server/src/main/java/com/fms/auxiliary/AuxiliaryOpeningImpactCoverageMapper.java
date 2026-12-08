package com.fms.auxiliary;

import com.fms.auxiliary.AuxiliaryManagementAccessService.Access;
import com.fms.auxiliary.AuxiliaryManagementAccessService.SqlOperation;
import com.fms.auxiliary.AuxiliaryRuleImpactItemResponse.Source;
import com.fms.period.PeriodIdentifierTypeHandler;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 核对普通年度期初持久记录的影响来源。独立迁移主档、累计及来源映射由06另行提供。 */
@Mapper
interface AuxiliaryOpeningImpactCoverageMapper {
    default boolean covers(Access access, int year, String versionCode, Set<Long> stableSubjectIds,
        List<Source> projected) {
        if (access == null || year < 1 || versionCode == null || versionCode.isBlank()
            || stableSubjectIds == null || stableSubjectIds.isEmpty()
            || stableSubjectIds.stream().anyMatch(id -> id == null || id <= 0) || projected == null) return false;

        var state = access.execute(Set.of(SqlOperation.INITIAL_YEAR_STATE_SELECT,
            SqlOperation.ENABLED_PERIOD_SELECT, SqlOperation.PERIOD_SELECT), () -> queryAnnualState(access, year));
        if (state == null || !(Integer.valueOf(0).equals(state.sealed()) || Integer.valueOf(1).equals(state.sealed()))
            || state.anchorPeriod() == null || state.anchorPeriod().isBlank() || !Integer.valueOf(year).equals(state.periodYear())
            || state.periodMonth() == null || state.periodMonth() < 1 || state.periodMonth() > 12) return false;

        var subjects = access.execute(SqlOperation.SUBJECT_SELECT,
            () -> queryTargetSubjects(access, year, versionCode, stableSubjectIds));
        var codes = new HashSet<String>();
        var targets = new HashMap<Long, TargetSubject>();
        for (var subject : subjects) {
            if (subject == null || subject.code() == null || subject.code().isBlank()
                || subject.subjectId() == null || subject.subjectId() <= 0
                || !Integer.valueOf(1).equals(subject.enabled()) || !Integer.valueOf(1).equals(subject.leaf())
                || !codes.add(subject.code()) || targets.putIfAbsent(subject.stableId(), subject) != null) return false;
        }
        if (!targets.keySet().equals(stableSubjectIds)) return false;

        if (access.execute(Set.of(SqlOperation.REFERENCE_INITIAL, SqlOperation.REFERENCE_INITIAL_DETAIL,
            SqlOperation.REFERENCE_INITIAL_COMBINATION, SqlOperation.REFERENCE_INITIAL_COMBINATION_VALUE,
            SqlOperation.PERIOD_SELECT), () -> queryHasDetachedRows(access, year))) return false;

        var balances = access.execute(Set.of(SqlOperation.REFERENCE_INITIAL, SqlOperation.PERIOD_SELECT,
            SqlOperation.SUBJECT_SELECT, SqlOperation.SUBJECT_VERSION_SELECT, SqlOperation.SUBJECT_YEAR_VERSION_SELECT),
            () -> queryAnnualInventory(access, year));
        var represented = new HashSet<Source>();
        for (var balance : balances) {
            if (balance == null || balance.year() != year || !Integer.valueOf(year).equals(balance.periodYear())
                || balance.subjectId() == null || balance.subjectId() <= 0 || balance.stableId() == null
                || balance.stableId() <= 0 || !Integer.valueOf(year).equals(balance.boundYear())) return false;
            var target = targets.get(balance.stableId());
            if (target == null && !codes.contains(balance.subjectCode())) continue;

            // 未封存、不同来源版或错挂期间的相关记录不能按“无记录”放行。
            if (state.sealed() != 1 || !versionCode.equals(balance.versionCode())
                || target == null || !target.code().equals(balance.subjectCode()) || !target.subjectId().equals(balance.subjectId())
                || !state.anchorPeriod().equals(balance.periodId())) return false;
            if (!represented.add(new Source("SEALED", year, versionCode, balance.subjectCode(),
                balance.subjectId().toString(), balance.stableId().toString(), balance.periodId(), null, null))) return false;
        }
        return projected.size() == represented.size() && represented.equals(new HashSet<>(projected));
    }

    record AnnualState(Integer sealed, String anchorPeriod, Integer periodYear, Integer periodMonth) { }

    @Select("""
        SELECT ys.sealed, a.period_id, p.year AS period_year, p.month AS period_month
        FROM (SELECT #{year} AS requested_year) requested
        LEFT JOIN `${access.initialYearStateTable}` ys ON ys.year=requested.requested_year
        LEFT JOIN `${access.enabledPeriodTable}` a ON a.year=requested.requested_year
        LEFT JOIN `${access.accountingPeriodTable}` p ON p.id=a.period_id
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({@Arg(column = "sealed", javaType = Integer.class),
        @Arg(column = "period_id", javaType = String.class, typeHandler = PeriodIdentifierTypeHandler.class),
        @Arg(column = "period_year", javaType = Integer.class), @Arg(column = "period_month", javaType = Integer.class)})
    AnnualState queryAnnualState(@Param("access") Access access, @Param("year") int year);

    record TargetSubject(String code, Long subjectId, Long stableId, Integer enabled, Integer leaf) { }

    @Select("""
        <script>
        SELECT subject_code, subject_id, stable_subject_id, enabled, leaf
        FROM `${access.accountingSubjectTable}`
        WHERE year=#{year} AND version_code=#{versionCode} AND BINARY version_code=BINARY #{versionCode}
          AND stable_subject_id IN
          <foreach collection="stableSubjectIds" item="id" open="(" separator="," close=")">#{id}</foreach>
        </script>
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({@Arg(column = "subject_code", javaType = String.class), @Arg(column = "subject_id", javaType = Long.class),
        @Arg(column = "stable_subject_id", javaType = Long.class), @Arg(column = "enabled", javaType = Integer.class),
        @Arg(column = "leaf", javaType = Integer.class)})
    List<TargetSubject> queryTargetSubjects(@Param("access") Access access, @Param("year") int year,
        @Param("versionCode") String versionCode, @Param("stableSubjectIds") Set<Long> stableSubjectIds);

    record AnnualBalance(int year, String periodId, Integer periodYear, String versionCode, String subjectCode,
        Long subjectId, Long stableId, Integer boundYear) { }

    @Select("""
        SELECT b.year, b.period_id, p.year AS period_year, b.version_code, b.subject_code,
               s.subject_id, s.stable_subject_id, y.year AS bound_year
        FROM `${access.initialBalanceTable}` b
        LEFT JOIN `${access.accountingPeriodTable}` p ON p.id=b.period_id
        LEFT JOIN `${access.accountingSubjectVersionTable}` v ON v.version_code=b.version_code
            AND BINARY v.version_code=BINARY b.version_code AND v.code_retired=0
        LEFT JOIN `${access.accountingSubjectYearVersionTable}` y ON y.year=b.year
            AND y.version_code=v.version_code AND BINARY y.version_code=BINARY v.version_code
            AND BINARY y.status IN (BINARY '启用', BINARY '停用')
        LEFT JOIN `${access.accountingSubjectTable}` s ON s.year=y.year AND s.version_code=y.version_code
            AND BINARY s.version_code=BINARY y.version_code AND s.subject_code=b.subject_code
            AND BINARY s.subject_code=BINARY b.subject_code
        WHERE b.year=#{year} OR p.year=#{year}
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({@Arg(column = "year", javaType = int.class),
        @Arg(column = "period_id", javaType = String.class, typeHandler = PeriodIdentifierTypeHandler.class),
        @Arg(column = "period_year", javaType = Integer.class), @Arg(column = "version_code", javaType = String.class),
        @Arg(column = "subject_code", javaType = String.class), @Arg(column = "subject_id", javaType = Long.class),
        @Arg(column = "stable_subject_id", javaType = Long.class), @Arg(column = "bound_year", javaType = Integer.class)})
    List<AnnualBalance> queryAnnualInventory(@Param("access") Access access, @Param("year") int year);

    @Select("""
        SELECT EXISTS(
            SELECT 1 FROM `${access.initialBalanceDetailTable}` d
            LEFT JOIN `${access.accountingPeriodTable}` p ON p.id=d.period_id
            WHERE (d.year=#{year} OR p.year=#{year})
              AND NOT EXISTS (SELECT 1 FROM `${access.initialBalanceTable}` b
                  WHERE b.year=d.year AND b.period_id=d.period_id AND BINARY b.subject_code=BINARY d.subject_code)
            UNION ALL
            SELECT 1 FROM `${access.initialBalanceCombinationTable}` c
            LEFT JOIN `${access.accountingPeriodTable}` p ON p.id=c.period_id
            WHERE (c.year=#{year} OR p.year=#{year})
              AND NOT EXISTS (SELECT 1 FROM `${access.initialBalanceTable}` b
                  WHERE b.year=c.year AND b.period_id=c.period_id AND BINARY b.subject_code=BINARY c.subject_code)
            UNION ALL
            SELECT 1 FROM `${access.initialBalanceCombinationValueTable}` cv
            LEFT JOIN `${access.accountingPeriodTable}` p ON p.id=cv.period_id
            WHERE (cv.year=#{year} OR p.year=#{year})
              AND NOT EXISTS (SELECT 1 FROM `${access.initialBalanceCombinationTable}` c
                  WHERE c.year=cv.year AND c.period_id=cv.period_id AND BINARY c.subject_code=BINARY cv.subject_code
                    AND c.combination_key=cv.combination_key)
        )
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    boolean queryHasDetachedRows(@Param("access") Access access, @Param("year") int year);
}
