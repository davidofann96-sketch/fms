import java.nio.file.Path;
import java.nio.file.Files;
import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.ResultSet;
import java.sql.DriverManager;
import java.sql.SQLFeatureNotSupportedException;
import java.io.PrintWriter;
import java.util.Properties;
import java.util.logging.Logger;
import java.util.List;
import java.util.ArrayList;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonElement;
import com.google.gson.JsonPrimitive;
import com.google.gson.JsonNull;
import com.google.gson.JsonParser;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.math.BigInteger;
import java.util.Set;
import org.flywaydb.core.api.MigrationVersion;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.MigrationState;
import org.flywaydb.core.internal.schemahistory.SchemaHistory;
import org.flywaydb.core.api.output.MigrateResult;
import org.flywaydb.core.FlywayExecutor;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.callback.Callback;
import org.flywaydb.core.api.configuration.FluentConfiguration;

/** 固定公共安装链：产品不提供clean/repair/自动baseline；显式测试准备可正常生成1.0基线。 */
public final class PublicInstallMigration {
    private static final Path ROOT = Path.of("F:/finance-system-1.0").toAbsolutePath().normalize();
    private static final String CONTROL_MAPPER = "fms-server/src/main/java/com/fms/tenant/TenantLifecycleControlMapper.java";
    private static final String CROSS_RELATION_ORIGINAL = "id,source_tenant_id,target_tenant_id,source_tenant_code,target_tenant_code,"
        + "permissions IS NULL,permissions,valid_from_iso,valid_until_iso,description,status,created_at_iso,updated_at_iso,"
        + "DATE_FORMAT(create_time,'%Y-%m-%dT%H:%i:%s.%f'),DATE_FORMAT(update_time,'%Y-%m-%dT%H:%i:%s.%f')";
    private static final String CROSS_ASSIGNMENT_ORIGINAL = "authorization_id,user_id,permissions IS NULL,permissions,"
        + "DATE_FORMAT(create_time,'%Y-%m-%dT%H:%i:%s.%f'),DATE_FORMAT(update_time,'%Y-%m-%dT%H:%i:%s.%f')";

    record InstallPlan(Path path, String fileSha256, String planSha256, JsonObject payload, Path location, JsonArray migrations) {
        void verify() throws IOException {
            if (!fileSha256.equals(hash(Files.readAllBytes(projectPath(ROOT.relativize(path).toString().replace('\\','/')))))
                || !planSha256.equals(hash(payload.toString().getBytes(StandardCharsets.UTF_8)))) throw planRejected();
            JsonObject inputs = payload.getAsJsonObject("InputSha256");
            if (!inputs.has(CONTROL_MAPPER)) throw planRejected();
            for (var entry : inputs.entrySet()) {
                String name = entry.getKey();
                boolean allowed = name.matches("scripts/[A-Za-z0-9_./-]+[.](java|py|ps1|json)")
                    || name.matches("sql/migrations/tenant-directory/V[0-9_]+__[a-z0-9_]+[.]sql") || name.equals("sql/tenant-table-catalog.json")
                    || name.matches("sql/install-packages/[A-Za-z0-9_./-]+[.](json|sql)")
                    || name.matches("[.]m2/repository/[A-Za-z0-9_./-]+[.]jar")
                    || name.matches("tests/tmp/[A-Za-z0-9_./-]+[.](json|sql)")
                    || name.matches("docs-dev/(tmp|test-evidence)/[A-Za-z0-9_./-]+[.]json")
                    || name.equals("finance-design-1.0/技术设计/公共企业控制表版本接管技术方案.md") || name.equals(CONTROL_MAPPER);
                if (!allowed || !entry.getValue().isJsonPrimitive() || !entry.getValue().getAsJsonPrimitive().isString()
                    || !entry.getValue().getAsString().matches("[A-F0-9]{64}")) throw planRejected();
                projectPath(name);
            }
            for (var entry : inputs.entrySet())
                if (!entry.getValue().getAsString().equals(hash(Files.readAllBytes(projectPath(entry.getKey()))))) throw planRejected();
            JsonObject tools = payload.getAsJsonObject("PlanToolchain");
            for (String name : List.of("Java","Javac")) {
                Path executable = Path.of("F:/deve_env/java21/bin/" + name.toLowerCase() + ".exe");
                if (!executable.toAbsolutePath().equals(Path.of(tools.get(name + "Executable").getAsString()).toAbsolutePath())
                    || !executable.toRealPath().equals(executable.toAbsolutePath())
                    || !tools.get(name + "Sha256").getAsString().equals(hash(Files.readAllBytes(executable)))) throw planRejected();
            }
        }
    }

    static InstallPlan readPlan(Path path, String fileSha256, String planSha256) throws IOException {
        try {
            path = path.toAbsolutePath().normalize();
            String relative = ROOT.relativize(path).toString().replace('\\','/');
            if (!relative.matches("(tests/tmp|docs-dev/tmp)/([A-Za-z0-9_/-]+/)?public-install-plan-[a-f0-9]{32}[.]json")
                || !fileSha256.matches("[A-F0-9]{64}") || !planSha256.matches("[A-F0-9]{64}")) throw planRejected();
            JsonObject record = readJson(projectPath(relative));
            JsonObject payload = record.getAsJsonObject("Payload");
            if (!record.keySet().equals(Set.of("Payload","PlanSha256")) || !planSha256.equals(record.get("PlanSha256").getAsString())
                || !payload.get("SchemaVersion").isJsonPrimitive() || !payload.get("SchemaVersion").getAsJsonPrimitive().isNumber()
                || !"2".equals(payload.get("SchemaVersion").getAsString()) || !"PublicInstall".equals(payload.get("Kind").getAsString())
                || !payload.get("OperationAuthorized").isJsonPrimitive() || !payload.get("OperationAuthorized").getAsJsonPrimitive().isBoolean()
                || payload.get("OperationAuthorized").getAsBoolean()
                || !JsonParser.parseString("{\"Host\":\"127.0.0.1\",\"Port\":3306,\"Database\":\"finance_test\",\"Account\":\"root\",\"ServerVersion\":\"8.0.12\"}").equals(payload.get("DatabaseIdentity"))) throw planRejected();
            String locationText = payload.getAsJsonObject("Package").get("Location").getAsString();
            if (!locationText.startsWith("filesystem:")) throw planRejected();
            Path location = Path.of(locationText.substring(11)).toAbsolutePath().normalize();
            String locationRelative = ROOT.relativize(location).toString().replace('\\','/');
            if (!locationRelative.matches("(tests/tmp|sql/install-packages)/[A-Za-z0-9_/-]+/migrations")) throw planRejected();
            projectPath(locationRelative);
            Path manifestPath = projectPath(ROOT.relativize(location.getParent().resolve("manifest.json")).toString().replace('\\','/'));
            JsonObject manifest = readJson(manifestPath);
            JsonObject inputs = payload.getAsJsonObject("InputSha256");
            String manifestSha = payload.getAsJsonObject("Package").get("ManifestSha256").getAsString();
            if (!manifestSha.equals(hash(Files.readAllBytes(manifestPath))) || !locationText.equals(manifest.get("location").getAsString())
                || !"finance_test".equals(manifest.get("database").getAsString()) || !"flyway_schema_history".equals(manifest.get("schemaHistoryTable").getAsString())
                || !supportedPublicChain(manifest.getAsJsonArray("migrations"))
                || !inputs.has("scripts/java/PublicInstallMigration.java") || !inputs.has("scripts/install-test-public.ps1")
                || !inputs.has("scripts/public-install-runtime.json")) throw planRejected();
            for (var entry : manifest.getAsJsonObject("inputs").entrySet())
                if (!entry.getValue().equals(inputs.get(entry.getKey()))) throw planRejected();
            for (JsonElement artifact : manifest.getAsJsonArray("artifacts")) {
                JsonObject item = artifact.getAsJsonObject();
                Path itemPath = projectPath(ROOT.relativize(location.getParent()).toString().replace('\\','/') + "/" + item.get("path").getAsString());
                if (!item.get("sha256").equals(inputs.get(ROOT.relativize(itemPath).toString().replace('\\','/')))) throw planRejected();
            }
            InstallPlan plan = new InstallPlan(path,fileSha256,planSha256,payload,location,manifest.getAsJsonArray("migrations"));
            plan.verify();
            return plan;
        } catch (RuntimeException failure) { throw planRejected(); }
    }

    private static IOException planRejected() { return new IOException("PUBLIC_FLYWAY_PLAN_REJECTED"); }

    private static String hash(byte[] bytes) throws IOException {
        try { return java.util.HexFormat.of().withUpperCase().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (java.security.NoSuchAlgorithmException failure) { throw planRejected(); }
    }

    private static Path projectPath(String name) throws IOException {
        if (name == null || name.contains("\\") || name.contains(":") || name.startsWith("/") || name.contains("//")) throw planRejected();
        for (String part : name.split("/", -1))
            if (part.isEmpty() || part.equals(".") || part.equals("..") || part.endsWith(".") || part.endsWith(" ")
                || part.matches("(?i)[.]env([.].*)?") || part.chars().anyMatch(c -> c < 32)) throw planRejected();
        Path path = ROOT.resolve(name).normalize();
        if (!path.startsWith(ROOT)) throw planRejected();
        for (Path node = path; node != null && node.startsWith(ROOT); node = node.getParent())
            if (!node.equals(node.toRealPath()) || Files.isSymbolicLink(node)) throw planRejected();
        return path;
    }

    private static JsonObject readJson(Path path) throws IOException {
        if (Files.size(path) > 4 * 1024 * 1024) throw planRejected();
        try (JsonReader reader = new JsonReader(Files.newBufferedReader(path, StandardCharsets.UTF_8))) {
            JsonElement value = jsonValue(reader, 0);
            if (reader.peek() != JsonToken.END_DOCUMENT || !value.isJsonObject()) throw planRejected();
            return value.getAsJsonObject();
        }
    }

    private static JsonElement jsonValue(JsonReader reader, int depth) throws IOException {
        if (depth > 100) throw planRejected();
        switch (reader.peek()) {
            case BEGIN_OBJECT: {
                JsonObject object = new JsonObject(); reader.beginObject();
                while (reader.hasNext()) { String name = reader.nextName(); if (object.has(name)) throw planRejected(); object.add(name,jsonValue(reader,depth+1)); }
                reader.endObject(); return object;
            }
            case BEGIN_ARRAY: {
                JsonArray array = new JsonArray(); reader.beginArray();
                while (reader.hasNext()) array.add(jsonValue(reader,depth+1));
                reader.endArray(); return array;
            }
            case STRING: return new JsonPrimitive(reader.nextString());
            case NUMBER: return JsonParser.parseString(reader.nextString());
            case BOOLEAN: return new JsonPrimitive(reader.nextBoolean());
            case NULL: reader.nextNull(); return JsonNull.INSTANCE;
            default: throw planRejected();
        }
    }

    private record LegacyPackages(JsonElement original, boolean sqlNull, JsonArray mapped, String payloadSha) { }
    private record LegacyAssignment(long userId, String rowSha, LegacyPackages packages, String state, String stateSha) { }
    private record LegacyRelation(long id, String rowSha, LegacyPackages packages, List<LegacyAssignment> assignments) { }
    private record LegacyCrossAdoption(String archiveSha, String manifestSha, java.time.ZoneId sourceZone,
                                       List<LegacyRelation> relations) { }

    private record CrossAdoptionFiles(Path manifest, String manifestSha, Path archive, Path receipt, String receiptSha,
                                      String windowId) {
        LegacyCrossAdoption read(InstallPlan plan, long guardId, String uuid) throws IOException {
            var backup = requireBackup(plan, guardId, uuid);
            requireProtectedHandoff(manifest, manifest);
            requireProtectedHandoff(manifest, archive);
            if (manifest.equals(archive) || manifest.equals(receipt) || archive.equals(receipt)
                || Files.size(manifest) > 4 * 1024 * 1024) throw planRejected();
            byte[] manifestBytes = Files.readAllBytes(manifest);
            if (!manifestSha.equals(hash(manifestBytes))) throw planRejected();
            String text = StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(manifestBytes)).toString();
            try (var reader = new JsonReader(new java.io.StringReader(text))) {
                var value = jsonValue(reader, 0);
                if (!value.isJsonObject() || reader.peek() != JsonToken.END_DOCUMENT) throw planRejected();
                var result = readCrossAdoption(value.getAsJsonObject(), manifestSha, Files.readAllBytes(archive));
                if (!backup.equals(requireBackup(plan, guardId, uuid))) throw planRejected();
                return result;
            }
        }

        private JsonObject requireBackup(InstallPlan plan, long guardId, String uuid) throws IOException {
            if (!"receipt.json".equals(receipt.getFileName().toString()) || !windowId.matches("[a-f0-9]{32}")) throw planRejected();
            requireProtectedHandoff(receipt, receipt);
            var backup = readJson(receipt);
            var window = backup.getAsJsonObject("public_window");
            var recovery = backup.getAsJsonObject("recovery");
            if (!receiptSha.equals(hash(Files.readAllBytes(receipt))) || !"finance_test".equals(string(backup, "database"))
                || !new JsonPrimitive(true).equals(backup.get("quiet_window_confirmed"))
                || !new JsonPrimitive(guardId).equals(window.get("connection_id"))
                || !uuid.equals(string(window, "server_uuid")) || !windowId.equals(string(window, "window_id"))
                || !"fms_public_install_finance_test".equals(string(window, "lock_name"))
                || !plan.planSha256().equals(string(window, "plan_sha256"))
                || !plan.planSha256().equals(string(recovery, "plan_sha256"))
                || !plan.fileSha256().equals(string(recovery, "plan_file_sha256"))
                || !plan.path().equals(Path.of(string(recovery, "plan_path")).toAbsolutePath().normalize())
                || !plan.payload().getAsJsonObject("Objects").get("Drop").equals(recovery.get("drop_tables"))) throw planRejected();
            return backup;
        }

        void requireUnchanged(LegacyCrossAdoption adoption, InstallPlan plan, long guardId, String uuid) throws IOException {
            requireBackup(plan, guardId, uuid);
            requireProtectedHandoff(manifest, manifest);
            requireProtectedHandoff(manifest, archive);
            if (!manifestSha.equals(hash(Files.readAllBytes(manifest)))
                || !adoption.archiveSha().equals(hash(Files.readAllBytes(archive)))) throw planRejected();
        }
    }

    private static LegacyCrossAdoption readCrossAdoption(JsonObject manifest, String manifestSha, byte[] archive) throws IOException {
        if (!manifestSha.matches("[A-F0-9]{64}")) throw planRejected();
        requireFields(manifest, "kind", "sourceVersion", "sourceArchiveSha256", "originalTimeZone", "relations");
        if (!"CrossAuthorizationLegacyAdoption".equals(string(manifest, "kind"))
            || !"1.0".equals(string(manifest, "sourceVersion"))) throw planRejected();
        String archiveSha = shaField(manifest, "sourceArchiveSha256");
        if (!archiveSha.equals(hash(archive))) throw planRejected();
        var zone = java.time.ZoneId.of(string(manifest, "originalTimeZone"));
        var relations = new ArrayList<LegacyRelation>();
        var relationIds = new java.util.HashSet<Long>();
        for (var entry : manifest.getAsJsonArray("relations")) {
            var row = entry.getAsJsonObject();
            requireFields(row, "id", "rowSha256", "payload", "mappedPermissions", "assignments");
            long id = legacyId(row, "id");
            if (!relationIds.add(id)) throw planRejected();
            LegacyPackages packages = legacyPackages(row, archive, false, false);
            var assignments = new ArrayList<LegacyAssignment>();
            var userIds = new java.util.HashSet<Long>();
            for (var item : row.getAsJsonArray("assignments")) {
                var assignment = item.getAsJsonObject();
                requireFields(assignment, "userId", "rowSha256", "payload", "mappedPermissions", "state", "statePayload");
                long userId = legacyId(assignment, "userId");
                if (!userIds.add(userId)) throw planRejected();
                String state = string(assignment, "state");
                if (!Set.of("ACTIVE", "REMOVED").contains(state)) throw planRejected();
                var statePayload = assignment.getAsJsonObject("statePayload");
                requireFields(statePayload, "offset", "length", "sha256");
                var stateFact = archiveValue(statePayload, archive).getAsJsonObject();
                if (legacyId(stateFact, "authorizationId") != id || legacyId(stateFact, "userId") != userId
                    || !state.equals(string(stateFact, "state"))) throw planRejected();
                boolean removed = "REMOVED".equals(state);
                LegacyPackages assigned = legacyPackages(assignment, archive, true, removed);
                for (var mappedPackage : assigned.mapped()) {
                    if (!packages.mapped().contains(mappedPackage)) throw planRejected();
                }
                assignments.add(new LegacyAssignment(userId, shaField(assignment, "rowSha256"), assigned, state,
                    shaField(statePayload, "sha256")));
            }
            assignments.sort(java.util.Comparator.comparingLong(LegacyAssignment::userId));
            relations.add(new LegacyRelation(id, shaField(row, "rowSha256"), packages, List.copyOf(assignments)));
        }
        if (relations.isEmpty()) throw planRejected();
        relations.sort(java.util.Comparator.comparingLong(LegacyRelation::id));
        return new LegacyCrossAdoption(archiveSha, manifestSha, zone, List.copyOf(relations));
    }

