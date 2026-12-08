package com.fms.subject;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.time.Instant;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantTableRouteService;
import com.fms.tenant.TenantTableRouteService.SubjectViewAction;
import com.fms.tenant.TenantTableRouteService.SubjectViewScope;
import com.fms.tenant.TenantService.ProvisioningContext;
import com.fms.tenant.TenantTableRouteService.SubjectContentWriteAction;
import com.fms.tenant.TenantTableRouteService.SubjectContentWriteScope;
import com.fms.tenant.TenantTableRouteService.SubjectInitializationScope;
import com.fms.tenant.TenantTableRouteService.SubjectVersionManageAction;
import com.fms.tenant.TenantTableRouteService.SubjectVersionManageScope;
import com.fms.tenant.TenantTableRouteService.SystemSubjectPresetAction;
import com.fms.tenant.TenantTableRouteService.SystemSubjectPresetScope;
import com.fms.tenant.TenantTableRouteService.SubjectReferenceReadScope;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Profile;
import org.springframework.core.Ordered;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Repository
@Profile("!test")
public class InMemoryAccountingSubjectRepository implements AccountingSubjectRepository {
    private final TenantTableRouteService subjectViewRoutes;
    private final Map<String, AccountingSubjectRecord> records = new LinkedHashMap<>();
    private final Map<Long, AccountingSubjectChangeRecord> changes = new LinkedHashMap<>();
    private final Map<String, AccountingSubjectVersionConfig> versions = new LinkedHashMap<>();
    private final Set<RetiredVersionCode> retiredVersionCodes = new HashSet<>();
    private final Map<String, List<AccountingSubjectYearEventRow>> yearEvents = new LinkedHashMap<>();
    private long changeSequence = 0;

    @Autowired
    public InMemoryAccountingSubjectRepository(TenantTableRouteService routes) {
        subjectViewRoutes = java.util.Objects.requireNonNull(routes);
    }

    /** 独立内存夹具和覆写读取入口的 JDBC 子类使用。 */
    public InMemoryAccountingSubjectRepository() {
        subjectViewRoutes = null;
    }

    @Override
    public synchronized SubjectViewRead readSubjectView(String tenantCode, int year, String versionCode,
        SubjectViewAction action) {
        if (subjectViewRoutes == null) {
            return AccountingSubjectRepository.super.readSubjectView(tenantCode, year, versionCode, action);
        }
        try (var scope = subjectViewRoutes.currentSubjectView(tenantCode, action)) {
            scope.checkCurrentAction();
            var result = AccountingSubjectRepository.super.readSubjectView(scope.getTenantCode(), year, versionCode, action);
            scope.checkCurrentAction();
            return result;
        }
    }

    @Override
    public synchronized List<EnableVersionSnapshot> findEnableVersionSnapshots(SubjectViewScope scope, int year,
        String versionCode) {
        scope.checkCurrentAction();
        String tenantCode = scope.getTenantCode();
        var snapshots = findVersions(tenantCode, year).stream()
            .filter(version -> versionCode == null ? "启用".equals(version.status()) : versionCode.equals(version.versionCode()))
            .map(version -> new EnableVersionSnapshot(version, findByTenantYearAndVersion(tenantCode, year, version.versionCode())))
            .toList();
        scope.checkCurrentAction();
        return snapshots;
    }

    @Override
    public synchronized DeleteVersionFacts findDeleteVersionFacts(SubjectViewScope scope, AccountingSubjectRecord subject) {
        scope.checkCurrentAction();
        requireRecordIdentity(scope.getTenantCode(), subject);
        return new DeleteVersionFacts(isVersionUsedInOtherYear(scope.getTenantCode(), subject.year(), subject.versionCode()),
            anySubjectInherits(subject));
    }

    @Override
    public synchronized boolean hasInheritedSubject(SubjectContentWriteScope scope, AccountingSubjectRecord subject) {
        requireContentRecord(scope, subject);
        return anySubjectInherits(subject);
    }

    private boolean anySubjectInherits(AccountingSubjectRecord subject) {
        return subject.subjectId() != null && records.values().stream().anyMatch(row ->
            subject.tenantCode().equals(row.tenantCode()) && subject.subjectId().equals(row.inheritedFromSubjectId()));
    }

    @Override
    public synchronized void save(AccountingSubjectRecord record) {
        String recordKey = key(record.tenantCode(), record.year(), record.versionCode(), record.subjectCode());
        rememberRecordBefore(recordKey);
        records.put(recordKey, record);
    }

    @Override
    public synchronized void saveAll(List<AccountingSubjectRecord> recordsToSave) {
        recordsToSave.forEach(this::save);
    }

    @Override
    public synchronized List<AccountingSubjectRepository.SubjectBusinessReference> findSubjectBusinessReferences(
        SubjectReferenceReadScope scope, int year, String versionCode,
        List<AccountingSubjectRecord> subjects, boolean includeVersionBindings) {
        if (scope == null || year < 0 || versionCode == null || versionCode.isBlank()
            || subjects == null) {
            throw new TenantLifecycleFenceException("科目引用核验范围无效");
        }
        scope.checkCurrentAction();
        String tenantCode = scope.getTenantCode();
        if (tenantCode == null || tenantCode.isBlank()) {
            throw new TenantLifecycleFenceException("科目引用核验企业身份无效");
        }

        Set<String> subjectCodes = new HashSet<>();
        Set<String> subjectKeys = new HashSet<>();
        for (AccountingSubjectRecord subject : subjects) {
            if (subject == null || subject.year() < 1 || (year > 0 && subject.year() != year)
                || subject.tenantCode() == null || !tenantCode.equalsIgnoreCase(subject.tenantCode())
                || !versionCode.equals(subject.versionCode()) || subject.subjectCode() == null
                || subject.subjectCode().isBlank()) {
                throw new TenantLifecycleFenceException("科目引用核验对象与可信企业版本不一致");
            }
            String subjectKey = key(subject.tenantCode(), subject.year(), subject.versionCode(), subject.subjectCode());
            if (!subjectKeys.add(subjectKey)) {
                throw new TenantLifecycleFenceException("科目引用核验对象重复");
            }
            long storedMatches = records.values().stream()
                .filter(stored -> tenantCode.equalsIgnoreCase(stored.tenantCode())
                    && stored.year() == subject.year()
                    && versionCode.equals(stored.versionCode())
                    && subject.subjectCode().equals(stored.subjectCode()))
                .limit(2)
                .count();
            if (storedMatches != 1) {
                throw new TenantLifecycleFenceException("科目引用核验对象在真实仓储中不存在或身份不唯一");
            }
            subjectCodes.add(subject.subjectCode());
        }

        List<AccountingSubjectRepository.SubjectBusinessReference> references = new ArrayList<>();
        for (AccountingSubjectRecord stored : records.values()) {
            if (!tenantCode.equalsIgnoreCase(stored.tenantCode()) || !versionCode.equals(stored.versionCode())
                || (year > 0 && stored.year() != year)
                || (!includeVersionBindings && !subjectCodes.contains(stored.subjectCode()))) {
                continue;
            }
            if (stored.year() < 1 || stored.subjectCode() == null || stored.subjectCode().isBlank()
                || stored.usedBy() == null) {
                throw new TenantLifecycleFenceException("科目引用来源完整性异常，不能判定科目引用");
            }
            for (String usage : stored.usedBy()) {
                if (usage == null || usage.isBlank()) {
                    throw new TenantLifecycleFenceException("科目引用来源完整性异常，不能判定科目引用");
                }
                references.add(new AccountingSubjectRepository.SubjectBusinessReference(
                    usage, "业务引用", "UNKNOWN", false, AccountingSubjectRepository.ReferenceUse.UNKNOWN, null,
                    List.of(stored.subjectCode())));
            }
        }
        return List.copyOf(references);
    }

