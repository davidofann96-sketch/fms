package com.fms.subject;

import com.fms.auxiliary.AuxiliaryManagementAccessService;
import com.fms.auxiliary.AuxiliaryManagementAccessService.SqlOperation;
import com.fms.tenant.TenantTableRouteService;
import com.fms.tenant.TenantTableRouteService.AccountingBusinessReadScope;
import com.fms.tenant.TenantTableRouteService.AccountingBusinessWriteScope;
import com.fms.tenant.TenantTableRouteService.AssetBusinessScope;
import com.fms.tenant.TenantTableRouteService.BusinessTableAccess;
import com.fms.tenant.TenantTableRouteService.ExternalAccountingBusinessReadScope;
import com.fms.tenant.TenantTableRouteService.FundBusinessScope;
import com.fms.tenant.TenantTableRouteService.PeriodBusinessScope;
import com.fms.tenant.TenantTableRouteService.SubjectViewScope;
import com.fms.tenant.TenantTableRouteService.SubjectVersionSummaryScope;
import com.fms.tenant.TenantTableRouteService.ReportReadScope;
import com.fms.tenant.TenantTableRouteService.ReportWriteScope;
import com.fms.tenant.TenantTableRouteService.SystemReportTemplateWriteScope;
import com.fms.tenant.TenantTableRouteService.SubjectContentWriteScope;
import com.fms.tenant.TenantTableRouteService.SubjectInitializationScope;
import com.fms.tenant.TenantTableRouteService.SubjectReferenceReadScope;
import com.fms.tenant.TenantTableRouteService.SubjectVersionManageScope;
import com.fms.tenant.TenantTableRouteService.SystemSubjectPresetScope;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantService.ProvisioningContext;
import java.util.List;
import java.util.function.Supplier;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Result;
import org.apache.ibatis.annotations.Results;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import org.apache.ibatis.annotations.Delete;
import lombok.Getter;
import lombok.Setter;

/** 企业科目目标表的只读映射，等待表组迁移与权威切换。 */
@Mapper
public interface AccountingSubjectMapper {
    default List<AuxiliarySubjectFact> findAuxiliaryVersionSubjects(
        AuxiliaryManagementAccessService.Access scope, String versionCode) {
        if (scope == null || versionCode == null || versionCode.isBlank()) {
            throw new IllegalArgumentException("辅助规则科目年度读取参数无效");
        }
        return scope.execute(SqlOperation.SUBJECT_SELECT,
            () -> queryAuxiliaryVersionSubjects(scope, versionCode));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT year, version_code, subject_code, subject_name, category, stable_subject_id,
               parent_code, level, enabled, leaf
        FROM `${scope.accountingSubjectTable}`
        WHERE BINARY version_code=BINARY #{versionCode}
        ORDER BY year, BINARY subject_code
        """)
    @ConstructorArgs({@Arg(column = "year", javaType = int.class),
        @Arg(column = "version_code", javaType = String.class),
        @Arg(column = "subject_code", javaType = String.class),
        @Arg(column = "subject_name", javaType = String.class),
        @Arg(column = "category", javaType = String.class),
        @Arg(column = "stable_subject_id", javaType = Long.class),
        @Arg(column = "parent_code", javaType = String.class),
        @Arg(column = "level", javaType = Integer.class),
        @Arg(column = "enabled", javaType = Integer.class),
        @Arg(column = "leaf", javaType = Integer.class)})
    List<AuxiliarySubjectFact> queryAuxiliaryVersionSubjects(
        @Param("scope") AuxiliaryManagementAccessService.Access scope,
        @Param("versionCode") String versionCode);

    record AuxiliarySubjectFact(int year, String versionCode, String subjectCode,
        String subjectName, String category, Long stableSubjectId, String parentCode,
        Integer level, Integer enabled, Integer leaf) {
        public AuxiliarySubjectFact(int year, String versionCode, String subjectCode,
            String subjectName, String category) {
            this(year, versionCode, subjectCode, subjectName, category, null, null, null, null, null);
        }
    }

    /** 模板采用同时核对企业实际行及其显式04来源身份，不按科目编码推定承接。 */
    record AuxiliaryTemplateLineage(Long subjectId, Long stableSubjectId, int year, String versionCode,
        String subjectCode, String sourceTemplateCode, String sourceTemplateVersion, Long contentRevision,
        Long inheritedFromSubjectId, Long inheritedFromRevision, Long generatedByUserId) { }

    String AUXILIARY_TEMPLATE_LINEAGE_COLUMNS = """
        subject_id, stable_subject_id, year, version_code, subject_code,
        source_template_code, source_template_version, content_revision, inherited_from_subject_id,
        inherited_from_revision, generated_by_user_id
        """;

    default List<AuxiliaryTemplateLineage> findAuxiliaryTemplateLineage(AuxiliaryManagementAccessService.Access scope,
        int year, String versionCode) {
        if (scope == null || year <= 0 || versionCode == null || versionCode.isBlank()) {
            throw new TenantLifecycleFenceException("辅助规则模板缺少目标科目年度及版本");
        }
        return scope.execute(SqlOperation.SUBJECT_SELECT, () -> queryAuxiliaryTemplateLineage(scope, year, versionCode));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("SELECT " + AUXILIARY_TEMPLATE_LINEAGE_COLUMNS + """
        FROM `${scope.accountingSubjectTable}`
        WHERE year=#{year} AND version_code=#{versionCode} AND BINARY version_code=BINARY #{versionCode}
          AND (source_template_code IS NOT NULL OR source_template_version IS NOT NULL)
        ORDER BY BINARY subject_code
        """)
    @ConstructorArgs({@Arg(column = "subject_id", javaType = Long.class),
        @Arg(column = "stable_subject_id", javaType = Long.class), @Arg(column = "year", javaType = int.class),
        @Arg(column = "version_code", javaType = String.class), @Arg(column = "subject_code", javaType = String.class),
        @Arg(column = "source_template_code", javaType = String.class),
        @Arg(column = "source_template_version", javaType = String.class), @Arg(column = "content_revision", javaType = Long.class),
        @Arg(column = "inherited_from_subject_id", javaType = Long.class), @Arg(column = "inherited_from_revision", javaType = Long.class),
        @Arg(column = "generated_by_user_id", javaType = Long.class)})
    List<AuxiliaryTemplateLineage> queryAuxiliaryTemplateLineage(
        @Param("scope") AuxiliaryManagementAccessService.Access scope, @Param("year") int year,
        @Param("versionCode") String versionCode);

    default List<AuxiliaryTemplateLineage> findAuxiliaryGroupCopyLineage(AuxiliaryManagementAccessService.Access scope,
        int year, String versionCode, List<Long> stableSubjectIds) {
        if (scope == null || year <= 0 || versionCode == null || versionCode.isBlank()
            || stableSubjectIds == null || stableSubjectIds.isEmpty() || stableSubjectIds.size() > 256
            || stableSubjectIds.stream().anyMatch(id -> id == null || id <= 0)) {
            throw new TenantLifecycleFenceException("复制辅助规则缺少可信科目组成员范围");
        }
        return scope.execute(SqlOperation.SUBJECT_SELECT,
            () -> queryAuxiliaryGroupCopyLineage(scope, year, versionCode, stableSubjectIds));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("<script>SELECT " + AUXILIARY_TEMPLATE_LINEAGE_COLUMNS + """
        FROM `${scope.accountingSubjectTable}`
        WHERE year=#{year} AND version_code=#{versionCode} AND BINARY version_code=BINARY #{versionCode}
          AND stable_subject_id IN
        <foreach item="id" collection="stableSubjectIds" open="(" separator="," close=")">#{id}</foreach>
        </script>
        """)
    @ConstructorArgs({@Arg(column = "subject_id", javaType = Long.class),
        @Arg(column = "stable_subject_id", javaType = Long.class), @Arg(column = "year", javaType = int.class),
        @Arg(column = "version_code", javaType = String.class), @Arg(column = "subject_code", javaType = String.class),
        @Arg(column = "source_template_code", javaType = String.class),
        @Arg(column = "source_template_version", javaType = String.class), @Arg(column = "content_revision", javaType = Long.class),
        @Arg(column = "inherited_from_subject_id", javaType = Long.class),
        @Arg(column = "inherited_from_revision", javaType = Long.class), @Arg(column = "generated_by_user_id", javaType = Long.class)})
    List<AuxiliaryTemplateLineage> queryAuxiliaryGroupCopyLineage(
        @Param("scope") AuxiliaryManagementAccessService.Access scope, @Param("year") int year,
        @Param("versionCode") String versionCode, @Param("stableSubjectIds") List<Long> stableSubjectIds);

    default List<AuxiliaryTemplateLineage> findAuxiliaryTemplateParents(AuxiliaryManagementAccessService.Access scope,
        List<Long> subjectIds) {
        if (scope == null || subjectIds == null || subjectIds.isEmpty() || subjectIds.size() > 256
            || subjectIds.stream().anyMatch(id -> id == null || id <= 0)) {
            throw new TenantLifecycleFenceException("辅助规则模板缺少有效的科目承接身份");
        }
        return scope.execute(SqlOperation.SUBJECT_SELECT, () -> queryAuxiliaryTemplateParents(scope, subjectIds));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("<script>SELECT " + AUXILIARY_TEMPLATE_LINEAGE_COLUMNS + """
        FROM `${scope.accountingSubjectTable}` WHERE subject_id IN
        <foreach item="id" collection="subjectIds" open="(" separator="," close=")">#{id}</foreach>
        </script>
        """)
    @ConstructorArgs({@Arg(column = "subject_id", javaType = Long.class),
        @Arg(column = "stable_subject_id", javaType = Long.class), @Arg(column = "year", javaType = int.class),
        @Arg(column = "version_code", javaType = String.class), @Arg(column = "subject_code", javaType = String.class),
        @Arg(column = "source_template_code", javaType = String.class),
        @Arg(column = "source_template_version", javaType = String.class), @Arg(column = "content_revision", javaType = Long.class),
        @Arg(column = "inherited_from_subject_id", javaType = Long.class), @Arg(column = "inherited_from_revision", javaType = Long.class),
        @Arg(column = "generated_by_user_id", javaType = Long.class)})
    List<AuxiliaryTemplateLineage> queryAuxiliaryTemplateParents(
        @Param("scope") AuxiliaryManagementAccessService.Access scope, @Param("subjectIds") List<Long> subjectIds);

    default List<AuxiliarySubjectFact> findReferenceScopeSubjects(SubjectReferenceReadScope scope, int year,
        String versionCode) {
        return withSubjectReferenceRead(scope, () -> queryReferenceScopeSubjects(scope, year, versionCode),
            BusinessTableAccess.select("accounting_subject"));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT year, version_code, subject_code, subject_name, category, stable_subject_id,
               parent_code, level, enabled, leaf
        FROM `${scope.accountingSubjectTable}`
        WHERE year=#{year} AND BINARY version_code=BINARY #{versionCode}
        ORDER BY BINARY subject_code
        """)
    @ConstructorArgs({@Arg(column = "year", javaType = int.class),
        @Arg(column = "version_code", javaType = String.class),
        @Arg(column = "subject_code", javaType = String.class),
        @Arg(column = "subject_name", javaType = String.class),
        @Arg(column = "category", javaType = String.class),
        @Arg(column = "stable_subject_id", javaType = Long.class),
        @Arg(column = "parent_code", javaType = String.class),
        @Arg(column = "level", javaType = Integer.class),
        @Arg(column = "enabled", javaType = Integer.class),
        @Arg(column = "leaf", javaType = Integer.class)})
    List<AuxiliarySubjectFact> queryReferenceScopeSubjects(@Param("scope") SubjectReferenceReadScope scope,
        @Param("year") int year, @Param("versionCode") String versionCode);

    /** C专用科目事实；包含父版本实存计数，避免INNER JOIN隐藏孤儿科目行。 */
    record ReportTemplateSubjectFact(int year, String versionCode, String subjectCode, String parentCode,
        String subjectName, String category, String direction, int level, int enabled, int leaf,
        long versionIdentityCount) { }

    default List<ReportTemplateSubjectFact> findReportTemplateSubjects(
        ReportWriteScope scope, int year, String versionCode) {
        if (scope == null || year <= 0 || versionCode == null || versionCode.isBlank()) {
            throw new IllegalArgumentException("企业报表模板科目事实读取参数无效");
        }
        return withReportWriteSelect(scope, () -> queryReportTemplateSubjects(scope, year, versionCode),
            BusinessTableAccess.select("accounting_subject"),
            BusinessTableAccess.select("accounting_subject_version"));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="subjectAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_subject')"/>
        <bind name="versionAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_subject_version')"/>
        SELECT s.year, s.version_code AS versionCode, s.subject_code AS subjectCode,
          s.parent_code AS parentCode, s.subject_name AS subjectName, s.category, s.direction,
          s.level, s.enabled, s.leaf,
          (SELECT COUNT(*) FROM `${scope.getTable(versionAccess)}` v
           WHERE BINARY v.version_code=BINARY s.version_code) AS versionIdentityCount
        FROM `${scope.getTable(subjectAccess)}` s
        WHERE s.year=#{year} AND BINARY s.version_code=BINARY #{versionCode}
        ORDER BY BINARY s.subject_code
        </script>
        """)
    @ConstructorArgs({@Arg(column="year", javaType=int.class), @Arg(column="versionCode", javaType=String.class),
        @Arg(column="subjectCode", javaType=String.class), @Arg(column="parentCode", javaType=String.class),
        @Arg(column="subjectName", javaType=String.class), @Arg(column="category", javaType=String.class),
        @Arg(column="direction", javaType=String.class), @Arg(column="level", javaType=int.class),
        @Arg(column="enabled", javaType=int.class), @Arg(column="leaf", javaType=int.class),
        @Arg(column="versionIdentityCount", javaType=long.class)})
    List<ReportTemplateSubjectFact> queryReportTemplateSubjects(
        @Param("scope") ReportWriteScope scope, @Param("year") int year,
        @Param("versionCode") String versionCode);

    default List<ReportTemplateSubjectFact> findSystemReportTemplateSubjects(
        SystemReportTemplateWriteScope scope, int year, String versionCode) {
        if (scope == null || year <= 0 || versionCode == null || versionCode.isBlank()) {
            throw new IllegalArgumentException("公共报表模板科目事实读取参数无效");
        }
        scope.beforeSql();
        try {
            SystemReportTemplateWriteScope.requireForSql(scope,
                BusinessTableAccess.select("system_accounting_subject_template"),
                BusinessTableAccess.select("platform_system_subject_version"));
            return querySystemReportTemplateSubjects(scope, year, versionCode);
        } finally { scope.afterSql(); }
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="subjectAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('system_accounting_subject_template')"/>
        <bind name="versionAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('platform_system_subject_version')"/>
        SELECT s.year, s.version_code AS versionCode, s.subject_code AS subjectCode,
          s.parent_code AS parentCode, s.subject_name AS subjectName, s.category, s.direction,
          s.level, s.enabled, s.leaf,
          (SELECT COUNT(*) FROM `${scope.getTable(versionAccess)}` v
           WHERE v.year=s.year AND BINARY v.version_code=BINARY s.version_code) AS versionIdentityCount
        FROM `${scope.getTable(subjectAccess)}` s
        WHERE s.year=#{year} AND BINARY s.version_code=BINARY #{versionCode}
        ORDER BY BINARY s.subject_code
        </script>
        """)
    @ConstructorArgs({@Arg(column="year", javaType=int.class), @Arg(column="versionCode", javaType=String.class),
        @Arg(column="subjectCode", javaType=String.class), @Arg(column="parentCode", javaType=String.class),
        @Arg(column="subjectName", javaType=String.class), @Arg(column="category", javaType=String.class),
        @Arg(column="direction", javaType=String.class), @Arg(column="level", javaType=int.class),
        @Arg(column="enabled", javaType=int.class), @Arg(column="leaf", javaType=int.class),
        @Arg(column="versionIdentityCount", javaType=long.class)})
    List<ReportTemplateSubjectFact> querySystemReportTemplateSubjects(
        @Param("scope") SystemReportTemplateWriteScope scope, @Param("year") int year,
        @Param("versionCode") String versionCode);

