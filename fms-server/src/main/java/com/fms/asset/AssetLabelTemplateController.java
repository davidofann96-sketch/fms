package com.fms.asset;

import com.fasterxml.jackson.databind.JsonNode;
import com.fms.asset.AssetLabelOperationReceipts.Action;
import com.fms.common.api.ApiResponse;
import com.fms.common.context.RequestContextHolder;
import com.fms.common.exception.BusinessException;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/fixed-assets/labels")
public class AssetLabelTemplateController {
    private final AssetLabelTemplateService templates;
    private final AssetLabelOutputService output;

    public AssetLabelTemplateController(AssetLabelTemplateService templates, AssetLabelOutputService output) {
        this.templates = templates;
        this.output = output;
    }

    @PostMapping("/preview")
    public ResponseEntity<ApiResponse<AssetLabelOutputService.Preview>> preview(@RequestBody JsonNode request) {
        return reply(output.preview(request));
    }

    @PostMapping
    public ResponseEntity<ApiResponse<AssetLabelOutputService.Output>> output(@RequestBody JsonNode request) {
        return reply(output.submit(request));
    }

    @PostMapping("/calibration-sample")
    public ResponseEntity<ApiResponse<FixedAssetFileResponse>> sample(
        @Valid @RequestBody FixedAssetCalibrationSampleRequest request) {
        return reply(output.sample(request));
    }

    @GetMapping("/templates")
    public ResponseEntity<ApiResponse<List<AssetLabelTemplateService.Template>>> list(@RequestParam String tenantCode,
        @RequestParam(defaultValue = "false") boolean includeDrafts) {
        return reply(templates.list(tenantCode, includeDrafts));
    }

    @GetMapping("/templates/{templateId}/versions/{version}")
    public ResponseEntity<ApiResponse<AssetLabelTemplateService.Version>> version(@RequestParam String tenantCode,
        @PathVariable String templateId, @PathVariable String version) {
        return reply(templates.historicalVersion(tenantCode, templateId, version));
    }

    @PostMapping("/templates")
    public ResponseEntity<ApiResponse<AssetLabelTemplateService.Outcome>> create(@RequestBody JsonNode request) {
        return reply(templates.submit(Action.CREATE, null, request));
    }

    @PutMapping("/templates/{templateId}/draft")
    public ResponseEntity<ApiResponse<AssetLabelTemplateService.Outcome>> draft(@PathVariable String templateId,
        @RequestBody JsonNode request) {
        return reply(templates.submit(Action.DRAFT, templateId, request));
    }

    @PostMapping("/templates/{templateId}/{action:publish|activate|disable}")
    public ResponseEntity<ApiResponse<AssetLabelTemplateService.Outcome>> change(@PathVariable String templateId,
        @PathVariable String action, @RequestBody JsonNode request) {
        Action command = switch (action) {
            case "publish" -> Action.PUBLISH;
            case "activate" -> Action.ACTIVATE;
            case "disable" -> Action.DISABLE;
            default -> throw invalidAction();
        };
        return reply(templates.submit(command, templateId, request));
    }

    @DeleteMapping("/templates/{templateId}/draft")
    public ResponseEntity<ApiResponse<AssetLabelTemplateService.Outcome>> deleteDraft(@PathVariable String templateId,
        @RequestBody JsonNode request) {
        return reply(templates.submit(Action.DELETE_DRAFT, templateId, request));
    }

    @PutMapping("/templates/{templateId}/versions/{version}/calibrations")
    public ResponseEntity<ApiResponse<AssetLabelTemplateService.Outcome>> calibrate(@PathVariable String templateId,
        @PathVariable String version, @RequestBody JsonNode request) {
        return reply(templates.calibrate(templateId, version, request));
    }

    @GetMapping("/templates/{templateId}/versions/{version}/calibrations")
    public ResponseEntity<ApiResponse<AssetLabelTemplateService.Calibration>> calibration(@RequestParam String tenantCode,
        @PathVariable String templateId, @PathVariable String version, @RequestParam String device,
        @RequestParam String driver, @RequestParam String paper, @RequestParam String configurationId) {
        return reply(templates.currentCalibration(tenantCode, templateId, version, device, driver, paper, configurationId));
    }

    @GetMapping("/operations/{operationId}")
    public ResponseEntity<ApiResponse<AssetLabelTemplateService.Outcome>> result(@RequestParam String tenantCode,
        @PathVariable String operationId, @RequestParam String action) {
        Action command;
        try {
            command = Action.valueOf(action);
        } catch (IllegalArgumentException invalid) {
            throw invalidAction();
        }
        return reply(command == Action.OUTPUT ? output.result(tenantCode, operationId)
            : templates.result(tenantCode, command, operationId));
    }

    private static BusinessException invalidAction() {
        return new BusinessException(4002, "资产标签操作无效", HttpStatus.BAD_REQUEST);
    }

    private static <T> ResponseEntity<ApiResponse<T>> reply(T data) {
        var context = RequestContextHolder.get();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(ApiResponse.success(data, context == null ? null : context.requestId()));
    }
}
