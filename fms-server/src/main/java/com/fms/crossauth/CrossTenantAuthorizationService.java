package com.fms.crossauth;

import com.fms.audit.AuditService;
import com.fms.audit.TenantBusinessAuditPort.AuditEventIdentity;
import com.fms.auth.AuthUserRepository;
import com.fms.common.exception.BusinessException;
import com.fms.notice.NoticeService;
import com.fms.tenant.TenantTableRouteService.NoticePublishSource;
import com.fms.notice.NoticeType;
import com.fms.security.JwtUserPrincipal;
import com.fms.security.PermissionService;
import com.fms.tenant.PlatformCreationArchivePrefetcher;
import com.fms.tenant.PlatformCreationArchivePrefetcher.ArchiveSnapshotChanged;
import com.fms.tenant.PlatformCreationArchivePrefetcher.TenantBusinessArchive;
import com.fms.tenant.TenantCodeValidator;
import com.fms.tenant.TenantRepository;
import com.fms.tenant.TenantService;
import com.fms.tenant.TenantDirectoryInfo;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.http.HttpStatus;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

@Service
public class CrossTenantAuthorizationService {
    private static final ObjectMapper AUDIT_JSON = new ObjectMapper();
    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Shanghai");
    private static final String RELATION_REVISION_SOURCE = "cross.authorization.revision.v1";
    private static final String EDIT_RECEIPT_SOURCE = "cross.authorization.edit-receipt.v1";
    private static final String ASSIGNMENT_BY_RELATION_REVISION_SOURCE = "cross.authorization.assignment-by-revision.v1";
    private final CrossTenantAuthorizationRepository repository;
    private final TenantRepository tenantRepository;
    private final CrossTenantTargetUserReader targetUsers;
    private final PermissionService permissionService;
    private final AuditService auditService;
    private final NoticeService noticeService;
    private final TenantService tenantService;
    private final CrossTenantLifecycleLockCoordinator lifecycleLocks;
    private CrossTenantVersionedRepository versionedRepository;
    private com.fms.tenant.TenantDirectoryMapper versionedDirectories;
    private com.fms.auth.CurrentTenantEffectivePermissionsReader versionedPermissions;
    private com.fms.auth.PrimaryTransactionContexts versionedTransactions;
    private org.mybatis.spring.SqlSessionTemplate versionedSessions;
    private org.springframework.transaction.support.TransactionTemplate versionedTransaction;
    private com.fms.auth.CurrentActionAvailabilityReader versionedAvailability;
    private com.fms.tenant.TenantLifecycleFenceRepository versionedLifecycle;
    private org.springframework.beans.factory.ObjectProvider<com.fms.auth.AuthService> switchIdentityServices;
    private com.fms.security.JwtTokenService switchTokens;
    private PlatformCreationArchivePrefetcher archivePrefetcher;

    @Autowired
    void setArchivePrefetcher(PlatformCreationArchivePrefetcher archivePrefetcher) {
        this.archivePrefetcher = archivePrefetcher;
    }

    @Autowired
    void setSwitchTokens(com.fms.security.JwtTokenService tokens) {
        this.switchTokens = tokens;
    }

    @Autowired
    void setSwitchIdentityServices(org.springframework.beans.factory.ObjectProvider<com.fms.auth.AuthService> services) {
        this.switchIdentityServices = services;
    }

    @Autowired
    void setVersionedDependencies(CrossTenantVersionedRepository repository,
            com.fms.tenant.TenantDirectoryMapper directories,
            com.fms.auth.CurrentTenantEffectivePermissionsReader permissions,
            com.fms.auth.PrimaryTransactionContexts transactions,
            org.mybatis.spring.SqlSessionTemplate sessions,
            org.springframework.transaction.PlatformTransactionManager manager,
            com.fms.auth.CurrentActionAvailabilityReader availability,
            com.fms.tenant.TenantLifecycleFenceRepository lifecycle) {
        this.versionedRepository = repository; this.versionedDirectories = directories;
        this.versionedPermissions = permissions; this.versionedTransactions = transactions;
        this.versionedSessions = sessions; this.versionedAvailability = availability; this.versionedLifecycle = lifecycle;
        this.versionedTransaction = new org.springframework.transaction.support.TransactionTemplate(manager);
        this.versionedTransaction.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
    }
    public CrossTenantAuthorizationService(
        CrossTenantAuthorizationRepository repository,
        TenantRepository tenantRepository,
        CrossTenantTargetUserReader targetUsers,
        PermissionService permissionService,
        AuditService auditService
    ) {
        this(repository, tenantRepository, targetUsers, permissionService, auditService, null, null, null);
    }

    /** 兼容旧内存测试构造器；不保留旧仓储读取能力。 */
    CrossTenantAuthorizationService(
        CrossTenantAuthorizationRepository repository,
        TenantRepository tenantRepository,
        AuthUserRepository ignoredLegacyUsers,
        PermissionService permissionService,
        AuditService auditService
    ) {
        this(repository, tenantRepository, (CrossTenantTargetUserReader) null, permissionService, auditService, null, null, null);
    }

    public CrossTenantAuthorizationService(
        CrossTenantAuthorizationRepository repository,
        TenantRepository tenantRepository,
        CrossTenantTargetUserReader targetUsers,
        PermissionService permissionService,
        AuditService auditService,
        NoticeService noticeService
    ) {
        this(repository, tenantRepository, targetUsers, permissionService, auditService, noticeService, null, null);
    }

    @Autowired
    public CrossTenantAuthorizationService(
        CrossTenantAuthorizationRepository repository,
        TenantRepository tenantRepository,
        CrossTenantTargetUserReader targetUsers,
        PermissionService permissionService,
        AuditService auditService,
        @Lazy NoticeService noticeService,
        @Lazy TenantService tenantService,
        CrossTenantLifecycleLockCoordinator lifecycleLocks
    ) {
        this.repository = repository;
        this.tenantRepository = tenantRepository;
        this.targetUsers = targetUsers;
        this.permissionService = permissionService;
        this.auditService = auditService;
        this.noticeService = noticeService;
        this.tenantService = tenantService;
        this.lifecycleLocks = lifecycleLocks;
    }

    /** 兼容不依赖 Spring 的既有内存单元测试构造器。 */
    public CrossTenantAuthorizationService(
        CrossTenantAuthorizationRepository repository,
        TenantRepository tenantRepository,
        CrossTenantTargetUserReader targetUsers,
        PermissionService permissionService,
        AuditService auditService,
        NoticeService noticeService,
        TenantService tenantService
    ) {
        this(repository, tenantRepository, targetUsers, permissionService, auditService,
            noticeService, tenantService, null);
    }

    public record VersionedActionAvailability(String actionCode, String reasonCode) { }
    public record VersionedCreateResult(String authorizationId, String revision, String permissionSemanticsVersion,
        List<String> currentAvailableActions, List<VersionedActionAvailability> unavailableActions) { }

    public record VersionedRelationView(String authorizationId, String sourceTenantId, String targetTenantId,
        String sourceName, String targetName, String sourceCode, String targetCode, List<String> permissions,
        String permissionSemanticsVersion, String validFrom, String validUntil, String description,
        String status, String revision, String createdAt, String updatedAt) { }
    public record VersionedRelationPage(List<VersionedRelationView> records, String total, int page, int pageSize) { }

    public record VersionedRelationHistory(String status, String occurredAt, String actorDisplay, String reason) { }

    public record VersionedRelationDetail(@com.fasterxml.jackson.annotation.JsonUnwrapped VersionedRelationView relation,
        List<VersionedRelationHistory> history, List<VersionedPackageMetadata> packageMetadata) { }

    public VersionedRelationDetail detailVersioned(String authorizationId) {
        long id = positiveIdentifier(authorizationId);
        return versionedTransactions.execute(versionedTransaction, status -> {
            try (var binding = versionedTransactions.requireCurrent()) {
                var principal = permissionService.currentPrincipal();
                if (principal == null || principal.isCrossTenant() || principal.homeTenantCode() == null
                    || !principal.homeTenantCode().equals(principal.tenantCode())) throw versionedForbidden();
                var hint = versionedRepository.findRelationHint(id).orElseThrow(CrossTenantAuthorizationService::versionedNotFound);
                String homeCode = principal.homeTenantCode();
                boolean issued = homeCode.equals(hint.sourceCode());
                if (!issued && !homeCode.equals(hint.targetCode())) throw versionedNotFound();
                long homeId = issued ? hint.sourceId() : hint.targetId();
                long peerId = issued ? hint.targetId() : hint.sourceId();
                String peerCode = issued ? hint.targetCode() : hint.sourceCode();
                var peer = versionedDirectories.findDirectoryById(peerId);
                if (peer == null) {
                    if (!versionedDirectories.isRetiredDirectoryIdentity(peerId, peerCode)) throw versionedNotFound();
                    var home = versionedLifecycle.lockForShare(homeCode);
                    if (home == null || home.tenantId() != homeId || !homeCode.equals(home.tenantCode())
                        || home.status() != com.fms.tenant.TenantStatus.enabled) throw versionedNotFound();
                } else {
                    if (!peerCode.equals(peer.getTenantCode())) throw versionedNotFound();
                    lifecycleLocks.lockPairForRead(hint.sourceCode(), hint.targetCode());
                }
                var relation = versionedRepository.readRelationForSwitch(id).orElseThrow(CrossTenantAuthorizationService::versionedNotFound);
                requireSamePair(hint, relation);
                var source = relationDirectory(relation, true, !issued && peer == null);
                var target = relationDirectory(relation, false, issued && peer == null);
                String sourceName = source == null ? relation.sourceCode() : source.getTenantName();
                String targetName = target == null ? relation.targetCode() : target.getTenantName();
                var identity = new ManagementHomeLifecycleProof(binding, versionedSessions, principal,
                    homeId, homeCode);
                requireManagementIdentity(binding, identity);
                var roles = versionedPermissions.readCurrentPrintHomePermissions(versionedSessions);
                if (!Long.valueOf(principal.userId()).equals(roles.userId()) || !homeCode.equals(roles.homeTenantCode())) {
                    throw versionedForbidden();
                }
                LocalDate today = LocalDate.now(java.time.ZoneId.of("Asia/Shanghai"));
                String action = relationReadPermission(roles, issued);
                if (action == null) {
                    if (issued || !"ACTIVE".equals(relation.status()) || today.isBefore(relation.from())
                        || today.isAfter(relation.until())) throw versionedNotFound();
                    var assignment = versionedRepository.readAssignmentForSwitch(id, principal.userId())
                        .filter(row -> "ACTIVE".equals(row.state())).orElseThrow(CrossTenantAuthorizationService::versionedNotFound);
                    var homeProof = new SwitchHomeLifecycleProof(binding, versionedSessions, principal,
                        relation.targetId(), relation.targetCode(), relation.sourceId(), relation.sourceCode());
                    var readScope = new SwitchSource(homeProof, binding, versionedSessions, principal,
                        versionedRepository, relation, assignment);
                    var available = currentSwitchActions(readScope, relation.version(), assignment.version(), binding);
                    if (available.isEmpty()) throw versionedNotFound();
                    var packages = relation.packages().stream().filter(assignment.packages()::contains)
                        .filter(item -> CrossTenantPackageCatalog.packageActions(relation.version(), item).stream()
                            .anyMatch(itemAction -> available.contains(itemAction.code())))
                        .collect(java.util.stream.Collectors.toUnmodifiableSet());
                    requireManagementIdentity(binding, identity);
                    readScope.requireCurrent(binding, versionedSessions);
                    return new VersionedRelationDetail(relationView(relation, sourceName, targetName,
                        packages, false, today), List.of(), List.of());
                }
                var management = new ManagementSource(binding, versionedSessions, versionedPermissions, roles, principal,
                    relation.sourceId(), relation.sourceCode(), homeCode, action, relation.version(), relation.packages());
                var metadata = new java.util.ArrayList<VersionedPackageMetadata>();
                for (var item : relation.packages().stream().sorted().toList()) {
                    var actions = CrossTenantPackageCatalog.packageActions(relation.version(), item).stream()
                        .map(com.fms.auth.CrossTenantActionCode::code).toList();
                    if (peer == null) {
                        metadata.add(new VersionedPackageMetadata(item.name(), relation.version(), actions, List.of(),
                            actions.stream().map(code -> new VersionedActionAvailability(code, "ACTION_CLOSED")).toList()));
                        continue;
                    }
                    var availability = currentPackageAvailability(management, Set.of(item), relation.version(), binding);
                    metadata.add(new VersionedPackageMetadata(item.name(), relation.version(),
                        actions, availability.available(), availability.unavailable()));
                }
                var history = auditService.readCrossAuthorizationHistory(new RelationHistoryProof(identity, management, id));
                management.requireCurrent(binding, versionedSessions);
                requireManagementIdentity(binding, identity);
                return new VersionedRelationDetail(relationView(relation, sourceName, targetName,
                    relation.packages(), true, today), history, List.copyOf(metadata));
            }
        });
    }

    /** 封闭给15读取当前本企、当前关系的状态历史。 */
    @com.fasterxml.jackson.annotation.JsonIgnoreType
    public static final class RelationHistoryProof {
        private final ManagementSource management;
        private final long relationId;
        private final String ownerCode;

        private RelationHistoryProof(ManagementHomeLifecycleProof identity, ManagementSource management, long relationId) {
            this(management, relationId, identity.homeCode);
        }

        private RelationHistoryProof(ManagementSource management, long relationId, String ownerCode) {
            this.management = management;
            this.relationId = relationId;
            this.ownerCode = ownerCode;
        }

        public long relationId(org.mybatis.spring.SqlSessionTemplate expected) {
            management.requireCurrent(management.transaction, expected);
            return relationId;
        }

        public String ownerCode(org.mybatis.spring.SqlSessionTemplate expected) {
            relationId(expected);
            return ownerCode;
        }
    }

    /** 本企当前管理范围内的关系分页；总数与本页来自同一SQL。 */
    public VersionedRelationPage versionedRelations(boolean issued, int page, int pageSize) {
        return versionedRelations(issued, null, null, null, null, null, page, pageSize);
    }

    public VersionedRelationPage versionedRelations(boolean issued, String counterpartyKeyword, String permission,
            String persistedStatus, String validFrom, String validUntil, int page, int pageSize) {
        if (page < 1 || pageSize < 1 || pageSize > 100) throw new BusinessException(90130001, "分页参数无效", HttpStatus.BAD_REQUEST);
        LocalDate from = filterDate(validFrom), until = filterDate(validUntil);
        if (from != null && until != null && until.isBefore(from)
            || permission != null && !Set.of("QUERY", "VOUCHER_REVIEW", "AUDIT").contains(permission)
            || persistedStatus != null && !Set.of("ACTIVE", "EXPIRED", "REVOKED").contains(persistedStatus)) {
            throw new BusinessException(90130001, "跨企业关系列表筛选无效", HttpStatus.BAD_REQUEST);
        }
        LocalDate today = LocalDate.now(java.time.ZoneId.of("Asia/Shanghai"));
        String keyword = counterpartyKeyword == null || counterpartyKeyword.isBlank() ? null : counterpartyKeyword;
        if (versionedTransactions == null || versionedTransaction == null || versionedLifecycle == null
            || versionedPermissions == null || versionedDirectories == null || versionedRepository == null) {
            throw new IllegalStateException("跨企业关系读取未装配");
        }
        return versionedTransactions.execute(versionedTransaction, status -> {
            try (var binding = versionedTransactions.requireCurrent()) {
                var principal = permissionService.currentPrincipal();
                if (principal == null || principal.isCrossTenant() || principal.homeTenantCode() == null
                    || !principal.homeTenantCode().equals(principal.tenantCode())) throw versionedForbidden();
                String homeCode = principal.homeTenantCode();
                var lifecycle = versionedLifecycle.lockForShare(homeCode);
                var directory = versionedDirectories.findDirectory(homeCode);
                if (lifecycle == null || lifecycle.tenantId() <= 0 || directory == null || directory.getId() == null
                    || lifecycle.tenantId() != directory.getId() || lifecycle.status() != com.fms.tenant.TenantStatus.enabled
                    || !homeCode.equals(lifecycle.tenantCode()) || !homeCode.equals(directory.getTenantCode())
                    || !"enabled".equals(directory.getStatus())) throw new TenantLifecycleFenceException("跨企业列表归属不可核");
                var identity = new ManagementHomeLifecycleProof(binding, versionedSessions, principal, directory.getId(), homeCode);
                requireManagementIdentity(binding, identity);
                var roles = versionedPermissions.readCurrentPrintHomePermissions(versionedSessions);
                if (!Long.valueOf(principal.userId()).equals(roles.userId()) || !homeCode.equals(roles.homeTenantCode())
                    || relationReadPermission(roles, issued) == null) {
                    throw versionedForbidden();
                }
                var rows = versionedRepository.findPage(directory.getId(), issued, page, pageSize, keyword,
                    permission, persistedStatus, from, until, today);
                var result = new java.util.ArrayList<VersionedRelationView>();
                for (var row : rows.rows()) {
                    if ((issued ? row.sourceId() : row.targetId()) != directory.getId()
                        || !homeCode.equals(issued ? row.sourceCode() : row.targetCode())) {
                        throw new TenantLifecycleFenceException("跨企业列表关系身份不可核");
                    }
                    var peer = relationDirectory(row, !issued, true);
                    String peerName = peer == null ? (issued ? row.targetCode() : row.sourceCode()) : peer.getTenantName();
                    result.add(relationView(row, issued ? directory.getTenantName() : peerName,
                        issued ? peerName : directory.getTenantName(), row.packages(), true, today));
                }
                if (!roles.equals(versionedPermissions.readCurrentPrintHomePermissions(versionedSessions))) {
                    throw new TenantLifecycleFenceException("跨企业列表权限已变化");
                }
                requireManagementIdentity(binding, identity);
                binding.assertBound(versionedSessions.getConnection());
                return new VersionedRelationPage(List.copyOf(result), Long.toString(rows.total()), page, pageSize);
            }
        });
    }

    private com.fms.tenant.TenantDirectoryRow relationDirectory(CrossTenantVersionedRepository.Relation relation,
            boolean source, boolean allowRetired) {
        long id = source ? relation.sourceId() : relation.targetId();
        String code = source ? relation.sourceCode() : relation.targetCode();
        var directory = versionedDirectories.findDirectoryById(id);
        if (directory != null && code.equals(directory.getTenantCode())) return directory;
        if (directory == null && allowRetired && !"ACTIVE".equals(relation.status())
            && versionedDirectories.isRetiredDirectoryIdentity(id, code)) return null;
        throw new TenantLifecycleFenceException("跨企业关系目录身份不可核");
    }

    private static LocalDate filterDate(String input) {
        if (input == null) return null;
        try {
            var parsed = LocalDate.parse(input);
            if (parsed.toString().equals(input)) return parsed;
        } catch (java.time.DateTimeException invalid) { /* apply the input error below */ }
        throw new BusinessException(90130001, "跨企业关系日期筛选无效", HttpStatus.BAD_REQUEST);
    }

    private static VersionedRelationView relationView(CrossTenantVersionedRepository.Relation row, String sourceName,
            String targetName, Set<CrossTenantPackageCatalog.PermissionPackage> packages, boolean full, LocalDate today) {
        String status = "ACTIVE".equals(row.status()) && row.until().isBefore(today) ? "EXPIRED" : row.status();
        var beijing = java.time.ZoneId.of("Asia/Shanghai");
        var originalZone = row.legacyTimeZone();
        if (originalZone == null && row.requestCommand() == null) {
            throw new TenantLifecycleFenceException("跨企业关系业务时刻来源不可核");
        }
        return new VersionedRelationView(Long.toString(row.id()), Long.toString(row.sourceId()), Long.toString(row.targetId()),
            sourceName, targetName, row.sourceCode(), row.targetCode(), packages.stream().map(Enum::name).sorted().toList(),
            row.version(), row.from().toString(), row.until().toString(), full ? row.description() : null,
            status, Long.toString(row.revision()), relationBusinessTime(row.createdAt(), originalZone == null ? beijing : originalZone),
            relationBusinessTime(row.updatedAt(), originalZone != null && row.revision() == 1 ? originalZone : beijing));
    }

    private static String relationBusinessTime(String value, java.time.ZoneId zone) {
        if (value == null) throw new TenantLifecycleFenceException("跨企业关系业务时刻来源不可核");
        try {
            var local = java.time.LocalDateTime.parse(value);
            var offsets = zone.getRules().getValidOffsets(local);
            if (offsets.size() != 1) throw new java.time.DateTimeException("业务时刻偏移量不唯一");
            return local.atOffset(offsets.get(0)).toString();
        } catch (java.time.DateTimeException invalid) {
            throw new TenantLifecycleFenceException("跨企业关系业务时刻无效");
        }
    }
    public record VersionedPackageMetadata(String permission, String permissionSemanticsVersion,
        List<String> packageActions, List<String> currentAvailableActions,
        List<VersionedActionAvailability> unavailableActions) { }

    /** 新建授权表单所见的固定包与当前入口；不借tenant:view。 */
    public List<VersionedPackageMetadata> versionedPackageMetadata() {
        if (versionedTransactions == null || versionedTransaction == null || versionedSessions == null
            || versionedPermissions == null || versionedDirectories == null || versionedAvailability == null
            || versionedLifecycle == null) throw new IllegalStateException("跨企业包目录来源未装配");
        return versionedTransactions.execute(versionedTransaction, status -> {
            try (var binding = versionedTransactions.requireCurrent()) {
                var principal = permissionService.currentPrincipal();
                if (principal == null || principal.isCrossTenant() || principal.homeTenantCode() == null
                    || !principal.homeTenantCode().equals(principal.tenantCode())) throw versionedForbidden();
                String code = principal.homeTenantCode();
                var lifecycle = versionedLifecycle.lockForShare(code);
                var directory = versionedDirectories.findDirectory(code);
                if (lifecycle == null || lifecycle.tenantId() <= 0 || directory == null || directory.getId() == null
                    || lifecycle.tenantId() != directory.getId() || lifecycle.status() != com.fms.tenant.TenantStatus.enabled
                    || !code.equals(lifecycle.tenantCode()) || !code.equals(directory.getTenantCode())
                    || !"enabled".equals(directory.getStatus())) throw new TenantLifecycleFenceException("跨企业包目录来源不可核");
                var identity = new ManagementHomeLifecycleProof(binding, versionedSessions, principal, directory.getId(), code);
                requireManagementIdentity(binding, identity);
                var roles = versionedPermissions.readCurrentPrintHomePermissions(versionedSessions);
                if (!Long.valueOf(principal.userId()).equals(roles.userId()) || !code.equals(roles.homeTenantCode())
                    || !hasAllManagementScope(roles, "cross:manage")) throw versionedForbidden();
                String version = CrossTenantPackageCatalog.INITIAL_SEMANTICS_VERSION;
                var packages = Set.copyOf(java.util.EnumSet.allOf(CrossTenantPackageCatalog.PermissionPackage.class));
                var proof = new ManagementSource(binding, versionedSessions, versionedPermissions, roles, principal,
                    directory.getId(), code, code, "cross:manage", version, packages);
                var result = new java.util.ArrayList<VersionedPackageMetadata>();
                for (var item : CrossTenantPackageCatalog.PermissionPackage.values()) {
                    var current = currentPackageAvailability(proof, Set.of(item), version, binding);
                    var actions = CrossTenantPackageCatalog.packageActions(version, item).stream()
                        .map(com.fms.auth.CrossTenantActionCode::code).toList();
                    result.add(new VersionedPackageMetadata(item.name(), version, actions, current.available(), current.unavailable()));
                }
                proof.requireCurrent(binding, versionedSessions);
                requireManagementIdentity(binding, identity);
                return List.copyOf(result);
            }
        });
    }

