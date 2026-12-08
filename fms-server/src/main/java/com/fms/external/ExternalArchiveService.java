package com.fms.external;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.common.exception.BusinessException;
import com.fms.tenant.TenantLifecycleFenceRepository;
import com.fms.tenant.TenantLifecycleFenceState;
import com.fms.tenant.TenantStatus;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantTableRouteService.VoucherArchiveReadScope;
import java.util.Arrays;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 外部接入关系数据的显式归档清单；凭据表只参与删除，不进入归档内容。 */
@Service
public class ExternalArchiveService {
    private static final String RELATIONAL_INTEGRITY_FAILURE =
        "外部接入关系完整性校验失败，禁止归档、删除或重置";
    private static final List<String> REQUIRED_TABLES = List.of(
        "external_request_event",
        "external_document",
        "external_document_version",
        "external_voucher_link",
        "external_document_type",
        "external_mapping_rule_version",
        "external_attachment",
        "external_outbox",
        "external_client",
        "external_client_key",
        "external_attachment_delete_authorization",
        "external_attachment_delete_authorization_item",
        "external_attachment_delete_task"
    );
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final AttachmentObjectStore attachmentObjectStore;
    private final ExternalAttachmentDeleteTaskService attachmentDeleteTaskService;
    private final ExternalAttachmentDeleteAuthorizationRepository authorizationRepository;
    private final TenantLifecycleFenceRepository lifecycleFence;

    @Autowired
    public ExternalArchiveService(
        JdbcTemplate jdbcTemplate,
        ObjectMapper objectMapper,
        AttachmentObjectStore attachmentObjectStore,
        ExternalAttachmentDeleteTaskService attachmentDeleteTaskService,
        ExternalAttachmentDeleteAuthorizationRepository authorizationRepository,
        TenantLifecycleFenceRepository lifecycleFence
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.attachmentObjectStore = attachmentObjectStore;
        this.attachmentDeleteTaskService = attachmentDeleteTaskService;
        this.authorizationRepository = authorizationRepository;
        this.lifecycleFence = lifecycleFence;
    }

    /** Compatibility constructor for isolated tests that do not build Spring repositories. */
    public ExternalArchiveService(
        JdbcTemplate jdbcTemplate,
        ObjectMapper objectMapper,
        AttachmentObjectStore attachmentObjectStore,
        ExternalAttachmentDeleteTaskService attachmentDeleteTaskService
    ) {
        this(jdbcTemplate, objectMapper, attachmentObjectStore, attachmentDeleteTaskService, null, null);
    }

    public ExternalArchiveSnapshot snapshot(String tenantCode) {
        throw new TenantLifecycleFenceException("外部归档必须持有可信企业凭证读取范围");
    }

