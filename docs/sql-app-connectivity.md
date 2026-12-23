# Phase 5 · Application connectivity

## Implementation

The standalone `mysql` service and fixed application startup dependency were removed.
All five Spring Boot services now use the HA network and dedicated runtime credential:

| App | Primary order | Reporting order |
|---|---|---|
| app1 | router1 -> router2 -> router3 -> router4 -> router5 | Same five Routers through 6447 |
| app2 | router2 -> router3 -> router4 -> router5 -> router1 | Same cyclic order through 6447 |
| app3 | router3 -> router4 -> router5 -> router1 -> router2 | Same cyclic order through 6447 |
| app4 | router4 -> router5 -> router1 -> router2 -> router3 | Same cyclic order through 6447 |
| app5 | router5 -> router1 -> router2 -> router3 -> router4 | Same cyclic order through 6447 |

The primary HikariCP pool is capped at 10 connections and uses
`failOverReadOnly=false`. Existing JPA repositories and transactions continue
to use this primary datasource, including read-only transactions.

Reporting uses a separate lazy pool with a maximum of three connections and
minimum idle zero. It does not participate in JPA or transaction routing.
The reporting bean is a pool wrapper rather than a second Spring `DataSource`,
so reporting startup cannot replace or degrade the primary datasource.

## Verification

- Docker Compose configuration resolved all five app services on the HA
  `database` network and the existing application network.
- All five app containers started and became healthy.
- App1, app3 and app5 logs showed their app-specific 6447 multi-host URLs and
  successful primary HikariCP connections.
- An SQL-backed registration succeeded through Nginx.
- Cluster status confirmed db3 primary and db1/db2 secondary.
- Router verification passed all ten SQL endpoints. All reporting INSERT
  attempts were denied.
- App3 fallback passed: router3 was stopped, app3 was restarted, and a new
  SQL-backed registration succeeded through the fallback route. Router3 was
  then restored and became healthy.

## Open acceptance work

The implementation is complete, but the following remain for the next
acceptability run:

- Repeat preferred-Router fallback for app1, app2, app4 and app5.
- Exhaust the primary and reporting pools and verify caps under load.
- Exercise reporting 6447 loss independently under primary traffic.
- Repeat fallback after a primary election.

## Phase 6 · Deadlines and SQL readiness

The application now starts its HTTP/cache layer without opening SQL at context
startup. SQL-dependent API routes return 503 until a durable commissioning
record matches the configured deployment, replication-group identity, and
Flyway history. SQL readiness checks the writable primary and revalidates
Flyway checksums plus Hibernate entity mappings after startup and each recovery.
The liveness and readiness health groups are independent; reporting has its own
health path and lazy pool.

Each request shares the three-second budget forwarded by Nginx in
`X-Request-Start`. Redis uses bounded retries, redirect SQL fallback runs
synchronously under the existing concurrency guard, and URL writes are not
retried after an uncertain database failure. Nginx does not retry application
503 responses or replay sent non-idempotent methods.

### Commission a deployment

Set a stable, unique `DEPLOYMENT_ID` in `.env`. After all three members are
ONLINE, all five Routers are bootstrapped and healthy, and the migration job
has validated Hibernate mappings, provision runtime credentials and write the
commissioning record:

```powershell
docker compose -f docker-compose.yml -f compose.mysql-ha.yaml --profile admin --profile routing run --rm schema-admin prepare
docker compose -f docker-compose.yml -f compose.mysql-ha.yaml --profile admin --profile routing run --rm flyway migrate
docker compose -f docker-compose.yml -f compose.mysql-ha.yaml --profile admin --profile routing run --rm schema-admin runtime
docker compose -f docker-compose.yml -f compose.mysql-ha.yaml --profile admin --profile routing run --rm flyway validate
docker compose -f docker-compose.yml -f compose.mysql-ha.yaml --profile admin --profile routing run --rm router-admin commission
```

`router-admin commission` refuses to write the record unless all three members
are ONLINE, each of the five Router configurations and both ports pass
verification, and a recent Flyway job has validated Hibernate mappings for the
same deployment, cluster, and schema history. The Flyway job writes validation
evidence only after those checks succeed. The admin job compares that evidence
with the live Flyway history before atomically persisting the commissioning
record in the `urlsqlha-commissioning` Docker volume. Apps fail closed if the
record is missing or disagrees with the live deployment. A restored or replaced
database must pass the same checks before readiness returns.

Health endpoints:

- `/actuator/health/liveness` — process liveness only.
- `/actuator/health/readiness` — primary SQL readiness.
- `/actuator/health/reporting` — reporting connection health only.

### Phase 6 verification status

Focused Java tests pass for deadline handling, redirect outage behavior,
bounded Redis retries, gated cleanup, and SQL readiness filtering. The full
Spring context test passes with the database endpoint unreachable, demonstrating
degraded startup. Compose configuration validates.

Production-style outage drills, actual measured end-to-end three-second
latencies through Nginx, restart with the commissioned volume, schema-drift
recovery, and post-timeout outstanding-query saturation have not yet been run.
Phase 6 is implemented but remains open until those acceptance checks pass.
