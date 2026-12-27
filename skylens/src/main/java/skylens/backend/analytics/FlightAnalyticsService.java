package skylens.backend.analytics;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.util.Assert;
import skylens.backend.flight.FlightEvent;
import skylens.backend.flight.FlightUpdateMessage;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

@Service
@ConditionalOnProperty(prefix = "skylens.analytics", name = "enabled", havingValue = "true")
public class FlightAnalyticsService {

    private static final DateTimeFormatter HOUR_KEY = DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH':00Z'")
            .withZone(ZoneOffset.UTC);

    private final DynamoDbClient dynamoDbClient;
    private final String tableName;
    private final int highTrafficThreshold;
    private final long retentionSeconds;
    private final AnalyticsEventPublisher eventPublisher;

    public FlightAnalyticsService(DynamoDbClient dynamoDbClient, AnalyticsProperties properties,
                                  AnalyticsEventPublisher eventPublisher) {
        Assert.hasText(properties.tableName(), "skylens.analytics.table-name must be configured when analytics is enabled");
        Assert.isTrue(properties.highTrafficThreshold() > 0,
                "skylens.analytics.high-traffic-threshold must be greater than zero");
        Assert.isTrue(properties.retentionSeconds() > 0,
                "skylens.analytics.retention-seconds must be greater than zero");
        this.dynamoDbClient = dynamoDbClient;
        this.tableName = properties.tableName();
        this.highTrafficThreshold = properties.highTrafficThreshold();
        this.retentionSeconds = properties.retentionSeconds();
        this.eventPublisher = eventPublisher;
    }

    public FlightAnalyticsSnapshot analyzeAndStore(FlightUpdateMessage message) {
        if (message == null) {
            throw new IllegalArgumentException("Flight snapshot is required");
        }

        int flightCount = 0;
        int airborneCount = 0;
        int onGroundCount = 0;
        Map<String, Integer> airlineFrequency = new TreeMap<>();
        if (message.flights() != null) {
            for (FlightEvent flight : message.flights()) {
                if (flight == null) {
                    continue;
                }
                flightCount++;
                if (Boolean.TRUE.equals(flight.onGround())) {
                    onGroundCount++;
                } else if (Boolean.FALSE.equals(flight.onGround())) {
                    airborneCount++;
                }
                airlinePrefix(flight.callsign()).ifPresent(prefix -> airlineFrequency.merge(prefix, 1, Integer::sum));
            }
        }

        long expiresAt = message.openSkyTime() + retentionSeconds;
        FlightAnalyticsSnapshot result = new FlightAnalyticsSnapshot(
                HOUR_KEY.format(Instant.ofEpochSecond(message.openSkyTime())),
                message.openSkyTime(),
                expiresAt,
                flightCount,
                airborneCount,
                onGroundCount,
                Map.copyOf(airlineFrequency),
                flightCount >= highTrafficThreshold
        );
        dynamoDbClient.putItem(PutItemRequest.builder()
                .tableName(tableName)
                .item(toItem(result))
                .build());
        if (result.highTraffic()) {
            eventPublisher.publishHighTraffic(result);
        }
        return result;
    }

    private static java.util.Optional<String> airlinePrefix(String callsign) {
        if (callsign == null) {
            return java.util.Optional.empty();
        }
        String normalized = callsign.trim().toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", "");
        if (normalized.length() < 4) {
            return java.util.Optional.empty();
        }
        // Callsign prefixes are a useful coarse grouping, not verified airline identities.
        return java.util.Optional.of(normalized.substring(0, 3));
    }

    private static Map<String, AttributeValue> toItem(FlightAnalyticsSnapshot snapshot) {
        Map<String, AttributeValue> item = new HashMap<>();
        item.put("hourKey", string(snapshot.hourKey()));
        item.put("snapshotTime", number(snapshot.snapshotTime()));
        item.put("expiresAt", number(snapshot.expiresAt()));
        item.put("flightCount", number(snapshot.flightCount()));
        item.put("airborneCount", number(snapshot.airborneCount()));
        item.put("onGroundCount", number(snapshot.onGroundCount()));
        item.put("highTraffic", AttributeValue.builder().bool(snapshot.highTraffic()).build());
        Map<String, AttributeValue> airlineMap = new HashMap<>();
        snapshot.airlinePrefixFrequency().forEach((prefix, count) -> airlineMap.put(prefix, number(count)));
        item.put("airlinePrefixFrequency", AttributeValue.builder().m(airlineMap).build());
        return item;
    }

    private static AttributeValue string(String value) {
        return AttributeValue.builder().s(value).build();
    }

    private static AttributeValue number(Number value) {
        return AttributeValue.builder().n(value.toString()).build();
    }
}
