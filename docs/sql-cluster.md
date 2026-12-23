# Phase 2 · Isolated MySQL cluster

Run these PowerShell commands from the project root. This lab has no public SQL listener. It uses the MySQL 8.4.13 image and its bundled MySQL Shell 8.4.10. The .env admin password is for an isolated development system only. Do not reuse it for application connections.

## First deployment

```powershell
$cluster = @('compose','-f','compose.mysql-ha.yaml')
docker @cluster up -d --wait db1 db2 db3
docker @cluster run --rm --no-deps mysqlsh init
docker @cluster run --rm --no-deps mysqlsh status
docker @cluster up -d recovery
```

Stop on failure. Expect three ONLINE members with the same executed transaction history after catch-up, one PRIMARY and two read-only SECONDARY members. A TCP or local SQL health check by itself proves neither group membership nor writability. The topology volume records member UUIDs and group identity only. Later application commissioning additionally requires Router bootstrap, migrations and schema validation.

The image's timezone import produced five unrelated transactions on each initial lab volume. The fresh configuration skips that optional import and uses UTC. The initializer checks for empty application schemas, empty executed GTIDs, distinct identities and valid instance configuration. Never delete or reset transaction history to pass this check. If initialization stops after creating the group but before saving identities, inspect the existing group and metadata manually. Do not reinitialize.

## Existing deployments

Start the three database services and recovery service with the existing volumes. Never run first-time provisioning to repair an outage. A single failure leaves elections to Group Replication. Check the returning member for ONLINE state and verify its role. Do not switch back to a preferred host.

```powershell
docker @cluster run --rm --no-deps mysqlsh status
docker @cluster logs --tail 30 recovery
docker @cluster run --rm --no-deps mysqlsh test-selection
```

The watcher never forces quorum. If three reachable known members are OFFLINE, the watcher checks transaction containment and required retained logs, then asks Shell to dry-run recovery before rebooting the group. Startup retries may delay this operation. The 30-second election objective applies to a surviving majority. For a manual retry of the same guarded checks, use `docker @cluster run --rm --no-deps mysqlsh recover` when no other operation holds the topology lock.

If identities differ, logs are missing, histories diverge or any member is unreachable after a complete outage, keep writers fenced. Preserve volumes, collect member status and logs and investigate with the administrator. Do not force bootstrap, reset GTIDs or clone. If Docker network reconnection leaves every member without a majority, first confirm network reachability and inspect every member's view. In this disposable lab only, a coordinated restart of all three nodes can convert stale connections to a complete outage for the guarded procedure. Verify history and committed records before allowing traffic again.

## Database-only drills

Run individually on the disposable three-member deployment before application traffic. The scripts use a separate ha_drill schema, preserve markers and verify all copies after each test. A failed drill requires inspection before continuing.

```powershell
.\scripts\sql-cluster-drill.ps1 -Drill Election
.\scripts\sql-cluster-drill.ps1 -Drill Partition
.\scripts\sql-cluster-drill.ps1 -Drill Restart
.\scripts\sql-cluster-drill.ps1 -Drill NoQuorum
```

- Initial db1 primary and both secondaries held the same GTID intervals. A second init retained the group.
- Election moved the writer from db1 to db2. A committed majority probe took 2.649 seconds from injection. The returning member caught up without failback.
- Isolating db2 moved writes to db3 in 22.180 seconds. The minority probe did not commit. All copies agreed after automatic rejoin.
- Full restart with db3 held back kept db1 and db2 read-only. Returning db3 allowed the watcher to recover the complete group including the pre-outage probe.
- Synthetic GTID comparisons tested equivalent histories, a unique latest seed, incomparable histories and a missing log range with the actual MySQL comparison function. This check does not deliberately corrupt a live replica.

These checks measure database behavior only. Additional HTTP and Router drills remain mandatory. Stop the isolated project with `docker @cluster stop` to retain member data and topology evidence.
