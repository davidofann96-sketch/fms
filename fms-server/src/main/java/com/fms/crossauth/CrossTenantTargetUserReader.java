package com.fms.crossauth;

import com.fms.auth.TenantUserFactsRow;
import com.fms.tenant.TenantCodeValidator;
import com.fms.tenant.TenantDirectoryMapper;
import com.fms.tenant.TenantDirectoryRow;
import com.fms.tenant.TenantLifecycleFenceException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import javax.sql.DataSource;
import org.springframework.jdbc.datasource.ConnectionHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 只在跨企业生命周期锁保护的主RC事务中读取当前目标成员及企业用户事实。 */
@Service
public class CrossTenantTargetUserReader {
    private final DataSource source;
    private final TenantDirectoryMapper directory;
    private final CrossTenantTargetUserMapper users;

    public CrossTenantTargetUserReader(DataSource source, TenantDirectoryMapper directory,
        CrossTenantTargetUserMapper users) {
        this.source = source;
        this.directory = directory;
        this.users = users;
    }

    Optional<TargetUser> findTargetUser(CrossTenantAuthorization lockedRelation, long userId) {
        try (ReadScope scope = openScope(lockedRelation)) {
            List<CrossTenantTargetUserRow> rows = users.selectTargetUser(ReadScope.requireForSql(scope), userId);
            scope.requireBound();
            if (rows == null || rows.size() > 1) {
                throw new TenantLifecycleFenceException("跨企业目标用户事实缺失或不唯一");
            }
            if (rows.isEmpty()) return Optional.empty();
            CrossTenantTargetUserRow row = rows.getFirst();
            validateUserRow(scope, row, userId);
            return Optional.of(new TargetUser(userId, row.getProfileUserId() != null, row.getMemberUserId() != null,
                row.getMemberEnabled(), row.getMemberDeleted(), row.getUserEnabled(), row.getUserDeleted()));
        }
    }

    Optional<TargetUser> findVersionedTargetUser(CrossTenantAuthorizationService.VersionedTargetMember proof, long userId) {
        if (proof == null || userId <= 0) throw new TenantLifecycleFenceException("跨企业分配成员目标无效");
        proof.requireCurrent();
        try (ReadScope scope = openVersionedScope(proof)) {
            List<CrossTenantTargetUserRow> rows = users.selectTargetUser(ReadScope.requireForSql(scope), userId);
            scope.requireBound(); proof.requireCurrent();
            if (rows == null || rows.size() > 1) throw new TenantLifecycleFenceException("跨企业目标用户事实缺失或不唯一");
            if (rows.isEmpty()) return Optional.empty();
            CrossTenantTargetUserRow row = rows.getFirst();
            validateUserRow(scope, row, userId);
            return Optional.of(new TargetUser(userId, row.getProfileUserId() != null, row.getMemberUserId() != null,
                row.getMemberEnabled(), row.getMemberDeleted(), row.getUserEnabled(), row.getUserDeleted()));
        }
    }

    record EligibleMember(long userId, String display, Long assignmentRevision, String assignmentState,
        String assignmentVersion, java.util.Set<CrossTenantPackageCatalog.PermissionPackage> assignedPermissions) { }
    record EligiblePage(long total, List<EligibleMember> rows) { }
    record AssignmentMember(long userId, String display, long revision, String version,
        java.util.Set<CrossTenantPackageCatalog.PermissionPackage> permissions) { }
    record AssignmentPage(long total, List<AssignmentMember> rows) { }

