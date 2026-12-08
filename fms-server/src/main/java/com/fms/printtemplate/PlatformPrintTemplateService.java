package com.fms.printtemplate;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fms.auth.PlatformIdentityAuthorizationReader;
import com.fms.common.exception.BusinessException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import javax.sql.DataSource;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.datasource.ConnectionHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
@Transactional(isolation = Isolation.READ_COMMITTED)
public class PlatformPrintTemplateService {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Set<String> PRESETS = Set.of("SYS-JZ-STD", "SYS-SK-STD", "SYS-FK-STD", "SYS-ZZ-STD");
    private final SqlSessionTemplate sessions;
    private final PlatformIdentityAuthorizationReader identities;
    private final DataSource dataSource;

    public PlatformPrintTemplateService(SqlSessionTemplate sessions, PlatformIdentityAuthorizationReader identities,
        DataSource dataSource) {
        this.sessions = sessions;
        this.identities = identities;
        this.dataSource = dataSource;
    }

    static boolean isPreset(PrintTemplatePersistenceRow row) {
        return PRESETS.contains(row.templateCode()) && PrintTemplateRecord.SYSTEM_SOURCE.equals(row.source());
    }

    private PlatformIdentityAuthorizationReader.PlatformManagementActor authorize(boolean write) {
        var actor = identities.requireCurrentPrintTemplateActor(write);
        var env = sessions.getSqlSessionFactory().getConfiguration().getEnvironment();
        if (env.getDataSource() != dataSource
            || !(env.getTransactionFactory() instanceof org.mybatis.spring.transaction.SpringManagedTransactionFactory)
            || !(TransactionSynchronizationManager.getResource(dataSource) instanceof ConnectionHolder holder)
            || holder.getConnection() != sessions.getConnection()
            || sessions.getExecutorType() != org.apache.ibatis.session.ExecutorType.SIMPLE)
            throw new IllegalStateException("平台模板未绑定当前主事务");
        return actor;
    }

    public List<PrintTemplateListResponse> list() {
        authorize(false);
        return sessions.getMapper(SystemPrintTemplateMapper.class).selectRawTemplates().stream()
            .map(row -> PrintTemplateService.toListResponse("SYSTEM", row.checked()))
            .sorted(Comparator.comparingInt((PrintTemplateListResponse row) -> PrintTemplateService.voucherTypeOrder(row.voucherType()))
                .thenComparing(PrintTemplateListResponse::templateCode)).toList();
    }

    private PrintTemplatePersistenceRow resolve(String identifier, String kind) {
        var mapper = sessions.getMapper(SystemPrintTemplateMapper.class);
        var row = switch (kind) {
            case "ID" -> mapper.selectById(PrintTemplateCreateRequest.id(identifier));
            case "CODE" -> mapper.selectRawTemplate(PrintTemplatePersistenceRow.encodeTemplateCode(identifier));
            default -> throw PrintTemplateCreateRequest.invalid();
        };
        if (row == null) throw notFound();
        return row.checked();
    }

    public PrintTemplateListResponse detail(String identifier, String kind) {
        authorize(false);
        return PrintTemplateService.toListResponse("SYSTEM", resolve(identifier, kind));
    }

    public PrintTemplateVersionRow.Page versions(String identifier, int page, int size) {
        if (page < 1 || size < 1 || size > 100) throw PrintTemplateCreateRequest.invalid();
        authorize(false);
        var target = resolve(identifier, "ID");
        var locked = sessions.getMapper(SystemPrintTemplateMapper.class).selectCopySourceForShare(target.templateCodeBytes());
        if (locked == null || !Objects.equals(locked.checked().id(), target.id())) throw notFound();
        long id = locked.id();
        var mapper = sessions.getMapper(PlatformPrintTemplateVersionMapper.class);
        var rows = mapper.page(id, size, (page - 1L) * size);
        return new PrintTemplateVersionRow.Page(rows,
            Long.toString(mapper.count(id)), page, size);
    }

    public PrintTemplateVersionRow.Detail version(String identifier, String versionId) {
        authorize(false);
        long id = resolve(identifier, "ID").id();
        var row = sessions.getMapper(PrintTemplateVersionMapper.class).platformVersion(id, PrintTemplateCreateRequest.id(versionId));
        if (row == null) throw notFound();
        return row.detail();
    }

    public void delete(String templateCode) {
        authorize(true);
        var source = sessions.getMapper(SystemPrintTemplateMapper.class)
            .selectCopySourceForShare(PrintTemplatePersistenceRow.encodeTemplateCode(templateCode));
        if (source == null || !isPreset(source.checked())) throw notFound();
        throw new BusinessException(7610, "平台模板的企业副本及打印引用尚未全部核清，暂不可删除", HttpStatus.CONFLICT);
    }

