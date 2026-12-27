# SkyLens Architecture Explained

This guide describes the system that is implemented today: what happens from an OpenSky request through Kafka to the map, how watch-zone alerts are detected, what state is kept in memory, and where the current boundaries are. It is intended to explain the reasons behind the design as well as the class names.

For a visual system diagram, see [SKYLENS_ARCHITECTURE_DIAGRAM.md](SKYLENS_ARCHITECTURE_DIAGRAM.md). For a visual package tree, dependency diagrams, and a class-by-class directory, see [SKYLENS_CLASS_HIERARCHY.md](SKYLENS_CLASS_HIERARCHY.md). For planned work, see [SKYLENS_PLAN.md](SKYLENS_PLAN.md).

## 1. What SkyLens Does

SkyLens is a live aircraft map centered on a user-configurable watch zone. OpenSky supplies aircraft state vectors. The backend turns those vectors into SkyLens flight objects, publishes a snapshot to Kafka, and pushes consumed snapshots to browsers over a WebSocket. It also compares successive snapshots with the active zone and sends an alert when an aircraft is newly observed inside it.

The current main data path is:

```text
OpenSky REST API
       │
       ▼
OpenSkyFlightService ── FlightEventMapper
       │                       │
       └──── FlightUpdateProducer
                       │
                       ▼
                Kafka: flight-updates
                       │
                       ▼
                FlightUpdateConsumer
                   ┌───┴───────────┐
                   ▼               ▼
          zone/proximity logic   status tracking
                   │
             WebSocket handler
                ┌──┴───────┐
                ▼          ▼
          flight-snapshot  zone-entry
                │          │
                └────┬─────┘
                     ▼
                React map UI
```

The raw flight endpoint and optional selected-flight route lookup are separate HTTP paths. The browser does not call OpenSky directly.

## 2. The Main Architectural Choices

### Backend owns external data access

The frontend talks to SkyLens endpoints. Spring calls OpenSky and the optional route provider. This keeps provider formats and network failures away from the browser and lets the backend normalize and validate the data.

### Kafka separates collection from delivery

The producer fetches and publishes a flight snapshot. Independent Kafka consumers process it: the realtime consumer serves the map, the optional storage consumer persists latest state and archives snapshots, and the optional analytics consumer stores hourly observations. The browser can disconnect without preventing ingestion, and downstream consumers do not make additional OpenSky requests.

Kafka is a buffer and distribution point, not a permanent archive in this design. The current application does not store historical flight records.

### Flight data has an app-owned shape

OpenSky returns positional arrays. `FlightEventMapper` converts them into named `FlightEvent` fields before the Kafka message is published. Downstream code and the React UI therefore do not need to remember which OpenSky array index means longitude, altitude, or speed.

### WebSocket pushes updates to the map

The browser opens `/ws/flights` once and receives JSON messages as the consumer processes snapshots. It does not poll for aircraft positions. The UI retries disconnected WebSocket connections with an increasing delay.

## 3. Runtime Flow: Publishing a Snapshot

The map's **Request snapshot** button and `POST /flights/publish` start this flow:

1. `FlightController` calls `FlightUpdateProducer.publishLatestFlights()`.
2. `FlightUpdateProducer` asks `OpenSkyFlightService` for the global `/states/all` snapshot.
3. `OpenSkyFlightService` uses the configured OpenSky `RestClient` and maps the JSON body to `OpenSkyStatesResponse`.
4. `FlightEventMapper` converts state vectors that have both latitude and longitude into `FlightEvent` records. Vectors without coordinates are skipped because they cannot be placed on the map.
5. `FlightUpdateProducer` wraps the normalized list and OpenSky's snapshot time in `FlightUpdateMessage`.
6. The producer sends the message to `flight-updates` with the Kafka key `latest`, waits for broker acknowledgement, and retries a failed send up to the configured attempt count.
7. When Kafka acknowledges the send, the HTTP endpoint returns `FlightPublishResponse`. If OpenSky or Kafka fails, the request does not report a successful publish.
8. `FlightUpdateConsumer` receives the message for realtime processing. When enabled, `FlightStorageConsumer` writes latest state and history, while `FlightAnalyticsConsumer` calculates and stores an analytics observation. Each uses its own consumer group.

