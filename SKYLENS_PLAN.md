# SkyLens Implementation Plan

SkyLens is being built in phases so every step produces a working slice before we add the next layer. We will use this checklist as the project board and check items off as they land.

## Current Architecture

- External flight API: OpenSky REST API
- Backend: Spring Boot
- Realtime pipeline: Apache Kafka topic `flight-updates`
- Future realtime delivery: Spring WebSocket
- Future frontend: React map UI
- Future storage: DynamoDB for hot/latest data and S3 for historical archives
- Analytics pipeline, EventBridge/Lambda, and Insights API are implemented as opt-in features; UI analytics depends on deployed AWS results

## Phase 1: Backend Flight API

Goal: prove the backend can fetch flight data and expose it locally.

Why this phase exists: before Kafka, WebSockets, maps, or analytics matter, we need one trusted backend path that can talk to OpenSky and return flight data. This gives us the first working vertical slice and a debugging anchor. If later steps fail, we can always come back to `GET /flights` to confirm whether the external flight source is healthy.

- [x] Create Spring Boot backend project
- [x] Add REST controller
- [x] Add OpenSky REST API client
- [x] Add `GET /flights`
- [x] Permit local API requests through Spring Security
- [x] Normalize OpenSky state vectors into a SkyLens `FlightEvent` model
- [x] Add request validation for bounding-box parameters

Implementation notes:

- `FlightController` owns the HTTP endpoints for flight operations.
- `OpenSkyFlightService` owns the outbound REST call to OpenSky.
- `OpenSkyStatesResponse` mirrors OpenSky's raw response shape so the first API integration stays simple.
- `FlightEvent` is our app-owned model for aircraft data that the frontend can understand.
- `FlightEventMapper` converts OpenSky's raw list-based state vectors into typed `FlightEvent` objects.

How to run:

```powershell
cd C:\Users\priyal\GitHub\SkyLens\SkyLens\skylens
mvn spring-boot:run
```

How to test:

```powershell
curl http://localhost:8080/flights
curl "http://localhost:8080/flights?lamin=40.5&lomin=-74.5&lamax=41.0&lomax=-73.5"
```

## Phase 2: Kafka Producer

Goal: publish OpenSky flight snapshots to Kafka.

Why this phase exists: Kafka decouples ingestion from every downstream feature. Instead of the future WebSocket server, storage layer, analytics jobs, and alert logic all calling OpenSky independently, the backend publishes flight data once and each consumer can react to the same stream. This is the backbone of the event-driven architecture.

- [x] Add Kafka dependency
- [x] Add local Kafka Docker Compose setup
- [x] Configure topic name as `flight-updates`
- [x] Add Kafka topic bean
- [x] Add `FlightUpdateProducer`
- [x] Add manual publish endpoint: `POST /flights/publish`
- [x] Add optional scheduled ingestion
- [x] Keep Kafka topic creation opt-in for local tests
- [x] Increase local Kafka message limits for full OpenSky snapshots
- [ ] Verify Kafka publish with a local broker
- [x] Add basic producer error handling and retry logging
- [x] Convert raw snapshots into normalized `FlightEvent` messages before publishing

Implementation notes:

- `FlightUpdateProducer` fetches the latest OpenSky snapshot and sends it to Kafka.
- `FlightPublishResponse` is the small API response Bruno receives after a publish request.
- `KafkaTopicConfig` creates/configures the `flight-updates` topic when topic auto-creation is enabled.
- `FlightIngestionScheduler` can publish on a timer, but it stays off by default while we are developing.
- `docker-compose.yml` runs a local single-node Kafka broker for development.
- `FlightUpdateProducer` publishes a `FlightUpdateMessage` containing normalized flights and the OpenSky snapshot time. Kafka publish failures retry up to three times with a 500 ms delay by default.

How to run Kafka:

```powershell
cd C:\Users\priyal\GitHub\SkyLens\SkyLens\skylens
docker compose up -d
```

How to publish one snapshot:

```powershell
curl -X POST http://localhost:8080/flights/publish
```

How to enable polling every 10 seconds:

```properties
skylens.ingestion.enabled=true
skylens.ingestion.poll-delay-ms=10000
```

