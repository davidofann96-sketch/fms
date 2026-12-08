package com.fms.tenant;

import com.fms.tenant.TenantTableRouteService.ThemeSettingsScope;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
interface TenantThemeSettingsMapper {
    record State(String schemaVersion, String rootType, String selection, String receiptRootType, String receipt) {}

    String SELECT_STATE = """
        SELECT schema_version, JSON_TYPE(config_json) AS root_type,
               CAST(JSON_EXTRACT(config_json,'$.interfaceTheme') AS CHAR CHARACTER SET utf8mb4) AS selection,
               JSON_TYPE(JSON_EXTRACT(config_json,'$.interfaceThemeOperations')) AS receipt_root_type,
               CAST(JSON_EXTRACT(config_json,#{receiptPath,jdbcType=VARCHAR}) AS CHAR CHARACTER SET utf8mb4) AS receipt
        FROM `${scope.readConfigTable()}` WHERE id=1
        """;

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({@Arg(column = "schema_version", javaType = String.class),
        @Arg(column = "root_type", javaType = String.class), @Arg(column = "selection", javaType = String.class),
        @Arg(column = "receipt_root_type", javaType = String.class), @Arg(column = "receipt", javaType = String.class)})
    @Select(SELECT_STATE + " FOR UPDATE")
    State lockState(@Param("scope") ThemeSettingsScope scope, @Param("receiptPath") String receiptPath);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({@Arg(column = "schema_version", javaType = String.class),
        @Arg(column = "root_type", javaType = String.class), @Arg(column = "selection", javaType = String.class),
        @Arg(column = "receipt_root_type", javaType = String.class), @Arg(column = "receipt", javaType = String.class)})
    @Select(SELECT_STATE)
    State selectState(@Param("scope") ThemeSettingsScope scope, @Param("receiptPath") String receiptPath);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Update("""
        UPDATE `${scope.writeConfigTable()}`
        SET config_json=JSON_SET(config_json,'$.interfaceTheme',CAST(#{selection,jdbcType=VARCHAR} AS JSON))
        WHERE id=1 AND schema_version='1' AND JSON_TYPE(config_json)='OBJECT'
          AND JSON_EXTRACT(config_json,'$.interfaceTheme') <=> CAST(#{previousSelection,jdbcType=VARCHAR} AS JSON)
        """)
    int saveSelection(@Param("scope") ThemeSettingsScope scope, @Param("previousSelection") String previousSelection,
        @Param("selection") String selection);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Update("""
        UPDATE `${scope.writeConfigTable()}`
        SET config_json=JSON_INSERT(
              IF(JSON_CONTAINS_PATH(config_json,'one','$.interfaceThemeOperations'), config_json,
                 JSON_SET(config_json,'$.interfaceThemeOperations',JSON_OBJECT())),
              #{receiptPath,jdbcType=VARCHAR},CAST(#{receipt,jdbcType=VARCHAR} AS JSON)), update_time=update_time
        WHERE id=1 AND schema_version='1' AND JSON_TYPE(config_json)='OBJECT'
          AND (JSON_TYPE(JSON_EXTRACT(config_json,'$.interfaceThemeOperations')) IS NULL
            OR JSON_TYPE(JSON_EXTRACT(config_json,'$.interfaceThemeOperations'))='OBJECT')
          AND NOT JSON_CONTAINS_PATH(config_json,'one',#{receiptPath,jdbcType=VARCHAR})
        """)
    int insertReceipt(@Param("scope") ThemeSettingsScope scope, @Param("receiptPath") String receiptPath,
        @Param("receipt") String receipt);
}
