# Contributor Guide

## Table of Contents

- [Language Policy](#language-policy)
- [Startup](#startup)
- [Module Map and Dependency Direction](#module-map-and-dependency-direction)
- [Architecture and Layering Conventions](#architecture-and-layering-conventions)
- [Migrations and jOOQ Regeneration](#migrations-and-jooq-regeneration)
- [Booking, Delivery, and Security Invariants](#booking-and-delivery-invariants)
- [Test and Load-Test Commands](#test-and-load-test-commands)

## Language Policy

**English is the sole language of this project.** All source code, identifiers, Javadocs, inline comments, Liquibase/SQL comments, OpenAPI annotations, error messages, log messages, configuration keys, commit messages, and documentation (`README.md`, `AGENTS.md`, etc.) must be written in clear, idiomatic English.

## Startup

See [README.md](README.md) for Docker Compose startup, local execution (`SPRING_PROFILES_ACTIVE=demo`), environment variables, sample `curl` requests, Swagger UI, Grafana, Prometheus, and Mailpit URLs.

## Module Map and Dependency Direction

```text
impl ──▶ api
 │
 └──▶ db

perf (standalone Gatling module, activated via -Pperf)
```

- **`api`** (`api/src/main/java/com/uphill/appointments/api/`):
  - `resource/`: Spring MVC controller interfaces (`AppointmentController`, `DeliveryTaskController`) with HTTP mappings, Jakarta validation annotations, and OpenAPI/Swagger annotations.
  - `dto/`: Operation-grouped DTOs (`dto/appointment/create`, `dto/appointment/list`, `dto/delivery`, `dto/error`).
  - Has **zero** dependencies on `db` or `impl`.
- **`db`** (`db/src/main/resources/db/changelog/`):
  - Liquibase master changelog (`db.changelog-master.yaml`) and formatted SQL migrations for schema (`001-schema.sql`), PostgreSQL constraints (`002-postgres-constraints.sql`), and demo seed data (`003-seed-demo-data.sql`).
- **`impl`** (`impl/src/main/java/com/uphill/appointments/`):
  - `config/` & `config/props/`: Spring configuration (`AppConfig`, `OpenApiConfig`, `RequestIdFilter`, `SecurityConfig`) and `@ConfigurationProperties` classes (`BookingProperties`, `DeliveryProperties`, `IntegrationProperties`, `SecurityProperties`).
  - `controller/`: REST controller implementations (`AppointmentControllerImpl`, `DeliveryTaskControllerImpl`) delegating directly to service interfaces.
  - `dto/`: `UserRole`, `dto/model/` (immutable `@Value` repository/domain models), and `dto/service/` (immutable `@Value` service commands and results).
  - `exception/`: `ApiException` hierarchy and `GlobalExceptionHandler` producing unified `ApiErrorResponse` payloads.
  - `repository/` & `repository/impl/`: Repository interfaces and jOOQ-backed implementations (`AppointmentRepositoryImpl`, `DeliveryTaskRepositoryImpl`).
  - `service/` & `service/impl/`: Business service interfaces and implementations, `DeliveryWorkerPool` (`SmartLifecycle` outbox worker pool), and external integration clients (`CalendarClientImpl`, `RoomReservationClientImpl`, `AppointmentEmailSenderImpl`).
  - `utils/`: Shared utilities (`RequestFingerprint`).
  - `impl/src/main/resources/`: `application.yml`, `application-demo.yml`, and `logback-spring.xml` (JSON logging via `logstash-logback-encoder`).
  - `impl/src/test/`: Unit, `@WebMvcTest`, repository, end-to-end, and concurrency/performance integration tests.
- **`perf`** (`perf/src/test/java/com/uphill/appointments/perf/`):
  - Optional Maven module (`-Pperf` profile) containing Gatling load-test simulations (`BookingContentionSimulation`, `IdempotencyAndMixedLoadSimulation`) and `PerfSupport`.
- **`docker/`**:
  - Containerized observability and stub assets (`docker/prometheus/`, `docker/grafana/`, `docker/stubs/stub_server.py`), wired via `docker-compose.yml` and `Dockerfile`.

## Architecture and Layering Conventions

- **API-first controller interfaces:** Define all routes, HTTP status codes, headers, query parameters, Jakarta validation constraints, and OpenAPI annotations on interfaces in `api/.../resource/`.
- **DTO separation:**
  - Public API DTOs in `api/.../dto/` use Lombok `@Data`, `@NoArgsConstructor`, `@AllArgsConstructor` for Jackson/Spring binding.
  - Internal domain models (`impl/.../dto/model/`) and service commands/results (`impl/.../dto/service/`) are immutable (`@Value`).
- **Thin controllers:** Implementations in `impl/.../controller/` map between API DTOs and service commands/results and delegate directly to service interfaces without business or SQL logic.
- **Encapsulated jOOQ:** Keep jOOQ generated classes (`com.uphill.appointments.persistence.jooq.*`) strictly inside `impl/.../repository/impl/`. Always map records to `dto/model/` before returning to services.
- **Unified error handling:** Throw domain exceptions extending `ApiException` and handle them in `GlobalExceptionHandler` (with matching `ApiErrorResponse` formatting in `SecurityConfig` for `401`/`403`).

## Migrations and jOOQ Regeneration

- Production schema changes go in `db/src/main/resources/db/changelog/*.sql` as Liquibase formatted SQL under `context:schema`, registered in `db.changelog-master.yaml`.
- PostgreSQL-specific DDL (`btree_gist`, `EXCLUDE USING gist`) must carry `dbms:postgresql` so H2-backed jOOQ code generation skips it cleanly.
- Demo seed data belongs in `003-seed-demo-data.sql` under `context:demo`.
- Regenerate jOOQ classes after any schema change:

  ```bash
  ./mvnw -pl api,db,impl test-compile
  ```

## Booking, Delivery, and Security Invariants

1. **Half-open intervals:** Appointments use `[starts_at, ends_at)` computed from `specialty.duration_minutes`. PostgreSQL exclusion constraints `excl_appointment_doctor_overlap` and `excl_appointment_room_overlap` enforce non-overlap per doctor and per room. Concurrent overlap races (`SQLSTATE 23P01`) roll back and retry resource selection up to `app.booking.max-contention-retries` with `app.booking.retry-backoff-ms`.
2. **Idempotency before capacity:** `booking_request` claims `(patient_reference, idempotency_key)` with a SHA-256 `RequestFingerprint` first. Matching fingerprints replay the existing `201 Created` appointment; mismatched fingerprints return `409 IDEMPOTENCY_CONFLICT`. Transaction rollbacks release the key.
3. **Transactional Outbox & strict ordering:** `appointment` creation and insertion of `CALENDAR_UPDATE`, `ROOM_RESERVE`, and `EMAIL_NOTIFY` tasks commit atomically. `DeliveryTaskRepositoryImpl.claimDueTasks` uses `FOR UPDATE SKIP LOCKED` with expiring leases (`claim_token`, `lease_expires_at`). `EMAIL_NOTIFY` is never claimed until both `CALENDAR_UPDATE` and `ROOM_RESERVE` are `SUCCEEDED`.
4. **Role-based access:** `POST /appointments` requires `USER`; `GET /appointments`, `/delivery-tasks/**`, `/actuator/health/**`, and `/actuator/prometheus` require `ADMIN`; Swagger UI (`/swagger-ui/**`, `/v3/api-docs/**`) and `/actuator/health/{liveness,readiness}` are public.
5. **Privacy (PII) & observability:** Never log patient names or emails (`@ToString.Exclude` on PII fields); never put entity or user IDs in Micrometer metric labels. Propagate `requestId` (`X-Request-Id`) and `appointmentId` via SLF4J MDC.

## Test and Load-Test Commands

Integration tests (`*IT`) use Zonky Embedded PostgreSQL and GreenMail, requiring no external Docker services.

- **Unit & `@WebMvcTest` suite (fast feedback):**
  ```bash
  ./mvnw -pl impl test -Dtest="*Test"
  ```
- **Repository, Liquibase, and PostgreSQL constraint tests:**
  ```bash
  ./mvnw -pl impl test -Dtest="AppointmentRepositoryIT,DeliveryTaskRepositoryIT"
  ```
- **End-to-end booking, HTTP API, and outbox recovery tests:**
  ```bash
  ./mvnw -pl impl test -Dtest="BookingEndToEndIT,HttpApiEndToEndIT"
  ```
- **Concurrency & pipeline performance integration tests:**
  ```bash
  ./mvnw -pl impl test -Dtest="BookingLoadIT,PipelinePerformanceIT"
  ```
- **Full verification across `api`, `db`, and `impl` (generates JaCoCo report at `impl/target/site/jacoco/index.html`):**
  ```bash
  ./mvnw test
  ```
- **Gatling load tests (against a running stack, e.g., `docker compose up -d --build`):**
  ```bash
  ./mvnw -pl perf -Pperf gatling:test
  ```
