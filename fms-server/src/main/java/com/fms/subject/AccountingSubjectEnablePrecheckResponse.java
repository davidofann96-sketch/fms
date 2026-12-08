package com.fms.subject;

import java.util.List;

public record AccountingSubjectEnablePrecheckResponse(int year, String sourceVersionCode, String sourceRevision,
    String targetVersionCode, String targetRevision, Completeness completeness, boolean canEnable,
    List<Provider> providers, List<Blocker> blockers) {

    public enum Completeness { COMPLETE, UNKNOWN }

    public record Provider(String module, Completeness completeness) { }

    public record Blocker(String module, String reason, String message) { }
}
