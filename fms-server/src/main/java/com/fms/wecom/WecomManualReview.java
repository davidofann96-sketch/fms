package com.fms.wecom;

import com.fasterxml.jackson.annotation.JsonIgnoreType;
import com.fms.auth.PrimaryTransactionContexts;
import com.fms.notice.NoticeService;
import com.fms.tenant.TenantCodeValidator;
import com.fms.tenant.TenantTableGroupProvisioner;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.sql.DataSource;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 03真实首次验证预留、结算及未绑定员工待审核；不建立用户或成员。 */
@Service
@org.springframework.context.annotation.Lazy
public final class WecomManualReview {
    private static final int FAILURE_BUDGET = 3;
    private static final long WINDOW_SECONDS = 5 * 60L;
    private final PrimaryTransactionContexts transactions;
    private final SqlSessionTemplate sessions;
    private final TenantTableGroupProvisioner tables;
    private final JdbcWecomCurrentApplications applications;
    private final WecomFileSecretVersions secrets;
    private final ObjectProvider<NoticeService> notices;
    private final DataSource source;
    private final WecomLoginEmployeeReader employees;

    public WecomManualReview(PrimaryTransactionContexts transactions, SqlSessionTemplate sessions,
            TenantTableGroupProvisioner tables, JdbcWecomCurrentApplications applications,
            WecomFileSecretVersions secrets, ObjectProvider<NoticeService> notices, DataSource source) {
        this.transactions = Objects.requireNonNull(transactions); this.sessions = Objects.requireNonNull(sessions);
        this.tables = Objects.requireNonNull(tables); this.applications = Objects.requireNonNull(applications);
        this.secrets = Objects.requireNonNull(secrets); this.notices = Objects.requireNonNull(notices);
        this.source = Objects.requireNonNull(source);
        this.employees = new WecomLoginEmployeeReader(transactions, sessions, tables);
    }

    Reservation reserve(WecomLoginAttempts.ExchangeClaim claim, WecomLoginIdentityProtocol.Response response,
            WecomLoginAttempts.VerifiedWecomIdentity identity, WecomLoginEmployeeReader.CurrentEmployeeBinding employee,
            Connection connection, PrimaryTransactionContexts.CurrentTransaction original) {
        requireBound(connection, original);
        if (claim == null || response == null || !response.isFor(claim) || identity == null || employee == null
            || !identity.attemptId().equals(claim.attemptId()) || identity.purpose() != WecomLoginAttempts.Purpose.LOGIN
            || !identity.wxUserId().equals(response.memberUserId())) throw unavailable();
        identity.requireConsumedIn(source, connection, original); employee.requireFor(identity);
        if (!employee.enabled() || employee.userId() != null) throw unavailable();
        identity.requireUnchangedUnboundEmployee(employee.employeeId());
        var snapshot = applications.freezeFirstScan(identity, connection, original);
        if (snapshot.firstScanMode() != WecomFirstScanMode.manual_review
            || snapshot.verifyMode() != WecomVerifyMode.enterprise_code || snapshot.verificationReference() == null) throw unavailable();
        String table = fixedTable(snapshot.tenantCode(), "wecom_first_verification_budget",
            "sql/migrations/tenant-table-groups/V1_1_13__wecom_first_verification_budget.sql",
            Set.of("wx_user_id", "source_identity_epoch", "window_started_at_iso", "first_failure_at_iso",
                "window_revision", "failures", "inflight", "create_time", "update_time"));
        Instant now = identity.observedCurrentTime();
        Budget before = lockBudget(connection, table, snapshot);
        if (before == null) {
            insertBudget(connection, table, snapshot, now.toString());
            before = lockBudget(connection, table, snapshot);
        }
        if (before == null) throw unavailable();
        Budget window = before;
        Instant deadline = (before.firstFailure() == null ? before.started() : before.firstFailure()).plusSeconds(WINDOW_SECONDS);
        if (!now.isBefore(deadline)) {
            if (before.revision() == Long.MAX_VALUE) throw unavailable();
            window = new Budget(now, null, before.revision() + 1, 0, 0);
        }
        if (window.failures() + window.inflight() >= FAILURE_BUDGET) throw unavailable();
        Budget reserved = new Budget(window.started(), window.firstFailure(), window.revision(), window.failures(), window.inflight() + 1);
        updateBudget(connection, table, snapshot, before, reserved);
        try (var update = connection.prepareStatement("UPDATE wecom_login_attempt SET first_verification_state=?,"
                + "first_verification_window_started_at_iso=?,first_verification_window_revision=? "
                + "WHERE id=? AND tenant_id=? AND purpose=? AND state=? AND revision=2 AND source_identity_epoch=? "
                + "AND first_verification_state IS NULL AND first_verification_window_started_at_iso IS NULL "
                + "AND first_verification_window_revision IS NULL")) {
            update.setBytes(1, ascii("RESERVED")); update.setString(2, reserved.started().toString());
            update.setLong(3, reserved.revision()); update.setBytes(4, uuid(snapshot.attemptId()));
            update.setLong(5, snapshot.tenantId()); update.setBytes(6, ascii("LOGIN"));
            update.setBytes(7, ascii("EXCHANGED")); update.setBytes(8, snapshot.sourceIdentityEpoch());
            if (update.executeUpdate() != 1 || update.getWarnings() != null) throw unavailable();
        } catch (SQLException failure) { throw unavailable(); }
        if (!reserved.equals(lockBudget(connection, table, snapshot))) throw unavailable();
        requireAttemptReservation(connection, snapshot, reserved, "RESERVED");
        identity.requireUnchangedUnboundEmployee(employee.employeeId());
        requireBound(connection, original);
        return new Reservation(this, claim, response, snapshot, employee.employeeId(), reserved.started(), reserved.revision());
    }

