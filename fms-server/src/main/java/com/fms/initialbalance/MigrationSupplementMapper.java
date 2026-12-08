package com.fms.initialbalance;

import com.fms.tenant.TenantTableRouteService.AccountingBusinessReadScope;
import com.fms.tenant.TenantTableRouteService.AccountingBusinessWriteScope;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.function.Supplier;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.ResultMap;
import org.apache.ibatis.annotations.Results;
import org.apache.ibatis.annotations.Select;

/** 用途累计明细只在核实后的企业期初范围内读取，草稿变更按主档修订追加。 */
@Mapper
interface MigrationSupplementMapper {
    String COLUMNS = """
        SELECT item.header_id, item.supplement_id, item.revision, item.purpose, item.metric_code, item.business_year,
               item.range_start, item.range_end, item.direction, item.functional_currency, item.original_currency,
               item.functional_amount, item.original_amount, item.basis_json, item.fact_key_sha256,
               item.actor_user_id, item.actor_member_tenant_id, item.operation_id, item.request_sha256,
               item.request_json, item.operated_at
        FROM `${scope.migrationSupplementTable}` item
        """;

    // 先确定每条明细在指定主档修订时的版本，避免旧用途或区间在后续筛选中重新出现。
    String LATEST_AT_REVISION = """
        LEFT JOIN `${scope.migrationSupplementTable}` newer
          ON newer.header_id = item.header_id AND newer.supplement_id = item.supplement_id
          AND newer.revision > item.revision AND newer.revision <= #{revision}
        WHERE item.header_id = #{headerId} AND item.revision <= #{revision} AND newer.header_id IS NULL
        """;

    default int append(AccountingBusinessWriteScope scope, MigrationSupplementRow row) {
        return withWriteSql(scope, () -> insertRevision(scope, row));
    }

    default List<MigrationSupplementRow> findOperation(AccountingBusinessWriteScope scope, long headerId,
        long actorUserId, long actorMemberTenantId, byte[] operationId) {
        return withWriteSql(scope, () -> selectOperation(scope, headerId, actorUserId, actorMemberTenantId, operationId));
    }

    default MigrationSupplementRow findLatest(AccountingBusinessWriteScope scope, long headerId, long supplementId,
        long revision) {
        return withWriteSql(scope, () -> selectLatest(scope, headerId, supplementId, revision));
    }

    default MigrationSupplementRow findOriginal(AccountingBusinessWriteScope scope, long headerId, long supplementId) {
        return withWriteSql(scope, () -> selectOriginal(scope, headerId, supplementId));
    }

    default List<MigrationSupplementRow> pageLatest(AccountingBusinessReadScope scope, long headerId, long revision,
        String purpose, String afterPurpose, Long afterSupplementId, Long actorUserId, Long actorMemberTenantId,
        int limit) {
        scope.beforeSql();
        try {
            AccountingBusinessReadScope.requireForSql(scope);
            return selectPage(scope, headerId, revision, purpose, afterPurpose, afterSupplementId,
                actorUserId, actorMemberTenantId, limit);
        } finally {
            scope.afterSql();
        }
    }

    default List<MigrationSupplementRow> findOverlaps(AccountingBusinessWriteScope scope, long headerId, long revision,
        String purpose, int businessYear, LocalDate rangeStart, LocalDate rangeEnd) {
        return withWriteSql(scope, () -> selectOverlaps(scope, headerId, revision, purpose, businessYear,
            rangeStart, rangeEnd));
    }

    default List<MigrationSupplementRow> findFactCandidates(AccountingBusinessWriteScope scope, long headerId,
        long revision, byte[] factKeySha256) {
        return withWriteSql(scope, () -> selectFactCandidates(scope, headerId, revision, factKeySha256));
    }

