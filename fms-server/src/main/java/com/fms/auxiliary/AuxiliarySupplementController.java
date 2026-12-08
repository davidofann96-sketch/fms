package com.fms.auxiliary;

import com.fms.common.api.ApiResponse;
import com.fms.common.context.RequestContextHolder;
import com.fms.initialbalance.InitialBalanceService;
import com.fms.security.PermissionService;
import com.fms.voucher.VoucherService;
import java.util.List;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1/aux-rules/{ruleId}/supplements")
public class AuxiliarySupplementController {
    private static final Logger LOG = LoggerFactory.getLogger(AuxiliarySupplementController.class);
    private static final Set<String> VOUCHER_STATE_FIELDS = Set.of("ownerType", "tenantCode", "voucherId");
    private static final Set<String> BALANCE_STATE_FIELDS = Set.of("ownerType", "tenantCode", "year", "periodId",
        "subjectCode", "stableSubjectId");

    private final AuxiliaryService auxiliary;
    private final VoucherService vouchers;
    private final InitialBalanceService balances;
    private final PermissionService permissions;

    public AuxiliarySupplementController(AuxiliaryService auxiliary, VoucherService vouchers,
        InitialBalanceService balances, PermissionService permissions) {
        this.auxiliary = auxiliary;
        this.vouchers = vouchers;
        this.balances = balances;
        this.permissions = permissions;
    }

    public record StateResponse(String expectedState) { }

    public record CandidatesResponse(boolean scopeKnown, List<AuxiliarySupplementCandidates.Candidate> rows) { }

    public record SupplementResponse(String ownerType, List<?> results, AuxiliaryRuleImpactResponse impact,
        String impactStatus) { }

    @GetMapping("/candidates")
    public ApiResponse<CandidatesResponse> candidates(@PathVariable("ruleId") long ruleId,
        @RequestParam MultiValueMap<String, String> fields) {
        requireExactFields(fields, Set.of("ownerType", "tenantCode", "year"));
        var owner = ownerType(readField(fields, "ownerType"));
        var tenantCode = readField(fields, "tenantCode");
        int year = year(readField(fields, "year"));
        permissions.requireCurrentHomeAction(owner == AuxiliarySupplementCommand.OwnerType.VOUCHER
            ? "voucher:view" : "balance:view", tenantCode);
        var scope = auxiliary.auxiliarySupplementScope(tenantCode, ruleId, year, owner);
        List<AuxiliarySupplementCandidates.Candidate> rows = scope.subjects().isEmpty() ? List.of() : switch (owner) {
            case VOUCHER -> AuxiliarySupplementCandidates.vouchers(year, scope,
                vouchers.auxiliarySupplementReadVouchers(tenantCode, year, scope.versionCode()));
            case INITIAL_BALANCE -> AuxiliarySupplementCandidates.balances(year, scope,
                balances.auxiliarySupplementReadBalances(tenantCode, year, scope.versionCode()));
        };
        return ApiResponse.success(new CandidatesResponse(scope.known(), rows), requestId());
    }