    AssignmentPage findVersionedAssignments(CrossTenantAuthorizationService.VersionedTargetMember proof,
            String keyword, int page, int pageSize) {
        if (proof == null || page < 1 || pageSize < 1 || pageSize > 100) {
            throw new TenantLifecycleFenceException("跨企业分配分页范围无效");
        }
        byte[] bytes = null;
        if (keyword != null && !keyword.isEmpty()) {
            if (!java.nio.charset.StandardCharsets.UTF_8.newEncoder().canEncode(keyword)) throw new IllegalArgumentException("成员搜索文本无效");
            bytes = keyword.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        }
        long offset = Math.multiplyExact((long) page - 1, (long) pageSize);
        proof.requireCurrent();
        try (ReadScope scope = openVersionedScope(proof)) {
            Long invalid = users.countInvalidAssignmentFacts(ReadScope.requireForSql(scope));
            scope.requireBound(); proof.requireCurrent();
            if (invalid == null || invalid != 0) throw new TenantLifecycleFenceException("跨企业分配或成员事实不可核");
            List<CrossTenantAssignmentListRow> rows = users.selectAssignmentPage(ReadScope.requireForSql(scope), bytes, pageSize, offset);
            scope.requireBound(); proof.requireCurrent();
            if (rows == null || rows.isEmpty() || rows.getFirst() == null || rows.getFirst().total() == null
                || rows.getFirst().total() < 0) throw new TenantLifecycleFenceException("跨企业分配分页事实不可核");
            long total = rows.getFirst().total();
            var result = new ArrayList<AssignmentMember>();
            var seen = new java.util.HashSet<Long>();
            for (var row : rows) {
                if (row == null || !Long.valueOf(total).equals(row.total())) throw new TenantLifecycleFenceException("跨企业分配总数不一致");
                if (row.userId() == null) {
                    if (rows.size() != 1 || row.userDisplay() != null || row.revision() != null || row.state() != null
                        || row.version() != null || row.assignedPermissions() != null) throw new TenantLifecycleFenceException("跨企业分配空页事实不一致");
                    continue;
                }
                if (row.userId() <= 0 || !seen.add(row.userId()) || row.revision() == null || row.revision() <= 0
                    || !"ACTIVE".equals(row.state())) throw new TenantLifecycleFenceException("跨企业分配分页身份无效");
                try { CrossTenantPackageCatalog.packageActions(row.version()); }
                catch (RuntimeException unknown) { throw new TenantLifecycleFenceException("跨企业分配版本不可核"); }
                var packages = CrossTenantVersionedRepository.parsePackages(row.assignedPermissions());
                List<CrossTenantTargetUserRow> member = users.selectTargetUser(ReadScope.requireForSql(scope), row.userId());
                scope.requireBound(); proof.requireCurrent();
                if (member == null || member.size() > 1) throw new TenantLifecycleFenceException("跨企业分配成员身份不可核");
                String display = null;
                if (!member.isEmpty()) {
                    var facts = member.getFirst();
                    validateUserRow(scope, facts, row.userId());
                    if (facts.getMemberUserId() != null && facts.getProfileUserId() != null) display = row.userDisplay();
                }
                result.add(new AssignmentMember(row.userId(), display, row.revision(), row.version(), packages));
            }
            scope.requireBound(); proof.requireCurrent();
            return new AssignmentPage(total, List.copyOf(result));
        }
    }

