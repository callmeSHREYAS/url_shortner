# Redis Sentinel Implementation Plan

## Summary

This plan upgrades the existing URL shortener from a single Redis container to
a Docker Compose topology with:

- 1 Redis primary
- 2 Redis replicas
- 3 Redis Sentinel containers
- Lettuce/Spring Data Redis Sentinel discovery
- Primary-only application reads and writes
- Database-authoritative URL mappings
- Redis as a bounded, one-hour cache
- Automatic failover with bounded application retries
- Database fallback without uncontrolled database traffic
- Persistent Redis storage and Redis backup/restore procedures

The database remains the source of truth. Redis failures must not prevent
confirmed database writes or silently hide database errors.

## Technical Context

### Existing implementation

- Spring Boot application with Java 25 and Maven.
- Spring Data Redis and Lettuce are already available through
  `spring-boot-starter-data-redis`.
- [docker-compose.yml](../docker-compose.yml) currently defines one Redis
  container exposed on port `6379`.
- [application.properties](../src/main/resources/application.properties)
  currently defines a single Redis host and port.
- [RedisService.java](../src/main/java/com/shreyas/url_shortner/url/service/RedisService.java)
  currently swallows Redis read and write errors and treats read failures as
  cache misses.
- [RedirectController.java](../src/main/java/com/shreyas/url_shortner/url/controller/RedirectController.java)
  reads Redis and then MySQL, but Redis failure is not distinguished from a
  cache miss.
- [UrlManagementService.java](../src/main/java/com/shreyas/url_shortner/url/service/UrlManagementService.java)
  performs database-first creation and Redis cache writes/deletes.
- [UrlResolutionCache.java](../src/main/java/com/shreyas/url_shortner/url/service/UrlResolutionCache.java)
  adds a separate Caffeine cache that must be kept consistent with the Redis
  failure and availability rules.

### Target Redis behavior

- Sentinel master name: `mymaster`
- Docker network: `url-shortener-internal`
- Redis authentication: one shared password
- Redis memory limit: 256 MB per container
- Redis eviction policy: `allkeys-lfu`
- Redis cache TTL: 1 hour
- Read routing: primary only
- Replication: asynchronous
- Sentinel quorum: 2
- Failure detection: 5 seconds
- Failover timeout: 60 seconds
- Redis retries: 3 attempts within 10 seconds
- Redis connect/read/write timeout: 1 second each
- Database fallback concurrency: 10
- Database fallback timeout: 2 seconds
- Database fallback retries: 2 attempts with 1-second delay
- Redis circuit breaker: open after 5 failures in 10 seconds

## Constitution and Guidelines

No repository constitution file was found. No migration-specific guideline
matched this Spring Boot/Docker implementation. The plan therefore follows the
finalized Redis Sentinel specification and the project's existing Spring Boot
and Docker patterns.

## Implementation Steps

### 1. Replace the Single Redis Service

**Maps to:** REQ-001, REQ-002, REQ-020

1. Replace the existing `redis` service in `docker-compose.yml` with:
   - `redis-primary`
   - `redis-replica-1`
   - `redis-replica-2`
   - `sentinel-1`
   - `sentinel-2`
   - `sentinel-3`
2. Put MySQL, applications, Redis, and Sentinels on
   `url-shortener-internal`.
3. Do not publish Redis or Sentinel host ports.
4. Use `restart: unless-stopped` for Redis and Sentinel containers.
5. Add separate persistent volumes for the primary and both replicas.
6. Add a Redis health check using an authenticated `redis-cli PING`.
7. Add a Sentinel health check that verifies access to `mymaster`.

This step creates the required topology while retaining the existing MySQL,
application, Zookeeper, and Nginx services.

### 2. Configure Redis Persistence and Write Safety

**Maps to:** REQ-003, REQ-004, REQ-005, REQ-019

1. Configure AOF with `appendfsync everysec`.
2. Make AOF the primary restart-recovery mechanism.
3. Enable automatic AOF rewriting.
4. Configure RDB saves for:
   - `900 1`
   - `300 10`
   - `60 10000`
5. Enable persistence on the primary and both replicas.
6. Set `maxmemory 256mb` and `maxmemory-policy allkeys-lfu`.
7. Set `min-replicas-max-lag 10`.
8. Set `min-replicas-to-write 1`.
9. Configure each Redis node with the shared password using `requirepass` and
   `masterauth`.
