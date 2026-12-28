# 🔗 Scalable URL Shortener

A distributed and horizontally scalable URL shortening service built with **Spring Boot, MySQL, Redis, Nginx, Docker, and k6**.

The project focuses on the **system-design challenges behind a URL shortener**, including distributed ID generation, caching, persistent storage, horizontal scaling, and load balancing.

> 🚧 **Status:** Engineering / system-design project. The architecture is continuously being improved toward production readiness.

---

## 🚀 What This Project Does

The service converts long URLs into short, shareable links.

For example:

```text
https://www.example.com/very/long/url/path
                    ↓
             http://localhost:8081/aB91xZ7
```

When a user accesses the short URL, the service resolves the short code and redirects them to the original URL.

The system is designed to handle the high-read traffic pattern normally associated with URL shorteners.

---

# ✨ Features

* 🔗 Seven-character Base62 short codes with keyed scrambling to make sequential IDs non-obvious
* 🆔 Database-backed distributed ID allocation using atomic MySQL block reservations
* ⚡ **Redis** caching for fast URL resolution
* 🚫 Negative caching for invalid short codes
* 🗄️ **MySQL** persistent storage
* 🗄️ Five MySQL Routers and a three-member InnoDB Cluster
* ⚖️ **Nginx** load balancing
* 📦 Multiple Spring Boot application instances
* 🚦 IP-based rate limiting for URL creation
* 👤 Email/password accounts with shared server-side sessions
* 🔒 URLs scoped to their signed-in owner
* ✨ Optional custom aliases and expiration timestamps
* ♻️ Soft deletion, restoration, and reserved deleted codes
* 🐳 Fully containerized development environment
* 🧪 **k6** load-testing setup
* ❤️ Spring Boot Actuator for monitoring
* 📄 Pagination for URL listing APIs
* ✅ Request and URL validation

## Accounts and link ownership

The app includes email/password signup and sign-in with BCrypt-hashed passwords and no email verification. It uses server-side sessions stored in Redis, shared by all five application instances; no JWT is issued. URL management APIs require a signed-in session and only expose links owned by that account. Redirects remain public.

New links can use an optional 3–32 character alphanumeric alias and an optional expiry time. Deleting a link marks it inactive and evicts its Redis cache entry; its unique code stays reserved. Deleted links can be restored unless they have expired. Redis caches active links for at most one hour, shortened to the remaining time until expiry.

The V4 migration preserves existing URLs and redirects. URLs created before accounts existed have a null owner and are intentionally not listed or manageable by an account; their codes remain reserved.

---

# 🏗️ System Architecture

```text
                         ┌──────────────────┐
                         │      Client      │
                         └────────┬─────────┘
                                  │
                                  ▼
                         ┌──────────────────┐
                         │      Nginx       │
                         │  Load Balancer   │
                         └────────┬─────────┘
                                  │
              ┌───────────────────┼───────────────────┐
              │                   │                   │
              ▼                   ▼                   ▼
        ┌──────────┐        ┌──────────┐        ┌──────────┐
        │  App 1   │        │  App 2   │  ...   │  App 5   │
        │ Spring   │        │ Spring   │        │ Spring   │
        │  Boot    │        │  Boot    │        │  Boot    │
        └────┬─────┘        └────┬─────┘        └────┬─────┘
             │                   │
             └─────────┬─────────┘
                       │
             ┌─────────┴─────────┐
             │                   │
             ▼                   ▼
        ┌──────────┐       ┌──────────────┐
        │  Redis   │       │ MySQL Primary│
        │  Cache   │       │ URLs + IDs   │
        └──────────┘       └──────────────┘
```

---

# 🔄 URL Creation Flow

When a client creates a short URL:

```text
Client
   │
   │ POST /api/v1/url
   ▼
Nginx
   │
   ▼
Spring Boot
   │
   ├── Validate URL
   │
   ├── Check Rate Limit
   │
   ├── Claim an ID block from MySQL (once per 10,000 generated codes)
   │
   ├── Scramble ID with shared secret
   ├── Base62 Encode to 7 characters
   │
   ├── Store URL in MySQL
   │
   ├── Store mapping in Redis
   │
   ▼
Return Short Code
```

