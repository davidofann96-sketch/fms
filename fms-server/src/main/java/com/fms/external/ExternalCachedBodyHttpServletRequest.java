package com.fms.external;

import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.Part;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.http.ContentDisposition;

public final class ExternalCachedBodyHttpServletRequest extends HttpServletRequestWrapper {
    static final int DEFAULT_MAX_BODY_BYTES = 10 * 1024 * 1024;
    private static final byte[] CRLF = new byte[]{'\r', '\n'};
    private static final byte[] HEADER_SEPARATOR = new byte[]{'\r', '\n', '\r', '\n'};
    private static final int MAX_BOUNDARY_LENGTH = 70;
    private static final int MAX_HEADER_BYTES = 64 * 1024;
    private static final int MAX_PARTS = 32;
    private final byte[] body;
    private Collection<Part> multipartParts;

    ExternalCachedBodyHttpServletRequest(HttpServletRequest request) throws IOException {
        this(request, DEFAULT_MAX_BODY_BYTES);
    }

    ExternalCachedBodyHttpServletRequest(HttpServletRequest request, int maxBodyBytes) throws IOException {
        super(request);
        if (maxBodyBytes <= 0) {
            throw new IllegalArgumentException("请求正文上限必须为正数");
        }
        if (request.getContentLengthLong() > maxBodyBytes) {
            throw new BodyLimitExceededException(maxBodyBytes);
        }
        body = readBounded(request.getInputStream(), maxBodyBytes);
    }

    byte[] body() {
        return body.clone();
    }

    /** 从限长原始请求流解析 multipart，不调用容器默认的 getParts。 */
    public static Collection<Part> boundedParts(HttpServletRequest request, int maxBodyBytes)
            throws IOException, ServletException {
        var bounded = new ExternalCachedBodyHttpServletRequest(request, maxBodyBytes);
        return bounded.parseMultipartParts();
    }

