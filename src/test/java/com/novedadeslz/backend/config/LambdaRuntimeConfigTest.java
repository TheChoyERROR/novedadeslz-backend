package com.novedadeslz.backend.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.env.MockEnvironment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LambdaRuntimeConfigTest {

    private final MockEnvironment env = new MockEnvironment()
            .withProperty("app.lambda.task", "api")
            .withProperty("app.upload.local-dir", "/tmp/uploads")
            .withProperty("spring.servlet.multipart.location", "/tmp")
            .withProperty("server.tomcat.basedir", "/tmp/tomcat")
            .withProperty("cloudinary.cloud-name", "test")
            .withProperty("cloudinary.api-key", "test")
            .withProperty("cloudinary.api-secret", "test");

    @ParameterizedTest
    @ValueSource(strings = {"cloudinary.cloud-name", "cloudinary.api-key", "cloudinary.api-secret"})
    void apiRejectsIncompleteCloudinaryCredentials(String key) {
        env.setProperty(key, " ");
        assertThatThrownBy(() -> new LambdaRuntimeConfig(env))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("CLOUDINARY");
    }

    @Test
    void functionUrlCanBeConfiguredAfterProvisioningBeforeEnablingNotifications() {
        env.setProperty("app.public-base-url", "");
        assertThatCode(() -> new LambdaRuntimeConfig(env)).doesNotThrowAnyException();
        env.setProperty("whatsapp.notifications.enabled", "true");
        assertThatThrownBy(() -> new LambdaRuntimeConfig(env)).hasMessageContaining("APP_PUBLIC_BASE_URL");
        env.setProperty("app.public-base-url", "https://api.example/api/");
        assertThatThrownBy(() -> new LambdaRuntimeConfig(env)).hasMessageContaining("sin el sufijo /api");
        env.setProperty("app.public-base-url", "https://api.example/");
        assertThatThrownBy(() -> new LambdaRuntimeConfig(env)).hasMessageContaining("APP_ADMIN_ORDERS_URL");
        env.setProperty("app.admin-orders-url", "https://tienda.example/admin/orders");
        assertThatCode(() -> new LambdaRuntimeConfig(env)).doesNotThrowAnyException();
    }

    @Test
    void disallowsPathsOutsideTemporaryStorage() {
        env.setProperty("app.upload.local-dir", "/tmp/../opt/uploads");
        assertThatThrownBy(() -> new LambdaRuntimeConfig(env)).hasMessageContaining("/tmp");
    }

    @Test
    void disallowsUnknownTask() {
        env.setProperty("app.lambda.task", "typo");
        assertThatThrownBy(() -> new LambdaRuntimeConfig(env)).hasMessageContaining("APP_LAMBDA_TASK");
    }

    @Test
    void corsRequiresExactOriginsOrAnEmptyList() {
        assertThat(CorsConfig.parseOrigins("")).isEmpty();
        assertThatThrownBy(() -> CorsConfig.parseOrigins("*")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> CorsConfig.parseOrigins("https://tienda.example/path"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
