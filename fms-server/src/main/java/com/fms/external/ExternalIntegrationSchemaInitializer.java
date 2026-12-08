package com.fms.external;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.DependsOn;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
@Profile("!external-in-memory")
@DependsOn("jdbcTemplate")
class ExternalIntegrationSchemaInitializer {
    private final JdbcTemplate jdbcTemplate;

    ExternalIntegrationSchemaInitializer(JdbcTemplate jdbcTemplate) {
        this(jdbcTemplate, true);
    }

    @Autowired
    ExternalIntegrationSchemaInitializer(JdbcTemplate jdbcTemplate, @Value("${fms.schema.auto-initialize:true}") boolean autoInitialize) {
        this.jdbcTemplate = jdbcTemplate;
        if (!autoInitialize) return;
        jdbcTemplate.execute("""
            CREATE TABLE IF NOT EXISTS external_client (
              id BIGINT NOT NULL PRIMARY KEY,
              client_id VARCHAR(64) NOT NULL,
              tenant_code VARCHAR(32) NOT NULL,
              system_name VARCHAR(64) NOT NULL,
              source_code VARCHAR(32) NOT NULL,
              preparer_name VARCHAR(64) NULL,
              description VARCHAR(512) NULL,
              scopes_json JSON NOT NULL,
              status VARCHAR(16) NOT NULL,
              last_call_at DATETIME NULL,
              create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
              update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
                ON UPDATE CURRENT_TIMESTAMP,
              UNIQUE KEY uk_external_client_id (client_id),
              UNIQUE KEY uk_external_source (tenant_code, source_code)
            ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
            """);

        jdbcTemplate.execute("""
            CREATE TABLE IF NOT EXISTS external_client_key (
              id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
              client_id VARCHAR(64) NOT NULL,
              key_fingerprint CHAR(64) NOT NULL,
              encrypted_signing_key LONGBLOB NOT NULL,
              status VARCHAR(16) NOT NULL,
              valid_from DATETIME NOT NULL,
              valid_until DATETIME NULL,
              create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
              revoke_time DATETIME NULL,
              UNIQUE KEY uk_external_key_fingerprint (key_fingerprint),
              KEY idx_external_client_key (client_id, status, valid_until)
            ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
            """);

        jdbcTemplate.execute("""
            CREATE TABLE IF NOT EXISTS external_request_event (
              id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
              request_id VARCHAR(64) NOT NULL,
              tenant_code VARCHAR(32) NOT NULL,
              source_code VARCHAR(32) NOT NULL,
              source_no VARCHAR(128) NOT NULL,
              source_version INT NOT NULL,
              action VARCHAR(16) NOT NULL,
              body_sha256 CHAR(64) NOT NULL,
              encrypted_body LONGBLOB NOT NULL,
              outcome VARCHAR(24) NOT NULL,
              response_json JSON NULL,
              error_code VARCHAR(64) NULL,
              create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
              UNIQUE KEY uk_external_request_id (request_id),
              KEY idx_external_request_business
                (tenant_code, source_code, source_no, source_version),
              KEY idx_external_request_cursor (tenant_code, source_code, id)
            ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
            """);

        jdbcTemplate.execute("""
            CREATE TABLE IF NOT EXISTS external_document_type (
              id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
              tenant_code VARCHAR(32) NOT NULL,
              type_code VARCHAR(64) NOT NULL,
              type_name VARCHAR(128) NOT NULL,
              accounting_impact VARCHAR(16) NOT NULL DEFAULT 'REFERENCE_ONLY',
              schema_version INT NOT NULL,
              schema_json JSON NOT NULL,
              source_kind VARCHAR(16) NOT NULL,
              status VARCHAR(16) NOT NULL,
              create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
              UNIQUE KEY uk_external_document_type
                (tenant_code, type_code, schema_version)
            ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
            """);
        ensureExternalDocumentTypeAccountingImpact();

        jdbcTemplate.execute("""
            CREATE TABLE IF NOT EXISTS external_mapping_rule_version (
              id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
              tenant_code VARCHAR(32) NOT NULL,
              rule_code VARCHAR(64) NOT NULL,
              version_no INT NOT NULL,
              source_code VARCHAR(32) NOT NULL,
              doc_type VARCHAR(64) NOT NULL,
              effective_from DATE NOT NULL,
              effective_until DATE NULL,
              priority INT NOT NULL,
              status VARCHAR(16) NOT NULL,
              condition_json JSON NOT NULL,
              entries_json JSON NOT NULL,
              copy_from_version_id BIGINT NULL,
              created_by BIGINT NOT NULL,
              modified_by BIGINT NOT NULL DEFAULT 0,
              published_by BIGINT NULL,
              simulation_passed BOOLEAN NOT NULL DEFAULT FALSE,
              simulation_debit DECIMAL(18,2) NOT NULL DEFAULT 0,
              simulation_credit DECIMAL(18,2) NOT NULL DEFAULT 0,
              create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
              publish_time DATETIME NULL,
              UNIQUE KEY uk_external_rule_version
                (tenant_code, rule_code, version_no),
              KEY idx_external_rule_match
                (tenant_code, doc_type, source_code, status,
                 effective_from, effective_until, priority)
            ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
            """);
        ensureExternalRulePublishGateColumns();

        jdbcTemplate.execute("""
            CREATE TABLE IF NOT EXISTS external_document (
              id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
              tenant_code VARCHAR(32) NOT NULL,
              source_code VARCHAR(32) NOT NULL,
              source_no VARCHAR(128) NOT NULL,
              current_version INT NOT NULL,
              document_status VARCHAR(24) NOT NULL,
              current_voucher_id BIGINT NULL,
              management_mode VARCHAR(24) NOT NULL DEFAULT 'EXTERNAL_MANAGED',
              update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
                ON UPDATE CURRENT_TIMESTAMP,
              UNIQUE KEY uk_external_document (tenant_code, source_code, source_no),
              KEY idx_external_document_status (tenant_code, document_status, update_time)
            ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
            """);

        ensureExternalDocumentManagementMode();

        jdbcTemplate.execute("""
            CREATE TABLE IF NOT EXISTS external_document_version (
              id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
              document_id BIGINT NOT NULL,
              source_version INT NOT NULL,
              request_event_id BIGINT NOT NULL,
              doc_type VARCHAR(64) NOT NULL,
              schema_version INT NOT NULL,
              biz_date DATE NOT NULL,
              amount DECIMAL(18,2) NOT NULL,
              tax_amount DECIMAL(18,2) NOT NULL DEFAULT 0,
              normalized_payload JSON NOT NULL,
              rule_snapshot JSON NOT NULL,
              subject_snapshot JSON NOT NULL,
              mapping_snapshot JSON NOT NULL,
              create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
              UNIQUE KEY uk_external_document_version (document_id, source_version),
              KEY idx_external_document_version_request (request_event_id)
            ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
            """);

        jdbcTemplate.execute("""
            CREATE TABLE IF NOT EXISTS external_voucher_link (
              id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
              document_version_id BIGINT NOT NULL,
              voucher_id BIGINT NOT NULL,
              link_type VARCHAR(16) NOT NULL,
              create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
              UNIQUE KEY uk_external_voucher_link
                (document_version_id, voucher_id, link_type),
              KEY idx_external_voucher_link_voucher (voucher_id)
            ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
            """);

        jdbcTemplate.execute("""
            CREATE TABLE IF NOT EXISTS external_outbox (
              id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
              tenant_code VARCHAR(32) NOT NULL,
              event_key VARCHAR(191) NOT NULL,
              event_type VARCHAR(64) NOT NULL,
              payload_json JSON NOT NULL,
              status VARCHAR(16) NOT NULL,
              attempts INT NOT NULL DEFAULT 0,
              next_attempt_at DATETIME NULL,
              create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
              delivered_at DATETIME NULL,
              UNIQUE KEY uk_external_outbox_event (event_key),
              KEY idx_external_outbox_delivery (status, next_attempt_at, id)
            ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
            """);

        jdbcTemplate.execute("""
            CREATE TABLE IF NOT EXISTS external_attachment (
              attachment_id VARCHAR(36) NOT NULL PRIMARY KEY,
              tenant_code VARCHAR(32) NOT NULL,
              source_code VARCHAR(32) NOT NULL,
              original_name VARCHAR(255) NOT NULL,
              safe_name VARCHAR(80) NOT NULL,
              content_type VARCHAR(128) NOT NULL,
              file_size BIGINT NOT NULL,
              sha256 CHAR(64) NOT NULL,
              object_key VARCHAR(512) NOT NULL,
              status VARCHAR(16) NOT NULL,
              upload_time DATETIME(6) NOT NULL,
              document_version_id BIGINT NULL,
              cleanup_status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
              cleanup_attempts INT NOT NULL DEFAULT 0,
              cleanup_lease_until DATETIME(6) NULL,
              cleanup_next_attempt_at DATETIME(6) NULL,
              cleanup_last_error VARCHAR(64) NULL,
              UNIQUE KEY uk_external_attachment_object (object_key),
              KEY idx_external_attachment_scope (tenant_code, source_code, status),
              KEY idx_external_attachment_purge
                (document_version_id, upload_time, cleanup_status, cleanup_next_attempt_at)
            ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
            """);
        ensureExternalAttachmentCleanupColumns();

        jdbcTemplate.execute("""
            CREATE TABLE IF NOT EXISTS external_attachment_delete_authorization (
              id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
              operation_id VARCHAR(64) NOT NULL,
              operation_type VARCHAR(16) NOT NULL,
              tenant_id BIGINT NOT NULL,
              tenant_code VARCHAR(32) NOT NULL,
              fence_key VARCHAR(64) NOT NULL,
              archive_sha256 CHAR(64) NOT NULL,
              archive_state_digest CHAR(64) NOT NULL,
              attachment_manifest_sha256 CHAR(64) NOT NULL,
              envelope_sha256 CHAR(64) NOT NULL,
              attachment_count INT NOT NULL,
              created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
              UNIQUE KEY uk_external_delete_authorization_operation (operation_id),
              KEY idx_external_delete_authorization_scope (tenant_code, tenant_id, operation_type, id)
            ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
            """);

        jdbcTemplate.execute("""
            CREATE TABLE IF NOT EXISTS external_attachment_delete_authorization_item (
              id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
              authorization_id BIGINT NOT NULL,
              tenant_id BIGINT NOT NULL,
              tenant_code VARCHAR(32) NOT NULL,
              source_code VARCHAR(32) NOT NULL,
              attachment_id VARCHAR(64) NOT NULL,
              object_key VARCHAR(512) NOT NULL,
              file_size BIGINT NOT NULL,
              sha256 CHAR(64) NOT NULL,
              object_version VARCHAR(256) NOT NULL,
              object_metadata_digest CHAR(64) NOT NULL,
              created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
              UNIQUE KEY uk_external_delete_authorization_item (authorization_id, attachment_id),
              UNIQUE KEY uk_external_delete_authorization_object (authorization_id, object_key),
              KEY idx_external_delete_authorization_item_scope (tenant_code, source_code, attachment_id)
            ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
            """);

        jdbcTemplate.execute("""
            CREATE TABLE IF NOT EXISTS external_attachment_delete_task (
              id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
              task_type VARCHAR(32) NOT NULL DEFAULT 'ORPHAN_CLEANUP',
              tenant_code VARCHAR(32) NOT NULL,
              tenant_id BIGINT NOT NULL DEFAULT 0,
              fence_key VARCHAR(64) NOT NULL DEFAULT '',
              attachment_id VARCHAR(36) NOT NULL,
              source_code VARCHAR(32) NOT NULL,
              object_key VARCHAR(512) NOT NULL,
              file_size BIGINT NOT NULL,
              sha256 CHAR(64) NOT NULL,
              object_version VARCHAR(256) NOT NULL DEFAULT '',
              object_metadata_digest CHAR(64) NOT NULL DEFAULT '',
              operation_id VARCHAR(64) NULL,
              operation_type VARCHAR(16) NULL,
              authorization_id BIGINT NULL,
              authorization_item_id BIGINT NULL,
              status VARCHAR(16) NOT NULL,
              attempts INT NOT NULL DEFAULT 0,
              next_attempt_at DATETIME(6) NULL,
              lease_until DATETIME(6) NULL,
              claim_token VARCHAR(64) NULL,
              last_error VARCHAR(64) NULL,
              created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
              completed_at DATETIME(6) NULL,
              UNIQUE KEY uk_external_attachment_delete_task_attachment (attachment_id),
              UNIQUE KEY uk_external_attachment_delete_task_claim_token (claim_token),
              KEY idx_external_attachment_delete_task_operation (operation_id, authorization_id, id),
              KEY idx_external_attachment_delete_task_due (status,next_attempt_at,lease_until,id),
              KEY idx_external_attachment_delete_task_tenant (tenant_code,id)
            ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
            """);
        ensureExternalAttachmentDeleteTaskColumns();
    }

