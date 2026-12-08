package com.fms.wecom;

import com.fms.auth.PrimaryTransactionContexts;
import com.fms.auth.AuthService;
import com.fms.common.exception.BusinessException;
import com.fms.auth.IdentityQualificationState;
import com.fms.auth.IdentityQualificationState.Baseline;
import com.fms.auth.IdentityQualificationState.Domain;
import com.fms.auth.IdentityQualificationState.Mode;
import com.fms.auth.IdentityQualificationState.Target;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.Connection;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.TransactionAwareDataSourceProxy;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 预认证尝试及同事务协议身份消费；不直接签发系统会话。 */
public final class WecomLoginAttempts {
    private static final Duration LIFETIME = Duration.ofMinutes(5);
    private static final String UNAVAILABLE = "本次扫码尝试不可用，请重新发起";
    private final PrimaryTransactionContexts transactions;
    private final TransactionTemplate template;
    private final DataSource dataSource;
    private final Repository repository;
    private final CurrentApplications applications;
    private final Clock clock;
    private final SecureRandom random;

    WecomLoginAttempts(PrimaryTransactionContexts transactions, PlatformTransactionManager manager, DataSource dataSource,
        Repository repository, CurrentApplications applications, Clock clock, SecureRandom random) {
        this.transactions = Objects.requireNonNull(transactions);
        if (!(manager instanceof DataSourceTransactionManager jdbc)) {
            throw new IllegalArgumentException("扫码尝试需要原主JDBC事务管理器");
        }
        DataSource primarySource = Objects.requireNonNull(jdbc.getDataSource());
        if (dataSource != primarySource && !(dataSource instanceof TransactionAwareDataSourceProxy proxy
            && proxy.getTargetDataSource() == primarySource)) {
            throw new IllegalArgumentException("扫码尝试数据源与原主事务不一致");
        }
        this.template = new TransactionTemplate(manager);
        template.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.dataSource = primarySource;
        this.repository = Objects.requireNonNull(repository);
        this.applications = Objects.requireNonNull(applications);
        this.clock = Objects.requireNonNull(clock);
        this.random = Objects.requireNonNull(random);
    }

    IssuedAttempt issue(String trustedEntryReference) {
        requireText(trustedEntryReference);
        return inTransaction((connection, context) -> {
            ApplicationBinding binding = applications.resolve(connection, context, trustedEntryReference);
            requireCurrent(context, connection);
            if (binding == null || !binding.entryReference().equals(trustedEntryReference)) throw unavailable();
            PreparedAttempt prepared=prepare(binding, null);
            insert(connection,context,prepared.row());
            return new IssuedAttempt(prepared.row().id(),prepared.state(),prepared.row().expiresAt());
        });
    }

    WecomAuthUrlResponse issueAuthorizationUrl(String trustedEntryReference,WecomConfigurationRegistrations registrations) {
        var pending = issueAuthorization(trustedEntryReference, registrations, null, null, null);
        return new WecomAuthUrlResponse(pending.url());
    }

    RecoveryAuthorization issueRecoveryAuthorization(String entryReference, WecomConfigurationRegistrations registrations,
            String requestId, AuthService authentication, String callbackReference) {
        var pending = issueAuthorization(entryReference, registrations, requestId, authentication, callbackReference);
        return new RecoveryAuthorization(pending.url(), pending.row().expiresAt());
    }

    private PendingAuthorization issueAuthorization(String trustedEntryReference,
            WecomConfigurationRegistrations registrations, String requestId, AuthService authentication, String callbackReference) {
        requireText(trustedEntryReference);
        if(registrations==null)throw unavailable();
        PendingAuthorization pending=inTransaction((connection,context) -> {
            AuthorizationApplication target=applications.resolveForAuthorization(connection,context,trustedEntryReference,registrations);
            requireCurrent(context,connection);
            if(target==null || !trustedEntryReference.equals(target.binding().entryReference()))throw unavailable();
            if (callbackReference != null && !callbackReference.equals(target.binding().callbackReference())) throw unavailable();
            RecoveryBinding recovery = authentication == null ? null
                : authentication.lockWecomRecoveryRequest(connection, context, requestId, null);
            PreparedAttempt prepared=prepare(target.binding(), recovery);
            String url="https://login.work.weixin.qq.com/wwlogin/sso/login?login_type=CorpApp&appid="+encode(target.corpId())
                +"&agentid="+encode(target.agentId())+"&redirect_uri="+encode(target.callbackUri())+"&state="+encode(prepared.state());
            URI.create(url);
            insert(connection,context,prepared.row());
            return new PendingAuthorization(url,prepared.row());
        });
        if(!pending.row().validAt(now()))throw unavailable();
        return pending;
    }

    private PreparedAttempt prepare(ApplicationBinding binding, RecoveryBinding recovery) {
        byte[] nonce=new byte[32];random.nextBytes(nonce);
        String state=Base64.getUrlEncoder().withoutPadding().encodeToString(nonce);
        Instant issuedAt=now();
        var purpose = recovery == null ? Purpose.LOGIN : Purpose.PASSWORD_RECOVERY;
        var row=new AttemptRow(UUID.randomUUID(),binding,purpose,verifier(nonce),issuedAt,issuedAt.plus(LIFETIME),Phase.ISSUED,0,null,AttemptFormat.QUAL_V1,null,recovery);
        return new PreparedAttempt(row,state);
    }

