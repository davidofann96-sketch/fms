package com.fms.external;

import com.fms.common.api.ApiResponse;
import com.fms.common.context.RequestContextHolder;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/external/exceptions")
public class ExternalExceptionController {
    private final ExternalExceptionService service;

    ExternalExceptionController(ExternalExceptionService service) {
        this.service = service;
    }

    @GetMapping
    public ApiResponse<List<ExternalExceptionService.ExternalExceptionView>> list(
        @RequestParam(defaultValue = "100") int limit
    ) {
        return ApiResponse.success(service.list(limit), requestId());
    }

    @PostMapping("/{eventId}/reprocess")
    public ApiResponse<ExternalDocumentResponse> reprocess(@PathVariable long eventId) {
        return ApiResponse.success(service.reprocess(eventId), requestId());
    }

    @PostMapping("/documents/{documentId}/takeover")
    public ApiResponse<Void> takeOver(@PathVariable long documentId) {
        service.takeOver(documentId);
        return ApiResponse.success(null, requestId());
    }

    @PostMapping("/documents/{documentId}/restore")
    public ApiResponse<Void> restore(
        @PathVariable long documentId,
        @RequestBody RestoreRequest request
    ) {
        if (request == null || !request.confirmed() || request.eventId() <= 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "恢复外部管理需要明确确认关联事件");
        }
        service.restoreExternalManagement(documentId, request.eventId());
        return ApiResponse.success(null, requestId());
    }

    private String requestId() {
        return RequestContextHolder.get() == null ? "" : RequestContextHolder.get().requestId();
    }

    public record RestoreRequest(long eventId, boolean confirmed) {}
}
