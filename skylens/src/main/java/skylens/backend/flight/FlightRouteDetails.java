package skylens.backend.flight;

public record FlightRouteDetails(
        String callsign,
        String status,
        String airline,
        String originCode,
        String originName,
        String originCity,
        String destinationCode,
        String destinationName,
        String destinationCity,
        String provider,
        Boolean plausible
) {
    public static FlightRouteDetails unavailable(String callsign, String status) {
        return unavailable(callsign, status, "ADSB.im");
    }

    public static FlightRouteDetails unavailable(String callsign, String status, String provider) {
        return new FlightRouteDetails(callsign, status, null, null, null, null, null, null, null, provider, null);
    }
}
