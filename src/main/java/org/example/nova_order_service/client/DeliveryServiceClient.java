package org.example.nova_order_service.client;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.UUID;

@Component
public class DeliveryServiceClient {
    private final HttpClient httpClient;
    private final String deliveryServiceUrl;
    private final String internalToken;

    public DeliveryServiceClient(
            @Value("${delivery.service.url:}") String deliveryServiceUrl,
            @Value("${internal.service.token:}") String internalToken
    ) {
        this.deliveryServiceUrl = deliveryServiceUrl == null ? "" : deliveryServiceUrl.replaceAll("/+$", "");
        this.internalToken = internalToken == null ? "" : internalToken;
        this.httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    }

    public boolean isConfigured() {
        return !deliveryServiceUrl.isBlank() && !internalToken.isBlank();
    }

    public void register(UUID orderId, UUID buyerId, UUID storeId) {
        if (!isConfigured()) {
            throw new IllegalStateException("Delivery service URL and internal token must be configured.");
        }
        try {
            byte[] body = ("{\"buyerId\":\"" + buyerId + "\",\"storeId\":\"" + storeId + "\"}")
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8);
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(deliveryServiceUrl + "/internal/orders/" + orderId + "/register"))
                    .timeout(Duration.ofSeconds(10))
                    .header("Content-Type", "application/json")
                    .header("X-Internal-Service-Token", internalToken)
                    .POST(HttpRequest.BodyPublishers.ofByteArray(body))
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new IllegalStateException("Delivery registration returned HTTP " + response.statusCode());
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Delivery registration was interrupted", exception);
        } catch (Exception exception) {
            if (exception instanceof IllegalStateException) throw (IllegalStateException) exception;
            throw new IllegalStateException("Delivery registration failed", exception);
        }
    }

    public record Registration(UUID buyerId, UUID storeId) {
    }
}
