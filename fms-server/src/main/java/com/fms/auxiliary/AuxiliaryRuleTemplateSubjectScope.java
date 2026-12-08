package com.fms.auxiliary;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.audit.AuditEvent;
import com.fms.subject.AccountingSubjectMapper;
import com.fms.subject.AccountingSubjectMapper.AuxiliarySubjectFact;
import com.fms.subject.AccountingSubjectMapper.AuxiliaryTemplateLineage;
import com.fms.subject.AccountingSubjectVersionMapper;
import com.fms.subject.AuxiliaryRuleSubjectScope;
import com.fms.tenant.AuditHistoryArchiveReader;
import com.fms.tenant.TenantLifecycleFenceException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.springframework.stereotype.Component;

/** 在原应用动作下将04已确认的模板来源绑定到目标企业年度的实际末级科目。 */
@Component
class AuxiliaryRuleTemplateSubjectScope {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String INITIALIZATION_PREFIX = "ACCOUNTING_SUBJECTS:";
    private static final int PARENT_QUERY_SIZE = 256;

    private final AccountingSubjectMapper subjects;
    private final AccountingSubjectVersionMapper versions;
    private final AuditHistoryArchiveReader archives;

    AuxiliaryRuleTemplateSubjectScope(AccountingSubjectMapper subjects, AccountingSubjectVersionMapper versions,
        AuditHistoryArchiveReader archives) {
        this.subjects = subjects;
        this.versions = versions;
        this.archives = archives;
    }

    Map<String, List<AuditEvent>> readArchivedCopies(AuxiliaryManagementAccessService.Access access) {
        var result = new HashMap<String, List<AuditEvent>>();
        for (var event : archives.auxiliarySubjectCopies(access)) {
            result.computeIfAbsent(event.targetCode(), ignored -> new ArrayList<>()).add(event);
        }
        return result;
    }

    record Selection(AuxiliaryRuleDefinition.ScopeKind kind, List<String> refs) {
        Selection {
            refs = List.copyOf(refs);
        }
    }

    Optional<Selection> resolve(AuxiliaryManagementAccessService.Access access, int targetYear, String targetVersion,
        List<AuxiliarySubjectFact> targetSubjects, int sourceYear, String sourceVersion, String kind, String sourceRef,
        Map<String, List<AuditEvent>> archivedCopies) {
        if (targetYear < 1 || sourceYear < 1 || targetSubjects == null
            || !hasText(targetVersion) || !hasText(sourceVersion) || !hasText(sourceRef)
            || !("SUBJECT".equals(kind) || "CATEGORY".equals(kind))) return Optional.empty();

        String lifecycle = versions.findAuxiliaryTemplateTargetLifecycle(access, targetVersion);
        if (!"DRAFT".equals(lifecycle) && !"ACTIVE".equals(lifecycle)) return Optional.empty();

        var target = new Version(targetYear, targetVersion);
        var source = new Version(sourceYear, sourceVersion);
        var proof = new CopyEvidence(access, source, archivedCopies);
        var lineage = subjects.findAuxiliaryTemplateLineage(access, targetYear, targetVersion);
        if (lineage == null) return Optional.empty();

        if ("CATEGORY".equals(kind)) {
            var members = AuxiliaryRuleSubjectScope.resolve(targetYear, targetVersion, targetSubjects, kind, List.of(sourceRef));
            if (members.isEmpty() || members.get().isEmpty()) return Optional.empty();
            var origin = proof.directOrigin(target);
            var revision = origin.map(Origin::revision).or(() -> inheritedCategoryRevision(access, proof, lineage, source));
            return revision.map(value -> new Selection(AuxiliaryRuleDefinition.ScopeKind.CATEGORY, List.of(sourceRef)));
        }

        var matches = lineage.stream().filter(Objects::nonNull)
            .filter(row -> sourceRef.equals(row.sourceTemplateCode()) && sourceVersion.equals(row.sourceTemplateVersion()))
            .toList();
        if (matches.size() != 1) return Optional.empty();
        var match = matches.getFirst();
        var claim = proveRow(proof, match, loadParents(access, matches));
        if (claim.isEmpty() || !checkCopyMembership(proof, List.of(claim.get()))
            || targetSubjects.stream().noneMatch(fact -> fact != null && targetYear == fact.year()
                && targetVersion.equals(fact.versionCode()) && match.subjectCode().equals(fact.subjectCode())
                && match.stableSubjectId().equals(fact.stableSubjectId()))) return Optional.empty();
        var stableRef = List.of(match.stableSubjectId().toString());
        return AuxiliaryRuleSubjectScope.resolve(targetYear, targetVersion, targetSubjects, kind, stableRef)
            .filter(result -> result.size() == 1)
            .map(ignored -> new Selection(AuxiliaryRuleDefinition.ScopeKind.SUBJECT, stableRef));
    }

