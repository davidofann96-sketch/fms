package com.fms.auxiliary;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;

public record AuxiliaryGroupResponse(
    long id,
    String tenantCode,
    String dimCode,
    String groupName,
    Long parentGroupId,
    int sortOrder,
    Instant updatedAt
) {
    @JsonProperty("groupId")
    public String groupId() {
        return Long.toString(id);
    }
}
