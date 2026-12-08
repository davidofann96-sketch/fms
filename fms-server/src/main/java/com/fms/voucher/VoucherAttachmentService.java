package com.fms.voucher;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.audit.TenantBusinessAuditWriter;
import com.fms.auth.CurrentTenantEffectivePermissionsReader;
import com.fms.common.exception.BusinessException;
import com.fms.common.file.PrivateFileStore;
import com.fms.common.file.PrivateFileStore.Reference;
import com.fms.external.ExternalAttachmentService;
import com.fms.period.AccountingPeriodService;
import com.fms.role.DataScope;
import com.fms.security.PermissionService;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantTableRouteService;
import com.fms.tenant.TenantTableRouteService.BusinessWriteRoute;
import com.fms.tenant.TenantTableRouteService.VoucherBusinessAction;
import com.fms.tenant.TenantTableRouteService.VoucherBusinessScope;
import com.fms.tenant.TenantTransactionWriteLock;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.NoSuchFileException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public final class VoucherAttachmentService {
    static final int MAX_FILE_BYTES = 10 * 1024 * 1024;
    private static final String OWNER = "VOUCHER_ATTACHMENT";
    private static final String VIEW = "voucher:view";
    private static final String EDIT = "voucher:edit";
    private static final ObjectMapper JSON = new ObjectMapper();

    private final TenantTableRouteService routes;
    private final TenantTransactionWriteLock writeLock;
    private final AccountingPeriodService periods;
    private final VoucherCoreMapper vouchers;
    private final VoucherAttachmentMapper attachments;
    private final CurrentTenantEffectivePermissionsReader permissions;
    private final PermissionService principal;
    private final SqlSessionTemplate sessions;
    private final TenantBusinessAuditWriter audit;
    private final PrivateFileStore files;
    private final TransactionTemplate transaction;

    public VoucherAttachmentService(TenantTableRouteService routes, TenantTransactionWriteLock writeLock,
        AccountingPeriodService periods, VoucherCoreMapper vouchers, VoucherAttachmentMapper attachments,
        CurrentTenantEffectivePermissionsReader permissions, PermissionService principal, SqlSessionTemplate sessions,
        TenantBusinessAuditWriter audit, PrivateFileStore files, PlatformTransactionManager manager) {
        this.routes = routes;
        this.writeLock = writeLock;
        this.periods = periods;
        this.vouchers = vouchers;
        this.attachments = attachments;
        this.permissions = permissions;
        this.principal = principal;
        this.sessions = sessions;
        this.audit = audit;
        this.files = files;
        transaction = new TransactionTemplate(manager);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public Result upload(long voucherId, String originalName, byte[] content, String expected, String operationId) {
        long revision = positive(expected);
        String key = canonicalUuid(operationId).toString();
        String name = fileName(originalName);
        if (content == null || content.length == 0 || content.length > MAX_FILE_BYTES) {
            throw invalid("附件不能为空，单个附件不得超过10 MiB");
        }
        String mime;
        try {
            mime = ExternalAttachmentService.detectContentType(name, content);
        } catch (IllegalArgumentException failure) {
            throw invalid("附件扩展名和实际文件类型不匹配或不受支持");
        }
        String contentDigest = sha256(content);
        var input = JSON.createObjectNode().put("action", "UPLOAD").put("revision", expected).put("name", name)
            .put("contentType", mime).put("size", content.length).put("contentSha256", contentDigest);
        String fingerprint = sha256(input.toString().getBytes(StandardCharsets.UTF_8));
        return edit(voucherId, (route, scope, voucher, number, manifest, actor) -> {
            var replay = manifest.replay(key, actor, fingerprint);
            if (replay != null) return replay;
            checkDraft(scope, voucher, revision);
            String attachmentId = UUID.randomUUID().toString();
            // 未提交的同一请求可复用已刷盘的同一文件；不同实际输入不能覆盖原件。
            UUID fileRef = UUID.nameUUIDFromBytes((OWNER + "/" + route.getTenantId() + "/" + number.reservationId()
                + "/" + actor + "/" + key + "/" + fingerprint).getBytes(StandardCharsets.UTF_8));
            var reference = files.describeVoucherAttachment(route.getTenantId(), number.reservationId().toString(),
                fileRef, content, MAX_FILE_BYTES);
            var operation = new Operation(key, actor, fingerprint, Long.toString(revision + 1), Instant.now().toString(), null);
            var added = new Link(attachmentId, fileRef.toString(), name, mime, content.length, reference.sha256(), operation, null);
            var updated = new ArrayList<>(manifest.links());
            updated.add(added);
            try {
                files.publish(EDIT, reference, content, MAX_FILE_BYTES, tenantId -> {
                    if (tenantId != route.getTenantId()) throw forbidden();
                    requireSameDraft(scope, voucherId, number, manifest, revision);
                    return reference;
                }, ignored -> persist(route, scope, voucherId, number, new Manifest(1, updated), revision, added, true));
            } catch (IOException failure) {
                throw unavailable();
            }
            return new Result(attachmentId, operation.resultRevision());
        });
    }

    public Result unlink(long voucherId, String attachmentId, String expected, String operationId, String reason) {
        long revision = positive(expected);
        String key = canonicalUuid(operationId).toString();
        String target = canonicalUuid(attachmentId).toString();
        if (reason == null || reason.isBlank() || reason.length() > 500
            || !StandardCharsets.UTF_8.newEncoder().canEncode(reason)) throw invalid("请输入500字以内的解除原因");
        var input = JSON.createObjectNode().put("action", "UNLINK").put("revision", expected)
            .put("attachmentId", target).put("reason", reason);
        String fingerprint = sha256(input.toString().getBytes(StandardCharsets.UTF_8));
        return edit(voucherId, (route, scope, voucher, number, manifest, actor) -> {
            var replay = manifest.replay(key, actor, fingerprint);
            if (replay != null) return replay;
            checkDraft(scope, voucher, revision);
            Link original = manifest.active(target);
            var operation = new Operation(key, actor, fingerprint, Long.toString(revision + 1), Instant.now().toString(), reason);
            var removed = new Link(original.attachmentId(), original.fileRef(), original.fileName(), original.contentType(),
                original.fileSize(), original.sha256(), original.upload(), operation);
            var updated = manifest.links().stream().map(link -> link == original ? removed : link).toList();
            persist(route, scope, voucherId, number, new Manifest(1, updated), revision, removed, false);
            return new Result(target, operation.resultRevision());
        });
    }

    public List<Attachment> list(long voucherId) {
        String tenant = currentTenant(VIEW);
        return transaction.execute(status -> {
            try (var scope = routes.currentVoucherBusiness(tenant, VoucherBusinessAction.VOUCHER_VIEW)) {
                var voucher = requireVisibleVoucher(scope, voucherId, VIEW);
                var number = requireNumber(scope, voucher, false, false);
                if (number == null) return List.of();
                return Manifest.decode(number.manifestJson()).links().stream().filter(link -> link.unlink() == null)
                    .map(link -> new Attachment(link.attachmentId(), link.fileName(), link.contentType(), link.fileSize(),
                        link.upload().occurredAt())).toList();
            }
        });
    }

    /** 使用与上传、解除和凭证删除相同的企业写锁，使有效关系检查、原件读取与下载审计处于同一锁内。
     * 读前和交付前复核本企可见范围与同一活动关系，避免解除、改绑或失去权限后仍交付旧原件。
     */
    public Download download(long voucherId, String attachmentId) {
        String target = canonicalUuid(attachmentId).toString();
        String tenant = currentTenant(VIEW);
        return transaction.execute(status -> {
            var route = routes.currentExclusiveWrite();
            if (!tenant.equals(route.getTenantCode())) throw forbidden();
            writeLock.lock(tenant);
            try (var scope = routes.currentVoucherBusiness(tenant, VoucherBusinessAction.VOUCHER_VIEW)) {
                var voucher = requireVisibleVoucher(scope, voucherId, VIEW);
                var number = requireNumber(scope, voucher, false, false);
                if (number == null) throw missing();
                var link = Manifest.decode(number.manifestJson()).active(target);
                var fileRef = canonicalUuid(link.fileRef());
                var reference = new Reference(route.getTenantId(), OWNER, number.reservationId().toString(),
                    fileRef, Instant.MAX, link.fileSize(), link.sha256());
                try {
                    byte[] bytes = files.download(VIEW, OWNER, reference.ownerId(), fileRef, MAX_FILE_BYTES, tenantId -> {
                        if (tenantId != reference.tenantId()) throw forbidden();
                        var current = requireVisibleVoucher(scope, voucherId, VIEW);
                        var relation = requireNumber(scope, current, false, true);
                        if (!relation.reservationId().equals(number.reservationId())
                            || !link.equals(Manifest.decode(relation.manifestJson()).active(target))) throw missing();
                        return reference;
                    }, ignored -> attachmentAudit(route, "VOUCHER_ATTACHMENT_DOWNLOAD", target)
                        .appendSuccess("{}", snapshot(voucherId, link, true, null)));
                    boolean matchingType;
                    try {
                        matchingType = link.contentType().equals(ExternalAttachmentService.detectContentType(link.fileName(), bytes));
                    } catch (IllegalArgumentException invalid) {
                        matchingType = false;
                    }
                    if (!matchingType) {
                        Arrays.fill(bytes, (byte) 0);
                        throw unavailable();
                    }
                    return new Download(link.fileName(), link.contentType(), bytes);
                } catch (NoSuchFileException failure) {
                    throw missing();
                } catch (IOException failure) {
                    throw unavailable();
                }
            }
        });
    }

    private Result edit(long voucherId, Edit operation) {
        String tenant = currentTenant(EDIT);
        return transaction.execute(status -> {
            var route = routes.currentExclusiveWrite();
            if (!tenant.equals(route.getTenantCode())) throw forbidden();
            writeLock.lock(tenant);
            try (var scope = routes.currentVoucherBusiness(route, VoucherBusinessAction.VOUCHER_ATTACHMENT_EDIT)) {
                var voucher = requireVisibleVoucher(scope, voucherId, EDIT);
                var number = requireNumber(scope, voucher, true, true);
                return operation.run(route, scope, voucher, number, Manifest.decode(number.manifestJson()),
                    Long.toString(principal.currentPrincipal().userId()));
            }
        });
    }

    private String currentTenant(String action) {
        var current = principal.currentPrincipal();
        if (current.isCrossTenant() || !Objects.equals(current.tenantCode(), current.homeTenantCode())) throw forbidden();
        principal.requireCurrentHomeAction(action, current.homeTenantCode());
        return current.homeTenantCode();
    }

    private VoucherCoreRow.Voucher requireVisibleVoucher(VoucherBusinessScope scope, long id, String action) {
        String tenant = currentTenant(action);
        if (id <= 0 || !tenant.equals(scope.getTenantCode())) throw forbidden();
        var row = vouchers.findVoucherRow(scope, id).orElseThrow(VoucherAttachmentService::missing);
        var roles = permissions.readCurrentPrintHomePermissions(sessions);
        var current = principal.currentPrincipal();
        var grant = roles.forAction(action).orElseThrow(VoucherAttachmentService::forbidden);
        if (!tenant.equals(roles.homeTenantCode()) || !Long.valueOf(current.userId()).equals(roles.userId())
            || grant.dataScope() != DataScope.ALL && !Long.valueOf(current.userId()).equals(row.creatorUserId)) throw forbidden();
        scope.checkCurrentAction();
        return row;
    }

    private VoucherAttachmentMapper.Reservation requireNumber(VoucherBusinessScope scope, VoucherCoreRow.Voucher voucher,
        boolean lock, boolean required) {
        var number = attachments.read(scope, voucher.voucherId, lock);
        if (number == null && !required && voucher.businessNo == null) return null;
        if (number == null || number.reservationId() == null || number.reservationId() <= 0
            || !voucher.voucherId.equals(number.voucherId()) || number.businessNo() == null
            || !number.businessNo().equals(voucher.businessNo)) throw unavailable();
        return number;
    }

    // 维护附件也改变草稿修订。只允许在原期间内修改从未记账的草稿，避免绕过凭证写入门禁。
    private void checkDraft(VoucherBusinessScope scope, VoucherCoreRow.Voucher voucher, long revision) {
        if (!"草稿".equals(voucher.status) || !Integer.valueOf(0).equals(voucher.everPosted)
            || voucher.sequenceNo != null || voucher.formalNo != null && !voucher.formalNo.isBlank()
            || voucher.postedAt != null || voucher.postedBy != null && !voucher.postedBy.isBlank()) {
            throw new BusinessException(2413, "只有从未记账的可编辑草稿允许维护附件", HttpStatus.CONFLICT);
        }
        if (!Long.valueOf(revision).equals(voucher.draftRevision) || revision == Long.MAX_VALUE) throw conflict();
        if (voucher.year == null || voucher.month == null || voucher.voucherDate == null
            || voucher.voucherDate.getYear() != voucher.year || voucher.voucherDate.getMonthValue() != voucher.month
            || voucher.periodId == null || voucher.periodId.length == 0) throw unavailable();
        var periodIds = vouchers.findFormalNumberPeriodIds(scope, voucher.year, voucher.month);
        if (periodIds.size() != 1 || !Arrays.equals(voucher.periodId, periodIds.getFirst())) throw unavailable();
        periods.ensureOpenVoucherPeriod(scope, voucher.year, voucher.month, "维护凭证附件");
    }

    private void requireSameDraft(VoucherBusinessScope scope, long voucherId,
        VoucherAttachmentMapper.Reservation original, Manifest manifest, long revision) {
        var voucher = requireVisibleVoucher(scope, voucherId, EDIT);
        checkDraft(scope, voucher, revision);
        var current = requireNumber(scope, voucher, true, true);
        if (!current.reservationId().equals(original.reservationId())
            || !manifest.equals(Manifest.decode(current.manifestJson()))) throw conflict();
    }

    private long persist(BusinessWriteRoute route, VoucherBusinessScope scope, long voucherId,
        VoucherAttachmentMapper.Reservation number, Manifest updated, long revision, Link link, boolean upload) {
        requireVisibleVoucher(scope, voucherId, EDIT);
        if (attachments.save(scope, number, JSON.valueToTree(updated).toString()) != 1
            || attachments.advanceDraft(scope, voucherId, revision) != 1) throw conflict();
        var voucher = requireVisibleVoucher(scope, voucherId, EDIT);
        var current = requireNumber(scope, voucher, true, true);
        if (!Long.valueOf(revision + 1).equals(voucher.draftRevision) || !updated.equals(Manifest.decode(current.manifestJson()))) {
            throw unavailable();
        }
        var auditContext = attachmentAudit(route, upload ? "VOUCHER_ATTACHMENT_UPLOAD" : "VOUCHER_ATTACHMENT_UNLINK",
            link.attachmentId());
        return auditContext.appendSuccess(upload ? "{}" : snapshot(voucherId, link, true, Long.toString(revision)),
            snapshot(voucherId, link, upload, Long.toString(revision + 1)));
    }

    private TenantBusinessAuditWriter.Context attachmentAudit(BusinessWriteRoute route, String action, String target) {
        return audit.begin(routes.currentHomeBusinessAuditAppend(route),
            new TenantBusinessAuditWriter.ActionFacts("07", action, "凭证附件", target, action));
    }

    private static String snapshot(long voucherId, Link link, boolean active, String revision) {
        var snapshot = JSON.createObjectNode().put("voucherId", Long.toString(voucherId)).put("attachmentId", link.attachmentId())
            .put("active", active).put("draftRevision", revision);
        if (!active && link.unlink() != null) snapshot.put("reason", link.unlink().reason());
        return snapshot.toString();
    }

    int activeAttachmentCount(VoucherBusinessScope scope, VoucherCoreRow.Voucher voucher) {
        var number = requireNumber(scope, voucher, false, false);
        return number == null ? 0 : (int) Manifest.decode(number.manifestJson()).links().stream()
            .filter(link -> link.unlink() == null).count();
    }

    @FunctionalInterface
    private interface Edit {
        Result run(BusinessWriteRoute route, VoucherBusinessScope scope, VoucherCoreRow.Voucher voucher,
            VoucherAttachmentMapper.Reservation number, Manifest manifest, String actor);
    }

    public record Attachment(String attachmentId, String fileName, String contentType, int fileSize, String createdAt) {}
    public record Result(String attachmentId, String draftRevision) {}
    public record Download(String fileName, String contentType, byte[] body) {}

    private record Operation(String key, String actor, String fingerprint, String resultRevision, String occurredAt, String reason) {}
    private record Link(String attachmentId, String fileRef, String fileName, String contentType, int fileSize,
        String sha256, Operation upload, Operation unlink) {}

    private record Manifest(int formatVersion, List<Link> links) {
        static Manifest decode(String stored) {
            if (stored == null) return new Manifest(1, List.of());
            try {
                var manifest = JSON.readValue(stored, Manifest.class);
                if (manifest == null || manifest.formatVersion != 1 || manifest.links == null) throw unavailable();
                var ids = new HashSet<String>();
                var refs = new HashSet<String>();
                var operations = new HashSet<String>();
                for (Link link : manifest.links) {
                    if (link == null || !ids.add(canonicalUuid(link.attachmentId()).toString())
                        || !refs.add(canonicalUuid(link.fileRef()).toString()) || !link.fileName().equals(fileName(link.fileName()))
                        || link.fileSize() <= 0 || link.fileSize() > MAX_FILE_BYTES
                        || link.sha256() == null || !link.sha256().matches("[0-9a-f]{64}")
                        || link.contentType() == null || link.contentType().isBlank()) throw unavailable();
                    validateOperation(link.upload(), operations);
                    if (link.unlink() != null) {
                        validateOperation(link.unlink(), operations);
                        if (link.unlink().reason() == null || link.unlink().reason().isBlank()
                            || positive(link.unlink().resultRevision()) <= positive(link.upload().resultRevision())) throw unavailable();
                    }
                }
                return manifest;
            } catch (JsonProcessingException | IllegalArgumentException | NullPointerException | java.time.DateTimeException failure) {
                throw unavailable();
            } catch (BusinessException failure) {
                throw unavailable();
            }
        }

        private static void validateOperation(Operation operation, HashSet<String> operations) {
            if (operation == null || !operations.add(positive(operation.actor()) + "/" + canonicalUuid(operation.key()))
                || operation.fingerprint() == null || !operation.fingerprint().matches("[0-9a-f]{64}")
                || positive(operation.resultRevision()) < 2) throw unavailable();
            Instant.parse(operation.occurredAt());
        }

        // 复查原主体的已提交结果时保留原修订，后续编辑或解除不能改变原操作回执。
        Result replay(String key, String actor, String fingerprint) {
            for (Link link : links) {
                for (Operation operation : new Operation[]{link.upload(), link.unlink()}) {
                    if (operation == null || !key.equals(operation.key()) || !actor.equals(operation.actor())) continue;
                    if (!fingerprint.equals(operation.fingerprint())) {
                        throw new BusinessException(2407, "附件操作标识已用于不同请求", HttpStatus.CONFLICT);
                    }
                    return new Result(link.attachmentId(), operation.resultRevision());
                }
            }
            return null;
        }

        Link active(String target) {
            return links.stream().filter(link -> target.equals(link.attachmentId()) && link.unlink() == null)
                .findFirst().orElseThrow(VoucherAttachmentService::missing);
        }
    }

    private static UUID canonicalUuid(String value) {
        if (value == null || !value.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")) {
            throw invalid("附件操作标识不合法");
        }
        return UUID.fromString(value);
    }

    private static long positive(String value) {
        if (value == null || !value.matches("[1-9][0-9]{0,18}")) throw invalid("附件操作版本不合法");
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException failure) {
            throw invalid("附件操作版本不合法");
        }
    }

    private static String fileName(String name) {
        if (name == null || name.isBlank() || !StandardCharsets.UTF_8.newEncoder().canEncode(name)
            || name.chars().anyMatch(code -> code < 32 || code == 127 || code == '/' || code == '\\')
            || name.getBytes(StandardCharsets.UTF_8).length > 255) throw invalid("附件文件名不合法");
        return name;
    }

    private static String sha256(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("缺少 SHA-256 摘要算法", failure);
        }
    }

    private static BusinessException invalid(String message) {
        return new BusinessException(4001, message, HttpStatus.BAD_REQUEST);
    }

    private static BusinessException conflict() {
        return new BusinessException(2407, "凭证草稿或附件已变化，请重新读取", HttpStatus.CONFLICT);
    }

    private static BusinessException forbidden() {
        return new BusinessException(3001, "当前无权访问该凭证附件", HttpStatus.FORBIDDEN);
    }

    private static BusinessException missing() {
        return new BusinessException(2004, "凭证或可用附件不存在", HttpStatus.NOT_FOUND);
    }

    private static BusinessException unavailable() {
        return new BusinessException(1090, "凭证附件结果暂不可核，请使用原请求核实", HttpStatus.SERVICE_UNAVAILABLE);
    }
}
