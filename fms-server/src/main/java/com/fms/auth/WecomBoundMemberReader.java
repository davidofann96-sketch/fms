package com.fms.auth;

import com.fasterxml.jackson.annotation.JsonValue;
import com.fms.wecom.WecomLoginAttempts.VerifiedWecomIdentity;
import com.fms.wecom.WecomLoginEmployeeReader.CurrentEmployeeBinding;
import java.math.BigInteger;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.sql.DataSource;

/** 原扫码事务内已绑定员工的成员准入读取；不创建成员、不签会话或业务动作权限。 */
public final class WecomBoundMemberReader {
    private static final String FAILURE="当前扫码成员不可用";
    private static final String SELECT="SELECT tenant_id,user_id,login_username,enabled,deleted "
        + "FROM identity_tenant_member WHERE tenant_id=? AND user_id=? LIMIT 2 FOR UPDATE";
    private static final String PUBLIC_USER="SELECT user_id FROM platform_identity_user WHERE user_id=? LIMIT 2 FOR UPDATE";
    private final PrimaryTransactionContexts contexts;
    private final CurrentTenantMemberReader members;

    public WecomBoundMemberReader(PrimaryTransactionContexts contexts,CurrentTenantMemberReader members) {
        this.contexts=Objects.requireNonNull(contexts); this.members=Objects.requireNonNull(members);
    }

    public CurrentTenantMemberReader.HomeUserReadScope lockCurrent(VerifiedWecomIdentity identity,CurrentEmployeeBinding employee,
            Connection connection,PrimaryTransactionContexts.CurrentTransaction original) {
        BoundMember proof=null;
        try(var current=contexts.requireCurrent()) {
            current.assertBound(connection); original.assertBound(connection);
            identity.requireConsumedIn(contexts.dataSource(),connection,original); employee.requireFor(identity);
            Long userId=employee.userId();
            if (!employee.enabled() || userId==null) throw unavailable();
            identity.requireUnchangedExistingBinding(employee.employeeId(),userId);
            TenantMemberIdentityRow member=read(connection,identity.tenantId(),userId);
            identity.requireConsumedIn(contexts.dataSource(),connection,original); employee.requireFor(identity);
            if (member.getTenantId()!=identity.tenantId() || !member.getUserId().equals(userId)
                || member.getEnabled()!=1 || member.getDeleted()!=0) throw unavailable();
            requirePublicUser(connection,userId);
            identity.requireConsumedIn(contexts.dataSource(),connection,original);
            proof=new BoundMember(contexts.dataSource(),connection,original,identity,employee,member);
            return members.openVerifiedWecomScope(proof);
        } catch(SQLException | RuntimeException | Error failure) {
            if(proof!=null) proof.close();
            if(original!=null) {try {original.rejectBinding();} catch(RuntimeException ignored) { /* 不拒绝其他事务或已关闭阶段。 */ }}
            throw unavailable();
        }
    }

