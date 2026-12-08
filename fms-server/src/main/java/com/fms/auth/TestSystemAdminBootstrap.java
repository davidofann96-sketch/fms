package com.fms.auth;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Objects;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;

@Component
@Profile("test")
@ConditionalOnProperty(prefix = "fms.test.bootstrap", name = "enabled", havingValue = "true")
class TestSystemAdminBootstrap implements ApplicationRunner {
    private static final String REQUIRED_CATALOG = "finance_test";
    private static final String BOOTSTRAP_PASSWORD_PROPERTY = "fms.test.bootstrap.system-admin-password";
    private static final String BOOTSTRAP_ENABLED_PROPERTY = "fms.test.bootstrap.enabled";

    private final TransactionTemplate transactionTemplate;
    private final DataSource dataSource;
    private final TestPlatformIdentityBootstrapMapper identityMapper;
    private final PasswordEncoder passwordEncoder;
    private final Environment environment;

    @Autowired
    TestSystemAdminBootstrap(
        PlatformTransactionManager transactionManager,
        DataSource dataSource,
        TestPlatformIdentityBootstrapMapper identityMapper,
        PasswordEncoder passwordEncoder,
        Environment environment
    ) {
        this.transactionTemplate = new TransactionTemplate(Objects.requireNonNull(transactionManager));
        this.dataSource = Objects.requireNonNull(dataSource);
        this.identityMapper = Objects.requireNonNull(identityMapper);
        this.passwordEncoder = Objects.requireNonNull(passwordEncoder);
        this.environment = Objects.requireNonNull(environment);
    }

    TestSystemAdminBootstrap(
        AuthUserRepository legacyUsers,
        PasswordEncoder passwordEncoder,
        DataSource dataSource,
        Environment environment
    ) {
        throw new IllegalStateException("Legacy JSON-backed system identity bootstrap is disabled.");
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!environment.acceptsProfiles(Profiles.of("test"))
            || !environment.getProperty(BOOTSTRAP_ENABLED_PROPERTY, Boolean.class, false)) {
            throw new IllegalStateException("Test system identity bootstrap was not explicitly enabled.");
        }

        String password = environment.getProperty(BOOTSTRAP_PASSWORD_PROPERTY, "");
        if (!isStrongRandomPassword(password)) {
            throw new IllegalStateException("Test system identity bootstrap requires a strong random password.");
        }

        transactionTemplate.executeWithoutResult(status -> {
            requireFinanceTestTransaction();
            String passwordHash = passwordEncoder.encode(password);
            if (passwordHash == null || passwordHash.isBlank()) {
                throw new IllegalStateException("Test system identity bootstrap could not encode its credential.");
            }
            identityMapper.provisionSystemAdmin(passwordHash);
        });
    }

    private void requireFinanceTestTransaction() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Test system identity bootstrap requires its primary datasource transaction.");
        }

        Connection connection = DataSourceUtils.getConnection(dataSource);
        try {
            if (!DataSourceUtils.isConnectionTransactional(connection, dataSource)) {
                throw new IllegalStateException("Test system identity bootstrap requires its primary datasource transaction.");
            }
            if (!REQUIRED_CATALOG.equals(connection.getCatalog())) {
                throw new IllegalStateException("Test system identity bootstrap is restricted to finance_test.");
            }
        } catch (SQLException exception) {
            throw new IllegalStateException("Test system identity bootstrap could not verify its database.", exception);
        } finally {
            DataSourceUtils.releaseConnection(connection, dataSource);
        }
    }

    private boolean isStrongRandomPassword(String password) {
        return password != null
            && password.length() >= 24
            && password.chars().anyMatch(Character::isUpperCase)
            && password.chars().anyMatch(Character::isLowerCase)
            && password.chars().anyMatch(Character::isDigit)
            && password.chars().anyMatch(character -> !Character.isLetterOrDigit(character));
    }
}
