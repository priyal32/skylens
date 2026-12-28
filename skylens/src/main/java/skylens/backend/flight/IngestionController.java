package skylens.backend.flight;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;
import java.util.Optional;

/**
 * Runtime control for the scheduled flight ingestion scheduler.
 * The scheduler bean is optional (conditional on skylens.ingestion.enabled),
 * so all methods handle its absence gracefully.
 */
@RestController
@RequestMapping("/ingestion")
public class IngestionController {

    private final Optional<FlightIngestionScheduler> scheduler;

    public IngestionController(Optional<FlightIngestionScheduler> scheduler) {
        this.scheduler = scheduler;
    }

    @GetMapping("/status")
    public Map<String, Object> getStatus() {
        return Map.of(
                "available", scheduler.isPresent(),
                "running", scheduler.map(FlightIngestionScheduler::isRunning).orElse(false)
        );
    }

    @PostMapping("/start")
    public Map<String, Object> start() {
        FlightIngestionScheduler s = scheduler.orElseThrow(() ->
                new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                        "Scheduled ingestion is not enabled. Set skylens.ingestion.enabled=true to use it."));
        s.start();
        return Map.of("running", true);
    }

    @PostMapping("/stop")
    public Map<String, Object> stop() {
        FlightIngestionScheduler s = scheduler.orElseThrow(() ->
                new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                        "Scheduled ingestion is not enabled."));
        s.stop();
        return Map.of("running", false);
    }
}
