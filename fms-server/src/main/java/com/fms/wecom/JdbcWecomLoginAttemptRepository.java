package com.fms.wecom;

import static com.fms.wecom.WecomLoginAttempts.*;

import com.fms.auth.PrimaryTransactionContexts;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** 固定公共安全表存取；不取得新连接，不管理调用方事务，不提供清理入口。 */
final class JdbcWecomLoginAttemptRepository implements Repository {
    private static final String COLUMNS = "id, tenant_id, entry_reference, application_reference, callback_reference, "
        + "config_revision, purpose, state_verifier, issued_at, expires_at, state, revision, consumed_at, qualification_format, "
        + "public_qualification_epoch, public_qualification_seq, tenant_qualification_epoch, tenant_qualification_seq, source_identity_epoch, "
        + "recovery_request_id, recovery_request_revision, recovery_target_user_id";
    private static final String INSERT = "INSERT INTO wecom_login_attempt (" + COLUMNS + ") VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)";
    private static final String FIND = "SELECT " + COLUMNS + " FROM wecom_login_attempt WHERE state_verifier=? LIMIT 2";
    private static final String LOCK = "SELECT " + COLUMNS + " FROM wecom_login_attempt WHERE id=? LIMIT 2 FOR UPDATE";
    private static final String EXPECTED = "WHERE id=? AND tenant_id=? AND entry_reference=? AND application_reference=? AND callback_reference=? "
        + "AND config_revision=? AND purpose=? AND state_verifier=? AND issued_at=? AND expires_at=? "
        + "AND state=? AND revision=? AND consumed_at <=> ? AND qualification_format <=> ? "
        + "AND public_qualification_epoch <=> ? AND public_qualification_seq <=> ? AND tenant_qualification_epoch <=> ? AND tenant_qualification_seq <=> ? "
        + "AND source_identity_epoch <=> ? AND recovery_request_id <=> ? AND recovery_request_revision <=> ? AND recovery_target_user_id <=> ?";
    private static final String CLAIM_CAS = "UPDATE wecom_login_attempt SET state=?, revision=?, consumed_at=?, "
        + "public_qualification_epoch=?, public_qualification_seq=?, tenant_qualification_epoch=?, tenant_qualification_seq=? " + EXPECTED;
    private static final String FINISH_CAS = "UPDATE wecom_login_attempt SET state=?, revision=?, consumed_at=? " + EXPECTED;
    private final PrimaryTransactionContexts transactions;

    JdbcWecomLoginAttemptRepository(PrimaryTransactionContexts transactions) {
        this.transactions = Objects.requireNonNull(transactions);
    }

    @Override public int insert(Connection connection, PrimaryTransactionContexts.CurrentTransaction context, AttemptRow row) {
        return checked(connection, context, () -> {
            require(row != null && row.phase() == Phase.ISSUED && row.format() == AttemptFormat.QUAL_V1);
            validateTimes(row);
            try (PreparedStatement statement = connection.prepareStatement(INSERT)) {
                bindRow(statement, 1, row);
                return updateCount(statement);
            }
        });
    }

    @Override public List<AttemptRow> findByVerifier(Connection connection,
        PrimaryTransactionContexts.CurrentTransaction context, byte[] hash) {
        return checked(connection, context, () -> {
            require(hash != null && hash.length == 32);
            try (PreparedStatement statement = connection.prepareStatement(FIND)) {
                statement.setBytes(1, hash.clone());
                try (ResultSet result = statement.executeQuery()) {
                    require(statement.getWarnings() == null);
                    List<AttemptRow> rows = new ArrayList<>();
                    while (result.next()) {
                        require(rows.size() < 2);
                        rows.add(readRow(result));
                    }
                    require(statement.getWarnings() == null && result.getWarnings() == null);
                    return List.copyOf(rows);
                }
            }
        });
    }

