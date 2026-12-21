#!/usr/bin/env python3
"""Verifies the running API against ../reference_fixtures.json field by field.

Requires a freshly seeded database (menu stock 10/8/12) — run against a new
service instance or after resetting the H2 data directory.

Usage: python3 examples/verify-fixtures.py [key-prefix]
Exit code 0 = all checks passed.
"""
import base64
import json
import os
import sys
import urllib.error
import urllib.request

BASE = "http://localhost:8080"
PROJECT_DIR = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


def _fixtures_path():
    candidates = [
        os.path.join(PROJECT_DIR, "..", "reference_fixtures.json"),
        os.path.join(PROJECT_DIR, "docs", "reference_fixtures.json"),
    ]
    for candidate in candidates:
        if os.path.exists(candidate):
            return candidate
    raise FileNotFoundError("reference_fixtures.json not found in " + " or ".join(candidates))


FIXTURES = json.load(open(_fixtures_path()))
PREFIX = sys.argv[1] if len(sys.argv) > 1 else "fixture"


def call(method, path, body=None, headers=None):
    request = urllib.request.Request(BASE + path, method=method)
    data = None
    if body is not None:
        request.add_header("Content-Type", "application/json")
        data = json.dumps(body).encode()
    for name, value in (headers or {}).items():
        request.add_header(name, value)
    try:
        with urllib.request.urlopen(request, data) as response:
            return response.status, json.loads(response.read().decode()), {
                k.lower(): v for k, v in response.headers.items()
            }
    except urllib.error.HTTPError as error:
        return error.code, json.loads(error.read().decode()), {
            k.lower(): v for k, v in error.headers.items()
        }


failures = []


def check(name, condition, detail=None):
    print(("PASS " if condition else "FAIL ") + name + ("" if condition else " -> " + repr(detail)))
    if not condition:
        failures.append(name)


# 1. Menu matches the fixture exactly (values, not just shape).
status, menu, _ = call("GET", "/api/v1/menu")
check("menu equals fixture", status == 200 and menu == FIXTURES["menu"], menu)

# 2. Create order with the fixture request body.
status, order, _ = call(
    "POST", "/api/v1/orders", FIXTURES["createOrderRequest"],
    {"Idempotency-Key": PREFIX + "-create-0001"})
pending = dict(FIXTURES["orderPending"])
pending["id"] = order["id"]
pending["createdAt"] = order["createdAt"]
check("create 201 + matches orderPending", status == 201 and order == pending, order)

# 3. Decline keeps the order pending and matches paymentDeclined.
status, declined, _ = call(
    "POST", f"/api/v1/orders/{order['id']}/payments/mock",
    {"outcome": "DECLINE"}, {"Idempotency-Key": PREFIX + "-decline-0001"})
expected = dict(FIXTURES["paymentDeclined"])
expected["order"] = pending
check("decline matches paymentDeclined", status == 200 and declined == expected, declined)

# 4. Receipt while unpaid returns the exact fixture error body.
status, error, _ = call("GET", f"/api/v1/orders/{order['id']}/receipt")
check("unpaid receipt exact error", status == 409
      and error == FIXTURES["errors"]["unpaidReceipt"], (status, error))

# 5. Approve matches paymentApproved; paidAt is set.
status, approved, _ = call(
    "POST", f"/api/v1/orders/{order['id']}/payments/mock",
    {"outcome": "APPROVE"}, {"Idempotency-Key": PREFIX + "-approve-0001"})
paid = dict(FIXTURES["paymentApproved"])
paid["order"] = dict(pending)
paid["order"]["status"] = "PAID"
paid["order"]["paidAt"] = approved["order"]["paidAt"]
check("approve matches paymentApproved", status == 200 and approved == paid, approved)
check("paidAt is an ISO-8601 string", isinstance(approved["order"].get("paidAt"), str))

# 6. Receipt after payment matches the fixture.
status, receipt, _ = call("GET", f"/api/v1/orders/{order['id']}/receipt")
expected_receipt = dict(FIXTURES["receipt"])
expected_receipt["paidAt"] = approved["order"]["paidAt"]
check("receipt matches fixture", status == 200 and receipt == expected_receipt, receipt)

# 7. Owner queue matches the fixture with Basic auth.
auth = "Basic " + base64.b64encode(b"owner:coffee123").decode()
status, queue, _ = call("GET", "/api/v1/owner/orders", headers={"Authorization": auth})
expected_queue = dict(FIXTURES["ownerPaidQueue"])
expected_queue["orders"] = [paid["order"]]
check("owner queue matches fixture", status == 200 and queue == expected_queue,
      (status, queue))

# 8. Owner endpoint without credentials: 401 + WWW-Authenticate challenge.
status, error, headers = call("GET", "/api/v1/owner/orders")
check("owner 401 + Basic challenge", status == 401
      and error.get("code") == "UNAUTHORIZED"
      and headers.get("www-authenticate", "").startswith("Basic"),
      (status, error, headers.get("www-authenticate")))

# 9. Insufficient stock error matches the fixture body exactly.
status, error, _ = call(
    "POST", "/api/v1/orders",
    {"customerName": "Alex", "items": [{"itemId": "cookie", "quantity": 20}]},
    {"Idempotency-Key": PREFIX + "-overstock-0001"})
check("insufficient stock exact error", status == 409
      and error == FIXTURES["errors"]["insufficientStock"], (status, error))

# 10. Re-using a create key with a different payload matches the fixture exactly.
status, error, _ = call(
    "POST", "/api/v1/orders",
    {"customerName": "Alex", "items": [{"itemId": "cookie", "quantity": 1}]},
    {"Idempotency-Key": PREFIX + "-create-0001"})
check("idempotency conflict exact error", status == 409
      and error == FIXTURES["errors"]["idempotencyConflict"], (status, error))

print()
if failures:
    print(f"RESULT: {len(failures)} FAILURE(S): {failures}")
    sys.exit(1)
print("RESULT: ALL FIXTURE CHECKS PASSED")
