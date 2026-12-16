package org.example.nova_order_service.dto;

import java.util.UUID;

public record PaymentStatusUpdate(
        UUID orderId,
        UUID buyerId,
        String status,
        UUID transactionId,
        String providerReference
) {
}
