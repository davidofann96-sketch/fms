package com.fms.fund;

import java.util.List;
import java.util.Optional;

public interface FundRepository {
    long nextAccountId();

    long nextMethodId();

    long nextTransactionId();

    FundAccount saveAccount(FundAccount account);

    Optional<FundAccount> findAccount(String tenantCode, String accountCode);

    List<FundAccount> findAccounts(String tenantCode);

    void deleteAccount(String tenantCode, String accountCode);

    boolean accountHasTransactions(String tenantCode, String accountCode);

    FundTransaction saveTransaction(FundTransaction transaction);

    Optional<FundTransaction> findTransaction(String tenantCode, String transactionNo);

    List<FundTransaction> findTransactions(String tenantCode);

    void deleteTransaction(String tenantCode, String transactionNo);

    SettlementMethod saveMethod(SettlementMethod method);

    Optional<SettlementMethod> findMethod(String tenantCode, String methodCode);

    List<SettlementMethod> findMethods(String tenantCode);
}
