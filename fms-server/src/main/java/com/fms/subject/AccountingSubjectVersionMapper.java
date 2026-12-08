package com.fms.subject;

import com.fms.auxiliary.AuxiliaryManagementAccessService;
import com.fms.auxiliary.AuxiliaryManagementAccessService.SqlOperation;
import com.fms.tenant.TenantTableRouteService;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantTableRouteService.AccountingYearLookupScope;
import com.fms.tenant.TenantTableRouteService.AssetBusinessScope;
import com.fms.tenant.TenantTableRouteService.BusinessTableAccess;
import com.fms.tenant.TenantTableRouteService.FundBusinessScope;
import com.fms.tenant.TenantTableRouteService.ReportReadScope;
import com.fms.tenant.TenantTableRouteService.ReportWriteScope;
import com.fms.tenant.TenantTableRouteService.SystemReportTemplateWriteScope;
import com.fms.tenant.TenantTableRouteService.SubjectInitializationScope;
import com.fms.tenant.TenantTableRouteService.SubjectContentWriteScope;
import com.fms.tenant.TenantTableRouteService.SubjectVersionManageScope;
import com.fms.tenant.TenantTableRouteService.SystemSubjectPresetScope;
import com.fms.tenant.TenantService.ProvisioningContext;
import java.util.List;
import java.util.function.Supplier;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import org.apache.ibatis.annotations.Delete;

/** 企业科目版本三表的内部只读映射；业务接管及数据完整性校验另按迁移门禁执行。 */
@Mapper
public interface AccountingSubjectVersionMapper {
    default AuxiliaryVersionFact findAuxiliaryVersion(AuxiliaryManagementAccessService.Access scope,
        String versionCode) {
        requireAuxiliaryBindingQuery(scope, versionCode);
        return scope.execute(SqlOperation.SUBJECT_VERSION_SELECT,
            () -> queryAuxiliaryVersion(scope, versionCode));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT version_code, origin_year
        FROM `${scope.accountingSubjectVersionTable}`
        WHERE BINARY version_code=BINARY #{versionCode}
          AND code_retired=0 AND BINARY lifecycle_status IN ('DRAFT','ACTIVE')
        LIMIT 2
        """)
    @ConstructorArgs({@Arg(column = "version_code", javaType = String.class),
        @Arg(column = "origin_year", javaType = int.class)})
    AuxiliaryVersionFact queryAuxiliaryVersion(
        @Param("scope") AuxiliaryManagementAccessService.Access scope,
        @Param("versionCode") String versionCode);

    default List<AuxiliaryYearVersionFact> findAuxiliaryYearVersions(
        AuxiliaryManagementAccessService.Access scope, String versionCode) {
        requireAuxiliaryBindingQuery(scope, versionCode);
        return scope.execute(SqlOperation.SUBJECT_YEAR_VERSION_SELECT,
            () -> queryAuxiliaryYearVersions(scope, versionCode));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT year, version_code, status, active_year
        FROM `${scope.accountingSubjectYearVersionTable}`
        WHERE BINARY version_code=BINARY #{versionCode}
        ORDER BY year, BINARY version_code
        """)
    @ConstructorArgs({@Arg(column = "year", javaType = int.class),
        @Arg(column = "version_code", javaType = String.class),
        @Arg(column = "status", javaType = String.class),
        @Arg(column = "active_year", javaType = Integer.class)})
    List<AuxiliaryYearVersionFact> queryAuxiliaryYearVersions(
        @Param("scope") AuxiliaryManagementAccessService.Access scope,
        @Param("versionCode") String versionCode);

    default List<AuxiliaryYearEventFact> findAuxiliaryYearEvents(
        AuxiliaryManagementAccessService.Access scope, String versionCode) {
        requireAuxiliaryBindingQuery(scope, versionCode);
        return scope.execute(SqlOperation.SUBJECT_YEAR_EVENT_SELECT,
            () -> queryAuxiliaryYearEvents(scope, versionCode));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT year, version_code, action_code
        FROM `${scope.accountingSubjectYearEventTable}`
        WHERE BINARY version_code=BINARY #{versionCode}
        ORDER BY year, event_id
        """)
    @ConstructorArgs({@Arg(column = "year", javaType = int.class),
        @Arg(column = "version_code", javaType = String.class),
        @Arg(column = "action_code", javaType = String.class)})
    List<AuxiliaryYearEventFact> queryAuxiliaryYearEvents(
        @Param("scope") AuxiliaryManagementAccessService.Access scope,
        @Param("versionCode") String versionCode);

    private static void requireAuxiliaryBindingQuery(AuxiliaryManagementAccessService.Access scope,
        String versionCode) {
        if (scope == null || versionCode == null || versionCode.isBlank()) {
            throw new TenantLifecycleFenceException("辅助规则年度版本读取参数无效");
        }
    }

    record AuxiliaryVersionFact(String versionCode, int originYear) { }
    record AuxiliaryYearVersionFact(int year, String versionCode, String status, Integer activeYear) { }
    record AuxiliaryYearEventFact(int year, String versionCode, String actionCode) { }

    default String findAuxiliaryTemplateInitialization(AuxiliaryManagementAccessService.Access scope) {
        if (scope == null) throw new TenantLifecycleFenceException("辅助规则模板缺少企业初始化来源读取范围");
        return scope.execute(SqlOperation.SUBJECT_TEMPLATE_CONFIG_SELECT,
            () -> queryAuxiliaryTemplateInitialization(scope));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT JSON_EXTRACT(initialization_json, '$.package_source.ACCOUNTING_SUBJECTS')
        FROM `${scope.subjectTemplateConfigTable}`
        WHERE id=1
        """)
    String queryAuxiliaryTemplateInitialization(@Param("scope") AuxiliaryManagementAccessService.Access scope);

    record AuxiliaryTemplateVersionCopy(long eventId, String facts) { }

    default String findAuxiliaryTemplateTargetLifecycle(AuxiliaryManagementAccessService.Access scope, String versionCode) {
        requireAuxiliaryBindingQuery(scope, versionCode);
        return scope.execute(SqlOperation.SUBJECT_VERSION_SELECT,
            () -> queryAuxiliaryTemplateTargetLifecycle(scope, versionCode));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT lifecycle_status FROM `${scope.accountingSubjectVersionTable}`
        WHERE version_code=#{versionCode} AND BINARY version_code=BINARY #{versionCode}
        """)
    String queryAuxiliaryTemplateTargetLifecycle(@Param("scope") AuxiliaryManagementAccessService.Access scope,
        @Param("versionCode") String versionCode);

    default List<AuxiliaryTemplateVersionCopy> findAuxiliaryTemplateVersionCopy(
        AuxiliaryManagementAccessService.Access scope, int year, String versionCode) {
        requireAuxiliaryBindingQuery(scope, versionCode);
        if (year <= 0) throw new TenantLifecycleFenceException("辅助规则模板缺少原科目复制年度");
        return scope.execute(SqlOperation.SUBJECT_TEMPLATE_AUDIT_SELECT,
            () -> queryAuxiliaryTemplateVersionCopy(scope, year, versionCode));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT event_id, JSON_OBJECT(
            'sourceYear', JSON_EXTRACT(after_snapshot, '$.sourceYear'),
            'sourceVersionCode', JSON_EXTRACT(after_snapshot, '$.sourceVersionCode'),
            'sourceRevision', JSON_EXTRACT(after_snapshot, '$.sourceRevision')
        ) facts
        FROM `${scope.subjectTemplateAuditTable}`
        WHERE module_code='04' AND action_type='复制系统预置科目版本' AND event_schema_version=1
          AND BINARY module_code=BINARY '04' AND BINARY action_type=BINARY '复制系统预置科目版本'
          AND BINARY target_type=BINARY '科目版本' AND BINARY target_code=BINARY #{versionCode}
          AND JSON_TYPE(JSON_EXTRACT(after_snapshot, '$.year'))='INTEGER'
          AND CAST(JSON_UNQUOTE(JSON_EXTRACT(after_snapshot, '$.year')) AS SIGNED)=#{year}
          AND BINARY JSON_UNQUOTE(JSON_EXTRACT(after_snapshot, '$.versionCode'))=BINARY #{versionCode}
        ORDER BY event_id LIMIT 2
        """)
    @ConstructorArgs({@Arg(column = "event_id", javaType = long.class), @Arg(column = "facts", javaType = String.class)})
    List<AuxiliaryTemplateVersionCopy> queryAuxiliaryTemplateVersionCopy(
        @Param("scope") AuxiliaryManagementAccessService.Access scope, @Param("year") int year,
        @Param("versionCode") String versionCode);

