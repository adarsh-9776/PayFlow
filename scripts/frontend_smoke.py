"""Run from the repository root after building both phase31 images."""
import json
from pathlib import Path
import socket
import subprocess
import tempfile

import stack_smoke as qa

ORIGIN = "http://127.0.0.1:28080"


def verify_proxy():
    for path in ("/payments", "/transfers", "/access"):
        with qa.HTTP.open(ORIGIN + path, timeout=5) as response:
            page = response.read().decode()
            qa.check("nginx" in response.headers["Server"] and "/assets/" in page, "Expected Nginx build")
            qa.check(response.headers["Cache-Control"] == "no-store", "HTML cache")
            qa.check(response.headers["Content-Security-Policy"], "Missing CSP")
    asset = "/assets/" + page.split('/assets/')[1].split('"')[0]
    with qa.HTTP.open(ORIGIN + asset, timeout=5) as response:
        qa.check("immutable" in response.headers["Cache-Control"], "Static cache")
    qa.request(ORIGIN + "/actuator/prometheus", expected=404)
    qa.request(ORIGIN + "/api/v1/wallets", expected=401)


def verify_events():
    count = qa.sql("select count(*) from outbox_events")
    qa.check(count == "6", "Expected one payment, three refunds and two transfers")
    qa.wait_for("Kafka receipts", lambda: qa.delivered(count))
    payload = qa.sql("select payload from outbox_events where event_type='PAYMENT_SUCCEEDED'")
    qa.compose("exec", "-T", "kafka", "/opt/kafka/bin/kafka-console-producer.sh", "--bootstrap-server",
               "kafka:29092", "--topic", "payflow.financial.v1", stdin=payload + "\n", timeout=40)
    qa.wait_for("Kafka redelivery", lambda: any(
        line.startswith('payflow_delivery_total{result="duplicate"') and float(line.split()[-1]) >= 1
        for line in qa.request(qa.APP + "/actuator/prometheus", {"Authorization": "Bearer " + qa.TOKEN}).splitlines()))
    qa.check(qa.sql("select count(*) from processed_events") == count, "Duplicate receipt")
    print("Six events published and consumed. Replay deduplicated.")


def verify():
    qa.compose("up", "-d", "--no-build", "--wait", "--wait-timeout", "200", "frontend", timeout=220)
    verify_proxy()
    services = {name: qa.compose("ps", "-q", name) for name in ("frontend", "postgres", "redis", "payment-service")}
    print("Starting Chrome against Nginx", flush=True)
    subprocess.run(["node", "qa/browser.js", "--compose"], cwd="frontend", check=True, timeout=340,
                   input=json.dumps(dict(services, project=qa.PROJECT)), text=True)
    verify_events()
    qa.compose("up", "-d", "--wait", "--wait-timeout", "100", "prometheus", "grafana")
    qa.verify_monitoring()
    qa.compose("stop", "grafana", "prometheus", "payment-service")
    result = qa.request(ORIGIN + "/api/v1/payments", expected=502)
    qa.check(result == {"message": "Backend unavailable."}, "Proxy error body")
    qa.compose("stop", "frontend")
    exit_code = qa.run("docker", "inspect", "-f", "{{.State.ExitCode}}", services["frontend"])
    qa.check(exit_code == "0", "Frontend shutdown")
    print("Backend outage and Nginx shutdown passed")


def main():
    qa.PORTS["FRONTEND"] = 28080
    for port in qa.PORTS.values():
        with socket.socket() as listener:
            listener.bind(("127.0.0.1", port))
    qa.ENV.update(PAYFLOW_FRONTEND_PORT="28080", PAYFLOW_RATE_LIMIT="150")
    print("Isolated project:", qa.PROJECT, flush=True)
    Path(".monitoring").mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(dir=".monitoring") as folder:
        for variable, value in [("PAYFLOW_TOKEN_FILE", qa.TOKEN), ("PAYFLOW_GRAFANA_FILE", qa.ADMIN)]:
            path = Path(folder).resolve() / variable
            path.write_text(value, encoding="ascii")
            qa.ENV[variable] = str(path)
        override = Path(folder).resolve() / "qa.yaml"
        override.write_text("""services:
  frontend:
    image: payflow-frontend:phase31
  payment-service:
    image: payflow-payment:phase31
    environment:
      JAVA_TOOL_OPTIONS: -Xms48m -Xmx224m -XX:ActiveProcessorCount=2 -XX:+UseSerialGC
  kafka:
    environment:
      KAFKA_HEAP_OPTS: -Xms96m -Xmx192m
""", encoding="ascii")
        qa.COMPOSE.extend(["-f", str(override)])
        qa.compose("config", "--quiet")
        try:
            verify()
        finally:
            qa.compose("down", "--timeout", "25", timeout=150)
            print("Temporary project stopped. Named volumes retained.")


if __name__ == "__main__":
    main()
