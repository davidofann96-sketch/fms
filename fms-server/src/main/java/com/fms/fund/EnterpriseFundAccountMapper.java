package com.fms.fund;

import com.fms.common.exception.BusinessException;
import com.fms.tenant.TenantTableRouteService.FundBusinessScope;
import com.fms.tenant.TenantTableRouteService.BusinessTableAccess;
import java.util.Arrays;
import java.util.List;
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
import org.apache.ibatis.type.LongTypeHandler;
import org.apache.ibatis.type.StringTypeHandler;
import org.springframework.http.HttpStatus;

/** 企业资金账户固定表Mapper；表名只从已认领的企业动作能力取得。 */
@Mapper
interface EnterpriseFundAccountMapper {
    String MASKED_ACCOUNT_NO = """
        CASE WHEN NOT #{legacyNumbers,jdbcType=BOOLEAN} OR account_type!=0x42414E4B THEN NULL
             WHEN bank_account_no IS NULL OR CHAR_LENGTH(TRIM(CONVERT(bank_account_no USING utf8mb4))) = 0 THEN NULL
             WHEN 4 >= CHAR_LENGTH(CONVERT(bank_account_no USING utf8mb4)) THEN '****'
             ELSE CONCAT('****', RIGHT(CONVERT(bank_account_no USING utf8mb4), 4)) END
        """;
    String MASTER_PREFIX = """
        SELECT CAST(id AS CHAR) AS accountId, #{scope.tenantCode,jdbcType=VARCHAR} AS tenantCode,
          CONVERT(account_code USING utf8mb4) AS accountCode, account_name AS accountName,
          CONVERT(account_type USING utf8mb4) AS accountType,
          CASE account_type WHEN 'BANK' THEN '银行账户' WHEN 'CASH' THEN '现金账户' END AS accountTypeName,
          CONVERT(subject_code USING utf8mb4) AS subjectCode, subject_name AS subjectName,
          bank_name AS bankName, branch_info AS branchInfo,
        """;
    String MASTER_SUFFIX = """
          AS maskedAccountNo, NULL AS bankAccountNo, CONVERT(currency_code USING utf8mb4) AS currencyCode,
          CASE currency_code WHEN 'CNY' THEN '人民币' ELSE CONVERT(currency_code USING utf8mb4) END AS currencyName,
          enabled, updated_at AS updatedAt, CAST(revision AS CHAR) AS version
        FROM `${scope.getTable(access)}`
        """;
    String MASTER_COLUMNS = MASTER_PREFIX + MASKED_ACCOUNT_NO + MASTER_SUFFIX;
    // Match literal text against the public projection, including only the visible part of a bank number.
    String MASTER_FILTER = """
        WHERE (#{enabled,jdbcType=BOOLEAN} IS NULL OR enabled=#{enabled,jdbcType=BOOLEAN})
          AND (#{keyword,jdbcType=VARCHAR} = '' OR LOCATE(#{keyword,jdbcType=VARCHAR}, account_name) > 0
            OR LOCATE(#{keyword,jdbcType=VARCHAR}, CONVERT(account_code USING utf8mb4)) > 0
            OR LOCATE(#{keyword,jdbcType=VARCHAR},
        """ + MASKED_ACCOUNT_NO + ") > 0)";

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("SELECT COUNT(*) FROM `${scope.getTable(access)}` " + MASTER_FILTER)
    long selectMasterCount(@Param("scope") FundBusinessScope scope, @Param("access") BusinessTableAccess access,
        @Param("keyword") String keyword, @Param("enabled") Boolean enabled, @Param("legacyNumbers") boolean legacyNumbers);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select(MASTER_COLUMNS + MASTER_FILTER + " ORDER BY id LIMIT #{limit} OFFSET #{offset}")
    List<BankAccountReadResponse> selectMasterPage(@Param("scope") FundBusinessScope scope,
        @Param("access") BusinessTableAccess access, @Param("keyword") String keyword, @Param("enabled") Boolean enabled,
        @Param("limit") int limit, @Param("offset") long offset, @Param("legacyNumbers") boolean legacyNumbers);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select(MASTER_COLUMNS + " WHERE id=#{id,jdbcType=BIGINT}")
    BankAccountReadResponse selectMasterById(@Param("scope") FundBusinessScope scope,
        @Param("access") BusinessTableAccess access, @Param("id") long id, @Param("legacyNumbers") boolean legacyNumbers);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("<script>" + MASTER_COLUMNS + " WHERE id IN "
        + "<foreach collection='ids' item='id' open='(' close=')' separator=','>#{id,jdbcType=BIGINT}</foreach> ORDER BY id</script>")
    List<BankAccountReadResponse> selectMasterByIds(@Param("scope") FundBusinessScope scope,
        @Param("access") BusinessTableAccess access, @Param("ids") List<Long> ids, @Param("legacyNumbers") boolean legacyNumbers);