    EligiblePage findVersionedEligibleUsers(CrossTenantAuthorizationService.VersionedTargetMember proof,
            String keyword, int page, int pageSize) {
        if (proof == null || page < 1 || pageSize < 1 || pageSize > 100) {
            throw new TenantLifecycleFenceException("跨企业可选成员范围无效");
        }
        byte[] bytes = null;
        if (keyword != null && !keyword.isEmpty()) {
            if (!java.nio.charset.StandardCharsets.UTF_8.newEncoder().canEncode(keyword)) {
                throw new IllegalArgumentException("成员搜索文本无效");
            }
            bytes = keyword.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        }
        long offset = Math.multiplyExact((long) page - 1, (long) pageSize);
        proof.requireCurrent();
        try (ReadScope scope = openVersionedScope(proof)) {
            Long invalid = users.countInvalidEligibleFacts(ReadScope.requireForSql(scope));
            scope.requireBound(); proof.requireCurrent();
            if (invalid == null || invalid != 0) throw new TenantLifecycleFenceException("跨企业可选成员事实不可核");
            List<CrossTenantEligibleUserRow> rows = users.selectEligiblePage(ReadScope.requireForSql(scope), bytes, pageSize, offset);
            scope.requireBound(); proof.requireCurrent();
            if (rows == null || rows.isEmpty() || rows.getFirst() == null || rows.getFirst().total() == null
                || rows.getFirst().total() < 0) throw new TenantLifecycleFenceException("跨企业可选成员分页事实不可核");
            long total = rows.getFirst().total();
            var result = new ArrayList<EligibleMember>();
            var seen = new java.util.HashSet<Long>();
            for (var row : rows) {
                if (row == null || !Long.valueOf(total).equals(row.total())) throw new TenantLifecycleFenceException("跨企业可选成员总数不一致");
                if (row.userId() == null) {
                    if (rows.size() != 1 || row.userDisplay() != null || row.assignmentRevision() != null
                        || row.assignmentState() != null || row.assignmentVersion() != null || row.assignedPermissions() != null) {
                        throw new TenantLifecycleFenceException("跨企业可选成员空页事实不一致");
                    }
                    continue;
                }
                if (row.userId() <= 0 || !seen.add(row.userId())) throw new TenantLifecycleFenceException("跨企业可选成员身份重复或无效");
                if (row.assignmentRevision() == null) {
                    if (row.assignmentState() != null || row.assignmentVersion() != null || row.assignedPermissions() != null) {
                        throw new TenantLifecycleFenceException("跨企业可选成员分配版本不完整");
                    }
                } else {
                    if (row.assignmentRevision() <= 0 || row.assignmentState() == null
                        || !java.util.Set.of("ACTIVE", "REMOVED").contains(row.assignmentState())) {
                        throw new TenantLifecycleFenceException("跨企业可选成员分配事实无效");
                    }
                    try { CrossTenantPackageCatalog.packageActions(row.assignmentVersion()); }
                    catch (RuntimeException invalidVersion) { throw new TenantLifecycleFenceException("跨企业可选成员分配版本不可核"); }
                }
                List<CrossTenantTargetUserRow> member = users.selectTargetUser(ReadScope.requireForSql(scope), row.userId());
                scope.requireBound(); proof.requireCurrent();
                if (member == null || member.size() != 1) throw new TenantLifecycleFenceException("跨企业可选成员身份不可核");
                validateUserRow(scope, member.getFirst(), row.userId());
                if (!isActive(member.getFirst())) throw new TenantLifecycleFenceException("跨企业可选成员状态已变化");
                var packages = row.assignmentRevision() == null ? null : CrossTenantVersionedRepository.parsePackages(
                    row.assignedPermissions(), "REMOVED".equals(row.assignmentState()));
                result.add(new EligibleMember(row.userId(), row.userDisplay(), row.assignmentRevision(),
                    row.assignmentState(), row.assignmentVersion(), packages));
            }
            scope.requireBound(); proof.requireCurrent();
            return new EligiblePage(total, List.copyOf(result));
        }
    }

    private ReadScope openVersionedScope(CrossTenantAuthorizationService.VersionedTargetMember proof) {
        proof.requireCurrent();
        String code = proof.tenantCode();
        TenantCodeValidator.requireValid(code);
        ConnectionHolder holder = requireTransaction(source);
        ReadScope scope = new ReadScope(source, holder, holder.getConnection(), code);
        try {
            TransactionSynchronizationManager.registerSynchronization(scope.marker);
            scope.requireContext();
            TenantDirectoryRow target = directory.findDirectory(code);
            scope.requireContext(); proof.requireCurrent();
            if (target == null || !Long.valueOf(proof.tenantId()).equals(target.getId())
                || !code.equals(target.getTenantCode())) throw new TenantLifecycleFenceException("跨企业成员目标目录不一致");
            scope.bindTarget(target.getId(), code.toLowerCase(Locale.ROOT) + "_user", proof);
            return scope;
        } catch (RuntimeException | Error failure) { scope.close(); throw failure; }
    }
    List<Long> findCompanyAdminRecipientIds(CrossTenantAuthorization lockedRelation) {
        try (ReadScope scope = openScope(lockedRelation)) {
            List<CrossTenantTargetUserRow> rows = users.selectTargetMembers(ReadScope.requireForSql(scope));
            scope.requireBound();
            if (rows == null) throw new TenantLifecycleFenceException("跨企业目标成员事实缺失");
            List<Long> recipients = new ArrayList<>();
            java.util.HashSet<Long> seen = new java.util.HashSet<>();
            for (CrossTenantTargetUserRow row : rows) {
                validateMemberRow(scope, row);
                if (!seen.add(row.getUserId())) {
                    throw new TenantLifecycleFenceException("跨企业目标成员事实重复");
                }
                List<String> roleCodes;
                try {
                    roleCodes = TenantUserFactsRow.parseStringArrayStrict(row.getRoleCodesJson());
                } catch (IllegalArgumentException invalid) {
                    throw new TenantLifecycleFenceException("跨企业目标用户角色事实无效", invalid);
                }
                if (isActive(row) && roleCodes != null && roleCodes.contains("company_admin")) {
                    recipients.add(row.getUserId());
                }
            }
            scope.requireBound();
            return List.copyOf(recipients);
        }
    }

