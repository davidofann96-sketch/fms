package com.fms.crossauth;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDate;
import java.util.Set;

/** 归档中的跨企业授权关系元数据，不包含凭据或另一企业业务数据。 */
public record CrossTenantAuthorizationArchiveRecord(
    long authorizationId,
    String sourceTenantCode,
    String targetTenantCode,
    String tenantRole,
    JsonNode permissions,
    LocalDate validFrom,
    LocalDate validUntil,
    CrossTenantAuthorizationStatus status,
    String description,
    @JsonInclude(JsonInclude.Include.NON_NULL) Persisted persisted
) {
    public CrossTenantAuthorizationArchiveRecord(long authorizationId, String sourceTenantCode, String targetTenantCode,
            String tenantRole, Set<CrossTenantPermission> permissions, LocalDate validFrom, LocalDate validUntil,
            CrossTenantAuthorizationStatus status, String description) {
        this(authorizationId, sourceTenantCode, targetTenantCode, tenantRole,
            new ObjectMapper().valueToTree(permissions), validFrom, validUntil, status, description, null);
    }

    public record Persisted(long sourceTenantId, long targetTenantId, String permissionSemanticsVersion, Long revision,
            String createdAt, String updatedAt,
            @JsonInclude(JsonInclude.Include.NON_NULL) JsonNode adoptedPermissions,
            @JsonInclude(JsonInclude.Include.NON_NULL) JsonNode legacySource) { }
}
