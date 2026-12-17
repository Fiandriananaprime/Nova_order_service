package org.example.nova_order_service.service;

import org.example.nova_order_service.client.DeliveryServiceClient;
import org.example.nova_order_service.client.PaymentServiceClient;
import org.example.nova_order_service.client.ProductGrpcClient;
import org.example.nova_order_service.dto.OrderStatus;
import org.example.nova_order_service.dto.PaymentStatusUpdate;
import org.example.nova_order_service.dto.SellerOrderUpdate;
import org.example.nova_order_service.repository.CartRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OrderServiceStateRiskTest {
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final DeliveryServiceClient deliveryClient = mock(DeliveryServiceClient.class);
    private final OrderService service = new OrderService(
            jdbc,
            mock(CartRepository.class),
            mock(ProductGrpcClient.class),
            mock(PaymentServiceClient.class),
            deliveryClient,
            mock(PlatformTransactionManager.class)
    );

    private ResultSet orderRow(UUID orderId, UUID buyerId, String status, String deliveryMethod,
                               String paymentMethod, String paymentStatus) throws Exception {
        ResultSet rs = mock(ResultSet.class);
        when(rs.getObject("id", UUID.class)).thenReturn(orderId);
        when(rs.getObject("buyer_id", UUID.class)).thenReturn(buyerId);
        when(rs.getObject("delivery_id", UUID.class)).thenReturn(null);
        when(rs.getBigDecimal("subtotal")).thenReturn(new BigDecimal("10"));
        when(rs.getBigDecimal("delivery_fee")).thenReturn(BigDecimal.ZERO);
        when(rs.getBigDecimal("total")).thenReturn(new BigDecimal("10"));
        when(rs.getString("status")).thenReturn(status);
        when(rs.getString("delivery_method")).thenReturn(deliveryMethod);
        when(rs.getString("payment_method")).thenReturn(paymentMethod);
        when(rs.getString("payment_status")).thenReturn(paymentStatus);
        when(rs.getString("note")).thenReturn(null);
        when(rs.getString("cancel_reason")).thenReturn(null);
        when(rs.getTimestamp("estimated_delivery")).thenReturn(null);
        when(rs.getTimestamp("created_at")).thenReturn(Timestamp.from(Instant.now()));
        when(rs.getTimestamp("updated_at")).thenReturn(Timestamp.from(Instant.now()));
        return rs;
    }

    private ResultSet stringRow(String value) throws Exception {
        ResultSet rs = mock(ResultSet.class);
        when(rs.getString(1)).thenReturn(value);
        return rs;
    }

    @Test
    void pendingOrderCannotJumpToRefundedAndTheAtomicSqlAllowsOnlyPaidOrFailed() throws Exception {
        UUID orderId = UUID.randomUUID();
        UUID buyerId = UUID.randomUUID();
        when(jdbc.update(anyString(), any(Object[].class))).thenReturn(0);
        when(jdbc.queryForObject(contains("SELECT payment_status"), any(RowMapper.class), eq(orderId), eq(buyerId)))
                .thenAnswer(invocation -> ((RowMapper<?>) invocation.getArgument(1)).mapRow(stringRow("pending"), 0));

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> service.updatePaymentStatus(new PaymentStatusUpdate(
                        orderId, buyerId, "refunded", UUID.randomUUID(), "refund-ref")));

        assertEquals(HttpStatus.CONFLICT, error.getStatusCode());
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).update(sql.capture(), any(Object[].class));
        assertTrue(sql.getValue().contains("CAST(? AS payment_status) IN ('paid', 'failed')"));
    }

    @Test
    void pendingOrderAcceptsPaidAndFailedCallbacks() {
        UUID orderId = UUID.randomUUID();
        UUID buyerId = UUID.randomUUID();
        when(jdbc.update(anyString(), any(Object[].class))).thenReturn(1);

        assertDoesNotThrow(() -> service.updatePaymentStatus(new PaymentStatusUpdate(
                orderId, buyerId, "completed", UUID.randomUUID(), "provider-ref")));
        assertDoesNotThrow(() -> service.updatePaymentStatus(new PaymentStatusUpdate(
                orderId, buyerId, "failed", UUID.randomUUID(), null)));
    }

    @Test
    void trackingOnlySellerUpdateDoesNotReRegisterAnAlreadyConfirmedDelivery() throws Exception {
        UUID sellerId = UUID.randomUUID();
        UUID buyerId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        ResultSet order = orderRow(orderId, buyerId, "confirmed", "standard", "cod", "pending");
        when(jdbc.queryForObject(contains("FOR UPDATE"), any(RowMapper.class), eq(orderId), eq(sellerId)))
                .thenAnswer(invocation -> ((RowMapper<?>) invocation.getArgument(1)).mapRow(order, 0));
        when(jdbc.queryForObject(
                argThat((String sql) -> sql != null && sql.startsWith("SELECT o.* FROM orders o WHERE o.id = ?")),
                any(RowMapper.class),
                eq(orderId)))
                .thenAnswer(invocation -> ((RowMapper<?>) invocation.getArgument(1)).mapRow(order, 0));
        when(jdbc.query(contains("FROM order_items WHERE order_id"), any(RowMapper.class), eq(orderId)))
                .thenReturn(List.of());

        service.updateSellerOrder(sellerId, "seller", orderId, new SellerOrderUpdate(null, "TRACK-1"));

        verify(deliveryClient, never()).register(any(), any(), any());
    }

    @Test
    void confirmingAShippableOrderRegistersDeliveryWithTheOrderStore() throws Exception {
        UUID sellerId = UUID.randomUUID();
        UUID buyerId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        UUID storeId = UUID.randomUUID();
        ResultSet lockRow = orderRow(orderId, buyerId, "pending", "standard", "cod", "pending");
        ResultSet readRow = orderRow(orderId, buyerId, "confirmed", "standard", "cod", "pending");
        when(jdbc.queryForObject(contains("FOR UPDATE"), any(RowMapper.class), eq(orderId), eq(sellerId)))
                .thenAnswer(invocation -> ((RowMapper<?>) invocation.getArgument(1)).mapRow(lockRow, 0));
        when(jdbc.queryForObject(
                argThat((String sql) -> sql != null && sql.startsWith("SELECT o.* FROM orders o WHERE o.id = ?")),
                any(RowMapper.class),
                eq(orderId)))
                .thenAnswer(invocation -> ((RowMapper<?>) invocation.getArgument(1)).mapRow(readRow, 0));
        when(jdbc.query(argThat((String sql) -> sql != null && sql.contains("SELECT DISTINCT seller_id")),
                any(RowMapper.class), eq(orderId))).thenReturn(List.of(storeId));
        when(jdbc.query(argThat((String sql) -> sql != null && sql.startsWith("SELECT id, product_id")),
                any(RowMapper.class), eq(orderId))).thenReturn(List.of());

        service.updateSellerOrder(sellerId, "seller", orderId,
                new SellerOrderUpdate(OrderStatus.confirmed, "TRACK-1"));

        verify(deliveryClient).register(orderId, buyerId, storeId);
    }
}
