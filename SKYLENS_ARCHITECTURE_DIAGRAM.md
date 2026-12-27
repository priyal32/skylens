# SkyLens Architecture Flowchart

![SkyLens architecture flowchart showing the live application and optional AWS storage and analytics flows in us-east-1](SKYLENS_ARCHITECTURE_DIAGRAM.svg)

Open the standalone [SVG flowchart](SKYLENS_ARCHITECTURE_DIAGRAM.svg) if the Markdown preview does not display embedded SVG images. The diagram is a static vector flowchart, so it remains sharp when zoomed and does not depend on Mermaid rendering support.

## Flow notes

- OpenSky state vectors are normalized into SkyLens flight events, then published to Kafka.
- The realtime consumer checks the watch zone and pushes snapshots and entry alerts to the React UI over WebSocket.
- Storage and analytics consumers read the Kafka topic independently using separate consumer groups.
- AWS storage and analytics are optional and disabled by default. The diagram places the AWS resources, Lambda ZIP artifact bucket, and CloudFormation stack in **us-east-1**.
- EventBridge currently routes high-traffic analytics events. The unusual-flight event contract is reserved for future detection and is not currently emitted.
- ADSBDB route enrichment is an on-demand callsign lookup separate from OpenSky's live position stream.
