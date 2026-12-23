# Job Watcher

> **Status: work in progress.** This README only describes what is already built and committed. It will be updated as more is added.

Job Watcher watches company career sites for new job postings that match my filters, so I don't have to check each site by hand.

## What works today

- **Workday poller**: a scheduled job reads the Workday `/wday/cxs/...` jobs API for each configured portal.
  - Pagination, multiple search texts per portal, and de-duplication by external id.
  - Retries with exponential backoff and jitter on 429, 5xx and IO errors. It fails fast on other 4xx errors.
  - A polite delay between requests, and one failing portal does not stop the others.
  - Seven portals are configured (for example Autodesk, Visa, Mastercard, Adobe, Salesforce, NVIDIA, Expedia).
- **Filtering**: exclude jobs by title keyword (word-boundary match) and keep only the configured locations.
- **Postgres storage**: schema managed by Flyway. Inserts use `ON CONFLICT DO NOTHING`, and each portal is saved in one transaction. The first run is a baseline, so only jobs that appear afterwards count as new.
- **Kafka pipeline** (single broker, KRaft mode):
  - The poller publishes new jobs to `jobs.discovered`.
  - A **scorer** consumes them, saves a score and publishes to `jobs.scored`. The score is a **stub** (a fixed value), not a real model yet.
  - A **notifier** consumes `jobs.scored` and only writes a log line.
  - Failed messages are retried 3 times, then sent to dead-letter topics (`*.dlt`). Consumers are idempotent through database unique keys.
- **Tests**: unit tests for the filter, the Workday client and the poll service, plus repository and pipeline tests.

## Architecture

```mermaid
flowchart LR
    W[("Workday career sites")] --> P[Poller]
    P -->|insert| DB[(Postgres)]
    P -->|publish| T1[["jobs.discovered"]]
    T1 --> S[Scorer: stub score]
    S -->|save score| DB
    S -->|publish| T2[["jobs.scored"]]
    T2 --> N[Notifier: log only]
    T1 -. after retries .-> D1[["jobs.discovered.dlt"]]
    T2 -. after retries .-> D2[["jobs.scored.dlt"]]
```

It is one Spring Boot application with three components (poller, scorer, notifier) that communicate through Kafka.

## Tech stack

Java 21, Spring Boot 3.5, Maven, PostgreSQL 16, Flyway, Apache Kafka (Spring Kafka), Docker Compose.

## Running it locally

Requirements: JDK 21, Maven and Docker.

```bash
# 1. Create your env file and set a password
cp .env.example .env

# 2. Start Postgres and Kafka
docker compose --env-file .env up -d

# 3. Run the app (export the variables from .env first)
set -a; source .env; set +a
mvn spring-boot:run

# Run the build and tests
mvn verify
```

Portals, filters and the poll interval are set in `src/main/resources/application.yml`.

## Documentation

[LEARNING.md](LEARNING.md) explains how it works and the concepts behind it.

## Not built yet

LLM scoring, Telegram alerts, more job sources, Kubernetes and tracing are not built yet.