    private static <T> T withSubjectContentWrite(SubjectContentWriteScope scope, Supplier<T> query,
        BusinessTableAccess... access) {
        if (scope == null) throw new TenantLifecycleFenceException("科目内容写入作用域无效");
        scope.beforeSql();
        boolean claimed = false;
        Throwable failure = null;
        try {
            SubjectContentWriteScope.requireForSql(scope, access);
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

    private static <T> T withSubjectInitialization(SubjectInitializationScope scope, Supplier<T> query,
        BusinessTableAccess... access) {
        if (scope == null) throw new TenantLifecycleFenceException("科目创建初始化作用域无效");
        scope.beforeSql();
        boolean claimed = false;
        Throwable failure = null;
        try {
            SubjectInitializationScope.requireForSql(scope, access);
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

    private static <T> T withSubjectPresetSource(SubjectInitializationScope scope, Supplier<T> query,
        BusinessTableAccess... access) {
        if (scope == null) throw new TenantLifecycleFenceException("科目预置来源作用域无效");
        scope.beforeSql();
        boolean claimed = false;
        Throwable failure = null;
        try {
            SubjectInitializationScope.requireForPresetSourceSql(scope, access);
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

    private static <T> T withSubjectPresetSource(SubjectVersionManageScope scope, Supplier<T> query,
        BusinessTableAccess... access) {
        if (scope == null) throw new TenantLifecycleFenceException("科目预置来源作用域无效");
        scope.beforeSql();
        boolean claimed = false;
        Throwable failure = null;
        try {
            SubjectVersionManageScope.requireForPresetSourceSql(scope, access);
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

    private static <T> T withSystemSubjectPreset(SystemSubjectPresetScope scope, Supplier<T> query,
        BusinessTableAccess... access) {
        if (scope == null) throw new TenantLifecycleFenceException("系统科目预置作用域无效");
        scope.beforeSql();
        boolean claimed = false;
        Throwable failure = null;
        try {
            SystemSubjectPresetScope.requireForSql(scope, access);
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

    private static <T> T withSubjectReferenceRead(SubjectReferenceReadScope scope, Supplier<T> query,
        BusinessTableAccess... access) {
        if (scope == null) throw new TenantLifecycleFenceException("科目引用只读作用域无效");
        scope.beforeSql();
        boolean claimed = false;
        Throwable failure = null;
        try {
            SubjectReferenceReadScope.requireForSql(scope, access);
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

    default List<SubjectReferenceSourceRow> findSubjectReferenceSources(SubjectReferenceReadScope scope,
        int year, String versionCode) {
        return withSubjectReferenceRead(scope, () -> querySubjectReferenceSources(scope, year, versionCode),
            BusinessTableAccess.select("accounting_subject"),
            BusinessTableAccess.select("accounting_period"),
            BusinessTableAccess.select("voucher"), BusinessTableAccess.select("voucher_entry"),
            BusinessTableAccess.select("initial_balance"), BusinessTableAccess.select("initial_balance_detail"),
            BusinessTableAccess.select("initial_balance_year_state"),
            BusinessTableAccess.select("initial_balance_combo"), BusinessTableAccess.select("initial_balance_combo_value"),
            BusinessTableAccess.select("voucher_entry_template"),
            BusinessTableAccess.select("voucher_entry_template_line"),
            BusinessTableAccess.select("voucher_template"), BusinessTableAccess.select("voucher_generation_snapshot"),
            BusinessTableAccess.select("fund_voucher_rule"), BusinessTableAccess.select("accounting_period_rule"),
            BusinessTableAccess.select("asset_category"), BusinessTableAccess.select("depreciation_batch"),
            BusinessTableAccess.select("depreciation_record"), BusinessTableAccess.select("fund_account"),
            BusinessTableAccess.select("auxiliary_rule"), BusinessTableAccess.select("report_template"),
            BusinessTableAccess.select("report_template_line"),
            BusinessTableAccess.select("report_template_version"),
            BusinessTableAccess.select("financial_report_snapshot"));
    }

    @Getter
    @Setter
    class SubjectReferenceSourceRow {
        private String maintenanceUse;
        private String referenceType;
        private String referenceStatus;
        private String versionCode;
        private String businessYear;
        private String periodId;
        private String subjectValue;
        private String rawJson;
        private String matchMode;
        private String versionBinding;
        private String periodStatus;
        private String details;
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Results({
        @Result(column = "maintenanceUse", property = "maintenanceUse"),
        @Result(column = "referenceType", property = "referenceType"),
        @Result(column = "referenceStatus", property = "referenceStatus"),
        @Result(column = "versionCode", property = "versionCode"),
        @Result(column = "businessYear", property = "businessYear"),
        @Result(column = "periodId", property = "periodId"),
        @Result(column = "subjectValue", property = "subjectValue"),
        @Result(column = "rawJson", property = "rawJson"),
        @Result(column = "matchMode", property = "matchMode"),
        @Result(column = "versionBinding", property = "versionBinding"),
        @Result(column = "periodStatus", property = "periodStatus"),
        @Result(column = "details", property = "details")
    })
    @Select("""
        <script>
        SELECT '凭证分录' AS referenceType, v.status AS referenceStatus, v.version_code AS versionCode,
               CAST(v.year AS CHAR) AS businessYear, CONVERT(v.period_id USING utf8mb4) AS periodId,
               e.subject_code AS subjectValue, CAST(NULL AS CHAR) AS rawJson, 'EXACT' AS matchMode,
               '0' AS versionBinding, p.status AS periodStatus, CAST(NULL AS CHAR) AS details,
               CASE WHEN v.status IN ('已记账','已作废') THEN 'HISTORY' WHEN v.status IN ('草稿','待复核','已审核') THEN 'CURRENT_VOUCHER' ELSE 'UNKNOWN' END AS maintenanceUse
        FROM `${scope.getTable('voucher')}` v
        JOIN `${scope.getTable('voucher_entry')}` e ON e.voucher_id=v.voucher_id
        LEFT JOIN `${scope.getTable('accounting_period')}` p
          ON p.id=v.period_id AND p.year=v.year AND p.month=v.month
        WHERE <if test="year > 0">v.year=#{year} AND </if>BINARY v.version_code=BINARY #{versionCode}
        UNION ALL
        SELECT '凭证版本绑定', v.status, v.version_code, CAST(v.year AS CHAR),
               CONVERT(v.period_id USING utf8mb4), NULL, NULL, 'BINDING', '1', p.status, NULL,
               CASE WHEN v.status IN ('已记账','已作废') THEN 'HISTORY'
                    WHEN v.status IN ('草稿','待复核','已审核') THEN 'CURRENT_VOUCHER' ELSE 'UNKNOWN' END
        FROM `${scope.getTable('voucher')}` v
        LEFT JOIN `${scope.getTable('accounting_period')}` p
          ON p.id=v.period_id AND p.year=v.year AND p.month=v.month
        WHERE <if test="year > 0">v.year=#{year} AND </if>BINARY v.version_code=BINARY #{versionCode}
        UNION ALL
        SELECT '__完整性失败__', NULL, v.version_code, CAST(v.year AS CHAR),
               CONVERT(v.period_id USING utf8mb4), NULL, NULL, 'INTEGRITY_ERROR', '0', p.status,
               '凭证主档缺少科目版本绑定',
               'UNKNOWN'
        FROM `${scope.getTable('voucher')}` v
        LEFT JOIN `${scope.getTable('accounting_period')}` p
          ON p.id=v.period_id AND p.year=v.year AND p.month=v.month
        WHERE <if test="year > 0">v.year=#{year} AND </if>(v.version_code IS NULL OR CHAR_LENGTH(v.version_code)=0)
          AND EXISTS (SELECT 1 FROM `${scope.getTable('voucher_entry')}` e WHERE e.voucher_id=v.voucher_id)
        UNION ALL
        SELECT '__完整性失败__', NULL, NULL, NULL, NULL, NULL, NULL, 'INTEGRITY_ERROR', '0', NULL,
               '凭证分录找不到同企业凭证主档',
               'UNKNOWN'
        FROM `${scope.getTable('voucher_entry')}` e
        LEFT JOIN `${scope.getTable('voucher')}` v ON v.voucher_id=e.voucher_id
        WHERE v.voucher_id IS NULL
        UNION ALL
        SELECT '期初余额', CAST(NULL AS CHAR), b.version_code, CAST(b.year AS CHAR),
               CONVERT(b.period_id USING utf8mb4), b.subject_code, NULL, 'EXACT', '0', p.status, NULL,
               CASE WHEN ys.sealed=1 THEN 'HISTORY' WHEN ys.year IS NULL OR ys.sealed=0 THEN 'CURRENT_INPUT' ELSE 'UNKNOWN' END
        FROM `${scope.getTable('initial_balance')}` b
        LEFT JOIN `${scope.getTable('initial_balance_year_state')}` ys ON ys.year=b.year
        LEFT JOIN `${scope.getTable('accounting_period')}` p ON p.id=b.period_id AND p.year=b.year
        WHERE <if test="year > 0">b.year=#{year} AND </if>BINARY b.version_code=BINARY #{versionCode}
        UNION ALL
        SELECT '期初版本绑定', NULL, b.version_code, CAST(b.year AS CHAR),
               CONVERT(b.period_id USING utf8mb4), NULL, NULL, 'BINDING', '1', p.status, NULL,
               CASE WHEN ys.sealed=1 THEN 'HISTORY' WHEN ys.year IS NULL OR ys.sealed=0 THEN 'CURRENT_INPUT' ELSE 'UNKNOWN' END
        FROM `${scope.getTable('initial_balance')}` b
        LEFT JOIN `${scope.getTable('initial_balance_year_state')}` ys ON ys.year=b.year
        LEFT JOIN `${scope.getTable('accounting_period')}` p ON p.id=b.period_id AND p.year=b.year
        WHERE <if test="year > 0">b.year=#{year} AND </if>BINARY b.version_code=BINARY #{versionCode}
        UNION ALL
        SELECT '__完整性失败__', NULL, b.version_code, CAST(b.year AS CHAR),
               CONVERT(b.period_id USING utf8mb4), NULL, NULL, 'INTEGRITY_ERROR', '0', p.status,
               '期初主档缺少科目版本绑定',
               'UNKNOWN'
        FROM `${scope.getTable('initial_balance')}` b
        LEFT JOIN `${scope.getTable('accounting_period')}` p ON p.id=b.period_id AND p.year=b.year
        WHERE <if test="year > 0">b.year=#{year} AND </if>(b.version_code IS NULL OR CHAR_LENGTH(b.version_code)=0)
        UNION ALL
        SELECT '__完整性失败__', NULL, NULL, CAST(d.year AS CHAR), CONVERT(d.period_id USING utf8mb4),
               NULL, NULL, 'INTEGRITY_ERROR', '0', p.status, '期初明细找不到自然键主档',
               'UNKNOWN'
        FROM `${scope.getTable('initial_balance_detail')}` d
        LEFT JOIN `${scope.getTable('initial_balance')}` b
          ON b.year=d.year AND b.period_id=d.period_id AND BINARY b.subject_code=BINARY d.subject_code
        LEFT JOIN `${scope.getTable('accounting_period')}` p ON p.id=d.period_id AND p.year=d.year
        WHERE b.subject_code IS NULL
        UNION ALL
        SELECT '__完整性失败__', NULL, NULL, CAST(c.year AS CHAR), NULL, NULL, NULL,
               'INTEGRITY_ERROR', '0', NULL, '期初组合找不到同年度期间科目主档', 'UNKNOWN'
        FROM `${scope.getTable('initial_balance_combo')}` c
        LEFT JOIN `${scope.getTable('initial_balance')}` b
          ON b.year=c.year AND b.period_id=c.period_id AND BINARY b.subject_code=BINARY c.subject_code
        WHERE b.subject_code IS NULL
        UNION ALL
        SELECT '__完整性失败__', NULL, NULL, CAST(d.year AS CHAR), NULL, NULL, NULL,
               'INTEGRITY_ERROR', '0', NULL, '期初组合值找不到同年度期间科目组合', 'UNKNOWN'
        FROM `${scope.getTable('initial_balance_combo_value')}` d
        LEFT JOIN `${scope.getTable('initial_balance_combo')}` c
          ON c.year=d.year AND c.period_id=d.period_id AND BINARY c.subject_code=BINARY d.subject_code
          AND BINARY c.combination_key=BINARY d.combination_key
        WHERE c.combination_key IS NULL
        UNION ALL
        SELECT '手工分录模板', CAST(CONCAT('enabled=', t.enabled, ';archived=', t.archived) AS CHAR),
               t.version_code, CAST(t.year AS CHAR), NULL, l.subject_code, NULL, 'EXACT', '0', NULL, NULL,
               CASE WHEN t.archived=1 OR (t.archived=0 AND t.enabled=0) THEN 'HISTORY' WHEN t.archived=0 AND t.enabled=1 THEN 'CURRENT_INPUT' ELSE 'UNKNOWN' END
        FROM `${scope.getTable('voucher_entry_template')}` t
        JOIN `${scope.getTable('voucher_entry_template_line')}` l ON l.template_id=t.template_id
        WHERE <if test="year > 0">t.year=#{year} AND </if>BINARY t.version_code=BINARY #{versionCode}
        UNION ALL
        SELECT '手工分录模板版本绑定', CAST(CONCAT('enabled=', t.enabled, ';archived=', t.archived) AS CHAR),
               t.version_code, CAST(t.year AS CHAR), NULL, NULL, NULL, 'BINDING', '1', NULL, NULL,
               CASE WHEN t.archived=1 OR (t.archived=0 AND t.enabled=0) THEN 'HISTORY'
                    WHEN t.archived=0 AND t.enabled=1 THEN 'CURRENT_INPUT' ELSE 'UNKNOWN' END
        FROM `${scope.getTable('voucher_entry_template')}` t
        WHERE <if test="year > 0">t.year=#{year} AND </if>BINARY t.version_code=BINARY #{versionCode}
        UNION ALL
        SELECT '__完整性失败__', NULL, t.version_code, CAST(t.year AS CHAR), NULL, NULL, NULL,
               'INTEGRITY_ERROR', '0', NULL, '手工分录模板缺少科目版本绑定',
               'UNKNOWN'
        FROM `${scope.getTable('voucher_entry_template')}` t
        WHERE <if test="year > 0">t.year=#{year} AND </if>(t.version_code IS NULL OR CHAR_LENGTH(t.version_code)=0)
          AND EXISTS (
              SELECT 1 FROM `${scope.getTable('voucher_entry_template_line')}` l
              WHERE l.template_id=t.template_id
          )
        UNION ALL
        SELECT '__完整性失败__', NULL, NULL, NULL, NULL, NULL, NULL, 'INTEGRITY_ERROR', '0', NULL,
               '手工分录模板行找不到模板主档',
               'UNKNOWN'
        FROM `${scope.getTable('voucher_entry_template_line')}` l
        LEFT JOIN `${scope.getTable('voucher_entry_template')}` t ON t.template_id=l.template_id
        WHERE t.template_id IS NULL
        UNION ALL
        SELECT '业务凭证模板', CAST(CONCAT('status=', t.status, ';archived=', t.archived) AS CHAR),
               NULL, NULL, NULL, NULL, CAST(t.subject_mapping AS CHAR CHARACTER SET utf8mb4),
               'VOUCHER_MAPPING', '0', NULL,
               CAST(JSON_OBJECT('businessModule', t.business_module, 'businessType', t.business_type,
                   'templateType', t.template_type, 'autoGenerateOnSave', t.auto_generate_on_save) AS CHAR),
               CASE WHEN t.archived=1 OR (t.archived=0 AND t.status=0) THEN 'HISTORY' WHEN t.archived=0 AND t.status=1 THEN 'CURRENT_INPUT' ELSE 'UNKNOWN' END
        FROM `${scope.getTable('voucher_template')}` t
        UNION ALL
        SELECT '生成时凭证模板快照', v.status, v.version_code, CAST(v.year AS CHAR),
               CONVERT(v.period_id USING utf8mb4), NULL,
               CAST(s.template_snapshot AS CHAR CHARACTER SET utf8mb4), 'VOUCHER_SNAPSHOT', '0', p.status,
               CAST(s.template_source_kind AS CHAR),
               'HISTORY'
        FROM `${scope.getTable('voucher_generation_snapshot')}` s
        LEFT JOIN `${scope.getTable('voucher')}` v ON v.voucher_id=s.voucher_id
        LEFT JOIN `${scope.getTable('accounting_period')}` p
          ON p.id=v.period_id AND p.year=v.year AND p.month=v.month
        WHERE <if test="year > 0">v.year=#{year} AND </if>BINARY v.version_code=BINARY #{versionCode}
        UNION ALL
        SELECT '__完整性失败__', NULL, NULL, NULL, NULL, NULL, NULL, 'INTEGRITY_ERROR', '0', NULL,
               '凭证生成快照找不到同企业凭证主档',
               'UNKNOWN'
        FROM `${scope.getTable('voucher_generation_snapshot')}` s
        LEFT JOIN `${scope.getTable('voucher')}` v ON v.voucher_id=s.voucher_id
        WHERE v.voucher_id IS NULL
        UNION ALL
        SELECT '资金制证规则', CAST(CONCAT('enabled=', r.enabled, ';automatic=', r.automatic,
                   ';start=', COALESCE(r.effective_start, 'NULL'), ';end=', COALESCE(r.effective_end, 'NULL')) AS CHAR),
               NULL, NULL, NULL, r.counterpart_subject_code, NULL, 'EXACT', '0', NULL,
               CAST(JSON_OBJECT('accountCode', r.account_code, 'direction', r.direction,
                   'settlementMethodCode', r.settlement_method_code, 'counterpartyKeyword', r.counterparty_keyword,
                   'summaryKeyword', r.summary_keyword, 'minAmount', r.min_amount, 'maxAmount', r.max_amount,
                   'priority', r.priority) AS CHAR),
               CASE r.enabled WHEN 1 THEN 'CURRENT_INPUT' WHEN 0 THEN 'HISTORY' ELSE 'UNKNOWN' END
        FROM `${scope.getTable('fund_voucher_rule')}` r
        UNION ALL
        SELECT '期间结转规则', CAST(CONCAT('enabled=', r.enabled, ';frequency=', r.frequency,
                   ';voucherMode=', COALESCE(r.carry_forward_voucher_mode, 'UNKNOWN')) AS CHAR),
               NULL, NULL, NULL, CONVERT(r.target_subject_code USING utf8mb4), NULL, 'EXACT', '0', NULL,
               CAST(JSON_OBJECT('ruleCode', CONVERT(r.rule_code USING utf8mb4), 'direction', r.direction) AS CHAR),
               CASE r.enabled WHEN 1 THEN 'CURRENT_INPUT' WHEN 0 THEN 'HISTORY' ELSE 'UNKNOWN' END
        FROM `${scope.getTable('accounting_period_rule')}` r
        UNION ALL
        SELECT '资产类别资产科目', CAST(a.status AS CHAR), NULL, NULL, NULL,
               CONVERT(a.asset_subject_code USING utf8mb4), NULL, 'EXACT', '0', NULL, NULL,
               CASE a.status WHEN 1 THEN 'CURRENT_INPUT' WHEN 0 THEN 'HISTORY' ELSE 'UNKNOWN' END
        FROM `${scope.getTable('asset_category')}` a
        UNION ALL
        SELECT '资产类别累计折旧科目', CAST(a.status AS CHAR), NULL, NULL, NULL,
               CONVERT(a.accumulated_depreciation_subject_code USING utf8mb4), NULL, 'EXACT', '0', NULL, NULL,
               CASE a.status WHEN 1 THEN 'CURRENT_INPUT' WHEN 0 THEN 'HISTORY' ELSE 'UNKNOWN' END
        FROM `${scope.getTable('asset_category')}` a
        UNION ALL
        SELECT '资产类别减值科目', CAST(a.status AS CHAR), NULL, NULL, NULL,
               CONVERT(a.impairment_subject_code USING utf8mb4), NULL, 'EXACT', '0', NULL, NULL,
               CASE a.status WHEN 1 THEN 'CURRENT_INPUT' WHEN 0 THEN 'HISTORY' ELSE 'UNKNOWN' END
        FROM `${scope.getTable('asset_category')}` a
        UNION ALL
        SELECT '折旧费用科目', b.status, NULL, CAST(b.accounting_year AS CHAR), NULL,
               CONVERT(d.expense_subject_code USING utf8mb4), NULL, 'EXACT', '0', p.status,
               CAST(CONCAT('month=', b.accounting_month) AS CHAR),
               CASE WHEN v.status IN ('已记账','已作废') THEN 'HISTORY' WHEN v.status IN ('草稿','待复核','已审核') THEN 'CURRENT_INPUT' ELSE 'UNKNOWN' END
        FROM `${scope.getTable('depreciation_record')}` d
        JOIN `${scope.getTable('depreciation_batch')}` b ON b.id=d.batch_id
        LEFT JOIN `${scope.getTable('voucher')}` v ON v.voucher_id=b.voucher_id AND v.year=b.accounting_year AND v.month=b.accounting_month
        LEFT JOIN `${scope.getTable('accounting_period')}` p
          ON p.year=b.accounting_year AND p.month=b.accounting_month
        UNION ALL
        SELECT '__完整性失败__', NULL, NULL, NULL, NULL, NULL, NULL, 'INTEGRITY_ERROR', '0', NULL,
               '折旧明细找不到批次主档',
               'UNKNOWN'
        FROM `${scope.getTable('depreciation_record')}` d
        LEFT JOIN `${scope.getTable('depreciation_batch')}` b ON b.id=d.batch_id
        WHERE b.id IS NULL
        UNION ALL
        SELECT '资金账户关联科目', CAST(a.enabled AS CHAR), NULL, NULL, NULL,
               CONVERT(a.subject_code USING utf8mb4), NULL, 'EXACT', '0', NULL, NULL,
               CASE a.enabled WHEN 1 THEN 'CURRENT_INPUT' WHEN 0 THEN 'HISTORY' ELSE 'UNKNOWN' END
        FROM `${scope.getTable('fund_account')}` a
        UNION ALL
        SELECT '辅助核算规则范围', CAST(r.status AS CHAR), r.version_code, NULL, NULL,
               r.subject_scope, CAST(r.applicable_businesses_json AS CHAR CHARACTER SET utf8mb4),
               'AUXILIARY_SCOPE', '0', NULL,
               CAST(CONCAT('required=', r.required_code, ';allowMulti=', r.allow_multi) AS CHAR),
               CASE r.status WHEN '启用' THEN 'CURRENT_RULE' WHEN '停用' THEN 'HISTORY' ELSE 'UNKNOWN' END
        FROM `${scope.getTable('auxiliary_rule')}` r
        WHERE BINARY r.version_code=BINARY #{versionCode} AND r.rule_definition_json IS NULL
          AND r.rule_name_n1_version IS NULL
        UNION ALL
        SELECT '__完整性失败__', NULL, r.version_code, NULL, NULL, NULL, NULL,
               'INTEGRITY_ERROR', '0', NULL, '辅助规则尚无已核实的完整科目范围', 'UNKNOWN'
        FROM `${scope.getTable('auxiliary_rule')}` r
        WHERE BINARY r.version_code=BINARY #{versionCode}
          AND r.rule_definition_json IS NULL AND r.rule_name_n1_version IS NOT NULL
        UNION ALL
        SELECT '辅助核算规则范围', CAST(r.status AS CHAR), r.version_code, NULL, NULL,
               CAST(r.rule_id AS CHAR), CAST(r.rule_definition_json AS CHAR CHARACTER SET utf8mb4),
               'AUXILIARY_DEFINITION', '0', NULL, CONVERT(r.rule_name USING utf8mb4),
               CASE WHEN BINARY r.status='启用' THEN 'CURRENT_RULE'
                    WHEN BINARY r.status IN ('停用','草稿','待校验') THEN 'HISTORY' ELSE 'UNKNOWN' END
        FROM `${scope.getTable('auxiliary_rule')}` r
        WHERE BINARY r.version_code=BINARY #{versionCode} AND r.rule_definition_json IS NOT NULL
        UNION ALL
        SELECT '辅助核算规则版本绑定', CAST(r.status AS CHAR), r.version_code, NULL, NULL,
               NULL, NULL, 'BINDING', '1', NULL, NULL,
               CASE r.status WHEN '启用' THEN 'CURRENT_RULE' WHEN '停用' THEN 'HISTORY' ELSE 'UNKNOWN' END
        FROM `${scope.getTable('auxiliary_rule')}` r
        WHERE BINARY r.version_code=BINARY #{versionCode}
        UNION ALL
        SELECT '__完整性失败__', CAST(r.status AS CHAR), r.version_code, NULL, NULL, NULL, NULL,
               'INTEGRITY_ERROR', '0', NULL, '辅助核算规则缺少科目版本绑定',
               'UNKNOWN'
        FROM `${scope.getTable('auxiliary_rule')}` r
        WHERE CHAR_LENGTH(r.version_code)=0
        UNION ALL
        SELECT '当前报表模板', CAST(CONCAT('enabled=', t.enabled, ';publish=', t.publish_status) AS CHAR),
               t.subject_version_code, NULL, NULL, NULL,
               CAST(CASE WHEN l.source_subject_mappings_json IS NOT NULL
                              AND JSON_TYPE(l.source_subject_mappings_json) NOT IN ('NULL', 'ARRAY')
                         THEN l.source_subject_mappings_json
                         WHEN JSON_TYPE(l.source_subject_mappings_json)='ARRAY'
                              AND JSON_LENGTH(l.source_subject_mappings_json) &gt; 0
                         THEN l.source_subject_mappings_json
                         WHEN (l.source_subjects_json IS NULL OR JSON_TYPE(l.source_subjects_json)='NULL')
                              AND JSON_TYPE(l.source_subject_mappings_json)='ARRAY'
                         THEN l.source_subject_mappings_json
                         WHEN l.source_subjects_json IS NULL OR JSON_TYPE(l.source_subjects_json)='NULL'
                         THEN NULL ELSE l.source_subjects_json END AS CHAR CHARACTER SET utf8mb4),
                CASE WHEN l.source_subject_mappings_json IS NOT NULL
                              AND JSON_TYPE(l.source_subject_mappings_json) NOT IN ('NULL', 'ARRAY')
                         THEN 'REPORT_CURRENT_MAPPING'
                     WHEN JSON_TYPE(l.source_subject_mappings_json)='ARRAY'
                              AND JSON_LENGTH(l.source_subject_mappings_json) &gt; 0
                         THEN 'REPORT_CURRENT_MAPPING'
                     WHEN (l.source_subjects_json IS NULL OR JSON_TYPE(l.source_subjects_json)='NULL')
                          AND JSON_TYPE(l.source_subject_mappings_json)='ARRAY'
                         THEN 'REPORT_CURRENT_MAPPING'
                     ELSE 'REPORT_CURRENT_SUBJECTS' END,
                '0', NULL,
                CAST(JSON_OBJECT('itemKey', l.item_key, 'itemType', l.item_type, 'formula', l.formula) AS CHAR),
               'CURRENT_REPORT'
        FROM `${scope.getTable('report_template')}` t
        JOIN `${scope.getTable('report_template_line')}` l ON l.template_code=t.template_code
        WHERE t.enabled=1 AND BINARY t.subject_version_code=BINARY #{versionCode}
        UNION ALL
        SELECT '__完整性失败__', CAST(CONCAT('enabled=', t.enabled, ';publish=', t.publish_status) AS CHAR),
               t.subject_version_code, NULL, NULL, NULL, NULL, 'INTEGRITY_ERROR', '0', NULL,
               CONCAT('当前报表模板缺少科目版本绑定：', t.template_code),
               'UNKNOWN'
        FROM `${scope.getTable('report_template')}` t
        WHERE t.enabled=1 AND (t.subject_version_code IS NULL OR CHAR_LENGTH(t.subject_version_code)=0)
          AND EXISTS (
              SELECT 1 FROM `${scope.getTable('report_template_line')}` l
              WHERE BINARY l.template_code=BINARY t.template_code
                AND (
                    (l.source_subject_mappings_json IS NOT NULL
                        AND JSON_TYPE(l.source_subject_mappings_json) NOT IN ('NULL', 'ARRAY'))
                    OR (JSON_TYPE(l.source_subject_mappings_json)='ARRAY'
                        AND JSON_LENGTH(l.source_subject_mappings_json) &gt; 0)
                    OR (l.source_subjects_json IS NOT NULL
                        AND JSON_TYPE(l.source_subjects_json) NOT IN ('NULL', 'ARRAY'))
                    OR (JSON_TYPE(l.source_subjects_json)='ARRAY'
                        AND JSON_LENGTH(l.source_subjects_json) &gt; 0)
                    OR (l.item_type='数据行'
                        AND (l.source_subject_mappings_json IS NULL OR JSON_TYPE(l.source_subject_mappings_json)='NULL')
                        AND (l.source_subjects_json IS NULL OR JSON_TYPE(l.source_subjects_json)='NULL'))
                )
          )
        UNION ALL
        SELECT '__完整性失败__', NULL, NULL, NULL, NULL, NULL, NULL, 'INTEGRITY_ERROR', '0', NULL,
               '报表模板行找不到模板主档',
               'UNKNOWN'
        FROM `${scope.getTable('report_template_line')}` l
        LEFT JOIN `${scope.getTable('report_template')}` t ON t.template_code=l.template_code
        WHERE t.template_code IS NULL
        UNION ALL
        SELECT '当前报表模板版本绑定', CAST(CONCAT('enabled=', t.enabled, ';publish=', t.publish_status) AS CHAR),
               t.subject_version_code, NULL, NULL, NULL, NULL, 'BINDING', '1', NULL, t.template_code,
               CASE t.enabled WHEN 1 THEN 'CURRENT_REPORT' WHEN 0 THEN 'HISTORY' ELSE 'UNKNOWN' END
        FROM `${scope.getTable('report_template')}` t
        WHERE BINARY t.subject_version_code=BINARY #{versionCode}
        UNION ALL
        SELECT '历史报表模板版本', CAST(CONCAT('state=', v.configuration_state, ';origin=', v.version_origin) AS CHAR),
               v.subject_version_code, NULL, NULL, NULL,
               CAST(v.lines_json AS CHAR CHARACTER SET utf8mb4), 'REPORT_HISTORY', '0', NULL,
               CONCAT(v.template_code, '/', v.version_code),
               'HISTORY'
        FROM `${scope.getTable('report_template_version')}` v
        WHERE BINARY v.subject_version_code=BINARY #{versionCode}
        UNION ALL
        SELECT '历史报表模板版本绑定', CAST(CONCAT('state=', v.configuration_state, ';origin=', v.version_origin) AS CHAR),
               v.subject_version_code, NULL, NULL, NULL, NULL, 'BINDING', '1', NULL,
               CONCAT(v.template_code, '/', v.version_code),
               CASE WHEN v.configuration_state='COMPLETE'
                      AND v.version_origin IN ('BUSINESS_SAVE', 'MIGRATION_BASELINE', 'LEGACY_IMPORT')
                    THEN 'HISTORY' ELSE 'UNKNOWN' END
        FROM `${scope.getTable('report_template_version')}` v
        WHERE BINARY v.subject_version_code=BINARY #{versionCode}
        UNION ALL
        SELECT '历史报表模板版本未绑定科目版本',
               CAST(CONCAT('state=', v.configuration_state, ';origin=', v.version_origin) AS CHAR),
               v.subject_version_code, NULL, NULL, NULL,
               CAST(v.lines_json AS CHAR CHARACTER SET utf8mb4), 'REPORT_HISTORY_UNKNOWN', '0', NULL,
               CONCAT(v.template_code, '/', v.version_code),
               'UNKNOWN'
        FROM `${scope.getTable('report_template_version')}` v
        WHERE v.subject_version_code IS NULL OR CHAR_LENGTH(v.subject_version_code)=0
        UNION ALL
        SELECT '正式报表快照版本绑定', s.status, v.subject_version_code, CAST(s.fiscal_year AS CHAR), NULL,
               NULL, NULL, 'BINDING', '1', NULL, s.snapshot_id, 'HISTORY'
        FROM `${scope.getTable('financial_report_snapshot')}` s
        JOIN `${scope.getTable('report_template_version')}` v
          ON v.template_code=s.template_code AND BINARY v.template_code=BINARY s.template_code
          AND v.version_code=s.template_version AND BINARY v.version_code=BINARY s.template_version
        WHERE <if test="year > 0">s.fiscal_year=#{year} AND </if>BINARY v.subject_version_code=BINARY #{versionCode}
          AND BINARY v.configuration_state='COMPLETE'
        UNION ALL
        SELECT '__完整性失败__', NULL, NULL, CAST(s.fiscal_year AS CHAR), NULL, NULL, NULL,
               'INTEGRITY_ERROR', '0', NULL, '正式报表快照缺少可信模板版本或科目版本绑定', 'UNKNOWN'
        FROM `${scope.getTable('financial_report_snapshot')}` s
        LEFT JOIN `${scope.getTable('report_template_version')}` v
          ON v.template_code=s.template_code AND BINARY v.template_code=BINARY s.template_code
          AND v.version_code=s.template_version AND BINARY v.version_code=BINARY s.template_version
        WHERE <if test="year > 0">s.fiscal_year=#{year} AND </if>(
            v.template_code IS NULL OR (
                (v.subject_version_code IS NULL OR TRIM(v.subject_version_code)=''
                    OR BINARY v.subject_version_code=BINARY #{versionCode})
                AND (BINARY v.configuration_state&lt;&gt;'COMPLETE'
                    OR v.subject_version_code IS NULL OR TRIM(v.subject_version_code)='')
            )
        )
        </script>
        """)
    List<SubjectReferenceSourceRow> querySubjectReferenceSources(
        @Param("scope") SubjectReferenceReadScope scope, @Param("year") int year,
        @Param("versionCode") String versionCode);

    private static <T> T withSubjectVersionManage(SubjectVersionManageScope scope, Supplier<T> query,
        BusinessTableAccess... access) {
        if (scope == null) throw new TenantLifecycleFenceException("科目版本写入作用域无效");
        scope.beforeSql();
        boolean claimed = false;
        Throwable failure = null;
        try {
            SubjectVersionManageScope.requireForSql(scope, access);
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

    private static <T> T withProvisioning(ProvisioningContext context, Supplier<T> query) {
        ProvisioningContext.requireForMapper(context);
        Throwable failure = null;
        try {
            return query.get();
        } catch (RuntimeException | Error thrown) {
            failure = thrown;
            throw thrown;
        } finally {
            cleanup(() -> ProvisioningContext.requireForMapper(context), failure);
        }
    }

    default List<AccountingSubjectRow> findContentSubjects(SubjectContentWriteScope scope, int year,
        String versionCode) {
        return withSubjectContentWrite(scope, () -> queryContentSubjects(scope, year, versionCode),
            BusinessTableAccess.select("accounting_subject"));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="subjectAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_subject')"/>
        SELECT subject_id, stable_subject_id, inherited_from_subject_id, inherited_from_revision, content_revision, year, version_code, subject_code, parent_code, subject_name, category, direction,
               level, enabled, source, leaf, remark, used_by_json, source_template_code,
               source_template_version, generated_at_utc, generated_by_user_id
        FROM `${scope.getTable(subjectAccess)}`
        WHERE year=#{year}
        <if test="versionCode != null">AND BINARY version_code=BINARY #{versionCode}</if>
        ORDER BY BINARY subject_code
        </script>
        """)
    List<AccountingSubjectRow> queryContentSubjects(@Param("scope") SubjectContentWriteScope scope,
        @Param("year") int year, @Param("versionCode") String versionCode);

    default List<AccountingSubjectRow> findVersionManagedSubjects(SubjectVersionManageScope scope, int year,
        String versionCode) {
        return findVersionManagedSubjects(scope, year, versionCode, false);
    }

    default List<AccountingSubjectRow> findVersionManagedSubjects(SubjectVersionManageScope scope, int year,
        String versionCode, boolean lockRows) {
        return withSubjectVersionManage(scope, () -> queryVersionManagedSubjects(scope, year, versionCode, lockRows),
            BusinessTableAccess.select("accounting_subject"));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="subjectAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_subject')"/>
        SELECT subject_id, stable_subject_id, inherited_from_subject_id, inherited_from_revision, content_revision, year, version_code, subject_code, parent_code, subject_name, category, direction,
               level, enabled, source, leaf, remark, used_by_json, source_template_code,
               source_template_version, generated_at_utc, generated_by_user_id
        FROM `${scope.getTable(subjectAccess)}`
        WHERE year=#{year} AND BINARY version_code=BINARY #{versionCode}
        ORDER BY BINARY subject_code
        <if test="lockRows">FOR UPDATE</if>
        </script>
        """)
    List<AccountingSubjectRow> queryVersionManagedSubjects(@Param("scope") SubjectVersionManageScope scope,
        @Param("year") int year, @Param("versionCode") String versionCode, @Param("lockRows") boolean lockRows);

    default boolean hasVersionManagedSubjects(SubjectVersionManageScope scope, int year) {
        return withSubjectVersionManage(scope, () -> queryVersionManagedYearSubjectCount(scope, year),
            BusinessTableAccess.select("accounting_subject")) > 0;
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT COUNT(*) FROM `${scope.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_subject'))}`
        WHERE year=#{year}
        """)
    long queryVersionManagedYearSubjectCount(@Param("scope") SubjectVersionManageScope scope,
        @Param("year") int year);

    default long countVersionManagedSubjects(SubjectVersionManageScope scope, int year, String versionCode) {
        return withSubjectVersionManage(scope, () -> queryVersionManagedSubjectCount(scope, year, versionCode),
            BusinessTableAccess.select("accounting_subject"));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="subjectAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_subject')"/>
        SELECT COUNT(*) FROM `${scope.getTable(subjectAccess)}`
        WHERE year=#{year} AND BINARY version_code=BINARY #{versionCode}
        </script>
        """)
    Long queryVersionManagedSubjectCount(@Param("scope") SubjectVersionManageScope scope,
        @Param("year") int year, @Param("versionCode") String versionCode);

    default List<AccountingSubjectChangeRow> findVersionManagedChanges(SubjectVersionManageScope scope, int year) {
        return withSubjectVersionManage(scope, () -> queryVersionManagedChanges(scope, year),
            BusinessTableAccess.select("accounting_subject_change"));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="changeAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_subject_change')"/>
        SELECT change_id, year, version_code, subject_code, subject_name, category, level,
               parent_code, leaf, enabled, direction, auxiliary_rule, change_type, change_summary,
               operator_identifier, change_reason, effective_at_iso
        FROM `${scope.getTable(changeAccess)}` WHERE year=#{year}
        ORDER BY change_id DESC
        </script>
        """)
    List<AccountingSubjectChangeRow> queryVersionManagedChanges(
        @Param("scope") SubjectVersionManageScope scope, @Param("year") int year);

    default boolean hasVersionManagedChanges(SubjectVersionManageScope scope, int year, String versionCode) {
        if (scope == null || year < 0 || versionCode == null || versionCode.isBlank()) {
            throw new TenantLifecycleFenceException("科目版本变更历史检查目标无效");
        }
        return withSubjectVersionManage(scope, () -> queryHasVersionManagedChanges(scope, year, versionCode),
            BusinessTableAccess.select("accounting_subject_change"));
    }

    @Options(useCache = false)
    @Select("""
        <script>
        <bind name="changeAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_subject_change')"/>
        SELECT EXISTS (
            SELECT 1 FROM `${scope.getTable(changeAccess)}`
            WHERE <if test="year > 0">year=#{year} AND </if>BINARY version_code=BINARY #{versionCode}
        )
        </script>
        """)
    boolean queryHasVersionManagedChanges(@Param("scope") SubjectVersionManageScope scope,
        @Param("year") int year, @Param("versionCode") String versionCode);

    private static void requireNewSubjectIdentity(AccountingSubjectRow row) {
        if (row == null || row.getSubjectId() == null || row.getSubjectId() <= 0
            || row.getStableSubjectId() == null || row.getStableSubjectId() <= 0 || !Long.valueOf(1).equals(row.getContentRevision())
            || (row.getInheritedFromSubjectId() == null) != (row.getInheritedFromRevision() == null)
            || row.getInheritedFromSubjectId() != null && (row.getInheritedFromSubjectId() <= 0
                || row.getInheritedFromRevision() <= 0 || row.getInheritedFromSubjectId().equals(row.getSubjectId()))) {
            throw new TenantLifecycleFenceException("新科目身份或直接继承事实无效");
        }
    }

    default int insertVersionManagedSubject(SubjectVersionManageScope scope, AccountingSubjectRow row) {
        requireNewSubjectIdentity(row);
        return withSubjectVersionManage(scope, () -> insertVersionManagedSubjectRow(scope, row),
            BusinessTableAccess.insert("accounting_subject"));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="subjectAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('accounting_subject')"/>
        INSERT INTO `${scope.getTable(subjectAccess)}`
            (subject_id, stable_subject_id, inherited_from_subject_id, inherited_from_revision, content_revision,
             year, version_code, subject_code, parent_code, subject_name, category, direction, level,
             enabled, source, leaf, remark, used_by_json, source_template_code, source_template_version,
             generated_at_utc, generated_by_user_id)
        VALUES
            (#{row.subjectId}, #{row.stableSubjectId}, #{row.inheritedFromSubjectId}, #{row.inheritedFromRevision}, #{row.contentRevision},
             #{row.year}, #{row.versionCode}, #{row.subjectCode}, #{row.parentCode}, #{row.subjectName},
             #{row.category}, #{row.direction}, #{row.level}, #{row.enabled}, #{row.source}, #{row.leaf},
             #{row.remark}, #{row.usedByJson}, #{row.sourceTemplateCode}, #{row.sourceTemplateVersion},
             #{row.generatedAtUtc}, #{row.generatedByUserId})
        </script>
        """)
    int insertVersionManagedSubjectRow(@Param("scope") SubjectVersionManageScope scope,
        @Param("row") AccountingSubjectRow row);

    default int appendVersionManagedChange(SubjectVersionManageScope scope, AccountingSubjectChangeRecord record) {
        return withSubjectVersionManage(scope, () -> insertVersionManagedChange(scope, record,
            record.effectiveAt().toString()), BusinessTableAccess.insert("accounting_subject_change"));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="changeAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('accounting_subject_change')"/>
        INSERT INTO `${scope.getTable(changeAccess)}`
            (year, version_code, subject_code, subject_name, category, level, parent_code, leaf, enabled,
             direction, auxiliary_rule, change_type, change_summary, operator_identifier, change_reason,
             effective_at_iso)
        VALUES
            (#{record.year}, #{record.versionCode}, #{record.subjectCode}, #{record.subjectName}, #{record.category},
             #{record.level}, #{record.parentCode}, #{record.leaf}, #{record.enabled}, #{record.direction},
             #{record.auxiliaryRule}, #{record.changeType}, #{record.changeSummary}, #{record.operator},
             #{record.changeReason}, #{effectiveAtIso})
        </script>
        """)
    int insertVersionManagedChange(@Param("scope") SubjectVersionManageScope scope,
        @Param("record") AccountingSubjectChangeRecord record, @Param("effectiveAtIso") String effectiveAtIso);

    default int deleteVersionManagedSubjects(SubjectVersionManageScope scope, int year, String versionCode) {
        return withSubjectVersionManage(scope, () -> deleteVersionManagedSubjectRows(scope, year, versionCode),
            BusinessTableAccess.delete("accounting_subject"));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Delete("""
        <script>
        <bind name="subjectAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@delete('accounting_subject')"/>
        DELETE FROM `${scope.getTable(subjectAccess)}`
        WHERE year=#{year} AND BINARY version_code=BINARY #{versionCode}
        </script>
        """)
    int deleteVersionManagedSubjectRows(@Param("scope") SubjectVersionManageScope scope,
        @Param("year") int year, @Param("versionCode") String versionCode);

    default boolean hasVersionSubjectsOutsideYear(SubjectVersionManageScope scope, int year, String versionCode) {
        if (scope == null || scope.getAction() != TenantTableRouteService.SubjectVersionManageAction.DELETE) {
            throw new TenantLifecycleFenceException("科目版本跨年删除检查缺少原动作能力");
        }
        return withSubjectVersionManage(scope, () -> queryVersionSubjectsOutsideYear(scope, year, versionCode),
            BusinessTableAccess.select("accounting_subject"));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="subjectAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_subject')"/>
        SELECT EXISTS (
            SELECT 1 FROM `${scope.getTable(subjectAccess)}`
            WHERE BINARY version_code=BINARY #{versionCode} AND year&lt;&gt;#{year}
        )
        </script>
        """)
    boolean queryVersionSubjectsOutsideYear(@Param("scope") SubjectVersionManageScope scope,
        @Param("year") int year, @Param("versionCode") String versionCode);

    default List<AccountingSubjectRow> findInitializationSubjects(SubjectInitializationScope scope, int year) {
        return withSubjectInitialization(scope, () -> queryInitializationSubjects(scope, year),
            BusinessTableAccess.select("accounting_subject"));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="subjectAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_subject')"/>
        SELECT subject_id, stable_subject_id, inherited_from_subject_id, inherited_from_revision, content_revision, year, version_code, subject_code, parent_code, subject_name, category, direction,
               level, enabled, source, leaf, remark, used_by_json, source_template_code,
               source_template_version, generated_at_utc, generated_by_user_id
        FROM `${scope.getTable(subjectAccess)}` WHERE year=#{year}
        ORDER BY BINARY version_code, BINARY subject_code
        </script>
        """)
    List<AccountingSubjectRow> queryInitializationSubjects(@Param("scope") SubjectInitializationScope scope,
        @Param("year") int year);

    default List<AccountingSubjectRow> findSystemPresetSubjectsForInitialization(SubjectInitializationScope scope,
        int year, String versionCode) {
        return withSubjectPresetSource(scope,
            () -> querySystemPresetSubjectsForInitialization(scope, year, versionCode),
            BusinessTableAccess.select("accounting_subject"));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT year, version_code, subject_code, parent_code, subject_name, category, direction,
               level, enabled, source, leaf, remark, used_by_json
        FROM `${scope.getSystemTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_subject'))}`
        WHERE year=#{year} AND BINARY version_code=BINARY #{versionCode}
        ORDER BY BINARY subject_code FOR SHARE
        """)
    List<AccountingSubjectRow> querySystemPresetSubjectsForInitialization(
        @Param("scope") SubjectInitializationScope scope, @Param("year") int year,
        @Param("versionCode") String versionCode);

    default List<AccountingSubjectRow> findSystemPresetSubjectsForCopy(SubjectVersionManageScope scope,
        int year, String versionCode) {
        return withSubjectPresetSource(scope, () -> querySystemPresetSubjectsForCopy(scope, year, versionCode),
            BusinessTableAccess.select("accounting_subject"));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        SELECT year, version_code, subject_code, parent_code, subject_name, category, direction,
               level, enabled, source, leaf, remark, used_by_json
        FROM `${scope.getSystemTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_subject'))}`
        WHERE year=#{year} AND BINARY version_code=BINARY #{versionCode}
        ORDER BY BINARY subject_code FOR SHARE
        </script>
        """)
    List<AccountingSubjectRow> querySystemPresetSubjectsForCopy(@Param("scope") SubjectVersionManageScope scope,
        @Param("year") int year, @Param("versionCode") String versionCode);

    default List<AccountingSubjectRow> findSystemPresetSubjects(SystemSubjectPresetScope scope,
        int year, String versionCode) {
        if (scope == null) throw new TenantLifecycleFenceException("系统科目预置作用域无效");
        if (scope.getAction() == TenantTableRouteService.SystemSubjectPresetAction.VIEW) {
            return withSystemSubjectPreset(scope, () -> queryManagedSystemPresetSubjects(scope, year, versionCode),
                BusinessTableAccess.select("system_accounting_subject_template"));
        }
        return withSystemSubjectPreset(scope,
            () -> queryLockedManagedSystemPresetSubjects(scope, year, versionCode),
            BusinessTableAccess.select("system_accounting_subject_template"));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT year, version_code, subject_code, parent_code, subject_name, category, direction,
               level, enabled, source, leaf, remark, used_by_json
        FROM `${scope.getSystemTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('system_accounting_subject_template'))}`
        WHERE year=#{year} AND BINARY version_code=BINARY #{versionCode}
        ORDER BY BINARY subject_code
        """)
    List<AccountingSubjectRow> queryManagedSystemPresetSubjects(@Param("scope") SystemSubjectPresetScope scope,
        @Param("year") int year, @Param("versionCode") String versionCode);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT year, version_code, subject_code, parent_code, subject_name, category, direction,
               level, enabled, source, leaf, remark, used_by_json
        FROM `${scope.getSystemTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('system_accounting_subject_template'))}`
        WHERE year=#{year} AND BINARY version_code=BINARY #{versionCode}
        ORDER BY BINARY subject_code FOR SHARE
        """)
    List<AccountingSubjectRow> queryLockedManagedSystemPresetSubjects(
        @Param("scope") SystemSubjectPresetScope scope, @Param("year") int year,
        @Param("versionCode") String versionCode);

    default long countSystemPresetSubjects(SystemSubjectPresetScope scope, int year, String versionCode) {
        return withSystemSubjectPreset(scope, () -> queryManagedSystemPresetSubjectCount(scope, year, versionCode),
            BusinessTableAccess.select("system_accounting_subject_template"));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT COUNT(*) FROM `${scope.getSystemTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('system_accounting_subject_template'))}`
        WHERE year=#{year} AND BINARY version_code=BINARY #{versionCode}
        """)
    long queryManagedSystemPresetSubjectCount(@Param("scope") SystemSubjectPresetScope scope,
        @Param("year") int year, @Param("versionCode") String versionCode);

    default List<AccountingSubjectChangeRow> findSystemPresetChanges(SystemSubjectPresetScope scope, int year) {
        return withSystemSubjectPreset(scope, () -> queryManagedSystemPresetChanges(scope, year),
            BusinessTableAccess.select("platform_system_subject_change"));
    }

    default List<?> findSystemPresetCopyChanges(SystemSubjectPresetScope scope, int year) {
        return findSystemPresetChanges(scope, year);
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT change_id, year, version_code, subject_code, subject_name, category, level, parent_code,
               leaf, enabled, direction, auxiliary_rule, change_type, change_summary, operator_identifier,
               change_reason, effective_at_iso
        FROM `${scope.getSystemTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('platform_system_subject_change'))}`
        WHERE year=#{year} ORDER BY change_id
        """)
    List<AccountingSubjectChangeRow> queryManagedSystemPresetChanges(
        @Param("scope") SystemSubjectPresetScope scope, @Param("year") int year);

    default boolean hasFixedPresetOrphans(SystemSubjectPresetScope scope, int year, String versionCode) {
        return !withSystemSubjectPreset(scope, () -> lockFixedPresetSubjectOwner(scope, year, versionCode),
                BusinessTableAccess.select("system_accounting_subject_template")).isEmpty()
            || !withSystemSubjectPreset(scope, () -> lockFixedPresetHistoryOwner(scope, year, versionCode),
                BusinessTableAccess.select("platform_system_subject_change")).isEmpty();
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT version_code FROM `${scope.getSystemTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('system_accounting_subject_template'))}`
        WHERE year=#{year} AND version_code=#{versionCode} LIMIT 1 FOR UPDATE
        """)
    List<String> lockFixedPresetSubjectOwner(@Param("scope") SystemSubjectPresetScope scope, @Param("year") int year,
        @Param("versionCode") String versionCode);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT version_code FROM `${scope.getSystemTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('platform_system_subject_change'))}`
        WHERE year=#{year} AND version_code=#{versionCode} LIMIT 1 FOR UPDATE
        """)
    List<String> lockFixedPresetHistoryOwner(@Param("scope") SystemSubjectPresetScope scope, @Param("year") int year,
        @Param("versionCode") String versionCode);

    default int insertSystemPresetSubjects(SystemSubjectPresetScope scope, List<AccountingSubjectRow> rows) {
        if (rows == null || rows.isEmpty()) throw new TenantLifecycleFenceException("系统预置科目批量内容无效");
        return withSystemSubjectPreset(scope, () -> insertManagedSystemPresetSubjects(scope, rows),
            BusinessTableAccess.insert("system_accounting_subject_template"));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        INSERT INTO `${scope.getSystemTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('system_accounting_subject_template'))}`
            (year, version_code, subject_code, parent_code, subject_name, category, direction, level,
             enabled, source, leaf, remark, used_by_json)
        VALUES
        <foreach collection="rows" item="row" separator=",">
            (#{row.year}, #{row.versionCode}, #{row.subjectCode}, #{row.parentCode}, #{row.subjectName},
             #{row.category}, #{row.direction}, #{row.level}, #{row.enabled}, #{row.source}, #{row.leaf},
             #{row.remark}, #{row.usedByJson})
        </foreach>
        </script>
        """)
    int insertManagedSystemPresetSubjects(@Param("scope") SystemSubjectPresetScope scope,
        @Param("rows") List<AccountingSubjectRow> rows);

    default int updateSystemPresetDraftSubject(SystemSubjectPresetScope scope, AccountingSubjectRow row) {
        return withSystemSubjectPreset(scope, () -> updateManagedSystemPresetDraftSubject(scope, row),
            BusinessTableAccess.update("system_accounting_subject_template"));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Update("""
        UPDATE `${scope.getSystemTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@update('system_accounting_subject_template'))}`
        SET subject_name=#{row.subjectName}, remark=#{row.remark}, enabled=#{row.enabled}, leaf=#{row.leaf}
        WHERE year=#{row.year} AND BINARY version_code=BINARY #{row.versionCode}
            AND BINARY subject_code=BINARY #{row.subjectCode}
        """)
    int updateManagedSystemPresetDraftSubject(@Param("scope") SystemSubjectPresetScope scope,
        @Param("row") AccountingSubjectRow row);

    record SystemPresetCopyChange(int year, String versionCode, String subjectCode, String subjectName,
        String category, int level, String parentCode, boolean leaf, boolean enabled, String direction,
        String auxiliaryRule, String changeType, String changeSummary, String operator, String changeReason,
        String effectiveAtIso) { }

    default int insertSystemPresetChange(SystemSubjectPresetScope scope, AccountingSubjectChangeRecord record) {
        return insertSystemPresetCopyChange(scope, new SystemPresetCopyChange(record.year(), record.versionCode(),
            record.subjectCode(), record.subjectName(), record.category(), record.level(), record.parentCode(),
            record.leaf(), record.enabled(), record.direction(), record.auxiliaryRule(), record.changeType(),
            record.changeSummary(), record.operator(), record.changeReason(), record.effectiveAt().toString()));
    }

    default int insertSystemPresetCopyChange(SystemSubjectPresetScope scope, SystemPresetCopyChange record) {
        return withSystemSubjectPreset(scope, () -> insertManagedSystemPresetChange(scope, record,
            record.effectiveAtIso()), BusinessTableAccess.insert("platform_system_subject_change"));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        INSERT INTO `${scope.getSystemTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('platform_system_subject_change'))}`
            (year, version_code, subject_code, subject_name, category, level, parent_code, leaf, enabled,
             direction, auxiliary_rule, change_type, change_summary, operator_identifier, change_reason,
             effective_at_iso)
        VALUES (#{record.year}, #{record.versionCode}, #{record.subjectCode}, #{record.subjectName},
            #{record.category}, #{record.level}, #{record.parentCode}, #{record.leaf}, #{record.enabled},
            #{record.direction}, #{record.auxiliaryRule}, #{record.changeType}, #{record.changeSummary},
            #{record.operator}, #{record.changeReason}, #{effectiveAtIso})
        </script>
        """)
    int insertManagedSystemPresetChange(@Param("scope") SystemSubjectPresetScope scope,
        @Param("record") SystemPresetCopyChange record, @Param("effectiveAtIso") String effectiveAtIso);

    default List<AccountingSubjectRow> findProvisioningSubjects(ProvisioningContext context, int year) {
        return withProvisioning(context, () -> queryProvisioningSubjects(context, year));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="subjectTable" value="@com.fms.tenant.TenantTableRouteService@provisioningAccountingSubjectTable(context)"/>
        SELECT subject_id, stable_subject_id, inherited_from_subject_id, inherited_from_revision, content_revision, year, version_code, subject_code, parent_code, subject_name, category, direction,
               level, enabled, source, leaf, remark, used_by_json, source_template_code,
               source_template_version, generated_at_utc, generated_by_user_id
        FROM `${subjectTable}` WHERE year=#{year}
        ORDER BY BINARY version_code, BINARY subject_code
        </script>
        """)
    List<AccountingSubjectRow> queryProvisioningSubjects(@Param("context") ProvisioningContext context,
        @Param("year") int year);

    default List<AccountingSubjectRow> findProvisioningSystemPresetSubjects(ProvisioningContext context,
        int year, String versionCode) {
        return withProvisioning(context, () -> queryProvisioningSystemPresetSubjects(context, year, versionCode));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="subjectTable" value="@com.fms.tenant.TenantTableRouteService@provisioningSystemAccountingSubjectTable(context)"/>
        SELECT year, version_code, subject_code, parent_code, subject_name, category, direction,
               level, enabled, source, leaf, remark, used_by_json
        FROM `${subjectTable}` WHERE year=#{year} AND BINARY version_code=BINARY #{versionCode}
        ORDER BY BINARY subject_code FOR SHARE
        </script>
        """)
    List<AccountingSubjectRow> queryProvisioningSystemPresetSubjects(@Param("context") ProvisioningContext context,
        @Param("year") int year, @Param("versionCode") String versionCode);

    default int insertContentSubject(SubjectContentWriteScope scope, AccountingSubjectRow row) {
        requireNewSubjectIdentity(row);
        return withSubjectContentWrite(scope, () -> insertContentSubjectRow(scope, row),
            BusinessTableAccess.insert("accounting_subject"));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="subjectAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('accounting_subject')"/>
        INSERT INTO `${scope.getTable(subjectAccess)}`
            (subject_id, stable_subject_id, inherited_from_subject_id, inherited_from_revision, content_revision,
             year, version_code, subject_code, parent_code, subject_name, category, direction, level,
             enabled, source, leaf, remark, used_by_json, source_template_code, source_template_version,
             generated_at_utc, generated_by_user_id)
        VALUES
            (#{row.subjectId}, #{row.stableSubjectId}, #{row.inheritedFromSubjectId}, #{row.inheritedFromRevision}, #{row.contentRevision},
             #{row.year}, #{row.versionCode}, #{row.subjectCode}, #{row.parentCode}, #{row.subjectName},
             #{row.category}, #{row.direction}, #{row.level}, #{row.enabled}, #{row.source}, #{row.leaf},
             #{row.remark}, #{row.usedByJson}, #{row.sourceTemplateCode}, #{row.sourceTemplateVersion},
             #{row.generatedAtUtc}, #{row.generatedByUserId})
        </script>
        """)
    int insertContentSubjectRow(@Param("scope") SubjectContentWriteScope scope,
        @Param("row") AccountingSubjectRow row);

    default int insertInitializedSubject(SubjectInitializationScope scope, AccountingSubjectRow row) {
        requireNewSubjectIdentity(row);
        return withSubjectInitialization(scope, () -> insertInitializedSubjectRow(scope, row),
            BusinessTableAccess.insert("accounting_subject"));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="subjectAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('accounting_subject')"/>
        INSERT INTO `${scope.getTable(subjectAccess)}`
            (subject_id, stable_subject_id, inherited_from_subject_id, inherited_from_revision, content_revision,
             year, version_code, subject_code, parent_code, subject_name, category, direction, level,
             enabled, source, leaf, remark, used_by_json, source_template_code, source_template_version,
             generated_at_utc, generated_by_user_id)
        VALUES
            (#{row.subjectId}, #{row.stableSubjectId}, #{row.inheritedFromSubjectId}, #{row.inheritedFromRevision}, #{row.contentRevision},
             #{row.year}, #{row.versionCode}, #{row.subjectCode}, #{row.parentCode}, #{row.subjectName},
             #{row.category}, #{row.direction}, #{row.level}, #{row.enabled}, #{row.source}, #{row.leaf},
             #{row.remark}, #{row.usedByJson}, #{row.sourceTemplateCode}, #{row.sourceTemplateVersion},
             #{row.generatedAtUtc}, #{row.generatedByUserId})
        </script>
        """)
    int insertInitializedSubjectRow(@Param("scope") SubjectInitializationScope scope,
        @Param("row") AccountingSubjectRow row);

    default int insertProvisionedSubject(ProvisioningContext context, AccountingSubjectRow row) {
        requireNewSubjectIdentity(row);
        return withProvisioning(context, () -> insertProvisionedSubjectRow(context, row));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="subjectTable" value="@com.fms.tenant.TenantTableRouteService@provisioningAccountingSubjectTable(context)"/>
        INSERT INTO `${subjectTable}`
            (subject_id, stable_subject_id, inherited_from_subject_id, inherited_from_revision, content_revision,
             year, version_code, subject_code, parent_code, subject_name, category, direction, level,
             enabled, source, leaf, remark, used_by_json, source_template_code, source_template_version,
             generated_at_utc, generated_by_user_id)
        VALUES
            (#{row.subjectId}, #{row.stableSubjectId}, #{row.inheritedFromSubjectId}, #{row.inheritedFromRevision}, #{row.contentRevision},
             #{row.year}, #{row.versionCode}, #{row.subjectCode}, #{row.parentCode}, #{row.subjectName},
             #{row.category}, #{row.direction}, #{row.level}, #{row.enabled}, #{row.source}, #{row.leaf},
             #{row.remark}, #{row.usedByJson}, #{row.sourceTemplateCode}, #{row.sourceTemplateVersion},
             #{row.generatedAtUtc}, #{row.generatedByUserId})
        </script>
        """)
    int insertProvisionedSubjectRow(@Param("context") ProvisioningContext context,
        @Param("row") AccountingSubjectRow row);

    default int updateContentSubject(SubjectContentWriteScope scope, AccountingSubjectRow row) {
        if (scope == null || scope.getAction() == TenantTableRouteService.SubjectContentWriteAction.CREATE
            || scope.getAction() == TenantTableRouteService.SubjectContentWriteAction.DELETE) {
            throw new TenantLifecycleFenceException("该科目内容动作不能执行通用更新");
        }
        return withSubjectContentWrite(scope, () -> updateContentSubjectRow(scope, row),
            BusinessTableAccess.update("accounting_subject"));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Update("""
        <script>
        <bind name="subjectAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@update('accounting_subject')"/>
        UPDATE `${scope.getTable(subjectAccess)}`
        SET content_revision=#{row.contentRevision}, parent_code=#{row.parentCode}, subject_name=#{row.subjectName}, category=#{row.category},
            direction=#{row.direction}, level=#{row.level}, enabled=#{row.enabled}, source=#{row.source},
            leaf=#{row.leaf}, remark=#{row.remark}
        WHERE year=#{row.year} AND BINARY version_code=BINARY #{row.versionCode}
          AND BINARY subject_code=BINARY #{row.subjectCode}
        </script>
        """)
    int updateContentSubjectRow(@Param("scope") SubjectContentWriteScope scope,
        @Param("row") AccountingSubjectRow row);

    default int updateCreatedParentLeaf(SubjectContentWriteScope scope, AccountingSubjectRow row) {
        if (scope == null || (scope.getAction() != TenantTableRouteService.SubjectContentWriteAction.CREATE
            && scope.getAction() != TenantTableRouteService.SubjectContentWriteAction.IMPORT)) {
            throw new TenantLifecycleFenceException("当前科目动作不能调整上级末级标记");
        }
        return withSubjectContentWrite(scope, () -> updateCreatedParentLeafRow(scope, row),
            BusinessTableAccess.update("accounting_subject"));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Update("""
        <script>
        <bind name="subjectAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@update('accounting_subject')"/>
        UPDATE `${scope.getTable(subjectAccess)}` SET content_revision=#{row.contentRevision}, leaf=#{row.leaf}
        WHERE year=#{row.year} AND BINARY version_code=BINARY #{row.versionCode}
          AND BINARY subject_code=BINARY #{row.subjectCode}
        </script>
        """)
    int updateCreatedParentLeafRow(@Param("scope") SubjectContentWriteScope scope,
        @Param("row") AccountingSubjectRow row);

    default int restoreParentLeafAfterDeletion(SubjectContentWriteScope scope, AccountingSubjectRow row,
        Long previousRevision) {
        if (scope == null || scope.getAction() != TenantTableRouteService.SubjectContentWriteAction.DELETE) {
            throw new TenantLifecycleFenceException("当前科目动作不能恢复上级末级标记");
        }
        return withSubjectContentWrite(scope, () -> restoreParentLeafAfterDeletionRow(scope, row, previousRevision),
            BusinessTableAccess.update("accounting_subject"));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Update("""
        <script>
        <bind name="subjectAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@update('accounting_subject')"/>
        UPDATE `${scope.getTable(subjectAccess)}` SET leaf=1, content_revision=#{row.contentRevision}
        WHERE year=#{row.year} AND BINARY version_code=BINARY #{row.versionCode}
          AND BINARY subject_code=BINARY #{row.subjectCode} AND leaf=0
          AND content_revision &lt;=&gt; #{previousRevision}
        </script>
        """)
    int restoreParentLeafAfterDeletionRow(@Param("scope") SubjectContentWriteScope scope,
        @Param("row") AccountingSubjectRow row, @Param("previousRevision") Long previousRevision);

    default long countContentInheritedSubjects(SubjectContentWriteScope scope, int year, String versionCode, String subjectCode) {
        return withSubjectContentWrite(scope, () -> queryContentInheritedSubjects(scope, year, versionCode, subjectCode),
            BusinessTableAccess.select("accounting_subject"));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="subjectAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_subject')"/>
        <bind name="subjectTable" value="scope.getTable(subjectAccess)"/>
        SELECT COUNT(*) FROM `${subjectTable}` s JOIN `${subjectTable}` c ON c.inherited_from_subject_id=s.subject_id
        WHERE s.year=#{year} AND BINARY s.version_code=BINARY #{versionCode} AND BINARY s.subject_code=BINARY #{subjectCode}
        </script>
        """)
    long queryContentInheritedSubjects(@Param("scope") SubjectContentWriteScope scope, @Param("year") int year,
        @Param("versionCode") String versionCode, @Param("subjectCode") String subjectCode);

    default long countVersionInheritedSubjects(SubjectVersionManageScope scope, int year, String versionCode) {
        return withSubjectVersionManage(scope, () -> queryVersionInheritedSubjects(scope, year, versionCode),
            BusinessTableAccess.select("accounting_subject"));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="subjectAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_subject')"/>
        <bind name="subjectTable" value="scope.getTable(subjectAccess)"/>
        SELECT COUNT(*) FROM `${subjectTable}` s JOIN `${subjectTable}` c ON c.inherited_from_subject_id=s.subject_id
        WHERE s.year=#{year} AND BINARY s.version_code=BINARY #{versionCode}
        </script>
        """)
    long queryVersionInheritedSubjects(@Param("scope") SubjectVersionManageScope scope, @Param("year") int year,
        @Param("versionCode") String versionCode);

    default int deleteContentSubject(SubjectContentWriteScope scope, int year, String versionCode, String subjectCode) {
        return withSubjectContentWrite(scope, () -> deleteContentSubjectRow(scope, year, versionCode, subjectCode),
            BusinessTableAccess.delete("accounting_subject"));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Delete("""
        <script>
        <bind name="subjectAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@delete('accounting_subject')"/>
        DELETE FROM `${scope.getTable(subjectAccess)}`
        WHERE year=#{year} AND BINARY version_code=BINARY #{versionCode}
          AND BINARY subject_code=BINARY #{subjectCode}
        </script>
        """)
    int deleteContentSubjectRow(@Param("scope") SubjectContentWriteScope scope, @Param("year") int year,
        @Param("versionCode") String versionCode, @Param("subjectCode") String subjectCode);

    default AccountingSubjectChangeRow appendContentChangeAndReadBack(SubjectContentWriteScope scope,
        AccountingSubjectChangeRecord record) {
        ContentChangeKey key = new ContentChangeKey();
        int inserted = withSubjectContentWrite(scope, () -> insertContentChange(scope, record,
            record.effectiveAt().toString(), key), BusinessTableAccess.insert("accounting_subject_change"));
        Long changeId = key.getChangeId();
        if (inserted != 1 || changeId == null || changeId <= 0) {
            throw new TenantLifecycleFenceException("科目变更历史未确认唯一写入");
        }
        AccountingSubjectChangeRow written = withSubjectContentWrite(scope,
            () -> selectWrittenContentChange(scope, changeId), BusinessTableAccess.select("accounting_subject_change"));
        if (written == null || written.changeId() != changeId) {
            throw new TenantLifecycleFenceException("科目变更历史编号读回不一致");
        }
        return written;
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE, useGeneratedKeys = true,
        keyProperty = "key.changeId", keyColumn = "change_id")
    @Insert("""
        <script>
        <bind name="changeAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('accounting_subject_change')"/>
        INSERT INTO `${scope.getTable(changeAccess)}`
            (year, version_code, subject_code, subject_name, category, level, parent_code, leaf, enabled,
             direction, auxiliary_rule, change_type, change_summary, operator_identifier, change_reason,
             effective_at_iso)
        VALUES
            (#{record.year}, #{record.versionCode}, #{record.subjectCode}, #{record.subjectName}, #{record.category},
             #{record.level}, #{record.parentCode}, #{record.leaf}, #{record.enabled}, #{record.direction},
             #{record.auxiliaryRule}, #{record.changeType}, #{record.changeSummary}, #{record.operator},
             #{record.changeReason}, #{effectiveAtIso})
        </script>
        """)
    int insertContentChange(@Param("scope") SubjectContentWriteScope scope,
        @Param("record") AccountingSubjectChangeRecord record, @Param("effectiveAtIso") String effectiveAtIso,
        @Param("key") ContentChangeKey key);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="changeAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_subject_change')"/>
        SELECT change_id, year, version_code, subject_code, subject_name, category, level,
               parent_code, leaf, enabled, direction, auxiliary_rule, change_type, change_summary,
               operator_identifier, change_reason, effective_at_iso
        FROM `${scope.getTable(changeAccess)}` WHERE change_id=#{changeId}
        </script>
        """)
    AccountingSubjectChangeRow selectWrittenContentChange(@Param("scope") SubjectContentWriteScope scope,
        @Param("changeId") long changeId);

    @Getter
    @Setter
    final class ContentChangeKey {
        private Long changeId;
    }

    default int appendInitializationChange(SubjectInitializationScope scope, AccountingSubjectChangeRecord record) {
        return withSubjectInitialization(scope, () -> insertInitializationChange(scope, record,
            record.effectiveAt().toString()), BusinessTableAccess.insert("accounting_subject_change"));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="changeAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('accounting_subject_change')"/>
        INSERT INTO `${scope.getTable(changeAccess)}`
            (year, version_code, subject_code, subject_name, category, level, parent_code, leaf, enabled,
             direction, auxiliary_rule, change_type, change_summary, operator_identifier, change_reason,
             effective_at_iso)
        VALUES
            (#{record.year}, #{record.versionCode}, #{record.subjectCode}, #{record.subjectName}, #{record.category},
             #{record.level}, #{record.parentCode}, #{record.leaf}, #{record.enabled}, #{record.direction},
             #{record.auxiliaryRule}, #{record.changeType}, #{record.changeSummary}, #{record.operator},
             #{record.changeReason}, #{effectiveAtIso})
        </script>
        """)
    int insertInitializationChange(@Param("scope") SubjectInitializationScope scope,
        @Param("record") AccountingSubjectChangeRecord record, @Param("effectiveAtIso") String effectiveAtIso);

    default int appendProvisioningChange(ProvisioningContext context, AccountingSubjectChangeRecord record) {
        return withProvisioning(context, () -> insertProvisioningChange(context, record,
            record.effectiveAt().toString()));
    }

    default int markProvisionedSubjectUsed(ProvisioningContext context, int year, String versionCode,
        String subjectCode, String usage) {
        AccountingSubjectRepository.validateBusinessSubjectUsage(subjectCode, usage);
        if (year < 1 || versionCode == null || versionCode.isBlank()) {
            throw new TenantLifecycleFenceException("企业创建科目引用标记目标无效");
        }
        return withProvisioning(context, () -> appendProvisioningSubjectUsage(context, year, versionCode,
            subjectCode, usage));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Update("""
        <script>
        <bind name="subjectTable" value="@com.fms.tenant.TenantTableRouteService@provisioningAccountingSubjectTable(context)"/>
        UPDATE `${subjectTable}` SET used_by_json=CASE
            WHEN JSON_CONTAINS(used_by_json, JSON_QUOTE(#{usage})) THEN used_by_json
            ELSE JSON_ARRAY_APPEND(used_by_json, '$', #{usage})
        END
        WHERE year=#{year} AND BINARY version_code=BINARY #{versionCode}
          AND BINARY subject_code=BINARY #{subjectCode}
        </script>
        """)
    int appendProvisioningSubjectUsage(@Param("context") ProvisioningContext context, @Param("year") int year,
        @Param("versionCode") String versionCode, @Param("subjectCode") String subjectCode,
        @Param("usage") String usage);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="changeTable" value="@com.fms.tenant.TenantTableRouteService@provisioningAccountingSubjectChangeTable(context)"/>
        INSERT INTO `${changeTable}`
            (year, version_code, subject_code, subject_name, category, level, parent_code, leaf, enabled,
             direction, auxiliary_rule, change_type, change_summary, operator_identifier, change_reason,
             effective_at_iso)
        VALUES
            (#{record.year}, #{record.versionCode}, #{record.subjectCode}, #{record.subjectName}, #{record.category},
             #{record.level}, #{record.parentCode}, #{record.leaf}, #{record.enabled}, #{record.direction},
             #{record.auxiliaryRule}, #{record.changeType}, #{record.changeSummary}, #{record.operator},
             #{record.changeReason}, #{effectiveAtIso})
        </script>
        """)
    int insertProvisioningChange(@Param("context") ProvisioningContext context,
        @Param("record") AccountingSubjectChangeRecord record, @Param("effectiveAtIso") String effectiveAtIso);

    default List<AccountingSubjectRow> findReferencedSubjects(SubjectReferenceReadScope scope, int year,
        String versionCode) {
        return withSubjectReferenceRead(scope, () -> queryReferencedSubjects(scope, year, versionCode));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT subject_id, stable_subject_id, inherited_from_subject_id, inherited_from_revision, content_revision, year, version_code, subject_code, parent_code, subject_name, category, direction,
               level, enabled, source, leaf, remark, used_by_json, source_template_code,
               source_template_version, generated_at_utc, generated_by_user_id
        FROM `${scope.getAccountingSubjectTable()}`
        WHERE year=#{year} AND BINARY version_code=BINARY #{versionCode}
        ORDER BY BINARY subject_code
        """)
    List<AccountingSubjectRow> queryReferencedSubjects(@Param("scope") SubjectReferenceReadScope scope,
        @Param("year") int year, @Param("versionCode") String versionCode);

    default List<AccountingSubjectRow> findReportBusinessSubjects(ReportReadScope scope, int year,
        String versionCode) {
        return withReportReadSelect(scope,
            () -> queryReportBusinessSubjects(scope, year, versionCode),
            BusinessTableAccess.select("accounting_subject"),
            BusinessTableAccess.select("accounting_subject_version"));
    }

    default List<AccountingSubjectRow> findReportBusinessSubjects(ReportWriteScope scope, int year,
        String versionCode) {
        return withReportWriteSelect(scope,
            () -> queryReportBusinessSubjectsForWrite(scope, year, versionCode),
            BusinessTableAccess.select("accounting_subject"),
            BusinessTableAccess.select("accounting_subject_version"));
    }

    private static <T> T withReportReadSelect(ReportReadScope scope, Supplier<T> query,
        BusinessTableAccess... access) {
        if (scope == null) throw new IllegalArgumentException("报表科目读取作用域无效");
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
        if (scope == null) throw new IllegalArgumentException("报表写入事务内科目读取作用域无效");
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

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="subjectAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_subject')"/>
        <bind name="versionAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_subject_version')"/>
        SELECT s.subject_id, s.stable_subject_id, s.inherited_from_subject_id, s.inherited_from_revision, s.content_revision, s.year, s.version_code, s.subject_code, s.parent_code, s.subject_name, s.category,
               s.direction, s.level, s.enabled, s.source, s.leaf, s.remark, s.used_by_json,
               s.source_template_code, s.source_template_version, s.generated_at_utc,
               s.generated_by_user_id
        FROM `${scope.getTable(subjectAccess)}` s
        INNER JOIN `${scope.getTable(versionAccess)}` v ON BINARY v.version_code=BINARY s.version_code
        WHERE s.year=#{year} AND BINARY s.version_code=BINARY #{versionCode}
        ORDER BY s.subject_code
        </script>
        """)
    List<AccountingSubjectRow> queryReportBusinessSubjects(@Param("scope") ReportReadScope scope,
        @Param("year") int year, @Param("versionCode") String versionCode);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="subjectAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_subject')"/>
        <bind name="versionAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_subject_version')"/>
        SELECT s.subject_id, s.stable_subject_id, s.inherited_from_subject_id, s.inherited_from_revision, s.content_revision, s.year, s.version_code, s.subject_code, s.parent_code, s.subject_name, s.category,
               s.direction, s.level, s.enabled, s.source, s.leaf, s.remark, s.used_by_json,
               s.source_template_code, s.source_template_version, s.generated_at_utc,
               s.generated_by_user_id
        FROM `${scope.getTable(subjectAccess)}` s
        INNER JOIN `${scope.getTable(versionAccess)}` v ON BINARY v.version_code=BINARY s.version_code
        WHERE s.year=#{year} AND BINARY s.version_code=BINARY #{versionCode}
        ORDER BY s.subject_code
        </script>
        """)
    List<AccountingSubjectRow> queryReportBusinessSubjectsForWrite(@Param("scope") ReportWriteScope scope,
        @Param("year") int year, @Param("versionCode") String versionCode);

    default List<AccountingSubjectRow> findExternalBusinessSubjects(ExternalAccountingBusinessReadScope scope) {
        if (scope == null) throw new IllegalArgumentException("外部科目读取作用域无效");
        return withExternalSelect(scope, () -> queryExternalBusinessSubjects(scope, scope.getYear(), scope.getVersionCode()));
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
        SELECT subject_id, stable_subject_id, inherited_from_subject_id, inherited_from_revision, content_revision, year, version_code, subject_code, parent_code, subject_name, category,
               direction, level, enabled, source, leaf, remark, used_by_json,
               source_template_code, source_template_version, generated_at_utc,
               generated_by_user_id
        FROM `${route.accountingSubjectTable}` WHERE year=#{year} AND version_code=#{versionCode}
        ORDER BY subject_code
        """)
    List<AccountingSubjectRow> findByYearAndVersion(@Param("route") TenantTableRouteService.Route route,
        @Param("year") int year, @Param("versionCode") String versionCode);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT subject_id, stable_subject_id, inherited_from_subject_id, inherited_from_revision, content_revision, year, version_code, subject_code, parent_code, subject_name, category,
               direction, level, enabled, source, leaf, remark, used_by_json,
               source_template_code, source_template_version, generated_at_utc,
               generated_by_user_id
        FROM `${route.accountingSubjectTable}` WHERE year=#{year} AND version_code=#{versionCode} AND subject_code=#{subjectCode}
        """)
    AccountingSubjectRow findByCode(@Param("route") TenantTableRouteService.Route route,
        @Param("year") int year, @Param("versionCode") String versionCode,
        @Param("subjectCode") String subjectCode);

    record CarryForwardAdoptionSubject(String versionCode, String subjectCode, Long subjectId,
        Long stableSubjectId, Integer enabled, Integer leaf, int hasChildren) { }

    /** 在结转采用的原写事务内读取目标年度已启用科目，不另行授予科目查看或维护权。 */
    default List<CarryForwardAdoptionSubject> findCarryForwardAdoptionSubjects(PeriodBusinessScope scope,
        int year, String targetCode, String sourceCode) {
        scope.requireCarryForwardAdoption();
        scope.beforeSql();
        try {
            var sqlScope = PeriodBusinessScope.requireForSql(scope,
                BusinessTableAccess.select("accounting_subject_year_version"),
                BusinessTableAccess.select("accounting_subject_version"),
                BusinessTableAccess.select("accounting_subject"));
            return queryCarryForwardAdoptionSubjects(sqlScope, year, targetCode, sourceCode);
        } finally {
            scope.afterSql();
        }
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="yearAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_subject_year_version')"/>
        <bind name="versionAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_subject_version')"/>
        <bind name="subjectAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_subject')"/>
        <bind name="subjectTable" value="scope.getTable(subjectAccess)"/>
        SELECT yv.version_code, s.subject_code, s.subject_id, s.stable_subject_id, s.enabled, s.leaf,
          CASE WHEN EXISTS (
            SELECT 1 FROM `${subjectTable}` child
            WHERE child.year=s.year AND child.version_code=s.version_code
              AND BINARY child.version_code=BINARY s.version_code
              AND child.parent_code=s.subject_code AND BINARY child.parent_code=BINARY s.subject_code
          ) THEN 1 ELSE 0 END AS has_children
        FROM `${scope.getTable(yearAccess)}` yv
        JOIN `${scope.getTable(versionAccess)}` v ON v.version_code=yv.version_code
          AND BINARY v.version_code=BINARY yv.version_code
          AND v.code_retired=0 AND BINARY v.lifecycle_status='ACTIVE'
        LEFT JOIN `${subjectTable}` s ON s.year=yv.year
          AND s.version_code=yv.version_code AND BINARY s.version_code=BINARY yv.version_code
          AND s.subject_code IN (#{targetCode}, #{sourceCode,jdbcType=VARCHAR})
        WHERE yv.active_year=#{year} AND yv.year=#{year} AND BINARY yv.status='启用'
        LIMIT 3
        </script>
        """)
    @ConstructorArgs({
        @Arg(column = "version_code", javaType = String.class),
        @Arg(column = "subject_code", javaType = String.class),
        @Arg(column = "subject_id", javaType = Long.class),
        @Arg(column = "stable_subject_id", javaType = Long.class),
        @Arg(column = "enabled", javaType = Integer.class),
        @Arg(column = "leaf", javaType = Integer.class),
        @Arg(column = "has_children", javaType = int.class)
    })
    List<CarryForwardAdoptionSubject> queryCarryForwardAdoptionSubjects(@Param("scope") PeriodBusinessScope scope,
        @Param("year") int year, @Param("targetCode") String targetCode, @Param("sourceCode") String sourceCode);

    default AccountingSubjectRow findBusinessSubject(AccountingBusinessReadScope scope, String subjectCode) {
        scope.beforeSql();
        AccountingBusinessReadScope sqlScope = AccountingBusinessReadScope.requireForSql(scope);
        try {
            return queryBusinessSubject(sqlScope, sqlScope.getYear(), sqlScope.getVersionCode(), subjectCode);
        } finally {
            scope.afterSql();
        }
    }

    default List<AccountingSubjectRow> findBusinessSubjects(AccountingBusinessReadScope scope) {
        scope.beforeSql();
        AccountingBusinessReadScope sqlScope = AccountingBusinessReadScope.requireForSql(scope);
        try {
            return queryBusinessSubjects(sqlScope, sqlScope.getYear(), sqlScope.getVersionCode());
        } finally {
            scope.afterSql();
        }
    }

    /** Source version is taken from a persisted business row, never from a request. */
    default List<AccountingSubjectRow> findBusinessSubjects(AccountingBusinessReadScope scope, String versionCode) {
        if (versionCode == null || versionCode.isBlank()) throw new IllegalArgumentException("科目来源版本无效");
        scope.beforeSql();
        AccountingBusinessReadScope sqlScope = AccountingBusinessReadScope.requireForSql(scope);
        try {
            return queryBusinessSubjects(sqlScope, sqlScope.getYear(), versionCode);
        } finally {
            scope.afterSql();
        }
    }

    /** Only balance manage/import scopes can update this existing usage marker. */
    default int markBusinessSubjectUsed(AccountingBusinessWriteScope scope, String subjectCode, String usage) {
        if (subjectCode == null || subjectCode.isBlank() || usage == null || usage.isBlank()) {
            throw new IllegalArgumentException("科目使用引用无效");
        }
        scope.beforeSql();
        try {
            AccountingBusinessWriteScope sqlScope = AccountingBusinessWriteScope.requireForSql(scope);
            return appendBusinessSubjectUsage(sqlScope, sqlScope.getYear(), sqlScope.getVersionCode(), subjectCode, usage);
        } finally {
            scope.afterSql();
        }
    }

    default List<AccountingSubjectRow> findAssetBusinessSubjects(AssetBusinessScope scope, int year,
        String versionCode) {
        if (versionCode == null || versionCode.isBlank()) throw new IllegalArgumentException("科目来源版本无效");
        scope.beforeSql();
        try {
            AssetBusinessScope sqlScope = AssetBusinessScope.requireForSql(scope,
                BusinessTableAccess.select("accounting_subject"),
                BusinessTableAccess.select("accounting_subject_year_version"),
                BusinessTableAccess.select("accounting_subject_version"));
            return queryAssetBusinessSubjects(sqlScope, year, versionCode);
        } finally {
            scope.afterSql();
        }
    }

    default AccountingSubjectRow findFundBusinessSubject(FundBusinessScope scope, int year,
        String versionCode, String subjectCode) {
        if (versionCode == null || versionCode.isBlank() || subjectCode == null || subjectCode.isBlank()) {
            throw new IllegalArgumentException("科目读取范围无效");
        }
        scope.beforeSql();
        try {
            FundBusinessScope sqlScope = FundBusinessScope.requireForSql(scope,
                BusinessTableAccess.select("accounting_subject"),
                BusinessTableAccess.select("accounting_subject_year_version"),
                BusinessTableAccess.select("accounting_subject_version"));
            return queryFundBusinessSubject(sqlScope, year, versionCode, subjectCode);
        } finally {
            scope.afterSql();
        }
    }

    default AccountingSubjectRow findFundBusinessSubjectById(FundBusinessScope scope, int year,
        String versionCode, long subjectId) {
        if (year <= 0 || versionCode == null || versionCode.isBlank() || subjectId <= 0) {
            throw new IllegalArgumentException("科目读取范围无效");
        }
        scope.beforeSql();
        try {
            FundBusinessScope sqlScope = FundBusinessScope.requireForSql(scope,
                BusinessTableAccess.select("accounting_subject"),
                BusinessTableAccess.select("accounting_subject_year_version"),
                BusinessTableAccess.select("accounting_subject_version"));
            List<AccountingSubjectRow> rows = queryFundBusinessSubjectById(sqlScope, year, versionCode, subjectId);
            if (rows == null || rows.size() > 1) {
                throw new TenantLifecycleFenceException("资金科目身份无法唯一核实");
            }
            if (rows.isEmpty()) return null;
            AccountingSubjectRow row = rows.getFirst();
            if (row == null || row.getSubjectId() == null || row.getSubjectId() != subjectId
                || row.getYear() != year || !versionCode.equals(row.getVersionCode())
                || row.getSubjectCode() == null || row.getSubjectCode().isBlank()) {
                throw new TenantLifecycleFenceException("资金科目身份或年度版本不一致");
            }
            return row;
        } finally {
            scope.afterSql();
        }
    }

    default int markAssetBusinessSubjectUsed(AssetBusinessScope scope, int year, String versionCode,
        String subjectCode, String usage) {
        AccountingSubjectRepository.validateBusinessSubjectUsage(subjectCode, usage);
        if (versionCode == null || versionCode.isBlank()) throw new IllegalArgumentException("科目来源版本无效");
        scope.beforeSql();
        try {
            AssetBusinessScope sqlScope = AssetBusinessScope.requireForSql(scope,
                BusinessTableAccess.update("accounting_subject"));
            return appendAssetBusinessSubjectUsage(sqlScope, year, versionCode, subjectCode, usage);
        } finally {
            scope.afterSql();
        }
    }

    default int markFundBusinessSubjectUsed(FundBusinessScope scope, int year, String versionCode,
        String subjectCode, String usage) {
        AccountingSubjectRepository.validateBusinessSubjectUsage(subjectCode, usage);
        if (versionCode == null || versionCode.isBlank()) throw new IllegalArgumentException("科目来源版本无效");
        scope.beforeSql();
        try {
            FundBusinessScope sqlScope = FundBusinessScope.requireForSql(scope,
                BusinessTableAccess.update("accounting_subject"));
            return appendFundBusinessSubjectUsage(sqlScope, year, versionCode, subjectCode, usage);
        } finally {
            scope.afterSql();
        }
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="subjectAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_subject')"/>
        <bind name="yearVersionAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_subject_year_version')"/>
        <bind name="versionAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_subject_version')"/>
        SELECT s.subject_id, s.stable_subject_id, s.inherited_from_subject_id, s.inherited_from_revision, s.content_revision, s.year, s.version_code, s.subject_code, s.parent_code, s.subject_name, s.category,
               s.direction, s.level, s.enabled, s.source, s.leaf, s.remark, s.used_by_json,
               s.source_template_code, s.source_template_version, s.generated_at_utc,
               s.generated_by_user_id
        FROM `${scope.getTable(subjectAccess)}` s
        INNER JOIN `${scope.getTable(yearVersionAccess)}` yv
            ON yv.year=s.year AND BINARY yv.version_code=BINARY s.version_code
        INNER JOIN `${scope.getTable(versionAccess)}` v
            ON BINARY v.version_code=BINARY yv.version_code AND v.code_retired=0
        WHERE s.year=#{year} AND BINARY s.version_code=BINARY #{versionCode}
          AND yv.active_year=#{year} AND yv.status='启用' AND BINARY v.lifecycle_status='ACTIVE'
        ORDER BY s.subject_code
        </script>
        """)
    List<AccountingSubjectRow> queryAssetBusinessSubjects(@Param("scope") AssetBusinessScope scope,
        @Param("year") int year, @Param("versionCode") String versionCode);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="subjectAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_subject')"/>
        <bind name="yearVersionAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_subject_year_version')"/>
        <bind name="versionAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_subject_version')"/>
        SELECT s.subject_id, s.stable_subject_id, s.inherited_from_subject_id, s.inherited_from_revision, s.content_revision, s.year, s.version_code, s.subject_code, s.parent_code, s.subject_name, s.category,
               s.direction, s.level, s.enabled, s.source, s.leaf, s.remark, s.used_by_json,
               s.source_template_code, s.source_template_version, s.generated_at_utc,
               s.generated_by_user_id
        FROM `${scope.getTable(subjectAccess)}` s
        INNER JOIN `${scope.getTable(yearVersionAccess)}` yv
            ON yv.year=s.year AND BINARY yv.version_code=BINARY s.version_code
        INNER JOIN `${scope.getTable(versionAccess)}` v
            ON BINARY v.version_code=BINARY yv.version_code AND v.code_retired=0
        WHERE s.year=#{year} AND BINARY s.version_code=BINARY #{versionCode}
          AND s.subject_code=#{subjectCode} AND yv.active_year=#{year} AND yv.status='启用' AND BINARY v.lifecycle_status='ACTIVE'
        </script>
        """)
    AccountingSubjectRow queryFundBusinessSubject(@Param("scope") FundBusinessScope scope,
        @Param("year") int year, @Param("versionCode") String versionCode,
        @Param("subjectCode") String subjectCode);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="subjectAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_subject')"/>
        <bind name="yearVersionAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_subject_year_version')"/>
        <bind name="versionAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_subject_version')"/>
        SELECT s.subject_id, s.stable_subject_id, s.inherited_from_subject_id, s.inherited_from_revision, s.content_revision, s.year, s.version_code, s.subject_code, s.parent_code, s.subject_name, s.category,
               s.direction, s.level, s.enabled, s.source, s.leaf, s.remark, s.used_by_json,
               s.source_template_code, s.source_template_version, s.generated_at_utc,
               s.generated_by_user_id
        FROM `${scope.getTable(subjectAccess)}` s
        INNER JOIN `${scope.getTable(yearVersionAccess)}` yv
            ON yv.year=s.year AND BINARY yv.version_code=BINARY s.version_code
        INNER JOIN `${scope.getTable(versionAccess)}` v
            ON BINARY v.version_code=BINARY yv.version_code AND v.code_retired=0
        WHERE s.year=#{year} AND BINARY s.version_code=BINARY #{versionCode}
          AND s.subject_id=#{subjectId,jdbcType=BIGINT} AND yv.active_year=#{year} AND yv.status='启用' AND BINARY v.lifecycle_status='ACTIVE'
        LIMIT 2
        </script>
        """)
    List<AccountingSubjectRow> queryFundBusinessSubjectById(@Param("scope") FundBusinessScope scope,
        @Param("year") int year, @Param("versionCode") String versionCode, @Param("subjectId") long subjectId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Update("""
        <script>
        <bind name="subjectAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@update('accounting_subject')"/>
        UPDATE `${scope.getTable(subjectAccess)}`
        SET used_by_json=CASE
            WHEN JSON_CONTAINS(used_by_json, JSON_QUOTE(#{usage})) THEN used_by_json
            ELSE JSON_ARRAY_APPEND(used_by_json, '$', #{usage})
        END
        WHERE year=#{year} AND BINARY version_code=BINARY #{versionCode} AND subject_code=#{subjectCode}
        </script>
        """)
    int appendAssetBusinessSubjectUsage(@Param("scope") AssetBusinessScope scope, @Param("year") int year,
        @Param("versionCode") String versionCode, @Param("subjectCode") String subjectCode,
        @Param("usage") String usage);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Update("""
        <script>
        <bind name="subjectAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@update('accounting_subject')"/>
        UPDATE `${scope.getTable(subjectAccess)}`
        SET used_by_json=CASE
            WHEN JSON_CONTAINS(used_by_json, JSON_QUOTE(#{usage})) THEN used_by_json
            ELSE JSON_ARRAY_APPEND(used_by_json, '$', #{usage})
        END
        WHERE year=#{year} AND BINARY version_code=BINARY #{versionCode} AND subject_code=#{subjectCode}
        </script>
        """)
    int appendFundBusinessSubjectUsage(@Param("scope") FundBusinessScope scope, @Param("year") int year,
        @Param("versionCode") String versionCode, @Param("subjectCode") String subjectCode,
        @Param("usage") String usage);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Update("""
        UPDATE `${scope.accountingSubjectUsageTable}`
        SET used_by_json=CASE
            WHEN JSON_CONTAINS(used_by_json, JSON_QUOTE(#{usage})) THEN used_by_json
            ELSE JSON_ARRAY_APPEND(used_by_json, '$', #{usage})
        END
        WHERE year=#{year} AND BINARY version_code=BINARY #{versionCode} AND subject_code=#{subjectCode}
        """)
    int appendBusinessSubjectUsage(@Param("scope") AccountingBusinessWriteScope scope, @Param("year") int year,
        @Param("versionCode") String versionCode, @Param("subjectCode") String subjectCode,
        @Param("usage") String usage);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT subject_id, stable_subject_id, inherited_from_subject_id, inherited_from_revision, content_revision, year, version_code, subject_code, parent_code, subject_name, category,
               direction, level, enabled, source, leaf, remark, used_by_json,
               source_template_code, source_template_version, generated_at_utc,
               generated_by_user_id
        FROM `${scope.accountingSubjectTable}` s
        WHERE s.year=#{year} AND BINARY s.version_code=BINARY #{versionCode} AND s.subject_code=#{subjectCode}
          AND EXISTS (
              SELECT 1
              FROM `${scope.accountingSubjectYearVersionTable}` yv
              JOIN `${scope.accountingSubjectVersionTable}` v
                ON BINARY yv.version_code=BINARY v.version_code AND v.code_retired=0
              WHERE yv.year=s.year AND BINARY yv.version_code=BINARY s.version_code
          )
        """)
    AccountingSubjectRow queryBusinessSubject(@Param("scope") AccountingBusinessReadScope scope,
        @Param("year") int year, @Param("versionCode") String versionCode,
        @Param("subjectCode") String subjectCode);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT subject_id, stable_subject_id, inherited_from_subject_id, inherited_from_revision, content_revision, year, version_code, subject_code, parent_code, subject_name, category,
               direction, level, enabled, source, leaf, remark, used_by_json,
               source_template_code, source_template_version, generated_at_utc,
               generated_by_user_id
        FROM `${scope.accountingSubjectTable}` s
        WHERE s.year=#{year} AND BINARY s.version_code=BINARY #{versionCode}
          AND EXISTS (
              SELECT 1
              FROM `${scope.accountingSubjectYearVersionTable}` yv
              JOIN `${scope.accountingSubjectVersionTable}` v
                ON BINARY yv.version_code=BINARY v.version_code AND v.code_retired=0
              WHERE yv.year=s.year AND BINARY yv.version_code=BINARY s.version_code
          )
        ORDER BY s.subject_code
        """)
    List<AccountingSubjectRow> queryBusinessSubjects(@Param("scope") AccountingBusinessReadScope scope,
        @Param("year") int year, @Param("versionCode") String versionCode);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        SELECT s.subject_id, s.stable_subject_id, s.inherited_from_subject_id, s.inherited_from_revision, s.content_revision, s.year, s.version_code, s.subject_code, s.parent_code, s.subject_name, s.category,
               s.direction, s.level, s.enabled, s.source, s.leaf, s.remark, s.used_by_json,
               s.source_template_code, s.source_template_version, s.generated_at_utc,
               s.generated_by_user_id
        FROM `${scope.getAccountingSubjectTable()}` s
        WHERE s.year=#{year} AND BINARY s.version_code=BINARY #{versionCode}
          AND EXISTS (
              SELECT 1
              FROM `${scope.getAccountingSubjectYearVersionTable()}` yv
              JOIN `${scope.getAccountingSubjectVersionTable()}` v
                ON BINARY yv.version_code=BINARY v.version_code AND v.code_retired=0
              WHERE yv.year=s.year AND BINARY yv.version_code=BINARY s.version_code
          )
        ORDER BY s.subject_code
        </script>
        """)
    List<AccountingSubjectRow> queryExternalBusinessSubjects(@Param("scope") ExternalAccountingBusinessReadScope scope,
        @Param("year") int year, @Param("versionCode") String versionCode);

    default long countSubjectViewYearRelations(SubjectViewScope scope, int year) {
        scope.beforeSql();
        Long count;
        try {
            count = querySubjectViewYearRelationCount(scope, year);
        } finally {
            scope.afterSql();
        }
        if (count == null) throw new IllegalStateException("科目年度关系计数读取失败");
        return count;
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checkedScope" value="@com.fms.tenant.TenantTableRouteService$SubjectViewScope@requireForSql(scope)"/>
        SELECT COUNT(*) AS relation_count
        FROM `${checkedScope.accountingSubjectYearVersionTable}`
        WHERE year=#{year}
        </script>
        """)
    Long querySubjectViewYearRelationCount(@Param("scope") SubjectViewScope scope, @Param("year") int year);

    default List<AccountingSubjectVersionSummaryRow> findSubjectViewVersionTargets(SubjectViewScope scope,
        int year, String versionCode) {
        scope.beforeSql();
        try {
            return querySubjectViewVersionTargets(scope, year, versionCode);
        } finally {
            scope.afterSql();
        }
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checkedScope" value="@com.fms.tenant.TenantTableRouteService$SubjectViewScope@requireForSql(scope)"/>
        SELECT yv.year, yv.version_code, yv.status, yv.effective_years,
               yv.original_year_created_at_iso, yv.active_year,
               v.auto_reuse, COALESCE(v.origin_year, 0) AS origin_year, v.original_created_at_iso, v.lifecycle_status
        FROM `${checkedScope.accountingSubjectYearVersionTable}` yv
        LEFT JOIN `${checkedScope.accountingSubjectVersionTable}` v
            ON BINARY v.version_code=BINARY yv.version_code AND v.code_retired=0
        WHERE yv.year=#{year}
          AND ((#{versionCode} IS NULL AND (yv.active_year IS NOT NULL OR BINARY yv.status&lt;&gt;'停用'))
            OR (#{versionCode} IS NOT NULL AND BINARY yv.version_code=BINARY #{versionCode}))
        ORDER BY BINARY yv.version_code
        LIMIT 2
        </script>
        """)
    List<AccountingSubjectVersionSummaryRow> querySubjectViewVersionTargets(
        @Param("scope") SubjectViewScope scope, @Param("year") int year,
        @Param("versionCode") String versionCode);

    default AccountingSubjectRepository.DeleteVersionFacts findDeleteVersionFacts(SubjectViewScope scope,
        int year, String versionCode, Long subjectId) {
        scope.beforeSql();
        try {
            return queryDeleteVersionFacts(scope, year, versionCode, subjectId);
        } finally {
            scope.afterSql();
        }
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({@Arg(column = "other_year", javaType = boolean.class),
        @Arg(column = "inherited_subject", javaType = boolean.class)})
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$SubjectViewScope@requireForSql(scope)"/>
        SELECT (EXISTS (
            SELECT 1 FROM `${checked.accountingSubjectYearVersionTable}`
            WHERE BINARY version_code=BINARY #{versionCode} AND year&lt;&gt;#{year}
        ) OR EXISTS (
            SELECT 1 FROM `${checked.accountingSubjectTable}`
            WHERE BINARY version_code=BINARY #{versionCode} AND year&lt;&gt;#{year}
        )) AS other_year, EXISTS (
            SELECT 1 FROM `${checked.accountingSubjectTable}`
            WHERE inherited_from_subject_id=#{subjectId,jdbcType=BIGINT}
        ) AS inherited_subject
        </script>
        """)
    AccountingSubjectRepository.DeleteVersionFacts queryDeleteVersionFacts(@Param("scope") SubjectViewScope scope,
        @Param("year") int year, @Param("versionCode") String versionCode, @Param("subjectId") Long subjectId);

    default List<AccountingSubjectRow> findSubjectViewSubjects(SubjectViewScope scope, int year,
        String versionCode) {
        scope.beforeSql();
        try {
            return querySubjectViewSubjects(scope, year, versionCode);
        } finally {
            scope.afterSql();
        }
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checkedScope" value="@com.fms.tenant.TenantTableRouteService$SubjectViewScope@requireForSql(scope)"/>
        SELECT subject_id, stable_subject_id, inherited_from_subject_id, inherited_from_revision, content_revision, year, version_code, subject_code, parent_code, subject_name, category,
               direction, level, enabled, source, leaf, remark, used_by_json,
               source_template_code, source_template_version, generated_at_utc,
               generated_by_user_id
        FROM `${checkedScope.accountingSubjectTable}`
        WHERE year=#{year} AND BINARY version_code=BINARY #{versionCode}
        ORDER BY subject_code
        </script>
        """)
    List<AccountingSubjectRow> querySubjectViewSubjects(@Param("scope") SubjectViewScope scope,
        @Param("year") int year, @Param("versionCode") String versionCode);

    record AuxiliaryScopeRow(String versionCode, String subjectScope, String businessesJson) {}

    default List<AuxiliaryScopeRow> findSubjectViewAuxiliaryScopes(SubjectViewScope scope, String versionCode) {
        scope.beforeSql();
        try {
            return querySubjectViewAuxiliaryScopes(scope, versionCode);
        } finally {
            scope.afterSql();
        }
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checkedScope" value="@com.fms.tenant.TenantTableRouteService$SubjectViewScope@requireForSql(scope)"/>
        SELECT version_code, subject_scope, CAST(applicable_businesses_json AS CHAR CHARACTER SET utf8mb4) AS businesses_json
        FROM `${checkedScope.auxiliaryRuleTable}`
        WHERE BINARY version_code=BINARY #{versionCode} OR TRIM(version_code)=''
        </script>
        """)
    List<AuxiliaryScopeRow> querySubjectViewAuxiliaryScopes(@Param("scope") SubjectViewScope scope,
        @Param("versionCode") String versionCode);

    default List<AccountingSubjectVersionSummaryRow> findVersionSummaries(SubjectVersionSummaryScope scope,
        int year) {
        scope.beforeSql();
        SubjectVersionSummaryScope sqlScope = SubjectVersionSummaryScope.requireForSql(scope);
        requireSummaryYear(sqlScope, year);
        List<AccountingSubjectVersionSummaryRow> rows = queryVersionSummaries(sqlScope, year);
        sqlScope.afterSql();
        return rows;
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT yv.year, yv.version_code, yv.status, yv.effective_years,
               yv.original_year_created_at_iso, yv.active_year,
               v.auto_reuse, v.origin_year, v.original_created_at_iso, v.lifecycle_status
        FROM `${scope.accountingSubjectYearVersionTable}` yv
        INNER JOIN `${scope.accountingSubjectVersionTable}` v
            ON BINARY v.version_code=BINARY yv.version_code AND v.code_retired=0
        WHERE yv.year=#{year}
        ORDER BY BINARY yv.version_code
        """)
    List<AccountingSubjectVersionSummaryRow> queryVersionSummaries(
        @Param("scope") SubjectVersionSummaryScope scope, @Param("year") int year);

    record VersionSubjectCount(String versionCode, Long subjectCount) {}

    default List<VersionSubjectCount> findVersionSubjectCounts(SubjectVersionSummaryScope scope, int year) {
        scope.beforeSql();
        try {
            SubjectVersionSummaryScope sqlScope = SubjectVersionSummaryScope.requireForSql(scope);
            requireSummaryYear(sqlScope, year);
            return queryVersionSubjectCounts(sqlScope, year);
        } finally {
            scope.afterSql();
        }
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({@Arg(column = "version_code", javaType = String.class),
        @Arg(column = "subject_count", javaType = Long.class)})
    @Select("""
        SELECT yv.version_code,
               (SELECT COUNT(*) FROM `${scope.accountingSubjectTable}` s
                 WHERE s.year=yv.year AND s.version_code=yv.version_code
                   AND BINARY s.version_code=BINARY yv.version_code) AS subject_count
          FROM `${scope.accountingSubjectYearVersionTable}` yv
          JOIN `${scope.accountingSubjectVersionTable}` v ON BINARY v.version_code=BINARY yv.version_code AND v.code_retired=0
         WHERE yv.year=#{year}
        """)
    List<VersionSubjectCount> queryVersionSubjectCounts(
        @Param("scope") SubjectVersionSummaryScope scope, @Param("year") int year);

    default List<AccountingSubjectRow> findVersionSubjects(SubjectVersionSummaryScope scope, int year,
        String versionCode) {
        scope.beforeSql();
        SubjectVersionSummaryScope sqlScope = SubjectVersionSummaryScope.requireForSql(scope);
        requireSummaryYear(sqlScope, year);
        List<AccountingSubjectRow> rows = queryVersionSubjects(sqlScope, year, versionCode);
        sqlScope.afterSql();
        return rows;
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT subject_id, stable_subject_id, inherited_from_subject_id, inherited_from_revision, content_revision, year, version_code, subject_code, parent_code, subject_name, category,
               direction, level, enabled, source, leaf, remark, used_by_json,
               source_template_code, source_template_version, generated_at_utc,
               generated_by_user_id
        FROM `${scope.accountingSubjectTable}`
        WHERE year=#{year} AND BINARY version_code=BINARY #{versionCode}
        ORDER BY subject_code
        """)
    List<AccountingSubjectRow> queryVersionSubjects(@Param("scope") SubjectVersionSummaryScope scope,
        @Param("year") int year, @Param("versionCode") String versionCode);

    default long countSubjectsForVersionSummary(SubjectVersionSummaryScope scope, int year, String versionCode) {
        scope.beforeSql();
        SubjectVersionSummaryScope sqlScope = SubjectVersionSummaryScope.requireForSql(scope);
        requireSummaryYear(sqlScope, year);
        long count = querySubjectCountForVersionSummary(sqlScope, year, versionCode);
        sqlScope.afterSql();
        return count;
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT COUNT(*) AS subject_count
        FROM `${scope.accountingSubjectTable}`
        WHERE year=#{year} AND BINARY version_code=BINARY #{versionCode}
        """)
    Long querySubjectCountForVersionSummary(@Param("scope") SubjectVersionSummaryScope scope,
        @Param("year") int year, @Param("versionCode") String versionCode);

    default List<AccountingSubjectChangeRow> findVersionChanges(SubjectVersionSummaryScope scope, int year) {
        scope.beforeSql();
        SubjectVersionSummaryScope sqlScope = SubjectVersionSummaryScope.requireForSql(scope);
        requireSummaryYear(sqlScope, year);
        List<AccountingSubjectChangeRow> rows = queryVersionChanges(sqlScope, year);
        sqlScope.afterSql();
        return rows;
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT change_id, year, version_code, subject_code, subject_name, category, level,
               parent_code, leaf, enabled, direction, auxiliary_rule, change_type,
               change_summary, operator_identifier, change_reason, effective_at_iso
        FROM `${scope.accountingSubjectChangeTable}`
        WHERE year=#{year}
        ORDER BY change_id DESC
        """)
    List<AccountingSubjectChangeRow> queryVersionChanges(
        @Param("scope") SubjectVersionSummaryScope scope, @Param("year") int year);

    private static void requireSummaryYear(SubjectVersionSummaryScope scope, int year) {
        if (scope.getYear() != year) throw new IllegalArgumentException("科目版本摘要年度与路由不一致");
    }

}
