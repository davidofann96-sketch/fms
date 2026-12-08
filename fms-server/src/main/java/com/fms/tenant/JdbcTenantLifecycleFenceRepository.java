package com.fms.tenant;

import java.sql.SQLException;
import java.util.List;
import java.util.Locale;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * 主业务 DataSource 上的租户生命周期锁锚点仓储。
 *
 * <p>锁查询只从数据库返回当前行，不读取任何进程内状态。调用方必须在同一
 * 主 DataSource 事务中保持返回查询取得的锁，直到业务写入完成。</p>
 */
@Repository
class JdbcTenantLifecycleFenceRepository implements TenantLifecycleFenceRepository {
    private static final String TABLE = "fms_tenant_lifecycle_fence";
    private static final String CODE_LOCK_TABLE = "fms_tenant_code_lock";
    private static final String SHARE_LOCK = " FOR SHARE";
    private static final String MYSQL_57_SHARE_LOCK = " LOCK IN SHARE MODE";
    private static final String UPDATE_LOCK = " FOR UPDATE";

    private final JdbcTemplate jdbcTemplate;
    private final TenantIdentityRegistrationMapper identityMapper;

    JdbcTenantLifecycleFenceRepository(JdbcTemplate jdbcTemplate, TenantIdentityRegistrationMapper identityMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.identityMapper = identityMapper;
    }

    @Override
    public javax.sql.DataSource lockDataSource() {
        return jdbcTemplate.getDataSource();
    }

    /**
     * 取得编码的稳定排他锁。该行一旦建立便永不删除；只有没有任何身份历史的
     * 首次创建允许由此入口插入，避免依赖默认隔离级别下的 registry 间隙锁。
     */
    @Override
    public void lockCodeForCreate(String tenantCode) {
        String stableCode = stableCode(tenantCode);
        try {
            if (selectCodeLock(stableCode, "").isEmpty()) {
                if (hasIdentityHistory(stableCode)) {
                    throw new TenantLifecycleFenceException("租户编码稳定锁缺失，拒绝自动修复");
                }
                jdbcTemplate.update("""
                    INSERT IGNORE INTO fms_tenant_code_lock (tenant_code_key, created_at)
                    VALUES (?, NOW(6))
                    """, stableCode);
            }
            List<String> rows = selectCodeLock(stableCode, UPDATE_LOCK);
            if (rows.size() != 1 || !stableCode.equals(rows.getFirst())) {
                throw new TenantLifecycleFenceException("租户编码稳定锁缺失或重复");
            }
        } catch (TenantLifecycleFenceException exception) {
            throw exception;
        } catch (DataAccessException exception) {
            throw new TenantLifecycleFenceException("租户编码稳定锁读取失败", exception);
        }
    }

