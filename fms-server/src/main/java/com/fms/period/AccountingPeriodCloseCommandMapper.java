package com.fms.period;

import com.fms.tenant.TenantTableRouteService.BusinessTableAccess;
import com.fms.tenant.TenantTableRouteService.PeriodBusinessScope;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 原结账动作内的固定命令回执；只能使用已核本企业期间动作范围。 */
@Mapper
interface AccountingPeriodCloseCommandMapper {
    String TABLE = "accounting_period_close_command";

    default int begin(PeriodBusinessScope scope, byte[] command, byte[] period, long actor, int year, int month) {
        scope.beforeSql();
        try {
            PeriodBusinessScope.requireForSql(scope, BusinessTableAccess.insert(TABLE));
            return insert(scope, command, period, actor, year, month);
        } finally { scope.afterSql(); }
    }

    @Options(useCache=false, flushCache=Options.FlushCachePolicy.TRUE)
    @Insert("""
        INSERT INTO `${scope.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('accounting_period_close_command'))}`
          (command_id,period_id,initiator_user_id,period_year,period_month,result_state,revision,operation_kind)
        VALUES (#{command,jdbcType=BINARY},#{period,jdbcType=VARBINARY},#{actor},#{year},#{month},'PENDING',1,'CLOSE')
        """)
    int insert(@Param("scope") PeriodBusinessScope scope, @Param("command") byte[] command,
        @Param("period") byte[] period, @Param("actor") long actor, @Param("year") int year, @Param("month") int month);

    default CommandRow lock(PeriodBusinessScope scope, byte[] command) {
        scope.beforeSql();
        try {
            PeriodBusinessScope.requireForSql(scope, BusinessTableAccess.select(TABLE));
            return select(scope, command);
        } finally { scope.afterSql(); }
    }

    @Options(useCache=false, flushCache=Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column="command_id",javaType=byte[].class,id=true), @Arg(column="period_id",javaType=byte[].class),
        @Arg(column="initiator_user_id",javaType=Long.class), @Arg(column="period_year",javaType=Integer.class),
        @Arg(column="period_month",javaType=Integer.class), @Arg(column="result_state",javaType=String.class),
        @Arg(column="failure_code",javaType=Integer.class), @Arg(column="failure_reason",javaType=String.class),
        @Arg(column="original_status",javaType=String.class), @Arg(column="revision",javaType=Long.class),
        @Arg(column="completed_at",javaType=java.time.LocalDateTime.class)
    })
    @Select("""
        SELECT command_id,period_id,initiator_user_id,period_year,period_month,result_state,
               failure_code,failure_reason,original_status,revision,completed_at
        FROM `${scope.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_period_close_command'))}`
        WHERE command_id=#{command,jdbcType=BINARY} AND BINARY operation_kind=BINARY 'CLOSE' FOR UPDATE
        """)
    CommandRow select(@Param("scope") PeriodBusinessScope scope, @Param("command") byte[] command);

    default int complete(PeriodBusinessScope scope, byte[] command, String state, Integer code,
            String reason, String originalStatus) {
        if (!"SUCCEEDED".equals(state) && !"FAILED".equals(state)) throw new IllegalArgumentException("结账结果无效");
        scope.beforeSql();
        try {
            PeriodBusinessScope.requireForSql(scope, BusinessTableAccess.update(TABLE));
            return update(scope, command, state, code, reason, originalStatus);
        } finally { scope.afterSql(); }
    }

    @Options(useCache=false, flushCache=Options.FlushCachePolicy.TRUE)
    @Update("""
        UPDATE `${scope.getTable(@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@update('accounting_period_close_command'))}`
        SET result_state=#{state},failure_code=#{code,jdbcType=INTEGER},failure_reason=#{reason,jdbcType=LONGVARCHAR},
            original_status=#{originalStatus,jdbcType=VARCHAR},completed_at=UTC_TIMESTAMP(6),revision=revision+1
        WHERE command_id=#{command,jdbcType=BINARY} AND BINARY operation_kind=BINARY 'CLOSE'
          AND BINARY result_state=BINARY 'PENDING' AND revision=1
        """)
    int update(@Param("scope") PeriodBusinessScope scope, @Param("command") byte[] command,
        @Param("state") String state, @Param("code") Integer code, @Param("reason") String reason,
        @Param("originalStatus") String originalStatus);

    record CommandRow(byte[] commandId, byte[] periodId, Long actor, Integer year, Integer month,
                      String state, Integer failureCode, String failureReason, String originalStatus, Long revision,
                      java.time.LocalDateTime completedAt) {
        public CommandRow {
            commandId=commandId==null?null:commandId.clone();
            periodId=periodId==null?null:periodId.clone();
        }
        @Override public byte[] commandId(){return commandId==null?null:commandId.clone();}
        @Override public byte[] periodId(){return periodId==null?null:periodId.clone();}
    }
}
