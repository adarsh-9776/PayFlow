"""Run against the isolated Docker Desktop PayFlow namespace only."""
import hashlib
import json
import subprocess
import uuid
from concurrent.futures import ThreadPoolExecutor
from contextlib import ExitStack

from stack_smoke import FIRST, SECOND, LIMITED, check, request, run, wait_for

K = ["kubectl", "--context", "docker-desktop", "-n", "payflow"]


def kube(*args, stdin=None):
    return run(*K, *args, stdin=stdin, timeout=25)


def sql(query):
    return kube("exec", "-i", "deploy/postgres", "--", "psql", "-XqAt", "-v",
                "ON_ERROR_STOP=1", "-U", "payflow", "-d", "payment_service", stdin=query)


def check_cluster():
    check(run("kubectl", "config", "current-context") == "docker-desktop", "Unexpected context")
    server = kube("config", "view", "--minify", "-o", "jsonpath={.clusters[0].cluster.server}")
    check(server.startswith("https://127.0.0.1:"), "Expected local Kubernetes")
    check(kube("get", "nodes", "-o", "name") == "node/desktop-control-plane", "Unexpected cluster")


def smoke(stack):
    check_cluster()
    pods = json.loads(kube("get", "pods", "-l", "app=payment-service", "-o", "json"))["items"]
    check(len(pods) in (1, 2), "Expected one or two stable replicas")
    urls = []
    # Drain kubectl connection messages until each forward is terminated.
    readers = stack.enter_context(ThreadPoolExecutor(max_workers=len(pods)))
    for pod in pods:
        check(not pod["metadata"].get("deletionTimestamp") and any(
            c["type"] == "Ready" and c["status"] == "True" for c in pod["status"]["conditions"]
        ), "Wait for the application rollout to finish")
        process = stack.enter_context(subprocess.Popen(
            K + ["port-forward", "--address", "127.0.0.1", "pod/" + pod["metadata"]["name"],
                 ":8081", "--pod-running-timeout=15s"], stdout=subprocess.PIPE, text=True))
        stack.callback(process.terminate)
        line = readers.submit(process.stdout.readline).result(timeout=20)
        check(line.startswith("Forwarding from 127.0.0.1:"), "Port forwarding failed")
        readers.submit(process.stdout.read)
        url = "http://" + line.split()[2]
        check(request(url + "/actuator/health")["status"] == "UP", "Application health")
        urls.append(url + "/api/v1/")

    def api(path, body=None, status=200, order=None, key=FIRST, replica=0):
        headers = {"X-API-Key": key} if key else {}
        if order:
            headers["Idempotency-Key"] = order
        return request(urls[replica] + path, headers, body, status)

    for key in FIRST, SECOND, LIMITED:
        digest = hashlib.sha256(key.encode()).hexdigest()
        sql(f"insert into merchant_api_keys values ('{uuid.uuid4()}','{digest}')")

    currency = {"currency": "INR"}
    api("wallets", currency, 401, key=None)
    sender = api("wallets", currency, 201)["id"]
    receiver = api("wallets", currency, 201, key=SECOND)["id"]
    wallet = "wallets/" + sender
    api(wallet, status=404, key=SECOND)
    api(wallet + "/credit", dict(currency, amount=100), order="fund")

    def create(path, data, order):
        if len(urls) == 2:
            with ThreadPoolExecutor(max_workers=2) as pool:
                calls = [pool.submit(api, path, data, (200, 201), order, FIRST, i) for i in range(2)]
                first, second = [call.result(timeout=20) for call in calls]
            identifier = first["id"]
            check(identifier == second["id"], "Concurrent requests created separate records")
        else:
            identifier = api(path, data, 201, order)["id"]
        check(api(path, data, 200, order, replica=-1)["id"] == identifier, "Retry mismatch")
        return identifier

    payment = create("payments", dict(currency, amount=25), "order")
    path = "payments/" + payment
    check(api(wallet)["balance"] == 100, "Premature debit")
    check(api(path + "/process", "")["status"] == "SUCCESS", "Processing")
    check(api(wallet)["balance"] == 75, "Payment debit")
    refund = create(path + "/refunds", {"amount": 5}, "refund")
    check(api(wallet)["balance"] == 80, "Refund credit")
    transfer = create(wallet + "/transfers", {"receiverWalletId": receiver, "amount": 15}, "send")
    check(api(wallet)["balance"] == 65, "Sender balance")
    check(api("wallets/" + receiver, key=SECOND)["balance"] == 15, "Recipient balance")
    history = sql(f"""select transaction_type,amount,resulting_balance,
        coalesce(payment_id,refund_id,transfer_id) from wallet_transactions
        where wallet_id='{sender}' order by sequence_number""")
    check(history.splitlines() == ["CREDIT|100.0000|100.0000|", f"DEBIT|25.0000|75.0000|{payment}",
                                   f"CREDIT|5.0000|80.0000|{refund}", f"DEBIT|15.0000|65.0000|{transfer}"],
          "Sender ledger")
    check(sql(f"""select amount,resulting_balance from wallet_transactions where
              wallet_id='{receiver}' and transfer_id='{transfer}' and transaction_type='CREDIT'""")
          == "15.0000|15.0000", "Receiver ledger")
    print("PASS: authentication, isolation, idempotency, balances 65/15 and ledger", flush=True)
    wait_for("Kafka receipts", lambda: sql(f"""select count(*) from outbox_events o
        join processed_events p on p.event_id=o.id where o.status='PUBLISHED'
        and o.aggregate_id in ('{payment}','{refund}','{transfer}')""") == "3")
    for i in range(100):
        api(wallet, status=404, key=LIMITED, replica=i % len(urls))
    api(wallet, status=429, key=LIMITED)
    print("PASS: three published events and receipts, quota across", len(urls), "replica(s)")


if __name__ == "__main__":
    with ExitStack() as resources:
        smoke(resources)
