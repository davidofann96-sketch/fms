package com.fms.tenant;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fms.audit.TenantAuditEventRow;
import com.fms.audit.TenantBusinessAuditPort.AuditEventIdentity;
import java.nio.ByteBuffer;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.DigestInputStream;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Iterator;
import java.util.List;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.util.function.Function;

/** 平台域固定事件的原始身份和稳定事实比较；结果不授予查询或追加权限。 */
final class PlatformAuditIdentityComparison {
    private static final String EVIDENCE_FAILURE = "平台审计原始事实不可解释";
    private static final ObjectMapper JSON = new ObjectMapper()
        .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
        .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    // 归档读取器逐行解析，允许同一流中的下一条记录。
    private static final ObjectMapper EVENT_JSON = JSON.copy()
        .disable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final Set<String> ENVELOPE_FIELDS = Set.of("formatVersion", "sourceDomain", "ownerId",
        "sourceTable", "batchId", "objectId", "recordCount", "firstOccurredAtIso", "lastOccurredAtIso", "events");
    private static final Set<String> EVENT_FIELDS = Set.of("eventId", "eventSchemaVersion", "actorKind",
        "operatorUserId", "operatorUsername", "operatorRealName", "clientIp", "moduleCode", "actionType",
        "targetType", "targetCode", "resultCode", "changeSummary", "beforeState", "afterState", "traceId",
        "occurredAtIso", "createTime", "sourceNamespace", "sourceEventKey", "sourceSubeventPresent",
        "sourceSubeventKey", "sourceIdentityHash");
    private static final Set<String> IDENTITY_EVENT_FIELDS = Set.of("eventId", "actorKind",
        "operatorUserId", "operatorUsername", "operatorRealName", "subjectUserId", "subjectUsername", "attemptedUsername",
        "clientIp", "moduleCode", "actionType", "targetType", "targetCode", "changeSummary", "beforeState", "afterState",
        "occurredAtIso", "createTime", "sourceNamespace", "sourceEventKey", "sourceSubeventPresent",
        "sourceSubeventKey", "sourceIdentityHash");
    private static final Set<String> TENANT_EVENT_FIELDS = Set.of("eventId", "eventSchemaVersion", "tenantCode",
        "tenantName", "actorKind", "operatorUserId", "operatorUsername", "operatorRealName", "clientIp",
        "moduleCode", "actionType", "targetType", "targetCode", "changeSummary", "beforeSnapshot", "afterSnapshot",
        "crossTenant", "sourceTenantCode", "occurredAtIso", "createTime", "sourceNamespace", "sourceEventKey",
        "sourceSubeventPresent", "sourceSubeventKey", "sourceIdentityHash");

    private PlatformAuditIdentityComparison() { }

    static <T> Event matchingOnlineEvent(Identity identity, Function<Long, List<T>> loadPage, Function<T, Event> read) {
        byte[] hash = identity.hash();
        long afterEventId = 0;
        Event matching = null;
        while (true) {
            var page = loadPage.apply(afterEventId == 0 ? null : afterEventId);
            if (page == null || page.size() > PlatformTenantBusinessAuditMapper.CANDIDATE_PAGE_SIZE) throw invalid();
            for (var stored : page) {
                var candidate = read.apply(stored);
                if (candidate.eventId() <= afterEventId || !Arrays.equals(hash, candidate.identity().hash())) throw invalid();
                afterEventId = candidate.eventId();
                if (identity.sameIdentity(candidate.identity())) {
                    if (matching != null) throw invalid();
                    matching = candidate;
                }
            }
            if (page.size() < PlatformTenantBusinessAuditMapper.CANDIDATE_PAGE_SIZE) return matching;
        }
    }

    /** 候选摘要仅用于索引；完整身份始终逐原字节比较。 */
    record Identity(byte[] namespace, byte[] eventKey, Integer subeventPresent, byte[] subeventKey, byte[] hash,
        String auditDomain, long ownerId) {
        Identity(byte[] namespace, byte[] eventKey, Integer subeventPresent, byte[] subeventKey, byte[] hash) {
            this(namespace, eventKey, subeventPresent, subeventKey, hash, "PLATFORM", 1);
        }

        Identity {
            namespace = copy(namespace);
            eventKey = copy(eventKey);
            subeventKey = copy(subeventKey);
            hash = copy(hash);
            if (ownerId <= 0 || !("TENANT".equals(auditDomain) || "PLATFORM".equals(auditDomain) && ownerId == 1)) throw invalid();
            if (namespace != null && (namespace.length == 0 || namespace.length > 128 || !ascii(namespace))) throw invalid();
            if (subeventPresent != null && subeventPresent != 0 && subeventPresent != 1) throw invalid();
            if ((Integer.valueOf(0).equals(subeventPresent) && subeventKey != null)
                || (Integer.valueOf(1).equals(subeventPresent) && subeventKey == null)
                || (subeventPresent == null && subeventKey != null)) throw invalid();
            if (eventKey == null) {
                if (hash != null) throw invalid();
            } else if (namespace == null || subeventPresent == null || hash == null || hash.length != 32
                || !MessageDigest.isEqual(hash, AuditEventIdentity.candidateHash(auditDomain, Long.toString(ownerId),
                    namespace, eventKey, subeventKey))) {
                throw invalid();
            }
        }

        @Override public byte[] namespace() { return copy(namespace); }
        @Override public byte[] eventKey() { return copy(eventKey); }
        @Override public byte[] subeventKey() { return copy(subeventKey); }
        @Override public byte[] hash() { return copy(hash); }

        boolean sameIdentity(Identity other) {
            return other != null && sameOwner(other) && eventKey != null && other.eventKey != null
                && Arrays.equals(namespace, other.namespace) && Arrays.equals(eventKey, other.eventKey)
                && Objects.equals(subeventPresent, other.subeventPresent)
                && Arrays.equals(subeventKey, other.subeventKey);
        }

        boolean sameStoredIdentity(Identity other) {
            return other != null && sameOwner(other) && Arrays.equals(namespace, other.namespace) && Arrays.equals(eventKey, other.eventKey)
                && Objects.equals(subeventPresent, other.subeventPresent) && Arrays.equals(subeventKey, other.subeventKey)
                && Arrays.equals(hash, other.hash);
        }

        private boolean sameOwner(Identity other) {
            return ownerId == other.ownerId && auditDomain.equals(other.auditDomain);
        }

        @Override public String toString() { return "Identity[原始来源不回显]"; }
    }

