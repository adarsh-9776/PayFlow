# Local PayFlow runbook

Use simulated data only. Run commands from the repository root in PowerShell 7.3+ with Python 3.11+ and Docker Desktop in Linux container mode. For a browser-only login, discard the generated key after provisioning. Only the host-development and test paths need a local JDK or Node installation.

## First run

Use a fresh checkout and a private terminal. Check `docker compose ls` and `docker volume ls` first. The default project name is `payflow`. For a separate lab, set `$env:COMPOSE_PROJECT_NAME='payflow-lab'` to an unused name in every terminal and select unused ports in the new .env. Never point a new setup at existing storage. Shell variables override .env.

The following generates local credentials without displaying them. Run once. If files already exist, keep the original credentials. Changing an environment variable does not reset an initialized PostgreSQL or Grafana volume.

```powershell
if ((Test-Path .env) -or (Test-Path .monitoring)) { throw 'Review existing local configuration first.' }
function New-PayFlowSecret {
    [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(32)).ToLowerInvariant()
}
$config = Get-Content -Raw .env.example
$config = $config.Replace('replace_with_a_random_password', (New-PayFlowSecret))
$config = $config.Replace('replace_with_random_hexadecimal_password', (New-PayFlowSecret))
Set-Content .env -Value $config -Encoding ascii -NoNewline
New-Item -ItemType Directory .monitoring | Out-Null
foreach ($file in 'scrape_token','grafana_password') {
    Set-Content ".monitoring/$file" -Value (New-PayFlowSecret) -Encoding ascii -NoNewline
}
Remove-Variable config
```

Restrict access to these ignored files. Never publish rendered Compose output or environment dumps. Use `config --quiet`. Avoid command tracing. Docker administrators can inspect environment variables. This setup is for a trusted laptop.

## Compose lifecycle

```powershell
$stack = @('-f','compose.yaml','-f','compose.stack.yaml','--profile','monitoring')
docker compose @stack config --quiet
docker compose @stack up -d --wait postgres redis kafka
docker compose @stack up -d --build --wait --wait-timeout 240 payment-service
docker compose @stack up -d --build --wait frontend
docker compose @stack ps
Invoke-RestMethod http://127.0.0.1:8081/actuator/health
```

Stop on any failure. The first backend startup applies Flyway migrations. Nginx serves the compiled dashboard at [merchant access](http://127.0.0.1:8080/access). Both application containers run as non-root users. Compose routes traffic to `payment-service:8081`, `postgres:5432`, `redis:6379` and Kafka's internal listener `kafka:29092`. Host ports default to 8081, 15432, 16379 and 19092 respectively. Keep loopback bindings.

## Merchant provisioning

Use a trusted operator. On a fresh local database, create a synthetic merchant with the following commands. They keep a disposable programmatic key in the current PowerShell process and send only its SHA-256 digest to PostgreSQL. Do not print the key, pass it to external commands or use it as an idempotency key.

```powershell
$key = [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(32)).ToLowerInvariant()
$hash = [Convert]::ToHexString([Security.Cryptography.SHA256]::HashData([Text.Encoding]::ASCII.GetBytes($key))).ToLowerInvariant()
"INSERT INTO merchant_api_keys (key_hash) VALUES ('$hash') RETURNING merchant_id;" |
    docker compose exec -T postgres sh -c 'psql -XqAt -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d payment_service'
if ($LASTEXITCODE) { throw 'Check the selected project and database.' }
python -B scripts/provision_browser.py
```

Enter the returned UUID, a unique username (3-64 lowercase ASCII letters, digits, dots, underscores or hyphens, starting with a letter or digit) and a disposable password twice at the hidden prompts. Use 15-256 UTF-16 code units. For an existing merchant, skip the insert and independently verify the UUID before running the helper. The helper uses the default Compose invocation, so keep the same project, environment file and working directory. It cannot provision Kubernetes directly.

To check the separate stateless API path without browser cookies, run this in the same terminal before discarding the key:

```powershell
Invoke-RestMethod http://127.0.0.1:8081/api/v1/wallets -Headers @{'X-API-Key'=$key}
Remove-Variable key,hash
```

Removing local variables does not revoke a database key. Browser account updates rotate the session version. A trusted database operator can disable the account with `enabled=false` or rotate `session_version` for the verified merchant. Scope the update by merchant UUID using bound parameters and confirm exactly one affected row. Browser and API-key revocation are independent.

## Walkthrough

Provision two disposable users. Create an INR wallet for each and copy the second wallet's UUID privately. Fund the first with 1000.0000, create a 250.0000 payment and check that the balance is unchanged. After simulated approval, refund 50.0000 and transfer 150.0000 to the second wallet. Compare both ledgers. Expected balances are 650.0000 and 150.0000. Do not retry a confirmed write when a subsequent refresh fails.

## Monitoring and shutdown

```powershell
docker compose @stack up -d --wait prometheus
docker compose @stack up -d --wait grafana
```

Check [targets](http://127.0.0.1:9090/targets) and query `up{job="payflow"}`. A value of 1 means the last scrape succeeded. Use [Grafana](http://127.0.0.1:3000) with the local admin account and the private .monitoring/grafana_password file. Open the provisioned PayFlow dashboard. Start monitoring before generating traffic for rate charts. Missing samples do not mean zero failures.

```powershell
docker compose @stack stop
docker compose @stack ps -a
```

Reuse the same project and startup commands to resume. PostgreSQL, Kafka, Grafana and Prometheus use named volumes. Redis is volatile, so restarting it can end sessions and reset quotas. Never use volume removal or pruning as routine shutdown.

## Host development alternative

Stop the full stack first. Start only `docker compose up -d --wait postgres redis kafka`. In the backend process environment supply the matching database user, database password and Redis password from .env using private IDE settings. Spring Boot does not automatically import Compose's .env. Match any custom infrastructure ports too.

```powershell
$env:PAYFLOW_BROWSER_ORIGIN='http://127.0.0.1:5173'
$env:PAYFLOW_MONITORING_TOKEN=Get-Content -Raw .monitoring/scrape_token
.\mvnw.cmd -pl payment-service spring-boot:run
```

Use JDK 21. In another terminal follow the [Vite instructions](../frontend/README.md#run-locally). Keep the browser on 127.0.0.1 and use separate profiles for separate labs because cookies are shared across ports. Stop both processes with Ctrl+C and run `docker compose stop postgres redis kafka`.
