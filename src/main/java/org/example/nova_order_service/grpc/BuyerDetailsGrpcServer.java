package org.example.nova_order_service.grpc;

import io.grpc.Server;
import io.grpc.ServerBuilder;
import io.grpc.ServerInterceptors;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

import java.io.File;
import java.io.IOException;

@Component
public class BuyerDetailsGrpcServer {
    private final Server server;

    public BuyerDetailsGrpcServer(
            BuyerDetailsGrpcService service,
            Environment environment,
            @Value("${buyer-details.grpc.port:9094}") int port,
            @Value("${buyer-details.grpc.tls-cert:}") String tlsCertificate,
            @Value("${buyer-details.grpc.tls-key:}") String tlsPrivateKey,
            @Value("${internal.service.token:}") String internalToken
    ) {
        if (internalToken == null || internalToken.length() < 32) {
            throw new IllegalStateException("INTERNAL_SERVICE_TOKEN must contain at least 32 characters");
        }

        ServerBuilder<?> builder = ServerBuilder.forPort(port)
                .addService(ServerInterceptors.intercept(
                        service,
                        new InternalServiceAuthInterceptor(internalToken)
                ));

        boolean production = environment.acceptsProfiles(Profiles.of("prod"))
                || "production".equalsIgnoreCase(environment.getProperty("NODE_ENV", ""));
        if (production) {
            if (tlsCertificate == null || tlsCertificate.isBlank()
                    || tlsPrivateKey == null || tlsPrivateKey.isBlank()) {
                throw new IllegalStateException(
                        "BUYER_DETAILS_GRPC_TLS_CERT and BUYER_DETAILS_GRPC_TLS_KEY are required in production"
                );
            }
            builder.useTransportSecurity(new File(tlsCertificate), new File(tlsPrivateKey));
        }

        this.server = builder.build();
    }

    @jakarta.annotation.PostConstruct
    public void start() throws IOException {
        server.start();
    }

    @PreDestroy
    public void stop() {
        server.shutdown();
    }
}
