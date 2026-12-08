package com.fms.voucher;

import com.fms.tenant.TenantTableRouteService.BusinessTableAccess;
import com.fms.tenant.TenantTableRouteService.VoucherBusinessScope;
import java.util.function.Supplier;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface VoucherAttachmentMapper {
    BusinessTableAccess READ_NUMBER = BusinessTableAccess.select("business_number_reservation");
    BusinessTableAccess WRITE_MANIFEST = BusinessTableAccess.update("business_number_reservation");
    BusinessTableAccess WRITE_DRAFT = BusinessTableAccess.update("voucher");

    record Reservation(Long reservationId, Long voucherId, String businessNo, String manifestJson) {}

    default Reservation read(VoucherBusinessScope scope, long voucherId, boolean lock) {
        return sql(scope, READ_NUMBER, () -> queryReservation(scope, voucherId, lock));
    }

    default int save(VoucherBusinessScope scope, Reservation row, String next) {
        return sql(scope, WRITE_MANIFEST, () -> updateManifest(scope, row, next));
    }

    default int advanceDraft(VoucherBusinessScope scope, long voucherId, long expected) {
        return sql(scope, WRITE_DRAFT, () -> incrementDraftRevision(scope, voucherId, expected));
    }

    private static <T> T sql(VoucherBusinessScope scope, BusinessTableAccess access, Supplier<T> query) {
        scope.beforeSql();
        try {
            VoucherBusinessScope.requireForSql(scope, access);
            return query.get();
        } finally {
            scope.afterSql();
        }
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "reservation_id", javaType = Long.class),
        @Arg(column = "object_id", javaType = Long.class),
        @Arg(column = "business_no", javaType = String.class),
        @Arg(column = "voucher_attachment_manifest_json", javaType = String.class)
    })
    @Select("""
        <script>
        <bind name="access" value="@com.fms.voucher.VoucherAttachmentMapper@READ_NUMBER"/>
        SELECT reservation_id, object_id, business_no, voucher_attachment_manifest_json
          FROM `${scope.getTable(access)}`
         WHERE resource_code='VOUCHER' AND object_id=#{voucherId}
         <if test="lock">FOR UPDATE</if>
        </script>
        """)
    Reservation queryReservation(@Param("scope") VoucherBusinessScope scope, @Param("voucherId") long voucherId,
        @Param("lock") boolean lock);

    @Update("""
        <script>
        <bind name="access" value="@com.fms.voucher.VoucherAttachmentMapper@WRITE_MANIFEST"/>
        UPDATE `${scope.getTable(access)}` SET voucher_attachment_manifest_json=#{next,jdbcType=LONGVARCHAR}
         WHERE reservation_id=#{row.reservationId} AND resource_code='VOUCHER'
           AND object_id=#{row.voucherId} AND business_no=#{row.businessNo}
        </script>
        """)
    int updateManifest(@Param("scope") VoucherBusinessScope scope, @Param("row") Reservation row, @Param("next") String next);

    @Update("""
        <script>
        <bind name="access" value="@com.fms.voucher.VoucherAttachmentMapper@WRITE_DRAFT"/>
        UPDATE `${scope.getTable(access)}` SET draft_revision=draft_revision+1
         WHERE voucher_id=#{voucherId} AND status='草稿' AND ever_posted=0 AND draft_revision=#{expected}
        </script>
        """)
    int incrementDraftRevision(@Param("scope") VoucherBusinessScope scope, @Param("voucherId") long voucherId,
        @Param("expected") long expected);
}