The HTTP response only confirms the producer's Kafka send. It does not wait for the consumer or the browser to finish processing the snapshot.

### Scheduled publishing

`FlightIngestionScheduler` can call the same producer on a fixed delay. It is conditional on `skylens.ingestion.enabled=true` and is disabled in the checked-in properties. Manual publishing is available without enabling a timer.

## 4. Runtime Flow: Consuming and Broadcasting

For every `FlightUpdateMessage`, `FlightUpdateConsumer`:

1. Updates the in-memory counters and timestamp in `FlightConsumerStatusService`.
2. Gives the latest flight list to `FlightRouteService`, which uses it to confirm that an aircraft and callsign are still present before looking up optional route details.
3. Reads the current `WatchZone` from `WatchZoneService`.
4. Calculates distances for positioned flights and filters/sorts flights within the zone using `FlightProximityFilter` and `DistanceCalculator`.
5. Compares the nearby list with the previous snapshot using `FlightNotificationTracker`. The first received snapshot establishes the baseline. Aircraft already inside at startup therefore do not create an arrival alert. A later aircraft entering creates one entry; leaving removes it from the tracked set so a future re-entry can create another.
6. Broadcasts one `flight-snapshot` message containing the capped flight lists, counts, timestamp, and active zone.
7. Broadcasts one separate `zone-entry` message for each newly detected entry. Its `alertId` combines the normalized ICAO24 identifier and OpenSky snapshot time so the browser can ignore duplicate delivery.

The full nearby list is used for entry detection before the browser payload is capped. A busy snapshot can therefore produce a zone-entry event even if the aircraft is beyond the UI broadcast limit.

### Snapshot message

The JSON message type is `flight-snapshot`. It includes:

- `snapshotsConsumed`, `stateCount`, `normalizedFlightCount`, and `nearbyFlightCount` counters. In the current consumer, `stateCount` and `normalizedFlightCount` both equal the normalized `FlightEvent` count; `lastStateCount` in `FlightConsumerStatus` is also that count. These names reflect earlier pipeline terminology and are candidates for cleanup later.
- `watchZone`, `openSkyTime`, and the backend `receivedAt` timestamp.
- `flights`, a capped list of normalized `FlightEvent` records.
- `nearbyFlights`, a capped list of `{ flight, distanceKm }` records sorted closest first.

A shortened example looks like this (the real `FlightEvent` object has additional altitude, speed, timestamp, and transponder fields):

```json
{
  "type": "flight-snapshot",
  "snapshotsConsumed": 12,
  "stateCount": 420,
  "normalizedFlightCount": 420,
  "nearbyFlightCount": 3,
  "watchZone": { "latitude": 40.7128, "longitude": -74.006, "radiusKm": 50.0 },
  "openSkyTime": 1780000000,
  "receivedAt": "2026-10-24T14:12:00Z",
  "flights": [{ "icao24": "a1b2c3", "callsign": "UAL123", "longitude": -73.9, "latitude": 40.8 }],
  "nearbyFlights": [{ "flight": { "icao24": "a1b2c3", "callsign": "UAL123" }, "distanceKm": 14.2 }]
}
```

### Zone-entry message

The JSON message type is `zone-entry`. It contains `alertId`, `occurredAt`, `openSkyTime`, `icao24`, `callsign`, `distanceKm`, and the `watchZone` that was used for the check. This message is deliberately separate from the snapshot so the UI can treat it as an alert, not another aircraft update.

For example:

```json
{
  "type": "zone-entry",
  "alertId": "a1b2c3:1780000000",
  "occurredAt": "2026-10-24T14:12:00Z",
  "openSkyTime": 1780000000,
  "icao24": "a1b2c3",
  "callsign": "UAL123",
  "distanceKm": 14.2,
  "watchZone": { "latitude": 40.7128, "longitude": -74.006, "radiusKm": 50.0 }
}
```

The backend tracker suppresses repeat events while an aircraft remains in the zone. The frontend also remembers up to 500 recently seen alert IDs and renders up to three dismissible alert cards. Dismissing an alert only hides it in that browser; it does not change the backend's current-zone tracking.

## 5. Data Shapes and Normalization

