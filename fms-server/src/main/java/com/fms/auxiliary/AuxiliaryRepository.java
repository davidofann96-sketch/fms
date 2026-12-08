package com.fms.auxiliary;

import java.util.List;
import java.util.Optional;

public interface AuxiliaryRepository {
    void saveTypes(List<AuxiliaryTypeRecord> types);

    AuxiliaryTypeRecord saveType(AuxiliaryTypeRecord type);

    List<AuxiliaryTypeRecord> findTypes(String tenantCode);

    Optional<AuxiliaryTypeRecord> findType(String tenantCode, String dimCode);

    AuxiliaryGroupRecord saveGroup(AuxiliaryGroupRecord group);

    List<AuxiliaryGroupRecord> findGroups(String tenantCode, String dimCode);

    Optional<AuxiliaryGroupRecord> findGroupByName(String tenantCode, String dimCode, String groupName);

    AuxiliaryValueRecord saveValue(AuxiliaryValueRecord value);

    List<AuxiliaryValueRecord> findValues(String tenantCode, String dimCode);

    Optional<AuxiliaryValueRecord> findValue(String tenantCode, long id);

    Optional<AuxiliaryValueRecord> findValueByCode(String tenantCode, String dimCode, String valueCode);

    Optional<AuxiliaryValueRecord> findValueByEnterpriseCode(String tenantCode, String valueCode);

    void deleteValue(String tenantCode, long id);

    AuxiliaryRuleRecord saveRule(AuxiliaryRuleRecord rule);

    List<AuxiliaryRuleRecord> findRules(String tenantCode);

    Optional<AuxiliaryRuleRecord> findRule(String tenantCode, long ruleId);

    void deleteRule(String tenantCode, long ruleId);

    void clear();
}
