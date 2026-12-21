# Design Note

## 1. Architecture and module boundaries

A modular monolith with strict layering:

- **API (`api/`)** — Thick HTTP boundary: controllers, Jakarta Bean Validation
  DTOs, `GlobalExceptionHandler` mapping `ApiException` → `ApiError`. No business
  rules here.
- **Service (`service/`)** — Business rules. `PricingService` is a pure function
  over a catalogue snapshot and offer list (no I/O, independently unit-tested).
  `OrderService`, `PaymentService`, `ReceiptService`, `OwnerOrderService` and
  `MenuService` orchestrate repositories inside explicit transaction boundaries.
- **Repository (`repository/`)** — Plain `JdbcTemplate` SQL. No ORM magic, so
  locking clauses (`FOR UPDATE`), conditional updates and unique constraints are
  visible where they matter.
- **Domain (`domain/`)** — Immutable records/enums shared by all layers.
- **Auth (`auth/`)** — One interceptor guarding `/api/v1/owner/**` with HTTP
  Basic (BCrypt hash comparison, constant-time username comparison, no
  credential logging).

## 2. Data model (Flyway `V1__schema.sql`)

- `shop_settings`, `categories`, `products` (id, category, name, price_minor,
  currency, stock, active), `combo_offers` (first/second item, bundle price,
  active).
- `orders` (id UUID, order_number, order_seq, customer_name, status, currency,
  subtotal/discount/total minor, created_at, paid_at) with a CHECK on status.
- `order_lines` — **price snapshot**: item name and unit price copied at order
  creation. Later catalogue changes never affect existing orders.
- `order_discounts` — snapshot of which offer applied, bundle count, per-bundle
  savings and total discount.
- `receipts` — immutable receipt row written in the same transaction that marks
  the order PAID.
- `payment_attempts` — audit row per payment request key.
- `idempotency_keys` — `(scope, idempotency_key)` primary key, canonical
  request hash, cached status + response body (JSON).
- `order_sequence` — single-row sequence for order numbers (row-locked).

## 3. Transaction boundaries

All writes go through `TransactionTemplate` (programmatic, one clearly visible
boundary per operation):

**Create order** (`OrderService.createOrder`), one transaction:
1. Re-read idempotency key; replay if present.
2. Validate catalogue (exists, active, stock >= requested quantity).
3. `INSERT` idempotency placeholder row (`claim`) — the unique PK arbitrates
   concurrent duplicates.
4. Price the cart with `PricingService` (pure; integer minor units only, uses
   `Math.multiplyExact/addExact` to fail loudly on overflow).
5. `SELECT ... FOR UPDATE` on `order_sequence`, increment, build `orderNumber`.
6. Insert order, lines, discounts.
7. `UPDATE` idempotency row with `201` + serialized order JSON.
All-or-nothing: a failure at any step rolls back the order, lines and the
idempotency placeholder.

**Payment** (`PaymentService.pay`), one transaction: see §6.

**Receipt** is a read-only check of order status plus a receipt row that is
guaranteed to exist only for PAID orders (written atomically with the PAID
transition).

## 4. Pricing and discount rule

- Money is `long` minor units throughout; no floating point anywhere.
- Subtotal = Σ(unit price × quantity) from the catalogue snapshot.
- For each active offer (ordered by id), `eligible = min(qtyA, qtyB)` using the
  *remaining* quantities after earlier offers; savings per bundle =
  `priceA + priceB − bundlePrice`; offers with non-positive savings are
  skipped. Eligible units are consumed from remaining quantities so **each unit
  is discounted at most once**. Total discount is clamped to the subtotal.
- Reference check: 2 cappuccino + 1 croissant → 450×2 + 350 = 1250;
  min(2,1)=1 bundle × (450+350−700)=100 → total 1150.

## 5. Idempotency key lifecycle

- **Create order** — scope `CREATE_ORDER`, key global. Fingerprint is SHA-256 of
  a canonical JSON form (trimmed customer name + items sorted by `itemId`), so
  field order and whitespace do not matter. Same key + same fingerprint → replay
  the stored 201 body verbatim. Same key + different fingerprint → `409
  IDEMPOTENCY_KEY_REUSED`.
