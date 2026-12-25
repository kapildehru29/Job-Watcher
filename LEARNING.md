# Job Watcher: how it works and why

Covers Milestone 1 and Phases 1 and 2. LLM scoring, Telegram, Kubernetes and tracing are **not built yet**, so do not claim them in an interview.

## 1. The project in 30 seconds

> "It watches company career sites for new jobs that match my filters. A scheduled poller reads each Workday API, stores jobs in Postgres, and publishes new matches to Kafka. A scorer consumes them and publishes a result, and a notifier consumes that. Failed messages are retried and then dead-lettered. Scoring is a stub today; the next step is a local LLM."

It is one Spring Boot application with three components that talk through Kafka. It is **not** microservices.

## 2. Architecture

```mermaid
flowchart LR
    W[("Workday career sites")] -->|HTTP POST, JSON| P[Poller]
    P -->|insert| DB[(Postgres)]
    P -->|publish| T1[["jobs.discovered"]]
    T1 --> S[Scorer: stub score 50]
    S -->|save score| DB
    S -->|publish| T2[["jobs.scored"]]
    T2 --> N[Notifier: writes a log line]
    N -->|mark notified| DB
    T1 -. after 3 retries .-> D1[["jobs.discovered.dlt"]]
    T2 -. after 3 retries .-> D2[["jobs.scored.dlt"]]
```

## 3. Data flow: the life of one job

```mermaid
sequenceDiagram
    participant W as Workday
    participant P as Poller
    participant DB as Postgres
    participant K as Kafka
    participant S as Scorer
    participant N as Notifier

    P->>W: POST /wday/cxs/.../jobs (20 per page)
    W-->>P: JSON list of jobs
    P->>DB: INSERT ... ON CONFLICT DO NOTHING (one transaction per portal)
    P->>DB: find NEW, passed filter, not yet published
    P->>K: send to jobs.discovered
    K-->>P: confirmed
    P->>DB: set published_at
    K->>S: deliver message
    S->>DB: save score (ignored if it exists)
    S->>K: send to jobs.scored
    K->>N: deliver message
    N->>DB: set notified_at where it is still NULL
    N->>N: log "NOTIFY ..."
```

### The same flow as code

| Step | Class and method | What happens |
|---|---|---|
| 1 | `PollService.poll` | Runs at startup, then 1 hour after the previous run ends. One failing portal does not stop the others. |
| 2 | `WorkdayClient.fetchAll` | Pages through results, retries 429, 5xx and network errors, removes duplicates. |
| 3 | `JobFilter.passes` | Drops unwanted titles and locations. |
| 4 | `JobRepository.insertIfNew` | Stores the job. Returns false if it was already there. |
| 5 | `DiscoveryPublisher.publishPending` | Sends unpublished candidates, then sets `published_at`. |
| 6 | `ScorerListener.onDiscovered` | Saves a score, publishes `JobScored`. |
| 7 | `NotifierListener.onScored` | Claims the notification, logs it. |

### First run (baseline)

The first time a portal is polled, every existing job is stored as `BASELINE` and nothing is sent. Otherwise you would get hundreds of alerts for old jobs.

```mermaid
flowchart TD
    A[Poll a portal] --> B{Any rows for this portal?}
    B -- no --> C[Save all as BASELINE, no alerts]
    B -- yes --> D{Job already stored?}
    D -- yes --> E[Ignore]
    D -- no --> F[Save as NEW]
    F --> G{Passes filter?}
    G -- yes --> H[Publish to Kafka]
    G -- no --> I[Keep in DB only]
```

## 4. Database

```mermaid
erDiagram
    jobs ||--o| job_scores : "has at most one"
    jobs {
        bigint id PK
        text portal "unique together with external_id"
        text external_id
        text title
        boolean passed_filter
        text status "NEW or BASELINE"
        timestamptz published_at "NULL = not yet sent to Kafka"
    }
    job_scores {
        bigint job_id PK "also a foreign key"
        int score "0 to 100"
        text reason
        timestamptz notified_at "NULL = not yet notified"
    }
```

## 5. What was done, and why

| Stage | What | Why |
|---|---|---|
| Milestone 1 | Poller, filter, SQLite | Get something useful working first |
| Phase 1 | Postgres, Flyway, Docker Compose, tests | A real database server and versioned schema |
| Phase 2 | Kafka, scorer and notifier stubs, retries, dead-letter topics | Separate slow or unreliable steps from polling |
| Portals | Seven more Workday companies | More coverage |
| Fix | Each portal is saved in one transaction | A crash during a first run could cause a flood of false alerts |
| Tests | `WorkdayClient` and `PollService` | Retry, paging and baseline logic were untested |

