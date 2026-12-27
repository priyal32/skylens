package skylens.backend.location;

import org.springframework.stereotype.Service;

import java.util.concurrent.atomic.AtomicReference;

@Service
public class WatchZoneService {

    private final AtomicReference<WatchZone> currentZone;

    public WatchZoneService(WatchZoneProperties defaults) {
        this.currentZone = new AtomicReference<>(new WatchZone(
                defaults.latitude(), defaults.longitude(), defaults.radiusKm()
        ));
    }

    public WatchZone getCurrentZone() {
        return currentZone.get();
    }

    public WatchZone update(WatchZone zone) {
        currentZone.set(zone);
        return zone;
    }
}
