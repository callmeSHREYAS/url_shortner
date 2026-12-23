# Phase 1 · Fresh MySQL baseline

Run on 23 December 2026 with disposable data. The old project volumes were neither mounted nor migrated. Use the repository root and a configured local .env. No credentials belong in the report. This records pre-cluster behavior only.

## Repeat in PowerShell

Use a clean lab project. Check for a free 172.30.250.0/24 network before starting. The override removes explicit container names and public listeners. MySQL and ZooKeeper publish dynamic loopback ports for the test JVM. Redis and app traffic stay internal. The loadtest profile runs k6 through Nginx.

```powershell
$lab = @('compose','-p','urlsqlbaseline','-f','docker-compose.yml','-f','compose.sql-baseline.yaml')
docker @lab up -d --wait mysql restore zookeeper1 redis-primary redis-replica-1 redis-replica-2 sentinel-1 sentinel-2 sentinel-3
.\scripts\sql-baseline-tests.ps1
docker @lab build app1
docker @lab up --no-build -d --wait --wait-timeout 180 nginx
docker @lab run --rm --no-deps k6 run --quiet /scripts/sql-baseline.js
docker @lab run --rm --no-deps k6 run --quiet /scripts/smoke.js
.\scripts\sql-baseline-restore.ps1
docker @lab stop
```

Stop on command failure. Keep the lab volumes. The restore script creates a unique schema per run and compares a deterministic export with the original snapshot. Local dumps below ignored `target/sql-baseline` contain private test records and can disappear on Maven clean. These are disposable rehearsal artifacts. The original application and its secret settings are unchanged.

## Results

- MySQL 8.4.13, Java 25, Connector/J 9.7.0, HikariCP 7.0.2 and Flyway 12.4.0. Maven passed 94/94 with lab endpoints supplied to the context test.
- All five app containers passed their TCP probes. Smoke passed 145/145 checks across 89 requests, zero failed requests and p95 50.32 ms. The contract run passed 21/21 checks across 19 requests, p95 838.42 ms. These different workloads are baseline observations only.
- Register 201, login and refresh 200 with token and user fields, profile 200, logout 204. Creation returned 200 with shortCode, duplicate 409, case variant 200, non-owner read 404, delete 200, deleted redirect 404, restore 200. First and repeated redirects returned 302 to the original destination in 845.55 and 837.63 ms. Expired lookup returned 404. Response shape was recorded without raw tokens. Cache origin was not instrumented.
- Restore took 1,239 ms including schema creation. The dump and re-export hashes matched. Verified 3 users, 32 links, 4 token rows and seven successful migration entries. V1–V7 checksums in order were 913217655, 503847552, 1020690580, 538244550, 1436798127, 1832243550, -1284125588.
- All four tables used InnoDB. No differences found against migration-only application columns, index definitions or foreign key targets. Each application table has an id primary key. Email, short code and token hash are unique. URL ownership and token membership reference users. Short codes use utf8mb4_0900_as_cs. The case pair and an expiring alias survived restore.
- ZooKeeper ranges by instance were APP-1 30001–40000, APP-2 50001–60000, APP-3 20001–30000, APP-4 10001–20000 and APP-5 40001–50000. Do not reuse these lab ranges as a live allocation seed.

Rollback consists of stopping only this isolated project. The local test does not establish off-host recovery, production restore time or cluster availability.
