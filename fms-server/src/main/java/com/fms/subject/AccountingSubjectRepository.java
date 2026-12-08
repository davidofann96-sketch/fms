package com.fms.subject;

import com.fms.tenant.TenantTableRouteService.SubjectViewAction;
import com.fms.tenant.TenantTableRouteService.SubjectViewScope;
import com.fms.tenant.TenantTableRouteService.SubjectContentWriteScope;
import com.fms.tenant.TenantTableRouteService.SubjectVersionManageScope;
import com.fms.tenant.TenantTableRouteService.SubjectReferenceReadScope;
import com.fms.tenant.TenantTableRouteService.AccountingBusinessReadScope;
import com.fms.tenant.TenantTableRouteService.AccountingBusinessWriteScope;
import com.fms.tenant.TenantTableRouteService.AssetBusinessScope;
import com.fms.tenant.TenantTableRouteService.BusinessTableAccess;
import com.fms.tenant.TenantTableRouteService.FundBusinessScope;
import com.fms.tenant.TenantTableRouteService.ExternalAccountingBusinessReadScope;
import com.fms.tenant.TenantTableRouteService.ReportReadScope;
import com.fms.tenant.TenantTableRouteService.ReportWriteScope;
import com.fms.tenant.TenantLifecycleFenceException;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

public interface AccountingSubjectRepository {
    record SupplementTarget(AccountingSubjectVersionConfig version, AccountingSubjectYearVersionRow relation,
        List<AccountingSubjectRecord> subjects, boolean usedInOtherYear) {}

    default SupplementTarget lockSupplementTarget(SubjectVersionManageScope scope, int year, String code) {
        throw new TenantLifecycleFenceException("科目补齐固定读取未接线");
    }

    record ArchiveVersion(String versionCode, String lifecycleStatus, List<AccountingSubjectYearVersionRow> years) {
        public ArchiveVersion { years = List.copyOf(years); }
    }

    default ArchiveVersion lockVersionForArchive(SubjectVersionManageScope scope, String versionCode) {
        throw new TenantLifecycleFenceException("科目版本归档读取未接线");
    }

    default void archiveVersion(SubjectVersionManageScope scope, String versionCode) {
        throw new TenantLifecycleFenceException("科目版本归档写入未接线");
    }

    record EnableVersionSnapshot(AccountingSubjectVersionConfig version, List<AccountingSubjectRecord> subjects) {
        public EnableVersionSnapshot {
            subjects = List.copyOf(subjects);
        }
    }

    default List<EnableVersionSnapshot> findEnableVersionSnapshots(SubjectViewScope scope, int year, String versionCode) {
        throw new TenantLifecycleFenceException("年度版本预检读取未接线");
    }

    record SubjectViewRead(boolean yearRelationExists, List<String> versionCodes,
        List<AccountingSubjectRecord> subjects, Map<String, Boolean> auxiliaryRules,
        AccountingSubjectTreeResponse.VersionRelation versionRelation) {
        public SubjectViewRead {
            versionCodes = List.copyOf(versionCodes);
            subjects = List.copyOf(subjects);
            auxiliaryRules = Map.copyOf(auxiliaryRules);
        }

        public SubjectViewRead(boolean yearRelationExists, List<String> versionCodes,
            List<AccountingSubjectRecord> subjects) {
            this(yearRelationExists, versionCodes, subjects, Map.of(), null);
        }
    }

    record CurrentBusinessSubjects(String versionCode, List<AccountingSubjectRecord> subjects) {
        public CurrentBusinessSubjects {
            subjects = List.copyOf(subjects);
        }
    }

    enum ReferenceUse { HISTORY, CURRENT_INPUT, CURRENT_VOUCHER, CURRENT_REPORT, CURRENT_RULE, UNKNOWN }

    enum DeleteReferences { EXISTS, CLEAR, UNKNOWN }

    default DeleteReferences inspectDeleteReferences(SubjectReferenceReadScope scope, AccountingSubjectRecord subject) {
        var references = findSubjectBusinessReferences(scope, subject.year(), subject.versionCode(), List.of(subject), false);
        return references.isEmpty() ? DeleteReferences.UNKNOWN : DeleteReferences.EXISTS;
    }

    record DeleteVersionFacts(boolean usedInOtherYear, boolean inherited) { }

