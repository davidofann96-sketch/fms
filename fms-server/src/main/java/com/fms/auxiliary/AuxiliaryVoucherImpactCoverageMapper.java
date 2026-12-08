package com.fms.auxiliary;

import com.fms.auxiliary.AuxiliaryManagementAccessService.Access;
import com.fms.auxiliary.AuxiliaryManagementAccessService.SqlOperation;
import com.fms.period.PeriodIdentifierTypeHandler;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 在原动作事务内，以凭证自身记录为起点核实规则影响来源。 */
@Mapper
interface AuxiliaryVoucherImpactCoverageMapper {
    default boolean covers(Access access, int year, String versionCode, Set<Long> stableSubjectIds,
        List<AuxiliaryRuleImpactItemResponse.Source> projected) {
        if (access == null || year <= 0 || versionCode == null || versionCode.isBlank() || stableSubjectIds == null
            || stableSubjectIds.isEmpty() || stableSubjectIds.stream().anyMatch(id -> id == null || id <= 0)
            || projected == null) return false;
        var rows = access.execute(EnumSet.of(SqlOperation.REFERENCE_VOUCHER_HEADER, SqlOperation.REFERENCE_VOUCHER_ENTRY,
            SqlOperation.PERIOD_SELECT, SqlOperation.SUBJECT_VERSION_SELECT, SqlOperation.SUBJECT_YEAR_VERSION_SELECT,
            SqlOperation.SUBJECT_SELECT), () -> inventory(access, year, versionCode, stableSubjectIds));
        if (rows == null) return false;
        var expected = new HashSet<AuxiliaryRuleImpactItemResponse.Source>();
        var entryIds = new HashSet<Long>();
        for (InventoryRow row : rows) {
            if (row == null || !row.isProvedPosted() || !stableSubjectIds.contains(row.stableSubjectId())
                || !entryIds.add(row.entryId())) return false;
            var source = new AuxiliaryRuleImpactItemResponse.Source("POSTED", year, versionCode, row.subjectCode(),
                row.subjectId().toString(), row.stableSubjectId().toString(), row.periodId(),
                row.voucherId().toString(), row.entryId().toString());
            expected.add(source);
        }
        return expected.size() == projected.size() && expected.equals(new HashSet<>(projected));
    }

    record InventoryRow(Integer proved, Long voucherId, Long entryId, String periodId, String subjectCode,
                        Long subjectId, Long stableSubjectId, String formalNo, String postedAt, String postedBy) {
        boolean isProvedPosted() {
            if (!Integer.valueOf(1).equals(proved) || voucherId == null || voucherId <= 0 || entryId == null || entryId <= 0
                || subjectId == null || subjectId <= 0 || stableSubjectId == null || stableSubjectId <= 0
                || periodId == null || periodId.isBlank() || subjectCode == null || subjectCode.isBlank()
                || formalNo == null || formalNo.isBlank() || postedAt == null || postedBy == null || postedBy.isBlank()) return false;
            try {
                LocalDateTime.parse(postedAt);
                return true;
            } catch (DateTimeParseException unknownHistory) {
                return false;
            }
        }
    }