How to let Spring create the topic when Kafka is running:

```properties
skylens.kafka.auto-create-topics=true
```

## Phase 3: Realtime Consumer and WebSocket

Goal: consume Kafka messages and stream relevant aircraft to the UI.

Why this phase exists: this is where the backend becomes realtime. The producer puts messages into Kafka, the consumer reads those messages, and WebSocket pushes updates to browser clients without the browser repeatedly polling REST endpoints. This is the core shape of the live map experience.

- [x] Create Kafka consumer for `flight-updates`
- [x] Process flight snapshot messages
- [x] Add consumer status endpoint: `GET /flights/consumer-status`
- [x] Add Spring WebSocket configuration
- [x] Broadcast live flight snapshot updates to connected clients
- [x] Add realtime status endpoint: `GET /realtime/status`
- [x] Add normalized event handling
- [x] Add simple WebSocket test client page
- [x] Add location filtering
- [x] Add WebSocket integration test

Implementation notes:

- `FlightUpdateConsumer` listens to Kafka topic `flight-updates`.
- `FlightConsumerStatusService` keeps a lightweight in-memory summary for debugging.
- `FlightConsumerStatus` is the JSON shape returned by `GET /flights/consumer-status`.
- `WatchZoneProperties` stores the configured latitude, longitude, and radius.
- `DistanceCalculator` computes distances using the Haversine formula.
- `FlightProximityFilter` filters normalized flights down to nearby flights and sorts them by distance.
- `NearbyFlightEvent` wraps a `FlightEvent` with its distance from the watch zone.
- `WebSocketConfig` registers the `/ws/flights` endpoint.
- `FlightWebSocketHandler` tracks connected browser sessions and broadcasts updates.
- `FlightRealtimeUpdate` is the WebSocket message shape.
- `RealtimeController` exposes `GET /realtime/status`.
- `realtime-test.html` is a browser page for manually testing the WebSocket flow before a React map exists.

Expected flow:

```text
OpenSky API -> Spring producer -> Kafka -> Spring consumer -> WebSocket
```

How to enable the consumer when Kafka is running:

```properties
skylens.kafka.consumer.enabled=true
```

How to check whether the consumer has received anything:

```powershell
curl http://localhost:8080/flights/consumer-status
```

How to check WebSocket connection count:

```powershell
curl http://localhost:8080/realtime/status
```

WebSocket endpoint:

```text
ws://localhost:8080/ws/flights
```

Manual browser test page:

```text
http://localhost:8080/realtime-test.html
```

Default watch zone:

```properties
skylens.location.latitude=40.7128
skylens.location.longitude=-74.0060
skylens.location.radius-km=50
```

## Phase 4: React Map Frontend

Goal: show live aircraft on a map.

Why this phase exists: once the backend can stream normalized flight events, the frontend can become a real product surface instead of just API testing. The map should subscribe to the WebSocket endpoint, update aircraft positions as messages arrive, and show useful aircraft details.

- [x] Create React app
- [x] Choose map library: Leaflet
- [x] Render base map
- [x] Connect to backend WebSocket
- [x] Plot live planes
- [x] Show basic aircraft details
- [x] Enrich selected flights with optional callsign-based route lookup
- [x] Handle reconnect/loading/error states

Implementation notes:

- `skylens/frontend` contains the Vite and React application.
- Leaflet renders the live aircraft map and the configured watch-zone radius.
- The flight panel lists nearby aircraft, supports search and filtering, and shows selected-aircraft details.
- Selected-aircraft details can request optional ADSBDB route enrichment by callsign; the free provider requires no key, and results are cached in memory for 30 minutes.
- WebSocket disconnects retry with exponential backoff; the interface shows connection and snapshot status.
- Vite proxies `/ws`, `/flights`, and `/realtime` to Spring Boot during development.
- `npm run build` writes the production UI to Spring Boot's `src/main/resources/static` directory.

How to run the UI during development:

```powershell
cd C:\Users\priyal\GitHub\SkyLens\SkyLens\skylens\frontend
npm install
npm run dev
```

Run the Spring Boot backend on port 8080 at the same time. For the packaged app, build the frontend with `npm run build` and then run Spring Boot; the backend serves the built UI at `/`.