    default DeleteVersionFacts findDeleteVersionFacts(SubjectViewScope scope, AccountingSubjectRecord subject) {
        throw new TenantLifecycleFenceException("科目删除预检版本事实读取未接线");
    }

    default boolean hasInheritedSubject(SubjectContentWriteScope scope, AccountingSubjectRecord subject) {
        throw new TenantLifecycleFenceException("科目删除继承引用读取未接线");
    }

    record SubjectBusinessReference(String referenceType, String status, String periodClassification,
        boolean versionBinding, ReferenceUse maintenanceUse, String ruleScope, List<String> subjectCodes,
        int groupMemberCount, String ruleName, String boundVersionCode) {
        public SubjectBusinessReference {
            subjectCodes = List.copyOf(subjectCodes);
        }

        public SubjectBusinessReference(String referenceType, String status, String periodClassification,
            boolean versionBinding, ReferenceUse maintenanceUse, String ruleScope, List<String> subjectCodes) {
            this(referenceType, status, periodClassification, versionBinding, maintenanceUse, ruleScope, subjectCodes,
                0, null, null);
        }

        public SubjectBusinessReference(String referenceType, String status, String periodClassification,
            boolean versionBinding, ReferenceUse maintenanceUse, String ruleScope, List<String> subjectCodes,
            int groupMemberCount) {
            this(referenceType, status, periodClassification, versionBinding, maintenanceUse, ruleScope, subjectCodes,
                groupMemberCount, null, null);
        }

        public SubjectBusinessReference(String referenceType, String status, String periodClassification,
            boolean versionBinding, ReferenceUse maintenanceUse, String ruleScope) {
            this(referenceType, status, periodClassification, versionBinding, maintenanceUse, ruleScope, List.of());
        }

        public SubjectBusinessReference(String referenceType, String status, String periodClassification, boolean versionBinding) {
            this(referenceType, status, periodClassification, versionBinding, ReferenceUse.UNKNOWN, null);
        }
    }

    void save(AccountingSubjectRecord record);

    void saveAll(List<AccountingSubjectRecord> records);

    default List<SubjectBusinessReference> findSubjectBusinessReferences(SubjectReferenceReadScope scope,
        int year, String versionCode, List<AccountingSubjectRecord> subjects, boolean includeVersionBindings) {
        throw new TenantLifecycleFenceException("科目固定业务引用读取未接线");
    }

    Optional<AccountingSubjectRecord> find(String tenantCode, int year, String subjectCode);

    Optional<AccountingSubjectRecord> find(String tenantCode, int year, String versionCode, String subjectCode);

    default Optional<AccountingSubjectRecord> findBusinessSubject(AccountingBusinessReadScope scope,
        String subjectCode) {
        Objects.requireNonNull(scope);
        return find(scope.getTenantCode(), scope.getYear(), scope.getVersionCode(), subjectCode);
    }

    default List<AccountingSubjectRecord> findBusinessSubjects(AccountingBusinessReadScope scope) {
        Objects.requireNonNull(scope);
        return findByTenantYearAndVersion(scope.getTenantCode(), scope.getYear(), scope.getVersionCode());
    }

    default List<AccountingSubjectRecord> findBusinessSubjects(AccountingBusinessReadScope scope, String versionCode) {
        Objects.requireNonNull(scope);
        if (versionCode == null || versionCode.isBlank()) throw new IllegalArgumentException("科目来源版本无效");
        return findByTenantYearAndVersion(scope.getTenantCode(), scope.getYear(), versionCode);
    }
    default List<AccountingSubjectRecord> findExternalBusinessSubjects(ExternalAccountingBusinessReadScope scope) {
        throw new TenantLifecycleFenceException("外部科目固定读取未接线");
    }

    default CurrentBusinessSubjects readReportBusinessSubjects(ReportReadScope scope, int year) {
        throw new TenantLifecycleFenceException("报表科目固定读取未接线");
    }

    default CurrentBusinessSubjects readReportBusinessSubjects(ReportWriteScope scope, int year) {
        throw new TenantLifecycleFenceException("报表科目固定读取未接线");
    }

    default List<AccountingSubjectRecord> findReportSubjects(ReportReadScope scope, int year,
        String versionCode) {
        throw new TenantLifecycleFenceException("报表科目来源版本读取未接线");
    }

