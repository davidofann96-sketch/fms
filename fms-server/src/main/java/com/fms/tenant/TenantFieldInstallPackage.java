package com.fms.tenant;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.Locale;
import java.util.Set;

/** 维护工具仅消费本次已复核字段包，包目录本身不授予数据库操作能力。 */
final class TenantFieldInstallPackage {
    static final String MANIFEST_SHA256 = "FAE5716FD8F7628C6CEE7213C65A2F9A8CAB81B6ECF67647811B30AA24C967C5";
    static final String SOURCE_SHA256 = "9A607500691C08D97287C5E8EBF5A0F724CB25AF470C0AA5B3F23909B215710B";
    static final String TEMPLATE_CODE = "V1_1_0__role_field_permission.sql";
    private static final Path ROOT = Path.of("F:/finance-system-1.0").toAbsolutePath().normalize();
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Set<String> FILES = Set.of("manifest.json", "schema.sql", "native-reference.json",
        "baseline-catalog.json", "target-catalog.json");
    private final String schemaSql;
    private final JsonNode baselineCatalog;
    private final Map<String, String> baselineReferences;
    private final String fieldReference;
    private final Set<String> publicTables;

    private TenantFieldInstallPackage(String schemaSql, JsonNode baselineCatalog, Map<String, String> baselineReferences,
            String fieldReference, Set<String> publicTables) {
        this.schemaSql = schemaSql;
        this.baselineCatalog = baselineCatalog;
        this.baselineReferences = Map.copyOf(baselineReferences);
        this.fieldReference = fieldReference;
        this.publicTables = Set.copyOf(publicTables);
    }

    static TenantFieldInstallPackage read(Path directory, String expectedManifestSha256) throws IOException {
        Path path = local(directory);
        if ((!path.startsWith(ROOT.resolve("sql/install-packages")) && !path.startsWith(ROOT.resolve("tests/tmp")))
            || !MANIFEST_SHA256.equals(expectedManifestSha256) || !Files.isDirectory(path)) throw rejected();
        try (var children = Files.list(path)) {
            if (!children.map(p -> p.getFileName().toString()).collect(java.util.stream.Collectors.toSet()).equals(FILES)) throw rejected();
        }
        byte[] manifestBytes = Files.readAllBytes(local(path.resolve("manifest.json")));
        if (!MANIFEST_SHA256.equals(sha256(manifestBytes))) throw rejected();
        JsonNode manifest = JSON.readTree(manifestBytes);
        Map<String, byte[]> contents = new HashMap<>();
        for (var entries = manifest.path("files").fields(); entries.hasNext();) {
            var entry = entries.next();
            if (!FILES.contains(entry.getKey()) || entry.getKey().equals("manifest.json")) throw rejected();
            byte[] bytes = Files.readAllBytes(local(path.resolve(entry.getKey())));
            if (!entry.getValue().asText().equals(sha256(bytes))) throw rejected();
            contents.put(entry.getKey(), bytes);
        }
        if (contents.size() != 4 || !SOURCE_SHA256.equals(sha256(contents.get("schema.sql")))) throw rejected();
        JsonNode baseline = JSON.readTree(contents.get("baseline-catalog.json"));
        Map<String, String> references = new HashMap<>();
        for (JsonNode table : baseline.path("native_structure_reference").path("baseline").path("native_structure_reference").path("tables")) {
            if (references.put(table.path("name").asText(), table.path("show_create").asText()) != null) throw rejected();
        }
        if (references.size() != 69 || !references.containsKey("schema_version")) throw rejected();
        JsonNode field = JSON.readTree(contents.get("native-reference.json"));
        if (!"role_field_permission".equals(field.path("name").asText())
            || !"tmp_expected_0070".equals(field.path("reference_name").asText())) throw rejected();
        Set<String> publicTables = new java.util.HashSet<>();
        for (JsonNode table : baseline.path("tables")) {
            if ("public".equals(table.path("ownership").asText())) publicTables.add(table.path("name").asText());
        }
        if (publicTables.size() != 22) throw rejected();
        return new TenantFieldInstallPackage(new String(contents.get("schema.sql"), StandardCharsets.UTF_8), baseline,
            references, field.path("show_create").asText(), publicTables);
    }

    JsonNode baselineCatalog() { return baselineCatalog.deepCopy(); }
    Map<String, String> baselineReferences() { return baselineReferences; }
    String fieldReference() { return fieldReference; }
    Set<String> publicTables() { return publicTables; }

    String createSql(String trustedTenantCode) {
        TenantCodeValidator.requireValid(trustedTenantCode);
        return schemaSql.replace("${tenant_code}", trustedTenantCode.toLowerCase(Locale.ROOT));
    }

    static Path local(Path value) throws IOException {
        Path path = value.toAbsolutePath().normalize();
        if (!path.startsWith(ROOT)) throw rejected();
        for (Path node = path; node != null; node = node.getParent()) {
            if (Files.exists(node) || Files.isSymbolicLink(node)) {
                if (Files.isSymbolicLink(node) || !node.toRealPath().equals(node)) throw rejected();
            }
            if (node.equals(ROOT)) break;
        }
        return path;
    }

    static String sha256(byte[] bytes) {
        try { return HexFormat.of().withUpperCase().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException("SHA256_UNAVAILABLE"); }
    }

    private static IOException rejected() { return new IOException("TENANT_FIELD_PACKAGE_REJECTED"); }
}
