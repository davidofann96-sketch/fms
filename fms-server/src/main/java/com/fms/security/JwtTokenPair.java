package com.fms.security;

public record JwtTokenPair(String accessToken, String refreshToken, long expiresInSeconds) {
    @Override public String toString(){return "会话令牌对[仅安全交付]";}
}
