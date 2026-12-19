# Redis Sentinel Operations

## Purpose

This document explains how to inspect and recover the one-primary,
two-replica Redis topology. URL mappings remain authoritative in MySQL.
Redis and Sentinel use the private `url-shortener-internal` Docker network.

Sentinel monitors the fixed primary IP `172.30.250.10` because Docker container
names were not reliable during primary shutdown. Replicas use fixed IPs
`172.30.250.11` and `172.30.250.12`. Sentinel remains the source of truth for
the elected primary, so application clients continue discovering
`mymaster` through Sentinel nodes.

## Start the topology

Add `REDIS_PASSWORD` to the local `.env` file, using a strong local value.
Do not commit `.env`.

```powershell
docker compose up -d
```

## Verify primary and replica roles

Use the password from `.env` or the environment without printing it:

```powershell
docker compose exec redis-primary redis-cli ROLE
docker compose exec redis-replica-1 redis-cli ROLE
docker compose exec redis-replica-2 redis-cli ROLE
docker compose exec redis-primary redis-cli INFO replication
```

Sentinel reports the currently elected primary:

```powershell
docker compose exec sentinel-1 redis-cli -p 26379 SENTINEL get-master-addr-by-name mymaster
docker compose exec sentinel-1 redis-cli -p 26379 SENTINEL master mymaster
```

## Inspect replication and persistence

Useful Redis commands:

- `INFO replication` checks role, connected replicas, and replication state.
- `INFO memory` checks current memory use.
- `INFO persistence` checks AOF and RDB state.
- `ROLE` distinguishes primary and replica containers.
- `SENTINEL master mymaster` reports Sentinel's current primary state.

## Primary failover

Stop the primary container:

```powershell
docker compose stop redis-primary
```

One replica should be promoted within 10 seconds. Confirm with:

```powershell
docker compose exec sentinel-1 redis-cli -p 26379 SENTINEL get-master-addr-by-name mymaster
```

The application should reconnect through Lettuce Sentinel discovery without a
restart. The old primary rejoins as a replica when restarted:

```powershell
docker compose start redis-primary
docker compose exec redis-primary redis-cli ROLE
```

## Logs

Inspect Redis, Sentinel, and application logs:

```powershell
docker compose logs redis-primary redis-replica-1 redis-replica-2
docker compose logs sentinel-1 sentinel-2 sentinel-3
docker compose logs app1 app2 app3 app4 app5
```

Do not include the Redis password in copied log output.

## Backup

Redis uses AOF plus RDB snapshots. Redis is a cache; MySQL is the authoritative
backup source for URL mappings.

Run the backup procedure daily and retain snapshots/AOF archives for 7 days:

```powershell
$date = Get-Date -Format "yyyyMMdd-HHmmss"
New-Item -ItemType Directory -Force "redis-backups/$date" | Out-Null
docker compose exec -T redis-primary redis-cli BGSAVE
docker cp redis-primary:/data ".\redis-backups\$date\primary"
docker cp redis-replica-1:/data ".\redis-backups\$date\replica-1"
docker cp redis-replica-2:/data ".\redis-backups\$date\replica-2"
```
