package com.fms.crossauth;

import java.util.List;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;

/** 某企业作为授权方或被授权方时的完整跨企业关系快照。 */
public record CrossTenantArchiveSnapshot(
    List<CrossTenantAuthorizationArchiveRecord> authorizations,
    List<CrossTenantAssignmentArchiveRecord> assignments,
    List<CrossTenantMembershipArchiveRecord> memberships,
    @JsonInclude(JsonInclude.Include.NON_EMPTY) List<AssignmentRevision> assignmentRevisions
) {
    public CrossTenantArchiveSnapshot(
        List<CrossTenantAuthorizationArchiveRecord> authorizations,
        List<CrossTenantAssignmentArchiveRecord> assignments
    ) {
        this(authorizations, assignments, List.of(), List.of());
    }

    public CrossTenantArchiveSnapshot(List<CrossTenantAuthorizationArchiveRecord> authorizations,
            List<CrossTenantAssignmentArchiveRecord> assignments, List<CrossTenantMembershipArchiveRecord> memberships) {
        this(authorizations, assignments, memberships, List.of());
    }

    public CrossTenantArchiveSnapshot {
        authorizations = List.copyOf(authorizations == null ? List.of() : authorizations);
        assignments = List.copyOf(assignments == null ? List.of() : assignments);
        memberships = List.copyOf(memberships == null ? List.of() : memberships);
        assignmentRevisions = List.copyOf(assignmentRevisions == null ? List.of() : assignmentRevisions);
    }

    public int recordCount() {
        return authorizations.size() + assignments.size() + memberships.size() + assignmentRevisions.size();
    }

    public record AssignmentRevision(long authorizationId, long userId, long revision, String state,
            JsonNode assignedPermissions, String permissionSemanticsVersion, String changeKind, String initiatorKind,
            String executorKind, Long initiatorId, Long executorId, String occurredAt, String auditEventRef) { }
}
