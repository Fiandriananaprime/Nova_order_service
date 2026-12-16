package org.example.nova_order_service.dto;

public record OrderStatusUpdate(OrderStatus status, String tracking) {
}
