package com.fms.auxiliary;

import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import jakarta.validation.constraints.NotBlank;

public record AuxiliaryValueCreateRequest(
    @NotBlank String tenantCode,
    @NotBlank String dimCode,
    String valueCode,
    @NotBlank @JsonDeserialize(using = AuxiliaryValueUpdateRequest.NameDeserializer.class) String valueName,
    String groupName,
    @JsonDeserialize(using = AuxiliaryValueParentGroup.Deserializer.class) AuxiliaryValueParentGroup parentGroupId,
    @JsonDeserialize(using = AuxiliaryProjectParent.Deserializer.class) AuxiliaryProjectParent projectParentValueId,
    String remark
) {
    public AuxiliaryValueCreateRequest(String tenantCode, String dimCode, String valueCode, String valueName,
        String groupName, AuxiliaryValueParentGroup parentGroupId, String remark) {
        this(tenantCode, dimCode, valueCode, valueName, groupName, parentGroupId, null, remark);
    }

    public AuxiliaryValueCreateRequest(String tenantCode, String dimCode, String valueCode, String valueName,
        String groupName, String remark) {
        this(tenantCode, dimCode, valueCode, valueName, groupName, null, null, remark);
    }
}
