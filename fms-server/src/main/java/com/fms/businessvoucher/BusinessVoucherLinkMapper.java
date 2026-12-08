package com.fms.businessvoucher;

import com.fms.tenant.TenantTableRouteService.AssetBusinessScope;
import com.fms.tenant.TenantTableRouteService.BusinessTableAccess;
import com.fms.tenant.TenantTableRouteService.FundBusinessScope;
import com.fms.tenant.TenantTableRouteService.VoucherBusinessAction;
import com.fms.tenant.TenantTableRouteService.VoucherBusinessScope;
import com.fms.tenant.TenantTableRouteService.ExternalVoucherWriteScope;
import java.util.List;
import java.util.function.Supplier;
import org.apache.ibatis.annotations.DeleteProvider;
import org.apache.ibatis.annotations.InsertProvider;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.SelectProvider;
import org.apache.ibatis.annotations.UpdateProvider;

/** 模块07业务凭证关联的固定表映射。 */
@Mapper
interface BusinessVoucherLinkMapper {
    default BusinessVoucherLinkRow lockForCrossVoucherReview(
            com.fms.tenant.TenantTableRouteService.CrossTenantVoucherWriteScope scope) {
        return withSql(scope, () -> selectCrossVoucherReviewLink(scope), BusinessTableAccess.select("business_voucher_link"));
    }

    default int updateForCrossVoucherReview(
            com.fms.tenant.TenantTableRouteService.CrossTenantVoucherWriteScope scope, BusinessVoucherLinkRow row) {
        return withSql(scope, () -> updateCrossVoucherReviewLink(scope, row), BusinessTableAccess.update("business_voucher_link"));
    }

    @org.apache.ibatis.annotations.Options(useCache = false, flushCache = org.apache.ibatis.annotations.Options.FlushCachePolicy.TRUE)
    @org.apache.ibatis.annotations.Select("""
        <script>
        <bind name="access" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('business_voucher_link')"/>
        SELECT id, business_type AS businessType, business_id AS businessId, business_action AS businessAction,
            voucher_id AS voucherId, link_status AS linkStatus, business_revision AS businessRevision,
            voucher_revision AS voucherRevision, difference_status AS differenceStatus,
            created_at AS createdAt, updated_at AS updatedAt
        FROM `${scope.getTable(access)}` WHERE voucher_id=#{scope.voucherId} ORDER BY id LIMIT 1 FOR UPDATE
        </script>
        """)
    BusinessVoucherLinkRow selectCrossVoucherReviewLink(
        @Param("scope") com.fms.tenant.TenantTableRouteService.CrossTenantVoucherWriteScope scope);

    @org.apache.ibatis.annotations.Options(useCache = false, flushCache = org.apache.ibatis.annotations.Options.FlushCachePolicy.TRUE)
    @org.apache.ibatis.annotations.Update("""
        <script>
        <bind name="access" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@update('business_voucher_link')"/>
        UPDATE `${scope.getTable(access)}` SET link_status=#{row.linkStatus}, business_revision=#{row.businessRevision},
            voucher_revision=#{row.voucherRevision}, difference_status=#{row.differenceStatus}, updated_at=#{row.updatedAt}
        WHERE id=#{row.id} AND business_type=#{row.businessType} AND business_id=#{row.businessId}
          AND business_action=#{row.businessAction} AND voucher_id=#{scope.voucherId}
        </script>
        """)
    int updateCrossVoucherReviewLink(
        @Param("scope") com.fms.tenant.TenantTableRouteService.CrossTenantVoucherWriteScope scope,
        @Param("row") BusinessVoucherLinkRow row);
    default BusinessVoucherLinkRow findByBusiness(AssetBusinessScope scope, String businessType,
        long businessId, String businessAction) {
        return withSql(scope, () -> selectByBusiness(scope, businessType, businessId, businessAction),
            BusinessTableAccess.select("business_voucher_link"));
    }

    default BusinessVoucherLinkRow findByBusiness(FundBusinessScope scope, String businessType,
        long businessId, String businessAction) {
        return withSql(scope, () -> selectByBusiness(scope, businessType, businessId, businessAction),
            BusinessTableAccess.select("business_voucher_link"));
    }

    default BusinessVoucherLinkRow findByVoucherId(FundBusinessScope scope, long voucherId) {
        return withSql(scope, () -> selectByVoucherId(scope, voucherId),
            BusinessTableAccess.select("business_voucher_link"));
    }

    default BusinessVoucherLinkRow findByVoucherId(VoucherBusinessScope scope, long voucherId) {
        return withSql(scope, () -> selectByVoucherId(scope, voucherId),
            BusinessTableAccess.select("business_voucher_link"));
    }

