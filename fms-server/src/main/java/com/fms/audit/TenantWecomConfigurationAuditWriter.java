package com.fms.audit;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.auth.CurrentWecomConfigurationAccess;
import com.fms.auth.PrimaryTransactionContexts;
import com.fms.auth.TrustedTenantAccess;
import com.fms.tenant.TenantTableRouteService.AuditSourceColumns;
import com.fms.tenant.TenantTableGroupProvisioner;
import com.fms.tenant.TenantCodeValidator;
import com.fms.wecom.WecomConfigurationCommands.Change;
import com.fms.wecom.WecomCurrentApplicationWarnings;
import jakarta.servlet.http.HttpServletRequest;
import java.math.BigInteger;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Locale;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.ExecutorType;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/** 企微配置生产保存使用的固定成功审计写入。 */
public final class TenantWecomConfigurationAuditWriter {
    private static final ObjectMapper JSON=new ObjectMapper();
    private static final Set<String> COLUMNS=Set.of("event_id","event_schema_version","tenant_code","tenant_name","actor_kind","operator_user_id",
        "operator_username","operator_real_name","client_ip","module_code","action_type","target_type","target_code",
        "change_summary","before_snapshot","after_snapshot","cross_tenant","source_tenant_code","occurred_at_iso","create_time",
        "source_namespace","source_event_key","source_subevent_present","source_subevent_key","source_identity_hash");
    private static final String AUDIT_DEFINITION = "sql/templates/audit_v1.sql";
    private static final String GUARD_DEFINITION = "sql/migrations/tenant-table-groups/V1_1_3__audit_event_source_identity.sql";
    private static final String ARCHIVE_DEFINITION = "sql/migrations/tenant-table-groups/V1_1_5__audit_archive.sql";
    private final SqlSessionTemplate sessions;
    private final TenantTableGroupProvisioner tables;
    private final Configuration configuration;

    public TenantWecomConfigurationAuditWriter(SqlSessionTemplate sessions,TenantTableGroupProvisioner tables) {
        this.sessions=Objects.requireNonNull(sessions);this.tables=Objects.requireNonNull(tables);
        configuration=sessions.getSqlSessionFactory().getConfiguration();
    }

    public void append(PrimaryTransactionContexts.CurrentTransaction transaction,TrustedTenantAccess.TenantGrant grant,Change change) {
        Completion completion=new Completion();TransactionSynchronizationManager.registerSynchronization(completion);
        try {
            Change.requireForAudit(change,transaction,grant,sessions);
            Change.claimForAudit(change,transaction,grant,sessions);
            try(Append scope=new Append(this,transaction,grant,change)) {
                BigInteger id=sessions.getMapper(TenantWecomConfigurationAuditMapper.class).allocateId(scope);
                require(scope.allocationStarted && id!=null && id.signum()>0 && id.bitLength()<=63);scope.eventId=id.longValue();
                var actor=scope.actor;
                scope.row=new TenantAuditEventRow(scope.eventId,actor.tenantCode(),actor.tenantName(),actor.actorKind(),actor.userId(),
                    actor.username(),actor.realName(),actor.clientIp(),"wecom","WECOM_CONFIG_UPDATE","WECOM_CONFIG","1","修改企业微信配置",
                    json(Map.of("tenantId",actor.tenantId().toString(),"configuration",change.before())),
                    json(Map.of("tenantId",actor.tenantId().toString(),"configuration",change.after(),"changedFields",change.changedFields())),
                    0,null,Instant.now().truncatedTo(ChronoUnit.SECONDS).toString());
                var mapper=sessions.getMapper(TenantWecomConfigurationAuditMapper.class);
                require(List.of(1).equals(mapper.lockIdentity(scope)));scope.confirmLock();
                require(TenantAuditSourceComparison.findReusableEvent(scope.row,scope.sourceColumns,
                    cursor -> mapper.archivedSources(scope,cursor),cursor -> mapper.sourceCandidates(scope,cursor))==null);
                require(mapper.append(scope,scope.row)==1);
                scope.confirmAppend();Change.completeForAudit(change,transaction,grant,sessions,scope);completion.complete=true;
            }
        }catch(RuntimeException invalid){if(change!=null)change.close();
            if(invalid instanceof com.fms.common.exception.BusinessException classified)throw classified;
            if(invalid instanceof com.fms.wecom.WecomConfigurationFailure classified)throw classified;
            throw com.fms.wecom.WecomConfigurationFailure.unavailable();}
    }

