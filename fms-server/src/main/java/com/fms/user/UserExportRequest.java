package com.fms.user;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;

public record UserExportRequest(
        @NotNull UUID requestKey,
        @NotNull Format format,
        @Size(max = 100) String keyword,
        @Size(max = 256) String roleCode,
        Boolean enabled,
        @Size(max = UserExportDocument.MAX_ROWS) List<@NotNull @Pattern(regexp = "[1-9][0-9]{0,18}") String> selectedIds
) {
    public enum Format {
        XLSX("xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"),
        CSV("csv", "text/csv;charset=UTF-8");

        private final String extension;
        private final String contentType;

        Format(String extension, String contentType) {
            this.extension = extension;
            this.contentType = contentType;
        }

        String fileName() {
            return "用户列表." + extension;
        }

        String contentType() {
            return contentType;
        }
    }
}