    ReadScope openScope(CrossTenantAuthorization relation) {
        if (relation == null || relation.id() <= 0 || relation.sourceTenantCode() == null
            || relation.targetTenantCode() == null || relation.sourceTenantCode().equals(relation.targetTenantCode())) {
            throw new TenantLifecycleFenceException("跨企业目标用户读取缺少当前授权关系");
        }
        try {
            TenantCodeValidator.requireValid(relation.sourceTenantCode());
            TenantCodeValidator.requireValid(relation.targetTenantCode());
        } catch (RuntimeException invalid) {
            throw new TenantLifecycleFenceException("跨企业目标用户读取的企业身份无效", invalid);
        }
        ConnectionHolder holder = requireTransaction(source);
        ReadScope scope = new ReadScope(source, holder, holder.getConnection(), relation.targetTenantCode());
        try {
            TransactionSynchronizationManager.registerSynchronization(scope.marker);
            scope.requireContext();
            TenantDirectoryRow target = directory.findDirectory(relation.targetTenantCode());
            scope.requireContext();
            if (target == null) throw new TenantLifecycleFenceException("跨企业目标企业目录缺失");
            target.requireConsistent();
            if (!relation.targetTenantCode().equals(target.getTenantCode()) || target.getId() == null || target.getId() <= 0) {
                throw new TenantLifecycleFenceException("跨企业目标企业目录身份不一致");
            }
            scope.bindTarget(target.getId(), target.getTenantCode().toLowerCase(Locale.ROOT) + "_user");
            return scope;
        } catch (RuntimeException | Error failure) {
            scope.close();
            throw failure;
        }
    }

