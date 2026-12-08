package com.fms.external;

import java.util.List;

public record ExternalMappingRuleCommand(
    String documentType, String ruleName, String voucherType, int accountingYear, int priority, boolean enabled,
    List<ExternalMappingEntry> entries
) {
}