Example:

```json
{
  "name": "Google",
  "url": "https://www.google.com"
}
```

Response:

```json
{
  "shortCode": "aB91xZ7"
}
```

---

# ⚡ Redirect Flow

The redirect path is optimized around Redis caching.

```text
GET /{shortCode}
        │
        ▼
      Redis
      /   \
    HIT   MISS
     │      │
     │      ▼
     │    MySQL
     │      │
     │      ▼
     │    Redis
     │      │
     └──────┘
        │
        ▼
 Redirect to Original URL
```

### Cache Hit

```text
Client
  │
  ▼
Nginx
  │
  ▼
Spring Boot
  │
  ▼
Redis
  │
  ▼
Original URL
  │
  ▼
HTTP Redirect
```

### Cache Miss

```text
Client
  │
  ▼
Spring Boot
  │
  ▼
Redis → MISS
  │
  ▼
MySQL
  │
  ▼
Redis SET
  │
  ▼
HTTP Redirect
```

This keeps frequently accessed URLs away from the database and reduces database load.

---

# 🧠 Distributed ID Generation

Generating short codes using a local counter becomes problematic when multiple application instances are running.

For example:

```text
App 1 → ID 100
App 2 → ID 100   ❌ Collision
App 3 → ID 100   ❌ Collision
```

Each application instance atomically claims a block of 10,000 IDs from the MySQL primary using a transaction. The database row lock serializes claims across instances; each instance then serves IDs from its local block without a database round-trip per code.

### Why allocate IDs in MySQL instead of ZooKeeper?

The earlier implementation used ZooKeeper for coordination, but this project's deployment ran a single ZooKeeper node. That made the allocator depend on a separate service whose outage could prevent new short codes from being generated. Running ZooKeeper as a highly available ensemble would address the single-node risk, but would add another cluster to operate.

MySQL already stores the URL mappings and runs as an InnoDB Cluster with primary failover. Keeping the allocator counter there puts ID reservations alongside the data they protect: a transactional update on the primary assigns disjoint ranges to concurrent app instances, and the counter participates in MySQL replication and recovery. Reserving 10,000 IDs per transaction keeps allocation database traffic low; apps use their claimed ranges locally. This simplifies the deployment and removes the separate ZooKeeper dependency, while making ID allocation dependent on MySQL primary availability.

```text
     App 1 ─────┐
     App 2 ─────┼── transactionally claim disjoint ID blocks ── MySQL primary
     App N ─────┘
```

On the first startup after migration, the allocator decodes existing seven-character codes and initializes its counter above their IDs. Keep `SHORT_CODE_SECRET` unchanged so existing generated codes can be decoded. The resulting ID is converted into a compact Base62 representation.

Example:

```text
123456
   ↓
Base62
   ↓
w7E
```

---

# ⚖️ Horizontal Scaling

The application layer runs multiple Spring Boot instances behind Nginx.

```text
                     Nginx
                       │
        ┌──────────────┼──────────────┐
        │              │              │
        ▼              ▼              ▼
      App 1          App 2          App 3
        │              │              │
        └──────────────┼──────────────┘
                       │
                 App 4 / App 5
```

This allows the application layer to scale horizontally.

Instead of:

```text
Client → One Application Instance
```

the architecture becomes:

```text
Client
   │
   ▼
Load Balancer
   │
   ├── App 1
   ├── App 2
   ├── App 3
   ├── App 4
   └── App 5
```

Because the application instances are designed to be stateless, traffic can be distributed between them.

---

# 🗄️ Database Architecture

All five Spring Boot instances use the same logical database, `url_db`. Each starts with its own Router and tries the next number on failure, wrapping from 5 to 1.

```text
Nginx ? app1 ? app5 ? router1 ? router5 (6446) ? current MySQL primary
                                                       ? replication
                                                 two secondaries
```