    @Override public AttemptRow lock(Connection connection, PrimaryTransactionContexts.CurrentTransaction context, UUID id) {
        return checked(connection, context, () -> {
            require(id != null);
            try (PreparedStatement statement = connection.prepareStatement(LOCK)) {
                statement.setBytes(1, uuidBytes(id));
                try (ResultSet result = statement.executeQuery()) {
                    require(statement.getWarnings() == null);
                    AttemptRow row = result.next() ? readRow(result) : null;
                    if (row != null) require(!result.next());
                    require(statement.getWarnings() == null && result.getWarnings() == null);
                    return row;
                }
            }
        });
    }

    @Override public int compareAndSet(Connection connection, PrimaryTransactionContexts.CurrentTransaction context,
        AttemptRow expected, AttemptRow next) {
        return checked(connection, context, () -> {
            require(expected != null && next != null && expected.sameFacts(next)
                && next.revision() == expected.revision() + 1);
            require(expected.format() == AttemptFormat.QUAL_V1);
            boolean claiming = expected.phase() == Phase.ISSUED && next.phase() == Phase.EXCHANGING
                && expected.qualifications() == null && next.qualifications() != null;
            boolean finishing = expected.phase() == Phase.EXCHANGING
                && (next.phase() == Phase.EXCHANGED || next.phase() == Phase.REJECTED || next.phase() == Phase.UNKNOWN)
                && Objects.equals(expected.consumedAt(), next.consumedAt())
                && Objects.equals(expected.qualifications(), next.qualifications());
            require(claiming || finishing);
            validateTimes(expected);
            validateTimes(next);
            try (PreparedStatement statement = connection.prepareStatement(claiming ? CLAIM_CAS : FINISH_CAS)) {
                statement.setBytes(1, next.phase().name().getBytes(StandardCharsets.US_ASCII));
                statement.setLong(2, next.revision());
                bindTime(statement, 3, next.consumedAt());
                if (claiming) bindBaseline(statement,4,next.qualifications());
                bindRow(statement, claiming ? 8 : 4, expected);
                return updateCount(statement);
            }
        });
    }

    private <T> T checked(Connection connection, PrimaryTransactionContexts.CurrentTransaction supplied, SqlWork<T> work) {
        try (var current = transactions.requireCurrent()) {
            require(supplied != null && connection != null);
            supplied.assertBound(connection);
            current.assertBound(connection);
            T result = work.run();
            supplied.assertBound(connection);
            current.assertBound(connection);
            return result;
        } catch (SQLException | RuntimeException failure) {
            throw unavailable();
        }
    }

    private static int updateCount(PreparedStatement statement) throws SQLException {
        int count = statement.executeUpdate();
        require((count == 0 || count == 1) && statement.getWarnings() == null);
        return count;
    }

    private static void bindRow(PreparedStatement statement, int start, AttemptRow row) throws SQLException {
        statement.setBytes(start, uuidBytes(row.id()));
        statement.setLong(start + 1, row.binding().tenantId());
        statement.setBytes(start + 2, row.binding().entryReference().getBytes(StandardCharsets.UTF_8));
        statement.setBytes(start + 3, row.binding().applicationReference().getBytes(StandardCharsets.UTF_8));
        statement.setBytes(start + 4, row.binding().callbackReference().getBytes(StandardCharsets.UTF_8));
        statement.setLong(start + 5, row.binding().configRevision());
        statement.setBytes(start + 6, row.purpose().name().getBytes(StandardCharsets.US_ASCII));
        statement.setBytes(start + 7, row.stateVerifier());
        bindTime(statement, start + 8, row.issuedAt());
        bindTime(statement, start + 9, row.expiresAt());
        statement.setBytes(start + 10, row.phase().name().getBytes(StandardCharsets.US_ASCII));
        statement.setLong(start + 11, row.revision());
        bindTime(statement, start + 12, row.consumedAt());
        if (row.format() == AttemptFormat.LEGACY) statement.setNull(start+13,Types.VARBINARY);
        else statement.setBytes(start+13,row.format().name().getBytes(StandardCharsets.US_ASCII));
        bindBaseline(statement,start+14,row.qualifications());
        UUID sourceEpoch=row.binding().sourceIdentityEpoch();
        if(sourceEpoch==null)statement.setNull(start+18,Types.BINARY);
        else statement.setBytes(start+18,uuidBytes(sourceEpoch));
        RecoveryBinding recovery=row.recovery();
        if (recovery == null) {
            statement.setNull(start+19, Types.BIGINT);
            statement.setNull(start+20, Types.BIGINT);
            statement.setNull(start+21, Types.BIGINT);
        } else {
            statement.setLong(start+19, recovery.requestId());
            statement.setLong(start+20, recovery.requestRevision());
            statement.setLong(start+21, recovery.userId());
        }
    }

