package com.fms.voucher;

import com.fms.common.exception.BusinessException;
import com.fms.common.numbering.BusinessNumberRule;
import com.fms.tenant.TenantService.ProvisioningContext;
import com.fms.tenant.TenantTableRouteService.BusinessTableAccess;
import com.fms.tenant.TenantTableRouteService.CrossTenantVoucherReadScope;
import com.fms.tenant.TenantTableRouteService.AccountingBusinessReadScope;
import com.fms.tenant.TenantTableRouteService.ExternalAccountingBusinessReadScope;
import com.fms.tenant.TenantTableRouteService.ExternalDocumentVoucherReadScope;
import com.fms.tenant.TenantTableRouteService.ExternalVoucherWriteScope;
import com.fms.tenant.TenantTableRouteService.AssetBusinessScope;
import com.fms.tenant.TenantTableRouteService.FundBusinessScope;
import com.fms.tenant.TenantTableRouteService.PrintUseScope;
import com.fms.tenant.TenantTableRouteService.PeriodBusinessScope;
import com.fms.tenant.TenantTableRouteService.ReportReadScope;
import com.fms.tenant.TenantTableRouteService.ReportWriteScope;
import com.fms.tenant.TenantTableRouteService.TenantArchiveTableReadScope;
import com.fms.tenant.TenantTableRouteService.VoucherBusinessAction;
import com.fms.tenant.TenantTableRouteService.VoucherBusinessScope;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import org.springframework.http.HttpStatus;

/** 凭证核心表组固定读取映射。 */
@Mapper
public interface VoucherCoreMapper {
    int LEDGER_READ_BATCH_SIZE = 200;
    // SET 内先计算原状态的修订，再写新状态；有符号 BIGINT 上限在同一 UPDATE 内保护。
    String DRAFT_INCREMENT = "((BINARY status=BINARY '草稿' AND #{contentChanged,jdbcType=BOOLEAN}) "
        + "OR ((BINARY status=BINARY '草稿') != (BINARY #{nextStatus,jdbcType=VARCHAR}=BINARY '草稿')))";
    String SET_DRAFT_REVISION = "draft_revision=draft_revision+" + DRAFT_INCREMENT;
    String DRAFT_REVISION_CAPACITY = " AND draft_revision BETWEEN 1 AND (9223372036854775807-" + DRAFT_INCREMENT + ") ";
    String UNPOSTED_VOUCHER_WRITE = " AND ever_posted=0 AND BINARY status IN ('草稿','待复核','已审核','已作废') "
        + "AND sequence_no IS NULL AND COALESCE(OCTET_LENGTH(formal_no),0)=0 "
        + "AND COALESCE(OCTET_LENGTH(posted_at),0)=0 AND COALESCE(OCTET_LENGTH(posted_by),0)=0 ";
    final class FixedTableSql {
        private FixedTableSql() {}

        public static Integer manualOrigin(Object scope, VoucherCoreRow.Voucher row) {
            if (row.manualDraftCreation == null) return null;
            if (!(scope instanceof VoucherBusinessScope business)
                || !business.matchesOwnerScope(null, business, VoucherBusinessAction.VOUCHER_CREATE)
                || !row.manualDraftCreation.matchesWriter(business.getTenantCode(), row.creatorUserId)) {
                throw new IllegalArgumentException("凭证手工来源标记无效");
            }
            return 1;
        }

        public static String fixedVoucherTable(Object scope, BusinessTableAccess access) {
            if (scope instanceof VoucherBusinessScope voucherScope) return voucherScope.getTable(access);
            if (scope instanceof ExternalVoucherWriteScope externalScope) return externalScope.getTable(access);
            if (scope instanceof PeriodBusinessScope period
                && access.operation() == com.fms.tenant.TenantTableRouteService.BusinessSqlOperation.SELECT
                && ("voucher_entry_combination".equals(access.logicalTable())
                    || "voucher_entry_combination_value".equals(access.logicalTable()))) {
                return period.getTable(access);
            }
            if (scope instanceof AccountingBusinessReadScope ledger
                && access.operation() == com.fms.tenant.TenantTableRouteService.BusinessSqlOperation.SELECT) {
                return switch (access.logicalTable()) {
                    case "voucher_entry_combination" -> ledger.getVoucherEntryCombinationTable();
                    case "voucher_entry_combination_value" -> ledger.getVoucherEntryCombinationValueTable();
                    default -> throw new IllegalArgumentException("账簿组合读取表无效");
                };
            }
            throw new IllegalArgumentException("凭证固定表作用域无效");
        }

        public static String summaryQueryTable(Object scope, boolean includeDisabled) {
            if (scope instanceof VoucherBusinessScope voucherScope) return voucherScope.summaryQueryTable(includeDisabled);
            return fixedVoucherTable(scope, BusinessTableAccess.select("voucher_summary"));
        }
    }

    default int insertVoucher(VoucherBusinessScope scope, VoucherCoreRow.Voucher row) {
        scope.beforeAuditWrite(VoucherBusinessScope.AuditWriteKind.INSERT_VOUCHER, row.voucherId, row.creatorUserId);
        try {
            int affected = withWrite(scope, () -> insertVoucherRow(scope, row), BusinessTableAccess.insert("voucher"));
            scope.afterAuditWrite(affected, row.voucherId);
            return affected;
        } catch (RuntimeException | Error failure) {
            scope.failAuditWrite();
            throw failure;
        }
    }

    default int updateVoucher(VoucherBusinessScope scope, VoucherCoreRow.Voucher row) {
        if ("已记账".equals(row.status)) scope.requireVoucherStateTarget(row.voucherId, VoucherBusinessAction.VOUCHER_POST);
        scope.beforeAuditWrite(VoucherBusinessScope.AuditWriteKind.UPDATE_VOUCHER, row.voucherId, null);
        try {
            int affected = withWrite(scope, () -> updateVoucherRow(scope, row), BusinessTableAccess.update("voucher"));
            if (affected == 0 && row.expectedDraftRevision != null) throw draftRevisionConflict();
            scope.afterAuditWrite(affected, row.voucherId);
            return affected;
        } catch (RuntimeException | Error failure) {
            scope.failAuditWrite();
            throw failure;
        }
    }

    default int updateVoucherForSubmission(VoucherBusinessScope scope, long voucherId, String status,
        String reviewedBy, String reviewedAt, int submissionVersion) {
        scope.beforeAuditWrite(VoucherBusinessScope.AuditWriteKind.UPDATE_VOUCHER, voucherId, null);
        try {
            int affected = withWrite(scope, () -> updateVoucherSubmissionRow(scope, voucherId, status, reviewedBy,
                reviewedAt, submissionVersion), BusinessTableAccess.update("voucher"));
            scope.afterAuditWrite(affected, voucherId);
            return affected;
        } catch (RuntimeException | Error failure) {
            scope.failAuditWrite();
            throw failure;
        }
    }

    default int insertVoucher(ExternalVoucherWriteScope scope, VoucherCoreRow.Voucher row) {
        int affected = withExternalWrite(scope, () -> insertVoucherRow(scope, row), BusinessTableAccess.insert("voucher"));
        scope.recordVoucherInsert(affected, row.voucherId);
        return affected;
    }

    default int updateVoucher(ExternalVoucherWriteScope scope, VoucherCoreRow.Voucher row) {
        if ("已记账".equals(row.status)) {
            throw new BusinessException(2408, "外部凭证写入不执行记账", HttpStatus.CONFLICT);
        }
        return withExternalWrite(scope, () -> updateVoucherRow(scope, row), BusinessTableAccess.update("voucher"));
    }

    default void advanceAuxiliaryDraftRevision(VoucherBusinessScope scope, long voucherId) {
        var target = new AuxiliaryDraftTarget(scope, voucherId);
        int affected = withWrite(scope, () -> incrementAuxiliaryDraftRevision(target),
            BusinessTableAccess.update("voucher"));
        if (affected != 1) throw draftRevisionConflict();
    }

    final class AuxiliaryDraftTarget {
        private final VoucherBusinessScope scope;
        private final long voucherId;

        private AuxiliaryDraftTarget(VoucherBusinessScope scope, long voucherId) {
            scope.requireDraftEditTarget(voucherId);
            this.scope = scope;
            this.voucherId = voucherId;
        }

        public long getVoucherId() { return voucherId; }
        public Long getCreatorUserId() { return scope.targetCreatorUserId(); }
        public String getVoucherTable() { return scope.getTable(BusinessTableAccess.update("voucher")); }
    }

    private static BusinessException draftRevisionConflict() {
        return new BusinessException(2407, "凭证草稿已变化或修订不可用，请重新读取", HttpStatus.CONFLICT);
    }

    default String reserveVoucherBusinessNumber(Object scope, long voucherId) {
        var reservation = new VoucherCoreRow.NumberReservation();
        var rule = BusinessNumberRule.VOUCHER;
        int inserted = fixedVoucherWrite(scope, () -> insertNumberReservation(scope, reservation,
            rule.name(), voucherId, rule.formatVersion()), BusinessTableAccess.insert("business_number_reservation"));
        if (inserted != 1 || reservation.reservationId == null || reservation.reservationId <= 0) {
            throw new IllegalStateException("凭证业务编号占用失败");
        }
        String businessNo = rule.format(reservation.reservationId);
        int issued = fixedVoucherWrite(scope, () -> issueBusinessNumber(scope, reservation.reservationId, rule.name(),
            voucherId, rule.formatVersion(), businessNo),
            BusinessTableAccess.update("business_number_reservation"));
        if (issued != 1) throw new IllegalStateException("凭证业务编号签发失败");
        if (scope instanceof VoucherBusinessScope business) {
            business.confirmIssuedVoucherNumber(new IssuedVoucherBusinessNumber(business, voucherId, businessNo));
        } else if (scope instanceof ExternalVoucherWriteScope external) {
            external.confirmIssuedVoucherNumber(new IssuedVoucherBusinessNumber(external, voucherId, businessNo));
        }
        return businessNo;
    }

    final class IssuedVoucherBusinessNumber {
        private final Object scope;
        private final long voucherId;
        private final String businessNo;

        private IssuedVoucherBusinessNumber(Object scope, long voucherId, String businessNo) {
            this.scope = scope;
            this.voucherId = voucherId;
            this.businessNo = businessNo;
        }

        public boolean isFor(Object candidate, long writtenId) {
            return scope == candidate && voucherId == writtenId;
        }

        public boolean matches(String eventKey) {
            return businessNo.equals(eventKey);
        }
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE, useGeneratedKeys = true,
        keyProperty = "row.reservationId", keyColumn = "reservation_id")
    @Insert("""
        <script>
        <bind name="target" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('business_number_reservation')"/>
        INSERT INTO `${@com.fms.voucher.VoucherCoreMapper$FixedTableSql@fixedVoucherTable(scope, target)}`
            (resource_code, object_id, format_version) VALUES (#{resourceCode}, #{objectId}, #{formatVersion})
        </script>
        """)
    int insertNumberReservation(@Param("scope") Object scope, @Param("row") VoucherCoreRow.NumberReservation row,
        @Param("resourceCode") String resourceCode, @Param("objectId") long objectId, @Param("formatVersion") int formatVersion);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Update("""
        <script>
        <bind name="target" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@update('business_number_reservation')"/>
        UPDATE `${@com.fms.voucher.VoucherCoreMapper$FixedTableSql@fixedVoucherTable(scope, target)}`
        SET business_no=#{businessNo}
        WHERE reservation_id=#{reservationId} AND resource_code=#{resourceCode} AND object_id=#{objectId}
          AND format_version=#{formatVersion} AND business_no IS NULL
        </script>
        """)
    int issueBusinessNumber(@Param("scope") Object scope, @Param("reservationId") long reservationId,
        @Param("resourceCode") String resourceCode, @Param("objectId") long objectId, @Param("formatVersion") int formatVersion,
        @Param("businessNo") String businessNo);

    default int insertEntry(VoucherBusinessScope scope, VoucherCoreRow.Entry row) {
        return withWrite(scope, () -> insertEntryRow(scope, row), BusinessTableAccess.insert("voucher_entry"));
    }

    default int insertEntry(ExternalVoucherWriteScope scope, VoucherCoreRow.Entry row) {
        return withExternalWrite(scope, () -> insertEntryRow(scope, row), BusinessTableAccess.insert("voucher_entry"));
    }

    default int insertEntryAuxiliary(VoucherBusinessScope scope, VoucherCoreRow.EntryAuxiliary row) {
        return withWrite(scope, () -> insertEntryAuxiliaryRow(scope, row),
            BusinessTableAccess.insert("voucher_entry_auxiliary"));
    }

    default int insertEntryAuxiliary(ExternalVoucherWriteScope scope, VoucherCoreRow.EntryAuxiliary row) {
        return withExternalWrite(scope, () -> insertEntryAuxiliaryRow(scope, row),
            BusinessTableAccess.insert("voucher_entry_auxiliary"));
    }

    default int insertEntryCombination(Object scope, VoucherCoreRow.EntryCombination row) {
        return fixedVoucherWrite(scope, () -> insertEntryCombinationRow(scope, row), BusinessTableAccess.insert("voucher_entry_combination"));
    }

    default int insertEntryCombinationValue(Object scope, VoucherCoreRow.EntryCombination row) {
        return fixedVoucherWrite(scope, () -> insertEntryCombinationValueRow(scope, row), BusinessTableAccess.insert("voucher_entry_combination_value"));
    }

    private static int fixedVoucherWrite(Object scope, Supplier<Integer> sql, BusinessTableAccess... access) {
        if (scope instanceof VoucherBusinessScope business) return withWrite(business, sql, access);
        if (scope instanceof ExternalVoucherWriteScope external) return withExternalWrite(external, sql, access);
        throw new IllegalArgumentException("凭证固定表写入范围无效");
    }

    default List<VoucherCoreRow.EntryCombination> findEntryCombinationRows(Object scope, List<Long> entryIds) {
        if (entryIds.isEmpty()) return List.of();
        if (java.util.Set.copyOf(entryIds).size() != entryIds.size()) throw incompleteLedgerBatch();
        var rows = new java.util.ArrayList<VoucherCoreRow.EntryCombination>();
        for (int start = 0; start < entryIds.size(); start += LEDGER_READ_BATCH_SIZE) {
            var parents = entryIds.subList(start, Math.min(entryIds.size(), start + LEDGER_READ_BATCH_SIZE));
            VoucherCoreRow.EntryCombination last = null;
            for (;;) {
                var after = last;
                Supplier<List<VoucherCoreRow.EntryCombination>> select = () -> queryEntryCombinationRows(scope, parents, after);
                List<VoucherCoreRow.EntryCombination> batch;
                if (scope instanceof VoucherBusinessScope business) {
                    batch = withSelect(business, select, "voucher_entry_combination", "voucher_entry_combination_value");
                } else if (scope instanceof ExternalVoucherWriteScope external) {
                    batch = withExternalSelect(external, select, "voucher_entry_combination", "voucher_entry_combination_value");
                } else if (scope instanceof AccountingBusinessReadScope ledger) {
                    batch = withAccountingBusinessRead(ledger, select);
                } else if (scope instanceof PeriodBusinessScope period) {
                    batch = withPeriodCombinationSelect(period, select);
                } else throw new IllegalArgumentException("凭证组合读取范围无效");
                if (batch == null || batch.size() > LEDGER_READ_BATCH_SIZE) throw incompleteLedgerBatch();
                if (batch.isEmpty()) break;
                for (var row : batch) {
                    if (row == null || row.entryId == null || row.combinationOrdinal == null || row.combinationOrdinal <= 0
                        || row.combinationId == null || row.combinationId <= 0 || row.dimTypeId != null && row.dimTypeId.isBlank()
                        || !parents.contains(row.entryId) || last != null && compareCombinationRows(last, row) >= 0) {
                        throw incompleteLedgerBatch();
                    }
                    rows.add(row);
                    last = row;
                }
            }
        }
        rows.sort(VoucherCoreMapper::compareCombinationRows);
        return List.copyOf(rows);
    }

    private static <T> T withPeriodCombinationSelect(PeriodBusinessScope scope, Supplier<T> query) {
        scope.beforeSql();
        boolean claimed = false;
        Throwable failure = null;
        try {
            PeriodBusinessScope.requireForSql(scope, BusinessTableAccess.select("voucher_entry_combination"),
                BusinessTableAccess.select("voucher_entry_combination_value"));
            claimed = true;
            return query.get();
        } catch (RuntimeException | Error thrown) {
            failure = thrown;
            throw thrown;
        } finally {
            if (claimed) cleanup(scope::afterSql, failure);
            else if (failure != null) cleanup(scope::close, failure);
        }
    }

