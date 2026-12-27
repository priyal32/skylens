package skylens.backend.insights;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.util.Assert;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.QueryRequest;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Service
@ConditionalOnProperty(prefix = "skylens.insights", name = "enabled", havingValue = "true")
public class InsightsService {

    private static final TypeReference<Map<String, Object>> JSON_MAP = new TypeReference<>() { };
    private final DynamoDbClient dynamoDbClient;
    private final ObjectMapper objectMapper;
    private final String resultsTable;

    public InsightsService(DynamoDbClient dynamoDbClient, ObjectMapper objectMapper, InsightsProperties properties) {
        Assert.hasText(properties.resultsTable(), "skylens.insights.results-table must be configured when insights are enabled");
        this.dynamoDbClient = dynamoDbClient;
        this.objectMapper = objectMapper;
        this.resultsTable = properties.resultsTable();
    }

    public InsightsSummary summary() {
        List<Map<String, Object>> hours = queryPayloads("HOURLY_SUMMARY", 1);
        List<Map<String, Object>> traffic = queryPayloads("HIGH_TRAFFIC", 1);
        if (hours.isEmpty()) {
            return new InsightsSummary(false, null, 0, 0, 0, Map.of(), !traffic.isEmpty());
        }
        Map<String, Object> latest = hours.get(0);
        String latestHourKey = text(latest.get("hourKey"));
        boolean latestHourHadHighTraffic = traffic.stream()
                .anyMatch(item -> latestHourKey != null && latestHourKey.equals(text(item.get("hourKey"))));
        return new InsightsSummary(true,
                latestHourKey,
                integer(latest.get("snapshotCount")),
                decimal(latest.get("averageObservedFlights")),
                integer(latest.get("peakObservedFlights")),
                integerMap(latest.get("topAirlinePrefixes")),
                latestHourHadHighTraffic);
    }

    public List<HourlyTrafficSummary> busyTimes(int limit) {
        return queryPayloads("HOURLY_SUMMARY", limit).stream()
                .map(payload -> new HourlyTrafficSummary(
                        text(payload.get("hourKey")),
                        integer(payload.get("snapshotCount")),
                        decimal(payload.get("averageObservedFlights")),
                        integer(payload.get("peakObservedFlights")),
                        decimal(payload.get("averageAirborneFlights")),
                        integerMap(payload.get("topAirlinePrefixes"))))
                .toList();
    }

    public List<AnomalyInsight> anomalies(int limit) {
        List<AnomalyInsight> results = new ArrayList<>();
        for (String eventType : List.of("UNUSUAL_FLIGHT", "HIGH_TRAFFIC")) {
            queryPayloads(eventType, limit).stream()
                    .map(payload -> new AnomalyInsight(
                            eventType,
                            text(payload.get("snapshotTime")),
                            text(payload.get("hourKey")),
                            integer(payload.get("flightCount")),
                            eventType.equals("HIGH_TRAFFIC")
                                    ? "Observed aircraft count crossed the configured threshold."
                                    : "A flight was flagged by the configured anomaly detector."))
                    .forEach(results::add);
        }
        return results.stream()
                .sorted(Comparator.comparingLong((AnomalyInsight item) -> parseLong(item.occurredAt())).reversed())
                .limit(limit)
                .toList();
    }

    private List<Map<String, Object>> queryPayloads(String resultType, int limit) {
        var response = dynamoDbClient.query(QueryRequest.builder()
                .tableName(resultsTable)
                .keyConditionExpression("#resultType = :resultType")
                .expressionAttributeNames(Map.of("#resultType", "resultType"))
                .expressionAttributeValues(Map.of(":resultType", AttributeValue.builder().s(resultType).build()))
                .scanIndexForward(false)
                .limit(limit)
                .build());
        return response.items().stream()
                .map(item -> decode(item.get("payload")))
                .filter(payload -> !payload.isEmpty())
                .toList();
    }

    private Map<String, Object> decode(AttributeValue value) {
        if (value == null || value.s() == null) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(value.s(), JSON_MAP);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Could not decode stored insights result", exception);
        }
    }

    private static Map<String, Integer> integerMap(Object value) {
        if (!(value instanceof Map<?, ?> map)) {
            return Map.of();
        }
        Map<String, Integer> result = new HashMap<>();
        map.forEach((key, count) -> result.put(String.valueOf(key), integer(count)));
        return Map.copyOf(result);
    }

    private static String text(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static int integer(Object value) {
        return value instanceof Number number ? number.intValue() : 0;
    }

    private static double decimal(Object value) {
        return value instanceof Number number ? number.doubleValue() : 0;
    }

    private static long parseLong(String value) {
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException exception) {
            return 0;
        }
    }
}
