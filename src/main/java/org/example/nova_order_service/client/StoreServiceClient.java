package org.example.nova_order_service.client;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.server.ResponseStatusException;

import java.util.UUID;

@Component
public class StoreServiceClient {
    private static final int DEFAULT_CONNECT_TIMEOUT_MS = 5_000;
    private static final int DEFAULT_READ_TIMEOUT_MS = 10_000;

    private final RestClient restClient;
    private final String baseUrl;
    private final String internalToken;

    @Autowired
    public StoreServiceClient(
            @Value("${store.service.url:}") String baseUrl,
            @Value("${internal.service.token:}") String internalToken
    ) {
        this(baseUrl, internalToken, DEFAULT_CONNECT_TIMEOUT_MS, DEFAULT_READ_TIMEOUT_MS);
    }

    StoreServiceClient(String baseUrl, String internalToken, int connectTimeoutMs, int readTimeoutMs) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(connectTimeoutMs);
        requestFactory.setReadTimeout(readTimeoutMs);
        this.restClient = RestClient.builder().requestFactory(requestFactory).build();
        this.baseUrl = baseUrl == null ? "" : baseUrl.replaceAll("/+$", "");
        this.internalToken = internalToken == null ? "" : internalToken;
    }

    public UUID resolveStoreId(UUID sellerUserId) {
        if (sellerUserId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Seller identity is required.");
        }
        if (baseUrl.isBlank() || internalToken.isBlank()) {
            throw new ResponseStatusException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "Internal store service configuration is incomplete."
            );
        }
        try {
            StoreResolution response = restClient.get()
                    .uri(baseUrl + "/internal/users/{userId}/store", sellerUserId)
                    .header("X-Internal-Service-Token", internalToken)
                    .retrieve()
                    .body(StoreResolution.class);
            if (response == null || response.storeId() == null) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_GATEWAY,
                        "Store service returned an invalid seller store."
                );
            }
            return response.storeId();
        } catch (RestClientResponseException exception) {
            int status = exception.getStatusCode().value();
            if (status == 404) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Seller store not found.");
            }
            if (status == 400) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Seller identity is invalid.");
            }
            throw new ResponseStatusException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "Store service could not resolve the seller store."
            );
        } catch (RestClientException exception) {
            throw new ResponseStatusException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "Store service could not resolve the seller store.",
                    exception
            );
        }
    }

    public record StoreResolution(UUID storeId) {
    }
}
