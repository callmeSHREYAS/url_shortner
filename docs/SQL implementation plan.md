# MySQL high availability implementation plan

**Status — Implementation approved.** [Phase 1 passed on a fresh isolated baseline](sql-baseline.md). [Phase 2 passed the database-only checks](sql-cluster.md). [Phase 3 passed the Router-level checks](sql-routers.md). [Phase 4 passed the fresh and upgrade checks](sql-schema.md). Phase 5 and application-level failover verification remain pending. No existing database will be imported. Production cutover remains separate.

[Approved database replication specification](../spec/database_replication.md) governs architecture, failure handling and acceptance. Follow its sections 1–2 for behavior, section 3 for sequencing and sections 4–5 for pass criteria. If this plan and the specification differ, follow the specification. This plan describes proposed implementation choices and evidence to collect.

## Delivery sequence

Work one phase at a time after approval. Start with a separate Compose project, isolated volumes and disposable data. Keep the current deployment available. Before advancing, report the changed files, checks run, observed results, remaining risks and rollback point. Leave an incomplete check open and resolve failures before relying on it in later phases. Early component checks do not count as full end-to-end passes.

| Phase | Deliverable | Acceptance coverage developed in this phase |
|---|---|---|
| 1 | Baseline and restore evidence | T9, T22, T24 baseline |
| 2 | Cluster and recovery controls | T4, T6, T7a, T7b, T8, T20, T21 database checks |
| 3 | Five independently restartable Routers | T1, T3, T5, T8 routing checks |
| 4 | Single Flyway owner and validated schema | T8, T9, T19 schema checks |
| 5 | Application pools and routing | T1, T2, T3, T17, T25 |
| 6 | Deadlines, commissioning and degraded operation | T4, T5, T7a, T7b, T10, T17, T18, T19, T25, T28 |
| 7 | Safe writes and updated clients | T11, T12, T13, T23 |
| 8 | Expiry-aware caches and durable invalidation | T2, T9, T14, T15, T16, T18, T27 |
| 9 | Monitoring, daily backups and recovery runbooks | T6, T8, T20, T21, T22, T26 preparations |
| 10 | Full lab rehearsal and release decision | T1–T28 including both T7 variants, T24 and T26 |

## Existing project and integration points

The following observations come from source inspection. Phase 1 will establish runtime behavior and the actual database state.

| Area | Current implementation | Consequence for the migration |
|---|---|---|
| Build | [Maven project](../pom.xml) uses Java 25, Spring Boot 4.1.0, JPA, Connector/J, Flyway, Actuator, Redis and Caffeine. | Capture resolved driver and pool versions. Test with MySQL 8.4 and real Routers. |
| Deployment | [Compose](../docker-compose.yml) starts five apps on internal port 8081. Each waits for healthy MySQL and uses its root account at `mysql:3306/url_db`. Nginx waits for all five TCP health checks. | Remove the fixed database dependency, separate credentials, and distinguish HTTP availability from SQL readiness. |
| HTTP | [Nginx](../nginx/nginx.conf) uses least connections, up to three upstream attempts, retry on 503 and 30-second read/send timeouts. | Preserve balancing. Prevent proxy retries from extending deadlines, hiding a failed app or replaying writes. |
| Schema | [Application settings](../src/main/resources/application.properties) enable Flyway baselining and Hibernate updates. [Migrations V1–V7](../src/main/resources/db/migration) cover URLs, ownership, users, refresh tokens and soft deletion. | Compare the running schema against both migrations and entity mappings before disabling DDL updates. |
| Startup and jobs | `AdminBootstrap` runs on startup. URL purge, token cleanup and Redis invalidation run on schedules. JWT verification uses token claims without a user lookup. | Gate SQL work independently of HTTP and security. Include background writers in the cutover freeze. |
| Short codes | `ZooKeeperService` reserves ranges of 10,000 using `/url-shortener/counter/initCtr` and per-instance range state. | Preserve the allocator, existing secret and volumes. Isolate rehearsal counters from live counters. |
| Tests | [Java tests](../src/test/java) cover redirect, URL, account and auth behavior. [k6 workflow](../k6/url-workflow.js) exercises HTTP through Nginx. | Extend both suites. Add direct app probes, real database concurrency tests and a fault timeline. |

