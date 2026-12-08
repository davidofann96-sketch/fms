package com.fms.fund;

import com.fms.auth.CurrentTenantFieldPermissionReader;
import com.fms.auth.FieldAccessLevel;
import com.fms.auth.PrimaryTransactionContexts;
import com.fms.common.exception.BusinessException;
import com.fms.tenant.TenantTableRouteService;
import com.fms.tenant.TenantTableRouteService.FundBusinessAction;
import com.fms.tenant.TenantTableRouteService.FundBusinessScope;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Function;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@Service
class BankAccountQueryService {
    private static final int SCAN_WINDOW = 128;
    private static final int MASK_BATCH = 100;

    private final TenantTableRouteService routes;
    private final EnterpriseFundAccountMapper accounts;
    private final BankAccountSecretStore numbers;
    private final CurrentTenantFieldPermissionReader fields;
    private final PrimaryTransactionContexts transactions;
    private final TransactionTemplate transaction;

    BankAccountQueryService(TenantTableRouteService routes, EnterpriseFundAccountMapper accounts,
        BankAccountSecretStore numbers, CurrentTenantFieldPermissionReader fields,
        PrimaryTransactionContexts transactions, PlatformTransactionManager manager) {
        this.routes = routes;
        this.accounts = accounts;
        this.numbers = numbers;
        this.fields = fields;
        this.transactions = transactions;
        this.transaction = new TransactionTemplate(manager);
        this.transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    BankAccountReadResponse.Page list(String tenantCode, int page, int size, String keyword, Boolean enabled) {
        return withView(tenantCode, view -> {
            if (view.storage() != Storage.PROTECTED) {
                return accounts.readMasterPage(view.scope(), page, size, keyword, enabled, view.storage() == Storage.LEGACY);
            }
            if (!keyword.isEmpty()) return searchProtected(view.scope(), page, size, keyword, enabled);

            var result = accounts.readMasterPage(view.scope(), page, size, keyword, enabled, false);
            var bankIds = result.records().stream().filter(row -> "BANK".equals(row.accountType()))
                .map(BankAccountQueryService::id).toList();
            var masks = numbers.readProtectedMasks(view.scope(), bankIds);
            var records = result.records().stream().map(row -> row.withAccountNumber(masks.get(id(row)), null)).toList();
            return new BankAccountReadResponse.Page(page, size, result.total(), records);
        });
    }

    BankAccountReadResponse detail(String tenantCode, long accountId) {
        return withView(tenantCode, view -> {
            var row = accounts.readMasterById(view.scope(), accountId, false)
                .orElseThrow(() -> new BusinessException(4700, "资金账户不存在", HttpStatus.NOT_FOUND));
            if (id(row) != accountId) throw unavailable();
            if (view.storage() == Storage.HIDDEN || !"BANK".equals(row.accountType())) return row;

            String number = view.storage() == Storage.PROTECTED ? numbers.readProtectedNumber(view.scope(), accountId)
                : numbers.readLegacyNumber(view.scope(), accountId);
            return view.access().canReadPlain() ? row.withAccountNumber(null, number)
                : row.withAccountNumber(BankAccountSecretStore.mask(number), null);
        });
    }

    List<FundAccountResponse> legacyList(String tenantCode, BiFunction<FundAccount, FundBusinessScope, FundAccount> withBalance) {
        return withView(tenantCode, view -> {
            var rows = accounts.findAccounts(view.scope());
            Map<Long, String> masks = new HashMap<>();
            if (view.storage() != Storage.HIDDEN) {
                var bankIds = rows.stream().filter(row -> "BANK".equals(FundCodeBytes.decode(row.accountTypeBytes())))
                    .map(FundAccountPersistenceRow::id).toList();
                for (int start = 0; start < bankIds.size(); start += MASK_BATCH) {
                    int end = Math.min(start + MASK_BATCH, bankIds.size());
                    var ids = bankIds.subList(start, end);
                    if (view.storage() == Storage.PROTECTED) {
                        masks.putAll(numbers.readProtectedMasks(view.scope(), ids));
                    } else {
                        for (var row : accounts.readMasterByIds(view.scope(), ids, true)) {
                            masks.put(id(row), row.maskedAccountNo());
                        }
                    }
                }
            }
            return rows.stream().map(row -> {
                var account = row.toAccount(view.scope().getTenantCode(), null);
                return FundAccountResponse.from(withBalance.apply(account, view.scope()), masks.get(account.accountId()));
            }).toList();
        });
    }

    private BankAccountReadResponse.Page searchProtected(FundBusinessScope scope, int page, int size,
        String keyword, Boolean enabled) {
        long offset = (long) (page - 1) * size;
        long after = 0;
        long total = 0;
        var ids = new ArrayList<Long>(size);
        var masks = new HashMap<Long, String>();
        List<BankAccountProtectionMapper.SearchAccount> window;
        do {
            window = numbers.searchWindow(scope, after, keyword, enabled, SCAN_WINDOW);
            if (window == null || window.size() > SCAN_WINDOW) throw unavailable();
            for (var row : window) {
                if (row == null || row.id() <= after) throw unavailable();
                after = row.id();
                String mask = row.bank() ? numbers.searchMask(scope, row) : null;
                if (!row.textMatch() && (mask == null || !mask.contains(keyword))) continue;
                if (total >= offset && ids.size() < size) {
                    ids.add(row.id());
                    masks.put(row.id(), mask);
                }
                total++;
            }
        } while (window.size() == SCAN_WINDOW);

        var records = accounts.readMasterByIds(scope, ids, false);
        if (records.size() != ids.size()) throw unavailable();
        var projected = new ArrayList<BankAccountReadResponse>(records.size());
        for (int index = 0; index < records.size(); index++) {
            var row = records.get(index);
            long id = id(row);
            if (id != ids.get(index)) throw unavailable();
            projected.add(row.withAccountNumber(masks.get(id), null));
        }
        return new BankAccountReadResponse.Page(page, size, total, List.copyOf(projected));
    }

    private <T> T withView(String tenantCode, Function<View, T> action) {
        return transactions.execute(transaction, ignored -> {
            try (var scope = routes.currentFundBusiness(tenantCode, FundBusinessAction.ACCOUNT_VIEW)) {
                scope.requireFullMasterDataScope();
                FieldAccessLevel access = fieldAccess();
                T result = action.apply(new View(scope, access, storage(scope, access)));
                scope.checkCurrentAction();
                return result;
            }
        });
    }

    private FieldAccessLevel fieldAccess() {
        try {
            return fields.readCurrentAllScopeFields(FundAccountFieldCatalog.READ_ACTION, FundAccountFieldCatalog.RESOURCE,
                Set.of(FundAccountFieldCatalog.BANK_ACCOUNT_NO)).access(FundAccountFieldCatalog.BANK_ACCOUNT_NO);
        } catch (DataAccessException | IllegalStateException unavailable) {
            return FieldAccessLevel.HIDDEN;
        }
    }

    private Storage storage(FundBusinessScope scope, FieldAccessLevel access) {
        if (access == FieldAccessLevel.HIDDEN) return Storage.HIDDEN;
        if (numbers.usesProtectedBankNumbers(scope)) return Storage.PROTECTED;
        return numbers.usesLegacyBankNumbers(scope) ? Storage.LEGACY : Storage.HIDDEN;
    }

    private static long id(BankAccountReadResponse row) {
        try {
            long id = Long.parseLong(row.accountId());
            if (id > 0 && Long.toString(id).equals(row.accountId())) return id;
        } catch (NumberFormatException invalid) { /* 原查询编号只接受稳定十进制形式。 */ }
        throw unavailable();
    }

    private enum Storage { HIDDEN, LEGACY, PROTECTED }
    private record View(FundBusinessScope scope, FieldAccessLevel access, Storage storage) { }

    private static BusinessException unavailable() {
        return new BusinessException(503101, "资金账户查询结果无法核实", HttpStatus.SERVICE_UNAVAILABLE);
    }
}
