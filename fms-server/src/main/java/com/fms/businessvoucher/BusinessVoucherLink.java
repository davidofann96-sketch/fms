package com.fms.businessvoucher;

import java.time.LocalDateTime;
import java.util.Objects;

public record BusinessVoucherLink(
    long linkId,
    String tenantCode,
    String businessType,
    long businessId,
    String businessAction,
    long voucherId,
    String linkStatus,
    long businessRevision,
    long voucherRevision,
    String differenceStatus,
    LocalDateTime createdAt,
    LocalDateTime updatedAt
) {
    public boolean manualModified() {
        return voucherRevision > businessRevision || "DIFFERENT".equals(differenceStatus);
    }

    public BusinessVoucherLink withVoucherStatus(String status) {
        return withVoucherStatus(status, LocalDateTime.now());
    }

    BusinessVoucherLink withVoucherStatus(String status, LocalDateTime changedAt) {
        return new BusinessVoucherLink(linkId, tenantCode, businessType, businessId, businessAction, voucherId, status,
            businessRevision, voucherRevision, differenceStatus, createdAt, changedAt);
    }

    public BusinessVoucherLink withVoucherChanged() {
        return withVoucherChanged(LocalDateTime.now());
    }

    BusinessVoucherLink withVoucherChanged(LocalDateTime changedAt) {
        return new BusinessVoucherLink(linkId, tenantCode, businessType, businessId, businessAction, voucherId, linkStatus,
            businessRevision, Math.incrementExact(voucherRevision), "DIFFERENT", createdAt, changedAt);
    }

    public BusinessVoucherLink withBusinessChanged() {
        return new BusinessVoucherLink(linkId, tenantCode, businessType, businessId, businessAction, voucherId, linkStatus,
            businessRevision + 1, voucherRevision, "DIFFERENT", createdAt, LocalDateTime.now());
    }

    public BusinessVoucherLink synchronizedRevisions() {
        long revision = Math.incrementExact(Math.max(businessRevision, voucherRevision));
        return new BusinessVoucherLink(linkId, tenantCode, businessType, businessId, businessAction, voucherId, linkStatus,
            revision, revision, "NONE", createdAt, LocalDateTime.now());
    }

    /** 同步可以改变凭证状态，但须保持原业务关联，并推进两侧修订。 */
    public boolean hasSynchronizedRevisionFrom(BusinessVoucherLink before) {
        long previousRevision = Math.max(before.businessRevision(), before.voucherRevision());
        return linkId > 0 && linkId == before.linkId() && voucherId > 0 && voucherId == before.voucherId()
            && businessId == before.businessId() && Objects.equals(tenantCode, before.tenantCode())
            && Objects.equals(businessType, before.businessType()) && Objects.equals(businessAction, before.businessAction())
            && previousRevision != Long.MAX_VALUE && businessRevision > 0 && businessRevision == previousRevision + 1
            && voucherRevision == businessRevision && "NONE".equals(differenceStatus);
    }
}
