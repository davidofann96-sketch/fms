package com.fms.voucher;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.audit.TenantBusinessAuditWriter;
import com.fms.common.exception.BusinessException;
import com.fms.common.file.PrivateFileStore;
import com.fms.common.file.PrivateFileStore.Reference;
import com.fms.tenant.PlatformCreationArchivePrefetcher;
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
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public final class VoucherSelectedExportService {
    private static final String ACTION = VoucherSelectedExportReceipts.PERMISSION;
    private static final String OWNER = "VOUCHER_EXPORT";
    private static final ObjectMapper JSON = new ObjectMapper();

    private final VoucherService vouchers;
    private final TenantTableRouteService routes;
    private final TenantTransactionWriteLock writeLock;
    private final VoucherSelectedExportReceipts receipts;
    private final PlatformCreationArchivePrefetcher archives;
    private final TenantBusinessAuditWriter audit;
    private final PrivateFileStore files;
    private final SqlSessionTemplate sessions;
    private final TransactionTemplate transaction;

    public VoucherSelectedExportService(VoucherService vouchers, TenantTableRouteService routes,
        TenantTransactionWriteLock writeLock, VoucherSelectedExportReceipts receipts, PlatformCreationArchivePrefetcher archives,
        TenantBusinessAuditWriter audit, PrivateFileStore files, SqlSessionTemplate sessions, PlatformTransactionManager manager) {
        this.vouchers = vouchers;
        this.routes = routes;
        this.writeLock = writeLock;
        this.receipts = receipts;
        this.archives = archives;
        this.audit = audit;
        this.files = files;
        this.sessions = sessions;
        transaction = new TransactionTemplate(manager);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public ExportResult create(String tenantCode, String requestKey, int year, Integer month, String format,
        List<JsonNode> voucherIds) {
        Request request = Request.parse(tenantCode, requestKey, year, month, format, voucherIds);
        return withOriginal(tenantCode, request.key(), (source, route, locked, scope, stored) -> {
            if (stored != null) {
                if (!stored.requestSha256().equals(request.digest()) || !stored.ids().equals(request.ids())) {
                    throw new BusinessException(4001, "导出请求标识已用于不同的选集或参数", HttpStatus.CONFLICT);
                }
                var reference = stored.reference(source.tenantId());
                try {
                    if (!files.confirmsStoredContent(ACTION, reference, reference.size(),
                        tenantId -> authorize(scope, stored, reference, tenantId))) throw missing();
                } catch (IOException failure) {
                    throw unavailable();
                }
                return stored.result();
            }
            return publish(source, route, locked, scope, request);
        });
    }

    public Download download(String exportId) {
        UUID key = key(exportId);
        return withOriginal(null, key, (source, route, locked, scope, stored) -> {
            if (stored == null) throw missing();
            Reference original = stored.reference(source.tenantId());
            try {
                byte[] body = files.download(ACTION, OWNER, exportId, original.fileRef(), original.size(),
                    tenantId -> authorize(scope, stored, original, tenantId),
                    ignored -> audit.begin(routes.currentHomeBusinessAuditAppend(route),
                        new TenantBusinessAuditWriter.ActionFacts("07", "VOUCHER_EXPORT_DOWNLOAD",
                            VoucherSelectedExportReceipts.TARGET_TYPE, exportId, "下载选中凭证"))
                        .appendSuccess("{}", JSON.createObjectNode().put("voucherCount", stored.targets().size()).toString()));
                return new Download(stored.fileName(), stored.contentType(), body);
            } catch (NoSuchFileException failure) {
                throw missing();
            } catch (IOException failure) {
                throw unavailable();
            }
        });
    }

    private ExportResult publish(VoucherSelectedExportReceipts.Source source, BusinessWriteRoute route,
        VoucherSelectedExportReceipts.Locked locked, VoucherBusinessScope scope, Request request) {
        var frozen = vouchers.exportSelectedInScope(scope, request.year(), request.month(), request.format(), request.ids());
        var file = frozen.file();
        byte[] bytes = "excel".equals(request.format()) ? Base64.getDecoder().decode(file.content())
            : file.content().getBytes(StandardCharsets.UTF_8);
        try {
            var reference = files.describe(source.tenantId(), OWNER, request.key().toString(), UUID.randomUUID(),
                Instant.now().truncatedTo(ChronoUnit.MILLIS).plus(15, ChronoUnit.MINUTES), bytes, bytes.length);
            var stored = new Receipt(1, request.key().toString(), request.digest(), request.year(), request.month(),
                request.format(), frozen.targets(), file.fileName(), reference.fileRef().toString(),
                reference.expiresAt().toString(), reference.size(), reference.sha256());
            files.publish(ACTION, reference, bytes, bytes.length,
                tenantId -> authorize(scope, stored, reference, tenantId),
                ignored -> audit.begin(routes.currentHomeBusinessAuditAppend(route),
                    new TenantBusinessAuditWriter.ActionFacts("07", VoucherSelectedExportReceipts.AUDIT_ACTION,
                        VoucherSelectedExportReceipts.TARGET_TYPE, VoucherSelectedExportReceipts.TARGET_CODE,
                        VoucherSelectedExportReceipts.AUDIT_ACTION))
                    .appendVoucherSelectedExport(locked.prepareAppend(JSON.valueToTree(stored).toString())));
            return stored.result();
        } catch (IOException failure) {
            throw unavailable();
        } finally {
            Arrays.fill(bytes, (byte) 0);
        }
    }

    private Reference authorize(VoucherBusinessScope scope, Receipt stored, Reference reference, long tenantId) {
        if (tenantId != reference.tenantId()) throw denied();
        var current = vouchers.currentExportTargets(scope, stored.year(), stored.month(), stored.ids());
        if (current.size() != stored.targets().size()) throw denied();
        for (int index = 0; index < current.size(); index++) {
            if (!stored.targets().get(index).mayDeliverTo(current.get(index))) throw denied();
        }
        return reference;
    }

    private <T> T withOriginal(String tenantCode, UUID key, Work<T> work) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) throw unavailable();
        var source = transaction.execute(status -> receipts.source(tenantCode, key));
        if (source == null) throw unavailable();
        var archive = archives.prefetchVoucherSelectedExport(source);
        T result = transaction.execute(status -> {
            var route = routes.currentExclusiveWrite();
            writeLock.lock(route.getTenantCode());
            var locked = receipts.locked(source, route, sessions);
            try (var scope = routes.currentVoucherBusiness(source.tenantCode(), VoucherBusinessAction.VOUCHER_EXPORT)) {
                String snapshot = locked.lookup(archive);
                var stored = snapshot == null ? null : Receipt.decode(key, source.tenantCode(), snapshot);
                return work.run(source, route, locked, scope, stored);
            }
        });
        if (result == null) throw unavailable();
        return result;
    }

    @FunctionalInterface
    private interface Work<T> {
        T run(VoucherSelectedExportReceipts.Source source, BusinessWriteRoute route, VoucherSelectedExportReceipts.Locked locked,
            VoucherBusinessScope scope, Receipt stored);
    }

    public record ExportResult(String exportId, String expiresAt, String downloadUrl) {}
    public record Download(String fileName, String contentType, byte[] body) {}

    private record Request(UUID key, int year, Integer month, String format, List<Long> ids, String digest) {
        private static Request parse(String tenantCode, String requestKey, int year, Integer month, String format,
            List<JsonNode> input) {
            if (tenantCode == null || tenantCode.isBlank() || year < 1 || year > 9999
                || month != null && (month < 1 || month > 12) || input == null || input.isEmpty()) throw invalid();
            if (!"csv".equals(format) && !"excel".equals(format)) throw invalid();
            var canonical = JSON.createObjectNode().put("year", year).put("month", month).put("format", format);
            var frozen = canonical.putArray("voucherIds");
            var ids = new ArrayList<Long>();
            var seen = new HashSet<Long>();
            for (var id : input) {
                String raw = id == null ? null : id.textValue();
                long value = positiveId(raw);
                if (!seen.add(value)) throw invalid();
                frozen.add(raw);
                ids.add(value);
            }
            return new Request(VoucherSelectedExportService.key(requestKey), year, month, format, List.copyOf(ids),
                sha256(canonical.toString()));
        }
    }

    private record Receipt(int formatVersion, String exportId, String requestSha256, int year, Integer month,
        String format, List<VoucherService.ExportTarget> targets, String fileName, String fileRef,
        String expiresAt, int size, String sha256) {
        static Receipt decode(UUID expectedId, String tenantCode, String snapshot) {
            try {
                var receipt = JSON.readValue(snapshot, Receipt.class);
                if (receipt == null || receipt.formatVersion != 1 || !expectedId.toString().equals(receipt.exportId)
                    || receipt.requestSha256 == null || !receipt.requestSha256.matches("[0-9a-f]{64}")
                    || receipt.year < 1 || receipt.year > 9999 || receipt.month != null && (receipt.month < 1 || receipt.month > 12)
                    || !("csv".equals(receipt.format) || "excel".equals(receipt.format))
                    || receipt.targets == null || receipt.targets.isEmpty() || receipt.size <= 0
                    || receipt.sha256 == null || !receipt.sha256.matches("[0-9a-f]{64}")) throw unavailable();
                String month = receipt.month == null ? "-all" : String.format(java.util.Locale.ROOT, "%02d", receipt.month);
                String suffix = "excel".equals(receipt.format) ? "xlsx" : "csv";
                if (!("vouchers-" + tenantCode + "-" + receipt.year + month + "." + suffix).equals(receipt.fileName)) {
                    throw unavailable();
                }
                var ids = new HashSet<Long>();
                for (var target : receipt.targets) {
                    if (target == null || target.debit() == null || target.credit() == null
                        || !ids.add(positiveId(target.voucherId()))) throw unavailable();
                }
                UUID.fromString(receipt.fileRef);
                Instant.parse(receipt.expiresAt);
                return receipt;
            } catch (JsonProcessingException | IllegalArgumentException | NullPointerException | java.time.DateTimeException failure) {
                throw unavailable();
            } catch (BusinessException failure) {
                throw unavailable();
            }
        }

        List<Long> ids() { return targets.stream().map(target -> positiveId(target.voucherId())).toList(); }

        Reference reference(long tenantId) {
            var expiry = Instant.parse(expiresAt);
            if (!expiry.isAfter(Instant.now())) {
                throw new BusinessException(4001, "原导出文件已过期，请重新导出", HttpStatus.GONE);
            }
            return new Reference(tenantId, OWNER, exportId, UUID.fromString(fileRef), expiry, size, sha256);
        }

        ExportResult result() {
            return new ExportResult(exportId, expiresAt, "/api/v1/vouchers/exports/" + exportId + "/file");
        }

        String contentType() {
            return "excel".equals(format) ? "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" : "text/csv;charset=utf-8";
        }
    }

    private static long positiveId(String raw) {
        if (raw == null || !raw.matches("[1-9][0-9]{0,18}")) throw invalid();
        try {
            return Long.parseLong(raw);
        } catch (NumberFormatException invalid) {
            throw invalid();
        }
    }

    private static UUID key(String raw) {
        if (raw == null || !raw.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")) throw invalid();
        return UUID.fromString(raw);
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("缺少 SHA-256 摘要算法", failure);
        }
    }

    private static BusinessException invalid() {
        return new BusinessException(4001, "凭证导出参数无效", HttpStatus.BAD_REQUEST);
    }

    private static BusinessException denied() {
        return new BusinessException(3001, "原选集或字段当前不可导出", HttpStatus.FORBIDDEN);
    }

    private static BusinessException missing() {
        return new BusinessException(2004, "原导出文件不可用", HttpStatus.NOT_FOUND);
    }

    private static BusinessException unavailable() {
        return new BusinessException(1090, "凭证导出结果暂不可核，请使用原请求核实", HttpStatus.SERVICE_UNAVAILABLE);
    }
}
