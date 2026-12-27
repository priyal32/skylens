package skylens.backend.insights;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

import static org.springframework.http.HttpStatus.BAD_REQUEST;

@RestController
@RequestMapping("/insights")
@ConditionalOnProperty(prefix = "skylens.insights", name = "enabled", havingValue = "true")
public class InsightsController {

    private final InsightsService insightsService;

    public InsightsController(InsightsService insightsService) {
        this.insightsService = insightsService;
    }

    @GetMapping("/summary")
    public InsightsSummary summary() {
        return insightsService.summary();
    }

    @GetMapping("/busy-times")
    public List<HourlyTrafficSummary> busyTimes(@RequestParam(defaultValue = "24") int limit) {
        return insightsService.busyTimes(validateLimit(limit));
    }

    @GetMapping("/anomalies")
    public List<AnomalyInsight> anomalies(@RequestParam(defaultValue = "20") int limit) {
        return insightsService.anomalies(validateLimit(limit));
    }

    private int validateLimit(int limit) {
        if (limit < 1 || limit > 100) {
            throw new ResponseStatusException(BAD_REQUEST, "limit must be between 1 and 100");
        }
        return limit;
    }
}
