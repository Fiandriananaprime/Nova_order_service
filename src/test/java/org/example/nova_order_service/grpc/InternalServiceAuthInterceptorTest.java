package org.example.nova_order_service.grpc;

import io.grpc.Metadata;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.Status;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class InternalServiceAuthInterceptorTest {
    private static final String TOKEN = "test-internal-service-token-with-more-than-32-characters";

    @Test
    void rejectsRequestsWithoutInternalToken() {
        InternalServiceAuthInterceptor interceptor = new InternalServiceAuthInterceptor(TOKEN);
        @SuppressWarnings("unchecked")
        ServerCall<String, String> call = mock(ServerCall.class);
        @SuppressWarnings("unchecked")
        ServerCallHandler<String, String> next = mock(ServerCallHandler.class);

        interceptor.interceptCall(call, new Metadata(), next);

        verify(call).close(
                argThat(status -> status.getCode() == Status.Code.UNAUTHENTICATED
                        && "Internal service authentication required".equals(status.getDescription())),
                any(Metadata.class)
        );
        verifyNoInteractions(next);
    }

    @Test
    void acceptsRequestsWithMatchingInternalToken() {
        InternalServiceAuthInterceptor interceptor = new InternalServiceAuthInterceptor(TOKEN);
        @SuppressWarnings("unchecked")
        ServerCall<String, String> call = mock(ServerCall.class);
        @SuppressWarnings("unchecked")
        ServerCallHandler<String, String> next = mock(ServerCallHandler.class);
        @SuppressWarnings("unchecked")
        ServerCall.Listener<String> listener = mock(ServerCall.Listener.class);
        Metadata headers = new Metadata();
        Metadata.Key<String> tokenHeader = Metadata.Key.of("x-internal-service-token", Metadata.ASCII_STRING_MARSHALLER);
        headers.put(tokenHeader, TOKEN);
        when(next.startCall(call, headers)).thenReturn(listener);

        ServerCall.Listener<String> result = interceptor.interceptCall(call, headers, next);

        org.junit.jupiter.api.Assertions.assertSame(listener, result);
        verify(next).startCall(call, headers);
        verify(call, never()).close(any(Status.class), any(Metadata.class));
    }

    @Test
    void rejectsWeakConfiguredTokens() {
        assertThrows(IllegalArgumentException.class, () -> new InternalServiceAuthInterceptor("short"));
    }
}
