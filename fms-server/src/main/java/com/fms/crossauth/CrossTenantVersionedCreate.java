package com.fms.crossauth;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fms.common.exception.BusinessException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.EnumSet;
import java.util.Set;
import org.springframework.http.HttpStatus;

/** 13新建命令的精确JSON与幂等比较来源；不把请求内容当权限证明。 */
final class CrossTenantVersionedCreate {
    private static final ObjectMapper JSON = new ObjectMapper(new JsonFactory()
        .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)).enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final Set<String> KEYS = Set.of("targetTenantId", "permissions", "permissionSemanticsVersion",
        "validFrom", "validUntil", "description", "requestKey");
    final long targetTenantId;
    final Set<CrossTenantPackageCatalog.PermissionPackage> packages;
    final String version;
    final LocalDate from, until;
    final boolean descriptionPresent;
    final String description, requestKey;

    private CrossTenantVersionedCreate(long targetTenantId, Set<CrossTenantPackageCatalog.PermissionPackage> packages,
            String version, LocalDate from, LocalDate until, boolean descriptionPresent, String description, String requestKey) {
        this.targetTenantId = targetTenantId; this.packages = Set.copyOf(packages); this.version = version;
        this.from = from; this.until = until; this.descriptionPresent = descriptionPresent;
        this.description = description; this.requestKey = requestKey;
    }

    static CrossTenantVersionedCreate parse(String body) {
        try {
            JsonNode root = JSON.readTree(body);
            if (!(root instanceof ObjectNode object)) throw invalid();
            var names = object.fieldNames();
            while (names.hasNext()) if (!KEYS.contains(names.next())) throw invalid();
            long target = positiveText(object.get("targetTenantId"));
            String version = text(object.get("permissionSemanticsVersion"));
            CrossTenantPackageCatalog.packageActions(version);
            String fromText = text(object.get("validFrom")), untilText = text(object.get("validUntil"));
            LocalDate from = LocalDate.parse(fromText), until = LocalDate.parse(untilText);
            if (!from.toString().equals(fromText) || !until.toString().equals(untilText) || until.isBefore(from)) throw invalid();
            JsonNode values = object.get("permissions");
            if (values == null || !values.isArray() || values.isEmpty()) throw invalid();
            var packages = EnumSet.noneOf(CrossTenantPackageCatalog.PermissionPackage.class);
            for (JsonNode value : values) packages.add(CrossTenantPackageCatalog.PermissionPackage.valueOf(text(value)));
            boolean descriptionPresent = object.has("description");
            JsonNode descriptionNode = object.get("description");
            String description = !descriptionPresent || descriptionNode.isNull() ? null : text(descriptionNode);
            String key = requireRequestKey(text(object.get("requestKey")));
            return new CrossTenantVersionedCreate(target, packages, version, from, until,
                descriptionPresent, description, key);
        } catch (BusinessException known) { throw known; }
        catch (RuntimeException | java.io.IOException invalid) { throw invalid(); }
    }

    record Update(long revision, Set<CrossTenantPackageCatalog.PermissionPackage> packages, String version,
        LocalDate until, boolean descriptionPresent, String description, String requestKey) {
        byte[] canonical() {
            var result = JSON.createObjectNode().put("expectedRevision", Long.toString(revision));
            var permissions = result.putArray("permissions");
            packages.stream().map(Enum::name).sorted().forEach(permissions::add);
            if (version != null) result.put("permissionSemanticsVersion", version);
            result.put("validUntil", until.toString());
            if (descriptionPresent) result.put("description", description);
            return result.toString().getBytes(StandardCharsets.UTF_8);
        }
    }

    static Update parseUpdate(String body) {
        try {
            ObjectNode object = object(body, Set.of("expectedRevision", "permissions", "permissionSemanticsVersion",
                "validUntil", "description", "requestKey"));
            long revision = positiveText(object.get("expectedRevision"));
            JsonNode permissions = object.get("permissions");
            if (permissions == null || !permissions.isArray() || permissions.isEmpty()) throw invalid();
            var packages = EnumSet.noneOf(CrossTenantPackageCatalog.PermissionPackage.class);
            for (JsonNode value : permissions) packages.add(CrossTenantPackageCatalog.PermissionPackage.valueOf(text(value)));
            String version = object.has("permissionSemanticsVersion") ? text(object.get("permissionSemanticsVersion")) : null;
            if (version != null) CrossTenantPackageCatalog.packageActions(version);
            String untilText = text(object.get("validUntil"));
            LocalDate until = LocalDate.parse(untilText);
            if (!until.toString().equals(untilText)) throw invalid();
            return new Update(revision, Set.copyOf(packages), version, until, object.has("description"),
                nullableText(object.get("description")), object.has("requestKey")
                    ? requireRequestKey(text(object.get("requestKey"))) : null);
        } catch (BusinessException known) { throw known; }
        catch (RuntimeException | java.io.IOException invalid) { throw invalid(); }
    }

    static String requireRequestKey(String key) {
        if (key == null || key.isEmpty() || !StandardCharsets.UTF_8.newEncoder().canEncode(key)
            || key.getBytes(StandardCharsets.UTF_8).length > 64) throw invalid();
        return key;
    }

    record Revoke(long revision, String reason) { }

    static Revoke parseRevoke(String body) {
        try {
            ObjectNode object = object(body, Set.of("expectedRevision", "reason"));
            return new Revoke(positiveText(object.get("expectedRevision")), nullableText(object.get("reason")));
        } catch (BusinessException known) { throw known; }
        catch (RuntimeException | java.io.IOException invalid) { throw invalid(); }
    }

    private static ObjectNode object(String body, Set<String> keys) throws java.io.IOException {
        if (!(JSON.readTree(body) instanceof ObjectNode object)) throw invalid();
        var names = object.fieldNames();
        while (names.hasNext()) if (!keys.contains(names.next())) throw invalid();
        return object;
    }

    private static String nullableText(JsonNode value) {
        return value == null || value.isNull() ? null : text(value);
    }

    byte[] canonical(long sourceTenantId) {
        if (sourceTenantId <= 0) throw invalid();
        ObjectNode result = JSON.createObjectNode();
        result.put("sourceTenantId", Long.toString(sourceTenantId));
        result.put("targetTenantId", Long.toString(targetTenantId));
        var selected = result.putArray("permissions");
        packages.stream().map(Enum::name).sorted().forEach(selected::add);
        result.put("permissionSemanticsVersion", version);
        result.put("validFrom", from.toString()); result.put("validUntil", until.toString());
        if (descriptionPresent) {
            if (description == null) result.putNull("description"); else result.put("description", description);
        }
        return result.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static long positiveText(JsonNode value) {
        String number = text(value);
        if (!number.matches("[1-9][0-9]{0,18}")) throw invalid();
        long parsed = Long.parseLong(number);
        if (parsed <= 0 || !Long.toString(parsed).equals(number)) throw invalid();
        return parsed;
    }
    private static String text(JsonNode value) {
        if (value == null || !value.isTextual()) throw invalid();
        return value.textValue();
    }
    private static BusinessException invalid() {
        return new BusinessException(90130001, "跨企业授权输入无效", HttpStatus.BAD_REQUEST);
    }
}
