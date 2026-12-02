# Medical Appointments Service

A **Spring Boot 3 (Java 17)** service for scheduling medical appointments in mainland Portugal (`Europe/Lisbon`).

The system automatically assigns an available doctor of the requested specialty and a compatible consultation room for the desired timeslot, prevents double-booking (overbooking) at the database level, and reliably synchronizes external systems (doctor calendar, room reservation, and patient confirmation email) via the **Transactional Outbox** pattern.

---

## Tech Stack

| Category | Technologies & Tools |
| :--- | :--- |
| **Language & Framework** | Java 17, Spring Boot 3.4.5 (`Web`, `Security`, `Validation`, `Mail`, `Actuator`) |
| **Database & Migrations** | PostgreSQL 16 (`btree_gist` extension, exclusion constraints), Liquibase (formatted SQL), jOOQ |
| **API Documentation** | OpenAPI 3 / Swagger UI (`springdoc-openapi-starter-webmvc-ui` 2.8.0) |
| **Observability** | Micrometer + Prometheus, Grafana (pre-provisioned dashboard), Logback + `logstash-logback-encoder` 8.0 (JSON logs with MDC) |
| **Testing** | JUnit 5, MockMvc, Spring Security Test, Zonky Embedded PostgreSQL 2.1.0, GreenMail 2.1.2, JaCoCo 0.8.12 |
| **Load Testing** | Gatling 3.13.5 (dedicated `perf` Maven module) |
| **Infrastructure & Stubs** | Docker & Docker Compose, Mailpit (SMTP + Web UI), Python 3.12 HTTP stubs for calendar and room systems |

---

## Getting Started

> **Docker Compose is the preferred way to run the project.** It brings up the entire stack with a single command: PostgreSQL 16, external calendar and room stubs, Mailpit, the application itself, Prometheus, and Grafana with a pre-provisioned dashboard.

### Option 1: Run with Docker Compose (Recommended)

1. *(Optional)* Override the default demo credentials via environment variables — if omitted, the defaults from `docker-compose.yml` are used (`patient-demo` / `patient-demo-pass` and `admin-demo` / `admin-demo-pass`):

   ```bash
   export APP_USER_USERNAME=patient-demo
   export APP_USER_PASSWORD=patient-demo-pass
   export APP_ADMIN_USERNAME=admin-demo
   export APP_ADMIN_PASSWORD=admin-demo-pass
   ```

2. Start the full stack:

   ```bash
   docker compose up -d --build
   ```

3. Wait until the `app` container passes its readiness probe (`/actuator/health/readiness`):

   ```bash
   docker compose ps
   ```

4. Stop the stack:

   ```bash
   docker compose down
   ```

### Option 2: Run Locally Without Docker

To run the application directly on your host machine, you will need:

1. **JDK 17** (or newer). Maven does not need to be installed globally — the repository includes the Maven Wrapper (`./mvnw` / `.\mvnw.cmd`).
2. **PostgreSQL 16** with `btree_gist` support and an `appointments` database (expected on `localhost:5432` by default).
3. **External HTTP services** for doctor calendars and room reservations. For local development, you can run the included Python stubs (requires **Python 3**):

   ```bash
   STUB_PORT=8081 python3 docker/stubs/stub_server.py
   STUB_PORT=8082 python3 docker/stubs/stub_server.py
   ```

4. **An SMTP server** for outgoing confirmation emails (expected on `localhost:1025` by default, e.g., a locally running Mailpit instance).
5. **Environment variables & Spring profile:**
   - The easiest setup is to activate `SPRING_PROFILES_ACTIVE=demo`, which loads [application-demo.yml](impl/src/main/resources/application-demo.yml), enables Liquibase demo seed data (`schema,demo`), and provides default database and user credentials.
   - Without the `demo` profile, you must explicitly provide `SPRING_DATASOURCE_USERNAME`, `SPRING_DATASOURCE_PASSWORD`, `APP_USER_USERNAME`, `APP_USER_PASSWORD`, `APP_ADMIN_USERNAME`, and `APP_ADMIN_PASSWORD` (plus `CALENDAR_BASE_URL`, `ROOM_BASE_URL`, `MAIL_HOST`, and `MAIL_PORT` if non-default).

