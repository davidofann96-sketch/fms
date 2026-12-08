package com.fms.fund;

import com.fms.tenant.TenantTableRouteService.FundBusinessScope;
import com.fms.tenant.TenantTableRouteService.BusinessTableAccess;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.ResultMap;
import org.apache.ibatis.annotations.Results;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import org.apache.ibatis.type.JdbcType;
import org.apache.ibatis.type.LocalDateTimeTypeHandler;
import org.apache.ibatis.type.LongTypeHandler;
import org.apache.ibatis.type.StringTypeHandler;

/** 企业资金流水维度固定表Mapper；不管理维度目录或辅助值。 */
@Mapper
interface EnterpriseFundTransactionDimensionMapper {
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT id, transaction_id AS transactionId, dim_code AS dimensionCode,
          value_code AS valueCode, create_time AS createTime
        FROM `${scope.getTable(access)}`
        WHERE transaction_id=#{transactionId,jdbcType=BIGINT}
        ORDER BY id
        """)
    @Results(id = "fundTransactionDimensionFacts")
    @ConstructorArgs({
        @Arg(name = "id", column = "id", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(name = "transactionId", column = "transactionId", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(name = "dimensionCode", column = "dimensionCode", javaType = String.class, jdbcType = JdbcType.VARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(name = "valueCode", column = "valueCode", javaType = String.class, jdbcType = JdbcType.VARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(name = "createTime", column = "createTime", javaType = LocalDateTime.class, jdbcType = JdbcType.TIMESTAMP, typeHandler = LocalDateTimeTypeHandler.class)
    })
    List<FundTransactionDimensionPersistenceRow> selectRawDimensions(@Param("scope") FundBusinessScope scope,
        @Param("access") BusinessTableAccess access,
        @Param("transactionId") long transactionId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT id, transaction_id AS transactionId, dim_code AS dimensionCode,
          value_code AS valueCode, create_time AS createTime
        FROM `${scope.getTable(access)}`
        ORDER BY transaction_id, id
        """)
    @ResultMap("fundTransactionDimensionFacts")
    List<FundTransactionDimensionPersistenceRow> selectRawAllDimensions(@Param("scope") FundBusinessScope scope,
        @Param("access") BusinessTableAccess access);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        INSERT INTO `${scope.getTable(access)}` (transaction_id, dim_code, value_code)
        VALUES (#{row.transactionId,jdbcType=BIGINT}, #{row.dimensionCode,jdbcType=VARCHAR},
            #{row.valueCode,jdbcType=VARCHAR})
        """)
    int insertDimension(@Param("scope") FundBusinessScope scope,
        @Param("access") BusinessTableAccess access,
        @Param("row") FundTransactionDimensionPersistenceRow row);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Update("""
        UPDATE `${scope.getTable(access)}`
        SET value_code=#{row.valueCode,jdbcType=VARCHAR}
        WHERE id=#{row.id,jdbcType=BIGINT} AND transaction_id=#{row.transactionId,jdbcType=BIGINT}
          AND dim_code=#{row.dimensionCode,jdbcType=VARCHAR}
        """)
    int updateDimension(@Param("scope") FundBusinessScope scope,
        @Param("access") BusinessTableAccess access,
        @Param("row") FundTransactionDimensionPersistenceRow row);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Delete("""
        DELETE FROM `${scope.getTable(access)}`
        WHERE transaction_id=#{transactionId,jdbcType=BIGINT} AND dim_code=#{dimensionCode,jdbcType=VARCHAR}
        """)
    int deleteDimension(@Param("scope") FundBusinessScope scope, @Param("access") BusinessTableAccess access,
        @Param("transactionId") long transactionId,
        @Param("dimensionCode") String dimensionCode);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Delete("""
        DELETE FROM `${scope.getTable(access)}`
        WHERE transaction_id=#{transactionId,jdbcType=BIGINT}
        """)
    int deleteDimensions(@Param("scope") FundBusinessScope scope, @Param("access") BusinessTableAccess access,
        @Param("transactionId") long transactionId);

    default List<FundTransactionDimensionPersistenceRow> findDimensions(FundBusinessScope scope,
        long transactionId) {
        requireScope(scope);
        if (transactionId <= 0) throw invalid();
        BusinessTableAccess access = BusinessTableAccess.select("fund_transaction_dimension");
        scope.beforeSql();
        FundBusinessScope.requireForSql(scope, access);
        List<FundTransactionDimensionPersistenceRow> rows = selectRawDimensions(scope, access, transactionId);
        scope.afterSql();
        if (rows == null) throw invalid();
        return rows.stream().map(FundTransactionDimensionPersistenceRow::checked).toList();
    }

    default List<FundTransactionDimensionPersistenceRow> findAllDimensions(FundBusinessScope scope) {
        requireScope(scope);
        BusinessTableAccess access = BusinessTableAccess.select("fund_transaction_dimension");
        scope.beforeSql();
        FundBusinessScope.requireForSql(scope, access);
        List<FundTransactionDimensionPersistenceRow> rows = selectRawAllDimensions(scope, access);
        scope.afterSql();
        if (rows == null) throw invalid();
        return rows.stream().map(FundTransactionDimensionPersistenceRow::checked).toList();
    }

    default FundTransactionDimensionPersistenceRow save(FundBusinessScope scope,
        FundTransactionDimensionPersistenceRow row) {
        requireScope(scope);
        if (row == null) throw invalid();
        row.checked();
        BusinessTableAccess access = row.id() == null
            ? BusinessTableAccess.insert("fund_transaction_dimension")
            : BusinessTableAccess.update("fund_transaction_dimension");
        scope.beforeSql();
        FundBusinessScope.requireForSql(scope, access);
        int affected = row.id() == null ? insertDimension(scope, access, row) : updateDimension(scope, access, row);
        scope.afterSql();
        if (affected != 1) throw invalid();
        return row;
    }

    default int delete(FundBusinessScope scope, long transactionId, String dimensionCode) {
        requireScope(scope);
        if (transactionId <= 0) throw invalid();
        FundCodeBytes.text(dimensionCode, 64);
        if (dimensionCode == null) throw invalid();
        BusinessTableAccess access = BusinessTableAccess.delete("fund_transaction_dimension");
        scope.beforeSql();
        FundBusinessScope.requireForSql(scope, access);
        int affected = deleteDimension(scope, access, transactionId, dimensionCode);
        scope.afterSql();
        if (affected > 1) throw invalid();
        return affected;
    }

    default int deleteAll(FundBusinessScope scope, long transactionId) {
        requireScope(scope);
        if (transactionId <= 0) throw invalid();
        BusinessTableAccess access = BusinessTableAccess.delete("fund_transaction_dimension");
        scope.beforeSql();
        FundBusinessScope.requireForSql(scope, access);
        int affected = deleteDimensions(scope, access, transactionId);
        scope.afterSql();
        if (affected < 0) throw invalid();
        return affected;
    }

    private static void requireScope(FundBusinessScope scope) {
        if (scope == null) throw invalid();
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("企业资金流水维度SQL访问不符合身份或完整性约束");
    }
}
