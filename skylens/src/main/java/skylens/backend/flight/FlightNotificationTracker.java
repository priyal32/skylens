package skylens.backend.flight;

import org.springframework.stereotype.Service;

import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** Tracks one alert per aircraft while it remains inside the active watch zone. */
@Service
public class FlightNotificationTracker {

    private final Set<String> notifiedAircraft = ConcurrentHashMap.newKeySet();
    private boolean initialized;

    public boolean hasBeenNotified(String icao24) {
        String key = normalize(icao24);
        return key != null && notifiedAircraft.contains(key);
    }

    /** Returns true only for the first alert recorded for this aircraft during this zone visit. */
    public boolean markNotified(String icao24) {
        String key = normalize(icao24);
        return key != null && notifiedAircraft.add(key);
    }

    /** Allows an aircraft to generate a new alert if it later re-enters the zone. */
    public void retainAircraftInsideZone(Collection<NearbyFlightEvent> nearbyFlights) {
        Set<String> insideZone = nearbyFlights.stream()
                .map(NearbyFlightEvent::flight)
                .map(FlightEvent::icao24)
                .map(FlightNotificationTracker::normalize)
                .filter(key -> key != null)
                .collect(java.util.stream.Collectors.toSet());
        notifiedAircraft.retainAll(insideZone);
    }

    /**
     * Finds aircraft newly observed inside the zone. The first snapshot establishes a baseline
     * rather than treating every aircraft already in the zone as an arrival.
     */
    public synchronized List<NearbyFlightEvent> detectEntries(Collection<NearbyFlightEvent> nearbyFlights) {
        Set<String> insideZone = nearbyFlights.stream()
                .map(NearbyFlightEvent::flight)
                .map(FlightEvent::icao24)
                .map(FlightNotificationTracker::normalize)
                .filter(key -> key != null)
                .collect(java.util.stream.Collectors.toSet());

        if (!initialized) {
            notifiedAircraft.addAll(insideZone);
            initialized = true;
            return List.of();
        }

        List<NearbyFlightEvent> entries = nearbyFlights.stream()
                .filter(event -> {
                    String key = normalize(event.flight().icao24());
                    return key != null && notifiedAircraft.add(key);
                })
                .toList();
        notifiedAircraft.retainAll(insideZone);
        return entries;
    }

    private static String normalize(String icao24) {
        if (icao24 == null || icao24.isBlank()) {
            return null;
        }
        return icao24.trim().toLowerCase(Locale.ROOT);
    }
}
