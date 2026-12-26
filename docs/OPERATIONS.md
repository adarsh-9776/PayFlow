# Event delivery and monitoring

See [local startup](LOCAL.md) before using the monitoring tools. All examples describe simulated operations.

## Runtime dependency review

The [Spring Boot 4.2.1 parent](https://github.com/spring-projects/spring-boot/releases/tag/v4.2.1) manages the embedded Tomcat version. Kafka clients 4.4.0 request two older runtime codecs. The [parent POM](../pom.xml) manages those transitive versions without adding direct dependencies. Recheck the resolved tree before removing either entry on a future Kafka upgrade.

| Component | Previously packaged | Affected range for this artifact and release line | First fixed | Selected |
|---|---|---|---|---|
| Tomcat embedded core | 11.0.27 | 11.0.0-M18 through 11.0.28 | 11.0.29 | 11.0.30 |
| at.yawk.lz4 Java | 1.11.2 | Through 1.11.3 | 1.11.4 | 1.11.4 |
| org.xerial.snappy Java | 1.1.10.7 | Through 1.1.10.8 | 1.1.10.9 | 1.1.10.9 |

- [Tomcat rewrite processing](https://github.com/advisories/GHSA-hjgg-fgrg-v37h) requires RewriteValve rules. PayFlow has no such configuration.
- LZ4 addresses [block stream recursion](https://github.com/advisories/GHSA-343h-94h5-c4wr), [frame buffer allocation](https://github.com/advisories/GHSA-gm45-99xc-r7wv) and [native library extraction](https://github.com/advisories/GHSA-mcr4-qmvw-px4g).
- Snappy addresses [typed arrays](https://github.com/advisories/GHSA-gwq9-9ffj-mvrv), [compression bounds](https://github.com/advisories/GHSA-pm27-vjq7-f5fv), [decompression allocation](https://github.com/advisories/GHSA-q233-g92q-qxp6) and [unchecked ranges](https://github.com/advisories/GHSA-xqrx-qh46-34m7).

These findings concern versions in the application JAR. No direct calls to affected codec methods were found in application code. Kafka can use compression libraries indirectly. Version matches alone do not establish exploitability. The separate local `apache/kafka:4.4.0` broker image still contains LZ4 Java 1.11.2 and Snappy Java 1.1.10.7. Keep it isolated and review a patched vendor release before wider deployment.

A local comparison of 124 packaged libraries against the OSV Maven dataset found no remaining affected versions in the application after review of range-only records. This check excludes operating system packages and other service images.

An isolated Chrome run through Nginx verified authentication, all 16 financial endpoint patterns and a two-merchant ledger with five entries. The baseline balances were INR 650.0000 and INR 150.0000. Across the extended run, six events were published and consumed, and replay produced no duplicate receipt. Browser interception simulated lost responses and failed refreshes.

From the repository root, compare Maven resolution with the packaged runtime after a clean build.

```powershell
.\mvnw.cmd -pl payment-service dependency:tree "-Dincludes=org.apache.tomcat.embed:*,at.yawk.lz4:lz4-java,org.xerial.snappy:snappy-java,org.apache.kafka:kafka-clients"
jar tf payment-service/target/payment-service-0.0.1-SNAPSHOT.jar | Select-String 'BOOT-INF/lib/(tomcat-embed|lz4-java|snappy-java|kafka-clients)'
```

### Redistribution

Keep upstream licenses, copyright notices and applicable NOTICE files with redistributed artifacts. The three updated Maven components declare Apache 2.0. Review the complete dependency set, bundled native libraries and container base images for each release. The frontend uses MIT, ISC and BSD-licensed packages. Provide the required notices alongside compiled assets before distribution. A dependency license does not select a license for PayFlow.

## Version 1 envelope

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

## Delivery and interview questions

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

## Reading the dashboard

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

## Financial operations and dependency checks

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
  or retention changes as the table grows. HikariCP defaults to 30 seconds for acquisition. The stack overlay sets 10 seconds. The query timeout starts after acquisition.
  Redis uses the configured connection and command deadlines. Kafka metadata
  waits up to two seconds. Two scheduler threads allow the publisher and
  probe to make progress independently. They still share the connection pool.
- payflow_dependency_up reports 1 for a successful probe and 0 on failure.
  The PostgreSQL probe includes the outbox query. Kafka connectivity alone
  cannot confirm delivery. Compare client activity, publication failures,
  consumer receipts and pending age. Disabled, uninitialized and stale
  samples (over 60 seconds) report NaN. Failed database reads invalidate
  backlog gauges. A healthy empty outbox has zero pending age.

## Alerts and interview questions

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

## Isolated backend stack smoke test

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
