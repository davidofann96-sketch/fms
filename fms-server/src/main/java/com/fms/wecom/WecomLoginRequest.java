package com.fms.wecom;

import jakarta.validation.constraints.NotBlank;

public record WecomLoginRequest(
    String tenantCode,
    @NotBlank String code,
    String verificationCode,
    @NotBlank String state
) {
    public WecomLoginRequest(String tenantCode,String code,String verificationCode) {
        this(tenantCode,code,verificationCode,null);
    }
    @Override public String toString(){return "企微登录请求[扫码材料已隐藏]";}
}