### OpenSky raw response

`OpenSkyStatesResponse` mirrors OpenSky's `time` and `states` fields. Each `states` entry is a list of values whose meaning is determined by its position. The mapper currently reads these indices:

| Index | SkyLens value |
| ---: | --- |
| 0 | ICAO24 address |
| 1 | callsign |
| 2 | origin country |
| 3 | position timestamp |
| 4 | last-contact timestamp |
| 5 | longitude |
| 6 | latitude |
| 7 | barometric altitude |
| 8 | on-ground flag |
| 9 | velocity |
| 10 | true track / heading |
| 11 | vertical rate |
| 13 | geometric altitude |
| 14 | squawk |
| 16 | position source |

Some fields are nullable in the upstream response. The mapper safely returns `null` for absent or non-number values and discards a state only when a usable position is missing.

### Normalized snapshot

`FlightEvent` is a single aircraft state. `FlightUpdateMessage` carries the OpenSky snapshot time and a list of `FlightEvent` objects. This is the Kafka message contract used by the consumer.

`NearbyFlightEvent` wraps a `FlightEvent` with a distance in kilometres from the active zone center. It is used in WebSocket payloads and in entry detection.

## 6. Watch Zone and Distance

The default latitude, longitude, and radius come from `skylens.location.*` properties and are bound to `WatchZoneProperties`. `WatchZoneService` stores the current zone in an `AtomicReference`, so a validated update is visible to the Kafka consumer without restarting the app.

The zone is available through:

```text
GET /realtime/watch-zone
PUT /realtime/watch-zone
```

The update endpoint requires finite coordinates within latitude/longitude bounds and a radius greater than 0 and no more than 1000 km. Settings are currently in-memory only; a backend restart restores the property defaults.

`DistanceCalculator` uses the Haversine formula with an Earth radius of 6371 km. `FlightProximityFilter` computes the distance for each flight, keeps those at or inside the radius, and sorts them by distance ascending.

## 7. HTTP and WebSocket Interfaces

### Flight endpoints

| Endpoint | Purpose |
| --- | --- |
| `GET /flights` | Return the raw OpenSky response. Accepts either no bounds or all four bounding-box parameters. |
| `POST /flights/publish` | Fetch, normalize, and publish one snapshot to Kafka. |
| `GET /flights/consumer-status` | Return in-memory consumer counters and the last processed snapshot timestamp. |
| `GET /flights/{icao24}/route?callsign=...` | Look up optional route details for a selected aircraft if its callsign is in the latest snapshot. |

Bounding-box parameters are `lamin`, `lomin`, `lamax`, and `lomax`. They must be supplied together; latitude and longitude must be within valid ranges, and each minimum must be less than its maximum.

The route endpoint queries the optional ADSBDB callsign API. It is separate from the core live position feed and may have no match. Its returned route is reference information, not a live flight plan guaranteed by OpenSky. The service caches outcomes in memory for 30 minutes by callsign, except temporary provider errors, which can be retried immediately.

### Realtime endpoints

| Endpoint | Purpose |
| --- | --- |
| `GET /realtime/status` | Return the WebSocket endpoint path and active browser connection count. |
| `GET /realtime/watch-zone` | Read the active zone. |
| `PUT /realtime/watch-zone` | Validate and update the active zone. |
| `ws://localhost:8080/ws/flights` | Receive `flight-snapshot` and `zone-entry` JSON messages. |

The WebSocket currently broadcasts to every connected session. There is no authentication, per-user zone subscription, or durable alert history.

## 8. Spring Boot and Configuration

`SkylensApplication` starts Spring Boot and enables scheduled jobs. Spring creates the services and components and injects their dependencies through constructors.

`application.properties` configures OpenSky, the route provider, Kafka, the watch-zone defaults, message limits, ingestion settings, and optional storage. AWS storage is disabled unless explicitly enabled. Common local values include:

