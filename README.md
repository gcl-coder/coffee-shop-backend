# Coffee Shop Backend — Order & Checkout API

Senior Backend Engineer take-home assignment: a production-minded vertical
slice of a modular monolithic coffee-shop backend using **Java 17 + Spring Boot
3.5**, **plain JDBC over an embedded transactional H2 database** (file mode),
and **Flyway** migrations.

## Requirements

- Java 17+
- Maven 3.9+
- Docker (optional, for `docker compose up --build`)

## Quick start

```bash
# 1. Run the test suite
mvn test

# 2. Start the API on http://localhost:8080
mvn spring-boot:run
#    or build a jar and run it:
mvn -q -DskipTests package && java -jar target/coffee-shop-backend-1.0.0.jar
```

With Docker (alternative single command):

```bash
docker compose up --build
```

The database is created under `./data/` (or the mounted volume in Docker) on
first start and seeded by Flyway migration `V2__seed_data.sql`. To start from a
clean state, stop the app and delete `./data` (or `docker compose down -v`).

Health check: `GET http://localhost:8080/actuator/health` → `{"status":"UP"}`.

### Seed data

| Entity | Value |
|---|---|
| Currency | USD |
| Categories | `beverages` (Beverages), `bakery` (Bakery) |
| Products | `cappuccino` 450 / stock 10, `croissant` 350 / stock 8, `cookie` 250 / stock 12 |
| 1+1 offer | `coffee-pastry`: cappuccino + croissant bundle 700 (100 saved per eligible pair) |
| Reference cart | 2 cappuccinos + 1 croissant → subtotal 1,250, discount 100, total 1,150 |

### Demo owner credentials (local only)

- Username: `owner`
- Password: `coffee123`

The password is stored only as a BCrypt hash in configuration
(`coffee-shop.owner.password-hash`, default in `application.yml`, mirrored in
`docker-compose.yml`). It is never stored or logged in plaintext.

## API

Contract: [`docs/openapi.yaml`](docs/openapi.yaml) (compatible implementation of
the supplied `openapi-draft.yaml`).

| Method & path | Purpose |
|---|---|
| `GET /api/v1/menu` | Categories, items with prices/stock/availability, active 1+1 offers |
| `POST /api/v1/orders` | Create order; server-side price snapshot; requires `Idempotency-Key` |
| `GET /api/v1/orders/{orderId}` | Order status, price breakdown, `paidAt` |
| `POST /api/v1/orders/{orderId}/payments/mock` | Body `{"outcome":"APPROVE"|"DECLINE"}`; requires `Idempotency-Key` |
| `GET /api/v1/orders/{orderId}/receipt` | Receipt for `PAID` orders only (`409 ORDER_NOT_PAID` otherwise) |
| `GET /api/v1/owner/orders?status=PAID` | HTTP Basic authenticated; paid orders ascending by `paidAt`, then `orderNumber` |

Errors always have the shape `{"code": "...", "message": "..."}` with stable
machine-readable codes. Errors not covered by the reference fixtures may add an
optional `details` object with field-level information; the three fixture-defined
errors (`INSUFFICIENT_STOCK`, `ORDER_NOT_PAID`, `IDEMPOTENCY_KEY_REUSED`) match the
fixture bodies exactly (code + message only). See `docs/openapi.yaml` →
`ApiError.code` for the full list.

## Sample HTTP requests

A runnable walkthrough using the reference cart lives in
[`examples/http-samples.sh`](examples/http-samples.sh) (`bash examples/http-samples.sh`,
requires `curl` and `python3`). [`examples/verify-fixtures.py`](examples/verify-fixtures.py)
compares the running service against `docs/reference_fixtures.json` (or the
original `../reference_fixtures.json` from the assignment package) field by
field (run against a freshly seeded instance). Short version:

```bash
# Menu
curl -s http://localhost:8080/api/v1/menu

# Create order (reference cart: 2 cappuccinos + 1 croissant)
curl -s -X POST http://localhost:8080/api/v1/orders \
  -H 'Content-Type: application/json' \
  -H 'Idempotency-Key: demo-create-order-0001' \
  -d '{"customerName":"Alex","items":[{"itemId":"cappuccino","quantity":2},{"itemId":"croissant","quantity":1}]}'
# => 201, subtotalMinor 1250, discountMinor 100, totalMinor 1150, status PENDING_PAYMENT
# Copy the returned "id" into ORDER_ID below.

# Pay (decline first, then approve with a new key)
curl -s -X POST "http://localhost:8080/api/v1/orders/$ORDER_ID/payments/mock" \
  -H 'Content-Type: application/json' -H 'Idempotency-Key: demo-pay-decline-0001' \
  -d '{"outcome":"DECLINE"}'
curl -s -X POST "http://localhost:8080/api/v1/orders/$ORDER_ID/payments/mock" \
  -H 'Content-Type: application/json' -H 'Idempotency-Key: demo-pay-approve-0001' \
  -d '{"outcome":"APPROVE"}'
# => 200, outcome APPROVED, order.status PAID, paidAt set; stock cappuccino 10->8, croissant 8->7

# Receipt (only after PAID)
curl -s "http://localhost:8080/api/v1/orders/$ORDER_ID/receipt"

# Owner paid queue (demo credentials)
curl -s -u owner:coffee123 http://localhost:8080/api/v1/owner/orders
curl -s -i http://localhost:8080/api/v1/owner/orders   # => 401 + WWW-Authenticate
```

## Tests

`mvn test` runs 40 tests:

