package com.fms.wecom;

import com.fms.auth.PrimaryTransactionContexts;
import com.fms.common.exception.BusinessException;
import com.fms.tenant.TenantTableGroupProvisioner;
import com.fms.wecom.WecomLoginAttempts.Purpose;
import com.fms.wecom.WecomLoginAttempts.RecoveryBinding;
import com.fms.wecom.WecomRecoveryProofMapper.Proof;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.Connection;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.UUID;
import org.apache.ibatis.session.ExecutorType;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/** 公共密码恢复专用一次性证明，与原扫码尝试共享五分钟窗口。 */
@Component
public final class WecomRecoveryProofs {
    private final PrimaryTransactionContexts transactions;
    private final SqlSessionTemplate sessions;
    private final WecomLoginEmployeeReader employees;
    private final ObjectProvider<WecomLoginAttempts> availableAttempts;
    private final WecomConfigurationRegistrations registrations;
    private final SecureRandom random = new SecureRandom();

    public WecomRecoveryProofs(PrimaryTransactionContexts transactions, SqlSessionTemplate sessions,
            TenantTableGroupProvisioner tables, ObjectProvider<WecomLoginAttempts> availableAttempts,
            WecomConfigurationRegistrations registrations) {
        this.transactions = transactions;
        this.sessions = sessions;
        this.employees = new WecomLoginEmployeeReader(transactions, sessions, tables);
        this.availableAttempts = availableAttempts;
        this.registrations = registrations;
    }

    record Verified(String verificationToken, Instant expiresAt) {
        @Override public String toString() { return "企微恢复证明响应[一次性材料已隐藏]"; }
    }

    Verified issue(WecomLoginAttempts.VerifiedWecomIdentity identity, WecomLoginEmployeeReader.CurrentEmployeeBinding employee,
            String credentialVersion, Connection connection, PrimaryTransactionContexts.CurrentTransaction context) {
        identity.requireConsumedIn(transactions, connection, context);
        employee.requireFor(identity);
        if (identity.purpose() != Purpose.PASSWORD_RECOVERY || !employee.enabled() || employee.userId() == null) throw rejected();
        RecoveryBinding binding = identity.recovery();
        if (employee.userId() != binding.userId()) throw rejected();
        byte[] wxUserId = identity.wxUserId().getBytes(StandardCharsets.UTF_8);
        if (wxUserId.length > 512 || identity.wxUserId().codePointCount(0, identity.wxUserId().length()) > 128) throw unavailable();
        byte[] raw = new byte[32];
        random.nextBytes(raw);
        try {
            var proof = new Proof(WecomLoginAttempts.uuidBytes(identity.attemptId()), binding.requestId(), binding.requestRevision(),
                binding.userId(), credentialVersion, verifier(raw), identity.tenantId(), employee.employeeId(), wxUserId,
                identity.observedCurrentTime().toString(), identity.expiresAt().toString(), "ISSUED", 1);
            if (mapper(connection, context, "insert").insert(WecomLoginAttempts.uuidBytes(UUID.randomUUID()), proof) != 1) throw unavailable();
            return new Verified(Base64.getUrlEncoder().withoutPadding().encodeToString(raw), identity.expiresAt());
        } finally { Arrays.fill(raw, (byte) 0); }
    }

    /** 只预锁持久证明所指的真实应用来源；调用者下一步先锁请求再锁证明。 */
    public HeldProof open(String token, long requestId, Connection connection,
            PrimaryTransactionContexts.CurrentTransaction original) {
        byte[] verifier = tokenVerifier(token);
        var reference = mapper(connection, original, "find").find(verifier, requestId);
        if (reference == null) throw rejected();
        var attempts = availableAttempts.getIfAvailable();
        if (attempts == null) throw unavailable();
        var qualified = attempts.openRecoverySource(connection, original, text(reference.entryReference()), registrations);
        return new HeldProof(connection, original, reference, attempts, qualified, verifier);
    }

    @com.fasterxml.jackson.annotation.JsonIgnoreType
    public final class HeldProof implements AutoCloseable {
        private final Connection connection;
        private final PrimaryTransactionContexts.CurrentTransaction original;
        private final WecomRecoveryProofMapper.Reference reference;
        private final WecomLoginAttempts attempts;
        private final WecomLoginAttempts.QualifiedApplication qualified;
        private final byte[] verifier;
        private final Thread owner = Thread.currentThread();
        private Proof proof;
        private String wxUserId;
        private Instant expiresAt;
        private boolean checked;
        private boolean closed;

        private HeldProof(Connection connection, PrimaryTransactionContexts.CurrentTransaction original,
                WecomRecoveryProofMapper.Reference reference, WecomLoginAttempts attempts,
                WecomLoginAttempts.QualifiedApplication qualified, byte[] verifier) {
            this.connection = connection;
            this.original = original;
            this.reference = reference;
            this.attempts = attempts;
            this.qualified = qualified;
            this.verifier = verifier;
        }

