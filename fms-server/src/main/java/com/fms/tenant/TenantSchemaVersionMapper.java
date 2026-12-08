package com.fms.tenant;

import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 仅供正式创建事务登记已完成模板；表名只来自已签发创建上下文。 */
@Mapper
public interface TenantSchemaVersionMapper {
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checkedContext" value="@com.fms.tenant.TenantService$ProvisioningContext@requireForMapper(context)"/>
        SELECT template_code AS templateCode, template_sha256 AS templateSha256, create_time AS createTime
        FROM `${checkedContext.schemaVersionTable}` ORDER BY BINARY template_code
        </script>
        """)
    List<TenantSchemaVersionRow> selectVersions(@Param("context") TenantService.ProvisioningContext context);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="checkedContext" value="@com.fms.tenant.TenantService$ProvisioningContext@requireVersionForMapper(context, templateCode, templateSha256)"/>
        INSERT INTO `${checkedContext.schemaVersionTable}` (template_code, template_sha256)
        VALUES (#{templateCode,jdbcType=VARCHAR}, #{templateSha256,jdbcType=VARCHAR})
        </script>
        """)
    int insertVersion(@Param("context") TenantService.ProvisioningContext context,
        @Param("templateCode") String templateCode, @Param("templateSha256") String templateSha256);
}
