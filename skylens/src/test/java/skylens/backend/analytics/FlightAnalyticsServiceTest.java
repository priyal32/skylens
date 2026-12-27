package skylens.backend.analytics;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import skylens.backend.flight.FlightEvent;
import skylens.backend.flight.FlightUpdateMessage;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest;
import software.amazon.awssdk.services.dynamodb.model.PutItemResponse;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class FlightAnalyticsServiceTest {

    @Mock
    private DynamoDbClient dynamoDbClient;

    @Mock
    private AnalyticsEventPublisher eventPublisher;

    private FlightAnalyticsService service;

    // 2024-03-15T14:23:00Z => hourKey "2024-03-15T14:00Z"
    private static final long SNAPSHOT_TIME = 1710511380L;
    private static final long RETENTION = 86400L;

    @BeforeEach
    void setUp() {
        lenient().when(dynamoDbClient.putItem(any(PutItemRequest.class))).thenReturn(PutItemResponse.builder().build());
        AnalyticsProperties props = new AnalyticsProperties(
                true, "skylens-hourly-analytics", 500, RETENTION,
                "skylens-analytics", "us-east-1", "skylens-events");
        service = new FlightAnalyticsService(dynamoDbClient, props, eventPublisher);
    }

    private FlightEvent flight(String icao24, String callsign, Boolean onGround) {
        return new FlightEvent(icao24, callsign, "US", -74.0, 40.7,
                10000.0, 220.0, 90.0, 0.0, onGround, SNAPSHOT_TIME, SNAPSHOT_TIME,
                10200.0, "1200", 0);
    }

    @Test
    void mixedSnapshot_countsAndPrefixesCorrect() {
        List<FlightEvent> flights = List.of(
                flight("a1", "UAL123", false),
                flight("a2", "UAL456", false),
                flight("a3", "DAL789", false),
                flight("a4", "DAL001", true),
                flight("a5", null, null)
        );
        FlightUpdateMessage message = new FlightUpdateMessage(SNAPSHOT_TIME, flights);

        FlightAnalyticsSnapshot result = service.analyzeAndStore(message);

        assertEquals(5, result.flightCount());
        assertEquals(3, result.airborneCount());
        assertEquals(1, result.onGroundCount());
        assertEquals(2, result.airlinePrefixFrequency().get("UAL"));
        assertEquals(2, result.airlinePrefixFrequency().get("DAL"));
        assertEquals("2024-03-15T14:00Z", result.hourKey());
        assertEquals(SNAPSHOT_TIME + RETENTION, result.expiresAt());
        assertEquals(SNAPSHOT_TIME, result.snapshotTime());
    }

    @Test
    void atHighTrafficThreshold_setsHighTrafficAndPublishesEvent() {
        List<FlightEvent> flights = new ArrayList<>();
        for (int i = 0; i < 500; i++) {
            flights.add(flight("id" + i, "UAL" + String.format("%04d", i), false));
        }
        FlightUpdateMessage message = new FlightUpdateMessage(SNAPSHOT_TIME, flights);

        FlightAnalyticsSnapshot result = service.analyzeAndStore(message);

        assertTrue(result.highTraffic());
        verify(eventPublisher, times(1)).publishHighTraffic(result);
    }

    @Test
    void belowThreshold_notHighTrafficAndNoEvent() {
        List<FlightEvent> flights = List.of(
                flight("a1", "UAL123", false),
                flight("a2", "DAL456", false),
                flight("a3", "BAW789", false)
        );
        FlightUpdateMessage message = new FlightUpdateMessage(SNAPSHOT_TIME, flights);

        FlightAnalyticsSnapshot result = service.analyzeAndStore(message);

        assertFalse(result.highTraffic());
        verify(eventPublisher, never()).publishHighTraffic(any());
    }

    @Test
    void shortAndNullCallsigns_producesEmptyPrefixMap() {
        List<FlightEvent> flights = List.of(
                flight("a1", null, false),
                flight("a2", "AB", false),
                flight("a3", "ABC", false),
                flight("a4", "   ", false)
        );
        FlightUpdateMessage message = new FlightUpdateMessage(SNAPSHOT_TIME, flights);

        FlightAnalyticsSnapshot result = service.analyzeAndStore(message);

        assertTrue(result.airlinePrefixFrequency().isEmpty());
        assertEquals(4, result.flightCount());
    }

    @Test
    void nullMessage_throwsIllegalArgumentException() {
        assertThrows(IllegalArgumentException.class, () -> service.analyzeAndStore(null));
    }

    @Test
    void emptyFlightList_allZeroCounts() {
        FlightUpdateMessage message = new FlightUpdateMessage(SNAPSHOT_TIME, Collections.emptyList());

        FlightAnalyticsSnapshot result = service.analyzeAndStore(message);

        assertEquals(0, result.flightCount());
        assertEquals(0, result.airborneCount());
        assertEquals(0, result.onGroundCount());
        assertTrue(result.airlinePrefixFrequency().isEmpty());
        assertFalse(result.highTraffic());
    }

    @Test
    void dynamoDb_calledExactlyOncePerInvocation() {
        FlightUpdateMessage message = new FlightUpdateMessage(SNAPSHOT_TIME,
                List.of(flight("a1", "UAL123", false)));

        service.analyzeAndStore(message);
        service.analyzeAndStore(message);

        verify(dynamoDbClient, times(2)).putItem(any(PutItemRequest.class));
    }
}