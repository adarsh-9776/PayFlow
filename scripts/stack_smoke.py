"""Run with Python 3.11+ from the repository root. Only simulated funds are used."""

import base64
import hashlib
import json
import os
from pathlib import Path
import secrets
import socket
import subprocess
import tempfile
import time
import urllib.error
import urllib.request
import uuid

PROJECT = "pf114-" + secrets.token_hex(6)
PORTS = dict(APP=28081, DB=25432, REDIS=26379, KAFKA=29092, PROMETHEUS=29090, GRAFANA=23000)
APP = "http://127.0.0.1:28081"
HTTP = urllib.request.build_opener(urllib.request.ProxyHandler({}))
COMPOSE = ["docker", "compose", "-p", PROJECT, "--env-file", ".env.example",
           "-f", "compose.yaml", "-f", "compose.stack.yaml", "--profile", "monitoring"]
ENV = {k: v for k, v in os.environ.items() if not k.startswith(("PAYFLOW_", "COMPOSE_"))}
ENV.update({f"PAYFLOW_{name}_PORT": str(port) for name, port in PORTS.items()})
ENV.update(PAYFLOW_DB_USER="smoke", PAYFLOW_DB_PASSWORD=secrets.token_hex(32),
           PAYFLOW_REDIS_PASSWORD=secrets.token_hex(32), PAYFLOW_RATE_LIMIT="30",
           PAYFLOW_RATE_WINDOW_SECONDS="60")
TOKEN, ADMIN, FIRST, SECOND, LIMITED = [secrets.token_hex(32) for _ in range(5)]
PRIVATE = [TOKEN, ADMIN, FIRST, SECOND, LIMITED, ENV["PAYFLOW_DB_PASSWORD"], ENV["PAYFLOW_REDIS_PASSWORD"]]


def check(condition, step):
    if not condition:
        raise RuntimeError(step)


def run(*args, stdin=None, timeout=120):
    result = subprocess.run(args, env=ENV, input=stdin, capture_output=True, text=True,
                            encoding="utf-8", errors="replace", timeout=timeout)
    if result.returncode:
        message = result.stderr[-800:]
        for secret in PRIVATE:
            message = message.replace(secret, "[redacted]")
        raise RuntimeError(message or "Docker command failed")
    return result.stdout.strip()


def compose(*args, **kwargs):
    return run(*COMPOSE, *args, **kwargs)


def sql(query):
    return compose("exec", "-T", "postgres", "psql", "-XqAt", "-v", "ON_ERROR_STOP=1",
                   "-U", "smoke", "-d", "payment_service", stdin=query, timeout=15)


def wait_for(description, condition, seconds=90):
    deadline = time.monotonic() + seconds
    while time.monotonic() < deadline:
        if condition():
            return
        time.sleep(1)
    raise TimeoutError(description)


def request(url, headers=None, body=None, expected=200):
    data = None if body is None else json.dumps(body).encode()
    if body == "":
        data = b""
    req = urllib.request.Request(url, data, headers or {})
    if data:
        req.add_header("Content-Type", "application/json")
    try:
        response = HTTP.open(req, timeout=12)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        allowed = (expected,) if isinstance(expected, int) else expected
        check(response.status in allowed, f"{req.get_method()} {url}: expected {expected}, got {response.status}")
        if expected == 429:
            check(int(response.headers["Retry-After"]) > 0, "Missing retry delay")
        content = response.read().decode()
        check(not any(value in content for value in PRIVATE), "Secret in HTTP response")
        return json.loads(content) if content.lstrip().startswith(("{", "[")) else content


def api(path, key=FIRST, body=None, expected=200, order=None):
    headers = {"X-API-Key": key} if key else {}
    if order:
        headers["Idempotency-Key"] = order
    return request(APP + "/api/v1/" + path, headers, body, expected)


def redis_recovered(wallet):
    result = api(wallet, expected=(200, 503))
    if result.get("status") == 503:
        return False
    check(result["balance"] == 80, "Blocked debit changed the balance")
    return True