Expected flow:

```text
Kafka -> Consumer -> WebSocket -> React map
```

## Phase 5: Notifications

Goal: alert when relevant planes enter a user-defined zone.

Why this phase exists: live planes are useful, but SkyLens becomes more personal when it can answer "what is near me?" Notification logic needs state tracking so one aircraft entering a zone creates one useful alert instead of repeated noise.

- [x] Add user location configuration
- [x] Implement distance calculation
- [x] Track flights already notified
- [x] Detect plane entering zone
- [x] Send alert event over WebSocket
- [x] Show alerts in frontend UI
- [x] Prevent duplicate notifications

Implementation notes:

- The watch zone can be read and changed through `GET /realtime/watch-zone` and `PUT /realtime/watch-zone`.
- The React map provides editable latitude, longitude, and radius settings and moves its watch-zone overlay when they are saved.
- Changes are held in memory for the current backend session; `skylens.location.*` properties provide the defaults after restart.
- The existing `DistanceCalculator` and `FlightProximityFilter` provide the distance checks used by entry detection.
- `FlightNotificationTracker` keeps the current inside-zone ICAO24 set, so leaving the zone clears the way for a future re-entry detection.
- `FlightUpdateConsumer` detects newly entered aircraft on each snapshot and logs the callsign, ICAO24, and distance. The first snapshot initializes a baseline so aircraft already inside at startup are not treated as new arrivals.
- Zone entries are sent as distinct `zone-entry` WebSocket messages with a stable ICAO24/snapshot-time ID. The frontend shows a dismissible alert and ignores repeated IDs, while the backend tracker suppresses repeat alerts until that aircraft leaves and re-enters.

## Phase 6: Storage

Goal: persist current and historical flight data.

Why this phase exists: realtime streams are temporary. Storage lets us recover latest aircraft state, build history, and support later analytics. We will likely store the current/latest state separately from historical archives because they have different access patterns.

- [x] Design latest-flight table schema
- [x] Add DynamoDB client
- [x] Create storage consumer
- [x] Store latest state in DynamoDB
- [x] Design historical event format
- [x] Archive historical events to S3
- [x] Add basic data retention rules

Latest-flight table design:

- Table: `skylens-latest-flights`, one current item per aircraft.
- Partition key: normalized lowercase `icao24` string. No sort key or secondary index in the first version.
- Store the normalized `FlightEvent` fields plus `snapshotTime` and `expiresAt` (Unix seconds). Optional fields absent from a newer event are omitted by full-item replacement.
- The independent `skylens-storage` Kafka consumer conditionally upserts each aircraft only when the incoming timestamp is at least as new as the stored timestamp. It archives the complete normalized snapshot to S3 after latest-state writes.
- DynamoDB uses on-demand capacity and TTL on `expiresAt`; records become eligible for asynchronous deletion 24 hours after their latest snapshot. This table supports direct ICAO24 lookup only; spatial queries need a separately designed index.
- `infrastructure/aws/skylens-storage.yaml` provisions the table and private archive bucket. Application storage remains disabled by default; enable it only after deployment, IAM permissions, and bucket/table configuration are in place.
- S3 objects use a versioned (`schemaVersion: 1`) gzip JSON envelope partitioned by UTC snapshot date/hour. The CloudFormation lifecycle rule expires `flights/` archives after 90 days by default.

## Phase 7: Analytics

Goal: compute useful aggregate insights from flight traffic.

Why this phase exists: analytics converts repeated aircraft snapshots into time-bucketed traffic observations that can later power busy-hour summaries and anomaly analysis. The current OpenSky messages are snapshots, not individual completed-flight events, so these first metrics describe observed traffic and do not deduplicate aircraft journeys.

- [x] Create analytics consumer
- [x] Calculate flights per hour
- [x] Calculate airline frequency
- [x] Detect simple traffic patterns
- [x] Store analytics results
- [ ] Add tests against sample flight data

Initial analytics slice:

