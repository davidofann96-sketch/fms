package com.fms.voucher;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.context.annotation.Profile;
import org.springframework.core.Ordered;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Repository
@Profile("!test")
class InMemoryVoucherRepository implements VoucherRepository {
    private final Map<Long, VoucherRecord> vouchers = new LinkedHashMap<>();
    private final Map<Long, VoucherTemplateRecord> templates = new LinkedHashMap<>();
    private final Map<Long, VoucherSummaryRecord> summaries = new LinkedHashMap<>();
    private final Map<String, VoucherTypeRecord> types = new LinkedHashMap<>();
    private long voucherSequence = 0;
    private long entrySequence = 0;
    private long templateSequence = 0;
    private long summarySequence = 0;

    @Override
    public synchronized VoucherRecord save(VoucherRecord record) {
        rememberVoucherBefore(record.voucherId());
        vouchers.put(record.voucherId(), record);
        return record;
    }

    @Override
    public synchronized Optional<VoucherRecord> find(long voucherId) {
        return Optional.ofNullable(vouchers.get(voucherId));
    }

    protected synchronized void restoreVoucher(long voucherId, VoucherRecord original) {
        if (original == null) {
            vouchers.remove(voucherId);
        } else {
            vouchers.put(voucherId, original);
        }
    }

    protected synchronized void restoreSummary(long summaryId, VoucherSummaryRecord original) {
        if (original == null) {
            summaries.remove(summaryId);
        } else {
            summaries.put(summaryId, original);
        }
    }

    protected synchronized void restoreTemplate(long templateId, VoucherTemplateRecord original) {
        if (original == null) {
            templates.remove(templateId);
        } else {
            templates.put(templateId, original);
        }
    }

    protected synchronized void restoreType(String typeKey, VoucherTypeRecord original) {
        if (original == null) {
            types.remove(typeKey);
        } else {
            types.put(typeKey, original);
        }
    }

    @Override
    public synchronized List<VoucherRecord> findByTenantAndPeriod(String tenantCode, int year, int month) {
        return vouchers.values().stream()
            .filter(record -> record.tenantCode().equals(tenantCode) && record.year() == year && record.month() == month)
            .sorted(Comparator.comparingLong(VoucherRecord::voucherId))
            .toList();
    }

    @Override
    public synchronized List<VoucherRecord> findByTenant(String tenantCode) {
        return vouchers.values().stream()
            .filter(record -> record.tenantCode().equals(tenantCode))
            .sorted(Comparator.comparingInt(VoucherRecord::year)
                .thenComparingInt(VoucherRecord::month)
                .thenComparingLong(VoucherRecord::voucherId))
            .toList();
    }

    @Override
    public synchronized long nextVoucherId() {
        voucherSequence += 1;
        return voucherSequence;
    }

    @Override
    public synchronized long nextEntryId() {
        entrySequence += 1;
        return entrySequence;
    }

    @Override
    public synchronized int nextInternalSequence(String tenantCode, int year, int month) {
        return (int) vouchers.values().stream()
            .filter(record -> record.tenantCode().equals(tenantCode) && record.year() == year && record.month() == month)
            .count() + 1;
    }

    @Override
    public synchronized int nextFormalSequence(String tenantCode, int year, int month, String voucherType, String numberRule) {
        return vouchers.values().stream()
            .filter(record -> record.tenantCode().equals(tenantCode)
                && record.voucherType().equals(voucherType)
                && record.formalNo() != null
                && !record.formalNo().isBlank()
                && ("CONTINUOUS".equals(numberRule)
                    || (record.year() == year && ("YEARLY".equals(numberRule) || record.month() == month))))
            .mapToInt(record -> parseFormalSequence(record.formalNo()))
            .max()
            .orElse(0) + 1;
    }

    @Override
    public synchronized int maxFormalSequence(String tenantCode, int year, int month, String voucherType) {
        return vouchers.values().stream()
            .filter(record -> record.tenantCode().equals(tenantCode)
                && record.year() == year
                && record.month() == month
                && record.voucherType().equals(voucherType)
                && record.formalNo() != null
                && !record.formalNo().isBlank())
            .mapToInt(record -> parseFormalSequence(record.formalNo()))
            .max()
            .orElse(0);
    }

    private int parseFormalSequence(String formalNo) {
        int index = formalNo.lastIndexOf('-');
        if (index < 0 || index == formalNo.length() - 1) {
            return 0;
        }
        try {
            return Integer.parseInt(formalNo.substring(index + 1));
        } catch (NumberFormatException ex) {
            return 0;
        }
    }

    @Override
    public synchronized VoucherTemplateRecord saveTemplate(VoucherTemplateRecord record) {
        rememberTemplateBefore(record.templateId());
        templates.put(record.templateId(), record);
        return record;
    }

    @Override
    public synchronized List<VoucherTemplateRecord> findTemplates(String tenantCode) {
        return templates.values().stream()
            .filter(record -> record.tenantCode().equals(tenantCode))
            .sorted(Comparator.comparing(VoucherTemplateRecord::updatedAt).reversed()
                .thenComparingLong(VoucherTemplateRecord::templateId))
            .toList();
    }

    @Override
    public synchronized Optional<VoucherTemplateRecord> findTemplate(long templateId) {
        return Optional.ofNullable(templates.get(templateId));
    }

    @Override
    public synchronized void deleteTemplate(long templateId) {
        rememberTemplateBefore(templateId);
        templates.remove(templateId);
    }

    @Override
    public synchronized long nextTemplateId() {
        templateSequence += 1;
        return templateSequence;
    }