    public ExternalArchiveSnapshot snapshot(String tenantCode, VoucherArchiveReadScope scope) {
        requireVoucherScope(tenantCode, scope);
        verifyAvailable();
        verifyRelationalIntegrity(tenantCode, scope);
        List<ArchiveCategory> categories = new ArrayList<>();
        categories.add(category("external_request_events", jdbcTemplate.queryForList("""
            SELECT id, request_id, source_code, source_no, source_version, action,
                   body_sha256, outcome, error_code, create_time
            FROM external_request_event
            WHERE tenant_code = ? ORDER BY id
            """, tenantCode)));
        categories.add(category("external_documents", jdbcTemplate.queryForList("""
            SELECT id, source_code, source_no, current_version, document_status,
                   current_voucher_id, management_mode, update_time
            FROM external_document
            WHERE tenant_code = ? ORDER BY id
            """, tenantCode)));
        categories.add(category("external_document_versions", jdbcTemplate.queryForList("""
            SELECT v.id, v.document_id, v.source_version, v.request_event_id,
                   v.doc_type, v.schema_version, v.biz_date, v.amount, v.tax_amount,
                   v.normalized_payload, v.create_time
            FROM external_document_version v
            JOIN external_document d ON d.id = v.document_id
            WHERE d.tenant_code = ? ORDER BY v.id
            """, tenantCode)));
        categories.add(category("external_rule_mapping_snapshots", jdbcTemplate.queryForList("""
            SELECT v.id AS document_version_id, v.rule_snapshot,
                   v.subject_snapshot, v.mapping_snapshot
            FROM external_document_version v
            JOIN external_document d ON d.id = v.document_id
            WHERE d.tenant_code = ? ORDER BY v.id
            """, tenantCode)));
        categories.add(category("external_voucher_links", jdbcTemplate.queryForList("""
            SELECT l.id, l.document_version_id, l.voucher_id, l.link_type, l.create_time
            FROM external_voucher_link l
            JOIN external_document_version v ON v.id = l.document_version_id
            JOIN external_document d ON d.id = v.document_id
            WHERE d.tenant_code = ? ORDER BY l.id
            """, tenantCode)));
        categories.add(category("external_document_types", jdbcTemplate.queryForList("""
            SELECT id, type_code, type_name, accounting_impact, schema_version,
                   schema_json, source_kind, status, create_time
            FROM external_document_type
            WHERE tenant_code = ? ORDER BY id
            """, tenantCode)));
        categories.add(category("external_mapping_rule_versions", jdbcTemplate.queryForList("""
            SELECT id, rule_code, version_no, source_code, doc_type, effective_from,
                   effective_until, priority, status, condition_json, entries_json,
                   created_by, modified_by, published_by, simulation_passed,
                   simulation_debit, simulation_credit, create_time, publish_time
            FROM external_mapping_rule_version
            WHERE tenant_code = ? ORDER BY id
            """, tenantCode)));
        List<Map<String, Object>> attachmentRecords = jdbcTemplate.queryForList("""
            SELECT attachment_id, source_code, original_name, safe_name, content_type,
                   file_size, sha256, object_key, status, upload_time, document_version_id
            FROM external_attachment
            WHERE tenant_code = ? ORDER BY attachment_id
            """, tenantCode);
        AttachmentManifest attachmentManifest = verifyAttachmentObjects(attachmentRecords);
        categories.add(category("external_attachments", attachmentRecords));
        categories.add(category("external_outbox", jdbcTemplate.queryForList("""
            SELECT id, event_key, event_type, status, attempts,
                   next_attempt_at, create_time, delivered_at
            FROM external_outbox
            WHERE tenant_code = ? ORDER BY id
            """, tenantCode)));
        categories.add(category("external_attachment_delete_authorizations", jdbcTemplate.queryForList("""
            SELECT id, operation_id, operation_type, tenant_id, tenant_code, fence_key,
                   archive_sha256, archive_state_digest, attachment_manifest_sha256,
                   envelope_sha256, attachment_count, created_at
            FROM external_attachment_delete_authorization
            WHERE tenant_code = ? ORDER BY id
            """, tenantCode)));
        categories.add(category("external_attachment_delete_authorization_items", jdbcTemplate.queryForList("""
            SELECT i.id, i.authorization_id, i.tenant_id, i.tenant_code, i.source_code,
                   i.attachment_id, i.object_key, i.file_size, i.sha256,
                   i.object_version, i.object_metadata_digest, i.created_at
            FROM external_attachment_delete_authorization_item i
            JOIN external_attachment_delete_authorization a ON a.id = i.authorization_id
            WHERE a.tenant_code = ? ORDER BY i.id
            """, tenantCode)));
        categories.add(category("external_attachment_delete_tasks", jdbcTemplate.queryForList("""
            SELECT id, task_type, tenant_code, tenant_id, fence_key, attachment_id, source_code,
                   object_key, file_size, sha256, object_version, object_metadata_digest,
                   operation_id, operation_type, authorization_id, authorization_item_id,
                   status, attempts, next_attempt_at, last_error, created_at, completed_at
            FROM external_attachment_delete_task
            WHERE tenant_code = ? ORDER BY id
            """, tenantCode)));
        int total = categories.stream().mapToInt(ArchiveCategory::recordCount).sum();
        return new ExternalArchiveSnapshot(
            List.copyOf(categories),
            total,
            "密码、签名密钥、密钥指纹、认证头和其他凭据类数据整类排除",
            attachmentManifest
        );
    }

