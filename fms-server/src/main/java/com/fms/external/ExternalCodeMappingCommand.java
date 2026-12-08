package com.fms.external;

import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fms.auxiliary.AuxiliaryValueStatusRequest.ValueIdDeserializer;

public record ExternalCodeMappingCommand(
    String source, String dimensionType, String externalCode, String externalName,
    @JsonDeserialize(using = ValueIdDeserializer.class) long targetValueId
) {
}