    @GetMapping("/state")
    public ApiResponse<StateResponse> state(@PathVariable("ruleId") long ruleId,
        @RequestParam MultiValueMap<String, String> fields) {
        var owner = ownerType(readField(fields, "ownerType"));
        String tenantCode = readField(fields, "tenantCode");
        requireExactFields(fields, owner == AuxiliarySupplementCommand.OwnerType.VOUCHER ? VOUCHER_STATE_FIELDS
            : BALANCE_STATE_FIELDS);
        requireRequestScope(ruleId, tenantCode, owner);
        String state = switch (owner) {
            case VOUCHER -> vouchers.draftAuxiliarySupplementState(positiveId(readField(fields, "voucherId")));
            case INITIAL_BALANCE -> balances.openingAuxiliarySupplementState(tenantCode, year(readField(fields, "year")),
                readField(fields, "periodId"), readField(fields, "subjectCode"), readField(fields, "stableSubjectId"));
        };
        return ApiResponse.success(new StateResponse(state), requestId());
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public ApiResponse<SupplementResponse> supplement(@PathVariable("ruleId") long ruleId, @RequestBody String body) {
        var request = AuxiliarySupplementCommand.parse(body);
        requireRequestScope(ruleId, request.tenantCode(), request.ownerType());
        List<?> results = switch (request.ownerType()) {
            case VOUCHER -> vouchers.supplementDraftAuxiliaries(ruleId, request.voucherRequest());
            case INITIAL_BALANCE -> balances.supplementOpeningAuxiliaries(ruleId, request.balanceRequest());
        };
        var impact = refreshCommittedImpact(ruleId, request.tenantCode());
        return ApiResponse.success(new SupplementResponse(request.ownerType().name(), results, impact,
            impact == null ? "UNKNOWN" : "REFRESHED"), requestId());
    }

    @GetMapping("/editor")
    public ApiResponse<AuxiliarySupplementEditorState> editor(@PathVariable("ruleId") long ruleId,
        @RequestParam MultiValueMap<String, String> fields) {
        var owner = ownerType(readField(fields, "ownerType"));
        var tenantCode = readField(fields, "tenantCode");
        requireExactFields(fields, owner == AuxiliarySupplementCommand.OwnerType.VOUCHER
            ? Set.of("ownerType", "tenantCode", "voucherId", "entryId") : BALANCE_STATE_FIELDS);
        requireRequestScope(ruleId, tenantCode, owner);
        var state = switch (owner) {
            case VOUCHER -> vouchers.draftAuxiliarySupplementEditor(ruleId,
                positiveId(readField(fields, "voucherId")), positiveId(readField(fields, "entryId")));
            case INITIAL_BALANCE -> {
                permissions.requireCurrentHomeAction("balance:view", tenantCode);
                yield balances.openingAuxiliarySupplementEditor(ruleId, tenantCode, year(readField(fields, "year")),
                    readField(fields, "periodId"), readField(fields, "subjectCode"), readField(fields, "stableSubjectId"));
            }
        };
        return ApiResponse.success(state, requestId());
    }

    @PostMapping(value = "/file/export", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ApiResponse<AuxiliarySupplementFile.Download> export(@PathVariable("ruleId") long ruleId,
        @RequestBody AuxiliarySupplementFile.ExportRequest request) {
        var owner = ownerType(request.ownerType());
        requireRequestScope(ruleId, request.tenantCode(), owner);
        return ApiResponse.success(AuxiliarySupplementFile.export(request.tenantCode(), ruleId, owner, request), requestId());
    }

    @PostMapping(value = "/file/preview", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<AuxiliarySupplementFile.Preview> previewFile(@PathVariable("ruleId") long ruleId,
        @RequestParam String tenantCode, @RequestParam String ownerType, @RequestParam MultipartFile file) {
        var owner = ownerType(ownerType);
        requireRequestScope(ruleId, tenantCode, owner);
        if (file.isEmpty() || file.getSize() > AuxiliarySupplementFile.MAX_BYTES) {
            throw new IllegalArgumentException("补录文件为空或超过单次读取大小");
        }
        try {
            return ApiResponse.success(AuxiliarySupplementFile.preview(tenantCode, ruleId, owner,
                file.getOriginalFilename(), file.getBytes()), requestId());
        } catch (java.io.IOException unavailable) {
            throw new IllegalArgumentException("补录文件暂无法读取，请重新选择文件");
        }
    }

    private void requireRequestScope(long ruleId, String tenantCode, AuxiliarySupplementCommand.OwnerType owner) {
        String permission = switch (owner) {
            case VOUCHER -> "voucher:edit";
            case INITIAL_BALANCE -> "balance:manage";
        };
        permissions.requireCurrentHomeAction(permission, tenantCode);
        auxiliary.requireRuleForAuxiliarySupplement(tenantCode, ruleId, owner);
    }

    private AuxiliaryRuleImpactResponse refreshCommittedImpact(long ruleId, String tenantCode) {
        try {
            return auxiliary.validateRuleImpact(tenantCode, ruleId);
        } catch (RuntimeException unavailable) {
            // 所属模块已经提交。读回失败保留实际写入结果，避免把刷新失败报成补录失败。
            LOG.warn("辅助维度补录提交后影响结果暂无法读取，规则ID={}，异常类型={}", ruleId,
                unavailable.getClass().getSimpleName());
            return null;
        }
    }

    private static String readField(MultiValueMap<String, String> fields, String name) {
        var values = fields.get(name);
        if (values == null || values.size() != 1 || values.getFirst() == null || values.getFirst().isBlank()) {
            throw new IllegalArgumentException("补录前序参数无效");
        }
        return values.getFirst();
    }

    private static void requireExactFields(MultiValueMap<String, String> fields, Set<String> expected) {
        if (!fields.keySet().equals(expected)) throw new IllegalArgumentException("补录前序字段与所选业务不一致");
    }

    private static AuxiliarySupplementCommand.OwnerType ownerType(String code) {
        try {
            return AuxiliarySupplementCommand.OwnerType.valueOf(code);
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException("辅助维度补录业务类型无效");
        }
    }

    private static long positiveId(String value) {
        if (!value.matches("[1-9][0-9]{0,18}")) throw new IllegalArgumentException("凭证标识无效");
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException invalid) {
            throw new IllegalArgumentException("凭证标识无效");
        }
    }

    private static int year(String value) {
        if (!value.matches("[1-9][0-9]{0,3}")) throw new IllegalArgumentException("期初补录年度无效");
        return Integer.parseInt(value);
    }

    private static String requestId() {
        var context = RequestContextHolder.get();
        return context == null ? "" : context.requestId();
    }
}