- `FlightAnalyticsConsumer` reads `flight-updates` in its own `skylens-analytics` group and is disabled unless `skylens.analytics.enabled=true`.
- Each input snapshot produces a deterministic hourly observation stored in `skylens-hourly-analytics`, keyed by UTC hour and OpenSky snapshot timestamp. Duplicate delivery replaces the same item rather than double-counting it.
- The observation stores the number of reported aircraft in that snapshot, explicitly airborne/on-ground counts, and callsign three-character prefix frequency. Multiple observations can share an hour; query code can summarize these observations into hourly averages or peaks. Prefixes are rough groupings, not verified airline identities.
- A configurable threshold marks snapshots as high traffic. This is a simple threshold flag, not a statistical anomaly detector. Records expire asynchronously after 90 days by default.
- The analytics table is provisioned by `infrastructure/aws/skylens-storage.yaml`. Enable analytics only after deploying the table and granting the backend role `dynamodb:PutItem` on its ARN. No query API or UI is included; that belongs to Phase 9.

## Phase 8: EventBridge and Lambda

Goal: add production-style event routing and scheduled processing.

Why this phase exists: EventBridge and Lambda are useful when we want cloud-managed routing and scheduled/background work without keeping everything inside one Spring process. This phase should come after the local event flow is stable.

- [x] Define event types like `UNUSUAL_FLIGHT` and `HIGH_TRAFFIC`
- [x] Publish selected events to EventBridge
- [x] Create EventBridge routing rules
- [x] Add anomaly-processing Lambda
- [x] Add scheduled analytics Lambda
- [x] Store Lambda outputs in DynamoDB or S3

Initial cloud analytics slice:

- `infrastructure/aws/event-contract.json` documents version 1 event details. The Spring analytics consumer publishes `HIGH_TRAFFIC` events to the configured custom bus. `UNUSUAL_FLIGHT` is reserved in the contract; no per-aircraft anomaly detector emits it yet.
- `infrastructure/aws/skylens-eventbridge-lambda.yaml` creates the custom bus, a rule that routes `HIGH_TRAFFIC` to the anomaly processor, an hourly schedule, two Lambda functions, and a DynamoDB results table with 90-day TTL.
- Package `anomaly_processor.py` and `scheduled_analytics.py` as ZIP files and upload them to the artifact bucket before deploying the CloudFormation stack. Configure the application role with `events:PutEvents` on the created bus and set `SKYLENS_EVENT_BUS` to its name.
- The anomaly processor stores idempotent high-traffic result records. The scheduled function summarizes the previous complete UTC hour into average and peak observed aircraft counts and top callsign prefixes.
- Results are stored in DynamoDB, not S3. They are not exposed to the UI until Phase 9. This phase is infrastructure and application code only; it does not deploy cloud resources.

## Phase 9: Insights API

Goal: expose analytics to the frontend.

Why this phase exists: the frontend should not read directly from storage tables or raw analytics files. The Insights API gives the UI clean endpoints that hide the storage details and return user-ready summaries.

- [x] Create Insights service layer
- [x] Add `GET /insights/summary`
- [x] Add `GET /insights/busy-times`
- [x] Add `GET /insights/anomalies`
- [x] Read insights from DynamoDB
- [x] Add frontend insights panel

The API reads the Phase 8 results table using its `resultType` partition key and descending `resultId` sort order. It returns the latest hourly summary, recent hourly summaries (limit 1–100), and recent `HIGH_TRAFFIC` / `UNUSUAL_FLIGHT` records (limit 1–100). The backend endpoints and UI stay disabled until `skylens.insights.enabled=true` and the results table is deployed/configured. The UI displays empty, loading, and setup/error states. Callsign prefixes are labelled as approximate, and traffic values describe observed snapshots.

## Phase 10: Polish

Goal: make the app feel useful and stable.

Why this phase exists: polish is where the project becomes easier to run, demo, and extend. This includes caching, user profiles, observability, deployment setup, and clearer README instructions.

- [ ] Add Redis caching
- [ ] Add user profiles and saved locations
- [ ] Add heatmap layer
- [ ] Add structured logging
- [ ] Add health checks
- [ ] Add deployment configs
- [ ] Add README setup instructions

## Working Rules

- Keep each phase runnable before moving on.
- Prefer direct, testable slices over large hidden rewrites.
- Check off this file after each completed task.
- If a phase becomes too large, split it into a smaller milestone.
