package skylens.backend.flight;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(prefix = "skylens.ingestion", name = "enabled", havingValue = "true")
public class FlightIngestionScheduler {

    private static final Logger LOGGER = LoggerFactory.getLogger(FlightIngestionScheduler.class);

    private final FlightUpdateProducer flightUpdateProducer;

    public FlightIngestionScheduler(FlightUpdateProducer flightUpdateProducer) {
        this.flightUpdateProducer = flightUpdateProducer;
    }

    @Scheduled(fixedDelayString = "${skylens.ingestion.poll-delay-ms}")
    public void publishLatestFlights() {
        flightUpdateProducer.publishLatestFlights();
        LOGGER.info("Published latest OpenSky flight snapshot to Kafka");
    }
}
