# SkyLens

A live aircraft tracking application. OpenSky REST data flows through a Kafka topic into a Spring Boot consumer that filters by a configurable watch zone, then pushes normalized flight snapshots and zone-entry alerts to browsers over WebSocket. A React/Leaflet frontend renders live aircraft positions, altitude-colored icons, flight trails, a heatmap layer, route details, and an analytics insights panel backed by AWS Lambda and DynamoDB.

## Architecture at a glance

```
OpenSky API → Spring Boot producer → Kafka → consumers
   (circuit breaker)                          ├── Realtime consumer → WebSocket → React map
                                              ├── Storage consumer → DynamoDB + S3  (optional)
                                              └── Analytics consumer → DynamoDB + EventBridge → Lambda
                                                                                      ↓
                                                                              Scheduled Lambda
                                                                              (hourly summaries)
```

For full details see [SKYLENS_ARCHITECTURE_EXPLAINED.md](SKYLENS_ARCHITECTURE_EXPLAINED.md), the [class hierarchy](SKYLENS_CLASS_HIERARCHY.md), and the [implementation plan](SKYLENS_PLAN.md).

---

## Prerequisites

| Tool           | Version    | Notes                                 |
| -------------- | ---------- | ------------------------------------- |
| Java           | 17+        | Required by Spring Boot               |
| Node.js        | 18+        | Required by Vite/React                |
| Docker Desktop | any recent | Runs the local Kafka broker           |
| AWS CLI        | v2         | Only needed for optional AWS features |

---

## Quick start (local dev)

**1. Clone the repo**

```bash
git clone https://github.com/priyal32/skylens.git
cd skylens/SkyLens
```

**2. Start Kafka**

```bash
cd skylens
docker compose up -d
```

Kafka listens on `localhost:9092`. It starts in KRaft mode — no ZooKeeper needed.

**3. Start the Spring Boot backend**

```bash
cd skylens          # the maven project root
./mvnw spring-boot:run          # macOS/Linux
.\mvnw.cmd spring-boot:run      # Windows PowerShell
```

Backend starts on `http://localhost:8080`.

**4. Start the React frontend**

```bash
cd skylens/frontend
npm install
npm run dev
```

Vite starts on `http://localhost:5173` and proxies all API and WebSocket traffic to Spring Boot.

**5. Load flights**

Open `http://localhost:5173`, click **↻** (or press **R**) to request a snapshot from OpenSky. Aircraft appear on the map within a few seconds.

---

## Configuration

### CARTO map tiles (optional)

Add a free CARTO Basemaps API key to unlock tile requests. Without a key the map still renders using the keyless tier.

```bash
# skylens/frontend/.env.local  (not committed)
VITE_CARTO_API_KEY=your-key-here
```

Restart Vite after changing this file. For a packaged build, set the key before running `npm run build`.

### OpenSky authentication (optional)

The unauthenticated API is rate-limited to roughly 400 requests/day. Set these env vars before starting Spring Boot to use the authenticated tier:

```bash
export OPENSKY_USERNAME=your-opensky-username
export OPENSKY_PASSWORD=your-opensky-password
```

### Auto-publish (optional)

Scheduled ingestion is off by default. To poll OpenSky every 10 seconds:

```properties
# skylens/src/main/resources/application.properties
skylens.ingestion.enabled=true
skylens.ingestion.poll-delay-ms=10000
```

You can also start and stop it at runtime from the **▶ AUTO** button in the top bar (requires the property to be `true` at startup).

### Redis caching (optional)

Redis caches route lookups and consumer status across restarts.

```bash
# Start Redis alongside Kafka
docker compose --profile redis up -d
```

Then set the environment variable before starting Spring Boot:

```bash
export SKYLENS_REDIS_ENABLED=true
```

---

## Keyboard shortcuts

| Key   | Action                        |
| ----- | ----------------------------- |
| `/`   | Focus flight search           |
| `Esc` | Clear search / close panel    |
| `R`   | Request a new snapshot        |
| `H`   | Toggle heatmap                |
| `T`   | Toggle aircraft trails        |
| `M`   | Toggle dark / light map       |
| `X`   | Export visible flights as CSV |
| `?`   | Show shortcut reference       |

---

## Building a production bundle

Build the React app and embed it into Spring Boot's static resources:

```bash
cd skylens/frontend
npm run build
```

Then start the backend and open `http://localhost:8080`. The diagnostics page is at `http://localhost:8080/realtime-test.html`.

---

## Docker (single-container build)

Build an image that bundles the pre-built frontend with the Spring Boot jar:

```bash
# From skylens/ (the Maven project root)
npm run build --prefix frontend        # build React first
docker build -t skylens:latest .
docker run -p 8080:8080 \
  -e SPRING_KAFKA_BOOTSTRAP_SERVERS=host.docker.internal:9092 \
  skylens:latest
```

---

## Optional AWS features

All AWS features are disabled by default and require deployed CloudFormation stacks and least-privilege IAM permissions. The SDK uses the default credential chain (local profile or attached workload role).

### Storage — DynamoDB + S3

```bash
# Deploy the stack
aws cloudformation deploy \
  --template-file infrastructure/aws/skylens-storage.yaml \
  --stack-name skylens-storage \
  --capabilities CAPABILITY_IAM

# Enable in the backend
export AWS_REGION=us-east-1
export SKYLENS_FLIGHT_ARCHIVE_BUCKET=<bucket-name-from-stack-output>
export SKYLENS_STORAGE_ENABLED=true
```

### Analytics — hourly DynamoDB observations

```bash
export SKYLENS_ANALYTICS_ENABLED=true
# (uses skylens-hourly-analytics table from the same stack)
```

