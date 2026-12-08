package com.fms.period;

import java.util.List;

public record ClosingCheckItemResponse(
    String itemName,
    String level,
    boolean passed,
    String message,
    List<String> references
) {
}
