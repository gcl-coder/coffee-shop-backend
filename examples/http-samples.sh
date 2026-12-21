#!/usr/bin/env bash
# End-to-end walkthrough of the Coffee Shop Order & Checkout API.
# Prerequisites: the service is running on http://localhost:8080, plus curl and python3.
set -euo pipefail

BASE="${BASE_URL:-http://localhost:8080}"
OWNER="${OWNER_CREDENTIALS:-owner:coffee123}"
SUFFIX="$(date +%s)"

json() { python3 -c "import json,sys; d=json.load(sys.stdin); print(eval(sys.argv[1], {'d': d}))" "$1"; }

echo "== 1. Health =="
curl -sf "$BASE/actuator/health" && echo

echo "== 2. Menu =="
curl -sf "$BASE/api/v1/menu" | python3 -m json.tool

echo "== 3. Create order (reference cart: 2 cappuccino + 1 croissant) =="
CREATE_BODY='{"customerName":"Alex","items":[{"itemId":"cappuccino","quantity":2},{"itemId":"croissant","quantity":1}]}'
CREATE_RESPONSE="$(curl -sf -X POST "$BASE/api/v1/orders" \
  -H 'Content-Type: application/json' \
  -H "Idempotency-Key: sample-create-$SUFFIX" \
  -d "$CREATE_BODY")"
echo "$CREATE_RESPONSE" | python3 -m json.tool
ORDER_ID="$(printf '%s' "$CREATE_RESPONSE" | json "d['id']")"
echo "ORDER_ID=$ORDER_ID"

echo "== 4. Replay same create (same key, same body) -> identical 201 =="
curl -s -o /dev/null -w "HTTP %{http_code}\n" -X POST "$BASE/api/v1/orders" \
  -H 'Content-Type: application/json' \
  -H "Idempotency-Key: sample-create-$SUFFIX" \
  -d "$CREATE_BODY"

echo "== 5. Same key, different body -> 409 IDEMPOTENCY_KEY_REUSED =="
curl -s -w "\nHTTP %{http_code}\n" -X POST "$BASE/api/v1/orders" \
  -H 'Content-Type: application/json' \
  -H "Idempotency-Key: sample-create-$SUFFIX" \
  -d '{"customerName":"Alex","items":[{"itemId":"cookie","quantity":1}]}'

echo "== 6. Get order =="
curl -sf "$BASE/api/v1/orders/$ORDER_ID" | python3 -m json.tool

echo "== 7. Receipt before payment -> 409 ORDER_NOT_PAID =="
curl -s -w "\nHTTP %{http_code}\n" "$BASE/api/v1/orders/$ORDER_ID/receipt"

echo "== 8. Declined payment -> order stays PENDING_PAYMENT =="
curl -sf -X POST "$BASE/api/v1/orders/$ORDER_ID/payments/mock" \
  -H 'Content-Type: application/json' \
  -H "Idempotency-Key: sample-pay-decline-$SUFFIX" \
  -d '{"outcome":"DECLINE"}' | python3 -m json.tool

echo "== 9. Approved payment -> PAID, stock decremented once =="
curl -sf -X POST "$BASE/api/v1/orders/$ORDER_ID/payments/mock" \
  -H 'Content-Type: application/json' \
  -H "Idempotency-Key: sample-pay-approve-$SUFFIX" \
  -d '{"outcome":"APPROVE"}' | python3 -m json.tool

echo "== 10. Retry approval with a new key -> harmless replay =="
curl -sf -X POST "$BASE/api/v1/orders/$ORDER_ID/payments/mock" \
  -H 'Content-Type: application/json' \
  -H "Idempotency-Key: sample-pay-approve-retry-$SUFFIX" \
  -d '{"outcome":"APPROVE"}' | python3 -m json.tool

echo "== 11. Receipt after payment =="
curl -sf "$BASE/api/v1/orders/$ORDER_ID/receipt" | python3 -m json.tool

echo "== 12. Menu again (stock should be cappuccino 8, croissant 7) =="
curl -sf "$BASE/api/v1/menu" | python3 -c "import json,sys; d=json.load(sys.stdin); print([(i['id'], i['availableStock']) for i in d['items']])"

echo "== 13. Owner queue without credentials -> 401 =="
curl -s -i "$BASE/api/v1/owner/orders" | head -n 5

echo "== 14. Owner paid queue with credentials =="
curl -sf -u "$OWNER" "$BASE/api/v1/owner/orders" | python3 -m json.tool

echo "== 15. Invalid input examples =="
curl -s -w "\nHTTP %{http_code}\n" -X POST "$BASE/api/v1/orders" \
  -H 'Content-Type: application/json' -H "Idempotency-Key: sample-invalid-$SUFFIX" \
  -d '{"customerName":"Alex","items":[{"itemId":"cappuccino","quantity":0}]}'
curl -s -w "\nHTTP %{http_code}\n" -X POST "$BASE/api/v1/orders" \
  -H 'Content-Type: application/json' -H "Idempotency-Key: sample-unknown-$SUFFIX" \
  -d '{"customerName":"Alex","items":[{"itemId":"unicorn","quantity":1}]}'
curl -s -w "\nHTTP %{http_code}\n" -X POST "$BASE/api/v1/orders" \
  -H 'Content-Type: application/json' \
  -d '{"customerName":"Alex","items":[{"itemId":"cookie","quantity":1}]}'
