package com.fms.printtemplate;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import java.util.List;

public record PrintTemplateUpdateRequest(
    @NotBlank String templateName,
    @NotEmpty List<@NotBlank String> components,
    String expectedVersion
) {
    public PrintTemplateUpdateRequest(String templateName, List<String> components) {
        this(templateName, components, null);
    }

    static PrintTemplateUpdateRequest from(com.fasterxml.jackson.databind.JsonNode body) {
        if (body == null || !body.isObject() || !body.path("templateName").isTextual()
            || !body.path("components").isArray()) throw PrintTemplateCreateRequest.invalid();
        var allowed = java.util.Set.of("templateName", "components", "expectedVersion");
        body.fieldNames().forEachRemaining(name -> { if (!allowed.contains(name)) throw PrintTemplateCreateRequest.invalid(); });
        java.util.ArrayList<String> components = new java.util.ArrayList<>();
        for (var item : body.get("components")) {
            if (!item.isTextual() || item.textValue().isBlank()) throw PrintTemplateCreateRequest.invalid();
            components.add(item.textValue());
        }
        String name = body.get("templateName").textValue();
        if (components.isEmpty() || name.isBlank() || name.indexOf('\r') >= 0 || name.indexOf('\n') >= 0)
            throw PrintTemplateCreateRequest.invalid();
        String expected = null;
        if (body.has("expectedVersion")) {
            if (!body.get("expectedVersion").isTextual()) throw PrintTemplateCreateRequest.invalid();
            expected = body.get("expectedVersion").textValue();
            PrintTemplateCreateRequest.id(expected);
        }
        return new PrintTemplateUpdateRequest(name, List.copyOf(components), expected);
    }
}