    public List<PrintTemplateListResponse> initialize() {
        var actor = authorize(true);
        var masters = sessions.getMapper(SystemPrintTemplateMapper.class);
        var versions = sessions.getMapper(PlatformPrintTemplateVersionMapper.class);
        var catalog = StandardPrintTemplates.load();
        var results = new java.util.HashMap<String, PrintTemplateListResponse>();
        // Serialize initial issuance even when none of the four unique master rows exists yet.
        if (!List.of(1).equals(versions.lockAuditGuard())) throw inconsistent();
        for (var preset : catalog.stream().sorted(Comparator.comparing(StandardPrintTemplates.Preset::code)).toList()) {
            byte[] code = PrintTemplatePersistenceRow.encodeTemplateCode(preset.code());
            var existing = masters.lockByCode(code);
            if (existing != null) {
                var master = existing.checked();
                if (!isPreset(master) || !preset.voucherType().equals(master.voucherType()) || master.currentVersionId() == null)
                    throw presetConflict();
                var current = sessions.getMapper(PrintTemplateVersionMapper.class).platformVersion(master.id(), master.currentVersionId());
                if (current == null || !Objects.equals(current.versionNo(), master.currentVersionNo())
                    || !Objects.equals(current.componentsJson(), master.componentsJson())
                    || !Objects.equals(current.layoutJson(), master.layoutJson())) throw presetConflict();
                StandardPrintTemplates.requireUsable(current);
                results.put(preset.code(), PrintTemplateService.toListResponse("SYSTEM", master));
                continue;
            }
            var content = preset.content();
            if (versions.insertPreset(code, preset.name(), PrintTemplatePersistenceRow.encodeTemplateCode(preset.voucherType()),
                content.componentsJson(), content.layoutJson()) != 1) throw inconsistent();
            var inserted = masters.lockByCode(code);
            if (inserted == null || inserted.checked().currentVersionId() != null || inserted.revision() != 1L
                || versions.append(inserted.id(), 1L, content, actor.userId()) != 1) throw inconsistent();
            var first = versions.newest(inserted.id());
            if (first == null || first.versionNo() != 1L || !Objects.equals(first.layoutJson(), content.layoutJson())
                || !Objects.equals(first.componentsJson(), content.componentsJson())
                || !Arrays.equals(first.semanticSha256(), content.semanticSha256())
                || !Arrays.equals(first.fontRefsSha256(), content.fontRefsSha256())
                || !Arrays.equals(first.fieldCatalogSha256(), content.fieldCatalogSha256())
                || versions.pointFirst(inserted.id(), first.versionId()) != 1) throw inconsistent();
            var saved = resolve(preset.code(), "CODE");
            if (saved.currentVersionNo() != 1L || !Objects.equals(saved.currentVersionId(), first.versionId())
                || saved.enabled() != 1 || saved.defaultTemplate() != 0) throw inconsistent();
            audit(versions, actor, "初始化系统打印模板", saved, java.util.Map.of("targetExists", false));
            results.put(preset.code(), PrintTemplateService.toListResponse("SYSTEM", saved));
        }
        return catalog.stream().map(preset -> results.get(preset.code())).toList();
    }

    private static BusinessException presetConflict() {
        return new BusinessException(90160008, "系统模板已有同码记录，须在平台维护入口核实并保存真实版本", HttpStatus.CONFLICT);
    }

    public PrintTemplateListResponse saveLayout(String identifier, PrintLayoutRequest request) {
        long id = PrintTemplateCreateRequest.id(identifier);
        var actor = authorize(true);
        var versions = sessions.getMapper(PlatformPrintTemplateVersionMapper.class);
        if (!List.of(1).equals(versions.lockAuditGuard())) throw inconsistent();
        var masters = sessions.getMapper(SystemPrintTemplateMapper.class).lockMasters().stream()
            .map(PrintTemplatePersistenceRow::checked).toList();
        var before = masters.stream().filter(row -> row.id() == id).findFirst().orElseThrow(PlatformPrintTemplateService::notFound);
        if (!isPreset(before)) throw notFound();
        PrintTemplateService.requireRevision(request.expectedVersion(), before.revision(), true);
        PrintTemplateService.requireUniqueTemplateName(masters, before.voucherType(), request.name(), before.templateCode());
        var content = PrintTemplateLayout.validate(request.layoutJson(), before.voucherType());
        boolean changed = PrintTemplateLayout.contentChanged(before, content);
        if (!changed && request.name().equals(before.templateName())) return PrintTemplateService.toListResponse("SYSTEM", before);
        Long version = before.currentVersionId();
        String raw = before.layoutJson();
        String components = before.componentsJson();
        if (changed) {
            var previous = versions.newest(id);
            long number = previous == null ? 1 : Math.incrementExact(previous.versionNo());
            if (versions.append(id, number, content, actor.userId()) != 1) throw inconsistent();
            var saved = versions.newest(id);
            if (saved == null || saved.versionNo() != number || !Objects.equals(saved.layoutJson(), content.layoutJson())
                || !Arrays.equals(saved.semanticSha256(), content.semanticSha256())) throw inconsistent();
            version = saved.versionId();
            raw = content.layoutJson();
            components = content.componentsJson();
        }
        if (versions.saveLayout(id, before.revision(), before.currentVersionId(), request.name(), components, raw, version) != 1)
            throw new BusinessException(90160006,"模板修订冲突",HttpStatus.CONFLICT);
        var after = resolve(identifier, "ID");
        PrintTemplateService.requireSavedLayout(before, after, request.name(), components, raw, changed);
        if (!version.equals(after.currentVersionId())) throw inconsistent();
        audit(versions, actor, "修改系统打印模板", after, PrintTemplateService.templateFact(before));
        return PrintTemplateService.toListResponse("SYSTEM", after);
    }

