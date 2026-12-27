package skylens.backend.flight;

public record FlightEvent(
        String icao24,
        String callsign,
        String originCountry,
        Double longitude,
        Double latitude,
        Double barometricAltitude,
        Double velocity,
        Double heading,
        Double verticalRate,
        Boolean onGround,
        Long observedAt,
        Long positionUpdatedAt,
        Double geometricAltitude,
        String squawk,
        Integer positionSource
) {
}