    public void verifyAvailable() {
        Integer count = jdbcTemplate.queryForObject("""
            SELECT COUNT(*) FROM information_schema.tables
            WHERE table_schema = DATABASE() AND table_name IN (%s)
            """.formatted(String.join(",", java.util.Collections.nCopies(REQUIRED_TABLES.size(), "?"))),
            Integer.class,
            REQUIRED_TABLES.toArray()
        );
        if (count == null || count != REQUIRED_TABLES.size()) {
            throw new BusinessException(1016, "外部接入归档仓储不完整，禁止归档、删除或重置", HttpStatus.CONFLICT);
        }
    }

    /**
     * Verify the external relationship graph before reading an archive or
     * issuing any destructive authorization rows. The external schema
     * deliberately has no foreign keys for these relationships, so a
     * corrupted child must be rejected explicitly rather than silently
     * disappearing from a tenant-scoped archive query.
     */
    private void verifyRelationalIntegrity(String tenantCode, VoucherArchiveReadScope scope) {
        try {
            if (hasRelationalViolation("""
                SELECT COUNT(*)
                FROM external_document_version v
                LEFT JOIN external_document d ON d.id = v.document_id
                LEFT JOIN external_request_event e ON e.id = v.request_event_id
                WHERE (d.id IS NULL OR e.id IS NULL OR e.tenant_code <> d.tenant_code)
                  AND (d.tenant_code = ? OR e.tenant_code = ?
                       OR (d.id IS NULL AND e.id IS NULL))
                """, tenantCode, tenantCode)) {
                throw relationalIntegrityFailure();
            }
            if (hasRelationalViolation("""
                SELECT COUNT(*)
                FROM external_attachment a
                LEFT JOIN external_document_version v ON v.id = a.document_version_id
                LEFT JOIN external_document d ON d.id = v.document_id
                WHERE a.tenant_code = ?
                  AND a.document_version_id IS NOT NULL
                  AND (v.id IS NULL OR d.id IS NULL OR d.tenant_code <> a.tenant_code)
                """, tenantCode)) {
                throw relationalIntegrityFailure();
            }
            if (hasRelationalViolation("""
                SELECT COUNT(*)
                FROM external_attachment a
                JOIN external_document_version v ON v.id = a.document_version_id
                JOIN external_document d ON d.id = v.document_id
                WHERE d.tenant_code = ? AND a.tenant_code <> d.tenant_code
                """, tenantCode)) {
                throw relationalIntegrityFailure();
            }
            if (hasVoucherRelationalViolation(tenantCode, scope)) {
                throw relationalIntegrityFailure();
            }
            if (hasRelationalViolation("""
                SELECT COUNT(*)
                FROM external_mapping_rule_version child
                LEFT JOIN external_mapping_rule_version parent
                  ON parent.id = child.copy_from_version_id
                WHERE child.copy_from_version_id IS NOT NULL
                  AND (parent.id IS NULL OR parent.tenant_code <> child.tenant_code)
                  AND (child.tenant_code = ? OR parent.tenant_code = ?)
                """, tenantCode, tenantCode)) {
                throw relationalIntegrityFailure();
            }
        } catch (BusinessException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            throw relationalIntegrityFailure();
        }
    }

    private boolean hasRelationalViolation(String sql, Object... arguments) {
        Integer count = jdbcTemplate.queryForObject(sql, Integer.class, arguments);
        return count == null || count > 0;
    }

