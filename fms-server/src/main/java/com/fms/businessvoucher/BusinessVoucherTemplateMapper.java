package com.fms.businessvoucher;

import com.fms.tenant.TenantTableRouteService.AssetBusinessScope;
import com.fms.tenant.TenantTableRouteService.BusinessTableAccess;
import com.fms.tenant.TenantTableRouteService.FundBusinessScope;
import com.fms.tenant.TenantTableRouteService.VoucherBusinessScope;
import java.util.List;
import java.util.function.Supplier;
import org.apache.ibatis.annotations.InsertProvider;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.SelectProvider;
import org.apache.ibatis.annotations.UpdateProvider;

/** 模块07仅映射既有业务MAPPING模板、历史和快照表。 */
@Mapper
interface BusinessVoucherTemplateMapper {
    default List<TemplateRow> findTemplates(AssetBusinessScope scope) {
        return withSql(scope, () -> selectTemplates(scope), BusinessTableAccess.select("voucher_template"));
    }

    default List<TemplateRow> findTemplates(FundBusinessScope scope) {
        return withSql(scope, () -> selectTemplates(scope), BusinessTableAccess.select("voucher_template"));
    }

    default List<TemplateRow> findTemplates(VoucherBusinessScope scope) {
        return withSql(scope, () -> selectTemplates(scope), BusinessTableAccess.select("voucher_template"));
    }

    default TemplateRow findTemplate(AssetBusinessScope scope, long templateId) {
        return withSql(scope, () -> selectTemplate(scope, templateId),
            BusinessTableAccess.select("voucher_template"));
    }

    default TemplateRow findTemplate(FundBusinessScope scope, long templateId) {
        return withSql(scope, () -> selectTemplate(scope, templateId),
            BusinessTableAccess.select("voucher_template"));
    }

    default TemplateRow findTemplate(VoucherBusinessScope scope, long templateId) {
        return withSql(scope, () -> selectTemplate(scope, templateId),
            BusinessTableAccess.select("voucher_template"));
    }

    default int insertTemplate(VoucherBusinessScope scope, TemplateRow row) {
        return withSql(scope, () -> insertTemplateRow(scope, row),
            BusinessTableAccess.insert("voucher_template"));
    }

    default int updateTemplate(VoucherBusinessScope scope, TemplateRow row) {
        return withSql(scope, () -> updateTemplateRow(scope, row),
            BusinessTableAccess.update("voucher_template"));
    }

    default int insertChange(VoucherBusinessScope scope, ChangeRow row) {
        return withSql(scope, () -> insertChangeRow(scope, row),
            BusinessTableAccess.insert("voucher_template_change_log"));
    }

    default ChangeRow findChange(VoucherBusinessScope scope, long templateId, long changeId) {
        return withSql(scope, () -> selectChange(scope, templateId, changeId),
            BusinessTableAccess.select("voucher_template_change_log"));
    }

    default List<ChangeRow> findChanges(VoucherBusinessScope scope, long templateId) {
        return withSql(scope, () -> selectChanges(scope, templateId),
            BusinessTableAccess.select("voucher_template_change_log"));
    }

    default ChangeRow findLatestDefinition(Object scope, long templateId) {
        return withSql(scope, () -> selectLatestDefinition(scope, templateId),
            BusinessTableAccess.select("voucher_template_change_log"));
    }

    default int insertSnapshot(AssetBusinessScope scope, SnapshotRow row) {
        return withSql(scope, () -> insertSnapshotRow(scope, row),
            BusinessTableAccess.insert("voucher_generation_snapshot"));
    }

    default int insertSnapshot(FundBusinessScope scope, SnapshotRow row) {
        return withSql(scope, () -> insertSnapshotRow(scope, row),
            BusinessTableAccess.insert("voucher_generation_snapshot"));
    }

    default SnapshotRow findSnapshotByVoucherId(AssetBusinessScope scope, long voucherId) {
        return withSql(scope, () -> selectSnapshotByVoucherId(scope, voucherId),
            BusinessTableAccess.select("voucher_generation_snapshot"));
    }

    default SnapshotRow findSnapshotByVoucherId(FundBusinessScope scope, long voucherId) {
        return withSql(scope, () -> selectSnapshotByVoucherId(scope, voucherId),
            BusinessTableAccess.select("voucher_generation_snapshot"));
    }

    default SnapshotRow findSnapshotByVoucherId(VoucherBusinessScope scope, long voucherId) {
        return withSql(scope, () -> selectSnapshotByVoucherId(scope, voucherId),
            BusinessTableAccess.select("voucher_generation_snapshot"));
    }

    default List<SnapshotRow> findSnapshotsByTemplateId(VoucherBusinessScope scope, long templateId) {
        return withSql(scope, () -> selectSnapshotsByTemplateId(scope, templateId),
            BusinessTableAccess.select("voucher_generation_snapshot"));
    }

    @SelectProvider(type = BusinessVoucherTemplateSqlProvider.class, method = "selectTemplates")
    List<TemplateRow> selectTemplates(@Param("scope") Object scope);

    @SelectProvider(type = BusinessVoucherTemplateSqlProvider.class, method = "selectTemplate")
    TemplateRow selectTemplate(@Param("scope") Object scope, @Param("templateId") long templateId);