    private static void bindBaseline(PreparedStatement statement,int start,QualificationBaseline baseline) throws SQLException {
        if (baseline == null) {
            statement.setNull(start,Types.VARBINARY); statement.setNull(start+1,Types.BIGINT);
            statement.setNull(start+2,Types.VARBINARY); statement.setNull(start+3,Types.BIGINT);
        } else {
            statement.setBytes(start,uuidBytes(baseline.publicEpoch())); statement.setLong(start+1,baseline.publicSequence());
            statement.setBytes(start+2,uuidBytes(baseline.tenantEpoch())); statement.setLong(start+3,baseline.tenantSequence());
        }
    }

    private static void bindTime(PreparedStatement statement, int index, Instant value) throws SQLException {
        if (value == null) statement.setNull(index, Types.TIMESTAMP);
        else statement.setObject(index, localUtc(value), Types.TIMESTAMP);
    }

    private static void validateTimes(AttemptRow row) {
        localUtc(row.issuedAt());
        localUtc(row.expiresAt());
        if (row.consumedAt() != null) localUtc(row.consumedAt());
    }

    private static LocalDateTime localUtc(Instant value) {
        require(value != null && value.getNano() % 1000 == 0);
        LocalDateTime result = LocalDateTime.ofInstant(value, ZoneOffset.UTC);
        require(result.getYear() >= 1000 && result.getYear() <= 9999);
        return result;
    }

    private static AttemptRow readRow(ResultSet result) throws SQLException {
        byte[] id = binary(result, "id", Types.VARBINARY);
        require(id.length == 16);
        ByteBuffer uuid = ByteBuffer.wrap(id);
        AttemptRow row = new AttemptRow(new UUID(uuid.getLong(), uuid.getLong()),
            new ApplicationBinding(number(result, "tenant_id"), text(result, "entry_reference"),
                text(result, "application_reference"), text(result, "callback_reference"), number(result, "config_revision"), sourceEpoch(result)),
            Purpose.valueOf(code(result, "purpose")), binary(result, "state_verifier", Types.VARBINARY),
            time(result, "issued_at", false), time(result, "expires_at", false),
            Phase.valueOf(code(result, "state")), number(result, "revision"), time(result, "consumed_at", true),
            format(result), baseline(result), recovery(result));
        validateTimes(row);
        return row;
    }

    private static long number(ResultSet result, String column) throws SQLException {
        int index = requireType(result, column, Types.BIGINT);
        Object value = result.getObject(index);
        require(result.getWarnings() == null);
        require(value instanceof Long);
        return (Long) value;
    }

    private static String text(ResultSet result, String column) throws SQLException {
        return utf8(binary(result, column, Types.LONGVARBINARY, Types.BLOB));
    }

    private static String code(ResultSet result, String column) throws SQLException {
        return utf8(binary(result, column, Types.VARBINARY));
    }