```properties
opensky.base-url=https://opensky-network.org/api
spring.kafka.bootstrap-servers=localhost:9092
skylens.kafka.flight-updates-topic=flight-updates
skylens.kafka.consumer.group-id=skylens-realtime
skylens.kafka.consumer.enabled=true
skylens.kafka.auto-create-topics=true
skylens.ingestion.enabled=false
skylens.ingestion.poll-delay-ms=10000
skylens.realtime.max-broadcast-flights=500
skylens.location.latitude=40.7128
skylens.location.longitude=-74.0060
skylens.location.radius-km=50
skylens.storage.enabled=false
skylens.storage.region=${AWS_REGION:us-east-1}
skylens.storage.latest-flights-table=${SKYLENS_LATEST_FLIGHTS_TABLE:skylens-latest-flights}
skylens.storage.archive-bucket=${SKYLENS_FLIGHT_ARCHIVE_BUCKET:}
skylens.storage.latest-flight-ttl-seconds=86400
skylens.storage.kafka-group-id=skylens-storage
skylens.analytics.enabled=false
skylens.analytics.region=${AWS_REGION:us-east-1}
skylens.analytics.table-name=${SKYLENS_ANALYTICS_TABLE:skylens-hourly-analytics}
skylens.analytics.high-traffic-threshold=500
skylens.analytics.retention-seconds=7776000
skylens.analytics.kafka-group-id=skylens-analytics
skylens.analytics.event-bus-name=${SKYLENS_EVENT_BUS:skylens-events}
skylens.insights.enabled=false
skylens.insights.region=${AWS_REGION:us-east-1}
skylens.insights.results-table=${SKYLENS_INSIGHTS_RESULTS_TABLE:skylens-analytics-results}
```

The exact checked-in values are authoritative. In particular, the current Kafka consumer and topic auto-creation flags are enabled, while scheduled ingestion is disabled. The consumer listener attempts to connect automatically, and publishing cannot complete without a broker acknowledgement, so start the Compose broker before exercising the full realtime path.

The main tunable settings are:

| Property | Current value | Controls |
| --- | --- | --- |
| `opensky.base-url` | `https://opensky-network.org/api` | Base URL for live state requests. |
| `skylens.route-provider.base-url` | `https://api.adsbdb.com` | Optional callsign route enrichment. |
| `spring.kafka.bootstrap-servers` | `localhost:9092` | Kafka broker address. |
| `skylens.kafka.flight-updates-topic` | `flight-updates` | Topic written by the producer and read by the consumer. |
| `skylens.kafka.auto-create-topics` | `true` | Whether Spring registers the topic-creation bean. |
| `skylens.kafka.max-message-bytes` | `10485760` | Topic message-size setting when SkyLens creates the topic. |
| `skylens.kafka.producer.max-attempts` | `3` | Maximum producer send attempts. |
| `skylens.kafka.producer.retry-delay-ms` | `500` | Delay between failed send attempts. |
| `skylens.kafka.consumer.enabled` | `true` | Kafka listener container auto-start setting. |
| `skylens.kafka.consumer.group-id` | `skylens-realtime` | Consumer group identity. |
| `skylens.realtime.max-broadcast-flights` | `500` | Maximum aircraft entries in each browser snapshot payload. |
| `skylens.location.latitude` | `40.7128` | Default zone center latitude. |
| `skylens.location.longitude` | `-74.0060` | Default zone center longitude. |
| `skylens.location.radius-km` | `50` | Default zone radius. |
| `skylens.ingestion.enabled` | `false` | Whether scheduled publishing is installed. |
| `skylens.ingestion.poll-delay-ms` | `10000` | Delay between scheduled polls when enabled. |
| `skylens.storage.enabled` | `false` | Installs the AWS clients and storage Kafka listener only when true. |
| `skylens.storage.region` | `AWS_REGION` or `us-east-1` | AWS region for DynamoDB and S3 clients. |
| `skylens.storage.latest-flights-table` | `skylens-latest-flights` | DynamoDB table for one latest record per ICAO24. |
| `skylens.storage.archive-bucket` | empty | S3 bucket for compressed snapshot archives; required when storage is enabled. |
| `skylens.storage.latest-flight-ttl-seconds` | `86400` | TTL offset from snapshot time; DynamoDB cleanup is asynchronous. |
| `skylens.storage.kafka-group-id` | `skylens-storage` | Independent consumer group for persistence. |
| `skylens.analytics.enabled` | `false` | Installs the analytics consumer and DynamoDB writer only when true. |
| `skylens.analytics.table-name` | `skylens-hourly-analytics` | DynamoDB table for per-snapshot observations partitioned by UTC hour. |
| `skylens.analytics.high-traffic-threshold` | `500` | Flight count at which an observation is marked high traffic. |
| `skylens.analytics.retention-seconds` | `7776000` | TTL offset (90 days); DynamoDB cleanup is asynchronous. |
| `skylens.analytics.kafka-group-id` | `skylens-analytics` | Independent consumer group for analytics. |
| `skylens.analytics.event-bus-name` | `skylens-events` | Custom EventBridge bus for selected analytics events. |
| `skylens.insights.enabled` | `false` | Installs the Insights API and DynamoDB reader only when true. |
| `skylens.insights.results-table` | `skylens-analytics-results` | DynamoDB table written by the Phase 8 Lambda functions. |

