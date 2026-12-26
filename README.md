# PayFlow

PayFlow is a Java backend portfolio project with a React merchant workspace for **simulated payments only**.
It never contacts a payment provider or moves real money. The problem it addresses
is keeping balances, transaction history and events consistent when a request is
retried, two operations compete for the same balance, or Kafka is unavailable.

One Spring Boot application, `payment-service`, contains the API, outbox publisher
and event consumer. Merchants can fund and debit simulated wallets, transfer funds,
process payments and issue full or partial refunds. Creating a payment reserves
nothing. Approval debits the merchant's wallet in the payment currency.

- [API reference](docs/API.md) covers all 16 business routes, request and response
  examples, error handling and browser integration decisions.
- [Architecture](docs/ARCHITECTURE.md) explains the transaction boundaries, database
  guarantees, lock order, delivery semantics and operational trade-offs.
- [Local setup](#run-the-complete-stack-in-docker) and [merchant provisioning](#merchant-authentication)
  describe how to start and authenticate. See [build and test](#build-and-test) for verification.

The backend uses Java 21, Spring Boot 4.2.0, Spring MVC, Spring Security, Jakarta
Validation, Spring Data JPA, Hibernate, PostgreSQL, Flyway, Redis with Lettuce and
Apache Kafka with Spring Kafka. Actuator and Micrometer supply metrics to Prometheus
and Grafana. The Maven Wrapper builds the project. JUnit, Mockito and Testcontainers
support testing. Docker Compose and local Kubernetes provide alternate deployment
workflows. GitHub Actions defines CI. Hosted execution is pending.

**Frontend readiness (Phase 2.1).** Authenticated merchants can call
`GET /api/v1/wallets?page=0&size=20` (currency ascending) and
`GET /api/v1/payments?page=0&size=20&status=SUCCESS` (newest first).
Omit status for all payments. Both lists require a browser session or X-API-Key, accept sizes 1–100,
share the Redis quota and return items, page, size and totalElements. V8 adds the
merchant payment history index. Rebuild old application images to use these routes.

**Merchant workspace (Phase 3.1).** From [frontend](frontend/README.md),
run `npm ci` and `npm run dev`, then open http://127.0.0.1:5173/access.
Explore sample data offline or start the backend and sign in with a [provisioned account](#browser-accounts).
The loopback Vite proxy forwards authenticated requests to 127.0.0.1:8081.
The browser checks its Redis session on startup. Each dashboard refresh reads up to 20 wallets and the
20 newest payments. Activity, status counts and per-currency refund sums cover
only the loaded records. Original decimal tokens and scaled BigInt units preserve
four-place precision. Live access requires native JSON reviver source tokens,
JSON.rawJSON and BigInt. Failed reads never substitute sample data.

Logout clears private views, cancels outstanding requests and asks the server
to invalidate the session. Reload restores valid sessions. A 401 or 403 clears
private state. Respect Retry-After on 429. Connection failures are separate
from invalid credentials. Review [browser security](docs/ARCHITECTURE.md#browser-authentication).
Use Wallets to create currency wallets and confirm simulated credits and debits.
Use Payments to filter records, create pending payments and confirm processing.
Creation moves no funds. Only server approval debits the matching wallet.
After an uncertain outcome, follow the [recovery instructions](frontend/README.md#confirmation-and-recovery).
Reload and logout discard retry keys. If a confirmed operation is followed
by a read failure, refresh the record without submitting the operation again.
The UI covers [all 16 business endpoints](frontend/README.md#live-api-inventory).
Select a successful wallet-funded payment to refund part or all of the
remaining amount and inspect its refunds. Select a wallet to send simulated
funds, inspect incoming and outgoing transfers or page through its ledger.
Check the recipient wallet UUID independently. The application cannot
verify recipient identity. There is no global refund or transaction feed.
The [containerized workspace](frontend/README.md#production-build-on-localhost)
serves the same simulated workflows through Nginx. Keep access local.

**Frontend QA (Phase 2.6).** Run the Maven Wrapper verification first. Then
run `npm ci`, `npm run lint`, `npm test`, `npm run build`, `npm audit` and
`npm run test:browser` from `frontend/`. The [browser guide](frontend/README.md#browser-verification)
describes the disposable database, Redis, browser requirements and test boundaries.
The browser suite compares simulated financial outcomes with PostgreSQL records.
It runs locally, separately from backend CI.

## Run the complete stack in Docker

Use Docker Desktop with Linux containers, BuildKit and a recent Docker Compose
plugin. The root compose.yaml retains the host-Java workflow. Add
compose.stack.yaml for the Java service, React production build and internal monitoring.
Use the same files and project name for every lifecycle command. Stop the
host JVM first to release 8081. The two workflows share the default development
volumes. Use the smoke script below for a separate disposable workload.

### Architecture and networking

| Service | Internal address | Default Windows loopback port |
| --- | --- | --- |
| React and Nginx | frontend:8080 | 8080 |
| Payment API and Actuator | payment-service:8081 | 8081 |
| PostgreSQL | postgres:5432 | 15432 |
| Kafka | kafka:29092 | 19092 via the separate LOCAL listener |
| Redis | redis:6379 | 16379 |
| Prometheus | prometheus:9090 | 9090 |
| Grafana | grafana:3000 | 3000 |

Compose supplies DNS on its project network. Each container has its own
loopback interface. The service listens on 0.0.0.0 inside its container and
publishes only on Windows 127.0.0.1. Java launched directly on Windows
still binds to 127.0.0.1. Kafka advertises the INTERNAL listener to the
service. The overlay replaces the Prometheus configuration mount with
monitoring/prometheus.container.yml. Its authenticated scrape goes directly
to payment-service. Grafana uses the provisioned internal Prometheus URL.
No Windows Firewall changes or host gateway are required for this workflow.

### Setup and lifecycle

1. On first setup copy .env.example to .env without overwriting an existing
   file. Set PAYFLOW_DB_USER and a strong random PAYFLOW_DB_PASSWORD. Keep
   the original credentials for an initialized PostgreSQL volume. Set
   PAYFLOW_REDIS_PASSWORD to a separate random hexadecimal string of at least
   32 characters. Random hex avoids quoting and dollar interpolation problems.
   Shell variables override .env values. Never publish rendered Compose output.
2. Follow **Start monitoring** below to generate the two ignored secret files.
   Skip its host Java launch. Compose mounts the scrape token as a Spring
   configuration tree entry and as a Prometheus credentials file. The
   Grafana password initializes a fresh Grafana volume. Set PAYFLOW_TOKEN_FILE
   and PAYFLOW_GRAFANA_FILE to override the respective paths if needed.
3. Run in PowerShell from the project root. The first build downloads Maven
   and dependencies. No local JAR is needed.

```powershell
$stack = @('-f','compose.yaml','-f','compose.stack.yaml','--profile','monitoring')
docker compose @stack config --quiet
docker compose @stack up -d --build --wait --wait-timeout 240
docker compose @stack ps
curl.exe -I http://127.0.0.1:8080/access
curl.exe -i http://127.0.0.1:8081/actuator/health
docker compose @stack logs --tail 50 payment-service
```

Open http://127.0.0.1:8080/access using a [provisioned browser account](#browser-accounts).
Port settings PAYFLOW_FRONTEND_PORT, PAYFLOW_APP_PORT, PAYFLOW_DB_PORT, PAYFLOW_KAFKA_PORT,
PAYFLOW_REDIS_PORT, PAYFLOW_PROMETHEUS_PORT and PAYFLOW_GRAFANA_PORT
control host mappings. Internal ports remain fixed. Check the target in
Prometheus and open the provisioned Grafana dashboard as described below.
Use the existing merchant provisioning instructions with the same project.

```powershell
docker compose @stack restart payment-service
docker compose @stack stop
docker compose @stack up -d --wait --wait-timeout 240
```

Use up with --build after source changes. Restart reuses the existing
container configuration. Use up after changing environment variables or
mounts. To switch back, stop the stack, start the host dependencies with
the base file, launch Java as described under **Run the service**, then
recreate Prometheus with the base file to restore its host target.

**Warning: Removing Docker volumes can permanently delete financial records.**
Avoid `docker compose down -v`, volume removal and prune operations.
PostgreSQL holds the ledger, Flyway history, outbox and consumer receipts.
Kafka, Prometheus and Grafana have separate named volumes. Redis counters
are volatile. Redis replaces its startup shell with the server process
so SIGTERM reaches PID 1. Volume persistence does not replace backups.

### Image design and interview questions

- **Image versus container?** An image is a reusable filesystem and startup
  specification. A container is a running or stopped instance with its own
  writable layer. Persistent data belongs on volumes outside that layer.
- **Why multiple stages?** The Temurin 21 JDK builds the executable JAR
  using the Maven Wrapper. The final Alpine JRE receives only the application
  JAR. The wrapper script is normalized for Windows checkouts. Tests run
  separately with Docker access during Maven verification.
- **How does caching work?** COPY puts the wrapper and POMs before frequently
  edited sources. BuildKit caches Maven downloads between runs. The build
  context allows only required production inputs. Update .dockerignore when
  introducing new resource types. Never put secrets in source or build args.
- **Why a numeric USER and exec-form ENTRYPOINT?** UID/GID 10001 runs
  the root-owned application JAR. Java receives SIGTERM directly. Spring
  has a 15-second timeout per shutdown phase within Compose's 60-second
  stop budget. A forced kill can still interrupt work. Pending outbox rows
  survive in PostgreSQL for later delivery.
- **What does healthy mean?** Compose waits for PostgreSQL, Redis and Kafka
  before launching Java. JDBC connection establishment is limited to five
  seconds and pool acquisition to ten seconds. The image checks public
  health every ten seconds with a startup grace period. Health alone does
  not guarantee Redis or Kafka delivery. Dependencies can fail after startup.
  The restart policy retries nonzero exits up to three times. An unhealthy
  running process alone does not trigger restart.

This is a local single-instance stack with plaintext internal traffic and
trusted network peers. Docker administrators can inspect environment-based
database and Redis credentials. Use restricted network access, managed
secrets, TLS, production ACLs, backups, resource limits, image scanning
and regular base-image updates before production. Version tags can move.
Pinning a digest fixes the exact image content and requires an explicit
update when patches are released. Inspecting an image for known credentials
does not establish vulnerability status or verify a publisher signature.

### Isolated full-stack smoke test

Run `python scripts/stack_smoke.py` with Python 3.11+ from the repository
root. Only the standard library is used. Keep ports 28081, 25432, 29092,
26379, 29090 and 23000 free. The script ignores local PayFlow overrides,
uses .env.example with random credentials and a fresh project name, builds
the image and starts six containers. It provisions only synthetic merchants.
It checks SQL ledger entries, API isolation, retries, rate limiting, Redis
recovery, monitoring, Kafka redelivery and pending event recovery across
application and PostgreSQL recreation. It deliberately stops isolated
dependencies. A finally block stops the project and temporary secret files
are removed. Each run retains its own volumes, stopped containers and image,
which consume disk space. Stopped containers retain runtime environment
metadata visible to Docker administrators. Keep the printed project name
for inspection. The script exits with a nonzero status on failure. If the
script is interrupted, inspect the printed project and stop its containers
without removing volumes.

The smoke test complements `.\mvnw.cmd clean verify`. Maven runs the
existing isolated test suite independently from this Compose project.

## Merchant authentication

Start PostgreSQL, Redis, Kafka and the application as described below. Flyway
must apply V9 before provisioning browser accounts. The health endpoint,
session bootstrap and CSRF-protected login are available without a merchant.
Programmatic clients send a single `X-API-Key` header without a session cookie. Use synthetic data
only. Never send card numbers, security codes or bank credentials.

### Provision a local test merchant

In a separate PowerShell 7.2+ terminal at the repository root, run this block
once. It generates 32 random bytes as lowercase hexadecimal text, hashes that
text with SHA-256 and sends only the digest to PostgreSQL. It requires local
Docker administrator access. Do not print the header variable, enable HTTP
tracing or put keys in URLs, source files, command arguments or Git.

```powershell
$base = 'http://127.0.0.1:8081/api/v1/payments'
$headers = & {
    $bytes = [System.Security.Cryptography.RandomNumberGenerator]::GetBytes(32)
    $key = [Convert]::ToHexString($bytes).ToLowerInvariant()
    $digest = [System.Security.Cryptography.SHA256]::HashData([Text.Encoding]::ASCII.GetBytes($key))
    $hash = [Convert]::ToHexString($digest).ToLowerInvariant()
    "INSERT INTO merchant_api_keys (key_hash) VALUES ('$hash');" |
        docker compose exec -T postgres sh -c 'psql -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB"' |
        Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'Merchant provisioning failed.' }
    @{ 'X-API-Key' = $key }
}
```

Keep this client terminal open for the examples. Closing it discards the
local key. Running the block again creates a different merchant. For access
across sessions, use a trusted secret manager. An administrator can replace
the digest for a verified merchant UUID to rotate the key or delete the key
row to revoke access on subsequent requests. There is no public enrollment
endpoint. Existing V1 payments are never automatically assigned to a key.

### Browser accounts

V9 creates `merchant_accounts` without seeding credentials. Use the existing
local merchant procedure above first. A trusted operator must independently
verify which UUID belongs to the merchant. In the intended local Docker Compose
project, list IDs without printing key hashes and run the interactive helper:

```powershell
docker compose exec postgres sh -c 'psql -U "$POSTGRES_USER" -d payment_service -c "SELECT merchant_id FROM merchant_api_keys"'
python -B scripts/provision_browser.py
```

The helper accepts a verified UUID, a unique lowercase username (3–64 ASCII
letters, digits, dot, underscore or hyphen, starting with a letter or digit)
and a hidden password of 15–256 characters. Use a password manager and a trusted
terminal. Avoid command-line passwords, tracing and SQL logging. Only a salted
PBKDF2 hash reaches PostgreSQL. There is no public registration or account recovery.
API key revocation and browser account revocation are independent. As a database
operator, use parameterized SQL against the verified merchant ID to set
`enabled=false` to disable browser access or update `session_version=gen_random_uuid()`
to revoke all current sessions. Check that exactly one row changed. Password
changes also invalidate existing sessions on the next request.

For host Java with Vite, set `$env:PAYFLOW_BROWSER_ORIGIN='http://127.0.0.1:5173'`
in the backend shell before launch. Compose defaults to the loopback frontend
port and local Kubernetes uses `http://127.0.0.1:8080` via port forwarding.
Cookies are shared across ports on the same host. Use separate profiles for
different environments and never mix browser cookies with programmatic keys.
Rebuild both images and refresh the local cluster image imports after changes.

Without a configured origin, browser login is closed and the cookie is Secure.
For HTTPS use one exact `PAYFLOW_BROWSER_ORIGIN` such as `https://merchant.example.org`
without a trailing slash. Only explicit HTTP loopback uses a non-Secure development
cookie. The local Compose and Kind examples must remain private. Production still
requires TLS termination, trusted proxy controls, secret management, protected
Redis and PostgreSQL, auditing, key rotation and security review. Sessions use
a 15-minute idle timeout and an eight-hour absolute limit. See the
[session protocol](docs/API.md#browser-integration-decisions).

### Security architecture and limitations

For programmatic clients, Spring Security runs a stateless API-key filter.
`MerchantAuthenticationManager` looks up the digest and returns a UUID
principal with the merchant role and no credentials. This fast digest is
for high-entropy machine-generated keys only. Never use human passwords.
There is one key per merchant. The controller passes the authenticated ID
to the service. Repository queries scope reads and row locks to both IDs.
A merchant ID supplied in JSON cannot change ownership.

Local HTTP is restricted to loopback. Anyone possessing a valid key can
act as that merchant. Use TLS before any network deployment.
Automatic key expiry, automated key rotation, production HTTPS configuration
and production auditing are outside this phase. Rotation replaces the digest
for the same merchant in a single update. Verify the affected row count and
switch clients to the new key. Revocation does not cancel in-flight requests.
Closing the client shell alone does not revoke the key.

There is no merchant foreign key on payments or wallets. The key table
stores credentials, not a merchant registry. Removing a credential leaves
payment history intact. Never assign an existing merchant UUID to another
merchant. Keep the API key separate from all other request data, especially
the idempotency key, which is stored with the payment or wallet transaction.

## Simulated wallet API

**Local simulation only. Never expose this credit endpoint as an unrestricted
funding endpoint in a real financial system.** Any authenticated merchant
can credit its own simulated wallet. No deposit, settlement, bank transfer
or currency conversion takes place. A real credit would require independent
funding verification and authorization.

Use the client terminal and `$headers` from the provisioning instructions.
The authenticated merchant owns the wallet. Requests for missing and foreign
wallets return the same 404 response. Missing or invalid API keys return 401.

| Method and path | Result |
| --- | --- |
| POST /api/v1/wallets | 201 with a zero balance and a Location header. Duplicate currency returns 409. |
| GET /api/v1/wallets/{id} | 200 with the current wallet and balance |
| POST /api/v1/wallets/{id}/credit | 200 with the recorded credit |
| POST /api/v1/wallets/{id}/debit | 200 with the recorded debit. Insufficient funds return 409. |
| GET /api/v1/wallets/{id}/transactions?page=0&size=20 | 200 with items, page, size and totalElements |

```powershell
$wallets = 'http://127.0.0.1:8081/api/v1/wallets'
$wallet = Invoke-RestMethod -Method Post -Uri $wallets -Headers $headers `
    -ContentType 'application/json' -Body '{"currency":"INR"}'
$url = "$wallets/$($wallet.id)"
Invoke-RestMethod -Method Post -Uri "$url/credit" -ContentType 'application/json' `
    -Headers ($headers + @{ 'Idempotency-Key' = 'credit-101' }) `
    -Body '{"amount":100.25,"currency":"INR"}'
Invoke-RestMethod -Method Post -Uri "$url/debit" -ContentType 'application/json' `
    -Headers ($headers + @{ 'Idempotency-Key' = 'debit-101' }) `
    -Body '{"amount":25,"currency":"INR"}'
Invoke-RestMethod -Uri $url -Headers $headers
Invoke-RestMethod -Uri "$url/transactions?page=0&size=20" -Headers $headers
```

Example debit response

```json
{
  "id": "97a7aa7d-b852-48f3-a527-3119ce0ed0bb",
  "walletId": "17b0a725-13eb-4868-80cd-a2584054bd73",
  "type": "DEBIT",
  "amount": 25.0000,
  "resultingBalance": 75.2500,
  "createdAt": "2026-12-24T11:12:13Z"
}
```

Credit and debit require exactly one nonblank `Idempotency-Key` header of up to 255 characters.
Use a new key for each intended operation. Amounts must be positive with at
most 15 integer and 4 meaningful fractional digits. Extra trailing zeros
are accepted without rounding. Currency must match the wallet's
three uppercase letters. Invalid input returns 400. A valid credit that would
raise the balance above 999999999999999.9999 returns 409. Pages start at zero and sizes range from
1 to 100. History is newest first. New inserts can shift offset-based pages.

### Wallet architecture and interview concepts

- **Layering:** WalletController validates request DTOs and takes the merchant
  UUID from Spring Security. WalletService owns transaction boundaries.
  Wallet exposes controlled credit and debit methods. Repositories handle SQL.
- **Constraints:** V3 creates `wallets` with a UUID, merchant UUID, currency,
  nonnegative NUMERIC(19,4) balance and UTC timestamps. A unique constraint
  permits one wallet per merchant and currency. Java uses BigDecimal.
- **History:** Each immutable `wallet_transactions` row has a UUID, wallet
  foreign key, CREDIT or DEBIT type, amount, resulting balance, a manual key or a payment, refund or transfer reference,
  and creation time. A database sequence and wallet index order transactions
  even when timestamps coincide. The application exposes no edit or delete
  operation. Database administrators can still change rows.
- **Pessimistic locking:** A write locks the owned wallet row before checking
  the key and available funds. Another writer on that wallet waits until
  commit or rollback. This prevents stale balance checks and overdrafts.
- **Idempotency:** A wallet and key identify one successful operation across
  credit and debit. Equivalent retries return the original transaction and
  its historical resulting balance. A different amount, currency or type
  with the same key returns 409. Rejected operations do not consume keys.
- **Atomicity:** The balance update and history insert share one transaction.
  Flushing SQL is not a commit. If history insertion fails, both changes roll
  back. The test suite verifies this with a temporary PostgreSQL constraint.

## Simulated wallet transfers

Use two different test merchants with wallets in the same currency. Each
merchant uses its own API key. The receiver shares only its wallet UUID
with the sender outside the application. There is no public lookup endpoint.
The sender must already have enough simulated funds.

| Method and path | Result |
| --- | --- |
| POST /api/v1/wallets/{walletId}/transfers | 201 with Location for a new transfer, 200 for an equivalent retry |
| GET /api/v1/wallets/{walletId}/transfers?page=0&size=20 | 200 with incoming and outgoing items, page, size and totalElements |
| GET /api/v1/wallets/{walletId}/transfers/{transferId} | 200 for a transfer involving the owned wallet |

Use the sender's wallet URL and headers from the wallet example. The
following optional example changes the balance. Use separate test wallets
if you want to reproduce the exact balances in the payment example.

```powershell
$receiverId = [guid](Read-Host 'Receiver wallet UUID')
$body = @{ receiverWalletId = $receiverId; amount = 12.3456 } | ConvertTo-Json
$transfer = Invoke-RestMethod -Method Post -Uri "$url/transfers" -ContentType 'application/json' `
    -Headers ($headers + @{ 'Idempotency-Key' = 'send-101' }) -Body $body
Invoke-RestMethod -Uri "$url/transfers/$($transfer.id)" -Headers $headers
Invoke-RestMethod -Uri "$url/transfers?page=0&size=20" -Headers $headers
Invoke-RestMethod -Uri "$url/transactions" -Headers $headers
```

Example response

```json
{
  "id": "fd1c6210-974d-4b59-b51b-52082864a147",
  "senderWalletId": "17b0a725-13eb-4868-80cd-a2584054bd73",
  "receiverWalletId": "b7f8fb81-3a11-41ca-877e-993e22a7b890",
  "amount": 12.3456,
  "currency": "INR",
  "createdAt": "2026-12-24T11:00:00Z"
}
```

The receiver can use its own wallet ID in both GET paths. Each participant
sees the transfer identifiers, amount, currency and time. Only the owner
can read a wallet's balance and its transaction history. Both history
entries include the same `transferId` and their own resulting balance.
Transfer pages start at zero, allow sizes 1–100 and sort by creation time
descending, then UUID descending.

Invalid amounts, malformed input and invalid keys return 400. Missing or
invalid authentication returns 401. Missing wallets, unowned wallet paths
and unrelated transfers return 404. Insufficient funds, receiver overflow,
self-transfers, currency mismatches and conflicting retries return 409.
Unexpected failures return a generic 500.

For authenticated requests, malformed or missing receiver IDs and invalid
amounts return 400 before retry matching. A missing or foreign sender returns
404 and a self-transfer returns 409. For any other valid receiver UUID, a
changed destination with an existing key returns 409 even if that destination
does not exist. A new key with a missing destination returns 404. An
equivalent retry returns the original result even after later spending.

### Workflow and interview questions

1. WalletController takes the merchant UUID from Spring Security. The body
   supplies only `receiverWalletId` and `amount`. WalletTransferService checks
   sender ownership without loading a balance into the persistence context.
2. One ordered PostgreSQL query locks both wallets with FOR UPDATE. The
   service refreshes both managed entities under the locks, verifies sender
   ownership again and checks the sender's key. This avoids reusing balances
   cached before another writer committed.
3. For a new transfer, validate the receiver, currency and distinct owners.
   Subtract the exact amount from the sender and add it to the receiver.
   Java BigDecimal and NUMERIC(19,4) preserve four decimal places without
   rounding requests. No fees or currency conversions apply.
4. Flush the balances, save the immutable transfer, then write one sender
   debit and one receiver credit. Spring's default REQUIRED propagation keeps
   all writes in one transaction. A failure at any step rolls back both
   wallets, the transfer and the history. Only completed transfers remain.

The service requests PostgreSQL READ COMMITTED when starting a transaction.
After a lock wait, the retry lookup sees the previous writer's commit.
When joining an existing transaction, the caller controls isolation and
any earlier locks. Use READ COMMITTED and avoid taking wallet locks out of
order. At stronger isolation levels a concurrent write may instead cause
a serialization failure requiring a retry of the entire transaction.

- **Why sort UUIDs?** A to B and B to A both lock the lower PostgreSQL UUID
  first. Other operations lock one wallet, sometimes after a payment lock.
  Transfers never request a payment lock. V6 validation reads only wallet
  and transfer data. Tests use PostgreSQL blocking session IDs and verify
  that the higher wallet remains available while both directions wait.
- **What makes a retry equivalent?** Exactly one nonblank Idempotency-Key
  of at most 255 characters is required. Commas and runs of 64 hexadecimal
  characters are rejected, including legitimate digests. Within a sender
  wallet, the same key, receiver and numeric amount return the original
  result. For example, 12.3456 and 12.34560 match. A changed receiver or
  amount conflicts. Manual entries use a separate key namespace.
- **How is money conserved?** For balances of 20 and 5, sending 12.3456
  leaves 7.6544 and 17.3456. The total stays 25. The service applies both
  balance changes and both history writes. Database constraints alone cannot
  guarantee conservation if a privileged writer bypasses the service.
- **What remains outside the simulation?** No external settlement, identity
  verification of the recipient, fraud checks or real bank transfers occur.
  Confirm the destination UUID before sending. Lock ordering reduces
  deadlock risk but does not eliminate contention or cover arbitrary SQL.

## Payment API

### Create a payment

Send a positive decimal amount and a three-letter uppercase
currency code. Supply a nonblank `Idempotency-Key` header of up to 255 characters.
The server generates the payment ID, status and timestamps.

```http
POST /api/v1/payments HTTP/1.1
Host: 127.0.0.1:8081
Content-Type: application/json
X-API-Key: <merchant-api-key>
Idempotency-Key: order-101

{
  "amount": 499.95,
  "currency": "INR"
}
```

In the client terminal, create a payment and retain its ID.

```powershell
$payment = Invoke-RestMethod -Method Post -Uri $base -ContentType 'application/json' `
    -Headers ($headers + @{ 'Idempotency-Key' = 'order-101' }) `
    -Body '{"amount":499.95,"currency":"INR"}'
$id = $payment.id
```

Example response

```http
HTTP/1.1 201 Created
Location: /api/v1/payments/2912a737-283d-4732-8277-8011a8812113
Content-Type: application/json

{
  "id": "2912a737-283d-4732-8277-8011a8812113",
  "merchantId": "b6cae906-9783-4cd1-baea-26f30aece320",
  "amount": 499.9500,
  "currency": "INR",
  "status": "PENDING",
  "refundedAmount": 0,
  "remainingRefundableAmount": 0,
  "refundStatus": "NOT_REFUNDED",
  "createdAt": "2026-12-24T10:00:00Z",
  "updatedAt": "2026-12-24T10:00:00Z"
}
```

### Retrieve a payment

Use the ID returned by POST. A successful GET returns HTTP 200 with the
same payment representation shown above.

```powershell
Invoke-RestMethod -Uri "$base/$id" -Headers $headers
```

| Status | Meaning |
| --- | --- |
| 201 | A new record was created. |
| 200 | GET found the payment or POST repeated an equivalent request. |
| 400 | The idempotency key, JSON body, UUID, amount or currency is invalid. |
| 401 | The API key is missing, duplicated, malformed, unknown or revoked. |
| 403 | An authenticated merchant requested a forbidden route. |
| 404 | The payment is missing or belongs to another merchant. |
| 409 | The same merchant and key were used with a different amount or currency. |
| 415 | The request content type is unsupported. Use application/json. |

Example conflict response

```json
{
  "status": 409,
  "message": "This idempotency key was already used with different payment details."
}
```

### Process a payment locally

Send `POST /api/v1/payments/{id}/process` with the UUID returned by creation.
Do not send a body. The payment ID identifies the operation.

Use the INR wallet from the earlier example. Its balance is 75.25 after
the manual debit. Add 500 in simulated funds before processing 499.95.
An approval leaves 75.30. A decline leaves 575.25.

```powershell
Invoke-RestMethod -Method Post -Uri "$url/credit" -ContentType 'application/json' `
    -Headers ($headers + @{ 'Idempotency-Key' = 'pay-fund-101' }) `
    -Body '{"amount":500,"currency":"INR"}'
Invoke-RestMethod -Method Post -Uri "$base/$id/process" -Headers $headers
Invoke-RestMethod -Uri "$base/$id" -Headers $headers
Invoke-RestMethod -Uri $url -Headers $headers
(Invoke-RestMethod -Uri "$url/transactions?page=0&size=20" -Headers $headers).items
```

Example HTTP 200 response for an approval

```json
{
  "id": "2912a737-283d-4732-8277-8011a8812113",
  "merchantId": "b6cae906-9783-4cd1-baea-26f30aece320",
  "amount": 499.9500,
  "currency": "INR",
  "status": "SUCCESS",
  "refundedAmount": 0,
  "remainingRefundableAmount": 499.9500,
  "refundStatus": "NOT_REFUNDED",
  "createdAt": "2026-12-24T10:00:00Z",
  "updatedAt": "2026-12-24T10:01:00Z"
}
```

The simulator approves by default. For a deterministic decline, set
`$env:PAYFLOW_SIMULATION_APPROVED = 'false'` before starting Java in a
dedicated PowerShell session. Process a new pending payment. A decline
also returns HTTP 200 with the same response fields and `"status": "FAILED"`.
Close that shell to discard the override. Clients cannot select the outcome.

| Processing result | HTTP status |
| --- | --- |
| Simulation completed with SUCCESS or FAILED | 200 |
| Malformed payment ID or unexpected request body | 400 |
| Missing or invalid API key | 401 |
| Payment does not exist or belongs to another merchant | 404 |
| Payment is no longer PENDING | 409 |
| Required wallet missing or balance insufficient. Create or fund the wallet and retry the same pending payment. | 409 |
| Unexpected processor error, transaction rolled back | 500 |

Example response for a repeated processing request

```json
{"status":409,"message":"The payment cannot be processed in its current state."}
```

### Lifecycle and concurrency

The entity allows only `PENDING → PROCESSING → SUCCESS` or
`PENDING → PROCESSING → FAILED`. Both outcomes are terminal.
The service uses the Strategy pattern. It depends on the `PaymentProcessor`
interface and receives `SimulatedPaymentProcessor` through its constructor.
The processor reports approval or decline. The entity owns the transition rules.

1. The controller passes the authenticated merchant UUID to `PaymentService.process`.
   Spring's `@Transactional` uses REQUIRED propagation. All repositories
   participate in the same transaction.
2. Lock the owned payment for writing and move it from PENDING to PROCESSING.
   A concurrent retry waits and sees the terminal state after commit. It gets
   409 without another processor call.
3. Lock the wallet by authenticated merchant and stored payment currency.
   Manual operations lock only the wallet, so they never reverse the order.
   Competing payments and manual debits check the balance under that lock.
   Missing or insufficient funds roll back to PENDING before simulation.
4. Run the local, synchronous simulator. A decline commits FAILED without
   changing the wallet. Approval sets SUCCESS, subtracts the exact stored
   amount and inserts one immutable debit with the resulting balance.
5. Flush before building the response so it includes the updated timestamp.
   PROCESSING never commits separately. A runtime failure, including a failed
   history insert, rolls back status, balance and history together.

Example fields from the newest history item after approval

```json
{
  "type": "DEBIT",
  "amount": 499.9500,
  "resultingBalance": 75.3000,
  "paymentId": "2912a737-283d-4732-8277-8011a8812113"
}
```

### Interview questions

- **Why lock both rows?** The payment lock prevents repeated processing.
  The wallet lock prevents separate operations from spending the same funds.
- **Can a client key collide with a payment UUID?** Manual entries use
  `idempotency_key` scoped to the wallet. Payment debits use a separate
  unique `payment_id`. A client can use the same text without affecting the debit.
- **Does flushing commit a debit?** No. PostgreSQL can still roll back
  flushed changes until the shared transaction commits.
- **Can the simulator be replaced directly with a remote call?**
  Holding a database lock during a remote call would block other requests,
  and rollback cannot undo an external charge. A real provider would require
  durable attempt tracking, provider-side idempotency and reconciliation of
  uncertain outcomes.

### How creation retries work

`PaymentController` exchanges request and response DTOs. `PaymentService`
validates input before writing and runs creation in one transaction.
PostgreSQL uses `ON CONFLICT (merchant_id, idempotency_key) DO NOTHING`
to let only one concurrent insert succeed. A separate query reads the stored
row under PostgreSQL's default read committed isolation. Equal amounts such
as 10 and 10.00 compare numerically. Matching details return the current
payment without updating it. Conflicts leave the original record unchanged.
GET runs in a read-only transaction. The API never returns the key.

## Simulated refunds

Only a successful payment with an original wallet debit can be refunded.
The payment stays SUCCESS and its original debit remains unchanged.
Historical standalone successes and unsuccessful payments show zero available
to refund. The server derives the merchant from Spring Security, the wallet
from the debit and the currency from the payment. Send only an amount and
an optional reason. Never include credentials or personal data in either
the reason or the idempotency key.

| Method and path | Result |
| --- | --- |
| POST /api/v1/payments/{paymentId}/refunds | 201 and Location for a new refund, 200 for an equivalent retry |
| GET /api/v1/payments/{paymentId}/refunds?page=0&size=20 | 200 with items, page, size and totalElements. Newest first with UUID as the tie-breaker. Size ranges from 1 to 100. |
| GET /api/v1/payments/{paymentId}/refunds/{refundId} | 200 with the original refund |

Invalid input returns 400. Missing or invalid authentication returns 401.
Missing and foreign resources return 404. Ineligible payments, over-refunds,
wallet overflow and conflicting retries return 409.

After approving the INR 499.95 example above, return 100 to the original wallet.

```powershell
$refunds = "$base/$id/refunds"
$partial = Invoke-RestMethod -Method Post -Uri $refunds -ContentType 'application/json' `
    -Headers ($headers + @{ 'Idempotency-Key' = 'return-101' }) `
    -Body '{"amount":100,"reason":"Partial return"}'
Invoke-RestMethod -Uri "$refunds/$($partial.id)" -Headers $headers
Invoke-RestMethod -Uri "${refunds}?page=0&size=20" -Headers $headers
Invoke-RestMethod -Uri "$base/$id" -Headers $headers
```

Example refund response

```json
{
  "id": "2439470e-6737-4247-89c0-d7405c2c2093",
  "paymentId": "2912a737-283d-4732-8277-8011a8812113",
  "amount": 100.0000,
  "currency": "INR",
  "reason": "Partial return",
  "createdAt": "2026-12-24T10:02:00Z"
}
```

The payment now reports `refundedAmount` of 100, `remainingRefundableAmount`
of 399.95 and `refundStatus` of PARTIALLY_REFUNDED. Refund the remaining
399.95 with a new key to reach FULLY_REFUNDED. For a single full refund,
send the original amount as the first request. Before any refund, the
derived status is NOT_REFUNDED. Wallet history includes `refundId` only
on the associated credit.

```powershell
Invoke-RestMethod -Method Post -Uri $refunds -ContentType 'application/json' `
    -Headers ($headers + @{ 'Idempotency-Key' = 'return-102' }) `
    -Body '{"amount":399.95}'
```

### Refund consistency and interview questions

- **What counts as a retry?** Supply exactly one nonblank Idempotency-Key
  header per creation request, up to 255 characters without commas.
  The key is scoped to one payment. Amounts compare numerically, so
  100 and 100.00000 are equivalent. Positive amounts must fit NUMERIC(19,4)
  without rounding. Reasons are case-sensitive after trimming, with blank,
  missing and null treated alike. Trimmed reasons allow up to 255 characters.
  The reason and key reject any run of 64 hexadecimal characters to avoid
  storing raw API keys. This conservative rule also rejects legitimate
  digests and long hexadecimal identifiers. Use a separate short reference.
  A matching retry returns the original record even after a full refund.
- **Why lock the payment first?** RefundService locks the owned payment
  before reading the key and cumulative sum. Competing refunds see committed
  totals. The service then locks the original wallet. Manual operations lock
  only the wallet. The insert trigger locks the same payment already held
  by the service. Direct SQL writers must also lock the payment before
  changing the wallet. Tests identify the blocking PostgreSQL session.
- **What does a concurrent payment read show?** The service derives all
  three refund fields from one sum of committed refunds. A read during a
  refund may show the previous total until the transaction commits.
- **What happens on failure?** The immutable refund, wallet credit and linked
  history entry share one Spring transaction. A flush sends SQL without
  committing it. A failed insert, wallet overflow or later runtime exception
  rolls back all three changes. The original payment remains unchanged.
- **Which rules does PostgreSQL enforce?** At the default READ COMMITTED
  isolation level, the V5 insert trigger locks the payment before checking
  the refund sum. It rejects inserts at other isolation levels because the
  check relies on a fresh snapshot after a lock wait. The service requests
  READ COMMITTED when starting a refund transaction. The credit trigger
  checks the original wallet, merchant,
  currency and amount. Unique references allow at most one credit per refund.
  The service ensures a credit is actually written. Direct SQL can bypass
  application immutability, alter historical rows or omit the credit. The
  insert check does not protect arbitrary updates or deletes.
- **Can this reverse a bank charge?** No. This synchronous simulation only
  changes local records. A remote refund needs provider idempotency, durable
  attempts and reconciliation outside the database lock window.

## Payment domain and persistence

The persistence layer uses three packages under `com.payflow.payment`.

- `entity.Payment` maps one payment to the `payments` table.
- `enums.PaymentStatus` defines the stored status names. The entity enforces transitions.
- `repository.PaymentRepository` extends `JpaRepository<Payment, UUID>`.
  `findByMerchantId` returns a list. `findByMerchantIdAndIdempotencyKey`
  returns an optional payment for one merchant and key.

All columns are required.

| Column | PostgreSQL type | Purpose and constraints |
| --- | --- | --- |
| id | UUID | Primary key generated by PostgreSQL for API inserts or by JPA for entity saves |
| merchant_id | UUID | Identifies the merchant |
| amount | NUMERIC(19,4) | Positive decimal with up to 15 integer digits and 4 fractional digits |
| currency | VARCHAR(3) | Exactly three uppercase ASCII letters |
| status | VARCHAR(16) | PENDING, PROCESSING, SUCCESS or FAILED |
| idempotency_key | VARCHAR(255) | Unique together with merchant_id |
| created_at | TIMESTAMPTZ | Creation instant, unchanged on updates |
| updated_at | TIMESTAMPTZ | Last modification instant |

The constructor uses `BigDecimal` and rejects values that would require
rounding to four decimal places. Currency validation checks format only.
Status names remain readable if the enum declaration order changes.
The native API insert uses PostgreSQL timestamps and UUID generation because
native inserts bypass JPA callbacks. Entity saves use JPA callbacks to
record UTC instants at PostgreSQL microsecond precision.
The composite unique constraint prevents duplicate inserts for one merchant
even under concurrent writes. Different merchants may reuse a key.

## Requirements

Use JDK 21 and a running Docker engine with Linux containers and Compose.
The Maven Wrapper 3.3.4 downloads Maven 3.9.11. Spring Boot 4.2.0 manages
JUnit 6.1.3, Spring Data JPA, Hibernate, PostgreSQL JDBC, Flyway and Testcontainers.
Run the following PowerShell commands from the repository root.

## Observability and local monitoring

Spring Boot Actuator exposes public health and protected Prometheus metrics.
Micrometer collects JVM, process, HTTP, HikariCP, Kafka client and PayFlow
measurements in the payment service. Prometheus pulls them every 15 seconds
with a five-second timeout. Grafana queries Prometheus using PromQL.

### Start monitoring

Use PowerShell 7.2+ in the repository root. Create separate random secrets
once. Keep this directory private. Both files are ignored by Git.

```powershell
New-Item -ItemType Directory -Force .monitoring | Out-Null
foreach ($name in 'scrape_token','grafana_password') {
    $path = ".monitoring/$name"
    if (!(Test-Path $path)) {
        [IO.File]::WriteAllText($path, [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(32)))
    }
}
$env:PAYFLOW_MONITORING_TOKEN = Get-Content -Raw .monitoring/scrape_token
```

Start the service in this shell using the instructions under **Run the
service**. The token must contain exactly 64 hexadecimal characters.
A missing or malformed value leaves scraping closed. The dedicated security
chain accepts only GET /actuator/prometheus with a single matching Bearer
header using a timing-resistant byte comparison. Duplicate Authorization
headers and requests combining Bearer and X-API-Key are rejected.
Merchant API keys cannot grant access. Monitoring does not use
merchant quota. Health hides details and can remain UP during Redis outages.
Actuator discovery, environment, configuration, heap dumps and loggers are
not exposed.

With the existing private development .env in place, run in a second terminal:

```powershell
docker compose --profile monitoring up -d --wait prometheus grafana
docker compose exec -T prometheus promtool check config /etc/prometheus/prometheus.yml
docker compose exec -T prometheus promtool check rules /etc/prometheus/alerts.yml
(Invoke-RestMethod 'http://127.0.0.1:9090/api/v1/targets').data.activeTargets | Select-Object health,lastError
```

Open [Prometheus](http://127.0.0.1:9090/targets) and check that the payflow
target is UP. Docker Desktop must route host.docker.internal:8081 to the
Windows loopback application. This worked with the isolated test service on
the development machine. It is host-dependent. If the target is unreachable,
check Docker Desktop networking and token configuration. Keep the loopback
binding and firewall intact.

Open [PayFlow in Grafana](http://127.0.0.1:3000/d/payflow) as admin using the
private grafana_password file. Anonymous access and registration are disabled.
The password initializes a new Grafana volume only. Rotate existing accounts
in Grafana. Provisioning reads monitoring/provisioning and the dashboard JSON
in monitoring/dashboards. The data source uses http://prometheus:9090 on the
Compose network. Allow several scrapes for rates and generate test traffic.
Missing samples and insufficient observations should appear as gaps.

Stop with `docker compose stop grafana prometheus`. Local storage uses
separate named volumes. Prometheus retains up to seven days or approximately
1 GB of blocks. The local Prometheus UI has no login. Trust only local users
and containers on this network. Production requires restricted access, TLS,
managed secrets, rotation, capacity planning and independent monitoring.

### Reading the dashboard

- **Counter** — a cumulative event count. Use rate for events per second or
  increase for an estimated count over a range. Application counters reset on
  restart. They are diagnostic signals, never an authoritative financial ledger.
- **Gauge** — a current reading such as JVM memory, active pool connections
  or pending events. Thread count, CPU, uptime and GC pauses help explain latency.
- **Timer and histogram** — the HTTP timer measures request count and duration.
  Aggregate bucket rates by upper bound before estimating percentiles.
  Use 0.50, 0.95 or 0.99 for P50, P95 or P99. Estimates depend on bucket width.
- **Cardinality** — each label combination costs a time series. HTTP uses
  route templates or framework fallback labels for early security responses.
  Custom tags use fixed outcomes, delivery results or dependency names.
  Never add identifiers, raw paths, keys, reasons, amounts or balances.

```promql
sum(rate(http_server_requests_seconds_count{traffic="api"}[5m]))
sum by (status) (rate(http_server_requests_seconds_count{traffic="api",status=~"[45].."}[5m]))
histogram_quantile(0.95, sum by (le) (rate(http_server_requests_seconds_bucket{traffic="api"}[5m])))
sum by (outcome) (increase(payflow_operations_total[1h]))
```

The HTTP timer covers all traffic. The dashboard and HTTP alerts select
the bounded api tag for /api/v1/ requests. Health checks, scrapes and
unrelated paths receive the other tag. HTTP 401, 429 and 503 include responses
generated by security filters. payflow_admission_total separates quota
rejections from Redis limiter failures.

### Financial operations and dependency checks

- payflow_operations_total counts payment success, simulated decline, refund
  and transfer outcomes after transaction commit. The outbox recording path
  runs once for a new outcome. Rollbacks and equivalent retries add nothing.
  A crash after commit can still lose a metric increment.
  Counter failures are isolated so a committed operation cannot be reported
  as failed solely because its metric could not be updated.
- payflow_delivery_total tracks acknowledged publications, failed attempts,
  retries and dead-letter sends separately from committed consumer receipts
  and duplicate deliveries. A retry also records its result. Broker acknowledgement
  can precede a database rollback. Delivery remains at least once.
  The consumer chart takes the maximum rate per client before summing.
  This avoids counting both aggregate and topic variants of the same
  single-topic consumer. Revisit this approximation for multi-topic consumers.
- Every 15 seconds after the previous poll completes, a background task reads
  the outbox with a two-second query timeout and no row locks, pings Redis
  and checks Kafka cluster metadata when enabled. Scrapes only read cached
  measurements. Exact counts scan retained rows and may need aggregation
  or retention changes as the table grows. HikariCP's default acquisition
  timeout is 30 seconds. The query timeout starts after acquisition.
  Redis uses the configured connection and command deadlines. Kafka metadata
  waits up to two seconds. Two scheduler threads allow the publisher and
  probe to make progress independently. They still share the connection pool.
- payflow_dependency_up reports 1 for a successful probe and 0 on failure.
  The PostgreSQL probe includes the outbox query. Kafka connectivity alone
  cannot confirm delivery. Compare client activity, publication failures,
  consumer receipts and pending age. Disabled, uninitialized and stale
  samples (over 60 seconds) report NaN. Failed database reads invalidate
  backlog gauges. A healthy empty outbox has zero pending age.

### Alerts and interview questions

Edit monitoring/alerts.yml and restart Prometheus after validating the rules.
Run the synthetic rule tests from the repository root in PowerShell:

```powershell
docker run --rm --network none --entrypoint promtool -v "${PWD}/monitoring:/rules:ro" -w /rules prom/prometheus:v3.5.1 test rules alerts.test.yml
```

Local examples cover a failed scrape or unavailable Redis for one minute,
over 5% HTTP 5xx or P95 over one second for five minutes with at least 100
requests per five minutes, a rising backlog over 50 for five minutes and
pending age over two minutes for two minutes. With a healthy scrape, a
missing or NaN Redis probe also triggers RedisUnavailable. OldPendingEvents
also covers missing or unknown backlog age. Inspect the Alerts tab locally.
These thresholds are demonstrations. There is no external notification service.

- **Why measure after commit?** A flushed insert may still roll back.
- **Why use a histogram?** Bucket counts can be aggregated across instances
  before calculating a percentile. Averaging instance percentiles is misleading.
- **Why monitor dependencies separately?** A responsive JVM may reject all
  authenticated requests during a Redis outage or accumulate unpublished events.
- **Why can deliveries exceed payments?** Retries and duplicates are expected
  under at-least-once delivery. Consumer deduplication protects side effects.

## Redis and distributed API rate limiting

Spring Data Redis uses the Boot-managed Lettuce client. A single
OncePerRequestFilter runs inside the Spring Security chain after authorization
and before controllers. All authenticated payment and wallet routes share
one quota per merchant, including reads, refunds, transfers and retries.
Requests admitted to a controller consume capacity even if validation or
resource lookup later fails. Invalid or missing API credentials return 401
before counting. GET /actuator/health bypasses counting even with a valid key.
Redis is excluded from the public health check, so UP can coexist with 503
responses on authenticated APIs. Monitor Redis availability separately.

### Local setup

Use the private .env described under Development database. Replace the Redis
placeholder with a separate random hexadecimal password of at least 32
characters. The following PowerShell 7.2+ example updates only that placeholder
or appends a missing Redis password to an existing .env file.

```powershell
$lines = Get-Content .env
$secret = [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(32))
if ($lines -contains 'PAYFLOW_REDIS_PASSWORD=replace_with_random_hexadecimal_password') {
    $lines -replace '^PAYFLOW_REDIS_PASSWORD=replace_with_random_hexadecimal_password$', "PAYFLOW_REDIS_PASSWORD=$secret" |
        Set-Content .env
} elseif (-not ($lines -match '^PAYFLOW_REDIS_PASSWORD=')) {
    Add-Content .env "PAYFLOW_REDIS_PASSWORD=$secret"
}
Remove-Variable secret, lines
Get-NetTCPConnection -LocalPort 16379 -State Listen -ErrorAction SilentlyContinue
docker compose up -d --wait redis
docker compose exec -T redis redis-cli ping
docker compose ps redis
```

Expect PONG. Compose uses redis:8.2.3-alpine with authenticated health
checks, a loopback port and temporary storage. Use `docker compose stop redis`
to stop it and repeat the startup command to resume. The broker and database
have independent lifecycles. Load .env into Java using the Run the service
instructions. Keep Docker access private because environment variables can
be inspected by Docker administrators.

| Environment variable | Default or requirement |
| --- | --- |
| PAYFLOW_REDIS_HOST | 127.0.0.1 for the host application |
| PAYFLOW_REDIS_PORT | 16379 on loopback, mapped to Redis port 6379 |
| PAYFLOW_REDIS_PASSWORD | Required for local Redis authentication |
| PAYFLOW_REDIS_CONNECT_TIMEOUT | 1s connection timeout |
| PAYFLOW_REDIS_TIMEOUT | 1s command timeout |
| PAYFLOW_RATE_LIMIT | 100 admitted requests per window |
| PAYFLOW_RATE_WINDOW_SECONDS | 60 seconds from the first admission |

### Algorithm and response contract

All instances must use the same Redis deployment and quota settings.
The authenticated principal supplies the UUID in `payflow:rate:v1:<merchant-uuid>`.
The only stored value is an integer. A Lua script reads the remaining TTL
in milliseconds. The first request sets the count and expiry together using
SET with PX. Later requests increment below the limit and preserve the
original deadline. A key missing its expiry receives a new TTL while keeping
its count. Redis serializes the script across clients. Expiration frees the
key and the next request opens a new window.

| Response header | Meaning |
| --- | --- |
| X-RateLimit-Limit | Maximum admissions in the window, on every successful limiter decision |
| X-RateLimit-Remaining | Admissions left after this request. The final admitted request and subsequent rejections both show zero. |
| Retry-After | Only on 429. Remaining TTL rounded up to whole seconds, minimum one second. |

An exhausted quota returns HTTP 429 with
`{"status":429,"message":"Too many requests."}`. Blocked requests leave the
deadline intact. Redis failure returns HTTP 503 with
`{"status":503,"message":"Service temporarily unavailable."}` and omits quota
headers. Each new request tries Redis again. A timed-out command may still
consume a slot. Both rejections occur before financial operations and outbox
writes. Authentication still queries PostgreSQL, so the limit does not
protect against unauthenticated floods.

### Interview questions and limitations

- **Why Lua?** A separate increment and expiry could leave a permanent
  counter after a crash. A single atomic script prevents interleaving and
  sets the initial expiry in the same write as the count.
- **Can traffic burst?** Yes. A merchant can spend most of one quota just
  before expiration and the next quota immediately afterwards.
- **Why fail closed?** A Redis outage temporarily blocks authenticated
  traffic across instances. This preserves the shared admission policy.
  Losing volatile keys on restart or eviction can grant fresh capacity.
- **Where is financial truth stored?** PostgreSQL owns balances, payment
  and refund states, idempotency, locks and the outbox. Redis holds counters
  only. Production deployments need private networking, TLS, restricted
  ACLs, secure secret delivery, capacity monitoring and high availability.

Both quota settings must be positive integers. Invalid limits or windows
prevent startup. The application always installs the limiter. Invalid Redis
credentials and corrupt counter values fail closed with 503. Valid counters
stop growing at the limit. Error dispatches do not consume a second slot.

Only the test configuration supplies a stub for unrelated tests.
`MerchantRateLimitTests` uses authenticated HTTP requests, real Redis and
PostgreSQL Testcontainers and a temporary Redis password. The shared-state
test uses separate Lettuce connection factories in one JVM. It does not
launch separate application processes. Run
`.\mvnw.cmd -pl payment-service "-Dtest=MerchantRateLimitTests" test`.

## Apache Kafka and the transactional outbox

The payment, refund and transfer services call FinancialEvents inside the
existing PostgreSQL transaction. MANDATORY propagation requires that transaction.
V7 stores the financial change and the JSON outbox row together. Either both
commit or both roll back. A unique aggregate type and UUID pair protects the
single terminal event per aggregate in v1. Equivalent retries return early.
Pending payments, rejected requests and manual wallet operations produce
no events. A simulated decline commits FAILED and a failure event. A processor
exception rolls back. V7 starts with empty event tables and skips historical data.

### Local KRaft broker

Use the private local environment file described below. The standard service
startup applies pending migrations to the selected database. Use a disposable
database for experiments. Check for a free port before starting the broker.

```powershell
Get-NetTCPConnection -LocalPort 19092 -State Listen -ErrorAction SilentlyContinue
docker compose up -d --wait kafka
docker compose ps kafka
docker compose exec -T kafka /opt/kafka/bin/kafka-metadata-quorum.sh --bootstrap-server kafka:29092 describe --status
```

Start Java using the instructions below. Spring Kafka creates the main topic
and its .DLT topic. Process a simulated payment, then inspect the topic and
the consumer group's committed offsets.

```powershell
docker compose exec -T kafka /opt/kafka/bin/kafka-topics.sh --bootstrap-server kafka:29092 --describe --topic payflow.financial.v1
docker compose exec -T kafka /opt/kafka/bin/kafka-consumer-groups.sh --bootstrap-server kafka:29092 --describe --group payflow-receipts-v1
docker compose stop kafka
docker compose up -d --wait kafka
```

Stop Java with Ctrl+C and use `docker compose stop kafka` to retain the
Kafka data volume. The pinned apache/kafka:4.4.0 image runs a single KRaft
broker and controller. Compose publishes only 127.0.0.1:19092. The internal
listener is kafka:29092 and the controller uses port 9093 on the Docker
network. Keep that network private. Set PAYFLOW_KAFKA_PORT in both environments
when changing ports. PAYFLOW_KAFKA_BOOTSTRAP overrides Java's address.
PAYFLOW_EVENTS_ENABLED=false pauses delivery while financial writes continue
to accumulate pending events.

### Version 1 envelope

```json
{
  "eventId": "0464d2c1-3c96-46a5-bfaa-e57fc0669185",
  "eventType": "PAYMENT_SUCCEEDED",
  "schemaVersion": 1,
  "aggregateType": "PAYMENT",
  "aggregateId": "286c2518-dd7c-4a09-841a-117709a67df2",
  "createdAt": "2026-12-24T12:00:00Z",
  "amount": 2.3456,
  "currency": "INR",
  "references": {
    "merchantId": "3e48af61-517d-45b6-bc15-06b7f123d3c1",
    "paymentId": "286c2518-dd7c-4a09-841a-117709a67df2"
  }
}
```

| eventType | Aggregate key | References |
| --- | --- | --- |
| PAYMENT_SUCCEEDED | Payment UUID | merchantId, paymentId |
| PAYMENT_FAILED | Payment UUID | merchantId, paymentId |
| REFUND_COMPLETED | Refund UUID | merchantId, paymentId, refundId |
| WALLET_TRANSFER_COMPLETED | Transfer UUID | senderWalletId, receiverWalletId, transferId |

The publisher sends the stored JSON as UTF-8. Use a decimal parser for the
amount. References are internal UUIDs. The allowlist excludes API keys,
idempotency keys, balances and refund reasons. Keep event data private.

### Delivery and interview questions

- **Why an outbox?** A broker outage during a payment could otherwise lose
  its notification. Only committed outbox rows are visible to the scheduler.
  Financial requests avoid broker I/O. There are no event management routes.
- **How do publishers coordinate?** Every two seconds after the previous
  poll finishes, a worker processes up to ten eligible rows, one transaction
  per attempt. FOR UPDATE SKIP LOCKED allows other workers to progress.
  Only the outbox row stays locked during the send. PostgreSQL releases the
  lock on rollback or session termination. A hung session can delay recovery.
  Tests verify release through transaction rollback. Actual process termination
  and a broker restart during an in-flight send remain untested.
- **What happens after a timeout?** The producer uses all acknowledgements
  and idempotence. Defaults allow 3 seconds for blocking, 3 seconds per
  request, 8 seconds for delivery and 10 seconds for the acknowledgement
  wait. A failed attempt ends the batch and persists a generic error.
  Retries continue with delays of 1, 2, 4 seconds and so on up to 60 seconds.
  A failed event moves behind already eligible rows because polling orders
  by next retry time and UUID. One failure can delay a batch until the next
  poll. Persistent broker outages can grow the backlog.
  Use PAYFLOW_OUTBOX_BATCH, PAYFLOW_OUTBOX_POLL_MS, PAYFLOW_OUTBOX_RETRY_MS
  and PAYFLOW_OUTBOX_MAX_RETRY_MS to tune polling. Monitor pending age,
  attempts, last_error, consumer lag and dead letters.
- **Why at-least-once?** A crash after broker acknowledgement but before
  the PUBLISHED commit leaves the row eligible. The next attempt reuses
  the stored event UUID. Producer idempotence covers protocol retries.
  Application sends can still repeat across crashes or ambiguous timeouts.
- **What determines order?** The producer keys records by aggregate UUID.
  Kafka appends records to partitions within a topic. Each offset identifies
  a position within one partition. The three local partitions allow parallel
  consumption. Multiple publishers, retries and separate payment and refund
  keys preclude global and causal ordering guarantees.
  Even with a shared aggregate key, a delayed retry can arrive after a later
  send. Version 1 permits only one distinct terminal event per aggregate.
- **How do consumers handle duplicates?** The payflow-receipts-v1 group
  shares partitions. A listener validates the envelope and inserts one
  processed_events receipt per group and event ID using ON CONFLICT DO NOTHING.
  The receipt is the entire side effect. The PostgreSQL commit precedes the
  listener container's record offset commit. Replays leave balances alone.
  Changing PAYFLOW_EVENTS_GROUP creates a separate receipt namespace.
- **What happens to poison records?** After the first attempt and two
  retries 500 ms apart, the handler waits for a broker acknowledgement on
  payflow.financial.v1.DLT before advancing. A failed recovery can redeliver.
  The notice carries source topic, partition, offset and a generic error.
  Authorized operators need the retained source record for investigation
  and replay. Database outages can also route valid records to this topic.
  Review notices before source retention expires.

PAYFLOW_EVENTS_TOPIC, PAYFLOW_EVENTS_PARTITIONS and PAYFLOW_EVENTS_REPLICAS
configure topic creation. Local PLAINTEXT and replication factor one are
for synthetic data. Production requires authenticated encrypted connections,
topic ACLs, independent replicas, minimum in-sync replica settings, monitoring,
backups and retention policies for both tables. Deleting receipts too early
allows duplicate side effects. Kafka acknowledgement and PostgreSQL commit
are separate steps. Delivery is at least once under eventual recovery.
Published rows and receipts accumulate until an operator archives them.
Removing published rows also removes their logical uniqueness guard.
Start Kafka before the first application launch so Spring can provision
both topics. If initial provisioning fails, restore the broker and restart
the application or provision both topics before retrying delivery.

## Build and test

```powershell
.\mvnw.cmd clean verify
```

For tests alone, use `.\mvnw.cmd test`. On Linux or macOS use `sh ./mvnw`.
The first run requires internet access for dependencies and Docker images.
The default test profile disables delivery. KafkaEventTests and ScheduledEventTests
enable dedicated Kafka and PostgreSQL Testcontainers with dynamic connections.
Run `.\mvnw.cmd -pl payment-service "-Dtest=KafkaEventTests,ScheduledEventTests,FinancialOutboxTests" test`
for focused tests. The upgrade test migrates a populated schema through V9
and checks the payment index, empty account table and existing financial records.

MerchantListingTests exercises both list routes against PostgreSQL, including
the maximum monetary value in raw JSON. It counts Hibernate statements for
a full mixed payment page. MerchantRateLimitTests checks the shared quota
and both routes during a Redis outage. These checks do not benchmark large
datasets. BrowserSessionTests uses real Redis and PostgreSQL to verify cookie
rotation, CSRF, isolation, expiry, revocation, logout, throttling and Redis
failure. The browser suite also exercises all 16 operations with session
credentials. Its direct API-key probes are separate programmatic clients.

`@SpringBootTest` runs the application entry point so both tests and the
packaged service use UTC as the JVM default before JDBC connects. This avoids
legacy host time zone aliases that PostgreSQL may reject.
A test-only `@ServiceConnection` connects the tests to a temporary
PostgreSQL 17.12 database (`payment_test`) on a Docker-assigned port.
The tests verify startup, migration history, payment storage, merchant
lookups and constraints. Repository tests flush writes to PostgreSQL and
roll back each test transaction. API tests use a random loopback port and
random test keys to exercise authentication, merchant isolation, HTTP
requests, retries, concurrent inserts and committed PostgreSQL rows.
No development database or local credentials
are required.

Run `.\mvnw.cmd -pl payment-service "-Dtest=PaymentLifecycleTests,PaymentProcessingTests,PaymentWalletIntegrationTests" test`
for the lifecycle and processing tests. They cover both simulated outcomes,
terminal state protection, rollback after a flushed write and concurrent
HTTP requests waiting on the same PostgreSQL row. The integration tests
also upgrade a populated V3 schema inside the test container and verify
that historical payments, wallet balances and manual entries survive V4.

## Development database

On a fresh checkout, copy `.env.example` to `.env` if it does not already
exist. Replace the password placeholder with a unique random value before
starting Compose. Keep the file private. Use plain, unquoted KEY=value lines
with a hexadecimal password for the PowerShell example below.

| Variable | Purpose |
| --- | --- |
| PAYFLOW_DB_USER | Local PostgreSQL initialization user and application login |
| PAYFLOW_DB_PASSWORD | Required local password |
| PAYFLOW_DB_PORT | Host port, default 15432 |

```powershell
docker compose up -d --wait postgres
docker compose ps
```

Compose reads `.env` automatically. PostgreSQL 17.12 listens on host loopback
only at `127.0.0.1:15432`. The health check uses `pg_isready`. The named
volume `payflow_postgres_data` retains the `payment_service` database across
restarts. The image creates the initial user and database only on first
startup with empty storage. Editing the file does not rotate an existing
database password. The initialization user has administrative privileges
and is intended only for local development.

## Run the service

Load the same settings into the current PowerShell process before launching
Java. Use a dedicated terminal and close it after stopping the service.

```powershell
Get-Content .env | ForEach-Object {
    if ($_ -match '^(PAYFLOW_(?:DB|KAFKA|OUTBOX|EVENTS|REDIS|RATE)_[A-Z_]+)=(.+)$') {
        [Environment]::SetEnvironmentVariable($Matches[1], $Matches[2], 'Process')
    }
}
java -jar payment-service/target/payment-service-0.0.1-SNAPSHOT.jar
```

Alternatively, run `.\mvnw.cmd -pl payment-service spring-boot:run` in the
configured shell. The service binds to loopback only for local development.
From another terminal run
`curl.exe -i http://127.0.0.1:8081/actuator/health`. Expect HTTP 200 and
`"status":"UP"`. Health is the only public Actuator endpoint. Database details are hidden.

Stop Java with Ctrl+C, then run `docker compose stop postgres` to preserve
the volume. Restart with the same Compose up command.

## Schema migrations

Flyway runs on application startup. V1 creates payments. V2 creates
`merchant_api_keys` with a merchant UUID and a unique SHA-256 digest.
V3 creates `wallets` and `wallet_transactions`.
V4 adds a nullable foreign key from `wallet_transactions.payment_id` to
`payments.id`. The unique constraint indexes that reference and permits
at most one debit per payment. A check constraint requires either a manual
key or a payment-linked debit. A PostgreSQL trigger checks linked entries
on insert and update. The wallet and successful payment must share a
merchant and currency, and the debit must equal the payment amount.
The service creates the debit in the same transaction as the balance change.
Existing manual entries retain their keys
and omit `paymentId` in responses. Historical standalone successes remain
unchanged with no retroactive debit. Pending payments processed after
migration use the wallet workflow.

V5 adds `refunds`. Its payment UUID references both the payment and the
unique debit in wallet history. A unique payment and key pair protects
retries. The history index orders each payment's refunds by creation time
and UUID. The updated source constraint permits exactly one of a manual
key, a debit's payment UUID or a credit's unique refund UUID. V4 debit
validation remains active. A Testcontainers upgrade test preserves manual
entries, the original debit, balances and standalone payments before
applying a partial refund to a payment funded under V4.

V6 adds `wallet_transfers` with two wallet foreign keys, separate sender
and receiver history indexes and a unique sender wallet and key pair.
The source check now accepts a transfer UUID as a fourth exclusive source.
The unique transfer and direction pair allows at most one debit and one
credit. Triggers validate distinct owners, matching currency, exact amount
and the wallet for each direction. Existing payment and refund triggers
remain active. A populated V5 upgrade test checks that balances and
manual, payment and refund entries survive without retroactive transfers.

Flyway records migrations in `public.flyway_schema_history`. Starting the service
against an existing development database applies any pending migrations.
Add the next migration under `payment-service/src/main/resources/db/migration/`
using the pattern `V9__description.sql`. Leave applied migrations intact.
Hibernate uses `ddl-auto=validate` to check mappings after Flyway runs.
It does not create or update tables.

## Local Kubernetes deployment (Phase 1.15)

Docker packages and runs the Java 21 image. Kubernetes reconciles the desired replica count,
replaces failed pods and provides stable Service names across pod replacements. Use a dedicated
Docker Desktop **Kind single-node** cluster with the standard dynamic storage class. Reserve
the `payflow` namespace exclusively for these simulated tests. Never point this setup at shared data.
The host-development and Compose commands above still work independently.

### Prepare the cluster (PowerShell, repository root)

Confirm the current context is `docker-desktop`, the server is local and the only node is
`desktop-control-plane`. Check Windows available RAM, commit headroom, paging and node usage
between stages. Leave room for image pulls, JVM native memory and terminating pods.

```powershell
kubectl config current-context
kubectl --context docker-desktop get nodes
Get-CimInstance Win32_PerfFormattedData_PerfOS_Memory | Select-Object AvailableMBytes,CommittedBytes,CommitLimit,PagesOutputPersec
docker stats --no-stream desktop-control-plane
docker image inspect payflow-payment:phase31 --format '{{.Id}}'
# Stream the existing image as binary data into the local Kind node.
python -c "import subprocess as s; p=s.Popen(['docker','image','save','payflow-payment:phase31'],stdout=s.PIPE); s.run('docker exec -i desktop-control-plane ctr -n k8s.io images import -'.split(),stdin=p.stdout,check=True,timeout=120); p.wait()"
python -B scripts/k8s_config.py
$k = @('--context','docker-desktop','-n','payflow')
```

The setup script creates the namespace and a local Secret with independent random database,
Redis, monitoring and Grafana credentials on first use. It reuses existing credentials and loads
the existing dashboard, datasource and six alert rules into ConfigMaps. Base64 is encoding, not
encryption. Limit Secret access, back up credentials separately and use encryption at rest in
production. Keep the original Secret with the PostgreSQL claim. The application ConfigMap holds
non-sensitive connection settings and JVM options. Restart affected pods after configuration changes.

### Staged deployment and testing

Run each stage separately. Stop if resources are constrained or a rollout fails.

```powershell
kubectl @k apply -f k8s/postgres.yaml -f k8s/redis.yaml
kubectl @k rollout status deploy/postgres --timeout=120s
kubectl @k rollout status deploy/redis --timeout=120s
kubectl @k apply -f k8s/kafka.yaml
kubectl @k rollout status deploy/kafka --timeout=180s
kubectl @k apply -f k8s/app.yaml
kubectl @k rollout status deploy/payment-service --timeout=240s
python -B scripts/k8s_smoke.py
# Optional second JVM with sufficient headroom
kubectl @k scale deployment payment-service --replicas=2
kubectl @k rollout status deployment/payment-service --timeout=240s
python -B scripts/k8s_smoke.py
kubectl @k apply -f k8s/monitoring.yaml
kubectl @k rollout status deploy/prometheus --timeout=180s
kubectl @k apply -f k8s/grafana.yaml
kubectl @k rollout status deploy/grafana --timeout=180s
```

The Python smoke test creates fresh simulated merchants and permanent test records in the
isolated database. It expects the default 100-request quota and healthy pods. It forwards
directly to each JVM over loopback, checks authentication, payment, refund, transfer, ledger
entries and event receipts, and alternates quota requests between replicas. Two replicas also
exercise concurrent idempotent requests. This is separate from Maven and Compose testing.

Internal ClusterIP Services use postgres:5432, redis:6379, kafka:29092, payment-service:8081,
prometheus:9090 and grafana:3000. The headless payment-metrics Service gives Prometheus one
DNS address per ready application pod. Use sum of per-instance rates for total throughput,
aggregate histogram buckets by le before calculating percentiles, and avoid summing replicated
database backlog gauges. Keep per-instance dependency checks. Monitoring storage is ephemeral.
The Kubernetes setup labels individual gauge series with the reporting instance. The dashboard
keeps the shared database samples separate so that adding a replica cannot double the backlog.

On a memory-constrained machine, verify the core services first. Run Prometheus with both
replicas only when memory permits. Check the two authenticated targets before scaling down
the application and its dependencies. Keep Prometheus running to test Grafana separately.
With the application stopped, missing live targets and a scrape alert are expected.
The local checks covered two JVMs, a rolling restart, replacement of one pod, and a separate
Grafana API check. They did not exercise sustained full-stack load, uninterrupted traffic
during updates, simultaneous first-time migrations, or forced publisher lock contention.

### Access, reliability and safe shutdown

Use separate terminals with the same $k arguments. Stop each forward with Ctrl+C.
Use the existing merchant API authentication and monitoring Bearer token. Grafana uses admin
and the grafana field of the local Secret. Avoid printing credentials or saving terminal output.

```powershell
kubectl @k port-forward --address 127.0.0.1 svc/payment-service 8081:8081
kubectl @k port-forward --address 127.0.0.1 svc/grafana 3000:3000
kubectl @k port-forward --address 127.0.0.1 svc/prometheus 9090:9090
```

**Why separate probes?** Startup allows time for Flyway and JVM initialization. TCP liveness
checks the listener independently of downstream services. It cannot detect every stalled thread.
Readiness uses public health including PostgreSQL. Redis outages can still return 503 and Kafka
outages leave durable pending events. Credentials and financial writes remain subject to the same
security chain and PostgreSQL transaction boundaries.

**How does scaling work?** A Deployment replaces missing pods. CPU and memory requests guide
scheduling, while limits constrain usage. Heap limits leave space for native allocations.
The non-root JVM gets 60 seconds for termination. Rolling updates allow one unavailable replica
and no surge, so a single replica has downtime. Terminating pods can briefly overlap replacements.
An HPA would need metrics and spare capacity to adjust replicas automatically. This lab scales manually.

**Does self-healing guarantee availability?** No. Single-node storage, single-instance Redis,
PostgreSQL and KRaft have outage windows. Redis restarts reset quotas. PVCs request persistent
volumes for PostgreSQL and Kafka across pod replacements. They do not provide backups or tolerate
node loss. ClusterIP alone does not isolate untrusted pods. Production needs network policies,
TLS, broker authentication, replicated infrastructure, tested restores and workload-specific sizing.

To stop safely, scale down only these lab workloads. Skip deployments you have not created.

```powershell
kubectl @k scale deployment payment-service --replicas=0
kubectl @k wait --for=delete pod -l app=payment-service --timeout=90s
kubectl @k scale deployment grafana prometheus kafka redis postgres --replicas=0
kubectl @k get deployments,pvc
```

Reapply the staged manifests to resume. Never delete the namespace, PVCs, cluster or storage
as a shutdown shortcut. Doing so can permanently destroy financial records.

## Local Kubernetes frontend (Phase 2.7)

Use the Docker Desktop Kind context and the existing PayFlow setup above.
Use a current backend build for browser authentication and V9. Build the
following images before starting the application. Import them into Kind
without a registry. Keep Compose stopped during this stage.

```powershell
kubectl config current-context
kubectl --context docker-desktop get nodes
# Continue only on the local desktop-control-plane node.
$k = @('--context','docker-desktop','-n','payflow')
docker build -t payflow-payment:phase31 .
docker build -t payflow-frontend:phase31 frontend
python -c "import subprocess as s; p=s.Popen('docker image save payflow-payment:phase31 payflow-frontend:phase31'.split(),stdout=s.PIPE); s.run('docker exec -i desktop-control-plane ctr -n k8s.io images import -'.split(),stdin=p.stdout,check=True,timeout=150); assert p.wait()==0"
# Start the backend using the staged instructions above, then run:
kubectl @k rollout status deploy/payment-service --timeout=240s
kubectl @k apply -f k8s/frontend.yaml
kubectl @k rollout status deploy/frontend --timeout=120s
kubectl @k port-forward --address 127.0.0.1 svc/frontend 8080:8080
# Stop forwarding with Ctrl+C. Stop the frontend before the backend.
kubectl @k scale deployment frontend --replicas=0
```

The frontend uses an internal ClusterIP, a read-only root and a writable
temporary directory. Readiness checks the HTML file and liveness checks Nginx.
Neither guarantees backend availability. The Phase 2.7 API-key smoke check used an isolated
namespace, temporary PostgreSQL storage and Redis, with Kafka publishing disabled.
It verified pod replacement, browser login and authenticated reads. The seven
services were not run together in Kubernetes. In Compose, the financial
browser workflow ran with Kafka before Prometheus and Grafana started.
The baseline finished with INR 650.0000 and INR 150.0000, one payment,
one refund, one transfer and five ledger entries. Lost responses and the
failed refresh were injected in the browser after real backend writes.

## GitHub Actions CI

[PayFlow CI](.github/workflows/ci.yml) runs on pushes to `main`, pull requests targeting
`main`, and manual dispatch. Each run uses a fresh GitHub-hosted Ubuntu 24.04 runner.
A newer run cancels redundant work for the same event and ref. The single job limits the
workflow to 45 minutes, with 18 minutes for Maven and 12 for the backend image build.

### Quality gates

1. Check out the revision without saving Git credentials. Set up Temurin 21 and cache
   Maven dependencies using the POMs and wrapper configuration as cache inputs.
2. Check the Docker daemon and Compose plugin. Make the wrapper executable and run
   `./mvnw -B -ntp clean verify`. Testcontainers starts isolated PostgreSQL, Redis and Kafka.
   No development services, kubeconfig or real credentials are required.
3. [The report script](scripts/ci_report.py) reads Surefire XML and writes suite names and
   numeric counts to `payment-service/target/ci-summary.json`. It rejects fewer than 188 tests,
   failures, errors or skips. Each concrete `*Tests.java` file under `src/test/java` must
   have a matching Surefire suite. The script compares declared counts with individual cases
   and flags missing, empty, malformed or inconsistent reports. Update this naming convention
   and the minimum when deliberately restructuring tests.
   The count alone cannot prove that individual assertions are unchanged. Maven failure
   remains a job failure. The summary upload runs even after test failure and is retained
   for seven days. An early build failure can leave a summary listing missing suites. Cancellation or runner
   loss can prevent upload. Raw reports, JVM properties, logs and environment files stay out
   of the artifact.
4. Set up Node 24.16.0 with npm download caching, run a clean install,
   lint, test, build and audit. Validate both Compose models with `.env.example`. Check the Kubernetes YAML against
   Kubernetes 1.36.0 schemas with checksum-verified kubeconform. Parse dashboard JSON and
   use the pinned Prometheus image to check all three scrape configurations, rules and rule
   tests. These static checks do not deploy resources, authenticate live targets or render panels.
5. Buildx builds both images with separate caches. Validate Nginx with
   a temporary hostname mapping and check the frontend UID and built HTML.
   Browser integration remains a local gate. Hosted execution needs Chrome,
   compatible Docker networking, Python and the two QA image tags.
   The Docker allowlist excludes local JARs and credentials. BuildKit reuses layers through
   the GitHub Actions cache. The build stage packages production sources after the full
   Maven gate. The job loads the image locally and checks Java 21, UID/GID 10001, the Java
   entrypoint and the health-check command. No registry login or push occurs.

### Verification after publication

After an approved publication to GitHub, enable Actions and confirm repository policies
allow the pinned actions. On the default branch, open **Actions → PayFlow CI → Run workflow**.
Inspect the Maven count, configuration checks and image verification, then download
`payflow-test-summary`. Check a pull request to main separately. Before requiring the
`verify` check in branch protection, confirm it runs on the intended events. A local build
cannot verify hosted runner availability, cache access, artifact retention or trigger behavior.

### Security and interview questions

- **Why pin actions?** Full commit identifiers keep upstream tag changes from silently
  changing the job. Review updates periodically. The token has read-only contents access.
  The workflow uses `pull_request`, requires no repository secrets and runs on disposable
  runners. Treat pull request code as untrusted. Keep credentials out of caches and reports.
  If publishing is added later, isolate it in a trusted, protected environment with scoped
  GitHub Secrets and approval controls.
- **What does caching change?** Cache hits reduce downloads and rebuilds. Verification still
  runs on every revision. A cold run depends on Maven repositories, GitHub releases,
  Kubernetes schemas and container registries.
- **Where does CI end?** Continuous integration builds and tests changes. Continuous delivery
  prepares a release for an approved deployment. Continuous deployment automatically deploys
  passing changes. This workflow stops at CI. Its local image disappears with the runner.
  It performs no release, deployment, vulnerability scan or image signing. Compose and
  Kubernetes smoke tests remain separate local procedures.
