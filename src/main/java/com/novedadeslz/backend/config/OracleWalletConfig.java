package com.novedadeslz.backend.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zaxxer.hikari.HikariDataSource;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.services.secretsmanager.SecretsManagerClient;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.time.Duration;
import java.util.Base64;
import java.util.function.Function;

/** Instala mTLS antes del primer uso del pool. Las propiedades TLS son exclusivas de Oracle JDBC. */
@Component
@Profile("lambda")
final class OracleWalletConfig implements BeanPostProcessor, DisposableBean {
    private final String arn;
    private final Function<String, String> reader;
    private Path folder;
    private String password;

    @Autowired
    OracleWalletConfig(Environment env) {
        this(env.getProperty("ORACLE_WALLET_SECRET_ARN"), OracleWalletConfig::fetch);
    }

    OracleWalletConfig(String arn, Function<String, String> reader) {
        this.arn = arn;
        this.reader = reader;
    }

    private static String fetch(String arn) {
        try (var client = SecretsManagerClient.builder()
                .httpClientBuilder(UrlConnectionHttpClient.builder())
                .overrideConfiguration(c -> c.apiCallTimeout(Duration.ofSeconds(10)))
                .build()) {
            return client.getSecretValue(r -> r.secretId(arn)).secretString();
        }
    }

    @Override
    public synchronized Object postProcessBeforeInitialization(Object bean, String name) {
        if (StringUtils.hasText(arn) && bean instanceof HikariDataSource pool
                && pool.getJdbcUrl() != null && pool.getJdbcUrl().startsWith("jdbc:oracle:thin:")) {
            if (folder == null) install();
            configure(pool, "keyStore", "keystore.jks");
            configure(pool, "trustStore", "truststore.jks");
        }
        return bean;
    }

    private void install() {
        String secret = reader.apply(arn);
        try {
            var wallet = new ObjectMapper().readTree(secret);
            password = wallet.path("password").textValue();
            if (!StringUtils.hasText(password)) throw new IllegalArgumentException();
            folder = Files.createTempDirectory(Path.of("/tmp"), "lz-wallet-",
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
            writeStore("keystore.jks", wallet.path("keystore").textValue());
            writeStore("truststore.jks", wallet.path("truststore").textValue());
        } catch (IOException | GeneralSecurityException | RuntimeException e) {
            destroy();
            // Los errores del lector JSON pueden contener parte del secreto.
            throw new IllegalStateException("El wallet JKS de Oracle no se pudo cargar");
        }
    }

    private void writeStore(String name, String encoded) throws IOException, GeneralSecurityException {
        byte[] data = Base64.getDecoder().decode(encoded);
        KeyStore.getInstance("JKS").load(new ByteArrayInputStream(data), password.toCharArray());
        Path file = Files.createFile(folder.resolve(name),
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        Files.write(file, data);
    }

    private void configure(HikariDataSource pool, String key, String file) {
        String property = "javax.net.ssl." + key;
        pool.addDataSourceProperty(property, folder.resolve(file).toString());
        pool.addDataSourceProperty(property + "Password", password);
        pool.addDataSourceProperty(property + "Type", "JKS");
    }

    @Override
    public void destroy() {
        password = null;
        if (folder == null) return;
        try {
            Files.deleteIfExists(folder.resolve("keystore.jks"));
            Files.deleteIfExists(folder.resolve("truststore.jks"));
            Files.deleteIfExists(folder);
        } catch (IOException e) {
            throw new IllegalStateException("No se pudo limpiar el wallet local de Oracle", e);
        } finally {
            folder = null;
        }
    }
}