    @Override
    public synchronized Optional<AccountingSubjectRecord> find(String tenantCode, int year, String subjectCode) {
        return findByTenantAndYear(tenantCode, year).stream()
            .filter(record -> record.subjectCode().equals(subjectCode))
            .findFirst();
    }

    @Override
    public synchronized Optional<AccountingSubjectRecord> find(String tenantCode, int year, String versionCode, String subjectCode) {
        return Optional.ofNullable(records.get(key(tenantCode, year, versionCode, subjectCode)));
    }

    @Override
    public synchronized List<AccountingSubjectRecord> findByTenantAndYear(String tenantCode, int year) {
        return records.values().stream()
            .filter(record -> record.tenantCode().equals(tenantCode) && record.year() == year)
            .sorted(Comparator.comparing(AccountingSubjectRecord::subjectCode))
            .toList();
    }

    @Override
    public synchronized List<AccountingSubjectRecord> findByTenantYearAndVersion(String tenantCode, int year, String versionCode) {
        return records.values().stream()
            .filter(record -> record.tenantCode().equals(tenantCode)
                && record.year() == year
                && record.versionCode().equals(versionCode))
            .sorted(Comparator.comparing(AccountingSubjectRecord::subjectCode))
            .toList();
    }

    @Override
    public synchronized void saveChange(AccountingSubjectChangeRecord record) {
        rollbackContext().ifPresent(context -> {
            context.changes.putIfAbsent(record.changeId(), Optional.ofNullable(changes.get(record.changeId())));
            context.rememberChangeSequence(changeSequence);
        });
        changes.put(record.changeId(), record);
        changeSequence = Math.max(changeSequence, record.changeId());
        rollbackContext().ifPresent(context -> context.recordChangeSequenceAfter(changeSequence));
    }

    @Override
    public synchronized long nextChangeId() {
        RollbackContext context = rollbackContext().orElse(null);
        if (context != null) {
            context.rememberChangeSequence(changeSequence);
        }
        changeSequence += 1;
        if (context != null) {
            context.recordChangeSequenceAfter(changeSequence);
        }
        return changeSequence;
    }

    @Override
    public synchronized List<AccountingSubjectChangeRecord> findChanges(String tenantCode, int year) {
        return changes.values().stream()
            .filter(record -> record.tenantCode().equals(tenantCode) && record.year() == year)
            .sorted(Comparator.comparing(AccountingSubjectChangeRecord::changeId).reversed())
            .toList();
    }

    @Override
    public synchronized AccountingSubjectVersionConfig saveVersion(AccountingSubjectVersionConfig config) {
        if (retiredVersionCodes.contains(new RetiredVersionCode(config.tenantCode(), config.versionCode()))) {
            throw new com.fms.common.exception.BusinessException(2025, "科目版本已存在",
                org.springframework.http.HttpStatus.CONFLICT);
        }
        String versionKey = versionKey(config.tenantCode(), config.year(), config.versionCode());
        rollbackContext().ifPresent(context ->
            context.versions.putIfAbsent(versionKey, Optional.ofNullable(versions.get(versionKey))));
        versions.put(versionKey, config);
        return config;
    }

    @Override
    public synchronized List<AccountingSubjectVersionConfig> findVersions(String tenantCode, int year) {
        return versions.values().stream()
            .filter(config -> config.tenantCode().equals(tenantCode) && config.year() == year)
            .sorted(Comparator.comparing(AccountingSubjectVersionConfig::createdAt))
            .toList();
    }

    @Override
    public synchronized boolean isVersionUsedInOtherYear(String tenantCode, int year, String versionCode) {
        // shortcut: 旧JDBC继承启动缓存，企业表组接管时须改为主库事务内重核。
        return versions.values().stream().anyMatch(config -> config.tenantCode().equals(tenantCode)
            && config.versionCode().equals(versionCode) && config.year() != year)
            || records.values().stream().anyMatch(record -> record.tenantCode().equals(tenantCode)
                && record.versionCode().equals(versionCode) && record.year() != year);
    }

    @Override
    public synchronized boolean hasVersionsBefore(String tenantCode, int year) {
        return versions.values().stream()
            .anyMatch(config -> config.tenantCode().equals(tenantCode) && config.year() < year);
    }

    @Override
    public synchronized void deleteVersion(String tenantCode, int year, String versionCode) {
        String versionKey = versionKey(tenantCode, year, versionCode);
        rollbackContext().ifPresent(context ->
            context.versions.putIfAbsent(versionKey, Optional.ofNullable(versions.get(versionKey))));
        versions.remove(versionKey(tenantCode, year, versionCode));
        records.entrySet().removeIf(entry -> {
            AccountingSubjectRecord record = entry.getValue();
            boolean matches = record.tenantCode().equals(tenantCode)
                && record.year() == year
                && record.versionCode().equals(versionCode);
            if (matches) {
                rememberRecordBefore(entry.getKey());
            }
            return matches;
        });
    }

    @Override
    public synchronized void delete(String tenantCode, int year, String subjectCode) {
        find(tenantCode, year, subjectCode)
            .ifPresent(record -> {
                String recordKey = key(record.tenantCode(), record.year(), record.versionCode(), record.subjectCode());
                rememberRecordBefore(recordKey);
                records.remove(recordKey);
            });
    }

    @Override
    public synchronized void delete(String tenantCode, int year, String versionCode, String subjectCode) {
        String recordKey = key(tenantCode, year, versionCode, subjectCode);
        rememberRecordBefore(recordKey);
        records.remove(recordKey);
    }

