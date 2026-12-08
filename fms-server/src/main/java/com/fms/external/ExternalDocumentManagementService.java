package com.fms.external;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fms.common.exception.BusinessException;
import com.fms.external.ExternalDocumentAggregateRepository.ExternalDocumentAggregate;
import com.fms.external.ExternalDocumentVersionRepository.ExternalDocumentVersion;
import com.fms.external.ExternalRequestEventRepository.ExternalRequestEvent;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantTableRouteService;

/**
 * Session-authenticated read model for the internal external-document pages.
 *
 * <p>This service deliberately uses the internal repositories instead of the
 * HMAC-facing query principal. The tenant is always taken from the current JWT
 * session and is applied before any relational chain is traversed.</p>
 */
@Service
class ExternalDocumentManagementService {
    private static final String VIEW_PERMISSION = "external:document:view";

    private final com.fms.security.PermissionService permissions;
    private final ExternalDocumentAggregateRepository documents;
    private final ExternalDocumentVersionRepository versions;
    private final ExternalRequestEventRepository events;
    private final ExternalVoucherLinkRepository voucherLinks;
    private final ExternalAttachmentRepository attachments;
    private final ExternalCredentialRepository credentials;
    private final com.fms.voucher.VoucherService voucherService;
    private final ExternalDocumentTypeService documentTypeService;
    private final ExternalDocumentCommandService commandService;
    private final TenantTableRouteService tenantTableRouteService;
    private final ObjectMapper objectMapper;

    ExternalDocumentManagementService(
        com.fms.security.PermissionService permissions,
        ExternalDocumentAggregateRepository documents,
        ExternalDocumentVersionRepository versions,
        ExternalRequestEventRepository events,
        ExternalVoucherLinkRepository voucherLinks,
        ExternalAttachmentRepository attachments,
        ObjectMapper objectMapper
    ) {
        this(permissions, documents, versions, events, voucherLinks, attachments, objectMapper,
            null, null, null, null, null);
    }

    ExternalDocumentManagementService(
        com.fms.security.PermissionService permissions,
        ExternalDocumentAggregateRepository documents,
        ExternalDocumentVersionRepository versions,
        ExternalRequestEventRepository events,
        ExternalVoucherLinkRepository voucherLinks,
        ExternalAttachmentRepository attachments,
        ObjectMapper objectMapper,
        ExternalCredentialRepository credentials
    ) {
        this(permissions, documents, versions, events, voucherLinks, attachments, objectMapper,
            credentials, null, null, null, null);
    }

    ExternalDocumentManagementService(
        com.fms.security.PermissionService permissions,
        ExternalDocumentAggregateRepository documents,
        ExternalDocumentVersionRepository versions,
        ExternalRequestEventRepository events,
        ExternalVoucherLinkRepository voucherLinks,
        ExternalAttachmentRepository attachments,
        ObjectMapper objectMapper,
        ExternalCredentialRepository credentials,
        com.fms.voucher.VoucherService voucherService
    ) {
        this(permissions, documents, versions, events, voucherLinks, attachments, objectMapper,
            credentials, voucherService, null, null, null);
    }

    ExternalDocumentManagementService(
        com.fms.security.PermissionService permissions,
        ExternalDocumentAggregateRepository documents,
        ExternalDocumentVersionRepository versions,
        ExternalRequestEventRepository events,
        ExternalVoucherLinkRepository voucherLinks,
        ExternalAttachmentRepository attachments,
        ObjectMapper objectMapper,
        ExternalCredentialRepository credentials,
        com.fms.voucher.VoucherService voucherService,
        ExternalDocumentTypeService documentTypeService
    ) {
        this(permissions, documents, versions, events, voucherLinks, attachments, objectMapper,
            credentials, voucherService, documentTypeService, null, null);
    }

    @Autowired
    ExternalDocumentManagementService(
        com.fms.security.PermissionService permissions,
        ExternalDocumentAggregateRepository documents,
        ExternalDocumentVersionRepository versions,
        ExternalRequestEventRepository events,
        ExternalVoucherLinkRepository voucherLinks,
        ExternalAttachmentRepository attachments,
        ObjectMapper objectMapper,
        ExternalCredentialRepository credentials,
        com.fms.voucher.VoucherService voucherService,
        ExternalDocumentTypeService documentTypeService,
        ExternalDocumentCommandService commandService,
        TenantTableRouteService tenantTableRouteService
    ) {
        this.permissions = permissions;
        this.documents = documents;
        this.versions = versions;
        this.events = events;
        this.voucherLinks = voucherLinks;
        this.attachments = attachments;
        this.credentials = credentials;
        this.voucherService = voucherService;
        this.documentTypeService = documentTypeService;
        this.commandService = commandService;
        this.tenantTableRouteService = tenantTableRouteService;
        this.objectMapper = objectMapper;
    }

