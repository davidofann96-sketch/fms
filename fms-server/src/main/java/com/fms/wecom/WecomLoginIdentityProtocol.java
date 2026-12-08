package com.fms.wecom;

import com.fasterxml.jackson.annotation.JsonIgnoreType;
import com.fasterxml.jackson.annotation.JsonValue;
import com.fms.wecom.WecomLoginAttempts.ExchangeClaim;
import com.fms.wecom.WecomLoginAttempts.ExchangeOutcome;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Objects;
import java.util.UUID;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 官方Web身份协议结果；不代替本地提交重核、02认证工厂或会话签发。 */
@JsonIgnoreType
final class WecomLoginIdentityProtocol {
    private final WecomFileSecretVersions secrets;
    private final WecomSingleRequestHttps transport;

    WecomLoginIdentityProtocol(WecomFileSecretVersions secrets) { this(secrets, new WecomSingleRequestHttps()); }
    WecomLoginIdentityProtocol(WecomFileSecretVersions secrets, WecomSingleRequestHttps transport) {
        this.secrets = Objects.requireNonNull(secrets); this.transport = Objects.requireNonNull(transport);
    }

    Response exchange(ExchangeClaim claim, String code) {
        try {
            require(!TransactionSynchronizationManager.isActualTransactionActive()
                && !TransactionSynchronizationManager.isSynchronizationActive());
            require(code != null && !code.isBlank() && StandardCharsets.UTF_8.newEncoder().canEncode(code));
            byte[] encoded = code.getBytes(StandardCharsets.UTF_8);
            try { require(encoded.length <= 512); } finally { Arrays.fill(encoded, (byte) 0); }
            long started = System.nanoTime();
            return secrets.useForExchange(claim, material -> {
                var application = claim.exchangeApplication();
                var token = transport.get(WecomSingleRequestHttps.Endpoint.TOKEN, application.corpId(), new String(material), remaining(started));
                if (token.number("errcode").signum() != 0) return Response.rejected(claim);
                long lifetime = Math.multiplyExact(token.number("expires_in").longValueExact(), 1_000_000_000L);
                require(lifetime > 0 && System.nanoTime() - started < lifetime);
                String value = token.token();
                claim.assertExchangeCurrent();
                var identity = transport.get(WecomSingleRequestHttps.Endpoint.IDENTITY, value, code, remaining(started));
                if (identity.number("errcode").signum() != 0) return Response.rejected(claim);
                Object member = identity.values().get("userid");
                Object nonMember = identity.values().get("openid");
                if (member == null) { require(validNonMemberIdentity(nonMember)); return Response.rejected(claim); }
                require(nonMember == null && validIdentityText(member));
                return new Response(claim, ExchangeOutcome.RESPONSE_RECEIVED, (String) member);
            });
        } catch (RuntimeException invalid) { throw unavailable(); }
    }

    private static Duration remaining(long started) {
        long elapsed = System.nanoTime() - started, limit = Duration.ofSeconds(10).toNanos();
        require(elapsed >= 0 && elapsed < limit); return Duration.ofNanos(limit - elapsed);
    }
    private static boolean validIdentityText(Object value) {
        return value instanceof String text && !text.isBlank() && StandardCharsets.UTF_8.newEncoder().canEncode(text);
    }
    private static boolean validNonMemberIdentity(Object value) {
        if (!validIdentityText(value)) return false;
        byte[] bytes = ((String) value).getBytes(StandardCharsets.UTF_8);
        try { return bytes.length <= 64; } finally { Arrays.fill(bytes, (byte) 0); }
    }
    private static void require(boolean valid) { if (!valid) throw unavailable(); }
    private static IllegalStateException unavailable() { return new IllegalStateException("企业微信扫码结果尚未确认"); }
    @Override public String toString() { return "WecomLoginIdentityProtocol[后台获取扫码人身份]"; }

    @JsonIgnoreType
    static final class Response {
        private final ExchangeClaim claim;
        private final UUID attemptId;
        private final WecomLoginAttempts.ApplicationBinding binding;
        private final WecomLoginAttempts.Purpose purpose;
        private final Instant receivedAt;
        private final ExchangeOutcome outcome;
        private final String memberUserId;
        private Response(ExchangeClaim claim, ExchangeOutcome outcome, String memberUserId) {
            this.claim = Objects.requireNonNull(claim); this.attemptId = claim.attemptId(); this.binding = claim.binding();
            this.purpose = claim.purpose(); this.receivedAt = claim.observedResponseAt();
            this.outcome = outcome; this.memberUserId = memberUserId;
        }
        private static Response rejected(ExchangeClaim claim) { return new Response(claim, ExchangeOutcome.REJECTED, null); }
        boolean isFor(ExchangeClaim candidate) { return candidate != null && claim == candidate; }
        UUID attemptId() { return attemptId; }
        WecomLoginAttempts.ApplicationBinding binding() { return binding; }
        WecomLoginAttempts.Purpose purpose() { return purpose; }
        Instant receivedAt() { return receivedAt; }
        ExchangeOutcome outcome() { return outcome; }
        String memberUserId() { require(outcome == ExchangeOutcome.RESPONSE_RECEIVED); return memberUserId; }
        @JsonValue @Override public String toString() { return "Response[扫码身份材料已隐藏]"; }
    }
}
