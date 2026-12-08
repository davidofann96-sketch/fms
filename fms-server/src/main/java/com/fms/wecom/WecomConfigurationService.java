package com.fms.wecom;

import com.fms.auth.CurrentWecomConfigurationAccess;
import com.fms.auth.PrimaryTransactionContexts;
import com.fms.auth.TrustedTenantAccess.AccessMode;
import java.util.Objects;
import org.springframework.transaction.support.TransactionTemplate;

/** 只保存稳定依赖；每次请求新取本企候选，秘密资源仅在实际使用时解析。 */
final class WecomConfigurationService {
    private final PrimaryTransactionContexts transactions;
    private final TransactionTemplate template;
    private final CurrentWecomConfigurationAccess access;
    private final MyBatisWecomConfigurationPersistence persistence;
    private final WecomConfigurationCommands.Registrations registrations;
    private final WecomConfigurationCommands.SecretVersions secrets;
    private final WecomConfigurationCommands.Protocol protocol;
    private final WecomConfigurationCommands.Audit audit;
    private final WecomConfigurationProjection projection;

    WecomConfigurationService(PrimaryTransactionContexts transactions,TransactionTemplate template,CurrentWecomConfigurationAccess access,
            MyBatisWecomConfigurationPersistence persistence,WecomConfigurationCommands.Registrations registrations,
            WecomConfigurationCommands.SecretVersions secrets,WecomConfigurationCommands.Protocol protocol,
            WecomConfigurationCommands.Audit audit,WecomConfigurationProjection projection) {
        this.transactions=Objects.requireNonNull(transactions);this.template=Objects.requireNonNull(template);this.access=Objects.requireNonNull(access);
        this.persistence=Objects.requireNonNull(persistence);this.registrations=Objects.requireNonNull(registrations);this.secrets=Objects.requireNonNull(secrets);
        this.protocol=Objects.requireNonNull(protocol);this.audit=Objects.requireNonNull(audit);this.projection=Objects.requireNonNull(projection);
    }

    WecomConfigResponse read() {
        return new WecomConfigurationQueries(transactions,template,access.currentHome(AccessMode.READ),persistence,projection).read();
    }

    WecomConfigResponse save(WecomConfigRequest request) {
        var saved=commands().save(request);
        return projection.project(saved.scope(),saved.stored());
    }

    WecomConfigTestResponse testConnection(WecomConfigRequest request) {
        var tested=commands().testConnection(request);
        return new WecomConfigTestResponse(true,Long.toString(tested.stored().revision()));
    }

    private WecomConfigurationCommands commands() {
        return new WecomConfigurationCommands(transactions,template,access.currentHome(AccessMode.WRITE),persistence,registrations,secrets,protocol,audit);
    }
}
