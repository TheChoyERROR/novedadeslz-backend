package com.novedadeslz.backend.controller;

import com.novedadeslz.backend.service.AbandonedOrderCleanupService;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * El adaptador de Lambda reenvia los eventos que no son HTTP como POST /events.
 * Esta funcion solo admite invocaciones IAM, sin URL publica ni API Gateway.
 */
@RestController
@Profile("lambda")
@ConditionalOnProperty(name = "app.lambda.task", havingValue = "cleanup")
@RequiredArgsConstructor
public class LambdaCleanupController {

    private final AbandonedOrderCleanupService cleanup;

    @PostMapping("/events")
    public Map<String, String> handleEvent() {
        cleanup.cancelAbandonedOrders();
        return Map.of("status", "ok");
    }
}
