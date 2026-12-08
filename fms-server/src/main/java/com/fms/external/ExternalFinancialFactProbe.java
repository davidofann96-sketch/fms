package com.fms.external;

import com.fms.tenant.TenantFinancialFactProbe;
import org.springframework.context.annotation.DependsOn;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 外部接入产生的财务事实探针。
 *
 * <p>规范化表只把已经形成凭证血缘的数据视为财务事实；旧状态命名空间只把带有凭证
 * 编号的历史记录视为财务事实。查询或关系完整性异常必须留给
 * {@code TenantFinancialDataGuard} 做拒绝处理，不得被本探针静默当作“无财务事实”。</p>
 */
@Component
@Profile("!external-in-memory")
@DependsOn("externalIntegrationSchemaInitializer")
public class ExternalFinancialFactProbe implements TenantFinancialFactProbe {
    private final JdbcTemplate jdbcTemplate;
    private final ExternalDocumentRepository documentRepository;

    ExternalFinancialFactProbe(
        JdbcTemplate jdbcTemplate,
        ExternalDocumentRepository documentRepository
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.documentRepository = documentRepository;
    }

    @Override
    public String category() {
        return "外部接入凭证";
    }

    @Override
    public boolean hasFinancialFacts(String tenantCode) {
        return exists("""
            SELECT EXISTS(
                SELECT 1
                FROM external_document
                WHERE tenant_code = ?
                  AND current_voucher_id IS NOT NULL
            )
            """, tenantCode)
            || exists("""
                SELECT EXISTS(
                    SELECT 1
                    FROM external_voucher_link l
                    JOIN external_document_version v
                      ON v.id = l.document_version_id
                    JOIN external_document d
                      ON d.id = v.document_id
                    WHERE d.tenant_code = ?
                )
                """, tenantCode)
            || documentRepository.findByTenant(tenantCode).stream()
                .anyMatch(document -> document.voucherId() > 0);
    }

    private boolean exists(String sql, String tenantCode) {
        Integer result = jdbcTemplate.queryForObject(sql, Integer.class, tenantCode);
        return result != null && result != 0;
    }
}
