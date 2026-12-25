#!/usr/bin/env bash
set -euo pipefail
BASE=http://127.0.0.1:8080
LAT1=28.6139
LNG1=77.2090
LAT2=28.6239
LNG2=77.2190
jq -n --argjson lat "$LAT1" --argjson lng "$LNG1" '{riders:2,restaurants:2,customers:2,near:{lat:$lat,lng:$lng},rider_capacity:2}' > /tmp/eval-actors.json
code=$(curl -sS -o /tmp/eval-actors-out.json -w '%{http_code}' -H 'Content-Type: application/json' --data @/tmp/eval-actors.json "$BASE/api/eval/actors")
test "$code" = 201
jq -e '(.riders|length==2) and (.restaurants|length==2) and (.customers|length==2)' /tmp/eval-actors-out.json >/dev/null
rid1=$(jq -r '.riders[0].id' /tmp/eval-actors-out.json); rid2=$(jq -r '.riders[1].id' /tmp/eval-actors-out.json)
rt1=$(jq -r '.riders[0].token' /tmp/eval-actors-out.json); rt2=$(jq -r '.riders[1].token' /tmp/eval-actors-out.json)
rest1=$(jq -r '.restaurants[0].id' /tmp/eval-actors-out.json); rest2=$(jq -r '.restaurants[1].id' /tmp/eval-actors-out.json)
restt1=$(jq -r '.restaurants[0].token' /tmp/eval-actors-out.json); restt2=$(jq -r '.restaurants[1].token' /tmp/eval-actors-out.json)
ct1=$(jq -r '.customers[0].token' /tmp/eval-actors-out.json); ct2=$(jq -r '.customers[1].token' /tmp/eval-actors-out.json)
set_location() {
  curl -fsS -X POST -H "Authorization: Bearer $1" -H 'Content-Type: application/json' --data "{\"lat\":$2,\"lng\":$3}" "$BASE/api/riders/$4/location" >/dev/null
  curl -fsS -X POST -H "Authorization: Bearer $1" "$BASE/api/riders/$4/heartbeat" >/dev/null
}
set_location "$rt1" "$LAT1" "$LNG1" "$rid1"
set_location "$rt2" "$LAT2" "$LNG2" "$rid2"
curl -fsS -X PUT -H "Authorization: Bearer $restt1" -H 'Content-Type: application/json' --data "{\"lat\":$LAT1,\"lng\":$LNG1}" "$BASE/api/restaurants/$rest1/location" >/dev/null
curl -fsS -X PUT -H "Authorization: Bearer $restt2" -H 'Content-Type: application/json' --data "{\"lat\":$LAT2,\"lng\":$LNG2}" "$BASE/api/restaurants/$rest2/location" >/dev/null

create_order() {
  local customer=$1 restaurant=$2 amount=$3 key=$4 label=$5
  jq -n --argjson restaurantUserId "$restaurant" --argjson total "$amount" '{total:$total,restaurantUserId:$restaurantUserId}' > "/tmp/$label-request.json"
  code=$(curl -sS -o "/tmp/$label-order.json" -w '%{http_code}' -X POST -H "Authorization: Bearer $customer" -H 'Content-Type: application/json' -H "Idempotency-Key: $key" --data @"/tmp/$label-request.json" "$BASE/api/orders")
  test "$code" = 201
  oid=$(jq -r '.id' "/tmp/$label-order.json")
  ts=$(date +%s); eid="ci-eval-$GITHUB_RUN_ID-$label"
  body=$(jq -cn --arg id "$eid" --argjson order_id "$oid" --argjson amount "$amount" '{id:$id,type:"payment.succeeded",data:{order_id:$order_id,amount:$amount}}')
  sig=$(python3 -c 'import hashlib,hmac,sys;print(hmac.new(b"whsec_aiopen_r2_test",(sys.argv[1]+"."+sys.argv[2]).encode(),hashlib.sha256).hexdigest())' "$ts" "$body")
  code=$(curl -sS -o "/tmp/$label-payment.json" -w '%{http_code}' -X POST -H 'Content-Type: application/json' -H "X-Signature: t=$ts,v1=$sig" --data "$body" "$BASE/api/payments/webhook")
  test "$code" = 200
  jq -e '.status=="processed"' "/tmp/$label-payment.json" >/dev/null
  printf '%s' "$oid"
}
o1=$(create_order "$ct1" "$rest1" 210.25 "eval-$GITHUB_RUN_ID-1" order1)
o2=$(create_order "$ct2" "$rest2" 310.75 "eval-$GITHUB_RUN_ID-2" order2)