### EventBridge + Lambda

```bash
# Upload Lambda ZIPs first
aws s3 cp infrastructure/aws/lambda/artifacts/anomaly_processor.zip \
  s3://<artifact-bucket>/skylens/lambda/anomaly_processor.zip
aws s3 cp infrastructure/aws/lambda/artifacts/scheduled_analytics.zip \
  s3://<artifact-bucket>/skylens/lambda/scheduled_analytics.zip

# Deploy
aws cloudformation deploy \
  --template-file infrastructure/aws/skylens-eventbridge-lambda.yaml \
  --stack-name skylens-eventbridge-lambda \
  --capabilities CAPABILITY_IAM \
  --parameter-overrides LambdaArtifactBucketName=<artifact-bucket>

export SKYLENS_EVENT_BUS=skylens-events
```

### Insights API

```bash
export SKYLENS_INSIGHTS_ENABLED=true
# Reads from skylens-analytics-results table written by the Lambda stack
```

### Full env var reference

| Variable                         | Default                     | Purpose                                    |
| -------------------------------- | --------------------------- | ------------------------------------------ |
| `OPENSKY_USERNAME`               | _(none)_                    | OpenSky basic auth username                |
| `OPENSKY_PASSWORD`               | _(none)_                    | OpenSky basic auth password                |
| `AWS_REGION`                     | `us-east-1`                 | AWS region for all SDK clients             |
| `SKYLENS_STORAGE_ENABLED`        | `false`                     | Enable DynamoDB/S3 persistence             |
| `SKYLENS_FLIGHT_ARCHIVE_BUCKET`  | _(none)_                    | S3 bucket for compressed snapshot archives |
| `SKYLENS_LATEST_FLIGHTS_TABLE`   | `skylens-latest-flights`    | DynamoDB table for latest aircraft state   |
| `SKYLENS_ANALYTICS_ENABLED`      | `false`                     | Enable hourly analytics consumer           |
| `SKYLENS_ANALYTICS_TABLE`        | `skylens-hourly-analytics`  | DynamoDB table for analytics observations  |
| `SKYLENS_EVENT_BUS`              | `skylens-events`            | EventBridge custom bus name                |
| `SKYLENS_INSIGHTS_ENABLED`       | `false`                     | Enable Insights query API and UI panel     |
| `SKYLENS_INSIGHTS_RESULTS_TABLE` | `skylens-analytics-results` | DynamoDB table written by Lambda           |
| `SKYLENS_REDIS_ENABLED`          | `false`                     | Enable Redis caching                       |

---

## New in latest build

### OpenSky circuit breaker

A Resilience4j circuit breaker wraps every OpenSky call. After 5 failures in a 10-request window the circuit opens for 30 seconds, returning an immediate error instead of blocking threads. The breaker state is exposed via `/actuator/health`.

### Analytics trend API

`GET /analytics/trend?hours=24` returns per-hour average aircraft counts for the past N hours, sourced from the DynamoDB analytics table. The Insights panel renders this as a bar chart. Requires `SKYLENS_ANALYTICS_ENABLED=true`.

### S3 archive playback

`GET /archive/available-hours?date=2024-03-15` lists UTC hours that have stored snapshots for a given date.  
`GET /archive/snapshots?at=2024-03-15T14:00` returns the flights from the first stored snapshot for that UTC hour.  
Both require `SKYLENS_STORAGE_ENABLED=true` and the archive bucket configured.

### Redis caching

Route lookups are cached in Redis for 30 minutes when `SKYLENS_REDIS_ENABLED=true`. See [Redis (optional)](#redis-caching-optional) above.

### GitHub Actions CI

`.github/workflows/ci.yml` runs on every push to `main` and `feature/dev`:

- Backend: `./mvnw verify` (compile + test)
- Frontend: `npm ci && npm run build`
- Docker: builds the image (no push) to verify the Dockerfile

### Export CSV

The **↓ CSV** button (or `X` key) downloads the currently visible flight list as a CSV file with ICAO24, callsign, country, position, altitude, speed, heading, and ground state.

### Reconnect countdown

The connection indicator shows the exact seconds until the next WebSocket reconnect attempt instead of a static "Reconnecting" label.

---

## Health and metrics

Actuator endpoints are available at:

- `GET /actuator/health` — application and dependency health
- `GET /actuator/metrics` — JVM, HTTP, and Kafka metrics

---

## Project structure

```
skylens/
├── frontend/               React + Vite application
│   └── src/
│       ├── App.jsx         Main component — map, panels, WebSocket, state
│       ├── StatsPanel.jsx  Live snapshot statistics
│       ├── AlertHistoryPanel.jsx  Session zone-entry log
│       └── useProfiles.js  localStorage saved-zone hook
├── src/main/java/skylens/backend/
│   ├── config/             Spring and integration configuration
│   ├── flight/             OpenSky client, Kafka producer/consumer, proximity, history
│   ├── location/           Watch zone, distance calculator
│   ├── realtime/           WebSocket handler and message records
│   ├── storage/            Optional DynamoDB + S3 persistence
│   ├── analytics/          Optional Kafka analytics consumer + EventBridge publisher
│   └── insights/           Optional query API over Lambda results
├── infrastructure/aws/
│   ├── skylens-storage.yaml            DynamoDB tables + S3 bucket
│   ├── skylens-eventbridge-lambda.yaml EventBridge bus, rules, Lambda functions, results table
│   ├── event-contract.json             EventBridge event schema documentation
│   └── lambda/                         Python Lambda source + deployment ZIPs
└── docker-compose.yml      Local Kafka broker (KRaft, no ZooKeeper)
```
