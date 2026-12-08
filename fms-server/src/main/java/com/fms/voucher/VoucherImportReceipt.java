package com.fms.voucher;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.importing.BusinessImportBatchStore;
import com.fms.importing.BusinessImportBatchStore.Status;
import com.fms.importing.BusinessImportBatchStore.VoucherBatch;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;

final class VoucherImportReceipt {
    private final ObjectMapper json;

    VoucherImportReceipt(ObjectMapper json) { this.json = json; }

    VoucherImportBatchResult read(VoucherBatch batch) {
        var header = batch.header();
        String id = Long.toString(header.id());
        var rows = batch.groups();
        if (header.state() == Status.PROCESSING) {
            if (!rows.isEmpty()) throw inconsistent();
            return new VoucherImportBatchResult(id, Status.PROCESSING.name(), 0, 0, 0, 0, 0,
                List.of(), List.of(), List.of());
        }
        var result = decode(header.resultJson(), VoucherImportBatchResult.class);
        if (!id.equals(result.batchId()) || !header.status().equals(result.status()) || !result.groups().isEmpty()) {
            throw inconsistent();
        }
        var groups = new ArrayList<VoucherImportBatchResult.Group>();
        var names = new HashSet<String>();
        var digests = new HashSet<String>();
        var ids = new ArrayList<String>();
        int validGroups = 0, validRows = 0, importedRows = 0;
        for (var row : rows) {
            var group = decode(row.json(), VoucherImportBatchResult.Group.class);
            if (group.importGroupNo() == null || group.importGroupNo().isBlank() || !names.add(group.importGroupNo())
                || !Arrays.equals(group.importGroupNo().getBytes(StandardCharsets.UTF_8), row.original())
                || !Arrays.equals(BusinessImportBatchStore.contentDigest(row.original()), row.digest())
                || !digests.add(java.util.HexFormat.of().formatHex(row.digest()))
                || !group.status().equals(row.status()) || group.ordinal() != groups.size() + 1
                || group.validatedRowCount() != group.rows().stream().filter(VoucherImportBatchResult.Row::validated).count()) {
                throw inconsistent();
            }
            if (group.voucherId() != null) {
                if (header.state() != Status.COMPLETED || !"IMPORTED".equals(group.status())
                    || group.rows().size() != group.importedRowCount()) throw inconsistent();
                ids.add(group.voucherId());
            } else if (header.state() == Status.COMPLETED || group.importedRowCount() != 0
                || !List.of("INVALID", "VALIDATED", "NOT_VALIDATED").contains(group.status())) throw inconsistent();
            if ("IMPORTED".equals(group.status()) || "VALIDATED".equals(group.status())) validGroups++;
            validRows += group.validatedRowCount();
            importedRows += group.importedRowCount();
            groups.add(group);
        }
        if (header.state() == Status.COMPLETED && (ids.isEmpty() || !result.errors().isEmpty())
            || header.state() != Status.COMPLETED && result.errors().isEmpty()
            || !ids.equals(result.voucherIds()) || result.successCount() != ids.size()
            || result.validatedGroupCount() != validGroups || result.validatedRowCount() != validRows
            || result.importedRowCount() != importedRows || result.failureCount() != result.errors().size()) throw inconsistent();
        return result.withGroups(groups);
    }

    void finish(VoucherBatch batch, Status state, VoucherImportResult result, VoucherImportFile file) {
        var groups = file.results(result);
        for (var group : groups) batch.append(group.importGroupNo(), group.status(), encode(group));
        var ids = result.importedVouchers().stream().map(v -> Long.toString(v.voucherId())).toList();
        var summary = new VoucherImportBatchResult(Long.toString(batch.header().id()), state.name(),
            result.successCount(), result.failureCount(), result.validatedGroupCount(), result.validatedRowCount(),
            result.importedRowCount(), result.errors(), ids, List.of());
        batch.finish(state, encode(summary));
    }

    private String encode(Object value) {
        try { return json.writeValueAsString(value); }
        catch (JsonProcessingException invalid) { throw new IllegalStateException("无法记录导入结果", invalid); }
    }

    private <T> T decode(String value, Class<T> type) {
        try { return json.readValue(value, type); }
        catch (JsonProcessingException invalid) { throw inconsistent(); }
    }

    private static IllegalStateException inconsistent() { return new IllegalStateException("凭证导入批次与原组结果不一致"); }
}
