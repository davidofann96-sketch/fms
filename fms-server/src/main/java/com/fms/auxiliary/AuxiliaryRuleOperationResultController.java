package com.fms.auxiliary;

import com.fms.common.api.ApiResponse;
import com.fms.common.context.RequestContextHolder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/aux-operations")
public class AuxiliaryRuleOperationResultController {
    private final AuxiliaryRuleOperationResultService service;

    public AuxiliaryRuleOperationResultController(AuxiliaryRuleOperationResultService service) {
        this.service = service;
    }

    @GetMapping("/{operationId}")
    public ApiResponse<AuxiliaryRuleOperationReceipt.Outcome> result(@PathVariable("operationId") String operationId,
        @RequestParam("action") AuxiliaryRuleOperationReceipts.Action action) {
        var context = RequestContextHolder.get();
        return ApiResponse.success(service.result(action, operationId), context == null ? "" : context.requestId());
    }
}
