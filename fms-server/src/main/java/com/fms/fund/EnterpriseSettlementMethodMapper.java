package com.fms.fund;

import com.fms.common.exception.BusinessException;
import com.fms.tenant.TenantTableRouteService.FundBusinessScope;
import com.fms.tenant.TenantTableRouteService.BusinessTableAccess;
import com.fms.tenant.TenantService.ProvisioningContext;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.ResultMap;
import org.apache.ibatis.annotations.Results;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import org.apache.ibatis.type.ByteArrayTypeHandler;
import org.apache.ibatis.type.IntegerTypeHandler;
import org.apache.ibatis.type.JdbcType;
import org.apache.ibatis.type.LongTypeHandler;
import org.apache.ibatis.type.StringTypeHandler;
import org.springframework.http.HttpStatus;

/** 企业结算方式固定表Mapper；列表查询只读，不补建任何预置行。 */
@Mapper
interface EnterpriseSettlementMethodMapper {
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT id, method_code AS methodCodeBytes, method_name AS methodName,
          system_preset AS systemPreset, enabled, created_at AS createdAtText, updated_at AS updatedAtText, revision
        FROM `${scope.getTable(access)}`
        ORDER BY id
        """)
    @Results(id = "settlementMethodFacts")
    @ConstructorArgs({
        @Arg(name = "id", column = "id", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(name = "methodCodeBytes", column = "methodCodeBytes", javaType = byte[].class, jdbcType = JdbcType.VARBINARY, typeHandler = ByteArrayTypeHandler.class),
        @Arg(name = "methodName", column = "methodName", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(name = "systemPreset", column = "systemPreset", javaType = Integer.class, jdbcType = JdbcType.TINYINT, typeHandler = IntegerTypeHandler.class),
        @Arg(name = "enabled", column = "enabled", javaType = Integer.class, jdbcType = JdbcType.TINYINT, typeHandler = IntegerTypeHandler.class),
        @Arg(name = "createdAtText", column = "createdAtText", javaType = String.class, jdbcType = JdbcType.VARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(name = "updatedAtText", column = "updatedAtText", javaType = String.class, jdbcType = JdbcType.VARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(name = "revision", column = "revision", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class)
    })
    List<SettlementMethodPersistenceRow> selectRawMethods(@Param("scope") FundBusinessScope scope,
        @Param("access") BusinessTableAccess access);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT id, method_code AS methodCodeBytes, method_name AS methodName,
          system_preset AS systemPreset, enabled, created_at AS createdAtText, updated_at AS updatedAtText, revision
        FROM `${scope.getTable(access)}`
        WHERE method_code=#{methodCodeBytes,jdbcType=VARBINARY}
        """)
    @ResultMap("settlementMethodFacts")
    SettlementMethodPersistenceRow selectRawMethod(@Param("scope") FundBusinessScope scope,
        @Param("access") BusinessTableAccess access,
        @Param("methodCodeBytes") byte[] methodCodeBytes);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT id, method_code AS methodCodeBytes, method_name AS methodName,
          system_preset AS systemPreset, enabled, created_at AS createdAtText, updated_at AS updatedAtText, revision
        FROM `${scope.getTable(access)}`
        WHERE id=#{id,jdbcType=BIGINT}
        """)
    @ResultMap("settlementMethodFacts")
    SettlementMethodPersistenceRow selectRawMethodById(@Param("scope") FundBusinessScope scope,
        @Param("access") BusinessTableAccess access, @Param("id") long id);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantService$ProvisioningContext@requireForMapper(context)"/>
        <bind name="table" value="checked.getSettlementMethodTable()"/>
        SELECT id, method_code AS methodCodeBytes, method_name AS methodName,
          system_preset AS systemPreset, enabled, created_at AS createdAtText, updated_at AS updatedAtText, revision
        FROM `${table}` ORDER BY id
        </script>
        """)
    @ResultMap("settlementMethodFacts")
    List<SettlementMethodPersistenceRow> selectRawMethodsForProvisioning(
        @Param("context") ProvisioningContext context);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        INSERT INTO `${scope.getTable(access)}`
          (method_code, method_name, system_preset, enabled, created_at, updated_at, revision)
        VALUES
          (#{row.methodCodeBytes,jdbcType=VARBINARY}, #{row.methodName,jdbcType=LONGVARCHAR},
           #{row.systemPreset,jdbcType=TINYINT}, #{row.enabled,jdbcType=TINYINT},
           #{row.createdAtText,jdbcType=VARCHAR}, #{row.updatedAtText,jdbcType=VARCHAR}, #{row.revision,jdbcType=BIGINT})
        """)
    int insertMethod(@Param("scope") FundBusinessScope scope, @Param("access") BusinessTableAccess access,
        @Param("row") SettlementMethodPersistenceRow row);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantService$ProvisioningContext@requireForMapper(context)"/>
        <bind name="table" value="checked.getSettlementMethodTable()"/>
        INSERT INTO `${table}`
          (method_code, method_name, system_preset, enabled, created_at, updated_at, revision)
        VALUES
          (#{row.methodCodeBytes,jdbcType=VARBINARY}, #{row.methodName,jdbcType=LONGVARCHAR},
           #{row.systemPreset,jdbcType=TINYINT}, #{row.enabled,jdbcType=TINYINT},
           #{row.createdAtText,jdbcType=VARCHAR}, #{row.updatedAtText,jdbcType=VARCHAR}, #{row.revision,jdbcType=BIGINT})
        </script>
        """)
    int insertMethodForProvisioning(@Param("context") ProvisioningContext context,
        @Param("row") SettlementMethodPersistenceRow row);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT EXISTS (
            SELECT 1 FROM `${scope.getTable(access)}`
            WHERE (settlement_method_code IS NULL OR OCTET_LENGTH(settlement_method_code) = 0)
              AND (business_type IS NULL OR business_type <> '内部转账')
        )
        """)
    Boolean selectFundTransactionsWithoutSettlementCode(@Param("scope") FundBusinessScope scope,
        @Param("access") BusinessTableAccess access);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Update("""
        UPDATE `${scope.getTable(access)}`
        SET method_name=#{row.methodName,jdbcType=LONGVARCHAR}, enabled=#{row.enabled,jdbcType=TINYINT},
            updated_at=#{row.updatedAtText,jdbcType=VARCHAR}, revision=#{row.revision,jdbcType=BIGINT}
        WHERE id=#{row.id,jdbcType=BIGINT} AND method_code=#{row.methodCodeBytes,jdbcType=VARBINARY}
          AND revision=#{expectedRevision,jdbcType=BIGINT}
        """)
    int updateMethod(@Param("scope") FundBusinessScope scope, @Param("access") BusinessTableAccess access,
        @Param("row") SettlementMethodPersistenceRow row, @Param("expectedRevision") long expectedRevision);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("SELECT LAST_INSERT_ID()")
    Long selectLastInsertId(@Param("scope") FundBusinessScope scope, @Param("access") BusinessTableAccess access);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="@com.fms.tenant.TenantService$ProvisioningContext@requireForMapper(context)"/>
        SELECT LAST_INSERT_ID()
        </script>
        """)
    Long selectLastInsertIdForProvisioning(@Param("context") ProvisioningContext context);

    default List<SettlementMethodPersistenceRow> findMethodsForProvisioning(ProvisioningContext context) {
        requireProvisioningContext(context);
        List<SettlementMethodPersistenceRow> rows = selectRawMethodsForProvisioning(context);
        if (rows == null) throw invalid();
        return rows.stream().map(SettlementMethodPersistenceRow::checked).toList();
    }

    default SettlementMethodPersistenceRow saveForProvisioning(
        ProvisioningContext context, SettlementMethodPersistenceRow row
    ) {
        requireProvisioningContext(context);
        if (row == null || row.id() != null) throw invalid();
        row.checked();
        if (row.revision() != 1) throw invalid();
        int affected = insertMethodForProvisioning(context, row);
        if (affected != 1) throw invalid();
        Long id = selectLastInsertIdForProvisioning(context);
        if (id == null || id <= 0) throw invalid();
        return row.withId(id);
    }

    default List<SettlementMethodPersistenceRow> findMethods(FundBusinessScope scope) {
        requireScope(scope);
        BusinessTableAccess access = BusinessTableAccess.select("settlement_method");
        scope.beforeSql();
        FundBusinessScope.requireForSql(scope, access);
        List<SettlementMethodPersistenceRow> rows = selectRawMethods(scope, access);
        scope.afterSql();
        if (rows == null) throw invalid();
        return rows.stream().map(SettlementMethodPersistenceRow::checked).toList();
    }

    default Optional<SettlementMethodPersistenceRow> findMethod(FundBusinessScope scope, String methodCode) {
        requireScope(scope);
        byte[] code = SettlementMethodPersistenceRow.encodeMethodCode(methodCode);
        if (code == null) throw invalid();
        BusinessTableAccess access = BusinessTableAccess.select("settlement_method");
        scope.beforeSql();
        FundBusinessScope.requireForSql(scope, access);
        SettlementMethodPersistenceRow row = selectRawMethod(scope, access, code);
        scope.afterSql();
        if (row == null) return Optional.empty();
        row.checked();
        if (!Arrays.equals(code, row.methodCodeBytes())) throw invalid();
        return Optional.of(row);
    }

    default Optional<SettlementMethodPersistenceRow> findMethodById(FundBusinessScope scope, long id) {
        requireScope(scope);
        if (id <= 0) throw invalid();
        BusinessTableAccess access = BusinessTableAccess.select("settlement_method");
        scope.beforeSql();
        FundBusinessScope.requireForSql(scope, access);
        SettlementMethodPersistenceRow row = selectRawMethodById(scope, access, id);
        scope.afterSql();
        if (row == null) return Optional.empty();
        row.checked();
        String methodCode = SettlementMethodPersistenceRow.decodeMethodCode(row.methodCodeBytes());
        if (row.id() == null || row.id() != id || methodCode == null || methodCode.isBlank()) throw invalid();
        return Optional.of(row);
    }

    default boolean hasFundTransactionsWithoutSettlementCode(FundBusinessScope scope) {
        requireScope(scope);
        BusinessTableAccess access = BusinessTableAccess.select("fund_transaction");
        scope.beforeSql();
        FundBusinessScope.requireForSql(scope, access);
        Boolean unresolved = selectFundTransactionsWithoutSettlementCode(scope, access);
        scope.afterSql();
        if (unresolved == null) throw invalid();
        return unresolved;
    }

    default SettlementMethodPersistenceRow save(FundBusinessScope scope, SettlementMethodPersistenceRow row) {
        requireScope(scope);
        if (row == null) throw invalid();
        row.checked();
        if (row.id() == null) {
            if (row.revision() != 1) throw invalid();
            BusinessTableAccess insertAccess = BusinessTableAccess.insert("settlement_method");
            scope.beforeSql();
            FundBusinessScope.requireForSql(scope, insertAccess);
            int affected = insertMethod(scope, insertAccess, row);
            scope.afterSql();
            if (affected != 1) throw invalid();
            scope.beforeSql();
            BusinessTableAccess selectAccess = BusinessTableAccess.select("settlement_method");
            FundBusinessScope.requireForSql(scope, selectAccess);
            Long id = selectLastInsertId(scope, selectAccess);
            scope.afterSql();
            if (id == null || id <= 0) throw invalid();
            return row.withId(id);
        }
        if (row.revision() <= 1) throw invalid();
        BusinessTableAccess access = BusinessTableAccess.update("settlement_method");
        scope.beforeSql();
        FundBusinessScope.requireForSql(scope, access);
        int affected = updateMethod(scope, access, row, row.revision() - 1);
        scope.afterSql();
        if (affected == 0) throw new BusinessException(409102, "结算方式修订已变化", HttpStatus.CONFLICT);
        if (affected != 1) throw invalid();
        return row;
    }

    private static void requireScope(FundBusinessScope scope) {
        if (scope == null) throw invalid();
    }

    private static void requireProvisioningContext(ProvisioningContext context) {
        ProvisioningContext.requireForMapper(context);
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("企业结算方式SQL访问不符合身份或完整性约束");
    }
}
