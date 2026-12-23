# Phase 4 · Flyway schema ownership

Flyway records the versions and checksums of executed SQL in `flyway_schema_history`. A single short-lived container applies pending versions through a primary Router connection. Each Spring Boot instance checks its entity mappings when persistence initializes. Schema changes belong in a new migration.

## Deployment order

Start with the [verified Phase 3 Routers](sql-routers.md). Run from the project root in PowerShell and stop if any command exits nonzero.

```powershell
$ha = @('compose','-f','compose.mysql-ha.yaml')
docker @ha build flyway
docker @ha run --rm --no-deps schema-admin prepare
docker @ha run --rm --no-deps flyway migrate
docker @ha run --rm --no-deps schema-admin runtime
docker @ha run --rm --no-deps flyway validate
docker @ha run --rm --no-deps schema-admin verify
```

- The one-shot admin task creates the database and a migration account with schema-specific privileges. For an existing deployment, restore the application tables, data and Flyway history into an empty target before running migrate. The selected deployment starts fresh.
- [SchemaJob](../src/main/java/com/shreyas/url_shortner/migration/SchemaJob.java) runs the application's packaged Flyway libraries and scans the application's JPA entities. It loads no web controllers or scheduled jobs. The migration password is mounted read-only. Baseline and clean are disabled. The validate command leaves pending versions unapplied and returns a failure if any remain.
- The runtime task grants table-level data access after migration checks. The runtime account can read history but cannot modify it. The reporting account remains separate. Do not expose the secret volumes or reuse the administrative login in the app. The lab requires encrypted JDBC connections. Outside the isolated lab configure VERIFY_IDENTITY with trusted certificates covering each Router hostname.
- Rebuild the migration image after adding new versioned SQL. Inspect a failed migration before retrying. MySQL DDL may already have committed. Keep traffic disabled, retain the failing history and restore a verified backup to separate storage if required. Never automatically clean, repair or baseline a failed database.

## Upgrade rehearsal

The [rehearsal overlay](../compose.sql-upgrade.yaml) uses separate credentials and the `urlupgrade` database. It never imports into `url_db`. For the first run only, supply the trusted Phase 1 application-only V7 dump created with GTID export disabled. The loader refuses a populated target.

```powershell
.\scripts\sql-schema-drill.ps1 -Snapshot 'target\sql-baseline\<run-id>\url_db.sql'
```

For the already restored lab, omit the snapshot.

```powershell
.\scripts\sql-schema-drill.ps1
```

The drill checks the complete small fixture before and after migration, compares table definitions and version checksums with the fresh path, checks role permissions and requires zero applied migrations on repeat. Its full-table fingerprint is for disposable test data only.

## Recorded evidence

| Check | Observation |
|---|---|
| Fresh application database | V1–V9 through 6446 to db3. All five business tables empty. |
| Validation of the restored V7 copy before migration | Failed as expected, identifying V8 and V9 as pending. |
| V7 to V9 upgrade | Exactly 2 migrations, then 0 on repeat. All table definitions and history checksums matched the fresh path. |
| Data preservation | Fingerprints unchanged for 3 users, 32 URLs and 4 refresh tokens. |
| Hibernate validation | Four mapped entities loaded successfully on both paths. |
| Permissions and routing | Runtime grants checked. All ten Router listeners passed and the reporting login was denied INSERT. |
| Java regression suite | 94 passed with application Flyway disabled against the separate baseline test dependencies. |

[V8](../src/main/resources/db/migration/V8__create_url_idempotency.sql) stores per-user request keys and successful responses independently of the URL row. [V9](../src/main/resources/db/migration/V9__create_redis_invalidation_outbox.sql) stores case-sensitive invalidation events, lease tokens and retry times. Phases 7 and 8 will supply their application behavior.

The legacy Compose file still targets standalone MySQL. A newly empty standalone schema now needs preprovisioning before starting the app. Phase 5 wires the apps to the cluster and runtime login. Phase 6 will enforce the commissioning record and deferred startup. This job alone does not authorize traffic.
