package com.fms.wecom;

import com.fasterxml.jackson.annotation.JsonIgnoreType;
import com.fasterxml.jackson.annotation.JsonValue;
import com.fms.auth.PrimaryTransactionContexts;
import com.fms.tenant.TenantCodeValidator;
import com.fms.tenant.TenantTableGroupProvisioner;
import com.fms.wecom.WecomCurrentApplicationMapper.Value;
import com.fms.wecom.WecomLoginAttempts.VerifiedWecomIdentity;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.Types;
import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.apache.ibatis.session.ExecutorType;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.jdbc.datasource.DataSourceUtils;

/** 仅返回原认证窗口内的员工行事实；资格变化基线及02认证仍由其正式消费者校验。 */
@JsonIgnoreType
public final class WecomLoginEmployeeReader {
    private static final String SOURCE = "sql/templates/p1_tenant_tables_template.sql";
    private static final Set<String> COLUMNS = Set.of("id", "wx_user_id", "real_name", "phone", "email", "department_id",
        "department_name", "position_name", "user_id", "status", "original_last_sync_at_iso", "association_status",
        "association_value_code", "association_checked_at_iso", "create_time", "update_time");
    private static final Map<String, String> TYPES = Map.of("id", "BIGINT", "wx_user_id", "VARCHAR", "user_id", "BIGINT", "status", "TINYINT");
    private final PrimaryTransactionContexts transactions;
    private final SqlSessionTemplate sessions;
    private final TenantTableGroupProvisioner tables;

    public WecomLoginEmployeeReader(PrimaryTransactionContexts transactions, SqlSessionTemplate sessions, TenantTableGroupProvisioner tables) {
        this.transactions = Objects.requireNonNull(transactions); this.sessions = Objects.requireNonNull(sessions);
        this.tables = Objects.requireNonNull(tables);
    }

    public Optional<CurrentEmployeeBinding> lockCurrent(VerifiedWecomIdentity identity, Connection connection,
            PrimaryTransactionContexts.CurrentTransaction supplied) {
        require(identity != null);
        identity.requireConsumedIn(transactions, connection, supplied);
        return lockEmployee(identity.tenantCode(), identity.wxUserId(), connection, supplied,
            () -> identity.requireConsumedIn(transactions, connection, supplied))
            .map(row -> new CurrentEmployeeBinding(identity, row.employeeId(), row.userId(), row.enabled()));
    }

    void requireRecoveryEmployee(WecomRecoveryProofs.HeldProof proof, Connection connection,
            PrimaryTransactionContexts.CurrentTransaction supplied) {
        var actual = lockEmployee(proof.sourceTenantCode(), proof.wxUserId(), connection, supplied, proof::requireBound);
        if (actual.isEmpty() || !actual.get().enabled() || actual.get().employeeId() != proof.employeeId()
            || !Long.valueOf(proof.userId()).equals(actual.get().userId())) {
            throw WecomLoginAttempts.rejected(WecomLoginAttempts.Purpose.PASSWORD_RECOVERY);
        }
    }

    private Optional<EmployeeRow> lockEmployee(String code, String wxUserId, Connection connection,
            PrimaryTransactionContexts.CurrentTransaction supplied, Runnable requireSource) {
        try (var current = transactions.requireCurrent()) {
            supplied.assertBound(connection); current.assertBound(connection);
            requireSource.run(); TenantCodeValidator.requireValid(code);
            require(!"system".equalsIgnoreCase(code));
            String hash = tables.currentCatalogSha256(); require(hash != null && hash.matches("[A-Fa-f0-9]{64}"));
            var definitions = tables.fixedEnterpriseTables(code, hash);
            require(definitions != null);
            var found = definitions.stream().filter(d -> d != null && "employee".equals(d.logicalName())).toList();
            require(found.size() == 1);
            var definition = found.getFirst();
            require((code.toLowerCase(Locale.ROOT) + "_employee").equals(definition.physicalName())
                && SOURCE.equals(definition.definitionFile()) && hash.equals(definition.catalogSha256())
                && definition.definitionSha256() != null && definition.definitionSha256().matches("[A-Fa-f0-9]{64}")
                && definition.columns().stream().map(TenantTableGroupProvisioner.FixedColumnDescriptor::name).collect(Collectors.toSet()).containsAll(COLUMNS));
            for (var column : definition.columns()) if (TYPES.containsKey(column.name())) require(TYPES.get(column.name()).equals(column.type()));
            var scope = new QueryScope(requireSource, wxUserId, connection, supplied, current, definition.physicalName());
            try {
                requireMapped(scope);
                var rows = sessions.getMapper(WecomLoginEmployeeMapper.class).lockCurrent(scope);
                requireMapped(scope); require(hash.equals(tables.currentCatalogSha256())); scope.requireCurrent();
                require(rows != null && rows.size() <= 1);
                if (rows.isEmpty()) return Optional.empty();
                var row = rows.getFirst(); require(row != null);
                long employeeId = positive(row.employeeId());
                Object original = typed(row.wxUserId(), Types.VARCHAR);
                require(original instanceof String && original.equals(wxUserId));
                Object binary = typed(row.wxUserIdBytes(), Types.BINARY, Types.VARBINARY, Types.LONGVARBINARY);
                require(binary instanceof byte[]);
                byte[] bytes = (byte[]) binary;
                require(Arrays.equals(bytes, scope.matchBytes)
                    && original.equals(StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()));
                Object user = typed(row.userId(), Types.BIGINT);
                Long userId = user == null ? null : positive(row.userId());
                boolean enabled = flag(row.status());
                scope.requireCurrent();
                return Optional.of(new EmployeeRow(employeeId, userId, enabled));
            } finally { scope.active = false; Arrays.fill(scope.matchBytes, (byte) 0); }
        } catch (Exception invalid) { throw unavailable(); }
    }

