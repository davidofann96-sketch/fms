package com.fms.businessvoucher;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fms.audit.TenantBusinessAuditWriter;
import com.fms.audit.TenantBusinessAuditWriter.ActionFacts;
import com.fms.auth.PlatformIdentityAuthorizationReader;
import com.fms.common.exception.BusinessException;
import com.fms.security.JwtUserPrincipal;
import com.fms.security.PermissionService;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantService.ProvisioningContext;
import com.fms.tenant.TenantTableRouteService;
import com.fms.tenant.TenantTableRouteService.BusinessWriteRoute;
import com.fms.tenant.TenantTableRouteService.PeriodBusinessScope;
import com.fms.tenant.TenantTableRouteService.VoucherBusinessAction;
import com.fms.tenant.TenantTableRouteService.VoucherBusinessScope;
import com.fms.voucher.VoucherCoreMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(isolation = Isolation.READ_COMMITTED)
public class FormalVoucherTemplateService {
    private static final String PRESET_TYPE = "VOUCHER_MAPPING_PRESET";
    private static final String ADOPT = "FORMAL_ADOPT";
    private static final String UPDATE = "FORMAL_UPDATE";
    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Shanghai");

    private final FormalVoucherTemplateMapper mapper;
    private final FormalVoucherPresetService presets;
    private final VoucherCoreMapper voucherTypes;
    private final TenantTableRouteService routes;
    private final PermissionService permissions;
    private final TenantBusinessAuditWriter auditWriter;
    private final ObjectMapper json;
    private SqlSessionTemplate initializationSessions;
    private PlatformIdentityAuthorizationReader creationIdentities;

    public FormalVoucherTemplateService(FormalVoucherTemplateMapper mapper, FormalVoucherPresetService presets,
        VoucherCoreMapper voucherTypes, TenantTableRouteService routes, PermissionService permissions,
        TenantBusinessAuditWriter auditWriter, ObjectMapper json) {
        this.mapper = mapper;
        this.presets = presets;
        this.voucherTypes = voucherTypes;
        this.routes = routes;
        this.permissions = permissions;
        this.auditWriter = auditWriter;
        this.json = json;
    }

    public record SourcePreset(String owner, String recordType, String presetId, String sourceVersionNo, String sourceRevision) { }
    public record Result(String templateId, String templateVersionNo, SourcePreset sourcePreset) { }
    public record View(String templateId, String templateVersionNo, SourcePreset sourcePreset,
        FormalVoucherTemplateDefinition definition) { }

    public record ProvisionedTemplate(String templateCode, Result result, String historyId) { }

    @Autowired
    void bindCreationSource(SqlSessionTemplate sessions, PlatformIdentityAuthorizationReader identities) {
        this.initializationSessions = sessions;
        this.creationIdentities = identities;
    }