    private boolean hasVoucherRelationalViolation(String tenantCode, VoucherArchiveReadScope scope) {
        requireVoucherScope(tenantCode, scope);
        scope.beforeSql();
        try {
            VoucherArchiveReadScope.requireForSql(scope);
            String voucherTable = scope.getVoucherTable();
            // 凭证编号在企业内解释；归属沿外部单据确定，不能跨企业按相同数字编号关联。
            return hasRelationalViolation("""
                SELECT COUNT(*)
                FROM external_voucher_link l
                LEFT JOIN external_document_version v ON v.id = l.document_version_id
                LEFT JOIN external_document d ON d.id = v.document_id
                LEFT JOIN `%s` voucher ON voucher.voucher_id = l.voucher_id
                WHERE (d.tenant_code = ? OR d.id IS NULL)
                  AND (v.id IS NULL OR d.id IS NULL OR voucher.voucher_id IS NULL)
                """.formatted(voucherTable), tenantCode);
        } finally {
            scope.afterSql();
        }
    }

    private static void requireVoucherScope(String tenantCode, VoucherArchiveReadScope scope) {
        if (scope == null || tenantCode == null || !tenantCode.equals(scope.getTenantCode())) {
            throw new TenantLifecycleFenceException("外部归档与可信凭证表范围不一致");
        }
    }

    private BusinessException relationalIntegrityFailure() {
        return new BusinessException(1016, RELATIONAL_INTEGRITY_FAILURE, HttpStatus.CONFLICT);
    }

    /**
     * Issue the immutable lifecycle envelope before any external metadata is
     * removed.  This method deliberately performs no deletion and joins the
     * caller's transaction, so a later rollback removes the envelope, items,
     * tasks and audit together.
     */
    private ExternalAttachmentDeleteAuthorizationRecord prepareDeletionAuthorization(
        DeletionAuthorizationContext context, VoucherArchiveReadScope scope
    ) {
        verifyAvailable();
        if (authorizationRepository == null) {
            throw new BusinessException(1016, "外部附件删除授权仓储不可用，禁止删除或重置", HttpStatus.CONFLICT);
        }
        requireAuthorizationContext(context);
        verifyRelationalIntegrity(context.tenantCode(), scope);
        List<Map<String, Object>> records = jdbcTemplate.queryForList("""
            SELECT attachment_id, source_code, object_key, file_size, sha256, document_version_id, status
            FROM external_attachment
            WHERE tenant_code = ? ORDER BY attachment_id
            """, context.tenantCode());
        List<ExternalAttachmentDeleteAuthorizationItemRecord> items = new ArrayList<>();
        List<AttachmentManifestEntry> manifestEntries = new ArrayList<>();
        for (Map<String, Object> record : records) {
            String attachmentId = stringValue(record.get("attachment_id"));
            String sourceCode = stringValue(record.get("source_code"));
            String objectKey = stringValue(record.get("object_key"));
            long fileSize = numberValue(record.get("file_size"));
            String sha256 = stringValue(record.get("sha256"));
            AttachmentObjectMetadata metadata = attachmentObjectStore.inspectIfExists(objectKey)
                .orElseThrow(this::attachmentIntegrityFailure);
            if (metadata.size() != fileSize || !sameDigest(metadata.sha256(), sha256)) {
                throw attachmentIntegrityFailure();
            }
            manifestEntries.add(new AttachmentManifestEntry(
                attachmentId, sourceCode, objectKey, fileSize, sha256,
                record.get("document_version_id") instanceof Number number ? number.longValue() : null,
                stringValue(record.get("status")), metadata.version(), metadata.metadataDigest()
            ));
            items.add(new ExternalAttachmentDeleteAuthorizationItemRecord(
                null, 0L, context.tenantId(), context.tenantCode(), sourceCode, attachmentId,
                objectKey, fileSize, sha256, metadata.version(), metadata.metadataDigest(), Instant.now()
            ));
        }
        String actualManifestDigest = attachmentManifestSha256(manifestEntries);
        if (!sameDigest(actualManifestDigest, context.attachmentManifest().sha256())) {
            throw new BusinessException(1018, "归档后附件清单已变化，禁止删除或重置", HttpStatus.CONFLICT);
        }
        String operationId = UUID.randomUUID().toString();
        String envelopeSha256 = envelopeSha256(context, operationId, items);
        ExternalAttachmentDeleteAuthorizationRecord savedEnvelope = authorizationRepository.saveEnvelope(
            new ExternalAttachmentDeleteAuthorizationRecord(
                null, operationId, context.operationType(), context.tenantId(), context.tenantCode(),
                context.fenceKey(), context.archiveSha256(), context.archiveStateDigest(),
                actualManifestDigest, envelopeSha256, items.size(), Instant.now()
            )
        );
        for (ExternalAttachmentDeleteAuthorizationItemRecord item : items) {
            ExternalAttachmentDeleteAuthorizationItemRecord savedItem = authorizationRepository.saveItem(
                new ExternalAttachmentDeleteAuthorizationItemRecord(
                    item.id(), savedEnvelope.id(), item.tenantId(), item.tenantCode(), item.sourceCode(),
                    item.attachmentId(), item.objectKey(), item.fileSize(), item.sha256(), item.objectVersion(),
                    item.objectMetadataDigest(), item.createdAt()
                )
            );
            attachmentDeleteTaskService.enqueue(new ExternalAttachmentDeleteTaskRecord(
                null, "LIFECYCLE_ATTACHMENT", item.tenantCode(), item.tenantId(), context.fenceKey(),
                item.attachmentId(), item.sourceCode(), item.objectKey(), item.fileSize(), item.sha256(),
                item.objectVersion(), item.objectMetadataDigest(), savedEnvelope.operationId(),
                savedEnvelope.operationType(), savedEnvelope.id(), savedItem.id(), "PENDING", 0,
                null, null, null, null, Instant.now(), null
            ));
        }
        return savedEnvelope;
    }

