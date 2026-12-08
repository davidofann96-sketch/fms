package com.fms.external;

import java.time.LocalDateTime;

public record ExternalUnknownCodePolicy(long policyId, String tenantCode, String dimensionType, String mode, LocalDateTime updatedAt) { }