6. Start the application:

   ```bash
   SPRING_PROFILES_ACTIVE=demo ./mvnw -pl impl spring-boot:run
   ```

   On Windows PowerShell:

   ```powershell
   $env:SPRING_PROFILES_ACTIVE="demo"
   .\mvnw.cmd -pl impl spring-boot:run
   ```

---

## Service Endpoints & URLs (Docker Compose)

| Service | URL | Credentials (demo) | Purpose |
| :--- | :--- | :--- | :--- |
| **Application REST API** | `http://localhost:8080` | `patient-demo` / `patient-demo-pass` (`USER`)<br>`admin-demo` / `admin-demo-pass` (`ADMIN`) | Core HTTP API endpoints |
| **Swagger UI (OpenAPI)** | [http://localhost:8080/swagger-ui.html](http://localhost:8080/swagger-ui.html) | Basic Auth in UI | Interactive API documentation & testing (OpenAPI JSON: `/v3/api-docs`) |
| **Grafana** | [http://localhost:3000](http://localhost:3000) | `admin` / `admin` | Metrics visualization |
| **Grafana Dashboard** | [Medical Appointments Service](http://localhost:3000/d/med-appointments-overview/medical-appointments-service) | `admin` / `admin` | Pre-provisioned dashboard: booking RPS, p95 latency, capacity conflicts, delivery failures, oldest unfinished task age |
| **Prometheus** | [http://localhost:9090](http://localhost:9090) | — | Metrics scraping and ad-hoc PromQL queries |
| **Mailpit (Web UI)** | [http://localhost:8025](http://localhost:8025) | — | Inspect outgoing patient confirmation emails (SMTP listens on `localhost:1025`) |
| **Calendar Stub** | [http://localhost:8081/calendar/appointments](http://localhost:8081/calendar/appointments) | — | Mock external doctor calendar service (`GET` lists recorded events) |
| **Room Reservation Stub** | [http://localhost:8082/reservations](http://localhost:8082/reservations) | — | Mock external room reservation service (`GET` lists recorded reservations) |
| **Actuator Probes** | [http://localhost:8080/actuator/health/readiness](http://localhost:8080/actuator/health/readiness) | Public (`liveness` / `readiness`) | Liveness/Readiness probes; `/actuator/prometheus` and detailed `/actuator/health/**` require `ADMIN` role |
| **PostgreSQL** | `localhost:5432` | `appointments` / `appointments` | Primary service database (`appointments`) |

---

## Testing & Load Testing

### Unit, Integration, and End-to-End Tests

Integration tests use **Zonky Embedded PostgreSQL** and **GreenMail**, so no manually started Docker stack is required.

- **Run the full test suite (unit, MockMvc, repository, and E2E tests):**

  ```bash
  ./mvnw test
  # Windows PowerShell:
  .\mvnw.cmd test
  ```

- **Fast unit & MockMvc tests:**

  ```bash
  ./mvnw -pl impl test -Dtest="*Test"
  ```

- **Database & PostgreSQL exclusion constraint tests:**

  ```bash
  ./mvnw -pl impl test -Dtest=AppointmentRepositoryIT
  ```

- **End-to-end booking, idempotency, and outbox recovery tests:**

  ```bash
  ./mvnw -pl impl test -Dtest=BookingEndToEndIT
  ```

JaCoCo code coverage reports are generated at `impl/target/site/jacoco/index.html`.

### Load Testing (Gatling)

The `perf` module (activated via the `-Pperf` Maven profile) provides two Gatling simulations targeting a running stack (e.g., `docker compose up -d --build`):

- `com.uphill.appointments.perf.BookingContentionSimulation` — high-concurrency contention on the same timeslot (verifies clean `201` / `409` responses with zero `5xx` errors).
- `com.uphill.appointments.perf.IdempotencyAndMixedLoadSimulation` — concurrent idempotent retries combined with mixed-specialty bookings and admin listing traffic.

Run all simulations:

```bash
./mvnw -pl perf -Pperf gatling:test
# Windows PowerShell:
.\mvnw.cmd -pl perf -Pperf gatling:test
```

Run a single simulation or override target URL / credentials (`baseUrl`, `userUsername`, `userPassword`, `adminUsername`, `adminPassword`):

```bash
./mvnw -pl perf -Pperf gatling:test \
  -DbaseUrl=http://localhost:8080 \
  -Dgatling.simulationClass=com.uphill.appointments.perf.BookingContentionSimulation
```

HTML reports are generated under `perf/target/gatling/`.

---

## Architecture Highlights

- **Strict multi-module boundaries:**
  - `api` — HTTP controller interfaces (`AppointmentController`, `DeliveryTaskController`), Jakarta validation annotations, and DTOs; zero dependencies on `db` or `impl`.
  - `db` — Liquibase formatted SQL migrations (`schema` and `demo` contexts).
  - `impl` — business services, security configuration, repositories (jOOQ records are encapsulated inside the repository layer), outbox workers, and external integration clients.
- **Database-enforced anti-overbooking:**
  - Appointments use half-open intervals `[starts_at, ends_at)`, with duration derived from `specialty.duration_minutes`.
  - PostgreSQL `btree_gist` exclusion constraints (`excl_appointment_doctor_overlap`, `excl_appointment_room_overlap`) physically prevent overlapping bookings per doctor and per room even under heavy concurrency.
  - When a concurrent overlap race occurs (`SQLSTATE 23P01`), the transaction rolls back (releasing the idempotency claim) and retries resource selection in a fresh transaction with configurable backoff.
- **Idempotency before capacity checks:**
  - The `booking_request` table atomically claims `(patient_reference, idempotency_key)` alongside a SHA-256 request fingerprint.
  - Retries with a matching payload replay the original `201 Created` response; reusing a key with a different payload returns `409 IDEMPOTENCY_CONFLICT`. Failed/rolled-back bookings release the key.
- **Transactional Outbox & strict delivery ordering:**
  - Creating an `appointment` and inserting three `delivery_task` records (`CALENDAR_UPDATE`, `ROOM_RESERVE`, `EMAIL_NOTIFY`) commit atomically in a single transaction.
  - A background worker pool claims due tasks using `FOR UPDATE SKIP LOCKED`, expiring leases (`claim_token`, `lease_expires_at`), and exponential backoff on failures.
  - `EMAIL_NOTIFY` is **never claimed** until both `CALENDAR_UPDATE` and `ROOM_RESERVE` reach `SUCCEEDED`, guaranteeing patients never receive confirmation for an unapplied external reservation.
- **Privacy (PII) & observability:**
  - Patient names and emails are excluded from logs (`@ToString.Exclude`), and entity IDs are never placed in Micrometer metric labels.
  - End-to-end tracing uses SLF4J MDC (`requestId`, `appointmentId`) and the `X-Request-Id` header.
  - All errors (including Spring Security `401`/`403` responses) use a unified `ApiErrorResponse` payload (`code`, `detail`, `requestId`, `timestamp`).
- **Timezone & DST handling (`Europe/Lisbon`):**
  - API requests accept ISO-8601 timestamps with an explicit offset (e.g., `+01:00` or `Z`), PostgreSQL stores `starts_at` / `ends_at` as `TIMESTAMP WITH TIME ZONE` (`timestamptz`), and API responses return instants normalized to UTC (`Z`).
  - Outgoing patient confirmation emails format appointment times in the clinic's local timezone configured via `CLINIC_ZONE_ID` (`app.integration.clinic-zone-id`, defaulting to `Europe/Lisbon`), automatically handling mainland Portugal DST (`WET` / `WEST`).

---

## API Endpoints

### 1. Core Endpoints (Functional Requirements)

In the `demo` profile, the database is seeded with four specialties: `GENERAL_PRACTICE` (30 min), `CARDIOLOGY` (30 min), `DERMATOLOGY` (20 min), and `PEDIATRICS` (30 min).

#### `POST /appointments` — Book an Appointment

- **Access:** `USER` role (Basic Auth)
- **Required Header:** `Idempotency-Key` (max 128 characters)
- **Status Codes:** `201 Created` (booked or idempotent replay), `400` (validation error), `401`/`403` (auth), `404` (specialty not found), `409` (no available doctor/room capacity or `Idempotency-Key` conflict), `503` (contention retries exhausted).

**Example Request:**

```bash
curl -i -u patient-demo:patient-demo-pass \
  -H "Content-Type: application/json" \
  -H "Idempotency-Key: booking-001" \
  -X POST http://localhost:8080/appointments \
  -d '{
    "patient": {
      "name": "Maria Silva",
      "email": "maria.silva@example.pt"
    },
    "specialtyCode": "CARDIOLOGY",
    "startsAt": "2027-06-15T10:00:00+01:00"
  }'
```

**Example Response (`201 Created`):**

```json
{
  "appointmentId": "c7a9d3f4-5b1e-4e8a-9c2d-8f1a2b3c4d5e",
  "startsAt": "2027-06-15T10:00:00+01:00",
  "endsAt": "2027-06-15T10:30:00+01:00",
  "specialtyCode": "CARDIOLOGY",
  "specialtyName": "Cardiology",
  "doctor": {
    "id": 3,
    "name": "Dr. Beatriz Ferreira"
  },
  "room": {
    "id": 3,
    "code": "ROOM-201"
  }
}
```

#### `GET /appointments` — List Scheduled Appointments

- **Access:** `ADMIN` role (Basic Auth)
- **Query Parameters:** `page` (default `0`), `size` (default `20`, range `1`–`100`)

**Example Request:**

```bash
curl -u admin-demo:admin-demo-pass \
  "http://localhost:8080/appointments?page=0&size=20"
```

**Example Response (`200 OK`):**

```json
{
  "items": [
    {
      "appointmentId": "c7a9d3f4-5b1e-4e8a-9c2d-8f1a2b3c4d5e",
      "patientReference": "patient-demo",
      "startsAt": "2027-06-15T10:00:00+01:00",
      "endsAt": "2027-06-15T10:30:00+01:00",
      "specialtyCode": "CARDIOLOGY",
      "specialtyName": "Cardiology",
      "doctorId": 3,
      "doctorName": "Dr. Beatriz Ferreira",
      "roomId": 3,
      "roomCode": "ROOM-201"
    }
  ],
  "page": {
    "number": 0,
    "size": 20,
    "totalElements": 1,
    "totalPages": 1
  }
}
```

---

### 2. Additional Operational Endpoints (and Rationale)

**Why these endpoints were added:** Because doctor calendar updates, room reservations, and confirmation emails run asynchronously via the Transactional Outbox, a prolonged outage in a downstream system will eventually move a task to `FAILED` once `delivery.max-attempts` is exhausted. Without a dedicated operational API, investigating failures and re-driving stuck tasks would require direct SQL access to the database. The `/delivery-tasks` endpoints make the outbox pipeline observable and operable in production.

#### `GET /delivery-tasks` — Inspect Outbox Delivery Tasks

- **Access:** `ADMIN` role (Basic Auth)
- **Query Parameters:**
  - `appointmentId` (optional, appointment UUID)
  - `state` (optional: `PENDING`, `IN_PROGRESS`, `SUCCEEDED`, `FAILED`)
  - `limit` (default `100`, range `1`–`500`)

**Example Request:**

```bash
curl -u admin-demo:admin-demo-pass \
  "http://localhost:8080/delivery-tasks?state=FAILED&limit=50"
```

**Example Response (`200 OK`):**

```json
{
  "items": [
    {
      "id": 42,
      "appointmentId": "c7a9d3f4-5b1e-4e8a-9c2d-8f1a2b3c4d5e",
      "action": "CALENDAR_UPDATE",
      "state": "FAILED",
      "attemptCount": 5,
      "nextAttemptAt": "2027-06-15T09:05:00Z",
      "lastError": "503 Service Unavailable from calendar-stub",
      "blockingReason": null,
      "createdAt": "2027-06-15T09:00:00Z",
      "updatedAt": "2027-06-15T09:05:00Z"
    }
  ]
}
```

#### `POST /delivery-tasks/{taskId}/retry` — Retry a Failed Delivery Task

- **Access:** `ADMIN` role (Basic Auth)
- **Behavior:** Resets a `FAILED` task back to `PENDING` so the outbox worker picks it up immediately. Returns `404` if the task does not exist, or `409 Conflict` if it is not in the `FAILED` state.

**Example Request:**

```bash
curl -u admin-demo:admin-demo-pass \
  -X POST http://localhost:8080/delivery-tasks/42/retry
```

**Example Response (`200 OK`):**

```json
{
  "id": 42,
  "appointmentId": "c7a9d3f4-5b1e-4e8a-9c2d-8f1a2b3c4d5e",
  "action": "CALENDAR_UPDATE",
  "state": "PENDING",
  "attemptCount": 5,
  "nextAttemptAt": "2027-06-15T09:10:00Z",
  "lastError": "503 Service Unavailable from calendar-stub",
  "blockingReason": null,
  "createdAt": "2027-06-15T09:00:00Z",
  "updatedAt": "2027-06-15T09:10:00Z"
}
```

---

## Future Extension Opportunities

- **Appointment cancellation & rescheduling (`DELETE /appointments/{id}`, `PATCH /appointments/{id}`):** soft cancellation or slot updates backed by compensating outbox tasks to release the doctor's calendar, cancel the room reservation, and notify the patient.
- **Doctor working schedules & clinic holidays:** support shift hours, breaks, vacations, and Portuguese public holidays when evaluating doctor availability.
- **Discovery & patient self-service APIs:** `GET /specialties`, `GET /slots/availability` (preview available timeslots before booking), and `GET /appointments/my` for patients to view their own bookings.
- **Rich filtering on admin listing:** filter `GET /appointments` by date range, doctor, specialty, and `patientReference`.
- **OAuth2 / OIDC authentication:** replace `InMemoryUserDetailsManager` and Basic Auth with JWT-based authentication and derive `patientReference` from the external IdP subject claim.
- **Outbox operational maturity:** dedicated Dead-Letter Queue (DLQ) handling, Prometheus/Alertmanager alerts on `delivery_oldest_unfinished_age_seconds`, and scheduled archival/cleanup of expired `booking_request` records.
- **Multi-clinic / multi-branch support:** associate doctors and rooms with specific clinic locations and timezones.
- **Event-driven client notifications:** expose delivery status updates via Webhooks or Server-Sent Events (SSE) so client apps can react in real time once external reservations complete.

### Scalability & High-Throughput Evolution

- **Connection pooling & read replicas:** place PgBouncer in front of PostgreSQL as API replicas scale horizontally so aggregate HikariCP pools stay within `max_connections`, and offload read-only endpoints (`GET /appointments`, `GET /delivery-tasks`) to read replicas.
- **Keyset pagination & table partitioning:** replace `OFFSET` pagination and full-table `COUNT(*)` in `GET /appointments` with cursor/keyset pagination on `(starts_at, id)`, and partition `appointment` by `starts_at` (e.g., monthly or quarterly) with historical archival.
- **GiST-aligned availability queries:** rewrite overlap checks in `findAvailableDoctor` and `findAvailableRoom` using `tstzrange(starts_at, ends_at, '[)') && ...` so PostgreSQL can directly leverage the existing GiST indexes as appointment volume grows.
- **Dedicated outbox worker scaling:** separate API and worker topologies (`app.delivery.enabled=false` on API pods, `true` on worker pods) to scale outbox throughput independently, claim tasks in larger batches, and decouple `delivery_oldest_unfinished_age_seconds` metric sampling from each worker loop.
- **Distributed cron locking & traffic protection:** coordinate `purgeExpiredRecords` across replicas with a distributed lock (e.g., ShedLock), add API rate limiting on `POST /appointments`, and apply circuit breakers to outbound calendar and room clients during prolonged downstream outages.
