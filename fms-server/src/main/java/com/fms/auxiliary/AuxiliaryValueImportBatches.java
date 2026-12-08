package com.fms.auxiliary;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.auxiliary.AuxiliaryManagementAccessService.Access;
import com.fms.auxiliary.AuxiliaryService.ValueImportRow;
import com.fms.common.exception.BusinessException;
import com.fms.importing.BusinessImportBatchStore;
import com.fms.importing.BusinessImportBatchStore.Batch;
import com.fms.importing.BusinessImportBatchStore.RowResult;
import com.fms.importing.BusinessImportBatchStore.Status;
import com.fms.tenant.TenantLifecycleFenceException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

@Component
final class AuxiliaryValueImportBatches {
    private static final String TEMPLATE = "AUXILIARY_VALUE_V1";
    private final BusinessImportBatchStore store;
    private final AuxiliaryManagementAccessService accessService;
    private final ObjectMapper json;
    private final TransactionTemplate transaction;

    AuxiliaryValueImportBatches(BusinessImportBatchStore store, AuxiliaryManagementAccessService accessService,
        ObjectMapper json, PlatformTransactionManager manager) {
        this.store = store;
        this.accessService = accessService;
        this.json = json;
        transaction = new TransactionTemplate(manager);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    record Target(String dimCode, String format, List<Integer> sourceRows) { }
    record StoredRow(int rowNumber, AuxiliaryValueResponse value, String error) { }
    record Summary(int inputCount, int successCount, int failureCount) { }

    @FunctionalInterface
    interface RowWriter {
        AuxiliaryValueResponse write(Access access, long batchId, ValueImportRow row);
    }

    AuxiliaryValueImportResult submit(String tenantCode, String dimCode, String operationId, byte[] file,
        String format, Supplier<List<ValueImportRow>> readRows, Consumer<Access> checkTarget, RowWriter writer) {
        requireOperationId(operationId);
        byte[] body = requestBody(dimCode, format);
        byte[] digest = digest(file);
        List<ValueImportRow> rows;
        try {
            rows = readRows.get();
        } catch (BusinessException | IllegalArgumentException invalidFile) {
            inTransaction(tenantCode, null, access -> {
                var existing = store.findAuxiliaryValueBatch(access, operationId);
                if (existing != null) store.requireOriginal(existing, body, digest);
                return null;
            });
            throw invalidFile;
        }
        var target = new Target(dimCode, format, rows.stream().map(ValueImportRow::number).toList());
        long id;
        try {
            id = inTransaction(tenantCode, null, access -> {
                var batch = store.findAuxiliaryValueBatch(access, operationId);
                if (batch == null) {
                    checkTarget.accept(access);
                    batch = store.insertAuxiliaryValueBatch(access, operationId, body, digest, TEMPLATE, writeJson(target));
                }
                store.requireOriginal(batch, body, digest);
                if (!target.equals(targetOf(batch, dimCode))) throw unavailable();
                return batch.id();
            });
        } catch (DataAccessException | TransactionException undetermined) {
            return reportAfterUncertain(tenantCode, operationId, target, digest, null);
        }
        for (var row : rows) {
            if (!writeRow(tenantCode, dimCode, operationId, id, target, row, writer)) {
                return reportAfterUncertain(tenantCode, operationId, target, digest, row.number());
            }
        }
        try {
            return inTransaction(tenantCode, null, access -> {
                var batch = requireBatch(access, operationId, id, target);
                var result = readResult(access, tenantCode, operationId, batch, target, null);
                if (batch.state() == Status.PROCESSING) {
                    if (result.unprocessedCount() != 0) throw unavailable();
                    Status terminal = result.failureCount() == 0 ? Status.COMPLETED : Status.COMPLETED_WITH_ERRORS;
                    store.finish(access, batch, terminal,
                        writeJson(new Summary(result.inputCount(), result.successCount(), result.failureCount())));
                    return readResult(access, tenantCode, operationId, requireBatch(access, operationId, id, target), target, null);
                }
                return result;
            });
        } catch (DataAccessException | TransactionException undetermined) {
            return reportAfterUncertain(tenantCode, operationId, target, digest, null);
        }
    }

    AuxiliaryValueImportResult result(String tenantCode, String dimCode, String operationId) {
        requireOperationId(operationId);
        return inTransaction(tenantCode, null, access -> {
            var batch = store.findAuxiliaryValueBatch(access, operationId);
            if (batch == null) throw new BusinessException(2004, "原辅助值导入批次未找到", HttpStatus.NOT_FOUND);
            return readResult(access, tenantCode, operationId, batch, targetOf(batch, dimCode), null);
        });
    }

    private boolean writeRow(String tenantCode, String dimCode, String operationId, long batchId, Target target,
        ValueImportRow row, RowWriter writer) {
        var completion = new AtomicInteger(TransactionSynchronization.STATUS_UNKNOWN);
        var rejection = new AtomicReference<String>();
        var attempted = new AtomicBoolean();
        String key = rowKey(target, row.number());
        try {
            return inTransaction(tenantCode, completion, access -> {
                var batch = requireBatch(access, operationId, batchId, target);
                var saved = store.findRow(access, batch, key);
                if (saved != null) {
                    readRow(tenantCode, target, row.number(), saved);
                    return true;
                }
                if (batch.state() != Status.PROCESSING) throw unavailable();
                attempted.set(true);
                if (row.extraColumns()) {
                    rejection.set("数据列数超出模板");
                    insertFailed(access, batch, target, row.number(), rejection.get());
                    return true;
                }
                try {
                    var result = writer.write(access, batch.id(), row);
                    requireWritten(tenantCode, dimCode, result);
                    store.insertRow(access, batch, new RowResult(key, "SUCCEEDED", writeJson(new StoredRow(row.number(), result, null))));
                    return true;
                } catch (BusinessException invalid) {
                    if (invalid.status() == HttpStatus.BAD_REQUEST || invalid.status() == HttpStatus.CONFLICT
                        || invalid.status() == HttpStatus.NOT_FOUND) rejection.set(invalid.getMessage());
                    throw invalid;
                } catch (IllegalArgumentException invalid) {
                    rejection.set(invalid.getMessage());
                    throw invalid;
                } catch (TenantLifecycleFenceException | DataAccessException | TransactionException writeFailed) {
                    rejection.set("该行写入失败，未提交");
                    throw writeFailed;
                }
            });
        } catch (RuntimeException failure) {
            if (attempted.get() && completion.get() == TransactionSynchronization.STATUS_ROLLED_BACK
                && (rejection.get() != null || failure instanceof TransactionException)) {
                try {
                    return inTransaction(tenantCode, null, access -> {
                        var batch = requireBatch(access, operationId, batchId, target);
                        var prior = store.findRow(access, batch, key);
                        String reason = rejection.get() == null ? "该行事务未提交" : rejection.get();
                        if (prior == null) insertFailed(access, batch, target, row.number(), reason);
                        else readRow(tenantCode, target, row.number(), prior);
                        return true;
                    });
                } catch (DataAccessException | TransactionException undetermined) {
                    return false;
                }
            }
            if (!(failure instanceof DataAccessException) && !(failure instanceof TransactionException)) throw failure;
            try {
                return inTransaction(tenantCode, null, access -> {
                    var saved = store.findRow(access, requireBatch(access, operationId, batchId, target), key);
                    if (saved == null) return false;
                    readRow(tenantCode, target, row.number(), saved);
                    return true;
                });
            } catch (DataAccessException | TransactionException undetermined) {
                return false;
            }
        }
    }

    private void insertFailed(Access access, Batch batch, Target target, int rowNumber, String error) {
        String message = error == null || error.isBlank() ? "该行未通过校验" : error;
        store.insertRow(access, batch, new RowResult(rowKey(target, rowNumber), "FAILED",
            writeJson(new StoredRow(rowNumber, null, message))));
    }

    private AuxiliaryValueImportResult reportAfterUncertain(String tenantCode, String operationId, Target target,
        byte[] fileDigest, Integer unknownRow) {
        try {
            var known = inTransaction(tenantCode, null, access -> {
                var batch = store.findAuxiliaryValueBatch(access, operationId);
                if (batch == null) return null;
                store.requireOriginal(batch, requestBody(target.dimCode(), target.format()), fileDigest);
                if (!target.equals(targetOf(batch, target.dimCode()))) throw unavailable();
                return readResult(access, tenantCode, operationId, batch, target, unknownRow);
            });
            if (known != null) return known;
        } catch (DataAccessException | TransactionException undetermined) {
            // Keep the original key for the next receipt read.
        }
        int total = target.sourceRows().size();
        return new AuxiliaryValueImportResult(0, 0, List.of(), List.of(), operationId, "UNKNOWN", total, 0, total);
    }

    private AuxiliaryValueImportResult readResult(Access access, String tenantCode, String operationId, Batch batch,
        Target target, Integer unknownRow) {
        var expected = new HashMap<String, Integer>();
        for (int number : target.sourceRows()) expected.put(rowKey(target, number), number);
        var actual = new HashMap<Integer, StoredRow>();
        for (var saved : store.listRows(access, batch)) {
            Integer number = expected.get(saved.key());
            if (number == null || actual.putIfAbsent(number, readRow(tenantCode, target, number, saved)) != null) throw unavailable();
        }
        var values = new ArrayList<AuxiliaryValueResponse>();
        var errors = new ArrayList<AuxiliaryValueImportError>();
        for (int number : target.sourceRows()) {
            var row = actual.get(number);
            if (row == null) continue;
            if (row.value() != null) values.add(row.value());
            else errors.add(new AuxiliaryValueImportError(number, row.error()));
        }
        int remaining = expected.size() - actual.size();
        var state = batch.state();
        if (state == Status.FAILED || state != Status.PROCESSING && (remaining != 0
            || (state == Status.COMPLETED_WITH_ERRORS) != !errors.isEmpty()
            || !new Summary(expected.size(), values.size(), errors.size()).equals(readJson(batch.resultJson(), Summary.class)))) {
            throw unavailable();
        }
        int unknownCount = unknownRow != null && expected.containsKey(rowKey(target, unknownRow)) && !actual.containsKey(unknownRow) ? 1 : 0;
        String status = unknownCount == 0 ? state.name() : "UNKNOWN";
        return new AuxiliaryValueImportResult(values.size(), errors.size(), List.copyOf(errors), List.copyOf(values), operationId,
            status, expected.size(), remaining - unknownCount, unknownCount);
    }

    private StoredRow readRow(String tenantCode, Target target, int number, RowResult saved) {
        if (!rowKey(target, number).equals(saved.key())) throw unavailable();
        var row = readJson(saved.json(), StoredRow.class);
        if (row.rowNumber() != number) throw unavailable();
        if ("SUCCEEDED".equals(saved.status()) && row.error() == null) requireWritten(tenantCode, target.dimCode(), row.value());
        else if (!"FAILED".equals(saved.status()) || row.value() != null || row.error() == null || row.error().isBlank()) throw unavailable();
        return row;
    }

    private Batch requireBatch(Access access, String operationId, long id, Target target) {
        var batch = store.findAuxiliaryValueBatch(access, operationId);
        if (batch == null || batch.id() != id || !target.equals(targetOf(batch, target.dimCode()))) throw unavailable();
        return batch;
    }

    private Target targetOf(Batch batch, String dimCode) {
        var target = readJson(batch.frozenTarget(), Target.class);
        if (!dimCode.equals(target.dimCode())) throw new BusinessException(409101, "原导入批次属于不同维度", HttpStatus.CONFLICT);
        if (!TEMPLATE.equals(batch.templateVersion()) || !("XLSX".equals(target.format()) || "CSV".equals(target.format()))
            || target.sourceRows() == null || !java.util.Arrays.equals(batch.requestBody(), requestBody(target.dimCode(), target.format()))) throw unavailable();
        int previous = 1;
        for (Integer number : target.sourceRows()) {
            if (number == null || number <= previous) throw unavailable();
            previous = number;
        }
        return target;
    }

    private static void requireWritten(String tenantCode, String dimCode, AuxiliaryValueResponse response) {
        if (response == null || response.id() <= 0 || !tenantCode.equals(response.tenantCode()) || !dimCode.equals(response.dimCode())) {
            throw unavailable();
        }
    }

    private <T> T inTransaction(String tenantCode, AtomicInteger completion, Function<Access, T> operation) {
        return transaction.execute(status -> {
            if (!status.isNewTransaction()) throw unavailable();
            if (completion != null) TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCompletion(int outcome) { completion.set(outcome); }
            });
            try (var access = accessService.forValueImport()) {
                if (!access.getTenantCode().equals(tenantCode)) throw new BusinessException(3001, "无操作权限", HttpStatus.FORBIDDEN);
                T value = operation.apply(access);
                access.getTenantCode();
                return value;
            }
        });
    }

    private static String rowKey(Target target, int number) {
        return ("XLSX".equals(target.format()) ? "XLSX:sheet1:" : "CSV:") + String.format(Locale.ROOT, "%010d", number);
    }

    private byte[] requestBody(String dimCode, String format) {
        return writeJson(List.of(dimCode, format)).getBytes(StandardCharsets.UTF_8);
    }

    private String writeJson(Object value) {
        try { return json.writeValueAsString(value); }
        catch (JsonProcessingException invalid) { throw unavailable(); }
    }

    private <T> T readJson(String value, Class<T> type) {
        try {
            T data = value == null ? null : json.readValue(value, type);
            if (data == null) throw unavailable();
            return data;
        } catch (JsonProcessingException invalid) {
            throw unavailable();
        }
    }

    private static byte[] digest(byte[] bytes) {
        try { return MessageDigest.getInstance("SHA-256").digest(bytes); }
        catch (NoSuchAlgorithmException unavailable) { throw new IllegalStateException(unavailable); }
    }

    private static void requireOperationId(String value) {
        if (value == null || !value.matches("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")) {
            throw new IllegalArgumentException("导入操作标识无效");
        }
    }

    private static TenantLifecycleFenceException unavailable() {
        return new TenantLifecycleFenceException("辅助值导入原批次或行结果无法核实");
    }
}
