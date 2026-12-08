package com.fms.audit;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

/** test 环境的审计归档连接；在线审计始终复用主业务数据源。 */
@Configuration
@Profile("test")
class AuditArchiveDataSourceConfiguration {
    @Bean
    AuditArchiveJdbcTemplateFactory auditArchiveJdbcTemplateFactory(
        @Value("${fms.audit.archive-datasource.url}") String url,
        @Value("${fms.audit.archive-datasource.username}") String username,
        @Value("${fms.audit.archive-datasource.password}") String password
    ) {
        return new AuditArchiveJdbcTemplateFactory(url, username, password);
    }
}