10. Configure replica nodes as read-only.
11. Configure initial replica discovery with `replicaof redis-primary 6379`.

The primary must reject writes when no sufficiently synchronized replica is
available. This behavior must be temporary and must not change the database
source-of-truth rule.

### 3. Configure Sentinel Failover

**Maps to:** REQ-006, REQ-007, REQ-008

1. Configure each Sentinel to monitor `mymaster`.
2. Set:
   - quorum: `2`
   - `down-after-milliseconds`: `5000`
   - `failover-timeout`: `60000`
3. Configure Sentinel authentication for Redis using the shared password.
4. Add each container's health check and role verification.
5. Document how `SENTINEL get-master-addr-by-name mymaster`,
   `SENTINEL master mymaster`, `ROLE`, and `INFO replication` are used.

After failover, each old primary must be reconfigured as a replica. Sentinel
must coordinate that recovery without application restart.

### 4. Configure Spring Lettuce Sentinel Discovery

**Maps to:** REQ-009, REQ-010, REQ-011

1. Replace direct Redis host configuration with Spring Sentinel configuration:
   - master: `mymaster`
   - nodes: `sentinel-1:26379`, `sentinel-2:26379`,
     `sentinel-3:26379`
   - password: `REDIS_PASSWORD`
2. Configure Lettuce connect/read/write timeouts.
3. Configure primary-only routing.
4. Configure Lettuce automatic topology refresh and Sentinel master discovery.
5. Add environment variables for Redis discovery and password in all app
   containers.
6. Add `REDIS_PASSWORD` to `.env.example` as a placeholder.
7. Keep `.env` excluded from Git.

No application read or write should intentionally route to a replica. The
topology can keep replicas for replication and failover only.

### 5. Separate Redis Hit, Miss, and Failure

**Maps to:** REQ-012, REQ-013, REQ-014

1. Refactor `RedisService` so it does not silently convert every Redis read
   failure into `null` or a cache miss.
2. Represent Redis results explicitly as:
   - hit
   - miss
   - unavailable
3. Remove Redis failure handling that calls negative caching a normal cache
   miss.
4. Log Redis read, write, reconnect, and Sentinel discovery failures.
5. Keep Redis negative-cache entries, if retained, separate from database
   authoritative outcomes.

The existing `NOT_FOUND` sentinel may remain as a negative-cache marker, but
Redis connection failures must never be represented as `NOT_FOUND`.

### 6. Implement Primary-Only Cache-Aside Lookups

**Maps to:** REQ-013, REQ-015, REQ-018

1. Update `RedirectController` and `RedirectView` resolution flow:
   - discover Redis primary
   - read the shortcode
   - on Redis hit, redirect immediately
   - on Redis miss, query MySQL
   - on successful MySQL lookup, cache with a one-hour TTL
   - on Redis unavailable, fall back directly to MySQL
2. Return 404 only after the database confirms the mapping is absent or
   expired.
3. Do not return 404 merely because Redis could not be contacted.
4. When neither Redis nor MySQL can serve a lookup, return an application
   service error or HTTP 503 as appropriate.
5. Keep Caffeine as a short-lived (5 to 15 seconds) local optimization. It caches only
   successful URL lookups (never NOT_FOUND or errors), is invalidated on delete and
   restore, and can be disabled with `cache.local.enabled=false` so failover tests
   exercise Redis and MySQL directly.

Existing URL expiry behavior must remain intact. For a mapping with an expiry
time earlier than one hour, Redis should use the remaining lifetime as the
cache TTL so expired database mappings are not redirected.

### 7. Implement Database-First URL Creation

**Maps to:** REQ-016, REQ-017, REQ-018

1. Keep shortcode allocation and database persistence as the first successful
   write step.
2. After database persistence succeeds, attempt Redis caching.
3. If Redis is unavailable, return success when the database write succeeds.
4. Do not cache a mapping in Redis until database persistence succeeds.
5. If MySQL is unavailable, return HTTP 503 after the database retry policy.
6. Do not add an asynchronous Redis write queue for URL creation.
7. Populate Redis later through normal cache misses or lookups.

Database retry behavior must be:

- Maximum 2 attempts
- 1-second delay between attempts
- 2-second database timeout per attempt

### 8. Implement Retry, Circuit Breaker, and Rate Limits

