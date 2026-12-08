package com.fms.external;

import com.fms.auxiliary.AuxiliaryManagementAccessService.ReferenceAccess;
import com.fms.tenant.TenantLifecycleFenceException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/** 从当前持久状态核对外部编码映射是否仍指向待删除辅助值。 */
@Service
public final class ExternalAuxiliaryReferenceReader {
    private final ExternalCodeMappingRepository mappings;

    @Autowired
    public ExternalAuxiliaryReferenceReader(ExternalCodeMappingRepository mappings) {
        this.mappings = mappings;
    }

    public List<ReferenceTarget> findRetainedTargets(ReferenceAccess access) {
        if (access == null) throw fence();
        List<ExternalCodeMapping> rows = mappings.findByTenant(access);
        if (rows == null) throw fence();

        String tenantCode = access.tenantCode();
        long valueId = access.valueId();
        String requestedDimensionType = access.dimCode();
        if (blank(requestedDimensionType)) throw fence();
        List<ReferenceTarget> references = new ArrayList<>();
        Set<Long> mappingIds = new HashSet<>();
        for (ExternalCodeMapping mapping : rows) {
            if (mapping == null || mapping.mappingId() <= 0 || mapping.targetValueId() <= 0
                || blank(mapping.tenantCode()) || !tenantCode.equals(mapping.tenantCode())
                || blank(mapping.source()) || blank(mapping.dimensionType()) || blank(mapping.externalCode())
                || blank(mapping.status()) || !mappingIds.add(mapping.mappingId())) {
                throw fence();
            }
            // A persisted pointer by ID is retained even if the mapping's dimension was changed or retired.
            if (mapping.targetValueId() == valueId) {
                references.add(new ReferenceTarget(mapping.mappingId(), mapping.targetValueId(),
                    mapping.dimensionType()));
            }
        }
        if (references.stream().anyMatch(reference -> reference.dimensionType() == null
            || reference.dimensionType().isBlank())) throw fence();
        return List.copyOf(references);
    }

    private boolean blank(String value) { return value == null || value.isBlank(); }

    private TenantLifecycleFenceException fence() {
        return new TenantLifecycleFenceException("外部映射持久引用事实无法核实");
    }

    public record ReferenceTarget(long mappingId, long targetValueId, String dimensionType) { }
}
