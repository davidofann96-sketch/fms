package com.fms.audit;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.common.exception.BusinessException;
import java.util.List;
import org.springframework.http.HttpStatus;

/** 15已登记的跨企业安全字段；未知来源不能将原始快照直接交付。 */
final class CrossTenantAuditProjection {
    private static final ObjectMapper JSON = new ObjectMapper(
        new JsonFactory().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION))
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    private CrossTenantAuditProjection() { }

    static List<AuditEvent> requireKnownSources(List<AuditEvent> events) {
        for (AuditEvent event : events) {
            if ("07".equals(event.moduleCode())) continue;
            if (!"audit_log".equals(event.moduleCode()) || !knownRead(event)) throw unavailable();
        }
        return events;
    }

    private static boolean knownRead(AuditEvent event) {
        if (!Integer.valueOf(1).equals(event.eventSchemaVersion()) || !"audit_log".equals(event.targetType())
            || !("QUERY".equals(event.action()) && "event_list".equals(event.targetCode())
                || "DETAIL".equals(event.action()) && "event_detail".equals(event.targetCode()))) return false;
        try {
            JsonNode before = JSON.readTree(event.beforeSnapshot());
            JsonNode after = JSON.readTree(event.afterSnapshot());
            if (before == null || !before.isObject() || before.size() != 0 || after == null || !after.isObject()) {
                return false;
            }
            if (event.crossTenant()) {
                JsonNode authorizationId = after.path("authorizationId");
                return after.size() == 2 && authorizationId.isIntegralNumber() && authorizationId.canConvertToLong()
                    && authorizationId.longValue() > 0 && "success".equals(after.path("result").asText());
            }
            return after.size() == 3 && "HOME".equals(after.path("scope").asText())
                && ("LIST".equals(after.path("rangeType").asText())
                    || "DETAIL".equals(after.path("rangeType").asText()))
                && "success".equals(after.path("result").asText());
        } catch (java.io.IOException | IllegalArgumentException invalid) {
            return false;
        }
    }

    private static BusinessException unavailable() {
        return new BusinessException(90150005, "审计来源字段范围暂不可核", HttpStatus.SERVICE_UNAVAILABLE);
    }
}
