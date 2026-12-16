package org.example.nova_order_service.controller;

import org.example.nova_order_service.dto.PaymentStatusUpdate;
import org.example.nova_order_service.service.OrderService;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class InternalPaymentControllerTest {
    @Test
    void rejectsCallbacksWithoutTheInternalServiceToken() {
        InternalPaymentController controller = new InternalPaymentController(mock(OrderService.class), "expected");
        PaymentStatusUpdate update = new PaymentStatusUpdate(
                UUID.randomUUID(),
                UUID.randomUUID(),
                "completed",
                UUID.randomUUID(),
                null
        );

        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> controller.updatePaymentStatus("incorrect", update)
        );

        assertEquals(HttpStatus.UNAUTHORIZED, exception.getStatusCode());
    }

    @Test
    void forwardsAuthenticatedCallbacksToTheOrderService() {
        OrderService orderService = mock(OrderService.class);
        InternalPaymentController controller = new InternalPaymentController(orderService, "expected");
        PaymentStatusUpdate update = new PaymentStatusUpdate(
                UUID.randomUUID(),
                UUID.randomUUID(),
                "completed",
                UUID.randomUUID(),
                null
        );

        controller.updatePaymentStatus("expected", update);

        verify(orderService).updatePaymentStatus(update);
    }
}