    private static int compareCombinationRows(VoucherCoreRow.EntryCombination left, VoucherCoreRow.EntryCombination right) {
        int parent = left.entryId.compareTo(right.entryId);
        if (parent != 0) return parent;
        int group = left.combinationOrdinal.compareTo(right.combinationOrdinal);
        if (group != 0) return group;
        if (left.dimTypeId == null) return right.dimTypeId == null ? 0 : -1;
        if (right.dimTypeId == null) return 1;
        return java.util.Arrays.compareUnsigned(left.dimTypeId.getBytes(java.nio.charset.StandardCharsets.UTF_8),
            right.dimTypeId.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private void deleteEntryCombinations(Object scope, List<Long> entryIds) {
        for (int start = 0; start < entryIds.size(); start += LEDGER_READ_BATCH_SIZE) {
            var batch = entryIds.subList(start, Math.min(entryIds.size(), start + LEDGER_READ_BATCH_SIZE));
            var before = findEntryCombinationRows(scope, batch);
            long valueCount = before.stream().filter(row -> row.dimTypeId != null).count();
            long combinationCount = before.stream().map(row -> row.combinationId).distinct().count();
            int removedValues = fixedVoucherWrite(scope, () -> deleteEntryCombinationValues(scope, batch),
                BusinessTableAccess.delete("voucher_entry_combination_value"), BusinessTableAccess.select("voucher_entry_combination"));
            int removed = fixedVoucherWrite(scope, () -> deleteEntryCombinationRows(scope, batch),
                BusinessTableAccess.delete("voucher_entry_combination"));
            if (removedValues != valueCount || removed != combinationCount) {
                throw new IllegalStateException("凭证分录替换的组合删除数量不符");
            }
        }
    }

    default void prepareDraftEntryAuxiliaryReplacement(VoucherBusinessScope scope, long voucherId, long entryId) {
        scope.requireDraftEditTarget(voucherId);
        List<Integer> flags = withSelect(scope, () -> lockDraftEntryAuxiliaryFlag(scope, voucherId, entryId,
            scope.targetCreatorUserId()), "voucher", "voucher_entry");
        boolean oldAuxiliariesNull = List.of(1).equals(flags);
        if (!oldAuxiliariesNull && !List.of(0).equals(flags)) {
            throw new BusinessException(2423, "无法核实草稿凭证及待补录的原分录", HttpStatus.CONFLICT);
        }
        List<Long> entryIds = List.of(entryId);
        var auxiliaries = findEntryAuxiliaryRows(scope, entryIds);
        if (oldAuxiliariesNull) {
            if (!auxiliaries.isEmpty()) throw new IllegalStateException("分录辅助明细与原空值标记不符");
            deleteEntryCombinations(scope, entryIds);
            return;
        }
        if (!findEntryCombinationRows(scope, entryIds).isEmpty()) {
            throw new IllegalStateException("分录辅助明细与原组合同时存在");
        }
        int deleted = withWrite(scope, () -> deleteAuxiliariesForEntry(scope, entryId),
            BusinessTableAccess.delete("voucher_entry_auxiliary"));
        if (deleted != auxiliaries.size()) throw new IllegalStateException("待补录分录的辅助明细删除数量不符");
        int updated = withWrite(scope, () -> markDraftEntryAuxiliariesNull(scope, voucherId, entryId),
            BusinessTableAccess.update("voucher_entry"));
        if (updated != 1) throw new IllegalStateException("待补录分录的原辅助明细标记已变化");
    }

    default int insertEntrySourceLine(VoucherBusinessScope scope, VoucherCoreRow.EntrySourceLine row) {
        return withWrite(scope, () -> insertEntrySourceLineRow(scope, row),
            BusinessTableAccess.insert("voucher_entry_source_line"));
    }

    default int insertEntrySourceLine(ExternalVoucherWriteScope scope, VoucherCoreRow.EntrySourceLine row) {
        return withExternalWrite(scope, () -> insertEntrySourceLineRow(scope, row),
            BusinessTableAccess.insert("voucher_entry_source_line"));
    }

    default int deleteVoucherEntries(VoucherBusinessScope scope, long voucherId) {
        requireUnpostedWrite(findVoucherRow(scope, voucherId));
        List<VoucherCoreRow.Entry> before = findEntryRows(scope, voucherId);
        List<Long> ids = before.stream().map(entry -> entry.entryId).toList();
        int expectedAuxiliaries = findEntryAuxiliaryRows(scope, ids).size();
        int expectedSourceLines = findEntrySourceLineRows(scope, ids).size();
        deleteEntryCombinations(scope, ids);
        int auxiliaries = withWrite(scope, () -> deleteEntryAuxiliariesByVoucher(scope, voucherId),
            BusinessTableAccess.delete("voucher_entry_auxiliary"), BusinessTableAccess.select("voucher_entry"));
        int sourceLines = withWrite(scope, () -> deleteEntrySourceLinesByVoucher(scope, voucherId),
            BusinessTableAccess.delete("voucher_entry_source_line"), BusinessTableAccess.select("voucher_entry"));
        int entries = withWrite(scope, () -> deleteEntriesByVoucher(scope, voucherId),
            BusinessTableAccess.delete("voucher_entry"));
        if (auxiliaries != expectedAuxiliaries || sourceLines != expectedSourceLines || entries != before.size()) {
            throw new IllegalStateException("凭证替换分录的实际删除数量不符");
        }
        return auxiliaries + sourceLines + entries;
    }

    default int deleteVoucherEntries(ExternalVoucherWriteScope scope, long voucherId) {
        requireUnpostedWrite(findVoucherRow(scope, voucherId));
        List<VoucherCoreRow.Entry> before = findEntryRows(scope, voucherId);
        List<Long> ids = before.stream().map(entry -> entry.entryId).toList();
        int expectedAuxiliaries = findEntryAuxiliaryRows(scope, ids).size();
        int expectedSourceLines = findEntrySourceLineRows(scope, ids).size();
        deleteEntryCombinations(scope, ids);
        int auxiliaries = withExternalWrite(scope, () -> deleteEntryAuxiliariesByVoucher(scope, voucherId),
            BusinessTableAccess.delete("voucher_entry_auxiliary"), BusinessTableAccess.select("voucher_entry"));
        int sourceLines = withExternalWrite(scope, () -> deleteEntrySourceLinesByVoucher(scope, voucherId),
            BusinessTableAccess.delete("voucher_entry_source_line"), BusinessTableAccess.select("voucher_entry"));
        int entries = withExternalWrite(scope, () -> deleteEntriesByVoucher(scope, voucherId),
            BusinessTableAccess.delete("voucher_entry"));
        if (auxiliaries != expectedAuxiliaries || sourceLines != expectedSourceLines || entries != before.size()) {
            throw new IllegalStateException("外部凭证替换分录的实际删除数量不符");
        }
        return auxiliaries + sourceLines + entries;
    }

    default int updateVoucherStatus(VoucherBusinessScope scope, VoucherCoreRow.Voucher row) {
        return updateVoucher(scope, row);
    }

    private static void requireUnpostedWrite(Optional<VoucherCoreRow.Voucher> voucher) {
        if (voucher.filter(VoucherFormalNumber::unposted).isEmpty()) {
            throw new BusinessException(2408, "凭证原记账事实不允许修改分录", HttpStatus.CONFLICT);
        }
    }

    default int insertEntryTemplate(VoucherBusinessScope scope, VoucherCoreRow.EntryTemplate row) {
        scope.beforeAuditWrite(VoucherBusinessScope.AuditWriteKind.INSERT_TEMPLATE, row.templateId, row.creatorUserId);
        try {
            int affected = withWrite(scope, () -> insertEntryTemplateRow(scope, row),
                BusinessTableAccess.insert("voucher_entry_template"));
            scope.afterAuditWrite(affected, row.templateId);
            return affected;
        } catch (RuntimeException | Error failure) {
            scope.failAuditWrite();
            throw failure;
        }
    }

    default int updateEntryTemplate(VoucherBusinessScope scope, VoucherCoreRow.EntryTemplate row) {
        return withTemplateAuditUpdate(scope, row, () -> updateEntryTemplateRow(scope, row));
    }

    default int reviseEntryTemplate(VoucherBusinessScope scope, VoucherCoreRow.EntryTemplate row) {
        scope.requireEntryTemplateEdit(row.templateId);
        return withTemplateAuditUpdate(scope, row, () -> reviseEntryTemplateRow(scope, row));
    }

    private static int withTemplateAuditUpdate(VoucherBusinessScope scope, VoucherCoreRow.EntryTemplate row,
        Supplier<Integer> update) {
        scope.beforeAuditWrite(VoucherBusinessScope.AuditWriteKind.UPDATE_TEMPLATE, row.templateId, null);
        try {
            int affected = withWrite(scope, update,
                BusinessTableAccess.update("voucher_entry_template"));
            scope.afterAuditWrite(affected, row.templateId);
            return affected;
        } catch (RuntimeException | Error failure) {
            scope.failAuditWrite();
            throw failure;
        }
    }

    default void removeEntryTemplateDefinition(VoucherBusinessScope scope, long templateId,
        int expectedLines, int expectedAuxiliaries) {
        scope.requireEntryTemplateEdit(templateId);
        int auxiliaries = withWrite(scope, () -> deleteEntryTemplateAuxiliaries(scope, templateId),
            BusinessTableAccess.delete("voucher_entry_template_aux"));
        int lines = withWrite(scope, () -> deleteEntryTemplateLines(scope, templateId),
            BusinessTableAccess.delete("voucher_entry_template_line"));
        if (lines != expectedLines || auxiliaries != expectedAuxiliaries) {
            throw new IllegalStateException("手工凭证模板原分录删除数量不符");
        }
    }

    default int insertEntryTemplateLine(VoucherBusinessScope scope, VoucherCoreRow.EntryTemplateLine row) {
        return withWrite(scope, () -> insertEntryTemplateLineRow(scope, row),
            BusinessTableAccess.insert("voucher_entry_template_line"));
    }

    default int insertEntryTemplateAuxiliary(VoucherBusinessScope scope, VoucherCoreRow.EntryTemplateAuxiliary row) {
        return withWrite(scope, () -> insertEntryTemplateAuxiliaryRow(scope, row),
            BusinessTableAccess.insert("voucher_entry_template_aux"));
    }

    default int insertSummary(VoucherBusinessScope scope, VoucherCoreRow.Summary row) {
        return withWrite(scope, () -> insertSummaryRow(scope, row), BusinessTableAccess.insert("voucher_summary"));
    }

    default int updateSummary(VoucherBusinessScope scope, VoucherCoreRow.Summary row) {
        return withWrite(scope, () -> updateSummaryRow(scope, row), BusinessTableAccess.update("voucher_summary"));
    }

    default int insertSummary(ExternalVoucherWriteScope scope, VoucherCoreRow.Summary row) {
        return withExternalWrite(scope, () -> insertSummaryRow(scope, row), BusinessTableAccess.insert("voucher_summary"));
    }

    default int countSummaryUse(VoucherBusinessScope scope, long summaryId, String summaryText, String usedAt) {
        return withWrite(scope, () -> incrementSummaryUse(scope, summaryId, summaryText, usedAt),
            BusinessTableAccess.update("voucher_summary"));
    }

    default int countSummaryUse(ExternalVoucherWriteScope scope, long summaryId, String summaryText, String usedAt) {
        return withExternalWrite(scope, () -> incrementSummaryUse(scope, summaryId, summaryText, usedAt),
            BusinessTableAccess.update("voucher_summary"));
    }

    default int insertType(VoucherBusinessScope scope, VoucherCoreRow.Type row) {
        return withWrite(scope, () -> insertTypeRow(scope, row), BusinessTableAccess.insert("voucher_type"));
    }

    default int updateType(VoucherBusinessScope scope, VoucherCoreRow.Type row) {
        return withWrite(scope, () -> updateTypeRow(scope, row), BusinessTableAccess.update("voucher_type"));
    }

    private static int withWrite(VoucherBusinessScope scope, Supplier<Integer> query,
        BusinessTableAccess... access) {
        if (scope == null) throw new IllegalArgumentException("凭证固定表写入作用域无效");
        scope.beforeSql();
        boolean claimed = false;
        Throwable failure = null;
        try {
            VoucherBusinessScope.requireForSql(scope, access);
            claimed = true;
            return query.get();
        } catch (RuntimeException | Error thrown) {
            failure = thrown;
            throw thrown;
        } finally {
            if (claimed) cleanup(scope::afterSql, failure);
            else if (failure != null) cleanup(scope::close, failure);
        }
    }

    private static int withExternalWrite(ExternalVoucherWriteScope scope, Supplier<Integer> query,
        BusinessTableAccess... access) {
        if (scope == null) throw new IllegalArgumentException("外部凭证固定表写入作用域无效");
        scope.beforeSql();
        boolean claimed = false;
        Throwable failure = null;
        try {
            ExternalVoucherWriteScope.requireForSql(scope, access);
            claimed = true;
            return query.get();
        } catch (RuntimeException | Error thrown) {
            failure = thrown;
            throw thrown;
        } finally {
            if (claimed) cleanup(scope::afterSql, failure);
            else if (failure != null) cleanup(scope::close, failure);
        }
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE,
        useGeneratedKeys = true, keyProperty = "row.voucherId", keyColumn = "voucher_id")
    @Insert("""
        <script>
        <bind name="voucherAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('voucher')"/>
        <bind name="verifiedOrigin" value="@com.fms.voucher.VoucherCoreMapper$FixedTableSql@manualOrigin(scope,row)"/>
        <bind name="attachmentCount" value="row.requireAttachmentCount()"/>
        INSERT INTO `${@com.fms.voucher.VoucherCoreMapper$FixedTableSql@fixedVoucherTable(scope, voucherAccess)}`
        (year, month, period_id, version_code, voucher_type, voucher_type_id, internal_no, formal_no, voucher_date,
         summary, source, source_no, source_version, status, created_by, creator_user_id, reviewed_by, posted_by, created_at,
         reviewed_at, posted_at, submission_version, entries_is_null, ever_posted, draft_revision, manual_origin_verified,
         attached_document_count)
        VALUES (#{row.year}, #{row.month}, #{row.periodId}, #{row.versionCode}, #{row.voucherType}, #{row.voucherTypeId},
         #{row.internalNo}, #{row.formalNo}, #{row.voucherDate}, #{row.summary}, #{row.source}, #{row.sourceNo},
         #{row.sourceVersion}, #{row.status}, #{row.createdBy}, #{row.creatorUserId,jdbcType=BIGINT}, #{row.reviewedBy}, #{row.postedBy}, #{row.createdAt},
         #{row.reviewedAt}, #{row.postedAt}, #{row.submissionVersion}, #{row.entriesIsNull}, 0, 1, #{verifiedOrigin,jdbcType=TINYINT},
         #{attachmentCount,jdbcType=SMALLINT})
        </script>
        """)
    int insertVoucherRow(@Param("scope") Object scope, @Param("row") VoucherCoreRow.Voucher row);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Update("""
        <script>
        <bind name="voucherAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@update('voucher')"/>
        <bind name="contentChanged" value="row.advanceDraftRevision"/>
        <bind name="nextStatus" value="row.status"/>
        <bind name="attachmentCount" value="row.requireAttachmentCount()"/>
        UPDATE `${@com.fms.voucher.VoucherCoreMapper$FixedTableSql@fixedVoucherTable(scope, voucherAccess)}` SET
        """ + SET_DRAFT_REVISION + """
            , year=#{row.year}, month=#{row.month},
            <if test="row.periodId != null">period_id=#{row.periodId,jdbcType=VARBINARY},</if>
            version_code=#{row.versionCode}, voucher_type=#{row.voucherType}, voucher_type_id=#{row.voucherTypeId,jdbcType=VARCHAR},
            internal_no=#{row.internalNo}, formal_no=#{row.formalNo}, sequence_no=#{row.sequenceNo,jdbcType=INTEGER},
            voucher_date=#{row.voucherDate}, summary=#{row.summary}, source=#{row.source},
            source_no=#{row.sourceNo}, source_version=#{row.sourceVersion}, status=#{row.status},
            <if test="row.expectedDraftRevision != null and attachmentCount != null">
                attached_document_count=#{attachmentCount,jdbcType=SMALLINT},
            </if>
            created_by=#{row.createdBy}, reviewed_by=#{row.reviewedBy}, posted_by=#{row.postedBy},
            created_at=#{row.createdAt}, reviewed_at=#{row.reviewedAt}, posted_at=#{row.postedAt},
            submission_version=#{row.submissionVersion}, entries_is_null=#{row.entriesIsNull},
            ever_posted=CASE WHEN #{row.everPosted,jdbcType=TINYINT}=1 AND BINARY #{row.status}=BINARY '已记账'
                THEN 1 ELSE ever_posted END
        WHERE voucher_id=#{row.voucherId}
        """ + UNPOSTED_VOUCHER_WRITE + """
          AND (
            (BINARY #{row.status}=BINARY '已记账' AND BINARY status=BINARY '已审核'
              AND #{row.everPosted,jdbcType=TINYINT}=1 AND #{row.sequenceNo,jdbcType=INTEGER} > 0
              AND COALESCE(OCTET_LENGTH(#{row.formalNo,jdbcType=VARCHAR}),0)>0
              AND COALESCE(OCTET_LENGTH(#{row.postedAt,jdbcType=VARCHAR}),0)>0
              AND COALESCE(OCTET_LENGTH(#{row.postedBy,jdbcType=VARCHAR}),0)>0)
            OR (BINARY #{row.status} IN ('草稿','待复核','已审核','已作废')
              AND #{row.everPosted,jdbcType=TINYINT}=0 AND #{row.sequenceNo,jdbcType=INTEGER} IS NULL
              AND COALESCE(OCTET_LENGTH(#{row.formalNo,jdbcType=VARCHAR}),0)=0
              AND COALESCE(OCTET_LENGTH(#{row.postedAt,jdbcType=VARCHAR}),0)=0
              AND COALESCE(OCTET_LENGTH(#{row.postedBy,jdbcType=VARCHAR}),0)=0)
          )
          <if test="row.expectedDraftRevision != null">
            AND draft_revision=#{row.expectedDraftRevision,jdbcType=BIGINT} AND BINARY status=BINARY '草稿'
          </if>
        """ + DRAFT_REVISION_CAPACITY + """
        </script>
        """)
    int updateVoucherRow(@Param("scope") Object scope, @Param("row") VoucherCoreRow.Voucher row);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Update("""
        <script>
        <bind name="voucherAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@update('voucher')"/>
        <bind name="contentChanged" value="false"/>
        <bind name="nextStatus" value="status"/>
        UPDATE `${@com.fms.voucher.VoucherCoreMapper$FixedTableSql@fixedVoucherTable(scope, voucherAccess)}`
        SET
        """ + SET_DRAFT_REVISION + """
            , status=#{status}, reviewed_by=#{reviewedBy}, reviewed_at=#{reviewedAt},
            submission_version=#{submissionVersion}
        WHERE voucher_id=#{voucherId} AND BINARY status=BINARY '草稿'
          AND BINARY #{status}=BINARY '待复核' AND submission_version=#{submissionVersion}-1
        """ + UNPOSTED_VOUCHER_WRITE + """
        """ + DRAFT_REVISION_CAPACITY + """
        </script>
        """)
    int updateVoucherSubmissionRow(@Param("scope") Object scope, @Param("voucherId") long voucherId,
        @Param("status") String status, @Param("reviewedBy") String reviewedBy,
        @Param("reviewedAt") String reviewedAt, @Param("submissionVersion") int submissionVersion);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Update("""
        <script>
        UPDATE `${target.voucherTable}` SET draft_revision=draft_revision+1
        WHERE voucher_id=#{target.voucherId} AND creator_user_id &lt;=> #{target.creatorUserId,jdbcType=BIGINT}
          AND BINARY status=BINARY '草稿' AND ever_posted=0 AND sequence_no IS NULL
          AND COALESCE(formal_no,'')='' AND COALESCE(posted_at,'')='' AND COALESCE(posted_by,'')=''
          AND draft_revision BETWEEN 1 AND 9223372036854775806
        </script>
        """)
    int incrementAuxiliaryDraftRevision(@Param("target") AuxiliaryDraftTarget target);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE,
        useGeneratedKeys = true, keyProperty = "row.entryId", keyColumn = "entry_id")
    @Insert("""
        <script>
        <bind name="entryAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('voucher_entry')"/>
        INSERT INTO `${@com.fms.voucher.VoucherCoreMapper$FixedTableSql@fixedVoucherTable(scope, entryAccess)}`
        (voucher_id, entry_ordinal, line_no, subject_code, subject_name, summary, debit_amount, credit_amount,
         cash_flow_item_key, source_line_no, source_aggregation_key, source_rule_entry_sequence,
         auxiliaries_is_null, source_line_nos_is_null)
        VALUES (#{row.voucherId}, #{row.entryOrdinal}, #{row.lineNo}, #{row.subjectCode},
         #{row.subjectName}, #{row.summary}, #{row.debitAmount}, #{row.creditAmount}, #{row.cashFlowItemKey},
         #{row.sourceLineNo}, #{row.sourceAggregationKey}, #{row.sourceRuleEntrySequence},
         #{row.auxiliariesIsNull}, #{row.sourceLineNosIsNull})
        </script>
        """)
    int insertEntryRow(@Param("scope") Object scope, @Param("row") VoucherCoreRow.Entry row);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="auxiliaryAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('voucher_entry_auxiliary')"/>
        INSERT INTO `${@com.fms.voucher.VoucherCoreMapper$FixedTableSql@fixedVoucherTable(scope, auxiliaryAccess)}`
        (entry_id, auxiliary_ordinal, dim_code, dim_name, value_code, value_name)
        VALUES (#{row.entryId}, #{row.auxiliaryOrdinal}, #{row.dimCode}, #{row.dimName}, #{row.valueCode}, #{row.valueName})
        </script>
        """)
    int insertEntryAuxiliaryRow(@Param("scope") Object scope,
        @Param("row") VoucherCoreRow.EntryAuxiliary row);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE,
        useGeneratedKeys = true, keyProperty = "row.combinationId", keyColumn = "combination_id")
    @Insert("""
        <script>
        <bind name="target" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('voucher_entry_combination')"/>
        INSERT INTO `${@com.fms.voucher.VoucherCoreMapper$FixedTableSql@fixedVoucherTable(scope, target)}`
        (entry_id, combination_key, combination_ordinal, debit_amount, credit_amount)
        VALUES (#{row.entryId}, #{row.combinationKey}, #{row.combinationOrdinal}, #{row.debit}, #{row.credit})
        </script>
        """)
    int insertEntryCombinationRow(@Param("scope") Object scope, @Param("row") VoucherCoreRow.EntryCombination row);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="target" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('voucher_entry_combination_value')"/>
        INSERT INTO `${@com.fms.voucher.VoucherCoreMapper$FixedTableSql@fixedVoucherTable(scope, target)}`
        (combination_id, dim_type_id, value_id, dim_code, dim_name, value_code, value_name)
        VALUES (#{row.combinationId}, #{row.dimTypeId}, #{row.valueId}, #{row.dimCode}, #{row.dimName}, #{row.valueCode}, #{row.valueName})
        </script>
        """)
    int insertEntryCombinationValueRow(@Param("scope") Object scope, @Param("row") VoucherCoreRow.EntryCombination row);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="combination" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher_entry_combination')"/>
        <bind name="item" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher_entry_combination_value')"/>
        SELECT c.entry_id AS entryId, c.combination_id AS combinationId, c.combination_key AS combinationKey,
            c.combination_ordinal AS combinationOrdinal, c.debit_amount AS debit, c.credit_amount AS credit,
            i.dim_type_id AS dimTypeId, i.value_id AS valueId, i.dim_code AS dimCode, i.dim_name AS dimName,
            i.value_code AS valueCode, i.value_name AS valueName
        FROM `${@com.fms.voucher.VoucherCoreMapper$FixedTableSql@fixedVoucherTable(scope, combination)}` c
        LEFT JOIN `${@com.fms.voucher.VoucherCoreMapper$FixedTableSql@fixedVoucherTable(scope, item)}` i ON i.combination_id=c.combination_id
        WHERE c.entry_id IN
        <foreach collection="entryIds" item="id" open="(" separator="," close=")">#{id}</foreach>
        <if test="after != null">
          AND (c.entry_id &gt; #{after.entryId}
            OR c.entry_id = #{after.entryId} AND c.combination_ordinal &gt; #{after.combinationOrdinal}
            OR c.entry_id = #{after.entryId} AND c.combination_ordinal = #{after.combinationOrdinal}
              AND BINARY COALESCE(i.dim_type_id, '') &gt; BINARY COALESCE(#{after.dimTypeId,jdbcType=VARCHAR}, ''))
        </if>
        ORDER BY c.entry_id, c.combination_ordinal, BINARY COALESCE(i.dim_type_id, '') LIMIT 200
        </script>
        """)
    List<VoucherCoreRow.EntryCombination> queryEntryCombinationRows(@Param("scope") Object scope,
        @Param("entryIds") List<Long> entryIds, @Param("after") VoucherCoreRow.EntryCombination after);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Delete("""
        <script>
        <bind name="combination" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher_entry_combination')"/>
        <bind name="item" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@delete('voucher_entry_combination_value')"/>
        DELETE i FROM `${@com.fms.voucher.VoucherCoreMapper$FixedTableSql@fixedVoucherTable(scope, item)}` i
        INNER JOIN `${@com.fms.voucher.VoucherCoreMapper$FixedTableSql@fixedVoucherTable(scope, combination)}` c ON i.combination_id=c.combination_id
        WHERE c.entry_id IN
        <foreach collection="entryIds" item="id" open="(" separator="," close=")">#{id}</foreach>
        </script>
        """)
    int deleteEntryCombinationValues(@Param("scope") Object scope, @Param("entryIds") List<Long> entryIds);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Delete("""
        <script>
        <bind name="target" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@delete('voucher_entry_combination')"/>
        DELETE FROM `${@com.fms.voucher.VoucherCoreMapper$FixedTableSql@fixedVoucherTable(scope, target)}` WHERE entry_id IN
        <foreach collection="entryIds" item="id" open="(" separator="," close=")">#{id}</foreach>
        </script>
        """)
    int deleteEntryCombinationRows(@Param("scope") Object scope, @Param("entryIds") List<Long> entryIds);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="sourceLineAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('voucher_entry_source_line')"/>
        INSERT INTO `${@com.fms.voucher.VoucherCoreMapper$FixedTableSql@fixedVoucherTable(scope, sourceLineAccess)}` (entry_id, source_ordinal, source_line_no)
        VALUES (#{row.entryId}, #{row.sourceOrdinal}, #{row.sourceLineNo})
        </script>
        """)
    int insertEntrySourceLineRow(@Param("scope") Object scope,
        @Param("row") VoucherCoreRow.EntrySourceLine row);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Delete("""
        <script>
        <bind name="auxiliaryAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@delete('voucher_entry_auxiliary')"/>
        <bind name="entryAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher_entry')"/>
        DELETE auxiliary FROM `${@com.fms.voucher.VoucherCoreMapper$FixedTableSql@fixedVoucherTable(scope, auxiliaryAccess)}` auxiliary
        INNER JOIN `${@com.fms.voucher.VoucherCoreMapper$FixedTableSql@fixedVoucherTable(scope, entryAccess)}` entry ON entry.entry_id=auxiliary.entry_id
        WHERE entry.voucher_id=#{voucherId}
        </script>
        """)
    int deleteEntryAuxiliariesByVoucher(@Param("scope") Object scope, @Param("voucherId") long voucherId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="voucherAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher')"/>
        <bind name="entryAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher_entry')"/>
        SELECT e.auxiliaries_is_null
        FROM `${scope.getTable(voucherAccess)}` v
        JOIN `${scope.getTable(entryAccess)}` e ON e.voucher_id=v.voucher_id
        WHERE v.voucher_id=#{voucherId} AND e.entry_id=#{entryId} AND v.creator_user_id &lt;=> #{creatorUserId}
          AND BINARY v.status=BINARY '草稿' AND v.ever_posted=0 AND v.sequence_no IS NULL
          AND COALESCE(v.formal_no,'')='' AND COALESCE(v.posted_at,'')='' AND COALESCE(v.posted_by,'')=''
        FOR UPDATE
        </script>
        """)
    List<Integer> lockDraftEntryAuxiliaryFlag(@Param("scope") VoucherBusinessScope scope,
        @Param("voucherId") long voucherId, @Param("entryId") long entryId, @Param("creatorUserId") Long creatorUserId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Delete("""
        <script>
        <bind name="auxiliaryAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@delete('voucher_entry_auxiliary')"/>
        DELETE FROM `${scope.getTable(auxiliaryAccess)}` WHERE entry_id=#{entryId}
        </script>
        """)
    int deleteAuxiliariesForEntry(@Param("scope") VoucherBusinessScope scope, @Param("entryId") long entryId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Update("""
        <script>
        <bind name="entryAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@update('voucher_entry')"/>
        UPDATE `${scope.getTable(entryAccess)}` SET auxiliaries_is_null=1
        WHERE voucher_id=#{voucherId} AND entry_id=#{entryId} AND auxiliaries_is_null=0
        </script>
        """)
    int markDraftEntryAuxiliariesNull(@Param("scope") VoucherBusinessScope scope,
        @Param("voucherId") long voucherId, @Param("entryId") long entryId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Delete("""
        <script>
        <bind name="sourceLineAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@delete('voucher_entry_source_line')"/>
        <bind name="entryAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher_entry')"/>
        DELETE source_line FROM `${@com.fms.voucher.VoucherCoreMapper$FixedTableSql@fixedVoucherTable(scope, sourceLineAccess)}` source_line
        INNER JOIN `${@com.fms.voucher.VoucherCoreMapper$FixedTableSql@fixedVoucherTable(scope, entryAccess)}` entry ON entry.entry_id=source_line.entry_id
        WHERE entry.voucher_id=#{voucherId}
        </script>
        """)
    int deleteEntrySourceLinesByVoucher(@Param("scope") Object scope, @Param("voucherId") long voucherId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Delete("""
        <script>
        <bind name="entryAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@delete('voucher_entry')"/>
        DELETE FROM `${@com.fms.voucher.VoucherCoreMapper$FixedTableSql@fixedVoucherTable(scope, entryAccess)}` WHERE voucher_id=#{voucherId}
        </script>
        """)
    int deleteEntriesByVoucher(@Param("scope") Object scope, @Param("voucherId") long voucherId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE,
        useGeneratedKeys = true, keyProperty = "row.templateId", keyColumn = "template_id")
    @Insert("""
        <script>
        <bind name="templateAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('voucher_entry_template')"/>
        INSERT INTO `${scope.getTable(templateAccess)}`
        (year, version_code, template_name, created_by, creator_user_id, created_at, updated_at,
         entries_is_null, enabled, archived)
        VALUES (#{row.year}, #{row.versionCode}, #{row.templateName}, #{row.createdBy}, #{row.creatorUserId,jdbcType=BIGINT},
         #{row.createdAt}, #{row.updatedAt}, #{row.entriesIsNull}, #{row.enabled}, #{row.archived})
        </script>
        """)
    int insertEntryTemplateRow(@Param("scope") VoucherBusinessScope scope,
        @Param("row") VoucherCoreRow.EntryTemplate row);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Update("""
        <script>
        <bind name="templateAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@update('voucher_entry_template')"/>
        UPDATE `${scope.getTable(templateAccess)}` SET enabled=#{row.enabled}, archived=#{row.archived},
            updated_at=#{row.updatedAt}
        WHERE template_id=#{row.templateId} AND archived=0
        </script>
        """)
    int updateEntryTemplateRow(@Param("scope") VoucherBusinessScope scope,
        @Param("row") VoucherCoreRow.EntryTemplate row);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Update("""
        <script>
        <bind name="templateAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@update('voucher_entry_template')"/>
        UPDATE `${scope.getTable(templateAccess)}` SET version_code=#{row.versionCode}, template_name=#{row.templateName},
            entries_is_null=#{row.entriesIsNull}, updated_at=#{row.updatedAt}
        WHERE template_id=#{row.templateId} AND year=#{row.year} AND archived=0
        </script>
        """)
    int reviseEntryTemplateRow(@Param("scope") VoucherBusinessScope scope,
        @Param("row") VoucherCoreRow.EntryTemplate row);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Delete("""
        <script>
        <bind name="auxAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@delete('voucher_entry_template_aux')"/>
        DELETE FROM `${scope.getTable(auxAccess)}` WHERE template_id=#{templateId}
        </script>
        """)
    int deleteEntryTemplateAuxiliaries(@Param("scope") VoucherBusinessScope scope, @Param("templateId") long templateId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Delete("""
        <script>
        <bind name="lineAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@delete('voucher_entry_template_line')"/>
        DELETE FROM `${scope.getTable(lineAccess)}` WHERE template_id=#{templateId}
        </script>
        """)
    int deleteEntryTemplateLines(@Param("scope") VoucherBusinessScope scope, @Param("templateId") long templateId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="lineAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('voucher_entry_template_line')"/>
        INSERT INTO `${scope.getTable(lineAccess)}`
        (template_id, entry_ordinal, line_no, subject_code, subject_name, summary, direction, amount, auxiliaries_is_null)
        VALUES (#{row.templateId}, #{row.entryOrdinal}, #{row.lineNo}, #{row.subjectCode}, #{row.subjectName},
         #{row.summary}, #{row.direction}, #{row.amount}, #{row.auxiliariesIsNull})
        </script>
        """)
    int insertEntryTemplateLineRow(@Param("scope") VoucherBusinessScope scope,
        @Param("row") VoucherCoreRow.EntryTemplateLine row);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="auxiliaryAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('voucher_entry_template_aux')"/>
        INSERT INTO `${scope.getTable(auxiliaryAccess)}`
        (template_id, entry_ordinal, auxiliary_ordinal, dim_code, dim_name, value_code, value_name)
        VALUES (#{row.templateId}, #{row.entryOrdinal}, #{row.auxiliaryOrdinal}, #{row.dimCode}, #{row.dimName},
         #{row.valueCode}, #{row.valueName})
        </script>
        """)
    int insertEntryTemplateAuxiliaryRow(@Param("scope") VoucherBusinessScope scope,
        @Param("row") VoucherCoreRow.EntryTemplateAuxiliary row);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE,
        useGeneratedKeys = true, keyProperty = "row.summaryId", keyColumn = "summary_id")
    @Insert("""
        <script>
        <bind name="summaryAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('voucher_summary')"/>
        INSERT INTO `${@com.fms.voucher.VoucherCoreMapper$FixedTableSql@fixedVoucherTable(scope, summaryAccess)}`
        (category, summary_text, usage_count, enabled, updated_at)
        VALUES (#{row.category,jdbcType=LONGVARCHAR}, #{row.summaryText}, #{row.usageCount}, #{row.enabled}, #{row.updatedAt})
        </script>
        """)
    int insertSummaryRow(@Param("scope") Object scope, @Param("row") VoucherCoreRow.Summary row);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Update("""
        <script>
        <bind name="summaryAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@update('voucher_summary')"/>
        UPDATE `${@com.fms.voucher.VoucherCoreMapper$FixedTableSql@fixedVoucherTable(scope, summaryAccess)}` SET category=#{row.category,jdbcType=LONGVARCHAR}, summary_text=#{row.summaryText},
            enabled=#{row.enabled}, updated_at=#{row.updatedAt}
        WHERE summary_id=#{row.summaryId}
        </script>
        """)
    int updateSummaryRow(@Param("scope") Object scope, @Param("row") VoucherCoreRow.Summary row);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Update("""
        <script>
        <bind name="summaryAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@update('voucher_summary')"/>
        UPDATE `${@com.fms.voucher.VoucherCoreMapper$FixedTableSql@fixedVoucherTable(scope, summaryAccess)}`
        SET usage_count = usage_count + 1, updated_at = #{usedAt}
        WHERE summary_id = #{summaryId} AND enabled = 1
            AND CAST(summary_text AS BINARY) = CAST(#{summaryText} AS BINARY)
        </script>
        """)
    int incrementSummaryUse(@Param("scope") Object scope, @Param("summaryId") long summaryId,
        @Param("summaryText") String summaryText, @Param("usedAt") String usedAt);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        <bind name="typeAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('voucher_type')"/>
        INSERT INTO `${scope.getTable(typeAccess)}`
        (type_code, type_name, voucher_word, number_prefix, number_rule, default_type, enabled, system_preset)
        VALUES (#{row.typeCode}, #{row.typeName}, #{row.voucherWord}, #{row.numberPrefix}, #{row.numberRule},
         #{row.defaultType}, #{row.enabled}, #{row.systemPreset})
        </script>
        """)
    int insertTypeRow(@Param("scope") VoucherBusinessScope scope, @Param("row") VoucherCoreRow.Type row);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        <script>
        INSERT INTO `${context.voucherTypeInitializationTable}`
        (type_code, type_name, voucher_word, number_prefix, number_rule, default_type, enabled, system_preset)
        VALUES
        <foreach collection="rows" item="row" separator=",">
          (#{row.typeCode}, #{row.typeName}, #{row.voucherWord}, #{row.numberPrefix}, #{row.numberRule},
           #{row.defaultType}, #{row.enabled}, #{row.systemPreset})
        </foreach>
        </script>
        """)
    int insertProvisioningTypeRows(@Param("context") ProvisioningContext context,
        @Param("rows") List<VoucherCoreRow.Type> rows);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT type_code AS typeCode, type_name AS typeName, voucher_word AS voucherWord,
            number_prefix AS numberPrefix, number_rule AS numberRule,
            default_type AS defaultType, enabled, system_preset AS systemPreset
        FROM `${context.voucherTypeInitializationTable}`
        ORDER BY type_code LIMIT 5
        """)
    List<VoucherCoreRow.Type> queryProvisioningTypeRows(@Param("context") ProvisioningContext context);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Update("""
        <script>
        <bind name="typeAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@update('voucher_type')"/>
        UPDATE `${scope.getTable(typeAccess)}` SET type_name=#{row.typeName}, voucher_word=#{row.voucherWord},
            number_prefix=#{row.numberPrefix}, number_rule=#{row.numberRule}, default_type=#{row.defaultType},
            enabled=#{row.enabled}, system_preset=#{row.systemPreset}
        WHERE type_code=#{row.typeCode}
        </script>
        """)
    int updateTypeRow(@Param("scope") VoucherBusinessScope scope, @Param("row") VoucherCoreRow.Type row);

    default boolean hasAnyVoucherRows(TenantArchiveTableReadScope scope) {
        return withArchiveSelect(scope, "voucher", () -> queryHasAnyVoucherRows(scope) != null);
    }

    private static <T> T withArchiveSelect(TenantArchiveTableReadScope scope, String logicalName,
        Supplier<T> query) {
        if (scope == null) throw new IllegalArgumentException("企业归档凭证读取作用域无效");
        scope.beforeSql(logicalName);
        boolean claimed = false;
        Throwable failure = null;
        try {
            TenantArchiveTableReadScope.requireForSql(scope, logicalName);
            scope.getTable(logicalName);
            claimed = true;
            return query.get();
        } catch (RuntimeException | Error thrown) {
            failure = thrown;
            throw thrown;
        } finally {
            if (claimed) cleanup(scope::afterSql, failure);
            else if (failure != null) cleanup(scope::close, failure);
        }
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        SELECT 1 FROM `${scope.getTable('voucher')}` LIMIT 1
        </script>
        """)
    Integer queryHasAnyVoucherRows(@Param("scope") TenantArchiveTableReadScope scope);

    /** 按年度和科目汇总已记账分录的借方减贷方；无匹配分录返回0；兼容旧来源且不按凭证来源版本码筛选。 */
    default BigDecimal postedBalanceForFundBusiness(FundBusinessScope scope, int year, String subjectCode) {
        return withFundSelect(scope, () -> queryPostedBalanceForFundBusiness(scope, year, subjectCode),
            BusinessTableAccess.select("voucher"), BusinessTableAccess.select("voucher_entry"));
    }

    default Optional<VoucherCoreRow.BusinessReference> findAssetBusinessVoucherReference(
        AssetBusinessScope scope, long voucherId) {
        if (voucherId <= 0) throw new IllegalArgumentException("凭证ID无效");
        return withAssetSelect(scope, () -> queryAssetBusinessVoucherReference(scope, voucherId),
            BusinessTableAccess.select("voucher"));
    }

    default Optional<VoucherCoreRow.BusinessReference> findFundBusinessVoucherStatus(
        FundBusinessScope scope, long voucherId) {
        if (voucherId <= 0) throw new IllegalArgumentException("凭证ID无效");
        return withFundSelect(scope, () -> queryFundBusinessVoucherStatus(scope, voucherId),
            BusinessTableAccess.select("voucher"));
    }

    default Optional<VoucherCoreRow.BusinessReference> findFundBusinessVoucherForLink(
        FundBusinessScope scope, long voucherId) {
        if (voucherId <= 0) throw new IllegalArgumentException("凭证ID无效");
        return withFundSelect(scope, () -> queryFundBusinessVoucherAmounts(scope, voucherId, null, null),
            BusinessTableAccess.select("voucher"), BusinessTableAccess.select("voucher_entry"))
            .stream().findFirst();
    }

    default List<VoucherCoreRow.BusinessReference> findFundBusinessVoucherCandidates(
        FundBusinessScope scope, int year, int month) {
        if (year < 1 || month < 1 || month > 12) throw new IllegalArgumentException("凭证期间无效");
        return withFundSelect(scope, () -> queryFundBusinessVoucherAmounts(scope, null, year, month),
            BusinessTableAccess.select("voucher"), BusinessTableAccess.select("voucher_entry"));
    }

    default List<VoucherCoreRow.CashFlowEntry> postedCashFlowEntries(ReportReadScope scope, int year, int month) {
        return withReportSelect(scope, () -> queryPostedCashFlowEntries(scope, year, month),
            BusinessTableAccess.select("voucher"), BusinessTableAccess.select("voucher_entry"));
    }

    default List<VoucherCoreRow.CashFlowEntry> postedCashFlowEntries(ReportWriteScope scope, int year, int month) {
        return withReportWriteSelect(scope, () -> queryPostedCashFlowEntriesForWrite(scope, year, month),
            BusinessTableAccess.select("voucher"), BusinessTableAccess.select("voucher_entry"));
    }

    default List<VoucherCoreRow.Voucher> findReportVoucherRows(ReportReadScope scope, int year, Integer month) {
        return withReportSelect(scope, () -> queryReportVoucherRowsForRead(scope, year, month),
            BusinessTableAccess.select("voucher"));
    }

    default List<VoucherCoreRow.Voucher> findReportVoucherRows(ReportWriteScope scope, int year, Integer month) {
        return withReportWriteSelect(scope, () -> queryReportVoucherRowsForWrite(scope, year, month),
            BusinessTableAccess.select("voucher"));
    }

    default List<VoucherCoreRow.Entry> findReportEntryRows(ReportReadScope scope, List<Long> voucherIds) {
        if (voucherIds == null || voucherIds.isEmpty()) return List.of();
        return withReportSelect(scope, () -> queryReportEntryRowsForRead(scope, voucherIds),
            BusinessTableAccess.select("voucher_entry"));
    }

    default List<VoucherCoreRow.Entry> findReportEntryRows(ReportWriteScope scope, List<Long> voucherIds) {
        if (voucherIds == null || voucherIds.isEmpty()) return List.of();
        return withReportWriteSelect(scope, () -> queryReportEntryRowsForWrite(scope, voucherIds),
            BusinessTableAccess.select("voucher_entry"));
    }

    default Optional<VoucherCoreRow.Voucher> findPrintVoucherRow(PrintUseScope scope, long voucherId) {
        return withPrintSelect(scope, () -> queryPrintVoucherRows(scope, voucherId).stream().findFirst(),
            BusinessTableAccess.select("voucher"), BusinessTableAccess.select("business_number_reservation"));
    }

    default List<VoucherCoreRow.Entry> findPrintEntryRows(PrintUseScope scope, long voucherId) {
        return withPrintSelect(scope, () -> queryPrintEntryRows(scope, voucherId),
            BusinessTableAccess.select("voucher_entry"));
    }

    default List<VoucherCoreRow.EntryAuxiliary> findPrintEntryAuxiliaryRows(
        PrintUseScope scope, List<Long> entryIds) {
        if (entryIds == null || entryIds.isEmpty()) return List.of();
        return withPrintSelect(scope, () -> queryPrintEntryAuxiliaryRows(scope, entryIds),
            BusinessTableAccess.select("voucher_entry_auxiliary"));
    }

    default List<VoucherCoreRow.EntrySourceLine> findPrintEntrySourceLineRows(
        PrintUseScope scope, List<Long> entryIds) {
        if (entryIds == null || entryIds.isEmpty()) return List.of();
        return withPrintSelect(scope, () -> queryPrintEntrySourceLineRows(scope, entryIds),
            BusinessTableAccess.select("voucher_entry_source_line"));
    }

    default Optional<VoucherCoreRow.Voucher> lockCrossVoucherReviewTarget(
            com.fms.tenant.TenantTableRouteService.CrossTenantVoucherWriteScope scope, long voucherId) {
        List<VoucherCoreRow.Voucher> rows = withCrossVoucherWriteSql(scope,
            () -> queryCrossVoucherReviewWriteRow(scope, voucherId, true),
            BusinessTableAccess.select("voucher"), BusinessTableAccess.select("business_number_reservation"));
        if (rows.size() > 1) throw new IllegalStateException("跨企凭证目标不唯一");
        return rows.stream().findFirst();
    }

    default VoucherCoreRow.Voucher readCrossVoucherReviewWritten(
            com.fms.tenant.TenantTableRouteService.CrossTenantVoucherWriteScope scope) {
        long id = scope.getVoucherId();
        List<VoucherCoreRow.Voucher> rows = withCrossVoucherWriteSql(scope,
            () -> queryCrossVoucherReviewWriteRow(scope, id, false),
            BusinessTableAccess.select("voucher"), BusinessTableAccess.select("business_number_reservation"));
        if (rows.size() != 1) throw new IllegalStateException("跨企凭证写后目标不唯一");
        return rows.get(0);
    }

    default int updateCrossVoucherReview(
            com.fms.tenant.TenantTableRouteService.CrossTenantVoucherWriteScope scope, String reviewedAt) {
        return withCrossVoucherWriteSql(scope, () -> updateCrossVoucherReviewRow(scope, reviewedAt),
            BusinessTableAccess.update("voucher"));
    }
    default List<VoucherCoreRow.Voucher> findCrossTenantVoucherRows(CrossTenantVoucherReadScope scope,
        Integer year, Integer month) {
        return withCrossTenantSelect(scope,
            () -> queryCrossTenantVoucherRows(scope, null, year, month, scope.isReviewOnly()),
            BusinessTableAccess.select("voucher"));
    }

    default Optional<VoucherCoreRow.Voucher> findCrossTenantVoucherRow(CrossTenantVoucherReadScope scope,
        long voucherId) {
        return withCrossTenantSelect(scope,
            () -> queryCrossTenantVoucherRows(scope, voucherId, null, null, scope.isReviewOnly()).stream().findFirst(),
            BusinessTableAccess.select("voucher"));
    }

    default List<VoucherCoreRow.Entry> findCrossTenantEntryRows(CrossTenantVoucherReadScope scope,
        List<Long> voucherIds) {
        if (voucherIds == null || voucherIds.isEmpty()) return List.of();
        return withCrossTenantSelect(scope, () -> queryCrossTenantEntryRows(scope, voucherIds),
            BusinessTableAccess.select("voucher_entry"));
    }

    default List<VoucherCoreRow.EntryAuxiliary> findCrossTenantEntryAuxiliaryRows(
        CrossTenantVoucherReadScope scope, List<Long> entryIds) {
        if (entryIds == null || entryIds.isEmpty()) return List.of();
        return withCrossTenantSelect(scope, () -> queryCrossTenantEntryAuxiliaryRows(scope, entryIds),
            BusinessTableAccess.select("voucher_entry_auxiliary"));
    }

    default List<VoucherCoreRow.EntrySourceLine> findCrossTenantEntrySourceLineRows(
        CrossTenantVoucherReadScope scope, List<Long> entryIds) {
        if (entryIds == null || entryIds.isEmpty()) return List.of();
        return withCrossTenantSelect(scope, () -> queryCrossTenantEntrySourceLineRows(scope, entryIds),
            BusinessTableAccess.select("voucher_entry_source_line"));
    }

    default List<VoucherCoreRow.Voucher> findExternalVoucherRows(ExternalAccountingBusinessReadScope scope,
        Integer year, Integer month) {
        if (scope == null) throw new IllegalArgumentException("外部凭证读取作用域无效");
        if (year != scope.getYear()) throw new IllegalArgumentException("外部凭证读取年度与授权年度不一致");
        return withExternalSelect(scope, () -> queryExternalVoucherRows(scope, year, month));
    }

    default List<VoucherCoreRow.Voucher> findLedgerVoucherRows(AccountingBusinessReadScope scope,
        int year, int throughMonth, boolean includeUnposted) {
        return findLedgerVoucherRows(scope, year, throughMonth, includeUnposted, null);
    }

    default List<VoucherCoreRow.Voucher> findLedgerVoucherRows(AccountingBusinessReadScope scope,
        int year, int throughMonth, boolean includeUnposted, java.time.LocalDate throughDate) {
        return findLedgerVoucherRows(scope, year, throughMonth, includeUnposted, throughDate, null);
    }

    default List<VoucherCoreRow.Voucher> findLedgerVoucherRows(AccountingBusinessReadScope scope,
        int year, int throughMonth, boolean includeUnposted, java.time.LocalDate throughDate, Long creatorUserId) {
        if (scope == null) throw new IllegalArgumentException("账簿凭证读取作用域无效");
        if (year != scope.getYear()) throw new IllegalArgumentException("账簿凭证读取年度与授权年度不一致");
        scope.requireLedgerVoucherSelection(includeUnposted, creatorUserId);
        var result = new java.util.ArrayList<VoucherCoreRow.Voucher>();
        Long after = null;
        for (;;) {
            Long cursor = after;
            var batch = withAccountingBusinessRead(scope,
                () -> queryLedgerVoucherRows(scope, year, throughMonth, includeUnposted, cursor, throughDate, creatorUserId));
            if (batch == null || batch.size() > LEDGER_READ_BATCH_SIZE) throw incompleteLedgerBatch();
            if (batch.isEmpty()) return List.copyOf(result);
            for (var row : batch) {
                if (row == null || row.voucherId == null || row.voucherId <= 0 || after != null && row.voucherId <= after
                    || creatorUserId != null && !creatorUserId.equals(row.creatorUserId)) throw incompleteLedgerBatch();
                after = row.voucherId;
                result.add(row);
            }
        }
    }

    default List<VoucherCoreRow.Entry> findLedgerEntryRows(AccountingBusinessReadScope scope,
        List<Long> voucherIds) {
        if (voucherIds == null || voucherIds.isEmpty()) return List.of();
        if (java.util.Set.copyOf(voucherIds).size() != voucherIds.size()) throw incompleteLedgerBatch();
        var result = new java.util.ArrayList<VoucherCoreRow.Entry>();
        for (int start = 0; start < voucherIds.size(); start += LEDGER_READ_BATCH_SIZE) {
            var parents = List.copyOf(voucherIds.subList(start, Math.min(voucherIds.size(), start + LEDGER_READ_BATCH_SIZE)));
            Long after = null;
            for (;;) {
                Long cursor = after;
                var batch = withAccountingBusinessRead(scope, () -> queryLedgerEntryRows(scope, parents, cursor));
                if (batch == null || batch.size() > LEDGER_READ_BATCH_SIZE) throw incompleteLedgerBatch();
                if (batch.isEmpty()) break;
                for (var row : batch) {
                    if (row == null || row.entryId == null || row.entryId <= 0 || row.voucherId == null || row.entryOrdinal == null || row.entryOrdinal < 1
                        || !parents.contains(row.voucherId) || after != null && row.entryId <= after) throw incompleteLedgerBatch();
                    after = row.entryId;
                    result.add(row);
                }
            }
        }
        result.sort(java.util.Comparator.comparing((VoucherCoreRow.Entry row) -> row.voucherId)
            .thenComparing(row -> row.entryOrdinal).thenComparing(row -> row.entryId));
        // 查询按物理ID翻页，原分录数组按每张凭证从1起排。缺位时不能把剩余行当完整凭证汇总。
        Long previousVoucher = null;
        int expectedOrdinal = 1;
        for (var entry : result) {
            if (!entry.voucherId.equals(previousVoucher)) expectedOrdinal = 1;
            if (entry.entryOrdinal != expectedOrdinal++) throw incompleteLedgerBatch();
            previousVoucher = entry.voucherId;
        }
        return List.copyOf(result);
    }

    default List<VoucherCoreRow.EntryAuxiliary> findLedgerEntryAuxiliaryRows(AccountingBusinessReadScope scope,
        List<Long> entryIds) {
        if (entryIds == null || entryIds.isEmpty()) return List.of();
        if (java.util.Set.copyOf(entryIds).size() != entryIds.size()) throw incompleteLedgerBatch();
        var result = new java.util.ArrayList<VoucherCoreRow.EntryAuxiliary>();
        for (int start = 0; start < entryIds.size(); start += LEDGER_READ_BATCH_SIZE) {
            var parents = List.copyOf(entryIds.subList(start, Math.min(entryIds.size(), start + LEDGER_READ_BATCH_SIZE)));
            Long afterEntry = null;
            Integer afterOrdinal = null;
            for (;;) {
                Long cursorEntry = afterEntry;
                Integer cursorOrdinal = afterOrdinal;
                var batch = withAccountingBusinessRead(scope,
                    () -> queryLedgerEntryAuxiliaryRows(scope, parents, cursorEntry, cursorOrdinal));
                if (batch == null || batch.size() > LEDGER_READ_BATCH_SIZE) throw incompleteLedgerBatch();
                if (batch.isEmpty()) break;
                for (var row : batch) {
                    if (row == null || row.entryId == null || row.auxiliaryOrdinal == null || row.auxiliaryOrdinal < 1
                        || !parents.contains(row.entryId) || afterEntry != null && row.entryId < afterEntry
                        || row.auxiliaryOrdinal != (row.entryId.equals(afterEntry) ? afterOrdinal + 1 : 1)) throw incompleteLedgerBatch();
                    afterEntry = row.entryId;
                    afterOrdinal = row.auxiliaryOrdinal;
                    result.add(row);
                }
            }
        }
        result.sort(java.util.Comparator.comparing((VoucherCoreRow.EntryAuxiliary row) -> row.entryId)
            .thenComparing(row -> row.auxiliaryOrdinal));
        return List.copyOf(result);
    }

    private static IllegalStateException incompleteLedgerBatch() {
        return new IllegalStateException("账簿来源分批读取的行数、稳定键或归属不一致");
    }

    default List<VoucherCoreRow.Entry> findExternalEntryRows(ExternalAccountingBusinessReadScope scope,
        List<Long> voucherIds) {
        if (voucherIds == null || voucherIds.isEmpty()) return List.of();
        return withExternalSelect(scope, () -> queryExternalEntryRows(scope, voucherIds));
    }

    default List<VoucherCoreRow.EntryAuxiliary> findExternalEntryAuxiliaryRows(
        ExternalAccountingBusinessReadScope scope, List<Long> entryIds) {
        if (entryIds == null || entryIds.isEmpty()) return List.of();
        return withExternalSelect(scope, () -> queryExternalEntryAuxiliaryRows(scope, entryIds));
    }

    default List<VoucherCoreRow.EntrySourceLine> findExternalEntrySourceLineRows(
        ExternalAccountingBusinessReadScope scope, List<Long> entryIds) {
        if (entryIds == null || entryIds.isEmpty()) return List.of();
        return withExternalSelect(scope, () -> queryExternalEntrySourceLineRows(scope, entryIds));
    }

    default Optional<VoucherCoreRow.Voucher> findExternalDocumentVoucherRow(ExternalDocumentVoucherReadScope scope) {
        return withExternalDocumentSelect(scope,
            () -> queryExternalDocumentVoucherRow(scope, scope.getVoucherId()),
            BusinessTableAccess.select("voucher"), BusinessTableAccess.select("business_number_reservation"));
    }

    default List<VoucherCoreRow.Entry> findExternalDocumentEntryRows(ExternalDocumentVoucherReadScope scope) {
        return withExternalDocumentSelect(scope,
            () -> queryExternalDocumentEntryRows(scope, scope.getVoucherId()),
            BusinessTableAccess.select("voucher_entry"));
    }

    default List<VoucherCoreRow.EntryAuxiliary> findExternalDocumentEntryAuxiliaryRows(
        ExternalDocumentVoucherReadScope scope) {
        return withExternalDocumentSelect(scope,
            () -> queryExternalDocumentEntryAuxiliaryRows(scope, scope.getVoucherId()),
            BusinessTableAccess.select("voucher_entry_auxiliary"), BusinessTableAccess.select("voucher_entry"));
    }

    default List<VoucherCoreRow.EntrySourceLine> findExternalDocumentEntrySourceLineRows(
        ExternalDocumentVoucherReadScope scope) {
        return withExternalDocumentSelect(scope,
            () -> queryExternalDocumentEntrySourceLineRows(scope, scope.getVoucherId()),
            BusinessTableAccess.select("voucher_entry_source_line"), BusinessTableAccess.select("voucher_entry"));
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="voucherAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher')"/>
        <bind name="entryAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher_entry')"/>
        SELECT CASE
            WHEN MAX(CASE WHEN e.debit_amount IS NULL OR e.credit_amount IS NULL THEN 1 ELSE 0 END) = 1 THEN NULL
            ELSE COALESCE(SUM(e.debit_amount - e.credit_amount), 0)
        END
        FROM `${scope.getTable(voucherAccess)}` v
        INNER JOIN `${scope.getTable(entryAccess)}` e ON e.voucher_id=v.voucher_id
        WHERE v.year=#{year} AND v.status='已记账' AND e.subject_code=#{subjectCode}
        </script>
        """)
    BigDecimal queryPostedBalanceForFundBusiness(@Param("scope") FundBusinessScope scope,
        @Param("year") int year, @Param("subjectCode") String subjectCode);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="voucherAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher')"/>
        SELECT voucher_id AS voucherId, year, month, internal_no AS internalNo, formal_no AS formalNo,
            voucher_date AS voucherDate, summary, status
        FROM `${scope.getTable(voucherAccess)}`
        WHERE voucher_id=#{voucherId}
        </script>
        """)
    Optional<VoucherCoreRow.BusinessReference> queryAssetBusinessVoucherReference(
        @Param("scope") AssetBusinessScope scope, @Param("voucherId") long voucherId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="voucherAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher')"/>
        SELECT voucher_id AS voucherId, year, month, internal_no AS internalNo, formal_no AS formalNo,
            voucher_date AS voucherDate, summary, status
        FROM `${scope.getTable(voucherAccess)}`
        WHERE voucher_id=#{voucherId}
        </script>
        """)
    Optional<VoucherCoreRow.BusinessReference> queryFundBusinessVoucherStatus(
        @Param("scope") FundBusinessScope scope, @Param("voucherId") long voucherId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="voucherAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher')"/>
        <bind name="entryAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher_entry')"/>
        SELECT v.voucher_id AS voucherId, v.year, v.month, v.internal_no AS internalNo,
            v.formal_no AS formalNo, v.voucher_date AS voucherDate, v.summary, v.status,
            v.entries_is_null AS entriesIsNull, COUNT(e.entry_id) AS entryCount,
            CASE WHEN COUNT(e.entry_id)=COUNT(e.debit_amount) THEN COALESCE(SUM(e.debit_amount),0) END AS totalDebit,
            CASE WHEN COUNT(e.entry_id)=COUNT(e.credit_amount) THEN COALESCE(SUM(e.credit_amount),0) END AS totalCredit
        FROM `${scope.getTable(voucherAccess)}` v
        LEFT JOIN `${scope.getTable(entryAccess)}` e ON e.voucher_id=v.voucher_id
        <choose>
            <when test="voucherId != null">WHERE v.voucher_id=#{voucherId}</when>
            <otherwise>WHERE v.year=#{year} AND v.month=#{month}</otherwise>
        </choose>
        GROUP BY v.voucher_id, v.year, v.month, v.internal_no, v.formal_no, v.voucher_date,
            v.summary, v.status, v.entries_is_null
        ORDER BY v.voucher_id
        </script>
        """)
    List<VoucherCoreRow.BusinessReference> queryFundBusinessVoucherAmounts(
        @Param("scope") FundBusinessScope scope, @Param("voucherId") Long voucherId,
        @Param("year") Integer year, @Param("month") Integer month);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="voucherAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher')"/>
        <bind name="entryAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher_entry')"/>
        SELECT e.cash_flow_item_key AS cashFlowItemKey, e.debit_amount AS debitAmount,
            e.credit_amount AS creditAmount
        FROM `${scope.getTable(voucherAccess)}` v
        INNER JOIN `${scope.getTable(entryAccess)}` e ON e.voucher_id=v.voucher_id
        WHERE v.year=#{year} AND v.month=#{month} AND v.status='已记账'
            AND e.cash_flow_item_key IS NOT NULL
        ORDER BY v.voucher_id, e.entry_ordinal
        </script>
        """)
    List<VoucherCoreRow.CashFlowEntry> queryPostedCashFlowEntries(@Param("scope") ReportReadScope scope,
        @Param("year") int year, @Param("month") int month);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="voucherAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher')"/>
        <bind name="entryAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher_entry')"/>
        SELECT e.cash_flow_item_key AS cashFlowItemKey, e.debit_amount AS debitAmount,
            e.credit_amount AS creditAmount
        FROM `${scope.getTable(voucherAccess)}` v
        INNER JOIN `${scope.getTable(entryAccess)}` e ON e.voucher_id=v.voucher_id
        WHERE v.year=#{year} AND v.month=#{month} AND v.status='已记账'
            AND e.cash_flow_item_key IS NOT NULL
        ORDER BY v.voucher_id, e.entry_ordinal
        </script>
        """)
    List<VoucherCoreRow.CashFlowEntry> queryPostedCashFlowEntriesForWrite(@Param("scope") ReportWriteScope scope,
        @Param("year") int year, @Param("month") int month);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="checked" value="scope.requireVoucherQuery(voucherId,lockPending)"/>
        <bind name="access" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher')"/>
        <bind name="numberAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('business_number_reservation')"/>
        SELECT voucher_id AS voucherId, year, month, period_id AS periodId, version_code AS versionCode,
            voucher_type AS voucherType, internal_no AS internalNo, formal_no AS formalNo, voucher_date AS voucherDate,
            summary, source, source_no AS sourceNo, source_version AS sourceVersion, attached_document_count AS attachmentCount, status,
            created_by AS createdBy, creator_user_id AS creatorUserId, reviewed_by AS reviewedBy, posted_by AS postedBy,
            created_at AS createdAt, reviewed_at AS reviewedAt, posted_at AS postedAt,
            submission_version AS submissionVersion, entries_is_null AS entriesIsNull, ever_posted AS everPosted,
            voucher_type_id AS voucherTypeId, sequence_no AS sequenceNo,
            (SELECT n.business_no FROM `${checked.getTable(numberAccess)}` n
             WHERE n.resource_code='VOUCHER' AND n.object_id=v.voucher_id) AS businessNo
        FROM `${checked.getTable(access)}` v WHERE v.voucher_id=#{voucherId}
        <if test="lockPending">AND status='待复核' FOR UPDATE</if>
        </script>
        """)
    List<VoucherCoreRow.Voucher> queryCrossVoucherReviewWriteRow(
        @Param("scope") com.fms.tenant.TenantTableRouteService.CrossTenantVoucherWriteScope scope,
        @Param("voucherId") long voucherId, @Param("lockPending") boolean lockPending);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Update("""
        <script>
        <bind name="access" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@update('voucher')"/>
        UPDATE `${scope.getTable(access)}`
        <choose>
          <when test="scope.returnAction">SET draft_revision=draft_revision+1, status='草稿', reviewed_by='', reviewed_at=NULL</when>
          <otherwise>SET status='已审核', reviewed_by=#{scope.actorUsername}, reviewed_at=#{reviewedAt}</otherwise>
        </choose>
        WHERE voucher_id=#{scope.voucherId} AND BINARY status=BINARY '待复核'
          AND submission_version=#{scope.submissionVersion}
        """ + UNPOSTED_VOUCHER_WRITE + """
          <if test="scope.returnAction">AND draft_revision BETWEEN 1 AND 9223372036854775806</if>
        </script>
        """)
    int updateCrossVoucherReviewRow(
        @Param("scope") com.fms.tenant.TenantTableRouteService.CrossTenantVoucherWriteScope scope,
        @Param("reviewedAt") String reviewedAt);
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="voucherAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher')"/>
        SELECT voucher_id AS voucherId, year, month, period_id AS periodId, version_code AS versionCode,
            voucher_type AS voucherType, internal_no AS internalNo, formal_no AS formalNo, voucher_date AS voucherDate,
            summary, source, source_no AS sourceNo, source_version AS sourceVersion, attached_document_count AS attachmentCount, status,
            created_by AS createdBy, reviewed_by AS reviewedBy, posted_by AS postedBy,
            created_at AS createdAt, reviewed_at AS reviewedAt, posted_at AS postedAt,
            submission_version AS submissionVersion, entries_is_null AS entriesIsNull, ever_posted AS everPosted, voucher_type_id AS voucherTypeId, sequence_no AS sequenceNo
        FROM `${scope.getTable(voucherAccess)}`
        WHERE year=#{year} <if test="month != null">AND month=#{month}</if>
        ORDER BY voucher_id
        </script>
        """)
    List<VoucherCoreRow.Voucher> queryReportVoucherRowsForRead(@Param("scope") ReportReadScope scope,
        @Param("year") int year, @Param("month") Integer month);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="voucherAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher')"/>
        SELECT voucher_id AS voucherId, year, month, period_id AS periodId, version_code AS versionCode,
            voucher_type AS voucherType, internal_no AS internalNo, formal_no AS formalNo, voucher_date AS voucherDate,
            summary, source, source_no AS sourceNo, source_version AS sourceVersion, attached_document_count AS attachmentCount, status,
            created_by AS createdBy, reviewed_by AS reviewedBy, posted_by AS postedBy,
            created_at AS createdAt, reviewed_at AS reviewedAt, posted_at AS postedAt,
            submission_version AS submissionVersion, entries_is_null AS entriesIsNull, ever_posted AS everPosted, voucher_type_id AS voucherTypeId, sequence_no AS sequenceNo
        FROM `${scope.getTable(voucherAccess)}`
        WHERE year=#{year} <if test="month != null">AND month=#{month}</if>
        ORDER BY voucher_id
        </script>
        """)
    List<VoucherCoreRow.Voucher> queryReportVoucherRowsForWrite(@Param("scope") ReportWriteScope scope,
        @Param("year") int year, @Param("month") Integer month);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="entryAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher_entry')"/>
        SELECT entry_id AS entryId, voucher_id AS voucherId, entry_ordinal AS entryOrdinal, line_no AS lineNo,
            subject_code AS subjectCode, subject_name AS subjectName, summary, debit_amount AS debitAmount,
            credit_amount AS creditAmount, cash_flow_item_key AS cashFlowItemKey, source_line_no AS sourceLineNo,
            source_aggregation_key AS sourceAggregationKey, source_rule_entry_sequence AS sourceRuleEntrySequence,
            auxiliaries_is_null AS auxiliariesIsNull, source_line_nos_is_null AS sourceLineNosIsNull
        FROM `${scope.getTable(entryAccess)}`
        WHERE voucher_id IN <foreach collection="voucherIds" item="voucherId" open="(" separator="," close=")">#{voucherId}</foreach>
        ORDER BY voucher_id, entry_ordinal
        </script>
        """)
    List<VoucherCoreRow.Entry> queryReportEntryRowsForRead(@Param("scope") ReportReadScope scope,
        @Param("voucherIds") List<Long> voucherIds);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="entryAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher_entry')"/>
        SELECT entry_id AS entryId, voucher_id AS voucherId, entry_ordinal AS entryOrdinal, line_no AS lineNo,
            subject_code AS subjectCode, subject_name AS subjectName, summary, debit_amount AS debitAmount,
            credit_amount AS creditAmount, cash_flow_item_key AS cashFlowItemKey, source_line_no AS sourceLineNo,
            source_aggregation_key AS sourceAggregationKey, source_rule_entry_sequence AS sourceRuleEntrySequence,
            auxiliaries_is_null AS auxiliariesIsNull, source_line_nos_is_null AS sourceLineNosIsNull
        FROM `${scope.getTable(entryAccess)}`
        WHERE voucher_id IN <foreach collection="voucherIds" item="voucherId" open="(" separator="," close=")">#{voucherId}</foreach>
        ORDER BY voucher_id, entry_ordinal
        </script>
        """)
    List<VoucherCoreRow.Entry> queryReportEntryRowsForWrite(@Param("scope") ReportWriteScope scope,
        @Param("voucherIds") List<Long> voucherIds);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="voucherAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher')"/>
        <bind name="numberAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('business_number_reservation')"/>
        SELECT voucher_id AS voucherId, year, month, period_id AS periodId, version_code AS versionCode,
            voucher_type AS voucherType, internal_no AS internalNo, formal_no AS formalNo,
            voucher_date AS voucherDate, summary, source, source_no AS sourceNo,
            source_version AS sourceVersion, attached_document_count AS attachmentCount, status, created_by AS createdBy,
            creator_user_id AS creatorUserId, reviewed_by AS reviewedBy, draft_revision AS draftRevision,
            posted_by AS postedBy, created_at AS createdAt, reviewed_at AS reviewedAt, posted_at AS postedAt,
            submission_version AS submissionVersion, entries_is_null AS entriesIsNull, ever_posted AS everPosted,
            voucher_type_id AS voucherTypeId, sequence_no AS sequenceNo,
            (SELECT n.business_no FROM `${scope.getTable(numberAccess)}` n
             WHERE n.resource_code='VOUCHER' AND n.object_id=v.voucher_id) AS businessNo
        FROM `${scope.getTable(voucherAccess)}` v WHERE v.voucher_id=#{voucherId} FOR SHARE
        </script>
        """)
    List<VoucherCoreRow.Voucher> queryPrintVoucherRows(@Param("scope") PrintUseScope scope,
        @Param("voucherId") long voucherId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="entryAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher_entry')"/>
        SELECT entry_id AS entryId, voucher_id AS voucherId, entry_ordinal AS entryOrdinal, line_no AS lineNo,
            subject_code AS subjectCode, subject_name AS subjectName, summary, debit_amount AS debitAmount,
            credit_amount AS creditAmount, cash_flow_item_key AS cashFlowItemKey, source_line_no AS sourceLineNo,
            source_aggregation_key AS sourceAggregationKey, source_rule_entry_sequence AS sourceRuleEntrySequence,
            auxiliaries_is_null AS auxiliariesIsNull, source_line_nos_is_null AS sourceLineNosIsNull
        FROM `${scope.getTable(entryAccess)}` WHERE voucher_id=#{voucherId}
        ORDER BY entry_ordinal
        </script>
        """)
    List<VoucherCoreRow.Entry> queryPrintEntryRows(@Param("scope") PrintUseScope scope,
        @Param("voucherId") long voucherId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="auxiliaryAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher_entry_auxiliary')"/>
        SELECT entry_id AS entryId, auxiliary_ordinal AS auxiliaryOrdinal,
            dim_code AS dimCode, dim_name AS dimName, value_code AS valueCode, value_name AS valueName
        FROM `${scope.getTable(auxiliaryAccess)}` WHERE entry_id IN
        <foreach collection="entryIds" item="entryId" open="(" separator="," close=")">#{entryId}</foreach>
        ORDER BY entry_id, auxiliary_ordinal
        </script>
        """)
    List<VoucherCoreRow.EntryAuxiliary> queryPrintEntryAuxiliaryRows(@Param("scope") PrintUseScope scope,
        @Param("entryIds") List<Long> entryIds);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="sourceLineAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher_entry_source_line')"/>
        SELECT entry_id AS entryId, source_ordinal AS sourceOrdinal, source_line_no AS sourceLineNo
        FROM `${scope.getTable(sourceLineAccess)}` WHERE entry_id IN
        <foreach collection="entryIds" item="entryId" open="(" separator="," close=")">#{entryId}</foreach>
        ORDER BY entry_id, source_ordinal
        </script>
        """)
    List<VoucherCoreRow.EntrySourceLine> queryPrintEntrySourceLineRows(@Param("scope") PrintUseScope scope,
        @Param("entryIds") List<Long> entryIds);

    default List<VoucherCoreRow.Voucher> findVoucherRows(VoucherBusinessScope scope, Integer year, Integer month) {
        return withSelect(scope, () -> queryVoucherRows(scope, null, year, month), "voucher", "business_number_reservation");
    }

    default List<VoucherCoreRow.Voucher> findSelectedVoucherRows(
        VoucherBusinessScope scope, int year, Integer month, List<Long> ids) {
        if (ids == null || ids.isEmpty()) throw new IllegalArgumentException("选中凭证范围不能为空");
        return withSelect(scope, () -> querySelectedVoucherRows(scope, year, month, ids), "voucher", "business_number_reservation");
    }

    default List<byte[]> findFormalNumberPeriodIds(VoucherBusinessScope scope, int year, int month) {
        return withSelect(scope, () -> queryFormalNumberPeriodIds(scope, year, month), "accounting_period");
    }

    default java.time.LocalDate findLatestClosedPeriodEnd(VoucherBusinessScope scope) {
        return withSelect(scope, () -> queryLatestClosedPeriodEnd(scope), "accounting_period");
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="periodAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_period')"/>
        SELECT MAX(end_date) FROM `${scope.getTable(periodAccess)}` WHERE BINARY status=BINARY '已结账'
        </script>
        """)
    java.time.LocalDate queryLatestClosedPeriodEnd(@Param("scope") VoucherBusinessScope scope);

    default List<VoucherCoreRow.Voucher> findFormalNumberRows(VoucherBusinessScope scope, int year, int month, byte[] periodId) {
        return withSelect(scope, () -> queryFormalNumberRows(scope, year, month, periodId), "voucher", "business_number_reservation");
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="periodAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_period')"/>
        SELECT id FROM `${scope.getTable(periodAccess)}` WHERE year=#{year} AND month=#{month} LIMIT 2
        </script>
        """)
    List<byte[]> queryFormalNumberPeriodIds(@Param("scope") VoucherBusinessScope scope, @Param("year") int year,
        @Param("month") int month);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="voucherAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher')"/>
        <bind name="numberAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('business_number_reservation')"/>
        SELECT v.voucher_id AS voucherId, v.year, v.month, v.period_id AS periodId, v.creator_user_id AS creatorUserId,
               v.status, v.voucher_type_id AS voucherTypeId, v.ever_posted AS everPosted, v.formal_no AS formalNo,
               v.sequence_no AS sequenceNo, v.posted_at AS postedAt, v.posted_by AS postedBy, n.business_no AS businessNo
        FROM `${scope.getTable(voucherAccess)}` v
        LEFT JOIN `${scope.getTable(numberAccess)}` n ON n.resource_code='VOUCHER' AND n.object_id=v.voucher_id
        WHERE v.period_id=#{periodId,jdbcType=VARBINARY} OR (v.year=#{year} AND v.month=#{month})
        ORDER BY v.voucher_id
        </script>
        """)
    List<VoucherCoreRow.Voucher> queryFormalNumberRows(@Param("scope") VoucherBusinessScope scope, @Param("year") int year,
        @Param("month") int month, @Param("periodId") byte[] periodId);

    default Optional<VoucherCoreRow.Voucher> findVoucherRow(VoucherBusinessScope scope, long voucherId) {
        return withSelect(scope, () -> queryVoucherRows(scope, voucherId, null, null).stream().findFirst(),
            "voucher", "business_number_reservation");
    }

    default Optional<VoucherCoreRow.Voucher> findVoucherRow(ExternalVoucherWriteScope scope, long voucherId) {
        return withExternalSelect(scope, () -> queryVoucherRows(scope, voucherId, null, null),
            "voucher", "business_number_reservation")
            .stream().findFirst();
    }

    default boolean lockVoucherRow(VoucherBusinessScope scope, long voucherId) {
        return requireLockedVoucher(voucherId, withSelect(scope, () -> lockVoucherId(scope, voucherId), "voucher"));
    }

    default boolean lockVoucherRow(ExternalVoucherWriteScope scope, long voucherId) {
        return requireLockedVoucher(voucherId, withExternalSelect(scope, () -> lockVoucherId(scope, voucherId), "voucher"));
    }

    record CorrectionReservation(VoucherCoreRow.Correction correction, List<VoucherCoreRow.CorrectionRange> ranges,
        boolean replayed) { }

    /** 在原凭证写事务内使用，调用方先核对权威来源、完整分区元组和原事实。 */
    default CorrectionReservation reserveCorrection(VoucherBusinessScope scope, VoucherCoreRow.Correction command,
        List<VoucherCoreRow.CorrectionRange> requestedRanges) {
        if (scope == null || command == null || !positiveId(command.originalVoucherId)
            || !positiveId(command.originalVoucherVersion) || !correctionCommandKey(command.commandKey)
            || !hasText(command.commandContent) || !hasText(command.sourceProof) || !hasText(command.correctionMethod)
            || !hasText(command.reason) || command.accountingDate == null || requestedRanges == null || requestedRanges.isEmpty()) {
            throw invalidCorrectionFacts();
        }
        if (requestedRanges.stream().anyMatch(range -> range == null || !positiveId(range.originalEntryId)
            || !hasText(range.partitionContent))) throw invalidCorrectionFacts();
        var ordered = requestedRanges.stream().sorted(Comparator
            .comparing((VoucherCoreRow.CorrectionRange range) -> range.originalEntryId)
            .thenComparing(range -> range.partitionContent)).toList();
        for (int index = 1; index < ordered.size(); index++) {
            var previous = ordered.get(index - 1);
            var current = ordered.get(index);
            if (previous.originalEntryId.equals(current.originalEntryId) && previous.partitionContent.equals(current.partitionContent)) {
                throw invalidCorrectionFacts();
            }
        }

        long actor = scope.requireCorrectionOriginal(command.originalVoucherId);
        if (actor <= 0 || !lockVoucherRow(scope, command.originalVoucherId)) throw invalidCorrectionFacts();
        var original = findVoucherRow(scope, command.originalVoucherId).orElseThrow(VoucherCoreMapper::invalidCorrectionFacts);
        if (!"已记账".equals(original.status) || !Integer.valueOf(1).equals(original.everPosted)
            || !hasText(original.formalNo) || !hasText(original.postedAt)) throw invalidCorrectionFacts();
        var matches = withSelect(scope, () -> selectCorrection(scope, command.originalVoucherId, command.commandKey), "voucher_correction");
        if (matches.size() > 1) throw invalidCorrectionFacts();
        boolean replayed = !matches.isEmpty();
        if (!replayed) {
            int inserted = withWrite(scope, () -> insertCorrection(scope, command, actor), BusinessTableAccess.insert("voucher_correction"));
            if (inserted != 1) throw invalidCorrectionFacts();
            matches = withSelect(scope, () -> selectCorrection(scope, command.originalVoucherId, command.commandKey), "voucher_correction");
            if (matches.size() != 1) throw invalidCorrectionFacts();
        }
        var correction = matches.getFirst();
        if (!positiveId(correction.correctionId) || !positiveId(correction.verifiedBy) || correction.verifiedAt == null
            || !replayed && correction.verifiedBy != actor) throw invalidCorrectionFacts();
        if (!command.originalVoucherVersion.equals(correction.originalVoucherVersion)
            || !command.commandContent.equals(correction.commandContent) || !command.sourceProof.equals(correction.sourceProof)
            || !command.correctionMethod.equals(correction.correctionMethod) || !command.reason.equals(correction.reason)
            || !command.accountingDate.equals(correction.accountingDate)) {
            throw new BusinessException(2423, "相同更正命令的内容已变化", HttpStatus.CONFLICT);
        }
        if (replayed) {
            long existingCount = withSelect(scope, () -> countCorrectionRanges(scope, correction.correctionId), "voucher_correction_range");
            if (existingCount != ordered.size()) throw invalidCorrectionFacts();
        }
        var results = new ArrayList<VoucherCoreRow.CorrectionRange>(ordered.size());
        for (var range : ordered) {
            results.add(reserveCorrectionRange(scope, correction, range, replayed));
        }
        return new CorrectionReservation(correction, List.copyOf(results), replayed);
    }

    private VoucherCoreRow.CorrectionRange reserveCorrectionRange(VoucherBusinessScope scope, VoucherCoreRow.Correction correction,
        VoucherCoreRow.CorrectionRange range, boolean replayed) {
        if (!positiveId(range.originalEntryVersion) || !hasText(range.originalProof)) throw invalidCorrectionFacts();
        exactCorrectionAmount(range.originalDebit);
        exactCorrectionAmount(range.originalCredit);
        exactCorrectionAmount(range.originalAmount);
        exactCorrectionAmount(range.functionalAmount);
        BigDecimal requested = nonnegativeCorrectionAmount(range.reservedAmount);
        BigDecimal capacity = nonnegativeCorrectionAmount(range.originalCapacity);
        if (requested.signum() == 0 || requested.compareTo(capacity) > 0) throw correctionOverCapacity();
        String digest = correctionPartitionDigest(range.partitionContent);

        lockCorrectionRangeOriginal(scope, correction.correctionId, range, correction.originalVoucherId, correction.originalVoucherVersion);
        var previous = withSelect(scope, () -> selectCorrectionRanges(scope, range.originalEntryId, digest),
            "voucher_correction_range");

        BigDecimal occupied = BigDecimal.ZERO;
        VoucherCoreRow.CorrectionRange sameIntent = null;
        for (var existing : previous) {
            if (!sameCorrectionOriginal(range, existing)) throw invalidCorrectionFacts();
            BigDecimal reserved = nonnegativeCorrectionAmount(existing.reservedAmount);
            BigDecimal completed = nonnegativeCorrectionAmount(existing.completedAmount);
            BigDecimal released = nonnegativeCorrectionAmount(existing.releasedAmount);
            BigDecimal originalRequest = reserved.add(completed).add(released);
            if (originalRequest.signum() == 0 || originalRequest.compareTo(capacity) > 0
                || (released.signum() > 0) != hasText(existing.releaseProof)
                || completed.signum() > 0 && (!positiveId(existing.reversalVoucherId) || !positiveId(existing.reversalEntryId))) {
                throw invalidCorrectionFacts();
            }
            occupied = occupied.add(reserved).add(completed);
            if (correction.correctionId.equals(existing.correctionId)) {
                if (sameIntent != null) throw invalidCorrectionFacts();
                if (originalRequest.compareTo(requested) != 0 || !Objects.equals(range.subjectProof, existing.subjectProof)) {
                    throw new BusinessException(2423, "相同更正命令的原分录范围或预占金额已变化", HttpStatus.CONFLICT);
                }
                sameIntent = existing;
            }
        }
        if (occupied.compareTo(capacity) > 0) throw invalidCorrectionFacts();
        if (replayed) {
            if (sameIntent == null) throw invalidCorrectionFacts();
            return sameIntent;
        }
        if (sameIntent != null) throw invalidCorrectionFacts();
        if (occupied.add(requested).compareTo(capacity) > 0) throw correctionOverCapacity();

        int inserted = withWrite(scope, () -> insertCorrectionRange(scope, correction.correctionId, digest, range),
            BusinessTableAccess.insert("voucher_correction_range"));
        if (inserted != 1) throw invalidCorrectionFacts();
        var written = withSelect(scope, () -> selectCorrectionRanges(scope, range.originalEntryId, digest), "voucher_correction_range")
            .stream().filter(row -> correction.correctionId.equals(row.correctionId)).toList();
        if (written.size() != 1) throw invalidCorrectionFacts();
        var result = written.getFirst();
        if (!sameCorrectionOriginal(range, result) || requested.compareTo(nonnegativeCorrectionAmount(result.reservedAmount)) != 0
            || nonnegativeCorrectionAmount(result.completedAmount).signum() != 0
            || nonnegativeCorrectionAmount(result.releasedAmount).signum() != 0
            || result.reversalVoucherId != null || result.reversalEntryId != null
            || !Objects.equals(range.subjectProof, result.subjectProof)) throw invalidCorrectionFacts();
        return result;
    }

    /** 由生成方把每个已核范围绑定到同一事务已保存的实际反向草稿分录。 */
    default void bindCorrectionDraft(VoucherBusinessScope scope, CorrectionReservation reservation, long voucherId,
        Map<Long, Long> entryByRange) {
        if (scope == null || reservation == null || reservation.correction() == null || voucherId <= 0
            || !positiveId(reservation.correction().originalVoucherId) || !positiveId(reservation.correction().correctionId)
            || voucherId == reservation.correction().originalVoucherId || entryByRange == null || entryByRange.isEmpty()) {
            throw invalidCorrectionFacts();
        }
        var correction = reservation.correction();
        scope.requireCorrectionOriginal(correction.originalVoucherId);
        if (!correctionRangeIds(reservation.ranges()).equals(entryByRange.keySet())) throw invalidCorrectionFacts();
        var draft = findVoucherRow(scope, voucherId).orElseThrow(VoucherCoreMapper::invalidCorrectionFacts);
        if (!reservation.replayed() && (!"草稿".equals(draft.status) || !unpostedCorrectionDraft(draft))) throw invalidCorrectionFacts();
        var entryIds = findEntryRows(scope, voucherId).stream().map(entry -> entry.entryId).collect(java.util.stream.Collectors.toSet());
        for (var range : reservation.ranges()) {
            Long entryId = entryByRange.get(range.rangeId);
            if (!positiveId(entryId) || !entryIds.contains(entryId) || !correction.correctionId.equals(range.correctionId)) {
                throw invalidCorrectionFacts();
            }
            lockCorrectionRangeOriginal(scope, correction.correctionId, range, correction.originalVoucherId, correction.originalVoucherVersion);
            if (reservation.replayed()) {
                if (!Long.valueOf(voucherId).equals(range.reversalVoucherId) || !entryId.equals(range.reversalEntryId)) {
                    throw invalidCorrectionFacts();
                }
                continue;
            }
            int changed = withWrite(scope, () -> updateCorrectionDraftBinding(scope, range, voucherId, entryId),
                BusinessTableAccess.update("voucher_correction_range"), BusinessTableAccess.select("voucher_entry"),
                BusinessTableAccess.select("voucher"));
            if (changed != 1) throw invalidCorrectionFacts();
        }
    }

    /** 仅在07已核可用性及实际反向金额且记账已写入的同一事务内调用。 */
    default void completeCorrectionDraft(VoucherBusinessScope scope, long voucherId, Map<Long, BigDecimal> postedAmountsByRange) {
        scope.requireVoucherStateTarget(voucherId, VoucherBusinessAction.VOUCHER_POST);
        var voucher = findVoucherRow(scope, voucherId).orElseThrow(VoucherCoreMapper::invalidCorrectionFacts);
        if (!"已记账".equals(voucher.status) || !Integer.valueOf(1).equals(voucher.everPosted)
            || !hasText(voucher.formalNo) || !hasText(voucher.postedAt)) throw invalidCorrectionFacts();
        var ranges = requireBoundCorrectionRanges(scope, voucherId, postedAmountsByRange);
        for (var range : ranges) {
            BigDecimal posted = nonnegativeCorrectionAmount(postedAmountsByRange.get(range.rangeId));
            BigDecimal reserved = nonnegativeCorrectionAmount(range.reservedAmount);
            BigDecimal completed = nonnegativeCorrectionAmount(range.completedAmount);
            if (posted.signum() == 0 || nonnegativeCorrectionAmount(range.releasedAmount).signum() != 0
                || range.releaseProof != null || posted.compareTo(nonnegativeCorrectionAmount(range.originalCapacity)) > 0) {
                throw invalidCorrectionFacts();
            }
            if (reserved.signum() == 0 && posted.compareTo(completed) == 0) continue;
            if (completed.signum() != 0 || reserved.compareTo(posted) != 0) throw invalidCorrectionFacts();
            int changed = withWrite(scope, () -> updateCompletedCorrectionRange(scope, range),
                BusinessTableAccess.update("voucher_correction_range"));
            if (changed != 1) throw invalidCorrectionFacts();
        }
    }

    /** 仅在07核实从未记账且当前更正链及引用允许退出并已作废的同一事务内调用。 */
    default void releaseCorrectionDraft(VoucherBusinessScope scope, long voucherId, Map<Long, String> releaseProofByRange) {
        scope.requireVoucherStateTarget(voucherId, VoucherBusinessAction.VOUCHER_VOID);
        var voucher = findVoucherRow(scope, voucherId).orElseThrow(VoucherCoreMapper::invalidCorrectionFacts);
        if (!"已作废".equals(voucher.status) || !unpostedCorrectionDraft(voucher)) throw invalidCorrectionFacts();
        var ranges = requireBoundCorrectionRanges(scope, voucherId, releaseProofByRange);
        for (var range : ranges) {
            String proof = releaseProofByRange.get(range.rangeId);
            BigDecimal reserved = nonnegativeCorrectionAmount(range.reservedAmount);
            BigDecimal released = nonnegativeCorrectionAmount(range.releasedAmount);
            if (!hasText(proof) || nonnegativeCorrectionAmount(range.completedAmount).signum() != 0
                || reserved.add(released).compareTo(nonnegativeCorrectionAmount(range.originalCapacity)) > 0) throw invalidCorrectionFacts();
            if (reserved.signum() == 0 && released.signum() > 0 && proof.equals(range.releaseProof)) continue;
            if (reserved.signum() == 0 || released.signum() != 0 || range.releaseProof != null) throw invalidCorrectionFacts();
            int changed = withWrite(scope, () -> updateReleasedCorrectionRange(scope, range, proof),
                BusinessTableAccess.update("voucher_correction_range"));
            if (changed != 1) throw invalidCorrectionFacts();
        }
    }

    private List<VoucherCoreRow.CorrectionRange> requireBoundCorrectionRanges(VoucherBusinessScope scope, long voucherId,
        Map<Long, ?> evidenceByRange) {
        if (evidenceByRange == null || evidenceByRange.isEmpty()) throw invalidCorrectionFacts();
        var ranges = withSelect(scope, () -> selectBoundCorrectionRanges(scope, voucherId), "voucher_correction_range", "voucher_correction");
        if (!correctionRangeIds(ranges).equals(evidenceByRange.keySet())) throw invalidCorrectionFacts();
        var entryIds = findEntryRows(scope, voucherId).stream().map(entry -> entry.entryId).collect(java.util.stream.Collectors.toSet());
        for (var range : ranges) {
            if (!Long.valueOf(voucherId).equals(range.reversalVoucherId) || !positiveId(range.reversalEntryId)
                || !entryIds.contains(range.reversalEntryId)) throw invalidCorrectionFacts();
            lockCorrectionRangeOriginal(scope, range.correctionId, range, range.originalVoucherId, range.originalVoucherVersion);
        }
        return ranges;
    }

    default long countCorrectionReferencesForPermanentDelete(VoucherBusinessScope scope, long voucherId) {
        scope.requirePermanentDeleteTarget(voucherId);
        return withSelect(scope, () -> selectCorrectionReferenceCountForVoucher(scope, voucherId),
            "voucher_correction", "voucher_correction_range", "voucher_entry");
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="correctionAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher_correction')"/>
        <bind name="rangeAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher_correction_range')"/>
        <bind name="entryAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher_entry')"/>
        SELECT (SELECT COUNT(*) FROM `${scope.getTable(correctionAccess)}` WHERE original_voucher_id=#{voucherId})
            + (SELECT COUNT(*) FROM `${scope.getTable(rangeAccess)}` r
                WHERE r.reversal_voucher_id=#{voucherId}
                    OR r.correction_id IN (
                        SELECT correction_id FROM `${scope.getTable(correctionAccess)}` WHERE original_voucher_id=#{voucherId}
                    )
                    OR r.original_entry_id IN (
                        SELECT entry_id FROM `${scope.getTable(entryAccess)}` WHERE voucher_id=#{voucherId}
                    )
                    OR r.reversal_entry_id IN (
                        SELECT entry_id FROM `${scope.getTable(entryAccess)}` WHERE voucher_id=#{voucherId}
                    ))
        </script>
        """)
    long selectCorrectionReferenceCountForVoucher(@Param("scope") VoucherBusinessScope scope,
        @Param("voucherId") long voucherId);

