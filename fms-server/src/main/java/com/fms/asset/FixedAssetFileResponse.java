package com.fms.asset;

import com.fasterxml.jackson.annotation.JsonInclude;

public record FixedAssetFileResponse(String fileName, String contentType, String content,
    @JsonInclude(JsonInclude.Include.NON_NULL) Integer rowCount) {
    public FixedAssetFileResponse(String fileName, String contentType, String content) {
        this(fileName, contentType, content, null);
    }
}
