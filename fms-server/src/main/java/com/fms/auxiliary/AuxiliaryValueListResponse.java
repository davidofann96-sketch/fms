package com.fms.auxiliary;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

public record AuxiliaryValueListResponse(
    String tenantCode,
    String dimCode,
    String displayName,
    boolean groupEnabled,
    List<AuxiliaryGroupResponse> groups,
    List<AuxiliaryValueResponse> values,
    @JsonInclude(JsonInclude.Include.NON_NULL) Integer page,
    @JsonInclude(JsonInclude.Include.NON_NULL) Integer pageSize,
    @JsonInclude(JsonInclude.Include.NON_NULL) Integer total
) {
}
