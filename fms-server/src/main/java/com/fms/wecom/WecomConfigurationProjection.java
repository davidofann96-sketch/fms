package com.fms.wecom;

import com.fms.wecom.WecomConfigurationCommands.Purpose;
import com.fms.wecom.WecomConfigurationCommands.Scope;
import com.fms.wecom.WecomConfigurationCommands.SecretVersions;
import com.fms.wecom.WecomConfigurationCommands.Stored;
import com.fms.wecom.WecomConfigResponse.Readiness;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

/** 只投影已授权读取的严格配置快照，不签发读取权、不读取秘密明文或发起网络验证。 */
final class WecomConfigurationProjection {
    private final SecretVersions secrets;
    WecomConfigurationProjection(SecretVersions secrets){this.secrets=Objects.requireNonNull(secrets);}

    WecomConfigResponse project(Scope scope,Stored stored) {
        Objects.requireNonNull(scope);Objects.requireNonNull(stored);
        if(stored.values()==null) {
            return new WecomConfigResponse(scope.tenantCode(),null,null,null,false,false,WecomFirstScanMode.auto_create,
                null,24,90,4,false,Long.toString(stored.revision()),false,false,Readiness.UNCONFIGURED);
        }
        Boolean app=available(scope,stored,Purpose.APPLICATION,stored.secretReference());
        Boolean verification=available(scope,stored,Purpose.FIRST_VERIFICATION,stored.verificationReference());
        boolean needsVerification=stored.values().verifyMode()==WecomVerifyMode.enterprise_code;
        Readiness readiness=Boolean.FALSE.equals(app) || (needsVerification && Boolean.FALSE.equals(verification))
            ?Readiness.SECRET_UNAVAILABLE:app==null || (needsVerification && verification==null)?Readiness.UNKNOWN:Readiness.READY;
        var value=stored.values();
        return new WecomConfigResponse(scope.tenantCode(),value.corpId(),value.agentId(),value.redirectUri(),value.enabled(),
            value.autoSync(),value.firstScanMode(),value.verifyMode(),value.jwtExpiresHours(),value.refreshExpiresDays(),
            value.idleTimeoutHours(),readiness==Readiness.READY,Long.toString(stored.revision()),Boolean.TRUE.equals(app),Boolean.TRUE.equals(verification),readiness);
    }

    private Boolean available(Scope scope,Stored stored,Purpose purpose,String reference) {
        if(reference==null || reference.isBlank() || !StandardCharsets.UTF_8.newEncoder().canEncode(reference))return false;
        try {return secrets.available(scope,stored.application(),stored.values(),purpose,reference);}
        catch(RuntimeException unknown){return null;} // 未取得该用途的就绪事实，不影响当前不需要此用途的配置。
    }
}
