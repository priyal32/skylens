package skylens.backend.flight;

import org.springframework.stereotype.Service;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Keeps a fixed-size ring buffer of recent positions per aircraft ICAO24 address.
 * Used by the frontend to draw aircraft trails on the map.
 */
@Service
public class PositionHistoryService {

    private static final int MAX_POSITIONS_PER_AIRCRAFT = 12;
    private static final int MAX_TRACKED_AIRCRAFT = 2000;

    private final Map<String, Deque<PositionPoint>> history = new ConcurrentHashMap<>();

    public record PositionPoint(double latitude, double longitude, long snapshotTime) {}

    /**
     * Records the latest position for every positioned flight in a snapshot.
     */
    public void record(List<FlightEvent> flights, long snapshotTime) {
        if (flights == null) return;
        for (FlightEvent flight : flights) {
            if (flight == null || flight.icao24() == null
                    || flight.latitude() == null || flight.longitude() == null) continue;
            String key = flight.icao24().trim().toLowerCase(java.util.Locale.ROOT);
            history.compute(key, (k, deque) -> {
                if (deque == null) deque = new ArrayDeque<>(MAX_POSITIONS_PER_AIRCRAFT + 1);
                deque.addLast(new PositionPoint(flight.latitude(), flight.longitude(), snapshotTime));
                while (deque.size() > MAX_POSITIONS_PER_AIRCRAFT) deque.pollFirst();
                return deque;
            });
        }
        // Evict oldest entries when map grows beyond limit to bound memory
        if (history.size() > MAX_TRACKED_AIRCRAFT) {
            history.entrySet().stream()
                    .sorted((a, b) -> {
                        long aTime = a.getValue().isEmpty() ? 0 : a.getValue().peekLast().snapshotTime();
                        long bTime = b.getValue().isEmpty() ? 0 : b.getValue().peekLast().snapshotTime();
                        return Long.compare(aTime, bTime);
                    })
                    .limit(history.size() - MAX_TRACKED_AIRCRAFT)
                    .forEach(e -> history.remove(e.getKey()));
        }
    }

    /**
     * Returns the recorded position history for a given ICAO24 address, oldest first.
     */
    public List<PositionPoint> getHistory(String icao24) {
        if (icao24 == null) return List.of();
        String key = icao24.trim().toLowerCase(java.util.Locale.ROOT);
        Deque<PositionPoint> deque = history.get(key);
        if (deque == null || deque.isEmpty()) return List.of();
        return new ArrayList<>(deque);
    }

    public int trackedAircraftCount() {
        return history.size();
    }
}
