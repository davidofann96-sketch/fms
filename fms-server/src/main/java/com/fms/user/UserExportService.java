package com.fms.user;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.audit.TenantBusinessAuditWriter;
import com.fms.audit.TenantBusinessAuditWriter.UserExportFacts;
import com.fms.auth.CurrentTenantFieldPermissionReader;
import com.fms.auth.FieldAccessLevel;
import com.fms.auth.PrimaryTransactionContexts;
import com.fms.common.exception.BusinessException;
import com.fms.common.file.PrivateFileStore;
import com.fms.common.file.PrivateFileStore.Reference;
import com.fms.role.DataScope;
import com.fms.security.PermissionService;
import com.fms.tenant.TenantTableRouteService;
import com.fms.tenant.TenantTableRouteService.UserManageAction;
import com.fms.tenant.TenantTableRouteService.UserManageScope;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.NoSuchFileException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class UserExportService {
    private static final String ACTION = "user:export";
    private static final String OWNER = "USER_EXPORT";
    private static final List<String> HEADERS = List.of("用户名", "姓名", "角色", "手机号", "状态", "创建时间");
    private static final TypeReference<List<Long>> USER_IDS = new TypeReference<>() { };

    private final PrimaryTransactionContexts transactions;
    private final TransactionTemplate transaction;
    private final SqlSessionTemplate sessions;
    private final TenantTableRouteService routes;
    private final PermissionService permissions;
    private final PrivateFileStore files;
    private final TenantBusinessAuditWriter audit;
    private final ObjectMapper json;
    private final CurrentTenantFieldPermissionReader fields;

    public UserExportService(PrimaryTransactionContexts transactions, PlatformTransactionManager manager,
            SqlSessionTemplate sessions, TenantTableRouteService routes, PermissionService permissions,
            PrivateFileStore files, TenantBusinessAuditWriter audit, ObjectMapper json, CurrentTenantFieldPermissionReader fields) {
        this.transactions = transactions;
        this.sessions = sessions;
        this.routes = routes;
        this.permissions = permissions;
        this.files = files;
        this.audit = audit;
        this.json = json;
        this.fields = fields;
        this.transaction = new TransactionTemplate(manager);
        this.transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public ExportResult create(UserExportRequest request) {
        Selection selection = new Selection(request);
        String requestHash = digest(jsonBytes(List.of(request.format().name(), selection.keyword(),
            selection.roleCode(), String.valueOf(selection.enabled()), selection.selectedIds())));
        UUID fileRef = transactions.execute(transaction, status -> reserve(request, selection, requestHash));
        return transactions.execute(transaction, status -> publish(fileRef, requestHash));
    }

    public Download download(UUID fileRef) {
        return transactions.execute(transaction, status -> {
            try (UserManageScope scope = openScope()) {
                UserExportMapper.Receipt receipt = requireReceipt(scope, fileRef);
                if (!receipt.published()) {
                    throw new BusinessException(1101, "导出文件尚未发布，请重试原请求", HttpStatus.CONFLICT);
                }
                Reference original = reference(scope, receipt);
                requireLive(original);
                List<Long> userIds = storedUserIds(receipt);
                UserExportRequest.Format format = storedFormat(receipt);
                try {
                    byte[] body = files.download(ACTION, OWNER, receipt.fileRef(), fileRef, UserExportDocument.MAX_BYTES,
                        tenantId -> authorizedOriginal(scope, receipt, original, userIds, tenantId),
                        ref -> appendAudit(scope, receipt, userIds.size(), true));
                    return new Download(format.fileName(), format.contentType(), body);
                } catch (NoSuchFileException missing) {
                    throw new BusinessException(1101, "原导出文件已不可用，请重新导出", HttpStatus.NOT_FOUND);
                } catch (IOException unavailable) {
                    throw unavailable();
                }
            }
        });
    }

    private UUID reserve(UserExportRequest request, Selection selection, String requestHash) {
        try (UserManageScope scope = openScope()) {
            UUID fileRef = UUID.nameUUIDFromBytes((OWNER + ":" + scope.getTenantId() + ":" + scope.getUserId() + ":"
                + request.requestKey()).getBytes(StandardCharsets.UTF_8));
            UserExportMapper.Receipt existing = mapper().find(scope, fileRef.toString());
            if (existing != null) {
                requireRequest(existing, requestHash);
                return fileRef;
            }
            List<UserExportRow> rows = currentRows(scope, selection.keyword(), selection.roleCode(),
                selection.enabled(), selection.selectedIds(), UserExportDocument.MAX_ROWS + 1);
            if (rows.size() > UserExportDocument.MAX_ROWS) {
                throw new BusinessException(1101, "导出行数超出允许范围，请缩小筛选范围", HttpStatus.BAD_REQUEST);
            }
            List<Long> ids = rows.stream().map(UserExportRow::userId).toList();
            if (!selection.selectedIds().isEmpty() && !new TreeSet<>(ids).equals(new TreeSet<>(selection.selectedIds()))) {
                throw forbidden();
            }
            if (ids.isEmpty()) {
                throw new BusinessException(1101, "当前范围没有可导出的用户", HttpStatus.BAD_REQUEST);
            }
            List<List<String>> cells = cells(rows);
            byte[] content = UserExportDocument.render(request.format(), cells);
            try {
                Reference original = files.describe(scope.getTenantId(), OWNER, fileRef.toString(), fileRef,
                    Instant.now().plus(15, ChronoUnit.MINUTES), content, UserExportDocument.MAX_BYTES);
                UserExportMapper.Receipt receipt = new UserExportMapper.Receipt(fileRef.toString(), scope.getUserId(),
                    requestHash, request.format().name(), jsonText(ids), digest(jsonBytes(cells)), original.sha256(),
                    original.size(), original.expiresAt().toString(), false);
                if (mapper().reserve(scope, receipt) != 1) throw unavailable();
                return fileRef;
            } finally {
                Arrays.fill(content, (byte) 0);
            }
        }
    }

    private ExportResult publish(UUID fileRef, String requestHash) {
        try (UserManageScope scope = openScope()) {
            UserExportMapper.Receipt receipt = requireReceipt(scope, fileRef);
            requireRequest(receipt, requestHash);
            Reference original = reference(scope, receipt);
            requireLive(original);
            List<Long> userIds = storedUserIds(receipt);
            List<List<String>> cells = requireCurrentProjection(scope, receipt, userIds);
            UserExportRequest.Format format = storedFormat(receipt);
            try {
                if (receipt.published()) {
                    boolean present = files.confirmsStoredContent(ACTION, original, UserExportDocument.MAX_BYTES,
                        tenantId -> authorizedOriginal(scope, receipt, original, userIds, tenantId));
                    requireLive(original);
                    if (!present) {
                        throw new BusinessException(1101, "原导出文件已不可用，请重新导出", HttpStatus.NOT_FOUND);
                    }
                } else {
                    byte[] content = UserExportDocument.render(format, cells);
                    try {
                        if (!original.sha256().equals(digest(content))) throw changed();
                        files.publish(ACTION, original, content, UserExportDocument.MAX_BYTES,
                            tenantId -> authorizedOriginal(scope, receipt, original, userIds, tenantId), ref -> {
                                if (mapper().publish(scope, receipt.fileRef()) != 1) throw unavailable();
                                return appendAudit(scope, receipt, userIds.size(), false);
                            });
                    } finally {
                        Arrays.fill(content, (byte) 0);
                    }
                }
                return new ExportResult(fileRef, format.fileName(), original.expiresAt());
            } catch (IOException unavailable) {
                throw unavailable();
            }
        }
    }

    private Reference authorizedOriginal(UserManageScope scope, UserExportMapper.Receipt receipt,
            Reference original, List<Long> userIds, long tenantId) {
        if (tenantId != scope.getTenantId() || !receipt.equals(mapper().find(scope, receipt.fileRef()))) {
            throw forbidden();
        }
        requireCurrentProjection(scope, receipt, userIds);
        requireLive(original);
        return original;
    }

    private List<List<String>> requireCurrentProjection(UserManageScope scope, UserExportMapper.Receipt receipt,
            List<Long> userIds) {
        List<UserExportRow> rows = currentRows(scope, null, null, null, userIds, userIds.size() + 1);
        if (!rows.stream().map(UserExportRow::userId).toList().equals(userIds)) throw changed();
        List<List<String>> cells = cells(rows);
        if (!receipt.projectionSha256().equals(digest(jsonBytes(cells)))) throw changed();
        return cells;
    }

    private List<UserExportRow> currentRows(UserManageScope scope, String keyword, String roleCode, Boolean enabled,
            List<Long> ids, int limit) {
        var facts = fields.readCurrentMemberExportPhoneFacts(scope, sessions);
        var grantedPhoneRoles = facts.rules().stream().filter(rule -> rule.accessLevel() != FieldAccessLevel.HIDDEN)
            .map(rule -> rule.roleId()).collect(Collectors.toSet());
        boolean phoneAll = false;
        boolean phoneSelf = false;
        for (var role : facts.grant().grantingRoles()) {
            if (!grantedPhoneRoles.contains(role.roleId())) continue;
            phoneAll |= role.dataScope() == DataScope.ALL;
            phoneSelf |= role.dataScope() == DataScope.SELF;
        }
        return users().selectExportRows(scope, keyword, roleCode, enabled, ids, limit, phoneAll, phoneSelf);
    }

    private static List<List<String>> cells(List<UserExportRow> rows) {
        List<List<String>> result = new ArrayList<>(rows.size() + 1);
        result.add(HEADERS);
        for (UserExportRow row : rows) {
            result.add(List.of(row.username(), orEmpty(row.realName()), String.join("、", row.roleCodes()),
                orEmpty(row.phone()), row.enabled() ? "启用" : "停用", row.createdAt().toString().replace('T', ' ')));
        }
        return result;
    }

    private UserManageScope openScope() {
        var actor = permissions.currentPrincipal();
        if (actor.isCrossTenant() || "system".equalsIgnoreCase(actor.tenantCode())) throw forbidden();
        UserManageScope scope = routes.currentUserManage(actor.tenantCode(), UserManageAction.EXPORT);
        try {
            scope.requireSourceSession(sessions);
            return scope;
        } catch (RuntimeException | Error failure) {
            scope.close();
            throw failure;
        }
    }

    private long appendAudit(UserManageScope scope, UserExportMapper.Receipt receipt, int rowCount, boolean download) {
        var facts = new UserExportFacts(UUID.fromString(receipt.fileRef()), receipt.fileFormat(), rowCount, download);
        return audit.beginManagement(routes.currentManagementAuditAppend(scope), facts).appendSuccess();
    }

    private UserExportMapper.Receipt requireReceipt(UserManageScope scope, UUID fileRef) {
        UserExportMapper.Receipt receipt = mapper().find(scope, fileRef.toString());
        if (receipt == null || receipt.actorUserId() != scope.getUserId()) {
            throw new BusinessException(1101, "未找到该导出请求", HttpStatus.NOT_FOUND);
        }
        return receipt;
    }

    private static Reference reference(UserManageScope scope, UserExportMapper.Receipt receipt) {
        if (receipt.expiresAtIso() == null || receipt.fileSize() > UserExportDocument.MAX_BYTES) throw unavailable();
        try {
            return new Reference(scope.getTenantId(), OWNER, receipt.fileRef(), UUID.fromString(receipt.fileRef()),
                Instant.parse(receipt.expiresAtIso()), receipt.fileSize(), receipt.fileSha256());
        } catch (IllegalArgumentException | DateTimeException invalid) {
            throw unavailable();
        }
    }

    private static UserExportRequest.Format storedFormat(UserExportMapper.Receipt receipt) {
        if (receipt.fileFormat() == null) throw unavailable();
        try {
            return UserExportRequest.Format.valueOf(receipt.fileFormat());
        } catch (IllegalArgumentException invalid) {
            throw unavailable();
        }
    }

    private static void requireRequest(UserExportMapper.Receipt receipt, String requestHash) {
        if (!receipt.requestSha256().equals(requestHash)) {
            throw new BusinessException(1101, "原请求已绑定其他导出范围或格式", HttpStatus.CONFLICT);
        }
    }

    private static void requireLive(Reference reference) {
        if (!Instant.now().isBefore(reference.expiresAt())) {
            throw new BusinessException(1101, "导出文件已过期，请重新导出", HttpStatus.GONE);
        }
    }

    private List<Long> storedUserIds(UserExportMapper.Receipt receipt) {
        try {
            List<Long> ids = json.readValue(receipt.userIdsJson(), USER_IDS);
            if (ids == null || ids.isEmpty() || ids.size() > UserExportDocument.MAX_ROWS
                    || ids.stream().anyMatch(id -> id == null || id <= 0) || new TreeSet<>(ids).size() != ids.size()) {
                throw unavailable();
            }
            return ids;
        } catch (JsonProcessingException invalid) {
            throw unavailable();
        }
    }

    private String jsonText(Object value) {
        return new String(jsonBytes(value), StandardCharsets.UTF_8);
    }

    private byte[] jsonBytes(Object value) {
        try {
            return json.writeValueAsBytes(value);
        } catch (JsonProcessingException invalid) {
            throw unavailable();
        }
    }

    private static String digest(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException unavailable) {
            throw unavailable();
        }
    }

    private UserExportMapper mapper() { return sessions.getMapper(UserExportMapper.class); }
    private TenantUserManagementMapper users() { return sessions.getMapper(TenantUserManagementMapper.class); }

    private static String orEmpty(String value) { return value == null ? "" : value; }
    private static BusinessException forbidden() { return new BusinessException(3001, "无权导出该用户范围", HttpStatus.FORBIDDEN); }
    private static BusinessException changed() {
        return new BusinessException(1101, "原导出范围或用户资料已变化，请重新导出", HttpStatus.CONFLICT);
    }
    private static BusinessException unavailable() {
        return new BusinessException(9001, "导出结果暂不可核，请使用原请求重试", HttpStatus.SERVICE_UNAVAILABLE);
    }

    private record Selection(String keyword, String roleCode, Boolean enabled, List<Long> selectedIds) {
        Selection(UserExportRequest request) {
            this(orEmpty(request.keyword()).strip(), orEmpty(request.roleCode()).strip(), request.enabled(),
                selected(request.selectedIds()));
        }
        private static List<Long> selected(List<String> values) {
            if (values == null || values.isEmpty()) return List.of();
            var ids = new TreeSet<Long>();
            for (String value : values) {
                long id = Long.parseLong(value);
                if (id <= 0 || !ids.add(id)) throw new IllegalArgumentException("选中的用户ID不合法或重复");
            }
            return List.copyOf(ids);
        }
    }

    public record ExportResult(UUID fileRef, String fileName, Instant expiresAt) { }
    public record Download(String fileName, String contentType, byte[] body) { }
}
