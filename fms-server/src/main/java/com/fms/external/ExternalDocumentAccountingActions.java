package com.fms.external;

import com.fms.tenant.TenantLifecycleFenceException;
import java.util.Map;

/**
 * 外部单据状态机对会计凭证的最小操作接口。
 * 实现由已鉴权、已完成规则和映射校验的调用方提供。
 */
interface ExternalDocumentAccountingActions {
    /**
     * Whether the resolved document type is a business-reference type.
     * Reference-only events keep their own version and attachment history but
     * must not call any voucher operation. Existing accounting adapters remain
     * voucher-producing by default for compatibility.
     */
    default boolean referenceOnly() {
        return false;
    }

    VoucherSnapshot createPending();

    default VoucherSnapshot createPending(ExternalDocumentCommandService.VoucherWriteTarget target) {
        return createPending();
    }

    VoucherSnapshot detail(long voucherId);

    /** 生产凭证读取只消费Command签发的固定目标。 */
    default VoucherSnapshot detail(ExternalDocumentCommandService.VoucherReadTarget target) {
        throw new TenantLifecycleFenceException("凭证读取目标尚未绑定到会计读取能力");
    }

    VoucherSnapshot update(long voucherId);

    default VoucherSnapshot update(ExternalDocumentCommandService.VoucherWriteTarget target) {
        return update(requireVoucherId(target));
    }

    VoucherSnapshot voidVoucher(long voucherId);

    default VoucherSnapshot voidVoucher(ExternalDocumentCommandService.VoucherWriteTarget target) {
        return voidVoucher(requireVoucherId(target));
    }

    VoucherSnapshot createReversal(long voucherId);

    default VoucherSnapshot createReversal(ExternalDocumentCommandService.VoucherWriteTarget target) {
        return createReversal(requireVoucherId(target));
    }

    VoucherSnapshot createReplacement();

    default VoucherSnapshot createReplacement(ExternalDocumentCommandService.VoucherWriteTarget target) {
        return createReplacement();
    }

    private static long requireVoucherId(ExternalDocumentCommandService.VoucherWriteTarget target) {
        if (target == null || target.expectedVoucherId() == null || target.expectedVoucherId() <= 0) {
            throw new TenantLifecycleFenceException("凭证写入目标没有已核实的当前凭证关联");
        }
        return target.expectedVoucherId();
    }

    default Object ruleSnapshot() {
        return Map.of();
    }

    default Object subjectSnapshot() {
        return Map.of();
    }

    default Object mappingSnapshot() {
        return Map.of();
    }

    record VoucherSnapshot(
        long voucherId,
        String businessNo,
        String voucherNo,
        String status,
        int year,
        int month
    ) {
    }
}