    private byte[] readBounded(InputStream input, int maxBodyBytes) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream(Math.min(maxBodyBytes, 8192));
        byte[] buffer = new byte[Math.min(maxBodyBytes, 8192)];
        int total = 0;
        while (true) {
            int remaining = maxBodyBytes - total;
            int readLimit = Math.min(buffer.length, remaining + 1);
            int read = input.read(buffer, 0, readLimit);
            if (read < 0) {
                return output.toByteArray();
            }
            if (read == 0) {
                int single = input.read();
                if (single < 0) {
                    return output.toByteArray();
                }
                if (remaining == 0) {
                    throw new BodyLimitExceededException(maxBodyBytes);
                }
                output.write(single);
                total++;
                continue;
            }
            if (read > remaining) {
                throw new BodyLimitExceededException(maxBodyBytes);
            }
            output.write(buffer, 0, read);
            total += read;
        }
    }

    static final class BodyLimitExceededException extends IOException {
        private final int maxBodyBytes;

        BodyLimitExceededException(int maxBodyBytes) {
            super(message(maxBodyBytes));
            this.maxBodyBytes = maxBodyBytes;
        }

        int maxBodyBytes() {
            return maxBodyBytes;
        }

        private static String message(int maxBodyBytes) {
            return maxBodyBytes % (1024 * 1024) == 0
                ? "外部接口请求正文不能超过 " + (maxBodyBytes / (1024 * 1024)) + "MB"
                : "外部接口请求正文不能超过 " + maxBodyBytes + " 字节";
        }
    }

    @Override
    public ServletInputStream getInputStream() {
        ByteArrayInputStream input = new ByteArrayInputStream(body);
        return new ServletInputStream() {
            @Override
            public boolean isFinished() {
                return input.available() == 0;
            }

            @Override
            public boolean isReady() {
                return true;
            }

            @Override
            public void setReadListener(ReadListener readListener) {
                if (readListener == null) {
                    throw new IllegalArgumentException("ReadListener is required.");
                }
            }

            @Override
            public int read() {
                return input.read();
            }

            @Override
            public int read(byte[] target, int offset, int length) {
                return input.read(target, offset, length);
            }
        };
    }

    @Override
    public BufferedReader getReader() {
        String encoding = getCharacterEncoding();
        Charset charset = encoding == null ? StandardCharsets.UTF_8 : Charset.forName(encoding);
        return new BufferedReader(new InputStreamReader(getInputStream(), charset));
    }

    @Override
    public int getContentLength() {
        return body.length;
    }

    @Override
    public long getContentLengthLong() {
        return body.length;
    }

    @Override
    public Collection<Part> getParts() throws IOException, ServletException {
        if (!isMultipartFormData()) {
            return super.getParts();
        }
        if (multipartParts != null) {
            return multipartParts;
        }
        synchronized (this) {
            if (multipartParts != null) {
                return multipartParts;
            }
            if (body.length == 0) {
                Collection<Part> delegated = super.getParts();
                multipartParts = delegated == null || delegated.isEmpty()
                    ? List.of()
                    : List.copyOf(delegated);
            } else {
                multipartParts = parseMultipartParts();
            }
            return multipartParts;
        }
    }

    @Override
    public Part getPart(String name) throws IOException, ServletException {
        if (name == null) {
            return null;
        }
        return getParts().stream()
            .filter(part -> name.equals(part.getName()))
            .findFirst()
            .orElse(null);
    }

    private boolean isMultipartFormData() {
        String contentType = getContentType();
        return contentType != null && contentType.toLowerCase(Locale.ROOT).startsWith("multipart/form-data");
    }

    private List<Part> parseMultipartParts() throws ServletException {
        String boundary = multipartBoundary();
        byte[] delimiter = ("--" + boundary).getBytes(StandardCharsets.ISO_8859_1);
        if (!matches(body, 0, delimiter)) {
            throw malformedMultipart();
        }

        int position = delimiter.length;
        if (matches(body, position, new byte[]{'-', '-'})) {
            return List.of();
        }
        position = requireCrlf(position);

        List<Part> parts = new ArrayList<>();
        while (true) {
            if (parts.size() >= MAX_PARTS) {
                throw malformedMultipart();
            }
            int headersEnd = indexOf(body, HEADER_SEPARATOR, position);
            if (headersEnd < 0 || headersEnd - position > MAX_HEADER_BYTES) {
                throw malformedMultipart();
            }
            ParsedHeaders headers = parseHeaders(position, headersEnd);
            int contentStart = headersEnd + HEADER_SEPARATOR.length;
            int boundaryStart = findBoundary(contentStart, delimiter);
            if (boundaryStart < 0) {
                throw malformedMultipart();
            }
            byte[] content = java.util.Arrays.copyOfRange(body, contentStart, boundaryStart);
            parts.add(new CachedPart(headers.name(), headers.fileName(), headers.contentType(), content, headers.values()));

            int afterDelimiter = boundaryStart + CRLF.length + delimiter.length;
            if (matches(body, afterDelimiter, new byte[]{'-', '-'})) {
                return List.copyOf(parts);
            }
            position = requireCrlf(afterDelimiter);
        }
    }

    private String multipartBoundary() throws ServletException {
        String contentType = getContentType();
        for (String parameter : contentType.substring(contentType.indexOf(';') + 1).split(";")) {
            int equals = parameter.indexOf('=');
            if (equals < 0 || !parameter.substring(0, equals).trim().equalsIgnoreCase("boundary")) {
                continue;
            }
            String boundary = parameter.substring(equals + 1).trim();
            if (boundary.length() >= 2 && boundary.startsWith("\"") && boundary.endsWith("\"")) {
                boundary = boundary.substring(1, boundary.length() - 1);
            }
            if (boundary.isEmpty() || boundary.length() > MAX_BOUNDARY_LENGTH ||
                boundary.chars().anyMatch(value -> value < 0x20 || value > 0x7e)) {
                throw malformedMultipart();
            }
            return boundary;
        }
        throw malformedMultipart();
    }

    private ParsedHeaders parseHeaders(int start, int end) throws ServletException {
        Map<String, List<String>> values = new LinkedHashMap<>();
        int position = start;
        while (position < end) {
            int lineEnd = indexOf(body, CRLF, position, end);
            if (lineEnd < 0 || lineEnd == position) {
                if (lineEnd < 0 && matches(body, end, CRLF)) {
                    lineEnd = end;
                } else {
                    throw malformedMultipart();
                }
            }
            String line = new String(body, position, lineEnd - position, StandardCharsets.ISO_8859_1);
            int colon = line.indexOf(':');
            if (colon <= 0) {
                throw malformedMultipart();
            }
            String name = line.substring(0, colon).trim().toLowerCase(Locale.ROOT);
            String value = line.substring(colon + 1).trim();
            values.computeIfAbsent(name, ignored -> new ArrayList<>()).add(value);
            position = lineEnd + CRLF.length;
        }
        String disposition = firstHeader(values, "content-disposition");
        if (disposition == null) {
            throw malformedMultipart();
        }
        try {
            ContentDisposition parsed = ContentDisposition.parse(disposition);
            if (parsed.getName() == null || parsed.getName().isBlank()) {
                throw malformedMultipart();
            }
            return new ParsedHeaders(
                parsed.getName(),
                parsed.getFilename(),
                firstHeader(values, "content-type"),
                immutableHeaders(values)
            );
        } catch (IllegalArgumentException exception) {
            throw malformedMultipart();
        }
    }

    private Map<String, List<String>> immutableHeaders(Map<String, List<String>> values) {
        Map<String, List<String>> copy = new LinkedHashMap<>();
        values.forEach((name, headers) -> copy.put(name, List.copyOf(headers)));
        return Collections.unmodifiableMap(copy);
    }

    private String firstHeader(Map<String, List<String>> values, String name) {
        List<String> headers = values.get(name);
        return headers == null || headers.isEmpty() ? null : headers.get(0);
    }

    private int findBoundary(int from, byte[] delimiter) {
        for (int position = from; position <= body.length - CRLF.length - delimiter.length; position++) {
            if (!matches(body, position, CRLF) || !matches(body, position + CRLF.length, delimiter)) {
                continue;
            }
            int afterDelimiter = position + CRLF.length + delimiter.length;
            if (matches(body, afterDelimiter, new byte[]{'-', '-'}) ||
                matches(body, afterDelimiter, CRLF)) {
                return position;
            }
        }
        return -1;
    }

    private int requireCrlf(int position) throws ServletException {
        if (!matches(body, position, CRLF)) {
            throw malformedMultipart();
        }
        return position + CRLF.length;
    }

    private int indexOf(byte[] source, byte[] target, int from) {
        return indexOf(source, target, from, source.length);
    }

    private int indexOf(byte[] source, byte[] target, int from, int end) {
        for (int position = from; position <= end - target.length; position++) {
            if (matches(source, position, target)) {
                return position;
            }
        }
        return -1;
    }

    private boolean matches(byte[] source, int offset, byte[] target) {
        if (offset < 0 || offset + target.length > source.length) {
            return false;
        }
        for (int index = 0; index < target.length; index++) {
            if (source[offset + index] != target[index]) {
                return false;
            }
        }
        return true;
    }

    private ServletException malformedMultipart() {
        return new ServletException("Multipart request is malformed.");
    }

    private record ParsedHeaders(
        String name,
        String fileName,
        String contentType,
        Map<String, List<String>> values
    ) {
    }

    private static final class CachedPart implements Part {
        private final String name;
        private final String fileName;
        private final String contentType;
        private final byte[] content;
        private final Map<String, List<String>> headers;

        private CachedPart(
            String name,
            String fileName,
            String contentType,
            byte[] content,
            Map<String, List<String>> headers
        ) {
            this.name = name;
            this.fileName = fileName;
            this.contentType = contentType;
            this.content = content;
            this.headers = headers;
        }

        @Override
        public InputStream getInputStream() {
            return new ByteArrayInputStream(content);
        }

        @Override
        public String getContentType() {
            return contentType;
        }

        @Override
        public String getName() {
            return name;
        }

        @Override
        public String getSubmittedFileName() {
            return fileName;
        }

        @Override
        public long getSize() {
            return content.length;
        }

        @Override
        public void write(String fileName) throws IOException {
            throw new IOException("Cached multipart parts cannot be written.");
        }

        @Override
        public void delete() {
            // The request-scoped cached bytes are released with the wrapper.
        }

        @Override
        public String getHeader(String name) {
            List<String> values = headers.get(name.toLowerCase(Locale.ROOT));
            return values == null || values.isEmpty() ? null : values.get(0);
        }

        @Override
        public Collection<String> getHeaders(String name) {
            List<String> values = headers.get(name.toLowerCase(Locale.ROOT));
            return values == null ? List.of() : values;
        }

        @Override
        public Collection<String> getHeaderNames() {
            return headers.keySet();
        }
    }
}
