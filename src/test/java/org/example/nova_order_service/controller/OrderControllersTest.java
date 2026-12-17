package org.example.nova_order_service.controller;

import org.example.nova_order_service.dto.CancelOrderRequest;
import org.example.nova_order_service.dto.CheckoutRequest;
import org.example.nova_order_service.dto.DeliveryMethod;
import org.example.nova_order_service.dto.OrderPaymentMethod;
import org.example.nova_order_service.dto.OrderResponse;
import org.example.nova_order_service.dto.OrderStatus;
import org.example.nova_order_service.dto.OrderStatusUpdate;
import org.example.nova_order_service.dto.PaymentStatus;
import org.example.nova_order_service.dto.SellerOrderUpdate;
import org.example.nova_order_service.service.CartService;
import org.example.nova_order_service.service.OrderService;
import org.example.nova_order_service.validator.AddItemRequest;
import org.example.nova_order_service.validator.UpdateItemRequest;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.HttpStatusCode;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OrderControllersTest {
    private final UUID buyerId = UUID.randomUUID();
    private final UUID productId = UUID.randomUUID();
    private final UUID orderId = UUID.randomUUID();

    @Test
    void cartControllerDelegatesEveryCartOperation() {
        CartService service = mock(CartService.class);
        CartController controller = new CartController(service);

        controller.getCart(buyerId);
        verify(service).getCartByBuyerId(buyerId);

        controller.addItem(buyerId, new AddItemRequest(productId, 2));
        verify(service).addItem(buyerId, productId, 2);

        ResponseEntity<Void> deleted = controller.deleteCart(buyerId);
        assertEquals(HttpStatus.NO_CONTENT, deleted.getStatusCode());
        verify(service).deleteByUserId(buyerId);

        controller.updateItemQty(buyerId, productId, new UpdateItemRequest(3));
        verify(service).updateItemQty(buyerId, productId, 3);

        ResponseEntity<Void> removed = controller.removeItem(buyerId, productId);
        assertEquals(HttpStatus.NO_CONTENT, removed.getStatusCode());
        verify(service).deleteItemByUserId(buyerId, productId);
    }

    @Test
    void checkoutReturnsPaymentRequiredWhenAnyOrderPaymentFailedAndCreatedOtherwise() {
        OrderService service = mock(OrderService.class);
        CheckoutController controller = new CheckoutController(service);
        UUID key = UUID.randomUUID();
        CheckoutRequest request = new CheckoutRequest(
                null, null, DeliveryMethod.pickup, OrderPaymentMethod.cod, null, null, null);

        when(service.checkout(buyerId, "buyer", key, request)).thenReturn(List.of(order(PaymentStatus.failed)));
        ResponseEntity<List<OrderResponse>> failed = controller.checkout(buyerId, "buyer", key, request);
        assertEquals(HttpStatus.PAYMENT_REQUIRED, failed.getStatusCode());

        when(service.checkout(buyerId, "buyer", key, request)).thenReturn(List.of(order(PaymentStatus.pending)));
        ResponseEntity<List<OrderResponse>> created = controller.checkout(buyerId, "buyer", key, request);
        assertEquals(HttpStatus.CREATED, created.getStatusCode());
        assertEquals(PaymentStatus.pending, created.getBody().get(0).paymentStatus());
    }

    private OrderResponse order(PaymentStatus paymentStatus) {
        return new OrderResponse(
                orderId, buyerId, null, List.of(), List.of(), null, null, null,
                OrderStatus.pending, DeliveryMethod.pickup, OrderPaymentMethod.cod, paymentStatus,
                null, null, null, null, null, null, null, null
        );
    }

    @Test
    void checkoutControllerDelegatesBuyerSellerAndAdminQueries() {
        OrderService service = mock(OrderService.class);
        CheckoutController controller = new CheckoutController(service);
        UUID storeId = UUID.randomUUID();
        UUID customerId = UUID.randomUUID();
        UUID deliveryId = UUID.randomUUID();
        UUID adminId = UUID.randomUUID();

        controller.buyerOrders(buyerId, "buyer", OrderStatus.pending, 2, 10);
        verify(service).buyerOrders(buyerId, "buyer", OrderStatus.pending, 2, 10);

        controller.buyerOrder(buyerId, "buyer", orderId);
        verify(service).buyerOrder(buyerId, "buyer", orderId);

        controller.cancelOrder(buyerId, "buyer", orderId, new CancelOrderRequest("Changed mind"));
        verify(service).cancelBuyerOrder(buyerId, "buyer", orderId, new CancelOrderRequest("Changed mind"));

        controller.sellerOrders(buyerId, "seller", OrderStatus.confirmed, storeId, customerId, "phone", 1, 20);
        verify(service).sellerOrders(buyerId, "seller", OrderStatus.confirmed, storeId, customerId, "phone", 1, 20);

        controller.sellerOrder(buyerId, "seller", orderId);
        verify(service).sellerOrder(buyerId, "seller", orderId);

        SellerOrderUpdate sellerUpdate = new SellerOrderUpdate(OrderStatus.confirmed, "TRACK-1");
        controller.updateSellerOrder(buyerId, "seller", orderId, sellerUpdate);
        verify(service).updateSellerOrder(buyerId, "seller", orderId, sellerUpdate);

        controller.adminOrders("admin", OrderStatus.delivered, OrderPaymentMethod.card, buyerId, buyerId,
                deliveryId, "search", "asc", "desc", 2, 50);
        verify(service).adminOrders("admin", OrderStatus.delivered, OrderPaymentMethod.card, buyerId, buyerId,
                deliveryId, "search", "asc", "desc", 2, 50);

        controller.adminStoreOrders("admin", storeId, 1, 20);
        verify(service).adminStoreOrders("admin", storeId, 1, 20);

        controller.adminOrder("admin", orderId);
        verify(service).adminOrder("admin", orderId);

        OrderStatusUpdate update = new OrderStatusUpdate(OrderStatus.confirmed, "TRACK-2");
        controller.updateAdminOrder(adminId, "admin", orderId, update);
        verify(service).updateAdminOrder("admin", adminId, orderId, update);
    }

    @Test
    void internalOrderControllersRejectMissingOrWrongTokens() {
        OrderService orderService = mock(OrderService.class);
        String token = "order-internal-test-token-with-more-than-32-bytes";
        InternalDeliveryController deliveryController = new InternalDeliveryController(orderService, token);
        InternalPaymentController paymentController = new InternalPaymentController(orderService, token);
        InternalDeliveryController.DeliveryStatusUpdate deliveryUpdate =
                new InternalDeliveryController.DeliveryStatusUpdate(orderId.toString(), "delivered");
        org.example.nova_order_service.dto.PaymentStatusUpdate paymentUpdate =
                new org.example.nova_order_service.dto.PaymentStatusUpdate(
                        orderId, buyerId, "completed", UUID.randomUUID(), null);

        assertEquals(HttpStatus.UNAUTHORIZED, assertThrows(ResponseStatusException.class,
                () -> deliveryController.updateStatus(null, deliveryUpdate)).getStatusCode());
        assertEquals(HttpStatus.UNAUTHORIZED, assertThrows(ResponseStatusException.class,
                () -> deliveryController.updateStatus("wrong", deliveryUpdate)).getStatusCode());
        deliveryController.updateStatus(token, deliveryUpdate);
        verify(orderService).updateStatusFromDelivery(orderId.toString(), "delivered");

        assertEquals(HttpStatus.UNAUTHORIZED, assertThrows(ResponseStatusException.class,
                () -> paymentController.updatePaymentStatus("wrong", paymentUpdate)).getStatusCode());
        paymentController.updatePaymentStatus(token, paymentUpdate);
        verify(orderService).updatePaymentStatus(paymentUpdate);

        InternalDeliveryController unconfigured = new InternalDeliveryController(orderService, "");
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, assertThrows(ResponseStatusException.class,
                () -> unconfigured.updateStatus(token, deliveryUpdate)).getStatusCode());
        InternalPaymentController unconfiguredPayment = new InternalPaymentController(orderService, null);
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, assertThrows(ResponseStatusException.class,
                () -> unconfiguredPayment.updatePaymentStatus(token, paymentUpdate)).getStatusCode());
    }
}
