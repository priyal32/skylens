package skylens.backend.flight;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

@Service
public class FlightUpdateProducer {

    private static final Logger LOGGER = LoggerFactory.getLogger(FlightUpdateProducer.class);

    private final OpenSkyFlightService openSkyFlightService;
    private final KafkaTemplate<String, FlightUpdateMessage> kafkaTemplate;
    private final FlightEventMapper flightEventMapper;
    private final String topicName;
    private final int maxAttempts;
    private final long retryDelayMs;

    public FlightUpdateProducer(
            OpenSkyFlightService openSkyFlightService,
            KafkaTemplate<String, FlightUpdateMessage> kafkaTemplate,
            FlightEventMapper flightEventMapper,
            @Value("${skylens.kafka.flight-updates-topic}") String topicName,
            @Value("${skylens.kafka.producer.max-attempts:3}") int maxAttempts,
            @Value("${skylens.kafka.producer.retry-delay-ms:500}") long retryDelayMs
    ) {
        this.openSkyFlightService = openSkyFlightService;
        this.kafkaTemplate = kafkaTemplate;
        this.flightEventMapper = flightEventMapper;
        this.topicName = topicName;
        this.maxAttempts = Math.max(1, maxAttempts);
        this.retryDelayMs = Math.max(0, retryDelayMs);
    }

    public FlightPublishResponse publishLatestFlights() {
        OpenSkyStatesResponse snapshot = openSkyFlightService.getFlights(null, null, null, null);
        List<FlightEvent> flights = flightEventMapper.toFlightEvents(snapshot);
        FlightUpdateMessage message = new FlightUpdateMessage(snapshot.time(), flights);
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            try {
                kafkaTemplate.send(topicName, "latest", message).get();
                return new FlightPublishResponse(topicName, flights.size(), snapshot.time());
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted while publishing flight update to Kafka", exception);
            } catch (ExecutionException | RuntimeException exception) {
                if (attempt == maxAttempts) {
                    LOGGER.error("Failed to publish flight update to Kafka after {} attempts", attempt, exception);
                    throw new IllegalStateException("Failed to publish flight update to Kafka", exception);
                }
                LOGGER.warn("Kafka publish attempt {} of {} failed; retrying", attempt, maxAttempts, exception);
                sleepBeforeRetry();
            }
        }
        throw new IllegalStateException("Failed to publish flight update to Kafka");
    }

    private void sleepBeforeRetry() {
        if (retryDelayMs == 0) {
            return;
        }
        try {
            TimeUnit.MILLISECONDS.sleep(retryDelayMs);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting to retry Kafka publish", exception);
        }
    }
}
