package com.fms.voucher;

import com.fms.common.api.ApiResponse;
import com.fms.common.context.RequestContextHolder;
import com.fms.voucher.AccountingRulePresetPublication.RecordType;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 两条平台映射入口各绑定固定记录类型，不能通过路由或正文写入其他预置类型。 */
@RestController
@RequestMapping("/api/v1/voucher-presets/{kind:subject-mappings|auxiliary-mappings}/platform/{templateCode}")
public class AccountingMappingPresetController {
    private final AccountingRulePresetPublication publication;

    public AccountingMappingPresetController(AccountingRulePresetPublication publication) {
        this.publication = publication;
    }

    @GetMapping
    public ApiResponse<AccountingRulePresetPublication.Detail> get(@PathVariable("kind") String kind,
        @PathVariable("templateCode") String templateCode, HttpServletRequest request) {
        var parameters = request.getParameterMap();
        var versions = parameters.get("sourceVersionNo");
        if (!parameters.isEmpty() && (parameters.size() != 1 || versions == null || versions.length != 1)) {
            throw new IllegalArgumentException("平台映射仅接收一个来源版本查询参数");
        }
        return ApiResponse.success(publication.get(type(kind), templateCode, versions == null ? null : versions[0]),
            requestId());
    }

    @PostMapping(path = "/publish", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ApiResponse<AccountingRulePresetPublication.Publication> publish(@PathVariable("kind") String kind,
        @PathVariable("templateCode") String templateCode, @RequestBody byte[] body, HttpServletRequest request) {
        rejectQuery(request);
        return ApiResponse.success(publication.publishMapping(type(kind), templateCode, body), requestId());
    }

    @PutMapping(path = "/availability", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ApiResponse<AccountingRulePresetPublication.Availability> availability(@PathVariable("kind") String kind,
        @PathVariable("templateCode") String templateCode, @RequestBody byte[] body, HttpServletRequest request) {
        rejectQuery(request);
        return ApiResponse.success(publication.setAvailability(type(kind), templateCode, body), requestId());
    }

    private static RecordType type(String kind) {
        return switch (kind) {
            case "subject-mappings" -> RecordType.SUBJECT_MAPPING_PRESET;
            case "auxiliary-mappings" -> RecordType.AUX_MAPPING_PRESET;
            default -> throw new IllegalArgumentException("平台映射类型无效");
        };
    }

    private static void rejectQuery(HttpServletRequest request) {
        if (!request.getParameterMap().isEmpty()) throw new IllegalArgumentException("平台映射写入不接收查询参数");
    }

    private static String requestId() {
        var context = RequestContextHolder.get();
        return context == null ? "" : context.requestId();
    }
}