    default boolean hasReferenceForRestore(VoucherBusinessScope scope, long voucherId) {
        scope.requireVoucherStateTarget(voucherId, VoucherBusinessAction.VOUCHER_RESTORE);
        return withSql(scope, () -> countByVoucherId(scope, voucherId), BusinessTableAccess.select("business_voucher_link")) > 0;
    }

    default long countForPermanentDelete(VoucherBusinessScope scope, long voucherId) {
        scope.requirePermanentDeleteTarget(voucherId);
        return withSql(scope, () -> countByVoucherId(scope, voucherId), BusinessTableAccess.select("business_voucher_link"));
    }

    default List<BusinessVoucherLinkRow> lockForDraftEdit(VoucherBusinessScope scope, long voucherId) {
        scope.requireDraftEditTarget(voucherId);
        return withSql(scope, () -> lockVoucherLinks(scope, voucherId), BusinessTableAccess.select("business_voucher_link"));
    }

    default List<BusinessVoucherLinkRow> lockForVoucherVoid(VoucherBusinessScope scope, long voucherId) {
        scope.requireVoucherStateTarget(voucherId, VoucherBusinessAction.VOUCHER_VOID);
        return withSql(scope, () -> lockVoucherLinks(scope, voucherId), BusinessTableAccess.select("business_voucher_link"));
    }

    default int voidLinks(VoucherBusinessScope scope, long voucherId, String changedAt) {
        scope.requireVoucherStateTarget(voucherId, VoucherBusinessAction.VOUCHER_VOID);
        return withSql(scope, () -> voidVoucherLinks(scope, voucherId, changedAt),
            BusinessTableAccess.update("business_voucher_link"));
    }

    default int markDraftLinksChanged(VoucherBusinessScope scope, long voucherId, String changedAt) {
        scope.requireDraftEditTarget(voucherId);
        return withSql(scope, () -> markVoucherLinksChanged(scope, voucherId, changedAt),
            BusinessTableAccess.update("business_voucher_link"));
    }

    default BusinessVoucherLinkRow findByVoucherId(ExternalVoucherWriteScope scope, long voucherId) {
        return withSql(scope, () -> selectByVoucherId(scope, voucherId),
            BusinessTableAccess.select("business_voucher_link"));
    }

    default BusinessVoucherLinkRow findById(FundBusinessScope scope, long linkId) {
        return withSql(scope, () -> selectById(scope, linkId),
            BusinessTableAccess.select("business_voucher_link"));
    }

    default BusinessVoucherLinkRow findById(AssetBusinessScope scope, long linkId) {
        return withSql(scope, () -> selectById(scope, linkId),
            BusinessTableAccess.select("business_voucher_link"));
    }

    default int insert(FundBusinessScope scope, BusinessVoucherLinkRow row) {
        return withSql(scope, () -> insertRow(scope, row),
            BusinessTableAccess.insert("business_voucher_link"));
    }

    default int insert(AssetBusinessScope scope, BusinessVoucherLinkRow row) {
        return withSql(scope, () -> insertRow(scope, row),
            BusinessTableAccess.insert("business_voucher_link"));
    }

    default int update(FundBusinessScope scope, BusinessVoucherLinkRow row) {
        return withSql(scope, () -> updateRow(scope, row),
            BusinessTableAccess.update("business_voucher_link"));
    }

    default int update(AssetBusinessScope scope, BusinessVoucherLinkRow row) {
        return withSql(scope, () -> updateRow(scope, row),
            BusinessTableAccess.update("business_voucher_link"));
    }

    default int update(VoucherBusinessScope scope, BusinessVoucherLinkRow row) {
        return withSql(scope, () -> updateRow(scope, row),
            BusinessTableAccess.update("business_voucher_link"));
    }

    default int update(ExternalVoucherWriteScope scope, BusinessVoucherLinkRow row) {
        return withSql(scope, () -> updateRow(scope, row),
            BusinessTableAccess.update("business_voucher_link"));
    }

    default int delete(FundBusinessScope scope, BusinessVoucherLinkRow row) {
        return withSql(scope, () -> deleteRow(scope, row),
            BusinessTableAccess.delete("business_voucher_link"));
    }

    @SelectProvider(type = BusinessVoucherLinkSqlProvider.class, method = "selectByBusiness")
    BusinessVoucherLinkRow selectByBusiness(@Param("scope") Object scope,
        @Param("businessType") String businessType, @Param("businessId") long businessId,
        @Param("businessAction") String businessAction);

