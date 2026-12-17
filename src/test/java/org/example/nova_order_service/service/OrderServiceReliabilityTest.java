package org.example.nova_order_service.service;

import org.example.nova_order_service.client.DeliveryServiceClient;
import org.example.nova_order_service.client.PaymentServiceClient;
import org.example.nova_order_service.client.ProductGrpcClient;
import org.example.nova_order_service.client.ProductInventoryClient;
import org.example.nova_order_service.client.StoreServiceClient;
import org.example.nova_order_service.dto.CancelOrderRequest;
import org.example.nova_order_service.dto.OrderStatus;
import org.example.nova_order_service.dto.SellerOrderUpdate;
import org.example.nova_order_service.repository.CartRepository;
import org.junit.jupiter.api.Test;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.PlatformTransactionManager;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OrderServiceReliabilityTest {
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final ProductInventoryClient inventoryClient = mock(ProductInventoryClient.class);
    private final StoreServiceClient storeClient = mock(StoreServiceClient.class);
    private final DeliveryServiceClient deliveryClient = mock(DeliveryServiceClient.class);
    private final OrderService service = new OrderService(
            jdbc,
            mock(CartRepository.class),
            mock(ProductGrpcClient.class),
            mock(PaymentServiceClient.class),
            deliveryClient,
            mock(PlatformTransactionManager.class),
            inventoryClient,
            storeClient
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

    @Test
    void sellerQueriesResolveTheStoreIdAndScopeOnStoreId() {
        UUID sellerUserId = UUID.randomUUID();
        UUID storeId = UUID.randomUUID();
        when(storeClient.resolveStoreId(sellerUserId)).thenReturn(storeId);
        when(jdbc.queryForObject(anyString(), eq(Long.class), any(Object[].class))).thenReturn(0L);
        when(jdbc.query(anyString(), any(RowMapper.class), any(Object[].class))).thenReturn(List.of());

        service.sellerOrders(sellerUserId, "seller", null, null, null, null, 1, 20);

        verify(storeClient).resolveStoreId(sellerUserId);
        verify(jdbc).queryForObject(
                argThat((String sql) -> sql != null
                        && sql.contains("si.store_id = ?")
                        && !sql.contains("si.seller_id = ?")),
                eq(Long.class),
                any(Object[].class)
        );
    }

    @Test
    void cancellingACodOrderReleasesTheReservedStock() throws Exception {
        UUID buyerId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        ResultSet pending = orderRow(orderId, buyerId, "pending", "pickup", "cod", "pending");
        ResultSet cancelled = orderRow(orderId, buyerId, "cancelled", "pickup", "cod", "pending");
        when(jdbc.queryForObject(contains("FOR UPDATE"), any(RowMapper.class), eq(orderId), eq(buyerId)))
                .thenAnswer(invocation -> ((RowMapper<?>) invocation.getArgument(1)).mapRow(pending, 0));
        when(jdbc.queryForObject(
                argThat((String sql) -> sql != null && sql.startsWith("SELECT o.* FROM orders o WHERE o.id = ?")),
                any(RowMapper.class), eq(orderId)))
                .thenAnswer(invocation -> ((RowMapper<?>) invocation.getArgument(1)).mapRow(cancelled, 0));
        when(jdbc.update(anyString(), any(Object[].class))).thenReturn(1);
        when(jdbc.query(argThat((String sql) -> sql != null && sql.startsWith("SELECT id, product_id")),
                any(RowMapper.class), eq(orderId))).thenReturn(List.of());
        when(jdbc.queryForObject(contains("FROM order_addresses"), any(RowMapper.class), eq(orderId)))
                .thenThrow(new EmptyResultDataAccessException(1));

        service.cancelBuyerOrder(buyerId, "buyer", orderId, new CancelOrderRequest("Changed mind"));

        verify(inventoryClient).release(orderId);
    }

    @Test
    void confirmingAnOrderConfirmsStockAndDefersDeliveryRegistrationFailure() throws Exception {
        UUID sellerUserId = UUID.randomUUID();
        UUID storeId = UUID.randomUUID();
        UUID buyerId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        when(storeClient.resolveStoreId(sellerUserId)).thenReturn(storeId);
        ResultSet pending = orderRow(orderId, buyerId, "pending", "standard", "cod", "pending");
        ResultSet confirmed = orderRow(orderId, buyerId, "confirmed", "standard", "cod", "pending");
        when(jdbc.queryForObject(contains("FOR UPDATE"), any(RowMapper.class), eq(orderId), eq(storeId)))
                .thenAnswer(invocation -> ((RowMapper<?>) invocation.getArgument(1)).mapRow(pending, 0));
        when(jdbc.queryForObject(
                argThat((String sql) -> sql != null && sql.startsWith("SELECT o.* FROM orders o WHERE o.id = ?")),
                any(RowMapper.class), eq(orderId)))
                .thenAnswer(invocation -> ((RowMapper<?>) invocation.getArgument(1)).mapRow(confirmed, 0));
        when(jdbc.update(anyString(), any(Object[].class))).thenReturn(1);
        when(jdbc.query(argThat((String sql) -> sql != null && sql.contains("SELECT DISTINCT seller_id")),
                any(RowMapper.class), eq(orderId))).thenReturn(List.of(storeId));
        when(jdbc.query(argThat((String sql) -> sql != null && sql.startsWith("SELECT id, product_id")),
                any(RowMapper.class), eq(orderId))).thenReturn(List.of());
        when(jdbc.queryForObject(contains("FROM order_addresses"), any(RowMapper.class), eq(orderId)))
                .thenThrow(new EmptyResultDataAccessException(1));
        doThrow(new IllegalStateException("delivery down"))
                .when(deliveryClient).register(orderId, buyerId, storeId);

        service.updateSellerOrder(
                sellerUserId,
                "seller",
                orderId,
                new SellerOrderUpdate(OrderStatus.confirmed, "TRACK-1")
        );

        verify(inventoryClient).confirm(orderId);
        verify(deliveryClient).register(orderId, buyerId, storeId);
        verify(jdbc, atLeastOnce()).update(contains("INSERT INTO delivery_registration_outbox"), any(Object[].class));
        verify(jdbc).update(contains("last_error = ?"), any(Object[].class));
    }

    @Test
    void pendingDeliveryRegistrationsAreRetriedAfterOutage() throws Exception {
        UUID orderId = UUID.randomUUID();
        UUID buyerId = UUID.randomUUID();
        UUID storeId = UUID.randomUUID();
        when(deliveryClient.isConfigured()).thenReturn(true);
        ResultSet pendingRow = mock(ResultSet.class);
        when(pendingRow.getObject("order_id", UUID.class)).thenReturn(orderId);
        when(pendingRow.getObject("buyer_id", UUID.class)).thenReturn(buyerId);
        when(pendingRow.getObject("store_id", UUID.class)).thenReturn(storeId);
        when(jdbc.query(contains("FROM delivery_registration_outbox"), any(RowMapper.class)))
                .thenAnswer(invocation -> List.of(((RowMapper<?>) invocation.getArgument(1)).mapRow(pendingRow, 0)));
        when(jdbc.update(contains("SET delivered_at = NOW()"), any(Object[].class))).thenReturn(1);

        service.retryPendingDeliveryRegistrations();

        verify(deliveryClient).register(orderId, buyerId, storeId);
        verify(jdbc).update(contains("SET delivered_at = NOW()"), any(Object[].class));
        assertTrue(true);
    }
}