    CodeResult verify(Reservation reservation, String candidate) {
        if (reservation == null || reservation.owner != this || candidate == null || candidate.isBlank()
            || !StandardCharsets.UTF_8.newEncoder().canEncode(candidate)) throw unavailable();
        boolean accepted = secrets.useForFirstVerification(reservation, material -> {
            byte[] expected = null, supplied = null;
            try {
                var encoded = StandardCharsets.UTF_8.newEncoder().encode(java.nio.CharBuffer.wrap(material));
                expected = new byte[encoded.remaining()]; encoded.get(expected);
                if (encoded.hasArray()) Arrays.fill(encoded.array(), (byte) 0);
                supplied = candidate.getBytes(StandardCharsets.UTF_8);
                return MessageDigest.isEqual(expected, supplied);
            } catch (java.nio.charset.CharacterCodingException invalid) { throw unavailable(); }
            finally { if (expected != null) Arrays.fill(expected, (byte) 0); if (supplied != null) Arrays.fill(supplied, (byte) 0); }
        });
        return new CodeResult(reservation, accepted);
    }

    boolean finish(Reservation reservation, CodeResult result, WecomLoginAttempts.VerifiedWecomIdentity identity,
            Connection connection, PrimaryTransactionContexts.CurrentTransaction original) {
        requireBound(connection, original);
        if (reservation == null || reservation.owner != this || result == null || result.reservation != reservation
            || !result.claimed.compareAndSet(false, true) || identity == null) throw unavailable();
        identity.consume(source, connection, original);
        applications.revalidateFirstScan(reservation.snapshot, identity, connection, original);
        if (!identity.attemptId().equals(reservation.snapshot.attemptId())
            || identity.tenantId() != reservation.snapshot.tenantId()
            || !Arrays.equals(identity.sourceIdentityEpoch(), reservation.snapshot.sourceIdentityEpoch())) throw unavailable();
        var employee = employees.lockCurrent(identity, connection, original).orElseThrow(WecomManualReview::unavailable);
        employee.requireFor(identity);
        if (employee.employeeId() != reservation.employeeId || employee.userId() != null || !employee.enabled()) throw unavailable();
        identity.requireUnchangedUnboundEmployee(employee.employeeId());
        String budgetTable = fixedTable(reservation.snapshot.tenantCode(), "wecom_first_verification_budget",
            "sql/migrations/tenant-table-groups/V1_1_13__wecom_first_verification_budget.sql",
            Set.of("wx_user_id", "source_identity_epoch", "window_started_at_iso", "first_failure_at_iso",
                "window_revision", "failures", "inflight", "create_time", "update_time"));
        requireAttemptReservation(connection, reservation.snapshot, reservation.budgetIdentity(), "RESERVED");
        Budget before = lockBudget(connection, budgetTable, reservation.snapshot);
        Instant now = identity.observedCurrentTime();
        if (before == null || before.revision() != reservation.windowRevision || !before.started().equals(reservation.windowStarted)
            || before.inflight() <= 0 || !now.isBefore((before.firstFailure() == null ? before.started() : before.firstFailure())
                .plusSeconds(WINDOW_SECONDS))) throw unavailable();
        Budget after = result.accepted
            ? new Budget(before.started(), null, before.revision(), 0, before.inflight() - 1)
            : new Budget(before.started(), before.firstFailure() == null ? now : before.firstFailure(), before.revision(),
                before.failures() + 1, before.inflight() - 1);
        if (after.failures() > FAILURE_BUDGET) throw unavailable();
        updateBudget(connection, budgetTable, reservation.snapshot, before, after);
        String state = result.accepted ? "CONSUMED" : "FAILED";
        settleAttempt(connection, reservation.snapshot, before, state);
        requireAttemptReservation(connection, reservation.snapshot, before, state);
        if (!after.equals(lockBudget(connection, budgetTable, reservation.snapshot))) throw unavailable();
        if (!result.accepted) { requireBound(connection, original); return false; }
        String table = fixedTable(reservation.snapshot.tenantCode(), "wecom_binding_review",
            "sql/migrations/tenant-table-groups/V1_1_12__wecom_binding_review.sql",
            Set.of("id", "employee_id", "source_attempt_id", "source_config_revision", "source_identity_epoch",
                "verification_mode", "state", "revision", "requested_at_iso", "create_time", "update_time"));
        Pending pending = lockPending(connection, table, employee.employeeId());
        if (pending == null) {
            var notified = new AtomicBoolean();
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void beforeCommit(boolean readOnly) {
                    if (readOnly || !notified.get()) throw unavailable();
                }
            });
            long id = insertPending(connection, table, reservation, now);
            pending = lockPending(connection, table, employee.employeeId());
            if (pending == null || pending.id() != id || pending.revision() != 1
                || !Arrays.equals(pending.attemptId(), uuid(reservation.snapshot.attemptId()))
                || pending.configRevision() != reservation.snapshot.configRevision()
                || !Arrays.equals(pending.epoch(), reservation.snapshot.sourceIdentityEpoch())
                || !now.truncatedTo(ChronoUnit.MICROS).toString().equals(pending.requestedAt())) throw unavailable();
            identity.requireUnchangedUnboundEmployee(employee.employeeId());
            var proof = new PendingResult(source, connection, original, identity, reservation.snapshot, pending.id(), pending.revision(), employee.employeeId());
            NoticeService notice = notices.getIfAvailable();
            if (notice == null) throw unavailable();
            notice.publishWecomBindingPendingReview(proof);
            proof.requireCurrent(connection, original);
            notified.set(true);
        }
        requireBound(connection, original);
        return true;
    }

    private void requireBound(Connection connection, PrimaryTransactionContexts.CurrentTransaction original) {
        if (connection == null || original == null || sessions.getExecutorType() != org.apache.ibatis.session.ExecutorType.SIMPLE) throw unavailable();
        var environment = sessions.getSqlSessionFactory().getConfiguration().getEnvironment();
        if (environment == null || environment.getDataSource() != source
            || !(environment.getTransactionFactory() instanceof SpringManagedTransactionFactory)
            || sessions.getConnection() != connection) throw unavailable();
        original.assertBound(connection);
        try (var current = transactions.requireCurrent()) { current.assertBound(connection); }
    }

    private String fixedTable(String tenantCode, String logicalName, String sourceFile, Set<String> columns) {
        TenantCodeValidator.requireValid(tenantCode);
        if ("system".equalsIgnoreCase(tenantCode)) throw unavailable();
        String hash = tables.currentCatalogSha256();
        if (hash == null || !hash.matches("[A-Fa-f0-9]{64}")) throw unavailable();
        var matches = tables.fixedEnterpriseTables(tenantCode, hash).stream()
            .filter(table -> table != null && logicalName.equals(table.logicalName())).toList();
        if (matches.size() != 1) throw unavailable();
        var table = matches.getFirst();
        if (!(tenantCode.toLowerCase(Locale.ROOT) + "_" + logicalName).equals(table.physicalName())
            || !sourceFile.equals(table.definitionFile()) || !hash.equals(table.catalogSha256())
            || table.definitionSha256() == null || !table.definitionSha256().matches("[A-Fa-f0-9]{64}")
            || table.columns().size() != columns.size()
            || !table.columns().stream().map(TenantTableGroupProvisioner.FixedColumnDescriptor::name)
                .collect(java.util.stream.Collectors.toSet()).equals(columns)) throw unavailable();
        return table.physicalName();
    }

    private record Budget(Instant started, Instant firstFailure, long revision, int failures, int inflight) {
        private Budget {
            if (started == null || revision <= 0 || failures < 0 || failures > FAILURE_BUDGET
                || inflight < 0 || inflight > FAILURE_BUDGET || failures + inflight > FAILURE_BUDGET
                || (failures == 0) != (firstFailure == null) || firstFailure != null && firstFailure.isBefore(started)) throw unavailable();
        }
    }

    private static Budget lockBudget(Connection connection, String table, JdbcWecomCurrentApplications.FirstScanSnapshot snapshot) {
        try (var query = connection.prepareStatement("SELECT window_started_at_iso,first_failure_at_iso,window_revision,failures,inflight "
                + "FROM `" + table + "` WHERE wx_user_id=? AND source_identity_epoch=? FOR UPDATE")) {
            query.setBytes(1, snapshot.wxUserId()); query.setBytes(2, snapshot.sourceIdentityEpoch());
            try (var rows = query.executeQuery()) {
                if (!rows.next()) { if (rows.getWarnings() != null || query.getWarnings() != null) throw unavailable(); return null; }
                String started = rows.getString(1), first = rows.getString(2);
                long revision = rows.getLong(3); int failures = rows.getInt(4), inflight = rows.getInt(5);
                if (started == null || rows.next() || rows.getWarnings() != null || query.getWarnings() != null) throw unavailable();
                return new Budget(Instant.parse(started), first == null ? null : Instant.parse(first), revision, failures, inflight);
            }
        } catch (SQLException | java.time.DateTimeException failure) { throw unavailable(); }
    }

    private static void insertBudget(Connection connection, String table,
            JdbcWecomCurrentApplications.FirstScanSnapshot snapshot, String now) {
        try (var insert = connection.prepareStatement("INSERT INTO `" + table + "` "
                + "(wx_user_id,source_identity_epoch,window_started_at_iso,first_failure_at_iso,window_revision,failures,inflight) "
                + "VALUES (?,?,?,NULL,1,0,0)")) {
            insert.setBytes(1, snapshot.wxUserId()); insert.setBytes(2, snapshot.sourceIdentityEpoch()); insert.setString(3, now);
            if (insert.executeUpdate() != 1 || insert.getWarnings() != null) throw unavailable();
        } catch (SQLException failure) {
            if (failure.getErrorCode() != 1062 || !"23000".equals(failure.getSQLState())) throw unavailable();
        }
    }

    private static void updateBudget(Connection connection, String table, JdbcWecomCurrentApplications.FirstScanSnapshot snapshot,
            Budget before, Budget after) {
        try (var update = connection.prepareStatement("UPDATE `" + table + "` SET window_started_at_iso=?,first_failure_at_iso=?,"
                + "window_revision=?,failures=?,inflight=? WHERE wx_user_id=? AND source_identity_epoch=? "
                + "AND window_started_at_iso=? AND first_failure_at_iso <=> ? AND window_revision=? AND failures=? AND inflight=?")) {
            update.setString(1, after.started().toString()); update.setString(2, after.firstFailure() == null ? null : after.firstFailure().toString());
            update.setLong(3, after.revision()); update.setInt(4, after.failures()); update.setInt(5, after.inflight());
            update.setBytes(6, snapshot.wxUserId()); update.setBytes(7, snapshot.sourceIdentityEpoch());
            update.setString(8, before.started().toString()); update.setString(9, before.firstFailure() == null ? null : before.firstFailure().toString());
            update.setLong(10, before.revision()); update.setInt(11, before.failures()); update.setInt(12, before.inflight());
            if (update.executeUpdate() != 1 || update.getWarnings() != null) throw unavailable();
        } catch (SQLException failure) { throw unavailable(); }
    }

    private static void requireAttemptReservation(Connection connection, JdbcWecomCurrentApplications.FirstScanSnapshot snapshot,
            Budget budget, String expectedState) {
        try (var query = connection.prepareStatement("SELECT tenant_id,purpose,state,revision,source_identity_epoch,"
                + "first_verification_state,first_verification_window_started_at_iso,first_verification_window_revision "
                + "FROM wecom_login_attempt WHERE id=? LIMIT 2 FOR UPDATE")) {
            query.setBytes(1, uuid(snapshot.attemptId()));
            try (var rows = query.executeQuery()) {
                if (!rows.next() || rows.getLong(1) != snapshot.tenantId()
                    || !Arrays.equals(rows.getBytes(2), ascii("LOGIN")) || !Arrays.equals(rows.getBytes(3), ascii("EXCHANGED"))
                    || rows.getLong(4) != 2 || !Arrays.equals(rows.getBytes(5), snapshot.sourceIdentityEpoch())
                    || !Arrays.equals(rows.getBytes(6), ascii(expectedState))
                    || !budget.started().toString().equals(rows.getString(7)) || rows.getLong(8) != budget.revision()
                    || rows.next() || rows.getWarnings() != null || query.getWarnings() != null) throw unavailable();
            }
        } catch (SQLException failure) { throw unavailable(); }
    }

    private static void settleAttempt(Connection connection, JdbcWecomCurrentApplications.FirstScanSnapshot snapshot,
            Budget budget, String state) {
        if (!("FAILED".equals(state) || "CONSUMED".equals(state))) throw unavailable();
        try (var update = connection.prepareStatement("UPDATE wecom_login_attempt SET first_verification_state=? "
                + "WHERE id=? AND tenant_id=? AND purpose=? AND state=? AND revision=2 AND source_identity_epoch=? "
                + "AND first_verification_state=? AND first_verification_window_started_at_iso=? "
                + "AND first_verification_window_revision=?")) {
            update.setBytes(1, ascii(state)); update.setBytes(2, uuid(snapshot.attemptId())); update.setLong(3, snapshot.tenantId());
            update.setBytes(4, ascii("LOGIN")); update.setBytes(5, ascii("EXCHANGED"));
            update.setBytes(6, snapshot.sourceIdentityEpoch()); update.setBytes(7, ascii("RESERVED"));
            update.setString(8, budget.started().toString()); update.setLong(9, budget.revision());
            if (update.executeUpdate() != 1 || update.getWarnings() != null) throw unavailable();
        } catch (SQLException failure) { throw unavailable(); }
    }

    private record Pending(long id, long revision, byte[] attemptId, long configRevision, byte[] epoch,
            String verificationMode, String requestedAt) {
        private Pending {
            if (id <= 0 || revision <= 0 || attemptId == null || attemptId.length != 16 || configRevision <= 0
                || epoch == null || epoch.length != 16 || allZero(epoch) || !"enterprise_code".equals(verificationMode)
                || requestedAt == null) throw unavailable();
            Instant.parse(requestedAt); attemptId = attemptId.clone(); epoch = epoch.clone();
        }
        @Override public byte[] attemptId() { return attemptId.clone(); }
        @Override public byte[] epoch() { return epoch.clone(); }
    }

    private static Pending lockPending(Connection connection, String table, long employeeId) {
        try (var query = connection.prepareStatement("SELECT id,employee_id,source_attempt_id,source_config_revision,"
                + "source_identity_epoch,verification_mode,state,revision,requested_at_iso FROM `" + table
                + "` WHERE employee_id=? LIMIT 2 FOR UPDATE")) {
            query.setLong(1, employeeId);
            try (var rows = query.executeQuery()) {
                if (!rows.next()) { if (rows.getWarnings() != null || query.getWarnings() != null) throw unavailable(); return null; }
                long id = rows.getLong(1), actualEmployee = rows.getLong(2); byte[] attempt = rows.getBytes(3);
                long revision = rows.getLong(4); byte[] epoch = rows.getBytes(5);
                String mode = rows.getString(6), state = rows.getString(7); long pendingRevision = rows.getLong(8);
                String requested = rows.getString(9);
                if (actualEmployee != employeeId || !"PENDING".equals(state) || rows.next()
                    || rows.getWarnings() != null || query.getWarnings() != null) throw unavailable();
                return new Pending(id, pendingRevision, attempt, revision, epoch, mode, requested);
            }
        } catch (SQLException | java.time.DateTimeException failure) { throw unavailable(); }
    }

    private static long insertPending(Connection connection, String table, Reservation reservation, Instant now) {
        try (var insert = connection.prepareStatement("INSERT INTO `" + table + "` "
                + "(employee_id,source_attempt_id,source_config_revision,source_identity_epoch,verification_mode,state,revision,requested_at_iso) "
                + "VALUES (?,?,?,?,'enterprise_code','PENDING',1,?)", Statement.RETURN_GENERATED_KEYS)) {
            insert.setLong(1, reservation.employeeId); insert.setBytes(2, uuid(reservation.snapshot.attemptId()));
            insert.setLong(3, reservation.snapshot.configRevision()); insert.setBytes(4, reservation.snapshot.sourceIdentityEpoch());
            insert.setString(5, now.truncatedTo(ChronoUnit.MICROS).toString());
            if (insert.executeUpdate() != 1 || insert.getWarnings() != null) throw unavailable();
            try (var keys = insert.getGeneratedKeys()) {
                if (!keys.next()) throw unavailable(); long id = keys.getLong(1);
                if (id <= 0 || keys.wasNull() || keys.next() || keys.getWarnings() != null) throw unavailable();
                return id;
            }
        } catch (SQLException failure) { throw unavailable(); }
    }

    private static boolean allZero(byte[] value) {
        int combined = 0; for (byte item : value) combined |= item; return combined == 0;
    }
    private static byte[] ascii(String value) { return value.getBytes(StandardCharsets.US_ASCII); }
    private static byte[] uuid(UUID value) {
        return ByteBuffer.allocate(16).putLong(value.getMostSignificantBits()).putLong(value.getLeastSignificantBits()).array();
    }
    private static IllegalStateException unavailable() { return new IllegalStateException("本次扫码尝试不可用，请重新发起"); }

    /** 非授权结果：只在已提交的原尝试预留后，由同次处理继续使用。 */
    @JsonIgnoreType
    static final class Reservation {
        private final WecomManualReview owner;
        private final WecomLoginAttempts.ExchangeClaim claim;
        private final WecomLoginIdentityProtocol.Response response;
        private final JdbcWecomCurrentApplications.FirstScanSnapshot snapshot;
        private final long employeeId;
        private final Instant windowStarted;
        private final long windowRevision;
        private final AtomicBoolean completion = new AtomicBoolean();
        private Reservation(WecomManualReview owner, WecomLoginAttempts.ExchangeClaim claim,
                WecomLoginIdentityProtocol.Response response, JdbcWecomCurrentApplications.FirstScanSnapshot snapshot,
                long employeeId, Instant windowStarted, long windowRevision) {
            this.owner = owner; this.claim = claim; this.response = response; this.snapshot = snapshot;
            this.employeeId = employeeId; this.windowStarted = windowStarted; this.windowRevision = windowRevision;
        }
        void claimCompletion(WecomLoginAttempts.ExchangeClaim expected, WecomLoginIdentityProtocol.Response actual) {
            if (claim != expected || response != actual || !response.isFor(claim)
                || !claim.attemptId().equals(snapshot.attemptId()) || !completion.compareAndSet(false, true)) throw unavailable();
        }
        JdbcWecomCurrentApplications.FirstScanSnapshot snapshot() {
            if (completion.get()) throw unavailable();
            return snapshot;
        }
        private Budget budgetIdentity() { return new Budget(windowStarted, null, windowRevision, 0, 0); }
        @Override public String toString() { return "Reservation[首次验证来源已隐藏]"; }
    }

    @JsonIgnoreType
    static final class CodeResult {
        private final Reservation reservation;
        private final boolean accepted;
        private final AtomicBoolean claimed = new AtomicBoolean();
        private CodeResult(Reservation reservation, boolean accepted) { this.reservation = reservation; this.accepted = accepted; }
        @Override public String toString() { return "CodeResult[首次验证结果已隐藏]"; }
    }

    /** 只在真实待审INSERT读回、原员工/资格及应用重核后签发，供14同事务消费。 */
    @JsonIgnoreType
    public static final class PendingResult {
        private final DataSource source;
        private final Connection connection;
        private final PrimaryTransactionContexts.CurrentTransaction original;
        private final WecomLoginAttempts.VerifiedWecomIdentity identity;
        private final JdbcWecomCurrentApplications.FirstScanSnapshot application;
        private final long pendingId, revision, employeeId;
        private final Thread owner = Thread.currentThread();
        private PendingResult(DataSource source, Connection connection, PrimaryTransactionContexts.CurrentTransaction original,
                WecomLoginAttempts.VerifiedWecomIdentity identity, JdbcWecomCurrentApplications.FirstScanSnapshot application,
                long pendingId, long revision, long employeeId) {
            this.source = source; this.connection = connection; this.original = original; this.identity = identity;
            this.application = application; this.pendingId = pendingId; this.revision = revision; this.employeeId = employeeId;
            requireCurrent(connection, original);
        }
        public void requireCurrent(Connection expected, PrimaryTransactionContexts.CurrentTransaction transaction) {
            if (Thread.currentThread() != owner || expected != connection || transaction != original
                || pendingId <= 0 || revision <= 0 || employeeId <= 0 || application == null) throw unavailable();
            original.assertBound(connection); identity.requireConsumedIn(source, connection, original);
            if (identity.tenantId() != application.tenantId() || !identity.tenantCode().equals(application.tenantCode())
                || !identity.attemptId().equals(application.attemptId())) throw unavailable();
        }
        public void requirePrelockedApplication(Connection expected, PrimaryTransactionContexts.CurrentTransaction transaction) {
            requireCurrent(expected, transaction);
        }
        public void requireCurrent(Connection expected) { requireCurrent(expected, original); }
        public void requirePrelockedApplication(Connection expected) { requireCurrent(expected, original); }
        public long tenantId() { requireCurrent(connection, original); return application.tenantId(); }
        public String tenantCode() { requireCurrent(connection, original); return application.tenantCode(); }
        public long pendingId() { requireCurrent(connection, original); return pendingId; }
        public long revision() { requireCurrent(connection, original); return revision; }
        public long employeeId() { requireCurrent(connection, original); return employeeId; }
        @Override public String toString() { return "PendingResult[本次真实待审核事实]"; }
    }
}