    default List<AccountingSubjectRecord> findReportSubjects(ReportWriteScope scope, int year,
        String versionCode) {
        throw new TenantLifecycleFenceException("报表科目来源版本读取未接线");
    }

    default CurrentBusinessSubjects readAssetBusinessSubjects(AssetBusinessScope scope, int year) {
        Objects.requireNonNull(scope);
        scope.beforeSql();
        try {
            AssetBusinessScope.requireForSql(scope, BusinessTableAccess.select("accounting_subject"),
                BusinessTableAccess.select("accounting_subject_version"),
                BusinessTableAccess.select("accounting_subject_year_version"));
            String versionCode = activeBusinessVersionCode(findVersions(scope.getTenantCode(), year),
                scope.getTenantCode(), year);
            return new CurrentBusinessSubjects(versionCode, versionCode == null ? List.of()
                : findByTenantYearAndVersion(scope.getTenantCode(), year, versionCode));
        } finally {
            scope.afterSql();
        }
    }
    default Optional<AccountingSubjectRecord> findFundBusinessSubject(FundBusinessScope scope,
        int year, String subjectCode) {
        Objects.requireNonNull(scope);
        if (subjectCode == null || subjectCode.isBlank()) throw new IllegalArgumentException("科目编码无效");
        scope.beforeSql();
        try {
            FundBusinessScope.requireForSql(scope, BusinessTableAccess.select("accounting_subject"),
                BusinessTableAccess.select("accounting_subject_version"),
                BusinessTableAccess.select("accounting_subject_year_version"));
            String versionCode = activeBusinessVersionCode(findVersions(scope.getTenantCode(), year),
                scope.getTenantCode(), year);
            return versionCode == null ? Optional.empty()
                : find(scope.getTenantCode(), year, versionCode, subjectCode);
        } finally {
            scope.afterSql();
        }
    }

    default Optional<AccountingSubjectRecord> findFundBusinessSubjectById(FundBusinessScope scope,
        int year, long subjectId) {
        throw new TenantLifecycleFenceException("资金科目按身份固定读取未接线");
    }

    default int markAssetBusinessSubjectUsed(AssetBusinessScope scope, int year, String subjectCode,
        String usage) {
        validateBusinessSubjectUsage(subjectCode, usage);
        Objects.requireNonNull(scope);
        scope.beforeSql();
        try {
            AssetBusinessScope.requireForSql(scope, BusinessTableAccess.update("accounting_subject"));
            String versionCode = activeBusinessVersionCode(findVersions(scope.getTenantCode(), year),
                scope.getTenantCode(), year);
            if (versionCode == null) return 0;
            markUsed(scope.getTenantCode(), year, versionCode, subjectCode, usage);
            return 1;
        } finally {
            scope.afterSql();
        }
    }

    default int markFundBusinessSubjectUsed(FundBusinessScope scope, int year, String subjectCode,
        String usage) {
        validateBusinessSubjectUsage(subjectCode, usage);
        Objects.requireNonNull(scope);
        scope.beforeSql();
        try {
            FundBusinessScope.requireForSql(scope, BusinessTableAccess.update("accounting_subject"));
            String versionCode = activeBusinessVersionCode(findVersions(scope.getTenantCode(), year),
                scope.getTenantCode(), year);
            if (versionCode == null) return 0;
            markUsed(scope.getTenantCode(), year, versionCode, subjectCode, usage);
            return 1;
        } finally {
            scope.afterSql();
        }
    }
    static String activeBusinessVersionCode(List<AccountingSubjectVersionConfig> versions,
        String tenantCode, int year) {
        List<AccountingSubjectVersionConfig> active = versions.stream()
            .filter(config -> config.tenantCode().equals(tenantCode) && config.year() == year
                && "启用".equals(config.status()))
            .toList();
        if (active.size() > 1) throw new TenantLifecycleFenceException("年度科目存在多个启用版本");
        if (active.isEmpty()) return null;
        String versionCode = active.getFirst().versionCode();
        if (versionCode == null || versionCode.isBlank()) {
            throw new TenantLifecycleFenceException("年度科目启用关系版本身份无效");
        }
        return versionCode;
    }

