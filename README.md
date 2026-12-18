# NovaMarket Order Service

![Java 17](https://img.shields.io/badge/Java-17-ED8B00?logo=openjdk&logoColor=white) ![Spring Boot 4](https://img.shields.io/badge/Spring-Boot-4-6DB33F?logo=springboot&logoColor=white) ![PostgreSQL](https://img.shields.io/badge/PostgreSQL-4169E1?logo=postgresql&logoColor=white) ![Flyway](https://img.shields.io/badge/Flyway-CC0200?logo=flyway&logoColor=white) ![RabbitMQ](https://img.shields.io/badge/RabbitMQ-FF6600?logo=rabbitmq&logoColor=white) ![gRPC](https://img.shields.io/badge/gRPC-244C5A?logo=grpc&logoColor=white)

Order and checkout domain service. Built with Java 17, Spring Boot 4.1.1, Spring MVC, Spring Data JPA, PostgreSQL, Flyway, RabbitMQ, and gRPC clients.

## Responsibilities

- Create and retrieve buyer orders.
- Seller-scoped order listing and order status management.
- Administrator order lookup and status operations.
- Checkout cart contents into seller-specific orders.
- Snapshot product information at checkout and check product stock.
- Idempotent checkout retries using an optional `Idempotency-Key`.
- Internal delivery registration and buyer-details gRPC integration.

## Current checkout constraints

- Cash on delivery is the currently supported checkout method.
- Electronic checkout is deliberately rejected until an authenticated payment contract is integrated end-to-end with the Payment service.
- Product gRPC currently reads stock but does not reserve/decrement it; concurrent checkouts can therefore oversell.
- Delivery registration currently requires `newAddress`; saved-address lookup and delivery-fee calculation need cross-service contracts. The current delivery fee is zero.

## API

The HTTP context path is `/api`. The service provides buyer checkout/order reads, seller order reads/status updates, and admin order operations. Exact methods and DTOs are defined under `src/main/java/org/example/nova_order_service/controller`.

## Requirements

- Java 17+
- Maven 3.9+
- PostgreSQL
- RabbitMQ
- Network access to the Product gRPC service and configured internal service endpoints

## Local setup

Create a local environment from `.env.example`, configure the required variables, then run:

```bash
./mvnw spring-boot:run
```

On Windows:

```bat
mvnw.cmd spring-boot:run
```

Build and test:

```bash
./mvnw clean verify
```

Default HTTP port: `3005`.

## Configuration

Configure `DB_URL`, `DB_USERNAME`, `DB_PASSWORD`, RabbitMQ host/port/credentials, Product gRPC host/port, Payment and Delivery service URLs, and a high-entropy `INTERNAL_SERVICE_TOKEN`. Production gRPC TLS certificate/key paths are configurable for the buyer-details server.

## Database

Flyway migrations are under `src/main/resources/db/migration`. Hibernate uses schema validation; do not rely on automatic schema creation.

## Security

The service is intended to be private behind the API Gateway. It trusts identity headers only from the trusted gateway boundary; internal routes require the shared service token. Do not expose service ports publicly.

## CI

GitHub Actions runs Maven verification and tests. Use Java 17 and keep database/test configuration isolated from production.

## Shared gRPC contracts

- The `.proto` files in `proto/` are synchronized from canonical `nova_grpc/proto` (version `0.6.1`); do not diverge from the shared contract.
- Verify with `./mvnw -q test`.
