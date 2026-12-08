package com.fms.wecom;

import com.fasterxml.jackson.annotation.JsonIgnoreType;
import com.fasterxml.jackson.annotation.JsonValue;
import com.fms.audit.TenantBusinessAuditPort.AuditEventIdentity;
import com.fms.auth.PrimaryTransactionContexts;
import com.fms.auth.TrustedTenantAccess;
import com.fms.auth.CurrentWecomConfigurationAccess;
import com.fms.tenant.TenantCodeValidator;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.BiFunction;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.mybatis.spring.SqlSessionTemplate;

/** 两段配置保存；未完成真实WRITE、存储、协议和审计提供方前不注册运行Bean。 */
public final class WecomConfigurationCommands {
    private final PrimaryTransactionContexts transactions;
    private final TransactionTemplate template;
    private final TrustedTenantAccess access;
    private final Persistence persistence;
    private final Registrations registrations;
    private final SecretVersions secrets;
    private final Protocol protocol;
    private final Audit audit;

    WecomConfigurationCommands(PrimaryTransactionContexts transactions, TransactionTemplate template,
            TrustedTenantAccess access, Persistence persistence, Registrations registrations,
            SecretVersions secrets, Protocol protocol, Audit audit) {
        this.transactions=Objects.requireNonNull(transactions);
        this.template=Objects.requireNonNull(template);
        this.access=Objects.requireNonNull(access);
        this.persistence=Objects.requireNonNull(persistence);
        this.registrations=Objects.requireNonNull(registrations);
        this.secrets=Objects.requireNonNull(secrets);
        this.protocol=Objects.requireNonNull(protocol);
        this.audit=Objects.requireNonNull(audit);
    }

    Saved save(WecomConfigRequest request) {
        return run(request,true);
    }

    Saved testConnection(WecomConfigRequest request) {
        return run(request,false);
    }

    private Saved run(WecomConfigRequest request,boolean persist) {
        WecomConfigurationInput input=WecomConfigurationInput.freeze(request);
        Frozen frozen=window((transaction,grant) -> {
            Scope scope=Scope.from(grant);
            Stored current=persistence.lock(transaction,grant);
            require(current!=null);
            conflictUnless(current.revision()==input.expectedRevision());
            Application application=Objects.requireNonNull(registrations.requireCurrent(scope,input.values()));
            return new Frozen(scope,current,application);
        });
        requireOutsideTransaction();
        String operation=UUID.randomUUID().toString();
        String secret,verification;
        try {
            secret=version(frozen,input.values(),operation,Purpose.APPLICATION,input.secretAction(),request.appSecret(),frozen.before().secretReference());
            verification=version(frozen,input.values(),operation,Purpose.FIRST_VERIFICATION,input.verificationSecretAction(),
                request.enterpriseVerifyCode(),frozen.before().verificationReference());
        } catch(PreparationFailure failure) {
            if(persist && failure.pending())throw WecomConfigurationFailure.unknown();
            throw WecomConfigurationFailure.unavailable();
        }
        Candidate candidate=new Candidate(frozen.scope(),input.expectedRevision(),input.values(),frozen.application(),secret,verification);
        boolean verificationReplaced=input.verificationSecretAction()==WecomConfigRequest.SecretAction.REPLACE;
        requireAvailable(candidate,verificationReplaced);
        requireOutsideTransaction();
        protocol.validate(candidate);
        // 私有证明仅由本次锁外验证正常完成创建，不接收前端标记或跨请求证明。
        Verified verified=new Verified(candidate);
        requireOutsideTransaction();
        var outcome=new WecomConfigurationWriteOutcome();
        try {Saved result=window((transaction,grant) -> {
            conflictUnless(frozen.scope().equals(Scope.from(grant)));
            Stored current=persistence.lock(transaction,grant);
            require(current!=null);
            conflictUnless(frozen.before().equals(current));
            conflictUnless(frozen.application().equals(registrations.requireCurrent(frozen.scope(),input.values())));
            Candidate tested=verified.candidate();
            requireAvailable(tested,verificationReplaced);
            if(!persist)return new Saved(frozen.scope(),current,false);
            boolean sameSource=current.values()!=null && current.application()!=null
                && Objects.equals(current.values().corpId(),tested.values().corpId())
                && Objects.equals(current.values().agentId(),tested.values().agentId())
                && Objects.equals(current.application().applicationReference(),tested.application().applicationReference());
            UUID sourceEpoch=current.sourceIdentityEpoch();
            if(!sameSource || sourceEpoch==null) sourceEpoch=nextSourceEpoch(sourceEpoch);
            Stored content=new Stored(current.revision(),tested.values(),tested.application(),tested.secretReference(),tested.verificationReference(),sourceEpoch);
            if(current.equals(content))return new Saved(frozen.scope(),current,false);
            require(current.revision()<Long.MAX_VALUE);
            Stored updated=new Stored(current.revision()+1,content.values(),content.application(),content.secretReference(),content.verificationReference(),content.sourceIdentityEpoch());
            outcome.bind(transaction);
            sourceUnless(persistence.compareAndSet(transaction,grant,current,updated)==1);
            sourceUnless(outcome.entered());
            sourceUnless(updated.equals(persistence.lock(transaction,grant)));
            try(Change change=new Change(transaction,grant,current,updated)) {
                audit.changed(transaction,grant,change);
                change.requireAuditCompleted();
            }
            return new Saved(frozen.scope(),updated,true);
        },outcome);
            if(outcome.bound())sourceUnless(outcome.committed()!=null);
            return result;
        } catch(RuntimeException invalid) {
            if(outcome.committed()!=null)return outcome.committed();
            if(outcome.unresolved())throw WecomConfigurationFailure.unknown();
            throw invalid;
        } finally {outcome.close();}
    }

