package com.fms.fund;

import com.fms.tenant.TenantTableRouteService.BusinessTableAccess;
import com.fms.tenant.TenantTableRouteService.FundBusinessScope;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.ResultMap;
import org.apache.ibatis.annotations.Results;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import org.apache.ibatis.type.BigDecimalTypeHandler;
import org.apache.ibatis.type.ByteArrayTypeHandler;
import org.apache.ibatis.type.IntegerTypeHandler;
import org.apache.ibatis.type.JdbcType;
import org.apache.ibatis.type.LocalDateTypeHandler;
import org.apache.ibatis.type.LongTypeHandler;
import org.apache.ibatis.type.StringTypeHandler;

/** 企业银行对账三表固定Mapper；每条SQL的表名和操作都由本次业务Scope认领。 */
@Mapper
interface EnterpriseBankReconciliationMapper {
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT id, accounting_year AS year, accounting_month AS month, account_code AS accountCodeBytes,
          completed, statement_lines_is_null AS statementLinesIsNull
        FROM `${scope.getTable(access)}`
        WHERE id=#{id,jdbcType=BIGINT}
        """)
    @Results(id = "bankReconciliationFacts")
    @ConstructorArgs({
        @Arg(name = "id", column = "id", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(name = "year", column = "year", javaType = Integer.class, jdbcType = JdbcType.INTEGER, typeHandler = IntegerTypeHandler.class),
        @Arg(name = "month", column = "month", javaType = Integer.class, jdbcType = JdbcType.INTEGER, typeHandler = IntegerTypeHandler.class),
        @Arg(name = "accountCodeBytes", column = "accountCodeBytes", javaType = byte[].class, jdbcType = JdbcType.VARBINARY, typeHandler = ByteArrayTypeHandler.class),
        @Arg(name = "completed", column = "completed", javaType = Integer.class, jdbcType = JdbcType.TINYINT, typeHandler = IntegerTypeHandler.class),
        @Arg(name = "statementLinesIsNull", column = "statementLinesIsNull", javaType = Integer.class, jdbcType = JdbcType.TINYINT, typeHandler = IntegerTypeHandler.class)
    })
    BankReconciliationPersistenceRow selectRawReconciliation(@Param("scope") FundBusinessScope scope,
        @Param("access") BusinessTableAccess access, @Param("id") long id);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT id, accounting_year AS year, accounting_month AS month, account_code AS accountCodeBytes,
          completed, statement_lines_is_null AS statementLinesIsNull
        FROM `${scope.getTable(access)}`
        ORDER BY id
        """)
    @ResultMap("bankReconciliationFacts")
    List<BankReconciliationPersistenceRow> selectRawReconciliations(@Param("scope") FundBusinessScope scope,
        @Param("access") BusinessTableAccess access);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT id, reconciliation_id AS reconciliationId, line_no AS lineNo, transaction_date AS transactionDate,
          summary, income_amount AS incomeAmount, expense_amount AS expenseAmount, balance,
          bank_serial_no AS bankSerialNo, matched_transaction_no AS matchedTransactionNoBytes
        FROM `${scope.getTable(access)}`
        WHERE reconciliation_id=#{reconciliationId,jdbcType=BIGINT}
        ORDER BY line_no, id
        """)
    @Results(id = "bankStatementRowFacts")
    @ConstructorArgs({
        @Arg(name = "id", column = "id", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(name = "reconciliationId", column = "reconciliationId", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(name = "lineNo", column = "lineNo", javaType = Integer.class, jdbcType = JdbcType.INTEGER, typeHandler = IntegerTypeHandler.class),
        @Arg(name = "transactionDate", column = "transactionDate", javaType = LocalDate.class, jdbcType = JdbcType.DATE, typeHandler = LocalDateTypeHandler.class),
        @Arg(name = "summary", column = "summary", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(name = "incomeAmount", column = "incomeAmount", javaType = BigDecimal.class, jdbcType = JdbcType.DECIMAL, typeHandler = BigDecimalTypeHandler.class),
        @Arg(name = "expenseAmount", column = "expenseAmount", javaType = BigDecimal.class, jdbcType = JdbcType.DECIMAL, typeHandler = BigDecimalTypeHandler.class),
        @Arg(name = "balance", column = "balance", javaType = BigDecimal.class, jdbcType = JdbcType.DECIMAL, typeHandler = BigDecimalTypeHandler.class),
        @Arg(name = "bankSerialNo", column = "bankSerialNo", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(name = "matchedTransactionNoBytes", column = "matchedTransactionNoBytes", javaType = byte[].class, jdbcType = JdbcType.VARBINARY, typeHandler = ByteArrayTypeHandler.class)
    })
    List<BankStatementRowPersistenceRow> selectRawStatementRows(@Param("scope") FundBusinessScope scope,
        @Param("access") BusinessTableAccess access, @Param("reconciliationId") long reconciliationId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT id, reconciliation_id AS reconciliationId, line_no AS lineNo, transaction_date AS transactionDate,
          summary, income_amount AS incomeAmount, expense_amount AS expenseAmount, balance,
          bank_serial_no AS bankSerialNo, matched_transaction_no AS matchedTransactionNoBytes
        FROM `${scope.getTable(access)}`
        ORDER BY reconciliation_id, line_no, id
        """)
    @ResultMap("bankStatementRowFacts")
    List<BankStatementRowPersistenceRow> selectRawAllStatementRows(@Param("scope") FundBusinessScope scope,
        @Param("access") BusinessTableAccess access);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT reconciliation_id AS reconciliationId, company_book_balance AS companyBookBalance,
          bank_statement_balance AS bankStatementBalance,
          bank_received_company_unreceived AS bankReceivedCompanyUnreceived,
          bank_paid_company_unpaid AS bankPaidCompanyUnpaid,
          company_received_bank_unreceived AS companyReceivedBankUnreceived,
          company_paid_bank_unpaid AS companyPaidBankUnpaid,
          adjusted_company_balance AS adjustedCompanyBalance,
          adjusted_bank_balance AS adjustedBankBalance, difference
        FROM `${scope.getTable(access)}`
        WHERE reconciliation_id=#{reconciliationId,jdbcType=BIGINT}
        """)
    @Results(id = "bankBalanceAdjustmentFacts")
    @ConstructorArgs({
        @Arg(name = "reconciliationId", column = "reconciliationId", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(name = "companyBookBalance", column = "companyBookBalance", javaType = BigDecimal.class, jdbcType = JdbcType.DECIMAL, typeHandler = BigDecimalTypeHandler.class),
        @Arg(name = "bankStatementBalance", column = "bankStatementBalance", javaType = BigDecimal.class, jdbcType = JdbcType.DECIMAL, typeHandler = BigDecimalTypeHandler.class),
        @Arg(name = "bankReceivedCompanyUnreceived", column = "bankReceivedCompanyUnreceived", javaType = BigDecimal.class, jdbcType = JdbcType.DECIMAL, typeHandler = BigDecimalTypeHandler.class),
        @Arg(name = "bankPaidCompanyUnpaid", column = "bankPaidCompanyUnpaid", javaType = BigDecimal.class, jdbcType = JdbcType.DECIMAL, typeHandler = BigDecimalTypeHandler.class),
        @Arg(name = "companyReceivedBankUnreceived", column = "companyReceivedBankUnreceived", javaType = BigDecimal.class, jdbcType = JdbcType.DECIMAL, typeHandler = BigDecimalTypeHandler.class),
        @Arg(name = "companyPaidBankUnpaid", column = "companyPaidBankUnpaid", javaType = BigDecimal.class, jdbcType = JdbcType.DECIMAL, typeHandler = BigDecimalTypeHandler.class),
        @Arg(name = "adjustedCompanyBalance", column = "adjustedCompanyBalance", javaType = BigDecimal.class, jdbcType = JdbcType.DECIMAL, typeHandler = BigDecimalTypeHandler.class),
        @Arg(name = "adjustedBankBalance", column = "adjustedBankBalance", javaType = BigDecimal.class, jdbcType = JdbcType.DECIMAL, typeHandler = BigDecimalTypeHandler.class),
        @Arg(name = "difference", column = "difference", javaType = BigDecimal.class, jdbcType = JdbcType.DECIMAL, typeHandler = BigDecimalTypeHandler.class)
    })
    BankBalanceAdjustmentPersistenceRow selectRawAdjustment(@Param("scope") FundBusinessScope scope,
        @Param("access") BusinessTableAccess access, @Param("reconciliationId") long reconciliationId);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT reconciliation_id AS reconciliationId, company_book_balance AS companyBookBalance,
          bank_statement_balance AS bankStatementBalance,
          bank_received_company_unreceived AS bankReceivedCompanyUnreceived,
          bank_paid_company_unpaid AS bankPaidCompanyUnpaid,
          company_received_bank_unreceived AS companyReceivedBankUnreceived,
          company_paid_bank_unpaid AS companyPaidBankUnpaid,
          adjusted_company_balance AS adjustedCompanyBalance,
          adjusted_bank_balance AS adjustedBankBalance, difference
        FROM `${scope.getTable(access)}`
        ORDER BY reconciliation_id
        """)
    @ResultMap("bankBalanceAdjustmentFacts")
    List<BankBalanceAdjustmentPersistenceRow> selectRawAdjustments(@Param("scope") FundBusinessScope scope,
        @Param("access") BusinessTableAccess access);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT DISTINCT s.matched_transaction_no AS transactionNoBytes
        FROM `${scope.getTable(statementAccess)}` s
        JOIN `${scope.getTable(reconciliationAccess)}` r ON r.id=s.reconciliation_id
        WHERE r.account_code=#{accountCodeBytes,jdbcType=VARBINARY}
          AND s.matched_transaction_no IS NOT NULL AND s.matched_transaction_no <> X''
        ORDER BY s.matched_transaction_no
        """)
    @Results(id = "matchedTransactionNoFacts")
    @ConstructorArgs({
        @Arg(name = "transactionNoBytes", column = "transactionNoBytes", javaType = byte[].class,
            jdbcType = JdbcType.VARBINARY, typeHandler = ByteArrayTypeHandler.class)
    })
    List<MatchedTransactionNoPersistenceRow> selectRawMatchedTransactionNumbers(
        @Param("scope") FundBusinessScope scope,
        @Param("reconciliationAccess") BusinessTableAccess reconciliationAccess,
        @Param("statementAccess") BusinessTableAccess statementAccess,
        @Param("accountCodeBytes") byte[] accountCodeBytes);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE, useGeneratedKeys = true,
        keyProperty = "generated.id", keyColumn = "id")
    @Insert("""
        INSERT INTO `${scope.getTable(access)}`
          (accounting_year, accounting_month, account_code, completed, statement_lines_is_null)
        VALUES
          (#{row.year,jdbcType=INTEGER}, #{row.month,jdbcType=INTEGER},
           #{row.accountCodeBytes,jdbcType=VARBINARY}, #{row.completed,jdbcType=TINYINT},
           #{row.statementLinesIsNull,jdbcType=TINYINT})
        """)
    int insertReconciliation(@Param("scope") FundBusinessScope scope, @Param("access") BusinessTableAccess access,
        @Param("row") BankReconciliationPersistenceRow row, @Param("generated") GeneratedId generated);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE, useGeneratedKeys = true,
        keyProperty = "generated.id", keyColumn = "id")
    @Insert("""
        INSERT INTO `${scope.getTable(access)}`
          (reconciliation_id, line_no, transaction_date, summary, income_amount, expense_amount, balance,
           bank_serial_no, matched_transaction_no)
        VALUES
          (#{row.reconciliationId,jdbcType=BIGINT}, #{row.lineNo,jdbcType=INTEGER},
           #{row.transactionDate,jdbcType=DATE}, #{row.summary,jdbcType=LONGVARCHAR},
           #{row.incomeAmount,jdbcType=DECIMAL}, #{row.expenseAmount,jdbcType=DECIMAL},
           #{row.balance,jdbcType=DECIMAL}, #{row.bankSerialNo,jdbcType=LONGVARCHAR},
           #{row.matchedTransactionNoBytes,jdbcType=VARBINARY})
        """)
    int insertStatementRow(@Param("scope") FundBusinessScope scope, @Param("access") BusinessTableAccess access,
        @Param("row") BankStatementRowPersistenceRow row, @Param("generated") GeneratedId generated);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Update("""
        UPDATE `${scope.getTable(access)}`
        SET matched_transaction_no=#{matchedTransactionNoBytes,jdbcType=VARBINARY}
        WHERE reconciliation_id=#{reconciliationId,jdbcType=BIGINT} AND id=#{id,jdbcType=BIGINT}
          AND matched_transaction_no <=> #{currentMatchedTransactionNoBytes,jdbcType=VARBINARY}
        """)
    int updateStatementRowMatch(@Param("scope") FundBusinessScope scope, @Param("access") BusinessTableAccess access,
        @Param("reconciliationId") long reconciliationId, @Param("id") long id,
        @Param("currentMatchedTransactionNoBytes") byte[] currentMatchedTransactionNoBytes,
        @Param("matchedTransactionNoBytes") byte[] matchedTransactionNoBytes);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Update("""
        UPDATE `${scope.getTable(access)}`
        SET completed=1
        WHERE id=#{id,jdbcType=BIGINT} AND completed=0
        """)
    int markCompleted(@Param("scope") FundBusinessScope scope, @Param("access") BusinessTableAccess access,
        @Param("id") long id);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        INSERT INTO `${scope.getTable(access)}`
          (reconciliation_id, company_book_balance, bank_statement_balance,
           bank_received_company_unreceived, bank_paid_company_unpaid,
           company_received_bank_unreceived, company_paid_bank_unpaid,
           adjusted_company_balance, adjusted_bank_balance, difference)
        VALUES
          (#{row.reconciliationId,jdbcType=BIGINT}, #{row.companyBookBalance,jdbcType=DECIMAL},
           #{row.bankStatementBalance,jdbcType=DECIMAL}, #{row.bankReceivedCompanyUnreceived,jdbcType=DECIMAL},
           #{row.bankPaidCompanyUnpaid,jdbcType=DECIMAL}, #{row.companyReceivedBankUnreceived,jdbcType=DECIMAL},
           #{row.companyPaidBankUnpaid,jdbcType=DECIMAL}, #{row.adjustedCompanyBalance,jdbcType=DECIMAL},
           #{row.adjustedBankBalance,jdbcType=DECIMAL}, #{row.difference,jdbcType=DECIMAL})
        """)
    int insertAdjustment(@Param("scope") FundBusinessScope scope, @Param("access") BusinessTableAccess access,
        @Param("row") BankBalanceAdjustmentPersistenceRow row);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Update("""
        UPDATE `${scope.getTable(access)}`
        SET company_book_balance=#{row.companyBookBalance,jdbcType=DECIMAL},
            bank_statement_balance=#{row.bankStatementBalance,jdbcType=DECIMAL},
            bank_received_company_unreceived=#{row.bankReceivedCompanyUnreceived,jdbcType=DECIMAL},
            bank_paid_company_unpaid=#{row.bankPaidCompanyUnpaid,jdbcType=DECIMAL},
            company_received_bank_unreceived=#{row.companyReceivedBankUnreceived,jdbcType=DECIMAL},
            company_paid_bank_unpaid=#{row.companyPaidBankUnpaid,jdbcType=DECIMAL},
            adjusted_company_balance=#{row.adjustedCompanyBalance,jdbcType=DECIMAL},
            adjusted_bank_balance=#{row.adjustedBankBalance,jdbcType=DECIMAL}, difference=#{row.difference,jdbcType=DECIMAL}
        WHERE reconciliation_id=#{row.reconciliationId,jdbcType=BIGINT}
        """)
    int updateAdjustment(@Param("scope") FundBusinessScope scope, @Param("access") BusinessTableAccess access,
        @Param("row") BankBalanceAdjustmentPersistenceRow row);

    default BankReconciliation insert(FundBusinessScope scope, BankReconciliation reconciliation) {
        requireScope(scope);
        if (reconciliation == null || reconciliation.reconciliationId() > 0) throw invalid();
        BankReconciliationPersistenceRow row = BankReconciliationPersistenceRow.fromReconciliation(reconciliation);
        if (row.id() != null) throw invalid();
        var generatedReconciliation = new GeneratedId();
        BusinessTableAccess insertAccess = BusinessTableAccess.insert("bank_reconciliation");
        scope.beforeSql();
        FundBusinessScope.requireForSql(scope, insertAccess);
        int affected = insertReconciliation(scope, insertAccess, row, generatedReconciliation);
        scope.afterSql();
        long reconciliationId = generatedReconciliation.requireInserted(affected);
        List<BankStatementLine> lines = new ArrayList<>();
        if (reconciliation.statementLines() != null) {
            int lineNo = 1;
            for (BankStatementLine line : reconciliation.statementLines()) {
                BankStatementRowPersistenceRow statementRow = BankStatementRowPersistenceRow.fromLine(
                    reconciliationId, lineNo++, line);
                if (statementRow.id() != null) throw invalid();
                var generatedLine = new GeneratedId();
                BusinessTableAccess statementInsert = BusinessTableAccess.insert("bank_statement_row");
                scope.beforeSql();
                FundBusinessScope.requireForSql(scope, statementInsert);
                int inserted = insertStatementRow(scope, statementInsert, statementRow, generatedLine);
                scope.afterSql();
                long lineId = generatedLine.requireInserted(inserted);
                lines.add(new BankStatementLine(lineId, line.transactionDate(), line.summary(), line.incomeAmount(),
                    line.expenseAmount(), line.balance(), line.bankSerialNo(), line.matchedTransactionNo()));
            }
        }
        return row.withId(reconciliationId).toReconciliation(scope.getTenantCode(), lines, null);
    }

    default Optional<BankReconciliation> find(FundBusinessScope scope, long reconciliationId,
        boolean includeAdjustment) {
        requireScope(scope);
        if (reconciliationId <= 0) throw invalid();
        BusinessTableAccess parentAccess = BusinessTableAccess.select("bank_reconciliation");
        scope.beforeSql();
        FundBusinessScope.requireForSql(scope, parentAccess);
        BankReconciliationPersistenceRow parent = selectRawReconciliation(scope, parentAccess, reconciliationId);
        scope.afterSql();
        if (parent == null) return Optional.empty();
        parent.checked();
        if (parent.id() == null || parent.id() != reconciliationId) throw invalid();
        BusinessTableAccess lineAccess = BusinessTableAccess.select("bank_statement_row");
        scope.beforeSql();
        FundBusinessScope.requireForSql(scope, lineAccess);
        List<BankStatementRowPersistenceRow> rawLines = selectRawStatementRows(scope, lineAccess, reconciliationId);
        scope.afterSql();
        if (rawLines == null) throw invalid();
        List<BankStatementLine> lines = new ArrayList<>(rawLines.size());
        int expectedLineNo = 1;
        for (BankStatementRowPersistenceRow line : rawLines) {
            line.checked();
            if (line.reconciliationId() != reconciliationId || line.lineNo() != expectedLineNo++) throw invalid();
            lines.add(line.toLine());
        }
        BankBalanceAdjustment adjustment = null;
        if (includeAdjustment) {
            BusinessTableAccess adjustmentAccess = BusinessTableAccess.select("bank_balance_adjustment");
            scope.beforeSql();
            FundBusinessScope.requireForSql(scope, adjustmentAccess);
            BankBalanceAdjustmentPersistenceRow raw = selectRawAdjustment(scope, adjustmentAccess, reconciliationId);
            scope.afterSql();
            if (raw != null) {
                raw.checked();
                if (raw.reconciliationId() != reconciliationId) throw invalid();
                adjustment = raw.toAdjustment();
            }
        }
        return Optional.of(parent.toReconciliation(scope.getTenantCode(), lines, adjustment));
    }

    default List<BankReconciliation> findAll(FundBusinessScope scope, boolean includeAdjustment) {
        requireScope(scope);
        BusinessTableAccess parentAccess = BusinessTableAccess.select("bank_reconciliation");
        scope.beforeSql();
        FundBusinessScope.requireForSql(scope, parentAccess);
        List<BankReconciliationPersistenceRow> rows = selectRawReconciliations(scope, parentAccess);
        scope.afterSql();
        if (rows == null) throw invalid();
        Map<Long, BankReconciliationPersistenceRow> parents = new HashMap<>();
        for (BankReconciliationPersistenceRow parent : rows) {
            parent.checked();
            if (parent.id() == null || parent.id() <= 0 || parents.put(parent.id(), parent) != null) throw invalid();
        }
        BusinessTableAccess lineAccess = BusinessTableAccess.select("bank_statement_row");
        scope.beforeSql();
        FundBusinessScope.requireForSql(scope, lineAccess);
        List<BankStatementRowPersistenceRow> rawLines = selectRawAllStatementRows(scope, lineAccess);
        scope.afterSql();
        if (rawLines == null) throw invalid();
        Map<Long, List<BankStatementRowPersistenceRow>> linesByParent = new HashMap<>();
        for (BankStatementRowPersistenceRow line : rawLines) {
            line.checked();
            if (!parents.containsKey(line.reconciliationId())) throw invalid();
            linesByParent.computeIfAbsent(line.reconciliationId(), ignored -> new ArrayList<>()).add(line);
        }
        Map<Long, BankBalanceAdjustmentPersistenceRow> adjustments = new HashMap<>();
        if (includeAdjustment) {
            BusinessTableAccess adjustmentAccess = BusinessTableAccess.select("bank_balance_adjustment");
            scope.beforeSql();
            FundBusinessScope.requireForSql(scope, adjustmentAccess);
            List<BankBalanceAdjustmentPersistenceRow> rawAdjustments = selectRawAdjustments(scope, adjustmentAccess);
            scope.afterSql();
            if (rawAdjustments == null) throw invalid();
            for (BankBalanceAdjustmentPersistenceRow adjustment : rawAdjustments) {
                adjustment.checked();
                if (!parents.containsKey(adjustment.reconciliationId())
                    || adjustments.put(adjustment.reconciliationId(), adjustment) != null) throw invalid();
            }
        }
        List<BankReconciliation> reconciliations = new ArrayList<>(parents.size());
        for (BankReconciliationPersistenceRow parent : rows) {
            long id = parent.id();
            List<BankStatementRowPersistenceRow> rawParentLines = linesByParent.getOrDefault(id, List.of());
            List<BankStatementLine> lines = new ArrayList<>(rawParentLines.size());
            int expectedLineNo = 1;
            for (BankStatementRowPersistenceRow line : rawParentLines) {
                if (line.lineNo() != expectedLineNo++) throw invalid();
                lines.add(line.toLine());
            }
            BankBalanceAdjustmentPersistenceRow rawAdjustment = adjustments.get(id);
            BankBalanceAdjustment adjustment = rawAdjustment == null ? null : rawAdjustment.toAdjustment();
            reconciliations.add(parent.toReconciliation(scope.getTenantCode(), lines, adjustment));
        }
        return List.copyOf(reconciliations);
    }

    default Set<String> findMatchedTransactionNumbers(FundBusinessScope scope, String accountCode) {
        requireScope(scope);
        byte[] accountCodeBytes = FundCodeBytes.encode(accountCode, 256);
        if (accountCodeBytes == null) throw invalid();
        BusinessTableAccess parentAccess = BusinessTableAccess.select("bank_reconciliation");
        BusinessTableAccess lineAccess = BusinessTableAccess.select("bank_statement_row");
        scope.beforeSql();
        FundBusinessScope.requireForSql(scope, parentAccess, lineAccess);
        List<MatchedTransactionNoPersistenceRow> rows = selectRawMatchedTransactionNumbers(
            scope, parentAccess, lineAccess, accountCodeBytes);
        scope.afterSql();
        if (rows == null) throw invalid();
        return rows.stream().map(MatchedTransactionNoPersistenceRow::checked)
            .map(MatchedTransactionNoPersistenceRow::transactionNo).collect(Collectors.toUnmodifiableSet());
    }

    default int updateMatch(FundBusinessScope scope, long reconciliationId, long statementLineId,
        String currentTransactionNo, String transactionNo) {
        requireScope(scope);
        if (reconciliationId <= 0 || statementLineId <= 0 || transactionNo == null || transactionNo.isBlank()) throw invalid();
        byte[] matched = FundCodeBytes.encode(transactionNo, 256);
        byte[] current = FundCodeBytes.encode(currentTransactionNo, 256);
        BusinessTableAccess access = BusinessTableAccess.update("bank_statement_row");
        scope.beforeSql();
        FundBusinessScope.requireForSql(scope, access);
        int affected = updateStatementRowMatch(scope, access, reconciliationId, statementLineId, current, matched);
        scope.afterSql();
        if (affected < 0 || affected > 1) throw invalid();
        return affected;
    }

    default void complete(FundBusinessScope scope, long reconciliationId, BankBalanceAdjustment adjustment) {
        requireScope(scope);
        if (reconciliationId <= 0 || adjustment == null || adjustment.reconciliationId() != reconciliationId) throw invalid();
        BusinessTableAccess reconciliationSelect = BusinessTableAccess.select("bank_reconciliation");
        scope.beforeSql();
        FundBusinessScope.requireForSql(scope, reconciliationSelect);
        BankReconciliationPersistenceRow existingReconciliation = selectRawReconciliation(
            scope, reconciliationSelect, reconciliationId);
        scope.afterSql();
        if (existingReconciliation == null || existingReconciliation.checked().id() != reconciliationId) throw invalid();
        BusinessTableAccess reconciliationAccess = BusinessTableAccess.update("bank_reconciliation");
        scope.beforeSql();
        FundBusinessScope.requireForSql(scope, reconciliationAccess);
        int updated = markCompleted(scope, reconciliationAccess, reconciliationId);
        scope.afterSql();
        if (updated != 1) throw invalid();
        BankBalanceAdjustmentPersistenceRow row = BankBalanceAdjustmentPersistenceRow.fromAdjustment(adjustment);
        BusinessTableAccess adjustmentSelect = BusinessTableAccess.select("bank_balance_adjustment");
        scope.beforeSql();
        FundBusinessScope.requireForSql(scope, adjustmentSelect);
        BankBalanceAdjustmentPersistenceRow existing = selectRawAdjustment(scope, adjustmentSelect, reconciliationId);
        scope.afterSql();
        if (existing != null) {
            existing.checked();
            if (existing.reconciliationId() != reconciliationId) throw invalid();
        }
        BusinessTableAccess adjustmentUpdate = BusinessTableAccess.update("bank_balance_adjustment");
        if (existing == null) {
            BusinessTableAccess adjustmentInsert = BusinessTableAccess.insert("bank_balance_adjustment");
            scope.beforeSql();
            FundBusinessScope.requireForSql(scope, adjustmentInsert);
            int inserted = insertAdjustment(scope, adjustmentInsert, row);
            scope.afterSql();
            if (inserted != 1) throw invalid();
        } else {
            scope.beforeSql();
            FundBusinessScope.requireForSql(scope, adjustmentUpdate);
            int changed = updateAdjustment(scope, adjustmentUpdate, row);
            scope.afterSql();
            if (changed < 0 || changed > 1) throw invalid();
        }
    }

    final class GeneratedId {
        public Long id;

        private long requireInserted(int affected) {
            if (affected != 1 || id == null || id <= 0) throw invalid();
            return id;
        }
    }

    private static void requireScope(FundBusinessScope scope) {
        if (scope == null) throw invalid();
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("企业银行对账SQL访问不符合身份或完整性约束");
    }
}