## 6. The problems worth talking about

These are the best interview material, because each is a real failure and its fix.

### 6.1 Saving and publishing cannot be one step (dual write)
If the app saved a job and then crashed before sending it to Kafka, the job would never be sent, because the next poll sees it as already stored.

**Fix:** `published_at` stays `NULL` until Kafka confirms. Every poll re-sends the `NULL` ones. This is a simple form of the **transactional outbox** pattern.

**Cost:** a crash after sending but before setting `published_at` sends the message twice. That is why consumers must be idempotent.

### 6.2 Messages can arrive twice (at-least-once)
- Scorer: `job_scores.job_id` is the primary key, and the insert uses `ON CONFLICT DO NOTHING`. It still publishes again, in case the first attempt failed after saving.
- Notifier: `UPDATE ... WHERE notified_at IS NULL` changes one row for the first caller only.

**Honest limit:** this is not exactly-once. When the notifier calls Telegram, a crash after sending but before the commit would send it again.

### 6.3 A message that keeps failing
```mermaid
flowchart LR
    A[Message] --> B{Processed?}
    B -- yes --> C[Done, offset committed]
    B -- bad JSON --> F[Dead-letter topic at once]
    B -- other error --> D[Wait 1s, 2s, 4s and retry]
    D -->|still failing| F
```
Without this, one bad message could block everything behind it in the partition.

### 6.4 A half-saved first run
"First run" means "no rows for this portal". A crash halfway left some rows, so the remaining old jobs looked new.

**Fix:** `TransactionTemplate` around the inserts. The HTTP fetch is outside it, so no database connection is held during slow requests.

**Why not `@Transactional`?** It works through a Spring proxy, so a call from one method to another in the same class skips it.

## 7. Why this tool and not the alternative

| Chosen | Alternative | Why this one | When the alternative is better |
|---|---|---|---|
| Kafka | RabbitMQ | Keeps messages after they are read, so they can be replayed; common in Java jobs; I wanted to learn it | Task queues with complex routing or per-message delays |
| Kafka | Plain method calls or a DB table queue | Retries and failures are isolated per step | **At this project's size, this is the better engineering choice.** Say so: Kafka is here to learn the pattern |
| KRaft | ZooKeeper | One process instead of two, less memory; ZooKeeper is removed in Kafka 4 | Only for old clusters |
| Postgres | SQLite | A real server that handles concurrent writers; has `JSONB` for LLM results later | A single-process local tool |
| Postgres | MySQL | `JSONB` with indexing; I wanted to learn it | A team that already runs MySQL |
| Flyway | Liquibase | Plain SQL files, very little to learn | Several database vendors, or rollback support |
| Flyway | Hibernate `ddl-auto` | Schema changes are explicit, ordered and reviewable | Throwaway prototypes |
| `JdbcClient` | JPA/Hibernate | Few queries, and `ON CONFLICT` is plain SQL | Rich domain models with many relations |
| Docker Compose | Installing Postgres and Kafka | One file, repeatable, memory limits | Almost never for local work |
| Testcontainers | H2 in memory | Tests run against real Postgres; H2 does not behave the same | Very fast tests with only standard SQL |
| `java.net.http` | `RestClient`, `WebClient` | Built into the JDK, and the retry logic is visible | `RestClient` in most Spring apps; `WebClient` for reactive code |
| `@Scheduled` | Quartz or cron | One instance, one simple timer | Several instances (they would all poll) or stored schedules |
| JSON strings | Avro with Schema Registry | No extra service | Many teams sharing topics, where schemas must be enforced |

## 8. Interview questions and answers

**What is a topic, a partition and a consumer group?**
A topic is a named log of messages. It is split into partitions, and order is guaranteed only inside one. A consumer group shares the partitions among its members and remembers its position (offset). This project uses one partition per topic and two groups, `scorer` and `notifier`.

**How would you scale the scorer?**
Add partitions to `jobs.discovered` and raise the listener concurrency. Consumers beyond the number of partitions sit idle.

**What does `acks=all` mean?**
The producer is told "done" only after all in-sync replicas have the message. With one broker that is one copy, so it does not protect against losing that disk.

**What if Kafka is down?**
The send fails, `published_at` stays `NULL`, and the next poll tries again. (Try it before the interview: run `docker compose stop kafka` while the app runs, then `docker compose start kafka`. You only see it when there is a new job waiting to be sent.)

**What if Postgres is down?**
A poll fails and is retried next time. A consumer retries for about 7 seconds and then dead-letters the message.

**Why is the message key the job id?**
Messages with the same key go to the same partition, so they stay in order.

