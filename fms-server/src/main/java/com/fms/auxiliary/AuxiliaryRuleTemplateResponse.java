package com.fms.auxiliary;

import java.util.List;

public record AuxiliaryRuleTemplateResponse(
    String templateCode,
    String templateName,
    String subjectScope,
    List<String> dimTypes,
    String required,
    List<String> applicableBusinesses,
    String status,
    String description
) {
}
