package org.example.nova_order_service.dto;

public record CheckoutAddress(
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