    /** 由01父事务使用已冻结的正式来源；模板、采用历史和父事务结果共同提交。 */
    @Transactional(propagation = Propagation.MANDATORY, isolation = Isolation.READ_COMMITTED)
    public List<ProvisionedTemplate> copyPresetsForProvisioning(ProvisioningContext context) {
        ProvisioningContext.requireForMapper(context);
        var frozenSources = context.getLockedProvisioningVoucherTemplates();
        if (initializationSessions == null || creationIdentities == null || frozenSources.isEmpty()) {
            throw invalidStored();
        }
        var environment = initializationSessions.getSqlSessionFactory().getConfiguration().getEnvironment();
        if (environment == null || !(environment.getTransactionFactory() instanceof SpringManagedTransactionFactory)) {
            throw invalidStored();
        }
        context.requireMapperSource(environment.getDataSource());
        context.assertBound(initializationSessions.getConnection());
        var actor = creationIdentities.requireCurrentTenantCreationActor(true);
        if (!Objects.equals(actor.userId(), context.getCreatedByUserId())) throw invalidStored();

        var templates = initializationSessions.getMapper(FormalVoucherTemplateMapper.class);
        if (!templates.listForProvisioning(context).isEmpty()) throw invalidStored();
        var enabledTypes = initializationSessions.getMapper(VoucherCoreMapper.class).queryProvisioningTypeRows(context).stream()
            .filter(row -> Integer.valueOf(1).equals(row.enabled)).map(row -> row.typeCode).collect(java.util.stream.Collectors.toSet());
        var selectedSources = new ArrayList<FormalVoucherPresetService.Preset>();
        var ids = new HashSet<String>();
        var codes = new HashSet<String>();
        for (var frozen : frozenSources) {
            if (frozen == null || !ids.add(frozen.presetId()) || !codes.add(frozen.templateCode())) throw invalidStored();
            var selected = presets.lockSelectable(positive(frozen.presetId(), "presetId"),
                positive(frozen.sourceVersionNo(), "sourceVersionNo"), positive(frozen.sourceRevision(), "expectedSourceRevision"));
            if (!frozen.equals(selected) || !enabledTypes.contains(selected.definition().voucherTypeCode())) {
                throw FormalVoucherTemplateDefinition.conflict("企业初始化所选模板版本或凭证类型已失效，请重新选择");
            }
            selectedSources.add(selected);
        }

        String now = LocalDateTime.now(BUSINESS_ZONE).toString();
        String parentOperation = context.getOperationId();
        var copies = new ArrayList<ProvisionedTemplate>();
        for (var selected : selectedSources) {
            var row = new FormalVoucherTemplateMapper.TemplateRow();
            row.createdAt = now;
            row.status = 1;
            row.archived = 0;
            applyDefinition(row, selected.definition(), now);
            if (templates.insertForProvisioning(context, row) != 1 || row.id == null || row.id <= 0) throw invalidStored();
            requireWrittenTemplate(row, templates.findForProvisioning(context, row.id));

            var source = new SourcePreset("PLATFORM", PRESET_TYPE, selected.presetId(), selected.sourceVersionNo(), selected.sourceRevision());
            var result = new Result(row.id.toString(), "1", source);
            ObjectNode receipt = history(result, selected.definition());
            // 模板创建记录归01原操作，普通07采用的幂等查询只消费独立的requestKey。
            receipt.put("initializationRequestKey", FormalVoucherTemplateDefinition.requestKey(json.getNodeFactory()
                .textNode("TENANT_INIT:" + parentOperation + ":" + selected.presetId())));
            receipt.put("requestDigest", adoptionDigest(positive(selected.presetId(), "presetId"),
                positive(selected.sourceVersionNo(), "sourceVersionNo"), positive(selected.sourceRevision(), "expectedSourceRevision")));
            receipt.set("requestResult", json.valueToTree(result));
            receipt.put("initializationOperationId", parentOperation);
            var change = changeRow(actor.userId(), actor.username(), row.id, ADOPT, null, receipt, now);
            if (templates.appendForProvisioning(context, change) != 1 || change.id == null || change.id <= 0) throw invalidStored();
            requireWrittenChange(change, templates.findChangeForProvisioning(context, row.id, change.id), null, receipt);
            copies.add(new ProvisionedTemplate(selected.templateCode(), result, change.id.toString()));
        }
        if (templates.listForProvisioning(context).size() != copies.size()
            || !actor.userId().equals(creationIdentities.requireCurrentTenantCreationActor(true).userId())) throw invalidStored();
        context.assertBound(initializationSessions.getConnection());
        return List.copyOf(copies);
    }

