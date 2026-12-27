package skylens.backend.flight;

import java.util.List;

/** Normalized snapshot published to Kafka for downstream consumers. */
public record FlightUpdateMessage(long openSkyTime, List<FlightEvent> flights) {
}