    // 原年度、期间与精确版本均已绑定时才可排除其他版本。断链记录从主档侧留在候选中。
    @Select("""
        <script>
        WITH bindings AS (
            SELECT h.voucher_id, h.year, h.version_code, h.period_id, h.status, h.ever_posted,
                   h.entries_is_null, h.formal_no, h.posted_at, h.posted_by, h.voucher_date,
                   v.lifecycle_status,
                   CASE WHEN h.year BETWEEN 1 AND 9999 AND p.id IS NOT NULL AND p.year=h.year
                        AND p.month=h.month AND p.month BETWEEN 1 AND 12 AND OCTET_LENGTH(h.period_id)>0
                        AND (h.voucher_date IS NULL OR (YEAR(h.voucher_date)=h.year AND MONTH(h.voucher_date)=h.month))
                        AND OCTET_LENGTH(h.version_code)>0 AND y.year=h.year
                        AND BINARY y.status IN (BINARY '启用', BINARY '停用')
                        AND BINARY v.lifecycle_status IN (BINARY 'DRAFT', BINARY 'ACTIVE', BINARY 'ARCHIVED')
                        AND v.code_retired=0 THEN 1 ELSE 0 END AS binding_known
            FROM `${access.voucherTable}` h
            LEFT JOIN `${access.accountingPeriodTable}` p ON p.id=h.period_id
            LEFT JOIN `${access.accountingSubjectYearVersionTable}` y ON y.year=h.year AND BINARY y.version_code=BINARY h.version_code
            LEFT JOIN `${access.accountingSubjectVersionTable}` v ON BINARY v.version_code=BINARY h.version_code
        ), candidates AS (
            SELECT * FROM bindings
            WHERE binding_known=0 OR (year=#{year} AND BINARY version_code=BINARY #{versionCode})
        ), entry_arrays AS (
            SELECT e.voucher_id, COUNT(*) AS entry_count, COUNT(DISTINCT e.entry_ordinal) AS distinct_ordinal_count,
                   MIN(e.entry_ordinal) AS first_ordinal, MAX(e.entry_ordinal) AS last_ordinal
            FROM `${access.voucherEntryTable}` e
            JOIN candidates h ON h.voucher_id=e.voucher_id
            GROUP BY e.voucher_id
        ), entry_inventory AS (
            SELECT CASE WHEN h.binding_known=1 AND h.voucher_id>0 AND h.entries_is_null=0
                         AND a.entry_count>0 AND a.entry_count=a.distinct_ordinal_count
                         AND a.first_ordinal=1 AND a.last_ordinal=a.entry_count
                         AND e.entry_id>0 AND s.subject_id>0 AND s.stable_subject_id>0
                        THEN 1 ELSE 0 END AS entry_known,
                   CASE WHEN BINARY h.status=BINARY '已记账' AND h.ever_posted=1 AND h.voucher_date IS NOT NULL
                         AND BINARY h.lifecycle_status IN (BINARY 'ACTIVE', BINARY 'ARCHIVED')
                         AND s.enabled=1 AND s.leaf=1 THEN 1 ELSE 0 END AS posted_known,
                   h.voucher_id, e.entry_id, h.period_id, s.subject_code, s.subject_id, s.stable_subject_id,
                   h.formal_no, h.posted_at, h.posted_by
            FROM candidates h
            LEFT JOIN entry_arrays a ON a.voucher_id=h.voucher_id
            LEFT JOIN `${access.voucherEntryTable}` e ON e.voucher_id=h.voucher_id
            LEFT JOIN `${access.accountingSubjectTable}` s ON s.year=h.year AND BINARY s.version_code=BINARY h.version_code
                AND BINARY s.subject_code=BINARY e.subject_code
                AND OCTET_LENGTH(e.subject_code)>0
        )
        SELECT entry_known * posted_known AS proved, voucher_id, entry_id,
               CASE WHEN entry_known=1 AND posted_known=1 THEN period_id ELSE NULL END AS period_id,
               subject_code, subject_id, stable_subject_id, formal_no, posted_at, posted_by
        FROM entry_inventory
        WHERE entry_known=0 OR stable_subject_id IN
          <foreach collection="stableSubjectIds" item="subjectId" open="(" separator="," close=")">#{subjectId}</foreach>
        UNION ALL
        SELECT 0, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL
        WHERE EXISTS (SELECT 1 FROM `${access.voucherEntryTable}` e
                      LEFT JOIN `${access.voucherTable}` h ON h.voucher_id=e.voucher_id WHERE h.voucher_id IS NULL)
        </script>
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({@Arg(column = "proved", javaType = Integer.class), @Arg(column = "voucher_id", javaType = Long.class),
        @Arg(column = "entry_id", javaType = Long.class),
        @Arg(column = "period_id", javaType = String.class, typeHandler = PeriodIdentifierTypeHandler.class),
        @Arg(column = "subject_code", javaType = String.class), @Arg(column = "subject_id", javaType = Long.class),
        @Arg(column = "stable_subject_id", javaType = Long.class), @Arg(column = "formal_no", javaType = String.class),
        @Arg(column = "posted_at", javaType = String.class), @Arg(column = "posted_by", javaType = String.class)})
    List<InventoryRow> inventory(@Param("access") Access access, @Param("year") int year,
        @Param("versionCode") String versionCode, @Param("stableSubjectIds") Set<Long> stableSubjectIds);
}