        public void lock(RecoveryBinding binding, String requestCredentialVersion) {
            requireBound();
            if (proof != null) throw unavailable();
            var attempt = attempts.lockRecoveryAttempt(connection, original, uuid(reference.attemptId()), qualified, binding);
            var current = mapper(connection, original, "lock").lock(reference.id());
            if (current == null || current.verifier() == null || !MessageDigest.isEqual(verifier, current.verifier())
                || !Arrays.equals(reference.attemptId(), current.attemptId()) || !"ISSUED".equals(current.state())
                || current.revision() != 1 || current.requestId() != binding.requestId()
                || current.requestRevision() != binding.requestRevision() || current.userId() != binding.userId()
                || current.tenantId() != attempt.binding().tenantId() || current.employeeId() <= 0
                || current.wxUserId() == null || !requestCredentialVersion.equals(current.credentialVersion())) throw rejected();
            expiresAt = Instant.parse(current.expiresAt());
            Instant issuedAt = Instant.parse(current.issuedAt());
            if (!expiresAt.equals(attempt.expiresAt()) || issuedAt.isBefore(attempt.consumedAt())
                || !issuedAt.isBefore(expiresAt) || !Instant.now().isBefore(expiresAt)) throw rejected();
            wxUserId = text(current.wxUserId());
            WecomLoginAttempts.requireUnchangedRecoveryBinding(attempt, qualified, wxUserId, current.employeeId(), current.userId());
            proof = current;
            employees.requireRecoveryEmployee(this, connection, original);
            checked = true;
        }

        void requireBound() {
            if (closed || Thread.currentThread() != owner) throw unavailable();
            original.assertBound(connection);
        }

        String sourceTenantCode() { requireBound(); return qualified.exchange().entry().tenantCode(); }
        String wxUserId() { requireBound(); return wxUserId; }
        long employeeId() { requireBound(); return proof.employeeId(); }
        long userId() { requireBound(); return proof.userId(); }
        public long sourceTenantId() {
            requireBound();
            if (!checked) throw unavailable();
            return proof.tenantId();
        }

        public void consume() {
            requireBound();
            if (!checked || !Instant.now().isBefore(expiresAt)) throw rejected();
            if (mapper(connection, original, "consume").consume(reference.id()) != 1) throw rejected();
            checked = false;
        }

        @Override public void close() {
            requireBound();
            closed = true;
            qualified.close();
        }

        @Override public String toString() { return "HeldProof[原恢复事务内部]"; }
    }

    private WecomRecoveryProofMapper mapper(Connection connection, PrimaryTransactionContexts.CurrentTransaction original, String operation) {
        original.assertBound(connection);
        var configuration = sessions.getSqlSessionFactory().getConfiguration();
        var environment = configuration.getEnvironment();
        if (environment == null || !(environment.getTransactionFactory() instanceof SpringManagedTransactionFactory)
            || sessions.getExecutorType() != ExecutorType.SIMPLE || !transactions.usesDataSource(environment.getDataSource())) throw unavailable();
        original.assertBound(sessions.getConnection());
        var statement = configuration.getMappedStatement(WecomRecoveryProofMapper.class.getName() + "." + operation);
        if (statement.getStatementLog().isDebugEnabled() || statement.getStatementLog().isTraceEnabled()) throw unavailable();
        return sessions.getMapper(WecomRecoveryProofMapper.class);
    }

    private static byte[] tokenVerifier(String token) {
        if (token == null || !token.matches("[A-Za-z0-9_-]{43}")) throw rejected();
        byte[] raw = Base64.getUrlDecoder().decode(token);
        try {
            if (raw.length != 32 || !token.equals(Base64.getUrlEncoder().withoutPadding().encodeToString(raw))) throw rejected();
            return verifier(raw);
        } finally { Arrays.fill(raw, (byte) 0); }
    }

    private static byte[] verifier(byte[] raw) {
        try { return MessageDigest.getInstance("SHA-256").digest(raw); }
        catch (NoSuchAlgorithmException unavailable) { throw unavailable(); }
    }

    private static UUID uuid(byte[] bytes) {
        if (bytes == null || bytes.length != 16) throw unavailable();
        var value = ByteBuffer.wrap(bytes);
        return new UUID(value.getLong(), value.getLong());
    }

    private static String text(byte[] bytes) {
        if (bytes == null || bytes.length == 0 || bytes.length > 512) throw unavailable();
        try {
            String value = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
            if (value.isBlank()) throw unavailable();
            return value;
        } catch (CharacterCodingException invalid) { throw unavailable(); }
    }

    static BusinessException unavailable() { return new BusinessException(1107, "恢复验证状态暂不可核", HttpStatus.SERVICE_UNAVAILABLE); }
    static BusinessException rejected() { return new BusinessException(1103, "本次恢复验证未通过", HttpStatus.FORBIDDEN); }
}
