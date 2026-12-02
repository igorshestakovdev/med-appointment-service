package com.uphill.appointments.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.uphill.appointments.config.props.SecurityProperties;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.validation.ValidationAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

class SecurityProfileConfigTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withInitializer(new ConfigDataApplicationContextInitializer())
            .withUserConfiguration(TestPropsConfig.class, ValidationAutoConfiguration.class);

    @Test
    void failsStartupWithoutDemoProfileOrExplicitCredentials() {
        contextRunner.run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure())
                    .hasMessageContaining("app.security");
        });
    }

    @Test
    void defaultProfileUsesSchemaOnlyLiquibaseContext() {
        contextRunner
                .withPropertyValues(
                        "app.security.user-username=prod-user",
                        "app.security.user-password=prod-user-pass",
                        "app.security.admin-username=prod-admin",
                        "app.security.admin-password=prod-admin-pass"
                )
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getEnvironment().getProperty("spring.liquibase.contexts"))
                            .isEqualTo("schema");
                });
    }

    @Test
    void demoProfileProvidesDemoCredentialsAndDemoLiquibaseContext() {
        contextRunner
                .withPropertyValues("spring.profiles.active=demo")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    SecurityProperties props = context.getBean(SecurityProperties.class);
                    assertThat(props.getUserUsername()).isEqualTo("patient-demo");
                    assertThat(props.getAdminUsername()).isEqualTo("admin-demo");
                    assertThat(context.getEnvironment().getProperty("spring.liquibase.contexts"))
                            .isEqualTo("schema,demo");
                });
    }

    @Configuration
    @EnableConfigurationProperties(SecurityProperties.class)
    static class TestPropsConfig {
    }
}
