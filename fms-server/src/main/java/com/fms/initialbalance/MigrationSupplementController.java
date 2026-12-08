package com.fms.initialbalance;

import com.fms.common.api.ApiResponse;
import com.fms.common.context.RequestContextHolder;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/initial-balances/migration-supplements")
public final class MigrationSupplementController {
    private final MigrationSupplementService supplements;

    public MigrationSupplementController(MigrationSupplementService supplements) {
        this.supplements = supplements;
    }

    @GetMapping
    public ResponseEntity<ApiResponse<MigrationSupplementService.Page>> list(
        @RequestParam(required = false) String purpose, @RequestParam(required = false) String cursor) {
        return response(supplements.list(purpose, cursor));
    }

    @GetMapping("/operations/{operationId}")
    public ResponseEntity<ApiResponse<MigrationSupplementService.OperationResult>> operation(@PathVariable String operationId) {
        return response(supplements.operation(operationId));
    }

    @PutMapping
    public ResponseEntity<ApiResponse<MigrationSupplementService.OperationResult>> save(
        @RequestBody MigrationSupplementService.SaveRequest request) {
        return response(supplements.save(request));
    }

    private static <T> ResponseEntity<ApiResponse<T>> response(T value) {
        var context = RequestContextHolder.get();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(ApiResponse.success(value, context == null ? "" : context.requestId()));
    }
}
