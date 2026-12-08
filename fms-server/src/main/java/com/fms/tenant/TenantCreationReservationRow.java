package com.fms.tenant;

import java.time.LocalDateTime;
import lombok.Getter;
import lombok.Setter;

/** 创建能力只在受控建表流程内部使用，普通企业业务路由不读取该行。 */
@Getter
@Setter
class TenantCreationReservationRow {
    private Long id;
    private String tenantCode;
    private Long createdByUserId;
    private String operationId;
    private String capabilitySha256;
    private String requestSha256;
    private String commandSnapshotJson;
    private String templateCatalogSha256;
    private String state;
    private LocalDateTime expiresAt;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
}
