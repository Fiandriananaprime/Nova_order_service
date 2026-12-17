package org.example.nova_order_service.client;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.util.UUID;

import static org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE;

@Component
public class PaymentServiceClient {
    private static final int DEFAULT_CONNECT_TIMEOUT_MS = 5_000;
    private static final int DEFAULT_READ_TIMEOUT_MS = 10_000;

    private final RestClient restClient;
    private final String baseUrl;
    private final String internalToken;

    @Autowired
    public PaymentServiceClient(
            @Value("${payment.service.url:}") String baseUrl,
            @Value("${internal.service.token:}") String internalToken
    ) {
        this(baseUrl, internalToken, DEFAULT_CONNECT_TIMEOUT_MS, DEFAULT_READ_TIMEOUT_MS);
    }

    PaymentServiceClient(String baseUrl, String internalToken, int connectTimeoutMs, int readTimeoutMs) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(connectTimeoutMs);
        requestFactory.setReadTimeout(readTimeoutMs);
        this.restClient = RestClient.builder().requestFactory(requestFactory).build();
        this.baseUrl = baseUrl == null ? "" : baseUrl.replaceAll("/+$", "");
        this.internalToken = internalToken == null ? "" : internalToken;
    }

    public PaymentInitiationResponse initiate(UUID orderId, PaymentInitiationRequest request) {
        validateConfiguration();

        try {
            PaymentInitiationResponse response = restClient.post()
                    .uri(baseUrl + "/internal/orders/{orderId}/payments", orderId)
                    .header("X-Internal-Service-Token", internalToken)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(request)
                    .retrieve()
                    .body(PaymentInitiationResponse.class);
            if (response == null || response.status() == null || response.status().isBlank()) {
                throw new ResponseStatusException(
                        SERVICE_UNAVAILABLE,
                        "Payment service returned an invalid response."
                );
            }
            return response;
        } catch (RestClientException exception) {
            throw new ResponseStatusException(
                    SERVICE_UNAVAILABLE,
                    "Payment service could not process the request. Retry with the same idempotency key.",
                    exception
            );
        }
    }

    public void validateConfiguration() {
        if (baseUrl.isBlank() || internalToken.isBlank()) {
            throw new ResponseStatusException(
                    SERVICE_UNAVAILABLE,
                    "Internal payment service configuration is incomplete."
            );
        }
    }

    public record PaymentInitiationRequest(
            UUID buyerId,
            UUID sellerId,
            BigDecimal amount,
            String paymentMethod,
            UUID paymentMethodId,
            String paymentPhoneNumber,
            String idempotencyKey
    ) {
    }

    public record PaymentInitiationResponse(
            String status,
            UUID transactionId,
            String providerReference,
            String actionUrl,
            String clientSecret
    ) {
    }
}
