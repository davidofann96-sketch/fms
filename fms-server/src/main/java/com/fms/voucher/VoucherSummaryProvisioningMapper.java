package com.fms.voucher;

import com.fms.tenant.TenantService.ProvisioningContext;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
interface VoucherSummaryProvisioningMapper {
    String TABLE = "`${context.voucherSummaryInitializationTable}`";

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("SELECT COUNT(*) FROM " + TABLE)
    long count(@Param("context") ProvisioningContext context);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("SELECT EXISTS(SELECT 1 FROM " + TABLE + " WHERE summary_text=#{summaryText,jdbcType=LONGVARCHAR})")
    boolean containsText(@Param("context") ProvisioningContext context, @Param("summaryText") String summaryText);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE, useGeneratedKeys = true,
        keyProperty = "row.summaryId", keyColumn = "summary_id")
    @Insert("""
        INSERT INTO `${context.voucherSummaryInitializationTable}`
            (category, summary_text, usage_count, enabled, updated_at)
        VALUES (#{row.category,jdbcType=LONGVARCHAR}, #{row.summaryText,jdbcType=LONGVARCHAR}, 0, 1,
                #{row.updatedAt,jdbcType=VARCHAR})
        """)
    int insert(@Param("context") ProvisioningContext context, @Param("row") VoucherCoreRow.Summary row);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT summary_id AS summaryId, category, summary_text AS summaryText,
               usage_count AS usageCount, enabled, updated_at AS updatedAt
        FROM `${context.voucherSummaryInitializationTable}` WHERE summary_id=#{id}
        """)
    VoucherCoreRow.Summary find(@Param("context") ProvisioningContext context, @Param("id") long id);
}
