package com.fms.auxiliary;

import com.fms.persistence.JdbcJsonStateStore;
import java.util.List;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

@Repository
@Profile("test")
class JdbcAuxiliaryRepository extends InMemoryAuxiliaryRepository {
    private static final String TYPE_NS = "auxiliary-type";
    private static final String GROUP_NS = "auxiliary-group";
    private static final String VALUE_NS = "auxiliary-value";
    private static final String RULE_NS = "auxiliary-rule";
    private final JdbcJsonStateStore store;

    JdbcAuxiliaryRepository(JdbcJsonStateStore store) {
        this.store = store;
        store.loadAll(TYPE_NS, AuxiliaryTypeRecord.class).forEach(super::saveType);
        store.loadAll(GROUP_NS, AuxiliaryGroupRecord.class).forEach(super::saveGroup);
        store.loadAll(VALUE_NS, AuxiliaryValueRecord.class).forEach(super::saveValue);
        store.loadAll(RULE_NS, AuxiliaryRuleRecord.class).forEach(super::saveRule);
    }

    @Override
    public synchronized void saveTypes(List<AuxiliaryTypeRecord> types) {
        types.forEach(this::saveType);
    }

    @Override
    public synchronized AuxiliaryTypeRecord saveType(AuxiliaryTypeRecord type) {
        AuxiliaryTypeRecord saved = super.saveType(type);
        store.save(TYPE_NS, type.tenantCode() + "::" + type.dimCode(), saved);
        return saved;
    }

    @Override
    public synchronized AuxiliaryGroupRecord saveGroup(AuxiliaryGroupRecord group) {
        AuxiliaryGroupRecord saved = super.saveGroup(group);
        store.save(GROUP_NS, saved.tenantCode() + "::" + saved.id(), saved);
        return saved;
    }

    @Override
    public synchronized AuxiliaryValueRecord saveValue(AuxiliaryValueRecord value) {
        AuxiliaryValueRecord saved = super.saveValue(value);
        store.save(VALUE_NS, saved.tenantCode() + "::" + saved.id(), saved);
        return saved;
    }

    @Override
    public synchronized void deleteValue(String tenantCode, long id) {
        super.deleteValue(tenantCode, id);
        store.delete(VALUE_NS, tenantCode + "::" + id);
    }

    @Override
    public synchronized AuxiliaryRuleRecord saveRule(AuxiliaryRuleRecord rule) {
        AuxiliaryRuleRecord saved = super.saveRule(rule);
        store.save(RULE_NS, saved.tenantCode() + "::" + saved.id(), saved);
        return saved;
    }

    @Override
    public synchronized void deleteRule(String tenantCode, long ruleId) {
        super.deleteRule(tenantCode, ruleId);
        store.delete(RULE_NS, tenantCode + "::" + ruleId);
    }

    @Override
    public synchronized void clear() {
        super.clear();
        store.clear(TYPE_NS);
        store.clear(GROUP_NS);
        store.clear(VALUE_NS);
        store.clear(RULE_NS);
    }
}
