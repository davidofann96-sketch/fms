package com.fms.external;

import com.fms.audit.AuditService;
import com.fms.common.exception.BusinessException;
import com.fms.external.ExternalSigningKeyStore.ExternalSigningClient;
import com.fms.external.ExternalSigningKeyStore.StoredSigningKey;
import com.fms.security.PermissionService;
import com.fms.tenant.TenantLifecycleWriteGuard;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ExternalCredentialService {
    private static final Duration NORMAL_ROTATION_OVERLAP = Duration.ofHours(24);
    private final ExternalCredentialRepository repository;
    private final PermissionService permissionService;
    private final AuditService auditService;
    private final ExternalCallLogRepository callLogRepository;
    private final ExternalSigningKeyStore signingKeyStore;
    private final ExternalSecretProtector secretProtector;
    private final TenantLifecycleWriteGuard lifecycleWriteGuard;
    private final SecureRandom secureRandom = new SecureRandom();

    public ExternalCredentialService(
        ExternalCredentialRepository repository,
        PermissionService permissionService,
        AuditService auditService
    ) {
        this(
            repository,
            permissionService,
            auditService,
            new InMemoryExternalCallLogRepository(),
            new InMemoryExternalSigningKeyStore(),
            testProtector(),
            null
        );
    }

    public ExternalCredentialService(
        ExternalCredentialRepository repository,
        PermissionService permissionService,
        AuditService auditService,
        ExternalCallLogRepository callLogRepository,
        ExternalSigningKeyStore signingKeyStore,
        ExternalSecretProtector secretProtector
    ) {
        this(
            repository,
            permissionService,
            auditService,
            callLogRepository,
            signingKeyStore,
            secretProtector,
            null
        );
    }

    @Autowired
    public ExternalCredentialService(
        ExternalCredentialRepository repository,
        PermissionService permissionService,
        AuditService auditService,
        ExternalCallLogRepository callLogRepository,
        ExternalSigningKeyStore signingKeyStore,
        ExternalSecretProtector secretProtector,
        TenantLifecycleWriteGuard lifecycleWriteGuard
    ) {
        this.repository = repository;
        this.permissionService = permissionService;
        this.auditService = auditService;
        this.callLogRepository = callLogRepository;
        this.signingKeyStore = signingKeyStore;
        this.secretProtector = secretProtector;
        this.lifecycleWriteGuard = lifecycleWriteGuard;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ExternalCredentialCreatedResponse create(ExternalCredentialCreateRequest request) {
        String tenantCode = requireCredentialManager();
        requireIssuanceReauthentication();
        lockForEnabledTenant(tenantCode);
        String source = request.source().trim();
        if (repository.findByTenant(tenantCode).stream().anyMatch(item -> item.source().equals(source))) {
            throw new BusinessException(4806, "外部系统标识已存在", HttpStatus.CONFLICT);
        }
        Set<ExternalCredentialScope> scopes = requestedScopes(request);
        String rawSigningKey = generateSigningKey();
        String clientId = generateClientId();
        String fingerprint = sha256(rawSigningKey);
        byte[] rawBytes = rawSigningKey.getBytes(StandardCharsets.UTF_8);
        byte[] encrypted;
        try {
            encrypted = secretProtector.protect(rawBytes);
        } finally {
            java.util.Arrays.fill(rawBytes, (byte) 0);
        }

        LocalDateTime now = LocalDateTime.now();
        long credentialId = repository.nextId();
        boolean allowQuery = hasReportScope(scopes);
        ExternalCredential saved = repository.save(new ExternalCredential(
            credentialId, tenantCode, source, request.systemName().trim(), fingerprint,
            true, allowQuery, now, now, request.preparerName(), request.description(),
            clientId, scopes
        ));
        signingKeyStore.registerClient(
            new ExternalSigningClient(
                credentialId, clientId, tenantCode, source, saved.systemName(),
                saved.preparerName(), saved.description(), scopes, "ENABLED", now, now
            ),
            new StoredSigningKey(0, clientId, fingerprint, encrypted, "ACTIVE", now.minusSeconds(1), null)
        );
        auditService.record(
            tenantCode, "创建外部接入客户端", "外部系统接入",
            Long.toString(saved.credentialId()), null,
            "系统=" + saved.systemName() + ";签名密钥仅展示一次"
        );
        return createdResponse(saved, rawSigningKey);
    }

    public List<ExternalCredentialResponse> list() {
        permissionService.require("external:manage");
        return repository.findByTenant(permissionService.currentPrincipal().tenantCode()).stream()
            .map(this::response)
            .toList();
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ExternalCredentialResponse setEnabled(long credentialId, boolean enabled) {
        String tenantCode = requireCredentialManager();
        lockForEnabledTenant(tenantCode);
        ExternalCredential current = requireCurrentTenantCredential(credentialId, tenantCode);
        ExternalCredential saved = repository.save(current.withEnabled(enabled, LocalDateTime.now()));
        signingKeyStore.setClientStatus(saved.clientId(), enabled ? "ENABLED" : "DISABLED");
        auditService.record(
            saved.tenantCode(), enabled ? "启用外部接入客户端" : "停用外部接入客户端",
            "外部系统接入", Long.toString(saved.credentialId()),
            "状态=" + current.enabled(), "状态=" + saved.enabled()
        );
        return response(saved);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ExternalCredentialResponse setAllowQuery(long credentialId, boolean allowQuery) {
        String tenantCode = requireCredentialManager();
        lockForEnabledTenant(tenantCode);
        ExternalCredential current = requireCurrentTenantCredential(credentialId, tenantCode);
        ExternalCredential saved = repository.save(current.withAllowQuery(allowQuery, LocalDateTime.now()));
        signingKeyStore.updateClientScopes(saved.clientId(), saved.scopes());
        auditService.record(
            saved.tenantCode(), allowQuery ? "开启外部报表查询" : "关闭外部报表查询",
            "外部系统接入", Long.toString(saved.credentialId()),
            "数据查询=" + current.allowQuery(), "数据查询=" + saved.allowQuery()
        );
        return response(saved);
    }

    @Transactional
    public ExternalCredentialResponse updateMetadata(long credentialId, ExternalCredentialUpdateRequest request) {
        permissionService.require("external:manage");
        String tenantCode = permissionService.currentPrincipal().tenantCode();
        lockForEnabledTenant(tenantCode);
        ExternalCredential current = requireCurrentTenantCredential(credentialId, tenantCode);
        if (request == null || request.systemName() == null || request.systemName().isBlank()) {
            throw new BusinessException(4808, "系统名称不能为空", HttpStatus.BAD_REQUEST);
        }
        ExternalCredential saved = repository.save(current.withMetadata(
            request.systemName().trim(), request.preparerName(), request.description(), LocalDateTime.now()
        ));
        signingKeyStore.updateClientMetadata(
            saved.clientId(), saved.systemName(), saved.preparerName(), saved.description()
        );
        auditService.record(
            saved.tenantCode(), "修改外部接入客户端信息", "外部系统接入",
            Long.toString(saved.credentialId()), "系统=" + current.systemName(),
            "系统=" + saved.systemName()
        );
        return response(saved);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ExternalCredentialCreatedResponse regenerate(long credentialId) {
        String tenantCode = requireCredentialManager();
        requireIssuanceReauthentication();
        lockForEnabledTenant(tenantCode);
        ExternalCredential current = requireCurrentTenantCredential(credentialId, tenantCode);
        RotatedCredential rotated = rotateCredential(current, false);
        ExternalCredential saved = rotated.saved();
        auditService.record(
            saved.tenantCode(), "轮换外部接入签名密钥", "外部系统接入",
            Long.toString(saved.credentialId()), "旧密钥进入24小时重叠期", "新密钥仅展示一次"
        );
        return createdResponse(saved, rotated.rawSigningKey());
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ExternalCredentialCreatedResponse emergencyRegenerate(long credentialId) {
        String tenantCode = requireCredentialManager();
        requireIssuanceReauthentication();
        lockForEnabledTenant(tenantCode);
        ExternalCredential current = requireCurrentTenantCredential(credentialId, tenantCode);
        RotatedCredential rotated = rotateCredential(current, true);
        ExternalCredential saved = rotated.saved();
        auditService.record(
            saved.tenantCode(), "紧急轮换外部接入签名密钥", "外部系统接入",
            Long.toString(saved.credentialId()), "全部旧密钥立即吊销", "新密钥仅展示一次"
        );
        return createdResponse(saved, rotated.rawSigningKey());
    }

    private String requireCredentialManager() {
        var principal = permissionService.currentPrincipal();
        String tenantCode = principal.tenantCode();
        // 凭据专权只来自本企业当前成员角色。平台身份和跨企会话不能沿用通用授权分支。
        if (principal.isCrossTenant() || tenantCode == null || "system".equals(tenantCode)
            || !tenantCode.equals(principal.homeTenantCode())) {
            throw new BusinessException(3001, "仅本企业人员可管理接入凭据", HttpStatus.FORBIDDEN);
        }
        permissionService.requireCurrentHomeAction("external:credential:manage", tenantCode);
        return tenantCode;
    }

    private void requireIssuanceReauthentication() {
        // 旧发密入口只有登录会话，无法证明操作者已为本次动作重新认证；须在生成或替换密钥前拒绝。
        throw new BusinessException(4802, "凭据操作所需的重新认证服务尚不可用", HttpStatus.SERVICE_UNAVAILABLE);
    }

    private RotatedCredential rotateCredential(ExternalCredential current, boolean emergency) {
        boolean clientExists = signingKeyStore.findClient(current.clientId()).isPresent();
        String clientId = clientExists ? current.clientId() : generateClientId();
        String rawSigningKey = generateSigningKey();
        String fingerprint = sha256(rawSigningKey);
        byte[] rawBytes = rawSigningKey.getBytes(StandardCharsets.UTF_8);
        byte[] encrypted;
        try {
            encrypted = secretProtector.protect(rawBytes);
        } finally {
            java.util.Arrays.fill(rawBytes, (byte) 0);
        }
        LocalDateTime now = LocalDateTime.now();
        StoredSigningKey signingKey = new StoredSigningKey(
            0, clientId, fingerprint, encrypted, "ACTIVE", now.minusSeconds(1), null
        );
        ExternalCredential saved;
        if (clientExists) {
            if (emergency) {
                signingKeyStore.emergencyRotate(current.clientId(), signingKey, now);
            } else {
                signingKeyStore.rotate(current.clientId(), signingKey, now.plus(NORMAL_ROTATION_OVERLAP));
            }
            saved = repository.save(current.withTokenHash(fingerprint, now));
        } else {
            signingKeyStore.deleteClient(current.clientId());
            signingKeyStore.registerClient(
                new ExternalSigningClient(
                    current.credentialId(), clientId, current.tenantCode(), current.source(), current.systemName(),
                    current.preparerName(), current.description(), current.scopes(),
                    current.enabled() ? "ENABLED" : "DISABLED", current.createdAt(), now
                ),
                signingKey
            );
            saved = repository.save(current.withClientId(clientId, fingerprint, now));
        }
        return new RotatedCredential(saved, rawSigningKey);
    }

    private ExternalCredential requireCurrentTenantCredential(long credentialId, String tenantCode) {
        ExternalCredential credential = repository.findById(credentialId)
            .orElseThrow(() -> new BusinessException(4804, "外部接入客户端不存在", HttpStatus.NOT_FOUND));
        if (!credential.tenantCode().equals(tenantCode)) {
            throw new BusinessException(4805, "不能操作其他企业的外部接入客户端", HttpStatus.FORBIDDEN);
        }
        return credential;
    }

    private void lockForEnabledTenant(String tenantCode) {
        if (lifecycleWriteGuard != null) {
            lifecycleWriteGuard.lockForEnabledTenant(tenantCode);
        }
    }

    private ExternalCredentialResponse response(ExternalCredential item) {
        LocalDateTime since = LocalDateTime.now().minusDays(30);
        List<ExternalCallLog> recent = callLogRepository.findByTenant(item.tenantCode()).stream()
            .filter(log -> log.source().equals(item.source()))
            .filter(log -> log.createTime() != null && !log.createTime().isBefore(since))
            .toList();
        LocalDateTime lastCall = callLogRepository.findByTenant(item.tenantCode()).stream()
            .filter(log -> log.source().equals(item.source()))
            .map(ExternalCallLog::createTime)
            .filter(Objects::nonNull)
            .max(LocalDateTime::compareTo)
            .orElse(null);
        return new ExternalCredentialResponse(
            item.credentialId(), item.source(), item.systemName(), item.enabled(),
            item.allowQuery(), item.createdAt(), lastCall,
            recent.stream().filter(log -> log.httpStatus() < 400).count(),
            recent.stream().filter(log -> log.httpStatus() >= 400).count(),
            item.preparerName(), item.description(), item.clientId(), scopeValues(item.scopes())
        );
    }

    private ExternalCredentialCreatedResponse createdResponse(ExternalCredential credential, String rawSigningKey) {
        return new ExternalCredentialCreatedResponse(
            credential.credentialId(), credential.clientId(), credential.source(),
            credential.systemName(), rawSigningKey, scopeValues(credential.scopes()),
            credential.allowQuery()
        );
    }

    private Set<ExternalCredentialScope> requestedScopes(ExternalCredentialCreateRequest request) {
        if (request.scopes() != null && !request.scopes().isEmpty()) {
            try {
                return request.scopes().stream()
                    .map(ExternalCredentialScope::fromValue)
                    .collect(Collectors.toUnmodifiableSet());
            } catch (IllegalArgumentException exception) {
                throw new BusinessException(4809, "外部接入权限范围无效", HttpStatus.BAD_REQUEST);
            }
        }
        return defaultScopes(request.allowQuery());
    }

    private Set<ExternalCredentialScope> defaultScopes(boolean allowQuery) {
        if (!allowQuery) {
            return Set.of(ExternalCredentialScope.DOCUMENT_WRITE, ExternalCredentialScope.DOCUMENT_STATUS_READ);
        }
        return Set.of(ExternalCredentialScope.values());
    }

    private Set<String> scopeValues(Set<ExternalCredentialScope> scopes) {
        return scopes.stream().map(ExternalCredentialScope::value).collect(Collectors.toUnmodifiableSet());
    }

    private boolean hasReportScope(Set<ExternalCredentialScope> scopes) {
        return scopes.stream().anyMatch(scope -> scope.value().startsWith("report:"));
    }

    private record RotatedCredential(ExternalCredential saved, String rawSigningKey) {
    }

    private String generateSigningKey() {
        byte[] bytes = new byte[32];
        secureRandom.nextBytes(bytes);
        try {
            return "ek_" + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        } finally {
            java.util.Arrays.fill(bytes, (byte) 0);
        }
    }

    private String generateClientId() {
        byte[] bytes = new byte[18];
        secureRandom.nextBytes(bytes);
        try {
            return "client_" + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        } finally {
            java.util.Arrays.fill(bytes, (byte) 0);
        }
    }

    static String sha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 不可用", exception);
        }
    }

    private static ExternalSecretProtector testProtector() {
        byte[] key = new byte[32];
        new SecureRandom().nextBytes(key);
        return new ExternalSecretProtector(key, new SecureRandom());
    }
}
