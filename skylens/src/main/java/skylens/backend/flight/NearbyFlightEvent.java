package skylens.backend.flight;

public record NearbyFlightEvent(
        FlightEvent flight,
        double distanceKm
) {
}
