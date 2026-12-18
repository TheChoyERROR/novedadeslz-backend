package com.novedadeslz.backend.listener;

import com.novedadeslz.backend.config.AsyncConfig;
import com.novedadeslz.backend.event.PaymentProofUploadedEvent;
import com.novedadeslz.backend.service.OrderNotificationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Envia la notificacion de WhatsApp solo si el pedido ya se guardo.
 *
 * <p>En Lambda no se activa @EnableAsync. Al ejecutar el listener en el mismo hilo,
 * NOT_SUPPORTED separa los recursos del commit anterior para que el repositorio pueda
 * confirmar el resultado del envio en su propia transaccion.
 */
@Component
@ConditionalOnProperty(name = "app.lambda.task", havingValue = "api", matchIfMissing = true)
@RequiredArgsConstructor
@Slf4j
public class PaymentReviewNotificationListener {

    private final OrderNotificationService orderNotificationService;

    @Async(AsyncConfig.NOTIFICATIONS_EXECUTOR)
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void onPaymentProofUploaded(PaymentProofUploadedEvent event) {
        try {
            orderNotificationService.notifyAdminAboutPaymentReview(event.orderId());
        } catch (Exception ex) {
            // El pedido ya esta guardado; una notificacion fallida no debe escalar mas alla del log.
            log.error("No se pudo notificar al admin sobre el pedido {}", event.orderId(), ex);
        }
    }
}
