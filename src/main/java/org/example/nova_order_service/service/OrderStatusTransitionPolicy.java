package org.example.nova_order_service.service;

import org.example.nova_order_service.dto.OrderStatus;

public final class OrderStatusTransitionPolicy {
    private OrderStatusTransitionPolicy() {
    }

    public static boolean canTransition(OrderStatus current, OrderStatus next) {
        if (current == next) {
            return true;
        }

        return switch (current) {
            case pending -> next == OrderStatus.confirmed || next == OrderStatus.cancelled;
            case confirmed -> next == OrderStatus.out_of_delivery || next == OrderStatus.cancelled;
            case out_of_delivery -> next == OrderStatus.delivered;
            case delivered, cancelled -> false;
        };
    }
}