    private void insert(Connection connection,PrimaryTransactionContexts.CurrentTransaction context,AttemptRow row) {
        requireCurrent(context,connection);
        if(repository.insert(connection,context,row)!=1)throw unavailable();
        requireCurrent(context,connection);
    }

    private static String encode(String value) {return URLEncoder.encode(value,StandardCharsets.UTF_8);}

    @com.fasterxml.jackson.annotation.JsonIgnoreType
    private record PreparedAttempt(AttemptRow row,String state) {
        @Override public String toString(){return "PreparedAttempt[扫码材料已隐藏]";}
    }
    @com.fasterxml.jackson.annotation.JsonIgnoreType
    private record PendingAuthorization(String url,AttemptRow row) {
        @Override public String toString(){return "PendingAuthorization[授权链接已隐藏]";}
    }

    record RecoveryAuthorization(String authorizationUrl, Instant expiresAt) {
        @Override public String toString() { return "RecoveryAuthorization[授权链接已隐藏]"; }
    }

    ExchangeClaim claim(String state, String trustedCallbackReference) {
        return claim(state, trustedCallbackReference, null, Purpose.LOGIN, null);
    }

    ExchangeClaim claimForExchange(String state, String trustedCallbackReference, WecomConfigurationRegistrations registrations) {
        if (registrations == null) throw unavailable();
        return claim(state, trustedCallbackReference, registrations, Purpose.LOGIN, null);
    }

    ExchangeClaim claimRecovery(String state, String callback, WecomConfigurationRegistrations registrations, AuthService authentication) {
        return claim(state, callback, Objects.requireNonNull(registrations), Purpose.PASSWORD_RECOVERY, Objects.requireNonNull(authentication));
    }

    private ExchangeClaim claim(String state, String trustedCallbackReference, WecomConfigurationRegistrations registrations,
            Purpose purpose, AuthService authentication) {
        byte[] hash;
        try { hash = parseVerifier(state); }
        catch (RuntimeException invalid) { throw rejected(purpose); }
        requireText(trustedCallbackReference);
        return inTransaction((connection, context) -> {
            List<AttemptRow> candidates = repository.findByVerifier(connection, context, hash.clone());
            requireCurrent(context, connection);
            if (candidates == null || candidates.size() != 1 || candidates.get(0) == null) throw rejected(purpose);
            AttemptRow candidate = candidates.get(0);
            if (!candidate.matches(hash) || candidate.purpose() != purpose || candidate.format() != AttemptFormat.QUAL_V1
                || !candidate.binding().callbackReference().equals(trustedCallbackReference)) throw rejected(purpose);
            // 生命周期SQL/JVM→双域资格锚→模块/配置→尝试，禁止在配置之后反取资格锁。
            try (QualifiedApplication qualified = applications.resolveQualified(connection, context,
                    candidate.binding().entryReference(), registrations, Mode.READ)) {
                if (qualified == null) throw unavailable();
                ExchangeApplication application = qualified.exchange();
                if (registrations != null && application == null) throw unavailable();
                ApplicationBinding current = qualified.binding();
                requireCurrent(context, connection);
                if (!candidate.binding().equals(current)) throw rejected(purpose);
                var capture = new QualificationCapture(qualified.qualifications().capture(Domain.publicIdentity()),
                    qualified.qualifications().capture(Domain.tenant(current.tenantId())));
                if (!qualified.qualifications().unchanged(Target.tenantCommon(Domain.tenant(current.tenantId())), capture.tenantBaseline())) throw unavailable();
                if (authentication != null) {
                    authentication.lockWecomRecoveryRequest(connection, context, null, candidate.recovery());
                }
                AttemptRow locked = repository.lock(connection, context, candidate.id());
                requireCurrent(context, connection);
                if (locked == null || !locked.sameFacts(candidate) || locked.phase() != Phase.ISSUED) throw rejected(purpose);
                Instant now = now();
                if (!locked.validAt(now)) throw rejected(purpose);
                AttemptRow next = locked.claimed(now, capture.persisted());
                if (repository.compareAndSet(connection, context, locked, next) != 1) throw unavailable();
                requireCurrent(context, connection);
                return new ExchangeClaim(this, repository, next, application, capture);
            }
        });
    }

    Phase complete(ExchangeClaim claim, ExchangeOutcome outcome) {
        return complete(claim, outcome, null, null, null, null).phase();
    }

    Phase completeResponse(ExchangeClaim claim, WecomLoginIdentityProtocol.Response response) {
        if (response == null || !response.isFor(claim)) throw unavailable();
        return complete(claim, response.outcome(), response.receivedAt(), null, null, null).phase();
    }

    <T> T completeIdentity(ExchangeClaim claim, WecomLoginIdentityProtocol.Response response, IdentityConsumer<T> consumer) {
        return completeIdentity(claim, response, consumer, null);
    }

