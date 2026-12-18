package com.novedadeslz.backend.config;

import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.mock.env.MockEnvironment;

import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.KeyStore;
import java.util.Base64;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OracleWalletConfigTest {
    private static final String URL = "jdbc:oracle:thin:@tcps://test.invalid:1522/example";
    private static final String PASSWORD = "test-only";

    private static HikariDataSource pool(String url) {
        var dataSource = new HikariDataSource();
        dataSource.setJdbcUrl(url);
        return dataSource;
    }

    private static String store() throws Exception {
        var store = KeyStore.getInstance("JKS");
        store.load(null, PASSWORD.toCharArray());
        var bytes = new ByteArrayOutputStream();
        store.store(bytes, PASSWORD.toCharArray());
        return Base64.getEncoder().encodeToString(bytes.toByteArray());
    }

    @Test
    void appliesBothStoresBeforeInitializationOnlyOnceAndCleansUp() throws Exception {
        var calls = new AtomicInteger();
        String encoded = store();
        String json = """
                {"keystore":"%s","truststore":"%s","password":"%s"}
                """.formatted(encoded, encoded, PASSWORD);
        var before = new Properties();
        before.putAll(System.getProperties());
        Path folder;
        try (var ctx = new AnnotationConfigApplicationContext()) {
            ctx.getEnvironment().setActiveProfiles("lambda");
            ctx.registerBean(OracleWalletConfig.class, () -> new OracleWalletConfig("test-arn", arn -> {
                assertThat(arn).isEqualTo("test-arn");
                calls.incrementAndGet();
                return json;
            }));
            ctx.registerBean("oracle1", HikariDataSource.class, () -> pool(URL));
            ctx.registerBean("oracle2", HikariDataSource.class, () -> pool(URL));
            ctx.refresh();
            assertThat(calls.get()).isOne();
            Properties props = ctx.getBean("oracle1", HikariDataSource.class).getDataSourceProperties();
            assertThat(ctx.getBean("oracle2", HikariDataSource.class).getDataSourceProperties()).isEqualTo(props);
            folder = Path.of(props.getProperty("javax.net.ssl.keyStore")).getParent();
            assertThat(folder.getParent()).isEqualTo(Path.of("/tmp"));
            assertThat(Files.getPosixFilePermissions(folder)).isEqualTo(PosixFilePermissions.fromString("rwx------"));
            for (String key : List.of("javax.net.ssl.keyStore", "javax.net.ssl.trustStore")) {
                Path file = Path.of(props.getProperty(key));
                assertThat(Files.getPosixFilePermissions(file)).isEqualTo(PosixFilePermissions.fromString("rw-------"));
                assertThat(Files.readAllBytes(file)).isEqualTo(Base64.getDecoder().decode(encoded));
                assertThat(props.getProperty(key + "Password")).isEqualTo(PASSWORD);
                assertThat(props.getProperty(key + "Type")).isEqualTo("JKS");
                for (String suffix : List.of("", "Password", "Type")) {
                    assertThat(System.getProperty(key + suffix)).isEqualTo(before.getProperty(key + suffix));
                }
            }
        }
        assertThat(folder).doesNotExist();
    }

    @Test
    void leavesOtherDriversAndUnconfiguredOracleAlone() {
        try (var h2 = pool("jdbc:h2:mem:test"); var oracle = pool(URL)) {
            var configured = new OracleWalletConfig("test-arn", ignored -> { throw new AssertionError(); });
            configured.postProcessBeforeInitialization(h2, "local");
            new OracleWalletConfig(new MockEnvironment()).postProcessBeforeInitialization(oracle, "plain");
            assertThat(h2.getDataSourceProperties()).isEmpty();
            assertThat(oracle.getDataSourceProperties()).isEmpty();
        }
    }

    @Test
    void rejectsMalformedSecretsWithoutLeakingValuesOrConfiguringPartialTls() throws Exception {
        String goodStore = store();
        for (String json : List.of("broken secret", "{}",
                """
                {"keystore":"%s","truststore":"bad!","password":"test-only"}
                """.formatted(goodStore),
                """
                {"keystore":"%s","truststore":"%s","password":"wrong"}
                """.formatted(goodStore, goodStore))) {
            try (var oracle = pool(URL)) {
                var wallet = new OracleWalletConfig("test-arn", ignored -> json);
                assertThatThrownBy(() -> wallet.postProcessBeforeInitialization(oracle, "oracle"))
                        .isInstanceOf(IllegalStateException.class).hasMessage("El wallet JKS de Oracle no se pudo cargar")
                        .hasNoCause();
                assertThat(oracle.getDataSourceProperties()).isEmpty();
            }
        }
    }
}
