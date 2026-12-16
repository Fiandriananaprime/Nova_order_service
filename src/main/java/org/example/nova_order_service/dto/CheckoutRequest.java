package org.example.nova_order_service.dto;

import java.util.UUID;

public record CheckoutRequest(
        UUID addressId,
        CheckoutAddress newAddress,
        DeliveryMethod deliveryMethod,
        OrderPaymentMethod paymentMethod,
        UUID paymentMethodId,
        String paymentPhoneNumber,
        String note
) {
}
