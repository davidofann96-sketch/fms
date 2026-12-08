package com.fms.businessvoucher;

import com.fms.common.api.ApiResponse;
import com.fms.common.context.RequestContextHolder;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/voucher-templates/business-generation/platform/{templateCode}")
public class FormalVoucherPresetController {
    private final FormalVoucherPresetService service;

    public FormalVoucherPresetController(FormalVoucherPresetService service) {
        this.service = service;
    }

    @GetMapping
    public ApiResponse<FormalVoucherPresetService.Detail> get(@PathVariable("templateCode") String code,
                                                               HttpServletRequest request) {
        rejectQuery(request);
        return ApiResponse.success(service.get(code), requestId());
    }

    @PostMapping(path = "/publish", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ApiResponse<FormalVoucherPresetService.Publication> publish(@PathVariable("templateCode") String code,
                                                                      @RequestBody byte[] body, HttpServletRequest request) {
        rejectQuery(request);
        return ApiResponse.success(service.publish(code, body), requestId());
    }

    @PutMapping(path = "/availability", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ApiResponse<FormalVoucherPresetService.Availability> availability(@PathVariable("templateCode") String code,
                                                                            @RequestBody byte[] body, HttpServletRequest request) {
        rejectQuery(request);
        return ApiResponse.success(service.setAvailability(code, body), requestId());
    }

    private static void rejectQuery(HttpServletRequest request) {
        if (!request.getParameterMap().isEmpty()) throw new IllegalArgumentException("平台凭证模板不接收查询参数");
    }

    private static String requestId() {
        var context = RequestContextHolder.get();
        return context == null ? "" : context.requestId();
    }
}
