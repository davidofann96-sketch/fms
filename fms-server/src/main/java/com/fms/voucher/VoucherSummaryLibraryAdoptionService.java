package com.fms.voucher;

import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantService.ProvisioningContext;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class VoucherSummaryLibraryAdoptionService {
    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Shanghai");

    private final VoucherSummaryLibraryService sources;
    private final SqlSessionTemplate sessions;

    public VoucherSummaryLibraryAdoptionService(VoucherSummaryLibraryService sources, SqlSessionTemplate sessions) {
        this.sources = sources;
        this.sessions = sessions;
    }

    public record ProvisionedSummaryLibrary(String presetId, String sourceVersionNo, String sourceRevision,
        List<String> summaryIds) {
        public ProvisionedSummaryLibrary { summaryIds = List.copyOf(summaryIds); }
    }

    /** 原01调用方传入已冻结的实际组件版本，结果只取本次写入的企业摘要。 */
    @Transactional(propagation = Propagation.MANDATORY, isolation = Isolation.READ_COMMITTED)
    public ProvisionedSummaryLibrary copySelectedPresetForProvisioning(ProvisioningContext context,
        long presetId, long sourceVersionNo, long sourceRevision) {
        ProvisioningContext.requireForMapper(context);
        var environment = sessions.getSqlSessionFactory().getConfiguration().getEnvironment();
        if (!(environment.getTransactionFactory() instanceof SpringManagedTransactionFactory)) throw invalidCopy();
        context.requireMapperSource(environment.getDataSource());
        context.assertBound(sessions.getConnection());
        var summaries = sessions.getMapper(VoucherSummaryProvisioningMapper.class);
        var preset = sources.lockForAdoption(presetId, sourceVersionNo, sourceRevision);
        if (summaries.count(context) != 0 || preset.definition().items().isEmpty()) {
            throw new TenantLifecycleFenceException("企业摘要库已有内容或所选平台版本不完整");
        }
        String now = LocalDateTime.now(BUSINESS_ZONE).toString();
        List<String> ids = new ArrayList<>();
        for (var entry : preset.definition().items()) {
            if (summaries.containsText(context, entry.summaryText())) {
                throw new TenantLifecycleFenceException("所选摘要库在本企产生重复摘要");
            }
            var row = new VoucherCoreRow.Summary();
            row.category = entry.category();
            row.summaryText = entry.summaryText();
            row.updatedAt = now;
            if (summaries.insert(context, row) != 1 || row.summaryId == null || row.summaryId <= 0) {
                throw invalidCopy();
            }
            var stored = summaries.find(context, row.summaryId);
            if (stored == null || !row.summaryId.equals(stored.summaryId) || !Objects.equals(row.category, stored.category)
                || !row.summaryText.equals(stored.summaryText) || !now.equals(stored.updatedAt)
                || !Integer.valueOf(0).equals(stored.usageCount) || !Integer.valueOf(1).equals(stored.enabled)) {
                throw invalidCopy();
            }
            ids.add(row.summaryId.toString());
        }
        if (summaries.count(context) != ids.size()) throw invalidCopy();
        context.assertBound(sessions.getConnection());
        return new ProvisionedSummaryLibrary(preset.presetId(), preset.sourceVersionNo(), preset.sourceRevision(), ids);
    }

    private static TenantLifecycleFenceException invalidCopy() {
        return new TenantLifecycleFenceException("企业摘要库实际结果与冻结的平台版本不一致");
    }
}
