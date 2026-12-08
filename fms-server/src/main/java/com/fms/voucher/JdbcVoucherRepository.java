package com.fms.voucher;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** test/验收环境的凭证持久化仓储，保证凭证和账簿数据在服务重启后保持一致。 */
@Repository
@Profile("test")
class JdbcVoucherRepository extends InMemoryVoucherRepository {
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    JdbcVoucherRepository(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    @Override
    public synchronized long nextVoucherId() {
        if (jdbcTemplate == null) {
            return super.nextVoucherId();
        }
        Long allocatedId = jdbcTemplate.execute((ConnectionCallback<Long>) connection -> {
            long maxVoucherId = maximumId(connection, "fms_voucher_state");
            long maxLinkedVoucherId = externalVoucherLinkTableExists(connection)
                ? maximumId(connection, "external_voucher_link")
                : 0L;

            try (var statement = connection.prepareStatement("""
                INSERT IGNORE INTO fms_voucher_id_watermark
                (sequence_name, last_issued_id, updated_at)
                VALUES ('voucher', 0, NOW())
                """)) {
                statement.executeUpdate();
            }
            try (var statement = connection.prepareStatement("""
                UPDATE fms_voucher_id_watermark
                SET last_issued_id = LAST_INSERT_ID(GREATEST(last_issued_id, ?, ?) + 1), updated_at = NOW()
                WHERE sequence_name = 'voucher'
                """)) {
                statement.setLong(1, maxVoucherId);
                statement.setLong(2, maxLinkedVoucherId);
                if (statement.executeUpdate() != 1) {
                    throw new IllegalStateException("凭证 ID 水位分配失败");
                }
            }
            try (var statement = connection.createStatement();
                 var resultSet = statement.executeQuery("SELECT LAST_INSERT_ID()")) {
                if (!resultSet.next()) {
                    throw new IllegalStateException("凭证 ID 水位读取失败");
                }
                return resultSet.getLong(1);
            }
        });
        if (allocatedId == null) {
            throw new IllegalStateException("凭证 ID 水位分配失败");
        }
        return allocatedId;
    }

    @Override
    public synchronized VoucherRecord save(VoucherRecord record) {
        if (jdbcTemplate == null) {
            return super.save(record);
        }
        advanceVoucherIdWatermark(record.voucherId());
        persistVoucherRecord(record);
        return super.save(record);
    }

    @Override
    public synchronized VoucherTemplateRecord saveTemplate(VoucherTemplateRecord record) {
        VoucherTemplateRecord saved = super.saveTemplate(record);
        if (jdbcTemplate != null) {
            jdbcTemplate.update("""
                INSERT INTO fms_voucher_template_state
                (template_id, tenant_code, template_json, updated_at)
                VALUES (?, ?, ?, NOW())
                ON DUPLICATE KEY UPDATE tenant_code=VALUES(tenant_code), template_json=VALUES(template_json), updated_at=NOW()
                """, record.templateId(), record.tenantCode(), write(record));
        }
        return saved;
    }

    @Override
    public synchronized void deleteTemplate(long templateId) {
        super.deleteTemplate(templateId);
        if (jdbcTemplate != null) jdbcTemplate.update("DELETE FROM fms_voucher_template_state WHERE template_id=?", templateId);
    }

    @Override
    public synchronized VoucherSummaryRecord saveSummary(VoucherSummaryRecord record) {
        VoucherSummaryRecord saved = super.saveSummary(record);
        if (jdbcTemplate != null) {
            jdbcTemplate.update("""
                INSERT INTO fms_voucher_summary_state
                (summary_id, tenant_code, summary_json, updated_at)
                VALUES (?, ?, ?, NOW())
                ON DUPLICATE KEY UPDATE tenant_code=VALUES(tenant_code), summary_json=VALUES(summary_json), updated_at=NOW()
                """, record.summaryId(), record.tenantCode(), write(record));
        }
        return saved;
    }

    @Override
    public synchronized VoucherTypeRecord saveType(VoucherTypeRecord record) {
        VoucherTypeRecord saved = super.saveType(record);
        if (jdbcTemplate != null) {
            jdbcTemplate.update("""
                INSERT INTO fms_voucher_type_state
                (tenant_code, type_code, type_json, updated_at)
                VALUES (?, ?, ?, NOW())
                ON DUPLICATE KEY UPDATE type_json=VALUES(type_json), updated_at=NOW()
                """, record.tenantCode(), record.typeCode(), write(record));
        }
        return saved;
    }

    @Override
    public synchronized void clear() {
        super.clear();
        if (jdbcTemplate == null) return;
        jdbcTemplate.update("DELETE FROM fms_voucher_state");
        jdbcTemplate.update("DELETE FROM fms_voucher_template_state");
        jdbcTemplate.update("DELETE FROM fms_voucher_summary_state");
        jdbcTemplate.update("DELETE FROM fms_voucher_type_state");
    }

    private void createTables() {
        jdbcTemplate.execute("""
            CREATE TABLE IF NOT EXISTS fms_voucher_state (
              voucher_id BIGINT NOT NULL,
              tenant_code VARCHAR(64) NOT NULL,
              fiscal_year INT NOT NULL,
              fiscal_month INT NOT NULL,
              voucher_json LONGTEXT NOT NULL,
              updated_at DATETIME NOT NULL,
              PRIMARY KEY (voucher_id),
              INDEX idx_fms_voucher_period (tenant_code, fiscal_year, fiscal_month)
            ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
            """);
        jdbcTemplate.execute("""
            CREATE TABLE IF NOT EXISTS fms_voucher_id_watermark (
              sequence_name VARCHAR(32) NOT NULL,
              last_issued_id BIGINT NOT NULL,
              updated_at DATETIME NOT NULL,
              PRIMARY KEY (sequence_name)
            ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
            """);
        jdbcTemplate.execute("""
            CREATE TABLE IF NOT EXISTS fms_voucher_template_state (
              template_id BIGINT NOT NULL,
              tenant_code VARCHAR(64) NOT NULL,
              template_json LONGTEXT NOT NULL,
              updated_at DATETIME NOT NULL,
              PRIMARY KEY (template_id),
              INDEX idx_fms_voucher_template_tenant (tenant_code)
            ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
            """);
        jdbcTemplate.execute("""
            CREATE TABLE IF NOT EXISTS fms_voucher_summary_state (
              summary_id BIGINT NOT NULL,
              tenant_code VARCHAR(64) NOT NULL,
              summary_json LONGTEXT NOT NULL,
              updated_at DATETIME NOT NULL,
              PRIMARY KEY (summary_id),
              INDEX idx_fms_voucher_summary_tenant (tenant_code)
            ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
            """);
        jdbcTemplate.execute("""
            CREATE TABLE IF NOT EXISTS fms_voucher_type_state (
              tenant_code VARCHAR(64) NOT NULL,
              type_code VARCHAR(32) NOT NULL,
              type_json LONGTEXT NOT NULL,
              updated_at DATETIME NOT NULL,
              PRIMARY KEY (tenant_code, type_code)
            ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
            """);
    }

    private void loadPersistedState() {
        loadVouchers();
        long maxEntryId = jdbcTemplate.query("SELECT voucher_json FROM fms_voucher_state", rs -> {
            long maximum = 0L;
            while (rs.next()) {
                VoucherRecord record = read(rs.getString(1), VoucherRecord.class);
                maximum = Math.max(maximum, record.entries().stream().mapToLong(VoucherEntryRecord::entryId).max().orElse(0L));
            }
            return maximum;
        });
        for (long value = 0; value < maxEntryId; value++) super.nextEntryId();

        long maxTemplateId = jdbcTemplate.query("SELECT template_json FROM fms_voucher_template_state", rs -> {
            long maximum = 0L;
            while (rs.next()) {
                VoucherTemplateRecord record = read(rs.getString(1), VoucherTemplateRecord.class);
                super.saveTemplate(record);
                maximum = Math.max(maximum, record.templateId());
            }
            return maximum;
        });
        for (long value = 0; value < maxTemplateId; value++) super.nextTemplateId();

        long maxSummaryId = jdbcTemplate.query("SELECT summary_json FROM fms_voucher_summary_state", rs -> {
            long maximum = 0L;
            while (rs.next()) {
                VoucherSummaryRecord record = read(rs.getString(1), VoucherSummaryRecord.class);
                super.saveSummary(record);
                maximum = Math.max(maximum, record.summaryId());
            }
            return maximum;
        });
        for (long value = 0; value < maxSummaryId; value++) super.nextSummaryId();

        jdbcTemplate.query("SELECT type_json FROM fms_voucher_type_state", rs -> {
            super.saveType(read(rs.getString(1), VoucherTypeRecord.class));
        });
    }

    private long loadVouchers() {
        return jdbcTemplate.query("SELECT voucher_json FROM fms_voucher_state ORDER BY voucher_id", rs -> {
            long maximum = 0L;
            while (rs.next()) {
                VoucherRecord record = read(rs.getString(1), VoucherRecord.class);
                super.save(record);
                maximum = Math.max(maximum, record.voucherId());
            }
            return maximum;
        });
    }

    private long maximumId(java.sql.Connection connection, String table) throws java.sql.SQLException {
        try (var statement = connection.createStatement();
             var resultSet = statement.executeQuery("SELECT COALESCE(MAX(voucher_id), 0) FROM " + table)) {
            resultSet.next();
            return resultSet.getLong(1);
        }
    }

    private boolean externalVoucherLinkTableExists(java.sql.Connection connection) throws java.sql.SQLException {
        try (var tables = connection.getMetaData().getTables(
            connection.getCatalog(), null, "external_voucher_link", new String[] {"TABLE"}
        )) {
            return tables.next();
        }
    }

    private boolean externalVoucherLinkTableExists() {
        return Boolean.TRUE.equals(jdbcTemplate.execute(
            (ConnectionCallback<Boolean>) this::externalVoucherLinkTableExists
        ));
    }

    private void advanceVoucherIdWatermark(long voucherId) {
        jdbcTemplate.update("""
            INSERT IGNORE INTO fms_voucher_id_watermark
            (sequence_name, last_issued_id, updated_at)
            VALUES ('voucher', 0, NOW())
            """);
        jdbcTemplate.update("""
            UPDATE fms_voucher_id_watermark
            SET last_issued_id = GREATEST(last_issued_id, ?), updated_at = NOW()
            WHERE sequence_name = 'voucher'
            """, voucherId);
    }

    private void persistVoucherRecord(VoucherRecord record) {
        String existingTenant = voucherTenant(record.voucherId());
        if (existingTenant != null) {
            if (!existingTenant.equals(record.tenantCode())) {
                throw new IllegalStateException("凭证 ID 已属于其他企业，拒绝覆盖");
            }
            updateVoucherRecord(record);
            return;
        }
        if (externalVoucherLinkTableExists()
            && jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM external_voucher_link WHERE voucher_id = ?",
                Integer.class,
                record.voucherId()
            ) > 0) {
            throw new IllegalStateException("凭证 ID 已被外部凭证关联占用，拒绝复用");
        }

        try {
            jdbcTemplate.update("""
                INSERT INTO fms_voucher_state
                (voucher_id, tenant_code, fiscal_year, fiscal_month, voucher_json, updated_at)
                VALUES (?, ?, ?, ?, ?, NOW())
                """, record.voucherId(), record.tenantCode(), record.year(), record.month(), write(record));
        } catch (DuplicateKeyException exception) {
            String concurrentTenant = voucherTenant(record.voucherId());
            if (!record.tenantCode().equals(concurrentTenant)) {
                throw new IllegalStateException("凭证 ID 已属于其他企业，拒绝覆盖", exception);
            }
            updateVoucherRecord(record);
        }
    }

    private String voucherTenant(long voucherId) {
        List<String> tenants = jdbcTemplate.query(
            "SELECT tenant_code FROM fms_voucher_state WHERE voucher_id = ?",
            (resultSet, rowNumber) -> resultSet.getString(1),
            voucherId
        );
        return tenants.stream().findFirst().orElse(null);
    }

    private void updateVoucherRecord(VoucherRecord record) {
        int updated = jdbcTemplate.update("""
            UPDATE fms_voucher_state
            SET fiscal_year = ?, fiscal_month = ?, voucher_json = ?, updated_at = NOW()
            WHERE voucher_id = ? AND tenant_code = ?
            """, record.year(), record.month(), write(record), record.voucherId(), record.tenantCode());
        if (updated != 1) {
            throw new IllegalStateException("凭证保存期间记录发生变化，拒绝覆盖");
        }
    }

    private String write(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("凭证持久化失败", exception);
        }
    }

    private <T> T read(String json, Class<T> type) {
        try {
            return objectMapper.readValue(json, type);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("凭证持久化数据无法读取", exception);
        }
    }
}
