# Operating MySQL for the URL shortener

Run PowerShell from the repository root. Use Docker Desktop with Linux containers, Compose v2 or newer, and enough memory for five JVMs and three database servers. The drills also require Node 22+ and a free 172.29.247.0/24 subnet. Stop at the first nonzero exit. Avoid printing expanded Compose configuration because it contains secrets.

## What changed

On `before-db-replication` at `1118541`, plain `docker compose up --build` used one file. Both configuration checks passed. Only k6 used a profile. All five environment overrides selected root on mysql:3306 with TLS disabled. Spring Boot has one auto-configured datasource. The environment overrides the local development defaults in application.properties. There was no reporting pool, click column or separate schema loader on this branch.

- `docker-compose.yml` pins MySQL Server 8.4.13 with bundled Shell 8.4.10 and Router 8.4.10. Only Routers join both networks. Their application-side IPs are reserved at .31 through .35 and mapped locally by service name in all five apps. This prevents DNS delays when a stopped Router is absent from Docker DNS and avoids cached addresses pointing at different Routers. db1–db3 each have private storage, GTIDs, binary logs, unique server IDs and persistent server UUIDs. The admin profile contains two one-shot jobs.
- `ops/mysql/cluster.py` checks empty members, creates linksCluster and adds each secondary incrementally. It provisions url_app with DML privileges on url_db and five separate Router accounts. Repeated init checks existing metadata. Partial setup needs inspection. Never erase a volume to retry.
- `ops/mysql/router.sh` finds a writer during bootstrap. Each Router retains its configuration, keyring and dynamic member list. SQL health checks verify a writable connection. Only 6446 is used. If a client races the first metadata refresh and the listener stays closed despite a reachable writer, the startup probe lets Docker restart that Router. `.gitattributes` keeps Linux line endings.
- `SchemaJob.java` uses the existing Flyway dependency and V1–V7 migrations once via a Router. In Compose, automatic Flyway and Hibernate DDL are disabled on all apps. Run the migration job before deploying future schema changes.
- `.env.example` adds MYSQL_APP_PASSWORD. Use independent random values. Keep the same secrets on restarts. Changing environment variables alone does not rotate stored credentials.
- `GlobalExceptionHandler.java` maps unavailable database resources to the existing HTTP 503 response format. A broken commit can have an unknown outcome. Check the owner, code and destination in MySQL before considering another write. There is no automatic application write replay.
- `scripts/mysql-ha.mjs` exercises actual HTTP requests, sockets and replicated data in an isolated project. The README describes first start.

## First start and status

