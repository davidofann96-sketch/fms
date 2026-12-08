package com.fms.period;

import com.fms.common.api.ApiResponse;
import com.fms.common.context.RequestContextHolder;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/carry-forward-rules/system-presets")
public class CarryForwardEnterprisePresetController {
    private final CarryForwardEnterprisePresetService service;

    public CarryForwardEnterprisePresetController(CarryForwardEnterprisePresetService service) {
        this.service = service;
    }

    @GetMapping
    public ApiResponse<List<CarryForwardPresetService.Preset>> presets() {
        var context = RequestContextHolder.get();
        return ApiResponse.success(service.selectablePresets(), context == null ? null : context.requestId());
    }

    @PostMapping(path = "/adopt", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ApiResponse<CarryForwardEnterprisePresetService.Adoption> adopt(@RequestBody byte[] body,
                                                                          HttpServletRequest request) {
        if (!request.getParameterMap().isEmpty()) throw new IllegalArgumentException("结转模板采用不接收查询参数");
        var context = RequestContextHolder.get();
        return ApiResponse.success(service.adopt(body), context == null ? null : context.requestId());
    }
}
