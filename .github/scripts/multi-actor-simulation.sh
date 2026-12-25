#!/usr/bin/env bash
set -euo pipefail

BASE_URL="${BASE_URL:-http://127.0.0.1:8080}"
RIDERS="${SIM_RIDERS:-4}"
RESTAURANTS="${SIM_RESTAURANTS:-3}"
CUSTOMERS="${SIM_CUSTOMERS:-8}"
ORDERS="${SIM_ORDERS:-12}"
CAPACITY="${SIM_RIDER_CAPACITY:-2}"
LAT=28.8000
LNG=77.5000
RUN_TAG="tomato-sim-$(date +%s)-$$"
WORK_DIR="$(mktemp -d)"
trap 'rm -rf "$WORK_DIR"' EXIT

for value in "$RIDERS" "$RESTAURANTS" "$CUSTOMERS" "$ORDERS" "$CAPACITY"; do
  [[ "$value" =~ ^[1-9][0-9]*$ ]] || { echo "All SIM_* counts must be positive integers."; exit 2; }
done
(( ORDERS <= CUSTOMERS * 5 )) || { echo "SIM_ORDERS must be <= SIM_CUSTOMERS * 5 for this scenario."; exit 2; }

echo "Creating actors: riders=$RIDERS restaurants=$RESTAURANTS customers=$CUSTOMERS capacity=$CAPACITY"
jq -n --argjson riders "$RIDERS" --argjson restaurants "$RESTAURANTS" \
  --argjson customers "$CUSTOMERS" --argjson capacity "$CAPACITY" \
  --argjson lat "$LAT" --argjson lng "$LNG" \
  '{riders:$riders,restaurants:$restaurants,customers:$customers,near:{lat:$lat,lng:$lng},rider_capacity:$capacity}' \
  > "$WORK_DIR/actors-request.json"
code="$(curl --silent --show-error --output "$WORK_DIR/actors.json" --write-out '%{http_code}' \
  -H 'Content-Type: application/json' --data @"$WORK_DIR/actors-request.json" "$BASE_URL/api/eval/actors")"
if [[ "$code" != "201" ]]; then
  echo "Actor creation failed: HTTP $code"
  cat "$WORK_DIR/actors.json"
  exit 1
fi

# Place riders online and restaurants at nearby but distinct coordinates.
# Dispatch needs restaurant coordinates as the origin of the proximity search.
for ((i=0; i<RIDERS; i++)); do
  rider_id="$(jq -r ".riders[$i].id" "$WORK_DIR/actors.json")"
  rider_token="$(jq -r ".riders[$i].token" "$WORK_DIR/actors.json")"
  rider_lat="$(awk -v base="$LAT" -v i="$i" 'BEGIN { printf "%.6f", base + i * 0.0003 }')"
  rider_lng="$(awk -v base="$LNG" -v i="$i" 'BEGIN { printf "%.6f", base + i * 0.0003 }')"
  curl --fail --silent --show-error -X POST \
    -H "Authorization: Bearer $rider_token" -H 'Content-Type: application/json' \
    --data "$(jq -cn --argjson lat "$rider_lat" --argjson lng "$rider_lng" '{lat:$lat,lng:$lng}')" "$BASE_URL/api/riders/$rider_id/location" >/dev/null
  curl --fail --silent --show-error -X POST \
    -H "Authorization: Bearer $rider_token" "$BASE_URL/api/riders/$rider_id/heartbeat" >/dev/null
done

for ((i=0; i<RESTAURANTS; i++)); do
  restaurant_id="$(jq -r ".restaurants[$i].id" "$WORK_DIR/actors.json")"
  restaurant_token="$(jq -r ".restaurants[$i].token" "$WORK_DIR/actors.json")"
  restaurant_lat="$(awk -v base="$LAT" -v i="$i" 'BEGIN { printf "%.6f", base + i * 0.0002 }')"
  restaurant_lng="$(awk -v base="$LNG" -v i="$i" 'BEGIN { printf "%.6f", base + i * 0.0002 }')"
  curl --fail --silent --show-error -X PUT \
    -H "Authorization: Bearer $restaurant_token" -H 'Content-Type: application/json' \
    --data "$(jq -cn --argjson lat "$restaurant_lat" --argjson lng "$restaurant_lng" '{lat:$lat,lng:$lng}')" \
    "$BASE_URL/api/restaurants/$restaurant_id/location" >/dev/null
done

create_and_pay_order() {
  local index="$1"
  local customer_index=$((index % CUSTOMERS))
  local restaurant_index=$((index % RESTAURANTS))
  local customer_token restaurant_id amount order_id timestamp webhook_body signature code
  customer_token="$(jq -r ".customers[$customer_index].token" "$WORK_DIR/actors.json")"
  restaurant_id="$(jq -r ".restaurants[$restaurant_index].id" "$WORK_DIR/actors.json")"
  amount="$(awk -v i="$index" 'BEGIN { printf "%.2f", 100 + i * 7.25 }')"
  jq -n --argjson restaurantUserId "$restaurant_id" --argjson total "$amount" \
    '{restaurantUserId:$restaurantUserId,total:$total}' > "$WORK_DIR/order-$index-request.json"
  code="$(curl --silent --show-error --output "$WORK_DIR/order-$index.json" --write-out '%{http_code}' \
    -X POST -H "Authorization: Bearer $customer_token" -H 'Content-Type: application/json' \
    -H "Idempotency-Key: $RUN_TAG-order-$index" --data @"$WORK_DIR/order-$index-request.json" \
    "$BASE_URL/api/orders")"
  if [[ "$code" != "201" ]]; then
    echo "Order $index creation failed: HTTP $code"
    cat "$WORK_DIR/order-$index.json"
    exit 1
  fi
  order_id="$(jq -r '.id' "$WORK_DIR/order-$index.json")"
  timestamp="$(date +%s)"
  webhook_body="$(jq -cn --arg id "$RUN_TAG-payment-$index" --argjson order_id "$order_id" \
    --argjson amount "$amount" '{id:$id,type:"payment.succeeded",data:{order_id:$order_id,amount:$amount}}')"
  signature="$(python3 -c 'import hashlib,hmac,sys; print(hmac.new(b"whsec_aiopen_r2_test",(sys.argv[1]+"."+sys.argv[2]).encode(),hashlib.sha256).hexdigest())' \
    "$timestamp" "$webhook_body")"
  code="$(curl --silent --show-error --output "$WORK_DIR/payment-$index.json" --write-out '%{http_code}' \
    -X POST -H 'Content-Type: application/json' -H "X-Signature: t=$timestamp,v1=$signature" \
    --data "$webhook_body" "$BASE_URL/api/payments/webhook")"
  [[ "$code" == "200" ]] || { echo "Payment for order $order_id failed: HTTP $code"; exit 1; }
  jq -e '.status=="processed"' "$WORK_DIR/payment-$index.json" >/dev/null
  printf '%s' "$order_id"
}

