package com.fms.tenant;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.common.exception.BusinessException;
import com.fms.tenant.TenantQueryModels.InitializationComponent;
import com.fms.tenant.TenantQueryModels.InitializationFailure;
import com.fms.tenant.TenantQueryModels.InitializationState;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;

/** 同一企业内按发起成员、原键及动作核验已提交回执，HTTP只投影安全结果。 */
public final class TenantInitializationOperation {
    private static final ObjectMapper JSON = new ObjectMapper()
        .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    private TenantInitializationOperation() {}

    public enum Action { MANUAL, RETRY }
    public enum Status { SUCCEEDED, FAILED, UNKNOWN }

    public record Result(String requestKey, Action action, Status status,
        Map<InitializationComponent, ComponentResult> components) {
        public Result { components = Map.copyOf(components); }
    }

    public record ComponentResult(InitializationState state, String objectCount, InitializationFailure failure,
        String executedAt) {}

    record Receipt(String operationId, Status status, Map<InitializationComponent, Long> resultSeqs) {}

    static String requireRequestKey(String value) {
        if (!canonicalUuid(value)) throw invalidInput();
        return value;
    }

    static Action requireAction(String value) {
        for (Action action : Action.values()) {
            if (action.name().equals(value)) return action;
        }
        throw invalidInput();
    }

    static Receipt readReceipt(List<String> rows, String actorId, String requestKey, Action action) {
        return readReceipt(readStoredReceipt(rows), actorId, requestKey, action);
    }

    static JsonNode readStoredReceipt(List<String> rows) {
        if (rows == null || rows.size() != 1 || rows.getFirst() == null) throw unavailable();
        try {
            JsonNode projection = JSON.readTree(rows.getFirst());
            if (projection == null || !projection.isObject()
                || !absentOrObjectType(projection.path("rootType")) || !absentOrObjectType(projection.path("ownerType"))) {
                throw unavailable();
            }
            JsonNode receipt = projection.path("receipt");
            if (receipt.isMissingNode() || receipt.isNull()) return null;
            return receipt;
        } catch (JsonProcessingException malformed) {
            throw unavailable();
        }
    }

    static Receipt readReceipt(JsonNode receipt, String actorId, String requestKey, Action action) {
        if (receipt == null) return null;
        try {
            if (!receipt.isObject() || !actorId.equals(receipt.path("actorId").textValue())
                || !requestKey.equals(receipt.path("requestKey").textValue())) throw unavailable();
            var storedAction = receipt.path("action").textValue();
            if (!Action.MANUAL.name().equals(storedAction) && !Action.RETRY.name().equals(storedAction)) throw unavailable();
            // 动作不同则只按本次可查范围返回未知，避免借一种动作权限读另一种动作的结果。
            if (!action.name().equals(storedAction)) return null;
            String operationId = receipt.path("operationId").textValue();
            if (!canonicalUuid(operationId)) throw unavailable();
            JsonNode resultSeqs = receipt.path("resultSeqs");
            String status = receipt.path("status").textValue();
            if ("PENDING".equals(status)) {
                if (!resultSeqs.isObject() || !resultSeqs.isEmpty()) throw unavailable();
                return new Receipt(operationId, Status.UNKNOWN, Map.of());
            }
            if (!resultSeqs.isObject()) throw unavailable();
            var sequences = new EnumMap<InitializationComponent, Long>(InitializationComponent.class);
            for (var entry : resultSeqs.properties()) {
                String sequence = entry.getValue().textValue();
                if (sequence == null || !sequence.matches("[1-9][0-9]{0,18}")) throw unavailable();
                var component = InitializationComponent.valueOf(entry.getKey());
                if (component == InitializationComponent.ADMIN_USER || component == InitializationComponent.PRESET_ROLES
                    || component == InitializationComponent.SETTLEMENT_METHODS) throw unavailable();
                sequences.put(component, Long.parseLong(sequence));
            }
            if (action == Action.RETRY) {
                var component = InitializationComponent.valueOf(receipt.path("componentCode").asText());
                String prior = receipt.path("expectedResultSeq").textValue();
                if (TenantInitializationFailure.sourceField(component) == null || prior == null
                    || !prior.matches("[1-9][0-9]{0,18}") || sequences.size() != 1
                    || !Long.valueOf(Math.addExact(Long.parseLong(prior), 1)).equals(sequences.get(component))) {
                    throw unavailable();
                }
            }
            if (status == null) throw unavailable();
            Status terminal = Status.valueOf(status);
            if (terminal == Status.UNKNOWN) throw unavailable();
            return new Receipt(operationId, terminal, Map.copyOf(sequences));
        } catch (IllegalArgumentException | ArithmeticException malformed) {
            throw unavailable();
        }
    }

    static Result readResult(String key, Action action, Receipt receipt, List<TenantQueryModels.InitializationRow> rows) {
        if (receipt == null || receipt.status() == Status.UNKNOWN) return new Result(key, action, Status.UNKNOWN, Map.of());
        var facts = new TenantQuerySourceReader().decodeInitializationRows(rows);
        if (!facts.references().keySet().equals(receipt.resultSeqs().keySet())) throw unavailable();
        var components = new EnumMap<InitializationComponent, ComponentResult>(InitializationComponent.class);
        var expectedState = InitializationState.valueOf(receipt.status().name());
        receipt.resultSeqs().forEach((code, sequence) -> {
            var reference = facts.references().get(code);
            var item = facts.components().get(code);
            if (!receipt.operationId().equals(reference.operationId()) || sequence != reference.resultSeq()
                || item.state() != expectedState) throw unavailable();
            components.put(code, new ComponentResult(item.state(), item.objectCount(), item.failure(), item.executedAt()));
        });
        return new Result(key, action, receipt.status(), components);
    }

    private static boolean absentOrObjectType(JsonNode value) {
        return value.isNull() || value.isMissingNode() || "OBJECT".equals(value.textValue());
    }

    static boolean canonicalUuid(String value) {
        return value != null && value.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
    }

    static BusinessException invalidInput() {
        return new BusinessException(4001, "初始化请求参数无效", HttpStatus.BAD_REQUEST);
    }

    static BusinessException unavailable() {
        return new BusinessException(1081, "初始化操作暂不可核，请按原请求编号核实", HttpStatus.SERVICE_UNAVAILABLE);
    }

    static BusinessException conflict() {
        return new BusinessException(1080, "初始化请求或依据已变化，请重新核对", HttpStatus.CONFLICT);
    }
}
