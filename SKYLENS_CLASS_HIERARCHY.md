# SkyLens Classes and Hierarchy

This is the structural companion to [SKYLENS_ARCHITECTURE_EXPLAINED.md](SKYLENS_ARCHITECTURE_EXPLAINED.md). The architecture guide explains the runtime behavior; this file is a map of the source tree, class relationships, and the reason each class exists.

In the diagrams below, arrows mean “uses” or “sends data to,” not Java inheritance. The only significant explicit inheritance/implementation relationship in the application layer is `FlightWebSocketHandler extends TextWebSocketHandler` and `WebSocketConfig implements WebSocketConfigurer`.

## 1. Source Tree at a Glance

```text
skylens.backend
├── SkylensApplication
├── config/                         Spring and integration configuration
│   ├── KafkaTopicConfig
│   ├── OpenSkyConfig
│   ├── OpenSkyProperties
│   ├── SecurityConfig
│   └── WebSocketConfig
├── flight/                         Flight domain and ingestion pipeline
│   ├── FlightController
│   ├── OpenSkyFlightService
│   ├── FlightEventMapper
│   ├── FlightUpdateProducer
│   ├── FlightUpdateConsumer
│   ├── FlightIngestionScheduler
│   ├── FlightRouteService
│   ├── FlightNotificationTracker
│   ├── FlightProximityFilter
│   └── data records and small processing helpers
├── location/                       Watch zone and distance rules
│   ├── WatchZoneService
│   ├── WatchZoneProperties
│   ├── WatchZone
│   └── DistanceCalculator
├── realtime/                       WebSocket transport and message records
│   ├── FlightWebSocketHandler
│   ├── FlightRealtimeUpdate
│   ├── FlightZoneEntryAlert
│   ├── RealtimeController
│   └── RealtimeStatus
├── storage/                         Optional AWS persistence (disabled by default)
│   ├── StorageProperties
│   ├── AwsStorageConfig
│   ├── FlightStorageConsumer
│   ├── FlightStorageService
│   └── FlightArchiveRecord
├── analytics/                       Optional snapshot analytics (disabled by default)
    ├── AnalyticsProperties
    ├── AnalyticsConfig
    ├── FlightAnalyticsConsumer
    ├── FlightAnalyticsService
    ├── AnalyticsEventPublisher
    └── FlightAnalyticsSnapshot
└── insights/                        Optional query API over saved analytics results
    ├── InsightsProperties
    ├── InsightsConfig
    ├── InsightsController
    ├── InsightsService
    └── response records

skylens/frontend/src
├── main.jsx                         Browser entry point
├── App.jsx                           Map, panel, state, API/WebSocket behavior
└── styles.css                        Visual system and responsive layout
```

`RealtimeController` belongs to `skylens.backend.realtime` and uses `WatchZoneService` from the location package. `FlightProximityFilter` is in the `flight` package and uses `DistanceCalculator` from `location`. The records are placed alongside the subsystem that owns or consumes their meaning.

## 2. Runtime Dependency Hierarchy

### Snapshot ingestion and publish

```mermaid
flowchart TD
    Browser[React App.jsx] -->|POST /flights/publish| FlightController
    Scheduler[FlightIngestionScheduler, optional] --> FlightUpdateProducer
    FlightController --> FlightUpdateProducer
    FlightUpdateProducer --> OpenSkyFlightService
    OpenSkyFlightService --> OpenSkyConfig
    OpenSkyConfig --> OpenSkyProperties
    OpenSkyFlightService --> Raw[OpenSkyStatesResponse]
    Raw --> FlightEventMapper
    FlightEventMapper --> Events[List of FlightEvent]
    Events --> Message[FlightUpdateMessage]
    FlightUpdateProducer -->|KafkaTemplate send| Topic[Kafka: flight-updates]
    Message --> Topic
    FlightUpdateProducer -->|HTTP result| Response[FlightPublishResponse]
    FlightController --> Response
```

### Realtime consumption, filtering, and notifications

