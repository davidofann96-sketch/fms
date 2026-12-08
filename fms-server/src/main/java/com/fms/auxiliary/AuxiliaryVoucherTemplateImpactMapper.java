package com.fms.auxiliary;

import com.fms.auxiliary.AuxiliaryManagementAccessService.Access;
import com.fms.auxiliary.AuxiliaryManagementAccessService.SqlOperation;
import java.util.EnumSet;
import java.util.Set;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 原规则动作内核对手工分录模板。制证规则和辅助映射另取各自来源。 */
@Mapper
interface AuxiliaryVoucherTemplateImpactMapper {
    record Inventory(long matchedTemplates, boolean complete) { }

    default Inventory inspect(Access access, int year, String versionCode, Set<Long> stableSubjectIds) {
        if (access == null || year < 1 || year > 9999 || versionCode == null || versionCode.isBlank()
            || stableSubjectIds == null || stableSubjectIds.isEmpty()
            || stableSubjectIds.stream().anyMatch(id -> id == null || id <= 0)) return new Inventory(0, false);
        var result = access.execute(EnumSet.of(SqlOperation.SUBJECT_SELECT, SqlOperation.SUBJECT_VERSION_SELECT,
            SqlOperation.SUBJECT_YEAR_VERSION_SELECT, SqlOperation.REFERENCE_VOUCHER_TEMPLATE_HEADER,
            SqlOperation.REFERENCE_VOUCHER_TEMPLATE_LINE, SqlOperation.REFERENCE_VOUCHER_TEMPLATE),
            () -> queryInventory(access, year, versionCode, stableSubjectIds, stableSubjectIds.size()));
        return result == null ? new Inventory(0, false) : result;
    }