    static void validateBusinessSubjectUsage(String subjectCode, String usage) {
        if (subjectCode == null || subjectCode.isBlank() || usage == null || usage.isBlank()) {
            throw new IllegalArgumentException("科目使用引用无效");
        }
    }

    default int markBusinessSubjectUsed(AccountingBusinessReadScope readScope,
        AccountingBusinessWriteScope writeScope, String subjectCode, String usage) {
        validateBusinessSubjectUsageScopes(readScope, writeScope);
        markUsed(readScope.getTenantCode(), readScope.getYear(), readScope.getVersionCode(), subjectCode, usage);
        return 1;
    }
    static void validateBusinessSubjectUsageScopes(AccountingBusinessReadScope readScope,
        AccountingBusinessWriteScope writeScope) {
        Objects.requireNonNull(readScope);
        Objects.requireNonNull(writeScope);
        int readYear = readScope.getYear();
        String readVersionCode = readScope.getVersionCode();
        String readTenantCode = readScope.getTenantCode();
        int writeYear = writeScope.getYear();
        String writeVersionCode = writeScope.getVersionCode();
        readScope.beforeSql();
        String readSubjectTable;
        boolean readClaimed = false;
        try {
            AccountingBusinessReadScope.requireForSql(readScope);
            readClaimed = true;
            readSubjectTable = readScope.getAccountingSubjectTable();
        } finally {
            if (readClaimed) readScope.afterSql();
        }
        writeScope.beforeSql();
        String writeSubjectTable;
        boolean writeClaimed = false;
        try {
            AccountingBusinessWriteScope.requireForSql(writeScope);
            writeClaimed = true;
            writeSubjectTable = writeScope.getAccountingSubjectUsageTable();
        } finally {
            if (writeClaimed) writeScope.afterSql();
        }
        if (readTenantCode == null || readTenantCode.isBlank()
            || readVersionCode == null || readVersionCode.isBlank()
            || readSubjectTable == null || writeSubjectTable == null
            || readYear != writeYear || !Objects.equals(readVersionCode, writeVersionCode)
            || !Objects.equals(readSubjectTable, writeSubjectTable)) {
            throw new TenantLifecycleFenceException("科目使用引用范围不匹配");
        }
    }

    List<AccountingSubjectRecord> findByTenantAndYear(String tenantCode, int year);

    List<AccountingSubjectRecord> findByTenantYearAndVersion(String tenantCode, int year, String versionCode);

    void saveChange(AccountingSubjectChangeRecord record);

    long nextChangeId();

    List<AccountingSubjectChangeRecord> findChanges(String tenantCode, int year);

    default List<AccountingSubjectChangeRecord> findVersionChanges(String tenantCode, int year) {
        return findChanges(tenantCode, year);
    }

    AccountingSubjectVersionConfig saveVersion(AccountingSubjectVersionConfig config);

    List<AccountingSubjectVersionConfig> findVersions(String tenantCode, int year);

    default SubjectViewRead readSubjectView(String tenantCode, int year, String versionCode,
        SubjectViewAction action) {
        Objects.requireNonNull(action);
        List<AccountingSubjectVersionConfig> versions = findVersions(tenantCode, year);
        boolean yearRelationExists = !versions.isEmpty();
        String requestedVersionCode = versionCode == null || versionCode.isBlank() ? null : versionCode.trim();
        List<AccountingSubjectVersionConfig> targets = versions.stream()
            .filter(config -> requestedVersionCode == null
                ? "启用".equals(config.status())
                : requestedVersionCode.equals(config.versionCode()))
            .toList();
        List<String> selected = targets.stream().map(AccountingSubjectVersionConfig::versionCode).toList();
        if (targets.size() != 1) return new SubjectViewRead(yearRelationExists, selected, List.of());
        var target = targets.getFirst();
        if (requestedVersionCode == null && !AccountingSubjectVersionConfig.ACTIVE.equals(target.lifecycleStatus())) {
            throw new TenantLifecycleFenceException("科目年度启用关系与版本生命周期不一致");
        }
        var relation = new AccountingSubjectTreeResponse.VersionRelation(target.year(), target.versionCode(),
            target.status(), target.effectiveYears(), null, null,
            target.createdAt() == null ? null : target.createdAt().toString());
        return new SubjectViewRead(yearRelationExists, selected,
            findByTenantYearAndVersion(tenantCode, year, target.versionCode()), Map.of(), relation);
    }

