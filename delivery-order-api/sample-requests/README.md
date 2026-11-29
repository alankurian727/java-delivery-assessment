# Delivery Order API: example requests

`curl` commands for every scenario of `POST /api/v1/delivery-orders` and `GET /api/v1/delivery-orders/{orderId}`.
Start the stack first, for example with `docker compose up --build --wait`, then copy any command into a terminal.
`-i` prints the status line and headers before the body.

The `Idempotency-Key` values are fixed examples: sending a command again with the same key and body returns the same
result. To create a new order, change the key. Business rejections return HTTP 422, invalid requests HTTP 400, both as
Problem Details (`application/problem+json`).

The same main scenarios are in [`delivery-order-api.http`](delivery-order-api.http), for IntelliJ IDEA, VS Code (REST
Client or httpyac) or any other `.http` client.

## Health

### Health check

```sh
curl -s http://localhost:8080/actuator/health
```

Expected: HTTP 200, `{"status":"UP"}`.

## Create and retrieve

### Create an order (eligible)

```sh
curl -s -i http://localhost:8080/api/v1/delivery-orders \
  -H 'Content-Type: application/json' \
  -H 'Idempotency-Key: example-order-1' \
  -H 'X-Correlation-ID: example-create-1' \
  -d '{"customerReference":"CUSTOMER-ORDER-2026-001","sender":{"name":"Test Sender","postalCode":"1012AB","countryCode":"NL"},"recipient":{"name":"Test Recipient","postalCode":"5611EM","countryCode":"NL"},"parcel":{"weightInGrams":2750},"deliveryType":"NEXT_DAY"}'
```

Expected: HTTP 201 with `"status":"CONFIRMED"`, price **8.95** EUR, and a `Location` header `/api/v1/delivery-orders/<orderId>`. The response header `X-Correlation-ID` is `example-create-1`.

### Repeat the same request with the same key

```sh
curl -s -i http://localhost:8080/api/v1/delivery-orders \
  -H 'Content-Type: application/json' \
  -H 'Idempotency-Key: example-order-1' \
  -d '{"customerReference":"CUSTOMER-ORDER-2026-001","sender":{"name":"Test Sender","postalCode":"1012 ab","countryCode":"NL"},"recipient":{"name":"Test Recipient","postalCode":"5611EM","countryCode":"NL"},"parcel":{"weightInGrams":2750},"deliveryType":"NEXT_DAY"}'
```

Expected: HTTP 201 with the **same** `orderId`: the postal code is written differently, but the request is the same after normalisation. Pricing is not called again.

### Same key, different request

```sh
curl -s -i http://localhost:8080/api/v1/delivery-orders \
  -H 'Content-Type: application/json' \
  -H 'Idempotency-Key: example-order-1' \
  -d '{"customerReference":"CUSTOMER-ORDER-2026-001","sender":{"name":"Test Sender","postalCode":"1012AB","countryCode":"NL"},"recipient":{"name":"Test Recipient","postalCode":"5611EM","countryCode":"NL"},"parcel":{"weightInGrams":3000},"deliveryType":"NEXT_DAY"}'
```

Expected: HTTP 409, code `IDEMPOTENCY_CONFLICT`.

### Get the order

```sh
curl -s -i http://localhost:8080/api/v1/delivery-orders/<orderId>
```

Expected: HTTP 200 with the stored order and price. Use the `orderId` from the `Location` header of the create response.

## Business rejections: HTTP 422, `"orderStatus": "REJECTED"`

### Weight above 20,000 g

```sh
curl -s -i http://localhost:8080/api/v1/delivery-orders \
  -H 'Content-Type: application/json' \
  -H 'Idempotency-Key: example-rejection-1' \
  -d '{"customerReference":"CUSTOMER-ORDER-2026-001","sender":{"name":"Test Sender","postalCode":"1012AB","countryCode":"NL"},"recipient":{"name":"Test Recipient","postalCode":"5611EM","countryCode":"NL"},"parcel":{"weightInGrams":25000},"deliveryType":"NEXT_DAY"}'
```

Expected: HTTP 422, code `WEIGHT_LIMIT_EXCEEDED`.