    @Override
    public synchronized void markUsed(String tenantCode, int year, String subjectCode, String usage) {
        AccountingSubjectRecord current = find(tenantCode, year, subjectCode)
            .orElseThrow(() -> new IllegalArgumentException("科目不存在"));
        save(current.withUsage(usage));
    }

    @Override
    public synchronized void markUsed(String tenantCode, int year, String versionCode, String subjectCode, String usage) {
        AccountingSubjectRecord current = find(tenantCode, year, versionCode, subjectCode)
            .orElseThrow(() -> new IllegalArgumentException("科目不存在"));
        save(current.withUsage(usage));
    }

    @Override
    public synchronized List<AccountingSubjectRecord> findByTenantAndYear(SubjectContentWriteScope scope, int year) {
        requireContentScope(scope, year);
        return findByTenantAndYear(scope.getTenantCode(), year);
    }

    @Override
    public synchronized List<AccountingSubjectRecord> findByTenantYearAndVersion(
        SubjectContentWriteScope scope, int year, String versionCode) {
        requireContentScope(scope, year);
        requireVersionCode(versionCode);
        return findByTenantYearAndVersion(scope.getTenantCode(), year, versionCode);
    }

    @Override
    public synchronized Optional<AccountingSubjectRecord> find(
        SubjectContentWriteScope scope, int year, String versionCode, String subjectCode) {
        requireContentScope(scope, year);
        requireVersionCode(versionCode);
        requireSubjectCode(subjectCode);
        return find(scope.getTenantCode(), year, versionCode, subjectCode);
    }

    @Override
    public synchronized void save(SubjectContentWriteScope scope, AccountingSubjectRecord record) {
        requireContentRecord(scope, record);
        SubjectContentWriteAction action = scope.getAction();
        Optional<AccountingSubjectRecord> existing = find(scope, record.year(), record.versionCode(), record.subjectCode());
        if (action == SubjectContentWriteAction.DELETE) {
            throw new TenantLifecycleFenceException("删除动作不能调用科目保存");
        }
        if (action == SubjectContentWriteAction.CREATE && existing.isPresent()) {
            throw new TenantLifecycleFenceException("待新增科目已存在");
        }
        if (action != SubjectContentWriteAction.CREATE && action != SubjectContentWriteAction.IMPORT
            && existing.isEmpty()) {
            throw new TenantLifecycleFenceException("待更新科目不存在");
        }
        save(record);
    }

    @Override
    public synchronized void saveCreatedParentLeaf(SubjectContentWriteScope scope, AccountingSubjectRecord record) {
        requireContentRecord(scope, record);
        if (scope.getAction() != SubjectContentWriteAction.CREATE
            || find(scope, record.year(), record.versionCode(), record.subjectCode()).isEmpty()) {
            throw new TenantLifecycleFenceException("上级科目末级标记写入目标无效");
        }
        save(record);
    }

    @Override
    public synchronized void restoreParentLeafAfterDeletion(SubjectContentWriteScope scope,
        AccountingSubjectRecord previous, AccountingSubjectRecord restored) {
        requireContentRecord(scope, previous);
        if (scope.getAction() != SubjectContentWriteAction.DELETE || previous.leaf()
            || !previous.withLeaf(true).equals(restored)
            || find(scope, previous.year(), previous.versionCode(), previous.subjectCode())
                .filter(previous::equals).isEmpty()) {
            throw new TenantLifecycleFenceException("科目删除上级末级恢复目标无效");
        }
        save(restored);
    }

    @Override
    public synchronized void saveAll(SubjectContentWriteScope scope, List<AccountingSubjectRecord> recordsToSave) {
        requireContentScope(scope);
        if (recordsToSave == null) throw new TenantLifecycleFenceException("科目批量写入数据无效");
        for (AccountingSubjectRecord record : recordsToSave) save(scope, record);
    }

    @Override
    public synchronized void delete(
        SubjectContentWriteScope scope, int year, String versionCode, String subjectCode) {
        requireContentScope(scope, year);
        if (scope.getAction() != SubjectContentWriteAction.DELETE) {
            throw new TenantLifecycleFenceException("科目删除能力无效");
        }
        requireVersionCode(versionCode);
        requireSubjectCode(subjectCode);
        if (find(scope.getTenantCode(), year, versionCode, subjectCode).isEmpty()) {
            throw new TenantLifecycleFenceException("科目删除目标不存在");
        }
        delete(scope.getTenantCode(), year, versionCode, subjectCode);
    }

    @Override
    public synchronized void saveChange(SubjectContentWriteScope scope, AccountingSubjectChangeRecord record) {
        requireContentScope(scope, record == null ? 0 : record.year());
        requireChange(scope.getTenantCode(), record);
        saveGeneratedChange(record);
    }

    @Override
    public synchronized List<AccountingSubjectVersionConfig> findContentVersionSummaries(
        SubjectContentWriteScope scope, int year) {
        requireContentScope(scope, year);
        return findVersions(scope.getTenantCode(), year);
    }

    @Override
    public synchronized boolean isVersionUsedInOtherYear(
        SubjectContentWriteScope scope, int year, String versionCode) {
        requireContentScope(scope, year);
        requireVersionCode(versionCode);
        return isVersionUsedInOtherYear(scope.getTenantCode(), year, versionCode);
    }

    @Override
    public synchronized List<AccountingSubjectVersionConfig> findVersionSummaries(
        SubjectVersionManageScope scope, int year) {
        requireVersionScope(scope, year, false);
        return findVersions(scope.getTenantCode(), year);
    }

    @Override
    public synchronized boolean hasVersionsBefore(SubjectVersionManageScope scope, int year) {
        requireVersionScope(scope, year, false);
        return hasVersionsBefore(scope.getTenantCode(), year);
    }

    @Override
    public synchronized boolean hasSubjectsForYear(SubjectVersionManageScope scope, int year) {
        requireVersionScope(scope, year, false);
        return !findByTenantAndYear(scope.getTenantCode(), year).isEmpty();
    }

    @Override
    public synchronized List<AccountingSubjectRecord> findVersionSubjects(
        SubjectVersionManageScope scope, int year, String versionCode) {
        requireVersionScope(scope, year, false);
        requireVersionCode(versionCode);
        return findByTenantYearAndVersion(scope.getTenantCode(), year, versionCode);
    }

    @Override
    public synchronized List<AccountingSubjectChangeRecord> findVersionChanges(
        SubjectVersionManageScope scope, int year) {
        requireVersionScope(scope, year, false);
        return findChanges(scope.getTenantCode(), year);
    }