    private void ensureExternalDocumentManagementMode() {
        Integer count = jdbcTemplate.queryForObject("""
            SELECT COUNT(*)
            FROM information_schema.columns
            WHERE table_schema = DATABASE()
              AND table_name = 'external_document'
              AND column_name = 'management_mode'
            """, Integer.class);
        if (count != null && count == 0) {
            jdbcTemplate.execute("""
                ALTER TABLE external_document
                ADD COLUMN management_mode VARCHAR(24) NOT NULL DEFAULT 'EXTERNAL_MANAGED'
                AFTER current_voucher_id
                """);
        }
        jdbcTemplate.execute("""
            ALTER TABLE external_document
            MODIFY COLUMN management_mode VARCHAR(24) NOT NULL DEFAULT 'EXTERNAL_MANAGED'
            """);
        jdbcTemplate.update("""
            UPDATE external_document
            SET management_mode = CASE
              WHEN management_mode IN ('EXTERNAL', 'MANUAL_EDITED') THEN 'EXTERNAL_MANAGED'
              WHEN management_mode = 'MANUAL' THEN 'MANUAL_TAKEOVER'
              ELSE management_mode
            END
            WHERE management_mode IN ('EXTERNAL', 'MANUAL_EDITED', 'MANUAL')
            """);
    }