    @Transactional(readOnly = true)
    List<ExternalDocumentSummaryView> list(String source, String sourceNo, String documentStatus) {
        return list(
            source, sourceNo, documentStatus, null, null, null,
            null, null, null, null, null, null, null, null
        );
    }

    @Transactional(readOnly = true)
    List<ExternalDocumentSummaryView> list(
        String source,
        String sourceNo,
        String documentStatus,
        String requestOutcome,
        String accountingStatus,
        String documentType,
        String businessDate,
        String version,
        String managementMode,
        String voucherNo,
        String exception,
        Integer page,
        Integer pageSize
    ) {
        return list(
            source, sourceNo, documentStatus, requestOutcome, accountingStatus, documentType,
            businessDate, businessDate, version, managementMode, voucherNo, exception, page, pageSize
        );
    }

    @Transactional(readOnly = true)
    List<ExternalDocumentSummaryView> list(
        String source,
        String sourceNo,
        String documentStatus,
        String requestOutcome,
        String accountingStatus,
        String documentType,
        String businessDateFrom,
        String businessDateTo,
        String currentVersion,
        String managementMode,
        String voucherNo,
        String exception,
        Integer page,
        Integer pageSize
    ) {
        com.fms.security.JwtUserPrincipal principal = requireViewPermission();
        String tenantCode = principal.tenantCode();
        int requestedPage = page == null ? 1 : page;
        int requestedPageSize = pageSize == null
            ? (page == null ? Integer.MAX_VALUE : 100)
            : pageSize;
        boolean paged = page != null || pageSize != null;
        if (requestedPage < 1 || paged && (requestedPageSize < 1 || requestedPageSize > 100)) {
            throw new BusinessException(5003, "page 必须大于 0 且 pageSize 必须在 1 到 100 之间", HttpStatus.BAD_REQUEST);
        }
        LocalDate requestedDateFrom = parseDate(businessDateFrom, "businessDateFrom");
        LocalDate requestedDateTo = parseDate(businessDateTo, "businessDateTo");
        if (requestedDateFrom != null && requestedDateTo != null && requestedDateTo.isBefore(requestedDateFrom)) {
            throw new BusinessException(5003, "businessDateTo 不能早于 businessDateFrom", HttpStatus.BAD_REQUEST);
        }
        Integer requestedVersion = parseVersion(currentVersion);
        List<ExternalDocumentSummaryView> filtered = new ArrayList<>();
        Set<String> representedRequestIds = new HashSet<>();
        for (ExternalDocumentAggregate document : documents.findByTenant(tenantCode)) {
            DocumentListRow row = row(document);
            if (row.event() != null) representedRequestIds.add(row.event().requestId());
            LocalDate documentDate = row.summary().businessDate();
            if (!matches(document.sourceCode(), source)
                || !contains(document.sourceNo(), sourceNo)
                || !matches(row.summary().documentStatus(), documentStatus)
                || !matches(row.summary().requestOutcome(), requestOutcome)
                || !matchesAccountingStatus(row.summary().accountingStatus(), accountingStatus)
                || !matches(row.summary().documentType(), documentType)
                || requestedDateFrom != null && (documentDate == null || documentDate.isBefore(requestedDateFrom))
                || requestedDateTo != null && (documentDate == null || documentDate.isAfter(requestedDateTo))
                || requestedVersion != null && requestedVersion != row.summary().currentVersion()
                || !matches(document.managementMode(), managementMode)
                || !voucherMatches(row, voucherNo)
                || !exceptionMatches(row.event(), exception)) {
                continue;
            }
            filtered.add(row.summary());
        }
        for (ExternalRequestEvent rejected : events.findRejected(tenantCode, 1000)) {
            if (representedRequestIds.contains(rejected.requestId())) continue;
            ExternalDocumentSummaryView summary = rejectedSummary(rejected);
            if (!matches(summary.source(), source)
                || !contains(summary.sourceNo(), sourceNo)
                || !matches(summary.documentStatus(), documentStatus)
                || !matches(summary.requestOutcome(), requestOutcome)
                || !matchesAccountingStatus(summary.accountingStatus(), accountingStatus)
                || !matches(summary.documentType(), documentType)
                || requestedDateFrom != null && (summary.businessDate() == null || summary.businessDate().isBefore(requestedDateFrom))
                || requestedDateTo != null && (summary.businessDate() == null || summary.businessDate().isAfter(requestedDateTo))
                || requestedVersion != null && requestedVersion != summary.currentVersion()
                || !matches(summary.managementMode(), managementMode)
                || voucherNo != null && !voucherNo.isBlank()
                || !exceptionMatches(rejected, exception)) {
                continue;
            }
            filtered.add(summary);
        }
        long from = ((long) requestedPage - 1L) * requestedPageSize;
        if (from >= filtered.size()) return List.of();
        int to = (int) Math.min((long) filtered.size(), from + requestedPageSize);
        return List.copyOf(filtered.subList((int) from, to));
    }

