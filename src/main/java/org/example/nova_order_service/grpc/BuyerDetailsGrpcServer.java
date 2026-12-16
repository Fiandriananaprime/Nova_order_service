package org.example.nova_order_service.grpc;

import io.grpc.Server;
import io.grpc.ServerBuilder;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;

@Component
public class BuyerDetailsGrpcServer {
    private final Server server;

    public BuyerDetailsGrpcServer(
            BuyerDetailsGrpcService service,
            @Value("${buyer-details.grpc.port:9094}") int port
    ) {
        this.server = ServerBuilder.forPort(port)
                .addService(service)
                .build();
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
