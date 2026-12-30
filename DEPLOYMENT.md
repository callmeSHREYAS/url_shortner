# URL Shortener — Architecture and AWS Deployment

This document describes the original distributed architecture of the URL shortener, the lightweight version deployed on AWS, and the steps used to make the application publicly accessible over HTTPS.

- **Repository:** [callmeSHREYAS/url_shortner](https://github.com/callmeSHREYAS/url_shortner)
- **Deployment URL:** [https://shrt.duckdns.org](https://shrt.duckdns.org)
- **Backend:** Spring Boot, Java 25, Maven
- **Database and caching:** MySQL 8.4, Redis 8.4
- **Infrastructure:** AWS EC2, Ubuntu, Docker Compose, Nginx, Duck DNS, Let's Encrypt

> The deployment URL was configured successfully during the initial deployment. Availability depends on the EC2 instance being running and DNS pointing to its current public address. This document distinguishes the deployed configuration from the distributed design and future improvements.

## Table of contents

- [1. Project overview](#1-project-overview)
- [2. Original distributed architecture](#2-original-distributed-architecture)
- [3. Current AWS architecture](#3-current-aws-architecture)
- [4. Architecture comparison and trade-offs](#4-architecture-comparison-and-trade-offs)
- [5. Step-by-step AWS deployment](#5-step-by-step-aws-deployment)
- [6. Request lifecycle](#6-request-lifecycle)
- [7. Deployment verification](#7-deployment-verification)
- [8. Troubleshooting](#8-troubleshooting)
- [9. Persistence, replication and backups](#9-persistence-replication-and-backups)
- [10. Operating the deployment and controlling costs](#10-operating-the-deployment-and-controlling-costs)
- [11. Future improvements](#11-future-improvements)
- [12. References](#12-references)

## 1. Project overview

The application creates short links that resolve to original URLs. It supports authenticated URL management, public redirects, cache-assisted lookups, and a database-backed ID allocator.

Initially, the application was accessible through a local address:

```text
http://localhost:8081/<shortcode>
```

The objective of the AWS deployment was to make it accessible from the internet through a human-readable domain and HTTPS, without exposing internal services directly:

```text
https://shrt.duckdns.org/<shortcode>
```

The application does not proxy the destination website's content. It resolves a shortcode and returns an HTTP redirect with a `Location` header; the user's browser then opens the original website directly.

## 2. Original distributed architecture

The original `docker-compose.yml` on the `main` branch implements a multi-instance architecture for experimenting with horizontal scaling, load balancing, database replication, and cache failover.

```mermaid
flowchart TB
    Client[Client] --> Nginx[Nginx load balancer]
    subgraph Apps[Application layer]
        A1[App 1]
        A2[App 2]
        A3[App 3]
        A4[App 4]
        A5[App 5]
    end
    Nginx --> A1 & A2 & A3 & A4 & A5
    subgraph Routers[MySQL routing layer]
        R1[Router 1]
        R2[Router 2]
        R3[Router 3]
        R4[Router 4]
        R5[Router 5]
    end
    A1 --> R1
    A2 --> R2
    A3 --> R3
    A4 --> R4
    A5 --> R5
    subgraph DB[MySQL InnoDB Cluster]
        P[(Primary)]
        D2[(Secondary 1)]
        D3[(Secondary 2)]
        P -->|Group replication| D2 & D3
    end
    R1 & R2 & R3 & R4 & R5 --> P
    subgraph Cache[Redis with Sentinel]
        RP[(Current Redis primary)]
        RR1[(Replica 1)]
        RR2[(Replica 2)]
        S[3 Sentinel processes]
        RP --> RR1 & RR2
        S -. Monitor and coordinate failover .-> RP & RR1 & RR2
    end
    A1 & A2 & A3 & A4 & A5 -->|Discover primary via Sentinel| RP
```

The diagram simplifies routing: each application prefers its own MySQL Router but is configured to try the other routers if needed. The elected database and Redis primaries can change during failover.

### 2.1 Components

| Component | Count | Responsibility |
| --- | ---: | --- |
| Nginx | 1 | Distributes traffic using least-connections load balancing. |
| Spring Boot | 5 | Handles URL creation, redirects, authentication and URL management. |
| MySQL InnoDB Cluster | 3 | Stores authoritative data with a writable primary and two secondary members. |
| MySQL Router | 5 | Routes database traffic to the current writable primary and provides alternative router endpoints. |
| Redis | 3 | One primary and two replicas support cached URL resolution. |
| Redis Sentinel | 3 | Monitors Redis and coordinates primary election and failover, with quorum configured as two. |
| **Total** | **20** | Long-running containers; excludes one-off administration, migrations and load tests. |

### 2.2 Database-backed ID allocator

The current implementation no longer uses ZooKeeper. ID allocation is handled by [`DatabaseIdAllocator.java`](src/main/java/com/shreyas/url_shortner/url/service/DatabaseIdAllocator.java).

- The Flyway migration `V8__create_id_allocator.sql` creates the `id_allocator` table and the `short_code` allocator row.
- Each application instance reserves a block of up to 10,000 IDs using an atomic database update inside a transaction.
- IDs from the reserved block are served from memory until the block is exhausted.
- `ShortCodeCodec` uses a keyed permutation based on HMAC-SHA256 and Base62 encoding to generate seven-character shortcodes from allocated IDs.
- The `SHORT_CODE_SECRET` must remain stable across application instances and deployments, particularly when migrating existing data.

This reduces database interactions for ID allocation and allows multiple application instances to obtain distinct ID ranges without ZooKeeper. Unused IDs from a reserved block may be skipped when an instance restarts.

### 2.3 Cache and redirect path

The redirect controller first checks the local in-process cache, then Redis, then MySQL if needed. MySQL is the authoritative source for URL mappings. The original design includes cache-aside behavior, negative caching and bounded database fallback during Redis failures.

### 2.4 Availability limitations

The original Compose architecture demonstrates service-level failover, but all containers on a single Docker host share that host as a failure domain. A host failure can take down every application, database member, router and Redis process. True machine-level or availability-zone-level resilience requires distributing services across separate infrastructure.

Replication also does not replace backups: accidental deletions and some forms of corruption may propagate to replicas.

## 3. Current AWS architecture

The first cloud deployment deliberately uses a smaller architecture: one EC2 instance, three Docker containers, and Nginx installed directly on Ubuntu. The existing distributed Compose configuration remains separate.

```mermaid
flowchart TB
    Browser[Public browser] -->|DNS lookup| DNS[Duck DNS: shrt.duckdns.org]
    DNS -. Returns public IPv4 .-> Browser
    Browser -->|HTTP 80 or HTTPS 443| SG[AWS security group]
    Admin[Administrator] -->|SSH 22 from trusted IP| SG
    subgraph EC2[AWS EC2 - Ubuntu]
        SG -->|Web traffic| Nginx[Host Nginx - TLS termination]
        SG -->|SSH| SSH[SSH server]
        Nginx -->|HTTP 127.0.0.1:8081| App
        subgraph Docker[Docker Compose network]
            App[Spring Boot - port 8081]
            MySQL[(MySQL - port 3306)]
            Redis[(Redis - port 6379)]
            App --> MySQL & Redis
            MySQL --- MV[(MySQL volume)]
            Redis --- RV[(Redis volume)]
        end
    end
    LE[Let's Encrypt] -. TLS certificate managed by Certbot .-> Nginx
```

| Layer | Deployed configuration |
| --- | --- |
| Compute | One x86 EC2 instance, approximately 4 GiB advertised RAM and 2 vCPUs. The selected upgrade target was `c7i-flex.large`. |
| Operating system | Ubuntu Linux |
| Application | One Spring Boot container on port 8081 |
| Database | One MySQL 8.4 container with persistent volume |
| Cache | One password-protected Redis 8.4 Alpine container with AOF persistence |
| Reverse proxy | Host-installed Nginx, accepting HTTP and HTTPS |
| DNS | Free Duck DNS subdomain `shrt.duckdns.org` |
| TLS | Let's Encrypt certificate configured using Certbot |
| Public ingress | TCP 80 and 443; SSH 22 restricted to a trusted IP as recommended |
| Internal services | Spring Boot bound to loopback; MySQL and Redis have no published host ports |

The instance type and SSH restriction should be confirmed in the AWS console if reproducing or auditing this deployment. The observed server memory was 3.723 GiB; an exact final instance-type report was not recorded.

## 4. Architecture comparison and trade-offs

| Component or capability | Original architecture | Initial AWS deployment |
| --- | --- | --- |
| Spring Boot instances | 5 | 1 |
| Nginx | Containerized load balancer | Host reverse proxy and TLS termination |
| MySQL members | 3 | 1 |
| MySQL Routers | 5 | 0 |
| Redis instances | 3 | 1 |
| Redis Sentinels | 3 | 0 |
| Database ID allocation | Yes | Yes |
| JWT authentication | Yes | Yes |
| Flyway migrations | Separate migration job | Application startup |
| Service count | 20 long-running containers | 3 containers + host Nginx |
| MySQL / Redis replication | Configured | Not configured |
| Service-level automatic failover | Designed for replicated services | Not configured |
| Independent scheduled backups | Not implied by replication | Not configured |
| Machine-level high availability | Not guaranteed on a single host | No |
| Public HTTPS | Local architecture does not itself provide public TLS | Configured |

### Why start with one application instance?

The initial deployment focused on learning AWS and validating the public request path while conserving the available USD 140 AWS credits. The existing architecture is resource-intensive, especially during Java builds and database startup.

The lightweight deployment's observed idle container memory was approximately 803 MiB. Five application instances alone would use roughly 1.73 GiB if each consumed the observed 355 MiB. Together with a single MySQL and Redis instance, the estimated idle container memory would be about 2.17 GiB, excluding the operating system, Docker, Nginx and workload-related growth.

Multiple instances on a two-vCPU machine share the same CPU capacity. They may improve process-level resilience or concurrency in certain workloads, but do not guarantee proportional throughput gains or machine-level availability. Benchmarking should determine whether scaling is beneficial.

## 5. Step-by-step AWS deployment

These steps reconstruct the deployment procedure and its cloud-specific configuration from the deployment session. The commands assume a fresh database. They are not an automated migration or a tested disaster-recovery runbook. Do not replace existing secrets, delete volumes, or reinitialize an existing database when repeating them.

### 5.1 Prepare the AWS account and launch EC2

1. Review the AWS Free Tier account plan, remaining credits and their expiration in Billing and Cost Management. Configure cost alerts before running resources continuously.
2. In the AWS console, open **EC2 > Instances > Launch instances**.
3. Choose a name such as `url-shortener-server`, an Ubuntu x86 AMI, an SSH key pair, EBS storage, and public IPv4 assignment in a public subnet.
4. Download the `.pem` key and keep it private. The initial instance was `t3.micro`; it provided approximately 909 MiB usable RAM, which was unsuitable for this deployment. The instance was subsequently resized for roughly 4 GiB of RAM. `c7i-flex.large` was the recommended eligible upgrade target. Choose a compatible instance type permitted by the account and region.
5. When resizing an EBS-backed instance, stop it, select **Actions > Instance settings > Change instance type**, choose the new type, and start it. Existing EBS-stored files remain available; an automatically assigned public IPv4 address can change.

Free Tier eligibility is not a promise of unlimited free compute. Usage, credit expiration and plan restrictions should be checked in the billing console.

### 5.2 Configure security groups

On the EC2 instance's **Security** tab, open the attached security group and edit inbound rules.

| Type | Protocol | Port | Source |
| --- | --- | ---: | --- |
| SSH | TCP | 22 | My IP (trusted public IPv4 with `/32` suffix) |
| HTTP | TCP | 80 | `0.0.0.0/0` |
| HTTPS | TCP | 443 | `0.0.0.0/0` |

Do not create public inbound rules for ports 8081 (Spring Boot), 3306 (MySQL), 6379 (Redis), 26379 (Sentinel) or 6446 (MySQL Router). The latter two are not used by this lightweight deployment.

The default outbound allow-all rule was retained for package downloads, Git access, Docker image pulls and certificate issuance. Security groups allow traffic only when a corresponding rule exists; opening port 443 does not itself enable HTTPS.

### 5.3 Connect to EC2 with SSH

From Windows PowerShell, run the command shown in the AWS **Connect > SSH client** tab:

```powershell
cd $HOME\Downloads
ssh -i "url-shortener-key.pem" ubuntu@YOUR_PUBLIC_IPV4
```

Replace the placeholder with the current EC2 public IPv4 address. Verify the SSH host fingerprint on the first connection.

During deployment, Windows OpenSSH rejected the private key because its file permissions were too broad. The key's ACL was restricted to the current user. See [Troubleshooting](#8-troubleshooting).

After connecting, inspect the server:

```bash
whoami
pwd
free -h
nproc
df -h
```

### 5.4 Install Docker Engine, Docker Compose and Git

Run the remaining Linux commands in the EC2 SSH terminal.

```bash
sudo apt update
sudo apt upgrade -y
sudo apt install -y git curl ca-certificates openssl

sudo install -m 0755 -d /etc/apt/keyrings
sudo curl -fsSL https://download.docker.com/linux/ubuntu/gpg \
  -o /etc/apt/keyrings/docker.asc
sudo chmod a+r /etc/apt/keyrings/docker.asc
```

Add the Docker package repository:

```bash
sudo tee /etc/apt/sources.list.d/docker.sources <<EOF2
Types: deb
URIs: https://download.docker.com/linux/ubuntu
Suites: $(. /etc/os-release && echo "${UBUNTU_CODENAME:-$VERSION_CODENAME}")
Components: stable
Architectures: $(dpkg --print-architecture)
Signed-By: /etc/apt/keyrings/docker.asc
EOF2

sudo apt update
sudo apt install -y docker-ce docker-ce-cli containerd.io \
  docker-buildx-plugin docker-compose-plugin

sudo systemctl enable --now docker
sudo usermod -aG docker "$USER"
newgrp docker
```

Membership of the Docker group grants effectively root-level access. Restrict it to trusted administrators.

Verify:

```bash
docker --version
docker compose version
git --version
docker run --rm hello-world
```

### 5.5 Clone the repository and create a deployment branch

```bash
git clone https://github.com/callmeSHREYAS/url_shortner.git
cd url_shortner
git switch -c deployment-aws
```

The separate branch and `docker-compose.cloud.yml` preserve the original distributed Compose setup. If the deployment branch already exists, switch to it instead of creating it again.

### 5.6 Configure environment variables

For a **fresh installation only**, generate independent random values:

```bash
if [ ! -e .env ]; then
  umask 077
  cat > .env <<EOF2
MYSQL_ROOT_PASSWORD=$(openssl rand -hex 32)
MYSQL_APP_PASSWORD=$(openssl rand -hex 32)
REDIS_PASSWORD=$(openssl rand -hex 32)
SHORT_CODE_SECRET=$(openssl rand -hex 32)
JWT_SECRET=$(openssl rand -hex 32)
ADMIN_EMAIL=
ADMIN_PASSWORD=
AUTH_COOKIE_SECURE=true
EOF2
fi
chmod 600 .env
```

The repository ignores `.env` files. Never publish credentials, SSH keys, Duck DNS tokens or private certificate keys. Preserve the original shortcode secret when migrating existing links. Changing `.env` alone does not rotate credentials already stored in MySQL.

### 5.7 Create cloud-specific Spring Boot configuration

The original application properties configure Redis Sentinel. The AWS deployment uses standalone Redis, so a separate configuration file was created to avoid changing the original setup.

```bash
cp src/main/resources/application.properties application-cloud.properties

sed -i '/^spring.data.redis.sentinel\./d' application-cloud.properties
sed -i '/^spring.data.redis.lettuce.read-from=/d' application-cloud.properties
sed -i 's/^spring.jpa.hibernate.ddl-auto=.*/spring.jpa.hibernate.ddl-auto=none/' application-cloud.properties
sed -i 's/^spring.jpa.show-sql=.*/spring.jpa.show-sql=false/' application-cloud.properties

cat >> application-cloud.properties <<'EOF2'

# Cloud deployment configuration
spring.data.redis.host=redis
spring.data.redis.port=6379
spring.flyway.enabled=true
spring.datasource.hikari.maximum-pool-size=10
spring.datasource.hikari.minimum-idle=2
server.forward-headers-strategy=framework
EOF2
```

`SPRING_CONFIG_LOCATION` in the Compose file explicitly loads this file rather than the packaged Sentinel-based configuration. Flyway applies the schema migrations, including the ID allocator migration, before application initialization.

### 5.8 Create `docker-compose.cloud.yml`

The following is the lightweight Compose configuration used as the deployment guide. It uses private Docker networking and persistent named volumes.

```yaml
services:
  mysql:
    image: mysql:8.4
    restart: unless-stopped
    environment:
      MYSQL_ROOT_PASSWORD: ${MYSQL_ROOT_PASSWORD}
      MYSQL_DATABASE: url_db
      MYSQL_USER: url_app
      MYSQL_PASSWORD: ${MYSQL_APP_PASSWORD}
    command:
      - --innodb-buffer-pool-size=128M
      - --max-connections=50
    volumes:
      - mysql-data:/var/lib/mysql
    healthcheck:
      test:
        - CMD-SHELL
        - MYSQL_PWD=$${MYSQL_PASSWORD} mysql -h127.0.0.1 -uurl_app url_db -e 'SELECT 1'
      interval: 5s
      timeout: 5s
      retries: 30
      start_period: 30s

  redis:
    image: redis:8.4-alpine
    restart: unless-stopped
    environment:
      REDIS_PASSWORD: ${REDIS_PASSWORD}
    command:
      - sh
      - -c
      - exec redis-server --requirepass "$$REDIS_PASSWORD" --appendonly yes --maxmemory 128mb --maxmemory-policy allkeys-lfu
    volumes:
      - redis-data:/data
    healthcheck:
      test:
        - CMD-SHELL
        - REDISCLI_AUTH=$${REDIS_PASSWORD} redis-cli ping | grep -q PONG
      interval: 5s
      timeout: 3s
      retries: 10

  app:
    build:
      context: .
      dockerfile: Dockerfile
    restart: unless-stopped
    ports:
      - "127.0.0.1:8081:8081"
    depends_on:
      mysql:
        condition: service_healthy
      redis:
        condition: service_healthy
    environment:
      SERVER_PORT: 8081
      SPRING_CONFIG_LOCATION: file:/app/application-cloud.properties
      DATABASE_URL: jdbc:mysql://mysql:3306/url_db?sslMode=REQUIRED&serverTimezone=UTC
      DATABASE_USERNAME: url_app
      DATABASE_PASSWORD: ${MYSQL_APP_PASSWORD}
      REDIS_PASSWORD: ${REDIS_PASSWORD}
      SHORT_CODE_SECRET: ${SHORT_CODE_SECRET}
      JWT_SECRET: ${JWT_SECRET}
      AUTH_COOKIE_SECURE: "true"
      JAVA_TOOL_OPTIONS: "-Xms128m -Xmx512m"
    volumes:
      - ./application-cloud.properties:/app/application-cloud.properties:ro

volumes:
  mysql-data:
  redis-data:
```

Key decisions:

- The `127.0.0.1:8081:8081` mapping allows only host-local access to Spring Boot; Nginx is the public entry point.
- MySQL and Redis do not publish host ports. The application reaches them by Docker service name (`mysql` and `redis`).
- Health checks and `service_healthy` dependencies delay application startup until the services are ready.
- JVM heap is capped at 512 MiB; total JVM memory can exceed the heap limit.
- The Redis `maxmemory` setting limits cache memory and permits LFU eviction. It is not a container-wide RAM limit.
- MySQL and Redis use persistent Docker volumes. The standalone MySQL user has privileges within `url_db` for startup migrations; a separate migration identity would be preferable for a hardened production deployment.
- The cloud guide uses version-family image tags. For repeatable releases, pin tested versions or image digests and update them deliberately.

### 5.9 Build and start the containers

```bash
docker compose -f docker-compose.cloud.yml config --quiet
docker compose -f docker-compose.cloud.yml config --services

docker compose -f docker-compose.cloud.yml build app
docker compose -f docker-compose.cloud.yml up -d --wait mysql redis
docker compose -f docker-compose.cloud.yml up -d app
```

The existing multi-stage Dockerfile builds the Maven project and copies the JAR into a Java runtime image. Java and Maven do not need to be installed on the host separately.

`--wait` waits for services to become running or healthy, according to their configured health checks. `-d` runs services in the background.

Inspect startup:

```bash
docker compose -f docker-compose.cloud.yml ps
docker compose -f docker-compose.cloud.yml logs -f app
```

Press `Ctrl+C` to exit log following without stopping the containers. Once startup completes:

```bash
curl -fsS http://localhost:8081/actuator/health
docker stats --no-stream
```

### 5.10 Install and configure host Nginx

```bash
sudo apt update
sudo apt install -y nginx
sudo systemctl enable --now nginx
sudo nano /etc/nginx/sites-available/url-shortener
```

Initial HTTP configuration:

```nginx
server {
    listen 80;
    server_name _;

    location / {
        proxy_pass http://127.0.0.1:8081;
        proxy_http_version 1.1;

        proxy_set_header Host $host;
        proxy_set_header X-Real-IP $remote_addr;
        proxy_set_header X-Forwarded-For $remote_addr;
        proxy_set_header X-Forwarded-Proto $scheme;
    }
}
```

Enable the site and reload Nginx:

```bash
sudo ln -s /etc/nginx/sites-available/url-shortener \
  /etc/nginx/sites-enabled/url-shortener
sudo rm -f /etc/nginx/sites-enabled/default
sudo nginx -t
sudo systemctl reload nginx
```

Verify the internal proxy and then the public HTTP endpoint:

```bash
curl -fsS http://127.0.0.1/actuator/health
```

Open `http://YOUR_PUBLIC_IPV4` in a browser. The security group must allow port 80. Initially the attached security group allowed only SSH; adding HTTP and HTTPS inbound rules resolved the public-access issue.

Do not enter credentials over public HTTP. Wait until TLS is configured.

### 5.11 Configure Duck DNS

A free Duck DNS subdomain was chosen instead of purchasing a domain. An Elastic IP was not required for the initial deployment; use the current EC2 public IPv4 and update DNS when the IP changes.

1. Sign in to [Duck DNS](https://www.duckdns.org/).
2. Register the chosen subdomain (`shrt` in this deployment).
3. Enter the EC2 public IPv4 address and save the record.
4. Check that DNS returns the correct public IPv4 address.

```powershell
nslookup -type=A shrt.duckdns.org
nslookup -type=A shrt.duckdns.org 1.1.1.1
```

The address under the domain answer must match EC2, not the DNS resolver's address. The actual domain is `shrt.duckdns.org`, not `shrtly.duckdns.org`.

Update the Nginx `server_name`:

```bash
sudo nano /etc/nginx/sites-available/url-shortener
```

```nginx
server_name shrt.duckdns.org;
```

```bash
sudo nginx -t
sudo systemctl reload nginx
```

Verify that `http://shrt.duckdns.org` loads before requesting the certificate.

### 5.12 Enable HTTPS with Let's Encrypt and Certbot

Ensure the DNS record is correct, port 80 is publicly reachable for HTTP validation, and port 443 is permitted by the security group. Install Certbot using Snap:

```bash
sudo snap install --classic certbot
sudo /snap/bin/certbot --nginx -d shrt.duckdns.org --redirect
```

Follow the prompts and provide an email address if requested. Certbot obtains the certificate and updates Nginx to listen on port 443 with TLS. The `--redirect` option enables HTTP-to-HTTPS redirection.

Verify:

```bash
curl -I https://shrt.duckdns.org
sudo /snap/bin/certbot renew --dry-run
```

Nginx terminates TLS and forwards traffic over HTTP to the application on loopback. Spring Boot does not require its own public TLS listener in this setup. The secure authentication cookie configuration is retained.

## 6. Request lifecycle

### 6.1 Short link creation

```mermaid
sequenceDiagram
    participant U as Authenticated browser
    participant N as Nginx
    participant A as Spring Boot
    participant M as MySQL
    participant R as Redis
    U->>N: HTTPS POST /api/v1/url
    N->>A: Forward request
    opt Local allocator block exhausted
        A->>M: Reserve ID block atomically
        M-->>A: First ID in reserved block
    end
    Note over A: Generate shortcode or validate custom alias
    A->>M: Store URL mapping
    A->>R: Cache mapping (best effort)
    A-->>N: Response with shortCode
    N-->>U: HTTPS response
    Note over U: Build short URL using browser origin
```

The frontend already constructs short URLs from `window.location.origin`:

```javascript
const shortUrl = new URL(
    `/${response.shortCode}`,
    window.location.origin
).href;
```

Therefore, moving the application from localhost to a public domain does not require changing its shortcode generation algorithm or redirect route. Frontend branding is independent of DNS and can be changed separately.

### 6.2 Public redirect

```mermaid
sequenceDiagram
    participant B as Browser
    participant N as Nginx
    participant A as Spring Boot
    participant R as Redis
    participant M as MySQL
    B->>N: HTTPS GET /shortcode
    N->>A: HTTP GET /shortcode
    alt Local cache hit
        Note over A: Resolve from in-process cache
    else Local cache miss
        A->>R: Lookup shortcode
        alt Redis hit
            R-->>A: Original URL or negative-cache entry
        else Redis miss or unavailable
            A->>M: Lookup active, unexpired mapping
            M-->>A: Mapping or not found
            opt Valid mapping and Redis available
                A->>R: Populate cache
            end
        end
    end
    alt Valid URL found
        A-->>N: HTTP 302 + Location
        N-->>B: HTTPS redirect response
        Note over B: Browser opens original URL directly
    else Link missing or expired
        A-->>N: HTTP 404
        N-->>B: Error response
    end
```

The database fallback is bounded; if the backend is overloaded or unavailable, it can return HTTP 503 rather than allowing unbounded database traffic. Public redirect GET requests do not require authentication.

## 7. Deployment verification

### 7.1 Observed results

The following results were recorded during the initial deployment on 30 December 2026:

```text
SERVICE   STATUS                  HOST PORT MAPPING
app       Up                      127.0.0.1:8081->8081/tcp
mysql     Up (healthy)            No published host port
redis     Up (healthy)            No published host port
```

Spring Boot health endpoint:

```json
{"groups":["liveness","readiness"],"status":"UP"}
```

Observed idle container resource usage from `docker stats --no-stream`:

| Service | CPU | Memory | Share of server RAM |
| --- | ---: | ---: | ---: |
| Spring Boot | 0.21% | 355 MiB | 9.31% |
| MySQL | 0.39% | 444.1 MiB | 11.65% |
| Redis | 0.18% | 3.617 MiB | 0.09% |
| **Total container memory** | — | **802.7 MiB** | **21.05%** |

The reported memory limit was 3.723 GiB per container, representing the available host memory rather than an individually configured container limit. The figures are a point-in-time idle observation, not a throughput benchmark or proof that the deployment can handle a particular production workload.

Public HTTP accessibility was confirmed after updating the security group. DNS configuration and HTTPS setup were subsequently reported complete.

### 7.2 End-to-end verification checklist

Use the following checklist after a deployment, restart, or configuration change. The initial application health, container health, public HTTP access, DNS and HTTPS setup were reported successful. Detailed end-to-end authentication and redirect test results were not recorded in the deployment transcript, so those checks are retained as validation steps rather than claimed as independently verified results.

- [x] MySQL and Redis containers healthy.
- [x] Spring Boot container running; Actuator health returns `UP`.
- [x] Public HTTP homepage accessible through Nginx.
- [x] Duck DNS hostname configured and resolving correctly.
- [x] HTTPS setup and certificate renewal dry run reported complete.
- [ ] Confirm HTTP automatically redirects to HTTPS.
- [ ] Register a test account and verify login and refresh-token behavior.
- [ ] Create a short link pointing to a known safe destination.
- [ ] Open the short link in a private/incognito browser without logging in.
- [ ] Verify the same link from a separate network, such as mobile data.
- [ ] Verify unknown, expired and deleted shortcodes return appropriate errors.
- [ ] Restart the deployment and verify that existing database records survive.

Example checks (replace `YOUR_SHORTCODE` with an actual generated shortcode):

```bash
curl -I http://shrt.duckdns.org/
curl -fsS https://shrt.duckdns.org/actuator/health
curl -sS -D - -o /dev/null https://shrt.duckdns.org/YOUR_SHORTCODE
```

The final command should show a redirect status (normally HTTP 302) and a `Location` header containing the original URL for a valid link.

## 8. Troubleshooting

### 8.1 Windows OpenSSH rejects the private key

**Symptom:** `WARNING: UNPROTECTED PRIVATE KEY FILE!` followed by `Permission denied (publickey)`.

**Cause:** The `.pem` file was accessible to another Windows user or group. OpenSSH rejected it for security reasons.

**Resolution:** Restrict the private key's ACL to the current user. For example, from PowerShell in the directory containing the key:

```powershell
icacls "url-shortener-key.pem" /grant:r "$(whoami):(R)"
icacls "url-shortener-key.pem" /inheritance:r
icacls "url-shortener-key.pem"
```

Remove any remaining explicit permissions for unrelated users or groups using `icacls /remove`, substituting the exact group shown in the local output. Do not remove your own account's permissions. Reconnect with the original SSH command. No new EC2 instance or key pair is required for this local ACL issue.

### 8.2 Insufficient memory on the initial instance

**Symptom:** The initial `t3.micro` instance reported about 909 MiB usable RAM with no swap.

**Resolution:** Resize the existing EBS-backed instance to a compatible approximately 4 GiB configuration. Docker, Git, the repository and EBS-stored files remain intact. Recheck memory with `free -h` after starting the instance.

### 8.3 Public IP does not open the website

**Symptom:** The local Spring Boot health endpoint worked, but Chrome displayed “This site can't be reached” when accessing the EC2 public IPv4 address.

**Cause:** The attached EC2 security group initially contained only an SSH inbound rule. Public HTTP traffic was not allowed.

**Resolution:** Add inbound TCP 80 and TCP 443 rules and verify Nginx is listening on port 80. No server restart is required for security group updates.

Diagnostic commands on EC2:

```bash
sudo systemctl status nginx --no-pager
sudo nginx -t
curl -v --max-time 10 http://127.0.0.1/actuator/health
sudo ss -tlnp
sudo ufw status
```

Diagnostic command on Windows (outside the SSH session):

```powershell
Test-NetConnection YOUR_PUBLIC_IPV4 -Port 80
```

### 8.4 HTTP works but HTTPS does not

**Cause:** Opening port 443 in the security group does not configure a TLS listener. The initial Nginx configuration contained only `listen 80;`.

**Resolution:** Configure a valid certificate and an HTTPS listener using Certbot, as described in Section 5.12. Verify that the domain resolves correctly and that both web ports are allowed by the firewall.

### 8.5 DNS resolves to an unexpected IP address

**Symptom:** `nslookup shrtly.duckdns.org` returned a different address despite entering the correct EC2 IP in Duck DNS.

**Actual cause:** A hostname typo. The registered subdomain was `shrt`, not `shrtly`.

**Resolution:** Query the correct hostname:

```powershell
nslookup -type=A shrt.duckdns.org
```

If the correct hostname still returns a stale IP, check the Duck DNS record, current EC2 public IPv4 address and DNS cache. Remember that the DNS resolver's own address is not the address returned for the domain. Never publish the Duck DNS update token when troubleshooting.

### 8.6 Nginx returns HTTP 502 or Spring Boot fails to start

Check the application and its dependencies before making configuration changes:

```bash
docker compose -f docker-compose.cloud.yml ps
docker compose -f docker-compose.cloud.yml logs --tail=100 app
docker compose -f docker-compose.cloud.yml logs --tail=100 mysql redis
curl -v --max-time 10 http://127.0.0.1:8081/actuator/health
```

Check database connectivity, Flyway migration errors, Redis settings and required secrets. A 502 typically indicates Nginx cannot obtain a valid upstream response. Do not delete persistent volumes to resolve a startup error.

## 9. Persistence, replication and backups

These are three separate mechanisms:

| Mechanism | Purpose | Current AWS status |
| --- | --- | --- |
| Persistence | Retain data across ordinary container and EC2 restarts | Implemented |
| Replication | Maintain additional live service/data copies | Not implemented |
| Automatic failover | Switch to a healthy replica after failure | Not implemented |
| Independent backups | Recover from deletion, corruption or storage loss | Not implemented |

### MySQL

MySQL stores the authoritative URL mappings, users, authentication records, Flyway history and ID allocator state. Its data directory is persisted in the `mysql-data` Docker volume on the EC2 instance's EBS-backed filesystem.

This is not an independent backup. Loss or deletion of the volume, root disk, or instance can still result in data loss.

The next backup milestone is to create encrypted, scheduled logical MySQL backups, store them in a separate private Amazon S3 bucket using a least-privilege EC2 IAM role, configure retention, and verify recovery in an isolated test database. An EBS snapshot strategy may complement the logical backups. Recovery of the database and the matching shortcode secret must be planned together.

### Redis

Redis uses the `redis-data` volume and AOF (append-only file) persistence. This improves restart recovery but is not replication or an off-server backup. AOF persistence is not a guarantee against loss of every recent write.

Most URL cache entries can be reconstructed from MySQL. Redis recovery requirements should also account for any session or other application state stored in Redis; do not assume all Redis data is disposable without reviewing its usage.

The original Redis Sentinel topology and MySQL InnoDB Cluster remain available in the original Compose architecture, but they were not launched as part of the initial AWS deployment.

## 10. Operating the deployment and controlling costs

The initial deployment used USD 140 in available AWS promotional credits as its budget constraint. Actual usage depends on instance type, region, storage, public IPv4, networking, account plan and credit expiration. No fixed monthly bill or guaranteed credit runway is claimed here.

### 10.1 Inspect and restart the deployment

```bash
cd ~/url_shortner
docker compose -f docker-compose.cloud.yml ps
docker compose -f docker-compose.cloud.yml logs -f app
docker stats --no-stream
sudo systemctl status nginx --no-pager
```

To rebuild only the Spring Boot application after changing code or frontend assets:

```bash
docker compose -f docker-compose.cloud.yml up -d --build --no-deps app
```

This can cause brief application downtime in the single-instance deployment. If the change requires a database migration, review it before deployment and take a recoverable backup first.

### 10.2 Stop EC2 when not in use

For a learning environment, stopping the EC2 instance reduces compute charges. It also makes the application and every shortened link temporarily unavailable.

1. Finish active work and stop the application cleanly if needed.
2. In the EC2 console, choose **Instance state > Stop instance**. Do not terminate the instance.
3. EBS storage remains allocated and may continue to incur charges. Any retained Elastic IP can also incur charges.
4. On the next start, copy the current public IPv4 address, reconnect through SSH, and update Duck DNS if it changed.
5. Check that the services have restarted; if not, run `docker compose -f docker-compose.cloud.yml up -d` from the repository directory. Verify Nginx and the public HTTPS endpoint.

The `restart: unless-stopped` policy helps containers restart after Docker restarts, except for containers explicitly stopped by the administrator. Nginx and Docker were configured to start on boot.

### 10.3 Stable addressing

A normal auto-assigned EC2 public IPv4 address can change after stop/start. Two possible improvements are:

- Automate Duck DNS updates when EC2 boots and periodically while running; protect the update token and monitor update failures.
- Allocate an Elastic IP for a stable address, accounting for its ongoing public IPv4 cost.

Neither an automated DNS updater nor a retained Elastic IP is required for the initial deployment described here. They do not make a stopped instance available.

### 10.4 Data and security precautions

- Never run `docker compose -f docker-compose.cloud.yml down -v` unless intentional destruction of the database and cache volumes is acceptable.
- Keep `.env` and credentials out of Git and build logs. Maintain a secure, independent copy of secrets needed for disaster recovery.
- Keep the OS, Docker images and application dependencies patched.
- Confirm SSH is restricted to a trusted IP address and that only public web ports are exposed.
- Keep automated certificate renewal functioning; the domain must be reachable for HTTP-based renewal validation.
- Before promoting the service for broad public use, implement and test rate limits, abuse reporting, monitoring and backup restoration.

## 11. Future improvements

| Priority | Improvement | Goal |
| ---: | --- | --- |
| 1 | Automated Duck DNS updates | Keep DNS in sync with changing EC2 public IPv4 addresses. |
| 2 | MySQL backups to private S3 storage | Protect URL mappings, user data and allocator state; test restoration. |
| 3 | Application and ingress rate limiting | Prevent abuse of public authentication and URL creation endpoints. |
| 4 | Two or three Spring Boot instances | Evaluate process-level resilience and horizontal scaling on the current host. |
| 5 | Nginx load balancing | Distribute requests across application instances; validate failure handling. |
| 6 | Monitoring and benchmarking | Measure latency, error rate, CPU, RAM and throughput using tools such as Prometheus, Grafana and k6. |
| 7 | GitHub Actions CI/CD | Build, test and deploy changes reproducibly with controlled credentials. |
| 8 | Separate EC2 hosts or managed services | Reduce shared failure domains and resource contention. |
| 9 | Redis and MySQL high availability across machines | Reintroduce replica and failover mechanisms with independent infrastructure. |
| 10 | Infrastructure as code | Make AWS infrastructure reproducible with Terraform or another IaC tool. |

For multi-instance scaling, all application replicas must share the same database, Redis configuration and shortcode/JWT secrets. The host proxy will need distinct upstream endpoints (or a Docker-network load balancer), as multiple replicas cannot all publish the same host port. Start with two instances and benchmark before increasing to five. Review cache invalidation, database connection pool sizing and failure handling across replicas.

> **Current milestone:** A publicly accessible, TLS-configured single-EC2 deployment of the URL shortener. The original distributed architecture is retained for further experiments. A fully distributed cloud deployment, independent backups, automated DNS updates, and production-grade operational safeguards are future milestones, not claims about the current deployment.

## 12. References

### Repository documentation and source

- [Project README](README.md)
- [Original distributed Docker Compose](docker-compose.yml)
- [Original Nginx configuration](nginx/nginx.conf)
- [MySQL high-availability operations](docs/mysql-ha.md)
- [Redis Sentinel operations](docs/redis-sentinel-operations.md)
- [Database ID allocator](src/main/java/com/shreyas/url_shortner/url/service/DatabaseIdAllocator.java)
- [Shortcode codec](src/main/java/com/shreyas/url_shortner/util/ShortCodeCodec.java)
- [Redirect controller](src/main/java/com/shreyas/url_shortner/url/controller/RedirectController.java)
- [Allocator database migration](src/main/resources/db/migration/V8__create_id_allocator.sql)

### External documentation

- [Amazon EC2 User Guide](https://docs.aws.amazon.com/AWSEC2/latest/UserGuide/concepts.html)
- [AWS Free Tier](https://aws.amazon.com/free/)
- [AWS Pricing Calculator](https://calculator.aws/)
- [Docker Engine installation on Ubuntu](https://docs.docker.com/engine/install/ubuntu/)
- [Docker Compose documentation](https://docs.docker.com/compose/)
- [Nginx documentation](https://nginx.org/en/docs/)
- [Duck DNS](https://www.duckdns.org/)
- [Let's Encrypt](https://letsencrypt.org/)
- [Certbot instructions](https://certbot.eff.org/)
