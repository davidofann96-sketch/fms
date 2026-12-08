package com.fms.wecom;

import com.fms.auth.CurrentWecomConfigurationAccess;
import com.fms.auth.PrimaryTransactionContexts;
import com.fms.auth.TrustedTenantAccess;
import com.fms.auth.TrustedTenantAccess.AccessMode;
import java.util.Objects;
import org.springframework.transaction.support.TransactionTemplate;

/** 配置读取在当前专用授权与共享锁窗口内投影；未装配正式提供方前不注册运行Bean。 */
final class WecomConfigurationQueries {
    private final PrimaryTransactionContexts transactions;
    private final TransactionTemplate template;
    private final TrustedTenantAccess access;
    private final MyBatisWecomConfigurationPersistence persistence;
    private final WecomConfigurationProjection projection;

    WecomConfigurationQueries(PrimaryTransactionContexts transactions,TransactionTemplate template,
            TrustedTenantAccess access,MyBatisWecomConfigurationPersistence persistence,WecomConfigurationProjection projection) {
        this.transactions=Objects.requireNonNull(transactions);this.template=Objects.requireNonNull(template);
        this.access=Objects.requireNonNull(access);this.persistence=Objects.requireNonNull(persistence);
        this.projection=Objects.requireNonNull(projection);
    }

    WecomConfigResponse read() {
        return transactions.execute(template,status -> {
            try(var transaction=transactions.requireCurrent();
                var grant=Objects.requireNonNull(access.requireCurrent("wecom:config",AccessMode.READ))) {
                CurrentWecomConfigurationAccess.requireGrant(grant,AccessMode.READ,transaction);
                var stored=persistence.read(transaction,grant);
                var result=projection.project(WecomConfigurationCommands.Scope.from(grant),stored);
                CurrentWecomConfigurationAccess.requireGrant(grant,AccessMode.READ,transaction);
                return result;
            }
        });
    }
}
