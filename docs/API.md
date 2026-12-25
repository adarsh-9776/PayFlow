# PayFlow business API

Local base URL `http://127.0.0.1:8081`. All money movements are simulated.
The 14 routes below come from PaymentController, RefundController and WalletController.
Examples are illustrative snapshots, not a sequence of calls against the development database.
Replace every path placeholder with a UUID. No query parameters are required.

## Shared contract

- **Auth** means exactly one `X-API-Key: <merchant-key>` header (64 lowercase hexadecimal
  characters). Obtain it through the [local provisioning procedure](../README.md#merchant-authentication).
  Merchant identity comes from the principal. Never submit a merchant ID to select the sender.
- **JSON** means `Content-Type: application/json`. Send only the fields shown. For requests marked
  “no body”, do not send JSON, including for processing.
- **Key** means `Idempotency-Key: <operation-id>`. Generate a fresh UUID per intent and retain
  it across timeouts and retries. Use one nonblank value of at most 255 characters. Never use
  credentials. Refunds and transfers reject commas and any run of 64 hexadecimal characters.
  Manual mutations, transfers and refunds explicitly require one header. Payment creation
  binds a single string, so clients should avoid repeated or combined header values.
- **Money** means a positive JSON number with at most 15 integer digits and 4 fractional
  digits after removing trailing zeros. Extra trailing zeros are equivalent. Maximum balance is 999999999999999.9999.
  Currency matches `[A-Z]{3}` (syntax only). No conversion or fees.
- **Page** means optional integer query parameters `?page=0&size=20` with these defaults.
  Page starts at zero, size is 1–100 and page × size must fit a signed 32-bit integer.
  Each response includes items, page, size and totalElements. New inserts can shift later pages.
- Successful 201 responses include a relative `Location`. All routes can return 401 (missing
  or invalid key), 403 (access denied), 429 (quota), 503 (rate limiter unavailable) or 500
  (unexpected failure). Missing and foreign owned resources normally share 404. Invalid UUIDs,
  malformed JSON and bad parameters return 400. JSON routes can return 415 for unsupported media.
  Handle errors by status, not by matching English messages.

```json
{"status":429,"message":"Too many requests."}
```

The default quota is 100 authenticated requests per merchant per 60-second window, shared
across routes. Admitted requests can still fail validation. Read `X-RateLimit-Limit` and
`X-RateLimit-Remaining` when present. On 429 respect `Retry-After` in seconds. A Redis
failure returns 503 before business logic. Avoid loops and keep the same key for a retry.

### 1. `POST /api/v1/wallets`

Auth, JSON. One zero-balance wallet per merchant and currency. Invalid currency returns 400 and a duplicate returns 409. After a timeout, avoid blind creation retries.

**Request**

```json
{
  "currency": "INR"
}
```

**Response** 201

```json
{
  "id": "aaaabbbb-1234-4cde-8abc-000000000002",
  "merchantId": "aaaabbbb-1234-4cde-8abc-000000000001",
  "currency": "INR",
  "balance": 0,
  "createdAt": "2026-01-01T12:00:00Z",
  "updatedAt": "2026-01-01T12:00:00Z"
}
```

### 2. `GET /api/v1/wallets/{id}`

Auth. Use an owned wallet ID. Invalid ID returns 400, missing or foreign wallet 404.

**Request** — no body.

**Response** 200

```json
{
  "id": "aaaabbbb-1234-4cde-8abc-000000000002",
  "merchantId": "aaaabbbb-1234-4cde-8abc-000000000001",
  "currency": "INR",
  "balance": 100,
  "createdAt": "2026-01-01T12:00:00Z",
  "updatedAt": "2026-01-01T12:01:00Z"
}
```

### 3. `POST /api/v1/wallets/{id}/credit`

Auth, JSON, Key. Simulated funding. Use Money and matching currency. Invalid input returns 400, unknown wallet 404, overflow or conflicting key 409. Credit and debit share one key space per wallet.

**Request**

```json
{
  "amount": 100,
  "currency": "INR"
}
```

**Response** 200 including retries

```json
{
  "id": "aaaabbbb-1234-4cde-8abc-000000000007",
  "walletId": "aaaabbbb-1234-4cde-8abc-000000000002",
  "type": "CREDIT",
  "amount": 100,
  "resultingBalance": 100,
  "createdAt": "2026-01-01T12:01:00Z"
}
```

### 4. `POST /api/v1/wallets/{id}/debit`

Auth, JSON, Key. Manual withdrawal. Use Money and matching currency. Invalid input returns 400, unknown wallet 404, insufficient funds or conflicting key 409. For both manual operations, retries must match type, numeric amount and currency. They return the original transaction and its historical balance.

**Request**

```json
{
  "amount": 10,
  "currency": "INR"
}
```

**Response** 200 including retries

```json
{
  "id": "aaaabbbb-1234-4cde-8abc-000000000008",
  "walletId": "aaaabbbb-1234-4cde-8abc-000000000002",
  "type": "DEBIT",
  "amount": 10,
  "resultingBalance": 90,
  "createdAt": "2026-01-01T12:02:00Z"
}
```

### 5. `GET /api/v1/wallets/{id}/transactions`

Auth, Page. Newest sequence first. Invalid page or UUID returns 400, missing or foreign wallet 404. Manual rows omit source IDs. Linked rows include paymentId, refundId or transferId. Types are CREDIT and DEBIT.

**Request** — no body.

**Response** 200 for ?page=0&size=1

```json
{
  "items": [
    {
      "id": "aaaabbbb-1234-4cde-8abc-000000000009",
      "walletId": "aaaabbbb-1234-4cde-8abc-000000000002",
      "type": "DEBIT",
      "amount": 25,
      "resultingBalance": 75,
      "createdAt": "2026-01-01T12:03:00Z",
      "paymentId": "aaaabbbb-1234-4cde-8abc-000000000003"
    }
  ],
  "page": 0,
  "size": 1,
  "totalElements": 2
}
```

### 6. `POST /api/v1/payments`

Auth, JSON, Key. Use Money. Invalid inputs return 400. A key is scoped to the merchant. Changing amount or currency returns 409. A retry reads the current payment. Creation neither reserves nor debits funds.

**Request**

```json
{
  "amount": 25,
  "currency": "INR"
}
```

**Response** 201 new, 200 equivalent retry

```json
{
  "id": "aaaabbbb-1234-4cde-8abc-000000000003",
  "merchantId": "aaaabbbb-1234-4cde-8abc-000000000001",
  "amount": 25,
  "currency": "INR",
  "status": "PENDING",
  "createdAt": "2026-01-01T12:02:00Z",
  "updatedAt": "2026-01-01T12:02:00Z",
  "refundedAmount": 0,
  "remainingRefundableAmount": 0,
  "refundStatus": "NOT_REFUNDED"
}
```

### 7. `POST /api/v1/payments/{id}/process`

Auth. Send zero bytes. Even an empty JSON object returns 400. Unknown payment returns 404. Only PENDING can run. Missing wallet or insufficient funds returns 409 and leaves PENDING. A decline returns FAILED without a debit. A repeated terminal attempt returns 409. After an uncertain result, read the payment first.

**Request** — no body.

**Response** 200 for either terminal outcome

```json
{
  "id": "aaaabbbb-1234-4cde-8abc-000000000003",
  "merchantId": "aaaabbbb-1234-4cde-8abc-000000000001",
  "amount": 25,
  "currency": "INR",
  "status": "SUCCESS",
  "createdAt": "2026-01-01T12:02:00Z",
  "updatedAt": "2026-01-01T12:03:00Z",
  "refundedAmount": 0,
  "remainingRefundableAmount": 25,
  "refundStatus": "NOT_REFUNDED"
}
```

### 8. `GET /api/v1/payments/{id}`

Auth. Invalid ID returns 400, missing or foreign payment 404. Status is PENDING, PROCESSING, SUCCESS or FAILED. Refund status is NOT_REFUNDED, PARTIALLY_REFUNDED or FULLY_REFUNDED. Without a successful linked debit the refundable amount is zero.

**Request** — no body.

**Response** 200

```json
{
  "id": "aaaabbbb-1234-4cde-8abc-000000000003",
  "merchantId": "aaaabbbb-1234-4cde-8abc-000000000001",
  "amount": 25,
  "currency": "INR",
  "status": "SUCCESS",
  "createdAt": "2026-01-01T12:02:00Z",
  "updatedAt": "2026-01-01T12:03:00Z",
  "refundedAmount": 5,
  "remainingRefundableAmount": 20,
  "refundStatus": "PARTIALLY_REFUNDED"
}
```

### 9. `POST /api/v1/payments/{paymentId}/refunds`

Auth, JSON, Key. Use Money up to the remaining amount. Omit reason or provide up to 255 UTF-16 code units after stripping outer whitespace. Blank becomes null. NUL and 64 consecutive hex characters are rejected. Invalid input returns 400, unknown payment 404. Only a successful wallet-funded payment qualifies. The original wallet receives the credit. A payment-scoped retry compares numeric amount and normalized case-sensitive reason. Conflicts, ineligible payments, over-refunds or wallet overflow return 409. A full refund uses the entire remainder. SUCCESS is preserved.

**Request**

```json
{
  "amount": 5,
  "reason": "Returned item"
}
```

**Response** 201 new, 200 equivalent retry

```json
{
  "id": "aaaabbbb-1234-4cde-8abc-000000000005",
  "paymentId": "aaaabbbb-1234-4cde-8abc-000000000003",
  "amount": 5,
  "currency": "INR",
  "reason": "Returned item",
  "createdAt": "2026-01-01T12:04:00Z"
}
```

### 10. `GET /api/v1/payments/{paymentId}/refunds`

Auth, Page. Newest createdAt first, then descending UUID. Invalid parameters return 400, missing or foreign payment 404.

**Request** — no body.

**Response** 200

```json
{
  "items": [
    {
      "id": "aaaabbbb-1234-4cde-8abc-000000000005",
      "paymentId": "aaaabbbb-1234-4cde-8abc-000000000003",
      "amount": 5,
      "currency": "INR",
      "reason": "Returned item",
      "createdAt": "2026-01-01T12:04:00Z"
    }
  ],
  "page": 0,
  "size": 20,
  "totalElements": 1
}
```

### 11. `GET /api/v1/payments/{paymentId}/refunds/{refundId}`

Auth. Malformed UUIDs return 400. The refund must belong to this owned payment (404 otherwise).

**Request** — no body.

**Response** 200

```json
{
  "id": "aaaabbbb-1234-4cde-8abc-000000000005",
  "paymentId": "aaaabbbb-1234-4cde-8abc-000000000003",
  "amount": 5,
  "currency": "INR",
  "reason": "Returned item",
  "createdAt": "2026-01-01T12:04:00Z"
}
```

### 12. `POST /api/v1/wallets/{walletId}/transfers`

Auth, JSON, Key. Use the owned sender wallet and Money. Receiver must be another merchant in the same currency. Invalid input returns 400. Missing wallets or a foreign sender return 404. Same wallet, same merchant, currency mismatch, insufficient funds, overflow or a conflicting sender-scoped key return 409. A retry must match both receiver UUID and numeric amount. A different valid receiver on a reused key conflicts even if absent.

**Request**

```json
{
  "receiverWalletId": "aaaabbbb-1234-4cde-8abc-000000000004",
  "amount": 15
}
```

**Response** 201 new, 200 equivalent retry

```json
{
  "id": "aaaabbbb-1234-4cde-8abc-000000000006",
  "senderWalletId": "aaaabbbb-1234-4cde-8abc-000000000002",
  "receiverWalletId": "aaaabbbb-1234-4cde-8abc-000000000004",
  "amount": 15,
  "currency": "INR",
  "createdAt": "2026-01-01T12:05:00Z"
}
```

### 13. `GET /api/v1/wallets/{walletId}/transfers`

Auth, Page. Both incoming and outgoing transfers appear by descending createdAt then ID. Invalid parameters return 400, missing or foreign wallet 404. Compare senderWalletId with the current wallet to determine direction.

**Request** — no body.

**Response** 200

```json
{
  "items": [
    {
      "id": "aaaabbbb-1234-4cde-8abc-000000000006",
      "senderWalletId": "aaaabbbb-1234-4cde-8abc-000000000002",
      "receiverWalletId": "aaaabbbb-1234-4cde-8abc-000000000004",
      "amount": 15,
      "currency": "INR",
      "createdAt": "2026-01-01T12:05:00Z"
    }
  ],
  "page": 0,
  "size": 20,
  "totalElements": 1
}
```

### 14. `GET /api/v1/wallets/{walletId}/transfers/{transferId}`

Auth. Use either participating wallet owned by the caller. Invalid IDs return 400. Unrelated transfers and foreign wallets return 404. The other wallet balance is private.

**Request** — no body.

**Response** 200

```json
{
  "id": "aaaabbbb-1234-4cde-8abc-000000000006",
  "senderWalletId": "aaaabbbb-1234-4cde-8abc-000000000002",
  "receiverWalletId": "aaaabbbb-1234-4cde-8abc-000000000004",
  "amount": 15,
  "currency": "INR",
  "createdAt": "2026-01-01T12:05:00Z"
}
```

## Browser integration decisions

Use relative `/api/v1` paths behind a same-origin development proxy. Separate ports are
different origins. The current security chain has no browser CORS allowlist. JSON and
custom headers trigger a preflight from a different origin. A proxy solves routing only.
Never bundle merchant credentials in JavaScript, build-time variables, URLs, storage or logs.
A shared proxy that adds one merchant key for everyone would give every visitor that merchant's
authority, including simulated credit. A production browser client needs an approved trusted
server-side identity boundary. The monitoring Bearer token is never a frontend credential.

The API accepts decimal JSON numbers. Keep input as decimal text until validated and use
lossless decimal parsing and serialization for the full range. Standard JavaScript Number
can lose precision before rendering. Never recompute authoritative balances in the browser.
Refresh the wallet after mutations and the payment after refunds. An idempotent manual
response shows the original resultingBalance. Render UTC ISO 8601 instants in the user's
time zone and keep the original values for diagnostics. PROCESSING can be transient within
a single transaction. A 200 processing response must be checked for FAILED.

### Decisions requiring approval

- There is no merchant login, self-service provisioning or browser session. Decide how
  a trusted server will authenticate users and map them to merchant credentials.
- There is no endpoint to list wallets or payments or resolve a wallet by currency.
  A demo can retain returned UUIDs or use operator-provided IDs. An existing merchant
  cannot reconstruct a complete dashboard after losing them. Consider owner-scoped lists.
- A recipient UUID must be supplied out of band. Decide whether recipient confirmation
  is needed before enabling transfers. No public directory exists.
- If separate origins are mandatory, specify exact allowed origins, request headers,
  methods and exposed response headers (Location, Retry-After and both quota headers)
  before changing CORS. No browser policy or endpoint was added here.
