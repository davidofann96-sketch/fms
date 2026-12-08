package com.fms.external;

/** 外部单据独立于请求结果和会计结果的业务生命周期。 */
public enum ExternalDocumentState {
    ACTIVE,
    CHANGE_PENDING,
    CANCEL_PENDING,
    CANCELLED,
    MANUAL_CONFLICT,
    MANUAL_TAKEOVER
}
