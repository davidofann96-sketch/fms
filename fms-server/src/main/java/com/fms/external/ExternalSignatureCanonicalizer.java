package com.fms.external;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.StringJoiner;
import org.springframework.stereotype.Component;

@Component
class ExternalSignatureCanonicalizer {
    private static final String EXTERNAL_BASE_PATH = "/api/external/v1";
    private static final char[] HEX = "0123456789ABCDEF".toCharArray();

    String canonical(
        String method,
        String normalizedPath,
        String timestamp,
        String nonce,
        byte[] rawBody
    ) {
        if (method == null || normalizedPath == null || timestamp == null || nonce == null) {
            throw new IllegalArgumentException("External signature fields are incomplete.");
        }
        String bodyHash = HexFormat.of().formatHex(sha256(rawBody == null ? new byte[0] : rawBody));
        return String.join(
            "\n",
            method.toUpperCase(),
            normalizePath(normalizedPath),
            timestamp,
            nonce,
            bodyHash
        );
    }

    private String normalizePath(String requestTarget) {
        int queryStart = requestTarget.indexOf('?');
        String pathname = queryStart < 0 ? requestTarget : requestTarget.substring(0, queryStart);
        if (pathname.indexOf('#') >= 0 ||
            (!pathname.equals(EXTERNAL_BASE_PATH) && !pathname.startsWith(EXTERNAL_BASE_PATH + "/"))) {
            throw new IllegalArgumentException("External signature path is invalid.");
        }
        if (queryStart < 0) return pathname;
        String query = normalizeQuery(requestTarget.substring(queryStart + 1));
        return query.isEmpty() ? pathname : pathname + "?" + query;
    }

    private String normalizeQuery(String rawQuery) {
        if (rawQuery.isEmpty()) return "";
        List<QueryParameter> parameters = new ArrayList<>();
        for (String component : rawQuery.split("&", -1)) {
            int equals = component.indexOf('=');
            String rawKey = equals < 0 ? component : component.substring(0, equals);
            String rawValue = equals < 0 ? "" : component.substring(equals + 1);
            String key = encodeComponent(decodeComponent(rawKey));
            if (key.isEmpty()) throw new IllegalArgumentException("External signature query key is invalid.");
            String value = encodeComponent(decodeComponent(rawValue));
            parameters.add(new QueryParameter(key, value));
        }
        parameters.sort(Comparator.comparing(QueryParameter::key).thenComparing(QueryParameter::value));
        StringJoiner normalized = new StringJoiner("&");
        parameters.forEach(parameter -> normalized.add(parameter.key() + "=" + parameter.value()));
        return normalized.toString();
    }

    private String decodeComponent(String value) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(value.length());
        for (int index = 0; index < value.length();) {
            char current = value.charAt(index);
            if (current == '%') {
                if (index + 2 >= value.length()) throw new IllegalArgumentException("External signature query encoding is invalid.");
                int high = hex(value.charAt(index + 1));
                int low = hex(value.charAt(index + 2));
                if (high < 0 || low < 0) throw new IllegalArgumentException("External signature query encoding is invalid.");
                bytes.write((high << 4) | low);
                index += 3;
            } else if (current == '+') {
                bytes.write(' ');
                index++;
            } else {
                int codePoint = value.codePointAt(index);
                byte[] encoded = new String(Character.toChars(codePoint)).getBytes(StandardCharsets.UTF_8);
                bytes.writeBytes(encoded);
                index += Character.charCount(codePoint);
            }
        }
        try {
            return StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes.toByteArray()))
                .toString();
        } catch (CharacterCodingException exception) {
            throw new IllegalArgumentException("External signature query encoding is invalid.", exception);
        }
    }

    private String encodeComponent(String value) {
        StringBuilder encoded = new StringBuilder(value.length());
        for (byte current : value.getBytes(StandardCharsets.UTF_8)) {
            int unsigned = current & 0xff;
            if ((unsigned >= 'a' && unsigned <= 'z') ||
                (unsigned >= 'A' && unsigned <= 'Z') ||
                (unsigned >= '0' && unsigned <= '9') ||
                unsigned == '-' || unsigned == '.' || unsigned == '_' || unsigned == '~') {
                encoded.append((char) unsigned);
            } else {
                encoded.append('%')
                    .append(HEX[unsigned >>> 4])
                    .append(HEX[unsigned & 0x0f]);
            }
        }
        return encoded.toString();
    }

    private int hex(char value) {
        if (value >= '0' && value <= '9') return value - '0';
        if (value >= 'a' && value <= 'f') return value - 'a' + 10;
        if (value >= 'A' && value <= 'F') return value - 'A' + 10;
        return -1;
    }

    private record QueryParameter(String key, String value) {
    }

    private byte[] sha256(byte[] value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable.", exception);
        }
    }
}