    private static ConnectionHolder requireTransaction(DataSource source) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
            || !TransactionSynchronizationManager.isSynchronizationActive()
            || !(TransactionSynchronizationManager.getResource(source) instanceof ConnectionHolder holder)) {
            throw new TenantLifecycleFenceException("跨企业目标用户读取必须绑定当前主事务");
        }
        boolean autoCommit;
        int isolation;
        try {
            Connection connection = holder.getConnection();
            autoCommit = connection.getAutoCommit();
            isolation = connection.getTransactionIsolation();
        } catch (SQLException | IllegalStateException failure) {
            throw new TenantLifecycleFenceException("跨企业目标用户读取无法核实主连接状态", failure);
        }
        if (autoCommit || isolation != Connection.TRANSACTION_READ_COMMITTED) {
            throw new TenantLifecycleFenceException("跨企业目标用户读取要求非自动提交的主连接READ_COMMITTED事务");
        }
        return holder;
    }

    private static void validateUserRow(ReadScope scope, CrossTenantTargetUserRow row, long expectedUserId) {
        if (row == null || !scope.getTenantId().equals(row.getTenantId()) || row.getUserId() == null
            || row.getUserId() <= 0 || row.getUserId() != expectedUserId
            || !row.getUserId().equals(row.getIdentityUserId())) {
            throw new TenantLifecycleFenceException("跨企业目标用户身份事实不一致");
        }
        if (row.getProfileUserId() == null) {
            if (row.getUserEnabled() != null || row.getUserDeleted() != null || row.getRoleCodesJson() != null) {
                throw new TenantLifecycleFenceException("跨企业目标用户资料事实不一致");
            }
        } else if (!row.getUserId().equals(row.getProfileUserId()) || !validBit(row.getUserEnabled())
            || !validBit(row.getUserDeleted())) {
            throw new TenantLifecycleFenceException("跨企业目标用户资料事实不一致");
        }
        if (row.getMemberUserId() == null) {
            if (row.getMemberEnabled() != null || row.getMemberDeleted() != null) {
                throw new TenantLifecycleFenceException("跨企业目标成员身份事实不一致");
            }
        } else if (!row.getUserId().equals(row.getMemberUserId()) || !validBit(row.getMemberEnabled())
            || !validBit(row.getMemberDeleted())) {
            throw new TenantLifecycleFenceException("跨企业目标成员身份事实不一致");
        }
    }

    private static void validateMemberRow(ReadScope scope, CrossTenantTargetUserRow row) {
        if (row == null || !scope.getTenantId().equals(row.getTenantId()) || row.getUserId() == null
            || row.getUserId() <= 0 || !row.getUserId().equals(row.getMemberUserId())
            || !row.getUserId().equals(row.getIdentityUserId()) || !row.getUserId().equals(row.getProfileUserId())
            || !validBit(row.getMemberEnabled())
            || !validBit(row.getMemberDeleted()) || !validBit(row.getUserEnabled()) || !validBit(row.getUserDeleted())) {
            throw new TenantLifecycleFenceException("跨企业目标成员或用户身份事实不一致");
        }
    }

    private static boolean isActive(CrossTenantTargetUserRow row) {
        return Integer.valueOf(1).equals(row.getMemberEnabled()) && Integer.valueOf(0).equals(row.getMemberDeleted())
            && Integer.valueOf(1).equals(row.getUserEnabled()) && Integer.valueOf(0).equals(row.getUserDeleted());
    }

    private static boolean validBit(Integer value) {
        return Integer.valueOf(0).equals(value) || Integer.valueOf(1).equals(value);
    }

    record TargetUser(long userId, boolean userPresent, boolean memberPresent, Integer memberEnabled,
        Integer memberDeleted, Integer userEnabled, Integer userDeleted) {
        boolean isActive() {
            return userPresent && memberPresent && Integer.valueOf(1).equals(memberEnabled)
                && Integer.valueOf(0).equals(memberDeleted)
                && Integer.valueOf(1).equals(userEnabled) && Integer.valueOf(0).equals(userDeleted);
        }
    }

    /** 仅为本次授权目标固定身份表绑定当前事务；不授予企业业务表或动作权限。 */
    public static final class ReadScope implements AutoCloseable {
        private final DataSource source;
        private final ConnectionHolder holder;
        private final Connection connection;
        private final Thread owner = Thread.currentThread();
        private final String targetTenantCode;
        private volatile boolean active = true;
        private Long tenantId;
        private String userTable;
        private CrossTenantAuthorizationService.VersionedTargetMember versionedSource;
        private final TransactionSynchronization marker = new TransactionSynchronization() {
            @Override public void suspend() { active = false; }
            @Override public void afterCompletion(int status) { active = false; }
        };

        private ReadScope(DataSource source, ConnectionHolder holder, Connection connection, String targetTenantCode) {
            this.source = source;
            this.holder = holder;
            this.connection = connection;
            this.targetTenantCode = targetTenantCode;
        }

        public Long getTenantId() { requireBound(); return tenantId; }
        public String getUserTable() { requireBound(); return userTable; }
        public Long getAuthorizationId() {
            requireBound();
            if (versionedSource == null) throw new TenantLifecycleFenceException("跨企业分配关系范围缺失");
            return versionedSource.authorizationId();
        }
        public static ReadScope requireForSql(ReadScope scope) {
            if (scope == null) throw new TenantLifecycleFenceException("跨企业目标用户读取范围缺失");
            scope.requireBound();
            return scope;
        }

        private void bindTarget(Long checkedTenantId, String checkedUserTable) {
            requireContext();
            if (tenantId != null || checkedTenantId == null || checkedTenantId <= 0 || checkedUserTable == null) {
                active = false;
                throw new TenantLifecycleFenceException("跨企业目标稳定身份不能缺失或重复绑定");
            }
            tenantId = checkedTenantId;
            userTable = checkedUserTable;
        }

        private void bindTarget(Long checkedTenantId, String checkedUserTable,
                CrossTenantAuthorizationService.VersionedTargetMember proof) {
            if (proof == null) throw new TenantLifecycleFenceException("跨企业分配来源缺失");
            proof.requireCurrent();
            bindTarget(checkedTenantId, checkedUserTable);
            versionedSource = proof;
            requireBound();
        }

        private void requireBound() {
            requireContext();
            if (tenantId == null || userTable == null) {
                active = false;
                throw new TenantLifecycleFenceException("跨企业目标用户读取范围尚未绑定稳定企业ID");
            }
            if (versionedSource != null) versionedSource.requireCurrent();
        }

        private void requireContext() {
            if (Thread.currentThread() != owner) {
                throw new TenantLifecycleFenceException("跨企业目标用户读取范围不属于当前线程");
            }
            try {
                ConnectionHolder current = requireTransaction(source);
                if (!active || current != holder || current.getConnection() != connection
                    || TransactionSynchronizationManager.getSynchronizations().stream().noneMatch(item -> item == marker)) {
                    throw new TenantLifecycleFenceException("跨企业目标用户读取范围已失效或原事务已改变");
                }
            } catch (RuntimeException failure) {
                active = false;
                throw failure;
            }
        }

        @Override public void close() { active = false; }
    }
}
