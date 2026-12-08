package com.fms.external;

import com.fasterxml.jackson.annotation.JsonProperty;

public record ExternalDocumentDimension(
    @JsonProperty("dimension_type") String dimensionType,
    @JsonProperty("external_code") String externalCode,
    String name,
    @JsonProperty("wx_user_id") String wxUserId,
    @JsonProperty("wx_department_id") String wxDepartmentId
) { }
