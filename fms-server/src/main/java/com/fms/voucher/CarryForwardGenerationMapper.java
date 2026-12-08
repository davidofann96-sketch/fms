package com.fms.voucher;

import com.fms.tenant.TenantTableRouteService.AccountingBusinessReadScope;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.function.Supplier;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 从当前企业的07生成链回读08原生结转事实，供期间服务核对实际结果。 */
@Mapper
interface CarryForwardGenerationMapper {
    int PAGE_SIZE = 256;

    /** 多返回一条可识别同一操作和方向的重复事件，并由调用方拒绝采用。 */
    default List<EventRow> events(AccountingBusinessReadScope scope, byte[] operationId, String role) {
        return read(scope, () -> selectEvents(scope, operationId, role));
    }

    /** 回读同一事件的确切正修订，保留实际状态和原始证据。 */
    default GenerationRow generation(AccountingBusinessReadScope scope, long eventId, long generationId) {
        return read(scope, () -> selectGeneration(scope, eventId, generationId));
    }

    /** 调用方在同一企业事务内按行ID遍历组和分录，首批游标为空。 */
    default List<ItemRow> items(AccountingBusinessReadScope scope, long generationId, Long afterId) {
        return read(scope, () -> selectItems(scope, generationId, afterId));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "id", javaType = Long.class, id = true),
        @Arg(column = "current_generation_id", javaType = Long.class),
        @Arg(column = "event_type_id", javaType = Long.class),
        @Arg(column = "type_version_id", javaType = Long.class),
        @Arg(column = "predecessor_event_id", javaType = Long.class),
        @Arg(column = "business_date", javaType = LocalDate.class),
        @Arg(column = "accounting_date", javaType = LocalDate.class),
        @Arg(column = "status", javaType = String.class),
        @Arg(column = "currency_code", javaType = String.class),
        @Arg(column = "input_json", javaType = String.class),
        @Arg(column = "input_sha256", javaType = byte[].class),
        @Arg(column = "source_event_key", javaType = byte[].class),
        @Arg(column = "create_time", javaType = LocalDateTime.class),
        @Arg(column = "update_time", javaType = LocalDateTime.class)
    })
    @Select("""
        SELECT id, current_generation_id, event_type_id, type_version_id, predecessor_event_id,
               business_date, accounting_date, status, currency_code, input_json, input_sha256,
               source_event_key, create_time, update_time
        FROM `${scope.accountingEventGenerationTable}`
        WHERE emitter_code = _binary'08'
          AND source_resource = _binary'period_native_operation'
          AND source_object_id = #{operationId,jdbcType=VARBINARY}
          AND source_version = X'31'
          AND event_role = CAST(#{role,jdbcType=VARCHAR} AS BINARY)
          AND event_id IS NULL AND revision_no = 0
        ORDER BY id
        LIMIT 2
        """)
    List<EventRow> selectEvents(@Param("scope") AccountingBusinessReadScope scope,
        @Param("operationId") byte[] operationId, @Param("role") String role);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "id", javaType = Long.class, id = true),
        @Arg(column = "event_id", javaType = Long.class),
        @Arg(column = "revision_no", javaType = Long.class),
        @Arg(column = "generation_key", javaType = byte[].class),
        @Arg(column = "mode", javaType = String.class),
        @Arg(column = "status", javaType = String.class),
        @Arg(column = "control_mode", javaType = String.class),
        @Arg(column = "frozen_versions_json", javaType = String.class),
        @Arg(column = "interpretation_json", javaType = String.class),
        @Arg(column = "result_json", javaType = String.class),
        @Arg(column = "error_json", javaType = String.class),
        @Arg(column = "create_time", javaType = LocalDateTime.class),
        @Arg(column = "update_time", javaType = LocalDateTime.class)
    })
    @Select("""
        SELECT id, event_id, revision_no, generation_key, mode, status, control_mode,
               frozen_versions_json, interpretation_json, result_json, error_json, create_time, update_time
        FROM `${scope.accountingEventGenerationTable}`
        WHERE id = #{generationId,jdbcType=BIGINT} AND event_id = #{eventId,jdbcType=BIGINT} AND revision_no > 0
        """)
    GenerationRow selectGeneration(@Param("scope") AccountingBusinessReadScope scope,
        @Param("eventId") long eventId, @Param("generationId") long generationId);

    // 缺少实际凭证或分录时也保留关系行。分录返回真实归属，调用方可识别缺证及归属冲突。
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "id", javaType = Long.class, id = true),
        @Arg(column = "generation_id", javaType = Long.class),
        @Arg(column = "item_kind", javaType = String.class),
        @Arg(column = "group_id", javaType = Long.class),
        @Arg(column = "group_key", javaType = byte[].class),
        @Arg(column = "entry_key", javaType = byte[].class),
        @Arg(column = "group_tuple_json", javaType = String.class),
        @Arg(column = "template_id", javaType = Long.class),
        @Arg(column = "template_version_id", javaType = Long.class),
        @Arg(column = "voucher_id", javaType = Long.class),
        @Arg(column = "voucher_entry_id", javaType = Long.class),
        @Arg(column = "rule_version_id", javaType = Long.class),
        @Arg(column = "entry_rule_key", javaType = byte[].class),
        @Arg(column = "source_unit_key", javaType = byte[].class),
        @Arg(column = "raw_amount_json", javaType = String.class),
        @Arg(column = "confirmed_debit", javaType = BigDecimal.class),
        @Arg(column = "confirmed_credit", javaType = BigDecimal.class),
        @Arg(column = "resolution_json", javaType = String.class),
        @Arg(column = "exit_proof_json", javaType = String.class),
        @Arg(column = "live_voucher_id", javaType = Long.class),
        @Arg(column = "voucher_status", javaType = String.class),
        @Arg(column = "voucher_ever_posted", javaType = Integer.class),
        @Arg(column = "live_entry_voucher_id", javaType = Long.class)
    })
    @Select("""
        <script>
        SELECT i.id, i.generation_id, i.item_kind, i.group_id, i.group_key, i.entry_key, i.group_tuple_json,
               i.template_id, i.template_version_id, i.voucher_id, i.voucher_entry_id, i.rule_version_id,
               i.entry_rule_key, i.source_unit_key, i.raw_amount_json, i.confirmed_debit, i.confirmed_credit,
               i.resolution_json, i.exit_proof_json, v.voucher_id AS live_voucher_id, v.status AS voucher_status,
               v.ever_posted AS voucher_ever_posted, e.voucher_id AS live_entry_voucher_id
        FROM `${scope.accountingGenerationItemTable}` i
        LEFT JOIN `${scope.voucherTable}` v ON v.voucher_id = i.voucher_id
        LEFT JOIN `${scope.voucherEntryTable}` e ON e.entry_id = i.voucher_entry_id
        WHERE i.generation_id = #{generationId,jdbcType=BIGINT}
          <if test="afterId != null">AND i.id &gt; #{afterId,jdbcType=BIGINT}</if>
        ORDER BY i.id
        """ + "LIMIT " + PAGE_SIZE + "</script>")
    List<ItemRow> selectItems(@Param("scope") AccountingBusinessReadScope scope,
        @Param("generationId") long generationId, @Param("afterId") Long afterId);

    private static <T> T read(AccountingBusinessReadScope scope, Supplier<T> query) {
        scope.requireCarryForwardFacts();
        scope.beforeSql();
        boolean claimed = false;
        Throwable failure = null;
        try {
            AccountingBusinessReadScope.requireForSql(scope);
            claimed = true;
            return query.get();
        } catch (RuntimeException | Error thrown) {
            failure = thrown;
            throw thrown;
        } finally {
            try {
                if (claimed) scope.afterSql(); else scope.close();
            } catch (RuntimeException | Error cleanup) {
                if (failure == null) throw cleanup;
                failure.addSuppressed(cleanup);
            }
        }
    }

    record EventRow(Long id, Long currentGenerationId, Long eventTypeId, Long typeVersionId,
                    Long predecessorEventId, LocalDate businessDate, LocalDate accountingDate, String status,
                    String currencyCode, String inputJson, byte[] inputSha256, byte[] sourceEventKey,
                    LocalDateTime createTime, LocalDateTime updateTime) { }

    record GenerationRow(Long id, Long eventId, Long revisionNo, byte[] generationKey, String mode, String status,
                         String controlMode, String frozenVersionsJson, String interpretationJson, String resultJson,
                         String errorJson, LocalDateTime createTime, LocalDateTime updateTime) { }

    record ItemRow(Long id, Long generationId, String itemKind, Long groupId, byte[] groupKey, byte[] entryKey,
                   String groupTupleJson, Long templateId, Long templateVersionId, Long voucherId,
                   Long voucherEntryId, Long ruleVersionId, byte[] entryRuleKey, byte[] sourceUnitKey,
                   String rawAmountJson, BigDecimal confirmedDebit, BigDecimal confirmedCredit, String resolutionJson,
                   String exitProofJson, Long liveVoucherId, String voucherStatus, Integer voucherEverPosted,
                   Long liveEntryVoucherId) { }
}