    /** 结转采用在08持有的企业排他锁和主事务内落实模板依赖，授权限于本次结转采用。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public ProvisionedTemplate ensureForPeriodAdoption(PeriodBusinessScope scope,
        FormalVoucherPresetService.Preset selected, String requestKey) {
        scope.requireCarryForwardAdoption();
        JwtUserPrincipal actor = permissions.currentPrincipal();
        if (actor.userId() != scope.getCarryForwardAdoptionActor()) throw invalidStored();
        String parentRequestKey = FormalVoucherTemplateDefinition.requestKey(json.getNodeFactory().textNode(requestKey));
        if (selected == null) throw FormalVoucherTemplateDefinition.conflict("结转规则缺少正式业务凭证模板版本");

        // 复核父事务选定的确切平台版本及正文，企业历史与本次规则必须引用同一来源。
        var confirmed = presets.lockSelectable(positive(selected.presetId(), "presetId"),
            positive(selected.sourceVersionNo(), "sourceVersionNo"), positive(selected.sourceRevision(), "expectedSourceRevision"));
        if (!selected.equals(confirmed)) {
            throw FormalVoucherTemplateDefinition.conflict("结转规则所选业务凭证模板已变化，请重新选择");
        }
        var definition = confirmed.definition();
        String typeCode = definition.voucherTypeCode();
        if (!mapper.enabledTypeForPeriod(scope, typeCode).equals(List.of(typeCode))) {
            throw FormalVoucherTemplateDefinition.conflict("结转模板所需的本企业凭证类型不存在或不可用");
        }

        var source = new SourcePreset("PLATFORM", PRESET_TYPE, confirmed.presetId(), confirmed.sourceVersionNo(),
            confirmed.sourceRevision());
        // 独立采用可留下多份同源副本。按真实主档顺序复用首个当前正文一致的版本，保留其历史身份和原编辑。
        for (var candidate : mapper.currentForPeriod(scope, source)) {
            if (candidate.templateId == null || candidate.templateId <= 0) throw invalidStored();
            var current = view(candidate, candidate.templateId);
            if (!source.equals(current.sourcePreset()) || !Objects.equals(candidate.templateName, current.definition().templateName())
                || !Objects.equals(candidate.businessModule, current.definition().businessModule())
                || !Objects.equals(candidate.businessType, current.definition().businessType())) throw invalidStored();
            if (definition.equals(current.definition())) {
                scope.checkCurrentAction();
                return new ProvisionedTemplate(confirmed.templateCode(),
                    new Result(current.templateId(), current.templateVersionNo(), current.sourcePreset()), candidate.id.toString());
            }
        }

        String now = LocalDateTime.now(BUSINESS_ZONE).toString();
        var row = new FormalVoucherTemplateMapper.TemplateRow();
        row.createdAt = now;
        row.status = 1;
        row.archived = 0;
        applyDefinition(row, definition, now);
        if (mapper.insertForPeriod(scope, row) != 1 || row.id == null || row.id <= 0) throw invalidStored();
        requireWrittenTemplate(row, mapper.findForPeriod(scope, row.id));

        var result = new Result(row.id.toString(), "1", source);
        var adopted = history(result, definition);
        // 父请求在08收口。独立字段让同一操作者的07普通采用原键只匹配自己的收据。
        adopted.put("periodAdoptionRequestKey", parentRequestKey);
        adopted.set("requestResult", json.valueToTree(result));
        var change = changeRow(actor.userId(), actor.username(), row.id, ADOPT, null, adopted, now);
        if (mapper.appendForPeriod(scope, change) != 1 || change.id == null || change.id <= 0) throw invalidStored();
        requireWrittenChange(change, mapper.findChangeForPeriod(scope, row.id, change.id), null, adopted);
        var audit = auditWriter.begin(routes.currentHomeBusinessAuditAppend(scope), new ActionFacts("07", ADOPT,
            "正式业务凭证模板", "MAPPING:" + row.id, "期间结转采用平台业务凭证模板"));
        audit.appendSuccess("{}", adopted.toString());
        scope.checkCurrentAction();
        return new ProvisionedTemplate(confirmed.templateCode(), result, change.id.toString());
    }

    /** 结转规则复用只核其原本企模板版本，企业后续编辑不改变历史依赖。 */
    public void requireManualPeriodTemplate(PeriodBusinessScope scope, FormalVoucherPresetService.Preset preset,
        JsonNode reference) {
        scope.requireManualCarryForwardInitialization();
        if (preset == null || !"MAPPING".equals(reference.path("sourceKind").textValue())) throw invalidStored();
        long templateId = positive(reference.path("templateId").textValue(), "templateId");
        long historyId = positive(reference.path("historyId").textValue(), "historyId");
        var master = mapper.findForPeriod(scope, templateId);
        var change = mapper.findChangeForPeriod(scope, templateId, historyId);
        if (master == null || change == null || !Long.valueOf(templateId).equals(master.id)) throw invalidStored();
        var version = view(change, templateId);
        var expected = new SourcePreset("PLATFORM", PRESET_TYPE, preset.presetId(), preset.sourceVersionNo(), preset.sourceRevision());
        if (!Objects.equals(version.templateVersionNo(), reference.path("templateVersionNo").textValue())
            || !expected.equals(version.sourcePreset()) || !preset.definition().equals(version.definition())) {
            throw FormalVoucherTemplateDefinition.conflict("已有结转规则的企业凭证模板版本与本次来源不符");
        }
        scope.checkCurrentAction();
    }

