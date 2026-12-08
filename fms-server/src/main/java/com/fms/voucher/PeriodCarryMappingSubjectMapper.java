package com.fms.voucher;

import com.fms.tenant.TenantTableRouteService.BusinessTableAccess;
import com.fms.tenant.TenantTableRouteService.PeriodBusinessScope;
import java.util.List;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
interface PeriodCarryMappingSubjectMapper {
    default List<SubjectFact> read(PeriodBusinessScope scope, int year, List<String> fixedCodes, String profitLossDirection) {
        scope.beforeSql();
        try {
            PeriodBusinessScope.requireForSql(scope, BusinessTableAccess.select("accounting_subject_year_version"),
                BusinessTableAccess.select("accounting_subject_version"), BusinessTableAccess.select("accounting_subject"));
            return query(scope, year, fixedCodes, profitLossDirection);
        } finally {
            scope.afterSql();
        }
    }

    // 04沿用逻辑版会复制本年科目行。取本年身份，并以实际子项核末级，停用子项也属于科目树。
    @Select("""
        <script>
        <bind name="yearBinding" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_subject_year_version')"/>
        <bind name="version" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_subject_version')"/>
        <bind name="subject" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_subject')"/>
        <bind name="subjectTable" value="scope.getTable(subject)"/>
        SELECT y.version_code AS year_version_code, v.version_code AS active_version_code,
               s.subject_id, s.stable_subject_id, s.content_revision, s.subject_code, s.category, s.direction,
               CASE WHEN EXISTS (
                   SELECT 1 FROM `${subjectTable}` child
                    WHERE child.year=s.year AND child.version_code=s.version_code
                      AND BINARY child.version_code=BINARY s.version_code
                      AND child.parent_code=s.subject_code AND BINARY child.parent_code=BINARY s.subject_code
               ) THEN 1 ELSE 0 END AS has_children
          FROM `${scope.getTable(yearBinding)}` y
          LEFT JOIN `${scope.getTable(version)}` v ON v.version_code=y.version_code
           AND BINARY v.version_code=BINARY y.version_code
           AND v.code_retired=0 AND BINARY v.lifecycle_status='ACTIVE'
          LEFT JOIN `${subjectTable}` s ON s.year=y.year AND s.version_code=v.version_code
           AND BINARY s.version_code=BINARY v.version_code AND s.enabled=1 AND s.leaf=1
           AND (BINARY s.subject_code IN
             <foreach item="code" collection="fixedCodes" open="(" separator="," close=")">BINARY #{code}</foreach>
             <if test="profitLossDirection != null">
               OR (BINARY s.category=BINARY '损益' AND BINARY s.direction=BINARY #{profitLossDirection})
             </if>
           )
         WHERE y.year=#{year} AND y.active_year=#{year} AND BINARY y.status='启用'
         ORDER BY BINARY y.version_code, BINARY s.subject_code
        </script>
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "year_version_code", javaType = String.class),
        @Arg(column = "active_version_code", javaType = String.class),
        @Arg(column = "subject_id", javaType = Long.class),
        @Arg(column = "stable_subject_id", javaType = Long.class),
        @Arg(column = "content_revision", javaType = Long.class),
        @Arg(column = "subject_code", javaType = String.class),
        @Arg(column = "category", javaType = String.class),
        @Arg(column = "direction", javaType = String.class),
        @Arg(column = "has_children", javaType = int.class)
    })
    List<SubjectFact> query(@Param("scope") PeriodBusinessScope scope, @Param("year") int year,
        @Param("fixedCodes") List<String> fixedCodes, @Param("profitLossDirection") String profitLossDirection);

    record SubjectFact(String yearVersionCode, String activeVersionCode, Long subjectId, Long stableSubjectId,
                       Long contentRevision, String subjectCode, String category, String direction, int hasChildren) { }

    @Select("""
        <script>
        <bind name="subject" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_subject')"/>
        SELECT subject_code AS subjectCode, parent_code AS parentCode
          FROM `${scope.getTable(subject)}`
         WHERE year=#{year} AND version_code=#{version} AND BINARY version_code=BINARY #{version}
           AND subject_code=#{code} AND BINARY subject_code=BINARY #{code}
         LIMIT 2
        </script>
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    List<ParentLink> queryParent(@Param("scope") PeriodBusinessScope scope, @Param("year") int year,
        @Param("version") String version, @Param("code") String code);

    record ParentLink(String subjectCode, String parentCode) { }
}