    public PrintTemplateResponse update(String identifier, String kind, PrintTemplateUpdateRequest request) {
        if (kind != null && !"CODE".equals(kind) || kind == null && request.expectedVersion() != null)
            throw new BusinessException(90160004, "模板标识种类和请求字段不匹配", HttpStatus.BAD_REQUEST);
        var actor = authorize(true);
        var versions = sessions.getMapper(PlatformPrintTemplateVersionMapper.class);
        if (!List.of(1).equals(versions.lockAuditGuard())) throw inconsistent();
        var masters = sessions.getMapper(SystemPrintTemplateMapper.class);
        var rows = masters.lockMasters().stream().map(PrintTemplatePersistenceRow::checked).toList();
        var before = rows.stream().filter(row -> row.templateCode().equals(identifier)).findFirst().orElseThrow(PlatformPrintTemplateService::notFound);
        if (!isPreset(before)) throw notFound();
        String name = request.templateName();
        List<String> components = request.components();
        if (name == null || name.isBlank() || name.indexOf('\n') >= 0 || name.indexOf('\r') >= 0
            || components == null || components.isEmpty() || components.stream().anyMatch(s -> s == null || s.isBlank()))
            throw PrintTemplateCreateRequest.invalid();
        PrintTemplateService.requireUniqueTemplateName(rows, before.voucherType(), name, identifier);
        boolean contentsChanged = !components.equals(before.components());
        boolean changed = contentsChanged || !name.equals(before.templateName());
        PrintTemplateService.requireRevision(request.expectedVersion(), before.revision(), changed);
        if (!changed) return PrintTemplateService.toMutationResponse("SYSTEM", before);
        if (contentsChanged && before.layoutJson() != null)
            throw new BusinessException(90160001, "请在布局编辑器中修改组件", HttpStatus.BAD_REQUEST);
        String componentText = contentsChanged ? encoded(components) : before.componentsJson();
        Long version = before.currentVersionId();
        if (version == null || contentsChanged) {
            var previous = versions.newest(before.id());
            long number = previous == null ? 1L : Math.incrementExact(previous.versionNo());
            var content = PrintTemplateContent.compatibilityVersion(componentText, before.layoutJson());
            if (versions.append(before.id(), number, content, actor.userId()) != 1) throw inconsistent();
            var saved = versions.newest(before.id());
            if (saved == null || saved.versionNo() != number || !Arrays.equals(saved.semanticSha256(), content.semanticSha256()))
                throw inconsistent();
            version = saved.versionId();
        }
        if (versions.update(before.id(), before.revision(), before.currentVersionId(), name, componentText, version) != 1)
            throw new BusinessException(90160006, "模板修订冲突", HttpStatus.CONFLICT);
        var after = resolve(identifier, "CODE");
        if (!Objects.equals(after.currentVersionId(), version) || after.revision() != Math.incrementExact(before.revision())
            || !componentText.equals(after.componentsJson()) || !name.equals(after.templateName())) throw inconsistent();
        audit(versions, actor, "修改系统打印模板", after, PrintTemplateService.templateFact(before));
        return PrintTemplateService.toMutationResponse("SYSTEM", after);
    }

    private static void audit(PlatformPrintTemplateVersionMapper versions,
        PlatformIdentityAuthorizationReader.PlatformManagementActor actor, String action, PrintTemplatePersistenceRow after,
        java.util.Map<String, Object> before) {
        long eventId = versions.nextAuditId().longValueExact();
        if (eventId <= 0 || versions.audit(eventId, action, actor, actor.username().getBytes(StandardCharsets.UTF_8),
            Long.toString(after.id()).getBytes(StandardCharsets.UTF_8), encoded(before),
            encoded(PrintTemplateService.templateFact(after)), Instant.now().truncatedTo(ChronoUnit.SECONDS).toString()) != 1)
            throw inconsistent();
    }

    private static String encoded(Object value) {
        try { return JSON.writeValueAsString(value); }
        catch (JsonProcessingException ex) { throw inconsistent(); }
    }
    private static IllegalStateException inconsistent() { return new IllegalStateException("平台打印模板写入结果不一致"); }
    private static BusinessException notFound() { return new BusinessException(90160013, "打印模板或版本不存在", HttpStatus.NOT_FOUND); }
}