    default BankAccountReadResponse.Page readMasterPage(FundBusinessScope scope, int page, int pageSize,
        String keyword, Boolean enabled, boolean legacyNumbers) {
        BusinessTableAccess access = BusinessTableAccess.select("fund_account");
        scope.beforeSql();
        FundBusinessScope.requireForSql(scope, access);
        long total = selectMasterCount(scope, access, keyword, enabled, legacyNumbers);
        scope.afterSql();
        long offset = (long) (page - 1) * pageSize;
        if (offset >= total) return new BankAccountReadResponse.Page(page, pageSize, total, List.of());
        scope.beforeSql();
        FundBusinessScope.requireForSql(scope, access);
        var records = selectMasterPage(scope, access, keyword, enabled, pageSize, offset, legacyNumbers);
        scope.afterSql();
        return new BankAccountReadResponse.Page(page, pageSize, total, List.copyOf(records));
    }

    default Optional<BankAccountReadResponse> readMasterById(FundBusinessScope scope, long id, boolean legacyNumbers) {
        BusinessTableAccess access = BusinessTableAccess.select("fund_account");
        scope.beforeSql();
        FundBusinessScope.requireForSql(scope, access);
        var record = selectMasterById(scope, access, id, legacyNumbers);
        scope.afterSql();
        return Optional.ofNullable(record);
    }