**Maps to:** REQ-014, REQ-015, REQ-016

1. Apply 3 Redis attempts within a total 10-second retry window.
2. Use 1-second Redis connect/read/write timeouts.
3. Use exponential backoff with jitter.
4. Open the Redis circuit after 5 failures within 10 seconds.
5. Limit Redis-triggered database fallback to 10 concurrent operations.
6. Limit database fallback operations to 2 attempts with 2-second timeouts.
7. Stop Redis retries after the retry window expires.
8. Resume normal cache-aside behavior after Redis recovery.
9. Implement per-key single-flight cache population.
10. Limit cache population to 50 Redis writes per second.

These limits protect MySQL from a Redis outage becoming a thundering herd.
They must be unit-tested or integration-tested independently of Docker
failover tests.

### 9. Implement Cache Invalidation

**Maps to:** REQ-021

1. Update soft-delete and restore flows in `UrlManagementService`.
2. Complete the database transaction before Redis invalidation.
3. On Redis invalidation failure, queue a bounded retry rather than rolling
   back the successful database operation.
4. Retry invalidation with bounded attempts.
5. Keep an application-visible invalidation retry record or in-memory retry
   queue.
6. Invalidate the local redirect cache, if a local cache remains.

URL creation cache writes do not require a background retry queue. The later
lookup flow is responsible for cache population.

### 10. Configure Security and Secrets

**Maps to:** REQ-022

1. Add Redis password variables to Docker Compose.
2. Add `REDIS_PASSWORD=replace-with-a-strong-redis-password` to
   `.env.example`.
3. Keep real Redis credentials only in local `.env`.
4. Configure Redis and Sentinel containers from environment variables.
5. Use one shared password for initial development.
6. Keep TLS disabled for local Docker development.
7. Keep MySQL, Redis, and Sentinel ports private except for the existing
   application-facing Nginx port.
8. Do not expose Redis or Sentinel ports publicly.

Production ACL separation and TLS are explicitly deferred.

### 11. Add Health, Logs, and Operational Visibility

**Maps to:** REQ-023

1. Add Redis Docker health checks.
2. Add Sentinel Docker health checks.
3. Verify primary reachability and replica connectivity.
4. Log Redis connection failures, reconnections, and primary changes.
5. Log Sentinel discovery changes and failover events.
6. Make application Redis errors visible in Spring logs.
7. Document basic role and replication inspection commands.

No Prometheus, Grafana, or external monitoring stack is required.

### 12. Implement Backup and Restore Procedure

**Maps to:** REQ-024

1. Use RDB snapshots and AOF on all Redis nodes.
2. Mount persistent volumes.
3. Add a documented PowerShell backup procedure that copies Redis data outside
   containers.
4. Run backup operations daily.
5. Retain backups for 7 days.
6. Document restore steps as a stopped-topology operation.
7. After restore, verify:
   - primary/replica roles
   - Sentinel redirection
   - replica synchronization
   - URL mappings against MySQL

Redis backup is not the authoritative backup for URL mappings.

### 13. Add Unit and Integration Test Coverage

**Maps to:** REQ-025

1. Update `RedisServiceTest` for:
   - Redis hit
   - Redis miss
   - Redis unavailable
   - no negative cache on connection failure
   - bounded retry behavior
   - primary-only Sentinel routing
2. Update `RedirectControllerTest` for database fallback and HTTP behavior.
3. Update `UrlManagementServiceTest` for database-first creation and Redis
   cache failure behavior.
4. Add test coverage for cache invalidation queue behavior.
5. Add a standalone PowerShell script in `scripts/redis-sentinel-failover.ps1`.
6. Run Docker Compose failover scenarios sequentially.
7. Enforce a timeout on every scenario.

Test implementation must remain Docker-based and should not require Kubernetes
or a separate monitoring infrastructure.

### 14. Execute Failure and Recovery Scenarios

**Maps to:** REQ-025, REQ-026

Run these scenarios sequentially:

1. **Primary failure**
   - create and retrieve a URL
   - stop the primary
   - verify a replica becomes primary within 10 seconds
   - verify API recovery without application restart
   - verify the old primary rejoins as replica
2. **Replica failure**
   - stop one replica
   - verify writes continue while the other replica remains healthy
   - restart the replica and verify synchronization
