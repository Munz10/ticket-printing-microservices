# Ticket Printing Platform

[![CI](https://github.com/Munz10/ticket-printing-microservices/actions/workflows/ci.yml/badge.svg)](https://github.com/Munz10/ticket-printing-microservices/actions/workflows/ci.yml)
[![Load test](https://github.com/Munz10/ticket-printing-microservices/actions/workflows/load-test.yml/badge.svg)](https://github.com/Munz10/ticket-printing-microservices/actions/workflows/load-test.yml)

An event-driven backend of independently deployable Spring Boot services that
model a resource-constrained ticket printer: a printing machine with finite
toner/paper, a resupply service that reacts to low-resource events over
RabbitMQ, and a load generator that keeps the machine busy.

The interesting part is the messaging path: events carry an **idempotency
key** so duplicate deliveries are recognised and skipped, failed refills are
**retried with exponential backoff** and then **dead-lettered** instead of
lost, and the whole publish → consume → refill flow is covered by
**Testcontainers integration tests** against a real broker in CI. A **k6**
load test measures `POST /tickets` under concurrency.

**Stack:** Java 17 · Spring Boot 2.7 · Spring AMQP / RabbitMQ · Micrometer ·
Prometheus · Grafana · Docker Compose · JUnit 5 · Testcontainers · k6 ·
GitHub Actions

## Quickstart

Requires Docker.

```bash
git clone https://github.com/Munz10/ticket-printing-microservices.git
cd ticket-printing-microservices
docker compose up --build
```

| What | Where |
|---|---|
| printing-service API | http://localhost:8081 (`/tickets`, `/status`) |
| RabbitMQ management UI | http://localhost:15672 (`guest`/`guest`) |
| Grafana dashboard | http://localhost:3000 (`admin`/`admin`) |
| Prometheus | http://localhost:9090 |

```bash
curl -X POST "http://localhost:8081/tickets?type=BUSINESS"
curl http://localhost:8081/status
```

Optional settings (retry attempts/backoff, load-generator rate) are listed in
[`.env.example`](.env.example); copy it to `.env` to override them.

Load test (with the stack running):

```bash
docker compose --profile loadtest run --rm k6
```

## Architecture

```mermaid
flowchart LR
    P[passenger-service<br/>load generator] -- "POST /tickets" --> PS
    K6[k6 load test] -. "POST /tickets" .-> PS

    subgraph PS [printing-service]
        M[(machine state<br/>toner / paper)]
    end

    PS -- "ResourceLowEvent<br/>eventId = idempotency key" --> X{{"resource-events<br/>topic exchange"}}
    X -- "resource.*.low" --> Q[["resupply.resource-events"]]
    Q --> RS

    subgraph RS [resupply-service]
        L[listener<br/>dedupe on eventId] --> R[retry 4x<br/>1s → 2s → 4s]
    end

    R -- "POST /refill/toner or /refill/paper" --> PS
    R -- "retries exhausted:<br/>reject, no requeue" --> DLX{{"resource-events.dlx"}}
    DLX --> DLQ[["resupply.resource-events.dlq"]]

    PS & RS & P -. "/actuator/prometheus" .-> PROM[Prometheus] --> G[Grafana]
```

1. `printing-service` owns the machine state. When toner or paper crosses its
   minimum it publishes one `ResourceLowEvent` (once per depletion, re-armed
   after a refill) to the `resource-events` topic exchange, with a UUID
   `eventId` that is also the AMQP `message-id`. If the publish fails, or no
   refill arrives in time, a later ticket request sends a new event.
2. `resupply-service` consumes `resupply.resource-events`, skips any `eventId`
   it has already processed, and calls the matching refill endpoint.
3. A failed refill (printing-service unreachable / erroring) is retried with
   exponential backoff. If every attempt fails, the message is rejected
   without requeue and RabbitMQ routes it through `resource-events.dlx` to
   `resupply.resource-events.dlq`, where it waits for inspection or replay.

## Design decisions

**Events over polling.** The first version had resupply-service poll
`GET /status`. Events remove the polling load and the detection delay, and
decouple the services: printing-service doesn't know who reacts to a
low-resource event. Printing never depends on the broker — if a publish
fails, the print request still succeeds and the failure is counted
(`printing_resource_low_events_total{outcome="failed"}`).

**Re-send a lost event instead of staying empty.** One event per depletion
avoids an event storm, but if that event is lost the machine would reject
every ticket forever. So while a resource stays low, ticket requests (including
rejected ones) send a new event after 5s if the last publish failed, or after
60s if it was published but no refill arrived, for example because it was
dead-lettered (`machine.low-event.*`). Trade-off: if the first event was only
slow, both are handled, which can add one extra pack of paper.

**Idempotency key on every event.** RabbitMQ delivers at-least-once: a
consumer crash before the ack, a connection drop or a publisher retry can all
produce the same event twice, and a second refill is a real side effect. Each
event carries a UUID `eventId`; resupply-service records it **only after the
refill succeeds** (so a failed attempt is still retryable) and acknowledges
duplicates without acting. The store is a bounded in-memory window of the
last 10,000 keys: duplicates arrive close together, so a window is enough for
one instance. It does not survive a restart or span replicas — a shared store
(Redis `SET NX` with a TTL, or a unique-key table) is the documented next step.
This is not exactly-once: if the service crashes between the refill and
recording the key, or the refill succeeds but its response is lost, the refill
runs again. That is harmless for toner (always set to full) but adds a second
pack of paper, capped at a full tray.

**Retry in the consumer, then a DLQ — not infinite requeue.** Requeueing a
failed message straight back to the queue turns a downstream outage into a
hot loop. Instead the listener container retries in-process with exponential
backoff (4 attempts: 1s, 2s, 4s; capped at 10s, configurable), and after that
a recoverer counts the message (`resupply_dead_lettered_total`) and rejects
it with `requeue=false`. The queue's `x-dead-letter-exchange` sends it to a
dedicated DLQ, so nothing is silently dropped and the failure is visible on
the Grafana dashboard. Trade-off: in-process retries hold the consumer for up
to ~7s per failing message; for longer outages a delayed-retry queue (TTL +
DLX back to the main queue) would free the consumer.

**Test against a real broker.** Unit tests mock RabbitMQ, which can't catch
topology mistakes (wrong DLX arguments, routing keys, JSON type headers
between services). Integration tests start RabbitMQ with Testcontainers and
drive the real listener container, retry policy and DLQ. They run as `*IT`
classes under Maven Failsafe, so `mvn verify` in CI runs them on every push.

**Shared JSON contract without a shared library.** Each service has its own
copy of `ResourceLowEvent`; the consumer infers the target type from the
listener method instead of trusting the publisher's `__TypeId__` header, and
unknown fields are ignored, so either side can add fields without a lockstep
deploy. Both use Spring Boot's `ObjectMapper` so `occurredAt` is ISO-8601.

## Results

**Load test** — `POST /tickets`, k6 ramping to 50 concurrent virtual users,
60s steady state, no think time
([script](load-test/tickets.js), [workflow](.github/workflows/load-test.yml)).

| Metric | Result |
|---|---|
| p95 latency | **19.64 ms** (p50 2.9 ms, p99 27.8 ms) |
| Throughput | **7,667 req/s** (613,369 requests in 80s incl. ramp) |
| Errors (not 200/409) | 0% |
| p95 by outcome | 200 printed: 19.76 ms · 409 rejected: 19.63 ms |
| Outcomes | 81,223 printed (200) · 532,146 rejected (409) |

Measured on a GitHub-hosted `ubuntu-latest` runner (4 vCPU, 15 GB RAM) with
the services, RabbitMQ and k6 all running on that one machine via Docker
Compose ([run](https://github.com/Munz10/ticket-printing-microservices/actions/runs/47525400149)).
Treat it as a reproducible baseline, not a production capacity figure.

What the numbers say: the HTTP path stays fast and error-free at 50
concurrent clients, and a print costs the same as a rejection, because both
are a short critical section on the in-memory machine state. At this rate,
though, the single simulated machine drains in a few requests, so 87% of
requests get `409` while refills arrive one event at a time (about 1,000
tickets/s are actually printed). That throughput is limited by the resupply
loop, not the API. Batching refills or modeling several machines is on the
roadmap.

**Tests** — run on every push and PR by the [CI workflow](.github/workflows/ci.yml):

| Service | Unit tests | Integration tests (Testcontainers + RabbitMQ) |
|---|---|---|
| printing-service | 21 | `ResourceLowPublishingIT`: HTTP prints cross the toner minimum → exactly one event with `eventId` = `message-id` reaches the broker; no immediate re-publish while still low |
| resupply-service | 8 | `ResupplyFlowIT`: event → refill; duplicate `eventId` → one refill; transient failure → retried, succeeds; persistent failure → retried 3x, lands on the DLQ, `resupply_dead_lettered_total` +1 |
| passenger-service | 3 | — |

## Services

### `printing-service` (port 8081)
Owns the machine state (toner level, paper level, tickets printed) in memory,
guarded by a lock.

- `POST /tickets?type=ECONOMY|BUSINESS|FIRST_CLASS|VIP_PREMIUM` — print a
  ticket (consumes toner/paper; `409 Conflict` if not enough resources,
  `400 Bad Request` for an unknown `type`)
- `GET /status` — current toner/paper levels and tickets printed
- `POST /refill/toner` — refill toner to full
- `POST /refill/paper` — add one pack of paper (capped at a full tray)

### `resupply-service` (port 8082)
Consumes `ResourceLowEvent`s and calls `/refill/toner` or `/refill/paper`,
with idempotency, retry and dead-lettering as described above. No public
endpoints besides Actuator.

Configuration: `PRINTING_SERVICE_URL`, `RABBITMQ_HOST|PORT|USERNAME|PASSWORD`,
`RESUPPLY_RETRY_MAX_ATTEMPTS` (default 4), `RESUPPLY_RETRY_INITIAL_INTERVAL`
(default `1s`), `resupply.idempotency.max-tracked-events` (default 10000).

### `passenger-service` (port 8083)
Load generator: on a fixed interval (`PASSENGER_REQUEST_INTERVAL_MS`, default
2000) it requests a random ticket type from printing-service and records the
outcome, tolerating `409 Conflict`.

## Observability

Every service exposes `/actuator/health` and `/actuator/prometheus`;
Prometheus scrapes them every 5s, and Grafana is pre-provisioned with a
"Ticket Printing" dashboard ([JSON](grafana/dashboards/ticket-printing.json)).

| Metric | Service | Meaning |
|---|---|---|
| `printing_toner_level`, `printing_paper_level` | printing | current resource gauges |
| `printing_tickets_printed_total{type}` | printing | tickets printed by type |
| `printing_resource_unavailable_total` | printing | print requests rejected with 409 |
| `printing_resource_low_events_total{resource,outcome}` | printing | events published (`published`/`failed`) |
| `resupply_refills_total{resource,outcome}` | resupply | refill attempts (`success`/`failed`, per attempt) |
| `resupply_duplicate_events_total{resource}` | resupply | duplicate events skipped by idempotency check |
| `resupply_dead_lettered_total{resource}` | resupply | events sent to the DLQ after retries were exhausted |
| `passenger_tickets_requested_total{type,outcome}` | passenger | simulated requests (`printed`/`rejected`/`error`) |

## Running without Docker Compose

Each service runs on its own with `./mvnw spring-boot:run` (RabbitMQ on
`localhost:5672` is needed by printing-service and resupply-service).
`./mvnw test` runs the unit tests; `./mvnw verify` also runs the
Testcontainers integration tests and therefore needs a running Docker daemon.

> Upgrading an existing deployment: `resupply.resource-events` is now
> declared with dead-letter arguments. RabbitMQ refuses to redeclare an
> existing queue with different arguments, so delete the old queue (or run
> `docker compose down -v`) before starting the new version.

## Roadmap

- Shared idempotency store (Redis `SET NX` + TTL) so deduplication survives
  restarts and works across multiple resupply-service replicas
- Delayed-retry queue (TTL + DLX) for long outages instead of in-process backoff
- DLQ replay tooling (re-publish selected messages after a fix) and an alert
  on `resupply_dead_lettered_total`
- Publisher confirms + transactional outbox so an event can't be lost between
  the state change and the publish
- Multiple machines / batched refills, so printed-ticket throughput is not
  capped by one machine draining between refill events
- Persist machine state in Postgres instead of in memory
- Publish images to a registry from CI
