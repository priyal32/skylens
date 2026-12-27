package skylens.backend.flight;

import java.time.Instant;

public record FlightConsumerStatus(
        int snapshotsConsumed,
        int lastStateCount,
        Long lastOpenSkyTime,
        Instant lastReceivedAt
) {
}
