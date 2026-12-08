package com.fms.wecom;

import com.fms.auth.PrimaryTransactionContexts;
import com.fms.auth.TrustedTenantAccess;
import com.fms.auth.CurrentWecomConfigurationAccess;
import com.fms.auth.TrustedTenantAccess.AccessMode;
import com.fms.tenant.TenantTableGroupProvisioner;
import com.fms.tenant.TenantWecomConfigurationSource;
import com.fms.wecom.WecomConfigurationCommands.Application;
import com.fms.wecom.WecomConfigurationCommands.Scope;
import com.fms.wecom.WecomConfigurationCommands.Stored;
import com.fms.wecom.WecomConfigurationMapper.ConfigurationRow;
import com.fms.wecom.WecomConfigurationMapper.SqlValues;
import com.fms.wecom.WecomCurrentApplicationMapper.Value;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.sql.Types;
import java.util.Objects;
import java.util.UUID;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.ExecutorType;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.jdbc.datasource.ConnectionHolder;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 配置原主Mapper适配；仅消费已按SQL生命周期→JVM顺序签发的专用读取或写入能力。 */
public final class MyBatisWecomConfigurationPersistence implements WecomConfigurationCommands.Persistence {
    private final SqlSessionTemplate sessions;
    private final TenantTableGroupProvisioner tables;
    private final Configuration configuration;
    private final Environment environment;

    MyBatisWecomConfigurationPersistence(SqlSessionTemplate sessions,TenantTableGroupProvisioner tables) {
        this.sessions=Objects.requireNonNull(sessions);this.tables=Objects.requireNonNull(tables);
        configuration=sessions.getSqlSessionFactory().getConfiguration();environment=configuration.getEnvironment();
    }

    @Override public Stored lock(PrimaryTransactionContexts.CurrentTransaction transaction,TrustedTenantAccess.TenantGrant grant) {
        return read(transaction,grant,AccessMode.WRITE);
    }

    Stored read(PrimaryTransactionContexts.CurrentTransaction transaction,TrustedTenantAccess.TenantGrant grant) {
        return read(transaction,grant,AccessMode.READ);
    }

    private Stored read(PrimaryTransactionContexts.CurrentTransaction transaction,TrustedTenantAccess.TenantGrant grant,AccessMode mode) {
        try(Binding binding=binding(transaction,grant,mode)) {
            var rows=sessions.getMapper(WecomConfigurationMapper.class).lockConfiguration(binding);
            binding.requireCurrent();
            require(rows!=null && rows.size()==1 && rows.getFirst()!=null);
            return decode(rows.getFirst());
        } catch(com.fms.common.exception.BusinessException | WecomConfigurationFailure classified){throw classified;}
        catch(RuntimeException invalid){throw unavailable();}
    }

    @Override public int compareAndSet(PrimaryTransactionContexts.CurrentTransaction transaction,TrustedTenantAccess.TenantGrant grant,
            Stored before,Stored after) {
        try(Binding binding=binding(transaction,grant,AccessMode.WRITE)) {
            require(before!=null && after!=null && after.values()!=null && before.revision()<Long.MAX_VALUE
                && after.revision()==before.revision()+1);
            require(!before.equals(new Stored(before.revision(),after.values(),after.application(),after.secretReference(),after.verificationReference(),after.sourceIdentityEpoch())));
            int affected=sessions.getMapper(WecomConfigurationMapper.class).compareAndSet(binding,sql(before),sql(after));
            binding.requireCurrent();
            require(affected==0 || affected==1);
            return affected;
        } catch(com.fms.common.exception.BusinessException | WecomConfigurationFailure classified){throw classified;}
        catch(RuntimeException invalid){throw unavailable();}
    }

    private Binding binding(PrimaryTransactionContexts.CurrentTransaction transaction,TrustedTenantAccess.TenantGrant grant,AccessMode mode) {
        CurrentWecomConfigurationAccess.requireGrant(grant,mode,transaction,sessions);requireSession(transaction);
        Scope scope=Scope.from(grant);String hash=tables.currentCatalogSha256();
        var descriptor=TenantWecomConfigurationSource.requireDeclared(tables,scope.tenantCode(),hash);
        Binding binding=new Binding(this,transaction,grant,mode,scope,hash,descriptor.physicalName());
        binding.requireCurrent();return binding;
    }

