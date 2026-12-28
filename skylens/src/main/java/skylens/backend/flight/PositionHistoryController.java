package skylens.backend.flight;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * Exposes in-memory aircraft position history for trail rendering on the map.
 */
@RestController
@RequestMapping("/flights")
public class PositionHistoryController {

    private final PositionHistoryService positionHistoryService;

    public PositionHistoryController(PositionHistoryService positionHistoryService) {
        this.positionHistoryService = positionHistoryService;
    }

    /**
     * Returns the last N positions for the given ICAO24, oldest first.
     * Returns an empty list when no history is available yet.
     */
    @GetMapping("/{icao24}/history")
    public List<PositionHistoryService.PositionPoint> getHistory(@PathVariable String icao24) {
        return positionHistoryService.getHistory(icao24);
    }
}
