package skylens.backend.flight;

public record FlightPublishResponse(
        String topic,
        int stateCount,
        long openSkyTime
) {
}
