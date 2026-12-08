package com.fms.wecom;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.core.async.ByteArrayFeeder;
import java.io.IOException;
import java.math.BigInteger;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Flow;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** 仅保留本次消费者声明的顶层字段；不积累无关人员与票据。 */
final class WecomProtocolResponse {
    private WecomProtocolResponse() {}
    private static void require(boolean valid) { if (!valid) throw failure(); }
    private static IllegalStateException failure() { return new IllegalStateException("企业微信响应不可用"); }
    record Fields(Map<String, Object> values) {
        Fields { values = Map.copyOf(values); }
        BigInteger number(String name) { Object value = values.get(name); require(value instanceof BigInteger); return (BigInteger) value; }
        String token() {
            Object value = values.get("access_token"); require(value instanceof String);
            String token = (String) value;
            require(!token.isBlank() && StandardCharsets.UTF_8.newEncoder().canEncode(token));
            byte[] encoded = token.getBytes(StandardCharsets.UTF_8);
            try { require(encoded.length <= 512); return token; }
            finally { Arrays.fill(encoded, (byte) 0); }
        }
        @Override public String toString() { return "Fields[受控协议字段]"; }
    }

    /** 每批消费后才请求下一批；不构建或保留人员/部门等无关返回数据。 */
    static final class ResponseBody implements HttpResponse.BodySubscriber<Fields> {
        private final JsonParser parser = new JsonFactory().createNonBlockingByteArrayParser();
        private final ByteArrayFeeder feeder = (ByteArrayFeeder) parser.getNonBlockingInputFeeder();
        private final Set<String> wanted;
        private final Set<String> strings;
        private final long maximumBytes;
        private long receivedBytes;
        private final Set<String> seen = new HashSet<>();
        private final Map<String, Object> values = new HashMap<>();
        private final byte[] scratch = new byte[8192];
        private final CompletableFuture<Fields> result = new CompletableFuture<>();
        private final AtomicReference<Flow.Subscription> subscription = new AtomicReference<>();
        private final AtomicBoolean terminal = new AtomicBoolean(), busy = new AtomicBoolean();
        private boolean started, ended, eof;
        private int depth;
        private String field;

        ResponseBody(Set<String> wanted, Set<String> strings, long maximumBytes) throws IOException {
            this.wanted = Set.copyOf(wanted); this.strings = Set.copyOf(strings);
            require(maximumBytes > 0); this.maximumBytes = maximumBytes;
        }
        @Override public CompletionStage<Fields> getBody() { return result; }

        @Override public void onSubscribe(Flow.Subscription incoming) {
            if (!subscription.compareAndSet(null, incoming) || terminal.get()) { incoming.cancel(); return; }
            incoming.request(1);
        }

        @Override public void onNext(List<ByteBuffer> buffers) {
            if (terminal.get()) return;
            if (!busy.compareAndSet(false, true)) { cancel(); return; }
            try {
                for (ByteBuffer buffer : buffers) {
                    require(buffer.remaining() <= maximumBytes - receivedBytes); receivedBytes += buffer.remaining();
                    while (buffer.hasRemaining() && !terminal.get()) {
                        int count = Math.min(buffer.remaining(), scratch.length); buffer.get(scratch, 0, count);
                        require(feeder.needMoreInput()); feeder.feedInput(scratch, 0, count); drain();
                    }
                }
            } catch (IOException | RuntimeException invalid) { cancel(); }
            finally { busy.set(false); if (terminal.get()) cleanIfIdle(); }
            if (!terminal.get()) subscription.get().request(1);
        }

        @Override public void onComplete() {
            if (terminal.get()) return;
            if (!busy.compareAndSet(false, true)) { cancel(); return; }
            try {
                feeder.endOfInput(); drain(); require(started && ended && eof && depth == 0);
                Fields fields = new Fields(values);
                if (terminal.compareAndSet(false, true)) result.complete(fields);
            } catch (IOException | RuntimeException invalid) { cancel(); }
            finally { busy.set(false); if (terminal.get()) cleanIfIdle(); }
        }

        @Override public void onError(Throwable invalid) { cancel(); }

        void cancel() {
            terminal.set(true); result.completeExceptionally(failure());
            var active = subscription.get(); if (active != null) { try { active.cancel(); } catch (RuntimeException ignored) {} }
            // 取消不等待解析线程；它退出本地处理后负责清理，禁止在网络截止处争抢monitor。
            cleanIfIdle();
        }

        private void cleanIfIdle() {
            if (!busy.compareAndSet(false, true)) return;
            try { try { parser.close(); } catch (IOException ignored) {} values.clear(); Arrays.fill(scratch, (byte) 0); }
            finally { busy.set(false); }
        }

        private void drain() throws IOException {
            while (!terminal.get()) {
                JsonToken token = parser.nextToken();
                if (token == JsonToken.NOT_AVAILABLE) return;
                if (token == null) { eof = true; return; }
                if (token == JsonToken.START_OBJECT || token == JsonToken.START_ARRAY) {
                    if (depth == 0) { require(!started && token == JsonToken.START_OBJECT); started = true; }
                    else require(depth != 1 || field == null || !wanted.contains(field));
                    depth++;
                } else if (token == JsonToken.END_OBJECT || token == JsonToken.END_ARRAY) {
                    require(depth > 0); if (--depth == 0) ended = true;
                } else if (token == JsonToken.FIELD_NAME) {
                    if (depth == 1) { field = parser.currentName(); if (wanted.contains(field)) require(seen.add(field)); }
                } else {
                    require(depth > 0 && !ended);
                    if (depth == 1 && field != null && wanted.contains(field)) {
                        if (strings.contains(field)) { require(token == JsonToken.VALUE_STRING); values.put(field, parser.getText()); }
                        else { require(token == JsonToken.VALUE_NUMBER_INT); values.put(field, parser.getBigIntegerValue()); }
                    }
                }
            }
        }
    }
}
