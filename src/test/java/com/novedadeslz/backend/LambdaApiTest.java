package com.novedadeslz.backend;

import com.novedadeslz.backend.config.AsyncConfig;
import com.novedadeslz.backend.controller.LambdaCleanupController;
import com.novedadeslz.backend.event.PaymentProofUploadedEvent;
import com.novedadeslz.backend.model.Order;
import com.novedadeslz.backend.repository.OrderRepository;
import com.novedadeslz.backend.service.WhatsAppNotificationService;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ApplicationContext;
import org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ActiveProfiles("lambda")
@AutoConfigureMockMvc
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:lambdaapi;MODE=Oracle;DB_CLOSE_ON_EXIT=FALSE",
        "cloudinary.cloud-name=test", "cloudinary.api-key=test", "cloudinary.api-secret=test",
        "WHATSAPP_NOTIFICATIONS_ENABLED=true",
        "app.public-base-url=https://api.example", "app.admin-orders-url=https://tienda.example/admin/orders",
        "CORS_ALLOWED_ORIGINS=https://tienda.example, https://prueba.example/"
})
class LambdaApiTest {

    @Autowired private ApplicationContext context;
    @Autowired private MockMvc mvc;
    @Autowired private HikariDataSource pool;
    @Autowired private OrderRepository orders;
    @Autowired private TransactionTemplate transactions;
    @MockitoBean private WhatsAppNotificationService whatsApp;

    @Test
    void apiHasNoBackgroundTasksAndUsesLambdaDefaults() {
        assertThat(context.getBeansOfType(ScheduledAnnotationBeanPostProcessor.class)).isEmpty();
        assertThat(context.containsBean(AsyncConfig.NOTIFICATIONS_EXECUTOR)).isFalse();
        assertThat(context.containsBean("flyway")).isFalse();
        assertThat(pool.getMaximumPoolSize()).isEqualTo(2);
        assertThat(pool.getMinimumIdle()).isZero();
        assertThat(context.getEnvironment().getProperty("spring.servlet.multipart.location")).isEqualTo("/tmp");
        assertThat(context.getEnvironment().getProperty("app.upload.local-dir")).isEqualTo("/tmp/uploads");
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void apiDoesNotExposeCleanupEvenToAnAdministrator() throws Exception {
        assertThat(context.getBeansOfType(LambdaCleanupController.class)).isEmpty();
        mvc.perform(post("/events")).andExpect(status().isForbidden());
    }

    @Test
    void acceptsOnlyConfiguredOriginsForBrowserRequests() throws Exception {
        mvc.perform(options("/api/orders").header("Origin", "https://prueba.example")
                        .header("Access-Control-Request-Method", "POST"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", "https://prueba.example"));
        mvc.perform(options("/api/orders").header("Origin", "https://otro.example")
                        .header("Access-Control-Request-Method", "POST"))
                .andExpect(status().isForbidden());
    }

    @Test
    void commitsTheNotificationResultBeforeTheInvocationReturns() {
        Order order = orders.save(Order.builder()
                .orderNumber("LAMBDA-WA").customerName("Prueba").customerPhone("000000000")
                .total(BigDecimal.TEN).status(Order.OrderStatus.PAYMENT_REVIEW).build());
        AtomicReference<Thread> notificationThread = new AtomicReference<>();
        when(whatsApp.notifyAdminPaymentUnderReview(any())).thenAnswer(invocation -> {
            notificationThread.set(Thread.currentThread());
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            return true;
        });

        transactions.executeWithoutResult(status -> {
            context.publishEvent(new PaymentProofUploadedEvent(order.getId()));
            verifyNoInteractions(whatsApp);
        });

        assertThat(notificationThread.get()).isSameAs(Thread.currentThread());
        assertThat(orders.findById(order.getId()).orElseThrow().getWhatsappSent()).isTrue();
    }

    @Test
    void rollbackDoesNotSendNotification() {
        transactions.executeWithoutResult(status -> {
            context.publishEvent(new PaymentProofUploadedEvent(1L));
            status.setRollbackOnly();
        });
        verifyNoInteractions(whatsApp);
    }
}
