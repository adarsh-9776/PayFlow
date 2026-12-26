# PayFlow architecture

PayFlow simulates merchant payments. The central problem is keeping money, history and
events consistent across retries, concurrent requests and infrastructure outages. It
does not charge cards, hold deposits or settle real funds.

## Runtime boundaries

There is one deployable Java application, `payment-service`. Multiple replicas can share
the same data stores and Kafka group. The HTTP service, publisher, consumer and monitoring
tasks run in each JVM. Docker Compose and local Kubernetes are alternate ways to run it.

The browser loads compiled React assets from a separate non-root Nginx
container. Vite supplies the equivalent same-origin development proxy.
Nginx forwards authentication, wallet and payment API routes (including nested resources)
to `payment-service:8081`. It forwards the original request body, session cookie or API key, CSRF header
and operation key without parsing amounts or retrying writes. Compose
refreshes the upstream through Docker DNS. Kubernetes uses the stable
Service IP across backend pod replacements. Actuator
stays outside this route. Prometheus scrapes the Java service directly.
Redis quotas, PostgreSQL transactions and Kafka events remain backend concerns.
An upstream timeout leaves the financial outcome uncertain. Reconcile payment
processing by reading its status and replay keyed operations only with the
original immutable request. Browser authentication is limited to local demos.

```text
Merchant client
  -> Spring Security -> Redis session + account check or PostgreSQL API key lookup
                     -> Redis merchant quota
  -> Controller -> Service -> JPA repositories -> PostgreSQL
                                              (business records, history, outbox)
  Scheduled publisher <- pending outbox rows
                      -> Kafka -> listener -> PostgreSQL receipt
  Grafana -> Prometheus -> authenticated Actuator endpoint
```

Controllers bind the [16 HTTP operations](API.md) to DTOs. Services receive dependencies
through constructors and own the transaction boundaries. Entities guard balance and
payment state changes. Repositories handle lookup, pagination and locks. Controller advice
maps expected failures to status and message. Security filters handle authentication and
admission before the controller. Clients must also tolerate non-JSON infrastructure errors.

## Trust and admission

The stateless API key filter passes a single merchant key to the authentication manager.
PostgreSQL stores SHA-256 digests of randomly generated 256-bit keys. The principal holds
the merchant UUID, with no credential. Ownership checks constrain resource access.
Transfers allow an explicit receiver but never grant access to its private balance.
Idempotency keys are stored as text. Keep them independent of secrets. Credential-pattern
checks are not a general data-loss prevention system.

After authorization, one Lua execution checks and updates a merchant counter with an
expiry shared by all replicas. The first admitted request starts the fixed window.
A burst can cross a window boundary. A Redis restart can reset quotas and a timeout
may consume quota even when the API returns 503. Invalid keys never reach the limiter,
so authentication traffic needs separate protection. Redis holds no financial state.

## Data model

The diagram shows financial relationships. The two transfer edges represent different wallet roles. Source links are optional individually and mutually exclusive. An unlinked ledger entry represents a manual operation.

```mermaid
erDiagram
    WALLETS ||--o{ WALLET_TRANSACTIONS : records
    PAYMENTS ||--o| WALLET_TRANSACTIONS : debits
    PAYMENTS ||--o{ REFUNDS : permits
    REFUNDS ||--o| WALLET_TRANSACTIONS : credits
    WALLETS ||--o{ WALLET_TRANSFERS : sends
    WALLETS ||--o{ WALLET_TRANSFERS : receives
    WALLET_TRANSFERS ||--o{ WALLET_TRANSACTIONS : links
```

The application commits exactly one credit per refund and two entries per transfer. The database constrains which entries are valid and unique. A direct insert into a parent table alone does not create those entries. Merchant ownership uses UUIDs. The outbox uses aggregate type and ID and consumers correlate receipts by event UUID.

## Financial operations

