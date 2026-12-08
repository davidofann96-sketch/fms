package com.fms.auxiliary;

import java.time.Instant;
import java.util.List;

public record AuxiliaryRuleResponse(
    long id,
    String tenantCode,
    String versionCode,
    String ruleName,
    String subjectScope,
    List<String> dimTypes,
    String required,
    Boolean allowMulti,
    List<String> applicableBusinesses,
    String status,
    String sourceType,
    String sourceTemplateCode,
    Instant updatedAt,
    AuxiliaryRuleDefinition ruleDefinition,
    Boolean scopeKnown,
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    String expectedState,
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    List<ScopeMember> scopeMembers,
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    String sourceRuleRevision
) {
    public record ScopeMember(String stableSubjectId, String subjectCode, String subjectName) { }

    public AuxiliaryRuleResponse {
        scopeMembers = scopeMembers == null ? null : List.copyOf(scopeMembers);
    }

    @com.fasterxml.jackson.annotation.JsonProperty("ruleId")
    public String ruleId() {
        return Long.toString(id);
    }

    public AuxiliaryRuleResponse(long id, String tenantCode, String versionCode, String ruleName, String subjectScope,
        List<String> dimTypes, String required, Boolean allowMulti, List<String> applicableBusinesses, String status,
        String sourceType, String sourceTemplateCode, Instant updatedAt, AuxiliaryRuleDefinition ruleDefinition,
        Boolean scopeKnown, String expectedState, List<ScopeMember> scopeMembers) {
        this(id, tenantCode, versionCode, ruleName, subjectScope, dimTypes, required, allowMulti, applicableBusinesses,
            status, sourceType, sourceTemplateCode, updatedAt, ruleDefinition, scopeKnown, expectedState, scopeMembers, null);
    }

    public AuxiliaryRuleResponse(long id, String tenantCode, String versionCode, String ruleName, String subjectScope,
        List<String> dimTypes, String required, Boolean allowMulti, List<String> applicableBusinesses, String status,
        String sourceType, String sourceTemplateCode, Instant updatedAt, AuxiliaryRuleDefinition ruleDefinition,
        Boolean scopeKnown) {
        this(id, tenantCode, versionCode, ruleName, subjectScope, dimTypes, required, allowMulti, applicableBusinesses,
            status, sourceType, sourceTemplateCode, updatedAt, ruleDefinition, scopeKnown, null, null);
    }

    public AuxiliaryRuleResponse(long id, String tenantCode, String versionCode, String ruleName, String subjectScope,
        List<String> dimTypes, String required, boolean allowMulti, List<String> applicableBusinesses, String status,
        String sourceType, String sourceTemplateCode, Instant updatedAt) {
        this(id, tenantCode, versionCode, ruleName, subjectScope, dimTypes, required, allowMulti, applicableBusinesses,
            status, sourceType, sourceTemplateCode, updatedAt, null, null);
    }

    AuxiliaryRuleResponse withVerifiedRevision(String state, long changeId) {
        return new AuxiliaryRuleResponse(id, tenantCode, versionCode, ruleName, subjectScope, dimTypes, required, allowMulti,
            applicableBusinesses, status, sourceType, sourceTemplateCode, updatedAt, ruleDefinition, scopeKnown, state,
            scopeMembers, Long.toString(changeId));
    }
}
