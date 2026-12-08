package com.fms.external;

import java.util.List;

final class ExternalIntegrationBatchRules {
    private ExternalIntegrationBatchRules() {
    }

    static void requireValidSourceNos(List<String> sourceNos) {
        throw new UnsupportedOperationException("批次结构规则尚未实现");
    }
}