- **Payment** — scope `PAYMENT:<orderId>`, so the same key string can be reused
  across orders but not within one order with a different outcome. Fingerprint is
  `orderId|outcome`.
- **Concurrency**: `INSERT` of the placeholder row inside the transaction means
  a racing duplicate hits the PK constraint. H2 blocks the second `INSERT` until
  the first transaction commits, so the loser then reads the committed row and
  replays it (the `DuplicateKeyException` handler retries the read briefly). If
  the winner rolled back, the loser proceeds to create.
- Records are retained indefinitely in this slice (no TTL). A production system
  would add retention and a cleanup job; the spec does not define expiry.

## 6. Payment state machine and concurrency

States: `PENDING_PAYMENT → PAID` (terminal). No refunds, no path back.

Per payment request, inside one transaction:
1. `SELECT ... FROM orders WHERE id = ? FOR UPDATE` — **serialises all payment
   attempts for that order**; all invariant checks below use the locked row.
2. If key already stored → replay (fingerprint mismatch → 409).
3. If order already `PAID`: `DECLINE` → `409 ORDER_ALREADY_PAID`; `APPROVE` →
   return 200 with the paid order, deduct nothing, record idempotency entry.
4. `DECLINE` on pending: record attempt, store `DECLINED` result, commit. No
   stock touched; order remains payable with a new key later.
5. `APPROVE` on pending:
   - Lock product rows in **sorted `itemId` order** (`FOR UPDATE`), check every
     line has `active` and `stock >= quantity`. Any shortfall → `409
     INSUFFICIENT_STOCK`, whole transaction rolls back (no partial deduction).
   - Deduct stock with conditional `UPDATE ... SET stock = stock - ? WHERE id
     = ? AND stock >= ?`; assert exactly one row updated each.
   - Conditional `UPDATE orders SET status='PAID', paid_at=? WHERE id=? AND
     status='PENDING_PAYMENT'`; assert one row.
   - Insert receipt and payment attempt row; store idempotency entry.
   - Commit.

Why this is race-safe:

- Order-row lock means two concurrent APPROVE requests for the same order
  serialise; the second sees `PAID` and takes the replay path — single
  transition, single stock deduction.
- Cross-order races on the same product serialise on the product row lock; the
  conditional update plus `CHECK (stock >= 0)` guarantee stock never goes
  negative. Sorted lock acquisition avoids AB/BA deadlocks between multi-item
  orders.
- If any step fails, everything (stock, status, receipt, attempt, idempotency
  key) rolls back atomically.

**Isolation**: H2 default READ COMMITTED. Correctness here rests on explicit
row locks plus constraints, not on snapshot isolation. On PostgreSQL the same
`SELECT ... FOR UPDATE` + conditional updates behave identically (unique index on
`(scope, idempotency_key)` and `(order_id, request_key)` remain; the
`DuplicateKeyException` race retry translates to SQLState 23505). On MySQL it is
the same with InnoDB row locks.

**From mock payments to asynchronous provider callbacks** (interview topic):
- Keep the same order row lock + state machine; the provider call becomes an
  `AWAITING_CALLBACK` intermediate state with a signed, verified webhook handler
  that is idempotent on the provider's event id (unique constraint on
  `provider_event_id`).
- Replace the synchronous transaction with: reserve/lock stock at authorisation
  time or capture time depending on business choice (typically reserve at
  authorise, capture-confirm at provider success), and a reconciliation job for
  timeouts (authorise → timeout → release reservation, order back to payable or
  cancelled).
- Outbox pattern for reliable status notifications; idempotency table becomes
  the guard against duplicate webhook deliveries.

## 7. Order queue ordering

`GET /api/v1/owner/orders` returns `status = 'PAID'` orders ordered by
`paid_at ASC, order_number ASC`. `order_number` is the contract-mandated stable
tie-breaker; because numbers are allocated from a row-locked monotonic
sequence, `order_number ASC` is also creation order, which is deterministic even
when two orders share an identical `paidAt` (tests force this case). The composite
index `idx_orders_paid_at (status, paid_at, order_number)` covers both the filter
and the sort.