    private static <T> T withWriteSql(AccountingBusinessWriteScope scope, Supplier<T> operation) {
        scope.beforeSql();
        try {
            AccountingBusinessWriteScope.requireForSql(scope);
            return operation.get();
        } finally {
            scope.afterSql();
        }
    }

    @Insert("""
        INSERT INTO `${scope.migrationSupplementTable}` (
            header_id, supplement_id, revision, purpose, metric_code, business_year, range_start, range_end,
            direction, functional_currency, original_currency, functional_amount, original_amount, basis_json,
            fact_key_sha256, actor_user_id, actor_member_tenant_id, operation_id, request_sha256, request_json, operated_at
        ) VALUES (
            #{row.headerId}, #{row.supplementId}, #{row.revision}, #{row.purpose}, #{row.metricCode}, #{row.businessYear},
            #{row.rangeStart}, #{row.rangeEnd}, #{row.direction}, #{row.functionalCurrency},
            #{row.originalCurrency,jdbcType=VARCHAR}, #{row.functionalAmount}, #{row.originalAmount,jdbcType=DECIMAL},
            #{row.basisJson,jdbcType=LONGVARCHAR}, #{row.factKeySha256,jdbcType=BINARY}, #{row.actorUserId},
            #{row.actorMemberTenantId}, #{row.operationId,jdbcType=VARBINARY}, #{row.requestSha256,jdbcType=BINARY},
            #{row.requestJson,jdbcType=LONGVARCHAR}, #{row.operatedAt,jdbcType=TIMESTAMP}
        )
        """)
    int insertRevision(@Param("scope") AccountingBusinessWriteScope scope, @Param("row") MigrationSupplementRow row);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Results(id = "migrationSupplementRow")
    @ConstructorArgs({
        @Arg(column = "header_id", javaType = long.class, id = true),
        @Arg(column = "supplement_id", javaType = long.class, id = true),
        @Arg(column = "revision", javaType = long.class, id = true),
        @Arg(column = "purpose", javaType = String.class),
        @Arg(column = "metric_code", javaType = String.class),
        @Arg(column = "business_year", javaType = int.class),
        @Arg(column = "range_start", javaType = LocalDate.class),
        @Arg(column = "range_end", javaType = LocalDate.class),
        @Arg(column = "direction", javaType = String.class),
        @Arg(column = "functional_currency", javaType = String.class),
        @Arg(column = "original_currency", javaType = String.class),
        @Arg(column = "functional_amount", javaType = BigDecimal.class),
        @Arg(column = "original_amount", javaType = BigDecimal.class),
        @Arg(column = "basis_json", javaType = String.class),
        @Arg(column = "fact_key_sha256", javaType = byte[].class),
        @Arg(column = "actor_user_id", javaType = long.class),
        @Arg(column = "actor_member_tenant_id", javaType = long.class),
        @Arg(column = "operation_id", javaType = byte[].class),
        @Arg(column = "request_sha256", javaType = byte[].class),
        @Arg(column = "request_json", javaType = String.class),
        @Arg(column = "operated_at", javaType = LocalDateTime.class)
    })
    @Select(COLUMNS + """
        WHERE item.header_id = #{headerId} AND item.actor_user_id = #{actorUserId}
          AND item.actor_member_tenant_id = #{actorMemberTenantId} AND item.operation_id = #{operationId,jdbcType=VARBINARY}
        LIMIT 2 FOR UPDATE
        """)
    List<MigrationSupplementRow> selectOperation(@Param("scope") AccountingBusinessWriteScope scope,
        @Param("headerId") long headerId, @Param("actorUserId") long actorUserId,
        @Param("actorMemberTenantId") long actorMemberTenantId, @Param("operationId") byte[] operationId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ResultMap("migrationSupplementRow")
    @Select(COLUMNS + """
        WHERE item.header_id = #{headerId} AND item.supplement_id = #{supplementId} AND item.revision <= #{revision}
        ORDER BY item.revision DESC LIMIT 1 FOR UPDATE
        """)
    MigrationSupplementRow selectLatest(@Param("scope") AccountingBusinessWriteScope scope,
        @Param("headerId") long headerId, @Param("supplementId") long supplementId, @Param("revision") long revision);

    // SELF 按明细首版的原成员判断，主管后续编辑不会改变归属。先筛范围再分页，避免游标泄露不可见明细。
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ResultMap("migrationSupplementRow")
    @Select(COLUMNS + LATEST_AT_REVISION + """
          AND (#{purpose,jdbcType=VARCHAR} IS NULL OR item.purpose = #{purpose,jdbcType=VARCHAR})
          AND ((#{actorUserId,jdbcType=BIGINT} IS NULL AND #{actorMemberTenantId,jdbcType=BIGINT} IS NULL)
            OR EXISTS (
              SELECT 1 FROM `${scope.migrationSupplementTable}` owner_version
              WHERE owner_version.header_id = item.header_id AND owner_version.supplement_id = item.supplement_id
                AND owner_version.actor_user_id = #{actorUserId,jdbcType=BIGINT}
                AND owner_version.actor_member_tenant_id = #{actorMemberTenantId,jdbcType=BIGINT}
                AND owner_version.revision = (
                  SELECT MIN(origin.revision) FROM `${scope.migrationSupplementTable}` origin
                  WHERE origin.header_id = item.header_id AND origin.supplement_id = item.supplement_id)))
          AND (#{afterSupplementId,jdbcType=BIGINT} IS NULL OR item.purpose > #{afterPurpose,jdbcType=VARCHAR}
            OR (item.purpose = #{afterPurpose,jdbcType=VARCHAR} AND item.supplement_id > #{afterSupplementId,jdbcType=BIGINT}))
        ORDER BY item.purpose, item.supplement_id
        LIMIT #{limit}
        """)
    List<MigrationSupplementRow> selectPage(@Param("scope") AccountingBusinessReadScope scope,
        @Param("headerId") long headerId, @Param("revision") long revision, @Param("purpose") String purpose,
        @Param("afterPurpose") String afterPurpose, @Param("afterSupplementId") Long afterSupplementId,
        @Param("actorUserId") Long actorUserId, @Param("actorMemberTenantId") Long actorMemberTenantId,
        @Param("limit") int limit);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ResultMap("migrationSupplementRow")
    @Select(COLUMNS + """
        WHERE item.header_id = #{headerId} AND item.supplement_id = #{supplementId}
        ORDER BY item.revision LIMIT 1 FOR UPDATE
        """)
    MigrationSupplementRow selectOriginal(@Param("scope") AccountingBusinessWriteScope scope,
        @Param("headerId") long headerId, @Param("supplementId") long supplementId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ResultMap("migrationSupplementRow")
    @Select(COLUMNS + LATEST_AT_REVISION + """
          AND item.purpose = #{purpose} AND item.business_year = #{businessYear}
          AND item.range_start <= #{rangeEnd} AND item.range_end >= #{rangeStart}
        FOR UPDATE
        """)
    List<MigrationSupplementRow> selectOverlaps(@Param("scope") AccountingBusinessWriteScope scope,
        @Param("headerId") long headerId, @Param("revision") long revision, @Param("purpose") String purpose,
        @Param("businessYear") int businessYear, @Param("rangeStart") LocalDate rangeStart,
        @Param("rangeEnd") LocalDate rangeEnd);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ResultMap("migrationSupplementRow")
    @Select(COLUMNS + LATEST_AT_REVISION + """
          AND item.fact_key_sha256 = #{factKeySha256,jdbcType=BINARY}
        FOR UPDATE
        """)
    List<MigrationSupplementRow> selectFactCandidates(@Param("scope") AccountingBusinessWriteScope scope,
        @Param("headerId") long headerId, @Param("revision") long revision,
        @Param("factKeySha256") byte[] factKeySha256);
}
