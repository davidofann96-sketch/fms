package com.fms.report;

import com.fms.common.exception.BusinessException;
import com.fms.tenant.TenantTableRouteService;
import java.util.List;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.stereotype.Component;

/** 公共模板完整不可变版本和当前配置写入；调用方提供已鉴权scope、完整快照并同事务追加成功审计。 */
@Component
final class SystemReportTemplatePublication {
    private final SystemReportTemplateVersionMapper versions;
    private final SystemReportTemplateConfigurationMapper configuration;
    private final TransactionTemplate transaction;

    SystemReportTemplatePublication(DataSourceTransactionManager manager, SystemReportTemplateVersionMapper versions,
        SystemReportTemplateConfigurationMapper configuration) {
        this.versions = versions;
        this.configuration = configuration;
        this.transaction = new TransactionTemplate(manager);
    }

    void create(ReportTemplateVersionRow row) {
        int count = SystemReportTemplateConfigurationSqlProvider.publicationLineCount(row);
        if (!"v1".equals(row.versionCode())) throw invalid();
        transaction.executeWithoutResult(status -> {
            if (TransactionSynchronizationManager.isCurrentTransactionReadOnly()) throw invalid();
            if (configuration.insertCurrent(row) != 1) throw invalid();
            // 当前锁定读不沿用外层旧快照；键比较须捕获大小写变体的孤立事实。
            var oldVersions = configuration.lockExistingVersionOwners(row.templateCode());
            if (oldVersions == null || !oldVersions.isEmpty()) throw invalid();
            var oldLines = configuration.lockExistingLineOwners(row.templateCode());
            if (oldLines == null || !oldLines.isEmpty()) throw invalid();
            if (versions.append(row) != 1) throw invalid();
            insertLines(row, count);
        });
    }

    void save(ReportTemplateVersionRow row) {
        int count = SystemReportTemplateConfigurationSqlProvider.publicationLineCount(row);
        transaction.executeWithoutResult(status -> {
            if (TransactionSynchronizationManager.isCurrentTransactionReadOnly()) throw invalid();
            var reference = versions.lockCurrentReference(row.templateCode()).orElseThrow(SystemReportTemplatePublication::invalid);
            var retained = versions.findVersions(row.templateCode());
            if (reference.currentVersion() != null && retained.stream().noneMatch(old -> reference.currentVersion().equals(old.versionCode()))) {
                throw invalid();
            }
            // 父行锁下核对全部历史，缺失配置的旧身份仍然占码，不按数量发号。
            String nextCode = ReportTemplateVersionCode.next(retained.stream().map(ReportTemplateVersionRow::versionCode).toList());
            if (!nextCode.equals(row.versionCode())) throw invalid();
            if (versions.append(row) != 1 || configuration.updateCurrent(row) != 1) throw invalid();
            if (configuration.deleteCurrentLines(row) < 0) throw invalid();
            insertLines(row, count);
        });
    }

    void create(TenantTableRouteService.SystemReportTemplateWriteScope scope,
        ReportTemplateVersionRow row, SystemReportTemplateCurrentRow current, List<SystemReportTemplateLineRow> lines) {
        requirePublication(scope, row, current, lines);
        if (!"v1".equals(row.versionCode()) || TransactionSynchronizationManager.isCurrentTransactionReadOnly()) {
            throw invalid();
        }
        try {
            if (configuration.insertCurrentForSystemWrite(scope, current) != 1) throw invalid();
        } catch (DuplicateKeyException occupied) {
            throw firstPublicationConflict();
        }
        var oldVersions = configuration.lockExistingVersionOwnersForSystemWrite(scope, row.templateCode());
        var oldLines = configuration.lockExistingLineOwnersForSystemWrite(scope, row.templateCode());
        if (oldVersions == null || !oldVersions.isEmpty() || oldLines == null || !oldLines.isEmpty()) {
            throw firstPublicationConflict();
        }
        if (versions.appendForSystemWrite(scope, row) != 1) throw invalid();
        for (SystemReportTemplateLineRow line : lines) {
            if (configuration.insertCurrentLineForSystemWrite(scope, line) != 1) throw invalid();
        }
    }

    static BusinessException firstPublicationConflict() {
        return new BusinessException(409102, "系统报表模板已有主档或保留历史，不能首次发布", HttpStatus.CONFLICT);
    }

    /** 当前已授权公共scope中的发布；锁父行后按真实历史最大版本追加不可变完整版本。 */
    void publish(TenantTableRouteService.SystemReportTemplateWriteScope scope,
        ReportTemplateVersionRow row, SystemReportTemplateCurrentRow current,
        List<SystemReportTemplateLineRow> lines, int previousLineCount) {
        requirePublication(scope, row, current, lines);
        if (previousLineCount <= 0) throw invalid();
        transaction.executeWithoutResult(status -> {
            if (TransactionSynchronizationManager.isCurrentTransactionReadOnly()) throw invalid();
            var reference = versions.lockCurrentReferenceForSystemWrite(scope, row.templateCode())
                .orElseThrow(SystemReportTemplatePublication::invalid);
            var retained = versions.findVersionsForSystemWrite(scope, row.templateCode());
            if (reference.currentVersion() != null && retained.stream()
                .noneMatch(old -> reference.currentVersion().equals(old.versionCode()))) throw invalid();
            String nextCode = ReportTemplateVersionCode.next(retained.stream()
                .map(ReportTemplateVersionRow::versionCode).toList());
            if (!nextCode.equals(row.versionCode())) throw invalid();
            if (versions.appendForSystemWrite(scope, row) != 1
                || configuration.updateCurrentForSystemWrite(scope, current) != 1) throw invalid();
            if (configuration.deleteCurrentLinesForSystemWrite(scope, current.templateCode()) != previousLineCount) throw invalid();
            for (SystemReportTemplateLineRow line : lines) {
                if (configuration.insertCurrentLineForSystemWrite(scope, line) != 1) throw invalid();
            }
        });
    }

    private static void requirePublication(TenantTableRouteService.SystemReportTemplateWriteScope scope,
        ReportTemplateVersionRow row, SystemReportTemplateCurrentRow current, List<SystemReportTemplateLineRow> lines) {
        int count = SystemReportTemplateConfigurationSqlProvider.publicationLineCount(row);
        if (scope == null || current == null || lines == null || count != lines.size()
            || !row.templateCode().equals(current.templateCode())
            || !row.versionCode().equals(current.currentVersion())
            || !row.subjectVersionCode().equals(current.subjectVersionCode())
            || !row.visibleColumnsJson().equals(current.visibleColumnsJson())
            || !row.originalPublishedAtIso().equals(current.originalUpdatedAtIso())
            || !"已发布".equals(current.publishStatus()) || !Integer.valueOf(1).equals(current.enabled())
            || !Long.valueOf(count).equals(current.lineCount())
            || lines.stream().anyMatch(line -> line == null || !current.templateCode().equals(line.templateCode()))) {
            throw invalid();
        }
    }

    private void insertLines(ReportTemplateVersionRow row, int count) {
        for (int index = 0; index < count; index++) {
            if (configuration.insertCurrentLine(row, index) != 1) throw invalid();
        }
    }

    private static IllegalStateException invalid() {
        return new IllegalStateException("公共报表发布的身份、引用、事务或写入结果不符合约束");
    }
}