    /**
     * The only external destructive boundary: the caller's tenant argument
     * must bind the complete immutable deletion context before any write.
     */
    @Transactional
    public int deleteTenantData(String tenantCode, DeletionAuthorizationContext context) {
        throw new TenantLifecycleFenceException("外部删除必须持有可信企业凭证读取范围");
    }

    @Transactional
    public int deleteTenantData(String tenantCode, DeletionAuthorizationContext context, VoucherArchiveReadScope scope) {
        return deleteTenantDataWithAuthorization(tenantCode, context, scope).removed();
    }

    @Transactional
    public TenantDataDeletion deleteTenantDataWithAuthorization(String tenantCode, DeletionAuthorizationContext context,
        VoucherArchiveReadScope scope) {
        requireVoucherScope(tenantCode, scope);
        requireTenantBinding(tenantCode, context);
        var envelope = prepareDeletionAuthorization(context, scope);
        if (envelope.id() == null || envelope.id() <= 0 || envelope.tenantId() != context.tenantId()
            || !context.tenantCode().equals(envelope.tenantCode()) || !context.operationType().equals(envelope.operationType())
            || !context.fenceKey().equals(envelope.fenceKey()) || !context.archiveSha256().equals(envelope.archiveSha256())
            || !context.archiveStateDigest().equals(envelope.archiveStateDigest())) {
            throw new TenantLifecycleFenceException("企业生命周期删除授权写后事实不一致");
        }
        return new TenantDataDeletion(context, deleteRows(tenantCode), envelope.id());
    }

    /** 仅实际写入删除授权并完成外部数据清理后签发。 */
    public static final class TenantDataDeletion {
        private final DeletionAuthorizationContext context;
        private final int removed;
        private final long authorizationId;