    private void requireSession(PrimaryTransactionContexts.CurrentTransaction transaction) {
        require(transaction!=null && sessions.getSqlSessionFactory().getConfiguration()==configuration
            && configuration.getEnvironment()==environment && environment!=null
            && environment.getTransactionFactory() instanceof SpringManagedTransactionFactory
            && sessions.getExecutorType()==ExecutorType.SIMPLE
            && !TransactionSynchronizationManager.isCurrentTransactionReadOnly()
            && configuration.getInterceptors().stream().anyMatch(i -> i.getClass()==WecomCurrentApplicationWarnings.class));
        Object resource=TransactionSynchronizationManager.getResource(environment.getDataSource());
        require(resource instanceof ConnectionHolder);
        // 先核既有资源，拒绝为了检查工厂而先向另一数据源取得连接。
        transaction.assertBound(((ConnectionHolder)resource).getConnection());
        transaction.assertBound(sessions.getConnection());
    }

    public static Binding requireForMapper(Binding binding) {
        require(binding!=null);binding.requireCurrent();return binding;
    }
    public static Binding requireWriteForMapper(Binding binding) {
        requireForMapper(binding);require(binding.mode==AccessMode.WRITE);return binding;
    }
    public static final class Binding implements AutoCloseable {
        private final MyBatisWecomConfigurationPersistence owner;
        private final PrimaryTransactionContexts.CurrentTransaction transaction;
        private final TrustedTenantAccess.TenantGrant grant;
        private final AccessMode mode;
        private final Scope scope;
        private final String hash,table;
        private boolean active=true;
        private Binding(MyBatisWecomConfigurationPersistence owner,PrimaryTransactionContexts.CurrentTransaction transaction,
                TrustedTenantAccess.TenantGrant grant,AccessMode mode,Scope scope,String hash,String table) {
            this.owner=owner;this.transaction=transaction;this.grant=grant;this.mode=mode;this.scope=scope;this.hash=hash;this.table=table;
        }
        void requireCurrent() {
            require(active);CurrentWecomConfigurationAccess.requireGrant(grant,mode,transaction,owner.sessions);owner.requireSession(transaction);
            require(scope.equals(Scope.from(grant)) && hash.equals(owner.tables.currentCatalogSha256()));
        }
        public String getTable(){requireCurrent();return table;}
        public String getLockClause(){requireCurrent();return mode==AccessMode.READ?"FOR SHARE":"FOR UPDATE";}
        @Override public void close(){active=false;}
        @Override public String toString(){return "Binding[原主配置Mapper窗口]";}
    }

    private static Stored decode(ConfigurationRow row) {
        require(positiveLong(row.id())==1 && "1".equals(text(row.schema(),false)));
        long revision=positiveLong(row.revision());
        String corp=binary(row.corpId()),agent=binary(row.agentId()),redirect=binary(row.redirectUri()),app=binary(row.applicationReference()),
            callback=binary(row.callbackReference()),secret=binary(row.secretReference()),verification=binary(row.verificationReference());
        boolean enabled=flag(row.enabled()),auto=flag(row.autoSync());
        WecomFirstScanMode first=WecomFirstScanMode.valueOf(text(row.firstScanMode(),false));
        String verify=text(row.verifyMode(),true);
        int jwt=integer(row.jwtHours()),refresh=integer(row.refreshDays()),idle=integer(row.idleHours());
        WecomConfigurationValues.requireSessionOptions(jwt,refresh,idle);
        if(verify==null) {
            require(revision==1 && corp==null && agent==null && redirect==null && app==null && callback==null && secret==null && verification==null
                && !enabled && !auto && first==WecomFirstScanMode.auto_create && jwt==24 && refresh==90 && idle==4);
            require(epoch(row.sourceIdentityEpoch())==null);
            return new Stored(1,null,null,null,null,null);
        }
        var values=new WecomConfigurationValues(corp,agent,redirect,enabled,auto,first,WecomVerifyMode.valueOf(verify),jwt,refresh,idle);
        require(secret!=null && (values.verifyMode()!=WecomVerifyMode.enterprise_code || verification!=null));
        return new Stored(revision,values,new Application(app,callback),secret,verification,epoch(row.sourceIdentityEpoch()));
    }