Reads and writes go to the primary. A majority of two can elect a new writer. Losing a Router changes the connection path without changing the writer. Each member and Router has its own persistent volume. This improves availability while write capacity remains limited to one primary.

See [MySQL operations](docs/mysql-ha.md) for migration, restart, status, rollback and automated failure drills. One Docker host remains a shared risk. Keep separate backups because deletes replicate too.

---

# ⚡ Redis Caching

Redis acts as the first lookup layer for short-code resolution.

```text
                 Short Code
                      │
                      ▼
                   Redis
                  /     \
               HIT       MISS
                │          │
                ▼          ▼
          Original URL   MySQL
                           │
                           ▼
                         Redis
```

### Why Redis?

URL shorteners are typically **read-heavy systems**.

A popular short URL may be requested many more times than it is created.

Without caching:

```text
Request
   ↓
Application
   ↓
MySQL
```

With caching:

```text
Request
   ↓
Application
   ↓
Redis
   ↓
Original URL
```

Active link entries are cached for at most one hour. If a link has an expiry time, its cache TTL is capped at the remaining time until expiry so cached redirects cannot outlive the link.

This reduces repeated database queries.

---

## Redis Sentinel

Docker Compose runs one Redis primary, two replicas, and three Sentinel processes on the internal Docker network. The Sentinels monitor `mymaster` with a quorum of two. Spring Boot uses Lettuce to discover the elected primary rather than connecting to a fixed Redis container.

Redis caches short-link lookups; MySQL remains the source of truth for URL mappings. This setup tests Redis failover on one Docker host. It is not Redis Cluster and does not protect against losing the Docker host or MySQL.

### Verify failover locally

Use only a disposable local stack: this test intentionally stops a Redis container.