    @Override
    public synchronized boolean hasVersionHistory(
        SubjectVersionManageScope scope, int year, String versionCode) {
        requireVersionScope(scope, year, true);
        if (scope.getAction() != SubjectVersionManageAction.DELETE) {
            throw new TenantLifecycleFenceException("科目版本历史保护检查能力无效");
        }
        requireVersionCode(versionCode);
        String tenantCode = scope.getTenantCode();
        return changes.values().stream().anyMatch(record -> tenantCode.equals(record.tenantCode())
                && (year == 0 || record.year() == year) && record.versionCode().equals(versionCode))
            || yearEvents.entrySet().stream().filter(entry -> entry.getKey().startsWith(tenantCode + ":"))
                .flatMap(entry -> entry.getValue().stream())
                .anyMatch(event -> (year == 0 || event.year() == year) && event.versionCode().equals(versionCode));
    }

    @Override
    public synchronized int countSubjectsForVersion(
        SubjectVersionManageScope scope, int year, String versionCode) {
        requireVersionScope(scope, year, false);
        requireVersionCode(versionCode);
        return findByTenantYearAndVersion(scope.getTenantCode(), year, versionCode).size();
    }

    @Override
    public synchronized AccountingSubjectVersionConfig saveVersion(
        SubjectVersionManageScope scope, AccountingSubjectVersionConfig config) {
        if (config == null) throw new TenantLifecycleFenceException("科目年度版本关系身份无效");
        requireVersionScope(scope, config.year(), false);
        requireManagedVersionConfig(scope, config);
        SubjectVersionManageAction action = scope.getAction();
        if (action == null || !Set.of(SubjectVersionManageAction.CREATE, SubjectVersionManageAction.COPY,
            SubjectVersionManageAction.UPDATE, SubjectVersionManageAction.ENABLE,
            SubjectVersionManageAction.DISABLE).contains(action)) {
            throw new TenantLifecycleFenceException("当前科目版本动作不能保存年度关系");
        }
        boolean exists = findVersions(scope.getTenantCode(), config.year()).stream()
            .anyMatch(item -> item.versionCode().equals(config.versionCode()));
        if (exists && (action == SubjectVersionManageAction.CREATE || action == SubjectVersionManageAction.COPY)) {
            throw new TenantLifecycleFenceException("待新增科目年度版本关系已存在");
        }
        if (!exists && action != SubjectVersionManageAction.CREATE && action != SubjectVersionManageAction.COPY
            && action != SubjectVersionManageAction.ENABLE) {
            throw new TenantLifecycleFenceException("待更新科目年度版本关系不存在");
        }
        return saveVersion(config);
    }

    @Override
    public synchronized void saveAll(SubjectVersionManageScope scope, List<AccountingSubjectRecord> recordsToSave) {
        requireVersionScope(scope);
        if ((scope.getAction() != SubjectVersionManageAction.COPY
            && scope.getAction() != SubjectVersionManageAction.ENABLE) || recordsToSave == null) {
            throw new TenantLifecycleFenceException("科目版本写入范围无效");
        }
        Set<String> recordKeys = new HashSet<>();
        for (AccountingSubjectRecord record : recordsToSave) {
            requireRecordIdentity(scope.getTenantCode(), record);
            if (find(scope.getTenantCode(), record.year(), record.versionCode(), record.subjectCode()).isPresent()
                || !recordKeys.add(key(scope.getTenantCode(), record.year(), record.versionCode(), record.subjectCode()))) {
                throw new TenantLifecycleFenceException("科目版本写入目标已存在");
            }
        }
        for (AccountingSubjectRecord record : recordsToSave) save(record);
    }

    @Override
    public synchronized void saveChange(SubjectVersionManageScope scope, AccountingSubjectChangeRecord record) {
        requireVersionScope(scope, record == null ? 0 : record.year(), false);
        requireChange(scope.getTenantCode(), record);
        if (scope.getAction() != SubjectVersionManageAction.COPY
            && scope.getAction() != SubjectVersionManageAction.ENABLE) {
            throw new TenantLifecycleFenceException("当前科目版本动作不能写入变更历史");
        }
        saveGeneratedChange(record);
    }

    @Override
    public synchronized void deleteVersion(
        SubjectVersionManageScope scope, int year, String versionCode) {
        requireVersionScope(scope, year, false);
        if (scope.getAction() != SubjectVersionManageAction.DELETE) {
            throw new TenantLifecycleFenceException("科目版本删除能力无效");
        }
        requireVersionCode(versionCode);
        String tenantCode = scope.getTenantCode();
        var relation = findVersions(tenantCode, year).stream().filter(item -> item.versionCode().equals(versionCode))
            .findFirst().orElseThrow(() -> new TenantLifecycleFenceException("待删除科目年度版本关系不存在"));
        if (!"停用".equals(relation.status())) throw new TenantLifecycleFenceException("待删除科目年度版本关系未停用");
        boolean lastYear = versions.values().stream().noneMatch(item -> tenantCode.equals(item.tenantCode())
            && versionCode.equals(item.versionCode()) && item.year() != year);
        if (lastYear && records.values().stream().anyMatch(item -> tenantCode.equals(item.tenantCode())
            && versionCode.equals(item.versionCode()) && item.year() != year)) {
            throw new TenantLifecycleFenceException("科目版本存在未绑定年度关系的跨年科目");
        }
        if (hasVersionHistory(scope, year, versionCode)
            || (lastYear && hasVersionHistory(scope, 0, versionCode))) {
            throw new TenantLifecycleFenceException("存在年度事件或科目变更历史，不能删除科目版本");
        }
        deleteVersion(tenantCode, year, versionCode);
        if (lastYear) {
            var retained = new RetiredVersionCode(tenantCode, versionCode);
            if (!retiredVersionCodes.add(retained)) throw new TenantLifecycleFenceException("科目版本码已保留");
            rollbackContext().ifPresent(context -> context.retiredVersionCodes.add(retained));
        }
    }

    @Override
    public synchronized List<String> findOccupiedVersionCodes(SubjectInitializationScope scope, int year) {
        requireInitializationScope(scope, year);
        return occupiedVersionCodes(scope.getTenantCode(), year);
    }

    @Override
    public synchronized List<String> findOccupiedVersionCodes(ProvisioningContext context, int year) {
        requireProvisioning(context, year);
        return occupiedVersionCodes(context.tenantCode(), year);
    }

    private List<String> occupiedVersionCodes(String tenantCode, int year) {
        String prefix = tenantCode + "-" + year + "-v";
        var occupied = new HashSet<String>();
        versions.values().stream().filter(item -> tenantCode.equals(item.tenantCode()) && item.versionCode().startsWith(prefix))
            .map(AccountingSubjectVersionConfig::versionCode).forEach(occupied::add);
        retiredVersionCodes.stream().filter(item -> tenantCode.equals(item.tenantCode()) && item.versionCode().startsWith(prefix))
            .map(RetiredVersionCode::versionCode).forEach(occupied::add);
        return List.copyOf(occupied);
    }

