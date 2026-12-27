package skylens.backend.realtime;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import skylens.backend.location.WatchZone;
import skylens.backend.location.WatchZoneService;

@RestController
@RequestMapping("/realtime")
public class RealtimeController {

    private final FlightWebSocketHandler flightWebSocketHandler;
    private final WatchZoneService watchZoneService;

    public RealtimeController(FlightWebSocketHandler flightWebSocketHandler, WatchZoneService watchZoneService) {
        this.flightWebSocketHandler = flightWebSocketHandler;
        this.watchZoneService = watchZoneService;
    }

    @GetMapping("/status")
    public RealtimeStatus getStatus() {
        return new RealtimeStatus("/ws/flights", flightWebSocketHandler.getConnectionCount());
    }

    @GetMapping("/watch-zone")
    public WatchZone getWatchZone() {
        return watchZoneService.getCurrentZone();
    }

    @PutMapping("/watch-zone")
    public WatchZone updateWatchZone(@RequestBody WatchZone watchZone) {
        if (watchZone == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Watch-zone settings are required");
        }
        if (watchZone.latitude() == null || !Double.isFinite(watchZone.latitude())
                || watchZone.latitude() < -90 || watchZone.latitude() > 90) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Latitude must be between -90 and 90");
        }
        if (watchZone.longitude() == null || !Double.isFinite(watchZone.longitude())
                || watchZone.longitude() < -180 || watchZone.longitude() > 180) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Longitude must be between -180 and 180");
        }
        if (watchZone.radiusKm() == null || !Double.isFinite(watchZone.radiusKm())
                || watchZone.radiusKm() <= 0 || watchZone.radiusKm() > 1000) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Radius must be greater than 0 and at most 1000 km");
        }
        return watchZoneService.update(watchZone);
    }
}
