package org.example.nova_order_service.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record OrderResponse(
        UUID id,
        UUID buyerId,
        String buyerName,
        List<OrderItemResponse> items,
        List<SellerSummary> sellers,
        BigDecimal subtotal,
        BigDecimal deliveryFee,
        BigDecimal total,
        OrderStatus status,
        DeliveryMethod deliveryMethod,
        OrderPaymentMethod paymentMethod,
        PaymentStatus paymentStatus,
        OrderAddressResponse address,
        Instant estimatedDelivery,
        String note,
        Instant createdAt,
        Instant updatedAt,
        String cancelReason,
        UUID deliveryId,
        PaymentAction paymentAction
) {
    public record PaymentAction(String redirectUrl, String clientSecret) {
    }

    public record OrderItemResponse(
            UUID id,
            UUID productId,
            String productName,
            String image,
            BigDecimal price,
            Integer qty,
            UUID sellerId,
            String sellerName
    ) {
    }

    public record SellerSummary(UUID id, String name) {
    }

    public record OrderAddressResponse(
            UUID id,
            String label,
            String recipientName,
            String phone,
            String street,
            String district,
            String city,
            String region,
            String postalCode,
            Double latitude,
            Double longitude,
            String instructions
    ) {
    }
}