    private void requireMapped(QueryScope scope) {
        scope.requireCurrent();
        var configuration = sessions.getSqlSessionFactory().getConfiguration();
        var environment = configuration.getEnvironment();
        require(environment != null && environment.getTransactionFactory() instanceof SpringManagedTransactionFactory
            && sessions.getExecutorType() == ExecutorType.SIMPLE
            && configuration.getInterceptors().stream().anyMatch(i -> i.getClass() == WecomCurrentApplicationWarnings.class)
            && DataSourceUtils.isConnectionTransactional(scope.connection, environment.getDataSource()));
        var statement = configuration.getMappedStatement(WecomLoginEmployeeMapper.class.getName() + ".lockCurrent");
        require(!statement.getStatementLog().isDebugEnabled() && !statement.getStatementLog().isTraceEnabled());
        Connection mapped = sessions.getConnection();
        scope.supplied.assertBound(mapped); scope.current.assertBound(mapped); scope.requireCurrent();
    }

    private static long positive(Value source) {
        Object value = typed(source, Types.BIGINT);
        long result;
        if (value instanceof Long number) result = number;
        else if (value instanceof BigInteger number) result = number.longValueExact();
        else throw unavailable();
        require(result > 0); return result;
    }
    private static boolean flag(Value source) {
        Object value = typed(source, Types.TINYINT);
        require(value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long);
        long flag = ((Number) value).longValue(); require(flag == 0 || flag == 1); return flag == 1;
    }
    private static Object typed(Value source, int... types) {
        require(source != null);
        for (int type : types) if (source.sqlType() == type) return source.value();
        throw unavailable();
    }
    private static void require(boolean valid) { if (!valid) throw unavailable(); }
    private static IllegalStateException unavailable() { return new IllegalStateException("当前员工绑定不可核"); }
    @Override public String toString() { return "WecomLoginEmployeeReader[同事务最小员工事实]"; }

    private record EmployeeRow(long employeeId, Long userId, boolean enabled) { }

    static final class QueryScope {
        private final Runnable requireSource;
        private final Connection connection;
        private final PrimaryTransactionContexts.CurrentTransaction supplied, current;
        private final String table;
        private final byte[] matchBytes;
        private boolean active = true;
        private QueryScope(Runnable requireSource, String wxUserId, Connection connection, PrimaryTransactionContexts.CurrentTransaction supplied,
                PrimaryTransactionContexts.CurrentTransaction current, String table) {
            this.requireSource = requireSource; this.connection = connection; this.supplied = supplied; this.current = current; this.table = table;
            this.matchBytes = wxUserId.getBytes(StandardCharsets.UTF_8); requireCurrent();
        }
        private void requireCurrent() {
            require(active); supplied.assertBound(connection); current.assertBound(connection); requireSource.run();
        }
        public String getEmployeeTable() { requireCurrent(); return table; }
        public byte[] getWxUserIdBytes() { requireCurrent(); return matchBytes.clone(); }
        @Override public String toString() { return "QueryScope[原认证事务员工锁读]"; }
    }

    @JsonIgnoreType
    public static final class CurrentEmployeeBinding {
        private final VerifiedWecomIdentity identity;
        private final long employeeId;
        private final Long userId;
        private final boolean enabled;
        private CurrentEmployeeBinding(VerifiedWecomIdentity identity, long employeeId, Long userId, boolean enabled) {
            this.identity = identity; this.employeeId = employeeId; this.userId = userId; this.enabled = enabled;
        }
        public long employeeId() { identity.wxUserId(); return employeeId; }
        public Long userId() { identity.wxUserId(); return userId; }
        public boolean enabled() { identity.wxUserId(); return enabled; }
        public void requireFor(VerifiedWecomIdentity expected) {
            if (identity != expected) throw new IllegalStateException("当前员工绑定不可核");
            identity.wxUserId();
        }
        @JsonValue @Override public String toString() { return "CurrentEmployeeBinding[原窗口内员工事实]"; }
    }
}