```mermaid
flowchart TD
    Topic[Kafka: flight-updates] --> Consumer[FlightUpdateConsumer]
    Consumer --> StatusService[FlightConsumerStatusService]
    StatusService --> Status[FlightConsumerStatus]
    Consumer --> RouteService[FlightRouteService active-flight index]
    Consumer --> ZoneService[WatchZoneService]
    ZoneService --> Zone[WatchZone]
    Consumer --> Filter[FlightProximityFilter]
    Filter --> Calculator[DistanceCalculator]
    Filter --> Nearby[List of NearbyFlightEvent]
    Nearby --> Tracker[FlightNotificationTracker]
    Tracker --> Entries[Newly entered nearby flights]
    Consumer --> Snapshot[FlightRealtimeUpdate]
    Consumer --> Alert[FlightZoneEntryAlert per entry]
    Snapshot --> Handler[FlightWebSocketHandler]
    Alert --> Handler
    Handler --> Browser[React App.jsx]
    Topic --> StorageConsumer[FlightStorageConsumer, optional]
    StorageConsumer --> StorageService[FlightStorageService]
    StorageService --> Dynamo[(DynamoDB latest state)]
    StorageService --> S3[(S3 compressed history)]
    Topic --> AnalyticsConsumer[FlightAnalyticsConsumer, optional]
    AnalyticsConsumer --> AnalyticsService[FlightAnalyticsService]
    AnalyticsService --> AnalyticsTable[(DynamoDB hourly analytics)]
```

### Zone configuration

```mermaid
flowchart LR
    Properties[application.properties skylens.location.*] --> ZoneProperties[WatchZoneProperties]
    LocationConfig --> ZoneProperties
    ZoneProperties --> WatchZoneService
    RealtimeController --> WatchZoneService
    WatchZoneService --> CurrentZone[AtomicReference WatchZone]
    CurrentZone --> FlightUpdateConsumer
    CurrentZone --> ReactUI[React map and zone circle]
```

## 3. Package Responsibilities

### `skylens.backend`

The root package contains `SkylensApplication`, the Spring Boot entry point. It enables Spring scheduling so the optional polling scheduler can be activated by configuration.

### `skylens.backend.config`

Spring configuration classes create or register integration objects and bind configuration. They keep setup decisions outside the flight-processing code.

### `skylens.backend.flight`

Owns the aircraft data model and the primary flow from OpenSky to Kafka. It also contains proximity selection, entry tracking, route enrichment, and flight-related HTTP endpoints.

### `skylens.backend.location`

Owns the watch-zone value, its configurable defaults, in-memory active value, and geographic distance calculation. These classes let the flight pipeline apply one consistent zone definition.

### `skylens.backend.realtime`

Owns WebSocket setup, connected-session lifecycle, the two outbound message shapes, and realtime status reporting. It transports updates; it does not fetch flight data or decide which aircraft are nearby.

### `skylens/frontend/src`

The frontend is currently a small React application. `App.jsx` is the main component and owns the browser-facing state and interactions. `main.jsx` mounts it, and `styles.css` defines the UI. This UI does not mirror the Java classes: it consumes their JSON contracts.

## 4. Class and Record Directory

### Application and configuration