Java class names below are relative to [the application package](../src/main/java/com/shreyas/url_shortner). Keep the existing [Redis Sentinel plan](implementation-plan.md) separate.

## Phase 1 — Baseline and backup

**Scope** · DB-01, SQL-01, OP-02, OP-03, OP-05–OP-07

- [x] Inventory the effective Compose project, explicit container names, ports, volumes, application profiles and resolved dependencies. Avoid name and host-port collisions in the lab. Redact credentials from all evidence.
- [x] Run the existing Maven test suite and k6 smoke workflow against the isolated baseline. Capture response statuses, bodies and latency for authenticated creation, alias collisions and case distinctions, ownership, expiry, delete, restore, account and token flows, plus warm and cold redirects.
- [x] Record engines, primary and unique keys, collations, foreign keys, migration history and checksums, table counts and representative records. Compare against a fresh V1–V7 schema. Record ZooKeeper ranges and preserve the existing short-code secret securely.
- [x] Take a consistent application backup including Flyway history. Restore it to isolated storage, verify the snapshot, measure restore time and document discrepancies. Preserve the original `mysql-data` volume and ZooKeeper data.

**Exit** · Produce a redacted baseline, drift inventory and reproducible restore report. Stop migration work if the backup cannot be restored or verified. Leave the original deployment unchanged.

## Phase 2 — Cluster provisioning and recovery

**Scope** · DB-01, DB-02, HA-01, HA-05–HA-08, OPS-01

- [x] Add pinned compatible MySQL 8.4 images for db1–db3 and on-demand MySQL Shell. Give each member its own hostname, server ID and persistent volume. Configure GTIDs, consistent GTID operations, row-based binary logging, replica update logging and single-primary Group Replication. Validate advertised addresses inside the Compose network.
- [x] Separate fresh initialization, ordinary restart, member rejoin and complete-outage recovery. Serialize topology changes. Check instance configuration and existing metadata before creating `linksCluster` once on fresh db1. Add verified empty db2 and db3. Never initialize over an existing database.
- [x] Require a communicating majority for writes. Exercise election and catch-up before serving authoritative reads. Automatically rejoin only with compatible GTIDs and available logs. Exclude a returning member until ONLINE and retain the elected primary. Stop for manual review on divergence or missing logs. Require explicit approval before any destructive clone.
- [x] For complete outage, verify all three identities are reachable and no active group exists. Select a seed only when its executed GTID set contains both others. Resolve equivalent complete histories deterministically. Otherwise stop and collect diagnostics. Never force quorum or discard transactions automatically.

**Exit** · Record membership, GTIDs and successful repeat initialization. Demonstrate a writable majority, no isolated commits, safe rejoin, no failback and refusal of unsafe recovery on disposable volumes. If uncertain, isolate the lab cluster and retain all volumes for inspection.

## Phase 3 — Router deployment

**Scope** · RT-01, RT-02, SQL-01, SQL-02, HA-02, HA-09

- [x] Bootstrap router1–router5 with distinct names, accounts, keyrings, configuration and persistent state. Discover all three members. Reuse existing registrations across restarts. Keep Router listeners internal.
- [x] Inspect generated configuration for primary-only 6446 and strict round-robin secondary-only 6447. Use independent SQL probes for each route. Reporting loss must not disable the write route.
- [x] Use fresh connections to verify backend hostname and read-only flags on every listener. Prove the reporting account cannot write. Restart each Router with the original primary absent and check registration counts.

**Exit** · Retain a ten-endpoint routing matrix and Router logs. Resolve wrong-role routing or duplicate registrations before connecting apps. Roll back Router configuration independently of member volumes.

## Phase 4 — Schema and migration ownership