3. **Sentinel failure**
   - stop one Sentinel
   - verify remaining Sentinels retain quorum
   - stop the primary and verify failover
4. **Split-brain prevention**
   - isolate the old primary from replicas
   - verify quorum promotion
   - verify the old primary becomes replica after recovery
   - verify no conflicting primaries remain
5. **Restart and recovery**
   - restart individual Redis containers
   - restart Redis and Sentinel containers together
   - verify data, roles, Sentinel discovery, and app recovery
6. **Database-load protection**
   - record database request counts
   - stop Redis and send lookup/write traffic
   - verify 10-concurrency and 2-attempt limits
   - verify cache population stays below 50 writes/second
   - stop MySQL and verify HTTP 503 after bounded retries

## Project Structure

Implementation is expected to affect or add the following areas:

```text
docker-compose.yml
.env.example
src/main/resources/application.properties
src/main/java/com/shreyas/url_shortner/url/service/RedisService.java
src/main/java/com/shreyas/url_shortner/url/service/UrlResolutionCache.java
src/main/java/com/shreyas/url_shortner/url/service/UrlManagementService.java
src/main/java/com/shreyas/url_shortner/url/controller/RedirectController.java
src/test/java/com/shreyas/url_shortner/url/service/RedisServiceTest.java
src/test/java/com/shreyas/url_shortner/url/controller/RedirectControllerTest.java
src/test/java/com/shreyas/url_shortner/url/service/UrlManagementServiceTest.java
scripts/redis-sentinel-failover.ps1
docs/redis-sentinel-operations.md
docs/redis-sentinel-restore.md
redis/primary/redis.conf
redis/replica/redis.conf
redis/sentinel/sentinel.conf
redis/backup/
```

Exact file names may be adjusted during implementation, but Redis topology,
application behavior, test coverage, and documentation must remain traceable
to this plan.

## Implementation Task Breakdown

The tasks below are ordered by dependency. Parallel tasks may be completed
only when they do not modify the same file.

### Phase 1: Docker topology

- [ ] T001 [Plan:1.1] Replace the `redis` service in `docker-compose.yml` with `redis-primary`, `redis-replica-1`, `redis-replica-2`, `sentinel-1`, `sentinel-2`, and `sentinel-3`.
- [ ] T002 [P] [Plan:1.2] Add Redis and Sentinel services to the `url-shortener-internal` Docker network and remove public Redis/Sentinel ports.
- [ ] T003 [P] [Plan:1.3] Add persistent Docker volumes for the Redis primary and both replicas.
- [ ] T004 [P] [Plan:1.4] Set `restart: unless-stopped` on Redis and Sentinel services.

### Phase 2: Redis persistence and authentication

- [ ] T005 [Plan:2.1] Configure AOF, RDB, `allkeys-lfu`, 256 MB memory, and primary-write safety in Redis configuration files.
- [ ] T006 [P] [Plan:2.2] Configure `requirepass` and `masterauth` for all Redis nodes.
- [ ] T007 [P] [Plan:2.3] Configure replica read-only and initial `replicaof` relationships.
- [ ] T008 [Plan:2.4] Add authenticated Redis health checks to `docker-compose.yml`.

### Phase 3: Sentinel and application discovery

- [ ] T009 [Plan:3.1] Add three Sentinel configuration entries with master `mymaster`, quorum 2, 5000 ms failure detection, and 60000 ms failover timeout.
- [ ] T010 [P] [Plan:3.2] Configure Sentinel Redis password authentication.
- [ ] T011 [P] [Plan:3.3] Add Sentinel health checks and Redis role inspection commands to `docker-compose.yml`.
- [ ] T012 [Plan:4.1] Replace direct Redis host settings in `src/main/resources/application.properties` with Sentinel master/nodes/password properties.
- [ ] T013 [P] [Plan:4.2] Add Lettuce primary-only routing and the 1-second Redis operation timeout settings.
- [ ] T014 [P] [Plan:4.3] Add `REDIS_PASSWORD` to `.env.example` and all application container environments.

### Phase 4: Cache and fallback behavior