Deploy `infrastructure/aws/skylens-storage.yaml` before enabling the listener, configure the bucket/table names, and grant the runtime role `dynamodb:PutItem` on the table and `s3:PutObject` under `flights/*`. AWS SDK clients use the default credential chain (such as a local profile or workload role); credentials should not be stored in application properties. Because the consumer uses the normal `latest` offset reset behavior, publish a fresh snapshot after first enabling it to seed storage.

Analytics can be enabled independently after deploying the hourly analytics table from the same template. Grant `dynamodb:PutItem` on that table and set `skylens.analytics.enabled=true`. Each message creates a deterministic observation keyed by UTC hour and OpenSky timestamp, so replaying an identical snapshot replaces that record instead of counting it twice. Callsign prefixes are only coarse airline groupings; the high-traffic flag is a configurable threshold and does not claim statistical anomaly detection.

Phase 8 adds `infrastructure/aws/skylens-eventbridge-lambda.yaml` and the event contract in `infrastructure/aws/event-contract.json`. Once Lambda ZIP artifacts are uploaded, the template creates a custom bus, routes `HIGH_TRAFFIC` to a persistence Lambda, and invokes a scheduled Lambda hourly to summarize the previous complete UTC hour. Both write idempotent records to a DynamoDB results table. The analytics runtime role needs `events:PutEvents` on the custom bus. `UNUSUAL_FLIGHT` is defined for future per-aircraft detectors but is not currently emitted. Lambda outputs are not available to the frontend until the Insights API phase.

### Insights API

When `skylens.insights.enabled=true`, `InsightsController` exposes `/insights/summary`, `/insights/busy-times`, and `/insights/anomalies`. `InsightsService` queries the results table by `resultType` and reads the stored JSON payloads; it does not scan the table. The table role needs `dynamodb:Query`. Recent-list limits are capped at 100. The frontend Insights panel fetches these endpoints, shows average/peak observed traffic, recent busy hours and high-traffic flags, and handles an unconfigured API without disrupting the live map. The API remains disabled by default and depends on Phase 8 results being written.

`KafkaTopicConfig` only creates the topic when the auto-create property is enabled. The local Docker Compose file runs a single-node Kafka broker with local-development message size limits. It is not a production Kafka topology.

`SecurityConfig` currently permits all requests and disables CSRF. This is a development configuration and does not provide user authentication or per-user data isolation.

## 9. Frontend Responsibilities

The Vite/React UI is under `skylens/frontend`.

- `main.jsx` imports Leaflet and application styles, then mounts `App` under React Strict Mode.
- `App.jsx` opens the WebSocket, holds the latest snapshot and watch-zone settings in React state, renders the Leaflet map and flight panel, and handles watch-zone edits, manual snapshot requests, selected-aircraft details, and zone-entry alerts.
- `styles.css` supplies the map, panel, responsive layout, and alert presentation.
- `vite.config.js` proxies `/flights`, `/realtime`, and `/ws` to Spring Boot during development.
- `npm run build` writes the packaged frontend to `skylens/src/main/resources/static`; Spring Boot serves those assets.

The browser receives normalized flight objects and never interprets OpenSky's positional arrays. It calculates a display distance from the selected flight to the zone center for the details panel; backend proximity filtering remains the source of the nearby list and alerts.

## 10. Failure Behavior and Operational Notes

