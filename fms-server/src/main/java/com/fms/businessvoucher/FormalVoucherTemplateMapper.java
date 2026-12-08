package com.fms.businessvoucher;

import static com.fms.businessvoucher.FormalVoucherTemplateSqlProvider.CHANGE_INSERT;
import static com.fms.businessvoucher.FormalVoucherTemplateSqlProvider.CHANGE_READ;
import static com.fms.businessvoucher.FormalVoucherTemplateSqlProvider.TEMPLATE_INSERT;
import static com.fms.businessvoucher.FormalVoucherTemplateSqlProvider.TEMPLATE_READ;
import static com.fms.businessvoucher.FormalVoucherTemplateSqlProvider.TEMPLATE_UPDATE;
import static com.fms.businessvoucher.FormalVoucherTemplateSqlProvider.TYPE_READ;

import com.fms.tenant.TenantService.ProvisioningContext;
import com.fms.tenant.TenantTableRouteService.BusinessTableAccess;
import com.fms.tenant.TenantTableRouteService.PeriodBusinessScope;
import com.fms.tenant.TenantTableRouteService.VoucherBusinessScope;
import java.util.List;
import java.util.function.Supplier;
import org.apache.ibatis.annotations.InsertProvider;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.SelectProvider;
import org.apache.ibatis.annotations.UpdateProvider;

@Mapper
interface FormalVoucherTemplateMapper {
    default List<TemplateRow> listCurrent(VoucherBusinessScope scope) {
        return withSql(scope, () -> selectCurrent(scope), TEMPLATE_READ);
    }

    default TemplateRow find(VoucherBusinessScope scope, long templateId) {
        return withSql(scope, () -> selectTemplate(scope, templateId), TEMPLATE_READ);
    }

    default int insert(VoucherBusinessScope scope, TemplateRow row) {
        return withSql(scope, () -> insertTemplate(scope, row), TEMPLATE_INSERT);
    }

    default int update(VoucherBusinessScope scope, TemplateRow row) {
        return withSql(scope, () -> updateTemplate(scope, row), TEMPLATE_UPDATE);
    }

    default ChangeRow latest(VoucherBusinessScope scope, long templateId) {
        return withSql(scope, () -> selectLatest(scope, templateId), TEMPLATE_READ, CHANGE_READ);
    }

    default ChangeRow version(VoucherBusinessScope scope, long templateId, String versionNo) {
        return withSql(scope, () -> selectVersion(scope, templateId, versionNo), TEMPLATE_READ, CHANGE_READ);
    }

    default List<ChangeRow> findAdoptions(VoucherBusinessScope scope, long operatorUserId, String requestKey) {
        return withSql(scope, () -> selectAdoptions(scope, operatorUserId, requestKey), TEMPLATE_READ, CHANGE_READ);
    }

    default int append(VoucherBusinessScope scope, ChangeRow row) {
        return withSql(scope, () -> insertChange(scope, row), TEMPLATE_READ, CHANGE_INSERT);
    }

    default ChangeRow findChange(VoucherBusinessScope scope, long templateId, long changeId) {
        return withSql(scope, () -> selectChange(scope, templateId, changeId), TEMPLATE_READ, CHANGE_READ);
    }

    default List<String> enabledTypeForPeriod(PeriodBusinessScope scope, String typeCode) {
        return withPeriodSql(scope, () -> selectEnabledTypeForPeriod(scope, typeCode), TYPE_READ);
    }

    default List<ChangeRow> currentForInitialization(VoucherBusinessScope scope, FormalVoucherTemplateService.SourcePreset source) {
        scope.requireInitializationVoucherTemplates();
        return withSql(scope, () -> selectCurrentForInitialization(scope, source), TEMPLATE_READ, CHANGE_READ);
    }

    @SelectProvider(type = FormalVoucherTemplateSqlProvider.class, method = "selectSameSourceCurrent")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    List<ChangeRow> selectCurrentForInitialization(@Param("scope") VoucherBusinessScope scope,
        @Param("source") FormalVoucherTemplateService.SourcePreset source);

    default List<ChangeRow> currentForPeriod(PeriodBusinessScope scope, FormalVoucherTemplateService.SourcePreset source) {
        return withPeriodSql(scope, () -> selectCurrentForPeriod(scope, source), TEMPLATE_READ, CHANGE_READ);
    }