    record TenantFacts(String tenantCode, String tenantName, Integer crossTenant, String sourceTenantCode) {
        TenantFacts {
            TenantCodeValidator.requireValid(tenantCode);
            if (tenantName == null || crossTenant == null || crossTenant < 0 || crossTenant > 1
                || (crossTenant == 1) != (sourceTenantCode != null)) throw invalid();
        }
    }

    record IdentityFacts(Long subjectUserId, byte[] subjectUsername, byte[] attemptedUsername) {
        IdentityFacts {
            if (subjectUserId != null && subjectUserId <= 0) throw invalid();
            subjectUsername = copy(subjectUsername);
            attemptedUsername = copy(attemptedUsername);
        }

        @Override public byte[] subjectUsername() { return copy(subjectUsername); }
        @Override public byte[] attemptedUsername() { return copy(attemptedUsername); }

        boolean sameFacts(IdentityFacts other) {
            return other != null && Objects.equals(subjectUserId, other.subjectUserId)
                && Arrays.equals(subjectUsername, other.subjectUsername)
                && Arrays.equals(attemptedUsername, other.attemptedUsername);
        }

        @Override public String toString() { return "IdentityFacts[身份事实不回显]"; }
    }

    record Event(long eventId, Integer schemaVersion, String actorKind, Long operatorUserId, byte[] operatorUsername,
        String operatorRealName, String clientIp, String moduleCode, String actionType, String targetType,
        byte[] targetCode, String resultCode, String changeSummary, JsonNode beforeState, JsonNode afterState,
        byte[] traceId, String occurredAtIso, LocalDateTime createTime, Identity identity, IdentityFacts identityFacts,
        TenantFacts tenantFacts) {
        Event(long eventId, int schemaVersion, String actorKind, Long operatorUserId, byte[] operatorUsername,
            String operatorRealName, String clientIp, String moduleCode, String actionType, String targetType,
            byte[] targetCode, String resultCode, String changeSummary, JsonNode beforeState, JsonNode afterState,
            byte[] traceId, String occurredAtIso, LocalDateTime createTime, Identity identity) {
            this(eventId, schemaVersion, actorKind, operatorUserId, operatorUsername, operatorRealName, clientIp,
                moduleCode, actionType, targetType, targetCode, resultCode, changeSummary, beforeState, afterState,
                traceId, occurredAtIso, createTime, identity, null, null);
        }

        Event(long eventId, Integer schemaVersion, String actorKind, Long operatorUserId, byte[] operatorUsername,
            String operatorRealName, String clientIp, String moduleCode, String actionType, String targetType,
            byte[] targetCode, String resultCode, String changeSummary, JsonNode beforeState, JsonNode afterState,
            byte[] traceId, String occurredAtIso, LocalDateTime createTime, Identity identity, IdentityFacts identityFacts) {
            this(eventId, schemaVersion, actorKind, operatorUserId, operatorUsername, operatorRealName, clientIp,
                moduleCode, actionType, targetType, targetCode, resultCode, changeSummary, beforeState, afterState,
                traceId, occurredAtIso, createTime, identity, identityFacts, null);
        }

        Event {
            operatorUsername = copy(operatorUsername);
            targetCode = copy(targetCode);
            traceId = copy(traceId);
            beforeState = beforeState == null ? null : beforeState.deepCopy();
            afterState = afterState == null ? null : afterState.deepCopy();
            if (eventId <= 0 || actorKind == null || moduleCode == null || actionType == null
                || targetType == null || changeSummary == null
                || beforeState == null || afterState == null || identity == null) throw invalid();
            if (tenantFacts != null) {
                if (!"TENANT".equals(identity.auditDomain()) || identityFacts != null || schemaVersion == null
                    || schemaVersion < 0 || targetCode == null || resultCode != null || traceId != null) throw invalid();
            } else if (!"PLATFORM".equals(identity.auditDomain())) {
                throw invalid();
            } else if (identityFacts == null) {
                if (schemaVersion == null || schemaVersion < 0 || targetCode == null || resultCode == null) throw invalid();
            } else if (schemaVersion != null || resultCode != null || traceId != null || clientIp == null) throw invalid();
            if (operatorUserId != null && operatorUserId <= 0) throw invalid();
            requireUtcSecond(occurredAtIso);
            if (Integer.valueOf(1).equals(schemaVersion) || identityFacts != null) {
                TenantAuditEventRow.requireJsonObject(beforeState.toString());
                TenantAuditEventRow.requireJsonObject(afterState.toString());
            }
        }

        @Override public byte[] operatorUsername() { return copy(operatorUsername); }
        @Override public byte[] targetCode() { return copy(targetCode); }
        @Override public byte[] traceId() { return copy(traceId); }
        @Override public JsonNode beforeState() { return beforeState.deepCopy(); }
        @Override public JsonNode afterState() { return afterState.deepCopy(); }

        boolean sameStableFacts(Event other) {
            return other != null && currentSchema() && other.currentSchema()
                && Objects.equals(schemaVersion, other.schemaVersion) && sameOriginalColumns(other);
        }

        private boolean currentSchema() {
            return Integer.valueOf(1).equals(schemaVersion)
                || (identityFacts != null && "PUBLIC_IDENTITY".equals(actorKind)
                    && "auth".equals(moduleCode) && "AUTH_PASSWORD_CHANGE".equals(actionType));
        }

        boolean sameStoredReplica(Event other) {
            return other != null && (schemaVersion == null || schemaVersion <= 1)
                && Objects.equals(schemaVersion, other.schemaVersion)
                && eventId == other.eventId && Objects.equals(createTime, other.createTime)
                && identity.sameStoredIdentity(other.identity) && sameOriginalColumns(other);
        }

        private boolean sameOriginalColumns(Event other) {
            return Objects.equals(actorKind, other.actorKind) && Objects.equals(operatorUserId, other.operatorUserId)
                && Arrays.equals(operatorUsername, other.operatorUsername)
                && Objects.equals(operatorRealName, other.operatorRealName) && Objects.equals(clientIp, other.clientIp)
                && Objects.equals(moduleCode, other.moduleCode) && Objects.equals(actionType, other.actionType)
                && Objects.equals(targetType, other.targetType) && Arrays.equals(targetCode, other.targetCode)
                && Objects.equals(resultCode, other.resultCode) && Objects.equals(changeSummary, other.changeSummary)
                && beforeState.equals(other.beforeState) && afterState.equals(other.afterState)
                && Arrays.equals(traceId, other.traceId) && Objects.equals(occurredAtIso, other.occurredAtIso)
                && (identityFacts == null ? other.identityFacts == null : identityFacts.sameFacts(other.identityFacts))
                && Objects.equals(tenantFacts, other.tenantFacts);
        }

        @Override public String toString() { return "Event[审计事实不回显]"; }
    }

