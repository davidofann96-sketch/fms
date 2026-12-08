package com.fms.fund;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fms.audit.AuditService;
import com.fms.audit.TenantBusinessAuditPort.AuditEventIdentity;
import com.fms.audit.TenantAssetFundBusinessAudit;
import com.fms.audit.TenantBusinessAuditWriter;
import com.fms.common.exception.BusinessException;
import com.fms.period.AccountingPeriodService;
import com.fms.subject.AccountingSubjectResponse;
import com.fms.subject.AccountingSubjectService;
import com.fms.tenant.TenantLifecycleWriteGuard;
import com.fms.tenant.TenantTableRouteService;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantService.ProvisioningContext;
import com.fms.tenant.TenantTableRouteService.FundBusinessAction;
import com.fms.tenant.TenantTableRouteService.FundBusinessScope;
import com.fms.voucher.VoucherService;
import com.fms.businessvoucher.BusinessVoucherLink;
import com.fms.businessvoucher.BusinessVoucherLinkService;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.Year;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.Ordered;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class FundService {
    private static final ObjectMapper AUDIT_JSON = new ObjectMapper();
    private static final String ACCOUNT_CREATED_ACTION = "新增资金账户";
    private static final String ACCOUNT_DELETED_ACTION = "删除资金账户";
    private static final String ACCOUNT_TARGET_TYPE = "资金账户";
    private static final String SETTLEMENT_CREATED_ACTION = "新增结算方式";
    private static final String SETTLEMENT_TARGET_TYPE = "结算方式";
    private record SettlementPreset(String code, String name, boolean systemPreset, boolean enabled, long revision) {
        SettlementPreset(String code, String name) { this(code, name, true, true, 1L); }
    }
    private static final List<SettlementPreset> SETTLEMENT_PRESETS = List.of(
        new SettlementPreset("CASH", "现金"), new SettlementPreset("CHEQUE", "支票"),
        new SettlementPreset("BANK_TRANSFER", "银行转账"), new SettlementPreset("WIRE", "电汇"),
        new SettlementPreset("DRAFT", "银行汇票"), new SettlementPreset("LC", "信用证"));
    private static final Set<String> PRESET_SETTLEMENT_CODES = SETTLEMENT_PRESETS.stream()
        .map(SettlementPreset::code).collect(java.util.stream.Collectors.toUnmodifiableSet());
    private static final String TRANSACTION_CREATED_ACTION = "新增资金流水";
    private static final String TRANSACTION_DELETED_ACTION = "删除资金流水";
    private static final String TRANSACTION_TARGET_TYPE = "资金流水";
    private final FundRepository repository;
    private final AccountingSubjectService subjectService;
    private final VoucherService voucherService;
    private final AccountingPeriodService periodService;
    private final AuditService auditService;
    private final BusinessVoucherLinkService linkService;
    private final TenantLifecycleWriteGuard lifecycleWriteGuard;
    private final TenantTableRouteService tableRoutes;
    private final EnterpriseFundTransactionMapper transactionMapper;
    private final EnterpriseFundTransactionDimensionMapper transactionDimensionMapper;
    private final EnterpriseFundAccountMapper accountMapper;
    private final EnterpriseSettlementMethodMapper settlementMethodMapper;
    private TenantAssetFundBusinessAudit moduleAudit;
    private FundMasterReceiptStore masterReceipts;
    private BankAccountSecretStore bankNumbers;
    private BankAccountQueryService bankQueries;

    // Package constructors keep the existing in-memory unit fixtures; production uses the scoped Mapper constructor.
    public FundService(
        FundRepository repository,
        AccountingSubjectService subjectService,
        VoucherService voucherService,
        AccountingPeriodService periodService
    ) {
        this(repository, subjectService, voucherService, periodService, null, null, null);
    }

    public FundService(
        FundRepository repository,
        AccountingSubjectService subjectService,
        VoucherService voucherService,
        AccountingPeriodService periodService,
        AuditService auditService
    ) {
        this(repository, subjectService, voucherService, periodService, auditService, null, null);
    }

    public FundService(
        FundRepository repository,
        AccountingSubjectService subjectService,
        VoucherService voucherService,
        AccountingPeriodService periodService,
        AuditService auditService,
        BusinessVoucherLinkService linkService,
        TenantLifecycleWriteGuard lifecycleWriteGuard
    ) {
        this(repository, subjectService, voucherService, periodService, auditService, linkService,
            lifecycleWriteGuard, null, null, null);
    }

    public FundService(
        FundRepository repository,
        AccountingSubjectService subjectService,
        VoucherService voucherService,
        AccountingPeriodService periodService,
        AuditService auditService,
        BusinessVoucherLinkService linkService,
        TenantLifecycleWriteGuard lifecycleWriteGuard,
        TenantTableRouteService tableRoutes,
        EnterpriseFundTransactionMapper transactionMapper,
        EnterpriseFundTransactionDimensionMapper transactionDimensionMapper
    ) {
        this(repository, subjectService, voucherService, periodService, auditService, linkService,
            lifecycleWriteGuard, tableRoutes, transactionMapper, transactionDimensionMapper, null, null);
    }

    @Autowired
    public FundService(
        FundRepository repository,
        AccountingSubjectService subjectService,
        VoucherService voucherService,
        AccountingPeriodService periodService,
        AuditService auditService,
        BusinessVoucherLinkService linkService,
        TenantLifecycleWriteGuard lifecycleWriteGuard,
        TenantTableRouteService tableRoutes,
        EnterpriseFundTransactionMapper transactionMapper,
        EnterpriseFundTransactionDimensionMapper transactionDimensionMapper,
        EnterpriseFundAccountMapper accountMapper,
        EnterpriseSettlementMethodMapper settlementMethodMapper
    ) {
        this.repository = repository;
        this.subjectService = subjectService;
        this.voucherService = voucherService;
        this.periodService = periodService;
        this.auditService = auditService;
        this.linkService = linkService;
        this.lifecycleWriteGuard = lifecycleWriteGuard;
        this.tableRoutes = tableRoutes;
        this.transactionMapper = transactionMapper;
        this.transactionDimensionMapper = transactionDimensionMapper;
        this.accountMapper = accountMapper;
        this.settlementMethodMapper = settlementMethodMapper;
    }

    @Autowired
    public void setModuleAudit(TenantAssetFundBusinessAudit moduleAudit) {
        this.moduleAudit = moduleAudit;
    }

    @Autowired
    void setMasterReceipts(FundMasterReceiptStore masterReceipts) {
        this.masterReceipts = masterReceipts;
    }

    @Autowired
    void setBankAccountSecretStore(BankAccountSecretStore bankNumbers) {
        this.bankNumbers = bankNumbers;
    }

    @Autowired
    void setBankAccountQueryService(BankAccountQueryService bankQueries) {
        this.bankQueries = bankQueries;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ObjectNode applyMasterCommand(String tenantCode, FundMasterCommand command) {
        try (var scope = writableFundScope(tenantCode, command.action().scope)) {
            if (scope == null || masterReceipts == null) throw masterConfigurationUnavailable();
            scope.requireFullMasterDataScope();
            guard(tenantCode);
            masterReceipts.requireReady();
            byte[] canonical = command.canonicalInput();
            String action = command.action().name();
            var prior = masterReceipts.find(scope, action, command.requestKey());
            if (prior.isPresent()) {
                ObjectNode result = readMasterResult(command, canonical, prior.get());
                scope.checkCurrentAction();
                return result;
            }
            List<MasterChange> changes = switch (command.action()) {
                case ACCOUNT_CREATE -> List.of(createAccountMaster(scope, command));
                case ACCOUNT_EDIT, ACCOUNT_STATUS, ACCOUNT_DELETE -> List.of(changeAccountMaster(scope, command));
                case ACCOUNT_BATCH_STATUS -> changeAccountBatchStatus(scope, command);
                case SETTLEMENT_CREATE -> List.of(createSettlementMaster(scope, command));
                case SETTLEMENT_EDIT, SETTLEMENT_STATUS, SETTLEMENT_DELETE -> List.of(changeSettlementMaster(scope, command));
            };
            MasterChange change = changes.getFirst();
            boolean batch = command.action() == FundMasterCommand.Action.ACCOUNT_BATCH_STATUS;
            ObjectNode stored = batch ? batchReceiptResult(changes)
                : masterResult(command.action().resourceType, change.id(), change.revision());
            ObjectNode result = batch ? checkedBatchResult(command, stored, change.revision(), change.auditEventId()) : stored;
            masterReceipts.insert(scope, action, command.requestKey(), canonical, command.expectedRevision(),
                command.action().resourceType, change.id(), change.revision(),
                stored.toString().getBytes(StandardCharsets.UTF_8), change.auditEventId());
            scope.checkCurrentAction();
            return result;
        }
    }

    private record MasterChange(long id, long revision, long auditEventId) { }

    private static ObjectNode masterResult(String resourceType, long id, long revision) {
        return AUDIT_JSON.createObjectNode()
            .put("fund_account".equals(resourceType) ? "accountId" : "methodId", Long.toString(id))
            .put("version", Long.toString(revision));
    }

    private static ObjectNode readMasterResult(FundMasterCommand command, byte[] canonical,
        FundMasterReceiptStore.Receipt receipt) {
        if (!MessageDigest.isEqual(canonical, receipt.canonicalInput())) {
            throw new BusinessException(409101, "同一原请求键已用于不同内容", HttpStatus.CONFLICT);
        }
        if (!Objects.equals(command.expectedRevision(), receipt.expectedRevision())
            || !command.action().resourceType.equals(receipt.resourceType())
            || (command.resourceId() != 0 && command.resourceId() != receipt.resourceId())) {
            throw unknownMasterResult();
        }
        try {
            JsonNode stored = AUDIT_JSON.readTree(receipt.result());
            if (command.action() == FundMasterCommand.Action.ACCOUNT_BATCH_STATUS) {
                return checkedBatchResult(command, stored, receipt.resultRevision(), receipt.auditEventId());
            }
            ObjectNode expected = masterResult(receipt.resourceType(), receipt.resourceId(), receipt.resultRevision());
            if (!expected.equals(stored)) throw unknownMasterResult();
            return expected;
        } catch (java.io.IOException malformed) {
            throw unknownMasterResult();
        }
    }

    private static ObjectNode batchReceiptResult(List<MasterChange> changes) {
        var result = AUDIT_JSON.createObjectNode().put("committed", true);
        var items = result.putArray("items");
        for (MasterChange change : changes) {
            items.addObject().put("accountId", Long.toString(change.id()))
                .put("version", Long.toString(change.revision()))
                .put("auditEventId", Long.toString(change.auditEventId()));
        }
        return result;
    }

    private static ObjectNode checkedBatchResult(FundMasterCommand command, JsonNode stored, long anchorRevision, long anchorAuditId) {
        if (stored == null || !stored.isObject() || stored.size() != 2
            || !stored.path("committed").isBoolean() || !stored.path("committed").booleanValue()) {
            throw unknownMasterResult();
        }
        JsonNode entries = stored.path("items");
        if (!entries.isArray() || entries.size() != command.batchItems().size()) throw unknownMasterResult();
        var result = AUDIT_JSON.createObjectNode().put("committed", true);
        var items = result.putArray("items");
        var seenAuditIds = new HashSet<Long>();
        for (int index = 0; index < entries.size(); index++) {
            var requested = command.batchItems().get(index);
            JsonNode entry = entries.get(index);
            if (!entry.isObject() || entry.size() != 3
                || !Long.toString(requested.accountId()).equals(entry.path("accountId").textValue())) throw unknownMasterResult();
            long version = receiptPositive(entry.path("version"));
            long auditId = receiptPositive(entry.path("auditEventId"));
            if (!seenAuditIds.add(auditId) || version < requested.expectedRevision()
                || version - requested.expectedRevision() > 1
                || (index == 0 && (version != anchorRevision || auditId != anchorAuditId))) throw unknownMasterResult();
            items.addObject().put("accountId", Long.toString(requested.accountId())).put("version", Long.toString(version));
        }
        return result;
    }

    private static long receiptPositive(JsonNode field) {
        try { return FundMasterCommand.positive(field.textValue(), "记录编号"); }
        catch (BusinessException malformed) { throw unknownMasterResult(); }
    }

    private MasterChange createAccountMaster(FundBusinessScope scope, FundMasterCommand command) {
        String type = normalizeAccountType(command.text("accountType", ""));
        boolean bank = "BANK".equals(type);
        String bankAccountNo = command.text("bankAccountNo", null);
        if (bank) requireBankCreation(scope, bankAccountNo);
        else if (command.input().has("bankAccountNo") || command.input().has("bankName") || command.input().has("branchInfo")) {
            throw FundMasterCommand.invalid("现金账户不能提供银行资料");
        }
        if (!"CNY".equals(currency(command.text("currencyCode", "")))) {
            throw FundMasterCommand.invalid("资金账户币种须为人民币");
        }
        int year = Year.now(ZoneId.of("Asia/Shanghai")).getValue();
        long subjectId = FundMasterCommand.positive(command.text("subjectId", ""), "关联科目编号");
        var subject = subjectService.findForFundBusiness(scope, year, subjectId);
        String code = type + "-" + UUID.randomUUID();
        boolean enabled = command.input().path("enabled").asBoolean(true);
        var request = new FundAccountRequest(scope.getTenantCode(), code, command.text("accountName", ""), type,
            subject.subjectCode(), command.text("bankName", ""), null, command.text("branchInfo", ""),
            command.text("currencyCode", ""), enabled);
        var validatedSubject = validateAccountRequest(request, bankAccountNo, year, null, scope);
        if (!Long.toString(subjectId).equals(validatedSubject.subjectId())) {
            throw new BusinessException(409102, "关联科目已变化，请重新选择", HttpStatus.CONFLICT);
        }
        LocalDateTime now = LocalDateTime.now();
        var candidate = new FundAccount(0, scope.getTenantCode(), code, request.accountName(), type,
            validatedSubject.subjectCode(), validatedSubject.subjectName(), request.bankName(), null, request.branchInfo(),
            currency(request.currencyCode()), enabled, BigDecimal.ZERO, now, now);
        var audit = beginFundAudit(scope, ACCOUNT_CREATED_ACTION, ACCOUNT_TARGET_TYPE, code);
        FundAccount saved = requireAccountReadback(scope, bank ? saveBankAccount(scope, candidate, bankAccountNo) : saveAccount(scope, candidate));
        subjectService.markUsedForFundBusiness(scope, year, saved.subjectCode(), "资金管理");
        long auditId = audit.appendFundAccountChange(new AccountAuditProof(scope, saved, true));
        return new MasterChange(saved.accountId(), saved.revision(), auditId);
    }

    private MasterChange changeAccountMaster(FundBusinessScope scope, FundMasterCommand command) {
        FundAccount current = accountMapper.findAccountById(scope, command.resourceId())
            .map(row -> row.toAccount(scope.getTenantCode(), null))
            .orElseThrow(() -> new BusinessException(4700, "资金账户不存在", HttpStatus.NOT_FOUND));
        requireMasterRevision(current.revision(), command.expectedRevision());
        if (command.action() == FundMasterCommand.Action.ACCOUNT_DELETE) {
            throw new BusinessException(409104, "尚不能核实资金账户的完整历史引用，无法删除", HttpStatus.CONFLICT);
        }
        boolean statusAction = command.action() == FundMasterCommand.Action.ACCOUNT_STATUS;
        boolean enabled = statusAction ? command.enabled() : current.enabled();
        requireDisableReferences(current.enabled(), enabled, ACCOUNT_TARGET_TYPE);
        String accountName = command.text("accountName", current.accountName());
        String bankName = command.text("bankName", current.bankName());
        String branchInfo = command.text("branchInfo", current.branchInfo());
        if ("CASH".equals(current.accountType())
            && (command.input().has("bankName") || command.input().has("branchInfo"))) {
            throw FundMasterCommand.invalid("现金账户不能维护开户银行或支行");
        }
        if (!statusAction && "BANK".equals(current.accountType()) && value(bankName).isBlank()) {
            throw FundMasterCommand.invalid("银行账户必须填写开户银行");
        }
        var candidate = new FundAccount(current.accountId(), current.tenantCode(), current.accountCode(), accountName,
            current.accountType(), current.subjectCode(), current.subjectName(), bankName, current.bankAccountNo(),
            branchInfo, current.currencyCode(), enabled, current.currentBalance(), current.createdAt(),
            LocalDateTime.now(), current.revision());
        String action = statusAction ? (enabled ? "启用资金账户" : "停用资金账户") : "编辑资金账户";
        return writeAccountMaster(scope, current, candidate, action);
    }

    private List<MasterChange> changeAccountBatchStatus(FundBusinessScope scope, FundMasterCommand command) {
        boolean enabled = command.enabled();
        var checked = new ArrayList<FundAccount>();
        var failures = new ArrayList<String>();
        boolean stale = false;
        for (var item : command.batchItems()) {
            var current = accountMapper.findAccountById(scope, item.accountId())
                .map(row -> row.toAccount(scope.getTenantCode(), null)).orElse(null);
            if (current == null) {
                failures.add(item.accountId() + " 无可处理账户");
            } else if (current.revision() != item.expectedRevision()) {
                stale = true;
                failures.add(item.accountId() + " 版本已变化");
            } else if (current.enabled() && !enabled) {
                failures.add(item.accountId() + " 停用引用范围暂不可核实");
            } else if (current.enabled() != enabled && current.revision() == Long.MAX_VALUE) {
                failures.add(item.accountId() + " 已达到版本上限");
            } else {
                checked.add(current);
            }
        }
        if (!failures.isEmpty()) {
            throw new BusinessException(stale ? 409102 : 409104,
                "批量操作未提交。" + String.join("；", failures), HttpStatus.CONFLICT);
        }
        var result = new ArrayList<MasterChange>(checked.size());
        for (FundAccount current : checked) {
            var candidate = new FundAccount(current.accountId(), current.tenantCode(), current.accountCode(),
                current.accountName(), current.accountType(), current.subjectCode(), current.subjectName(),
                current.bankName(), current.bankAccountNo(), current.branchInfo(), current.currencyCode(), enabled,
                current.currentBalance(), current.createdAt(), LocalDateTime.now(), current.revision());
            result.add(writeAccountMaster(scope, current, candidate, enabled ? "启用资金账户" : "停用资金账户"));
        }
        return result;
    }

    private MasterChange writeAccountMaster(FundBusinessScope scope, FundAccount current, FundAccount candidate, String action) {
        var audit = beginFundAudit(scope, action, ACCOUNT_TARGET_TYPE, current.accountCode());
        FundAccount saved = sameAccountValues(current, candidate) ? current
            : requireAccountReadback(scope, saveAccount(scope, candidate.withRevision(Math.incrementExact(current.revision()))));
        long auditId = audit.appendSuccess(accountAuditSnapshot(current, null), accountAuditSnapshot(saved, current));
        return new MasterChange(saved.accountId(), saved.revision(), auditId);
    }

    private MasterChange createSettlementMaster(FundBusinessScope scope, FundMasterCommand command) {
        String code = command.text("methodCode", "");
        String name = command.text("methodName", "");
        validateSettlementMethodInput(code, name);
        boolean enabled = command.input().path("enabled").asBoolean(true);
        LocalDateTime now = LocalDateTime.now();
        var method = new SettlementMethod(0, scope.getTenantCode(), code, name, false, enabled, now, now);
        CreatedSettlement created = writeSettlementMaster(scope, method);
        return new MasterChange(created.method().methodId(), created.method().revision(), created.auditEventId());
    }

    private record CreatedSettlement(SettlementMethod method, long auditEventId) { }

    private CreatedSettlement writeSettlementMaster(FundBusinessScope scope, SettlementMethod method) {
        if (PRESET_SETTLEMENT_CODES.contains(method.methodCode())
            || findMethod(scope.getTenantCode(), method.methodCode(), scope).isPresent()) {
            throw badRequest(4711, "结算编码已存在");
        }
        var audit = beginFundAudit(scope, SETTLEMENT_CREATED_ACTION, SETTLEMENT_TARGET_TYPE, method.methodCode());
        SettlementMethod saved = requireSettlementReadback(scope, saveSettlementMethod(method, scope));
        long auditId = audit.appendFundSettlementCreated(new SettlementCreatedAuditProof(scope, saved));
        return new CreatedSettlement(saved, auditId);
    }

    private MasterChange changeSettlementMaster(FundBusinessScope scope, FundMasterCommand command) {
        SettlementMethod current = settlementMethodMapper.findMethodById(scope, command.resourceId())
            .map(row -> row.toMethod(scope.getTenantCode()))
            .orElseThrow(() -> new BusinessException(4713, "结算方式不存在", HttpStatus.NOT_FOUND));
        requireMasterRevision(current.revision(), command.expectedRevision());
        if (command.action() == FundMasterCommand.Action.SETTLEMENT_DELETE) {
            throw new BusinessException(409104, "尚不能核实结算方式的完整历史引用，无法删除", HttpStatus.CONFLICT);
        }
        String code = command.text("methodCode", current.methodCode());
        String name = command.text("methodName", current.methodName());
        validateSettlementMethodInput(code, name);
        validateSettlementMethodCode(current.methodCode(), code);
        boolean statusAction = command.action() == FundMasterCommand.Action.SETTLEMENT_STATUS;
        boolean enabled = statusAction ? command.enabled() : current.enabled();
        requireDisableReferences(current.enabled(), enabled, SETTLEMENT_TARGET_TYPE);
        var audit = beginFundAudit(scope, "编辑结算方式", SETTLEMENT_TARGET_TYPE, current.methodCode());
        SettlementMethod saved = current;
        if (current.enabled() != enabled || !Objects.equals(current.methodName(), name)) {
            var candidate = new SettlementMethod(current.methodId(), current.tenantCode(), code, name,
                current.systemPreset(), enabled, current.createdAt(), LocalDateTime.now(),
                Math.incrementExact(current.revision()));
            saved = requireSettlementReadback(scope, saveSettlementMethod(candidate, scope));
        }
        long auditId = audit.appendSuccess(settlementAuditSnapshot(current), settlementAuditSnapshot(saved));
        return new MasterChange(saved.methodId(), saved.revision(), auditId);
    }

    private static void requireMasterRevision(long current, Long expected) {
        if (expected == null || current != expected) {
            throw new BusinessException(409102, "资金主档版本已变化，请重新读取", HttpStatus.CONFLICT);
        }
    }

    private static void requireDisableReferences(boolean currentEnabled, boolean requestedEnabled, String targetType) {
        if (currentEnabled && !requestedEnabled) {
            throw new BusinessException(409104, "尚不能核实" + targetType + "停用所需的引用范围", HttpStatus.CONFLICT);
        }
    }

    private static BusinessException masterConfigurationUnavailable() {
        return new BusinessException(409105, "资金主档原请求存储未就绪", HttpStatus.CONFLICT);
    }

    private static BusinessException bankAccountStorageUnavailable() {
        return new BusinessException(409105, "银行账号的安全存储未就绪", HttpStatus.CONFLICT);
    }

    private static BusinessException unknownMasterResult() {
        return new BusinessException(503101, "当前无法核实资金主档原请求结果", HttpStatus.SERVICE_UNAVAILABLE);
    }

    public BankAccountReadResponse.Page listBankAccounts(String tenantCode, int page, int pageSize,
        String keyword, Boolean enabled) {
        if (page < 1 || pageSize < 1 || pageSize > 100) throw FundMasterCommand.invalid("资金账户分页参数无效");
        if (bankQueries == null) throw masterConfigurationUnavailable();
        return bankQueries.list(tenantCode, page, pageSize, value(keyword), enabled);
    }

    public BankAccountReadResponse getBankAccount(String tenantCode, long accountId) {
        if (bankQueries == null) throw masterConfigurationUnavailable();
        return bankQueries.detail(tenantCode, accountId);
    }

    public List<FundAccountResponse> listAccounts(String tenantCode, int year) {
        if (tableRoutes == null) {
            return repository.findAccounts(tenantCode).stream()
                .map(account -> FundAccountResponse.from(withBalance(account, year, null))).toList();
        }
        if (bankQueries == null) throw masterConfigurationUnavailable();
        return bankQueries.legacyList(tenantCode, (account, scope) -> withBalance(account, year, scope));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public FundAccountResponse createAccount(FundAccountRequest request, int year) {
        FundAccount saved;
        String accountCode = request.accountCode().trim();
        try (FundBusinessScope scope = writableFundScope(request.tenantCode(), FundBusinessAction.ACCOUNT_MANAGE)) {
            guard(request.tenantCode());
            String accountType = normalizeAccountType(request.accountType());
            boolean bank = "BANK".equals(accountType);
            if (bank) requireBankCreation(scope, request.bankAccountNo());
            if (findAccount(request.tenantCode(), accountCode, scope).isPresent()) {
                throw badRequest(4701, "\u8d26\u6237\u7f16\u7801\u5df2\u5b58\u5728");
            }
            if (!bank && !value(request.bankAccountNo()).isBlank()) throw FundMasterCommand.invalid("现金账户不能提供银行账号");
            AccountingSubjectResponse subject = validateAccountRequest(request, request.bankAccountNo(), year, null, scope);
            LocalDateTime now = LocalDateTime.now();
            FundAccount account = new FundAccount(
                scope == null ? repository.nextAccountId() : 0,
                request.tenantCode(),
                accountCode,
                request.accountName().trim(),
                accountType,
                subject.subjectCode(),
                subject.subjectName(),
                value(request.bankName()),
                null,
                value(request.branchInfo()),
                currency(request.currencyCode()),
                request.enabled(),
                BigDecimal.ZERO,
                now,
                now
            );
            var pending = beginFundAudit(scope, ACCOUNT_CREATED_ACTION, ACCOUNT_TARGET_TYPE, account.accountCode());
            saved = bank ? saveBankAccount(scope, account, request.bankAccountNo()) : saveAccount(scope, account);
            if (scope == null) {
                subjectService.markUsed(request.tenantCode(), year, subject.subjectCode(), "\u8d44\u91d1\u7ba1\u7406");
            } else {
                subjectService.markUsedForFundBusiness(scope, year, subject.subjectCode(), "\u8d44\u91d1\u7ba1\u7406");
                saved = requireAccountReadback(scope, saved);
            }
            saved = withBalance(saved, year, scope);
            if (pending == null) {
                audit(ACCOUNT_CREATED_ACTION, request.tenantCode(), ACCOUNT_TARGET_TYPE, saved.accountCode(), "-", saved);
            } else {
                pending.appendFundAccountChange(new AccountAuditProof(scope, saved, true));
            }
        }
        return FundAccountResponse.from(saved, null);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public FundAccountResponse updateAccount(String accountCode, FundAccountRequest request, int year) {
        FundAccount current;
        FundAccount saved;
        try (FundBusinessScope scope = writableFundScope(request.tenantCode(), FundBusinessAction.ACCOUNT_MANAGE)) {
            guard(request.tenantCode());
            current = requireAccount(request.tenantCode(), accountCode, scope);
            requireDisableReferences(current.enabled(), request.enabled(), ACCOUNT_TARGET_TYPE);
            if (!accountCode.equals(request.accountCode())) {
                throw badRequest(4702, "\u8d26\u6237\u7f16\u7801\u4e0d\u80fd\u5728\u7f16\u8f91\u65f6\u4fee\u6539");
            }
            String bankAccountNo = value(request.bankAccountNo());
            if (scope != null && !bankAccountNo.isBlank()) {
                throw new BusinessException(409104, "银行账号需要按原账户更正流程处理", HttpStatus.CONFLICT);
            }
            if (bankAccountNo.isBlank()) bankAccountNo = current.bankAccountNo();
            AccountingSubjectResponse subject = validateAccountRequest(request, bankAccountNo, year, accountCode, scope);
            FundAccount updated = new FundAccount(
                current.accountId(),
                current.tenantCode(),
                current.accountCode(),
                request.accountName().trim(),
                normalizeAccountType(request.accountType()),
                subject.subjectCode(),
                subject.subjectName(),
                value(request.bankName()),
                bankAccountNo,
                value(request.branchInfo()),
                currency(request.currencyCode()),
                request.enabled(),
                current.currentBalance(),
                current.createdAt(),
                LocalDateTime.now(),
                current.revision()
            );
            requireUnchangedAccountIdentityForEdit(current, updated);
            if (sameAccountValues(current, updated)) {
                return FundAccountResponse.from(withBalance(current, year, scope), null);
            }
            var pending = beginFundAudit(scope, "编辑资金账户", "资金账户", current.accountCode());
            saved = saveAccount(scope, updated.withRevision(Math.incrementExact(current.revision())));
            if (scope == null) {
                subjectService.markUsed(request.tenantCode(), year, subject.subjectCode(), "\u8d44\u91d1\u7ba1\u7406");
            } else {
                subjectService.markUsedForFundBusiness(scope, year, subject.subjectCode(), "\u8d44\u91d1\u7ba1\u7406");
                saved = requireAccountReadback(scope, saved);
            }
            saved = withBalance(saved, year, scope);
            if (pending == null) audit("编辑资金账户", request.tenantCode(), "资金账户", saved.accountCode(), current, saved);
            else pending.appendSuccess(accountAuditSnapshot(current, null), accountAuditSnapshot(saved, current));
        }
        return FundAccountResponse.from(saved, null);
    }

    private static void requireUnchangedAccountIdentityForEdit(FundAccount current, FundAccount updated) {
        if (!Objects.equals(current.accountType(), updated.accountType())
            || !Objects.equals(current.currencyCode(), updated.currencyCode())
            || ("BANK".equals(current.accountType()) && !Objects.equals(current.bankAccountNo(), updated.bankAccountNo()))) {
            throw new BusinessException(409104, "资金账户性质、币种或银行账号需要按原账户更正流程处理", HttpStatus.CONFLICT);
        }
        if (!Objects.equals(current.subjectCode(), updated.subjectCode())) {
            throw new BusinessException(409104, "改绑会计科目需要可核实的账务承接证明", HttpStatus.CONFLICT);
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public FundAccountResponse changeAccountStatus(String tenantCode, String accountCode, boolean enabled, int year) {
        FundAccount current;
        FundAccount saved;
        try (FundBusinessScope scope = writableFundScope(tenantCode, FundBusinessAction.ACCOUNT_MANAGE)) {
            guard(tenantCode);
            current = requireAccount(tenantCode, accountCode, scope);
            requireDisableReferences(current.enabled(), enabled, ACCOUNT_TARGET_TYPE);
            if (current.enabled() == enabled) {
                return FundAccountResponse.from(withBalance(current, year, scope), null);
            }
            FundAccount updated = new FundAccount(
                current.accountId(), current.tenantCode(), current.accountCode(), current.accountName(), current.accountType(),
                current.subjectCode(), current.subjectName(), current.bankName(), current.bankAccountNo(), current.branchInfo(), current.currencyCode(),
                enabled, current.currentBalance(), current.createdAt(), LocalDateTime.now(),
                Math.incrementExact(current.revision())
            );
            String action = enabled ? "启用资金账户" : "停用资金账户";
            var pending = beginFundAudit(scope, action, "资金账户", accountCode);
            saved = saveAccount(scope, updated);
            if (pending != null) saved = requireAccountReadback(scope, saved);
            saved = withBalance(saved, year, scope);
            if (pending == null) audit(action, tenantCode, "资金账户", accountCode, current, saved);
            else pending.appendSuccess(accountAuditSnapshot(current, null), accountAuditSnapshot(saved, null));
        }
        return FundAccountResponse.from(saved, null);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void deleteAccount(String tenantCode, String accountCode) {
        try (FundBusinessScope scope = writableFundScope(tenantCode, FundBusinessAction.ACCOUNT_MANAGE)) {
            guard(tenantCode);
            requireAccount(tenantCode, accountCode, scope);
            if (accountHasTransactions(tenantCode, accountCode, scope)) {
                throw badRequest(4703, "\u8d26\u6237\u5df2\u6709\u8d44\u91d1\u6d41\u6c34\uff0c\u4e0d\u80fd\u5220\u9664");
            }
            throw new BusinessException(409104, "尚不能核实资金账户的完整历史引用，无法删除", HttpStatus.CONFLICT);
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<SettlementMethodReadResponse> listCurrentSettlementMethods(String tenantCode) {
        return readSettlementMethods(tenantCode).stream().map(SettlementMethodReadResponse::from).toList();
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<SettlementMethod> listSettlementMethods(String tenantCode) {
        guard(tenantCode);
        if (tableRoutes == null) return repository.findMethods(tenantCode);
        return readSettlementMethods(tenantCode);
    }

    private List<SettlementMethod> readSettlementMethods(String tenantCode) {
        if (settlementMethodMapper == null) throw new IllegalStateException("\u4f01\u4e1a\u7ed3\u7b97\u65b9\u5f0f\u56fa\u5b9aMapper\u672a\u88c5\u914d");
        try (FundBusinessScope scope = tableRoutes.currentFundBusiness(tenantCode, FundBusinessAction.SETTLEMENT_VIEW)) {
            scope.requireFullMasterDataScope();
            return settlementMethodMapper.findMethods(scope).stream()
                .map(row -> row.toMethod(scope.getTenantCode()))
                .toList();
        }
    }

    /** 结算方式的业务定义与创建写入共用，版本不随企业、时间或自增ID变化。 */
    public static com.fasterxml.jackson.databind.node.ArrayNode provisioningSettlementSource() {
        var source = AUDIT_JSON.createArrayNode();
        for (SettlementPreset preset : SETTLEMENT_PRESETS) {
            source.addObject().put("code", preset.code()).put("name", preset.name())
                .put("systemPreset", preset.systemPreset()).put("enabled", preset.enabled()).put("revision", preset.revision());
        }
        return source;
    }

    public List<SettlementMethod> initializeTenantForProvisioning(ProvisioningContext context) {
        if (context == null) throw new TenantLifecycleFenceException("企业初始化缺少创建能力");
        String tenantCode = context.tenantCode();
        context.requireTenantCode(tenantCode);
        if (settlementMethodMapper == null) throw new IllegalStateException("企业结算方式固定Mapper未装配");
        if (!settlementMethodMapper.findMethodsForProvisioning(context).isEmpty()) {
            throw new TenantLifecycleFenceException("新企业结算方式目标表非空");
        }

        LocalDateTime now = LocalDateTime.now();
        List<SettlementMethod> saved = new ArrayList<>(SETTLEMENT_PRESETS.size());
        for (SettlementPreset preset : SETTLEMENT_PRESETS) {
            context.requireTenantCode(tenantCode);
            var method = new SettlementMethod(0, tenantCode, preset.code(), preset.name(),
                preset.systemPreset(), preset.enabled(), now, now, preset.revision());
            saved.add(settlementMethodMapper.saveForProvisioning(
                context, SettlementMethodPersistenceRow.fromMethod(method)).toMethod(tenantCode));
        }
        context.requireTenantCode(tenantCode);
        List<SettlementMethod> written = settlementMethodMapper.findMethodsForProvisioning(context).stream()
            .map(row -> row.toMethod(tenantCode)).toList();
        if (!saved.equals(written)) throw new TenantLifecycleFenceException("初始化结算方式写入读回不一致");
        return written;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public SettlementMethod createSettlementMethod(SettlementMethodRequest request) {
        String methodCode = request.methodCode().trim();
        String methodName = request.methodName().trim();
        validateSettlementMethodInput(methodCode, methodName);
        LocalDateTime now = LocalDateTime.now();
        SettlementMethod method = new SettlementMethod(
            0,
            request.tenantCode(),
            methodCode,
            methodName,
            false,
            request.enabled(),
            now,
            now
        );
        SettlementMethod saved;
        if (tableRoutes == null) {
            guard(request.tenantCode());
            if (PRESET_SETTLEMENT_CODES.contains(methodCode)
                || repository.findMethod(request.tenantCode(), methodCode).isPresent()) {
                throw badRequest(4711, "\u7ed3\u7b97\u7f16\u7801\u5df2\u5b58\u5728");
            }
            saved = repository.saveMethod(new SettlementMethod(repository.nextMethodId(), method.tenantCode(),
                method.methodCode(), method.methodName(), method.systemPreset(), method.enabled(), method.createdAt(), method.updatedAt()));
            audit(SETTLEMENT_CREATED_ACTION, request.tenantCode(), SETTLEMENT_TARGET_TYPE, saved.methodCode(), "-", saved);
        } else try (FundBusinessScope scope = writableFundScope(request.tenantCode(), FundBusinessAction.SETTLEMENT_MANAGE)) {
            guard(request.tenantCode());
            saved = writeSettlementMaster(scope, method).method();
        }
        return saved;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public SettlementMethod updateSettlementMethod(String methodCode, SettlementMethodRequest request) {
        SettlementMethod current;
        SettlementMethod saved;
        String methodName = request.methodName().trim();
        validateSettlementMethodInput(request.methodCode(), methodName);
        if (tableRoutes == null) {
            guard(request.tenantCode());
            current = requireMethod(request.tenantCode(), methodCode);
            validateSettlementMethodCode(methodCode, request.methodCode());
            requireDisableReferences(current.enabled(), request.enabled(), SETTLEMENT_TARGET_TYPE);
            if (Objects.equals(current.methodName(), methodName) && current.enabled() == request.enabled()) return current;
            saved = repository.saveMethod(new SettlementMethod(
                current.methodId(), current.tenantCode(), current.methodCode(), methodName,
                current.systemPreset(), request.enabled(), current.createdAt(), LocalDateTime.now(),
                Math.incrementExact(current.revision())
            ));
            audit("编辑结算方式", request.tenantCode(), "结算方式", methodCode, current, saved);
        } else try (FundBusinessScope scope = writableFundScope(request.tenantCode(), FundBusinessAction.SETTLEMENT_MANAGE)) {
            guard(request.tenantCode());
            current = requireMethod(request.tenantCode(), methodCode, scope);
            validateSettlementMethodCode(methodCode, request.methodCode());
            if (Objects.equals(current.methodName(), methodName) && current.enabled() == request.enabled()) return current;
            if (current.enabled() && !request.enabled() && settlementMethodMapper.hasFundTransactionsWithoutSettlementCode(scope)) {
                throw new BusinessException(409104, "资金流水的结算方式引用无法核实，暂不能停用", HttpStatus.CONFLICT);
            }
            requireDisableReferences(current.enabled(), request.enabled(), SETTLEMENT_TARGET_TYPE);
            var pending = beginFundAudit(scope, "编辑结算方式", SETTLEMENT_TARGET_TYPE, methodCode);
            saved = requireSettlementReadback(scope, saveSettlementMethod(new SettlementMethod(
                current.methodId(), current.tenantCode(), current.methodCode(), methodName,
                current.systemPreset(), request.enabled(), current.createdAt(), LocalDateTime.now(),
                Math.incrementExact(current.revision())
            ), scope));
            pending.appendSuccess(settlementAuditSnapshot(current), settlementAuditSnapshot(saved));
        }
        return saved;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<FundTransactionResponse> listTransactions(
        String tenantCode,
        int year,
        Integer month,
        String accountCode,
        String direction,
        String settlementMethodCode,
        String keyword
    ) {
        return listTransactions(tenantCode, year, month, month, null, null,
            accountCode, direction, settlementMethodCode, keyword);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<FundTransactionResponse> listTransactions(
        String tenantCode,
        int year,
        Integer startMonth,
        Integer endMonth,
        BigDecimal minAmount,
        BigDecimal maxAmount,
        String accountCode,
        String direction,
        String settlementMethodCode,
        String keyword
    ) {
        return filterTransactions(tenantCode, year, startMonth, endMonth, minAmount, maxAmount, accountCode,
            direction, settlementMethodCode, keyword, FundBusinessAction.FLOW_VIEW);
    }

    private List<FundTransactionResponse> filterTransactions(String tenantCode, int year,
        Integer startMonth, Integer endMonth, BigDecimal minAmount, BigDecimal maxAmount,
        String accountCode, String direction, String settlementMethodCode, String keyword,
        FundBusinessAction action) {
        if (startMonth != null && endMonth != null && startMonth > endMonth) {
            throw badRequest(4736, "起始期间不能晚于结束期间");
        }
        if (minAmount != null && maxAmount != null && minAmount.compareTo(maxAmount) > 0) {
            throw badRequest(4737, "最小金额不能大于最大金额");
        }
        String account = value(accountCode);
        String normalizedDirection = value(direction);
        String method = value(settlementMethodCode);
        String text = value(keyword).toLowerCase();
        return transactionsForRead(tenantCode, action).stream()
            .filter(transaction -> transaction.year() == year)
            .filter(transaction -> startMonth == null || startMonth == 0 || transaction.month() >= startMonth)
            .filter(transaction -> endMonth == null || endMonth == 0 || transaction.month() <= endMonth)
            .filter(transaction -> minAmount == null || (transaction.amount() != null
                && transaction.amount().compareTo(minAmount) >= 0))
            .filter(transaction -> maxAmount == null || (transaction.amount() != null
                && transaction.amount().compareTo(maxAmount) <= 0))
            .filter(transaction -> account.isBlank()
                || account.equals(transaction.accountCode())
                || account.equals(transaction.fromAccountCode())
                || account.equals(transaction.toAccountCode()))
            .map(transaction -> FundTransactionResponse.from(transaction, account))
            .filter(response -> normalizedDirection.isBlank() || normalizedDirection.equals(response.direction()))
            .filter(response -> method.isBlank() || method.equals(response.settlementMethodCode()))
            .filter(response -> text.isBlank()
                || value(response.summary()).toLowerCase().contains(text)
                || value(response.counterparty()).toLowerCase().contains(text)
                || value(response.transactionNo()).toLowerCase().contains(text))
            .toList();
    }

    private List<FundTransaction> transactionsForRead(String tenantCode, FundBusinessAction action) {
        if (tableRoutes == null) return repository.findTransactions(tenantCode);
        if (transactionMapper == null || transactionDimensionMapper == null) {
            throw new IllegalStateException("资金流水固定读取Mapper未装配");
        }
        try (FundBusinessScope scope = tableRoutes.currentFundBusiness(tenantCode, action)) {
            return projectTransactions(scope.getTenantCode(), transactionMapper.findTransactions(scope),
                transactionDimensionMapper.findAllDimensions(scope));
        }
    }

    static List<FundTransaction> projectTransactions(String tenantCode,
        List<FundTransactionPersistenceRow> transactions,
        List<FundTransactionDimensionPersistenceRow> dimensions) {
        if (tenantCode == null || transactions == null || dimensions == null) throw invalidPersistence();
        Map<Long, FundTransactionPersistenceRow> byId = new HashMap<>();
        for (FundTransactionPersistenceRow transaction : transactions) {
            if (transaction == null || transaction.id() == null || transaction.id() <= 0
                || byId.putIfAbsent(transaction.id(), transaction.checked()) != null) throw invalidPersistence();
        }
        Map<Long, String> suppliers = new HashMap<>();
        Map<Long, Set<String>> dimensionCodes = new HashMap<>();
        for (FundTransactionDimensionPersistenceRow dimension : dimensions) {
            if (dimension == null) throw invalidPersistence();
            dimension.checked();
            if (!byId.containsKey(dimension.transactionId())
                || !dimensionCodes.computeIfAbsent(dimension.transactionId(), ignored -> new HashSet<>())
                    .add(dimension.dimensionCode())) throw invalidPersistence();
            if ("SUPPLIER".equals(dimension.dimensionCode())) {
                suppliers.put(dimension.transactionId(), dimension.valueCode());
            }
        }
        return transactions.stream()
            .map(transaction -> transaction.toTransaction(tenantCode, suppliers.get(transaction.id())))
            .toList();
    }

    private static IllegalArgumentException invalidPersistence() {
        return new IllegalArgumentException("企业资金流水与维度存储事实不符合身份或完整性约束");
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public FundTransactionResponse createTransaction(FundTransactionRequest request) {
        try (FundBusinessScope scope = writableFundScope(request.tenantCode(), FundBusinessAction.FLOW_MANAGE)) {
            guard(request.tenantCode());
            return createTransaction(scope, request);
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public FundTransactionImportResult importTransactions(FundTransactionImportRequest request) {
        var route = tableRoutes == null ? null : tableRoutes.currentExclusiveWrite();
        try (FundBusinessScope scope = tableRoutes == null ? null
            : tableRoutes.currentFundBusiness(route, FundBusinessAction.FLOW_IMPORT)) {
            if (scope != null && !scope.getTenantCode().equals(request.tenantCode())) {
                throw new BusinessException(4404, "不能访问其他企业的资金流水", HttpStatus.FORBIDDEN);
            }
            guard(request.tenantCode());
            for (FundTransactionRequest row : request.rows()) {
                validatePeriod(row);
                if (scope != null && !scope.getTenantCode().equals(row.tenantCode())) {
                    throw new BusinessException(4404, "不能访问其他企业的资金流水", HttpStatus.FORBIDDEN);
                }
                ensurePeriod(scope, row.tenantCode(), row.year(), row.month(), "导入资金流水");
            }
            List<FundTransactionResponse> imported = new java.util.ArrayList<>();
            List<FundTransactionImportError> errors = new java.util.ArrayList<>();
            TenantBusinessAuditWriter.Context batchAudit = null;
            for (int index = 0; index < request.rows().size(); index++) {
                FundTransactionRequest row = request.rows().get(index);
                FundTransaction transaction;
                try {
                    String businessType = normalizeBusinessType(row.businessType());
                    if (!"\u4ed8\u6b3e".equals(businessType) && !value(row.supplierValueCode()).isBlank()) {
                        throw badRequest(4728, "\u5bfc\u5165\u65f6\u4f9b\u5e94\u5546\u7ef4\u5ea6\u4ec5\u4ed8\u6b3e\u53ef\u586b");
                    }
                    transaction = prepareNewTransaction(scope, row);
                } catch (BusinessException exception) {
                    errors.add(new FundTransactionImportError(index + 2, exception.getMessage()));
                    continue;
                }
                if (batchAudit == null) batchAudit = beginFundAudit(scope, "批量导入资金流水", "资金流水导入", request.tenantCode());
                imported.add(persistNewTransaction(scope, transaction, row.supplierValueCode() != null));
            }
            if (scope == null) {
                audit("批量导入资金流水", request.tenantCode(), "资金流水导入", request.tenantCode(), "-", "-");
            } else if (batchAudit != null) {
                var audit = batchAudit;
                var snapshot = AUDIT_JSON.createObjectNode().put("requestedCount", request.rows().size())
                    .put("importedCount", imported.size()).put("rejectedCount", errors.size());
                var transactionNos = snapshot.putArray("transactionNos");
                imported.forEach(row -> transactionNos.add(row.transactionNo()));
                String after = snapshot.toString();
                reserveFundAuditAtCommit().prepare(() -> audit.appendSuccess("{}", after));
            }
            return new FundTransactionImportResult(imported.size(), errors.size(), List.copyOf(errors), List.copyOf(imported));
        }
    }

    FundTransactionResponse createTransaction(FundBusinessScope scope, FundTransactionRequest request) {
        return persistNewTransaction(scope, prepareNewTransaction(scope, request), request.supplierValueCode() != null);
    }

    private FundTransaction prepareNewTransaction(FundBusinessScope scope, FundTransactionRequest request) {
        if (scope != null && !scope.getTenantCode().equals(request.tenantCode())) {
            throw new BusinessException(4404, "\u4e0d\u80fd\u8bbf\u95ee\u5176\u4ed6\u4f01\u4e1a\u7684\u8d44\u91d1\u6d41\u6c34", HttpStatus.FORBIDDEN);
        }
        guard(request.tenantCode());
        validatePeriod(request);
        ensurePeriod(scope, request.tenantCode(), request.year(), request.month(), "\u65b0\u589e\u8d44\u91d1\u6d41\u6c34");
        String businessType = normalizeBusinessType(request.businessType());
        return switch (businessType) {
            case "\u6536\u6b3e", "\u4ed8\u6b3e" -> createReceiptOrPayment(scope, request, businessType);
            case "\u5185\u90e8\u8f6c\u8d26" -> createInternalTransfer(scope, request);
            default -> throw badRequest(4720, "\u4e1a\u52a1\u7c7b\u578b\u4e0d\u6b63\u786e");
        };
    }

    private FundTransactionResponse persistNewTransaction(FundBusinessScope scope, FundTransaction transaction, boolean supplierSpecified) {
        var pending = scope == null ? null : reserveFundAuditAtCommit();
        FundTransaction saved = saveTransaction(scope, transaction, true, supplierSpecified);
        if (pending == null) {
            audit(TRANSACTION_CREATED_ACTION, transaction.tenantCode(), TRANSACTION_TARGET_TYPE, saved.transactionNo(), "-", saved);
        } else {
            var written = requireTransactionReadback(scope, saved, false);
            var proof = new TransactionAuditProof(scope, written, true);
            var audit = beginFundAudit(scope, TRANSACTION_CREATED_ACTION, TRANSACTION_TARGET_TYPE, written.transactionNo());
            pending.prepare(() -> audit.appendFundTransactionChange(proof));
        }
        return FundTransactionResponse.from(saved);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<FundTransactionResponse> exportTransactions(
        String tenantCode,
        int year,
        Integer month,
        String accountCode,
        String direction,
        String settlementMethodCode,
        String keyword
    ) {
        List<FundTransactionResponse> rows = filterTransactions(tenantCode, year, month, month, null, null,
            accountCode, direction, settlementMethodCode, keyword, FundBusinessAction.FLOW_EXPORT);
        audit("导出资金流水", tenantCode, "资金流水导出", tenantCode,
            "年度：" + year, "导出数量：" + rows.size());
        return rows;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<FundTransactionResponse> exportTransactions(
        String tenantCode,
        int year,
        Integer startMonth,
        Integer endMonth,
        BigDecimal minAmount,
        BigDecimal maxAmount,
        String accountCode,
        String direction,
        String settlementMethodCode,
        String keyword
    ) {
        List<FundTransactionResponse> rows = filterTransactions(tenantCode, year, startMonth, endMonth,
            minAmount, maxAmount, accountCode, direction, settlementMethodCode, keyword,
            FundBusinessAction.FLOW_EXPORT);
        audit("导出资金流水", tenantCode, "资金流水导出", tenantCode,
            "年度：" + year + "；期间：" + valueOf(startMonth) + "-" + valueOf(endMonth),
            "导出数量：" + rows.size());
        return rows;
    }

    private String valueOf(Integer value) {
        return value == null ? "全部" : String.valueOf(value);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public FundTransactionResponse updateTransaction(String transactionNo, FundTransactionRequest request) {
        try (FundBusinessScope scope = writableFundScope(request.tenantCode(), FundBusinessAction.FLOW_MANAGE)) {
            guard(request.tenantCode());
            return updateTransaction(scope, transactionNo, request);
        }
    }

    private FundTransactionResponse updateTransaction(FundBusinessScope scope, String transactionNo,
        FundTransactionRequest request) {
        FundTransaction current = requireTransaction(request.tenantCode(), transactionNo, scope, true);
        ensureNotGenerated(current);
        validatePeriod(request);
        ensurePeriod(scope, request.tenantCode(), request.year(), request.month(), "\u7f16\u8f91\u8d44\u91d1\u6d41\u6c34");
        String businessType = normalizeBusinessType(request.businessType());
        FundTransaction transaction = switch (businessType) {
            case "\u6536\u6b3e", "\u4ed8\u6b3e" -> createReceiptOrPayment(scope, request, businessType, current.transactionId(), current.transactionNo(), current.createdAt(), current.supplierValueCode());
            case "\u5185\u90e8\u8f6c\u8d26" -> createInternalTransfer(scope, request, current.transactionId(), current.transactionNo(), current.createdAt(), current.supplierValueCode());
            default -> throw badRequest(4720, "\u4e1a\u52a1\u7c7b\u578b\u4e0d\u6b63\u786e");
        };
        if (scope != null && sameTransactionValues(current, transaction, true)) return FundTransactionResponse.from(current);
        var pending = beginFundAudit(scope, "编辑资金流水", "资金流水", transactionNo);
        FundTransaction saved = saveTransaction(scope, transaction, false, request.supplierValueCode() != null);
        if (pending == null) audit("编辑资金流水", request.tenantCode(), "资金流水", transactionNo, current, saved);
        else {
            saved = requireTransactionReadback(scope, saved, true);
            pending.appendSuccess(transactionAuditSnapshot(current, null), transactionAuditSnapshot(saved, null));
        }
        return FundTransactionResponse.from(saved);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public FundTransactionResponse updateLinkedTransaction(String transactionNo, FundTransactionRequest request) {
        try (FundBusinessScope scope = writableFundScope(request.tenantCode(), FundBusinessAction.FLOW_MANAGE)) {
        guard(request.tenantCode());
        FundTransaction current = requireTransaction(request.tenantCode(), transactionNo, scope, true);
        if (!generated(current)) return updateTransaction(scope, transactionNo, request);
        if (!current.businessType().equals(normalizeBusinessType(request.businessType()))) {
            throw badRequest(4750, "已关联凭证的资金流水不能变更业务类型，请按原业务类型修正");
        }
        if (linkService == null) throw badRequest(4751, "资金流水凭证联动服务不可用");
        BusinessVoucherLink link = (scope == null
            ? linkService.find(request.tenantCode(), "资金管理-" + current.businessType(),
                current.transactionId(), "FUND_POSTING")
            : linkService.find(scope, "资金管理-" + current.businessType(),
                current.transactionId(), "FUND_POSTING"))
            .orElseThrow(() -> badRequest(4752, "未找到资金流水关联凭证"));
        String voucherStatus = scope == null ? voucherService.detail(link.voucherId()).status()
            : voucherService.findFundBusinessVoucherStatus(scope, link.voucherId()).status;
        if ("已记账".equals(voucherStatus)) {
            throw badRequest(4753, "关联凭证已记账，请先在凭证管理中按反记账或冲销流程处理");
        }
        if (!List.of("草稿", "已审核").contains(voucherStatus)) {
            throw badRequest(4754, "当前关联凭证状态不允许修改资金流水：" + voucherStatus);
        }
        validatePeriod(request);
        ensurePeriod(scope, request.tenantCode(), request.year(), request.month(), "修改关联凭证的资金流水");
        FundTransaction changed = switch (current.businessType()) {
            case "收款", "付款" -> createReceiptOrPayment(scope, request, current.businessType(), current.transactionId(), current.transactionNo(), current.createdAt(), current.supplierValueCode());
            case "内部转账" -> createInternalTransfer(scope, request, current.transactionId(), current.transactionNo(), current.createdAt(), current.supplierValueCode());
            default -> throw badRequest(4720, "业务类型不正确");
        };
        FundTransaction updated = copyVoucherLink(changed, current);
        if (scope != null && sameTransactionValues(current, updated, true)) return FundTransactionResponse.from(current);
        var pending = beginFundAudit(scope, "修改已关联凭证的资金流水", "资金流水", transactionNo);
        FundTransaction saved = saveTransaction(scope, updated, false,
            request.supplierValueCode() != null);
        if (scope == null) {
            linkService.markBusinessChanged(request.tenantCode(), "资金管理-" + current.businessType(),
                current.transactionId(), "FUND_POSTING");
        } else {
            linkService.markBusinessChanged(scope, "资金管理-" + current.businessType(),
                current.transactionId(), "FUND_POSTING");
        }
        if (pending == null) audit("修改已关联凭证的资金流水", request.tenantCode(), "资金流水", transactionNo, current, saved);
        else {
            saved = requireTransactionReadback(scope, saved, true);
            var writtenLink = linkService.find(scope, "资金管理-" + current.businessType(), current.transactionId(), "FUND_POSTING").orElse(null);
            if (writtenLink == null || writtenLink.linkId() != link.linkId() || writtenLink.voucherId() != link.voucherId()
                || writtenLink.businessRevision() <= link.businessRevision() || !"DIFFERENT".equals(writtenLink.differenceStatus())) {
                throw new TenantLifecycleFenceException("资金流水关联凭证写入读回不一致");
            }
            pending.appendSuccess(transactionAuditSnapshot(current, link), transactionAuditSnapshot(saved, writtenLink));
        }
        return FundTransactionResponse.from(saved);
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void deleteTransaction(String tenantCode, String transactionNo) {
        try (FundBusinessScope scope = writableFundScope(tenantCode, FundBusinessAction.FLOW_MANAGE)) {
            guard(tenantCode);
            FundTransaction current = requireTransaction(tenantCode, transactionNo, scope, true);
            ensureNotGenerated(current);
            ensurePeriod(scope, tenantCode, current.year(), current.month(), TRANSACTION_DELETED_ACTION);
            var pending = beginFundAudit(scope, TRANSACTION_DELETED_ACTION, TRANSACTION_TARGET_TYPE, transactionNo);
            if (scope == null) {
                repository.deleteTransaction(tenantCode, transactionNo);
                audit(TRANSACTION_DELETED_ACTION, tenantCode, TRANSACTION_TARGET_TYPE, transactionNo, current, "-");
                return;
            }
            var dimensions = transactionDimensionMapper.findDimensions(scope, current.transactionId());
            if (transactionDimensionMapper.deleteAll(scope, current.transactionId()) != dimensions.size()) {
                throw new TenantLifecycleFenceException("资金流水维度实际删除数量不一致");
            }
            if (transactionMapper.delete(scope, current.transactionId(), transactionNo) != 1) {
                throw new BusinessException(4733, "\u8d44\u91d1\u6d41\u6c34\u4e0d\u5b58\u5728", HttpStatus.NOT_FOUND);
            }
            if (findTransaction(scope, tenantCode, transactionNo).isPresent()
                || !transactionDimensionMapper.findDimensions(scope, current.transactionId()).isEmpty()) {
                throw new TenantLifecycleFenceException("资金流水或维度删除读回不一致");
            }
            pending.appendFundTransactionChange(new TransactionAuditProof(scope, current, false));
        }
    }

    private FundTransaction createReceiptOrPayment(FundBusinessScope scope, FundTransactionRequest request, String businessType) {
        return createReceiptOrPayment(scope, request, businessType, 0L, "", null, "");
    }

    private FundTransaction createReceiptOrPayment(
        FundBusinessScope scope,
        FundTransactionRequest request,
        String businessType,
        long transactionId,
        String transactionNo,
        LocalDateTime createdAt,
        String supplierValueCodeWhenOmitted
    ) {
        if (value(request.accountCode()).isBlank() || !value(request.fromAccountCode()).isBlank() || !value(request.toAccountCode()).isBlank()) {
            throw badRequest(4721, "\u6536\u6b3e\u548c\u4ed8\u6b3e\u53ea\u80fd\u9009\u62e9\u4e00\u4e2a\u8d44\u91d1\u8d26\u6237");
        }
        if (value(request.settlementMethodCode()).isBlank()) {
            throw badRequest(4722, "\u6536\u6b3e\u548c\u4ed8\u6b3e\u5fc5\u987b\u9009\u62e9\u7ed3\u7b97\u65b9\u5f0f");
        }
        FundAccount account = enabledAccount(scope, request.tenantCode(), request.accountCode());
        SettlementMethod method = enabledMethod(scope, request.tenantCode(), request.settlementMethodCode());
        if ("CASH".equals(method.methodCode()) && !"CASH".equals(account.accountType())) {
            throw badRequest(4723, "\u73b0\u91d1\u7ed3\u7b97\u5fc5\u987b\u9009\u62e9\u73b0\u91d1\u8d26\u6237");
        }
        if (!"CASH".equals(method.methodCode()) && !"BANK".equals(account.accountType())) {
            throw badRequest(4724, "银行类结算必须选择银行账户");
        }
        return baseTransaction(
            scope,
            request,
            businessType,
            account.accountCode(),
            account.accountName(),
            "",
            "",
            "",
            "",
            method.methodCode(),
            method.methodName(),
            transactionId,
            transactionNo,
            createdAt,
            supplierValueCodeWhenOmitted
        );
    }

    private FundTransaction createInternalTransfer(FundBusinessScope scope, FundTransactionRequest request) {
        return createInternalTransfer(scope, request, 0L, "", null, "");
    }

    private FundTransaction createInternalTransfer(
        FundBusinessScope scope,
        FundTransactionRequest request,
        long transactionId,
        String transactionNo,
        LocalDateTime createdAt,
        String supplierValueCodeWhenOmitted
    ) {
        if (!value(request.accountCode()).isBlank() || !value(request.settlementMethodCode()).isBlank()) {
            throw badRequest(4725, "\u5185\u90e8\u8f6c\u8d26\u4e0d\u586b\u5199\u8d44\u91d1\u8d26\u6237\u548c\u7ed3\u7b97\u65b9\u5f0f");
        }
        if (value(request.fromAccountCode()).isBlank() || value(request.toAccountCode()).isBlank()) {
            throw badRequest(4726, "\u5185\u90e8\u8f6c\u8d26\u5fc5\u987b\u9009\u62e9\u8f6c\u51fa\u8d26\u6237\u548c\u8f6c\u5165\u8d26\u6237");
        }
        if (request.fromAccountCode().equals(request.toAccountCode())) {
            throw badRequest(4727, "\u8f6c\u51fa\u8d26\u6237\u548c\u8f6c\u5165\u8d26\u6237\u4e0d\u80fd\u76f8\u540c");
        }
        FundAccount from = enabledAccount(scope, request.tenantCode(), request.fromAccountCode());
        FundAccount to = enabledAccount(scope, request.tenantCode(), request.toAccountCode());
        if (!value(request.counterparty()).isBlank()) {
            throw badRequest(4728, "\u5185\u90e8\u8f6c\u8d26\u4e0d\u586b\u5199\u4ea4\u6613\u5bf9\u65b9");
        }
        return baseTransaction(
            scope,
            request,
            "\u5185\u90e8\u8f6c\u8d26",
            "",
            "",
            from.accountCode(),
            from.accountName(),
            to.accountCode(),
            to.accountName(),
            "",
            "",
            transactionId,
            transactionNo,
            createdAt,
            supplierValueCodeWhenOmitted
        );
    }

    private FundTransaction baseTransaction(
        FundBusinessScope scope,
        FundTransactionRequest request,
        String businessType,
        String accountCode,
        String accountName,
        String fromAccountCode,
        String fromAccountName,
        String toAccountCode,
        String toAccountName,
        String settlementMethodCode,
        String settlementMethodName,
        long transactionId,
        String transactionNo,
        LocalDateTime createdAt,
        String supplierValueCodeWhenOmitted
    ) {
        LocalDateTime now = LocalDateTime.now();
        return new FundTransaction(
            transactionId,
            request.tenantCode(),
            value(transactionNo).isBlank()
                ? (scope == null ? nextTransactionNo(request.year(), request.month()) : "")
                : transactionNo,
            request.year(),
            request.month(),
            request.transactionDate(),
            businessType,
            accountCode,
            accountName,
            fromAccountCode,
            fromAccountName,
            toAccountCode,
            toAccountName,
            settlementMethodCode,
            settlementMethodName,
            request.amount(),
            value(request.settlementNo()),
            request.summary().trim(),
            value(request.counterparty()),
            request.supplierValueCode() == null ? supplierValueCodeWhenOmitted : value(request.supplierValueCode()),
            value(request.remark()),
            "",
            "\u672a\u751f\u6210\u51ed\u8bc1",
            createdAt == null ? now : createdAt,
            now
        );
    }

    private FundTransaction copyVoucherLink(FundTransaction changed, FundTransaction current) {
        return new FundTransaction(
            changed.transactionId(), changed.tenantCode(), changed.transactionNo(), changed.year(), changed.month(),
            changed.transactionDate(), changed.businessType(), changed.accountCode(), changed.accountName(),
            changed.fromAccountCode(), changed.fromAccountName(), changed.toAccountCode(), changed.toAccountName(),
            changed.settlementMethodCode(), changed.settlementMethodName(), changed.amount(), changed.settlementNo(),
            changed.summary(), changed.counterparty(), changed.supplierValueCode(), changed.remark(), current.voucherNo(),
            current.status(), changed.createdAt(), changed.updatedAt()
        );
    }

    private boolean generated(FundTransaction transaction) {
        return !value(transaction.voucherNo()).isBlank();
    }

    private String nextTransactionNo(int year, int month) {
        return transactionNo(year, month, repository.nextTransactionId());
    }

    private String transactionNo(int year, int month, long transactionId) {
        if (transactionId <= 0) throw new IllegalArgumentException("企业资金流水自增编号无效");
        return "FTR-" + year + String.format(Locale.ROOT, "%02d", month) + "-"
            + String.format(Locale.ROOT, "%04d", transactionId);
    }

    private void validatePeriod(FundTransactionRequest request) {
        YearMonth period = YearMonth.of(request.year(), request.month());
        LocalDate date = request.transactionDate();
        if (date.isBefore(period.atDay(1)) || date.isAfter(period.atEndOfMonth())) {
            throw badRequest(4729, "\u4ea4\u6613\u65e5\u671f\u5fc5\u987b\u5728\u6240\u5c5e\u4f1a\u8ba1\u671f\u95f4\u5185");
        }
        if (date.isAfter(LocalDate.now())) {
            throw badRequest(4730, "\u4ea4\u6613\u65e5\u671f\u4e0d\u80fd\u665a\u4e8e\u5f53\u524d\u65e5\u671f");
        }
    }

    private void ensurePeriod(FundBusinessScope scope, String tenantCode, int year, int month, String action) {
        if (scope == null) periodService.ensureAccountingMutationAllowed(tenantCode, year, month, action);
        else periodService.ensureAccountingMutationAllowed(scope, year, month, action);
    }

    private String normalizeBusinessType(String businessType) {
        String normalized = value(businessType);
        if (!List.of("\u6536\u6b3e", "\u4ed8\u6b3e", "\u5185\u90e8\u8f6c\u8d26").contains(normalized)) {
            throw badRequest(4720, "\u4e1a\u52a1\u7c7b\u578b\u4e0d\u6b63\u786e");
        }
        return normalized;
    }

    private FundAccount enabledAccount(FundBusinessScope scope, String tenantCode, String accountCode) {
        FundAccount account = requireAccount(tenantCode, accountCode, scope);
        if (!account.enabled()) {
            throw badRequest(4731, "\u8d44\u91d1\u8d26\u6237\u5df2\u505c\u7528");
        }
        return account;
    }

    SettlementMethod enabledMethod(FundBusinessScope scope, String tenantCode, String methodCode) {
        SettlementMethod method = requireMethod(tenantCode, methodCode, scope);
        if (!method.enabled()) {
            throw badRequest(4732, "\u7ed3\u7b97\u65b9\u5f0f\u5df2\u505c\u7528");
        }
        return method;
    }

    private AccountingSubjectResponse validateAccountRequest(
        FundAccountRequest request, String bankAccountNo, int year, String currentAccountCode, FundBusinessScope scope
    ) {
        String accountType = normalizeAccountType(request.accountType());
        if ("BANK".equals(accountType) && (value(request.bankName()).isBlank()
            || currentAccountCode == null && value(bankAccountNo).isBlank())) {
            throw badRequest(4704, "\u94f6\u884c\u8d26\u6237\u5fc5\u987b\u586b\u5199\u5f00\u6237\u94f6\u884c\u548c\u8d26\u53f7");
        }
        AccountingSubjectResponse subject = scope == null
            ? subjectService.find(request.tenantCode(), year, request.subjectCode())
            : subjectService.findForFundBusiness(scope, year, request.subjectCode());
        if (!subject.enabled() || !subject.leaf()) {
            throw badRequest(4705, "\u5173\u8054\u79d1\u76ee\u5fc5\u987b\u4e3a\u542f\u7528\u7684\u672b\u7ea7\u79d1\u76ee");
        }
        if ("BANK".equals(accountType) && !subject.subjectCode().startsWith("1002")) {
            throw badRequest(4706, "\u94f6\u884c\u8d26\u6237\u53ea\u80fd\u5173\u8054\u94f6\u884c\u5b58\u6b3e\u672b\u7ea7\u79d1\u76ee");
        }
        if ("CASH".equals(accountType) && !subject.subjectCode().startsWith("1001")) {
            throw badRequest(4707, "\u73b0\u91d1\u8d26\u6237\u53ea\u80fd\u5173\u8054\u5e93\u5b58\u73b0\u91d1\u672b\u7ea7\u79d1\u76ee");
        }
        List<FundAccount> accounts = findAccounts(request.tenantCode(), scope);
        boolean duplicateSubject = accounts.stream()
            .anyMatch(account -> account.subjectCode().equals(subject.subjectCode())
                && (currentAccountCode == null || !account.accountCode().equals(currentAccountCode)));
        if (duplicateSubject) {
            throw badRequest(4708, "\u8be5\u79d1\u76ee\u5df2\u88ab\u5176\u4ed6\u8d44\u91d1\u8d26\u6237\u5173\u8054");
        }
        boolean duplicateBankNo = scope == null && "BANK".equals(accountType) && accounts.stream()
            .anyMatch(account -> Objects.equals(account.bankAccountNo(), bankAccountNo)
                && (currentAccountCode == null || !account.accountCode().equals(currentAccountCode)));
        if (duplicateBankNo) {
            throw badRequest(4709, "\u94f6\u884c\u8d26\u53f7\u5df2\u5b58\u5728");
        }
        return subject;
    }

    private FundAccount withBalance(FundAccount account, int year, FundBusinessScope scope) {
        BigDecimal balance = scope == null
            ? voucherService.postedBalance(account.tenantCode(), year, account.subjectCode())
            : voucherService.postedBalanceForFundBusiness(scope, year, account.subjectCode());
        return new FundAccount(
            account.accountId(), account.tenantCode(), account.accountCode(), account.accountName(), account.accountType(),
            account.subjectCode(), account.subjectName(), account.bankName(), account.bankAccountNo(), account.branchInfo(), account.currencyCode(),
            account.enabled(), balance, account.createdAt(), account.updatedAt(), account.revision()
        );
    }

    private SettlementMethod saveSettlementMethod(SettlementMethod method, FundBusinessScope scope) {
        if (settlementMethodMapper == null) throw new IllegalStateException("\u4f01\u4e1a\u7ed3\u7b97\u65b9\u5f0f\u56fa\u5b9aMapper\u672a\u88c5\u914d");
        return settlementMethodMapper.save(scope, SettlementMethodPersistenceRow.fromMethod(method))
            .toMethod(scope.getTenantCode());
    }

    private java.util.Optional<SettlementMethod> findMethod(String tenantCode, String methodCode, FundBusinessScope scope) {
        if (scope == null) return repository.findMethod(tenantCode, methodCode);
        if (settlementMethodMapper == null) throw new IllegalStateException("\u4f01\u4e1a\u7ed3\u7b97\u65b9\u5f0f\u56fa\u5b9aMapper\u672a\u88c5\u914d");
        return settlementMethodMapper.findMethod(scope, methodCode).map(row -> row.toMethod(tenantCode));
    }

    private SettlementMethod requireMethod(String tenantCode, String methodCode, FundBusinessScope scope) {
        return findMethod(tenantCode, methodCode, scope)
            .orElseThrow(() -> new BusinessException(4713, "\u7ed3\u7b97\u65b9\u5f0f\u4e0d\u5b58\u5728", HttpStatus.NOT_FOUND));
    }

    private void validateSettlementMethodInput(String methodCode, String methodName) {
        if (methodCode.isBlank() || methodName.isBlank()) {
            throw badRequest(400101, "结算编码和名称不能为空");
        }
        try {
            SettlementMethodPersistenceRow.encodeMethodCode(methodCode);
            FundCodeBytes.text(methodName, 0);
        } catch (IllegalArgumentException invalid) {
            throw badRequest(400101, "结算编码或名称超出有效字符或容量范围");
        }
    }

    private void validateSettlementMethodCode(String methodCode, String requestedCode) {
        if (!methodCode.equals(requestedCode)) {
            throw badRequest(4712, "\u7ed3\u7b97\u7f16\u7801\u4e0d\u80fd\u5728\u7f16\u8f91\u65f6\u4fee\u6539");
        }
    }

    private FundAccount requireAccount(String tenantCode, String accountCode) {
        return requireAccount(tenantCode, accountCode, null);
    }

    private FundAccount requireAccount(String tenantCode, String accountCode, FundBusinessScope scope) {
        return findAccount(tenantCode, accountCode, scope)
            .orElseThrow(() -> new BusinessException(4710, "\u8d44\u91d1\u8d26\u6237\u4e0d\u5b58\u5728", HttpStatus.NOT_FOUND));
    }

    private List<FundAccount> findAccounts(String tenantCode, FundBusinessScope scope) {
        if (scope == null) return repository.findAccounts(tenantCode);
        if (accountMapper == null) throw new IllegalStateException("\u8d44\u91d1\u8d26\u6237\u56fa\u5b9aMapper\u672a\u88c5\u914d");
        String routedTenantCode = scope.getTenantCode();
        return accountMapper.findAccounts(scope).stream().map(row -> row.toAccount(routedTenantCode, null)).toList();
    }

    java.util.Optional<FundAccount> findAccount(String tenantCode, String accountCode, FundBusinessScope scope) {
        if (scope == null) return repository.findAccount(tenantCode, accountCode);
        if (accountMapper == null) throw new IllegalStateException("\u8d44\u91d1\u8d26\u6237\u56fa\u5b9aMapper\u672a\u88c5\u914d");
        String routedTenantCode = scope.getTenantCode();
        return accountMapper.findAccount(scope, accountCode).map(row -> row.toAccount(routedTenantCode, null));
    }

    private void requireBankCreation(FundBusinessScope scope, String accountNo) {
        if (scope == null || bankNumbers == null) throw bankAccountStorageUnavailable();
        if (accountNo == null || accountNo.isBlank()) throw badRequest(4704, "银行账户必须填写账号");
        try { java.util.Arrays.fill(FundCodeBytes.encode(accountNo, 256), (byte) 0); }
        catch (IllegalArgumentException invalid) { throw FundMasterCommand.invalid("银行账号超过字节容量或编码无效"); }
        bankNumbers.requireWritable(scope);
    }

    private FundAccount saveBankAccount(FundBusinessScope scope, FundAccount account, String accountNo) {
        FundAccountPersistenceRow row = accountMapper.allocateBankAccount(scope, FundAccountPersistenceRow.fromAccount(account));
        bankNumbers.initialize(scope, row.id(), accountNo);
        return row.toAccount(scope.getTenantCode(), null);
    }

    private FundAccount saveAccount(FundBusinessScope scope, FundAccount account) {
        if (scope == null) {
            if (!value(account.bankAccountNo()).isBlank()) throw bankAccountStorageUnavailable();
            return repository.saveAccount(account);
        }
        if (accountMapper == null) throw new IllegalStateException("\u8d44\u91d1\u8d26\u6237\u56fa\u5b9aMapper\u672a\u88c5\u914d");
        return accountMapper.save(scope, FundAccountPersistenceRow.fromAccount(account)).toAccount(scope.getTenantCode(), null);
    }

    private FundAccount requireAccountReadback(FundBusinessScope scope, FundAccount expected) {
        var written = findAccount(expected.tenantCode(), expected.accountCode(), scope).orElse(null);
        if (written == null || expected.accountId() != written.accountId() || expected.revision() != written.revision()
            || !sameAccountValues(expected, written) || !Objects.equals(expected.createdAt(), written.createdAt())
            || !Objects.equals(expected.updatedAt(), written.updatedAt())
            || !Objects.equals(expected.currentBalance(), written.currentBalance())) {
            throw new TenantLifecycleFenceException("资金账户写入读回不一致");
        }
        return written;
    }

    private static boolean sameAccountValues(FundAccount before, FundAccount after) {
        return before.tenantCode().equals(after.tenantCode()) && before.accountCode().equals(after.accountCode())
            && Objects.equals(before.accountName(), after.accountName()) && Objects.equals(before.accountType(), after.accountType())
            && Objects.equals(before.subjectCode(), after.subjectCode()) && Objects.equals(before.subjectName(), after.subjectName())
            && Objects.equals(before.currencyCode(), after.currencyCode()) && before.enabled() == after.enabled()
            && sameBankDetails(before, after);
    }

    private static boolean sameBankDetails(FundAccount before, FundAccount after) {
        return Objects.equals(before.bankName(), after.bankName()) && Objects.equals(before.bankAccountNo(), after.bankAccountNo())
            && Objects.equals(before.branchInfo(), after.branchInfo());
    }

    private SettlementMethod requireSettlementReadback(FundBusinessScope scope, SettlementMethod expected) {
        var written = findMethod(expected.tenantCode(), expected.methodCode(), scope).orElse(null);
        if (written == null || expected.methodId() != written.methodId() || !expected.tenantCode().equals(written.tenantCode())
            || !expected.methodCode().equals(written.methodCode()) || !Objects.equals(expected.methodName(), written.methodName())
            || expected.systemPreset() != written.systemPreset() || expected.enabled() != written.enabled()
            || expected.revision() != written.revision()
            || !Objects.equals(expected.createdAt(), written.createdAt())
            || !Objects.equals(expected.updatedAt(), written.updatedAt())) {
            throw new TenantLifecycleFenceException("结算方式写入读回不一致");
        }
        return written;
    }

    private boolean accountHasTransactions(String tenantCode, String accountCode, FundBusinessScope scope) {
        if (scope == null) return repository.accountHasTransactions(tenantCode, accountCode);
        if (transactionMapper == null) throw new IllegalStateException("\u8d44\u91d1\u6d41\u6c34\u56fa\u5b9aMapper\u672a\u88c5\u914d");
        return transactionMapper.findTransactions(scope).stream().anyMatch(row ->
            Objects.equals(accountCode, FundCodeBytes.decode(row.accountCodeBytes()))
                || Objects.equals(accountCode, FundCodeBytes.decode(row.fromAccountCodeBytes()))
                || Objects.equals(accountCode, FundCodeBytes.decode(row.toAccountCodeBytes())));
    }

    Optional<FundTransaction> findTransaction(FundBusinessScope scope, String tenantCode, String transactionNo) {
        return findTransaction(scope, tenantCode, transactionNo, false);
    }

    Optional<FundTransaction> findTransactionWithDimensions(FundBusinessScope scope, String tenantCode, String transactionNo) {
        return findTransaction(scope, tenantCode, transactionNo, true);
    }

    private Optional<FundTransaction> findTransaction(FundBusinessScope scope, String tenantCode, String transactionNo,
        boolean withDimensions) {
        if (scope == null) return repository.findTransaction(tenantCode, transactionNo);
        if (!tenantCode.equals(scope.getTenantCode())) throw new IllegalArgumentException("企业资金流水scope身份不匹配");
        if (transactionMapper == null) throw new IllegalStateException("企业资金流水固定Mapper未装配");
        return transactionMapper.findTransaction(scope, transactionNo).map(row -> {
            if (!withDimensions) return row.toTransaction(scope.getTenantCode(), null);
            if (transactionDimensionMapper == null) throw new IllegalStateException("企业资金流水维度固定Mapper未装配");
            return projectTransactions(scope.getTenantCode(), List.of(row),
                transactionDimensionMapper.findDimensions(scope, row.id())).get(0);
        });
    }

    private FundTransaction requireTransactionReadback(FundBusinessScope scope, FundTransaction expected, boolean withDimensions) {
        var written = findTransaction(scope, expected.tenantCode(), expected.transactionNo(), withDimensions).orElse(null);
        if (written == null || written.transactionId() != expected.transactionId()
            || !sameTransactionValues(expected, written, withDimensions)) {
            throw new TenantLifecycleFenceException("资金流水写入读回不一致");
        }
        return written;
    }

    private boolean sameTransactionValues(FundTransaction left, FundTransaction right, boolean withDimensions) {
        boolean sameAmount = left.amount() == null ? right.amount() == null
            : right.amount() != null && left.amount().compareTo(right.amount()) == 0;
        return left.tenantCode().equals(right.tenantCode()) && left.transactionNo().equals(right.transactionNo())
            && left.year() == right.year() && left.month() == right.month() && sameAmount
            && Objects.equals(left.transactionDate(), right.transactionDate()) && Objects.equals(left.businessType(), right.businessType())
            && Objects.equals(left.accountCode(), right.accountCode()) && Objects.equals(left.accountName(), right.accountName())
            && Objects.equals(left.fromAccountCode(), right.fromAccountCode()) && Objects.equals(left.fromAccountName(), right.fromAccountName())
            && Objects.equals(left.toAccountCode(), right.toAccountCode()) && Objects.equals(left.toAccountName(), right.toAccountName())
            && Objects.equals(left.settlementMethodCode(), right.settlementMethodCode())
            && Objects.equals(left.settlementMethodName(), right.settlementMethodName())
            && Objects.equals(left.settlementNo(), right.settlementNo()) && Objects.equals(left.summary(), right.summary())
            && Objects.equals(left.counterparty(), right.counterparty()) && Objects.equals(left.remark(), right.remark())
            && Objects.equals(left.voucherNo(), right.voucherNo()) && Objects.equals(left.status(), right.status())
            && (!withDimensions || value(left.supplierValueCode()).equals(value(right.supplierValueCode())));
    }

    List<FundTransaction> findTransactions(FundBusinessScope scope, String tenantCode) {
        if (scope == null) return repository.findTransactions(tenantCode);
        if (!tenantCode.equals(scope.getTenantCode())) throw new IllegalArgumentException("企业资金流水scope身份不匹配");
        if (transactionMapper == null) throw new IllegalStateException("企业资金流水固定Mapper未装配");
        return transactionMapper.findTransactions(scope).stream()
            .map(row -> row.toTransaction(scope.getTenantCode(), null)).toList();
    }

    List<FundTransaction> findTransactionsForReconciliation(FundBusinessScope scope, String tenantCode,
        int year, int month, String accountCode) {
        if (scope == null) return repository.findTransactions(tenantCode).stream()
            .filter(row -> row.year() == year && row.month() == month)
            .filter(row -> Objects.equals(accountCode, row.accountCode())
                || Objects.equals(accountCode, row.fromAccountCode())
                || Objects.equals(accountCode, row.toAccountCode()))
            .toList();
        if (!tenantCode.equals(scope.getTenantCode())) throw new IllegalArgumentException("企业资金流水scope身份不匹配");
        if (transactionMapper == null) throw new IllegalStateException("企业资金流水固定Mapper未装配");
        return transactionMapper.findTransactionsForReconciliation(scope, year, month, accountCode).stream()
            .map(row -> row.toTransaction(scope.getTenantCode(), null)).toList();
    }

    Optional<FundTransaction> findTransactionForUpdate(FundBusinessScope scope, String tenantCode,
        String transactionNo) {
        if (scope == null) return repository.findTransaction(tenantCode, transactionNo);
        if (!tenantCode.equals(scope.getTenantCode())) throw new IllegalArgumentException("企业资金流水scope身份不匹配");
        if (transactionMapper == null) throw new IllegalStateException("企业资金流水固定Mapper未装配");
        return transactionMapper.findTransactionForUpdate(scope, transactionNo)
            .map(row -> row.toTransaction(scope.getTenantCode(), null));
    }

    List<FundTransaction> findTransactionsWithDimensions(FundBusinessScope scope, String tenantCode) {
        if (scope == null) return repository.findTransactions(tenantCode);
        if (!tenantCode.equals(scope.getTenantCode())) throw new IllegalArgumentException("企业资金流水scope身份不匹配");
        if (transactionMapper == null || transactionDimensionMapper == null) {
            throw new IllegalStateException("企业资金流水固定Mapper未装配");
        }
        return projectTransactions(scope.getTenantCode(), transactionMapper.findTransactions(scope),
            transactionDimensionMapper.findAllDimensions(scope));
    }

    FundTransaction saveTransaction(FundBusinessScope scope, FundTransaction transaction) {
        return saveTransaction(scope, transaction, false, false);
    }

    private FundTransaction saveTransaction(FundBusinessScope scope, FundTransaction transaction,
        boolean create, boolean supplierChanged) {
        if (scope == null) return repository.saveTransaction(transaction);
        if (transactionMapper == null) throw new IllegalStateException("企业资金流水固定Mapper未装配");
        FundTransactionPersistenceRow row = FundTransactionPersistenceRow.fromTransaction(transaction);
        if (create) {
            if (row.id() != null) throw invalidPersistence();
            row = row.withTransactionNo(null);
        }
        FundTransactionPersistenceRow saved = transactionMapper.save(scope, row);
        String supplier = transaction.supplierValueCode();
        if (create) {
            if (!value(supplier).isBlank()) {
                if (transactionDimensionMapper == null) throw new IllegalStateException("企业资金流水维度固定Mapper未装配");
                transactionDimensionMapper.save(scope, FundTransactionDimensionPersistenceRow.supplier(saved.id(), supplier));
            }
        } else if (supplierChanged) {
            if (transactionDimensionMapper == null) throw new IllegalStateException("企业资金流水维度固定Mapper未装配");
            List<FundTransactionDimensionPersistenceRow> dimensions = transactionDimensionMapper.findDimensions(scope, saved.id());
            List<FundTransactionDimensionPersistenceRow> suppliers = dimensions.stream()
                .filter(dimension -> "SUPPLIER".equals(dimension.dimensionCode())).toList();
            if (suppliers.size() > 1) throw invalidPersistence();
            FundTransactionDimensionPersistenceRow current = suppliers.isEmpty() ? null : suppliers.get(0);
            if (value(supplier).isBlank()) {
                if (current != null) transactionDimensionMapper.delete(scope, saved.id(), "SUPPLIER");
                supplier = "";
            } else if (current == null) {
                transactionDimensionMapper.save(scope, FundTransactionDimensionPersistenceRow.supplier(saved.id(), supplier));
            } else if (!supplier.equals(current.valueCode())) {
                transactionDimensionMapper.save(scope, new FundTransactionDimensionPersistenceRow(current.id(),
                    saved.id(), current.dimensionCode(), supplier, current.createTime()));
            }
        }
        return saved.toTransaction(scope.getTenantCode(), supplier);
    }

    private FundBusinessScope writableFundScope(String tenantCode, FundBusinessAction action) {
        if (tableRoutes == null) return null;
        FundBusinessScope scope = tableRoutes.currentFundBusiness(tableRoutes.currentExclusiveWrite(), action);
        if (!tenantCode.equals(scope.getTenantCode())) {
            scope.close();
            throw new BusinessException(4404, "\u4e0d\u80fd\u8bbf\u95ee\u5176\u4ed6\u4f01\u4e1a\u7684\u8d44\u91d1\u8d26\u6237", HttpStatus.FORBIDDEN);
        }
        return scope;
    }

    private SettlementMethod requireMethod(String tenantCode, String methodCode) {
        return repository.findMethod(tenantCode, methodCode)
            .orElseThrow(() -> new BusinessException(4713, "\u7ed3\u7b97\u65b9\u5f0f\u4e0d\u5b58\u5728", HttpStatus.NOT_FOUND));
    }

    private FundTransaction requireTransaction(String tenantCode, String transactionNo, FundBusinessScope scope,
        boolean withDimensions) {
        if (scope == null) {
            return repository.findTransaction(tenantCode, transactionNo)
                .orElseThrow(() -> new BusinessException(4733, "\u8d44\u91d1\u6d41\u6c34\u4e0d\u5b58\u5728", HttpStatus.NOT_FOUND));
        }
        if (!tenantCode.equals(scope.getTenantCode())) {
            throw new BusinessException(4404, "\u4e0d\u80fd\u8bbf\u95ee\u5176\u4ed6\u4f01\u4e1a\u7684\u8d44\u91d1\u6d41\u6c34", HttpStatus.FORBIDDEN);
        }
        return (withDimensions
            ? findTransactionWithDimensions(scope, tenantCode, transactionNo)
            : findTransaction(scope, tenantCode, transactionNo))
            .orElseThrow(() -> new BusinessException(4733, "\u8d44\u91d1\u6d41\u6c34\u4e0d\u5b58\u5728", HttpStatus.NOT_FOUND));
    }

    private void ensureNotGenerated(FundTransaction transaction) {
        if (transaction.voucherNo() != null && !transaction.voucherNo().isBlank()) {
            throw badRequest(4734, "\u5df2\u751f\u6210\u51ed\u8bc1\u7684\u8d44\u91d1\u6d41\u6c34\u4e0d\u80fd\u4fee\u6539\u6216\u5220\u9664");
        }
    }

    private String normalizeAccountType(String accountType) {
        String normalized = value(accountType).toUpperCase();
        if (!"BANK".equals(normalized) && !"CASH".equals(normalized)) {
            throw badRequest(4714, "\u8d26\u6237\u7c7b\u578b\u4e0d\u6b63\u786e");
        }
        return normalized;
    }

    private String currency(String value) {
        return value(value).isBlank() ? "CNY" : value(value).toUpperCase();
    }

    private String value(String value) {
        return value == null ? "" : value.trim();
    }

    private BusinessException badRequest(int code, String message) {
        return new BusinessException(code, message, HttpStatus.BAD_REQUEST);
    }

    private void guard(String tenantCode) {
        if (lifecycleWriteGuard != null) {
            lifecycleWriteGuard.lockForEnabledTenant(tenantCode);
        }
    }

    private void audit(String action, String tenantCode, String targetType, String targetCode, Object before, Object after) {
        if (auditService != null) {
            auditService.record(tenantCode, action, targetType, targetCode, before, after);
        }
    }

    /** 使用新增读回或删除核验的资金账户主键签发一次性审计来源。 */
    public static final class AccountAuditProof {
        private final FundBusinessScope sourceScope;
        private final Thread owner = Thread.currentThread();
        private final AuditEventIdentity sourceIdentity;
        private final String targetCode;
        private final String snapshot;
        private final boolean created;
        private boolean claimed;

        private AccountAuditProof(FundBusinessScope scope, FundAccount written, boolean created) {
            scope.checkCurrentAction();
            if (written.accountId() <= 0 || !scope.getTenantCode().equals(written.tenantCode())) {
                throw new TenantLifecycleFenceException("资金账户写入读回不一致");
            }
            this.sourceScope = scope;
            String namespace = created ? "fund.account-created.v1" : "fund.account-deleted.v1";
            this.sourceIdentity = new AuditEventIdentity(namespace, Long.toString(written.accountId()), null);
            this.targetCode = written.accountCode();
            this.snapshot = accountAuditSnapshot(written, null);
            this.created = created;
        }

        public FundBusinessScope sourceScope() { return sourceScope; }
        public String beforeSnapshot() { return created ? "{}" : snapshot; }
        public String afterSnapshot() { return created ? snapshot : "{}"; }

        public boolean matches(String actionType, String targetType, String targetCode) {
            String expectedAction = created ? ACCOUNT_CREATED_ACTION : ACCOUNT_DELETED_ACTION;
            return expectedAction.equals(actionType) && ACCOUNT_TARGET_TYPE.equals(targetType)
                && this.targetCode.equals(targetCode);
        }

        public AuditEventIdentity claimAuditSource() {
            if (Thread.currentThread() != owner || claimed) {
                throw new TenantLifecycleFenceException("资金账户审计来源无效");
            }
            claimed = true;
            return sourceIdentity;
        }
    }

    /** 由实际新增并读回的企业结算方式签发的一次性审计来源。 */
    public static final class SettlementCreatedAuditProof {
        private final FundBusinessScope sourceScope;
        private final Thread owner = Thread.currentThread();
        private final AuditEventIdentity sourceIdentity;
        private final String targetCode;
        private final String afterSnapshot;
        private boolean claimed;

        private SettlementCreatedAuditProof(FundBusinessScope scope, SettlementMethod written) {
            scope.checkCurrentAction();
            if (written.methodId() <= 0 || !scope.getTenantCode().equals(written.tenantCode())) {
                throw new TenantLifecycleFenceException("结算方式写入读回不一致");
            }
            this.sourceScope = scope;
            this.sourceIdentity = new AuditEventIdentity(
                "fund.settlement-created.v1", Long.toString(written.methodId()), null);
            this.targetCode = written.methodCode();
            this.afterSnapshot = settlementAuditSnapshot(written);
        }

        public FundBusinessScope sourceScope() { return sourceScope; }
        public String afterSnapshot() { return afterSnapshot; }

        public boolean matches(String actionType, String targetType, String targetCode) {
            return SETTLEMENT_CREATED_ACTION.equals(actionType) && SETTLEMENT_TARGET_TYPE.equals(targetType)
                && this.targetCode.equals(targetCode);
        }

        public AuditEventIdentity claimAuditSource() {
            if (Thread.currentThread() != owner || claimed) {
                throw new TenantLifecycleFenceException("结算方式审计来源无效");
            }
            claimed = true;
            return sourceIdentity;
        }
    }

    /** 使用新增读回或删除核验的资金流水主键签发一次性审计来源。 */
    public static final class TransactionAuditProof {
        private final FundBusinessScope sourceScope;
        private final Thread owner = Thread.currentThread();
        private final AuditEventIdentity sourceIdentity;
        private final String targetCode;
        private final String snapshot;
        private final boolean created;
        private boolean claimed;

        private TransactionAuditProof(FundBusinessScope scope, FundTransaction written, boolean created) {
            scope.checkCurrentAction();
            if (written.transactionId() <= 0 || !scope.getTenantCode().equals(written.tenantCode())) {
                throw invalidPersistence();
            }
            this.sourceScope = scope;
            String namespace = created ? "fund.transaction-created.v1" : "fund.transaction-deleted.v1";
            this.sourceIdentity = new AuditEventIdentity(namespace, Long.toString(written.transactionId()), null);
            this.targetCode = written.transactionNo();
            this.snapshot = transactionAuditSnapshot(written, null);
            this.created = created;
        }

        public FundBusinessScope sourceScope() { return sourceScope; }
        public boolean isCreated() { return created; }
        public String beforeSnapshot() { return created ? "{}" : snapshot; }
        public String afterSnapshot() { return created ? snapshot : "{}"; }

        public boolean matches(String actionType, String targetType, String targetCode) {
            String expectedAction = created ? TRANSACTION_CREATED_ACTION : TRANSACTION_DELETED_ACTION;
            return expectedAction.equals(actionType) && TRANSACTION_TARGET_TYPE.equals(targetType)
                && this.targetCode.equals(targetCode);
        }

        public AuditEventIdentity claimAuditSource() {
            // 事务提交前追加审计时，原资金动作作用域已关闭。
            if (Thread.currentThread() != owner || claimed) throw invalidPersistence();
            claimed = true;
            return sourceIdentity;
        }
    }

    static PendingFundAudit reserveFundAuditAtCommit() {
        var pending = new PendingFundAudit();
        TransactionSynchronizationManager.registerSynchronization(pending);
        return pending;
    }

    static final class PendingFundAudit implements TransactionSynchronization {
        private Runnable append;
        private boolean suspended;

        void prepare(Runnable append) {
            if (suspended || this.append != null) throw new IllegalStateException("资金流水审计上下文无效");
            this.append = Objects.requireNonNull(append);
        }

        @Override public int getOrder() { return Ordered.HIGHEST_PRECEDENCE; }
        @Override public void suspend() { suspended = true; }

        @Override public void beforeCommit(boolean readOnly) {
            if (readOnly || suspended || append == null) throw new IllegalStateException("资金流水审计未完成，禁止提交");
            append.run();
        }
    }

    private TenantBusinessAuditWriter.Context beginFundAudit(FundBusinessScope scope, String action, String targetType, String targetCode) {
        if (scope == null) return null;
        if (moduleAudit == null) throw new IllegalStateException("资金企业审计服务未装配");
        return moduleAudit.beginFund(scope, action, targetType, targetCode);
    }

    private static String accountAuditSnapshot(FundAccount account, FundAccount before) {
        var snapshot = AUDIT_JSON.createObjectNode().put("accountId", Long.toString(account.accountId()))
            .put("revision", Long.toString(account.revision()))
            .put("status", Boolean.toString(account.enabled())).put("accountType", account.accountType())
            .put("subjectCode", account.subjectCode()).put("currencyCode", account.currencyCode());
        if (before != null) {
            snapshot.put("accountNameChanged", !Objects.equals(before.accountName(), account.accountName()));
            snapshot.put("bankDetailsChanged", !sameBankDetails(before, account));
        }
        return snapshot.toString();
    }

    private static String settlementAuditSnapshot(SettlementMethod method) {
        return AUDIT_JSON.createObjectNode().put("methodId", Long.toString(method.methodId()))
            .put("revision", Long.toString(method.revision()))
            .put("methodName", method.methodName()).put("status", Boolean.toString(method.enabled()))
            .put("systemPreset", method.systemPreset()).toString();
    }

    private static String transactionAuditSnapshot(FundTransaction transaction, BusinessVoucherLink link) {
        var snapshot = AUDIT_JSON.createObjectNode().put("transactionId", Long.toString(transaction.transactionId()))
            .put("status", transaction.status()).put("businessType", transaction.businessType())
            .put("year", transaction.year()).put("month", transaction.month())
            .put("date", Objects.toString(transaction.transactionDate(), null))
            .put("amount", transaction.amount() == null ? null : transaction.amount().toPlainString());
        if (link != null) {
            snapshot.put("voucherId", Long.toString(link.voucherId())).put("differenceStatus", link.differenceStatus());
        }
        return snapshot.toString();
    }

}


