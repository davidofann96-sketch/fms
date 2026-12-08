package com.fms.audit;

import org.springframework.jdbc.core.JdbcTemplate;

class AuditJdbcTemplateFactory {
    private final JdbcTemplate jdbcTemplate;

    AuditJdbcTemplateFactory(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    JdbcTemplate jdbcTemplate() {
        return jdbcTemplate;
    }
}