    private static SqlValues sql(Stored stored) {
        if(stored.values()==null)return new SqlValues(null,null,null,null,null,null,null,0,0,"auto_create",null,24,90,4,stored.revision(),null);
        var values=stored.values();var app=stored.application();
        require(stored.secretReference()!=null && (values.verifyMode()!=WecomVerifyMode.enterprise_code || stored.verificationReference()!=null));
        return new SqlValues(bytes(values.corpId()),bytes(values.agentId()),bytes(values.redirectUri()),bytes(app.applicationReference()),bytes(app.callbackReference()),
            bytes(stored.secretReference()),bytes(stored.verificationReference()),values.enabled()?1:0,values.autoSync()?1:0,
            values.firstScanMode().name(),values.verifyMode().name(),values.jwtExpiresHours(),values.refreshExpiresDays(),values.idleTimeoutHours(),stored.revision(),epochBytes(stored.sourceIdentityEpoch()));
    }
    private static UUID epoch(Value value) {
        require(value!=null && (value.sqlType()==Types.BINARY || value.sqlType()==Types.VARBINARY) && "BINARY".equalsIgnoreCase(value.typeName()));
        if(value.value()==null)return null;
        require(value.value() instanceof byte[] && ((byte[])value.value()).length==16);
        ByteBuffer bytes=ByteBuffer.wrap((byte[])value.value());
        UUID result=new UUID(bytes.getLong(),bytes.getLong());require(!result.equals(new UUID(0,0)));return result;
    }
    private static byte[] epochBytes(UUID value) {
        return value==null?null:ByteBuffer.allocate(16).putLong(value.getMostSignificantBits()).putLong(value.getLeastSignificantBits()).array();
    }
    private static byte[] bytes(String value) {
        if(value==null)return null;
        require(!value.isBlank() && StandardCharsets.UTF_8.newEncoder().canEncode(value));return value.getBytes(StandardCharsets.UTF_8);
    }
    private static String binary(Value source) {
        require(source!=null && (source.sqlType()==Types.LONGVARBINARY || source.sqlType()==Types.BLOB)
            && "LONGBLOB".equalsIgnoreCase(source.typeName()));
        if(source.value()==null)return null;require(source.value() instanceof byte[]);
        try {
            String value=StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap((byte[])source.value())).toString();
            require(!value.isBlank());return value;
        }catch(java.nio.charset.CharacterCodingException invalid){throw unavailable();}
    }
    private static String text(Value source,boolean nullable) {
        require(source!=null && source.sqlType()==Types.VARCHAR && "VARCHAR".equalsIgnoreCase(source.typeName()));
        if(nullable && source.value()==null)return null;
        require(source.value() instanceof String && !((String)source.value()).isBlank()
            && StandardCharsets.UTF_8.newEncoder().canEncode((String)source.value()));return (String)source.value();
    }
    private static long positiveLong(Value source) {
        require(source!=null && source.sqlType()==Types.BIGINT && "BIGINT".equalsIgnoreCase(source.typeName())
            && source.value() instanceof Long && (Long)source.value()>0);return (Long)source.value();
    }
    private static int integer(Value source) {
        require(source!=null && source.sqlType()==Types.INTEGER && ("INT".equalsIgnoreCase(source.typeName()) || "INTEGER".equalsIgnoreCase(source.typeName()))
            && source.value() instanceof Integer);return (Integer)source.value();
    }
    private static boolean flag(Value source) {
        require(source!=null && (source.sqlType()==Types.TINYINT || source.sqlType()==Types.BIT || source.sqlType()==Types.BOOLEAN)
            && ("TINYINT".equalsIgnoreCase(source.typeName()) || "BIT".equalsIgnoreCase(source.typeName()) || "BOOLEAN".equalsIgnoreCase(source.typeName())));
        Object value=source.value();if(value instanceof Boolean b)return b;
        require(value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long);
        long number=((Number)value).longValue();require(number==0 || number==1);return number==1;
    }
    private static void require(boolean valid){if(!valid)throw unavailable();}
    private static WecomConfigurationFailure unavailable(){return WecomConfigurationFailure.unavailable();}
}
