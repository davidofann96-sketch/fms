package com.fms.crossauth;

import com.fms.common.exception.BusinessException;
import com.fms.tenant.TenantCodeValidator;
import com.fms.tenant.TenantLifecycleFenceRepository;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantLifecycleFenceState;
import com.fms.tenant.TenantDirectoryInfo;
import com.fms.tenant.TenantService;
import com.fms.tenant.TenantStatus;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * 跨企业关系的生命周期锁协调器。
 *
 * <p>调用方必须在主数据库事务内调用本类；所有锁均按企业编码字典序取得，避免
 * A→B 与 B→A 并发写入时形成锁顺序反转。锁锚点和企业状态都从当前数据库事实校验，
 * 任何缺失、损坏或不一致均失败关闭。</p>
 */
@Service
public class CrossTenantLifecycleLockCoordinator {
    private final TenantLifecycleFenceRepository lifecycleFence;
    private final TenantService tenantService;
    private final CrossTenantAuthorizationRepository authorizationRepository;
    private final com.fms.tenant.TenantTransactionWriteLock transactionWriteLock;
    private final org.mybatis.spring.SqlSessionTemplate sessions;
    private CrossTenantVersionedRepository archiveRelations;
    private com.fms.tenant.TenantDirectoryMapper archiveDirectories;