advance_restaurant() {
  local token=$1 oid=$2
  for state in ACCEPTED READY; do
    code=$(curl -sS -o "/tmp/$oid-$state.json" -w '%{http_code}' -X POST -H "Authorization: Bearer $token" -H 'Content-Type: application/json' --data "{\"status\":\"$state\"}" "$BASE/api/orders/$oid/status")
    test "$code" = 200
    jq -e --arg state "$state" '.status==$state' "/tmp/$oid-$state.json" >/dev/null
  done
}
advance_restaurant "$restt1" "$o1"
advance_restaurant "$restt2" "$o2"

finish_delivery() {
  local rider=$1 token=$2 oid=$3 customer=$4 label=$5
  offer=
  for n in $(seq 1 40); do
    curl -fsS -H "Authorization: Bearer $token" "$BASE/api/riders/$rider/offers" -o "/tmp/$label-offers.json"
    offer=$(jq -r --argjson oid "$oid" '.offers[]? | select(.order_id==$oid) | .offer_id' "/tmp/$label-offers.json" | head -n1)
    [ -n "$offer" ] && break
    sleep 1
  done
  test -n "$offer"
  code=$(curl -sS -o /dev/null -w '%{http_code}' -X POST -H "Authorization: Bearer $token" "$BASE/api/riders/$rider/offers/$offer/accept")
  test "$code" = 200
  # The accept endpoint intentionally returns HTTP 200 with an empty body (void controller).
  # Verify the persisted order state through the customer-facing API instead.
  code=$(curl -sS -o "/tmp/$label-accepted-order.json" -w '%{http_code}' -H "Authorization: Bearer $customer" "$BASE/api/orders/$oid")
  test "$code" = 200
  jq -e --argjson oid "$oid" '.id==$oid and .status=="READY"' "/tmp/$label-accepted-order.json" >/dev/null
  stream_code=0
  curl -sS -N --max-time 2 -H "Authorization: Bearer $customer" "$BASE/api/orders/$oid/track" -o "/tmp/$label-track.sse" || stream_code=$?
  test "$stream_code" = 0 -o "$stream_code" = 28
  grep -q 'event:tracking' "/tmp/$label-track.sse"
  grep -q '"status":"READY"' "/tmp/$label-track.sse"
  for state in PICKED_UP DELIVERED; do
    code=$(curl -sS -o "/tmp/$label-$state.json" -w '%{http_code}' -X POST -H "Authorization: Bearer $token" -H 'Content-Type: application/json' --data "{\"status\":\"$state\"}" "$BASE/api/orders/$oid/status")
    test "$code" = 200
    jq -e --arg state "$state" '.status==$state' "/tmp/$label-$state.json" >/dev/null
  done
  code=$(curl -sS -o "/tmp/$label-final.json" -w '%{http_code}' -H "Authorization: Bearer $customer" "$BASE/api/orders/$oid")
  test "$code" = 200
  jq -e --argjson oid "$oid" '.id==$oid and .status=="DELIVERED"' "/tmp/$label-final.json" >/dev/null
}
finish_delivery "$rid1" "$rt1" "$o1" "$ct1" order1
finish_delivery "$rid2" "$rt2" "$o2" "$ct2" order2
code=$(curl -sS -o /tmp/eval-ownership.json -w '%{http_code}' -H "Authorization: Bearer $ct2" "$BASE/api/orders/$o1")
test "$code" = 403
echo "PASS: 2 customers, 2 restaurants, 2 riders; payment, restaurant lifecycle, dispatch, rider acceptance, SSE, delivery and ownership."
