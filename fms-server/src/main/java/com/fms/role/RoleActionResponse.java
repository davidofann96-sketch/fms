package com.fms.role;

import java.util.List;

/** 企业角色可配置动作的固定所属模块和域。 */
public record RoleActionResponse(String code, String owner, String domain, boolean configurable, boolean allScopeOnly,
        List<DataScope> supportedScopes) { }
