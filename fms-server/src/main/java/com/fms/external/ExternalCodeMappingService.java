package com.fms.external;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.audit.AuditService;
import com.fms.auxiliary.AuxiliaryService;
import com.fms.auxiliary.AuxiliaryRepository;
import com.fms.auxiliary.AuxiliaryValueRecord;
import com.fms.common.exception.BusinessException;
import com.fms.external.ExternalDocumentAggregateRepository.ExternalDocumentAggregate;
import com.fms.external.ExternalDocumentVersionRepository.ExternalDocumentVersion;
import com.fms.external.ExternalVoucherLinkRepository.ExternalVoucherLink;
import com.fms.security.PermissionService;
import com.fms.tenant.TenantLifecycleWriteGuard;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.HashSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.Optional;
import org.springframework.http.HttpStatus;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class ExternalCodeMappingService {
    private final ExternalCodeMappingRepository repository;
    private final ExternalCredentialRepository credentials;
    private final AuxiliaryRepository fixtureAuxiliaryRepository;
    private final AuxiliaryService auxiliaryService;
    private final PermissionService permissions;
    private final AuditService auditService;
    private final ExternalDocumentRepository externalDocuments;
    private final ExternalDocumentAggregateRepository documentAggregates;
    private final ExternalDocumentVersionRepository documentVersions;
    private final ExternalVoucherLinkRepository voucherLinks;
    private final ObjectMapper objectMapper;
    private final TenantLifecycleWriteGuard lifecycleWriteGuard;

    ExternalCodeMappingService(ExternalCodeMappingRepository repository, ExternalCredentialRepository credentials, AuxiliaryRepository auxiliaryRepository, PermissionService permissions, AuditService auditService) {
        this(repository, credentials, auxiliaryRepository, permissions, auditService,
            new InMemoryExternalDocumentRepository(), new InMemoryExternalDocumentAggregateRepository(),
            new InMemoryExternalDocumentVersionRepository(), new InMemoryExternalVoucherLinkRepository(),
            new ObjectMapper().findAndRegisterModules());
    }

    ExternalCodeMappingService(
        ExternalCodeMappingRepository repository,
        ExternalCredentialRepository credentials,
        AuxiliaryRepository auxiliaryRepository,
        PermissionService permissions,
        AuditService auditService,
        ExternalDocumentRepository externalDocuments,
        ExternalDocumentAggregateRepository documentAggregates,
        ExternalDocumentVersionRepository documentVersions,
        ExternalVoucherLinkRepository voucherLinks,
        ObjectMapper objectMapper
    ) {
        this(repository, credentials, auxiliaryRepository, permissions, auditService, externalDocuments,
            documentAggregates, documentVersions, voucherLinks, objectMapper, null);
    }

    ExternalCodeMappingService(
        ExternalCodeMappingRepository repository,
        ExternalCredentialRepository credentials,
        AuxiliaryRepository auxiliaryRepository,
        PermissionService permissions,
        AuditService auditService,
        ExternalDocumentRepository externalDocuments,
        ExternalDocumentAggregateRepository documentAggregates,
        ExternalDocumentVersionRepository documentVersions,
        ExternalVoucherLinkRepository voucherLinks,
        ObjectMapper objectMapper,
        TenantLifecycleWriteGuard lifecycleWriteGuard
    ) {
        this.repository = repository;
        this.credentials = credentials;
        this.fixtureAuxiliaryRepository = auxiliaryRepository;
        this.auxiliaryService = null;
        this.permissions = permissions;
        this.auditService = auditService;
        this.externalDocuments = externalDocuments;
        this.documentAggregates = documentAggregates;
        this.documentVersions = documentVersions;
        this.voucherLinks = voucherLinks;
        this.objectMapper = objectMapper;
        this.lifecycleWriteGuard = lifecycleWriteGuard;
    }

    @Autowired
    ExternalCodeMappingService(
        ExternalCodeMappingRepository repository,
        ExternalCredentialRepository credentials,
        AuxiliaryService auxiliaryService,
        PermissionService permissions,
        AuditService auditService,
        ExternalDocumentRepository externalDocuments,
        ExternalDocumentAggregateRepository documentAggregates,
        ExternalDocumentVersionRepository documentVersions,
        ExternalVoucherLinkRepository voucherLinks,
        ObjectMapper objectMapper,
        TenantLifecycleWriteGuard lifecycleWriteGuard
    ) {
        this.repository = repository;
        this.credentials = credentials;
        this.fixtureAuxiliaryRepository = null;
        this.auxiliaryService = auxiliaryService;
        this.permissions = permissions;
        this.auditService = auditService;
        this.externalDocuments = externalDocuments;
        this.documentAggregates = documentAggregates;
        this.documentVersions = documentVersions;
        this.voucherLinks = voucherLinks;
        this.objectMapper = objectMapper;
        this.lifecycleWriteGuard = lifecycleWriteGuard;
    }

    ExternalCodeMappingService(
        ExternalCodeMappingRepository repository,
        ExternalCredentialRepository credentials,
        AuxiliaryRepository auxiliaryRepository,
        PermissionService permissions,
        AuditService auditService,
        ExternalDocumentRepository externalDocuments
    ) {
        this(repository, credentials, auxiliaryRepository, permissions, auditService, externalDocuments,
            new InMemoryExternalDocumentAggregateRepository(), new InMemoryExternalDocumentVersionRepository(),
            new InMemoryExternalVoucherLinkRepository(), new ObjectMapper().findAndRegisterModules());
    }
    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    ExternalCodeMapping create(ExternalCodeMappingCommand command) {
        permissions.require("external:code_mapping:manage");
        String tenantCode = permissions.currentPrincipal().tenantCode();
        lockForEnabledTenant(tenantCode);
        MappingInput input = validate(tenantCode, command, 0L);
        LocalDateTime now = LocalDateTime.now();
        ExternalCodeMapping saved = repository.save(new ExternalCodeMapping(
            repository.nextId(), tenantCode, input.source(), input.dimensionType(), input.externalCode(),
            input.externalName(), input.targetValueId(), now, "手动创建", now
        ));
        auditService.record(tenantCode, "创建外部编码映射", "外部系统接入", Long.toString(saved.mappingId()), null, saved.source() + ":" + saved.dimensionType() + ":" + saved.externalCode());
        return saved;
    }

    List<ExternalCodeMapping> list() {
        permissions.require("external:code_mapping:manage");
        return repository.findByTenant(permissions.currentPrincipal().tenantCode()).stream()
            .map(this::withReferenceCount)
            .toList();
    }

    ExternalCodeMapping detail(long mappingId) {
        permissions.require("external:code_mapping:manage");
        String tenantCode = permissions.currentPrincipal().tenantCode();
        return withReferenceCount(requireCurrentTenant(mappingId, tenantCode));
    }

    List<ExternalCodeMappingReference> references(long mappingId) {
        permissions.require("external:code_mapping:manage");
        String tenantCode = permissions.currentPrincipal().tenantCode();
        return findReferences(requireCurrentTenant(mappingId, tenantCode));
    }

    List<ExternalCodeMappingSourceOption> sourceOptions() {
        permissions.require("external:code_mapping:manage");
        return credentials.findByTenant(permissions.currentPrincipal().tenantCode()).stream()
            .filter(ExternalCredential::enabled)
            .sorted(Comparator.comparing(ExternalCredential::source))
            .map(item -> new ExternalCodeMappingSourceOption(item.source(), item.systemName()))
            .toList();
    }
    Optional<ExternalMappingSuggestion> suggestByUniqueName(String dimensionType, String externalName) {
        permissions.require("external:code_mapping:manage");
        String tenantCode = permissions.currentPrincipal().tenantCode();
        String normalizedDimension = required(dimensionType, "维度类型不能为空");
        String normalizedName = required(externalName, "外部名称不能为空");
        List<AuxiliaryService.TargetValue> matches = managementTargets(tenantCode, normalizedDimension).stream()
            .filter(AuxiliaryService.TargetValue::enabled)
            .filter(value -> value.valueName().trim().equalsIgnoreCase(normalizedName))
            .toList();
        if (matches.size() != 1) {
            return Optional.empty();
        }
        AuxiliaryService.TargetValue match = matches.getFirst();
        return Optional.of(new ExternalMappingSuggestion(
            match.dimCode(), normalizedName, match.valueId(), match.valueCode(), match.valueName()
        ));
    }
    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    ExternalCodeMapping update(long mappingId, ExternalCodeMappingCommand command) {
        permissions.require("external:code_mapping:manage");
        String tenantCode = permissions.currentPrincipal().tenantCode();
        lockForEnabledTenant(tenantCode);
        ExternalCodeMapping current = requireCurrentTenant(mappingId, tenantCode);
        ensureEditable(current);
        MappingInput input = validate(current.tenantCode(), command, mappingId);
        LocalDateTime now = LocalDateTime.now();
        if ("PENDING_CONFIRMATION".equalsIgnoreCase(current.status())) {
            ExternalCodeMapping updatedSuggestion = repository.save(new ExternalCodeMapping(
                current.mappingId(), current.tenantCode(), input.source(), input.dimensionType(), input.externalCode(),
                input.externalName(), input.targetValueId(), now, current.matchMethod(), current.createdAt(),
                "PENDING_CONFIRMATION", current.referenceCount(), current.suggestionReason(), null, null
            ));
            auditService.record(current.tenantCode(), "修改外部编码映射建议", "外部系统接入", Long.toString(mappingId),
                current.source() + ":" + current.dimensionType() + ":" + current.externalCode(),
                updatedSuggestion.source() + ":" + updatedSuggestion.dimensionType() + ":" + updatedSuggestion.externalCode());
            return updatedSuggestion;
        }
        ExternalCodeMapping replacement = repository.save(new ExternalCodeMapping(
            repository.nextId(), current.tenantCode(), input.source(), input.dimensionType(), input.externalCode(),
            input.externalName(), input.targetValueId(), now, current.matchMethod(), now, "ACTIVE", 0,
            current.suggestionReason(), current.confirmedBy(), current.confirmedAt()
        ));
        repository.save(current.withStatus("RETIRED"));
        auditService.record(current.tenantCode(), "替代外部编码映射", "外部系统接入", Long.toString(replacement.mappingId()),
            current.source() + ":" + current.dimensionType() + ":" + current.externalCode(),
            replacement.source() + ":" + replacement.dimensionType() + ":" + replacement.externalCode());
        return replacement;
    }

    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    ExternalCodeMapping confirm(long mappingId) {
        permissions.require("external:code_mapping:manage");
        String tenantCode = permissions.currentPrincipal().tenantCode();
        lockForEnabledTenant(tenantCode);
        ExternalCodeMapping current = requireCurrentTenant(mappingId, tenantCode);
        if (!"PENDING_CONFIRMATION".equalsIgnoreCase(current.status())) {
            if ("ACTIVE".equalsIgnoreCase(current.status())) {
                throw new BusinessException(4853, "外部编码映射已生效，无需重复确认", HttpStatus.CONFLICT);
            }
            throw new BusinessException(4852, "已停用的外部编码映射不能确认，请创建新映射", HttpStatus.CONFLICT);
        }
        AuxiliaryService.TargetValue target = findManagementTarget(current.targetValueId())
            .orElseThrow(() -> new BusinessException(4822, "目标维度值不存在", HttpStatus.BAD_REQUEST));
        if (!target.enabled() || !target.dimCode().equalsIgnoreCase(current.dimensionType())) {
            throw new BusinessException(4823, "目标维度值不可用", HttpStatus.BAD_REQUEST);
        }
        String operator = permissions.currentPrincipal().username();
        LocalDateTime now = LocalDateTime.now();
        ExternalCodeMapping confirmed = repository.save(new ExternalCodeMapping(
            current.mappingId(), current.tenantCode(), current.source(), current.dimensionType(), current.externalCode(),
            current.externalName(), current.targetValueId(), now, current.matchMethod(), current.createdAt(),
            "ACTIVE", current.referenceCount(), current.suggestionReason(), operator, now
        ));
        auditService.record(current.tenantCode(), "确认外部编码映射", "外部系统接入", Long.toString(mappingId),
            current.status(), "ACTIVE;确认人=" + operator);
        return withReferenceCount(confirmed);
    }

    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    ExternalCodeMapping retire(long mappingId) {
        permissions.require("external:code_mapping:manage");
        String tenantCode = permissions.currentPrincipal().tenantCode();
        lockForEnabledTenant(tenantCode);
        ExternalCodeMapping current = requireCurrentTenant(mappingId, tenantCode);
        if ("RETIRED".equalsIgnoreCase(current.status())) {
            throw new BusinessException(4851, "外部编码映射已停用", HttpStatus.CONFLICT);
        }
        ExternalCodeMapping retired = repository.save(current.withStatus("RETIRED"));
        auditService.record(current.tenantCode(), "停用外部编码映射", "外部系统接入", Long.toString(mappingId),
            current.status(), retired.status());
        return withReferenceCount(retired);
    }

    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    void delete(long mappingId) {
        permissions.require("external:code_mapping:manage");
        String tenantCode = permissions.currentPrincipal().tenantCode();
        lockForEnabledTenant(tenantCode);
        ExternalCodeMapping current = requireCurrentTenant(mappingId, tenantCode);
        if (!findReferences(current).isEmpty()) {
            throw new BusinessException(4850, "外部编码映射已被外部单据引用，不能删除", HttpStatus.CONFLICT);
        }
        repository.delete(mappingId);
        auditService.record(current.tenantCode(), "删除外部编码映射", "外部系统接入", Long.toString(mappingId), current.source() + ":" + current.dimensionType() + ":" + current.externalCode(), null);
    }

    private MappingInput validate(String tenantCode, ExternalCodeMappingCommand command, long excludeMappingId) {
        if (command == null) throw new BusinessException(4824, "编码映射不能为空", HttpStatus.BAD_REQUEST);
        String source = required(command.source(), "来源系统不能为空");
        String dimensionType = required(command.dimensionType(), "维度类型不能为空");
        String externalCode = required(command.externalCode(), "外部编码不能为空");
        if (credentials.findByTenant(tenantCode).stream().noneMatch(item -> item.source().equals(source))) throw new BusinessException(4820, "外部来源未配置", HttpStatus.BAD_REQUEST);
        if (repository.findByTenant(tenantCode).stream().anyMatch(item -> item.mappingId() != excludeMappingId
            && !"RETIRED".equalsIgnoreCase(item.status())
            && item.source().equals(source)
            && item.dimensionType().equalsIgnoreCase(dimensionType)
            && item.externalCode().equals(externalCode))) {
            throw new BusinessException(4821, "外部编码映射已存在", HttpStatus.CONFLICT);
        }
        AuxiliaryService.TargetValue value = findManagementTarget(command.targetValueId())
            .orElseThrow(() -> new BusinessException(4822, "目标维度值不存在", HttpStatus.BAD_REQUEST));
        if (!value.enabled() || !value.dimCode().equalsIgnoreCase(dimensionType)) throw new BusinessException(4823, "目标维度值不可用", HttpStatus.BAD_REQUEST);
        return new MappingInput(source, value.dimCode(), externalCode, command.externalName() == null ? "" : command.externalName().trim(), value.valueId());
    }

    private void ensureEditable(ExternalCodeMapping mapping) {
        if ("RETIRED".equalsIgnoreCase(mapping.status())
            || (!"ACTIVE".equalsIgnoreCase(mapping.status()) && !"PENDING_CONFIRMATION".equalsIgnoreCase(mapping.status()))) {
            throw new BusinessException(4852, "已停用的外部编码映射不能修改，请创建新映射", HttpStatus.CONFLICT);
        }
    }

    private ExternalCodeMapping withReferenceCount(ExternalCodeMapping mapping) {
        return mapping.withReferenceCount(findReferences(mapping).size());
    }

    private List<ExternalCodeMappingReference> findReferences(ExternalCodeMapping mapping) {
        List<ExternalCodeMappingReference> references = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        List<ExternalDocumentAggregate> aggregates = documentAggregates.findByTenant(mapping.tenantCode());
        if (aggregates != null) {
            for (ExternalDocumentAggregate aggregate : aggregates) {
                List<ExternalDocumentVersion> versions = documentVersions.findByDocumentId(aggregate.id());
                if (versions == null) continue;
                for (ExternalDocumentVersion version : versions) {
                    if (!snapshotContains(version.mappingSnapshot(), mapping)) continue;
                    List<ExternalVoucherLink> links = voucherLinks.findByDocumentVersionId(version.id());
                    if (links == null || links.isEmpty()) {
                        addReference(references, seen, new ExternalCodeMappingReference(
                            version.id(), aggregate.id(), aggregate.sourceCode(), aggregate.sourceNo(),
                            version.sourceVersion(), null, version.createTime(),
                            "外部单据版本 V" + version.sourceVersion() + " 的映射快照"
                        ));
                    } else {
                        for (ExternalVoucherLink link : links) {
                            addReference(references, seen, new ExternalCodeMappingReference(
                                link.id(), aggregate.id(), aggregate.sourceCode(), aggregate.sourceNo(),
                                version.sourceVersion(), link.voucherId(), link.createTime(),
                                "外部单据版本 V" + version.sourceVersion() + " 的映射快照（" + link.linkType() + "）"
                            ));
                        }
                    }
                }
            }
        }

        List<ExternalDocumentRecord> legacyDocuments = externalDocuments.findByTenant(mapping.tenantCode());
        if (legacyDocuments != null) {
            for (ExternalDocumentRecord document : legacyDocuments) {
                boolean matched = document.source().equals(mapping.source())
                    && document.dimensions().stream().anyMatch(dimension -> dimension.dimensionType().equalsIgnoreCase(mapping.dimensionType())
                        && dimension.externalCode().equals(mapping.externalCode()));
                if (matched) {
                    addReference(references, seen, new ExternalCodeMappingReference(
                        document.documentId(), document.documentId(), document.source(), document.sourceNo(),
                        document.sourceVersion(), document.voucherId() > 0 ? document.voucherId() : null,
                        document.updatedAt(), "外部单据当前版本的映射引用"
                    ));
                }
            }
        }
        return List.copyOf(references);
    }

    private void addReference(
        List<ExternalCodeMappingReference> references,
        Set<String> seen,
        ExternalCodeMappingReference reference
    ) {
        String key = reference.documentId() + "|" + reference.sourceVersion() + "|" + reference.voucherId();
        if (seen.add(key)) references.add(reference);
    }

    private boolean snapshotContains(String snapshot, ExternalCodeMapping mapping) {
        if (snapshot == null || snapshot.isBlank()) return false;
        try {
            JsonNode dimensions = objectMapper.readTree(snapshot).path("dimensions");
            if (!dimensions.isArray()) return false;
            String targetValueCode = findManagementTarget(mapping.targetValueId())
                .map(AuxiliaryService.TargetValue::valueCode).orElse("");
            for (JsonNode dimension : dimensions) {
                long snapshotMappingId = dimension.path("mappingId").asLong(0L);
                if (snapshotMappingId > 0L) {
                    if (snapshotMappingId == mapping.mappingId()) return true;
                    continue;
                }
                if (!mapping.dimensionType().equalsIgnoreCase(dimension.path("dimensionType").asText())
                    || !mapping.externalCode().equals(dimension.path("externalCode").asText())) continue;
                String snapshotTargetCode = dimension.path("targetValueCode").asText("");
                if (targetValueCode.isBlank() || snapshotTargetCode.isBlank() || targetValueCode.equals(snapshotTargetCode)) {
                    return true;
                }
            }
            return false;
        } catch (JsonProcessingException exception) {
            return false;
        }
    }

    private List<AuxiliaryService.TargetValue> managementTargets(String tenantCode, String dimCode) {
        if (auxiliaryService != null) {
            String currentTenant = permissions.currentPrincipal().tenantCode();
            if (!tenantCode.equals(currentTenant)) throw new BusinessException(4825, "外部编码映射不存在", HttpStatus.NOT_FOUND);
            return auxiliaryService.listExternalTargets(dimCode);
        }
        return fixtureAuxiliaryRepository.findValues(tenantCode, dimCode).stream()
            .map(value -> new AuxiliaryService.TargetValue(value.id(), value.dimCode(), value.valueCode(),
                value.valueName(), value.enabled()))
            .toList();
    }

    private Optional<AuxiliaryService.TargetValue> findManagementTarget(long valueId) {
        if (auxiliaryService != null) return auxiliaryService.findExternalTargetById(valueId);
        String tenantCode = permissions.currentPrincipal().tenantCode();
        return fixtureAuxiliaryRepository.findValue(tenantCode, valueId).map(value ->
            new AuxiliaryService.TargetValue(value.id(), value.dimCode(), value.valueCode(),
                value.valueName(), value.enabled()));
    }

    private ExternalCodeMapping requireCurrentTenant(long mappingId, String tenantCode) {
        ExternalCodeMapping mapping = repository.findById(mappingId).orElseThrow(() -> new BusinessException(4825, "外部编码映射不存在", HttpStatus.NOT_FOUND));
        if (!mapping.tenantCode().equals(tenantCode)) throw new BusinessException(4825, "外部编码映射不存在", HttpStatus.NOT_FOUND);
        return mapping;
    }
    private void lockForEnabledTenant(String tenantCode) {
        if (lifecycleWriteGuard != null) {
            lifecycleWriteGuard.lockForEnabledTenant(tenantCode);
        }
    }
    private String required(String value, String message) { if (value == null || value.isBlank()) throw new BusinessException(4824, message, HttpStatus.BAD_REQUEST); return value.trim(); }
    private record MappingInput(String source, String dimensionType, String externalCode, String externalName, long targetValueId) { }
}
