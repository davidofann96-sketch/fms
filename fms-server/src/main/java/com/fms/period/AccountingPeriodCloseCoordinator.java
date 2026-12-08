package com.fms.period;

import com.fms.auth.PrimaryTransactionContexts;
import com.fms.audit.TenantBusinessAuditPort.AuditEventIdentity;
import com.fms.common.exception.BusinessException;
import com.fms.report.FinancialReportService;
import com.fms.security.JwtUserPrincipal;
import com.fms.tenant.PlatformCreationArchivePrefetcher;
import com.fms.tenant.PlatformCreationArchivePrefetcher.ArchiveSnapshotChanged;
import com.fms.tenant.PlatformCreationArchivePrefetcher.TenantBusinessArchive;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantTableRouteService.PeriodBusinessScope;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/** 结账命令先持久化，再由真实原主事务执行；确认回滚后才收尾原失败。 */
@Service
public final class AccountingPeriodCloseCoordinator {
    private final AccountingPeriodService periods;
    private final PrimaryTransactionContexts transactions;
    private final TransactionTemplate transaction;
    private final DataSource source;
    private final com.fms.wecom.WecomNoticeBindingService bindings;
    private final PlatformCreationArchivePrefetcher archivePrefetcher;
    private final FinancialReportService reports;

    public AccountingPeriodCloseCoordinator(AccountingPeriodService periods, PrimaryTransactionContexts transactions,
            PlatformTransactionManager manager, DataSource source, com.fms.wecom.WecomNoticeBindingService bindings,
            PlatformCreationArchivePrefetcher archivePrefetcher, FinancialReportService reports) {
        this.periods=periods;this.transactions=transactions;this.source=source;this.bindings=bindings;
        this.archivePrefetcher = archivePrefetcher;
        this.reports = reports;
        this.transaction=new TransactionTemplate(manager);
        this.transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public AccountingPeriodResponse close(String periodId) {
        requireOutside();
        try (Command command=new Command(periodId,transactions)) {
            transactions.execute(transaction,status -> {periods.beginCloseCommand(command);return null;});
            requireOutside();
            try {
                return withResultArchive(command, true, archive -> {
                    try (var prepared = bindings.preparePeriod(command)) {
                        return periods.executeCloseCommand(command, prepared, archive);
                    }
                });
            } catch (BusinessException failure) {
                requireOutside();
                if (!command.capturedFailure(failure)) throw failure;
                finishFailure(command);
                throw failure;
            }
        }
    }

    private void finishFailure(Command command) {
        command.requireFailureRollback();
        try {
            withResultArchive(command, false, archive -> {
                try (var prepared = bindings.preparePeriod(command)) {
                    periods.finishCloseFailure(command, prepared, archive);
                    return null;
                }
            });
        } catch (BusinessException | IllegalArgumentException rejected) {
            // 当前资格或写入前置拒绝只说明收尾未确认。
            throw invalid();
        }
    }

    public AccountingPeriodResponse reverseClose(String periodId) {
        requireOutside();
        var plan = transactions.execute(transaction, status -> {
            var current = periods.prepareReverseClose(periodId);
            return reports.planPeriodVoid(current.tenantCode(), current.year(), current.month());
        });
        return withArchiveRetry(() -> {
            reports.prefetchPeriodVoid(plan);
            return plan;
        }, archive -> periods.reverseClose(periodId, archive), null);
    }

    private <T> T withResultArchive(Command command, boolean original, Function<TenantBusinessArchive, T> work) {
        return withArchiveRetry(() -> archivePrefetcher.prefetchPeriodCloseResult(command), work,
            () -> command.resetAfterArchiveRollback(original));
    }

    private <A, T> T withArchiveRetry(Supplier<A> prefetch, Function<A, T> work, Runnable resetAfterRollback) {
        for (int attempt = 1; ; attempt++) {
            requireOutside();
            var archive = prefetch.get();
            var completion = new AtomicInteger(-1);
            try {
                T result = transactions.execute(transaction, status -> {
                    TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                        @Override public void afterCompletion(int status) { completion.set(status); }
                    });
                    return work.apply(archive);
                });
                requireOutside();
                if (completion.get() != TransactionSynchronization.STATUS_COMMITTED) throw invalid();
                return result;
            } catch (ArchiveSnapshotChanged changed) {
                requireOutside();
                if (completion.get() != TransactionSynchronization.STATUS_ROLLED_BACK || attempt == 3) throw changed;
                if (resetAfterRollback != null) resetAfterRollback.run();
            }
        }
    }

    private void requireOutside() {
        if(TransactionSynchronizationManager.isActualTransactionActive()
                || TransactionSynchronizationManager.isSynchronizationActive()
                || TransactionSynchronizationManager.hasResource(source))throw invalid();
    }
    private static TenantLifecycleFenceException invalid(){return new TenantLifecycleFenceException("结账命令来源、结果或事务不可核");}

    /** 仅协调器构造，且只可由同一线程的原结账调用消费。 */
    public static final class Command implements AutoCloseable {
        private final Thread owner=Thread.currentThread();
        private final org.springframework.security.core.context.SecurityContext security = SecurityContextHolder.getContext();
        private final org.springframework.security.core.Authentication authentication = security.getAuthentication();
        private final org.springframework.web.context.request.RequestAttributes request = RequestContextHolder.getRequestAttributes();
        private final String periodId;private final byte[] periodBytes,commandId;
        private final PrimaryTransactionContexts transactions;
        private long tenantId,actor;private String tenantCode;private int year,month;
        private int completion=-1;private boolean active=true,started,executing,resultIssued;
        private PeriodBusinessScope originalScope;
        private Failure failure;
        private Command(String periodId,PrimaryTransactionContexts transactions) {
            if(periodId==null || periodId.isBlank() || !StandardCharsets.UTF_8.newEncoder().canEncode(periodId))throw invalid();
            byte[] period=periodId.getBytes(StandardCharsets.UTF_8);
            if(period.length==0 || period.length>256)throw invalid();
            UUID id=UUID.randomUUID();
            this.commandId=ByteBuffer.allocate(16).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array();
            this.periodId=periodId;this.periodBytes=period;this.transactions=java.util.Objects.requireNonNull(transactions);
        }
        void require(){if(!active || owner!=Thread.currentThread())throw invalid();}
        public void requireSourcePreparation(){require();if(!started || tenantId<=0 || actor<=0 || tenantCode==null)throw invalid();}
        public long sourceTenantId(){requireSourcePreparation();return tenantId;}
        public String sourceTenantCode(){requireSourcePreparation();return tenantCode;}
        public void requireArchiveSource() {
            requireSourcePreparation();
            if (SecurityContextHolder.getContext() != security || authentication == null
                || security.getAuthentication() != authentication || !authentication.isAuthenticated()
                || !(authentication.getPrincipal() instanceof JwtUserPrincipal principal) || principal.isCrossTenant()
                || principal.userId() != actor || !tenantCode.equals(principal.tenantCode())
                || !tenantCode.equals(principal.homeTenantCode()) || RequestContextHolder.getRequestAttributes() != request
                || !(request instanceof ServletRequestAttributes servlet) || servlet.getRequest() == null) throw invalid();
        }

        public AuditEventIdentity archiveIdentity() {
            requireArchiveSource();
            return new AuditEventIdentity("period.close-result.v1", java.util.HexFormat.of().formatHex(commandId), null);
        }

        private void resetAfterArchiveRollback(boolean original) {
            require();
            if (!resultIssued || !executing || completion != TransactionSynchronization.STATUS_ROLLED_BACK
                || original != (failure == null)) throw invalid();
            resultIssued = false;
            if (original) {
                executing = false;
                completion = -1;
            }
        }

        public void requireForSource(PeriodBusinessScope scope){requireSourcePreparation();requireBound(scope,null);}
        void bind(PeriodBusinessScope scope,AccountingPeriodRecord period) {
            require();if(started || executing || scope==null || period==null || !periodId.equals(period.id())
                || period.year()<=0 || period.month()<1 || period.month()>12
                || !scope.getTenantCode().equals(period.tenantCode()))throw invalid();
            tenantId=scope.getCloseCommandTenantId();tenantCode=scope.getTenantCode();
            actor=scope.getCloseCommandActor();year=period.year();month=period.month();
            if(tenantId<=0 || actor<=0)throw invalid();
        }
        void markStarted(){require();if(started || tenantId<=0 || actor<=0)throw invalid();started=true;}
        void beginOriginal(PeriodBusinessScope scope,AccountingPeriodRecord period) {
            requireBound(scope,period);if(!started || executing || completion!=-1)throw invalid();executing=true;
            if(!TransactionSynchronizationManager.isSynchronizationActive())throw invalid();
            originalScope = scope;
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCompletion(int status) {
                    completion = status;
                    originalScope = null;
                }
            });
        }
        void captureFailure(PeriodBusinessScope scope,AccountingPeriodRecord period,BusinessException cause) {
            requireBound(scope,period);
            if(!executing || failure!=null || cause==null || cause.getMessage()==null
                    || cause.getMessage().isBlank())throw invalid();
            failure=new Failure(cause,period.status());
        }
        void requireDecemberYearCreation(PeriodBusinessScope scope, AccountingPeriodRecord december) {
            requireBound(scope, december);
            if (scope != originalScope || !started || !executing || completion != -1 || resultIssued || failure != null
                || month != 12 || !"已结账".equals(december.status())) throw invalid();
        }
        boolean capturedFailure(BusinessException cause) {
            require();
            return failure != null && failure.cause() == cause;
        }
        void requireFailureRollback() {
            require();
            if (failure == null || completion != TransactionSynchronization.STATUS_ROLLED_BACK) throw invalid();
        }
        void requireBound(PeriodBusinessScope scope,AccountingPeriodRecord period) {
            require();if(scope==null || tenantId<=0 || actor<=0 || !tenantCode.equals(scope.getTenantCode())
                    || tenantId!=scope.getCloseCommandTenantId() || actor!=scope.getCloseCommandActor()
                    || period!=null && (!periodId.equals(period.id()) || year!=period.year() || month!=period.month()))throw invalid();
        }
        void requirePending(AccountingPeriodCloseCommandMapper.CommandRow row) {
            require();if(row==null || !Arrays.equals(commandId,row.commandId()) || !Arrays.equals(periodBytes,row.periodId())
                || !Long.valueOf(actor).equals(row.actor()) || !Integer.valueOf(year).equals(row.year())
                || !Integer.valueOf(month).equals(row.month()) || !"PENDING".equals(row.state())
                || row.failureCode()!=null || row.failureReason()!=null || row.originalStatus()!=null
                || row.completedAt()!=null || !Long.valueOf(1).equals(row.revision()))throw invalid();
        }
        ResultProof issueResult(PeriodBusinessScope scope,AccountingPeriodCloseCommandMapper.CommandRow row,boolean success) {
            requireBound(scope,null);
            if(resultIssued || !executing || row==null || !Arrays.equals(commandId,row.commandId())
                    || !Arrays.equals(periodBytes,row.periodId()) || !Long.valueOf(actor).equals(row.actor())
                    || !Integer.valueOf(year).equals(row.year()) || !Integer.valueOf(month).equals(row.month())
                    || row.completedAt()==null || !Long.valueOf(2).equals(row.revision())
                    || !(success?"SUCCEEDED":"FAILED").equals(row.state()))throw invalid();
            if(success) {
                if(failure!=null || row.failureCode()!=null || row.failureReason()!=null || row.originalStatus()!=null)throw invalid();
            } else {
                Failure known=failure();
                if(!Integer.valueOf(known.cause.code()).equals(row.failureCode())
                        || !known.cause.getMessage().equals(row.failureReason()) || !java.util.Objects.equals(known.originalStatus,row.originalStatus()))throw invalid();
            }
            String occurredAtIso = row.completedAt().toInstant(java.time.ZoneOffset.UTC)
                .truncatedTo(java.time.temporal.ChronoUnit.SECONDS).toString();
            var original=transactions.requireCurrent();
            try {scope.requireClosePrimaryTransaction(original);resultIssued=true;return new ResultProof(this,scope,original,success,occurredAtIso);}
            catch(RuntimeException | Error failure){original.close();throw failure;}
        }
        String periodId(){require();return periodId;}byte[] periodBytes(){require();return periodBytes.clone();}
        byte[] commandId(){require();return commandId.clone();}long actor(){require();return actor;}
        long tenantId(){require();return tenantId;}int year(){require();return year;}int month(){require();return month;}
        Failure failure() {
            requireFailureRollback();
            return failure;
        }
        String eventKey(boolean success){require();return (success?"closing-completed:":"closing-failed:")+java.util.HexFormat.of().formatHex(commandId);}
        @Override public void close(){active=false;}
    }
    /** 仅由已回读的真实命令结果在该原主事务生成；不接受请求指定来源。 */
    @com.fasterxml.jackson.annotation.JsonIgnoreType
    public static final class ResultProof implements AutoCloseable {
        private final Command command;private final PeriodBusinessScope scope;
        private final PrimaryTransactionContexts.CurrentTransaction original;private final boolean success;
        private final String occurredAtIso;
        private boolean active=true;
        private boolean auditClaimed;
        private ResultProof(Command command,PeriodBusinessScope scope,
                PrimaryTransactionContexts.CurrentTransaction original,boolean success,String occurredAtIso) {
            this.command=command;this.scope=scope;this.original=original;this.success=success;
            this.occurredAtIso=occurredAtIso;
        }
        public void requireCurrent() {
            if(!active)throw invalid();command.requireBound(scope,null);scope.requireClosePrimaryTransaction(original);
        }
        public PeriodBusinessScope sourceScope(){requireCurrent();return scope;}
        public void requireForCommand(Command expected){requireCurrent();if(command!=expected)throw invalid();}
        public boolean succeeded(){requireCurrent();return success;}
        public String eventKey(){requireCurrent();return command.eventKey(success);}
        public String periodId(){requireCurrent();return command.periodId();}
        public long actorUserId(){requireCurrent();return command.actor();}
        public long tenantId(){requireCurrent();return command.tenantId();}
        public String commandReference(){requireCurrent();return java.util.HexFormat.of().formatHex(command.commandId());}
        public String occurredAtIso(){requireCurrent();return occurredAtIso;}
        public AuditEventIdentity claimAuditSource() {
            requireCurrent();
            if (auditClaimed) throw invalid();
            auditClaimed=true;
            return command.archiveIdentity();
        }
        public boolean isSucceeded(){return succeeded();}public String getEventKey(){return eventKey();}
        public String getPeriodId(){return periodId();}public long getActorUserId(){return actorUserId();}
        public String getCommandReference(){return commandReference();}
        @Override public void close(){active=false;original.close();}
        @Override public String toString(){return "会计期间结账原结果";}
    }
    record Failure(BusinessException cause,String originalStatus) { }
}