def verify_monitoring():
    def scraped():
        targets = request("http://127.0.0.1:29090/api/v1/targets")["data"]["activeTargets"]
        return any(t["scrapeUrl"] == "http://payment-service:8081/actuator/prometheus"
                   and t["health"] == "up" for t in targets)

    wait_for("Authenticated Prometheus scrape", scraped)
    rules = request("http://127.0.0.1:29090/api/v1/rules")["data"]["groups"]
    check(sum(len(g["rules"]) for g in rules) == 6, "Alert rule count")
    auth = {"Authorization": "Basic " + base64.b64encode(("admin:" + ADMIN).encode()).decode()}
    grafana = "http://127.0.0.1:23000/api/"
    check(request(grafana + "datasources/uid/payflow-prom/health", auth)["status"] == "OK", "Datasource")
    dashboard = request(grafana + "dashboards/uid/payflow", auth)["dashboard"]
    check(sum(p["type"] == "timeseries" for p in dashboard["panels"]) == 27, "Panel count")
    print("PASS: authenticated internal scrape, six rules, Grafana datasource and 27 panels", flush=True)


def quota(merchant):
    key = "payflow:rate:v1:" + merchant
    return compose("exec", "-T", "redis", "redis-cli", "--raw", "GET", key)


def delivered(count):
    return sql("""select count(*) from outbox_events o join processed_events p on p.event_id=o.id
                  where o.status='PUBLISHED'""") == str(count)


def verify_ledger(sender, receiver, payment, refund, transfer):
    check(sql(f"select balance from wallets where id='{sender}'") == "65.0000", "Sender balance")
    check(sql(f"select balance from wallets where id='{receiver}'") == "15.0000", "Receiver balance")
    check(sql(f"select status from payments where id='{payment}'") == "SUCCESS", "Payment state")
    check(sql(f"select amount from refunds where id='{refund}'") == "5.0000", "Refund amount")
    check(sql(f"select amount from wallet_transfers where id='{transfer}'") == "15.0000", "Transfer amount")
    rows = sql("""select wallet_id, transaction_type, amount, resulting_balance,
                  coalesce(payment_id,refund_id,transfer_id)::text from wallet_transactions
                  order by sequence_number""").splitlines()
    check(rows[:3] == [f"{sender}|CREDIT|100.0000|100.0000|", f"{sender}|DEBIT|25.0000|75.0000|{payment}",
                       f"{sender}|CREDIT|5.0000|80.0000|{refund}"], "Payment or refund history")
    expected = [f"{receiver}|CREDIT|15.0000|15.0000|{transfer}", f"{sender}|DEBIT|15.0000|65.0000|{transfer}"]
    check(sorted(rows[3:]) == sorted(expected), "Transfer history")
    check(sql("select count(*) from outbox_events") == "3", "Unexpected event count")


