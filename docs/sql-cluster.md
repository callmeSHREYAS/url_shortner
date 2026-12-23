# Phase 2 · Isolated MySQL cluster

Run these PowerShell commands from the project root. This lab has no public SQL listener. It uses the MySQL 8.4.13 image and its bundled MySQL Shell 8.4.10. The .env admin password is for an isolated development system only. Do not reuse it for application connections.

## First deployment

```powershell
$cluster = @('compose','-f','compose.mysql-ha.yaml')
docker @cluster up -d --wait db1 db2 db3
docker @cluster run --rm --no-deps mysqlsh init
docker @cluster run --rm --no-deps mysqlsh verify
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

## How to interpret a timed-out write

DB-02 prohibits a minority from committing while isolated. APP-01 allows a pending operation to complete once quorum returns. A three-second client timeout alone proves neither a commit nor a rollback.

1. Before disconnection, commit one unique control row and confirm it on all members.
2. Attempt a distinct keyed write through each isolated member's local socket. Fail the drill on any successful acknowledgement. Track only client timeouts as uncertain. An explicit rejection must leave no row.
3. While the network is still disconnected, open independent local sessions and read committed rows without waiting for group synchronization. Each isolated member must see only the control row for this run.
4. After reconnecting, wait for all three views to agree on one ONLINE writer. A returning member can briefly report the old primary. Verify that the surviving majority's election stands.
5. Query each uncertain operation ID on the agreed primary. A single matching row is a delayed completion. Do not repeat the insert. Verify identical results on both secondaries and retain the original control row and any acknowledged majority write.

The lab uses a primary key per probe. Phase 7 must apply the approved 24-hour user-scoped idempotency contract to real creation requests. The three-second HTTP deadline and HTTP 503 response belong to Phase 6.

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
- In the full partition drill with marker `2a3fceb7717d4c8a8a96a371320a1db9`, db1 timed out and db2 and db3 rejected their inserts. Each local read saw only the original marker. After reconnection, the db1 operation appeared once and all three copies agreed. No insert was retried.
- Synthetic GTID comparisons tested equivalent histories, a unique latest seed, incomparable histories and a missing log range with the actual MySQL comparison function. This check does not deliberately corrupt a live replica.

### Reconciliation verification

| Drill marker | Isolated read | Recovered group |
|---|---|---|
| `acfa84f6e64841068b2152637ce728fb` | db2 timed out and exposed only the control row | db3 accepted the majority probe after 22.060 seconds. The old db2 operation was absent. All three agreed on db3. |
| `548ce6fe51e54490bca299b07b94ad4f` | db1 and db2 rejected writes. db3 timed out. All three exposed only the control row. | The db3 operation appeared once. No rejected operation appeared. All three agreed on db3. |

After both drills, `mysqlsh init` reused the existing group. The read-only `mysqlsh verify` command checked the persisted server and group identities, effective GTID and logging settings, server IDs, advertised hosts, access flags and all three membership views. All members reported the same executed transaction set at that checkpoint.

```text
25ea0850-fec4-11f1-a9fc-26e8dfa3a0fb:1-19
3a2f8c1e-fec4-11f1-914d-26e8dfa3a0fb:1-186:1000077-1000082
```

The final full restart preserved marker `7165e5d7db944ea68b39d9e6ada9dd2f`. With db3 withheld, both available nodes stayed read-only. After all three returned, the watcher restored the group and verification found db1 writable and db2 and db3 read-only with matching histories. The full restart has no surviving primary to retain.

These checks measure database behavior only. Additional HTTP and Router drills remain mandatory. Stop the isolated project with `docker @cluster stop` to retain member data and topology evidence.
