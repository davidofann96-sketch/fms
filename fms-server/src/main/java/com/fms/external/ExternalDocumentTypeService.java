package com.fms.external;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
class ExternalDocumentTypeService {
    private static final Map<String, String> STANDARD_NAMES = Map.ofEntries(
        Map.entry("PURCHASE_IN", "采购入库"), Map.entry("PURCHASE_RETURN", "采购退货"),
        Map.entry("SALE_OUT", "销售出库"), Map.entry("SALE_RETURN", "销售退货"),
        Map.entry("RECEIPT", "收款到账"), Map.entry("PAYMENT", "付款支出"),
        Map.entry("EXPENSE", "费用类单据"), Map.entry("OTHER_INCOME", "其他收入"),
        Map.entry("OTHER_EXPENSE", "其他支出"), Map.entry("TRANSFER", "内部转账"),
        Map.entry("PURCHASE_ORDER", "采购订单"), Map.entry("SALES_ORDER", "销售订单"),
        Map.entry("QUOTATION", "报价单"), Map.entry("GENERAL_JOURNAL", "总账分录"),
        Map.entry("INVENTORY_OTHER_RECEIPT", "库存其他入库"),
        Map.entry("INVENTORY_OTHER_ISSUE", "库存其他出库"),
        Map.entry("CUSTOMER_REFUND", "客户退款"), Map.entry("SUPPLIER_REFUND", "供应商退款"),
        Map.entry("INVENTORY_TRANSFER", "库存调拨"), Map.entry("PURCHASE_INVOICE", "采购发票"),
        Map.entry("SALES_INVOICE", "销售发票"), Map.entry("PURCHASE_CREDIT_NOTE", "采购贷项通知"),
        Map.entry("SALES_CREDIT_NOTE", "销售贷项通知")
    );
    private static final Map<String, String> STANDARD_IMPACTS = Map.ofEntries(
        Map.entry("PURCHASE_IN", "VOUCHER_SOURCE"), Map.entry("PURCHASE_RETURN", "VOUCHER_SOURCE"),
        Map.entry("SALE_OUT", "VOUCHER_SOURCE"), Map.entry("SALE_RETURN", "VOUCHER_SOURCE"),
        Map.entry("RECEIPT", "VOUCHER_SOURCE"), Map.entry("PAYMENT", "VOUCHER_SOURCE"),
        Map.entry("EXPENSE", "VOUCHER_SOURCE"), Map.entry("OTHER_INCOME", "VOUCHER_SOURCE"),
        Map.entry("OTHER_EXPENSE", "VOUCHER_SOURCE"), Map.entry("TRANSFER", "VOUCHER_SOURCE"),
        Map.entry("PURCHASE_ORDER", "REFERENCE_ONLY"), Map.entry("SALES_ORDER", "REFERENCE_ONLY"),
        Map.entry("QUOTATION", "REFERENCE_ONLY"),
        Map.entry("GENERAL_JOURNAL", "VOUCHER_SOURCE"),
        Map.entry("INVENTORY_OTHER_RECEIPT", "VOUCHER_SOURCE"),
        Map.entry("INVENTORY_OTHER_ISSUE", "VOUCHER_SOURCE"),
        Map.entry("CUSTOMER_REFUND", "VOUCHER_SOURCE"), Map.entry("SUPPLIER_REFUND", "VOUCHER_SOURCE"),
        Map.entry("INVENTORY_TRANSFER", "REFERENCE_ONLY"), Map.entry("PURCHASE_INVOICE", "REFERENCE_ONLY"),
        Map.entry("SALES_INVOICE", "REFERENCE_ONLY"), Map.entry("PURCHASE_CREDIT_NOTE", "REFERENCE_ONLY"),
        Map.entry("SALES_CREDIT_NOTE", "REFERENCE_ONLY")
    );
    private static final Set<String> STANDARD_CODES = STANDARD_NAMES.keySet();
    private static final List<ExternalDocumentFieldDefinition> COMMON_FIELDS = List.of(
        new ExternalDocumentFieldDefinition("request_id", ExternalDocumentFieldType.STRING, true, 64, null, null),
        new ExternalDocumentFieldDefinition("source_no", ExternalDocumentFieldType.STRING, true, 128, null, null),
        new ExternalDocumentFieldDefinition("source_version", ExternalDocumentFieldType.INTEGER, true, null, 10, 0),
        new ExternalDocumentFieldDefinition("action", ExternalDocumentFieldType.STRING, true, 16, null, null),
        new ExternalDocumentFieldDefinition("doc_type", ExternalDocumentFieldType.STRING, true, 64, null, null),
        new ExternalDocumentFieldDefinition("schema_version", ExternalDocumentFieldType.INTEGER, true, null, 10, 0),
        new ExternalDocumentFieldDefinition("biz_date", ExternalDocumentFieldType.DATE, true, null, null, null),
        new ExternalDocumentFieldDefinition("currency", ExternalDocumentFieldType.STRING, true, 3, null, null),
        new ExternalDocumentFieldDefinition("amount", ExternalDocumentFieldType.DECIMAL, true, null, 18, 2),
        new ExternalDocumentFieldDefinition("tax_amount", ExternalDocumentFieldType.DECIMAL, false, null, 18, 2),
        new ExternalDocumentFieldDefinition("summary", ExternalDocumentFieldType.STRING, true, 512, null, null)
    );

