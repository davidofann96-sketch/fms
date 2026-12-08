package com.fms.wecom;

import java.nio.charset.StandardCharsets;

/** 保存命令的普通冻结事实，不带秘密材料，也不代表授权或验证证明。 */
record WecomConfigurationInput(WecomConfigurationValues values,long expectedRevision,
        WecomConfigRequest.SecretAction secretAction,WecomConfigRequest.SecretAction verificationSecretAction) {
    static WecomConfigurationInput freeze(WecomConfigRequest input) {
        WecomConfigurationValues values=WecomConfigurationValues.from(input);
        require(input.secretAction()!=null && input.verificationSecretAction()!=null);
        String revision=input.expectedConfigRevision();
        require(revision!=null && revision.matches("[1-9][0-9]{0,18}"));
        long expected;
        try { expected=Long.parseLong(revision); }
        catch(NumberFormatException invalid) { throw invalid(); }
        validateSecret(input.secretAction(),input.appSecret());
        validateSecret(input.verificationSecretAction(),input.enterpriseVerifyCode());
        return new WecomConfigurationInput(values,expected,input.secretAction(),input.verificationSecretAction());
    }
    private static void validateSecret(WecomConfigRequest.SecretAction action,String supplied) {
        if(action==WecomConfigRequest.SecretAction.KEEP)require(supplied==null);
        else require(supplied!=null && !supplied.isBlank() && StandardCharsets.UTF_8.newEncoder().canEncode(supplied));
    }
    private static void require(boolean valid) { if(!valid)throw invalid(); }
    private static IllegalArgumentException invalid() { return new IllegalArgumentException("企微配置保存输入无效"); }
    @Override public String toString() { return "WecomConfigurationInput[本次保存冻结事实]"; }
}