    public CrossTenantLifecycleLockCoordinator(
        TenantLifecycleFenceRepository lifecycleFence,
        TenantService tenantService,
        CrossTenantAuthorizationRepository authorizationRepository
    ) {
        this(lifecycleFence, tenantService, authorizationRepository, null, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public CrossTenantLifecycleLockCoordinator(
        TenantLifecycleFenceRepository lifecycleFence,
        @Lazy TenantService tenantService,
        CrossTenantAuthorizationRepository authorizationRepository,
        com.fms.tenant.TenantTransactionWriteLock transactionWriteLock,
        org.mybatis.spring.SqlSessionTemplate sessions
    ) {
        this.lifecycleFence = lifecycleFence;
        this.tenantService = tenantService;
        this.authorizationRepository = authorizationRepository;
        this.transactionWriteLock = transactionWriteLock;
        this.sessions = sessions;
    }

    @org.springframework.beans.factory.annotation.Autowired
    void bindArchiveRelations(CrossTenantVersionedRepository relations, com.fms.tenant.TenantDirectoryMapper directories) {
        this.archiveRelations = relations;
        this.archiveDirectories = directories;
    }

    /** 关系新增、编辑、分配、移除和撤销使用的双方排他锁。 */
    public void lockPairForWrite(String firstTenantCode, String secondTenantCode) {
        lockPairForWrite(firstTenantCode, secondTenantCode, true);
    }

    /** 到期落态沿当前字典序锁，禁用企业仍核稳定的禁用锚。 */
    void lockPairForExpiration(String firstTenantCode, String secondTenantCode) {
        lockPairForWrite(firstTenantCode, secondTenantCode, false);
    }

    void lockPairForReceiptRead(String firstTenantCode, String secondTenantCode) {
        lockPairForWrite(firstTenantCode, secondTenantCode, false);
    }

    private void lockPairForWrite(String firstTenantCode, String secondTenantCode, boolean requireEnabled) {
        if (transactionWriteLock == null || sessions == null) throw new TenantLifecycleLockException("跨企业写锁依赖未配置");
        transactionWriteLock.requireExclusiveLifecycleAvailable(firstTenantCode);
        transactionWriteLock.requireExclusiveLifecycleAvailable(secondTenantCode);
        Map<String, TenantLifecycleFenceState> states = lockPair(firstTenantCode, secondTenantCode, true, requireEnabled);
        transactionWriteLock.lockCrossAuthorizationPair(new LockedPairProof(sessions, states));
    }

    /** 跨企业视图切换使用的双方共享锁；发放上下文前必须确认双方仍启用。 */
    public void lockPairForRead(String firstTenantCode, String secondTenantCode) {
        lockPair(firstTenantCode, secondTenantCode, false, true);
    }

    private Map<String, TenantLifecycleFenceState> lockPair(String firstTenantCode, String secondTenantCode, boolean exclusive,
            boolean requireEnabled) {
        TenantCodeValidator.requireValid(firstTenantCode);
        TenantCodeValidator.requireValid(secondTenantCode);
        if (firstTenantCode.equals(secondTenantCode)) {
            throw new TenantLifecycleLockException("跨企业关系不能锁定同一企业两次");
        }
        Map<String, TenantLifecycleFenceState> states = lockCodes(
            List.of(firstTenantCode, secondTenantCode), exclusive
        );
        for (String code : List.of(firstTenantCode, secondTenantCode)) {
            TenantLifecycleFenceState state = states.get(code);
            if (requireEnabled && state.status() != TenantStatus.enabled) {
                throw new BusinessException(
                    4418, "跨企业关系涉及的企业必须处于启用状态", HttpStatus.CONFLICT
                );
            }
        }
        return Map.copyOf(states);
    }

    /**
     * 企业归档/重置/删除使用的关系图锁。
     *
     * <p>归档读取用共享锁，重置/删除用排他锁；当前企业允许为 disabled，关系另一端
     * 只要求状态可识别。先读取关系图获取候选编码，再按稳定顺序加锁并重新读取关系，
     * 防止新增关系在当前企业锁保护下漂移进快照。</p>
     */
    public TenantLifecycleFenceState lockTenantGraphForArchive(String tenantCode, boolean exclusive) {
        TenantCodeValidator.requireValid(tenantCode);
        if (archiveRelations != null) {
            long tenantId = requireArchiveTenantId(tenantCode);
            var candidate = currentArchiveGraph(tenantId, tenantCode);
            var locked = lockCodes(new ArrayList<>(candidate.keySet()), exclusive);
            var current = currentArchiveGraph(tenantId, tenantCode);
            for (var entry : current.entrySet()) {
                var state = locked.get(entry.getKey());
                if (state == null || state.tenantId() != entry.getValue()) {
                    throw new TenantLifecycleLockException("关系图在生命周期锁定后发生漂移");
                }
            }
            return locked.get(tenantCode);
        }
        Set<String> candidateCodes = new LinkedHashSet<>();
        candidateCodes.add(tenantCode);
        for (CrossTenantAuthorization authorization : safeAuthorizations()) {
            if (tenantCode.equals(authorization.sourceTenantCode())
                || tenantCode.equals(authorization.targetTenantCode())) {
                addRelationCodes(candidateCodes, authorization);
            }
        }
        Map<String, TenantLifecycleFenceState> states = lockCodes(
            new ArrayList<>(candidateCodes), exclusive
        );
        for (CrossTenantAuthorization authorization : safeAuthorizations()) {
            if (tenantCode.equals(authorization.sourceTenantCode())
                || tenantCode.equals(authorization.targetTenantCode())) {
                addRelationCodes(candidateCodes, authorization);
                if (!states.containsKey(authorization.sourceTenantCode())
                    || !states.containsKey(authorization.targetTenantCode())) {
                    throw new TenantLifecycleLockException("关系图在生命周期锁定后发生漂移");
                }
            }
        }
        return states.get(tenantCode);
    }

    long requireArchiveTenantId(String tenantCode) {
        archiveRelations.requireSession();
        var row = archiveDirectories.findDirectory(tenantCode);
        if (row == null || row.getId() == null || row.getId() <= 0 || !tenantCode.equals(row.getTenantCode())) {
            throw new TenantLifecycleLockException("企业归档目录身份不可核");
        }
        return row.getId();
    }

    private Map<String, Long> currentArchiveGraph(long tenantId, String tenantCode) {
        Map<String, Long> codes = new LinkedHashMap<>();
        codes.put(tenantCode, tenantId);
        for (var edge : archiveRelations.archiveEdges(tenantId)) {
            boolean source = edge.sourceId() == tenantId;
            if (!(source ? edge.sourceCode() : edge.targetCode()).equals(tenantCode)) {
                throw new TenantLifecycleLockException("跨企业关系与本企目录身份不一致");
            }
            long peerId = source ? edge.targetId() : edge.sourceId();
            String peerCode = source ? edge.targetCode() : edge.sourceCode();
            Long existing = codes.get(peerCode);
            if (existing != null && existing == peerId) continue;
            var peer = archiveDirectories.findDirectoryById(peerId);
            // 已退出生命周期的旧对端仍出现在历史里，不使用同码新企业的锁。
            if (peer == null && !"ACTIVE".equals(edge.status())) continue;
            if (peer == null || !peerCode.equals(peer.getTenantCode()) || existing != null) {
                throw new TenantLifecycleLockException("跨企业关系对端目录身份不可核");
            }
            codes.put(peerCode, peerId);
        }
        return codes;
    }

    private Map<String, TenantLifecycleFenceState> lockCodes(List<String> codes, boolean exclusive) {
        List<String> ordered = codes.stream()
            .distinct()
            .sorted(Comparator.naturalOrder())
            .toList();
        Map<String, TenantLifecycleFenceState> states = new LinkedHashMap<>();
        for (String code : ordered) {
            TenantLifecycleFenceState state;
            try {
                state = exclusive
                    ? lifecycleFence.lockForUpdate(code)
                    : lifecycleFence.lockForShare(code);
            } catch (RuntimeException exception) {
                throw new TenantLifecycleLockException("企业生命周期锁读取失败", exception);
            }
            validateAnchor(code, state);
            states.put(code, state);
        }
        return states;
    }

    private void validateAnchor(String expectedCode, TenantLifecycleFenceState state) {
        if (state == null || state.status() == null || !expectedCode.equals(state.tenantCode())) {
            throw new TenantLifecycleLockException("企业生命周期锁锚点缺失、损坏或租户不一致");
        }
        TenantDirectoryInfo tenant;
        try {
            tenant = tenantService.directoryInfo(expectedCode);
        } catch (RuntimeException exception) {
            throw new TenantLifecycleLockException("企业生命周期锁锚点对应企业缺失", exception);
        }
        if (tenant == null || !expectedCode.equals(tenant.tenantCode()) || tenant.status() != state.status()) {
            throw new TenantLifecycleLockException("企业状态与生命周期锁锚点不一致");
        }
    }

    /** 只能由真实双方排他生命周期SQL锁及目录核后签发。 */
    public static final class LockedPairProof {
        private final org.mybatis.spring.SqlSessionTemplate sessions;
        private final javax.sql.DataSource source;
        private final org.springframework.jdbc.datasource.ConnectionHolder holder;
        private final java.sql.Connection connection;
        private final Thread owner = Thread.currentThread();
        private final List<String> codes;
        private LockedPairProof(org.mybatis.spring.SqlSessionTemplate sessions, Map<String, TenantLifecycleFenceState> states) {
            this.sessions = java.util.Objects.requireNonNull(sessions);
            var environment = sessions.getSqlSessionFactory().getConfiguration().getEnvironment();
            if (environment == null || sessions.getExecutorType() != org.apache.ibatis.session.ExecutorType.SIMPLE
                || !(environment.getTransactionFactory() instanceof org.mybatis.spring.transaction.SpringManagedTransactionFactory)) {
                throw new TenantLifecycleLockException("跨企业写锁缺少原主会话");
            }
            this.source = environment.getDataSource();
            Object resource = org.springframework.transaction.support.TransactionSynchronizationManager.getResource(source);
            if (!(resource instanceof org.springframework.jdbc.datasource.ConnectionHolder current)) {
                throw new TenantLifecycleLockException("跨企业写锁缺少原主连接");
            }
            this.holder = current; this.connection = sessions.getConnection();
            this.codes = states.keySet().stream().sorted().toList();
            if (codes.size() != 2 || states.values().stream().anyMatch(state -> state == null || state.tenantId() <= 0)
                || states.get(codes.get(0)).tenantId() == states.get(codes.get(1)).tenantId()) {
                throw new TenantLifecycleLockException("跨企业写锁双方身份无效");
            }
            requireCurrent();
        }
        public void requireCurrent() {
            if (owner != Thread.currentThread()
                || !org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()
                || !org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()
                || org.springframework.transaction.support.TransactionSynchronizationManager.isCurrentTransactionReadOnly()
                || !Integer.valueOf(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED)
                    .equals(org.springframework.transaction.support.TransactionSynchronizationManager.getCurrentTransactionIsolationLevel())
                || org.springframework.transaction.support.TransactionSynchronizationManager.getResource(source) != holder
                || holder.getConnection() != connection || sessions.getConnection() != connection) {
                throw new TenantLifecycleLockException("跨企业写锁原事务连接已变化");
            }
        }
        public List<String> tenantCodes() { requireCurrent(); return codes; }
    }
    private List<CrossTenantAuthorization> safeAuthorizations() {
        List<CrossTenantAuthorization> authorizations = authorizationRepository.findAll();
        if (authorizations == null) {
            throw new TenantLifecycleLockException("跨企业关系仓储不可用");
        }
        return authorizations;
    }

    private void addRelationCodes(Set<String> codes, CrossTenantAuthorization authorization) {
        String source = authorization.sourceTenantCode();
        String target = authorization.targetTenantCode();
        try {
            TenantCodeValidator.requireValid(source);
            TenantCodeValidator.requireValid(target);
        } catch (RuntimeException exception) {
            throw new TenantLifecycleLockException("跨企业关系企业编码损坏", exception);
        }
        if (source.equals(target)) {
            throw new TenantLifecycleLockException("跨企业关系两端企业不能相同");
        }
        codes.add(source);
        codes.add(target);
    }

    /** 关系锁锚点异常不应被转换为可继续执行的业务结果。 */
    public static final class TenantLifecycleLockException extends TenantLifecycleFenceException {
        public TenantLifecycleLockException(String message) {
            super(message);
        }

        public TenantLifecycleLockException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
