package org.example.nova_order_service.grpc;

import io.grpc.Metadata;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.Status;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

public final class InternalServiceAuthInterceptor implements ServerInterceptor {
    private static final Metadata.Key<String> TOKEN_HEADER = Metadata.Key.of(
            "x-internal-service-token",
            Metadata.ASCII_STRING_MARSHALLER
    );

    private final byte[] expectedToken;

    public InternalServiceAuthInterceptor(String expectedToken) {
        if (expectedToken == null || expectedToken.length() < 32) {
            throw new IllegalArgumentException("Internal service token must contain at least 32 characters");
        }
        this.expectedToken = expectedToken.getBytes(StandardCharsets.UTF_8);
    }

    @Override
    public <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(
            ServerCall<ReqT, RespT> call,
            Metadata headers,
            ServerCallHandler<ReqT, RespT> next
    ) {
        String supplied = headers.get(TOKEN_HEADER);
        byte[] suppliedBytes = supplied == null
                ? new byte[0]
                : supplied.getBytes(StandardCharsets.UTF_8);

        if (!MessageDigest.isEqual(expectedToken, suppliedBytes)) {
            call.close(
                    Status.UNAUTHENTICATED.withDescription("Internal service authentication required"),
                    new Metadata()
            );
            return new ServerCall.Listener<>() {};
        }

        return next.startCall(call, headers);
    }
}