| Type | Kind | Why it exists | Main connections |
| --- | --- | --- | --- |
| `SkylensApplication` | Spring Boot application | Starts the application and enables scheduled tasks. | Spring component scan; `FlightIngestionScheduler` uses scheduling when enabled. |
| `OpenSkyProperties` | Configuration record | Binds `opensky.base-url` into a typed value. | Read by `OpenSkyConfig`. |
| `OpenSkyConfig` | Spring configuration | Creates the OpenSky `RestClient` with its configured base URL. | Injected into `OpenSkyFlightService`. |
| `SecurityConfig` | Spring configuration | Defines the current development security policy: all requests are permitted and CSRF is disabled. | Applies to HTTP requests. It is not per-user authorization. |
| `KafkaTopicConfig` | Conditional Spring configuration | Creates `flight-updates` when `skylens.kafka.auto-create-topics=true`, including its configured message limit. | Kafka Admin and `application.properties`. |
| `WebSocketConfig` | WebSocket configuration | Registers `/ws/flights` and attaches the application handler. | Implements Spring's `WebSocketConfigurer`; uses `FlightWebSocketHandler`. |
| `LocationConfig` | Spring configuration | Enables binding for `WatchZoneProperties`. | Creates configuration properties consumed by `WatchZoneService`. |
| `StorageProperties` | Configuration record | Binds storage enablement, AWS region, table/bucket names, TTL, and listener group. | Used by AWS client configuration and storage service. |
| `AwsStorageConfig` | Conditional Spring configuration | Creates regional AWS SDK v2 DynamoDB and S3 clients only when `skylens.storage.enabled=true`; uses the default credentials chain. | Creates clients consumed by `FlightStorageService`. |

### Flight ingestion and Kafka

| Type | Kind | Why it exists | Main connections |
| --- | --- | --- | --- |
| `FlightController` | REST controller | Exposes raw flight retrieval, manual publish, consumer status, and selected-flight route lookup. It validates bounding-box input before calling the service. | Uses `OpenSkyFlightService`, `FlightUpdateProducer`, `FlightConsumerStatusService`, and `FlightRouteService`. |
| `OpenSkyFlightService` | Service | Makes the HTTP request to OpenSky `/states/all` and returns the upstream response model. | Uses the configured `RestClient`; returns `OpenSkyStatesResponse`. |
| `OpenSkyStatesResponse` | Data record | Models the raw OpenSky JSON response, including its timestamp and positional state vectors. | Returned by `OpenSkyFlightService`, consumed by `FlightEventMapper`. |
| `FlightEventMapper` | Component | Converts positional OpenSky values into named SkyLens aircraft records and skips vectors without map coordinates. It contains the upstream array-index knowledge in one place. | Input `OpenSkyStatesResponse`; output `FlightEvent` list. |
| `FlightUpdateProducer` | Service | Fetches, normalizes, packages, and publishes snapshots to Kafka. It waits for broker acknowledgement and retries within configured limits. | Uses `OpenSkyFlightService`, `FlightEventMapper`, and `KafkaTemplate`; returns `FlightPublishResponse`. |
| `FlightUpdateMessage` | Kafka record | Defines the normalized snapshot contract: OpenSky time plus a list of `FlightEvent` values. | Written by producer; consumed by listener. |
| `FlightPublishResponse` | HTTP response record | Reports the topic, normalized flight count, and OpenSky timestamp after a successful Kafka publish. | Returned from `POST /flights/publish`. |
| `FlightIngestionScheduler` | Conditional scheduled component | Optionally invokes the producer on a configured fixed delay. Keeping polling optional avoids unexpected external requests during development. | Uses `FlightUpdateProducer`; exists only when ingestion is enabled. |
| `FlightUpdateConsumer` | Kafka listener component | Coordinates consumer status, active-flight indexing, proximity filtering, zone-entry detection, and WebSocket broadcasts for every snapshot. | Uses `FlightConsumerStatusService`, `FlightRouteService`, `WatchZoneService`, `FlightProximityFilter`, `FlightNotificationTracker`, and `FlightWebSocketHandler`. |
| `FlightConsumerStatusService` | In-memory service | Counts consumed snapshots and retains the latest count/time for diagnostics. | Writes/returns `FlightConsumerStatus`; queried through `FlightController`. |
| `FlightConsumerStatus` | Status record | JSON shape for the latest consumer diagnostics. | Returned by `GET /flights/consumer-status`. |

### Optional persistence

