package com.fms.report;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.stereotype.Repository;

@Repository
@Profile("test")
class JdbcCashFlowManualItemRepository implements CashFlowManualItemRepository {
    private final JdbcTemplate jdbcTemplate;

    JdbcCashFlowManualItemRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public Map<String, BigDecimal> findByPeriod(String tenantCode, int year, int month) {
        Map<String, BigDecimal> result = new LinkedHashMap<>();
        jdbcTemplate.query(
            "SELECT item_key, period_amount FROM fms_cash_flow_manual_item WHERE tenant_code=? AND fiscal_year=? AND fiscal_month=?",
            (RowCallbackHandler) rs -> result.put(rs.getString("item_key"), rs.getBigDecimal("period_amount")),
            tenantCode, year, month
        );
        return result;
    }

    @Override
    public synchronized BigDecimal save(String tenantCode, int year, int month, String itemKey, BigDecimal amount, String remark) {
        BigDecimal before = jdbcTemplate.query(
            "SELECT period_amount FROM fms_cash_flow_manual_item WHERE tenant_code=? AND fiscal_year=? AND fiscal_month=? AND item_key=?",
            rs -> rs.next() ? rs.getBigDecimal(1) : BigDecimal.ZERO,
            tenantCode, year, month, itemKey
        );
        jdbcTemplate.update("""
            INSERT INTO fms_cash_flow_manual_item
            (tenant_code, fiscal_year, fiscal_month, item_key, period_amount, remark, updated_at)
            VALUES (?, ?, ?, ?, ?, ?, NOW())
            ON DUPLICATE KEY UPDATE period_amount=VALUES(period_amount), remark=VALUES(remark), updated_at=NOW()
            """, tenantCode, year, month, itemKey, amount, remark == null ? "" : remark.trim());
        return before == null ? BigDecimal.ZERO : before;
    }

    @Override
    public boolean existsByTenant(String tenantCode) {
        Integer count = jdbcTemplate.queryForObject("""
            SELECT COUNT(*) FROM fms_cash_flow_manual_item
            WHERE tenant_code=?
            """, Integer.class, tenantCode);
        return count != null && count > 0;
    }
}
