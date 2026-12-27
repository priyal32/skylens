package skylens.backend.insights;

public record AnomalyInsight(
        String eventType,
        String occurredAt,
        String hourKey,
        int flightCount,
        String description
) {
}