    default int insertForPeriod(PeriodBusinessScope scope, TemplateRow row) {
        return withPeriodSql(scope, () -> insertPeriodTemplate(scope, row), TEMPLATE_INSERT);
    }

    default TemplateRow findForPeriod(PeriodBusinessScope scope, long templateId) {
        return withPeriodSql(scope, () -> selectPeriodTemplate(scope, templateId), TEMPLATE_READ);
    }

    default int appendForPeriod(PeriodBusinessScope scope, ChangeRow row) {
        return withPeriodSql(scope, () -> insertPeriodChange(scope, row), TEMPLATE_READ, CHANGE_INSERT);
    }

    default ChangeRow findChangeForPeriod(PeriodBusinessScope scope, long templateId, long changeId) {
        return withPeriodSql(scope, () -> selectPeriodChange(scope, templateId, changeId), TEMPLATE_READ, CHANGE_READ);
    }

    @SelectProvider(type = FormalVoucherTemplateSqlProvider.class, method = "selectCurrent")
    @Options(useCache = false)
    List<TemplateRow> selectCurrent(@Param("scope") VoucherBusinessScope scope);

    @SelectProvider(type = FormalVoucherTemplateSqlProvider.class, method = "selectTemplate")
    @Options(useCache = false)
    TemplateRow selectTemplate(@Param("scope") VoucherBusinessScope scope, @Param("templateId") long templateId);

