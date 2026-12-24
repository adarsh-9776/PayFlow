# PayFlow

PayFlow is a distributed payment processing portfolio project. Phase 1.5
supports creating, retrieving and simulating the processing of payment records.
The simulator never contacts a payment provider or transfers money.

The root Maven POM manages common build settings. Each future service will
have its own module and executable JAR. Kafka events and Redis caching are
planned for later phases.

## Payment API

Run the service as described below. The base URL is `http://127.0.0.1:8081`.
This local API has no authentication or authorization. A supplied merchant ID
is untrusted input used to scope keys. It does not establish ownership.
Anyone who can reach the API and knows a payment UUID can retrieve it or
process it while pending. Use synthetic data only. Never send card numbers,
security codes, bank credentials or other financial secrets.

### Create a payment

Send a merchant UUID, a positive decimal amount and a three-letter uppercase
currency code. Supply a nonblank `Idempotency-Key` header of up to 255 characters.
The server generates the payment ID, status and timestamps.

```http
POST /api/v1/payments HTTP/1.1
Host: 127.0.0.1:8081
Content-Type: application/json
Idempotency-Key: order-101

{
  "merchantId": "b6cae906-9783-4cd1-baea-26f30aece320",
  "amount": 499.95,
  "currency": "INR"
}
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
  "createdAt": "2026-12-24T10:00:00Z",
  "updatedAt": "2026-12-24T10:00:00Z"
}
```

### Retrieve a payment

Use the ID returned by POST. A successful GET returns HTTP 200 with the
same payment representation shown above.

```powershell
curl.exe -i http://127.0.0.1:8081/api/v1/payments/2912a737-283d-4732-8277-8011a8812113
```

| Status | Meaning |
| --- | --- |
| 201 | A new record was created. |
| 200 | GET found the payment or POST repeated an equivalent request. |
| 400 | The key, JSON body, UUID, amount or currency is invalid. |
| 404 | The requested payment does not exist. |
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

```powershell
curl.exe -i -X POST http://127.0.0.1:8081/api/v1/payments/2912a737-283d-4732-8277-8011a8812113/process
```

Example HTTP 200 response for an approval

```json
{
  "id": "2912a737-283d-4732-8277-8011a8812113",
  "merchantId": "b6cae906-9783-4cd1-baea-26f30aece320",
  "amount": 499.9500,
  "currency": "INR",
  "status": "SUCCESS",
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
| Payment does not exist | 404 |
| Payment is no longer PENDING | 409 |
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

Processing runs in one database transaction. A pessimistic write lock on the
payment row makes concurrent requests wait. After the first commit, the next
request sees a terminal status and returns 409 without calling the processor.
PROCESSING is intermediate and is not committed separately. The final flush
updates the modification timestamp before the response is built. An unexpected
exception rolls back the transaction, leaving the pending payment retryable.

This design is for a local simulator. Holding a database lock during a remote
call would block other requests, and rollback cannot undo an external charge.
A real provider would require durable attempt tracking, provider-side
idempotency and reconciliation of uncertain outcomes.

### How creation retries work

`PaymentController` exchanges request and response DTOs. `PaymentService`
validates input before writing and runs creation in one transaction.
PostgreSQL uses `ON CONFLICT (merchant_id, idempotency_key) DO NOTHING`
to let only one concurrent insert succeed. A separate query reads the stored
row under PostgreSQL's default read committed isolation. Equal amounts such
as 10 and 10.00 compare numerically. Matching details return the current
payment without updating it. Conflicts leave the original record unchanged.
GET runs in a read-only transaction. The API never returns the key.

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

## Build and test

```powershell
.\mvnw.cmd clean verify
```

For tests alone, use `.\mvnw.cmd test`. On Linux or macOS use `sh ./mvnw`.
The first run requires internet access for dependencies and Docker images.

`@SpringBootTest` runs the application entry point so both tests and the
packaged service use UTC as the JVM default before JDBC connects. This avoids
legacy host time zone aliases that PostgreSQL may reject.
A test-only `@ServiceConnection` connects the tests to a temporary
PostgreSQL 17.12 database (`payment_test`) on a Docker-assigned port.
The tests verify startup, migration history, payment storage, merchant
lookups and constraints. Repository tests flush writes to PostgreSQL and
roll back each test transaction. API tests use a random loopback port and
unique merchant IDs to exercise HTTP requests, retries, concurrent inserts
and committed PostgreSQL rows. No development database or local credentials
are required.

Run `.\mvnw.cmd -pl payment-service "-Dtest=PaymentLifecycleTests,PaymentProcessingTests" test`
for the lifecycle and processing tests. They cover both simulated outcomes,
terminal state protection, rollback after a flushed write and concurrent
HTTP requests waiting on the same PostgreSQL row.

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
    if ($_ -match '^(PAYFLOW_DB_(USER|PASSWORD|PORT))=(.+)$') {
        [Environment]::SetEnvironmentVariable($Matches[1], $Matches[3], 'Process')
    }
}
java -jar payment-service/target/payment-service-0.0.1-SNAPSHOT.jar
```

Alternatively, run `.\mvnw.cmd -pl payment-service spring-boot:run` in the
configured shell. The service binds to loopback only for local development.
From another terminal run
`curl.exe -i http://127.0.0.1:8081/actuator/health`. Expect HTTP 200 and
`"status":"UP"`. Health is the only exposed Actuator endpoint. Database details are hidden.

Stop Java with Ctrl+C, then run `docker compose stop postgres` to preserve
the volume. Restart with the same Compose up command.

## Schema migrations

Flyway runs on application startup. It applies `V1__create_payments.sql`
and records the result in `public.flyway_schema_history`. Starting the service
against an existing development database applies any pending migrations.
Add the next migration under `payment-service/src/main/resources/db/migration/`
using the pattern `V2__description.sql`. Leave applied migrations intact.
Hibernate uses `ddl-auto=validate` to check mappings after Flyway runs.
It does not create or update tables.
