package skylens.backend.flight;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicBoolean;

@Component
@ConditionalOnProperty(prefix = "skylens.ingestion", name = "enabled", havingValue = "true")
public class FlightIngestionScheduler {

    private static final Logger LOGGER = LoggerFactory.getLogger(FlightIngestionScheduler.class);

    private final FlightUpdateProducer flightUpdateProducer;
    private final AtomicBoolean running = new AtomicBoolean(true);

    public FlightIngestionScheduler(FlightUpdateProducer flightUpdateProducer) {
        this.flightUpdateProducer = flightUpdateProducer;
    }

    @Scheduled(fixedDelayString = "${skylens.ingestion.poll-delay-ms}")
    public void publishLatestFlights() {
        if (!running.get()) return;
        flightUpdateProducer.publishLatestFlights();
        LOGGER.info("Published latest OpenSky flight snapshot to Kafka");
    }

    public boolean isRunning() {
        return running.get();
    }

    public void start() {
        if (running.compareAndSet(false, true)) {
            LOGGER.info("Flight ingestion scheduler started");
        }
    }

    public void stop() {
        if (running.compareAndSet(true, false)) {
            LOGGER.info("Flight ingestion scheduler stopped");
        }
    }
}
