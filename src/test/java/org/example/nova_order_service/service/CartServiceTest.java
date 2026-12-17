package org.example.nova_order_service.service;

import com.novamarket.grpc.product.Product;
import org.example.nova_order_service.Entities.Cart;
import org.example.nova_order_service.Entities.CartItem;
import org.example.nova_order_service.Exception.BuyerNotFoundException;
import org.example.nova_order_service.Exception.InsufficientStockException;
import org.example.nova_order_service.Exception.ProductNotFoundException;
import org.example.nova_order_service.client.ProductGrpcClient;
import org.example.nova_order_service.dto.CartResponse;
import org.example.nova_order_service.dto.ProductDto;
import org.example.nova_order_service.event.ItemAdded;
import org.example.nova_order_service.repository.CartItemRepository;
import org.example.nova_order_service.repository.CartRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CartServiceTest {
    private final CartRepository cartRepository = mock(CartRepository.class);
    private final CartItemRepository cartItemRepository = mock(CartItemRepository.class);
    private final amqpPublisherService publisher = mock(amqpPublisherService.class);
    private final ProductGrpcClient productClient = mock(ProductGrpcClient.class);
    private final CartService service = new CartService(cartRepository, cartItemRepository, publisher, productClient);

    private final UUID buyerId = UUID.randomUUID();
    private final UUID productId = UUID.randomUUID();
    private final UUID sellerId = UUID.randomUUID();
    private final UUID cartId = UUID.randomUUID();

    private Product product(int stock) {
        return Product.newBuilder()
                .setProductId(productId.toString())
                .setName("Phone")
                .setImage("phone.png")
                .setPrice(19.99)
                .setSellerId(sellerId.toString())
                .setSellerName("Seller")
                .setStock(stock)
                .setOriginalPrice(25.0)
                .setDiscount(20.0)
                .build();
    }

    private Cart cartWithItem(int qty) {
        Cart cart = new Cart();
        cart.setId(cartId);
        cart.setBuyerId(buyerId);
        CartItem item = new CartItem();
        item.setProductId(productId);
        item.setQty(qty);
        item.setCart(cart);
        cart.setItems(new ArrayList<>(List.of(item)));
        return cart;
    }

    @BeforeEach
    void resetMocks() {
        org.mockito.Mockito.clearInvocations(cartRepository, cartItemRepository, publisher, productClient);
    }

    @Test
    void returnsEmptyCartWhenMissingOrWithoutItems() {
        when(cartRepository.findCartByBuyerId(buyerId))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of(new Cart()));

        CartResponse missing = service.getCartByBuyerId(buyerId);
        assertEquals(List.of(), missing.items());
        assertEquals(BigDecimal.ZERO, missing.subtotal());

        CartResponse empty = service.getCartByBuyerId(buyerId);
        assertEquals(List.of(), empty.items());
        assertEquals(BigDecimal.ZERO, empty.subtotal());
        verify(productClient, never()).getProducts(any());
    }

    @Test
    void hydratesCartItemsFromProductServiceAndComputesSubtotal() {
        when(cartRepository.findCartByBuyerId(buyerId)).thenReturn(Optional.of(cartWithItem(3)));
        when(productClient.getProducts(List.of(productId))).thenReturn(List.of(product(10)));

        CartResponse response = service.getCartByBuyerId(buyerId);

        assertEquals(1, response.items().size());
        ProductDto item = response.items().get(0);
        assertEquals(productId, item.productId());
        assertEquals("Phone", item.name());
        assertEquals(qty(3), item.qty());
        assertEquals(sellerId, item.sellerId());
        assertEquals("Seller", item.sellerName());
        assertEquals(10, item.stock());
        assertEquals(BigDecimal.valueOf(19.99), item.price());
        assertEquals(BigDecimal.valueOf(19.99).multiply(BigDecimal.valueOf(3)), item.subtotal());
        assertEquals(BigDecimal.valueOf(19.99).multiply(BigDecimal.valueOf(3)), response.subtotal());
    }

    private Integer qty(int value) {
        return value;
    }

    @Test
    void addsNewItemsPublishesEventAndReturnsProductDetails() {
        when(cartRepository.findCartByBuyerId(buyerId)).thenReturn(Optional.empty());
        when(cartRepository.save(any(Cart.class))).thenAnswer(invocation -> {
            Cart saved = invocation.getArgument(0);
            saved.setId(cartId);
            return saved;
        });
        when(productClient.getProduct(productId)).thenReturn(product(5));

        ProductDto result = service.addItem(buyerId, productId, 2);

        assertEquals(2, result.qty());
        assertEquals(BigDecimal.valueOf(19.99).multiply(BigDecimal.valueOf(2)), result.subtotal());
        assertEquals(BigDecimal.valueOf(25.0), result.originalPrice());
        assertEquals(BigDecimal.valueOf(20.0), result.discount());
        ArgumentCaptor<Cart> cartCaptor = ArgumentCaptor.forClass(Cart.class);
        verify(cartRepository).save(cartCaptor.capture());
        assertNotNull(cartCaptor.getValue().getUpdatedAt());
        assertEquals(1, cartCaptor.getValue().getItems().size());
        assertEquals(2, cartCaptor.getValue().getItems().get(0).getQty());
        verify(publisher).Publish(new ItemAdded(buyerId, productId, 2));
    }

    @Test
    void incrementsExistingItemWithoutPublishingAndRejectsInsufficientStock() {
        Cart cart = cartWithItem(1);
        when(cartRepository.findCartByBuyerId(buyerId)).thenReturn(Optional.of(cart));
        when(productClient.getProduct(productId)).thenReturn(product(3));

        ProductDto updated = service.addItem(buyerId, productId, 2);
        assertEquals(3, updated.qty());
        assertEquals(3, cart.getItems().get(0).getQty());
        verify(publisher, never()).Publish(any());

        when(productClient.getProduct(productId)).thenReturn(product(2));
        assertThrows(InsufficientStockException.class, () -> service.addItem(buyerId, productId, 1));

        when(cartRepository.findCartByBuyerId(buyerId)).thenReturn(Optional.of(new Cart()));
        when(cartRepository.save(any(Cart.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(productClient.getProduct(productId)).thenReturn(product(0));
        assertThrows(InsufficientStockException.class, () -> service.addItem(buyerId, productId, 1));
    }

    @Test
    void omitsOptionalPricingFieldsWhenAbsent() {
        Product plain = Product.newBuilder()
                .setProductId(productId.toString())
                .setName("Plain")
                .setImage("plain.png")
                .setPrice(10.0)
                .setSellerId(sellerId.toString())
                .setSellerName("Seller")
                .setStock(4)
                .build();
        Cart cart = cartWithItem(1);
        when(cartRepository.findCartByBuyerId(buyerId)).thenReturn(Optional.of(cart));
        when(cartItemRepository.findByCartIdAndProductId(cartId, productId))
                .thenReturn(Optional.of(cart.getItems().get(0)));
        when(productClient.getProduct(productId)).thenReturn(plain);

        ProductDto updated = service.updateItemQty(buyerId, productId, 2);

        assertNull(updated.originalPrice());
        assertNull(updated.discount());
        assertEquals(BigDecimal.valueOf(20.0), updated.subtotal());
    }

    @Test
    void validatesCartAndItemWhenUpdatingQuantity() {
        when(cartRepository.findCartByBuyerId(buyerId))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of(cartWithItem(1)));
        assertThrows(BuyerNotFoundException.class, () -> service.updateItemQty(buyerId, productId, 2));

        when(cartItemRepository.findByCartIdAndProductId(cartId, productId)).thenReturn(Optional.empty());
        assertThrows(ProductNotFoundException.class, () -> service.updateItemQty(buyerId, productId, 2));

        Cart cart = cartWithItem(1);
        when(cartRepository.findCartByBuyerId(buyerId)).thenReturn(Optional.of(cart));
        when(cartItemRepository.findByCartIdAndProductId(cartId, productId))
                .thenReturn(Optional.of(cart.getItems().get(0)));
        when(productClient.getProduct(productId)).thenReturn(product(1));
        assertThrows(InsufficientStockException.class, () -> service.updateItemQty(buyerId, productId, 2));
    }

    @Test
    void updatesExistingItemAndDeletesCartOrItem() {
        Cart cart = cartWithItem(1);
        when(cartRepository.findCartByBuyerId(buyerId)).thenReturn(Optional.of(cart));
        when(cartItemRepository.findByCartIdAndProductId(cartId, productId))
                .thenReturn(Optional.of(cart.getItems().get(0)));
        when(productClient.getProduct(productId)).thenReturn(product(10));

        ProductDto updated = service.updateItemQty(buyerId, productId, 4);
        assertEquals(4, updated.qty());
        assertEquals(BigDecimal.valueOf(19.99).multiply(BigDecimal.valueOf(4)), updated.subtotal());
        assertNotNull(cart.getUpdatedAt());

        service.deleteByUserId(buyerId);
        verify(cartRepository).delete(cart);

        when(cartRepository.findCartByBuyerId(buyerId)).thenReturn(Optional.of(cart));
        service.deleteItemByUserId(buyerId, productId);
        verify(cartItemRepository).deleteByCartAndProductId(cart, productId);
        assertNotNull(cart.getUpdatedAt());

        when(cartRepository.findCartByBuyerId(buyerId)).thenReturn(Optional.empty());
        assertThrows(BuyerNotFoundException.class, () -> service.deleteItemByUserId(buyerId, productId));

        service.deleteByUserId(buyerId);
    }
}
