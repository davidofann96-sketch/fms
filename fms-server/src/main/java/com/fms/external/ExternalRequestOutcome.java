package com.fms.external;

/** 单次外部请求的处理结果。 */
public enum ExternalRequestOutcome {
    PROCESSING,
    ACCEPTED,
    BUSINESS_REJECTED,
    TECHNICAL_FAILED
}