Use the [fresh installation sequence](../README.md#2-start-the-complete-stack) only with empty dedicated volumes. The initial wait for five Routers verifies provisioning. Once commissioned, apps can start with any working Router. The admin jobs stay stopped during normal operation.

```powershell
docker compose --profile admin config --services
docker compose ps
docker compose run --rm cluster status
```

For the SQL check, pipe the following into any running member. The status job tries db1 first and can use a surviving member.

```powershell
@'
SELECT member_host,member_role,member_state FROM performance_schema.replication_group_members ORDER BY member_host;
SELECT @@hostname,@@read_only,@@super_read_only,@@max_connections;
'@ | docker compose exec -T db2 sh -ec 'MYSQL_PWD=$MYSQL_ROOT_PASSWORD mysql -uroot'
docker compose exec -T router1 tail -n 30 /router/instance/log/mysqlrouter.log
docker compose logs --tail 30 app1
```

Expect one ONLINE PRIMARY with both flags zero and two ONLINE SECONDARY members with both flags one. Local database health only checks SQL availability. A failed Router with an unchanged primary indicates a path failure. A changed PRIMARY indicates an election. TCP connections from the JVM to port 6446 identify its Router. SQL hostname only identifies the backend.

| App | New connection order |
| --- | --- |
| app1 | 1 → 2 → 3 → 4 → 5 |
| app2 | 2 → 3 → 4 → 5 → 1 |
| app3 | 3 → 4 → 5 → 1 → 2 |
| app4 | 4 → 5 → 1 → 2 → 3 |
| app5 | 5 → 1 → 2 → 3 → 4 |

Connector/J uses writable alternates and UTC. Healthy sessions may stay on a fallback. Both TLS legs require encryption. REQUIRED does not authenticate certificate identities. Hikari's unchanged ten connections per JVM total 50. Leave additional capacity for Router metadata, probes, replication and administration. The measured server limit was 151 sessions. Check capacity again before increasing pool sizes.

With Connector/J 9.7.0, five loopback addresses on a closed port took 0.52 seconds to fail. A TCP listener that never supplied the MySQL greeting took 12.40 seconds. Both returned SQL state 08S01. These synthetic measurements include driver startup. Apps use a 750 ms connect timeout, a 2 s socket timeout, a 14 s pool timeout and 1.5 s validation. Validation of stale sessions can extend the total HTTP request beyond the pool timeout. The one-shot migration job allows 60 s for DDL.

## Normal restart

Keep a majority available. Restart members individually, checking for three ONLINE members before proceeding to the next. For an app refresh with one Router down, target just the apps using the last command.

```powershell
docker compose restart -t 60 db2
docker compose run --rm cluster status
docker compose restart router2
docker compose up -d --wait --no-deps app1 app2 app3 app4 app5
```

## Complete outage

An unexpected loss of two members requires restoring the missing members. Never force quorum or promote a minority. If the entire group stopped, keep clients paused, verify all three original volumes and bring up all members. First inspect membership. Only when all three are reachable and the entire group is offline, run the explicit AdminAPI reboot.

```powershell
docker compose stop nginx app1 app2 app3 app4 app5
docker compose up -d --wait db1 db2 db3
docker compose run --rm cluster recover
docker compose run --rm cluster status
docker compose up -d --wait
```

Stop for investigation if Shell reports missing members or divergent histories. Never reset GTIDs, bootstrap a replacement group, or use a forced reboot.

## Failure drills

```powershell
node scripts/mysql-ha.mjs
if ($LASTEXITCODE) { throw 'MySQL HA checks failed' }
```

The script creates a unique project with fresh credentials and volumes, distinct Redis addresses and temporary loopback ports. It uses graceful Docker stops. It polls reads before a single create, removes the unique code from Redis before its first redirect, checks the destination and compares acknowledged rows including ownership and deletion state. Fresh connection tests close disposable SQL sessions between cases. Live failure tests leave pools running. Times are cumulative seconds since each stop command returned, including polling and earlier apps in that case. A successful probe cannot exclude errors between probes. HA-09 runs before the election drills and requires HTTP 503 in under 29 seconds. HA-10 checks for 50 encrypted app sessions on a single Router using fresh pools. A live pool can keep unused stale sockets until validation, so the recovery check uses real writes and redirects. Cleanup restarts stopped services and removes only the disposable project.

### Measured results

Docker Desktop on one host, 24 December 2026. Times include HTTP and test-client work. These are observations from one run. They exclude the time Docker spent stopping the services.

| ID | Observation |
| --- | --- |
| HA-01 | First Nginx write and redirect at 108.08 s from startup. Repeating setup retained the row. |
| HA-02 | All five fresh JVM pools used their preferred Router. All five mappings matched on three members. |
| HA-03 | With db2 down, app2 completed in 0.23 s. The soft delete replicated after rejoin. Both secondaries rejected the app account's update with MySQL 1290. |
| HA-04 | db1 stopped and db2 won. First success at 0.72 s, all five by 3.28 s. Router1 restarted and served a write with db1 still down. |
| HA-05 | Apps 1–5 used Routers 2, 3, 4, 5, 1 in 4.88, 3.33, 4.18, 4.92, 1.02 s respectively. db2 stayed primary. |
| HA-06 | 20/20 expected routes observed, 1.00–5.67 s per step. |
| HA-07 | Cold app1 wrote via router2 at 17.63 s. A fresh connection used the restored router1 at 25.29 s. |
| HA-08 | db2 and router1 stopped. app1 used router2 with db1 primary at 1.34 s. All five succeeded by 20.58 s including Router restart. |
| HA-09 | All Routers down produced one HTTP 503, confirmed absent in SQL at 16.22 s. After starting only router5 the first app succeeded at 6.48 s and all five by 20.54 s. |
| HA-10 | Rolling member restart and fresh app pools passed. All 50 encrypted app sessions used router5. All 52 acknowledged mappings matched on every member. Delete, restore, Nginx redirect, isolated logical restore and 94 Maven tests passed. |

The expected HA-09 response was the only failed HTTP request recorded in this run. Separately, an explicit complete-outage reboot restored three ONLINE members. Unexpected process crashes and migration of a real legacy volume remain **UNTESTED**.

## Existing data

At inspection the expected standalone volume `url_shortner_mysql-data` was absent. Older `url_shortner_mysql_data`, primary and replica volumes and separate test projects exist. Ownership and contents cannot be inferred from their names. No legacy volume was attached to a new member. The local short-code secret was present. Confirm it matches the actual deployment; the allocator migration scans existing generated codes and advances past their IDs.

For a populated installation, identify the running source with its **original** Compose project, environment and file. The following example assumes a source originally launched from 1118541 with the default project. Run the commands from the updated checkout. Keep an independent copy of the old configuration and images. Verify the volume and service owner before proceeding.

```powershell
New-Item -ItemType Directory -Force target | Out-Null
git show 1118541:docker-compose.yml | Set-Content -Encoding utf8 target/standalone.yml
$old = @('--project-directory','.','-p','url_shortner','-f','target/standalone.yml')
docker inspect mysql-url-shortner --format '{{range .Mounts}}{{.Name}} {{.Destination}}{{end}}'
docker compose @old stop nginx app1 app2 app3 app4 app5
$audit = @'
SELECT version,success FROM flyway_schema_history ORDER BY installed_rank;
SELECT COUNT(*) FROM users;
SELECT COUNT(*) FROM refresh_tokens;
SELECT COUNT(*),SUM(deleted_at IS NOT NULL) FROM urls;
SHOW CREATE TABLE urls;
SHOW CREATE TABLE users;
SHOW CREATE TABLE refresh_tokens;
SELECT id,short_code,owner_id,deleted_at FROM urls ORDER BY id LIMIT 10;
'@
$audit | docker compose @old exec -T mysql sh -ec 'MYSQL_PWD=$MYSQL_ROOT_PASSWORD mysql -uroot url_db'
docker compose @old exec -T mysql sh -ec 'umask 077; MYSQL_PWD=$MYSQL_ROOT_PASSWORD mysqldump -uroot --single-transaction --no-tablespaces --set-gtid-purged=OFF url_db > /tmp/links.sql'
docker compose @old cp mysql:/tmp/links.sql target/links.sql
docker compose @old stop -t 60 mysql
```

Pause external writers too. Record representative redirects, mixed-case aliases and deleted links before the pause. Verify InnoDB, primary keys, foreign keys, unique short codes and utf8mb4_0900_as_cs. Preserve any additional columns. Store dumps encrypted off-host with restricted access. Rehearse restoration on a fresh isolated target before final export. The drills include a restore on an isolated standalone server.

For a matching schema with valid Flyway history, run the first-start sequence only through Router readiness. Confirm the current writer and empty url_db before importing. Import once on the actual primary, then run Flyway to validate and apply any remaining migrations. For unexpected history or tables, stop and reconcile first.

```powershell
$writer = 'db1' # Replace with the confirmed PRIMARY
docker compose cp target/links.sql ${writer}:/tmp/links.sql
docker compose exec -T $writer sh -ec 'MYSQL_PWD=$MYSQL_ROOT_PASSWORD mysql -uroot url_db < /tmp/links.sql'
docker compose run --rm --build migrate
docker compose run --rm cluster status
foreach ($member in 'db1','db2','db3') {
    $audit | docker compose exec -T $member sh -ec 'MYSQL_PWD=$MYSQL_ROOT_PASSWORD mysql -uroot url_db'
}
docker compose up -d --build --wait app1 app2 app3 app4 app5
docker compose up -d --wait nginx
```

Keep public ingress blocked during verification. Compare the audits, confirm replication has caught up, check owner access and representative redirects with controlled requests, then reopen traffic. Repeat the logical export regularly against the current primary. Use the same dump and copy commands, replacing `docker compose @old` with `docker compose` and the service name `mysql` with the current writer. Replication copies mistakes, including accidental deletes. Remove temporary plaintext copies after securing backups.

## Rollback

Before any new writes, including scheduled jobs, use the original project and configuration saved above. Keep the new cluster volumes for investigation.

```powershell
docker compose stop nginx app1 app2 app3 app4 app5
docker compose stop router1 router2 router3 router4 router5
docker compose stop -t 60 db1 db2 db3
docker compose @old up -d --wait mysql zookeeper1 sentinel-2 sentinel-3
docker compose @old up -d --wait app1 app2 app3 app4 app5 nginx
```

In a separate disposable project, the original Compose configuration reopened a synthetic standalone volume. The five apps started, MySQL showed one preserved mapping at V7 and Nginx returned HTTP 302 to its original destination. The rehearsal used isolated names, ports and a private subnet.

After any new writes, keep traffic and jobs paused, back up the new primary and reconcile all changes into an isolated compatible restore first. Verify counts, mappings, deletes, owners and credentials again before switching. Never run both databases as independent writers.

