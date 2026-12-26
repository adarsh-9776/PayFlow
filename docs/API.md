# PayFlow HTTP API

Use relative paths through the browser proxy. Direct backend base URL `http://127.0.0.1:8081`. All money movements are simulated.
The 16 business routes below come from PaymentController, RefundController and WalletController.
Examples are illustrative snapshots, not a sequence of calls against the development database.
Replace every path placeholder with a UUID. No query parameters are required.

## Shared contract

- **Auth** accepts a [browser session](#browser-integration-decisions) or exactly one `X-API-Key: <merchant-key>` header (64 lowercase hexadecimal
  characters). Obtain it through the [local provisioning procedure](LOCAL.md#merchant-provisioning).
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
  or invalid credentials), 403 (access denied), 429 (quota), 503 (rate limiter unavailable) or 500
  (unexpected failure). Missing and foreign owned resources normally share 404. Invalid UUIDs,
  malformed JSON and bad parameters return 400. JSON routes can return 415 for unsupported media.
  Handle errors by status, not by matching English messages.

```json
{"status":429,"message":"Too many requests."}
```

## Business endpoints

The default quota is 100 authenticated requests per merchant per 60-second window, shared
across all 16 business routes. Login has its own [limits](ARCHITECTURE.md#browser-authentication). Admitted requests can still fail validation. Read `X-RateLimit-Limit` and
`X-RateLimit-Remaining` when present. On 429 respect `Retry-After` in seconds. A Redis
quota check failure returns 503 before business logic. A proxy timeout or session failure can leave the outcome uncertain. Avoid loops and keep the same key for a retry.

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

### 15. `GET /api/v1/wallets`

Auth, Page. Example: `GET /api/v1/wallets?page=0&size=20`.
Only the authenticated merchant's wallets appear. Currency ascending is deterministic
because each currency is unique per merchant. Invalid pagination returns 400.

**Request** — no body.

**Response** 200

```json
{
  "items": [
    {
      "id": "aaaabbbb-1234-4cde-8abc-000000000002",
      "merchantId": "aaaabbbb-1234-4cde-8abc-000000000001",
      "currency": "INR",
      "balance": 100,
      "createdAt": "2026-01-01T12:00:00Z",
      "updatedAt": "2026-01-01T12:01:00Z"
    }
  ],
  "page": 0,
  "size": 20,
  "totalElements": 1
}
```

### 16. `GET /api/v1/payments`

Auth, Page. Example: `GET /api/v1/payments?status=SUCCESS&page=0&size=20`.
Omit status for all payments or supply one exact value: PENDING, PROCESSING, SUCCESS
or FAILED. Blank, repeated or unknown status and invalid pagination return 400.
Results are ordered by createdAt descending, then PostgreSQL UUID descending.
Each item has the detail response fields. A successful payment can be fully refunded.
The status filter applies to payment status only.

**Request** — no body.

**Response** 200

```json
{
  "items": [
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
  ],
  "page": 0,
  "size": 20,
  "totalElements": 1
}
```

Both lists ignore client-supplied merchant identity. Do not send an idempotency key.
No matches return HTTP 200 with `{"items":[],"page":0,"size":20,"totalElements":0}`
at default pagination. An out-of-range page retains the matching total. Refresh from
page zero when changing filters. Neither endpoint permits public discovery.

## Browser integration decisions

Use a single origin with relative URLs. Browser authentication adds three
routes outside the 16 business operations. Do not cache session responses.
Use the exact configured Origin on both POST requests. The browser supplies
the cookie. No authentication endpoint takes an idempotency key.

| Method and route | Request body | Success |
|---|---|---|
| GET `/api/v1/auth/session` | None | 200 with session state and masked CSRF token |
| POST `/api/v1/auth/login` | JSON with username and password | 204, empty body and replacement cookie |
| POST `/api/v1/auth/logout` | None | 204, empty body and cookie deletion |

Illustrative anonymous bootstrap response and login body follow. Replace placeholders in memory only.

```json
{"authenticated":false,"csrfToken":"<masked token from server>"}
```

```json
{"username":"demo_user","password":"<entered interactively>"}
```

1. GET `/api/v1/auth/session` returns 200 with boolean `authenticated` and
   string `csrfToken`. Let the browser manage the HttpOnly cookie.
2. POST `/api/v1/auth/login` with JSON string fields `username` and `password`,
   the browser's Origin and `X-CSRF-TOKEN` from step 1. Success returns 204.
   Repeat step 1 to obtain the new token after session rotation.
3. Send the latest token in `X-CSRF-TOKEN` on **all** browser business requests,
   including reads. Never mix the cookie with X-API-Key. Keep idempotency
   headers unchanged. Reload restores the session through step 1.
4. POST `/api/v1/auth/logout` with Origin and CSRF header, no body. A 204
   confirms invalidation. Do not assume an interrupted logout succeeded.

Invalid credentials or an expired session return 401. Invalid origin, CSRF
or mixed credentials return 403. A repeated login while signed in returns
409. Respect 429 Retry-After. A storage outage can return 503. No automatic
mutation retries. Credentials and tokens must stay out of URLs and logs.

**Money.** Read response text with a lossless JSON parser that retains numeric tokens
before conversion. Ordinary response.json() can already lose digits. Keep form inputs
as decimal strings. Validate precision, split the digits, pad the fractional part to
four places and use BigInt units of 0.0001 for exact local arithmetic. For example,
999999999999999.9999 corresponds to 9999999999999999999 units. Use a lossless
serializer to emit validated unquoted decimal tokens, never a float or raw BigInt.
Support exponent notation when reading numbers. Refresh authoritative balances
after mutations. Transaction resultingBalance describes the original operation.
The dashboard labels timestamps in UTC. Check FAILED even on HTTP 200.

**Recipient.** Collect the receiver wallet UUID manually. Before submitting, show
the complete UUID, source wallet, amount and currency for explicit confirmation.
This confirms the entered destination only. It cannot establish recipient identity.

**Public deployment.** Use HTTPS and review [session security](ARCHITECTURE.md#browser-authentication).
Keep routing same-origin. No recipient verification or public registration is provided.
