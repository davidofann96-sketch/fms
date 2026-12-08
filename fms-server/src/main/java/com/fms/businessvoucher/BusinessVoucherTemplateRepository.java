package com.fms.businessvoucher;

import java.util.List;
import java.util.Optional;

public interface BusinessVoucherTemplateRepository {
    long nextId();

    BusinessVoucherTemplate save(BusinessVoucherTemplate template);

    List<BusinessVoucherTemplate> findByTenant(String tenantCode);

    Optional<BusinessVoucherTemplate> findById(long templateId);

    long nextSnapshotId();

    VoucherGenerationSnapshot saveSnapshot(VoucherGenerationSnapshot snapshot);

    Optional<VoucherGenerationSnapshot> findSnapshotByVoucherId(long voucherId);

    List<VoucherGenerationSnapshot> findSnapshotsByTemplateId(long templateId);

    long nextChangeId();

    VoucherTemplateChangeLog saveChange(VoucherTemplateChangeLog changeLog);

    List<VoucherTemplateChangeLog> findChanges(long templateId);

    /** 是否存在该租户的任一凭证生成快照；模板及变更日志本身不计入财务事实。 */
    boolean existsSnapshotByTenant(String tenantCode);
}