- [ ] T015 [Plan:5.1] Refactor `src/main/java/com/shreyas/url_shortner/url/service/RedisService.java` to distinguish Redis hit, miss, and unavailable results.
- [ ] T016 [Plan:6.1] Refactor `src/main/java/com/shreyas/url_shortner/url/controller/RedirectController.java` to use Redis hit, database cache-miss lookup, and Redis-unavailable database fallback.
- [ ] T017 [P] [Plan:6.2] Update redirect cache behavior in `src/main/java/com/shreyas/url_shortner/url/service/UrlResolutionCache.java` so it cannot hide Redis or database availability changes.
- [ ] T018 [Plan:7.1] Update `src/main/java/com/shreyas/url_shortner/url/service/UrlManagementService.java` so database writes complete before Redis cache writes.
- [ ] T019 [P] [Plan:8.1] Implement Redis retry, exponential backoff, and 10-second retry-window limits.
- [ ] T020 [P] [Plan:8.2] Implement the Redis circuit breaker and 10-concurrency database-fallback limit.
- [ ] T021 [P] [Plan:8.3] Implement per-key cache single-flight behavior and a 50-writes-per-second population limit.

### Phase 5: Invalidation and observability

- [ ] T022 [Plan:9.1] Update database-delete and restore flows in `UrlManagementService.java` to invalidate Redis only after database success.
- [ ] T023 [P] [Plan:9.2] Add a bounded Redis invalidation retry queue and application-visible retry state.
- [ ] T024 [P] [Plan:11.1] Add Redis and Sentinel connection, reconnect, role, lag, and failover log messages.
- [ ] T025 [P] [Plan:10.1] Verify Docker network and secret handling meet the private-development security requirements.

### Phase 6: Backup and operations documentation

- [ ] T026 [Plan:12.1] Document daily Redis RDB/AOF backup and 7-day retention procedure in `docs/redis-sentinel-operations.md`.
- [ ] T027 [P] [Plan:12.2] Document stopped-topology Redis restore and verification in `docs/redis-sentinel-restore.md`.

### Phase 7: Tests

- [ ] T028 [Plan:13.1] Update `src/test/java/com/shreyas/url_shortner/url/service/RedisServiceTest.java` for hit, miss, unavailable, retry, and TTL behavior.
- [ ] T029 [P] [Plan:13.2] Update `src/test/java/com/shreyas/url_shortner/url/controller/RedirectControllerTest.java` for database fallback and unavailable-database behavior.
- [ ] T030 [P] [Plan:13.3] Update `src/test/java/com/shreyas/url_shortner/url/service/UrlManagementServiceTest.java` for database-first writes and Redis cache failure.
- [ ] T031 [Plan:13.4] Add `scripts/redis-sentinel-failover.ps1` with sequential primary, replica, Sentinel, split-brain, restart, and database-load scenarios.

### Phase 8: Verification

- [ ] T032 [Plan:14.1] Run the primary-failure scenario and verify promotion within 10 seconds.
- [ ] T033 [P] [Plan:14.2] Run the replica-failure and restart scenarios.
- [ ] T034 [P] [Plan:14.3] Run the Sentinel-failure and split-brain scenarios.
- [ ] T035 [Plan:14.4] Run database-load and database-outage scenarios and verify HTTP 503, concurrency, and cache-rate limits.
- [ ] T036 [Plan:26.1] Complete the verification checklist and record Redis/Sentinel role changes, application recovery, and observed RTO.

## Requirement IDs

Because the final specification contains requirements without explicit
`REQ-XXX` identifiers, the following IDs are assigned by section for traceability.

| REQ ID | Requirement |
|---|---|
| REQ-001 | Docker topology with 1 Redis primary |
| REQ-002 | Docker topology with 2 Redis replicas |
| REQ-003 | AOF persistence with every-second synchronization |
| REQ-004 | RDB snapshots and persistent volumes |
| REQ-005 | 256 MB Redis memory limit and allkeys-lfu |
| REQ-006 | 3 Sentinel containers and quorum 2 |
| REQ-007 | 5-second failure detection and 60-second failover timeout |
| REQ-008 | Automatic promotion and old-primary replica recovery |
| REQ-009 | Lettuce and Spring Sentinel master discovery |
| REQ-010 | Primary-only application reads and writes |
| REQ-011 | Automatic application reconnect without restart |
| REQ-012 | Redis operation state must distinguish hit, miss, and failure |
| REQ-013 | Cache-miss and Redis-unavailable behavior |
| REQ-014 | Redis bounded retry and timeout policy |
| REQ-015 | Database fallback overload protection |
| REQ-016 | Database-first URL creation |
| REQ-017 | HTTP 503 behavior when MySQL is unavailable |
| REQ-018 | Database source-of-truth and Redis one-hour cache |
| REQ-019 | Primary-write safety using replica lag settings |
| REQ-020 | Private Docker network and container restart policy |
| REQ-021 | Database transaction followed by Redis invalidation |
| REQ-022 | Redis password and environment secrets handling |
| REQ-023 | Health checks, logs, and operational visibility |
| REQ-024 | Daily Redis backup with 7-day retention and restore procedure |
| REQ-025 | PowerShell Docker integration and unit test scenarios |
| REQ-026 | 10-second failover acceptance threshold |