    default void requireRestorableCorrectionDraft(VoucherBusinessScope scope, long voucherId) {
        scope.requireVoucherStateTarget(voucherId, VoucherBusinessAction.VOUCHER_RESTORE);
        var ranges = withSelect(scope, () -> selectBoundCorrectionRanges(scope, voucherId),
            "voucher_correction_range", "voucher_correction");
        long referenceCount = withSelect(scope, () -> selectCorrectionReferenceCountForVoucher(scope, voucherId),
            "voucher_correction", "voucher_correction_range", "voucher_entry");
        if (referenceCount != ranges.size()) {
            throw new BusinessException(2422, "凭证或分录的更正关系不一致，无法恢复", HttpStatus.CONFLICT);
        }
        if (ranges.isEmpty()) return;
        correctionRangeIds(ranges);
        var entryIds = findEntryRows(scope, voucherId).stream().map(row -> row.entryId)
            .collect(java.util.stream.Collectors.toSet());
        for (var range : ranges) {
            if (!positiveId(range.originalVoucherId) || !positiveId(range.reversalEntryId)
                || !entryIds.contains(range.reversalEntryId)
                || !Long.valueOf(voucherId).equals(range.reversalVoucherId)
                || nonnegativeCorrectionAmount(range.reservedAmount).signum() == 0
                || nonnegativeCorrectionAmount(range.releasedAmount).signum() != 0
                || nonnegativeCorrectionAmount(range.completedAmount).signum() != 0 || range.releaseProof != null) {
                throw new BusinessException(2422, "原更正范围已退出或不可核实，无法恢复", HttpStatus.CONFLICT);
            }
            lockCorrectionRangeOriginal(scope, range.correctionId, range, range.originalVoucherId, range.originalVoucherVersion);
        }
    }

