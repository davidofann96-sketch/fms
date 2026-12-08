package com.fms.role;

import com.fms.common.api.ApiResponse;
import com.fms.common.context.RequestContextHolder;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/roles")
public class RoleController {
    private final RoleService roleService;

    public RoleController(RoleService roleService) {
        this.roleService = roleService;
    }

    @GetMapping
    public ApiResponse<List<RoleResponse>> list() {
        return ApiResponse.success(roleService.list(), requestId());
    }

    @PostMapping
    public ApiResponse<RoleResponse> create(@Valid @RequestBody RoleCreateRequest request) {
        return ApiResponse.success(roleService.create(request), requestId());
    }

    @PutMapping("/{id}")
    public ApiResponse<RoleResponse> update(@PathVariable long id, @Valid @RequestBody RoleUpdateRequest request) {
        return ApiResponse.success(roleService.update(id, request), requestId());
    }

    @GetMapping("/{id}/field-permissions")
    public ApiResponse<List<RoleFieldPermissionResponse>> fieldPermissions(@PathVariable long id) {
        return ApiResponse.success(roleService.fieldPermissions(id), requestId());
    }

    @GetMapping("/field-permission-catalog")
    public ApiResponse<List<RoleFieldPermissionResponse>> fieldPermissionCatalog() {
        return ApiResponse.success(roleService.fieldPermissionCatalog(), requestId());
    }

    @GetMapping("/action-catalog")
    public ApiResponse<List<RoleActionResponse>> actionCatalog() {
        return ApiResponse.success(roleService.actionCatalog(), requestId());
    }

    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(@PathVariable long id) {
        roleService.delete(id);
        return ApiResponse.success(null, requestId());
    }

    private String requestId() {
        return RequestContextHolder.get() == null ? "" : RequestContextHolder.get().requestId();
    }
}
