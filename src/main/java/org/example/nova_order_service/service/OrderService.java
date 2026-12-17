package org.example.nova_order_service.service;

import com.novamarket.grpc.product.Product;
import org.example.nova_order_service.Entities.Cart;
import org.example.nova_order_service.Entities.CartItem;
import org.example.nova_order_service.client.PaymentServiceClient;
import org.example.nova_order_service.client.PaymentServiceClient.PaymentInitiationRequest;
import org.example.nova_order_service.client.PaymentServiceClient.PaymentInitiationResponse;
import org.example.nova_order_service.client.ProductGrpcClient;
import org.example.nova_order_service.client.DeliveryServiceClient;
import org.example.nova_order_service.client.ProductInventoryClient;
import org.example.nova_order_service.client.StoreServiceClient;
import org.example.nova_order_service.dto.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.example.nova_order_service.repository.CartRepository;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class OrderService {
    private static final Logger log = LoggerFactory.getLogger(OrderService.class);

    private final JdbcTemplate jdbc;
    private final CartRepository cartRepository;
    private final ProductGrpcClient productClient;
    private final PaymentServiceClient paymentClient;
    private final DeliveryServiceClient deliveryClient;
    private final ProductInventoryClient inventoryClient;
    private final StoreServiceClient storeClient;
    private final TransactionTemplate transactionTemplate;

    public OrderService(
            JdbcTemplate jdbc,
            CartRepository cartRepository,
            ProductGrpcClient productClient,
            PaymentServiceClient paymentClient,
            DeliveryServiceClient deliveryClient,
            PlatformTransactionManager transactionManager
    ) {
        this(jdbc, cartRepository, productClient, paymentClient, deliveryClient, transactionManager, null, null);
    }

    @Autowired
    public OrderService(
            JdbcTemplate jdbc,
            CartRepository cartRepository,
            ProductGrpcClient productClient,
            PaymentServiceClient paymentClient,
            DeliveryServiceClient deliveryClient,
            PlatformTransactionManager transactionManager,
            ProductInventoryClient inventoryClient,
            StoreServiceClient storeClient
    ) {
        this.jdbc = jdbc;
        this.cartRepository = cartRepository;
        this.productClient = productClient;
        this.paymentClient = paymentClient;
        this.deliveryClient = deliveryClient;
        this.inventoryClient = inventoryClient;
        this.storeClient = storeClient;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    private static PaymentStatus mapPaymentStatus(String providerStatus) {
        return switch (providerStatus.toLowerCase(Locale.ROOT)) {
            case "completed", "succeeded", "paid" -> PaymentStatus.paid;
            case "pending", "processing", "requires_action" -> PaymentStatus.pending;
            case "failed", "canceled", "cancelled" -> PaymentStatus.failed;
            case "refunded" -> PaymentStatus.refunded;
            case "partially_refunded" -> PaymentStatus.partially_refunded;
            default -> throw new ResponseStatusException(
                    HttpStatus.BAD_GATEWAY,
                    "Payment service returned an unsupported payment status."
            );
        };
    }

    private static OrderResponse withPaymentAction(
            OrderResponse order,
            OrderResponse.PaymentAction paymentAction
    ) {
        return new OrderResponse(
                order.id(),
                order.buyerId(),
                order.buyerName(),
                order.items(),
                order.sellers(),
                order.subtotal(),
                order.deliveryFee(),
                order.total(),
                order.status(),
                order.deliveryMethod(),
                order.paymentMethod(),
                order.paymentStatus(),
                order.address(),
                order.estimatedDelivery(),
                order.note(),
                order.createdAt(),
                order.updatedAt(),
                order.cancelReason(),
                order.deliveryId(),
                paymentAction
        );
    }

    public List<OrderResponse> checkout(
            UUID buyerId,
            String role,
            UUID requestedIdempotencyKey,
            CheckoutRequest request
    ) {
        requireRole(role, "buyer");
        validateCheckout(request);

        if (request.paymentMethod() == OrderPaymentMethod.cod) {
            if (request.paymentMethodId() != null || !isBlank(request.paymentPhoneNumber())) {
                throw badRequest("Payment method details are only valid for electronic payment methods.");
            }
        } else if (request.paymentMethodId() == null) {
            throw badRequest("paymentMethodId is required for electronic payment methods.");
        } else {
            paymentClient.validateConfiguration();
        }

        ReservationTracker reservationTracker = new ReservationTracker();
        List<UUID> orderIds;
        try {
            orderIds = transactionTemplate.execute(status ->
                    createCheckoutOrders(buyerId, requestedIdempotencyKey, request, reservationTracker));
        } catch (RuntimeException exception) {
            for (UUID reservedOrderId : reservationTracker.reservedOrderIds()) {
                releaseReservationQuietly(reservedOrderId);
            }
            throw exception;
        }
        if (orderIds == null) {
            throw new IllegalStateException("Checkout transaction returned no order result.");
        }
        if (request.paymentMethod() == OrderPaymentMethod.cod) {
            return orderIds.stream().map(this::readOrder).toList();
        }

        return orderIds.stream()
                .map(orderId -> initiateOrderPayment(buyerId, orderId, request))
                .toList();
    }

    private List<UUID> createCheckoutOrders(
            UUID buyerId,
            UUID requestedIdempotencyKey,
            CheckoutRequest request,
            ReservationTracker reservationTracker
    ) {
        UUID cartId = lockCart(buyerId);
        Cart cart = cartRepository.findCartByBuyerId(buyerId)
                .orElseThrow(() -> badRequest("The cart is empty."));
        String requestHash = hash(request);
        UUID idempotencyKey = requestedIdempotencyKey != null
                ? requestedIdempotencyKey
                : UUID.nameUUIDFromBytes((buyerId + ":" + cartId + ":" + cart.getUpdatedAt() + ":" + requestHash)
                .getBytes(StandardCharsets.UTF_8));

        List<UUID> previousOrderIds = findIdempotentOrderIds(buyerId, idempotencyKey, requestHash);
        if (previousOrderIds != null) {
            return previousOrderIds;
        }
        if (cart.getItems().isEmpty()) {
            throw badRequest("The cart is empty.");
        }

        Map<UUID, Product> products = productClient.getProducts(
                        cart.getItems().stream().map(CartItem::getProductId).toList()
                ).stream()
                .collect(Collectors.toMap(product -> UUID.fromString(product.getProductId()), product -> product));

        Map<UUID, List<CheckoutLine>> sellerLines = new LinkedHashMap<>();
        for (CartItem cartItem : cart.getItems()) {
            Product product = products.get(cartItem.getProductId());
            if (product == null) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "A cart product is no longer available.");
            }
            if (cartItem.getQty() == null || cartItem.getQty() <= 0 || product.getStock() < cartItem.getQty()) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Insufficient stock for " + product.getName());
            }
            if (!Double.isFinite(product.getPrice()) || product.getPrice() < 0) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "A cart product has an invalid price.");
            }

            UUID sellerId = UUID.fromString(product.getSellerId());
            BigDecimal price = BigDecimal.valueOf(product.getPrice());
            CheckoutLine line = new CheckoutLine(
                    cartItem.getProductId(),
                    product.getName(),
                    product.getImage(),
                    price,
                    cartItem.getQty(),
                    sellerId,
                    product.getSellerName(),
                    parseUuid(product.getStoreId())
            );
            sellerLines.computeIfAbsent(sellerId, ignored -> new ArrayList<>()).add(line);
        }

        List<UUID> orderIds = new ArrayList<>();
        for (List<CheckoutLine> lines : sellerLines.values()) {
            UUID orderId = createOrder(buyerId, request, lines);
            orderIds.add(orderId);
            if (inventoryClient != null) {
                Map<UUID, Integer> requestedItems = new LinkedHashMap<>();
                for (CheckoutLine line : lines) {
                    requestedItems.merge(line.productId(), line.qty(), Integer::sum);
                }
                inventoryClient.reserve(orderId, requestedItems);
                reservationTracker.reservedOrderIds().add(orderId);
            }
        }

        jdbc.update(
                "INSERT INTO checkout_idempotency (buyer_id, idempotency_key, request_hash, order_ids) VALUES (?, ?, ?, ?)",
                buyerId,
                idempotencyKey,
                requestHash,
                orderIds.stream().map(UUID::toString).collect(Collectors.joining(","))
        );
        jdbc.update("DELETE FROM cart_items WHERE cart_id = ?", cartId);
        return orderIds;
    }

    private OrderResponse initiateOrderPayment(UUID buyerId, UUID orderId, CheckoutRequest request) {
        OrderResponse order = readOrder(orderId);
        if (order.sellers().size() != 1) {
            throw new IllegalStateException("A checkout order must belong to exactly one seller.");
        }
        if (order.paymentStatus() == PaymentStatus.failed && inventoryClient != null) {
            Map<UUID, Integer> requestedItems = new LinkedHashMap<>();
            for (OrderResponse.OrderItemResponse item : order.items()) {
                if (item.productId() == null) continue;
                requestedItems.merge(item.productId(), item.qty(), Integer::sum);
            }
            if (!requestedItems.isEmpty()) {
                inventoryClient.reserve(orderId, requestedItems);
            }
        }
        PaymentInitiationResponse result = paymentClient.initiate(
                orderId,
                new PaymentInitiationRequest(
                        buyerId,
                        order.sellers().get(0).id(),
                        order.total(),
                        request.paymentMethod().name(),
                        request.paymentMethodId(),
                        request.paymentPhoneNumber(),
                        orderId.toString()
                )
        );
        mapPaymentStatus(result.status());
        updatePaymentStatus(new PaymentStatusUpdate(
                orderId,
                buyerId,
                result.status(),
                result.transactionId(),
                result.providerReference()
        ));

        OrderResponse updated = readOrder(orderId);
        if (updated.paymentStatus() == PaymentStatus.pending
                && (!isBlank(result.actionUrl()) || !isBlank(result.clientSecret()))) {
            return withPaymentAction(
                    updated,
                    new OrderResponse.PaymentAction(result.actionUrl(), result.clientSecret())
            );
        }
        return updated;
    }

    @Transactional
    public void updatePaymentStatus(PaymentStatusUpdate update) {
        if (update == null || update.orderId() == null || update.buyerId() == null || isBlank(update.status())) {
            throw badRequest("orderId, buyerId and status are required.");
        }
        PaymentStatus target = mapPaymentStatus(update.status());
        int updated = jdbc.update("""
                UPDATE orders
                SET payment_status = CAST(? AS payment_status), updated_at = NOW()
                WHERE id = ? AND buyer_id = ? AND (
                    (payment_status = 'pending'
                        AND status <> 'cancelled'
                        AND CAST(? AS payment_status) IN ('paid', 'failed'))
                    OR (payment_status = 'failed'
                        AND status <> 'cancelled'
                        AND CAST(? AS payment_status) IN ('pending', 'paid'))
                    OR (payment_status = 'paid'
                        AND status <> 'cancelled'
                        AND CAST(? AS payment_status) IN ('refunded', 'partially_refunded'))
                    OR (payment_status = 'partially_refunded'
                        AND CAST(? AS payment_status) = 'refunded')
                )
                """, target.name(), update.orderId(), update.buyerId(), target.name(), target.name(), target.name(),
                target.name(), target.name());
        if (updated == 1) {
            if (target == PaymentStatus.failed) {
                releaseReservationQuietly(update.orderId());
            }
            return;
        }

        PaymentStatus current;
        try {
            current = jdbc.queryForObject(
                    "SELECT payment_status::text FROM orders WHERE id = ? AND buyer_id = ?",
                    (rs, row) -> PaymentStatus.valueOf(rs.getString(1)),
                    update.orderId(),
                    update.buyerId()
            );
        } catch (EmptyResultDataAccessException exception) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Order not found.");
        }
        if (current == target) {
            if (target == PaymentStatus.failed) {
                releaseReservationQuietly(update.orderId());
            }
            return;
        }
        if (target == PaymentStatus.pending && current != PaymentStatus.pending) {
            return;
        }
        if (target == PaymentStatus.paid || target == PaymentStatus.partially_refunded) {
            OrderStatus currentStatus;
            try {
                currentStatus = jdbc.queryForObject(
                        "SELECT status::text FROM orders WHERE id = ? AND buyer_id = ?",
                        (rs, row) -> OrderStatus.valueOf(rs.getString(1)),
                        update.orderId(),
                        update.buyerId()
                );
            } catch (EmptyResultDataAccessException exception) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Order not found.");
            }
            if (currentStatus == OrderStatus.cancelled) {
                throw conflict("Cancelled orders cannot be marked as paid; refund the payment instead.");
            }
        }
        throw conflict("Order payment already has a different final status.");
    }

    @Transactional(readOnly = true)
    public OrderPageResponse buyerOrders(UUID buyerId, String role, OrderStatus status, int page, int limit) {
        requireRole(role, "buyer");
        validatePage(page, limit);
        ListFilter filter = new ListFilter("o.buyer_id = ?", new ArrayList<>(List.of(buyerId)));
        filterStatus(filter, status);
        return listOrders(filter, page, limit, "o.created_at DESC");
    }

    @Transactional(readOnly = true)
    public OrderResponse buyerOrder(UUID buyerId, String role, UUID orderId) {
        requireRole(role, "buyer");
        return readScopedOrder(orderId, "o.buyer_id = ?", buyerId);
    }

    @Transactional
    public OrderResponse cancelBuyerOrder(UUID buyerId, String role, UUID orderId, CancelOrderRequest request) {
        requireRole(role, "buyer");
        OrderHead order = lockScopedOrderHead(orderId, "o.buyer_id = ?", buyerId);
        if (order.status() == OrderStatus.cancelled) {
            return readOrder(orderId);
        }
        if (order.status() != OrderStatus.pending) {
            throw conflict("Only pending orders can be cancelled by the buyer.");
        }
        if (order.paymentStatus() == PaymentStatus.paid
                || order.paymentStatus() == PaymentStatus.partially_refunded) {
            throw conflict("Paid orders must be refunded through the payment service before cancellation.");
        }
        if (order.paymentMethod() != OrderPaymentMethod.cod
                && order.paymentStatus() == PaymentStatus.pending) {
            throw conflict("Orders with pending electronic payment cannot be cancelled until payment fails or is refunded.");
        }
        String reason = request == null ? null : request.cancelReason();
        updateStatus(order, OrderStatus.cancelled, reason, null, buyerId);
        return readOrder(orderId);
    }

    @Transactional(readOnly = true)
    public OrderPageResponse sellerOrders(
            UUID sellerId,
            String role,
            OrderStatus status,
            UUID storeId,
            UUID customerId,
            String search,
            int page,
            int limit
    ) {
        requireRole(role, "seller");
        validatePage(page, limit);
        SellerScope sellerScope = resolveSellerScope(sellerId);
        ListFilter filter = new ListFilter(
                sellerScope.condition(),
                new ArrayList<>(List.of(sellerScope.storeId()))
        );
        addOrderItemFilter(filter, "si.store_id = ?", storeId);
        addFilter(filter, "o.buyer_id = ?", customerId);
        addSearch(filter, search);
        filterStatus(filter, status);
        return listOrders(filter, page, limit, "o.created_at DESC");
    }

    @Transactional(readOnly = true)
    public OrderResponse sellerOrder(UUID sellerId, String role, UUID orderId) {
        requireRole(role, "seller");
        SellerScope sellerScope = resolveSellerScope(sellerId);
        return readScopedOrder(orderId, sellerScope.condition(), sellerScope.storeId());
    }

    @Transactional
    public OrderResponse updateSellerOrder(UUID sellerId, String role, UUID orderId, SellerOrderUpdate request) {
        requireRole(role, "seller");
        SellerScope sellerScope = resolveSellerScope(sellerId);
        OrderHead order = lockScopedOrderHead(orderId, sellerScope.condition(), sellerScope.storeId());
        if (request == null || (request.status() == null && request.tracking() == null)) {
            throw badRequest("At least one order update field is required.");
        }
        OrderStatus nextStatus = request.status() == null ? order.status() : request.status();
        if (request.status() != null && !OrderStatusTransitionPolicy.canTransition(order.status(), nextStatus)) {
            throw conflict("The requested order transition is not allowed.");
        }
        OrderStatus previousStatus = order.status();
        updateStatus(order, nextStatus, null, request.tracking(), sellerId);
        registerDeliveryIfConfirmed(orderId, order, previousStatus, nextStatus);
        return readOrder(orderId);
    }

    @Transactional(readOnly = true)
    public OrderPageResponse adminOrders(
            String role,
            OrderStatus status,
            OrderPaymentMethod paymentMethod,
            UUID buyerId,
            UUID sellerId,
            UUID deliveryId,
            String search,
            String sortAmount,
            String sortDate,
            int page,
            int limit
    ) {
        requireAdmin(role);
        validatePage(page, limit);
        ListFilter filter = new ListFilter("1 = 1", new ArrayList<>());
        filterStatus(filter, status);
        if (paymentMethod != null) {
            addFilter(filter, "o.payment_method = CAST(? AS order_payment_method)", paymentMethod.name());
        }
        addFilter(filter, "o.buyer_id = ?", buyerId);
        addFilter(filter,
                "EXISTS (SELECT 1 FROM order_items ai WHERE ai.order_id = o.id AND ai.seller_id = ?)", sellerId);
        addFilter(filter, "o.delivery_id = ?", deliveryId);
        addSearch(filter, search);

        List<String> orderBy = new ArrayList<>();
        if ("asc".equals(sortAmount) || "desc".equals(sortAmount)) {
            orderBy.add("o.total " + sortAmount.toUpperCase(Locale.ROOT));
        } else if (sortAmount != null) {
            throw badRequest("sortAmount must be asc or desc.");
        }
        if ("asc".equals(sortDate) || "desc".equals(sortDate)) {
            orderBy.add("o.created_at " + sortDate.toUpperCase(Locale.ROOT));
        } else if (sortDate != null) {
            throw badRequest("sortDate must be asc or desc.");
        }
        if (orderBy.isEmpty()) {
            orderBy.add("o.created_at DESC");
        }
        return listOrders(filter, page, limit, String.join(", ", orderBy));
    }

    @Transactional(readOnly = true)
    public OrderPageResponse adminStoreOrders(String role, UUID storeId, int page, int limit) {
        requireAdmin(role);
        validatePage(page, limit);
        ListFilter filter = new ListFilter("1 = 1", new ArrayList<>());
        addOrderItemFilter(filter, "si.store_id = ?", storeId);
        return listOrders(filter, page, limit, "o.created_at DESC");
    }

    @Transactional(readOnly = true)
    public OrderResponse adminOrder(String role, UUID orderId) {
        requireAdmin(role);
        return readOrder(orderId);
    }

    @Transactional
    public OrderResponse updateAdminOrder(String role, UUID actorId, UUID orderId, OrderStatusUpdate request) {
        requireAdmin(role);
        if (request == null || request.status() == null) {
            throw badRequest("status is required.");
        }
        OrderHead order = lockOrderHead(orderId);
        if (!OrderStatusTransitionPolicy.canTransition(order.status(), request.status())) {
            throw conflict("The requested order transition is not allowed.");
        }
        OrderStatus previousStatus = order.status();
        updateStatus(order, request.status(), null, request.tracking(), actorId);
        registerDeliveryIfConfirmed(orderId, order, previousStatus, request.status());
        return readOrder(orderId);
    }

    private UUID createOrder(UUID buyerId, CheckoutRequest request, List<CheckoutLine> lines) {
        BigDecimal subtotal = lines.stream()
                .map(line -> line.price().multiply(BigDecimal.valueOf(line.qty())))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        UUID orderId = UUID.randomUUID();

        jdbc.update("""
                INSERT INTO orders
                    (id, buyer_id, subtotal, delivery_fee, total, status, delivery_method,
                     payment_method, payment_status, note)
                VALUES (?, ?, ?, 0, ?, 'pending', CAST(? AS delivery_method),
                         CAST(? AS order_payment_method), 'pending', ?)
                """,
                orderId, buyerId, subtotal, subtotal, request.deliveryMethod().name(),
                request.paymentMethod().name(), request.note());

        if (request.newAddress() != null) {
            CheckoutAddress address = request.newAddress();
            jdbc.update("""
                    INSERT INTO order_addresses
                        (order_id, label, recipient_name, phone, street, district, city, region,
                         postal_code, latitude, longitude, instructions)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    orderId, address.label(), address.recipientName(), address.phone(), address.street(),
                    address.district(), address.city(), address.region(), address.postalCode(),
                    address.latitude(), address.longitude(), address.instructions());
        }

        for (CheckoutLine line : lines) {
            jdbc.update("""
                    INSERT INTO order_items
                        (order_id, product_id, product_name, image, price, qty, seller_id, seller_name, store_id)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    orderId, line.productId(), line.name(), line.image(), line.price(),
                    line.qty(), line.sellerId(), line.sellerName(), line.storeId());
        }
        jdbc.update("""
                INSERT INTO order_status_history (order_id, old_status, new_status, actor_id)
                VALUES (?, NULL, 'pending', ?)
                """, orderId, buyerId);
        return orderId;
    }

    private void registerDeliveryIfConfirmed(
            UUID orderId, OrderHead order, OrderStatus previousStatus, OrderStatus nextStatus
    ) {
        if (previousStatus == OrderStatus.confirmed
                || nextStatus != OrderStatus.confirmed
                || order.deliveryMethod() == DeliveryMethod.pickup) {
            return;
        }
        List<UUID> storeIds = jdbc.query(
                "SELECT DISTINCT seller_id FROM order_items WHERE order_id = ?",
                (rs, row) -> rs.getObject("seller_id", UUID.class),
                orderId
        );
        if (storeIds.size() != 1) {
            throw conflict("A shippable order must belong to exactly one seller before delivery registration.");
        }
        UUID storeId = storeIds.get(0);
        jdbc.update("""
                INSERT INTO delivery_registration_outbox (order_id, buyer_id, store_id)
                VALUES (?, ?, ?)
                ON CONFLICT (order_id) DO NOTHING
                """, orderId, order.buyerId(), storeId);
        if (deliveryClient != null) {
            try {
                deliveryClient.register(orderId, order.buyerId(), storeId);
                markDeliveryRegistrationDelivered(orderId);
            } catch (RuntimeException exception) {
                markDeliveryRegistrationFailed(orderId, exception);
                log.warn("Delivery registration for order {} deferred for retry", orderId, exception);
            }
        }
    }

    @Scheduled(
            fixedDelayString = "${delivery.registration.retry-delay-ms:5000}",
            initialDelayString = "${delivery.registration.retry-initial-delay-ms:5000}"
    )
    public void retryPendingDeliveryRegistrations() {
        if (deliveryClient == null || !deliveryClient.isConfigured()) {
            return;
        }
        List<PendingDeliveryRegistration> pending;
        try {
            pending = jdbc.query("""
                    SELECT order_id, buyer_id, store_id
                    FROM delivery_registration_outbox
                    WHERE delivered_at IS NULL
                    ORDER BY created_at
                    LIMIT 50
                    """,
                    (rs, row) -> new PendingDeliveryRegistration(
                            rs.getObject("order_id", UUID.class),
                            rs.getObject("buyer_id", UUID.class),
                            rs.getObject("store_id", UUID.class)
                    )
            );
        } catch (RuntimeException exception) {
            log.warn("Could not read pending delivery registrations", exception);
            return;
        }
        for (PendingDeliveryRegistration registration : pending) {
            try {
                deliveryClient.register(
                        registration.orderId(),
                        registration.buyerId(),
                        registration.storeId()
                );
                markDeliveryRegistrationDelivered(registration.orderId());
            } catch (RuntimeException exception) {
                markDeliveryRegistrationFailed(registration.orderId(), exception);
                log.warn("Delivery registration retry failed for order {}", registration.orderId(), exception);
            }
        }
    }

    private void markDeliveryRegistrationDelivered(UUID orderId) {
        jdbc.update("""
                UPDATE delivery_registration_outbox
                SET delivered_at = NOW(), last_error = NULL, attempts = attempts + 1
                WHERE order_id = ?
                """, orderId);
    }

    private void markDeliveryRegistrationFailed(UUID orderId, RuntimeException exception) {
        String error = exception.getMessage() == null ? exception.getClass().getSimpleName() : exception.getMessage();
        if (error.length() > 1000) error = error.substring(0, 1000);
        jdbc.update("""
                UPDATE delivery_registration_outbox
                SET attempts = attempts + 1, last_error = ?
                WHERE order_id = ?
                """, error, orderId);
    }

    private SellerScope resolveSellerScope(UUID sellerId) {
        if (storeClient == null) {
            return new SellerScope(
                    sellerId,
                    "EXISTS (SELECT 1 FROM order_items si WHERE si.order_id = o.id AND si.seller_id = ?)"
            );
        }
        UUID storeId = storeClient.resolveStoreId(sellerId);
        return new SellerScope(
                storeId,
                "EXISTS (SELECT 1 FROM order_items si WHERE si.order_id = o.id AND si.store_id = ?)"
        );
    }

    private void releaseReservationQuietly(UUID orderId) {
        if (inventoryClient == null || orderId == null) return;
        try {
            inventoryClient.release(orderId);
        } catch (RuntimeException exception) {
            log.warn("Could not release inventory reservation for order {}", orderId, exception);
        }
    }

    @Transactional
    public void updateStatusFromDelivery(String rawOrderId, String rawStatus) {
        if (rawOrderId == null || rawOrderId.isBlank()) {
            throw badRequest("orderId is required.");
        }
        final UUID orderId;
        try {
            orderId = UUID.fromString(rawOrderId);
        } catch (IllegalArgumentException exception) {
            throw badRequest("orderId must be a UUID.");
        }
        final OrderStatus nextStatus;
        if ("out_of_delivery".equals(rawStatus)) {
            nextStatus = OrderStatus.out_of_delivery;
        } else if ("delivered".equals(rawStatus)) {
            nextStatus = OrderStatus.delivered;
        } else {
            throw badRequest("Unsupported delivery status.");
        }
        OrderHead order = lockOrderHead(orderId);
        if (order.status() == nextStatus) {
            return;
        }
        if (!OrderStatusTransitionPolicy.canTransition(order.status(), nextStatus)) {
            throw conflict("The delivery status is not a valid order transition.");
        }
        updateStatus(order, nextStatus, null, null, null);
    }

    private void updateStatus(OrderHead order, OrderStatus next, String cancelReason, String tracking, UUID actorId) {
        if (next != order.status() && !OrderStatusTransitionPolicy.canTransition(order.status(), next)) {
            throw conflict("The requested order transition is not allowed.");
        }
        if (next == OrderStatus.cancelled
                && (order.paymentStatus() == PaymentStatus.paid
                || order.paymentStatus() == PaymentStatus.partially_refunded)) {
            throw conflict("Paid orders must be refunded through the payment service before cancellation.");
        }
        if (next == OrderStatus.cancelled
                && order.paymentMethod() != OrderPaymentMethod.cod
                && order.paymentStatus() == PaymentStatus.pending) {
            throw conflict("Orders with pending electronic payment cannot be cancelled until payment fails or is refunded.");
        }
        if (cancelReason != null && cancelReason.length() > 1000) {
            throw badRequest("cancelReason must be at most 1000 characters.");
        }
        jdbc.update("""
                UPDATE orders
                SET status = CAST(? AS order_status),
                    cancel_reason = COALESCE(?, cancel_reason),
                    updated_at = NOW()
                WHERE id = ?
                """, next.name(), cancelReason, order.id());
        jdbc.update("""
                INSERT INTO order_status_history (order_id, old_status, new_status, actor_id, tracking)
                VALUES (?, CAST(? AS order_status), CAST(? AS order_status), ?, ?)
                """, order.id(), order.status().name(), next.name(), actorId, tracking);
        if (next == OrderStatus.cancelled && order.status() != OrderStatus.cancelled) {
            releaseReservationQuietly(order.id());
        }
        if (next == OrderStatus.confirmed && order.status() != OrderStatus.confirmed && inventoryClient != null) {
            inventoryClient.confirm(order.id());
        }
    }

    private OrderPageResponse listOrders(ListFilter filter, int page, int limit, String orderBy) {
        long total = jdbc.queryForObject(
                "SELECT COUNT(DISTINCT o.id) FROM orders o WHERE " + filter.sql(),
                Long.class,
                filter.args().toArray()
        );
        List<UUID> orderIds = jdbc.query(
                "SELECT o.id FROM orders o WHERE " + filter.sql()
                        + " ORDER BY " + orderBy + " LIMIT ? OFFSET ?",
                (rs, row) -> rs.getObject("id", UUID.class),
                append(filter.args(), limit, (page - 1) * limit).toArray()
        );
        List<OrderResponse> orders = orderIds.stream().map(this::readOrder).toList();
        int pages = total == 0 ? 0 : (int) ((total + limit - 1) / limit);
        return new OrderPageResponse(orders, new OrderPageResponse.PaginationMeta(page, limit, total, pages));
    }

    private OrderResponse readScopedOrder(UUID orderId, String scope, Object scopeId) {
        readScopedOrderHead(orderId, scope, scopeId);
        return readOrder(orderId);
    }

    private OrderHead readScopedOrderHead(UUID orderId, String scope, Object scopeId) {
        try {
            return jdbc.queryForObject(
                    "SELECT o.* FROM orders o WHERE o.id = ? AND " + scope,
                    orderHeadMapper,
                    orderId,
                    scopeId
            );
        } catch (EmptyResultDataAccessException exception) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Order not found.");
        }
    }

    private OrderHead lockScopedOrderHead(UUID orderId, String scope, Object scopeId) {
        try {
            return jdbc.queryForObject(
                    "SELECT o.* FROM orders o WHERE o.id = ? AND " + scope + " FOR UPDATE",
                    orderHeadMapper,
                    orderId,
                    scopeId
            );
        } catch (EmptyResultDataAccessException exception) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Order not found.");
        }
    }

    private OrderHead readOrderHead(UUID orderId) {
        try {
            return jdbc.queryForObject("SELECT o.* FROM orders o WHERE o.id = ?", orderHeadMapper, orderId);
        } catch (EmptyResultDataAccessException exception) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Order not found.");
        }
    }

    private OrderHead lockOrderHead(UUID orderId) {
        try {
            return jdbc.queryForObject("SELECT o.* FROM orders o WHERE o.id = ? FOR UPDATE", orderHeadMapper, orderId);
        } catch (EmptyResultDataAccessException exception) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Order not found.");
        }
    }

    private OrderResponse readOrder(UUID orderId) {
        OrderHead order = readOrderHead(orderId);
        List<OrderResponse.OrderItemResponse> items = jdbc.query("""
                SELECT id, product_id, product_name, image, price, qty, seller_id, seller_name
                FROM order_items WHERE order_id = ? ORDER BY id
                """,
                (rs, row) -> new OrderResponse.OrderItemResponse(
                        rs.getObject("id", UUID.class),
                        rs.getObject("product_id", UUID.class),
                        rs.getString("product_name"),
                        rs.getString("image"),
                        rs.getBigDecimal("price"),
                        rs.getInt("qty"),
                        rs.getObject("seller_id", UUID.class),
                        rs.getString("seller_name")
                ),
                orderId);
        List<OrderResponse.SellerSummary> sellers = items.stream()
                .collect(Collectors.toMap(
                        OrderResponse.OrderItemResponse::sellerId,
                        item -> new OrderResponse.SellerSummary(item.sellerId(), item.sellerName()),
                        (first, ignored) -> first,
                        LinkedHashMap::new
                ))
                .values()
                .stream()
                .toList();
        OrderResponse.OrderAddressResponse address = findAddress(orderId);

        return new OrderResponse(
                order.id(),
                order.buyerId(),
                null,
                items,
                sellers,
                order.subtotal(),
                order.deliveryFee(),
                order.total(),
                order.status(),
                order.deliveryMethod(),
                order.paymentMethod(),
                order.paymentStatus(),
                address,
                order.estimatedDelivery(),
                order.note(),
                order.createdAt(),
                order.updatedAt(),
                order.cancelReason(),
                order.deliveryId(),
                null
        );
    }

    private OrderResponse.OrderAddressResponse findAddress(UUID orderId) {
        try {
            return jdbc.queryForObject("""
                    SELECT order_id, label, recipient_name, phone, street, district, city, region,
                           postal_code, latitude, longitude, instructions
                    FROM order_addresses WHERE order_id = ?
                    """,
                    (rs, row) -> new OrderResponse.OrderAddressResponse(
                            rs.getObject("order_id", UUID.class),
                            rs.getString("label"),
                            rs.getString("recipient_name"),
                            rs.getString("phone"),
                            rs.getString("street"),
                            rs.getString("district"),
                            rs.getString("city"),
                            rs.getString("region"),
                            rs.getString("postal_code"),
                            (Double) rs.getObject("latitude"),
                            (Double) rs.getObject("longitude"),
                            rs.getString("instructions")
                    ),
                    orderId
            );
        } catch (EmptyResultDataAccessException exception) {
            return null;
        }
    }

    private List<UUID> findIdempotentOrderIds(UUID buyerId, UUID idempotencyKey, String requestHash) {
        try {
            IdempotentCheckout stored = jdbc.queryForObject("""
                    SELECT request_hash, order_ids
                    FROM checkout_idempotency
                    WHERE buyer_id = ? AND idempotency_key = ?
                    """,
                    (rs, row) -> new IdempotentCheckout(rs.getString("request_hash"), rs.getString("order_ids")),
                    buyerId,
                    idempotencyKey
            );
            if (!stored.requestHash().equals(requestHash)) {
                throw conflict("Idempotency-Key was already used with a different checkout request.");
            }
            return stored.orderIds().isBlank()
                    ? List.of()
                    : Arrays.stream(stored.orderIds().split(",")).map(UUID::fromString).toList();
        } catch (EmptyResultDataAccessException exception) {
            return null;
        }
    }

    private UUID lockCart(UUID buyerId) {
        try {
            return jdbc.queryForObject(
                    "SELECT id FROM carts WHERE buyer_id = ? FOR UPDATE",
                    (rs, row) -> rs.getObject("id", UUID.class),
                    buyerId
            );
        } catch (EmptyResultDataAccessException exception) {
            throw badRequest("The cart is empty.");
        }
    }

    private void validateCheckout(CheckoutRequest request) {
        if (request == null || request.deliveryMethod() == null || request.paymentMethod() == null) {
            throw badRequest("deliveryMethod and paymentMethod are required.");
        }
        if (request.addressId() != null) {
            throw badRequest("Saved addresses cannot be resolved by the order service; provide newAddress.");
        }
        if (request.deliveryMethod() != DeliveryMethod.pickup && request.newAddress() == null) {
            throw badRequest("newAddress is required for delivery.");
        }
        if (request.note() != null && request.note().length() > 1000) {
            throw badRequest("note must be at most 1000 characters.");
        }
        if (request.newAddress() != null) {
            CheckoutAddress address = request.newAddress();
            if (isBlank(address.recipientName()) || isBlank(address.phone()) || isBlank(address.street())
                    || isBlank(address.district()) || isBlank(address.city()) || isBlank(address.region())) {
                throw badRequest("newAddress must include recipientName, phone, street, district, city and region.");
            }
            if (address.latitude() != null && (address.latitude() < -90 || address.latitude() > 90)
                    || address.longitude() != null && (address.longitude() < -180 || address.longitude() > 180)) {
                throw badRequest("Address coordinates are outside the valid range.");
            }
        }
    }

    private String hash(CheckoutRequest request) {
        try {
            CheckoutAddress address = request.newAddress();
            List<String> fields = Arrays.asList(
                    request.addressId() == null ? null : request.addressId().toString(),
                    request.deliveryMethod().name(),
                    request.paymentMethod().name(),
                    request.paymentMethodId() == null ? null : request.paymentMethodId().toString(),
                    request.paymentPhoneNumber(),
                    request.note(),
                    address == null ? null : address.label(),
                    address == null ? null : address.recipientName(),
                    address == null ? null : address.phone(),
                    address == null ? null : address.street(),
                    address == null ? null : address.district(),
                    address == null ? null : address.city(),
                    address == null ? null : address.region(),
                    address == null ? null : address.postalCode(),
                    address == null || address.latitude() == null ? null : address.latitude().toString(),
                    address == null || address.longitude() == null ? null : address.longitude().toString(),
                    address == null ? null : address.instructions()
            );
            StringBuilder canonical = new StringBuilder();
            for (String field : fields) {
                if (field == null) {
                    canonical.append("-1:");
                } else {
                    canonical.append(field.length()).append(':').append(field);
                }
            }
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(canonical.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("Unable to create checkout idempotency fingerprint.", exception);
        }
    }

    private void requireRole(String role, String required) {
        if (role == null || !required.equals(role.toLowerCase(Locale.ROOT))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "This operation is not allowed for your role.");
        }
    }

    private void requireAdmin(String role) {
        if (role == null || !Set.of("admin", "super_admin").contains(role.toLowerCase(Locale.ROOT))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Administrator access is required.");
        }
    }

    private static void validatePage(int page, int limit) {
        if (page < 1 || limit < 1 || limit > 100) {
            throw badRequest("page must be positive and limit must be between 1 and 100.");
        }
    }

    private static void filterStatus(ListFilter filter, OrderStatus status) {
        addFilter(filter, "o.status = CAST(? AS order_status)", status == null ? null : status.name());
    }

    private static void addSearch(ListFilter filter, String search) {
        if (search == null || search.isBlank()) {
            return;
        }
        String pattern = "%" + search.trim() + "%";
        filter.add("""
                (o.id::text ILIKE ? OR EXISTS (
                    SELECT 1 FROM order_items qi
                    WHERE qi.order_id = o.id
                      AND (qi.product_name ILIKE ? OR qi.seller_name ILIKE ?)
                ))
                """, pattern, pattern, pattern);
    }

    private static void addOrderItemFilter(ListFilter filter, String sql, UUID value) {
        if (value != null) {
            filter.add("EXISTS (SELECT 1 FROM order_items si WHERE si.order_id = o.id AND " + sql + ")", value);
        }
    }

    private static void addFilter(ListFilter filter, String sql, Object value) {
        if (value != null) {
            filter.add(sql, value);
        }
    }

    private static List<Object> append(List<Object> source, Object... values) {
        List<Object> result = new ArrayList<>(source);
        result.addAll(Arrays.asList(values));
        return result;
    }

    private static UUID parseUuid(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException exception) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "A cart product has an invalid store identifier.");
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static ResponseStatusException badRequest(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }

    private static ResponseStatusException conflict(String message) {
        return new ResponseStatusException(HttpStatus.CONFLICT, message);
    }

    private static Instant instant(java.sql.Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }

    private final RowMapper<OrderHead> orderHeadMapper = (rs, row) -> new OrderHead(
            rs.getObject("id", UUID.class),
            rs.getObject("buyer_id", UUID.class),
            rs.getBigDecimal("subtotal"),
            rs.getBigDecimal("delivery_fee"),
            rs.getBigDecimal("total"),
            OrderStatus.valueOf(rs.getString("status")),
            DeliveryMethod.valueOf(rs.getString("delivery_method")),
            OrderPaymentMethod.valueOf(rs.getString("payment_method")),
            PaymentStatus.valueOf(rs.getString("payment_status")),
            instant(rs.getTimestamp("estimated_delivery")),
            rs.getString("note"),
            rs.getString("cancel_reason"),
            rs.getObject("delivery_id", UUID.class),
            instant(rs.getTimestamp("created_at")),
            instant(rs.getTimestamp("updated_at"))
    );

    private record OrderHead(
            UUID id,
            UUID buyerId,
            BigDecimal subtotal,
            BigDecimal deliveryFee,
            BigDecimal total,
            OrderStatus status,
            DeliveryMethod deliveryMethod,
            OrderPaymentMethod paymentMethod,
            PaymentStatus paymentStatus,
            Instant estimatedDelivery,
            String note,
            String cancelReason,
            UUID deliveryId,
            Instant createdAt,
            Instant updatedAt
    ) {
    }

    private record CheckoutLine(
            UUID productId,
            String name,
            String image,
            BigDecimal price,
            int qty,
            UUID sellerId,
            String sellerName,
            UUID storeId
    ) {
    }

    private record IdempotentCheckout(String requestHash, String orderIds) {
    }

    private record SellerScope(UUID storeId, String condition) {
    }

    private record PendingDeliveryRegistration(UUID orderId, UUID buyerId, UUID storeId) {
    }

    private static final class ReservationTracker {
        private final List<UUID> reservedOrderIds = new ArrayList<>();

        private List<UUID> reservedOrderIds() {
            return reservedOrderIds;
        }
    }

    private static final class ListFilter {
        private final List<String> conditions = new ArrayList<>();
        private final List<Object> args;

        private ListFilter(String condition, List<Object> args) {
            this.conditions.add(condition);
            this.args = args;
        }

        private void add(String condition, Object... values) {
            conditions.add(condition);
            args.addAll(Arrays.asList(values));
        }

        private String sql() {
            return String.join(" AND ", conditions);
        }

        private List<Object> args() {
            return args;
        }
    }
}
