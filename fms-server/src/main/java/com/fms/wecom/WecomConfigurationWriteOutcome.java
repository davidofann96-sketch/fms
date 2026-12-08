package com.fms.wecom;

import com.fms.auth.PrimaryTransactionContexts;
import com.fms.wecom.WecomConfigurationCommands.Saved;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 一次配置写入的只读观察；不签SQL权限、不控制事务，也不在完成回调重用已关闭的Grant。 */
final class WecomConfigurationWriteOutcome implements AutoCloseable {
    private static final ThreadLocal<WecomConfigurationWriteOutcome> CURRENT=new ThreadLocal<>();
    private static final Set<String> EXECUTE=Set.of("execute","executeUpdate","executeLargeUpdate","executeBatch","executeLargeBatch");
    private final Thread thread=Thread.currentThread();
    private final List<Execution> executions=new ArrayList<>();
    private PrimaryTransactionContexts.CurrentTransaction transaction;
    private int completion=-1;
    private Saved saved;

    void bind(PrimaryTransactionContexts.CurrentTransaction current) {
        require(transaction==null && CURRENT.get()==null && Thread.currentThread()==thread);
        transaction=current;CURRENT.set(this);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCompletion(int status) {completion=status;}
        });
    }
    boolean bound() {return transaction!=null;}
    boolean entered() {return !executions.isEmpty();}
    void confirm(Saved result) {require(bound() && result.changed());saved=result;}
    Saved committed() {return completion==TransactionSynchronization.STATUS_COMMITTED?saved:null;}
    boolean unresolved() {
        return entered() && committed()==null && completion!=TransactionSynchronization.STATUS_ROLLED_BACK
            && executions.stream().anyMatch(e->!e.zero());
    }
    @Override public void close() {if(CURRENT.get()==this)CURRENT.remove();}

    static Statement observe(Statement statement,String mappedId) {
        var outcome=CURRENT.get();
        if(outcome==null || (!mappedId.equals(WecomConfigurationMapper.class.getName()+".compareAndSet")
            && !mappedId.equals("com.fms.audit.TenantWecomConfigurationAuditMapper.append")))return statement;
        outcome.assertCurrent(statement);
        Class<?> type=statement instanceof CallableStatement?CallableStatement.class:statement instanceof PreparedStatement?PreparedStatement.class:Statement.class;
        var execution=new Execution[1];
        return (Statement)Proxy.newProxyInstance(Statement.class.getClassLoader(),new Class<?>[]{type},(proxy,method,args)->{
            String name=method.getName();boolean execute=EXECUTE.contains(name);
            if(execute) {outcome.assertCurrent(statement);execution[0]=new Execution();outcome.executions.add(execution[0]);}
            try {
                Object result=method.invoke(statement,args);
                if(execution[0]!=null && (name.equals("executeUpdate") || name.equals("executeLargeUpdate")
                    || name.equals("getUpdateCount") || name.equals("getLargeUpdateCount")) && result instanceof Number count)
                    execution[0].count(count.longValue());
                return result;
            } catch(InvocationTargetException invalid) {throw invalid.getCause();}
        });
    }
    private void assertCurrent(Statement statement) {
        if(Thread.currentThread()!=thread || CURRENT.get()!=this)throw WecomConfigurationFailure.unavailable();
        try {transaction.assertBound(statement.getConnection());}
        catch(Exception expired) {throw WecomConfigurationFailure.unavailable();}
    }
    private static void require(boolean valid) {if(!valid)throw new IllegalStateException("配置写入观察条件不满足");}
    private static final class Execution {
        Long count;boolean contradictory;
        void count(long observed) {if(count!=null && count!=observed)contradictory=true;count=observed;}
        boolean zero() {return !contradictory && count!=null && count==0;}
    }
}
