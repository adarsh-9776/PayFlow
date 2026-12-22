# PayFlow

PayFlow is a portfolio project for a distributed payment processing system.
Phase 1.1 provides a single Spring Boot application, `payment-service`, with
a health endpoint and an application context test. It does not process payments.

## Architecture

The root Maven POM manages shared build settings. Each service will have
its own module and executable JAR. The planned architecture uses HTTP APIs
and Kafka events between services, PostgreSQL for persistence and Redis for
caching. Authentication, infrastructure and payment workflows are future work.

## Versions and testing

PayFlow uses Java 21 LTS, Spring Boot 4.2.0 and Maven 3.9.11 through
Maven Wrapper 3.3.4. Spring Boot manages JUnit Jupiter and JUnit Platform
at 6.1.3 through its dependency management.

`PaymentServiceApplicationTests` uses `@SpringBootTest` to load the application
context without starting a real HTTP server. The `contextLoads()` test fails
if Spring cannot initialize the context. Run `.\mvnw.cmd test` for tests alone.
The HTTP health check below is a separate check against the running service.

## Build and run

Use JDK 21. Run these commands from the repository root in PowerShell.
The first build needs internet access to download Maven and dependencies.

```powershell
.\mvnw.cmd clean verify
.\mvnw.cmd -pl payment-service spring-boot:run
```

From another terminal, check the service with
`curl.exe http://localhost:8081/actuator/health`. Expect HTTP 200 and
a JSON response containing `"status":"UP"`. Press Ctrl+C in the service terminal to stop it.

On Linux or macOS, use `sh ./mvnw` for Maven and `curl` for the health check.
