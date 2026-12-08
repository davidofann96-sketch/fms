package com.fms.role;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.List;

public final class RoleUpdateRequest {
    @JsonProperty @NotBlank private String roleName;
    @JsonProperty private String expectedRoleRevision;
    private DataScope dataScope;
    private List<String> permissions;
    private Boolean enabled;
    private List<@Valid FieldSetting> fieldPermissions;
    private String remark;
    private boolean remarkSupplied;
    private boolean managementFieldsSupplied;

    public RoleUpdateRequest() { }

    public RoleUpdateRequest(String roleName, DataScope dataScope, List<String> permissions,
            String expectedRoleRevision, Boolean enabled, List<FieldSetting> fieldPermissions) {
        this.roleName = roleName;
        this.dataScope = dataScope;
        this.permissions = permissions;
        this.expectedRoleRevision = expectedRoleRevision;
        this.enabled = enabled;
        this.fieldPermissions = fieldPermissions;
        this.managementFieldsSupplied = permissions != null || enabled != null || fieldPermissions != null;
    }
    public record FieldSetting(@NotBlank String resourceCode, @NotBlank String fieldCode,
            @NotNull com.fms.auth.FieldAccessLevel accessLevel) { }
    public RoleUpdateRequest(String roleName, DataScope dataScope, List<String> permissions) {
        this(roleName, dataScope, permissions, null, null, null);
    }
    public RoleUpdateRequest(String roleName, DataScope dataScope, List<String> permissions,
            String expectedRoleRevision, Boolean enabled) {
        this(roleName, dataScope, permissions, expectedRoleRevision, enabled, null);
    }

    @JsonSetter(value = "dataScope", nulls = Nulls.FAIL)
    void setDataScope(DataScope value) { dataScope = value; }
    @JsonSetter("permissions")
    void setPermissions(List<String> value) {
        managementFieldsSupplied = true;
        permissions = value;
    }
    @JsonSetter("enabled")
    void setEnabled(Boolean value) {
        managementFieldsSupplied = true;
        enabled = value;
    }
    @JsonSetter("fieldPermissions")
    void setFieldPermissions(List<FieldSetting> value) {
        managementFieldsSupplied = true;
        fieldPermissions = value;
    }
    @JsonSetter("remark")
    void setRemark(String value) {
        remarkSupplied = true;
        remark = value;
    }
    @JsonAnySetter
    void rejectUnknownField(String name, JsonNode ignored) {
        throw new IllegalArgumentException("角色编辑包含不允许的字段");
    }

    /** 缺省范围表示基本资料提交；原配置提交显式传范围。 */
    boolean basicEdit() {
        if ((dataScope == null && managementFieldsSupplied) || (dataScope != null && remarkSupplied)) {
            throw new IllegalArgumentException("角色基本资料与管理配置字段不匹配");
        }
        return dataScope == null;
    }

    String nextRemark(String current) { return remarkSupplied ? remark : current; }
    public String roleName() { return roleName; }
    public String expectedRoleRevision() { return expectedRoleRevision; }
    public DataScope dataScope() { return dataScope; }
    public List<String> permissions() { return permissions; }
    public Boolean enabled() { return enabled; }
    public List<FieldSetting> fieldPermissions() { return fieldPermissions; }
}