    private void lockCorrectionRangeOriginal(VoucherBusinessScope scope, Long correctionId,
        VoucherCoreRow.CorrectionRange range, Long voucherId, Long voucherVersion) {
        if (!positiveId(correctionId) || !positiveId(range.originalEntryId) || !positiveId(range.originalEntryVersion)
            || !positiveId(voucherId) || !positiveId(voucherVersion)) throw invalidCorrectionFacts();
        var locked = withSelect(scope, () -> lockCorrectionOriginalEntry(scope, correctionId, voucherId, voucherVersion,
            range.originalEntryId), "voucher_correction", "voucher_entry", "voucher");
        if (!List.of(range.originalEntryId).equals(locked)) throw invalidCorrectionFacts();
    }

    private static java.util.Set<Long> correctionRangeIds(List<VoucherCoreRow.CorrectionRange> ranges) {
        if (ranges == null || ranges.isEmpty()) throw invalidCorrectionFacts();
        var ids = new java.util.HashSet<Long>();
        for (var range : ranges) {
            if (range == null || !positiveId(range.rangeId) || !ids.add(range.rangeId)) throw invalidCorrectionFacts();
        }
        return ids;
    }

    private static boolean unpostedCorrectionDraft(VoucherCoreRow.Voucher voucher) {
        return Integer.valueOf(0).equals(voucher.everPosted)
            && !hasText(voucher.formalNo) && !hasText(voucher.postedAt) && !hasText(voucher.postedBy);
    }

