package com.fms.external;

import java.util.List;

public record ExternalCallLogPage(
    List<ExternalCallLog> records,
    long total,
    int page,
    int pageSize
) { }