    private Optional<String> inheritedCategoryRevision(AuxiliaryManagementAccessService.Access access, CopyEvidence proof,
        List<AuxiliaryTemplateLineage> lineage, Version source) {
        if (lineage.isEmpty() || lineage.stream().anyMatch(row -> row == null || !source.code().equals(row.sourceTemplateVersion()))) {
            return Optional.empty();
        }
        var parents = loadParents(access, lineage);
        var claims = new ArrayList<RowOrigin>();
        String revision = null;
        for (var row : lineage) {
            var proven = proveRow(proof, row, parents);
            if (proven.isEmpty() || revision != null && !revision.equals(proven.get().origin().revision())) {
                return Optional.empty();
            }
            claims.add(proven.get());
            revision = proven.get().origin().revision();
        }
        return checkCopyMembership(proof, claims) ? Optional.ofNullable(revision) : Optional.empty();
    }

    private Map<Long, AuxiliaryTemplateLineage> loadParents(AuxiliaryManagementAccessService.Access access,
        List<AuxiliaryTemplateLineage> children) {
        var parents = new HashMap<Long, AuxiliaryTemplateLineage>();
        var visited = new HashSet<Long>();
        var pending = new ArrayList<>(children);
        while (!pending.isEmpty()) {
            var ids = pending.stream().filter(Objects::nonNull).map(AuxiliaryTemplateLineage::inheritedFromSubjectId)
                .filter(AuxiliaryRuleTemplateSubjectScope::positive).filter(visited::add).toList();
            pending.clear();
            for (int offset = 0; offset < ids.size(); offset += PARENT_QUERY_SIZE) {
                var batch = ids.subList(offset, Math.min(offset + PARENT_QUERY_SIZE, ids.size()));
                for (var parent : subjects.findAuxiliaryTemplateParents(access, batch)) {
                    if (parent == null || !batch.contains(parent.subjectId()) || parents.putIfAbsent(parent.subjectId(), parent) != null) {
                        return Map.of();
                    }
                    pending.add(parent);
                }
            }
        }
        return parents;
    }

    private Optional<RowOrigin> proveRow(CopyEvidence proof, AuxiliaryTemplateLineage start,
        Map<Long, AuxiliaryTemplateLineage> parents) {
        var row = start;
        var seen = new HashSet<Long>();
        while (validRow(row) && seen.add(row.subjectId())) {
            if (row.inheritedFromSubjectId() == null && row.inheritedFromRevision() == null) {
                var original = row;
                return proof.directOrigin(new Version(row.year(), row.versionCode()))
                    .map(origin -> new RowOrigin(origin, original));
            }
            if (!positive(row.inheritedFromSubjectId()) || !positive(row.inheritedFromRevision())) break;
            var parent = parents.get(row.inheritedFromSubjectId());
            if (!validRow(parent) || parent.year() > row.year() || parent.contentRevision() < row.inheritedFromRevision()
                || !parent.stableSubjectId().equals(row.stableSubjectId())
                || !parent.sourceTemplateCode().equals(row.sourceTemplateCode())
                || !parent.sourceTemplateVersion().equals(row.sourceTemplateVersion())) break;
            row = parent;
        }
        return Optional.empty();
    }

    private boolean checkCopyMembership(CopyEvidence proof, List<RowOrigin> claims) {
        var byEvent = new HashMap<Origin, List<AuxiliaryTemplateLineage>>();
        for (var claim : claims) {
            if (claim.origin().archived() != null) {
                if (!archivedMember(claim.origin().archived(), claim.row())) return false;
            } else if (claim.origin().eventId() != null) {
                byEvent.computeIfAbsent(claim.origin(), ignored -> new ArrayList<>()).add(claim.row());
            }
        }
        for (var entry : byEvent.entrySet()) {
            var originals = entry.getValue();
            for (int offset = 0; offset < originals.size(); offset += PARENT_QUERY_SIZE) {
                var required = JSON.createArrayNode();
                var batch = originals.subList(offset, Math.min(offset + PARENT_QUERY_SIZE, originals.size()));
                for (var original : batch) {
                    required.addObject().put("subjectId", original.subjectId().toString())
                        .put("stableSubjectId", original.stableSubjectId().toString())
                        .put("sourceTemplateCode", original.sourceTemplateCode())
                        .put("sourceTemplateVersion", original.sourceTemplateVersion());
                }
                var origin = entry.getKey();
                var original = batch.getFirst();
                boolean matched = origin.initializationEvent()
                    ? versions.matchesAuxiliaryTemplateInitialSubjects(proof.access, origin.eventId(), original.year(),
                        original.versionCode(), required.toString())
                    : versions.matchesAuxiliaryTemplateCopySubjects(proof.access, origin.eventId(), original.versionCode(), required.toString());
                if (!matched) return false;
            }
        }
        return true;
    }

    private static boolean archivedMember(JsonNode facts, AuxiliaryTemplateLineage row) {
        var members = facts.path("subjects");
        if (!members.isArray()) return false;
        String id = row.subjectId().toString();
        JsonNode original = null;
        for (var member : members) {
            if (!id.equals(member.path("subjectId").textValue())) continue;
            if (original != null) return false;
            original = member;
        }
        return original != null
            && row.stableSubjectId().toString().equals(original.path("stableSubjectId").textValue())
            && row.sourceTemplateCode().equals(original.path("sourceTemplateCode").textValue())
            && row.sourceTemplateVersion().equals(original.path("sourceTemplateVersion").textValue());
    }

