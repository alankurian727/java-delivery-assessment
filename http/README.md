# HTTP requests

Plain HTTP requests for both APIs, one file per API. They use only the common `.http` format, so they run in
IntelliJ IDEA, VS Code (REST Client or httpyac extension) and other `.http` clients.

| File | Contents |
| --- | --- |
| `delivery-order-api.http` | Create and retrieve orders, idempotency (repeat and conflict), business rejections, invalid requests, retrieval errors, health |
| `pricing-eligibility-api.http` | Eligible evaluations, business rejections, invalid requests, health |

**Use:** start the stack (`docker compose up --build --wait`), open a file and send the requests one by one.

- Each request has an `# Expected:` comment with the response it should get.
- The base URL is set at the top of each file (`@baseUrl`).
- Run "Create order" first, then paste its `orderId` into `@orderId` at the top of the file to run "Get order".
- The `Idempotency-Key` values are fixed examples: sending a request again returns the same result. To create a new
  order, change the key.
- All test data is fictional.
