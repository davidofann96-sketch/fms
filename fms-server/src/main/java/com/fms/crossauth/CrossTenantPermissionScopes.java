package com.fms.crossauth;

import java.util.List;

/** P6 1.0 跨企业授权包的业务描述与可用性目录。 */
final class CrossTenantPermissionScopes {
    private CrossTenantPermissionScopes() { }

    static List<CrossTenantPermissionScope> all() {
        return List.of(
            new CrossTenantPermissionScope(
                "QUERY", "查询", "可查看授权方企业的财务报表、账簿和试算报表（只读）。", true
            ),
            new CrossTenantPermissionScope(
                "REVIEW", "复核", "仅可查看授权方企业处于待复核状态的凭证，并执行审核通过或退回草稿。", true
            ),
            new CrossTenantPermissionScope(
                "APPROVE", "审批", "1.0 暂不可分配：当前没有独立的待审批业务对象和审批接口。", false
            ),
            new CrossTenantPermissionScope(
                "AUDIT", "审计", "可查看授权方企业审计日志；跨企业访问会记录审计。", true
            )
        );
    }

    static String statusReason(CrossTenantAuthorizationStatus status) {
        return switch (status) {
            case ACTIVE -> "授权生效中";
            case EXPIRED -> "有效期已结束";
            case REVOKED -> "授权方已撤销";
        };
    }
}
