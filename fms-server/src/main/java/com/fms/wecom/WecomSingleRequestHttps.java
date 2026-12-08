package com.fms.wecom;

import com.fasterxml.jackson.annotation.JsonIgnoreType;
import com.fms.wecom.WecomProtocolResponse.Fields;
import com.fms.wecom.WecomProtocolResponse.ResponseBody;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.KeyManagementException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLContextSpi;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLServerSocketFactory;
import javax.net.ssl.SSLSessionContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 扫码协议专用：固定官方端点、每次私有客户端，失败不重放一次性材料。 */
@JsonIgnoreType
final class WecomSingleRequestHttps {
    enum Endpoint { TOKEN, IDENTITY }

    Fields get(Endpoint endpoint, String first, String second, Duration timeout) {
        long started = System.nanoTime();
        HttpClient client = null;
        CompletableFuture<HttpResponse<Fields>> pending = null;
        var cancelled = new AtomicBoolean();
        var body = new AtomicReference<ResponseBody>();
        try {
            require(!TransactionSynchronizationManager.isActualTransactionActive()
                && !TransactionSynchronizationManager.isSynchronizationActive());
            require(timeout != null && !timeout.isNegative() && !timeout.isZero()
                && timeout.compareTo(Duration.ofSeconds(10)) <= 0);
            requireRuntime();
            long limit = timeout.toNanos();
            var request = HttpRequest.newBuilder(uri(endpoint, first, second)).timeout(remaining(started, limit))
                .header("Accept", "application/json").GET().build();
            client = singleRequestClient(SSLContext.getDefault(), remaining(started, limit));
            Set<String> wanted = endpoint == Endpoint.TOKEN
                ? Set.of("errcode", "access_token", "expires_in") : Set.of("errcode", "userid", "openid");
            pending = client.sendAsync(request, info -> {
                try {
                    var reader = new ResponseBody(wanted, Set.of("access_token", "userid", "openid"), 65536);
                    body.set(reader); if (cancelled.get()) reader.cancel(); return reader;
                } catch (Exception invalid) { throw unavailable(); }
            });
            var response = pending.get(remaining(started, limit).toNanos(), TimeUnit.NANOSECONDS);
            require(response.statusCode() == 200 && response.body() != null);
            return response.body();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt(); throw unavailable();
        } catch (Exception invalid) { throw unavailable(); }
        finally {
            cancelled.set(true);
            var reader = body.get(); if (reader != null) reader.cancel();
            if (pending != null && !pending.isDone()) pending.cancel(true);
            if (client != null) {
                client.shutdownNow();
                try { client.awaitTermination(Duration.ofMillis(250)); }
                catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
            }
        }
    }

    static URI uri(Endpoint endpoint, String first, String second) {
        require(endpoint != null && first != null && second != null);
        String query = endpoint == Endpoint.TOKEN ? "gettoken?corpid=" + encode(first) + "&corpsecret=" + encode(second)
            : "auth/getuserinfo?access_token=" + encode(first) + "&code=" + encode(second);
        return URI.create("https://qyapi.weixin.qq.com/cgi-bin/" + query);
    }

    static HttpClient singleRequestClient(SSLContext trusted, Duration timeout) {
        var parameters = trusted.getDefaultSSLParameters();
        parameters.setEndpointIdentificationAlgorithm("HTTPS");
        parameters.setApplicationProtocols(new String[] { "http/1.1" });
        return HttpClient.newBuilder().sslContext(new SingleEngineContext(trusted)).sslParameters(parameters)
            .version(HttpClient.Version.HTTP_1_1).followRedirects(HttpClient.Redirect.NEVER)
            .proxy(HttpClient.Builder.NO_PROXY).connectTimeout(timeout).build();
    }

    private static void requireRuntime() {
        // shortcut: 已核21.0.8+12的内部重试路径；升级JDK前补核并重跑真实TLS断流计数。
        require("21.0.8+12-LTS-250".equals(Runtime.version().toString()));
        for (String name : Set.of("jdk.httpclient.HttpClient.log", "jdk.internal.httpclient.debug",
                "jdk.internal.httpclient.websocket.debug", "jdk.internal.httpclient.hpack.debug", "javax.net.debug")) {
            String value = System.getProperty(name); require(value == null || value.isBlank());
        }
        require(!Boolean.parseBoolean(System.getProperty("jdk.internal.httpclient.disableHostnameVerification")));
        // 当前开关不能证明历史缓存状态；生产装配仍须核安全启动及运行中不改全局诊断的门禁。
    }

    private static final class SingleEngineContext extends SSLContext {
        SingleEngineContext(SSLContext delegate) {
            super(new SingleEngineSpi(delegate), delegate.getProvider(), delegate.getProtocol());
        }
    }

    private static final class SingleEngineSpi extends SSLContextSpi {
        private final SSLContext delegate;
        private final AtomicBoolean used = new AtomicBoolean();
        SingleEngineSpi(SSLContext delegate) { this.delegate = delegate; }
        private void take() { require(used.compareAndSet(false, true)); }
        @Override protected SSLEngine engineCreateSSLEngine(String host, int port) { take(); return delegate.createSSLEngine(host, port); }
        @Override protected SSLEngine engineCreateSSLEngine() { take(); return delegate.createSSLEngine(); }
        @Override protected void engineInit(KeyManager[] keys, TrustManager[] trust, SecureRandom random) throws KeyManagementException {
            throw new KeyManagementException("扫码TLS上下文不允许重设");
        }
        @Override protected SSLSocketFactory engineGetSocketFactory() { throw unavailable(); }
        @Override protected SSLServerSocketFactory engineGetServerSocketFactory() { throw unavailable(); }
        @Override protected SSLSessionContext engineGetClientSessionContext() { return delegate.getClientSessionContext(); }
        @Override protected SSLSessionContext engineGetServerSessionContext() { return delegate.getServerSessionContext(); }
        @Override protected SSLParameters engineGetDefaultSSLParameters() { return delegate.getDefaultSSLParameters(); }
        @Override protected SSLParameters engineGetSupportedSSLParameters() { return delegate.getSupportedSSLParameters(); }
    }

    private static String encode(String value) { return URLEncoder.encode(value, StandardCharsets.UTF_8); }
    private static Duration remaining(long started, long limit) {
        long elapsed = System.nanoTime() - started; require(elapsed >= 0 && elapsed < limit);
        return Duration.ofNanos(limit - elapsed);
    }
    private static void require(boolean valid) { if (!valid) throw unavailable(); }
    private static IllegalStateException unavailable() { return new IllegalStateException("企业微信身份请求不可用"); }
    @Override public String toString() { return "WecomSingleRequestHttps[固定扫码协议]"; }
}