    private static LegacyPackages legacyPackages(JsonObject row, byte[] archive, boolean assignment, boolean removed) throws IOException {
        var reference = row.getAsJsonObject("payload");
        requireFields(reference, "offset", "length", "sha256", "sqlNull");
        var sqlNullValue = reference.get("sqlNull");
        if (!sqlNullValue.isJsonPrimitive() || !sqlNullValue.getAsJsonPrimitive().isBoolean()) throw planRejected();
        boolean sqlNull = sqlNullValue.getAsBoolean();
        var original = archiveValue(reference, archive);
        var converted = new java.util.TreeSet<String>();
        if (original.isJsonArray() && !sqlNull) {
            for (var value : original.getAsJsonArray()) {
                if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) throw planRejected();
                String mapped = switch (value.getAsString()) {
                    case "REVIEW" -> "VOUCHER_REVIEW";
                    case "QUERY", "AUDIT" -> value.getAsString();
                    default -> throw planRejected();
                };
                if (!converted.add(mapped)) throw planRejected();
            }
        } else if (!assignment || !removed || !original.isJsonNull()) throw planRejected();
        var expected = new JsonArray();
        if (!removed) {
            if (converted.isEmpty()) throw planRejected();
            converted.forEach(expected::add);
        }
        if (!expected.equals(row.get("mappedPermissions"))) throw planRejected();
        return new LegacyPackages(original, sqlNull, expected, shaField(reference, "sha256"));
    }

    private static JsonElement archiveValue(JsonObject reference, byte[] archive) throws IOException {
        int offset = nonnegativeInt(reference, "offset"), length = nonnegativeInt(reference, "length");
        if (length == 0 || offset > archive.length || length > archive.length - offset) throw planRejected();
        byte[] bytes = java.util.Arrays.copyOfRange(archive, offset, offset + length);
        if (!shaField(reference, "sha256").equals(hash(bytes))) throw planRejected();
        String decoded = StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString();
        try (var reader = new JsonReader(new java.io.StringReader(decoded))) {
            JsonElement value = jsonValue(reader, 0);
            if (reader.peek() != JsonToken.END_DOCUMENT) throw planRejected();
            return value;
        }
    }

    private static void requireFields(JsonObject row, String... names) throws IOException {
        if (!row.keySet().equals(Set.of(names))) throw planRejected();
    }

    private static String string(JsonObject row, String field) throws IOException {
        var value = row.get(field);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) throw planRejected();
        return value.getAsString();
    }

    private static String shaField(JsonObject row, String field) throws IOException {
        String value = string(row, field);
        if (!value.matches("[A-F0-9]{64}")) throw planRejected();
        return value;
    }

    private static int nonnegativeInt(JsonObject row, String field) throws IOException {
        var value = row.get(field);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()
            || !value.getAsString().matches("0|[1-9][0-9]{0,9}")) throw planRejected();
        return Integer.parseInt(value.getAsString());
    }

    private static long legacyId(JsonObject row, String field) throws IOException {
        String value = string(row, field);
        if (!value.matches("[1-9][0-9]{0,18}")) throw planRejected();
        return Long.parseLong(value);
    }

    private record LegacyStored(String rowSha, String original, String version, Long revision, String state,
                                String current, String source, boolean currentOnlyFacts) {
        boolean needsAdoption(String expectedRow, LegacyPackages packages, String originalState, String mappedState,
                              JsonObject proof) throws IOException {
            if (!expectedRow.equals(rowSha) || packages.sqlNull() != (original == null)
                || !packages.original().equals(dbJson(original)) || currentOnlyFacts) throw planRejected();
            if (source == null) {
                if (version != null || revision != null || current != null || !java.util.Objects.equals(originalState, state))
                    throw planRejected();
                return true;
            }
            if (!"V11-1".equals(version) || !Long.valueOf(1).equals(revision) || !proof.equals(dbJson(source))
                || !packages.mapped().equals(dbJson(current)) || !mappedState.equals(state)) throw planRejected();
            return false;
        }
    }

    private record LegacyStoredRelation(LegacyStored original, long sourceId, String sourceCode, long targetId,
                                        String targetCode, java.time.LocalDate from, java.time.LocalDate until,
                                        java.time.LocalDateTime created, java.time.LocalDateTime updated) { }
    private record LegacyAdoptionResult(int relations, int assignments) { }

    private static LegacyAdoptionResult adoptCrossAuthorization(Connection connection, LegacyCrossAdoption adoption,
            CrossAdoptionFiles inputs, InstallPlan plan, long guardId, String uuid) throws SQLException, IOException {
        if (!connection.getAutoCommit()) throw planRejected();
        assertGuard(connection, guardId, uuid);
        connection.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
        connection.setAutoCommit(false);
        try {
            var original = preservationFacts(connection);
            int relationUpdates = 0, assignmentUpdates = 0;
            for (var relation : adoption.relations()) {
                var current = lockLegacyRelation(connection, relation.id());
                String state = current.original().state();
                if (!Set.of("ACTIVE", "REVOKED", "EXPIRED").contains(state) || current.from().isAfter(current.until())
                    || current.updated().isBefore(current.created()) || current.sourceId() == current.targetId()
                    || current.sourceCode().equals(current.targetCode())
                    || adoption.sourceZone().getRules().getValidOffsets(current.created()).size() != 1
                    || adoption.sourceZone().getRules().getValidOffsets(current.updated()).size() != 1) throw planRejected();
                boolean active = "ACTIVE".equals(state);
                requireLegacyTenant(connection, current.sourceId(), current.sourceCode(), active);
                requireLegacyTenant(connection, current.targetId(), current.targetCode(), active);
                if (active) requireNoLegacyOverlap(connection, relation.id(), current);
                var proof = legacyProof(adoption, relation.rowSha(), relation.packages());
                if (current.original().needsAdoption(relation.rowSha(), relation.packages(), state, state, proof)) {
                    try (var change = connection.prepareStatement("UPDATE cross_tenant_authorization SET adopted_permissions=?,"
                            + "legacy_source=?,permission_semantics_version='V11-1',revision=1,update_time=update_time "
                            + "WHERE id=? AND legacy_source IS NULL AND revision IS NULL")) {
                        change.setString(1, relation.packages().mapped().toString()); change.setString(2, proof.toString());
                        change.setLong(3, relation.id());
                        if (change.executeUpdate() != 1 || change.getWarnings() != null) throw planRejected();
                    }
                    relationUpdates++;
                }
                if (lockLegacyRelation(connection, relation.id()).original()
                    .needsAdoption(relation.rowSha(), relation.packages(), state, state, proof)) throw planRejected();
                for (var assignment : relation.assignments()) {
                    boolean assigned = "ACTIVE".equals(assignment.state());
                    if (assigned && !active) throw planRejected();
                    requireLegacyAssignee(connection, current.targetId(), assignment.userId(), assigned);
                    var assignmentProof = legacyProof(adoption, assignment.rowSha(), assignment.packages());
                    assignmentProof.addProperty("state", assignment.state());
                    assignmentProof.addProperty("statePayloadSha256", assignment.stateSha());
                    var saved = lockLegacyAssignment(connection, relation.id(), assignment.userId());
                    if (saved.needsAdoption(assignment.rowSha(), assignment.packages(), null, assignment.state(), assignmentProof)) {
                        try (var change = connection.prepareStatement("UPDATE cross_tenant_assignment SET assigned_permissions=?,"
                                + "legacy_source=?,state=?,permission_semantics_version='V11-1',revision=1,update_time=update_time "
                                + "WHERE authorization_id=? AND user_id=? AND legacy_source IS NULL AND revision IS NULL")) {
                            change.setString(1, assignment.packages().mapped().toString());
                            change.setString(2, assignmentProof.toString()); change.setString(3, assignment.state());
                            change.setLong(4, relation.id()); change.setLong(5, assignment.userId());
                            if (change.executeUpdate() != 1 || change.getWarnings() != null) throw planRejected();
                        }
                        assignmentUpdates++;
                    }
                    if (lockLegacyAssignment(connection, relation.id(), assignment.userId()).needsAdoption(assignment.rowSha(),
                            assignment.packages(), null, assignment.state(), assignmentProof)) throw planRejected();
                }
            }
            if (!original.equals(preservationFacts(connection))) throw planRejected();
            plan.verify();
            inputs.requireUnchanged(adoption, plan, guardId, uuid);
            assertGuard(connection, guardId, uuid);
            connection.commit();
            return new LegacyAdoptionResult(relationUpdates, assignmentUpdates);
        } catch (SQLException | IOException | RuntimeException | Error failure) {
            try { connection.rollback(); } catch (SQLException rollback) { failure.addSuppressed(rollback); }
            throw failure;
        }
    }

    private static LegacyStoredRelation lockLegacyRelation(Connection connection, long id) throws SQLException, IOException {
        String sql = "SELECT " + legacyRowHash(CROSS_RELATION_ORIGINAL) + ",permissions,permission_semantics_version,revision,status,"
            + "adopted_permissions,legacy_source,(request_key IS NOT NULL OR request_command IS NOT NULL OR request_command_sha256 IS NOT NULL),"
            + "source_tenant_id,source_tenant_code,target_tenant_id,target_tenant_code,valid_from_iso,valid_until_iso,"
            + "created_at_iso,updated_at_iso FROM cross_tenant_authorization WHERE id=? FOR UPDATE";
        try (var query = connection.prepareStatement(sql)) {
            query.setLong(1, id);
            try (var rows = query.executeQuery()) {
                if (!rows.next()) throw planRejected();
                var relation = new LegacyStoredRelation(legacyStored(rows), requiredLong(rows, 9), rows.getString(10),
                    requiredLong(rows, 11), rows.getString(12), java.time.LocalDate.parse(rows.getString(13)),
                    java.time.LocalDate.parse(rows.getString(14)), java.time.LocalDateTime.parse(rows.getString(15)),
                    java.time.LocalDateTime.parse(rows.getString(16)));
                if (rows.next()) throw planRejected();
                return relation;
            }
        }
    }

    private static LegacyStored lockLegacyAssignment(Connection connection, long id, long user) throws SQLException, IOException {
        String sql = "SELECT " + legacyRowHash(CROSS_ASSIGNMENT_ORIGINAL) + ",permissions,permission_semantics_version,revision,state,"
            + "assigned_permissions,legacy_source,EXISTS(SELECT 1 FROM cross_tenant_assignment_revision h "
            + "WHERE h.authorization_id=a.authorization_id AND h.user_id=a.user_id) "
            + "FROM cross_tenant_assignment a WHERE authorization_id=? AND user_id=? FOR UPDATE";
        try (var query = connection.prepareStatement(sql)) {
            query.setLong(1, id); query.setLong(2, user);
            try (var rows = query.executeQuery()) {
                if (!rows.next()) throw planRejected();
                var assignment = legacyStored(rows);
                if (rows.next()) throw planRejected();
                return assignment;
            }
        }
    }

    private static String legacyRowHash(String columns) {
        return "UPPER(SHA2(CONVERT(JSON_ARRAY(" + columns + ") USING utf8mb4),256))";
    }

    private static LegacyStored legacyStored(ResultSet rows) throws SQLException {
        return new LegacyStored(rows.getString(1), rows.getString(2), rows.getString(3), rows.getObject(4, Long.class),
            rows.getString(5), rows.getString(6), rows.getString(7), requiredLong(rows, 8) != 0);
    }

    private static JsonObject legacyProof(LegacyCrossAdoption adoption, String rowSha, LegacyPackages packages) {
        var source = new JsonObject();
        source.addProperty("sourceVersion", "1.0"); source.addProperty("sourceArchiveSha256", adoption.archiveSha());
        source.addProperty("mappingManifestSha256", adoption.manifestSha()); source.addProperty("sourceRowSha256", rowSha);
        source.addProperty("sourcePayloadSha256", packages.payloadSha()); source.addProperty("originalTimeZone", adoption.sourceZone().getId());
        source.add("mappedPermissions", packages.mapped());
        return source;
    }

    private static JsonElement dbJson(String value) {
        return value == null ? JsonNull.INSTANCE : JsonParser.parseString(value);
    }

    private static void requireLegacyTenant(Connection connection, long id, String code, boolean active) throws SQLException, IOException {
        if (id <= 0 || !code.matches("[A-Za-z0-9_]{1,32}")) throw planRejected();
        try (var query = connection.prepareStatement("SELECT r.retired_at IS NOT NULL,t.id,t.tenant_code,t.status,"
                + "f.tenant_id,f.tenant_code,f.status FROM fms_tenant_identity_registry r "
                + "LEFT JOIN tenant t ON t.id=r.tenant_id LEFT JOIN fms_tenant_lifecycle_fence f ON f.tenant_id=r.tenant_id "
                + "WHERE r.tenant_id=? AND BINARY r.tenant_code=BINARY ?")) {
            query.setLong(1, id); query.setString(2, code);
            try (var rows = query.executeQuery()) {
                if (!rows.next()) throw planRejected();
                Long directory = rows.getObject(2, Long.class), fence = rows.getObject(5, Long.class);
                String status = rows.getString(4);
                if (rows.getBoolean(1)) {
                    if (active || directory != null || fence != null) throw planRejected();
                } else if (!Long.valueOf(id).equals(directory) || !Long.valueOf(id).equals(fence)
                    || !code.equals(rows.getString(3)) || !code.equals(rows.getString(6))
                    || !Set.of("enabled", "disabled").contains(status) || !status.equals(rows.getString(7))) throw planRejected();
                if (rows.next()) throw planRejected();
            }
        }
    }

    private static void requireLegacyAssignee(Connection connection, long tenant, long user, boolean active) throws SQLException, IOException {
        try (var query = connection.prepareStatement("SELECT m.enabled,m.deleted FROM platform_identity_user u "
                + "LEFT JOIN identity_tenant_member m ON m.user_id=u.user_id AND m.tenant_id=? WHERE u.user_id=?")) {
            query.setLong(1, tenant); query.setLong(2, user);
            try (var rows = query.executeQuery()) {
                if (!rows.next() || active && (!Integer.valueOf(1).equals(rows.getObject(1, Integer.class))
                    || !Integer.valueOf(0).equals(rows.getObject(2, Integer.class))) || rows.next()) throw planRejected();
            }
        }
    }

    private static void requireNoLegacyOverlap(Connection connection, long id, LegacyStoredRelation relation)
            throws SQLException, IOException {
        try (var query = connection.prepareStatement("SELECT valid_from_iso,valid_until_iso FROM cross_tenant_authorization "
                + "WHERE source_tenant_id=? AND target_tenant_id=? AND id<>? AND BINARY status=BINARY 'ACTIVE' ORDER BY id FOR UPDATE")) {
            query.setLong(1, relation.sourceId()); query.setLong(2, relation.targetId()); query.setLong(3, id);
            try (var rows = query.executeQuery()) {
                while (rows.next()) {
                    var from = java.time.LocalDate.parse(rows.getString(1));
                    var until = java.time.LocalDate.parse(rows.getString(2));
                    if (from.isAfter(until) || !relation.until().isBefore(from) && !relation.from().isAfter(until)) throw planRejected();
                }
            }
        }
    }

    /** 同版备份目录受保护；写入连接在交给Flyway前先持久记入该窗口。 */
    private static final class RecoveryJournal implements AutoCloseable {
        private final Path handoff,receipt,journal;
        private final String handoffSha;
        private final java.nio.channels.FileChannel channel;
        private long sequence,offset;
        private String previous="0000000000000000000000000000000000000000000000000000000000000000";
        private RecoveryJournal(Path handoff,Path receipt,Path journal,String handoffSha,java.nio.channels.FileChannel channel) {
            this.handoff=handoff;this.receipt=receipt;this.journal=journal;this.handoffSha=handoffSha;this.channel=channel;
        }
        static RecoveryJournal create(Path path,InstallPlan plan,String fileSha,long guardId,String uuid,
                AttemptKeep attempt,AttemptKeep session) throws IOException {
            Path handoff=path.toAbsolutePath().normalize();
            if(!handoff.getFileName().toString().matches("public-install-handoff-[a-f0-9]{32}[.]json")
                    || Files.isSymbolicLink(handoff) || Files.size(handoff)>1048576)throw planRejected();
            JsonObject value=readJson(handoff);
            if(!value.keySet().equals(Set.of("kind","formatVersion","planSha256","planPath","planFileSha256",
                    "receiptPath","receiptSha256","originalWindowId","originalGuardConnectionId","serverUuid","facts","logStart","journalName"))
                || !"PublicInstallRecoveryHandoff".equals(value.get("kind").getAsString()) || value.get("formatVersion").getAsInt()!=1
                || !plan.planSha256().equals(value.get("planSha256").getAsString()) || !fileSha.equals(value.get("planFileSha256").getAsString())
                || !plan.path().equals(Path.of(value.get("planPath").getAsString()).toAbsolutePath().normalize())
                || value.get("originalGuardConnectionId").getAsLong()!=guardId || !uuid.equals(value.get("serverUuid").getAsString())
                || !value.get("originalWindowId").getAsString().matches("[a-f0-9]{32}")
                || !value.get("facts").isJsonObject() || !value.get("logStart").isJsonObject())throw planRejected();
            Path receipt=Path.of(value.get("receiptPath").getAsString()).toAbsolutePath().normalize();
            String name=handoff.getFileName().toString().replaceFirst("[.]json$",".journal");
            if(!receipt.getFileName().toString().equals("receipt.json") || !receipt.getParent().equals(handoff.getParent())
                    || !name.equals(value.get("journalName").getAsString()) || !value.get("receiptSha256").getAsString().matches("[A-F0-9]{64}")
                    || !value.get("receiptSha256").getAsString().equals(hash(Files.readAllBytes(receipt))) || attempt==null)throw planRejected();
            requireProtectedHandoff(receipt,handoff);
            Path journal=handoff.resolveSibling(name);
            var channel=java.nio.channels.FileChannel.open(journal,java.nio.file.StandardOpenOption.CREATE_NEW,
                java.nio.file.StandardOpenOption.WRITE,java.nio.file.LinkOption.NOFOLLOW_LINKS);
            try {
                requireProtectedHandoff(receipt,journal);
                var result=new RecoveryJournal(handoff,receipt,journal,hash(Files.readAllBytes(handoff)),channel);
                JsonObject start=new JsonObject();start.addProperty("kind","START");start.addProperty("handoffSha256",result.handoffSha);
                start.add("attempt",keepJson(attempt));start.add("session",session==null?JsonNull.INSTANCE:keepJson(session));
                result.append(start);return result;
            } catch(IOException | RuntimeException failure) {channel.close();throw failure;}
        }
        private static JsonObject keepJson(AttemptKeep keep) {
            JsonObject value=new JsonObject();value.addProperty("rows",keep.rows());
            value.addProperty("sha256",java.util.HexFormat.of().withUpperCase().formatHex(keep.digest()));return value;
        }
        synchronized void connection(long id) throws IOException {
            if(id<=0 || id>=4294967296L)throw planRejected();
            JsonObject value=new JsonObject();value.addProperty("kind","CONNECTION");value.addProperty("id",id);append(value);
        }
        private void append(JsonObject payload) throws IOException {
            requireProtectedHandoff(receipt,handoff);requireProtectedHandoff(receipt,journal);
            if(!handoffSha.equals(hash(Files.readAllBytes(handoff))) || channel.size()!=offset || sequence==Long.MAX_VALUE)throw planRejected();
            long next=sequence+1;String seal=hash((previous+"\n"+next+"\n"+payload.toString()).getBytes(StandardCharsets.UTF_8));
            JsonObject record=new JsonObject();record.addProperty("sequence",next);record.addProperty("previous",previous);
            record.add("payload",payload);record.addProperty("sha256",seal);
            byte[] bytes=(record.toString()+"\n").getBytes(StandardCharsets.UTF_8);
            java.nio.ByteBuffer buffer=java.nio.ByteBuffer.wrap(bytes);while(buffer.hasRemaining())channel.write(buffer);
            channel.force(true);offset+=bytes.length;sequence=next;previous=seal;
        }
        @Override public void close() throws IOException {channel.close();}
    }

    private static void requireProtectedHandoff(Path receipt,Path file) throws IOException {
        if(receipt==null || file==null || !receipt.getParent().equals(file.getParent()) || Files.isSymbolicLink(receipt)
                || Files.isSymbolicLink(file) || !Files.isRegularFile(receipt,java.nio.file.LinkOption.NOFOLLOW_LINKS)
                || !Files.isRegularFile(file,java.nio.file.LinkOption.NOFOLLOW_LINKS)
                || !receipt.getParent().toRealPath().equals(receipt.getParent()) || !file.toRealPath().equals(file))throw planRejected();
        var parent=Files.getFileAttributeView(receipt.getParent(),java.nio.file.attribute.AclFileAttributeView.class,java.nio.file.LinkOption.NOFOLLOW_LINKS);
        var child=Files.getFileAttributeView(file,java.nio.file.attribute.AclFileAttributeView.class,java.nio.file.LinkOption.NOFOLLOW_LINKS);
        if(parent==null || child==null || !parent.getOwner().equals(child.getOwner()))throw planRejected();
        var permitted=new java.util.HashSet<java.nio.file.attribute.UserPrincipal>();
        var parentRules=parent.getAcl();if(parentRules.size()!=2)throw planRejected();
        for(var rule:parentRules)if(rule.type()!=java.nio.file.attribute.AclEntryType.ALLOW || !permitted.add(rule.principal()))throw planRejected();
        var actual=new java.util.HashSet<java.nio.file.attribute.UserPrincipal>();var rules=child.getAcl();
        if(rules.size()!=2)throw planRejected();
        var required=java.util.EnumSet.allOf(java.nio.file.attribute.AclEntryPermission.class);
        required.remove(java.nio.file.attribute.AclEntryPermission.DELETE_CHILD);
        for(var rule:rules)if(rule.type()!=java.nio.file.attribute.AclEntryType.ALLOW || !permitted.contains(rule.principal())
                || !actual.add(rule.principal()) || !rule.permissions().containsAll(required))throw planRejected();
        if(!actual.equals(permitted))throw planRejected();
    }

    private static final class TrackedConnections extends java.util.AbstractSet<Long> {
        private final Set<Long> values=java.util.concurrent.ConcurrentHashMap.newKeySet();
        private RecoveryJournal journal;
        synchronized void attach(RecoveryJournal next) throws IOException {
            if(journal!=null || next==null)throw planRejected();
            for(long id:values.stream().sorted().toList())next.connection(id);
            journal=next;
        }
        @Override public synchronized boolean add(Long id) {
            if(id==null || id<=0 || values.contains(id))return false;
            try {if(journal!=null)journal.connection(id);}
            catch(IOException failure){throw new IllegalStateException("PUBLIC_FLYWAY_HANDOFF_WRITE_FAILED");}
            return values.add(id);
        }
        @Override public java.util.Iterator<Long> iterator(){return List.copyOf(values).iterator();}
        @Override public int size(){return values.size();}
        synchronized void closeJournal() throws IOException {if(journal!=null)journal.close();}
    }

    private record RecoveryRead(JsonObject handoff,AttemptKeep attempt,AttemptKeep session,Set<Long> connections) {}
    private static RecoveryRead readRecovery(Path path,InstallPlan plan,String fileSha,long currentGuard,String uuid) throws IOException {
        Path handoff=path.toAbsolutePath().normalize();
        if(!handoff.getFileName().toString().matches("public-install-handoff-[a-f0-9]{32}[.]json")
                || Files.isSymbolicLink(handoff) || Files.size(handoff)>1048576)throw planRejected();
        JsonObject value=readJson(handoff);
        if(!value.keySet().equals(Set.of("kind","formatVersion","planSha256","planPath","planFileSha256","receiptPath","receiptSha256",
                "originalWindowId","originalGuardConnectionId","serverUuid","facts","logStart","journalName"))
                || !"PublicInstallRecoveryHandoff".equals(value.get("kind").getAsString()) || value.get("formatVersion").getAsInt()!=1
                || !plan.planSha256().equals(value.get("planSha256").getAsString()) || !fileSha.equals(value.get("planFileSha256").getAsString())
                || !plan.path().equals(Path.of(value.get("planPath").getAsString()).toAbsolutePath().normalize())
                || value.get("originalGuardConnectionId").getAsLong()<=0 || value.get("originalGuardConnectionId").getAsLong()==currentGuard
                || !uuid.equals(value.get("serverUuid").getAsString()) || !value.get("originalWindowId").getAsString().matches("[a-f0-9]{32}")
                || !value.get("facts").isJsonObject() || !value.get("logStart").isJsonObject())throw planRejected();
        Path receipt=Path.of(value.get("receiptPath").getAsString()).toAbsolutePath().normalize();
        String name=handoff.getFileName().toString().replaceFirst("[.]json$",".journal");
        if(!receipt.getFileName().toString().equals("receipt.json") || !receipt.getParent().equals(handoff.getParent())
                || !name.equals(value.get("journalName").getAsString()) || !value.get("receiptSha256").getAsString().matches("[A-F0-9]{64}")
                || !value.get("receiptSha256").getAsString().equals(hash(Files.readAllBytes(receipt))))throw planRejected();
        Path journal=handoff.resolveSibling(name);requireProtectedHandoff(receipt,handoff);requireProtectedHandoff(receipt,journal);
        byte[] bytes=Files.readAllBytes(journal);if(bytes.length==0 || bytes.length>1048576 || bytes[bytes.length-1]!='\n')throw planRejected();
        String[] lines=new String(bytes,StandardCharsets.UTF_8).split("\n",-1);
        long sequence=0;String previous="0000000000000000000000000000000000000000000000000000000000000000";
        AttemptKeep attempt=null,session=null;var connections=new java.util.HashSet<Long>();
        for(int i=0;i<lines.length-1;i++) {
            JsonObject row;
            try(var reader=new JsonReader(new java.io.StringReader(lines[i]))) {
                JsonElement parsed=jsonValue(reader,0);
                if(!parsed.isJsonObject() || reader.peek()!=JsonToken.END_DOCUMENT)throw planRejected();row=parsed.getAsJsonObject();
            }
            if(!row.keySet().equals(Set.of("sequence","previous","payload","sha256")) || row.get("sequence").getAsLong()!=++sequence
                    || !previous.equals(row.get("previous").getAsString()) || !row.get("payload").isJsonObject())throw planRejected();
            JsonObject payload=row.getAsJsonObject("payload");
            String seal=hash((previous+"\n"+sequence+"\n"+payload.toString()).getBytes(StandardCharsets.UTF_8));
            if(!seal.equals(row.get("sha256").getAsString()))throw planRejected();previous=seal;
            if(sequence==1) {
                if(!payload.keySet().equals(Set.of("kind","handoffSha256","attempt","session"))
                        || !"START".equals(payload.get("kind").getAsString())
                        || !hash(Files.readAllBytes(handoff)).equals(payload.get("handoffSha256").getAsString()))throw planRejected();
                attempt=readKeep(payload.get("attempt"));session=payload.get("session").isJsonNull()?null:readKeep(payload.get("session"));
            } else {
                if(!payload.keySet().equals(Set.of("kind","id")) || !"CONNECTION".equals(payload.get("kind").getAsString()))throw planRejected();
                long id=payload.get("id").getAsLong();
                if(id<=0 || id>=4294967296L || id==currentGuard || !connections.add(id) || connections.size()>64)throw planRejected();
            }
        }
        if(attempt==null || connections.isEmpty())throw planRejected();
        return new RecoveryRead(value,attempt,session,Set.copyOf(connections));
    }
    private static AttemptKeep readKeep(JsonElement element) throws IOException {
        if(element==null || !element.isJsonObject())throw planRejected();JsonObject value=element.getAsJsonObject();
        if(!value.keySet().equals(Set.of("rows","sha256")) || value.get("rows").getAsLong()<0
                || !value.get("sha256").getAsString().matches("[A-F0-9]{64}"))throw planRejected();
        return new AttemptKeep(value.get("rows").getAsLong(),java.util.HexFormat.of().parseHex(value.get("sha256").getAsString()));
    }

    /** 固定PowerShell安装链在全部操作门禁成立后调用；参数和回执不构成操作授权。 */
    public static void main(String[] args) {
        TrackedConnections connections = new TrackedConnections();
        JsonObject report = new JsonObject();
        report.addProperty("kind", "PublicFlyway"); report.addProperty("success", false);
        try {
            boolean crossAdoption=args.length==13 && "Migrate".equals(args[0]) && "CrossAdoption".equals(args[6]);
            boolean handoff=args.length>=8 && "Migrate".equals(args[0]) && "Handoff".equals(args[6]);
            boolean verifyHandoff=args.length==8 && "HandoffVerify".equals(args[0]) && "Handoff".equals(args[6]);
            boolean testFailure="Migrate".equals(args[0]) && (args.length==7 && "ReadOnlyFailureV15".equals(args[6])
                || handoff && args.length==9 && "ReadOnlyFailureV15".equals(args[8]));
            if (!(args.length == 6 || testFailure || handoff && args.length==8 || verifyHandoff || crossAdoption) || !("Preflight".equals(args[0]) || "Migrate".equals(args[0]) || "Facts".equals(args[0]) || "HandoffVerify".equals(args[0])
                || "Prepare11".equals(args[0]) || "Prepare13".equals(args[0]) || "Seed13".equals(args[0]) || "ResetPreflight".equals(args[0]))
                || !args[4].matches("[1-9][0-9]{0,18}")) throw planRejected();
            if("HandoffVerify".equals(args[0]) && !verifyHandoff)throw planRejected();
            long guardId = Long.parseLong(args[4]); String uuid = args[5];
            validateGuardContext(guardId, uuid);
            InstallPlan plan = readPlan(Path.of(args[1]), args[2], args[3]);
            boolean requiresHandoff="Migrate".equals(args[0]) && (plan.payload().getAsJsonObject("VersionPlan").getAsJsonArray("pending")
                .contains(new JsonPrimitive("1.25.0")) || plan.payload().getAsJsonObject("VersionPlan").getAsJsonArray("pending")
                .contains(new JsonPrimitive("1.30.0")));
            if(requiresHandoff!=handoff)throw planRejected();
            boolean fixtureReset=plan.payload().has("TestFixtureReset");
            if (fixtureReset != "ResetPreflight".equals(args[0])
                || fixtureReset && (!plan.payload().get("TestFixtureReset").isJsonPrimitive()
                    || !plan.payload().getAsJsonPrimitive("TestFixtureReset").isString()
                    || !"FailedReadOnlyV15".equals(plan.payload().get("TestFixtureReset").getAsString())))
                throw new SQLException("PUBLIC_FLYWAY_TEST_FIXTURE_RESET_ONLY");
            if ("Seed13".equals(args[0]) && (!JsonParser.parseString("[\"1.1.0\",\"1.2.0\",\"1.3.0\"]").equals(plan.payload().getAsJsonObject("VersionPlan").get("applied"))
                || !new JsonPrimitive(true).equals(plan.payload().getAsJsonObject("VersionPlan").get("baseline"))
                || plan.payload().getAsJsonArray("InitialMissingPublicTables").size()!=0)) throw new SQLException("PUBLIC_FLYWAY_TEST_CURRENT_START_REQUIRED");
            boolean current13Failure=testFailure && current13ReadOnlyFailureStart(plan.payload());
            report.addProperty("phase", args[0]); report.addProperty("planSha256", plan.planSha256());
            report.addProperty("guardConnectionId", guardId); report.addProperty("serverUuid", uuid);
            Callback guard = new Callback() {
                public boolean supports(org.flywaydb.core.api.callback.Event event, org.flywaydb.core.api.callback.Context context) {
                    return event == org.flywaydb.core.api.callback.Event.BEFORE_EACH_MIGRATE || event == org.flywaydb.core.api.callback.Event.AFTER_EACH_MIGRATE;
                }
                public boolean canHandleInTransaction(org.flywaydb.core.api.callback.Event event, org.flywaydb.core.api.callback.Context context) { return true; }
                public String getCallbackName() { return "public_install_guard"; }
                public void handle(org.flywaydb.core.api.callback.Event event, org.flywaydb.core.api.callback.Context context) {
                    try { plan.verify(); assertGuard(context.getConnection(),guardId,uuid); }
                    catch (IOException | SQLException failure) { throw new org.flywaydb.core.api.FlywayException("PUBLIC_FLYWAY_CALLBACK_REJECTED"); }
                }
            };
            if (testFailure) {
                JsonObject evidence=new JsonObject();
                JsonObject migration=plan.migrations().get(4).getAsJsonObject();
                evidence.addProperty("script",migration.get("script").getAsString());
                evidence.addProperty("scriptSha256",migration.get("executionSha256").getAsString());
                List<String> lines=Files.readAllLines(plan.location().resolve(migration.get("script").getAsString()),StandardCharsets.UTF_8);
                int first=0;while(first<lines.size() && (lines.get(first).isBlank() || lines.get(first).stripLeading().startsWith("--"))) first++;
                if (first==lines.size() || !lines.get(first).startsWith("CREATE TABLE IF NOT EXISTS `platform_system_report_template`")) throw planRejected();
                evidence.addProperty("expectedStatementLine",first+1);
                report.add("testFailure",evidence);
                guard=readOnlyFailureV15(guard,evidence,plan.migrations().get(1).getAsJsonObject().get("executionNativeChecksum").getAsInt(),current13Failure);
            }
            String password = System.getenv("MYSQL_PWD");
            if (verifyHandoff) {
                if(!plan.payload().getAsJsonObject("VersionPlan").getAsJsonArray("pending").contains(new JsonPrimitive("1.25.0")))throw planRejected();
                RecoveryRead saved=readRecovery(Path.of(args[7]),plan,args[2],guardId,uuid);
                if(saved.session()==null)throw planRejected();
                try(var connection=guardedSource(password,guardId,uuid,connections).getConnection()) {
                    var original=new java.util.HashSet<Long>(saved.connections());
                    original.add(saved.handoff().get("originalGuardConnectionId").getAsLong());
                    try(var query=connection.prepareStatement("SELECT COUNT(*) FROM information_schema.processlist WHERE ID=?")) {
                        for(long id:original) {
                            query.setLong(1,id);try(var rows=query.executeQuery()) {
                                if(!rows.next() || requiredLong(rows,1)!=0 || rows.next())throw planRejected();
                            }
                        }
                    }
                    AttemptKeep attempt=attemptKeep(connection,plan,guardId,uuid,true,false);
                    AttemptKeep session=sessionKeep(connection,plan,guardId,uuid,true,false);
                    if(saved.attempt().rows()!=attempt.rows() || !MessageDigest.isEqual(saved.attempt().digest(),attempt.digest())
                            || saved.session().rows()!=session.rows() || !MessageDigest.isEqual(saved.session().digest(),session.digest()))throw planRejected();
                    HistoryState history=preflightHistory(connection,plan.payload().getAsJsonArray("History"),plan.migrations(),false,true);
                    if(history.applied().size()==plan.migrations().size())
                        throw new SQLException("PUBLIC_FLYWAY_HANDOFF_ALREADY_COMPLETE");
                    assertGuard(connection,guardId,uuid);
                }
                JsonArray writers=new JsonArray();saved.connections().stream().sorted().forEach(writers::add);
                report.add("originalWriterConnections",writers);
                report.addProperty("originalGuardConnectionId",saved.handoff().get("originalGuardConnectionId").getAsLong());
                report.addProperty("originalWindowId",saved.handoff().get("originalWindowId").getAsString());
                report.addProperty("originalSourcesPreserved",true);report.addProperty("migrationsExecuted",0);
            } else if ("Facts".equals(args[0])) {
                try (var connection = guardedSource(password,guardId,uuid,connections).getConnection()) {
                    JsonObject facts=preservationFacts(connection);
                    assertControlFacts(connection,facts);
                    report.add("facts",facts);
                    assertGuard(connection,guardId,uuid);
                }
                report.addProperty("migrationsExecuted",0);
            } else if ("Seed13".equals(args[0])) {
                try (var connection=guardedSource(password,guardId,uuid,connections).getConnection()) {
                    HistoryState originalHistory=preflightHistory(connection,plan.payload().getAsJsonArray("History"),plan.migrations());
                    if (!originalHistory.baseline() || originalHistory.applied().size()!=3) throw new SQLException("PUBLIC_FLYWAY_TEST_CURRENT_START_REQUIRED");
                    JsonObject before=preservationFacts(connection);assertControlFacts(connection,before);
                    if (before.getAsJsonObject("tables").getAsJsonObject("tenant").get("rows").getAsLong()==0
                        || before.getAsJsonObject("tables").getAsJsonObject("fms_tenant_lifecycle_fence").get("rows").getAsLong()==0)
                        throw new SQLException("PUBLIC_FLYWAY_TEST_EXISTING_BINDING_REQUIRED");
                    JsonObject proof=seedTestFacts(connection,guardId,uuid);
                    JsonObject after=preservationFacts(connection);assertControlFacts(connection,after);
                    for (String name:List.of("tenant","fms_tenant_lifecycle_fence"))
                        if (!before.getAsJsonObject("tables").get(name).equals(after.getAsJsonObject("tables").get(name))) throw new SQLException("PUBLIC_FLYWAY_TEST_FACTS_CHANGED");
                    for (String name:List.of("fms_tenant_identity_registry","fms_tenant_code_lock"))
                        if (after.getAsJsonObject("tables").getAsJsonObject(name).get("rows").getAsLong()!=before.getAsJsonObject("tables").getAsJsonObject(name).get("rows").getAsLong()+1)
                            throw new SQLException("PUBLIC_FLYWAY_TEST_FACTS_CHANGED");
                    if (!originalHistory.equals(preflightHistory(connection,plan.payload().getAsJsonArray("History"),plan.migrations()))) throw new SQLException("PUBLIC_FLYWAY_TEST_FACTS_HISTORY_CHANGED");
                    proof.addProperty("existingBindingsVerified",true);proof.addProperty("originalHistoryVerified",true);
                    report.add("testFacts",proof);report.addProperty("migrationsExecuted",0);
                }
            } else if ("ResetPreflight".equals(args[0])) {
                try (var connection=guardedSource(password,guardId,uuid,connections).getConnection()) {
                    assertHistoryShape(connection,false);
                    preflightHistory(connection,plan.payload().getAsJsonArray("History"),plan.migrations(),true);
                    assertGuard(connection,guardId,uuid);
                }
                report.addProperty("migrationsExecuted",0);
            } else if ("Preflight".equals(args[0])) {
                Flyway flyway = configuration(guardedSource(password,guardId,uuid,connections),plan.location(),guard,plan.migrations().size()).load();
                HistoryState state;
                try (var connection = flyway.getConfiguration().getDataSource().getConnection()) {
                    state = preflightHistory(connection,plan.payload().getAsJsonArray("History"),plan.migrations());
                    if (noticeHistoryPending(plan)) checkNoticeHistorySource(connection,plan,guardId,uuid);
                }
                assertResolved(flyway.info().all(),plan.migrations(),state);
                report.addProperty("migrationsExecuted",0);
            } else if (crossAdoption) {
                var versions=plan.payload().getAsJsonObject("VersionPlan");
                var managed=plan.payload().getAsJsonObject("Objects").getAsJsonArray("Drop");
                if (!Set.of(32,33,34,35,36).contains(plan.migrations().size()) || versions.getAsJsonArray("pending").size()!=0
                    || !managed.contains(new JsonPrimitive("cross_tenant_authorization"))
                    || !managed.contains(new JsonPrimitive("cross_tenant_assignment"))) throw planRejected();
                if (!args[8].matches("[A-F0-9]{64}") || !args[11].matches("[A-F0-9]{64}")) throw planRejected();
                var inputs=new CrossAdoptionFiles(Path.of(args[7]).toAbsolutePath().normalize(),args[8],
                    Path.of(args[9]).toAbsolutePath().normalize(),Path.of(args[10]).toAbsolutePath().normalize(),args[11],args[12]);
                var adoption=inputs.read(plan,guardId,uuid);
                try (var connection=guardedSource(password,guardId,uuid,connections).getConnection()) {
                    var history=preflightHistory(connection,plan.payload().getAsJsonArray("History"),plan.migrations());
                    if (history.applied().size()!=plan.migrations().size()) throw planRejected();
                    long connectionId=assertGuard(connection,guardId,uuid);
                    var adopted=adoptCrossAuthorization(connection,adoption,inputs,plan,guardId,uuid);
                    var evidence=new JsonObject(); evidence.addProperty("manifestSha256",adoption.manifestSha());
                    evidence.addProperty("connectionId",connectionId); evidence.addProperty("relations",adopted.relations());
                    evidence.addProperty("assignments",adopted.assignments()); report.add("crossAdoption",evidence);
                }
                report.addProperty("migrationsExecuted",0);
            } else {
                int target="Prepare11".equals(args[0])?1:"Prepare13".equals(args[0])?3:plan.migrations().size();
                AttemptKeep attemptKeep=null,sessionKeep=null;
                JsonObject noticeKeep = null;
                boolean migrateLockRevision = "Migrate".equals(args[0]) && plan.payload()
                    .getAsJsonObject("VersionPlan").getAsJsonArray("pending").contains(new JsonPrimitive("1.33.0"));
                AttemptKeep previousLocks = null;
                boolean migratePrint = "Migrate".equals(args[0]) && plan.payload().getAsJsonObject("VersionPlan")
                    .getAsJsonArray("pending").contains(new JsonPrimitive("1.35.0"));
                JsonObject previousPrint = null;
                boolean migrateSharedAuxiliary = "Migrate".equals(args[0]) && plan.payload().getAsJsonObject("VersionPlan")
                    .getAsJsonArray("pending").contains(new JsonPrimitive("1.36.0"));
                JsonObject previousAuxiliaryDefaults = null;
                boolean preserveNotice = "Migrate".equals(args[0]) && noticeHistoryPending(plan)
                    && !plan.payload().getAsJsonArray("InitialMissingPublicTables")
                        .contains(new JsonPrimitive("platform_identity_notice"));
                boolean preserveAttempt="Migrate".equals(args[0]) && plan.payload().getAsJsonObject("VersionPlan")
                    .getAsJsonArray("pending").contains(new JsonPrimitive("1.30.0"));
                boolean preserveSession="Migrate".equals(args[0]) && plan.payload().getAsJsonObject("VersionPlan")
                    .getAsJsonArray("pending").contains(new JsonPrimitive("1.25.0"));
                preserveAttempt=preserveAttempt || preserveSession;
                if(migratePrint || migrateSharedAuxiliary || migrateLockRevision || preserveNotice || preserveAttempt || preserveSession) {
                    try(var connection=guardedSource(password,guardId,uuid,connections).getConnection()) {
                        if (migratePrint) {
                            assertGuard(connection,guardId,uuid);
                            previousPrint = printTemplateFact(connection);
                        }
                        if (migrateSharedAuxiliary) {
                            assertGuard(connection,guardId,uuid);
                            previousAuxiliaryDefaults = auxiliaryPresetFact(connection);
                        }
                        if (migrateLockRevision) {
                            assertGuard(connection,guardId,uuid);
                            boolean identityTableExists = !plan.payload().getAsJsonArray("InitialMissingPublicTables")
                                .contains(new JsonPrimitive("platform_identity_user"));
                            previousLocks = lockStateDigest(connection,identityTableExists);
                        }
                        if (preserveNotice) noticeKeep = noticeSourceFact(connection);
                        if(preserveAttempt)attemptKeep=attemptKeep(connection,plan,guardId,uuid,false,false);
                        if(preserveSession)sessionKeep=sessionKeep(connection,plan,guardId,uuid,false,false);
                    }
                }
                if(handoff) {
                    RecoveryJournal journal=RecoveryJournal.create(Path.of(args[7]),plan,args[2],guardId,uuid,attemptKeep,sessionKeep);
                    connections.attach(journal);
                }
                MigrateResult result;
                try {
                    result = "Prepare13".equals(args[0]) ? prepareFull13(password,guardId,uuid,plan,guard,connections)
                        : execute(password,guardId,uuid,plan,guard,connections,target,testFailure);
                } catch(Exception | LinkageError failure) {
                    if(preserveAttempt && attemptKeep!=null) {
                        try(var connection=guardedSource(password,guardId,uuid,connections).getConnection()) {
                            AttemptKeep after=attemptKeep(connection,plan,guardId,uuid,true,false);
                            if(attemptKeep.rows()==after.rows() && MessageDigest.isEqual(attemptKeep.digest(),after.digest()))
                                report.addProperty("attemptPreserved",true);
                        } catch(Exception ignored) { /* 无法证明时不签出保全结果。 */ }
                    }
                    if(preserveSession && sessionKeep!=null) {
                        try(var connection=guardedSource(password,guardId,uuid,connections).getConnection()) {
                            AttemptKeep after=sessionKeep(connection,plan,guardId,uuid,true,false);
                            if(sessionKeep.rows()==after.rows() && MessageDigest.isEqual(sessionKeep.digest(),after.digest()))
                                report.addProperty("sessionPreserved",true);
                        } catch(Exception ignored) { /* 无法证明时不签出保全结果。 */ }
                    }
                    throw failure;
                }
                if ("Migrate".equals(args[0])) {
                    try(var connection=guardedSource(password,guardId,uuid,connections).getConnection()) {
                        checkMigratedNoticeAndCoverage(connection,plan,guardId,uuid);
                        if (migratePrint) verifyMigratedPrint(connection, previousPrint);
                        if (plan.payload().getAsJsonObject("VersionPlan").getAsJsonArray("pending")
                                .contains(new JsonPrimitive("1.34.0"))) {
                            if (!plan.payload().getAsJsonArray("InitialMissingPublicTables")
                                    .contains(new JsonPrimitive("system_auxiliary_type_preset_version")))
                                throw new SQLException("PUBLIC_FLYWAY_AUXILIARY_PRESET_SOURCE_INVALID");
                            verifyAuxiliaryPresetSeed(connection, true, migrateSharedAuxiliary);
                        }
                        if (migrateSharedAuxiliary) verifySharedAuxiliaryPreset(connection, previousAuxiliaryDefaults);
                        if (migrateLockRevision) verifyMigratedLocks(connection,previousLocks);
                        if (preserveNotice && !noticeSourceFact(connection).equals(noticeKeep)) {
                            throw new SQLException("PUBLIC_FLYWAY_NOTICE_SOURCE_INVALID");
                        }
                        if(preserveAttempt) {
                            AttemptKeep after=attemptKeep(connection,plan,guardId,uuid,true,true);
                            if(attemptKeep==null || attemptKeep.rows()!=after.rows()
                                || !MessageDigest.isEqual(attemptKeep.digest(),after.digest()))
                                throw new SQLException("PUBLIC_FLYWAY_ATTEMPT_PRESERVATION_FAILED");
                            report.addProperty("attemptPreserved",true);
                        }
                        if(preserveSession) {
                            AttemptKeep after=sessionKeep(connection,plan,guardId,uuid,true,true);
                            if(sessionKeep==null || sessionKeep.rows()!=after.rows()
                                || !MessageDigest.isEqual(sessionKeep.digest(),after.digest()))
                                throw new SQLException("PUBLIC_FLYWAY_SESSION_PRESERVATION_FAILED");
                            report.addProperty("sessionPreserved",true);
                        }
                    }
                }
                report.addProperty("migrationsExecuted",result.migrationsExecuted);
            }
            plan.verify(); report.addProperty("success",true);
        } catch (Exception | LinkageError failure) {
            if (report.has("testFailure")) {
                recordReadOnlyFailure(report.getAsJsonObject("testFailure"),failure);
                report.add("diagnostic",sqlErrorMetadata(failure));
            }
            report.remove("facts"); report.remove("migrationsExecuted"); report.remove("crossAdoption");
            String code = failure.getMessage();
            report.addProperty("code",code != null && code.matches("PUBLIC_FLYWAY_[A-Z_]{1,80}") ? code : "PUBLIC_FLYWAY_EXECUTION_FAILED");
        }
        try {connections.closeJournal();}
        catch(IOException failure) {
            report.addProperty("success",false);report.addProperty("code","PUBLIC_FLYWAY_HANDOFF_CLOSE_FAILED");
            report.remove("facts");report.remove("migrationsExecuted");report.remove("attemptPreserved");report.remove("sessionPreserved");report.remove("crossAdoption");
        }
        JsonArray ids = new JsonArray(); connections.stream().sorted().forEach(ids::add); report.add("connectionIds",ids);
        System.out.println(report);
        if (!report.get("success").getAsBoolean()) System.exit(1);
    }


    /** 仅显式测试准备使用原版脚本生成合法基线；产品迁移仍禁止自动baseline。 */
    private static MigrateResult prepareFull13(String password,long guardId,String serverUuid,InstallPlan plan,
                                              Callback guard,Set<Long> connections) throws IOException,SQLException {
        plan.verify();
        DataSource source=guardedSource(password,guardId,serverUuid,connections);
        Path originals=projectPath(ROOT.relativize(plan.location().getParent().resolve("originals")).toString().replace('\\','/'));
        Set<String> tables=new java.util.TreeSet<>();
        for(JsonElement name:plan.payload().getAsJsonObject("Objects").getAsJsonArray("Create")) tables.add(name.getAsString());
        tables.remove("flyway_schema_history");
        var creates=legacyTestCreates(originals,plan.migrations(),tables);
        JsonArray originalMigrations=plan.migrations().deepCopy();
        for(JsonElement item:originalMigrations) {
            JsonObject row=item.getAsJsonObject();row.add("executionNativeChecksum",row.get("sourceNativeChecksum"));
        }
        Flyway flyway=configuration(source,plan.location(),guard)
            .locations("filesystem:"+originals.toString().replace('\\','/')).target("1.3.0").baselineVersion("1.0.0").load();
        try(var connection=source.getConnection()) {
            assertEmptyTestStart(connection,plan);
            for(String sql:creates.values()) {
                plan.verify();assertGuard(connection,guardId,serverUuid);
                try(var statement=connection.createStatement()) { statement.execute(sql); }
            }
        }
        plan.verify();flyway.baseline();
        JsonArray baseline;
        try(var connection=source.getConnection()) {
            assertGuard(connection,guardId,serverUuid);assertHistoryShape(connection,true);
            baseline=readTestBaseline(connection);
            HistoryState state=preflightHistory(connection,baseline,originalMigrations);
            if(!state.baseline()||!state.applied().isEmpty()) throw new SQLException("PUBLIC_FLYWAY_TEST_BASELINE_INVALID");
            assertResolved(flyway.info().all(),originalMigrations,state,3);
        }
        plan.verify();MigrateResult result=flyway.migrate();
        try(var connection=source.getConnection()) {
            HistoryState after=preflightHistory(connection,baseline,originalMigrations);
            if(result==null||!result.success||result.migrationsExecuted!=3||!after.baseline()
                ||!after.applied().equals(List.of("1.1.0","1.2.0","1.3.0"))) throw new SQLException("PUBLIC_FLYWAY_RESULT_MISMATCH");
            assertResolved(flyway.info().all(),originalMigrations,after,3);
            seedActiveTestBinding(connection,guardId,serverUuid);
            seedTestFacts(connection,guardId,serverUuid);
            assertControlFacts(connection,preservationFacts(connection));
            if(!after.equals(preflightHistory(connection,baseline,originalMigrations))) throw new SQLException("PUBLIC_FLYWAY_HISTORY_CHANGED");
        }
        plan.verify();return result;
    }

    private static final Set<String> LEGACY_TEST_TABLES = Set.of(
        "cross_tenant_assignment", "cross_tenant_authorization", "fms_tenant_code_lock", "fms_tenant_identity_registry",
        "fms_tenant_lifecycle_fence", "platform_identity_notice", "platform_identity_notice_preference", "identity_tenant_member",
        "platform_identity_user", "platform_identity_audit", "platform_identity_profile", "platform_system_subject_change",
        "system_accounting_subject_template", "platform_system_subject_version", "platform_system_report_template",
        "platform_system_report_template_line", "platform_system_report_template_version", "tenant",
        "tenant_archive_confirmation", "platform_system_print_template");

    static java.util.LinkedHashMap<String,String> legacyTestCreates(Path originals,JsonArray migrations,Set<String> publicTables)
            throws IOException,SQLException {
        if(!supportedPublicChain(migrations)) throw new SQLException("PUBLIC_FLYWAY_TEST_ORIGINALS_INVALID");
        var current=new java.util.TreeSet<>(LEGACY_TEST_TABLES);current.add("tenant_creation_reservation");
        if(migrations.size()==14) current.add("wecom_login_attempt");
        if(!current.equals(publicTables)) throw new SQLException("PUBLIC_FLYWAY_TEST_ORIGINALS_INVALID");
        var expected=new java.util.TreeSet<>(LEGACY_TEST_TABLES);
        var creates=new java.util.LinkedHashMap<String,String>();
        var config=Flyway.configure().placeholderReplacement(false).loggers(new String[0]);
        var header=java.util.regex.Pattern.compile("(?is)^CREATE\\s+TABLE\\s+(?:IF\\s+NOT\\s+EXISTS\\s+)?\\x60?([a-z][a-z0-9_]*)\\x60?\\s*\\(");
        for(int i=0;i<migrations.size();i++) {
            JsonObject row=migrations.get(i).getAsJsonObject();String script=row.get("script").getAsString();
            if(!("1."+(i+1)+".0").equals(row.get("version").getAsString())
                ||!script.matches("V1_"+(i+1)+"_0__[a-z0-9_]+[.]sql")) throw new SQLException("PUBLIC_FLYWAY_TEST_ORIGINALS_INVALID");
            Path file=projectPath(ROOT.relativize(originals.resolve(script)).toString().replace('\\','/'));
            byte[] bytes=Files.readAllBytes(file);
            if(!row.get("sourceSha256").getAsString().equals(hash(bytes))) throw new SQLException("PUBLIC_FLYWAY_TEST_ORIGINALS_INVALID");
            if(i==1||i==2||i==13) continue;
            var resource=new org.flywaydb.core.internal.resource.StringResource(new String(bytes,StandardCharsets.UTF_8));
            try(var statements=new org.flywaydb.database.mysql.MySQLParser(config,new org.flywaydb.core.internal.parser.ParsingContext()).parse(resource)) {
                while(statements.hasNext()) {
                    String sql=statements.next().getSql();
                    String body=sql.replaceFirst("(?s)\\A(?:\\s|--[^\\r\\n]*(?:\\r?\\n|\\z)|/\\*.*?\\*/)*","");
                    if(!body.matches("(?is)^CREATE\\b.*")) continue;
                    var match=header.matcher(body);
                    if(!match.find()||!expected.contains(match.group(1))||creates.putIfAbsent(match.group(1),sql)!=null)
                        throw new SQLException("PUBLIC_FLYWAY_TEST_ORIGINALS_INVALID");
                }
            }
        }
        if(!creates.keySet().equals(expected)) throw new SQLException("PUBLIC_FLYWAY_TEST_ORIGINALS_INVALID");
        return creates;
    }

    private static JsonArray readTestBaseline(Connection connection) throws SQLException {
        JsonArray result=new JsonArray();
        try(var statement=connection.createStatement();var rows=statement.executeQuery(
            "SELECT installed_rank,version,type,script,checksum,success FROM flyway_schema_history ORDER BY installed_rank")) {
            if(!rows.next()||requiredLong(rows,1)!=1||!"1.0.0".equals(rows.getString(2))||!"BASELINE".equals(rows.getString(3)))
                throw new SQLException("PUBLIC_FLYWAY_TEST_BASELINE_INVALID");
            String script=rows.getString(4);rows.getLong(5);
            if(!rows.wasNull()||script==null||script.isBlank()||requiredLong(rows,6)!=1) throw new SQLException("PUBLIC_FLYWAY_TEST_BASELINE_INVALID");
            JsonObject row=new JsonObject();row.addProperty("installed_rank",1);row.addProperty("version","1.0.0");
            row.addProperty("type","BASELINE");row.addProperty("script",script);row.add("checksum",JsonNull.INSTANCE);row.addProperty("success",1);
            result.add(row);if(rows.next()) throw new SQLException("PUBLIC_FLYWAY_TEST_BASELINE_INVALID");
        }
        return result;
    }

    static void seedActiveTestBinding(Connection connection,long guardId,String serverUuid) throws SQLException {
        assertGuard(connection,guardId,serverUuid);
        if(!connection.getAutoCommit()) throw new SQLException("PUBLIC_FLYWAY_TEST_FACTS_TRANSACTION_OWNERSHIP_REQUIRED");
        try(var statement=connection.createStatement();var rows=statement.executeQuery(
            "SELECT (SELECT COUNT(*) FROM fms_tenant_identity_registry),(SELECT COUNT(*) FROM tenant),(SELECT COUNT(*) FROM fms_tenant_lifecycle_fence),(SELECT COUNT(*) FROM fms_tenant_code_lock),(SELECT COUNT(*) FROM platform_system_print_template)")) {
            if(!rows.next()||requiredLong(rows,1)!=0||requiredLong(rows,2)!=0||requiredLong(rows,3)!=0||requiredLong(rows,4)!=0||requiredLong(rows,5)!=0||rows.next())
                throw new SQLException("PUBLIC_FLYWAY_TEST_FACTS_CONFLICT");
        }
        boolean changed=false,active=false,commitAttempted=false;SQLException primary=null;
        try {
            connection.setAutoCommit(false);changed=true;active=true;assertGuard(connection,guardId,serverUuid);
            long id;
            try(var statement=connection.createStatement()) {
                if(statement.executeUpdate("INSERT INTO fms_tenant_identity_registry(tenant_code,created_at,retired_at) VALUES ('InstallPreserveActive001','2001-02-03 04:05:06.123456',NULL)",java.sql.Statement.RETURN_GENERATED_KEYS)!=1)
                    throw new SQLException("PUBLIC_FLYWAY_TEST_FACTS_INSERT_FAILED");
                try(var keys=statement.getGeneratedKeys()) {
                    if(!keys.next()||(id=requiredLong(keys,1))<=0||id>=9007199254740992L||keys.next()) throw new SQLException("PUBLIC_FLYWAY_TEST_FACTS_ID_INVALID");
                }
                if(statement.executeUpdate("INSERT INTO tenant(id,tenant_code,tenant_name,short_name,status,create_time,update_time) VALUES ("+id+",'InstallPreserveActive001','公共安装合成企业',NULL,'enabled','2001-02-03 04:05:06.123456','2002-03-04 05:06:07.654321')")!=1
                    ||statement.executeUpdate("INSERT INTO fms_tenant_lifecycle_fence(fence_key,tenant_id,tenant_code,status,updated_at) VALUES ('tenant:InstallPreserveActive001',"+id+",'InstallPreserveActive001','enabled','2002-03-04 05:06:07.654321')")!=1
                    ||statement.executeUpdate("INSERT INTO fms_tenant_code_lock(tenant_code_key,created_at) VALUES ('INSTALLPRESERVEACTIVE001','2000-01-02 03:04:05.654321')")!=1
                    ||statement.executeUpdate("INSERT INTO platform_system_print_template(template_code,template_name,voucher_type,source,is_default,enabled,source_template_code,components_json,layout_json,create_time,update_time) VALUES (' InstallPreservePrint001 ','','SYNTHETIC',NULL,0,1,X'','[]',NULL,'2001-02-03 04:05:06','2002-03-04 05:06:07')")!=1)
                    throw new SQLException("PUBLIC_FLYWAY_TEST_FACTS_INSERT_FAILED");
            }
            assertGuard(connection,guardId,serverUuid);commitAttempted=true;connection.commit();active=false;
        } catch(SQLException failure) {
            primary=failure;if(active&&!commitAttempted)try{connection.rollback();active=false;}catch(SQLException rollback){failure.addSuppressed(rollback);}
            throw failure;
        } finally {
            if(changed&&!active) try{connection.setAutoCommit(true);}catch(SQLException cleanup){
                if(primary!=null)primary.addSuppressed(cleanup);else throw new SQLException("PUBLIC_FLYWAY_TEST_FACTS_SESSION_CLEANUP_FAILED",cleanup);
            }
        }
    }

    static JsonObject seedTestFacts(Connection connection,long guardId,String serverUuid) throws SQLException {
        assertGuard(connection,guardId,serverUuid);
        if (!connection.getAutoCommit()) throw new SQLException("PUBLIC_FLYWAY_TEST_FACTS_TRANSACTION_OWNERSHIP_REQUIRED");
        try (var statement=connection.createStatement();var rows=statement.executeQuery(
            "SELECT (SELECT COUNT(*) FROM finance_test.fms_tenant_identity_registry WHERE tenant_code='InstallPreserveRetired001'),"
            +"(SELECT COUNT(*) FROM finance_test.fms_tenant_code_lock WHERE tenant_code_key='INSTALLPRESERVERETIRED001')")) {
            if (!rows.next() || requiredLong(rows,1)!=0 || requiredLong(rows,2)!=0 || rows.next()) throw new SQLException("PUBLIC_FLYWAY_TEST_FACTS_CONFLICT");
        }
        BigInteger before=testIdentityWatermark(connection),minimum=before.max(new BigInteger("9007199254741999"));
        if (before.compareTo(BigInteger.valueOf(Long.MAX_VALUE-1002))>0) throw new SQLException("PUBLIC_FLYWAY_TEST_FACTS_WATERMARK_INVALID");
        if (before.compareTo(minimum)<0) {
            assertGuard(connection,guardId,serverUuid);
            try (var statement=connection.createStatement()) { statement.execute("ALTER TABLE finance_test.fms_tenant_identity_registry AUTO_INCREMENT = "+minimum); }
            if (testIdentityWatermark(connection).compareTo(minimum)<0) throw new SQLException("PUBLIC_FLYWAY_TEST_FACTS_WATERMARK_FAILED");
        }
        boolean changedAutoCommit=false,active=false,commitAttempted=false;
        SQLException primary=null;long generatedId=0;
        try {
            assertGuard(connection,guardId,serverUuid);
            connection.setAutoCommit(false);changedAutoCommit=true;active=true;
            try (var statement=connection.createStatement()) {
                if (statement.executeUpdate("INSERT INTO finance_test.fms_tenant_identity_registry (tenant_code,created_at,retired_at) VALUES "
                    +"('InstallPreserveRetired001','2001-02-03 04:05:06.123456','2009-10-11 12:13:14.654321')",java.sql.Statement.RETURN_GENERATED_KEYS)!=1)
                    throw new SQLException("PUBLIC_FLYWAY_TEST_FACTS_INSERT_FAILED");
                try (var keys=statement.getGeneratedKeys()) {
                    if (!keys.next()) throw new SQLException("PUBLIC_FLYWAY_TEST_FACTS_ID_INVALID");
                    generatedId=requiredLong(keys,1);
                    if (BigInteger.valueOf(generatedId).compareTo(minimum)<0 || generatedId>Long.MAX_VALUE-1002 || keys.next()) throw new SQLException("PUBLIC_FLYWAY_TEST_FACTS_ID_INVALID");
                }
                if (statement.executeUpdate("INSERT INTO finance_test.fms_tenant_code_lock (tenant_code_key,created_at) VALUES "
                    +"('INSTALLPRESERVERETIRED001','2000-01-02 03:04:05.654321')")!=1) throw new SQLException("PUBLIC_FLYWAY_TEST_FACTS_INSERT_FAILED");
            }
            assertGuard(connection,guardId,serverUuid);
            commitAttempted=true;connection.commit();active=false;
        } catch (SQLException failure) {
            primary=failure;
            if (active && !commitAttempted) {
                try { connection.rollback();active=false; } catch (SQLException rollback) { failure.addSuppressed(rollback); }
            }
            throw failure;
        } finally {
            // 提交或回滚不确定时不切回自动提交，以免隐式提交剩余写入。
            if (changedAutoCommit && !active) {
                try { connection.setAutoCommit(true); }
                catch (SQLException cleanup) {
                    if (primary!=null) primary.addSuppressed(cleanup);
                    else throw new SQLException("PUBLIC_FLYWAY_TEST_FACTS_SESSION_CLEANUP_FAILED",cleanup);
                }
            }
        }
        BigInteger after=testIdentityWatermark(connection);
        BigInteger gap=BigInteger.valueOf(generatedId).add(BigInteger.valueOf(1001));
        if (after.compareTo(before)<0 || after.compareTo(BigInteger.valueOf(generatedId))<=0) throw new SQLException("PUBLIC_FLYWAY_TEST_FACTS_WATERMARK_FAILED");
        if (after.compareTo(gap)<0) {
            assertGuard(connection,guardId,serverUuid);
            try (var statement=connection.createStatement()) { statement.execute("ALTER TABLE finance_test.fms_tenant_identity_registry AUTO_INCREMENT = "+gap); }
            after=testIdentityWatermark(connection);
        }
        if (after.compareTo(gap)<0) throw new SQLException("PUBLIC_FLYWAY_TEST_FACTS_WATERMARK_FAILED");
        assertGuard(connection,guardId,serverUuid);
        JsonObject proof=new JsonObject();proof.addProperty("kind","PublicInstallTestFacts");proof.addProperty("synthetic",true);
        proof.addProperty("generatedId",Long.toString(generatedId));proof.addProperty("watermarkBefore",before.toString());proof.addProperty("watermarkAfter",after.toString());
        proof.addProperty("registryRowsAdded",1);proof.addProperty("codeLockRowsAdded",1);
        proof.addProperty("transactionCommitted",true);proof.addProperty("autoCommitRestored",true);return proof;
    }

    static BigInteger testIdentityWatermark(Connection connection) throws SQLException {
        try (var statement=connection.createStatement();var rows=statement.executeQuery(
            "SELECT AUTO_INCREMENT FROM information_schema.tables WHERE table_schema='finance_test' AND table_name='fms_tenant_identity_registry' AND table_type='BASE TABLE'")) {
            if (!rows.next()) throw new SQLException("PUBLIC_FLYWAY_TEST_FACTS_WATERMARK_INVALID");
            String value=rows.getString(1);
            if (value==null || !value.matches("[1-9][0-9]{0,18}") || rows.next()) throw new SQLException("PUBLIC_FLYWAY_TEST_FACTS_WATERMARK_INVALID");
            BigInteger watermark=new BigInteger(value);
            if (watermark.compareTo(BigInteger.valueOf(Long.MAX_VALUE-1))>0) throw new SQLException("PUBLIC_FLYWAY_TEST_FACTS_WATERMARK_INVALID");
            return watermark;
        }
    }

    static JsonObject sqlErrorMetadata(Throwable failure) {
        JsonObject diagnostic=new JsonObject();
        diagnostic.addProperty("kind","PublicFlywaySqlError");diagnostic.addProperty("sqlError",false);
        diagnostic.addProperty("errorCode",0);diagnostic.addProperty("sqlState","");
        for (int depth=0;failure!=null && depth<32;depth++,failure=failure.getCause()) {
            if (failure instanceof SQLException sql) {
                diagnostic.addProperty("sqlError",true);
                diagnostic.addProperty("errorCode",sql.getErrorCode()>=0 && sql.getErrorCode()<=65535?sql.getErrorCode():0);
                diagnostic.addProperty("sqlState",sql.getSQLState()!=null && sql.getSQLState().matches("[A-Z0-9]{5}")?sql.getSQLState():"");
                break;
            }
        }
        return diagnostic;
    }

    static void recordReadOnlyFailure(JsonObject evidence, Throwable failure) {
        for (int depth=0;failure!=null && depth<32;depth++,failure=failure.getCause()) {
            if (failure instanceof org.flywaydb.core.internal.sqlscript.FlywaySqlScriptException sql
                && sql.getCause() instanceof SQLException cause
                && evidence.get("script").getAsString().equals(sql.getResource().getFilename())
                && evidence.get("expectedStatementLine").getAsInt()==sql.getLineNumber()) {
                String statementSha;
                try { statementSha=hash(sql.getStatement().getBytes(StandardCharsets.UTF_8)); }
                catch (IOException unavailable) { return; }
                evidence.addProperty("statementIndex",1);evidence.addProperty("statementLine",sql.getLineNumber());
                evidence.addProperty("statementSha256",statementSha);
                evidence.addProperty("errorCode",cause.getErrorCode());evidence.addProperty("sqlState",cause.getSQLState());
                return;
            }
        }
    }


    private static boolean noticeHistoryPending(InstallPlan plan) {
        return plan.payload().getAsJsonObject("VersionPlan").getAsJsonArray("pending").contains(new JsonPrimitive("1.23.0"));
    }

    /** 在1.23创建收据前核原事实，软删通知同样参与逐人去重。 */
    private static void checkNoticeHistorySource(Connection connection,InstallPlan plan,long guardId,String uuid) throws SQLException {
        String error="PUBLIC_FLYWAY_NOTICE_SOURCE_INVALID";
        boolean initiallyMissing=plan.payload().getAsJsonArray("InitialMissingPublicTables")
            .contains(new JsonPrimitive("platform_identity_notice"));
        try (var statement=connection.createStatement(); var rows=statement.executeQuery(
                "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='finance_test' "
                    +"AND table_name='platform_identity_notice' AND table_type='BASE TABLE'")) {
            if (!rows.next() || requiredLong(rows,1)!=(initiallyMissing?0:1) || rows.next()
                    || rows.getWarnings()!=null || statement.getWarnings()!=null) throw new SQLException(error);
        }
        if (!initiallyMissing) {
            String sourceSql="SELECT event_key,COALESCE(notice_id>0 AND user_id>0 AND BINARY notice_type=BINARY 'PASSWORD_EXPIRING',0) "
                +"FROM platform_identity_notice";
            try (var statement=connection.createStatement(ResultSet.TYPE_FORWARD_ONLY,ResultSet.CONCUR_READ_ONLY)) {
                statement.setFetchSize(Integer.MIN_VALUE);
                try (var rows=statement.executeQuery(sourceSql)) {
                    while (rows.next()) {
                        String eventKey=rows.getString(1);
                        if (eventKey==null || eventKey.isBlank() || requiredLong(rows,2)!=1) throw new SQLException(error);
                    }
                    if (rows.getWarnings()!=null || statement.getWarnings()!=null) throw new SQLException(error);
                }
            }
            String duplicateSql="SELECT EXISTS(SELECT 1 FROM platform_identity_notice source_notice "
                +"JOIN platform_identity_notice matched_notice "
                +"ON matched_notice.user_id=source_notice.user_id AND matched_notice.notice_id>source_notice.notice_id "
                +"AND BINARY matched_notice.notice_type=BINARY source_notice.notice_type "
                +"AND BINARY matched_notice.event_key=BINARY source_notice.event_key)";
            try (var statement=connection.createStatement(); var rows=statement.executeQuery(duplicateSql)) {
                if (!rows.next() || requiredLong(rows,1)!=0 || rows.next()
                        || rows.getWarnings()!=null || statement.getWarnings()!=null) throw new SQLException(error);
            }
        }
        assertGuard(connection,guardId,uuid);
    }

    /** 仅核已绑定计划本次新增的历史事实和 UNKNOWN 固定行；不改变来源或把历史视为已投递。 */
    static void checkMigratedNoticeAndCoverage(Connection connection,InstallPlan plan,long guardId,String uuid) throws SQLException {
        var pending=plan.payload().getAsJsonObject("VersionPlan").getAsJsonArray("pending");
        var missing=plan.payload().getAsJsonArray("InitialMissingPublicTables");
        assertGuard(connection,guardId,uuid);
        if(noticeHistoryPending(plan)) {
            for(String name:List.of("platform_identity_notice_event_intent","platform_identity_notice_recipient_receipt",
                    "platform_identity_notice_channel_task","platform_identity_notice_delivery_attempt"))
                if(!missing.contains(new JsonPrimitive(name)))throw new SQLException("PUBLIC_FLYWAY_NOTICE_SOURCE_INVALID");
            String sql="SELECT (SELECT COUNT(*) FROM platform_identity_notice),"
                +"(SELECT COUNT(*) FROM platform_identity_notice_event_intent),"
                +"(SELECT COUNT(*) FROM platform_identity_notice_recipient_receipt),"
                +"(SELECT COUNT(*) FROM platform_identity_notice_channel_task),"
                +"(SELECT COUNT(*) FROM platform_identity_notice_delivery_attempt),"
                +"(SELECT COUNT(*) FROM platform_identity_notice n JOIN platform_identity_notice_event_intent i "
                +"ON i.historical_notice_id=n.notice_id JOIN platform_identity_notice_recipient_receipt r "
                +"ON r.intent_id=i.intent_id AND r.notice_id=n.notice_id WHERE BINARY i.source_code=BINARY 'HISTORICAL_NOTICE' "
                +"AND BINARY i.state=BINARY 'HISTORICAL' AND i.revision=1 AND BINARY i.event_key=BINARY n.event_key "
                +"AND BINARY i.notice_type=BINARY n.notice_type AND r.recipient_user_id=n.user_id "
                +"AND BINARY r.event_key=BINARY n.event_key AND BINARY r.notice_type=BINARY n.notice_type "
                +"AND BINARY r.outcome=BINARY 'HISTORICAL_UNKNOWN' "
                +"AND i.owner_id IS NULL AND i.source_object_ref IS NULL AND i.result_revision IS NULL "
                +"AND i.source_proof_ref IS NULL AND i.initiator_kind IS NULL AND i.initiator_id IS NULL "
                +"AND i.trace_ref IS NULL AND i.reason_code IS NULL "
                +"AND r.qualification_ref IS NULL AND r.preference_revision IS NULL AND r.reason_code IS NULL)";
            try(var statement=connection.createStatement();var rows=statement.executeQuery(sql)) {
                if(!rows.next())throw new SQLException("PUBLIC_FLYWAY_NOTICE_SOURCE_INVALID");
                long total=requiredLong(rows,1);
                if(requiredLong(rows,2)!=total || requiredLong(rows,3)!=total || requiredLong(rows,4)!=0
                        || requiredLong(rows,5)!=0 || requiredLong(rows,6)!=total || rows.next() || rows.getWarnings()!=null)
                    throw new SQLException("PUBLIC_FLYWAY_NOTICE_SOURCE_INVALID");
                if(statement.getWarnings()!=null)throw new SQLException("PUBLIC_FLYWAY_NOTICE_SOURCE_INVALID");
            }
        }
        if(pending.contains(new JsonPrimitive("1.26.0"))) {
            if(!missing.contains(new JsonPrimitive("global_login_identity_coverage")))throw new SQLException("PUBLIC_FLYWAY_COVERAGE_SOURCE_INVALID");
            try(var statement=connection.createStatement();var rows=statement.executeQuery(
                "SELECT COUNT(*),COALESCE(SUM(id=1 AND BINARY coverage_state=BINARY 'UNKNOWN' AND generation=0 "
                +"AND writer_contract IS NULL AND source_batch_digest IS NULL),0) FROM global_login_identity_coverage")) {
                if(!rows.next() || requiredLong(rows,1)!=1 || requiredLong(rows,2)!=1 || rows.next()
                        || rows.getWarnings()!=null || statement.getWarnings()!=null)throw new SQLException("PUBLIC_FLYWAY_COVERAGE_SOURCE_INVALID");
            }
        }
        if(pending.contains(new JsonPrimitive("1.29.0"))) {
            for(String table:List.of("identity_password_recovery_request","identity_password_recovery_verification")) {
                if(!missing.contains(new JsonPrimitive(table)))throw new SQLException("PUBLIC_FLYWAY_RECOVERY_SOURCE_INVALID");
                try(var statement=connection.createStatement();var rows=statement.executeQuery("SELECT COUNT(*) FROM `"+table+"`")) {
                    if(!rows.next() || requiredLong(rows,1)!=0 || rows.next() || rows.getWarnings()!=null
                            || statement.getWarnings()!=null)throw new SQLException("PUBLIC_FLYWAY_RECOVERY_SOURCE_INVALID");
                }
            }
        }
        assertGuard(connection,guardId,uuid);
    }

    /** 仅在同一受控迁移进程内比较原尝试完整字段；校验材料和中间摘要不进入回执或日志。 */
    private record AttemptKeep(long rows,byte[] digest) {}
    private static AttemptKeep attemptKeep(Connection connection,InstallPlan plan,long guardId,String uuid,boolean after,boolean completed)
            throws SQLException,IOException {
        assertGuard(connection,guardId,uuid);
        var pending=plan.payload().getAsJsonObject("VersionPlan").getAsJsonArray("pending");
        boolean initiallyMissing=plan.payload().getAsJsonArray("InitialMissingPublicTables")
            .contains(new JsonPrimitive("wecom_login_attempt"));
        boolean exists;
        try(var statement=connection.createStatement();var rows=statement.executeQuery(
                "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='finance_test' "
                    +"AND table_name='wecom_login_attempt' AND table_type='BASE TABLE'")) {
            if(!rows.next())throw new SQLException("PUBLIC_FLYWAY_ATTEMPT_PRESERVATION_FAILED");
            long count=requiredLong(rows,1);if(count<0 || count>1 || rows.next())throw new SQLException("PUBLIC_FLYWAY_ATTEMPT_PRESERVATION_FAILED");
            exists=count==1;
        }
        if(!after && exists==initiallyMissing || after && !exists && (!initiallyMissing || completed))
            throw new SQLException("PUBLIC_FLYWAY_ATTEMPT_PRESERVATION_FAILED");
        var fields=new ArrayList<>(List.of("id","tenant_id","entry_reference","application_reference","callback_reference",
            "config_revision","purpose","state_verifier","issued_at","expires_at","state","revision","consumed_at","create_time","update_time"));
        if(!pending.contains(new JsonPrimitive("1.15.0")))fields.addAll(List.of("qualification_format","public_qualification_epoch",
            "public_qualification_seq","tenant_qualification_epoch","tenant_qualification_seq"));
        if(!pending.contains(new JsonPrimitive("1.25.0")))fields.add("source_identity_epoch");
        AttemptKeep data=digestFixedFields(connection,"wecom_login_attempt",fields,"id",exists && !(after && initiallyMissing));
        if(after && exists) {
            if(pending.contains(new JsonPrimitive("1.25.0"))) {
                long epochColumns;
                try(var statement=connection.createStatement();var rows=statement.executeQuery(
                        "SELECT COUNT(*) FROM information_schema.columns WHERE table_schema='finance_test' "
                        +"AND table_name='wecom_login_attempt' AND column_name='source_identity_epoch'")) {
                    if(!rows.next())throw new SQLException("PUBLIC_FLYWAY_ATTEMPT_PRESERVATION_FAILED");
                    epochColumns=requiredLong(rows,1);
                    if(epochColumns<0 || epochColumns>1 || completed && epochColumns!=1 || rows.next())
                        throw new SQLException("PUBLIC_FLYWAY_ATTEMPT_PRESERVATION_FAILED");
                }
                if(epochColumns==1)try(var statement=connection.createStatement();var rows=statement.executeQuery(
                        "SELECT COUNT(*) FROM `wecom_login_attempt` WHERE source_identity_epoch IS NOT NULL")) {
                    if(!rows.next() || requiredLong(rows,1)!=0 || rows.next())throw new SQLException("PUBLIC_FLYWAY_ATTEMPT_PRESERVATION_FAILED");
                }
            }
            long added;
            try(var statement=connection.createStatement();var rows=statement.executeQuery(
                    "SELECT COUNT(*) FROM information_schema.columns WHERE table_schema='finance_test' AND table_name='wecom_login_attempt' "
                    +"AND column_name IN ('recovery_request_id','recovery_request_revision','recovery_target_user_id',"
                    +"'first_verification_state','first_verification_window_started_at_iso','first_verification_window_revision')")) {
                if(!rows.next())throw new SQLException("PUBLIC_FLYWAY_ATTEMPT_PRESERVATION_FAILED");
                added=requiredLong(rows,1);
                if((added!=0 && added!=6) || completed && pending.contains(new JsonPrimitive("1.30.0")) && added!=6 || rows.next())
                    throw new SQLException("PUBLIC_FLYWAY_ATTEMPT_PRESERVATION_FAILED");
            }
            if(added==6)try(var statement=connection.createStatement();var rows=statement.executeQuery(
                    "SELECT COUNT(*) FROM `wecom_login_attempt` WHERE recovery_request_id IS NOT NULL "
                    +"OR recovery_request_revision IS NOT NULL OR recovery_target_user_id IS NOT NULL "
                    +"OR first_verification_state IS NOT NULL OR first_verification_window_started_at_iso IS NOT NULL "
                    +"OR first_verification_window_revision IS NOT NULL")) {
                if(!rows.next() || requiredLong(rows,1)!=0 || rows.next() || rows.getWarnings()!=null
                        || statement.getWarnings()!=null)throw new SQLException("PUBLIC_FLYWAY_ATTEMPT_PRESERVATION_FAILED");
            }
            if(initiallyMissing) {
                try(var statement=connection.createStatement();var rows=statement.executeQuery("SELECT COUNT(*) FROM `wecom_login_attempt`")) {
                    if(!rows.next() || requiredLong(rows,1)!=0 || rows.next())throw new SQLException("PUBLIC_FLYWAY_ATTEMPT_PRESERVATION_FAILED");
                }
            }
        }
        assertGuard(connection,guardId,uuid);return data;
    }

    private static AttemptKeep sessionKeep(Connection connection,InstallPlan plan,long guardId,String uuid,boolean after,boolean completed)
            throws SQLException,IOException {
        assertGuard(connection,guardId,uuid);
        boolean initiallyMissing=plan.payload().getAsJsonArray("InitialMissingPublicTables")
            .contains(new JsonPrimitive("wecom_login_session"));
        boolean exists;
        try(var statement=connection.createStatement();var rows=statement.executeQuery(
                "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='finance_test' "
                +"AND table_name='wecom_login_session' AND table_type='BASE TABLE'")) {
            if(!rows.next())throw new SQLException("PUBLIC_FLYWAY_SESSION_PRESERVATION_FAILED");
            long count=requiredLong(rows,1);
            if(count<0 || count>1 || rows.next())throw new SQLException("PUBLIC_FLYWAY_SESSION_PRESERVATION_FAILED");
            exists=count==1;
        }
        if(!after && exists==initiallyMissing || after && !exists && (!initiallyMissing || completed))
            throw new SQLException("PUBLIC_FLYWAY_SESSION_PRESERVATION_FAILED");
        var fields=List.of("session_id","origin_attempt_id","user_id","tenant_id","entry_reference","application_reference",
            "config_revision","jwt_expires_hours","refresh_expires_days","idle_timeout_hours","password_changed_at_raw",
            "issued_at","access_issued_at","access_expires_at","refresh_expires_at","last_activity_at","state","revision","create_time","update_time");
        AttemptKeep data=digestFixedFields(connection,"wecom_login_session",fields,"session_id",exists && !(after && initiallyMissing));
        if(after && exists) {
            long added;
            try(var statement=connection.createStatement();var rows=statement.executeQuery(
                    "SELECT COUNT(*) FROM information_schema.columns WHERE table_schema='finance_test' "
                    +"AND table_name='wecom_login_session' AND column_name IN ('source_corp_id','source_agent_id','source_identity_epoch')")) {
                if(!rows.next())throw new SQLException("PUBLIC_FLYWAY_SESSION_PRESERVATION_FAILED");
                added=requiredLong(rows,1);
                if((added!=0 && added!=3) || completed && added!=3 || rows.next())throw new SQLException("PUBLIC_FLYWAY_SESSION_PRESERVATION_FAILED");
            }
            if(added==3)try(var statement=connection.createStatement();var rows=statement.executeQuery(
                    "SELECT COUNT(*) FROM `wecom_login_session` WHERE source_corp_id IS NOT NULL "
                    +"OR source_agent_id IS NOT NULL OR source_identity_epoch IS NOT NULL")) {
                if(!rows.next() || requiredLong(rows,1)!=0 || rows.next() || rows.getWarnings()!=null
                        || statement.getWarnings()!=null)throw new SQLException("PUBLIC_FLYWAY_SESSION_PRESERVATION_FAILED");
            }
            if(initiallyMissing)try(var statement=connection.createStatement();var rows=statement.executeQuery("SELECT COUNT(*) FROM `wecom_login_session`")) {
                if(!rows.next() || requiredLong(rows,1)!=0 || rows.next())throw new SQLException("PUBLIC_FLYWAY_SESSION_PRESERVATION_FAILED");
            }
        }
        assertGuard(connection,guardId,uuid);return data;
    }

    /** 列名仅来自本类固定清单；摘要仅在当前Java进程持有。 */
    private static AttemptKeep lockStateDigest(Connection connection, boolean tableExists) throws SQLException,IOException {
        return digestFixedFields(connection,"platform_identity_user",List.of("user_id","login_fail_count","locked_until_iso"),
            "user_id",tableExists);
    }

    private static void verifyMigratedLocks(Connection connection, AttemptKeep before) throws SQLException,IOException {
        AttemptKeep after = lockStateDigest(connection,true);
        String error = "PUBLIC_FLYWAY_LOGIN_LOCK_PRESERVATION_FAILED";
        if (before == null || before.rows() != after.rows() || !MessageDigest.isEqual(before.digest(),after.digest()))
            throw new SQLException(error);
        try (var statement = connection.createStatement(); var rows = statement.executeQuery(
                "SELECT COUNT(*) FROM platform_identity_user WHERE login_lock_revision IS NULL OR login_lock_revision <> 1")) {
            if (!rows.next() || requiredLong(rows,1) != 0 || rows.next() || rows.getWarnings() != null
                    || statement.getWarnings() != null) throw new SQLException(error);
        }
    }

    private static AttemptKeep digestFixedFields(Connection connection,String table,List<String> fields,String key,boolean read)
            throws SQLException,IOException {
        if(!("wecom_login_attempt".equals(table) && "id".equals(key)
                || "wecom_login_session".equals(table) && "session_id".equals(key)
                || "platform_identity_user".equals(table) && "user_id".equals(key)
                    && fields.equals(List.of("user_id","login_fail_count","locked_until_iso")))
                || fields.stream().anyMatch(name -> !name.matches("[a-z][a-z0-9_]*")))
            throw new SQLException("PUBLIC_FLYWAY_ATTEMPT_PRESERVATION_FAILED");
        MessageDigest total;
        try {total=MessageDigest.getInstance("SHA-256");}
        catch(java.security.NoSuchAlgorithmException failure){throw new SQLException("PUBLIC_FLYWAY_ATTEMPT_PRESERVATION_FAILED");}
        long count=0;
        if(read) {
            String projection=fields.stream().map(name -> "`"+name+"`").collect(java.util.stream.Collectors.joining(","));
            try(var statement=connection.createStatement();var rows=statement.executeQuery("SELECT "+projection+" FROM `"+table+"` ORDER BY `"+key+"`")) {
                byte[] buffer=new byte[8192];
                try {
                    while(rows.next()) {
                        if(count==Long.MAX_VALUE)throw new SQLException("PUBLIC_FLYWAY_ATTEMPT_PRESERVATION_FAILED");
                        for(int i=1;i<=fields.size();i++) {
                            try(var value=rows.getBinaryStream(i)) {
                                if(value==null) {total.update((byte)0);continue;}
                                total.update((byte)1);long length=0;MessageDigest field;
                                try {field=MessageDigest.getInstance("SHA-256");}
                                catch(java.security.NoSuchAlgorithmException failure){throw new SQLException("PUBLIC_FLYWAY_ATTEMPT_PRESERVATION_FAILED");}
                                int n;while((n=value.read(buffer))!=-1) {if(n==0)continue;length=Math.addExact(length,n);field.update(buffer,0,n);}
                                total.update(java.nio.ByteBuffer.allocate(Long.BYTES).putLong(length).array());total.update(field.digest());
                            }
                        }
                        count++;
                    }
                } finally {java.util.Arrays.fill(buffer,(byte)0);}
                if(rows.getWarnings()!=null || statement.getWarnings()!=null)throw new SQLException("PUBLIC_FLYWAY_ATTEMPT_PRESERVATION_FAILED");
            } catch(ArithmeticException failure) {throw new SQLException("PUBLIC_FLYWAY_ATTEMPT_PRESERVATION_FAILED");}
        }
        return new AttemptKeep(count,total.digest());
    }

    static boolean current13ReadOnlyFailureStart(JsonObject payload) throws SQLException {
        JsonObject versions=payload.getAsJsonObject("VersionPlan");JsonArray applied=versions.getAsJsonArray("applied"),pending=versions.getAsJsonArray("pending");
        int sqlRows=0,baselines=0;
        for(JsonElement value:payload.getAsJsonArray("History")) {
            JsonObject row=value.getAsJsonObject();String type=row.get("type").getAsString();
            if("SQL".equals(type)) {
                sqlRows++;if(!("1."+sqlRows+".0").equals(row.get("version").getAsString())) throw new SQLException("PUBLIC_FLYWAY_TEST_START_REQUIRED");
            } else if("BASELINE".equals(type)) baselines++;
            else throw new SQLException("PUBLIC_FLYWAY_TEST_START_REQUIRED");
        }
        if(pending.size()==0||!pending.contains(new JsonPrimitive("1.5.0"))) throw new SQLException("PUBLIC_FLYWAY_TEST_START_REQUIRED");
        if(sqlRows==1&&JsonParser.parseString("[\"1.1.0\"]").equals(applied)&&"1.2.0".equals(pending.get(0).getAsString()))return false;
        if(sqlRows==3&&baselines==1&&new JsonPrimitive(true).equals(versions.get("baseline"))
            &&JsonParser.parseString("[\"1.1.0\",\"1.2.0\",\"1.3.0\"]").equals(applied)
            &&"1.4.0".equals(pending.get(0).getAsString())&&payload.getAsJsonArray("InitialMissingPublicTables").size()==0)return true;
        throw new SQLException("PUBLIC_FLYWAY_TEST_START_REQUIRED");
    }

    static Callback readOnlyFailureV15(Callback guard, JsonObject evidence, int expectedV12Checksum) {
        return readOnlyFailureV15(guard,evidence,expectedV12Checksum,false);
    }

    static Callback readOnlyFailureV15(Callback guard, JsonObject evidence, int expectedV12Checksum,boolean current13Start) {
        return new Callback() {
            Connection armedConnection;
            long connectionId;
            {
                evidence.addProperty("kind","ReadOnlyFailureV15");
                evidence.addProperty("attempted",false); evidence.addProperty("armed",false); evidence.addProperty("cleanupVerified",false);
            }
            private boolean target(org.flywaydb.core.api.callback.Context context) {
                return context != null && context.getMigrationInfo() != null
                    && MigrationVersion.fromVersion("1.5").equals(context.getMigrationInfo().getVersion());
            }
            public boolean supports(org.flywaydb.core.api.callback.Event event, org.flywaydb.core.api.callback.Context context) {
                return guard.supports(event,context) || target(context) && event == org.flywaydb.core.api.callback.Event.AFTER_EACH_MIGRATE_ERROR;
            }
            public boolean canHandleInTransaction(org.flywaydb.core.api.callback.Event event, org.flywaydb.core.api.callback.Context context) {
                return !guard.supports(event,context) || guard.canHandleInTransaction(event,context);
            }
            public String getCallbackName() { return "public_install_test_readonly_v15"; }
            private long[] session(Connection connection) throws SQLException {
                try (var statement=connection.createStatement();var rows=statement.executeQuery("SELECT CONNECTION_ID(),@@SESSION.transaction_read_only")) {
                    if (!rows.next()) throw new SQLException("PUBLIC_FLYWAY_TEST_SESSION_INVALID");
                    long id=requiredLong(rows,1),readOnly=requiredLong(rows,2);
                    if (id<=0 || readOnly<0 || readOnly>1 || rows.next()) throw new SQLException("PUBLIC_FLYWAY_TEST_SESSION_INVALID");
                    return new long[]{id,readOnly};
                }
            }
            private void cleanup(Connection connection) throws SQLException {
                if (evidence.get("cleanupVerified").getAsBoolean()) return;
                if (connection != armedConnection || session(connection)[0]!=connectionId) throw new SQLException("PUBLIC_FLYWAY_TEST_SESSION_CHANGED");
                try (var statement=connection.createStatement()) { statement.execute("SET SESSION transaction_read_only=0"); }
                long[] restored=session(connection);
                if (restored[0]!=connectionId || restored[1]!=0) throw new SQLException("PUBLIC_FLYWAY_TEST_CLEANUP_FAILED");
                evidence.addProperty("readOnlyAfterCleanup",0); evidence.addProperty("cleanupVerified",true);
            }
            public void handle(org.flywaydb.core.api.callback.Event event, org.flywaydb.core.api.callback.Context context) {
                if (guard.supports(event,context)) guard.handle(event,context);
                if (!target(context)) return;
                Connection connection=context.getConnection();
                try {
                    if (event == org.flywaydb.core.api.callback.Event.BEFORE_EACH_MIGRATE) {
                        if (evidence.get("attempted").getAsBoolean()) throw new SQLException("PUBLIC_FLYWAY_TEST_RETRY_FORBIDDEN");
                        long[] initial=session(connection);
                        if (initial[1]!=0) throw new SQLException("PUBLIC_FLYWAY_TEST_SESSION_INVALID");
                        String sql="SELECT (SELECT COUNT(*) FROM information_schema.columns WHERE table_schema='finance_test' AND table_name='tenant'),"
                            +"(SELECT COUNT(*) FROM information_schema.columns WHERE table_schema='finance_test' AND table_name='tenant' AND column_name IN ('accounting_standard','carry_forward_method','config_json','initialization_json')),"
                            +"(SELECT COUNT(*) FROM finance_test.tenant),(SELECT COUNT(*) FROM finance_test.flyway_schema_history WHERE version IN ('1.2','1.2.0') AND type='SQL' AND success=1 AND checksum="+expectedV12Checksum+")";
                        try (var statement=connection.createStatement();var rows=statement.executeQuery(sql)) {
                            if (!rows.next() || requiredLong(rows,1)!=7 || requiredLong(rows,2)!=0 || (current13Start?requiredLong(rows,3)<=0:requiredLong(rows,3)!=0) || requiredLong(rows,4)!=1 || rows.next())
                                throw new SQLException(current13Start?"PUBLIC_FLYWAY_TEST_CURRENT13_START_UNPROVEN":"PUBLIC_FLYWAY_TEST_LEGACY_TRANSITION_UNPROVEN");
                        }
                        armedConnection=connection;connectionId=initial[0];evidence.addProperty("connectionId",connectionId);
                        evidence.addProperty("legacyTransitionVerified",!current13Start);
                        if(current13Start)evidence.addProperty("current13StartVerified",true);
                        evidence.addProperty("readOnlyBefore",0);evidence.addProperty("attempted",true);
                        try (var statement=connection.createStatement()) { statement.execute("SET SESSION transaction_read_only=1"); }
                        long[] armed=session(connection);
                        if (armed[0]!=connectionId || armed[1]!=1) throw new SQLException("PUBLIC_FLYWAY_TEST_ARM_FAILED");
                        evidence.addProperty("readOnlyAfterArm",1); evidence.addProperty("armed",true);
                    } else if (event == org.flywaydb.core.api.callback.Event.AFTER_EACH_MIGRATE_ERROR
                        || event == org.flywaydb.core.api.callback.Event.AFTER_EACH_MIGRATE) {
                        if (!evidence.get("armed").getAsBoolean()) throw new SQLException("PUBLIC_FLYWAY_TEST_NOT_ARMED");
                        cleanup(connection);
                        if (event == org.flywaydb.core.api.callback.Event.AFTER_EACH_MIGRATE) throw new SQLException("PUBLIC_FLYWAY_TEST_DDL_NOT_REJECTED");
                    }
                } catch (SQLException failure) {
                    if (event == org.flywaydb.core.api.callback.Event.BEFORE_EACH_MIGRATE
                        && armedConnection != null && !evidence.get("cleanupVerified").getAsBoolean()) {
                        try { cleanup(armedConnection); } catch (SQLException cleanupFailure) { failure.addSuppressed(cleanupFailure); }
                    }
                    throw new org.flywaydb.core.api.FlywayException(failure.getMessage(),failure);
                }
            }
        };
    }

    /** 只读非凭据控制字段；数据库返回逐行SHA，不导出原身份、编码或时刻。 */
    static JsonObject preservationFacts(Connection connection) throws SQLException {
        return preservationFacts(connection, new String[][] {
            {"tenant","id,tenant_code,tenant_name,short_name,status,DATE_FORMAT(create_time,'%Y-%m-%dT%H:%i:%s.%f'),DATE_FORMAT(update_time,'%Y-%m-%dT%H:%i:%s.%f')","id"},
            {"fms_tenant_identity_registry","tenant_id,tenant_code,DATE_FORMAT(created_at,'%Y-%m-%dT%H:%i:%s.%f'),DATE_FORMAT(retired_at,'%Y-%m-%dT%H:%i:%s.%f')","tenant_id"},
            {"fms_tenant_lifecycle_fence","fence_key,tenant_id,tenant_code,status,DATE_FORMAT(updated_at,'%Y-%m-%dT%H:%i:%s.%f')","BINARY fence_key"},
            {"fms_tenant_code_lock","tenant_code_key,DATE_FORMAT(created_at,'%Y-%m-%dT%H:%i:%s.%f')","BINARY tenant_code_key"},
            {"cross_tenant_assignment",CROSS_ASSIGNMENT_ORIGINAL,"authorization_id,user_id"},
            {"cross_tenant_authorization",CROSS_RELATION_ORIGINAL,"id"}
        });
    }

    /** 历史收据引用原通知，升级前后核原行及原自增水位，只取数据库计算的摘要。 */
    private static JsonObject noticeSourceFact(Connection connection) throws SQLException {
        String table = "platform_identity_notice";
        String fields = "notice_id,user_id,SHA2(BINARY event_key,256),notice_type,SHA2(BINARY title,256),"
            + "SHA2(BINARY content,256),SHA2(BINARY target_path,256),is_read,read_at_iso,is_deleted,deleted_at_iso,"
            + "occurred_at_iso,DATE_FORMAT(create_time,'%Y-%m-%dT%H:%i:%s.%f'),"
            + "DATE_FORMAT(update_time,'%Y-%m-%dT%H:%i:%s.%f')";
        var fact = preservationFacts(connection, new String[][] {{table, fields, "notice_id"}})
            .getAsJsonObject("tables").getAsJsonObject(table);
        if (!fact.get("present").getAsBoolean() || fact.get("autoIncrement").isJsonNull()) {
            throw new SQLException("PUBLIC_FLYWAY_NOTICE_SOURCE_INVALID");
        }
        return fact;
    }

    private static JsonObject preservationFacts(Connection connection, String[][] projections) throws SQLException {
        JsonObject tables = new JsonObject();
        for (String[] projection : projections) {
            JsonObject fact = new JsonObject();
            boolean present;
            String watermark = null;
            long autoColumns = -1;
            String metadataSql =
                "SELECT auto_increment,(SELECT CASE WHEN COUNT(*)=0 THEN -1 ELSE SUM(LOCATE('auto_increment',LOWER(c.extra))>0) END FROM information_schema.columns c WHERE c.table_schema='finance_test' AND c.table_name='" + projection[0]
                    + "') FROM information_schema.tables WHERE table_schema='finance_test' AND table_name='" + projection[0] + "' AND table_type='BASE TABLE'";
            try (var statement = connection.createStatement(); var rows = statement.executeQuery(metadataSql)) {
                present = rows.next();
                if (present) {
                    watermark = rows.getString(1);
                    if (watermark != null && (!watermark.matches("[1-9][0-9]{0,19}") || new java.math.BigInteger(watermark).bitLength() > 64))
                        throw new SQLException("PUBLIC_FLYWAY_FACTS_INVALID");
                    autoColumns=requiredLong(rows,2);
                    if (autoColumns<0 || autoColumns>1) throw new SQLException("PUBLIC_FLYWAY_FACTS_INVALID");
                    if (autoColumns==0) watermark=null;
                    if (rows.next()) throw new SQLException("PUBLIC_FLYWAY_FACTS_INVALID");
                }
            }
            MessageDigest digest;
            try { digest = MessageDigest.getInstance("SHA-256"); }
            catch (java.security.NoSuchAlgorithmException failure) { throw new SQLException("PUBLIC_FLYWAY_FACTS_INVALID"); }
            long count = 0;
            if (present) {
                String sql = "SELECT SHA2(CONVERT(JSON_ARRAY(" + projection[1] + ") USING utf8mb4),256) FROM `finance_test`.`" + projection[0] + "` ORDER BY " + projection[2];
                try (var statement = connection.createStatement(); var rows = statement.executeQuery(sql)) {
                    while (rows.next()) {
                        String row = rows.getString(1);
                        if (row == null || !row.matches("[0-9a-fA-F]{64}") || count == Long.MAX_VALUE) throw new SQLException("PUBLIC_FLYWAY_FACTS_INVALID");
                        digest.update(row.toUpperCase(java.util.Locale.ROOT).getBytes(StandardCharsets.US_ASCII));
                        digest.update((byte)'\n'); count++;
                    }
                }
            }
            // 原投影读取打开冷表后仅重采一次真实水位，仍未知或声明变化即拒绝。
            if (present && autoColumns==1 && watermark==null) {
                try (var statement = connection.createStatement(); var rows = statement.executeQuery(metadataSql)) {
                    if (!rows.next()) throw new SQLException("PUBLIC_FLYWAY_FACTS_INVALID");
                    String refreshed = rows.getString(1);
                    if (requiredLong(rows,2)!=autoColumns || refreshed==null
                        || !refreshed.matches("[1-9][0-9]{0,19}") || new java.math.BigInteger(refreshed).bitLength()>64
                        || rows.next()) throw new SQLException("PUBLIC_FLYWAY_FACTS_INVALID");
                    watermark=refreshed;
                }
            }
            fact.addProperty("present",present); fact.addProperty("rows",count);
            fact.addProperty("sha256",java.util.HexFormat.of().withUpperCase().formatHex(digest.digest()));
            if (watermark == null) fact.add("autoIncrement",JsonNull.INSTANCE); else fact.addProperty("autoIncrement",watermark);
            tables.add(projection[0],fact);
        }
        JsonObject result = new JsonObject(); result.addProperty("schemaVersion",1); result.add("tables",tables); return result;
    }

    static void assertControlFacts(Connection connection, JsonObject facts) throws IOException, SQLException {
        JsonObject tables=facts.getAsJsonObject("tables");boolean missing=false,nonempty=false;
        for(String table:List.of("fms_tenant_identity_registry","fms_tenant_lifecycle_fence","fms_tenant_code_lock")) {
            JsonObject state=tables.getAsJsonObject(table);
            missing|=!state.get("present").getAsBoolean();nonempty|=state.get("rows").getAsLong()!=0;
        }
        if(missing) {
            if(nonempty)throw new SQLException("PUBLIC_FLYWAY_BUSINESS_FACTS_INVALID");
            return;
        }
        String source=Files.readString(projectPath(CONTROL_MAPPER),StandardCharsets.UTF_8);
        for(String method:List.of("countInvalidHistoricalCodes","countInvalidStableKeys","countInvalidBindings",
                "countDuplicateBindings","countOrphanActiveIdentities","countDuplicateActiveCodes","countMissingCodeLocks")) {
            var match=java.util.regex.Pattern.compile("\\bInteger\\s+"+method+"\\s*\\(\\s*\\)").matcher(source);
            if(!match.find())throw new SQLException("PUBLIC_FLYWAY_BUSINESS_FACTS_INVALID");
            int start=source.lastIndexOf("@Select(\"\"\"",match.start());
            int end=start<0?-1:source.indexOf("\"\"\")",start+11);
            if(start<0||end<0||end>match.start())throw new SQLException("PUBLIC_FLYWAY_BUSINESS_FACTS_INVALID");
            String sql=source.substring(start+11,end).strip();
            if(!sql.startsWith("SELECT COUNT(*)")||sql.contains(";"))throw new SQLException("PUBLIC_FLYWAY_BUSINESS_FACTS_INVALID");
            try(var statement=connection.createStatement();var rows=statement.executeQuery(sql)) {
                if(!rows.next()||rows.getLong(1)!=0||rows.wasNull()||rows.next())throw new SQLException("PUBLIC_FLYWAY_BUSINESS_FACTS_INVALID");
            }
        }
    }

    static void assertHistoryShape(Connection connection, boolean newlyCreated) throws SQLException {
        String charset;
        String collation;
        String target = "table_schema='finance_test' AND table_name='flyway_schema_history'";
        String grantee = "CONCAT(QUOTE(SUBSTRING_INDEX(CURRENT_USER(),'@',1)),'@',QUOTE(SUBSTRING_INDEX(CURRENT_USER(),'@',-1)))";
        String tableSql = "SELECT t.engine,t.table_type,t.table_collation,c.character_set_name,s.default_collation_name,"
            + "(SELECT COUNT(*) FROM information_schema.columns WHERE " + target + "),"
            + "(SELECT COUNT(*) FROM information_schema.statistics WHERE " + target + "),"
            + "(SELECT COUNT(*) FROM information_schema.key_column_usage WHERE (" + target + " AND referenced_table_name IS NOT NULL) OR (referenced_table_schema='finance_test' AND referenced_table_name='flyway_schema_history')),"
            + "(SELECT COUNT(*) FROM information_schema.triggers WHERE event_object_schema='finance_test' AND event_object_table='flyway_schema_history'),"
            + "(SELECT COUNT(*) FROM information_schema.partitions WHERE " + target + " AND partition_name IS NOT NULL),"
            + "(SELECT COUNT(DISTINCT privilege_type) FROM information_schema.user_privileges WHERE BINARY grantee=BINARY " + grantee + " AND privilege_type IN ('SELECT','TRIGGER'))"
            + " FROM information_schema.tables t JOIN information_schema.collations c ON c.collation_name=t.table_collation"
            + " JOIN information_schema.schemata s ON s.schema_name=t.table_schema WHERE t.table_schema='finance_test' AND t.table_name='flyway_schema_history'";
        try (var statement = connection.createStatement(); var rows = statement.executeQuery(tableSql)) {
            if (!rows.next() || !"InnoDB".equals(rows.getString(1)) || !"BASE TABLE".equals(rows.getString(2))) throw historyShapeMismatch();
            collation = rows.getString(3);
            charset = rows.getString(4);
            if (collation == null || charset == null || (newlyCreated && !collation.equals(rows.getString(5)))
                || requiredLong(rows, 6) != 10 || requiredLong(rows, 7) != 2 || requiredLong(rows, 8) != 0
                || requiredLong(rows, 9) != 0 || requiredLong(rows, 10) != 0 || requiredLong(rows, 11) != 2 || rows.next()) throw historyShapeMismatch();
        }
        String[] names = {"installed_rank","version","description","type","script","checksum","installed_by","installed_on","execution_time","success"};
        String[] types = {"int","varchar(50)","varchar(200)","varchar(20)","varchar(1000)","int","varchar(100)","timestamp","int","tinyint(1)"};
        String columnSql = "SELECT column_name,ordinal_position,CASE WHEN data_type IN ('int','varchar','timestamp','tinyint') THEN column_type ELSE '[UNSUPPORTED]' END,is_nullable,"
            + "CASE WHEN column_default IS NULL THEN 'NULL' WHEN LOWER(column_default) IN ('current_timestamp','current_timestamp()','current_timestamp(0)') THEN 'CLOCK' ELSE 'OTHER' END,"
            + "character_set_name,collation_name,extra,datetime_precision,(generation_expression='') FROM information_schema.columns WHERE " + target + " ORDER BY ordinal_position";
        try (var statement = connection.createStatement(); var rows = statement.executeQuery(columnSql)) {
            for (int i = 0; i < names.length; i++) {
                if (!rows.next()) throw historyShapeMismatch();
                String type = rows.getString(3);
                if (type != null) type = type.replaceFirst("^int\\([0-9]+\\)$", "int").replace("timestamp(0)", "timestamp");
                boolean text = types[i].startsWith("varchar");
                String extra = rows.getString(8);
                long precision = rows.getLong(9);
                boolean precisionNull = rows.wasNull();
                if (!names[i].equals(rows.getString(1)) || requiredLong(rows, 2) != i + 1 || !types[i].equals(type)
                    || !(i == 1 || i == 5 ? "YES" : "NO").equals(rows.getString(4)) || !(i == 7 ? "CLOCK" : "NULL").equals(rows.getString(5))
                    || !java.util.Objects.equals(text ? charset : null, rows.getString(6)) || !java.util.Objects.equals(text ? collation : null, rows.getString(7))
                    || !("".equals(extra) || (i == 7 && "DEFAULT_GENERATED".equalsIgnoreCase(extra)))
                    || (i == 7 ? precisionNull || precision != 0 : !precisionNull) || requiredLong(rows, 10) != 1) throw historyShapeMismatch();
            }
            if (rows.next()) throw historyShapeMismatch();
        }
        String indexSql = "SELECT (index_name='PRIMARY'),non_unique,seq_in_index,column_name,(sub_part IS NULL),collation,index_type,is_visible FROM information_schema.statistics WHERE "
            + target + " ORDER BY (index_name='PRIMARY') DESC,index_name,seq_in_index";
        try (var statement = connection.createStatement(); var rows = statement.executeQuery(indexSql)) {
            for (int i = 0; i < 2; i++) {
                if (!rows.next() || requiredLong(rows, 1) != (i == 0 ? 1 : 0) || requiredLong(rows, 2) != i || requiredLong(rows, 3) != 1
                    || !(i == 0 ? "installed_rank" : "success").equals(rows.getString(4)) || requiredLong(rows, 5) != 1
                    || !"A".equals(rows.getString(6)) || !"BTREE".equals(rows.getString(7)) || !"YES".equals(rows.getString(8))) throw historyShapeMismatch();
            }
            if (rows.next()) throw historyShapeMismatch();
        }
    }

    private static SQLException historyShapeMismatch() { return new SQLException("PUBLIC_FLYWAY_HISTORY_SHAPE_MISMATCH"); }

    static void prepareHistory(SchemaHistory history, Connection connection, long guardId, String serverUuid) throws SQLException {
        assertGuard(connection, guardId, serverUuid);
        boolean existed = history.exists();
        if (existed) assertHistoryShape(connection, false);
        bootstrapHistory(history);
        assertGuard(connection, guardId, serverUuid);
        // 原生建表与建索引并非原子操作，exists不能证明整段DDL成功。
        assertHistoryShape(connection, !existed);
    }

    static MigrateResult runMigration(Flyway flyway, JsonArray starting, JsonArray migrations, Runnable prepareHistory) throws SQLException {
        if (flyway == null || prepareHistory == null || !supportedPublicChain(migrations)) throw new SQLException("PUBLIC_FLYWAY_EXECUTION_INPUT_INVALID");
        MigrationVersion configuredTarget=flyway.getConfiguration().getTarget();
        int target=MigrationVersion.fromVersion("1.1").equals(configuredTarget)?1:MigrationVersion.fromVersion("1.3").equals(configuredTarget)?3:
            MigrationVersion.fromVersion("1."+migrations.size()).equals(configuredTarget)?migrations.size():0;
        if (target==0 || target<migrations.size() && starting.size()!=0) throw new SQLException("PUBLIC_FLYWAY_TEST_START_REQUIRED");
        HistoryState before;
        try (var connection = flyway.getConfiguration().getDataSource().getConnection()) {
            before = preflightHistory(connection, starting, migrations);
        }
        if (target<migrations.size() && (!before.applied().isEmpty() || before.baseline())) throw new SQLException("PUBLIC_FLYWAY_TEST_START_REQUIRED");
        assertResolved(flyway.info().all(), migrations, before,target);
        prepareHistory.run();
        // migrate自身先验证并允许已明确的pending；独立validate默认会拒绝pending。
        MigrateResult result = flyway.migrate();
        HistoryState after;
        try (var connection = flyway.getConfiguration().getDataSource().getConnection()) {
            after = preflightHistory(connection, starting, migrations);
        }
        if (result == null || !result.success || result.migrationsExecuted != target - before.applied().size()
            || after.applied().size() != target || after.baseline() != before.baseline()) throw new SQLException("PUBLIC_FLYWAY_RESULT_MISMATCH");
        assertResolved(flyway.info().all(), migrations, after,target);
        return result;
    }

    /** 仅供上层已核合法起点、停写、备份及可执行恢复门禁后的受控调用。 */
    static MigrateResult execute(String password, long guardId, String serverUuid, InstallPlan plan,
                                 Callback guard, Set<Long> connections) throws SQLException, IOException {
        return execute(password,guardId,serverUuid,plan,guard,connections,plan.migrations().size());
    }

    static MigrateResult execute(String password, long guardId, String serverUuid, InstallPlan plan,
                                 Callback guard, Set<Long> connections,int target) throws SQLException, IOException {
        return execute(password,guardId,serverUuid,plan,guard,connections,target,false);
    }

    private static MigrateResult execute(String password, long guardId, String serverUuid, InstallPlan plan,
                                 Callback guard, Set<Long> connections,int target,boolean nativeReadOnlyFailure) throws SQLException, IOException {
        if (!supportedPublicChain(plan.migrations()) || target!=1 && target!=3 && target!=plan.migrations().size()) throw new SQLException("PUBLIC_FLYWAY_TEST_START_REQUIRED");
        if (nativeReadOnlyFailure && target!=plan.migrations().size()) throw new SQLException("PUBLIC_FLYWAY_TEST_START_REQUIRED");
        plan.verify();
        DataSource source=guardedSource(password,guardId,serverUuid,connections,nativeReadOnlyFailure);
        if (target<plan.migrations().size()) try (var connection=source.getConnection()) { assertEmptyTestStart(connection,plan); }
        else if (noticeHistoryPending(plan)) try (var connection=source.getConnection()) {
            checkNoticeHistorySource(connection,plan,guardId,serverUuid);
        }
        Flyway flyway = configuration(source, plan.location(), guard).target("1."+target+".0").load();
        return runMigration(flyway, target==plan.migrations().size()?plan.payload().getAsJsonArray("History"):new JsonArray(), plan.migrations(), () -> new FlywayExecutor(flyway.getConfiguration()).execute(
            (resolver, history, database, schema, schemas, callbacks, interceptor) -> {
                try { plan.verify(); prepareHistory(history, database.getMainConnection().getJdbcConnection(), guardId, serverUuid); }
                catch (IOException | SQLException failure) { throw new org.flywaydb.core.api.FlywayException("PUBLIC_FLYWAY_HISTORY_PREPARATION_FAILED"); }
                return null;
            }, false, null));
    }

    static void assertEmptyTestStart(Connection connection,InstallPlan plan) throws IOException,SQLException {
        Set<String> expected=new java.util.TreeSet<>();expected.add("flyway_schema_history");
        JsonObject catalog=readJson(projectPath("sql/tenant-table-catalog.json"));
        for (JsonElement value:catalog.getAsJsonArray("tables")) {
            JsonObject row=value.getAsJsonObject();
            if ("public".equals(row.get("ownership").getAsString())) {
                String name=row.get("name").getAsString();
                if (!name.matches("[a-z][a-z0-9_]{0,63}") || !expected.add(name)) throw planRejected();
            }
        }
        Set<String> planned=new java.util.TreeSet<>();
        for (JsonElement value:plan.payload().getAsJsonObject("Objects").getAsJsonArray("Create")) {
            if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString() || !planned.add(value.getAsString())) throw planRejected();
        }
        if (expected.size()<2 || !planned.equals(expected)) throw planRejected();
        String names=expected.stream().map(name->"'"+name+"'").collect(java.util.stream.Collectors.joining(","));
        try (var statement=connection.createStatement();var rows=statement.executeQuery(
            "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='finance_test' AND table_name IN ("+names+")")) {
            if (!rows.next() || requiredLong(rows,1)!=0 || rows.next()) throw new SQLException("PUBLIC_FLYWAY_TEST_START_NOT_EMPTY");
        }
    }

    static void bootstrapHistory(SchemaHistory history) {
        if (history.exists()) return;
        if (!history.allAppliedMigrations().isEmpty()) throw new IllegalStateException("PUBLIC_FLYWAY_HISTORY_BOOTSTRAP_CHANGED");
        // 10.10固定API只创建空元数据表，避开非空schema的自动baseline分支。
        history.create(false);
        if (!history.exists() || !history.allAppliedMigrations().isEmpty()) throw new IllegalStateException("PUBLIC_FLYWAY_HISTORY_BOOTSTRAP_CHANGED");
    }

    record HistoryState(List<String> applied, boolean baseline) { }

    static boolean supportedPublicChain(JsonArray migrations) {
        return migrations != null && supportedPublicTarget(migrations.size());
    }

    // 只允许已登记的公共执行链终点；连续性及实际内容仍由原计划和摘要校验。
    private static boolean supportedPublicTarget(int target) {
        return switch (target) {
            case 12, 13, 14, 17, 18, 19, 26, 27, 28, 29, 30, 31, 32, 33, 34, 35, 36 -> true;
            default -> false;
        };
    }

    static void assertResolved(MigrationInfo[] infos, JsonArray migrations, HistoryState state) throws SQLException {
        if (!supportedPublicChain(migrations)) throw new SQLException("PUBLIC_FLYWAY_RESOLVED_INPUT_INVALID");
        assertResolved(infos,migrations,state,migrations.size());
    }

    static void assertResolved(MigrationInfo[] infos, JsonArray migrations, HistoryState state,int target) throws SQLException {
        if (infos == null || !supportedPublicChain(migrations) || state == null || state.applied() == null || state.applied().size() > migrations.size())
            throw new SQLException("PUBLIC_FLYWAY_RESOLVED_INPUT_INVALID");
        for (int i = 0; i < state.applied().size(); i++)
            if (!("1." + (i + 1) + ".0").equals(state.applied().get(i))) throw new SQLException("PUBLIC_FLYWAY_RESOLVED_INPUT_INVALID");
        boolean baselineSeen = false;
        int ordinal = 0;
        for (MigrationInfo info : infos) {
            if (info == null || info.getType() == null || info.getVersion() == null) throw new SQLException("PUBLIC_FLYWAY_RESOLVED_MISMATCH");
            if (info.getType().isBaseline()) {
                if (!state.baseline() || baselineSeen || ordinal != 0 || !"BASELINE".equals(info.getType().name())
                    || !MigrationVersion.fromVersion("1.0").equals(info.getVersion()) || info.getChecksum() != null || info.getState() != MigrationState.BASELINE)
                    throw new SQLException("PUBLIC_FLYWAY_RESOLVED_MISMATCH");
                baselineSeen = true;
                continue;
            }
            ordinal++;
            if (ordinal > migrations.size() || !"SQL".equals(info.getType().name()) || info.getType().isSynthetic()) throw new SQLException("PUBLIC_FLYWAY_RESOLVED_MISMATCH");
            JsonObject row = migrations.get(ordinal - 1).getAsJsonObject();
            MigrationVersion expectedVersion = MigrationVersion.fromVersion("1." + ordinal + ".0");
            MigrationState expectedState = ordinal <= state.applied().size() ? MigrationState.SUCCESS : ordinal>target?MigrationState.ABOVE_TARGET:MigrationState.PENDING;
            if (!expectedVersion.equals(info.getVersion()) || !expectedVersion.equals(version(row.get("version").getAsString()))
                || info.getChecksum() == null || info.getChecksum().longValue() != row.get("executionNativeChecksum").getAsLong()
                || !row.get("script").getAsString().equals(info.getScript()) || info.getState() != expectedState)
                throw new SQLException("PUBLIC_FLYWAY_RESOLVED_MISMATCH");
        }
        if (ordinal != migrations.size() || baselineSeen != state.baseline()) throw new SQLException("PUBLIC_FLYWAY_RESOLVED_MISMATCH");
    }

    static HistoryState preflightHistory(Connection connection, JsonArray starting, JsonArray migrations) throws SQLException {
        return preflightHistory(connection,starting,migrations,false);
    }

    static HistoryState preflightHistory(Connection connection, JsonArray starting, JsonArray migrations, boolean fixtureReset) throws SQLException {
        return preflightHistory(connection,starting,migrations,fixtureReset,false);
    }

    private static HistoryState preflightHistory(Connection connection, JsonArray starting, JsonArray migrations,
            boolean fixtureReset,boolean interrupted) throws SQLException {
        if (!supportedPublicChain(migrations) || starting == null) throw new SQLException("PUBLIC_FLYWAY_HISTORY_INPUT_INVALID");
        if (fixtureReset && starting.size()!=5) throw new SQLException("PUBLIC_FLYWAY_HISTORY_INPUT_INVALID");
        try {
            for (int i = 0; i < migrations.size(); i++) {
                JsonObject migration = migrations.get(i).getAsJsonObject();
                if (!MigrationVersion.fromVersion("1." + (i + 1) + ".0").equals(version(migration.get("version").getAsString()))
                    || !migration.get("script").getAsString().matches("V1_" + (i + 1) + "_0__[a-z0-9_]+[.]sql")
                    || !migration.get("executionNativeChecksum").getAsString().matches("-?[0-9]+")
                    || migration.get("executionNativeChecksum").getAsLong() < Integer.MIN_VALUE
                    || migration.get("executionNativeChecksum").getAsLong() > Integer.MAX_VALUE)
                    throw new SQLException("PUBLIC_FLYWAY_HISTORY_INPUT_INVALID");
            }
            try (var statement = connection.createStatement()) {
                try (var presence = statement.executeQuery("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='finance_test' AND table_name='flyway_schema_history' AND table_type='BASE TABLE'")) {
                    if (!presence.next()) throw new SQLException("PUBLIC_FLYWAY_HISTORY_VISIBILITY_UNPROVEN");
                    long exists = requiredLong(presence, 1);
                    if (presence.next() || exists < 0 || exists > 1) throw new SQLException("PUBLIC_FLYWAY_HISTORY_VISIBILITY_UNPROVEN");
                    if (exists == 0) {
                        if (starting.size() != 0) throw new SQLException("PUBLIC_FLYWAY_HISTORY_CHANGED");
                        return new HistoryState(List.of(), false);
                    }
                }
                List<String> applied = new ArrayList<>();
                boolean baseline = false;
                boolean failed = false;
                long previousRank = 0;
                int index = 0;
                try (var rows = statement.executeQuery("SELECT installed_rank,version,type,script,checksum,success FROM flyway_schema_history ORDER BY installed_rank")) {
                    while (rows.next()) {
                        long rank = requiredLong(rows, 1);
                        String rawVersion = rows.getString(2), type = rows.getString(3), script = rows.getString(4);
                        long checksum = rows.getLong(5); boolean checksumNull = rows.wasNull();
                        long success = requiredLong(rows, 6);
                        boolean fixtureFailure=fixtureReset && index==4 && rank==5 && success==0;
                        boolean interruptedFailure=interrupted && index>=starting.size() && success==0;
                        if (failed || rank <= previousRank || success != 1 && !fixtureFailure && !interruptedFailure || index >= starting.size() && rank != previousRank + 1
                            || fixtureReset && (index>=5 || rank!=index+1))
                            throw new SQLException("PUBLIC_FLYWAY_HISTORY_CHANGED");
                        if (index < starting.size()) {
                            JsonObject original = starting.get(index).getAsJsonObject();
                            if (original.get("installed_rank").getAsLong() != rank || original.get("success").getAsLong() != success
                                || !original.get("version").getAsString().equals(rawVersion) || !original.get("type").getAsString().equals(type)
                                || !original.get("script").getAsString().equals(script) || original.get("checksum").isJsonNull() != checksumNull
                                || !checksumNull && original.get("checksum").getAsLong() != checksum)
                                throw new SQLException("PUBLIC_FLYWAY_HISTORY_CHANGED");
                        }
                        if ("BASELINE".equals(type)) {
                            if (index != 0 || starting.size() == 0 || baseline || !version(rawVersion).equals(MigrationVersion.fromVersion("1.0")) || !checksumNull)
                                throw new SQLException("PUBLIC_FLYWAY_HISTORY_CHANGED");
                            baseline = true;
                        } else {
                            int ordinal = applied.size() + 1;
                            if (!"SQL".equals(type) || ordinal > migrations.size() || checksumNull || !version(rawVersion).equals(MigrationVersion.fromVersion("1." + ordinal + ".0")))
                                throw new SQLException("PUBLIC_FLYWAY_HISTORY_CHANGED");
                            JsonObject migration = migrations.get(ordinal - 1).getAsJsonObject();
                            if (checksum != migration.get("executionNativeChecksum").getAsLong() || !script.equals(migration.get("script").getAsString()))
                                throw new SQLException("PUBLIC_FLYWAY_HISTORY_CHANGED");
                            if (interruptedFailure) failed=true;
                            if (!fixtureFailure && !interruptedFailure) applied.add("1." + ordinal + ".0");
                        }
                        previousRank = rank; index++;
                    }
                }
                if (index < starting.size()) throw new SQLException("PUBLIC_FLYWAY_HISTORY_CHANGED");
                if (fixtureReset && (index!=5 || baseline || !applied.equals(List.of("1.1.0","1.2.0","1.3.0","1.4.0"))))
                    throw new SQLException("PUBLIC_FLYWAY_HISTORY_CHANGED");
                if (applied.contains("1.17.0")) {
                    try (var guard = connection.createStatement();
                         var rows = guard.executeQuery("SELECT guard_id FROM platform_audit_identity_guard ORDER BY guard_id LIMIT 2")) {
                        if (!rows.next() || rows.getInt(1) != 1 || rows.wasNull() || rows.next())
                            throw new SQLException("PUBLIC_FLYWAY_AUDIT_GUARD_INVALID");
                    }
                }
                if (applied.contains("1.34.0")) verifyAuxiliaryPresetSeed(connection, false, applied.contains("1.36.0"));
                return new HistoryState(List.copyOf(applied), baseline);
            }
        } catch (IllegalArgumentException | NullPointerException failure) {
            throw new SQLException("PUBLIC_FLYWAY_HISTORY_INPUT_INVALID");
        }
    }

    private static JsonObject printTemplateFact(Connection connection) throws SQLException {
        String table = "platform_system_print_template";
        String fields = "id,HEX(template_code),SHA2(BINARY template_name,256),HEX(voucher_type),SHA2(BINARY source,256),"
            + "is_default,enabled,HEX(source_template_code),SHA2(BINARY components_json,256),SHA2(BINARY layout_json,256),"
            + "DATE_FORMAT(create_time,'%Y-%m-%dT%H:%i:%s.%f'),DATE_FORMAT(update_time,'%Y-%m-%dT%H:%i:%s.%f')";
        return preservationFacts(connection, new String[][] {{table, fields, "id"}})
            .getAsJsonObject("tables").getAsJsonObject(table);
    }

    private static void verifyMigratedPrint(Connection connection, JsonObject before) throws SQLException {
        JsonObject after = printTemplateFact(connection);
        if (!after.get("present").getAsBoolean() || (before.get("present").getAsBoolean()
                ? !before.equals(after) : after.get("rows").getAsLong() != 0))
            throw new SQLException("PUBLIC_FLYWAY_PRINT_VERSION_PRESERVATION_FAILED");
        try (var statement = connection.createStatement(); var rows = statement.executeQuery(
                "SELECT (SELECT COUNT(*) FROM platform_system_print_template_version),"
                + "(SELECT COUNT(*) FROM platform_system_print_template WHERE revision<>1 OR current_version_id IS NOT NULL)")) {
            if (!rows.next() || requiredLong(rows,1) != 0 || requiredLong(rows,2) != 0 || rows.next()
                    || rows.getWarnings() != null || statement.getWarnings() != null)
                throw new SQLException("PUBLIC_FLYWAY_PRINT_VERSION_PRESERVATION_FAILED");
        }
    }

    private static final String AUXILIARY_DEFAULT_IDENTITY = "record_type='AUX_TYPE_DEFAULT' AND template_id=0 "
        + "AND template_code='AUXILIARY_TYPES' AND version_code IS NULL AND revision IS NULL AND enabled IS NULL";

    private static JsonObject auxiliaryPresetFact(Connection connection) throws SQLException {
        String table = "system_auxiliary_type_preset_version";
        String fields = "version_no,HEX(CAST(defaults_json AS CHAR CHARACTER SET utf8mb4)),"
            + "DATE_FORMAT(created_at_utc,'%Y-%m-%dT%H:%i:%s.%f')";
        return preservationFacts(connection, new String[][] {{table, fields, "version_no"}})
            .getAsJsonObject("tables").getAsJsonObject(table);
    }

    private static void verifySharedAuxiliaryPreset(Connection connection, JsonObject before) throws SQLException {
        JsonObject after = auxiliaryPresetFact(connection);
        if (!after.get("present").getAsBoolean() || (before.get("present").getAsBoolean()
                ? !before.equals(after) : after.get("rows").getAsLong() != 1)) {
            throw new SQLException("PUBLIC_FLYWAY_AUXILIARY_PRESET_SOURCE_INVALID");
        }
        try (var statement = connection.createStatement(); var rows = statement.executeQuery(
            "SELECT COUNT(*) FROM system_auxiliary_type_preset_version WHERE " + AUXILIARY_DEFAULT_IDENTITY)) {
            if (!rows.next() || requiredLong(rows, 1) != after.get("rows").getAsLong() || rows.next()
                || rows.getWarnings() != null || statement.getWarnings() != null) {
                throw new SQLException("PUBLIC_FLYWAY_AUXILIARY_PRESET_SOURCE_INVALID");
            }
        }
        verifyAuxiliaryPresetSeed(connection, false, true);
    }

    private static void verifyAuxiliaryPresetSeed(Connection connection, boolean newlyCreated, boolean shared) throws SQLException {
        var defaults = new JsonObject();
        for (String code : List.of("BRAND", "DEPARTMENT", "EMPLOYEE", "SUPPLIER", "CUSTOMER",
                "REGION", "PROJECT", "CUSTOM1", "CUSTOM2", "CUSTOM3")) defaults.addProperty(code, true);
        String filter = shared ? " WHERE " + AUXILIARY_DEFAULT_IDENTITY : "";
        if (newlyCreated) filter += " ORDER BY version_no LIMIT 2";
        else filter += shared ? " AND version_no=1" : " WHERE version_no=1";
        String sql = "SELECT version_no, defaults_json = CAST(? AS JSON) AND created_at_utc IS NOT NULL "
                + "FROM system_auxiliary_type_preset_version" + filter;
        try (var statement = connection.prepareStatement(sql)) {
            statement.setString(1, defaults.toString());
            try (var rows = statement.executeQuery()) {
                if (!rows.next() || requiredLong(rows, 1) != 1 || requiredLong(rows, 2) != 1 || rows.next()
                        || rows.getWarnings() != null || statement.getWarnings() != null)
                    throw new SQLException("PUBLIC_FLYWAY_AUXILIARY_PRESET_SOURCE_INVALID");
            }
        }
    }

    private static MigrationVersion version(String value) throws SQLException {
        if (value == null || !value.matches("[0-9]+([._][0-9]+)*")) throw new SQLException("PUBLIC_FLYWAY_HISTORY_CHANGED");
        return MigrationVersion.fromVersion(value.replace('_', '.'));
    }

    static DataSource guardedSource(String password, long guardId, String serverUuid) throws SQLException {
        return guardedSource(password, guardId, serverUuid, new java.util.HashSet<>());
    }

    static DataSource guardedSource(String password, long guardId, String serverUuid, Set<Long> connections) throws SQLException {
        return guardedSource(password,guardId,serverUuid,connections,false);
    }

    private static DataSource guardedSource(String password, long guardId, String serverUuid, Set<Long> connections, boolean nativeReadOnlyFailure) throws SQLException {
        validateGuardContext(guardId, serverUuid);
        if (password == null || password.isEmpty()) throw new SQLException("PUBLIC_FLYWAY_CREDENTIAL_UNAVAILABLE");
        return new DataSource() {
            public Connection getConnection() throws SQLException {
                Properties properties = new Properties();
                properties.setProperty("user", "root");
                properties.setProperty("password", password);
                // 仅受控故障连接让DDL由服务端只读会话拒绝，避免驱动先返回S1009；普通连接不改。
                if (nativeReadOnlyFailure) properties.setProperty("readOnlyPropagatesToServer", "false");
                Connection connection;
                try {
                    connection = DriverManager.getConnection("jdbc:mysql://127.0.0.1:3306/finance_test?autoReconnect=false&allowMultiQueries=false&connectTimeout=5000&socketTimeout=300000", properties);
                } catch (SQLException failure) {
                    throw new SQLException("PUBLIC_FLYWAY_CONNECTION_OPEN_FAILED");
                } finally { properties.clear(); }
                try {
                    // MySQL 8 caches AUTO_INCREMENT statistics across metadata reads.
                    try (var statement = connection.createStatement()) { statement.execute("SET SESSION information_schema_stats_expiry = 0"); }
                    long id = assertGuard(connection, guardId, serverUuid);
                    connections.add(id);
                    return connection;
                } catch (SQLException | RuntimeException failure) {
                    try { connection.close(); } catch (SQLException cleanupFailure) { throw new SQLException("PUBLIC_FLYWAY_CONNECTION_CLEANUP_FAILED"); }
                    throw new SQLException("PUBLIC_FLYWAY_CONNECTION_REJECTED");
                }
            }
            public Connection getConnection(String user, String secret) throws SQLException { throw new SQLException("PUBLIC_FLYWAY_CREDENTIAL_OVERRIDE_FORBIDDEN"); }
            public PrintWriter getLogWriter() { return null; }
            public void setLogWriter(PrintWriter writer) throws SQLException { if (writer != null) throw new SQLFeatureNotSupportedException(); }
            public void setLoginTimeout(int seconds) throws SQLException { throw new SQLFeatureNotSupportedException(); }
            public int getLoginTimeout() { return 0; }
            public Logger getParentLogger() throws SQLFeatureNotSupportedException { throw new SQLFeatureNotSupportedException(); }
            public boolean isWrapperFor(Class<?> type) { return false; }
            public <T> T unwrap(Class<T> type) throws SQLException { throw new SQLFeatureNotSupportedException(); }
        };
    }

    static long assertGuard(Connection connection, long guardId, String serverUuid) throws SQLException {
        validateGuardContext(guardId, serverUuid);
        String sql = "SELECT DATABASE(),SUBSTRING_INDEX(VERSION(),'-',1),@@port,SUBSTRING_INDEX(CURRENT_USER(),'@',1),"
            + "@@server_uuid,IS_USED_LOCK('fms_public_install_finance_test'),@@SESSION.sql_log_bin,@@SESSION.binlog_format,CONNECTION_ID()";
        try (var statement = connection.createStatement(); var rows = statement.executeQuery(sql)) {
            if (!rows.next() || !"finance_test".equals(rows.getString(1)) || !"8.0.12".equals(rows.getString(2))
                || requiredLong(rows, 3) != 3306 || !"root".equals(rows.getString(4)) || !serverUuid.equals(rows.getString(5))
                || requiredLong(rows, 6) != guardId || requiredLong(rows, 7) != 1 || !"ROW".equals(rows.getString(8)))
                throw new SQLException("PUBLIC_FLYWAY_GUARD_LOST");
            long connectionId = requiredLong(rows, 9);
            if (connectionId <= 0 || connectionId == guardId || rows.next()) throw new SQLException("PUBLIC_FLYWAY_GUARD_LOST");
            return connectionId;
        }
    }

    private static void validateGuardContext(long guardId, String serverUuid) throws SQLException {
        if (guardId <= 0 || serverUuid == null || !serverUuid.matches("[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}"))
            throw new SQLException("PUBLIC_FLYWAY_GUARD_CONTEXT_INVALID");
    }

    private static long requiredLong(ResultSet rows, int column) throws SQLException {
        long value = rows.getLong(column);
        if (rows.wasNull()) throw new SQLException("PUBLIC_FLYWAY_METADATA_INCOMPLETE");
        return value;
    }

    static FluentConfiguration configuration(DataSource source, Path location, Callback guard) {
        return configuration(source, location, guard, 12);
    }

    static FluentConfiguration configuration(DataSource source, Path location, Callback guard, int target) {
        if (!supportedPublicTarget(target)) throw new IllegalArgumentException("PUBLIC_FLYWAY_TARGET_INVALID");
        try {
            Path root = Path.of("F:/finance-system-1.0").toAbsolutePath().normalize();
            location = location.toAbsolutePath().normalize();
            if ((!location.startsWith(root.resolve("sql/install-packages")) && !location.startsWith(root.resolve("tests/tmp")))
                || !"migrations".equals(location.getFileName().toString()) || !Files.isDirectory(location))
                throw new IllegalArgumentException("PUBLIC_FLYWAY_LOCATION_INVALID");
            for (Path node = location; node != null && node.startsWith(root); node = node.getParent())
                if (!node.equals(node.toRealPath()) || Files.isSymbolicLink(node)) throw new IllegalArgumentException("PUBLIC_FLYWAY_LOCATION_INVALID");
        } catch (IOException | NullPointerException failure) { throw new IllegalArgumentException("PUBLIC_FLYWAY_LOCATION_INVALID"); }
        return Flyway.configure().dataSource(source)
            .locations("filesystem:" + location.toString().replace('\\', '/'))
            .defaultSchema("finance_test").schemas("finance_test").table("flyway_schema_history")
            .target("1."+target+".0").baselineOnMigrate(false).cleanDisabled(true).outOfOrder(false)
            .skipExecutingMigrations(false).validateOnMigrate(true).ignoreMigrationPatterns(new String[0])
            .createSchemas(false).validateMigrationNaming(true).failOnMissingLocations(true)
            .encoding("UTF-8").placeholderReplacement(false).skipDefaultCallbacks(true).callbacks(guard)
            .loggers(new String[0]);
    }
}
