package com.fms.asset;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.asset.AssetCategoryStatusReceipts.Item;
import com.fms.asset.AssetCategoryStatusReceipts.Outcome;
import com.fms.audit.TenantAssetFundBusinessAudit;
import com.fms.common.exception.BusinessException;
import com.fms.tenant.PlatformCreationArchivePrefetcher;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantTableRouteService;
import com.fms.tenant.TenantTableRouteService.AssetBusinessAction;
import com.fms.tenant.TenantTransactionWriteLock;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public final class AssetCategoryBatchStatusService {
    private static final ObjectMapper JSON = new ObjectMapper();

    private final AssetCategoryService categories;
    private final AssetCategoryStatusReceipts receipts;
    private final PlatformCreationArchivePrefetcher archives;
    private final TenantTableRouteService routes;
    private final TenantTransactionWriteLock writeLock;
    private final SqlSessionTemplate sessions;
    private final TenantAssetFundBusinessAudit audit;
    private final TransactionTemplate transaction;

    public AssetCategoryBatchStatusService(AssetCategoryService categories, AssetCategoryStatusReceipts receipts,
        PlatformCreationArchivePrefetcher archives, TenantTableRouteService routes, TenantTransactionWriteLock writeLock,
        SqlSessionTemplate sessions, TenantAssetFundBusinessAudit audit, PlatformTransactionManager transactionManager) {
        this.categories = categories;
        this.receipts = receipts;
        this.archives = archives;
        this.routes = routes;
        this.writeLock = writeLock;
        this.sessions = sessions;
        this.audit = audit;
        transaction = new TransactionTemplate(transactionManager);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public Outcome submit(JsonNode body) {
        Request request = Request.parse(body);
        return execute(request.tenantCode(), request.operationId(), request);
    }

    public Outcome result(String tenantCode, String operationId) {
        requireOperationId(operationId);
        return execute(tenantCode, operationId, null);
    }

    private Outcome execute(String tenantCode, String operationId, Request request) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new TenantLifecycleFenceException("资产分类原结果归档须在主事务外预取");
        }
        try {
            var source = transaction.execute(status -> receipts.source(tenantCode, operationId));
            if (source == null) return Outcome.unknown(operationId);
            var archive = archives.prefetchAssetCategoryStatus(source);
            return transaction.execute(status -> {
                var route = routes.currentExclusiveWrite();
                writeLock.lock(route.getTenantCode());
                try (var scope = routes.currentAssetBusiness(route, AssetBusinessAction.CATEGORY_MANAGE)) {
                    scope.requireFullCategoryImpactScope();
                    var proof = receipts.locked(source, route, sessions);
                    var receipt = proof.lookup(archive);
                    if (receipt != null) {
                        var originalIds = receipt.items().stream().map(Item::categoryId).toList();
                        if (!categories.hasBatchTargets(scope, originalIds)) return Outcome.unknown(operationId);
                        if (request != null && (!request.digest().equals(receipt.requestSha256())
                            || !request.categoryIds().equals(originalIds) || receipt.items().getFirst().enabled() != request.enabled())) {
                            throw new BusinessException(4509, "该操作标识已用于不同的资产分类启停请求", HttpStatus.CONFLICT);
                        }
                        scope.checkCurrentAction();
                        proof.requireCurrent(sessions, source);
                        return Outcome.committed(operationId, receipt.items());
                    }
                    if (request == null) return Outcome.unknown(operationId);

                    var items = categories.applyBatchStatus(scope, request.categoryIds(), request.enabled(), request.expectedImpact());
                    var append = proof.prepareAppend(request.digest(), items);
                    audit.beginAsset(scope, AssetCategoryStatusReceipts.AUDIT_ACTION, AssetCategoryStatusReceipts.TARGET_TYPE,
                        AssetCategoryStatusReceipts.TARGET_CODE).appendAssetCategoryStatus(append);
                    scope.checkCurrentAction();
                    proof.requireCurrent(sessions, source);
                    return Outcome.committed(operationId, items);
                }
            });
        } catch (TenantLifecycleFenceException | DataAccessException | TransactionException unavailable) {
            return Outcome.unknown(operationId);
        }
    }

    private record Request(String tenantCode, boolean enabled, List<String> categoryIds, String expectedImpact,
        String operationId, String digest) {
        private static Request parse(JsonNode body) {
            if (body == null || !body.isObject()) throw invalid("资产分类批量启停请求无效");
            String tenantCode = body.path("tenantCode").textValue();
            if (tenantCode == null || tenantCode.isBlank()) throw invalid("请选择企业");
            var enabled = body.path("enabled");
            if (!enabled.isBoolean()) throw invalid("请选择启用或停用");
            var ids = body.path("categoryIds");
            if (!ids.isArray() || ids.isEmpty()) throw invalid("请选择资产分类");
            var seen = new HashSet<String>();
            var categoryIds = new ArrayList<String>();
            for (var id : ids) {
                String value = id.textValue();
                if (!AssetCategoryStatusReceipts.validCategoryId(value) || !seen.add(value)) {
                    throw invalid("请选择不同的有效资产分类");
                }
                categoryIds.add(value);
            }
            String expectedImpact = body.path("expectedImpact").textValue();
            if (expectedImpact == null || !expectedImpact.matches("[0-9a-f]{64}")) {
                throw invalid("请先查看资产分类影响再提交");
            }
            String operationId = body.path("operationId").textValue();
            requireOperationId(operationId);
            var canonical = JSON.createObjectNode().put("enabled", enabled.booleanValue()).put("expectedImpact", expectedImpact);
            var targets = canonical.putArray("categoryIds");
            categoryIds.forEach(targets::add);
            return new Request(tenantCode, enabled.booleanValue(), List.copyOf(categoryIds), expectedImpact, operationId,
                AssetCategoryService.impactDigest(canonical));
        }
    }

    private static void requireOperationId(String operationId) {
        if (operationId == null || operationId.isBlank() || !StandardCharsets.UTF_8.newEncoder().canEncode(operationId)) {
            throw invalid("资产分类批量启停操作标识无效");
        }
    }

    private static BusinessException invalid(String message) {
        return new BusinessException(4509, message, HttpStatus.BAD_REQUEST);
    }
}
