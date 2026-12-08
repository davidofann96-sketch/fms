package com.fms.auxiliary;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

public record AuxiliaryRuleImpactItemResponse(
    String moduleName,
    String impactType,
    String status,
    String impactScope,
    String handlingSuggestion,
    Source source,
    @JsonInclude(JsonInclude.Include.NON_EMPTY) List<MissingCombination> missingByCombination,
    @JsonInclude(JsonInclude.Include.NON_EMPTY) List<String> multipleValueDimTypeIds
) {
    public AuxiliaryRuleImpactItemResponse {
        missingByCombination = missingByCombination == null ? List.of() : List.copyOf(missingByCombination);
        multipleValueDimTypeIds = multipleValueDimTypeIds == null ? List.of() : List.copyOf(multipleValueDimTypeIds);
    }

    public AuxiliaryRuleImpactItemResponse(String moduleName, String impactType, String status,
        String impactScope, String handlingSuggestion) {
        this(moduleName, impactType, status, impactScope, handlingSuggestion, null);
    }

    public AuxiliaryRuleImpactItemResponse(String moduleName, String impactType, String status,
        String impactScope, String handlingSuggestion, Source source) {
        this(moduleName, impactType, status, impactScope, handlingSuggestion, source, List.of(), List.of());
    }

    public record MissingCombination(int ordinal, List<String> dimTypeIds) {
        public MissingCombination { dimTypeIds = List.copyOf(dimTypeIds); }
    }

    /** 本企业来源的稳定键；BIGINT按无损十进制文本返回。 */
    public record Source(String state, int year, String versionCode, String subjectCode,
        String subjectId, String stableSubjectId, String periodId, String voucherId, String entryId) { }
}
