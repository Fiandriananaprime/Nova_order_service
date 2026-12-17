package org.example.nova_order_service.service;

import org.example.nova_order_service.client.DeliveryServiceClient;
import org.example.nova_order_service.client.PaymentServiceClient;
import org.example.nova_order_service.client.ProductGrpcClient;
import org.example.nova_order_service.dto.CancelOrderRequest;
import org.example.nova_order_service.dto.PaymentStatusUpdate;
import org.example.nova_order_service.repository.CartRepository;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OrderServiceRiskTest {
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final OrderService service = new OrderService(
            jdbc,
            mock(CartRepository.class),
            mock(ProductGrpcClient.class),
            mock(PaymentServiceClient.class),
            mock(DeliveryServiceClient.class),
            mock(PlatformTransactionManager.class)
    );

    private ResultSet orderRow(UUID orderId, UUID buyerId, String status, String paymentMethod, String paymentStatus)
            throws Exception {
        ResultSet rs = mock(ResultSet.class);
        when(rs.getObject("id", UUID.class)).thenReturn(orderId);
        when(rs.getObject("buyer_id", UUID.class)).thenReturn(buyerId);
        when(rs.getObject("delivery_id", UUID.class)).thenReturn(null);
        when(rs.getBigDecimal("subtotal")).thenReturn(new BigDecimal("10"));
        when(rs.getBigDecimal("delivery_fee")).thenReturn(BigDecimal.ZERO);
        when(rs.getBigDecimal("total")).thenReturn(new BigDecimal("10"));
        when(rs.getString("status")).thenReturn(status);
        when(rs.getString("delivery_method")).thenReturn("pickup");
        when(rs.getString("payment_method")).thenReturn(paymentMethod);
        when(rs.getString("payment_status")).thenReturn(paymentStatus);
        when(rs.getString("note")).thenReturn(null);
        when(rs.getString("cancel_reason")).thenReturn(null);
        when(rs.getTimestamp("estimated_delivery")).thenReturn(null);
        when(rs.getTimestamp("created_at")).thenReturn(Timestamp.from(Instant.now()));
        when(rs.getTimestamp("updated_at")).thenReturn(Timestamp.from(Instant.now()));
        return rs;
    }

    @Test
    void buyerCannotCancelOrderWhileElectronicPaymentIsStillPending() throws Exception {
        UUID buyerId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        ResultSet rs = orderRow(orderId, buyerId, "pending", "mvola", "pending");
        when(jdbc.queryForObject(contains("FOR UPDATE"), any(RowMapper.class), eq(orderId), eq(buyerId)))
                .thenAnswer(invocation -> ((RowMapper<?>) invocation.getArgument(1)).mapRow(rs, 0));

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> service.cancelBuyerOrder(buyerId, "buyer", orderId, new CancelOrderRequest("Changed mind")));

        assertEquals(HttpStatus.CONFLICT, error.getStatusCode());
        verify(jdbc, never()).update(contains("UPDATE orders"), any(Object[].class));
    }

    @Test
    void cancelledOrderCannotTransitionToPaidFromLatePaymentCallback() {
        UUID orderId = UUID.randomUUID();
        UUID buyerId = UUID.randomUUID();
        when(jdbc.update(contains("UPDATE orders"), any(Object[].class))).thenReturn(0);
        when(jdbc.queryForObject(contains("SELECT payment_status"), any(RowMapper.class), eq(orderId), eq(buyerId)))
                .thenAnswer(invocation -> ((RowMapper<?>) invocation.getArgument(1)).mapRow(
                        resultSetWithString("pending"), 0));
        when(jdbc.queryForObject(contains("SELECT status"), any(RowMapper.class), eq(orderId), eq(buyerId)))
                .thenAnswer(invocation -> ((RowMapper<?>) invocation.getArgument(1)).mapRow(
                        resultSetWithString("cancelled"), 0));

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> service.updatePaymentStatus(new PaymentStatusUpdate(
                        orderId, buyerId, "completed", UUID.randomUUID(), "ref")));

        assertEquals(HttpStatus.CONFLICT, error.getStatusCode());
    }

    private ResultSet resultSetWithString(String value) throws Exception {
        ResultSet rs = mock(ResultSet.class);
        when(rs.getString(1)).thenReturn(value);
        return rs;
    }
}
