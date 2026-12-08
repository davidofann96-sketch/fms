package com.fms.wecom;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Set;
import org.apache.ibatis.executor.resultset.ResultSetHandler;
import org.apache.ibatis.executor.statement.StatementHandler;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.plugin.Interceptor;
import org.apache.ibatis.plugin.Intercepts;
import org.apache.ibatis.plugin.Invocation;
import org.apache.ibatis.plugin.Plugin;
import org.apache.ibatis.plugin.Signature;
import org.apache.ibatis.reflection.SystemMetaObject;

/** 仅检查本Mapper遍历完成时的警告，SQL、列映射及资源关闭仍由MyBatis负责。 */
@Intercepts({@Signature(type=ResultSetHandler.class,method="handleResultSets",args=Statement.class),
    @Signature(type=StatementHandler.class,method="update",args=Statement.class)})
public final class WecomCurrentApplicationWarnings implements Interceptor {
    private static final Set<String> IDS = Set.of("lockCode","lockLifecycle","directory","lockModules","lockApplication",
        "lockSynchronizationModules","lockSynchronizationApplication","lockSessionSource");

    @Override public Object intercept(Invocation invocation) throws Throwable {
        Object actual=invocation.getTarget();
        while(Proxy.isProxyClass(actual.getClass()) && Proxy.getInvocationHandler(actual) instanceof Plugin plugin) {
            actual=SystemMetaObject.forObject(plugin).getValue("target");
        }
        var target = SystemMetaObject.forObject(actual);
        if(target.hasGetter("delegate"))target=SystemMetaObject.forObject(target.getValue("delegate"));
        if (!target.hasGetter("mappedStatement")) return invocation.proceed();
        Object value = target.getValue("mappedStatement");
        if (!(value instanceof MappedStatement mapped)) return invocation.proceed();
        if(invocation.getMethod().getName().equals("update")) {
            String configurationPrefix=WecomConfigurationMapper.class.getName()+".";
            if(!mapped.getId().equals(configurationPrefix+"insertUnconfigured")
                && !mapped.getId().equals(configurationPrefix+"compareAndSet")
                && !mapped.getId().equals("com.fms.audit.TenantWecomConfigurationAuditMapper.append"))return invocation.proceed();
            invocation.getArgs()[0]=WecomConfigurationWriteOutcome.observe((Statement)invocation.getArgs()[0],mapped.getId());
            Object result=invocation.proceed();
            if(((Statement)invocation.getArgs()[0]).getWarnings()!=null)throw new SQLException("当前应用来源不可用");
            return result;
        }
        String prefix = WecomCurrentApplicationMapper.class.getName()+".";
        boolean configurationRead=mapped.getId().equals(WecomConfigurationMapper.class.getName()+".lockConfiguration")
            || mapped.getId().equals(WecomLoginEmployeeMapper.class.getName()+".lockCurrent")
            || mapped.getId().startsWith("com.fms.audit.TenantWecomConfigurationAuditMapper.")
            || mapped.getId().equals("com.fms.auth.WecomConfigurationAuthorizationMapper.auditUser");
        if (!configurationRead && (!mapped.getId().startsWith(prefix) || !IDS.contains(mapped.getId().substring(prefix.length())))) return invocation.proceed();
        Statement statement = (Statement)invocation.getArgs()[0];
        invocation.getArgs()[0] = guard(statement);
        return invocation.proceed();
    }

    static Statement guard(Statement statement) {
        return (Statement)Proxy.newProxyInstance(Statement.class.getClassLoader(),new Class<?>[]{Statement.class},(proxy,method,args) -> {
            Object result = invoke(statement,method,args);
            return method.getName().equals("getResultSet") && result instanceof ResultSet cursor ? guard(cursor,statement) : result;
        });
    }

    static ResultSet guard(ResultSet cursor, Statement statement) {
        return (ResultSet)Proxy.newProxyInstance(ResultSet.class.getClassLoader(),new Class<?>[]{ResultSet.class},new CursorWarnings(cursor,statement));
    }

    static boolean isGuarded(ResultSet cursor) {
        return Proxy.isProxyClass(cursor.getClass()) && Proxy.getInvocationHandler(cursor) instanceof CursorWarnings;
    }

    private static final class CursorWarnings implements java.lang.reflect.InvocationHandler {
        private final ResultSet cursor;
        private final Statement statement;
        private CursorWarnings(ResultSet cursor, Statement statement) { this.cursor=cursor; this.statement=statement; }
        @Override public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            Object result = WecomCurrentApplicationWarnings.invoke(cursor,method,args);
            if (method.getName().equals("next") && (cursor.getWarnings()!=null || statement.getWarnings()!=null)) {
                throw new SQLException("当前应用来源不可用");
            }
            return result;
        }
        @Override public String toString() { return "CursorWarnings[内部读取护栏]"; }
    }

    private static Object invoke(Object target, Method method, Object[] args) throws Throwable {
        if (method.getName().equals("toString") && method.getParameterCount()==0) return "MapperRead[内部读取]";
        try { return method.invoke(target,args); }
        catch (InvocationTargetException failure) { throw failure.getCause(); }
    }
}