    private record StoredType(
        String tenantCode,
        ExternalDocumentTypeDefinition definition,
        String sourceKind,
        String status
    ) {}

    private final Map<String, StoredType> memory = new ConcurrentHashMap<>();
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    ExternalDocumentTypeService() {
        this.jdbcTemplate = null;
        this.objectMapper = new ObjectMapper().findAndRegisterModules();
    }

    @Autowired
    ExternalDocumentTypeService(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    List<ExternalDocumentTypeDefinition> standardDefinitions() {
        return STANDARD_CODES.stream().sorted()
            .map(code -> new ExternalDocumentTypeDefinition(
                code, 1, true, COMMON_FIELDS, STANDARD_NAMES.get(code), STANDARD_IMPACTS.get(code)
            ))
            .toList();
    }

    synchronized List<DocumentTypeOption> list(String tenantCode) {
        List<DocumentTypeOption> result = new ArrayList<>();
        STANDARD_CODES.stream().sorted().forEach(code -> result.add(option(
            new StoredType(tenantCode, standard(code), "SYSTEM", "PUBLISHED")
        )));
        if (jdbcTemplate == null) {
            memory.values().stream()
                .filter(item -> item.tenantCode().equals(tenantCode))
                .sorted(Comparator.comparing((StoredType item) -> item.definition().code())
                    .thenComparing(item -> item.definition().schemaVersion(), Comparator.reverseOrder()))
                .map(this::option)
                .forEach(result::add);
        } else {
            result.addAll(jdbcTemplate.query("""
                SELECT type_code, type_name, schema_version, schema_json, source_kind, status,
                       accounting_impact
                FROM external_document_type
                WHERE tenant_code = ? ORDER BY type_code, schema_version DESC
                """, (rs, rowNum) -> option(new StoredType(
                tenantCode,
                new ExternalDocumentTypeDefinition(
                    rs.getString("type_code"), rs.getInt("schema_version"), false,
                    readFields(rs.getString("schema_json")), rs.getString("type_name"),
                    rs.getString("accounting_impact")
                ),
                rs.getString("source_kind"), rs.getString("status")
            )), tenantCode));
        }
        return List.copyOf(result);
    }

    /**
     * Low-level compatibility helper used by schema/runtime unit tests. New UI/API
     * flows use createDraft so a type cannot become active before publication.
     */
    ExternalDocumentTypeDefinition registerCustom(String tenantCode, ExternalDocumentTypeDefinition definition) {
        return registerCustom(tenantCode, definition.name(), definition);
    }

    ExternalDocumentTypeDefinition registerCustom(
        String tenantCode,
        String typeName,
        ExternalDocumentTypeDefinition definition
    ) {
        ExternalDocumentTypeDefinition normalized = normalize(tenantCode, typeName, definition);
        persist(tenantCode, normalized, "PUBLISHED");
        return normalized;
    }

    synchronized DocumentTypeOption createDraft(String tenantCode, ExternalDocumentTypeCommand command) {
        ExternalDocumentTypeDefinition definition = normalize(
            tenantCode, command == null ? null : command.name(), fromCommand(command, false)
        );
        ensureCodeVersionAvailable(tenantCode, definition.code(), definition.schemaVersion());
        persist(tenantCode, definition, "DRAFT");
        return detail(tenantCode, definition.code(), definition.schemaVersion());
    }

    synchronized DocumentTypeOption updateDraft(
        String tenantCode, String code, int schemaVersion, ExternalDocumentTypeCommand command
    ) {
        StoredType current = requireStored(tenantCode, code, schemaVersion);
        requireEnterprise(current);
        requireStatus(current, "DRAFT", "只有草稿单据类型可以编辑");
        if (command == null || !code.equals(command.code()) || schemaVersion != command.schemaVersion()) {
            throw new IllegalArgumentException("编辑草稿不得修改类型编码或字段模型版本");
        }
        ExternalDocumentTypeDefinition definition = normalize(
            tenantCode, command.name(), fromCommand(command, false), true
        );
        if (jdbcTemplate == null) {
            memory.put(key(tenantCode, code, schemaVersion),
                new StoredType(tenantCode, definition, "ENTERPRISE", "DRAFT"));
        } else {
            int affected = jdbcTemplate.update("""
                UPDATE external_document_type
                SET type_name = ?, schema_json = ?, accounting_impact = ?
                WHERE tenant_code = ? AND type_code = ? AND schema_version = ? AND status = 'DRAFT'
                """, definition.name(), write(definition.fields()), definition.accountingImpact(),
                tenantCode, code, schemaVersion);
            if (affected != 1) throw new IllegalArgumentException("单据类型草稿状态已变化");
        }
        return detail(tenantCode, code, schemaVersion);
    }

    synchronized DocumentTypeOption publish(String tenantCode, String code, int schemaVersion) {
        StoredType current = requireStored(tenantCode, code, schemaVersion);
        requireEnterprise(current);
        requireStatus(current, "DRAFT", "只有草稿单据类型可以发布");
        setStatus(tenantCode, code, schemaVersion, "PUBLISHED");
        return detail(tenantCode, code, schemaVersion);
    }

    synchronized DocumentTypeOption copyAsDraft(String tenantCode, String code, int schemaVersion) {
        ExternalDocumentTypeDefinition source;
        if (STANDARD_CODES.contains(code)) {
            if (schemaVersion != 1) throw new IllegalArgumentException("系统标准单据类型版本不存在");
            source = standard(code);
        } else {
            StoredType current = requireStored(tenantCode, code, schemaVersion);
            requireEnterprise(current);
            if ("DRAFT".equals(current.status())) throw new IllegalArgumentException("草稿单据类型无需复制");
            source = current.definition();
        }
        int nextVersion = nextSchemaVersion(tenantCode, code);
        ExternalDocumentTypeDefinition definition = new ExternalDocumentTypeDefinition(
            source.code(), nextVersion, false, source.fields(), source.name(), source.accountingImpact()
        );
        persist(tenantCode, definition, "DRAFT");
        return detail(tenantCode, code, nextVersion);
    }

    synchronized DocumentTypeOption retire(String tenantCode, String code, int schemaVersion) {
        StoredType current = requireStored(tenantCode, code, schemaVersion);
        requireEnterprise(current);
        requireStatus(current, "PUBLISHED", "只有已发布单据类型可以停用");
        setStatus(tenantCode, code, schemaVersion, "RETIRED");
        return detail(tenantCode, code, schemaVersion);
    }

    synchronized void deleteDraft(String tenantCode, String code, int schemaVersion) {
        StoredType current = requireStored(tenantCode, code, schemaVersion);
        requireEnterprise(current);
        requireStatus(current, "DRAFT", "只有草稿单据类型可以删除");
        List<DocumentTypeReference> refs = references(tenantCode, code, schemaVersion);
        if (!refs.isEmpty()) throw new IllegalArgumentException("已被业务版本引用的单据类型不得删除");
        if (jdbcTemplate == null) {
            memory.remove(key(tenantCode, code, schemaVersion));
        } else {
            int affected = jdbcTemplate.update("""
                DELETE FROM external_document_type
                WHERE tenant_code = ? AND type_code = ? AND schema_version = ? AND status = 'DRAFT'
                """, tenantCode, code, schemaVersion);
            if (affected != 1) throw new IllegalArgumentException("单据类型草稿状态已变化");
        }
    }

    DocumentTypeOption detail(String tenantCode, String code, int schemaVersion) {
        if (STANDARD_CODES.contains(code) && schemaVersion == 1) {
            return option(new StoredType(tenantCode, standard(code), "SYSTEM", "PUBLISHED"));
        }
        return findStored(tenantCode, code, schemaVersion).map(this::option).orElse(null);
    }

    List<DocumentTypeReference> references(String tenantCode, String code, int schemaVersion) {
        if (jdbcTemplate == null) return List.of();
        return jdbcTemplate.query("""
            SELECT reference_type, reference_id, description
            FROM (
              SELECT 'MAPPING_RULE' AS reference_type,
                     CAST(id AS CHAR) AS reference_id,
                     CONCAT('映射规则版本 V', version_no) AS description,
                     create_time AS referenced_at
              FROM external_mapping_rule_version
              WHERE tenant_code = ? AND doc_type = ?
              UNION ALL
              SELECT 'EXTERNAL_DOCUMENT' AS reference_type,
                     CAST(edv.id AS CHAR) AS reference_id,
                     CONCAT('外部单据版本 ', edv.source_version) AS description,
                     edv.create_time AS referenced_at
              FROM external_document_version edv
              JOIN external_document ed ON ed.id = edv.document_id
              WHERE ed.tenant_code = ? AND edv.doc_type = ? AND edv.schema_version = ?
            ) refs
            ORDER BY referenced_at DESC, reference_id
            """, (rs, rowNum) -> new DocumentTypeReference(
            rs.getString("reference_type"), rs.getString("reference_id"), rs.getString("description")
        ), tenantCode, code, tenantCode, code, schemaVersion);
    }

    Optional<ExternalDocumentTypeDefinition> find(String tenantCode, String code, int schemaVersion) {
        if (STANDARD_CODES.contains(code) && schemaVersion == 1) {
            return Optional.of(standard(code));
        }
        return findStored(tenantCode, code, schemaVersion)
            .filter(item -> "PUBLISHED".equals(item.status()))
            .map(StoredType::definition);
    }

    void validate(String tenantCode, String code, int schemaVersion, Map<String, ?> payload) {
        ExternalDocumentTypeDefinition definition = find(tenantCode, code, schemaVersion)
            .orElseThrow(() -> new IllegalArgumentException("单据类型或字段模型版本不存在"));
        @SuppressWarnings("unchecked") Map<String, Object> values = (Map<String, Object>) payload;
        new ExternalDocumentSchemaValidator().validate(definition, values);
    }

    private ExternalDocumentTypeDefinition fromCommand(ExternalDocumentTypeCommand command, boolean systemTemplate) {
        if (command == null) throw new IllegalArgumentException("单据类型内容不能为空");
        return new ExternalDocumentTypeDefinition(
            command.code(), command.schemaVersion(), systemTemplate, command.fields(),
            command.name(), command.accountingImpact()
        );
    }

    private ExternalDocumentTypeDefinition normalize(
        String tenantCode, String typeName, ExternalDocumentTypeDefinition definition
    ) {
        return normalize(tenantCode, typeName, definition, false);
    }

    private ExternalDocumentTypeDefinition normalize(
        String tenantCode,
        String typeName,
        ExternalDocumentTypeDefinition definition,
        boolean allowStandardCode
    ) {
        validateDefinition(tenantCode, definition, allowStandardCode);
        String name = typeName == null || typeName.isBlank() ? definition.name() : typeName.trim();
        if (name == null || name.isBlank() || name.length() > 128) {
            throw new IllegalArgumentException("自定义单据类型名称不能为空且不能超过 128 个字符");
        }
        String impact = definition.accountingImpact();
        if (impact == null || impact.isBlank()) impact = "REFERENCE_ONLY";
        impact = impact.trim().toUpperCase(Locale.ROOT);
        if (!impact.equals("VOUCHER_SOURCE") && !impact.equals("REFERENCE_ONLY")) {
            throw new IllegalArgumentException("会计影响只能是凭证来源或仅业务参考");
        }
        return new ExternalDocumentTypeDefinition(
            definition.code(), definition.schemaVersion(), false, definition.fields(), name, impact
        );
    }

    private void validateDefinition(String tenantCode, ExternalDocumentTypeDefinition definition) {
        validateDefinition(tenantCode, definition, false);
    }

    private void validateDefinition(
        String tenantCode, ExternalDocumentTypeDefinition definition, boolean allowStandardCode
    ) {
        if (tenantCode == null || tenantCode.isBlank()) throw new IllegalArgumentException("tenantCode 不能为空");
        if (definition == null || definition.code() == null) {
            throw new IllegalArgumentException("自定义单据类型编码必须以 CUSTOM_ 开头");
        }
        boolean customCode = definition.code().matches("^CUSTOM_[A-Z0-9_]{1,55}$");
        boolean standardCode = allowStandardCode && STANDARD_CODES.contains(definition.code());
        if (!customCode && !standardCode) {
            throw new IllegalArgumentException("自定义单据类型编码必须以 CUSTOM_ 开头");
        }
        if (definition.schemaVersion() < 1 || definition.systemTemplate()) {
            throw new IllegalArgumentException("自定义单据类型版本或模板标识不合法");
        }
        long uniqueFieldCount = definition.fields().stream().map(ExternalDocumentFieldDefinition::name)
            .filter(name -> name != null && !name.isBlank()).distinct().count();
        if (uniqueFieldCount != definition.fields().size()) {
            throw new IllegalArgumentException("自定义单据字段名称不能为空或重复");
        }
        definition.fields().forEach(field -> {
            // 系统模板的公共字段已经由模板定义校验；企业副本保留这些快照字段时，
            // 不应被自定义字段校验规则（例如整数字段精度）误判为非法。
            if (allowStandardCode && STANDARD_CODES.contains(definition.code())
                && COMMON_FIELDS.contains(field)) {
                return;
            }
            validateFieldMetadata(field);
        });
    }

    private void validateFieldMetadata(ExternalDocumentFieldDefinition field) {
        if (field.type() == null) {
            throw new IllegalArgumentException("字段类型不能为空");
        }
        switch (field.type()) {
            case STRING -> {
                if (field.maxLength() == null || field.maxLength() < 1 || field.maxLength() > 4096) {
                    throw new IllegalArgumentException("文本长度必须在 1 到 4096 之间");
                }
                if (field.precision() != null || field.scale() != null) {
                    throw new IllegalArgumentException("文本字段不能设置数值精度");
                }
            }
            case DECIMAL -> {
                if (field.maxLength() != null) {
                    throw new IllegalArgumentException("小数字段不能设置文本长度");
                }
                if (field.precision() == null || field.precision() < 1 || field.precision() > 38) {
                    throw new IllegalArgumentException("小数字段总位数必须在 1 到 38 之间");
                }
                if (field.scale() == null || field.scale() < 0) {
                    throw new IllegalArgumentException("小数字段小数位不能小于 0");
                }
                if (field.scale() > field.precision()) {
                    throw new IllegalArgumentException("小数位不能大于总位数");
                }
            }
            case INTEGER -> requireNoFieldConstraints(field, "整数字段");
            case DATE -> requireNoFieldConstraints(field, "日期字段");
            case BOOLEAN -> requireNoFieldConstraints(field, "是/否字段");
        }
    }

    private void requireNoFieldConstraints(ExternalDocumentFieldDefinition field, String fieldTypeName) {
        if (field.maxLength() != null || field.precision() != null || field.scale() != null) {
            throw new IllegalArgumentException(fieldTypeName + "不能设置长度或精度");
        }
    }

    private ExternalDocumentTypeDefinition standard(String code) {
        return new ExternalDocumentTypeDefinition(
            code, 1, true, COMMON_FIELDS, STANDARD_NAMES.get(code), STANDARD_IMPACTS.get(code)
        );
    }

    private DocumentTypeOption option(StoredType stored) {
        return new DocumentTypeOption(
            stored.definition().code(), stored.definition().name(), stored.definition().schemaVersion(),
            stored.sourceKind(), stored.status(), stored.definition().fields(),
            stored.definition().accountingImpact(), references(
                stored.tenantCode(), stored.definition().code(), stored.definition().schemaVersion()
            )
        );
    }

    private Optional<StoredType> findStored(String tenantCode, String code, int schemaVersion) {
        if (jdbcTemplate == null) return Optional.ofNullable(memory.get(key(tenantCode, code, schemaVersion)));
        return jdbcTemplate.query("""
            SELECT type_code, type_name, schema_version, schema_json, source_kind, status, accounting_impact
            FROM external_document_type
            WHERE tenant_code = ? AND type_code = ? AND schema_version = ?
            """, (rs, rowNum) -> new StoredType(
            tenantCode,
            new ExternalDocumentTypeDefinition(
                rs.getString("type_code"), rs.getInt("schema_version"), false,
                readFields(rs.getString("schema_json")), rs.getString("type_name"),
                rs.getString("accounting_impact")
            ),
            rs.getString("source_kind"), rs.getString("status")
        ), tenantCode, code, schemaVersion).stream().findFirst();
    }

    private StoredType requireStored(String tenantCode, String code, int schemaVersion) {
        if (STANDARD_CODES.contains(code) && schemaVersion == 1) {
            throw new IllegalArgumentException("系统标准单据类型只读");
        }
        return findStored(tenantCode, code, schemaVersion)
            .orElseThrow(() -> new IllegalArgumentException("单据类型版本不存在"));
    }

    private void requireEnterprise(StoredType current) {
        if (!"ENTERPRISE".equals(current.sourceKind())) throw new IllegalArgumentException("系统标准单据类型只读");
    }

    private void requireStatus(StoredType current, String expected, String message) {
        if (!expected.equals(current.status())) throw new IllegalArgumentException(message);
    }

    private void ensureCodeVersionAvailable(String tenantCode, String code, int schemaVersion) {
        if (STANDARD_CODES.contains(code)) throw new IllegalArgumentException("系统标准单据类型只读");
        if (findStored(tenantCode, code, schemaVersion).isPresent()) {
            throw new IllegalArgumentException("自定义单据类型版本已存在");
        }
    }

    private int nextSchemaVersion(String tenantCode, String code) {
        int minimum = STANDARD_CODES.contains(code) ? 1 : 0;
        if (jdbcTemplate == null) {
            return memory.values().stream()
                .filter(item -> item.tenantCode().equals(tenantCode) && item.definition().code().equals(code))
                .mapToInt(item -> item.definition().schemaVersion()).max().orElse(minimum) + 1;
        }
        Integer current = jdbcTemplate.queryForObject("""
            SELECT COALESCE(MAX(schema_version), 0)
            FROM external_document_type WHERE tenant_code = ? AND type_code = ?
            """, Integer.class, tenantCode, code);
        return Math.max(current == null ? 0 : current, minimum) + 1;
    }

    private void persist(String tenantCode, ExternalDocumentTypeDefinition definition, String status) {
        if (jdbcTemplate == null) {
            memory.put(key(tenantCode, definition.code(), definition.schemaVersion()),
                new StoredType(tenantCode, definition, "ENTERPRISE", status));
            return;
        }
        try {
            jdbcTemplate.update("""
                INSERT INTO external_document_type
                  (tenant_code, type_code, type_name, accounting_impact, schema_version,
                   schema_json, source_kind, status)
                VALUES (?, ?, ?, ?, ?, ?, 'ENTERPRISE', ?)
                """, tenantCode, definition.code(), definition.name(), definition.accountingImpact(),
                definition.schemaVersion(), write(definition.fields()), status);
        } catch (org.springframework.dao.DuplicateKeyException exception) {
            throw new IllegalArgumentException("自定义单据类型版本已存在");
        }
    }

    private void setStatus(String tenantCode, String code, int schemaVersion, String status) {
        if (jdbcTemplate == null) {
            StoredType current = requireStored(tenantCode, code, schemaVersion);
            memory.put(key(tenantCode, code, schemaVersion),
                new StoredType(tenantCode, current.definition(), current.sourceKind(), status));
            return;
        }
        int affected = jdbcTemplate.update("""
            UPDATE external_document_type SET status = ?
            WHERE tenant_code = ? AND type_code = ? AND schema_version = ?
            """, status, tenantCode, code, schemaVersion);
        if (affected != 1) throw new IllegalArgumentException("单据类型状态已变化");
    }

    private String write(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("自定义单据字段模型无法序列化", exception);
        }
    }

