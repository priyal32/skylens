package skylens.backend.storage;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import skylens.backend.flight.FlightUpdateMessage;

@Component
@ConditionalOnProperty(prefix = "skylens.storage", name = "enabled", havingValue = "true")
public class FlightStorageConsumer {

    private static final Logger LOGGER = LoggerFactory.getLogger(FlightStorageConsumer.class);

    private final FlightStorageService flightStorageService;

    public FlightStorageConsumer(FlightStorageService flightStorageService) {
        this.flightStorageService = flightStorageService;
    }

    @KafkaListener(
            topics = "${skylens.kafka.flight-updates-topic}",
            groupId = "${skylens.storage.kafka-group-id:skylens-storage}"
    )
    public void consumeFlightUpdate(FlightUpdateMessage snapshot) {
        flightStorageService.persist(snapshot);
        LOGGER.info("Stored and archived flight snapshot at OpenSky time {}", snapshot.openSkyTime());
    }
}
