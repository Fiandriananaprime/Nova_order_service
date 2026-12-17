package org.example.nova_order_service.client;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Component
public class ProductInventoryClient {
    private static final int DEFAULT_CONNECT_TIMEOUT_MS = 5_000;
    private static final int DEFAULT_READ_TIMEOUT_MS = 10_000;

    private final RestClient restClient;
    private final String baseUrl;
    private final String internalToken;

    @Autowired
    public ProductInventoryClient(
            @Value("${product.service.url:}") String baseUrl,
            @Value("${internal.service.token:}") String internalToken
    ) {
        this(baseUrl, internalToken, DEFAULT_CONNECT_TIMEOUT_MS, DEFAULT_READ_TIMEOUT_MS);
    }

    ProductInventoryClient(String baseUrl, String internalToken, int connectTimeoutMs, int readTimeoutMs) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(connectTimeoutMs);
        requestFactory.setReadTimeout(readTimeoutMs);
        this.restClient = RestClient.builder().requestFactory(requestFactory).build();
        this.baseUrl = baseUrl == null ? "" : baseUrl.replaceAll("/+$", "");
        this.internalToken = internalToken == null ? "" : internalToken;
    }

    public void reserve(UUID orderId, Map<UUID, Integer> requestedItems) {
        validateConfiguration();
        if (orderId == null || requestedItems == null || requestedItems.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Order reservation items are required.");
        }
        List<ReserveItem> items = new ArrayList<>();
        requestedItems.entrySet().stream()
                .sorted(Comparator.comparing(entry -> entry.getKey().toString()))
                .forEach(entry -> items.add(new ReserveItem(entry.getKey(), entry.getValue())));
        try {
            restClient.post()
                    .uri(baseUrl + "/internal/orders/{orderId}/inventory/reserve", orderId)
                    .header("X-Internal-Service-Token", internalToken)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new ReserveRequest(items))
                    .retrieve()
                    .toBodilessEntity();
        } catch (RestClientResponseException exception) {
            int status = exception.getStatusCode().value();
            if (status == 409 || status == 400) {
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT,
                        "Insufficient stock or an invalid inventory reservation.",
                        exception
                );
            }
            throw new ResponseStatusException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "Product inventory could not reserve stock.",
                    exception
            );
        } catch (RestClientException exception) {
            throw new ResponseStatusException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "Product inventory could not reserve stock.",
                    exception
            );
        }
    }

    public void release(UUID orderId) {
        validateConfiguration();
        postOrderAction(orderId, "/release", "Product inventory could not release reserved stock.");
    }

    public void confirm(UUID orderId) {
        validateConfiguration();
        postOrderAction(orderId, "/confirm", "Product inventory could not confirm the sale.");
    }

    private void postOrderAction(UUID orderId, String action, String failureMessage) {
        if (orderId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Order id is required.");
        }
        try {
            restClient.post()
                    .uri(baseUrl + "/internal/orders/{orderId}/inventory" + action, orderId)
                    .header("X-Internal-Service-Token", internalToken)
                    .retrieve()
                    .toBodilessEntity();
        } catch (RestClientResponseException exception) {
            int status = exception.getStatusCode().value();
            if (status == 409 || status == 400) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, failureMessage, exception);
            }
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, failureMessage, exception);
        } catch (RestClientException exception) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, failureMessage, exception);
        }
    }

    private void validateConfiguration() {
        if (baseUrl.isBlank() || internalToken.isBlank()) {
            throw new ResponseStatusException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "Internal product service configuration is incomplete."
            );
        }
    }

    public record ReserveRequest(List<ReserveItem> items) {
    }

    public record ReserveItem(UUID productId, int qty) {
    }
}
