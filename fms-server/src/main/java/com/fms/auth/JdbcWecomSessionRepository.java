package com.fms.auth;

import com.fms.wecom.WecomSessionPolicy;
import java.math.BigInteger;
import java.nio.ByteBuffer;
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
import java.util.Arrays;
import java.util.Objects;
import java.util.UUID;

/** 固定公共会话存储；不授予认证、不创建事务/连接，不保存或交付token。 */
final class JdbcWecomSessionRepository {
    private static final String ERROR="企微会话存储不可用";
    private static final String COLUMNS="session_id,origin_attempt_id,user_id,tenant_id,entry_reference,application_reference,config_revision,"
        + "jwt_expires_hours,refresh_expires_days,idle_timeout_hours,password_changed_at_raw,issued_at,access_issued_at,access_expires_at,"
        + "refresh_expires_at,last_activity_at,state,revision,source_corp_id,source_agent_id,source_identity_epoch";
    private static final String INSERT="INSERT INTO wecom_login_session ("+COLUMNS+") VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)";
    private static final String FIND="SELECT "+COLUMNS+" FROM wecom_login_session WHERE session_id=? LIMIT 2";
    private static final String CAS="UPDATE wecom_login_session SET access_issued_at=?,access_expires_at=?,last_activity_at=?,state=?,revision=? "
        + "WHERE session_id=? AND origin_attempt_id=? AND user_id=? AND tenant_id=? AND entry_reference=? AND application_reference=? AND config_revision=? "
        + "AND jwt_expires_hours=? AND refresh_expires_days=? AND idle_timeout_hours=? AND password_changed_at_raw <=> ? "
        + "AND issued_at=? AND access_issued_at=? AND access_expires_at=? AND refresh_expires_at <=> ? AND last_activity_at=? AND state=? AND revision=? "
        + "AND source_corp_id <=> ? AND source_agent_id <=> ? AND source_identity_epoch <=> ?";
    private static final int[] TYPES={Types.VARBINARY,Types.VARBINARY,Types.BIGINT,Types.BIGINT,Types.LONGVARBINARY,Types.LONGVARBINARY,
        Types.BIGINT,Types.INTEGER,Types.INTEGER,Types.INTEGER,Types.VARBINARY,Types.TIMESTAMP,Types.TIMESTAMP,Types.TIMESTAMP,
        Types.TIMESTAMP,Types.TIMESTAMP,Types.VARBINARY,Types.BIGINT,Types.LONGVARBINARY,Types.LONGVARBINARY,Types.VARBINARY};
    private final PrimaryTransactionContexts contexts;
    JdbcWecomSessionRepository(PrimaryTransactionContexts contexts){this.contexts=Objects.requireNonNull(contexts);}

