package com.fms.tenant;

import java.util.List;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 跨企业已核关系的01模块配置来源，只读取当前目标固定配置行。 */
@Mapper
interface TenantCrossModuleAvailabilityMapper {
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "id", javaType = Object.class, typeHandler = org.apache.ibatis.type.ObjectTypeHandler.class),
        @Arg(column = "accounting_standard", javaType = String.class),
        @Arg(column = "carry_forward_method", javaType = String.class),
        @Arg(column = "config_json", javaType = String.class),
        @Arg(column = "schema_version", javaType = Object.class, typeHandler = org.apache.ibatis.type.ObjectTypeHandler.class)
    })
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantModuleAvailability$ManageRead@require(source)"/>
        SELECT id,accounting_standard,carry_forward_method,config_json,schema_version
        FROM `${checked.configTable}` WHERE id=1 LIMIT 2 FOR SHARE
        </script>
        """)
    List<TenantQueryModels.ConfigurationRow> readManagement(@Param("source") TenantModuleAvailability.ManageRead source);
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "id", javaType = Object.class, typeHandler = org.apache.ibatis.type.ObjectTypeHandler.class),
        @Arg(column = "accounting_standard", javaType = String.class),
        @Arg(column = "carry_forward_method", javaType = String.class),
        @Arg(column = "config_json", javaType = String.class),
        @Arg(column = "schema_version", javaType = Object.class, typeHandler = org.apache.ibatis.type.ObjectTypeHandler.class)
    })
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantModuleAvailability$CrossRead@require(source)"/>
        SELECT id,accounting_standard,carry_forward_method,config_json,schema_version
        FROM `${checked.configTable}` WHERE id=1 LIMIT 2 FOR SHARE
        </script>
        """)
    List<TenantQueryModels.ConfigurationRow> read(@Param("source") TenantModuleAvailability.CrossRead source);
}
