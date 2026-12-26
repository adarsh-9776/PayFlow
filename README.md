# PayFlow

[![PayFlow CI](https://github.com/adarsh-9776/PayFlow/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/adarsh-9776/PayFlow/actions/workflows/ci.yml)
![Java 21](https://img.shields.io/badge/Java-21-1e3a8a)
![Spring Boot 4.2.1](https://img.shields.io/badge/Spring_Boot-4.2.1-166534)
![React 19](https://img.shields.io/badge/React-19-0369a1)
![PostgreSQL 17](https://img.shields.io/badge/PostgreSQL-17-334155)

**PayFlow is a simulated payment processing platform** with a React merchant dashboard and a single Spring Boot backend. Merchants can fund currency-specific wallets, process payments, issue partial refunds and transfer simulated funds. No cards, banks or real money are involved.

[Run locally](#run-locally) | [Screenshots](#screenshots) | [Architecture](docs/ARCHITECTURE.md) | [API reference](docs/API.md) | [Local Kubernetes](docs/KUBERNETES.md) | [Test evidence](#verification)

![PayFlow merchant dashboard with an INR 550 simulated balance, two successful payments and INR 50 refunded](docs/images/dashboard.png)

## Screenshots

These [local demo captures](docs/SCREENSHOTS.md) include an additional INR 100 payment after the [baseline walkthrough](#verification). The sender's balance moved from INR 650 to INR 550. Identifiers are shortened for privacy.

<details>
<summary>Payment, ledger and incoming transfer</summary>

![Successful INR 250 payment with an INR 50 partial refund](docs/images/payment.png)

![Sender wallet ledger with five entries and the resulting balance after each operation](docs/images/ledger.png)

![Recipient wallet showing the incoming INR 150 transfer and available balance](docs/images/incoming-transfer.png)

</details>

<details>
<summary>Mobile wallet and Grafana monitoring</summary>

![Mobile wallet details with transfer and transaction links and simulated funding controls](docs/images/mobile-wallet.png)

![Grafana charts for the local PayFlow JVM, connection pool, dependency connectivity and Kafka activity](docs/images/grafana.png)

</details>

## The engineering problem

A merchant submits a payment and the connection drops. Did the debit commit? What happens if another request spends the same balance, or Kafka is offline? PayFlow separates **financial correctness** in PostgreSQL from **event delivery** through Kafka.

| Scenario | How PayFlow handles it |
|---|---|
| Two requests spend the same funds | Lock the wallet before checking the balance. Transfers lock both wallets in PostgreSQL UUID order. |
| A response is lost | Replay keyed requests with the original payload. For payment processing, read the payment state first. |
| Several partial refunds arrive together | Lock the payment before computing the remaining amount. Credit only the wallet that funded it. |
| The broker is unavailable | Commit the event alongside the financial write. Publish later with bounded retry delays. |
| A message arrives twice | Store one receipt per consumer group and event UUID. The consumer never moves money. |

## Architecture

```mermaid
flowchart LR
    UI[React dashboard] --> N[Nginx]
    N -->|Same origin| S[Spring Boot API]
    Client[API client] -->|API key| S
    S -->|Sessions and quotas| R[(Redis)]
    S -->|Ledger and outbox| DB[(PostgreSQL)]
    DB --> P[Scheduled publisher]
    P --> K[Kafka]
    K --> C[Event listener]
    C -->|Receipt| DB
    G[Grafana] --> M[Prometheus]
    M -->|Authenticated scrape| S
```

The API, publisher and listener run in the same Java application. Compose runs seven services including the frontend and monitoring. See [request flow, transaction boundaries and failure recovery](docs/ARCHITECTURE.md).

### Payment processing

```mermaid
flowchart LR
    A[Create payment] --> B[PENDING]
    B --> C[Lock payment and enter PROCESSING]
    C --> W[Lock matching wallet and check funds]
    W -->|Missing wallet or insufficient funds| D[409 and remain PENDING]
    W -->|Funded| E[Run processor strategy]
    E -->|Simulated approval| F[SUCCESS and one debit]
    E -->|Simulated decline| H[FAILED without debit]
    F --> I[Refund to original wallet]
    I --> J[Payment stays SUCCESS]
```

Creation reserves no funds. The backend selects the simulated processor. Each terminal outcome commits with its outbox event. Refund progress is tracked separately.

### Transactional outbox

```mermaid
sequenceDiagram
    participant API as Financial service
    participant DB as PostgreSQL
    participant Pub as Publisher
    participant K as Kafka
    participant C as Consumer
    API->>DB: Commit financial changes and pending event together
    Pub->>DB: Lock one eligible outbox row with SKIP LOCKED
    Pub->>K: Send with stable event UUID
    alt Broker acknowledges
        K-->>Pub: Acknowledgement
        Pub->>DB: Mark published and commit
    else Timeout or failure
        Pub->>DB: Record attempt and next retry time
    end
    K->>C: Deliver event
    C->>DB: Commit unique receipt or ignore duplicate
    C-->>K: Acknowledge after database commit
```

A crash between broker acknowledgement and database commit can cause redelivery. This is **at-least-once delivery**. No global ordering is assumed. See [event schemas, retries and monitoring queries](docs/OPERATIONS.md).

## Data and security

- **Ledger.** Flyway V1-V9 define payments, wallets, linked transaction history, refunds, transfers, outbox events, receipts and credentials. One wallet per merchant and currency. A transfer has one debit and one credit. See the [relationship diagram](docs/ARCHITECTURE.md#data-model).
- **Precision.** PostgreSQL `NUMERIC(19,4)` and Java `BigDecimal` preserve monetary values. React reads exact JSON number tokens and uses scaled `BigInt` units. Balances stay separate by currency.
- **Access.** Provisioned browser accounts use PBKDF2-HMAC-SHA256, Redis sessions, HttpOnly cookies and CSRF protection. Programmatic clients use a separate API-key path. The authenticated principal determines ownership.
- **Admission.** An atomic Redis script enforces a shared default of 100 business requests per merchant per 60 seconds. Exhaustion returns 429 with `Retry-After`. Limiter outages fail closed with 503. Login has separate limits.
- **Monitoring.** Prometheus scrapes a protected Actuator endpoint. Grafana provisions 27 charts for HTTP, JVM, dependencies, financial outcomes and event delivery. Six [alert rules](monitoring/alerts.yml) cover scrape failure, errors, latency, Redis and outbox health.

## Technology stack

| Area | Versions configured in this repository |
|---|---|
| Backend | Java 21, Spring Boot 4.2.1, Maven Wrapper 3.9.11, Spring Security, Spring Session, JPA, Flyway |
| Frontend | React 19.3.1, Vite 8.4.6, Tailwind CSS 4.3.5, Axios 1.23.0, React Router 7.18.8, Recharts 3.11.3 |
| Build and serving | Node.js 24.16.0, Nginx 1.30.1, Docker Compose, local Kubernetes |
| Data and events | PostgreSQL 17.12, Redis 8.2.3, Apache Kafka 4.4.0 in KRaft mode |
| Observability | Actuator, Micrometer, Prometheus 3.5.1, Grafana 12.3.1 |

See the [dependency review](docs/OPERATIONS.md#runtime-dependency-review) for the embedded server and Kafka compression libraries.

## Run locally

Use Docker Desktop with Linux containers, Compose v2 or newer, Python 3.11+ and PowerShell 7.3+. Start from the repository root in a fresh checkout with unused local ports.

1. [Generate local secrets](docs/LOCAL.md#first-run) before starting Compose. Keep existing credentials with their volumes.
2. Start the application and check service health.

```powershell
$stack = @('-f','compose.yaml','-f','compose.stack.yaml','--profile','monitoring')
docker compose @stack config --quiet
docker compose @stack up -d --build --wait --wait-timeout 240 frontend
docker compose @stack ps
```

3. Open the [sample dashboard](http://127.0.0.1:8080/preview/dashboard) or [provision a merchant](docs/LOCAL.md#merchant-provisioning) and [sign in](http://127.0.0.1:8080/access). The live dashboard uses real simulated ledger records. Recent-page analytics are labelled separately from total counts.
4. Start monitoring if resources permit. Open [Prometheus targets](http://127.0.0.1:9090/targets) and [Grafana](http://127.0.0.1:3000).

```powershell
docker compose @stack up -d --wait prometheus grafana
```

5. When finished, stop the same project with `docker compose @stack stop`. **Removing volumes can permanently erase financial records.**

See [local development and recovery](docs/LOCAL.md), [frontend and browser QA](frontend/README.md) and [staged Kubernetes deployment](docs/KUBERNETES.md).

## HTTP API

All paths below use `/api/v1`. The [API reference](docs/API.md) covers headers, JSON, validation, idempotency and response codes.

| Resource | Operations | Count |
|---|---|---:|
| Wallets | Create, list, retrieve, credit, debit, list transactions | 6 |
| Payments | Create, list, retrieve, process | 4 |
| Payment refunds | Create, list, retrieve | 3 |
| Wallet transfers | Create, list, retrieve | 3 |
| Browser authentication | Session bootstrap, login, logout | 3 |

## Verification

The Java 21 dependency remediation build passed **188 backend tests and 21 frontend tests** with zero failures, errors or skips. Browser and infrastructure exercises are separate from these counts.

```powershell
# JDK 21 and running Docker for PostgreSQL, Redis and Kafka Testcontainers
.\mvnw.cmd clean verify
python scripts/ci_report.py

# Node.js and npm
npm --prefix frontend ci
npm --prefix frontend run lint
npm --prefix frontend test
npm --prefix frontend run build
npm --prefix frontend audit
```

A local two-merchant walkthrough funded INR 1,000, processed a payment of 250, refunded 50 and transferred 150. PostgreSQL showed final balances of **INR 650 and INR 150**, five ledger entries and one record each for the payment, refund and transfer. All three events had consumer receipts. This verifies one scenario, not throughput.

[GitHub Actions CI](.github/workflows/ci.yml) runs on pushes and pull requests targeting main and on manual dispatch. Ubuntu runs Maven with Testcontainers, uploads sanitized test counts, checks the frontend, validates infrastructure configuration and builds both images. It uses dependency and build caches. It does not publish images or deploy. Local results do not establish a hosted run. Private repository badges may require access.

### What the tests exercise

- Java unit tests cover domain transitions. PostgreSQL integration tests check lock contention, rollback, migrations and merchant isolation. Redis and Kafka Testcontainers exercise quota, session and event failure paths.
- Node tests cover decimal handling, request validation and retry identity. [Browser QA](frontend/README.md#browser-verification) runs separately with disposable credentials. Lost responses and failed refreshes are injected in the browser.
- [Compose smoke tests](scripts/stack_smoke.py) and [local Kubernetes tests](scripts/k8s_smoke.py) require their own infrastructure. Run resource-intensive checks sequentially.

## Repository guide

| Path | Contents |
|---|---|
| [payment-service](payment-service/) | Spring Boot application, migrations and backend tests |
| [frontend](frontend/) | React workspace, Nginx configuration, unit tests and browser QA |
| [monitoring](monitoring/) | Scrape configuration, rules, dashboard and provisioning |
| [k8s](k8s/) | Local Deployments, Services and storage |
| [scripts](scripts/) | Provisioning, verification and CI report helpers |
| [docs](docs/) | Architecture, API contracts and runbooks |

## Limitations and next steps

- Local Compose and single-node Kubernetes demonstrate deployment patterns. There is no cloud deployment, continuous deployment or real payment provider.
- The local cluster was tested in stages. The current browser authentication changes still need a live Kubernetes run. Pod replacement does not provide database high availability.
- Before public use, validate HTTPS, trusted proxy configuration, secret rotation, account recovery, backups and restore procedures. Review session abuse controls and data retention.
- Future work could measure latency under controlled load and test recovery from broker and database failures. No production performance or compliance claim is made.
