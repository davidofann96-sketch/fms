package com.fms.tenant;

import java.util.List;
import java.util.Map;

/** 仅从Route核准的当前目录描述符渲染单表SQL，不接受请求表名或列名。 */
public final class TenantArchiveFixedTableSqlProvider {
    private TenantArchiveFixedTableSqlProvider() { }

    public static String selectRows(Map<String, Object> parameters) {
        var scope = readScope(parameters);
        String logicalName = logicalName(parameters);
        TenantTableRouteService.TenantArchiveTableReadScope checked =
            TenantTableRouteService.TenantArchiveTableReadScope.requireForSql(scope, logicalName);
        return "SELECT " + columns(checked.getColumns(logicalName)) + " FROM "
            + table(checked.getTable(logicalName));
    }

    public static String selectFirst(Map<String, Object> parameters) {
        var scope = readScope(parameters);
        String logicalName = logicalName(parameters);
        TenantTableRouteService.TenantArchiveTableReadScope checked =
            TenantTableRouteService.TenantArchiveTableReadScope.requireForSql(scope, logicalName);
        List<TenantTableGroupProvisioner.FixedColumnDescriptor> columns = checked.getColumns(logicalName);
        if (columns == null || columns.isEmpty()) throw invalid();
        return "SELECT " + column(columns.getFirst().name()) + " FROM "
            + table(checked.getTable(logicalName)) + " LIMIT 1";
    }

    /** 生命周期清理前只锁读员工资格定位值，不读取员工资料。 */
    public static String selectEmployeeQualification(Map<String, Object> parameters) {
        var scope = readScope(parameters);
        var checked = TenantTableRouteService.TenantArchiveTableReadScope.requireForSql(scope, "employee");
        var columns = checked.getColumns("employee");
        if (columns == null || !columns.stream().map(TenantTableGroupProvisioner.FixedColumnDescriptor::name)
                .collect(java.util.stream.Collectors.toSet()).containsAll(List.of("id", "wx_user_id", "user_id"))) {
            throw invalid();
        }
        return "SELECT id AS employee_id,CAST(wx_user_id AS BINARY) AS wx_user_id,user_id FROM "
            + table(checked.getTable("employee")) + " ORDER BY id FOR UPDATE";
    }

    public static String deleteRows(Map<String, Object> parameters) {
        if (parameters == null
            || !(parameters.get("scope") instanceof TenantTableRouteService.TenantLifecycleTableDeleteScope scope)) {
            throw invalid();
        }
        String logicalName = logicalName(parameters);
        TenantTableRouteService.TenantLifecycleTableDeleteScope checked =
            TenantTableRouteService.TenantLifecycleTableDeleteScope.requireForSql(scope, logicalName);
        return "DELETE FROM " + table(checked.getTable(logicalName));
    }

    private static TenantTableRouteService.TenantArchiveTableReadScope readScope(Map<String, Object> parameters) {
        if (parameters == null
            || !(parameters.get("scope") instanceof TenantTableRouteService.TenantArchiveTableReadScope scope)) {
            throw invalid();
        }
        return scope;
    }

    private static String logicalName(Map<String, Object> parameters) {
        if (parameters == null || !(parameters.get("logicalName") instanceof String logicalName)
            || !logicalName.matches("[a-z][a-z0-9_]*")) throw invalid();
        return logicalName;
    }

    private static String columns(List<TenantTableGroupProvisioner.FixedColumnDescriptor> columns) {
        if (columns == null || columns.isEmpty()) throw invalid();
        return columns.stream().map(column -> column(column.name())).reduce((left, right) -> left + ", " + right)
            .orElseThrow(TenantArchiveFixedTableSqlProvider::invalid);
    }

    private static String table(String name) {
        if (name == null || !name.matches("[a-z][a-z0-9_]*")) throw invalid();
        return "`" + name + "`";
    }

    private static String column(String name) {
        if (name == null || !name.matches("[a-z][a-z0-9_]*")) throw invalid();
        return "`" + name + "`";
    }

    private static TenantLifecycleFenceException invalid() {
        return new TenantLifecycleFenceException("固定企业表组归档SQL范围无效");
    }
}
