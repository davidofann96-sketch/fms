package com.fms.audit;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;

@Configuration
@Profile("!audit-in-memory")
class AuditDataSourceConfiguration {
    @Bean
    AuditJdbcTemplateFactory auditJdbcTemplateFactory(JdbcTemplate jdbcTemplate) {
        return new AuditJdbcTemplateFactory(jdbcTemplate);
    }
}
