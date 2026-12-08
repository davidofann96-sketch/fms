package com.fms.fund;

import com.fms.persistence.JdbcJsonStateStore;
import java.util.List;
import java.util.Optional;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

@Repository
@Profile("test")
class JdbcFundRepository extends InMemoryFundRepository {
    private static final String ACCOUNT_NS = "fund-account";
    private static final String METHOD_NS = "settlement-method";
    private static final String TRANSACTION_NS = "fund-transaction";
    private final JdbcJsonStateStore store;

    JdbcFundRepository(JdbcJsonStateStore store) {
        this.store = store;
    }

    @Override
    public synchronized FundAccount saveAccount(FundAccount account) {
        FundAccount saved = super.saveAccount(account);
        store.save(ACCOUNT_NS, key(account.tenantCode(), account.accountCode()), saved);
        return saved;
    }

    @Override
    public Optional<FundAccount> findAccount(String tenantCode, String accountCode) {
        return store.loadByKey(ACCOUNT_NS, key(tenantCode, accountCode), FundAccount.class);
    }

    @Override
    public List<FundAccount> findAccounts(String tenantCode) {
        return store.loadByTenant(ACCOUNT_NS, tenantCode, FundAccount.class);
    }

    @Override
    public synchronized void deleteAccount(String tenantCode, String accountCode) {
        super.deleteAccount(tenantCode, accountCode);
        store.delete(ACCOUNT_NS, key(tenantCode, accountCode));
    }

    @Override
    public synchronized FundTransaction saveTransaction(FundTransaction transaction) {
        FundTransaction saved = super.saveTransaction(transaction);
        store.save(TRANSACTION_NS, key(transaction.tenantCode(), transaction.transactionNo()), saved);
        return saved;
    }

    @Override
    public Optional<FundTransaction> findTransaction(String tenantCode, String transactionNo) {
        return store.loadByKey(TRANSACTION_NS, key(tenantCode, transactionNo), FundTransaction.class);
    }

    @Override
    public List<FundTransaction> findTransactions(String tenantCode) {
        return store.loadByTenant(TRANSACTION_NS, tenantCode, FundTransaction.class);
    }

    @Override
    public boolean accountHasTransactions(String tenantCode, String accountCode) {
        return findTransactions(tenantCode).stream()
            .anyMatch(transaction -> accountCode.equals(transaction.accountCode()));
    }

    @Override
    public synchronized void deleteTransaction(String tenantCode, String transactionNo) {
        super.deleteTransaction(tenantCode, transactionNo);
        store.delete(TRANSACTION_NS, key(tenantCode, transactionNo));
    }

    @Override
    public synchronized SettlementMethod saveMethod(SettlementMethod method) {
        SettlementMethod saved = super.saveMethod(method);
        store.save(METHOD_NS, key(method.tenantCode(), method.methodCode()), saved);
        return saved;
    }

    @Override
    public Optional<SettlementMethod> findMethod(String tenantCode, String methodCode) {
        return store.loadByKey(METHOD_NS, key(tenantCode, methodCode), SettlementMethod.class);
    }

    @Override
    public List<SettlementMethod> findMethods(String tenantCode) {
        return store.loadByTenant(METHOD_NS, tenantCode, SettlementMethod.class);
    }

    private String key(String tenantCode, String code) {
        return tenantCode + "::" + code;
    }
}
