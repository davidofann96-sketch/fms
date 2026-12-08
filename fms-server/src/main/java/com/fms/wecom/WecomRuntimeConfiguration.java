package com.fms.wecom;

import com.fms.audit.TenantWecomConfigurationAuditWriter;
import com.fms.auth.AuthService;
import com.fms.auth.CurrentWecomConfigurationAccess;
import com.fms.auth.PrimaryTransactionContexts;
import com.fms.tenant.TenantTableGroupProvisioner;
import com.fms.tenant.TenantTransactionWriteLock;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.beans.factory.BeanCreationException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.core.env.Environment;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** 复用原企微实现；未使用秘密的合法读取不提前要求秘密资源。 */
@Configuration(proxyBeanMethods=false)
public class WecomRuntimeConfiguration {
    private final List<JdbcWecomCurrentApplications.RegisteredEntry> entries;
    private final Map<String,String> callbacks;
    private final String secretDirectory;
    private final String callbackReference;

    public WecomRuntimeConfiguration(Environment environment) {
        var binder=Binder.get(environment);
        entries=List.copyOf(binder.bind("fms.wecom.entries",Bindable.listOf(JdbcWecomCurrentApplications.RegisteredEntry.class)).orElse(List.of()));
        callbacks=Map.copyOf(binder.bind("fms.wecom.callbacks",Bindable.mapOf(String.class,String.class)).orElse(Map.of()));
        secretDirectory=environment.getProperty("fms.wecom.secret-directory");
        callbackReference=environment.getProperty("fms.wecom.callback-reference");
    }

    @Bean
    WecomConfigurationRegistrations wecomConfigurationRegistrations() {
        return new WecomConfigurationRegistrations(entries,callbacks);
    }

    @Bean @Lazy
    WecomFileSecretVersions wecomFileSecretVersions(WecomFileSecretVersions.KeySource keys) {
        if(secretDirectory==null || secretDirectory.isBlank())throw WecomConfigurationFailure.unavailable();
        try {return new WecomFileSecretVersions(Path.of(secretDirectory),keys);}
        catch(java.nio.file.InvalidPathException | IllegalStateException invalid) {throw WecomConfigurationFailure.unavailable();}
    }

    @Bean
    RuntimeSecrets wecomRuntimeSecrets(ObjectProvider<WecomFileSecretVersions> stores,ObjectProvider<WecomFileSecretVersions.KeySource> keys) {
        return new RuntimeSecrets(() -> {
            if(secretDirectory==null || secretDirectory.isBlank() || keys.getIfAvailable()==null)
                throw WecomConfigurationFailure.unavailable();
            try {return stores.getObject();}
            catch(BeanCreationException failure) {
                for(Throwable cause=failure;cause!=null;cause=cause.getCause())
                    if(cause instanceof WecomConfigurationFailure classified)throw classified;
                throw failure;
            }
        });
    }

    @Bean @Lazy
    WecomConfigurationProtocol wecomConfigurationProtocol(WecomFileSecretVersions secrets,WecomConfigurationRegistrations registrations) {
        return new WecomConfigurationProtocol(secrets,registrations);
    }

    @Bean
    WecomConfigurationService wecomConfigurationService(PrimaryTransactionContexts transactions,PlatformTransactionManager manager,
            SqlSessionTemplate sessions,TenantTransactionWriteLock locks,TenantTableGroupProvisioner tables,
            WecomConfigurationRegistrations registrations,@Qualifier("wecomRuntimeSecrets") WecomConfigurationCommands.SecretVersions secrets,
            @Lazy WecomConfigurationCommands.Protocol protocol) {
        var template=new TransactionTemplate(manager);
        template.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        var writer=new TenantWecomConfigurationAuditWriter(sessions,tables);
        return new WecomConfigurationService(transactions,template,new CurrentWecomConfigurationAccess(transactions,sessions,locks),
            new MyBatisWecomConfigurationPersistence(sessions,tables),registrations,secrets,protocol,writer::append,
            new WecomConfigurationProjection(secrets));
    }

    @Bean
    JdbcWecomCurrentApplications wecomCurrentApplications(PrimaryTransactionContexts transactions,
            TenantTransactionWriteLock locks,TenantTableGroupProvisioner tables,SqlSessionTemplate sessions,
            @Qualifier("wecomRuntimeSecrets") JdbcWecomCurrentApplications.SecretReferences secrets,DataSource source) {
        return new JdbcWecomCurrentApplications(transactions,locks,tables,sessions,secrets,entries,source);
    }

    @Bean
    WecomLoginAttempts wecomLoginAttempts(PrimaryTransactionContexts transactions,PlatformTransactionManager manager,DataSource source,
            JdbcWecomCurrentApplications applications) {
        return new WecomLoginAttempts(transactions,manager,source,new JdbcWecomLoginAttemptRepository(transactions),
            applications,Clock.systemUTC(),new SecureRandom());
    }

    @Bean
    WecomAuthorizationUrls wecomAuthorizationUrls(WecomLoginAttempts attempts,WecomConfigurationRegistrations registrations) {
        return new WecomAuthorizationUrls(attempts,registrations);
    }

    @Bean @Lazy
    WecomLoginIdentityProtocol wecomLoginIdentityProtocol(WecomFileSecretVersions secrets) {
        return new WecomLoginIdentityProtocol(secrets);
    }

    @Bean @Lazy
    WecomLoginFlow wecomLoginFlow(WecomLoginAttempts attempts,WecomLoginIdentityProtocol protocol,
            WecomConfigurationRegistrations registrations,AuthService authentication,PrimaryTransactionContexts transactions,
            DataSource source,SqlSessionTemplate sessions,TenantTableGroupProvisioner tables) {
        if(callbackReference==null || !callbacks.containsKey(callbackReference)
                || entries.stream().noneMatch(entry -> callbackReference.equals(entry.callbackReference())))
            throw WecomConfigurationFailure.unavailable();
        return new WecomLoginFlow(attempts,protocol,registrations,new WecomLoginEmployeeReader(transactions,sessions,tables),
            authentication,transactions,source,callbackReference);
    }

    /** 只归类准备前的装配缺失；真实准备开始后的未决异常原样保留。 */
    private static final class RuntimeSecrets implements WecomConfigurationCommands.SecretVersions,JdbcWecomCurrentApplications.SecretReferences {
        private final java.util.function.Supplier<WecomFileSecretVersions> store;
        private RuntimeSecrets(java.util.function.Supplier<WecomFileSecretVersions> store) {this.store=store;}
        @Override public String prepareReplacement(WecomConfigurationCommands.Scope scope,WecomConfigurationCommands.Application application,
                WecomConfigurationValues values,String operation,WecomConfigurationCommands.Purpose purpose,String material) {
            return store.get().prepareReplacement(scope,application,values,operation,purpose,material);
        }
        @Override public boolean available(WecomConfigurationCommands.Scope scope,WecomConfigurationCommands.Application application,
                WecomConfigurationValues values,WecomConfigurationCommands.Purpose purpose,String reference) {
            return store.get().available(scope,application,values,purpose,reference);
        }
        @Override public boolean available(JdbcWecomCurrentApplications.RegisteredEntry entry,String corpId,String agentId,String reference) {
            return store.get().available(entry,corpId,agentId,reference);
        }
    }
}