## 8. Error mapping

| Situation | HTTP | Code |
|---|---|---|
| Bean validation failure (blank name, qty out of 1..20, empty items) | 422 | `VALIDATION_ERROR` |
| Unknown item | 422 | `UNKNOWN_ITEM` |
| Inactive item | 422 | `ITEM_UNAVAILABLE` |
| Duplicate `itemId` in one order | 422 | `DUPLICATE_ITEM` |
| Missing `Idempotency-Key` header | 400 | `MISSING_IDEMPOTENCY_KEY` |
| Other missing header / query parameter | 400 | `MISSING_HEADER` / `MISSING_PARAMETER` |
| Key length not 8..128 | 400 | `INVALID_IDEMPOTENCY_KEY` |
| Malformed JSON / unknown enum / non-integer quantity | 400 | `MALFORMED_REQUEST` |
| Malformed order id | 400 | `INVALID_ORDER_ID` |
| Unsupported `status` filter | 400 | `UNSUPPORTED_ORDER_STATUS` |
| Unknown order (or receipt of unknown order) | 404 | `ORDER_NOT_FOUND` |
| Receipt for unpaid order | 409 | `ORDER_NOT_PAID` |
| Insufficient stock (at create or approve) | 409 | `INSUFFICIENT_STOCK` |
| Same key, different payload | 409 | `IDEMPOTENCY_KEY_REUSED` |
| Decline on PAID order | 409 | `ORDER_ALREADY_PAID` |
| Owner endpoint without valid credentials | 401 | `UNAUTHORIZED` (+ `WWW-Authenticate`) |
| Unknown route | 404 | `NOT_FOUND` |
| Wrong HTTP method / media type / Accept | 405 / 415 / 406 | `METHOD_NOT_ALLOWED` / `UNSUPPORTED_MEDIA_TYPE` / `NOT_ACCEPTABLE` |
| Concurrent same-key request lost a race without a stored winner | 409 | `IDEMPOTENCY_KEY_IN_PROGRESS` |
| Unexpected server error | 500 | `INTERNAL_ERROR` |

The three errors the reference fixtures define exactly — `INSUFFICIENT_STOCK`,
`ORDER_NOT_PAID`, `IDEMPOTENCY_KEY_REUSED` — return bodies with only `code` and
`message`, matching the fixture byte-for-byte in shape. Other errors may add
an optional `details` object (allowed by the contract schema) with field-level
hints, e.g. validation field errors or `itemId` for an unknown item.

## 9. Security notes

- Owner credentials: username and BCrypt hash only in configuration
  (`coffee-shop.owner.username` / `password-hash`); compare via
  `BCryptPasswordEncoder.matches` and `MessageDigest.isEqual` for the username.
  Nothing about the credentials is logged; the interceptor never sees the raw
  password in logs or exceptions.
- Demo shortcut explicitly stated: HTTP Basic over plain HTTP on localhost, with
  a documented demo password. Real deployment requires TLS and credential
  management.
- Customer endpoints never expose owner-only data or operations.

## 10. Assumptions and limitations

- Stock is checked at order creation (`409` if quantity exceeds current stock)
  but not reserved; the authoritative check and decrement happen at APPROVE.
- Order numbers start at `C-1001` and are never reused. Sequence is persisted,
  so restarts continue the sequence.
- `createdAt`/`paidAt` are UTC instants truncated to milliseconds; ties in
  `paidAt` are resolved by `orderNumber`.
- H2 file mode is the embedded transactional store for local runs;
  `docker-compose.yml` persists it in a named volume. Migrations are Flyway SQL,
  portable to PostgreSQL with minimal changes (`CLOB` → `TEXT`, `TIMESTAMP WITH
  TIME ZONE` supported).
- Not implemented (out of scope): customer/owner UIs, menu/category CRUD,
  promotion admin, daily report, real payment gateway, tax, multi-store, event
  bus, microservices, audit log beyond `payment_attempts`.
- Idempotency keys have no expiry/cleanup; payment idempotency scope is per
  order; creation idempotency scope is global.
