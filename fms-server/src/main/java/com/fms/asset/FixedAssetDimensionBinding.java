package com.fms.asset;

import com.fasterxml.jackson.databind.JsonNode;

public record FixedAssetDimensionBinding(long valueId, JsonNode referenceBasis) { }