    private record RetiredVersionCode(String tenantCode, String versionCode) { }

    @Override
    public synchronized void saveYearEvent(
        SubjectVersionManageScope scope, AccountingSubjectYearEventRow event) {
        requireVersionScope(scope, event == null ? 0 : event.year(), false);
        requireYearEvent(event);
        if (scope.getAction() == SubjectVersionManageAction.DELETE
            || findVersions(scope.getTenantCode(), event.year()).stream()
                .noneMatch(config -> config.versionCode().equals(event.versionCode()))) {
            throw new TenantLifecycleFenceException("科目版本年度事件目标关系无效");
        }
        appendYearEvent(scope.getTenantCode(), event);
    }

    @Override
    public synchronized boolean isVersionUsedInOtherYear(
        SubjectVersionManageScope scope, int year, String versionCode) {
        requireVersionScope(scope, year, false);
        requireVersionCode(versionCode);
        return isVersionUsedInOtherYear(scope.getTenantCode(), year, versionCode);
    }

    @Override
    public synchronized List<AccountingSubjectVersionConfig> findVersions(
        SubjectInitializationScope scope, int year) {
        requireInitializationScope(scope, year);
        return findVersions(scope.getTenantCode(), year);
    }

    @Override
    public synchronized List<AccountingSubjectRecord> findByTenantAndYear(
        SubjectInitializationScope scope, int year) {
        requireInitializationScope(scope, year);
        return findByTenantAndYear(scope.getTenantCode(), year);
    }

    @Override
    public synchronized boolean hasVersionsBefore(SubjectInitializationScope scope, int year) {
        requireInitializationScope(scope, year);
        return hasVersionsBefore(scope.getTenantCode(), year);
    }

    @Override
    public synchronized List<AccountingSubjectVersionConfig> lockSystemPresetCandidates(
        SubjectInitializationScope scope, int year) {
        requireInitializationScope(scope, year);
        return findVersions("SYSTEM", year);
    }

    @Override
    public synchronized List<AccountingSubjectRecord> findSystemPresetSubjects(
        SubjectInitializationScope scope, int year, String versionCode) {
        requireInitializationScope(scope, year);
        requireVersionCode(versionCode);
        return findByTenantYearAndVersion("SYSTEM", year, versionCode);
    }

    @Override
    public synchronized void save(SubjectInitializationScope scope, AccountingSubjectRecord record) {
        requireInitializationScope(scope, record == null ? 0 : record.year());
        requireRecordIdentity(scope.getTenantCode(), record);
        if (find(scope.getTenantCode(), record.year(), record.versionCode(), record.subjectCode()).isPresent()) {
            throw new TenantLifecycleFenceException("科目初始化记录已存在");
        }
        save(record);
    }

    @Override
    public synchronized void saveAll(SubjectInitializationScope scope, List<AccountingSubjectRecord> recordsToSave) {
        requireInitializationScope(scope);
        if (recordsToSave == null) throw new TenantLifecycleFenceException("科目初始化批量数据无效");
        for (AccountingSubjectRecord record : recordsToSave) save(scope, record);
    }

    @Override
    public synchronized void saveChange(SubjectInitializationScope scope, AccountingSubjectChangeRecord record) {
        requireInitializationScope(scope, record == null ? 0 : record.year());
        requireChange(scope.getTenantCode(), record);
        saveGeneratedChange(record);
    }

    @Override
    public synchronized AccountingSubjectVersionConfig saveVersion(
        SubjectInitializationScope scope, AccountingSubjectVersionConfig config) {
        if (config == null) throw new TenantLifecycleFenceException("科目初始化版本身份无效");
        requireInitializationScope(scope, config.year());
        requireManagedVersionConfig(scope.getTenantCode(), config);
        if (!findVersions(scope.getTenantCode(), config.year()).isEmpty()) {
            throw new TenantLifecycleFenceException("科目初始化目标已存在年度版本");
        }
        List<AccountingSubjectVersionConfig> previous = config.year() <= 1 ? List.of()
            : findVersions(scope.getTenantCode(), config.year() - 1).stream()
                .filter(item -> item.versionCode().equals(config.versionCode())).toList();
        if (previous.size() > 1 || (!previous.isEmpty()
            && previous.get(0).autoReuse() != config.autoReuse())) {
            throw new TenantLifecycleFenceException("科目初始化复用版本身份不唯一或属性不一致");
        }
        return saveVersion(config);
    }

    @Override
    public synchronized void saveYearEvent(
        SubjectInitializationScope scope, AccountingSubjectYearEventRow event) {
        requireInitializationScope(scope, event == null ? 0 : event.year());
        requireYearEvent(event);
        if (findVersions(scope.getTenantCode(), event.year()).stream()
            .noneMatch(config -> config.versionCode().equals(event.versionCode()))) {
            throw new TenantLifecycleFenceException("科目初始化年度事件目标版本不存在");
        }
        appendYearEvent(scope.getTenantCode(), event);
    }

    @Override
    public synchronized List<AccountingSubjectVersionConfig> findVersions(ProvisioningContext context, int year) {
        requireProvisioning(context, year);
        return findVersions(context.tenantCode(), year);
    }

    @Override
    public synchronized List<AccountingSubjectRecord> findByTenantAndYear(ProvisioningContext context, int year) {
        requireProvisioning(context, year);
        return findByTenantAndYear(context.tenantCode(), year);
    }

    @Override
    public synchronized List<AccountingSubjectVersionConfig> lockSystemPresetCandidates(
        ProvisioningContext context, int year) {
        requireProvisioning(context, year);
        return findVersions("SYSTEM", year);
    }

    @Override
    public synchronized List<AccountingSubjectRecord> findSystemPresetSubjects(
        ProvisioningContext context, int year, String versionCode) {
        requireProvisioning(context, year);
        requireVersionCode(versionCode);
        return findByTenantYearAndVersion("SYSTEM", year, versionCode);
    }

    @Override
    public synchronized void save(ProvisioningContext context, AccountingSubjectRecord record) {
        requireProvisioning(context, record == null ? 0 : record.year());
        requireRecordIdentity(context.tenantCode(), record);
        if (find(context.tenantCode(), record.year(), record.versionCode(), record.subjectCode()).isPresent()) {
            throw new TenantLifecycleFenceException("企业创建科目已存在");
        }
        save(record);
    }

    @Override
    public synchronized void saveAll(ProvisioningContext context, List<AccountingSubjectRecord> recordsToSave) {
        requireProvisioning(context);
        if (recordsToSave == null) throw new TenantLifecycleFenceException("企业创建科目批量写入数据无效");
        for (AccountingSubjectRecord record : recordsToSave) save(context, record);
    }

