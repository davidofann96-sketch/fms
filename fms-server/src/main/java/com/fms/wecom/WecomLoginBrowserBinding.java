package com.fms.wecom;

import jakarta.servlet.http.Cookie;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.Arrays;
import java.util.Base64;
import org.springframework.http.ResponseCookie;

/** 浏览器来源校验只防登录CSRF，不代替原尝试、厂商身份或系统认证。 */
final class WecomLoginBrowserBinding {
    static final String COOKIE="__Host-fms-wecom-attempt";
    private static final String RECOVERY_COOKIE="__Host-fms-wecom-recovery";

    static String issue(WecomAuthUrlResponse authorization) {
        return issue(authorization.authUrl(), COOKIE);
    }

    static String issueRecovery(String authorizationUrl) { return issue(authorizationUrl, RECOVERY_COOKIE); }

    private static String issue(String authorizationUrl, String name) {
        String query=URI.create(authorizationUrl).getRawQuery();
        if(query==null)throw unavailable();
        var states=Arrays.stream(query.split("&")).filter(part->part.startsWith("state="))
            .map(part->URLDecoder.decode(part.substring(6),StandardCharsets.UTF_8)).toList();
        if(states.size()!=1)throw unavailable();
        return cookie(name,digest(states.getFirst()),Duration.ofMinutes(5));
    }

    static void require(String state,Cookie[] cookies) {
        require(state, cookies, COOKIE);
    }

    static void requireRecovery(String state, Cookie[] cookies) { require(state, cookies, RECOVERY_COOKIE); }

    private static void require(String state,Cookie[] cookies,String name) {
        if(cookies==null)throw unavailable();
        var found=Arrays.stream(cookies).filter(cookie->cookie!=null && name.equals(cookie.getName())).toList();
        if(found.size()!=1)throw unavailable();String actual=found.getFirst().getValue();
        if(actual==null || !actual.matches("[A-Za-z0-9_-]{43}")
            || !MessageDigest.isEqual(digest(state).getBytes(StandardCharsets.US_ASCII),actual.getBytes(StandardCharsets.US_ASCII)))throw unavailable();
    }

    static String clear(){return cookie(COOKIE,"",Duration.ZERO);}
    static String clearRecovery(){return cookie(RECOVERY_COOKIE,"",Duration.ZERO);}
    private static String cookie(String name,String value,Duration lifetime) {
        // __Host要求Secure、Path=/且无Domain，防止子域投放同名cookie。
        return ResponseCookie.from(name,value).httpOnly(true).secure(true).sameSite("Lax").path("/").maxAge(lifetime).build().toString();
    }
    private static String digest(String state) {
        if(state==null || !state.matches("[A-Za-z0-9_-]{43}"))throw unavailable();
        try{return Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(state.getBytes(StandardCharsets.US_ASCII)));}
        catch(NoSuchAlgorithmException failure){throw unavailable();}
    }
    private static IllegalStateException unavailable(){return new IllegalStateException("本次扫码来源不一致，请重新发起");}
}