**Why exponential backoff with jitter?**
Waiting longer each time gives the server room to recover. Jitter (a random extra delay) stops many clients retrying at the same moment. The Workday client uses both; the Kafka retries use backoff only.

**Why not retry a 404?**
The same request will fail again. Only 429, 5xx and network errors are likely to be temporary.

## 9. Known limitations (say these before they are asked)

1. Nothing reads the dead-letter topics, so those jobs need a manual replay.
2. Consumer retries block the partition while they wait.
3. Adding a new search text to an existing portal makes all its matches look new, causing a burst of alerts.
4. Only one app instance is safe, because every instance would poll.
5. One Kafka broker means no replication.
6. The score is a stub.

## 10. Try it yourself

```bash
docker compose up -d --wait
set -a; . ./.env; set +a
mvn spring-boot:run
```

In a second terminal:

```bash
# list topics
docker compose exec kafka /opt/kafka/bin/kafka-topics.sh --bootstrap-server localhost:9092 --list
# read what was published
docker compose exec kafka /opt/kafka/bin/kafka-console-consumer.sh --bootstrap-server localhost:9092 --topic jobs.discovered --from-beginning
# look at the database
docker compose exec postgres sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -c "select portal, status, count(*) from jobs group by 1,2"'
```

Run the tests with `mvn verify` (Docker must be running).

### Reading order for the code
`PollService` → `WorkdayClient` → `JobRepository` → `DiscoveryPublisher` → `KafkaConfig` → `ScorerListener` → `NotifierListener` → `PipelineTest`

---

## System design concepts in this project (interview cheat sheet)

Each one: what it is, where it is in the code, and a one-line answer you can say out loud.

1. **Circuit breaker** — `resilience/PortalCircuitBreaker`.
   States: CLOSED (normal), OPEN (portal failed: no requests for 1 hour), HALF-OPEN (hour is up: one trial
   request; success closes it, failure re-opens it). Why: retrying a portal that is blocking us (Cloudflare
   challenge, HTTP 429) makes it worse and wastes time. The state is stored in Postgres (`portal_health`), so a
   restart does not forget it. *"Retries handle a blip; a circuit breaker handles an outage. It stops us
   hammering a dependency that is already unhealthy and gives it time to recover."*

2. **Retry with exponential backoff and jitter** — `WorkdayClient.send`.
   1s, 2s, 4s plus random jitter, only for 429/5xx/IO errors; other 4xx fail fast. Jitter stops many clients
   retrying at the same moment. Retries and the breaker work together: retries inside a request, breaker across polls.

3. **Bulkhead / failure isolation** — `PollService.poll`, one portal per try/catch and one breaker per portal.
   One broken portal cannot stop the others.

4. **Idempotency + at-least-once delivery** — `ON CONFLICT DO NOTHING` on `(portal, external_id)` and on
   `job_scores.job_id`; the scorer skips jobs it has already scored. Kafka may deliver a message twice, so
   consumers must be safe to run twice. *"Exactly-once is mostly at-least-once plus idempotent consumers."*

5. **Transactional outbox idea** — `jobs.published_at` + `DiscoveryPublisher`.
   The job row is saved first, then published to Kafka, then marked published. If Kafka is down the job is not
   lost, it is sent on the next poll. This avoids the dual-write problem (DB and Kafka cannot be in one transaction).

6. **Dead-letter queue** — `KafkaConfig`: retries after 1s, 2s, 4s, then `jobs.discovered.dlt`.
   A poison message cannot block the topic forever, and nothing is silently dropped.

7. **Decoupling with a message queue** — poller, scorer and notifier talk only through Kafka topics.
   The LLM is slow (about 15 seconds per job) and the portals are rate-limited; the queue absorbs the mismatch
   (backpressure) and lets each stage fail and restart on its own.

8. **Rate limiting / being a polite client** — `request-delay-ms`, a descriptive User-Agent, only fetching
   descriptions for new, fresh, matching jobs (filter early, expensive work last).

9. **Timeouts everywhere** — HTTP connect/read timeouts, Ollama read timeout, Kafka producer timeouts.
   A call without a timeout can hang a thread forever.

10. **Graceful degradation** — if a description cannot be fetched the job waits, and after a day it is scored on
    its title alone instead of never. A bad LLM answer is rejected and retried, then dead-lettered.

11. **Treat LLM output as untrusted input** — `OllamaJobScorer.validate`: range checks, required fields,
    structured output constrained by a JSON schema. Evaluate it with labelled data (`ScorerEvalTest`).

12. **Data model choices** — Postgres for the relational parts, JSONB for the flexible LLM answer, a view
    (`job_board`) as the read model, Flyway for versioned schema changes.