    default List<BankAccountReadResponse> readMasterByIds(FundBusinessScope scope, List<Long> ids, boolean legacyNumbers) {
        if (ids.isEmpty()) return List.of();
        BusinessTableAccess access = BusinessTableAccess.select("fund_account");
        scope.beforeSql();
        FundBusinessScope.requireForSql(scope, access);
        var records = selectMasterByIds(scope, access, ids, legacyNumbers);
        scope.afterSql();
        return records;
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT id, account_code AS accountCodeBytes, account_name AS accountName,
          account_type AS accountTypeBytes, subject_code AS subjectCodeBytes, subject_name AS subjectName,
          bank_name AS bankName, NULL AS bankAccountNoBytes, branch_info AS branchInfo,
          currency_code AS currencyCodeBytes, enabled, current_balance AS currentBalance,
          created_at AS createdAtText, updated_at AS updatedAtText, revision
        FROM `${scope.getTable(access)}`
        ORDER BY id
        """)
    @Results(id = "fundAccountFacts")
    @ConstructorArgs({
        @Arg(name = "id", column = "id", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class),
        @Arg(name = "accountCodeBytes", column = "accountCodeBytes", javaType = byte[].class, jdbcType = JdbcType.VARBINARY, typeHandler = ByteArrayTypeHandler.class),
        @Arg(name = "accountName", column = "accountName", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(name = "accountTypeBytes", column = "accountTypeBytes", javaType = byte[].class, jdbcType = JdbcType.VARBINARY, typeHandler = ByteArrayTypeHandler.class),
        @Arg(name = "subjectCodeBytes", column = "subjectCodeBytes", javaType = byte[].class, jdbcType = JdbcType.VARBINARY, typeHandler = ByteArrayTypeHandler.class),
        @Arg(name = "subjectName", column = "subjectName", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(name = "bankName", column = "bankName", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(name = "bankAccountNoBytes", column = "bankAccountNoBytes", javaType = byte[].class, jdbcType = JdbcType.VARBINARY, typeHandler = ByteArrayTypeHandler.class),
        @Arg(name = "branchInfo", column = "branchInfo", javaType = String.class, jdbcType = JdbcType.LONGVARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(name = "currencyCodeBytes", column = "currencyCodeBytes", javaType = byte[].class, jdbcType = JdbcType.VARBINARY, typeHandler = ByteArrayTypeHandler.class),
        @Arg(name = "enabled", column = "enabled", javaType = Integer.class, jdbcType = JdbcType.TINYINT, typeHandler = IntegerTypeHandler.class),
        @Arg(name = "currentBalance", column = "currentBalance", javaType = java.math.BigDecimal.class, jdbcType = JdbcType.DECIMAL, typeHandler = BigDecimalTypeHandler.class),
        @Arg(name = "createdAtText", column = "createdAtText", javaType = String.class, jdbcType = JdbcType.VARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(name = "updatedAtText", column = "updatedAtText", javaType = String.class, jdbcType = JdbcType.VARCHAR, typeHandler = StringTypeHandler.class),
        @Arg(name = "revision", column = "revision", javaType = Long.class, jdbcType = JdbcType.BIGINT, typeHandler = LongTypeHandler.class)
    })
    List<FundAccountPersistenceRow> selectRawAccounts(@Param("scope") FundBusinessScope scope,
        @Param("access") BusinessTableAccess access);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT id, account_code AS accountCodeBytes, account_name AS accountName,
          account_type AS accountTypeBytes, subject_code AS subjectCodeBytes, subject_name AS subjectName,
          bank_name AS bankName, NULL AS bankAccountNoBytes, branch_info AS branchInfo,
          currency_code AS currencyCodeBytes, enabled, current_balance AS currentBalance,
          created_at AS createdAtText, updated_at AS updatedAtText, revision
        FROM `${scope.getTable(access)}`
        WHERE account_code=#{accountCodeBytes,jdbcType=VARBINARY}
        """)
    @ResultMap("fundAccountFacts")
    FundAccountPersistenceRow selectRawAccount(@Param("scope") FundBusinessScope scope,
        @Param("access") BusinessTableAccess access,
        @Param("accountCodeBytes") byte[] accountCodeBytes);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT id, account_code AS accountCodeBytes, account_name AS accountName,
          account_type AS accountTypeBytes, subject_code AS subjectCodeBytes, subject_name AS subjectName,
          bank_name AS bankName, NULL AS bankAccountNoBytes, branch_info AS branchInfo,
          currency_code AS currencyCodeBytes, enabled, current_balance AS currentBalance,
          created_at AS createdAtText, updated_at AS updatedAtText, revision
        FROM `${scope.getTable(access)}`
        WHERE id=#{id,jdbcType=BIGINT}
        """)
    @ResultMap("fundAccountFacts")
    FundAccountPersistenceRow selectRawAccountById(@Param("scope") FundBusinessScope scope,
        @Param("access") BusinessTableAccess access, @Param("id") long id);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Insert("""
        INSERT INTO `${scope.getTable(access)}`
          (account_code, account_name, account_type, subject_code, subject_name, bank_name,
           branch_info, currency_code, enabled, current_balance, created_at, updated_at, revision)
        VALUES
          (#{row.accountCodeBytes,jdbcType=VARBINARY}, #{row.accountName,jdbcType=LONGVARCHAR},
           #{row.accountTypeBytes,jdbcType=VARBINARY}, #{row.subjectCodeBytes,jdbcType=VARBINARY},
           #{row.subjectName,jdbcType=LONGVARCHAR}, #{row.bankName,jdbcType=LONGVARCHAR},
           #{row.branchInfo,jdbcType=LONGVARCHAR},
           #{row.currencyCodeBytes,jdbcType=VARBINARY}, #{row.enabled,jdbcType=TINYINT},
           #{row.currentBalance,jdbcType=DECIMAL}, #{row.createdAtText,jdbcType=VARCHAR},
           #{row.updatedAtText,jdbcType=VARCHAR}, #{row.revision,jdbcType=BIGINT})
        """)
    int insertAccount(@Param("scope") FundBusinessScope scope, @Param("access") BusinessTableAccess access,
        @Param("row") FundAccountPersistenceRow row);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Update("""
        UPDATE `${scope.getTable(access)}`
        SET account_name=#{row.accountName,jdbcType=LONGVARCHAR},
            subject_name=#{row.subjectName,jdbcType=LONGVARCHAR},
            bank_name=#{row.bankName,jdbcType=LONGVARCHAR},
            branch_info=#{row.branchInfo,jdbcType=LONGVARCHAR},
            enabled=#{row.enabled,jdbcType=TINYINT}, updated_at=#{row.updatedAtText,jdbcType=VARCHAR},
            revision=#{row.revision,jdbcType=BIGINT}
        WHERE id=#{row.id,jdbcType=BIGINT} AND account_code=#{row.accountCodeBytes,jdbcType=VARBINARY}
          AND revision=#{expectedRevision,jdbcType=BIGINT}
        """)
    int updateAccount(@Param("scope") FundBusinessScope scope, @Param("access") BusinessTableAccess access,
        @Param("row") FundAccountPersistenceRow row, @Param("expectedRevision") long expectedRevision);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Delete("""
        DELETE FROM `${scope.getTable(access)}`
        WHERE id=#{id,jdbcType=BIGINT} AND account_code=#{accountCodeBytes,jdbcType=VARBINARY}
          AND revision=#{expectedRevision,jdbcType=BIGINT}
        """)
    int deleteAccount(@Param("scope") FundBusinessScope scope, @Param("access") BusinessTableAccess access,
        @Param("id") long id,
        @Param("accountCodeBytes") byte[] accountCodeBytes,
        @Param("expectedRevision") long expectedRevision);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("SELECT LAST_INSERT_ID()")
    Long selectLastInsertId(@Param("scope") FundBusinessScope scope, @Param("access") BusinessTableAccess access);

    default List<FundAccountPersistenceRow> findAccounts(FundBusinessScope scope) {
        requireScope(scope);
        BusinessTableAccess access = BusinessTableAccess.select("fund_account");
        scope.beforeSql();
        FundBusinessScope.requireForSql(scope, access);
        List<FundAccountPersistenceRow> rows = selectRawAccounts(scope, access);
        scope.afterSql();
        if (rows == null) throw invalid();
        return rows.stream().map(FundAccountPersistenceRow::checked).toList();
    }

    default Optional<FundAccountPersistenceRow> findAccount(FundBusinessScope scope, String accountCode) {
        requireScope(scope);
        byte[] code = FundAccountPersistenceRow.encodeAccountCode(accountCode);
        if (code == null) throw invalid();
        BusinessTableAccess access = BusinessTableAccess.select("fund_account");
        scope.beforeSql();
        FundBusinessScope.requireForSql(scope, access);
        FundAccountPersistenceRow row = selectRawAccount(scope, access, code);
        scope.afterSql();
        if (row == null) return Optional.empty();
        row.checked();
        if (!Arrays.equals(code, row.accountCodeBytes())) throw invalid();
        return Optional.of(row);
    }

    default Optional<FundAccountPersistenceRow> findAccountById(FundBusinessScope scope, long id) {
        requireScope(scope);
        if (id <= 0) throw invalid();
        BusinessTableAccess access = BusinessTableAccess.select("fund_account");
        scope.beforeSql();
        FundBusinessScope.requireForSql(scope, access);
        FundAccountPersistenceRow row = selectRawAccountById(scope, access, id);
        scope.afterSql();
        if (row == null) return Optional.empty();
        row.checked();
        String accountCode = FundAccountPersistenceRow.decodeAccountCode(row.accountCodeBytes());
        if (row.id() == null || row.id() != id || accountCode == null || accountCode.isBlank()) throw invalid();
        return Optional.of(row);
    }

    default FundAccountPersistenceRow save(FundBusinessScope scope, FundAccountPersistenceRow row) {
        requireScope(scope);
        if (row == null) throw invalid();
        row.checked();
        if (row.id() == null) {
            if (row.revision() != 1) throw invalid();
            if (row.bankAccountNoBytes() != null || !"CASH".equals(FundCodeBytes.decode(row.accountTypeBytes()))) {
                throw new BusinessException(409105, "银行账号的安全存储未就绪", HttpStatus.CONFLICT);
            }
            return insertNewAccount(scope, row);
        }
        if (row.revision() <= 1) throw invalid();
        BusinessTableAccess access = BusinessTableAccess.update("fund_account");
        scope.beforeSql();
        FundBusinessScope.requireForSql(scope, access);
        int affected = updateAccount(scope, access, row, row.revision() - 1);
        scope.afterSql();
        if (affected == 0) throw new BusinessException(409102, "资金账户修订已变化", HttpStatus.CONFLICT);
        if (affected != 1) throw invalid();
        return row;
    }

    default FundAccountPersistenceRow allocateBankAccount(FundBusinessScope scope, FundAccountPersistenceRow row) {
        requireScope(scope);
        if (row == null || row.checked().id() != null || row.revision() != 1 || row.bankAccountNoBytes() != null
            || !"BANK".equals(FundCodeBytes.decode(row.accountTypeBytes()))) throw invalid();
        return insertNewAccount(scope, row);
    }

    private FundAccountPersistenceRow insertNewAccount(FundBusinessScope scope, FundAccountPersistenceRow row) {
        BusinessTableAccess insertAccess = BusinessTableAccess.insert("fund_account");
        scope.beforeSql();
        FundBusinessScope.requireForSql(scope, insertAccess);
        int affected = insertAccount(scope, insertAccess, row);
        scope.afterSql();
        if (affected != 1) throw invalid();
        BusinessTableAccess selectAccess = BusinessTableAccess.select("fund_account");
        scope.beforeSql();
        FundBusinessScope.requireForSql(scope, selectAccess);
        Long id = selectLastInsertId(scope, selectAccess);
        scope.afterSql();
        if (id == null || id <= 0) throw invalid();
        return row.withId(id);
    }

    default int delete(FundBusinessScope scope, long id, String accountCode, long expectedRevision) {
        requireScope(scope);
        byte[] code = FundAccountPersistenceRow.encodeAccountCode(accountCode);
        if (id <= 0 || code == null || expectedRevision <= 0) throw invalid();
        BusinessTableAccess access = BusinessTableAccess.delete("fund_account");
        scope.beforeSql();
        FundBusinessScope.requireForSql(scope, access);
        int affected = deleteAccount(scope, access, id, code, expectedRevision);
        scope.afterSql();
        if (affected > 1) throw invalid();
        return affected;
    }

    private static void requireScope(FundBusinessScope scope) {
        if (scope == null) throw invalid();
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("企业资金账户SQL访问不符合身份或完整性约束");
    }
}