- If OpenSky fails, the publish endpoint cannot create a new Kafka message.
- Kafka publish waits for acknowledgement and retries a bounded number of times. A broker outage makes `POST /flights/publish` fail rather than falsely report success.
- If Kafka is not available, the consumer cannot deliver new snapshots to the map. The React connection status describes the WebSocket connection, not Kafka health by itself.
- A browser that is disconnected misses transient snapshot and alert messages. Reconnecting receives future broadcasts; no latest-snapshot replay or alert-history endpoint exists yet.
- `FlightConsumerStatusService`, the active watch zone, the active-flight index in `FlightRouteService`, route cache, and zone-entry tracker are in-memory. Restarting the backend clears them.
- Entry detection compares snapshots, not a continuous trajectory. The first snapshot is a baseline. If an aircraft disappears from a snapshot while still physically inside coverage, a later reappearance can look like a new entry.
- The route provider may not know a callsign. Route enrichment is optional and must not be treated as guaranteed origin/destination data.
- `maxBroadcastFlights` limits payload size, not backend filtering or entry detection. Nearby flights are sorted closest first before the list is truncated.
- The WebSocket endpoint allows all origins in the current configuration. This and the permissive HTTP security configuration need review before exposing the service publicly.

## 11. Latest-flight Storage and Historical Archive

The storage implementation is optional and disabled by default. It uses AWS SDK v2 clients, an independent Kafka listener, and the CloudFormation template at `infrastructure/aws/skylens-storage.yaml`. The app expects the table and bucket to exist and does not create AWS resources at startup.

### Purpose and access patterns

The table represents the most recently received state for each aircraft. It is not a flight-history table and it does not replace the Kafka topic. The first supported access pattern is a direct read of one aircraft by its ICAO24 address. `FlightStorageConsumer` passes each `FlightUpdateMessage` to `FlightStorageService`, which conditionally upserts aircraft and writes one archive object per snapshot.

| Access pattern | Operation | Key |
| --- | --- | --- |
| Store or refresh one aircraft's latest state | Conditional `PutItem` / upsert | `icao24` partition key |
| Retrieve the latest state for a known aircraft | `GetItem` | `icao24` partition key |

The current UI's live map continues to be fed from WebSocket snapshots. The initial table design deliberately does not add a table scan or pretend it supports efficient geographic queries. If a later API needs to find all aircraft in a bounding box or radius from DynamoDB, that access pattern needs a separate spatial index design (for example, geohash cells and neighboring-cell queries) before adding an index.

### Table definition

Proposed table name: `skylens-latest-flights`.

| Attribute | DynamoDB type | Role |
| --- | --- | --- |
| `icao24` | String (`S`) | Partition key; normalized lowercase ICAO24 address. One item per aircraft/transponder. |
| `snapshotTime` | Number (`N`) | OpenSky snapshot timestamp in Unix seconds. Used to reject stale writes. |
| `expiresAt` | Number (`N`) | TTL epoch seconds; set to snapshot time plus configured retention (24 hours by default). |
| `callsign` | String (`S`, optional) | Latest reported callsign, if present. |
| `originCountry` | String (`S`, optional) | Country label reported by OpenSky. |
| `longitude` | Number (`N`) | Latest normalized longitude. |
| `latitude` | Number (`N`) | Latest normalized latitude. |
| `barometricAltitude` | Number (`N`, optional) | Latest pressure altitude in metres. |
| `geometricAltitude` | Number (`N`, optional) | Latest geometric altitude in metres. |
| `velocity` | Number (`N`, optional) | Latest speed in metres per second. |
| `heading` | Number (`N`, optional) | Latest true track in degrees. |
| `verticalRate` | Number (`N`, optional) | Latest vertical rate in metres per second. |
| `onGround` | Boolean (`BOOL`, optional) | Whether the aircraft is reported on the ground. |
| `observedAt` | Number (`N`, optional) | OpenSky last-contact time in Unix seconds, matching `FlightEvent.observedAt`. |
| `positionUpdatedAt` | Number (`N`, optional) | Time of the position report in Unix seconds. |
| `squawk` | String (`S`, optional) | Latest transponder code, if available. |
| `positionSource` | Number (`N`, optional) | OpenSky position-source enum value. |

