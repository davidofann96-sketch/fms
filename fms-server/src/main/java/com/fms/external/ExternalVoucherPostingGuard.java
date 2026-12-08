package com.fms.external;

import com.fms.common.exception.BusinessException;
import java.util.function.LongPredicate;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ExternalVoucherPostingGuard {
    private final ExternalVoucherLinkRepository voucherLinks;
    private final ExternalDocumentVersionRepository versions;
    private final ExternalDocumentAggregateRepository documents;

    ExternalVoucherPostingGuard(
        ExternalVoucherLinkRepository voucherLinks,
        ExternalDocumentVersionRepository versions,
        ExternalDocumentAggregateRepository documents
    ) {
        this.voucherLinks = voucherLinks;
        this.versions = versions;
        this.documents = documents;
    }

    public void requirePostingAllowed(long voucherId, String tenantCode, LongPredicate isPosted) {
        var link = voucherLinks.findByVoucherId(voucherId).orElse(null);
        if (link == null) return;
        var version = versions.findById(link.documentVersionId())
            .orElseThrow(() -> broken("外部单据版本血缘缺失"));
        var document = documents.findById(version.documentId())
            .orElseThrow(() -> broken("外部单据聚合血缘缺失"));
        if (!document.tenantCode().equals(tenantCode)) {
            throw new BusinessException(4882, "无权操作其他企业的外部凭证", HttpStatus.FORBIDDEN);
        }
        if (!"REPLACEMENT".equals(link.linkType())) return;
        long reversalId = siblingVoucher(link.documentVersionId(), "REVERSAL");
        if (!isPosted.test(reversalId)) {
            throw new BusinessException(4881, "红冲凭证必须先记账，新版凭证才允许记账", HttpStatus.CONFLICT);
        }
    }

    @Transactional
    public void afterPosted(long voucherId, String tenantCode, LongPredicate isPosted) {
        var link = voucherLinks.findByVoucherId(voucherId).orElse(null);
        if (link == null) return;
        var version = versions.findById(link.documentVersionId())
            .orElseThrow(() -> broken("外部单据版本血缘缺失"));
        var document = documents.findById(version.documentId())
            .orElseThrow(() -> broken("外部单据聚合血缘缺失"));
        if (!document.tenantCode().equals(tenantCode)) {
            throw new BusinessException(4882, "无权操作其他企业的外部凭证", HttpStatus.FORBIDDEN);
        }
        if ("REVERSAL".equals(link.linkType()) &&
            ExternalDocumentState.CANCEL_PENDING.name().equals(document.documentStatus())) {
            boolean changed = documents.compareAndSetState(
                document.id(), document.currentVersion(), ExternalDocumentState.CANCEL_PENDING.name(),
                ExternalDocumentState.CANCELLED.name()
            );
            if (!changed) throw broken("外部撤销状态并发冲突");
            return;
        }
        if ("REPLACEMENT".equals(link.linkType()) &&
            ExternalDocumentState.CHANGE_PENDING.name().equals(document.documentStatus())) {
            long reversalId = siblingVoucher(link.documentVersionId(), "REVERSAL");
            if (!isPosted.test(reversalId)) {
                throw new BusinessException(4881, "红冲凭证尚未记账，不能完成新版变更", HttpStatus.CONFLICT);
            }
            boolean changed = documents.compareAndSetState(
                document.id(), document.currentVersion(), ExternalDocumentState.CHANGE_PENDING.name(),
                ExternalDocumentState.ACTIVE.name()
            );
            if (!changed) throw broken("外部变更状态并发冲突");
        }
    }

    private long siblingVoucher(long documentVersionId, String linkType) {
        return voucherLinks.findByDocumentVersionId(documentVersionId).stream()
            .filter(item -> linkType.equals(item.linkType()))
            .mapToLong(ExternalVoucherLinkRepository.ExternalVoucherLink::voucherId)
            .findFirst()
            .orElseThrow(() -> broken("外部凭证血缘缺少" + linkType));
    }

    private BusinessException broken(String message) {
        return new BusinessException(4883, message, HttpStatus.CONFLICT);
    }
}
