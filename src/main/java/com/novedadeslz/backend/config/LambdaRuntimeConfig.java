package com.novedadeslz.backend.config;

import org.springframework.context.annotation.Lazy;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.net.URI;
import java.nio.file.Path;
import java.util.List;

/** Fallar durante el arranque antes de recibir pedidos con una configuracion incompleta. */
@Component
@Profile("lambda")
@Lazy(false)
class LambdaRuntimeConfig {

    LambdaRuntimeConfig(Environment env) {
        for (String key : List.of("app.upload.local-dir", "spring.servlet.multipart.location", "server.tomcat.basedir")) {
            if (!Path.of(env.getRequiredProperty(key)).normalize().startsWith("/tmp")) {
                throw new IllegalStateException(key + " debe estar dentro de /tmp en Lambda");
            }
        }

        String task = env.getRequiredProperty("app.lambda.task");
        if ("cleanup".equals(task)) {
            return;
        }
        if (!"api".equals(task)) {
            throw new IllegalStateException("APP_LAMBDA_TASK debe ser api o cleanup");
        }

        // Sin las tres credenciales CloudinaryService guardaria los comprobantes en disco efimero.
        if (!StringUtils.hasText(env.getProperty("cloudinary.cloud-name"))
                || !StringUtils.hasText(env.getProperty("cloudinary.api-key"))
                || !StringUtils.hasText(env.getProperty("cloudinary.api-secret"))) {
            throw new IllegalStateException(
                    "La API Lambda requiere CLOUDINARY_CLOUD_NAME, CLOUDINARY_API_KEY y CLOUDINARY_API_SECRET");
        }

        if (env.getProperty("whatsapp.notifications.enabled", Boolean.class, false)) {
            // El enlace firmado y el formulario de confirmacion agregan /api/orders/... al final.
            URI base = requireHttps(env.getProperty("app.public-base-url"), "APP_PUBLIC_BASE_URL");
            if (base.getPath().replaceAll("/+$", "").endsWith("/api")) {
                throw new IllegalStateException("APP_PUBLIC_BASE_URL debe ir sin el sufijo /api");
            }
            requireHttps(env.getProperty("app.admin-orders-url"), "APP_ADMIN_ORDERS_URL");
        }
    }

    private static URI requireHttps(String value, String variable) {
        URI uri = URI.create(value == null ? "" : value);
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null) {
            throw new IllegalStateException(variable + " debe ser una URL publica HTTPS para WhatsApp");
        }
        return uri;
    }
}