    private void ensureExternalDocumentTypeAccountingImpact() {
        Integer count = jdbcTemplate.queryForObject("""
            SELECT COUNT(*)
            FROM information_schema.columns
            WHERE table_schema = DATABASE()
              AND table_name = 'external_document_type'
              AND column_name = 'accounting_impact'
            """, Integer.class);
        if (count != null && count == 0) {
            jdbcTemplate.execute("""
                ALTER TABLE external_document_type
                ADD COLUMN accounting_impact VARCHAR(16) NOT NULL DEFAULT 'REFERENCE_ONLY'
                AFTER type_name
                """);
        }
    }

    private void ensureExternalRulePublishGateColumns() {
        ensureColumn("external_mapping_rule_version", "copy_from_version_id",
            "ALTER TABLE external_mapping_rule_version ADD COLUMN copy_from_version_id BIGINT NULL AFTER entries_json");
        ensureColumn("external_mapping_rule_version", "modified_by",
            "ALTER TABLE external_mapping_rule_version ADD COLUMN modified_by BIGINT NOT NULL DEFAULT 0 AFTER created_by");
        ensureColumn("external_mapping_rule_version", "simulation_passed",
            "ALTER TABLE external_mapping_rule_version ADD COLUMN simulation_passed BOOLEAN NOT NULL DEFAULT FALSE AFTER published_by");
        ensureColumn("external_mapping_rule_version", "simulation_debit",
            "ALTER TABLE external_mapping_rule_version ADD COLUMN simulation_debit DECIMAL(18,2) NOT NULL DEFAULT 0 AFTER simulation_passed");
        ensureColumn("external_mapping_rule_version", "simulation_credit",
            "ALTER TABLE external_mapping_rule_version ADD COLUMN simulation_credit DECIMAL(18,2) NOT NULL DEFAULT 0 AFTER simulation_debit");
    }

