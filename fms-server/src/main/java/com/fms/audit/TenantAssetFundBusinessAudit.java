package com.fms.audit;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fms.asset.AssetDepreciationPostingService.DepreciationAuditProof;
import com.fms.asset.AssetDisposalService.DisposalCreatedAuditProof;
import com.fms.asset.FixedAssetPostingService.PostingVoucherAuditProof;
import com.fms.tenant.TenantTableRouteService;
import com.fms.tenant.TenantTableRouteService.AssetBusinessScope;
import com.fms.tenant.TenantTableRouteService.FundBusinessScope;
import java.util.Objects;
import org.springframework.stereotype.Service;

/** 固定资产与资金模块的受限普通用户审计适配器。 */
@Service
public final class TenantAssetFundBusinessAudit {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final TenantBusinessAuditWriter writer;
    private final TenantTableRouteService routes;

    public TenantAssetFundBusinessAudit(TenantBusinessAuditWriter writer, TenantTableRouteService routes) {
        this.writer = Objects.requireNonNull(writer);
        this.routes = Objects.requireNonNull(routes);
    }

    public void appendAsset(AssetBusinessScope scope, String action, String targetType, String targetCode,
        Snapshot before, Snapshot after) {
        appendAsset(scope, action, targetType, targetCode, action, before, after);
    }

    public void appendAsset(AssetBusinessScope scope, String action, String targetType, String targetCode,
        String summary, Snapshot before, Snapshot after) {
        append(routes.currentHomeBusinessAuditAppend(scope), "11", action, targetType, targetCode, summary, before, after);
    }

    public TenantBusinessAuditWriter.Context beginAsset(AssetBusinessScope scope, String action, String targetType, String targetCode) {
        return writer.begin(routes.currentHomeBusinessAuditAppend(scope),
            new TenantBusinessAuditWriter.ActionFacts("11", action, targetType, targetCode, action));
    }

    public void appendAssetSuccess(TenantBusinessAuditWriter.Context context, Snapshot before, Snapshot after) {
        context.appendSuccess(json(before), json(after));
    }

    public void appendAssetDisposalSuccess(TenantBusinessAuditWriter.Context context,
        DisposalCreatedAuditProof proof, Snapshot before, Snapshot after) {
        context.appendAssetDisposalSuccess(proof, json(before), json(after));
    }

    public void appendAssetPostingSuccess(TenantBusinessAuditWriter.Context context,
        PostingVoucherAuditProof proof, Snapshot before, Snapshot after) {
        context.appendAssetPostingSuccess(proof, json(before), json(after));
    }

    public void appendDepreciationSuccess(TenantBusinessAuditWriter.Context context,
        DepreciationAuditProof proof, Snapshot before, Snapshot after) {
        appendDepreciationSuccess(context, proof, before, after, null);
    }

    public void appendDepreciationSuccess(TenantBusinessAuditWriter.Context context,
        DepreciationAuditProof proof, Snapshot before, Snapshot after,
        com.fms.tenant.PlatformCreationArchivePrefetcher.TenantBusinessArchive archive) {
        context.appendDepreciationSuccess(proof, json(before), json(after), archive);
    }

    /** 原事务先登记必须完成的固定审计，真实写入后才冻结快照。 */
    public PendingAssetCancellation beginDepreciationBatchCancellation(AssetBusinessScope scope, long batchId) {
        return beginCancellation(scope, batchId, "固定资产折旧撤销", "固定资产折旧");
    }

    public PendingAssetCancellation beginDepreciationTaskCancellation(AssetBusinessScope scope, long taskId) {
        return beginCancellation(scope, taskId, "撤销折旧任务", "折旧任务");
    }

    private PendingAssetCancellation beginCancellation(AssetBusinessScope scope, long targetId,
        String action, String targetType) {
        if (targetId <= 0) throw new IllegalArgumentException("折旧撤销审计目标无效");
        var context = writer.begin(routes.currentHomeBusinessAuditAppend(scope),
            new TenantBusinessAuditWriter.ActionFacts("11", action, targetType, Long.toString(targetId), action));
        return new PendingAssetCancellation(context);
    }

    public static final class PendingAssetCancellation {
        private final TenantBusinessAuditWriter.Context context;
        private boolean prepared;

        private PendingAssetCancellation(TenantBusinessAuditWriter.Context context) {
            this.context = context;
        }