        private TenantDataDeletion(DeletionAuthorizationContext context, int removed, long authorizationId) {
            this.context = context;
            this.removed = removed;
            this.authorizationId = authorizationId;
        }

        public int removed() { return removed; }

        public long authorizationId(DeletionAuthorizationContext expected) {
            if (expected != context) throw new TenantLifecycleFenceException("企业生命周期删除授权与原操作不一致");
            return authorizationId;
        }
    }

    /** Compatibility boundary retained only to fail closed for legacy callers. */
    public int deleteTenantData(String tenantCode) {
        throw new BusinessException(1018, "删除授权上下文缺失，禁止删除或重置", HttpStatus.CONFLICT);
    }

    private int deleteRows(String tenantCode) {
        verifyAvailable();
        int removed = 0;
        removed += jdbcTemplate.update("DELETE FROM external_outbox WHERE tenant_code = ?", tenantCode);
        removed += jdbcTemplate.update("DELETE FROM external_attachment WHERE tenant_code = ?", tenantCode);
        removed += jdbcTemplate.update("""
            DELETE l FROM external_voucher_link l
            JOIN external_document_version v ON v.id = l.document_version_id
            JOIN external_document d ON d.id = v.document_id
            WHERE d.tenant_code = ?
            """, tenantCode);
        removed += jdbcTemplate.update("""
            DELETE v FROM external_document_version v
            JOIN external_document d ON d.id = v.document_id
            WHERE d.tenant_code = ?
            """, tenantCode);
        removed += jdbcTemplate.update("DELETE FROM external_document WHERE tenant_code = ?", tenantCode);
        removed += jdbcTemplate.update("DELETE FROM external_request_event WHERE tenant_code = ?", tenantCode);
        removed += jdbcTemplate.update(
            "DELETE FROM external_mapping_rule_version WHERE tenant_code = ?", tenantCode
        );
        removed += jdbcTemplate.update(
            "DELETE FROM external_document_type WHERE tenant_code = ?", tenantCode
        );
        removed += jdbcTemplate.update("""
            DELETE k FROM external_client_key k
            JOIN external_client c ON c.client_id = k.client_id
            WHERE c.tenant_code = ?
            """, tenantCode);
        removed += jdbcTemplate.update("DELETE FROM external_client WHERE tenant_code = ?", tenantCode);
        return removed;
    }

    private void requireTenantBinding(String tenantCode, DeletionAuthorizationContext context) {
        requireAuthorizationContext(context);
        if (tenantCode == null || tenantCode.isBlank() || !tenantCode.equals(context.tenantCode())
            || lifecycleFence == null) {
            throw invalidAuthorization();
        }
        TenantLifecycleFenceState lifecycleState;
        try {
            // The external boundary owns this lock as well.  Callers cannot
            // smuggle a stale or forged lifecycle context past this check.
            lifecycleState = lifecycleFence.lockForUpdate(tenantCode);
        } catch (RuntimeException exception) {
            throw invalidAuthorization();
        }
        if (lifecycleState == null
            || lifecycleState.status() != TenantStatus.disabled
            || !tenantCode.equals(lifecycleState.tenantCode())
            || lifecycleState.tenantId() <= 0
            || lifecycleState.tenantId() != context.tenantId()
            || lifecycleState.fenceKey() == null
            || !lifecycleState.fenceKey().equals(context.fenceKey())) {
            throw invalidAuthorization();
        }
    }

    private BusinessException invalidAuthorization() {
        return new BusinessException(1018, "删除授权范围或归档摘要无效，禁止删除或重置", HttpStatus.CONFLICT);
    }

    private void requireAuthorizationContext(DeletionAuthorizationContext context) {
        if (context == null || context.tenantCode() == null || context.tenantCode().isBlank()
            || !("RESET".equals(context.operationType()) || "DELETE".equals(context.operationType()))
            || context.tenantId() <= 0 || context.fenceKey() == null || context.fenceKey().isBlank()
            || !validDigest(context.archiveSha256()) || !validDigest(context.archiveStateDigest())
            || context.attachmentManifest() == null || !validDigest(context.attachmentManifest().sha256())) {
            throw new BusinessException(1018, "删除授权范围或归档摘要无效，禁止删除或重置", HttpStatus.CONFLICT);
        }
    }

