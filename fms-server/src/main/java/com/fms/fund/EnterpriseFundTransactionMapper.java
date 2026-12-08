package com.fms.fund;

import com.fms.tenant.TenantTableRouteService.FundBusinessScope;
import com.fms.tenant.TenantTableRouteService.BusinessTableAccess;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Delete;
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

/** 企业资金流水固定表Mapper；维度事实只由流水维度子表保存。 */
@Mapper
interface EnterpriseFundTransactionMapper {
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT id, transaction_no AS transactionNoBytes, accounting_year AS year,
          accounting_month AS month, transaction_date AS transactionDate, business_type AS businessType,
          account_code AS accountCodeBytes, account_name AS accountName,
          from_account_code AS fromAccountCodeBytes, from_account_name AS fromAccountName,
          to_account_code AS toAccountCodeBytes, to_account_name AS toAccountName,
          settlement_method_code AS settlementMethodCodeBytes, settlement_method_name AS settlementMethodName,
          amount, settlement_no AS settlementNo, summary, counterparty, remark,
          voucher_internal_no AS voucherInternalNo, status,
          created_at AS createdAtText, updated_at AS updatedAtText
        FROM `${scope.getTable(access)}`
        ORDER BY id
        """)
    @Results(id = "fundTransactionFacts")
    @ConstructorArgs({
        @Arg(name = "id", column = "id", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(name = "transactionNoBytes", column = "transactionNoBytes", javaType = byte[].class, jdbcType = JdbcType.VARBINARY, typeHandler = ByteArrayTypeHandler.class),
        @Arg(name = "year", column = "year", javaType = Integer.class, jdbcType = JdbcType.INTEGER, typeHandler = IntegerTypeHandler.class),
        @Arg(name = "month", column = "month", javaType = Integer.class, jdbcType = JdbcType.INTEGER, typeHandler = IntegerTypeHandler.class),
        @Arg(name = "transactionDate", column = "transactionDate", javaType = java.time.LocalDate.class, jdbcType = JdbcType.DATE, typeHandler = LocalDateTypeHandler.class),
        @Arg(name = "businessType", column = "businessType", javaType = String.class, jdbcType = JdbcType.VARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(name = "accountCodeBytes", column = "accountCodeBytes", javaType = byte[].class, jdbcType = JdbcType.VARBINARY, typeHandler = ByteArrayTypeHandler.class),
        @Arg(name = "accountName", column = "accountName", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(name = "fromAccountCodeBytes", column = "fromAccountCodeBytes", javaType = byte[].class, jdbcType = JdbcType.VARBINARY, typeHandler = ByteArrayTypeHandler.class),
        @Arg(name = "fromAccountName", column = "fromAccountName", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(name = "toAccountCodeBytes", column = "toAccountCodeBytes", javaType = byte[].class, jdbcType = JdbcType.VARBINARY, typeHandler = ByteArrayTypeHandler.class),
        @Arg(name = "toAccountName", column = "toAccountName", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(name = "settlementMethodCodeBytes", column = "settlementMethodCodeBytes", javaType = byte[].class, jdbcType = JdbcType.VARBINARY, typeHandler = ByteArrayTypeHandler.class),
        @Arg(name = "settlementMethodName", column = "settlementMethodName", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(name = "amount", column = "amount", javaType = java.math.BigDecimal.class, jdbcType = JdbcType.DECIMAL, typeHandler = BigDecimalTypeHandler.class),
        @Arg(name = "settlementNo", column = "settlementNo", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(name = "summary", column = "summary", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(name = "counterparty", column = "counterparty", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(name = "remark", column = "remark", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(name = "voucherInternalNo", column = "voucherInternalNo", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(name = "status", column = "status", javaType = String.class, jdbcType = JdbcType.VARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(name = "createdAtText", column = "createdAtText", javaType = String.class, jdbcType = JdbcType.VARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(name = "updatedAtText", column = "updatedAtText", javaType = String.class, jdbcType = JdbcType.VARCHAR, typeHandler = StringTypeHandler.class)
    })
    List<FundTransactionPersistenceRow> selectRawTransactions(@Param("scope") FundBusinessScope scope,
        @Param("access") BusinessTableAccess access);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT id, transaction_no AS transactionNoBytes, accounting_year AS year,
          accounting_month AS month, transaction_date AS transactionDate, business_type AS businessType,
          account_code AS accountCodeBytes, account_name AS accountName,
          from_account_code AS fromAccountCodeBytes, from_account_name AS fromAccountName,
          to_account_code AS toAccountCodeBytes, to_account_name AS toAccountName,
          settlement_method_code AS settlementMethodCodeBytes, settlement_method_name AS settlementMethodName,
          amount, settlement_no AS settlementNo, summary, counterparty, remark,
          voucher_internal_no AS voucherInternalNo, status,
          created_at AS createdAtText, updated_at AS updatedAtText
        FROM `${scope.getTable(access)}`
        WHERE accounting_year=#{year,jdbcType=INTEGER} AND accounting_month=#{month,jdbcType=INTEGER}
          AND (account_code=#{accountCodeBytes,jdbcType=VARBINARY}
            OR from_account_code=#{accountCodeBytes,jdbcType=VARBINARY}
            OR to_account_code=#{accountCodeBytes,jdbcType=VARBINARY})
        ORDER BY id
        FOR UPDATE
        """)
    @ResultMap("fundTransactionFacts")
    List<FundTransactionPersistenceRow> selectRawTransactionsForReconciliation(
        @Param("scope") FundBusinessScope scope, @Param("access") BusinessTableAccess access,
        @Param("year") int year, @Param("month") int month,
        @Param("accountCodeBytes") byte[] accountCodeBytes);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT id, transaction_no AS transactionNoBytes, accounting_year AS year,
          accounting_month AS month, transaction_date AS transactionDate, business_type AS businessType,
          account_code AS accountCodeBytes, account_name AS accountName,
          from_account_code AS fromAccountCodeBytes, from_account_name AS fromAccountName,
          to_account_code AS toAccountCodeBytes, to_account_name AS toAccountName,
          settlement_method_code AS settlementMethodCodeBytes, settlement_method_name AS settlementMethodName,
          amount, settlement_no AS settlementNo, summary, counterparty, remark,
          voucher_internal_no AS voucherInternalNo, status,
          created_at AS createdAtText, updated_at AS updatedAtText
        FROM `${scope.getTable(access)}`
        WHERE transaction_no=#{transactionNoBytes,jdbcType=VARBINARY}
        """)
    @ResultMap("fundTransactionFacts")
    FundTransactionPersistenceRow selectRawTransaction(@Param("scope") FundBusinessScope scope,
        @Param("access") BusinessTableAccess access,
        @Param("transactionNoBytes") byte[] transactionNoBytes);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT id, transaction_no AS transactionNoBytes, accounting_year AS year,
          accounting_month AS month, transaction_date AS transactionDate, business_type AS businessType,
          account_code AS accountCodeBytes, account_name AS accountName,
          from_account_code AS fromAccountCodeBytes, from_account_name AS fromAccountName,
          to_account_code AS toAccountCodeBytes, to_account_name AS toAccountName,
          settlement_method_code AS settlementMethodCodeBytes, settlement_method_name AS settlementMethodName,
          amount, settlement_no AS settlementNo, summary, counterparty, remark,
          voucher_internal_no AS voucherInternalNo, status,
          created_at AS createdAtText, updated_at AS updatedAtText
        FROM `${scope.getTable(access)}`
        WHERE transaction_no=#{transactionNoBytes,jdbcType=VARBINARY}
        FOR UPDATE
        """)
    @ResultMap("fundTransactionFacts")
    FundTransactionPersistenceRow selectRawTransactionForUpdate(@Param("scope") FundBusinessScope scope,
        @Param("access") BusinessTableAccess access, @Param("transactionNoBytes") byte[] transactionNoBytes);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        INSERT INTO `${scope.getTable(access)}`
          (transaction_no, accounting_year, accounting_month, transaction_date, business_type,
           account_code, account_name, from_account_code, from_account_name, to_account_code, to_account_name,
           settlement_method_code, settlement_method_name, amount, settlement_no, summary, counterparty,
           remark, voucher_internal_no, status, created_at, updated_at)
        VALUES
          (#{row.transactionNoBytes,jdbcType=VARBINARY}, #{row.year,jdbcType=INTEGER},
           #{row.month,jdbcType=INTEGER}, #{row.transactionDate,jdbcType=DATE},
           #{row.businessType,jdbcType=VARCHAR}, #{row.accountCodeBytes,jdbcType=VARBINARY},
           #{row.accountName,jdbcType=LONGVARCHAR}, #{row.fromAccountCodeBytes,jdbcType=VARBINARY},
           #{row.fromAccountName,jdbcType=LONGVARCHAR}, #{row.toAccountCodeBytes,jdbcType=VARBINARY},
           #{row.toAccountName,jdbcType=LONGVARCHAR}, #{row.settlementMethodCodeBytes,jdbcType=VARBINARY},
           #{row.settlementMethodName,jdbcType=LONGVARCHAR}, #{row.amount,jdbcType=DECIMAL},
           #{row.settlementNo,jdbcType=LONGVARCHAR}, #{row.summary,jdbcType=LONGVARCHAR},
           #{row.counterparty,jdbcType=LONGVARCHAR}, #{row.remark,jdbcType=LONGVARCHAR},
           #{row.voucherInternalNo,jdbcType=LONGVARCHAR}, #{row.status,jdbcType=VARCHAR},
           #{row.createdAtText,jdbcType=VARCHAR}, #{row.updatedAtText,jdbcType=VARCHAR})
        """)
    int insertTransaction(@Param("scope") FundBusinessScope scope, @Param("access") BusinessTableAccess access,
        @Param("row") FundTransactionPersistenceRow row);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Update("""
        UPDATE `${scope.getTable(access)}`
        SET accounting_year=#{row.year,jdbcType=INTEGER}, accounting_month=#{row.month,jdbcType=INTEGER},
            transaction_date=#{row.transactionDate,jdbcType=DATE}, business_type=#{row.businessType,jdbcType=VARCHAR},
            account_code=#{row.accountCodeBytes,jdbcType=VARBINARY}, account_name=#{row.accountName,jdbcType=LONGVARCHAR},
            from_account_code=#{row.fromAccountCodeBytes,jdbcType=VARBINARY}, from_account_name=#{row.fromAccountName,jdbcType=LONGVARCHAR},
            to_account_code=#{row.toAccountCodeBytes,jdbcType=VARBINARY}, to_account_name=#{row.toAccountName,jdbcType=LONGVARCHAR},
            settlement_method_code=#{row.settlementMethodCodeBytes,jdbcType=VARBINARY}, settlement_method_name=#{row.settlementMethodName,jdbcType=LONGVARCHAR},
            amount=#{row.amount,jdbcType=DECIMAL}, settlement_no=#{row.settlementNo,jdbcType=LONGVARCHAR},
            summary=#{row.summary,jdbcType=LONGVARCHAR}, counterparty=#{row.counterparty,jdbcType=LONGVARCHAR},
            remark=#{row.remark,jdbcType=LONGVARCHAR}, voucher_internal_no=#{row.voucherInternalNo,jdbcType=LONGVARCHAR},
            status=#{row.status,jdbcType=VARCHAR}, created_at=#{row.createdAtText,jdbcType=VARCHAR},
            updated_at=#{row.updatedAtText,jdbcType=VARCHAR}
        WHERE id=#{row.id,jdbcType=BIGINT} AND transaction_no=#{row.transactionNoBytes,jdbcType=VARBINARY}
        """)
    int updateTransaction(@Param("scope") FundBusinessScope scope, @Param("access") BusinessTableAccess access,
        @Param("row") FundTransactionPersistenceRow row);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Update("""
        UPDATE `${scope.getTable(access)}`
        SET transaction_no=#{transactionNoBytes,jdbcType=VARBINARY}
        WHERE id=LAST_INSERT_ID() AND transaction_no IS NULL
        """)
    int updateLastInsertedTransactionNumber(@Param("scope") FundBusinessScope scope,
        @Param("access") BusinessTableAccess access, @Param("transactionNoBytes") byte[] transactionNoBytes);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Delete("""
        DELETE FROM `${scope.getTable(access)}`
        WHERE id=#{id,jdbcType=BIGINT} AND transaction_no=#{transactionNoBytes,jdbcType=VARBINARY}
        """)
    int deleteTransaction(@Param("scope") FundBusinessScope scope, @Param("access") BusinessTableAccess access,
        @Param("id") long id,
        @Param("transactionNoBytes") byte[] transactionNoBytes);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("SELECT LAST_INSERT_ID()")
    Long selectLastInsertId(@Param("scope") FundBusinessScope scope, @Param("access") BusinessTableAccess access);

    default List<FundTransactionPersistenceRow> findTransactions(FundBusinessScope scope) {
        requireScope(scope);
        BusinessTableAccess access = BusinessTableAccess.select("fund_transaction");
        scope.beforeSql();
        FundBusinessScope.requireForSql(scope, access);
        List<FundTransactionPersistenceRow> rows = selectRawTransactions(scope, access);
        scope.afterSql();
        if (rows == null) throw invalid();
        return rows.stream().map(FundTransactionPersistenceRow::checked).toList();
    }

    default Optional<FundTransactionPersistenceRow> findTransaction(FundBusinessScope scope, String transactionNo) {
        requireScope(scope);
        byte[] code = FundTransactionPersistenceRow.encodeTransactionNo(transactionNo);
        if (code == null) throw invalid();
        BusinessTableAccess access = BusinessTableAccess.select("fund_transaction");
        scope.beforeSql();
        FundBusinessScope.requireForSql(scope, access);
        FundTransactionPersistenceRow row = selectRawTransaction(scope, access, code);
        scope.afterSql();
        if (row == null) return Optional.empty();
        row.checked();
        if (!Arrays.equals(code, row.transactionNoBytes())) throw invalid();
        return Optional.of(row);
    }

    default List<FundTransactionPersistenceRow> findTransactionsForReconciliation(FundBusinessScope scope,
        int year, int month, String accountCode) {
        requireScope(scope);
        byte[] code = FundAccountPersistenceRow.encodeAccountCode(accountCode);
        if (year <= 0 || month < 1 || month > 12 || code == null) throw invalid();
        BusinessTableAccess access = BusinessTableAccess.select("fund_transaction");
        scope.beforeSql();
        FundBusinessScope.requireForSql(scope, access);
        List<FundTransactionPersistenceRow> rows = selectRawTransactionsForReconciliation(
            scope, access, year, month, code);
        scope.afterSql();
        if (rows == null) throw invalid();
        return rows.stream().map(FundTransactionPersistenceRow::checked).toList();
    }

    default Optional<FundTransactionPersistenceRow> findTransactionForUpdate(FundBusinessScope scope,
        String transactionNo) {
        requireScope(scope);
        byte[] code = FundTransactionPersistenceRow.encodeTransactionNo(transactionNo);
        if (code == null) throw invalid();
        BusinessTableAccess access = BusinessTableAccess.select("fund_transaction");
        scope.beforeSql();
        FundBusinessScope.requireForSql(scope, access);
        FundTransactionPersistenceRow row = selectRawTransactionForUpdate(scope, access, code);
        scope.afterSql();
        if (row == null) return Optional.empty();
        row.checked();
        if (!Arrays.equals(code, row.transactionNoBytes())) throw invalid();
        return Optional.of(row);
    }

    default FundTransactionPersistenceRow save(FundBusinessScope scope, FundTransactionPersistenceRow row) {
        requireScope(scope);
        if (row == null) throw invalid();
        row.checked();
        if (row.id() == null) {
            try {
                FundTransactionPersistenceRow insertRow = row.withTransactionNo(null);
                BusinessTableAccess insertAccess = BusinessTableAccess.insert("fund_transaction");
                scope.beforeSql();
                FundBusinessScope.requireForSql(scope, insertAccess);
                int affected = insertTransaction(scope, insertAccess, insertRow);
                scope.afterSql();
                if (affected != 1) throw invalid();
                scope.beforeSql();
                BusinessTableAccess selectAccess = BusinessTableAccess.select("fund_transaction");
                FundBusinessScope.requireForSql(scope, selectAccess);
                Long id = selectLastInsertId(scope, selectAccess);
                scope.afterSql();
                if (id == null || id <= 0) throw invalid();
                String transactionNo = transactionNo(insertRow, id);
                BusinessTableAccess updateAccess = BusinessTableAccess.update("fund_transaction");
                scope.beforeSql();
                FundBusinessScope.requireForSql(scope, updateAccess);
                int numbered = updateLastInsertedTransactionNumber(scope, updateAccess,
                    FundTransactionPersistenceRow.encodeTransactionNo(transactionNo));
                scope.afterSql();
                if (numbered != 1) throw invalid();
                return insertRow.withId(id).withTransactionNo(transactionNo);
            } catch (IllegalStateException exception) {
                throw exception;
            } catch (RuntimeException exception) {
                throw new IllegalStateException("企业资金流水插入或交易号落库失败", exception);
            }
        }
        BusinessTableAccess access = BusinessTableAccess.update("fund_transaction");
        scope.beforeSql();
        FundBusinessScope.requireForTransactionUpdateSql(scope);
        int affected = updateTransaction(scope, access, row);
        scope.afterSql();
        if (affected != 1) throw invalid();
        return row;
    }

    default int delete(FundBusinessScope scope, long id, String transactionNo) {
        requireScope(scope);
        byte[] code = FundTransactionPersistenceRow.encodeTransactionNo(transactionNo);
        if (id <= 0 || code == null) throw invalid();
        BusinessTableAccess access = BusinessTableAccess.delete("fund_transaction");
        scope.beforeSql();
        FundBusinessScope.requireForSql(scope, access);
        int affected = deleteTransaction(scope, access, id, code);
        scope.afterSql();
        if (affected > 1) throw invalid();
        return affected;
    }

    private static void requireScope(FundBusinessScope scope) {
        if (scope == null) throw invalid();
    }

    private static String transactionNo(FundTransactionPersistenceRow row, long id) {
        if (id <= 0) throw invalid();
        return "FTR-" + row.year() + String.format(Locale.ROOT, "%02d", row.month()) + "-"
            + String.format(Locale.ROOT, "%04d", id);
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("企业资金流水SQL访问不符合身份或完整性约束");
    }
}
