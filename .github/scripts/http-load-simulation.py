#!/usr/bin/env python3
"""HTTP-level dispatch load test against the running application API.

Uses only Python's standard library. All traffic goes through public HTTP endpoints.
"""
import concurrent.futures
import hashlib
import hmac
import json
import os
import statistics
import sys
import time
import urllib.error
import urllib.request
from collections import Counter, defaultdict

BASE = os.getenv("BASE_URL", "http://127.0.0.1:8080").rstrip("/")
RIDERS = int(os.getenv("HTTP_LOAD_RIDERS", "100"))
RESTAURANTS = int(os.getenv("HTTP_LOAD_RESTAURANTS", "10"))
CUSTOMERS = int(os.getenv("HTTP_LOAD_CUSTOMERS", "50"))
ORDERS = int(os.getenv("HTTP_LOAD_ORDERS", "300"))
CAPACITY = int(os.getenv("HTTP_LOAD_RIDER_CAPACITY", "2"))
WEBHOOK_SECRET = b"whsec_aiopen_r2_test"
LAT, LNG = 28.8000, 77.5000
WORKERS = int(os.getenv("HTTP_LOAD_WORKERS", "20"))


def request(method, path, payload=None, token=None, headers=None, expected=(200,)):
    data = None if payload is None else json.dumps(payload, separators=(",", ":")).encode()
    req_headers = {"Accept": "application/json"}
    if data is not None:
        req_headers["Content-Type"] = "application/json"
    if token:
        req_headers["Authorization"] = f"Bearer {token}"
    if headers:
        req_headers.update(headers)
    req = urllib.request.Request(BASE + path, data=data, headers=req_headers, method=method)
    started = time.perf_counter()
    try:
        with urllib.request.urlopen(req, timeout=25) as response:
            raw = response.read()
            status = response.status
    except urllib.error.HTTPError as exc:
        raw = exc.read()
        status = exc.code
    elapsed_ms = (time.perf_counter() - started) * 1000
    if status not in expected:
        raise RuntimeError(
            f"{method} {path}: expected HTTP {expected}, got {status}: "
            f"{raw.decode(errors='replace')[:1000]}"
        )
    parsed = None
    if raw:
        try:
            parsed = json.loads(raw)
        except json.JSONDecodeError:
            parsed = raw.decode(errors="replace")
    return parsed, elapsed_ms


def parallel(label, items, fn, workers=WORKERS):
    started = time.perf_counter()
    results = []
    with concurrent.futures.ThreadPoolExecutor(max_workers=workers) as pool:
        futures = [pool.submit(fn, item) for item in items]
        for future in concurrent.futures.as_completed(futures):
            results.append(future.result())
    elapsed = time.perf_counter() - started
    print(f"{label}: {len(items)} HTTP operations in {elapsed:.2f}s "
          f"({len(items) / max(elapsed, 0.001):.2f} requests/s)", flush=True)
    return results, elapsed


def percentile(values, fraction):
    if not values:
        return 0.0
    ordered = sorted(values)
    return ordered[min(len(ordered) - 1, int((len(ordered) - 1) * fraction))]


