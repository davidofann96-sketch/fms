package com.fms.auxiliary;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.context.annotation.Profile;
import org.springframework.core.Ordered;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Repository
@Profile("!test")
public class InMemoryAuxiliaryRepository implements AuxiliaryRepository {
    private final Map<String, AuxiliaryTypeRecord> types = new LinkedHashMap<>();
    private final Map<String, AuxiliaryGroupRecord> groups = new LinkedHashMap<>();
    private final Map<String, AuxiliaryValueRecord> values = new LinkedHashMap<>();
    private final Map<String, AuxiliaryRuleRecord> rules = new LinkedHashMap<>();
    private final AtomicLong idGenerator = new AtomicLong(1);

    @Override
    public synchronized void saveTypes(List<AuxiliaryTypeRecord> nextTypes) {
        nextTypes.forEach(this::saveType);
    }

    @Override
    public synchronized AuxiliaryTypeRecord saveType(AuxiliaryTypeRecord type) {
        String key = typeKey(type.tenantCode(), type.dimCode());
        rememberTypeBefore(key);
        types.put(key, type);
        return type;
    }

    @Override
    public synchronized List<AuxiliaryTypeRecord> findTypes(String tenantCode) {
        return types.values().stream()
            .filter(type -> tenantCode.equals(type.tenantCode()))
            .sorted(Comparator.comparingInt(AuxiliaryTypeRecord::sortOrder))
            .toList();
    }

    @Override
    public synchronized Optional<AuxiliaryTypeRecord> findType(String tenantCode, String dimCode) {
        return Optional.ofNullable(types.get(typeKey(tenantCode, dimCode)));
    }

    @Override
    public synchronized AuxiliaryGroupRecord saveGroup(AuxiliaryGroupRecord group) {
        AuxiliaryGroupRecord stored = group.id() == 0 ? group.withId(idGenerator.getAndIncrement()) : group;
        idGenerator.accumulateAndGet(stored.id() + 1, Math::max);
        String key = groupKey(stored.tenantCode(), stored.id());
        rememberGroupBefore(key);
        groups.put(key, stored);
        return stored;
    }

    @Override
    public synchronized List<AuxiliaryGroupRecord> findGroups(String tenantCode, String dimCode) {
        return groups.values().stream()
            .filter(group -> tenantCode.equals(group.tenantCode()) && dimCode.equals(group.dimCode()))
            .sorted(Comparator.comparingInt(AuxiliaryGroupRecord::sortOrder).thenComparing(AuxiliaryGroupRecord::id))
            .toList();
    }

    @Override
    public synchronized Optional<AuxiliaryGroupRecord> findGroupByName(String tenantCode, String dimCode, String groupName) {
        return groups.values().stream()
            .filter(group -> tenantCode.equals(group.tenantCode()))
            .filter(group -> dimCode.equals(group.dimCode()))
            .filter(group -> groupName.equals(group.groupName()))
            .findFirst();
    }

    @Override
    public synchronized AuxiliaryValueRecord saveValue(AuxiliaryValueRecord value) {
        AuxiliaryValueRecord stored = value.id() == 0 ? value.withId(idGenerator.getAndIncrement()) : value;
        idGenerator.accumulateAndGet(stored.id() + 1, Math::max);
        String key = valueKey(stored.tenantCode(), stored.id());
        rememberValueBefore(key);
        values.put(key, stored);
        return stored;
    }

    @Override
    public synchronized List<AuxiliaryValueRecord> findValues(String tenantCode, String dimCode) {
        return values.values().stream()
            .filter(value -> tenantCode.equals(value.tenantCode()) && dimCode.equals(value.dimCode()))
            .sorted(Comparator.comparing(AuxiliaryValueRecord::valueCode))
            .toList();
    }

    @Override
    public synchronized Optional<AuxiliaryValueRecord> findValue(String tenantCode, long id) {
        return Optional.ofNullable(values.get(valueKey(tenantCode, id)));
    }

    @Override
    public synchronized Optional<AuxiliaryValueRecord> findValueByCode(String tenantCode, String dimCode, String valueCode) {
        return values.values().stream()
            .filter(value -> tenantCode.equals(value.tenantCode()))
            .filter(value -> dimCode.equals(value.dimCode()))
            .filter(value -> valueCode.equals(value.valueCode()))
            .findFirst();
    }

