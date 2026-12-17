package org.example.nova_order_service.client;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PaymentServiceClientTest {
    private HttpServer server;

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
            server = null;
        }
    }

    private static String paymentResponse(UUID transactionId) {
        return "{\"status\":\"pending\",\"transactionId\":\"" + transactionId
                + "\",\"providerReference\":\"provider-1\",\"actionUrl\":\"https://pay.test/redirect\"}";
    }

    private PaymentServiceClient.PaymentInitiationRequest request() {
        return new PaymentServiceClient.PaymentInitiationRequest(
                UUID.randomUUID(),
                UUID.randomUUID(),
                new BigDecimal("1000"),
                "mvola",
                UUID.randomUUID(),
                null,
                "idempotency-key"
        );
    }

    @Test
    void sendsInternalTokenAndReturnsProviderInstructions() throws Exception {
        UUID transactionId = UUID.randomUUID();
        AtomicReference<String> path = new AtomicReference<>();
        AtomicReference<String> token = new AtomicReference<>();
        AtomicReference<String> body = new AtomicReference<>();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            path.set(exchange.getRequestURI().toString());
            token.set(exchange.getRequestHeaders().getFirst("X-Internal-Service-Token"));
            body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] response = paymentResponse(transactionId).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(201, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.start();
        String url = "http://127.0.0.1:" + server.getAddress().getPort();
        PaymentServiceClient client = new PaymentServiceClient(url, "internal-token", 1_000, 1_000);
        UUID orderId = UUID.randomUUID();

        PaymentServiceClient.PaymentInitiationResponse response = client.initiate(orderId, request());

        assertEquals("pending", response.status());
        assertEquals(transactionId, response.transactionId());
        assertEquals("/internal/orders/" + orderId + "/payments", path.get());
        assertEquals("internal-token", token.get());
        assertTrue(body.get().contains("idempotency-key"));
    }

    @Test
    void mapsProviderNon2xxResponseToServiceUnavailable() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            exchange.getRequestBody().readAllBytes();
            byte[] response = "unavailable".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(503, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.start();
        PaymentServiceClient client = new PaymentServiceClient(
                "http://127.0.0.1:" + server.getAddress().getPort(), "internal-token", 1_000, 1_000);

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> client.initiate(UUID.randomUUID(), request()));

        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, error.getStatusCode());
    }

    @Test
    void timesOutAStalledProviderInsteadOfWaitingForever() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            exchange.getRequestBody().readAllBytes();
            try {
                Thread.sleep(1_500);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            }
            try {
                byte[] response = paymentResponse(UUID.randomUUID()).getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(201, response.length);
                exchange.getResponseBody().write(response);
            } catch (IOException ignored) {
                // The client has already closed the timed-out request.
            } finally {
                exchange.close();
            }
        });
        server.start();
        PaymentServiceClient client = new PaymentServiceClient(
                "http://127.0.0.1:" + server.getAddress().getPort(), "internal-token", 200, 200);
        long started = System.nanoTime();

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> client.initiate(UUID.randomUUID(), request()));

        long elapsedMs = (System.nanoTime() - started) / 1_000_000;
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, error.getStatusCode());
        assertTrue(elapsedMs < 1_400, "expected read timeout to return before the stalled provider, took " + elapsedMs + "ms");
    }

    @Test
    void mapsConnectionFailureAndInvalidResponseAndMissingConfigurationTo503() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        int port = server.getAddress().getPort();
        server.start();
        server.stop(0);
        server = null;
        PaymentServiceClient unreachable = new PaymentServiceClient(
                "http://127.0.0.1:" + port, "internal-token", 200, 200);
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, assertThrows(ResponseStatusException.class,
                () -> unreachable.initiate(UUID.randomUUID(), request())).getStatusCode());

        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            exchange.getRequestBody().readAllBytes();
            byte[] response = "{}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.start();
        PaymentServiceClient invalid = new PaymentServiceClient(
                "http://127.0.0.1:" + server.getAddress().getPort(), "internal-token", 1_000, 1_000);
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, assertThrows(ResponseStatusException.class,
                () -> invalid.initiate(UUID.randomUUID(), request())).getStatusCode());

        PaymentServiceClient unconfigured = new PaymentServiceClient("", "internal-token", 1_000, 1_000);
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, assertThrows(ResponseStatusException.class,
                () -> unconfigured.initiate(UUID.randomUUID(), request())).getStatusCode());
    }
}
