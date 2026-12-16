package org.example.nova_order_service.controller;

import org.example.nova_order_service.dto.OrderStatus;
import org.example.nova_order_service.service.OrderService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

@RestController
public class InternalDeliveryController {
    private final OrderService orderService;
    private final String internalToken;

    public InternalDeliveryController(
            OrderService orderService,
            @Value("${internal.service.token:}") String internalToken
    ) {
        this.orderService = orderService;
        this.internalToken = internalToken == null ? "" : internalToken;
    }

    @PostMapping("/internal/delivery/status")
    public void updateStatus(
            @RequestHeader(value = "X-Internal-Service-Token", required = false) String suppliedToken,
            @RequestBody DeliveryStatusUpdate update
    ) {
        requireToken(suppliedToken);
        orderService.updateStatusFromDelivery(update.orderId(), update.status());
    }

    private void requireToken(String suppliedToken) {
        if (internalToken.isBlank()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Internal service authentication is not configured.");
        }
        if (suppliedToken == null || !MessageDigest.isEqual(
                internalToken.getBytes(StandardCharsets.UTF_8),
                suppliedToken.getBytes(StandardCharsets.UTF_8)
        )) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Unauthorized delivery callback.");
        }
    }

    public record DeliveryStatusUpdate(String orderId, String status) {
    }
}
