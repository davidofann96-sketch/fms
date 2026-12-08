package com.fms.printtemplate;

import com.fms.common.exception.BusinessException;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.Set;
import org.springframework.http.HttpStatus;

record PrintTemplateCreateRequest(String createMode, String templateName, String voucherType,
    Long sourceTemplateId, Long sourceVersionId) {
    static PrintTemplateCreateRequest from(JsonNode body) {
        var allowed = Set.of("createMode", "templateName", "voucherType", "sourceTemplateId", "sourceVersionId");
        if (body == null || !body.isObject()) throw invalid();
        body.fieldNames().forEachRemaining(field -> { if (!allowed.contains(field)) throw invalid(); });
        String mode = text(body, "createMode");
        String name = text(body, "templateName");
        String type = StandardPrintTemplates.voucherType(text(body, "voucherType"));
        if (!Set.of("BLANK", "CLONE_TENANT", "COPY_SYSTEM").contains(mode)
            || name.indexOf('\r') >= 0 || name.indexOf('\n') >= 0
            || !Set.of("记账凭证", "收款凭证", "付款凭证", "转账凭证").contains(type)) throw invalid();
        if ("BLANK".equals(mode)) {
            if (body.has("sourceTemplateId") || body.has("sourceVersionId")) throw invalid();
            return new PrintTemplateCreateRequest(mode, name, type, null, null);
        }
        return new PrintTemplateCreateRequest(mode, name, type,
            id(text(body, "sourceTemplateId")), id(text(body, "sourceVersionId")));
    }

    static long id(String raw) {
        if (raw == null || raw.length() > 19 || !raw.matches("[1-9][0-9]*")) throw invalid();
        try { return Long.parseLong(raw); }
        catch (NumberFormatException ex) { throw invalid(); }
    }

    private static String text(JsonNode body, String name) {
        if (!body.path(name).isTextual() || body.get(name).textValue().isBlank()) throw invalid();
        return body.get(name).textValue();
    }

    static BusinessException invalid() {
        return new BusinessException(90160014, "打印模板参数无效", HttpStatus.BAD_REQUEST);
    }
}
