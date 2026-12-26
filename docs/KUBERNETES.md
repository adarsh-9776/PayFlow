# Local Kubernetes lab

Use only the single-node Docker Desktop Kind environment. Stop Compose first. Run PowerShell from the repository root with Docker, kubectl and Python 3.11+. No cloud resources are required. These commands create or update local workloads and may migrate the selected lab database.

## Prepare the cluster

Confirm the current context is `docker-desktop`, the server is local and the only node is
`desktop-control-plane`. Check Windows available RAM, commit headroom, paging and node usage
between stages. Leave room for image pulls, JVM native memory and terminating pods.

```powershell
kubectl config current-context
kubectl --context docker-desktop get nodes
Get-CimInstance Win32_PerfFormattedData_PerfOS_Memory | Select-Object AvailableMBytes,CommittedBytes,CommitLimit,PagesOutputPersec
docker stats --no-stream desktop-control-plane
docker build -t payflow-payment:phase31 .
docker build -t payflow-frontend:phase31 frontend
python -c "import subprocess as s; p=s.Popen('docker image save payflow-payment:phase31 payflow-frontend:phase31'.split(),stdout=s.PIPE); s.run('docker exec -i desktop-control-plane ctr -n k8s.io images import -'.split(),stdin=p.stdout,check=True,timeout=150); assert p.wait()==0"
python -B scripts/k8s_config.py
$k = @('--context','docker-desktop','-n','payflow')
```

The setup script creates the namespace and a local Secret with independent random database,
Redis, monitoring and Grafana credentials on first use. It reuses existing credentials and loads
the existing dashboard, datasource and six alert rules into ConfigMaps. Base64 is encoding, not
encryption. Limit Secret access, back up credentials separately and use encryption at rest in
production. Keep the original Secret with the PostgreSQL claim. The application ConfigMap holds
non-sensitive connection settings and JVM options. Restart affected pods after configuration changes.

## Staged deployment and testing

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
kubectl @k apply -f k8s/frontend.yaml
kubectl @k rollout status deploy/frontend --timeout=120s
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

## Access, reliability and safe shutdown

Use separate terminals with the same $k arguments. Stop each forward with Ctrl+C.
Use the existing merchant API authentication and monitoring Bearer token. Grafana uses admin
and the grafana field of the local Secret. Avoid printing credentials or saving terminal output.

```powershell
kubectl @k port-forward --address 127.0.0.1 svc/frontend 8080:8080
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
kubectl @k scale deployment frontend --replicas=0
kubectl @k scale deployment payment-service --replicas=0
kubectl @k wait --for=delete pod -l app=payment-service --timeout=90s
kubectl @k scale deployment grafana prometheus kafka redis postgres --replicas=0
kubectl @k get deployments,pvc
```

Reapply the staged manifests to resume. Never delete the namespace, PVCs, cluster or storage
as a shutdown shortcut. Doing so can permanently destroy financial records.

## Verification boundaries

The frontend serves [preview mode](http://127.0.0.1:8080/preview/dashboard) through the loopback forward. The Compose account helper targets Compose only. A live login requires separate operator provisioning in the lab database. The smoke script uses API keys.

Prior local checks exercised two backend JVMs, shared quotas, replacement and rolling restart. A separate frontend test verified pod replacement and browser reads using the earlier API-key UI with Kafka publishing disabled. The seven services were not tested simultaneously on Kubernetes. The browser-session update has had server-side manifest validation only. No cloud or multi-node deployment was tested.