    @InsertProvider(type = BusinessVoucherTemplateSqlProvider.class, method = "insertTemplate")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE,
        useGeneratedKeys = true, keyProperty = "row.id", keyColumn = "id")
    int insertTemplateRow(@Param("scope") Object scope, @Param("row") TemplateRow row);

    @UpdateProvider(type = BusinessVoucherTemplateSqlProvider.class, method = "updateTemplate")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    int updateTemplateRow(@Param("scope") Object scope, @Param("row") TemplateRow row);

    @InsertProvider(type = BusinessVoucherTemplateSqlProvider.class, method = "insertChange")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE,
        useGeneratedKeys = true, keyProperty = "row.id", keyColumn = "id")
    int insertChangeRow(@Param("scope") Object scope, @Param("row") ChangeRow row);

    @SelectProvider(type = BusinessVoucherTemplateSqlProvider.class, method = "selectChange")
    @Options(useCache = false)
    ChangeRow selectChange(@Param("scope") VoucherBusinessScope scope, @Param("templateId") long templateId,
        @Param("changeId") long changeId);

    @SelectProvider(type = BusinessVoucherTemplateSqlProvider.class, method = "selectChanges")
    List<ChangeRow> selectChanges(@Param("scope") Object scope, @Param("templateId") long templateId);

    @SelectProvider(type = BusinessVoucherTemplateSqlProvider.class, method = "selectLatestDefinition")
    @Options(useCache = false)
    ChangeRow selectLatestDefinition(@Param("scope") Object scope, @Param("templateId") long templateId);

    @InsertProvider(type = BusinessVoucherTemplateSqlProvider.class, method = "insertSnapshot")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE,
        useGeneratedKeys = true, keyProperty = "row.id", keyColumn = "id")
    int insertSnapshotRow(@Param("scope") Object scope, @Param("row") SnapshotRow row);

    @SelectProvider(type = BusinessVoucherTemplateSqlProvider.class, method = "selectSnapshotByVoucherId")
    SnapshotRow selectSnapshotByVoucherId(@Param("scope") Object scope, @Param("voucherId") long voucherId);

    @SelectProvider(type = BusinessVoucherTemplateSqlProvider.class, method = "selectSnapshotsByTemplateId")
    List<SnapshotRow> selectSnapshotsByTemplateId(@Param("scope") Object scope,
        @Param("templateId") long templateId);

    private static <T> T withSql(Object scope, Supplier<T> query, BusinessTableAccess... access) {
        beforeSql(scope);
        boolean claimed = false;
        Throwable failure = null;
        try {
            requireForSql(scope, access);
            claimed = true;
            return query.get();
        } catch (RuntimeException | Error thrown) {
            failure = thrown;
            throw thrown;
        } finally {
            if (claimed) completeSql(() -> afterSql(scope), failure);
            else if (failure != null) completeSql(() -> close(scope), failure);
        }
    }

    private static void beforeSql(Object scope) {
        if (scope instanceof AssetBusinessScope asset) asset.beforeSql();
        else if (scope instanceof FundBusinessScope fund) fund.beforeSql();
        else if (scope instanceof VoucherBusinessScope voucher) voucher.beforeSql();
        else throw new IllegalArgumentException("业务凭证固定表作用域无效");
    }

    private static void requireForSql(Object scope, BusinessTableAccess... access) {
        if (scope instanceof AssetBusinessScope asset) AssetBusinessScope.requireForSql(asset, access);
        else if (scope instanceof FundBusinessScope fund) FundBusinessScope.requireForSql(fund, access);
        else if (scope instanceof VoucherBusinessScope voucher) VoucherBusinessScope.requireForSql(voucher, access);
        else throw new IllegalArgumentException("业务凭证固定表作用域无效");
    }

    private static void afterSql(Object scope) {
        if (scope instanceof AssetBusinessScope asset) asset.afterSql();
        else if (scope instanceof FundBusinessScope fund) fund.afterSql();
        else if (scope instanceof VoucherBusinessScope voucher) voucher.afterSql();
        else throw new IllegalArgumentException("业务凭证固定表作用域无效");
    }

    private static void close(Object scope) {
        if (scope instanceof AssetBusinessScope asset) asset.close();
        else if (scope instanceof FundBusinessScope fund) fund.close();
        else if (scope instanceof VoucherBusinessScope voucher) voucher.close();
        else throw new IllegalArgumentException("业务凭证固定表作用域无效");
    }

    private static void completeSql(Runnable cleanup, Throwable failure) {
        try {
            cleanup.run();
        } catch (RuntimeException | Error cleanupFailure) {
            if (failure == null) throw cleanupFailure;
            failure.addSuppressed(cleanupFailure);
        }
    }

    final class TemplateRow {
        public Long id;
        public String templateName;
        public String templateType;
        public String businessModule;
        public String businessType;
        public String matchConditionJson;
        public String subjectMappingJson;
        public String subjectDirectionMappingJson;
        public String dimensionMappingJson;
        public Integer status;
        public Integer isDefault;
        public Integer autoGenerateOnSave;
        public Integer archived;
        public String createdAt;
        public String updatedAt;
    }

    final class ChangeRow {
        public Long id;
        public Long templateId;
        public String operationType;
        public String beforeContentJson;
        public String afterContentJson;
        public Long operatorUserId;
        public String operatorUsername;
        public String occurredAt;
    }

    final class SnapshotRow {
        public Long id;
        public Long voucherId;
        public Long templateId;
        public String templateName;
        public String businessType;
        public Long businessId;
        public String templateSnapshotJson;
        public String businessSnapshotJson;
        public String generationResultJson;
        public String generatedAt;
    }
}
