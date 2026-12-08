package com.fms.businessvoucher;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fms.audit.TenantBusinessAuditPort.AuditEventIdentity;
import com.fms.audit.TenantBusinessAuditWriter;
import com.fms.businessvoucher.VoucherTemplateChangeLog.SourcePreset;
import com.fms.common.exception.BusinessException;
import com.fms.security.JwtUserPrincipal;
import com.fms.security.PermissionService;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantLifecycleWriteGuard;
import com.fms.tenant.TenantTableRouteService;
import com.fms.tenant.TenantTableRouteService.AssetBusinessScope;
import com.fms.tenant.TenantTableRouteService.BusinessAuditAppendScope;
import com.fms.tenant.TenantTableRouteService.FundBusinessScope;
import com.fms.tenant.TenantTableRouteService.VoucherBusinessAction;
import com.fms.tenant.TenantTableRouteService.VoucherBusinessScope;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
public class BusinessVoucherTemplateService {
    private static final TypeReference<Map<String, String>> STRING_MAP = new TypeReference<>() {};

    private final BusinessVoucherTemplateRepository repository;
    private final TenantLifecycleWriteGuard lifecycleWriteGuard;
    private final BusinessVoucherTemplateMapper mapper;
    private final ObjectMapper objectMapper;
    private final TenantTableRouteService routes;
    private final PermissionService permissionService;
    private final TenantBusinessAuditWriter businessAuditWriter;

    /** 旧构造器仅供原内存夹具。Spring生产构造器注入固定表Mapper和成功审计Writer。 */
    public BusinessVoucherTemplateService(BusinessVoucherTemplateRepository repository) {
        this(repository, null, null, null, null, null, null);
    }

