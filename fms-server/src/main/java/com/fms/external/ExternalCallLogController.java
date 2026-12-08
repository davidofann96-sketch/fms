package com.fms.external;

import com.fms.common.api.ApiResponse;
import com.fms.common.context.RequestContextHolder;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.List;
import com.fms.common.exception.BusinessException;
import com.fms.voucher.VoucherFileResponse;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/external/call-logs")
public class ExternalCallLogController {
    private final ExternalCallLogService service;
    public ExternalCallLogController(ExternalCallLogService service) { this.service = service; }
    @GetMapping
    public ApiResponse<?> list(@RequestParam(required = false) String source,
                                                     @RequestParam(required = false) String callType,
                                                     @RequestParam(required = false) Boolean success,
                                                     @RequestParam(required = false) String startTime,
                                                     @RequestParam(required = false) String endTime,
                                                     @RequestParam(required = false) Integer page,
                                                     @RequestParam(required = false) Integer pageSize) {
        LocalDateTime start = parseTime(startTime);
        LocalDateTime end = parseTime(endTime);
        Object result = page == null && pageSize == null && start == null && end == null
            ? service.list(source, callType, success)
            : service.listPage(source, callType, success, start, end, page == null ? 1 : page, pageSize == null ? 20 : pageSize);
        return ApiResponse.success(result,
            RequestContextHolder.get() == null ? "" : RequestContextHolder.get().requestId());
    }
    @PostMapping("/export")
    public ApiResponse<VoucherFileResponse> export(@RequestParam(required = false) String source,
                                                   @RequestParam(required = false) String callType,
                                                   @RequestParam(required = false) Boolean success,
                                                   @RequestParam(required = false) String startTime,
                                                   @RequestParam(required = false) String endTime) {
        return ApiResponse.success(service.export(source, callType, success, parseTime(startTime), parseTime(endTime)), RequestContextHolder.get() == null ? "" : RequestContextHolder.get().requestId());
    }

    private LocalDateTime parseTime(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            return LocalDateTime.parse(value.trim().replace(' ', 'T'));
        } catch (DateTimeParseException exception) {
            throw new BusinessException(4862, "调用时间必须使用 ISO-8601 日期时间格式", HttpStatus.BAD_REQUEST);
        }
    }
}
