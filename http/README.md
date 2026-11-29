# HTTP Client collections

Requests with tests for both APIs, in the [HTTP Client](https://www.jetbrains.com/help/idea/http-client-in-product-code-editor.html)
format of IntelliJ IDEA.

| File | Contents |
| --- | --- |
| `delivery-order-api.http` | Create and retrieve orders, business rejections, invalid requests, retrieval errors, health |
| `pricing-eligibility-api.http` | Eligible evaluations, business rejections, invalid requests, health |
| `http-client.env.json` | Environment `local`: `deliveryOrderBaseUrl` (`http://localhost:8080`), `pricingBaseUrl` (`http://localhost:8081`), `correlationId` |

**Use:** start the stack (`docker compose up --build --wait`), open a `.http` file in IntelliJ IDEA, select the
`local` environment, and run a single request or all requests in the file.

- Every request has tests for the expected status code and body; the results appear in the Services tool window.
- In `delivery-order-api.http`, the requests in "1. Create and retrieve" run in order: "create order" generates a new
  `idempotencyKey` and stores the created `orderId`, which the next requests reuse. The other requests generate a new
  key each time.
- Pricing requests use a new `requestId` each time.
- All test data is fictional.

To run from the command line with JetBrains' [`ijhttp`](https://www.jetbrains.com/help/idea/http-client-cli.html) runner:

```sh
ijhttp --env-file http/http-client.env.json --env local http/delivery-order-api.http http/pricing-eligibility-api.http
```
