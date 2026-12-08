package com.fms.crossauth;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Set;

/** 归档中的用户分配元数据；用户归属取授权目标企业，不复制用户业务资料。 */
public record CrossTenantAssignmentArchiveRecord(
    long authorizationId,
    long userId,
    String sourceTenantCode,
    String targetTenantCode,
    String tenantRole,
    JsonNode permissions,
    @JsonInclude(JsonInclude.Include.NON_NULL) Persisted persisted
) {
    public CrossTenantAssignmentArchiveRecord(long authorizationId, long userId, String sourceTenantCode,
            String targetTenantCode, String tenantRole, Set<CrossTenantPermission> permissions) {
        this(authorizationId, userId, sourceTenantCode, targetTenantCode, tenantRole,
            new ObjectMapper().valueToTree(permissions), null);
    }

    public record Persisted(String state, Long revision, JsonNode assignedPermissions, String permissionSemanticsVersion,
            @JsonInclude(JsonInclude.Include.NON_NULL) JsonNode legacySource) { }
}
