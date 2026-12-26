# Job Watcher

Job Watcher checks company career sites for new jobs, uses a **local LLM** to score how well each job fits my resume, and sends the good ones to my **Telegram** bot. It also writes a simple **job board** web page, sorted by score.

I built it because checking 70 career sites by hand every day is slow and boring. It runs fully on my laptop (MacBook Air M1, 8 GB RAM) and costs **zero**: no cloud and no paid API.

**What it uses:** Java 21, Spring Boot 4, Spring AI, Apache Kafka, PostgreSQL, Flyway, Ollama (`qwen3:4b`), Docker, Kubernetes (k3d), OpenTelemetry, Jaeger, GitHub Actions.

---

## Table of contents

1. [What it does](#1-what-it-does)
2. [Architecture](#2-architecture)
3. [Life of one job](#3-life-of-one-job)
4. [How it starts](#4-how-it-starts)
5. [The main parts, one by one](#5-the-main-parts-one-by-one)
6. [Reliability: what happens when things fail](#6-reliability-what-happens-when-things-fail)
7. [Database](#7-database)
8. [LLM scoring and how I measured it](#8-llm-scoring-and-how-i-measured-it)
9. [Running on Docker Compose](#9-running-on-docker-compose)
10. [Running on Kubernetes (k3d)](#10-running-on-kubernetes-k3d)
11. [Tracing with Jaeger](#11-tracing-with-jaeger)
12. [Tests and CI](#12-tests-and-ci)
13. [Why I chose these tools](#13-why-i-chose-these-tools)
14. [Known limits](#14-known-limits)
15. [Project layout](#15-project-layout)

---

## 1. What it does

1. Every hour a **poller** calls the public job APIs of many companies. Three kinds of site are supported: **Workday**, **Greenhouse** and **Lever**. About 70 portals are configured.
2. A **filter** keeps only jobs that look right: title does not contain words like `senior`, `lead`, `manager`; location is Bengaluru; posted in the last 3 days.
3. New matching jobs are saved in **Postgres** and published to **Kafka** (topic `jobs.discovered`).
4. A **scorer** reads each message and asks a local LLM: "How well does this job fit my resume?" The LLM returns a score from 0 to 100, matched skills, missing skills, a seniority fit and a one-line reason.
5. The result is saved (as **JSONB**) and published to a second topic, `jobs.scored`.
6. A **notifier** reads it. If the score is at least 70, it sends a **Telegram** message with the score, reason and apply link.
7. A **job board** HTML page (`data/job-board.html`) is rebuilt every minute from a database view, best score first.

It is **one Spring Boot application** with three logical parts (poller, scorer, notifier). They talk through Kafka, but they are **not** separate microservices.

---

## 2. Architecture

```mermaid
flowchart LR
    subgraph Internet
        WD["Workday APIs"]
        GH["Greenhouse API"]
        LV["Lever API"]
        TG["Telegram Bot API"]
    end

    subgraph App["Spring Boot app (one JVM)"]
        direction LR
        POLL["Poller<br/>PollService"]
        PUB["DiscoveryPublisher"]
        SCORE["Scorer<br/>ScorerListener"]
        NOTE["Notifier<br/>NotifierListener"]
        BOARD["JobBoard<br/>HTML writer"]
    end

    DB[("PostgreSQL<br/>jobs, job_scores,<br/>portal_health")]
    K1[["Kafka topic<br/>jobs.discovered"]]
    K2[["Kafka topic<br/>jobs.scored"]]
    DLT[["dead-letter topics<br/>*.dlt"]]
    OLL["Ollama on the Mac<br/>qwen3:4b"]
    JAE["Jaeger<br/>traces"]
    HTML["data/job-board.html"]

    WD --> POLL
    GH --> POLL
    LV --> POLL
    POLL -->|"save jobs"| DB
    PUB -->|"read unpublished"| DB
    PUB -->|"publish"| K1
    K1 --> SCORE
    SCORE -->|"HTTP"| OLL
    SCORE -->|"save score"| DB
    SCORE -->|"publish"| K2
    K2 --> NOTE
    NOTE -->|"claim, then send"| DB
    NOTE -->|"HTTPS"| TG
    DB -->|"view job_board"| BOARD --> HTML
    K1 -.->|"after 3 retries"| DLT
    K2 -.->|"after 3 retries"| DLT
    App -.->|"OTLP traces"| JAE
```

**Where each thing runs**

```mermaid
flowchart TB
    subgraph Mac["MacBook Air M1, 8 GB"]
        OLL["Ollama<br/>runs natively, uses the M1 GPU"]
        subgraph Docker["Docker (Compose or k3d)"]
            PG["Postgres 16<br/>256 MB limit"]
            KF["Kafka 3.9, KRaft<br/>768 MB limit"]
            JG["Jaeger<br/>256 MB limit"]
            APP["Job Watcher app<br/>512 MB limit in k8s"]
        end
    end
    APP --> PG
    APP --> KF
    APP --> JG
    APP -->|"localhost:11434"| OLL
```

Ollama runs **outside** Docker on purpose. Docker on a Mac runs in a Linux VM that cannot use the M1 GPU, so the model would be very slow there.

---

## 3. Life of one job

```mermaid
sequenceDiagram
    autonumber
    participant S as Job site API
    participant P as Poller
    participant DB as Postgres
    participant K as Kafka
    participant SC as Scorer
    participant L as Ollama LLM
    participant N as Notifier
    participant T as Telegram

    P->>S: GET or POST the job list
    S-->>P: JSON with jobs
    P->>P: Filter by title, location, age
    P->>DB: INSERT ON CONFLICT DO NOTHING (one transaction per portal)
    opt Workday only
        P->>S: GET job details (description)
        P->>DB: save description
    end
    P->>DB: find rows where published_at IS NULL
    P->>K: send JobDiscovered to jobs.discovered
    K-->>P: ack (acks=all)
    P->>DB: set published_at
    K->>SC: deliver message
    SC->>DB: score already saved?
    SC->>L: prompt = resume + job text, JSON schema
    L-->>SC: JSON score
    SC->>SC: validate the answer
    SC->>DB: save score and details (JSONB)
    SC->>K: send JobScored to jobs.scored
    K->>N: deliver message
    alt score is at least 70
        N->>DB: UPDATE notified_at WHERE notified_at IS NULL
        N->>T: POST sendMessage
    else score below 70
        N->>N: log only
    end
```

### The same flow as code

| Step | Class and method | What happens |
|---|---|---|
| 1 | `PollService.poll` | `@Scheduled`, runs at startup and then 1 hour after the last run ends |
| 2 | `JobSource.fetchAll` | `WorkdayClient`, `GreenhouseSource` or `LeverSource` returns a list of `JobPosting` |
| 3 | `JobFilter.passes`, `isFresh` | title, location and age checks |
| 4 | `JobRepository.insertIfNew` | insert, or skip if `(portal, external_id)` already exists |
| 5 | `PollService.fillMissingDescriptions` | Workday only: fetch the full text, slowly |
| 6 | `DiscoveryPublisher.publishPending` | send unpublished jobs to Kafka, then mark `published_at` |
| 7 | `ScorerListener.onDiscovered` | skip if scored, else call `OllamaJobScorer.score`, save, publish |
| 8 | `NotifierListener.onScored` | check threshold, claim the row, call `TelegramClient.send` |
| 9 | `JobBoard.refresh` | every 60 s, render `job_board` view to HTML |

### What counts as a "new" job (baseline logic)

```mermaid
flowchart TD
    A["Poll a portal"] --> B{"Any rows for this<br/>portal in the DB?"}
    B -- "no: first run" --> C["Old jobs: save as BASELINE<br/>no alerts"]
    B -- "no: first run" --> C2["Fresh matching jobs:<br/>save as NEW and score them"]
    B -- yes --> D{"Job already stored?"}
    D -- yes --> E["Ignore"]
    D -- no --> F["Save as NEW"]
    F --> G{"Passes filter and<br/>is fresh?"}
    G -- yes --> H["Candidate: wait for<br/>description, then publish"]
    G -- no --> I["Keep in DB only"]
```

Without the baseline step, the first run would treat hundreds of old jobs as new.

---

## 4. How it starts

```mermaid
flowchart TD
    A["docker compose up"] --> B["Postgres starts<br/>healthcheck: pg_isready"]
    A --> C["Kafka starts in KRaft mode<br/>healthcheck: broker-api-versions"]
    A --> D["Jaeger starts"]
    E["mvn spring-boot:run<br/>or the pod starts"] --> F["main calls SpringApplication.run"]
    F --> G["Component scan creates the beans<br/>and binds application.yml to JobWatchProperties"]
    G --> H["Flyway runs V1 to V7 on Postgres"]
    H --> I["KafkaAdmin creates the 4 topics if missing"]
    I --> J["OllamaJobScorer reads resume.md<br/>fails fast if it is missing"]
    J --> K["Kafka listeners start:<br/>scorer and notifier"]
    K --> L["Netty server opens port 8080<br/>for /actuator/health"]
    L --> M["Scheduler starts:<br/>PollService at once, JobBoard after 15 s"]
    B -.-> H
    C -.-> I
```

The app never ends by itself. The scheduler threads and Kafka consumers keep it alive until it gets a stop signal (`SIGTERM` from Docker or Kubernetes, or Ctrl+C), then Spring shuts down in order.

---

## 5. The main parts, one by one

### Sources (`source/`, `workday/`)
`JobSource` is an **interface** with `type()` and `fetchAll(portal)`. Three classes implement it. `PollService` only knows the interface, so adding a new job site means adding one class and no change in the poller (**Open/Closed principle**, **polymorphism**).

| Source | Style | Notes |
|---|---|---|
| `WorkdayClient` | POST, paginated, 20 per page | list has no description, so a second call per job fetches it (slowly, 8 s apart, because Workday returns HTTP 429 quickly) |
| `GreenhouseSource` | one GET | returns all jobs with full description |
| `LeverSource` | one GET | returns all jobs with full description |

Workday and the shared HTTP client use **retry with exponential backoff and jitter** on `429`, `5xx` and IO errors, and fail fast on other `4xx`.

### Filter (`filter/JobFilter`)
Excludes titles by whole word (`\bstaff\b`, so "Staffing" is not blocked wrongly), keeps only configured locations (also "3 Locations", which is checked later using the detail API), and drops jobs older than `max-age-days`.

### Poller (`service/PollService`)
Loops over portals. Each portal runs inside its own `try/catch` and has its own circuit breaker, so **one broken site does not stop the others**. The network fetch happens **outside** the database transaction; only the inserts are in a `TransactionTemplate`.

### Publisher (`service/DiscoveryPublisher`, `messaging/`)
Reads rows with `published_at IS NULL`, sends them to Kafka, waits for the broker's confirmation, then sets `published_at`. This is a small **transactional outbox**.

### Scorer (`scorer/`)
`JobScorer` is an interface. `OllamaJobScorer` implements it with **Spring AI** `ChatClient`. The reply is forced into the Java record `JobScore` using Ollama's **native structured output** (a JSON schema). The answer is validated before it is trusted.

### Notifier (`notifier/`)
Applies the score threshold, "claims" the row with `UPDATE ... WHERE notified_at IS NULL`, then calls Telegram. If sending fails, the transaction rolls back and Kafka retries.

### Circuit breaker (`resilience/PortalCircuitBreaker`)

```mermaid
stateDiagram-v2
    [*] --> CLOSED
    CLOSED --> OPEN: portal request fails
    OPEN --> HALF_OPEN: 1 hour has passed
    HALF_OPEN --> CLOSED: trial request works
    HALF_OPEN --> OPEN: trial request fails
```

State is stored in the `portal_health` table, so a restart does not forget that a portal just blocked us.

### Job board (`board/JobBoard`)
Every minute it reads the `job_board` database view and writes `data/job-board.html`. Titles are links to the apply page. All text is HTML-escaped.

---

## 6. Reliability: what happens when things fail

| Failure | What happens |
|---|---|
| A portal returns 429 or 5xx | up to 4 attempts (3 for Greenhouse and Lever) with backoff and jitter, then the breaker opens for 1 hour |
| A portal returns 404 or 403 | no retry (it would fail again), breaker opens |
| One portal throws | logged, other portals continue |
| App crashes after saving a job but before sending to Kafka | `published_at` is still `NULL`, so the next poll sends it |
| App crashes after sending but before marking | sent twice; consumers are **idempotent**, so this is safe |
| Kafka is down | send fails within about 8 s, `published_at` stays `NULL`, retried next hour |
| LLM times out or returns bad JSON | `ScoringException`, Kafka retries 1 s, 2 s, 4 s, then the message goes to `jobs.discovered.dlt` |
| LLM returns score outside 0 to 100 or no reason | rejected the same way |
| Job has no description after 1 day | scored on the title only, and the score is capped at 70 |
| Telegram is down | transaction rolls back, Kafka retries, then dead-letter |
| Message is the same twice | `job_scores.job_id` primary key and `ON CONFLICT DO NOTHING`; `notified_at` claim |

```mermaid
flowchart LR
    A["Message arrives"] --> B{"Handler works?"}
    B -- yes --> C["Offset committed"]
    B -- "bad JSON" --> F["Dead-letter topic at once"]
    B -- "other error" --> D["Wait 1 s, 2 s, 4 s<br/>and retry"]
    D -- "still failing" --> F
    D -- "works" --> C
```

---

## 7. Database

```mermaid
erDiagram
    jobs ||--o| job_scores : "has at most one"
    jobs {
        bigint id PK
        text portal "unique with external_id"
        text external_id
        text title
        text location
        text url
        boolean passed_filter
        text status "NEW or BASELINE"
        text description
        date posted_date
        timestamptz first_seen_at
        timestamptz published_at "NULL means not sent to Kafka yet"
    }
    job_scores {
        bigint job_id PK "also FK to jobs.id"
        int score "0 to 100"
        text reason
        jsonb details "skills, seniority fit"
        text model "for example qwen3:4b"
        timestamptz scored_at
        timestamptz notified_at "NULL means not notified yet"
    }
    portal_health {
        text portal PK
        int consecutive_failures
        timestamptz open_until "breaker is open until this time"
        text last_error
    }
```

Schema changes are versioned SQL files in `src/main/resources/db/migration` (`V1` to `V7`), applied by **Flyway** at startup. `job_board` is a **view** that joins both tables for the board page.

---

## 8. LLM scoring and how I measured it

The system prompt holds my resume (`resume.md`, git-ignored, never committed) and rules such as "asks for 6+ years means `TOO_SENIOR`, score below 25". The model is `qwen3:4b` with `temperature: 0` for repeatable output and thinking turned off for speed.

Because small models are not reliable, I treat the output as **untrusted input**:

- the answer must match a JSON schema (structured output into a Java `record`),
- code checks the range 0 to 100 and that the reason is not empty,
- long reasons are cut to 300 characters,
- if there is no job description, the score is capped at 70,
- there is a timeout on every call (connect 5 s, read 120 s).

**Evaluation.** I hand-labelled 30 real Bengaluru jobs (`src/test/resources/eval/labelled-jobs.json`) from the job title alone and compared them with the model. Run it with `mvn test -Deval=true -Dtest=ScorerEvalTest`. It writes `target/eval-report.md`.

| Measure (30 jobs, title only, `qwen3:4b`) | Result |
|---|---|
| Failed calls | 0 |
| Average time per job | 8.9 s |
| Mean absolute error vs my labels | 15.1 points |
| Agree on "apply or skip" at threshold 60 | 23 of 30 (77%) |
| Rank correlation (Spearman) | 0.72 |

This was measured with title-only prompts. With full descriptions the model has more to go on, but I have not labelled a second set yet. The model is useful for **ranking**, not for exact numbers.

---

## 9. Running on Docker Compose

**You need:** JDK 21, Maven, Docker Desktop, and [Ollama](https://ollama.com).

```bash
# 1. Pull the model once
ollama pull qwen3:4b

# 2. Create your files (both are git-ignored)
cp .env.example .env          # set POSTGRES_PASSWORD
# create resume.md in the project root with your resume as plain text

# 3. Start Postgres, Kafka and Jaeger
docker compose --env-file .env up -d --wait

# 4. Run the app
set -a; source .env; set +a
mvn spring-boot:run
```

Open:
- `data/job-board.html` in a browser (updates every minute),
- <http://localhost:16686> for Jaeger,
- <http://localhost:8080/actuator/health> for health.

**Telegram (optional).** Without it, matches are only logged. To turn it on: talk to `@BotFather` in Telegram, send `/newbot`, copy the token. Send any message to your bot, open `https://api.telegram.org/bot<TOKEN>/getUpdates` and copy the `chat.id`. Put both in `.env` as `TELEGRAM_BOT_TOKEN` and `TELEGRAM_CHAT_ID`.

**Useful checks**

```bash
# topics
docker compose exec kafka /opt/kafka/bin/kafka-topics.sh --bootstrap-server localhost:9092 --list
# what is in the database
docker compose exec postgres sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -c "select score, title, company from job_board order by score desc limit 10"'
# stop everything
docker compose down
```

| Setting | Where | Default |
|---|---|---|
| Portals, filters, poll interval | `src/main/resources/application.yml` | every 1 hour |
| Minimum score for Telegram | `NOTIFY_MIN_SCORE` | 70 |
| Ollama address | `OLLAMA_BASE_URL` | `http://localhost:11434` |
| Resume file | `RESUME_PATH` | `resume.md` |

Secrets come only from environment variables and `.env`. `.env` is in `.gitignore`.

---

## 10. Running on Kubernetes (k3d)

k3d runs a small Kubernetes cluster (k3s) inside Docker. **Stop the Compose stack first** to save RAM.

```mermaid
flowchart TB
    subgraph k3d["k3d cluster (inside Docker)"]
        subgraph Pods
            A["Deployment: jobwatch<br/>readiness + liveness probes"]
            P["StatefulSet: postgres<br/>PersistentVolumeClaim"]
            K["StatefulSet: kafka<br/>PersistentVolumeClaim"]
            J["Deployment: jaeger"]
        end
        CM["ConfigMap<br/>hosts and URLs"]
        SE["Secret<br/>passwords, Telegram, resume"]
        SV["Services<br/>postgres, kafka, jaeger, jobwatch"]
    end
    CM --> A
    SE --> A
    SE --> P
    A -->|"postgres:5432"| SV
    A -->|"kafka:9092"| SV
    SV --> P
    SV --> K
    A -->|"host.k3d.internal:11434"| O["Ollama on the Mac"]
```

```bash
# Build the image (multi-stage Dockerfile, arm64 on an M1)
docker build -t jobwatch:local .

# Create the cluster and load the image into it
k3d cluster create jobwatch
k3d image import jobwatch:local -c jobwatch

# Secrets: values from .env, and the resume as a file
kubectl create secret generic jobwatch-secret --from-env-file=.env
kubectl create secret generic jobwatch-resume --from-file=resume.md

# Deploy: infrastructure first, then the app
kubectl apply -f k8s/infra.yaml
kubectl apply -f k8s/app.yaml
kubectl get pods -w

# Look at things
kubectl logs deploy/jobwatch -f
kubectl port-forward svc/jaeger 16686:16686
```

**What is in the manifests**

| Object | Used for |
|---|---|
| `Deployment` (app, jaeger) | stateless pods; Kubernetes restarts them if they die |
| `StatefulSet` (postgres, kafka) | pods with stable names and their own disk (`volumeClaimTemplates`) |
| `Service` | a stable DNS name (`postgres`, `kafka`) in front of changing pod IPs |
| `ConfigMap` | non-secret settings (hosts, URLs) |
| `Secret` | passwords, Telegram token, `resume.md` (mounted as a file) |
| `resources.limits.memory` | keeps the whole stack inside 8 GB |
| `startupProbe`, `livenessProbe`, `readinessProbe` | Spring Boot Actuator endpoints `/actuator/health/liveness` and `/readiness` |

**Dockerfile.** Stage 1 builds the jar with Maven and caches dependencies in their own layer. Stage 2 copies only the jar onto a small JRE image and runs as a **non-root user** with `-XX:MaxRAMPercentage=60`, so the JVM heap respects the container limit.

---

## 11. Tracing with Jaeger

Spring Boot with Micrometer Tracing and OpenTelemetry creates a **span** for each Kafka send and each listener call. The **trace id** travels in a Kafka message header, so one job shows up as one trace across the publisher, the scorer and the notifier. Spans are exported over **OTLP/HTTP** to Jaeger on port 4318. Sampling is 100% because traffic is tiny.

```mermaid
flowchart LR
    A["send to jobs.discovered<br/>span 1"] -->|"trace id in header"| B["scorer listener<br/>span 2"]
    B --> C["send to jobs.scored<br/>span 3"]
    C -->|"trace id in header"| D["notifier listener<br/>span 4"]
```

Open <http://localhost:16686>, pick service `jobwatch`, and find a trace to see where the time goes (almost all of it is the LLM call).

---

## 12. Tests and CI

About 60 tests, run with `mvn verify` (Docker must be running).

| Kind | Examples |
|---|---|
| Unit tests | `JobFilterTest`, `PortalCircuitBreakerTest` (fake `Clock`), `OllamaJobScorerTest`, source parsers |
| Integration tests with **Testcontainers** | `JobRepositoryTest` and `PipelineTest` run against real Postgres and Kafka containers |
| HTTP behaviour | `WorkdayClientTest` checks retries and paging against a local fake server |
| LLM evaluation (opt-in) | `ScorerEvalTest`, needs Ollama, skipped by default |

**GitHub Actions** (`.github/workflows`):

```mermaid
flowchart LR
    PR["Pull request or push to main"] --> L["actionlint<br/>check workflow files"]
    PR --> B["mvn verify<br/>build and tests"]
    PR --> C["CodeQL<br/>code security scan"]
    PR --> D["Dependency review<br/>fail on high severity"]
    PR --> S["Gitleaks<br/>secret scan"]
    W["Every Monday"] --> V["Warn about newer versions<br/>never fails the build"]
```

---

## 13. Why I chose these tools

| I used | Instead of | Reason |
|---|---|---|
| Kafka | calling methods directly, or a DB table as a queue | the LLM is slow (about 9 s) and the portals are rate-limited; a queue lets each stage fail and retry on its own. Honest note: for this size a DB queue would also work. Kafka is here to learn and show the pattern. |
| KRaft mode | ZooKeeper | one process instead of two, less memory |
| Postgres | SQLite | real server, concurrent writers, `JSONB` for LLM output |
| Flyway | Hibernate `ddl-auto` | schema changes are explicit, ordered, reviewable |
| `JdbcClient` | JPA/Hibernate | few queries, and `ON CONFLICT` is plain SQL |
| Ollama + `qwen3:4b` | OpenAI or another paid API | zero cost, resume stays on my machine, fits in 8 GB |
| Spring AI | raw HTTP to Ollama | structured output into a Java record, easy to change model |
| `JobSource` interface | one big class with if/else | add Greenhouse and Lever without touching the poller |
| Circuit breaker in Postgres | in-memory breaker | survives restarts |
| Testcontainers | H2 | tests use the same database engine as production |
| k3d | minikube, cloud | light, runs in Docker, free |
| One app, three parts | three microservices | simpler to run and debug; the Kafka topics keep the boundaries clean if I split later |

---

## 14. Known limits

I know these and would fix them next:

1. **Nothing reads the dead-letter topics.** Failed jobs need a manual replay.
2. **Only one app instance is safe.** Two instances would both poll. Fix: a lock (for example `SELECT ... FOR UPDATE SKIP LOCKED` or ShedLock).
3. **One Kafka broker, one partition per topic.** No replication and no parallel scoring.
4. **The notifier is at-least-once.** If the app crashes after Telegram accepts the message but before the database commit, I could get one duplicate alert.
5. **Retries block the partition** while they wait (1 s, 2 s, 4 s).
6. **The LLM is small.** 77% apply/skip agreement means it helps me rank, but I still read the descriptions.
7. **Adding a new search text to an existing Workday portal** makes its matches look new, so there can be a burst of alerts.
8. **The readiness probe does not check Postgres or Kafka**, only that the app is up.
9. **JSON strings on Kafka, no schema registry.** Fine for one app, not for many teams.

---

## 15. Project layout

```
src/main/java/com/example/jobwatch/
  JobWatchApplication.java      entry point
  config/        JobWatchProperties (application.yml -> record)
  source/        JobSource interface, Greenhouse, Lever, shared HTTP client
  workday/       WorkdayClient
  filter/        JobFilter
  service/       PollService, DiscoveryPublisher
  messaging/     Kafka config, topics, event records, publisher
  scorer/        JobScorer, OllamaJobScorer, JobScore, ScorerListener
  notifier/      NotifierListener, TelegramClient
  persistence/   JobRepository, ScoreRepository
  resilience/    PortalCircuitBreaker
  board/         JobBoard
src/main/resources/
  application.yml
  db/migration/  V1 to V7 Flyway SQL
src/test/        unit, integration, eval tests
k8s/             app.yaml, infra.yaml
compose.yaml     Postgres, Kafka, Jaeger
Dockerfile       multi-stage, arm64
.github/         CI workflows
```