    @Override
    public void requireNoHistoricalIdentity(String tenantCode) {
        requireCode(tenantCode);
        if (!org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new TenantLifecycleFenceException("企业编码身份历史核验必须在主事务内执行");
        }
        try {
            Integer historical = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM fms_tenant_identity_registry WHERE tenant_code = ?",
                Integer.class, tenantCode);
            if (historical == null || historical != 0) {
                throw new TenantLifecycleFenceException("已登记过的企业编码不能再次创建");
            }
        } catch (TenantLifecycleFenceException invalid) {
            throw invalid;
        } catch (DataAccessException invalid) {
            throw new TenantLifecycleFenceException("企业编码身份历史核验失败");
        }
    }

    /** 只锁已有稳定行；缺失时不插入、不修复，直接闭锁。 */
    @Override
    public void lockExistingCodeForShare(String tenantCode) {
        String stableCode = stableCode(tenantCode);
        List<String> rows;
        try {
            rows = selectCodeLock(stableCode, SHARE_LOCK);
        } catch (DataAccessException exception) {
            if (!isUnsupportedShareSyntax(exception)) {
                throw new TenantLifecycleFenceException("租户编码稳定锁读取失败", exception);
            }
            try {
                rows = selectCodeLock(stableCode, MYSQL_57_SHARE_LOCK);
            } catch (DataAccessException fallbackException) {
                throw new TenantLifecycleFenceException("租户编码稳定锁读取失败", fallbackException);
            }
        }
        if (rows.size() != 1 || !stableCode.equals(rows.getFirst())) {
            throw new TenantLifecycleFenceException("租户编码稳定锁缺失或重复");
        }
    }

    @Override
    public void lockExistingCodeForUpdate(String tenantCode) {
        String stableCode = stableCode(tenantCode);
        try {
            List<String> rows = selectCodeLock(stableCode, UPDATE_LOCK);
            if (rows.size() != 1 || !stableCode.equals(rows.getFirst())) {
                throw new TenantLifecycleFenceException("租户编码稳定锁缺失或重复");
            }
        } catch (TenantLifecycleFenceException exception) {
            throw exception;
        } catch (DataAccessException exception) {
            throw new TenantLifecycleFenceException("租户编码稳定锁读取失败", exception);
        }
    }

    @Override
    public TenantLifecycleFenceState lockForShare(String tenantCode) {
        lockExistingCodeForShare(tenantCode);
        return readLocked(tenantCode, SHARE_LOCK, true);
    }

    @Override
    public TenantLifecycleFenceState lockForUpdate(String tenantCode) {
        lockExistingCodeForUpdate(tenantCode);
        return readLocked(tenantCode, UPDATE_LOCK, false);
    }

    @Override
    @Transactional
    public void create(String tenantCode, TenantStatus status) {
        createIdentity(tenantCode, status);
    }

    @Override
    @Transactional
    public long createAndGetTenantId(String tenantCode, TenantStatus status) {
        return createIdentity(tenantCode, status);
    }

    private long createIdentity(String tenantCode, TenantStatus status) {
        requireCode(tenantCode);
        requireStatus(status);
        try {
            lockCodeForCreate(tenantCode);
            Integer historicalIdentities = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM fms_tenant_identity_registry WHERE tenant_code = ?",
                Integer.class, tenantCode);
            if (historicalIdentities == null || historicalIdentities != 0) {
                throw new TenantLifecycleFenceException("已登记过的企业编码不能再次创建");
            }
            TenantIdentityRegistrationRow registration = new TenantIdentityRegistrationRow(tenantCode);
            int registered = identityMapper.insert(registration);
            Long generatedId = registration.getTenantId();
            if (registered != 1 || generatedId == null || generatedId <= 0) {
                throw new TenantLifecycleFenceException("租户生命周期身份登记失败");
            }
            long tenantId = generatedId;
            int inserted = jdbcTemplate.update("""
                INSERT INTO fms_tenant_lifecycle_fence
                  (fence_key, tenant_id, tenant_code, status, updated_at)
                VALUES (?, ?, ?, ?, NOW(6))
                """, TenantLifecycleFenceRepository.keyFor(tenantCode), tenantId, tenantCode, status.name());
            if (inserted != 1) {
                throw new TenantLifecycleFenceException("租户生命周期锁锚点创建失败");
            }
            return tenantId;
        } catch (TenantLifecycleFenceException exception) {
            throw exception;
        } catch (DataAccessException exception) {
            throw new TenantLifecycleFenceException("租户生命周期锁锚点创建失败", exception);
        }
    }

    /** 在同一事务中更新状态；方法自身会重新取得并验证排他锁。 */
    @Override
    @Transactional
    public void updateStatusWhileLocked(String tenantCode, TenantStatus status) {
        requireCode(tenantCode);
        requireStatus(status);
        lockExistingCodeForUpdate(tenantCode);
        // Re-check under the same transaction so a direct caller cannot update
        // the anchor without first acquiring its exclusive row lock.
        lockForUpdate(tenantCode);
        try {
            int updated = jdbcTemplate.update("""
                UPDATE fms_tenant_lifecycle_fence
                SET status = ?, updated_at = NOW(6)
                WHERE fence_key = ? AND tenant_code = ?
                """, status.name(), TenantLifecycleFenceRepository.keyFor(tenantCode), tenantCode);
            if (updated != 1) {
                throw new TenantLifecycleFenceException("租户生命周期锁锚点缺失或损坏");
            }
        } catch (TenantLifecycleFenceException exception) {
            throw exception;
        } catch (DataAccessException exception) {
            throw new TenantLifecycleFenceException("租户生命周期锁锚点更新失败", exception);
        }
    }

    /** 删除前先取得排他锁，防止未加锁删除锚点。 */
    @Override
    @Transactional
    public void delete(String tenantCode) {
        lockExistingCodeForUpdate(tenantCode);
        TenantLifecycleFenceState locked = lockForUpdate(tenantCode);
        try {
            if (locked.status() != TenantStatus.disabled) {
                throw new TenantLifecycleFenceException("企业禁用后才可删除生命周期锁锚点");
            }
            int retired = jdbcTemplate.update("""
                UPDATE fms_tenant_identity_registry SET retired_at = NOW(6)
                WHERE tenant_id = ? AND tenant_code = ? AND retired_at IS NULL
                """, locked.tenantId(), tenantCode);
            if (retired != 1) {
                throw new TenantLifecycleFenceException("租户生命周期身份登记缺失或已失效");
            }
            int deleted = jdbcTemplate.update(
                "DELETE FROM " + TABLE + " WHERE fence_key = ? AND tenant_id = ? AND tenant_code = ?",
                locked.fenceKey(), locked.tenantId(), tenantCode
            );
            if (deleted != 1) {
                throw new TenantLifecycleFenceException("租户生命周期锁锚点缺失或损坏");
            }
        } catch (TenantLifecycleFenceException exception) {
            throw exception;
        } catch (DataAccessException exception) {
            throw new TenantLifecycleFenceException("租户生命周期锁锚点删除失败", exception);
        }
    }

    private TenantLifecycleFenceState readLocked(String tenantCode, String lockClause, boolean shareLock) {
        requireCode(tenantCode);
        String key = TenantLifecycleFenceRepository.keyFor(tenantCode);
        List<FenceRow> rows;
        try {
            rows = select(key, lockClause);
        } catch (DataAccessException exception) {
            // MySQL 5.7 uses LOCK IN SHARE MODE; retain the explicit FOR SHARE path
            // for databases that support the modern spelling.
            if (!shareLock || !isUnsupportedShareSyntax(exception)) {
                throw new TenantLifecycleFenceException("租户生命周期锁锚点读取失败", exception);
            }
            try {
                rows = select(key, MYSQL_57_SHARE_LOCK);
            } catch (DataAccessException fallbackException) {
                throw new TenantLifecycleFenceException("租户生命周期锁锚点读取失败", fallbackException);
            }
        }
        if (rows.size() != 1) {
            throw new TenantLifecycleFenceException("租户生命周期锁锚点缺失或重复");
        }
        FenceRow row = rows.get(0);
        if (!key.equals(row.fenceKey()) || !tenantCode.equals(row.tenantCode())) {
            throw new TenantLifecycleFenceException("租户生命周期锁锚点租户不一致");
        }
        TenantStatus status;
        try {
            status = TenantStatus.valueOf(row.status());
        } catch (RuntimeException exception) {
            throw new TenantLifecycleFenceException("租户生命周期锁锚点状态未知", exception);
        }
        if (row.tenantId() <= 0) {
            throw new TenantLifecycleFenceException("租户生命周期身份缺失或损坏");
        }
        return new TenantLifecycleFenceState(row.tenantId(), row.fenceKey(), row.tenantCode(), status);
    }

    private List<FenceRow> select(String key, String lockClause) {
        return jdbcTemplate.query("""
            SELECT f.fence_key, f.tenant_id, f.tenant_code, f.status
            FROM fms_tenant_lifecycle_fence f
            JOIN fms_tenant_identity_registry r
              ON r.tenant_id = f.tenant_id
             AND r.tenant_code = f.tenant_code
             AND r.retired_at IS NULL
            WHERE f.fence_key = ?
            """ + lockClause, (resultSet, rowNum) -> new FenceRow(
                resultSet.getString("fence_key"),
                resultSet.getLong("tenant_id"),
                resultSet.getString("tenant_code"),
                resultSet.getString("status")
            ), key);
    }

    private List<String> selectCodeLock(String stableCode, String lockClause) {
        return jdbcTemplate.query("""
            SELECT tenant_code_key
            FROM fms_tenant_code_lock
            WHERE tenant_code_key = ?
            """ + lockClause, (resultSet, rowNum) -> resultSet.getString("tenant_code_key"), stableCode);
    }

    private boolean hasIdentityHistory(String stableCode) {
        Integer count = jdbcTemplate.queryForObject("""
            SELECT CASE WHEN EXISTS (
                SELECT 1 FROM fms_tenant_identity_registry
                WHERE UPPER(tenant_code) = ?
            ) OR EXISTS (
                SELECT 1 FROM fms_tenant_lifecycle_fence
                WHERE UPPER(tenant_code) = ?
            ) OR EXISTS (
                SELECT 1 FROM fms_repository_state
                WHERE state_namespace = 'tenant' AND UPPER(state_key) = ?
            ) THEN 1 ELSE 0 END
            """, Integer.class, stableCode, stableCode, stableCode);
        return count != null && count > 0;
    }

    private String stableCode(String tenantCode) {
        requireCode(tenantCode);
        return tenantCode.toUpperCase(Locale.ROOT);
    }

    private boolean isUnsupportedShareSyntax(DataAccessException exception) {
        Throwable current = exception;
        while (current != null) {
            if (current instanceof SQLException sqlException && sqlException.getErrorCode() == 1064) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    private void requireCode(String tenantCode) {
        TenantCodeValidator.requireValid(tenantCode);
    }

    private void requireStatus(TenantStatus status) {
        if (status == null) {
            throw new TenantLifecycleFenceException("租户生命周期锁锚点状态缺失");
        }
    }

    private record FenceRow(String fenceKey, long tenantId, String tenantCode, String status) {}
}
