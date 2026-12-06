# Environment Setup and Configuration Guide

Detailed guide for configuring LimbusPlanner across different environments.

## Table of Contents

- [Environment Variables](#environment-variables)
- [Docker Network Architecture](#docker-network-architecture)
- [Rate Limiting Configuration](#rate-limiting-configuration)
- [OAuth Configuration](#oauth-configuration)
- [CORS Configuration](#cors-configuration)
- [Database Configuration](#database-configuration)
- [Troubleshooting](#troubleshooting)

## Environment Variables

All configuration is done via environment variables in the `.env` file.

### Required Variables

| Variable | Description | Example | Notes |
|----------|-------------|---------|-------|
| `MYSQL_ROOT_PASSWORD` | MySQL root password | `$(openssl rand -base64 32)` | **Critical**: Never use default |
| `MYSQL_DATABASE` | Database name | `danteplanner` | Must match migration scripts |
| `MYSQL_USER` | Application database user | `danteplanner` | Non-root user for security |
| `MYSQL_PASSWORD` | Application user password | `$(openssl rand -base64 32)` | Different from root password |
| `JWT_PRIVATE_KEY_PATH` | RS256 private key (PEM) that signs tokens, as a path inside the container | `/app/keys/private_key.pem` | `docker-compose.yml` mounts `JWT_KEYS_PATH` (default `./jwt-keys`) at `/app/keys` |
| `JWT_PUBLIC_KEY_PATH` | RS256 public key (PEM) that verifies them | `/app/keys/public_key.pem` | Same mount |
| `JWT_ENCRYPTION_KEY` | Base64 AES-256 key: encrypts the OAuth state | `$(openssl rand -base64 32)` | Exactly 32 bytes once decoded, or startup fails; no whitespace |
| `GOOGLE_OAUTH_CLIENT_ID` | Google OAuth Client ID | `123456-abc.apps.googleusercontent.com` | From Google Cloud Console |
| `GOOGLE_OAUTH_CLIENT_SECRET` | Google OAuth Secret | `GOCSPX-...` | Keep confidential |
| `TRUSTED_PROXY_IPS` | Trusted proxies: CIDR ranges, each with a `/prefix`, comma-separated | `172.18.0.0/16` | docker-compose.yml defaults it to the `danteplanner-network` subnet; empty trusts none |

### Optional Variables (with defaults)

| Variable | Default | Description |
|----------|---------|-------------|
| `MYSQL_HOST` | none in `docker-compose.yml`; `docker-compose.local.yml` and the multi-region overlay set `mysql` | Database hostname (the Docker service name locally) |
| `MYSQL_PORT` | `3306` | Database port |
| `CORS_ALLOWED_ORIGINS` | `http://localhost` | Allowed CORS origins (comma-separated) |
| `GOOGLE_OAUTH_REDIRECT_URI` | `http://localhost/api/auth/google/callback` | OAuth callback URL; the `dev` profile pins it in `application-dev.properties`, and `docker-compose.yml` does not pass it |
| `SPRING_PROFILES_ACTIVE` | `dev` | Spring profile (dev/prod) |

## Docker Network Architecture

### Network Topology

```
┌─────────────────────────────────────────────────────┐
│ Host Machine                                         │
│                                                      │
│  ┌─────────────────────────────────────────────┐   │
│  │ Docker Bridge Network (172.18.0.0/16)       │   │
│  │                                              │   │
│  │  ┌──────────┐   ┌───────────┐   ┌────────┐ │   │
│  │  │  nginx   │   │  backend  │   │  mysql │ │   │
│  │  │ :80      │───│ :8080     │───│ :3306  │ │   │
│  │  └──────────┘   └───────────┘   └────────┘ │   │
│  │       │                                      │   │
│  └───────┼──────────────────────────────────────┘   │
│          │                                           │
│  Port Mapping: 80:80                                 │
└──────────┼──────────────────────────────────────────┘
           │
      Internet/Users
```

### Container Communication

- **nginx → backend**: Via hostname `backend:8080` (internal DNS)
- **backend → mysql**: Via hostname `mysql:3306` (internal DNS)
- **Host → nginx**: Via port mapping `localhost:80`

### IP Address Assignment

Containers get dynamic IPs from `172.18.0.0/16` subnet:
- nginx: typically `172.18.0.2`
- backend: typically `172.18.0.3`
- mysql: typically `172.18.0.4`

**Important**: Don't hardcode container IPs, use hostnames.

## Rate Limiting Configuration

### How It Works

1. **Client Request** → nginx (port 80)
2. nginx forwards request with headers:
   - `X-Forwarded-For`: Client's real IP
   - `X-Device-ID`: Browser cookie (if present)
   - `CF-Connecting-IP`: Cloudflare client IP (if using Cloudflare)
3. **Backend** (ClientIpResolver.java):
   - Checks if IP is private (10.x, 172.16-31.x, 192.168.x, 127.x)
   - If **public IP** → uses IP for rate limiting (`ip:203.0.113.1:auth`)
   - If **private IP** (Docker NAT) → falls back to device ID (`device:abc123:auth`)
4. **Rate Limiter** keys a bucket by that client identifier on the routes whose policy charges the
   client, and by the authenticated user id on the rest (table below)

### Private IP Detection (RFC 1918)

The system detects these as private (Docker NAT):
- `10.0.0.0` - `10.255.255.255`
- `172.16.0.0` - `172.31.255.255` (includes Docker's `172.18.0.0/16`)
- `192.168.0.0` - `192.168.255.255`
- `127.0.0.0` - `127.255.255.255` (localhost)
- `::1` (IPv6 localhost)

### Trusted Proxy Configuration

`TRUSTED_PROXY_IPS` sets `security.trusted-proxy-ips`, and `application.properties` hands the same
list to Tomcat's RemoteIpValve as `server.tomcat.remoteip.internal-proxies`. When the peer is on
the list, the valve walks `X-Forwarded-For` from the right past listed hops and makes the first
unlisted hop (or the leftmost, if all are listed) the remote address, and honours
`X-Forwarded-Proto`; `ClientIpResolver` then trusts `CF-Connecting-IP` or `X-Forwarded-For` only
when that address is on the list.

- Every entry is a CIDR range with a `/prefix` (`10.0.0.1/32` for one address): the valve reads a
  value without a `/` as a regular expression. An entry without a prefix, a host name, an
  impossible prefix or a negative prefix fails startup with an error naming the entry.
- Empty trusts no proxy: the valve rewrites nothing, both headers are ignored, and a private peer
  (the nginx container) is keyed by device id.
- Unset outside Compose, it defaults to `127.0.0.1/32,::1/128`.

```bash
# Compose (docker-compose.yml default): the pinned danteplanner-network subnet
TRUSTED_PROXY_IPS=172.18.0.0/16
```

The k3s fleet does not use the Compose default: the chart sets `TRUSTED_PROXY_IPS` to `127.0.0.1/32`,
`::1/128` and `podCidr` from `deploy/chart/values.yaml`.

**Why This Matters**:
- If the nginx subnet is not trusted, every request appears to come from nginx (172.18.0.x), a
  private address, so callers are keyed by device id instead of IP.
- A list wider than the real proxies lets any peer on it choose its own rate-limit key by sending
  `X-Forwarded-For` or `CF-Connecting-IP`.

### Rate Limit Buckets

Each route names a `RateLimitPolicy`, and `application.properties` sets each policy's bucket under
`rate-limit.<name>.*`. A bucket key is `<subject>:<endpoint>`: the subject is the client identifier
(`ip:<address>` or `device:<id>`) or the authenticated user id, as the policy says.

| Policy | Subject | Endpoint in the key | Capacity | Refill |
|--------|---------|---------------------|----------|--------|
| `AUTH` | client | `auth` | 5 | 5 per 60 s |
| `PUBLIC_READ` | client | `public-read` | 120 | 120 per 60 s |
| `PLANNER_STATS` | client | `planner-stats` | 120 | 120 per 60 s |
| `VIEW_RECORD` | client | `view-record` | 30 | 30 per 60 s |
| `PLANNER_COMMENT_SSE` | client | `planner-comment-sse` | 15 | 10 per 10 s (the `sse` settings) |
| `CRUD` | user | named by each route (`upsert`, `publish`, `vote`, ...) | 60 | 60 per 60 s |
| `SSE` | user | `sse` | 15 | 10 per 10 s |
| `COMMENT` | user | `comment` | 10 | 10 per 60 s |
| `REPORT` | user | `report` | 3 | 3 per 3600 s |
| `MODERATION` | user | `moderation` | 20 | 20 per 60 s |

- Examples: `ip:203.0.113.1:auth`, `device:<id>:public-read`, `42:upsert`
- While the rate-limit Redis is unreachable, `AUTH` refuses requests and every other policy admits them.

## OAuth Configuration

### Google OAuth Setup

1. **Create OAuth Client**:
   - Go to [Google Cloud Console](https://console.cloud.google.com/apis/credentials)
   - Create OAuth 2.0 Client ID (Web application)
   - Note Client ID and Secret

2. **Configure Redirect URIs**:
   - Development: `http://localhost/api/auth/google/callback`
   - Production: `https://yourdomain.com/api/auth/google/callback`
   - **Important**: Must match `oauth.google.redirect-uri`, which the `dev` profile pins and every
     other profile reads from `GOOGLE_OAUTH_REDIRECT_URI`

3. **Enable Required APIs**:
   - Google+ API (for user profile)
   - People API (optional, for extended profile)

### Environment Variables

```bash
# Get from Google Cloud Console
GOOGLE_OAUTH_CLIENT_ID=123456789-abcdefg.apps.googleusercontent.com
GOOGLE_OAUTH_CLIENT_SECRET=GOCSPX-your-secret-here

# Must match Google Console configuration; read outside the dev profile
GOOGLE_OAUTH_REDIRECT_URI=http://localhost/api/auth/google/callback
```

### OAuth Flow

```
User clicks "Sign in with Google"
  ↓
Frontend redirects to Google
  ↓
User authorizes
  ↓
Google redirects to /api/auth/google/callback?code=...
  ↓
Backend exchanges code for tokens
  ↓
Backend retrieves user profile
  ↓
Backend creates/updates user in database
  ↓
Backend generates JWT tokens
  ↓
Backend sets HttpOnly cookies
  ↓
User authenticated
```

## CORS Configuration

### How CORS Works

1. The browser sends a preflight `OPTIONS` request. In the local stack, `nginx/nginx.dev.conf`
   answers every `OPTIONS` under `/api/` itself with 204 and never forwards it. It echoes the
   request's `Origin` and allows credentials, the methods GET, POST, PUT, PATCH, DELETE and OPTIONS,
   and the headers `Content-Type`, `Cache-Control` and `X-CSRF-Token`. A preflight therefore passes
   for any origin.
2. nginx forwards the actual request to the backend, where the CORS configuration in
   `CorsConfig.java` compares a cross-origin `Origin` with `cors.allowed-origins`
   (`CORS_ALLOWED_ORIGINS`):
   - an allowed origin gets `Access-Control-Allow-Origin` set to that origin and
     `Access-Control-Allow-Credentials: true`
   - any other origin gets 403 with no CORS headers
3. When the backend answers 502, 503 or 504, nginx replaces the body with its own JSON 503 and sets
   the same headers as for the preflight, so the browser can read the error.

### Environment Variables

```bash
# Development
CORS_ALLOWED_ORIGINS=http://localhost

# Production (single origin)
CORS_ALLOWED_ORIGINS=https://yourdomain.com

# Production (multiple origins)
CORS_ALLOWED_ORIGINS=https://yourdomain.com,https://www.yourdomain.com
```

**Important**:
- No trailing slash: `http://localhost` ✓, `http://localhost/` ✗
- Include protocol: `https://domain.com` ✓, `domain.com` ✗
- Comma-separated for multiple origins

### Common CORS Issues

| Symptom | Cause | Fix |
|---------|-------|-----|
| "CORS policy: No 'Access-Control-Allow-Origin'" | Wrong origin | Check `CORS_ALLOWED_ORIGINS` |
| "Credentials flag is 'true', but 'Access-Control-Allow-Credentials' is ''" | Missing credentials | Ensure backend sets credentials:true |
| Preflight passes, then the request fails with 403 | A plain-text `Invalid CORS request` body: the origin is missing from `CORS_ALLOWED_ORIGINS`, and nginx passed the preflight without asking the backend. A `CROSS_ORIGIN_WRITE_REFUSED` body: the write carried no `Origin` (a non-browser client) | Add the origin to `CORS_ALLOWED_ORIGINS` and recreate the backend; a non-browser client sends the allowed `Origin` itself |

## Database Configuration

### MySQL Environment Variables

```bash
# Root user (for admin tasks)
MYSQL_ROOT_PASSWORD=<strong-password>

# Application user (used by backend)
MYSQL_USER=danteplanner
MYSQL_PASSWORD=<app-password>
MYSQL_DATABASE=danteplanner
```

### Database Initialization

On first start, MySQL container:
1. Creates database: `MYSQL_DATABASE`
2. Creates user: `MYSQL_USER` with `MYSQL_PASSWORD`
3. Grants all privileges on `MYSQL_DATABASE` to `MYSQL_USER`

Backend (Spring Boot) then:
4. Connects as `MYSQL_USER`
5. Runs Flyway migrations (V001__*, V002__*, etc.)
6. Creates tables, indexes, constraints

### Connection String

The `dev` profile (`application-dev.properties`) uses:
```
jdbc:mysql://${MYSQL_HOST:mysql}:${MYSQL_PORT:3306}/${MYSQL_DATABASE}?sslMode=REQUIRED&serverTimezone=UTC&allowPublicKeyRetrieval=true&socketTimeout=15000
```

Parameters:
- `sslMode=REQUIRED`: Encrypt the connection without verifying the server certificate (the `prod`
  profile uses `VERIFY_CA` against the bundled RDS CA)
- `serverTimezone=UTC`: Set timezone to UTC
- `allowPublicKeyRetrieval=true`: Allow public key retrieval for authentication
- `socketTimeout=15000`: Fail a query that waits more than 15 s on the socket; Flyway's URL leaves it
  out so a long migration is not cut off

### Data Persistence

MySQL data stored in Docker volume: `mysql-data`

```bash
# List volumes
docker volume ls

# Inspect volume
docker volume inspect limbusplanner_mysql-data

# Backup volume
docker run --rm -v limbusplanner_mysql-data:/data -v $(pwd):/backup \
  alpine tar czf /backup/mysql-backup.tar.gz /data

# Restore volume
docker run --rm -v limbusplanner_mysql-data:/data -v $(pwd):/backup \
  alpine tar xzf /backup/mysql-backup.tar.gz -C /
```

## Troubleshooting

The commands below run from the repository root against the stack `yarn --cwd e2e stack:up`
starts (base, local and e2e compose files, project `limbusplanner`). Define the shorthand first:

```bash
dc() { docker compose --project-directory . -f docker-compose.yml -f docker-compose.local.yml -f docker-compose.e2e.yml -p limbusplanner "$@"; }
```

### Issue: Backend can't connect to MySQL

**Symptoms**:
- Backend logs: "Unknown MySQL server host 'mysql'"
- Backend exits with error

**Diagnosis**:
```bash
# Check if MySQL container is running
dc ps mysql

# Check MySQL logs
dc logs mysql

# Test name resolution from the backend container
dc exec backend ping -c 1 mysql
```

**Fix**:
- Start the stack with `docker-compose.local.yml`: only that overlay defines `mysql`, sets the
  backend's `MYSQL_HOST` to it, and makes the backend wait for its health check
- Wait for the MySQL health check to pass (30-60 seconds)

### Issue: Rate limiting not isolating users

**Symptoms**:
- All users hit rate limit simultaneously
- Rate limit shared across multiple devices

**Diagnosis**:
```bash
# Check trusted proxy config
dc exec backend printenv TRUSTED_PROXY_IPS

# Test with different IPs
curl -H "X-Forwarded-For: 203.0.113.1" http://localhost/api/planner/md/published
curl -H "X-Forwarded-For: 203.0.113.2" http://localhost/api/planner/md/published
# Should have separate rate limit buckets
```

**Fix**:
- Ensure `TRUSTED_PROXY_IPS=172.18.0.0/16` (the compose default)
- Check nginx forwards `X-Forwarded-For` header (`nginx/nginx.dev.conf`)
- Verify ClientIpResolver detects private IPs correctly

### Issue: OAuth redirect fails

**Symptoms**:
- "Redirect URI mismatch" error
- OAuth callback returns 400

**Diagnosis**:
The `dev` profile pins the callback in `application-dev.properties`; `GOOGLE_OAUTH_REDIRECT_URI`
applies only to the other profiles.
```bash
rg 'oauth.google.redirect-uri' backend/src/main/resources/

# Check Google Cloud Console configuration
# Should match exactly (including protocol and port)
```

**Fix**:
- Development: Use `http://localhost/api/auth/google/callback`
- Production: Use `https://yourdomain.com/api/auth/google/callback`
- Ensure Google Console has matching redirect URI

### Issue: CORS errors in browser console

**Symptoms**:
- "Access to fetch at ... has been blocked by CORS policy"
- API requests fail in browser

**Diagnosis**:
```bash
# Check CORS config
dc exec backend printenv CORS_ALLOWED_ORIGINS

# Test with curl
curl -H "Origin: http://localhost" -I http://localhost/api/planner/md/published
# Should have Access-Control-Allow-Origin header
```

**Fix**:
- Ensure `CORS_ALLOWED_ORIGINS` matches frontend origin
- Recreate the backend after changing it: `dc up -d backend`
- `nginx/nginx.dev.conf` answers every `OPTIONS` preflight itself and echoes any `Origin`, so a
  passing preflight proves nothing; the header on the actual response comes from the backend

### Issue: Docker build fails

**Symptoms**:
- "Could not resolve all dependencies" in the backend's Gradle stage

**Diagnosis**:
```bash
# Check build logs
dc build backend 2>&1 | tail -50
```

**Fix**:
- Check internet connectivity
- Clear Docker cache: `dc build --no-cache backend`
- Increase Docker memory limit (Settings → Resources)

## Security Checklist

- [ ] `.env` file added to `.gitignore`
- [ ] Strong passwords generated (32+ bytes)
- [ ] `TRUSTED_PROXY_IPS` restricted to known proxies only
- [ ] `CORS_ALLOWED_ORIGINS` set to specific domain (not *)
- [ ] MySQL root password different from app password
- [ ] JWT key pair (`JWT_PRIVATE_KEY_PATH`, `JWT_PUBLIC_KEY_PATH`) and `JWT_ENCRYPTION_KEY` are
      not the committed test fixtures `docker-compose.local.yml` mounts
- [ ] Google OAuth credentials kept confidential
- [ ] Production uses HTTPS (SSL/TLS certificate)
- [ ] Database backups scheduled
- [ ] Container images updated regularly

## Next Steps

- [Architecture Map](../architecture-map.md) - System architecture
- [Backend Patterns](../../backend/CLAUDE.md) - Backend development