    @InsertProvider(type = FormalVoucherTemplateSqlProvider.class, method = "insertTemplate")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE,
        useGeneratedKeys = true, keyProperty = "row.id", keyColumn = "id")
    int insertTemplate(@Param("scope") VoucherBusinessScope scope, @Param("row") TemplateRow row);

    @UpdateProvider(type = FormalVoucherTemplateSqlProvider.class, method = "updateTemplate")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    int updateTemplate(@Param("scope") VoucherBusinessScope scope, @Param("row") TemplateRow row);

    @SelectProvider(type = FormalVoucherTemplateSqlProvider.class, method = "selectLatest")
    @Options(useCache = false)
    ChangeRow selectLatest(@Param("scope") VoucherBusinessScope scope, @Param("templateId") long templateId);

    @SelectProvider(type = FormalVoucherTemplateSqlProvider.class, method = "selectVersion")
    @Options(useCache = false)
    ChangeRow selectVersion(@Param("scope") VoucherBusinessScope scope, @Param("templateId") long templateId,
        @Param("versionNo") String versionNo);

    @SelectProvider(type = FormalVoucherTemplateSqlProvider.class, method = "selectAdoptions")
    @Options(useCache = false)
    List<ChangeRow> selectAdoptions(@Param("scope") VoucherBusinessScope scope,
        @Param("operatorUserId") long operatorUserId, @Param("requestKey") String requestKey);

    @InsertProvider(type = FormalVoucherTemplateSqlProvider.class, method = "insertChange")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE,
        useGeneratedKeys = true, keyProperty = "row.id", keyColumn = "id")
    int insertChange(@Param("scope") VoucherBusinessScope scope, @Param("row") ChangeRow row);

    @SelectProvider(type = FormalVoucherTemplateSqlProvider.class, method = "selectChange")
    @Options(useCache = false)
    ChangeRow selectChange(@Param("scope") VoucherBusinessScope scope, @Param("templateId") long templateId,
        @Param("changeId") long changeId);

    @SelectProvider(type = FormalVoucherTemplateSqlProvider.class, method = "selectEnabledTypeForPeriod")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    List<String> selectEnabledTypeForPeriod(@Param("periodScope") PeriodBusinessScope scope, @Param("typeCode") String typeCode);

    @SelectProvider(type = FormalVoucherTemplateSqlProvider.class, method = "selectSameSourceCurrent")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    List<ChangeRow> selectCurrentForPeriod(@Param("periodScope") PeriodBusinessScope scope,
        @Param("source") FormalVoucherTemplateService.SourcePreset source);

    @InsertProvider(type = FormalVoucherTemplateSqlProvider.class, method = "insertTemplate")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE,
        useGeneratedKeys = true, keyProperty = "row.id", keyColumn = "id")
    int insertPeriodTemplate(@Param("periodScope") PeriodBusinessScope scope, @Param("row") TemplateRow row);

    @SelectProvider(type = FormalVoucherTemplateSqlProvider.class, method = "selectTemplate")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    TemplateRow selectPeriodTemplate(@Param("periodScope") PeriodBusinessScope scope, @Param("templateId") long templateId);

    @InsertProvider(type = FormalVoucherTemplateSqlProvider.class, method = "insertChange")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE,
        useGeneratedKeys = true, keyProperty = "row.id", keyColumn = "id")
    int insertPeriodChange(@Param("periodScope") PeriodBusinessScope scope, @Param("row") ChangeRow row);

    @SelectProvider(type = FormalVoucherTemplateSqlProvider.class, method = "selectChange")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    ChangeRow selectPeriodChange(@Param("periodScope") PeriodBusinessScope scope, @Param("templateId") long templateId,
        @Param("changeId") long changeId);

    @SelectProvider(type = FormalVoucherTemplateSqlProvider.class, method = "selectCurrent")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    List<TemplateRow> listForProvisioning(@Param("context") ProvisioningContext context);

    @SelectProvider(type = FormalVoucherTemplateSqlProvider.class, method = "selectTemplate")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    TemplateRow findForProvisioning(@Param("context") ProvisioningContext context, @Param("templateId") long templateId);

    @InsertProvider(type = FormalVoucherTemplateSqlProvider.class, method = "insertTemplate")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE,
        useGeneratedKeys = true, keyProperty = "row.id", keyColumn = "id")
    int insertForProvisioning(@Param("context") ProvisioningContext context, @Param("row") TemplateRow row);

    @InsertProvider(type = FormalVoucherTemplateSqlProvider.class, method = "insertChange")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE,
        useGeneratedKeys = true, keyProperty = "row.id", keyColumn = "id")
    int appendForProvisioning(@Param("context") ProvisioningContext context, @Param("row") ChangeRow row);

    @SelectProvider(type = FormalVoucherTemplateSqlProvider.class, method = "selectChange")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    ChangeRow findChangeForProvisioning(@Param("context") ProvisioningContext context, @Param("templateId") long templateId,
        @Param("changeId") long changeId);

    private static <T> T withPeriodSql(PeriodBusinessScope scope, Supplier<T> query, BusinessTableAccess... accesses) {
        scope.requireCarryForwardAdoption();
        scope.beforeSql();
        boolean claimed = false;
        Throwable failure = null;
        try {
            PeriodBusinessScope.requireForSql(scope, accesses);
            claimed = true;
            return query.get();
        } catch (RuntimeException | Error thrown) {
            failure = thrown;
            throw thrown;
        } finally {
            try {
                if (claimed) scope.afterSql();
                else scope.close();
            } catch (RuntimeException | Error cleanupFailure) {
                if (failure == null) throw cleanupFailure;
                failure.addSuppressed(cleanupFailure);
            }
        }
    }

    private static <T> T withSql(VoucherBusinessScope scope, Supplier<T> query, BusinessTableAccess... accesses) {
        scope.beforeSql();
        boolean claimed = false;
        Throwable failure = null;
        try {
            VoucherBusinessScope.requireForSql(scope, accesses);
            claimed = true;
            return query.get();
        } catch (RuntimeException | Error thrown) {
            failure = thrown;
            throw thrown;
        } finally {
            try {
                if (claimed) scope.afterSql();
                else scope.close();
            } catch (RuntimeException | Error cleanupFailure) {
                if (failure == null) throw cleanupFailure;
                failure.addSuppressed(cleanupFailure);
            }
        }
    }

    final class TemplateRow {
        public Long id;
        public String templateName;
        public String businessModule;
        public String businessType;
        public String createdAt;
        public String updatedAt;
        public Integer status;
        public Integer archived;
    }

    final class ChangeRow {
        public Long id;
        public Long templateId;
        public Long operatorUserId;
        public String operationType;
        public String beforeContentJson;
        public String afterContentJson;
        public String operatorUsername;
        public String occurredAt;
        public String templateName;
        public String businessModule;
        public String businessType;
    }
}