    default List<AccountingSubjectVersionConfig> findVersionSummaries(String tenantCode, int year) {
        return findVersions(tenantCode, year);
    }

    record VersionSummary(AccountingSubjectVersionConfig version, int subjectCount) {}

    default List<VersionSummary> findVersionSummariesWithCounts(String tenantCode, int year) {
        return findVersionSummaries(tenantCode, year).stream()
            .map(version -> new VersionSummary(version, countSubjectsForVersionSummary(tenantCode, year, version.versionCode())))
            .toList();
    }

    default List<AccountingSubjectRecord> findVersionSubjectsForSummary(String tenantCode, int year,
        String versionCode) {
        return findByTenantYearAndVersion(tenantCode, year, versionCode);
    }

    default int countSubjectsForVersionSummary(String tenantCode, int year, String versionCode) {
        return findByTenantYearAndVersion(tenantCode, year, versionCode).size();
    }

    boolean isVersionUsedInOtherYear(String tenantCode, int year, String versionCode);

    default List<AccountingSubjectVersionConfig> findContentVersionSummaries(
        SubjectContentWriteScope scope, int year) {
        throw new TenantLifecycleFenceException("科目内容事务内版本关系读取未接线");
    }

    default boolean isVersionUsedInOtherYear(SubjectContentWriteScope scope, int year, String versionCode) {
        throw new TenantLifecycleFenceException("科目内容事务内跨年引用检查未接线");
    }

    default boolean isVersionUsedInOtherYear(SubjectVersionManageScope scope, int year, String versionCode) {
        throw new TenantLifecycleFenceException("科目版本事务内跨年引用检查未接线");
    }

    boolean hasVersionsBefore(String tenantCode, int year);

    void deleteVersion(String tenantCode, int year, String versionCode);

    void delete(String tenantCode, int year, String subjectCode);

    void delete(String tenantCode, int year, String versionCode, String subjectCode);

    void markUsed(String tenantCode, int year, String subjectCode, String usage);

    void markUsed(String tenantCode, int year, String versionCode, String subjectCode, String usage);

    default void markUsed(com.fms.tenant.TenantService.ProvisioningContext context,
        int year, String versionCode, String subjectCode, String usage) {
        throw new TenantLifecycleFenceException("企业创建科目引用标记写入未接线");
    }

    void clear();

    default List<AccountingSubjectRecord> findByTenantAndYear(
        com.fms.tenant.TenantTableRouteService.SubjectContentWriteScope scope, int year) {
        throw new TenantLifecycleFenceException("科目内容事务内列表读取未接线");
    }

    default List<AccountingSubjectRecord> findByTenantYearAndVersion(
        com.fms.tenant.TenantTableRouteService.SubjectContentWriteScope scope, int year, String versionCode) {
        throw new TenantLifecycleFenceException("科目内容事务内版本读取未接线");
    }

    default Optional<AccountingSubjectRecord> find(
        com.fms.tenant.TenantTableRouteService.SubjectContentWriteScope scope, int year,
        String versionCode, String subjectCode) {
        throw new TenantLifecycleFenceException("科目内容事务内科目读取未接线");
    }

    default void save(com.fms.tenant.TenantTableRouteService.SubjectContentWriteScope scope,
        AccountingSubjectRecord record) {
        throw new TenantLifecycleFenceException("科目内容固定写入未接线");
    }

    default void saveCreatedParentLeaf(
        com.fms.tenant.TenantTableRouteService.SubjectContentWriteScope scope, AccountingSubjectRecord record) {
        throw new TenantLifecycleFenceException("科目新增上级末级标记写入未接线");
    }

    default void restoreParentLeafAfterDeletion(com.fms.tenant.TenantTableRouteService.SubjectContentWriteScope scope,
        AccountingSubjectRecord previous, AccountingSubjectRecord restored) {
        throw new TenantLifecycleFenceException("科目删除上级末级恢复写入未接线");
    }

    default void saveAll(com.fms.tenant.TenantTableRouteService.SubjectContentWriteScope scope,
        List<AccountingSubjectRecord> records) {
        throw new TenantLifecycleFenceException("科目内容批量写入未接线");
    }