| Type | Kind | Why it exists | Main connections |
| --- | --- | --- | --- |
| `FlightStorageConsumer` | Conditional Kafka listener | Reads the shared `flight-updates` topic in its own consumer group when storage is enabled. | Receives `FlightUpdateMessage`; delegates to `FlightStorageService`. |
| `FlightStorageService` | Conditional service | Writes per-aircraft latest state using timestamp-guarded DynamoDB puts, then writes a versioned gzip JSON snapshot to S3. | Uses `DynamoDbClient`, `S3Client`, `ObjectMapper`, and `StorageProperties`. |
| `FlightArchiveRecord` | Archive data record | Gives historical objects an explicit schema version, source snapshot time, archive time, and normalized flight list. | Serialized by `FlightStorageService` before gzip and S3 upload. |

### Optional analytics

| Type | Kind | Why it exists | Main connections |
| --- | --- | --- | --- |
| `AnalyticsProperties` | Configuration record | Binds the analytics flag, table, threshold, TTL, group, and AWS region. | Enabled by `AnalyticsConfig`; read by analytics service/listener. |
| `AnalyticsConfig` | Conditional Spring configuration | Enables analytics properties and supplies a DynamoDB client when analytics is enabled independently of storage. | Shares the storage DynamoDB client if one already exists. |
| `AnalyticsEventPublisher` | Conditional EventBridge publisher | Publishes selected high-traffic snapshots using the versioned event detail contract. | Uses the EventBridge client and `AnalyticsProperties`; called by `FlightAnalyticsService`. |
| `FlightAnalyticsConsumer` | Conditional Kafka listener | Reads flight snapshots in its own group and delegates analytics work. | Receives `FlightUpdateMessage`; calls `FlightAnalyticsService`. |
| `FlightAnalyticsService` | Conditional service | Calculates one idempotent snapshot observation and persists it to DynamoDB. | Writes the analytics table; uses `FlightAnalyticsSnapshot`. |
| `FlightAnalyticsSnapshot` | Analytics record | Represents per-snapshot counts, callsign prefix frequencies, high-traffic flag, UTC hour, and expiry. | Built and stored by `FlightAnalyticsService`. |

### Insights API

| Type | Kind | Why it exists | Main connections |
| --- | --- | --- | --- |
| `InsightsProperties` | Configuration record | Binds the API feature flag, AWS region, and results table name. | Enables `InsightsConfig` and is read by `InsightsService`. |
| `InsightsConfig` | Conditional Spring configuration | Supplies a DynamoDB client when insights are enabled independently of ingestion. | Reuses an existing DynamoDB client if storage or analytics already created one. |
| `InsightsController` | Conditional REST controller | Exposes summary, busy-times, and anomaly endpoints with bounded list sizes. | Delegates to `InsightsService`. |
| `InsightsService` | Conditional query service | Queries the results table by result type and decodes the persisted JSON records. | Uses `DynamoDbClient`; returns `InsightsSummary`, `HourlyTrafficSummary`, and `AnomalyInsight`. |
| Response records | API data records | Provide stable UI-facing shapes for aggregate summaries and traffic flags. | Serialized by Spring MVC and consumed by the React Insights panel. |

### Flight and proximity models

| Type | Kind | Why it exists | Main connections |
| --- | --- | --- | --- |
| `FlightEvent` | Domain record | Gives one aircraft state named fields such as ICAO24, callsign, position, altitude, heading, speed, and timestamps. | Mapper output; Kafka payload and frontend snapshot item. |
| `NearbyFlightEvent` | Domain record | Couples a `FlightEvent` with distance to the active zone center. | Produced by `FlightProximityFilter`; consumed by tracker and serialized in realtime updates. |
| `FlightProximityFilter` | Component | Computes distance for each positioned flight, filters by zone radius, and sorts closest first. | Uses `DistanceCalculator` and `WatchZone`; returns `NearbyFlightEvent` values. |
| `FlightNotificationTracker` | In-memory service | Compares current zone membership with the previous snapshot to detect new entries and re-arm after an aircraft leaves. The first snapshot initializes a baseline. | Called by `FlightUpdateConsumer`; uses ICAO24 as the stable aircraft key. |
| `FlightRouteService` | Service | On selection, checks the requested aircraft/callsign against the latest snapshot and performs optional ADSBDB callsign enrichment. It caches successful and not-found outcomes in memory. | Called by `FlightController`; latest flight index is refreshed by `FlightUpdateConsumer`; result is `FlightRouteDetails`. |
| `FlightRouteDetails` | HTTP response record | Holds callsign, airline, airport codes/names/cities, provider, and route match status. | Returned by selected-aircraft route endpoint and rendered by `App.jsx`. |

