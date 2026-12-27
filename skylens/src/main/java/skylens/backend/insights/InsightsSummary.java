package skylens.backend.insights;

import java.util.Map;

public record InsightsSummary(
        boolean available,
        String latestHourKey,
        int snapshotCount,
        double averageObservedFlights,
        int peakObservedFlights,
        Map<String, Integer> topAirlinePrefixes,
        boolean latestHourHadHighTraffic
) {
}