    @SelectProvider(type = BusinessVoucherLinkSqlProvider.class, method = "selectByVoucherId")
    BusinessVoucherLinkRow selectByVoucherId(@Param("scope") Object scope, @Param("voucherId") long voucherId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @SelectProvider(type = BusinessVoucherLinkSqlProvider.class, method = "countByVoucherId")
    long countByVoucherId(@Param("scope") VoucherBusinessScope scope, @Param("voucherId") long voucherId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @SelectProvider(type = BusinessVoucherLinkSqlProvider.class, method = "lockVoucherLinks")
    List<BusinessVoucherLinkRow> lockVoucherLinks(@Param("scope") VoucherBusinessScope scope, @Param("voucherId") long voucherId);

    @UpdateProvider(type = BusinessVoucherLinkSqlProvider.class, method = "markVoucherLinksChanged")
    int markVoucherLinksChanged(@Param("scope") VoucherBusinessScope scope, @Param("voucherId") long voucherId,
        @Param("changedAt") String changedAt);

    @UpdateProvider(type = BusinessVoucherLinkSqlProvider.class, method = "voidVoucherLinks")
    int voidVoucherLinks(@Param("scope") VoucherBusinessScope scope, @Param("voucherId") long voucherId,
        @Param("changedAt") String changedAt);

    @SelectProvider(type = BusinessVoucherLinkSqlProvider.class, method = "selectById")
    BusinessVoucherLinkRow selectById(@Param("scope") Object scope, @Param("linkId") long linkId);

    @InsertProvider(type = BusinessVoucherLinkSqlProvider.class, method = "insert")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE,
        useGeneratedKeys = true, keyProperty = "row.id", keyColumn = "id")
    int insertRow(@Param("scope") Object scope, @Param("row") BusinessVoucherLinkRow row);

    @UpdateProvider(type = BusinessVoucherLinkSqlProvider.class, method = "update")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    int updateRow(@Param("scope") Object scope, @Param("row") BusinessVoucherLinkRow row);

    @DeleteProvider(type = BusinessVoucherLinkSqlProvider.class, method = "delete")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    int deleteRow(@Param("scope") Object scope, @Param("row") BusinessVoucherLinkRow row);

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
        else if (scope instanceof ExternalVoucherWriteScope external) external.beforeSql();
        else if (scope instanceof com.fms.tenant.TenantTableRouteService.CrossTenantVoucherWriteScope cross) cross.beforeSql();
        else throw new IllegalArgumentException("业务凭证固定表作用域无效");
    }

    private static void requireForSql(Object scope, BusinessTableAccess... access) {
        if (scope instanceof AssetBusinessScope asset) AssetBusinessScope.requireForSql(asset, access);
        else if (scope instanceof FundBusinessScope fund) FundBusinessScope.requireForSql(fund, access);
        else if (scope instanceof VoucherBusinessScope voucher) VoucherBusinessScope.requireForSql(voucher, access);
        else if (scope instanceof ExternalVoucherWriteScope external) ExternalVoucherWriteScope.requireForSql(external, access);
        else if (scope instanceof com.fms.tenant.TenantTableRouteService.CrossTenantVoucherWriteScope cross) com.fms.tenant.TenantTableRouteService.CrossTenantVoucherWriteScope.requireForSql(cross, access);
        else throw new IllegalArgumentException("业务凭证固定表作用域无效");
    }

    private static void afterSql(Object scope) {
        if (scope instanceof AssetBusinessScope asset) asset.afterSql();
        else if (scope instanceof FundBusinessScope fund) fund.afterSql();
        else if (scope instanceof VoucherBusinessScope voucher) voucher.afterSql();
        else if (scope instanceof ExternalVoucherWriteScope external) external.afterSql();
        else if (scope instanceof com.fms.tenant.TenantTableRouteService.CrossTenantVoucherWriteScope cross) cross.afterSql();
        else throw new IllegalArgumentException("业务凭证固定表作用域无效");
    }

    private static void close(Object scope) {
        if (scope instanceof AssetBusinessScope asset) asset.close();
        else if (scope instanceof FundBusinessScope fund) fund.close();
        else if (scope instanceof VoucherBusinessScope voucher) voucher.close();
        else if (scope instanceof ExternalVoucherWriteScope external) external.close();
        else if (scope instanceof com.fms.tenant.TenantTableRouteService.CrossTenantVoucherWriteScope cross) cross.close();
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

    final class BusinessVoucherLinkRow {
        public Long id;
        public String businessType;
        public Long businessId;
        public String businessAction;
        public Long voucherId;
        public String linkStatus;
        public Long businessRevision;
        public Long voucherRevision;
        public String differenceStatus;
        public String createdAt;
        public String updatedAt;
    }
}