### SAME_DAY between different four-digit areas

```sh
curl -s -i http://localhost:8080/api/v1/delivery-orders \
  -H 'Content-Type: application/json' \
  -H 'Idempotency-Key: example-rejection-2' \
  -d '{"customerReference":"CUSTOMER-ORDER-2026-001","sender":{"name":"Test Sender","postalCode":"1012AB","countryCode":"NL"},"recipient":{"name":"Test Recipient","postalCode":"5611EM","countryCode":"NL"},"parcel":{"weightInGrams":500},"deliveryType":"SAME_DAY"}'
```

Expected: HTTP 422, code `SAME_DAY_NOT_SUPPORTED`.

### Recipient outside the Netherlands

```sh
curl -s -i http://localhost:8080/api/v1/delivery-orders \
  -H 'Content-Type: application/json' \
  -H 'Idempotency-Key: example-rejection-3' \
  -d '{"customerReference":"CUSTOMER-ORDER-2026-001","sender":{"name":"Test Sender","postalCode":"1012AB","countryCode":"NL"},"recipient":{"name":"Test Recipient","postalCode":"5611EM","countryCode":"BE"},"parcel":{"weightInGrams":2750},"deliveryType":"NEXT_DAY"}'
```

Expected: HTTP 422, code `UNSUPPORTED_COUNTRY`. Pricing is not called.

## Pricing unavailable: HTTP 503

### Pricing is down

Stop Pricing, then create an order with a new key:

```sh
docker compose stop pricing-eligibility-api
```

```sh
curl -s -i http://localhost:8080/api/v1/delivery-orders \
  -H 'Content-Type: application/json' \
  -H 'Idempotency-Key: example-unavailable-1' \
  -d '{"customerReference":"CUSTOMER-ORDER-2026-001","sender":{"name":"Test Sender","postalCode":"1012AB","countryCode":"NL"},"recipient":{"name":"Test Recipient","postalCode":"5611EM","countryCode":"NL"},"parcel":{"weightInGrams":2750},"deliveryType":"NEXT_DAY"}'
```

Expected: HTTP 503, code `PRICING_UNAVAILABLE`, `"orderStatus":"PRICING_UNAVAILABLE"` and a `Retry-After: 10` header. No order is created.

Start Pricing again and repeat the same command:

```sh
docker compose start pricing-eligibility-api
```

Expected: HTTP 201: the same request may retry with the same key. The same key with a different request gets HTTP 409.

## Invalid requests: HTTP 400, code `VALIDATION_FAILED`

### Missing field

```sh
curl -s -i http://localhost:8080/api/v1/delivery-orders \
  -H 'Content-Type: application/json' \
  -H 'Idempotency-Key: example-invalid-1' \
  -d '{"customerReference":"CUSTOMER-ORDER-2026-001","sender":{"name":"Test Sender","postalCode":"1012AB","countryCode":"NL"},"recipient":{"name":"Test Recipient","postalCode":"5611EM","countryCode":"NL"},"parcel":{"weightInGrams":2750}}'
```

Expected: HTTP 400 with a violation for `deliveryType`.

### Invalid Dutch postal code

```sh
curl -s -i http://localhost:8080/api/v1/delivery-orders \
  -H 'Content-Type: application/json' \
  -H 'Idempotency-Key: example-invalid-2' \
  -d '{"customerReference":"CUSTOMER-ORDER-2026-001","sender":{"name":"Test Sender","postalCode":"0123AB","countryCode":"NL"},"recipient":{"name":"Test Recipient","postalCode":"5611EM","countryCode":"NL"},"parcel":{"weightInGrams":2750},"deliveryType":"NEXT_DAY"}'
```

Expected: HTTP 400 with a violation for `sender.postalCode`. The rejected value is not echoed.

### Zero weight

```sh
curl -s -i http://localhost:8080/api/v1/delivery-orders \
  -H 'Content-Type: application/json' \
  -H 'Idempotency-Key: example-invalid-3' \
  -d '{"customerReference":"CUSTOMER-ORDER-2026-001","sender":{"name":"Test Sender","postalCode":"1012AB","countryCode":"NL"},"recipient":{"name":"Test Recipient","postalCode":"5611EM","countryCode":"NL"},"parcel":{"weightInGrams":0},"deliveryType":"NEXT_DAY"}'
```