    @Autowired
    public BusinessVoucherTemplateService(
        BusinessVoucherTemplateRepository repository,
        TenantLifecycleWriteGuard lifecycleWriteGuard,
        BusinessVoucherTemplateMapper mapper,
        ObjectMapper objectMapper,
        TenantTableRouteService routes,
        PermissionService permissionService,
        TenantBusinessAuditWriter businessAuditWriter
    ) {
        this.repository = repository;
        this.lifecycleWriteGuard = lifecycleWriteGuard;
        this.mapper = mapper;
        this.objectMapper = objectMapper;
        this.routes = routes;
        this.permissionService = permissionService;
        this.businessAuditWriter = businessAuditWriter;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public BusinessVoucherTemplate create(VoucherBusinessScope scope, VoucherTemplateCommand command,
        BusinessAuditAppendScope auditScope) {
        requireAuditDependencies(auditScope);
        boolean auditStarted = false;
        try {
            requireTenant(scope, command.tenantCode());
            requireLegacyTemplateCommand(command);
            if (command.defaultTemplate() && hasDefaultTemplate(scope, command, 0)) {
                throw defaultTemplateConflict();
            }
            LocalDateTime now = LocalDateTime.now();
            BusinessVoucherTemplate candidate = new BusinessVoucherTemplate(
                0, scope.getTenantCode(), command.templateName(), command.templateType(), command.businessModule(),
                command.businessType(), command.defaultTemplate(), command.autoGenerateOnSave(), true, false,
                command.matchCondition(), command.subjectMapping(), command.subjectDirectionMapping(),
                command.dimensionMapping(), now, now
            );
            BusinessVoucherTemplateMapper.TemplateRow row = toRow(candidate);
            var pending = new TemplateCreationAudit();
            TransactionSynchronizationManager.registerSynchronization(pending);
            requireOne(mapper.insertTemplate(scope, row), "凭证模板创建");
            requireGeneratedKey(row.id, "凭证模板");
            BusinessVoucherTemplate saved = requireWrittenTemplate(scope, withStoredValues(candidate, row.id, now));
            TenantBusinessAuditWriter.Context audit = beginAudit(auditScope, TemplateAuditAction.CREATE,
                saved.templateId());
            auditStarted = true;
            TemplateChangeAuditProof proof = recordChange(scope, TemplateAuditAction.CREATE, null, saved);
            audit.appendMappingTemplateChange(proof, auditSnapshot(false, saved, false), auditSnapshot(true, saved, true));
            pending.appended = true;
            return saved;
        } finally {
            if (!auditStarted && auditScope != null) auditScope.close();
        }
    }

    @Transactional(readOnly = true, isolation = Isolation.READ_COMMITTED)
    public List<BusinessVoucherTemplate> list(VoucherBusinessScope scope) {
        return findTemplates(scope);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public BusinessVoucherTemplate update(VoucherBusinessScope scope, long templateId,
        VoucherTemplateCommand command, BusinessAuditAppendScope auditScope) {
        requireAuditDependencies(auditScope);
        boolean auditStarted = false;
        try {
            requireTenant(scope, command.tenantCode());
            requireLegacyTemplateCommand(command);
            BusinessVoucherTemplate current = requireTemplate(scope, templateId);
            if (command.defaultTemplate() && hasDefaultTemplate(scope, command, templateId)) {
                throw defaultTemplateConflict();
            }
            BusinessVoucherTemplate candidate = new BusinessVoucherTemplate(
                current.templateId(), current.tenantCode(), command.templateName(), command.templateType(),
                command.businessModule(), command.businessType(), command.defaultTemplate(),
                command.autoGenerateOnSave(), current.enabled(), current.archived(), command.matchCondition(),
                command.subjectMapping(), command.subjectDirectionMapping(), command.dimensionMapping(),
                current.createdAt(), current.updatedAt()
            );
            if (candidate.equals(current)) return current;
            TenantBusinessAuditWriter.Context audit = beginAudit(auditScope, TemplateAuditAction.UPDATE,
                current.templateId());
            auditStarted = true;
            BusinessVoucherTemplate expected = withStoredValues(candidate, current.templateId(), LocalDateTime.now());
            requireOne(mapper.updateTemplate(scope, toRow(expected)), "凭证模板更新");
            BusinessVoucherTemplate saved = requireWrittenTemplate(scope, expected);
            TemplateChangeAuditProof proof = recordChange(scope, TemplateAuditAction.UPDATE, current, saved);
            audit.appendMappingTemplateChange(proof, auditSnapshot(true, current, false), auditSnapshot(true, saved, true));
            return saved;
        } finally {
            if (!auditStarted && auditScope != null) auditScope.close();
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public BusinessVoucherTemplate archive(VoucherBusinessScope scope, long templateId,
        BusinessAuditAppendScope auditScope) {
        requireAuditDependencies(auditScope);
        boolean auditStarted = false;
        try {
            BusinessVoucherTemplate current = requireTemplate(scope, templateId);
            if (current.archived()) return current;
            BusinessVoucherTemplate archived = new BusinessVoucherTemplate(
                current.templateId(), current.tenantCode(), current.templateName(), current.templateType(),
                current.businessModule(), current.businessType(), false, false, false, true,
                current.matchCondition(), current.subjectMapping(), current.subjectDirectionMapping(),
                current.dimensionMapping(), current.createdAt(), LocalDateTime.now()
            );
            TenantBusinessAuditWriter.Context audit = beginAudit(auditScope, TemplateAuditAction.ARCHIVE,
                current.templateId());
            auditStarted = true;
            requireOne(mapper.updateTemplate(scope, toRow(archived)), "凭证模板归档");
            BusinessVoucherTemplate saved = requireWrittenTemplate(scope, archived);
            TemplateChangeAuditProof proof = recordChange(scope, TemplateAuditAction.ARCHIVE, current, saved);
            audit.appendMappingTemplateChange(proof, auditSnapshot(true, current, false), auditSnapshot(true, saved, true));
            return saved;
        } finally {
            if (!auditStarted && auditScope != null) auditScope.close();
        }
    }

    @Transactional(readOnly = true, isolation = Isolation.READ_COMMITTED)
    public Optional<BusinessVoucherTemplate> findDefault(VoucherBusinessScope scope,
        String businessModule, String businessType) {
        return findTemplates(scope).stream()
            .filter(template -> template.businessModule().equals(businessModule))
            .filter(template -> template.businessType().equals(businessType))
            .filter(BusinessVoucherTemplate::defaultTemplate)
            .filter(BusinessVoucherTemplate::enabled)
            .filter(template -> !template.archived())
            .findFirst();
    }

    @Transactional(readOnly = true, isolation = Isolation.READ_COMMITTED)
    public Optional<BusinessVoucherTemplate> match(AssetBusinessScope scope, String businessModule,
        String businessType, Map<String, String> businessData) {
        return matchTemplates(findTemplates(scope), businessModule, businessType, businessData);
    }

    @Transactional(readOnly = true, isolation = Isolation.READ_COMMITTED)
    public Optional<BusinessVoucherTemplate> match(FundBusinessScope scope, String businessModule,
        String businessType, Map<String, String> businessData) {
        return matchTemplates(findTemplates(scope), businessModule, businessType, businessData);
    }

    @Transactional(readOnly = true, isolation = Isolation.READ_COMMITTED)
    public List<VoucherTemplateChangeLog> changes(VoucherBusinessScope scope, long templateId) {
        requireTemplate(scope, templateId);
        return mapper.findChanges(scope, templateId).stream().map(this::toChange).toList();
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public VoucherGenerationSnapshot createSnapshot(AssetBusinessScope scope, long templateId,
        long voucherId, String businessType, long businessId, Map<String, String> businessData) {
        BusinessVoucherTemplate template = requireTemplate(scope, templateId);
        VoucherGenerationSnapshot candidate = new VoucherGenerationSnapshot(
            0, scope.getTenantCode(), voucherId, template.templateId(), template.templateName(), businessType,
            businessId, template.matchCondition(), template.subjectMapping(), template.subjectDirectionMapping(),
            template.dimensionMapping(), businessData, LocalDateTime.now()
        );
        var definition = mapper.findLatestDefinition(scope, templateId);
        return insertSnapshot(scope, candidate, templateSnapshot(template, definition));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public VoucherGenerationSnapshot createSnapshot(FundBusinessScope scope, long templateId,
        long voucherId, String businessType, long businessId, Map<String, String> businessData) {
        BusinessVoucherTemplate template = requireTemplate(scope, templateId);
        VoucherGenerationSnapshot candidate = new VoucherGenerationSnapshot(
            0, scope.getTenantCode(), voucherId, template.templateId(), template.templateName(), businessType,
            businessId, template.matchCondition(), template.subjectMapping(), template.subjectDirectionMapping(),
            template.dimensionMapping(), businessData, LocalDateTime.now()
        );
        var definition = mapper.findLatestDefinition(scope, templateId);
        return insertSnapshot(scope, candidate, templateSnapshot(template, definition));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public VoucherGenerationSnapshot createManualSnapshot(FundBusinessScope scope, long voucherId,
        String businessType, long businessId, Map<String, String> subjectMapping,
        Map<String, String> dimensionMapping, Map<String, String> businessData) {
        VoucherGenerationSnapshot candidate = new VoucherGenerationSnapshot(
            0, scope.getTenantCode(), voucherId, 0, "手工选择", businessType, businessId,
            Map.of(), subjectMapping, Map.of(), dimensionMapping, businessData, LocalDateTime.now()
        );
        return insertSnapshot(scope, candidate, manualTemplateSnapshot(candidate));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public VoucherGenerationSnapshot createManualSnapshot(AssetBusinessScope scope, long voucherId,
        String businessType, long businessId, Map<String, String> subjectMapping,
        Map<String, String> dimensionMapping, Map<String, String> businessData) {
        VoucherGenerationSnapshot candidate = new VoucherGenerationSnapshot(
            0, scope.getTenantCode(), voucherId, 0, "手工选择", businessType, businessId,
            Map.of(), subjectMapping, Map.of(), dimensionMapping, businessData, LocalDateTime.now()
        );
        return insertSnapshot(scope, candidate, manualTemplateSnapshot(candidate));
    }

    @Transactional(readOnly = true, isolation = Isolation.READ_COMMITTED)
    public VoucherGenerationSnapshot snapshot(VoucherBusinessScope scope, long voucherId) {
        return requireSnapshot(mapper.findSnapshotByVoucherId(scope, voucherId), scope.getTenantCode());
    }

    @Transactional(readOnly = true, isolation = Isolation.READ_COMMITTED)
    public VoucherGenerationSnapshot snapshot(AssetBusinessScope scope, long voucherId) {
        return requireSnapshot(mapper.findSnapshotByVoucherId(scope, voucherId), scope.getTenantCode());
    }

    @Transactional(readOnly = true, isolation = Isolation.READ_COMMITTED)
    public VoucherGenerationSnapshot snapshot(FundBusinessScope scope, long voucherId) {
        return requireSnapshot(mapper.findSnapshotByVoucherId(scope, voucherId), scope.getTenantCode());
    }

    @Transactional(readOnly = true, isolation = Isolation.READ_COMMITTED)
    public VoucherGenerationSnapshot snapshot(long voucherId) {
        if (mapper == null) {
            return repository.findSnapshotByVoucherId(voucherId)
                .orElseThrow(() -> new BusinessException(4403, "未找到凭证生成快照", HttpStatus.NOT_FOUND));
        }
        if (routes == null || permissionService == null) throw missingTrustedScope();
        JwtUserPrincipal principal = permissionService.currentPrincipal();
        VoucherBusinessScope scope = routes.currentVoucherBusiness(principal.tenantCode(),
            VoucherBusinessAction.BUSINESS_TEMPLATE_VIEW);
        try {
            return snapshot(scope, voucherId);
        } finally {
            scope.close();
        }
    }

    @Transactional(readOnly = true, isolation = Isolation.READ_COMMITTED)
    public List<VoucherGenerationSnapshot> snapshots(VoucherBusinessScope scope, long templateId) {
        requireTemplate(scope, templateId);
        return mapper.findSnapshotsByTemplateId(scope, templateId).stream()
            .map(row -> toSnapshot(row, scope.getTenantCode())).toList();
    }

    /*
     * Compatibility entrypoints below remain for the pre-route in-memory fixtures. A Spring production
     * instance has a fixed mapper and therefore refuses to reach the former JSON repository path.
     */
    @Transactional
    public BusinessVoucherTemplate create(VoucherTemplateCommand command) {
        requireLegacyFixture();
        guard(command.tenantCode());
        if (command.defaultTemplate() && hasDefaultTemplate(command, 0)) throw defaultTemplateConflict();
        LocalDateTime now = LocalDateTime.now();
        BusinessVoucherTemplate saved = repository.save(new BusinessVoucherTemplate(
            repository.nextId(), command.tenantCode(), command.templateName(), command.templateType(),
            command.businessModule(), command.businessType(), command.defaultTemplate(), command.autoGenerateOnSave(),
            true, false, command.matchCondition(), command.subjectMapping(), command.subjectDirectionMapping(),
            command.dimensionMapping(), now, now
        ));
        recordChange("创建", null, saved);
        return saved;
    }

    public List<BusinessVoucherTemplate> list(String tenantCode) {
        requireLegacyFixture();
        return repository.findByTenant(tenantCode);
    }

    @Transactional
    public BusinessVoucherTemplate update(long templateId, VoucherTemplateCommand command) {
        requireLegacyFixture();
        guard(command.tenantCode());
        BusinessVoucherTemplate current = requireTemplate(templateId, command.tenantCode());
        if (command.defaultTemplate() && hasDefaultTemplate(command, templateId)) throw defaultTemplateConflict();
        BusinessVoucherTemplate saved = new BusinessVoucherTemplate(
            current.templateId(), current.tenantCode(), command.templateName(), command.templateType(),
            command.businessModule(), command.businessType(), command.defaultTemplate(), command.autoGenerateOnSave(),
            current.enabled(), current.archived(), command.matchCondition(), command.subjectMapping(),
            command.subjectDirectionMapping(), command.dimensionMapping(), current.createdAt(), LocalDateTime.now()
        );
        repository.save(saved);
        recordChange("修改", current, saved);
        return saved;
    }

    @Transactional
    public BusinessVoucherTemplate archive(String tenantCode, long templateId) {
        requireLegacyFixture();
        guard(tenantCode);
        BusinessVoucherTemplate current = requireTemplate(templateId, tenantCode);
        if (current.archived()) return current;
        BusinessVoucherTemplate archived = new BusinessVoucherTemplate(
            current.templateId(), current.tenantCode(), current.templateName(), current.templateType(),
            current.businessModule(), current.businessType(), false, false, false, true, current.matchCondition(),
            current.subjectMapping(), current.subjectDirectionMapping(), current.dimensionMapping(),
            current.createdAt(), LocalDateTime.now()
        );
        repository.save(archived);
        recordChange("归档", current, archived);
        return archived;
    }

    public Optional<BusinessVoucherTemplate> findDefault(String tenantCode, String businessModule,
        String businessType) {
        requireLegacyFixture();
        return repository.findByTenant(tenantCode).stream()
            .filter(template -> template.businessModule().equals(businessModule))
            .filter(template -> template.businessType().equals(businessType))
            .filter(BusinessVoucherTemplate::defaultTemplate)
            .filter(BusinessVoucherTemplate::enabled)
            .filter(template -> !template.archived())
            .findFirst();
    }

    public Optional<BusinessVoucherTemplate> match(String tenantCode, String businessModule, String businessType,
        Map<String, String> businessData) {
        requireLegacyFixture();
        return matchTemplates(repository.findByTenant(tenantCode), businessModule, businessType, businessData);
    }

    public List<VoucherTemplateChangeLog> changes(String tenantCode, long templateId) {
        requireLegacyFixture();
        requireTemplate(templateId, tenantCode);
        return repository.findChanges(templateId);
    }

    @Transactional
    public VoucherGenerationSnapshot createSnapshot(String tenantCode, long templateId, long voucherId,
        String businessType, long businessId, Map<String, String> businessData) {
        requireLegacyFixture();
        guard(tenantCode);
        BusinessVoucherTemplate template = requireTemplate(templateId, tenantCode);
        return repository.saveSnapshot(new VoucherGenerationSnapshot(
            repository.nextSnapshotId(), tenantCode, voucherId, template.templateId(), template.templateName(),
            businessType, businessId, template.matchCondition(), template.subjectMapping(),
            template.subjectDirectionMapping(), template.dimensionMapping(), businessData, LocalDateTime.now()
        ));
    }

    @Transactional
    public VoucherGenerationSnapshot createManualSnapshot(String tenantCode, long voucherId, String businessType,
        long businessId, Map<String, String> subjectMapping, Map<String, String> dimensionMapping,
        Map<String, String> businessData) {
        requireLegacyFixture();
        guard(tenantCode);
        return repository.saveSnapshot(new VoucherGenerationSnapshot(
            repository.nextSnapshotId(), tenantCode, voucherId, 0, "手工选择", businessType, businessId,
            Map.of(), subjectMapping, dimensionMapping, businessData, LocalDateTime.now()
        ));
    }

    public List<VoucherGenerationSnapshot> snapshots(String tenantCode, long templateId) {
        requireLegacyFixture();
        requireTemplate(templateId, tenantCode);
        return repository.findSnapshotsByTemplateId(templateId);
    }

    private List<BusinessVoucherTemplate> findTemplates(AssetBusinessScope scope) {
        return mapper.findTemplates(scope).stream().map(row -> toTemplate(row, scope.getTenantCode())).toList();
    }

    private List<BusinessVoucherTemplate> findTemplates(FundBusinessScope scope) {
        return mapper.findTemplates(scope).stream().map(row -> toTemplate(row, scope.getTenantCode())).toList();
    }

    private List<BusinessVoucherTemplate> findTemplates(VoucherBusinessScope scope) {
        return mapper.findTemplates(scope).stream().map(row -> toTemplate(row, scope.getTenantCode())).toList();
    }

    private BusinessVoucherTemplate requireTemplate(AssetBusinessScope scope, long templateId) {
        return requireTemplateRow(mapper.findTemplate(scope, templateId), scope.getTenantCode());
    }

    private BusinessVoucherTemplate requireTemplate(FundBusinessScope scope, long templateId) {
        return requireTemplateRow(mapper.findTemplate(scope, templateId), scope.getTenantCode());
    }

    private BusinessVoucherTemplate requireTemplate(VoucherBusinessScope scope, long templateId) {
        return requireTemplateRow(mapper.findTemplate(scope, templateId), scope.getTenantCode());
    }

    private BusinessVoucherTemplate requireTemplateRow(BusinessVoucherTemplateMapper.TemplateRow row,
        String tenantCode) {
        if (row == null) throw new BusinessException(4402, "未找到凭证模板", HttpStatus.NOT_FOUND);
        return toTemplate(row, tenantCode);
    }

    private BusinessVoucherTemplate requireTemplate(long templateId, String tenantCode) {
        BusinessVoucherTemplate template = repository.findById(templateId)
            .orElseThrow(() -> new BusinessException(4402, "未找到凭证模板", HttpStatus.NOT_FOUND));
        if (!template.tenantCode().equals(tenantCode)) {
            throw new BusinessException(4404, "不能访问其他企业的凭证模板", HttpStatus.FORBIDDEN);
        }
        return template;
    }

    private boolean hasDefaultTemplate(VoucherBusinessScope scope, VoucherTemplateCommand command,
        long excludedTemplateId) {
        return findTemplates(scope).stream().anyMatch(template -> isConflictingDefault(template, command,
            excludedTemplateId));
    }

    private boolean hasDefaultTemplate(VoucherTemplateCommand command, long excludedTemplateId) {
        return repository.findByTenant(command.tenantCode()).stream()
            .anyMatch(template -> isConflictingDefault(template, command, excludedTemplateId));
    }

    private boolean isConflictingDefault(BusinessVoucherTemplate template, VoucherTemplateCommand command,
        long excludedTemplateId) {
        return template.templateId() != excludedTemplateId
            && template.businessModule().equals(command.businessModule())
            && template.businessType().equals(command.businessType())
            && template.defaultTemplate() && template.enabled() && !template.archived();
    }

    private Optional<BusinessVoucherTemplate> matchTemplates(List<BusinessVoucherTemplate> templates,
        String businessModule, String businessType, Map<String, String> businessData) {
        Optional<BusinessVoucherTemplate> specific = templates.stream()
            .filter(template -> template.businessModule().equals(businessModule))
            .filter(template -> template.businessType().equals(businessType))
            .filter(BusinessVoucherTemplate::enabled)
            .filter(template -> !template.archived())
            .filter(template -> !template.matchCondition().isEmpty())
            .filter(template -> template.matchCondition().entrySet().stream()
                .allMatch(condition -> condition.getValue().equals(businessData.get(condition.getKey()))))
            .max(Comparator.comparingInt(template -> template.matchCondition().size()));
        if (specific.isPresent()) return specific;
        return templates.stream()
            .filter(template -> template.businessModule().equals(businessModule))
            .filter(template -> template.businessType().equals(businessType))
            .filter(BusinessVoucherTemplate::defaultTemplate)
            .filter(BusinessVoucherTemplate::enabled)
            .filter(template -> !template.archived())
            .findFirst();
    }

    private VoucherGenerationSnapshot insertSnapshot(AssetBusinessScope scope, VoucherGenerationSnapshot candidate,
        String templateSnapshotJson) {
        BusinessVoucherTemplateMapper.SnapshotRow row = toSnapshotRow(candidate, templateSnapshotJson);
        requireOne(mapper.insertSnapshot(scope, row), "凭证生成快照创建");
        return toSnapshot(row, candidate.tenantCode());
    }

    private VoucherGenerationSnapshot insertSnapshot(FundBusinessScope scope, VoucherGenerationSnapshot candidate,
        String templateSnapshotJson) {
        BusinessVoucherTemplateMapper.SnapshotRow row = toSnapshotRow(candidate, templateSnapshotJson);
        requireOne(mapper.insertSnapshot(scope, row), "凭证生成快照创建");
        return toSnapshot(row, candidate.tenantCode());
    }

    private BusinessVoucherTemplateMapper.SnapshotRow toSnapshotRow(VoucherGenerationSnapshot snapshot,
        String templateSnapshotJson) {
        BusinessVoucherTemplateMapper.SnapshotRow row = new BusinessVoucherTemplateMapper.SnapshotRow();
        row.voucherId = snapshot.voucherId();
        row.templateId = snapshot.templateId();
        row.templateName = snapshot.templateName();
        row.businessType = snapshot.businessType();
        row.businessId = snapshot.businessId();
        row.templateSnapshotJson = templateSnapshotJson;
        row.businessSnapshotJson = writeJson(snapshot.businessData());
        row.generatedAt = iso(snapshot.createdAt());
        return row;
    }

    private VoucherGenerationSnapshot requireSnapshot(BusinessVoucherTemplateMapper.SnapshotRow row,
        String tenantCode) {
        if (row == null) throw new BusinessException(4403, "未找到凭证生成快照", HttpStatus.NOT_FOUND);
        return toSnapshot(row, tenantCode);
    }

    private VoucherGenerationSnapshot toSnapshot(BusinessVoucherTemplateMapper.SnapshotRow row,
        String tenantCode) {
        JsonNode config = readTree(row.templateSnapshotJson);
        return new VoucherGenerationSnapshot(
            requireLong(row.id, "快照ID"), tenantCode, requireLong(row.voucherId, "凭证ID"),
            requirePresent(row.templateId, "模板ID"), row.templateName, row.businessType,
            requirePresent(row.businessId, "业务ID"), readMap(config, "matchCondition"),
            readMap(config, "subjectMapping"), readMap(config, "subjectDirectionMapping"),
            readMap(config, "dimensionMapping"), readMap(row.businessSnapshotJson),
            parseTime(row.generatedAt), snapshotVersion(config)
        );
    }

    private VoucherGenerationSnapshot.TemplateVersionRef snapshotVersion(JsonNode snapshot) {
        var version = templateVersion(snapshot);
        if (version == null) return null;
        if (!"MAPPING".equals(snapshot.path("templateSourceKind").textValue())) {
            throw new TenantLifecycleFenceException("凭证生成快照版本来源不可核");
        }
        long historyId = positiveVersionNumber(snapshot.get("templateVersionHistoryId"));
        return new VoucherGenerationSnapshot.TemplateVersionRef("MAPPING", Long.toString(historyId),
            Long.toString(version.number()), version.sourcePreset());
    }

    private String templateSnapshot(BusinessVoucherTemplate template, BusinessVoucherTemplateMapper.ChangeRow definition) {
        ObjectNode json = objectMapper.createObjectNode();
        json.put("templateId", template.templateId());
        putNullable(json, "templateName", template.templateName());
        putNullable(json, "templateType", template.templateType());
        putNullable(json, "businessModule", template.businessModule());
        putNullable(json, "businessType", template.businessType());
        json.put("defaultTemplate", template.defaultTemplate());
        json.put("autoGenerateOnSave", template.autoGenerateOnSave());
        json.put("enabled", template.enabled());
        json.put("archived", template.archived());
        json.set("matchCondition", toTree(template.matchCondition()));
        json.set("subjectMapping", toTree(template.subjectMapping()));
        json.set("subjectDirectionMapping", toTree(template.subjectDirectionMapping()));
        json.set("dimensionMapping", toTree(template.dimensionMapping()));
        if (definition != null) {
            var stored = readTree(definition.afterContentJson);
            if (!Objects.equals(definition.templateId, template.templateId()) || !template.equals(readTemplateJson(stored))) {
                throw new TenantLifecycleFenceException("凭证生成所用模板与不可变版本不一致");
            }
            var version = templateVersion(stored);
            if (version == null) throw new TenantLifecycleFenceException("凭证生成所用模板版本不可核");
            json.put("templateSourceKind", "MAPPING");
            json.put("templateVersionHistoryId", Long.toString(requireLong(definition.id, "模板变更ID")));
            putVersion(json, version);
        }
        return writeJson(json);
    }

    private String manualTemplateSnapshot(VoucherGenerationSnapshot snapshot) {
        ObjectNode json = objectMapper.createObjectNode();
        json.put("templateId", 0);
        json.put("templateName", "手工选择");
        json.set("matchCondition", toTree(snapshot.matchCondition()));
        json.set("subjectMapping", toTree(snapshot.subjectMapping()));
        json.set("subjectDirectionMapping", toTree(snapshot.subjectDirectionMapping()));
        json.set("dimensionMapping", toTree(snapshot.dimensionMapping()));
        return writeJson(json);
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException invalid) {
            throw new IllegalStateException("业务凭证JSON序列化失败");
        }
    }

    private JsonNode readTree(String json) {
        try {
            return json == null ? null : objectMapper.readTree(json);
        } catch (JsonProcessingException invalid) {
            throw new IllegalStateException("业务凭证JSON读取失败");
        }
    }

    private Map<String, String> readMap(JsonNode config, String field) {
        JsonNode value = config == null ? null : config.get(field);
        if (value == null || value.isNull()) return null;
        return objectMapper.convertValue(value, STRING_MAP);
    }

    private Map<String, String> readMap(String json) {
        JsonNode node = readTree(json);
        if (node == null || node.isNull()) return null;
        return objectMapper.convertValue(node, STRING_MAP);
    }

    private JsonNode toTree(Object value) {
        return objectMapper.valueToTree(value);
    }

    private void putNullable(ObjectNode node, String name, String value) {
        if (value == null) node.putNull(name);
        else node.put(name, value);
    }

    private BusinessVoucherTemplate toTemplate(BusinessVoucherTemplateMapper.TemplateRow row,
        String tenantCode) {
        return new BusinessVoucherTemplate(
            requireLong(row.id, "模板ID"), tenantCode, row.templateName, row.templateType, row.businessModule,
            row.businessType, requireFlag(row.isDefault), requireFlag(row.autoGenerateOnSave),
            requireFlag(row.status), requireFlag(row.archived), readMap(row.matchConditionJson),
            readMap(row.subjectMappingJson), readMap(row.subjectDirectionMappingJson),
            readMap(row.dimensionMappingJson), parseTime(row.createdAt), parseTime(row.updatedAt)
        );
    }

    private BusinessVoucherTemplateMapper.TemplateRow toRow(BusinessVoucherTemplate template) {
        BusinessVoucherTemplateMapper.TemplateRow row = new BusinessVoucherTemplateMapper.TemplateRow();
        row.id = template.templateId() == 0 ? null : template.templateId();
        row.templateName = template.templateName();
        row.templateType = template.templateType();
        row.businessModule = template.businessModule();
        row.businessType = template.businessType();
        row.matchConditionJson = writeJson(template.matchCondition());
        row.subjectMappingJson = writeJson(template.subjectMapping());
        row.subjectDirectionMappingJson = writeJson(template.subjectDirectionMapping());
        row.dimensionMappingJson = writeJson(template.dimensionMapping());
        row.status = template.enabled() ? 1 : 0;
        row.isDefault = template.defaultTemplate() ? 1 : 0;
        row.autoGenerateOnSave = template.autoGenerateOnSave() ? 1 : 0;
        row.archived = template.archived() ? 1 : 0;
        row.createdAt = iso(template.createdAt());
        row.updatedAt = iso(template.updatedAt());
        return row;
    }

    private VoucherTemplateChangeLog toChange(BusinessVoucherTemplateMapper.ChangeRow row) {
        var after = readTree(row.afterContentJson);
        var version = templateVersion(after);
        return new VoucherTemplateChangeLog(
            requireLong(row.id, "模板变更ID"), requireLong(row.templateId, "模板ID"), row.operationType,
            readTemplateJson(readTree(row.beforeContentJson)), readTemplateJson(after),
            parseTime(row.occurredAt), version == null ? null : Long.toString(version.number()),
            version == null ? null : version.sourcePreset()
        );
    }

    private BusinessVoucherTemplate readTemplateJson(JsonNode json) {
        if (json == null || json.isNull()) return null;
        if (!(json instanceof ObjectNode object)) throw new TenantLifecycleFenceException("凭证模板变更定义不可核");
        var definition = object.deepCopy();
        definition.remove(List.of("templateVersionNo", "sourcePreset"));
        try {
            return objectMapper.treeToValue(definition, BusinessVoucherTemplate.class);
        } catch (JsonProcessingException invalid) {
            throw new IllegalStateException("凭证模板变更JSON读取失败");
        }
    }

    private record TemplateVersion(long number, SourcePreset sourcePreset) { }

    private TemplateVersion templateVersion(JsonNode definition) {
        if (definition == null || !definition.has("templateVersionNo")) return null;
        long number = positiveVersionNumber(definition.get("templateVersionNo"));
        JsonNode source = definition.get("sourcePreset");
        if (source == null || source.isNull()) return new TemplateVersion(number, null);
        if (!source.isObject() || !"PLATFORM".equals(source.path("owner").textValue())
            || !"VOUCHER_MAPPING_PRESET".equals(source.path("recordType").textValue())) {
            throw new TenantLifecycleFenceException("业务凭证模板采用来源不可核");
        }
        return new TemplateVersion(number, new SourcePreset("PLATFORM", "VOUCHER_MAPPING_PRESET",
            Long.toString(positiveVersionNumber(source.get("templateId"))),
            Long.toString(positiveVersionNumber(source.get("versionNo")))));
    }

    private static long positiveVersionNumber(JsonNode value) {
        if (value != null && value.isTextual() && value.textValue().matches("[1-9][0-9]{0,18}")) {
            try { return Long.parseLong(value.textValue()); }
            catch (NumberFormatException invalid) { /* 数值超出持久化身份范围。 */ }
        }
        throw new TenantLifecycleFenceException("业务凭证模板版本标识不可核");
    }

    private void putVersion(ObjectNode definition, TemplateVersion version) {
        definition.put("templateVersionNo", Long.toString(version.number()));
        definition.set("sourcePreset", toTree(version.sourcePreset()));
    }

    private TemplateChangeAuditProof recordChange(VoucherBusinessScope scope, TemplateAuditAction action,
        BusinessVoucherTemplate beforeTemplate, BusinessVoucherTemplate afterTemplate) {
        Instant occurredAt = Instant.now();
        BusinessVoucherTemplateMapper.ChangeRow row = new BusinessVoucherTemplateMapper.ChangeRow();
        row.templateId = afterTemplate.templateId();
        row.operationType = action.operationType;
        row.beforeContentJson = beforeTemplate == null ? null : writeJson(beforeTemplate);
        if (action == TemplateAuditAction.ARCHIVE) {
            row.afterContentJson = writeJson(afterTemplate);
        } else {
            var previousRow = beforeTemplate == null ? null : mapper.findLatestDefinition(scope, afterTemplate.templateId());
            var previous = previousRow == null ? null : templateVersion(readTree(previousRow.afterContentJson));
            if (previousRow != null && previous == null) throw new TenantLifecycleFenceException("原模板版本不可核");
            ObjectNode definition = objectMapper.valueToTree(afterTemplate);
            putVersion(definition, previous == null ? new TemplateVersion(1, null)
                : new TemplateVersion(Math.incrementExact(previous.number()), previous.sourcePreset()));
            row.afterContentJson = writeJson(definition);
        }
        row.occurredAt = iso(LocalDateTime.ofInstant(occurredAt, ZoneId.systemDefault()));
        JwtUserPrincipal principal = currentPrincipalOrNull();
        if (principal != null && principal.userId() > 0) {
            row.operatorUserId = principal.userId();
            row.operatorUsername = principal.username();
        }
        requireOne(mapper.insertChange(scope, row), "凭证模板变更记录");
        requireGeneratedKey(row.id, "凭证模板变更记录");
        var written = mapper.findChange(scope, row.templateId, row.id);
        if (written == null || !row.id.equals(written.id) || !row.templateId.equals(written.templateId)
            || !row.operationType.equals(written.operationType)
            || !Objects.equals(row.operatorUserId, written.operatorUserId)
            || !Objects.equals(row.operatorUsername, written.operatorUsername)
            || !row.occurredAt.equals(written.occurredAt)
            || !Objects.equals(readTree(row.beforeContentJson), readTree(written.beforeContentJson))
            || !Objects.equals(readTree(row.afterContentJson), readTree(written.afterContentJson))) {
            throw new TenantLifecycleFenceException("凭证模板变更记录写入与实际读回不一致");
        }
        return new TemplateChangeAuditProof(scope, action, written, occurredAt);
    }

    private void requireAuditDependencies(BusinessAuditAppendScope auditScope) {
        if (mapper == null || objectMapper == null || businessAuditWriter == null || auditScope == null) {
            if (auditScope != null) auditScope.close();
            throw new IllegalStateException("业务凭证模板生产写入缺少固定成功审计依赖");
        }
    }

    private TenantBusinessAuditWriter.Context beginAudit(BusinessAuditAppendScope auditScope,
        TemplateAuditAction action, long templateId) {
        return businessAuditWriter.begin(auditScope, action.facts(templateId));
    }

    private BusinessVoucherTemplate requireWrittenTemplate(VoucherBusinessScope scope, BusinessVoucherTemplate expected) {
        var row = mapper.findTemplate(scope, expected.templateId());
        if (row == null) throw new TenantLifecycleFenceException("凭证模板写入后未读回目标行");
        BusinessVoucherTemplate written = toTemplate(row, scope.getTenantCode());
        if (!expected.equals(written)) throw new TenantLifecycleFenceException("凭证模板写入与实际读回不一致");
        return written;
    }

    private static final class TemplateCreationAudit implements TransactionSynchronization {
        private boolean appended;

        @Override public void beforeCommit(boolean readOnly) {
            if (readOnly || !appended) throw new TenantLifecycleFenceException("新增凭证模板未完成成功审计");
        }
    }

    private String auditSnapshot(boolean exists, BusinessVoucherTemplate template, boolean success) {
        ObjectNode snapshot = objectMapper.createObjectNode();
        snapshot.put("exists", exists);
        snapshot.put("template_source_kind", "MAPPING");
        snapshot.put("template_id", template.templateId());
        if (exists) {
            putNullable(snapshot, "template_name", template.templateName());
            putNullable(snapshot, "template_type", template.templateType());
            putNullable(snapshot, "business_module", template.businessModule());
            putNullable(snapshot, "business_type", template.businessType());
            snapshot.put("default_template", template.defaultTemplate());
            snapshot.put("auto_generate_on_save", template.autoGenerateOnSave());
            snapshot.put("enabled", template.enabled());
            snapshot.put("archived", template.archived());
            snapshot.set("match_condition", toTree(template.matchCondition()));
            snapshot.set("subject_mapping", toTree(template.subjectMapping()));
            snapshot.set("subject_direction_mapping", toTree(template.subjectDirectionMapping()));
            snapshot.set("dimension_mapping", toTree(template.dimensionMapping()));
            putNullable(snapshot, "created_at", iso(template.createdAt()));
            putNullable(snapshot, "updated_at", iso(template.updatedAt()));
        }
        if (success) snapshot.put("operation_result", "SUCCESS");
        return writeJson(snapshot);
    }

    /** 仅由写入并读回的MAPPING模板变更签发。 */
    public static final class TemplateChangeAuditProof {
        private final Thread owner = Thread.currentThread();
        private final VoucherBusinessScope sourceScope;
        private final VoucherBusinessAction requiredAction;
        private final TenantBusinessAuditWriter.ActionFacts facts;
        private final long operatorUserId;
        private final AuditEventIdentity identity;
        private final String occurredAtIso;
        private boolean claimed;

        private TemplateChangeAuditProof(VoucherBusinessScope sourceScope, TemplateAuditAction action,
            BusinessVoucherTemplateMapper.ChangeRow written, Instant occurredAt) {
            this.sourceScope = sourceScope;
            this.requiredAction = action.requiredAction;
            this.facts = action.facts(written.templateId);
            this.operatorUserId = requireLong(written.operatorUserId, "模板变更操作人ID");
            this.identity = new AuditEventIdentity("voucher.mapping-template-change.v1", written.id.toString(), null);
            this.occurredAtIso = occurredAt.truncatedTo(ChronoUnit.SECONDS).toString();
        }

        public VoucherBusinessScope sourceScope() { return sourceScope; }
        public VoucherBusinessAction requiredAction() { return requiredAction; }
        public String occurredAtIso() { return occurredAtIso; }

        public boolean matches(String actionType, String targetType, String targetCode, Long operatorUserId) {
            return facts.actionType().equals(actionType) && facts.targetType().equals(targetType)
                && facts.targetCode().equals(targetCode) && Long.valueOf(this.operatorUserId).equals(operatorUserId);
        }

        public AuditEventIdentity claimAuditSource() {
            if (Thread.currentThread() != owner || claimed) {
                throw new IllegalStateException("凭证模板变更审计来源不可重复或跨线程使用");
            }
            sourceScope.checkCurrentAction();
            claimed = true;
            return identity;
        }
    }

    private enum TemplateAuditAction {
        CREATE("BUSINESS_TEMPLATE_CREATE", "创建业务凭证模板", "创建", VoucherBusinessAction.BUSINESS_TEMPLATE_CREATE),
        UPDATE("BUSINESS_TEMPLATE_UPDATE", "修改业务凭证模板", "修改", VoucherBusinessAction.BUSINESS_TEMPLATE_EDIT),
        ARCHIVE("BUSINESS_TEMPLATE_ARCHIVE", "归档业务凭证模板", "归档", VoucherBusinessAction.BUSINESS_TEMPLATE_EDIT);

        private final String actionType;
        private final String changeSummary;
        private final String operationType;
        private final VoucherBusinessAction requiredAction;

        TemplateAuditAction(String actionType, String changeSummary, String operationType, VoucherBusinessAction requiredAction) {
            this.actionType = actionType;
            this.changeSummary = changeSummary;
            this.operationType = operationType;
            this.requiredAction = requiredAction;
        }

        private TenantBusinessAuditWriter.ActionFacts facts(long templateId) {
            return new TenantBusinessAuditWriter.ActionFacts("07", actionType, "业务凭证模板",
                "MAPPING:" + templateId, changeSummary);
        }
    }

    private JwtUserPrincipal currentPrincipalOrNull() {
        if (permissionService == null) return null;
        try {
            return permissionService.currentPrincipal();
        } catch (BusinessException unauthenticated) {
            return null;
        }
    }

    private BusinessVoucherTemplate withStoredValues(BusinessVoucherTemplate template, long id, LocalDateTime updatedAt) {
        return new BusinessVoucherTemplate(id, template.tenantCode(), template.templateName(), template.templateType(),
            template.businessModule(), template.businessType(), template.defaultTemplate(),
            template.autoGenerateOnSave(), template.enabled(), template.archived(), template.matchCondition(),
            template.subjectMapping(), template.subjectDirectionMapping(), template.dimensionMapping(),
            template.createdAt(), updatedAt);
    }

    private void requireTenant(VoucherBusinessScope scope, String requestedTenantCode) {
        if (scope == null || !scope.getTenantCode().equals(requestedTenantCode)) {
            throw new BusinessException(4404, "不能访问其他企业的凭证模板", HttpStatus.FORBIDDEN);
        }
    }

    private static void requireLegacyTemplateCommand(VoucherTemplateCommand command) {
        if ("FORMAL_BUSINESS".equals(command.templateType())) {
            throw new IllegalArgumentException("正式业务凭证模板须使用专用入口");
        }
    }

    private void requireLegacyFixture() {
        if (mapper != null) throw missingTrustedScope();
    }

    private IllegalStateException missingTrustedScope() {
        return new IllegalStateException("业务凭证生产持久化必须通过可信固定表作用域");
    }

    private BusinessException defaultTemplateConflict() {
        return new BusinessException(4401, "同一适用业务只能设置一个默认模板", HttpStatus.BAD_REQUEST);
    }

    private static void requireOne(int affected, String operation) {
        if (affected != 1) throw new IllegalStateException(operation + "受影响行数不是1");
    }

    private static void requireGeneratedKey(Long id, String entity) {
        if (id == null || id <= 0) throw new IllegalStateException(entity + "未取得数据库生成主键");
    }

    private static long requireLong(Long value, String field) {
        if (value == null || value <= 0) throw new IllegalStateException(field + "缺少有效值");
        return value;
    }

    private static long requirePresent(Long value, String field) {
        if (value == null) throw new IllegalStateException(field + "缺少有效值");
        return value;
    }

    private static boolean requireFlag(Integer value) {
        if (value == null || (value != 0 && value != 1)) throw new IllegalStateException("凭证模板状态列无效");
        return value == 1;
    }

    private static String iso(LocalDateTime value) {
        return value == null ? null : value.toString();
    }

    private static LocalDateTime parseTime(String value) {
        return value == null ? null : LocalDateTime.parse(value);
    }

    private void recordChange(String operationType, BusinessVoucherTemplate beforeTemplate,
        BusinessVoucherTemplate afterTemplate) {
        repository.saveChange(new VoucherTemplateChangeLog(
            repository.nextChangeId(), afterTemplate.templateId(), operationType, beforeTemplate, afterTemplate,
            LocalDateTime.now()
        ));
    }

    private void guard(String tenantCode) {
        if (lifecycleWriteGuard != null) lifecycleWriteGuard.lockForEnabledTenant(tenantCode);
    }
}
