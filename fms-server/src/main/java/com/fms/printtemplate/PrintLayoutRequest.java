package com.fms.printtemplate;

import com.fasterxml.jackson.databind.JsonNode;
import com.fms.common.exception.BusinessException;
import java.util.Set;
import org.springframework.http.HttpStatus;

record PrintLayoutRequest(String name, String expectedVersion, String layoutJson) {
    static PrintLayoutRequest from(JsonNode body) {
        if (body == null || !body.isObject() || body.has("components"))
            throw new BusinessException(90160004, "完整布局须使用模板ID和布局原文", HttpStatus.BAD_REQUEST);
        var allowed = Set.of("templateName", "expectedVersion", "layoutJson");
        body.fieldNames().forEachRemaining(field -> {
            if (!allowed.contains(field)) throw PrintTemplateCreateRequest.invalid();
        });
        if (!body.path("layoutJson").isTextual() || !body.path("templateName").isTextual())
            throw PrintTemplateCreateRequest.invalid();
        if (!body.hasNonNull("expectedVersion"))
            throw new BusinessException(90160005, "保存布局需要模板修订", HttpStatus.CONFLICT);
        if (!body.get("expectedVersion").isTextual()) throw PrintTemplateCreateRequest.invalid();
        String expected = body.get("expectedVersion").textValue();
        PrintTemplateCreateRequest.id(expected);
        String name = body.get("templateName").textValue();
        if (name.isBlank() || name.indexOf('\r') >= 0 || name.indexOf('\n') >= 0)
            throw PrintTemplateCreateRequest.invalid();
        return new PrintLayoutRequest(name, expected, body.get("layoutJson").textValue());
    }
}