    @Transactional(readOnly = true)
    ExternalDocumentDetailView detail(long documentId) {
        com.fms.security.JwtUserPrincipal principal = requireViewPermission();
        if (documentId < 0) return rejectedDetail(-documentId, principal.tenantCode());
        ExternalDocumentAggregate aggregate = documents.findById(documentId)
            .filter(document -> document.tenantCode().equals(principal.tenantCode()))
            .orElseThrow(() -> notFound("外部单据不存在"));

        ExternalDocumentVersion currentVersion = currentVersion(aggregate);
        ExternalRequestEvent currentEvent = currentEvent(currentVersion);
        List<ExternalDocumentVersion> allVersions = versions.findByDocumentId(aggregate.id());
        if (allVersions.isEmpty()) allVersions = List.of(currentVersion);

        Map<Long, Integer> sourceVersions = new HashMap<>();
        Map<Long, Long> eventToVersion = new HashMap<>();
        for (ExternalDocumentVersion version : allVersions) {
            sourceVersions.put(version.id(), version.sourceVersion());
            eventToVersion.put(version.requestEventId(), (long) version.sourceVersion());
        }

        List<ExternalRequestEvent> history = events.findByDocument(
            aggregate.tenantCode(), aggregate.sourceCode(), aggregate.sourceNo()
        );
        if (history.isEmpty()) {
            history = allVersions.stream()
                .map(ExternalDocumentVersion::requestEventId)
                .map(events::findById)
                .flatMap(Optional::stream)
                .toList();
        }

        ExternalDocumentSummaryView summary = summary(aggregate, currentVersion, currentEvent);
        List<VoucherLinkView> voucherChain = voucherLinks.findByDocumentId(aggregate.id()).stream()
            .map(link -> new VoucherLinkView(
                sourceVersions.getOrDefault(link.documentVersionId(), 0),
                link.voucherId(), link.linkType(), link.createTime()
            ))
            .toList();
        List<AttachmentView> documentAttachments = attachments.findByDocumentId(aggregate.id()).stream()
            .map(attachment -> new AttachmentView(
                attachment.attachmentId(), attachment.originalName(), attachment.status().name()
            ))
            .toList();
        List<HistoryView> documentHistory = history.stream()
            .map(event -> new HistoryView(
                event.requestId(), event.action(), event.outcome(), event.createTime()
            ))
            .toList();

        return new ExternalDocumentDetailView(
            summary,
            publicJson(currentVersion.normalizedPayload()),
            publicJson(currentVersion.ruleSnapshot()),
            publicJson(currentVersion.subjectSnapshot()),
            publicJson(currentVersion.mappingSnapshot()),
            documentAttachments,
            voucherChain,
            documentHistory
        );
    }