    int insert(Connection connection,PrimaryTransactionContexts.CurrentTransaction original,WecomSessionRow row) {
        return checked(connection,original,()->{
            require(row!=null && row.revision()==0 && row.state()==WecomSessionRow.State.ACTIVE);
            try(var statement=connection.prepareStatement(INSERT)){bindRow(statement,1,row);return update(statement);}
        });
    }
    WecomSessionRow find(Connection connection,PrimaryTransactionContexts.CurrentTransaction original,UUID id) {
        return select(connection,original,id,false);
    }
    WecomSessionRow lock(Connection connection,PrimaryTransactionContexts.CurrentTransaction original,UUID id) {
        return select(connection,original,id,true);
    }
    private WecomSessionRow select(Connection connection,PrimaryTransactionContexts.CurrentTransaction original,UUID id,boolean lock) {
        return checked(connection,original,()->{
            require(id!=null && !id.equals(new UUID(0,0)));
            try(var statement=connection.prepareStatement(FIND+(lock?" FOR UPDATE":""))) {
                statement.setBytes(1,uuid(id));require(statement.getWarnings()==null);
                try(var rows=statement.executeQuery()) {
                    warnings(statement,rows);metadata(statement,rows);
                    boolean found=rows.next();warnings(statement,rows);if(!found)return null;
                    WecomSessionRow row=read(statement,rows);require(row.id().equals(id));
                    boolean extra=rows.next();warnings(statement,rows);require(!extra);return row;
                }
            }
        });
    }
    int compareAndSet(Connection connection,PrimaryTransactionContexts.CurrentTransaction original,WecomSessionRow expected,WecomSessionRow next) {
        return checked(connection,original,()->{
            require(expected!=null && expected.allowsReplacement(next));
            try(var statement=connection.prepareStatement(CAS)) {
                time(statement,1,next.accessIssuedAt());time(statement,2,next.accessExpiresAt());time(statement,3,next.lastActivityAt());
                statement.setBytes(4,next.state().name().getBytes(StandardCharsets.US_ASCII));statement.setLong(5,next.revision());
                bindRow(statement,6,expected);return update(statement);
            }
        });
    }
    private <T>T checked(Connection connection,PrimaryTransactionContexts.CurrentTransaction original,SqlWork<T> work) {
        try(var current=contexts.requireCurrent()) {
            original.assertBound(connection);current.assertBound(connection);
            T result=work.run();original.assertBound(connection);current.assertBound(connection);return result;
        } catch(SQLException | RuntimeException | Error failure) {
            if(original!=null){try{original.rejectBinding();}catch(RuntimeException ignored){ /* 不拒绝其他事务或已关闭阶段。 */ }}
            throw unavailable();
        }
    }
    private static int update(PreparedStatement statement)throws SQLException {
        require(statement.getWarnings()==null);int count=statement.executeUpdate();require((count==0 || count==1) && statement.getWarnings()==null);return count;
    }
    private static void bindRow(PreparedStatement s,int start,WecomSessionRow row)throws SQLException {
        s.setBytes(start,uuid(row.id()));s.setBytes(start+1,uuid(row.originAttemptId()));s.setLong(start+2,row.userId());s.setLong(start+3,row.tenantId());
        s.setBytes(start+4,row.entryReference().getBytes(StandardCharsets.UTF_8));s.setBytes(start+5,row.applicationReference().getBytes(StandardCharsets.UTF_8));
        s.setLong(start+6,row.configRevision());s.setInt(start+7,row.policy().accessHours());s.setInt(start+8,row.policy().refreshDays());s.setInt(start+9,row.policy().idleHours());
        if(row.passwordChangedAtRaw()==null)s.setNull(start+10,Types.VARBINARY);else s.setBytes(start+10,row.passwordChangedAtRaw().getBytes(StandardCharsets.UTF_8));
        time(s,start+11,row.issuedAt());time(s,start+12,row.accessIssuedAt());time(s,start+13,row.accessExpiresAt());time(s,start+14,row.refreshExpiresAt());
        time(s,start+15,row.lastActivityAt());s.setBytes(start+16,row.state().name().getBytes(StandardCharsets.US_ASCII));s.setLong(start+17,row.revision());
        if(row.sourceCorpId()==null)s.setNull(start+18,Types.LONGVARBINARY);else s.setBytes(start+18,row.sourceCorpId().getBytes(StandardCharsets.UTF_8));
        if(row.sourceAgentId()==null)s.setNull(start+19,Types.LONGVARBINARY);else s.setBytes(start+19,row.sourceAgentId().getBytes(StandardCharsets.UTF_8));
        if(row.sourceIdentityEpoch()==null)s.setNull(start+20,Types.BINARY);else s.setBytes(start+20,uuid(row.sourceIdentityEpoch()));
    }
    private static void time(PreparedStatement s,int index,Instant value)throws SQLException {
        if(value==null)s.setNull(index,Types.TIMESTAMP);
        else {WecomSessionPolicy.requireStorageTime(value);s.setObject(index,LocalDateTime.ofInstant(value,ZoneOffset.UTC),Types.TIMESTAMP);}
    }
    private static void metadata(PreparedStatement s,ResultSet rows)throws SQLException {
        var meta=rows.getMetaData();warnings(s,rows);require(meta!=null && meta.getColumnCount()==TYPES.length);warnings(s,rows);
        for(int i=1;i<=TYPES.length;i++) {
            int actual=meta.getColumnType(i);warnings(s,rows);
            require(actual==TYPES[i-1] || (i==5 || i==6 || i==19 || i==20) && actual==Types.BLOB
                || i==21 && actual==Types.BINARY);
        }
    }
    private static WecomSessionRow read(PreparedStatement s,ResultSet rows)throws SQLException {
        Object[] raw=new Object[TYPES.length];
        for(int i=1;i<=raw.length;i++) {
            raw[i-1]=TYPES[i-1]==Types.TIMESTAMP?rows.getObject(i,LocalDateTime.class):(i==5 || i==6 || i==19 || i==20 || i==21)?rows.getBytes(i):rows.getObject(i);
            warnings(s,rows);
        }
        return new WecomSessionRow(uuid(raw[0]),uuid(raw[1]),number(raw[2]),number(raw[3]),text(raw[4]),text(raw[5]),number(raw[6]),
            new WecomSessionPolicy(integer(raw[7]),integer(raw[8]),integer(raw[9])),raw[10]==null?null:text(raw[10]),
            instant(raw[11],false),instant(raw[12],false),instant(raw[13],false),instant(raw[14],true),instant(raw[15],false),state(raw[16]),number(raw[17]),
            raw[18]==null?null:text(raw[18]),raw[19]==null?null:text(raw[19]),raw[20]==null?null:uuid(raw[20]));
    }
    private static WecomSessionRow.State state(Object raw) {
        byte[] value=bytes(raw);
        for(var state:WecomSessionRow.State.values())if(Arrays.equals(value,state.name().getBytes(StandardCharsets.US_ASCII)))return state;
        throw unavailable();
    }
    private static Instant instant(Object value,boolean nullable) {
        if(value==null){require(nullable);return null;}
        require(value instanceof LocalDateTime);return ((LocalDateTime)value).toInstant(ZoneOffset.UTC);
    }
    private static int integer(Object value){require(value instanceof Integer);return (Integer)value;}
    private static long number(Object value) {
        if(value instanceof Long number)return number;
        if(value instanceof BigInteger number)return number.longValueExact();
        throw unavailable();
    }
    private static String text(Object value) {
        try{return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes(value))).toString();}
        catch(java.nio.charset.CharacterCodingException failure){throw unavailable();}
    }
    private static UUID uuid(Object value){byte[] bytes=bytes(value);require(bytes.length==16);var buffer=ByteBuffer.wrap(bytes);return new UUID(buffer.getLong(),buffer.getLong());}
    private static byte[] uuid(UUID value){return ByteBuffer.allocate(16).putLong(value.getMostSignificantBits()).putLong(value.getLeastSignificantBits()).array();}
    private static byte[] bytes(Object value){require(value instanceof byte[]);return (byte[])value;}
    private static void warnings(PreparedStatement s,ResultSet rows)throws SQLException{require(s.getWarnings()==null && rows.getWarnings()==null);}
    private static void require(boolean value){if(!value)throw unavailable();}
    private static IllegalStateException unavailable(){return new IllegalStateException(ERROR);}
    private interface SqlWork<T>{T run()throws SQLException;}
}