    default void delete(com.fms.tenant.TenantTableRouteService.SubjectContentWriteScope scope,
        int year, String versionCode, String subjectCode) {
        throw new TenantLifecycleFenceException("科目内容固定删除未接线");
    }

    default void saveChange(com.fms.tenant.TenantTableRouteService.SubjectContentWriteScope scope,
        AccountingSubjectChangeRecord record) {
        throw new TenantLifecycleFenceException("科目内容变更历史写入未接线");
    }

    default AccountingSubjectChangeRecord saveContentChangeAndReadBack(SubjectContentWriteScope scope,
        AccountingSubjectChangeRecord record) {
        throw new TenantLifecycleFenceException("科目内容变更历史写入读回未接线");
    }

    default List<AccountingSubjectVersionConfig> findVersionSummaries(
        com.fms.tenant.TenantTableRouteService.SubjectVersionManageScope scope, int year) {
        throw new TenantLifecycleFenceException("科目版本摘要读取未接线");
    }

    default boolean hasVersionsBefore(
        com.fms.tenant.TenantTableRouteService.SubjectVersionManageScope scope, int year) {
        throw new TenantLifecycleFenceException("科目历史版本检查未接线");
    }

    default boolean hasSubjectsForYear(
        com.fms.tenant.TenantTableRouteService.SubjectVersionManageScope scope, int year) {
        throw new TenantLifecycleFenceException("科目年度内容检查未接线");
    }

    default List<AccountingSubjectRecord> findVersionSubjects(
        com.fms.tenant.TenantTableRouteService.SubjectVersionManageScope scope, int year, String versionCode) {
        throw new TenantLifecycleFenceException("科目版本内容读取未接线");
    }

    default List<AccountingSubjectChangeRecord> findVersionChanges(
        com.fms.tenant.TenantTableRouteService.SubjectVersionManageScope scope, int year) {
        throw new TenantLifecycleFenceException("科目版本变更历史读取未接线");
    }

    default boolean hasVersionHistory(
        com.fms.tenant.TenantTableRouteService.SubjectVersionManageScope scope, int year, String versionCode) {
        throw new TenantLifecycleFenceException("科目版本历史保护检查未接线");
    }

    default int countSubjectsForVersion(
        com.fms.tenant.TenantTableRouteService.SubjectVersionManageScope scope, int year, String versionCode) {
        throw new TenantLifecycleFenceException("科目版本计数读取未接线");
    }

    default AccountingSubjectVersionConfig saveVersion(
        com.fms.tenant.TenantTableRouteService.SubjectVersionManageScope scope,
        AccountingSubjectVersionConfig config) {
        throw new TenantLifecycleFenceException("科目版本固定写入未接线");
    }

    default void saveAll(com.fms.tenant.TenantTableRouteService.SubjectVersionManageScope scope,
        List<AccountingSubjectRecord> records) {
        throw new TenantLifecycleFenceException("科目版本复制批量写入未接线");
    }

    default void saveChange(com.fms.tenant.TenantTableRouteService.SubjectVersionManageScope scope,
        AccountingSubjectChangeRecord record) {
        throw new TenantLifecycleFenceException("科目版本变更历史写入未接线");
    }

    default void deleteVersion(com.fms.tenant.TenantTableRouteService.SubjectVersionManageScope scope,
        int year, String versionCode) {
        throw new TenantLifecycleFenceException("科目版本固定删除未接线");
    }

    default void saveYearEvent(com.fms.tenant.TenantTableRouteService.SubjectVersionManageScope scope,
        AccountingSubjectYearEventRow event) {
        throw new TenantLifecycleFenceException("科目版本年度事件写入未接线");
    }

    default AccountingSubjectYearEventRow saveYearEventForAudit(
        com.fms.tenant.TenantTableRouteService.SubjectVersionManageScope scope, AccountingSubjectYearEventRow event) {
        throw new TenantLifecycleFenceException("科目版本年度事件写后读回未接线");
    }

    default List<AccountingSubjectVersionConfig> findVersions(
        com.fms.tenant.TenantTableRouteService.SubjectInitializationScope scope, int year) {
        throw new TenantLifecycleFenceException("科目初始化版本读取未接线");
    }