Flyway owns schema changes. Hibernate validates mappings. PostgreSQL is authoritative.
UUIDs identify records, Instant represents UTC time and BigDecimal matches NUMERIC(19,4).
Numeric equality ignores insignificant trailing zeros. Excess precision is rejected.
A request may retry after the server commits but before its response reaches the client.

| Operation | Serialization and retry boundary | Committed result |
|---|---|---|
| Wallet creation | Unique merchant and currency | One zero-balance wallet, duplicate returns 409 |
| Manual credit or debit | Lock owned wallet, compare wallet key, type, currency and amount | Balance and one history entry |
| Payment creation | Merchant and key, insert on conflict then read and compare | PENDING payment without reservation |
| Processing | Lock owned payment then its currency wallet | SUCCESS with a single linked debit, or FAILED with no debit |
| Refund | Lock payment, check payment-scoped key and total, then lock original wallet | Refund and linked credit, payment stays SUCCESS |
| Transfer | Check sender ownership, lock both wallets in PostgreSQL UUID order, refresh and recheck | Equal debit and credit, one transfer and two history entries |

The processor strategy selects the configured local approval or decline. Missing funds or
wallet cause rollback to PENDING. PROCESSING is inside the transaction. Terminal payments
cannot be processed again. The refund summary is derived from linked records. Historical
payments without a debit have no refundable balance. Transfers never lock a payment.
Consistent order reduces deadlocks within these paths. It cannot control arbitrary SQL.
Offset pagination and separate reads can observe different snapshots during concurrent writes.

### What does PostgreSQL enforce?

- V1 and V2 define payment invariants and merchant key hashes. There is no merchant master
  table with a foreign key from every financial record.
- V3 creates wallets and ordered history. V4 validates linked payment debits.
- V5 checks refund eligibility and cumulative amounts under READ COMMITTED using the
  payment row lock. It validates credits against the original debit.
- V6 checks transfer participants, currency and history directions. Unique references
  prevent duplicate legs. The service transaction supplies both legs and balance updates.
  History is immutable through application operations. Privileged SQL is outside that guarantee.
- V7 uniquely identifies a financial outcome by aggregate type and ID and a consumer
  receipt by consumer group and event ID. It creates no historical events.
- V8 indexes merchant ID followed by descending payment creation time and UUID.
  The previous merchant/key index supports idempotency but cannot supply that ordering.
  The wallet merchant/currency uniqueness index already supports its list order.
- V9 stores browser accounts and rotates a revocation version on each account
  update. It never creates credentials for existing merchants automatically.

## Merchant lists

The authenticated UUID scopes both the rows and counts. Both GET routes use the normal
Redis quota. Page numbering starts at zero with a default size of 20 and a maximum of
100. Wallets sort by currency. Payments accept an optional exact payment status and
sort newest first with UUID as the tie-breaker. The payment projection reads the payment,
linked debit existence and refund sum in one statement. The unique payment reference and
refund history index support those lookups. This avoids separate repository calls per
item. Each list endpoint starts a read-only REPEATABLE READ transaction so the page
and its optional count share a snapshot. Financial writes retain PostgreSQL's default
READ COMMITTED isolation or request it explicitly for refunds and transfers.
Separate page requests can still drift. Deep offsets and selective status
filters can scan many rows. Measure before adding another index.

## Browser authentication

V9 maps one unique lowercase username to a merchant UUID. Operators provision
accounts out of band. The database rejects reassignment of an account to a
different merchant. API keys remain independent. The password encoding is
PBKDF2-HMAC-SHA256, 600,000 iterations, a random 16-byte salt and a 32-byte
derived key. The column stores lowercase hex of salt followed by derived key.
Spring Security compares the derived value and also performs password work
for unknown users. Redis limits valid-CSRF login attempts to 10 per normalized
username and 60 per direct peer per minute. A shared proxy can exhaust the peer
limit. Do not trust arbitrary forwarded IP headers. Add edge throttling before
public use, including limits on unauthenticated session creation.