    /** 同一事件的在线与归档副本先保留全部事实；多个真实事件ID或任一冲突均拒绝。 */
    static Long reusableEventId(List<Event> online, List<Event> archived, Event proposed) {
        if (online == null || archived == null || proposed == null || !proposed.currentSchema()
            || proposed.identity().eventKey() == null || proposed.createTime() != null) throw invalid();
        List<Event> all = new ArrayList<>(online.size() + archived.size());
        all.addAll(online);
        all.addAll(archived);
        Map<Long, Event> copies = new HashMap<>();
        for (Event event : all) {
            if (event == null) throw invalid();
            Event existing = copies.putIfAbsent(event.eventId(), event);
            if (existing != null && !existing.sameStoredReplica(event)) throw invalid();
        }
        Long found = null;
        for (Event event : all) {
            if (event == null) throw invalid();
            if (!proposed.identity().sameIdentity(event.identity())) continue;
            if (!proposed.sameStableFacts(event) || (found != null && found.longValue() != event.eventId())) throw invalid();
            found = event.eventId();
        }
        if (found != null) {
            for (Event event : all) {
                if (event.eventId() == found.longValue()
                    && (!proposed.identity().sameIdentity(event.identity()) || !proposed.sameStableFacts(event))) throw invalid();
            }
        }
        return found;
    }

    static JsonNode currentJsonObject(String value) {
        TenantAuditEventRow.requireJsonObject(value);
        try { return JSON.readTree(value); }
        catch (com.fasterxml.jackson.core.JsonProcessingException failure) { throw invalid(); }
    }

    static JsonNode rawJson(String value) {
        if (value == null || !StandardCharsets.UTF_8.newEncoder().canEncode(value)) throw invalid();
        try {
            JsonNode result = JSON.readTree(value);
            if (result == null) throw invalid();
            return result;
        } catch (com.fasterxml.jackson.core.JsonProcessingException failure) { throw invalid(); }
    }

    @FunctionalInterface
    interface ObjectEventConsumer { void accept(long ordinal, Event event); }

