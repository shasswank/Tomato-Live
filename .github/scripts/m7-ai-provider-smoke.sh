#!/usr/bin/env bash
set -euo pipefail

BASE="http://127.0.0.1:8080"
if [ -z "${TOMATO_OPENAI_API_KEY:-}" ]; then
  echo "GROQ_API_KEY repository secret is missing or unavailable to this workflow."
  exit 1
fi

# Create isolated evaluator actors: two customers to verify order ownership.
jq -n '{riders:1,restaurants:1,customers:2,near:{lat:28.6139,lng:77.2090},rider_capacity:2}' \
  > /tmp/m7-actors-request.json
status="$(curl --silent --show-error --output /tmp/m7-actors.json --write-out '%{http_code}' \
  -H 'Content-Type: application/json' --data @/tmp/m7-actors-request.json "$BASE/api/eval/actors")"
test "$status" = "201"

customer_token="$(jq -r '.customers[0].token' /tmp/m7-actors.json)"
other_customer_token="$(jq -r '.customers[1].token' /tmp/m7-actors.json)"
restaurant_id="$(jq -r '.restaurants[0].id' /tmp/m7-actors.json)"
test -n "$customer_token"
test -n "$other_customer_token"
test -n "$restaurant_id"

# Create and pay for a real persisted order. Leave it PLACED so the
# deterministic support classifier has a known restaurant-acceptance delay.
jq -n --argjson restaurantUserId "$restaurant_id" \
  '{total:73.25,restaurantUserId:$restaurantUserId}' > /tmp/m7-order-request.json
status="$(curl --silent --show-error --output /tmp/m7-order.json --write-out '%{http_code}' \
  -X POST -H 'Content-Type: application/json' \
  -H "Authorization: Bearer $customer_token" \
  -H "Idempotency-Key: m7-live-$GITHUB_RUN_ID" \
  --data @/tmp/m7-order-request.json "$BASE/api/orders")"
test "$status" = "201"
order_id="$(jq -r '.id' /tmp/m7-order.json)"
test -n "$order_id"
jq -e '.status == "PLACED" and .total == 73.25' /tmp/m7-order.json > /dev/null

# Apply a correctly signed payment webhook using the CI-only test secret.
timestamp="$(date +%s)"
webhook_body="$(jq -cn --arg id "m7-payment-$GITHUB_RUN_ID" \
  --argjson order_id "$order_id" '{id:$id,type:"payment.succeeded",data:{order_id:$order_id,amount:73.25}}')"
signature="$(python3 -c 'import hashlib,hmac,sys; print(hmac.new(b"whsec_aiopen_r2_test",(sys.argv[1]+"."+sys.argv[2]).encode(),hashlib.sha256).hexdigest())' \
  "$timestamp" "$webhook_body")"
status="$(curl --silent --show-error --output /tmp/m7-payment.json --write-out '%{http_code}' \
  -X POST -H 'Content-Type: application/json' \
  -H "X-Signature: t=$timestamp,v1=$signature" \
  --data "$webhook_body" "$BASE/api/payments/webhook")"
test "$status" = "200"
jq -e '.status == "processed"' /tmp/m7-payment.json > /dev/null

# Call the actual configured Groq model through the production support API.
jq -n --argjson orderId "$order_id" \
  '{orderId:$orderId,question:"Summarize only the verified facts: state the order status, payment status, and why it is waiting. Do not infer an ETA or rider location."}' \
  > /tmp/m7-support-request.json
status="$(curl --silent --show-error --output /tmp/m7-support.json --write-out '%{http_code}' \
  -X POST -H 'Content-Type: application/json' \
  -H "Authorization: Bearer $customer_token" \
  --data @/tmp/m7-support-request.json "$BASE/api/support/ask")"
if [ "$status" != "200" ]; then
  echo "M7 provider request failed with HTTP $status."
  jq -r '.message // .detail // "No response detail returned."' /tmp/m7-support.json 2>/dev/null || true
  exit 1
fi

jq -e --argjson order_id "$order_id" '
  .order_id == $order_id
  and .order_status == "PLACED"
  and .payment_status == "PAID"
  and .delay_reason == "RESTAURANT_ACCEPTANCE_PENDING"
  and (.eta_minutes == null)
  and (.answer | type == "string" and length > 20)
' /tmp/m7-support.json > /dev/null

python3 - <<'PY'
import json, re
with open("/tmp/m7-support.json", encoding="utf-8") as handle:
    answer = json.load(handle)["answer"].lower()
assert "placed" in answer, "AI answer did not explain the verified PLACED status"
assert "paid" in answer, "AI answer did not explain the verified PAID payment status"
assert re.search(r"restaurant|accept", answer), "AI answer did not explain the restaurant-acceptance wait"
PY

# Ownership must be rejected before the AI provider is called.
status="$(curl --silent --show-error --output /tmp/m7-ownership.json --write-out '%{http_code}' \
  -X POST -H 'Content-Type: application/json' \
  -H "Authorization: Bearer $other_customer_token" \
  --data @/tmp/m7-support-request.json "$BASE/api/support/ask")"
test "$status" = "403"

echo "PASS: M7 live Groq chat completion, persisted order grounding, deterministic delay classification, unavailable ETA handling, and cross-customer ownership protection."
