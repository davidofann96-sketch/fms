package com.fms.fund;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fms.common.api.ApiResponse;
import com.fms.common.context.RequestContextHolder;
import com.fms.common.exception.BusinessException;
import com.fms.security.PermissionService;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class FundController {
    private final FundService service;
    private final FundVoucherPostingService postingService;
    private final BankReconciliationService reconciliationService;
    private final FundVoucherAutomationService automationService;
    private final PermissionService permissionService;

    public FundController(
        FundService service,
        FundVoucherPostingService postingService,
        BankReconciliationService reconciliationService,
        FundVoucherAutomationService automationService,
        PermissionService permissionService
    ) {
        this.service = service;
        this.postingService = postingService;
        this.reconciliationService = reconciliationService;
        this.automationService = automationService;
        this.permissionService = permissionService;
    }

    @GetMapping("/fund-accounts")
    public ApiResponse<List<FundAccountResponse>> listAccounts(@RequestParam String tenantCode, @RequestParam int year) {
        permissionService.require("bank_account:view");
        ensureCurrentTenant(tenantCode);
        return ApiResponse.success(service.listAccounts(tenantCode, year), requestId());
    }

    @PostMapping("/fund-accounts")
    public ApiResponse<FundAccountResponse> createAccount(@RequestParam int year, @Valid @RequestBody FundAccountRequest request) {
        permissionService.require("bank_account:manage");
        ensureCurrentTenant(request.tenantCode());
        return ApiResponse.success(service.createAccount(request, year), requestId());
    }

    @PutMapping("/fund-accounts/{accountCode}")
    public ApiResponse<FundAccountResponse> updateAccount(
        @PathVariable String accountCode,
        @RequestParam int year,
        @Valid @RequestBody FundAccountRequest request
    ) {
        permissionService.require("bank_account:manage");
        ensureCurrentTenant(request.tenantCode());
        return ApiResponse.success(service.updateAccount(accountCode, request, year), requestId());
    }

    @PutMapping("/fund-accounts/{accountCode}/status")
    public ApiResponse<FundAccountResponse> updateAccountStatus(
        @PathVariable String accountCode,
        @RequestParam String tenantCode,
        @RequestParam int year,
        @RequestParam boolean enabled
    ) {
        permissionService.require("bank_account:manage");
        ensureCurrentTenant(tenantCode);
        return ApiResponse.success(service.changeAccountStatus(tenantCode, accountCode, enabled, year), requestId());
    }

    @DeleteMapping("/fund-accounts/{accountCode}")
    public ApiResponse<Void> deleteAccount(@PathVariable String accountCode, @RequestParam String tenantCode) {
        permissionService.require("bank_account:manage");
        ensureCurrentTenant(tenantCode);
        service.deleteAccount(tenantCode, accountCode);
        return ApiResponse.success(null, requestId());
    }

    @GetMapping("/bank-accounts")
    public ApiResponse<BankAccountReadResponse.Page> listBankAccounts(
        @RequestParam(defaultValue = "1") int page,
        @RequestParam(defaultValue = "20") int pageSize,
        @RequestParam(required = false) String keyword,
        @RequestParam(required = false) Boolean enabled
    ) {
        permissionService.require("bank_account:view");
        return ApiResponse.success(service.listBankAccounts(permissionService.currentPrincipal().tenantCode(),
            page, pageSize, keyword, enabled), requestId());
    }

    @GetMapping("/bank-accounts/{accountId}")
    public ResponseEntity<ApiResponse<BankAccountReadResponse>> getBankAccount(@PathVariable String accountId) {
        permissionService.require("bank_account:view");
        var account = service.getBankAccount(permissionService.currentPrincipal().tenantCode(),
            FundMasterCommand.positive(accountId, "资金账户编号"));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.success(account, requestId()));
    }

    @PostMapping("/bank-accounts")
    public ApiResponse<ObjectNode> postBankAccount(@RequestBody JsonNode body) {
        return masterCommand("bank_account:manage", FundMasterCommand.Action.ACCOUNT_CREATE, null, body);
    }

    @PatchMapping("/bank-accounts/{accountId}")
    public ApiResponse<ObjectNode> editBankAccount(@PathVariable String accountId, @RequestBody JsonNode body) {
        return masterCommand("bank_account:manage", FundMasterCommand.Action.ACCOUNT_EDIT, accountId, body);
    }

    @PostMapping("/bank-accounts/{accountId}/status")
    public ApiResponse<ObjectNode> setBankAccountStatus(@PathVariable String accountId, @RequestBody JsonNode body) {
        return masterCommand("bank_account:manage", FundMasterCommand.Action.ACCOUNT_STATUS, accountId, body);
    }

    @PostMapping("/bank-accounts/status-batch")
    public ApiResponse<ObjectNode> setBankAccountStatusBatch(@RequestBody JsonNode body) {
        return masterCommand("bank_account:manage", FundMasterCommand.Action.ACCOUNT_BATCH_STATUS, null, body);
    }

    @PostMapping("/bank-accounts/{accountId}/delete")
    public ApiResponse<ObjectNode> deleteBankAccount(@PathVariable String accountId, @RequestBody JsonNode body) {
        return masterCommand("bank_account:manage", FundMasterCommand.Action.ACCOUNT_DELETE, accountId, body);
    }

    @GetMapping(value = "/settlement-methods", params = "!tenantCode")
    public ApiResponse<List<SettlementMethodReadResponse>> listCurrentSettlementMethods() {
        permissionService.require("settlement:view");
        return ApiResponse.success(service.listCurrentSettlementMethods(permissionService.currentPrincipal().tenantCode()),
            requestId());
    }

    @GetMapping(value = "/settlement-methods", params = "tenantCode")
    public ApiResponse<List<SettlementMethodResponse>> listSettlementMethods(@RequestParam String tenantCode) {
        permissionService.require("settlement:view");
        ensureCurrentTenant(tenantCode);
        return ApiResponse.success(service.listSettlementMethods(tenantCode).stream()
            .map(SettlementMethodResponse::from).toList(), requestId());
    }

    @PostMapping("/settlement-methods")
    public ApiResponse<?> postSettlementMethod(@RequestBody JsonNode body) {
        if (body == null || !body.isObject()) throw FundMasterCommand.invalid("结算方式请求必须是对象");
        if (body.has("requestKey") || !body.has("tenantCode")) {
            return masterCommand("settlement:manage", FundMasterCommand.Action.SETTLEMENT_CREATE, null, body);
        }
        return createSettlementMethod(new SettlementMethodRequest(legacySettlementField(body, "tenantCode"),
            legacySettlementField(body, "methodCode"), legacySettlementField(body, "methodName"),
            body.path("enabled").asBoolean()));
    }

    public ApiResponse<SettlementMethodResponse> createSettlementMethod(SettlementMethodRequest request) {
        permissionService.require("settlement:manage");
        ensureCurrentTenant(request.tenantCode());
        return ApiResponse.success(SettlementMethodResponse.from(service.createSettlementMethod(request)), requestId());
    }

    @PatchMapping("/settlement-methods/{methodId}")
    public ApiResponse<ObjectNode> editSettlementMethod(@PathVariable String methodId, @RequestBody JsonNode body) {
        return masterCommand("settlement:manage", FundMasterCommand.Action.SETTLEMENT_EDIT, methodId, body);
    }

    @PostMapping("/settlement-methods/{methodId}/status")
    public ApiResponse<ObjectNode> setSettlementMethodStatus(@PathVariable String methodId, @RequestBody JsonNode body) {
        return masterCommand("settlement:manage", FundMasterCommand.Action.SETTLEMENT_STATUS, methodId, body);
    }

    @PostMapping("/settlement-methods/{methodId}/delete")
    public ApiResponse<ObjectNode> deleteSettlementMethod(@PathVariable String methodId, @RequestBody JsonNode body) {
        return masterCommand("settlement:manage", FundMasterCommand.Action.SETTLEMENT_DELETE, methodId, body);
    }

    private ApiResponse<ObjectNode> masterCommand(String permission, FundMasterCommand.Action action,
        String resourceId, JsonNode body) {
        permissionService.require(permission);
        String tenantCode = permissionService.currentPrincipal().tenantCode();
        return ApiResponse.success(service.applyMasterCommand(tenantCode,
            FundMasterCommand.parse(action, resourceId, body)), requestId());
    }

    private static String legacySettlementField(JsonNode body, String field) {
        var value = body.path(field);
        if (!value.isTextual() || value.textValue().isBlank()) throw FundMasterCommand.invalid("结算方式请求字段缺失：" + field);
        return value.textValue();
    }

    @PutMapping("/settlement-methods/{methodCode}")
    public ApiResponse<SettlementMethodResponse> updateSettlementMethod(
        @PathVariable String methodCode,
        @Valid @RequestBody SettlementMethodRequest request
    ) {
        permissionService.require("settlement:manage");
        ensureCurrentTenant(request.tenantCode());
        return ApiResponse.success(SettlementMethodResponse.from(service.updateSettlementMethod(methodCode, request)), requestId());
    }

    @GetMapping("/fund-transactions")
    public ApiResponse<List<FundTransactionResponse>> listTransactions(
        @RequestParam String tenantCode,
        @RequestParam int year,
        @RequestParam(required = false) Integer month,
        @RequestParam(required = false) Integer startMonth,
        @RequestParam(required = false) Integer endMonth,
        @RequestParam(required = false) java.math.BigDecimal minAmount,
        @RequestParam(required = false) java.math.BigDecimal maxAmount,
        @RequestParam(required = false) String accountCode,
        @RequestParam(required = false) String direction,
        @RequestParam(required = false) String settlementMethodCode,
        @RequestParam(required = false) String keyword
    ) {
        permissionService.require("fund_flow:view");
        ensureCurrentTenant(tenantCode);
        Integer start = startMonth == null ? month : startMonth;
        Integer end = endMonth == null ? month : endMonth;
        return ApiResponse.success(service.listTransactions(tenantCode, year, start, end, minAmount, maxAmount,
            accountCode, direction, settlementMethodCode, keyword), requestId());
    }

    @PostMapping("/fund-transactions")
    public ApiResponse<FundTransactionResponse> createTransaction(@Valid @RequestBody FundTransactionRequest request) {
        permissionService.require("fund_flow:manage");
        ensureCurrentTenant(request.tenantCode());
        return ApiResponse.success(service.createTransaction(request), requestId());
    }

    @PostMapping("/fund-transactions/import")
    public ApiResponse<FundTransactionImportResult> importTransactions(
        @Valid @RequestBody FundTransactionImportRequest request
    ) {
        permissionService.require("fund:import");
        ensureCurrentTenant(request.tenantCode());
        request.rows().forEach(row -> {
            if (!request.tenantCode().equals(row.tenantCode())) {
                throw new com.fms.common.exception.BusinessException(4745, "导入行所属企业不一致", org.springframework.http.HttpStatus.BAD_REQUEST);
            }
        });
        return ApiResponse.success(service.importTransactions(request), requestId());
    }

    @GetMapping("/fund-transactions/export")
    public ApiResponse<List<FundTransactionResponse>> exportTransactions(
        @RequestParam String tenantCode,
        @RequestParam int year,
        @RequestParam(required = false) Integer month,
        @RequestParam(required = false) Integer startMonth,
        @RequestParam(required = false) Integer endMonth,
        @RequestParam(required = false) java.math.BigDecimal minAmount,
        @RequestParam(required = false) java.math.BigDecimal maxAmount,
        @RequestParam(required = false) String accountCode,
        @RequestParam(required = false) String direction,
        @RequestParam(required = false) String settlementMethodCode,
        @RequestParam(required = false) String keyword
    ) {
        permissionService.require("fund:export");
        ensureCurrentTenant(tenantCode);
        Integer start = startMonth == null ? month : startMonth;
        Integer end = endMonth == null ? month : endMonth;
        List<FundTransactionResponse> rows = service.exportTransactions(tenantCode, year, start, end, minAmount, maxAmount,
            accountCode, direction, settlementMethodCode, keyword);
        return ApiResponse.success(rows, requestId());
    }

    @PutMapping("/fund-transactions/{transactionNo}")
    public ApiResponse<FundTransactionResponse> updateTransaction(
        @PathVariable String transactionNo,
        @Valid @RequestBody FundTransactionRequest request
    ) {
        permissionService.require("fund_flow:manage");
        ensureCurrentTenant(request.tenantCode());
        return ApiResponse.success(service.updateTransaction(transactionNo, request), requestId());
    }

    @PutMapping("/fund-transactions/{transactionNo}/linked")
    public ApiResponse<FundTransactionResponse> updateLinkedTransaction(
        @PathVariable String transactionNo,
        @Valid @RequestBody FundTransactionRequest request
    ) {
        permissionService.require("fund_flow:manage");
        permissionService.require("fund_flow:voucher_link");
        permissionService.require("voucher:edit");
        ensureCurrentTenant(request.tenantCode());
        return ApiResponse.success(service.updateLinkedTransaction(transactionNo, request), requestId());
    }

    @DeleteMapping("/fund-transactions/{transactionNo}")
    public ApiResponse<Void> deleteTransaction(@PathVariable String transactionNo, @RequestParam String tenantCode) {
        permissionService.require("fund_flow:manage");
        ensureCurrentTenant(tenantCode);
        service.deleteTransaction(tenantCode, transactionNo);
        return ApiResponse.success(null, requestId());
    }

    @PostMapping("/fund-transactions/{transactionNo}/voucher-preview")
    public ApiResponse<FundVoucherPreview> previewVoucher(
        @PathVariable String transactionNo,
        @RequestBody FundVoucherPostingRequest request
    ) {
        permissionService.require("fund_flow:voucher");
        permissionService.require("voucher:create");
        ensureCurrentTenant(request.tenantCode());
        return ApiResponse.success(postingService.preview(transactionNo, request), requestId());
    }

    @PostMapping("/fund-transactions/{transactionNo}/voucher-confirm")
    public ApiResponse<FundVoucherPostingStatus> confirmVoucher(
        @PathVariable String transactionNo,
        @RequestBody FundVoucherPostingRequest request
    ) {
        permissionService.require("fund_flow:voucher");
        permissionService.require("voucher:create");
        ensureCurrentTenant(request.tenantCode());
        return ApiResponse.success(postingService.confirm(transactionNo, request), requestId());
    }

    @GetMapping("/fund-transactions/{transactionNo}/voucher-status")
    public ApiResponse<FundVoucherPostingStatus> voucherStatus(
        @PathVariable String transactionNo,
        @RequestParam String tenantCode
    ) {
        permissionService.require("fund_flow:view");
        ensureCurrentTenant(tenantCode);
        return ApiResponse.success(postingService.status(transactionNo, tenantCode), requestId());
    }

    @GetMapping("/fund-transactions/{transactionNo}/voucher-candidates")
    public ApiResponse<List<FundVoucherCandidate>> voucherCandidates(@PathVariable String transactionNo,
        @RequestParam String tenantCode) {
        permissionService.require("fund_flow:view");
        permissionService.require("voucher:view");
        ensureCurrentTenant(tenantCode);
        return ApiResponse.success(postingService.candidates(transactionNo, tenantCode), requestId());
    }

    @PostMapping("/fund-transactions/{transactionNo}/voucher-link")
    public ApiResponse<FundVoucherPostingStatus> linkExistingVoucher(@PathVariable String transactionNo,
        @Valid @RequestBody FundVoucherLinkRequest request) {
        permissionService.require("fund_flow:voucher_link");
        permissionService.require("voucher:view");
        ensureCurrentTenant(request.tenantCode());
        return ApiResponse.success(postingService.linkExisting(transactionNo, request.tenantCode(), request.voucherId(),
            request.confirmationBasis()), requestId());
    }

    @PostMapping("/fund-transactions/{transactionNo}/voucher-unlink")
    public ApiResponse<FundVoucherPostingStatus> unlinkExistingVoucher(@PathVariable String transactionNo,
        @Valid @RequestBody FundVoucherUnlinkRequest request) {
        permissionService.require("fund_flow:voucher_link");
        permissionService.require("voucher:view");
        ensureCurrentTenant(request.tenantCode());
        return ApiResponse.success(postingService.unlinkExisting(transactionNo, request.tenantCode(), request.reason()),
            requestId());
    }

    @PostMapping("/fund-transactions/{transactionNo}/voucher-sync")
    public ApiResponse<FundVoucherPostingStatus> synchronizeVoucher(
        @PathVariable String transactionNo,
        @RequestBody FundVoucherSyncRequest request
    ) {
        permissionService.require("fund_flow:voucher");
        permissionService.require("voucher:edit");
        ensureCurrentTenant(request.tenantCode());
        return ApiResponse.success(postingService.synchronize(transactionNo, request), requestId());
    }

    @GetMapping("/fund-voucher-rules")
    public ApiResponse<List<FundVoucherRule>> fundVoucherRules(@RequestParam String tenantCode) {
        permissionService.require("fund_voucher_rule:view");
        ensureCurrentTenant(tenantCode);
        return ApiResponse.success(automationService.listRules(tenantCode), requestId());
    }

    @GetMapping("/fund-transactions/voucher-recommendations")
    public ApiResponse<List<FundVoucherRecommendation>> fundVoucherRecommendations(@RequestParam String tenantCode) {
        permissionService.require("fund_flow:view");
        ensureCurrentTenant(tenantCode);
        return ApiResponse.success(automationService.recommendations(tenantCode), requestId());
    }

    @PostMapping("/fund-transactions/{transactionNo}/voucher-ignore")
    public ApiResponse<FundVoucherRecommendation> ignoreFundTransactionVoucher(
        @PathVariable String transactionNo,
        @Valid @RequestBody FundVoucherIgnoreRequest request
    ) {
        permissionService.require("fund_flow:manage");
        ensureCurrentTenant(request.tenantCode());
        return ApiResponse.success(automationService.ignore(request.tenantCode(), transactionNo, request.reason(),
            permissionService.currentPrincipal().username()), requestId());
    }

    @PostMapping("/fund-voucher-rules")
    public ApiResponse<FundVoucherRule> saveFundVoucherRule(@Valid @RequestBody FundVoucherRuleRequest request) {
        permissionService.require("fund_voucher_rule:manage");
        ensureCurrentTenant(request.tenantCode());
        return ApiResponse.success(automationService.saveRule(request), requestId());
    }

    @PostMapping("/fund-voucher-tasks/execute")
    public ApiResponse<FundVoucherAutomationTask> executeFundVoucherTask(@Valid @RequestBody FundVoucherBatchRequest request) {
        permissionService.require("fund_flow:auto_voucher:execute");
        permissionService.require("voucher:create");
        ensureCurrentTenant(request.tenantCode());
        return ApiResponse.success(automationService.execute(request.tenantCode(), request.year(), request.month(),
            request.transactionNos(), "MANUAL", permissionService.currentPrincipal().username()), requestId());
    }

    @GetMapping("/fund-voucher-tasks")
    public ApiResponse<List<FundVoucherAutomationTask>> fundVoucherTasks(@RequestParam String tenantCode) {
        permissionService.require("fund_voucher_rule:view");
        ensureCurrentTenant(tenantCode);
        return ApiResponse.success(automationService.listTasks(tenantCode), requestId());
    }

    @GetMapping("/bank-reconciliations")
    public ApiResponse<List<BankReconciliationResult>> listReconciliations(@RequestParam String tenantCode) {
        permissionService.require("fund_reconciliation:manage");
        ensureCurrentTenant(tenantCode);
        return ApiResponse.success(reconciliationService.list(tenantCode), requestId());
    }

    @PostMapping("/bank-reconciliations/route-to-fund-transaction")
    public ApiResponse<BankStatementRouteResult> routeBankLine(@Valid @RequestBody BankStatementRouteRequest request) {
        permissionService.require("fund_reconciliation:manage");
        permissionService.require("fund_flow:manage");
        ensureCurrentTenant(request.tenantCode());
        return ApiResponse.success(reconciliationService.routeBankLine(request), requestId());
    }

    @PostMapping("/bank-reconciliations/import")
    public ApiResponse<BankReconciliationResult> importBankStatement(@RequestBody BankStatementImportRequest request) {
        permissionService.require("fund_reconciliation:manage");
        ensureCurrentTenant(request.tenantCode());
        return ApiResponse.success(reconciliationService.importStatement(request), requestId());
    }

    @PostMapping("/bank-reconciliations/manual-match")
    public ApiResponse<BankReconciliationResult> manualMatch(@RequestBody BankManualMatchRequest request) {
        permissionService.require("fund_reconciliation:manage");
        ensureCurrentTenant(request.tenantCode());
        return ApiResponse.success(reconciliationService.manualMatch(request), requestId());
    }

    @PostMapping("/bank-reconciliations/complete")
    public ApiResponse<BankBalanceAdjustment> completeReconciliation(@RequestBody BankReconciliationCompleteRequest request) {
        permissionService.require("fund_reconciliation:manage");
        ensureCurrentTenant(request.tenantCode());
        return ApiResponse.success(reconciliationService.complete(request), requestId());
    }

    private void ensureCurrentTenant(String tenantCode) {
        if (!permissionService.currentPrincipal().tenantCode().equals(tenantCode)) {
            throw new BusinessException(4404, "不能访问其他企业的资金资料", HttpStatus.FORBIDDEN);
        }
    }

    private String requestId() {
        return RequestContextHolder.get() == null ? null : RequestContextHolder.get().requestId();
    }
}
