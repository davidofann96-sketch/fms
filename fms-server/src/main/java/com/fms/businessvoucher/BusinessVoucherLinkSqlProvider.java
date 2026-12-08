package com.fms.businessvoucher;

import com.fms.tenant.TenantTableRouteService.AssetBusinessScope;
import com.fms.tenant.TenantTableRouteService.BusinessTableAccess;
import com.fms.tenant.TenantTableRouteService.FundBusinessScope;
import com.fms.tenant.TenantTableRouteService.VoucherBusinessScope;
import com.fms.tenant.TenantTableRouteService.ExternalVoucherWriteScope;
import java.util.Map;

/** 固定业务关联表的SQL提供器。 */
public final class BusinessVoucherLinkSqlProvider {
    private BusinessVoucherLinkSqlProvider() {}

    public static String selectByBusiness(Map<String, Object> parameters) {
        String table = table(parameters, Operation.SELECT);
        return "SELECT id, business_type AS businessType, business_id AS businessId, "
            + "business_action AS businessAction, voucher_id AS voucherId, link_status AS linkStatus, "
            + "business_revision AS businessRevision, voucher_revision AS voucherRevision, "
            + "difference_status AS differenceStatus, created_at AS createdAt, updated_at AS updatedAt "
            + "FROM `" + table + "` WHERE business_type=#{businessType} AND business_id=#{businessId} "
            + "AND business_action=#{businessAction} ORDER BY id LIMIT 1";
    }

    public static String selectByVoucherId(Map<String, Object> parameters) {
        return selectVoucherLinks(parameters) + " LIMIT 1";
    }

    public static String lockVoucherLinks(Map<String, Object> parameters) {
        return selectVoucherLinks(parameters) + " FOR UPDATE";
    }

    private static String selectVoucherLinks(Map<String, Object> parameters) {
        String table = table(parameters, Operation.SELECT);
        return "SELECT id, business_type AS businessType, business_id AS businessId, "
            + "business_action AS businessAction, voucher_id AS voucherId, link_status AS linkStatus, "
            + "business_revision AS businessRevision, voucher_revision AS voucherRevision, "
            + "difference_status AS differenceStatus, created_at AS createdAt, updated_at AS updatedAt "
            + "FROM `" + table + "` WHERE voucher_id=#{voucherId} ORDER BY id";
    }

    public static String markVoucherLinksChanged(Map<String, Object> parameters) {
        return "UPDATE `" + table(parameters, Operation.UPDATE) + "` SET voucher_revision=voucher_revision+1, "
            + "difference_status='DIFFERENT', updated_at=#{changedAt} WHERE voucher_id=#{voucherId}";
    }

    public static String voidVoucherLinks(Map<String, Object> parameters) {
        return "UPDATE `" + table(parameters, Operation.UPDATE) + "` SET link_status='VOIDED', "
            + "updated_at=#{changedAt} WHERE voucher_id=#{voucherId}";
    }

    public static String countByVoucherId(Map<String, Object> parameters) {
        return "SELECT COUNT(*) FROM `" + table(parameters, Operation.SELECT) + "` WHERE voucher_id=#{voucherId}";
    }

    public static String selectById(Map<String, Object> parameters) {
        String table = table(parameters, Operation.SELECT);
        return "SELECT id, business_type AS businessType, business_id AS businessId, "
            + "business_action AS businessAction, voucher_id AS voucherId, link_status AS linkStatus, "
            + "business_revision AS businessRevision, voucher_revision AS voucherRevision, "
            + "difference_status AS differenceStatus, created_at AS createdAt, updated_at AS updatedAt "
            + "FROM `" + table + "` WHERE id=#{linkId}";
    }

    public static String insert(Map<String, Object> parameters) {
        String table = table(parameters, Operation.INSERT);
        return "INSERT INTO `" + table + "` (business_type, business_id, business_action, voucher_id, "
            + "link_status, business_revision, voucher_revision, difference_status, created_at, updated_at) "
            + "VALUES (#{row.businessType}, #{row.businessId}, #{row.businessAction}, #{row.voucherId}, "
            + "#{row.linkStatus}, #{row.businessRevision}, #{row.voucherRevision}, #{row.differenceStatus}, "
            + "#{row.createdAt}, #{row.updatedAt})";
    }

    public static String update(Map<String, Object> parameters) {
        String table = table(parameters, Operation.UPDATE);
        return "UPDATE `" + table + "` SET link_status=#{row.linkStatus}, "
            + "business_revision=#{row.businessRevision}, voucher_revision=#{row.voucherRevision}, "
            + "difference_status=#{row.differenceStatus}, updated_at=#{row.updatedAt} "
            + "WHERE id=#{row.id} AND business_type=#{row.businessType} AND business_id=#{row.businessId} "
            + "AND business_action=#{row.businessAction} AND voucher_id=#{row.voucherId}";
    }

    public static String delete(Map<String, Object> parameters) {
        String table = table(parameters, Operation.DELETE);
        return "DELETE FROM `" + table + "` WHERE id=#{row.id} "
            + "AND business_type=#{row.businessType} AND business_id=#{row.businessId} "
            + "AND business_action=#{row.businessAction} AND voucher_id=#{row.voucherId}";
    }

    private static String table(Map<String, Object> parameters, Operation operation) {
        Object scope = parameters.get("scope");
        BusinessTableAccess access = switch (operation) {
            case SELECT -> BusinessTableAccess.select("business_voucher_link");
            case INSERT -> BusinessTableAccess.insert("business_voucher_link");
            case UPDATE -> BusinessTableAccess.update("business_voucher_link");
            case DELETE -> BusinessTableAccess.delete("business_voucher_link");
        };
        if (scope instanceof AssetBusinessScope asset) return asset.getTable(access);
        if (scope instanceof FundBusinessScope fund) return fund.getTable(access);
        if (scope instanceof VoucherBusinessScope voucher) return voucher.getTable(access);
        if (scope instanceof ExternalVoucherWriteScope external) return external.getTable(access);
        throw new IllegalArgumentException("业务凭证固定表作用域无效");
    }

    private enum Operation { SELECT, INSERT, UPDATE, DELETE }
}