advance_restaurant() {
  local index="$1" order_id="$2"
  local restaurant_index=$((index % RESTAURANTS))
  local restaurant_token code
  restaurant_token="$(jq -r ".restaurants[$restaurant_index].token" "$WORK_DIR/actors.json")"
  for state in ACCEPTED READY; do
    code="$(curl --silent --show-error --output "$WORK_DIR/$order_id-$state.json" --write-out '%{http_code}' \
      -X POST -H "Authorization: Bearer $restaurant_token" -H 'Content-Type: application/json' \
      --data "{\"status\":\"$state\"}" "$BASE_URL/api/orders/$order_id/status")"
    if [[ "$code" != "200" ]]; then
      echo "Restaurant transition $state failed for order $order_id: HTTP $code"
      cat "$WORK_DIR/$order_id-$state.json"
      exit 1
    fi
    jq -e --arg state "$state" '.status==$state' "$WORK_DIR/$order_id-$state.json" >/dev/null
  done
}

assign_and_deliver() {
  local index="$1" order_id="$2"
  local customer_index=$((index % CUSTOMERS))
  local customer_token rider_index rider_id rider_token offer_id code found
  customer_token="$(jq -r ".customers[$customer_index].token" "$WORK_DIR/actors.json")"
  offer_id=""
  found=0
  # The production offer TTL remains 30 seconds. Poll within that window.
  for attempt in $(seq 1 25); do
    for ((rider_index=0; rider_index<RIDERS; rider_index++)); do
      rider_id="$(jq -r ".riders[$rider_index].id" "$WORK_DIR/actors.json")"
      rider_token="$(jq -r ".riders[$rider_index].token" "$WORK_DIR/actors.json")"
      curl --fail --silent --show-error -H "Authorization: Bearer $rider_token" \
        "$BASE_URL/api/riders/$rider_id/offers" -o "$WORK_DIR/offers.json"
      offer_id="$(jq -r --argjson order_id "$order_id" \
        '.offers[]? | select(.order_id==$order_id) | .offer_id' "$WORK_DIR/offers.json" | head -n1)"
      if [[ -n "$offer_id" ]]; then found=1; break 2; fi
    done
    sleep 1
  done
  if [[ "$found" != "1" ]]; then
    echo "No rider offer found for order $order_id within the polling window."
    exit 1
  fi
  code="$(curl --silent --show-error --output /dev/null --write-out '%{http_code}' \
    -X POST -H "Authorization: Bearer $rider_token" \
    "$BASE_URL/api/riders/$rider_id/offers/$offer_id/accept")"
  [[ "$code" == "200" ]] || { echo "Rider acceptance failed for order $order_id: HTTP $code"; exit 1; }

  for state in PICKED_UP DELIVERED; do
    code="$(curl --silent --show-error --output "$WORK_DIR/$order_id-$state.json" --write-out '%{http_code}' \
      -X POST -H "Authorization: Bearer $rider_token" -H 'Content-Type: application/json' \
      --data "{\"status\":\"$state\"}" "$BASE_URL/api/orders/$order_id/status")"
    if [[ "$code" != "200" ]]; then
      echo "Rider transition $state failed for order $order_id: HTTP $code"
      cat "$WORK_DIR/$order_id-$state.json"
      exit 1
    fi
    jq -e --arg state "$state" '.status==$state' "$WORK_DIR/$order_id-$state.json" >/dev/null
  done
  code="$(curl --silent --show-error --output "$WORK_DIR/$order_id-final.json" --write-out '%{http_code}' \
    -H "Authorization: Bearer $customer_token" "$BASE_URL/api/orders/$order_id")"
  [[ "$code" == "200" ]] || { echo "Customer could not retrieve order $order_id"; exit 1; }
  jq -e --argjson order_id "$order_id" '.id==$order_id and .status=="DELIVERED"' \
    "$WORK_DIR/$order_id-final.json" >/dev/null
  echo "Delivered order $order_id using rider $rider_id"
}

echo "Running $ORDERS complete order journeys across all actors..."
for ((i=0; i<ORDERS; i++)); do
  order_id="$(create_and_pay_order "$i")"
  advance_restaurant "$i" "$order_id"
  assign_and_deliver "$i" "$order_id"
done

echo "PASS: $ORDERS orders created, paid, accepted by restaurants, dispatched, accepted by riders and delivered."
echo "Actors used: $RIDERS riders, $RESTAURANTS restaurants, $CUSTOMERS customers; rider capacity=$CAPACITY."
echo "Synthetic records are intentionally retained in the isolated test database for inspection."