    private List<ExternalDocumentFieldDefinition> readFields(String json) {
        try {
            return objectMapper.readValue(json, new TypeReference<>() {});
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("自定义单据字段模型无法读取", exception);
        }
    }

    private String key(String tenantCode, String code, int schemaVersion) {
        return tenantCode + "\n" + code + "\n" + schemaVersion;
    }

    record DocumentTypeReference(String referenceType, String referenceId, String description) {}

    record DocumentTypeOption(
        String code, String name, int schemaVersion, String sourceKind, String status,
        List<ExternalDocumentFieldDefinition> fields, String accountingImpact,
        List<DocumentTypeReference> references
    ) {
        DocumentTypeOption(
            String code, String name, int schemaVersion, String sourceKind, String status,
            List<ExternalDocumentFieldDefinition> fields
        ) {
            this(code, name, schemaVersion, sourceKind, status, fields,
                "SYSTEM".equals(sourceKind) ? "VOUCHER_SOURCE" : "REFERENCE_ONLY", List.of());
        }

        DocumentTypeOption {
            fields = fields == null ? List.of() : List.copyOf(fields);
            references = references == null ? List.of() : List.copyOf(references);
        }

        @JsonProperty("referenceCount")
        public int referenceCount() {
            return references.size();
        }
    }
}