    private void ensureExternalAttachmentCleanupColumns() {
        ensureColumn("external_attachment", "cleanup_status",
            "ALTER TABLE external_attachment ADD COLUMN cleanup_status VARCHAR(16) NOT NULL DEFAULT 'PENDING' AFTER document_version_id");
        ensureColumn("external_attachment", "cleanup_attempts",
            "ALTER TABLE external_attachment ADD COLUMN cleanup_attempts INT NOT NULL DEFAULT 0 AFTER cleanup_status");
        ensureColumn("external_attachment", "cleanup_lease_until",
            "ALTER TABLE external_attachment ADD COLUMN cleanup_lease_until DATETIME(6) NULL AFTER cleanup_attempts");
        ensureColumn("external_attachment", "cleanup_next_attempt_at",
            "ALTER TABLE external_attachment ADD COLUMN cleanup_next_attempt_at DATETIME(6) NULL AFTER cleanup_lease_until");
        ensureColumn("external_attachment", "cleanup_last_error",
            "ALTER TABLE external_attachment ADD COLUMN cleanup_last_error VARCHAR(64) NULL AFTER cleanup_next_attempt_at");
    }

    private void ensureExternalAttachmentDeleteTaskColumns() {
        ensureColumn("external_attachment_delete_task", "task_type",
            "ALTER TABLE external_attachment_delete_task ADD COLUMN task_type VARCHAR(32) NOT NULL DEFAULT 'ORPHAN_CLEANUP' AFTER id");
        ensureColumn("external_attachment_delete_task", "tenant_id",
            "ALTER TABLE external_attachment_delete_task ADD COLUMN tenant_id BIGINT NOT NULL DEFAULT 0 AFTER tenant_code");
        ensureColumn("external_attachment_delete_task", "fence_key",
            "ALTER TABLE external_attachment_delete_task ADD COLUMN fence_key VARCHAR(64) NOT NULL DEFAULT '' AFTER tenant_id");
        ensureColumn("external_attachment_delete_task", "object_version",
            "ALTER TABLE external_attachment_delete_task ADD COLUMN object_version VARCHAR(256) NOT NULL DEFAULT '' AFTER sha256");
        ensureColumn("external_attachment_delete_task", "object_metadata_digest",
            "ALTER TABLE external_attachment_delete_task ADD COLUMN object_metadata_digest CHAR(64) NOT NULL DEFAULT '' AFTER object_version");
        ensureColumn("external_attachment_delete_task", "operation_id",
            "ALTER TABLE external_attachment_delete_task ADD COLUMN operation_id VARCHAR(64) NULL AFTER object_metadata_digest");
        ensureColumn("external_attachment_delete_task", "operation_type",
            "ALTER TABLE external_attachment_delete_task ADD COLUMN operation_type VARCHAR(16) NULL AFTER operation_id");
        ensureColumn("external_attachment_delete_task", "authorization_id",
            "ALTER TABLE external_attachment_delete_task ADD COLUMN authorization_id BIGINT NULL AFTER operation_type");
        ensureColumn("external_attachment_delete_task", "authorization_item_id",
            "ALTER TABLE external_attachment_delete_task ADD COLUMN authorization_item_id BIGINT NULL AFTER authorization_id");
        ensureColumn("external_attachment_delete_task", "claim_token",
            "ALTER TABLE external_attachment_delete_task ADD COLUMN claim_token VARCHAR(64) NULL AFTER lease_until");
        ensureIndex("external_attachment_delete_task", "idx_external_attachment_delete_task_operation",
            "ALTER TABLE external_attachment_delete_task ADD KEY idx_external_attachment_delete_task_operation (operation_id, authorization_id, id)");
        ensureIndex("external_attachment_delete_task", "uk_external_attachment_delete_task_claim_token",
            "ALTER TABLE external_attachment_delete_task ADD UNIQUE KEY uk_external_attachment_delete_task_claim_token (claim_token)");
    }

    private void ensureColumn(String tableName, String columnName, String ddl) {
        Integer count = jdbcTemplate.queryForObject("""
            SELECT COUNT(*) FROM information_schema.columns
            WHERE table_schema = DATABASE() AND table_name = ? AND column_name = ?
            """, Integer.class, tableName, columnName);
        if (count != null && count == 0) jdbcTemplate.execute(ddl);
    }

    private void ensureIndex(String tableName, String indexName, String ddl) {
        Integer count = jdbcTemplate.queryForObject("""
            SELECT COUNT(*) FROM information_schema.statistics
            WHERE table_schema = DATABASE() AND table_name = ? AND index_name = ?
            """, Integer.class, tableName, indexName);
        if (count != null && count == 0) jdbcTemplate.execute(ddl);
    }
}
