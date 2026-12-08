package com.fms.period;

import com.fms.tenant.TenantTableRouteService.BusinessTableAccess;
import com.fms.tenant.TenantTableRouteService.PeriodBusinessScope;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.ResultMap;
import org.apache.ibatis.annotations.Results;
import org.apache.ibatis.annotations.Select;

/** 读取本企期间命令账中的原生结转阶段记录，保留准入、命令回执与业务结果的原始口径。 */
@Mapper
public interface PeriodCarryExecutionFactsMapper {
    int PAGE_SIZE = 256;
    String SELECT_EXECUTION_FACTS = """
        SELECT fact_id, operation_kind, origin_fact_id, command_id, period_id, period_year, period_month,
               initiator_user_id, rule_code, rule_version_id, stage_key, execution_revision, expected_period_version,
               admission_state, execution_result_status, request_key, frozen_input_json, result_proof_json,
               result_state, revision, failure_code, failure_reason, original_status, create_time, completed_at
        FROM `${scope.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_period_close_command'))}`
        """;

    /** 调用方在同一企业排他锁和事务中按事实 ID 遍历，首批游标为空。 */
    default List<ExecutionFact> readPage(PeriodBusinessScope scope, int year, int throughMonth, Long afterFactId) {
        if (year < 1 || year > 9999 || throughMonth < 1 || throughMonth > 12) {
            throw new IllegalArgumentException("结转阶段事实的年月范围无效");
        }
        scope.requireCarryForwardInput();
        scope.beforeSql();
        try {
            PeriodBusinessScope.requireForSql(scope, BusinessTableAccess.select("accounting_period_close_command"));
            return selectPage(scope, year, throughMonth, afterFactId);
        } finally {
            scope.afterSql();
        }
    }

    /** 按所选期间读取已持久化的执行及原意图，尚无执行结果的记录也可回查。 */
    default List<ExecutionFact> readPeriodPage(PeriodBusinessScope scope, byte[] periodId, int year, int month,
                                               Long afterFactId) {
        // 原生事实与旧结账回执共表。该查询限定前向和反向操作，保留尚未提交生成结果的意图。
        scope.requireCarryForwardExecutionRead();
        scope.beforeSql();
        try {
            PeriodBusinessScope.requireForSql(scope, BusinessTableAccess.select("accounting_period_close_command"));
            return selectPeriodPage(scope, periodId, year, month, afterFactId);
        } finally {
            scope.afterSql();
        }
    }

