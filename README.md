# Dispatch API

A small, dependency-free logistics REST API written in Java 21. It models an order's lifecycle from registration through dispatch and delivery, with state transitions enforced by the domain rather than the controller.

**Portfolio learning project:** this is an original, AI-assisted demonstration prepared for experimentation and study. It is not a claim of commercial production experience. The code and trade-offs are intended to be reviewed and understood before presenting the project in an interview.

## Run in two minutes

Requirements: Java 21 JDK (Temurin, OpenJDK, or equivalent), Bash, and an available local TCP port. No database, Maven, or external packages are required.

```sh
bash scripts/test.sh           # compile + run unit-style and HTTP integration checks
bash scripts/run.sh 8080       # start the application on localhost
```

In a separate terminal:

```sh
curl -s http://127.0.0.1:8080/health
# {"status":"ok"}

curl -i -X POST http://127.0.0.1:8080/api/v1/orders \
  -H 'Content-Type: application/json' \
  -d '{"reference":"ORDER-001","destination":"Astana warehouse"}'
```

The response is HTTP 201 with a JSON order and a `Location` header. Copy its order UUID into the next requests:

```sh
ORDER_ID="replace-with-returned-uuid"

curl -s -X POST "http://127.0.0.1:8080/api/v1/orders/$ORDER_ID/dispatch" \
  -H 'Content-Type: application/json' -d '{"driver":"DRIVER-07"}'

curl -s -X POST "http://127.0.0.1:8080/api/v1/orders/$ORDER_ID/deliver"

curl -s 'http://127.0.0.1:8080/api/v1/orders?status=DELIVERED'
```

Stop the server with Ctrl+C. All orders are in memory and disappear when the process stops.

## Lifecycle

```mermaid
stateDiagram-v2
    [*] --> PENDING: create
    PENDING --> DISPATCHED: assign driver
    PENDING --> CANCELLED: cancel
    DISPATCHED --> DELIVERED: deliver
    CANCELLED --> [*]
    DELIVERED --> [*]
```

The API rejects invalid transitions, such as delivering an order that has not been dispatched, and prevents duplicate client references even when two requests arrive at the same time.

## API overview

| Method | Path | Result |
| --- | --- | --- |
| GET | `/health` | Service health |
| POST | `/api/v1/orders` | Create an order with reference and destination |
| GET | `/api/v1/orders` | List orders, optional `?status=PENDING` filter |
| GET | `/api/v1/orders/{id}` | Read one order |
| POST | `/api/v1/orders/{id}/dispatch` | Assign driver and dispatch |
| POST | `/api/v1/orders/{id}/deliver` | Mark order delivered |
| POST | `/api/v1/orders/{id}/cancel` | Cancel pending order |

All responses are JSON; errors have a stable `error` code and human-readable `message`. Example:

```json
{
  "error": "INVALID_TRANSITION",
  "message": "Cannot change PENDING to DELIVERED."
}
```

See [OpenAPI specification](openapi.yaml) for schemas, status codes and request examples.

## Architecture

```text
HTTP client
      |
DispatchServer — routing, content types, validation, HTTP responses
      |
Orders — immutable records, synchronized mutations, lifecycle and uniqueness
      |
In-memory maps (replaceable with relational persistence)
```

- Uses the JDK HTTP server and HTTP client without dependencies.
- The domain owns invariants; HTTP routing translates domain failures into status codes.
- Immutable records eliminate accidental mutation; synchronized operations make the uniqueness check and transition atomic.
- Request bodies are limited to 4 KiB, malformed JSON and unknown fields are rejected.
- The test runner launches the same server implementation on an ephemeral port and sends real HTTP requests.

## Quality checks

```sh
bash scripts/test.sh
# PASS — 94 assertions (domain + real HTTP integration)
```

The checks cover successful creation, read, filtered listing, state transitions, JSON escaping, duplicate references, invalid states and input, content type, oversized bodies, method handling, and simultaneous creation requests. GitHub Actions is configured to run the suite on pushes and pull requests.

## Deliberate limitations and next steps

This implementation favors small, explainable code over infrastructure. It is not production-ready: data is ephemeral, requests are unauthenticated, listing is unpaginated, and the limited JSON codec supports only flat string-valued request objects. The HTTP server binds only to loopback by default.

A production-oriented follow-up would adopt Spring Boot/Jackson, persistence with PostgreSQL, a unique database constraint for order references, transactional state transition checks, API authentication, pagination, structured logs, and integration tests using a real database. The current synchronization strategy is safe within one process, not across multiple instances.

See [interview notes](docs/interview-notes.md) for design questions and a walkthrough.
