package skylens.backend.realtime;

import java.time.Instant;

import skylens.backend.location.WatchZone;

/** A distinct realtime event emitted once when an aircraft enters the active watch zone. */
public record FlightZoneEntryAlert(
        String type,
        String alertId,
        Instant occurredAt,
        Long openSkyTime,
        String icao24,
        String callsign,
        double distanceKm,
        WatchZone watchZone
) {
}