### Location and watch-zone types

| Type | Kind | Why it exists | Main connections |
| --- | --- | --- | --- |
| `WatchZoneProperties` | Configuration record | Binds default latitude, longitude, and radius from `skylens.location.*`. | Created through `LocationConfig`; read by `WatchZoneService`. |
| `WatchZone` | Value record | Represents a zone's center coordinates and radius. It is the input to filtering and the JSON contract for zone endpoints and realtime messages. | Stored by `WatchZoneService`; consumed by filter and controller. |
| `WatchZoneService` | In-memory service | Stores the active zone in an `AtomicReference`, giving controllers and consumers a thread-safe current value. | Initialized from properties; read/updated by `RealtimeController`; read by consumer. |
| `DistanceCalculator` | Component | Calculates point-to-point kilometres using the Haversine formula. | Used by `FlightProximityFilter`; the React UI separately calculates a display distance for selected-flight details. |

### Realtime transport and messages

| Type | Kind | Why it exists | Main connections |
| --- | --- | --- | --- |
| `FlightWebSocketHandler` | Spring WebSocket handler | Tracks open sessions, serializes outbound records to JSON, sends text messages, and drops sessions that are closed or fail to send. | Extends `TextWebSocketHandler`; receives snapshot and entry-alert broadcasts; registered by `WebSocketConfig`. |
| `FlightRealtimeUpdate` | WebSocket record | Defines the `flight-snapshot` payload consumed by the map. | Constructed by `FlightUpdateConsumer`; broadcast by handler. |
| `FlightZoneEntryAlert` | WebSocket record | Defines the distinct `zone-entry` event, including stable ID, aircraft identity, distance, zone, and timestamps. | Constructed by consumer; broadcast by handler; displayed/deduplicated by frontend. |
| `RealtimeController` | REST controller | Exposes the active WebSocket endpoint/count and read/update operations for the watch zone. | Uses `FlightWebSocketHandler` and `WatchZoneService`. |
| `RealtimeStatus` | HTTP response record | Reports the endpoint path and active connection count. | Returned by `GET /realtime/status`. |
| `realtime-test.html` | Static diagnostic page | Provides a lightweight browser client for inspecting realtime messages and requesting snapshots without the React UI. | Connects to `/ws/flights` and calls `/flights/publish`. |

### Frontend modules

| Module | Kind | Why it exists |
| --- | --- | --- |
| `main.jsx` | Browser entry point | Imports Leaflet and app styles, then mounts `App` inside React Strict Mode. |
| `App.jsx` | React component | Owns map and panel state; connects to WebSocket; renders aircraft, watch zone, flight details, zone-entry alerts, and controls; calls the REST endpoints to edit zone, request snapshots, and look up a selected flight. |
| `InsightsPanel` | React component | Reads saved summary, busy-hour, and traffic-flag endpoints and displays loading/empty/error states. | Fetches the three `/insights/*` endpoints without blocking live map updates. |
| `Metric` | React function component | Renders one summary metric card. |
| `Detail` | React function component | Renders one aircraft detail field. |
| `styles.css` | Stylesheet | Defines map/panel layout, colors, responsive behavior, and alert presentation. |

The frontend currently has one primary stateful component rather than a larger component hierarchy. Splitting `App.jsx` into hooks and smaller components can happen as the UI grows; it is not necessary for the backend class structure.

## 5. Message and Request Relationships

These are the most important “who creates what” connections:

```text
OpenSky response
  └─ OpenSkyStatesResponse
       └─ FlightEventMapper
            └─ FlightEvent list
                 └─ FlightUpdateMessage
                      └─ Kafka
                           └─ FlightUpdateConsumer
                                ├─ FlightConsumerStatus
                                ├─ NearbyFlightEvent list
                                ├─ FlightRealtimeUpdate
                                └─ FlightZoneEntryAlert(s)
                                     └─ FlightWebSocketHandler
```