**Scope** · OP-01, HA-11, SQL-01, OPS-01

- [x] Create a single Flyway job using a migration-only account via a working 6446 route. Separate cluster administration, Router bootstrap, migration, runtime and SELECT-only reporting privileges. Keep secrets out of Git and require verified TLS outside the isolated lab.
- [x] Exercise two paths. On an empty database run the migration chain once. On an existing deployment import application schema, data and history first, validate checksums and apply only pending changes. Exclude system schemas and source GTID state. Never silently baseline an unknown schema.
- [x] Preserve V1–V7. Add forward migrations for verified drift, per-user idempotency records and the outbox. Include primary keys, user/key uniqueness, expiry lookup and claim eligibility indexes. Design result retention so purging a URL cannot remove its replay record prematurely.
- [x] Disable application Flyway and replace Hibernate updates with validation at persistence initialization. Verify both schema paths using the same mappings that the app will load. A failed migration or validation prevents commissioning.

**Exit** · Compare both schemas, migration histories, row samples and collations. A rerun applies nothing twice. Restore the disposable target from the phase 1 snapshot if migration fails. Never edit historical checksums to bypass failure.

## Phase 5 — Application connectivity

**Scope** · RT-02, SQL-01, SQL-02, OP-04, OP-08, HA-09

- [ ] Replace all five direct root datasources and fixed MySQL startup dependencies. For app N, start at router N and advance cyclically through all five per specification section 1. Use separate Connector/J multi-host URLs for each pool. Set `failOverReadOnly=false` for 6446. Never mix ports or direct DB addresses into the lists.
- [ ] Bind existing JPA repositories and transactions to the primary pool, including read-only methods, alias checks and redirect misses. Keep each transaction on one connection. Use an explicitly qualified reporting pool for verification only. Add no reporting endpoints.
- [ ] Cap each app at 10 primary and 3 reporting connections with reporting minimum idle zero. Account for up to 50 primary and 15 reporting connections plus migration, administration, monitoring, recovery and Router metadata overhead. Test capacity after losing a member.
- [ ] Verify replacement of broken pooled connections, fallback writability and startup with each preferred Router offline. Correlate app, Router and backend identity. Test reporting loss independently.

**Exit** · Demonstrate primary-only business traffic, working fallback for each app, isolated reporting health and enforced pool caps. Before cutover, keep the former deployment available while diagnosing any failed route.

## Phase 6 — Request deadlines and startup states

**Scope** · APP-01, APP-02, HA-03, HA-09–HA-11

- [ ] Establish one three-second deadline at HTTP entry. Budget proxy attempts, Redis retries, pool acquisition, connection setup, SQL, retry delays and response handling against remaining time. Tune with the resolved driver and pool versions. Prevent Nginx from restarting the budget on 503 or replaying writes. Verify directly and through the proxy.
- [ ] Replace independent waits in `RedirectController` and `RedisService`. Preserve fallback capacity limits. Bound executors, database work and cancellation so expired requests cannot release capacity while leaving unlimited queries running. Retry only safe operations within remaining time.
- [ ] Map unavailable SQL to 503 in the request and exception paths without masking validation, authorization, conflict or genuine absence. Check quorum and authoritative read availability before accepting SQL traffic. Preserve cached redirects during SQL failure.
- [ ] Split cache/HTTP startup from persistence initialization. Verify early that the Spring context can start without an eager repository, transaction manager, Hibernate validation or health contributor opening SQL. Gate `AdminBootstrap`, URL purge, refresh-token cleanup and new workers until SQL is validated and writes are allowed.
- [ ] On first deployment, persist an atomic commissioning record outside MySQL on durable storage only after three ONLINE members, five Routers, migration and validation succeed. Bind it to deployment, cluster identity and validated schema version. Missing or inconsistent evidence on existing volumes requires verification.
- [ ] On commissioned restart, expose liveness independently of primary readiness and reporting health. Keep cache-capable apps reachable through Nginx. Reconnect automatically, check identity and validate mappings before enabling SQL. Alert and remain degraded on mismatch. Test initial commissioning and ordinary restarts separately.

