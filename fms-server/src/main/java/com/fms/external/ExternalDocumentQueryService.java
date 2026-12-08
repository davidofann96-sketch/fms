package com.fms.external;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.common.exception.BusinessException;
import com.fms.external.ExternalDocumentAggregateRepository.ExternalDocumentAggregate;
import com.fms.external.ExternalDocumentVersionRepository.ExternalDocumentVersion;
import com.fms.external.ExternalRequestEventRepository.ExternalRequestEvent;
import com.fms.external.ExternalVoucherLinkRepository.ExternalVoucherLink;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class ExternalDocumentQueryService {
    private final ExternalRequestEventRepository requestEvents;
    private final ExternalDocumentAggregateRepository documents;
    private final ExternalDocumentVersionRepository versions;
    private final ExternalVoucherLinkRepository voucherLinks;
    private final ObjectMapper objectMapper;

    ExternalDocumentQueryService(
        ExternalRequestEventRepository requestEvents,
        ExternalDocumentAggregateRepository documents,
        ExternalDocumentVersionRepository versions,
        ExternalVoucherLinkRepository voucherLinks,
        ObjectMapper objectMapper
    ) {
        this.requestEvents = requestEvents;
        this.documents = documents;
        this.versions = versions;
        this.voucherLinks = voucherLinks;
        this.objectMapper = objectMapper;
    }

    @Transactional(readOnly = true)
    RequestStatusView findByRequestId(ExternalApiPrincipal principal, String requestId) {
        requirePrincipal(principal);
        if (requestId == null || requestId.isBlank()) {
            throw new BusinessException(5003, "request_id 不能为空", HttpStatus.BAD_REQUEST);
        }
        ExternalRequestEvent event = requestEvents.findByRequestId(requestId.trim())
            .filter(item -> scoped(item, principal))
            .orElseThrow(() -> notFound("外部请求不存在"));
        return requestView(event);
    }

    @Transactional(readOnly = true)
    DocumentStatusView findBySourceNo(ExternalApiPrincipal principal, String sourceNo) {
        requirePrincipal(principal);
        if (sourceNo == null || sourceNo.isBlank()) {
            throw new BusinessException(5003, "source_no 不能为空", HttpStatus.BAD_REQUEST);
        }
        ExternalDocumentAggregate aggregate = documents.findAggregate(
            principal.tenantCode(), principal.source(), sourceNo.trim()
        ).orElseThrow(() -> notFound("外部单据不存在"));
        ExternalDocumentVersion version = versions.find(aggregate.id(), aggregate.currentVersion())
            .orElseThrow(() -> new BusinessException(5005, "外部单据版本链不完整", HttpStatus.CONFLICT));
        ExternalRequestEvent event = requestEvents.findById(version.requestEventId())
            .filter(item -> scoped(item, principal))
            .orElseThrow(() -> new BusinessException(5005, "外部单据请求链不完整", HttpStatus.CONFLICT));
        JsonNode savedResponse = json(event.responseJson());
        List<ExternalDocumentVersion> allVersions = versions.findByDocumentId(aggregate.id());
        java.util.Map<Long, Integer> sourceVersions = new java.util.HashMap<>();
        allVersions.forEach(item -> sourceVersions.put(item.id(), item.sourceVersion()));
        List<VoucherLinkView> chain = voucherLinks.findByDocumentId(aggregate.id()).stream()
            .map(link -> new VoucherLinkView(
                sourceVersions.getOrDefault(link.documentVersionId(), 0),
                link.voucherId(),
                link.linkType(),
                link.createTime()
            )).toList();
        return new DocumentStatusView(
            aggregate.id(),
            aggregate.sourceCode(),
            aggregate.sourceNo(),
            aggregate.currentVersion(),
            aggregate.documentStatus(),
            aggregate.managementMode(),
            aggregate.currentVoucherId(),
            event.outcome(),
            savedResponse.path("accountingStatus").asText(savedResponse.path("statusName").asText("")),
            version.documentType(),
            version.businessDate(),
            version.amount(),
            json(version.normalizedPayload()),
            json(version.ruleSnapshot()),
            json(version.subjectSnapshot()),
            json(version.mappingSnapshot()),
            chain,
            aggregate.updateTime()
        );
    }

    @Transactional(readOnly = true)
    ChangePage changesAfter(ExternalApiPrincipal principal, long cursor, int limit) {
        requirePrincipal(principal);
        if (cursor < 0 || limit < 1 || limit > 100) {
            throw new BusinessException(5003, "cursor 必须非负且 limit 必须在 1 到 100 之间", HttpStatus.BAD_REQUEST);
        }
        List<ExternalRequestEvent> fetched = requestEvents.findChangesAfter(
            principal.tenantCode(), principal.source(), cursor, limit + 1
        );
        boolean hasMore = fetched.size() > limit;
        List<ExternalRequestEvent> visible = hasMore ? fetched.subList(0, limit) : fetched;
        List<RequestStatusView> items = visible.stream().map(this::requestView).toList();
        long nextCursor = items.isEmpty() ? cursor : items.getLast().cursor();
        return new ChangePage(nextCursor, hasMore, items);
    }

    private RequestStatusView requestView(ExternalRequestEvent event) {
        return new RequestStatusView(
            event.id(), event.requestId(), event.sourceCode(), event.sourceNo(), event.sourceVersion(),
            event.action(), event.outcome(), event.errorCode(), json(event.responseJson()), event.createTime()
        );
    }

    private boolean scoped(ExternalRequestEvent event, ExternalApiPrincipal principal) {
        return event.tenantCode().equals(principal.tenantCode()) && event.sourceCode().equals(principal.source());
    }

    private void requirePrincipal(ExternalApiPrincipal principal) {
        if (principal == null) throw new BusinessException(4801, "外部接口鉴权失败", HttpStatus.UNAUTHORIZED);
    }

    private BusinessException notFound(String message) {
        return new BusinessException(5004, message, HttpStatus.NOT_FOUND);
    }

    private JsonNode json(String value) {
        if (value == null || value.isBlank()) return objectMapper.nullNode();
        try {
            return objectMapper.readTree(value);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("外部接入持久化 JSON 无法读取", exception);
        }
    }

    record RequestStatusView(
        long cursor,
        String requestId,
        String source,
        String sourceNo,
        int sourceVersion,
        String action,
        String outcome,
        String errorCode,
        JsonNode savedResponse,
        LocalDateTime occurredAt
    ) {
    }

    record DocumentStatusView(
        long documentId,
        String source,
        String sourceNo,
        int currentVersion,
        String documentStatus,
        String managementMode,
        Long currentVoucherId,
        String requestOutcome,
        String accountingStatus,
        String documentType,
        LocalDate businessDate,
        BigDecimal amount,
        JsonNode normalizedPayload,
        JsonNode ruleSnapshot,
        JsonNode subjectSnapshot,
        JsonNode mappingSnapshot,
        List<VoucherLinkView> voucherChain,
        LocalDateTime changedAt
    ) {
        DocumentStatusView {
            voucherChain = List.copyOf(voucherChain);
        }
    }

    record VoucherLinkView(int sourceVersion, long voucherId, String linkType, LocalDateTime createdAt) {
    }

    record ChangePage(long nextCursor, boolean hasMore, List<RequestStatusView> items) {
        ChangePage {
            items = List.copyOf(items);
        }
    }
}
