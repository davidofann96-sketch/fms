package com.fms.wecom;

import com.fasterxml.jackson.annotation.JsonIgnoreType;
import com.fasterxml.jackson.annotation.JsonValue;
import com.fms.tenant.TenantCodeValidator;
import com.fms.wecom.JdbcWecomCurrentApplications.RegisteredEntry;
import com.fms.wecom.WecomConfigurationCommands.Application;
import com.fms.wecom.WecomConfigurationCommands.Purpose;
import com.fms.wecom.WecomConfigurationCommands.Scope;
import java.nio.charset.StandardCharsets;

/** 秘密版本的企业/应用/用途归属数据，不是登录应用绑定或写入授权；不含秘密材料。 */
@JsonIgnoreType
record WecomSecretVersionBinding(String tenantId,String tenantCode,String applicationReference,String corpId,String agentId,Purpose purpose) {
    WecomSecretVersionBinding {
        require(tenantId!=null && tenantId.matches("[1-9][0-9]{0,18}"));
        try{require(Long.parseLong(tenantId)>0);}catch(NumberFormatException invalid){throw unavailable();}
        TenantCodeValidator.requireValid(tenantCode);require(!"system".equalsIgnoreCase(tenantCode));
        text(applicationReference);text(corpId);text(agentId);require(purpose!=null);
    }
    static WecomSecretVersionBinding configuration(Scope scope,Application application,WecomConfigurationValues values,Purpose purpose) {
        require(scope!=null && application!=null && values!=null);
        return new WecomSecretVersionBinding(scope.tenantId(),scope.tenantCode(),application.applicationReference(),values.corpId(),values.agentId(),purpose);
    }
    static WecomSecretVersionBinding currentApplication(RegisteredEntry entry,String corpId,String agentId) {
        require(entry!=null);
        return new WecomSecretVersionBinding(Long.toString(entry.tenantId()),entry.tenantCode(),entry.applicationReference(),corpId,agentId,Purpose.APPLICATION);
    }
    private static void text(String value){require(value!=null && !value.isBlank() && StandardCharsets.UTF_8.newEncoder().canEncode(value));}
    private static void require(boolean valid){if(!valid)throw unavailable();}
    private static IllegalArgumentException unavailable(){return new IllegalArgumentException("企微秘密版本归属无效");}
    @JsonValue @Override public String toString(){return "WecomSecretVersionBinding[秘密版本归属]";}
}