    <T> T completeRecoveryIdentity(ExchangeClaim claim, WecomLoginIdentityProtocol.Response response,
            AuthService authentication, IdentityConsumer<T> consumer) {
        if (claim == null || claim.purpose() != Purpose.PASSWORD_RECOVERY) throw rejected(Purpose.PASSWORD_RECOVERY);
        return completeIdentity(claim, response, consumer, Objects.requireNonNull(authentication));
    }

    private <T> T completeIdentity(ExchangeClaim claim, WecomLoginIdentityProtocol.Response response,
            IdentityConsumer<T> consumer, AuthService authentication) {
        if (response == null || !response.isFor(claim) || consumer == null) throw unavailable();
        Completion<T> result = complete(claim, response.outcome(), response.receivedAt(), response, consumer, authentication);
        if (result.phase() != Phase.EXCHANGED || result.value() == null) throw rejected(claim.purpose());
        return result.value();
    }

    /** 仅本次已提交首次验证预留可重入；重新持资格锚并核原完成尝试，不签登录用途以外能力。 */
    <T> T completeFirstVerification(ExchangeClaim claim, WecomLoginIdentityProtocol.Response response,
            WecomManualReview.Reservation reservation, IdentityConsumer<T> consumer) {
        if (claim == null || claim.owner != this || claim.repository != repository || response == null
            || !response.isFor(claim) || consumer == null || reservation == null
            || !claim.completionStarted.get()) throw unavailable();
        reservation.claimCompletion(claim, response);
        return inTransaction((connection, context) -> {
            try (QualifiedApplication qualified = applications.resolveQualified(connection, context,
                    claim.row.binding().entryReference(), null, Mode.WRITE)) {
                if (qualified == null || !claim.row.binding().equals(qualified.binding())) throw unavailable();
                AttemptRow locked = repository.lock(connection, context, claim.row.id());
                if (locked == null || !locked.sameFacts(claim.row) || locked.phase() != Phase.EXCHANGED
                    || locked.revision() != 2 || !Objects.equals(locked.consumedAt(), claim.row.consumedAt())
                    || !Objects.equals(locked.qualifications(), claim.capture.persisted()) || !locked.validAt(now())
                    || !qualified.qualifications().hasComparableEpoch(claim.capture.publicBaseline())
                    || !qualified.qualifications().hasComparableEpoch(claim.capture.tenantBaseline())
                    || !qualified.qualifications().unchanged(Target.tenantCommon(Domain.tenant(locked.binding().tenantId())),
                        claim.capture.tenantBaseline())) throw unavailable();
                var identity = new VerifiedWecomIdentity(this, claim, response, connection, context,
                    qualified.qualifications(), qualified.sessionPolicy());
                try {
                    T value = consumer.consume(connection, context, identity);
                    identity.requireUsable(true);
                    if (value == null) throw unavailable();
                    return value;
                } finally { identity.active = false; }
            }
        });
    }

    private <T> Completion<T> complete(ExchangeClaim claim, ExchangeOutcome outcome, Instant receivedAt,
            WecomLoginIdentityProtocol.Response response, IdentityConsumer<T> consumer, AuthService authentication) {
        if (claim == null || claim.owner != this || claim.repository != repository || outcome == null
            || !claim.completionStarted.compareAndSet(false, true)) throw unavailable();
        return inTransaction((connection, context) -> {
            Mode mode = claim.purpose() == Purpose.LOGIN && consumer != null && outcome == ExchangeOutcome.RESPONSE_RECEIVED
                ? Mode.WRITE : Mode.READ;
            try (QualifiedApplication qualified = applications.resolveQualified(connection, context,
                    claim.row.binding().entryReference(), null, mode)) {
                ApplicationBinding current = qualified == null ? null : qualified.binding();
                requireCurrent(context, connection);
                if (authentication != null && qualified != null && claim.binding().equals(current)) {
                    authentication.lockWecomRecoveryRequest(connection, context, null, claim.row.recovery());
                }
                AttemptRow locked = repository.lock(connection, context, claim.row.id());
                requireCurrent(context, connection);
                if (locked == null || !locked.sameFacts(claim.row) || locked.phase() != Phase.EXCHANGING
                    || locked.revision() != claim.row.revision()
                    || !Objects.equals(locked.consumedAt(), claim.row.consumedAt())
                    || !Objects.equals(locked.qualifications(), claim.capture.persisted())
                    || !Objects.equals(locked.qualifications(), claim.row.qualifications())) throw unavailable();
                Instant now = now();
                if (receivedAt != null && now.isBefore(receivedAt)) throw unavailable();
                Phase result = switch (outcome) {
                    case UNKNOWN -> Phase.UNKNOWN;
                    case REJECTED -> Phase.REJECTED;
                    case RESPONSE_RECEIVED -> qualified != null && locked.binding().equals(current) && locked.validAt(now)
                        && !now.isBefore(locked.consumedAt())
                        && qualified.qualifications().hasComparableEpoch(claim.capture.publicBaseline())
                        && qualified.qualifications().hasComparableEpoch(claim.capture.tenantBaseline())
                        && qualified.qualifications().unchanged(Target.tenantCommon(Domain.tenant(current.tenantId())), claim.capture.tenantBaseline())
                            ? Phase.EXCHANGED : Phase.REJECTED;
                };
                if (repository.compareAndSet(connection, context, locked, locked.transition(result, now)) != 1) throw unavailable();
                requireCurrent(context, connection);
                T value = null;
                if (result == Phase.EXCHANGED && consumer != null) {
                    var identity = new VerifiedWecomIdentity(this, claim, response, connection, context,qualified.qualifications(),qualified.sessionPolicy());
                    try {
                        value = consumer.consume(connection, context, identity);
                        identity.requireUsable(true);
                        if (value == null) throw unavailable();
                    } finally { identity.active = false; }
                }
                requireCurrent(context, connection);
                return new Completion<>(result, value);
            }
        });
    }