    private ArchiveCategory category(String name, List<Map<String, Object>> records) {
        try {
            String json = objectMapper.writeValueAsString(records);
            return new ArchiveCategory(name, records.size(), sha256(json), List.copyOf(records));
        } catch (JsonProcessingException exception) {
            throw new BusinessException(1012, "企业归档生成失败", HttpStatus.INTERNAL_SERVER_ERROR);
        }
    }

    private AttachmentManifest verifyAttachmentObjects(List<Map<String, Object>> records) {
        List<AttachmentManifestEntry> entries = new ArrayList<>();
        long totalSize = 0;
        for (Map<String, Object> record : records) {
            String objectKey = stringValue(record.get("object_key"));
            long expectedSize = numberValue(record.get("file_size"));
            String expectedSha256 = stringValue(record.get("sha256"));
            try {
                AttachmentObjectMetadata metadata = attachmentObjectStore.inspectIfExists(objectKey)
                    .orElseThrow(this::attachmentIntegrityFailure);
                if (metadata.size() != expectedSize
                    || expectedSha256 == null || !sameDigest(expectedSha256, metadata.sha256())
                    || !validDigest(metadata.metadataDigest()) || metadata.version() == null
                    || metadata.version().isBlank()) {
                    throw attachmentIntegrityFailure();
                }
                totalSize = Math.addExact(totalSize, expectedSize);
                entries.add(new AttachmentManifestEntry(
                    stringValue(record.get("attachment_id")),
                    stringValue(record.get("source_code")),
                    objectKey,
                    expectedSize,
                    expectedSha256,
                    record.get("document_version_id") instanceof Number number ? number.longValue() : null,
                    stringValue(record.get("status")), metadata.version(), metadata.metadataDigest()
                ));
            } catch (BusinessException exception) {
                throw exception;
            } catch (RuntimeException exception) {
                throw attachmentIntegrityFailure();
            }
        }
        try {
            return new AttachmentManifest(
                entries.size(), totalSize, attachmentManifestSha256(entries), List.copyOf(entries)
            );
        } catch (ArithmeticException exception) {
            throw attachmentIntegrityFailure();
        }
    }

    private BusinessException attachmentIntegrityFailure() {
        return new BusinessException(1017, "外部附件归档完整性校验失败，禁止归档、删除或重置", HttpStatus.CONFLICT);
    }

