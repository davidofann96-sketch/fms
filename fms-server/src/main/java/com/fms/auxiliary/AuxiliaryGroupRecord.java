package com.fms.auxiliary;

import java.time.Instant;

public record AuxiliaryGroupRecord(
    long id,
    String tenantCode,
    String dimCode,
    String groupName,
    Long parentGroupId,
    int sortOrder,
    Instant updatedAt
) {
    public AuxiliaryGroupResponse toResponse() {
        return new AuxiliaryGroupResponse(id, tenantCode, dimCode, groupName, parentGroupId, sortOrder, updatedAt);
    }

    public AuxiliaryGroupRecord withId(long nextId) {
        return new AuxiliaryGroupRecord(nextId, tenantCode, dimCode, groupName, parentGroupId, sortOrder, updatedAt);
    }
}
