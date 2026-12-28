package skylens.backend.flight;

import org.springframework.cache.annotation.Cacheable;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import static org.springframework.http.HttpStatus.BAD_REQUEST;

@RestController
@RequestMapping("/flights")
public class FlightController {

    private final OpenSkyFlightService openSkyFlightService;
    private final FlightUpdateProducer flightUpdateProducer;
    private final FlightConsumerStatusService flightConsumerStatusService;
    private final FlightRouteService flightRouteService;

    public FlightController(
            OpenSkyFlightService openSkyFlightService,
            FlightUpdateProducer flightUpdateProducer,
            FlightConsumerStatusService flightConsumerStatusService,
            FlightRouteService flightRouteService
    ) {
        this.openSkyFlightService = openSkyFlightService;
        this.flightUpdateProducer = flightUpdateProducer;
        this.flightConsumerStatusService = flightConsumerStatusService;
        this.flightRouteService = flightRouteService;
    }

    @GetMapping
    public OpenSkyStatesResponse getFlights(
            @RequestParam(required = false) Double lamin,
            @RequestParam(required = false) Double lomin,
            @RequestParam(required = false) Double lamax,
            @RequestParam(required = false) Double lomax
    ) {
        validateBoundingBox(lamin, lomin, lamax, lomax);
        return openSkyFlightService.getFlights(lamin, lomin, lamax, lomax);
    }

    private void validateBoundingBox(Double lamin, Double lomin, Double lamax, Double lomax) {
        boolean anyBoundProvided = lamin != null || lomin != null || lamax != null || lomax != null;
        boolean allBoundsProvided = lamin != null && lomin != null && lamax != null && lomax != null;

        if (anyBoundProvided && !allBoundsProvided) {
            throw new ResponseStatusException(BAD_REQUEST,
                    "Provide all bounding-box parameters: lamin, lomin, lamax, and lomax");
        }
        if (!allBoundsProvided) {
            return;
        }
        if (lamin < -90 || lamin > 90 || lamax < -90 || lamax > 90) {
            throw new ResponseStatusException(BAD_REQUEST, "Latitude bounds must be between -90 and 90");
        }
        if (lomin < -180 || lomin > 180 || lomax < -180 || lomax > 180) {
            throw new ResponseStatusException(BAD_REQUEST, "Longitude bounds must be between -180 and 180");
        }
        if (lamin >= lamax) {
            throw new ResponseStatusException(BAD_REQUEST, "lamin must be less than lamax");
        }
        if (lomin >= lomax) {
            throw new ResponseStatusException(BAD_REQUEST, "lomin must be less than lomax");
        }
    }

    @PostMapping("/publish")
    public FlightPublishResponse publishFlights() {
        return flightUpdateProducer.publishLatestFlights();
    }

    @GetMapping("/consumer-status")
    public FlightConsumerStatus getConsumerStatus() {
        return flightConsumerStatusService.getStatus();
    }

    @Cacheable(value = "flight-routes", key = "#callsign", condition = "#callsign != null")
    @GetMapping("/{icao24}/route")
    public FlightRouteDetails getFlightRoute(
            @PathVariable String icao24,
            @RequestParam String callsign
    ) {
        return flightRouteService.lookup(icao24, callsign);
    }
}
