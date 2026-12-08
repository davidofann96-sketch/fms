package com.fms.audit;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class AuditArchiveJdbcTemplateFactory {
    private final JdbcTemplate jdbcTemplate;

    AuditArchiveJdbcTemplateFactory(String url, String username, String password) {
        DriverManagerDataSource source = new DriverManagerDataSource();
        source.setDriverClassName("com.mysql.cj.jdbc.Driver");
        source.setUrl(url);
        source.setUsername(username);
        source.setPassword(password);
        jdbcTemplate = new JdbcTemplate(source);
    }

    JdbcTemplate jdbcTemplate() { return jdbcTemplate; }
}
