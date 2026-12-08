package com.fms.external;

import com.fms.common.exception.BusinessException;
import com.fms.external.ExternalDocumentAggregateRepository.ExternalDocumentAggregate;
import com.fms.external.ExternalDocumentVersionRepository.ExternalDocumentVersion;
import com.fms.external.ExternalRequestEventRepository.ExternalRequestEvent;
import com.fms.external.ExternalVoucherLinkRepository.ExternalVoucherLink;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class ExternalReconciliationService {
    private final ExternalDocumentAggregateRepository documents;
    private final ExternalDocumentVersionRepository versions;
    private final ExternalRequestEventRepository requestEvents;
    private final ExternalVoucherLinkRepository voucherLinks;

    ExternalReconciliationService(
        ExternalDocumentAggregateRepository documents,
        ExternalDocumentVersionRepository versions,
        ExternalRequestEventRepository requestEvents,
        ExternalVoucherLinkRepository voucherLinks
    ) {
        this.documents = documents;
        this.versions = versions;
        this.requestEvents = requestEvents;
        this.voucherLinks = voucherLinks;
    }

    @Transactional(readOnly = true)
    ReconciliationReport reconcile(String tenantCode, String sourceCode, String sourceNo) {
        if (blank(tenantCode) || blank(sourceCode) || blank(sourceNo)) {
            throw new BusinessException(5003, "企业、来源和来源单号不能为空", HttpStatus.BAD_REQUEST);
        }
        ExternalDocumentAggregate aggregate = documents.findAggregate(
            tenantCode.trim(), sourceCode.trim(), sourceNo.trim()
        ).orElseThrow(() -> new BusinessException(5004, "外部单据不存在", HttpStatus.NOT_FOUND));
        List<ExternalDocumentVersion> persistedVersions = versions.findByDocumentId(aggregate.id());
        List<ExternalVoucherLink> persistedLinks = voucherLinks.findByDocumentId(aggregate.id());
        List<ReconciliationIssue> issues = new ArrayList<>();

        boolean contiguous = persistedVersions.size() == aggregate.currentVersion();
        for (int index = 0; index < persistedVersions.size(); index++) {
            contiguous &= persistedVersions.get(index).sourceVersion() == index + 1;
        }
        if (!contiguous) {
            issues.add(new ReconciliationIssue(
                "VERSION_CHAIN_MISMATCH",
                "当前版本与已持久化版本链不一致",
                "进入异常中心核对请求事件和版本写入"
            ));
        }

        for (ExternalDocumentVersion version : persistedVersions) {
            ExternalRequestEvent event = requestEvents.findById(version.requestEventId()).orElse(null);
            if (event == null || !event.tenantCode().equals(tenantCode) ||
                !event.sourceCode().equals(sourceCode) || !event.sourceNo().equals(sourceNo) ||
                event.sourceVersion() != version.sourceVersion()) {
                issues.add(new ReconciliationIssue(
                    "REQUEST_CHAIN_MISMATCH",
                    "版本 " + version.sourceVersion() + " 的请求事件缺失或范围不一致",
                    "进入异常中心核对不可变请求事件"
                ));
            }
        }

        Set<Long> linkedVoucherIds = new HashSet<>();
        persistedLinks.forEach(link -> linkedVoucherIds.add(link.voucherId()));
        if (aggregate.currentVoucherId() == null || !linkedVoucherIds.contains(aggregate.currentVoucherId())) {
            issues.add(new ReconciliationIssue(
                "CURRENT_VOUCHER_NOT_LINKED",
                "当前凭证未出现在凭证血缘中",
                "进入异常中心核对凭证生成事务"
            ));
        }

        return new ReconciliationReport(
            aggregate.id(), tenantCode, sourceCode, sourceNo, aggregate.currentVersion(),
            persistedVersions.size(), persistedLinks.size(), aggregate.currentVoucherId(),
            issues.isEmpty(), List.copyOf(issues)
        );
    }

    private boolean blank(String value) {
        return value == null || value.isBlank();
    }

    record ReconciliationReport(
        long documentId,
        String tenantCode,
        String sourceCode,
        String sourceNo,
        int currentVersion,
        int persistedVersionCount,
        int voucherLinkCount,
        Long currentVoucherId,
        boolean consistent,
        List<ReconciliationIssue> issues
    ) {
        ReconciliationReport {
            issues = List.copyOf(issues);
        }
    }

    record ReconciliationIssue(String code, String message, String suggestedAction) {
    }
}
