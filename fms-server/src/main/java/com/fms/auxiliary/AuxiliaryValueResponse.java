package com.fms.auxiliary;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import java.time.Instant;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.NullNode;
import com.fasterxml.jackson.databind.node.TextNode;

public record AuxiliaryValueResponse(
    @JsonSerialize(using = ToStringSerializer.class) long id,
    String tenantCode,
    String dimCode,
    String valueCode,
    String valueName,
    Long parentGroupId,
    String groupName,
    boolean enabled,
    boolean used,
    String remark,
    Instant updatedAt,
    @JsonInclude(JsonInclude.Include.NON_NULL) String employeeRealName,
    @JsonInclude(JsonInclude.Include.NON_NULL) JsonNode projectParentValueId
) {
    public AuxiliaryValueResponse(long id, String tenantCode, String dimCode, String valueCode, String valueName,
        Long parentGroupId, String groupName, boolean enabled, boolean used, String remark, Instant updatedAt) {
        this(id, tenantCode, dimCode, valueCode, valueName, parentGroupId, groupName, enabled, used, remark, updatedAt, null, null);
    }

    public AuxiliaryValueResponse(long id, String tenantCode, String dimCode, String valueCode, String valueName,
        Long parentGroupId, String groupName, boolean enabled, boolean used, String remark, Instant updatedAt,
        String employeeRealName) {
        this(id, tenantCode, dimCode, valueCode, valueName, parentGroupId, groupName, enabled, used, remark,
            updatedAt, employeeRealName, null);
    }

    AuxiliaryValueResponse withProjectParent(Long parentId, boolean visible) {
        if (parentId != null && !visible) return this;
        return new AuxiliaryValueResponse(id, tenantCode, dimCode, valueCode, valueName, parentGroupId, groupName,
            enabled, used, remark, updatedAt, employeeRealName,
            parentId == null ? NullNode.getInstance() : TextNode.valueOf(parentId.toString()));
    }

    AuxiliaryValueResponse withEmployeeRealName(String realName) {
        if (realName == null) return this;
        return new AuxiliaryValueResponse(id, tenantCode, dimCode, valueCode, valueName, parentGroupId, groupName,
            enabled, used, remark, updatedAt, realName, projectParentValueId);
    }

    @JsonProperty("parentGroupIdText")
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public String parentGroupIdText() {
        return parentGroupId == null ? null : Long.toString(parentGroupId);
    }

    @JsonProperty("valueId")
    public String valueId() {
        return Long.toString(id);
    }
}
