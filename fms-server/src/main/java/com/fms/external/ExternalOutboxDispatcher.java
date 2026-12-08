package com.fms.external;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.audit.AuditService;
import com.fms.external.ExternalOutboxRepository.ExternalOutboxEvent;
import com.fms.notice.NoticeService;
import com.fms.notice.NoticeType;
import com.fms.tenant.TenantLifecycleWriteGuard;
import java.time.LocalDateTime;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 仅在事实/outbox 提交后投递；审计或通知失败会回滚本次投递并保留 outbox 重试。 */
@Service
public class ExternalOutboxDispatcher {
    static final String REJECTED_MAPPING_NOTICE_EVENT_TYPE = "EXTERNAL_MAPPING_SUGGESTION_REJECTED";
    private static final Logger log = LoggerFactory.getLogger(ExternalOutboxDispatcher.class);
    private static final int MAX_ATTEMPTS = 10;
    private final ExternalOutboxRepository repository;
    private final ExternalOutboxDelivery delivery;
    private final String tenantScope;
    private final TenantLifecycleWriteGuard lifecycleWriteGuard;
    private final TransactionTemplate claimTransaction;
    private final TransactionTemplate deliveryTransaction;

    @Autowired
    ExternalOutboxDispatcher(
        ExternalOutboxRepository repository,
        AuditService auditService,
        NoticeService noticeService,
        ObjectMapper objectMapper,
        TenantLifecycleWriteGuard lifecycleWriteGuard,
        PlatformTransactionManager transactionManager
    ) {
        this(
            repository,
            event -> deliver(event, auditService, noticeService, objectMapper),
            null,
            lifecycleWriteGuard,
            transactionManager
        );
    }

    ExternalOutboxDispatcher(ExternalOutboxRepository repository, ExternalOutboxDelivery delivery) {
        this(repository, delivery, null, null, null);
    }

    ExternalOutboxDispatcher(
        ExternalOutboxRepository repository,
        ExternalOutboxDelivery delivery,
        String tenantScope
    ) {
        this(repository, delivery, tenantScope, null, null);
    }

    ExternalOutboxDispatcher(
        ExternalOutboxRepository repository,
        ExternalOutboxDelivery delivery,
        String tenantScope,
        TenantLifecycleWriteGuard lifecycleWriteGuard
    ) {
        this(repository, delivery, tenantScope, lifecycleWriteGuard, null);
    }

    ExternalOutboxDispatcher(
        ExternalOutboxRepository repository,
        ExternalOutboxDelivery delivery,
        String tenantScope,
        TenantLifecycleWriteGuard lifecycleWriteGuard,
        PlatformTransactionManager transactionManager
    ) {
        this.repository = repository;
        this.delivery = delivery;
        this.tenantScope = tenantScope;
        this.lifecycleWriteGuard = lifecycleWriteGuard;
        this.claimTransaction = newTransaction(transactionManager);
        this.deliveryTransaction = newTransaction(transactionManager);
        if (this.deliveryTransaction != null) {
            this.deliveryTransaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        }
        if (deliveryTransaction != null) {
            deliveryTransaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        }
    }

