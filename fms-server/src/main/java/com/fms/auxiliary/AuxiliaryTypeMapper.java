package com.fms.auxiliary;

import com.fms.tenant.TenantTableRouteService;
import java.util.List;
import java.time.Instant;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.type.IntegerTypeHandler;
import org.apache.ibatis.type.JdbcType;

/** 辅助类型读取暂存入口；实际企业表迁移与应用接入另行验证。 */
@Mapper
public interface AuxiliaryTypeMapper {
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT dim_code, dim_name, display_name, category, preset, enabled,
               group_enabled, group_supported, sort_order, original_updated_at_iso
        FROM `${route.auxiliaryTypeTable}` ORDER BY sort_order, dim_code
        """)
    List<AuxiliaryTypeRow> findAll(@Param("route") TenantTableRouteService.Route route);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT dim_code, dim_name, display_name, category, preset, enabled,
               group_enabled, group_supported, sort_order, original_updated_at_iso
        FROM `${route.auxiliaryTypeTable}` WHERE dim_code=#{dimCode}
        """)
    AuxiliaryTypeRow findByCode(@Param("route") TenantTableRouteService.Route route, @Param("dimCode") String dimCode);

    default List<AuxiliaryTypeWriteRow> listForManagement(AuxiliaryManagementAccessService.Access access) {
        return access.execute(AuxiliaryManagementAccessService.SqlOperation.TYPE_SELECT,
            () -> queryTypesForManagement(access));
    }

    default List<AuxiliaryTypeWriteRow> findForManagement(AuxiliaryManagementAccessService.Access access,
        String dimCode) {
        return access.execute(AuxiliaryManagementAccessService.SqlOperation.TYPE_SELECT,
            () -> queryTypeForManagement(access, dimCode));
    }

    default int insertProvisionedType(AuxiliaryManagementAccessService.Access access, AuxiliaryTypeRecord type) {
        return access.execute(AuxiliaryManagementAccessService.SqlOperation.TYPE_INSERT,
            () -> insertProvisionedTypeRow(access, type.dimCode(), type.dimName(), type.displayName(),
                type.category(), type.preset() ? 1 : 0, type.enabled() ? 1 : 0,
                type.groupEnabled() ? 1 : 0, type.groupSupported() ? 1 : 0,
                type.sortOrder(), type.updatedAt().toString()));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "dim_code", javaType = String.class),
        @Arg(column = "dim_name", javaType = String.class),
        @Arg(column = "display_name", javaType = String.class),
        @Arg(column = "category", javaType = String.class),
        @Arg(column = "preset", javaType = Integer.class, jdbcType = JdbcType.TINYINT, typeHandler = IntegerTypeHandler.class),
        @Arg(column = "enabled", javaType = Integer.class, jdbcType = JdbcType.TINYINT, typeHandler = IntegerTypeHandler.class),
        @Arg(column = "group_enabled", javaType = Integer.class, jdbcType = JdbcType.TINYINT, typeHandler = IntegerTypeHandler.class),
        @Arg(column = "group_supported", javaType = Integer.class, jdbcType = JdbcType.TINYINT, typeHandler = IntegerTypeHandler.class),
        @Arg(column = "sort_order", javaType = Integer.class, jdbcType = JdbcType.INTEGER, typeHandler = IntegerTypeHandler.class),
        @Arg(column = "original_updated_at_iso", javaType = String.class)
    })
    @Select("""
        SELECT dim_code, dim_name, display_name, category, preset, enabled,
               group_enabled, group_supported, sort_order, original_updated_at_iso
          FROM `${access.auxiliaryTypeTable}`
         ORDER BY sort_order, dim_code
        """)
    List<AuxiliaryTypeWriteRow> queryTypesForManagement(
        @Param("access") AuxiliaryManagementAccessService.Access access);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "dim_code", javaType = String.class),
        @Arg(column = "dim_name", javaType = String.class),
        @Arg(column = "display_name", javaType = String.class),
        @Arg(column = "category", javaType = String.class),
        @Arg(column = "preset", javaType = Integer.class, jdbcType = JdbcType.TINYINT, typeHandler = IntegerTypeHandler.class),
        @Arg(column = "enabled", javaType = Integer.class, jdbcType = JdbcType.TINYINT, typeHandler = IntegerTypeHandler.class),
        @Arg(column = "group_enabled", javaType = Integer.class, jdbcType = JdbcType.TINYINT, typeHandler = IntegerTypeHandler.class),
        @Arg(column = "group_supported", javaType = Integer.class, jdbcType = JdbcType.TINYINT, typeHandler = IntegerTypeHandler.class),
        @Arg(column = "sort_order", javaType = Integer.class, jdbcType = JdbcType.INTEGER, typeHandler = IntegerTypeHandler.class),
        @Arg(column = "original_updated_at_iso", javaType = String.class)
    })
    @Select("""
        SELECT dim_code, dim_name, display_name, category, preset, enabled,
               group_enabled, group_supported, sort_order, original_updated_at_iso
          FROM `${access.auxiliaryTypeTable}`
         WHERE BINARY dim_code=BINARY #{dimCode}
        """)
    List<AuxiliaryTypeWriteRow> queryTypeForManagement(
        @Param("access") AuxiliaryManagementAccessService.Access access, @Param("dimCode") String dimCode);

    @Insert("""
        INSERT INTO `${access.auxiliaryTypeInsertTable}`
            (dim_code, dim_name, display_name, category, preset, enabled, group_enabled, group_supported,
             sort_order, original_updated_at_iso)
        VALUES (#{dimCode}, #{dimName}, #{displayName}, #{category}, #{preset}, #{enabled}, #{groupEnabled},
                #{groupSupported}, #{sortOrder}, #{updatedAt})
        """)
    @Options(flushCache = Options.FlushCachePolicy.TRUE)
    int insertProvisionedTypeRow(@Param("access") AuxiliaryManagementAccessService.Access access,
        @Param("dimCode") String dimCode, @Param("dimName") String dimName,
        @Param("displayName") String displayName, @Param("category") String category,
        @Param("preset") int preset, @Param("enabled") int enabled,
        @Param("groupEnabled") int groupEnabled, @Param("groupSupported") int groupSupported,
        @Param("sortOrder") int sortOrder, @Param("updatedAt") String updatedAt);
}