    /** 供结转内部操作核对原事实，将引用限制在当前企业和原期间。 */
    default ExecutionFact findPeriodOperation(PeriodBusinessScope scope, byte[] periodId, long factId) {
        scope.requireCarryForwardInput();
        scope.beforeSql();
        try {
            PeriodBusinessScope.requireForSql(scope, BusinessTableAccess.select("accounting_period_close_command"));
            return selectPeriodOperation(scope, periodId, factId);
        } finally {
            scope.afterSql();
        }
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Results(id = "executionFact")
    @ConstructorArgs({
        @Arg(column = "fact_id", javaType = Long.class, id = true),
        @Arg(column = "operation_kind", javaType = String.class),
        @Arg(column = "origin_fact_id", javaType = Long.class),
        @Arg(column = "command_id", javaType = byte[].class),
        @Arg(column = "period_id", javaType = byte[].class),
        @Arg(column = "period_year", javaType = Integer.class),
        @Arg(column = "period_month", javaType = Integer.class),
        @Arg(column = "initiator_user_id", javaType = Long.class),
        @Arg(column = "rule_code", javaType = byte[].class),
        @Arg(column = "rule_version_id", javaType = Long.class),
        @Arg(column = "stage_key", javaType = String.class),
        @Arg(column = "execution_revision", javaType = Long.class),
        @Arg(column = "expected_period_version", javaType = Long.class),
        @Arg(column = "admission_state", javaType = String.class),
        @Arg(column = "execution_result_status", javaType = String.class),
        @Arg(column = "request_key", javaType = byte[].class),
        @Arg(column = "frozen_input_json", javaType = String.class),
        @Arg(column = "result_proof_json", javaType = String.class),
        @Arg(column = "result_state", javaType = String.class),
        @Arg(column = "revision", javaType = Long.class),
        @Arg(column = "failure_code", javaType = Integer.class),
        @Arg(column = "failure_reason", javaType = String.class),
        @Arg(column = "original_status", javaType = String.class),
        @Arg(column = "create_time", javaType = LocalDateTime.class),
        @Arg(column = "completed_at", javaType = LocalDateTime.class)
    })
    @Select("<script>" + SELECT_EXECUTION_FACTS + """
        WHERE period_year = #{year}
          AND period_month BETWEEN 1 AND #{throughMonth}
          AND BINARY operation_kind IN ('CARRY_FORWARD', 'CARRY_REVERSAL')
          <if test="afterFactId != null">AND fact_id &gt; #{afterFactId,jdbcType=BIGINT}</if>
        ORDER BY fact_id ASC
        """ + "LIMIT " + PAGE_SIZE + "</script>")
    List<ExecutionFact> selectPage(@Param("scope") PeriodBusinessScope scope, @Param("year") int year,
        @Param("throughMonth") int throughMonth, @Param("afterFactId") Long afterFactId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ResultMap("executionFact")
    @Select("<script>" + SELECT_EXECUTION_FACTS + """
        WHERE period_id = #{periodId,jdbcType=VARBINARY}
          AND period_year = #{year}
          AND period_month = #{month}
          AND BINARY operation_kind IN ('CARRY_FORWARD', 'CARRY_REVERSAL')
          <if test="afterFactId != null">AND fact_id &gt; #{afterFactId,jdbcType=BIGINT}</if>
        ORDER BY fact_id ASC
        """ + "LIMIT " + PAGE_SIZE + "</script>")
    List<ExecutionFact> selectPeriodPage(@Param("scope") PeriodBusinessScope scope, @Param("periodId") byte[] periodId,
        @Param("year") int year, @Param("month") int month, @Param("afterFactId") Long afterFactId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ResultMap("executionFact")
    @Select(SELECT_EXECUTION_FACTS + """
        WHERE period_id = #{periodId,jdbcType=VARBINARY}
          AND fact_id = #{factId,jdbcType=BIGINT}
          AND BINARY operation_kind IN ('CARRY_FORWARD', 'CARRY_REVERSAL')
        """)
    ExecutionFact selectPeriodOperation(@Param("scope") PeriodBusinessScope scope, @Param("periodId") byte[] periodId,
        @Param("factId") long factId);

    /** 命令状态只说明回执。创建时间来自原登记，使没有完成时间的意图仍可按原事实展示。 */
    record ExecutionFact(Long factId, String operationKind, Long originFactId, byte[] commandId,
                         byte[] periodId, Integer periodYear, Integer periodMonth, Long initiatorUserId,
                         byte[] ruleCode, Long ruleVersionId, String stageKey, Long executionRevision,
                         Long expectedPeriodVersion, String admissionState, String executionResultStatus,
                         byte[] requestKey, String frozenInputJson, String resultProofJson, String commandState,
                         Long commandRevision, Integer failureCode, String failureReason, String originalStatus,
                         LocalDateTime createTime, LocalDateTime completedAt) {
        public ExecutionFact {
            commandId = copy(commandId);
            periodId = copy(periodId);
            ruleCode = copy(ruleCode);
            requestKey = copy(requestKey);
        }

        @Override
        public byte[] commandId() {
            return copy(commandId);
        }

        @Override
        public byte[] periodId() {
            return copy(periodId);
        }

        @Override
        public byte[] ruleCode() {
            return copy(ruleCode);
        }

        @Override
        public byte[] requestKey() {
            return copy(requestKey);
        }

        private static byte[] copy(byte[] value) {
            return value == null ? null : value.clone();
        }
    }
}