        public PreparedAssetCancellation prepare(Snapshot before, Snapshot after) {
            return prepare(before, after, null);
        }

        public PreparedAssetCancellation prepare(Snapshot before, Snapshot after, DepreciationAuditProof proof) {
            return prepare(before, after, proof, null);
        }

        public PreparedAssetCancellation prepare(Snapshot before, Snapshot after, DepreciationAuditProof proof,
            com.fms.tenant.PlatformCreationArchivePrefetcher.TenantBusinessArchive archive) {
            if (prepared) throw new IllegalStateException("折旧撤销审计已准备");
            prepared = true;
            String beforeSnapshot = json(before);
            String afterSnapshot = json(after);
            return new PreparedAssetCancellation(proof == null
                ? () -> context.appendSuccess(beforeSnapshot, afterSnapshot)
                : () -> context.appendDepreciationSuccess(proof, beforeSnapshot, afterSnapshot, archive));
        }
    }

    public static final class PreparedAssetCancellation {
        private final Runnable append;
        private boolean consumed;

        private PreparedAssetCancellation(Runnable append) {
            this.append = append;
        }

        public void append() {
            if (consumed) throw new IllegalStateException("折旧撤销审计已使用");
            consumed = true;
            append.run();
        }
    }

    public TenantBusinessAuditWriter.Context beginAssetSaveAutoPosting(AssetBusinessScope scope, long assetId) {
        return writer.beginAssetSaveAutoPosting(routes.currentHomeBusinessAuditAppend(scope), assetId);
    }

    public long appendAssetSaveAutoPostingSuccess(TenantBusinessAuditWriter.Context context,
        Snapshot before, Snapshot after) {
        return Objects.requireNonNull(context, "资产保存自动制证审计上下文不能为空")
            .appendAssetSaveAutoPostingSuccess(json(before), json(after));
    }

    public long appendAssetSaveAutoPostingFailure(TenantBusinessAuditWriter.FailureIntent intent) {
        return writer.appendAssetSaveAutoPostingFailure(intent);
    }

    public void appendFund(FundBusinessScope scope, String action, String targetType, String targetCode,
        Snapshot before, Snapshot after) {
        appendFund(scope, action, targetType, targetCode, action, before, after);
    }

    public void appendFund(FundBusinessScope scope, String action, String targetType, String targetCode,
        String summary, Snapshot before, Snapshot after) {
        append(routes.currentHomeBusinessAuditAppend(scope), "12", action, targetType, targetCode, summary, before, after);
    }

    public TenantBusinessAuditWriter.Context beginFund(FundBusinessScope scope, String action, String targetType, String targetCode) {
        return writer.begin(routes.currentHomeBusinessAuditAppend(scope),
            new TenantBusinessAuditWriter.ActionFacts("12", action, targetType, targetCode, action));
    }

    private void append(TenantTableRouteService.BusinessAuditAppendScope scope, String moduleCode, String action,
        String targetType, String targetCode, String summary, Snapshot before, Snapshot after) {
        writer.begin(scope, new TenantBusinessAuditWriter.ActionFacts(
            moduleCode, action, targetType, targetCode, summary)).appendSuccess(json(before), json(after));
    }

    static String json(Snapshot snapshot) {
        Objects.requireNonNull(snapshot, "审计快照不能为空");
        ObjectNode node = JSON.createObjectNode();
        if (snapshot.status() != null) node.put("status", snapshot.status());
        if (snapshot.revision() != null) node.put("revision", snapshot.revision());
        if (snapshot.voucherId() != null) node.put("voucherId", Long.toString(snapshot.voucherId()));
        return node.toString();
    }

    /** 快照只允许保存真实状态、规则修订号及实际凭证主键。 */
    public record Snapshot(String status, Integer revision, Long voucherId) {
        public Snapshot {
            if (status != null && (status.isBlank() || status.codePointCount(0, status.length()) > 64
                || !java.nio.charset.StandardCharsets.UTF_8.newEncoder().canEncode(status))) {
                throw new IllegalArgumentException("企业业务审计状态无效");
            }
            if (revision != null && revision <= 0) throw new IllegalArgumentException("企业业务审计修订号无效");
            if (voucherId != null && voucherId <= 0) throw new IllegalArgumentException("企业业务审计凭证ID无效");
        }

        public static Snapshot empty() { return new Snapshot(null, null, null); }
    }
}