    @Transactional(readOnly = true)
    ExternalDocumentFilterOptions filterOptions() {
        String tenantCode = requireViewPermission().tenantCode();
        List<ExternalCodeMappingSourceOption> sourceOptions = credentials == null
            ? List.of()
            : credentials.findByTenant(tenantCode).stream()
                .filter(credential -> credential != null && tenantCode.equals(credential.tenantCode()))
                .filter(credential -> credential.enabled() && credential.source() != null && !credential.source().isBlank())
                .sorted(Comparator.comparing(ExternalCredential::source))
                .map(credential -> new ExternalCodeMappingSourceOption(
                    credential.source(), credential.systemName()
                ))
                .toList();
        List<ExternalDocumentFilterTypeOption> documentTypeOptions = documentTypeService == null
            ? List.of()
            : documentTypeService.list(tenantCode).stream()
                .filter(option -> option != null && option.code() != null && !option.code().isBlank())
                .map(option -> new ExternalDocumentFilterTypeOption(
                    option.code(), option.name() == null || option.name().isBlank() ? option.code() : option.name()
                ))
                .toList();
        return new ExternalDocumentFilterOptions(sourceOptions, documentTypeOptions);
    }

    private com.fms.security.JwtUserPrincipal requireViewPermission() {
        permissions.require(VIEW_PERMISSION);
        return permissions.currentPrincipal();
    }

    private ExternalDocumentSummaryView summary(ExternalDocumentAggregate aggregate) {
        ExternalDocumentVersion version = versions.find(aggregate.id(), aggregate.currentVersion()).orElse(null);
        ExternalRequestEvent event = version == null ? null : events.findById(version.requestEventId()).orElse(null);
        return summary(aggregate, version, event);
    }

    private DocumentListRow row(ExternalDocumentAggregate aggregate) {
        ExternalDocumentVersion version = versions.find(aggregate.id(), aggregate.currentVersion()).orElse(null);
        ExternalRequestEvent event = version == null ? null : events.findById(version.requestEventId()).orElse(null);
        return new DocumentListRow(aggregate, summary(aggregate, version, event), event);
    }

    private ExternalDocumentSummaryView summary(
        ExternalDocumentAggregate aggregate,
        ExternalDocumentVersion version,
        ExternalRequestEvent event
    ) {
        FailureDetails failure = failureDetails(event);
        return new ExternalDocumentSummaryView(
            aggregate.id(),
            aggregate.sourceCode(),
            sourceName(aggregate),
            aggregate.sourceNo(),
            aggregate.currentVersion(),
            requestOutcome(event),
            documentStatus(aggregate.documentStatus()),
            accountingStatus(aggregate, version, event),
            version == null ? "" : version.documentType(),
            version == null ? null : version.businessDate(),
            amount(version),
            taxAmount(version),
            ruleSummary(version),
            mappingSummary(version),
            aggregate.managementMode(),
            aggregate.updateTime(),
            failure.errorCode(),
            failure.reason()
        );
    }

    private String sourceName(ExternalDocumentAggregate aggregate) {
        return sourceName(aggregate.tenantCode(), aggregate.sourceCode());
    }

    private String sourceName(String tenantCode, String sourceCode) {
        if (credentials == null) return sourceCode;
        try {
            return credentials.findByTenant(tenantCode).stream()
                .filter(credential -> sourceCode.equals(credential.source()))
                .map(ExternalCredential::systemName)
                .filter(name -> name != null && !name.isBlank())
                .findFirst()
                .orElse(sourceCode);
        } catch (RuntimeException ignored) {
            return sourceCode;
        }
    }

    private ExternalDocumentSummaryView rejectedSummary(ExternalRequestEvent event) {
        JsonNode response = parseResponse(event.responseJson());
        String documentType = firstText(response, "document_type", "documentType", "doc_type", "docType");
        LocalDate businessDate = parseOptionalDate(firstText(response, "business_date", "businessDate"));
        BigDecimal amount = parseOptionalAmount(response, "amount", "total_amount", "totalAmount");
        BigDecimal taxAmount = parseOptionalAmount(response, "tax_amount", "taxAmount");
        FailureDetails failure = failureDetails(event);
        return new ExternalDocumentSummaryView(
            -event.id(), event.sourceCode(), sourceName(event.tenantCode(), event.sourceCode()), event.sourceNo(),
            event.sourceVersion(), requestOutcome(event), "", "未生成", documentType,
            businessDate, amount, taxAmount, "请求未通过，未执行制证规则",
            "未执行编码映射", "", event.createTime(), failure.errorCode(), failure.reason()
        );
    }

