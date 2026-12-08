package com.fms.tenant;

import com.fms.tenant.TenantTableRouteService.InitializationWriteScope;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.ResultMap;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 仅以受控本企作用域读取组件前序和更新一个原请求回执子节点。 */
@Mapper
interface TenantInitializationWriteMapper {
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="bound" value="@com.fms.tenant.TenantTableRouteService$InitializationWriteScope@requireOriginalVoucherSkipForSql(scope)"/>
        SELECT EXISTS(
          SELECT 1 FROM `${bound.originalVoucherSkipConfigTable}` cfg
          JOIN `${bound.originalVoucherSkipComponentTable}` original
            ON original.operation_id = CAST(JSON_UNQUOTE(JSON_EXTRACT(cfg.initialization_json,'$.trustedCreation.operationId')) AS BINARY)
          WHERE cfg.id = 1 AND original.component_code = _binary'ADMIN_USER' AND original.result_seq = 1
            AND original.result_state = _binary'SUCCEEDED'
            AND JSON_TYPE(JSON_EXTRACT(cfg.initialization_json,'$.trustedCreation.tenantId')) = 'INTEGER'
            AND JSON_UNQUOTE(JSON_EXTRACT(cfg.initialization_json,'$.trustedCreation.tenantId')) = #{tenantId}
            AND JSON_TYPE(JSON_EXTRACT(cfg.initialization_json,'$.result.initialized')) = 'BOOLEAN'
            AND JSON_UNQUOTE(JSON_EXTRACT(cfg.initialization_json,'$.result.initialized')) = 'false'
            AND JSON_CONTAINS_PATH(cfg.initialization_json,'one','$.result.items.voucherTypes') = 0
        )
        </script>
        """)
    boolean hasOriginalSkipWithoutVoucherTypes(@Param("scope") InitializationWriteScope scope, @Param("tenantId") String tenantId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT JSON_OBJECT('tenantId', JSON_EXTRACT(initialization_json,'$.trustedCreation.tenantId'),
            'operationId', JSON_EXTRACT(initialization_json,'$.trustedCreation.operationId'),
            'subject', JSON_EXTRACT(initialization_json,'$.package_source.ACCOUNTING_SUBJECTS'),
            'annual', JSON_EXTRACT(initialization_json,'$.package_source.SUBJECT_YEAR_VERSION'))
        FROM `${scope.initializationOperationConfigTable}`
        WHERE id=1 AND schema_version='1'
        """)
    List<String> selectCreationSubjectOrigin(@Param("scope") InitializationWriteScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ResultMap("com.fms.tenant.TenantQueryMapper.initializationComponentRow")
    @Select("<script>" + TenantQueryMapper.CURRENT_INITIALIZATION_ROWS + "</script>")
    List<TenantQueryModels.InitializationRow> selectCurrentRows(@Param("checkedTarget") InitializationWriteScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("<script>" + TenantQueryMapper.INITIALIZATION_OPERATION_RECEIPT + " FOR UPDATE</script>")
    List<String> lockReceipt(@Param("checkedTarget") InitializationWriteScope scope,
        @Param("actorId") String actorId, @Param("requestKey") String requestKey);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT JSON_EXTRACT(initialization_json,CONCAT('$.manualOperations._componentRefs.',#{component}))
        FROM `${scope.initializationOperationConfigTable}` WHERE id=1 FOR UPDATE
        """)
    List<String> lockComponentFailureRef(@Param("scope") InitializationWriteScope scope,
        @Param("component") TenantQueryModels.InitializationComponent component);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT JSON_OBJECT('accountingStandard',accounting_standard,
            'fiscalYear',JSON_EXTRACT(config_json,'$.book_start_fiscal_year'),
            'bookStartPeriod',JSON_EXTRACT(config_json,'$.book_start_period'),
            'migrationMode',JSON_EXTRACT(config_json,'$.migration_mode'),
            'packageId',JSON_EXTRACT(config_json,'$.initialization_package'))
        FROM `${scope.initializationOperationConfigTable}`
        WHERE id=1 AND schema_version='1' AND JSON_TYPE(config_json)='OBJECT'
        """)
    List<String> selectOpeningPeriodSource(@Param("scope") InitializationWriteScope scope);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT carry_forward_method FROM `${scope.initializationOperationConfigTable}`
        WHERE id=1 AND schema_version='1'
        """)
    List<String> selectCarryForwardMethod(@Param("scope") InitializationWriteScope scope);

    // 当前最大序号已在同一排他事务中与原基点比较。数据库的组件序号唯一键兜底拒绝重复发布。
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        INSERT INTO `${scope.initializationComponentInsertTable}`
            (operation_id,component_code,result_seq,source_version,result_state,object_count,failure_code,executed_at)
        VALUES (CAST(#{operationId} AS BINARY),CAST(#{componentCode} AS BINARY),#{resultSeq},#{sourceVersion},
            #{state},#{count,jdbcType=BIGINT},#{failure,jdbcType=VARCHAR},#{executedAt})
        """)
    int insertComponentResult(@Param("scope") InitializationWriteScope scope, @Param("operationId") String operationId,
        @Param("componentCode") String componentCode, @Param("resultSeq") long resultSeq,
        @Param("sourceVersion") String sourceVersion, @Param("state") String state, @Param("count") Long count,
        @Param("failure") String failure, @Param("executedAt") LocalDateTime executedAt);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Update("""
        UPDATE `${scope.initializationWriteConfigTable}`
        SET initialization_json=JSON_INSERT(
            JSON_INSERT(JSON_INSERT(initialization_json,'$.manualOperations',JSON_OBJECT()),#{ownerPath},JSON_OBJECT()),
            #{receiptPath},CAST(#{receiptJson} AS JSON)), update_time=update_time
        WHERE id=1 AND schema_version='1' AND JSON_TYPE(initialization_json)='OBJECT'
          AND (JSON_TYPE(JSON_EXTRACT(initialization_json,'$.manualOperations')) IS NULL
            OR JSON_TYPE(JSON_EXTRACT(initialization_json,'$.manualOperations'))='OBJECT')
          AND (JSON_TYPE(JSON_EXTRACT(initialization_json,#{ownerPath})) IS NULL
            OR JSON_TYPE(JSON_EXTRACT(initialization_json,#{ownerPath}))='OBJECT')
          AND NOT JSON_CONTAINS_PATH(initialization_json,'one',#{receiptPath})
        """)
    int insertReceipt(@Param("scope") InitializationWriteScope scope, @Param("ownerPath") String ownerPath,
        @Param("receiptPath") String receiptPath, @Param("receiptJson") String receiptJson);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Update("""
        UPDATE `${scope.initializationWriteConfigTable}`
        SET initialization_json=JSON_REPLACE(initialization_json,#{receiptPath},CAST(#{receiptJson} AS JSON)),
            update_time=update_time
        WHERE id=1 AND schema_version='1'
          AND JSON_EXTRACT(initialization_json,#{receiptPath})=CAST(#{expectedReceipt} AS JSON)
        """)
    int finishReceipt(@Param("scope") InitializationWriteScope scope, @Param("receiptPath") String receiptPath,
        @Param("expectedReceipt") String expectedReceipt, @Param("receiptJson") String receiptJson);

    // 定位当前组件原回执只保存内部索引。旧原键和原操作的完整事实仍在各成员自身的回执节点。
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Update("""
        UPDATE `${scope.initializationWriteConfigTable}`
        SET initialization_json=JSON_SET(
            JSON_INSERT(initialization_json,'$.manualOperations._componentRefs',JSON_OBJECT()),
            #{componentPath}, CAST(#{componentRef} AS JSON)), update_time=update_time
        WHERE id=1 AND schema_version='1' AND JSON_TYPE(initialization_json)='OBJECT'
          AND JSON_TYPE(JSON_EXTRACT(initialization_json,'$.manualOperations'))='OBJECT'
          AND (JSON_TYPE(JSON_EXTRACT(initialization_json,'$.manualOperations._componentRefs')) IS NULL
            OR JSON_TYPE(JSON_EXTRACT(initialization_json,'$.manualOperations._componentRefs'))='OBJECT')
          AND JSON_UNQUOTE(JSON_EXTRACT(initialization_json,CONCAT(#{receiptPath},'.operationId')))=#{operationId}
          AND JSON_UNQUOTE(JSON_EXTRACT(initialization_json,CONCAT(#{receiptPath},'.resultSeqs.',#{componentCode})))=#{sequence}
        """)
    int locateComponentReceipt(@Param("scope") InitializationWriteScope scope, @Param("componentPath") String componentPath,
        @Param("componentRef") String componentRef, @Param("receiptPath") String receiptPath,
        @Param("operationId") String operationId, @Param("componentCode") String componentCode, @Param("sequence") String sequence);
}