    @Override
    public synchronized Optional<AuxiliaryValueRecord> findValueByEnterpriseCode(String tenantCode, String valueCode) {
        return values.values().stream()
            .filter(value -> tenantCode.equals(value.tenantCode()))
            .filter(value -> valueCode.equalsIgnoreCase(value.valueCode()))
            .findFirst();
    }

    @Override
    public synchronized void deleteValue(String tenantCode, long id) {
        String key = valueKey(tenantCode, id);
        rememberValueBefore(key);
        values.remove(key);
    }

    @Override
    public synchronized AuxiliaryRuleRecord saveRule(AuxiliaryRuleRecord rule) {
        AuxiliaryRuleRecord stored = rule.id() == 0 ? rule.withId(idGenerator.getAndIncrement()) : rule;
        idGenerator.accumulateAndGet(stored.id() + 1, Math::max);
        String key = ruleKey(stored.tenantCode(), stored.id());
        rememberRuleBefore(key);
        rules.put(key, stored);
        return stored;
    }

    @Override
    public synchronized List<AuxiliaryRuleRecord> findRules(String tenantCode) {
        return new ArrayList<>(rules.values()).stream()
            .filter(rule -> tenantCode.equals(rule.tenantCode()))
            .toList();
    }

    @Override
    public synchronized Optional<AuxiliaryRuleRecord> findRule(String tenantCode, long ruleId) {
        return Optional.ofNullable(rules.get(ruleKey(tenantCode, ruleId)));
    }

    @Override
    public synchronized void deleteRule(String tenantCode, long ruleId) {
        String key = ruleKey(tenantCode, ruleId);
        rememberRuleBefore(key);
        rules.remove(key);
    }

    @Override
    public synchronized void clear() {
        types.clear();
        groups.clear();
        values.clear();
        rules.clear();
        idGenerator.set(1);
    }

    private String typeKey(String tenantCode, String dimCode) {
        return tenantCode + "::" + dimCode;
    }

    private String groupKey(String tenantCode, long id) {
        return tenantCode + "::" + id;
    }

    private String valueKey(String tenantCode, long id) {
        return tenantCode + "::" + id;
    }

    private String ruleKey(String tenantCode, long id) {
        return tenantCode + "::" + id;
    }

    private void rememberValueBefore(String key) {
        RollbackContext context = rollbackContext();
        if (context != null && !context.originals.containsKey(key)) {
            context.originals.put(key, values.get(key));
        }
    }

    private void rememberTypeBefore(String key) {
        RollbackContext context = rollbackContext();
        if (context != null && !context.types.containsKey(key)) {
            context.types.put(key, types.get(key));
        }
    }

    private void rememberGroupBefore(String key) {
        RollbackContext context = rollbackContext();
        if (context != null && !context.groups.containsKey(key)) {
            context.groups.put(key, groups.get(key));
        }
    }

    private void rememberRuleBefore(String key) {
        RollbackContext context = rollbackContext();
        if (context != null && !context.rules.containsKey(key)) {
            context.rules.put(key, rules.get(key));
        }
    }

    /** Keep the in-memory mirror aligned with the ambient Spring transaction. */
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
        private final Map<String, AuxiliaryTypeRecord> types = new LinkedHashMap<>();
        private final Map<String, AuxiliaryGroupRecord> groups = new LinkedHashMap<>();
        private final Map<String, AuxiliaryValueRecord> originals = new LinkedHashMap<>();
        private final Map<String, AuxiliaryRuleRecord> rules = new LinkedHashMap<>();
    }

    private static final class RollbackSynchronization implements TransactionSynchronization {
        private final InMemoryAuxiliaryRepository owner;
        private final RollbackContext context;

        private RollbackSynchronization(InMemoryAuxiliaryRepository owner, RollbackContext context) {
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
                context.types.forEach((key, original) -> {
                    if (original == null) {
                        owner.types.remove(key);
                    } else {
                        owner.types.put(key, original);
                    }
                });
                context.groups.forEach((key, original) -> {
                    if (original == null) {
                        owner.groups.remove(key);
                    } else {
                        owner.groups.put(key, original);
                    }
                });
                context.originals.forEach((key, original) -> {
                    if (original == null) {
                        owner.values.remove(key);
                    } else {
                        owner.values.put(key, original);
                    }
                });
                context.rules.forEach((key, original) -> {
                    if (original == null) {
                        owner.rules.remove(key);
                    } else {
                        owner.rules.put(key, original);
                    }
                });
            }
        }
    }
}
