package com.fms.tenant;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.auxiliary.AuxiliaryRuleDefinition;
import com.fms.auxiliary.AuxiliaryRuleUpgradeProjection;
import com.fms.auxiliary.AuxiliaryValueNameKey;
import com.fms.subject.AccountingSubjectMapper.AuxiliarySubjectFact;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.charset.CodingErrorAction;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** 1.1.33 的派生投影。计划只保存计数和摘要。 */
final class TenantAuxiliaryRuleProjection {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String ALGORITHM = AuxiliaryValueNameKey.ALGORITHM_VERSION;

    record Witness(String algorithm, long rowCount, long emptyNameKeys, long nameCollisionKeys,
                   long singleSubjectCandidates, long eligibleDefinitions, long unresolvedDefinitions, String factsSha256) {}

    record Prepared(Witness witness, long pendingNames, long pendingDefinitions) {}
    private record Inspection(Prepared state, Map<Long, AuxiliaryRuleDefinition> eligible) {}
    private record NameRow(long id, byte[] name) {}
    private record SubjectEvidence(Map<String, Set<Integer>> years, Map<String, List<AuxiliarySubjectFact>> subjects) {}
    private record LegacyDefinition(long id, String version, List<String> businesses, AuxiliaryRuleDefinition definition) {}
    private record VersionBusiness(String version, String business) {}
    private record Coverage(VersionBusiness context, String subject, String dimension) {}

    private TenantAuxiliaryRuleProjection() {}

    static Witness inspect(Connection connection, String prefix, long expectedRows) {
        return inspect(connection, prefix, expectedRows, false).state().witness();
    }

    static Prepared inspectPrepared(Connection connection, String prefix, long expectedRows) {
        return inspect(connection, prefix, expectedRows, true).state();
    }