    /** 固定受信认证消费者，只执行同连接本地逻辑，不提前外发返回值。 */
    interface IdentityConsumer<T> {
        T consume(Connection connection, PrimaryTransactionContexts.CurrentTransaction context, VerifiedWecomIdentity identity);
    }

    private record Completion<T>(Phase phase, T value) {}

    /** 只有实际协议完成端能构造；用途为本事务认证消费，不是会话或跨事务授权。 */
    @com.fasterxml.jackson.annotation.JsonIgnoreType
    public static final class VerifiedWecomIdentity {
        private final WecomLoginAttempts issuer;
        private final ExchangeClaim claim;
        private final WecomLoginIdentityProtocol.Response response;
        private final Connection connection;
        private final PrimaryTransactionContexts.CurrentTransaction context;
        private final IdentityQualificationState.Window qualifications;
        private final WecomSessionPolicy sessionPolicy;
        private final Thread owner = Thread.currentThread();
        private final AtomicBoolean consumed = new AtomicBoolean();
        private volatile boolean active = true;

        private VerifiedWecomIdentity(WecomLoginAttempts issuer, ExchangeClaim claim, WecomLoginIdentityProtocol.Response response,
                Connection connection, PrimaryTransactionContexts.CurrentTransaction context,IdentityQualificationState.Window qualifications,WecomSessionPolicy sessionPolicy) {
            this.issuer = issuer; this.claim = claim; this.response = response; this.connection = connection; this.context = context;
            this.qualifications = Objects.requireNonNull(qualifications);
            this.sessionPolicy = Objects.requireNonNull(sessionPolicy);
            requireUsable(false);
        }

        public void consume(DataSource expectedSource, Connection expectedConnection,
                PrimaryTransactionContexts.CurrentTransaction expectedContext) {
            requireUsable(false);
            if (expectedSource != issuer.dataSource || expectedConnection != connection || expectedContext != context
                || !consumed.compareAndSet(false, true)) { active = false; throw unavailable(); }
            requireUsable(true);
        }

        /** 只比原来源引用，不读取或改变活性，也不授予认证或成员权限。 */
        public boolean matchesTransactionReferences(DataSource expectedSource,Connection expectedConnection,
                PrimaryTransactionContexts.CurrentTransaction expectedContext) {
            return Thread.currentThread()==owner && expectedSource==issuer.dataSource
                && expectedConnection==connection && expectedContext==context;
        }

        /** 完整活性校验；引用匹配布尔本身不证明认证或原事务仍有效。 */
        public void requireConsumedIn(DataSource expectedSource,Connection expectedConnection,
                PrimaryTransactionContexts.CurrentTransaction expectedContext) {
            requireUsable(true);
            if (expectedSource != issuer.dataSource || expectedConnection != connection || expectedContext != context) {
                active=false; throw unavailable();
            }
        }

        void requireConsumedIn(PrimaryTransactionContexts transactions, Connection expectedConnection,
                PrimaryTransactionContexts.CurrentTransaction expectedContext) {
            if (!transactions.usesDataSource(issuer.dataSource)) { active = false; throw unavailable(); }
            requireConsumedIn(issuer.dataSource, expectedConnection, expectedContext);
        }

        /** 只核已存在绑定的历史变化；稳定ID仍须由原锁定员工行给出。 */
        public void requireUnchangedExistingBinding(long employeeId,long userId) {
            requireUsable(true);
            try {
                Domain tenant=Domain.tenant(tenantId());
                if (!qualifications.unchanged(Target.tenantCommon(tenant),claim.capture.tenantBaseline())
                    || !qualifications.unchanged(Target.employeeWx(tenant,wxUserId()),claim.capture.tenantBaseline())
                    || !qualifications.unchanged(Target.employee(tenant,employeeId),claim.capture.tenantBaseline())
                    || !qualifications.unchanged(Target.member(tenant,userId),claim.capture.tenantBaseline())
                    || !qualifications.unchanged(Target.publicUser(userId),claim.capture.publicBaseline())) throw unavailable();
                requireUsable(true);
            } catch (RuntimeException | Error failure) { active=false; throw unavailable(); }
        }