def exercise():
    old_db = compose("ps", "-q", "postgres")
    volume = run("docker", "inspect", "-f", "{{(index .Mounts 0).Name}}", old_db)
    check(volume == PROJECT + "_postgres_data", "Unexpected database volume")
    health = request(APP + "/actuator/health")
    print("Health response fields:", sorted(health.keys()), flush=True)
    check(health["status"] == "UP" and "components" not in health and "details" not in health, "Public health")
    migrations = "select string_agg(version, ',' order by installed_rank) from flyway_schema_history where success"
    check(sql(migrations) == "1,2,3,4,5,6,7,8,9", "Fresh migration")
    uid = compose("exec", "-T", "payment-service", "id", "-u")
    gid = compose("exec", "-T", "payment-service", "id", "-g")
    check(uid == gid == "10001", "Non-root application")
    check(compose("exec", "-T", "payment-service", "cat", "/proc/1/comm") == "java", "Java PID 1")
    print("PASS: fresh V1-V9, health UP, UID", uid, flush=True)
    merchants = [str(uuid.uuid4()) for _ in range(3)]
    for merchant, key in zip(merchants, (FIRST, SECOND, LIMITED)):
        digest = hashlib.sha256(key.encode()).hexdigest()
        sql(f"insert into merchant_api_keys values ('{merchant}','{digest}')")
    currency = {"currency": "INR"}
    api("wallets", None, currency, 401)
    api("wallets", secrets.token_hex(32), currency, 401)
    sender = api("wallets", FIRST, currency, 201)["id"]
    receiver = api("wallets", SECOND, currency, 201)["id"]
    wallet = "wallets/" + sender
    api(wallet, SECOND, expected=404)
    api(wallet + "/credit", FIRST, dict(currency, amount=100), order="fund")
    order = dict(currency, amount=25)
    payment = api("payments", FIRST, order, 201, "order")["id"]
    check(api("payments", FIRST, order, 200, "order")["id"] == payment, "Payment retry")
    api("payments", FIRST, dict(currency, amount=26), 409, "order")
    check(api(wallet)["balance"] == 100, "Creation changed balance")
    path = "payments/" + payment
    api(path, SECOND, expected=404)
    check(api(path + "/process", FIRST, "")["status"] == "SUCCESS", "Payment processing")
    check(api(wallet)["balance"] == 75, "Incorrect deduction")
    refund = api(path + "/refunds", FIRST, {"amount": 5}, 201, "refund")["id"]
    check(api(path + "/refunds", FIRST, {"amount": 5}, 200, "refund")["id"] == refund, "Refund retry")
    api(path + "/refunds", FIRST, {"amount": 6}, 409, "refund")
    check(api(wallet)["balance"] == 80, "Refund credit")
    wait_for("Payment and refund delivery", lambda: delivered(2))
    verify_monitoring()
    print("PASS: merchant isolation, funding, payment and partial refund", flush=True)

    api(wallet, LIMITED, expected=404)
    request(APP + "/actuator/health", {"X-API-Key": LIMITED})
    request(APP + "/actuator/prometheus", {"X-API-Key": LIMITED}, expected=401)
    metrics = request(APP + "/actuator/prometheus", {"Authorization": "Bearer " + TOKEN})
    check("payflow_operations_total" in metrics and quota(merchants[2]) == "1", "Monitoring quota")
    for _ in range(29):
        api(wallet, LIMITED, expected=404)
    api(wallet, LIMITED, expected=429)
    check(quota(merchants[2]) == "30", "Redis quota")
    redis = compose("ps", "-q", "redis")
    check(compose("exec", "-T", "redis", "cat", "/proc/1/comm") == "redis-server", "Redis PID 1")
    compose("stop", "redis")
    check(run("docker", "inspect", "-f", "{{.State.ExitCode}} {{.State.OOMKilled}}", redis) == "0 false",
          "Redis shutdown failed")
    check("ready to exit" in compose("logs", "--no-color", "redis"), "Missing Redis shutdown confirmation")
    api(wallet + "/debit", FIRST, dict(currency, amount=1), 503, "blocked")
    compose("up", "-d", "--wait", "--wait-timeout", "45", "redis")
    wait_for("Redis recovery", lambda: redis_recovered(wallet))
    print("PASS: quota exclusion, HTTP 429 and Redis outage HTTP 503 with recovery", flush=True)

    compose("stop", "kafka")
    send = {"receiverWalletId": receiver, "amount": 15}
    transfer = api(wallet + "/transfers", FIRST, send, 201, "transfer")["id"]
    check(api(wallet + "/transfers", FIRST, send, 200, "transfer")["id"] == transfer, "Transfer retry")
    api(wallet + "/transfers", FIRST, dict(send, amount=16), 409, "transfer")
    args = sender, receiver, payment, refund, transfer
    verify_ledger(*args)
    pending = "select count(*) from outbox_events where status='PENDING' and attempts>0"
    wait_for("Failed publication retained", lambda: sql(pending) == "1")
    old_app = compose("ps", "-q", "payment-service")
    started = time.monotonic()
    compose("stop", "payment-service")
    elapsed = time.monotonic() - started
    logs = compose("logs", "--no-color", "payment-service")
    check("Graceful shutdown complete" in logs and elapsed < 60, "Graceful shutdown")
    check(not any(s in logs for s in PRIVATE), "Application log secret")
    print(f"PASS: transfer, pending outbox, graceful shutdown in {elapsed:.1f}s", flush=True)

    compose("up", "-d", "--no-deps", "--force-recreate", "--wait", "--wait-timeout", "90", "postgres")
    check(compose("ps", "-q", "postgres") != old_db, "Database was not recreated")
    check(sql(migrations) == "1,2,3,4,5,6,7,8,9" and sql(pending) == "1", "Data lost after database recreation")
    compose("up", "-d", "--wait", "--wait-timeout", "120", "kafka", timeout=150)
    compose("up", "-d", "--no-deps", "--force-recreate", "--wait", "--wait-timeout", "150",
            "payment-service", timeout=180)
    check(compose("ps", "-q", "payment-service") != old_app, "Application was not recreated")
    wait_for("Recovered transfer delivery", lambda: delivered(3))
    verify_ledger(*args)
    check(api(wallet)["balance"] == 65, "Recreated sender wallet")
    check(api("wallets/" + receiver, SECOND)["balance"] == 15, "Recreated receiver wallet")
    print("PASS: PostgreSQL volume persistence, application recreation, 65/15 balances, five history rows", flush=True)

    compose("restart", "payment-service")
    wait_for("Application restart", lambda: run("docker", "inspect", "-f", "{{.State.Health.Status}}",
             compose("ps", "-q", "payment-service")) == "healthy", 150)
    check(sql(migrations) == "1,2,3,4,5,6,7,8,9", "Unexpected migrations")
    payload = sql("select payload from outbox_events where event_type='PAYMENT_SUCCEEDED'")
    compose("exec", "-T", "kafka", "/opt/kafka/bin/kafka-console-producer.sh", "--bootstrap-server",
            "kafka:29092", "--topic", "payflow.financial.v1", stdin=payload + "\n", timeout=40)
    wait_for("Duplicate delivery", lambda: any(
        line.startswith('payflow_delivery_total{result="duplicate"') and float(line.split()[-1]) >= 1
        for line in request(APP + "/actuator/prometheus", {"Authorization": "Bearer " + TOKEN}).splitlines()))
    check(sql("select count(*) from processed_events") == "3", "Duplicate receipt")
    verify_ledger(*args)
    verify_monitoring()
    logs = compose("logs", "--no-color")
    check(not any(s in logs for s in PRIVATE), "Secret in logs")
    print("PASS: restart, duplicate Kafka delivery, three durable receipts and clean logs", flush=True)