    static TenantMemberIdentityRow read(Connection connection,long tenantId,long userId) throws SQLException {
        try(PreparedStatement statement=connection.prepareStatement(SELECT)) {
            statement.setLong(1,tenantId); statement.setLong(2,userId);
            if(statement.getWarnings()!=null) throw unavailable();
            try(ResultSet rows=statement.executeQuery()) {
                warnings(statement,rows); var metadata=rows.getMetaData(); warnings(statement,rows);
                if(metadata==null || metadata.getColumnCount()!=5) throw unavailable();
                warnings(statement,rows); int[] types={Types.BIGINT,Types.BIGINT,Types.VARBINARY,Types.TINYINT,Types.TINYINT};
                for(int column=1;column<=types.length;column++) {
                    if(metadata.getColumnType(column)!=types[column-1]) throw unavailable(); warnings(statement,rows);
                }
                boolean found=rows.next(); warnings(statement,rows); if(!found) throw unavailable();
                Object tenant=rows.getObject(1); warnings(statement,rows);
                Object user=rows.getObject(2); warnings(statement,rows);
                Object username=rows.getObject(3); warnings(statement,rows);
                Object enabled=rows.getObject(4); warnings(statement,rows);
                Object deleted=rows.getObject(5); warnings(statement,rows);
                if(!(username instanceof byte[] bytes)) throw unavailable();
                var member=new TenantMemberIdentityRow(number(tenant),number(user),bytes,flag(enabled),flag(deleted));
                boolean extra=rows.next(); warnings(statement,rows); if(extra) throw unavailable();
                return member;
            }
        }
    }
    private static long number(Object value) {
        long result=value instanceof Long number?number:value instanceof BigInteger number?number.longValueExact():-1;
        if(result<=0) throw unavailable(); return result;
    }
    private static void requirePublicUser(Connection connection,long userId) throws SQLException {
        try(PreparedStatement statement=connection.prepareStatement(PUBLIC_USER)) {
            statement.setLong(1,userId); if(statement.getWarnings()!=null) throw unavailable();
            try(ResultSet rows=statement.executeQuery()) {
                warnings(statement,rows); var metadata=rows.getMetaData(); warnings(statement,rows);
                if(metadata==null || metadata.getColumnCount()!=1) throw unavailable(); warnings(statement,rows);
                if(metadata.getColumnType(1)!=Types.BIGINT) throw unavailable(); warnings(statement,rows);
                boolean found=rows.next(); warnings(statement,rows); if(!found) throw unavailable();
                Object value=rows.getObject(1); warnings(statement,rows); if(number(value)!=userId) throw unavailable();
                boolean extra=rows.next(); warnings(statement,rows); if(extra) throw unavailable();
            }
        }
    }
    private static int flag(Object value) {
        if(!(value instanceof Integer || value instanceof Short || value instanceof Byte)) throw unavailable();
        int result=((Number)value).intValue(); if(result!=0 && result!=1) throw unavailable(); return result;
    }
    private static void warnings(PreparedStatement statement,ResultSet rows) throws SQLException {
        if(statement.getWarnings()!=null || rows.getWarnings()!=null) throw unavailable();
    }

    /** 仅本读取器可构造；一次消费后延续原身份、员工和事务业务窗口。 */
    static final class BoundMember {
        private final DataSource source;
        private final Connection connection;
        private final PrimaryTransactionContexts.CurrentTransaction original;
        private final VerifiedWecomIdentity identity;
        private final CurrentEmployeeBinding employee;
        private final TenantMemberIdentityRow member;
        private final AtomicBoolean consumed=new AtomicBoolean();
        private volatile boolean active=true;
        private BoundMember(DataSource source,Connection connection,PrimaryTransactionContexts.CurrentTransaction original,
                VerifiedWecomIdentity identity,CurrentEmployeeBinding employee,TenantMemberIdentityRow member) {
            this.source=source; this.connection=connection; this.original=original;
            this.identity=identity; this.employee=employee; this.member=member;
        }
        void consume(DataSource expectedSource) {
            check(expectedSource,connection,false);
            if(!consumed.compareAndSet(false,true)) {active=false; throw unavailable();}
            check(expectedSource,connection,true);
        }
        void requireCurrent(DataSource expectedSource,Connection expectedConnection) {check(expectedSource,expectedConnection,true);}
        void requireIdentity(VerifiedWecomIdentity expected) {
            if(identity!=expected)throw unavailable();
            check(source,connection,true);
        }
        private void check(DataSource expectedSource,Connection expectedConnection,boolean requireConsumed) {
            try {
                if(!active || source!=expectedSource || connection!=expectedConnection || requireConsumed && !consumed.get()) throw unavailable();
                identity.requireConsumedIn(source,connection,original); employee.requireFor(identity);
            } catch(RuntimeException | Error failure) {active=false; throw unavailable();}
        }
        TenantMemberIdentityRow member() {check(source,connection,true); return member;}
        String tenantCode() {check(source,connection,true); return identity.tenantCode();}
        void close() {active=false;}
        @JsonValue @Override public String toString() {return "企微成员读取证明[原事务内部]";}
    }
    private static IllegalStateException unavailable() {return new IllegalStateException(FAILURE);}
}