    /** 缺证时在真实已验证保存创建新纪元；其后身份变化按无符号128位严格递增。 */
    private static UUID nextSourceEpoch(UUID previous) {
        if(previous==null) {
            UUID result;do {result=UUID.randomUUID();} while(result.equals(new UUID(0,0)));return result;
        }
        long high=previous.getMostSignificantBits(),low=previous.getLeastSignificantBits();
        if(low==-1L) {if(high==-1L)throw WecomConfigurationFailure.unavailable();high++;low=0;}
        else low++;
        return new UUID(high,low);
    }

    private <T> T window(BiFunction<PrimaryTransactionContexts.CurrentTransaction,TrustedTenantAccess.TenantGrant,T> action) {
        return window(action,null);
    }

    private <T> T window(BiFunction<PrimaryTransactionContexts.CurrentTransaction,TrustedTenantAccess.TenantGrant,T> action,WecomConfigurationWriteOutcome outcome) {
        try {return transactions.execute(template,status -> {
            try(var transaction=transactions.requireCurrent();
                var grant=Objects.requireNonNull(access.requireCurrent("wecom:config",TrustedTenantAccess.AccessMode.WRITE))) {
                grant.revalidate();
                T result=action.apply(transaction,grant);
                if(outcome!=null && outcome.bound()) {
                    CurrentWecomConfigurationAccess.requireBoundGrant(grant,TrustedTenantAccess.AccessMode.WRITE,transaction);
                    outcome.confirm((Saved)result);
                } else grant.revalidate();
                return result;
            }
        });
        } catch(org.springframework.transaction.TransactionSystemException failure) {
            Throwable original=failure.getApplicationException();
            if(original instanceof WecomConfigurationFailure classified)throw classified;
            if(original instanceof com.fms.common.exception.BusinessException denied)throw denied;
            throw WecomConfigurationFailure.unavailable();
        } catch(org.springframework.transaction.TransactionException failure) {throw WecomConfigurationFailure.unavailable();}
    }

    private String version(Frozen frozen,WecomConfigurationValues values,String operation,Purpose purpose,WecomConfigRequest.SecretAction action,
            String material,String previous) {
        requireOutsideTransaction();
        if(action==WecomConfigRequest.SecretAction.KEEP)return previous;
        String created=secrets.prepareReplacement(frozen.scope(),frozen.application(),values,operation,purpose,material);
        requireText(created);
        require(!created.equals(previous));
        return created;
    }