    /** 编辑或分配使用锁内真实关系所属版本的完整包目录及当前开放事实。 */
    public List<VersionedPackageMetadata> versionedPackageMetadata(String authorizationId) {
        if (authorizationId == null) return versionedPackageMetadata();
        long id = positiveIdentifier(authorizationId);
        if (versionedRepository == null || versionedTransactions == null || versionedTransaction == null
            || versionedSessions == null || versionedPermissions == null || versionedAvailability == null
            || versionedDirectories == null || lifecycleLocks == null) throw new IllegalStateException("跨企业关系包目录来源未装配");
        return versionedTransactions.execute(versionedTransaction, status -> {
            try (var binding = versionedTransactions.requireCurrent()) {
                var principal = permissionService.currentPrincipal();
                if (principal == null || principal.isCrossTenant() || principal.homeTenantCode() == null
                    || !principal.homeTenantCode().equals(principal.tenantCode())) throw versionedForbidden();
                var hint = versionedRepository.findRelationHint(id)
                    .orElseThrow(() -> new BusinessException(90130003, "授权不存在", HttpStatus.NOT_FOUND));
                boolean sourceSide = principal.homeTenantCode().equals(hint.sourceCode());
                boolean targetSide = principal.homeTenantCode().equals(hint.targetCode());
                if (!sourceSide && !targetSide) throw versionedForbidden();
                lifecycleLocks.lockPairForRead(hint.sourceCode(), hint.targetCode());
                var home = versionedDirectories.findDirectory(principal.homeTenantCode());
                long expectedHomeId = sourceSide ? hint.sourceId() : hint.targetId();
                if (home == null || home.getId() == null || home.getId() != expectedHomeId
                    || !principal.homeTenantCode().equals(home.getTenantCode()) || !"enabled".equals(home.getStatus())) {
                    throw new TenantLifecycleFenceException("跨企业管理本人企业身份不可核");
                }
                var identity = new ManagementHomeLifecycleProof(binding, versionedSessions, principal,
                    home.getId(), home.getTenantCode());
                requireManagementIdentity(binding, identity);
                var relation = versionedRepository.readRelationForSwitch(id)
                    .orElseThrow(() -> new BusinessException(90130003, "授权不存在", HttpStatus.NOT_FOUND));
                if (relation.sourceId() != hint.sourceId() || relation.targetId() != hint.targetId()
                    || !relation.sourceCode().equals(hint.sourceCode()) || !relation.targetCode().equals(hint.targetCode())) {
                    throw new TenantLifecycleFenceException("跨企业包目录关系身份已变化");
                }
                if (targetSide) {
                    LocalDate today = LocalDate.now(java.time.ZoneId.of("Asia/Shanghai"));
                    if (!"ACTIVE".equals(relation.status()) || today.isBefore(relation.from()) || today.isAfter(relation.until())) {
                        throw new BusinessException(90130004, "授权当前不可分配", HttpStatus.CONFLICT);
                    }
                }
                var roles = versionedPermissions.readCurrentPrintHomePermissions(versionedSessions);
                String action = sourceSide ? "cross:manage" : "cross:assign";
                if (!Long.valueOf(principal.userId()).equals(roles.userId())
                    || !principal.homeTenantCode().equals(roles.homeTenantCode()) || !hasAllManagementScope(roles, action)) {
                    throw versionedForbidden();
                }
                var packages = Set.copyOf(java.util.EnumSet.allOf(CrossTenantPackageCatalog.PermissionPackage.class));
                var proof = new ManagementSource(binding, versionedSessions, versionedPermissions, roles, principal,
                    relation.sourceId(), relation.sourceCode(), principal.homeTenantCode(), action, relation.version(), packages);
                var result = new java.util.ArrayList<VersionedPackageMetadata>();
                for (var item : CrossTenantPackageCatalog.PermissionPackage.values()) {
                    var current = currentPackageAvailability(proof, Set.of(item), relation.version(), binding);
                    var actions = CrossTenantPackageCatalog.packageActions(relation.version(), item).stream()
                        .map(com.fms.auth.CrossTenantActionCode::code).toList();
                    result.add(new VersionedPackageMetadata(item.name(), relation.version(), actions,
                        current.available(), current.unavailable()));
                }
                proof.requireCurrent(binding, versionedSessions);
                requireManagementIdentity(binding, identity);
                return List.copyOf(result);
            }
        });
    }
    /** 13新建入口自无事务边界建立原RC主事务，保留完整请求键和真实关系审计。 */
    public VersionedCreateResult createVersioned(String rawBody) {
        CrossTenantVersionedCreate command = CrossTenantVersionedCreate.parse(rawBody);
        if (versionedRepository == null || versionedDirectories == null || versionedPermissions == null
            || versionedTransactions == null || versionedSessions == null || versionedTransaction == null
            || versionedAvailability == null || lifecycleLocks == null) {
            throw new IllegalStateException("跨企业版本化写入依赖未装配");
        }
        var completion = new AtomicInteger(TransactionSynchronization.STATUS_UNKNOWN);
        var writeStarted = new AtomicBoolean();
        try {
            return executeVersionedCreate(command, completion, writeStarted);
        } catch (RuntimeException failure) {
            if (writeStarted.get() && completion.get() == TransactionSynchronization.STATUS_UNKNOWN) {
                var unknown = new BusinessException(90130007, "原授权结果待核实", HttpStatus.SERVICE_UNAVAILABLE);
                unknown.initCause(failure);
                throw unknown;
            }
            throw failure;
        }
    }

