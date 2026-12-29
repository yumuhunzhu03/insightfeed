# InsightFeed hardening verification

Baseline: GitHub main c861540. Business hardening checkpoint: local commit 220f28b. Changes are prepared on an isolated local branch; no GitHub push or live deployment has occurred. Production-like tests use synthetic rows, a disabled LLM, and independent disposable containers.

## Completed code and deployment configuration
- [x] Fail-closed single-operator bearer authentication; public article/digest reads remain public; management, costs and documentation require the admin token.
- [x] Persistent daily request/conservative token reservations per HTTP attempt, output cap, per-process concurrency limit, atomic DB article lease, optimistic versions, deferred retries and retry maximum. Admin-only actual request ledger summary. Unknown usage reserves budget rather than being treated as free.
- [x] RSS validated DNS/address pinning, TLS hostname checks, redirect and entire download deadline, bounded DNS/response size/concurrency/entry counts, optional exact allowlist, explicit doctype rejection.
- [x] Atomic DB feed leases, per-entry conflict handling, bounded fair source selection, referenced source archive without deleting article history.
- [x] SQL-side digest limit/aggregates, stable bounded pagination and literal keyword search; frontend cancels stale search requests.
- [x] Existing migrations 1–4 unchanged. V5 budget/summary claims, V6 fetch leases, V7 exact MySQL URL SHA-256 unique identity and missing time indexes. Fresh-only B1 fixes the original utf8mb4 index-length failure; duplicates fail safely rather than deleting data.
- [x] Safe defaults: no database port, private data network, loopback app, LLM and scheduled fetch opt in, independent mandatory database credentials, token generator, non-root runtime, read-only root filesystem, dropped capabilities and no privilege escalation. Image digests pinned. HTTPS reverse-proxy example and backup/health scripts provided.
- [x] Spring Boot 4.1.4 / Spring Framework 7.0.12, Java 21, current managed runtime dependencies, compatible springdoc, Flyway and test modules. No change to deployed instance.

## Evidence
- Full Maven verification: 119 tests, zero failures/errors before dependency upgrade; all tests and real Docker build passed again after Spring Boot 4.1.4 upgrade.
- Offline tests include unauthenticated writes denied, authenticated management, public browsing, DB atomic summary claim, persistent cap, retry starvation, source archival, DNS pin/Host preservation and slow body cancellation. A separate offline Node regression verifies stale search responses cannot overwrite the latest results.
- Actual MySQL 8.4 QA, fresh and old schema-only/metadata copy: migrations 1–7 success, synthetic article/summary/3 tags retained, exact URL duplicate rejected, source archived, checksum-verified independent restore; clean utf8mb4 DB bootstraps B1 and V2–V7. Repeated successfully after framework upgrade.
- Runtime OSV audit: before upgrade 19 mapped components affected (78 checked, 6 unmapped). After upgrade 105 checked, zero unmapped, zero advisories returned. See runtime-osv-20261228.json. Scope is Maven libraries in the app JAR, not OS packages.
- Fresh hardened Compose: MySQL UID 999, application non-root, read-only root filesystem, all capabilities dropped, internal database network and loopback-only web port; health checks succeeded. No original services or data changed.

## Limits and before-public-release checklist
This is a commit-ready code candidate, not a production security certification or public launch. The pinned official MySQL base digest is known to have OS/library advisories from the public-image scan of the same digest; isolation reduces exposure but is not patching. Review vendor signed updates, rescan the actual host and final target-architecture MySQL/JRE images and resolve remaining advisories before opening the Internet. Do not bypass image gates. Use current TLS/host firewall and a restricted outbound network plus exact RSS host list; never allow private feed addresses in production. A real host/domain, encrypted off-host scheduled backups, alerts, restore drills and realistic load tests remain deployment-specific. The source-test helper and backup scripts do not schedule anything on an unselected server. Older wall-clock data may need a documented pre-migration timezone review; never rewrite it without its original offset.

Request limits are durable UTC day request/token reservations, not a guaranteed currency bill: rate cards/provider accounting can differ. Actual provider retries are reserved separately; concurrency limit across distinct articles is per application process, while same-article claim and daily budget are database-wide. For a multi-replica service, use centralized global worker capacity and a real async job queue, in addition to existing safeguards. Production should use a separate migration-account and runtime least-privilege account when configured on the actual host; this single-machine Compose uses an independently generated DB-scoped account for startup migration.

Framework migration reference: https://github.com/spring-projects/spring-boot/wiki/Spring-Boot-4.0-Migration-Guide
