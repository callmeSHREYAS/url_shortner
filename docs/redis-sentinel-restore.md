# Redis Sentinel Restore Procedure

## Scope

Restore Redis data only after MySQL has been verified as authoritative. Redis
restoration is optional because URL mappings can be rebuilt from MySQL.

## Stop the topology

Stop Redis and Sentinels while applications remain stopped:

```powershell
docker compose stop app1 app2 app3 app4 app5 sentinel-1 sentinel-2 sentinel-3 `
  redis-primary redis-replica-1 redis-replica-2
```

## Choose a backup

Select a backup directory containing primary and replica `/data` archives.
Keep the directory private because Redis snapshots may contain cached mappings.

## Restore

Copy the primary backup into the primary volume by temporarily starting only
the primary without the normal sentinel topology:

```powershell
docker compose rm -f redis-primary
docker compose up -d redis-primary
# Copy the verified /data archive into redis-primary after the container is stopped.
docker compose stop redis-primary
docker cp "<backup-dir>\primary" redis-primary:/data
```

The exact copy command must target the container volume without overwriting a
newer database-authoritative mapping.

Then start replicas and Sentinels:

```powershell
docker compose up -d redis-replica-1 redis-replica-2 sentinel-1 sentinel-2 sentinel-3
docker compose start redis-primary app1 app2 app3 app4 app5
```

## Verification

Verify:

1. The Sentinel master is reachable.
2. One replica is promoted only if the primary is unavailable.
3. Both replicas report synchronization.
4. Redis data contains only mappings that match MySQL.
5. The application redirects correctly.

```powershell
docker compose exec sentinel-1 redis-cli -p 26379 SENTINEL get-master-addr-by-name mymaster
docker compose exec redis-primary redis-cli ROLE
docker compose exec redis-replica-1 redis-cli INFO replication
docker compose exec redis-replica-2 redis-cli INFO replication
```