    private ExternalDocumentDetailView rejectedDetail(long eventId, String tenantCode) {
        ExternalRequestEvent event = events.findById(eventId)
            .filter(item -> tenantCode.equals(item.tenantCode()))
            .filter(item -> !ExternalRequestOutcome.ACCEPTED.name().equals(item.outcome()))
            .orElseThrow(() -> notFound("外部请求不存在"));
        ExternalDocumentSummaryView summary = rejectedSummary(event);
        return new ExternalDocumentDetailView(
            summary, objectMapper.nullNode(), objectMapper.nullNode(), objectMapper.nullNode(),
            objectMapper.nullNode(), List.of(), List.of(),
            List.of(new HistoryView(event.requestId(), event.action(), event.outcome(), event.createTime()))
        );
    }

    private JsonNode parseResponse(String raw) {
        if (raw == null || raw.isBlank()) return objectMapper.nullNode();
        try {
            return objectMapper.readTree(raw);
        } catch (JsonProcessingException ignored) {
            return objectMapper.nullNode();
        }
    }

    private LocalDate parseOptionalDate(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            return LocalDate.parse(value);
        } catch (DateTimeParseException ignored) {
            return null;
        }
    }

    private BigDecimal parseOptionalAmount(JsonNode response, String... fields) {
        if (response == null) return BigDecimal.ZERO;
        for (String field : fields) {
            JsonNode value = response.path(field);
            if (value.isNumber() || value.isTextual()) {
                try {
                    return new BigDecimal(value.asText());
                } catch (NumberFormatException ignored) {
                    // Try the next compatible field.
                }
            }
        }
        return BigDecimal.ZERO;
    }

    private BigDecimal amount(ExternalDocumentVersion version) {
        return version == null || version.amount() == null ? BigDecimal.ZERO : version.amount();
    }

    private BigDecimal taxAmount(ExternalDocumentVersion version) {
        return version == null || version.taxAmount() == null ? BigDecimal.ZERO : version.taxAmount();
    }

    private String ruleSummary(ExternalDocumentVersion version) {
        JsonNode root = snapshot(version == null ? null : version.ruleSnapshot());
        if (root == null || !root.isObject()) return "未记录规则";
        String ruleCode = firstText(root, "ruleCode", "stableRuleId", "ruleId", "ruleName");
        if (ruleCode == null || ruleCode.isBlank()) return "未记录规则";
        String versionNumber = firstText(root, "version", "versionNo");
        String versionLabel = versionNumber == null || versionNumber.isBlank()
            ? "版本未标注"
            : (versionNumber.startsWith("V") || versionNumber.startsWith("v") ? versionNumber : "V" + versionNumber);
        int entryCount = arraySize(root.path("entries"));
        int conditionCount = arraySize(root.path("conditions"));
        return "规则 " + safeSummaryValue(ruleCode) + " · " + versionLabel
            + " · " + entryCount + " 条分录 · " + conditionCount + " 项条件";
    }

    private String mappingSummary(ExternalDocumentVersion version) {
        JsonNode root = snapshot(version == null ? null : version.mappingSnapshot());
        if (root == null || !root.isObject()) return "未记录映射";
        JsonNode mappings = root.path("dimensions");
        if (!mappings.isArray()) mappings = root.path("mappings");
        if (!mappings.isArray()) return "未记录映射";
        int count = mappings.size();
        return count == 0 ? "无编码映射" : "已固化 " + count + " 条编码映射";
    }

    private JsonNode snapshot(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            return objectMapper.readTree(raw);
        } catch (JsonProcessingException ignored) {
            return null;
        }
    }

    private String firstText(JsonNode root, String... fields) {
        if (root == null) return "";
        for (String field : fields) {
            JsonNode value = root.path(field);
            if (!value.isMissingNode() && !value.isNull()) {
                String text = value.asText("").trim();
                if (!text.isBlank()) return text;
            }
        }
        return "";
    }

    private int arraySize(JsonNode value) {
        return value != null && value.isArray() ? value.size() : 0;
    }

    private String safeSummaryValue(String value) {
        String normalized = value.replaceAll("[^A-Za-z0-9._-]", "");
        return normalized.isBlank() ? "已配置规则" : normalized.substring(0, Math.min(64, normalized.length()));
    }

    private ExternalDocumentVersion currentVersion(ExternalDocumentAggregate aggregate) {
        return versions.find(aggregate.id(), aggregate.currentVersion())
            .orElseThrow(() -> new BusinessException(5005, "外部单据当前版本链不完整", HttpStatus.CONFLICT));
    }

    private ExternalRequestEvent currentEvent(ExternalDocumentVersion version) {
        return events.findById(version.requestEventId())
            .orElseThrow(() -> new BusinessException(5005, "外部单据请求链不完整", HttpStatus.CONFLICT));
    }

    private String accountingStatus(
        ExternalDocumentAggregate aggregate,
        ExternalDocumentVersion version,
        ExternalRequestEvent event
    ) {
        if (referenceOnly(version, event)) return "仅业务参考";
        if (voucherService != null && aggregate.currentVoucherId() != null) {
            try {
                com.fms.voucher.VoucherResponse current;
                if (commandService != null) {
                    ExternalDocumentCommandService.VoucherReadTarget target = commandService.internalVoucherReadTarget(
                        aggregate, version, ExternalDocumentCommandService.VoucherReadPurpose.INTERNAL_VIEW
                    );
                    current = voucherService.detailForExternal(target);
                } else if (tenantTableRouteService == null) {
                    current = voucherService.detailForExternal(aggregate.currentVoucherId(), aggregate.tenantCode());
                } else {
                    throw new TenantLifecycleFenceException("生产凭证读取目标服务未装配");
                }
                if (current != null && current.status() != null && !current.status().isBlank()) {
                    return normalizeAccountingStatus(current.status());
                }
            } catch (ExternalDocumentCommandService.VoucherReadTargetMissingException ignored) {
                // 仅真实缺失的关联或凭证允许使用已受理响应快照。
            }
        }
        if (event == null || event.responseJson() == null || event.responseJson().isBlank()) return "";
        try {
            JsonNode response = objectMapper.readTree(event.responseJson());
            String accountingStatus = firstText(
                response, "accountingStatus", "accounting_status", "statusName", "status_name"
            );
            return normalizeAccountingStatus(accountingStatus);
        } catch (JsonProcessingException ignored) {
            return "";
        }
    }

    private boolean referenceOnly(ExternalDocumentVersion version, ExternalRequestEvent event) {
        JsonNode rule = snapshot(version == null ? null : version.ruleSnapshot());
        if ("REFERENCE_ONLY".equalsIgnoreCase(firstText(rule, "accountingImpact", "accounting_impact"))) {
            return true;
        }
        JsonNode response = parseResponse(event == null ? null : event.responseJson());
        String accountingStatus = firstText(
            response, "accountingStatus", "accounting_status", "statusName", "status_name"
        );
        return "仅业务参考".equals(accountingStatus);
    }

    private String normalizeAccountingStatus(String status) {
        if (status == null || status.isBlank()) return "";
        return "已审核".equals(status.trim()) ? "已复核" : status.trim();
    }

    private boolean matchesAccountingStatus(String actual, String requested) {
        return matches(normalizeAccountingStatus(actual), normalizeAccountingStatus(requested));
    }

    private String requestOutcome(ExternalRequestEvent event) {
        if (event == null || event.outcome() == null || event.outcome().isBlank()) return "";
        return switch (event.outcome().trim()) {
            case "ACCEPTED" -> ExternalRequestOutcome.ACCEPTED.name();
            case "BUSINESS_REJECTED" -> ExternalRequestOutcome.BUSINESS_REJECTED.name();
            case "TECHNICAL_FAILED", "FAILED" -> ExternalRequestOutcome.TECHNICAL_FAILED.name();
            default -> "";
        };
    }

    private String documentStatus(String status) {
        if (status == null || status.isBlank()) return "";
        try {
            return ExternalDocumentState.valueOf(status.trim()).name();
        } catch (IllegalArgumentException ignored) {
            return "";
        }
    }

    private FailureDetails failureDetails(ExternalRequestEvent event) {
        if (event == null || ExternalRequestOutcome.ACCEPTED.name().equals(requestOutcome(event))) {
            return new FailureDetails("", "");
        }
        JsonNode response = parseResponse(event.responseJson());
        String reason = firstText(
            response, "reason", "errorReason", "error_reason", "message", "errorMessage", "error_message", "detail"
        );
        if (reason.isBlank()) {
            reason = switch (requestOutcome(event)) {
                case "BUSINESS_REJECTED" -> "请求被业务规则拒绝，未形成外部单据";
                case "TECHNICAL_FAILED" -> "请求处理发生技术故障，未形成外部单据";
                default -> "请求未完成，未形成外部单据";
            };
        }
        return new FailureDetails(event.errorCode() == null ? "" : event.errorCode().trim(), safeReason(reason));
    }

    private String safeReason(String value) {
        String normalized = value == null ? "" : value.replaceAll("[\\p{Cntrl}]+", " ").trim();
        return normalized.substring(0, Math.min(256, normalized.length()));
    }

    private JsonNode publicJson(String json) {
        if (json == null || json.isBlank()) return objectMapper.nullNode();
        try {
            return sanitize(objectMapper.readTree(json));
        } catch (JsonProcessingException exception) {
            throw new BusinessException(5005, "外部单据快照无法读取", HttpStatus.CONFLICT);
        }
    }

    private JsonNode sanitize(JsonNode value) {
        if (value == null || value.isNull()) return objectMapper.nullNode();
        if (value.isObject()) {
            ObjectNode safe = objectMapper.createObjectNode();
            value.fields().forEachRemaining(entry -> {
                if (!sensitiveKey(entry.getKey())) safe.set(entry.getKey(), sanitize(entry.getValue()));
            });
            return safe;
        }
        if (value.isArray()) {
            ArrayNode safe = objectMapper.createArrayNode();
            value.elements().forEachRemaining(item -> safe.add(sanitize(item)));
            return safe;
        }
        return value.deepCopy();
    }

    private boolean sensitiveKey(String key) {
        String normalized = key.replace("_", "").replace("-", "").toLowerCase(Locale.ROOT);
        return normalized.contains("password")
            || normalized.contains("secret")
            || normalized.contains("token")
            || normalized.contains("authorization")
            || normalized.contains("signature")
            || normalized.contains("credential")
            || normalized.contains("privatekey")
            || normalized.contains("encryptedbody");
    }

    private boolean matches(String actual, String requested) {
        return requested == null || requested.isBlank() || actual != null && actual.equals(requested.trim());
    }

    private boolean contains(String actual, String requested) {
        return requested == null || requested.isBlank() || actual != null && actual.contains(requested.trim());
    }

    private LocalDate parseDate(String value, String parameterName) {
        if (value == null || value.isBlank()) return null;
        try {
            return LocalDate.parse(value.trim());
        } catch (DateTimeParseException exception) {
            throw new BusinessException(5003, parameterName + " 必须使用 YYYY-MM-DD", HttpStatus.BAD_REQUEST);
        }
    }

    private Integer parseVersion(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            int parsed = Integer.parseInt(value.trim());
            if (parsed < 1) throw new NumberFormatException();
            return parsed;
        } catch (NumberFormatException exception) {
            throw new BusinessException(5003, "version 必须为正整数", HttpStatus.BAD_REQUEST);
        }
    }

    private boolean voucherMatches(DocumentListRow row, String requested) {
        if (requested == null || requested.isBlank()) return true;
        String normalized = requested.trim();
        Long voucherId = row.aggregate().currentVoucherId();
        if (voucherId != null && voucherId.toString().equals(normalized)) return true;
        if (row.event() == null || row.event().responseJson() == null) return false;
        try {
            JsonNode response = objectMapper.readTree(row.event().responseJson());
            return List.of("voucherNo", "internalNo", "formalNo")
                .stream()
                .map(response::path)
                .map(JsonNode::asText)
                .anyMatch(normalized::equals);
        } catch (JsonProcessingException ignored) {
            return false;
        }
    }

    private boolean exceptionMatches(ExternalRequestEvent event, String requested) {
        if (requested == null || requested.isBlank()) return true;
        boolean hasException = event != null
            && (event.errorCode() != null && !event.errorCode().isBlank()
                || !ExternalRequestOutcome.ACCEPTED.name().equals(event.outcome()));
        String normalized = requested.trim().toLowerCase(Locale.ROOT);
        if (List.of("true", "1", "yes", "有", "异常").contains(normalized)) return hasException;
        if (List.of("false", "0", "no", "无", "正常").contains(normalized)) return !hasException;
        return event != null && event.errorCode() != null && event.errorCode().contains(requested.trim());
    }

    private BusinessException notFound(String message) {
        return new BusinessException(5004, message, HttpStatus.NOT_FOUND);
    }

    private record DocumentListRow(
        ExternalDocumentAggregate aggregate,
        ExternalDocumentSummaryView summary,
        ExternalRequestEvent event
    ) {
    }

    private record FailureDetails(String errorCode, String reason) {
    }

    record ExternalDocumentFilterOptions(
        List<ExternalCodeMappingSourceOption> sources,
        List<ExternalDocumentFilterTypeOption> documentTypes
    ) {
        ExternalDocumentFilterOptions {
            sources = sources == null ? List.of() : List.copyOf(sources);
            documentTypes = documentTypes == null ? List.of() : List.copyOf(documentTypes);
        }
    }

    record ExternalDocumentFilterTypeOption(String code, String name) {
    }

    record ExternalDocumentSummaryView(
        long documentId,
        String source,
        String sourceName,
        String sourceNo,
        int currentVersion,
        String requestOutcome,
        String documentStatus,
        String accountingStatus,
        String documentType,
        LocalDate businessDate,
        BigDecimal amount,
        BigDecimal taxAmount,
        String ruleSummary,
        String mappingSummary,
        String managementMode,
        LocalDateTime changedAt,
        String errorCode,
        String reason
    ) {
        ExternalDocumentSummaryView(
            long documentId,
            String source,
            String sourceName,
            String sourceNo,
            int currentVersion,
            String requestOutcome,
            String documentStatus,
            String accountingStatus,
            String documentType,
            LocalDate businessDate,
            BigDecimal amount,
            String managementMode,
            LocalDateTime changedAt
        ) {
            this(
                documentId, source, sourceName, sourceNo, currentVersion, requestOutcome,
                documentStatus, accountingStatus, documentType, businessDate, amount,
                BigDecimal.ZERO, "未记录规则", "未记录映射", managementMode, changedAt, "", ""
            );
        }

        ExternalDocumentSummaryView {
            amount = amount == null ? BigDecimal.ZERO : amount;
            taxAmount = taxAmount == null ? BigDecimal.ZERO : taxAmount;
            ruleSummary = ruleSummary == null || ruleSummary.isBlank() ? "未记录规则" : ruleSummary;
            mappingSummary = mappingSummary == null || mappingSummary.isBlank() ? "未记录映射" : mappingSummary;
            errorCode = errorCode == null ? "" : errorCode.trim();
            reason = reason == null ? "" : reason.trim();
        }

        String errorReason() {
            return reason;
        }
    }

    record ExternalDocumentDetailView(
        long documentId,
        String source,
        String sourceName,
        String sourceNo,
        int currentVersion,
        String requestOutcome,
        String documentStatus,
        String accountingStatus,
        String documentType,
        LocalDate businessDate,
        BigDecimal amount,
        BigDecimal taxAmount,
        String ruleSummary,
        String mappingSummary,
        String managementMode,
        LocalDateTime changedAt,
        JsonNode normalizedPayload,
        JsonNode ruleSnapshot,
        JsonNode subjectSnapshot,
        JsonNode mappingSnapshot,
        List<AttachmentView> attachments,
        List<VoucherLinkView> voucherChain,
        List<HistoryView> history,
        String errorCode,
        String reason
    ) {
        ExternalDocumentDetailView {
            attachments = List.copyOf(attachments);
            voucherChain = List.copyOf(voucherChain);
            history = List.copyOf(history);
            errorCode = errorCode == null ? "" : errorCode.trim();
            reason = reason == null ? "" : reason.trim();
        }

        ExternalDocumentDetailView(
            ExternalDocumentSummaryView summary,
            JsonNode normalizedPayload,
            JsonNode ruleSnapshot,
            JsonNode subjectSnapshot,
            JsonNode mappingSnapshot,
            List<AttachmentView> attachments,
            List<VoucherLinkView> voucherChain,
            List<HistoryView> history
        ) {
            this(
                summary.documentId(), summary.source(), summary.sourceName(), summary.sourceNo(),
                summary.currentVersion(), summary.requestOutcome(), summary.documentStatus(),
                summary.accountingStatus(), summary.documentType(), summary.businessDate(), summary.amount(),
                summary.taxAmount(), summary.ruleSummary(), summary.mappingSummary(),
                summary.managementMode(), summary.changedAt(), normalizedPayload, ruleSnapshot,
                subjectSnapshot, mappingSnapshot, attachments, voucherChain, history,
                summary.errorCode(), summary.reason()
            );
        }
    }

    record AttachmentView(String attachmentId, String fileName, String status) {
    }

    record VoucherLinkView(int sourceVersion, long voucherId, String linkType, LocalDateTime createdAt) {
    }

    record HistoryView(String requestId, String action, String outcome, LocalDateTime occurredAt) {
    }
}
