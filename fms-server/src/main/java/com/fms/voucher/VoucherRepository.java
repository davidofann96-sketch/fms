package com.fms.voucher;

import java.util.List;
import java.util.Optional;

public interface VoucherRepository {
    VoucherRecord save(VoucherRecord record);

    Optional<VoucherRecord> find(long voucherId);

    List<VoucherRecord> findByTenantAndPeriod(String tenantCode, int year, int month);

    List<VoucherRecord> findByTenant(String tenantCode);

    long nextVoucherId();

    long nextEntryId();

    int nextInternalSequence(String tenantCode, int year, int month);

    int nextFormalSequence(String tenantCode, int year, int month, String voucherType, String numberRule);

    int maxFormalSequence(String tenantCode, int year, int month, String voucherType);

    VoucherTemplateRecord saveTemplate(VoucherTemplateRecord record);

    List<VoucherTemplateRecord> findTemplates(String tenantCode);

    Optional<VoucherTemplateRecord> findTemplate(long templateId);

    void deleteTemplate(long templateId);

    long nextTemplateId();

    VoucherSummaryRecord saveSummary(VoucherSummaryRecord record);

    Optional<VoucherSummaryRecord> findSummary(long summaryId);

    Optional<VoucherSummaryRecord> findSummaryByText(String tenantCode, String summaryText);

    List<VoucherSummaryRecord> findSummaries(String tenantCode, String keyword, boolean includeDisabled);

    long nextSummaryId();

    VoucherTypeRecord saveType(VoucherTypeRecord record);

    Optional<VoucherTypeRecord> findType(String tenantCode, String typeCode);

    List<VoucherTypeRecord> findTypes(String tenantCode);

    void clear();
}
