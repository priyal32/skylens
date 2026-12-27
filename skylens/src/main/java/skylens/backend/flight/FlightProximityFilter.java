package skylens.backend.flight;

import org.springframework.stereotype.Component;
import skylens.backend.location.DistanceCalculator;
import skylens.backend.location.WatchZone;

import java.util.Comparator;
import java.util.List;

@Component
public class FlightProximityFilter {

    private final DistanceCalculator distanceCalculator;
    public FlightProximityFilter(DistanceCalculator distanceCalculator) {
        this.distanceCalculator = distanceCalculator;
    }

    public List<NearbyFlightEvent> nearbyFlights(List<FlightEvent> flights, WatchZone watchZone) {
        return flights.stream()
                .map(flight -> withDistance(flight, watchZone))
                .filter(flight -> flight.distanceKm() <= watchZone.radiusKm())
                .sorted(Comparator.comparingDouble(NearbyFlightEvent::distanceKm))
                .toList();
    }

    private NearbyFlightEvent withDistance(FlightEvent flight, WatchZone watchZone) {
        double distanceKm = distanceCalculator.distanceKm(
                watchZone.latitude(),
                watchZone.longitude(),
                flight.latitude(),
                flight.longitude()
        );
        return new NearbyFlightEvent(flight, distanceKm);
    }
}