    private VersionedCreateResult executeVersionedCreate(CrossTenantVersionedCreate command, AtomicInteger completion,
        AtomicBoolean writeStarted) {
        return versionedTransactions.execute(versionedTransaction, status -> {
            var completed = new AtomicBoolean();
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void beforeCommit(boolean readOnly) {
                    if (readOnly || !completed.get()) throw new IllegalStateException("跨企业关系写入尚未闭合");
                }
                @Override public void afterCompletion(int status) { completion.set(status); }
            });
            try (var binding = versionedTransactions.requireCurrent()) {
                var principal = permissionService.currentPrincipal();
                if (principal == null || principal.isCrossTenant() || principal.homeTenantCode() == null
                    || !principal.homeTenantCode().equals(principal.tenantCode())) throw versionedForbidden();
                var sourceHint = versionedDirectories.findDirectory(principal.homeTenantCode());
                var targetHint = versionedDirectories.findDirectoryById(command.targetTenantId);
                if (sourceHint == null || targetHint == null || sourceHint.getId() == null || targetHint.getId() == null
                    || sourceHint.getId() <= 0 || targetHint.getId() <= 0 || sourceHint.getId().equals(targetHint.getId())) {
                    throw new BusinessException(90130003, "目标企业不存在或不可用", HttpStatus.NOT_FOUND);
                }
                String sourceCode = sourceHint.getTenantCode(), targetCode = targetHint.getTenantCode();
                lifecycleLocks.lockPairForWrite(sourceCode, targetCode);
                versionedRepository.requireSession();
                var source = versionedDirectories.findDirectory(sourceCode);
                var target = versionedDirectories.findDirectory(targetCode);
                if (source == null || target == null || !sourceHint.getId().equals(source.getId())
                    || !targetHint.getId().equals(target.getId()) || !Long.valueOf(command.targetTenantId).equals(target.getId())
                    || !"enabled".equals(source.getStatus()) || !"enabled".equals(target.getStatus())) {
                    throw new TenantLifecycleFenceException("跨企业创建锁后目录身份不一致");
                }
                var identity = new ManagementHomeLifecycleProof(binding, versionedSessions, principal,
                    source.getId(), sourceCode);
                requireManagementIdentity(binding, identity);
                var roles = versionedPermissions.readCurrentPrintHomePermissions(versionedSessions);
                if (!Long.valueOf(principal.userId()).equals(roles.userId()) || !sourceCode.equals(roles.homeTenantCode())
                    || !hasAllManagementScope(roles, "cross:manage")) throw versionedForbidden();
                var proof = new ManagementSource(binding, versionedSessions, versionedPermissions, roles, principal,
                    source.getId(), sourceCode, sourceCode, "cross:manage", command.version, command.packages);
                var availability = currentPackageAvailability(proof, command.packages, command.version, binding);
                byte[] canonical = command.canonical(source.getId());
                byte[] digest = sha256(canonical);
                var existing = versionedRepository.findByRequestKey(source.getId(),
                    command.requestKey.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                if (existing.isPresent()) {
                    var row = existing.orElseThrow();
                    if (row.requestCommand() == null || row.requestDigest() == null
                        || !java.security.MessageDigest.isEqual(row.requestDigest(), digest)
                        || !java.util.Arrays.equals(row.requestCommand(), canonical)) {
                        throw new BusinessException(90130004, "请求键已用于不同授权内容", HttpStatus.CONFLICT);
                    }
                    proof.requireCurrent(binding, versionedSessions);
                    requireManagementIdentity(binding, identity);
                    completed.set(true);
                    return versionedCreateResult(row.id(), command.version, availability);
                }
                requireOpenPackages(command.packages, command.version, availability);
                LocalDate today = LocalDate.now(java.time.ZoneId.of("Asia/Shanghai"));
                if (command.from.isBefore(today)) throw new BusinessException(90130001, "授权开始日期不能早于今天", HttpStatus.BAD_REQUEST);
                for (var interval : versionedRepository.lockIntervals(source.getId(), target.getId())) {
                    if ("ACTIVE".equals(interval.status()) && !command.until.isBefore(interval.from())
                        && !command.from.isAfter(interval.until())) {
                        throw new BusinessException(90130004, "授权有效期与现有关系重叠", HttpStatus.CONFLICT);
                    }
                }
                String now = java.time.LocalDateTime.now(java.time.ZoneId.of("Asia/Shanghai")).toString();
                writeStarted.set(true);
                var saved = versionedRepository.insertRelation(source.getId(), sourceCode, target.getId(), targetCode,
                    command.packages, command.version, command.from, command.until, command.description,
                    command.requestKey, canonical, digest, now);
                proof.requireCurrent(binding, versionedSessions);
                var current = currentPackageAvailability(proof, command.packages, command.version, binding);
                if (!availability.equals(current)) throw new TenantLifecycleFenceException("跨企业创建期间目标可用性已变化");
                requireManagementIdentity(binding, identity);
                var intent = versionedRelationAuditIntent(AuditAction.CREATE, sourceCode, null, saved,
                    versionedRelationSnapshot(saved), null);
                auditService.recordCrossAuthorizationSuccess(intent);
                completed.set(true);
                return versionedCreateResult(saved.id(), saved.version(), current);
            }
        });
    }

    private record PackageAvailability(List<String> available, List<VersionedActionAvailability> unavailable) { }
    private record AssignmentAvailability(PackageAvailability relationship, PackageAvailability member) { }

    private static void requireOpenPackages(Set<CrossTenantPackageCatalog.PermissionPackage> packages, String version,
            PackageAvailability availability) {
        for (var item : packages) {
            var actions = CrossTenantPackageCatalog.packageActions(version, item).stream()
                .map(com.fms.auth.CrossTenantActionCode::code).collect(java.util.stream.Collectors.toSet());
            if (availability.available().stream().anyMatch(actions::contains)) continue;
            boolean unknown = availability.unavailable().stream().filter(value -> actions.contains(value.actionCode()))
                .anyMatch(value -> !Set.of("MODULE_DISABLED", "ACTION_CLOSED").contains(value.reasonCode()));
            throw new BusinessException(unknown ? 90130006 : 90130005,
                unknown ? "权限包的当前开放事实不可核" : "权限包当前没有开放的目标动作",
                unknown ? HttpStatus.SERVICE_UNAVAILABLE : HttpStatus.CONFLICT);
        }
    }

    private static void requireOpenAssignmentPackages(Set<CrossTenantPackageCatalog.PermissionPackage> packages,
            String relationshipVersion, String memberVersion, AssignmentAvailability availability) {
        for (var item : packages) {
            var common = new java.util.HashSet<>(CrossTenantPackageCatalog.packageActions(relationshipVersion, item));
            common.retainAll(CrossTenantPackageCatalog.packageActions(memberVersion, item));
            var codes = common.stream().map(com.fms.auth.CrossTenantActionCode::code).collect(java.util.stream.Collectors.toSet());
            if (codes.isEmpty()) throw new BusinessException(90130004, "分配权限包的语义版本没有共同动作", HttpStatus.CONFLICT);
            if (availability.relationship().available().stream().anyMatch(code -> codes.contains(code)
                && availability.member().available().contains(code))) continue;
            boolean unknown = java.util.stream.Stream.concat(availability.relationship().unavailable().stream(),
                    availability.member().unavailable().stream()).filter(value -> codes.contains(value.actionCode()))
                .anyMatch(value -> !Set.of("MODULE_DISABLED", "ACTION_CLOSED").contains(value.reasonCode()));
            throw new BusinessException(unknown ? 90130006 : 90130005,
                unknown ? "分配权限的当前开放事实不可核" : "分配权限当前没有共同开放的目标动作",
                unknown ? HttpStatus.SERVICE_UNAVAILABLE : HttpStatus.CONFLICT);
        }
    }
    private PackageAvailability currentPackageAvailability(ManagementSource source,
            Set<CrossTenantPackageCatalog.PermissionPackage> packages, String version,
            com.fms.auth.PrimaryTransactionContexts.CurrentTransaction binding) {
        var actions = new java.util.TreeSet<com.fms.auth.CrossTenantActionCode>(java.util.Comparator.comparing(
            com.fms.auth.CrossTenantActionCode::code));
        for (var item : packages) actions.addAll(CrossTenantPackageCatalog.packageActions(version, item));
        var available = new java.util.ArrayList<String>();
        var unavailable = new java.util.ArrayList<VersionedActionAvailability>();
        for (var action : actions) {
            var module = com.fms.tenant.TenantModuleAvailability.readForCrossManagement(source, action, binding, versionedSessions);
            if (!module.enabledFor(source.tenantId(binding, versionedSessions), source.tenantCode(binding, versionedSessions),
                    action.moduleCode(), binding, versionedSessions.getConnection())) {
                unavailable.add(new VersionedActionAvailability(action.code(), "MODULE_DISABLED"));
                continue;
            }
            try (var context = versionedAvailability.bindContext(module, binding, version)) {
                var facts = versionedAvailability.resolveActionAvailability(action.code(), context).currentFacts();
                if (facts.state() == com.fms.tenant.TenantQueryModels.SourceState.KNOWN && Boolean.TRUE.equals(facts.opened())) {
                    available.add(action.code());
                } else {
                    unavailable.add(new VersionedActionAvailability(action.code(), facts.reason() == null
                        ? "ACTION_CLOSED" : facts.reason().name()));
                }
            }
        }
        return new PackageAvailability(List.copyOf(available), List.copyOf(unavailable));
    }

    private static VersionedCreateResult versionedCreateResult(long authorizationId, String creationVersion,
            PackageAvailability availability) {
        return new VersionedCreateResult(Long.toString(authorizationId),
            Long.toString(CrossTenantVersionedRepository.INITIAL_RELATION_REVISION), creationVersion,
            availability.available(), availability.unavailable());
    }

    private static String versionedRelationSnapshot(CrossTenantVersionedRepository.Relation row) {
        return versionedRelationSnapshotNode(row).toString();
    }

    private static ObjectNode versionedRelationSnapshotNode(CrossTenantVersionedRepository.Relation row) {
        ObjectNode snapshot = AUDIT_JSON.createObjectNode();
        snapshot.put("authorizationId", Long.toString(row.id())); snapshot.put("sourceTenantId", Long.toString(row.sourceId()));
        snapshot.put("targetTenantId", Long.toString(row.targetId())); snapshot.put("sourceTenantCode", row.sourceCode());
        snapshot.put("targetTenantCode", row.targetCode()); snapshot.put("status", row.status());
        snapshot.put("revision", Long.toString(row.revision())); snapshot.put("permissionSemanticsVersion", row.version());
        snapshot.put("validFrom", row.from().toString()); snapshot.put("validUntil", row.until().toString());
        snapshot.put("description", row.description());
        var packages = snapshot.putArray("permissions"); row.packages().stream().map(Enum::name).sorted().forEach(packages::add);
        return snapshot;
    }

    private static byte[] sha256(byte[] bytes) {
        try { return java.security.MessageDigest.getInstance("SHA-256").digest(bytes); }
        catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException("SHA-256不可用"); }
    }
    private static BusinessException versionedForbidden() {
        return new BusinessException(90130002, "无跨企业管理权限", HttpStatus.FORBIDDEN);
    }
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public CrossTenantAuthorizationResponse create(CrossTenantAuthorizationCreateRequest request) {
        permissionService.require("cross:manage");
        rejectApproval(request.permissions());
        String sourceTenantCode = permissionService.currentPrincipal().tenantCode();
        CrossTenantBusinessScope.requireAvailable(tenantService, sourceTenantCode, request.permissions());
        TenantCodeValidator.requireValid(request.targetTenantCode());
        if (sourceTenantCode.equals(request.targetTenantCode())) {
            throw new BusinessException(4401, "不可授权给自己的企业", HttpStatus.BAD_REQUEST);
        }
        if (!tenantRepository.existsByCode(request.targetTenantCode())) {
            throw new BusinessException(4402, "被授权企业不存在", HttpStatus.BAD_REQUEST);
        }
        lockPair(sourceTenantCode, request.targetTenantCode());
        LocalDate today = LocalDate.now(BUSINESS_ZONE);
        if (request.validFrom().isBefore(today) || request.validUntil().isBefore(request.validFrom())) {
            throw new BusinessException(4403, "授权有效期不合法", HttpStatus.BAD_REQUEST);
        }
        List<CrossTenantAuthorization> existing = repository.findBySourceAndTarget(sourceTenantCode, request.targetTenantCode());
        if (!existing.isEmpty() && existing.getFirst().status() == CrossTenantAuthorizationStatus.REVOKED) {
            CrossTenantAuthorization previous = existing.getFirst();
            LocalDateTime now = LocalDateTime.now();
            CrossTenantAuthorization reauthorized = repository.save(new CrossTenantAuthorization(
                previous.id(), sourceTenantCode, request.targetTenantCode(), request.permissions(), request.validFrom(),
                request.validUntil(), request.description() == null ? "" : request.description(),
                CrossTenantAuthorizationStatus.ACTIVE, previous.createTime(), now
            ));
            repository.clearUserPermissions(previous.id());
            auditService.recordCrossAuthorizationSuccess(new AuditIntent(AuditAction.REGRANT,
                AuditActorRole.SOURCE_HOME, sourceTenantCode, sourceTenantCode, request.targetTenantCode(),
                previous.id(), "重新授权跨企业", authorizationSnapshot(previous), authorizationSnapshot(reauthorized), null));
            return toResponse(reauthorized);
        }
        if (!existing.isEmpty()) {
            throw new BusinessException(4404, "对该企业已有授权记录，请编辑现有授权", HttpStatus.CONFLICT);
        }
        LocalDateTime now = LocalDateTime.now();
        CrossTenantAuthorization saved = repository.saveNew(new CrossTenantAuthorizationDraft(
            sourceTenantCode, request.targetTenantCode(), request.permissions(),
            request.validFrom(), request.validUntil(), request.description() == null ? "" : request.description(),
            CrossTenantAuthorizationStatus.ACTIVE, now, now
        ));
        auditService.recordCrossAuthorizationSuccess(new AuditIntent(AuditAction.CREATE,
            AuditActorRole.SOURCE_HOME, sourceTenantCode, sourceTenantCode, request.targetTenantCode(),
            saved.id(), "新建跨企业授权", emptySnapshot(), authorizationSnapshot(saved), null));
        return toResponse(saved);
    }

    public record VersionedAssignmentResult(String userId, String state, String assignmentRevision,
        String assignedPermissionSemanticsVersion, List<String> assignedPermissions) { }
    public record VersionedAssignmentView(String userId, String userDisplay, List<String> assignedPermissions,
        String assignmentRevision, String assignedPermissionSemanticsVersion) { }
    public record VersionedAssignmentPage(List<VersionedAssignmentView> records, String total, int page, int pageSize) { }
    public record VersionedEligibleUser(String userId, String userDisplay, String assignmentRevision,
        String assignmentState, String assignedPermissionSemanticsVersion, List<String> assignedPermissions) { }
    public record VersionedEligiblePage(List<VersionedEligibleUser> records, String total, int page, int pageSize) { }

    /** B管理者查看当前有效分配；分页和总数取同一合法关系范围。 */
    public VersionedAssignmentPage versionedAssignments(String authorizationId, String keyword, int page, int pageSize) {
        long id = positiveIdentifier(authorizationId);
        if (page < 1 || pageSize < 1 || pageSize > 100
            || keyword != null && !java.nio.charset.StandardCharsets.UTF_8.newEncoder().canEncode(keyword)) {
            throw new BusinessException(90130001, "分页参数无效", HttpStatus.BAD_REQUEST);
        }
        if (versionedRepository == null || versionedTransactions == null || versionedTransaction == null
            || versionedSessions == null || versionedPermissions == null || versionedDirectories == null
            || lifecycleLocks == null || targetUsers == null) throw new IllegalStateException("跨企业分配读取来源未装配");
        return versionedTransactions.execute(versionedTransaction, status -> {
            try (var binding = versionedTransactions.requireCurrent()) {
                var principal = permissionService.currentPrincipal();
                if (principal == null || principal.isCrossTenant() || principal.homeTenantCode() == null
                    || !principal.homeTenantCode().equals(principal.tenantCode())) throw versionedForbidden();
                var hint = versionedRepository.findRelationHint(id)
                    .orElseThrow(() -> new BusinessException(90130003, "授权不存在", HttpStatus.NOT_FOUND));
                if (!principal.homeTenantCode().equals(hint.targetCode())) throw versionedForbidden();
                lifecycleLocks.lockPairForRead(hint.sourceCode(), hint.targetCode());
                var home = versionedDirectories.findDirectory(hint.targetCode());
                if (home == null || home.getId() == null || home.getId() != hint.targetId()
                    || !hint.targetCode().equals(home.getTenantCode()) || !"enabled".equals(home.getStatus())) {
                    throw new TenantLifecycleFenceException("跨企业分配读取本人企业身份不可核");
                }
                var identity = new ManagementHomeLifecycleProof(binding, versionedSessions, principal,
                    home.getId(), home.getTenantCode());
                requireManagementIdentity(binding, identity);
                var relation = versionedRepository.readRelationForSwitch(id)
                    .orElseThrow(() -> new BusinessException(90130003, "授权不存在", HttpStatus.NOT_FOUND));
                if (relation.sourceId() != hint.sourceId() || relation.targetId() != hint.targetId()
                    || !relation.sourceCode().equals(hint.sourceCode()) || !relation.targetCode().equals(hint.targetCode())) {
                    throw new TenantLifecycleFenceException("跨企业分配读取关系身份已变化");
                }
                LocalDate today = LocalDate.now(java.time.ZoneId.of("Asia/Shanghai"));
                if (!"ACTIVE".equals(relation.status()) || today.isBefore(relation.from()) || today.isAfter(relation.until())) {
                    throw new BusinessException(90130004, "授权当前不可查看分配", HttpStatus.CONFLICT);
                }
                var roles = versionedPermissions.readCurrentPrintHomePermissions(versionedSessions);
                if (!Long.valueOf(principal.userId()).equals(roles.userId()) || !hint.targetCode().equals(roles.homeTenantCode())
                    || !hasAllManagementScope(roles, "cross:assign")) throw versionedForbidden();
                var source = new ManagementSource(binding, versionedSessions, versionedPermissions, roles, principal,
                    relation.sourceId(), relation.sourceCode(), relation.targetCode(), "cross:assign", relation.version(), relation.packages());
                var memberSource = new VersionedTargetMember(source, binding, versionedSessions, relation);
                var rows = targetUsers.findVersionedAssignments(memberSource, keyword, page, pageSize);
                var result = new java.util.ArrayList<VersionedAssignmentView>();
                for (var item : rows.rows()) {
                    result.add(new VersionedAssignmentView(Long.toString(item.userId()), item.display(),
                        item.permissions().stream().map(Enum::name).sorted().toList(), Long.toString(item.revision()), item.version()));
                }
                source.requireCurrent(binding, versionedSessions);
                requireManagementIdentity(binding, identity);
                return new VersionedAssignmentPage(List.copyOf(result), Long.toString(rows.total()), page, pageSize);
            }
        });
    }

    /** B当前可选成员和已有分配修订由固定成员来源分页，不经普通用户管理权限。 */
    public VersionedEligiblePage versionedEligibleUsers(String authorizationId, String keyword, int page, int pageSize) {
        long id = positiveIdentifier(authorizationId);
        if (page < 1 || pageSize < 1 || pageSize > 100
            || keyword != null && !java.nio.charset.StandardCharsets.UTF_8.newEncoder().canEncode(keyword)) {
            throw new BusinessException(90130001, "成员搜索参数无效", HttpStatus.BAD_REQUEST);
        }
        if (versionedRepository == null || versionedTransactions == null || versionedTransaction == null
            || versionedSessions == null || versionedPermissions == null || versionedDirectories == null
            || lifecycleLocks == null || targetUsers == null) throw new IllegalStateException("跨企业可选成员来源未装配");
        return versionedTransactions.execute(versionedTransaction, status -> {
            try (var binding = versionedTransactions.requireCurrent()) {
                var principal = permissionService.currentPrincipal();
                if (principal == null || principal.isCrossTenant() || principal.homeTenantCode() == null
                    || !principal.homeTenantCode().equals(principal.tenantCode())) throw versionedForbidden();
                var hint = versionedRepository.findRelationHint(id)
                    .orElseThrow(() -> new BusinessException(90130003, "授权不存在", HttpStatus.NOT_FOUND));
                if (!principal.homeTenantCode().equals(hint.targetCode())) throw versionedForbidden();
                lifecycleLocks.lockPairForRead(hint.sourceCode(), hint.targetCode());
                var home = versionedDirectories.findDirectory(hint.targetCode());
                if (home == null || home.getId() == null || home.getId() != hint.targetId()
                    || !hint.targetCode().equals(home.getTenantCode()) || !"enabled".equals(home.getStatus())) {
                    throw new TenantLifecycleFenceException("跨企业可选成员本人企业身份不可核");
                }
                var identity = new ManagementHomeLifecycleProof(binding, versionedSessions, principal,
                    home.getId(), home.getTenantCode());
                requireManagementIdentity(binding, identity);
                var relation = versionedRepository.readRelationForSwitch(id)
                    .orElseThrow(() -> new BusinessException(90130003, "授权不存在", HttpStatus.NOT_FOUND));
                if (relation.sourceId() != hint.sourceId() || relation.targetId() != hint.targetId()
                    || !relation.sourceCode().equals(hint.sourceCode()) || !relation.targetCode().equals(hint.targetCode())) {
                    throw new TenantLifecycleFenceException("跨企业可选成员关系身份已变化");
                }
                LocalDate today = LocalDate.now(java.time.ZoneId.of("Asia/Shanghai"));
                if (!"ACTIVE".equals(relation.status()) || today.isBefore(relation.from()) || today.isAfter(relation.until())) {
                    throw new BusinessException(90130004, "授权当前不可分配", HttpStatus.CONFLICT);
                }
                var roles = versionedPermissions.readCurrentPrintHomePermissions(versionedSessions);
                if (!Long.valueOf(principal.userId()).equals(roles.userId()) || !hint.targetCode().equals(roles.homeTenantCode())
                    || !hasAllManagementScope(roles, "cross:assign")) throw versionedForbidden();
                var source = new ManagementSource(binding, versionedSessions, versionedPermissions, roles, principal,
                    relation.sourceId(), relation.sourceCode(), relation.targetCode(), "cross:assign", relation.version(), relation.packages());
                var memberSource = new VersionedTargetMember(source, binding, versionedSessions, relation);
                var rows = targetUsers.findVersionedEligibleUsers(memberSource, keyword, page, pageSize);
                var result = rows.rows().stream().map(row -> new VersionedEligibleUser(Long.toString(row.userId()),
                    row.display(), row.assignmentRevision() == null ? null : Long.toString(row.assignmentRevision()),
                    row.assignmentState(), row.assignmentVersion(), row.assignedPermissions() == null ? null
                        : row.assignedPermissions().stream().map(Enum::name).sorted().toList())).toList();
                source.requireCurrent(binding, versionedSessions);
                requireManagementIdentity(binding, identity);
                return new VersionedEligiblePage(result, Long.toString(rows.total()), page, pageSize);
            }
        });
    }

    /** B管理员在原关系锁和成员事实下保存版本化分配及不可变历史。 */
    public List<VersionedAssignmentResult> assignUsersVersioned(String authorizationId, String rawBody) {
        long id = positiveIdentifier(authorizationId);
        var command = CrossTenantVersionedAssignments.parse(rawBody);
        requireAssignmentDependencies("跨企业版本化分配依赖未装配");
        AssignmentAuditPlan<List<VersionedAssignmentResult>> plan = versionedTransactions.execute(versionedTransaction, status -> {
            try (var binding = versionedTransactions.requireCurrent()) {
                var batch = lockAssignmentBatch(id, command, binding);
                var changes = batch.changes();
                if (changes.isEmpty()) {
                    verifyAssignmentAvailability(batch, binding, "跨企业分配期间目标可用性已变化");
                    requireManagementIdentity(binding, batch.operator().identity());
                    return new AssignmentAuditPlan<>(assignmentResults(batch), null);
                }
                var identity = assignmentBatchIdentity(batch, changes);
                batch.source().requireCurrent(binding, versionedSessions);
                requireManagementIdentity(binding, batch.operator().identity());
                return new AssignmentAuditPlan<>(null, new AssignmentAuditArchiveSource(batch.operator(), identity));
            }
        });
        if (plan.archiveSource() == null) return plan.unchanged();
        return writeAssignmentWithArchive(plan.archiveSource(), (binding, archive) -> {
            var batch = lockAssignmentBatch(id, command, binding);
            var changes = batch.changes();
            plan.archiveSource().requireMatch(batch.operator(), assignmentBatchIdentity(batch, changes));
            var written = new java.util.ArrayList<CrossTenantVersionedRepository.Assignment>();
            for (var change : changes) {
                var expected = change.expected();
                var actual = versionedRepository.saveAssignment(id, expected.userId(), change.previous(), expected.packages(), expected.version());
                if (!expected.equals(actual)) throw new TenantLifecycleFenceException("跨企业分配写后事实已变化");
                written.add(actual);
            }
            verifyAssignmentAvailability(batch, binding, "跨企业分配期间目标可用性已变化");
            var occurredAt = OffsetDateTime.now(java.time.ZoneId.of("Asia/Shanghai"));
            var intent = versionedAssignmentAuditIntent(AuditAction.ASSIGN, batch.operator().relation(),
                originalAssignments(changes), written, occurredAt);
            var audit = auditService.prepareCrossAuthorizationSuccess(List.of(intent), List.of(archive));
            String reference = audit.singleEventReference();
            for (var item : written) {
                versionedRepository.appendAssignmentRevision(item, "ASSIGN", batch.operator().principal().userId(), occurredAt.toString(), reference);
            }
            verifyAssignmentAvailability(batch, binding, "跨企业分配提交前目标可用性已变化");
            requireManagementIdentity(binding, batch.operator().identity());
            audit.lockIdentities();
            audit.appendAll();
            return assignmentResults(batch);
        });
    }

    private AssignmentBatch lockAssignmentBatch(long id, CrossTenantVersionedAssignments command,
        com.fms.auth.PrimaryTransactionContexts.CurrentTransaction binding) {
        var operator = lockAssignmentManagement(id, command.expectedRelationRevision, binding, "授权当前不可分配");
        var relation = operator.relation();
        var selected = new java.util.LinkedHashSet<CrossTenantPackageCatalog.PermissionPackage>();
        command.items.forEach(item -> selected.addAll(item.packages()));
        if (!relation.packages().containsAll(selected)) throw versionedConflict("分配权限超出授权范围");
        var source = assignmentManagementProof(operator, binding, Set.copyOf(selected));
        var memberSource = new VersionedTargetMember(source, binding, versionedSessions, relation);
        var members = new java.util.ArrayList<AssignmentChange>();
        for (var item : command.items) {
            requireActiveAssignmentMember(memberSource, item.userId(), "只能分配当前启用成员");
            var previous = versionedRepository.lockAssignment(id, item.userId()).orElse(null);
            if (previous == null ? item.expectedRevision() != null
                : item.expectedRevision() == null || previous.revision() != item.expectedRevision()) {
                throw versionedConflict("成员分配版本已变化");
            }
            String version = item.semanticsVersion();
            if (version == null) {
                if (previous == null || !"ACTIVE".equals(previous.state()) || !previous.packages().equals(item.packages())) {
                    throw new BusinessException(90130001, "新分配或变更权限须明确包语义版本", HttpStatus.BAD_REQUEST);
                }
                version = previous.version();
            }
            if (CrossTenantPackageCatalog.intersectPackageActions(relation.version(), relation.packages(),
                version, item.packages()).isEmpty()) throw versionedConflict("分配与授权无共同可解释动作");
            var availability = assignmentAvailability(source, relation, item.packages(), version, binding);
            var newPackages = new java.util.HashSet<>(item.packages());
            if (previous != null && "ACTIVE".equals(previous.state()) && previous.version().equals(version)) {
                newPackages.removeAll(previous.packages());
            }
            requireOpenAssignmentPackages(newPackages, relation.version(), version, availability);
            var expected = previous;
            if (previous == null || !"ACTIVE".equals(previous.state()) || !previous.packages().equals(item.packages())
                || !previous.version().equals(version)) {
                long revision = previous == null ? 1 : Math.incrementExact(previous.revision());
                expected = new CrossTenantVersionedRepository.Assignment(id, item.userId(), "ACTIVE", revision, item.packages(), version);
            }
            members.add(new AssignmentChange(previous, expected, availability));
        }
        return new AssignmentBatch(operator, source, List.copyOf(members));
    }

    private AssignmentAvailability assignmentAvailability(ManagementSource source, CrossTenantVersionedRepository.Relation relation,
        Set<CrossTenantPackageCatalog.PermissionPackage> packages, String memberVersion,
        com.fms.auth.PrimaryTransactionContexts.CurrentTransaction binding) {
        return new AssignmentAvailability(currentPackageAvailability(source, packages, relation.version(), binding),
            currentPackageAvailability(source, packages, memberVersion, binding));
    }

    private void verifyAssignmentAvailability(AssignmentBatch batch, com.fms.auth.PrimaryTransactionContexts.CurrentTransaction binding,
        String failureMessage) {
        batch.source().requireCurrent(binding, versionedSessions);
        for (var item : batch.members()) {
            var expected = item.expected();
            var current = assignmentAvailability(batch.source(), batch.operator().relation(), expected.packages(), expected.version(), binding);
            if (!current.equals(item.availability())) throw new TenantLifecycleFenceException(failureMessage);
        }
    }

    private static List<VersionedAssignmentResult> assignmentResults(AssignmentBatch batch) {
        return batch.members().stream().map(AssignmentChange::expected)
            .map(CrossTenantAuthorizationService::versionedAssignmentResult).toList();
    }

    private static List<CrossTenantVersionedRepository.Assignment> originalAssignments(List<AssignmentChange> changes) {
        return changes.stream().map(AssignmentChange::previous).filter(java.util.Objects::nonNull).toList();
    }

    private static AuditEventIdentity assignmentBatchIdentity(AssignmentBatch batch, List<AssignmentChange> changes) {
        if (changes.isEmpty()) throw versionedConflict("待审计的成员分配范围已变化");
        return assignmentAuditIdentity(AuditAction.ASSIGN, batch.operator().relation(), originalAssignments(changes),
            changes.stream().map(AssignmentChange::expected).toList());
    }

    private static VersionedAssignmentResult versionedAssignmentResult(CrossTenantVersionedRepository.Assignment row) {
        return new VersionedAssignmentResult(Long.toString(row.userId()), row.state(), Long.toString(row.revision()),
            row.version(), row.packages().stream().map(Enum::name).sorted().toList());
    }

    /** B当前管理者仅移除原关系下实际分配，修订及B审计在同一事务内闭合。 */
    public VersionedAssignmentResult removeUserVersioned(String authorizationId, String userId,
        String expectedRevision, String expectedAssignmentRevision) {
        long id = positiveIdentifier(authorizationId), memberId = positiveIdentifier(userId);
        long relationRevision = positiveIdentifier(expectedRevision), memberRevision = positiveIdentifier(expectedAssignmentRevision);
        requireAssignmentDependencies("跨企业移除来源未装配");
        AssignmentAuditPlan<VersionedAssignmentResult> plan = versionedTransactions.execute(versionedTransaction, status -> {
            try (var binding = versionedTransactions.requireCurrent()) {
                var removal = lockAssignmentRemoval(id, memberId, relationRevision, memberRevision, binding);
                removal.source().requireCurrent(binding, versionedSessions);
                requireManagementIdentity(binding, removal.operator().identity());
                if ("REMOVED".equals(removal.before().state())) return new AssignmentAuditPlan<>(versionedAssignmentResult(removal.before()), null);
                return new AssignmentAuditPlan<>(null, new AssignmentAuditArchiveSource(removal.operator(), assignmentRemovalIdentity(removal)));
            }
        });
        if (plan.archiveSource() == null) return plan.unchanged();
        return writeAssignmentWithArchive(plan.archiveSource(), (binding, archive) -> {
            var removal = lockAssignmentRemoval(id, memberId, relationRevision, memberRevision, binding);
            plan.archiveSource().requireMatch(removal.operator(), assignmentRemovalIdentity(removal));
            var before = removal.before();
            var after = versionedRepository.removeAssignment(before);
            var occurredAt = OffsetDateTime.now(java.time.ZoneId.of("Asia/Shanghai"));
            var intent = versionedAssignmentAuditIntent(AuditAction.REMOVE, removal.operator().relation(), List.of(before), List.of(after), occurredAt);
            var audit = auditService.prepareCrossAuthorizationSuccess(List.of(intent), List.of(archive));
            versionedRepository.appendAssignmentRevision(after, "REMOVE", removal.operator().principal().userId(),
                occurredAt.toString(), audit.singleEventReference());
            removal.source().requireCurrent(binding, versionedSessions);
            requireManagementIdentity(binding, removal.operator().identity());
            audit.lockIdentities();
            audit.appendAll();
            return versionedAssignmentResult(after);
        });
    }

    private AssignmentRemoval lockAssignmentRemoval(long id, long memberId, long relationRevision, long memberRevision,
        com.fms.auth.PrimaryTransactionContexts.CurrentTransaction binding) {
        var operator = lockAssignmentManagement(id, relationRevision, binding, "授权当前不可移除分配");
        var relation = operator.relation();
        var source = assignmentManagementProof(operator, binding, relation.packages());
        var before = versionedRepository.lockAssignment(id, memberId)
            .orElseThrow(() -> new BusinessException(90130003, "成员分配不存在", HttpStatus.NOT_FOUND));
        if (before.revision() != memberRevision) throw versionedConflict("成员分配版本已变化");
        return new AssignmentRemoval(operator, source, before);
    }

    private static AuditEventIdentity assignmentRemovalIdentity(AssignmentRemoval removal) {
        var before = removal.before();
        if (!"ACTIVE".equals(before.state())) throw versionedConflict("待审计的成员分配范围已变化");
        var expected = new CrossTenantVersionedRepository.Assignment(before.authorizationId(), before.userId(), "REMOVED",
            Math.incrementExact(before.revision()), before.packages(), before.version());
        return assignmentAuditIdentity(AuditAction.REMOVE, removal.operator().relation(), List.of(before), List.of(expected));
    }

    private SourceManagement lockAssignmentManagement(long id, long relationRevision,
        com.fms.auth.PrimaryTransactionContexts.CurrentTransaction binding, String inactiveMessage) {
        var principal = permissionService.currentPrincipal();
        if (principal == null || principal.isCrossTenant() || principal.homeTenantCode() == null
            || !principal.homeTenantCode().equals(principal.tenantCode())) throw versionedForbidden();
        var hint = versionedRepository.findRelationHint(id).orElseThrow(CrossTenantAuthorizationService::versionedNotFound);
        if (!principal.homeTenantCode().equals(hint.targetCode())) throw versionedForbidden();
        lifecycleLocks.lockPairForWrite(hint.sourceCode(), hint.targetCode());
        var home = versionedDirectories.findDirectory(hint.targetCode());
        if (home == null || home.getId() == null || home.getId() != hint.targetId()
            || !hint.targetCode().equals(home.getTenantCode()) || !"enabled".equals(home.getStatus())) {
            throw new TenantLifecycleFenceException("跨企业分配本人企业身份不可核");
        }
        var identity = new ManagementHomeLifecycleProof(binding, versionedSessions, principal, home.getId(), home.getTenantCode());
        requireManagementIdentity(binding, identity);
        var relation = versionedRepository.lockRelation(id).orElseThrow(CrossTenantAuthorizationService::versionedNotFound);
        requireSamePair(hint, relation);
        if (relation.id() != id) throw new TenantLifecycleFenceException("跨企业分配关系身份已变化");
        if (relation.revision() != relationRevision) throw versionedConflict("授权版本已变化");
        LocalDate today = LocalDate.now(java.time.ZoneId.of("Asia/Shanghai"));
        if (!"ACTIVE".equals(relation.status()) || today.isBefore(relation.from()) || today.isAfter(relation.until())) {
            throw versionedConflict(inactiveMessage);
        }
        var roles = versionedPermissions.readCurrentPrintHomePermissions(versionedSessions);
        if (!Long.valueOf(principal.userId()).equals(roles.userId()) || !relation.targetCode().equals(roles.homeTenantCode())
            || !hasAllManagementScope(roles, "cross:assign")) throw versionedForbidden();
        return new SourceManagement(principal, identity, roles, relation);
    }

    private ManagementSource assignmentManagementProof(SourceManagement operator,
        com.fms.auth.PrimaryTransactionContexts.CurrentTransaction binding, Set<CrossTenantPackageCatalog.PermissionPackage> packages) {
        var relation = operator.relation();
        return new ManagementSource(binding, versionedSessions, versionedPermissions, operator.roles(), operator.principal(),
            relation.sourceId(), relation.sourceCode(), relation.targetCode(), "cross:assign", relation.version(), packages);
    }

    private void requireActiveAssignmentMember(VersionedTargetMember source, long userId, String inactiveMessage) {
        var member = targetUsers.findVersionedTargetUser(source, userId)
            .orElseThrow(() -> new BusinessException(90130003, "被分配成员不存在", HttpStatus.NOT_FOUND));
        if (!member.isActive()) throw versionedConflict(inactiveMessage);
    }

    private void requireAssignmentDependencies(String failureMessage) {
        if (versionedRepository == null || versionedTransactions == null || versionedTransaction == null
            || versionedSessions == null || versionedPermissions == null || versionedDirectories == null
            || lifecycleLocks == null || targetUsers == null) throw new IllegalStateException(failureMessage);
    }

    private <T> T writeAssignmentWithArchive(AssignmentAuditArchiveSource source,
        java.util.function.BiFunction<com.fms.auth.PrimaryTransactionContexts.CurrentTransaction, TenantBusinessArchive, T> write) {
        if (archivePrefetcher == null) throw new IllegalStateException("跨企业分配审计归档读取未装配");
        for (int attempt = 1; ; attempt++) {
            var archive = archivePrefetcher.prefetchCrossAuthorizationAssignment(source);
            var completion = new AtomicInteger(TransactionSynchronization.STATUS_UNKNOWN);
            try {
                return versionedTransactions.execute(versionedTransaction, status -> {
                    var complete = new java.util.concurrent.atomic.AtomicBoolean();
                    TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                        @Override public void beforeCommit(boolean readOnly) {
                            if (readOnly || !complete.get()) throw new IllegalStateException("跨企业分配及审计历史尚未闭合");
                        }
                        @Override public void afterCompletion(int status) { completion.set(status); }
                    });
                    try (var binding = versionedTransactions.requireCurrent()) {
                        T result = write.apply(binding, archive);
                        complete.set(true);
                        return result;
                    }
                });
            } catch (ArchiveSnapshotChanged changed) {
                if (attempt == 3 || completion.get() != TransactionSynchronization.STATUS_ROLLED_BACK) throw changed;
            }
        }
    }

    private record AssignmentChange(CrossTenantVersionedRepository.Assignment previous,
        CrossTenantVersionedRepository.Assignment expected, AssignmentAvailability availability) {
        boolean changed() { return !expected.equals(previous); }
    }

    private record AssignmentBatch(SourceManagement operator, ManagementSource source, List<AssignmentChange> members) {
        List<AssignmentChange> changes() { return members.stream().filter(AssignmentChange::changed).toList(); }
    }

    private record AssignmentRemoval(SourceManagement operator, ManagementSource source,
        CrossTenantVersionedRepository.Assignment before) { }

    private record AssignmentAuditPlan<T>(T unchanged, AssignmentAuditArchiveSource archiveSource) { }

    /** 由已核权接收方管理员按真实分配修订签发的归档来源。 */
    @com.fasterxml.jackson.annotation.JsonIgnoreType
    public static final class AssignmentAuditArchiveSource {
        private final RelationAuditArchiveSource source;

        private AssignmentAuditArchiveSource(SourceManagement operator, AuditEventIdentity identity) {
            source = new RelationAuditArchiveSource(operator, true, identity);
        }

        private void requireMatch(SourceManagement operator, AuditEventIdentity expected) {
            var relation = operator.relation();
            if (source.principal != operator.principal() || tenantId() != relation.targetId()
                || !tenantCode().equals(relation.targetCode()) || !identity().equals(expected)) {
                throw versionedConflict("待审计的成员分配范围已变化");
            }
        }

        public void requireCurrent() { source.requireCurrent(); }
        public long tenantId() { return source.tenantId(); }
        public String tenantCode() { return source.tenantCode(); }
        public AuditEventIdentity identity() { return source.identity(); }
    }

    private static AuditIntent versionedAssignmentAuditIntent(AuditAction action, CrossTenantVersionedRepository.Relation relation,
        List<CrossTenantVersionedRepository.Assignment> before, List<CrossTenantVersionedRepository.Assignment> written,
        OffsetDateTime occurredAt) {
        var order = java.util.Comparator.comparingLong(CrossTenantVersionedRepository.Assignment::userId);
        var original = before.stream().sorted(order).toList();
        var persisted = written.stream().sorted(order).toList();
        var identity = assignmentAuditIdentity(action, relation, original, persisted);
        return new AuditIntent(action, AuditActorRole.TARGET_HOME, relation.targetCode(), relation.sourceCode(),
            relation.targetCode(), relation.id(), action.label(),
            versionedAssignmentSnapshot(relation.id(), original, relation.revision()),
            versionedAssignmentSnapshot(relation.id(), persisted, relation.revision()), null, identity,
            occurredAt.toInstant().truncatedTo(java.time.temporal.ChronoUnit.SECONDS).toString());
    }

    private static AuditEventIdentity assignmentAuditIdentity(AuditAction action, CrossTenantVersionedRepository.Relation relation,
        List<CrossTenantVersionedRepository.Assignment> original, List<CrossTenantVersionedRepository.Assignment> persisted) {
        boolean removing = action == AuditAction.REMOVE;
        if ((!removing && action != AuditAction.ASSIGN) || persisted.isEmpty() || (removing && persisted.size() != 1)) {
            throw new TenantLifecycleFenceException("跨企业成员审计缺少实际分配变更");
        }
        var previousByUser = new java.util.HashMap<Long, CrossTenantVersionedRepository.Assignment>();
        for (var row : original) {
            if (row.authorizationId() != relation.id() || previousByUser.putIfAbsent(row.userId(), row) != null) {
                throw new TenantLifecycleFenceException("跨企业成员审计原分配不一致");
            }
        }
        StringBuilder key = new StringBuilder(Long.toString(relation.id()));
        long lastUserId = 0;
        for (var row : persisted) {
            var previous = previousByUser.remove(row.userId());
            long expectedRevision = previous == null ? 1 : Math.incrementExact(previous.revision());
            if (row.authorizationId() != relation.id() || row.userId() <= lastUserId
                || row.revision() != expectedRevision || !(removing ? "REMOVED" : "ACTIVE").equals(row.state())
                || (removing && (previous == null || !"ACTIVE".equals(previous.state())))) {
                throw new TenantLifecycleFenceException("跨企业成员审计修订与实际分配不一致");
            }
            lastUserId = row.userId();
            key.append('/').append(row.userId()).append(':').append(row.revision());
        }
        if (!previousByUser.isEmpty()) throw new TenantLifecycleFenceException("跨企业成员审计原分配缺少变更结果");
        return new AuditEventIdentity("cross.assignment.revisions.v1", key.toString(), null);
    }

    private static String versionedAssignmentSnapshot(long authorizationId,
            List<CrossTenantVersionedRepository.Assignment> rows, Long relationRevision) {
        return versionedAssignmentSnapshotNode(authorizationId, rows, relationRevision).toString();
    }

    private static ObjectNode versionedAssignmentSnapshotNode(long authorizationId,
            List<CrossTenantVersionedRepository.Assignment> rows, Long relationRevision) {
        ObjectNode snapshot = AUDIT_JSON.createObjectNode().put("authorizationId", Long.toString(authorizationId));
        if (relationRevision != null) snapshot.put("authorizationRevision", relationRevision.toString());
        var values = snapshot.putArray("assignments");
        for (var row : rows) {
            ObjectNode item = values.addObject().put("userId", Long.toString(row.userId())).put("state", row.state())
                .put("revision", Long.toString(row.revision())).put("permissionSemanticsVersion", row.version());
            var packages = item.putArray("assignedPermissions"); row.packages().stream().map(Enum::name).sorted().forEach(packages::add);
        }
        return snapshot;
    }
    private static long positiveIdentifier(String value) {
        try {
            if (value == null || !value.matches("[1-9][0-9]{0,18}")) throw new IllegalArgumentException();
            long id = Long.parseLong(value);
            if (id <= 0 || !Long.toString(id).equals(value)) throw new IllegalArgumentException();
            return id;
        } catch (IllegalArgumentException invalid) {
            throw new BusinessException(90130001, "跨企业身份编号无效", HttpStatus.BAD_REQUEST);
        }
    }

    private static boolean hasAllManagementScope(
            com.fms.auth.CurrentTenantEffectivePermissionsReader.CurrentHomePermissions roles, String action) {
        return roles != null && Set.of("cross:manage", "cross:assign").contains(action)
            && roles.forAction(action).map(grant -> grant.dataScope() == com.fms.role.DataScope.ALL).orElse(false);
    }

    private static String relationReadPermission(
            com.fms.auth.CurrentTenantEffectivePermissionsReader.CurrentHomePermissions roles, boolean issued) {
        if (!issued && hasAllManagementScope(roles, "cross:assign")) return "cross:assign";
        return hasAllManagementScope(roles, "cross:manage") ? "cross:manage" : null;
    }
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void assignUsers(long authorizationId, List<CrossTenantUserAssignmentRequest> assignments) {
        permissionService.require("cross:assign");
        List<CrossTenantUserAssignmentRequest> requestedAssignments = assignments == null
            ? List.of()
            : List.copyOf(assignments);
        requestedAssignments.forEach(assignment -> rejectApproval(assignment.permissions()));
        CrossTenantAuthorization authorization = repository.findById(authorizationId)
            .orElseThrow(() -> new BusinessException(4405, "授权不存在", HttpStatus.NOT_FOUND));
        rejectApproval(authorization.permissions());
        String currentTenantCode = permissionService.currentPrincipal().tenantCode();
        if (!authorization.targetTenantCode().equals(currentTenantCode)) {
            throw new BusinessException(4406, "仅被授权企业管理员可分配用户", HttpStatus.FORBIDDEN);
        }
        lockPair(authorization.sourceTenantCode(), authorization.targetTenantCode());
        authorization = reloadCurrentAfterPairLock(authorization);
        if (!authorization.targetTenantCode().equals(currentTenantCode)) {
            throw new BusinessException(4406, "仅被授权企业管理员可分配用户", HttpStatus.FORBIDDEN);
        }
        rejectApproval(authorization.permissions());
        if (!authorization.isEffectiveOn(LocalDate.now(BUSINESS_ZONE))) {
            throw new BusinessException(4407, "授权当前未生效", HttpStatus.BAD_REQUEST);
        }
        Set<CrossTenantPermission> requestedPermissions = requestedAssignments.stream()
                .flatMap(assignment -> assignment.permissions().stream())
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
        CrossTenantBusinessScope.requireAvailable(tenantService, authorization.sourceTenantCode(), requestedPermissions);
        Map<Long, Set<CrossTenantPermission>> beforeAssignments = repository.findUserPermissions(authorizationId);
        for (CrossTenantUserAssignmentRequest assignment : requestedAssignments) {
            if (!authorization.permissions().containsAll(assignment.permissions())) {
                throw new BusinessException(4408, "分配权限不得超过授权范围", HttpStatus.BAD_REQUEST);
            }
            var user = requireTargetUsers().findTargetUser(authorization, assignment.userId())
                .orElseThrow(() -> new BusinessException(4409, "分配用户不存在", HttpStatus.BAD_REQUEST));
            if (!user.isActive()) {
                throw new BusinessException(4410, "只能分配本企业启用用户", HttpStatus.BAD_REQUEST);
            }
            repository.replaceUserPermissions(authorizationId, assignment.userId(), assignment.permissions());
        }
        Map<Long, Set<CrossTenantPermission>> afterAssignments = repository.findUserPermissions(authorizationId);
        Set<Long> affectedUserIds = requestedAssignments.stream().map(CrossTenantUserAssignmentRequest::userId)
            .collect(java.util.stream.Collectors.toUnmodifiableSet());
        auditService.recordCrossAuthorizationSuccess(new AuditIntent(AuditAction.ASSIGN,
            AuditActorRole.TARGET_HOME, currentTenantCode, authorization.sourceTenantCode(), authorization.targetTenantCode(),
            authorizationId, "分配跨企业授权用户", assignmentSnapshot(authorizationId, beforeAssignments, affectedUserIds),
            assignmentSnapshot(authorizationId, afterAssignments, affectedUserIds), null));
    }

    public Set<CrossTenantPermission> assignedPermissions(long authorizationId, long userId) {
        return repository.findCurrentById(authorizationId)
            .map(item -> effectivePermissions(item, userId))
            .orElse(Set.of());
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void removeUser(long authorizationId, long userId) {
        permissionService.require("cross:assign");
        CrossTenantAuthorization authorization = repository.findById(authorizationId)
            .orElseThrow(() -> new BusinessException(4405, "授权不存在", HttpStatus.NOT_FOUND));
        String currentTenantCode = permissionService.currentPrincipal().tenantCode();
        if (!authorization.targetTenantCode().equals(currentTenantCode)) {
            throw new BusinessException(4406, "仅被授权企业管理员可移除用户分配", HttpStatus.FORBIDDEN);
        }
        lockPair(authorization.sourceTenantCode(), authorization.targetTenantCode());
        authorization = reloadCurrentAfterPairLock(authorization);
        if (!authorization.targetTenantCode().equals(currentTenantCode)) {
            throw new BusinessException(4406, "仅被授权企业管理员可移除用户分配", HttpStatus.FORBIDDEN);
        }
        if (!authorization.isEffectiveOn(LocalDate.now(BUSINESS_ZONE))) {
            throw new BusinessException(4407, "授权当前未生效", HttpStatus.BAD_REQUEST);
        }
        var user = requireTargetUsers().findTargetUser(authorization, userId)
            .orElseThrow(() -> new BusinessException(4409, "分配用户不存在", HttpStatus.BAD_REQUEST));
        if (!user.isActive()) {
            throw new BusinessException(4410, "只能操作本企业启用用户", HttpStatus.BAD_REQUEST);
        }
        Set<CrossTenantPermission> beforePermissions = repository.findUserPermissions(authorizationId, userId);
        repository.removeUserPermissions(authorizationId, userId);
        Set<CrossTenantPermission> afterPermissions = repository.findUserPermissions(authorizationId, userId);
        auditService.recordCrossAuthorizationSuccess(new AuditIntent(AuditAction.REMOVE,
            AuditActorRole.TARGET_HOME, currentTenantCode, authorization.sourceTenantCode(), authorization.targetTenantCode(),
            authorizationId, "移除跨企业授权用户", assignmentSnapshot(authorizationId, userId, beforePermissions),
            assignmentSnapshot(authorizationId, userId, afterPermissions), null));
    }

    public List<CrossTenantUserAssignmentResponse> assignedUsers(long authorizationId) {
        permissionService.require("cross:assign");
        CrossTenantAuthorization authorization = repository.findById(authorizationId)
            .orElseThrow(() -> new BusinessException(4405, "授权不存在", HttpStatus.NOT_FOUND));
        if (!authorization.targetTenantCode().equals(permissionService.currentPrincipal().tenantCode())) {
            throw new BusinessException(4406, "仅被授权企业管理员可查看用户分配", HttpStatus.FORBIDDEN);
        }
        return repository.findUserPermissions(authorizationId).entrySet().stream()
            .sorted(Map.Entry.comparingByKey())
            .map(entry -> new CrossTenantUserAssignmentResponse(entry.getKey(), entry.getValue()))
            .toList();
    }

    public record VersionedUpdateResult(String authorizationId, String revision, String permissionSemanticsVersion,
        int narrowedAssignmentCount) { }

    public record VersionedEditResult(String authorizationId, String status, String expectedRevision, String revision,
        String permissionSemanticsVersion, int narrowedAssignmentCount) {
        private VersionedUpdateResult updateResult() {
            return new VersionedUpdateResult(authorizationId, revision, permissionSemanticsVersion, narrowedAssignmentCount);
        }
    }

    public record VersionedCloseResult(String authorizationId, String status, String revision) { }

    private record SourceManagement(com.fms.security.JwtUserPrincipal principal, ManagementHomeLifecycleProof identity,
        com.fms.auth.CurrentTenantEffectivePermissionsReader.CurrentHomePermissions roles,
        CrossTenantVersionedRepository.Relation relation) { }

    private SourceManagement lockSourceManagement(long id, com.fms.auth.PrimaryTransactionContexts.CurrentTransaction binding,
            boolean closesRelation) {
        return lockSourceManagement(id, binding, closesRelation, false);
    }

    private SourceManagement lockSourceManagement(long id, com.fms.auth.PrimaryTransactionContexts.CurrentTransaction binding,
            boolean closesRelation, boolean readsReceipt) {
        var principal = permissionService.currentPrincipal();
        if (principal == null || principal.isCrossTenant() || principal.homeTenantCode() == null
            || !principal.homeTenantCode().equals(principal.tenantCode())) throw versionedForbidden();
        var hint = versionedRepository.findRelationHint(id).orElseThrow(CrossTenantAuthorizationService::versionedNotFound);
        if (!principal.homeTenantCode().equals(hint.sourceCode())) throw versionedNotFound();
        if (readsReceipt) lifecycleLocks.lockPairForReceiptRead(hint.sourceCode(), hint.targetCode());
        else lifecycleLocks.lockPairForWrite(hint.sourceCode(), hint.targetCode());
        var home = versionedDirectories.findDirectoryById(hint.sourceId());
        var target = versionedDirectories.findDirectoryById(hint.targetId());
        if (home == null || target == null || !hint.sourceCode().equals(home.getTenantCode())
            || !hint.targetCode().equals(target.getTenantCode()) || !"enabled".equals(home.getStatus())
            || !readsReceipt && !"enabled".equals(target.getStatus())) throw new TenantLifecycleFenceException("跨企业管理锁后身份不可核");
        if (closesRelation) noticeService.prepareCrossAuthorizationClosureQualification(binding, versionedSessions,
            hint.sourceId(), hint.targetId());
        var identity = new ManagementHomeLifecycleProof(binding, versionedSessions, principal, hint.sourceId(), hint.sourceCode());
        requireManagementIdentity(binding, identity);
        var roles = versionedPermissions.readCurrentPrintHomePermissions(versionedSessions);
        if (!Long.valueOf(principal.userId()).equals(roles.userId()) || !hint.sourceCode().equals(roles.homeTenantCode())
            || !hasAllManagementScope(roles, "cross:manage")) throw versionedForbidden();
        var relation = versionedRepository.lockRelation(id).orElseThrow(CrossTenantAuthorizationService::versionedNotFound);
        requireSamePair(hint, relation);
        return new SourceManagement(principal, identity, roles, relation);
    }

    public VersionedUpdateResult updateVersioned(String authorizationId, String rawBody) {
        long id = positiveIdentifier(authorizationId);
        var command = CrossTenantVersionedCreate.parseUpdate(rawBody);
        if (command.requestKey() == null) return executeVersionedUpdate(id, command);
        var previous = findEditReceipt(id, command.requestKey());
        if (previous != null) return requireSameEdit(previous, command);
        try {
            return executeVersionedUpdate(id, command);
        } catch (IllegalStateException failure) {
            previous = findEditReceipt(id, command.requestKey());
            if (previous != null) return requireSameEdit(previous, command);
            throw failure;
        } catch (BusinessException failure) {
            if (failure.code() != 90130004) throw failure;
            previous = findEditReceipt(id, command.requestKey());
            if (previous != null) return requireSameEdit(previous, command);
            throw failure;
        }
    }

    private VersionedUpdateResult executeVersionedUpdate(long id, CrossTenantVersionedCreate.Update command) {
        var plan = versionedTransactions.execute(versionedTransaction, transaction -> {
            try (var binding = versionedTransactions.requireCurrent()) {
                var update = resolveVersionedUpdate(id, command, binding);
                var before = update.operator().relation();
                if (!update.changed() && command.requestKey() == null) return new UpdateAuditPlan(updateResult(before, 0), List.of());
                update.source().requireCurrent(binding, versionedSessions);
                var sources = new ArrayList<RelationAuditArchiveSource>();
                if (update.changed()) {
                    long revision = Math.incrementExact(before.revision());
                    sources.add(new RelationAuditArchiveSource(update.operator(), false, RELATION_REVISION_SOURCE, revision));
                    if (!update.assignments().isEmpty()) {
                        sources.add(new RelationAuditArchiveSource(update.operator(), true, ASSIGNMENT_BY_RELATION_REVISION_SOURCE, revision));
                    }
                }
                if (command.requestKey() != null) sources.add(editReceiptSource(update.operator(), command.requestKey()));
                return new UpdateAuditPlan(null, List.copyOf(sources));
            }
        });
        if (plan.unchanged() != null) return plan.unchanged();
        if (archivePrefetcher == null) throw new IllegalStateException("跨企业编辑审计归档读取未装配");
        for (int attempt = 1; ; attempt++) {
            var archives = plan.sources().stream().map(archivePrefetcher::prefetchCrossAuthorization).toList();
            var completion = new AtomicInteger(TransactionSynchronization.STATUS_UNKNOWN);
            var writeStarted = new AtomicBoolean();
            try {
                return versionedTransactions.execute(versionedTransaction, transaction -> {
                    TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                        @Override public void afterCompletion(int status) { completion.set(status); }
                    });
                    try (var binding = versionedTransactions.requireCurrent()) {
                        return applyVersionedUpdate(id, command, binding, archives, writeStarted);
                    }
                });
            } catch (RuntimeException failure) {
                int status = completion.get();
                if (writeStarted.get() && status == TransactionSynchronization.STATUS_UNKNOWN) {
                    var unknown = new BusinessException(90130007, "原编辑结果待核实", HttpStatus.SERVICE_UNAVAILABLE);
                    unknown.initCause(failure);
                    throw unknown;
                }
                if (!(failure instanceof ArchiveSnapshotChanged) || attempt == 3
                    || status != TransactionSynchronization.STATUS_ROLLED_BACK) throw failure;
            }
        }
    }

    private VersionedUpdate resolveVersionedUpdate(long id, CrossTenantVersionedCreate.Update command,
        com.fms.auth.PrimaryTransactionContexts.CurrentTransaction binding) {
        var operator = lockSourceManagement(id, binding, false);
        var before = operator.relation();
        if (before.revision() != command.revision()) throw versionedConflict("授权版本已变化");
        LocalDate today = LocalDate.now(java.time.ZoneId.of("Asia/Shanghai"));
        if (!"ACTIVE".equals(before.status()) || before.until().isBefore(today)) {
            throw versionedConflict("已失效的授权不能编辑");
        }
        if (command.until().isBefore(before.from()) || command.until().isBefore(today)) {
            throw new BusinessException(90130001, "授权结束日期无效", HttpStatus.BAD_REQUEST);
        }
        boolean packageChanged = !command.packages().equals(before.packages());
        if (packageChanged && command.version() == null) {
            throw new BusinessException(90130001, "变更权限包须提交已展示语义版本", HttpStatus.BAD_REQUEST);
        }
        String version = command.version() == null ? before.version() : command.version();
        boolean versionChanged = !version.equals(before.version());
        String description = command.descriptionPresent() ? command.description() : before.description();
        var source = managementProof(binding, operator, version, command.packages());
        boolean expands = !before.packages().containsAll(command.packages()) || versionChanged;
        var available = expands ? currentPackageAvailability(source, command.packages(), version, binding) : null;
        if (expands) requireOpenPackages(command.packages(), version, available);
        if (command.until().isAfter(before.until())) {
            for (var interval : versionedRepository.lockIntervals(before.sourceId(), before.targetId())) {
                if (interval.id() != id && "ACTIVE".equals(interval.status()) && !interval.until().isBefore(today)
                    && !command.until().isBefore(interval.from()) && !before.from().isAfter(interval.until())) {
                    throw versionedConflict("授权有效期与现有关系重叠");
                }
            }
        }
        boolean changed = packageChanged || versionChanged || !command.until().equals(before.until())
            || !java.util.Objects.equals(description, before.description());
        var assignments = !command.packages().containsAll(before.packages())
            ? versionedRepository.lockActiveAssignments(id).stream()
                .filter(assignment -> !command.packages().containsAll(assignment.packages())).toList()
            : List.<CrossTenantVersionedRepository.Assignment>of();
        return new VersionedUpdate(operator, source, version, description, available, changed, assignments);
    }

    private VersionedUpdateResult applyVersionedUpdate(long id, CrossTenantVersionedCreate.Update command,
        com.fms.auth.PrimaryTransactionContexts.CurrentTransaction binding, List<TenantBusinessArchive> archives,
        AtomicBoolean writeStarted) {
        var update = resolveVersionedUpdate(id, command, binding);
        var before = update.operator().relation();
        int changeSources = update.changed() ? (update.assignments().isEmpty() ? 1 : 2) : 0;
        boolean keyed = command.requestKey() != null;
        if (archives.size() != changeSources + (keyed ? 1 : 0) || (!update.changed() && !keyed)) {
            throw versionedConflict("待审计的授权或分配范围已变化，请重试");
        }
        var now = OffsetDateTime.now(java.time.ZoneId.of("Asia/Shanghai"));
        writeStarted.set(true);
        var after = update.changed()
            ? versionedRepository.updateRelation(before, command.packages(), update.version(), command.until(),
                update.description(), before.status(), now.toLocalDateTime().toString())
            : before;
        var newAssignments = new java.util.ArrayList<CrossTenantVersionedRepository.Assignment>();
        for (var assignment : update.assignments()) {
            var reduced = new java.util.HashSet<>(assignment.packages());
            reduced.retainAll(after.packages());
            newAssignments.add(versionedRepository.narrowAssignment(assignment, reduced));
        }
        var intents = new java.util.ArrayList<AuditIntent>();
        if (update.changed()) intents.add(relationChangeIntent(AuditAction.UPDATE, after.sourceCode(), before, after, null, null));
        if (!newAssignments.isEmpty()) {
            intents.add(assignmentChangeIntent(AuditAction.NARROW, AuditActorRole.SOURCE_HOME, before, after,
                update.assignments(), newAssignments, null));
        }
        if (keyed) intents.add(editReceiptIntent(update.operator(), command, after, newAssignments.size(), now.toInstant()));
        update.source().requireCurrent(binding, versionedSessions);
        if (update.availability() != null && !update.availability().equals(
            currentPackageAvailability(update.source(), command.packages(), update.version(), binding))) {
            throw new TenantLifecycleFenceException("跨企业编辑期间目标可用性已变化");
        }
        requireManagementIdentity(binding, update.operator().identity());
        var audit = auditService.prepareCrossAuthorizationSuccess(intents, archives);
        if (!newAssignments.isEmpty()) {
            String reference = audit.eventReference(1);
            for (var assignment : newAssignments) versionedRepository.appendAssignmentRevision(assignment,
                "AUTHORIZATION_SCOPE_NARROWED", update.operator().principal().userId(), now.toString(), reference);
        }
        audit.lockIdentities();
        audit.appendAll();
        return updateResult(after, newAssignments.size());
    }

    private record VersionedUpdate(SourceManagement operator, ManagementSource source, String version, String description,
        PackageAvailability availability, boolean changed, List<CrossTenantVersionedRepository.Assignment> assignments) { }

    private record UpdateAuditPlan(VersionedUpdateResult unchanged, List<RelationAuditArchiveSource> sources) { }

    public VersionedEditResult editResult(String authorizationId, String requestKey) {
        long id = positiveIdentifier(authorizationId);
        var receipt = findEditReceipt(id, CrossTenantVersionedCreate.requireRequestKey(requestKey));
        if (receipt == null) throw editResultUnknown();
        return receipt.result();
    }

    private record StoredEditReceipt(VersionedEditResult result, String commandSha256) { }

    private StoredEditReceipt findEditReceipt(long id, String requestKey) {
        try {
            var source = versionedTransactions.execute(versionedTransaction, transaction -> {
                try (var binding = versionedTransactions.requireCurrent()) {
                    return editReceiptSource(lockSourceManagement(id, binding, false, true), requestKey);
                }
            });
            if (archivePrefetcher == null) throw editResultUnknown();
            var archive = archivePrefetcher.prefetchCrossAuthorization(source);
            return versionedTransactions.execute(versionedTransaction, transaction -> {
                try (var binding = versionedTransactions.requireCurrent()) {
                    var operator = lockSourceManagement(id, binding, false, true);
                    var proof = new EditReceiptAuditProof(operator, source, requestKey);
                    String snapshot = archive.readCrossAuthorizationEditReceipt(proof);
                    requireManagementIdentity(binding, operator.identity());
                    return snapshot == null ? null : parseEditReceipt(operator.relation(), snapshot);
                }
            });
        } catch (BusinessException known) {
            throw known;
        } catch (RuntimeException unavailable) {
            var unknown = editResultUnknown();
            unknown.initCause(unavailable);
            throw unknown;
        }
    }

    private static BusinessException editResultUnknown() {
        return new BusinessException(90130007, "原编辑结果待核实", HttpStatus.SERVICE_UNAVAILABLE);
    }

    private static String editCommandSha256(CrossTenantVersionedCreate.Update command) {
        return java.util.HexFormat.of().formatHex(sha256(command.canonical()));
    }

    private static VersionedUpdateResult requireSameEdit(StoredEditReceipt stored, CrossTenantVersionedCreate.Update command) {
        if (!stored.commandSha256().equals(editCommandSha256(command))
            || !stored.result().expectedRevision().equals(Long.toString(command.revision()))) {
            throw versionedConflict("请求键已用于不同授权编辑内容");
        }
        return stored.result().updateResult();
    }

    private static RelationAuditArchiveSource editReceiptSource(SourceManagement operator, String requestKey) {
        return new RelationAuditArchiveSource(operator, false, editReceiptIdentity(operator, requestKey));
    }

    private static AuditEventIdentity editReceiptIdentity(SourceManagement operator, String requestKey) {
        var relation = operator.relation();
        return new AuditEventIdentity(EDIT_RECEIPT_SOURCE,
            relation.sourceId() + "/" + operator.principal().userId() + "/" + relation.id(), requestKey);
    }

    private static AuditIntent editReceiptIntent(SourceManagement operator, CrossTenantVersionedCreate.Update command,
        CrossTenantVersionedRepository.Relation after, int narrowedCount, Instant occurredAt) {
        var before = operator.relation();
        boolean changed = after.revision() != before.revision();
        var snapshot = AUDIT_JSON.createObjectNode().put("formatVersion", 1).put("authorizationId", Long.toString(after.id()))
            .put("status", changed ? "APPLIED" : "NO_CHANGE").put("expectedRevision", Long.toString(before.revision()))
            .put("revision", Long.toString(after.revision())).put("permissionSemanticsVersion", after.version())
            .put("narrowedAssignmentCount", narrowedCount).put("commandSha256", editCommandSha256(command));
        if (changed) {
            var identity = relationAuditIdentity(RELATION_REVISION_SOURCE, after);
            snapshot.put("relationAuditNamespace", identity.sourceNamespace()).put("relationAuditKey", identity.eventKey());
        }
        return new AuditIntent(AuditAction.EDIT_RESULT, AuditActorRole.SOURCE_HOME, before.sourceCode(), before.sourceCode(),
            before.targetCode(), before.id(), AuditAction.EDIT_RESULT.label(), "{}", snapshot.toString(), null,
            editReceiptIdentity(operator, command.requestKey()), occurredAt.truncatedTo(java.time.temporal.ChronoUnit.SECONDS).toString());
    }

    private static StoredEditReceipt parseEditReceipt(CrossTenantVersionedRepository.Relation relation, String snapshot) {
        try {
            var root = AUDIT_JSON.readTree(snapshot);
            if (!root.isObject() || !root.path("formatVersion").isInt() || root.path("formatVersion").intValue() != 1
                || !Long.toString(relation.id()).equals(root.path("authorizationId").textValue())) throw editResultUnknown();
            long expected = positiveIdentifier(root.path("expectedRevision").textValue());
            long revision = positiveIdentifier(root.path("revision").textValue());
            String status = root.path("status").textValue();
            String version = root.path("permissionSemanticsVersion").textValue();
            String digest = root.path("commandSha256").textValue();
            var narrowed = root.path("narrowedAssignmentCount");
            if (version == null || digest == null || !digest.matches("[0-9a-f]{64}") || !narrowed.isInt()
                || narrowed.intValue() < 0 || revision > relation.revision()) throw editResultUnknown();
            CrossTenantPackageCatalog.packageActions(version);
            if ("APPLIED".equals(status)) {
                if (revision != Math.incrementExact(expected) || !RELATION_REVISION_SOURCE.equals(root.path("relationAuditNamespace").textValue())
                    || !(relation.id() + "/" + revision).equals(root.path("relationAuditKey").textValue())) throw editResultUnknown();
            } else if (!"NO_CHANGE".equals(status) || revision != expected || narrowed.intValue() != 0
                || root.has("relationAuditNamespace") || root.has("relationAuditKey")) throw editResultUnknown();
            return new StoredEditReceipt(new VersionedEditResult(Long.toString(relation.id()), status, Long.toString(expected),
                Long.toString(revision), version, narrowed.intValue()), digest);
        } catch (RuntimeException | com.fasterxml.jackson.core.JsonProcessingException malformed) {
            throw editResultUnknown();
        }
    }

    @com.fasterxml.jackson.annotation.JsonIgnoreType
    public static final class EditReceiptAuditProof {
        private final SourceManagement operator;
        private final RelationAuditArchiveSource source;
        private final AuditEventIdentity identity;

        private EditReceiptAuditProof(SourceManagement operator, RelationAuditArchiveSource source, String requestKey) {
            this.operator = operator;
            this.source = source;
            this.identity = editReceiptIdentity(operator, requestKey);
        }

        public void requireCurrent(org.mybatis.spring.SqlSessionTemplate sessions, RelationAuditArchiveSource actual) {
            var relation = operator.relation();
            if (source != actual || source.principal != operator.principal() || relation.sourceId() != source.tenantId()
                || !relation.sourceCode().equals(source.tenantCode()) || !identity.equals(source.identity())
                || operator.identity().requireHome(operator.identity().transaction, sessions, operator.principal()) != relation.sourceId()) {
                throw new TenantLifecycleFenceException("原跨企编辑回执来源已变化");
            }
        }

        public boolean matches(byte[] targetCode, String actionType, Long actorId, String tenantCode, String sourceTenantCode) {
            var relation = operator.relation();
            return Arrays.equals(targetCode, Long.toString(relation.id()).getBytes(java.nio.charset.StandardCharsets.US_ASCII))
                && AuditAction.EDIT_RESULT.label().equals(actionType) && Long.valueOf(operator.principal().userId()).equals(actorId)
                && relation.sourceCode().equals(tenantCode) && sourceTenantCode == null;
        }
    }

    /** 使用已经锁定并核权的真实关系签发编辑或撤销所需的归档来源。 */
    @com.fasterxml.jackson.annotation.JsonIgnoreType
    public static final class RelationAuditArchiveSource {
        private final Thread owner = Thread.currentThread();
        private final SecurityContext security = SecurityContextHolder.getContext();
        private final Authentication authentication = security.getAuthentication();
        private final RequestAttributes request = RequestContextHolder.getRequestAttributes();
        private final JwtUserPrincipal principal;
        private final long tenantId;
        private final String tenantCode;
        private final AuditEventIdentity identity;

        private RelationAuditArchiveSource(SourceManagement operator, boolean target, String namespace, long revision) {
            this(operator, target, new AuditEventIdentity(namespace, operator.relation().id() + "/" + revision, null));
        }

        private RelationAuditArchiveSource(SourceManagement operator, boolean target, AuditEventIdentity identity) {
            var relation = operator.relation();
            principal = operator.principal();
            this.tenantId = target ? relation.targetId() : relation.sourceId();
            this.tenantCode = target ? relation.targetCode() : relation.sourceCode();
            this.identity = identity;
            requireCurrent();
        }

        public void requireCurrent() {
            if (Thread.currentThread() != owner || SecurityContextHolder.getContext() != security
                || authentication == null || security.getAuthentication() != authentication || !authentication.isAuthenticated()
                || authentication.getPrincipal() != principal || principal.isCrossTenant()
                || RequestContextHolder.getRequestAttributes() != request
                || !(request instanceof ServletRequestAttributes servlet) || servlet.getRequest() == null) {
                throw new TenantLifecycleFenceException("跨企业关系的归档来源已失效");
            }
        }

        public long tenantId() { requireCurrent(); return tenantId; }
        public String tenantCode() { requireCurrent(); return tenantCode; }
        public AuditEventIdentity identity() { requireCurrent(); return identity; }
    }

    private ManagementSource managementProof(com.fms.auth.PrimaryTransactionContexts.CurrentTransaction binding,
            SourceManagement operator, String version, Set<CrossTenantPackageCatalog.PermissionPackage> packages) {
        var relation = operator.relation();
        return new ManagementSource(binding, versionedSessions, versionedPermissions, operator.roles(), operator.principal(),
            relation.sourceId(), relation.sourceCode(), relation.sourceCode(), "cross:manage", version, packages);
    }

    private static void requireSamePair(CrossTenantVersionedRepository.Relation hint,
            CrossTenantVersionedRepository.Relation relation) {
        if (hint.sourceId() != relation.sourceId() || hint.targetId() != relation.targetId()
            || !hint.sourceCode().equals(relation.sourceCode()) || !hint.targetCode().equals(relation.targetCode())) {
            throw new TenantLifecycleFenceException("跨企业管理的关系双方已变化");
        }
    }

    private static BusinessException versionedNotFound() {
        return new BusinessException(90130003, "授权不存在", HttpStatus.NOT_FOUND);
    }

    private static BusinessException versionedConflict(String message) {
        return new BusinessException(90130004, message, HttpStatus.CONFLICT);
    }

    private static VersionedUpdateResult updateResult(CrossTenantVersionedRepository.Relation row, int count) {
        return new VersionedUpdateResult(Long.toString(row.id()), Long.toString(row.revision()), row.version(), count);
    }

    private static AuditIntent relationChangeIntent(AuditAction action, String owner,
            CrossTenantVersionedRepository.Relation before, CrossTenantVersionedRepository.Relation after,
            String reason, ExpirationInvocation expiry) {
        return versionedRelationAuditIntent(action, owner, before, after, relationClosingSnapshot(after, reason).toString(), expiry);
    }

    private static ObjectNode relationClosingSnapshot(CrossTenantVersionedRepository.Relation relation, String reason) {
        var snapshot = versionedRelationSnapshotNode(relation);
        if (reason != null) snapshot.put("reason", reason);
        return snapshot;
    }

    private static AuditIntent versionedRelationAuditIntent(AuditAction action, String owner,
        CrossTenantVersionedRepository.Relation before, CrossTenantVersionedRepository.Relation written,
        String afterSnapshot, ExpirationInvocation expiry) {
        if (before == null ? action != AuditAction.CREATE || written.revision() != 1
            : (action != AuditAction.UPDATE && action != AuditAction.REVOKE && action != AuditAction.EXPIRE) || before.id() != written.id()
                || written.revision() != Math.incrementExact(before.revision())) {
            throw new TenantLifecycleFenceException("跨企业授权审计修订与实际写入不一致");
        }
        String beforeSnapshot = before == null ? emptySnapshot() : versionedRelationSnapshot(before);
        var role = expiry == null ? AuditActorRole.SOURCE_HOME : AuditActorRole.SYSTEM_TASK;
        return new AuditIntent(action, role, owner, written.sourceCode(), written.targetCode(),
            written.id(), action.label(), beforeSnapshot, afterSnapshot, expiry,
            relationAuditIdentity(RELATION_REVISION_SOURCE, written), relationAuditOccurredAt(written));
    }

    private static AuditIntent assignmentChangeIntent(AuditAction action, AuditActorRole role,
            CrossTenantVersionedRepository.Relation before, CrossTenantVersionedRepository.Relation after,
            List<CrossTenantVersionedRepository.Assignment> oldRows, List<CrossTenantVersionedRepository.Assignment> newRows,
            ExpirationInvocation expiry) {
        return new AuditIntent(action, role, before.targetCode(), before.sourceCode(), before.targetCode(), before.id(), action.label(),
            versionedAssignmentSnapshot(before.id(), oldRows, before.revision()),
            versionedAssignmentSnapshot(before.id(), newRows, after.revision()), expiry,
            relationAuditIdentity(ASSIGNMENT_BY_RELATION_REVISION_SOURCE, after), relationAuditOccurredAt(after));
    }

    private static AuditEventIdentity relationAuditIdentity(String namespace, CrossTenantVersionedRepository.Relation written) {
        return new AuditEventIdentity(namespace, written.id() + "/" + written.revision(), null);
    }

    private static String relationAuditOccurredAt(CrossTenantVersionedRepository.Relation written) {
        return LocalDateTime.parse(written.updatedAt()).atZone(java.time.ZoneId.of("Asia/Shanghai"))
            .toInstant().truncatedTo(java.time.temporal.ChronoUnit.SECONDS).toString();
    }

    public VersionedCloseResult revokeVersioned(String authorizationId, String rawBody) {
        long id = positiveIdentifier(authorizationId);
        var command = CrossTenantVersionedCreate.parseRevoke(rawBody);
        if (archivePrefetcher == null) throw new IllegalStateException("跨企业撤销审计归档读取未装配");
        for (int attempt = 1; ; attempt++) {
            var plan = versionedTransactions.execute(versionedTransaction, transaction -> {
                try (var binding = versionedTransactions.requireCurrent()) {
                    var operator = lockSourceManagement(id, binding, true);
                    var relation = operator.relation();
                    boolean replay = isRevocationReplay(relation, command);
                    long revision = replay ? relation.revision() : Math.incrementExact(relation.revision());
                    var sources = new java.util.ArrayList<RelationAuditArchiveSource>(3);
                    sources.add(new RelationAuditArchiveSource(operator, false, RELATION_REVISION_SOURCE, revision));
                    sources.add(new RelationAuditArchiveSource(operator, true, RELATION_REVISION_SOURCE, revision));
                    if (replay || !versionedRepository.lockActiveAssignments(id).isEmpty()) {
                        sources.add(new RelationAuditArchiveSource(operator, true, ASSIGNMENT_BY_RELATION_REVISION_SOURCE, revision));
                    }
                    return new RevocationPlan(replay, List.copyOf(sources));
                }
            });
            var archives = plan.sources().stream().map(archivePrefetcher::prefetchCrossAuthorization).toList();
            var completion = new AtomicInteger(TransactionSynchronization.STATUS_UNKNOWN);
            try {
                return versionedTransactions.execute(versionedTransaction, transaction -> {
                    TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                        @Override public void afterCompletion(int status) { completion.set(status); }
                    });
                    try (var binding = versionedTransactions.requireCurrent()) {
                        return applyRevocation(id, command, binding, plan, archives);
                    }
                });
            } catch (ArchiveSnapshotChanged changed) {
                if (attempt == 3 || completion.get() != TransactionSynchronization.STATUS_ROLLED_BACK) throw changed;
            } catch (RevocationPlanChanged changed) {
                if (attempt == 3 || completion.get() != TransactionSynchronization.STATUS_ROLLED_BACK) {
                    throw versionedConflict("待审计的授权或分配范围已变化，请重试");
                }
            }
        }
    }

    private static boolean isRevocationReplay(CrossTenantVersionedRepository.Relation relation,
        CrossTenantVersionedCreate.Revoke command) {
        if ("REVOKED".equals(relation.status()) && command.revision() == relation.revision() - 1) return true;
        if (relation.revision() != command.revision()) throw versionedConflict("授权版本已变化");
        if (!"ACTIVE".equals(relation.status())) throw versionedConflict("已关闭的授权不能撤销");
        return false;
    }

    private VersionedCloseResult applyRevocation(long id, CrossTenantVersionedCreate.Revoke command,
        com.fms.auth.PrimaryTransactionContexts.CurrentTransaction binding, RevocationPlan plan,
        List<TenantBusinessArchive> archives) {
        var operator = lockSourceManagement(id, binding, true);
        var before = operator.relation();
        boolean replay = isRevocationReplay(before, command);
        var original = versionedRepository.lockActiveAssignments(id);
        if (replay != plan.replay() || archives.size() != (replay || !original.isEmpty() ? 3 : 2)) {
            throw new RevocationPlanChanged();
        }
        var source = managementProof(binding, operator, before.version(), before.packages());
        long actorId = operator.principal().userId();
        if (replay) {
            if (!original.isEmpty() || !noticeService.hasCrossAuthorizationClosure(new NoticeInvocation(before, actorId))) {
                throw new BusinessException(90130007, "原撤销结果待核实", HttpStatus.SERVICE_UNAVAILABLE);
            }
            var closedAt = LocalDateTime.parse(before.updatedAt()).atZone(java.time.ZoneId.of("Asia/Shanghai")).toOffsetDateTime();
            var removed = versionedRepository.lockRevokedAssignments(before, actorId, closedAt.toString());
            source.requireCurrent(binding, versionedSessions);
            requireManagementIdentity(binding, operator.identity());
            confirmRevocation(operator, plan, archives, command, removed);
            return new VersionedCloseResult(Long.toString(id), before.status(), Long.toString(before.revision()));
        }
        var now = OffsetDateTime.now(java.time.ZoneId.of("Asia/Shanghai"));
        var after = versionedRepository.updateRelation(before, before.packages(), before.version(), before.until(),
            before.description(), "REVOKED", now.toLocalDateTime().toString());
        var removed = original.stream().map(versionedRepository::removeAssignment).toList();
        var intents = closeAuditIntents(before, after, command.reason(), original, removed, null);
        var audit = auditService.prepareCrossAuthorizationSuccess(intents, archives);
        if (!removed.isEmpty()) {
            String reference = audit.eventReference(2);
            for (var assignment : removed) versionedRepository.appendAssignmentRevision(assignment,
                "AUTHORIZATION_REVOKED", actorId, now.toString(), reference);
        }
        noticeService.persistCrossAuthorizationClosure(new NoticeInvocation(after, actorId));
        source.requireCurrent(binding, versionedSessions);
        requireManagementIdentity(binding, operator.identity());
        audit.lockIdentities();
        audit.appendAll();
        return new VersionedCloseResult(Long.toString(id), after.status(), Long.toString(after.revision()));
    }

    private void confirmRevocation(SourceManagement operator, RevocationPlan plan, List<TenantBusinessArchive> archives,
        CrossTenantVersionedCreate.Revoke command, List<CrossTenantVersionedRepository.RevokedAssignment> history) {
        var relation = operator.relation();
        var before = versionedRelationSnapshotNode(relation).put("status", "ACTIVE")
            .put("revision", Long.toString(command.revision()));
        var after = relationClosingSnapshot(relation, command.reason());
        var removed = history.stream().map(CrossTenantVersionedRepository.RevokedAssignment::assignment).toList();
        var original = removed.stream().map(row -> new CrossTenantVersionedRepository.Assignment(row.authorizationId(),
            row.userId(), "ACTIVE", row.revision() - 1, row.packages(), row.version())).toList();
        String reference = history.isEmpty() ? null : history.getFirst().auditEventRef();
        if (reference != null && history.stream().anyMatch(row -> !reference.equals(row.auditEventRef()))) {
            throw new TenantLifecycleFenceException("原撤销分配历史的企业审计引用不一致");
        }
        var proofs = List.of(
            new RevocationAuditProof(operator, plan.sources().get(0), AuditAction.REVOKE, before, after, null),
            new RevocationAuditProof(operator, plan.sources().get(1), AuditAction.REVOKE, before, after, null),
            new RevocationAuditProof(operator, plan.sources().get(2), AuditAction.REVOKE_ASSIGNMENTS,
                original.isEmpty() ? null : versionedAssignmentSnapshotNode(relation.id(), original, command.revision()),
                removed.isEmpty() ? null : versionedAssignmentSnapshotNode(relation.id(), removed, relation.revision()), reference));
        var lockOrder = relation.sourceId() < relation.targetId() ? List.of(0, 1, 2) : List.of(1, 2, 0);
        for (int index : lockOrder) archives.get(index).lockRevocationReplay(proofs.get(index));
        for (int index : lockOrder) {
            if (!auditService.confirmsCrossAuthorizationRevocation(proofs.get(index), archives.get(index))) {
                throw versionedConflict("撤销命令与原关闭审计不一致");
            }
        }
    }

    private record RevocationPlan(boolean replay, List<RelationAuditArchiveSource> sources) { }
    private static final class RevocationPlanChanged extends RuntimeException { }

    /** 已关闭原关系在本次主事务中的审计回读资格及待核事实。 */
    @com.fasterxml.jackson.annotation.JsonIgnoreType
    public static final class RevocationAuditProof {
        private final SourceManagement operator;
        private final RelationAuditArchiveSource archiveSource;
        private final AuditAction action;
        private final JsonNode before;
        private final JsonNode after;
        private final String reference;

        private RevocationAuditProof(SourceManagement operator, RelationAuditArchiveSource archiveSource, AuditAction action,
            JsonNode before, JsonNode after, String reference) {
            this.operator = operator;
            this.archiveSource = archiveSource;
            this.action = action;
            this.before = before;
            this.after = after;
            this.reference = reference;
        }

        public void requireCurrent(org.mybatis.spring.SqlSessionTemplate sessions, RelationAuditArchiveSource source) {
            var relation = operator.relation();
            boolean target = relation.targetId() == source.tenantId();
            String namespace = action == AuditAction.REVOKE ? RELATION_REVISION_SOURCE : ASSIGNMENT_BY_RELATION_REVISION_SOURCE;
            if (source != archiveSource || source.principal != operator.principal() || !"REVOKED".equals(relation.status())
                || !(target ? relation.targetCode().equals(source.tenantCode())
                    : relation.sourceId() == source.tenantId() && relation.sourceCode().equals(source.tenantCode()))
                || action == AuditAction.REVOKE_ASSIGNMENTS && !target
                || !relationAuditIdentity(namespace, relation).equals(source.identity())
                || operator.identity().requireHome(operator.identity().transaction, sessions, operator.principal()) != relation.sourceId()) {
                throw new TenantLifecycleFenceException("原撤销审计回读来源已变化");
            }
        }

        public boolean expectsEvent() { return before != null; }
        public String expectedReference() { return reference; }
        public String tenantCode() { return archiveSource.tenantCode(); }

        public boolean matches(byte[] targetCode, String actionType, Long actorId, String occurredAt, String tenantCode,
            String sourceTenantCode, JsonNode beforeState, JsonNode afterState) {
            var relation = operator.relation();
            return Arrays.equals(targetCode, Long.toString(relation.id()).getBytes(java.nio.charset.StandardCharsets.US_ASCII))
                && action.label().equals(actionType) && Long.valueOf(operator.principal().userId()).equals(actorId)
                && relationAuditOccurredAt(relation).equals(occurredAt) && tenantCode().equals(tenantCode)
                && java.util.Objects.equals(relation.targetCode().equals(tenantCode) ? relation.sourceCode() : null, sourceTenantCode)
                && before.equals(beforeState) && after.equals(afterState);
        }
    }

    private static List<AuditIntent> closeAuditIntents(CrossTenantVersionedRepository.Relation before,
            CrossTenantVersionedRepository.Relation after, String reason, List<CrossTenantVersionedRepository.Assignment> original,
            List<CrossTenantVersionedRepository.Assignment> removed, ExpirationInvocation expiry) {
        var action = expiry == null ? AuditAction.REVOKE : AuditAction.EXPIRE;
        var actor = expiry == null ? AuditActorRole.SOURCE_HOME : AuditActorRole.SYSTEM_TASK;
        var intents = new java.util.ArrayList<AuditIntent>();
        intents.add(relationChangeIntent(action, after.sourceCode(), before, after, reason, expiry));
        intents.add(relationChangeIntent(action, after.targetCode(), before, after, reason, expiry));
        if (!removed.isEmpty()) {
            var removal = expiry == null ? AuditAction.REVOKE_ASSIGNMENTS : AuditAction.EXPIRE_ASSIGNMENTS;
            intents.add(assignmentChangeIntent(removal, actor, before, after, original, removed, expiry));
        }
        return List.copyOf(intents);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void revoke(long authorizationId) {
        permissionService.require("cross:manage");
        CrossTenantAuthorization authorization = repository.findById(authorizationId)
            .orElseThrow(() -> new BusinessException(4405, "授权不存在", HttpStatus.NOT_FOUND));
        if (!authorization.sourceTenantCode().equals(permissionService.currentPrincipal().tenantCode())) {
            throw new BusinessException(4411, "仅授权企业可撤销授权", HttpStatus.FORBIDDEN);
        }
        lockPair(authorization.sourceTenantCode(), authorization.targetTenantCode());
        authorization = reloadCurrentAfterPairLock(authorization);
        if (!authorization.sourceTenantCode().equals(permissionService.currentPrincipal().tenantCode())) {
            throw new BusinessException(4411, "仅授权企业可撤销授权", HttpStatus.FORBIDDEN);
        }
        if (authorization.status() == CrossTenantAuthorizationStatus.REVOKED) {
            throw new BusinessException(4415, "已撤销授权不可再次撤销", HttpStatus.BAD_REQUEST);
        }
        CrossTenantAuthorization revoked = repository.save(authorization.withStatus(CrossTenantAuthorizationStatus.REVOKED, LocalDateTime.now()));
        auditService.recordCrossAuthorizationSuccess(new AuditIntent(AuditAction.REVOKE,
            AuditActorRole.SOURCE_HOME, authorization.sourceTenantCode(), authorization.sourceTenantCode(),
            authorization.targetTenantCode(), authorizationId, "撤销跨企业授权", authorizationSnapshot(authorization),
            authorizationSnapshot(revoked), null));
        publishRevocationNotices(revoked);
    }

    /** 每日任务调用：到期授权状态持久化为已过期，并通知被授权企业管理员。 */
    public int expireDueAuthorizations(ExpirationInvocation invocation) {
        if (invocation == null) throw new IllegalArgumentException("跨企业授权到期任务来源缺失");
        if (TransactionSynchronizationManager.isActualTransactionActive()
            || TransactionSynchronizationManager.isSynchronizationActive()) {
            throw new TenantLifecycleFenceException("跨企业到期任务必须从无事务入口逐关系处理");
        }
        LocalDate effectiveDate = invocation.begin();
        try {
            int expired = 0;
            CrossTenantVersionedRepository.ExpiryCandidate cursor = null;
            while (true) {
                var after = cursor;
                var candidates = versionedTransactions.execute(versionedTransaction,
                    status -> versionedRepository.findDue(effectiveDate, after, 100));
                if (candidates.isEmpty()) return expired;
                for (var candidate : candidates) {
                    if (expireVersionedWithArchives(candidate, effectiveDate, invocation)) expired++;
                }
                cursor = candidates.getLast();
            }
        } finally {
            invocation.finish();
        }
    }

    private boolean expireVersionedWithArchives(CrossTenantVersionedRepository.ExpiryCandidate candidate,
        LocalDate effectiveDate, ExpirationInvocation invocation) {
        for (int attempt = 1; ; attempt++) {
            var plan = versionedTransactions.execute(versionedTransaction, status -> {
                try (var binding = versionedTransactions.requireCurrent()) {
                    var before = lockDueRelation(candidate, effectiveDate, invocation, binding, false);
                    if (before == null) return null;
                    long revision = Math.incrementExact(before.revision());
                    var sources = new java.util.ArrayList<ExpirationArchiveSource>(3);
                    sources.add(new ExpirationArchiveSource(invocation, before, false, RELATION_REVISION_SOURCE, revision));
                    sources.add(new ExpirationArchiveSource(invocation, before, true, RELATION_REVISION_SOURCE, revision));
                    if (!versionedRepository.lockActiveAssignments(before.id()).isEmpty()) {
                        sources.add(new ExpirationArchiveSource(invocation, before, true, ASSIGNMENT_BY_RELATION_REVISION_SOURCE, revision));
                    }
                    return new ExpirationAuditPlan(before, List.copyOf(sources));
                }
            });
            if (plan == null) return false;
            if (archivePrefetcher == null) throw new IllegalStateException("跨企业到期审计归档读取未装配");
            var archives = plan.sources().stream().map(archivePrefetcher::prefetchCrossAuthorizationExpiration).toList();
            var completion = new AtomicInteger(TransactionSynchronization.STATUS_UNKNOWN);
            try {
                return Boolean.TRUE.equals(versionedTransactions.execute(versionedTransaction, status -> {
                    TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                        @Override public void afterCompletion(int status) { completion.set(status); }
                    });
                    try (var binding = versionedTransactions.requireCurrent()) {
                        return expireVersioned(candidate, effectiveDate, invocation, binding, plan, archives);
                    }
                }));
            } catch (ArchiveSnapshotChanged | ExpirationPlanChanged changed) {
                if (attempt == 3 || completion.get() != TransactionSynchronization.STATUS_ROLLED_BACK) throw changed;
            }
        }
    }

    private CrossTenantVersionedRepository.Relation lockDueRelation(CrossTenantVersionedRepository.ExpiryCandidate candidate,
        LocalDate effectiveDate, ExpirationInvocation invocation, com.fms.auth.PrimaryTransactionContexts.CurrentTransaction binding,
        boolean preparesNotification) {
        invocation.requireCurrent();
        lifecycleLocks.lockPairForExpiration(candidate.sourceCode(), candidate.targetCode());
        if (preparesNotification
            && !isDueRelation(candidate, effectiveDate, versionedRepository.findRelationHint(candidate.id()).orElse(null))) {
            return null;
        }
        var sourceAnchor = versionedDirectories.findDirectory(candidate.sourceCode());
        var targetAnchor = versionedDirectories.findDirectory(candidate.targetCode());
        if (sourceAnchor == null || sourceAnchor.getId() == null || sourceAnchor.getId() <= 0
            || targetAnchor == null || targetAnchor.getId() == null || targetAnchor.getId() <= 0) {
            throw new TenantLifecycleFenceException("跨企业到期双方身份不可核");
        }
        if (preparesNotification) {
            noticeService.prepareCrossAuthorizationClosureQualification(binding, versionedSessions,
                sourceAnchor.getId(), targetAnchor.getId());
        }
        var before = versionedRepository.lockRelation(candidate.id()).orElse(null);
        if (!isDueRelation(candidate, effectiveDate, before)) return null;
        if (sourceAnchor.getId() != before.sourceId() || targetAnchor.getId() != before.targetId()
            || !before.sourceCode().equals(sourceAnchor.getTenantCode()) || !before.targetCode().equals(targetAnchor.getTenantCode())) {
            throw new TenantLifecycleFenceException("跨企业到期锁后目录身份不可核");
        }
        return before;
    }

    private static boolean isDueRelation(CrossTenantVersionedRepository.ExpiryCandidate candidate, LocalDate effectiveDate,
        CrossTenantVersionedRepository.Relation relation) {
        if (relation == null) return false;
        if (!candidate.sourceCode().equals(relation.sourceCode()) || !candidate.targetCode().equals(relation.targetCode())) {
            throw new TenantLifecycleFenceException("跨企业到期关系身份已变化");
        }
        return "ACTIVE".equals(relation.status()) && relation.until().isBefore(effectiveDate);
    }

    private boolean expireVersioned(CrossTenantVersionedRepository.ExpiryCandidate candidate, LocalDate effectiveDate,
        ExpirationInvocation invocation, com.fms.auth.PrimaryTransactionContexts.CurrentTransaction binding,
        ExpirationAuditPlan plan, List<TenantBusinessArchive> archives) {
        var before = lockDueRelation(candidate, effectiveDate, invocation, binding, true);
        if (before == null) return false;
        requireSamePair(plan.before(), before);
        var original = versionedRepository.lockActiveAssignments(before.id());
        if (before.revision() != plan.before().revision() || archives.size() != (original.isEmpty() ? 2 : 3)) {
            throw new ExpirationPlanChanged();
        }
        var now = java.time.OffsetDateTime.now(java.time.ZoneId.of("Asia/Shanghai"));
        var after = versionedRepository.updateRelation(before, before.packages(), before.version(), before.until(),
            before.description(), "EXPIRED", now.toLocalDateTime().toString());
        var removed = original.stream().map(versionedRepository::removeAssignment).toList();
        var intents = closeAuditIntents(before, after, null, original, removed, invocation);
        auditService.recordCrossAuthorizationExpirations(intents, archives, references -> {
            if (!removed.isEmpty()) {
                for (var assignment : removed) versionedRepository.appendAssignmentRevision(assignment,
                    "AUTHORIZATION_EXPIRED", null, now.toString(), references.get(2));
            }
            noticeService.persistCrossAuthorizationClosure(new NoticeInvocation(after, null));
        });
        return true;
    }

    private record ExpirationAuditPlan(CrossTenantVersionedRepository.Relation before, List<ExpirationArchiveSource> sources) { }

    private static final class ExpirationPlanChanged extends TenantLifecycleFenceException {
        private ExpirationPlanChanged() { super("待审计的到期授权或分配范围已变化"); }
    }

    /** 原定时任务在锁内核实真实到期关系后签发的归档来源。 */
    @com.fasterxml.jackson.annotation.JsonIgnoreType
    public static final class ExpirationArchiveSource {
        private final ExpirationInvocation invocation;
        private final long tenantId;
        private final String tenantCode;
        private final AuditEventIdentity identity;

        private ExpirationArchiveSource(ExpirationInvocation invocation, CrossTenantVersionedRepository.Relation relation,
            boolean target, String namespace, long revision) {
            this.invocation = invocation;
            this.tenantId = target ? relation.targetId() : relation.sourceId();
            this.tenantCode = target ? relation.targetCode() : relation.sourceCode();
            this.identity = new AuditEventIdentity(namespace, relation.id() + "/" + revision, null);
            requireCurrent();
        }

        public void requireCurrent() { invocation.requireCurrent(); }
        public void requireInvocation(ExpirationInvocation current) {
            requireCurrent();
            if (current != invocation) throw new TenantLifecycleFenceException("跨企业到期归档与原任务不一致");
        }
        public long tenantId() { requireCurrent(); return tenantId; }
        public String tenantCode() { requireCurrent(); return tenantCode; }
        public AuditEventIdentity identity() { requireCurrent(); return identity; }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public CrossTenantAuthorizationResponse update(long authorizationId, CrossTenantAuthorizationUpdateRequest request) {
        permissionService.require("cross:manage");
        rejectApproval(request.permissions());
        CrossTenantAuthorization authorization = repository.findById(authorizationId)
            .orElseThrow(() -> new BusinessException(4405, "授权不存在", HttpStatus.NOT_FOUND));
        if (!authorization.sourceTenantCode().equals(permissionService.currentPrincipal().tenantCode())) {
            throw new BusinessException(4411, "仅授权企业可编辑授权", HttpStatus.FORBIDDEN);
        }
        if (authorization.status() == CrossTenantAuthorizationStatus.REVOKED) {
            throw new BusinessException(4415, "已撤销授权不可编辑", HttpStatus.BAD_REQUEST);
        }
        lockPair(authorization.sourceTenantCode(), authorization.targetTenantCode());
        authorization = reloadCurrentAfterPairLock(authorization);
        if (!authorization.sourceTenantCode().equals(permissionService.currentPrincipal().tenantCode())) {
            throw new BusinessException(4411, "仅授权企业可编辑授权", HttpStatus.FORBIDDEN);
        }
        if (authorization.status() == CrossTenantAuthorizationStatus.REVOKED) {
            throw new BusinessException(4415, "已撤销授权不可编辑", HttpStatus.BAD_REQUEST);
        }
        if (request.permissions() == null || request.permissions().isEmpty()) {
            throw new BusinessException(4403, "请至少选择一种权限类型", HttpStatus.BAD_REQUEST);
        }
        CrossTenantBusinessScope.requireAvailable(tenantService, authorization.sourceTenantCode(), request.permissions());
        if (request.validUntil().isBefore(authorization.validFrom())) {
            throw new BusinessException(4403, "授权有效期不合法", HttpStatus.BAD_REQUEST);
        }
        CrossTenantAuthorization updated = repository.save(authorization.withUpdatedValues(
            request.permissions(), request.validUntil(), request.description(), LocalDateTime.now()
        ));
        auditService.recordCrossAuthorizationSuccess(new AuditIntent(AuditAction.UPDATE,
            AuditActorRole.SOURCE_HOME, authorization.sourceTenantCode(), authorization.sourceTenantCode(),
            authorization.targetTenantCode(), authorizationId, "编辑跨企业授权", authorizationSnapshot(authorization),
            authorizationSnapshot(updated), null));
        return toResponse(updated);
    }

    public List<CrossTenantAuthorizationResponse> outgoing() {
        permissionService.require("cross:manage");
        String tenantCode = permissionService.currentPrincipal().tenantCode();
        return repository.findBySource(tenantCode).stream().map(this::toResponse).toList();
    }

    public List<CrossTenantAuthorizationResponse> incoming() {
        var principal = permissionService.currentPrincipal();
        String tenantCode = principal.tenantCode();
        List<CrossTenantAuthorization> received = repository.findByTarget(tenantCode);
        if (principal.permissions().contains("cross:assign")) {
            return received.stream().map(this::toResponse).toList();
        }
        return received.stream()
            .map(item -> repository.findCurrentById(item.id())
                .filter(current -> current.sourceTenantCode().equals(item.sourceTenantCode()))
                .filter(current -> current.targetTenantCode().equals(item.targetTenantCode()))
                .filter(current -> current.targetTenantCode().equals(tenantCode))
                .filter(current -> current.isEffectiveOn(LocalDate.now(BUSINESS_ZONE)))
                .map(current -> {
                    Set<CrossTenantPermission> permissions = effectivePermissions(current, principal.userId());
                    return permissions.isEmpty() ? null : toResponse(current, permissions, tenantCode);
                })
                .orElse(null))
            .filter(java.util.Objects::nonNull)
            .toList();
    }

    /** 查看授权详情只对关系双方开放，并且必须具备授权管理或用户分配权限。 */
    public CrossTenantAuthorizationResponse detail(long authorizationId) {
        var principal = permissionService.currentPrincipal();
        requireAnyManagementPermission(principal.tenantCode());
        CrossTenantAuthorization authorization = repository.findById(authorizationId)
            .orElseThrow(() -> new BusinessException(4405, "授权不存在", HttpStatus.NOT_FOUND));
        if (!authorization.sourceTenantCode().equals(principal.tenantCode())
            && !authorization.targetTenantCode().equals(principal.tenantCode())) {
            throw new BusinessException(4416, "仅授权双方企业可查看授权详情", HttpStatus.FORBIDDEN);
        }
        return toResponse(authorization, authorization.permissions(), principal.tenantCode());
    }

    public boolean hasEffectivePermission(
        String sourceTenantCode,
        String targetTenantCode,
        long userId,
        CrossTenantPermission permission
    ) {
        return repository.findBySourceAndTarget(sourceTenantCode, targetTenantCode).stream()
            .filter(item -> item.isEffectiveOn(LocalDate.now(BUSINESS_ZONE)))
            .anyMatch(item -> effectivePermissions(item, userId).contains(permission));
    }

    public boolean hasEffectiveAssignment(long authorizationId, long userId, String sourceTenantCode, String targetTenantCode) {
        return repository.findCurrentById(authorizationId)
            .filter(item -> item.sourceTenantCode().equals(sourceTenantCode))
            .filter(item -> item.targetTenantCode().equals(targetTenantCode))
            .filter(item -> item.isEffectiveOn(LocalDate.now(BUSINESS_ZONE)))
            .map(item -> !effectivePermissions(item, userId).isEmpty())
            .orElse(false);
    }

    /** 令牌过滤和物理表路由共用当前授权检查，不能沿用令牌中的旧权限。 */
    public boolean hasEffectiveApplicationPermission(String sourceTenantCode, String targetTenantCode,
        long userId, String applicationPermission) {
        CrossTenantPermission required = switch (applicationPermission) {
            case "ledger:view", "report:view", "cross:query" -> CrossTenantPermission.QUERY;
            case "voucher:view", "voucher:review" -> CrossTenantPermission.REVIEW;
            case "audit:view", "cross:audit" -> CrossTenantPermission.AUDIT;
            default -> null;
        };
        return required != null && hasEffectivePermission(sourceTenantCode, targetTenantCode, userId, required);
    }

    public record VersionedSwitchContext(long authorizationId, String sourceTenantId, String sourceTenantCode,
        String targetTenantCode, long userId, List<String> actions, String accessToken, java.time.Instant expiresAt) {
        public VersionedSwitchContext { actions = List.copyOf(actions); }
        @Override public String toString() { return "VersionedSwitchContext[会话事实已隐藏]"; }
    }

    public record VersionedSwitchTarget(String authorizationId, String targetTenantId, String targetName,
        String targetCode, List<String> permissions) { }
    public record VersionedSwitchTargetPage(List<VersionedSwitchTarget> records, String total, int page, int pageSize) { }
    private record SwitchTargetCandidate(CrossTenantVersionedRepository.Relation relation,
        CrossTenantVersionedRepository.Assignment assignment, SwitchSource source, String targetName) { }

    /** 本人真实分配形成切换候选；不要求管理或分配权限。 */
    public VersionedSwitchTargetPage versionedSwitchTargets(int page, int pageSize) {
        if (page < 1 || pageSize < 1 || pageSize > 100) throw new BusinessException(90130001, "分页参数无效", HttpStatus.BAD_REQUEST);
        if (versionedRepository == null || versionedTransactions == null || versionedTransaction == null
            || versionedSessions == null || versionedDirectories == null || versionedLifecycle == null
            || versionedAvailability == null || switchIdentityServices == null) throw new IllegalStateException("切换候选来源未装配");
        return versionedTransactions.execute(versionedTransaction, status -> {
            try (var binding = versionedTransactions.requireCurrent()) {
                var principal = permissionService.currentPrincipal();
                if (principal == null || principal.isCrossTenant() || principal.userId() <= 0 || principal.homeTenantCode() == null
                    || "system".equalsIgnoreCase(principal.homeTenantCode())
                    || !principal.homeTenantCode().equals(principal.tenantCode())) throw versionedForbidden();
                String homeCode = principal.homeTenantCode();
                var homeHint = versionedDirectories.findDirectory(homeCode);
                if (homeHint == null || homeHint.getId() == null || homeHint.getId() <= 0
                    || !homeCode.equals(homeHint.getTenantCode()) || !"enabled".equals(homeHint.getStatus())) {
                    throw new TenantLifecycleFenceException("切换候选本人企业身份不可核");
                }
                var hints = versionedRepository.findSwitchHints(homeHint.getId(), principal.userId());
                var relevant = hints.stream().filter(item -> "ACTIVE".equals(item.status())
                    && "ACTIVE".equals(item.assignmentState())).toList();
                var codes = new java.util.TreeSet<String>();
                codes.add(homeCode);
                for (var hint : relevant) {
                    if (hint.targetId() != homeHint.getId() || !homeCode.equals(hint.targetCode())) {
                        throw new TenantLifecycleFenceException("切换候选归属不一致");
                    }
                    TenantCodeValidator.requireValid(hint.sourceCode());
                    codes.add(hint.sourceCode());
                }
                var states = new java.util.HashMap<String, com.fms.tenant.TenantLifecycleFenceState>();
                var directories = new java.util.HashMap<String, com.fms.tenant.TenantDirectoryRow>();
                for (String code : codes) {
                    var state = versionedLifecycle.lockForShare(code);
                    var directory = versionedDirectories.findDirectory(code);
                    if (state == null || directory == null || directory.getId() == null || directory.getId() <= 0
                        || directory.getTenantName() == null
                        || !code.equals(state.tenantCode()) || !code.equals(directory.getTenantCode())
                        || state.tenantId() != directory.getId() || state.status() == null
                        || !state.status().name().equals(directory.getStatus())) {
                        throw new TenantLifecycleFenceException("切换候选生命周期或目录不可核");
                    }
                    states.put(code, state); directories.put(code, directory);
                }
                var home = directories.get(homeCode);
                if (home == null || !homeHint.getId().equals(home.getId())
                    || states.get(homeCode).status() != com.fms.tenant.TenantStatus.enabled) {
                    throw new TenantLifecycleFenceException("切换候选本人企业已变化");
                }
                var identity = new SwitchTargetsHomeLifecycleProof(binding, versionedSessions, principal, home.getId(), homeCode);
                var auth = switchIdentityServices.getIfAvailable();
                if (auth == null) throw new IllegalStateException("切换候选认证来源未装配");
                auth.requireCurrentSwitchTargetsPublicIdentity(binding, versionedSessions, identity);
                if (!hints.equals(versionedRepository.findSwitchHints(home.getId(), principal.userId()))) {
                    throw new TenantLifecycleFenceException("切换候选关系在锁定期间发生变化");
                }
                LocalDate today = LocalDate.now(java.time.ZoneId.of("Asia/Shanghai"));
                var candidates = new java.util.ArrayList<SwitchTargetCandidate>();
                for (var hint : relevant) {
                    var directory = directories.get(hint.sourceCode());
                    var sourceState = states.get(hint.sourceCode());
                    if (directory == null || directory.getId() != hint.sourceId()) {
                        throw new TenantLifecycleFenceException("切换候选目标身份已变化");
                    }
                    if (sourceState.status() != com.fms.tenant.TenantStatus.enabled
                        || today.isBefore(hint.from()) || today.isAfter(hint.until())) continue;
                    var relation = versionedRepository.readRelationForSwitch(hint.id())
                        .orElseThrow(() -> new TenantLifecycleFenceException("切换候选关系已消失"));
                    var assignment = versionedRepository.readAssignmentForSwitch(hint.id(), principal.userId())
                        .orElseThrow(() -> new TenantLifecycleFenceException("切换候选分配已消失"));
                    if (relation.sourceId() != hint.sourceId() || relation.targetId() != hint.targetId()
                        || !relation.sourceCode().equals(hint.sourceCode()) || !relation.targetCode().equals(hint.targetCode())
                        || !relation.status().equals(hint.status()) || !relation.from().equals(hint.from())
                        || !relation.until().equals(hint.until()) || !assignment.state().equals(hint.assignmentState())) {
                        throw new TenantLifecycleFenceException("切换候选关系或分配已变化");
                    }
                    var homeProof = new SwitchHomeLifecycleProof(binding, versionedSessions, principal,
                        home.getId(), homeCode, directory.getId(), hint.sourceCode());
                    var source = new SwitchSource(homeProof, binding, versionedSessions, principal,
                        versionedRepository, relation, assignment);
                    candidates.add(new SwitchTargetCandidate(relation, assignment, source, directory.getTenantName()));
                }
                candidates.sort(java.util.Comparator.comparing((SwitchTargetCandidate item) -> item.relation().sourceCode())
                    .thenComparingLong(item -> item.relation().id()));
                var all = new java.util.ArrayList<VersionedSwitchTarget>();
                var decisions = new java.util.HashMap<Long, List<String>>();
                all.add(new VersionedSwitchTarget(null, Long.toString(home.getId()), home.getTenantName(), homeCode, List.of()));
                for (var candidate : candidates) {
                    var current = currentSwitchActions(candidate.source(), candidate.relation().version(), candidate.assignment().version(), binding);
                    decisions.put(candidate.relation().id(), current);
                    if (current.isEmpty()) continue;
                    var packages = candidate.assignment().packages().stream().filter(item -> {
                        var common = new java.util.HashSet<>(CrossTenantPackageCatalog.packageActions(candidate.relation().version(), item));
                        common.retainAll(CrossTenantPackageCatalog.packageActions(candidate.assignment().version(), item));
                        return common.stream().map(com.fms.auth.CrossTenantActionCode::code).anyMatch(current::contains);
                    }).map(Enum::name).sorted().toList();
                    if (!packages.isEmpty()) all.add(new VersionedSwitchTarget(Long.toString(candidate.relation().id()),
                        Long.toString(candidate.relation().sourceId()), candidate.targetName(), candidate.relation().sourceCode(), packages));
                }
                if (!today.equals(LocalDate.now(java.time.ZoneId.of("Asia/Shanghai")))) {
                    throw new TenantLifecycleFenceException("切换候选业务日期已变化");
                }
                auth.requireCurrentSwitchTargetsPublicIdentity(binding, versionedSessions, identity);
                for (var candidate : candidates) {
                    candidate.source().requireCurrent(binding, versionedSessions);
                    if (!decisions.get(candidate.relation().id()).equals(currentSwitchActions(candidate.source(),
                            candidate.relation().version(), candidate.assignment().version(), binding))) {
                        throw new TenantLifecycleFenceException("切换候选目标开放事实已变化");
                    }
                }
                long offset = Math.multiplyExact((long) page - 1, (long) pageSize);
                int from = (int) Math.min(offset, all.size()), until = Math.min(from + pageSize, all.size());
                return new VersionedSwitchTargetPage(List.copyOf(all.subList(from, until)), Integer.toString(all.size()), page, pageSize);
            }
        });
    }

    /** 切换只签发已核本人分配下当前真实开放动作；业务入口仍各自重核。 */
    public VersionedSwitchContext switchVersioned(String authorizationId, String requestedTargetTenantId) {
        long id = positiveIdentifier(authorizationId);
        Long requestedTarget = requestedTargetTenantId == null ? null : positiveIdentifier(requestedTargetTenantId);
        if (versionedRepository == null || versionedTransactions == null || versionedTransaction == null
            || versionedSessions == null || versionedDirectories == null || versionedLifecycle == null
            || lifecycleLocks == null || switchIdentityServices == null || switchTokens == null || versionedAvailability == null) {
            throw new IllegalStateException("跨企业切换来源未装配");
        }
        return versionedTransactions.execute(versionedTransaction, status -> {
            try (var binding = versionedTransactions.requireCurrent()) {
                var principal = permissionService.currentPrincipal();
                if (principal == null || principal.isCrossTenant() || principal.homeTenantCode() == null
                    || !principal.homeTenantCode().equals(principal.tenantCode())) throw versionedForbidden();
                var hint = versionedRepository.findRelationHint(id)
                    .orElseThrow(() -> new BusinessException(90130003, "授权不存在", HttpStatus.NOT_FOUND));
                if (!principal.homeTenantCode().equals(hint.targetCode())
                    || requestedTarget != null && requestedTarget.longValue() != hint.sourceId()) throw versionedForbidden();
                lifecycleLocks.lockPairForRead(hint.sourceCode(), hint.targetCode());
                var locked = new java.util.HashMap<String, com.fms.tenant.TenantLifecycleFenceState>();
                for (String code : List.of(hint.sourceCode(), hint.targetCode()).stream().sorted().toList()) {
                    locked.put(code, versionedLifecycle.lockForShare(code));
                }
                var source = versionedDirectories.findDirectory(hint.sourceCode());
                var home = versionedDirectories.findDirectory(hint.targetCode());
                if (source == null || home == null || source.getId() == null || home.getId() == null
                    || source.getId() != hint.sourceId() || home.getId() != hint.targetId()
                    || !"enabled".equals(source.getStatus()) || !"enabled".equals(home.getStatus())
                    || locked.get(hint.sourceCode()) == null || locked.get(hint.targetCode()) == null
                    || locked.get(hint.sourceCode()).tenantId() != hint.sourceId()
                    || locked.get(hint.targetCode()).tenantId() != hint.targetId()
                    || locked.get(hint.sourceCode()).status() != com.fms.tenant.TenantStatus.enabled
                    || locked.get(hint.targetCode()).status() != com.fms.tenant.TenantStatus.enabled) {
                    throw new TenantLifecycleFenceException("跨企业切换生命周期身份不可核");
                }
                var homeProof = new SwitchHomeLifecycleProof(binding, versionedSessions, principal,
                    home.getId(), home.getTenantCode(), source.getId(), source.getTenantCode());
                var auth = switchIdentityServices.getIfAvailable();
                if (auth == null) throw new IllegalStateException("跨企业切换认证来源未装配");
                auth.requireCurrentSwitchPublicIdentity(binding, versionedSessions, homeProof);
                var relation = versionedRepository.readRelationForSwitch(id)
                    .orElseThrow(() -> new BusinessException(90130003, "授权不存在", HttpStatus.NOT_FOUND));
                if (relation.sourceId() != hint.sourceId() || relation.targetId() != hint.targetId()
                    || !relation.sourceCode().equals(hint.sourceCode()) || !relation.targetCode().equals(hint.targetCode())) {
                    throw new TenantLifecycleFenceException("跨企业切换关系目标已变化");
                }
                var assignment = versionedRepository.readAssignmentForSwitch(id, principal.userId())
                    .orElseThrow(CrossTenantAuthorizationService::versionedForbidden);
                LocalDate today = LocalDate.now(java.time.ZoneId.of("Asia/Shanghai"));
                if (!"ACTIVE".equals(relation.status()) || !"ACTIVE".equals(assignment.state())
                    || today.isBefore(relation.from()) || today.isAfter(relation.until())) throw versionedForbidden();
                var scope = new SwitchSource(homeProof, binding, versionedSessions, principal, versionedRepository, relation, assignment);
                var available = currentSwitchActions(scope, relation.version(), assignment.version(), binding);
                if (available.isEmpty()) throw new BusinessException(90130005, "当前授权没有开放的目标动作", HttpStatus.CONFLICT);
                auth.requireCurrentSwitchPublicIdentity(binding, versionedSessions, homeProof);
                scope.requireCurrent(binding, versionedSessions);
                if (!available.equals(currentSwitchActions(scope, relation.version(), assignment.version(), binding))) {
                    throw new TenantLifecycleFenceException("跨企业切换目标可用性已变化");
                }
                var pair = switchTokens.issueCrossTenantAccess(principal.userId(), principal.username(),
                    relation.sourceCode(), relation.targetCode(), id, available);
                java.time.Instant expiresAt;
                if ("password-session".equals(principal.authenticationSource())) {
                    expiresAt = switchTokens.parseCrossPasswordTicket(pair.accessToken()).expiresAt();
                } else if ("wecom-session".equals(principal.authenticationSource())) {
                    expiresAt = switchTokens.parseCrossWecomTicket(pair.accessToken()).expiresAt();
                } else {
                    throw new TenantLifecycleFenceException("跨企业切换认证来源不可核");
                }
                if (pair.accessToken() == null || pair.accessToken().isBlank() || expiresAt == null
                    || !java.time.Instant.now().isBefore(expiresAt)) {
                    throw new TenantLifecycleFenceException("跨企业切换会话结果不可核");
                }
                ObjectNode snapshot = AUDIT_JSON.createObjectNode().put("authorizationId", Long.toString(id))
                    .put("operatorUserId", Long.toString(principal.userId()))
                    .put("permissionSemanticsVersion", relation.version())
                    .put("assignedPermissionSemanticsVersion", assignment.version());
                var actions = snapshot.putArray("currentActions"); available.forEach(actions::add);
                auditService.recordCrossAuthorizationSuccess(new AuditIntent(AuditAction.SWITCH, AuditActorRole.TARGET_HOME,
                    relation.sourceCode(), relation.sourceCode(), relation.targetCode(), id, "切换跨企业视图",
                    emptySnapshot(), snapshot.toString(), null));
                return new VersionedSwitchContext(id, Long.toString(relation.sourceId()), relation.sourceCode(),
                    relation.targetCode(), principal.userId(), available, pair.accessToken(), expiresAt);
            }
        });
    }

    /** 在原主事务重核跨企主体的本人会话，提交后才交付本企访问凭据。 */
    public com.fms.auth.AuthService.HomeReturn returnToHomeVersioned() {
        if (versionedTransactions == null || versionedTransaction == null || versionedSessions == null
            || versionedDirectories == null || versionedLifecycle == null
            || switchIdentityServices == null) throw new IllegalStateException("返回本企来源未装配");
        return versionedTransactions.execute(versionedTransaction, status -> {
            try (var binding = versionedTransactions.requireCurrent()) {
                var principal = permissionService.currentPrincipal();
                if (principal == null || !principal.isCrossTenant() || principal.crossAuthorizationId() == null
                    || principal.crossAuthorizationId() <= 0 || principal.homeTenantCode() == null
                    || principal.tenantCode() == null || principal.homeTenantCode().equals(principal.tenantCode())) {
                    throw versionedForbidden();
                }
                String sourceCode = principal.tenantCode(), homeCode = principal.homeTenantCode();
                com.fms.tenant.TenantCodeValidator.requireValid(homeCode);
                var lifecycle = versionedLifecycle.lockForShare(homeCode);
                var home = versionedDirectories.findDirectory(homeCode);
                if (home == null || home.getId() == null || home.getId() <= 0
                    || !homeCode.equals(home.getTenantCode()) || !"enabled".equals(home.getStatus())
                    || lifecycle == null || !homeCode.equals(lifecycle.tenantCode())
                    || lifecycle.tenantId() != home.getId()
                    || lifecycle.status() != com.fms.tenant.TenantStatus.enabled) {
                    throw new TenantLifecycleFenceException("返回本企生命周期身份不可核");
                }
                var proof = new ReturnHomeLifecycleProof(binding, versionedSessions, principal,
                    home.getId(), homeCode, sourceCode);
                var auth = switchIdentityServices.getIfAvailable();
                if (auth == null) throw new IllegalStateException("返回本企认证来源未装配");
                var result = auth.returnToHome(binding, versionedSessions, proof);
                if (result.tenantId() != home.getId() || !homeCode.equals(result.tenantCode())
                    || proof.requireHome(binding, versionedSessions, principal) != home.getId()) {
                    throw new TenantLifecycleFenceException("返回本企会话结果不可核");
                }
                binding.assertBound(versionedSessions.getConnection());
                return result;
            }
        });
    }
    private List<String> currentSwitchActions(SwitchSource source, String relationshipVersion, String memberVersion,
            com.fms.auth.PrimaryTransactionContexts.CurrentTransaction binding) {
        var result = new java.util.TreeSet<String>();
        boolean unknown = false;
        for (var action : source.actions) {
            var module = com.fms.tenant.TenantModuleAvailability.readForCrossSwitch(source, action, binding, versionedSessions);
            if (!module.enabledFor(source.tenantId(binding, versionedSessions), source.tenantCode(binding, versionedSessions),
                    action.moduleCode(), binding, versionedSessions.getConnection())) continue;
            var opening = versionedAvailability.openingForVersions(action, module, binding, relationshipVersion, memberVersion);
            if (opening == com.fms.auth.CurrentActionAvailabilityReader.Opening.OPEN) result.add(action.code());
            else if (opening == com.fms.auth.CurrentActionAvailabilityReader.Opening.UNKNOWN) unknown = true;
        }
        if (result.isEmpty() && unknown) throw new BusinessException(90130006, "切换目标当前开放事实不可核", HttpStatus.SERVICE_UNAVAILABLE);
        return List.copyOf(result);
    }
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public CrossTenantSwitchContext switchContext(long authorizationId) {
        var principal = permissionService.currentPrincipal();
        if (principal.isCrossTenant()) {
            throw new BusinessException(4412, "不可在跨企业视图内再次切换企业", HttpStatus.FORBIDDEN);
        }
        CrossTenantAuthorization authorization = repository.findCurrentById(authorizationId)
            .orElseThrow(() -> new BusinessException(4405, "授权不存在", HttpStatus.NOT_FOUND));
        if (!authorization.targetTenantCode().equals(principal.tenantCode())) {
            throw new BusinessException(4413, "仅被授权企业用户可切换", HttpStatus.FORBIDDEN);
        }
        lockPairForRead(authorization.sourceTenantCode(), authorization.targetTenantCode());
        authorization = reloadCurrentAfterPairLock(authorization);
        if (!authorization.targetTenantCode().equals(principal.tenantCode())) {
            throw new BusinessException(4413, "仅被授权企业用户可切换", HttpStatus.FORBIDDEN);
        }
        Set<CrossTenantPermission> permissions = effectivePermissions(authorization, principal.userId());
        if (!authorization.isEffectiveOn(LocalDate.now(BUSINESS_ZONE)) || permissions.isEmpty()) {
            throw new BusinessException(4414, "跨企业授权未生效或未分配给当前用户", HttpStatus.FORBIDDEN);
        }
        auditService.recordCrossAuthorizationSuccess(new AuditIntent(AuditAction.SWITCH,
            AuditActorRole.TARGET_HOME, authorization.sourceTenantCode(), authorization.sourceTenantCode(),
            authorization.targetTenantCode(), authorizationId, "切换跨企业视图", emptySnapshot(),
            switchSnapshot(authorization, principal.userId(), permissions), null));
        return new CrossTenantSwitchContext(
            authorizationId, authorization.sourceTenantCode(), authorization.targetTenantCode(), principal.userId(), permissions
        );
    }

    public String currentUsername() {
        return permissionService.currentPrincipal().username();
    }

    private CrossTenantAuthorizationResponse toResponse(CrossTenantAuthorization authorization) {
        return toResponse(authorization, authorization.permissions(), permissionService.currentPrincipal().tenantCode());
    }

    private CrossTenantAuthorizationResponse toResponse(
        CrossTenantAuthorization authorization, Set<CrossTenantPermission> permissions, String currentTenantCode
    ) {
        CrossTenantAuthorizationStatus status = displayStatus(authorization);
        return new CrossTenantAuthorizationResponse(
            authorization.id(),
            "AUTH-" + authorization.id(),
            authorization.sourceTenantCode(),
            tenantName(authorization.sourceTenantCode()),
            authorization.targetTenantCode(),
            tenantName(authorization.targetTenantCode()),
            authorization.sourceTenantCode().equals(currentTenantCode) ? "ISSUED" : "RECEIVED",
            Set.copyOf(permissions),
            CrossTenantPermissionScopes.all(),
            authorization.validFrom(),
            authorization.validUntil(),
            authorization.description(),
            status,
            CrossTenantPermissionScopes.statusReason(status),
            authorization.createTime(),
            authorization.updateTime()
        );
    }

    private void requireAnyManagementPermission(String tenantCode) {
        var permissions = permissionService.currentPrincipal().permissions();
        if (!permissions.contains("cross:manage") && !permissions.contains("cross:assign")) {
            auditService.recordCrossAuthorizationDetailDenied();
            throw new BusinessException(3001, "无操作权限", HttpStatus.FORBIDDEN);
        }
    }

    private String tenantName(String tenantCode) {
        if (tenantService == null) {
            return tenantCode;
        }
        try {
            TenantDirectoryInfo tenant = tenantService.directoryInfo(tenantCode);
            return tenant.tenantName() == null || tenant.tenantName().isBlank() ? tenantCode : tenant.tenantName();
        } catch (BusinessException ignored) {
            return tenantCode;
        }
    }

    private void rejectApproval(Set<CrossTenantPermission> permissions) {
        if (permissions != null && permissions.contains(CrossTenantPermission.APPROVE)) {
            throw new BusinessException(4417, "审批权限包当前 1.0 不可分配", HttpStatus.BAD_REQUEST);
        }
    }

    /**
     * 授权方缩减公司级权限后，旧的用户分配不得继续扩大跨企业访问范围。
     */
    private Set<CrossTenantPermission> effectivePermissions(CrossTenantAuthorization authorization, long userId) {
        Set<CrossTenantPermission> assigned = repository.findUserPermissions(authorization.id(), userId).stream()
            .filter(permission -> permission != CrossTenantPermission.APPROVE)
            .filter(authorization.permissions()::contains)
            .collect(java.util.stream.Collectors.toUnmodifiableSet());
        return CrossTenantBusinessScope.filterAvailable(tenantService, authorization.sourceTenantCode(), assigned);
    }

    /** 授权撤销后，被授权企业的启用公司管理员需要立即收到站内通知。 */
    private void publishRevocationNotices(CrossTenantAuthorization authorization) {
        if (noticeService == null) {
            return;
        }
        NoticeInvocation invocation = new NoticeInvocation(authorization, false);
        requireTargetUsers().findCompanyAdminRecipientIds(authorization).forEach(userId -> noticeService.publishCrossAuthorizationNotice(
                invocation, userId,
                "cross-authorization:" + authorization.id() + ":revoked:" + authorization.updateTime(),
                NoticeType.CROSS_AUTHORIZATION_REVOKED, "跨企业授权已撤销",
                "企业 " + authorization.sourceTenantCode() + " 已撤销对本企业的跨企业授权。", "/cross-authorizations"
            ));
    }

    private CrossTenantAuthorization expire(CrossTenantAuthorization authorization, LocalDate effectiveDate,
        ExpirationInvocation invocation, List<AuditIntent> auditIntents) {
        lockPair(authorization.sourceTenantCode(), authorization.targetTenantCode());
        authorization = reloadCurrentAfterPairLock(authorization);
        if (authorization.status() != CrossTenantAuthorizationStatus.ACTIVE
            || !authorization.validUntil().isBefore(effectiveDate)) {
            return null;
        }
        CrossTenantAuthorization expired = repository.save(
            authorization.withStatus(CrossTenantAuthorizationStatus.EXPIRED, LocalDateTime.now())
        );
        auditIntents.add(new AuditIntent(AuditAction.EXPIRE,
            AuditActorRole.SYSTEM_TASK, authorization.sourceTenantCode(), authorization.sourceTenantCode(),
            authorization.targetTenantCode(), authorization.id(), "跨企业授权到期", authorizationSnapshot(authorization),
            authorizationSnapshot(expired), invocation));
        publishExpirationNotices(expired);
        return expired;
    }

    private void publishExpirationNotices(CrossTenantAuthorization authorization) {
        if (noticeService == null) {
            return;
        }
        NoticeInvocation invocation = new NoticeInvocation(authorization, true);
        requireTargetUsers().findCompanyAdminRecipientIds(authorization).forEach(userId -> noticeService.publishCrossAuthorizationNotice(
                invocation, userId,
                "cross-authorization:" + authorization.id() + ":expired",
                NoticeType.CROSS_AUTHORIZATION_EXPIRED, "跨企业授权已过期",
                "企业 " + authorization.sourceTenantCode() + " 对本企业的跨企业授权已于 " + authorization.validUntil() + " 到期。",
                "/cross-authorizations"
            ));
    }

    private void lockPair(String sourceTenantCode, String targetTenantCode) {
        if (lifecycleLocks != null) {
            lifecycleLocks.lockPairForWrite(sourceTenantCode, targetTenantCode);
        }
    }

    private CrossTenantTargetUserReader requireTargetUsers() {
        if (targetUsers == null) throw new TenantLifecycleFenceException("跨企业目标用户事实读取器未配置");
        return targetUsers;
    }

    /** 13管理写锁内已核的A权限/包范围，只供01/02核发布与模块。 */
    @com.fasterxml.jackson.annotation.JsonIgnoreType
    public static final class ManagementSource {
        private final com.fms.auth.PrimaryTransactionContexts.CurrentTransaction transaction;
        private final org.mybatis.spring.SqlSessionTemplate sessions;
        private final com.fms.auth.CurrentTenantEffectivePermissionsReader permissions;
        private final com.fms.auth.CurrentTenantEffectivePermissionsReader.CurrentHomePermissions initial;
        private final com.fms.security.JwtUserPrincipal principal;
        private final org.springframework.security.core.context.SecurityContext context;
        private final org.springframework.security.core.Authentication authentication;
        private final Thread owner = Thread.currentThread();
        private final String tenantCode, actorHomeCode, requiredPermission, version;
        private final long tenantId;
        private final Set<com.fms.auth.CrossTenantActionCode> packageActions;

        private ManagementSource(com.fms.auth.PrimaryTransactionContexts.CurrentTransaction transaction,
                org.mybatis.spring.SqlSessionTemplate sessions,
                com.fms.auth.CurrentTenantEffectivePermissionsReader permissions,
                com.fms.auth.CurrentTenantEffectivePermissionsReader.CurrentHomePermissions initial,
                com.fms.security.JwtUserPrincipal principal, long tenantId, String tenantCode,
                String actorHomeCode, String requiredPermission, String version,
                Set<CrossTenantPackageCatalog.PermissionPackage> packages) {
            this.transaction = transaction; this.sessions = sessions; this.permissions = permissions; this.initial = initial;
            this.principal = principal; this.tenantId = tenantId; this.tenantCode = tenantCode;
            this.actorHomeCode = actorHomeCode; this.requiredPermission = requiredPermission; this.version = version;
            this.context = org.springframework.security.core.context.SecurityContextHolder.getContext();
            this.authentication = context.getAuthentication();
            var actions = new java.util.LinkedHashSet<com.fms.auth.CrossTenantActionCode>();
            for (var item : packages) actions.addAll(CrossTenantPackageCatalog.packageActions(version, item));
            this.packageActions = Set.copyOf(actions);
            requireCurrent(transaction, sessions);
        }
        public void requireCurrent(com.fms.auth.PrimaryTransactionContexts.CurrentTransaction consumer,
                org.mybatis.spring.SqlSessionTemplate expected) {
            if (owner != Thread.currentThread() || consumer != transaction || expected != sessions || tenantId <= 0
                || context != org.springframework.security.core.context.SecurityContextHolder.getContext()
                || context.getAuthentication() != authentication || authentication == null || !authentication.isAuthenticated()
                || authentication.getPrincipal() != principal || principal.isCrossTenant()
                || !Set.of("cross:manage", "cross:assign").contains(requiredPermission)
                || !actorHomeCode.equals(principal.tenantCode()) || !actorHomeCode.equals(principal.homeTenantCode())) {
                throw new TenantLifecycleFenceException("跨企业管理来源身份或事务不可核");
            }
            transaction.assertBound(sessions.getConnection());
            var now = permissions.readCurrentPrintHomePermissions(sessions);
            if (!initial.equals(now) || !Long.valueOf(principal.userId()).equals(now.userId())
                || !actorHomeCode.equals(now.homeTenantCode()) || !hasAllManagementScope(now, requiredPermission)) {
                throw new TenantLifecycleFenceException("跨企业管理当前权限已变化");
            }
            transaction.assertBound(sessions.getConnection());
        }
        public boolean permits(com.fms.auth.CrossTenantActionCode action,
                com.fms.auth.PrimaryTransactionContexts.CurrentTransaction consumer, org.mybatis.spring.SqlSessionTemplate expected) {
            requireCurrent(consumer, expected); return action != null && packageActions.contains(action);
        }
        public String tenantCode(com.fms.auth.PrimaryTransactionContexts.CurrentTransaction consumer,
                org.mybatis.spring.SqlSessionTemplate expected) { requireCurrent(consumer, expected); return tenantCode; }
        public long tenantId(com.fms.auth.PrimaryTransactionContexts.CurrentTransaction consumer,
                org.mybatis.spring.SqlSessionTemplate expected) { requireCurrent(consumer, expected); return tenantId; }
        public String version(com.fms.auth.PrimaryTransactionContexts.CurrentTransaction consumer,
                org.mybatis.spring.SqlSessionTemplate expected) { requireCurrent(consumer, expected); return version; }
    }
    /** 只在13管理入口锁定本人企业生命周期及目录后签发，不授予目标业务能力。 */
    @com.fasterxml.jackson.annotation.JsonIgnoreType
    public static final class ManagementHomeLifecycleProof {
        private final com.fms.auth.PrimaryTransactionContexts.CurrentTransaction transaction;
        private final org.mybatis.spring.SqlSessionTemplate sessions;
        private final com.fms.security.JwtUserPrincipal principal;
        private final org.springframework.security.core.context.SecurityContext context;
        private final org.springframework.security.core.Authentication authentication;
        private final Thread owner = Thread.currentThread();
        private final long homeId;
        private final String homeCode;

        private ManagementHomeLifecycleProof(com.fms.auth.PrimaryTransactionContexts.CurrentTransaction transaction,
                org.mybatis.spring.SqlSessionTemplate sessions, com.fms.security.JwtUserPrincipal principal,
                long homeId, String homeCode) {
            this.transaction = transaction; this.sessions = sessions; this.principal = principal;
            this.homeId = homeId; this.homeCode = homeCode;
            this.context = org.springframework.security.core.context.SecurityContextHolder.getContext();
            this.authentication = context.getAuthentication();
            requireHome(transaction, sessions, principal);
        }
        public long requireHome(com.fms.auth.PrimaryTransactionContexts.CurrentTransaction binding,
                org.mybatis.spring.SqlSessionTemplate expected, com.fms.security.JwtUserPrincipal current) {
            if (owner != Thread.currentThread() || binding != transaction || expected != sessions || current != principal
                || context != org.springframework.security.core.context.SecurityContextHolder.getContext()
                || context.getAuthentication() != authentication || authentication == null || !authentication.isAuthenticated()
                || authentication.getPrincipal() != principal || principal.isCrossTenant() || principal.userId() <= 0
                || homeId <= 0 || homeCode == null || !homeCode.equals(principal.homeTenantCode())
                || !homeCode.equals(principal.tenantCode())) {
                throw new TenantLifecycleFenceException("跨企业管理本人生命周期证明不可核");
            }
            transaction.assertBound(sessions.getConnection());
            return homeId;
        }
    }

    private void requireManagementIdentity(com.fms.auth.PrimaryTransactionContexts.CurrentTransaction binding,
            ManagementHomeLifecycleProof proof) {
        var auth = switchIdentityServices == null ? null : switchIdentityServices.getIfAvailable();
        if (auth == null) throw new IllegalStateException("跨企业管理认证来源未装配");
        auth.requireCurrentManagementPublicIdentity(binding, versionedSessions, proof);
    }

    /** 只供本人切换候选读取，不含管理动作或任何目标授权。 */
    @com.fasterxml.jackson.annotation.JsonIgnoreType
    public static final class SwitchTargetsHomeLifecycleProof {
        private final com.fms.auth.PrimaryTransactionContexts.CurrentTransaction transaction;
        private final org.mybatis.spring.SqlSessionTemplate sessions;
        private final com.fms.security.JwtUserPrincipal principal;
        private final org.springframework.security.core.context.SecurityContext context;
        private final org.springframework.security.core.Authentication authentication;
        private final Thread owner = Thread.currentThread();
        private final long homeId;
        private final String homeCode;
        private SwitchTargetsHomeLifecycleProof(com.fms.auth.PrimaryTransactionContexts.CurrentTransaction transaction,
                org.mybatis.spring.SqlSessionTemplate sessions, com.fms.security.JwtUserPrincipal principal,
                long homeId, String homeCode) {
            this.transaction = transaction; this.sessions = sessions; this.principal = principal;
            this.homeId = homeId; this.homeCode = homeCode;
            this.context = org.springframework.security.core.context.SecurityContextHolder.getContext();
            this.authentication = context.getAuthentication();
            requireHome(transaction, sessions, principal);
        }
        public long requireHome(com.fms.auth.PrimaryTransactionContexts.CurrentTransaction binding,
                org.mybatis.spring.SqlSessionTemplate expected, com.fms.security.JwtUserPrincipal current) {
            if (owner != Thread.currentThread() || binding != transaction || expected != sessions || current != principal
                || context != org.springframework.security.core.context.SecurityContextHolder.getContext()
                || context.getAuthentication() != authentication || authentication == null || !authentication.isAuthenticated()
                || authentication.getPrincipal() != principal || principal.isCrossTenant() || principal.userId() <= 0
                || homeId <= 0 || homeCode == null || !homeCode.equals(principal.homeTenantCode())
                || !homeCode.equals(principal.tenantCode())) {
                throw new TenantLifecycleFenceException("跨企业切换候选本人生命周期证明不可核");
            }
            transaction.assertBound(sessions.getConnection());
            return homeId;
        }
    }

    /** 只在本人企业生命周期及目录事实锁定后签发，用于退出跨企视图。 */
    @com.fasterxml.jackson.annotation.JsonIgnoreType
    public static final class ReturnHomeLifecycleProof {
        private final com.fms.auth.PrimaryTransactionContexts.CurrentTransaction transaction;
        private final org.mybatis.spring.SqlSessionTemplate sessions;
        private final com.fms.security.JwtUserPrincipal principal;
        private final org.springframework.security.core.context.SecurityContext context;
        private final org.springframework.security.core.Authentication authentication;
        private final Thread owner = Thread.currentThread();
        private final long homeId;
        private final String homeCode, sourceCode;
        private ReturnHomeLifecycleProof(com.fms.auth.PrimaryTransactionContexts.CurrentTransaction transaction,
                org.mybatis.spring.SqlSessionTemplate sessions, com.fms.security.JwtUserPrincipal principal,
                long homeId, String homeCode, String sourceCode) {
            this.transaction = transaction; this.sessions = sessions; this.principal = principal;
            this.homeId = homeId; this.homeCode = homeCode; this.sourceCode = sourceCode;
            this.context = org.springframework.security.core.context.SecurityContextHolder.getContext();
            this.authentication = context.getAuthentication();
            requireHome(transaction, sessions, principal);
        }
        public long requireHome(com.fms.auth.PrimaryTransactionContexts.CurrentTransaction binding,
                org.mybatis.spring.SqlSessionTemplate expected, com.fms.security.JwtUserPrincipal current) {
            if (owner != Thread.currentThread() || binding != transaction || expected != sessions || current != principal
                || context != org.springframework.security.core.context.SecurityContextHolder.getContext()
                || context.getAuthentication() != authentication || authentication == null || !authentication.isAuthenticated()
                || authentication.getPrincipal() != principal || !principal.isCrossTenant()
                || principal.crossAuthorizationId() == null || principal.crossAuthorizationId() <= 0
                || homeId <= 0 || homeCode == null || sourceCode == null || homeCode.equals(sourceCode)
                || !homeCode.equals(principal.homeTenantCode()) || !sourceCode.equals(principal.tenantCode())) {
                throw new TenantLifecycleFenceException("跨企业返回本企业生命周期证明不可核");
            }
            transaction.assertBound(sessions.getConnection());
            return homeId;
        }
    }
    /** 只在13切换入口已按序锁定双方生命周期及目录后签发。 */
    @com.fasterxml.jackson.annotation.JsonIgnoreType
    public static final class SwitchHomeLifecycleProof {
        private final com.fms.auth.PrimaryTransactionContexts.CurrentTransaction transaction;
        private final org.mybatis.spring.SqlSessionTemplate sessions;
        private final com.fms.security.JwtUserPrincipal principal;
        private final org.springframework.security.core.context.SecurityContext context;
        private final org.springframework.security.core.Authentication authentication;
        private final Thread owner = Thread.currentThread();
        private final long homeId, sourceId;
        private final String homeCode, sourceCode;
        private SwitchHomeLifecycleProof(com.fms.auth.PrimaryTransactionContexts.CurrentTransaction transaction,
                org.mybatis.spring.SqlSessionTemplate sessions, com.fms.security.JwtUserPrincipal principal,
                long homeId, String homeCode, long sourceId, String sourceCode) {
            this.transaction = transaction; this.sessions = sessions; this.principal = principal;
            this.homeId = homeId; this.homeCode = homeCode; this.sourceId = sourceId; this.sourceCode = sourceCode;
            this.context = org.springframework.security.core.context.SecurityContextHolder.getContext();
            this.authentication = context.getAuthentication();
            requireHome(transaction, sessions, principal);
        }
        public long requireHome(com.fms.auth.PrimaryTransactionContexts.CurrentTransaction binding,
                org.mybatis.spring.SqlSessionTemplate expected, com.fms.security.JwtUserPrincipal current) {
            if (owner != Thread.currentThread() || binding != transaction || expected != sessions || current != principal
                || context != org.springframework.security.core.context.SecurityContextHolder.getContext()
                || context.getAuthentication() != authentication || authentication == null || !authentication.isAuthenticated()
                || authentication.getPrincipal() != principal || principal.isCrossTenant() || homeId <= 0 || sourceId <= 0
                || homeId == sourceId || homeCode == null || sourceCode == null || homeCode.equals(sourceCode)
                || !homeCode.equals(principal.homeTenantCode()) || !homeCode.equals(principal.tenantCode())) {
                throw new TenantLifecycleFenceException("跨企业切换本人生命周期证明不可核");
            }
            transaction.assertBound(sessions.getConnection());
            return homeId;
        }
    }
    /** 13切换时实际锁内关系、成员分配与固定包动作的只读来源。 */
    @com.fasterxml.jackson.annotation.JsonIgnoreType
    public static final class SwitchSource {
        private final SwitchHomeLifecycleProof home;
        private final com.fms.auth.PrimaryTransactionContexts.CurrentTransaction transaction;
        private final org.mybatis.spring.SqlSessionTemplate sessions;
        private final com.fms.security.JwtUserPrincipal principal;
        private final CrossTenantVersionedRepository repository;
        private final CrossTenantVersionedRepository.Relation relation;
        private final CrossTenantVersionedRepository.Assignment assignment;
        private final Set<com.fms.auth.CrossTenantActionCode> actions;
        private SwitchSource(SwitchHomeLifecycleProof home,
                com.fms.auth.PrimaryTransactionContexts.CurrentTransaction transaction,
                org.mybatis.spring.SqlSessionTemplate sessions, com.fms.security.JwtUserPrincipal principal,
                CrossTenantVersionedRepository repository, CrossTenantVersionedRepository.Relation relation,
                CrossTenantVersionedRepository.Assignment assignment) {
            this.home = home; this.transaction = transaction; this.sessions = sessions; this.principal = principal;
            this.repository = repository; this.relation = relation; this.assignment = assignment;
            this.actions = CrossTenantPackageCatalog.intersectPackageActions(relation.version(), relation.packages(),
                assignment.version(), assignment.packages());
            requireCurrent(transaction, sessions);
        }
        public void requireCurrent(com.fms.auth.PrimaryTransactionContexts.CurrentTransaction consumer,
                org.mybatis.spring.SqlSessionTemplate expected) {
            home.requireHome(consumer, expected, principal);
            if (consumer != transaction || expected != sessions || !"ACTIVE".equals(relation.status())
                || !"ACTIVE".equals(assignment.state()) || assignment.authorizationId() != relation.id()
                || assignment.userId() != principal.userId() || relation.targetId() != home.homeId
                || relation.sourceId() != home.sourceId || !relation.targetCode().equals(home.homeCode)
                || !relation.sourceCode().equals(home.sourceCode)) throw new TenantLifecycleFenceException("跨企业切换来源不一致");
            var now = repository.readRelationForSwitch(relation.id())
                .orElseThrow(() -> new TenantLifecycleFenceException("跨企业切换关系已消失"));
            var member = repository.readAssignmentForSwitch(relation.id(), principal.userId())
                .orElseThrow(() -> new TenantLifecycleFenceException("跨企业切换分配已消失"));
            LocalDate today = LocalDate.now(java.time.ZoneId.of("Asia/Shanghai"));
            if (now.id() != relation.id() || now.sourceId() != relation.sourceId() || now.targetId() != relation.targetId()
                || !now.sourceCode().equals(relation.sourceCode()) || !now.targetCode().equals(relation.targetCode())
                || now.revision() != relation.revision() || !now.status().equals(relation.status())
                || !now.version().equals(relation.version()) || !now.packages().equals(relation.packages())
                || !now.from().equals(relation.from()) || !now.until().equals(relation.until())
                || today.isBefore(now.from()) || today.isAfter(now.until()) || !member.equals(assignment)) {
                throw new TenantLifecycleFenceException("跨企业切换当前授权已变化");
            }
            home.requireHome(consumer, expected, principal);
        }
        public boolean permits(com.fms.auth.CrossTenantActionCode action,
                com.fms.auth.PrimaryTransactionContexts.CurrentTransaction consumer, org.mybatis.spring.SqlSessionTemplate expected) {
            requireCurrent(consumer, expected); return action != null && actions.contains(action);
        }
        public String tenantCode(com.fms.auth.PrimaryTransactionContexts.CurrentTransaction consumer,
                org.mybatis.spring.SqlSessionTemplate expected) { requireCurrent(consumer, expected); return relation.sourceCode(); }
        public long tenantId(com.fms.auth.PrimaryTransactionContexts.CurrentTransaction consumer,
                org.mybatis.spring.SqlSessionTemplate expected) { requireCurrent(consumer, expected); return relation.sourceId(); }
    }
    /** 只向13分配提供锁后B成员目标，不由请求指定企业范围。 */
    public static final class VersionedTargetMember {
        private final ManagementSource source;
        private final com.fms.auth.PrimaryTransactionContexts.CurrentTransaction transaction;
        private final org.mybatis.spring.SqlSessionTemplate sessions;
        private final long tenantId, authorizationId;
        private final String tenantCode;
        private VersionedTargetMember(ManagementSource source,
                com.fms.auth.PrimaryTransactionContexts.CurrentTransaction transaction,
                org.mybatis.spring.SqlSessionTemplate sessions, CrossTenantVersionedRepository.Relation relation) {
            this.source = source; this.transaction = transaction; this.sessions = sessions;
            this.tenantId = relation.targetId(); this.tenantCode = relation.targetCode(); this.authorizationId = relation.id();
            if (!relation.sourceCode().equals(source.tenantCode(transaction, sessions))
                || !tenantCode.equals(source.actorHomeCode) || !"cross:assign".equals(source.requiredPermission)) {
                throw new TenantLifecycleFenceException("跨企业分配目标与真实关系不一致");
            }
            requireCurrent();
        }
        public void requireCurrent() {
            source.requireCurrent(transaction, sessions);
            if (tenantId <= 0 || authorizationId <= 0 || tenantCode == null) throw new TenantLifecycleFenceException("跨企业分配目标不可核");
        }
        public long tenantId() { requireCurrent(); return tenantId; }
        public String tenantCode() { requireCurrent(); return tenantCode; }
        public long authorizationId() { requireCurrent(); return authorizationId; }
    }
    /** 只在双方授权锁已持有且关系状态已固化后签发的本事务通知用途。 */
    public static final class NoticeInvocation {
        private final long authorizationId;
        private final long revision;
        private final Long initiatorUserId;
        private final String sourceTenantCode;
        private final String targetTenantCode;
        private final boolean expiration;
        private final Thread owner = Thread.currentThread();
        private boolean active = true;
        private final TransactionSynchronization binding = new TransactionSynchronization() {
            @Override public void suspend() { active = false; }
            @Override public void resume() { active = false; }
            @Override public void afterCompletion(int status) { active = false; }
        };

        private NoticeInvocation(CrossTenantAuthorization authorization, boolean expiration) {
            this(authorization.id(), authorization.sourceTenantCode(), authorization.targetTenantCode(),
                authorization.status().name(), expiration, 0, null);
        }

        private NoticeInvocation(CrossTenantVersionedRepository.Relation row, Long initiatorUserId) {
            this(row.id(), row.sourceCode(), row.targetCode(), row.status(), initiatorUserId == null,
                row.revision(), initiatorUserId);
        }

        private NoticeInvocation(long authorizationId, String sourceTenantCode, String targetTenantCode,
                String status, boolean expiration, long revision, Long initiatorUserId) {
            if (authorizationId <= 0 || sourceTenantCode == null || targetTenantCode == null
                || sourceTenantCode.equals(targetTenantCode)
                || !(expiration ? "EXPIRED" : "REVOKED").equals(status)
                || !TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.isSynchronizationActive()) {
                throw new TenantLifecycleFenceException("跨企业通知来源未绑定已固化授权事务");
            }
            this.authorizationId = authorizationId;
            this.revision = revision;
            this.initiatorUserId = initiatorUserId;
            this.sourceTenantCode = sourceTenantCode;
            this.targetTenantCode = targetTenantCode;
            this.expiration = expiration;
            TransactionSynchronizationManager.registerSynchronization(binding);
            requireCurrentTransaction();
        }

        public String sourceTenantCode() { requireCurrentTransaction(); return sourceTenantCode; }
        public String targetTenantCode() { requireCurrentTransaction(); return targetTenantCode; }
        public long authorizationId() { requireCurrentTransaction(); return authorizationId; }
        public long revision() { requireCurrentTransaction(); return revision; }
        public Long initiatorUserId() { requireCurrentTransaction(); return initiatorUserId; }
        public boolean expiration() { requireCurrentTransaction(); return expiration; }

        public void requireCurrentTransaction() {
            if (Thread.currentThread() != owner || !active
                || !TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.isSynchronizationActive()
                || TransactionSynchronizationManager.getSynchronizations().stream().noneMatch(item -> item == binding)) {
                throw new TenantLifecycleFenceException("跨企业通知来源事务已失效");
            }
        }
    }

    private void lockPairForRead(String sourceTenantCode, String targetTenantCode) {
        if (lifecycleLocks != null) {
            lifecycleLocks.lockPairForRead(sourceTenantCode, targetTenantCode);
        }
    }

    private static String emptySnapshot() { return "{}"; }

    private static String authorizationSnapshot(CrossTenantAuthorization authorization) {
        ObjectNode node = AUDIT_JSON.createObjectNode()
            .put("authorizationId", authorization.id())
            .put("sourceTenantCode", authorization.sourceTenantCode())
            .put("targetTenantCode", authorization.targetTenantCode())
            .put("status", authorization.status().name())
            .put("validFrom", authorization.validFrom().toString())
            .put("validUntil", authorization.validUntil().toString());
        ArrayNode permissions = node.putArray("permissions");
        authorization.permissions().stream().map(Enum::name).sorted().forEach(permissions::add);
        return node.toString();
    }

    private static String assignmentSnapshot(long authorizationId,
        Map<Long, Set<CrossTenantPermission>> assignments, Set<Long> selectedUsers) {
        ObjectNode node = AUDIT_JSON.createObjectNode().put("authorizationId", authorizationId);
        ArrayNode users = node.putArray("assignments");
        assignments.entrySet().stream().filter(entry -> selectedUsers.contains(entry.getKey()))
            .sorted(Map.Entry.comparingByKey()).forEach(entry -> {
                ObjectNode item = users.addObject().put("userId", entry.getKey());
                ArrayNode permissions = item.putArray("permissions");
                entry.getValue().stream().map(Enum::name).sorted().forEach(permissions::add);
            });
        return node.toString();
    }

    private static String assignmentSnapshot(long authorizationId, long userId,
        Set<CrossTenantPermission> permissions) {
        ObjectNode node = AUDIT_JSON.createObjectNode().put("authorizationId", authorizationId);
        ArrayNode users = node.putArray("assignments");
        if (permissions != null && !permissions.isEmpty()) {
            ObjectNode item = users.addObject().put("userId", userId);
            ArrayNode assigned = item.putArray("permissions");
            permissions.stream().map(Enum::name).sorted().forEach(assigned::add);
        }
        return node.toString();
    }

    private static String switchSnapshot(CrossTenantAuthorization authorization, long userId,
        Set<CrossTenantPermission> assignedPermissions) {
        ObjectNode node = AUDIT_JSON.createObjectNode()
            .put("authorizationId", authorization.id())
            .put("sourceTenantCode", authorization.sourceTenantCode())
            .put("targetTenantCode", authorization.targetTenantCode())
            .put("operatorUserId", userId);
        ArrayNode permissions = node.putArray("assignedPermissions");
        assignedPermissions.stream().map(Enum::name).sorted().forEach(permissions::add);
        return node.toString();
    }

    public enum AuditAction {
        CREATE("新建跨企业授权"), REGRANT("重新授权跨企业"), UPDATE("编辑跨企业授权"),
        EDIT_RESULT("CROSS_AUTH_EDIT_RESULT"),
        REVOKE("撤销跨企业授权"), ASSIGN("分配跨企业授权用户"), REMOVE("移除跨企业授权用户"),
        NARROW("授权范围收窄调整分配"),
        SWITCH("切换跨企业视图"), EXPIRE("跨企业授权到期"),
        REVOKE_ASSIGNMENTS("授权撤销移除分配"), EXPIRE_ASSIGNMENTS("授权到期移除分配");
        private final String label;
        AuditAction(String label) { this.label = label; }
        public String label() { return label; }
    }

    public enum AuditActorRole { SOURCE_HOME, TARGET_HOME, SYSTEM_TASK }

    /** 仅由既有跨企业动作在已完成原DML后签发的一次性白名单事件。 */
    public static final class AuditIntent {
        private final AuditAction action;
        private final AuditActorRole actorRole;
        private final String ownerTenantCode;
        private final String sourceTenantCode;
        private final String targetTenantCode;
        private final long authorizationId;
        private final String beforeSnapshot;
        private final String afterSnapshot;
        private final ExpirationInvocation expirationInvocation;
        private final AuditEventIdentity sourceIdentity;
        private final String occurredAtIso;
        private final Thread owner = Thread.currentThread();
        private boolean consumed;

        private AuditIntent(AuditAction action, AuditActorRole actorRole, String ownerTenantCode,
            String sourceTenantCode, String targetTenantCode, long authorizationId, String summary,
            String beforeSnapshot, String afterSnapshot, ExpirationInvocation expirationInvocation) {
            this(action, actorRole, ownerTenantCode, sourceTenantCode, targetTenantCode, authorizationId,
                summary, beforeSnapshot, afterSnapshot, expirationInvocation, null, null);
        }

        private AuditIntent(AuditAction action, AuditActorRole actorRole, String ownerTenantCode,
            String sourceTenantCode, String targetTenantCode, long authorizationId, String summary,
            String beforeSnapshot, String afterSnapshot, ExpirationInvocation expirationInvocation,
            AuditEventIdentity sourceIdentity, String occurredAtIso) {
            this.action = java.util.Objects.requireNonNull(action);
            this.actorRole = java.util.Objects.requireNonNull(actorRole);
            this.ownerTenantCode = java.util.Objects.requireNonNull(ownerTenantCode);
            this.sourceTenantCode = java.util.Objects.requireNonNull(sourceTenantCode);
            this.targetTenantCode = java.util.Objects.requireNonNull(targetTenantCode);
            if (authorizationId <= 0 || !action.label().equals(summary)) throw new IllegalArgumentException("跨企业审计动作无效");
            this.authorizationId = authorizationId;
            this.beforeSnapshot = java.util.Objects.requireNonNull(beforeSnapshot);
            this.afterSnapshot = java.util.Objects.requireNonNull(afterSnapshot);
            this.expirationInvocation = expirationInvocation;
            if ((sourceIdentity == null) != (occurredAtIso == null)) {
                throw new IllegalArgumentException("跨企业审计来源与发生时刻必须同时提供");
            }
            this.sourceIdentity = sourceIdentity;
            this.occurredAtIso = occurredAtIso;
            boolean expiry = action == AuditAction.EXPIRE || action == AuditAction.EXPIRE_ASSIGNMENTS;
            if (expiry != (expirationInvocation != null) || expiry != (actorRole == AuditActorRole.SYSTEM_TASK)) {
                throw new IllegalArgumentException("跨企业到期审计来源无效");
            }
        }

        public AuditAction action() { requireCurrent(); return action; }
        public AuditActorRole actorRole() { requireCurrent(); return actorRole; }
        public String ownerTenantCode() { requireCurrent(); return ownerTenantCode; }
        public String sourceTenantCode() { requireCurrent(); return sourceTenantCode; }
        public String targetTenantCode() { requireCurrent(); return targetTenantCode; }
        public long authorizationId() { requireCurrent(); return authorizationId; }
        public String beforeSnapshot() { requireCurrent(); return beforeSnapshot; }
        public String afterSnapshot() { requireCurrent(); return afterSnapshot; }
        public AuditEventIdentity sourceIdentity() { requireCurrent(); return sourceIdentity; }
        public String occurredAtIso() { requireCurrent(); return occurredAtIso; }
        /** 带来源键的创建意图只在数据库生成新关系主键且读回校验后签发。 */
        public boolean usesNewRelationId() {
            requireCurrent();
            return action == AuditAction.CREATE && sourceIdentity != null;
        }
        public boolean crossTenant() { requireCurrent(); return action == AuditAction.SWITCH || action == AuditAction.NARROW; }
        public ExpirationInvocation expirationInvocation() { requireCurrent(); return expirationInvocation; }
        public void requireCurrent() {
            if (Thread.currentThread() != owner || consumed) throw new IllegalStateException("跨企业审计意图已失效");
        }
        public void consume() { requireCurrent(); consumed = true; }
        @Override public String toString() { return "AuditIntent[跨企业动作事实不回显]"; }
    }

    /** 仅既有定时入口与test显式触发器能签发；同一批可追加多条真实到期事件。 */
    public static final class ExpirationInvocation {
        private final LocalDate effectiveDate;
        private final boolean testInvocation;
        private final Thread owner = Thread.currentThread();
        private boolean active;
        private boolean finished;

        private ExpirationInvocation(LocalDate effectiveDate, boolean testInvocation) {
            this.effectiveDate = java.util.Objects.requireNonNull(effectiveDate);
            this.testInvocation = testInvocation;
        }
        static ExpirationInvocation scheduled(LocalDate effectiveDate) {
            return new ExpirationInvocation(effectiveDate, false);
        }
        static ExpirationInvocation test(LocalDate effectiveDate) {
            return new ExpirationInvocation(effectiveDate, true);
        }
        LocalDate begin() {
            if (Thread.currentThread() != owner || active || finished) throw new IllegalStateException("到期任务invocation无效");
            active = true;
            return effectiveDate;
        }
        void finish() {
            if (Thread.currentThread() != owner || !active || finished) throw new IllegalStateException("到期任务invocation已失效");
            finished = true;
        }
        public void requireCurrent() {
            if (Thread.currentThread() != owner || !active || finished) throw new IllegalStateException("到期任务invocation未处于有效执行期");
        }
        public boolean isTestInvocation() { requireCurrent(); return testInvocation; }
        @Override public String toString() { return "ExpirationInvocation[既有到期任务来源]"; }
    }

    private CrossTenantAuthorization reloadAfterPairLock(CrossTenantAuthorization beforeLock) {
        CrossTenantAuthorization refreshed = repository.findById(beforeLock.id())
            .orElseThrow(() -> new BusinessException(4405, "授权在生命周期锁定期间消失", HttpStatus.CONFLICT));
        if (!beforeLock.sourceTenantCode().equals(refreshed.sourceTenantCode())
            || !beforeLock.targetTenantCode().equals(refreshed.targetTenantCode())) {
            throw new CrossTenantLifecycleLockCoordinator.TenantLifecycleLockException(
                "授权两端企业在生命周期锁定期间发生变化"
            );
        }
        return refreshed;
    }

    private CrossTenantAuthorization reloadCurrentAfterPairLock(CrossTenantAuthorization beforeLock) {
        CrossTenantAuthorization refreshed = repository.findCurrentById(beforeLock.id())
            .orElseThrow(() -> new BusinessException(4405, "授权在生命周期锁定期间消失", HttpStatus.CONFLICT));
        if (!beforeLock.sourceTenantCode().equals(refreshed.sourceTenantCode())
            || !beforeLock.targetTenantCode().equals(refreshed.targetTenantCode())) {
            throw new CrossTenantLifecycleLockCoordinator.TenantLifecycleLockException(
                "授权两端企业在生命周期锁定期间发生变化"
            );
        }
        return refreshed;
    }

    private CrossTenantAuthorizationStatus displayStatus(CrossTenantAuthorization authorization) {
        if (authorization.status() == CrossTenantAuthorizationStatus.ACTIVE
            && authorization.validUntil().isBefore(LocalDate.now(BUSINESS_ZONE))) {
            return CrossTenantAuthorizationStatus.EXPIRED;
        }
        return authorization.status();
    }
}