    private String stringValue(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private long numberValue(Object value) {
        if (value instanceof Number number) return number.longValue();
        throw attachmentIntegrityFailure();
    }

    private boolean validDigest(String value) {
        return value != null && value.length() == 64 && value.matches("[0-9a-fA-F]{64}");
    }

    private boolean sameDigest(String first, String second) {
        if (!validDigest(first) || !validDigest(second)) return false;
        return MessageDigest.isEqual(
            first.toLowerCase(java.util.Locale.ROOT).getBytes(StandardCharsets.US_ASCII),
            second.toLowerCase(java.util.Locale.ROOT).getBytes(StandardCharsets.US_ASCII)
        );
    }

    private String attachmentManifestSha256(List<AttachmentManifestEntry> entries) {
        try {
            List<AttachmentManifestDigestEntry> digestEntries = entries.stream()
                .map(entry -> new AttachmentManifestDigestEntry(
                    entry.attachmentId(), entry.sourceCode(), entry.objectKey(), entry.size(), entry.sha256(),
                    entry.objectVersion(), entry.objectMetadataDigest()
                ))
                .sorted(java.util.Comparator.comparing(AttachmentManifestDigestEntry::attachmentId,
                    java.util.Comparator.nullsFirst(String::compareTo)))
                .toList();
            return sha256(objectMapper.writeValueAsString(digestEntries));
        } catch (JsonProcessingException exception) {
            throw attachmentIntegrityFailure();
        }
    }

    private String envelopeSha256(
        DeletionAuthorizationContext context,
        String operationId,
        List<ExternalAttachmentDeleteAuthorizationItemRecord> items
    ) {
        try {
            List<EnvelopeItemDigest> digestItems = items.stream()
                .map(item -> new EnvelopeItemDigest(
                    item.tenantId(), item.tenantCode(), item.sourceCode(), item.attachmentId(), item.objectKey(),
                    item.fileSize(), item.sha256(), item.objectVersion(), item.objectMetadataDigest()
                ))
                .sorted(java.util.Comparator.comparing(EnvelopeItemDigest::attachmentId,
                    java.util.Comparator.nullsFirst(String::compareTo)))
                .toList();
            return sha256(objectMapper.writeValueAsString(new EnvelopeDigest(
                operationId, context.operationType(), context.tenantId(), context.tenantCode(),
                context.fenceKey(), context.archiveSha256(), context.archiveStateDigest(),
                context.attachmentManifest().sha256(), digestItems
            )));
        } catch (JsonProcessingException exception) {
            throw new BusinessException(1012, "外部附件删除授权生成失败", HttpStatus.INTERNAL_SERVER_ERROR);
        }
    }

    private String sha256(String value) {
        return sha256(value.getBytes(StandardCharsets.UTF_8));
    }

    private String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(bytes));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 不可用", exception);
        }
    }

    public record ExternalArchiveSnapshot(
        List<ArchiveCategory> categories,
        int recordCount,
        String credentialBoundary,
        AttachmentManifest attachmentManifest
    ) {}

    public record AttachmentManifest(
        int count,
        long totalSize,
        String sha256,
        List<AttachmentManifestEntry> entries
    ) {}

    public record AttachmentManifestEntry(
        String attachmentId,
        String sourceCode,
        String objectKey,
        long size,
        String sha256,
        Long documentVersionId,
        String status,
        String objectVersion,
        String objectMetadataDigest
    ) {
        /** Compatibility constructor for earlier archive tests. */
        public AttachmentManifestEntry(
            String attachmentId,
            String sourceCode,
            String objectKey,
            long size,
            String sha256,
            Long documentVersionId,
            String status
        ) {
            this(attachmentId, sourceCode, objectKey, size, sha256, documentVersionId, status, "", "");
        }
    }

    public record DeletionAuthorizationContext(
        String operationType,
        String tenantCode,
        long tenantId,
        String fenceKey,
        String archiveSha256,
        String archiveStateDigest,
        AttachmentManifest attachmentManifest
    ) {
        public DeletionAuthorizationContext withOperationType(String operation) {
            return new DeletionAuthorizationContext(
                operation, tenantCode, tenantId, fenceKey, archiveSha256, archiveStateDigest, attachmentManifest
            );
        }
    }

    private record AttachmentManifestDigestEntry(
        String attachmentId,
        String sourceCode,
        String objectKey,
        long size,
        String sha256,
        String objectVersion,
        String objectMetadataDigest
    ) {}

    private record EnvelopeDigest(
        String operationId,
        String operationType,
        long tenantId,
        String tenantCode,
        String fenceKey,
        String archiveSha256,
        String archiveStateDigest,
        String attachmentManifestSha256,
        List<EnvelopeItemDigest> items
    ) {}

    private record EnvelopeItemDigest(
        long tenantId,
        String tenantCode,
        String sourceCode,
        String attachmentId,
        String objectKey,
        long fileSize,
        String sha256,
        String objectVersion,
        String objectMetadataDigest
    ) {}

    public record ArchiveCategory(
        String name,
        int recordCount,
        String sha256,
        List<Map<String, Object>> records
    ) {}
}