    private static Inspection inspect(Connection connection, String prefix, long expectedRows, boolean prepared) {
        try {
            if (prefix == null || !prefix.matches("[a-z0-9]{1,32}_") || expectedRows < 0) throw unavailable();
            var evidence = expectedRows == 0 ? null : subjectEvidence(connection, prefix);
            var availableDimensions = evidence == null ? Set.<String>of() : availableDimensions(connection, prefix);
            var digest = MessageDigest.getInstance("SHA-256");
            field(digest, "auxiliary-rule-preparation-projection-v3".getBytes(StandardCharsets.US_ASCII));
            field(digest, prefix.getBytes(StandardCharsets.US_ASCII));
            field(digest, ALGORITHM.getBytes(StandardCharsets.US_ASCII));
            field(digest, TenantAuxiliaryNameUpgradeRows.nextId(connection, prefix + "auxiliary_rule"));
            var nameKeys = new HashMap<ByteBuffer, Boolean>();
            long rows = 0;
            long emptyKeys = 0;
            long collisions = 0;
            long candidates = 0;
            long pendingNames = 0;
            long previousId = 0;
            var definitions = new ArrayList<LegacyDefinition>();
            var storedDefinitions = new HashMap<Long, AuxiliaryRuleDefinition>();
            var unknownVersions = new HashSet<String>();
            var unknownBusiness = new HashSet<VersionBusiness>();
            try (var statement = connection.prepareStatement("""
                SELECT rule_id, CAST(rule_name AS BINARY), version_code, subject_scope, dim_types_json, required_code,
                       allow_multi, applicable_businesses_json, status%s
                FROM `%sauxiliary_rule` ORDER BY rule_id
                """.formatted(prepared ? ",rule_name_n1_key,rule_name_n1_version,rule_definition_json" : "", prefix))) {
                statement.setFetchSize(Integer.MIN_VALUE);
                try (var result = statement.executeQuery()) {
                    while (result.next()) {
                        long id = result.getLong(1);
                        if (id <= previousId) throw unavailable();
                        previousId = id;
                        byte[] name = result.getBytes(2);
                        byte[] key = nameKey(name);
                        if (prepared) {
                            byte[] storedKey = result.getBytes(10);
                            String storedVersion = result.getString(11);
                            if (storedKey == null && storedVersion == null) pendingNames = Math.incrementExact(pendingNames);
                            else if (!Arrays.equals(key, storedKey) || !ALGORITHM.equals(storedVersion)) throw unavailable();
                            String saved = result.getString(12);
                            if (saved != null) {
                                if (storedKey == null) throw unavailable();
                                storedDefinitions.put(id, AuxiliaryRuleDefinition.read(saved));
                            }
                        }
                        if (key.length == 0) emptyKeys = Math.incrementExact(emptyKeys);
                        var keyBuffer = ByteBuffer.wrap(key);
                        if (Boolean.FALSE.equals(nameKeys.putIfAbsent(keyBuffer, false))) {
                            nameKeys.put(keyBuffer, true);
                            collisions = Math.incrementExact(collisions);
                        }
                        String version = result.getString(3);
                        String businessJson = result.getString(8);
                        var businesses = AuxiliaryRuleUpgradeProjection.businessCodes(businessJson);
                        Optional<AuxiliaryRuleDefinition> candidate = evidence == null || version == null ? Optional.empty()
                            : AuxiliaryRuleUpgradeProjection.singleSubjectCandidate(version, result.getString(4),
                                result.getString(5), result.getString(6), result.getObject(7, Integer.class), businessJson,
                                result.getString(9), evidence.years().getOrDefault(version, Set.of()),
                                evidence.subjects().getOrDefault(version, List.of()));
                        field(digest, ByteBuffer.allocate(Long.BYTES).putLong(id).array());
                        field(digest, name);
                        field(digest, key);
                        field(digest, candidate.isPresent() ? JSON.writeValueAsBytes(candidate.get()) : null);
                        if (candidate.isPresent()) candidates = Math.incrementExact(candidates);
                        if (candidate.isPresent() && candidate.get().dimensions().stream()
                            .allMatch(dimension -> availableDimensions.contains(dimension.dimTypeId()))) {
                            definitions.add(new LegacyDefinition(id, version, businesses, candidate.get()));
                        } else if (businesses.isEmpty()) {
                            unknownVersions.add(version);
                        } else {
                            for (String business : businesses) unknownBusiness.add(new VersionBusiness(version, business));
                        }
                        rows = Math.incrementExact(rows);
                    }
                }
                if (statement.getWarnings() != null) throw unavailable();
            }
            if (rows != expectedRows) throw unavailable();
            var eligible = checkLegacyCoverage(definitions, unknownVersions, unknownBusiness, digest);
            for (var saved : storedDefinitions.entrySet()) {
                if (!saved.getValue().equals(eligible.get(saved.getKey()))) throw unavailable();
            }
            long eligibleCount = eligible.size();
            var witness = new Witness(ALGORITHM, rows, emptyKeys, collisions, candidates, eligibleCount, rows - eligibleCount,
                HexFormat.of().withUpperCase().formatHex(digest.digest()));
            return new Inspection(new Prepared(witness, pendingNames, eligibleCount - storedDefinitions.size()), eligible);
        } catch (Exception failure) {
            // 不把驱动异常中的原名称或规则事实写入计划或日志。
            throw unavailable();
        }
    }

    private static Map<Long, AuxiliaryRuleDefinition> checkLegacyCoverage(List<LegacyDefinition> definitions, Set<String> unknownVersions,
                                            Set<VersionBusiness> unknownBusiness, MessageDigest digest) {
        var first = new HashMap<Coverage, Long>();
        var ambiguous = new HashSet<Long>();
        for (var rule : definitions) {
            if (unknownVersions.contains(rule.version())) ambiguous.add(rule.id());
            for (String business : rule.businesses()) {
                var context = new VersionBusiness(rule.version(), business);
                if (unknownBusiness.contains(context)) ambiguous.add(rule.id());
                for (var dimension : rule.definition().dimensions()) {
                    var coverage = new Coverage(context, rule.definition().scopeRefs().getFirst(), dimension.dimTypeId());
                    Long earlier = first.putIfAbsent(coverage, rule.id());
                    if (earlier != null) {
                        ambiguous.add(earlier);
                        ambiguous.add(rule.id());
                    }
                }
            }
        }
        var eligible = new LinkedHashMap<Long, AuxiliaryRuleDefinition>();
        for (var rule : definitions) {
            boolean certain = !ambiguous.contains(rule.id());
            field(digest, ByteBuffer.allocate(Long.BYTES + 1).putLong(rule.id()).put((byte) (certain ? 1 : 0)).array());
            if (certain) eligible.put(rule.id(), rule.definition());
        }
        return eligible;
    }