    private static boolean sameCorrectionOriginal(VoucherCoreRow.CorrectionRange expected, VoucherCoreRow.CorrectionRange actual) {
        return positiveId(actual.rangeId) && positiveId(actual.correctionId)
            && expected.originalEntryId.equals(actual.originalEntryId)
            && expected.originalEntryVersion.equals(actual.originalEntryVersion)
            && expected.partitionContent.equals(actual.partitionContent) && expected.originalProof.equals(actual.originalProof)
            && expected.originalDebit.compareTo(exactCorrectionAmount(actual.originalDebit)) == 0
            && expected.originalCredit.compareTo(exactCorrectionAmount(actual.originalCredit)) == 0
            && expected.originalAmount.compareTo(exactCorrectionAmount(actual.originalAmount)) == 0
            && expected.functionalAmount.compareTo(exactCorrectionAmount(actual.functionalAmount)) == 0
            && expected.originalCapacity.compareTo(nonnegativeCorrectionAmount(actual.originalCapacity)) == 0;
    }

    private static boolean positiveId(Long value) { return value != null && value > 0; }

    private static boolean hasText(String value) { return value != null && !value.isBlank(); }

    private static boolean correctionCommandKey(String value) {
        if (value == null || value.length() != 36) return false;
        try {
            return UUID.fromString(value).toString().equals(value);
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    private static BigDecimal exactCorrectionAmount(BigDecimal amount) {
        if (amount == null || amount.abs().compareTo(new BigDecimal("999999999999.999999")) > 0) throw invalidCorrectionFacts();
        try {
            return amount.setScale(6, RoundingMode.UNNECESSARY);
        } catch (ArithmeticException invalid) {
            throw invalidCorrectionFacts();
        }
    }

    private static BigDecimal nonnegativeCorrectionAmount(BigDecimal amount) {
        BigDecimal exact = exactCorrectionAmount(amount);
        if (exact.signum() < 0) throw invalidCorrectionFacts();
        return exact;
    }

    private static String correctionPartitionDigest(String canonicalPartition) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(canonicalPartition.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("更正范围摘要算法不可用", unavailable);
        }
    }

    private static BusinessException invalidCorrectionFacts() {
        return new BusinessException(2423, "原分录更正范围事实无法核实", HttpStatus.SERVICE_UNAVAILABLE);
    }

    private static BusinessException correctionOverCapacity() {
        return new BusinessException(2423, "本次反向金额超过原分录剩余可冲销范围", HttpStatus.CONFLICT);
    }

    private static boolean requireLockedVoucher(long voucherId, List<Long> ids) {
        if (ids.isEmpty()) return false;
        if (voucherId <= 0 || !List.of(voucherId).equals(ids)) throw new IllegalStateException("凭证写入目标不唯一");
        return true;
    }

    default List<String> findInternalNumbers(VoucherBusinessScope scope, int year, int month) {
        return withSelect(scope, () -> queryInternalNumbers(scope, year, month), "voucher");
    }

    default List<String> findInternalNumbers(ExternalVoucherWriteScope scope, int year, int month) {
        return withExternalSelect(scope, () -> queryInternalNumbers(scope, year, month), "voucher");
    }

    default List<VoucherCoreRow.Entry> findEntryRows(VoucherBusinessScope scope, long voucherId) {
        return withSelect(scope, () -> queryEntryRows(scope, voucherId), "voucher_entry");
    }

    default List<VoucherCoreRow.Entry> findEntryRows(ExternalVoucherWriteScope scope, long voucherId) {
        return withExternalSelect(scope, () -> queryEntryRows(scope, voucherId), "voucher_entry");
    }

    default List<VoucherCoreRow.Entry> findEntryRows(VoucherBusinessScope scope, List<Long> voucherIds) {
        if (voucherIds == null || voucherIds.isEmpty()) return List.of();
        return withSelect(scope, () -> queryEntryRowsByVoucherIds(scope, voucherIds), "voucher_entry");
    }

    default List<VoucherCoreRow.EntryAuxiliary> findEntryAuxiliaryRows(VoucherBusinessScope scope,
        List<Long> entryIds) {
        if (entryIds == null || entryIds.isEmpty()) return List.of();
        return withSelect(scope, () -> queryEntryAuxiliaryRows(scope, entryIds), "voucher_entry_auxiliary");
    }

    default List<VoucherCoreRow.EntryAuxiliary> findEntryAuxiliaryRows(ExternalVoucherWriteScope scope,
        List<Long> entryIds) {
        if (entryIds == null || entryIds.isEmpty()) return List.of();
        return withExternalSelect(scope, () -> queryEntryAuxiliaryRows(scope, entryIds), "voucher_entry_auxiliary");
    }

    default List<VoucherCoreRow.EntrySourceLine> findEntrySourceLineRows(VoucherBusinessScope scope,
        List<Long> entryIds) {
        if (entryIds == null || entryIds.isEmpty()) return List.of();
        return withSelect(scope, () -> queryEntrySourceLineRows(scope, entryIds), "voucher_entry_source_line");
    }

    default List<VoucherCoreRow.EntrySourceLine> findEntrySourceLineRows(ExternalVoucherWriteScope scope,
        List<Long> entryIds) {
        if (entryIds == null || entryIds.isEmpty()) return List.of();
        return withExternalSelect(scope, () -> queryEntrySourceLineRows(scope, entryIds), "voucher_entry_source_line");
    }

    default List<VoucherCoreRow.EntryTemplate> findEntryTemplateRows(VoucherBusinessScope scope,
        Integer year) {
        return withSelect(scope, () -> queryEntryTemplateRows(scope, null, year), "voucher_entry_template");
    }

    default Optional<VoucherCoreRow.EntryTemplate> findEntryTemplateRow(VoucherBusinessScope scope,
        long templateId) {
        return withSelect(scope, () -> queryEntryTemplateRows(scope, templateId, null).stream().findFirst(),
            "voucher_entry_template");
    }

    default boolean lockEntryTemplate(VoucherBusinessScope scope, long templateId) {
        List<Long> ids = withSelect(scope, () -> lockEntryTemplateId(scope, templateId), "voucher_entry_template");
        if (ids.isEmpty()) return false;
        if (templateId <= 0 || !List.of(templateId).equals(ids)) throw new IllegalStateException("凭证模板写入目标不唯一");
        return true;
    }

    default List<VoucherCoreRow.EntryTemplateLine> findEntryTemplateLineRows(VoucherBusinessScope scope,
        long templateId) {
        return withSelect(scope, () -> queryEntryTemplateLineRows(scope, templateId),
            "voucher_entry_template_line");
    }

    default List<VoucherCoreRow.EntryTemplateAuxiliary> findEntryTemplateAuxiliaryRows(
        VoucherBusinessScope scope, long templateId) {
        return withSelect(scope, () -> queryEntryTemplateAuxiliaryRows(scope, templateId),
            "voucher_entry_template_aux");
    }

    default List<VoucherCoreRow.Summary> findSummaryRows(VoucherBusinessScope scope,
        String keyword, boolean includeDisabled) {
        String normalizedKeyword = keyword == null ? "" : keyword.trim();
        return withSelect(scope, () -> querySummaryRows(scope, null, null, normalizedKeyword, includeDisabled),
            "voucher_summary");
    }

    default Optional<VoucherCoreRow.Summary> findSummaryRow(VoucherBusinessScope scope, long summaryId) {
        return withSelect(scope, () -> querySummaryRows(scope, summaryId, null, "", true).stream().findFirst(),
            "voucher_summary");
    }

    default Optional<VoucherCoreRow.Summary> findSummaryRowByText(VoucherBusinessScope scope, String summaryText) {
        if (summaryText == null) return Optional.empty();
        return withSelect(scope, () -> querySummaryRows(scope, null, summaryText, "", true).stream().findFirst(),
            "voucher_summary");
    }

    default boolean hasOtherSummaryWithText(VoucherBusinessScope scope, long summaryId, String summaryText) {
        return withSelect(scope, () -> querySummaryRows(scope, null, summaryText, "", true).stream()
            .anyMatch(row -> !Long.valueOf(summaryId).equals(row.summaryId)), "voucher_summary");
    }

    default Optional<VoucherCoreRow.Summary> findSummaryRowByText(ExternalVoucherWriteScope scope,
        String summaryText) {
        if (summaryText == null) return Optional.empty();
        return withExternalSelect(scope, () -> querySummaryRows(scope, null, summaryText, "", true),
            "voucher_summary").stream().findFirst();
    }

    default boolean hasInitializationVoucherTypeHistory(VoucherBusinessScope scope) {
        scope.requireInitializationVoucherTemplates();
        return withSelect(scope, () -> selectInitializationVoucherTypeHistory(scope),
            "voucher", "voucher_template", "voucher_template_change_log", "business_number_reservation",
            "accounting_rule_version", "accounting_period_rule", "fund_voucher_rule", "print_template",
            "audit_event", "audit_archive_index");
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="v0" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher')"/>
        <bind name="v1" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher_template')"/>
        <bind name="v2" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher_template_change_log')"/>
        <bind name="v3" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('business_number_reservation')"/>
        <bind name="v4" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_rule_version')"/>
        <bind name="v5" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('accounting_period_rule')"/>
        <bind name="v6" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('fund_voucher_rule')"/>
        <bind name="v7" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('print_template')"/>
        <bind name="v8" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('audit_event')"/>
        <bind name="v9" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('audit_archive_index')"/>
        SELECT
          EXISTS(SELECT 1 FROM `${scope.getTable(v0)}`)
          OR EXISTS(SELECT 1 FROM `${scope.getTable(v1)}` WHERE BINARY template_type = BINARY 'FORMAL_BUSINESS')
          OR EXISTS(SELECT 1 FROM `${scope.getTable(v2)}` WHERE BINARY operation_type IN (BINARY 'FORMAL_ADOPT', BINARY 'FORMAL_UPDATE'))
          OR EXISTS(SELECT 1 FROM `${scope.getTable(v3)}` WHERE BINARY resource_code = BINARY 'VOUCHER')
          OR EXISTS(SELECT 1 FROM `${scope.getTable(v4)}`)
          OR EXISTS(SELECT 1 FROM `${scope.getTable(v5)}`)
          OR EXISTS(SELECT 1 FROM `${scope.getTable(v6)}`)
          OR EXISTS(SELECT 1 FROM `${scope.getTable(v7)}`)
          OR EXISTS(SELECT 1 FROM `${scope.getTable(v8)}` WHERE BINARY module_code = BINARY '07' AND BINARY target_type = BINARY '凭证类型')
          OR EXISTS(SELECT 1 FROM `${scope.getTable(v9)}` WHERE BINARY module_code = BINARY '07' AND BINARY action_type IN (BINARY '新增凭证类型', BINARY '修改凭证类型'))
        </script>
        """)
    boolean selectInitializationVoucherTypeHistory(@Param("scope") VoucherBusinessScope scope);

    default List<VoucherCoreRow.Type> findTypeRows(VoucherBusinessScope scope) {
        return withSelect(scope, () -> queryTypeRows(scope, null), "voucher_type");
    }

    default List<VoucherCoreRow.Type> findTypeRows(ExternalVoucherWriteScope scope) {
        return withExternalSelect(scope, () -> queryTypeRows(scope, null), "voucher_type");
    }

    default Optional<VoucherCoreRow.Type> findTypeRow(VoucherBusinessScope scope, String typeCode) {
        if (typeCode == null) return Optional.empty();
        return withSelect(scope, () -> queryTypeRows(scope, typeCode).stream().findFirst(), "voucher_type");
    }

    private static <T> T withSelect(VoucherBusinessScope scope, Supplier<T> query, String... tables) {
        if (scope == null) throw new IllegalArgumentException("凭证读取作用域无效");
        var access = java.util.Arrays.stream(tables).map(BusinessTableAccess::select)
            .toArray(BusinessTableAccess[]::new);
        scope.beforeSql();
        boolean claimed = false;
        Throwable failure = null;
        try {
            VoucherBusinessScope.requireForSql(scope, access);
            claimed = true;
            return query.get();
        } catch (RuntimeException | Error thrown) {
            failure = thrown;
            throw thrown;
        } finally {
            if (claimed) cleanup(scope::afterSql, failure);
            else if (failure != null) cleanup(scope::close, failure);
        }
    }

    private static <T> T withExternalSelect(ExternalVoucherWriteScope scope, Supplier<T> query, String... tables) {
        if (scope == null) throw new IllegalArgumentException("外部凭证读取作用域无效");
        var access = java.util.Arrays.stream(tables).map(BusinessTableAccess::select)
            .toArray(BusinessTableAccess[]::new);
        scope.beforeSql();
        boolean claimed = false;
        Throwable failure = null;
        try {
            ExternalVoucherWriteScope.requireForSql(scope, access);
            claimed = true;
            return query.get();
        } catch (RuntimeException | Error thrown) {
            failure = thrown;
            throw thrown;
        } finally {
            if (claimed) cleanup(scope::afterSql, failure);
            else if (failure != null) cleanup(scope::close, failure);
        }
    }

    private static <T> T withFundSelect(FundBusinessScope scope, Supplier<T> query,
        BusinessTableAccess... access) {
        if (scope == null) throw new IllegalArgumentException("资金凭证读取作用域无效");
        scope.beforeSql();
        boolean claimed = false;
        Throwable failure = null;
        try {
            FundBusinessScope.requireForSql(scope, access);
            claimed = true;
            return query.get();
        } catch (RuntimeException | Error thrown) {
            failure = thrown;
            throw thrown;
        } finally {
            if (claimed) cleanup(scope::afterSql, failure);
            else if (failure != null) cleanup(scope::close, failure);
        }
    }

    private static <T> T withAssetSelect(AssetBusinessScope scope, Supplier<T> query,
        BusinessTableAccess... access) {
        if (scope == null) throw new IllegalArgumentException("资产凭证读取作用域无效");
        scope.beforeSql();
        boolean claimed = false;
        Throwable failure = null;
        try {
            AssetBusinessScope.requireForSql(scope, access);
            claimed = true;
            return query.get();
        } catch (RuntimeException | Error thrown) {
            failure = thrown;
            throw thrown;
        } finally {
            if (claimed) cleanup(scope::afterSql, failure);
            else if (failure != null) cleanup(scope::close, failure);
        }
    }

    private static <T> T withCrossVoucherWriteSql(
            com.fms.tenant.TenantTableRouteService.CrossTenantVoucherWriteScope scope, Supplier<T> query,
            BusinessTableAccess... access) {
        if (scope == null) throw new IllegalArgumentException("跨企凭证写入作用域无效");
        scope.beforeSql();
        boolean claimed = false;
        Throwable failure = null;
        try {
            com.fms.tenant.TenantTableRouteService.CrossTenantVoucherWriteScope.requireForSql(scope, access);
            claimed = true;
            return query.get();
        } catch (RuntimeException | Error thrown) {
            failure = thrown;
            throw thrown;
        } finally {
            if (claimed) cleanup(scope::afterSql, failure);
            else if (failure != null) cleanup(scope::close, failure);
        }
    }
    private static <T> T withCrossTenantSelect(CrossTenantVoucherReadScope scope, Supplier<T> query,
        BusinessTableAccess... access) {
        if (scope == null) throw new IllegalArgumentException("跨企业凭证读取作用域无效");
        scope.beforeSql();
        boolean claimed = false;
        Throwable failure = null;
        try {
            CrossTenantVoucherReadScope.requireForSql(scope, access);
            claimed = true;
            return query.get();
        } catch (RuntimeException | Error thrown) {
            failure = thrown;
            throw thrown;
        } finally {
            if (claimed) cleanup(scope::afterSql, failure);
            else if (failure != null) cleanup(scope::close, failure);
        }
    }

    private static <T> T withReportSelect(ReportReadScope scope, Supplier<T> query,
        BusinessTableAccess... access) {
        if (scope == null) throw new IllegalArgumentException("报表凭证读取作用域无效");
        scope.beforeSql();
        boolean claimed = false;
        Throwable failure = null;
        try {
            ReportReadScope.requireForSql(scope, access);
            claimed = true;
            return query.get();
        } catch (RuntimeException | Error thrown) {
            failure = thrown;
            throw thrown;
        } finally {
            if (claimed) cleanup(scope::afterSql, failure);
            else if (failure != null) cleanup(scope::close, failure);
        }
    }

    private static <T> T withReportWriteSelect(ReportWriteScope scope, Supplier<T> query,
        BusinessTableAccess... access) {
        if (scope == null) throw new IllegalArgumentException("报表写入事务内凭证读取作用域无效");
        scope.beforeSql();
        boolean claimed = false;
        Throwable failure = null;
        try {
            ReportWriteScope.requireForSql(scope, access);
            claimed = true;
            return query.get();
        } catch (RuntimeException | Error thrown) {
            failure = thrown;
            throw thrown;
        } finally {
            if (claimed) cleanup(scope::afterSql, failure);
            else if (failure != null) cleanup(scope::close, failure);
        }
    }

    private static <T> T withPrintSelect(PrintUseScope scope, Supplier<T> query,
        BusinessTableAccess... access) {
        if (scope == null) throw new IllegalArgumentException("凭证打印读取作用域无效");
        scope.beforeSql();
        boolean claimed = false;
        Throwable failure = null;
        try {
            PrintUseScope.requireForVoucherSql(scope, access);
            claimed = true;
            return query.get();
        } catch (RuntimeException | Error thrown) {
            failure = thrown;
            throw thrown;
        } finally {
            if (claimed) cleanup(scope::afterSql, failure);
            else if (failure != null) cleanup(scope::close, failure);
        }
    }

    private static <T> T withExternalSelect(ExternalAccountingBusinessReadScope scope, Supplier<T> query) {
        scope.beforeSql();
        boolean claimed = false;
        Throwable failure = null;
        try {
            ExternalAccountingBusinessReadScope.requireForSql(scope);
            claimed = true;
            return query.get();
        } catch (RuntimeException | Error thrown) {
            failure = thrown;
            throw thrown;
        } finally {
            if (claimed) cleanup(scope::afterSql, failure);
            else if (failure != null) cleanup(scope::close, failure);
        }
    }

    private static <T> T withAccountingBusinessRead(AccountingBusinessReadScope scope, Supplier<T> query) {
        if (scope == null) throw new IllegalArgumentException("账簿凭证读取作用域无效");
        scope.beforeSql();
        boolean claimed = false;
        Throwable failure = null;
        try {
            AccountingBusinessReadScope.requireForSql(scope);
            claimed = true;
            return query.get();
        } catch (RuntimeException | Error thrown) {
            failure = thrown;
            throw thrown;
        } finally {
            if (claimed) cleanup(scope::afterSql, failure);
            else if (failure != null) cleanup(scope::close, failure);
        }
    }

    private static <T> T withExternalDocumentSelect(ExternalDocumentVoucherReadScope scope, Supplier<T> query,
        BusinessTableAccess... access) {
        if (scope == null) throw new IllegalArgumentException("外部单据凭证读取作用域无效");
        scope.beforeSql();
        boolean claimed = false;
        Throwable failure = null;
        try {
            ExternalDocumentVoucherReadScope.requireForSql(scope, access);
            claimed = true;
            return query.get();
        } catch (RuntimeException | Error thrown) {
            failure = thrown;
            throw thrown;
        } finally {
            if (claimed) cleanup(scope::afterSql, failure);
            else if (failure != null) cleanup(scope::close, failure);
        }
    }

    private static void cleanup(Runnable action, Throwable failure) {
        try {
            action.run();
        } catch (RuntimeException | Error cleanupFailure) {
            if (failure == null) throw cleanupFailure;
            if (failure != cleanupFailure) failure.addSuppressed(cleanupFailure);
        }
    }

    String VOUCHER_ROW_SELECT = """
        <script>
        <bind name="voucherAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher')"/>
        <bind name="numberAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('business_number_reservation')"/>
        SELECT voucher_id AS voucherId, year, month, period_id AS periodId, version_code AS versionCode,
            voucher_type AS voucherType, internal_no AS internalNo, formal_no AS formalNo,
            voucher_date AS voucherDate, summary, source, source_no AS sourceNo,
            source_version AS sourceVersion, attached_document_count AS attachmentCount, status, created_by AS createdBy, creator_user_id AS creatorUserId, reviewed_by AS reviewedBy,
            posted_by AS postedBy, created_at AS createdAt, reviewed_at AS reviewedAt, posted_at AS postedAt,
            submission_version AS submissionVersion, entries_is_null AS entriesIsNull, ever_posted AS everPosted, voucher_type_id AS voucherTypeId, sequence_no AS sequenceNo,
            voucher.draft_revision AS draftRevision, voucher.manual_origin_verified AS manualOriginVerified,
            number_reservation.business_no AS businessNo
        FROM `${@com.fms.voucher.VoucherCoreMapper$FixedTableSql@fixedVoucherTable(scope, voucherAccess)}` voucher
        LEFT JOIN `${@com.fms.voucher.VoucherCoreMapper$FixedTableSql@fixedVoucherTable(scope, numberAccess)}` number_reservation
            ON number_reservation.resource_code = 'VOUCHER' AND number_reservation.object_id = voucher.voucher_id
        """;

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select(VOUCHER_ROW_SELECT + """
        <where>
            <if test="voucherId != null">AND voucher_id = #{voucherId}</if>
            <if test="year != null">AND year = #{year}</if>
            <if test="month != null">AND month = #{month}</if>
        </where>
        ORDER BY voucher_id
        </script>
        """)
    List<VoucherCoreRow.Voucher> queryVoucherRows(@Param("scope") Object scope,
        @Param("voucherId") Long voucherId, @Param("year") Integer year, @Param("month") Integer month);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select(VOUCHER_ROW_SELECT + """
        WHERE year = #{year}
            <if test="month != null">AND month = #{month}</if>
            AND voucher.voucher_id IN
            <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
        ORDER BY voucher.voucher_id
        </script>
        """)
    List<VoucherCoreRow.Voucher> querySelectedVoucherRows(@Param("scope") VoucherBusinessScope scope,
        @Param("year") int year, @Param("month") Integer month,
        @Param("ids") List<Long> ids);

    String LIST_VOUCHER_TABLES = """
        <bind name="voucherAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher')"/>
        <bind name="numberAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('business_number_reservation')"/>
        <bind name="entryAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher_entry')"/>
        """;
    String LIST_VOUCHER_RANGE = """
        v.year = #{filters.year}
        <if test="filters.month != null">AND v.month = #{filters.month}</if>
        <if test="ownerId != null">AND v.creator_user_id = #{ownerId}</if>
        """;
    String LIST_VOUCHER_FILTER = """
        FROM `${scope.getTable(voucherAccess)}` v
        LEFT JOIN `${scope.getTable(numberAccess)}` n ON n.resource_code = 'VOUCHER' AND n.object_id = v.voucher_id
        WHERE
        """ + LIST_VOUCHER_RANGE + """
        <if test="filters.type != null and !filters.type.isBlank()">
            AND BINARY v.voucher_type = BINARY #{filters.type}
        </if>
        <if test="filters.typeCode != null">
            AND BINARY v.voucher_type_id = BINARY #{filters.typeCode}
        </if>
        <if test="!filters.statuses.empty">
            AND v.status IN <foreach collection="filters.statuses" item="status" open="(" close=")" separator=",">#{status}</foreach>
        </if>
        <if test="filters.fromDate != null">AND v.voucher_date &gt;= #{filters.fromDate}</if>
        <if test="filters.toDate != null">AND v.voucher_date &lt;= #{filters.toDate}</if>
        <if test="filters.summary != null and !filters.summary.isBlank()">
            AND LOCATE(BINARY #{filters.summary}, BINARY v.summary) &gt; 0
        </if>
        <if test="filters.subject != null and !filters.subject.isBlank()">
            AND EXISTS (SELECT 1 FROM `${scope.getTable(entryAccess)}` e WHERE e.voucher_id = v.voucher_id
                AND (LOCATE(BINARY #{filters.subject}, BINARY e.subject_code) &gt; 0
                  OR LOCATE(BINARY #{filters.subject}, BINARY e.subject_name) &gt; 0))
        </if>
        <if test="filters.source != null and !filters.source.isBlank()">
            AND BINARY v.source = BINARY #{filters.source}
        </if>
        <if test="filters.keyword != null and !filters.keyword.isBlank()">
            AND (LOCATE(BINARY #{filters.keyword}, BINARY n.business_no) &gt; 0
              OR LOCATE(BINARY #{filters.keyword}, BINARY v.internal_no) &gt; 0
              OR (v.status = '已记账' AND LOCATE(BINARY #{filters.keyword}, BINARY v.formal_no) &gt; 0)
              OR LOCATE(BINARY #{filters.keyword}, BINARY v.summary) &gt; 0
              OR LOCATE(BINARY #{filters.keyword}, BINARY v.source_no) &gt; 0)
        </if>
        """;

    record VoucherListFacet(String status, String source, String voucherType, long count) { }

    default List<VoucherListFacet> findVoucherListFacets(VoucherBusinessScope scope, VoucherListQuery filters, Long ownerId) {
        return withSelect(scope, () -> queryVoucherListFacets(scope, filters, ownerId), "voucher");
    }

    default long countVoucherList(VoucherBusinessScope scope, VoucherListQuery filters, Long ownerId) {
        return withSelect(scope, () -> queryVoucherListCount(scope, filters, ownerId),
            "voucher", "business_number_reservation", "voucher_entry");
    }

    default List<VoucherCoreRow.Voucher> findVoucherListPage(VoucherBusinessScope scope, VoucherListQuery filters, Long ownerId) {
        return withSelect(scope, () -> queryVoucherListPage(scope, filters, ownerId, filters.offset()),
            "voucher", "business_number_reservation", "voucher_entry");
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("<script>" + LIST_VOUCHER_TABLES + """
        SELECT v.status, v.source, v.voucher_type AS voucherType, COUNT(*) AS count
        FROM `${scope.getTable(voucherAccess)}` v
        WHERE
        """ + LIST_VOUCHER_RANGE + """
        GROUP BY v.status, v.source, BINARY v.source, v.voucher_type, BINARY v.voucher_type
        </script>
        """)
    List<VoucherListFacet> queryVoucherListFacets(@Param("scope") VoucherBusinessScope scope,
        @Param("filters") VoucherListQuery filters, @Param("ownerId") Long ownerId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("<script>" + LIST_VOUCHER_TABLES + "SELECT COUNT(*) " + LIST_VOUCHER_FILTER + "</script>")
    long queryVoucherListCount(@Param("scope") VoucherBusinessScope scope,
        @Param("filters") VoucherListQuery filters, @Param("ownerId") Long ownerId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("<script>" + LIST_VOUCHER_TABLES + """
        SELECT v.voucher_id AS voucherId, v.year, v.month, v.period_id AS periodId, v.version_code AS versionCode,
            v.voucher_type AS voucherType, v.internal_no AS internalNo, v.formal_no AS formalNo, v.voucher_date AS voucherDate,
            v.summary, v.source, v.source_no AS sourceNo, v.source_version AS sourceVersion, v.attached_document_count AS attachmentCount, v.status, v.created_by AS createdBy,
            v.creator_user_id AS creatorUserId, v.reviewed_by AS reviewedBy, v.posted_by AS postedBy,
            v.created_at AS createdAt, v.reviewed_at AS reviewedAt, v.posted_at AS postedAt, v.submission_version AS submissionVersion,
            v.entries_is_null AS entriesIsNull, v.ever_posted AS everPosted, v.voucher_type_id AS voucherTypeId,
            v.sequence_no AS sequenceNo, v.draft_revision AS draftRevision, v.manual_origin_verified AS manualOriginVerified,
            n.business_no AS businessNo
        """ + LIST_VOUCHER_FILTER + """
        ORDER BY
        <if test="filters.sort == 'voucherDate'">v.voucher_date IS NULL, v.voucher_date,</if>
        <if test="filters.sort == 'postedAt'">v.posted_at IS NULL, v.posted_at,</if>
        <if test="filters.sort == 'businessNo'">n.business_no IS NULL, n.business_no,</if>
            v.voucher_id
        LIMIT #{filters.pageSize} OFFSET #{offset}
        </script>
        """)
    List<VoucherCoreRow.Voucher> queryVoucherListPage(@Param("scope") VoucherBusinessScope scope,
        @Param("filters") VoucherListQuery filters, @Param("ownerId") Long ownerId, @Param("offset") long offset);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="voucherAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher')"/>
        SELECT voucher_id FROM `${@com.fms.voucher.VoucherCoreMapper$FixedTableSql@fixedVoucherTable(scope, voucherAccess)}`
        WHERE voucher_id=#{voucherId} FOR UPDATE
        </script>
        """)
    List<Long> lockVoucherId(@Param("scope") Object scope, @Param("voucherId") long voucherId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="correctionAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher_correction')"/>
        <bind name="entryAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher_entry')"/>
        <bind name="voucherAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher')"/>
        SELECT e.entry_id
        FROM `${scope.getTable(entryAccess)}` e
        JOIN `${scope.getTable(voucherAccess)}` v ON v.voucher_id=e.voucher_id
        JOIN `${scope.getTable(correctionAccess)}` c ON c.original_voucher_id=v.voucher_id
        WHERE e.entry_id=#{originalEntryId} AND c.correction_id=#{correctionId} AND v.voucher_id=#{originalVoucherId}
          AND c.original_voucher_version=#{originalVoucherVersion} AND v.ever_posted=1 AND BINARY v.status=BINARY '已记账'
          AND v.formal_no IS NOT NULL AND v.formal_no != '' AND v.posted_at IS NOT NULL AND v.posted_at != ''
        FOR UPDATE
        </script>
        """)
    List<Long> lockCorrectionOriginalEntry(@Param("scope") VoucherBusinessScope scope, @Param("correctionId") long correctionId,
        @Param("originalVoucherId") long originalVoucherId, @Param("originalVoucherVersion") long originalVoucherVersion,
        @Param("originalEntryId") long originalEntryId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="correctionAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher_correction')"/>
        SELECT correction_id AS correctionId, original_voucher_id AS originalVoucherId,
          original_voucher_version AS originalVoucherVersion, command_key AS commandKey,
          command_content AS commandContent, source_proof AS sourceProof, correction_method AS correctionMethod,
          reason, accounting_date AS accountingDate, verified_by AS verifiedBy, verified_at AS verifiedAt
        FROM `${scope.getTable(correctionAccess)}` WHERE command_key=#{commandKey} AND original_voucher_id=#{voucherId}
        FOR UPDATE
        </script>
        """)
    List<VoucherCoreRow.Correction> selectCorrection(@Param("scope") VoucherBusinessScope scope,
        @Param("voucherId") long voucherId, @Param("commandKey") String commandKey);

    @Insert("""
        <script>
        <bind name="correctionAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('voucher_correction')"/>
        INSERT INTO `${scope.getTable(correctionAccess)}` (original_voucher_id, original_voucher_version, command_key,
          command_content, source_proof, correction_method, reason, accounting_date, verified_by, verified_at)
        VALUES (#{row.originalVoucherId}, #{row.originalVoucherVersion}, #{row.commandKey}, #{row.commandContent},
          #{row.sourceProof}, #{row.correctionMethod}, #{row.reason}, #{row.accountingDate}, #{actor}, CURRENT_TIMESTAMP)
        </script>
        """)
    int insertCorrection(@Param("scope") VoucherBusinessScope scope, @Param("row") VoucherCoreRow.Correction row,
        @Param("actor") long actor);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="rangeAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher_correction_range')"/>
        SELECT COUNT(*) FROM `${scope.getTable(rangeAccess)}` WHERE correction_id=#{correctionId}
        </script>
        """)
    long countCorrectionRanges(@Param("scope") VoucherBusinessScope scope, @Param("correctionId") long correctionId);

    String CORRECTION_RANGE_COLUMNS = """
        r.range_id AS rangeId, r.correction_id AS correctionId, r.original_entry_id AS originalEntryId,
        r.original_entry_version AS originalEntryVersion, r.partition_sha256 AS partitionSha256,
        r.partition_content AS partitionContent, r.original_debit AS originalDebit, r.original_credit AS originalCredit,
        r.original_amount AS originalAmount, r.functional_amount AS functionalAmount, r.original_proof AS originalProof,
        r.original_capacity AS originalCapacity, r.reserved_amount AS reservedAmount, r.completed_amount AS completedAmount,
        r.released_amount AS releasedAmount, r.reversal_voucher_id AS reversalVoucherId, r.reversal_entry_id AS reversalEntryId,
        r.subject_proof AS subjectProof, r.release_proof AS releaseProof
        """;

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="rangeAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher_correction_range')"/>
        SELECT
        """ + CORRECTION_RANGE_COLUMNS + """
        FROM `${scope.getTable(rangeAccess)}` r WHERE r.original_entry_id=#{originalEntryId} AND r.partition_sha256=#{partitionSha256}
        ORDER BY r.range_id FOR UPDATE
        </script>
        """)
    List<VoucherCoreRow.CorrectionRange> selectCorrectionRanges(@Param("scope") VoucherBusinessScope scope,
        @Param("originalEntryId") long originalEntryId, @Param("partitionSha256") String partitionSha256);

    @Insert("""
        <script>
        <bind name="rangeAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('voucher_correction_range')"/>
        INSERT INTO `${scope.getTable(rangeAccess)}` (correction_id, original_entry_id, original_entry_version,
          partition_sha256, partition_content, original_debit, original_credit, original_amount, functional_amount,
          original_proof, original_capacity, reserved_amount, completed_amount, released_amount, subject_proof)
        VALUES (#{correctionId}, #{row.originalEntryId}, #{row.originalEntryVersion}, #{partitionSha256},
          #{row.partitionContent}, #{row.originalDebit}, #{row.originalCredit}, #{row.originalAmount}, #{row.functionalAmount},
          #{row.originalProof}, #{row.originalCapacity}, #{row.reservedAmount}, 0, 0, #{row.subjectProof})
        </script>
        """)
    int insertCorrectionRange(@Param("scope") VoucherBusinessScope scope, @Param("correctionId") long correctionId,
        @Param("partitionSha256") String partitionSha256, @Param("row") VoucherCoreRow.CorrectionRange row);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="rangeAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher_correction_range')"/>
        <bind name="correctionAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher_correction')"/>
        SELECT c.original_voucher_id AS originalVoucherId, c.original_voucher_version AS originalVoucherVersion,
        """ + CORRECTION_RANGE_COLUMNS + """
        FROM `${scope.getTable(rangeAccess)}` r
        LEFT JOIN `${scope.getTable(correctionAccess)}` c ON c.correction_id=r.correction_id
        WHERE r.reversal_voucher_id=#{voucherId}
        ORDER BY r.original_entry_id, r.range_id
        </script>
        """)
    List<VoucherCoreRow.CorrectionRange> selectBoundCorrectionRanges(@Param("scope") VoucherBusinessScope scope,
        @Param("voucherId") long voucherId);

    @Update("""
        <script>
        <bind name="rangeAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@update('voucher_correction_range')"/>
        <bind name="entryAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher_entry')"/>
        <bind name="voucherAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher')"/>
        UPDATE `${scope.getTable(rangeAccess)}` r
        JOIN `${scope.getTable(entryAccess)}` e ON e.entry_id=#{entryId} AND e.voucher_id=#{voucherId}
        JOIN `${scope.getTable(voucherAccess)}` v ON v.voucher_id=e.voucher_id
        SET r.reversal_voucher_id=v.voucher_id, r.reversal_entry_id=e.entry_id
        WHERE r.range_id=#{row.rangeId} AND r.correction_id=#{row.correctionId}
          AND r.original_entry_id=#{row.originalEntryId} AND r.original_entry_version=#{row.originalEntryVersion}
          AND r.reserved_amount=#{row.reservedAmount} AND r.reserved_amount &gt; 0
          AND r.completed_amount=0 AND r.released_amount=0 AND r.release_proof IS NULL
          AND r.reversal_voucher_id IS NULL AND r.reversal_entry_id IS NULL AND v.ever_posted=0 AND BINARY v.status=BINARY '草稿'
          AND COALESCE(v.formal_no, '')='' AND COALESCE(v.posted_at, '')='' AND COALESCE(v.posted_by, '')=''
        </script>
        """)
    int updateCorrectionDraftBinding(@Param("scope") VoucherBusinessScope scope, @Param("row") VoucherCoreRow.CorrectionRange row,
        @Param("voucherId") long voucherId, @Param("entryId") long entryId);

    String CURRENT_CORRECTION_RESERVATION = """
        WHERE range_id=#{row.rangeId} AND correction_id=#{row.correctionId}
          AND original_entry_id=#{row.originalEntryId} AND original_entry_version=#{row.originalEntryVersion}
          AND reversal_voucher_id=#{row.reversalVoucherId} AND reversal_entry_id=#{row.reversalEntryId}
          AND reserved_amount=#{row.reservedAmount} AND reserved_amount &gt; 0
          AND completed_amount=0 AND released_amount=0 AND release_proof IS NULL
        """;

    @Update("""
        <script>
        <bind name="rangeAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@update('voucher_correction_range')"/>
        UPDATE `${scope.getTable(rangeAccess)}` SET completed_amount=#{row.reservedAmount}, reserved_amount=0
        """ + CURRENT_CORRECTION_RESERVATION + "</script>")
    int updateCompletedCorrectionRange(@Param("scope") VoucherBusinessScope scope, @Param("row") VoucherCoreRow.CorrectionRange row);

    @Update("""
        <script>
        <bind name="rangeAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@update('voucher_correction_range')"/>
        UPDATE `${scope.getTable(rangeAccess)}` SET released_amount=#{row.reservedAmount}, reserved_amount=0, release_proof=#{proof}
        """ + CURRENT_CORRECTION_RESERVATION + "</script>")
    int updateReleasedCorrectionRange(@Param("scope") VoucherBusinessScope scope, @Param("row") VoucherCoreRow.CorrectionRange row,
        @Param("proof") String proof);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="voucherAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher')"/>
        SELECT internal_no
        FROM `${@com.fms.voucher.VoucherCoreMapper$FixedTableSql@fixedVoucherTable(scope, voucherAccess)}`
        WHERE year = #{year} AND month = #{month}
        </script>
        """)
    List<String> queryInternalNumbers(@Param("scope") Object scope,
        @Param("year") int year, @Param("month") int month);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="entryAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher_entry')"/>
        SELECT entry_id AS entryId, voucher_id AS voucherId, entry_ordinal AS entryOrdinal,
            line_no AS lineNo, subject_code AS subjectCode, subject_name AS subjectName, summary,
            debit_amount AS debitAmount, credit_amount AS creditAmount,
            cash_flow_item_key AS cashFlowItemKey, source_line_no AS sourceLineNo,
            source_aggregation_key AS sourceAggregationKey,
            source_rule_entry_sequence AS sourceRuleEntrySequence,
            auxiliaries_is_null AS auxiliariesIsNull, source_line_nos_is_null AS sourceLineNosIsNull
        FROM `${@com.fms.voucher.VoucherCoreMapper$FixedTableSql@fixedVoucherTable(scope, entryAccess)}` WHERE voucher_id = #{voucherId}
        ORDER BY entry_ordinal
        </script>
        """)
    List<VoucherCoreRow.Entry> queryEntryRows(@Param("scope") Object scope,
        @Param("voucherId") long voucherId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="entryAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher_entry')"/>
        SELECT entry_id AS entryId, voucher_id AS voucherId, entry_ordinal AS entryOrdinal, line_no AS lineNo,
            subject_code AS subjectCode, subject_name AS subjectName, summary, debit_amount AS debitAmount,
            credit_amount AS creditAmount, cash_flow_item_key AS cashFlowItemKey, source_line_no AS sourceLineNo,
            source_aggregation_key AS sourceAggregationKey, source_rule_entry_sequence AS sourceRuleEntrySequence,
            auxiliaries_is_null AS auxiliariesIsNull, source_line_nos_is_null AS sourceLineNosIsNull
        FROM `${scope.getTable(entryAccess)}`
        <where><foreach collection="voucherIds" item="voucherId" open="voucher_id IN (" separator="," close=")">
            #{voucherId}
        </foreach></where>
        ORDER BY voucher_id, entry_ordinal
        </script>
        """)
    List<VoucherCoreRow.Entry> queryEntryRowsByVoucherIds(@Param("scope") VoucherBusinessScope scope,
        @Param("voucherIds") List<Long> voucherIds);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="auxiliaryAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher_entry_auxiliary')"/>
        SELECT entry_id AS entryId, auxiliary_ordinal AS auxiliaryOrdinal,
            dim_code AS dimCode, dim_name AS dimName, value_code AS valueCode, value_name AS valueName
        FROM `${@com.fms.voucher.VoucherCoreMapper$FixedTableSql@fixedVoucherTable(scope, auxiliaryAccess)}`
        WHERE entry_id IN
        <foreach collection="entryIds" item="entryId" open="(" separator="," close=")">#{entryId}</foreach>
        ORDER BY entry_id, auxiliary_ordinal
        </script>
        """)
    List<VoucherCoreRow.EntryAuxiliary> queryEntryAuxiliaryRows(@Param("scope") Object scope,
        @Param("entryIds") List<Long> entryIds);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="sourceLineAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher_entry_source_line')"/>
        SELECT entry_id AS entryId, source_ordinal AS sourceOrdinal, source_line_no AS sourceLineNo
        FROM `${@com.fms.voucher.VoucherCoreMapper$FixedTableSql@fixedVoucherTable(scope, sourceLineAccess)}`
        WHERE entry_id IN
        <foreach collection="entryIds" item="entryId" open="(" separator="," close=")">#{entryId}</foreach>
        ORDER BY entry_id, source_ordinal
        </script>
        """)
    List<VoucherCoreRow.EntrySourceLine> queryEntrySourceLineRows(@Param("scope") Object scope,
        @Param("entryIds") List<Long> entryIds);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="voucherAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher')"/>
        SELECT voucher_id AS voucherId, year, month, period_id AS periodId, version_code AS versionCode,
            voucher_type AS voucherType, internal_no AS internalNo, formal_no AS formalNo, voucher_date AS voucherDate,
            summary, source, source_no AS sourceNo, source_version AS sourceVersion, attached_document_count AS attachmentCount, status,
            created_by AS createdBy, reviewed_by AS reviewedBy, posted_by AS postedBy,
            created_at AS createdAt, reviewed_at AS reviewedAt, posted_at AS postedAt,
            submission_version AS submissionVersion, entries_is_null AS entriesIsNull, ever_posted AS everPosted, voucher_type_id AS voucherTypeId, sequence_no AS sequenceNo
        FROM `${scope.getTable(voucherAccess)}`
        <where>
            <if test="voucherId != null">AND voucher_id = #{voucherId}</if>
            <if test="year != null">AND year = #{year}</if>
            <if test="month != null">AND month = #{month}</if>
            <if test="reviewOnly">AND status = '待复核'</if>
        </where>
        ORDER BY voucher_id
        </script>
        """)
    List<VoucherCoreRow.Voucher> queryCrossTenantVoucherRows(
        @Param("scope") CrossTenantVoucherReadScope scope, @Param("voucherId") Long voucherId,
        @Param("year") Integer year, @Param("month") Integer month, @Param("reviewOnly") boolean reviewOnly);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="entryAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher_entry')"/>
        SELECT entry_id AS entryId, voucher_id AS voucherId, entry_ordinal AS entryOrdinal, line_no AS lineNo,
            subject_code AS subjectCode, subject_name AS subjectName, summary, debit_amount AS debitAmount,
            credit_amount AS creditAmount, cash_flow_item_key AS cashFlowItemKey, source_line_no AS sourceLineNo,
            source_aggregation_key AS sourceAggregationKey, source_rule_entry_sequence AS sourceRuleEntrySequence,
            auxiliaries_is_null AS auxiliariesIsNull, source_line_nos_is_null AS sourceLineNosIsNull
        FROM `${scope.getTable(entryAccess)}`
        <where><foreach collection="voucherIds" item="voucherId" open="voucher_id IN (" separator="," close=")">
            #{voucherId}
        </foreach></where>
        ORDER BY voucher_id, entry_ordinal
        </script>
        """)
    List<VoucherCoreRow.Entry> queryCrossTenantEntryRows(
        @Param("scope") CrossTenantVoucherReadScope scope, @Param("voucherIds") List<Long> voucherIds);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="auxiliaryAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher_entry_auxiliary')"/>
        SELECT entry_id AS entryId, auxiliary_ordinal AS auxiliaryOrdinal,
            dim_code AS dimCode, dim_name AS dimName, value_code AS valueCode, value_name AS valueName
        FROM `${scope.getTable(auxiliaryAccess)}`
        WHERE entry_id IN
        <foreach collection="entryIds" item="entryId" open="(" separator="," close=")">#{entryId}</foreach>
        ORDER BY entry_id, auxiliary_ordinal
        </script>
        """)
    List<VoucherCoreRow.EntryAuxiliary> queryCrossTenantEntryAuxiliaryRows(
        @Param("scope") CrossTenantVoucherReadScope scope, @Param("entryIds") List<Long> entryIds);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="sourceLineAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher_entry_source_line')"/>
        SELECT entry_id AS entryId, source_ordinal AS sourceOrdinal, source_line_no AS sourceLineNo
        FROM `${scope.getTable(sourceLineAccess)}`
        WHERE entry_id IN
        <foreach collection="entryIds" item="entryId" open="(" separator="," close=")">#{entryId}</foreach>
        ORDER BY entry_id, source_ordinal
        </script>
        """)
    List<VoucherCoreRow.EntrySourceLine> queryCrossTenantEntrySourceLineRows(
        @Param("scope") CrossTenantVoucherReadScope scope, @Param("entryIds") List<Long> entryIds);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        SELECT voucher_id AS voucherId, year, month, period_id AS periodId, version_code AS versionCode,
            voucher_type AS voucherType, internal_no AS internalNo, formal_no AS formalNo, voucher_date AS voucherDate,
            summary, source, source_no AS sourceNo, source_version AS sourceVersion, attached_document_count AS attachmentCount, status,
            created_by AS createdBy, reviewed_by AS reviewedBy, posted_by AS postedBy,
            created_at AS createdAt, reviewed_at AS reviewedAt, posted_at AS postedAt,
            submission_version AS submissionVersion, entries_is_null AS entriesIsNull, ever_posted AS everPosted, voucher_type_id AS voucherTypeId, sequence_no AS sequenceNo
        FROM `${scope.getVoucherTable()}`
        <where>
            <if test="year != null">AND year = #{year}</if>
            <if test="month != null">AND month = #{month}</if>
        </where>
        ORDER BY voucher_id
        </script>
        """)
    List<VoucherCoreRow.Voucher> queryExternalVoucherRows(
        @Param("scope") ExternalAccountingBusinessReadScope scope,
        @Param("year") Integer year, @Param("month") Integer month);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        SELECT entry_id AS entryId, voucher_id AS voucherId, entry_ordinal AS entryOrdinal, line_no AS lineNo,
            subject_code AS subjectCode, subject_name AS subjectName, summary, debit_amount AS debitAmount,
            credit_amount AS creditAmount, cash_flow_item_key AS cashFlowItemKey, source_line_no AS sourceLineNo,
            source_aggregation_key AS sourceAggregationKey, source_rule_entry_sequence AS sourceRuleEntrySequence,
            auxiliaries_is_null AS auxiliariesIsNull, source_line_nos_is_null AS sourceLineNosIsNull
        FROM `${scope.getVoucherEntryTable()}`
        <where><foreach collection="voucherIds" item="voucherId" open="voucher_id IN (" separator="," close=")">
            #{voucherId}
        </foreach></where>
        ORDER BY voucher_id, entry_ordinal
        </script>
        """)
    List<VoucherCoreRow.Entry> queryExternalEntryRows(
        @Param("scope") ExternalAccountingBusinessReadScope scope, @Param("voucherIds") List<Long> voucherIds);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        SELECT entry_id AS entryId, auxiliary_ordinal AS auxiliaryOrdinal,
            dim_code AS dimCode, dim_name AS dimName, value_code AS valueCode, value_name AS valueName
        FROM `${scope.getVoucherEntryAuxiliaryTable()}`
        WHERE entry_id IN
        <foreach collection="entryIds" item="entryId" open="(" separator="," close=")">#{entryId}</foreach>
        ORDER BY entry_id, auxiliary_ordinal
        </script>
        """)
    List<VoucherCoreRow.EntryAuxiliary> queryExternalEntryAuxiliaryRows(
        @Param("scope") ExternalAccountingBusinessReadScope scope, @Param("entryIds") List<Long> entryIds);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        SELECT entry_id AS entryId, source_ordinal AS sourceOrdinal, source_line_no AS sourceLineNo
        FROM `${scope.getVoucherEntrySourceLineTable()}`
        WHERE entry_id IN
        <foreach collection="entryIds" item="entryId" open="(" separator="," close=")">#{entryId}</foreach>
        ORDER BY entry_id, source_ordinal
        </script>
        """)
    List<VoucherCoreRow.EntrySourceLine> queryExternalEntrySourceLineRows(
        @Param("scope") ExternalAccountingBusinessReadScope scope, @Param("entryIds") List<Long> entryIds);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        SELECT v.voucher_id AS voucherId, v.year, v.month, v.period_id AS periodId, v.version_code AS versionCode,
            v.voucher_type AS voucherType, v.internal_no AS internalNo, v.formal_no AS formalNo, v.voucher_date AS voucherDate,
            v.summary, v.source, v.source_no AS sourceNo, v.source_version AS sourceVersion, v.attached_document_count AS attachmentCount, v.status,
            v.created_by AS createdBy, v.creator_user_id AS creatorUserId, v.reviewed_by AS reviewedBy, v.posted_by AS postedBy,
            v.created_at AS createdAt, v.reviewed_at AS reviewedAt, v.posted_at AS postedAt,
            v.submission_version AS submissionVersion, v.entries_is_null AS entriesIsNull, v.ever_posted AS everPosted, v.voucher_type_id AS voucherTypeId, v.sequence_no AS sequenceNo,
            (SELECT n.business_no FROM `${scope.getLedgerBusinessNumberTable()}` n
             WHERE n.resource_code='VOUCHER' AND n.object_id=v.voucher_id) AS businessNo,
            CASE WHEN p.id IS NOT NULL AND v.voucher_date BETWEEN p.start_date AND p.end_date THEN 1 ELSE 0 END AS ledgerPeriodMatches
        FROM `${scope.getVoucherTable()}` v
        LEFT JOIN `${scope.getAccountingPeriodTable()}` p ON p.id=v.period_id AND p.year=v.year AND p.month=v.month
        WHERE v.year=#{year} AND v.month &lt;= #{throughMonth}
          <if test="creatorUserId != null">AND v.creator_user_id = #{creatorUserId}</if>
          AND (BINARY v.status=BINARY '已记账'<if test="includeUnposted"> OR BINARY v.status IN ('草稿','待复核','已审核')</if>)
          <if test="throughDate != null">
            AND (v.voucher_date &lt;= #{throughDate}
              OR CASE WHEN p.id IS NOT NULL AND v.voucher_date BETWEEN p.start_date AND p.end_date THEN 1 ELSE 0 END = 0)
          </if>
          <if test="afterVoucherId != null">AND v.voucher_id &gt; #{afterVoucherId}</if>
        ORDER BY v.voucher_id
        LIMIT 200
        </script>
        """)
    List<VoucherCoreRow.Voucher> queryLedgerVoucherRows(@Param("scope") AccountingBusinessReadScope scope,
        @Param("year") int year, @Param("throughMonth") int throughMonth, @Param("includeUnposted") boolean includeUnposted,
        @Param("afterVoucherId") Long afterVoucherId, @Param("throughDate") java.time.LocalDate throughDate,
        @Param("creatorUserId") Long creatorUserId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        SELECT entry_id AS entryId, voucher_id AS voucherId, entry_ordinal AS entryOrdinal, line_no AS lineNo,
            subject_code AS subjectCode, subject_name AS subjectName, summary, debit_amount AS debitAmount,
            credit_amount AS creditAmount, cash_flow_item_key AS cashFlowItemKey, source_line_no AS sourceLineNo,
            source_aggregation_key AS sourceAggregationKey, source_rule_entry_sequence AS sourceRuleEntrySequence,
            auxiliaries_is_null AS auxiliariesIsNull, source_line_nos_is_null AS sourceLineNosIsNull
        FROM `${scope.getVoucherEntryTable()}`
        WHERE voucher_id IN
        <foreach collection="voucherIds" item="voucherId" open="(" separator="," close=")">#{voucherId}</foreach>
          <if test="afterEntryId != null">AND entry_id &gt; #{afterEntryId}</if>
        ORDER BY entry_id
        LIMIT 200
        </script>
        """)
    List<VoucherCoreRow.Entry> queryLedgerEntryRows(@Param("scope") AccountingBusinessReadScope scope,
        @Param("voucherIds") List<Long> voucherIds, @Param("afterEntryId") Long afterEntryId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        SELECT entry_id AS entryId, auxiliary_ordinal AS auxiliaryOrdinal,
            dim_code AS dimCode, dim_name AS dimName, value_code AS valueCode, value_name AS valueName
        FROM `${scope.getVoucherEntryAuxiliaryTable()}`
        WHERE entry_id IN
        <foreach collection="entryIds" item="entryId" open="(" separator="," close=")">#{entryId}</foreach>
          <if test="afterEntryId != null">
            AND (entry_id &gt; #{afterEntryId} OR (entry_id = #{afterEntryId} AND auxiliary_ordinal &gt; #{afterOrdinal}))
          </if>
        ORDER BY entry_id, auxiliary_ordinal
        LIMIT 200
        </script>
        """)
    List<VoucherCoreRow.EntryAuxiliary> queryLedgerEntryAuxiliaryRows(
        @Param("scope") AccountingBusinessReadScope scope, @Param("entryIds") List<Long> entryIds,
        @Param("afterEntryId") Long afterEntryId, @Param("afterOrdinal") Integer afterOrdinal);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="voucherAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher')"/>
        <bind name="numberAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('business_number_reservation')"/>
        SELECT voucher_id AS voucherId, year, month, period_id AS periodId, version_code AS versionCode,
            voucher_type AS voucherType, internal_no AS internalNo, formal_no AS formalNo, voucher_date AS voucherDate,
            summary, source, source_no AS sourceNo, source_version AS sourceVersion, attached_document_count AS attachmentCount, status,
            created_by AS createdBy, reviewed_by AS reviewedBy, posted_by AS postedBy,
            created_at AS createdAt, reviewed_at AS reviewedAt, posted_at AS postedAt,
            submission_version AS submissionVersion, entries_is_null AS entriesIsNull, ever_posted AS everPosted, voucher_type_id AS voucherTypeId, sequence_no AS sequenceNo,
            number_reservation.business_no AS businessNo
        FROM `${scope.getTable(voucherAccess)}` voucher
        LEFT JOIN `${scope.getTable(numberAccess)}` number_reservation
            ON number_reservation.resource_code = 'VOUCHER' AND number_reservation.object_id = voucher.voucher_id
        WHERE voucher_id = #{voucherId}
        </script>
        """)
    Optional<VoucherCoreRow.Voucher> queryExternalDocumentVoucherRow(
        @Param("scope") ExternalDocumentVoucherReadScope scope, @Param("voucherId") long voucherId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="entryAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher_entry')"/>
        SELECT entry_id AS entryId, voucher_id AS voucherId, entry_ordinal AS entryOrdinal, line_no AS lineNo,
            subject_code AS subjectCode, subject_name AS subjectName, summary, debit_amount AS debitAmount,
            credit_amount AS creditAmount, cash_flow_item_key AS cashFlowItemKey, source_line_no AS sourceLineNo,
            source_aggregation_key AS sourceAggregationKey, source_rule_entry_sequence AS sourceRuleEntrySequence,
            auxiliaries_is_null AS auxiliariesIsNull, source_line_nos_is_null AS sourceLineNosIsNull
        FROM `${scope.getTable(entryAccess)}`
        WHERE voucher_id = #{voucherId}
        ORDER BY entry_ordinal
        </script>
        """)
    List<VoucherCoreRow.Entry> queryExternalDocumentEntryRows(
        @Param("scope") ExternalDocumentVoucherReadScope scope, @Param("voucherId") long voucherId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="auxiliaryAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher_entry_auxiliary')"/>
        <bind name="entryAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher_entry')"/>
        SELECT a.entry_id AS entryId, a.auxiliary_ordinal AS auxiliaryOrdinal,
            a.dim_code AS dimCode, a.dim_name AS dimName, a.value_code AS valueCode, a.value_name AS valueName
        FROM `${scope.getTable(auxiliaryAccess)}` a
        INNER JOIN `${scope.getTable(entryAccess)}` e ON e.entry_id=a.entry_id
        WHERE e.voucher_id = #{voucherId}
        ORDER BY a.entry_id, a.auxiliary_ordinal
        </script>
        """)
    List<VoucherCoreRow.EntryAuxiliary> queryExternalDocumentEntryAuxiliaryRows(
        @Param("scope") ExternalDocumentVoucherReadScope scope, @Param("voucherId") long voucherId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="sourceLineAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher_entry_source_line')"/>
        <bind name="entryAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher_entry')"/>
        SELECT s.entry_id AS entryId, s.source_ordinal AS sourceOrdinal, s.source_line_no AS sourceLineNo
        FROM `${scope.getTable(sourceLineAccess)}` s
        INNER JOIN `${scope.getTable(entryAccess)}` e ON e.entry_id=s.entry_id
        WHERE e.voucher_id = #{voucherId}
        ORDER BY s.entry_id, s.source_ordinal
        </script>
        """)
    List<VoucherCoreRow.EntrySourceLine> queryExternalDocumentEntrySourceLineRows(
        @Param("scope") ExternalDocumentVoucherReadScope scope, @Param("voucherId") long voucherId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="templateAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher_entry_template')"/>
        SELECT template_id AS templateId, year, version_code AS versionCode, template_name AS templateName,
            created_by AS createdBy, creator_user_id AS creatorUserId, created_at AS createdAt, updated_at AS updatedAt,
            entries_is_null AS entriesIsNull, enabled, archived
        FROM `${scope.getTable(templateAccess)}`
        <where>
            <if test="templateId != null">AND template_id = #{templateId}</if>
            <if test="year != null">AND year = #{year}</if>
        </where>
        ORDER BY updated_at DESC, template_id
        </script>
        """)
    List<VoucherCoreRow.EntryTemplate> queryEntryTemplateRows(@Param("scope") VoucherBusinessScope scope,
        @Param("templateId") Long templateId, @Param("year") Integer year);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="access" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher_entry_template')"/>
        SELECT template_id FROM `${scope.getTable(access)}` WHERE template_id=#{templateId} FOR UPDATE
        </script>
        """)
    List<Long> lockEntryTemplateId(@Param("scope") VoucherBusinessScope scope, @Param("templateId") long templateId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="templateLineAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher_entry_template_line')"/>
        SELECT template_id AS templateId, entry_ordinal AS entryOrdinal, line_no AS lineNo,
            subject_code AS subjectCode, subject_name AS subjectName, summary, direction, amount,
            auxiliaries_is_null AS auxiliariesIsNull
        FROM `${scope.getTable(templateLineAccess)}` WHERE template_id = #{templateId}
        ORDER BY entry_ordinal
        </script>
        """)
    List<VoucherCoreRow.EntryTemplateLine> queryEntryTemplateLineRows(
        @Param("scope") VoucherBusinessScope scope, @Param("templateId") long templateId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="templateAuxAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher_entry_template_aux')"/>
        SELECT template_id AS templateId, entry_ordinal AS entryOrdinal,
            auxiliary_ordinal AS auxiliaryOrdinal, dim_code AS dimCode, dim_name AS dimName,
            value_code AS valueCode, value_name AS valueName
        FROM `${scope.getTable(templateAuxAccess)}` WHERE template_id = #{templateId}
        ORDER BY entry_ordinal, auxiliary_ordinal
        </script>
        """)
    List<VoucherCoreRow.EntryTemplateAuxiliary> queryEntryTemplateAuxiliaryRows(
        @Param("scope") VoucherBusinessScope scope, @Param("templateId") long templateId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        SELECT summary_id AS summaryId, category, summary_text AS summaryText,
            usage_count AS usageCount, enabled, updated_at AS updatedAt
        FROM `${@com.fms.voucher.VoucherCoreMapper$FixedTableSql@summaryQueryTable(scope, includeDisabled)}`
        <where>
            <if test="summaryId != null">AND summary_id = #{summaryId}</if>
            <if test="summaryText != null">AND summary_text = #{summaryText}</if>
            <if test="includeDisabled == false">AND enabled = 1</if>
            <if test="keyword != null and keyword.trim() != ''">
                AND (LOCATE(#{keyword}, summary_text) &gt; 0 OR LOCATE(#{keyword}, category) &gt; 0)
            </if>
        </where>
        ORDER BY usage_count DESC, updated_at DESC, summary_id
        </script>
        """)
    List<VoucherCoreRow.Summary> querySummaryRows(@Param("scope") Object scope,
        @Param("summaryId") Long summaryId, @Param("summaryText") String summaryText,
        @Param("keyword") String keyword, @Param("includeDisabled") boolean includeDisabled);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        <script>
        <bind name="typeAccess" value="@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('voucher_type')"/>
        SELECT type_code AS typeCode, type_name AS typeName, voucher_word AS voucherWord,
            number_prefix AS numberPrefix, number_rule AS numberRule,
            default_type AS defaultType, enabled, system_preset AS systemPreset
        FROM `${@com.fms.voucher.VoucherCoreMapper$FixedTableSql@fixedVoucherTable(scope, typeAccess)}`
        <where><if test="typeCode != null">AND type_code = #{typeCode}</if></where>
        ORDER BY type_code
        </script>
        """)
    List<VoucherCoreRow.Type> queryTypeRows(@Param("scope") Object scope,
        @Param("typeCode") String typeCode);
}
