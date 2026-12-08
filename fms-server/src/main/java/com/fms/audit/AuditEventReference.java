package com.fms.audit;

import com.fms.tenant.TenantCodeValidator;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

/** 审计原域、可信owner、原表种类和原编号的定位值，不授予读取权限。 */
final class AuditEventReference {
    enum Source { TENANT, PUBLIC_IDENTITY, PLATFORM_BUSINESS }
    record Location(Source source, String owner, long eventId) { }

    private AuditEventReference() { }

    static String tenant(String tenantCode, long eventId) {
        TenantCodeValidator.requireValid(tenantCode);
        return encode("TENANT", tenantCode, "audit_event", eventId);
    }

    static String platformBusiness(long eventId) {
        return encode("PLATFORM","platform","platform_business_audit_event",eventId);
    }

    static String publicIdentity(long eventId) {
        return encode("PLATFORM", "platform", "platform_identity_audit", eventId);
    }

    private static String encode(String domain, String owner, String source, long eventId) {
        if (eventId <= 0) throw new IllegalArgumentException("审计事件编号无效");
        try {
            var bytes = new ByteArrayOutputStream();
            var out = new DataOutputStream(bytes);
            for (String part : new String[] { "1", domain, owner, source, Long.toString(eventId) }) {
                byte[] encoded = part.getBytes(StandardCharsets.UTF_8);
                out.writeInt(encoded.length);
                out.write(encoded);
            }
            return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes.toByteArray());
        } catch (IOException impossible) {
            throw new IllegalStateException("审计事件定位编码失败");
        }
    }

    static Location parse(String reference) {
        if (reference == null || reference.isEmpty() || reference.length() > 1024) throw invalid();
        try {
            byte[] bytes = Base64.getUrlDecoder().decode(reference);
            if (!Base64.getUrlEncoder().withoutPadding().encodeToString(bytes).equals(reference)) throw invalid();
            var in = new DataInputStream(new ByteArrayInputStream(bytes));
            String version = part(in);
            String domain = part(in);
            String owner = part(in);
            String source = part(in);
            String id = part(in);
            if (in.available() != 0 || !"1".equals(version)) throw invalid();
            long eventId = Long.parseLong(id);
            if (eventId <= 0 || !Long.toString(eventId).equals(id)) throw invalid();
            if ("TENANT".equals(domain) && "audit_event".equals(source)) {
                TenantCodeValidator.requireValid(owner);
                if (!tenant(owner, eventId).equals(reference)) throw invalid();
                return new Location(Source.TENANT, owner, eventId);
            }
            if ("PLATFORM".equals(domain) && "platform".equals(owner)
                && "platform_business_audit_event".equals(source) && platformBusiness(eventId).equals(reference)) {
                return new Location(Source.PLATFORM_BUSINESS,owner,eventId);
            }
            if ("PLATFORM".equals(domain) && "platform".equals(owner)
                && "platform_identity_audit".equals(source) && publicIdentity(eventId).equals(reference)) {
                return new Location(Source.PUBLIC_IDENTITY, owner, eventId);
            }
        } catch (IOException | IllegalArgumentException invalid) {
            throw invalid();
        }
        throw invalid();
    }

    private static String part(DataInputStream in) throws IOException {
        int size = in.readInt();
        if (size <= 0 || size > 256 || size > in.available()) throw invalid();
        byte[] data = in.readNBytes(size);
        try { return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(data)).toString(); }
        catch (CharacterCodingException invalid) { throw invalid(); }
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("审计事件定位值无效");
    }
}
