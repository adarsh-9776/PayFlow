"""Prepare the local namespace, credentials and monitoring configuration."""
import json
import secrets

from k8s_smoke import kube, check_cluster, check

check_cluster()

if not kube("get", "namespace", "payflow", "--ignore-not-found", "-o", "name"):
    kube("create", "namespace", "payflow")
if not kube("get", "secret", "payflow-local", "--ignore-not-found", "-o", "name"):
    check(not kube("get", "pvc", "-o", "name"), "Restore the original Secret before using existing storage")
    secret = {"apiVersion": "v1", "kind": "Secret", "metadata": {"name": "payflow-local"},
              "stringData": {key: secrets.token_hex(32) for key in ("db", "redis", "token", "grafana")}}
    kube("create", "-f", "-", stdin=json.dumps(secret))

for name, paths in {
    "prometheus-config": ["k8s/prometheus.yml", "monitoring/alerts.yml"],
    "grafana-dashboard": ["monitoring/dashboards/payflow.json"],
    "grafana-datasources": ["monitoring/provisioning/datasources/prometheus.yml"],
    "grafana-providers": ["monitoring/provisioning/dashboards/payflow.yml"],
}.items():
    config = kube("create", "configmap", name, *["--from-file=" + path for path in paths],
                  "--dry-run=client", "-o", "json")
    if name == "grafana-dashboard":
        # Keep shared database gauges separate and identify each reporting JVM.
        resource = json.loads(config)
        dashboard = json.loads(resource["data"]["payflow.json"])
        for panel in dashboard["panels"]:
            for target in panel.get("targets", []):
                if not target["expr"].startswith(("sum(", "sum by ", "histogram_quantile(")):
                    target["legendFormat"] += " ({{instance}})"
        resource["data"]["payflow.json"] = json.dumps(dashboard)
        config = json.dumps(resource)
    print(kube("apply", "-f", "-", stdin=config))