## Requirement Mapping

| REQ ID | Description | Plan Items | Implementation Evidence |
|---|---|---|---|
| REQ-001 | Redis primary topology | 1, 2 | `docker-compose.yml`, Redis primary configuration |
| REQ-002 | Redis replicas | 1, 2 | `docker-compose.yml`, replica configuration |
| REQ-003 | AOF persistence | 2, 12 | Redis configuration and persistent volumes |
| REQ-004 | RDB backup | 2, 12 | RDB settings, backup procedure |
| REQ-005 | Redis memory safety | 2, 8 | 256 MB limit, `allkeys-lfu`, rate limits |
| REQ-006 | Sentinel quorum topology | 1, 3 | Three Sentinel services and quorum settings |
| REQ-007 | Failure detection and failover timeout | 3, 14 | Sentinel settings and failover tests |
| REQ-008 | Automatic promotion | 3, 14 | Sentinel configuration and split-brain test |
| REQ-009 | Spring/Lettuce discovery | 4 | Sentinel application properties/configuration |
| REQ-010 | Primary-only routing | 4, 6 | Lettuce primary routing and redirect flow |
| REQ-011 | Automatic reconnect | 4, 14 | Lettuce discovery and restart tests |
| REQ-012 | Redis result state | 5, 6 | `RedisService.java`, redirect behavior |
| REQ-013 | Cache miss/failure behavior | 5, 6 | Redirect database fallback |
| REQ-014 | Redis retry policy | 8 | Retry and timeout configuration |
| REQ-015 | Database fallback protection | 8, 14 | Circuit breaker, concurrency limit, load test |
| REQ-016 | Database-first creation | 7 | `UrlManagementService.java` |
| REQ-017 | Database unavailable HTTP 503 | 7, 14 | API error behavior and database-outage test |
| REQ-018 | Database authority and cache TTL | 6, 7, 9 | Cache-aside and invalidation behavior |
| REQ-019 | Replica write safety | 2 | Redis primary-write settings |
| REQ-020 | Private Docker network and restart | 1 | Docker Compose network and restart policy |
| REQ-021 | Cache invalidation | 9 | Delete/restore invalidation retry flow |
| REQ-022 | Secrets and authentication | 10 | `.env.example`, Redis and Sentinel password config |
| REQ-023 | Health and logs | 11 | Docker health checks and application logs |
| REQ-024 | Backup and restore | 12 | Backup, restore, and verification procedure |
| REQ-025 | Automated and manual tests | 13, 14 | Unit tests and PowerShell failover script |
| REQ-026 | 10-second primary failover | 14 | Primary-failure test acceptance threshold |

## Verification Checklist

Before implementation is considered complete:

- [ ] One Redis primary, two replicas, and three Sentinels are running.
- [ ] Redis and Sentinel ports are private.
- [ ] Sentinel promotes a replica within 10 seconds.
- [ ] The old primary rejoins as a replica.
- [ ] The application reconnects without restart.
- [ ] One replica failure does not stop writes.
- [ ] One Sentinel failure leaves quorum intact.
- [ ] Redis data survives supported restarts.
- [ ] Database remains authoritative.
- [ ] Redis TTL is 1 hour for cache entries.
- [ ] URL creation succeeds through the database when Redis is unavailable.
- [ ] Redis unavailable reads fall back to MySQL.
- [ ] Redis/database failures produce visible and bounded responses.
- [ ] Database fallback concurrency stays at or below 10.
- [ ] Cache population stays at or below 50 writes/second.
- [ ] Redis invalidation failures are retried without database rollback.
- [ ] Daily backup and 7-day retention procedures are documented.
- [ ] No Redis or Sentinel password is committed to Git.