    private static String utf8(byte[] value) {
        try {
            return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(value)).toString();
        } catch (CharacterCodingException failure) {
            throw unavailable();
        }
    }

    private static byte[] binary(ResultSet result, String column, int... types) throws SQLException {
        byte[] value = result.getBytes(requireType(result,column,types));
        require(result.getWarnings() == null && value != null);
        return value;
    }

    private static AttemptFormat format(ResultSet result) throws SQLException {
        Object value = nullable(result,"qualification_format",Types.VARBINARY);
        if (value == null) return AttemptFormat.LEGACY;
        require(value instanceof byte[] && java.util.Arrays.equals((byte[])value,"QUAL_V1".getBytes(StandardCharsets.US_ASCII)));
        return AttemptFormat.QUAL_V1;
    }
    private static QualificationBaseline baseline(ResultSet result) throws SQLException {
        Object pubEpoch=nullable(result,"public_qualification_epoch",Types.VARBINARY), pubSeq=nullable(result,"public_qualification_seq",Types.BIGINT);
        Object tenantEpoch=nullable(result,"tenant_qualification_epoch",Types.VARBINARY), tenantSeq=nullable(result,"tenant_qualification_seq",Types.BIGINT);
        if (pubEpoch==null && pubSeq==null && tenantEpoch==null && tenantSeq==null) return null;
        require(pubEpoch instanceof byte[] && tenantEpoch instanceof byte[] && pubSeq instanceof Long && tenantSeq instanceof Long);
        return new QualificationBaseline(epoch((byte[])pubEpoch),(Long)pubSeq,epoch((byte[])tenantEpoch),(Long)tenantSeq);
    }
    private static UUID sourceEpoch(ResultSet result) throws SQLException {
        byte[] value=result.getBytes(requireType(result,"source_identity_epoch",Types.BINARY,Types.VARBINARY)); require(result.getWarnings()==null);
        if(value==null)return null;
        require(value instanceof byte[]);UUID resultEpoch=epoch((byte[])value);
        require(!resultEpoch.equals(new UUID(0,0)));return resultEpoch;
    }
    private static RecoveryBinding recovery(ResultSet result) throws SQLException {
        Object request=nullable(result,"recovery_request_id",Types.BIGINT);
        Object revision=nullable(result,"recovery_request_revision",Types.BIGINT);
        Object user=nullable(result,"recovery_target_user_id",Types.BIGINT);
        if (request==null && revision==null && user==null) return null;
        require(request instanceof Long && revision instanceof Long && user instanceof Long);
        return new RecoveryBinding((Long)request,(Long)revision,(Long)user);
    }
    private static UUID epoch(byte[] value) {
        require(value.length==16); var buffer=ByteBuffer.wrap(value); return new UUID(buffer.getLong(),buffer.getLong());
    }
    private static Object nullable(ResultSet result,String column,int type) throws SQLException {
        Object value=result.getObject(requireType(result,column,type)); require(result.getWarnings()==null); return value;
    }

    private static Instant time(ResultSet result, String column, boolean nullable) throws SQLException {
        int index = requireType(result, column, Types.TIMESTAMP);
        LocalDateTime value = result.getObject(index, LocalDateTime.class);
        require(result.getWarnings() == null);
        if (value == null) { require(nullable); return null; }
        require(value.getNano() % 1000 == 0 && value.getYear() >= 1000 && value.getYear() <= 9999);
        return value.toInstant(ZoneOffset.UTC);
    }

    private static int requireType(ResultSet result, String column, int... types) throws SQLException {
        int index = result.findColumn(column);
        require(result.getWarnings()==null);
        var metadata=result.getMetaData(); require(metadata != null && result.getWarnings()==null);
        int actual = metadata.getColumnType(index); require(result.getWarnings()==null);
        for (int type : types) if (type == actual) return index;
        throw unavailable();
    }

    private static byte[] uuidBytes(UUID id) {
        return ByteBuffer.allocate(16).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array();
    }

    private static void require(boolean condition) { if (!condition) throw unavailable(); }
    private static IllegalStateException unavailable() { return new IllegalStateException("扫码安全存储不可用"); }
    private interface SqlWork<T> { T run() throws SQLException; }
}