Optional attributes should be omitted when the source field is absent. Numeric fields remain numbers and `onGround` remains a boolean so a future service does not have to parse display strings. No sort key is needed because each aircraft has one current item, not a series of items.

Example DynamoDB item:

```json
{
  "icao24": "a1b2c3",
  "snapshotTime": 1780000000,
  "expiresAt": 1780086400,
  "callsign": "UAL123",
  "originCountry": "United States",
  "longitude": -73.9,
  "latitude": 40.8,
  "barometricAltitude": 10668.0,
  "velocity": 235.2,
  "heading": 91.0,
  "onGround": false,
  "observedAt": 1779999997,
  "positionUpdatedAt": 1779999995,
  "squawk": "1234",
  "positionSource": 0
}
```

### Write ordering and idempotency

The writer should use `snapshotTime` in a condition such as:

```text
attribute_not_exists(snapshotTime) OR snapshotTime <= :incomingSnapshotTime
```

Use a full-item `PutItem` with this condition. DynamoDB replaces the entire existing item on a put, so optional attributes absent from a newer event do not accidentally retain stale values. Conditional writes are supported by `PutItem`; see the [DynamoDB PutItem API](https://docs.aws.amazon.com/amazondynamodb/latest/APIReference/API_PutItem.html). The expression makes repeat delivery of the same snapshot safe and prevents an older snapshot from replacing newer aircraft state. The `<=` comparison allows a duplicate of the same snapshot to refresh the same values. If DynamoDB reports a conditional-check failure, the consumer can treat that item as stale and continue processing the remaining aircraft.

`BatchWriteItem` cannot apply per-item condition expressions, so it cannot enforce this stale-write guard; see the [DynamoDB BatchWriteItem API](https://docs.aws.amazon.com/amazondynamodb/latest/APIReference/API_BatchWriteItem.html). Prefer conditional per-aircraft `PutItem` writes for the first reliable version. Batching can be revisited if the project accepts weaker stale-write protection or adds a different ordered-write strategy. This is a cost/throughput tradeoff that should be measured with the intended snapshot size before optimization.

### Indexes, capacity, and retention

- Start with only the partition key and no secondary index. The schema currently promises direct lookup by ICAO24, not spatial search.
- Use on-demand billing for an early development deployment so capacity does not require a forecast. It is pay-per-request; see AWS's [capacity-mode guide](https://docs.aws.amazon.com/amazondynamodb/latest/developerguide/capacity-mode.html). Production billing can be changed after write/read rates are measured.
- TTL is enabled on `expiresAt`. Rows are eligible for cleanup 24 hours after their last snapshot; DynamoDB removes expired rows asynchronously, so TTL is not an exact cleanup timer.
- Each consumed Kafka snapshot is serialized as `FlightArchiveRecord` (`schemaVersion`, `openSkyTime`, `archivedAt`, `flights`) and gzip-compressed. The deterministic key is partitioned by UTC year/month/day/hour under `flights/`, and the default S3 lifecycle expires those objects after 90 days.
- The CloudFormation template creates a PAY_PER_REQUEST table with server-side encryption and a private S3 bucket with public access blocked and lifecycle retention. Names and region remain deployment configuration rather than hard-coded account values.

### Consequences and limits

This design gives a compact latest-state record and a stable point lookup. It does not provide a cheap “list every aircraft near this location” operation. It also does not store route enrichment: that lookup is optional, provider-dependent, and not part of the OpenSky `FlightEvent` snapshot contract. `snapshotTime` and the position timestamps must be retained so callers can distinguish a recent state from one that has gone stale.

## 12. What Is Not Built Yet

Kafka feeds the realtime consumer and, when enabled, the independent storage and analytics consumers. EventBridge/Lambda processing is implemented as an optional cloud extension; production alert delivery, user accounts, and production deployment configuration remain future work.

Storage, analytics, EventBridge, Lambda, and Insights code are opt-in and require deployed CloudFormation resources, least-privilege runtime permissions, configured destinations, and their feature flags. The Kafka listeners do not replay old topic records automatically under the default `latest` offset reset policy. WebSocket snapshots and zone-entry alerts remain transient. The Insights panel displays persisted results only after the scheduled or event-triggered Lambdas have written records.