    public List<FormalVoucherPresetService.Preset> selectablePresets() {
        try (VoucherBusinessScope scope = readScope()) {
            var enabledCodes = voucherTypes.findTypeRows(scope).stream()
                .filter(row -> Integer.valueOf(1).equals(row.enabled)).map(row -> row.typeCode)
                .collect(java.util.stream.Collectors.toSet());
            var result = presets.listSelectable().stream()
                .filter(preset -> enabledCodes.contains(preset.definition().voucherTypeCode())).toList();
            scope.checkCurrentAction();
            return result;
        }
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public List<FormalVoucherPresetService.Preset> captureForInitialization(VoucherBusinessScope scope, List<String> templateCodes) {
        scope.requireInitializationVoucherMapper(initializationSessions);
        var result = templateCodes.stream().map(code -> lockForInitialization(presets.currentForAdoption(code))).toList();
        scope.checkCurrentAction();
        return result;
    }

    @Transactional(propagation = Propagation.MANDATORY, isolation = Isolation.READ_COMMITTED)
    public List<ProvisionedTemplate> adoptForInitialization(VoucherBusinessScope scope,
        List<FormalVoucherPresetService.Preset> frozen, String operationId) {
        scope.requireInitializationVoucherMapper(initializationSessions);
        var actor = permissions.currentPrincipal();
        var selected = frozen.stream().map(this::lockForInitialization).toList();
        var copies = new ArrayList<ProvisionedTemplate>(selected.size());
        for (var source : selected) {
            requireEnabledType(scope, source.definition());
            var origin = new SourcePreset("PLATFORM", PRESET_TYPE, source.presetId(), source.sourceVersionNo(), source.sourceRevision());
            var matched = existingInitializationTemplate(scope, source, origin);
            if (matched != null) {
                copies.add(matched);
                continue;
            }
            String now = LocalDateTime.now(BUSINESS_ZONE).toString();
            var row = new FormalVoucherTemplateMapper.TemplateRow();
            row.createdAt = now;
            row.status = 1;
            row.archived = 0;
            applyDefinition(row, source.definition(), now);
            if (mapper.insert(scope, row) != 1 || row.id == null || row.id <= 0) throw invalidStored();
            requireWrittenTemplate(scope, row);
            var result = new Result(row.id.toString(), "1", origin);
            var proof = history(result, source.definition());
            proof.put("initializationOperationId", operationId);
            var change = changeRow(actor.userId(), actor.username(), row.id, ADOPT, null, proof, now);
            if (mapper.append(scope, change) != 1 || change.id == null || change.id <= 0) throw invalidStored();
            requireWrittenChange(change, mapper.findChange(scope, row.id, change.id), null, proof);
            copies.add(new ProvisionedTemplate(source.templateCode(), result, change.id.toString()));
        }
        scope.checkCurrentAction();
        return List.copyOf(copies);
    }

    @Transactional(propagation = Propagation.MANDATORY, isolation = Isolation.READ_COMMITTED)
    public ProvisionedTemplate requireInitializationRuleTemplate(VoucherBusinessScope scope, FormalVoucherPresetService.Preset frozen) {
        scope.requireInitializationVoucherMapper(initializationSessions);
        var source = lockForInitialization(frozen);
        requireEnabledType(scope, source.definition());
        var origin = new SourcePreset("PLATFORM", PRESET_TYPE, source.presetId(), source.sourceVersionNo(), source.sourceRevision());
        var matched = existingInitializationTemplate(scope, source, origin);
        if (matched == null) throw FormalVoucherTemplateDefinition.conflict("规则所需的业务凭证模板尚无相符企业版本");
        scope.checkCurrentAction();
        return matched;
    }

    private ProvisionedTemplate existingInitializationTemplate(VoucherBusinessScope scope,
        FormalVoucherPresetService.Preset source, SourcePreset origin) {
        for (var row : mapper.currentForInitialization(scope, origin)) {
            if (row.templateId == null || row.templateId <= 0 || row.id == null || row.id <= 0) throw invalidStored();
            View actual = view(row, row.templateId);
            var definition = actual.definition();
            if (!origin.equals(actual.sourcePreset())
                || !Objects.equals(row.templateName, definition.templateName())
                || !Objects.equals(row.businessModule, definition.businessModule())
                || !Objects.equals(row.businessType, definition.businessType())) throw invalidStored();
            if (source.definition().equals(definition)) {
                return new ProvisionedTemplate(source.templateCode(),
                    new Result(actual.templateId(), actual.templateVersionNo(), actual.sourcePreset()), row.id.toString());
            }
        }
        return null;
    }

    private FormalVoucherPresetService.Preset lockForInitialization(FormalVoucherPresetService.Preset frozen) {
        var actual = presets.lockSelectable(positive(frozen.presetId(), "presetId"),
            positive(frozen.sourceVersionNo(), "sourceVersionNo"), positive(frozen.sourceRevision(), "expectedSourceRevision"));
        if (!frozen.equals(actual)) {
            throw FormalVoucherTemplateDefinition.conflict("所选业务凭证模板的版本或正文已变化");
        }
        return actual;
    }

    public List<View> list() {
        try (VoucherBusinessScope scope = readScope()) {
            var result = mapper.listCurrent(scope).stream().map(row -> readCurrent(scope, row)).toList();
            scope.checkCurrentAction();
            return result;
        }
    }

    public View version(String templateId, String versionNo) {
        long id = positive(templateId, "templateId");
        String number = Long.toString(positive(versionNo, "versionNo"));
        try (VoucherBusinessScope scope = readScope()) {
            requireTemplate(scope, id);
            var row = mapper.version(scope, id, number);
            if (row == null) throw notFound();
            View result = view(row, id);
            if (!number.equals(result.templateVersionNo())) throw invalidStored();
            scope.checkCurrentAction();
            return result;
        }
    }

    public Result adopt(byte[] request) {
        JsonNode input = FormalVoucherTemplateDefinition.readRequest(json, request);
        FormalVoucherTemplateDefinition.requireFields(input,
            Set.of("requestKey", "presetId", "sourceVersionNo", "expectedSourceRevision"));
        String key = FormalVoucherTemplateDefinition.requestKey(input.get("requestKey"));
        long presetId = FormalVoucherTemplateDefinition.id(input.get("presetId"), "presetId");
        long sourceVersion = FormalVoucherTemplateDefinition.id(input.get("sourceVersionNo"), "sourceVersionNo");
        long sourceRevision = FormalVoucherTemplateDefinition.id(input.get("expectedSourceRevision"), "expectedSourceRevision");
        String digest = adoptionDigest(presetId, sourceVersion, sourceRevision);
        BusinessWriteRoute route = routes.currentExclusiveWrite();
        try (VoucherBusinessScope scope = routes.currentVoucherBusiness(route, VoucherBusinessAction.FORMAL_TEMPLATE_ADOPT)) {
            JwtUserPrincipal actor = permissions.currentPrincipal();
            var previous = mapper.findAdoptions(scope, actor.userId(), key);
            if (!previous.isEmpty()) {
                if (previous.size() != 1) throw invalidStored();
                Result result = replay(previous.getFirst(), actor.userId(), key, digest);
                scope.checkCurrentAction();
                return result;
            }

            var selected = presets.lockSelectable(presetId, sourceVersion, sourceRevision);
            if (!Long.toString(presetId).equals(selected.presetId()) || !Long.toString(sourceVersion).equals(selected.sourceVersionNo())
                || !Long.toString(sourceRevision).equals(selected.sourceRevision())) throw invalidStored();
            var definition = selected.definition();
            requireEnabledType(scope, definition);
            String now = LocalDateTime.now(BUSINESS_ZONE).toString();
            var row = new FormalVoucherTemplateMapper.TemplateRow();
            row.createdAt = now;
            row.status = 1;
            row.archived = 0;
            applyDefinition(row, definition, now);
            if (mapper.insert(scope, row) != 1 || row.id == null || row.id <= 0) throw invalidStored();
            requireWrittenTemplate(scope, row);

            SourcePreset source = new SourcePreset("PLATFORM", PRESET_TYPE, selected.presetId(), selected.sourceVersionNo(),
                selected.sourceRevision());
            Result result = new Result(row.id.toString(), "1", source);
            ObjectNode definitionHistory = history(result, definition);
            ObjectNode adopted = definitionHistory.deepCopy();
            adopted.put("requestKey", key);
            adopted.put("requestDigest", digest);
            adopted.set("requestResult", json.valueToTree(result));
            append(scope, route, actor, row.id, ADOPT, null, adopted, definitionHistory, now);
            return result;
        }
    }

    public Result update(String templateId, byte[] request) {
        long id = positive(templateId, "templateId");
        JsonNode input = FormalVoucherTemplateDefinition.readRequest(json, request);
        FormalVoucherTemplateDefinition.requireFields(input, Set.of("expectedVersionNo", "definition"));
        long expected = FormalVoucherTemplateDefinition.id(input.get("expectedVersionNo"), "expectedVersionNo");
        var definition = FormalVoucherTemplateDefinition.fromRequest(input.get("definition"));
        BusinessWriteRoute route = routes.currentExclusiveWrite();
        try (VoucherBusinessScope scope = routes.currentVoucherBusiness(route, VoucherBusinessAction.FORMAL_TEMPLATE_EDIT)) {
            var row = requireTemplate(scope, id);
            var current = readCurrent(scope, row);
            if (row.archived != 0 || !Long.toString(expected).equals(current.templateVersionNo())) {
                throw FormalVoucherTemplateDefinition.conflict("业务模板已变化，请刷新后重试");
            }
            requireEnabledType(scope, definition);
            if (definition.equals(current.definition())) {
                scope.checkCurrentAction();
                return new Result(current.templateId(), current.templateVersionNo(), current.sourcePreset());
            }
            Result result = new Result(current.templateId(), Long.toString(Math.incrementExact(expected)), current.sourcePreset());
            ObjectNode before = history(new Result(current.templateId(), current.templateVersionNo(), current.sourcePreset()),
                current.definition());
            ObjectNode after = history(result, definition);
            String now = LocalDateTime.now(BUSINESS_ZONE).toString();
            applyDefinition(row, definition, now);
            if (mapper.update(scope, row) != 1) throw invalidStored();
            requireWrittenTemplate(scope, row);
            append(scope, route, permissions.currentPrincipal(), id, UPDATE, before, after, after, now);
            return result;
        }
    }

    private VoucherBusinessScope readScope() {
        return routes.currentVoucherBusiness(permissions.currentPrincipal().tenantCode(), VoucherBusinessAction.FORMAL_TEMPLATE_VIEW);
    }

    private void requireEnabledType(VoucherBusinessScope scope, FormalVoucherTemplateDefinition definition) {
        String code = definition.voucherTypeCode();
        if (voucherTypes.findTypeRow(scope, code)
            .filter(row -> code.equals(row.typeCode) && Integer.valueOf(1).equals(row.enabled)).isEmpty()) {
            throw new IllegalArgumentException("本企业凭证类型不存在或不可用");
        }
    }

    private FormalVoucherTemplateMapper.TemplateRow requireTemplate(VoucherBusinessScope scope, long id) {
        var row = mapper.find(scope, id);
        if (row == null) throw notFound();
        if (!Long.valueOf(id).equals(row.id) || !bit(row.status) || !bit(row.archived)) throw invalidStored();
        return row;
    }

    private View readCurrent(VoucherBusinessScope scope, FormalVoucherTemplateMapper.TemplateRow row) {
        if (row.id == null || row.id <= 0 || !bit(row.status) || !bit(row.archived)) throw invalidStored();
        View version = view(mapper.latest(scope, row.id), row.id);
        var definition = version.definition();
        if (!Objects.equals(row.templateName, definition.templateName()) || !Objects.equals(row.businessModule, definition.businessModule())
            || !Objects.equals(row.businessType, definition.businessType())) throw invalidStored();
        return version;
    }

    private View view(FormalVoucherTemplateMapper.ChangeRow row, long id) {
        if (row == null || row.id == null || row.id <= 0 || !Long.valueOf(id).equals(row.templateId)
            || !ADOPT.equals(row.operationType) && !UPDATE.equals(row.operationType)) throw invalidStored();
        JsonNode history = readHistory(row.afterContentJson);
        try {
            String version = Long.toString(FormalVoucherTemplateDefinition.id(history.get("templateVersionNo"), "templateVersionNo"));
            JsonNode source = history.path("sourcePreset");
            if (!"PLATFORM".equals(source.path("owner").textValue()) || !PRESET_TYPE.equals(source.path("recordType").textValue())) {
                throw invalidStored();
            }
            SourcePreset preset = new SourcePreset("PLATFORM", PRESET_TYPE, sourceId(source, "presetId"),
                sourceId(source, "sourceVersionNo"), sourceId(source, "sourceRevision"));
            return new View(Long.toString(id), version, preset, FormalVoucherTemplateDefinition.fromStored(history.get("definition")));
        } catch (IllegalArgumentException failure) { throw invalidStored(); }
    }

    private Result replay(FormalVoucherTemplateMapper.ChangeRow row, long operator, String key, String digest) {
        if (!Long.valueOf(operator).equals(row.operatorUserId) || !ADOPT.equals(row.operationType)
            || row.templateId == null || row.templateId <= 0) throw invalidStored();
        JsonNode stored = readHistory(row.afterContentJson);
        if (!key.equals(stored.path("requestKey").textValue())) throw invalidStored();
        String originalDigest = stored.path("requestDigest").textValue();
        if (originalDigest == null || !originalDigest.matches("[0-9a-f]{64}")) throw invalidStored();
        if (!digest.equals(originalDigest)) throw FormalVoucherTemplateDefinition.conflict("原采用请求键已用于不同输入");
        View original = view(row, row.templateId);
        Result result = new Result(original.templateId(), original.templateVersionNo(), original.sourcePreset());
        if (!"1".equals(result.templateVersionNo()) || !json.valueToTree(result).equals(stored.get("requestResult"))) throw invalidStored();
        return result;
    }

    private void append(VoucherBusinessScope scope, BusinessWriteRoute route, JwtUserPrincipal actor, long id, String operation,
        ObjectNode before, ObjectNode persisted, ObjectNode after, String now) {
        var record = changeRow(actor.userId(), actor.username(), id, operation, before, persisted, now);
        if (mapper.append(scope, record) != 1 || record.id == null || record.id <= 0) throw invalidStored();
        requireWrittenChange(record, mapper.findChange(scope, id, record.id), before, persisted);
        scope.checkCurrentAction();
        var audit = auditWriter.begin(routes.currentHomeBusinessAuditAppend(route), new ActionFacts("07", operation,
            "正式业务凭证模板", "MAPPING:" + id, ADOPT.equals(operation) ? "采用平台业务凭证模板" : "修改业务凭证展示定义"));
        audit.appendSuccess(before == null ? "{}" : before.toString(), after.toString());
    }

    private static FormalVoucherTemplateMapper.ChangeRow changeRow(long operatorId, String operatorUsername, long templateId,
        String operation, ObjectNode before, ObjectNode after, String now) {
        var record = new FormalVoucherTemplateMapper.ChangeRow();
        record.templateId = templateId;
        record.operatorUserId = operatorId;
        record.operatorUsername = operatorUsername;
        record.operationType = operation;
        record.beforeContentJson = before == null ? null : before.toString();
        record.afterContentJson = after.toString();
        record.occurredAt = now;
        return record;
    }

    private void requireWrittenChange(FormalVoucherTemplateMapper.ChangeRow record, FormalVoucherTemplateMapper.ChangeRow read,
        ObjectNode before, ObjectNode persisted) {
        if (read == null || !record.id.equals(read.id) || !record.templateId.equals(read.templateId)
            || !record.operatorUserId.equals(read.operatorUserId) || !Objects.equals(record.operatorUsername, read.operatorUsername)
            || !record.operationType.equals(read.operationType) || !record.occurredAt.equals(read.occurredAt)
            || !Objects.equals(before, read.beforeContentJson == null ? null : readHistory(read.beforeContentJson))
            || !persisted.equals(readHistory(read.afterContentJson))) throw invalidStored();
    }

    private void requireWrittenTemplate(VoucherBusinessScope scope, FormalVoucherTemplateMapper.TemplateRow expected) {
        requireWrittenTemplate(expected, requireTemplate(scope, expected.id));
    }

    private static void requireWrittenTemplate(FormalVoucherTemplateMapper.TemplateRow expected, FormalVoucherTemplateMapper.TemplateRow actual) {
        if (actual == null || !Objects.equals(actual.id, expected.id) || !Objects.equals(actual.templateName, expected.templateName)
            || !Objects.equals(actual.businessModule, expected.businessModule)
            || !Objects.equals(actual.businessType, expected.businessType) || !Objects.equals(actual.status, expected.status)
            || !Objects.equals(actual.archived, expected.archived) || !Objects.equals(actual.createdAt, expected.createdAt)
            || !Objects.equals(actual.updatedAt, expected.updatedAt)) throw invalidStored();
    }

    private static void applyDefinition(FormalVoucherTemplateMapper.TemplateRow row, FormalVoucherTemplateDefinition definition,
        String now) {
        row.templateName = definition.templateName();
        row.businessModule = definition.businessModule();
        row.businessType = definition.businessType();
        row.updatedAt = now;
    }

    private ObjectNode history(Result result, FormalVoucherTemplateDefinition definition) {
        var history = json.createObjectNode();
        history.put("templateVersionNo", result.templateVersionNo());
        history.set("sourcePreset", json.valueToTree(result.sourcePreset()));
        history.set("definition", definition.toJson(json));
        return history;
    }

    private JsonNode readHistory(String content) {
        try {
            JsonNode node = content == null ? null : json.readTree(content);
            if (node == null || !node.isObject()) throw invalidStored();
            return node;
        } catch (JsonProcessingException failure) { throw invalidStored(); }
    }

    private long positive(String text, String field) {
        return FormalVoucherTemplateDefinition.id(json.getNodeFactory().textNode(text), field);
    }

    private static String sourceId(JsonNode node, String name) {
        return Long.toString(FormalVoucherTemplateDefinition.id(node.get(name), name));
    }

    private static String adoptionDigest(long presetId, long version, long revision) {
        byte[] input = (ADOPT + "/" + presetId + "/" + version + "/" + revision).getBytes(StandardCharsets.US_ASCII);
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input)); }
        catch (NoSuchAlgorithmException failure) { throw new IllegalStateException("无法生成采用请求摘要", failure); }
    }

    private static boolean bit(Integer value) { return Integer.valueOf(0).equals(value) || Integer.valueOf(1).equals(value); }

    private static TenantLifecycleFenceException invalidStored() { return new TenantLifecycleFenceException("正式业务凭证模板事实不可核"); }

    private static BusinessException notFound() { return new BusinessException(4402, "未找到业务凭证模板或版本", HttpStatus.NOT_FOUND); }
}
