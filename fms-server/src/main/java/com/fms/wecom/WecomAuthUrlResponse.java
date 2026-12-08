package com.fms.wecom;

public record WecomAuthUrlResponse(String authUrl) {
    @Override public String toString() { return "WecomAuthUrlResponse[授权链接已隐藏]"; }
}
