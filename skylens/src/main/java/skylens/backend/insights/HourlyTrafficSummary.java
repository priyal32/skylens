package skylens.backend.insights;

import java.util.Map;

public record HourlyTrafficSummary(
        String hourKey,
        int snapshotCount,
        double averageObservedFlights,
        int peakObservedFlights,
        double averageAirborneFlights,
        Map<String, Integer> topAirlinePrefixes
) {
}