    private void requireAvailable(Candidate candidate,boolean verificationReplaced) {
        requireText(candidate.secretReference());
        sourceUnless(secrets.available(candidate.scope(),candidate.application(),candidate.values(),Purpose.APPLICATION,candidate.secretReference()));
        if(candidate.verificationReference()!=null)requireText(candidate.verificationReference());
        if(candidate.values().verifyMode()==WecomVerifyMode.enterprise_code || verificationReplaced) {
            requireText(candidate.verificationReference());
            sourceUnless(secrets.available(candidate.scope(),candidate.application(),candidate.values(),Purpose.FIRST_VERIFICATION,candidate.verificationReference()));
        }
    }

    private static void requireOutsideTransaction() {
        require(!TransactionSynchronizationManager.isActualTransactionActive()
            && !TransactionSynchronizationManager.isSynchronizationActive());
    }
    private static void requireText(String value) {
        require(value!=null && !value.isBlank() && StandardCharsets.UTF_8.newEncoder().canEncode(value));
    }
    private static void require(boolean condition) {
        if(!condition)throw new IllegalStateException("企微配置验证或当前保存条件不满足");
    }
    private static void conflictUnless(boolean condition) {if(!condition)throw WecomConfigurationFailure.conflict();}
    private static void sourceUnless(boolean condition) {if(!condition)throw WecomConfigurationFailure.unavailable();}

    record Scope(String tenantId,String tenantCode,String subjectType,String subjectId) {
        Scope {
            requireText(tenantId);requireText(subjectType);requireText(subjectId);
            TenantCodeValidator.requireValid(tenantCode);require(!"system".equalsIgnoreCase(tenantCode));
        }
        static Scope from(TrustedTenantAccess.TenantGrant grant) {
            return new Scope(grant.tenantId(),grant.tenantCode(),grant.subjectType(),grant.subjectId());
        }
        @JsonValue @Override public String toString(){return "Scope[本次配置主体与目标]";}
    }
    record Application(String applicationReference,String callbackReference) {
        Application {requireText(applicationReference);requireText(callbackReference);}
        @JsonValue @Override public String toString(){return "Application[已登记应用与回调]";}
    }
    /** values/application为NULL仅表示已严格核实的未配置初始行，不是缺行或未知旧结构。 */
    @JsonIgnoreType
    record Stored(long revision,WecomConfigurationValues values,Application application,String secretReference,String verificationReference,UUID sourceIdentityEpoch) {
        Stored {
            require(revision>0 && (sourceIdentityEpoch==null || !sourceIdentityEpoch.equals(new UUID(0,0))));
            if(values==null)require(revision==1 && application==null && secretReference==null && verificationReference==null && sourceIdentityEpoch==null);
            else require(application!=null);
        }
        @JsonValue @Override public String toString(){return "Stored[企微配置内部快照]";}
    }
    @JsonIgnoreType
    record Candidate(Scope scope,long expectedRevision,WecomConfigurationValues values,Application application,
            String secretReference,String verificationReference) {
        @JsonValue @Override public String toString(){return "Candidate[本次锁外验证输入]";}
    }
    record Saved(Scope scope,Stored stored,boolean changed) {
        Saved {Objects.requireNonNull(scope);Objects.requireNonNull(stored);}
        @JsonValue @Override public String toString(){return "Saved[企微配置本次保存结果]";}
    }
    private record Frozen(Scope scope,Stored before,Application application) {}
    private record Verified(Candidate candidate) {}
    enum Purpose { APPLICATION,FIRST_VERIFICATION }