Spring Session Data Redis stores session attributes and Spring Security CSRF
state. The server invalidates the anonymous session on login and creates a
fresh session containing merchant ID and account version. Each request checks
the version and enabled flag in PostgreSQL and builds a request-scoped UUID
principal. No merchant API key is needed in React. Login, logout and writes
require an exact configured Origin. Reads of private resources also require
the CSRF header to prevent an old tab displaying another session's records.
The [API reference](API.md#browser-integration-decisions) describes the exchange.

Session cookies are host-only, HttpOnly, SameSite=Strict and path /. The
default Secure cookie uses the __Host- prefix. HTTP is allowed only for an
explicit 127.0.0.1 development origin. The idle limit is 15 minutes.
An eight-hour creation-time check prevents sliding renewal beyond that age.
Logout invalidates the current session. Any account update rotates its
version and invalidates prior logins on their next request. Redis loss can
end sessions. Protect Redis from untrusted writes, isolate its network,
configure authentication and TLS, and avoid eviction under load. Only
instances sharing the same database, Redis namespace and browser origin
can serve the same browser session. In-flight requests can still commit
after logout. Concurrent logins can establish separate sessions. Logout
invalidates only the current session. Rotate the account version to revoke
all sessions. CSRF cannot defend against injected same-origin JavaScript.

The local proxy shares its network-peer quota across clients. For HTTPS,
restrict backend access to trusted proxies, remove untrusted forwarding
headers at the edge and preserve the browser Origin, cookie and CSRF header.
Public HTTPS and live Kubernetes verification of this authentication update
are pending.

## Why an outbox?

FinancialEvents requires an existing transaction. A terminal payment, refund or transfer
writes its event in the same commit. A failed insert rolls back financial changes.
Manual funding and payment creation do not generate these events. The versioned envelope
contains selected references, amount and currency, excluding reasons, keys and balances.

A separate scheduled batch uses one transaction per eligible row with FOR UPDATE SKIP LOCKED.
It holds that outbox lock while awaiting Kafka acknowledgement, consuming a database connection
but holding no financial locks. Failure schedules bounded exponential backoff and ends the
batch. A crash after acknowledgement but before publication status commits can cause a
duplicate. Stable event IDs and transactional receipt inserts make redelivery safe.
The consumer never moves funds. It validates the envelope and commits its receipt before
offset acknowledgement. Invalid events get bounded retries and a sanitized dead-letter
notice. A notice alone cannot reconstruct the original payload.

Delivery is at least once. Partition keys do not impose global ordering or prevent
reordering during retries. A real provider call would need a different workflow with
durable attempts, external idempotency and reconciliation outside financial row locks.

## Recovery decisions

| Failure | What the caller should do |
|---|---|
| Response lost after a refund or transfer | Keep the key and exact payload. Retry explicitly in the original session. A replay returns the existing result. |
| Processing timed out | Read the payment. Only a pending payment can be processed again. |
| Mutation confirmed but refresh failed | Retry the read. Do not repeat the write. |
| Logout or reload during an unresolved operation | Reconcile server records before starting a new operation. The browser does not persist retry state. |
| Redis unavailable | Wait for recovery. Session and quota checks can fail closed. A lost response is never proof of rollback. |
| Kafka unavailable | Inspect pending count and oldest age. The database remains authoritative while delivery catches up. |

## Operations and evidence

Public health hides details. A separate security chain requires a monitoring Bearer token
for Prometheus. Financial counters run after commit and may miss a crash between commit and
measurement. Dependency checks run periodically. A stale backlog sample is unavailable,
not evidence of an empty queue. Kafka connectivity alone does not prove event delivery.

Maven runs unit and isolated integration tests. The Docker smoke test checks complete
flows and recovery. The Kubernetes smoke test targets pods separately. Local replicas
exercise shared state on one node, without database high availability. CI builds both images without publishing. See the [local runbook](LOCAL.md) and [cluster guide](KUBERNETES.md).
