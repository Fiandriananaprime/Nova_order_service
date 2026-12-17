package org.example.nova_order_service.service;

import org.example.nova_order_service.dto.OrderStatus;
import org.example.nova_order_service.dto.CheckoutRequest;
import org.example.nova_order_service.dto.DeliveryMethod;
import org.example.nova_order_service.dto.OrderPaymentMethod;
import org.springframework.transaction.PlatformTransactionManager;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

class OrderStatusTransitionPolicyTest {
    @Test
    void allowsOnlyForwardTransitionsFromOpenOrders() {
        assertTrue(OrderStatusTransitionPolicy.canTransition(OrderStatus.pending, OrderStatus.confirmed));
        assertTrue(OrderStatusTransitionPolicy.canTransition(OrderStatus.confirmed, OrderStatus.out_of_delivery));
        assertTrue(OrderStatusTransitionPolicy.canTransition(OrderStatus.out_of_delivery, OrderStatus.delivered));
        assertTrue(OrderStatusTransitionPolicy.canTransition(OrderStatus.pending, OrderStatus.cancelled));
        assertTrue(OrderStatusTransitionPolicy.canTransition(OrderStatus.confirmed, OrderStatus.cancelled));
    }

    @Test
    void preventsResurrectionAndSkippingDeliveryStages() {
        assertFalse(OrderStatusTransitionPolicy.canTransition(OrderStatus.delivered, OrderStatus.cancelled));
        assertFalse(OrderStatusTransitionPolicy.canTransition(OrderStatus.cancelled, OrderStatus.confirmed));
        assertFalse(OrderStatusTransitionPolicy.canTransition(OrderStatus.pending, OrderStatus.delivered));
        assertFalse(OrderStatusTransitionPolicy.canTransition(OrderStatus.confirmed, OrderStatus.delivered));
    }

    @Test
    void allowsIdempotentStatusUpdates() {
        assertTrue(OrderStatusTransitionPolicy.canTransition(OrderStatus.confirmed, OrderStatus.confirmed));
    }

    @Test
    void electronicCheckoutRequiresASavedPaymentMethod() {
        OrderService service = new OrderService(
                null,
                null,
                null,
                null,
                null,
                mock(PlatformTransactionManager.class)
        );
        CheckoutRequest request = new CheckoutRequest(
                null, null, DeliveryMethod.pickup, OrderPaymentMethod.card, null, null, null
        );

        ResponseStatusException error = assertThrows(
                ResponseStatusException.class,
                () -> service.checkout(UUID.randomUUID(), "buyer", null, request)
        );

        assertEquals(HttpStatus.BAD_REQUEST, error.getStatusCode());
    }
}