    // 同一原事务中核对主档与数组完整性。已有分录没有配置维度时仍可能受新增必填规则影响。
    @Select("""
        <script>
        WITH known_year_versions AS (
            SELECT y.year, y.version_code
              FROM `${access.accountingSubjectYearVersionTable}` y
              JOIN `${access.accountingSubjectVersionTable}` v
                ON v.version_code=y.version_code AND BINARY v.version_code=BINARY y.version_code
             WHERE y.year BETWEEN 1 AND 9999 AND OCTET_LENGTH(TRIM(y.version_code))>0
               AND BINARY y.status IN (BINARY '启用', BINARY '停用')
               AND BINARY v.lifecycle_status IN (BINARY 'DRAFT', BINARY 'ACTIVE', BINARY 'ARCHIVED')
               AND v.code_retired=0
        ), selected_subjects AS (
            SELECT s.stable_subject_id
              FROM `${access.accountingSubjectTable}` s
              JOIN known_year_versions k ON k.year=s.year AND k.version_code=s.version_code
                AND BINARY k.version_code=BINARY s.version_code
             WHERE s.year=#{year} AND BINARY s.version_code=BINARY #{versionCode}
               AND s.subject_id>0 AND OCTET_LENGTH(TRIM(s.subject_code))>0
               AND s.stable_subject_id IN
               <foreach collection="stableSubjectIds" item="subjectId" open="(" separator="," close=")">
                   #{subjectId}
               </foreach>
        ), templates AS (
            SELECT h.template_id, h.year, h.version_code, h.entries_is_null, h.enabled, h.archived,
                   CASE WHEN k.year IS NULL THEN 0 ELSE 1 END AS binding_known
              FROM `${access.voucherEntryTemplateTable}` h
              LEFT JOIN known_year_versions k ON k.year=h.year AND k.version_code=h.version_code
                AND BINARY k.version_code=BINARY h.version_code
             WHERE k.year IS NULL OR (h.year=#{year} AND BINARY h.version_code=BINARY #{versionCode})
        ), line_arrays AS (
            SELECT l.template_id, COUNT(*) AS line_count,
                   MIN(l.entry_ordinal) AS first_ordinal, MAX(l.entry_ordinal) AS last_ordinal
              FROM `${access.voucherEntryTemplateLineTable}` l
              JOIN templates h ON h.template_id=l.template_id
             GROUP BY l.template_id
        ), auxiliary_arrays AS (
            SELECT a.template_id, a.entry_ordinal, COUNT(*) AS auxiliary_count,
                   MIN(a.auxiliary_ordinal) AS first_ordinal, MAX(a.auxiliary_ordinal) AS last_ordinal,
                   MAX(CASE WHEN a.dim_code IS NULL OR TRIM(a.dim_code)=''
                              OR a.value_code IS NULL OR TRIM(a.value_code)=''
                            THEN 1 ELSE 0 END) AS invalid_auxiliary
              FROM `${access.voucherEntryTemplateAuxTable}` a
              JOIN templates h ON h.template_id=a.template_id
             GROUP BY a.template_id, a.entry_ordinal
        ), template_lines AS (
            SELECT h.template_id, s.stable_subject_id,
                   CASE WHEN h.binding_known=1 AND h.template_id>0 AND l.entry_ordinal>0
                              AND s.subject_id>0 AND s.stable_subject_id>0
                        THEN 1 ELSE 0 END AS subject_known,
                   CASE WHEN l.auxiliaries_is_null IN (0, 1) AND (a.auxiliary_count IS NULL
                              OR (l.auxiliaries_is_null=0 AND a.first_ordinal=1
                                  AND a.last_ordinal=a.auxiliary_count AND a.invalid_auxiliary=0))
                        THEN 1 ELSE 0 END AS auxiliary_known
              FROM templates h
              JOIN `${access.voucherEntryTemplateLineTable}` l ON l.template_id=h.template_id
              LEFT JOIN `${access.accountingSubjectTable}` s ON s.year=h.year AND s.version_code=h.version_code
                AND BINARY s.version_code=BINARY h.version_code AND BINARY s.subject_code=BINARY l.subject_code
                AND OCTET_LENGTH(TRIM(l.subject_code))>0
              LEFT JOIN auxiliary_arrays a ON a.template_id=l.template_id AND a.entry_ordinal=l.entry_ordinal
        )
        SELECT (SELECT COUNT(DISTINCT l.template_id) FROM template_lines l
                 JOIN selected_subjects s ON s.stable_subject_id=l.stable_subject_id
                WHERE l.subject_known=1) AS matched_templates,
               (SELECT COUNT(DISTINCT stable_subject_id) FROM selected_subjects)=#{scopeSize}
               AND NOT EXISTS (SELECT 1 FROM templates h LEFT JOIN line_arrays a ON a.template_id=h.template_id
                    WHERE h.binding_known=0 OR h.template_id&lt;=0 OR COALESCE(h.entries_is_null, 2) NOT IN (0, 1)
                      OR COALESCE(h.enabled, 2) NOT IN (0, 1) OR COALESCE(h.archived, 2) NOT IN (0, 1)
                      OR (h.enabled=1 AND h.archived=1)
                      OR (a.line_count IS NOT NULL AND (h.entries_is_null=1 OR a.first_ordinal!=1
                          OR a.last_ordinal!=a.line_count)))
               AND NOT EXISTS (SELECT 1 FROM template_lines WHERE subject_known=0 OR auxiliary_known=0)
               AND NOT EXISTS (SELECT 1 FROM `${access.voucherEntryTemplateLineTable}` l
                    LEFT JOIN `${access.voucherEntryTemplateTable}` h ON h.template_id=l.template_id
                    WHERE h.template_id IS NULL)
               AND NOT EXISTS (SELECT 1 FROM `${access.voucherEntryTemplateAuxTable}` a
                    LEFT JOIN `${access.voucherEntryTemplateLineTable}` l
                      ON l.template_id=a.template_id AND l.entry_ordinal=a.entry_ordinal
                    WHERE l.template_id IS NULL) AS inventory_complete
        </script>
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({@Arg(column = "matched_templates", javaType = long.class),
        @Arg(column = "inventory_complete", javaType = boolean.class)})
    Inventory queryInventory(@Param("access") Access access, @Param("year") int year,
        @Param("versionCode") String versionCode, @Param("stableSubjectIds") Set<Long> stableSubjectIds,
        @Param("scopeSize") int scopeSize);
}