**Exit** · Interrupt each commissioning step, restart without SQL, recover with compatible and incompatible schemas and inject combined Redis/pool/SQL delays. Record actual elapsed times and outstanding work after saturation. Block rollout if an app cannot serve warm Redis redirects without SQL.

## Phase 7 — Write safety and clients

**Scope** · APP-01, DC-01, DC-02, DC-09

- [ ] Update `url/controller/Controller`, `UrlManagementService`, [script.js](src/main/resources/static/script.js), k6 and test clients together. Require a nonblank `Idempotency-Key` on authenticated `POST /api/v1/url`. Generate one per intentional creation and retain it with the same payload across retries, auth refresh and lost responses.
- [ ] Scope the key by authenticated user. Compare the effective destination, case-sensitive alias and normalized expiry. Resolve replay before checking current alias availability or allocating another code. Return 400 for missing/blank keys, 409 for a changed payload and the original status/body for matching requests, even after deletion.
- [ ] Serialize competing attempts using database uniqueness. Commit the link and replay result in one transaction, extended with the outbox event in phase 8. Retry a confirmed generated-code collision only in a clean transaction. Preserve custom alias conflicts. Return 503 if a competing result is unresolved by the deadline.
- [ ] Replace the current generic `saveAndFlush` retry and sleep. After ambiguous commit, reconcile via the durable operation identity on the authoritative primary. Never assert failure or replay blindly. Expire successful results 24 hours after commit, enforce expiry before cleanup and purge in bounded batches without deleting active claims.
- [ ] Audit remaining writes in URL, account, login, registration, logout and token paths. When durable reconciliation is impossible, stop automatic replay. For uncertain rotation in `RefreshTokenService`, return 503 if possible, suppress browser retry of the old token and require sign-in while retaining reuse detection.

**Exit** · Run API, frontend and real MySQL concurrency tests across all apps. Verify different users, altered requests, expiry boundaries, post-delete replay, lost acknowledgements and refresh uncertainty. Require one committed creation per live user/key pair.

## Phase 8 — Redirect correctness and durable invalidation

**Scope** · APP-02, DC-03–DC-08

- [ ] Replace URL-only values in `UrlResolutionCache` and `RedisService` with destination and absolute expiry or explicit non-expiring metadata. Version or invalidate old values without trusted metadata. Check expiry on every access in `RedirectController`, including Redis refills and delayed eviction.
- [ ] Cap Caffeine at 15 seconds and Redis at one hour, each limited by remaining lifetime. Cache confirmed absence for 30 seconds only. Never cache a dependency failure as missing. During dual outage serve valid local hits and return 503 for unresolved misses.
- [ ] Replace `RedisInvalidationQueue` in-memory state and inline cache updates. Give create, delete and restore explicit transaction boundaries. Insert invalidations for positive and negative entries in the same transaction as each mutation. Invalidate local entries after commit. Test rollback and stale refill races.
- [ ] Run bounded workers in all five apps. Use short `FOR UPDATE SKIP LOCKED` transactions to persist owner, unique claim token and lease expiry. Commit before Redis I/O. Acknowledge only the current claim. Reclaim expired leases, tolerate repeated deletes and use capped exponential backoff with alerts on aging work. Never silently discard events.

**Exit** · Test exact expiry using a controlled clock, cache misses during outages, worker death before and after Redis deletion, concurrent claims and eventual drain. Document that delayed Redis invalidation can exceed the local 15-second deletion allowance. Never relax scheduled expiry.

## Phase 9 — Operations and recovery evidence

**Scope** · OPS-01, OP-05–OP-07, HA-06–HA-09

