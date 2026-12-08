package com.fms.fund;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

@Repository
@Profile("!test")
public class InMemoryFundRepository implements FundRepository {
    private final Map<String, FundAccount> accounts = new LinkedHashMap<>();
    private final Map<String, SettlementMethod> methods = new LinkedHashMap<>();
    private final Map<String, FundTransaction> transactions = new LinkedHashMap<>();
    private long accountSequence;
    private long methodSequence;
    private long transactionSequence;

    @Override
    public synchronized long nextAccountId() {
        accountSequence += 1;
        return accountSequence;
    }

    @Override
    public synchronized long nextMethodId() {
        methodSequence += 1;
        return methodSequence;
    }

    @Override
    public synchronized long nextTransactionId() {
        transactionSequence += 1;
        return transactionSequence;
    }

    @Override
    public synchronized FundAccount saveAccount(FundAccount account) {
        accountSequence = Math.max(accountSequence, account.accountId());
        accounts.put(key(account.tenantCode(), account.accountCode()), account);
        return account;
    }

    @Override
    public synchronized Optional<FundAccount> findAccount(String tenantCode, String accountCode) {
        return Optional.ofNullable(accounts.get(key(tenantCode, accountCode)));
    }

    @Override
    public synchronized List<FundAccount> findAccounts(String tenantCode) {
        return accounts.values().stream()
            .filter(account -> account.tenantCode().equals(tenantCode))
            .sorted(Comparator.comparing(FundAccount::updatedAt).reversed().thenComparing(FundAccount::accountCode))
            .toList();
    }

    @Override
    public synchronized void deleteAccount(String tenantCode, String accountCode) {
        accounts.remove(key(tenantCode, accountCode));
    }

    @Override
    public synchronized boolean accountHasTransactions(String tenantCode, String accountCode) {
        return transactions.values().stream()
            .anyMatch(transaction -> transaction.tenantCode().equals(tenantCode)
                && (transaction.accountCode().equals(accountCode)
                || transaction.fromAccountCode().equals(accountCode)
                || transaction.toAccountCode().equals(accountCode)));
    }

    @Override
    public synchronized FundTransaction saveTransaction(FundTransaction transaction) {
        transactionSequence = Math.max(transactionSequence, transaction.transactionId());
        transactions.put(key(transaction.tenantCode(), transaction.transactionNo()), transaction);
        return transaction;
    }

    @Override
    public synchronized Optional<FundTransaction> findTransaction(String tenantCode, String transactionNo) {
        return Optional.ofNullable(transactions.get(key(tenantCode, transactionNo)));
    }

    @Override
    public synchronized List<FundTransaction> findTransactions(String tenantCode) {
        return transactions.values().stream()
            .filter(transaction -> transaction.tenantCode().equals(tenantCode))
            .sorted(Comparator.comparing(FundTransaction::transactionDate).reversed().thenComparing(FundTransaction::transactionNo))
            .toList();
    }

    @Override
    public synchronized void deleteTransaction(String tenantCode, String transactionNo) {
        transactions.remove(key(tenantCode, transactionNo));
    }

    @Override
    public synchronized SettlementMethod saveMethod(SettlementMethod method) {
        methodSequence = Math.max(methodSequence, method.methodId());
        methods.put(key(method.tenantCode(), method.methodCode()), method);
        return method;
    }

    @Override
    public synchronized Optional<SettlementMethod> findMethod(String tenantCode, String methodCode) {
        return Optional.ofNullable(methods.get(key(tenantCode, methodCode)));
    }

    @Override
    public synchronized List<SettlementMethod> findMethods(String tenantCode) {
        return methods.values().stream()
            .filter(method -> method.tenantCode().equals(tenantCode))
            .sorted(Comparator.comparing(SettlementMethod::systemPreset).reversed().thenComparing(SettlementMethod::methodCode))
            .toList();
    }

    private String key(String tenantCode, String code) {
        return tenantCode + "::" + code;
    }
}
