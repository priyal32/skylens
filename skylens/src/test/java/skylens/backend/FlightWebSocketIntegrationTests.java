package skylens.backend;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import skylens.backend.flight.FlightEvent;
import skylens.backend.location.WatchZone;
import skylens.backend.realtime.FlightRealtimeUpdate;
import skylens.backend.realtime.FlightWebSocketHandler;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "skylens.kafka.consumer.enabled=false",
                "skylens.kafka.auto-create-topics=false"
        }
)
class FlightWebSocketIntegrationTests {

    @LocalServerPort
    private int port;

    @Autowired
    private FlightWebSocketHandler flightWebSocketHandler;

    @Test
    void broadcastsFlightUpdatesToConnectedWebSocketClients() throws Exception {
        CountDownLatch messageReceived = new CountDownLatch(1);
        StringBuilder receivedMessage = new StringBuilder();
        AtomicReference<WebSocket> socketReference = new AtomicReference<>();
        WebSocket.Listener listener = new WebSocket.Listener() {
            @Override
            public void onOpen(WebSocket webSocket) {
                socketReference.set(webSocket);
                webSocket.request(1);
            }

            @Override
            public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
                receivedMessage.append(data);
                if (last) {
                    messageReceived.countDown();
                }
                webSocket.request(1);
                return CompletableFuture.completedFuture(null);
            }
        };

        WebSocket socket = HttpClient.newHttpClient().newWebSocketBuilder()
                .buildAsync(URI.create("ws://localhost:" + port + "/ws/flights"), listener)
                .get(5, TimeUnit.SECONDS);
        try {
            FlightEvent flight = new FlightEvent(
                    "abc123", "SKY123", "United States", -74.0, 40.7,
                    10000.0, 220.0, 90.0, 0.0, false, Instant.now().getEpochSecond(),
                    Instant.now().getEpochSecond(), 10200.0, "1200", 0
            );
            flightWebSocketHandler.broadcast(new FlightRealtimeUpdate(
                    "flight-snapshot", 1, 1, 1, 1,
                    new WatchZone(40.7128, -74.0060, 50.0),
                    Instant.now().getEpochSecond(), Instant.now(),
                    List.of(flight), List.of()
            ));

            assertTrue(messageReceived.await(5, TimeUnit.SECONDS), "WebSocket client did not receive an update");
            assertTrue(receivedMessage.toString().contains("flight-snapshot"));
            assertTrue(receivedMessage.toString().contains("abc123"));
        } finally {
            WebSocket socketToClose = socketReference.get();
            if (socketToClose != null) {
                socketToClose.sendClose(WebSocket.NORMAL_CLOSURE, "test complete").get(5, TimeUnit.SECONDS);
            }
        }
    }
}
