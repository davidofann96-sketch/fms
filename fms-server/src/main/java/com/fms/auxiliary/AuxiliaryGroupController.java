package com.fms.auxiliary;

import com.fms.common.api.ApiResponse;
import com.fms.common.context.RequestContextHolder;
import com.fms.security.PermissionService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/aux-dim-groups")
public class AuxiliaryGroupController {
    private final AuxiliaryService service;
    private final PermissionService permissionService;

    public AuxiliaryGroupController(AuxiliaryService service, PermissionService permissionService) {
        this.service = service;
        this.permissionService = permissionService;
    }

    @PostMapping
    public ApiResponse<?> create(@RequestBody String request) {
        permissionService.require("auxiliary_group:create");
        return response(service.createGroup(request));
    }

    @PutMapping("/{groupId}")
    public ApiResponse<?> rename(@PathVariable("groupId") long groupId, @RequestBody String request) {
        permissionService.require("auxiliary_group:edit");
        return response(service.renameGroup(groupId, request));
    }

    @DeleteMapping("/{groupId}")
    public ResponseEntity<ApiResponse<AuxiliaryService.GroupDeletionBlock>> delete(@PathVariable("groupId") long groupId,
        @RequestBody String request) {
        permissionService.require("auxiliary_group:delete");
        var result = service.checkGroupDeletion(groupId, request);
        String message = "DIRECT_REFERENCE".equals(result.status()) ? "分组仍有下级或维度值引用，请先解除引用"
            : "分组的生效配置引用尚无法核实";
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new ApiResponse<>(52033, message, result, requestId()));
    }

    private ApiResponse<?> response(AuxiliaryRuleOperationReceipt.Outcome outcome) {
        Object response = outcome.result() == null ? outcome : outcome.result().deepCopy().put("operationId", outcome.operationId());
        return ApiResponse.success(response, requestId());
    }

    private String requestId() {
        return RequestContextHolder.get() == null ? "" : RequestContextHolder.get().requestId();
    }
}