    private static boolean validRow(AuxiliaryTemplateLineage row) {
        return row != null && row.year() > 0 && positive(row.subjectId()) && positive(row.stableSubjectId())
            && hasText(row.versionCode()) && hasText(row.subjectCode()) && hasText(row.sourceTemplateCode())
            && hasText(row.sourceTemplateVersion()) && positive(row.contentRevision()) && positive(row.generatedByUserId());
    }

    private static boolean positive(Long value) { return value != null && value > 0; }
    private static boolean hasText(String value) { return value != null && !value.isBlank(); }

    private record Version(int year, String code) { }
    private record Origin(String revision, Long eventId, boolean initializationEvent, JsonNode archived) { }
    private record RowOrigin(Origin origin, AuxiliaryTemplateLineage row) { }

    private final class CopyEvidence {
        private final AuxiliaryManagementAccessService.Access access;
        private final Version source;
        private final JsonNode initialization;
        private final Map<String, List<AuditEvent>> archivedCopies;
        private final Map<Version, Optional<Origin>> origins = new HashMap<>();

        private CopyEvidence(AuxiliaryManagementAccessService.Access access, Version source,
            Map<String, List<AuditEvent>> archivedCopies) {
            this.access = access;
            this.source = source;
            this.archivedCopies = archivedCopies;
            initialization = object(versions.findAuxiliaryTemplateInitialization(access));
        }

        private Optional<Origin> directOrigin(Version target) {
            return origins.computeIfAbsent(target, this::readOrigin);
        }

        private Optional<Origin> readOrigin(Version target) {
            var copies = versions.findAuxiliaryTemplateVersionCopy(access, target.year(), target.code());
            var initial = versions.findAuxiliaryTemplateInitialCopy(access, target.year(), target.code());
            var archived = archivedCopyFor(target);
            boolean created = target.code().equals(initialization.path("tenant_version_code").textValue());
            if (created) {
                String stored = initialization.path("source_version").textValue();
                if (!copies.isEmpty() || !initial.isEmpty() || archived != null
                    || !year(initialization.path("year"), target.year()) || source.year() != target.year()
                    || !source.code().equals(initialization.path("preset_version_code").textValue())
                    || stored == null || !stored.startsWith(INITIALIZATION_PREFIX)) return Optional.empty();
                return origin(stored.substring(INITIALIZATION_PREFIX.length()), null, false, null);
            }
            if (archived != null) {
                if (!initial.isEmpty() || copies.size() > 1
                    || !copies.isEmpty() && copies.getFirst().eventId() != archived.eventId()) return Optional.empty();
                var snapshot = object(archived.afterSnapshot());
                return fromCopy(snapshot, archived.eventId(), false, snapshot);
            }
            if (copies.size() + initial.size() != 1) return Optional.empty();
            boolean fromInitialization = !initial.isEmpty();
            var copy = fromInitialization ? initial.getFirst() : copies.getFirst();
            if (copy.eventId() <= 0) return Optional.empty();
            return fromCopy(object(copy.facts()), copy.eventId(), fromInitialization, null);
        }

        private AuditEvent archivedCopyFor(Version target) {
            AuditEvent matched = null;
            for (var archived : archivedCopies.getOrDefault(target.code(), List.of())) {
                var facts = object(archived.afterSnapshot());
                if (!target.code().equals(facts.path("versionCode").textValue()) || !facts.path("year").isIntegralNumber()
                    || !facts.path("year").canConvertToInt() || facts.path("year").intValue() <= 0) {
                    throw new TenantLifecycleFenceException("归档科目复制的目标版本无法核实");
                }
                if (!year(facts.path("year"), target.year())) continue;
                if (matched != null) throw new TenantLifecycleFenceException("归档科目复制的来源不唯一");
                matched = archived;
            }
            return matched;
        }

        private Optional<Origin> fromCopy(JsonNode facts, long eventId, boolean fromInitialization, JsonNode archived) {
            if (!year(facts.path("sourceYear"), source.year())
                || !source.code().equals(facts.path("sourceVersionCode").textValue())) return Optional.empty();
            return origin(facts.path("sourceRevision").textValue(), eventId, fromInitialization, archived);
        }
    }

    private static boolean year(JsonNode node, int expected) {
        return node.isIntegralNumber() && node.canConvertToInt() && node.intValue() == expected;
    }

    private static Optional<Origin> origin(String revision, Long eventId, boolean initializationEvent, JsonNode archived) {
        return revision != null && revision.matches("[0-9a-f]{64}")
            ? Optional.of(new Origin(revision, eventId, initializationEvent, archived)) : Optional.empty();
    }

    private static JsonNode object(String value) {
        try {
            JsonNode node = value == null ? null : JSON.readTree(value);
            return node != null && node.isObject() ? node : JSON.createObjectNode();
        } catch (JsonProcessingException malformed) {
            return JSON.createObjectNode();
        }
    }
}
