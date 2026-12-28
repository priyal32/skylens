# SkyLens

SkyLens is a live aircraft map backed by a Spring Boot API, Kafka, and WebSocket updates.

## Project guides

- [Architecture explained](SKYLENS_ARCHITECTURE_EXPLAINED.md) — runtime flows, API contracts, data ownership, configuration, and current limitations.
- [Architecture flowchart](SKYLENS_ARCHITECTURE_DIAGRAM.svg) — standalone vector diagram of the runtime and optional AWS storage/analytics flows (AWS region: us-east-1).
- [Classes and hierarchy](SKYLENS_CLASS_HIERARCHY.md) — package tree, dependency diagrams, and why each class exists.
- [Implementation plan](SKYLENS_PLAN.md) — phased project checklist.

## Local development

Start Kafka from the backend directory:

```powershell
cd C:\Users\priyal\GitHub\SkyLens\SkyLens\skylens
docker compose up -d
```

In another terminal, start Spring Boot:

```powershell
cd C:\Users\priyal\GitHub\SkyLens\SkyLens\skylens
.\mvnw.cmd spring-boot:run
```

In a third terminal, start the React development server:

```powershell
cd C:\Users\priyal\GitHub\SkyLens\SkyLens\skylens\frontend
npm install
npm run dev
```

Open the Vite URL printed in the terminal (normally `http://localhost:5173`). The development server proxies flight API and WebSocket requests to Spring Boot on port 8080. Use **Request snapshot** in the map to ask the backend to fetch and publish the latest OpenSky data.

Add your CARTO Basemaps key to `skylens/frontend/.env.local`:

```properties
VITE_CARTO_API_KEY=paste-your-key-here
```

Restart Vite after changing the key. For a packaged Spring Boot build, run `npm run build` in `skylens/frontend` after setting the key; Vite embeds it in the client bundle so CARTO tile requests can use it. The `.env.local` file is ignored by Git. Since browser map keys are visible to visitors, restrict the key to your expected site origins in CARTO.

The map asks for browser location access on startup and falls back to the saved watch zone if access is denied. You can search a US ZIP code or address, use **My location**, or click the map to move the watch-zone pin. Choosing a location filters the latest flight snapshot immediately; use **Refresh flights** when you want to fetch a newer snapshot from OpenSky. Address search uses Photon and ZIP lookup uses Zippopotam.us; searches are sent to those services.

Optional flight-route enrichment uses ADSB.im's route-set API over HTTP with a project User-Agent that links to this repository. Selected callsigns are collected into a batch for at least 30 seconds before the API request, as required by ADSB.im; route details may take up to 30 seconds to appear. Results are cached in memory for 30 minutes per callsign. Route data is a best guess based on callsign and may be missing or out of date. The UI links to the provider.

## Optional AWS storage

The backend can persist latest aircraft state to DynamoDB and compressed snapshot history to S3. Storage is disabled by default. To enable it, deploy [`infrastructure/aws/skylens-storage.yaml`](infrastructure/aws/skylens-storage.yaml), grant the backend role `dynamodb:PutItem` on the created table and `s3:PutObject` for the bucket's `flights/*` keys, then configure:

Set these environment variables for the backend process:

```text
AWS_REGION=us-east-1
SKYLENS_LATEST_FLIGHTS_TABLE=skylens-latest-flights
SKYLENS_FLIGHT_ARCHIVE_BUCKET=your-deployed-bucket-name
```

Then set `skylens.storage.enabled=true` in the backend's application configuration (or pass it as an environment variable named `SKYLENS_STORAGE_ENABLED=true`).

The AWS SDK uses its default credential chain, such as a local AWS profile or an attached workload role. Keep credentials out of repository files. DynamoDB records become eligible for asynchronous TTL deletion 24 hours after the latest snapshot; S3 archives expire after 90 days by default. The storage Kafka listener starts at new records under the default offset reset behavior, so publish a fresh snapshot after enabling it.

Optional analytics reads the same Kafka topic with a separate consumer group and writes one per-snapshot observation to the hourly analytics DynamoDB table created by the template. Grant `dynamodb:PutItem` on that table, set `SKYLENS_ANALYTICS_TABLE` if using a different name, and set `SKYLENS_ANALYTICS_ENABLED=true`. The default high-traffic threshold is 500 flights and analytics rows become eligible for asynchronous TTL deletion after 90 days. Airline frequency groups the first three callsign characters as a rough prefix; it is not verified carrier attribution. A query API and UI are planned separately.

## Optional EventBridge and Lambda analytics

The application publishes `HIGH_TRAFFIC` events to the custom bus when analytics is enabled; its runtime role needs `events:PutEvents` on that bus. The `UNUSUAL_FLIGHT` event shape is reserved for a future per-aircraft detector. Event payloads are documented in [`infrastructure/aws/event-contract.json`](infrastructure/aws/event-contract.json).

To prepare the cloud stack, zip `anomaly_processor.py` and `scheduled_analytics.py` separately so each handler file is at the ZIP root, upload both archives to an S3 artifact bucket, then deploy [`infrastructure/aws/skylens-eventbridge-lambda.yaml`](infrastructure/aws/skylens-eventbridge-lambda.yaml) with that bucket and the two object keys. It creates the EventBridge bus/rules, Lambda functions, and a DynamoDB results table. The scheduled function summarizes the previous completed UTC hour; the anomaly processor persists high-traffic records. Results expire after 90 days and are not shown in the UI yet. Lambda uses Python 3.12, which AWS lists through October 2028 ([runtime lifecycle](https://docs.aws.amazon.com/lambda/latest/dg/lambda-runtimes.html)).

After deploying that stack, enable the Insights API with `SKYLENS_INSIGHTS_ENABLED=true` and grant the backend role `dynamodb:Query` on the results table. The UI reads `/insights/summary`, `/insights/busy-times`, and `/insights/anomalies`; these endpoints are disabled by default. The panel reports an unavailable/setup state until the API and stored results are ready.

To serve the built UI from Spring Boot, run `npm run build` in `skylens/frontend`, then start the backend and open `http://localhost:8080`.

The backend diagnostics page remains available at `http://localhost:8080/realtime-test.html`.
