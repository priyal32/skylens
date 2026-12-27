package skylens.backend.analytics;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import skylens.backend.flight.FlightUpdateMessage;

@Component
@ConditionalOnProperty(prefix = "skylens.analytics", name = "enabled", havingValue = "true")
public class FlightAnalyticsConsumer {

    private static final Logger LOGGER = LoggerFactory.getLogger(FlightAnalyticsConsumer.class);
    private final FlightAnalyticsService analyticsService;

    public FlightAnalyticsConsumer(FlightAnalyticsService analyticsService) {
        this.analyticsService = analyticsService;
    }

    @KafkaListener(
            topics = "${skylens.kafka.flight-updates-topic}",
            groupId = "${skylens.analytics.kafka-group-id:skylens-analytics}"
    )
    public void consume(FlightUpdateMessage message) {
        FlightAnalyticsSnapshot snapshot = analyticsService.analyzeAndStore(message);
        LOGGER.info("Stored analytics for {}: {} flights, highTraffic={}",
                snapshot.hourKey(), snapshot.flightCount(), snapshot.highTraffic());
    }
}
