package com.fms.wecom;

import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;

@JsonDeserialize(using=WecomConfigRequestDeserializer.class)
public record WecomConfigRequest(
    @NotBlank String corpId,
    @NotBlank String agentId,
    String appSecret,
    String redirectUri,
    @NotNull Boolean enabled,
    @NotNull Boolean autoSync,
    @NotNull WecomFirstScanMode firstScanMode,
    @NotNull WecomVerifyMode verifyMode,
    String enterpriseVerifyCode,
    @NotNull @Positive Integer jwtExpiresHours,
    @NotNull @PositiveOrZero Integer refreshExpiresDays,
    @NotNull @PositiveOrZero Integer idleTimeoutHours,
    @NotNull String expectedConfigRevision,
    @NotNull SecretAction secretAction,
    @NotNull SecretAction verificationSecretAction
) {
    public WecomConfigRequest {
        if(jwtExpiresHours!=null && refreshExpiresDays!=null && idleTimeoutHours!=null) {
            WecomConfigurationValues.requireSessionOptions(jwtExpiresHours,refreshExpiresDays,idleTimeoutHours);
        }
    }
    /** 保留原Java调用形状；旧输入没有新保存所需的修订或秘密处理意图。 */
    public WecomConfigRequest(String corpId,String agentId,String appSecret,String redirectUri,
            Boolean enabled,Boolean autoSync,WecomFirstScanMode firstScanMode,WecomVerifyMode verifyMode,
            String enterpriseVerifyCode,Integer jwtExpiresHours,Integer refreshExpiresDays,Integer idleTimeoutHours) {
        this(corpId,agentId,appSecret,redirectUri,enabled,autoSync,firstScanMode,verifyMode,
            enterpriseVerifyCode,jwtExpiresHours,refreshExpiresDays,idleTimeoutHours,null,null,null);
    }
    /** 当前秘密引用保留，或准备新的不可变版本；不表示真实秘密操作已经获准。 */
    public enum SecretAction { KEEP, REPLACE }
    @Override public String toString() { return "WecomConfigRequest[企微配置输入]"; }
}
