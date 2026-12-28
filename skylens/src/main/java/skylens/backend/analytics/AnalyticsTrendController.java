package skylens.backend.analytics;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.QueryRequest;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Exposes hourly traffic trend data from the analytics DynamoDB table for
 * chart rendering in the frontend. Only active when analytics is enabled.
 *
 * GET /analytics/trend?hours=24  — returns up to `hours` recent hourly
 * observations, oldest first, suitable for a time-series chart.
 */
@RestController
@RequestMapping("/analytics")
@ConditionalOnProperty(prefix = "skylens.analytics", name = "enabled", havingValue = "true")
public class AnalyticsTrendController {

    private static final Logger LOGGER = LoggerFactory.getLogger(AnalyticsTrendController.class);
    private static final DateTimeFormatter HOUR_FMT =
            DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH':00Z'").withZone(ZoneOffset.UTC);
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    private final DynamoDbClient dynamoDbClient;
    private final ObjectMapper objectMapper;
    private final String tableName;

    public AnalyticsTrendController(DynamoDbClient dynamoDbClient,
                                     ObjectMapper objectMapper,
                                     AnalyticsProperties properties) {
        this.dynamoDbClient = dynamoDbClient;
        this.objectMapper = objectMapper;
        this.tableName = properties.tableName();
    }

    @GetMapping("/trend")
    public List<HourlyPoint> trend(@RequestParam(defaultValue = "24") int hours) {
        int clampedHours = Math.min(Math.max(hours, 1), 168); // cap at 7 days
        List<HourlyPoint> points = new ArrayList<>();
        Instant now = Instant.now();

        for (int i = clampedHours - 1; i >= 0; i--) {
            String hourKey = HOUR_FMT.format(now.minusSeconds((long) i * 3600));
            try {
                var response = dynamoDbClient.query(QueryRequest.builder()
                        .tableName(tableName)
                        .keyConditionExpression("#h = :hourKey")
                        .expressionAttributeNames(Map.of("#h", "hourKey"))
                        .expressionAttributeValues(Map.of(":hourKey",
                                AttributeValue.builder().s(hourKey).build()))
                        .projectionExpression("flightCount, airborneCount, onGroundCount")
                        .build());

                if (response.items().isEmpty()) {
                    points.add(new HourlyPoint(hourKey, 0, 0, 0, 0));
                    continue;
                }
                // Aggregate all snapshot observations for this hour
                long totalFlights = 0, totalAirborne = 0, totalGround = 0;
                int count = 0;
                for (var item : response.items()) {
                    totalFlights += longVal(item, "flightCount");
                    totalAirborne += longVal(item, "airborneCount");
                    totalGround += longVal(item, "onGroundCount");
                    count++;
                }
                long avgFlights = count > 0 ? totalFlights / count : 0;
                long avgAirborne = count > 0 ? totalAirborne / count : 0;
                long avgGround = count > 0 ? totalGround / count : 0;
                points.add(new HourlyPoint(hourKey, avgFlights, avgAirborne, avgGround, count));
            } catch (Exception e) {
                LOGGER.debug("Could not query analytics for hour {}: {}", hourKey, e.getMessage());
                points.add(new HourlyPoint(hourKey, 0, 0, 0, 0));
            }
        }
        return points;
    }

    private static long longVal(Map<String, AttributeValue> item, String key) {
        AttributeValue v = item.get(key);
        if (v == null || v.n() == null) return 0;
        try { return Long.parseLong(v.n()); } catch (NumberFormatException e) { return 0; }
    }

    public record HourlyPoint(String hourKey, long avgFlights, long avgAirborne, long avgGround, int snapshotCount) {}
}
