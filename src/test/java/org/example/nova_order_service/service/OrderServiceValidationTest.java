package org.example.nova_order_service.service;

import org.example.nova_order_service.client.DeliveryServiceClient;
import org.example.nova_order_service.client.PaymentServiceClient;
import org.example.nova_order_service.client.ProductGrpcClient;
import org.example.nova_order_service.dto.CheckoutAddress;
import org.example.nova_order_service.dto.CheckoutRequest;
import org.example.nova_order_service.dto.DeliveryMethod;
import org.example.nova_order_service.dto.OrderPaymentMethod;
import org.example.nova_order_service.dto.OrderStatus;
import org.example.nova_order_service.dto.OrderStatusUpdate;
import org.example.nova_order_service.repository.CartRepository;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.web.server.ResponseStatusException;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;

class OrderServiceValidationTest {
    private final OrderService service = new OrderService(
            mock(JdbcTemplate.class),
            mock(CartRepository.class),
            mock(ProductGrpcClient.class),
            mock(PaymentServiceClient.class),
            mock(DeliveryServiceClient.class),
            mock(PlatformTransactionManager.class)
    );
    private final UUID buyerId = UUID.randomUUID();

    private CheckoutAddress validAddress() {
        return new CheckoutAddress("Home", "Buyer", "+261340000000", "1 Main", "District",
                "Antananarivo", "Analamanga", "101", -18.8792, 47.5079, "Ring bell");
    }

    @Test
    void checkoutRequiresBuyerRole() {
        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> service.checkout(buyerId, "seller", null,
                        new CheckoutRequest(null, null, DeliveryMethod.pickup, OrderPaymentMethod.cod, null, null, null)));
        assertEquals(HttpStatus.FORBIDDEN, error.getStatusCode());
    }

    @Test
    void checkoutValidatesRequestShapeBeforeDatabaseAccess() {
        CheckoutRequest[] invalid = new CheckoutRequest[]{
                null,
                new CheckoutRequest(null, null, null, OrderPaymentMethod.cod, null, null, null),
                new CheckoutRequest(UUID.randomUUID(), null, DeliveryMethod.pickup, OrderPaymentMethod.cod, null, null, null),
                new CheckoutRequest(null, null, DeliveryMethod.standard, OrderPaymentMethod.cod, null, null, null),
                new CheckoutRequest(null, validAddress(), DeliveryMethod.pickup, OrderPaymentMethod.cod, null, null, "x".repeat(1001)),
                new CheckoutRequest(null, new CheckoutAddress("", "", "", "", "", "", "", "", null, null, null),
                        DeliveryMethod.pickup, OrderPaymentMethod.cod, null, null, null),
                new CheckoutRequest(null, new CheckoutAddress("Home", "Buyer", "+261", "1 Main", "District",
                                "City", "Region", null, 90.1, null, null),
                        DeliveryMethod.pickup, OrderPaymentMethod.cod, null, null, null),
                new CheckoutRequest(null, validAddress(), DeliveryMethod.pickup, OrderPaymentMethod.cod,
                        UUID.randomUUID(), null, null),
                new CheckoutRequest(null, null, DeliveryMethod.pickup, OrderPaymentMethod.mvola, null, null, null),
        };
        for (CheckoutRequest request : invalid) {
            assertEquals(HttpStatus.BAD_REQUEST, assertThrows(ResponseStatusException.class,
                    () -> service.checkout(buyerId, "BUYER", null, request)).getStatusCode());
        }
    }

    @Test
    void reverseValidatesPaginationAndRolesForScopedQueries() {
        assertEquals(HttpStatus.FORBIDDEN, assertThrows(ResponseStatusException.class,
                () -> service.buyerOrders(buyerId, "seller", null, 1, 20)).getStatusCode());
        assertEquals(HttpStatus.BAD_REQUEST, assertThrows(ResponseStatusException.class,
                () -> service.buyerOrders(buyerId, "buyer", null, 0, 20)).getStatusCode());
        assertEquals(HttpStatus.BAD_REQUEST, assertThrows(ResponseStatusException.class,
                () -> service.buyerOrders(buyerId, "buyer", null, 1, 101)).getStatusCode());

        assertEquals(HttpStatus.FORBIDDEN, assertThrows(ResponseStatusException.class,
                () -> service.buyerOrder(buyerId, "admin", UUID.randomUUID())).getStatusCode());
        assertEquals(HttpStatus.FORBIDDEN, assertThrows(ResponseStatusException.class,
                () -> service.sellerOrders(buyerId, "buyer", null, null, null, null, 1, 20)).getStatusCode());
        assertEquals(HttpStatus.FORBIDDEN, assertThrows(ResponseStatusException.class,
                () -> service.adminOrders("moderator", null, null, null, null, null, null, null, null, 1, 20)).getStatusCode());
        assertEquals(HttpStatus.BAD_REQUEST, assertThrows(ResponseStatusException.class,
                () -> service.adminOrders("admin", null, null, null, null, null, null, "sideways", null, 1, 20)).getStatusCode());
        assertEquals(HttpStatus.BAD_REQUEST, assertThrows(ResponseStatusException.class,
                () -> service.adminOrders("admin", null, null, null, null, null, null, null, "up", 1, 20)).getStatusCode());
        assertEquals(HttpStatus.FORBIDDEN, assertThrows(ResponseStatusException.class,
                () -> service.adminOrder("buyer", UUID.randomUUID())).getStatusCode());
        assertEquals(HttpStatus.FORBIDDEN, assertThrows(ResponseStatusException.class,
                () -> service.updateAdminOrder("buyer", buyerId, UUID.randomUUID(),
                        new OrderStatusUpdate(OrderStatus.confirmed, null))).getStatusCode());
    }

    @Test
    void validatesAdminUpdatePayloadAndDeliveryCallbackInputBeforeLockingOrders() {
        assertEquals(HttpStatus.BAD_REQUEST, assertThrows(ResponseStatusException.class,
                () -> service.updateAdminOrder("admin", buyerId, UUID.randomUUID(), null)).getStatusCode());
        assertEquals(HttpStatus.BAD_REQUEST, assertThrows(ResponseStatusException.class,
                () -> service.updateAdminOrder("admin", buyerId, UUID.randomUUID(),
                        new OrderStatusUpdate(null, null))).getStatusCode());

        assertEquals(HttpStatus.BAD_REQUEST, assertThrows(ResponseStatusException.class,
                () -> service.updateStatusFromDelivery(" ", "delivered")).getStatusCode());
        assertEquals(HttpStatus.BAD_REQUEST, assertThrows(ResponseStatusException.class,
                () -> service.updateStatusFromDelivery("not-a-uuid", "delivered")).getStatusCode());
        assertEquals(HttpStatus.BAD_REQUEST, assertThrows(ResponseStatusException.class,
                () -> service.updateStatusFromDelivery(UUID.randomUUID().toString(), "unknown")).getStatusCode());
    }
}
