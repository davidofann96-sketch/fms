package com.fms.external;

record ExternalMappingSuggestion(
    String dimensionType,
    String externalName,
    long targetValueId,
    String targetValueCode,
    String targetValueName
) {
}
