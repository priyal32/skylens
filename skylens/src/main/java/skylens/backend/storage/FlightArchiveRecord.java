package skylens.backend.storage;

import java.time.Instant;
import java.util.List;

import skylens.backend.flight.FlightEvent;

/** Versioned S3 archive envelope, independent of the Kafka serialization details. */
public record FlightArchiveRecord(
        int schemaVersion,
        long openSkyTime,
        Instant archivedAt,
        List<FlightEvent> flights
) {
}