        /** 未绑定待审只比较已锁本企共同资格、原企微标识和实际员工，不伪造公共用户。 */
        public void requireUnchangedUnboundEmployee(long employeeId) {
            requireUsable(true);
            try {
                if (employeeId <= 0) throw unavailable();
                Domain tenant = Domain.tenant(tenantId());
                if (!qualifications.unchanged(Target.tenantCommon(tenant), claim.capture.tenantBaseline())
                    || !qualifications.unchanged(Target.employeeWx(tenant, wxUserId()), claim.capture.tenantBaseline())
                    || !qualifications.unchanged(Target.employee(tenant, employeeId), claim.capture.tenantBaseline())) {
                    throw unavailable();
                }
                requireUsable(true);
            } catch (RuntimeException | Error failure) { active = false; throw unavailable(); }
        }

        private void requireUsable(boolean requireConsumed) {
            try {
                if (!active || Thread.currentThread() != owner || requireConsumed && !consumed.get()) throw unavailable();
                requireCurrent(context, connection);
                Instant now = issuer.now();
                if (!claim.row.validAt(now) || now.isBefore(claim.row.consumedAt()) || now.isBefore(response.receivedAt())
                    || !response.isFor(claim) || response.outcome() != ExchangeOutcome.RESPONSE_RECEIVED) throw unavailable();
            } catch (RuntimeException invalid) { active = false; throw unavailable(); }
        }

        public long tenantId() { requireUsable(true); return claim.binding().tenantId(); }
        public String tenantCode() { requireUsable(true); return claim.application.entry().tenantCode(); }
        public String entryReference() { requireUsable(true); return claim.binding().entryReference(); }
        public String applicationReference() { requireUsable(true); return claim.binding().applicationReference(); }
        public byte[] sourceCorpId() {
            requireUsable(true);
            return claim.application.corpId().getBytes(java.nio.charset.StandardCharsets.UTF_8);
        }
        public byte[] sourceAgentId() {
            requireUsable(true);
            return claim.application.agentId().getBytes(java.nio.charset.StandardCharsets.UTF_8);
        }
        public byte[] sourceIdentityEpoch() {
            requireUsable(true);
            UUID epoch=claim.binding().sourceIdentityEpoch();
            return epoch==null?null:java.nio.ByteBuffer.allocate(16).putLong(epoch.getMostSignificantBits())
                .putLong(epoch.getLeastSignificantBits()).array();
        }
        public long configRevision() { requireUsable(true); return claim.binding().configRevision(); }
        public UUID attemptId() { requireUsable(true); return response.attemptId(); }
        public Purpose purpose() { requireUsable(true); return response.purpose(); }
        RecoveryBinding recovery() { requireUsable(true); return claim.row.recovery(); }
        Instant expiresAt() { requireUsable(true); return claim.row.expiresAt(); }
        public Instant receivedAt() { requireUsable(true); return response.receivedAt(); }
        public String wxUserId() { requireUsable(true); return response.memberUserId(); }
        public WecomSessionPolicy sessionPolicy() {requireUsable(true);return sessionPolicy;}
        public Instant observedCurrentTime() {
            requireUsable(true);Instant observed=issuer.now();
            if(!claim.row.validAt(observed) || observed.isBefore(claim.row.consumedAt()) || observed.isBefore(response.receivedAt())) {
                active=false;throw unavailable();
            }
            return observed;
        }
        @com.fasterxml.jackson.annotation.JsonValue
        @Override public String toString() { return "VerifiedWecomIdentity[仅本事务一次认证消费]"; }
    }

