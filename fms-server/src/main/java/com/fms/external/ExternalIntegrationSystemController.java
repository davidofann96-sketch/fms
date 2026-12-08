package com.fms.external;

import com.fasterxml.jackson.databind.JsonNode;
import com.fms.common.api.ApiResponse;
import com.fms.common.context.RequestContextHolder;
import com.fms.external.ExternalIntegrationSystemModels.Outcome;
import com.fms.external.ExternalIntegrationSystemModels.Page;
import com.fms.external.ExternalIntegrationSystemModels.SystemView;
import com.fms.external.ExternalSystemOperationReceipts.Action;
import java.util.Set;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/external/systems")
public class ExternalIntegrationSystemController {
    private final ExternalIntegrationSystemService service;

    public ExternalIntegrationSystemController(ExternalIntegrationSystemService service) { this.service = service; }

    @GetMapping
    public ApiResponse<Page> list(@RequestParam MultiValueMap<String, String> query) {
        var allowed = Set.of("page", "pageSize", "sourceCode", "name", "status", "sort", "order");
        if (!allowed.containsAll(query.keySet()) || query.values().stream().anyMatch(values -> values.size() != 1)) {
            throw ExternalIntegrationSystemModels.bad("来源查询含未知或重复条件");
        }
        return response(service.list(pageNumber(query.getFirst("page"), 1), pageNumber(query.getFirst("pageSize"), 20),
            query.getFirst("sourceCode"), query.getFirst("name"), query.getFirst("status"),
            query.containsKey("sort") ? query.getFirst("sort") : "id", query.containsKey("order") ? query.getFirst("order") : "asc"));
    }

    @GetMapping("/{id}")
    public ApiResponse<SystemView> detail(@PathVariable String id) { return response(service.detail(id)); }

    @PostMapping
    public ApiResponse<Outcome> create(@RequestBody JsonNode body) { return response(service.submit(Action.CREATE, null, body)); }

    @PutMapping("/{id}")
    public ApiResponse<Outcome> edit(@PathVariable String id, @RequestBody JsonNode body) {
        return response(service.submit(Action.EDIT, id, body));
    }

    @PostMapping("/{id}/enable")
    public ApiResponse<Outcome> enable(@PathVariable String id, @RequestBody JsonNode body) {
        return response(service.submit(Action.ENABLE, id, body));
    }

    @PostMapping("/{id}/disable")
    public ApiResponse<Outcome> disable(@PathVariable String id, @RequestBody JsonNode body) {
        return response(service.submit(Action.DISABLE, id, body));
    }

    private static int pageNumber(String text, int fallback) {
        if (text == null) return fallback;
        long value = ExternalIntegrationSystemModels.decimal(text, true);
        if (value > Integer.MAX_VALUE) throw ExternalIntegrationSystemModels.bad("分页参数超出范围");
        return (int) value;
    }

    private static <T> ApiResponse<T> response(T value) {
        var context = RequestContextHolder.get();
        return ApiResponse.success(value, context == null ? "" : context.requestId());
    }
}