    /** 顺序核完整UTF-8对象，只保留当前行和需要的候选。 */
    static void readObject(InputStream input, long expectedBatchId, long expectedObjectId, long expectedCount,
        PlatformCreationArchivePrefetcher.SourceTable sourceTable, long expectedOwner, ObjectEventConsumer consumer) {
        if (input == null || expectedBatchId <= 0 || expectedObjectId <= 0 || expectedCount < 0
            || sourceTable == null || consumer == null) throw invalid();
        var decoder = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT);
        try (var reader = new InputStreamReader(input, decoder); JsonParser parser = JSON.getFactory().createParser(reader)) {
            if (parser.nextToken() != JsonToken.START_OBJECT) throw invalid();
            Set<String> fields = new HashSet<>();
            String domain = null, owner = null, table = null, first = null, last = null, actualFirst = null, actualLast = null;
            long batchId = 0, objectId = 0, declaredCount = -1, count = 0, previousId = 0;
            int format = -1;
            while (parser.nextToken() != JsonToken.END_OBJECT) {
                if (parser.currentToken() != JsonToken.FIELD_NAME) throw invalid();
                String name = parser.currentName();
                if (!ENVELOPE_FIELDS.contains(name) || !fields.add(name) || parser.nextToken() == null) throw invalid();
                switch (name) {
                    case "formatVersion" -> {
                        if (parser.currentToken() != JsonToken.VALUE_NUMBER_INT) throw invalid();
                        format = parser.getIntValue();
                    }
                    case "sourceDomain" -> domain = parserText(parser, false);
                    case "ownerId" -> owner = parserText(parser, false);
                    case "sourceTable" -> table = parserText(parser, false);
                    case "batchId" -> batchId = positiveId(parserText(parser, false));
                    case "objectId" -> objectId = positiveId(parserText(parser, false));
                    case "recordCount" -> declaredCount = nonnegativeId(parserText(parser, false));
                    case "firstOccurredAtIso" -> first = parserText(parser, true);
                    case "lastOccurredAtIso" -> last = parserText(parser, true);
                    case "events" -> {
                        if (parser.currentToken() != JsonToken.START_ARRAY) throw invalid();
                        while (parser.nextToken() != JsonToken.END_ARRAY) {
                            if (parser.currentToken() != JsonToken.START_OBJECT || count >= expectedCount) throw invalid();
                            Event event = readEvent(EVENT_JSON.readTree(parser), sourceTable, expectedOwner);
                            if (actualLast != null) {
                                int order = actualLast.compareTo(event.occurredAtIso());
                                if (order > 0 || (order == 0 && previousId >= event.eventId())) throw invalid();
                            }
                            if (actualFirst == null) actualFirst = event.occurredAtIso();
                            actualLast = event.occurredAtIso(); previousId = event.eventId();
                            consumer.accept(count++, event);
                        }
                    }
                    default -> throw invalid();
                }
            }
            if (parser.nextToken() != null || !fields.equals(ENVELOPE_FIELDS) || format != 1
                || !sourceTable.auditDomain().equals(domain) || !Long.toString(expectedOwner).equals(owner)
                || !sourceTable.code().equals(table)
                || batchId != expectedBatchId || objectId != expectedObjectId || declaredCount != expectedCount
                || count != expectedCount || !Objects.equals(first, actualFirst) || !Objects.equals(last, actualLast)) throw invalid();
            assert count == expectedCount : "归档对象行数不一致";
        } catch (JsonProcessingException | CharacterCodingException failure) {
            // 读取或关闭流失败时，不能仅凭解析异常断定归档内容不符。
            if (failure.getCause() instanceof IOException || failure.getSuppressed().length != 0)
                throw new IllegalStateException(EVIDENCE_FAILURE);
            throw invalid();
        } catch (IOException failure) {
            throw new IllegalStateException(EVIDENCE_FAILURE);
        }
    }

    private static String parserText(JsonParser parser, boolean nullable) throws IOException {
        if (nullable && parser.currentToken() == JsonToken.VALUE_NULL) return null;
        if (parser.currentToken() != JsonToken.VALUE_STRING) throw invalid();
        String value = parser.getText();
        if (!StandardCharsets.UTF_8.newEncoder().canEncode(value)) throw invalid();
        return value;
    }

    static final class ArchiveObjectCopy {
        private final PlatformCreationArchivePrefetcher.SourceTable table;
        private final long ownerId;
        private final PlatformCreationArchiveMapper.ArchiveObject object;
        private final List<Event> events;

        private ArchiveObjectCopy(PlatformCreationArchivePrefetcher.SourceTable table, long ownerId,
            PlatformCreationArchiveMapper.ArchiveObject object, List<Event> events) {
            this.table = table;
            this.ownerId = ownerId;
            this.object = copyObjectMetadata(object);
            this.events = events;
        }

        boolean matchesSource(PlatformCreationArchivePrefetcher.SourceTable expected, long expectedOwner) {
            return table == expected && ownerId == expectedOwner;
        }
        PlatformCreationArchiveMapper.ArchiveObject object() { return copyObjectMetadata(object); }
        List<Event> events() { return events; }
    }

    static final class WrittenArchiveObject {
        private final PlatformCreationArchivePrefetcher.SourceTable table;
        private final long ownerId;
        private final String tenantCode;
        private final PlatformCreationArchiveMapper.ArchiveObject object;
        private final List<Event> events;

        private WrittenArchiveObject(PlatformCreationArchivePrefetcher.SourceTable table, long ownerId, String tenantCode,
            PlatformCreationArchiveMapper.ArchiveObject object, List<Event> events) {
            this.table = table;
            this.ownerId = ownerId;
            this.tenantCode = tenantCode;
            this.object = object;
            this.events = events;
        }

        PlatformCreationArchiveMapper.ArchiveObject object() { return copyObjectMetadata(object); }

        boolean matchesSource(PlatformCreationArchivePrefetcher.SourceTable expected, long expectedOwner) {
            return table == expected && ownerId == expectedOwner;
        }

        List<PlatformCreationArchiveMapper.IndexRow> indices() {
            var rows = new ArrayList<PlatformCreationArchiveMapper.IndexRow>(events.size());
            for (int ordinal = 0; ordinal < events.size(); ordinal++) {
                rows.add(PlatformCreationArchiveVerification.indexRow(table, ownerId, object.batchId(), object.objectId(),
                    object.batchObjectOrdinal(), object.objectVersion(), ordinal, events.get(ordinal)));
            }
            return List.copyOf(rows);
        }

        /** 反读实际落库的对象声明、正文及索引，核齐后才生成对象复制证明。 */
        ArchiveObjectCopy verifyStored(InputStream stored, PlatformCreationArchiveMapper.ArchiveObject storedObject,
            List<PlatformCreationArchiveMapper.IndexRow> storedIndices) {
            if (TransactionSynchronizationManager.isActualTransactionActive()
                || storedIndices == null || storedIndices.size() != events.size()) throw invalid();
            PlatformCreationArchiveVerification.requireObject(storedObject);
            var expected = PlatformCreationArchiveVerification.digest();
            var actual = PlatformCreationArchiveVerification.digest();
            PlatformCreationArchiveVerification.objectSnapshot(expected, object);
            PlatformCreationArchiveVerification.objectSnapshot(actual, storedObject);
            if (!MessageDigest.isEqual(expected.digest(), actual.digest())) throw invalid();

            var copy = readStoredArchiveObject(stored, storedObject, storedIndices, table, ownerId, tenantCode);
            for (int position = 0; position < events.size(); position++) {
                if (!events.get(position).sameStoredReplica(copy.events().get(position))) throw invalid();
            }
            return copy;
        }
    }

    /** 反读完整待确认归档对象及索引。所属批次与来源资格由调用方核对。 */
    static ArchiveObjectCopy readStoredArchiveObject(InputStream stored, PlatformCreationArchiveMapper.ArchiveObject storedObject,
        List<PlatformCreationArchiveMapper.IndexRow> storedIndices, PlatformCreationArchivePrefetcher.SourceTable table,
        long ownerId, String tenantCode) {
        return readArchiveObject(stored, storedObject, storedIndices, table, ownerId, tenantCode, false);
    }

    /** 固定维护入口反读已确认对象，调用方从同一个只读一致快照读取对象与索引。 */
    static ArchiveObjectCopy readConfirmedArchiveObject(InputStream stored,
        PlatformCreationArchiveMapper.ArchiveObject storedObject, List<PlatformCreationArchiveMapper.IndexRow> storedIndices,
        PlatformCreationArchivePrefetcher.SourceTable table, long ownerId, String tenantCode) {
        return readArchiveObject(stored, storedObject, storedIndices, table, ownerId, tenantCode, true);
    }

    private static ArchiveObjectCopy readArchiveObject(InputStream stored,
        PlatformCreationArchiveMapper.ArchiveObject storedObject, List<PlatformCreationArchiveMapper.IndexRow> storedIndices,
        PlatformCreationArchivePrefetcher.SourceTable table, long ownerId, String tenantCode, boolean confirmed) {
        if (TransactionSynchronizationManager.isActualTransactionActive() || table == null || ownerId <= 0)
            throw new IllegalStateException(EVIDENCE_FAILURE);
        boolean tenant = table == PlatformCreationArchivePrefetcher.SourceTable.TENANT_EVENT;
        if ((tenant && tenantCode == null) || (!tenant && (ownerId != 1 || tenantCode != null))) throw invalid();
        if (confirmed) {
            PlatformCreationArchiveVerification.requireReadableObject(storedObject);
        } else {
            PlatformCreationArchiveVerification.requireObject(storedObject);
            if (!"COPYING".equals(storedObject.status()) || storedObject.revision() != 0 || storedObject.deleteEpoch() != 0
                || storedObject.acceptingPins() != 0) throw invalid();
        }
        if (storedIndices == null || storedObject.recordCount() != storedIndices.size()) throw invalid();

        var events = new ArrayList<Event>();
        var eventIds = new HashSet<Long>();
        var indexDigest = PlatformCreationArchiveVerification.digest();
        readVerifiedObject(stored, storedObject.batchId(), storedObject.objectId(), storedObject.recordCount(),
            storedObject.objectSize(), storedObject.objectSha256(), table, ownerId, (ordinal, event) -> {
                var index = storedIndices.get(Math.toIntExact(ordinal));
                if (!eventIds.add(event.eventId()) || (event.schemaVersion() != null && event.schemaVersion() > 1)
                    || (tenant && !tenantCode.equals(event.tenantFacts().tenantCode())) || index == null
                    || !table.auditDomain().equals(index.sourceDomain()) || !table.code().equals(index.sourceTable())
                    || !Long.valueOf(ownerId).equals(index.ownerId()) || index.revision() == null
                    || (confirmed ? index.revision() < 0 : index.revision() != 0)
                    || !storedObject.batchObjectOrdinal().equals(index.batchObjectOrdinal())
                    || index.objectOrdinal() == null || index.eventId() == null) throw invalid();
                PlatformCreationArchiveVerification.requireMatchingIndex(storedObject.batchId(), storedObject, index, event, ordinal);
                PlatformCreationArchiveVerification.indexParts(indexDigest, index);
                events.add(event);
            });
        if (!MessageDigest.isEqual(indexDigest.digest(), storedObject.indexSha256())) throw invalid();
        return new ArchiveObjectCopy(table, ownerId, storedObject, List.copyOf(events));
    }

    private static PlatformCreationArchiveMapper.ArchiveObject copyObjectMetadata(PlatformCreationArchiveMapper.ArchiveObject object) {
        return new PlatformCreationArchiveMapper.ArchiveObject(object.objectId(), object.batchId(), object.batchObjectOrdinal(),
            object.objectVersion().clone(), object.objectSize(), object.objectSha256().clone(), object.recordCount(),
            object.indexSha256().clone(), object.status(), object.revision(), object.deleteEpoch(), object.acceptingPins());
    }

    /** 固定快照的完整对象按现有格式写入载荷，构造同一对象版本的精确索引。 */
    static WrittenArchiveObject writeObject(OutputStream destination, long batchId, long objectId, long batchObjectOrdinal,
        PlatformCreationArchivePrefetcher.SourceTable table, long ownerId, String tenantCode, List<Event> frozenEvents) {
        if (destination == null || batchId <= 0 || objectId <= 0 || batchObjectOrdinal < 0 || table == null || ownerId <= 0
            || (table != PlatformCreationArchivePrefetcher.SourceTable.TENANT_EVENT && ownerId != 1)
            || frozenEvents == null || TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException(EVIDENCE_FAILURE);
        List<Event> events = List.copyOf(frozenEvents);
        String first = events.isEmpty() ? null : events.getFirst().occurredAtIso();
        String last = events.isEmpty() ? null : events.getLast().occurredAtIso();
        MessageDigest digest = sha256();
        var target = new ArchiveObjectOutput(destination, digest);
        try (JsonGenerator json = JSON.getFactory().createGenerator(target)) {
            json.disable(JsonGenerator.Feature.AUTO_CLOSE_TARGET);
            json.disable(JsonGenerator.Feature.AUTO_CLOSE_JSON_CONTENT);
            json.writeStartObject();
            json.writeNumberField("formatVersion", 1);
            json.writeStringField("sourceDomain", table.auditDomain());
            json.writeStringField("ownerId", Long.toString(ownerId));
            json.writeStringField("sourceTable", table.code());
            json.writeStringField("batchId", Long.toString(batchId));
            json.writeStringField("objectId", Long.toString(objectId));
            json.writeStringField("recordCount", Long.toString(events.size()));
            json.writeStringField("firstOccurredAtIso", first);
            json.writeStringField("lastOccurredAtIso", last);
            json.writeArrayFieldStart("events");
            var ids = new HashSet<Long>();
            Event previous = null;
            for (Event event : events) {
                if (!ids.add(event.eventId()) || (previous != null && !isAfter(event, previous))) throw invalid();
                if (table == PlatformCreationArchivePrefetcher.SourceTable.TENANT_EVENT
                    && (event.tenantFacts() == null || !event.tenantFacts().tenantCode().equals(tenantCode))) throw invalid();
                ObjectNode row = archiveEvent(event, table);
                if (!event.sameStoredReplica(readEvent(row, table, ownerId))) throw invalid();
                JSON.writeTree(json, row);
                previous = event;
            }
            json.writeEndArray();
            json.writeEndObject();
        } catch (IOException failure) {
            throw new IllegalStateException(EVIDENCE_FAILURE);
        }
        byte[] objectSha256 = digest.digest();
        byte[] version = ("sha256:" + HexFormat.of().formatHex(objectSha256)).getBytes(StandardCharsets.US_ASCII);
        MessageDigest indexDigest = PlatformCreationArchiveVerification.digest();
        for (int ordinal = 0; ordinal < events.size(); ordinal++) {
            var index = PlatformCreationArchiveVerification.indexRow(table, ownerId, batchId, objectId,
                batchObjectOrdinal, version, ordinal, events.get(ordinal));
            PlatformCreationArchiveVerification.indexParts(indexDigest, index);
        }
        var object = new PlatformCreationArchiveMapper.ArchiveObject(objectId, batchId, batchObjectOrdinal,
            version, target.size, objectSha256, (long) events.size(), indexDigest.digest(), "COPYING", 0L, 0L, 0);
        return new WrittenArchiveObject(table, ownerId, tenantCode, object, events);
    }

    static void readVerifiedObject(InputStream stored, long batchId, long objectId, long recordCount, long size,
        byte[] sha256, PlatformCreationArchivePrefetcher.SourceTable table, long ownerId, ObjectEventConsumer consumer) {
        if (stored == null || size < 0 || sha256 == null || sha256.length != 32) throw invalid();
        MessageDigest digest = sha256();
        var source = new ArchiveObjectInput(stored, digest);
        readObject(source, batchId, objectId, recordCount, table, ownerId, consumer);
        if (source.size != size || !MessageDigest.isEqual(digest.digest(), sha256)) throw invalid();
    }

    static boolean isAfter(Event event, Event previous) {
        int order = event.occurredAtIso().compareTo(previous.occurredAtIso());
        return order > 0 || (order == 0 && event.eventId() > previous.eventId());
    }

    private static ObjectNode archiveEvent(Event event, PlatformCreationArchivePrefetcher.SourceTable table) {
        if (event.createTime() == null || event.schemaVersion() != null && event.schemaVersion() > 1) throw invalid();
        var identity = event.identity();
        var row = JSON.createObjectNode().put("eventId", Long.toString(event.eventId())).put("actorKind", event.actorKind())
            .put("operatorUserId", Objects.toString(event.operatorUserId(), null))
            .put("operatorRealName", event.operatorRealName()).put("clientIp", event.clientIp())
            .put("moduleCode", event.moduleCode()).put("actionType", event.actionType()).put("targetType", event.targetType())
            .put("changeSummary", event.changeSummary()).put("occurredAtIso", event.occurredAtIso())
            .put("createTime", event.createTime().toString()).put("sourceNamespace", base64(identity.namespace()))
            .put("sourceEventKey", base64(identity.eventKey())).put("sourceSubeventPresent", identity.subeventPresent())
            .put("sourceSubeventKey", base64(identity.subeventKey())).put("sourceIdentityHash", base64(identity.hash()));
        if (table == PlatformCreationArchivePrefetcher.SourceTable.TENANT_EVENT) {
            var facts = event.tenantFacts();
            row.put("eventSchemaVersion", event.schemaVersion()).put("tenantCode", facts.tenantCode())
                .put("tenantName", facts.tenantName()).put("operatorUsername", archiveText(event.operatorUsername()))
                .put("targetCode", archiveText(event.targetCode())).put("crossTenant", facts.crossTenant())
                .put("sourceTenantCode", facts.sourceTenantCode());
            row.set("beforeSnapshot", event.beforeState());
            row.set("afterSnapshot", event.afterState());
        } else {
            row.put("operatorUsername", base64(event.operatorUsername())).put("targetCode", base64(event.targetCode()));
            row.set("beforeState", event.beforeState());
            row.set("afterState", event.afterState());
            if (table == PlatformCreationArchivePrefetcher.SourceTable.IDENTITY) {
                var facts = event.identityFacts();
                if (facts == null) throw invalid();
                row.put("subjectUserId", Objects.toString(facts.subjectUserId(), null))
                    .put("subjectUsername", base64(facts.subjectUsername())).put("attemptedUsername", base64(facts.attemptedUsername()));
            } else {
                row.put("eventSchemaVersion", event.schemaVersion()).put("resultCode", event.resultCode())
                    .put("traceId", base64(event.traceId()));
            }
        }
        return row;
    }

    private static String base64(byte[] bytes) {
        return bytes == null ? null : Base64.getEncoder().encodeToString(bytes);
    }

    private static String archiveText(byte[] bytes) {
        if (bytes == null) return null;
        try {
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException failure) {
            throw invalid();
        }
    }

    private static final class ArchiveObjectOutput extends DigestOutputStream {
        private long size;

        ArchiveObjectOutput(OutputStream destination, MessageDigest digest) { super(destination, digest); }

        @Override public void write(int value) throws IOException {
            super.write(value);
            size = Math.incrementExact(size);
        }

        @Override public void write(byte[] bytes, int offset, int length) throws IOException {
            super.write(bytes, offset, length);
            size = Math.addExact(size, length);
        }
    }

    private static final class ArchiveObjectInput extends DigestInputStream {
        private long size;

        ArchiveObjectInput(InputStream source, MessageDigest digest) { super(source, digest); }

        @Override public int read() throws IOException {
            int value = super.read();
            if (value >= 0) size = Math.incrementExact(size);
            return value;
        }

        @Override public int read(byte[] bytes, int offset, int length) throws IOException {
            int count = super.read(bytes, offset, length);
            if (count > 0) size = Math.addExact(size, count);
            return count;
        }
    }

    private static Event readEvent(JsonNode row, PlatformCreationArchivePrefetcher.SourceTable table, long ownerId) {
        if (row == null || !row.isObject()) throw invalid();
        Integer schemaVersion = null;
        IdentityFacts identityFacts = null;
        TenantFacts tenantFacts = null;
        if (table == PlatformCreationArchivePrefetcher.SourceTable.IDENTITY) {
            requireFields(row, IDENTITY_EVENT_FIELDS);
            identityFacts = new IdentityFacts(nullableId(row, "subjectUserId"), nullableBytes(row, "subjectUsername"),
                nullableBytes(row, "attemptedUsername"));
        } else {
            JsonNode version = row.get("eventSchemaVersion");
            if (version == null || !version.isInt() || version.intValue() < 0) throw invalid();
            schemaVersion = version.intValue();
            if (table == PlatformCreationArchivePrefetcher.SourceTable.TENANT_EVENT) {
                requireFields(row, TENANT_EVENT_FIELDS);
                tenantFacts = new TenantFacts(requiredText(row, "tenantCode"), requiredText(row, "tenantName"),
                    nullableInt(row, "crossTenant"), nullableText(row, "sourceTenantCode"));
            } else if (schemaVersion <= 1) requireFields(row, EVENT_FIELDS);
            else for (String required : EVENT_FIELDS) if (!row.has(required)) throw invalid();
        }
        Long operatorId = nullableId(row, "operatorUserId");
        Integer presence = nullableInt(row, "sourceSubeventPresent");
        Identity identity = new Identity(nullableBytes(row, "sourceNamespace"), nullableBytes(row, "sourceEventKey"),
            presence, nullableBytes(row, "sourceSubeventKey"), nullableBytes(row, "sourceIdentityHash"),
            table.auditDomain(), ownerId);
        LocalDateTime createTime;
        try {
            createTime = LocalDateTime.parse(requiredText(row, "createTime"));
        } catch (RuntimeException failure) {
            throw invalid();
        }
        if (tenantFacts != null) {
            return new Event(positiveId(requiredText(row, "eventId")), schemaVersion, requiredText(row, "actorKind"),
                operatorId, utf8(nullableText(row, "operatorUsername")), nullableText(row, "operatorRealName"),
                nullableText(row, "clientIp"), requiredText(row, "moduleCode"), requiredText(row, "actionType"),
                requiredText(row, "targetType"), utf8(requiredText(row, "targetCode")), null, requiredText(row, "changeSummary"),
                row.get("beforeSnapshot"), row.get("afterSnapshot"), null, requiredText(row, "occurredAtIso"), createTime,
                identity, null, tenantFacts);
        }
        return new Event(positiveId(requiredText(row, "eventId")), schemaVersion, requiredText(row, "actorKind"),
            operatorId, nullableBytes(row, "operatorUsername"), nullableText(row, "operatorRealName"),
            nullableText(row, "clientIp"), requiredText(row, "moduleCode"), requiredText(row, "actionType"),
            requiredText(row, "targetType"), identityFacts == null ? requiredBytes(row, "targetCode") : nullableBytes(row, "targetCode"),
            identityFacts == null ? requiredText(row, "resultCode") : null, requiredText(row, "changeSummary"),
            row.get("beforeState"), row.get("afterState"), identityFacts == null ? nullableBytes(row, "traceId") : null,
            requiredText(row, "occurredAtIso"), createTime, identity, identityFacts);
    }

    static Event tenantEvent(TenantAuditEventRow.StoredEvent row, long ownerId, String tenantCode) {
        if (row == null || row.eventId() == null || row.createTime() == null || !tenantCode.equals(row.tenantCode())) throw invalid();
        var identity = new Identity(row.sourceNamespace(), row.sourceEventKey(), row.sourceSubeventPresent(),
            row.sourceSubeventKey(), row.sourceIdentityHash(), "TENANT", ownerId);
        var tenant = new TenantFacts(row.tenantCode(), row.tenantName(), row.crossTenant(), row.sourceTenantCode());
        return new Event(row.eventId(), row.eventSchemaVersion(), row.actorKind(), row.operatorUserId(),
            utf8(row.operatorUsername()), row.operatorRealName(), row.clientIp(), row.moduleCode(), row.actionType(),
            row.targetType(), utf8(row.targetCode()), null, row.changeSummary(), rawJson(row.beforeSnapshot()),
            rawJson(row.afterSnapshot()), null, row.occurredAtIso(), row.createTime(), identity, null, tenant);
    }

    static Event proposedTenantEvent(TenantAuditEventRow row, TenantTableRouteService.AuditSourceColumns source) {
        if (row == null || source == null || source.tenantOwnerId() == null) throw invalid();
        var identity = new Identity(source.namespace(), source.eventKey(), source.subeventPresent(), source.subeventKey(),
            source.identityHash(), "TENANT", source.tenantOwnerId());
        var tenant = new TenantFacts(row.tenantCode(), row.tenantName(), row.crossTenant(), row.sourceTenantCode());
        return new Event(row.eventId(), 1, row.actorKind(), row.operatorUserId(), utf8(row.operatorUsername()),
            row.operatorRealName(), row.clientIp(), row.moduleCode(), row.actionType(), row.targetType(), utf8(row.targetCode()),
            null, row.changeSummary(), currentJsonObject(row.beforeSnapshot()), currentJsonObject(row.afterSnapshot()), null,
            row.occurredAtIso(), null, identity, null, tenant);
    }

    private static byte[] utf8(String value) {
        if (value == null) return null;
        if (!StandardCharsets.UTF_8.newEncoder().canEncode(value)) throw invalid();
        return value.getBytes(StandardCharsets.UTF_8);
    }

    static void part(MessageDigest digest, byte[] value) {
        digest.update((byte) (value == null ? 0 : 1));
        digest.update(ByteBuffer.allocate(Long.BYTES).putLong(value == null ? 0L : value.length).array());
        if (value != null) digest.update(value);
    }

    static MessageDigest sha256() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException unavailable) { throw new IllegalStateException(EVIDENCE_FAILURE); }
    }

    private static void requireFields(JsonNode node, Set<String> expected) {
        if (node == null || !node.isObject() || node.size() != expected.size()) throw invalid();
        Iterator<String> names = node.fieldNames();
        while (names.hasNext()) if (!expected.contains(names.next())) throw invalid();
    }

    private static String requiredText(JsonNode node, String field) {
        String value = nullableText(node, field);
        if (value == null) throw invalid();
        return value;
    }

    private static String nullableText(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) return null;
        if (!value.isTextual() || !StandardCharsets.UTF_8.newEncoder().canEncode(value.textValue())) throw invalid();
        return value.textValue();
    }

    private static byte[] requiredBytes(JsonNode node, String field) {
        byte[] value = nullableBytes(node, field);
        if (value == null) throw invalid();
        return value;
    }

    private static byte[] nullableBytes(JsonNode node, String field) {
        String value = nullableText(node, field);
        if (value == null) return null;
        try {
            byte[] decoded = Base64.getDecoder().decode(value);
            if (!Base64.getEncoder().encodeToString(decoded).equals(value)) throw invalid();
            return decoded;
        } catch (IllegalArgumentException failure) {
            throw invalid();
        }
    }

    private static Integer nullableInt(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) return null;
        if (!value.isInt()) throw invalid();
        return value.intValue();
    }

    private static Long nullableId(JsonNode node, String field) {
        String value = nullableText(node, field);
        return value == null ? null : positiveId(value);
    }

    private static long positiveId(String value) {
        long result = nonnegativeId(value);
        if (result == 0) throw invalid();
        return result;
    }

    private static long nonnegativeId(String value) {
        if (value == null || !value.matches("0|[1-9][0-9]*")) throw invalid();
        try { return Long.parseLong(value); }
        catch (NumberFormatException failure) { throw invalid(); }
    }

    private static void requireUtcSecond(String value) {
        try {
            if (value == null || value.length() != 20 || !Instant.parse(value).toString().equals(value)) throw invalid();
        } catch (RuntimeException failure) { throw invalid(); }
    }

    private static boolean ascii(byte[] value) {
        for (byte element : value) if ((element & 0x80) != 0) return false;
        return true;
    }

    private static byte[] copy(byte[] value) { return value == null ? null : value.clone(); }
    private static InvalidArchiveEvidence invalid() { return new InvalidArchiveEvidence(); }

    static final class InvalidArchiveEvidence extends IllegalStateException {
        private InvalidArchiveEvidence() { super(EVIDENCE_FAILURE); }
    }
}
