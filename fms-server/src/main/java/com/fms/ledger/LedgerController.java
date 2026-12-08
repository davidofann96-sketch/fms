package com.fms.ledger;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fms.common.api.ApiResponse;
import com.fms.common.context.RequestContextHolder;
import com.fms.common.exception.BusinessException;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping({"/api/v1/ledger", "/api/v1/ledgers"})
public class LedgerController {
    private final LedgerQuerySnapshotService snapshots;

    public LedgerController(LedgerQuerySnapshotService snapshots) {
        this.snapshots = snapshots;
    }

    @GetMapping("/{ledgerType}/filter-options")
    public ApiResponse<ObjectNode> filterOptions(@PathVariable String ledgerType,
        @RequestParam MultiValueMap<String, String> parameters) {
        return ApiResponse.success(snapshots.filterOptions(ledgerType, singleValues(parameters)), requestId());
    }

    @GetMapping("/trial-balance")
    public ApiResponse<ObjectNode> trialBalance(@RequestParam MultiValueMap<String, String> parameters) {
        return query(LedgerQuerySnapshotService.Kind.BALANCE, parameters);
    }

    @GetMapping("/general")
    public ApiResponse<ObjectNode> general(@RequestParam MultiValueMap<String, String> parameters) {
        return query(LedgerQuerySnapshotService.Kind.GENERAL, parameters);
    }

    @GetMapping("/detail")
    public ApiResponse<ObjectNode> detail(@RequestParam MultiValueMap<String, String> parameters) {
        return query(LedgerQuerySnapshotService.Kind.DETAIL, parameters);
    }

    @GetMapping({"/cash-bank-journal", "/journal"})
    public ApiResponse<ObjectNode> cashBankJournal(@RequestParam MultiValueMap<String, String> parameters) {
        return query(LedgerQuerySnapshotService.Kind.JOURNAL, parameters);
    }

    private ApiResponse<ObjectNode> query(LedgerQuerySnapshotService.Kind kind, MultiValueMap<String, String> parameters) {
        var inputs = singleValues(parameters);
        if (inputs.containsKey("parentQuerySnapshotRef") || inputs.containsKey("parentQueryDigest") || inputs.containsKey("sourceRowKey")) {
            if (!inputs.keySet().equals(java.util.Set.of("parentQuerySnapshotRef", "parentQueryDigest", "sourceRowKey"))) {
                throw new BusinessException(400101, "账簿穿透条件从原查询继承", HttpStatus.BAD_REQUEST);
            }
            var derived = snapshots.derive(kind, inputs.get("parentQuerySnapshotRef"), inputs.get("parentQueryDigest"), inputs.get("sourceRowKey"));
            return ApiResponse.success(derived, requestId());
        }
        var query = snapshots.requestQuery(kind, inputs, false);
        var result = snapshots.read(query, snapshots.pageRequest(inputs));
        return ApiResponse.success(result, requestId());
    }

    @GetMapping("/export")
    public ApiResponse<LedgerFileResponse> export(@RequestParam MultiValueMap<String, String> parameters) {
        var inputs = singleValues(parameters);
        var query = snapshots.requestQuery(LedgerQuerySnapshotService.kind(inputs.get("ledgerType")), inputs, false);
        var result = snapshots.export(query, inputs.get("querySnapshotRef"), inputs.get("queryDigest"), inputs.get("format"));
        return ApiResponse.success(result, requestId());
    }

    @PostMapping("/print-audit")
    public ApiResponse<ObjectNode> recordPrint(@RequestParam MultiValueMap<String, String> parameters) {
        var inputs = singleValues(parameters);
        var query = snapshots.requestQuery(LedgerQuerySnapshotService.kind(inputs.get("ledgerType")), inputs, true);
        var result = snapshots.print(query, inputs.get("querySnapshotRef"), inputs.get("queryDigest"));
        return ApiResponse.success(result, requestId());
    }

    @GetMapping("/{ledgerType}/export")
    public ApiResponse<LedgerFileResponse> exportSnapshot(@PathVariable String ledgerType,
        @RequestParam String querySnapshotRef, @RequestParam String queryDigest, @RequestParam String format) {
        var query = snapshots.outputQuery(ledgerType, querySnapshotRef, queryDigest);
        var result = snapshots.export(query, querySnapshotRef, queryDigest, format);
        return ApiResponse.success(result, requestId());
    }

    @GetMapping("/{ledgerType}/print")
    public ApiResponse<ObjectNode> printSnapshot(@PathVariable String ledgerType,
        @RequestParam String querySnapshotRef, @RequestParam String queryDigest) {
        var query = snapshots.outputQuery(ledgerType, querySnapshotRef, queryDigest);
        var result = snapshots.print(query, querySnapshotRef, queryDigest);
        return ApiResponse.success(result, requestId());
    }

    @GetMapping("/{ledgerType}/voucher-detail")
    public ApiResponse<ObjectNode> drillVoucher(@PathVariable String ledgerType, @RequestParam String querySnapshotRef,
        @RequestParam String queryDigest, @RequestParam String sourceRowKey) {
        var query = snapshots.outputQuery(ledgerType, querySnapshotRef, queryDigest);
        var detail = snapshots.drillVoucher(query, querySnapshotRef, queryDigest, sourceRowKey);
        return ApiResponse.success(detail, requestId());
    }

    private static Map<String, String> singleValues(MultiValueMap<String, String> parameters) {
        Map<String, String> values = new LinkedHashMap<>();
        parameters.forEach((name, supplied) -> {
            if (supplied == null || supplied.size() != 1 || supplied.get(0) == null) {
                throw new BusinessException(400101, "账簿请求参数须为单值", HttpStatus.BAD_REQUEST);
            }
            values.put(name, supplied.get(0));
        });
        return Map.copyOf(values);
    }

    @ExceptionHandler(org.springframework.dao.DataAccessException.class)
    public org.springframework.http.ResponseEntity<ApiResponse<Void>> sourceFailure(org.springframework.dao.DataAccessException failure) {
        return org.springframework.http.ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
            .body(ApiResponse.failure(500101, "账簿来源读取或审计失败，请稍后重试", requestId()));
    }

    private String requestId() {
        return RequestContextHolder.get() == null ? "" : RequestContextHolder.get().requestId();
    }
}