    default List<AccountingSubjectRecord> findByTenantAndYear(
        com.fms.tenant.TenantTableRouteService.SubjectInitializationScope scope, int year) {
        throw new TenantLifecycleFenceException("科目初始化列表读取未接线");
    }

    default boolean hasVersionsBefore(
        com.fms.tenant.TenantTableRouteService.SubjectInitializationScope scope, int year) {
        throw new TenantLifecycleFenceException("科目初始化历史版本检查未接线");
    }

    default List<AccountingSubjectVersionConfig> lockSystemPresetCandidates(
        com.fms.tenant.TenantTableRouteService.SubjectInitializationScope scope, int year) {
        throw new TenantLifecycleFenceException("科目系统预置来源锁定未接线");
    }

    default List<AccountingSubjectRecord> findSystemPresetSubjects(
        com.fms.tenant.TenantTableRouteService.SubjectInitializationScope scope, int year, String versionCode) {
        throw new TenantLifecycleFenceException("科目系统预置来源读取未接线");
    }

    default void save(com.fms.tenant.TenantTableRouteService.SubjectInitializationScope scope,
        AccountingSubjectRecord record) {
        throw new TenantLifecycleFenceException("科目初始化固定写入未接线");
    }

    default void saveAll(com.fms.tenant.TenantTableRouteService.SubjectInitializationScope scope,
        List<AccountingSubjectRecord> records) {
        throw new TenantLifecycleFenceException("科目初始化批量写入未接线");
    }

    default void saveChange(com.fms.tenant.TenantTableRouteService.SubjectInitializationScope scope,
        AccountingSubjectChangeRecord record) {
        throw new TenantLifecycleFenceException("科目初始化变更历史写入未接线");
    }

    default AccountingSubjectVersionConfig saveVersion(
        com.fms.tenant.TenantTableRouteService.SubjectInitializationScope scope,
        AccountingSubjectVersionConfig config) {
        throw new TenantLifecycleFenceException("科目初始化版本写入未接线");
    }

    default List<String> findOccupiedVersionCodes(
        com.fms.tenant.TenantTableRouteService.SubjectInitializationScope scope, int year) {
        throw new TenantLifecycleFenceException("科目初始化已占版本码读取未接线");
    }

    default List<String> findOccupiedVersionCodes(com.fms.tenant.TenantService.ProvisioningContext context, int year) {
        throw new TenantLifecycleFenceException("企业创建已占科目版本码读取未接线");
    }

    default void saveYearEvent(com.fms.tenant.TenantTableRouteService.SubjectInitializationScope scope,
        AccountingSubjectYearEventRow event) {
        throw new TenantLifecycleFenceException("科目初始化年度事件写入未接线");
    }

    default List<AccountingSubjectVersionConfig> findVersions(
        com.fms.tenant.TenantService.ProvisioningContext context, int year) {
        throw new TenantLifecycleFenceException("企业创建科目版本读取未接线");
    }

    default List<AccountingSubjectRecord> findByTenantAndYear(
        com.fms.tenant.TenantService.ProvisioningContext context, int year) {
        throw new TenantLifecycleFenceException("企业创建科目列表读取未接线");
    }

    default List<AccountingSubjectVersionConfig> lockSystemPresetCandidates(
        com.fms.tenant.TenantService.ProvisioningContext context, int year) {
        throw new TenantLifecycleFenceException("企业创建预置来源锁定未接线");
    }

    default List<AccountingSubjectRecord> findSystemPresetSubjects(
        com.fms.tenant.TenantService.ProvisioningContext context, int year, String versionCode) {
        throw new TenantLifecycleFenceException("企业创建预置来源读取未接线");
    }

    default void save(com.fms.tenant.TenantService.ProvisioningContext context,
        AccountingSubjectRecord record) {
        throw new TenantLifecycleFenceException("企业创建科目固定写入未接线");
    }

    default void saveAll(com.fms.tenant.TenantService.ProvisioningContext context,
        List<AccountingSubjectRecord> records) {
        throw new TenantLifecycleFenceException("企业创建科目批量写入未接线");
    }

    default void saveChange(com.fms.tenant.TenantService.ProvisioningContext context,
        AccountingSubjectChangeRecord record) {
        throw new TenantLifecycleFenceException("企业创建科目变更历史写入未接线");
    }