And for a selected aircraft:

```text
React selection
  -> GET /flights/{icao24}/route?callsign=...
      -> FlightController
          -> FlightRouteService checks latest snapshot
              -> optional ADSBDB callsign lookup
                  -> FlightRouteDetails
                      -> React detail panel
```

## 6. Why the Types Are Split This Way

- **Controller vs service:** controllers define HTTP contracts and validate input; services own calls, state, and application operations.
- **Raw response vs normalized event:** `OpenSkyStatesResponse` preserves the external provider shape; `FlightEvent` is the internal contract used by Kafka, WebSocket, and UI.
- **Snapshot vs aircraft:** OpenSky and Kafka operate on snapshots, while individual aircraft are `FlightEvent` values. Keeping both makes timestamps and lists explicit.
- **Flight vs nearby flight:** proximity is contextual to one watch zone. `NearbyFlightEvent` keeps distance alongside the original aircraft without changing the base `FlightEvent` contract.
- **Snapshot vs alert WebSocket records:** snapshots are frequent state updates; `FlightZoneEntryAlert` is an event that should be shown once. Separate types let the UI branch on `type`.
- **Zone properties vs zone service:** properties establish defaults; the service owns the runtime value that can be changed while the application is running.
- **Configuration vs integration client:** `OpenSkyConfig` builds the HTTP client once; flight services focus on request/response behavior.

## 7. State Ownership and Lifetime

| State | Owner | Lifetime |
| --- | --- | --- |
| Current active watch zone | `WatchZoneService` | Backend process; resets to property defaults on restart. |
| Latest active-flight callsign index | `FlightRouteService` | Refreshed for each consumed snapshot; memory only. |
| Route lookup cache | `FlightRouteService` | Memory only; 30-minute TTL per callsign. |
| Consumer counters and latest receive time | `FlightConsumerStatusService` | Backend process; resets on restart. |
| Previously inside-zone ICAO24 values and baseline flag | `FlightNotificationTracker` | Backend process; resets on restart. |
| Latest aircraft records | DynamoDB `skylens-latest-flights` | Durable; TTL makes records eligible for asynchronous removal 24 hours after the latest snapshot. |
| Historical snapshots | S3 objects under `flights/` | Durable until lifecycle expiry (90 days by default). |
| Per-snapshot analytics observations | DynamoDB `skylens-hourly-analytics` | Durable; TTL makes rows eligible for asynchronous removal after 90 days. |
| Open WebSocket sessions | `FlightWebSocketHandler` | While browser connections remain open; not durable. |
| Current snapshot and recent alert IDs | React `App` state/refs | Current browser page session; lost on refresh. |

When opt-in storage is deployed, DynamoDB holds latest state with asynchronous TTL cleanup and S3 holds snapshot archives subject to lifecycle expiry. There is still no durable alert store. Kafka retention is managed by Kafka and is not used by the browser as a replay API. Without the storage flag and AWS resources, persistence is inactive.

## 8. Reading the Hierarchy When Adding a Feature

When adding a new feature, start from the kind of work:

1. Add an HTTP operation to the controller that owns the endpoint (`FlightController` or `RealtimeController`).
2. Put the operation in an existing service or create a service if it owns separate state or an external integration.
3. Use or add a record for the JSON/Kafka boundary rather than returning internal framework types.
4. If the feature consumes every flight snapshot, add the processing to a consumer or a separate Kafka listener rather than making another OpenSky request.
5. If the browser needs a live change, define a typed realtime message and handle it in `App.jsx` by its `type`.
6. Update both Markdown guides and `SKYLENS_PLAN.md` when the design or implemented status changes.

For example, latest-flight persistence is implemented as a separate conditional consumer and storage service reading `FlightUpdateMessage`, not a database call added to `FlightController`. That preserves Kafka's role as the shared input stream.