    @Override
    public synchronized void saveChange(ProvisioningContext context, AccountingSubjectChangeRecord record) {
        requireProvisioning(context, record == null ? 0 : record.year());
        requireChange(context.tenantCode(), record);
        saveGeneratedChange(record);
    }

    @Override
    public synchronized AccountingSubjectVersionConfig saveVersion(
        ProvisioningContext context, AccountingSubjectVersionConfig config) {
        if (config == null) throw new TenantLifecycleFenceException("企业创建科目版本配置无效");
        requireProvisioning(context, config.year());
        requireManagedVersionConfig(context.tenantCode(), config);
        if (!findVersions(context.tenantCode(), config.year()).isEmpty()) {
            throw new TenantLifecycleFenceException("企业创建初始化目标已存在科目版本");
        }
        return saveVersion(config);
    }

    @Override
    public synchronized void saveYearEvent(ProvisioningContext context, AccountingSubjectYearEventRow event) {
        requireProvisioning(context, event == null ? 0 : event.year());
        requireYearEvent(event);
        String prefix = context.tenantCode() + "-" + event.year() + "-";
        if (!event.versionCode().startsWith(prefix)) {
            throw new TenantLifecycleFenceException("企业创建科目年度事件版本码无效");
        }
        appendYearEvent(context.tenantCode(), event);
    }

    @Override
    public synchronized void markUsed(
        ProvisioningContext context, int year, String versionCode, String subjectCode, String usage) {
        requireProvisioning(context, year);
        AccountingSubjectRepository.validateBusinessSubjectUsage(subjectCode, usage);
        requireVersionCode(versionCode);
        if (findVersions(context.tenantCode(), year).stream()
            .noneMatch(config -> config.versionCode().equals(versionCode))) {
            throw new TenantLifecycleFenceException("企业创建科目引用标记版本关系无效");
        }
        markUsed(context.tenantCode(), year, versionCode, subjectCode, usage);
    }

    @Override
    public synchronized List<AccountingSubjectVersionConfig> findSystemPresetVersions(
        SystemSubjectPresetScope scope, int year) {
        requireSystemPresetScope(scope, year);
        return findVersions("SYSTEM", year);
    }

    @Override
    public synchronized List<AccountingSubjectVersionConfig> findSystemPresetVersions(
        SubjectVersionManageScope scope, int year) {
        requireVersionScope(scope, year, false);
        if (scope.getAction() != SubjectVersionManageAction.COPY) {
            throw new TenantLifecycleFenceException("企业复制系统预置版本读取范围无效");
        }
        return findVersions("SYSTEM", year);
    }

    @Override
    public synchronized List<AccountingSubjectVersionConfig> lockSystemPresetVersionForCopy(
        SystemSubjectPresetScope scope, int year, String versionCode) {
        requireSystemPresetTarget(scope, year, versionCode);
        if (scope.getAction() != SystemSubjectPresetAction.COPY_DRAFT) {
            throw new TenantLifecycleFenceException("系统科目预置复制读取能力无效");
        }
        return findVersions("SYSTEM", year).stream()
            .filter(config -> config.versionCode().equals(versionCode)).toList();
    }

    @Override
    public synchronized List<AccountingSubjectVersionConfig> lockSystemPresetVersionForStatusChange(
        SystemSubjectPresetScope scope, int year, String versionCode) {
        requireSystemPresetTarget(scope, year, versionCode);
        if (scope.getAction() != SystemSubjectPresetAction.PUBLISH
            && scope.getAction() != SystemSubjectPresetAction.CANCEL_PUBLISH) {
            throw new TenantLifecycleFenceException("系统科目预置版本状态更新能力无效");
        }
        return findVersions("SYSTEM", year).stream()
            .filter(config -> config.versionCode().equals(versionCode)).toList();
    }

    @Override
    public synchronized List<AccountingSubjectRecord> findSystemPresetSubjects(
        SystemSubjectPresetScope scope, int year, String versionCode) {
        requireSystemPresetTarget(scope, year, versionCode);
        return findByTenantYearAndVersion("SYSTEM", year, versionCode);
    }

    @Override
    public synchronized List<AccountingSubjectChangeRecord> findSystemPresetChanges(
        SystemSubjectPresetScope scope, int year) {
        requireSystemPresetScope(scope, year);
        return findChanges("SYSTEM", year);
    }

    @Override
    public synchronized long countSystemPresetSubjects(
        SystemSubjectPresetScope scope, int year, String versionCode) {
        requireSystemPresetTarget(scope, year, versionCode);
        return findByTenantYearAndVersion("SYSTEM", year, versionCode).size();
    }

    @Override
    public synchronized List<AccountingSubjectRecord> findSystemPresetSubjectsForCopy(
        SubjectVersionManageScope scope, int year, String versionCode) {
        requireVersionScope(scope, year, false);
        requireVersionCode(versionCode);
        if (scope.getAction() != SubjectVersionManageAction.COPY) {
            throw new TenantLifecycleFenceException("企业复制系统预置内容读取范围无效");
        }
        return findByTenantYearAndVersion("SYSTEM", year, versionCode);
    }

    @Override
    public synchronized void insertSystemPresetSubjects(
        SystemSubjectPresetScope scope, List<AccountingSubjectRecord> recordsToSave) {
        if (recordsToSave == null || recordsToSave.isEmpty() || recordsToSave.get(0) == null) {
            throw new TenantLifecycleFenceException("系统科目预置批量写入范围无效");
        }
        AccountingSubjectRecord first = recordsToSave.get(0);
        requireSystemPresetScope(scope, first.year());
        if (scope.getAction() != SystemSubjectPresetAction.COPY_DRAFT) {
            throw new TenantLifecycleFenceException("系统科目预置内容写入能力无效");
        }
        requireRecordIdentity("SYSTEM", first);
        Set<String> recordKeys = new HashSet<>();
        for (AccountingSubjectRecord record : recordsToSave) {
            requireRecordIdentity("SYSTEM", record);
            if (record.year() != first.year() || !record.versionCode().equals(first.versionCode())
                || find("SYSTEM", record.year(), record.versionCode(), record.subjectCode()).isPresent()
                || !recordKeys.add(key("SYSTEM", record.year(), record.versionCode(), record.subjectCode()))) {
                throw new TenantLifecycleFenceException("系统科目预置批量记录身份不一致或重复");
            }
        }
        for (AccountingSubjectRecord record : recordsToSave) save(record);
    }