    default boolean matchesAuxiliaryTemplateCopySubjects(AuxiliaryManagementAccessService.Access scope,
        long eventId, String versionCode, String requiredSubjects) {
        requireAuxiliaryBindingQuery(scope, versionCode);
        if (eventId <= 0 || requiredSubjects == null || requiredSubjects.isBlank()) {
            throw new TenantLifecycleFenceException("辅助规则模板缺少原科目复制事件和身份");
        }
        return scope.execute(SqlOperation.SUBJECT_TEMPLATE_AUDIT_SELECT,
            () -> queryAuxiliaryTemplateCopySubjects(scope, eventId, versionCode, requiredSubjects));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT EXISTS(
            SELECT 1 FROM `${scope.subjectTemplateAuditTable}`
            WHERE event_id=#{eventId} AND BINARY module_code=BINARY '04' AND BINARY action_type=BINARY '复制系统预置科目版本'
              AND event_schema_version=1 AND BINARY target_type=BINARY '科目版本'
              AND BINARY target_code=BINARY #{versionCode}
              AND JSON_CONTAINS(after_snapshot, CAST(#{requiredSubjects} AS JSON), '$.subjects')=1
        )
        """)
    boolean queryAuxiliaryTemplateCopySubjects(@Param("scope") AuxiliaryManagementAccessService.Access scope,
        @Param("eventId") long eventId, @Param("versionCode") String versionCode,
        @Param("requiredSubjects") String requiredSubjects);

    default List<AuxiliaryTemplateVersionCopy> findAuxiliaryTemplateInitialCopy(
        AuxiliaryManagementAccessService.Access scope, int year, String versionCode) {
        requireAuxiliaryBindingQuery(scope, versionCode);
        if (year <= 0) throw new TenantLifecycleFenceException("辅助规则模板缺少原科目初始化年度");
        return scope.execute(SqlOperation.SUBJECT_YEAR_EVENT_SELECT,
            () -> queryAuxiliaryTemplateInitialCopy(scope, year, versionCode));
    }

    String AUXILIARY_INITIAL_EVENT = """
        BINARY action_code=BINARY '启用' AND BINARY change_reason=BINARY '初始化启用系统预置科目版本'
          AND year=#{year} AND BINARY version_code=BINARY #{versionCode}
          AND JSON_TYPE(JSON_EXTRACT(source_snapshot_json, '$.year'))='INTEGER'
          AND CAST(JSON_UNQUOTE(JSON_EXTRACT(source_snapshot_json, '$.year')) AS SIGNED)=#{year}
          AND BINARY JSON_UNQUOTE(JSON_EXTRACT(source_snapshot_json, '$.versionCode'))=BINARY #{versionCode}
        """;

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT event_id, JSON_OBJECT(
            'sourceYear', JSON_EXTRACT(source_snapshot_json, '$.sourceYear'),
            'sourceVersionCode', JSON_EXTRACT(source_snapshot_json, '$.sourceVersionCode'),
            'sourceRevision', JSON_EXTRACT(source_snapshot_json, '$.sourceRevision')
        ) facts
        FROM `${scope.accountingSubjectYearEventTable}` WHERE
        """ + AUXILIARY_INITIAL_EVENT + " ORDER BY event_id LIMIT 2")
    @ConstructorArgs({@Arg(column = "event_id", javaType = long.class), @Arg(column = "facts", javaType = String.class)})
    List<AuxiliaryTemplateVersionCopy> queryAuxiliaryTemplateInitialCopy(
        @Param("scope") AuxiliaryManagementAccessService.Access scope, @Param("year") int year,
        @Param("versionCode") String versionCode);

    default boolean matchesAuxiliaryTemplateInitialSubjects(AuxiliaryManagementAccessService.Access scope,
        long eventId, int year, String versionCode, String requiredSubjects) {
        requireAuxiliaryBindingQuery(scope, versionCode);
        if (eventId <= 0 || year <= 0 || requiredSubjects == null || requiredSubjects.isBlank()) {
            throw new TenantLifecycleFenceException("辅助规则模板缺少原科目初始化事件和身份");
        }
        return scope.execute(SqlOperation.SUBJECT_YEAR_EVENT_SELECT,
            () -> queryAuxiliaryTemplateInitialSubjects(scope, eventId, year, versionCode, requiredSubjects));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT EXISTS(SELECT 1 FROM `${scope.accountingSubjectYearEventTable}` WHERE
        """ + AUXILIARY_INITIAL_EVENT + """
          AND event_id=#{eventId}
          AND JSON_CONTAINS(source_snapshot_json, CAST(#{requiredSubjects} AS JSON), '$.subjects')=1)
        """)
    boolean queryAuxiliaryTemplateInitialSubjects(@Param("scope") AuxiliaryManagementAccessService.Access scope,
        @Param("eventId") long eventId, @Param("year") int year, @Param("versionCode") String versionCode,
        @Param("requiredSubjects") String requiredSubjects);

    /** 报表模板绑定所需的实际企业逻辑版本身份，不读取页面版科目权限。 */
    record ReportTemplateVersionBinding(String versionCode, int originYear) { }

    /** 真实启用年度关系及其父版本计数；缺父版本或重复事实由服务拒绝。 */
    record ReportTemplateActiveYearBinding(int year, String versionCode, String status,
        Integer activeYear, long versionIdentityCount) { }

    /** 公共科目版本年度事实；version_code跨年重复时调用方拒绝歧义。 */
    record SystemReportTemplateSubjectVersion(int year, String versionCode, String status, String effectiveYears) {
        public SystemReportTemplateSubjectVersion(int year, String versionCode, String status) {
            this(year, versionCode, status, null);
        }
    }

    default List<ReportTemplateVersionBinding> findReportTemplateVersionBinding(
        ReportWriteScope scope, String versionCode) {
        if (scope == null || versionCode == null || versionCode.isBlank()) {
            throw new TenantLifecycleFenceException("报表模板科目版本绑定无效");
        }
        return withReportWriteSelect(scope, () -> queryReportTemplateVersionBinding(scope, versionCode),
            BusinessTableAccess.select("accounting_subject_version"));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="versionAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_subject_version')"/>
        SELECT version_code AS versionCode, origin_year AS originYear
        FROM `${scope.getTable(versionAccess)}`
        WHERE version_code=#{versionCode} AND BINARY version_code=BINARY #{versionCode}
          AND code_retired=0 AND BINARY lifecycle_status IN ('DRAFT','ACTIVE')
        ORDER BY BINARY version_code LIMIT 2
        </script>
        """)
    List<ReportTemplateVersionBinding> queryReportTemplateVersionBinding(
        @Param("scope") ReportWriteScope scope, @Param("versionCode") String versionCode);

    default List<ReportTemplateActiveYearBinding> findReportTemplateActiveYearBindings(ReportWriteScope scope, int year) {
        if (scope == null) throw new TenantLifecycleFenceException("报表模板活动科目年度读取作用域无效");
        if (year <= 0) throw new TenantLifecycleFenceException("报表模板活动科目年度无效");
        return withReportWriteSelect(scope, () -> queryReportTemplateActiveYearBindings(scope, year),
            BusinessTableAccess.select("accounting_subject_year_version"),
            BusinessTableAccess.select("accounting_subject_version"));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="yearVersionAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_subject_year_version')"/>
        <bind name="versionAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_subject_version')"/>
        SELECT yv.year, yv.version_code AS versionCode, yv.status, yv.active_year AS activeYear,
          (SELECT COUNT(*) FROM `${scope.getTable(versionAccess)}` v
           WHERE BINARY v.version_code=BINARY yv.version_code AND v.code_retired=0 AND BINARY v.lifecycle_status='ACTIVE') AS versionIdentityCount
        FROM `${scope.getTable(yearVersionAccess)}` yv
        WHERE yv.year=#{year} AND yv.status='启用' AND yv.active_year=yv.year
        ORDER BY yv.year, BINARY yv.version_code LIMIT 2
        </script>
        """)
    List<ReportTemplateActiveYearBinding> queryReportTemplateActiveYearBindings(
        @Param("scope") ReportWriteScope scope, @Param("year") int year);

    default List<SystemReportTemplateSubjectVersion> findSystemReportTemplateSubjectVersion(
        SystemReportTemplateWriteScope scope, String versionCode) {
        if (scope == null || versionCode == null || versionCode.isBlank()) {
            throw new TenantLifecycleFenceException("公共报表模板科目版本绑定无效");
        }
        scope.beforeSql();
        try {
            return querySystemReportTemplateSubjectVersion(scope, versionCode);
        } finally { scope.afterSql(); }
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantTableRouteService$SystemReportTemplateWriteScope@requireForSql(scope, @com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('platform_system_subject_version'))"/>
        <bind name="table" value="checked.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('platform_system_subject_version'))"/>
        SELECT year, version_code AS versionCode, status, effective_years AS effectiveYears FROM `${table}`
        WHERE version_code=#{versionCode} AND BINARY version_code=BINARY #{versionCode}
        ORDER BY year LIMIT 2 FOR SHARE
        </script>
        """)
    List<SystemReportTemplateSubjectVersion> querySystemReportTemplateSubjectVersion(
        @Param("scope") SystemReportTemplateWriteScope scope, @Param("versionCode") String versionCode);

    record VersionIdentity(String versionCode, int originYear, Integer autoReuse, String originalCreatedAtIso,
        String lifecycleStatus, Integer codeRetired) {
        boolean available() { return Integer.valueOf(0).equals(codeRetired); }
    }

    record SystemSubjectPresetVersionRow(int year, String versionCode, String status, String effectiveYears,
        Integer autoReuse, String originalCreatedAtIso) {
        AccountingSubjectVersionConfig toConfig(String tenantCode, int requestedYear) {
            if (year != requestedYear || versionCode == null || versionCode.isBlank()
                || status == null || status.isBlank() || autoReuse == null || (autoReuse != 0 && autoReuse != 1)) {
                throw new IllegalStateException("系统预置版本数据无效");
            }
            try {
                return new AccountingSubjectVersionConfig(tenantCode, year, versionCode, status, effectiveYears,
                    autoReuse == 1, java.time.Instant.parse(originalCreatedAtIso));
            } catch (java.time.format.DateTimeParseException | NullPointerException failure) {
                throw new IllegalStateException("系统预置版本原始创建时刻格式无效", failure);
            }
        }
    }

    private static <T> T withVersionManage(SubjectVersionManageScope scope, Supplier<T> query,
        BusinessTableAccess... access) {
        if (scope == null) throw new TenantLifecycleFenceException("科目版本管理作用域无效");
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

    private static <T> T withSubjectContentWrite(SubjectContentWriteScope scope, Supplier<T> query,
        BusinessTableAccess... access) {
        if (scope == null) throw new TenantLifecycleFenceException("科目内容版本读取作用域无效");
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

    default List<AccountingSubjectVersionSummaryRow> findManagedVersionSummaries(SubjectVersionManageScope scope,
        int year) {
        return withVersionManage(scope, () -> queryManagedVersionSummaries(scope, year),
            BusinessTableAccess.select("accounting_subject_year_version"),
            BusinessTableAccess.select("accounting_subject_version"));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="yearVersionAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_subject_year_version')"/>
        <bind name="versionAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_subject_version')"/>
        SELECT yv.year, yv.version_code, yv.status, yv.effective_years, yv.original_year_created_at_iso,
               yv.active_year, v.auto_reuse, COALESCE(v.origin_year, 0) AS origin_year,
               v.original_created_at_iso, v.lifecycle_status
        FROM `${scope.getTable(yearVersionAccess)}` yv
        LEFT JOIN `${scope.getTable(versionAccess)}` v ON BINARY v.version_code=BINARY yv.version_code AND v.code_retired=0
        WHERE yv.year=#{year}
        ORDER BY BINARY yv.version_code
        </script>
        """)
    List<AccountingSubjectVersionSummaryRow> queryManagedVersionSummaries(
        @Param("scope") SubjectVersionManageScope scope, @Param("year") int year);

    default List<AccountingSubjectVersionSummaryRow> findContentVersionSummaries(
        SubjectContentWriteScope scope, int year) {
        return withSubjectContentWrite(scope, () -> queryContentVersionSummaries(scope, year),
            BusinessTableAccess.select("accounting_subject_year_version"),
            BusinessTableAccess.select("accounting_subject_version"));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="yearVersionAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_subject_year_version')"/>
        <bind name="versionAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_subject_version')"/>
        SELECT yv.year, yv.version_code, yv.status, yv.effective_years, yv.original_year_created_at_iso,
               yv.active_year, v.auto_reuse, COALESCE(v.origin_year, 0) AS origin_year,
               v.original_created_at_iso, v.lifecycle_status
        FROM `${scope.getTable(yearVersionAccess)}` yv
        LEFT JOIN `${scope.getTable(versionAccess)}` v ON BINARY v.version_code=BINARY yv.version_code AND v.code_retired=0
        WHERE yv.year=#{year}
        ORDER BY BINARY yv.version_code
        </script>
        """)
    List<AccountingSubjectVersionSummaryRow> queryContentVersionSummaries(
        @Param("scope") SubjectContentWriteScope scope, @Param("year") int year);

    default boolean isContentVersionUsedInOtherYear(SubjectContentWriteScope scope, int year, String versionCode) {
        return withSubjectContentWrite(scope, () -> queryContentVersionUsedInOtherYear(scope, year, versionCode),
            BusinessTableAccess.select("accounting_subject_year_version"),
            BusinessTableAccess.select("accounting_subject"));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="yearVersionAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_subject_year_version')"/>
        <bind name="subjectAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_subject')"/>
        SELECT EXISTS (
            SELECT 1 FROM `${scope.getTable(yearVersionAccess)}`
            WHERE year&lt;&gt;#{year} AND BINARY version_code=BINARY #{versionCode}
        ) OR EXISTS (
            SELECT 1 FROM `${scope.getTable(subjectAccess)}`
            WHERE year&lt;&gt;#{year} AND BINARY version_code=BINARY #{versionCode}
        )
        </script>
        """)
    boolean queryContentVersionUsedInOtherYear(@Param("scope") SubjectContentWriteScope scope,
        @Param("year") int year, @Param("versionCode") String versionCode);

    default boolean hasManagedVersionsBefore(SubjectVersionManageScope scope, int year) {
        return withVersionManage(scope, () -> queryManagedVersionsBefore(scope, year),
            BusinessTableAccess.select("accounting_subject_version"));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT COUNT(*) > 0 FROM `${scope.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_subject_version'))}`
        WHERE code_retired=0 AND origin_year < #{year}
        """)
    boolean queryManagedVersionsBefore(@Param("scope") SubjectVersionManageScope scope,
        @Param("year") int year);

    default List<AccountingSubjectVersionSummaryRow> findInitializationVersionSummaries(
        SubjectInitializationScope scope, int year) {
        return withSubjectInitialization(scope, () -> queryInitializationVersionSummaries(scope, year),
            BusinessTableAccess.select("accounting_subject_year_version"),
            BusinessTableAccess.select("accounting_subject_version"));
    }

    private static <T> T withSubjectInitialization(SubjectInitializationScope scope, Supplier<T> query,
        BusinessTableAccess... access) {
        if (scope == null) throw new TenantLifecycleFenceException("科目初始化版本作用域无效");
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
        if (scope == null) throw new TenantLifecycleFenceException("科目预置版本来源作用域无效");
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
        if (scope == null) throw new TenantLifecycleFenceException("系统科目预置版本作用域无效");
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

    // 保留主档缺失或已退役的年度关系供领域校验，避免补初始化把关系断裂误判为空年度。
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="yearVersionAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_subject_year_version')"/>
        <bind name="versionAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_subject_version')"/>
        SELECT yv.year, yv.version_code, yv.status, yv.effective_years, yv.original_year_created_at_iso,
               yv.active_year, v.auto_reuse, COALESCE(v.origin_year, 0) AS origin_year,
               v.original_created_at_iso, v.lifecycle_status
        FROM `${scope.getTable(yearVersionAccess)}` yv
        LEFT JOIN `${scope.getTable(versionAccess)}` v ON BINARY v.version_code=BINARY yv.version_code AND v.code_retired=0
        WHERE yv.year=#{year}
        ORDER BY BINARY yv.version_code
        </script>
        """)
    List<AccountingSubjectVersionSummaryRow> queryInitializationVersionSummaries(
        @Param("scope") SubjectInitializationScope scope, @Param("year") int year);

    default int insertInitializedVersionIdentity(SubjectInitializationScope scope, String versionCode,
        int originYear, boolean autoReuse, String originalCreatedAtIso) {
        return withSubjectInitialization(scope, () -> insertInitializedVersionIdentityRow(scope, versionCode,
            originYear, autoReuse ? 1 : 0, originalCreatedAtIso),
            BusinessTableAccess.insert("accounting_subject_version"));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="versionAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('accounting_subject_version')"/>
        INSERT INTO `${scope.getTable(versionAccess)}` (version_code, origin_year, auto_reuse, original_created_at_iso, lifecycle_status)
        VALUES (#{versionCode}, #{originYear}, #{autoReuse}, #{originalCreatedAtIso}, 'ACTIVE')
        </script>
        """)
    int insertInitializedVersionIdentityRow(@Param("scope") SubjectInitializationScope scope,
        @Param("versionCode") String versionCode, @Param("originYear") int originYear,
        @Param("autoReuse") int autoReuse, @Param("originalCreatedAtIso") String originalCreatedAtIso);

    default int insertInitializedYearVersion(SubjectInitializationScope scope, int year, String versionCode,
        String status, String effectiveYears, String originalYearCreatedAtIso) {
        return withSubjectInitialization(scope, () -> insertInitializedYearVersionRow(scope, year, versionCode,
            status, effectiveYears, originalYearCreatedAtIso),
            BusinessTableAccess.insert("accounting_subject_year_version"));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="yearVersionAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('accounting_subject_year_version')"/>
        INSERT INTO `${scope.getTable(yearVersionAccess)}`
            (year, version_code, status, effective_years, original_year_created_at_iso)
        VALUES (#{year}, #{versionCode}, #{status}, #{effectiveYears}, #{originalYearCreatedAtIso})
        </script>
        """)
    int insertInitializedYearVersionRow(@Param("scope") SubjectInitializationScope scope,
        @Param("year") int year, @Param("versionCode") String versionCode, @Param("status") String status,
        @Param("effectiveYears") String effectiveYears,
        @Param("originalYearCreatedAtIso") String originalYearCreatedAtIso);

    default int appendInitializationYearEvent(SubjectInitializationScope scope, AccountingSubjectYearEventRow event) {
        return withSubjectInitialization(scope, () -> insertInitializationYearEventRow(scope, event),
            BusinessTableAccess.insert("accounting_subject_year_event"));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="eventAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('accounting_subject_year_event')"/>
        INSERT INTO `${scope.getTable(eventAccess)}`
            (year, version_code, action_code, effective_at_iso, source_snapshot_json,
             operator_identifier, change_reason)
        VALUES (#{event.year}, #{event.versionCode}, #{event.actionCode}, #{event.effectiveAtIso},
                #{event.sourceSnapshotJson}, #{event.operatorIdentifier}, #{event.changeReason})
        </script>
        """)
    int insertInitializationYearEventRow(@Param("scope") SubjectInitializationScope scope,
        @Param("event") AccountingSubjectYearEventRow event);

    default boolean hasInitializationVersionsBefore(SubjectInitializationScope scope, int year) {
        return withSubjectInitialization(scope, () -> queryInitializationVersionsBefore(scope, year),
            BusinessTableAccess.select("accounting_subject_year_version"));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="yearVersionAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_subject_year_version')"/>
        SELECT EXISTS (SELECT 1 FROM `${scope.getTable(yearVersionAccess)}` WHERE year &lt; #{year})
        </script>
        """)
    boolean queryInitializationVersionsBefore(@Param("scope") SubjectInitializationScope scope,
        @Param("year") int year);

    default List<AccountingSubjectVersionSummaryRow> findProvisioningVersionSummaries(
        ProvisioningContext context, int year) {
        return withProvisioning(context, () -> queryProvisioningVersionSummaries(context, year));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="yearVersionTable" value="@com.fms.tenant.TenantTableRouteService@provisioningAccountingSubjectYearVersionTable(context)"/>
        <bind name="versionTable" value="@com.fms.tenant.TenantTableRouteService@provisioningAccountingSubjectVersionTable(context)"/>
        SELECT yv.year, yv.version_code, yv.status, yv.effective_years, yv.original_year_created_at_iso,
               yv.active_year, v.auto_reuse, v.origin_year, v.original_created_at_iso, v.lifecycle_status
        FROM `${yearVersionTable}` yv
        INNER JOIN `${versionTable}` v ON BINARY v.version_code=BINARY yv.version_code AND v.code_retired=0
        WHERE yv.year=#{year}
        ORDER BY BINARY yv.version_code
        </script>
        """)
    List<AccountingSubjectVersionSummaryRow> queryProvisioningVersionSummaries(
        @Param("context") ProvisioningContext context, @Param("year") int year);

    default List<String> findInitializationOccupiedVersionCodes(SubjectInitializationScope scope, int year) {
        scope.requireWriteYear(year);
        String prefix = scope.getTenantCode() + "-" + year + "-v";
        return withSubjectInitialization(scope, () -> queryInitializationOccupiedVersionCodes(scope, prefix),
            BusinessTableAccess.select("accounting_subject_version"));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="access" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_subject_version')"/>
        SELECT version_code FROM `${scope.getTable(access)}`
        WHERE BINARY LEFT(version_code, CHAR_LENGTH(#{prefix})) = BINARY #{prefix}
        </script>
        """)
    List<String> queryInitializationOccupiedVersionCodes(@Param("scope") SubjectInitializationScope scope,
        @Param("prefix") String prefix);

    default List<String> findProvisioningOccupiedVersionCodes(ProvisioningContext context, int year) {
        String prefix = context.tenantCode() + "-" + year + "-v";
        return withProvisioning(context, () -> queryProvisioningOccupiedVersionCodes(context, prefix));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="versionTable" value="@com.fms.tenant.TenantTableRouteService@provisioningAccountingSubjectVersionTable(context)"/>
        SELECT version_code FROM `${versionTable}`
        WHERE BINARY LEFT(version_code, CHAR_LENGTH(#{prefix})) = BINARY #{prefix}
        </script>
        """)
    List<String> queryProvisioningOccupiedVersionCodes(@Param("context") ProvisioningContext context,
        @Param("prefix") String prefix);

    default List<SystemSubjectPresetVersionRow> lockSystemPresetCandidatesForInitialization(
        SubjectInitializationScope scope, int year) {
        return withSubjectPresetSource(scope, () -> querySystemPresetCandidatesForInitialization(scope, year),
            BusinessTableAccess.select("accounting_subject_year_version"),
            BusinessTableAccess.select("accounting_subject_version"));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="versionAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_subject_version')"/>
        SELECT year, version_code, status, effective_years, auto_reuse, original_created_at_iso
        FROM `${scope.getSystemTable(versionAccess)}`
        WHERE year=#{year}
        ORDER BY BINARY version_code FOR SHARE
        </script>
        """)
    List<SystemSubjectPresetVersionRow> querySystemPresetCandidatesForInitialization(
        @Param("scope") SubjectInitializationScope scope, @Param("year") int year);

    default List<SystemSubjectPresetVersionRow> lockProvisioningSystemPresetCandidates(
        ProvisioningContext context, int year) {
        return withProvisioning(context, () -> queryProvisioningSystemPresetCandidates(context, year));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="versionTable" value="@com.fms.tenant.TenantTableRouteService@provisioningSystemAccountingSubjectVersionTable(context)"/>
        SELECT year, version_code, status, effective_years, auto_reuse, original_created_at_iso
        FROM `${versionTable}`
        WHERE year=#{year} AND BINARY version_code=BINARY #{context.frozenSubjectPresetVersionCode}
        ORDER BY BINARY version_code FOR SHARE
        </script>
        """)
    List<SystemSubjectPresetVersionRow> queryProvisioningSystemPresetCandidates(
        @Param("context") ProvisioningContext context, @Param("year") int year);

    default List<SystemSubjectPresetVersionRow> findSystemPresetVersions(SystemSubjectPresetScope scope, int year) {
        return withSystemSubjectPreset(scope, () -> queryManagedSystemPresetVersions(scope, year),
            BusinessTableAccess.select("platform_system_subject_version"));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT year, version_code, status, effective_years, auto_reuse, original_created_at_iso
        FROM `${scope.getSystemTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('platform_system_subject_version'))}`
        WHERE year=#{year} ORDER BY BINARY version_code
        """)
    List<SystemSubjectPresetVersionRow> queryManagedSystemPresetVersions(
        @Param("scope") SystemSubjectPresetScope scope, @Param("year") int year);

    default List<SystemSubjectPresetVersionRow> lockSystemPresetVersionForCopy(SystemSubjectPresetScope scope,
        int year, String versionCode) {
        return withSystemSubjectPreset(scope, () -> queryManagedSystemPresetVersionForCopy(scope, year, versionCode),
            BusinessTableAccess.select("platform_system_subject_version"));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT year, version_code, status, effective_years, auto_reuse, original_created_at_iso
        FROM `${scope.getSystemTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('platform_system_subject_version'))}`
        WHERE year=#{year} AND BINARY version_code=BINARY #{versionCode} FOR SHARE
        """)
    List<SystemSubjectPresetVersionRow> queryManagedSystemPresetVersionForCopy(
        @Param("scope") SystemSubjectPresetScope scope, @Param("year") int year,
        @Param("versionCode") String versionCode);

    default List<SystemSubjectPresetVersionRow> lockSystemPresetVersionForStatusChange(SystemSubjectPresetScope scope,
        int year, String versionCode) {
        return withSystemSubjectPreset(scope, () -> queryManagedSystemPresetVersionForStatusChange(scope,
            year, versionCode), BusinessTableAccess.select("platform_system_subject_version"));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT year, version_code, status, effective_years, auto_reuse, original_created_at_iso
        FROM `${scope.getSystemTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('platform_system_subject_version'))}`
        WHERE year=#{year} AND BINARY version_code=BINARY #{versionCode} FOR UPDATE
        """)
    List<SystemSubjectPresetVersionRow> queryManagedSystemPresetVersionForStatusChange(
        @Param("scope") SystemSubjectPresetScope scope, @Param("year") int year,
        @Param("versionCode") String versionCode);

    record SystemPresetCopyVersion(int year, String versionCode, String status, String effectiveYears,
        boolean autoReuse, String originalCreatedAtIso) { }

    default int insertSystemPresetVersion(SystemSubjectPresetScope scope, AccountingSubjectVersionConfig config) {
        return insertSystemPresetCopyVersion(scope, new SystemPresetCopyVersion(config.year(), config.versionCode(),
            config.status(), config.effectiveYears(), config.autoReuse(), config.createdAt().toString()));
    }

    default int insertSystemPresetCopyVersion(SystemSubjectPresetScope scope, SystemPresetCopyVersion config) {
        return withSystemSubjectPreset(scope, () -> insertManagedSystemPresetVersion(scope, config,
            config.originalCreatedAtIso()), BusinessTableAccess.insert("platform_system_subject_version"));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        INSERT INTO `${scope.getSystemTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('platform_system_subject_version'))}`
            (year, version_code, status, effective_years, auto_reuse, original_created_at_iso)
        VALUES (#{config.year}, #{config.versionCode}, #{config.status}, #{config.effectiveYears},
            #{config.autoReuse}, #{originalCreatedAtIso})
        """)
    int insertManagedSystemPresetVersion(@Param("scope") SystemSubjectPresetScope scope,
        @Param("config") SystemPresetCopyVersion config,
        @Param("originalCreatedAtIso") String originalCreatedAtIso);

    default int updateSystemPresetVersionStatus(SystemSubjectPresetScope scope, int year, String versionCode,
        String status) {
        return withSystemSubjectPreset(scope, () -> updateManagedSystemPresetVersionStatus(scope, year,
            versionCode, status), BusinessTableAccess.update("platform_system_subject_version"));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Update("""
        UPDATE `${scope.getSystemTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@update('platform_system_subject_version'))}`
        SET status=#{status} WHERE year=#{year} AND BINARY version_code=BINARY #{versionCode}
        """)
    int updateManagedSystemPresetVersionStatus(@Param("scope") SystemSubjectPresetScope scope,
        @Param("year") int year, @Param("versionCode") String versionCode, @Param("status") String status);

    default List<SystemSubjectPresetVersionRow> lockSystemPresetVersionsForEnterpriseCopy(
        SubjectVersionManageScope scope, int year) {
        return withSubjectPresetSource(scope, () -> querySystemPresetVersionsForEnterpriseCopy(scope, year),
            BusinessTableAccess.select("accounting_subject_version"));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT year, version_code, status, effective_years, auto_reuse, original_created_at_iso
        FROM `${scope.getSystemTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_subject_version'))}`
        WHERE year=#{year} ORDER BY BINARY version_code FOR SHARE
        """)
    List<SystemSubjectPresetVersionRow> querySystemPresetVersionsForEnterpriseCopy(
        @Param("scope") SubjectVersionManageScope scope, @Param("year") int year);

    default int insertProvisionedVersionIdentity(ProvisioningContext context, String versionCode,
        int originYear, boolean autoReuse, String originalCreatedAtIso) {
        return withProvisioning(context, () -> insertProvisionedVersionIdentityRow(context, versionCode,
            originYear, autoReuse ? 1 : 0, originalCreatedAtIso));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="versionTable" value="@com.fms.tenant.TenantTableRouteService@provisioningAccountingSubjectVersionTable(context)"/>
        INSERT INTO `${versionTable}` (version_code, origin_year, auto_reuse, original_created_at_iso, lifecycle_status)
        VALUES (#{versionCode}, #{originYear}, #{autoReuse}, #{originalCreatedAtIso}, 'ACTIVE')
        </script>
        """)
    int insertProvisionedVersionIdentityRow(@Param("context") ProvisioningContext context,
        @Param("versionCode") String versionCode, @Param("originYear") int originYear,
        @Param("autoReuse") int autoReuse, @Param("originalCreatedAtIso") String originalCreatedAtIso);

    default int insertProvisionedYearVersion(ProvisioningContext context, int year, String versionCode,
        String status, String effectiveYears, String originalYearCreatedAtIso) {
        return withProvisioning(context, () -> insertProvisionedYearVersionRow(context, year, versionCode,
            status, effectiveYears, originalYearCreatedAtIso));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="yearVersionTable" value="@com.fms.tenant.TenantTableRouteService@provisioningAccountingSubjectYearVersionTable(context)"/>
        INSERT INTO `${yearVersionTable}`
            (year, version_code, status, effective_years, original_year_created_at_iso)
        VALUES (#{year}, #{versionCode}, #{status}, #{effectiveYears}, #{originalYearCreatedAtIso})
        </script>
        """)
    int insertProvisionedYearVersionRow(@Param("context") ProvisioningContext context,
        @Param("year") int year, @Param("versionCode") String versionCode, @Param("status") String status,
        @Param("effectiveYears") String effectiveYears,
        @Param("originalYearCreatedAtIso") String originalYearCreatedAtIso);

    default int appendProvisionedYearEvent(ProvisioningContext context, AccountingSubjectYearEventRow event) {
        return withProvisioning(context, () -> insertProvisionedYearEventRow(context, event));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="eventTable" value="@com.fms.tenant.TenantTableRouteService@provisioningAccountingSubjectYearEventTable(context)"/>
        INSERT INTO `${eventTable}`
            (year, version_code, action_code, effective_at_iso, source_snapshot_json,
             operator_identifier, change_reason)
        VALUES (#{event.year}, #{event.versionCode}, #{event.actionCode}, #{event.effectiveAtIso},
                #{event.sourceSnapshotJson}, #{event.operatorIdentifier}, #{event.changeReason})
        </script>
        """)
    int insertProvisionedYearEventRow(@Param("context") ProvisioningContext context,
        @Param("event") AccountingSubjectYearEventRow event);

    default List<AccountingSubjectVersionSummaryRow> lockManagedVersionsForYear(SubjectVersionManageScope scope,
        int year) {
        return withVersionManage(scope, () -> queryManagedVersionsForUpdate(scope, year),
            BusinessTableAccess.select("accounting_subject_year_version"),
            BusinessTableAccess.select("accounting_subject_version"));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="yearVersionAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_subject_year_version')"/>
        <bind name="versionAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_subject_version')"/>
        SELECT yv.year, yv.version_code, yv.status, yv.effective_years, yv.original_year_created_at_iso,
               yv.active_year, v.auto_reuse, v.origin_year, v.original_created_at_iso, v.lifecycle_status
        FROM `${scope.getTable(yearVersionAccess)}` yv
        INNER JOIN `${scope.getTable(versionAccess)}` v ON BINARY v.version_code=BINARY yv.version_code AND v.code_retired=0
        WHERE yv.year=#{year}
        ORDER BY BINARY yv.version_code FOR UPDATE
        </script>
        """)
    List<AccountingSubjectVersionSummaryRow> queryManagedVersionsForUpdate(
        @Param("scope") SubjectVersionManageScope scope, @Param("year") int year);

    default VersionIdentity lockManagedVersionIdentity(SubjectVersionManageScope scope, String versionCode) {
        return withVersionManage(scope, () -> queryManagedVersionIdentity(scope, versionCode),
            BusinessTableAccess.select("accounting_subject_version"));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="versionAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_subject_version')"/>
        SELECT version_code, origin_year, auto_reuse, original_created_at_iso, lifecycle_status, code_retired
        FROM `${scope.getTable(versionAccess)}`
        WHERE BINARY version_code=BINARY #{versionCode}
        FOR UPDATE
        </script>
        """)
    VersionIdentity queryManagedVersionIdentity(@Param("scope") SubjectVersionManageScope scope,
        @Param("versionCode") String versionCode);

    default List<AccountingSubjectYearVersionRow> lockVersionYearsForArchive(SubjectVersionManageScope scope, String versionCode) {
        return withVersionManage(scope, () -> queryVersionYearsForArchive(scope, versionCode),
            BusinessTableAccess.select("accounting_subject_year_version"));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="access" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_subject_year_version')"/>
        SELECT year, version_code, status, effective_years, original_year_created_at_iso, active_year, create_time, update_time
        FROM `${scope.getTable(access)}`
        WHERE BINARY version_code=BINARY #{versionCode}
        ORDER BY year FOR UPDATE
        </script>
        """)
    List<AccountingSubjectYearVersionRow> queryVersionYearsForArchive(@Param("scope") SubjectVersionManageScope scope,
        @Param("versionCode") String versionCode);

    default int transitionLifecycle(SubjectVersionManageScope scope, String versionCode, String before, String after) {
        boolean enable = scope.getAction() == TenantTableRouteService.SubjectVersionManageAction.ENABLE
            && "DRAFT".equals(before) && "ACTIVE".equals(after);
        boolean archive = scope.getAction() == TenantTableRouteService.SubjectVersionManageAction.ARCHIVE
            && "ACTIVE".equals(before) && "ARCHIVED".equals(after);
        if (!enable && !archive) throw new TenantLifecycleFenceException("科目逻辑版本生命周期转换权限无效");
        return withVersionManage(scope, () -> updateLifecycle(scope, versionCode, before, after),
            BusinessTableAccess.update("accounting_subject_version"));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Update("""
        <script>
        <bind name="access" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@update('accounting_subject_version')"/>
        UPDATE `${scope.getTable(access)}` SET lifecycle_status=#{after}
        WHERE BINARY version_code=BINARY #{versionCode} AND code_retired=0 AND BINARY lifecycle_status=BINARY #{before}
        </script>
        """)
    int updateLifecycle(@Param("scope") SubjectVersionManageScope scope, @Param("versionCode") String versionCode,
        @Param("before") String before, @Param("after") String after);

    default boolean isManagedVersionUsedInOtherYear(SubjectVersionManageScope scope, int year, String versionCode) {
        return withVersionManage(scope, () -> queryManagedVersionUsedInOtherYear(scope, year, versionCode, true),
            BusinessTableAccess.select("accounting_subject_year_version"),
            BusinessTableAccess.select("accounting_subject"));
    }

    default boolean hasManagedVersionRelationInOtherYear(SubjectVersionManageScope scope, int year, String versionCode) {
        if (scope == null || scope.getAction() != TenantTableRouteService.SubjectVersionManageAction.DELETE) {
            throw new TenantLifecycleFenceException("科目版本删除缺少原动作能力");
        }
        return withVersionManage(scope, () -> queryManagedVersionUsedInOtherYear(scope, year, versionCode, false),
            BusinessTableAccess.select("accounting_subject_year_version"));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="yearVersionAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_subject_year_version')"/>
        SELECT EXISTS (
            SELECT 1 FROM `${scope.getTable(yearVersionAccess)}`
            WHERE year&lt;&gt;#{year} AND BINARY version_code=BINARY #{versionCode}
        )
        <if test="includeSubjects">
            <bind name="subjectAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_subject')"/>
            OR EXISTS (
                SELECT 1 FROM `${scope.getTable(subjectAccess)}`
                WHERE year&lt;&gt;#{year} AND BINARY version_code=BINARY #{versionCode}
            )
        </if>
        </script>
        """)
    boolean queryManagedVersionUsedInOtherYear(@Param("scope") SubjectVersionManageScope scope,
        @Param("year") int year, @Param("versionCode") String versionCode,
        @Param("includeSubjects") boolean includeSubjects);

    default int insertVersionIdentity(SubjectVersionManageScope scope, String versionCode, int originYear,
        boolean autoReuse, String originalCreatedAtIso) {
        return withVersionManage(scope, () -> insertVersionIdentityRow(scope, versionCode, originYear,
            autoReuse ? 1 : 0, originalCreatedAtIso), BusinessTableAccess.insert("accounting_subject_version"));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="versionAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('accounting_subject_version')"/>
        INSERT INTO `${scope.getTable(versionAccess)}`
            (version_code, origin_year, auto_reuse, original_created_at_iso, lifecycle_status)
        VALUES (#{versionCode}, #{originYear}, #{autoReuse}, #{originalCreatedAtIso}, 'DRAFT')
        </script>
        """)
    int insertVersionIdentityRow(@Param("scope") SubjectVersionManageScope scope,
        @Param("versionCode") String versionCode, @Param("originYear") int originYear,
        @Param("autoReuse") int autoReuse, @Param("originalCreatedAtIso") String originalCreatedAtIso);

    default int updateVersionIdentityAutoReuse(SubjectVersionManageScope scope, String versionCode,
        boolean autoReuse) {
        return withVersionManage(scope, () -> updateVersionIdentityAutoReuseRow(scope, versionCode,
            autoReuse ? 1 : 0), BusinessTableAccess.update("accounting_subject_version"));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Update("""
        <script>
        <bind name="versionAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@update('accounting_subject_version')"/>
        UPDATE `${scope.getTable(versionAccess)}` SET auto_reuse=#{autoReuse}
        WHERE BINARY version_code=BINARY #{versionCode} AND code_retired=0
        </script>
        """)
    int updateVersionIdentityAutoReuseRow(@Param("scope") SubjectVersionManageScope scope,
        @Param("versionCode") String versionCode, @Param("autoReuse") int autoReuse);

    default int retireVersionCode(SubjectVersionManageScope scope, String versionCode) {
        if (scope == null || scope.getAction() != TenantTableRouteService.SubjectVersionManageAction.DELETE) {
            throw new TenantLifecycleFenceException("占用已删除版本码缺少原删除动作能力");
        }
        return withVersionManage(scope, () -> retireVersionCodeRow(scope, versionCode),
            BusinessTableAccess.update("accounting_subject_version"));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Update("""
        <script>
        <bind name="versionAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@update('accounting_subject_version')"/>
        UPDATE `${scope.getTable(versionAccess)}` SET code_retired=1
        WHERE BINARY version_code=BINARY #{versionCode} AND code_retired=0
        </script>
        """)
    int retireVersionCodeRow(@Param("scope") SubjectVersionManageScope scope,
        @Param("versionCode") String versionCode);

    default int insertYearVersion(SubjectVersionManageScope scope, int year, String versionCode,
        String status, String effectiveYears, String originalYearCreatedAtIso) {
        return withVersionManage(scope, () -> insertYearVersionRow(scope, year, versionCode,
            status, effectiveYears, originalYearCreatedAtIso),
            BusinessTableAccess.insert("accounting_subject_year_version"));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="yearVersionAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('accounting_subject_year_version')"/>
        INSERT INTO `${scope.getTable(yearVersionAccess)}`
            (year, version_code, status, effective_years, original_year_created_at_iso)
        VALUES (#{year}, #{versionCode}, #{status}, #{effectiveYears}, #{originalYearCreatedAtIso})
        </script>
        """)
    int insertYearVersionRow(@Param("scope") SubjectVersionManageScope scope, @Param("year") int year,
        @Param("versionCode") String versionCode, @Param("status") String status,
        @Param("effectiveYears") String effectiveYears,
        @Param("originalYearCreatedAtIso") String originalYearCreatedAtIso);

    default int updateYearVersion(SubjectVersionManageScope scope, int year, String versionCode,
        String status, String effectiveYears) {
        return withVersionManage(scope, () -> updateYearVersionRow(scope, year, versionCode, status, effectiveYears),
            BusinessTableAccess.update("accounting_subject_year_version"));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Update("""
        <script>
        <bind name="yearVersionAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@update('accounting_subject_year_version')"/>
        UPDATE `${scope.getTable(yearVersionAccess)}` SET status=#{status}, effective_years=#{effectiveYears}
        WHERE year=#{year} AND BINARY version_code=BINARY #{versionCode}
        </script>
        """)
    int updateYearVersionRow(@Param("scope") SubjectVersionManageScope scope, @Param("year") int year,
        @Param("versionCode") String versionCode, @Param("status") String status,
        @Param("effectiveYears") String effectiveYears);

    default int deleteYearVersion(SubjectVersionManageScope scope, int year, String versionCode) {
        return withVersionManage(scope, () -> deleteYearVersionRow(scope, year, versionCode),
            BusinessTableAccess.delete("accounting_subject_year_version"));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Delete("""
        <script>
        <bind name="yearVersionAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@delete('accounting_subject_year_version')"/>
        DELETE FROM `${scope.getTable(yearVersionAccess)}`
        WHERE year=#{year} AND BINARY version_code=BINARY #{versionCode}
        </script>
        """)
    int deleteYearVersionRow(@Param("scope") SubjectVersionManageScope scope, @Param("year") int year,
        @Param("versionCode") String versionCode);

    default AccountingSubjectYearEventRow appendYearEvent(SubjectVersionManageScope scope, AccountingSubjectYearEventRow event) {
        var key = new YearEventKey();
        int inserted = withVersionManage(scope, () -> insertYearEventRow(scope, event, key),
            BusinessTableAccess.insert("accounting_subject_year_event"));
        if (inserted != 1 || key.getEventId() == null || key.getEventId() <= 0) {
            throw new TenantLifecycleFenceException("科目版本年度事件未确认写入");
        }
        var written = withVersionManage(scope, () -> selectWrittenYearEvent(scope, key.getEventId()),
            BusinessTableAccess.select("accounting_subject_year_event"));
        if (written == null || written.eventId() != key.getEventId()) {
            throw new TenantLifecycleFenceException("科目版本年度事件编号读回不一致");
        }
        return written;
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE, useGeneratedKeys = true,
        keyProperty = "key.eventId", keyColumn = "event_id")
    @Insert("""
        <script>
        <bind name="eventAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('accounting_subject_year_event')"/>
        INSERT INTO `${scope.getTable(eventAccess)}`
            (year, version_code, action_code, effective_at_iso, source_snapshot_json,
             operator_identifier, change_reason)
        VALUES (#{event.year}, #{event.versionCode}, #{event.actionCode}, #{event.effectiveAtIso},
                #{event.sourceSnapshotJson}, #{event.operatorIdentifier}, #{event.changeReason})
        </script>
        """)
    int insertYearEventRow(@Param("scope") SubjectVersionManageScope scope,
        @Param("event") AccountingSubjectYearEventRow event, @Param("key") YearEventKey key);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "event_id", javaType = long.class, id = true),
        @Arg(column = "year", javaType = int.class),
        @Arg(column = "version_code", javaType = String.class),
        @Arg(column = "action_code", javaType = String.class),
        @Arg(column = "effective_at_iso", javaType = String.class),
        @Arg(column = "source_snapshot_json", javaType = String.class),
        @Arg(column = "operator_identifier", javaType = String.class),
        @Arg(column = "change_reason", javaType = String.class),
        @Arg(column = "create_time", javaType = java.time.LocalDateTime.class)
    })
    @Select("""
        <script>
        <bind name="eventAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_subject_year_event')"/>
        SELECT event_id, year, version_code, action_code, effective_at_iso, source_snapshot_json,
               operator_identifier, change_reason, create_time
        FROM `${scope.getTable(eventAccess)}` WHERE event_id=#{eventId}
        </script>
        """)
    AccountingSubjectYearEventRow selectWrittenYearEvent(@Param("scope") SubjectVersionManageScope scope,
        @Param("eventId") long eventId);

    final class YearEventKey {
        private Long eventId;

        public Long getEventId() { return eventId; }
        public void setEventId(Long eventId) { this.eventId = eventId; }
    }

    default boolean hasVersionManagedYearEvents(SubjectVersionManageScope scope, int year, String versionCode) {
        if (scope == null || year < 0 || versionCode == null || versionCode.isBlank()) {
            throw new TenantLifecycleFenceException("科目年度事件检查目标无效");
        }
        return withVersionManage(scope, () -> queryHasVersionManagedYearEvents(scope, year, versionCode),
            BusinessTableAccess.select("accounting_subject_year_event"));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="eventAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_subject_year_event')"/>
        SELECT EXISTS (
            SELECT 1 FROM `${scope.getTable(eventAccess)}`
            WHERE <if test="year > 0">year=#{year} AND </if>BINARY version_code=BINARY #{versionCode}
        )
        </script>
        """)
    boolean queryHasVersionManagedYearEvents(@Param("scope") SubjectVersionManageScope scope,
        @Param("year") int year, @Param("versionCode") String versionCode);

    default List<AccountingSubjectYearVersionRow> findReportYearTarget(ReportReadScope scope, int year) {
        return withReportReadSelect(scope,
            () -> queryReportYearTarget(scope, year),
            BusinessTableAccess.select("accounting_subject_year_version"),
            BusinessTableAccess.select("accounting_subject_version"));
    }

    default List<AccountingSubjectYearVersionRow> findReportYearTarget(ReportWriteScope scope, int year) {
        return withReportWriteSelect(scope,
            () -> queryReportYearTargetForWrite(scope, year),
            BusinessTableAccess.select("accounting_subject_year_version"),
            BusinessTableAccess.select("accounting_subject_version"));
    }

    private static <T> T withReportReadSelect(ReportReadScope scope, java.util.function.Supplier<T> query,
        BusinessTableAccess... access) {
        if (scope == null) throw new TenantLifecycleFenceException("报表科目年度读取作用域无效");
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

    private static <T> T withReportWriteSelect(ReportWriteScope scope, java.util.function.Supplier<T> query,
        BusinessTableAccess... access) {
        if (scope == null) throw new TenantLifecycleFenceException("报表科目写入事务年度读取作用域无效");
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
        <bind name="yearVersionAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_subject_year_version')"/>
        <bind name="versionAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_subject_version')"/>
        SELECT yv.year, yv.version_code, yv.status, yv.effective_years,
               yv.original_year_created_at_iso, yv.active_year, yv.create_time, yv.update_time
        FROM `${scope.getTable(yearVersionAccess)}` yv
        INNER JOIN `${scope.getTable(versionAccess)}` v ON BINARY v.version_code=BINARY yv.version_code AND v.code_retired=0
        WHERE yv.year=#{year} AND yv.active_year=#{year} AND yv.status='启用' AND BINARY v.lifecycle_status='ACTIVE'
        ORDER BY BINARY yv.version_code LIMIT 2
        </script>
        """)
    List<AccountingSubjectYearVersionRow> queryReportYearTarget(@Param("scope") ReportReadScope scope,
        @Param("year") int year);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="yearVersionAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_subject_year_version')"/>
        <bind name="versionAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_subject_version')"/>
        SELECT yv.year, v.version_code AS version_code, yv.status, yv.effective_years,
               yv.original_year_created_at_iso, yv.active_year, yv.create_time, yv.update_time
        FROM `${scope.getTable(yearVersionAccess)}` yv
        LEFT JOIN `${scope.getTable(versionAccess)}` v ON BINARY v.version_code=BINARY yv.version_code
            AND v.code_retired=0 AND BINARY v.lifecycle_status='ACTIVE'
        WHERE yv.year=#{year} AND (yv.active_year IS NOT NULL OR BINARY yv.status&lt;&gt;'停用')
        ORDER BY BINARY yv.version_code LIMIT 2
        </script>
        """)
    List<AccountingSubjectYearVersionRow> queryReportYearTargetForWrite(@Param("scope") ReportWriteScope scope,
        @Param("year") int year);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT version_code, origin_year, auto_reuse, original_created_at_iso, create_time, update_time
        FROM `${route.accountingSubjectVersionTable}` WHERE code_retired=0 ORDER BY BINARY version_code
        """)
    List<AccountingSubjectVersionRow> findVersions(@Param("route") TenantTableRouteService.Route route);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT version_code, origin_year, auto_reuse, original_created_at_iso, create_time, update_time
        FROM `${route.accountingSubjectVersionTable}`
        WHERE version_code=#{versionCode} AND BINARY version_code=BINARY #{versionCode} AND code_retired=0
        """)
    AccountingSubjectVersionRow findVersion(@Param("route") TenantTableRouteService.Route route,
        @Param("versionCode") String versionCode);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT year, version_code, status, effective_years, original_year_created_at_iso,
               active_year, create_time, update_time
        FROM `${route.accountingSubjectYearVersionTable}` WHERE year=#{year} ORDER BY BINARY version_code
        """)
    List<AccountingSubjectYearVersionRow> findYearVersions(@Param("route") TenantTableRouteService.Route route,
        @Param("year") int year);

    default List<AccountingSubjectYearVersionRow> findBusinessYearTarget(
        @Param("scope") AccountingYearLookupScope scope, @Param("requestedYear") int requestedYear) {
        if (scope == null) throw new IllegalArgumentException("业务年度读取范围无效");
        scope.beforeSql();
        boolean claimed = false;
        Throwable failure = null;
        try {
            AccountingYearLookupScope.requireForSql(scope);
            claimed = true;
            return queryBusinessYearTarget(scope, requestedYear);
        } catch (RuntimeException | Error rejected) {
            failure = rejected;
            throw rejected;
        } finally {
            if (claimed) cleanup(scope::afterSql, failure);
            else if (failure != null) cleanup(scope::close, failure);
        }
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    // 保留异常的年度关系，由调用方严格拒绝。只有确实没有启用关系时，业务写入才返回统一的缺年版提示。
    @Select("""
        SELECT yv.year, v.version_code AS version_code, yv.status, yv.effective_years,
               yv.original_year_created_at_iso, yv.active_year, yv.create_time, yv.update_time
        FROM `${scope.accountingSubjectYearVersionTable}` yv
        LEFT JOIN `${scope.accountingSubjectVersionTable}` v
            ON BINARY v.version_code=BINARY yv.version_code AND v.code_retired=0 AND BINARY v.lifecycle_status='ACTIVE'
        WHERE yv.year=#{requestedYear} AND (yv.active_year IS NOT NULL OR BINARY yv.status<>'停用')
        ORDER BY BINARY yv.version_code
        """)
    List<AccountingSubjectYearVersionRow> queryBusinessYearTarget(
        @Param("scope") AccountingYearLookupScope scope, @Param("requestedYear") int requestedYear);

    default List<AccountingSubjectYearVersionRow> findAssetBusinessYearTarget(
        AssetBusinessScope scope, int requestedYear) {
        scope.beforeSql();
        try {
            AssetBusinessScope sqlScope = AssetBusinessScope.requireForSql(scope,
                BusinessTableAccess.select("accounting_subject_year_version"),
                BusinessTableAccess.select("accounting_subject_version"));
            return queryAssetBusinessYearTarget(sqlScope, requestedYear);
        } finally {
            scope.afterSql();
        }
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="yearVersionAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_subject_year_version')"/>
        <bind name="versionAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_subject_version')"/>
        SELECT yv.year, v.version_code AS version_code, yv.status, yv.effective_years,
               yv.original_year_created_at_iso, yv.active_year, yv.create_time, yv.update_time
        FROM `${scope.getTable(yearVersionAccess)}` yv
        LEFT JOIN `${scope.getTable(versionAccess)}` v
            ON BINARY v.version_code=BINARY yv.version_code AND v.code_retired=0 AND BINARY v.lifecycle_status='ACTIVE'
        WHERE yv.year=#{requestedYear} AND (yv.active_year IS NOT NULL OR BINARY yv.status&lt;&gt;'停用')
        ORDER BY BINARY yv.version_code
        LIMIT 2
        </script>
        """)
    List<AccountingSubjectYearVersionRow> queryAssetBusinessYearTarget(
        @Param("scope") AssetBusinessScope scope, @Param("requestedYear") int requestedYear);

    default List<AccountingSubjectYearVersionRow> findFundBusinessYearTarget(
        FundBusinessScope scope, int requestedYear) {
        scope.beforeSql();
        try {
            FundBusinessScope sqlScope = FundBusinessScope.requireForSql(scope,
                BusinessTableAccess.select("accounting_subject_year_version"),
                BusinessTableAccess.select("accounting_subject_version"));
            return queryFundBusinessYearTarget(sqlScope, requestedYear);
        } finally {
            scope.afterSql();
        }
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="yearVersionAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_subject_year_version')"/>
        <bind name="versionAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_subject_version')"/>
        SELECT yv.year, v.version_code AS version_code, yv.status, yv.effective_years,
               yv.original_year_created_at_iso, yv.active_year, yv.create_time, yv.update_time
        FROM `${scope.getTable(yearVersionAccess)}` yv
        LEFT JOIN `${scope.getTable(versionAccess)}` v
            ON BINARY v.version_code=BINARY yv.version_code AND v.code_retired=0 AND BINARY v.lifecycle_status='ACTIVE'
        WHERE yv.year=#{requestedYear} AND (yv.active_year IS NOT NULL OR BINARY yv.status&lt;&gt;'停用')
        ORDER BY BINARY yv.version_code
        LIMIT 2
        </script>
        """)
    List<AccountingSubjectYearVersionRow> queryFundBusinessYearTarget(
        @Param("scope") FundBusinessScope scope, @Param("requestedYear") int requestedYear);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT event_id, year, version_code, action_code, effective_at_iso, source_snapshot_json,
               operator_identifier, change_reason, create_time
        FROM `${route.accountingSubjectYearEventTable}` WHERE year=#{year} ORDER BY event_id
        """)
    List<AccountingSubjectYearEventRow> findYearEvents(@Param("route") TenantTableRouteService.Route route,
        @Param("year") int year);
}
