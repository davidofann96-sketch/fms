package com.fms.auxiliary;

import java.time.Instant;
import java.util.List;

public record AuxiliaryValueRecord(
    long id,
    String tenantCode,
    String dimCode,
    String valueCode,
    String valueName,
    Long parentGroupId,
    boolean enabled,
    String remark,
    List<String> usedBy,
    Instant updatedAt
) {
    public AuxiliaryValueRecord(
        String tenantCode,
        String dimCode,
        String valueCode,
        String valueName,
        Long parentGroupId,
        boolean enabled,
        String remark,
        List<String> usedBy
    ) {
        this(0, tenantCode, dimCode, valueCode, valueName, parentGroupId, enabled, remark, usedBy, Instant.now());
    }

    public AuxiliaryValueResponse toResponse(String groupName) {
        return new AuxiliaryValueResponse(
            id,
            tenantCode,
            dimCode,
            valueCode,
            valueName,
            parentGroupId,
            groupName,
            enabled,
            usedBy != null && !usedBy.isEmpty(),
            remark,
            updatedAt
        );
    }

    public AuxiliaryValueRecord withId(long nextId) {
        return new AuxiliaryValueRecord(
            nextId,
            tenantCode,
            dimCode,
            valueCode,
            valueName,
            parentGroupId,
            enabled,
            remark,
            usedBy,
            updatedAt
        );
    }

    public AuxiliaryValueRecord withDetails(String nextValueName, Long nextParentGroupId, String nextRemark) {
        return new AuxiliaryValueRecord(
            id,
            tenantCode,
            dimCode,
            valueCode,
            nextValueName,
            nextParentGroupId,
            enabled,
            nextRemark,
            usedBy,
            Instant.now()
        );
    }

    public AuxiliaryValueRecord withEnabled(boolean nextEnabled) {
        return new AuxiliaryValueRecord(
            id,
            tenantCode,
            dimCode,
            valueCode,
            valueName,
            parentGroupId,
            nextEnabled,
            remark,
            usedBy,
            Instant.now()
        );
    }
}
