package com.fms.wecom;

import com.fasterxml.jackson.annotation.JsonIgnoreType;
import com.fms.wecom.WecomConfigurationCommands.Candidate;
import com.fms.wecom.WecomProtocolResponse.Fields;
import com.fms.wecom.WecomProtocolResponse.ResponseBody;
import com.fms.wecom.WecomConfigurationCommands.Purpose;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 自建应用配置校验；只使用官方两个只读接口，不签发配置证明或系统登录会话。 */
@JsonIgnoreType
final class WecomConfigurationProtocol implements WecomConfigurationCommands.Protocol {
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(10);
    private static final Set<String> TOKEN_FIELDS = Set.of("errcode", "access_token", "expires_in");
    private static final Set<String> APPLICATION_FIELDS = Set.of("errcode", "agentid", "close");
    private final WecomFileSecretVersions secrets;
    private final WecomConfigurationRegistrations registrations;
    private final HttpClient client;
    private final Duration timeout;

    WecomConfigurationProtocol(WecomFileSecretVersions secrets, WecomConfigurationRegistrations registrations) {
        this(secrets, registrations, HttpClient.newBuilder().connectTimeout(REQUEST_TIMEOUT).followRedirects(HttpClient.Redirect.NEVER).build(), REQUEST_TIMEOUT);
    }

    WecomConfigurationProtocol(WecomFileSecretVersions secrets, WecomConfigurationRegistrations registrations, HttpClient client, Duration timeout) {
        this.secrets = Objects.requireNonNull(secrets); this.registrations = Objects.requireNonNull(registrations);
        this.client = Objects.requireNonNull(client); this.timeout = Objects.requireNonNull(timeout);
        require(client.followRedirects() == HttpClient.Redirect.NEVER && !timeout.isNegative() && !timeout.isZero() && timeout.compareTo(REQUEST_TIMEOUT) <= 0);
    }

    @Override public void validate(Candidate candidate) {
        try {
            var budget = new Budget(System.nanoTime(), timeout.toNanos());
            outsideTransaction(); require(candidate != null);
            String agent = agentId(candidate.values().agentId());
            for (int attempt = 0; attempt < 2; attempt++) {
                require(registrations.requireCurrent(candidate.scope(), candidate.values()).equals(candidate.application()));
                require(secrets.available(candidate.scope(), candidate.application(), candidate.values(), Purpose.APPLICATION, candidate.secretReference()));
                // 新的配置校验必须实际核本次Secret；旧token仍可用不能证明供应方仍接受该Secret。
                Token token = secrets.use(candidate.scope(), candidate.application(), candidate.values(), Purpose.APPLICATION, candidate.secretReference(), material -> {
                    long issued = System.nanoTime();
                    Fields response = get("gettoken", "corpid=" + encode(candidate.values().corpId()) + "&corpsecret=" + encode(new String(material)), TOKEN_FIELDS, budget);
                    require(response.number("errcode").signum() == 0 && response.number("expires_in").signum() > 0);
                    return new Token(response.token(), issued, Math.multiplyExact(response.number("expires_in").longValueExact(), 1_000_000_000L));
                });
                require(token.current());
                Fields application = get("agent/get", "access_token=" + encode(token.value()) + "&agentid=" + agent, APPLICATION_FIELDS, budget);
                int error = application.number("errcode").intValueExact();
                if (error == 40014 || error == 42001) { require(attempt == 0); continue; }
                require(error == 0 && agent.equals(application.number("agentid").toString()) && application.number("close").signum() == 0);
                return;
            }
            throw failure();
        } catch (com.fms.common.exception.BusinessException | WecomConfigurationFailure classified) { throw classified; }
        catch (IllegalArgumentException input) { throw input; }
        catch (RuntimeException invalid) { throw failure(); }
    }

    private Fields get(String path, String query, Set<String> wanted, Budget budget) {
        var cancelled = new AtomicBoolean(); var body = new AtomicReference<ResponseBody>();
        CompletableFuture<HttpResponse<Fields>> pending = null;
        try {
            outsideTransaction();
            var request = HttpRequest.newBuilder(URI.create("https://qyapi.weixin.qq.com/cgi-bin/" + path + "?" + query))
                .timeout(Duration.ofNanos(budget.remaining())).header("Accept", "application/json").GET().build();
            pending = client.sendAsync(request, info -> {
                if (info.statusCode() != 200) return HttpResponse.BodySubscribers.replacing(new Fields(Map.of()));
                try {
                    var reader = new ResponseBody(wanted, Set.of("access_token"), Long.MAX_VALUE); body.set(reader);
                    if (cancelled.get()) reader.cancel();
                    return reader;
                } catch (IOException invalid) { throw failure(); }
            });
            var response = pending.get(budget.remaining(), TimeUnit.NANOSECONDS);
            require(response.statusCode() == 200 && response.body() != null);
            return response.body();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt(); throw failure();
        } catch (Exception invalid) { throw failure(); }
        finally {
            cancelled.set(true);
            var reader = body.get(); if (reader != null) reader.cancel();
            if (pending != null && !pending.isDone()) pending.cancel(true);
        }
    }

    private static String agentId(String value) {
        require(value != null && !value.isEmpty() && value.chars().allMatch(c -> c >= '0' && c <= '9'));
        int first = 0; while (first < value.length() - 1 && value.charAt(first) == '0') first++;
        return value.substring(first);
    }

    private static String encode(String value) { return URLEncoder.encode(value, StandardCharsets.UTF_8); }
    private static void outsideTransaction() { require(!TransactionSynchronizationManager.isActualTransactionActive() && !TransactionSynchronizationManager.isSynchronizationActive()); }
    private static void require(boolean valid) { if (!valid) throw failure(); }
    private static WecomConfigurationFailure failure() { return WecomConfigurationFailure.unavailable(); }
    @Override public String toString() { return "WecomConfigurationProtocol[配置连接验证]"; }

    private record Budget(long started, long nanos) {
        long remaining() { long elapsed = System.nanoTime() - started; require(elapsed >= 0 && elapsed < nanos); return nanos - elapsed; }
    }
    private record Token(String value, long issued, long nanos) {
        boolean current() { long elapsed = System.nanoTime() - issued; return elapsed >= 0 && elapsed < nanos; }
        @Override public String toString() { return "Token[本次配置校验]"; }
    }

}
