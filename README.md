# LedgerFlow — Event-Driven Double-Entry Ledger & Automated Reconciliation Engine

An enterprise-grade financial ledger core built with **Java 21, Spring Boot 3, PostgreSQL, Flyway, RabbitMQ, Prometheus/Grafana, and React + TypeScript**.

Designed to solve the real distributed-systems and accounting integrity bugs that break naive payment/wallet backends: **double-spending, deadlocks under concurrent transfers, duplicate charges on network retries, dual-write event loss, and manual ERP/bank reconciliation drift**.

---

## Why LedgerFlow Is Different from Standard Portfolio Banking Apps

| Engineering Problem | Typical Tutorial / Student App | LedgerFlow Production Architecture |
|---|---|---|
| **Balance Storage** | `UPDATE accounts SET balance = balance - amount` (mutable, loses history, uses `double`) | **Immutable append-only double-entry journal** (`SUM(DEBITS) == SUM(CREDITS)`), integer minor units (`BIGINT` sen), corrections via linked **Reversal Entries** |
| **Network Retries** | Duplicate POST charges customer twice | **SHA-256 Idempotency-Key guard** (concurrent-safe): identical retries return cached `200` + `X-Idempotency-Replayed: true`; mutated payloads reject with `409 Conflict` |
| **Concurrent A↔B Transfers** | Race conditions, negative balances, or DB deadlocks | **Deterministic UUID-ordered `SELECT ... FOR UPDATE`** pessimistic locks + `@Version` safeguard, proven under a 50-thread bidirectional stress test (**0 deadlocks, 0 overdrafts**) |
| **Event Publishing** | Save DB, then call RabbitMQ (loses events on crash) | **Transactional Outbox Pattern** written in the same ACID DB transaction, relayed with exponential backoff, **Dead-Letter Queue (DLQ)**, and operator replay |
| **Bank / ERP Reconciliation** | Manual Excel VLOOKUP | **Automated 5-Way CSV Reconciliation Engine** flagging `MATCHED`, `AMOUNT_MISMATCH`, `DUPLICATE_EXTERNAL`, `MISSING_IN_LEDGER`, and `MISSING_IN_EXTERNAL` with one-click balanced adjustment entries |
| **Verification & Ops** | Happy-path CRUD tests only | Multi-threaded concurrency tests, PostgreSQL 16 Testcontainers, k6 load-test script, custom Prometheus/Grafana metrics, and a live **Chaos Simulator Console** |

---

## System Architecture

```mermaid
flowchart LR
    UI["React + TS Operations & Chaos Console"] -->|REST + Idempotency-Key| API["Spring Boot 3 Ledger API"]
    K6["k6 Load Test Harness"] -->|Concurrent Transfers| API

    subgraph Core["ACID Transaction Boundary"]
        API --> IDEM["SHA-256 Idempotency Guard"]
        IDEM --> LOCK["UUID-Ordered Pessimistic Locks"]
        LOCK --> JE["Immutable Journal Entries & Ledger Lines"]
        JE --> OB["Transactional Outbox Table"]
    end

    JE --> PG[("PostgreSQL 16 + Flyway")]
    OB --> RELAY["Outbox Relay Worker (Backoff + DLQ)"]
    RELAY -->|AMQP Topic Exchange| RMQ["RabbitMQ"]

    CSV["External Bank / ERP CSV"] --> RECON["5-Way Reconciliation Engine"]
    RECON --> PG
    RECON -->|Adjustments| JE

    API -->|/actuator/prometheus| PROM["Prometheus"]
    PROM --> GRAF["Grafana Dashboard"]
```

---

## Quick Start

### Option A: Full Production Stack (PostgreSQL 16 + RabbitMQ + Prometheus + Grafana)
```bash
docker compose up --build
```
- **Operations & Chaos Console:** http://localhost:5173
- **Swagger / OpenAPI UI:** http://localhost:8080/swagger-ui.html
- **Grafana Telemetry Dashboard:** http://localhost:3000 (anonymous Viewer enabled)
- **RabbitMQ Management UI:** http://localhost:15672 (`guest` / `guest`)

### Option B: Zero-Docker Local Dev (Instant Start)
Uses PostgreSQL-compatible embedded H2 + local in-process Outbox sink with pre-seeded Chart of Accounts:
```bash
# Terminal 1 — Backend (Java 21+)
cd backend
./mvnw spring-boot:run          # Linux/macOS
.\mvnw.cmd spring-boot:run      # Windows PowerShell

# Terminal 2 — Frontend (Node 20+)
cd frontend
npm install
npm run dev
```

---

## Running Tests & Benchmarks

### Automated Backend Test Suite (Unit + Concurrency Stress + Outbox DLQ + Reconciliation + Testcontainers)
```bash
cd backend
./mvnw test
```
> `PostgresTestcontainersIntegrationTest` automatically executes against a real **PostgreSQL 16** container whenever Docker is running (including GitHub Actions CI) and skips cleanly on Docker-less machines.

### k6 Load Test & Post-Load Zero-Drift Assertion
```bash
k6 run loadtest/transfer-stress.js
```

---

## Key API Endpoints

| Method | Endpoint | Purpose |
|---|---|---|
| `GET` | `/api/v1/accounts` | List Chart of Accounts (`ASSET`, `LIABILITY`, `REVENUE`, etc.) |
| `POST` | `/api/v1/transfers` | Execute balanced multi-leg transfer with optional fee split & `Idempotency-Key` |
| `POST` | `/api/v1/journal-entries` | Post arbitrary balanced multi-leg double-entry journal |
| `POST` | `/api/v1/journal-entries/{id}/reverse` | Post immutable mirror reversal entry |
| `GET` | `/api/v1/audit/trial-balance` | Mathematical proof: `Σ(Debits) == Σ(Credits)`, account drift, accounting equation |
| `POST` | `/api/v1/reconciliations` | Run 5-way external bank/ERP CSV reconciliation |
| `POST` | `/api/v1/reconciliations/items/{id}/resolve` | Resolve discrepancy via immutable adjustment entry |
| `GET` | `/api/v1/outbox` | Inspect Transactional Outbox pipeline (`PENDING`, `PUBLISHED`, `DEAD_LETTER`) |
| `POST` | `/api/v1/outbox/{id}/replay` | Replay Dead-Letter event after broker recovery |
| `POST` | `/api/v1/chaos/simulate` | Trigger live concurrent transfer + duplicate retry + overdraft chaos storm |