    /** 配置CAS及严格读回后才签发的固定成功事实；只在本次审计回调内有效。 */
    @JsonIgnoreType
    public static final class Change implements AutoCloseable {
        private final PrimaryTransactionContexts.CurrentTransaction transaction;
        private final TrustedTenantAccess.TenantGrant grant;
        private final long thread=Thread.currentThread().threadId();
        private final AuditState before,after;
        private final List<String> fields;
        private final AuditEventIdentity sourceIdentity;
        private volatile boolean active=true;
        private boolean claimed,auditCompleted;
        private Change(PrimaryTransactionContexts.CurrentTransaction transaction,TrustedTenantAccess.TenantGrant grant,Stored before,Stored after) {
            this.transaction=transaction;this.grant=grant;
            require(before.revision()<Long.MAX_VALUE && after.revision()==before.revision()+1
                && after.sourceIdentityEpoch()!=null);
            this.before=state(before);this.after=state(after);fields=changes(before,after);require(!fields.isEmpty());
            this.sourceIdentity=new AuditEventIdentity("wecom.configuration-revision.v1",
                after.sourceIdentityEpoch()+":"+after.revision(),null);
        }
        public static Change requireForAudit(Change change,PrimaryTransactionContexts.CurrentTransaction transaction,
                TrustedTenantAccess.TenantGrant grant,SqlSessionTemplate sessions) {
            require(change!=null);
            try {
                change.requireCurrent();require(change.transaction==transaction && change.grant==grant);
                CurrentWecomConfigurationAccess.requireGrant(grant,TrustedTenantAccess.AccessMode.WRITE,transaction,sessions);
                return change;
            } catch(RuntimeException invalid){change.close();throw invalid;}
        }
        public static Change claimForAudit(Change change,PrimaryTransactionContexts.CurrentTransaction transaction,
                TrustedTenantAccess.TenantGrant grant,SqlSessionTemplate sessions) {
            requireForAudit(change,transaction,grant,sessions);
            if(change.claimed){change.close();throw new IllegalStateException("企微配置成功审计证明已领取");}
            change.claimed=true;return change;
        }
        public static Change requireBoundForAudit(Change change,PrimaryTransactionContexts.CurrentTransaction transaction,
                TrustedTenantAccess.TenantGrant grant,SqlSessionTemplate sessions) {
            require(change!=null);
            try {
                change.requireBinding();
                require(change.claimed && change.transaction==transaction && change.grant==grant);
                CurrentWecomConfigurationAccess.requireBoundGrant(grant,TrustedTenantAccess.AccessMode.WRITE,transaction,sessions);
                return change;
            } catch(RuntimeException invalid){change.close();throw invalid;}
        }
        public static void completeForAudit(Change change,PrimaryTransactionContexts.CurrentTransaction transaction,
                TrustedTenantAccess.TenantGrant grant,SqlSessionTemplate sessions,
                com.fms.audit.TenantWecomConfigurationAuditWriter.Append append) {
            requireBoundForAudit(change,transaction,grant,sessions);
            com.fms.audit.TenantWecomConfigurationAuditWriter.requireCompletedAppend(append,change,transaction,grant,sessions);
            require(!change.auditCompleted);change.auditCompleted=true;
        }
        private void requireBinding() {
            require(active && thread==Thread.currentThread().threadId()
                && TransactionSynchronizationManager.isActualTransactionActive()
                && TransactionSynchronizationManager.isSynchronizationActive()
                && !TransactionSynchronizationManager.isCurrentTransactionReadOnly());
        }
        private void requireCurrent() {
            try {
                requireBinding();
                grant.revalidate();
            } catch(RuntimeException invalid){close();throw invalid;}
        }
        private void requireAuditCompleted() {
            requireBinding();require(claimed && auditCompleted);
            CurrentWecomConfigurationAccess.requireBoundGrant(grant,TrustedTenantAccess.AccessMode.WRITE,transaction);
        }
        public AuditState before(){requireCurrent();return before;}
        public AuditState after(){requireCurrent();return after;}
        public List<String> changedFields(){requireCurrent();return fields;}
        public AuditEventIdentity sourceIdentity(){requireCurrent();return sourceIdentity;}
        @Override public void close(){active=false;}
        @JsonValue @Override public String toString(){return "Change[本次企微配置变更审计证明]";}
    }