    @Override
    public synchronized VoucherSummaryRecord saveSummary(VoucherSummaryRecord record) {
        rememberSummaryBefore(record.summaryId());
        summaries.put(record.summaryId(), record);
        return record;
    }

    @Override
    public synchronized Optional<VoucherSummaryRecord> findSummary(long summaryId) {
        return Optional.ofNullable(summaries.get(summaryId));
    }

    @Override
    public synchronized Optional<VoucherSummaryRecord> findSummaryByText(String tenantCode, String summaryText) {
        return summaries.values().stream()
            .filter(record -> record.tenantCode().equals(tenantCode) && record.summaryText().equals(summaryText))
            .findFirst();
    }

    @Override
    public synchronized List<VoucherSummaryRecord> findSummaries(String tenantCode, String keyword, boolean includeDisabled) {
        String normalizedKeyword = keyword == null ? "" : keyword.trim();
        return summaries.values().stream()
            .filter(record -> record.tenantCode().equals(tenantCode))
            .filter(record -> includeDisabled || record.enabled())
            .filter(record -> normalizedKeyword.isBlank()
                || record.summaryText().contains(normalizedKeyword)
                || record.category().contains(normalizedKeyword))
            .sorted(Comparator.comparingInt(VoucherSummaryRecord::usageCount).reversed()
                .thenComparing(VoucherSummaryRecord::updatedAt, Comparator.reverseOrder())
                .thenComparingLong(VoucherSummaryRecord::summaryId))
            .toList();
    }

    @Override
    public synchronized long nextSummaryId() {
        summarySequence += 1;
        return summarySequence;
    }

    @Override
    public synchronized VoucherTypeRecord saveType(VoucherTypeRecord record) {
        String typeKey = record.tenantCode() + ":" + record.typeCode();
        rememberTypeBefore(typeKey);
        types.put(typeKey, record);
        return record;
    }

    @Override
    public synchronized Optional<VoucherTypeRecord> findType(String tenantCode, String typeCode) {
        return Optional.ofNullable(types.get(tenantCode + ":" + typeCode));
    }

    @Override
    public synchronized List<VoucherTypeRecord> findTypes(String tenantCode) {
        return types.values().stream().filter(item -> item.tenantCode().equals(tenantCode)).toList();
    }

    @Override
    public synchronized void clear() {
        vouchers.clear();
        templates.clear();
        summaries.clear();
        types.clear();
        voucherSequence = 0;
        entrySequence = 0;
        templateSequence = 0;
        summarySequence = 0;
    }

    private void rememberVoucherBefore(long voucherId) {
        RollbackContext context = rollbackContext();
        if (context != null && !context.voucherOriginals.containsKey(voucherId)) {
            context.voucherOriginals.put(voucherId, vouchers.get(voucherId));
        }
    }

    private void rememberSummaryBefore(long summaryId) {
        RollbackContext context = rollbackContext();
        if (context != null && !context.summaryOriginals.containsKey(summaryId)) {
            context.summaryOriginals.put(summaryId, summaries.get(summaryId));
        }
    }

    private void rememberTemplateBefore(long templateId) {
        RollbackContext context = rollbackContext();
        if (context != null && !context.templateOriginals.containsKey(templateId)) {
            context.templateOriginals.put(templateId, templates.get(templateId));
        }
    }

    private void rememberTypeBefore(String typeKey) {
        RollbackContext context = rollbackContext();
        if (context != null && !context.typeOriginals.containsKey(typeKey)) {
            context.typeOriginals.put(typeKey, types.get(typeKey));
        }
    }

    /**
     * The in-memory mirror participates in the ambient Spring transaction without
     * binding a custom resource.  A transaction synchronization is scoped by
     * Spring itself, including when a REQUIRES_NEW transaction suspends its
     * caller's synchronizations.
     */
    private RollbackContext rollbackContext() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
            || !TransactionSynchronizationManager.isSynchronizationActive()) {
            return null;
        }
        for (TransactionSynchronization synchronization : TransactionSynchronizationManager.getSynchronizations()) {
            if (synchronization instanceof RollbackSynchronization rollback
                && rollback.owner == this) {
                return rollback.context;
            }
        }
        RollbackContext context = new RollbackContext();
        TransactionSynchronizationManager.registerSynchronization(new RollbackSynchronization(this, context));
        return context;
    }

    private static final class RollbackContext {
        private final Map<Long, VoucherRecord> voucherOriginals = new LinkedHashMap<>();
        private final Map<Long, VoucherSummaryRecord> summaryOriginals = new LinkedHashMap<>();
        private final Map<Long, VoucherTemplateRecord> templateOriginals = new LinkedHashMap<>();
        private final Map<String, VoucherTypeRecord> typeOriginals = new LinkedHashMap<>();
    }

    private static final class RollbackSynchronization implements TransactionSynchronization {
        private final InMemoryVoucherRepository owner;
        private final RollbackContext context;

        private RollbackSynchronization(InMemoryVoucherRepository owner, RollbackContext context) {
            this.owner = owner;
            this.context = context;
        }

        @Override
        public int getOrder() {
            return Ordered.HIGHEST_PRECEDENCE;
        }

        @Override
        public void afterCompletion(int status) {
            if (status == STATUS_COMMITTED) {
                return;
            }
            synchronized (owner) {
                context.voucherOriginals.forEach(owner::restoreVoucher);
                context.summaryOriginals.forEach(owner::restoreSummary);
                context.templateOriginals.forEach(owner::restoreTemplate);
                context.typeOriginals.forEach(owner::restoreType);
            }
        }
    }
}