    @Override
    public synchronized AccountingSubjectVersionConfig insertSystemPresetVersion(
        SystemSubjectPresetScope scope, AccountingSubjectVersionConfig config) {
        if (config == null || !"SYSTEM".equals(config.tenantCode()) || config.year() < 1
            || config.versionCode() == null || config.versionCode().isBlank() || config.createdAt() == null
            || !"草稿".equals(config.status())) {
            throw new TenantLifecycleFenceException("系统科目预置版本插入记录无效");
        }
        requireSystemPresetScope(scope, config.year());
        if (scope.getAction() != SystemSubjectPresetAction.COPY_DRAFT
            || findVersions("SYSTEM", config.year()).stream()
                .anyMatch(existing -> existing.versionCode().equals(config.versionCode()))) {
            throw new TenantLifecycleFenceException("系统科目预置版本已存在或写入能力无效");
        }
        return saveVersion(config);
    }

    @Override
    public synchronized int updateSystemPresetVersionStatus(
        SystemSubjectPresetScope scope, int year, String versionCode, String status) {
        requireSystemPresetTarget(scope, year, versionCode);
        if (status == null || !Set.of("草稿", "已发布", "已取消发布").contains(status)
            || (scope.getAction() == SystemSubjectPresetAction.PUBLISH && !"已发布".equals(status))
            || (scope.getAction() == SystemSubjectPresetAction.CANCEL_PUBLISH && !"已取消发布".equals(status))
            || (scope.getAction() != SystemSubjectPresetAction.PUBLISH
                && scope.getAction() != SystemSubjectPresetAction.CANCEL_PUBLISH)) {
            throw new TenantLifecycleFenceException("系统科目预置版本状态无效");
        }
        AccountingSubjectVersionConfig current = findVersions("SYSTEM", year).stream()
            .filter(config -> config.versionCode().equals(versionCode)).findFirst().orElse(null);
        if (current == null) throw new TenantLifecycleFenceException("系统科目预置版本不存在");
        saveVersion(new AccountingSubjectVersionConfig("SYSTEM", year, versionCode, status,
            current.effectiveYears(), current.autoReuse(), current.createdAt()));
        return 1;
    }

    @Override
    public synchronized void saveSystemPresetChange(
        SystemSubjectPresetScope scope, AccountingSubjectChangeRecord record) {
        if (record == null || record.changeId() != 0 || !"SYSTEM".equals(record.tenantCode())
            || record.year() < 1 || record.versionCode() == null || record.versionCode().isBlank()
            || record.subjectCode() == null || record.subjectCode().isBlank() || record.effectiveAt() == null) {
            throw new TenantLifecycleFenceException("系统科目预置变更身份无效");
        }
        requireSystemPresetScope(scope, record.year());
        if (scope.getAction() != SystemSubjectPresetAction.COPY_DRAFT) {
            throw new TenantLifecycleFenceException("系统科目预置变更写入能力无效");
        }
        saveGeneratedChange(record);
    }

    private void requireContentScope(SubjectContentWriteScope scope) {
        if (scope == null) throw new TenantLifecycleFenceException("科目内容作用域无效");
        scope.checkCurrentAction();
        if (scope.getTenantCode() == null || scope.getTenantCode().isBlank()) {
            throw new TenantLifecycleFenceException("科目内容作用域身份无效");
        }
    }

    private void requireContentScope(SubjectContentWriteScope scope, int year) {
        if (year < 1) throw new TenantLifecycleFenceException("科目内容年度无效");
        requireContentScope(scope);
    }

    private void requireContentRecord(SubjectContentWriteScope scope, AccountingSubjectRecord record) {
        if (record == null) throw new TenantLifecycleFenceException("科目内容记录无效");
        requireContentScope(scope, record.year());
        requireRecordIdentity(scope.getTenantCode(), record);
    }

    private void requireVersionScope(SubjectVersionManageScope scope) {
        if (scope == null) throw new TenantLifecycleFenceException("科目版本管理范围无效");
        scope.checkCurrentAction();
        if (scope.getTenantCode() == null || scope.getTenantCode().isBlank()) {
            throw new TenantLifecycleFenceException("科目版本管理作用域身份无效");
        }
    }

    private void requireVersionScope(SubjectVersionManageScope scope, int year, boolean allowAllYears) {
        if (year < (allowAllYears ? 0 : 1)) throw new TenantLifecycleFenceException("科目版本管理年度无效");
        requireVersionScope(scope);
    }

    private void requireInitializationScope(SubjectInitializationScope scope) {
        if (scope == null) throw new TenantLifecycleFenceException("科目初始化范围无效");
        scope.checkCurrentAction();
        if (scope.getTenantCode() == null || scope.getTenantCode().isBlank()) {
            throw new TenantLifecycleFenceException("科目初始化作用域身份无效");
        }
    }

    private void requireInitializationScope(SubjectInitializationScope scope, int year) {
        if (year < 1) throw new TenantLifecycleFenceException("科目初始化年度无效");
        requireInitializationScope(scope);
    }

    private void requireSystemPresetScope(SystemSubjectPresetScope scope, int year) {
        if (scope == null || year < 1) throw new TenantLifecycleFenceException("系统科目预置操作范围无效");
        scope.checkCurrentAction();
        if (scope.getAction() == null) throw new TenantLifecycleFenceException("系统科目预置操作能力无效");
    }

    private void requireSystemPresetTarget(SystemSubjectPresetScope scope, int year, String versionCode) {
        requireSystemPresetScope(scope, year);
        requireVersionCode(versionCode);
    }

    private static void requireManagedVersionConfig(
        SubjectVersionManageScope scope, AccountingSubjectVersionConfig config) {
        requireManagedVersionConfig(scope.getTenantCode(), config);
    }

    private static void requireManagedVersionConfig(String tenantCode, AccountingSubjectVersionConfig config) {
        if (config == null || config.year() < 1 || tenantCode == null || config.tenantCode() == null
            || !tenantCode.equalsIgnoreCase(config.tenantCode()) || config.versionCode() == null
            || config.versionCode().isBlank() || config.status() == null || config.effectiveYears() == null
            || config.createdAt() == null) {
            throw new TenantLifecycleFenceException("科目年度版本关系身份无效");
        }
    }

    private static void requireRecordIdentity(String tenantCode, AccountingSubjectRecord record) {
        if (tenantCode == null || record == null || record.tenantCode() == null || record.year() < 1
            || !tenantCode.equalsIgnoreCase(record.tenantCode()) || record.versionCode() == null
            || record.versionCode().isBlank() || record.subjectCode() == null || record.subjectCode().isBlank()) {
            throw new TenantLifecycleFenceException("科目记录身份无效");
        }
    }