    private <T> T inTransaction(Work<T> work) {
        var completion = new AtomicInteger(-1);
        try {
            T committedResult = transactions.execute(template, status -> {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override public void afterCompletion(int status) { completion.set(status); }
                });
                Connection connection = DataSourceUtils.getConnection(dataSource);
                try (var context = transactions.requireCurrent()) {
                    requireCurrent(context, connection);
                    T result = work.run(connection, context);
                    requireCurrent(context, connection);
                    return result;
                } finally {
                    DataSourceUtils.releaseConnection(connection, dataSource);
                }
            });
            if (completion.get() != TransactionSynchronization.STATUS_COMMITTED) throw unavailable();
            return committedResult;
        } catch (BusinessException failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw unavailable();
        }
    }

    private static void requireCurrent(PrimaryTransactionContexts.CurrentTransaction context, Connection connection) {
        context.assertBound(connection);
    }

    private Instant now() { return clock.instant().truncatedTo(ChronoUnit.MICROS); }

    private static byte[] parseVerifier(String state) {
        if (state == null || state.length() != 43) throw unavailable();
        try {
            byte[] nonce = Base64.getUrlDecoder().decode(state);
            if (nonce.length != 32 || !Base64.getUrlEncoder().withoutPadding().encodeToString(nonce).equals(state)) throw unavailable();
            return verifier(nonce);
        } catch (IllegalArgumentException failure) {
            throw unavailable();
        }
    }

    private static byte[] verifier(byte[] nonce) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(nonce);
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("扫码安全校验能力不可用");
        }
    }

    QualifiedApplication openRecoverySource(Connection connection, PrimaryTransactionContexts.CurrentTransaction context,
            String entryReference, WecomConfigurationRegistrations registrations) {
        var current = applications.resolveQualified(connection, context, entryReference, registrations, Mode.READ);
        if (current == null) throw rejected(Purpose.PASSWORD_RECOVERY);
        return current;
    }

    AttemptRow lockRecoveryAttempt(Connection connection, PrimaryTransactionContexts.CurrentTransaction context,
            UUID id, QualifiedApplication application, RecoveryBinding recovery) {
        AttemptRow row = repository.lock(connection, context, id);
        if (row == null || row.purpose() != Purpose.PASSWORD_RECOVERY || !recovery.equals(row.recovery())
            || row.phase() != Phase.EXCHANGED || row.revision() != 2 || !row.validAt(now())
            || !row.binding().equals(application.binding())) throw rejected(Purpose.PASSWORD_RECOVERY);
        return row;
    }

    static void requireUnchangedRecoveryBinding(AttemptRow attempt, QualifiedApplication application,
            String wxUserId, long employeeId, long userId) {
        var tenant = Domain.tenant(attempt.binding().tenantId());
        var baseline = attempt.qualifications();
        var publicBaseline = Baseline.restore(Domain.publicIdentity(), uuidBytes(baseline.publicEpoch()), baseline.publicSequence());
        var tenantBaseline = Baseline.restore(tenant, uuidBytes(baseline.tenantEpoch()), baseline.tenantSequence());
        var window = application.qualifications();
        if (!window.unchanged(Target.tenantCommon(tenant), tenantBaseline)
            || !window.unchanged(Target.employeeWx(tenant, wxUserId), tenantBaseline)
            || !window.unchanged(Target.employee(tenant, employeeId), tenantBaseline)
            || !window.unchanged(Target.member(tenant, userId), tenantBaseline)
            || !window.unchanged(Target.publicUser(userId), publicBaseline)) throw rejected(Purpose.PASSWORD_RECOVERY);
    }

    static byte[] uuidBytes(UUID id) {
        return java.nio.ByteBuffer.allocate(16).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array();
    }

    private static void requireText(String value) {
        if (value == null || value.isBlank() || !StandardCharsets.UTF_8.newEncoder().canEncode(value)) throw unavailable();
    }

    private static IllegalStateException unavailable() { return new IllegalStateException(UNAVAILABLE); }

    static RuntimeException rejected(Purpose purpose) {
        return purpose == Purpose.PASSWORD_RECOVERY
            ? new BusinessException(1103, "本次恢复验证未通过", org.springframework.http.HttpStatus.FORBIDDEN) : unavailable();
    }

    public enum Purpose { LOGIN, PASSWORD_RECOVERY }
    public record RecoveryBinding(long requestId, long requestRevision, long userId) {
        public RecoveryBinding {
            if (requestId <= 0 || requestRevision <= 0 || userId <= 0) throw unavailable();
        }
    }
    enum Phase { ISSUED, EXCHANGING, EXCHANGED, REJECTED, UNKNOWN }
    /** 收到外部响应仍不等于外部身份已验证。 */
    enum ExchangeOutcome { RESPONSE_RECEIVED, REJECTED, UNKNOWN }

    record ApplicationBinding(long tenantId, String entryReference, String applicationReference,
        String callbackReference, long configRevision, UUID sourceIdentityEpoch) {
        ApplicationBinding(long tenantId,String entryReference,String applicationReference,String callbackReference,long configRevision) {
            this(tenantId,entryReference,applicationReference,callbackReference,configRevision,null);
        }
        ApplicationBinding {
            if (tenantId <= 0 || configRevision <= 0) throw unavailable();
            if (sourceIdentityEpoch != null && sourceIdentityEpoch.equals(new UUID(0, 0))) throw unavailable();
            requireText(entryReference);
            requireText(applicationReference);
            requireText(callbackReference);
        }
    }

    enum AttemptFormat { LEGACY, QUAL_V1 }

    /** 与领取CAS一次冻结的双域值；不提供从历史行恢复外调能力的构造入口。 */
    record QualificationBaseline(UUID publicEpoch, long publicSequence, UUID tenantEpoch, long tenantSequence) {
        QualificationBaseline {
            if (publicEpoch == null || publicEpoch.equals(new UUID(0, 0)) || tenantEpoch == null || tenantEpoch.equals(new UUID(0, 0))
                || publicSequence < 0 || tenantSequence < 0) throw unavailable();
        }
        @com.fasterxml.jackson.annotation.JsonValue @Override public String toString() { return "扫码资格基线[内部比较值]"; }
    }

    private record QualificationCapture(Baseline publicBaseline, Baseline tenantBaseline) {
        QualificationBaseline persisted() {
            var pub = java.nio.ByteBuffer.wrap(publicBaseline.epoch()); var tenant = java.nio.ByteBuffer.wrap(tenantBaseline.epoch());
            return new QualificationBaseline(new UUID(pub.getLong(), pub.getLong()), publicBaseline.sequence(),
                new UUID(tenant.getLong(), tenant.getLong()), tenantBaseline.sequence());
        }
    }

    record AttemptRow(UUID id, ApplicationBinding binding, Purpose purpose, byte[] stateVerifier,
        Instant issuedAt, Instant expiresAt, Phase phase, long revision, Instant consumedAt,
        AttemptFormat format, QualificationBaseline qualifications, RecoveryBinding recovery) {
        AttemptRow(UUID id, ApplicationBinding binding, Purpose purpose, byte[] stateVerifier,
                Instant issuedAt, Instant expiresAt, Phase phase, long revision, Instant consumedAt) {
            this(id,binding,purpose,stateVerifier,issuedAt,expiresAt,phase,revision,consumedAt,AttemptFormat.LEGACY,null,null);
        }
        AttemptRow(UUID id, ApplicationBinding binding, Purpose purpose, byte[] stateVerifier,
                Instant issuedAt, Instant expiresAt, Phase phase, long revision, Instant consumedAt,
                AttemptFormat format, QualificationBaseline qualifications) {
            this(id,binding,purpose,stateVerifier,issuedAt,expiresAt,phase,revision,consumedAt,format,qualifications,null);
        }
        AttemptRow {
            if (id == null || binding == null || purpose == null || stateVerifier == null || stateVerifier.length != 32
                || issuedAt == null || expiresAt == null || phase == null
                || !Duration.between(issuedAt, expiresAt).equals(LIFETIME)) throw unavailable();
            if (phase == Phase.ISSUED ? revision != 0 || consumedAt != null
                : revision != (phase == Phase.EXCHANGING ? 1 : 2) || consumedAt == null
                    || consumedAt.isBefore(issuedAt) || !consumedAt.isBefore(expiresAt)) throw unavailable();
            if (format == null || format == AttemptFormat.LEGACY && qualifications != null
                || format == AttemptFormat.QUAL_V1 && (phase == Phase.ISSUED ? qualifications != null : qualifications == null)) throw unavailable();
            if ((purpose == Purpose.PASSWORD_RECOVERY) != (recovery != null)
                || recovery != null && format != AttemptFormat.QUAL_V1) throw unavailable();
            stateVerifier = stateVerifier.clone();
        }
        @Override public byte[] stateVerifier() { return stateVerifier.clone(); }
        @Override public String toString() { return "AttemptRow[扫码安全材料已隐藏]"; }
        private boolean matches(byte[] hash) { return MessageDigest.isEqual(stateVerifier, hash); }
        private boolean validAt(Instant now) { return now != null && !now.isBefore(issuedAt) && now.isBefore(expiresAt); }
        // 只比较不可变绑定，状态、修订及消费时刻由调用方另外核对。
        boolean sameFacts(AttemptRow other) {
            return id.equals(other.id) && binding.equals(other.binding) && purpose == other.purpose
                && issuedAt.equals(other.issuedAt) && expiresAt.equals(other.expiresAt) && matches(other.stateVerifier)
                && format == other.format && Objects.equals(recovery, other.recovery);
        }
        private AttemptRow claimed(Instant now, QualificationBaseline baseline) {
            if (format != AttemptFormat.QUAL_V1 || phase != Phase.ISSUED || baseline == null) throw unavailable();
            return new AttemptRow(id,binding,purpose,stateVerifier,issuedAt,expiresAt,Phase.EXCHANGING,revision+1,now,format,baseline,recovery);
        }
        private AttemptRow transition(Phase next, Instant now) {
            return new AttemptRow(id, binding, purpose, stateVerifier, issuedAt, expiresAt, next, revision + 1,
                phase == Phase.ISSUED ? now : consumedAt,format,qualifications,recovery);
        }
    }

    record IssuedAttempt(UUID attemptId, String state, Instant expiresAt) {
        @Override public String toString() { return "IssuedAttempt[一次性扫码材料已隐藏]"; }
    }

    static final class ExchangeClaim {
        private final WecomLoginAttempts owner;
        private final Repository repository;
        private final AttemptRow row;
        private final ExchangeApplication application;
        private final QualificationCapture capture;
        private final AtomicBoolean completionStarted = new AtomicBoolean();
        private final AtomicBoolean exchangeStarted = new AtomicBoolean();
        private ExchangeClaim(WecomLoginAttempts owner, Repository repository, AttemptRow row, ExchangeApplication application, QualificationCapture capture) {
            this.owner = owner;
            this.repository = repository;
            this.row = row;
            this.application = application;
            this.capture = capture;
        }
        ExchangeApplication beginExchange() {
            if (application == null || row.format() != AttemptFormat.QUAL_V1 || row.qualifications() == null
                || !row.qualifications().equals(capture.persisted()) || !exchangeStarted.compareAndSet(false, true)) throw unavailable();
            assertExchangeCurrent();
            return application;
        }
        void assertExchangeCurrent() {
            Instant now = owner.now();
            if (!exchangeStarted.get() || completionStarted.get() || !row.validAt(now)
                || now.isBefore(row.consumedAt())) throw unavailable();
        }
        ExchangeApplication exchangeApplication() {
            assertExchangeCurrent();
            return application;
        }
        Instant observedResponseAt() {
            Instant observed = owner.now();
            if (!exchangeStarted.get() || completionStarted.get() || observed.isBefore(row.consumedAt())) throw unavailable();
            // 到期的已收响应仍保留来源事实，最终资格由锁内完成步骤判断。
            return observed;
        }
        UUID attemptId() { return row.id(); }
        ApplicationBinding binding() { return row.binding(); }
        Purpose purpose() { return row.purpose(); }
        @Override public String toString() { return "ExchangeClaim[一次性换码资格]"; }
    }

    /** 当前提供方须在本主事务中先核并锁生命周期及配置；不可用时返回null。 */
    interface CurrentApplications {
        ApplicationBinding resolve(Connection connection, PrimaryTransactionContexts.CurrentTransaction context,
            String trustedEntryReference);
        default AuthorizationApplication resolveForAuthorization(Connection connection,PrimaryTransactionContexts.CurrentTransaction context,
                String trustedEntryReference,WecomConfigurationRegistrations registrations) {throw unavailable();}
        default ExchangeApplication resolveForExchange(Connection connection, PrimaryTransactionContexts.CurrentTransaction context,
                String trustedEntryReference, WecomConfigurationRegistrations registrations) { throw unavailable(); }
        default QualifiedApplication resolveQualified(Connection connection, PrimaryTransactionContexts.CurrentTransaction context,
                String trustedEntryReference, WecomConfigurationRegistrations registrations, Mode mode) { throw unavailable(); }
    }

    /** 只有原应用锁序内取得的资格窗口；关闭不释放原事务的SQL锁。 */
    record QualifiedApplication(ApplicationBinding binding, ExchangeApplication exchange,
            IdentityQualificationState.Window qualifications,WecomSessionPolicy sessionPolicy) implements AutoCloseable {
        QualifiedApplication {
            Objects.requireNonNull(binding); Objects.requireNonNull(qualifications);
            Objects.requireNonNull(sessionPolicy);
            if (exchange != null && !binding.equals(exchange.binding())) throw unavailable();
        }
        @Override public void close() { qualifications.close(); }
        @com.fasterxml.jackson.annotation.JsonValue @Override public String toString() { return "当前应用资格窗口"; }
    }

    /** 仅本次已提交领取的锁内快照；秘密引用不构成配置权限或已验证身份。 */
    @com.fasterxml.jackson.annotation.JsonIgnoreType
    record ExchangeApplication(ApplicationBinding binding, JdbcWecomCurrentApplications.RegisteredEntry entry,
            String corpId, String agentId, String secretReference) {
        ExchangeApplication {
            if (binding == null || entry == null || binding.tenantId() != entry.tenantId()
                || !binding.entryReference().equals(entry.entryReference())
                || !binding.callbackReference().equals(entry.callbackReference())) throw unavailable();
            requireText(corpId); requireText(agentId); requireText(secretReference);
        }
        @com.fasterxml.jackson.annotation.JsonValue
        @Override public String toString() { return "ExchangeApplication[本次应用凭据引用已隐藏]"; }
    }

    /** 本次解析的非秘密链接材料；不签权限，也不改变尝试的持久绑定。 */
    @com.fasterxml.jackson.annotation.JsonIgnoreType
    record AuthorizationApplication(ApplicationBinding binding,String corpId,String agentId,String callbackUri) {
        AuthorizationApplication {
            if(binding==null)throw unavailable();
            requireText(corpId);requireText(agentId);requireText(callbackUri);
            if(!agentId.matches("[0-9]+"))throw unavailable();
            try {
                URI uri=URI.create(callbackUri);
                if(!("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
                    || uri.getHost()==null || uri.getRawUserInfo()!=null || uri.getRawFragment()!=null)throw unavailable();
                if(uri.getRawQuery()!=null)for(String item:uri.getRawQuery().split("&",-1)) {
                    String name=URLDecoder.decode(item.split("=",2)[0],StandardCharsets.UTF_8);
                    if(name.equals("code") || name.equals("state"))throw unavailable();
                }
            }catch(RuntimeException invalid){throw unavailable();}
        }
        @Override public String toString(){return "AuthorizationApplication[本次授权链接材料]";}
    }

    /** 公共安全域持久接口；实现必须使用传入主连接，正文和校验材料均不得输出。 */
    interface Repository {
        int insert(Connection connection, PrimaryTransactionContexts.CurrentTransaction context, AttemptRow row);
        List<AttemptRow> findByVerifier(Connection connection, PrimaryTransactionContexts.CurrentTransaction context, byte[] hash);
        AttemptRow lock(Connection connection, PrimaryTransactionContexts.CurrentTransaction context, UUID id);
        int compareAndSet(Connection connection, PrimaryTransactionContexts.CurrentTransaction context, AttemptRow expected, AttemptRow next);
    }

    private interface Work<T> {
        T run(Connection connection, PrimaryTransactionContexts.CurrentTransaction context);
    }
}
