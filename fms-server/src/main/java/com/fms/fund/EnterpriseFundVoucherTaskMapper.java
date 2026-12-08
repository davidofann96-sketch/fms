package com.fms.fund;

import com.fms.tenant.TenantTableRouteService.BusinessTableAccess;
import com.fms.tenant.TenantTableRouteService.FundBusinessScope;
import java.util.ArrayList;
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
import org.apache.ibatis.type.IntegerTypeHandler;
import org.apache.ibatis.type.JdbcType;
import org.apache.ibatis.type.LongTypeHandler;
import org.apache.ibatis.type.StringTypeHandler;

/** 企业资金制证任务及有序明细固定Mapper。 */
@Mapper
interface EnterpriseFundVoucherTaskMapper {
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT task_id AS id, year, month, trigger_source AS triggerSource, operator, status,
          success_count AS successCount, failure_count AS failureCount, items_is_null AS itemsIsNull,
          started_at_text AS startedAtText, finished_at_text AS finishedAtText
        FROM `${scope.getTable(access)}`
        ORDER BY task_id
        """)
    @Results(id = "fundVoucherTaskFacts")
    @ConstructorArgs({
        @Arg(name = "id", column = "id", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(name = "year", column = "year", javaType = Integer.class, jdbcType = JdbcType.INTEGER, typeHandler = IntegerTypeHandler.class),
        @Arg(name = "month", column = "month", javaType = Integer.class, jdbcType = JdbcType.INTEGER, typeHandler = IntegerTypeHandler.class),
        @Arg(name = "triggerSource", column = "triggerSource", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(name = "operator", column = "operator", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(name = "status", column = "status", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(name = "successCount", column = "successCount", javaType = Integer.class, jdbcType = JdbcType.INTEGER, typeHandler = IntegerTypeHandler.class),
        @Arg(name = "failureCount", column = "failureCount", javaType = Integer.class, jdbcType = JdbcType.INTEGER, typeHandler = IntegerTypeHandler.class),
        @Arg(name = "itemsIsNull", column = "itemsIsNull", javaType = Integer.class, jdbcType = JdbcType.TINYINT, typeHandler = IntegerTypeHandler.class),
        @Arg(name = "startedAtText", column = "startedAtText", javaType = String.class, jdbcType = JdbcType.VARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(name = "finishedAtText", column = "finishedAtText", javaType = String.class, jdbcType = JdbcType.VARCHAR, typeHandler = StringTypeHandler.class)
    })
    List<FundVoucherTaskPersistenceRow> selectRawTasks(@Param("scope") FundBusinessScope scope,
        @Param("access") BusinessTableAccess access);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT task_id AS id, year, month, trigger_source AS triggerSource, operator, status,
          success_count AS successCount, failure_count AS failureCount, items_is_null AS itemsIsNull,
          started_at_text AS startedAtText, finished_at_text AS finishedAtText
        FROM `${scope.getTable(access)}`
        WHERE task_id=#{taskId,jdbcType=BIGINT}
        """)
    @ResultMap("fundVoucherTaskFacts")
    FundVoucherTaskPersistenceRow selectRawTask(@Param("scope") FundBusinessScope scope,
        @Param("access") BusinessTableAccess access, @Param("taskId") long taskId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT task_id AS taskId, item_ordinal AS ordinal, transaction_no AS transactionNo,
          status, message, rule_id AS ruleId, rule_version AS ruleVersion,
          voucher_id AS voucherId, voucher_no AS voucherNo
        FROM `${scope.getTable(access)}`
        WHERE task_id=#{taskId,jdbcType=BIGINT}
        ORDER BY item_ordinal
        """)
    @Results(id = "fundVoucherTaskItemFacts")
    @ConstructorArgs({
        @Arg(name = "taskId", column = "taskId", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(name = "ordinal", column = "ordinal", javaType = Integer.class, jdbcType = JdbcType.INTEGER, typeHandler = IntegerTypeHandler.class),
        @Arg(name = "transactionNo", column = "transactionNo", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(name = "status", column = "status", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(name = "message", column = "message", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(name = "ruleId", column = "ruleId", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(name = "ruleVersion", column = "ruleVersion", javaType = Integer.class, jdbcType = JdbcType.INTEGER, typeHandler = IntegerTypeHandler.class),
        @Arg(name = "voucherId", column = "voucherId", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(name = "voucherNo", column = "voucherNo", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR, typeHandler = StringTypeHandler.class)
    })
    List<FundVoucherTaskItemPersistenceRow> selectRawTaskItems(@Param("scope") FundBusinessScope scope,
        @Param("access") BusinessTableAccess access, @Param("taskId") long taskId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT task_id AS taskId, item_ordinal AS ordinal, transaction_no AS transactionNo,
          status, message, rule_id AS ruleId, rule_version AS ruleVersion,
          voucher_id AS voucherId, voucher_no AS voucherNo
        FROM `${scope.getTable(access)}`
        WHERE task_id=#{taskId,jdbcType=BIGINT} AND item_ordinal=#{ordinal,jdbcType=INTEGER}
        """)
    @ResultMap("fundVoucherTaskItemFacts")
    FundVoucherTaskItemPersistenceRow selectRawTaskItem(@Param("scope") FundBusinessScope scope,
        @Param("access") BusinessTableAccess access, @Param("taskId") long taskId, @Param("ordinal") int ordinal);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE, useGeneratedKeys = true,
        keyProperty = "generated.id", keyColumn = "task_id")
    @Insert("""
        INSERT INTO `${scope.getTable(access)}`
          (year, month, trigger_source, operator, status, success_count, failure_count,
           items_is_null, started_at_text, finished_at_text)
        VALUES
          (#{row.year,jdbcType=INTEGER}, #{row.month,jdbcType=INTEGER},
           #{row.triggerSource,jdbcType=LONGVARCHAR}, #{row.operator,jdbcType=LONGVARCHAR},
           #{row.status,jdbcType=LONGVARCHAR}, #{row.successCount,jdbcType=INTEGER},
           #{row.failureCount,jdbcType=INTEGER}, #{row.itemsIsNull,jdbcType=TINYINT},
           #{row.startedAtText,jdbcType=VARCHAR}, #{row.finishedAtText,jdbcType=VARCHAR})
        """)
    int insertTask(@Param("scope") FundBusinessScope scope, @Param("access") BusinessTableAccess access,
        @Param("row") FundVoucherTaskPersistenceRow row, @Param("generated") GeneratedTaskId generated);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        INSERT INTO `${scope.getTable(access)}`
          (task_id, item_ordinal, transaction_no, status, message, rule_id, rule_version, voucher_id, voucher_no)
        VALUES
          (#{row.taskId,jdbcType=BIGINT}, #{row.ordinal,jdbcType=INTEGER},
           #{row.transactionNo,jdbcType=LONGVARCHAR}, #{row.status,jdbcType=LONGVARCHAR},
           #{row.message,jdbcType=LONGVARCHAR}, #{row.ruleId,jdbcType=BIGINT},
           #{row.ruleVersion,jdbcType=INTEGER}, #{row.voucherId,jdbcType=BIGINT},
           #{row.voucherNo,jdbcType=LONGVARCHAR})
        """)
    int insertTaskItem(@Param("scope") FundBusinessScope scope, @Param("access") BusinessTableAccess access,
        @Param("row") FundVoucherTaskItemPersistenceRow row);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Update("""
        UPDATE `${scope.getTable(access)}`
        SET rule_id=#{ruleId,jdbcType=BIGINT}, rule_version=#{ruleVersion,jdbcType=INTEGER}
        WHERE task_id=#{taskId,jdbcType=BIGINT} AND item_ordinal=#{ordinal,jdbcType=INTEGER}
          AND status IS NULL AND rule_id IS NULL AND rule_version IS NULL
        """)
    int updateSelectedRule(@Param("scope") FundBusinessScope scope, @Param("access") BusinessTableAccess access,
        @Param("taskId") long taskId, @Param("ordinal") int ordinal, @Param("ruleId") long ruleId,
        @Param("ruleVersion") int ruleVersion);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Update("""
        UPDATE `${scope.getTable(access)}`
        SET status=#{status,jdbcType=LONGVARCHAR}, message=#{message,jdbcType=LONGVARCHAR},
            voucher_id=#{voucherId,jdbcType=BIGINT}, voucher_no=#{voucherNo,jdbcType=LONGVARCHAR}
        WHERE task_id=#{taskId,jdbcType=BIGINT} AND item_ordinal=#{ordinal,jdbcType=INTEGER}
          AND status IS NULL
        """)
    int completeTaskItem(@Param("scope") FundBusinessScope scope, @Param("access") BusinessTableAccess access,
        @Param("taskId") long taskId, @Param("ordinal") int ordinal, @Param("status") String status,
        @Param("message") String message, @Param("voucherId") Long voucherId, @Param("voucherNo") String voucherNo);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Update("""
        UPDATE `${scope.getTable(access)}`
        SET status=#{status,jdbcType=LONGVARCHAR}, success_count=#{successCount,jdbcType=INTEGER},
            failure_count=#{failureCount,jdbcType=INTEGER}, finished_at_text=#{finishedAtText,jdbcType=VARCHAR}
        WHERE task_id=#{taskId,jdbcType=BIGINT} AND status IS NULL AND finished_at_text IS NULL
        """)
    int completeTask(@Param("scope") FundBusinessScope scope, @Param("access") BusinessTableAccess access,
        @Param("taskId") long taskId, @Param("status") String status, @Param("successCount") int successCount,
        @Param("failureCount") int failureCount, @Param("finishedAtText") String finishedAtText);

    default List<FundVoucherAutomationTask> findTasks(FundBusinessScope scope) {
        BusinessTableAccess access = BusinessTableAccess.select("fund_voucher_task");
        before(scope, access);
        List<FundVoucherTaskPersistenceRow> rows = selectRawTasks(scope, access);
        after(scope);
        if (rows == null) throw invalid();
        return rows.stream().map(row -> toTask(scope, row.checked())).toList();
    }

    default Optional<FundVoucherAutomationTask> findTask(FundBusinessScope scope, long taskId) {
        return findTaskHeader(scope, taskId).map(row -> toTask(scope, row));
    }

    default Optional<FundVoucherTaskPersistenceRow> findTaskHeader(FundBusinessScope scope, long taskId) {
        if (taskId <= 0) throw invalid();
        BusinessTableAccess access = BusinessTableAccess.select("fund_voucher_task");
        before(scope, access);
        FundVoucherTaskPersistenceRow row = selectRawTask(scope, access, taskId);
        after(scope);
        if (row == null) return Optional.empty();
        if (row.id() == null || row.id() != taskId) throw invalid();
        return Optional.of(row.checked());
    }

    default List<FundVoucherTaskItemPersistenceRow> findTaskItems(FundBusinessScope scope, long taskId) {
        if (taskId <= 0) throw invalid();
        BusinessTableAccess access = BusinessTableAccess.select("fund_voucher_task_item");
        before(scope, access);
        List<FundVoucherTaskItemPersistenceRow> rows = selectRawTaskItems(scope, access, taskId);
        after(scope);
        if (rows == null) throw invalid();
        List<FundVoucherTaskItemPersistenceRow> checked = rows.stream().map(FundVoucherTaskItemPersistenceRow::checked).toList();
        for (int index = 0; index < checked.size(); index++) {
            FundVoucherTaskItemPersistenceRow item = checked.get(index);
            if (item.taskId() != taskId || item.ordinal() != index + 1) throw invalid();
        }
        return checked;
    }

    default FundVoucherTaskItemPersistenceRow requireTaskItem(FundBusinessScope scope, long taskId, int ordinal) {
        if (taskId <= 0 || ordinal <= 0) throw invalid();
        BusinessTableAccess access = BusinessTableAccess.select("fund_voucher_task_item");
        before(scope, access);
        FundVoucherTaskItemPersistenceRow row = selectRawTaskItem(scope, access, taskId, ordinal);
        after(scope);
        if (row == null || row.checked().taskId() != taskId || row.ordinal() != ordinal) throw invalid();
        return row;
    }

    default FundVoucherAutomationTask insertDraft(FundBusinessScope scope, FundVoucherAutomationTask task) {
        if (task == null) throw invalid();
        FundVoucherTaskPersistenceRow row = FundVoucherTaskPersistenceRow.fromTask(task);
        if (row.id() != null || row.status() != null || row.itemsIsNull() != 0 || row.finishedAtText() != null
            || task.items() == null || task.items().isEmpty()) throw invalid();
        BusinessTableAccess insert = BusinessTableAccess.insert("fund_voucher_task");
        var generated = new GeneratedTaskId();
        before(scope, insert);
        int affected = insertTask(scope, insert, row, generated);
        after(scope);
        if (affected != 1 || generated.id == null || generated.id <= 0) throw invalid();
        long id = generated.id;

        BusinessTableAccess insertItem = BusinessTableAccess.insert("fund_voucher_task_item");
        for (int index = 0; index < task.items().size(); index++) {
            FundVoucherTaskItemPersistenceRow item = FundVoucherTaskItemPersistenceRow.fromItem(id, index + 1,
                task.items().get(index));
            if (item.status() != null || item.message() != null || item.ruleId() != null || item.ruleVersion() != null
                || item.voucherId() != null || item.voucherNo() != null) throw invalid();
            before(scope, insertItem);
            int inserted = insertTaskItem(scope, insertItem, item);
            after(scope);
            if (inserted != 1) throw invalid();
        }
        return findTask(scope, id).orElseThrow(EnterpriseFundVoucherTaskMapper::invalid);
    }

    default void selectRule(FundBusinessScope scope, long taskId, int ordinal, FundVoucherRule rule) {
        if (taskId <= 0 || ordinal <= 0 || rule == null || rule.ruleId() <= 0 || rule.version() <= 0) throw invalid();
        BusinessTableAccess access = BusinessTableAccess.update("fund_voucher_task_item");
        before(scope, access);
        int affected = updateSelectedRule(scope, access, taskId, ordinal, rule.ruleId(), rule.version());
        after(scope);
        if (affected != 1) throw invalid();
    }

    default void completeItem(FundBusinessScope scope, long taskId, int ordinal, String status, String message,
        Long voucherId, String voucherNo) {
        if (taskId <= 0 || ordinal <= 0 || status == null || status.isBlank()
            || voucherId != null && voucherId <= 0) throw invalid();
        BusinessTableAccess access = BusinessTableAccess.update("fund_voucher_task_item");
        before(scope, access);
        int affected = completeTaskItem(scope, access, taskId, ordinal, status, message, voucherId, voucherNo);
        after(scope);
        if (affected != 1) throw invalid();
    }

    default FundVoucherAutomationTask finishTask(FundBusinessScope scope, long taskId, String status,
        int successCount, int failureCount, String finishedAtText) {
        if (taskId <= 0 || status == null || status.isBlank() || successCount < 0 || failureCount < 0
            || finishedAtText == null) throw invalid();
        BusinessTableAccess access = BusinessTableAccess.update("fund_voucher_task");
        before(scope, access);
        int affected = completeTask(scope, access, taskId, status, successCount, failureCount, finishedAtText);
        after(scope);
        if (affected != 1) throw invalid();
        return findTask(scope, taskId).orElseThrow(EnterpriseFundVoucherTaskMapper::invalid);
    }

    private FundVoucherAutomationTask toTask(FundBusinessScope scope, FundVoucherTaskPersistenceRow row) {
        if (row.id() == null || row.id() <= 0) throw invalid();
        List<FundVoucherTaskItemPersistenceRow> itemRows = findTaskItems(scope, row.id());
        List<FundVoucherAutomationItem> items = new ArrayList<>(itemRows.size());
        itemRows.forEach(item -> items.add(item.toItem()));
        return row.toTask(scope.getTenantCode(), items);
    }

    private static void before(FundBusinessScope scope, BusinessTableAccess access) {
        if (scope == null) throw invalid();
        scope.beforeSql();
        FundBusinessScope.requireForSql(scope, access);
    }

    private static void after(FundBusinessScope scope) { scope.afterSql(); }

    final class GeneratedTaskId {
        public Long id;
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("企业资金制证任务SQL访问不符合身份或完整性约束");
    }
}
