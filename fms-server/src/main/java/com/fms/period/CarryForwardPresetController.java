package com.fms.period;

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
@RequestMapping("/api/v1/carry-forward-rules/system-presets/platform/{templateCode}")
public class CarryForwardPresetController {
    private final CarryForwardPresetService service;

    public CarryForwardPresetController(CarryForwardPresetService service) {
        this.service = service;
    }

    @GetMapping
    public ApiResponse<CarryForwardPresetService.Detail> get(@PathVariable("templateCode") String code,
                                                             HttpServletRequest request) {
        var parameters = request.getParameterMap();
        var versions = parameters.get("sourceVersionNo");
        if (!parameters.isEmpty() && (parameters.size() != 1 || versions == null || versions.length != 1)) {
            throw new IllegalArgumentException("平台结转模板仅接收一个来源版本查询参数");
        }
        return ApiResponse.success(service.get(code, versions == null ? null : versions[0]), requestId());
    }

    @PostMapping(path = "/publish", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ApiResponse<CarryForwardPresetService.Publication> publish(@PathVariable("templateCode") String code,
                                                                    @RequestBody byte[] body, HttpServletRequest request) {
        rejectQuery(request);
        return ApiResponse.success(service.publish(code, body), requestId());
    }

    @PutMapping(path = "/availability", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ApiResponse<CarryForwardPresetService.Availability> availability(@PathVariable("templateCode") String code,
                                                                          @RequestBody byte[] body, HttpServletRequest request) {
        rejectQuery(request);
        return ApiResponse.success(service.setAvailability(code, body), requestId());
    }

    private static void rejectQuery(HttpServletRequest request) {
        if (!request.getParameterMap().isEmpty()) throw new IllegalArgumentException("平台结转模板写入不接收查询参数");
    }

    private static String requestId() {
        var context = RequestContextHolder.get();
        return context == null ? "" : context.requestId();
    }
}
