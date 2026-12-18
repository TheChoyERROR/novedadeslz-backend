package com.novedadeslz.backend;

import com.novedadeslz.backend.listener.PaymentReviewNotificationListener;
import com.novedadeslz.backend.model.Order;
import com.novedadeslz.backend.model.OrderItem;
import com.novedadeslz.backend.model.Product;
import com.novedadeslz.backend.repository.OrderRepository;
import com.novedadeslz.backend.repository.ProductRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ActiveProfiles("lambda")
@AutoConfigureMockMvc
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:lambdacleanup;MODE=Oracle;DB_CLOSE_ON_EXIT=FALSE",
        "APP_LAMBDA_TASK=cleanup"
})
class LambdaCleanupTest {

    @Autowired private ApplicationContext context;
    @Autowired private MockMvc mvc;
    @Autowired private OrderRepository orders;
    @Autowired private ProductRepository products;
    @Autowired private JdbcTemplate jdbc;

    @Test
    void privateFunctionOnlyAcceptsHealthCheckAndPostEvents() throws Exception {
        assertThat(context.getBeansOfType(ScheduledAnnotationBeanPostProcessor.class)).isEmpty();
        assertThat(context.getBeansOfType(PaymentReviewNotificationListener.class)).isEmpty();
        mvc.perform(get("/actuator/health")).andExpect(status().isOk());
        mvc.perform(get("/actuator/health/liveness")).andExpect(status().isOk());
        mvc.perform(get("/events")).andExpect(status().isForbidden());
        mvc.perform(get("/api/products")).andExpect(status().isForbidden());
        mvc.perform(post("/api/orders")).andExpect(status().isForbidden());
    }

    @Test
    void retryReleasesReservedStockOnlyOnce() throws Exception {
        Product product = products.save(Product.builder()
                .name("Prueba").price(BigDecimal.TEN).stock(2).build());
        Order order = Order.builder().orderNumber("LAMBDA-OLD")
                .customerName("Prueba").customerPhone("000000000")
                .total(BigDecimal.TEN).stockReserved(true).build();
        order.addItem(OrderItem.builder().product(product).productName(product.getName())
                .unitPrice(product.getPrice()).quantity(1).build());
        Long id = orders.save(order).getId();
        jdbc.update("UPDATE orders SET created_at = ? WHERE id = ?", LocalDateTime.now().minusHours(49), id);

        for (int i = 0; i < 2; i++) {
            mvc.perform(post("/events").contentType("application/json").content("{\"task\":\"cleanup\"}"))
                    .andExpect(status().isOk());
        }

        Order cancelled = orders.findById(id).orElseThrow();
        assertThat(cancelled.getStatus()).isEqualTo(Order.OrderStatus.CANCELLED);
        assertThat(cancelled.getStockReserved()).isFalse();
        assertThat(products.findById(product.getId()).orElseThrow().getStock()).isEqualTo(3);
    }
}
