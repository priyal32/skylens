package skylens.backend.flight;

import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

@Service
public class FlightConsumerStatusService {

    private final AtomicInteger snapshotsConsumed = new AtomicInteger();
    private final AtomicReference<FlightConsumerStatus> latestStatus = new AtomicReference<>(
            new FlightConsumerStatus(0, 0, null, null)
    );

    public FlightConsumerStatus recordSnapshot(FlightUpdateMessage snapshot) {
        int stateCount = snapshot.flights() == null ? 0 : snapshot.flights().size();
        int totalConsumed = snapshotsConsumed.incrementAndGet();
        FlightConsumerStatus status = new FlightConsumerStatus(
                totalConsumed,
                stateCount,
                snapshot.openSkyTime(),
                Instant.now()
        );
        latestStatus.set(status);
        return status;
    }

    public FlightConsumerStatus getStatus() {
        return latestStatus.get();
    }
}
