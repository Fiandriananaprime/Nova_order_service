package org.example.nova_order_service.controller;

import lombok.RequiredArgsConstructor;
import org.example.nova_order_service.dto.*;
import org.example.nova_order_service.service.OrderService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequiredArgsConstructor
public class CheckoutController {
    private final OrderService orderService;

    @PostMapping("/checkout")
    public ResponseEntity<List<OrderResponse>> checkout(
            @RequestHeader("x-user-id") UUID buyerId,
            @RequestHeader("x-user-role") String role,
            @RequestHeader(value = "Idempotency-Key", required = false) UUID idempotencyKey,
            @RequestBody CheckoutRequest request
    ) {
        List<OrderResponse> orders = orderService.checkout(buyerId, role, idempotencyKey, request);
        HttpStatus status = orders.stream().anyMatch(order -> order.paymentStatus() == PaymentStatus.failed)
                ? HttpStatus.PAYMENT_REQUIRED
                : HttpStatus.CREATED;
        return ResponseEntity.status(status).body(orders);
    }

    @GetMapping("/orders")
    public OrderPageResponse buyerOrders(
            @RequestHeader("x-user-id") UUID buyerId,
            @RequestHeader("x-user-role") String role,
            @RequestParam(required = false) OrderStatus status,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int limit
    ) {
        return orderService.buyerOrders(buyerId, role, status, page, limit);
    }

    @GetMapping("/orders/{id}")
    public OrderResponse buyerOrder(
            @RequestHeader("x-user-id") UUID buyerId,
            @RequestHeader("x-user-role") String role,
            @PathVariable("id") UUID orderId
    ) {
        return orderService.buyerOrder(buyerId, role, orderId);
    }

    @PatchMapping("/orders/{id}")
    public OrderResponse cancelOrder(
            @RequestHeader("x-user-id") UUID buyerId,
            @RequestHeader("x-user-role") String role,
            @PathVariable("id") UUID orderId,
            @RequestBody(required = false) CancelOrderRequest request
    ) {
        return orderService.cancelBuyerOrder(buyerId, role, orderId, request);
    }

    @GetMapping("/seller/orders")
    public OrderPageResponse sellerOrders(
            @RequestHeader("x-user-id") UUID sellerId,
            @RequestHeader("x-user-role") String role,
            @RequestParam(required = false) OrderStatus status,
            @RequestParam(required = false) UUID storeId,
            @RequestParam(required = false) UUID customerId,
            @RequestParam(required = false) String search,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int limit
    ) {
        return orderService.sellerOrders(sellerId, role, status, storeId, customerId, search, page, limit);
    }

    @GetMapping("/seller/orders/{id}")
    public OrderResponse sellerOrder(
            @RequestHeader("x-user-id") UUID sellerId,
            @RequestHeader("x-user-role") String role,
            @PathVariable("id") UUID orderId
    ) {
        return orderService.sellerOrder(sellerId, role, orderId);
    }

    @PatchMapping("/seller/orders/{id}")
    public OrderResponse updateSellerOrder(
            @RequestHeader("x-user-id") UUID sellerId,
            @RequestHeader("x-user-role") String role,
            @PathVariable("id") UUID orderId,
            @RequestBody SellerOrderUpdate request
    ) {
        return orderService.updateSellerOrder(sellerId, role, orderId, request);
    }

    @GetMapping("/admin/orders")
    public OrderPageResponse adminOrders(
            @RequestHeader("x-user-role") String role,
            @RequestParam(required = false) OrderStatus status,
            @RequestParam(required = false) OrderPaymentMethod paymentMethod,
            @RequestParam(required = false) UUID buyerId,
            @RequestParam(required = false) UUID sellerId,
            @RequestParam(required = false) UUID deliveryId,
            @RequestParam(required = false) String search,
            @RequestParam(required = false) String sortAmount,
            @RequestParam(required = false) String sortDate,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int limit
    ) {
        return orderService.adminOrders(
                role, status, paymentMethod, buyerId, sellerId, deliveryId, search,
                sortAmount, sortDate, page, limit
        );
    }

    @GetMapping("/admin/stores/{storeId}/orders")
    public OrderPageResponse adminStoreOrders(
            @RequestHeader("x-user-role") String role,
            @PathVariable("storeId") UUID storeId,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int limit
    ) {
        return orderService.adminStoreOrders(role, storeId, page, limit);
    }

    @GetMapping("/admin/orders/{id}")
    public OrderResponse adminOrder(
            @RequestHeader("x-user-role") String role,
            @PathVariable("id") UUID orderId
    ) {
        return orderService.adminOrder(role, orderId);
    }

    @PatchMapping("/admin/orders/{id}")
    public OrderResponse updateAdminOrder(
            @RequestHeader("x-user-id") UUID adminId,
            @RequestHeader("x-user-role") String role,
            @PathVariable("id") UUID orderId,
            @RequestBody OrderStatusUpdate request
    ) {
        return orderService.updateAdminOrder(role, adminId, orderId, request);
    }
}