- [ ] Schedule daily consistent backups to a configurable destination. Record snapshot identity, timestamps, success and age of the newest usable backup. Alert on failures and a recovery point older than 24 hours. Keep secrets and backup data out of source control.
- [ ] Restore locally in isolation and verify schema, migration history, counts, representative redirects, account behavior and safe allocator continuity. Record snapshot age and elapsed restore time. Track independent off-host verification separately.
- [ ] Expose member roles, backlog, Router availability, pool counts and wait latency, HTTP 503s, recovery duration, idempotency conflicts/replays, outbox depth and oldest age, backup age and completion time. Avoid secrets and raw request keys in telemetry.
- [ ] Prepare repeatable operator procedures for first commissioning, ordinary restart, rejoin, complete outage, unsafe recovery refusal, backup restoration, migration and both rollback paths. Include preconditions, evidence, stop conditions and post-recovery verification.

**Exit** · Rehearse procedures from retained artifacts on disposable infrastructure. A local restore satisfies the lab restore check only. Off-host recovery stays open until demonstrated within the 24-hour recovery point target.

## Phase 10 — Acceptance, cutover rehearsal and rollback

**Scope** · All requirements, especially HA-01–HA-05 and OP-02–OP-03. Use [the complete acceptance matrix](spec/database_replication.md#4-acceptance-tests) unchanged.

### Collect repeatable evidence

- [ ] Run the final candidate through T1–T28, including T7a and T7b. Record the current primary before each drill and restore three ONLINE members between independent drills. Use disposable data. Exercise graceful and abrupt primary loss, each Router pair, combined failure and both network partitions.
- [ ] Run k6 through Nginx under the existing loadtest profile. In parallel probe app1–app5 directly on port 8081 from the Compose network. Pre-authenticate test users, issue a distinct keyed write each second per running app and verify committed rows and uncached redirects. Maintain a client-side ledger of attempted and acknowledged operations.
- [ ] Time from fault injection to the start of the first shared 10-second window in which every scheduled probe for the affected apps succeeds within three seconds. Count missed probes as failures. Measure deliberate restarts separately. Require recovery within 5 seconds for Router-only failure and 30 seconds for primary, combined and majority-partition failures. Confirm no minority commits and no SQL-dependent success without quorum.
- [ ] For each drill retain fault time, recovery window, failures, p95 latency, Router/backend evidence, missing acknowledged writes and duplicate operations. Reconcile the ledger against committed data after convergence. Require zero missing acknowledged writes and zero duplicates in the test dataset. Attach configuration, scripts, runbooks and k6 results with secrets removed.

### Rehearse the release on a representative copy

1. Prepare the target on separate volumes. Keep clients compatible with the active API while staging the keyed client release. Exercise the maintenance switch before taking a final backup.
2. Freeze all business writes, drain in-flight requests and background writers, and fence the former database against writes. Keep redirects on cache and the read-only former database for misses. Measure traffic during backup. Prevent new and old deployments from sharing conflicting cache formats or allocator identities.
3. Take the final consistent backup. Import application schema, data and Flyway history through the elected primary route, apply pending migrations once and confirm secondary catch-up. Keep business writers disabled on the target.
4. Compare counts, samples, case-sensitive aliases, migration history and ZooKeeper allocation state. Verify commissioning and exercise create, redirect, delete and restore using isolated test records. Check that the source remained unchanged and both cached and uncached redirects remained available.
5. Switch redirect misses to the cluster, verify all five apps and then reopen business writes and jobs on the cluster alone. Record the complete write-freeze duration. Use measured results to set the maintenance window. Keep the former database fenced and preserved.
6. Rehearse rollback before new business writes by fencing the target, restoring former routing and only then resuming former writers. Rehearse rollback after new writes by freezing traffic, reconciling committed changes, invalidations, replay records and allocator state, then verifying consistency before any switch. If reconciliation is uncertain, keep writes frozen. Never permit two independent writable sources.

**Exit** · Present the complete test report, measured maintenance window, rollback results and remaining risks for release review. Any failed mandatory criterion keeps lab acceptance open. A live cutover is a separate operational action. Single-host loss, Nginx availability and resilience of other infrastructure remain outside this lab's availability claim.
