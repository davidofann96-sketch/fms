package com.fms.voucher;

import com.fms.audit.AuditEvent;
import com.fms.common.exception.BusinessException;
import com.fms.tenant.TenantTableRouteService.VoucherBusinessScope;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.springframework.http.HttpStatus;

@Mapper
public interface VoucherOperationHistoryMapper {

    default List<AuditEvent> find(VoucherBusinessScope scope, VoucherService.HistoryTarget target) {
        List<Row> rows = selectForTarget(scope, target);
        scope.checkCurrentAction();
        return rows.stream().map(Row::event).toList();
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="auditTable" value="@com.fms.tenant.TenantTableRouteService$VoucherBusinessScope@voucherOperationHistoryTable(scope,target)"/>
        SELECT event_id AS eventId, tenant_code AS tenantCode, target_code AS targetCode,
               action_type AS action, change_summary AS changeSummary, occurred_at_iso AS occurredAtIso,
               actor_kind AS actorKind, operator_user_id AS operatorUserId,
               operator_username AS operatorUsername, operator_real_name AS operatorRealName,
               cross_tenant AS crossTenant, source_tenant_code AS sourceTenantCode, event_schema_version AS schemaVersion
        FROM `${auditTable}`
        WHERE BINARY tenant_code = BINARY #{target.tenantCode,jdbcType=VARCHAR}
          AND BINARY module_code = BINARY '07' AND BINARY target_type = BINARY 'VOUCHER'
          AND BINARY target_code = BINARY CAST(#{target.voucherId,jdbcType=BIGINT} AS CHAR)
        ORDER BY occurred_at_iso DESC, event_id DESC
        </script>
        """)
    List<Row> selectForTarget(@Param("scope") VoucherBusinessScope scope,
        @Param("target") VoucherService.HistoryTarget target);

    record Row(long eventId, String tenantCode, String targetCode, String action, String changeSummary,
        String occurredAtIso, String actorKind, Long operatorUserId, String operatorUsername, String operatorRealName,
        boolean crossTenant, String sourceTenantCode, Integer schemaVersion) {
        private AuditEvent event() {
            if (schemaVersion == null || schemaVersion < 0 || schemaVersion > 1) {
                throw new BusinessException(1090, "凭证操作历史版本不可核实", HttpStatus.SERVICE_UNAVAILABLE);
            }
            String display = operatorRealName == null || operatorRealName.isBlank() ? operatorUsername : operatorRealName;
            return new AuditEvent(eventId, tenantCode, action, "VOUCHER", targetCode, null, null, display,
                crossTenant, sourceTenantCode, null, "07", changeSummary, occurredAtIso, null, schemaVersion,
                new AuditEvent.ReadFacts(actorKind, operatorUserId, operatorUsername, null, null, null));
        }
    }
}
