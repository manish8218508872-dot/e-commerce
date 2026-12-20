# Laxmi Handicraft e-commerce design

## Scope

Launch a website for Laxmi Handicraft, a family business selling brass handicrafts. Customers can browse products, add in-stock variants to a cart, pay in the website checkout, and view their order status. Show a sold-out state for unavailable variants. Each sellable variant has a SKU. Start with one stock location and INR pricing.

Use Java, Spring Boot, and MySQL. Run the application and database locally with Docker Compose. Use Razorpay Standard Checkout as the proposed payment integration and begin in Test Mode. Save the customer's delivery address and the shipping charge quoted at checkout. A store operator handles dispatch and customer support for the first release.

## Architecture

Start with a modular monolith. Spring Boot deploys as one application, and each module owns its business rules and tables. Checkout coordinates modules through Java interfaces. Inventory reservation and order creation share a MySQL transaction, which lets checkout commit both changes together.

Serve the storefront from Cloudflare Pages and connect it to the Java API over HTTPS. The API and persistent MySQL database require separate hosting. An Oracle Cloud Always Free VM can run a test deployment when capacity is available. Oracle can reclaim idle free instances, so assess uptime and database backups before accepting live payments. [Cloudflare Pages](https://www.cloudflare.com/products/pages/) · [Oracle Always Free resources](https://docs.oracle.com/en-us/iaas/Content/FreeTier/freetier_topic-Always_Free_Resources.htm)

```mermaid
flowchart LR
    Customer[Storefront browser] --> API[REST API]
    Customer -->|Complete payment| Provider
    Operator[Store operator] --> API
    Provider[Payment provider] -->|Payment webhooks| API

    subgraph App[Spring Boot application]
        API --> Catalog
        API --> Cart
        API --> Checkout
        API --> Orders
        API --> Inventory
        API --> Payments
        Cart --> Catalog
        Checkout --> Catalog
        Checkout --> Cart
        Checkout --> Inventory
        Checkout --> Orders
        Checkout --> Outbox[Outbox]
        Worker[Background worker] --> Outbox
        Worker --> Checkout
        Worker --> Payments
    end

    Payments -->|Create payment order, capture, refund, query| Provider
    Catalog --> DB[(MySQL)]
    Cart --> DB
    Inventory --> DB
    Orders --> DB
    Payments --> DB
    Outbox --> DB
```

| Module | Responsibility |
| --- | --- |
| Catalog | Manage products, active SKUs, prices, and paginated browsing. |
| Cart | Keep a versioned list of the customer's selected SKUs and quantities. Cart quantities express intent and can exceed current availability. |
| Checkout | Validate cart version and prices, coordinate order creation and stock reservation, and drive the order through payment. |
| Inventory | Own stock counts, reservations, expiry, and stock adjustments. |
| Orders | Store customer-visible order status and snapshots of purchased items and prices. |
| Payments | Wrap the gateway, track payment attempts, and record incoming gateway events. Card details stay with the payment provider. |
| Background worker | Process durable payment tasks, expire reservations, and reconcile unsettled payments. |

## APIs

| Method and route | Behaviour |
| --- | --- |
| `GET /api/products?cursor=...` | List active products with pagination. |
| `GET /api/products/{id}` | Return product details, SKU options, prices, and displayed availability. Checkout rechecks availability. |
| `GET /api/cart` | Return the signed-in customer's cart, version, and current quote. |
| `PUT /api/cart/items/{skuId}` | Set the requested quantity. A quantity of zero removes the item. Increase the cart version when its contents change. |
| `POST /api/checkouts` | Accept cart version, delivery address, expected total and currency, and an `Idempotency-Key`. Return the created order and its status URL. Return `409 Conflict` for stale cart contents, a changed total, or unavailable stock. |
| `GET /api/orders/{id}` | Return the order and its current status to its owner. Once Razorpay has created a payment order, also return the public checkout details while the hold is active. |
| `POST /api/orders/{id}/payment-verification` | Verify the signed Razorpay Checkout response for the customer's order and trigger server-side payment reconciliation. |
| `PATCH /api/admin/inventory/{skuId}` | Apply an authorised stock adjustment. Reject adjustments that would take available stock below zero. |
| `POST /api/webhooks/payments` | Verify the gateway signature, store the event, and acknowledge duplicates by provider event ID. |

Scope checkout idempotency keys to the signed-in customer and store the request fingerprint with the resulting order ID in the checkout transaction. Retrying the same request returns the existing order. Reusing the key with a different payload returns `409 Conflict`. Lock or conditionally update the cart version during checkout and mark that version as checked out in the same transaction, so two different keys cannot create two orders from the same cart version. On terminal payment failure or expiry, advance the cart version if it still matches the checked-out version. This lets the customer retry with a fresh key and preserves any cart edits made while payment was pending.

## Data model

The [initial MySQL schema](schema.sql) uses MySQL 8.4 syntax and has been tested on MySQL 8.0.46. The payment and delivery schema changes described here are part of the launch design and still need a migration.

```mermaid
erDiagram
    PRODUCT ||--o{ SKU : has
    SKU ||--o| INVENTORY : tracks
    CART ||--o{ CART_ITEM : contains
    SKU ||--o{ CART_ITEM : selected_as
    CART ||--o{ ORDERS : generates
    ORDERS ||--|{ ORDER_ITEM : contains
    SKU ||--o{ ORDER_ITEM : purchased_as
    ORDERS ||--|| RESERVATION : holds
    RESERVATION ||--|{ RESERVATION_ITEM : contains
    INVENTORY ||--o{ RESERVATION_ITEM : supplies
    ORDERS ||--|| CHECKOUT_REQUEST : created_by
    ORDERS ||--|| PAYMENT_SESSION : initiates
    PAYMENT_SESSION ||--o{ PAYMENT_ATTEMPT : receives
    PAYMENT_SESSION ||--o{ OUTBOX : queues
    PAYMENT_ATTEMPT o|..o{ PAYMENT_EVENT : reconciles
```

| Table | Main fields and constraints |
| --- | --- |
| `product`, `sku` | A product has many SKUs. Each SKU has a unique code, current price in minor currency units, and an active flag. |
| `cart`, `cart_item` | Cart owner, version, last checked-out version, and one row per SKU in the cart. |
| `inventory` | One row per SKU with `available_quantity` and `held_quantity`. Both stay non-negative. |
| `reservation`, `reservation_item` | One reservation per order with status and expiration time. Items record held quantities by SKU. Index status and expiration for the expiry worker. |
| `orders`, `order_item` | Customer, status, delivery address, shipping charge, total, currency, and item snapshots such as SKU code, name, unit price, and quantity. Index customer ID and creation time for order history. |
| `checkout_request` | Unique customer and idempotency key, request fingerprint, and order ID. |
| `payment_session`, `payment_attempt`, `payment_event` | One Razorpay order per store order. Store its unique merchant receipt and provider order ID. One provider order can have multiple attempts, each with its own provider payment ID. Record events by provider and event ID and link them through the provider order and payment IDs. |
| `outbox` | Durable work items keyed by operation and its target. Create-payment-order tasks target the payment session. Capture and refund tasks target a specific provider payment. Retain operation keys across retries and use lease tokens to acknowledge work. |

The application supplies the authenticated customer's numeric ID and keeps one long-lived cart per customer. Checkout writes the order, item snapshots, reservation, payment session, idempotency record, and payment-order task in the same transaction. The idempotency record stores a SHA-256 fingerprint of the request. Run database sessions in UTC.

To apply the schema to an empty local database named `ecommerce` from the repository root:

```bash
mysql -u YOUR_DB_USER -p ecommerce < schema.sql
```

Use guarded updates inside the checkout transaction. To hold stock for a SKU, move its quantity from available to held only if the available quantity is sufficient. For multi-item orders, update SKUs in a stable order and roll back every hold if any SKU is short. Releasing a hold moves stock back into available. Confirming it removes that stock from held. Each stock change and its associated reservation transition commit together.

## Checkout and payment flow

```mermaid
sequenceDiagram
    actor C as Customer
    participant A as Spring Boot API
    participant D as MySQL
    participant W as Background worker
    participant P as Razorpay

    C->>A: Checkout with cart version and idempotency key
    A->>D: Save order, reserve stock, enqueue payment-order task
    A-->>C: 201 Created with order status URL
    W->>P: Create Razorpay order for the server-calculated total
    W->>D: Store Razorpay order ID
    C->>A: Get payment details for active hold
    C->>P: Open Razorpay Checkout and pay
    P->>A: Signed payment authorization event
    A->>D: Verify and record the event
    W->>D: Consume the unexpired reservation and enqueue capture
    W->>P: Capture payment
    P-->>W: Captured
    W->>D: Mark order confirmed after successful capture
    C->>A: Get order status
    A-->>C: CONFIRMED
```

1. **Reserve stock before showing payment.** Calculate the total from current prices and the shipping charge. If the quote is stale or any item is unavailable, return a conflict. Otherwise create the `PENDING_PAYMENT` order and its time-limited stock hold together. Create the Razorpay order outside that transaction using the stored total in paise and a stable, unique receipt. Pass the provider order ID and public key ID to the storefront while the hold is active. [Razorpay Standard Checkout](https://razorpay.com/docs/payments/payment-gateway/web-integration/standard/integration-steps/) · [Orders API](https://razorpay.com/docs/api/orders/create/)
2. **Verify authorization and allocate stock.** Verify the browser return using the stored Razorpay order ID. Verify webhook signatures against the raw body and deduplicate using Razorpay's event ID. Match the provider order, payment, amount, and currency before applying a payment event. Under the reservation lock, consume the unexpired hold, change the order to `PENDING_CAPTURE`, and enqueue capture together. [Checkout signature verification](https://razorpay.com/docs/payments/payment-gateway/web-integration/standard/integration-steps/) · [Webhook verification and retries](https://razorpay.com/docs/webhooks/validate-test/)
3. **Capture and confirm.** Confirm the order when server-side reconciliation verifies capture. Keep allocated inventory while a capture result is uncertain and query Razorpay before retrying. A verified terminal failure restores stock once. A declined individual attempt can be retried against the same Razorpay order while the hold is active. [Create an order](https://razorpay.com/docs/api/orders/create/) · [Capture settings](https://razorpay.com/docs/payments/payments/capture-settings/)
4. **Expire and reconcile.** Return held stock on expiry and stop offering payment details. If authorization arrives after expiry, leave it uncaptured under the verified manual-capture configuration. Razorpay refunds uncaptured authorizations after its capture window. If a payment is already captured after expiry, record and reconcile a refund without confirming the order. Confirm that the live merchant account supports manual capture before relying on this flow. Razorpay documents auto-capture exceptions for Direct Settlement merchants. [Razorpay capture settings](https://razorpay.com/docs/payments/payments/capture-settings/)

Run the first end-to-end checkout in Razorpay Test Mode. Live launch depends on merchant activation, account-specific capture settings, verified webhook delivery, and the business's shipping, return, privacy, and contact information. Keep provider API and webhook secrets on the server. [Razorpay merchant activation](https://razorpay.com/blog/razorpay-merchant-activation-checklist/)

## Reliability and verification

- **Last item** — Send two checkout requests for one available unit. Exactly one order should hold the unit.
- **Partial checkout failure** — Request two SKUs when only one has sufficient stock. Neither quantity should change.
- **Duplicate checkout** — Retry with the same key and send a second request with a different key for the same cart version. Only one order should exist.
- **Authorization versus expiry** — Run both operations against the same hold. Verify that only one transition changes stock, a late authorization stays uncaptured, and an unexpected late capture is routed to a refund.
- **Provider timeout or worker crash** — Simulate capture succeeding at the provider before the result is recorded locally. Verify that the worker reconciles the existing capture without charging twice or restoring the stock.
- **Access control** — Verify that customers can read only their own carts and orders, and that only store operators can adjust stock.

Log order IDs and payment attempt IDs for tracing. Track checkout latency, stock conflicts, reservation expiries, and the age of orders with unsettled payments. Benchmark against a stated dataset and concurrency level before deciding whether catalog caching or dedicated search would help.

## Implementation milestones

1. **Inventory reservation** — Implemented and verified on MySQL for partial rollback, last-unit contention, and expiry.
2. **Catalog, cart, and orders** — Add product browsing, cart versioning, price and delivery snapshots, and the checkout transaction that creates an order and reserves stock.
3. **Payment integration** — Connect Razorpay Test Mode. Test successful payments, expiry, duplicate webhooks, and recovery from ambiguous capture responses.
4. **Storefront and launch** — Publish the catalog, cart, and payment flow together after merchant activation and a successful end-to-end test.