- `PricingServiceTest` (6): reference cart 1250−100=1150; multi-bundle
  discounts (`min(qtyA, qtyB)`); each unit discounted at most once; no
  discount without a partner; unprofitable offers ignored.
- `ApiIntegrationTest` (25): menu seed; responses match the reference fixtures
  field by field; price snapshot survives later catalogue changes; invalid
  quantity/item/blank name/missing header/empty items/duplicate lines/81-char
  name rejected with 4xx and no order persisted; 80-char name accepted;
  non-JSON content type → 415; non-integer quantity → 400; out-of-stock item
  shows `available=false` and cannot be ordered; duplicate create replays
  original response (including reordered items + name whitespace via canonical
  fingerprint); same key + different payload → 409 and original order
  unchanged; declined payment is non-destructive, replayable with the same key
  and retryable with a new key; approved payment retried with same and
  different keys deducts stock once and creates one receipt; declining a PAID
  order → 409; insufficient stock at approval is atomic (no partial deduction
  across lines); a deactivated item blocks approval without side effects and
  the same key can retry after reactivation; payment validation (missing
  outcome/empty body); owner endpoint rejects missing/wrong credentials and
  returns paid orders in deterministic order (including a forced `paidAt` tie);
  malformed JSON, unknown outcome and unknown route rejected.
- `ConcurrencyIntegrationTest` (9): 8 concurrent identical creates persist one
  order with identical responses and a single consumed sequence number;
  concurrent same-key/different-payload yields one 201 and the rest 409; last
  -item race: 8 orders each buying the final cappuccino → exactly one approved,
  stock 0, one receipt; 6 orders of 2 items against stock 5 → exactly two
  approved, stock 1, never negative; 8 concurrent payment retries with the same
  key deduct stock once; 10 concurrent creates get distinct order numbers
  C-1001..C-1010; 8 concurrent approvals with *different* keys deduct stock
  once; concurrent APPROVE/DECLINE never leaves inconsistent state (PAID +
  one deduction + one receipt); mixed cart orderings approve concurrently
  without deadlock (products locked in sorted itemId order).

## Project layout

```
src/main/java/com/coffeeshop
├── api/            HTTP layer: controllers, request DTOs
│   ├── dto/
│   └── error/      ApiError, ApiException, GlobalExceptionHandler
├── auth/           OwnerAuthInterceptor (HTTP Basic + BCrypt, never logs credentials)
├── config/         properties, Clock, TransactionTemplate, WebMvc wiring, PasswordEncoder
├── domain/         pure business records/enums (Order, OrderLine, Receipt, ...)
├── repository/     JDBC data access (orders, menu, receipts, idempotency, payments)
└── service/        business rules: PricingService, OrderService, PaymentService,
                    ReceiptService, OwnerOrderService, MenuService, IdempotencyService

src/main/resources
├── application.yml
└── db/migration
    ├── V1__schema.sql       tables, constraints, indexes
    └── V2__seed_data.sql    currency, categories, products, offer, order sequence

docs/openapi.yaml            final OpenAPI contract
docs/DESIGN.md               design note: transaction boundary, snapshot, idempotency, concurrency
examples/http-samples.sh     end-to-end curl walkthrough
```

## Assumptions and limitations

- **Scope** is strictly the six required endpoints. Customer/owner UIs, menu
  CRUD, promotion admin, daily reports, real payment gateways, tax, multi-store,
  event bus and microservices are intentionally out of scope.
- **Orders do not reserve stock.** Stock is only checked and decremented at
  `APPROVE`, per the specification. Creation rejects a quantity that exceeds
  current stock (`409 INSUFFICIENT_STOCK`), but two pending orders can both pass
  creation and only one may later be approved.
- **Order numbers** are `C-<sequence>` starting at 1001, allocated under a row
  lock on `order_sequence` inside the create transaction.
- **Timestamps** are UTC ISO-8601 (`Instant`, millisecond precision).
- **Payment retry semantics** (left open by the draft contract) are pinned in
  `docs/openapi.yaml`: same key + same outcome replays; a new key with
  `APPROVE` after `PAID` returns 200 with the already-paid order and touches
  nothing; `DECLINE` on a paid order returns `409 ORDER_ALREADY_PAID`; the order
  never regresses from `PAID`.
- **Idempotency keys** are scoped: creation keys are global, payment keys are
  scoped per order, so the same key string may be used for different orders.
  Records are kept indefinitely (no TTL/cleanup job) — acceptable for the
  assessment; production would add retention.
- **Owner auth** is demo HTTP Basic over plain local HTTP; real deployments
  require TLS, credential rotation and ideally a different scheme.
- **H2 (file mode)** is the embedded transactional store. It provides row
  locking (`SELECT ... FOR UPDATE`) and unique constraints; the design note
  explains the concurrency reasoning and what changes for PostgreSQL/MySQL.
- Concurrency tests use Spring's `MockMvc` with a real thread pool over the
  same JVM and H2 instance; they exercise genuine database locking, not
  in-memory mocks.

## Third-party dependencies

- Spring Boot 3.5.3 (Web, JDBC, Validation, Actuator, Test)
- Flyway (schema migrations) and H2 2.x (embedded database, runtime)
- `spring-security-crypto` (BCrypt password hashing only; the rest of Spring
  Security is not used)
- Jackson (JSON), JUnit 5, AssertJ, Hamcrest (tests)

## AI assistance disclosure

This implementation was produced with AI assistance (an AI coding assistant
drove code generation, test authoring and documentation drafting). The
candidate is responsible for reviewing, understanding and being able to explain
every part of the submission, and should be ready to discuss the design note.
