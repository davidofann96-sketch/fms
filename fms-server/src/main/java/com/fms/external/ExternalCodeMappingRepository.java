package com.fms.external;

import com.fms.auxiliary.AuxiliaryManagementAccessService.ReferenceAccess;
import java.util.List;
import java.util.Optional;

interface ExternalCodeMappingRepository {
    long nextId();
    ExternalCodeMapping save(ExternalCodeMapping mapping);
    void delete(long mappingId);
    Optional<ExternalCodeMapping> findById(long mappingId);
    List<ExternalCodeMapping> findByTenant(String tenantCode);

    /** 按当前删除事务读取固定持久状态；没有实现此能力的夹具必须失败关闭。 */
    default List<ExternalCodeMapping> findByTenant(ReferenceAccess access) {
        throw new IllegalStateException("外部映射持久引用读取未实现");
    }

    default Optional<ExternalCodeMapping> findByKey(String tenantCode, String source, String dimensionType, String externalCode) {
        return findByTenant(tenantCode).stream()
            .filter(item -> isUsable(item)
                && item.source().equals(source)
                && item.dimensionType().equalsIgnoreCase(dimensionType)
                && item.externalCode().equals(externalCode))
            .findFirst();
    }

    private static boolean isUsable(ExternalCodeMapping mapping) {
        return mapping.status() == null || mapping.status().isBlank() || "ACTIVE".equalsIgnoreCase(mapping.status());
    }
}