    private static Set<String> availableDimensions(Connection connection, String prefix) throws SQLException {
        var enabled = new HashSet<String>();
        try (var statement = connection.createStatement();
             var rows = statement.executeQuery("SELECT dim_code,enabled FROM `" + prefix + "auxiliary_type`")) {
            while (rows.next()) {
                String code = rows.getString(1);
                if (code != null && Integer.valueOf(1).equals(rows.getObject(2, Integer.class)) && !enabled.add(code)) {
                    throw unavailable();
                }
            }
            if (rows.getWarnings() != null || statement.getWarnings() != null) throw unavailable();
        } catch (SQLException missing) {
            if (missingLegacyShape(missing)) return Set.of();
            throw missing;
        }
        return enabled;
    }

    static void projectNames(Connection connection, String prefix, Witness expected) {
        try {
            if (connection.getAutoCommit() || connection.isReadOnly()) throw unavailable();
            var before = inspectPrepared(connection, prefix, expected.rowCount());
            if (!expected.equals(before.witness()) || before.pendingNames() != expected.rowCount()
                || before.pendingDefinitions() != expected.eligibleDefinitions()) throw unavailable();
            String table = "`" + prefix + "auxiliary_rule`";
            try (var read = connection.prepareStatement("SELECT rule_id,CAST(rule_name AS BINARY) FROM " + table
                    + " WHERE rule_id>? ORDER BY rule_id LIMIT 128");
                 var update = connection.prepareStatement(nameProjectionSql(prefix))) {
                long lastId = 0;
                while (true) {
                    var batch = new ArrayList<NameRow>(128);
                    read.setLong(1, lastId);
                    try (var rows = read.executeQuery()) {
                        while (rows.next()) {
                            long id = rows.getLong(1);
                            if (id <= lastId) throw unavailable();
                            lastId = id;
                            batch.add(new NameRow(id, rows.getBytes(2)));
                        }
                    }
                    if (read.getWarnings() != null) throw unavailable();
                    if (batch.isEmpty()) break;
                    for (var row : batch) {
                        update.setBytes(1, nameKey(row.name()));
                        update.setString(2, ALGORITHM);
                        update.setLong(3, row.id());
                        update.setBytes(4, row.name());
                        if (update.executeUpdate() != 1 || update.getWarnings() != null) throw unavailable();
                    }
                }
            }
            var after = inspectPrepared(connection, prefix, expected.rowCount());
            if (!expected.equals(after.witness()) || after.pendingNames() != 0
                || after.pendingDefinitions() != expected.eligibleDefinitions()) throw unavailable();
        } catch (Exception failure) {
            throw unavailable();
        }
    }

    static void projectDefinitions(Connection connection, String prefix, Witness expected) {
        try {
            if (connection.getAutoCommit() || connection.isReadOnly()) throw unavailable();
            var before = inspect(connection, prefix, expected.rowCount(), true);
            if (!expected.equals(before.state().witness()) || before.state().pendingNames() != 0
                || before.state().pendingDefinitions() != expected.eligibleDefinitions()) throw unavailable();
            try (var update = connection.prepareStatement(definitionProjectionSql(prefix))) {
                for (var entry : before.eligible().entrySet()) {
                    update.setString(1, JSON.writeValueAsString(entry.getValue()));
                    update.setLong(2, entry.getKey());
                    update.setString(3, ALGORITHM);
                    if (update.executeUpdate() != 1 || update.getWarnings() != null) throw unavailable();
                }
            }
            var after = inspectPrepared(connection, prefix, expected.rowCount());
            if (!expected.equals(after.witness()) || after.pendingNames() != 0 || after.pendingDefinitions() != 0) throw unavailable();
        } catch (Exception failure) {
            throw unavailable();
        }
    }

    static String definitionProjectionSql(String prefix) {
        if (prefix == null || !prefix.matches("[a-z0-9]{1,32}_")) throw unavailable();
        return "UPDATE `" + prefix + "auxiliary_rule` SET rule_definition_json=?,update_time=update_time"
            + " WHERE rule_id=? AND rule_name_n1_key IS NOT NULL AND BINARY rule_name_n1_version=?"
            + " AND rule_definition_json IS NULL";
    }

