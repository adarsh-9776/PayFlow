# PayFlow

PayFlow is a distributed payment processing portfolio project. Phase 1.2
provides one Spring Boot service with a health endpoint and a PostgreSQL
database. There are no payment tables, APIs or workflows yet.

The root Maven POM manages common build settings. Each future service will
have its own module and executable JAR. HTTP APIs, Kafka events and Redis
caching are planned for later phases.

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
A test-only `@ServiceConnection`
connects it to a temporary PostgreSQL 17.12 container on a Docker-assigned port.
The tests check the context, the database name (`payment_test`) and Flyway's
history table. No development database or local credentials are required.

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
`"status":"UP"`. Only health is exposed. Database details are hidden.

Stop Java with Ctrl+C, then run `docker compose stop postgres` to preserve
the volume. Restart with the same Compose up command.

## Schema migrations

Flyway runs on startup and creates `public.flyway_schema_history`.
No versioned migrations are needed yet. Add future SQL files under
`payment-service/src/main/resources/db/migration/` using the pattern
`V1__description.sql`. Use a new version for each change and leave applied
migrations intact. Hibernate uses `ddl-auto=validate` to check mapped entities
against the schema. It does not create or update tables.
