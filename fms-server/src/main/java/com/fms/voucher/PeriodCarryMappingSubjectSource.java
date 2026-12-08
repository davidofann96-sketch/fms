package com.fms.voucher;

import com.fms.common.exception.BusinessException;
import com.fms.subject.SubjectYearVersionMissingException;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantTableRouteService.BusinessTableAccess;
import com.fms.tenant.TenantTableRouteService.PeriodBusinessScope;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import javax.sql.DataSource;
import org.apache.ibatis.session.ExecutorType;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.datasource.ConnectionHolder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 在08采用的原企业主库事务中读取04年度科目身份，供07映射固定本次真实目标。 */
@Component
class PeriodCarryMappingSubjectSource {
    private static final Set<String> CATEGORIES = Set.of("资产", "负债", "共同", "权益", "成本", "损益");

    private final SqlSessionTemplate sessions;
    private final DataSource primary;

    PeriodCarryMappingSubjectSource(SqlSessionTemplate sessions, DataSource primary) {
        this.sessions = sessions;
        this.primary = primary;
    }

    SubjectCatalog read(PeriodBusinessScope scope, int targetYear, List<String> fixedCodes, String profitLossDirection) {
        scope.requireCarryForwardAdoption();
        if (targetYear < 1 || targetYear > 9999 || fixedCodes.isEmpty()
            || fixedCodes.stream().anyMatch(code -> code == null || code.isBlank())) {
            throw new BusinessException(400, "结转模板采用年度无效", HttpStatus.BAD_REQUEST);
        }
        // 只读取本次规则需要的固定科目和对应方向损益范围，避免无关科目影响采用。
        var rows = mapper().read(scope, targetYear, fixedCodes, profitLossDirection);
        if (rows.isEmpty()) {
            throw new SubjectYearVersionMissingException(targetYear);
        }
        String versionCode = rows.getFirst().yearVersionCode();
        if (versionCode == null || versionCode.isBlank()) {
            throw new TenantLifecycleFenceException("年度科目启用关系版本身份无效");
        }

        List<Subject> subjects = new ArrayList<>();
        var rowIds = new HashSet<Long>();
        var stableIds = new HashSet<Long>();
        for (var row : rows) {
            if (!versionCode.equals(row.yearVersionCode())) {
                throw new BusinessException(2026, "当前年度启用科目版本不唯一", HttpStatus.CONFLICT);
            }
            if (!versionCode.equals(row.activeVersionCode())) {
                throw new BusinessException(409104, "年度启用关系与科目版本全局状态不一致", HttpStatus.CONFLICT);
            }
            // 外连接保留已启用版本，用于区分没有可选科目与没有启用关系。
            if (row.subjectCode() == null) continue;
            if (row.subjectCode().isBlank() || row.hasChildren() != 0 || !positive(row.subjectId())
                || !positive(row.stableSubjectId()) || !positive(row.contentRevision())
                || row.category() == null || !CATEGORIES.contains(row.category())
                || !("借".equals(row.direction()) || "贷".equals(row.direction()))
                || !rowIds.add(row.subjectId()) || !stableIds.add(row.stableSubjectId())) {
                throw new TenantLifecycleFenceException("当前年度启用末级科目的身份、修订或结构无法核实");
            }
            subjects.add(new Subject(row.subjectId(), row.stableSubjectId(), row.contentRevision(), row.subjectCode(),
                row.category(), row.direction()));
        }
        return new SubjectCatalog(targetYear, versionCode, List.copyOf(subjects));
    }

    boolean isProfitDistributionTarget(PeriodBusinessScope scope, SubjectCatalog catalog, String rootCode, String targetCode) {
        scope.requireCarryForwardAdoption();
        var mapper = mapper();
        return PlatformAccountingMappingDefinition.isInDistributionTree(rootCode, targetCode, code -> {
            var rows = PeriodCarryRuleVersionMapper.inScope(scope, BusinessTableAccess.select("accounting_subject"),
                () -> mapper.queryParent(scope, catalog.targetYear(), catalog.versionCode(), code));
            if (rows.size() != 1 || !code.equals(rows.getFirst().subjectCode())) return null;
            String parent = rows.getFirst().parentCode();
            return parent == null ? "" : parent;
        });
    }

    private PeriodCarryMappingSubjectMapper mapper() {
        // 与后续规则写入使用绑定的主库连接，避免从另一个事务取到不同的年度或科目版本。
        var environment = sessions.getSqlSessionFactory().getConfiguration().getEnvironment();
        if (!TransactionSynchronizationManager.isActualTransactionActive()
            || !(TransactionSynchronizationManager.getResource(primary) instanceof ConnectionHolder holder)
            || environment == null || environment.getDataSource() != primary
            || !(environment.getTransactionFactory() instanceof SpringManagedTransactionFactory)
            || sessions.getExecutorType() != ExecutorType.SIMPLE || sessions.getConnection() != holder.getConnection()) {
            throw new TenantLifecycleFenceException("结转科目读取须使用原企业主库事务");
        }
        return sessions.getMapper(PeriodCarryMappingSubjectMapper.class);
    }

    private static boolean positive(Long value) {
        return value != null && value > 0;
    }

    /** 04逻辑版主键为版码，所用年度关系由目标年和该版码共同定位。 */
    record SubjectCatalog(int targetYear, String versionCode, List<Subject> subjects) { }

    record Subject(long subjectId, long stableSubjectId, long contentRevision, String subjectCode,
                   String category, String direction) { }
}
