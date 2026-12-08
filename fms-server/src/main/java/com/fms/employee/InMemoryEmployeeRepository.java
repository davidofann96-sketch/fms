package com.fms.employee;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.context.annotation.Profile;
import org.springframework.core.Ordered;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Repository
@Profile("!test")
public class InMemoryEmployeeRepository implements EmployeeRepository {
    private final AtomicLong idSequence = new AtomicLong(0);
    private final ConcurrentHashMap<String, EmployeeRecord> employees = new ConcurrentHashMap<>();

    @Override
    public synchronized EmployeeRecord save(EmployeeRecord employee) {
        long nextId = employee.employeeId() == 0 ? idSequence.incrementAndGet() : employee.employeeId();
        EmployeeRecord stored = nextId == employee.employeeId()
            ? employee
            : new EmployeeRecord(
                nextId,
                employee.tenantCode(),
                employee.wxUserId(),
                employee.realName(),
                employee.phone(),
                employee.email(),
                employee.departmentId(),
                employee.departmentName(),
                employee.positionName(),
                employee.userId(),
                employee.enabled(),
                employee.lastSyncAt()
            );
        idSequence.accumulateAndGet(stored.employeeId(), Math::max);
        String storedKey = key(stored.tenantCode(), stored.employeeId());
        rememberBefore(storedKey);
        employees.put(storedKey, stored);
        return stored;
    }

    @Override
    public Optional<EmployeeRecord> findById(String tenantCode, long employeeId) {
        return Optional.ofNullable(employees.get(key(tenantCode, employeeId)));
    }

    @Override
    public Optional<EmployeeRecord> findByWxUserId(String tenantCode, String wxUserId) {
        if (wxUserId == null || wxUserId.isBlank()) {
            return Optional.empty();
        }
        String normalized = wxUserId.trim();
        return employees.values().stream()
            .filter(employee -> tenantCode.equals(employee.tenantCode()))
            .filter(employee -> normalized.equals(employee.wxUserId()))
            .findFirst();
    }

    @Override
    public List<EmployeeRecord> findByTenant(String tenantCode) {
        return new ArrayList<>(employees.values()).stream()
            .filter(employee -> tenantCode.equals(employee.tenantCode()))
            .sorted(Comparator.comparingLong(EmployeeRecord::employeeId))
            .toList();
    }

    @Override
    public long nextId() {
        return idSequence.incrementAndGet();
    }

    @Override
    public synchronized void clear() {
        employees.clear();
        idSequence.set(0);
    }

    private String key(String tenantCode, long employeeId) {
        return tenantCode + "::" + employeeId;
    }

    private void rememberBefore(String key) {
        RollbackContext context = rollbackContext();
        if (context != null && !context.originals.containsKey(key)) {
            context.originals.put(key, employees.get(key));
        }
    }

    /** Keep the non-test mirror aligned with the ambient Spring transaction. */
    private RollbackContext rollbackContext() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
            || !TransactionSynchronizationManager.isSynchronizationActive()) {
            return null;
        }
        for (TransactionSynchronization synchronization : TransactionSynchronizationManager.getSynchronizations()) {
            if (synchronization instanceof RollbackSynchronization rollback
                && rollback.owner == this) {
                return rollback.context;
            }
        }
        RollbackContext context = new RollbackContext();
        TransactionSynchronizationManager.registerSynchronization(new RollbackSynchronization(this, context));
        return context;
    }

    private static final class RollbackContext {
        private final Map<String, EmployeeRecord> originals = new LinkedHashMap<>();
    }

    private static final class RollbackSynchronization implements TransactionSynchronization {
        private final InMemoryEmployeeRepository owner;
        private final RollbackContext context;

        private RollbackSynchronization(InMemoryEmployeeRepository owner, RollbackContext context) {
            this.owner = owner;
            this.context = context;
        }

        @Override
        public int getOrder() {
            return Ordered.HIGHEST_PRECEDENCE;
        }

        @Override
        public void afterCompletion(int status) {
            if (status == STATUS_COMMITTED) {
                return;
            }
            synchronized (owner) {
                context.originals.forEach((key, original) -> {
                    if (original == null) {
                        owner.employees.remove(key);
                    } else {
                        owner.employees.put(key, original);
                    }
                });
            }
        }
    }
}
