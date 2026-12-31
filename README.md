# InsightFeed

[![CI](https://github.com/yumuhunzhu03/insightfeed/actions/workflows/ci.yml/badge.svg)](https://github.com/yumuhunzhu03/insightfeed/actions/workflows/ci.yml)
![Java](https://img.shields.io/badge/Java-21-orange)
![Spring Boot](https://img.shields.io/badge/Spring%20Boot-4.1-brightgreen)
![License](https://img.shields.io/badge/License-MIT-blue)

An AI-powered news aggregation backend built with Java and Spring Boot that fetches RSS feeds, deduplicates articles, and generates LLM summaries with tags.

> **Status:** RSS fetching, LLM summarization and the daily digest are implemented — sources can be polled hourly (opt-in) or on demand, entries are parsed with ROME and deduplicated by canonical URL identity and historical content hash, and new articles can be enriched with an English LLM summary + 3 tags after explicitly enabling LLM calls (see [LLM Summaries](#llm-summaries)). Without a key the app runs as before, showing content excerpts.

## Motivation

Keeping up with technical news means checking dozens of sources every day. InsightFeed pulls them into one place, removes duplicates, and uses a large language model to turn long articles into one-line summaries with tags, so a daily digest takes minutes instead of an hour.

## Features

- [x] Feed source management (create / list / update / delete, with validation and duplicate-URL protection)
- [x] Article read API with pagination, keyword search, and tag filtering
- [x] OpenAPI / Swagger UI documentation
- [x] Docker Compose one-command startup (app + MySQL)
- [x] Dev profile on in-memory H2 — run locally with no database setup
- [x] Scheduled RSS fetching with deduplication (URL + content hash), plus manual fetch triggers
- [x] LLM-generated summaries and tags (DeepSeek / OpenAI-compatible API, batch-limited, optional)
- [x] Daily digest endpoint (top articles, tag frequencies, per-source counts)
- [x] Minimal web page for browsing articles (search, tag filter, pagination, fetch trigger)
- [x] SSRF-hardened fetching (public-address-only hosts, per-redirect re-validation, streaming size cap)
- [x] UTC instant timestamps, Flyway-managed schema (Hibernate validates only), Actuator health/info endpoints
- [x] Tags in a real `article_tag` table (exact indexed tag filtering) and LLM enrichment observability (status, attempts, token usage, stats endpoint)

## Architecture

```mermaid
flowchart LR
    subgraph Sources["RSS Sources"]
        RSS["News / blog feeds"]
    end
    subgraph App["InsightFeed (Spring Boot)"]
        Fetch["Fetch service<br/>(optional schedule + manual trigger)"]
        API["REST API<br/>/api/sources · /api/articles · /api/digest"]
        Summary["LLM summary service<br/>(optional queue + manual)"]
    end
    DB[("MySQL")]
    LLM["DeepSeek API"]
    Client["Web page / Swagger UI"]

    RSS --> Fetch
    Fetch --> DB
    Summary --> LLM
    Summary --> DB
    API --> DB
    Client --> API
```

V11 stores a canonical URL digest and a source display-name snapshot on each article.
Source edits change the current feed name. Article detail and search read the snapshot.
The documentation shell loads the protected specification using a page-only bearer token.

## Tech Stack

- **Java 21** + **Spring Boot 4.1.4** (Web, Data JPA, Validation, Actuator)
- **MySQL 8** in production, **H2** for dev profile and tests; schema managed by **Flyway** migrations
- **ROME** for RSS parsing
- **springdoc-openapi** for API documentation
- **Docker / Docker Compose** for deployment
- **JUnit 5 + MockMvc** for tests, **GitHub Actions** for CI

## Quick Start

### Option 1: Docker Compose (app + MySQL)

**Prepare the signed vendor RPMs first:** see [the fail-closed MySQL image build](deploy/mysql/README.md). The build and MySQL healthcheck refuse missing/unpatched required packages. Vendor binaries are deliberately not stored in Git; obtain and verify the pinned files for your target architecture.

```bash
python3 scripts/init-env.py
docker compose up --build
```

Then open http://localhost:8080/ for public reading. Administrative APIs require the random token from your local .env (Authorization: Bearer, never a URL parameter). The frontend asks for the token when you click Fetch latest; it is not persisted. Open the API docs link at `/api-docs.html` and enter the administrator token into its masked, memory-only form; the static shell may load publicly, but the OpenAPI specification and management operations are protected. MySQL is not published to the host; the web port is loopback-only. The database network is internal and both runtime containers drop capabilities and prevent privilege escalation.

### Option 2: Local dev (H2, no MySQL needed)

Requires JDK 21 and Maven.

```bash
mvn spring-boot:run -Dspring-boot.run.profiles=dev
```

The dev profile uses an in-memory H2 database and seeds a few default RSS sources. Article page: http://localhost:8080/ · Admin APIs and the OpenAPI specification require an explicit admin token; the H2 browser console is disabled. Do not expose the development profile.

### Run tests

```bash
mvn test
```

## Web UI

A minimal article browsing page is served at http://localhost:8080/ — plain HTML/CSS/vanilla JS from `src/main/resources/static/`, no build step and no external dependencies, so it works offline against the app's own API.

- Article cards with source, date, AI summary (or content excerpt when no summary yet), and clickable tag chips
- Keyword search, tag filtering, and pagination
- **Daily digest** tab: today's top articles, top tags (click to filter) and per-source counts
- **Fetch latest** button that triggers `POST /api/sources/fetch-all` and reports new, duplicate, invalid, deferred and failed counts
- Feed content is treated as untrusted: rendered via `textContent` only, and links are restricted to http/https

<!-- Screenshot placeholder: add docs/screenshot.png of the article page here. -->

### Collection and recovery boundaries

Per run, fetch-all selects at most 20 enabled sources without an active lease. `X-InsightFeed-Remaining-Sources` counts enabled sources minus actual attempted sources at the start-of-run snapshot (including actively leased and deferred sources). Each result distinguishes `COMPLETED`, `PARTIAL`, `FAILED` and `DEFERRED`. A 120-second cooperative budget stops starting downloads and entry operations; the current parse/DB operation may finish afterward, not a hard real-time SLA. Each feed processes at most 500 entries in a cyclic cursor window; the cursor advances only over processed entries. A changing feed is a snapshot, not a delivery guarantee. `skippedCount` remains the sum of duplicate/invalid/deferred counts for compatibility; duplicates, invalid entries, deferred entries and failed writes are now separate fields. Sources with article history keep their URL; rename or re-enable the existing source by ID, with the collected display name snapshotted on each article; archive and create a different URL to change feed identity. Active fetches block edits and stale leases cannot insert under a changed revision. Exact URL paths and query case are significant. Equal text from different URLs is intentionally not sufficient to discard independently published entries.

Administrator-only `GET /api/articles/summary-recovery?afterId=0` lists up to 100 exhausted/uncertain jobs (no article content or keys). `POST /api/articles/{id}/summary-recovery` with JSON `{"acknowledgePotentialDuplicateCharge":true}` requeues a blocked article, records an audit event, and does **not** call the model or refund the existing reserved budget. Inspect usage before explicitly authorizing this operation. Future calls still require normal LLM switches and budget.

## Daily Digest

`GET /api/digest/daily` returns one day's reading in a single response: the day's total article count, the top articles, tag frequencies and a per-source breakdown. The web page's **Daily digest** tab renders the same data.

- `date` (optional, `YYYY-MM-DD`) defaults to today; `limit` (optional, default 10, capped at 50) sizes the top list. Tag/source aggregation always covers the whole day, not just the top list.
- **Day boundaries** follow the configured digest timezone (`DIGEST_TIMEZONE`, default `Asia/Shanghai`): an article belongs to the date it was published in that timezone, `[date 00:00, next day 00:00)`. Articles with no publish date fall back to their fetch time.
- **Ranking:** articles with an AI summary first (fastest to scan), then most recently published.
- An empty day is a normal `200` with zero counts and empty lists; a malformed date is a `400`.

```bash
curl "http://localhost:8080/api/digest/daily?date=2026-12-27&limit=10"
# {
#   "date": "2026-12-27",
#   "totalCount": 42,
#   "articles": [ { "id": 7, "sourceName": "Hacker News", "title": "...",
#                   "url": "https://...", "aiSummary": "...",
#                   "excerpt": "...", "tags": ["ai", "agents"],
#                   "publishedAt": "2026-12-27T04:00:00Z",
                     "fetchedAt": "2026-12-27T04:05:00Z" } ],
#   "topTags": [ { "tag": "ai", "count": 12 }, { "tag": "java", "count": 5 } ],
#   "sources": [ { "sourceName": "Hacker News", "count": 30 },
#                { "sourceName": "BBC Technology", "count": 12 } ]
# }
```

## LLM Summaries

When an API key is configured and both LLM_ENABLED and LLM_AUTO_ENRICH are explicitly enabled, newly fetched articles are automatically enriched with a 1-2 sentence English summary and exactly 3 lowercase tags, generated by an OpenAI-compatible chat-completions API (DeepSeek by default). The model must reply with strict JSON (`{"summary": "...", "tags": ["...", "...", "..."]}`); responses are parsed defensively (code fences tolerated, fields validated and length-capped) and stored on the article, so the web page and tag filter pick them up immediately.

Enable it locally:

```bash
export LLM_ENABLED=true
# Load LLM_API_KEY and INSIGHTFEED_ADMIN_TOKEN from a private local environment, not Git.
mvn spring-boot:run -Dspring-boot.run.profiles=dev
curl -H "Authorization: Bearer $INSIGHTFEED_ADMIN_TOKEN" -X POST http://localhost:8080/api/sources/fetch-all
curl -H "Authorization: Bearer $INSIGHTFEED_ADMIN_TOKEN" -X POST http://localhost:8080/api/articles/enrich
# {"attempted":12,"succeeded":12,"failed":0,"skipped":0,"disabled":false}
```

With Docker Compose, put the key in a local `.env` file instead (see `.env.example`; `.env` is gitignored).

Cost controls: LLM is disabled by default. Every actual HTTP attempt (including retries) reserves a request and conservative token capacity in the database before transmission. Configure LLM_DAILY_MAX_REQUESTS and LLM_DAILY_MAX_RESERVED_TOKENS (UTC day), LLM_MAX_CONCURRENT (per process), LLM_BATCH_LIMIT and LLM_MAX_OUTPUT_TOKENS. A zero daily cap stops paid traffic even with a configured key. Reservations are deliberately not refunded when usage is unknown; provider-reported tokens are recorded separately. This is a bounded request/token budget, not an exact currency or provider invoice guarantee. Atomic article leases and optimistic versions stop concurrent duplicate summarization; failed articles back off and stop automatically after three attempts. An admin may explicitly disable LLM immediately through configuration/restart.


Only explicit HTTP 429 and connection-establishment failures are retried up to `LLM_MAX_RETRIES` times (default 2), with backoff/jitter and bounded Retry-After. Ambiguous transport errors, read timeouts, interruption, HTTP 5xx, oversized responses and unusable HTTP 200 replies park the article as UNCERTAIN, retain budget and require explicit recovery before another attempt. The durable claim is revalidated before each paid reservation.

**Backlog processing (opt-in).** Set `LLM_QUEUE_ENABLED=true` and keep `LLM_ENABLED=true` with a configured key to process old eligible articles at a fixed delay (`LLM_QUEUE_DELAY_MS=60000`). The queue remains disabled by default. It shares the existing daily request/token reservations and per-article claims; enabling it may incur provider charges. The LLM endpoint must use HTTPS, with no embedded credentials, query or fragment; the only HTTP exception is explicit loopback with no configured key (summarization is still disabled without a key). All successful and error response bodies are limited to 256 KiB and share an overall per-request deadline.

**Enrichment observability.** Every enrichment call records its outcome on the article: `summary_status` (`PENDING` / `SUCCEEDED` / `FAILED` / `EXHAUSTED` / `UNCERTAIN`), `summary_attempts` (one per enrich call for that article — HTTP retries inside a call do not count), the last sanitized error message (never the API key or provider body), the model, the prompt version (`v1`; bumped whenever the prompt wording changes), provider-reported prompt/completion token usage when available, and `summarized_at`. A failed article is delayed by retry backoff and becomes EXHAUSTED after the attempt limit. Expired/uncertain claims are not automatically retried (an earlier provider attempt might have been charged); the disabled/no-key path never marks failures. Aggregates are exposed at `GET /api/articles/enrichment-stats` (counts by status, attempt/token totals, last summarized time; per-article errors are never returned). Tags are stored in the `article_tag` table, so `?tag=ai` matches the whole tag exactly instead of substring-matching tags like `said` or `available`.

## Security & Reliability

Feed URLs are user-supplied, so fetching is treated as an SSRF surface:

- Only `http`/`https` URLs without embedded credentials are accepted; this is checked when a source is created/updated and again at fetch time.
- At fetch time the hostname is resolved and **every** resolved address must be a public unicast address — loopback, private, link-local (including the cloud metadata address `169.254.169.254`), CGNAT, multicast and reserved ranges are all rejected, for IPv4 and IPv6.
- Redirects are followed manually (max `FETCH_MAX_REDIRECTS`, default 3) and each redirect target goes through the same validation, so a public feed cannot bounce the fetcher to an internal address.
- Feed bodies are streamed and aborted as soon as they exceed `FETCH_MAX_FEED_BYTES` (default 5 MB); an oversized body is never fully buffered first.
- `FETCH_ALLOW_PRIVATE_ADDRESSES=true` disables the address checks for local development against a local feed. **Never enable it on a public deployment.**
- Production requests use a dedicated HTTP transport pinned to the validated DNS addresses while preserving the URI host and TLS verification. The entire redirect chain has a download deadline; DNS workers, body size, number of sources/entries and concurrent fetches are bounded. Configure FETCH_ALLOWED_HOSTS with exact permitted names (including redirect hosts); production hosts should additionally enforce outbound network/firewall restrictions.

Reliability: one failing source never blocks the others, committed article counts survive later entry failures, optional post-fetch LLM enrichment is asynchronously dispatched to a one-worker/one-waiting-batch queue and never delays a fetch response; full queue leaves durable pending articles for an opted-in backlog or manual trigger, and paged endpoints cap `size` at 100.

## Time, Schema & Operations

**Timestamps are UTC instants.** `publishedAt`/`fetchedAt` are stored as
absolute instants and serialized in ISO-8601 with a `Z` suffix
(e.g. `2026-12-27T04:00:00Z`) — a breaking change from the earlier
server-local wall-clock format without a zone. Timezones only matter at
the edges: RSS parsing resolves the feed's zone into an instant, the
daily digest cuts days in `DIGEST_TIMEZONE`, and the web page renders
instants in the viewer's local timezone.

**Schema is owned by Flyway; Hibernate only validates**
(`ddl-auto: validate`). Migrations live in
`src/main/resources/db/migration/mysql` (production) and
`src/main/resources/db/migration/h2` (dev/test), because the two
databases spell identity/boolean/timestamp-with-time-zone types
differently. V1 is the baseline schema (including indexes on
`source_id`, `published_at`, `fetched_at`); V2 switches article
timestamps to UTC-instant semantics; V3 moves tags from the
comma-separated `article.tags` column into the `article_tag` table
(splitting/trimming/lowercasing/deduplicating existing values, then
dropping the column); V4 adds the enrichment observability columns
and backfills `summary_status=SUCCEEDED` for articles that already
have a summary (their token usage / summarized-at were never
recorded and stay `NULL`). V5 adds row versions, summary leases/backoff, persistent daily budgets and an actual-request ledger. V6 adds source fetch leases and fair bounded fetch scheduling. V7 fixes MySQL URL uniqueness with a generated SHA-256 identity and adds missing time indexes. V8 adds summary recovery/audit and request-to-claim correlation; V9 supports indexed URL lookup in both engines; V10 adds source revisions, fetch cursors and claim-expiry indexing. V11 preflights historical canonical identities in Java, rejects conflicts by row ID before DDL, then backfills a title-independent unique URL digest and source-name snapshot (historical name is the name available at migration, not reconstructed). Stop all old application writers before migration; on conflicts, reconcile a restored backup explicitly. Existing article hashes are retained; new hashes are domain-separated, with guarded matching against historical hashes. A fresh-only B1 migration avoids the original 1024-character UTF-8 index-length bug without changing V1 history. Existing duplicate URLs must be reconciled before upgrading; no rows are silently deleted.

**Upgrading an existing database** (created before Flyway by Hibernate
`ddl-auto: update`): just start the new version.
`baseline-on-migrate` baselines the existing schema at V1 and V2–V11
then apply on top. Back up and validate data in a separate environment first. One caveat: pre-V2 article timestamps were wall-clock
in the old server's timezone. If that server ran in UTC (the Docker
image does), existing values are already correct; if it ran in another
timezone, old values are off by that offset and are not rewritten,
since the original offset was never recorded. New rows are always true
UTC. Back up the database before upgrading, as with any migration.

**Health & info.** Actuator exposes only `GET /actuator/health`
(status only, no details) and admin-authenticated `GET /actuator/info` (app name/version);
metrics/env/etc. are not exposed. Docker Compose healthchecks the app
container against `/actuator/health` using bash `/dev/tcp`, since the
JRE runtime image ships no curl/wget.

## Configuration

| Environment variable | Default | Description |
| --- | --- | --- |
| `DB_HOST` / `DB_PORT` | `localhost` / `3306` | MySQL host and port |
| `DB_NAME` | `insightfeed` | Database name |
| `DB_USERNAME` / `DB_PASSWORD` | `insightfeed` / `insightfeed` | Database credentials |
| `LLM_API_KEY` | _(empty)_ | LLM API key; empty disables summarization |
| `LLM_BASE_URL` | `https://api.deepseek.com` | OpenAI-compatible API base URL |
| `LLM_MODEL` | `deepseek-flash` | LLM model name |
| `LLM_ENABLED` | `false` | Master switch for summarization |
| `LLM_AUTO_ENRICH` | `false` | Enrich new articles right after each fetch |
| `LLM_BATCH_LIMIT` | `20` | Max articles sent to the LLM per batch / fetch run (global across sources for fetch-all) |
| `LLM_TIMEOUT_MS` | `30000` | Timeout for one LLM call |
| `LLM_MAX_RETRIES` | `2` | Retries only for 429 and pre-transmission connection establishment; unknown outcomes require recovery |
| `LLM_RETRY_BACKOFF_MS` | `500` | Base delay for exponential backoff with jitter between LLM retries |
| `FETCH_SCHEDULING_ENABLED` | `false` | Enable/disable hourly background fetching |
| `FETCH_CRON` | `0 0 * * * *` | Fetch schedule (Spring cron, default: hourly) |
| `FETCH_CONNECT_TIMEOUT_MS` / `FETCH_READ_TIMEOUT_MS` | `5000` / `10000` | Feed download timeouts |
| `FETCH_ALLOW_PRIVATE_ADDRESSES` | `false` | Allow loopback/private feed hosts (local dev only; unsafe in production) |
| `FETCH_MAX_REDIRECTS` | `3` | Max redirects followed per feed download, each re-validated |
| `FETCH_MAX_FEED_BYTES` | `5242880` | Feed body size cap; download aborts past this many bytes |
| `DIGEST_TIMEZONE` | `Asia/Shanghai` | Timezone defining digest day boundaries and "today" |


For the official DeepSeek API, use the supported `deepseek-flash` model (or `deepseek-v4-pro`). InsightFeed requests non-thinking JSON output within its configured output cap. If an old local environment explicitly sets a retired model name, update it before enabling summarization. Other OpenAI-compatible endpoints keep the generic request format. See [DeepSeek models](https://api-docs.deepseek.com/quick_start/pricing/) and [thinking mode](https://api-docs.deepseek.com/guides/thinking_mode/).

## Admin and deployment gate

See [hardening verification](docs/HARDENING-VERIFICATION.md) for tested results, remaining host/image gates and rollback considerations.

Public GET routes are limited to articles, daily digest, static reading page, and health. All other routes require a single-operator bearer token (at least 32 bytes); a missing token disables management. Never put that token or a provider key in source, logs, URLs, or browser storage. Use HTTPS on a real host, keep application/database ports private, restrict SSH/egress, and do not enable development private-address fetching. No public deployment is claimed by this repository.

Review the [candidate release notes and acceptance gates](docs/RELEASE.md) before deployment.
Use an explicit utf8mb4 client for SQL imports and compare known UTF-8 bytes before running migrations.
Keep MySQL private and verify the target image layers, host TLS and egress policy.

Before upgrading, run scripts/backup.sh during a maintenance window and retain encrypted off-host backups. Verify the checksum and restore to a separate database before a public release; do not roll an older app back against a newly migrated schema without restoring its matching backup. Use scripts/health-check.sh and host/cloud alerts for disk, memory, availability and certificate expiration.

## API Overview

| Method | Endpoint | Description |
| --- | --- | --- |
| `GET` | `/api/sources` | List feed sources |
| `POST` | `/api/sources` | Create a feed source |
| `GET` | `/api/sources/{id}` | Get a feed source |
| `PUT` | `/api/sources/{id}` | Update a feed source |
| `DELETE` | `/api/sources/{id}` | Delete unused source, otherwise archive/disable it |
| `POST` | `/api/sources/{id}/fetch` | Fetch this source now, store new articles |
| `POST` | `/api/sources/fetch-all` | Fetch all enabled sources now |
| `GET` | `/api/articles?keyword=&tag=&page=&size=` | List articles (paged, searchable) |
| `GET` | `/api/articles/{id}` | Get an article |
| `POST` | `/api/articles/enrich` | LLM-summarize articles missing summaries (batch-limited) |
| `POST` | `/api/articles/{id}/enrich` | LLM-summarize one article |
| `GET` | `/api/articles/request-usage` | Admin-only UTC daily budget and actual-request usage |
| `GET` | `/api/articles/enrichment-stats` | Enrichment counts by status, attempt/token totals, last summarized time |
| `GET` | `/api/digest/daily?date=&limit=` | Daily digest: top articles, tag frequencies, per-source counts |
| `GET` | `/actuator/health` | Health status only (`{"status":"UP"}`), no details |
| `GET` | `/actuator/info` | App name and version |

Example:

```bash
curl -H "Authorization: Bearer $INSIGHTFEED_ADMIN_TOKEN" -X POST http://localhost:8080/api/sources \
  -H "Content-Type: application/json" \
  -d '{"name":"Hacker News","url":"https://hnrss.org/frontpage","category":"tech"}'

curl -H "Authorization: Bearer $INSIGHTFEED_ADMIN_TOKEN" -X POST http://localhost:8080/api/sources/1/fetch
# {"sourceId":1,"sourceName":"Hacker News","fetchedCount":30,"newCount":12,"skippedCount":18,"error":null}

curl "http://localhost:8080/api/articles?keyword=agent&tag=ai&page=0&size=20"
```

## Project Structure

```
src/main/java/com/yumu/insightfeed
├── controller/   # REST controllers
├── service/      # Business logic
├── repository/   # Spring Data JPA repositories
├── model/        # JPA entities (FeedSource, Article)
├── dto/          # Request/response DTOs
└── config/       # OpenAPI config, dev data seeder
```

## Roadmap

- [x] Day 1: Project skeleton, data model, source CRUD, article read API, Docker, CI
- [x] RSS fetching service (manual trigger + hourly scheduled fetching)
- [x] Deduplication by URL and content hash
- [x] LLM summary + tag generation (structured JSON parsing, batch limit, failure isolation; failed articles retry on the next batch)
- [x] Daily digest endpoint (timezone-aware day boundaries, summary-first ranking)
- [x] Minimal article browsing page
- [x] Security & reliability round: SSRF guard with per-redirect re-validation, streaming feed size cap, global fetch-all LLM budget, transient-failure LLM retries with backoff
- [x] Engineering round: UTC instant timestamps, Flyway migrations + Hibernate validate, article indexes, Actuator health/info with Compose healthcheck
- [x] Tag table refactor (exact tag filtering) and LLM enrichment observability (status/attempts/token usage + stats endpoint)
- [ ] Redis cache for hot articles (optional)
- [ ] Testcontainers MySQL integration tests

Further implementation verification and deployment gates: [second hardening pass](docs/RELEASE.md). The tested H2 path is not a substitute for upgrading a separate MySQL copy and inspecting target-host query plans before deployment.

## License

[MIT](LICENSE)
