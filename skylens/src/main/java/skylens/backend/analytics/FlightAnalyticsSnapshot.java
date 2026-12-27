package skylens.backend.analytics;

import java.util.Map;

/** One idempotent analytics observation for a source snapshot and its UTC hour. */
public record FlightAnalyticsSnapshot(
        String hourKey,
        long snapshotTime,
        long expiresAt,
        int flightCount,
        int airborneCount,
        int onGroundCount,
        Map<String, Integer> airlinePrefixFrequency,
        boolean highTraffic
) {
}