    default AccountingSubjectVersionConfig saveVersion(com.fms.tenant.TenantService.ProvisioningContext context,
        AccountingSubjectVersionConfig config) {
        throw new TenantLifecycleFenceException("企业创建科目版本写入未接线");
    }

    default void saveYearEvent(com.fms.tenant.TenantService.ProvisioningContext context,
        AccountingSubjectYearEventRow event) {
        throw new TenantLifecycleFenceException("企业创建科目年度事件写入未接线");
    }

    default List<AccountingSubjectVersionConfig> findSystemPresetVersions(
        com.fms.tenant.TenantTableRouteService.SystemSubjectPresetScope scope, int year) {
        throw new TenantLifecycleFenceException("系统科目预置版本读取未接线");
    }

    default List<AccountingSubjectVersionConfig> findSystemPresetVersions(
        com.fms.tenant.TenantTableRouteService.SubjectVersionManageScope scope, int year) {
        throw new TenantLifecycleFenceException("企业复制系统预置版本读取未接线");
    }

    default List<AccountingSubjectVersionConfig> lockSystemPresetVersionForCopy(
        com.fms.tenant.TenantTableRouteService.SystemSubjectPresetScope scope, int year, String versionCode) {
        throw new TenantLifecycleFenceException("系统科目预置来源锁定未接线");
    }

    default List<AccountingSubjectVersionConfig> lockSystemPresetVersionForStatusChange(
        com.fms.tenant.TenantTableRouteService.SystemSubjectPresetScope scope, int year, String versionCode) {
        throw new TenantLifecycleFenceException("系统科目预置版本状态锁定未接线");
    }

    default List<AccountingSubjectRecord> findSystemPresetSubjects(
        com.fms.tenant.TenantTableRouteService.SystemSubjectPresetScope scope, int year, String versionCode) {
        throw new TenantLifecycleFenceException("系统科目预置内容读取未接线");
    }

    default List<AccountingSubjectChangeRecord> findSystemPresetChanges(
        com.fms.tenant.TenantTableRouteService.SystemSubjectPresetScope scope, int year) {
        throw new TenantLifecycleFenceException("系统科目预置变更历史读取未接线");
    }

    default long countSystemPresetSubjects(
        com.fms.tenant.TenantTableRouteService.SystemSubjectPresetScope scope, int year, String versionCode) {
        throw new TenantLifecycleFenceException("系统科目预置内容计数未接线");
    }

    default List<AccountingSubjectRecord> findSystemPresetSubjectsForCopy(
        com.fms.tenant.TenantTableRouteService.SubjectVersionManageScope scope, int year, String versionCode) {
        throw new TenantLifecycleFenceException("企业复制系统科目预置内容读取未接线");
    }

    default void insertSystemPresetSubjects(
        com.fms.tenant.TenantTableRouteService.SystemSubjectPresetScope scope,
        List<AccountingSubjectRecord> records) {
        throw new TenantLifecycleFenceException("系统科目预置内容插入未接线");
    }

    default void writeSystemPresetDraftSubject(com.fms.tenant.TenantTableRouteService.SystemSubjectPresetScope scope,
        AccountingSubjectRecord subject, AccountingSubjectRecord changedParent, boolean insert,
        AccountingSubjectMapper.SystemPresetCopyChange change) {
        throw new com.fms.tenant.TenantLifecycleFenceException("系统科目预置草稿写入未接线");
    }

    default AccountingSubjectVersionConfig insertSystemPresetVersion(
        com.fms.tenant.TenantTableRouteService.SystemSubjectPresetScope scope,
        AccountingSubjectVersionConfig config) {
        throw new TenantLifecycleFenceException("系统科目预置版本插入未接线");
    }

    default int updateSystemPresetVersionStatus(
        com.fms.tenant.TenantTableRouteService.SystemSubjectPresetScope scope, int year,
        String versionCode, String status) {
        throw new TenantLifecycleFenceException("系统科目预置版本状态更新未接线");
    }

    default void saveSystemPresetChange(
        com.fms.tenant.TenantTableRouteService.SystemSubjectPresetScope scope,
        AccountingSubjectChangeRecord record) {
        throw new TenantLifecycleFenceException("系统科目预置变更历史写入未接线");
    }
}
