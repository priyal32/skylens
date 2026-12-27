package skylens.backend.realtime;

import java.time.Instant;
import java.util.List;

import skylens.backend.flight.FlightEvent;
import skylens.backend.flight.NearbyFlightEvent;
import skylens.backend.location.WatchZone;

public record FlightRealtimeUpdate(
        String type,
        int snapshotsConsumed,
        int stateCount,
        int normalizedFlightCount,
        int nearbyFlightCount,
        WatchZone watchZone,
        Long openSkyTime,
        Instant receivedAt,
        List<FlightEvent> flights,
        List<NearbyFlightEvent> nearbyFlights
) {
}
