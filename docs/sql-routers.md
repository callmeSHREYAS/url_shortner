# Phase 3 · MySQL Router lab

Use [the Phase 2 cluster](sql-cluster.md) in the `urlsqlha` Compose project. The five internal DNS names are router1 through router5. Each exposes classic MySQL on 6446 for primary connections and 6447 for secondary-only reporting. No host ports are published. Apps still use their previous deployment until Phase 5.

## Deploy from the project root

Run one line at a time in PowerShell and stop on error. First provisioning expects three ONLINE members. The pinned Router image is 8.4.10.

```powershell
$cluster = @('compose','-f','compose.mysql-ha.yaml')
docker @cluster run --rm --no-deps mysqlsh verify
docker @cluster run --rm --no-deps router-admin prepare
docker @cluster --profile routing up -d --wait
docker @cluster run --rm --no-deps router-admin verify
```

The one-shot admin tool discovers the primary and provisions metadata users with MySQL Shell, independent health logins and the SELECT-only `ha_report` user. It creates a permission-test table in `ha_drill` outside the application schema. Repeating preparation reuses saved credentials. Treat the reporting-secret volume, topology and all Router volumes as confidential. Never publish their contents. The lab uses a private Docker network. Verified TLS remains required outside this environment.

Each unprivileged Router uses its own named volume for bootstrap credentials, configuration, master key, keyring, logs and dynamic state. Initial registration discovers a reachable writer. A restart reads the local state and contacts available metadata servers. The startup script removes unused X protocol listeners and checks both destinations and strategies before serving. It refuses partial bootstrap state or a mismatched Router identity.

## Health and diagnosis

```powershell
docker @cluster --profile routing ps
docker @cluster exec -T router1 bash /ops/router.sh primary
docker @cluster exec -T router1 bash /ops/router.sh reporting
docker @cluster exec -T router1 tail -n 30 /router/instance/log/mysqlrouter.log
docker @cluster run --rm --no-deps router-admin verify
```

The two health commands open fresh connections. Zero exit means the expected read-only flags matched. Only the primary probe determines Docker health. Verification cross-checks the elected writer, secondary rotation, unique registration IDs and master keys, generated routing sections, group identity and active metadata addresses. It verifies reporting grants and expects MySQL error 1142 when attempting an insert through the primary inside a rolled-back transaction. No reporting endpoint is added.

For individual recovery use `docker @cluster restart router1`, then repeat both probes. For a configuration rollback stop only the affected Router and restore its own known-good configuration with the matching identity and keyring. Preserve the member volumes. If registration or files disagree, inspect the metadata and volume before proceeding. Do not force bootstrap or copy another Router's state.

## Recorded restart drill

Run [the drill](../scripts/sql-router-drill.ps1) only in this isolated lab. It interrupts the current writer and restarts each Router in sequence. It restores the stopped member in a finally block and waits for all three membership views to converge.

```powershell
.\scripts\sql-router-drill.ps1
```

The completed run started with db2 primary. While db2 was stopped, db3 was elected and db1 was the only secondary. After db2 returned, db3 remained primary. The table records fresh connections after each Router restart. The last column records four additional connections after the group recovered.

| Router | Registration ID throughout | 6446 with db2 offline | 6447 with db2 offline | 6447 after rejoin |
|---|---:|---|---|---|
| router1 | 1 | db3 | db1 | db2, db1, db2, db1 |
| router2 | 5 | db3 | db1 | db2, db1, db2, db1 |
| router3 | 3 | db3 | db1 | db2, db1, db2, db1 |
| router4 | 4 | db3 | db1 | db2, db1, db2, db1 |
| router5 | 2 | db3 | db1 | db2, db1, db2, db1 |

All five primary routes rejected reporting inserts before, during and after the outage. The following excerpts from the per-volume logs omit thread IDs. Times use the container clock on 2026-12-23.

```text
router1 12:44:29 Connected with metadata server running on db3:3306
router2 12:44:31 Connected with metadata server running on db3:3306
router3 12:44:32 Connected with metadata server running on db3:3306
router4 12:44:34 Connected with metadata server running on db3:3306
router5 12:44:35 Connected with metadata server running on db3:3306
```

After the restart drill, all five containers were recreated with the original volumes. The same registration IDs remained. Each 6446 listener reached db3 and every 6447 listener alternated between db2 and db1. The reporting INSERT checks again returned permission denied.

These are Router-level T1, T3, T5 and T8 checks. JDBC fallback, the five-second app recovery objective, reporting-pool isolation and HTTP load tests still require the later application phases.