    DispatchResult dispatchPending(int limit) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) return new DispatchResult(0, 0, 0, 0, 0);
        int safeLimit = Math.max(1, Math.min(limit, 200));
        LocalDateTime now = LocalDateTime.now();
        List<ExternalOutboxEvent> candidates = repository.findDispatchable(tenantScope, safeLimit, now);
        return dispatchCandidates(candidates, now);
    }

    DispatchResult dispatchByEventKey(String eventKey) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) return new DispatchResult(0, 0, 0, 0, 0);
        ExternalOutboxEvent event = repository.findByEventKey(eventKey).orElse(null);
        if (event == null) return new DispatchResult(0, 0, 0, 0, 0);
        return dispatchCandidates(List.of(event), LocalDateTime.now());
    }

    private DispatchResult dispatchCandidates(List<ExternalOutboxEvent> candidates, LocalDateTime now) {
        int claimed = 0;
        int delivered = 0;
        int failed = 0;
        int dead = 0;
        for (ExternalOutboxEvent event : candidates) {
            if (!claimForDelivery(event, now.plusMinutes(5))) continue;
            claimed++;
            try {
                deliverAndMark(event);
                delivered++;
            } catch (Exception exception) {
                int nextAttempts = event.attempts() + 1;
                boolean exhausted = nextAttempts >= MAX_ATTEMPTS;
                long delaySeconds = Math.min(3600L, 1L << Math.min(nextAttempts, 11));
                markFailed(event.id(), LocalDateTime.now().plusSeconds(delaySeconds), exhausted);
                if (exhausted) dead++; else failed++;
                log.warn(
                    "External outbox delivery failed, eventId={}, eventType={}, exceptionType={}",
                    event.id(), event.eventType(), exception.getClass().getName()
                );
            }
        }
        return new DispatchResult(candidates.size(), claimed, delivered, failed, dead);
    }

    private boolean claimForDelivery(ExternalOutboxEvent event, LocalDateTime claimUntil) {
        if (claimTransaction == null) {
            return isEnabledTenant(event.tenantCode()) && repository.claim(event.id(), claimUntil);
        }
        return Boolean.TRUE.equals(claimTransaction.execute(status ->
            isEnabledTenant(event.tenantCode()) && repository.claim(event.id(), claimUntil)
        ));
    }

    private void deliverAndMark(ExternalOutboxEvent event) {
        if (deliveryTransaction == null) {
            try {
                delivery.deliver(event);
            } catch (Exception exception) {
                throw new OutboxDeliveryException(exception);
            }
            repository.markDelivered(event.id(), LocalDateTime.now());
            return;
        }
        deliveryTransaction.executeWithoutResult(status -> {
            if (lifecycleWriteGuard != null) {
                lifecycleWriteGuard.lockForExclusiveEnabledTenant(event.tenantCode());
            }
            try {
                delivery.deliver(event);
            } catch (Exception exception) {
                throw new OutboxDeliveryException(exception);
            }
            repository.markDelivered(event.id(), LocalDateTime.now());
        });
    }

    private void markFailed(long id, LocalDateTime nextAttemptAt, boolean dead) {
        if (claimTransaction == null) {
            repository.markFailed(id, nextAttemptAt, dead);
            return;
        }
        claimTransaction.executeWithoutResult(status -> repository.markFailed(id, nextAttemptAt, dead));
    }

    @Scheduled(
        fixedDelayString = "${fms.external.outbox.dispatch-delay-ms:5000}",
        initialDelayString = "${fms.external.outbox.initial-delay-ms:5000}"
    )
    void dispatchScheduled() {
        dispatchPending(100);
    }

    private TransactionTemplate newTransaction(PlatformTransactionManager transactionManager) {
        if (transactionManager == null) return null;
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        return template;
    }

    private boolean isEnabledTenant(String tenantCode) {
        if (lifecycleWriteGuard == null) return true;
        try {
            lifecycleWriteGuard.lockForEnabledTenant(tenantCode);
            return true;
        } catch (RuntimeException blocked) {
            log.warn(
                "External outbox skipped tenant, tenantCode={}, outcome=LIFECYCLE_BLOCKED",
                tenantCode
            );
            return false;
        }
    }

    private static void deliver(
        ExternalOutboxEvent event,
        AuditService auditService,
        NoticeService noticeService,
        ObjectMapper objectMapper
    ) throws Exception {
        if (REJECTED_MAPPING_NOTICE_EVENT_TYPE.equals(event.eventType())) {
            deliverRejectedMappingNotice(event, auditService, noticeService, objectMapper);
            return;
        }
        if (!"EXTERNAL_DOCUMENT_ACCEPTED".equals(event.eventType())) throw new IllegalArgumentException("Unsupported external outbox event type.");
        JsonNode payload = objectMapper.readTree(event.payloadJson());
        long documentId = payload.path("documentId").asLong();
        String requestId = payload.path("requestId").asText();
        if (documentId <= 0 || requestId.isBlank()) {
            throw new IllegalArgumentException("External outbox payload is incomplete.");
        }
        auditService.record(
            event.tenantCode(), "外部单据处理完成", "外部单据", Long.toString(documentId),
            null, "请求标识=" + requestId
        );
        // 待复核通知由真实凭证版本所在的原命令事务保存。
    }

    private static void deliverRejectedMappingNotice(
        ExternalOutboxEvent event,
        AuditService auditService,
        NoticeService noticeService,
        ObjectMapper objectMapper
    ) throws Exception {
        JsonNode payload = objectMapper.readTree(event.payloadJson());
        String requestId = payload.path("requestId").asText();
        long mappingId = payload.path("mappingId").asLong();
        String dimensionType = payload.path("dimensionType").asText();
        String externalCode = payload.path("externalCode").asText();
        String title = payload.path("title").asText();
        String content = payload.path("content").asText();
        String targetPath = payload.path("targetPath").asText();
        String auditAction = payload.path("auditAction").asText();
        String auditTargetType = payload.path("auditTargetType").asText();
        String auditTargetCode = payload.path("auditTargetCode").asText();
        String auditAfter = payload.path("auditAfter").asText();
        if (requestId.isBlank() || mappingId <= 0 || dimensionType.isBlank() || externalCode.isBlank()
            || title.isBlank() || content.isBlank()
            || auditAction.isBlank() || auditTargetType.isBlank() || auditTargetCode.isBlank() || auditAfter.isBlank()
            || !"/external-code-mappings".equals(targetPath)) {
            throw new IllegalArgumentException("Rejected mapping outbox payload is incomplete.");
        }
        auditService.record(
            event.tenantCode(), auditAction, auditTargetType, auditTargetCode, null, auditAfter
        );
        noticeService.publishExternalOutboxNotice(new NoticeInvocation(event),
            NoticeType.EXTERNAL_CODE_PENDING_MAPPING, title, content, targetPath);
    }

    /** 仅由本Dispatcher消费的真实outbox投递事务构造。 */
    public static final class NoticeInvocation {
        private final long eventId;
        private final String tenantCode;
        private final String eventKey;
        private final String eventType;
        private final Thread owner = Thread.currentThread();
        private boolean active = true;
        private final TransactionSynchronization marker = new TransactionSynchronization() {
            @Override public void suspend() { active = false; }
            @Override public void resume() { active = false; }
            @Override public void afterCompletion(int status) { active = false; }
        };

        private NoticeInvocation(ExternalOutboxEvent event) {
            if (event == null || event.id() <= 0 || event.tenantCode() == null || event.tenantCode().isBlank()
                || event.eventKey() == null || event.eventKey().isBlank()
                || !("EXTERNAL_DOCUMENT_ACCEPTED".equals(event.eventType())
                    || REJECTED_MAPPING_NOTICE_EVENT_TYPE.equals(event.eventType()))
                || !TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.isSynchronizationActive()) {
                throw new IllegalStateException("外部outbox通知来源未绑定当前投递事务");
            }
            this.eventId = event.id();
            this.tenantCode = event.tenantCode();
            this.eventKey = event.eventKey();
            this.eventType = event.eventType();
            TransactionSynchronizationManager.registerSynchronization(marker);
            requireCurrentTransaction();
        }

        public long eventId() { requireCurrentTransaction(); return eventId; }
        public String tenantCode() { requireCurrentTransaction(); return tenantCode; }
        public String eventKey() { requireCurrentTransaction(); return eventKey; }
        public String eventType() { requireCurrentTransaction(); return eventType; }
        public void requireCurrentTransaction() {
            if (Thread.currentThread() != owner || !active
                || !TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.isSynchronizationActive()
                || TransactionSynchronizationManager.getSynchronizations().stream().noneMatch(item -> item == marker)) {
                throw new IllegalStateException("外部outbox通知来源事务已失效");
            }
        }
    }

    @FunctionalInterface
    interface ExternalOutboxDelivery {
        void deliver(ExternalOutboxEvent event) throws Exception;
    }

    private static final class OutboxDeliveryException extends RuntimeException {
        private OutboxDeliveryException(Exception cause) {
            super(cause);
        }
    }

    record DispatchResult(int scanned, int claimed, int delivered, int failed, int dead) {}
}