def main():
    for port in PORTS.values():
        with socket.socket() as listener:
            listener.bind(("127.0.0.1", port))
    print("Isolated project:", PROJECT, PORTS, flush=True)
    with tempfile.TemporaryDirectory(dir=".monitoring") as folder:
        for variable, value in [("PAYFLOW_TOKEN_FILE", TOKEN), ("PAYFLOW_GRAFANA_FILE", ADMIN)]:
            path = Path(folder).resolve() / variable
            path.write_text(value, encoding="ascii")
            ENV[variable] = str(path)
        compose("config", "--quiet")
        compose("build", "payment-service", timeout=900)
        try:
            compose("up", "-d", "payment-service", "prometheus", "grafana", timeout=180)
            app = compose("ps", "-q", "payment-service")

            def health():
                state, status = run("docker", "inspect", "-f",
                                    "{{.State.Status}} {{.State.Health.Status}}", app).split()
                check(state != "exited", "Application exited during startup")
                return status

            print("Initial application health:", health(), flush=True)
            wait_for("Application health", lambda: health() == "healthy", 150)
            compose("up", "-d", "--wait", "--wait-timeout", "90", "payment-service", "prometheus", "grafana")
            print(compose("ps", "--format", "{{.Service}} {{.Health}} {{.Ports}}"), flush=True)
            exercise()
        except Exception:
            logs = compose("logs", "--no-color", "--tail", "80", "payment-service")
            for line in logs.splitlines():
                if ("ERROR" in line or "Caused by:" in line) and not any(s in line for s in PRIVATE):
                    print(line[:250])
            raise
        finally:
            compose("stop", timeout=180)
            print("Stopped", PROJECT, "with volumes retained.", flush=True)


if __name__ == "__main__":
    Path(".monitoring").mkdir(exist_ok=True)
    main()
