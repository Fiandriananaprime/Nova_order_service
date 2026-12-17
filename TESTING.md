# TESTING — Nova_order_service

## Stack and scope
- Java 17 / Spring Boot 4 / Maven, JUnit 5, Mockito, Spring MockMvc test utilities, H2 for tests.
- Tests cover cart operations, order validation/role boundaries, status transition policy, order controller delegation/checkout status mapping, internal delivery/payment callbacks, gateway service auth filter, and existing gRPC interceptor/application tests.
- Verified on 2026-12-16: `mvn test` -> **30 tests, 0 failures, 0 errors, 0 skipped**.

## Commands
```bash
mvn test
mvn -Dtest=CartServiceTest test
mvn -Dtest=OrderServiceValidationTest test
```

## Test inventory
| File | Coverage |
| --- | --- |
| `service/CartServiceTest.java` (new) | Empty/missing cart; product hydration/subtotal; add new/existing item; publisher event only for new item; insufficient stock; optional pricing nulls; update qty errors/success; delete cart/item and missing buyer/item cases. |
| `service/OrderServiceValidationTest.java` (new) | Buyer role enforcement, checkout request validation (address, coordinates, notes, payment method details), scoped query role/pagination/validation, admin update/callback input validation. |
| `controller/OrderControllersTest.java` (new) | CartController delegation/204s; CheckoutController checkout status 201 vs 402 and buyer/seller/admin delegation; internal callback token boundary and service delegation. |
| `controller/DeliveryCallbackControllerTest.java` (new) | Internal delivery callback token configured/missing/wrong/valid behavior. |
| `security/GatewayServiceAuthFilterTest.java` (new) | Health exemptions, short token 503, missing/wrong token 401, valid token pass-through. |
| `service/OrderStatusTransitionPolicyTest.java` (existing) | Forward/idempotent/terminal order transitions; electronic checkout requires saved payment method. |
| `controller/InternalPaymentControllerTest.java` (existing) | Internal payment callback token enforcement. |
| `grpc/InternalServiceAuthInterceptorTest.java` (existing) | gRPC internal auth interceptor. |
| `NovaOrderServiceApplicationTests.java` (existing) | Spring context smoke test. |

## Endpoint map covered
- Cart: `GET|DELETE /cart`, `POST /cart/items`, `PATCH|DELETE /cart/items/:productId`.
- Buyer: `POST /checkout`, `GET /orders`, `GET|PATCH /orders/:id`.
- Seller: `GET /seller/orders`, `GET|PATCH /seller/orders/:id`.
- Admin: `GET /admin/orders`, `GET /admin/stores/:storeId/orders`, `GET|PATCH /admin/orders/:id`.
- Internal callbacks: `POST /internal/payments/status`, `POST /internal/delivery/status`.
- Auth filter protects all non-health paths with `x-internal-service-token`.

## Mocks and isolation
- Service/controller unit tests mock repositories, gRPC/payment/delivery clients, JdbcTemplate, and transaction manager; no external service or database is needed.
- Integration smoke tests use the existing Spring Boot H2 test profile.
- Local `mvn test` uses H2; no production secrets.

## Known gaps and limitations
- `OrderService.checkout` happy-path persistence is not executed against PostgreSQL/H2 in unit tests; transaction/DB SQL flows rely on validation tests and existing policy tests.
- No live gRPC product service, payment service, delivery service, or RabbitMQ broker is contacted.
- HTTP endpoint tests are direct controller calls plus MockMvc-supporting filter tests, not full MockMvc mappings for every route.
- Payment/delivery cross-service callbacks are tested through controller/service boundaries and clients in sibling repos.

## Coverage method
- Maven Surefire reports are under `target/surefire-reports`. No JaCoCo plugin is configured yet.