    public static Append requireAllocation(Append scope) {
        require(scope!=null);scope.requireCurrent();
        require(!scope.allocationStarted && scope.eventId==null && scope.row==null);
        scope.allocationStarted=true;return scope;
    }
    public static Append requireAppend(Append scope,TenantAuditEventRow row) {
        require(scope!=null);scope.requireCurrent();require(scope.row==row && row!=null && scope.eventId!=null && scope.locked && !scope.appendStarted);
        scope.appendStarted=true;return scope;
    }
    public static Append requireIdentityLock(Append scope) {
        require(scope!=null);scope.requireCurrent();require(scope.eventId!=null && scope.row!=null && !scope.lockStarted);
        scope.lockStarted=true;return scope;
    }
    public static Append requireSourceComparison(Append scope) {
        require(scope!=null);scope.requireCurrent();require(scope.locked && !scope.appendStarted);
        return scope;
    }
    public static void requireCompletedAppend(Append scope,Change change,PrimaryTransactionContexts.CurrentTransaction transaction,
            TrustedTenantAccess.TenantGrant grant,SqlSessionTemplate sessions) {
        require(scope!=null);scope.requireCurrent();
        require(scope.change==change && scope.transaction==transaction && scope.grant==grant
            && scope.owner.sessions==sessions && scope.locked && scope.appendStarted && scope.appendConfirmed);
    }
    public static final class Append implements AutoCloseable {
        private final TenantWecomConfigurationAuditWriter owner;
        private final PrimaryTransactionContexts.CurrentTransaction transaction;
        private final TrustedTenantAccess.TenantGrant grant;
        private final Change change;
        private final CurrentWecomConfigurationAccess.AuditSubject actor;
        private final ServletRequestAttributes requestAttributes;
        private final HttpServletRequest request;
        private final String catalog,table,guardTable,archiveIndexTable;
        private final AuditSourceColumns sourceColumns;
        private Long eventId;
        private TenantAuditEventRow row;
        private boolean active=true,allocationStarted,appendStarted,appendConfirmed,lockStarted,locked;
        private Append(TenantWecomConfigurationAuditWriter owner,PrimaryTransactionContexts.CurrentTransaction transaction,
                TrustedTenantAccess.TenantGrant grant,Change change) {
            this.owner=owner;this.transaction=transaction;this.grant=grant;this.change=change;
            requireSession();actor=CurrentWecomConfigurationAccess.requireGrant(grant,TrustedTenantAccess.AccessMode.WRITE,transaction,owner.sessions).auditSubject();
            TenantCodeValidator.requireValid(actor.tenantCode());
            if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes)) {
                throw new IllegalStateException("企微配置审计请求不可核");
            }
            requestAttributes=attributes;
            request=attributes.getRequest();
            catalog=owner.tables.currentCatalogSha256();require(catalog!=null && catalog.matches("[A-Fa-f0-9]{64}"));
            var declarations=owner.tables.fixedEnterpriseTables(actor.tenantCode(),catalog);require(declarations!=null);
            var event = requireTable(declarations, "audit_event", AUDIT_DEFINITION);
            var guard = requireTable(declarations, "audit_identity_guard", GUARD_DEFINITION);
            var archiveIndex = requireTable(declarations, "audit_archive_index", ARCHIVE_DEFINITION);
            require(event.columns().size()==COLUMNS.size()
                && event.columns().stream().map(TenantTableGroupProvisioner.FixedColumnDescriptor::name).collect(Collectors.toSet()).equals(COLUMNS));
            require(guard.columns().size()==1 && "guard_id".equals(guard.columns().getFirst().name())
                && "TINYINT".equals(guard.columns().getFirst().type()) && List.of("PRIMARY KEY (guard_id)").equals(guard.keys()));
            table=event.physicalName();
            guardTable=guard.physicalName();
            archiveIndexTable=archiveIndex.physicalName();
            sourceColumns=AuditSourceColumns.forTenant(change.sourceIdentity(),actor.tenantId());
            requireCurrent();
        }
        private TenantTableGroupProvisioner.FixedEnterpriseTableDescriptor requireTable(
            List<TenantTableGroupProvisioner.FixedEnterpriseTableDescriptor> declarations, String logicalName, String definitionFile) {
            var matching = declarations.stream().filter(d -> d != null && logicalName.equals(d.logicalName())).toList();
            require(matching.size() == 1);
            var descriptor = matching.getFirst();
            require((actor.tenantCode().toLowerCase(Locale.ROOT)+"_"+logicalName).equals(descriptor.physicalName())
                && definitionFile.equals(descriptor.definitionFile()) && catalog.equals(descriptor.catalogSha256())
                && descriptor.definitionSha256()!=null && descriptor.definitionSha256().matches("[A-Fa-f0-9]{64}"));
            return descriptor;
        }
        private void requireSession() {
            if(lockStarted)Change.requireBoundForAudit(change,transaction,grant,owner.sessions);
            else Change.requireForAudit(change,transaction,grant,owner.sessions);
            var environment=owner.configuration.getEnvironment();
            require(owner.sessions.getSqlSessionFactory().getConfiguration()==owner.configuration && environment!=null
                && environment.getTransactionFactory() instanceof SpringManagedTransactionFactory && owner.sessions.getExecutorType()==ExecutorType.SIMPLE
                && owner.configuration.getInterceptors().stream().anyMatch(i -> i.getClass()==WecomCurrentApplicationWarnings.class));
            transaction.assertBound(owner.sessions.getConnection());
        }
        private void requireCurrent() {
            require(active);requireSession();require(catalog.equals(owner.tables.currentCatalogSha256())
                && RequestContextHolder.getRequestAttributes()==requestAttributes && request!=null
                && requestAttributes.getRequest()==request && actor.clientIp().equals(request.getRemoteAddr()));
        }
        public String getAuditEventTable(){requireCurrent();return table;}
        public String getAuditIdentityGuardTable(){requireCurrent();return guardTable;}
        public String getAuditArchiveIndexTable(){requireSourceComparison(this);return archiveIndexTable;}
        public AuditSourceColumns getSourceColumns(){requireCurrent();require(locked);return sourceColumns;}
        private void confirmLock(){requireCurrent();require(lockStarted && !locked);locked=true;}
        private void confirmAppend(){requireCurrent();require(locked && appendStarted && !appendConfirmed);appendConfirmed=true;}
        @Override public void close(){active=false;}
        @Override public String toString(){return "Append[企微配置固定审计窗口]";}
    }
    private static final class Completion implements TransactionSynchronization {
        private boolean complete;
        private boolean suspended;
        @Override public void suspend(){suspended=true;}
        @Override public void beforeCommit(boolean readOnly){require(!readOnly && !suspended && complete);}
    }
    private static String json(Object value) {
        try{return JSON.writeValueAsString(value);}catch(JsonProcessingException invalid){throw new IllegalStateException("企微配置审计事实不可用");}
    }
    private static void require(boolean condition){if(!condition)throw new IllegalStateException("企微配置审计条件不满足");}
}
