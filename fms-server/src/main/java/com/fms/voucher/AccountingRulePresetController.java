package com.fms.voucher;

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

/** 平台会计规则发布及版本查询。08首发只接受服务器选样并同事务核实的版本。 */
@RestController
@RequestMapping("/api/v1/voucher-presets/accounting-rules/platform/{templateCode}")
public class AccountingRulePresetController {
    private final AccountingRulePresetPublication publication;
    private final AccountingRulePeriodPresetService periodRules;
    private final PlatformPeriodRuleTrialTargets trialTargets;
    private final AccountingRuleAssetPostingPresetService assetRules;

    AccountingRulePresetController(AccountingRulePresetPublication publication, AccountingRulePeriodPresetService periodRules,
                                  PlatformPeriodRuleTrialTargets trialTargets, AccountingRuleAssetPostingPresetService assetRules) {
        this.publication = publication;
        this.periodRules = periodRules;
        this.trialTargets = trialTargets;
        this.assetRules = assetRules;
    }

    @GetMapping
    public ApiResponse<AccountingRulePresetPublication.Detail> get(@PathVariable("templateCode") String templateCode,
                                                                    HttpServletRequest request) {
        var parameters = request.getParameterMap();
        var versions = parameters.get("sourceVersionNo");
        if (!parameters.isEmpty() && (parameters.size() != 1 || versions == null || versions.length != 1)) {
            throw new IllegalArgumentException("平台会计规则仅接收一个来源版本查询参数");
        }
        return ApiResponse.success(publication.get(templateCode, versions == null ? null : versions[0]), requestId());
    }

    @PostMapping(path = "/publish", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ApiResponse<AccountingRulePresetPublication.Publication> publish(
            @PathVariable("templateCode") String templateCode, @RequestBody byte[] body, HttpServletRequest request) {
        rejectQuery(request);
        var input = AccountingRulePresetPublication.readPublishRequest(body);
        if (assetRules.handles(input.definition())) {
            return ApiResponse.success(assetRules.publish(templateCode, input.requestKey(), input.expectedRevision(),
                input.versionCode(), input.definition()), requestId());
        }
        if (publication.handlesFundTrial(input.definition())) {
            return ApiResponse.success(publication.publishFundTrial(templateCode, input), requestId());
        }
        return ApiResponse.success(periodRules.publish(templateCode, input.requestKey(), input.expectedRevision(),
            input.versionCode(), input.definition(), trialTargets), requestId());
    }

    @PutMapping(path = "/availability", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ApiResponse<AccountingRulePresetPublication.Availability> availability(
            @PathVariable("templateCode") String templateCode, @RequestBody byte[] body, HttpServletRequest request) {
        rejectQuery(request);
        return ApiResponse.success(publication.setAvailability(templateCode, body), requestId());
    }

    private static void rejectQuery(HttpServletRequest request) {
        if (!request.getParameterMap().isEmpty()) throw new IllegalArgumentException("平台会计规则写入不接收查询参数");
    }

    private static String requestId() {
        var context = RequestContextHolder.get();
        return context == null ? "" : context.requestId();
    }
}