    static String nameProjectionSql(String prefix) {
        if (prefix == null || !prefix.matches("[a-z0-9]{1,32}_")) throw unavailable();
        return "UPDATE `" + prefix + "auxiliary_rule`"
            + " SET rule_name_n1_key=?,rule_name_n1_version=?,update_time=update_time"
            + " WHERE rule_id=? AND BINARY rule_name=? AND rule_name_n1_key IS NULL"
            + " AND rule_name_n1_version IS NULL AND rule_definition_json IS NULL";
    }

    private static byte[] nameKey(byte[] name) throws java.nio.charset.CharacterCodingException {
        return AuxiliaryValueNameKey.forStoredName(StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(name)).toString());
    }

    private static SubjectEvidence subjectEvidence(Connection connection, String prefix) throws SQLException {
        var years = new HashMap<String, Set<Integer>>();
        var subjects = new HashMap<String, List<AuxiliarySubjectFact>>();
        var ambiguousVersions = new HashSet<String>();
        try (var statement = connection.createStatement()) {
            try (var result = statement.executeQuery("""
                SELECT y.version_code, y.year, y.status, y.active_year, v.lifecycle_status, v.code_retired
                FROM `%1$saccounting_subject_year_version` y
                LEFT JOIN `%1$saccounting_subject_version` v ON y.version_code=v.version_code
                    AND BINARY y.version_code=BINARY v.version_code
                WHERE EXISTS (SELECT 1 FROM `%1$sauxiliary_rule` r WHERE r.version_code=y.version_code
                    AND BINARY r.version_code=BINARY y.version_code)
                """.formatted(prefix))) {
                while (result.next()) {
                    String version = result.getString(1);
                    int year = result.getInt(2);
                    String status = result.getString(3);
                    Integer active = result.getObject(4, Integer.class);
                    String lifecycle = result.getString(5);
                    if (version == null || version.isBlank() || year < 1 || year > 9999 || lifecycle == null
                        || !Set.of("DRAFT", "ACTIVE", "ARCHIVED").contains(lifecycle)
                        || !Integer.valueOf(0).equals(result.getObject(6, Integer.class))
                        || !("启用".equals(status) && Integer.valueOf(year).equals(active) || "停用".equals(status) && active == null)
                        || !years.computeIfAbsent(version, ignored -> new HashSet<>()).add(year)) ambiguousVersions.add(version);
                }
            }
            if (statement.getWarnings() != null) throw unavailable();
            try (var result = statement.executeQuery("""
                SELECT s.year, s.version_code, s.subject_code, s.subject_name, s.category, s.stable_subject_id, s.parent_code,
                       s.level, s.enabled, s.leaf, s.subject_id
                FROM `%1$saccounting_subject` s
                WHERE EXISTS (SELECT 1 FROM `%1$sauxiliary_rule` r WHERE r.version_code=s.version_code
                    AND BINARY r.version_code=BINARY s.version_code)
                """.formatted(prefix))) {
                while (result.next()) {
                    int year = result.getInt(1);
                    String version = result.getString(2);
                    if (!years.getOrDefault(version, Set.of()).contains(year)) {
                        ambiguousVersions.add(version);
                        continue;
                    }
                    Long rowId = result.getObject(11, Long.class);
                    Long stableId = rowId != null && rowId > 0 ? result.getObject(6, Long.class) : null;
                    subjects.computeIfAbsent(version, ignored -> new ArrayList<>()).add(new AuxiliarySubjectFact(year, version,
                        result.getString(3), result.getString(4), result.getString(5), stableId, result.getString(7),
                        result.getObject(8, Integer.class), result.getObject(9, Integer.class), result.getObject(10, Integer.class)));
                }
            }
            if (statement.getWarnings() != null) throw unavailable();
        } catch (SQLException unprovedShape) {
            if (missingLegacyShape(unprovedShape)) return null;
            throw unprovedShape;
        }
        ambiguousVersions.forEach(years::remove);
        return new SubjectEvidence(years, subjects);
    }

    private static boolean missingLegacyShape(SQLException failure) {
        return failure.getErrorCode() == 1146 && "42S02".equals(failure.getSQLState())
            || failure.getErrorCode() == 1054 && "42S22".equals(failure.getSQLState());
    }

    private static void field(MessageDigest digest, byte[] bytes) {
        digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(bytes == null ? -1 : bytes.length).array());
        if (bytes != null) digest.update(bytes);
    }

    private static IllegalStateException unavailable() {
        return new IllegalStateException("辅助规则名称和范围投影无法核实");
    }
}