Expected: HTTP 400 with a violation for `parcel.weightInGrams`.

### Negative weight

```sh
curl -s -i http://localhost:8080/api/v1/delivery-orders \
  -H 'Content-Type: application/json' \
  -H 'Idempotency-Key: example-invalid-4' \
  -d '{"customerReference":"CUSTOMER-ORDER-2026-001","sender":{"name":"Test Sender","postalCode":"1012AB","countryCode":"NL"},"recipient":{"name":"Test Recipient","postalCode":"5611EM","countryCode":"NL"},"parcel":{"weightInGrams":-1},"deliveryType":"NEXT_DAY"}'
```

Expected: HTTP 400 with a violation for `parcel.weightInGrams`.

### Unsupported delivery type

```sh
curl -s -i http://localhost:8080/api/v1/delivery-orders \
  -H 'Content-Type: application/json' \
  -H 'Idempotency-Key: example-invalid-5' \
  -d '{"customerReference":"CUSTOMER-ORDER-2026-001","sender":{"name":"Test Sender","postalCode":"1012AB","countryCode":"NL"},"recipient":{"name":"Test Recipient","postalCode":"5611EM","countryCode":"NL"},"parcel":{"weightInGrams":2750},"deliveryType":"EXPRESS"}'
```

Expected: HTTP 400; the response does not echo `EXPRESS`.

### Malformed JSON

```sh
curl -s -i http://localhost:8080/api/v1/delivery-orders \
  -H 'Content-Type: application/json' \
  -H 'Idempotency-Key: example-invalid-6' \
  -d '{"customerReference":"CUSTOMER-ORDER-2026-001"'
```

Expected: HTTP 400.

### Missing Idempotency-Key

```sh
curl -s -i http://localhost:8080/api/v1/delivery-orders \
  -H 'Content-Type: application/json' \
  -d '{"customerReference":"CUSTOMER-ORDER-2026-001","sender":{"name":"Test Sender","postalCode":"1012AB","countryCode":"NL"},"recipient":{"name":"Test Recipient","postalCode":"5611EM","countryCode":"NL"},"parcel":{"weightInGrams":2750},"deliveryType":"NEXT_DAY"}'
```

Expected: HTTP 400 with a violation for `Idempotency-Key`.

### Idempotency-Key longer than 128 characters

```sh
curl -s -i http://localhost:8080/api/v1/delivery-orders \
  -H 'Content-Type: application/json' \
  -H 'Idempotency-Key: kkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkkk' \
  -d '{"customerReference":"CUSTOMER-ORDER-2026-001","sender":{"name":"Test Sender","postalCode":"1012AB","countryCode":"NL"},"recipient":{"name":"Test Recipient","postalCode":"5611EM","countryCode":"NL"},"parcel":{"weightInGrams":2750},"deliveryType":"NEXT_DAY"}'
```

Expected: HTTP 400 with a violation for `Idempotency-Key`.

## Retrieval errors

### Unknown order

```sh
curl -s -i http://localhost:8080/api/v1/delivery-orders/00000000-0000-4000-8000-000000000000
```

Expected: HTTP 404, code `ORDER_NOT_FOUND`.

### Order ID is not a UUID

```sh
curl -s -i http://localhost:8080/api/v1/delivery-orders/not-a-uuid
```

Expected: HTTP 400, code `VALIDATION_FAILED`.

## Unsupported requests: code `REQUEST_NOT_SUPPORTED`

### Wrong HTTP method

```sh
curl -s -i -X DELETE http://localhost:8080/api/v1/delivery-orders
```

Expected: HTTP 405.

### Wrong content type

```sh
curl -s -i http://localhost:8080/api/v1/delivery-orders \
  -H 'Content-Type: text/plain' \
  -H 'Idempotency-Key: example-invalid-7' \
  -d 'not json'
```

Expected: HTTP 415.
