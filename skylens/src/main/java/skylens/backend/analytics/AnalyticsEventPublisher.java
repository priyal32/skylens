package skylens.backend.analytics;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.services.eventbridge.EventBridgeClient;
import software.amazon.awssdk.services.eventbridge.model.PutEventsRequest;
import software.amazon.awssdk.services.eventbridge.model.PutEventsRequestEntry;

import java.time.Instant;
import java.util.Map;

@Component
@ConditionalOnProperty(prefix = "skylens.analytics", name = "enabled", havingValue = "true")
public class AnalyticsEventPublisher {

    private final EventBridgeClient eventBridgeClient;
    private final ObjectMapper objectMapper;
    private final String eventBusName;

    public AnalyticsEventPublisher(
            EventBridgeClient eventBridgeClient,
            ObjectMapper objectMapper,
            AnalyticsProperties properties
    ) {
        this.eventBridgeClient = eventBridgeClient;
        this.objectMapper = objectMapper;
        this.eventBusName = properties.eventBusName();
    }

    public void publishHighTraffic(FlightAnalyticsSnapshot snapshot) {
        Map<String, Object> detail = Map.of(
                "schemaVersion", 1,
                "eventType", "HIGH_TRAFFIC",
                "eventId", "HIGH_TRAFFIC#" + snapshot.snapshotTime(),
                "generatedAt", Instant.now().toString(),
                "hourKey", snapshot.hourKey(),
                "snapshotTime", snapshot.snapshotTime(),
                "flightCount", snapshot.flightCount(),
                "airborneCount", snapshot.airborneCount(),
                "onGroundCount", snapshot.onGroundCount(),
                "airlinePrefixFrequency", snapshot.airlinePrefixFrequency()
        );
        try {
            var response = eventBridgeClient.putEvents(PutEventsRequest.builder()
                    .entries(PutEventsRequestEntry.builder()
                            .eventBusName(eventBusName)
                            .source("skylens.analytics")
                            .detailType("HIGH_TRAFFIC")
                            .detail(objectMapper.writeValueAsString(detail))
                            .build())
                    .build());
            if (response.failedEntryCount() != null && response.failedEntryCount() > 0) {
                throw new IllegalStateException("EventBridge rejected the HIGH_TRAFFIC event: " + response.entries());
            }
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Could not serialize HIGH_TRAFFIC event", exception);
        }
    }
}