    private static void requireChange(String tenantCode, AccountingSubjectChangeRecord record) {
        if (record == null || tenantCode == null || record.tenantCode() == null || record.year() < 1
            || !tenantCode.equalsIgnoreCase(record.tenantCode()) || record.versionCode() == null
            || record.versionCode().isBlank() || record.effectiveAt() == null) {
            throw new TenantLifecycleFenceException("科目变更记录身份无效");
        }
    }

    private static void requireVersionCode(String versionCode) {
        if (versionCode == null || versionCode.isBlank()) {
            throw new TenantLifecycleFenceException("科目版本码无效");
        }
    }

    private static void requireSubjectCode(String subjectCode) {
        if (subjectCode == null || subjectCode.isBlank()) {
            throw new TenantLifecycleFenceException("科目编码无效");
        }
    }

    private static void requireYearEvent(AccountingSubjectYearEventRow event) {
        if (event == null || event.year() < 1 || event.versionCode() == null || event.versionCode().isBlank()
            || event.actionCode() == null || !Set.of("启用", "停用").contains(event.actionCode())
            || event.effectiveAtIso() == null || event.operatorIdentifier() == null
            || event.operatorIdentifier().isBlank() || event.changeReason() == null) {
            throw new TenantLifecycleFenceException("科目年度事件身份无效");
        }
        try {
            Instant.parse(event.effectiveAtIso());
        } catch (java.time.format.DateTimeParseException failure) {
            throw new TenantLifecycleFenceException("科目年度事件时刻无效");
        }
    }

    private void requireProvisioning(ProvisioningContext context) {
        ProvisioningContext.requireForMapper(context);
    }

    private void requireProvisioning(ProvisioningContext context, int year) {
        requireProvisioning(context);
        if (year < 1) throw new TenantLifecycleFenceException("企业创建科目年度无效");
    }

    private void saveGeneratedChange(AccountingSubjectChangeRecord record) {
        if (record.changeId() != 0) throw new TenantLifecycleFenceException("科目变更记录编号无效");
        saveChange(new AccountingSubjectChangeRecord(nextChangeId(), record.tenantCode(), record.year(),
            record.versionCode(), record.subjectCode(), record.subjectName(), record.category(), record.level(),
            record.parentCode(), record.leaf(), record.enabled(), record.direction(), record.auxiliaryRule(),
            record.changeType(), record.changeSummary(), record.operator(), record.changeReason(),
            record.effectiveAt()));
    }

    private void appendYearEvent(String tenantCode, AccountingSubjectYearEventRow event) {
        String eventKey = versionKey(tenantCode, event.year(), event.versionCode());
        rollbackContext().ifPresent(context -> context.yearEvents.putIfAbsent(eventKey,
            Optional.<List<AccountingSubjectYearEventRow>>ofNullable(yearEvents.get(eventKey)).map(ArrayList::new)));
        yearEvents.computeIfAbsent(eventKey, ignored -> new ArrayList<>()).add(event);
    }

    @Override
    public synchronized void clear() {
        records.clear();
        changes.clear();
        versions.clear();
        retiredVersionCodes.clear();
        yearEvents.clear();
        changeSequence = 0;
    }

    private String key(String tenantCode, int year, String versionCode, String subjectCode) {
        return tenantCode + ":" + year + ":" + versionCode + ":" + subjectCode;
    }

    private String versionKey(String tenantCode, int year, String versionCode) {
        return tenantCode + ":" + year + ":" + versionCode;
    }

    private void rememberRecordBefore(String recordKey) {
        rollbackContext().ifPresent(context ->
            context.records.putIfAbsent(recordKey, Optional.ofNullable(records.get(recordKey))));
    }

    private Optional<RollbackContext> rollbackContext() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
            || !TransactionSynchronizationManager.isSynchronizationActive()) {
            return Optional.empty();
        }
        for (TransactionSynchronization synchronization : TransactionSynchronizationManager.getSynchronizations()) {
            if (synchronization instanceof RollbackSynchronization registered && registered.owner == this) {
                return Optional.of(registered.context);
            }
        }
        RollbackContext context = new RollbackContext();
        TransactionSynchronizationManager.registerSynchronization(new RollbackSynchronization(this, context));
        return Optional.of(context);
    }

    private static final class RollbackContext {
        private final Map<String, Optional<AccountingSubjectRecord>> records = new HashMap<>();
        private final Map<Long, Optional<AccountingSubjectChangeRecord>> changes = new HashMap<>();
        private final Map<String, Optional<AccountingSubjectVersionConfig>> versions = new HashMap<>();
        private final Set<RetiredVersionCode> retiredVersionCodes = new HashSet<>();
        private final Map<String, Optional<List<AccountingSubjectYearEventRow>>> yearEvents = new HashMap<>();
        private boolean changeSequenceRemembered;
        private long changeSequenceBefore;
        private long changeSequenceAfter;

        private void rememberChangeSequence(long current) {
            if (!changeSequenceRemembered) {
                changeSequenceRemembered = true;
                changeSequenceBefore = current;
            }
        }

        private void recordChangeSequenceAfter(long current) {
            if (changeSequenceRemembered) {
                changeSequenceAfter = current;
            }
        }
    }

    private static final class RollbackSynchronization implements TransactionSynchronization {
        private final InMemoryAccountingSubjectRepository owner;
        private final RollbackContext context;

        private RollbackSynchronization(InMemoryAccountingSubjectRepository owner, RollbackContext context) {
            this.owner = owner;
            this.context = context;
        }

        @Override
        public void afterCompletion(int status) {
            if (status != STATUS_ROLLED_BACK && status != STATUS_UNKNOWN) {
                return;
            }
            synchronized (owner) {
                context.records.forEach((key, before) -> before.ifPresentOrElse(
                    value -> owner.records.put(key, value),
                    () -> owner.records.remove(key)
                ));
                context.changes.forEach((key, before) -> before.ifPresentOrElse(
                    value -> owner.changes.put(key, value),
                    () -> owner.changes.remove(key)
                ));
                context.versions.forEach((key, before) -> before.ifPresentOrElse(
                    value -> owner.versions.put(key, value),
                    () -> owner.versions.remove(key)
                ));
                owner.retiredVersionCodes.removeAll(context.retiredVersionCodes);
                context.yearEvents.forEach((key, before) -> before.ifPresentOrElse(
                    value -> owner.yearEvents.put(key, new ArrayList<>(value)),
                    () -> owner.yearEvents.remove(key)
                ));
                if (context.changeSequenceRemembered && owner.changeSequence == context.changeSequenceAfter) {
                    owner.changeSequence = context.changeSequenceBefore;
                }
            }
        }

        @Override
        public int getOrder() {
            return Ordered.HIGHEST_PRECEDENCE;
        }
    }
}
