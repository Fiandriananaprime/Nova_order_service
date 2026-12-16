package org.example.nova_order_service.controller;

import org.example.nova_order_service.service.OrderService;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class DeliveryCallbackControllerTest {
    @Test
    void requiresConfiguredTokenAndVerifiedTokenForDeliveryCallbacks() {
        OrderService service = mock(OrderService.class);
        InternalDeliveryController controller = new InternalDeliveryController(service, "expected-token");
        InternalDeliveryController.DeliveryStatusUpdate update =
                new InternalDeliveryController.DeliveryStatusUpdate("order-1", "out_of_delivery");

        assertEquals(HttpStatus.UNAUTHORIZED, assertThrows(ResponseStatusException.class,
                () -> controller.updateStatus(null, update)).getStatusCode());
        assertEquals(HttpStatus.UNAUTHORIZED, assertThrows(ResponseStatusException.class,
                () -> controller.updateStatus("wrong-token", update)).getStatusCode());

        controller.updateStatus("expected-token", update);
        verify(service).updateStatusFromDelivery("order-1", "out_of_delivery");

        InternalDeliveryController unconfigured = new InternalDeliveryController(service, "  ");
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, assertThrows(ResponseStatusException.class,
                () -> unconfigured.updateStatus("expected-token", update)).getStatusCode());
    }
}