def main():
    if not (1 <= RIDERS <= 100 and 1 <= RESTAURANTS <= 20
            and 1 <= CUSTOMERS <= 100 and 1 <= ORDERS <= 500
            and 1 <= CAPACITY <= 5 and ORDERS <= CUSTOMERS * 10):
        raise SystemExit("Invalid load profile; see workflow input limits.")

    print(f"HTTP stress profile: riders={RIDERS}, restaurants={RESTAURANTS}, "
          f"customers={CUSTOMERS}, orders={ORDERS}, capacity={CAPACITY}, workers={WORKERS}",
          flush=True)

    actors, actor_ms = request("POST", "/api/eval/actors", {
        "riders": RIDERS, "restaurants": RESTAURANTS, "customers": CUSTOMERS,
        "near": {"lat": LAT, "lng": LNG}, "rider_capacity": CAPACITY
    }, expected=(201,))
    assert len(actors["riders"]) == RIDERS
    assert len(actors["restaurants"]) == RESTAURANTS
    assert len(actors["customers"]) == CUSTOMERS

    # Bring every rider online through the actual location and heartbeat APIs.
    def online_rider(rider):
        rider_id = rider["id"]
        token = rider["token"]
        request("POST", f"/api/riders/{rider_id}/location",
                {"lat": LAT, "lng": LNG}, token, expected=(200,))
        request("POST", f"/api/riders/{rider_id}/heartbeat", token=token, expected=(200,))
        return rider_id

    _, online_seconds = parallel("Rider location + heartbeat", actors["riders"], online_rider)

    # All restaurants start close to the same pickup zone, but each has its own API identity.
    def place_restaurant(item):
        request("PUT", f"/api/restaurants/{item['id']}/location",
                {"lat": LAT, "lng": LNG}, item["token"], expected=(200,))
        return item["id"]

    _, restaurant_seconds = parallel("Restaurant location updates", actors["restaurants"], place_restaurant)

    run_tag = f"http-load-{os.getenv('GITHUB_RUN_ID', str(int(time.time())))}"
    customer_tokens = [actor["token"] for actor in actors["customers"]]
    restaurant_ids = [actor["id"] for actor in actors["restaurants"]]
    restaurant_tokens = [actor["token"] for actor in actors["restaurants"]]

    # Create all orders over HTTP, then sign and submit each payment webhook over HTTP.
    order_specs = list(range(ORDERS))

    def create_order(index):
        customer_index = index % CUSTOMERS
        restaurant_index = index % RESTAURANTS
        total = round(100.0 + index * 1.25, 2)
        body = {"restaurantUserId": restaurant_ids[restaurant_index], "total": total}
        order, elapsed = request("POST", "/api/orders", body, customer_tokens[customer_index],
                                 {"Idempotency-Key": f"{run_tag}-{index}"}, expected=(201,))
        if not isinstance(order, dict) or not order.get("id"):
            raise RuntimeError(f"Unexpected order response: {order}")
        return {"index": index, "id": order["id"], "total": total,
                "customer_index": customer_index, "restaurant_index": restaurant_index,
                "create_ms": elapsed}

    created, create_seconds = parallel("Order creation", order_specs, create_order)
    created.sort(key=lambda item: item["index"])
    assert len({item["id"] for item in created}) == ORDERS, "Order IDs were not unique."

    def pay_order(item):
        timestamp = str(int(time.time()))
        event = {
            "id": f"{run_tag}-payment-{item['index']}",
            "type": "payment.succeeded",
            "data": {"order_id": item["id"], "amount": item["total"]}
        }
        raw = json.dumps(event, separators=(",", ":"))
        digest = hmac.new(WEBHOOK_SECRET, f"{timestamp}.{raw}".encode(), hashlib.sha256).hexdigest()
        response, elapsed = request("POST", "/api/payments/webhook", event,
                                    headers={"X-Signature": f"t={timestamp},v1={digest}"},
                                    expected=(200,))
        if response.get("status") != "processed":
            raise RuntimeError(f"Payment was not processed for order {item['id']}: {response}")
        return elapsed

    payment_latencies, payment_seconds = parallel("Signed payment webhooks", created, pay_order)

    def accept_restaurant(item):
        token = restaurant_tokens[item["restaurant_index"]]
        response, _ = request("POST", f"/api/orders/{item['id']}/status",
                              {"status": "ACCEPTED"}, token, expected=(200,))
        if response.get("status") != "ACCEPTED":
            raise RuntimeError(f"Order {item['id']} did not enter ACCEPTED.")
        return item

    accepted, accepted_seconds = parallel("Restaurant ACCEPTED transitions", created, accept_restaurant)

    ready_started = {}
    def mark_ready(item):
        ready_started[item["id"]] = time.monotonic()
        token = restaurant_tokens[item["restaurant_index"]]
        response, elapsed = request("POST", f"/api/orders/{item['id']}/status",
                                    {"status": "READY"}, token, expected=(200,))
        if response.get("status") != "READY":
            raise RuntimeError(f"Order {item['id']} did not enter READY.")
        return elapsed

    ready_latencies, ready_seconds = parallel("Restaurant READY transitions", created, mark_ready)

    # Poll every rider's public offers endpoint. Never change the production 30-second TTL.
    rider_by_id = {r["id"]: r for r in actors["riders"]}
    first_seen = {}
    offers_by_rider = {}
    deadline = time.monotonic() + 24
    poll_rounds = 0
    while time.monotonic() < deadline:
        poll_rounds += 1
        def get_offers(rider):
            response, elapsed = request("GET", f"/api/riders/{rider['id']}/offers",
                                        token=rider["token"], expected=(200,))
            if not isinstance(response, dict) or not isinstance(response.get("offers"), list):
                raise RuntimeError(f"Invalid offers envelope for rider {rider['id']}: {response}")
            return rider["id"], response["offers"], elapsed

        with concurrent.futures.ThreadPoolExecutor(max_workers=min(WORKERS, RIDERS)) as pool:
            snapshots = list(pool.map(get_offers, actors["riders"]))
        for rider_id, offers, _ in snapshots:
            offers_by_rider[rider_id] = offers
            for offer in offers:
                order_id = offer["order_id"]
                first_seen.setdefault(order_id, time.monotonic())
        unique_seen = set(first_seen)
        if len(unique_seen) >= min(ORDERS, RIDERS * CAPACITY):
            break
        time.sleep(0.75)

    expected_assignable = min(ORDERS, RIDERS * CAPACITY)
    if len(first_seen) != expected_assignable:
        raise RuntimeError(
            f"Expected {expected_assignable} unique pending offers before the 30-second expiry; "
            f"observed {len(first_seen)} after {poll_rounds} polls."
        )

    # Offers are counted once per order and each rider's pending reservations must respect capacity.
    all_pending = []
    per_rider = {}
    for rider_id, offers in offers_by_rider.items():
        per_rider[rider_id] = len(offers)
        if len(offers) > CAPACITY:
            raise RuntimeError(f"Rider {rider_id} has {len(offers)} pending offers; capacity={CAPACITY}.")
        for offer in offers:
            all_pending.append((rider_id, offer["offer_id"], offer["order_id"]))
    order_counts = Counter(order_id for _, _, order_id in all_pending)
    duplicates = [order_id for order_id, count in order_counts.items() if count != 1]
    if duplicates:
        raise RuntimeError(f"Duplicate pending order offers detected: {duplicates[:10]}")
    if len(all_pending) != expected_assignable:
        raise RuntimeError(f"Expected {expected_assignable} offers, found {len(all_pending)}.")

    def accept_offer(entry):
        rider_id, offer_id, order_id = entry
        rider = rider_by_id[rider_id]
        request("POST", f"/api/riders/{rider_id}/offers/{offer_id}/accept",
                token=rider["token"], expected=(200,))
        return order_id, rider_id

    accepted_offers, accept_seconds = parallel("Concurrent rider offer acceptance",
                                                all_pending, accept_offer, workers=min(50, max(WORKERS, 20)))
    assigned_orders = [order_id for order_id, _ in accepted_offers]
    if len(set(assigned_orders)) != expected_assignable:
        raise RuntimeError("Accepted assignments contain duplicate or missing orders.")
    accepted_per_rider = Counter(rider_id for _, rider_id in accepted_offers)
    violations = {rid: count for rid, count in accepted_per_rider.items() if count > CAPACITY}
    if violations:
        raise RuntimeError(f"Accepted rider capacity violations: {violations}")

    # Verify accepted assignments via customer-authenticated GET requests.
    def verify_order(item):
        response, _ = request("GET", f"/api/orders/{item['id']}",
                              token=customer_tokens[item["customer_index"]], expected=(200,))
        if response.get("status") != "READY":
            raise RuntimeError(f"Accepted order {item['id']} is not READY: {response}")
        return item["id"]

    assigned_set = set(assigned_orders)
    assigned_specs = [item for item in created if item["id"] in assigned_set]
    _, verify_seconds = parallel("Customer order verification", assigned_specs, verify_order)

    latencies = [(first_seen[order_id] - ready_started[order_id]) * 1000
                 for order_id in first_seen if order_id in ready_started]
    create_ms = [item["create_ms"] for item in created]
    print("\nHTTP LOAD RESULT", flush=True)
    print(f"actors riders={RIDERS} restaurants={RESTAURANTS} customers={CUSTOMERS}", flush=True)
    print(f"orders_created={ORDERS} paid={len(payment_latencies)} ready={len(ready_latencies)}", flush=True)
    print(f"unique_offers={len(all_pending)} accepted_assignments={len(accepted_offers)} "
          f"unassigned_due_to_capacity={ORDERS - len(accepted_offers)}", flush=True)
    print(f"duplicate_offers=0 capacity_violations=0 poll_rounds={poll_rounds}", flush=True)
    print(f"order_create_ms p50={statistics.median(create_ms):.1f} "
          f"p95={percentile(create_ms, .95):.1f}", flush=True)
    print(f"ready_to_first_observed_offer_ms p50={statistics.median(latencies):.1f} "
          f"p95={percentile(latencies, .95):.1f} (polling upper-bound)", flush=True)
    print(f"phase_seconds actors={actor_ms/1000:.2f} rider_online={online_seconds:.2f} "
          f"restaurants={restaurant_seconds:.2f} create={create_seconds:.2f} "
          f"payment={payment_seconds:.2f} accepted={accepted_seconds:.2f} "
          f"ready={ready_seconds:.2f} offer_accept={accept_seconds:.2f} "
          f"verify={verify_seconds:.2f}", flush=True)

    summary = os.getenv("GITHUB_STEP_SUMMARY")
    if summary:
        with open(summary, "a", encoding="utf-8") as output:
            output.write("\n## Tomato-Live HTTP-level dispatch stress test\n\n")
            output.write(f"- Actors: {RIDERS} riders, {RESTAURANTS} restaurants, {CUSTOMERS} customers\n")
            output.write(f"- Public HTTP orders created, paid and marked READY: {ORDERS}\n")
            output.write(f"- Unique offers observed and accepted: {len(accepted_offers)}\n")
            output.write(f"- Orders left unassigned at configured capacity: {ORDERS-len(accepted_offers)}\n")
            output.write("- Duplicate offers: **0**; capacity violations: **0**\n")
            output.write(f"- READY-to-first-observed-offer latency (polling upper-bound): p50 "
                         f"{statistics.median(latencies):.1f} ms, p95 {percentile(latencies,.95):.1f} ms\n")
            output.write(f"- Offer polling rounds: {poll_rounds}; offer expiry remains the production 30 seconds.\n")
            output.write("- All requests exercised the running application's HTTP API in an isolated CI stack.\n")

    print("PASS: HTTP-level order/payment/restaurant/dispatch/rider-acceptance load test.", flush=True)


if __name__ == "__main__":
    try:
        main()
    except Exception as exc:
        print(f"FAIL: {exc}", file=sys.stderr, flush=True)
        raise