1. Follow the [first start instructions](#2-start-the-complete-stack). Open `http://localhost:8081`, sign in with a test account, and create a short link. Confirm it redirects to the intended URL.
2. Ask all three Sentinels which node is primary and record the address. In PowerShell:

   ```powershell
   foreach ($sentinel in 'sentinel-1', 'sentinel-2', 'sentinel-3') {
       docker compose exec -T $sentinel sh -c 'REDISCLI_AUTH="$REDIS_PASSWORD" redis-cli --raw -p 26379 SENTINEL get-master-addr-by-name mymaster'
   }
   ```

3. Stop the Compose service for that address: `172.30.250.10` is `redis-primary`, `.11` is `redis-replica-1`, and `.12` is `redis-replica-2`. For example, if the current primary is `.10`, run `docker compose stop redis-primary`.
4. Poll the Sentinels again. Failover is confirmed only when they agree on a **different** address and `ROLE` on that Redis node returns `master`. For example, if `.11` was elected:

   ```powershell
   docker compose exec -T redis-replica-1 sh -c 'REDISCLI_AUTH="$REDIS_PASSWORD" redis-cli --raw ROLE'
   ```

5. Through Nginx, confirm that the same signed-in session still works and the existing short link still redirects to the original URL. Restart the service you stopped with `docker compose start` followed by its service name, then check that it rejoins as a replica (`ROLE` reports `slave` with a `connected` replication link). Restart the stopped service even if a check fails.

For node roles, logs, and recovery procedures, see [Redis Sentinel operations](docs/redis-sentinel-operations.md).

# 🚫 Negative Caching

The system also supports caching failed lookups.

For example:

```text
GET /doesNotExist
        │
        ▼
      Redis
        │
      MISS
        │
        ▼
      MySQL
        │
     NOT FOUND
        │
        ▼
 Cache negative result
        │
        ▼
      404
```

Without negative caching, a client repeatedly requesting the same invalid short code could continuously hit MySQL.

Negative caching helps protect the database from this type of traffic.

---

# 🚦 Rate Limiting

URL creation requests are rate-limited by client IP.

Current configuration:

```text
Maximum Requests: 10
Window:           60 seconds
```

Example:

```http
X-RateLimit-Limit: 10
X-RateLimit-Remaining: 0
Retry-After: 42
```

This helps prevent excessive URL creation requests from a single client.

---

# 🌐 API

## Accounts

```http
POST /api/v1/auth/signup
POST /api/v1/auth/signin
GET  /api/v1/auth/session
POST /api/v1/auth/signout
```

Signup and sign-in set an HTTP-only server-side session cookie. Session data is stored in Redis so any application instance can handle the next request.

## Create Short URL

Requires a signed-in session cookie.

```http
POST /api/v1/url
Content-Type: application/json
```

Request:

```json
{
  "name": "Google",
  "url": "https://www.google.com",
  "customAlias": "googlehome",
  "expiresAt": "2026-12-31T23:59:59Z"
}
```

`customAlias` and `expiresAt` are optional. Aliases must be 3–32 ASCII letters or numbers and are unique case-sensitively. The `instance` alias is reserved by an application route. Omit the alias to get a generated seven-character code; omit expiry for a link that does not expire.

Response:

```json
{
  "shortCode": "googlehome"
}
```

---

## Redirect

```http
GET /{shortCode}
```

Example:

```text
http://localhost:8081/aB91xZ7
```

The server resolves the short code and redirects the client to the original URL.

---

## Get URLs

Requires a signed-in session and returns only active links owned by that account.

```http
GET /api/v1/url?page=0&size=50
```

Supports pagination.

Maximum page size:

```text
100
```

---

## Get URL by ID

```http
GET /api/v1/url/id/{id}
```

Example:

```http
GET /api/v1/url/id/100
```

---

## Recently deleted URLs

```http
GET /api/v1/url/deleted?page=0&size=50
```

Returns the signed-in account's soft-deleted links.

---

## Delete and restore URL

```http
DELETE /api/v1/url/delete/{id}
POST /api/v1/url/restore/{id}
```

Delete sets `deleted_at` to the database's current timestamp and removes the Redis cache entry; it does not remove the row or release its short code. Restore clears `deleted_at` and clears any cached miss. Expired links cannot be restored.

---

# 🧰 Tech Stack

| Technology               | Purpose                         |
| ------------------------ | ------------------------------- |
| **Java 25**              | Application runtime             |
| **Spring Boot**          | Backend framework               |
| **Spring Data JPA**      | Database persistence            |
| **MySQL**                | Persistent storage and ID allocation |
| **Redis**                | Caching                         |
| **Spring Session**       | Shared server-side sessions     |
| **Nginx**                | Reverse proxy / load balancing  |
| **Docker**               | Containerization                |
| **Docker Compose**       | Distributed local environment   |
| **k6**                   | Load testing                    |
| **Maven**                | Build and dependency management |
| **Spring Boot Actuator** | Monitoring / health endpoints   |

The project's Maven configuration includes Spring Boot, JPA, MySQL, Redis, and Actuator dependencies.

---

# 🐳 Running Locally

## Prerequisites

Install:

* Java 25
* Docker
* Docker Compose
* Git

---

## 1. Clone the Repository

```bash
git clone https://github.com/callmeSHREYAS/url_shortner.git
```

```bash
cd url_shortner
```

---

## 2. Start the Complete Stack

**Existing installations** should follow the [migration steps](docs/mysql-ha.md#existing-data) before starting any new apps. Keep the old volume and the original short-code secret.

For a fresh installation use Docker Compose v2 or later with Linux containers. Copy `.env.example` to `.env` only if absent. Replace all placeholders. Use different random root and app passwords and keep `SHORT_CODE_SECRET` stable across deployments (at least 32 random bytes).

Run these PowerShell commands in order. Stop on the first error.

```powershell
docker compose --profile admin config --quiet
docker compose up -d --wait db1 db2 db3
docker compose run --rm cluster init
docker compose up -d --wait router1 router2 router3 router4 router5 sentinel-3
docker compose run --rm --build migrate
docker compose up -d --build --wait
```

The first two jobs create the cluster and apply the existing Flyway migrations. Applications use a limited account. Open http://localhost:8081 once Nginx is healthy. For a stopped cluster, use the [complete outage steps](docs/mysql-ha.md#complete-outage).

---

## 3. Check Running Containers

```bash
docker compose ps
```

---

## 4. View Logs

```bash
docker compose logs -f
```

For a particular service:

```bash
docker compose logs -f app1
```

---

## 5. Stop application traffic

```powershell
docker compose stop nginx app1 app2 app3 app4 app5
```

This leaves the database running. Avoid removing volumes. See [MySQL operations](docs/mysql-ha.md) before stopping every database member.

---

# 🔍 Useful Docker Commands

Check all containers:

```bash
docker ps
```

Inspect the Redis topology and current primary: see [Redis Sentinel](#redis-sentinel).

Inspect application logs:

```bash
docker logs -f url-shortner-1
```

---

# 🧪 Load Testing

The k6 scenarios exercise URL creation, redirects, and paginated listing through Nginx. Each successful iteration creates a persistent URL record, so use a non-production environment.

Follow the [first start instructions](#2-start-the-complete-stack) before running k6.

Run the default load test in the pinned k6 container (no local k6 installation required):

```bash
docker compose --profile loadtest run --rm k6
```

Choose a test by passing its script path:

```bash
docker compose --profile loadtest run --rm k6 run /scripts/smoke.js
docker compose --profile loadtest run --rm k6 run /scripts/stress.js
docker compose --profile loadtest run --rm k6 run /scripts/spike.js
docker compose --profile loadtest run --rm k6 run /scripts/soak.js
```

| Test | Profile |
|---|---|
| Smoke | 1 virtual user for 30 seconds; checks that create, redirect, and list flows work. |
| Stress | Gradually increases to 20, 50, 100, then 200 virtual users; each stage defaults to 2 minutes. |
| Spike | Ramps from 10 to 100 virtual users, holds briefly, then returns to 10 to observe sudden-load recovery. |
| Soak | Ramps from 10 to 20 virtual users and sustains 20 for 1 hour by default; use 1–3 hours to look for long-running degradation. |

Set `K6_STAGE_DURATION` to change the stress-test stage length and `SOAK_DURATION` to change the soak hold time (for example `SOAK_DURATION=3h`). The existing `K6_VUS` and `K6_DURATION` variables configure the default `load-test.js` profile. Every profile checks for a request failure rate below 1% and p95 latency below 1 second; threshold failures indicate the run did not meet those targets.

Each k6 run creates a dedicated account during setup and shares its Redis-backed session cookie across virtual users, so the authenticated URL APIs are exercised. The test account remains in the local database.

See [sample load-test results](./k6/load-test-results.md).

Create failures include their HTTP status and response body in the k6 output. To collect timestamped logs from all five app containers and print matching database errors, run:

```powershell
.\k6\collect-app-logs.ps1 -Since 30m
```

The script saves full logs under `k6/logs/`, which is ignored by Git.

---

# 📁 Project Structure

```text
url_shortner/
│
├── .mvn/
│
├── k6/
│   ├── url-workflow.js
│   ├── load-test.js
│   ├── smoke.js
│   ├── stress.js
│   ├── spike.js
│   ├── soak.js
│   ├── url-workflow.js
│   ├── load-test-results.md
│   └── collect-app-logs.ps1
│
├── nginx/
│   └── nginx.conf
│
├── src/
│   ├── main/
│   │   ├── java/
│   │   │   └── com/shreyas/url_shortner/
│   │   │
│   │   └── resources/
│   │       └── application.properties
│   │
│   └── test/
│
├── Dockerfile
├── docker-compose.yml
├── pom.xml
├── mvnw
└── mvnw.cmd
```

---

# 🧠 Important System Design Concepts Demonstrated

This project is primarily an exploration of distributed backend architecture.

### 1. Caching

```text
Application → Redis → MySQL
```

Reduces database reads.

### 2. Horizontal Scaling

```text
Nginx
 ├── App 1
 ├── App 2
 ├── App 3
 ├── App 4
 └── App 5
```

Allows the application layer to scale independently.

### 3. Shared Database

```text
App instances
      │
      ▼
    MySQL
```

All application instances read from and write to the same MySQL database.

### 4. Distributed ID Allocation

```text
App instances
      │
      ▼
MySQL primary
      │
atomic 10,000-ID range claims
```

The MySQL allocator row serializes block claims across application instances; IDs are generated locally within each claimed block.

### 5. Cache-Aside Pattern

```text
Read Redis
   │
   ├── HIT  → Return
   │
   └── MISS
         ↓
       MySQL
         ↓
      Redis SET
```

### 6. Asynchronous Processing

```text
Request
   ↓
Publish Event
   ↓
Async Consumer
   ↓
Analytics
```

### 7. Load Testing

```text
k6
 ↓
Nginx
 ↓
Multiple App Instances
 ↓
Redis / MySQL
```

---

# 📈 Scalability Roadmap

The current project demonstrates several distributed-system concepts, but there are additional improvements that can make the architecture more resilient.

## Infrastructure

* [x] Redis Sentinel in local Docker Compose
* [ ] Redis Cluster (sharding)
* [x] MySQL failover on one Docker host
* [ ] Database connection-pool tuning
* [ ] Database indexing review
* [ ] Automated backups
* [ ] Container orchestration with Kubernetes

## Reliability

* [ ] Circuit breakers
* [ ] Timeout policies
* [ ] Retry policies
* [ ] Graceful shutdown
* [ ] Health-aware load balancing
* [ ] Failure recovery

## Observability

* [ ] Prometheus
* [ ] Grafana
* [ ] Centralized logging
* [ ] OpenTelemetry
* [ ] Distributed tracing
* [ ] Application dashboards

## Security

* [ ] Move credentials to environment variables
* [ ] Secrets management
* [ ] HTTPS
* [x] Account signup/sign-in with shared server-side sessions and owner-scoped links
* [ ] Better proxy-aware IP handling
* [ ] Stronger request validation

---

# 🔐 Security Note

The Compose stack reads separate MySQL root and app passwords from the ignored `.env` file.
Do not commit `.env` or use development credentials in production.

For production deployment, use:

```text
Environment Variables
        or
Docker Secrets
        or
Cloud Secret Manager
```

and never commit production credentials to Git.

---

# 📚 What I Learned

This project helped me understand how a simple URL shortener evolves into a distributed system.

Key concepts explored:

* REST API design
* Spring Boot
* JPA and MySQL
* Redis caching
* Cache-aside pattern
* Negative caching
* Base62 encoding
* Distributed ID generation
* Database-backed ID allocation
* MySQL persistence
* Nginx load balancing
* Horizontal scaling
* Rate limiting
* Asynchronous processing
* Docker networking
* Docker Compose
* Load testing with k6
* System-design trade-offs

---

# 🎯 Future Goal

The long-term goal of this project is to evolve it from a locally distributed application into a more production-oriented system with:

```text
                 ┌─────────────────────┐
                 │       Clients       │
                 └──────────┬──────────┘
                            │
                            ▼
                    ┌───────────────┐
                    │     Nginx     │
                    │ Load Balancer │
                    └───────┬───────┘
                            │
                ┌───────────┼───────────┐
                ▼           ▼           ▼
              App 1       App 2       App N
                │           │           │
                └───────────┼───────────┘
                            │
              ┌─────────────┼─────────────┐
              ▼             ▼             ▼
            Redis       MySQL         Event Stream
            Cache       Primary            │
              │         (URLs + IDs)       ▼
              └────────────────────── Analytics
```

The focus is not simply making the API work, but understanding **how the system behaves when traffic, data, and application instances increase.**

---

# 👨‍💻 Author

**Shreyas Vartak**

GitHub: [@callmeSHREYAS](https://github.com/callmeSHREYAS)

Repository: [url_shortner](https://github.com/callmeSHREYAS/url_shortner)

---

## ⭐ If you found this project useful

Feel free to explore the repository, raise issues, or suggest improvements.

Built to learn **backend engineering + distributed systems + system design**.
