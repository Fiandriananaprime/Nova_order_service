package org.example.nova_order_service.dto;

import java.util.List;

public record OrderPageResponse(List<OrderResponse> data, PaginationMeta meta) {
    public record PaginationMeta(int page, int limit, long total, int totalPages) {
    }
}
