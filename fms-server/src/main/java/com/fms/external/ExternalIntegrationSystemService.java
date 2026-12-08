package com.fms.external;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.audit.TenantBusinessAuditWriter;
import com.fms.common.exception.BusinessException;
import com.fms.external.ExternalIntegrationSystemMapper.Row;
import com.fms.external.ExternalIntegrationSystemModels.Command;
import com.fms.external.ExternalIntegrationSystemModels.Outcome;
import com.fms.external.ExternalIntegrationSystemModels.Page;
import com.fms.external.ExternalIntegrationSystemModels.SystemView;
import com.fms.external.ExternalSystemOperationReceipts.Action;
import com.fms.external.ExternalSystemOperationReceipts.Result;
import com.fms.security.PermissionService;
import com.fms.tenant.PlatformCreationArchivePrefetcher;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantTableRouteService;
import com.fms.tenant.TenantTableRouteService.ExternalSystemScope;
import com.fms.tenant.TenantTransactionWriteLock;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class ExternalIntegrationSystemService {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Set<String> SORT_FIELDS = Set.of("id", "sourceCode", "name", "status", "createdAt");
    private final ExternalIntegrationSystemMapper mapper;
    private final TenantTableRouteService routes;
    private final PermissionService permissions;
    private final ExternalSystemOperationReceipts receipts;
    private final PlatformCreationArchivePrefetcher archives;
    private final TenantTransactionWriteLock writeLock;
    private final TenantBusinessAuditWriter writer;
    private final SqlSessionTemplate sessions;
    private final TransactionTemplate transaction;

    public ExternalIntegrationSystemService(ExternalIntegrationSystemMapper mapper, TenantTableRouteService routes,
            PermissionService permissions, ExternalSystemOperationReceipts receipts, PlatformCreationArchivePrefetcher archives,
            TenantTransactionWriteLock writeLock, TenantBusinessAuditWriter writer, SqlSessionTemplate sessions,
            PlatformTransactionManager transactionManager) {
        this.mapper = mapper;
        this.routes = routes;
        this.permissions = permissions;
        this.receipts = receipts;
        this.archives = archives;
        this.writeLock = writeLock;
        this.writer = writer;
        this.sessions = sessions;
        this.transaction = new TransactionTemplate(transactionManager);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Page list(int page, int pageSize, String sourceCode, String name, String status, String sort, String order) {
        if (page < 1 || pageSize < 1 || pageSize > 100 || !SORT_FIELDS.contains(sort)
                || !Set.of("asc", "desc").contains(order)) throw ExternalIntegrationSystemModels.bad("来源分页或排序无效");
        if (status != null && !Set.of("ENABLED", "DISABLED").contains(status)) throw ExternalIntegrationSystemModels.bad("来源状态无效");
        try (var scope = readScope()) {
            byte[] code;
            byte[] title;
            try {
                code = sourceCode == null ? null : ExternalIntegrationSystemModels.sourceCodeBytes(sourceCode);
                title = name == null ? null : ExternalIntegrationSystemModels.nameBytes(name);
            } catch (IllegalArgumentException invalid) {
                throw ExternalIntegrationSystemModels.bad(invalid.getMessage());
            }
            var rows = sql(scope, () -> mapper.listSystems(scope, code, title, status == null ? null : bytes(status),
                sort, "desc".equals(order), pageSize, ((long) page - 1) * pageSize));
            if (rows == null || rows.isEmpty() || rows.getFirst().asOf == null) throw new IllegalStateException("来源列表缺少查询时点");
            var items = rows.stream().filter(row -> row.id != null).map(this::view).toList();
            return new Page(items, rows.getFirst().total, page, pageSize, rows.getFirst().asOf);
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public SystemView detail(String id) {
        long key = ExternalIntegrationSystemModels.decimal(id, true);
        try (var scope = readScope()) {
            return view(requireRow(sql(scope, () -> mapper.selectById(scope, key))));
        }
    }

    private ExternalSystemScope readScope() {
        String tenant = permissions.currentPrincipal().tenantCode();
        permissions.requireCurrentHomeAction("external:manage", tenant);
        return routes.currentExternalSystemRead(tenant);
    }

    public Outcome submit(Action action, String target, JsonNode body) {
        Long id = target == null ? null : ExternalIntegrationSystemModels.decimal(target, true);
        Command command = Command.parse(action, id, body);
        if (TransactionSynchronizationManager.isActualTransactionActive()) throw new TenantLifecycleFenceException("来源原命令归档须在主事务外读取");
        try {
            return execute(command);
        } catch (TenantLifecycleFenceException | DataAccessException | TransactionException unavailable) {
            throw unknown();
        }
    }

    private Outcome execute(Command command) {
        Action action = command.action();
        Long id = command.id();
        String tenant = permissions.currentPrincipal().tenantCode();
        var source = transaction.execute(status -> receipts.source(tenant, action, command.commandRequestId()));
        if (source == null) throw unknown();
        var archive = archives.prefetchExternalSystemOperation(source);
        // 归档预取不能持锁。正式回读、主档CAS与审计各用同一企业写锁及本次主事务，重复请求不再推进版本。
        return transaction.execute(status -> {
            var route = routes.currentExclusiveWrite();
            if (!tenant.equals(route.getTenantCode())) throw new TenantLifecycleFenceException("来源原命令企业已变化");
            writeLock.lock(tenant);
            try (var scope = routes.currentExternalSystemWrite(route)) {
                var locked = receipts.locked(source, route, sessions);
                var previous = locked.lookup(archive, id, command.expectedRowVersion(), command.name(), command.sourceCode(), command.scopes());
                if (previous != null) {
                    long originalId = ExternalIntegrationSystemModels.decimal(previous.systemId(), true);
                    var current = sql(scope, () -> mapper.selectById(scope, originalId));
                    if (current == null) throw unknown();
                    return outcome(previous, view(current));
                }
                SystemView before = null;
                Row row;
                boolean changed;
                if (action == Action.CREATE) {
                    row = new Row();
                    row.name = ExternalIntegrationSystemModels.nameBytes(command.name());
                    row.sourceCode = ExternalIntegrationSystemModels.sourceCodeBytes(command.sourceCode());
                    row.status = bytes("DISABLED");
                    row.scopes = ExternalIntegrationSystemModels.scopesJson(command.scopes());
                    try {
                        if (sql(scope, () -> mapper.insertSystem(scope, row)) != 1 || row.id == null) throw unknown();
                    } catch (DuplicateKeyException duplicate) {
                        throw conflict("本企业已占用该来源标识");
                    }
                    changed = true;
                } else {
                    row = requireRow(sql(scope, () -> mapper.selectByIdForUpdate(scope, id)));
                    before = view(row);
                    if (!Objects.equals(command.expectedRowVersion(), row.rowVersion)) throw conflict("来源版本已变化，请重新读取");
                    if (action == Action.EDIT) {
                        changed = !command.name().equals(before.name()) || !command.scopes().equals(before.scopes());
                        row.name = ExternalIntegrationSystemModels.nameBytes(command.name());
                        row.scopes = ExternalIntegrationSystemModels.scopesJson(command.scopes());
                    } else {
                        String desired = action == Action.ENABLE ? "ENABLED" : "DISABLED";
                        changed = !desired.equals(before.status());
                        row.status = bytes(desired);
                    }
                    if (changed && (row.rowVersion == Long.MAX_VALUE
                            || sql(scope, () -> mapper.updateMutableFields(scope, row, action == Action.EDIT)) != 1)) {
                        throw conflict("来源版本已变化或不能继续递增");
                    }
                }
                SystemView after = view(requireRow(sql(scope, () -> mapper.selectById(scope, row.id))));
                var result = new Result(after.id(), after.rowVersion(), changed);
                var append = locked.prepareAppend(result, snapshot(before), snapshot(after));
                writer.begin(routes.currentHomeBusinessAuditAppend(scope), new TenantBusinessAuditWriter.ActionFacts("17",
                    ExternalSystemOperationReceipts.AUDIT_ACTION, ExternalSystemOperationReceipts.TARGET_TYPE, action.name(),
                    ExternalSystemOperationReceipts.AUDIT_ACTION)).appendExternalSystemOperation(append);
                scope.checkCurrentAction();
                return outcome(result, after);
            }
        });
    }

    private SystemView view(Row row) {
        String name = ExternalIntegrationSystemModels.readText(row.name);
        String sourceCode = ExternalIntegrationSystemModels.readText(row.sourceCode);
        String state = ExternalIntegrationSystemModels.readText(row.status);
        if (row.id == null || row.id <= 0 || row.rowVersion == null || row.rowVersion < 0 || row.createdAt == null
                || row.updatedAt == null || !Set.of("ENABLED", "DISABLED").contains(state)) throw new IllegalStateException("来源主档无效");
        ExternalIntegrationSystemModels.requireSourceCode(sourceCode);
        ExternalIntegrationSystemModels.nameBytes(name);
        var actions = row.rowVersion == Long.MAX_VALUE ? List.<String>of()
            : List.of("EDIT", "ENABLED".equals(state) ? "DISABLE" : "ENABLE");
        return new SystemView(row.id.toString(), name, sourceCode, state, ExternalIntegrationSystemModels.readScopes(row.scopes),
            row.rowVersion.toString(), row.createdAt, row.updatedAt, actions,
            row.rowVersion == Long.MAX_VALUE ? List.of("来源行版本已达上限") : List.of(), null);
    }

    private JsonNode snapshot(SystemView view) {
        if (view == null) return null;
        var node = JSON.createObjectNode().put("id", view.id()).put("name", view.name())
            .put("sourceCode", view.sourceCode()).put("status", view.status()).put("rowVersion", view.rowVersion());
        var scopes = node.putArray("scopes");
        view.scopes().forEach(scopes::add);
        return node;
    }

    private static <T> T sql(ExternalSystemScope scope, Supplier<T> operation) {
        scope.beforeSql();
        T result = operation.get();
        scope.afterSql();
        return result;
    }

    private static Row requireRow(Row row) {
        if (row == null) throw new BusinessException(404, "来源系统不存在", HttpStatus.NOT_FOUND);
        return row;
    }

    private static Outcome outcome(Result original, SystemView current) {
        return new Outcome(original.systemId(), original.rowVersion(), original.changed(), current.allowedActions(), current.blockingReasons());
    }

    private static byte[] bytes(String input) { return input.getBytes(StandardCharsets.UTF_8); }
    private static BusinessException conflict(String message) { return new BusinessException(409, message, HttpStatus.CONFLICT); }
    private static BusinessException unknown() { return new BusinessException(503, "无法核实来源原操作结果", HttpStatus.SERVICE_UNAVAILABLE); }
}
