# InsightFeed

An AI-powered news aggregation backend built with Java and Spring Boot that fetches RSS feeds, deduplicates articles, and generates LLM summaries with tags.

> **Status:** RSS fetching is live — sources are polled hourly (or on demand), entries are parsed with ROME and deduplicated by URL + content hash before storage. LLM summarization is the next milestone (see [Roadmap](#roadmap)).

## Motivation

Keeping up with technical news means checking dozens of sources every day. InsightFeed pulls them into one place, removes duplicates, and uses a large language model to turn long articles into one-line summaries with tags, so a daily digest takes minutes instead of an hour.

## Features

- [x] Feed source management (create / list / update / delete, with validation and duplicate-URL protection)
- [x] Article read API with pagination, keyword search, and tag filtering
- [x] OpenAPI / Swagger UI documentation
- [x] Docker Compose one-command startup (app + MySQL)
- [x] Dev profile on in-memory H2 — run locally with no database setup
- [x] Scheduled RSS fetching with deduplication (URL + content hash), plus manual fetch triggers
- [ ] LLM-generated summaries and tags (DeepSeek API)
- [ ] Daily digest endpoint
- [x] Minimal web page for browsing articles (search, tag filter, pagination, fetch trigger)

## Architecture

```mermaid
flowchart LR
    subgraph Sources["RSS Sources"]
        RSS["News / blog feeds"]
    end
    subgraph App["InsightFeed (Spring Boot)"]
        Fetch["Fetch service<br/>(hourly + manual trigger)"]
        API["REST API<br/>/api/sources · /api/articles"]
        Summary["LLM summary service<br/>(planned)"]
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

## Tech Stack

- **Java 21** + **Spring Boot 3.3** (Web, Data JPA, Validation)
- **MySQL 8** in production, **H2** for dev profile and tests
- **ROME** for RSS parsing
- **springdoc-openapi** for API documentation
- **Docker / Docker Compose** for deployment
- **JUnit 5 + MockMvc** for tests, **GitHub Actions** for CI

## Quick Start

### Option 1: Docker Compose (app + MySQL)

```bash
docker compose up --build
```

Then open http://localhost:8080/ for the article page, or http://localhost:8080/swagger-ui.html for the API docs.

### Option 2: Local dev (H2, no MySQL needed)

Requires JDK 21 and Maven.

```bash
mvn spring-boot:run -Dspring-boot.run.profiles=dev
```

The dev profile uses an in-memory H2 database and seeds a few default RSS sources. Article page: http://localhost:8080/ · Swagger UI: http://localhost:8080/swagger-ui.html · H2 console: http://localhost:8080/h2-console

### Run tests

```bash
mvn test
```

## Web UI

A minimal article browsing page is served at http://localhost:8080/ — plain HTML/CSS/vanilla JS from `src/main/resources/static/`, no build step and no external dependencies, so it works offline against the app's own API.

- Article cards with source, date, AI summary (or content excerpt until summarization lands), and clickable tag chips
- Keyword search, tag filtering, and pagination
- **Fetch latest** button that triggers `POST /api/sources/fetch-all` and reports new/skipped counts
- Feed content is treated as untrusted: rendered via `textContent` only, and links are restricted to http/https

<!-- Screenshot placeholder: add docs/screenshot.png of the article page here. -->

## Configuration

| Environment variable | Default | Description |
| --- | --- | --- |
| `DB_HOST` / `DB_PORT` | `localhost` / `3306` | MySQL host and port |
| `DB_NAME` | `insightfeed` | Database name |
| `DB_USERNAME` / `DB_PASSWORD` | `insightfeed` / `insightfeed` | Database credentials |
| `LLM_API_KEY` | _(empty)_ | DeepSeek API key (used by the upcoming summary service) |
| `LLM_BASE_URL` | `https://api.deepseek.com` | LLM API base URL |
| `LLM_MODEL` | `deepseek-chat` | LLM model name |
| `FETCH_SCHEDULING_ENABLED` | `true` | Enable/disable hourly background fetching |
| `FETCH_CRON` | `0 0 * * * *` | Fetch schedule (Spring cron, default: hourly) |
| `FETCH_CONNECT_TIMEOUT_MS` / `FETCH_READ_TIMEOUT_MS` | `5000` / `10000` | Feed download timeouts |

## API Overview

| Method | Endpoint | Description |
| --- | --- | --- |
| `GET` | `/api/sources` | List feed sources |
| `POST` | `/api/sources` | Create a feed source |
| `GET` | `/api/sources/{id}` | Get a feed source |
| `PUT` | `/api/sources/{id}` | Update a feed source |
| `DELETE` | `/api/sources/{id}` | Delete a feed source |
| `POST` | `/api/sources/{id}/fetch` | Fetch this source now, store new articles |
| `POST` | `/api/sources/fetch-all` | Fetch all enabled sources now |
| `GET` | `/api/articles?keyword=&tag=&page=&size=` | List articles (paged, searchable) |
| `GET` | `/api/articles/{id}` | Get an article |

Example:

```bash
curl -X POST http://localhost:8080/api/sources \
  -H "Content-Type: application/json" \
  -d '{"name":"Hacker News","url":"https://hnrss.org/frontpage","category":"tech"}'

curl -X POST http://localhost:8080/api/sources/1/fetch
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
- [ ] LLM summary + tag generation with retry and rate limiting
- [ ] Daily digest endpoint
- [x] Minimal article browsing page
- [ ] Redis cache for hot articles (optional)

## License

[MIT](LICENSE)