    /** 固定非秘密白名单；初始行按已核默认值表达，不含标识、地址、内部登记或秘密引用。 */
    public record AuditState(long revision,boolean enabled,boolean autoSync,WecomFirstScanMode firstScanMode,
            WecomVerifyMode verifyMode,int jwtExpiresHours,int refreshExpiresDays,int idleTimeoutHours) {}
    private static AuditState state(Stored row) {
        var v=row.values();return v==null?new AuditState(row.revision(),false,false,WecomFirstScanMode.auto_create,null,24,90,4):
            new AuditState(row.revision(),v.enabled(),v.autoSync(),v.firstScanMode(),v.verifyMode(),v.jwtExpiresHours(),v.refreshExpiresDays(),v.idleTimeoutHours());
    }
    private static List<String> changes(Stored before,Stored after) {
        var fields=new ArrayList<String>();var old=before.values();var next=after.values();require(next!=null);
        changed(fields,"corpId",old==null?null:old.corpId(),next.corpId());
        changed(fields,"agentId",old==null?null:old.agentId(),next.agentId());
        changed(fields,"redirectUri",old==null?null:old.redirectUri(),next.redirectUri());
        changed(fields,"applicationReference",before.application()==null?null:before.application().applicationReference(),after.application().applicationReference());
        changed(fields,"sourceIdentityEpoch",before.sourceIdentityEpoch(),after.sourceIdentityEpoch());
        changed(fields,"callbackReference",before.application()==null?null:before.application().callbackReference(),after.application().callbackReference());
        changed(fields,"secretReference",before.secretReference(),after.secretReference());
        changed(fields,"verificationReference",before.verificationReference(),after.verificationReference());
        var a=state(before);var b=state(after);
        changed(fields,"enabled",a.enabled(),b.enabled());changed(fields,"autoSync",a.autoSync(),b.autoSync());
        changed(fields,"firstScanMode",a.firstScanMode(),b.firstScanMode());changed(fields,"verifyMode",a.verifyMode(),b.verifyMode());
        changed(fields,"jwtExpiresHours",a.jwtExpiresHours(),b.jwtExpiresHours());
        changed(fields,"refreshExpiresDays",a.refreshExpiresDays(),b.refreshExpiresDays());changed(fields,"idleTimeoutHours",a.idleTimeoutHours(),b.idleTimeoutHours());
        return List.copyOf(fields);
    }
    private static void changed(List<String> fields,String field,Object before,Object after){if(!Objects.equals(before,after))fields.add(field);}

    /** 必须在所给原主事务/连接锁定唯一id=1完整合法行，缺失或额外行拒绝；不得补行。 */
    interface Persistence {
        Stored lock(PrimaryTransactionContexts.CurrentTransaction transaction,TrustedTenantAccess.TenantGrant grant);
        int compareAndSet(PrimaryTransactionContexts.CurrentTransaction transaction,TrustedTenantAccess.TenantGrant grant,Stored before,Stored after);
    }
    /** 本地按当前企业/回调核登记，不联网或读秘密；完整输入由外层冻结并送协议验证，不把登记匹配当厂商验证。 */
    interface Registrations { Application requireCurrent(Scope scope,WecomConfigurationValues input); }
    interface SecretVersions {
        /** 先保全准备收据，绑定本企/应用/CorpID/AgentID/用途创建不可变版本；失败或提交未知不自动删旧值或重放。 */
        String prepareReplacement(Scope scope,Application application,WecomConfigurationValues values,String operation,Purpose purpose,String material);
        /** 按企业稳定身份/应用引用/CorpID/AgentID/用途核本地就绪；操作者、回调及会话选项不作秘密归属，不联网、不解密。 */
        boolean available(Scope scope,Application application,WecomConfigurationValues values,Purpose purpose,String reference);
    }

    /** 只由秘密版本生产者报告实际文件写入是否仍未取得终态；不包含材料或引用。 */
    static final class PreparationFailure extends IllegalStateException {
        private final boolean pending;
        PreparationFailure(boolean pending) {super("秘密版本准备未完成");this.pending=pending;}
        boolean pending() {return pending;}
    }
    /** 仅调用已核协议及获准真实应用；超时/未知/不可用均抛出，不以空响应默认成功。 */
    interface Protocol { void validate(Candidate candidate); }
    /** 正式15白名单成功事件必须在所给原主事务/连接持久；异常使CAS一起回滚。 */
    interface Audit {
        void changed(PrimaryTransactionContexts.CurrentTransaction transaction,TrustedTenantAccess.TenantGrant grant,Change change);
    }
}
